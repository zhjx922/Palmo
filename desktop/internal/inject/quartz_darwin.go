//go:build darwin

package inject

/*
#cgo LDFLAGS: -framework ApplicationServices -framework CoreFoundation
#include <ApplicationServices/ApplicationServices.h>

// 事件源用 HID 系统状态：合成事件会带上真实键盘当前的修饰键，
// 所以按住 Command 再用手机点击，效果和真鼠标一样。
static CGEventSourceRef vm_source(void) {
	static CGEventSourceRef src = NULL;
	if (src == NULL) {
		src = CGEventSourceCreate(kCGEventSourceStateHIDSystemState);
	}
	return src;
}

static int vm_cursor(double *x, double *y) {
	CGEventRef e = CGEventCreate(NULL);
	if (e == NULL) {
		return 0;
	}
	CGPoint p = CGEventGetLocation(e);
	CFRelease(e);
	*x = p.x;
	*y = p.y;
	return 1;
}

// 把每块活动显示器的 x、y、宽、高依次写进 out，返回显示器数量。
static int vm_displays(double *out, int max) {
	CGDirectDisplayID ids[32];
	uint32_t n = 0;
	if (max > 32) {
		max = 32;
	}
	if (CGGetActiveDisplayList((uint32_t)max, ids, &n) != kCGErrorSuccess) {
		return 0;
	}
	for (uint32_t i = 0; i < n; i++) {
		CGRect r = CGDisplayBounds(ids[i]);
		out[i * 4 + 0] = r.origin.x;
		out[i * 4 + 1] = r.origin.y;
		out[i * 4 + 2] = r.size.width;
		out[i * 4 + 3] = r.size.height;
	}
	return (int)n;
}

static void vm_post_mouse(int type, double x, double y, int button, long long clicks, long long dx, long long dy) {
	CGEventRef e = CGEventCreateMouseEvent(vm_source(), (CGEventType)type, CGPointMake(x, y), (CGMouseButton)button);
	if (e == NULL) {
		return;
	}
	CGEventSetIntegerValueField(e, kCGMouseEventClickState, clicks);
	CGEventSetIntegerValueField(e, kCGMouseEventDeltaX, dx);
	CGEventSetIntegerValueField(e, kCGMouseEventDeltaY, dy);
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

// 用非变参的 CGEventCreateScrollWheelEvent2：cgo 调不了 C 的变参函数。
static void vm_post_scroll(int unit, int vertical, int horizontal) {
	CGEventRef e = CGEventCreateScrollWheelEvent2(vm_source(), (CGScrollEventUnit)unit, 2, vertical, horizontal, 0);
	if (e == NULL) {
		return;
	}
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

// 系统设置里的“连按速度”，读不到时返回 0。
static double vm_double_click_interval(void) {
	double v = 0;
	CFPropertyListRef p = CFPreferencesCopyAppValue(CFSTR("com.apple.mouse.doubleClickThreshold"), kCFPreferencesAnyApplication);
	if (p != NULL) {
		if (CFGetTypeID(p) == CFNumberGetTypeID()) {
			CFNumberGetValue((CFNumberRef)p, kCFNumberDoubleType, &v);
		}
		CFRelease(p);
	}
	return v;
}

static int vm_post_allowed(void) {
	return (AXIsProcessTrusted() || CGPreflightPostEventAccess()) ? 1 : 0;
}

static void vm_request_post_access(void) {
	CGRequestPostEventAccess();
}
*/
import "C"

import (
	"context"
	"errors"
	"os/exec"
	"time"
)

const accessibilitySettingsURL = "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"

// permissionPollInterval 是等待授权期间复查权限的间隔。
const permissionPollInterval = 2 * time.Second

// QuartzOptions 是 NewQuartz 的可选参数。
type QuartzOptions struct {
	// WheelLines 是滚轮每格滚动的行数，不大于 0 时取 DefaultWheelLines。
	WheelLines int
}

// Quartz 通过 CoreGraphics 的 Quartz Event Services 注入真实的鼠标事件。
type Quartz struct {
	*pointer
}

// NewQuartz 创建真实注入器。创建本身不需要权限；没有「辅助功能」权限时，
// 发出的事件会被系统丢弃，见 WatchPermission。
func NewQuartz(opts QuartzOptions) (*Quartz, error) {
	interval := time.Duration(float64(C.vm_double_click_interval()) * float64(time.Second))
	return &Quartz{pointer: newPointer(quartzBackend{}, time.Now, opts.WheelLines, interval)}, nil
}

// PostEventAllowed 报告本进程现在能否注入事件，即是否已获得「辅助功能」权限。
func PostEventAllowed() bool {
	return C.vm_post_allowed() != 0
}

