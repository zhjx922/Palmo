package io.github.zhjx922.palmo.touchpad

import kotlin.math.exp
import kotlin.math.hypot

/**
 * 指针加速：手指滑得越快，同样的距离换来的光标位移越大。慢速时增益低，便于精确对准；
 * 快速时增益高，手机屏幕这么窄的一块面积也能一下划过整个显示器。
 *
 * 只在数据线模式使用。蓝牙模式下手机是一只真正的 HID 鼠标，macOS 自己会做加速。
 */
class PointerAcceleration(private val basePtPerMm: Float = BASE_PT_PER_MM) {
    private var smoothedSpeed = 0f

    /**
     * 这一小段位移应该乘的增益，单位 pt/mm。
     * 速度用最近几十毫秒的平滑值，单个采样的速度抖动太大。
     */
    fun gain(dxMm: Float, dyMm: Float, dtMs: Float): Float {
        val dt = dtMs.coerceAtLeast(MIN_DT_MS)
        val speed = hypot(dxMm, dyMm) / dt * 1000f
        smoothedSpeed = if (dtMs > PAUSE_MS) {
            // 手指停过，之前的速度已经没有参考价值
            speed
        } else {
            smoothedSpeed + (speed - smoothedSpeed) * (1f - exp(-dt / SMOOTHING_TAU_MS))
        }
        return basePtPerMm * factor(smoothedSpeed)
    }

    fun reset() {
        smoothedSpeed = 0f
    }

    companion object {
        const val BASE_PT_PER_MM = 11f

        private const val MIN_DT_MS = 1f
        private const val PAUSE_MS = 100f
        private const val SMOOTHING_TAU_MS = 25f

        // 速度（mm/s）到倍率的折线：慢速减速，中速 1 倍，快速封顶
        private const val SLOW_SPEED = 10f
        private const val MID_SPEED = 90f
        private const val FAST_SPEED = 400f
        private const val SLOW_FACTOR = 0.35f
        private const val FAST_FACTOR = 2.4f

        fun factor(speedMmPerSec: Float): Float = when {
            speedMmPerSec <= SLOW_SPEED -> SLOW_FACTOR
            speedMmPerSec <= MID_SPEED ->
                lerp(SLOW_FACTOR, 1f, (speedMmPerSec - SLOW_SPEED) / (MID_SPEED - SLOW_SPEED))
            speedMmPerSec <= FAST_SPEED ->
                lerp(1f, FAST_FACTOR, (speedMmPerSec - MID_SPEED) / (FAST_SPEED - MID_SPEED))
            else -> FAST_FACTOR
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
