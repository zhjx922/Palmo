package io.github.zhjx922.palmo.touchpad

import io.github.zhjx922.palmo.core.MotionSource
import io.github.zhjx922.palmo.core.MouseButton
import io.github.zhjx922.palmo.core.PointerAction
import io.github.zhjx922.palmo.core.PointerSink
import kotlin.math.abs
import kotlin.math.hypot

data class TouchpadSettings(
    val tapToClick: Boolean = true,
    /** 轻点后立刻按住再滑动 = 拖拽。开着时单击会晚 [TouchpadGestureEngine.TAP_DRAG_WINDOW_MS] 才松开。 */
    val tapDrag: Boolean = true,
    /** 内容跟着手指走（和 Mac 触控板默认方向一致）。 */
    val naturalScroll: Boolean = true,
    /** 三指按住滑动 = 按住左键拖拽，和 macOS 的"三指拖移"一样。 */
    val threeFingerDrag: Boolean = true,
)

/** 手势的关键时刻，界面据此画触控反馈、发震动。都在输入线程上同步调用。 */
interface TouchpadFeedback {
    /** 轻点产生了一次点击（双击的第二下也算一次）。 */
    fun click(button: MouseButton) {}

    /** 三指拖移按下了左键。 */
    fun dragStarted() {}

    /** 三指拖移松开了左键。 */
    fun dragEnded() {}

    /** 双指滚动开始。 */
    fun scrollStarted() {}

    companion object {
        val NONE = object : TouchpadFeedback {}
    }
}

/** 引擎需要宿主在指定时刻回调 [TouchpadGestureEngine.onWake]。同一时刻只会有一个待办，新的覆盖旧的。 */
interface WakeScheduler {
    fun wakeAt(timeMs: Long)
    fun cancelWake()
}

/**
 * 触摸板手势状态机。坐标单位毫米、时间单位毫秒，不依赖 Android 类，可以直接单元测试。
 *
 * - 单指滑动：移动光标
 * - 单指轻点：左键；连点两次是双击；轻点后立刻按住再滑动是拖拽
 * - 双指轻点：右键；三指轻点：中键
 * - 双指滑动：滚动，松手后有惯性
 * - 三指滑动：按住左键拖拽。全部抬起后左键先不松，[THREE_DRAG_GRACE_MS] 之内三指放回来就接着拖
 */