// WatchPermission 检查「辅助功能」权限。已授权时立即返回 true。未授权时输出提示，
// 触发系统的授权弹窗，打开系统设置的对应页面（只打开一次），然后定期复查，
// 直到用户完成授权（返回 true）或 ctx 结束（返回 false）。它不会让程序退出。
func (q *Quartz) WatchPermission(ctx context.Context, logf func(format string, args ...any)) bool {
	if PostEventAllowed() {
		return true
	}
	logf("尚未获得「辅助功能」权限，鼠标事件暂时不会生效。")
	logf("请在「系统设置 → 隐私与安全性 → 辅助功能」里打开本程序的开关（从终端运行时，要打开的是终端应用）。")
	logf("已为你打开该设置页；授权后本程序会自动检测到，不需要重新启动。")
	C.vm_request_post_access()
	if err := OpenAccessibilitySettings(); err != nil {
		logf("打开系统设置失败：%v", err)
	}
	ticker := time.NewTicker(permissionPollInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return false
		case <-ticker.C:
			if PostEventAllowed() {
				logf("已获得「辅助功能」权限，鼠标事件开始生效。")
				return true
			}
		}
	}
}

// OpenAccessibilitySettings 打开系统设置里的「辅助功能」页面。
func OpenAccessibilitySettings() error {
	return exec.Command("/usr/bin/open", accessibilitySettingsURL).Start()
}

// CursorPosition 返回光标当前位置，单位 pt，原点在主显示器左上角。读取不需要任何权限。
func CursorPosition() (x, y float64, err error) {
	p, ok := quartzBackend{}.cursor()
	if !ok {
		return 0, 0, errors.New("读取光标位置失败")
	}
	return p.x, p.y, nil
}

type quartzBackend struct{}

func (quartzBackend) cursor() (point, bool) {
	var x, y C.double
	if C.vm_cursor(&x, &y) == 0 {
		return point{}, false
	}
	return point{float64(x), float64(y)}, true
}

func (quartzBackend) displays() []rect {
	const max = 32
	var buf [max * 4]C.double
	n := int(C.vm_displays(&buf[0], max))
	out := make([]rect, n)
	for i := range out {
		out[i] = rect{
			x: float64(buf[i*4+0]),
			y: float64(buf[i*4+1]),
			w: float64(buf[i*4+2]),
			h: float64(buf[i*4+3]),
		}
	}
	return out
}

func (quartzBackend) postMouse(ev mouseEvent) {
	typ, button := quartzMouseEvent(ev.kind, ev.button)
	C.vm_post_mouse(C.int(typ), C.double(ev.pos.x), C.double(ev.pos.y), C.int(button),
		C.longlong(ev.clicks), C.longlong(ev.dx), C.longlong(ev.dy))
}

func (quartzBackend) postScrollPixels(vertical, horizontal int32) {
	C.vm_post_scroll(C.int(C.kCGScrollEventUnitPixel), C.int(vertical), C.int(horizontal))
}

func (quartzBackend) postScrollLines(vertical, horizontal int32) {
	C.vm_post_scroll(C.int(C.kCGScrollEventUnitLine), C.int(vertical), C.int(horizontal))
}

// quartzMouseEvent 把内部的事件种类和按键换算成 CGEventType 和 CGMouseButton。
func quartzMouseEvent(kind mouseKind, button int) (typ, cgButton int) {
	switch button {
	case ButtonRight:
		cgButton = int(C.kCGMouseButtonRight)
	case ButtonMiddle:
		cgButton = int(C.kCGMouseButtonCenter)
	default:
		cgButton = int(C.kCGMouseButtonLeft)
	}
	switch kind {
	case kindDown:
		switch button {
		case ButtonRight:
			typ = int(C.kCGEventRightMouseDown)
		case ButtonMiddle:
			typ = int(C.kCGEventOtherMouseDown)
		default:
			typ = int(C.kCGEventLeftMouseDown)
		}
	case kindUp:
		switch button {
		case ButtonRight:
			typ = int(C.kCGEventRightMouseUp)
		case ButtonMiddle:
			typ = int(C.kCGEventOtherMouseUp)
		default:
			typ = int(C.kCGEventLeftMouseUp)
		}
	default:
		switch button {
		case ButtonLeft:
			typ = int(C.kCGEventLeftMouseDragged)
		case ButtonRight:
			typ = int(C.kCGEventRightMouseDragged)
		case ButtonMiddle:
			typ = int(C.kCGEventOtherMouseDragged)
		default:
			typ = int(C.kCGEventMouseMoved)
		}
	}
	return typ, cgButton
}
