//go:build darwin

package tray

import "C"

// 下面两个函数由 Objective-C 在主线程上调用，所以只往带缓冲的通道里放一下就返回，
// 绝不能阻塞界面。

//export vmReopened
func vmReopened() {
	select {
	case reopened <- struct{}{}:
	default:
	}
}

//export vmPanelClosed
func vmPanelClosed(action, login, autoLaunch C.int) {
	select {
	case panelResults <- panelResult{action: int(action), login: login != 0, autoLaunch: autoLaunch != 0}:
	default:
	}
}
