package io.github.zhjx922.palmo.mouse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import io.github.zhjx922.palmo.core.Haptics
import io.github.zhjx922.palmo.core.PointerSink
import io.github.zhjx922.palmo.touchpad.WakeScheduler
import kotlin.math.max

/**
 * 标准鼠标模式的屏幕：上半部分是左键、滚轮条、右键，下半部分留给手掌握持，不响应触摸。
 * 这里只负责把触点分到各个区域和驱动按下动画，按键逻辑在 [MouseButtonsController]，
 * 画法在 [MouseRenderer]。
 */
@SuppressLint("ViewConstructor")
class MouseModeView(
    context: Context,
    sink: PointerSink,
    private val haptics: Haptics,
    private val desk: DeskMouse,
) : View(context) {
    /** 设置页改动后由界面层写进来。 */
    var buttonSettings = MouseButtonSettings()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var skin: MouseSkin
        get() = renderer.skin
        set(value) {
            if (renderer.skin == value) return
            renderer.skin = value
            invalidate()
        }

    private val renderer = MouseRenderer(
        dp = dp(1f),
        labelSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics),
    )

    // 按下程度 0 到 1，朝着实际状态做一小段过渡
    private var leftPress = 0f
    private var rightPress = 0f
    private var wheelPress = 0f
    private var lastFrameMs = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val wake = Runnable { controller.onWake(SystemClock.uptimeMillis()) }

    private val controller: MouseButtonsController = MouseButtonsController(
        sink = sink,
        scheduler = object : WakeScheduler {
            override fun wakeAt(timeMs: Long) {
                mainHandler.removeCallbacks(wake)
                mainHandler.postAtTime(wake, timeMs)
            }

            override fun cancelWake() {
                mainHandler.removeCallbacks(wake)
            }
        },
        feedback = object : MouseButtonsController.Feedback {
            override fun impact(event: String) = desk.impact(event)

            override fun haptic(strong: Boolean) {
                desk.note(if (strong) "haptic_strong" else "haptic_light")
                if (strong) haptics.press() else haptics.tick()
            }

            override fun changed() = invalidate()
        },
        settings = { buttonSettings },
    )

    private val mmPerPxY: Float
    private val pxPerMm: Float

    private val leftKey = RectF()
    private val rightKey = RectF()
    private val wheel = RectF()
    private var keysBottom = 0f

    init {
        val dm = resources.displayMetrics
        // 个别机型上报的物理 DPI 不可信，明显离谱时退回到逻辑密度
        val ydpi = dm.ydpi.takeIf { it in 100f..1000f } ?: dm.densityDpi.toFloat()
        mmPerPxY = MM_PER_INCH / ydpi
        pxPerMm = ydpi / MM_PER_INCH
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val margin = dp(10f)
        val gap = dp(8f)
        keysBottom = h * KEYS_HEIGHT_FRACTION
        val wheelWidth = max(w * WHEEL_WIDTH_FRACTION, WHEEL_MIN_WIDTH_MM * pxPerMm)
        val wheelLeft = (w - wheelWidth) / 2f
        leftKey.set(margin, margin / 2f, wheelLeft - gap, keysBottom)
        wheel.set(wheelLeft, margin / 2f, wheelLeft + wheelWidth, keysBottom)
        rightKey.set(wheelLeft + wheelWidth + gap, margin / 2f, w - margin, keysBottom)
        renderer.layout(leftKey, wheel, rightKey, MouseButtonsController.DETENT_MM * pxPerMm)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val step = if (lastFrameMs == 0L) 1f else (now - lastFrameMs) / PRESS_ANIMATION_MS
        lastFrameMs = now
        leftPress = approach(leftPress, controller.leftKeyPressed, step)
        rightPress = approach(rightPress, controller.rightKeyPressed, step)
        wheelPress = approach(wheelPress, controller.wheelTouched, step)

        renderer.draw(
            canvas,
            width.toFloat(), height.toFloat(),
            leftPress, rightPress, wheelPress,
            controller.wheelOffsetMm, pxPerMm,
            if (buttonSettings.leftHanded) "右键" else "左键",
            if (buttonSettings.leftHanded) "左键" else "右键",
        )

        val settled = leftPress == target(controller.leftKeyPressed) &&
            rightPress == target(controller.rightKeyPressed) &&
            wheelPress == target(controller.wheelTouched)
        // 动画结束就停，平时不重画
        if (settled) lastFrameMs = 0L else postInvalidateOnAnimation()
    }

    private fun target(pressed: Boolean) = if (pressed) 1f else 0f

    private fun approach(value: Float, pressed: Boolean, step: Float): Float {
        val goal = target(pressed)
        return if (value < goal) minOf(goal, value + step) else maxOf(goal, value - step)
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
                for (h in 0 until event.historySize) {
                    val t = event.getHistoricalEventTime(h)
                    for (i in 0 until count) {
                        controller.onMove(t, event.getPointerId(i), event.getHistoricalY(i, h) * mmPerPxY)
                    }
                }
                for (i in 0 until count) {
                    controller.onMove(event.eventTime, event.getPointerId(i), event.getY(i) * mmPerPxY)
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                // 系统判定为手掌误触的触点会带着取消标记抬起
                val canceled = event.flags and MotionEvent.FLAG_CANCELED != 0
                controller.onUp(event.eventTime, event.getPointerId(event.actionIndex), canceled)
            }
            MotionEvent.ACTION_CANCEL -> controller.onCancel()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        // 切到别的模式或退到后台时，别留下按着不放的键和还在跑的惯性滚动
        controller.onCancel()
        super.onDetachedFromWindow()
    }

    private fun down(event: MotionEvent) {
        val i = event.actionIndex
        val y = event.getY(i)
        controller.onDown(event.eventTime, event.getPointerId(i), zoneAt(event.getX(i), y), y * mmPerPxY)
    }

    /** 按键之间的缝隙归给相邻的按键，手指压在缝上也有反应。 */
    private fun zoneAt(x: Float, y: Float): MouseButtonsController.Zone = when {
        y > keysBottom -> MouseButtonsController.Zone.GRIP
        x < wheel.left -> MouseButtonsController.Zone.LEFT_KEY
        x > wheel.right -> MouseButtonsController.Zone.RIGHT_KEY
        else -> MouseButtonsController.Zone.WHEEL
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        /** 按键区占这块界面高度的比例，其余是握持区。界面层摆放提示文字时也要用。 */
        const val KEYS_HEIGHT_FRACTION = 0.46f
        private const val WHEEL_WIDTH_FRACTION = 0.22f
        private const val WHEEL_MIN_WIDTH_MM = 11f
        private const val MM_PER_INCH = 25.4f
        /** 按下和弹起的过渡时长。 */
        private const val PRESS_ANIMATION_MS = 60f
    }
}
