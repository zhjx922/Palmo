// Package tray 是助手在菜单栏里的图标和菜单。
package tray

import (
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"fyne.io/systray"

	"github.com/zhjx922/Palmo/desktop/internal/icon"
)

// LoginItem 是“登录时自动启动”的开关。
type LoginItem struct {
	Enabled func() bool
	Set     func(on bool) error
}

// Options 是菜单需要的初始状态和回调。回调都在后台协程里被调用。
type Options struct {
	// Version 显示在菜单第一行。
	Version string
	// AutoLaunch 是“插上手机时自动打开 App”的初始状态，OnAutoLaunch 在用户切换它时调用。
	AutoLaunch   bool
	OnAutoLaunch func(on bool)
	// LoginItem 为 nil 时不显示“登录时自动启动”（比如不是以 .app 的形式运行）。
	LoginItem *LoginItem
	// OnOpenAccessibility 在用户点了缺少权限的提示时调用。
	OnOpenAccessibility func()
	// OnOpenLog 为 nil 时不显示“查看日志”。
	OnOpenLog func()
	// OnQuit 在用户点了“退出”时调用。它应当让程序开始退出，最终调用 Quit。
	OnQuit func()
	// HiddenIconNoticed 为 false 时，如果启动后发现菜单栏图标被系统藏起来了，就主动弹一次
	// 状态窗口告诉用户，并调用 OnHiddenIconNoticed 记下已经说过。
	HiddenIconNoticed   bool
	OnHiddenIconNoticed func()
	Logf                func(format string, args ...any)
}

// 状态窗口里的按钮。
const (
	panelOK = iota
	panelQuit
	panelAccessibility
)

type panelResult struct {
	action            int
	login, autoLaunch bool
}

// 一个进程里只有一个菜单栏图标，这两个通道跟着进程走。
var (
	reopened     = make(chan struct{}, 1)
	panelResults = make(chan panelResult, 1)
)

// hiddenIconCheckDelay 是启动后多久检查图标有没有被藏起来。系统摆放图标需要一点时间。
const hiddenIconCheckDelay = 2 * time.Second

// Tray 是菜单栏图标。SetPhone 和 SetPermission 可以在任意协程、任意时刻调用，
// 包括 Run 之前。
type Tray struct {
	opts Options

	mu         sync.Mutex
	phones     map[string]string // 序列号 -> 手机名
	permission bool

	changed  chan struct{}
	done     chan struct{} // Run 返回后关闭
	quitOnce sync.Once
}

// stopRetryInterval 是退出时重复叫停事件循环的间隔，见 Quit。
const stopRetryInterval = 200 * time.Millisecond

func New(opts Options) *Tray {
	if opts.Logf == nil {
		opts.Logf = func(string, ...any) {}
	}
	return &Tray{
		opts:       opts,
		phones:     map[string]string{},
		permission: true,
		changed:    make(chan struct{}, 1),
		done:       make(chan struct{}),
	}
}

// Run 显示图标并处理菜单事件，直到 Quit 被调用。必须在主协程里调用。
func (t *Tray) Run() {
	systray.Run(t.onReady, nil)
	close(t.done)
}

// Quit 让 Run 返回。可以在任意协程调用，也可以重复调用。
func (t *Tray) Quit() {
	t.quitOnce.Do(func() {
		go func() {
			// 一次叫停不一定够：事件循环可能还没开始跑，或者状态窗口正开着（第一次只关掉窗口）。
			// 所以一直叫到 Run 真的返回为止。
			for {
				stopApp()
				select {
				case <-t.done:
					return
				case <-time.After(stopRetryInterval):
				}
			}
		}()
	})
}

// SetPhone 记录一台手机连上或断开。签名和 session.Manager.OnPhone 一致。
func (t *Tray) SetPhone(serial, name string, connected bool) {
	t.mu.Lock()
	if connected {
		t.phones[serial] = name
	} else {
		delete(t.phones, serial)
	}
	t.mu.Unlock()
	t.notify()
}

// SetPermission 记录有没有「辅助功能」权限。没有的时候菜单里会多一行提示。
func (t *Tray) SetPermission(granted bool) {
	t.mu.Lock()
	t.permission = granted
	t.mu.Unlock()
	t.notify()
}

func (t *Tray) notify() {
	select {
	case t.changed <- struct{}{}:
	default: // 已经有一次刷新在排队，它会读到最新状态
	}
}

// PanelText 返回状态窗口里的说明文字。
func PanelText(names []string, permission, iconHidden bool) string {
	lines := []string{StatusText(names) + "。"}
	if !permission {
		lines = append(lines, "还没有「辅助功能」权限，手机发来的动作暂时不会生效。")
	}
	if iconHidden {
		lines = append(lines, "菜单栏上的图标太多，本程序的图标被系统藏起来了。需要查看状态或退出时，再打开一次本应用就能看到这个窗口。")
	}
	return strings.Join(lines, "\n\n")
}

