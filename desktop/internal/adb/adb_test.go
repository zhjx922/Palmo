package adb

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/adb/adbtest"
)

const testService = "localabstract:palmo"

func newServer(t *testing.T) (*adbtest.Server, *Client) {
	t.Helper()
	srv, err := adbtest.NewServer()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(srv.Close)
	return srv, &Client{Addr: srv.Addr(), Timeout: 2 * time.Second}
}

func TestTrackDevices(t *testing.T) {
	srv, c := newServer(t)
	srv.SetDevices("0123abcd\tdevice\n")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	want := [][]Device{
		{{Serial: "0123abcd", State: "device"}},
		nil, // 手机拔掉
		{{Serial: "0123abcd", State: "unauthorized"}, {Serial: "emulator-5554", State: "offline"}},
	}
	step := 0
	for devs, err := range c.TrackDevices(ctx) {
		if err != nil {
			t.Fatalf("第 %d 次更新出错: %v", step, err)
		}
		if !reflect.DeepEqual(devs, want[step]) {
			t.Fatalf("第 %d 次更新: 得到 %+v，期望 %+v", step, devs, want[step])
		}
		step++
		switch step {
		case 1:
			srv.SetDevices("")
		case 2:
			srv.SetDevices("0123abcd\tunauthorized\nemulator-5554\toffline\n")
		case 3:
			cancel() // 取消后迭代应当安静地结束，不再产出错误
		}
	}
	if step != 3 {
		t.Fatalf("收到 %d 次更新，期望 3 次", step)
	}
}

func TestTrackDevicesReportsServerLoss(t *testing.T) {
	srv, c := newServer(t)
	srv.SetDevices("0123abcd\tdevice\n")

	var gotErr error
	updates := 0
	for _, err := range c.TrackDevices(context.Background()) {
		if err != nil {
			gotErr = err
			continue
		}
		updates++
		srv.DropConnections() // 相当于 adb 服务被杀掉
	}
	if updates != 1 {
		t.Errorf("收到 %d 次更新，期望 1 次", updates)
	}
	if gotErr == nil {
		t.Fatal("adb 服务断开后应当产出一次错误")
	}
}

func TestTrackDevicesServerDown(t *testing.T) {
	c := &Client{Addr: unusedAddr(t), Timeout: time.Second}
	var gotErr error
	for _, err := range c.TrackDevices(context.Background()) {
		gotErr = err
	}
	if gotErr == nil {
		t.Fatal("连不上 adb 服务时应当产出错误")
	}
}

func TestOpenStream(t *testing.T) {
	srv, c := newServer(t)
	srv.SetDevices("0123abcd\tdevice\n")
	srv.Handle(testService, func(serial string, conn net.Conn) {
		// 像手机 App 一样，流一打开就先发数据，然后回显。
		io.WriteString(conn, "HELLO-FROM-"+serial+";")
		io.Copy(conn, conn)
	})

	conn, err := c.Open(context.Background(), "0123abcd", testService)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()

	// 紧跟在 OKAY 后面的字节不能被握手阶段吞掉。
	greeting := make([]byte, len("HELLO-FROM-0123abcd;"))
	conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadFull(conn, greeting); err != nil {
		t.Fatalf("读取 App 先发的数据: %v", err)
	}
	if string(greeting) != "HELLO-FROM-0123abcd;" {
		t.Fatalf("得到 %q", greeting)
	}

	if _, err := conn.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	echo := make([]byte, 4)
	if _, err := io.ReadFull(conn, echo); err != nil {
		t.Fatal(err)
	}
	if string(echo) != "ping" {
		t.Fatalf("回显得到 %q", echo)
	}
	if got, want := srv.Opens(), []string{"0123abcd " + testService}; !reflect.DeepEqual(got, want) {
		t.Errorf("服务端记录的打开请求 %v，期望 %v", got, want)
	}
}

