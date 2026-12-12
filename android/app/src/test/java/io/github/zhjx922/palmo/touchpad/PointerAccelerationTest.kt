package io.github.zhjx922.palmo.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerAccelerationTest {
    @Test
    fun factorNeverDecreasesWithSpeed() {
        var previous = 0f
        var speed = 0f
        while (speed <= 800f) {
            val f = PointerAcceleration.factor(speed)
            assertTrue("速度 $speed 处倍率变小了", f >= previous)
            previous = f
            speed += 5f
        }
    }

    @Test
    fun factorIsOneAtMediumSpeedAndCappedWhenFast() {
        assertEquals(1f, PointerAcceleration.factor(90f), 1e-4f)
        assertEquals(PointerAcceleration.factor(400f), PointerAcceleration.factor(2000f), 1e-6f)
        assertTrue(PointerAcceleration.factor(5f) < 0.5f)
    }

    /** 以恒定速度滑一会儿之后的增益。 */
    private fun steadyGain(speedMmPerSec: Float): Float {
        val accel = PointerAcceleration()
        val dt = 4f
        val step = speedMmPerSec * dt / 1000f
        var gain = 0f
        repeat(100) { gain = accel.gain(step, 0f, dt) }
        return gain
    }

    @Test
    fun fasterSlidesGetMoreGain() {
        val slow = steadyGain(8f)
        val medium = steadyGain(90f)
        val fast = steadyGain(500f)
        assertTrue(slow < medium && medium < fast)
        assertEquals(PointerAcceleration.BASE_PT_PER_MM, medium, 0.05f)
    }

    @Test
    fun aSingleNoisySampleBarelyChangesTheGain() {
        val accel = PointerAcceleration()
        repeat(100) { accel.gain(0.08f, 0f, 4f) }             // 20 mm/s
        val steady = accel.gain(0.08f, 0f, 4f)
        val spike = accel.gain(0.4f, 0f, 4f)                  // 单个采样跳到 100 mm/s
        // 不做平滑的话，这一下增益会变成 2 倍多
        assertTrue(spike < steady * 1.3f)
    }

    @Test
    fun aPauseForgetsThePreviousSpeed() {
        val accel = PointerAcceleration()
        repeat(100) { accel.gain(2f, 0f, 4f) }                // 500 mm/s
        // 停了半秒之后再动一点点：按慢速算，而不是沿用之前的高速
        val afterPause = accel.gain(0.05f, 0f, 500f)
        assertEquals(PointerAcceleration.BASE_PT_PER_MM * PointerAcceleration.factor(0.1f), afterPause, 1e-3f)
    }
}
