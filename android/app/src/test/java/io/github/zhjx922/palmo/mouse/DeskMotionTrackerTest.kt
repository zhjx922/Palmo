package io.github.zhjx922.palmo.mouse

import io.github.zhjx922.palmo.mouse.DeskMotionTracker.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 惯性追踪算法在模拟传感器上的表现。模拟器的噪声水平取自真机实测，
 * 运动轨迹是理想化的，所以这里验证的是逻辑和量级，不是真实手感。
 */
class DeskMotionTrackerTest {
    private class Rig(seed: Long = 1L, friction: Double = 1.0, jitter: Double = 0.3) {
        var x = 0.0
        var y = 0.0
        var path = 0.0
        var moves = 0

        /** 输出在 x 方向上从最远处往回退了多少。停下时的回弹会体现在这里。 */
        var retreat = 0.0
        private var farthest = 0.0

        val tracker = DeskMotionTracker { dx, dy, _ ->
            x += dx
            y += dy
            path += hypot(dx, dy)
            moves++
            if (abs(x) > abs(farthest)) farthest = x
            retreat = maxOf(retreat, abs(farthest) - abs(x))
        }
        val sim = ImuSimulator(tracker, seed).also {
            it.frictionNoise = friction
            it.handYawJitter = jitter
        }

        /** 像真机那样略微不平地放在桌上，静置到校准完成。 */
        fun settle(): Rig {
            sim.tiltBy(0.04, -0.006)
            sim.rest(1.0)
            assertEquals(State.REST, tracker.state)
            return this
        }

        fun clear() {
            x = 0.0
            y = 0.0
            path = 0.0
            moves = 0
            retreat = 0.0
            farthest = 0.0
        }
    }

    private fun assertNear(expected: Double, actual: Double, tolerance: Double, what: String) {
        assertTrue("$what：期望 $expected ± $tolerance，实际 $actual", abs(actual - expected) <= tolerance)
    }

    // ---------- 静止 ----------

    @Test
    fun aPhoneLyingStillProducesNoOutput() {
        val rig = Rig().settle()
        rig.sim.rest(20.0)
        assertEquals(0, rig.moves)
        assertEquals(State.REST, rig.tracker.state)
    }

    @Test
    fun aSlopingDeskIsCalibratedOut() {
        val rig = Rig()
        rig.sim.tiltBy(0.09, 0.06)
        rig.sim.rest(1.0)
        assertEquals(State.REST, rig.tracker.state)
        rig.sim.rest(5.0)
        assertEquals(0, rig.moves)
        rig.sim.stroke(80.0, 0.0, 0.3)
        rig.sim.rest(0.3)
        assertNear(rig.sim.truthX, rig.x, 8.0, "斜桌面上的位移")
    }

    @Test
    fun calibrationWaitsUntilThePhoneIsFlat() {
        val rig = Rig()
        rig.sim.tiltBy(0.5, 0.0)
        rig.sim.rest(2.0)
        assertEquals(State.CALIBRATING, rig.tracker.state)
        assertTrue(rig.tracker.notFlat)
    }

    @Test
    fun aPhoneHeldInTheHandNeverCalibrates() {
        val rig = Rig()
        rig.sim.holdInHand(4.0, sway = 0.5)
        assertEquals(State.CALIBRATING, rig.tracker.state)
        assertEquals(0, rig.moves)
    }

    // ---------- 移动 ----------

    @Test
    fun strokesAreTrackedInEveryDirection() {
        // 世界坐标 +y 是把手机往前推，光标应该往上走（y 为负）
        val cases = listOf(
            Triple(80.0, 0.0, 0.3),
            Triple(-80.0, 0.0, 0.3),
            Triple(0.0, 80.0, 0.3),
            Triple(0.0, -80.0, 0.3),
            Triple(60.0, 60.0, 0.3),
            Triple(150.0, -40.0, 0.35),
            Triple(30.0, 0.0, 0.25),
            Triple(10.0, 0.0, 0.15),
        )
        for ((dx, dy, seconds) in cases) {
            val rig = Rig().settle()
            rig.sim.stroke(dx, dy, seconds)
            rig.sim.rest(0.4)
            val distance = hypot(dx, dy)
            val tolerance = 0.5 + distance * 0.06
            assertNear(rig.sim.truthX, rig.x, tolerance, "($dx, $dy) 的横向位移")
            assertNear(rig.sim.truthY, rig.y, tolerance, "($dx, $dy) 的纵向位移")
            assertEquals(State.REST, rig.tracker.state)
        }
    }

