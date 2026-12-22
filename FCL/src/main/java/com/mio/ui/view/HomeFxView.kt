package com.mio.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import com.tungsten.fcl.R
import kotlin.math.sin
import kotlin.random.Random

/** Animation drawn over the home art (ref_home, 1672x941): flying dragon, embers, button glow. */
class HomeFxView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val glow = makeGlow(0xFFB26CFF.toInt())
    private val core = makeGlow(0xFFF3E6FF.toInt())
    private val dst = RectF()

    // x, y, speed, size, phase
    private val embers = Array(36) {
        floatArrayOf(Random.nextFloat() * W, Random.nextFloat() * H, 18f + Random.nextFloat() * 40f,
            4f + Random.nextFloat() * 9f, Random.nextFloat() * 6.28f)
    }
    private val playShape = Path().apply {
        moveTo(612f, 852f); lineTo(668f, 795f); lineTo(1004f, 795f)
        lineTo(1060f, 852f); lineTo(1004f, 912f); lineTo(668f, 912f); close()
    }

    // Dragon sprite cut out of the art; its place there was (165,135)-(515,311)
    private val dragon = BitmapFactory.decodeResource(
        resources, R.drawable.ref_dragon, BitmapFactory.Options().apply { inScaled = false })
    private val dragonPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val mesh = FloatArray((COLS + 1) * (ROWS + 1) * 2)
    // Play, Rec Edit, Inject
    private val buttons = arrayOf(
        RectF(668f, 798f, 1004f, 908f), RectF(1360f, 428f, 1624f, 490f), RectF(1271f, 685f, 1643f, 764f))
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var shader: LinearGradient? = null
    private val shaderMatrix = Matrix()
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun makeGlow(color: Int): Bitmap {
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val p = Paint().apply {
            shader = RadialGradient(32f, 32f, 32f, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        Canvas(b).drawCircle(32f, 32f, 32f, p)
        return b
    }

    private fun dot(canvas: Canvas, bmp: Bitmap, x: Float, y: Float, r: Float, alpha: Int) {
        paint.alpha = alpha.coerceIn(0, 255)
        dst.set(x - r, y - r, x + r, y + r)
        canvas.drawBitmap(bmp, null, dst, paint)
    }

    /** Slow glide with a wing beat: the sprite is bent as a mesh, so nothing rotates. */
    private fun drawDragon(canvas: Canvas, t: Float) {
        val flyX = 165f + 55f * sin(t * 0.35f)
        val flyY = 135f + 14f * sin(t * 0.7f)
        val beat = sin(t * 2.4f)
        var i = 0
        for (row in 0..ROWS) {
            val y = 176f * row / ROWS
            for (col in 0..COLS) {
                val x = 350f * col / COLS
                // Wing: the higher above the body, the more it moves
                val wing = ((100f - y) / 100f).coerceAtLeast(0f) * ((240f - x) / 60f).coerceIn(0f, 1f)
                val tail = ((130f - x) / 130f).coerceAtLeast(0f)
                mesh[i++] = flyX + x
                mesh[i++] = flyY + y + wing * 22f * beat + tail * 7f * sin(t * 2.4f + x * 0.03f)
            }
        }
        canvas.drawBitmapMesh(dragon, COLS, ROWS, mesh, 0, null, 0, dragonPaint)
    }

    override fun onDraw(canvas: Canvas) {
        // With system animations turned off everything stays still
        val moving = ValueAnimator.areAnimatorsEnabled()
        val t = if (moving) (android.os.SystemClock.uptimeMillis() % 3_600_000L) / 1000f else 0f
        canvas.save()
        canvas.scale(width / W, height / H)

        // Breathing glow: logo, portal, waterfall, castle
        val pulse = 0.5f + 0.5f * sin(t * 1.6f)
        dot(canvas, glow, 838f, 310f, 270f + 25f * pulse, (35 + 45 * pulse).toInt())
        dot(canvas, glow, 165f, 372f, 90f + 14f * pulse, (50 + 70 * (1 - pulse)).toInt())
        dot(canvas, glow, 285f, 600f, 70f, (30 + 50 * pulse).toInt())
        dot(canvas, glow, 1215f, 345f, 75f, (30 + 60 * (1 - pulse)).toInt())

        drawDragon(canvas, t)

        // Rising embers
        for (e in embers) {
            val y = H - ((H - e[1] + t * e[2]) % H)
            val x = e[0] + 22f * sin(t * 0.7f + e[4])
            val tw = 0.5f + 0.5f * sin(t * 2.3f + e[4])
            dot(canvas, glow, x, y, e[3], (60 + 150 * tw).toInt())
        }

        // Buttons breathe softly, one after another
        for ((i, r) in buttons.withIndex()) {
            val a = 0.5f + 0.5f * sin(t * 1.8f - i * 1.1f)
            edge.strokeWidth = 10f
            edge.color = 0xB26CFF
            edge.alpha = (15 + 55 * a).toInt()
            canvas.drawRoundRect(r, 18f, 18f, edge)
            edge.strokeWidth = 2.5f
            edge.color = 0xF0DFFF
            edge.alpha = (20 + 110 * a).toInt()
            canvas.drawRoundRect(r, 18f, 18f, edge)
        }

        // Light sweeping across the Play button
        val sweep = (t % 3.5f) / 1.1f
        if (sweep < 1f) {
            val g = shader ?: LinearGradient(-90f, 0f, 90f, 40f,
                intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP
            ).also { shader = it }
            shaderMatrix.setTranslate(540f + 600f * sweep, 0f)
            g.setLocalMatrix(shaderMatrix)
            glint.shader = g
            canvas.drawPath(playShape, glint)
        }

        canvas.restore()
        if (moving) postInvalidateDelayed(16)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }

    private companion object {
        const val W = 1672f
        const val H = 941f
        const val COLS = 14
        const val ROWS = 10
    }
}
