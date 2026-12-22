package com.mio.record

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.projection.MediaProjectionManager
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcllibrary.component.FCLActivity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unrealnoob: плавающая кнопка записи игры (как в Replay Mod).
 *
 * - тап: начать / остановить запись;
 * - перетаскивание: кнопку можно поставить в любое место, позиция запоминается;
 * - во время записи кнопка красная (квадрат «стоп»), мигает и показывает таймер, становится полупрозрачной.
 *
 * Это обычный View поверх экрана игры: касания внутри кнопки не доходят до игры.
 * Кнопка попадает в кадр записи (запись идёт с экрана), поэтому в записи она полупрозрачная и маленькая.
 */
class RecordFloatButton(private val activity: FCLActivity) : View(activity), GameRecordService.Listener {

    private val density = resources.displayMetrics.density
    private val circleSize = 46f * density
    private val labelHeight = 16f * density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = 0xFFB26CFF.toInt() // unreal_neon
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC1A1030.toInt() }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF3B3B.toInt() }
    private val stopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val rect = RectF()

    private var recording = GameRecordService.recording
    private var blinkOn = true

    private val prefs = activity.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    // drag
    private var downRawX = 0f
    private var downRawY = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val touchSlop = 8 * density

    private val ticker = object : Runnable {
        override fun run() {
            if (!recording) return
            blinkOn = !blinkOn
            invalidate()
            postDelayed(this, 500)
        }
    }

    init {
        alpha = IDLE_ALPHA
        isClickable = true
        contentDescription = context.getString(R.string.unreal_record_button)
        elevation = 8f * density
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((circleSize + 8 * density).roundToInt(), (circleSize + labelHeight + 4 * density).roundToInt())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        GameRecordService.listener = this
        applyState(GameRecordService.recording)
        (parent as? View)?.addOnLayoutChangeListener(parentLayoutListener)
        post { restorePosition() }
    }

    override fun onDetachedFromWindow() {
        if (GameRecordService.listener === this) GameRecordService.listener = null
        (parent as? View)?.removeOnLayoutChangeListener(parentLayoutListener)
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    private val parentLayoutListener = OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (r - l != oldR - oldL || b - t != oldB - oldT) post { restorePosition() }
    }

    // ---------------- рисование ----------------

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = circleSize / 2f + 2 * density
        val radius = circleSize / 2f - ringPaint.strokeWidth
        canvas.drawCircle(cx, cy, radius, bgPaint)
        ringPaint.color = if (recording) 0xFFFF3B3B.toInt() else 0xFFB26CFF.toInt()
        canvas.drawCircle(cx, cy, radius, ringPaint)
        if (recording) {
            val half = radius * 0.38f
            rect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(rect, 3 * density, 3 * density, stopPaint)

            // индикатор «REC» + таймер
            val seconds = ((System.currentTimeMillis() - GameRecordService.startedAt) / 1000).coerceAtLeast(0)
            val text = String.format("%02d:%02d", seconds / 60, seconds % 60)
            val textWidth = textPaint.measureText(text) + 14 * density
            val top = circleSize + 4 * density
            rect.set(cx - textWidth / 2, top, cx + textWidth / 2, top + labelHeight - 2 * density)
            canvas.drawRoundRect(rect, 8 * density, 8 * density, pillPaint)
            if (blinkOn) {
                canvas.drawCircle(rect.left + 7 * density, rect.centerY(), 2.5f * density, dotPaint)
            }
            canvas.drawText(text, cx + 3 * density, rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        } else {
            canvas.drawCircle(cx, cy, radius * 0.55f, dotPaint)
        }
    }

    private fun applyState(isRecording: Boolean) {
        recording = isRecording
        alpha = if (isRecording) RECORDING_ALPHA else IDLE_ALPHA
        removeCallbacks(ticker)
        if (isRecording) post(ticker)
        invalidate()
    }

    // ---------------- GameRecordService.Listener ----------------

    override fun onStateChanged(recording: Boolean) = applyState(recording)

    override fun onMessage(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    // ---------------- касания ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                downX = x
                downY = y
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                if (dragging) {
                    val p = parent as? View
                    val maxX = ((p?.width ?: 0) - width).toFloat().coerceAtLeast(0f)
                    val maxY = ((p?.height ?: 0) - height).toFloat().coerceAtLeast(0f)
                    x = (downX + dx).coerceIn(0f, maxX)
                    y = (downY + dy).coerceIn(0f, maxY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) savePosition() else toggle()
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun savePosition() {
        val p = parent as? View ?: return
        val rangeX = (p.width - width).coerceAtLeast(1)
        val rangeY = (p.height - height).coerceAtLeast(1)
        prefs.edit()
            .putFloat(PREF_X, (x / rangeX).coerceIn(0f, 1f))
            .putFloat(PREF_Y, (y / rangeY).coerceIn(0f, 1f))
            .apply()
    }

    private fun restorePosition() {
        val p = parent as? View ?: return
        if (p.width == 0 || width == 0) return
        val rangeX = (p.width - width).coerceAtLeast(0)
        val rangeY = (p.height - height).coerceAtLeast(0)
        // по умолчанию: правый край, примерно на трети высоты (не мешает хотбару и кнопкам управления)
        val fx = prefs.getFloat(PREF_X, 1f)
        val fy = prefs.getFloat(PREF_Y, 0.3f)
        x = (rangeX * fx).coerceIn(0f, rangeX.toFloat())
        y = (rangeY * fy).coerceIn(0f, rangeY.toFloat())
    }

    // ---------------- запуск / остановка ----------------

    private fun toggle() {
        if (GameRecordService.recording) {
            GameRecordService.stop(activity)
        } else {
            requestAndStart()
        }
    }

    private fun requestAndStart() {
        val manager = activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val size = captureSize()
        activity.startActivityForResult(manager.createScreenCaptureIntent()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                GameRecordService.start(activity, result.resultCode, data, size[0], size[1], size[2])
            } else {
                Toast.makeText(activity, R.string.unreal_record_cancelled, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Размер кадра записи = размер экрана, но не больше 1920 по длинной стороне; кратно 2 (требование кодека). */
    @Suppress("DEPRECATION")
    private fun captureSize(): IntArray {
        val metrics = DisplayMetrics()
        (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        var w = metrics.widthPixels
        var h = metrics.heightPixels
        val longSide = max(w, h)
        if (longSide > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longSide
            w = (w * scale).roundToInt()
            h = (h * scale).roundToInt()
        }
        w = max(2, min(w, MAX_SIDE) and 1.inv())
        h = max(2, min(h, MAX_SIDE) and 1.inv())
        return intArrayOf(w, h, metrics.densityDpi)
    }

    companion object {
        const val PREF_ENABLED = "unrealRecordButton"
        private const val PREF_X = "recordBtnX"
        private const val PREF_Y = "recordBtnY"
        private const val IDLE_ALPHA = 0.85f
        private const val RECORDING_ALPHA = 0.55f
        private const val MAX_SIDE = 1920

        /** Включена ли кнопка в настройках лаунчера (по умолчанию да). */
        @JvmStatic
        fun isButtonEnabled(context: Context): Boolean =
            context.getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, true)

        /** Добавляет кнопку поверх содержимого активности. */
        @JvmStatic
        fun attach(activity: FCLActivity): RecordFloatButton {
            val button = RecordFloatButton(activity)
            activity.addContentView(button, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return button
        }
    }
}