    @Test
    fun theCursorStopsWhenThePhoneStops() {
        for (seed in 1L..5L) {
            val rig = Rig(seed).settle()
            rig.sim.stroke(90.0, 0.0, 0.28)
            // 手机停下 80 毫秒之后不应该再有任何输出，也不应该往回走
            rig.sim.rest(0.08)
            val x = rig.x
            val moves = rig.moves
            rig.sim.rest(1.0)
            assertEquals("停下之后还在输出（seed $seed）", moves, rig.moves)
            assertEquals(x, rig.x, 0.0)
            assertTrue("停下时回弹了 ${rig.retreat} mm（seed $seed）", rig.retreat < 0.3)
        }
    }

    @Test
    fun gentleStrokesAreFollowedWithSomeLoss() {
        // 很轻的推动加速度只比噪声高一点，会少算一些，但方向要对，也不能多算
        for ((distance, seconds) in listOf(30.0 to 0.6, 10.0 to 0.4, 5.0 to 0.3)) {
            val rig = Rig().settle()
            rig.sim.stroke(distance, 0.0, seconds)
            rig.sim.rest(0.4)
            assertTrue("$distance mm / $seconds s 只算出 ${rig.x}", rig.x > distance * 0.6)
            assertTrue("$distance mm / $seconds s 算多了：${rig.x}", rig.x < distance * 1.05)
            assertTrue(rig.retreat < 0.3)
        }
    }

    @Test
    fun roundTripsEndUpNearTheStart() {
        for (seed in 2L..6L) {
            val rig = Rig(seed).settle()
            repeat(8) {
                rig.sim.stroke(70.0, 20.0, 0.28)
                rig.sim.rest(0.2)
                rig.sim.stroke(-70.0, -20.0, 0.28)
                rig.sim.rest(0.2)
            }
            // 16 段共 1165 毫米，回到原点的误差不到 1%
            assertNear(1165.0, rig.path, 60.0, "总路程（seed $seed）")
            assertTrue("没回到原点：(${rig.x}, ${rig.y})（seed $seed）", hypot(rig.x, rig.y) < 10.0)
        }
    }

    @Test
    fun turningAroundWithoutStoppingIsFollowed() {
        val rig = Rig().settle()
        repeat(5) {
            rig.sim.stroke(60.0, 0.0, 0.25)
            rig.sim.stroke(-60.0, 0.0, 0.25)
        }
        rig.sim.rest(0.4)
        assertNear(600.0, rig.path, 40.0, "总路程")
        assertTrue("没回到原点：${rig.x}", abs(rig.x) < 20.0)
    }

    @Test
    fun aSteadyGlideIsTrackedWhileTheHandKeepsItAlive() {
        // 匀速滑行时加速度为零，只能靠"手推着走免不了的轻微转动"知道它还在动
        val rig = Rig(friction = 0.0, jitter = 0.3).settle()
        rig.sim.strokeWithGlide(150.0, 0.12, 0.3)
        rig.sim.rest(0.4)
        assertNear(rig.sim.truthX, rig.x, 12.0, "带匀速段的位移")
        assertTrue(rig.retreat < 0.3)
    }