class TouchpadGestureEngine(
    private val sink: PointerSink,
    private val scheduler: WakeScheduler,
    private val settings: () -> TouchpadSettings = { TouchpadSettings() },
    private val feedback: TouchpadFeedback = TouchpadFeedback.NONE,
) {
    private class Touch(val id: Int, x: Float, y: Float) {
        val startX = x
        val startY = y
        var x = x
        var y = y
    }

    private enum class Axis { FREE, X, Y }

    // 一次触摸：从第一根手指按下到全部抬起
    private val touches = ArrayList<Touch>(4)
    private var sequenceStart = 0L
    private var maxFingers = 0
    private var exceededTapTravel = false
    private var lastSampleTime = 0L

    // 单指移动
    private var moveArmed = false
    private var deadAfterMulti = false
    private var singleSince = 0L
    private var anchorX = 0f
    private var anchorY = 0f

    // 双指滚动
    private var centroidX = 0f
    private var centroidY = 0f
    private var pendingScrollX = 0f
    private var pendingScrollY = 0f
    private var scrolling = false
    private var scrollAxis = Axis.FREE
    private var crossTravel = 0f
    private var scrollEndedAt = NEVER
    private val inertia = ScrollInertia()

    // 轻点与拖拽
    private var leftHeld = false
    private var tapDeadline = NEVER
    private var dragTouch = false

    // 三指拖移
    private var threeDragging = false
    /** 拖移中全部抬起后又按了下来，还不知道是接着拖还是要结束。 */
    private var threeResuming = false
    private var threeGraceDeadline = NEVER

    fun onDown(timeMs: Long, id: Int, x: Float, y: Float) {
        inertia.stop()
        if (touches.isEmpty()) {
            sequenceStart = timeMs
            maxFingers = 0
            exceededTapTravel = false
            moveArmed = false
            deadAfterMulti = false
            scrolling = false
            scrollEndedAt = NEVER
            // 上一次轻点的左键还按着：这次触摸接在它后面，可能是拖拽，也可能是双击的第二下
            dragTouch = leftHeld
            if (dragTouch) tapDeadline = NEVER
            if (threeDragging) {
                threeResuming = true
                threeGraceDeadline = NEVER
            }
        } else if (dragTouch && !moveArmed) {
            // 还没拖起来就落下了第二根手指，说明不是拖拽
            dragTouch = false
            releaseLeft()
        }
        touches.removeAll { it.id == id }
        touches.add(Touch(id, x, y))
        if (touches.size > maxFingers) maxFingers = touches.size
        if (touches.size >= 2) {
            rebaseMulti()
            // 滚到一半抬起一根手指又放回来：接着滚，惯性以最后一次抬起为准
            scrollEndedAt = NEVER
        }
        if (threeResuming && touches.size >= 3) threeResuming = false
        if (threeDragging) rebaseCentroid()
        lastSampleTime = timeMs
        reschedule()
    }

    /** 一次采样里所有触点的位置，[count] 是有效个数。 */
    fun onMove(timeMs: Long, count: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        if (touches.isEmpty()) return
        val dt = (timeMs - lastSampleTime).coerceAtLeast(1L).toFloat()

        if (threeDragging && !threeResuming) {
            // 拖移途中抬起一两根手指也接着拖，跟着剩下手指的重心走
            for (t in touches) {
                val i = indexOf(ids, count, t.id)
                if (i >= 0) {
                    t.x = xs[i]
                    t.y = ys[i]
                }
            }
            val cx = centroid { it.x }
            val cy = centroid { it.y }
            val dx = cx - centroidX
            val dy = cy - centroidY
            centroidX = cx
            centroidY = cy
            if (dx != 0f || dy != 0f) sink.send(PointerAction.Move(dx, dy, dt, MotionSource.TOUCHPAD))
            lastSampleTime = timeMs
            return
        }

        if (touches.size == 1) {
            val t = touches[0]
            val i = indexOf(ids, count, t.id)
            if (i < 0) return
            moveSingle(timeMs, dt, t, xs[i], ys[i])
            t.x = xs[i]
            t.y = ys[i]
        } else {
            for (t in touches) {
                val i = indexOf(ids, count, t.id)
                if (i >= 0) {
                    t.x = xs[i]
                    t.y = ys[i]
                }
            }
            val cx = centroid { it.x }
            val cy = centroid { it.y }
            moveMulti(timeMs, dt, cx - centroidX, cy - centroidY)
            centroidX = cx
            centroidY = cy
        }

        if (!exceededTapTravel) {
            for (t in touches) {
                if (hypot(t.x - t.startX, t.y - t.startY) > TAP_MAX_TRAVEL_MM) {
                    exceededTapTravel = true
                    break
                }
            }
        }
        lastSampleTime = timeMs
    }

    fun onUp(timeMs: Long, id: Int) {
        val index = touches.indexOfFirst { it.id == id }
        if (index < 0) return
        val before = touches.size
        touches.removeAt(index)

        if (before == 2 && scrolling && scrollEndedAt == NEVER) {
            scrollEndedAt = timeMs
            inertia.release(timeMs)
        }
        when {
            threeDragging && !threeResuming && touches.isNotEmpty() -> rebaseCentroid()
            touches.size >= 2 -> rebaseMulti()
            touches.size == 1 -> {
                // 多指手势之后剩下的那根手指先不动光标，否则两指不同时抬起会把光标带跑
                deadAfterMulti = true
                singleSince = timeMs
                anchorX = touches[0].x
                anchorY = touches[0].y
            }
        }
        lastSampleTime = timeMs
        if (touches.isEmpty()) finishSequence(timeMs)
    }

    fun onCancel(timeMs: Long) {
        touches.clear()
        dragTouch = false
        tapDeadline = NEVER
        inertia.stop()
        if (leftHeld) releaseLeft()
        if (threeDragging) endThreeDrag()
        reschedule()
    }

    /** 宿主在 [WakeScheduler.wakeAt] 指定的时刻回调。 */
    fun onWake(nowMs: Long) {
        if (tapDeadline != NEVER && nowMs >= tapDeadline) {
            tapDeadline = NEVER
            if (leftHeld && touches.isEmpty()) releaseLeft()
        }
        if (threeGraceDeadline != NEVER && nowMs >= threeGraceDeadline) {
            threeGraceDeadline = NEVER
            if (threeDragging && touches.isEmpty()) endThreeDrag()
        }
        if (inertia.step(nowMs)) emitScroll(inertia.stepX, inertia.stepY)
        reschedule()
    }

    private fun moveSingle(timeMs: Long, dt: Float, t: Touch, nx: Float, ny: Float) {
        if (deadAfterMulti) {
            if (timeMs - singleSince < REARM_DELAY_MS) return
            if (hypot(nx - anchorX, ny - anchorY) < REARM_TRAVEL_MM) return
            deadAfterMulti = false
            moveArmed = true
            return
        }
        if (!moveArmed) {
            // 起步死区：手指按下和抬起时接触面会晃一下，不滤掉的话轻点前光标会先挪走
            if (hypot(nx - t.startX, ny - t.startY) < MOVE_SLOP_MM) return
            moveArmed = true
            // 三指拖移的等待窗口里改用单指移动：拖移到此结束
            if (threeResuming) endThreeDrag()
            return
        }
        val dx = nx - t.x
        val dy = ny - t.y
        if (dx != 0f || dy != 0f) sink.send(PointerAction.Move(dx, dy, dt, MotionSource.TOUCHPAD))
    }

    private fun moveMulti(timeMs: Long, dt: Float, dcx: Float, dcy: Float) {
        // 只有一开始就是三指的触摸才算拖移：滚动或单指移动途中加上的手指不算
        if (touches.size == 3 && !threeDragging && !scrolling && !moveArmed && settings().threeFingerDrag) {
            pendingScrollX += dcx
            pendingScrollY += dcy
            if (hypot(pendingScrollX, pendingScrollY) < THREE_DRAG_START_MM) return
            threeDragging = true
            sink.send(PointerAction.Button(MouseButton.LEFT, true))
            feedback.dragStarted()
            sink.send(PointerAction.Move(pendingScrollX, pendingScrollY, dt, MotionSource.TOUCHPAD))
            pendingScrollX = 0f
            pendingScrollY = 0f
            return
        }
        // 其余三指及以上的情况只识别轻点
        if (touches.size != 2) return
        if (!scrolling) {
            pendingScrollX += dcx
            pendingScrollY += dcy
            if (hypot(pendingScrollX, pendingScrollY) < SCROLL_START_MM) return
            scrolling = true
            val ax = abs(pendingScrollX)
            val ay = abs(pendingScrollY)
            scrollAxis = when {
                ay >= AXIS_LOCK_RATIO * ax -> Axis.Y
                ax >= AXIS_LOCK_RATIO * ay -> Axis.X
                else -> Axis.FREE
            }
            crossTravel = 0f
            inertia.begin(timeMs)
            feedback.scrollStarted()
            // 起步前攒下的位移一起发出去，但不拿它估计速度（它跨了好几个采样）
            emitScroll(
                if (scrollAxis == Axis.Y) 0f else pendingScrollX,
                if (scrollAxis == Axis.X) 0f else pendingScrollY,
            )
            return
        }

        var dx = dcx
        var dy = dcy
        when (scrollAxis) {
            Axis.Y -> {
                crossTravel += dx
                if (abs(crossTravel) > AXIS_UNLOCK_MM) scrollAxis = Axis.FREE else dx = 0f
            }
            Axis.X -> {
                crossTravel += dy
                if (abs(crossTravel) > AXIS_UNLOCK_MM) scrollAxis = Axis.FREE else dy = 0f
            }
            Axis.FREE -> {}
        }
        inertia.track(timeMs, dx, dy, dt)
        emitScroll(dx, dy)
    }

    private fun finishSequence(timeMs: Long) {
        if (threeDragging) {
            if (threeResuming) {
                // 等待窗口里只是轻点了一下：拖移结束，这一下不算点击
                endThreeDrag()
            } else {
                threeGraceDeadline = timeMs + THREE_DRAG_GRACE_MS
            }
            dragTouch = false
            reschedule()
            return
        }
        val duration = timeMs - sequenceStart
        val tapLimit = if (maxFingers == 1) TAP_MAX_MS else MULTI_TAP_MAX_MS
        val isTap = !exceededTapTravel && !scrolling && duration <= tapLimit
        val s = settings()

        if (dragTouch) {
            dragTouch = false
            if (isTap && maxFingers == 1 && !moveArmed) {
                // 轻点之后紧跟着又一次轻点：双击。第二下的松开同样延后，后面还能接拖拽
                sink.send(PointerAction.Button(MouseButton.LEFT, false))
                sink.send(PointerAction.Button(MouseButton.LEFT, true))
                feedback.click(MouseButton.LEFT)
                tapDeadline = timeMs + TAP_DRAG_WINDOW_MS
            } else {
                releaseLeft()
            }
        } else if (isTap && s.tapToClick) {
            when (maxFingers) {
                1 -> {
                    sink.send(PointerAction.Button(MouseButton.LEFT, true))
                    feedback.click(MouseButton.LEFT)
                    if (s.tapDrag) {
                        leftHeld = true
                        tapDeadline = timeMs + TAP_DRAG_WINDOW_MS
                    } else {
                        sink.send(PointerAction.Button(MouseButton.LEFT, false))
                    }
                }
                2 -> click(MouseButton.RIGHT)
                3 -> click(MouseButton.MIDDLE)
            }
        }

        if (scrollEndedAt != NEVER && timeMs - scrollEndedAt <= FLING_LIFT_WINDOW_MS) inertia.start(timeMs)
        reschedule()
    }

    private fun click(button: MouseButton) {
        sink.send(PointerAction.Button(button, true))
        sink.send(PointerAction.Button(button, false))
        feedback.click(button)
    }

    private fun endThreeDrag() {
        threeDragging = false
        threeResuming = false
        threeGraceDeadline = NEVER
        sink.send(PointerAction.Button(MouseButton.LEFT, false))
        feedback.dragEnded()
    }

    private fun releaseLeft() {
        leftHeld = false
        sink.send(PointerAction.Button(MouseButton.LEFT, false))
    }

    private fun emitScroll(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        // 三指拖移的等待窗口里改成了双指滚动：先结束拖移，别带着左键滚
        if (threeResuming) endThreeDrag()
        val sign = if (settings().naturalScroll) 1f else -1f
        sink.send(PointerAction.Scroll(dx * sign, dy * sign))
    }

    private fun rebaseMulti() {
        centroidX = centroid { it.x }
        centroidY = centroid { it.y }
        pendingScrollX = 0f
        pendingScrollY = 0f
        if (touches.size != 2) {
            // 滚动途中落下第三根手指：滚动到此为止，也不要惯性
            inertia.clearVelocity()
        }
    }

    private fun rebaseCentroid() {
        centroidX = centroid { it.x }
        centroidY = centroid { it.y }
    }

    private inline fun centroid(coordinate: (Touch) -> Float): Float {
        var sum = 0f
        for (t in touches) sum += coordinate(t)
        return sum / touches.size
    }

    private fun indexOf(ids: IntArray, count: Int, id: Int): Int {
        for (i in 0 until count) if (ids[i] == id) return i
        return -1
    }

    private fun reschedule() {
        val next = minOf(tapDeadline, threeGraceDeadline, inertia.nextTickMs)
        if (next == NEVER) scheduler.cancelWake() else scheduler.wakeAt(next)
    }

    companion object {
        private const val NEVER = Long.MAX_VALUE

        /** 单指轻点：按下到抬起不超过这么久。 */
        const val TAP_MAX_MS = 200L
        /** 多指很难同时落下和抬起，给得宽一些。 */
        const val MULTI_TAP_MAX_MS = 280L
        /** 任何一根手指离开落点超过这么远，就不算轻点。 */
        const val TAP_MAX_TRAVEL_MM = 1.8f
        /** 轻点之后等这么久：期间再按下就是拖拽或双击，否则松开左键。 */
        const val TAP_DRAG_WINDOW_MS = 180L

        const val MOVE_SLOP_MM = 0.6f
        const val REARM_DELAY_MS = 150L
        const val REARM_TRAVEL_MM = 2f

        const val SCROLL_START_MM = 1f
        /** 起步时主方向位移是另一方向的这么多倍，就锁定成单轴滚动。 */
        private const val AXIS_LOCK_RATIO = 2f
        /** 锁轴后另一方向累计走了这么远，解除锁定。 */
        private const val AXIS_UNLOCK_MM = 5f

        /** 三指的重心移动超过这么远，开始拖移。 */
        const val THREE_DRAG_START_MM = 1.5f
        /** 三指拖移全部抬起后，左键再按住这么久，期间三指放回来就接着拖。 */
        const val THREE_DRAG_GRACE_MS = 300L

        /** 滚动结束后这么久之内抬起最后一根手指，才触发惯性。 */
        private const val FLING_LIFT_WINDOW_MS = 100L
    }
}
