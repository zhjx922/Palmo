// Package session 负责与手机 App 的连接：单条连接的握手、心跳和事件分发（本文件），
// 以及发现手机、建立连接、断线重连（manager.go）。
package session

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/inject"
	"github.com/zhjx922/Palmo/desktop/internal/proto"
)

var (
	// ErrHandshake 表示握手没有完成：对端没发 HELLO、版本不一致，或者对端不是手机 App。
	ErrHandshake = errors.New("握手失败")
	// ErrHeartbeat 表示手机超过时限没有应答心跳。
	ErrHeartbeat = errors.New("心跳超时")
)

// Config 是一条连接的参数。时间项为零时取协议规定的默认值。
type Config struct {
	// Name 是本机名称，握手时发给手机显示。
	Name string
	// HandshakeTimeout 是等待手机 HELLO 的时限，默认 2 秒。
	HandshakeTimeout time.Duration
	// PingInterval 是发送心跳的间隔，默认 1 秒。
	PingInterval time.Duration
	// PongTimeout 是多久收不到心跳应答就判定断开，默认 3 秒。
	PongTimeout time.Duration
	// OnReady 在握手成功后调用一次，参数是手机发来的 HELLO。
	OnReady func(peer proto.Hello)
	// Debugf 输出调试日志，可以为 nil。
	Debugf func(format string, args ...any)
}

func (c Config) withDefaults() Config {
	if c.HandshakeTimeout <= 0 {
		c.HandshakeTimeout = 2 * time.Second
	}
	if c.PingInterval <= 0 {
		c.PingInterval = time.Second
	}
	if c.PongTimeout <= 0 {
		c.PongTimeout = 3 * time.Second
	}
	if c.Debugf == nil {
		c.Debugf = func(string, ...any) {}
	}
	return c
}

// Run 驱动一条已经打开的连接直到它结束，返回结束的原因；它总是会关闭 conn。
// ctx 取消时返回 ctx 的错误。无论以何种方式结束，还按着的按键都会被松开，
// 不会因为断线而留下一个卡住的拖拽。
func Run(ctx context.Context, conn net.Conn, inj inject.Injector, cfg Config) error {
	cfg = cfg.withDefaults()
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()

	err := run(ctx, conn, inj, cfg)
	if ctx.Err() != nil {
		// 连接是被取消关掉的，读写错误只是表象。
		return context.Cause(ctx)
	}
	return err
}

func run(ctx context.Context, conn net.Conn, inj inject.Injector, cfg Config) error {
	reader := proto.NewReader(conn)
	peer, err := handshake(conn, reader, cfg)
	if err != nil {
		return err
	}
	if cfg.OnReady != nil {
		cfg.OnReady(peer)
	}

	hb := &heartbeat{conn: conn, cfg: cfg}
	hb.lastPong.Store(time.Now().UnixNano())
	pingCtx, stopPing := context.WithCancel(ctx)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		hb.run(pingCtx)
	}()
	defer func() {
		stopPing()
		conn.Close() // 心跳协程可能正卡在写操作上，先关连接它才能立刻退出
		wg.Wait()
	}()

	var held [3]bool
	defer func() {
		for button, down := range held {
			if down {
				inj.Button(button, false)
			}
		}
	}()

	var moves, others int
	started := time.Now()
	defer func() {
		pongs, avgMs, maxMs := hb.rttStats()
		cfg.Debugf("会话结束：持续 %.1f 秒，MOVE %d 帧，其他事件 %d 帧，跳过未知帧 %d 个；心跳应答 %d 次，往返平均 %.1f 毫秒、最大 %.1f 毫秒",
			time.Since(started).Seconds(), moves, others, reader.Skipped, pongs, avgMs, maxMs)
	}()

	for {
		f, err := reader.Next()
		if err != nil {
			if cause := hb.failure(); cause != nil {
				return cause
			}
			if errors.Is(err, io.EOF) {
				return errors.New("手机端关闭了连接")
			}
			return err
		}
		switch m := f.(type) {
		case proto.Move:
			dx, dy := m.Points()
			inj.Move(dx, dy)
			moves++
		case proto.Button:
			if int(m.Button) >= len(held) {
				cfg.Debugf("忽略未知按键编号 %d", m.Button)
				continue
			}
			held[m.Button] = m.Down
			inj.Button(int(m.Button), m.Down)
			others++
		case proto.Scroll:
			if m.Notch {
				inj.Wheel(int(m.DX), int(m.DY))
			} else {
				dx, dy := m.Points()
				inj.Scroll(dx, dy)
			}
			others++
		case proto.Pong:
			hb.onPong(m.Seq)
		default:
			// 重复的 HELLO、手机发来的 PING：协议没有定义它们的含义，忽略。
		}
	}
}

