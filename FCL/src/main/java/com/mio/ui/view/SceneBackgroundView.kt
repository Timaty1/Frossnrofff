package com.mio.ui.view

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.PowerManager
import android.provider.Settings
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Анимированный фон главного меню: [Scene.SNOW] (новогодняя ночь: боке, подарки, снег)
 * и [Scene.MINECRAFT] (пиксельный пейзаж в стиле майнкрафта).
 *
 * Как устроена оптимизация:
 *  - вся статика (небо, холмы, ёлки, подарки, блоки) рисуется ОДИН раз в маленький bitmap
 *    (снег: 0.5x разрешения, майнкрафт: в «текселях», ~250x112 пикселей и растягивается без фильтра);
 *  - каждый кадр: один drawBitmap фона + несколько drawPoints (снежинки одного слоя = один вызов);
 *  - ноль аллокаций в onDraw/update (массивы и Paint создаются заранее);
 *  - движение зависит от dt, а не от номера кадра; кадры ограничены (33 мс, 50 мс в режиме экономии);
 *  - цикл Choreographer живёт только пока вью видно, окно активно и не вызван [pauseScene];
 *  - адаптивное качество: если кадры «тормозят», число частиц плавно уменьшается;
 *  - у слабых устройств, в режиме экономии заряда и при выключенных анимациях система нагрузка ещё ниже.
 */
