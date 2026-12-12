package io.github.zhjx922.palmo.link

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 把零散到来的位移、滚动和按键变化攒成一份份 HID 报告。纯逻辑，可以从任意线程调用。
 *
 * - 位移和滚动先累加，按固定间隔成批发出，不足一个计数的零头留到下一份。
 * - 按键的每次变化单独占一份报告，先后顺序不变，相邻两次至少隔一个间隔。
 *   这样"按下后立刻松开"（比如轻点滚轮的中键）到了电脑那边仍然是完整的一次点击。
 * - 按键变化不受位移节流的限制，并且把之前攒着的位移一起带上，保证点在正确的位置。
 */
class HidReportQueue(private val intervalMs: Long = DEFAULT_INTERVAL_MS) {
    private var x = 0f
    private var y = 0f
    private var wheel = 0f
    private var pan = 0f

    /** 还没报告出去的按键状态，按发生的先后排列。 */
    private val transitions = ArrayDeque<Int>()

    /** 所有变化都生效之后的按键状态。 */
    private var latest = 0

    /** 电脑目前知道的按键状态。 */
    private var reported = 0
    private var lastReportMs = LONG_AGO
    private var lastTransitionMs = LONG_AGO

    val reportedButtons: Int
        @Synchronized get() = reported

    /** 位移，单位是鼠标计数，可以是小数。 */
    @Synchronized
    fun move(dx: Float, dy: Float) {
        x += dx
        y += dy
    }

    /** 滚动，单位是滚轮的格数，可以是小数。 */
    @Synchronized
    fun scroll(panNotches: Float, wheelNotches: Float) {
        pan += panNotches
        wheel += wheelNotches
    }

    /** [mask] 是 [HidReport] 里的按键位。重复的状态会被忽略。 */
    @Synchronized
    fun button(mask: Int, down: Boolean) {
        val next = if (down) latest or mask else latest and mask.inv()
        if (next == latest) return
        latest = next
        if (transitions.size >= MAX_TRANSITIONS) transitions.removeFirst()
        transitions.addLast(next)
    }

    /** 下一次该在什么时候调用 [poll]。没有待发的内容时返回 [NEVER]。 */
    @Synchronized
    fun nextPollMs(nowMs: Long): Long {
        var at = NEVER
        if (transitions.isNotEmpty()) at = max(nowMs, lastTransitionMs + intervalMs)
        if (hasWholeCounts()) {
            val motionAt = max(nowMs, lastReportMs + intervalMs)
            at = if (at == NEVER) motionAt else min(at, motionAt)
        }
        return at
    }

    /** 现在有该发的报告就写进 [out] 并返回 true。 */
    @Synchronized
    fun poll(nowMs: Long, out: ByteArray): Boolean {
        val buttonDue = transitions.isNotEmpty() && nowMs - lastTransitionMs >= intervalMs
        val motionDue = hasWholeCounts() && nowMs - lastReportMs >= intervalMs
        if (!buttonDue && !motionDue) return false

        val dx = x.toInt().coerceIn(-HidReport.MAX_MOVE, HidReport.MAX_MOVE)
        val dy = y.toInt().coerceIn(-HidReport.MAX_MOVE, HidReport.MAX_MOVE)
        val notches = wheel.toInt().coerceIn(-HidReport.MAX_WHEEL, HidReport.MAX_WHEEL)
        val panNotches = pan.toInt().coerceIn(-HidReport.MAX_WHEEL, HidReport.MAX_WHEEL)
        x -= dx
        y -= dy
        wheel -= notches
        pan -= panNotches
        if (buttonDue) {
            reported = transitions.removeFirst()
            lastTransitionMs = nowMs
        }
        lastReportMs = nowMs
        HidReport.encode(reported, dx, dy, notches, panNotches, out)
        return true
    }

    /** 连接断开时调用：丢掉没发出去的内容，按键状态归零。 */
    @Synchronized
    fun clear() {
        x = 0f
        y = 0f
        wheel = 0f
        pan = 0f
        transitions.clear()
        latest = 0
        reported = 0
        lastReportMs = LONG_AGO
        lastTransitionMs = LONG_AGO
    }

    private fun hasWholeCounts() = abs(x) >= 1f || abs(y) >= 1f || abs(wheel) >= 1f || abs(pan) >= 1f

    companion object {
        const val NEVER = -1L

        /** 蓝牙鼠标常见的上报间隔。发得更密只会在链路上排队，反而增加延迟。 */
        const val DEFAULT_INTERVAL_MS = 8L

        private const val MAX_TRANSITIONS = 64
        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
