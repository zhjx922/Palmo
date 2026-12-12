// Package adb 是 adb 服务（本机 5037 端口上的守护进程）的精简客户端。
//
// 它直接说 adb 的 smart-socket 协议：请求是 4 位十六进制长度加内容，应答是
// OKAY，或 FAIL 加同样格式的错误信息。这样打开到手机 App 的数据流时不必创建
// 端口转发，退出后不会留下任何状态。
package adb

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"iter"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// DefaultAddr 是 adb 服务的默认监听地址。
const DefaultAddr = "127.0.0.1:5037"

// 设备状态里本程序关心的两个取值，其余（offline、authorizing 等）原样透传。
const (
	StateDevice       = "device"       // 已授权，可以通信
	StateUnauthorized = "unauthorized" // 手机上还没点“允许 USB 调试”
)

// ErrADBNotFound 表示需要启动 adb 服务，但本机找不到 adb 可执行文件。
var ErrADBNotFound = errors.New("adb: 找不到 adb 可执行文件（已查找 /opt/homebrew/bin、~/Library/Android/sdk/platform-tools、$ANDROID_HOME/platform-tools 和 PATH）")

// Device 是 adb 服务报告的一台设备。
type Device struct {
	Serial string
	State  string
}

// ServerError 是 adb 服务对某个请求回的 FAIL。
// 打开手机上的服务时，如果那一端没有程序在监听，Msg 是 "closed"。
type ServerError struct {
	Request string
	Msg     string
}

func (e *ServerError) Error() string {
	return fmt.Sprintf("adb 拒绝了 %s：%s", e.Request, e.Msg)
}

// Client 连接 adb 服务。零值可直接使用。
type Client struct {
	// Addr 是 adb 服务地址，空表示 DefaultAddr。
	Addr string
	// ADBPath 是 adb 可执行文件路径，只在需要启动 adb 服务时使用；空表示自动查找。
	ADBPath string
	// Timeout 是建立连接和每次请求应答的时限，零表示 5 秒。
	Timeout time.Duration

	// candidates 返回按优先级排列的 adb 候选路径，测试时替换。
	candidates func() []string
}

func (c *Client) addr() string {
	if c.Addr != "" {
		return c.Addr
	}
	return DefaultAddr
}

func (c *Client) timeout() time.Duration {
	if c.Timeout > 0 {
		return c.Timeout
	}
	return 5 * time.Second
}

func (c *Client) dial(ctx context.Context) (net.Conn, error) {
	d := net.Dialer{Timeout: c.timeout()}
	conn, err := d.DialContext(ctx, "tcp", c.addr())
	if err != nil {
		return nil, fmt.Errorf("连接 adb 服务 %s 失败：%w", c.addr(), err)
	}
	return conn, nil
}

// roundTrip 发一个请求并等到 OKAY。
func roundTrip(conn net.Conn, request string) error {
	if len(request) > 0xffff {
		return fmt.Errorf("adb: 请求过长（%d 字节）", len(request))
	}
	if _, err := fmt.Fprintf(conn, "%04x%s", len(request), request); err != nil {
		return fmt.Errorf("adb: 发送 %s 失败：%w", request, err)
	}
	// 这里必须逐字节精确读取，不能套缓冲：OKAY 之后紧跟的就是数据流（比如手机发来的 HELLO），
	// 多读的字节会丢失。
	var status [4]byte
	if _, err := io.ReadFull(conn, status[:]); err != nil {
		return fmt.Errorf("adb: 读取 %s 的应答失败：%w", request, err)
	}
	switch string(status[:]) {
	case "OKAY":
		return nil
	case "FAIL":
		msg, err := readBlock(conn)
		if err != nil {
			return fmt.Errorf("adb: 读取 %s 的错误信息失败：%w", request, err)
		}
		return &ServerError{Request: request, Msg: string(msg)}
	default:
		return fmt.Errorf("adb: %s 得到意外的应答 %q", request, status[:])
	}
}

// readBlock 读一个“4 位十六进制长度 + 内容”的数据块。
func readBlock(r io.Reader) ([]byte, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return nil, err
	}
	n, err := strconv.ParseUint(string(hdr[:]), 16, 16)
	if err != nil {
		return nil, fmt.Errorf("adb: 长度字段无效 %q", hdr[:])
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(r, buf); err != nil {
		if err == io.EOF {
			err = io.ErrUnexpectedEOF
		}
		return nil, err
	}
	return buf, nil
}

func parseDevices(block []byte) []Device {
	var devs []Device
	for line := range strings.Lines(string(block)) {
		serial, state, ok := strings.Cut(strings.TrimRight(line, "\r\n"), "\t")
		if !ok || serial == "" {
			continue
		}
		devs = append(devs, Device{Serial: serial, State: state})
	}
	return devs
}

// TrackDevices 订阅设备列表（host:track-devices）。连上后立刻产出当前列表，此后每次
// 有手机插拔或状态变化都产出一份完整的新列表。ctx 取消时迭代安静地结束；adb 服务
// 断开或出错时产出一次错误后结束。
func (c *Client) TrackDevices(ctx context.Context) iter.Seq2[[]Device, error] {
	return func(yield func([]Device, error) bool) {
		conn, err := c.dial(ctx)
		if err != nil {
			if ctx.Err() == nil {
				yield(nil, err)
			}
			return
		}
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { conn.Close() })
		defer stop()

		conn.SetDeadline(time.Now().Add(c.timeout()))
		if err := roundTrip(conn, "host:track-devices"); err != nil {
			if ctx.Err() == nil {
				yield(nil, err)
			}
			return
		}
		conn.SetDeadline(time.Time{})

		for {
			block, err := readBlock(conn)
			if err != nil {
				if ctx.Err() == nil {
					yield(nil, fmt.Errorf("adb 设备监听中断：%w", err))
				}
				return
			}
			if !yield(parseDevices(block), nil) {
				return
			}
		}
	}
}

