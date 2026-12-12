package session

import (
	"context"
	"errors"
	"strings"
	"sync"
	"time"

	"github.com/zhjx922/Palmo/desktop/internal/adb"
	"github.com/zhjx922/Palmo/desktop/internal/inject"
	"github.com/zhjx922/Palmo/desktop/internal/proto"
)

// DefaultEndpoint 是手机 App 监听的设备侧服务名。
const DefaultEndpoint = "localabstract:palmo"

// LaunchAppCommand 是在手机上打开 App 的 shell 命令。
const LaunchAppCommand = "am start -n io.github.zhjx922.palmo/.MainActivity"

// Manager 让“插上手机就能用”成立：保证 adb 服务在运行，监听手机插拔，对每台已授权的
// 手机不断尝试打开到 App 的数据流，连上后运行会话，断开后自动重连。
type Manager struct {
	// ADB 是 adb 服务客户端，nil 表示用默认地址。
	ADB *adb.Client
	// Injector 接收所有会话的指针动作。
	Injector inject.Injector
	// Endpoint 是设备侧服务名，空表示 DefaultEndpoint。
	Endpoint string
	// Serial 非空时只连接这个序列号的手机。
	Serial string
	// Session 是每条连接的参数；其中的 OnReady 会在 Manager 自己的日志之后被调用。
	Session Config
	// RetryInterval 是 App 没在运行时重试打开数据流的间隔，默认 1 秒。
	RetryInterval time.Duration
	// OnPhone 在一台手机连上（connected 为 true，name 是手机报的名字）和断开时调用，可以为 nil。
	OnPhone func(serial, name string, connected bool)
	// AutoLaunch 不为 nil 且返回 true 时，手机插上后发现 App 没开，就替用户打开它。
	// 每次插上只试一次：之后用户自己关掉 App，不会被反复拉起来。
	AutoLaunch func() bool
	// Logf 输出用户可见的日志，Debugf 输出调试日志，都可以为 nil。
	Logf   func(format string, args ...any)
	Debugf func(format string, args ...any)
}

func (m *Manager) logf(format string, args ...any) {
	if m.Logf != nil {
		m.Logf(format, args...)
	}
}

func (m *Manager) debugf(format string, args ...any) {
	if m.Debugf != nil {
		m.Debugf(format, args...)
	}
}

func (m *Manager) client() *adb.Client {
	if m.ADB != nil {
		return m.ADB
	}
	return &adb.Client{}
}

func (m *Manager) endpoint() string {
	if m.Endpoint != "" {
		return m.Endpoint
	}
	return DefaultEndpoint
}

func (m *Manager) retryInterval() time.Duration {
	if m.RetryInterval > 0 {
		return m.RetryInterval
	}
	return time.Second
}

// Run 一直运行到 ctx 结束，返回前会等所有会话退出。
func (m *Manager) Run(ctx context.Context) error {
	client := m.client()
	var wg sync.WaitGroup
	defer wg.Wait()

	lastProblem := "" // 同一个问题只提示一次，避免每秒刷屏
	problem := func(msg string) {
		if msg != lastProblem {
			m.logf("%s", msg)
			lastProblem = msg
		}
	}

	for ctx.Err() == nil {
		if err := client.EnsureServer(ctx); err != nil {
			if ctx.Err() != nil {
				break
			}
			problem("adb 服务不可用：" + err.Error())
			sleep(ctx, 2*m.retryInterval())
			continue
		}

		workers := map[string]context.CancelFunc{}
		warned := map[string]bool{}
		first := true
		for devices, err := range client.TrackDevices(ctx) {
			if err != nil {
				problem(err.Error() + "，稍后重试")
				break
			}
			lastProblem = ""
			if first {
				first = false
				m.announceWaiting(devices)
			}
			m.reconcile(ctx, &wg, workers, warned, devices)
		}
		for _, cancel := range workers {
			cancel()
		}
		sleep(ctx, m.retryInterval())
	}
	return ctx.Err()
}

// announceWaiting 在启动时还看不到要连接的手机的情况下提示一句，免得用户对着空白日志等。
func (m *Manager) announceWaiting(devices []adb.Device) {
	for _, d := range devices {
		if m.Serial == "" || d.Serial == m.Serial {
			return
		}
	}
	if m.Serial != "" {
		m.logf("等待手机 %s 通过数据线连接…", m.Serial)
		return
	}
	m.logf("等待手机通过数据线连接…")
}

