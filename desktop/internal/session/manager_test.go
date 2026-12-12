package session

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/adb"
	"github.com/zhjx922/Palmo/desktop/internal/adb/adbtest"
	"github.com/zhjx922/Palmo/desktop/internal/proto"
)

const testSerial = "0123abcd"

// phoneApp 是假 adb 服务里的“手机 App”：每次被连上就握手并发一个 MOVE，
// 然后保持连接，直到测试让它掉线或连接被对端关掉。
type phoneApp struct {
	mu       sync.Mutex
	sessions []*fakePhone
	onOpen   func(p *fakePhone) // 握手并发完 MOVE 之后调用，可为 nil
}

func (a *phoneApp) handler(serial string, conn net.Conn) {
	p := startPhone(conn, true)
	p.write(proto.Hello{Ver: proto.Version, Role: proto.RolePhone, Name: "Xiaomi 15"})
	p.write(proto.Move{DX: 16, DY: 0})
	a.mu.Lock()
	a.sessions = append(a.sessions, p)
	onOpen := a.onOpen
	a.mu.Unlock()
	if onOpen != nil {
		onOpen(p)
	}
	<-p.done
}

func (a *phoneApp) session(i int) *fakePhone {
	a.mu.Lock()
	defer a.mu.Unlock()
	if i < len(a.sessions) {
		return a.sessions[i]
	}
	return nil
}

type managerFixture struct {
	srv    *adbtest.Server
	inj    *fakeInjector
	logs   *logSink
	mgr    *Manager
	cancel context.CancelFunc
	done   chan error
}

func newManagerFixture(t *testing.T) *managerFixture {
	t.Helper()
	srv, err := adbtest.NewServer()
	if err != nil {
		t.Fatal(err)
	}
	f := &managerFixture{srv: srv, inj: &fakeInjector{}, logs: &logSink{}}
	f.mgr = &Manager{
		ADB:           &adb.Client{Addr: srv.Addr(), Timeout: 2 * time.Second},
		Injector:      f.inj,
		RetryInterval: 15 * time.Millisecond,
		Logf:          f.logs.logf,
	}
	t.Cleanup(func() {
		f.stop(t)
		srv.Close()
	})
	return f
}

func (f *managerFixture) start() {
	ctx, cancel := context.WithCancel(context.Background())
	f.cancel = cancel
	f.done = make(chan error, 1)
	go func() { f.done <- f.mgr.Run(ctx) }()
}

func (f *managerFixture) stop(t *testing.T) {
	t.Helper()
	if f.cancel == nil {
		return
	}
	f.cancel()
	f.cancel = nil
	select {
	case <-f.done:
	case <-time.After(5 * time.Second):
		t.Errorf("Manager.Run 在取消后没有返回\n日志:\n%s", f.logs.dump())
	}
}

func TestManagerConnectsAndReconnects(t *testing.T) {
	f := newManagerFixture(t)
	app := &phoneApp{}
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.start()

	waitFor(t, "第一次连接后的 MOVE", func() bool { return f.inj.count("move 1 0") == 1 })
	if n := f.logs.count("已连接 Xiaomi 15（" + testSerial + "）"); n != 1 {
		t.Fatalf("“已连接”日志出现 %d 次，期望 1 次\n%s", n, f.logs.dump())
	}

	// App 被杀掉：连接断开，助手应当自己连回来。
	app.session(0).conn.Close()
	waitFor(t, "重连后的 MOVE", func() bool { return f.inj.count("move 1 0") == 2 })
	if n := f.logs.count("已连接 Xiaomi 15（" + testSerial + "）"); n != 2 {
		t.Errorf("“已连接”日志出现 %d 次，期望 2 次\n%s", n, f.logs.dump())
	}
	if f.logs.count("连接断开") != 1 {
		t.Errorf("应当记录一次连接断开\n%s", f.logs.dump())
	}

	f.stop(t)
	if f.logs.count("连接已关闭") != 1 {
		t.Errorf("退出时应当记录连接已关闭\n%s", f.logs.dump())
	}
}

func TestManagerWaitsForApp(t *testing.T) {
	f := newManagerFixture(t)
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.start()

	// App 没开：助手每隔 RetryInterval 重试，但提示只出现一次。
	waitFor(t, "多次重试", func() bool { return len(f.srv.Opens()) >= 4 })
	if n := f.logs.count("等待手机上的「掌驭」App 打开"); n != 1 {
		t.Errorf("等待提示出现 %d 次，期望 1 次\n%s", n, f.logs.dump())
	}
	if f.logs.count("已连接") != 0 {
		t.Errorf("App 没开时不应出现“已连接”\n%s", f.logs.dump())
	}

	app := &phoneApp{}
	f.srv.Handle(DefaultEndpoint, app.handler)
	waitFor(t, "App 打开后连上", func() bool { return f.inj.count("move 1 0") == 1 })
}