    @Test
    fun aGlideWithNoCuesStopsEarlyButNeverGoesBackwards() {
        // 完全没有震动也没有转动的匀速滑行和静止无法区分，会被提前判停。
        // 这时宁可少走，也不能在减速的时候把光标往回带
        for ((distance, glide) in listOf(150.0 to 0.3, 60.0 to 0.6)) {
            val rig = Rig(friction = 0.0, jitter = 0.0).settle()
            rig.sim.strokeWithGlide(distance, if (glide > 0.5) 0.15 else 0.12, glide)
            rig.sim.rest(0.4)
            assertTrue("往回走了 ${rig.retreat} mm", rig.retreat < 0.5)
            assertTrue(rig.x > 0.0 && rig.x < distance)
        }
    }

    @Test
    fun rotatingOnTheDeskReportsMotionInThePhonesOwnFrame() {
        // 原地转动不算移动
        val spin = Rig().settle()
        spin.sim.stroke(0.0, 0.0, 0.3, yaw = 0.8)
        spin.sim.rest(0.4)
        assertEquals(0, spin.moves)

        // 边推边转：鼠标报告的是相对自身朝向的位移
        val rig = Rig().settle()
        rig.sim.stroke(80.0, 0.0, 0.3, yaw = 0.5)
        rig.sim.rest(0.4)
        assertNear(rig.sim.truthX, rig.x, 5.0, "边推边转的横向位移")
        assertNear(rig.sim.truthY, rig.y, 5.0, "边推边转的纵向位移")
        assertTrue("转动应该带来明显的纵向分量", rig.y > 10.0)

        // 转过去之后基线没有被带偏，再推一次依然准
        rig.clear()
        val before = rig.sim.truthX
        rig.sim.stroke(80.0, 0.0, 0.3)
        rig.sim.rest(0.4)
        assertNear(hypot(rig.sim.truthX - before, 0.0), rig.x, 8.0, "转动之后的第二次推动")
    }

    // ---------- 翘动与抬起 ----------

    @Test
    fun rockingOnTheDeskDoesNotMoveTheCursor() {
        // 按键把手机压得翘起两度，重力在水平方向的分量变了 0.34 m/s²，是起动阈值的八倍
        val rig = Rig().settle()
        repeat(3) {
            rig.sim.rock(0.0, 0.035, 0.04)
            rig.sim.rest(0.5)
            rig.sim.rock(0.0, -0.035, 0.04)
            rig.sim.rest(0.5)
            rig.sim.rock(0.03, -0.02, 0.03)
            rig.sim.rest(0.2)
            rig.sim.rock(-0.03, 0.02, 0.03)
            rig.sim.rest(0.2)
        }
        assertEquals(0, rig.moves)
        assertEquals(State.REST, rig.tracker.state)

        // 翘着的时候推（按住左键拖拽），位移照样准
        rig.sim.rock(0.03, 0.02, 0.03)
        rig.sim.stroke(80.0, 0.0, 0.3)
        rig.sim.rock(-0.03, -0.02, 0.03)
        rig.sim.rest(0.4)
        assertNear(rig.sim.truthX, rig.x, 6.0, "翘着拖拽的位移")
        assertTrue(abs(rig.y) < 3.0)
    }

    @Test
    fun liftingThePhoneFreezesTheCursorUntilItIsBackOnTheDesk() {
        val rig = Rig().settle()
        rig.sim.lift(30.0, 0.25, 0.4)
        assertEquals(State.LIFTED, rig.tracker.state)
        rig.sim.holdInHand(2.0)
        assertEquals(State.LIFTED, rig.tracker.state)
        rig.sim.lift(-30.0, -0.25, 0.4)
        rig.sim.buzz(3.0, 0.03)
        // 手在空中晃了几十厘米，光标几乎不动
        assertTrue("抬起期间光标动了 (${rig.x}, ${rig.y})", hypot(rig.x, rig.y) < 0.5)

        rig.sim.rest(0.6)
        assertEquals(State.REST, rig.tracker.state)
        rig.clear()
        rig.sim.stroke(80.0, 0.0, 0.3)
        rig.sim.rest(0.4)
        assertNear(80.0, rig.x, 6.0, "放回桌面后的位移")
    }

