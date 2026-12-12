//go:build darwin

// Package loginitem 管理“登录时自动启动”。它用的是 macOS 13 引入的 SMAppService，
// 只有程序以 .app 的形式运行时才有效。
package loginitem

/*
#cgo CFLAGS: -x objective-c -fobjc-arc
#cgo LDFLAGS: -framework Foundation -framework ServiceManagement
#import <Foundation/Foundation.h>
#import <ServiceManagement/ServiceManagement.h>
#include <stdlib.h>
#include <string.h>

// 返回 SMAppServiceStatus 的取值；系统版本太低时返回 -1。
static int vm_login_status(void) {
	if (@available(macOS 13.0, *)) {
		return (int)[[SMAppService mainAppService] status];
	}
	return -1;
}

// 成功返回 NULL，失败返回错误说明（调用方负责 free）。
static char *vm_login_set(int enabled) {
	if (@available(macOS 13.0, *)) {
		NSError *error = nil;
		SMAppService *service = [SMAppService mainAppService];
		BOOL ok = enabled ? [service registerAndReturnError:&error] : [service unregisterAndReturnError:&error];
		if (ok) {
			return NULL;
		}
		NSString *message = error.localizedDescription ?: @"unknown error";
		return strdup(message.UTF8String);
	}
	return strdup("requires macOS 13 or later");
}
*/
import "C"

import (
	"errors"
	"unsafe"
)

// SMAppServiceStatus 的取值。
const (
	statusNotRegistered    = 0
	statusEnabled          = 1
	statusRequiresApproval = 2
	statusNotFound         = 3
)

// Supported 报告这台电脑的系统能不能用这个功能（macOS 13 及以上）。
func Supported() bool {
	return C.vm_login_status() >= 0
}

// Enabled 报告本程序现在是不是登录项。
func Enabled() bool {
	return C.vm_login_status() == statusEnabled
}

// NeedsApproval 报告登录项是否已经登记、但被用户在系统设置里关掉了。
func NeedsApproval() bool {
	return C.vm_login_status() == statusRequiresApproval
}

// SetEnabled 把本程序加入或移出登录项。
func SetEnabled(on bool) error {
	flag := C.int(0)
	if on {
		flag = 1
	}
	msg := C.vm_login_set(flag)
	if msg == nil {
		return nil
	}
	defer C.free(unsafe.Pointer(msg))
	return errors.New(C.GoString(msg))
}
