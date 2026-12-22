package com.mio.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Мини-кат-сцена загрузки лаунчера.
 *
 * Сценарий:
 *  1. Фон с плавающими "пикселями".
 *  2. Из 8 вокселей по очереди "падает" и собирается изометрический куб.
 *  3. По кубу проходит световая волна, расходится кольцо.
 *  4. Побуквенно появляется надпись UNREALNOOB + подзаголовок LAUNCHER.
 *  5. Далее куб "дышит", внизу неоновый прогресс-бар (реальный прогресс загрузки).
 *  6. [playOutro] — куб разлетается, сцена растворяется.
 *
 * Использование: [play] → [setProgress] → [playOutro] / [fadeOut] / [fadeIn].
 */
class LaunchCutsceneView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private companion object {
        const val INTRO_MS = 2300L
        const val OUTRO_MS = 550L
        const val FADE_MS = 280L

        const val BG_TOP = 0xFF0E0420.toInt()
        const val BG_BOTTOM = 0xFF2A0B5E.toInt()
        const val GLOW = 0xFF8B3DFF.toInt()
        const val NEON = 0xFFB26CFF.toInt()
        const val FACE_TOP = 0xFFC58BFF.toInt()
        const val FACE_LEFT = 0xFF8B3DFF.toInt()
        const val FACE_RIGHT = 0xFF5B2BC4.toInt()
        const val ACCENT = 0xFFE6D2FF.toInt()
        const val EDGE = 0xFF2A0B5E.toInt()

        const val TEXT = "UNREALNOOB"
        const val SUBTEXT = "LAUNCHER"

