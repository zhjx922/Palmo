package io.github.zhjx922.palmo.mouse

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 按皮肤画出两个立体按键和中间的圆柱滚轮。只管画，不管触摸。
 *
 * 鼠标模式的界面和设置页里的皮肤缩略图共用它，所以尺寸都从外面传进来：[dp] 是一个 dp 合多少像素。
 */
class MouseRenderer(private val dp: Float, labelSizePx: Float) {
    var skin: MouseSkin = MouseSkin.DEFAULT
        set(value) {
            if (field == value) return
            field = value
            rebuild()
        }

    private val leftKey = RectF()
    private val rightKey = RectF()
    private val slot = RectF()
    private val cylinder = RectF()
    private val slotPath = Path()
    private var ribStep = 1f
    private var laidOut = false

    private val maxDepth = 6f * dp
    private val minDepth = 1.5f * dp
    private val corner = 22f * dp

    private val side = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftFace = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightFace = Paint(Paint.ANTI_ALIAS_FLAG)
    private val overlay = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftHighlight = highlightPaint()
    private val rightHighlight = highlightPaint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = labelSizePx
        isFakeBoldText = true
    }
    private val bodyFill = Paint()
    private val slotFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slotShade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wheelBody = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wheelSides = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rib = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /** 摆放按键和滚轮。[ribStepPx] 是滚轮正中间相邻两道棱的间距，正好是滚一格的手指行程。 */
    fun layout(left: RectF, wheel: RectF, right: RectF, ribStepPx: Float) {
        leftKey.set(left)
        rightKey.set(right)
        slot.set(wheel)
        ribStep = ribStepPx
        cylinder.set(slot.left + 5f * dp, slot.top + 7f * dp, slot.right - 5f * dp, slot.bottom - 7f * dp)
        slotPath.reset()
        slotPath.addRoundRect(slot, corner, corner, Path.Direction.CW)
        laidOut = true
        rebuild()
    }

    /**
     * 画一帧，铺满 [width] × [height]。不用 drawColor：Compose 里的 AndroidView 不按 View 的边界裁剪，
     * drawColor 会把上面的顶栏也盖掉。[leftPress]、[rightPress]、[wheelPress] 是按下的程度，0 是弹起、1 是按到底，
     * 中间值用于过渡动画。[wheelOffsetMm] 是滚轮转过的距离，用来摆放棱的位置。
     */
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        leftPress: Float,
        rightPress: Float,
        wheelPress: Float,
        wheelOffsetMm: Float,
        pxPerMm: Float,
        leftLabel: String,
        rightLabel: String,
    ) {
        bodyFill.color = skin.body
        canvas.drawRect(0f, 0f, width, height, bodyFill)
        if (!laidOut) return
        drawKey(canvas, leftKey, leftPress, leftFace, leftHighlight, leftLabel)
        drawKey(canvas, rightKey, rightPress, rightFace, rightHighlight, rightLabel)
        drawWheel(canvas, wheelPress, wheelOffsetMm * pxPerMm)
    }

    private fun drawKey(canvas: Canvas, rect: RectF, press: Float, face: Paint, highlight: Paint, text: String) {
        val depth = lerp(maxDepth, minDepth, press)
        val sink = maxDepth - depth
        // 侧壁连同投影：键面下面露出来的那一圈。按下时侧壁变薄，投影收紧
        side.color = skin.keySide
        side.setShadowLayer(lerp(12f * dp, 4f * dp, press), 0f, lerp(5f * dp, 1.5f * dp, press), skin.shadow)
        canvas.drawRoundRect(rect.left, rect.top + sink, rect.right, rect.bottom, corner, corner, side)

        // 键面的高度不变，按下就是整体往下沉
        canvas.save()
        canvas.translate(0f, sink)
        val top = rect.top
        val bottom = rect.bottom - maxDepth
        canvas.drawRoundRect(rect.left, top, rect.right, bottom, corner, corner, face)
        if (press > 0f) {
            overlay.color = scaleAlpha(skin.keyPressOverlay, press)
            canvas.drawRoundRect(rect.left, top, rect.right, bottom, corner, corner, overlay)
        }
        val inset = highlight.strokeWidth / 2f
        canvas.drawRoundRect(rect.left + inset, top + inset, rect.right - inset, bottom - inset, corner, corner, highlight)
        if (skin.glows && press > 0f) {
            glow.alpha = (255 * press).toInt()
            glow.setShadowLayer(10f * dp, 0f, 0f, scaleAlpha(skin.glowA, press))
            canvas.drawRoundRect(rect.left + dp, top + dp, rect.right - dp, bottom - dp, corner, corner, glow)
        }

        // 刻进键面的字：深色皮肤在字的上沿压一道暗边，浅色皮肤在下沿留一道亮边
        val cx = rect.centerX()
        val cy = (top + bottom) / 2f - (label.ascent() + label.descent()) / 2f
        label.color = skin.labelEmboss
        canvas.drawText(text, cx, cy + if (skin.light) dp else -dp, label)
        label.color = skin.label
        canvas.drawText(text, cx, cy, label)
        canvas.restore()
    }

    private fun drawWheel(canvas: Canvas, press: Float, offsetPx: Float) {
        // 凹槽，上沿压一道内阴影，显得滚轮是嵌进去的
        canvas.drawRoundRect(slot, corner, corner, slotFill)
        canvas.save()
        canvas.clipPath(slotPath)
        canvas.drawRect(slot.left, slot.top, slot.right, slot.top + 14f * dp, slotShade)
        canvas.restore()

        canvas.save()
        canvas.translate(0f, press * 1.5f * dp)
        val radius = min(cylinder.width() / 2f, 14f * dp)
        canvas.drawRoundRect(cylinder, radius, radius, wheelBody)
        canvas.drawRoundRect(cylinder, radius, radius, wheelSides)

        // 圆柱上的棱：按转角摆放，越靠近上下两端越密、越细、越暗，滚动时看起来是轮子在转
        val half = cylinder.height() / 2f - radius / 2f
        val r = half / sin(MAX_ANGLE)
        val step = ribStep / r
        val phase = ((offsetPx / r) % step + step) % step
        val cy = cylinder.centerY()
        val ribInset = cylinder.width() * 0.22f
        val first = floor((-MAX_ANGLE - phase) / step).toInt()
        val last = floor((MAX_ANGLE - phase) / step).toInt() + 1
        for (k in first..last) {
            val angle = phase + k * step
            if (angle <= -MAX_ANGLE || angle >= MAX_ANGLE) continue
            val facing = cos(angle)
            val y = cy + r * sin(angle)
            rib.strokeWidth = lerp(0.6f * dp, 2.4f * dp, facing)
            rib.alpha = (255 * facing.pow(1.5f)).toInt()
            canvas.drawLine(cylinder.left + ribInset, y, cylinder.right - ribInset, y, rib)
        }
        if (press > 0f) {
            overlay.color = scaleAlpha(skin.keyPressOverlay, press)
            canvas.drawRoundRect(cylinder, radius, radius, overlay)
        }
        canvas.restore()
    }

    /** 皮肤或尺寸变了：重建所有渐变。 */
    private fun rebuild() {
        if (!laidOut) return
        leftFace.shader = faceGradient(leftKey)
        rightFace.shader = faceGradient(rightKey)
        leftHighlight.shader = highlightGradient(leftKey)
        rightHighlight.shader = highlightGradient(rightKey)
        glow.shader = if (skin.glows) {
            LinearGradient(leftKey.left, 0f, rightKey.right, 0f, skin.glowA, skin.glowB, Shader.TileMode.CLAMP)
        } else {
            null
        }

        slotFill.color = skin.slot
        slotShade.shader = LinearGradient(
            0f, slot.top, 0f, slot.top + 14f * dp,
            0x99000000.toInt(), 0, Shader.TileMode.CLAMP,
        )
        wheelBody.shader = LinearGradient(
            0f, cylinder.top, 0f, cylinder.bottom,
            intArrayOf(skin.wheelDark, skin.wheelLight, skin.wheelLight, skin.wheelDark),
            floatArrayOf(0f, 0.36f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )
        // 左右两侧压暗一点，像轮胎的圆边
        wheelSides.shader = LinearGradient(
            cylinder.left, 0f, cylinder.right, 0f,
            intArrayOf(0x66000000, 0, 0, 0x66000000),
            floatArrayOf(0f, 0.25f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
        rib.color = skin.rib
        if (skin.glows) rib.setShadowLayer(4f * dp, 0f, 0f, skin.rib) else rib.clearShadowLayer()
    }

    private fun faceGradient(rect: RectF) =
        LinearGradient(0f, rect.top, 0f, rect.bottom - maxDepth, skin.keyTop, skin.keyBottom, Shader.TileMode.CLAMP)

    private fun highlightGradient(rect: RectF) = LinearGradient(
        0f, rect.top, 0f, rect.top + min(rect.height() * 0.3f, 60f * dp),
        skin.keyHighlight, skin.keyHighlight and 0x00FFFFFF, Shader.TileMode.CLAMP,
    )

    private fun highlightPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dp
    }

    private companion object {
        /** 看得见的那段圆柱，从正中间往上下各转过这么大的角度（弧度），约 75 度。 */
        val MAX_ANGLE = asin(0.966f)

        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        fun scaleAlpha(color: Int, factor: Float): Int {
            val alpha = ((color ushr 24) * factor.coerceIn(0f, 1f)).toInt()
            return (color and 0x00FFFFFF) or (alpha shl 24)
        }
    }
}
