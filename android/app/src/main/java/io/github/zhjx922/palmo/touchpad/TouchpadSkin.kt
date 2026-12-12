package io.github.zhjx922.palmo.touchpad

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.util.Random

/**
 * 深空灰触控板的外观：机身里嵌着一块拉丝铝面的大圆角板，加上手指光点、点击涟漪和拖移光晕。
 * 只管画，状态由 [TouchpadView] 维护。
 */
class TouchpadSkin(private val dp: Float) {
    val pad = RectF()
    private val bounds = RectF()
    private val bodyFill = Paint().apply { color = BODY }
    private val padPath = Path()
    private val corner = 20f * dp

    private val padFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val brushed = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = BRUSHED_ALPHA }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = PAD_BOTTOM
        setShadowLayer(14f * dp, 0f, 3f * dp, 0xCC000000.toInt())
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
    }
    private val dragRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
        color = DRAG_COLOR
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotMatrix = Matrix()
    private var dotRadius = 1f
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringFill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 摆放触控板。[fingerRadiusPx] 是手指光点的半径。 */
    fun layout(width: Int, height: Int, fingerRadiusPx: Float) {
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        pad.set(12f * dp, 6f * dp, width - 12f * dp, height - 14f * dp)
        padPath.reset()
        padPath.addRoundRect(pad, corner, corner, Path.Direction.CW)
        padFill.shader = LinearGradient(0f, pad.top, 0f, pad.bottom, PAD_TOP, PAD_BOTTOM, Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(
            0f, pad.top, 0f, pad.top + 80f * dp,
            0x38FFFFFF, 0x0DFFFFFF, Shader.TileMode.CLAMP,
        )
        if (brushed.shader == null) {
            brushed.shader = BitmapShader(brushedTexture(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
        dotRadius = fingerRadiusPx
        dot.shader = RadialGradient(
            0f, 0f, fingerRadiusPx,
            intArrayOf(0x47FFFFFF, 0x1FFFFFFF, 0),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    fun drawPad(canvas: Canvas, dragging: Boolean) {
        // 不用 drawColor：Compose 里的 AndroidView 不按边界裁剪，会把顶栏也盖掉
        canvas.drawRect(bounds, bodyFill)
        canvas.drawRoundRect(pad, corner, corner, shadow)
        canvas.drawRoundRect(pad, corner, corner, padFill)
        canvas.save()
        canvas.clipPath(padPath)
        canvas.drawRect(pad, brushed)
        canvas.restore()
        val inset = rim.strokeWidth / 2f
        canvas.drawRoundRect(pad.left + inset, pad.top + inset, pad.right - inset, pad.bottom - inset, corner, corner, rim)
        // 三指拖移按着左键的时候，板子边缘亮一圈，抬起手指等待续拖时也看得出左键还按着
        if (dragging) canvas.drawRoundRect(pad.left + dp, pad.top + dp, pad.right - dp, pad.bottom - dp, corner, corner, dragRim)
    }

    /** 一个手指光点，[alpha] 从 0 到 1。 */
    fun drawFinger(canvas: Canvas, x: Float, y: Float, alpha: Float) {
        dotMatrix.setTranslate(x, y)
        dot.shader.setLocalMatrix(dotMatrix)
        dot.alpha = (255 * alpha).toInt()
        canvas.drawCircle(x, y, dotRadius, dot)
    }

    /** 点击涟漪，[progress] 从 0 到 1。 */
    fun drawRipple(canvas: Canvas, x: Float, y: Float, progress: Float, color: Int) {
        val radius = (10f + 44f * progress) * dp
        val fade = 1f - progress
        ringFill.color = color
        ringFill.alpha = (40 * fade).toInt()
        canvas.drawCircle(x, y, radius, ringFill)
        ring.color = color
        ring.alpha = (200 * fade).toInt()
        ring.strokeWidth = (2.5f - 1.5f * progress) * dp
        canvas.drawCircle(x, y, radius, ring)
    }

    /** 三指拖移时手指重心外的一圈光晕。 */
    fun drawDragHalo(canvas: Canvas, x: Float, y: Float) {
        ring.color = DRAG_COLOR
        ring.alpha = 150
        ring.strokeWidth = 2f * dp
        canvas.drawCircle(x, y, dotRadius * 1.6f, ring)
    }

    /** 拉丝铝：一行一个亮度，沿横向只有很缓的起伏。用固定种子，每次看起来一样。 */
    private fun brushedTexture(): Bitmap {
        val w = 512
        val h = 256
        val random = Random(7L)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            // 每一行的明暗只差一点，横向有很缓的起伏：细密的拉丝，而不是一道道条纹
            val row = random.nextGaussian() * 0.5
            var wander = 0.0
            for (x in 0 until w) {
                wander += (random.nextGaussian() - wander) * 0.05
                val v = ((row + wander * 0.6) * 45.0 + 128.0).toInt().coerceIn(0, 255)
                pixels[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    companion object {
        /** 机身：板子以外的那一圈，也是顶栏的底色。 */
        const val BODY = 0xFF101113.toInt()
        private const val PAD_TOP = 0xFF3A3B3F.toInt()
        private const val PAD_BOTTOM = 0xFF2B2C30.toInt()
        private const val BRUSHED_ALPHA = 7

        const val CLICK_COLOR = 0xFFFFFFFF.toInt()
        const val RIGHT_CLICK_COLOR = 0xFF7FB2FF.toInt()
        const val MIDDLE_CLICK_COLOR = 0xFFC08CFF.toInt()
        const val DRAG_COLOR = 0xFF6FA8FF.toInt()
    }
}
