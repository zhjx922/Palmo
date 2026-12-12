package io.github.zhjx922.palmo.touchpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import io.github.zhjx922.palmo.core.Haptics
import io.github.zhjx922.palmo.core.MouseButton
import io.github.zhjx922.palmo.core.PointerSink

/**
 * 触摸板的触摸面。把像素换算成毫米，把触摸事件逐个采样交给 [TouchpadGestureEngine]，
 * 替引擎定时（轻点后的延迟松开、惯性滚动、三指拖移的续拖窗口），并画出触控板和触控反馈。
 *
 * 整个 View 都算触摸面，板子外面那一圈边距只是外观。
 */
@SuppressLint("ViewConstructor")
class TouchpadView(context: Context, sink: PointerSink, private val haptics: Haptics) : View(context) {
    /** 设置页改动后由界面层写进来，引擎每次用到时读最新值。 */
    @Volatile
    var touchpadSettings = TouchpadSettings()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val wake = Runnable { engine.onWake(SystemClock.uptimeMillis()) }

    private val skin = TouchpadSkin(dp(1f))

    /** 一个手指光点。抬起后 [liftedAt] 记下时间，淡出后删掉。 */
    private class Finger(val id: Int, var x: Float, var y: Float) {
        var liftedAt = 0L
    }

    private class Ripple(val x: Float, val y: Float, val start: Long, val color: Int)

    private val fingers = ArrayList<Finger>(5)
    private val ripples = ArrayList<Ripple>(4)
    private var dragging = false
    /** 最近一次抬起时各触点的重心，点击涟漪画在这里。 */
    private var upX = 0f
    private var upY = 0f

    private val engine: TouchpadGestureEngine = TouchpadGestureEngine(
        sink = sink,
        scheduler = object : WakeScheduler {
            // 触摸事件的时间戳和 Handler 用的是同一个时钟（uptimeMillis）
            override fun wakeAt(timeMs: Long) {
                mainHandler.removeCallbacks(wake)
                mainHandler.postAtTime(wake, timeMs)
            }

            override fun cancelWake() {
                mainHandler.removeCallbacks(wake)
            }
        },
        settings = { touchpadSettings },
        feedback = object : TouchpadFeedback {
            override fun click(button: MouseButton) {
                haptics.press()
                val color = when (button) {
                    MouseButton.LEFT -> TouchpadSkin.CLICK_COLOR
                    MouseButton.RIGHT -> TouchpadSkin.RIGHT_CLICK_COLOR
                    MouseButton.MIDDLE -> TouchpadSkin.MIDDLE_CLICK_COLOR
                }
                ripples += Ripple(upX, upY, SystemClock.uptimeMillis(), color)
                invalidate()
            }

            override fun dragStarted() {
                haptics.press()
                dragging = true
                invalidate()
            }

            override fun dragEnded() {
                haptics.tick()
                dragging = false
                invalidate()
            }

            override fun scrollStarted() = haptics.tick()
        },
    )

    private val mmPerPxX: Float
    private val mmPerPxY: Float
    private val pxPerMm: Float

    private var ids = IntArray(INITIAL_POINTERS)
    private var xs = FloatArray(INITIAL_POINTERS)
    private var ys = FloatArray(INITIAL_POINTERS)