// Open 打开到手机上某个服务的数据流，例如 "localabstract:palmo" 或 "tcp:27183"。
// 返回的连接是透明的字节流，由调用方负责关闭。那一端没有程序在监听时返回 *ServerError。
func (c *Client) Open(ctx context.Context, serial, service string) (net.Conn, error) {
	conn, err := c.dial(ctx)
	if err != nil {
		return nil, err
	}
	stop := context.AfterFunc(ctx, func() { conn.Close() })

	conn.SetDeadline(time.Now().Add(c.timeout()))
	err = roundTrip(conn, "host:transport:"+serial)
	if err == nil {
		err = roundTrip(conn, service)
	}
	// stop 返回 false 说明 ctx 已取消、连接已被上面的回调关掉。
	if !stop() && err == nil {
		err = context.Cause(ctx)
	}
	if err != nil {
		conn.Close()
		if ctx.Err() != nil {
			return nil, context.Cause(ctx)
		}
		return nil, err
	}
	conn.SetDeadline(time.Time{})
	return conn, nil
}

// maxShellOutput 是 Shell 保留的输出上限，够装下任何一条提示信息。
const maxShellOutput = 64 << 10

// Shell 在手机上执行一条 shell 命令，等它结束后返回全部输出（标准输出和标准错误混在一起）。
// 只适合很快就结束的命令：整个过程受 Timeout 限制。
func (c *Client) Shell(ctx context.Context, serial, command string) (string, error) {
	conn, err := c.Open(ctx, serial, "shell:"+command)
	if err != nil {
		return "", err
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()

	conn.SetReadDeadline(time.Now().Add(c.timeout()))
	out, err := io.ReadAll(io.LimitReader(conn, maxShellOutput))
	if err != nil {
		if ctx.Err() != nil {
			return "", context.Cause(ctx)
		}
		return string(out), fmt.Errorf("adb: 读取 %q 的输出失败：%w", command, err)
	}
	return string(out), nil
}

// reachable 报告 adb 服务当前是否在监听。
func (c *Client) reachable(ctx context.Context) bool {
	d := net.Dialer{Timeout: time.Second}
	conn, err := d.DialContext(ctx, "tcp", c.addr())
	if err != nil {
		return false
	}
	conn.Close()
	return true
}

// EnsureServer 保证 adb 服务在运行。服务已在监听时什么都不做，只有连不上时才执行
// `adb start-server`。
func (c *Client) EnsureServer(ctx context.Context) error {
	if c.reachable(ctx) {
		return nil
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	path, err := c.findADB()
	if err != nil {
		return err
	}
	args := []string{"start-server"}
	if _, port, err := net.SplitHostPort(c.addr()); err == nil && port != "5037" {
		args = []string{"-P", port, "start-server"}
	}
	var out bytes.Buffer
	cmd := exec.CommandContext(ctx, path, args...)
	cmd.Stdout = &out
	cmd.Stderr = &out
	// adb 守护进程可能短暂继承输出管道；进程退出后最多再等 2 秒就不再等管道关闭。
	cmd.WaitDelay = 2 * time.Second
	if err := cmd.Run(); err != nil && !errors.Is(err, exec.ErrWaitDelay) {
		return fmt.Errorf("执行 %s %s 失败：%w：%s", path, strings.Join(args, " "), err, strings.TrimSpace(out.String()))
	}
	deadline := time.Now().Add(c.timeout())
	for {
		if c.reachable(ctx) {
			return nil
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("已执行 %s %s，但 adb 服务 %s 仍然连不上", path, strings.Join(args, " "), c.addr())
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(100 * time.Millisecond):
		}
	}
}

// defaultCandidates 是按优先级排列的 adb 固定位置。从访达或登录项启动的程序 PATH 很短，
// 不包含 Homebrew 目录，所以不能只靠 PATH。
func defaultCandidates() []string {
	list := []string{"/opt/homebrew/bin/adb"}
	if home, err := os.UserHomeDir(); err == nil {
		list = append(list, filepath.Join(home, "Library", "Android", "sdk", "platform-tools", "adb"))
	}
	if sdk := os.Getenv("ANDROID_HOME"); sdk != "" {
		list = append(list, filepath.Join(sdk, "platform-tools", "adb"))
	}
	return list
}

func (c *Client) findADB() (string, error) {
	if c.ADBPath != "" {
		return c.ADBPath, nil
	}
	candidates := defaultCandidates
	if c.candidates != nil {
		candidates = c.candidates
	}
	for _, p := range candidates() {
		if isExecutable(p) {
			return p, nil
		}
	}
	if p, err := exec.LookPath("adb"); err == nil {
		return p, nil
	}
	return "", ErrADBNotFound
}

func isExecutable(path string) bool {
	info, err := os.Stat(path)
	return err == nil && info.Mode().IsRegular() && info.Mode().Perm()&0o111 != 0
}