func TestManagerSerialFilterAndUnauthorized(t *testing.T) {
	f := newManagerFixture(t)
	f.mgr.Serial = "mine"
	app := &phoneApp{}
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.srv.SetDevices("other\tdevice\nmine\tunauthorized\n")
	f.start()

	waitFor(t, "未授权提示", func() bool { return f.logs.count("手机 mine 还没有授权") == 1 })
	f.srv.SetDevices("other\tdevice\nmine\tunauthorized\n") // 列表再次推送时不重复提示
	f.srv.SetDevices("other\tdevice\nmine\tdevice\n")
	waitFor(t, "授权后连上", func() bool { return f.inj.count("move 1 0") == 1 })

	if n := f.logs.count("还没有授权"); n != 1 {
		t.Errorf("未授权提示出现 %d 次，期望 1 次", n)
	}
	for _, open := range f.srv.Opens() {
		if !strings.HasPrefix(open, "mine ") {
			t.Errorf("指定了序列号 mine，却去连了 %q", open)
		}
	}
}

func TestManagerUnplugReleasesHeldButton(t *testing.T) {
	f := newManagerFixture(t)
	app := &phoneApp{onOpen: func(p *fakePhone) {
		p.write(proto.Button{Button: proto.ButtonLeft, Down: true})
	}}
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.start()
	waitFor(t, "左键按下", func() bool { return f.inj.count("button 0 true") == 1 })

	f.srv.SetDevices("") // 拖拽途中拔掉数据线
	waitFor(t, "左键被松开", func() bool { return f.inj.count("button 0 false") == 1 })
	waitFor(t, "拔出日志", func() bool { return f.logs.count("手机 "+testSerial+" 已拔出") == 1 })
	// 手机端的连接也应当被关掉。
	select {
	case <-app.session(0).done:
	case <-time.After(5 * time.Second):
		t.Error("手机拔出后，到 App 的连接没有关闭")
	}
}

func TestManagerRecoversWhenADBServerRestarts(t *testing.T) {
	f := newManagerFixture(t)
	app := &phoneApp{}
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.start()
	waitFor(t, "第一次连接", func() bool { return f.inj.count("move 1 0") == 1 })

	f.srv.DropConnections() // adb 服务重启：监听连接和数据流都断了
	// 用 >=：旧的那条连接可能先自己重连一次，随后才被新一轮设备监听接管。
	waitFor(t, "adb 恢复后重新连接", func() bool { return f.inj.count("move 1 0") >= 2 })
	if f.logs.count("adb 设备监听中断") != 1 {
		t.Errorf("应当提示一次监听中断\n%s", f.logs.dump())
	}
}

func TestManagerReportsMissingADBServerOnce(t *testing.T) {
	// adb 服务没开，而且 start-server 每次都失败。
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	ln.Close()

	dir := t.TempDir()
	attempts := filepath.Join(dir, "attempts")
	fakeADB := filepath.Join(dir, "adb")
	script := "#!/bin/sh\necho x >> '" + attempts + "'\necho 'daemon not running' >&2\nexit 1\n"
	if err := os.WriteFile(fakeADB, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}

	f := newManagerFixture(t)
	f.mgr.ADB = &adb.Client{Addr: addr, ADBPath: fakeADB, Timeout: time.Second}
	f.start()

	waitFor(t, "多次尝试启动 adb", func() bool {
		data, _ := os.ReadFile(attempts)
		return strings.Count(string(data), "x") >= 3
	})
	if n := f.logs.count("adb 服务不可用"); n != 1 {
		t.Errorf("同一个问题提示了 %d 次，期望 1 次\n%s", n, f.logs.dump())
	}
	if f.logs.count("daemon not running") != 1 {
		t.Errorf("提示里应当带上 adb 的错误输出\n%s", f.logs.dump())
	}
}

// phoneEvents 记录 OnPhone 回调。
type phoneEvents struct {
	mu     sync.Mutex
	events []string
}

func (e *phoneEvents) on(serial, name string, connected bool) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if connected {
		e.events = append(e.events, "+"+serial+" "+name)
	} else {
		e.events = append(e.events, "-"+serial)
	}
}

func (e *phoneEvents) snapshot() []string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return append([]string(nil), e.events...)
}

func TestManagerReportsPhoneStatus(t *testing.T) {
	f := newManagerFixture(t)
	events := &phoneEvents{}
	f.mgr.OnPhone = events.on
	app := &phoneApp{}
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.start()

	waitFor(t, "连上的通知", func() bool { return len(events.snapshot()) == 1 })
	app.session(0).conn.Close()
	waitFor(t, "断开再连上的通知", func() bool { return len(events.snapshot()) == 3 })
	f.stop(t)

	want := []string{"+" + testSerial + " Xiaomi 15", "-" + testSerial, "+" + testSerial + " Xiaomi 15", "-" + testSerial}
	if got := events.snapshot(); strings.Join(got, ",") != strings.Join(want, ",") {
		t.Errorf("通知序列 %v，期望 %v", got, want)
	}
}

