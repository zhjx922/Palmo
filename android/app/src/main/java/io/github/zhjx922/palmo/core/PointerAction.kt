package io.github.zhjx922.palmo.core

enum class MouseButton(val code: Int) { LEFT(0), RIGHT(1), MIDDLE(2) }

/** 位移来自哪种输入方式。两者的"一毫米"含义不同，换算成光标位移时各用各的灵敏度。 */
enum class MotionSource { TOUCHPAD, DESK }

/**
 * 输入层（触摸板手势、桌面惯性追踪）产出的指针动作。
 *
 * 位移一律用物理毫米表示，由链路层决定怎么换算：数据线模式由手机端做加速后换成屏幕点，
 * 蓝牙模式换成 HID 计数后交给 macOS 自己加速。
 */
sealed interface PointerAction {
    /** 相对位移：手指或手机实际走过的毫米数，+x 向右，+y 向下。[dtMs] 是这段位移经历的时间。 */
    data class Move(val dxMm: Float, val dyMm: Float, val dtMs: Float, val source: MotionSource) : PointerAction

    data class Button(val button: MouseButton, val down: Boolean) : PointerAction

    /** 平滑滚动：内容应当移动的方向和手指行程（毫米），+x 内容向右，+y 内容向下。 */
    data class Scroll(val dxMm: Float, val dyMm: Float) : PointerAction

    /** 滚轮整格，符号含义同 [Scroll]。 */
    data class Wheel(val dx: Int, val dy: Int) : PointerAction
}

fun interface PointerSink {
    fun send(action: PointerAction)
}