// reconcile 让正在服务的手机集合与最新的设备列表一致。
func (m *Manager) reconcile(ctx context.Context, wg *sync.WaitGroup, workers map[string]context.CancelFunc, warned map[string]bool, devices []adb.Device) {
	online := map[string]bool{}
	for _, d := range devices {
		if m.Serial != "" && d.Serial != m.Serial {
			continue
		}
		switch d.State {
		case adb.StateDevice:
			online[d.Serial] = true
			delete(warned, d.Serial)
		case adb.StateUnauthorized:
			if !warned[d.Serial] {
				warned[d.Serial] = true
				m.logf("手机 %s 还没有授权这台电脑调试，请在手机弹出的「允许 USB 调试」对话框里点允许", d.Serial)
			}
		default:
			m.debugf("手机 %s 状态为 %s，暂不连接", d.Serial, d.State)
		}
	}
	for serial, cancel := range workers {
		if !online[serial] {
			cancel()
			delete(workers, serial)
			m.logf("手机 %s 已拔出或不可用", serial)
		}
	}
	for serial := range online {
		if _, ok := workers[serial]; ok {
			continue
		}
		workerCtx, cancel := context.WithCancel(ctx)
		workers[serial] = cancel
		wg.Add(1)
		go func() {
			defer wg.Done()
			m.serve(workerCtx, serial)
		}()
	}
}

// serve 负责一台手机：反复尝试打开数据流并运行会话，直到 ctx 结束（手机拔出或程序退出）。
func (m *Manager) serve(ctx context.Context, serial string) {
	client := m.client()
	waiting := false  // 已经提示过“等待 App 启动”
	lastFailure := "" // 上一次没连成的原因，重复时只进调试日志
	mayLaunch := true // 这次插上之后还没试过自动打开 App，也还没连上过
	for ctx.Err() == nil {
		conn, err := client.Open(ctx, serial, m.endpoint())
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			var refused *adb.ServerError
			switch {
			case errors.As(err, &refused) && refused.Msg == "closed":
				// adb 对“设备侧没有程序在监听”的回答，也就是 App 还没打开。
				if !waiting {
					waiting = true
					m.logf("已发现手机 %s，等待手机上的「掌驭」App 打开…", serial)
				}
				if mayLaunch && m.AutoLaunch != nil && m.AutoLaunch() {
					mayLaunch = false
					m.launchApp(ctx, client, serial)
				}
			case err.Error() != lastFailure:
				lastFailure = err.Error()
				m.logf("暂时连不上手机 %s：%v", serial, err)
			}
			m.debugf("打开 %s 的 %s 失败：%v", serial, m.endpoint(), err)
			sleep(ctx, m.retryInterval())
			continue
		}

		ready := false
		cfg := m.Session
		if cfg.Debugf == nil {
			cfg.Debugf = m.Debugf
		}
		userOnReady := cfg.OnReady
		cfg.OnReady = func(peer proto.Hello) {
			ready = true
			m.logf("已连接 %s（%s）", peer.Name, serial)
			if m.OnPhone != nil {
				m.OnPhone(serial, peer.Name, true)
			}
			if userOnReady != nil {
				userOnReady(peer)
			}
		}
		started := time.Now()
		err = Run(ctx, conn, m.Injector, cfg)
		if ready {
			mayLaunch = false
			if m.OnPhone != nil {
				m.OnPhone(serial, "", false)
			}
		}
		if ctx.Err() != nil {
			if ready {
				m.logf("与手机 %s 的连接已关闭", serial)
			}
			return
		}
		switch {
		case ready:
			m.logf("与手机 %s 的连接断开：%v", serial, err)
			lastFailure = ""
			waiting = false
			if time.Since(started) > m.retryInterval() {
				continue // 用了一阵之后才断的：马上重试一次，连不上再按间隔等
			}
		case err.Error() != lastFailure:
			lastFailure = err.Error()
			m.logf("手机 %s 上有程序在监听，但没能建立连接：%v", serial, err)
		default:
			m.debugf("手机 %s 连接仍然失败：%v", serial, err)
		}
		sleep(ctx, m.retryInterval())
	}
}

// launchApp 让手机打开 App。失败只记日志：接下来照常等 App 出现。
func (m *Manager) launchApp(ctx context.Context, client *adb.Client, serial string) {
	out, err := client.Shell(ctx, serial, LaunchAppCommand)
	out = strings.TrimSpace(out)
	switch {
	case ctx.Err() != nil:
	case err != nil:
		m.logf("没能让手机 %s 自动打开 App：%v", serial, err)
	case strings.Contains(out, "Error"):
		// am 找不到这个 Activity 时退出码仍然是 0，只能看输出
		m.logf("没能让手机 %s 自动打开 App，手机上可能还没有安装「掌驭」", serial)
		m.debugf("am start 的输出：%s", out)
	default:
		m.logf("已让手机 %s 打开「掌驭」App", serial)
		m.debugf("am start 的输出：%s", out)
	}
}

// sleep 等待 d 或 ctx 结束。
func sleep(ctx context.Context, d time.Duration) {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
	case <-timer.C:
	}
}
