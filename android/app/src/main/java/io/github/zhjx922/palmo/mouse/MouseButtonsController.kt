package io.github.zhjx922.palmo.mouse

import io.github.zhjx922.palmo.core.MouseButton
import io.github.zhjx922.palmo.core.PointerAction
import io.github.zhjx922.palmo.core.PointerSink
import io.github.zhjx922.palmo.touchpad.ScrollInertia
import io.github.zhjx922.palmo.touchpad.WakeScheduler
import kotlin.math.abs

data class MouseButtonSettings(
    /** 左手模式：左右两块按键的功能对调。 */
    val leftHanded: Boolean = false,
    /** 内容跟着手指走。 */
    val naturalScroll: Boolean = true,
)

/**
 * 标准鼠标模式的屏幕按键：左右两块按键加中间的滚轮条。
 *
 * 纯逻辑，不依赖 Android 类。宿主把每个触点落在哪个区域告诉它，坐标用毫米，时间用毫秒。
 * 一根手指从按下到抬起始终属于它落下时的区域，按住按键后滑到别处也不会松开。
 */
class MouseButtonsController(
    private val sink: PointerSink,
    private val scheduler: WakeScheduler,
    private val feedback: Feedback,
    private val settings: () -> MouseButtonSettings = { MouseButtonSettings() },
) {
    /** 屏幕上的区域。握持区是手掌搭着的地方，里面的触摸一律忽略。 */
    enum class Zone { LEFT_KEY, RIGHT_KEY, WHEEL, GRIP }

    interface Feedback {
        /**
         * 手指即将按下或松开按键。惯性追踪要在这一刻做点击防抖，
         * 所以它在按键事件发出之前调用。[event] 是事件名，录制数据时用。
         */
        fun impact(event: String)

        /** 震动反馈。[strong] 为真是按下那种较重的一下，否则是松开或滚轮过格的轻响。 */
        fun haptic(strong: Boolean)

        /** 按键的按下状态或滚轮位置变了，需要重画。 */
        fun changed()
    }

    private class Pointer(val id: Int, val zone: Zone, val downMs: Long, var y: Float) {
        val startY = y
        var scrolling = false
        var lastMs = downMs
    }

    private val pointers = ArrayList<Pointer>(4)
    private val holders = IntArray(2)
    private val sent = arrayOfNulls<MouseButton>(2)
    private val inertia = ScrollInertia()
    private var detent = 0f
    private var lastTickMs = 0L

    /** 左右两块按键当前是否按着，画界面用。 */
    val leftKeyPressed: Boolean get() = holders[0] > 0
    val rightKeyPressed: Boolean get() = holders[1] > 0

    /** 有手指按在滚轮条上，画界面用。 */
    val wheelTouched: Boolean get() = pointers.any { it.zone == Zone.WHEEL }

    /** 滚轮条上的刻度偏移（毫米），跟着手指和惯性走，画界面用。 */
    var wheelOffsetMm = 0f
        private set

    fun onDown(timeMs: Long, id: Int, zone: Zone, yMm: Float) {
        pointers.removeAll { it.id == id }
        // 滚轮条同一时间只认一根手指
        val effective = if (zone == Zone.WHEEL && pointers.any { it.zone == Zone.WHEEL }) Zone.GRIP else zone
        pointers.add(Pointer(id, effective, timeMs, yMm))
        when (effective) {
            Zone.LEFT_KEY -> pressKey(0)
            Zone.RIGHT_KEY -> pressKey(1)
            Zone.WHEEL -> {
                inertia.stop()
                reschedule()
                feedback.changed()
            }
            Zone.GRIP -> {}
        }
    }

    fun onMove(timeMs: Long, id: Int, yMm: Float) {
        val p = pointers.firstOrNull { it.id == id } ?: return
        if (p.zone != Zone.WHEEL) return
        val dy = yMm - p.y
        val dt = (timeMs - p.lastMs).coerceAtLeast(1L).toFloat()
        p.y = yMm
        p.lastMs = timeMs
        if (!p.scrolling) {
            // 超过起步距离才算滚动；起步这一下只定基准，不把攒下的距离一次甩出去
            if (abs(yMm - p.startY) < WHEEL_SLOP_MM) return
            p.scrolling = true
            detent = 0f
            inertia.begin(timeMs)
            return
        }
        if (dy == 0f) return
        inertia.track(timeMs, 0f, dy, dt)
        scroll(timeMs, dy, haptic = true)
    }

    /** [canceled] 表示这根手指被系统判定为误触（比如手掌），按键照常松开，但不算一次点击。 */
    fun onUp(timeMs: Long, id: Int, canceled: Boolean = false) {
        val index = pointers.indexOfFirst { it.id == id }
        if (index < 0) return
        val p = pointers.removeAt(index)
        when (p.zone) {
            Zone.LEFT_KEY -> releaseKey(0, canceled)
            Zone.RIGHT_KEY -> releaseKey(1, canceled)
            Zone.WHEEL -> when {
                canceled -> {}
                p.scrolling -> {
                    inertia.release(timeMs)
                    inertia.start(timeMs)
                    reschedule()
                }
                timeMs - p.downMs <= WHEEL_TAP_MAX_MS -> {
                    feedback.impact("middle_click")
                    sink.send(PointerAction.Button(MouseButton.MIDDLE, true))
                    sink.send(PointerAction.Button(MouseButton.MIDDLE, false))
                    feedback.haptic(strong = true)
                }
            }
            Zone.GRIP -> {}
        }
        if (p.zone == Zone.WHEEL) feedback.changed()
    }

    /** 整个触摸序列被系统取消，或者界面要消失了：松开所有按着的键。 */
    fun onCancel() {
        pointers.clear()
        feedback.changed()
        inertia.stop()
        reschedule()
        for (side in 0..1) {
            if (holders[side] > 0) {
                holders[side] = 1
                releaseKey(side, canceled = true)
            }
        }
    }

    /** 宿主在 [WakeScheduler.wakeAt] 指定的时刻回调。 */
    fun onWake(nowMs: Long) {
        // 惯性滚动时不震：手已经离开了，震动只会干扰位移传感器
        if (inertia.step(nowMs)) scroll(nowMs, inertia.stepY, haptic = false)
        reschedule()
    }

    private fun pressKey(side: Int) {
        holders[side]++
        if (holders[side] != 1) return
        val button = buttonFor(side)
        sent[side] = button
        feedback.impact(if (button == MouseButton.LEFT) "left_down" else "right_down")
        sink.send(PointerAction.Button(button, true))
        feedback.haptic(strong = true)
        feedback.changed()
    }

    private fun releaseKey(side: Int, canceled: Boolean) {
        if (holders[side] == 0) return
        holders[side]--
        if (holders[side] != 0) return
        // 松开的一定是按下时发出去的那个键，即使中途改了左手模式
        val button = sent[side] ?: buttonFor(side)
        sent[side] = null
        if (!canceled) feedback.impact(if (button == MouseButton.LEFT) "left_up" else "right_up")
        sink.send(PointerAction.Button(button, false))
        if (!canceled) feedback.haptic(strong = false)
        feedback.changed()
    }

    private fun buttonFor(side: Int): MouseButton {
        val leftSide = side == 0
        return if (leftSide != settings().leftHanded) MouseButton.LEFT else MouseButton.RIGHT
    }

    private fun scroll(timeMs: Long, dyFinger: Float, haptic: Boolean) {
        val sign = if (settings().naturalScroll) 1f else -1f
        sink.send(PointerAction.Scroll(0f, dyFinger * sign))
        wheelOffsetMm = (wheelOffsetMm + dyFinger) % DETENT_MM
        if (haptic) {
            // 每滚过一格轻震一下，模拟滚轮的段落感；滚得很快时不必每格都震
            detent += dyFinger
            if (abs(detent) >= DETENT_MM) {
                detent %= DETENT_MM
                if (timeMs - lastTickMs >= MIN_TICK_INTERVAL_MS) {
                    lastTickMs = timeMs
                    feedback.impact("wheel_tick")
                    feedback.haptic(strong = false)
                }
            }
        }
        feedback.changed()
    }

    private fun reschedule() {
        val next = inertia.nextTickMs
        if (next == Long.MAX_VALUE) scheduler.cancelWake() else scheduler.wakeAt(next)
    }

    companion object {
        /** 手指在滚轮条上移动超过这么远才开始滚动，否则抬起时算轻点（中键）。 */
        const val WHEEL_SLOP_MM = 1.2f
        const val WHEEL_TAP_MAX_MS = 250L
        /** 滚轮一格对应的手指行程。 */
        const val DETENT_MM = 4f
        private const val MIN_TICK_INTERVAL_MS = 30L
    }
}
