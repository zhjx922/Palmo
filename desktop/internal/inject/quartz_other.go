//go:build !darwin

package inject

import (
	"context"
	"errors"
)

// 真实注入目前只有 macOS 实现。这个文件让其余代码在别的系统上也能编译和跑测试。

var errUnsupported = errors.New("鼠标事件注入目前只支持 macOS")

// QuartzOptions 是 NewQuartz 的可选参数。
type QuartzOptions struct {
	WheelLines int
}

// Quartz 在非 macOS 系统上不可用。
type Quartz struct {
	*pointer
}

// NewQuartz 在非 macOS 系统上总是失败。
func NewQuartz(QuartzOptions) (*Quartz, error) {
	return nil, errUnsupported
}

// PostEventAllowed 在非 macOS 系统上总是 false。
func PostEventAllowed() bool { return false }

// WatchPermission 在非 macOS 系统上总是 false。
func (q *Quartz) WatchPermission(context.Context, func(format string, args ...any)) bool {
	return false
}

// OpenAccessibilitySettings 在非 macOS 系统上不可用。
func OpenAccessibilitySettings() error { return errUnsupported }

// CursorPosition 在非 macOS 系统上不可用。
func CursorPosition() (x, y float64, err error) {
	return 0, 0, errUnsupported
}