    @Test
    fun aLevelLiftIsNoticedFromTheHeightAlone() {
        val rig = Rig().settle()
        rig.sim.lift(30.0, 0.0, 0.5)
        assertEquals(State.LIFTED, rig.tracker.state)
        rig.sim.holdInHand(1.5, jitter = 0.02)
        assertEquals(State.LIFTED, rig.tracker.state)
        assertTrue(hypot(rig.x, rig.y) < 0.5)
    }

    // ---------- 按键 ----------

    @Test
    fun theHapticMotorAloneDoesNotMoveTheCursor() {
        val rig = Rig().settle()
        repeat(5) {
            rig.tracker.onTouch()
            rig.sim.rest(0.025)
            rig.sim.buzz(1.4, 0.05)
            rig.sim.rest(0.4)
        }
        assertEquals(0, rig.moves)
    }

    @Test
    fun aFingerImpactThatArrivesBeforeTheTouchEventIsUndone() {
        val rig = Rig().settle()
        // 手指砸到屏幕的冲击先到，十几毫秒之后触摸事件才到，接着震动马达响
        rig.sim.buzz(3.0, 0.012)
        rig.tracker.onTouch()
        rig.sim.rest(0.02)
        rig.sim.buzz(1.4, 0.05)
        rig.sim.rest(0.5)
        assertEquals("撤销之后应该正好回到原位", 0.0, rig.x, 1e-4)
        assertEquals(0.0, rig.y, 1e-4)
        assertEquals(State.REST, rig.tracker.state)
    }

    @Test
    fun aDragThatStartsRightAfterThePressIsNotSwallowed() {
        val rig = Rig().settle()
        rig.tracker.onTouch()
        rig.sim.buzz(1.0, 0.02)
        rig.sim.stroke(80.0, 0.0, 0.3)
        rig.sim.rest(0.4)
        assertNear(rig.sim.truthX, rig.x, 6.0, "按下后立刻拖拽的位移")
    }

    @Test
    fun clickingAsTheStrokeEndsDoesNotMakeTheCursorJump() {
        for (seed in 1L..5L) {
            val rig = Rig(seed).settle()
            rig.sim.stroke(80.0, 0.0, 0.3)
            val atStop = rig.x
            rig.tracker.onTouch()
            rig.sim.buzz(1.4, 0.05)
            rig.sim.rest(0.5)
            assertNear(atStop, rig.x, 0.3, "点击前后的位置（seed $seed）")
            assertTrue(rig.retreat < 0.3)
        }
    }

    @Test
    fun pressingWhileMovingDoesNotInterruptTheStroke() {
        val rig = Rig().settle()
        // 推到一半按下按键：不撤销，不停顿
        val seconds = 0.3
        val n = (seconds / ImuSimulator.DT).toInt()
        for (i in 0 until n) {
            val tau = (i + 0.5) / n
            val a = (60 * tau - 180 * tau * tau + 120 * tau * tau * tau) / (seconds * seconds)
            if (i == n / 2) rig.tracker.onTouch()
            rig.sim.step(ax = 0.08 * a)
        }
        rig.sim.rest(0.4)
        assertTrue("位移应该在 80 毫米左右：${rig.sim.truthX}", rig.sim.truthX > 70.0)
        assertNear(rig.sim.truthX, rig.x, 6.0, "边推边按的位移")
        assertTrue(rig.retreat < 0.3)
    }

    // ---------- 其他 ----------

    @Test
    fun aGapInTheSensorStreamRestartsCalibration() {
        val rig = Rig().settle()
        // 中间丢了 0.2 秒的数据
        rig.tracker.onGyro(0f, 0f, 0f)
        rig.tracker.onAccel(rig.sim.tNs + 200_000_000L, 0f, 0f, 9.8f)
        assertEquals(State.CALIBRATING, rig.tracker.state)
    }

