package io.github.zhjx922.palmo.touchpad

import io.github.zhjx922.palmo.core.MouseButton
import io.github.zhjx922.palmo.core.PointerAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadGestureEngineTest {
    private data class P(val id: Int, val x: Float, val y: Float)

    private class Rig(var settings: TouchpadSettings = TouchpadSettings()) {
        val actions = mutableListOf<PointerAction>()
        var pendingWake: Long? = null
        var feedbackCount = 0
        val feedbackEvents = mutableListOf<String>()

        val engine = TouchpadGestureEngine(
            sink = { actions += it },
            scheduler = object : WakeScheduler {
                override fun wakeAt(timeMs: Long) { pendingWake = timeMs }
                override fun cancelWake() { pendingWake = null }
            },
            settings = { settings },
            feedback = object : TouchpadFeedback {
                override fun click(button: MouseButton) {
                    feedbackCount++
                    feedbackEvents += "click:$button"
                }
                override fun dragStarted() { feedbackEvents += "drag" }
                override fun dragEnded() { feedbackEvents += "drop" }
                override fun scrollStarted() { feedbackEvents += "scroll" }
            },
        )

        /** 三根手指在 (x, y) 附近一起按下。 */
        fun threeDown(t: Long, x: Float = 30f, y: Float = 60f) {
            down(t, 0, x - 15f, y)
            down(t + 2, 1, x, y - 5f)
            down(t + 4, 2, x + 15f, y)
        }

        /** 三根手指一起平移 (dx, dy)，分 [steps] 个采样走完，每个采样间隔 8 毫秒。 */
        fun threeSlide(start: Long, dx: Float, dy: Float, steps: Int = 6, x: Float = 30f, y: Float = 60f) {
            for (k in 1..steps) {
                val f = k.toFloat() / steps
                move(start + 8L * k, P(0, x - 15f + dx * f, y + dy * f), P(1, x + dx * f, y - 5f + dy * f), P(2, x + 15f + dx * f, y + dy * f))
            }
        }

        fun threeUp(t: Long) {
            up(t, 0)
            up(t + 2, 1)
            up(t + 4, 2)
        }

        fun down(t: Long, id: Int, x: Float, y: Float) = engine.onDown(t, id, x, y)
        fun up(t: Long, id: Int) = engine.onUp(t, id)

        fun move(t: Long, vararg points: P) = engine.onMove(
            t,
            points.size,
            IntArray(points.size) { points[it].id },
            FloatArray(points.size) { points[it].x },
            FloatArray(points.size) { points[it].y },
        )

        /** 把时间推进到 [t]，期间到点的唤醒依次触发。 */
        fun advanceTo(t: Long) {
            while (true) {
                val wake = pendingWake ?: return
                if (wake > t) return
                pendingWake = null
                engine.onWake(wake)
            }
        }

        fun tap(start: Long, id: Int = 0, x: Float = 30f, y: Float = 60f, hold: Long = 60) {
            down(start, id, x, y)
            up(start + hold, id)
        }

        val buttons get() = actions.filterIsInstance<PointerAction.Button>()
        val moves get() = actions.filterIsInstance<PointerAction.Move>()
        val scrolls get() = actions.filterIsInstance<PointerAction.Scroll>()
    }

    private fun press(b: MouseButton) = PointerAction.Button(b, true)
    private fun release(b: MouseButton) = PointerAction.Button(b, false)

    // ---- 单指移动 ----

    @Test
    fun wobbleInsideTheSlopDoesNotMoveTheCursor() {
        val rig = Rig()
        rig.down(0, 0, 10f, 10f)
        rig.move(10, P(0, 10.3f, 10.2f))
        rig.move(20, P(0, 10.4f, 9.9f))
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun slidingOneFingerMovesTheCursor() {
        val rig = Rig()
        rig.down(0, 0, 10f, 10f)
        rig.move(10, P(0, 11f, 10f))
        assertTrue("越过死区的那一下只重设基准", rig.actions.isEmpty())
        rig.move(20, P(0, 12f, 10.5f))
        rig.move(28, P(0, 12f, 12.5f))

        assertEquals(2, rig.moves.size)
        assertEquals(1f, rig.moves[0].dxMm, 1e-4f)
        assertEquals(0.5f, rig.moves[0].dyMm, 1e-4f)
        assertEquals(10f, rig.moves[0].dtMs, 1e-4f)
        assertEquals(0f, rig.moves[1].dxMm, 1e-4f)
        assertEquals(2f, rig.moves[1].dyMm, 1e-4f)
        assertEquals(8f, rig.moves[1].dtMs, 1e-4f)
    }

    // ---- 轻点、双击、拖拽 ----

    @Test
    fun tapPressesAtOnceAndReleasesAfterTheDragWindow() {
        val rig = Rig()
        rig.tap(start = 0, hold = 80)
        assertEquals(listOf(press(MouseButton.LEFT)), rig.actions)
        assertEquals(1, rig.feedbackCount)

        assertEquals(80 + TouchpadGestureEngine.TAP_DRAG_WINDOW_MS, rig.pendingWake)
        rig.advanceTo(1000)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.actions)
        assertNull(rig.pendingWake)
    }

    @Test
    fun tapClicksImmediatelyWhenTapDragIsOff() {
        val rig = Rig(TouchpadSettings(tapDrag = false))
        rig.tap(start = 0)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.actions)
        assertNull(rig.pendingWake)
    }

    @Test
    fun tapDoesNothingWhenTapToClickIsOff() {
        val rig = Rig(TouchpadSettings(tapToClick = false))
        rig.tap(start = 0)
        rig.advanceTo(1000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aSlowTouchIsNotATap() {
        val rig = Rig()
        rig.tap(start = 0, hold = TouchpadGestureEngine.TAP_MAX_MS + 50)
        rig.advanceTo(1000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aTouchThatTravelledIsNotATap() {
        val rig = Rig()
        rig.down(0, 0, 10f, 10f)
        rig.move(20, P(0, 13f, 10f))
        rig.move(40, P(0, 16f, 10f))
        rig.up(60, 0)
        rig.advanceTo(1000)
        assertTrue(rig.buttons.isEmpty())
    }

    @Test
    fun twoQuickTapsMakeADoubleClick() {
        val rig = Rig()
        rig.tap(start = 0, hold = 60)
        rig.tap(start = 120, hold = 60)
        assertEquals(
            listOf(press(MouseButton.LEFT), release(MouseButton.LEFT), press(MouseButton.LEFT)),
            rig.actions,
        )
        rig.advanceTo(1000)
        assertEquals(release(MouseButton.LEFT), rig.actions.last())
        assertEquals(4, rig.actions.size)
        assertEquals(2, rig.feedbackCount)
    }

    @Test
    fun tapThenHoldAndSlideDragsUntilTheFingerLifts() {
        val rig = Rig()
        rig.tap(start = 0, hold = 60)
        rig.down(150, 0, 30f, 60f)
        assertNull("第二次按下之后不能再自动松开左键", rig.pendingWake)
        rig.move(170, P(0, 31f, 60f))
        rig.move(190, P(0, 35f, 60f))
        rig.move(600, P(0, 50f, 70f))
        rig.up(700, 0)

        assertEquals(press(MouseButton.LEFT), rig.actions.first())
        assertEquals(release(MouseButton.LEFT), rig.actions.last())
        assertEquals(2, rig.buttons.size)
        assertEquals(2, rig.moves.size)
        assertEquals(4f, rig.moves[0].dxMm, 1e-4f)
    }

    @Test
    fun aShortDragIsNotMistakenForADoubleClick() {
        val rig = Rig()
        rig.tap(start = 0, hold = 60)
        rig.down(120, 0, 30f, 60f)
        rig.move(130, P(0, 30.8f, 60f))
        rig.move(140, P(0, 31.3f, 60f))
        rig.up(160, 0)
        rig.advanceTo(1000)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        assertEquals(1, rig.moves.size)
    }

    @Test
    fun aSecondFingerCancelsThePendingDrag() {
        val rig = Rig()
        rig.tap(start = 0, hold = 60)
        rig.down(120, 0, 30f, 60f)
        rig.down(140, 1, 45f, 60f)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.actions)
        rig.up(200, 0)
        rig.up(210, 1)
        assertEquals(
            listOf(
                press(MouseButton.LEFT), release(MouseButton.LEFT),
                press(MouseButton.RIGHT), release(MouseButton.RIGHT),
            ),
            rig.actions,
        )
    }

    @Test
    fun cancelReleasesAHeldButton() {
        val rig = Rig()
        rig.tap(start = 0, hold = 60)
        rig.down(120, 0, 30f, 60f)
        rig.engine.onCancel(150)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.actions)
        assertNull(rig.pendingWake)
    }

    // ---- 多指轻点 ----

    @Test
    fun twoFingerTapIsARightClick() {
        val rig = Rig()
        rig.down(0, 0, 20f, 60f)
        rig.down(25, 1, 35f, 58f)
        rig.up(110, 0)
        rig.up(130, 1)
        assertEquals(listOf(press(MouseButton.RIGHT), release(MouseButton.RIGHT)), rig.actions)
        assertNull(rig.pendingWake)
    }

    @Test
    fun threeFingerTapIsAMiddleClick() {
        val rig = Rig()
        rig.down(0, 0, 15f, 60f)
        rig.down(15, 1, 30f, 58f)
        rig.down(30, 2, 45f, 61f)
        rig.up(120, 1)
        rig.up(130, 0)
        rig.up(140, 2)
        assertEquals(listOf(press(MouseButton.MIDDLE), release(MouseButton.MIDDLE)), rig.actions)
    }

    // ---- 双指滚动 ----

    /** 两根手指一起按 [stepMm] 的步长竖直滑动 [steps] 次，每步 [stepMs]。返回结束时刻。 */
    private fun Rig.scrollDown(steps: Int, stepMm: Float, stepMs: Long, wobbleX: Float = 0f): Long {
        down(0, 0, 20f, 40f)
        down(5, 1, 35f, 40f)
        var t = 5L
        for (i in 1..steps) {
            t += stepMs
            val y = 40f + stepMm * i
            val x = wobbleX * i
            move(t, P(0, 20f + x, y), P(1, 35f + x, y))
        }
        return t
    }

    @Test
    fun twoFingerSlideScrollsAndLocksToTheDominantAxis() {
        val rig = Rig()
        rig.scrollDown(steps = 10, stepMm = 0.5f, stepMs = 10, wobbleX = 0.05f)

        assertTrue(rig.moves.isEmpty())
        assertTrue(rig.scrolls.isNotEmpty())
        assertTrue("锁到纵轴后不应该有横向分量", rig.scrolls.all { it.dxMm == 0f })
        assertEquals("起步前攒下的位移不能丢", 5f, rig.scrolls.sumOf { it.dyMm.toDouble() }.toFloat(), 1e-3f)
    }

    @Test
    fun traditionalDirectionReversesTheScroll() {
        val rig = Rig(TouchpadSettings(naturalScroll = false))
        rig.scrollDown(steps = 10, stepMm = 0.5f, stepMs = 10)
        assertEquals(-5f, rig.scrolls.sumOf { it.dyMm.toDouble() }.toFloat(), 1e-3f)
    }

    @Test
    fun scrollingNeverCountsAsATap() {
        val rig = Rig()
        val end = rig.scrollDown(steps = 4, stepMm = 0.4f, stepMs = 10)
        rig.up(end + 5, 0)
        rig.up(end + 10, 1)
        assertTrue(rig.buttons.isEmpty())
    }

    @Test
    fun theFingerLeftAfterAScrollDoesNotDragTheCursorAway() {
        val rig = Rig()
        val end = rig.scrollDown(steps = 10, stepMm = 0.5f, stepMs = 10)
        rig.up(end + 200, 1)
        rig.move(end + 220, P(0, 21f, 46f))
        rig.move(end + 240, P(0, 23f, 48f))
        assertTrue(rig.moves.isEmpty())

        // 过了保护期并且确实滑出了一段距离，才重新开始移动光标
        rig.move(end + 400, P(0, 24f, 49f))
        rig.move(end + 420, P(0, 26f, 49f))
        assertEquals(1, rig.moves.size)
        assertEquals(2f, rig.moves[0].dxMm, 1e-4f)
    }

    @Test
    fun aFastScrollKeepsGoingAfterTheFingersLiftAndThenStops() {
        val rig = Rig()
        // 每 8 毫秒 3 毫米，相当于 375 mm/s
        val end = rig.scrollDown(steps = 12, stepMm = 3f, stepMs = 8)
        val before = rig.scrolls.size
        rig.up(end + 4, 0)
        rig.up(end + 8, 1)
        assertEquals(end + 8 + 8, rig.pendingWake)

        rig.advanceTo(end + 5000)
        val fling = rig.scrolls.drop(before)
        assertTrue(fling.size > 10)
        assertTrue("惯性方向和手指方向一致", fling.all { it.dyMm > 0f && it.dxMm == 0f })
        assertTrue("惯性逐渐衰减", fling.last().dyMm < fling.first().dyMm / 10f)
        val distance = fling.sumOf { it.dyMm.toDouble() }
        assertTrue("惯性滑行距离应在合理范围，实际 $distance mm", distance in 60.0..160.0)
        assertNull("停下后不应再有定时器", rig.pendingWake)
    }

    @Test
    fun touchingAgainStopsTheFling() {
        val rig = Rig()
        val end = rig.scrollDown(steps = 12, stepMm = 3f, stepMs = 8)
        rig.up(end + 4, 0)
        rig.up(end + 8, 1)
        rig.advanceTo(end + 100)
        val soFar = rig.scrolls.size

        rig.down(end + 110, 0, 30f, 60f)
        assertNull(rig.pendingWake)
        rig.advanceTo(end + 2000)
        assertEquals(soFar, rig.scrolls.size)
    }

    @Test
    fun pausingBeforeLiftingMeansNoFling() {
        val rig = Rig()
        val end = rig.scrollDown(steps = 12, stepMm = 3f, stepMs = 8)
        rig.up(end + 300, 0)
        rig.up(end + 305, 1)
        assertNull(rig.pendingWake)
        val soFar = rig.scrolls.size
        rig.advanceTo(end + 2000)
        assertEquals(soFar, rig.scrolls.size)
    }

    @Test
    fun aSlowScrollDoesNotFling() {
        val rig = Rig()
        // 每 10 毫秒 0.2 毫米，20 mm/s
        val end = rig.scrollDown(steps = 20, stepMm = 0.2f, stepMs = 10)
        rig.up(end + 4, 0)
        rig.up(end + 8, 1)
        assertNull(rig.pendingWake)
    }

    // ---- 三指拖移 ----

    @Test
    fun threeFingerSlidePressesThenDragsAndReleasesAfterTheGraceWindow() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 12f, 0f)
        assertEquals(listOf(press(MouseButton.LEFT)), rig.buttons)
        assertTrue("按下左键要在移动之前", rig.actions.first() == press(MouseButton.LEFT))
        assertEquals(12f, rig.moves.sumOf { it.dxMm.toDouble() }.toFloat(), 0.01f)
        rig.threeUp(80)
        rig.advanceTo(80 + TouchpadGestureEngine.THREE_DRAG_GRACE_MS - 10)
        assertEquals("等待窗口里左键还按着", 1, rig.buttons.size)
        rig.advanceTo(400)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        assertEquals(listOf("drag", "drop"), rig.feedbackEvents)
    }

    @Test
    fun threeFingerTapIsStillAMiddleClickAndNeverHoldsTheLeftButton() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 0.8f, 0f, steps = 2)
        rig.threeUp(60)
        rig.advanceTo(1000)
        assertEquals(listOf(press(MouseButton.MIDDLE), release(MouseButton.MIDDLE)), rig.buttons)
        assertEquals(listOf("click:MIDDLE"), rig.feedbackEvents)
    }

    @Test
    fun puttingThreeFingersBackInTimeContinuesTheSameDrag() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 10f, 0f)
        rig.threeUp(70)
        rig.threeDown(200)
        rig.threeSlide(210, 10f, 5f)
        rig.threeUp(270)
        rig.advanceTo(1000)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        assertEquals(20f, rig.moves.sumOf { it.dxMm.toDouble() }.toFloat(), 0.01f)
        assertEquals(5f, rig.moves.sumOf { it.dyMm.toDouble() }.toFloat(), 0.01f)
    }

    @Test
    fun aTapDuringTheGraceWindowEndsTheDragWithoutClicking() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 10f, 0f)
        rig.threeUp(70)
        rig.tap(150)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        rig.advanceTo(2000)
        assertEquals(2, rig.buttons.size)
        assertEquals(0, rig.feedbackCount)
    }

    @Test
    fun slidingOneFingerDuringTheGraceWindowEndsTheDragFirst() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 10f, 0f)
        rig.threeUp(70)
        val before = rig.moves.size
        rig.down(150, 5, 30f, 60f)
        rig.move(160, P(5, 32f, 60f))
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        rig.move(170, P(5, 35f, 60f))
        assertTrue("松开之后才接着移动", rig.moves.size > before && rig.actions.last() is PointerAction.Move)
    }

    @Test
    fun liftingSomeFingersKeepsDraggingWithTheRest() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 10f, 0f)
        rig.up(60, 0)
        rig.up(62, 1)
        rig.move(70, P(2, 58f, 60f))
        rig.move(78, P(2, 61f, 60f))
        assertTrue(rig.scrolls.isEmpty())
        assertEquals(1, rig.buttons.size)
        assertEquals(16f, rig.moves.sumOf { it.dxMm.toDouble() }.toFloat(), 0.01f)
    }

    @Test
    fun aThirdFingerAddedWhileScrollingDoesNotStartADrag() {
        val rig = Rig()
        rig.down(0, 0, 20f, 60f)
        rig.down(2, 1, 35f, 60f)
        rig.move(10, P(0, 20f, 63f), P(1, 35f, 63f))
        rig.move(18, P(0, 20f, 66f), P(1, 35f, 66f))
        assertTrue(rig.scrolls.isNotEmpty())
        rig.down(20, 2, 50f, 66f)
        rig.move(30, P(0, 20f, 72f), P(1, 35f, 72f), P(2, 50f, 72f))
        rig.move(40, P(0, 20f, 80f), P(1, 35f, 80f), P(2, 50f, 80f))
        assertTrue(rig.buttons.isEmpty())
        assertEquals(listOf("scroll"), rig.feedbackEvents)
    }

    @Test
    fun cancelReleasesAThreeFingerDrag() {
        val rig = Rig()
        rig.threeDown(0)
        rig.threeSlide(10, 10f, 0f)
        rig.engine.onCancel(60)
        assertEquals(listOf(press(MouseButton.LEFT), release(MouseButton.LEFT)), rig.buttons)
        assertEquals(null, rig.pendingWake)
    }

    @Test
    fun threeFingerSlideDoesNothingWhenTheSettingIsOff() {
        val rig = Rig(TouchpadSettings(threeFingerDrag = false))
        rig.threeDown(0)
        rig.threeSlide(10, 12f, 0f)
        rig.threeUp(80)
        rig.advanceTo(1000)
        assertTrue(rig.actions.isEmpty())
    }
}
