package io.github.zhjx922.palmo.mouse

import io.github.zhjx922.palmo.core.MouseButton
import io.github.zhjx922.palmo.core.PointerAction
import io.github.zhjx922.palmo.mouse.MouseButtonsController.Zone
import io.github.zhjx922.palmo.touchpad.WakeScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseButtonsControllerTest {
    private class Rig(var settings: MouseButtonSettings = MouseButtonSettings()) {
        /** 按发生的先后记下所有对外的动作：按键事件、防抖通知、震动。 */
        val log = mutableListOf<String>()
        val scrolls = mutableListOf<PointerAction.Scroll>()
        var pendingWake: Long? = null

        val controller = MouseButtonsController(
            sink = { action ->
                when (action) {
                    is PointerAction.Button -> log += "${action.button} ${if (action.down) "down" else "up"}"
                    is PointerAction.Scroll -> scrolls += action
                    else -> log += action.toString()
                }
            },
            scheduler = object : WakeScheduler {
                override fun wakeAt(timeMs: Long) { pendingWake = timeMs }
                override fun cancelWake() { pendingWake = null }
            },
            feedback = object : MouseButtonsController.Feedback {
                override fun impact(event: String) { log += "impact:$event" }
                override fun haptic(strong: Boolean) { log += if (strong) "haptic:strong" else "haptic:light" }
                override fun changed() {}
            },
            settings = { settings },
        )

        /** 把时间推进到 [t]，期间到点的唤醒依次触发。 */
        fun advanceTo(t: Long) {
            while (true) {
                val wake = pendingWake ?: return
                if (wake > t) return
                pendingWake = null
                controller.onWake(wake)
            }
        }

        /** 手指在滚轮条上从 [fromY] 匀速滑到 [toY]，每 8 毫秒一个采样。返回结束时间。 */
        fun slide(id: Int, start: Long, fromY: Float, toY: Float, durationMs: Long): Long {
            controller.onDown(start, id, Zone.WHEEL, fromY)
            val steps = (durationMs / 8).toInt()
            for (i in 1..steps) controller.onMove(start + i * 8L, id, fromY + (toY - fromY) * i / steps)
            return start + steps * 8L
        }

        val scrolled: Float get() = scrolls.sumOf { it.dyMm.toDouble() }.toFloat()
    }

    @Test
    fun aKeyPressUndoesTheImpactBeforeTheClickGoesOut() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        assertTrue(rig.controller.leftKeyPressed)
        rig.controller.onUp(1120, 0)
        assertFalse(rig.controller.leftKeyPressed)
        // 先通知防抖，再发按键，最后才震动：点击要落在手指冲击之前光标所在的位置
        assertEquals(
            listOf(
                "impact:left_down", "LEFT down", "haptic:strong",
                "impact:left_up", "LEFT up", "haptic:light",
            ),
            rig.log,
        )
    }

    @Test
    fun theRightKeySendsTheRightButton() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.RIGHT_KEY, 20f)
        assertTrue(rig.controller.rightKeyPressed)
        rig.controller.onUp(1100, 0)
        assertEquals(listOf("RIGHT down", "RIGHT up"), rig.log.filter { it.startsWith("RIGHT") || it.startsWith("LEFT") })
    }

    @Test
    fun bothKeysCanBeHeldAtOnce() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        rig.controller.onDown(1050, 1, Zone.RIGHT_KEY, 20f)
        rig.controller.onUp(1200, 0)
        rig.controller.onUp(1300, 1)
        assertEquals(
            listOf("LEFT down", "RIGHT down", "LEFT up", "RIGHT up"),
            rig.log.filter { !it.contains(':') },
        )
    }

    @Test
    fun twoFingersOnOneKeyAreOnePress() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        rig.controller.onDown(1040, 1, Zone.LEFT_KEY, 25f)
        rig.controller.onUp(1100, 0)
        assertTrue("还有一根手指按着", rig.controller.leftKeyPressed)
        rig.controller.onUp(1200, 1)
        assertEquals(listOf("LEFT down", "LEFT up"), rig.log.filter { !it.contains(':') })
    }

    @Test
    fun leftHandedModeSwapsTheKeys() {
        val rig = Rig(MouseButtonSettings(leftHanded = true))
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        rig.controller.onUp(1100, 0)
        rig.controller.onDown(1200, 0, Zone.RIGHT_KEY, 20f)
        rig.controller.onUp(1300, 0)
        assertEquals(
            listOf("RIGHT down", "RIGHT up", "LEFT down", "LEFT up"),
            rig.log.filter { !it.contains(':') },
        )
    }

    @Test
    fun theButtonThatWentDownIsTheOneThatComesUp() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        // 按着的时候改了左手模式
        rig.settings = MouseButtonSettings(leftHanded = true)
        rig.controller.onUp(1500, 0)
        assertEquals(listOf("LEFT down", "LEFT up"), rig.log.filter { !it.contains(':') })
    }

    @Test
    fun theGripAreaIgnoresEverything() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.GRIP, 100f)
        rig.controller.onMove(1050, 0, 60f)
        rig.controller.onUp(1100, 0)
        assertTrue(rig.log.isEmpty())
        assertTrue(rig.scrolls.isEmpty())
    }

    @Test
    fun aPalmInTheGripAreaDoesNotBlockTheKeys() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.GRIP, 100f)
        rig.controller.onDown(1500, 1, Zone.LEFT_KEY, 20f)
        rig.controller.onUp(1600, 1)
        assertEquals(listOf("LEFT down", "LEFT up"), rig.log.filter { !it.contains(':') })
    }

    @Test
    fun aFingerSlidingOffAKeyKeepsItPressed() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        // 按着左键推手机时手指难免滑动，滑出按键范围也不松开
        rig.controller.onMove(1100, 0, 90f)
        assertTrue(rig.controller.leftKeyPressed)
        rig.controller.onUp(1400, 0)
        assertEquals(listOf("LEFT down", "LEFT up"), rig.log.filter { !it.contains(':') })
        assertTrue(rig.scrolls.isEmpty())
    }

    @Test
    fun aTapOnTheWheelIsAMiddleClick() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.WHEEL, 30f)
        rig.controller.onMove(1040, 0, 30.5f)
        rig.controller.onUp(1100, 0)
        assertEquals(listOf("impact:middle_click", "MIDDLE down", "MIDDLE up", "haptic:strong"), rig.log)
        assertTrue(rig.scrolls.isEmpty())
    }

    @Test
    fun aLongPressOnTheWheelDoesNothing() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.WHEEL, 30f)
        rig.controller.onUp(1000 + MouseButtonsController.WHEEL_TAP_MAX_MS + 50, 0)
        assertTrue(rig.log.isEmpty())
    }

    @Test
    fun slidingOnTheWheelScrollsWithTheFinger() {
        val rig = Rig()
        // 手指往上滑 20 毫米（y 变小）。自然滚动：内容跟着手指往上走
        val end = rig.slide(0, 1000, 60f, 40f, 400)
        val travelled = rig.scrolled
        assertTrue("起步的那一小段不算：$travelled", travelled < -17f && travelled > -20f)
        assertTrue(rig.scrolls.all { it.dxMm == 0f })
        assertNull(rig.log.firstOrNull { it.startsWith("MIDDLE") })
        rig.controller.onUp(end + 200, 0)
    }

    @Test
    fun traditionalScrollingReversesTheDirection() {
        val rig = Rig(MouseButtonSettings(naturalScroll = false))
        rig.slide(0, 1000, 60f, 40f, 400)
        assertTrue(rig.scrolled > 17f)
    }

    @Test
    fun theWheelClicksOncePerDetent() {
        val rig = Rig()
        rig.slide(0, 1000, 60f, 40f, 800)
        // 实际滚了约 18.8 毫米，4 毫米一格，过了 4 格
        assertEquals(4, rig.log.count { it == "impact:wheel_tick" })
        assertEquals(4, rig.log.count { it == "haptic:light" })
    }

    @Test
    fun aFlickKeepsScrollingAfterTheFingerLifts() {
        val rig = Rig()
        val end = rig.slide(0, 1000, 60f, 30f, 120)
        val whileTouching = rig.scrolled
        rig.controller.onUp(end, 0)
        val ticksBefore = rig.log.count { it == "haptic:light" }
        rig.advanceTo(end + 3000)
        assertTrue("松手后应该继续滚：$whileTouching -> ${rig.scrolled}", rig.scrolled < whileTouching - 20f)
        assertNull("惯性应该自己停下", rig.pendingWake)
        assertEquals("惯性滚动时不震", ticksBefore, rig.log.count { it == "haptic:light" })
    }

    @Test
    fun stoppingBeforeLiftingMeansNoInertia() {
        val rig = Rig()
        val end = rig.slide(0, 1000, 60f, 30f, 120)
        val whileTouching = rig.scrolled
        rig.controller.onUp(end + 200, 0)
        rig.advanceTo(end + 3000)
        assertEquals(whileTouching, rig.scrolled, 0f)
    }

    @Test
    fun touchingTheWheelStopsTheInertia() {
        val rig = Rig()
        val end = rig.slide(0, 1000, 60f, 30f, 120)
        rig.controller.onUp(end, 0)
        rig.advanceTo(end + 50)
        val before = rig.scrolled
        rig.controller.onDown(end + 60, 1, Zone.WHEEL, 40f)
        rig.advanceTo(end + 3000)
        assertEquals(before, rig.scrolled, 0f)
    }

    @Test
    fun onlyOneFingerDrivesTheWheel() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.WHEEL, 60f)
        rig.controller.onDown(1010, 1, Zone.WHEEL, 50f)
        // 第二根手指怎么动都不算
        rig.controller.onMove(1050, 1, 20f)
        rig.controller.onUp(1060, 1)
        assertTrue(rig.scrolls.isEmpty())
        assertTrue(rig.log.isEmpty())
    }

    @Test
    fun aCancelledGestureReleasesHeldKeysWithoutFeedback() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.LEFT_KEY, 20f)
        rig.controller.onDown(1010, 1, Zone.RIGHT_KEY, 20f)
        rig.log.clear()
        rig.controller.onCancel()
        assertEquals(listOf("LEFT up", "RIGHT up"), rig.log)
        assertFalse(rig.controller.leftKeyPressed)
        assertFalse(rig.controller.rightKeyPressed)
        // 取消之后迟到的抬起事件不会再发一次
        rig.controller.onUp(1100, 0)
        assertEquals(2, rig.log.size)
    }

    @Test
    fun aPointerRejectedAsAPalmReleasesItsKeyQuietly() {
        val rig = Rig()
        rig.controller.onDown(1000, 0, Zone.RIGHT_KEY, 20f)
        rig.log.clear()
        rig.controller.onUp(1100, 0, canceled = true)
        assertEquals(listOf("RIGHT up"), rig.log)
    }
}