    @Test
    fun recalibrationWaitsForRestAgain() {
        val rig = Rig().settle()
        rig.tracker.recalibrate()
        rig.sim.rest(0.2)
        assertEquals(State.CALIBRATING, rig.tracker.state)
        rig.sim.rest(0.6)
        assertEquals(State.REST, rig.tracker.state)
        assertFalse(rig.tracker.notFlat)
    }

    @Test
    fun nothingHappensUntilTheGyroscopeHasReported() {
        var moves = 0
        val tracker = DeskMotionTracker { _, _, _ -> moves++ }
        repeat(1000) { tracker.onAccel(1_000_000_000L + it * 2_000_000L, 0f, 0f, 9.8f) }
        assertEquals(State.CALIBRATING, tracker.state)
        assertEquals(0, moves)
    }

    // ---------- 真机录制 ----------

    @Test
    fun recordedRestAndHapticsDoNotMoveTheCursor() {
        // 小米 15 平放在桌面上：先静置 8 秒，然后是 7 次按键震动、10 次滚轮过格震动和一次长按
        for (notifyTouches in listOf(true, false)) {
            var path = 0.0
            val tracker = DeskMotionTracker { dx, dy, _ -> path += hypot(dx, dy) }
            val result = ImuReplay.run(ImuReplay.open("imu/rest-and-haptics.csv.gz"), tracker) { event: String ->
                notifyTouches && !event.startsWith("haptic")
            }
            assertEquals(10011, result.samples)
            assertTrue(result.events.contains("left_down") && result.events.contains("wheel_tick"))
            assertEquals(State.REST, tracker.state)
            // 即使不告诉算法哪里按了键，震动也不该被当成移动
            assertTrue("光标动了 $path mm（通知按键：$notifyTouches）", path < 0.05)
        }
    }

    @Test
    fun recordedPushesAndLifts() {
        // 小米 15 在桌面上：静置 8 秒，快推两下，连续来回猛推约 3 秒，拿起放下后接着推几下，
        // 慢推，拿到空中晃，单击，再拿起放下，最后按住左键拖拽
        val path = DoubleArray(51)
        var now = 0.0
        val states = ArrayList<Pair<Double, State>>()
        val tracker = DeskMotionTracker { dx, dy, _ -> path[now.toInt()] += hypot(dx, dy) }
        ImuReplay.run(ImuReplay.open("imu/pushes-and-lifts.csv.gz"), tracker, onAccel = { t ->
            now = t
            if (states.lastOrNull()?.second != tracker.state) states += t to tracker.state
        })
        fun pathBetween(from: Int, to: Int) = path.slice(from until to).sum()
        fun stateAt(t: Double) = states.last { it.first <= t }.second

        // 静置时一动不动
        assertTrue("静置时动了 ${pathBetween(0, 9)} mm", pathBetween(0, 9) < 0.05)
        assertTrue("最后静置时动了 ${pathBetween(50, 51)} mm", pathBetween(50, 51) < 0.05)
        // 快推的两下都跟上了：离线估计各约 55 mm
        assertTrue("快推只算出 ${pathBetween(9, 10)} mm", pathBetween(9, 10) > 80.0)
        // 猛推之后手机在 13.3 秒前后停下：速度估计带着积分误差，也要尽快停住，不能一路飘下去
        assertEquals(State.REST, stateAt(13.8))
        assertTrue("猛推结束后还在动：${pathBetween(14, 16)} mm", pathBetween(14, 16) < 0.05)
        // 17.35 秒拿起，18.5 秒放回原处：马上恢复，接下来 18.9 到 20.7 秒的三次推动都要算
        assertEquals(State.LIFTED, stateAt(17.5))
        assertEquals(State.REST, stateAt(18.8))
        assertTrue("放回后的推动只算出 ${pathBetween(18, 21)} mm", pathBetween(18, 21) > 15.0)
        // 拿到空中晃了将近一米：光标基本不动
        assertTrue("空中晃动时动了 ${pathBetween(32, 34)} mm", pathBetween(32, 34) < 1.0)
        assertEquals(State.REST, stateAt(34.5))
    }
}
