//go:build darwin

package tray

// 状态窗口：菜单栏图标之外的另一个入口。
//
// 菜单栏放不下的图标会被系统藏起来（带刘海的屏幕上尤其常见），那时用户既看不到状态
// 也没法退出。所以再次打开本应用时弹出一个小窗口，把菜单里的东西都放在里面。
//
// Objective-C 代码直接写在下面的注释里而不是单独的 .m 文件：这个包和 systray 各带一个 .m
// 的话，链接时会重复引入同一个库，每次编译都多一条警告。

/*
#cgo CFLAGS: -x objective-c -fobjc-arc
#cgo LDFLAGS: -framework Cocoa
#include <stdlib.h>

#import <Cocoa/Cocoa.h>

// 这两个函数在 panel_export_darwin.go 里用 Go 实现。
extern void vmReopened(void);
extern void vmPanelClosed(int action, int login, int autoLaunch);

@interface VMPanelController : NSObject
- (void)handleReopen:(NSAppleEventDescriptor *)event withReplyEvent:(NSAppleEventDescriptor *)reply;
@end

@implementation VMPanelController
- (void)handleReopen:(NSAppleEventDescriptor *)event withReplyEvent:(NSAppleEventDescriptor *)reply {
	vmReopened();
}
@end

static VMPanelController *controller = nil;
static BOOL panelShowing = NO;

// 在主线程上执行一段代码。
//
// 不用 dispatch_async(dispatch_get_main_queue(), …)：主队列是串行的，状态窗口的模态循环
// 如果跑在主队列的任务里，窗口关掉之前队列里后面的任务（包括“关掉这个窗口”）都轮不到。
// 直接交给主线程的运行循环就没有这个问题，窗口开着时也照常执行。
static void vm_on_main(void (^block)(void)) {
	CFRunLoopPerformBlock(CFRunLoopGetMain(), kCFRunLoopCommonModes, block);
	CFRunLoopWakeUp(CFRunLoopGetMain());
}

// 程序已经在运行时用户再次打开它，系统会发来一个“重新打开”事件。
static void vm_install_reopen_handler(void) {
	vm_on_main(^{
		if (controller != nil) {
			return;
		}
		controller = [[VMPanelController alloc] init];
		[[NSAppleEventManager sharedAppleEventManager] setEventHandler:controller
		                                                   andSelector:@selector(handleReopen:withReplyEvent:)
		                                                 forEventClass:kCoreEventClass
		                                                    andEventID:kAEReopenApplication];
	});
}

// 菜单栏图标现在看不看得见：1 看得见，0 被藏起来了，-1 还没有图标。不能在主线程上调用。
static int vm_status_item_visible(void) {
	__block int result = -1;
	dispatch_sync(dispatch_get_main_queue(), ^{
		for (NSWindow *window in [NSApp windows]) {
			if ([NSStringFromClass([window class]) isEqualToString:@"NSStatusBarWindow"]) {
				result = (window.occlusionState & NSWindowOcclusionStateVisible) ? 1 : 0;
			}
		}
	});
	return result;
}

// 弹出状态窗口。窗口关闭后通过 vmPanelClosed 把用户的选择告诉 Go 那边。
static void vm_show_panel(const char *title, const char *text, int hasLogin, int loginOn, int autoOn, int needsPermission) {
	NSString *titleString = [NSString stringWithUTF8String:title];
	NSString *textString = [NSString stringWithUTF8String:text];
	vm_on_main(^{
		if (panelShowing) {
			[NSApp activateIgnoringOtherApps:YES];
			return;
		}
		panelShowing = YES;

		NSAlert *alert = [[NSAlert alloc] init];
		alert.messageText = titleString;
		alert.informativeText = textString;
		[alert addButtonWithTitle:@"好"];
		[alert addButtonWithTitle:@"退出助手"];
		if (needsPermission) {
			[alert addButtonWithTitle:@"打开辅助功能设置"];
		}

		NSButton *autoBox = [NSButton checkboxWithTitle:@"插上手机时自动打开手机上的 App" target:nil action:nil];
		autoBox.state = autoOn ? NSControlStateValueOn : NSControlStateValueOff;
		NSButton *loginBox = nil;
		NSMutableArray<NSView *> *rows = [NSMutableArray array];
		if (hasLogin) {
			loginBox = [NSButton checkboxWithTitle:@"登录时自动启动" target:nil action:nil];
			loginBox.state = loginOn ? NSControlStateValueOn : NSControlStateValueOff;
			[rows addObject:loginBox];
		}
		[rows addObject:autoBox];
		NSStackView *stack = [NSStackView stackViewWithViews:rows];
		stack.orientation = NSUserInterfaceLayoutOrientationVertical;
		stack.alignment = NSLayoutAttributeLeading;
		stack.spacing = 8;
		NSSize fitting = stack.fittingSize;
		stack.frame = NSMakeRect(0, 0, MAX(fitting.width, 260), fitting.height);
		alert.accessoryView = stack;

		[NSApp activateIgnoringOtherApps:YES];
		NSModalResponse response = [alert runModal];
		panelShowing = NO;
		if (response == NSModalResponseAbort) {
			return; // 程序正在退出，窗口是被 vm_stop_app 关掉的，不是用户的选择
		}

		int action = 0;
		if (response == NSAlertSecondButtonReturn) {
			action = 1;
		} else if (response == NSAlertThirdButtonReturn) {
			action = 2;
		}
		int login = (loginBox != nil && loginBox.state == NSControlStateValueOn) ? 1 : 0;
		int autoLaunch = (autoBox.state == NSControlStateValueOn) ? 1 : 0;
		vmPanelClosed(action, login, autoLaunch);
	});
}

// 让主事件循环结束，systray 的 Run 随之返回。可以重复调用。
//
// 不用 systray 自带的 Quit：状态窗口开着的时候，它发出的 stop: 只会结束那个窗口的事件循环，
// 主循环还在，程序就退不掉了；而且它只能调用一次，没法补救。
static void vm_stop_app(void) {
	vm_on_main(^{
		if (panelShowing) {
			[NSApp abortModal]; // 先关掉窗口，主循环留给下一次调用
		} else {
			[NSApp stop:nil];
		}
		// 这两个调用都只是做个标记，要等循环处理下一个事件时才生效，补一个空事件把它唤醒
		NSEvent *event = [NSEvent otherEventWithType:NSEventTypeApplicationDefined
		                                    location:NSZeroPoint
		                               modifierFlags:0
		                                   timestamp:0
		                                windowNumber:0
		                                     context:nil
		                                     subtype:0
		                                       data1:0
		                                       data2:0];
		[NSApp postEvent:event atStart:YES];
	});
}
*/
import "C"

import "unsafe"

func stopApp() {
	C.vm_stop_app()
}

func installReopenHandler() {
	C.vm_install_reopen_handler()
}

// statusItemVisible 报告菜单栏图标是否看得见：1 看得见，0 被系统藏起来了，-1 还没有图标。
func statusItemVisible() int {
	return int(C.vm_status_item_visible())
}

func showPanel(title, text string, hasLogin, loginOn, autoOn, needsPermission bool) {
	cTitle, cText := C.CString(title), C.CString(text)
	defer C.free(unsafe.Pointer(cTitle))
	defer C.free(unsafe.Pointer(cText))
	C.vm_show_panel(cTitle, cText, cBool(hasLogin), cBool(loginOn), cBool(autoOn), cBool(needsPermission))
}

func cBool(v bool) C.int {
	if v {
		return 1
	}
	return 0
}
