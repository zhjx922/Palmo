package session

import (
	"context"
	"errors"
	"net"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/proto"
)

// startSession 用一对内存管道把会话和假手机连起来。
func startSession(t *testing.T, ctx context.Context, cfg Config, answerPings bool) (*fakePhone, *fakeInjector, <-chan error) {
	t.Helper()
	desktop, phoneSide := net.Pipe()
	t.Cleanup(func() { phoneSide.Close() })
	phone := startPhone(phoneSide, answerPings)
	inj := &fakeInjector{}
	errCh := make(chan error, 1)
	go func() { errCh <- Run(ctx, desktop, inj, cfg) }()
	return phone, inj, errCh
}

func TestSessionHandshakeAndDispatch(t *testing.T) {
	ready := make(chan proto.Hello, 1)
	cfg := Config{Name: "测试用的 Mac", OnReady: func(h proto.Hello) { ready <- h }}
	phone, inj, errCh := startSession(t, context.Background(), cfg, true)

	phone.hi(t)
	select {
	case peer := <-ready:
		if peer.Name != "Xiaomi 15" || peer.Role != proto.RolePhone {
			t.Errorf("OnReady 收到 %+v", peer)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("握手没有完成")
	}
	if h := phone.desktopHello(); h == nil || *h != (proto.Hello{Ver: proto.Version, Role: proto.RoleDesktop, Name: "测试用的 Mac"}) {
		t.Errorf("手机收到的 HELLO 不对: %+v", h)
	}

	phone.send(t,
		proto.Move{DX: 16, DY: -32},
		proto.Button{Button: proto.ButtonLeft, Down: true},
		proto.Move{DX: 8, DY: 0},
		proto.Scroll{DX: 0, DY: 160},
		proto.Scroll{DX: 0, DY: -1, Notch: true},
		proto.Button{Button: proto.ButtonRight, Down: true},
		proto.Button{Button: proto.ButtonRight, Down: false},
	)
	if err := phone.writeRaw([]byte{0x03, 0x7f, 0xaa, 0xbb}); err != nil { // 未知类型的帧：跳过
		t.Fatal(err)
	}
	phone.send(t,
		proto.Button{Button: 9, Down: true}, // 协议里没有的按键：忽略
		proto.Hello{Ver: 9, Role: 9},        // 握手之后的 HELLO：忽略
		proto.Move{DX: -16, DY: 0},
	)
	waitFor(t, "收到最后一个 MOVE", func() bool { return inj.count("move -1 0") == 1 })

	phone.conn.Close()
	err := waitErr(t, errCh)
	if err == nil || !strings.Contains(err.Error(), "手机端关闭了连接") {
		t.Errorf("结束原因是 %v", err)
	}

	want := []string{
		"move 1 -2",
		"button 0 true",
		"move 0.5 0",
		"scroll 0 10",
		"wheel 0 -1",
		"button 1 true",
		"button 1 false",
		"move -1 0",
		"button 0 false", // 断开时左键还按着，必须补一次松开
	}
	if got := inj.snapshot(); !reflect.DeepEqual(got, want) {
		t.Errorf("注入的动作\n  得到 %q\n  期望 %q", got, want)
	}
}

func TestSessionRejectsBadHello(t *testing.T) {
	cases := []struct {
		name  string
		first proto.Frame
		want  string
	}{
		{"协议版本不一致", proto.Hello{Ver: 2, Role: proto.RolePhone, Name: "新版 App"}, "协议版本"},
		{"对端不是手机", proto.Hello{Ver: proto.Version, Role: proto.RoleDesktop, Name: "另一台电脑"}, "不是手机"},
		{"第一帧不是 HELLO", proto.Move{DX: 1, DY: 1}, "不是 HELLO"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			readied := false
			cfg := Config{OnReady: func(proto.Hello) { readied = true }}
			phone, inj, errCh := startSession(t, context.Background(), cfg, true)
			phone.send(t, tc.first)
			err := waitErr(t, errCh)
			if !errors.Is(err, ErrHandshake) || !strings.Contains(err.Error(), tc.want) {
				t.Errorf("得到 %v，期望 ErrHandshake 且包含 %q", err, tc.want)
			}
			if readied {
				t.Error("握手失败时不应调用 OnReady")
			}
			if calls := inj.snapshot(); len(calls) != 0 {
				t.Errorf("握手失败时不应注入任何动作: %q", calls)
			}
			// 会话必须已经关闭连接。
			select {
			case <-phone.done:
			case <-time.After(5 * time.Second):
				t.Error("握手失败后连接没有关闭")
			}
		})
	}
}

