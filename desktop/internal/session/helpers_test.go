package session

import (
	"fmt"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/proto"
)

// fakeInjector 把收到的动作记成字符串，便于整段比对。
type fakeInjector struct {
	mu    sync.Mutex
	calls []string
}

func (f *fakeInjector) add(s string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls = append(f.calls, s)
}

func (f *fakeInjector) Move(dx, dy float64)     { f.add(fmt.Sprintf("move %g %g", dx, dy)) }
func (f *fakeInjector) Button(b int, down bool) { f.add(fmt.Sprintf("button %d %t", b, down)) }
func (f *fakeInjector) Scroll(dx, dy float64)   { f.add(fmt.Sprintf("scroll %g %g", dx, dy)) }
func (f *fakeInjector) Wheel(dx, dy int)        { f.add(fmt.Sprintf("wheel %d %d", dx, dy)) }
func (f *fakeInjector) snapshot() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.calls...)
}

func (f *fakeInjector) count(call string) int {
	n := 0
	for _, c := range f.snapshot() {
		if c == call {
			n++
		}
	}
	return n
}

// fakePhone 扮演手机 App 那一端：记录助手发来的 HELLO 和 PING，按需回 PONG。
type fakePhone struct {
	conn        net.Conn
	answerPings atomic.Bool

	writeMu sync.Mutex

	mu    sync.Mutex
	hello *proto.Hello
	pings []uint32

	done chan struct{} // 读协程退出（连接已断）时关闭
}

func startPhone(conn net.Conn, answerPings bool) *fakePhone {
	p := &fakePhone{conn: conn, done: make(chan struct{})}
	p.answerPings.Store(answerPings)
	go p.readLoop()
	return p
}

func (p *fakePhone) readLoop() {
	defer close(p.done)
	r := proto.NewReader(p.conn)
	for {
		f, err := r.Next()
		if err != nil {
			return
		}
		switch m := f.(type) {
		case proto.Hello:
			p.mu.Lock()
			p.hello = &m
			p.mu.Unlock()
		case proto.Ping:
			p.mu.Lock()
			p.pings = append(p.pings, m.Seq)
			p.mu.Unlock()
			if p.answerPings.Load() {
				p.write(proto.Pong{Seq: m.Seq})
			}
		}
	}
}

func (p *fakePhone) write(frames ...proto.Frame) error {
	var buf []byte
	for _, f := range frames {
		var err error
		if buf, err = proto.Append(buf, f); err != nil {
			return err
		}
	}
	return p.writeRaw(buf)
}

func (p *fakePhone) writeRaw(b []byte) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	p.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	_, err := p.conn.Write(b)
	return err
}

// send 发送若干帧，失败则终止测试。
func (p *fakePhone) send(t *testing.T, frames ...proto.Frame) {
	t.Helper()
	if err := p.write(frames...); err != nil {
		t.Fatalf("手机端发送失败: %v", err)
	}
}

func (p *fakePhone) hi(t *testing.T) {
	t.Helper()
	p.send(t, proto.Hello{Ver: proto.Version, Role: proto.RolePhone, Name: "Xiaomi 15"})
}

func (p *fakePhone) desktopHello() *proto.Hello {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.hello
}

func (p *fakePhone) pingSeqs() []uint32 {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]uint32(nil), p.pings...)
}

// logSink 收集日志行。
type logSink struct {
	mu    sync.Mutex
	lines []string
}

func (s *logSink) logf(format string, args ...any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.lines = append(s.lines, fmt.Sprintf(format, args...))
}

func (s *logSink) count(substr string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := 0
	for _, l := range s.lines {
		if strings.Contains(l, substr) {
			n++
		}
	}
	return n
}

func (s *logSink) dump() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return strings.Join(s.lines, "\n")
}

// waitFor 轮询直到 cond 成立，超时则终止测试。
func waitFor(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for !cond() {
		if time.Now().After(deadline) {
			t.Fatalf("等待超时：%s", what)
		}
		time.Sleep(2 * time.Millisecond)
	}
}

// waitErr 等 Run 返回。
func waitErr(t *testing.T, ch <-chan error) error {
	t.Helper()
	select {
	case err := <-ch:
		return err
	case <-time.After(5 * time.Second):
		t.Fatal("等待会话结束超时")
		return nil
	}
}