        val COS30 = cos(PI / 6).toFloat()
        val SIN30 = 0.5f
    }

    private class Voxel(val i: Int, val j: Int, val k: Int, val order: Int)

    // Порядок падения: слои по сумме координат, внутри слоя — по k.
    private val voxels: List<Voxel> = buildList {
        for (i in 0..1) for (j in 0..1) for (k in 0..1) add(Triple(i, j, k))
    }.sortedWith(compareBy<Triple<Int, Int, Int>>({ it.first + it.second + it.third }, { it.third }))
        .mapIndexed { idx, (i, j, k) -> Voxel(i, j, k, idx) }

    private class Particle(
        val x: Float, val y: Float, val size: Float, val speed: Float, val phase: Float
    )

    private val particles = List(46) {
        val r = Random(it * 7919L + 13)
        Particle(
            x = r.nextFloat(), y = r.nextFloat(),
            size = 0.6f + r.nextFloat() * 1.6f,
            speed = 0.02f + r.nextFloat() * 0.05f,
            phase = r.nextFloat() * 6.28f
        )
    }

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
    }
    private val dstOut = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    private val path = Path()
    private val rect = RectF()

    private var bgShader: LinearGradient? = null
    private var glowShader: RadialGradient? = null

    // --- Таймлайн ---
    private var startTime = 0L
    private var started = false
    private var introDone = false
    private var onIntroEnd: (() -> Unit)? = null
    private var skipIntroRequested = false

    private var outroStart = -1L
    private var onOutroEnd: (() -> Unit)? = null

    @Volatile
    private var progressTarget = 0.08f
    private var progressShown = 0f

    private val reduceMotion: Boolean
        get() = try {
            Settings.Global.getFloat(
                context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            ) == 0f
        } catch (_: Exception) {
            false
        }

    private val backEase = OvershootInterpolator(2.2f)
    private val decel = DecelerateInterpolator(2f)
    private val accel = AccelerateInterpolator(1.6f)

    init {
        isClickable = true // перехватываем касания, пока сцена на экране
        setOnClickListener { skipIntro() }
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    // ---------------------------------------------------------------- API

    /** Запускает вступительную сцену. [onIntroEnd] вызывается один раз, когда она закончилась. */
    fun play(onIntroEnd: () -> Unit) {
        this.onIntroEnd = onIntroEnd
        startTime = SystemClock.uptimeMillis()
        started = true
        introDone = false
        if (reduceMotion) skipIntroRequested = true
        postInvalidateOnAnimation()
    }

    /** Реальный прогресс загрузки 0..1 (отображается плавно). */
    fun setProgress(value: Float) {
        progressTarget = max(progressTarget, value.coerceIn(0f, 1f))
    }

    /** Пропустить вступление (тап по экрану). */
    fun skipIntro() {
        if (!introDone) skipIntroRequested = true
    }

    /** Финал: куб разлетается, сцена растворяется, затем [onEnd]. */
    fun playOutro(onEnd: () -> Unit) {
        setProgress(1f)
        if (reduceMotion) {
            visibility = GONE
            onEnd()
            return
        }
        onOutroEnd = onEnd
        outroStart = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    /** Плавно скрыть сцену (когда нужен обычный UI: соглашение, диалоги, установка рантайма). */
    fun fadeOut() {
        if (visibility != VISIBLE) return
        animate().cancel()
        animate().alpha(0f).setDuration(FADE_MS).withEndAction { visibility = GONE }.start()
    }

    /** Показать сцену снова в режиме ожидания (после диалогов — когда идёт загрузка). */
    fun fadeIn() {
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            visibility = VISIBLE
        }
        animate().alpha(1f).setDuration(FADE_MS).start()
        postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------ Рисование

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bgShader = LinearGradient(
            0f, 0f, 0f, h.toFloat(), BG_TOP, BG_BOTTOM, Shader.TileMode.CLAMP
        )
        val r = min(w, h) * 0.75f
        glowShader = RadialGradient(
            w / 2f, h * 0.42f, r,
            intArrayOf(GLOW and 0x00FFFFFF or 0x66000000, 0x00000000),
            null, Shader.TileMode.CLAMP
        )
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val now = SystemClock.uptimeMillis()
        val w = width.toFloat()
        val h = height.toFloat()

        // --- время вступления 0..1
        var intro = if (!started) 0f else (now - startTime).toFloat() / INTRO_MS
        if (skipIntroRequested && !introDone) {
            // ускоряем: сдвигаем старт так, чтобы вступление завершилось сразу
            startTime = now - INTRO_MS
            intro = 1f
        }
        intro = intro.coerceIn(0f, 1f)
        if (started && intro >= 1f && !introDone) {
            introDone = true
            val cb = onIntroEnd
            onIntroEnd = null
            post { cb?.invoke() }
        }
        val loopSec = if (started) (now - startTime) / 1000f else 0f

        // --- время финала 0..1
        val outro = if (outroStart < 0) 0f
        else ((now - outroStart).toFloat() / OUTRO_MS).coerceIn(0f, 1f)

        // --- фон
        fillPaint.shader = bgShader
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        fillPaint.shader = glowShader
        val pulse = 0.85f + 0.15f * sin(loopSec * 2f)
        fillPaint.alpha = (255 * pulse).toInt()
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        fillPaint.shader = null
        fillPaint.alpha = 255

        drawParticles(canvas, w, h, loopSec, intro)

        // --- геометрия сцены
        val unit = min(w, h) * 0.105f // длина ребра вокселя
        val cx = w / 2f
        val cubeCy = h * 0.40f

        val sceneAlpha = 1f - decel.getInterpolation(outro)

        drawCube(canvas, cx, cubeCy, unit, intro, loopSec, outro, sceneAlpha)
        drawRing(canvas, cx, cubeCy, unit, intro, sceneAlpha)
        drawTitle(canvas, cx, h * 0.40f + unit * 3.1f, unit, intro, sceneAlpha)
        drawProgress(canvas, w, h, intro, sceneAlpha)

        // --- финальное затухание всей сцены (в прозрачность, открывая то, что под ней)
        if (outro > 0f) {
            val a = (255 * accel.getInterpolation(outro)).toInt()
            // прозрачная заливка "стирает" содержимое слоя
            fillPaint.xfermode = dstOut
            fillPaint.color = Color.argb(a, 0, 0, 0)
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.xfermode = null
        }

        if (outro >= 1f) {
            val cb = onOutroEnd
            onOutroEnd = null
            outroStart = -1L
            post {
                visibility = GONE
                cb?.invoke()
            }
            return
        }
        postInvalidateOnAnimation()
    }

    private fun drawParticles(canvas: Canvas, w: Float, h: Float, t: Float, intro: Float) {
        val fade = min(1f, intro * 3f)
        for (p in particles) {
            val y = ((p.y - t * p.speed) % 1f + 1f) % 1f
            val x = p.x + sin(t * 0.6f + p.phase) * 0.012f
            val tw = 0.5f + 0.5f * sin(t * 1.7f + p.phase)
            val size = p.size * density * 2.2f
            fillPaint.color = NEON
            fillPaint.alpha = (30 + 110 * tw).toInt().coerceIn(0, 255).let { (it * fade).toInt() }
            canvas.drawRect(x * w, y * h, x * w + size, y * h + size, fillPaint)
        }
        fillPaint.alpha = 255
    }

    private fun project(i: Float, j: Float, k: Float, s: Float): Pair<Float, Float> =
        Pair((i - j) * COS30 * s, (i + j) * SIN30 * s - k * s)

    private fun drawCube(
        canvas: Canvas, cx: Float, cy: Float, s: Float,
        intro: Float, t: Float, outro: Float, alpha: Float
    ) {
        // центр куба 2x2x2: вокселы заданы индексами 0..1, центр — (0.5, 0.5, 0.5)
        val (ox, oy) = project(0.5f, 0.5f, 0.5f, s)
        val breathe = if (intro >= 1f) 1f + 0.025f * sin(t * 2.4f) else 1f
        val bob = if (intro >= 1f) sin(t * 1.6f) * s * 0.07f else 0f

        // Блик-волна после сборки
        val wave = ((intro - 0.52f) / 0.2f).coerceIn(0f, 1f)

        for (v in voxels) {
            val start = 0.04f + v.order * 0.062f
            val raw = ((intro - start) / 0.2f).coerceIn(0f, 1f)
            if (raw <= 0f) continue
            val p = backEase.getInterpolation(raw)
            val drop = (1f - decel.getInterpolation(raw)) * -s * 3.2f
            val a = (alpha * min(1f, raw * 2.5f))

            // разлёт при финале
            val dirX = (v.i - 0.5f) - (v.j - 0.5f)
            val dirY = ((v.i - 0.5f) + (v.j - 0.5f)) * 0.5f - (v.k - 0.5f)
            val fly = decel.getInterpolation(outro)
            val ex = dirX * s * 1.4f * fly
            val ey = dirY * s * 1.4f * fly
            val extraScale = 1f + 0.35f * fly

            val (vx, vy) = project(v.i.toFloat(), v.j.toFloat(), v.k.toFloat(), s)
            val px = cx + (vx - ox) * breathe + ex
            val py = cy + (vy - oy) * breathe + drop + bob + ey

            val scale = p * extraScale * breathe
            // подсветка воксела бегущей волной
            val dist = (v.i + v.j + v.k) / 3f
            val glow = (1f - kotlin.math.abs(wave - dist) * 3f).coerceIn(0f, 1f) *
                    (if (wave in 0.001f..0.999f) 1f else 0f)

            drawVoxel(canvas, px, py, s * scale, a, glow, v.i == 1 && v.j == 1 && v.k == 1)
        }
    }

    private fun drawVoxel(
        canvas: Canvas, x: Float, y: Float, s: Float,
        alpha: Float, glow: Float, accent: Boolean
    ) {
        if (s <= 0.5f) return
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val c = COS30 * s
        val h = SIN30 * s

        fun face(c0: Int, pts: FloatArray) {
            path.reset()
            path.moveTo(x + pts[0], y + pts[1])
            path.lineTo(x + pts[2], y + pts[3])
            path.lineTo(x + pts[4], y + pts[5])
            path.lineTo(x + pts[6], y + pts[7])
            path.close()
            fillPaint.color = blend(c0, Color.WHITE, glow * 0.55f)
            fillPaint.alpha = a
            canvas.drawPath(path, fillPaint)
            strokePaint.color = EDGE
            strokePaint.strokeWidth = max(1f, s * 0.045f)
            strokePaint.alpha = a
            canvas.drawPath(path, strokePaint)
        }

        // Верхняя грань (центр воксела — (x, y); верх на уровне y - s/2)
        val top = floatArrayOf(0f, -s, c, -s + h, 0f, -s + 2 * h, -c, -s + h)
        // Левая грань
        val left = floatArrayOf(-c, -s + h, 0f, -s + 2 * h, 0f, 2 * h, -c, h)
        // Правая грань
        val right = floatArrayOf(c, -s + h, 0f, -s + 2 * h, 0f, 2 * h, c, h)

        // (x, y) — геометрический центр воксела (центр шестиугольника проекции)
        face(FACE_LEFT, left)
        face(FACE_RIGHT, right)
        face(if (accent) ACCENT else FACE_TOP, top)
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, s: Float, intro: Float, alpha: Float) {
        val p = ((intro - 0.55f) / 0.35f).coerceIn(0f, 1f)
        if (p <= 0f || p >= 1f) return
        val r = s * (1.6f + 4.2f * decel.getInterpolation(p))
        strokePaint.color = NEON
        strokePaint.strokeWidth = s * 0.07f * (1f - p) + 1f
        strokePaint.alpha = (180 * (1f - p) * alpha).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, strokePaint)
    }

    private fun drawTitle(
        canvas: Canvas, cx: Float, baseY: Float, s: Float, intro: Float, alpha: Float
    ) {
        val size = s * 0.78f
        textPaint.textSize = size
        textPaint.letterSpacing = 0.18f
        val total = textPaint.measureText(TEXT)
        var x = cx - total / 2f

        for ((idx, ch) in TEXT.withIndex()) {
            val start = 0.50f + idx * 0.028f
            val p = ((intro - start) / 0.16f).coerceIn(0f, 1f)
            val adv = textPaint.measureText(ch.toString())
            if (p > 0f) {
                val e = decel.getInterpolation(p)
                textPaint.color = blend(ACCENT, Color.WHITE, 0.6f)
                textPaint.alpha = (255 * e * alpha).toInt().coerceIn(0, 255)
                textPaint.setShadowLayer(size * 0.35f, 0f, 0f, GLOW)
                canvas.drawText(ch.toString(), x, baseY + (1f - e) * size * 0.6f, textPaint)
            }
            x += adv
        }
        textPaint.clearShadowLayer()

        // Подзаголовок
        val sp = ((intro - 0.80f) / 0.2f).coerceIn(0f, 1f)
        if (sp > 0f) {
            textPaint.textSize = size * 0.42f
            textPaint.letterSpacing = 0.55f
            textPaint.color = NEON
            textPaint.alpha = (255 * sp * alpha).toInt().coerceIn(0, 255)
            val sw = textPaint.measureText(SUBTEXT)
            canvas.drawText(SUBTEXT, cx - sw / 2f, baseY + size * 0.95f, textPaint)
        }
        textPaint.alpha = 255
    }

    private fun drawProgress(canvas: Canvas, w: Float, h: Float, intro: Float, alpha: Float) {
        val appear = ((intro - 0.7f) / 0.3f).coerceIn(0f, 1f)
        if (appear <= 0f) return

        // плавное приближение отображаемого прогресса к целевому
        progressShown += (progressTarget - progressShown) * 0.07f
        val barW = min(w * 0.42f, 360f * density)
        val barH = 5f * density
        val left = (w - barW) / 2f
        val top = h * 0.86f
        val a = (alpha * appear)

        rect.set(left, top, left + barW, top + barH)
        fillPaint.color = Color.WHITE
        fillPaint.alpha = (38 * a).toInt()
        canvas.drawRoundRect(rect, barH, barH, fillPaint)

        val fillW = max(barH, barW * progressShown)
        rect.set(left, top, left + fillW, top + barH)
        fillPaint.shader = LinearGradient(
            left, 0f, left + barW, 0f, FACE_LEFT, NEON, Shader.TileMode.CLAMP
        )
        fillPaint.alpha = (255 * a).toInt()
        canvas.drawRoundRect(rect, barH, barH, fillPaint)
        fillPaint.shader = null

        // бегущий блик по заполненной части
        val sweep = ((SystemClock.uptimeMillis() % 1400L) / 1400f)
        val sx = left + fillW * sweep
        rect.set(sx - barH * 3f, top, sx + barH * 3f, top + barH)
        canvas.save()
        rect.set(left, top, left + fillW, top + barH)
        canvas.clipRect(rect)
        fillPaint.color = Color.WHITE
        fillPaint.alpha = (110 * a).toInt()
        rect.set(sx - barH * 3f, top, sx + barH * 3f, top + barH)
        canvas.drawRoundRect(rect, barH, barH, fillPaint)
        canvas.restore()
        fillPaint.alpha = 255
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
        )
    }
}