func TestShellReturnsTheWholeOutput(t *testing.T) {
	srv, c := newServer(t)
	srv.SetDevices("0123abcd\tdevice\n")
	srv.Handle("shell:am start -n pkg/.Main", func(serial string, conn net.Conn) {
		io.WriteString(conn, "Starting: Intent { cmp=pkg/.Main }\n")
		io.WriteString(conn, "Warning: Activity not started\n")
	})

	out, err := c.Shell(context.Background(), "0123abcd", "am start -n pkg/.Main")
	if err != nil {
		t.Fatal(err)
	}
	if want := "Starting: Intent { cmp=pkg/.Main }\nWarning: Activity not started\n"; out != want {
		t.Errorf("输出 %q，期望 %q", out, want)
	}
}

func TestShellTimesOutOnACommandThatNeverEnds(t *testing.T) {
	srv, c := newServer(t)
	c.Timeout = 80 * time.Millisecond
	srv.SetDevices("0123abcd\tdevice\n")
	release := make(chan struct{})
	defer close(release)
	srv.Handle("shell:sleep 1000", func(serial string, conn net.Conn) {
		io.WriteString(conn, "partial")
		<-release
	})

	started := time.Now()
	out, err := c.Shell(context.Background(), "0123abcd", "sleep 1000")
	if err == nil {
		t.Fatalf("应当超时，却得到输出 %q", out)
	}
	if elapsed := time.Since(started); elapsed > 2*time.Second {
		t.Errorf("超时用了 %v", elapsed)
	}
	if out != "partial" {
		t.Errorf("超时前已经收到的输出应当保留，得到 %q", out)
	}
}

func TestOpenAppNotRunning(t *testing.T) {
	srv, c := newServer(t)
	srv.SetDevices("0123abcd\tdevice\n")

	_, err := c.Open(context.Background(), "0123abcd", testService)
	var se *ServerError
	if !errors.As(err, &se) {
		t.Fatalf("得到 %v，期望 *ServerError", err)
	}
	if se.Msg != "closed" || se.Request != testService {
		t.Errorf("错误内容不对: %+v", se)
	}
}

func TestOpenUnknownDevice(t *testing.T) {
	_, c := newServer(t)
	_, err := c.Open(context.Background(), "nope", testService)
	var se *ServerError
	if !errors.As(err, &se) {
		t.Fatalf("得到 %v，期望 *ServerError", err)
	}
	if !strings.Contains(se.Msg, "not found") || se.Request != "host:transport:nope" {
		t.Errorf("错误内容不对: %+v", se)
	}
}

func TestOpenCanceled(t *testing.T) {
	// 一个只接受连接、永不应答的服务端：Open 必须能被 ctx 打断。
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			defer conn.Close()
		}
	}()

	c := &Client{Addr: ln.Addr().String(), Timeout: 30 * time.Second}
	ctx, cancel := context.WithCancel(context.Background())
	time.AfterFunc(50*time.Millisecond, cancel)
	start := time.Now()
	_, err = c.Open(ctx, "0123abcd", testService)
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("得到 %v，期望 context.Canceled", err)
	}
	if d := time.Since(start); d > 5*time.Second {
		t.Errorf("取消后过了 %v 才返回", d)
	}
}

func TestEnsureServerAlreadyRunning(t *testing.T) {
	_, c := newServer(t)
	// 服务已经在监听时绝不能去执行 adb；给一个不存在的路径，执行了就会报错。
	c.ADBPath = filepath.Join(t.TempDir(), "no-such-adb")
	if err := c.EnsureServer(context.Background()); err != nil {
		t.Fatalf("EnsureServer: %v", err)
	}
}