func TestSessionHandshakeTimeout(t *testing.T) {
	cfg := Config{HandshakeTimeout: 60 * time.Millisecond}
	_, _, errCh := startSession(t, context.Background(), cfg, true) // 手机什么都不发
	start := time.Now()
	err := waitErr(t, errCh)
	if !errors.Is(err, ErrHandshake) || !strings.Contains(err.Error(), "没有收到手机的 HELLO") {
		t.Errorf("得到 %v", err)
	}
	if d := time.Since(start); d > 2*time.Second {
		t.Errorf("握手超时用了 %v", d)
	}
}

func TestSessionHeartbeatTimeout(t *testing.T) {
	cfg := Config{PingInterval: 20 * time.Millisecond, PongTimeout: 90 * time.Millisecond}
	phone, inj, errCh := startSession(t, context.Background(), cfg, false) // 收到 PING 不应答
	phone.hi(t)
	phone.send(t, proto.Button{Button: proto.ButtonLeft, Down: true})

	err := waitErr(t, errCh)
	if !errors.Is(err, ErrHeartbeat) {
		t.Fatalf("得到 %v，期望 ErrHeartbeat", err)
	}
	seqs := phone.pingSeqs()
	if len(seqs) < 2 {
		t.Fatalf("超时前只收到 %d 个 PING", len(seqs))
	}
	for i, seq := range seqs {
		if seq != uint32(i+1) {
			t.Fatalf("PING 序号应当从 1 递增，得到 %v", seqs)
		}
	}
	if got, want := inj.snapshot(), []string{"button 0 true", "button 0 false"}; !reflect.DeepEqual(got, want) {
		t.Errorf("心跳超时后按键应当被松开: %q", got)
	}
}

func TestSessionHeartbeatKeepsLinkAlive(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cfg := Config{PingInterval: 10 * time.Millisecond, PongTimeout: 80 * time.Millisecond}
	phone, _, errCh := startSession(t, ctx, cfg, true)
	phone.hi(t)

	// 远超过 PongTimeout 的时间里，只要手机在应答，连接就应当一直保持。
	select {
	case err := <-errCh:
		t.Fatalf("会话不应结束: %v", err)
	case <-time.After(400 * time.Millisecond):
	}
	if n := len(phone.pingSeqs()); n < 5 {
		t.Errorf("400 毫秒内只发了 %d 个 PING", n)
	}

	cancel()
	if err := waitErr(t, errCh); !errors.Is(err, context.Canceled) {
		t.Errorf("取消后应返回 context.Canceled，得到 %v", err)
	}
}

func TestSessionReleasesHeldButtonsOnCancel(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	phone, inj, errCh := startSession(t, ctx, Config{}, true)
	phone.hi(t)
	phone.send(t,
		proto.Button{Button: proto.ButtonLeft, Down: true},
		proto.Button{Button: proto.ButtonMiddle, Down: true},
		proto.Button{Button: proto.ButtonRight, Down: true},
		proto.Button{Button: proto.ButtonRight, Down: false},
	)
	waitFor(t, "按键事件到达", func() bool { return len(inj.snapshot()) == 4 })

	cancel()
	waitErr(t, errCh)
	got := inj.snapshot()[4:]
	want := []string{"button 0 false", "button 2 false"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("退出时补发的松开事件 %q，期望 %q", got, want)
	}
}

func TestSessionEndsOnMalformedFrame(t *testing.T) {
	phone, _, errCh := startSession(t, context.Background(), Config{}, true)
	phone.hi(t)
	if err := phone.writeRaw([]byte{0x03, proto.TypeMove, 0x01, 0x02}); err != nil { // MOVE 负载只有 2 字节
		t.Fatal(err)
	}
	err := waitErr(t, errCh)
	var me *proto.MalformedError
	if !errors.As(err, &me) {
		t.Errorf("得到 %v，期望 *proto.MalformedError", err)
	}
}
