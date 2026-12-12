// palmo 是「掌驭」的 Mac 助手：通过 adb 通道接收手机 App 发来的指针动作，
// 注入为本机的鼠标事件。
//
// 用法：
//
//	palmo [选项]     运行助手，直到按 Ctrl-C
//	palmo cursor     输出光标当前位置 "x y"（单位 pt）
//	palmo version    输出版本号
//	palmo login-item [on|off]    查看或设置登录时自动启动（要用 .app 里的可执行文件运行）
//
// 从 Palmo.app 启动时没有终端，它会常驻菜单栏，日志写到
// ~/Library/Logs/Palmo/palmo.log。
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/zhjx922/Palmo/desktop/internal/adb"
	"github.com/zhjx922/Palmo/desktop/internal/config"
	"github.com/zhjx922/Palmo/desktop/internal/inject"
	"github.com/zhjx922/Palmo/desktop/internal/loginitem"
	"github.com/zhjx922/Palmo/desktop/internal/session"
	"github.com/zhjx922/Palmo/desktop/internal/tray"
)

// version 由打包脚本在编译时填入。
var version = "dev"

func main() {
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "cursor":
			os.Exit(runCursor())
		case "version":
			fmt.Println(version)
			return
		case "login-item":
			os.Exit(runLoginItem(os.Args[2:]))
		}
	}
	os.Exit(run())
}

func runCursor() int {
	x, y, err := inject.CursorPosition()
	if err != nil {
		fmt.Fprintln(os.Stderr, "palmo:", err)
		return 1
	}
	fmt.Printf("%.1f %.1f\n", x, y)
	return 0
}

// runLoginItem 查看或设置“登录时自动启动”。菜单栏图标被系统藏起来时，这是另一个入口。
func runLoginItem(args []string) int {
	if !inAppBundle() {
		fmt.Fprintln(os.Stderr, "palmo: 登录项登记的是整个应用，请用 Palmo.app/Contents/MacOS/Palmo 来运行这条命令")
		return 1
	}
	if !loginitem.Supported() {
		fmt.Fprintln(os.Stderr, "palmo: 登录时自动启动需要 macOS 13 或更高版本")
		return 1
	}
	if len(args) > 1 || (len(args) == 1 && args[0] != "on" && args[0] != "off") {
		fmt.Fprintln(os.Stderr, "用法：palmo login-item [on|off]")
		return 2
	}
	if len(args) == 1 {
		if err := loginitem.SetEnabled(args[0] == "on"); err != nil {
			fmt.Fprintln(os.Stderr, "palmo: 设置失败：", err)
			return 1
		}
	}
	switch {
	case loginitem.Enabled():
		fmt.Println("on")
	case loginitem.NeedsApproval():
		fmt.Println("off（已登记，但在「系统设置 → 通用 → 登录项」里被关掉了）")
	default:
		fmt.Println("off")
	}
	return 0
}