// countOpens 数假 adb 服务收到了多少次对某个服务的打开请求。
func countOpens(srv *adbtest.Server, service string) int {
	n := 0
	for _, o := range srv.Opens() {
		if o == testSerial+" "+service {
			n++
		}
	}
	return n
}

func TestManagerLaunchesTheAppOncePerPlugIn(t *testing.T) {
	f := newManagerFixture(t)
	f.mgr.AutoLaunch = func() bool { return true }
	app := &phoneApp{}
	shell := "shell:" + LaunchAppCommand
	// 手机收到 am start 之后 App 才开始监听
	f.srv.Handle(shell, func(serial string, conn net.Conn) {
		conn.Write([]byte("Starting: Intent { cmp=io.github.zhjx922.palmo/.MainActivity }\n"))
		f.srv.Handle(DefaultEndpoint, app.handler)
	})
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.start()

	waitFor(t, "自动打开 App 后连上", func() bool { return f.inj.count("move 1 0") == 1 })
	if f.logs.count("已让手机 "+testSerial+" 打开「掌驭」App") != 1 {
		t.Errorf("应当记录一次自动打开\n%s", f.logs.dump())
	}

	// 用户在手机上关掉了 App：继续等，但不再替他打开
	f.srv.Handle(DefaultEndpoint, nil)
	app.session(0).conn.Close()
	before := len(f.srv.Opens())
	waitFor(t, "关掉 App 后继续重试", func() bool { return len(f.srv.Opens()) >= before+4 })
	if n := countOpens(f.srv, shell); n != 1 {
		t.Errorf("am start 执行了 %d 次，期望 1 次", n)
	}

	// 拔掉再插上，算新的一次
	f.srv.SetDevices("")
	waitFor(t, "拔出", func() bool { return f.logs.count("已拔出或不可用") == 1 })
	f.srv.SetDevices(testSerial + "\tdevice\n")
	waitFor(t, "重新插上后再次自动打开", func() bool { return countOpens(f.srv, shell) == 2 })
	waitFor(t, "重新插上后连上", func() bool { return f.inj.count("move 1 0") == 2 })
}

func TestManagerLeavesARunningAppAlone(t *testing.T) {
	f := newManagerFixture(t)
	f.mgr.AutoLaunch = func() bool { return true }
	app := &phoneApp{}
	shell := "shell:" + LaunchAppCommand
	f.srv.Handle(shell, func(serial string, conn net.Conn) {})
	f.srv.Handle(DefaultEndpoint, app.handler)
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.start()

	waitFor(t, "直接连上", func() bool { return f.inj.count("move 1 0") == 1 })
	// App 本来就开着，后来被用户关掉：这一次插入期间都不去打开它
	f.srv.Handle(DefaultEndpoint, nil)
	app.session(0).conn.Close()
	before := len(f.srv.Opens())
	waitFor(t, "关掉 App 后继续重试", func() bool { return len(f.srv.Opens()) >= before+4 })
	if n := countOpens(f.srv, shell); n != 0 {
		t.Errorf("am start 执行了 %d 次，期望 0 次", n)
	}
}

func TestManagerDoesNotLaunchTheAppWhenTheOptionIsOff(t *testing.T) {
	f := newManagerFixture(t)
	enabled := false
	var mu sync.Mutex
	f.mgr.AutoLaunch = func() bool {
		mu.Lock()
		defer mu.Unlock()
		return enabled
	}
	shell := "shell:" + LaunchAppCommand
	f.srv.Handle(shell, func(serial string, conn net.Conn) {
		conn.Write([]byte("Error type 3\nError: Activity class {io.github.zhjx922.palmo/.MainActivity} does not exist.\n"))
	})
	f.srv.SetDevices(testSerial + "\tdevice\n")
	f.start()

	waitFor(t, "多次重试", func() bool { return len(f.srv.Opens()) >= 4 })
	if n := countOpens(f.srv, shell); n != 0 {
		t.Fatalf("选项关着时执行了 %d 次 am start", n)
	}

	// 等待期间用户在菜单里打开了这个选项：马上生效。这台手机上没装 App，要说清楚
	mu.Lock()
	enabled = true
	mu.Unlock()
	waitFor(t, "打开选项后执行 am start", func() bool { return countOpens(f.srv, shell) == 1 })
	waitFor(t, "没装 App 的提示", func() bool { return f.logs.count("可能还没有安装「掌驭」") == 1 })
}
