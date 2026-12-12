//go:build !darwin

package tray

import "fyne.io/systray"

// 状态窗口目前只有 macOS 的实现。

func stopApp()                                                                      { systray.Quit() }
func installReopenHandler()                                                         {}
func statusItemVisible() int                                                        { return 1 }
func showPanel(title, text string, hasLogin, loginOn, autoOn, needsPermission bool) {}
