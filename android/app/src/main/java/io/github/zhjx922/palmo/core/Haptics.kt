package io.github.zhjx922.palmo.core

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/** 模拟按键手感的短震动。屏幕上的按键没有行程，靠它确认"按下去了"。 */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }

    @Volatile
    var enabled = true

    /** 按下：稍重的一下。 */
    fun press() = play(clickEffect)

    /** 松开、滚轮过一格：更轻的一下。 */
    fun tick() = play(tickEffect)

    private fun play(effect: VibrationEffect) {
        if (!enabled) return
        try {
            vibrator?.vibrate(effect)
        } catch (e: RuntimeException) {
            // 个别系统在省电或勿扰状态下会拒绝震动，不值得为此影响输入
        }
    }

    private val clickEffect: VibrationEffect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE)
        }

    private val tickEffect: VibrationEffect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        } else {
            VibrationEffect.createOneShot(6, VibrationEffect.DEFAULT_AMPLITUDE)
        }
}
