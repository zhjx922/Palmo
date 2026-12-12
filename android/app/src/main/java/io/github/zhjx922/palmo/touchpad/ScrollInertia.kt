package io.github.zhjx922.palmo.touchpad

import kotlin.math.exp
import kotlin.math.hypot

/**
 * 惯性滚动：跟踪手指滚动的速度，松手后让滚动按指数衰减慢慢停下。
 * 触摸板的双指滚动和鼠标模式的滚轮条共用。纯计算，位移单位毫米，时间单位毫秒。
 */
class ScrollInertia {
    /** 惯性滚动是否正在进行。 */
    var active = false
        private set

    /** 最近一次 [step] 走出的位移。 */
    var stepX = 0f
        private set
    var stepY = 0f
        private set

    /** 下一步惯性滚动应该在什么时刻执行；没有在滚时是 [Long.MAX_VALUE]。 */
    val nextTickMs: Long get() = if (active) lastTickMs + TICK_MS else Long.MAX_VALUE

    // 速度单位 mm/ms
    private var vx = 0f
    private var vy = 0f
    private var lastMoveMs = 0L
    private var lastTickMs = 0L

    /** 手指开始一次新的滚动。 */
    fun begin(timeMs: Long) {
        vx = 0f
        vy = 0f
        lastMoveMs = timeMs
    }

    /** 手指又滚了一小步，距上一步 [dtMs]。 */
    fun track(timeMs: Long, dx: Float, dy: Float, dtMs: Float) {
        val alpha = 1f - exp(-dtMs / VELOCITY_TAU_MS)
        vx += (dx / dtMs - vx) * alpha
        vy += (dy / dtMs - vy) * alpha
        lastMoveMs = timeMs
    }

    /** 手指离开。停住之后才抬起的不应该有惯性。 */
    fun release(timeMs: Long) {
        if (timeMs - lastMoveMs > MAX_PAUSE_MS) clearVelocity()
    }

    fun clearVelocity() {
        vx = 0f
        vy = 0f
    }

    /** 以手指离开时的速度开始惯性滚动。速度太小就不滚，返回 false。 */
    fun start(timeMs: Long): Boolean {
        val speed = hypot(vx, vy)
        if (speed < MIN_SPEED) return false
        if (speed > MAX_SPEED) {
            val scale = MAX_SPEED / speed
            vx *= scale
            vy *= scale
        }
        lastTickMs = timeMs
        active = true
        return true
    }

    /** 推进到 [nowMs]。返回 true 时 [stepX]、[stepY] 是这一步要滚的位移。 */
    fun step(nowMs: Long): Boolean {
        if (!active) return false
        val dt = (nowMs - lastTickMs).toFloat()
        if (dt <= 0f) return false
        lastTickMs = nowMs
        // 速度按指数衰减，这段时间走过的距离是速度曲线的积分
        val decay = exp(-dt / TAU_MS)
        val distancePerSpeed = TAU_MS * (1f - decay)
        stepX = vx * distancePerSpeed
        stepY = vy * distancePerSpeed
        vx *= decay
        vy *= decay
        if (hypot(vx, vy) < STOP_SPEED) active = false
        return true
    }

    fun stop() {
        active = false
    }

    private companion object {
        const val VELOCITY_TAU_MS = 30f
        /** 最后一次滚动之后停了这么久才抬手，就不触发惯性。 */
        const val MAX_PAUSE_MS = 60L
        const val MIN_SPEED = 0.05f
        const val MAX_SPEED = 1.5f
        const val STOP_SPEED = 0.003f
        const val TAU_MS = 350f
        const val TICK_MS = 8L
    }
}