func run() int {
	var (
		dryRun     = flag.Bool("dry-run", false, "只打印收到的事件，不注入鼠标动作（不需要「辅助功能」权限）")
		verbose    = flag.Bool("v", false, "输出调试日志")
		serial     = flag.String("serial", "", "只连接这个序列号的手机（默认连接所有已授权的手机）")
		endpoint   = flag.String("endpoint", session.DefaultEndpoint, "手机 App 监听的 adb 服务名，如 tcp:27183")
		wheelLines = flag.Int("wheel-lines", inject.DefaultWheelLines, "滚轮每格滚动的行数")
		adbPath    = flag.String("adb", "", "adb 可执行文件路径，只在需要启动 adb 服务时使用（默认自动查找）")
		menuBar    = flag.Bool("menubar", inAppBundle(), "常驻菜单栏运行（从 Palmo.app 启动时默认如此）")
	)
	flag.Usage = func() {
		out := flag.CommandLine.Output()
		fmt.Fprintln(out, "用法：")
		fmt.Fprintln(out, "  palmo [选项]    运行助手，直到按 Ctrl-C")
		fmt.Fprintln(out, "  palmo cursor    输出光标当前位置 \"x y\"（单位 pt）")
		fmt.Fprintln(out, "  palmo version   输出版本号")
		fmt.Fprintln(out, "  palmo login-item [on|off]    查看或设置登录时自动启动（要用 .app 里的可执行文件运行）")
		fmt.Fprintln(out, "选项：")
		flag.PrintDefaults()
	}
	flag.Parse()
	if flag.NArg() > 0 {
		fmt.Fprintf(os.Stderr, "palmo: 不认识的参数 %q\n", flag.Arg(0))
		flag.Usage()
		return 2
	}
	if *wheelLines <= 0 {
		fmt.Fprintln(os.Stderr, "palmo: --wheel-lines 必须大于 0")
		return 2
	}

	// dry-run 只是在终端里看事件，不进菜单栏
	asMenuBar := *menuBar && !*dryRun

	var logOut io.Writer = os.Stderr
	logPath := ""
	if asMenuBar {
		if f, path, err := openLogFile(); err == nil {
			defer f.Close()
			logOut = io.MultiWriter(os.Stderr, f)
			logPath = path
		}
	}
	logger := log.New(logOut, "", log.LstdFlags|log.Lmicroseconds)
	logf := logger.Printf
	debugf := func(format string, args ...any) {
		if *verbose {
			logger.Printf("[调试] "+format, args...)
		}
	}

	// 手机上的 App 同一时刻只接受一个助手。两个助手同时运行会互相把对方挤掉，
	// 表现为每秒断一次，所以只允许一个。
	release, err := acquireInstanceLock()
	if errors.Is(err, errAlreadyRunning) {
		logf("已经有一个掌驭助手在运行（看看菜单栏），这一个不再启动")
		return 1
	}
	if err != nil {
		debugf("没能建立单实例锁，继续运行：%v", err)
	} else {
		defer release()
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	manager := &session.Manager{
		ADB:      &adb.Client{ADBPath: *adbPath},
		Endpoint: *endpoint,
		Serial:   *serial,
		Session:  session.Config{Name: computerName()},
		Logf:     logf,
		Debugf:   debugf,
	}
	debugf("版本 %s，本机名称 %q，设备侧服务 %s", version, manager.Session.Name, *endpoint)

	if *dryRun {
		dry := inject.NewDryRun(logf)
		manager.Injector = dry
		logf("掌驭助手已启动（dry-run：只打印事件，不会移动光标）")
		manager.Run(ctx)
		dry.Flush()
		logf("已退出")
		return 0
	}

	quartz, err := inject.NewQuartz(inject.QuartzOptions{WheelLines: *wheelLines})
	if err != nil {
		fmt.Fprintln(os.Stderr, "palmo:", err)
		return 1
	}
	manager.Injector = quartz
	logf("掌驭助手 %s 已启动", version)

	if !asMenuBar {
		// 没有权限时不退出：一边提示用户去授权，一边照常等手机连接。
		go quartz.WatchPermission(ctx, logf)
		manager.Run(ctx)
		logf("已退出")
		return 0
	}

	runMenuBar(ctx, stop, manager, quartz, logPath, logf)
	logf("已退出")
	return 0
}

// runMenuBar 以菜单栏程序的方式运行，直到用户点“退出”或收到终止信号。必须在主协程里调用。
func runMenuBar(ctx context.Context, quit func(), manager *session.Manager, quartz *inject.Quartz, logPath string, logf func(string, ...any)) {
	store := openConfig(logf)

	opts := tray.Options{
		Version:    version,
		AutoLaunch: store.Get().AutoLaunchPhoneApp,
		OnAutoLaunch: func(on bool) {
			if err := store.Update(func(c *config.Config) { c.AutoLaunchPhoneApp = on }); err != nil {
				logf("%v", err)
			}
		},
		OnOpenAccessibility: func() {
			if err := inject.OpenAccessibilitySettings(); err != nil {
				logf("打开系统设置失败：%v", err)
			}
		},
		OnQuit:            quit,
		HiddenIconNoticed: store.Get().HiddenIconNoticed,
		OnHiddenIconNoticed: func() {
			if err := store.Update(func(c *config.Config) { c.HiddenIconNoticed = true }); err != nil {
				logf("%v", err)
			}
		},
		Logf: logf,
	}
	// 登录项登记的是整个 .app，直接运行可执行文件时没有东西可登记
	if inAppBundle() && loginitem.Supported() {
		opts.LoginItem = &tray.LoginItem{
			Enabled: loginitem.Enabled,
			Set: func(on bool) error {
				err := loginitem.SetEnabled(on)
				if err == nil && on && loginitem.NeedsApproval() {
					logf("登录项需要在「系统设置 → 通用 → 登录项」里允许")
					exec.Command("/usr/bin/open", "x-apple.systempreferences:com.apple.LoginItems-Settings.extension").Start()
				}
				return err
			},
		}
	}
	if logPath != "" {
		opts.OnOpenLog = func() {
			if err := exec.Command("/usr/bin/open", logPath).Start(); err != nil {
				logf("打开日志失败：%v", err)
			}
		}
	}
	menu := tray.New(opts)

	manager.OnPhone = menu.SetPhone
	manager.AutoLaunch = func() bool { return store.Get().AutoLaunchPhoneApp }

	menu.SetPermission(inject.PostEventAllowed())
	go func() {
		if quartz.WatchPermission(ctx, logf) {
			menu.SetPermission(true)
		}
	}()

	done := make(chan struct{})
	go func() {
		defer close(done)
		manager.Run(ctx)
		menu.Quit()
	}()
	menu.Run()
	quit() // 菜单栏循环因为别的原因结束时，也让后台的连接退出
	<-done
}

// openConfig 读取设置。读不到时用默认值继续运行。
func openConfig(logf func(string, ...any)) *config.Store {
	path := "config.json"
	if dir, err := config.Dir(); err == nil {
		path = filepath.Join(dir, "config.json")
	}
	store, err := config.Open(path)
	if err != nil {
		logf("%v", err)
	}
	return store
}

// inAppBundle 报告本程序是不是从 .app 里启动的。
func inAppBundle() bool {
	exe, err := os.Executable()
	if err != nil {
		return false
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		exe = resolved
	}
	return isBundleExecutable(exe)
}

func isBundleExecutable(path string) bool {
	dir := filepath.Dir(path)
	return filepath.Base(dir) == "MacOS" &&
		filepath.Base(filepath.Dir(dir)) == "Contents" &&
		strings.HasSuffix(filepath.Dir(filepath.Dir(dir)), ".app")
}

// maxLogBytes：日志超过这个大小就在下次启动时换一个新文件，旧的留一份。
const maxLogBytes = 1 << 20

// openLogFile 打开 ~/Library/Logs/Palmo/palmo.log 用于追加。
func openLogFile() (*os.File, string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return nil, "", err
	}
	return openLogFileIn(filepath.Join(home, "Library", "Logs", "Palmo"))
}