    init {
        val dm = resources.displayMetrics
        // 个别机型上报的物理 DPI 不可信，明显离谱时退回到逻辑密度
        val xdpi = dm.xdpi.takeIf { it in 100f..1000f } ?: dm.densityDpi.toFloat()
        val ydpi = dm.ydpi.takeIf { it in 100f..1000f } ?: dm.densityDpi.toFloat()
        mmPerPxX = MM_PER_INCH / xdpi
        mmPerPxY = MM_PER_INCH / ydpi
        pxPerMm = xdpi / MM_PER_INCH
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        skin.layout(w, h, FINGER_RADIUS_MM * pxPerMm)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        skin.drawPad(canvas, dragging)

        var animating = false
        var touchingCount = 0
        var sumX = 0f
        var sumY = 0f
        val fingerIt = fingers.iterator()
        while (fingerIt.hasNext()) {
            val f = fingerIt.next()
            val alpha = if (f.liftedAt == 0L) 1f else 1f - (now - f.liftedAt) / FINGER_FADE_MS
            if (alpha <= 0f) {
                fingerIt.remove()
                continue
            }
            if (f.liftedAt == 0L) {
                touchingCount++
                sumX += f.x
                sumY += f.y
            } else {
                animating = true
            }
            skin.drawFinger(canvas, f.x, f.y, alpha)
        }
        if (dragging && touchingCount > 0) skin.drawDragHalo(canvas, sumX / touchingCount, sumY / touchingCount)

        val rippleIt = ripples.iterator()
        while (rippleIt.hasNext()) {
            val ripple = rippleIt.next()
            val progress = (now - ripple.start) / RIPPLE_MS
            if (progress >= 1f) {
                rippleIt.remove()
                continue
            }
            animating = true
            skin.drawRipple(canvas, ripple.x, ripple.y, progress, ripple.color)
        }
        // 只有淡出和涟漪需要逐帧画，结束就停
        if (animating) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 默认触摸事件会攒到下一帧再派发，关掉它可以少等最多一帧
                requestUnbufferedDispatch(event)
                down(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> down(event)
            MotionEvent.ACTION_MOVE -> {
                val count = event.pointerCount
                ensureCapacity(count)
                for (i in 0 until count) ids[i] = event.getPointerId(i)
                for (h in 0 until event.historySize) {
                    for (i in 0 until count) {
                        xs[i] = event.getHistoricalX(i, h) * mmPerPxX
                        ys[i] = event.getHistoricalY(i, h) * mmPerPxY
                    }
                    engine.onMove(event.getHistoricalEventTime(h), count, ids, xs, ys)
                }
                for (i in 0 until count) {
                    xs[i] = event.getX(i) * mmPerPxX
                    ys[i] = event.getY(i) * mmPerPxY
                    fingerOf(ids[i])?.let { f ->
                        f.x = event.getX(i)
                        f.y = event.getY(i)
                    }
                }
                engine.onMove(event.eventTime, count, ids, xs, ys)
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                var sx = 0f
                var sy = 0f
                for (i in 0 until event.pointerCount) {
                    sx += event.getX(i)
                    sy += event.getY(i)
                }
                upX = sx / event.pointerCount
                upY = sy / event.pointerCount
                val id = event.getPointerId(event.actionIndex)
                fingerOf(id)?.liftedAt = SystemClock.uptimeMillis()
                engine.onUp(event.eventTime, id)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                liftAll()
                engine.onCancel(event.eventTime)
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        // 切到别的模式或退到后台时，别留下按着不放的左键和还在跑的惯性
        engine.onCancel(SystemClock.uptimeMillis())
        super.onDetachedFromWindow()
    }

    private fun down(event: MotionEvent) {
        val i = event.actionIndex
        val id = event.getPointerId(i)
        fingers.removeAll { it.id == id }
        fingers += Finger(id, event.getX(i), event.getY(i))
        engine.onDown(event.eventTime, id, event.getX(i) * mmPerPxX, event.getY(i) * mmPerPxY)
        invalidate()
    }

    private fun fingerOf(id: Int): Finger? = fingers.firstOrNull { it.id == id && it.liftedAt == 0L }

    private fun liftAll() {
        val now = SystemClock.uptimeMillis()
        for (f in fingers) if (f.liftedAt == 0L) f.liftedAt = now
        invalidate()
    }

    private fun ensureCapacity(count: Int) {
        if (count <= ids.size) return
        ids = IntArray(count)
        xs = FloatArray(count)
        ys = FloatArray(count)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private companion object {
        const val MM_PER_INCH = 25.4f
        const val INITIAL_POINTERS = 10
        const val FINGER_RADIUS_MM = 9f
        const val FINGER_FADE_MS = 150f
        const val RIPPLE_MS = 260f
    }
}
