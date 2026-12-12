//go:build !darwin

// Package loginitem 管理“登录时自动启动”，目前只有 macOS 的实现。
package loginitem

import "errors"

func Supported() bool     { return false }
func Enabled() bool       { return false }
func NeedsApproval() bool { return false }

func SetEnabled(on bool) error {
	return errors.New("这个系统上还不支持登录时自动启动")
}