func openLogFileIn(dir string) (*os.File, string, error) {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, "", err
	}
	path := filepath.Join(dir, "palmo.log")
	if info, err := os.Stat(path); err == nil && info.Size() > maxLogBytes {
		os.Rename(path, path+".1")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
	if err != nil {
		return nil, "", err
	}
	return f, path, nil
}

var errAlreadyRunning = errors.New("已经有一个助手在运行")

// acquireInstanceLock 抢占单实例锁。锁是一个被 flock 锁住的文件，进程退出（包括崩溃）时
// 系统会自动释放，不会留下陈旧的锁。
func acquireInstanceLock() (release func(), err error) {
	dir, err := config.Dir()
	if err != nil {
		return nil, err
	}
	return lockFile(filepath.Join(dir, "palmo.lock"))
}

func lockFile(path string) (release func(), err error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return nil, err
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_RDWR, 0o644)
	if err != nil {
		return nil, err
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		if errors.Is(err, syscall.EWOULDBLOCK) {
			return nil, errAlreadyRunning
		}
		return nil, err
	}
	return func() { f.Close() }, nil
}

// maxNameBytes 是发给手机显示的本机名称的字节上限。
const maxNameBytes = 64

// computerName 返回给手机显示的本机名称：优先用系统设置里的“电脑名称”，
// 取不到时退回主机名。
func computerName() string {
	name := ""
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if out, err := exec.CommandContext(ctx, "/usr/sbin/scutil", "--get", "ComputerName").Output(); err == nil {
		name = strings.TrimSpace(string(out))
	}
	if name == "" {
		if host, err := os.Hostname(); err == nil {
			name = strings.TrimSuffix(host, ".local")
		}
	}
	if name == "" {
		name = "Mac"
	}
	return truncateUTF8(name, maxNameBytes)
}

// truncateUTF8 把 s 截到不超过 max 字节，且不截断多字节字符。
func truncateUTF8(s string, max int) string {
	if len(s) <= max {
		return s
	}
	for max > 0 && !utf8.RuneStart(s[max]) {
		max--
	}
	return s[:max]
}