// StatusText 返回菜单里那行连接状态的文字。
func StatusText(names []string) string {
	switch len(names) {
	case 0:
		return "未连接手机"
	case 1:
		return "已连接：" + names[0]
	default:
		return fmt.Sprintf("已连接 %d 台手机", len(names))
	}
}

func (t *Tray) snapshot() (names []string, permission bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	for _, name := range t.phones {
		names = append(names, name)
	}
	sort.Strings(names)
	return names, t.permission
}

func (t *Tray) onReady() {
	idleIcon := icon.PNG(icon.MenuBar(false))
	connectedIcon := icon.PNG(icon.MenuBar(true))
	systray.SetTooltip("掌驭助手")

	title := "掌驭助手"
	if t.opts.Version != "" {
		title += " " + t.opts.Version
	}
	systray.AddMenuItem(title, "").Disable()
	status := systray.AddMenuItem(StatusText(nil), "")
	status.Disable()
	permission := systray.AddMenuItem("⚠️ 还没有「辅助功能」权限，点这里去开启…", "没有这个权限，手机发来的动作不会生效")
	permission.Hide()
	systray.AddSeparator()

	var login *systray.MenuItem
	var loginClicks chan struct{}
	if t.opts.LoginItem != nil {
		login = systray.AddMenuItemCheckbox("登录时自动启动", "", t.opts.LoginItem.Enabled())
		loginClicks = login.ClickedCh
	}
	auto := systray.AddMenuItemCheckbox("插上手机时自动打开手机上的 App", "", t.opts.AutoLaunch)
	systray.AddSeparator()

	var logClicks chan struct{}
	if t.opts.OnOpenLog != nil {
		logClicks = systray.AddMenuItem("查看日志", "").ClickedCh
	}
	quit := systray.AddMenuItem("退出", "")

	render := func() {
		names, granted := t.snapshot()
		status.SetTitle(StatusText(names))
		if len(names) > 0 {
			systray.SetTemplateIcon(connectedIcon, connectedIcon)
		} else {
			systray.SetTemplateIcon(idleIcon, idleIcon)
		}
		if granted {
			permission.Hide()
		} else {
			permission.Show()
		}
	}
	render()

	loginEnabled := func() bool { return t.opts.LoginItem != nil && t.opts.LoginItem.Enabled() }
	setLogin := func(want bool) {
		if err := t.opts.LoginItem.Set(want); err != nil {
			t.opts.Logf("设置登录时自动启动失败：%v", err)
		}
		// 以系统实际的状态为准：用户可能在系统设置里拦下了它
		setChecked(login, t.opts.LoginItem.Enabled())
	}
	setAuto := func(want bool) {
		setChecked(auto, want)
		if t.opts.OnAutoLaunch != nil {
			t.opts.OnAutoLaunch(want)
		}
	}
	openPanel := func(iconHidden bool) {
		names, granted := t.snapshot()
		showPanel(title, PanelText(names, granted, iconHidden), t.opts.LoginItem != nil, loginEnabled(), auto.Checked(), !granted)
	}

	installReopenHandler()
	hiddenCheck := time.After(hiddenIconCheckDelay)
	if t.opts.HiddenIconNoticed {
		hiddenCheck = nil
	}

	go func() {
		for {
			select {
			case <-t.done:
				return
			case <-t.changed:
				render()
			case <-reopened:
				openPanel(statusItemVisible() == 0)
			case <-hiddenCheck:
				if statusItemVisible() == 0 {
					t.opts.Logf("菜单栏放不下本程序的图标，改用窗口提示")
					openPanel(true)
					if t.opts.OnHiddenIconNoticed != nil {
						t.opts.OnHiddenIconNoticed()
					}
				}
			case r := <-panelResults:
				if t.opts.LoginItem != nil && r.login != loginEnabled() {
					setLogin(r.login)
				}
				if r.autoLaunch != auto.Checked() {
					setAuto(r.autoLaunch)
				}
				switch r.action {
				case panelQuit:
					if t.opts.OnQuit != nil {
						t.opts.OnQuit()
					} else {
						t.Quit()
					}
				case panelAccessibility:
					if t.opts.OnOpenAccessibility != nil {
						t.opts.OnOpenAccessibility()
					}
				}
			case <-permission.ClickedCh:
				if t.opts.OnOpenAccessibility != nil {
					t.opts.OnOpenAccessibility()
				}
			case <-loginClicks:
				setLogin(!login.Checked())
			case <-auto.ClickedCh:
				setAuto(!auto.Checked())
			case <-logClicks:
				t.opts.OnOpenLog()
			case <-quit.ClickedCh:
				if t.opts.OnQuit != nil {
					t.opts.OnQuit()
				} else {
					t.Quit()
				}
			}
		}
	}()
}

func setChecked(item *systray.MenuItem, on bool) {
	if on {
		item.Check()
	} else {
		item.Uncheck()
	}
}
