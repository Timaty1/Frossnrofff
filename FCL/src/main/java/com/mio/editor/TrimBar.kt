package com.mio.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Timeline of one source video: two handles trim it, the white line is the playhead. */
class TrimBar(context: Context) : View(context) {
    var onStart: () -> Unit = {}
    var onChange: (handle: Int, ms: Int) -> Unit = { _, _ -> }
    var onStop: () -> Unit = {}

    var position = 0
        set(value) {
            field = value
            invalidate()
        }
    private var length = 1
    private var from = 0
    private var to = 1
    private var active = HEAD
    private var remembered = false

    private val d = resources.displayMetrics.density
    private val pad = 16 * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun set(length: Int, from: Int, to: Int) {
        this.length = length.coerceAtLeast(1)
        this.from = from
        this.to = to
        position = from
    }

    private fun x(ms: Int) = pad + (width - 2 * pad) * ms / length

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        paint.color = color
        c.drawRoundRect(l, t, r, b, 4 * d, 4 * d, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        box(canvas, pad, h * 0.3f, width - pad, h * 0.7f, 0xFF2A0C5E.toInt())
        box(canvas, x(from), h * 0.2f, x(to), h * 0.8f, 0xFF8B3DFF.toInt())
        for (edge in floatArrayOf(x(from), x(to))) {
            box(canvas, edge - 7 * d, h * 0.08f, edge + 7 * d, h * 0.92f, 0xFFE9DCFF.toInt())
            box(canvas, edge - d, h * 0.32f, edge + d, h * 0.68f, 0xFF4A16B8.toInt())
        }
        box(canvas, x(position) - 1.5f * d, 0f, x(position) + 1.5f * d, h, 0xFFFFFFFF.toInt())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val ms = ((event.x - pad) / (width - 2 * pad) * length).toInt().coerceIn(0, length)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                val toFrom = abs(event.x - x(from))
                val toTo = abs(event.x - x(to))
                active = when {
                    minOf(toFrom, toTo) > 22 * d -> HEAD
                    toFrom <= toTo -> FROM
                    else -> TO
                }
                remembered = false
                if (active == HEAD) drag(ms)
            }
            MotionEvent.ACTION_MOVE -> drag(ms)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onStop()
        }
        return true
    }

    private fun drag(ms: Int) {
        // One undo step per handle drag, and none for a tap or a playhead move
        if (active != HEAD && !remembered) {
            remembered = true
            onStart()
        }
        val value = when (active) {
            FROM -> ms.coerceIn(0, (to - MIN_MS).coerceAtLeast(0)).also { from = it }
            TO -> ms.coerceIn((from + MIN_MS).coerceAtMost(length), length).also { to = it }
            else -> ms.coerceIn(from, to)
        }
        position = value
        onChange(active, value)
    }

    companion object {
        const val HEAD = 0
        const val FROM = 1
        const val TO = 2
        const val MIN_MS = 300
    }
}