func TestEnsureServerStartsADB(t *testing.T) {
	addr := unusedAddr(t)
	_, port, _ := net.SplitHostPort(addr)
	dir := t.TempDir()
	marker := filepath.Join(dir, "args")
	fakeADB := filepath.Join(dir, "adb")
	script := fmt.Sprintf("#!/bin/sh\necho \"$@\" > %q\n", marker)
	if err := os.WriteFile(fakeADB, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	// 假 adb 被执行后，由测试代替它把“服务”拉起来。
	lnCh := make(chan net.Listener, 1)
	go func() {
		deadline := time.Now().Add(5 * time.Second)
		for time.Now().Before(deadline) {
			if _, err := os.Stat(marker); err == nil {
				ln, err := net.Listen("tcp", addr)
				if err != nil {
					lnCh <- nil
					return
				}
				lnCh <- ln
				return
			}
			time.Sleep(5 * time.Millisecond)
		}
		lnCh <- nil
	}()

	c := &Client{Addr: addr, ADBPath: fakeADB, Timeout: 3 * time.Second}
	err := c.EnsureServer(context.Background())
	ln := <-lnCh
	if ln == nil {
		t.Fatal("假 adb 没有被执行，或者端口没能监听")
	}
	defer ln.Close()
	if err != nil {
		t.Fatalf("EnsureServer: %v", err)
	}
	args, err := os.ReadFile(marker)
	if err != nil {
		t.Fatal(err)
	}
	if got, want := strings.TrimSpace(string(args)), "-P "+port+" start-server"; got != want {
		t.Errorf("adb 参数是 %q，期望 %q", got, want)
	}
}

func TestEnsureServerReportsStartFailure(t *testing.T) {
	dir := t.TempDir()
	fakeADB := filepath.Join(dir, "adb")
	if err := os.WriteFile(fakeADB, []byte("#!/bin/sh\necho 'cannot bind' >&2\nexit 1\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	c := &Client{Addr: unusedAddr(t), ADBPath: fakeADB, Timeout: time.Second}
	err := c.EnsureServer(context.Background())
	if err == nil || !strings.Contains(err.Error(), "cannot bind") {
		t.Fatalf("得到 %v，期望包含 adb 的错误输出", err)
	}
}

func TestFindADB(t *testing.T) {
	dir := t.TempDir()
	mk := func(name string, mode os.FileMode) string {
		p := filepath.Join(dir, name)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("#!/bin/sh\n"), mode); err != nil {
			t.Fatal(err)
		}
		return p
	}
	notExec := mk("a/adb", 0o644)
	second := mk("b/adb", 0o755)
	third := mk("c/adb", 0o755)
	onPath := mk("path/adb", 0o755)

	t.Run("显式路径优先", func(t *testing.T) {
		c := &Client{ADBPath: "/explicit/adb", candidates: func() []string { return []string{second} }}
		if got, err := c.findADB(); err != nil || got != "/explicit/adb" {
			t.Errorf("得到 %q, %v", got, err)
		}
	})
	t.Run("按顺序取第一个可执行的候选", func(t *testing.T) {
		c := &Client{candidates: func() []string {
			return []string{filepath.Join(dir, "missing/adb"), notExec, second, third}
		}}
		if got, err := c.findADB(); err != nil || got != second {
			t.Errorf("得到 %q, %v，期望 %q", got, err, second)
		}
	})
	t.Run("候选都不可用时查 PATH", func(t *testing.T) {
		t.Setenv("PATH", filepath.Dir(onPath))
		c := &Client{candidates: func() []string { return []string{notExec} }}
		if got, err := c.findADB(); err != nil || got != onPath {
			t.Errorf("得到 %q, %v，期望 %q", got, err, onPath)
		}
	})
	t.Run("哪里都没有", func(t *testing.T) {
		t.Setenv("PATH", t.TempDir())
		c := &Client{candidates: func() []string { return nil }}
		if _, err := c.findADB(); !errors.Is(err, ErrADBNotFound) {
			t.Errorf("得到 %v，期望 ErrADBNotFound", err)
		}
	})
}

func TestDefaultCandidatesOrder(t *testing.T) {
	t.Setenv("HOME", "/Users/someone")
	t.Setenv("ANDROID_HOME", "/sdk")
	want := []string{
		"/opt/homebrew/bin/adb",
		"/Users/someone/Library/Android/sdk/platform-tools/adb",
		"/sdk/platform-tools/adb",
	}
	if got := defaultCandidates(); !reflect.DeepEqual(got, want) {
		t.Errorf("得到 %v，期望 %v", got, want)
	}
}

func TestParseDevices(t *testing.T) {
	got := parseDevices([]byte("0123abcd\tdevice\n\nbroken-line\n192.168.1.5:5555\toffline\r\n"))
	want := []Device{{"0123abcd", "device"}, {"192.168.1.5:5555", "offline"}}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("得到 %+v，期望 %+v", got, want)
	}
}

// unusedAddr 返回一个当前没有程序监听的本地地址。
func unusedAddr(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	ln.Close()
	return addr
}