class SceneBackgroundView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Scene { SNOW, MINECRAFT }

    private companion object {
        const val BOKEH_MAX = 14
        const val GIFT_MAX = 6
        const val TWO_PI = 6.2831855f
        val BOKEH_COLORS = intArrayOf(
            0xFFFFC857.toInt(), 0xFFFF5A5F.toInt(), 0xFF4ADE80.toInt(),
            0xFF7DD3FC.toInt(), 0xFFE9D5FF.toInt()
        )
        val GIFT_BODY = intArrayOf(
            0xFFE63946.toInt(), 0xFF2A9D8F.toInt(), 0xFF3A86FF.toInt(), 0xFFF4A261.toInt(),
            0xFF9B5DE5.toInt()
        )
        val GIFT_RIBBON = intArrayOf(
            0xFFFFD166.toInt(), 0xFFF1FAEE.toInt(), 0xFFFFD166.toInt(), 0xFFE63946.toInt(),
            0xFFFFE066.toInt()
        )
    }

    // ---------- состояние ----------
    private val dp = resources.displayMetrics.density
    private val rnd = Random(20261215)
    private var scene = Scene.SNOW
    private var paused = true
    private var windowVisible = true
    private var staticOnly = false
    private var powerSaver = false
    private var throttled = false
    private var frameIntervalMs = 33f
    private var quality = 1f
    private var slowFrames = 0

    private var staticBmp: Bitmap? = null
    private val dst = Rect()
    private val tmpF = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixelPaint = Paint() // без фильтрации: чёткие пиксели
    private val spritePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    // ---------- цикл кадров ----------
    private var looping = false
    private var timeSec = 0f
    private var lastFrameNs = 0L
    private val frameCallback = Choreographer.FrameCallback { now -> onFrame(now) }

    // ---------- снег ----------
    private class FlakeLayer(
        val maxCount: Int, val size: Float, val speed: Float, val sway: Float,
        alphaValue: Int, val windK: Float
    ) {
        val pts = FloatArray(maxCount * 2)
        val phase = FloatArray(maxCount)
        val mul = FloatArray(maxCount)
        var count = maxCount
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = alphaValue
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = size
        }
    }

    private var flakes: Array<FlakeLayer> = emptyArray()
    private var bokehSprites: Array<Bitmap> = emptyArray()
    private var giftSprites: Array<Bitmap> = emptyArray()

    private val bX = FloatArray(BOKEH_MAX)
    private val bY = FloatArray(BOKEH_MAX)
    private val bR = FloatArray(BOKEH_MAX)
    private val bVy = FloatArray(BOKEH_MAX)
    private val bPhase = FloatArray(BOKEH_MAX)
    private val bSpeed = FloatArray(BOKEH_MAX)
    private val bCol = IntArray(BOKEH_MAX)
    private var bokehCount = BOKEH_MAX

    private val gX = FloatArray(GIFT_MAX)
    private val gY = FloatArray(GIFT_MAX)
    private val gVy = FloatArray(GIFT_MAX)
    private val gRot = FloatArray(GIFT_MAX)
    private val gVRot = FloatArray(GIFT_MAX)
    private val gHalf = FloatArray(GIFT_MAX)
    private val gIdx = IntArray(GIFT_MAX)
    private var giftCount = GIFT_MAX

    // ---------- майнкрафт ----------
    private var texel = 1f
    private var cloudSprites: Array<Bitmap> = emptyArray()
    private var cloudX = FloatArray(0)
    private var cloudY = FloatArray(0)
    private var cloudV = FloatArray(0)
    private var gridW = 0

    init {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am?.isLowRamDevice == true || Runtime.getRuntime().availableProcessors() <= 4) {
            quality = 0.6f
        }
        setWillNotDraw(false)
        refreshPowerState()
    }

    // На вью с альфа-анимацией не нужен offscreen-слой: содержимое не перекрывается само собой.
    override fun hasOverlappingRendering(): Boolean = false

    // ---------- публичное API ----------

    fun setScene(newScene: Scene) {
        if (newScene == scene && staticBmp != null) return
        scene = newScene
        rebuild()
        invalidate()
    }

    fun resumeScene() {
        paused = false
        refreshPowerState()
    }

    fun pauseScene() {
        paused = true
        syncLoop()
    }

    /** Перечитать режим экономии заряда и системный масштаб анимаций. */
    fun refreshPowerState() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerSaver = pm?.isPowerSaveMode == true
        val animScale = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: Throwable) {
            1f
        }
        staticOnly = animScale == 0f
        updateFrameInterval()
        applyQuality()
        syncLoop()
        invalidate()
    }

    /** Тише фон, пока открыта не главная страница: меньше кадров, тот же вид. */
    fun setThrottled(value: Boolean) {
        if (throttled == value) return
        throttled = value
        updateFrameInterval()
    }

    private fun updateFrameInterval() {
        frameIntervalMs = if (powerSaver || throttled) 50f else 33f
    }

    // ---------- жизненный цикл вью ----------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        syncLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncLoop() // может вызваться из конструктора View: здесь только безопасные операции
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        syncLoop()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun syncLoop() {
        val should = isAttachedToWindow && !paused && windowVisible && visibility == VISIBLE && !staticOnly
        if (should && !looping) {
            looping = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else if (!should && looping) {
            looping = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    private fun onFrame(now: Long) {
        if (!looping) return
        if (lastFrameNs == 0L) lastFrameNs = now
        val elapsedMs = (now - lastFrameNs) / 1_000_000f
        if (elapsedMs >= frameIntervalMs - 3f) {
            lastFrameNs = now
            val dt = min(elapsedMs, 100f) / 1000f
            timeSec += dt
            if (scene == Scene.SNOW) stepSnow(dt) else stepMinecraft(dt)
            adaptQuality(elapsedMs)
            invalidate()
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun adaptQuality(elapsedMs: Float) {
        if (elapsedMs > frameIntervalMs * 2f) slowFrames++ else if (slowFrames > 0) slowFrames--
        if (slowFrames >= 12 && quality > 0.3f) {
            quality = max(0.3f, quality * 0.7f)
            slowFrames = 0
            applyQuality()
        }
    }

    private fun effectiveQuality(): Float = quality * (if (powerSaver) 0.5f else 1f)

    private fun applyQuality() {
        val q = effectiveQuality()
        for (l in flakes) l.count = max(6, (l.maxCount * q).toInt()).coerceAtMost(l.maxCount)
        bokehCount = max(4, (BOKEH_MAX * q).toInt()).coerceAtMost(BOKEH_MAX)
        giftCount = max(2, (GIFT_MAX * q).toInt()).coerceAtMost(GIFT_MAX)
    }

    // ---------- сборка статики ----------

    private fun rebuild() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        // Старый bitmap не recycle(): RenderThread может ещё держать его в display list, GC сам освободит.
        staticBmp = null
        if (scene == Scene.SNOW) buildSnow(w, h) else buildMinecraft(w, h)
        dst.set(0, 0, w, h)
        applyQuality()
    }

    private fun shade(color: Int, f: Float): Int = Color.argb(
        Color.alpha(color),
        (Color.red(color) * f).toInt().coerceIn(0, 255),
        (Color.green(color) * f).toInt().coerceIn(0, 255),
        (Color.blue(color) * f).toInt().coerceIn(0, 255)
    )

    private fun withAlpha(color: Int, a: Int): Int = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))

    private fun lerpColor(a: Int, b: Int, t: Float): Int = Color.argb(
        255,
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    // ================= SNOW =================

    private fun buildSnow(w: Int, h: Int) {
        val s = min(0.5f, 1280f / max(w, h))
        val bmp = Bitmap.createBitmap(max(1, (w * s).toInt()), max(1, (h * s).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(s, s)
        val bw = w.toFloat()
        val bh = h.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = Random(77)

        // Небо
        p.shader = LinearGradient(
            0f, 0f, 0f, bh,
            intArrayOf(0xFF060A22.toInt(), 0xFF171654.toInt(), 0xFF35206F.toInt(), 0xFF59328F.toInt()),
            floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, bw, bh, p)
        p.shader = null

        // Звёзды
        repeat(70) {
            p.color = Color.argb(80 + r.nextInt(140), 255, 255, 255)
            c.drawCircle(r.nextFloat() * bw, r.nextFloat() * bh * 0.55f, (0.6f + r.nextFloat() * 1.4f) * dp, p)
        }

        // Луна с ореолом
        val mx = bw * 0.66f
        val my = bh * 0.2f
        p.shader = RadialGradient(
            mx, my, bh * 0.22f, intArrayOf(0x55CFE0FF, 0x00CFE0FF), null, Shader.TileMode.CLAMP
        )
        c.drawCircle(mx, my, bh * 0.22f, p)
        p.shader = null
        p.color = 0xFFF4F1E4.toInt()
        c.drawCircle(mx, my, bh * 0.055f, p)
        p.color = 0x22000000
        c.drawCircle(mx - bh * 0.015f, my - bh * 0.01f, bh * 0.012f, p)
        c.drawCircle(mx + bh * 0.02f, my + bh * 0.015f, bh * 0.009f, p)

        // Дальние холмы
        val far = Path()
        far.moveTo(0f, bh)
        var x = 0f
        while (x <= bw + 24f) {
            far.lineTo(x, bh * (0.68f + 0.035f * sin(x / bw * 6f + 1f) + 0.02f * sin(x / bw * 15f)))
            x += 24f
        }
        far.lineTo(bw, bh)
        far.close()
        p.shader = LinearGradient(
            0f, bh * 0.6f, 0f, bh, 0xFF3A3190.toInt(), 0xFF241D62.toInt(), Shader.TileMode.CLAMP
        )
        c.drawPath(far, p)
        p.shader = null

        // Ближние снежные холмы
        fun midY(px: Float): Float =
            bh * (0.76f + 0.03f * sin(px / bw * 4f + 2f) + 0.015f * sin(px / bw * 11f))

        val mid = Path()
        mid.moveTo(0f, bh)
        x = 0f
        while (x <= bw + 24f) {
            mid.lineTo(x, midY(x))
            x += 24f
        }
        mid.lineTo(bw, bh)
        mid.close()
        p.shader = LinearGradient(
            0f, bh * 0.72f, 0f, bh, 0xFFAFBDEB.toInt(), 0xFF7D8BD0.toInt(), Shader.TileMode.CLAMP
        )
        c.drawPath(mid, p)
        p.shader = null

        // Ёлки: от дальних (маленькие, тёмные) к ближним
        val tx = floatArrayOf(0.03f, 0.10f, 0.17f, 0.27f, 0.36f, 0.58f, 0.64f, 0.73f, 0.82f, 0.90f, 0.96f)
        val th = floatArrayOf(0.22f, 0.30f, 0.18f, 0.26f, 0.15f, 0.20f, 0.30f, 0.17f, 0.27f, 0.20f, 0.28f)
        val order = tx.indices.sortedBy { th[it] }
        for (i in order) {
            val cx = tx[i] * bw
            val shadeF = 0.55f + 0.45f * ((th[i] - 0.15f) / 0.15f).coerceIn(0f, 1f)
            drawTree(c, p, r, cx, midY(cx) + bh * 0.012f, th[i] * bh, shadeF, th[i] >= 0.26f)
        }

        // Передний снежный пол
        val ground = Path()
        ground.moveTo(0f, bh)
        x = 0f
        while (x <= bw + 24f) {
            ground.lineTo(x, bh * (0.91f + 0.012f * sin(x / bw * 7f + 0.5f)))
            x += 24f
        }
        ground.lineTo(bw, bh)
        ground.close()
        p.shader = LinearGradient(
            0f, bh * 0.9f, 0f, bh, 0xFFEAF0FF.toInt(), 0xFFB8C6F2.toInt(), Shader.TileMode.CLAMP
        )
        c.drawPath(ground, p)
        p.shader = null

        // Подарки под ёлками
        val gx = floatArrayOf(0.06f, 0.12f, 0.2f, 0.31f, 0.4f, 0.6f, 0.69f, 0.78f, 0.88f)
        for (i in gx.indices) {
            val size = bh * (0.055f + 0.03f * r.nextFloat())
            val k = i % GIFT_BODY.size
            drawGift(c, p, gx[i] * bw, bh * (0.955f + 0.02f * r.nextFloat()), size, GIFT_BODY[k], GIFT_RIBBON[k])
        }

        staticBmp = bmp

        // Спрайты (боке и падающие подарки)
        bokehSprites = Array(BOKEH_COLORS.size) { makeBokeh(BOKEH_COLORS[it]) }
        giftSprites = Array(GIFT_BODY.size) { makeGiftSprite(GIFT_BODY[it], GIFT_RIBBON[it]) }

        // Частицы
        flakes = arrayOf(
            FlakeLayer(80, 1.5f * dp, 20f * dp, 6f * dp, 150, 0.4f),
            FlakeLayer(55, 2.6f * dp, 38f * dp, 10f * dp, 205, 0.7f),
            FlakeLayer(22, 4.8f * dp, 70f * dp, 16f * dp, 235, 1.0f)
        )
        for (l in flakes) {
            for (i in 0 until l.maxCount) {
                l.pts[2 * i] = rnd.nextFloat() * bw
                l.pts[2 * i + 1] = rnd.nextFloat() * bh
                l.phase[i] = rnd.nextFloat() * TWO_PI
                l.mul[i] = 0.7f + rnd.nextFloat() * 0.6f
            }
        }
        for (i in 0 until BOKEH_MAX) {
            bR[i] = (14f + rnd.nextFloat() * 32f) * dp
            bX[i] = rnd.nextFloat() * bw
            bY[i] = rnd.nextFloat() * bh * 0.85f
            bVy[i] = (2f + rnd.nextFloat() * 6f) * dp
            bPhase[i] = rnd.nextFloat() * TWO_PI
            bSpeed[i] = 0.5f + rnd.nextFloat() * 1.1f
            bCol[i] = rnd.nextInt(BOKEH_COLORS.size)
        }
        for (i in 0 until GIFT_MAX) resetGift(i, bw, bh, true)
    }

    private fun resetGift(i: Int, w: Float, h: Float, initial: Boolean) {
        gX[i] = rnd.nextFloat() * w
        gY[i] = if (initial) rnd.nextFloat() * h * 1.4f - h * 0.4f else -60f * dp - rnd.nextFloat() * h * 0.5f
        gVy[i] = (20f + rnd.nextFloat() * 16f) * dp
        gRot[i] = rnd.nextFloat() * 360f
        gVRot[i] = (rnd.nextFloat() - 0.5f) * 80f
        gHalf[i] = (11f + rnd.nextFloat() * 9f) * dp
        gIdx[i] = rnd.nextInt(GIFT_BODY.size)
    }

    private fun makeBokeh(color: Int): Bitmap {
        val sz = 96
        val b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val rr = sz / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            rr, rr, rr,
            intArrayOf(withAlpha(color, 70), withAlpha(color, 90), withAlpha(color, 190), withAlpha(color, 0)),
            floatArrayOf(0f, 0.72f, 0.93f, 1f), Shader.TileMode.CLAMP
        )
        Canvas(b).drawCircle(rr, rr, rr, p)
        return b
    }

    private fun makeGiftSprite(body: Int, ribbon: Int): Bitmap {
        val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        drawGift(Canvas(b), Paint(Paint.ANTI_ALIAS_FLAG), 48f, 88f, 60f, body, ribbon, shadow = false)
        return b
    }

    private fun drawTree(c: Canvas, p: Paint, r: Random, cx: Float, baseY: Float, ht: Float, shadeF: Float, star: Boolean) {
        val trunkW = ht * 0.07f
        val trunkH = ht * 0.12f
        p.color = shade(0xFF3B2416.toInt(), shadeF)
        c.drawRect(cx - trunkW / 2, baseY - trunkH, cx + trunkW / 2, baseY, p)
        val fh = ht - trunkH
        val tierH = fh * 0.45f
        val path = Path()
        for (i in 0 until 4) {
            val apex = baseY - ht + i * fh * 0.19f
            val bottom = apex + tierH
            val hw = ht * (0.11f + 0.075f * i)
            path.reset()
            path.moveTo(cx, apex)
            path.lineTo(cx + hw, bottom)
            path.lineTo(cx - hw, bottom)
            path.close()
            p.color = shade(0xFF0E4A3A.toInt(), shadeF)
            c.drawPath(path, p)
            // снежная шапка
            val y1 = apex + tierH * 0.45f
            path.reset()
            path.moveTo(cx, apex)
            path.lineTo(cx + hw * 0.45f, y1)
            path.lineTo(cx + hw * 0.2f, y1 - tierH * 0.04f)
            path.lineTo(cx, y1 + tierH * 0.03f)
            path.lineTo(cx - hw * 0.25f, y1 - tierH * 0.03f)
            path.lineTo(cx - hw * 0.45f, y1)
            path.close()
            p.color = shade(0xFFE8EEFF.toInt(), shadeF)
            c.drawPath(path, p)
            // гирлянда
            repeat(3) {
                val lx = cx + (r.nextFloat() - 0.5f) * hw * 1.5f
                val ly = apex + tierH * (0.5f + 0.4f * r.nextFloat())
                val col = BOKEH_COLORS[r.nextInt(4)]
                p.color = withAlpha(col, 70)
                c.drawCircle(lx, ly, ht * 0.03f, p)
                p.color = col
                c.drawCircle(lx, ly, ht * 0.0125f, p)
            }
        }
        if (star) {
            // звезда на макушке больших ёлок
            val sy = baseY - ht
            p.color = 0x55FFE066
            c.drawCircle(cx, sy, ht * 0.05f, p)
            p.color = 0xFFFFE066.toInt()
            c.drawCircle(cx, sy, ht * 0.02f, p)
        }
    }

    private fun drawGift(
        c: Canvas, p: Paint, x: Float, baseY: Float, size: Float, body: Int, ribbon: Int, shadow: Boolean = true
    ) {
        val half = size / 2f
        val lidH = size * 0.22f
        val top = baseY - size
        val rad = size * 0.06f
        val rf = RectF()
        if (shadow) {
            p.color = 0x33000020
            rf.set(x - half * 1.1f, baseY - size * 0.06f, x + half * 1.1f, baseY + size * 0.06f)
            c.drawOval(rf, p)
        }
        p.color = body
        rf.set(x - half, top + lidH * 0.6f, x + half, baseY)
        c.drawRoundRect(rf, rad, rad, p)
        p.color = 0x22000000
        c.drawRect(x + half * 0.35f, top + lidH, x + half, baseY - rad, p)
        p.color = ribbon
        c.drawRect(x - size * 0.07f, top + lidH * 0.6f, x + size * 0.07f, baseY, p)
        p.color = shade(body, 1.15f)
        rf.set(x - half * 1.08f, top, x + half * 1.08f, top + lidH)
        c.drawRoundRect(rf, rad, rad, p)
        p.color = ribbon
        c.drawRect(x - size * 0.07f, top, x + size * 0.07f, top + lidH, p)
        // бант
        rf.set(x - size * 0.3f, top - size * 0.2f, x, top + size * 0.02f)
        c.drawOval(rf, p)
        rf.set(x, top - size * 0.2f, x + size * 0.3f, top + size * 0.02f)
        c.drawOval(rf, p)
        p.color = shade(ribbon, 0.8f)
        c.drawCircle(x, top - size * 0.02f, size * 0.07f, p)
    }

    private fun stepSnow(dt: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val wind = (8f + 10f * sin(timeSec * 0.23f)) * dp
        for (l in flakes) {
            val n = l.count
            val pts = l.pts
            val pad = l.size
            val windK = l.windK
            for (i in 0 until n) {
                val ix = i * 2
                var x = pts[ix]
                var y = pts[ix + 1]
                y += l.speed * l.mul[i] * dt
                x += (wind * windK + sin(timeSec * 0.9f + l.phase[i]) * l.sway) * dt
                if (y > h + pad) {
                    y = -pad
                    x = rnd.nextFloat() * w
                }
                if (x > w + pad) x -= w + 2 * pad else if (x < -pad) x += w + 2 * pad
                pts[ix] = x
                pts[ix + 1] = y
            }
        }
        for (i in 0 until bokehCount) {
            bY[i] -= bVy[i] * dt
            bX[i] += sin(timeSec * 0.25f + bPhase[i]) * 5f * dp * dt
            if (bY[i] < -bR[i]) {
                bY[i] = h + bR[i]
                bX[i] = rnd.nextFloat() * w
            }
        }
        for (i in 0 until giftCount) {
            gY[i] += gVy[i] * dt
            gX[i] += (sin(timeSec * 0.7f + i) * 12f * dp + wind * 0.5f) * dt
            gRot[i] += gVRot[i] * dt
            if (gY[i] > h + 60f * dp) resetGift(i, w, h, false)
        }
    }

    private fun drawSnow(canvas: Canvas, bmp: Bitmap) {
        canvas.drawBitmap(bmp, null, dst, bmpPaint)
        for (i in 0 until bokehCount) {
            val pulse = 0.5f + 0.5f * sin(timeSec * bSpeed[i] + bPhase[i])
            spritePaint.alpha = (90 + 165 * pulse).toInt()
            val rr = bR[i]
            tmpF.set(bX[i] - rr, bY[i] - rr, bX[i] + rr, bY[i] + rr)
            canvas.drawBitmap(bokehSprites[bCol[i]], null, tmpF, spritePaint)
        }
        val f = flakes
        if (f.size < 3) return
        canvas.drawPoints(f[0].pts, 0, f[0].count * 2, f[0].paint)
        canvas.drawPoints(f[1].pts, 0, f[1].count * 2, f[1].paint)
        spritePaint.alpha = 235
        for (i in 0 until giftCount) {
            val hf = gHalf[i]
            canvas.save()
            canvas.translate(gX[i], gY[i])
            canvas.rotate(gRot[i])
            tmpF.set(-hf, -hf, hf, hf)
            canvas.drawBitmap(giftSprites[gIdx[i]], null, tmpF, spritePaint)
            canvas.restore()
        }
        canvas.drawPoints(f[2].pts, 0, f[2].count * 2, f[2].paint)
    }

    // ================= MINECRAFT =================

    private fun buildMinecraft(w: Int, h: Int) {
        val gh = 112
        val tx = h / gh.toFloat()
        val gw = ceil(w / tx).toInt() + 1
        texel = tx
        gridW = gw
        val px = IntArray(gw * gh)
        val r = Random(20261215)
        val rows = gh / 8
        val cols = ceil(gw / 8f).toInt() + 1

        fun put(x: Int, y: Int, color: Int) {
            if (x in 0 until gw && y in 0 until gh) px[y * gw + x] = color
        }

        fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
            for (yy in y0 until y1) for (xx in x0 until x1) put(xx, yy, color)
        }

        // Небо: ступенчатый градиент
        val skyTop = 0xFF5C9DFF.toInt()
        val skyLow = 0xFFBFDBFF.toInt()
        for (y in 0 until gh) {
            val band = (y * 9 / gh).coerceAtMost(8) / 8f
            val col = lerpColor(skyTop, skyLow, band)
            for (xx in 0 until gw) px[y * gw + xx] = col
        }

        // Солнце
        val sx = (gw * 0.6f).toInt()
        val sy0 = 10
        fillRect(sx - 8, sy0 - 8, sx + 8, sy0 + 8, 0xFFD8E8FF.toInt())
        fillRect(sx - 6, sy0 - 6, sx + 6, sy0 + 6, 0xFFFFE97A.toInt())
        fillRect(sx - 4, sy0 - 4, sx + 4, sy0 + 4, 0xFFFFFAD0.toInt())

        // Дальние холмы
        val farCol = lerpColor(0xFF4F8F3A.toInt(), skyLow, 0.45f)
        for (bc in 0 until cols) {
            val sy = (rows * 0.46f + 1.8f * sin(bc * 0.16f + 0.7f) + 1.2f * sin(bc * 0.43f + 2.1f)).roundToInt()
            for (yy in sy * 8 until gh) {
                for (xx in bc * 8 until bc * 8 + 8) {
                    val f = if (yy < sy * 8 + 2) 1.08f else 0.92f + r.nextFloat() * 0.1f
                    put(xx, yy, shade(farCol, f))
                }
            }
        }

        // Ближний рельеф
        val wl = (rows * 0.68f).roundToInt()
        val surf = IntArray(cols) {
            (rows * 0.60f + 2.4f * sin(it * 0.19f + 1.3f) + 1.5f * sin(it * 0.47f + 0.4f) + 0.8f * sin(it * 0.93f))
                .roundToInt().coerceIn(rows / 2, rows - 3)
        }

        fun block(bx: Int, by: Int, base: Int, noise: Float, speck: Int = 0, speckChance: Float = 0f, depthF: Float = 1f) {
            for (ty in 0 until 8) for (tx2 in 0 until 8) {
                var f = (1f - noise / 2f + r.nextFloat() * noise) * depthF
                var col = base
                if (speck != 0 && r.nextFloat() < speckChance) {
                    col = speck
                    f = depthF
                }
                put(bx * 8 + tx2, by * 8 + ty, shade(col, f))
            }
        }

        val dirt = 0xFF8B5A2B.toInt()
        val grass = 0xFF5FA23A.toInt()
        val sand = 0xFFE0D3A1.toInt()
        val stone = 0xFF7F7F7F.toInt()
        val water = 0xFF3A6FE0.toInt()
        for (bc in 0 until cols) {
            val s = surf[bc]
            // вода
            for (rr in wl until s) {
                for (ty in 0 until 8) for (tx2 in 0 until 8) {
                    val f = if (rr == wl && ty < 2) 1.25f else 0.85f + r.nextFloat() * 0.1f
                    put(bc * 8 + tx2, rr * 8 + ty, shade(water, f))
                }
            }
            val shore = s >= wl
            for (rr in s until rows + 1) {
                val depth = rr - s
                val df = max(0.6f, 1f - 0.04f * depth)
                when {
                    depth == 0 && !shore -> {
                        // трава: верх зелёный, бока с земляной «бахромой»
                        for (ty in 0 until 8) for (tx2 in 0 until 8) {
                            val green = ty < 2 || (ty == 2 && r.nextFloat() < 0.5f)
                            val f = 0.9f + r.nextFloat() * 0.2f
                            put(bc * 8 + tx2, rr * 8 + ty, shade(if (green) grass else dirt, f))
                        }
                    }
                    depth == 0 || (shore && depth == 1) -> block(bc, rr, sand, 0.12f)
                    depth <= 3 -> block(bc, rr, dirt, 0.22f, shade(dirt, 0.7f), 0.12f, df)
                    else -> {
                        val roll = r.nextFloat()
                        val (ore, chance) = when {
                            roll < 0.05f -> 0xFF2B2B2B.toInt() to 0.3f
                            roll < 0.075f -> 0xFFD8AF93.toInt() to 0.3f
                            roll < 0.082f && depth >= 6 -> 0xFF5DECF5.toInt() to 0.3f
                            else -> 0 to 0f
                        }
                        block(bc, rr, stone, 0.25f, ore, chance, df)
                    }
                }
            }
        }

        // Деревья
        var next = 3
        for (bc in 3 until cols - 3) {
            if (bc < next || surf[bc] >= wl - 0 || surf[bc - 1] >= wl || surf[bc + 1] >= wl) continue
            val trunk = 3 + r.nextInt(2)
            val top = surf[bc] - trunk
            for (k in 1..trunk) {
                val by = surf[bc] - k
                for (ty in 0 until 8) for (tx2 in 0 until 8) {
                    val f = if (tx2 % 4 == 1) 0.8f else 0.95f + r.nextFloat() * 0.1f
                    put(bc * 8 + tx2, by * 8 + ty, shade(0xFF6B4F2A.toInt(), f))
                }
            }
            fun leaf(lx: Int, ly: Int) {
                for (ty in 0 until 8) for (tx2 in 0 until 8) {
                    val roll = r.nextFloat()
                    if (roll < 0.07f) continue
                    val col = if (roll < 0.28f) 0xFF2A6B1E.toInt() else 0xFF3E8E2B.toInt()
                    put(lx * 8 + tx2, ly * 8 + ty, shade(col, 0.85f + r.nextFloat() * 0.3f))
                }
            }
            for (dy in 0..1) for (dx in -2..2) {
                if (dy == 1 && dx == 0) continue // здесь ствол
                leaf(bc + dx, top - 1 + dy)
            }
            for (dx in -1..1) leaf(bc + dx, top - 2)
            leaf(bc, top - 3)
            next = bc + 6 + r.nextInt(6)
        }

        val bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, gw, 0, 0, gw, gh)
        staticBmp = bmp

        // Облака (блочные, в текселях)
        val cloudCount = 5
        cloudSprites = Array(cloudCount) { makeCloud(r) }
        cloudX = FloatArray(cloudCount) { r.nextFloat() * gw }
        cloudY = FloatArray(cloudCount) { 4f + r.nextFloat() * 34f }
        cloudV = FloatArray(cloudCount) { 1.5f + r.nextFloat() * 2.5f }
    }

    private fun makeCloud(r: Random): Bitmap {
        val u = 4
        val bodyUnits = 7 + r.nextInt(5)
        val wTex = bodyUnits * u
        val hTex = 4 * u
        val b = Bitmap.createBitmap(wTex, hTex, Bitmap.Config.ARGB_8888)
        val p = Paint()
        val white = 0xF2FFFFFF.toInt()
        val shadeC = 0xF2D9E6F7.toInt()
        p.color = white
        val c = Canvas(b)
        c.drawRect(0f, (2 * u).toFloat(), wTex.toFloat(), (3 * u).toFloat(), p)
        c.drawRect((u).toFloat(), u.toFloat(), (wTex - 2 * u).toFloat(), (2 * u).toFloat(), p)
        val bump = (1 + r.nextInt(max(1, bodyUnits - 4))) * u
        c.drawRect(bump.toFloat(), 0f, (bump + 3 * u).toFloat().coerceAtMost(wTex.toFloat()), u.toFloat(), p)
        p.color = shadeC
        c.drawRect(0f, (3 * u).toFloat(), wTex.toFloat(), (4 * u).toFloat(), p)
        return b
    }

    private fun stepMinecraft(dt: Float) {
        for (i in cloudSprites.indices) {
            cloudX[i] += cloudV[i] * dt
            if (cloudX[i] > gridW) cloudX[i] = -cloudSprites[i].width.toFloat()
        }
    }

    private fun drawMinecraft(canvas: Canvas, bmp: Bitmap) {
        canvas.save()
        canvas.scale(texel, texel)
        canvas.drawBitmap(bmp, 0f, 0f, pixelPaint)
        for (i in cloudSprites.indices) {
            canvas.drawBitmap(cloudSprites[i], cloudX[i], cloudY[i], pixelPaint)
        }
        canvas.restore()
    }

    // ---------- отрисовка ----------

    override fun onDraw(canvas: Canvas) {
        val bmp = staticBmp ?: return
        if (scene == Scene.SNOW) drawSnow(canvas, bmp) else drawMinecraft(canvas, bmp)
    }
}
