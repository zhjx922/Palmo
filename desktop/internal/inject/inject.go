// Package inject 把手机发来的指针动作变成本机的鼠标事件。
package inject

// 按键编号，与通信协议里 BUTTON 帧的取值一致。
const (
	ButtonLeft   = 0
	ButtonRight  = 1
	ButtonMiddle = 2
)

// DefaultWheelLines 是滚轮每格对应的滚动行数。
const DefaultWheelLines = 3

// Injector 接收指针动作。实现必须允许多个协程并发调用。
type Injector interface {
	// Move 把光标相对移动 (dxPt, dyPt)，单位 pt，+x 向右，+y 向下。
	Move(dxPt, dyPt float64)
	// Button 按下或松开一个按键。重复的按下或松开应当被忽略。
	Button(button int, down bool)
	// Scroll 平滑滚动。参数是内容位移，单位 pt：+x 内容向右，+y 内容向下。
	Scroll(dxPt, dyPt float64)
	// Wheel 按滚轮整格滚动，方向约定与 Scroll 相同。
	Wheel(dx, dy int)
}

// ButtonName 返回按键的中文名，日志用。
func ButtonName(button int) string {
	switch button {
	case ButtonLeft:
		return "左键"
	case ButtonRight:
		return "右键"
	case ButtonMiddle:
		return "中键"
	default:
		return "未知按键"
	}
}