// handshake 发送本端 HELLO 并等待手机的 HELLO。
func handshake(conn net.Conn, reader *proto.Reader, cfg Config) (proto.Hello, error) {
	hello, err := proto.Encode(proto.Hello{Ver: proto.Version, Role: proto.RoleDesktop, Name: cfg.Name})
	if err != nil {
		return proto.Hello{}, err
	}
	conn.SetDeadline(time.Now().Add(cfg.HandshakeTimeout))
	defer conn.SetDeadline(time.Time{})

	if _, err := conn.Write(hello); err != nil {
		return proto.Hello{}, fmt.Errorf("%w：发送 HELLO 出错：%v", ErrHandshake, err)
	}
	f, err := reader.Next()
	if err != nil {
		var ne net.Error
		if errors.As(err, &ne) && ne.Timeout() {
			return proto.Hello{}, fmt.Errorf("%w：%v 内没有收到手机的 HELLO", ErrHandshake, cfg.HandshakeTimeout)
		}
		return proto.Hello{}, fmt.Errorf("%w：等待手机的 HELLO 时出错：%v", ErrHandshake, err)
	}
	peer, ok := f.(proto.Hello)
	if !ok {
		return proto.Hello{}, fmt.Errorf("%w：第一帧不是 HELLO（类型 0x%02x）", ErrHandshake, f.Type())
	}
	if peer.Ver != proto.Version {
		return proto.Hello{}, fmt.Errorf("%w：手机端协议版本是 %d，本程序是 %d，请把两端更新到同一版本", ErrHandshake, peer.Ver, proto.Version)
	}
	if peer.Role != proto.RolePhone {
		return proto.Hello{}, fmt.Errorf("%w：对端不是手机 App（端类型 %d）", ErrHandshake, peer.Role)
	}
	return peer, nil
}

// heartbeat 每隔 PingInterval 发一个 PING，并在 PongTimeout 内收不到应答时关闭连接。
type heartbeat struct {
	conn net.Conn
	cfg  Config

	lastPong atomic.Int64 // 最近一次收到 PONG（或握手完成）的时刻，UnixNano
	pingSeq  atomic.Uint32
	pingAt   atomic.Int64 // 最近一个 PING 的发送时刻，UnixNano
	firstRTT sync.Once

	mu       sync.Mutex
	err      error
	rttCount int
	rttSum   time.Duration
	rttMax   time.Duration
}

func (h *heartbeat) run(ctx context.Context) {
	ticker := time.NewTicker(h.cfg.PingInterval)
	defer ticker.Stop()
	buf := make([]byte, 0, 8)
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
		if silent := time.Since(time.Unix(0, h.lastPong.Load())); silent > h.cfg.PongTimeout {
			h.fail(fmt.Errorf("%w：手机已经 %.1f 秒没有应答", ErrHeartbeat, silent.Seconds()))
			return
		}
		seq := h.pingSeq.Add(1)
		buf, _ = proto.Append(buf[:0], proto.Ping{Seq: seq})
		h.pingAt.Store(time.Now().UnixNano())
		h.conn.SetWriteDeadline(time.Now().Add(h.cfg.PongTimeout))
		if _, err := h.conn.Write(buf); err != nil {
			if ctx.Err() == nil {
				h.fail(fmt.Errorf("发送心跳出错：%w", err))
			}
			return
		}
	}
}

// fail 记下失败原因并关闭连接，读循环随即因读错误退出并取走这个原因。
func (h *heartbeat) fail(err error) {
	h.mu.Lock()
	if h.err == nil {
		h.err = err
	}
	h.mu.Unlock()
	h.conn.Close()
}

func (h *heartbeat) failure() error {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.err
}

func (h *heartbeat) onPong(seq uint32) {
	now := time.Now().UnixNano()
	h.lastPong.Store(now)
	if seq != h.pingSeq.Load() {
		return // 迟到的应答，不拿来算往返时间
	}
	rtt := time.Duration(now - h.pingAt.Load())
	h.mu.Lock()
	h.rttCount++
	h.rttSum += rtt
	h.rttMax = max(h.rttMax, rtt)
	h.mu.Unlock()
	h.firstRTT.Do(func() {
		h.cfg.Debugf("心跳往返 %.1f 毫秒", millis(rtt))
	})
}

// rttStats 返回心跳往返时间的统计：应答次数、平均和最大毫秒数。
func (h *heartbeat) rttStats() (count int, avgMs, maxMs float64) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.rttCount == 0 {
		return 0, 0, 0
	}
	return h.rttCount, millis(h.rttSum) / float64(h.rttCount), millis(h.rttMax)
}

func millis(d time.Duration) float64 {
	return float64(d) / float64(time.Millisecond)
}
