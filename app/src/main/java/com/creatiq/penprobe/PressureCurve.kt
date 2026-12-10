package com.creatiq.penprobe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * How S Pen pressure becomes brush pressure. Four points: the start (at no pressure), two free points
 * and the end (at full pressure), joined by a monotone cubic so the output never goes back down.
 */
internal data class PressureCurve(
    val start: Float = 0f,
    val x1: Float = 1f / 3f, val y1: Float = 1f / 3f,
    val x2: Float = 2f / 3f, val y2: Float = 2f / 3f,
    val end: Float = 1f
) {
    val xs get() = floatArrayOf(0f, x1, x2, 1f)
    val ys get() = floatArrayOf(start, y1, y2, end)
    val isLinear get() = this == LINEAR

    private val table: FloatArray by lazy { buildTable() }

    /** Pressure 0..1 in, pressure 0..1 out. */
    fun map(pressure: Float): Float {
        if (isLinear || !pressure.isFinite()) return pressure
        val p = pressure.coerceIn(0f, 1f) * (TABLE - 1)
        val i = p.toInt().coerceAtMost(TABLE - 2)
        val t = p - i
        return table[i] + (table[i + 1] - table[i]) * t
    }

    private fun buildTable(): FloatArray {
        val x = xs
        val y = ys
        // Fritsch–Carlson monotone tangents.
        val d = FloatArray(3) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]).coerceAtLeast(1e-4f) }
        val m = FloatArray(4)
        m[0] = d[0]; m[3] = d[2]
        for (k in 1..2) m[k] = if (d[k - 1] * d[k] <= 0f) 0f else (d[k - 1] + d[k]) / 2f
        for (k in 0..2) {
            if (d[k] == 0f) { m[k] = 0f; m[k + 1] = 0f; continue }
            val a = m[k] / d[k]
            val b = m[k + 1] / d[k]
            val s = a * a + b * b
            if (s > 9f) {
                val tau = 3f / sqrt(s)
                m[k] = tau * a * d[k]
                m[k + 1] = tau * b * d[k]
            }
        }
        return FloatArray(TABLE) { i ->
            val px = i / (TABLE - 1f)
            var k = 0
            while (k < 2 && px > x[k + 1]) k++
            val h = (x[k + 1] - x[k]).coerceAtLeast(1e-4f)
            val t = ((px - x[k]) / h).coerceIn(0f, 1f)
            val t2 = t * t
            val t3 = t2 * t
            val v = (2 * t3 - 3 * t2 + 1) * y[k] + (t3 - 2 * t2 + t) * h * m[k] +
                (-2 * t3 + 3 * t2) * y[k + 1] + (t3 - t2) * h * m[k + 1]
            v.coerceIn(0f, 1f)
        }
    }

    fun encode() = listOf(start, x1, y1, x2, y2, end).joinToString(",")

    companion object {
        private const val TABLE = 257
        val LINEAR = PressureCurve()
        /** A light hand: full width sooner. */
        val SOFT = PressureCurve(0f, .2f, .48f, .55f, .85f, 1f)
        /** A heavy hand: more room for thin lines. */
        val FIRM = PressureCurve(0f, .45f, .15f, .8f, .5f, 1f)

        fun decode(text: String?): PressureCurve {
            val v = text?.split(',')?.mapNotNull { it.toFloatOrNull() } ?: return LINEAR
            if (v.size != 6 || v.any { !it.isFinite() }) return LINEAR
            return sanitize(PressureCurve(v[0], v[1], v[2], v[3], v[4], v[5]))
        }

        fun sanitize(c: PressureCurve): PressureCurve {
            val x1 = c.x1.coerceIn(GAP, 1f - 2 * GAP)
            val x2 = c.x2.coerceIn(x1 + GAP, 1f - GAP)
            return PressureCurve(c.start.coerceIn(0f, 1f), x1, c.y1.coerceIn(0f, 1f), x2,
                c.y2.coerceIn(0f, 1f), c.end.coerceIn(0f, 1f))
        }

        const val GAP = .05f
    }
}

/** A square editor for [PressureCurve]: drag the four points; the dot shows the pen's current pressure. */
internal class PressureCurveEditor(context: Context, initial: PressureCurve,
                                   private val changed: (PressureCurve) -> Unit) : View(context) {
    var curve = initial
        set(value) { field = value; invalidate() }
    /** Raw pressure of the pen on the test pad, or -1 when not drawing. */
    var marker = -1f
        set(value) { if (field != value) { field = value; invalidate() } }

    private val density = resources.displayMetrics.density
    private val pad = 18f * density
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33ffffff; strokeWidth = density }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff2f80ff.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f * density
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99ffffff.toInt(); textSize = 11f * density }
    private val path = Path()
    private var dragging = -1

    init { contentDescription = "Pressure curve editor" }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w.coerceAtMost((300 * density).toInt()))
    }

    private val box get() = (minOf(width, height) - 2 * pad)
    private val left get() = (width - box) / 2f
    private fun sx(x: Float) = left + x * box
    private fun sy(y: Float) = pad + (1f - y) * box

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xff1d1d1d.toInt())
        for (i in 0..4) {
            val f = i / 4f
            canvas.drawLine(sx(f), sy(0f), sx(f), sy(1f), grid)
            canvas.drawLine(sx(0f), sy(f), sx(1f), sy(f), grid)
        }
        canvas.drawLine(sx(0f), sy(0f), sx(1f), sy(1f), grid)
        path.reset()
        for (i in 0..64) {
            val x = i / 64f
            val px = sx(x)
            val py = sy(curve.map(x))
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        canvas.drawPath(path, line)
        val xs = curve.xs
        val ys = curve.ys
        for (i in 0..3) {
            handle.style = Paint.Style.FILL
            handle.color = if (i == dragging) 0xff2f80ff.toInt() else Color.WHITE
            canvas.drawCircle(sx(xs[i]), sy(ys[i]), 8f * density, handle)
        }
        if (marker >= 0f) {
            val out = curve.map(marker)
            handle.color = 0xffffc23d.toInt()
            canvas.drawCircle(sx(marker), sy(out), 6f * density, handle)
            canvas.drawText("pen ${(marker * 100).toInt()}% → ${(out * 100).toInt()}%", sx(0f) + 4 * density,
                sy(1f) + 14 * density, label)
        }
        canvas.drawText("light", sx(0f), sy(0f) + 14 * density, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText("hard", sx(1f), sy(0f) + 14 * density, label)
        label.textAlign = Paint.Align.LEFT
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = ((event.x - left) / box).coerceIn(0f, 1f)
        val y = (1f - (event.y - pad) / box).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val xs = curve.xs
                val ys = curve.ys
                var best = -1
                var bestD = 36f * density
                for (i in 0..3) {
                    val d = hypot(sx(xs[i]) - event.x, sy(ys[i]) - event.y)
                    if (d < bestD) { bestD = d; best = i }
                }
                dragging = best
                if (best < 0) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (dragging >= 0) {
                val c = curve
                val next = when (dragging) {
                    0 -> c.copy(start = y)
                    1 -> c.copy(x1 = x, y1 = y)
                    2 -> c.copy(x2 = x, y2 = y)
                    else -> c.copy(end = y)
                }
                val clean = PressureCurve.sanitize(next)
                if (abs(clean.x1 - c.x1) + abs(clean.y1 - c.y1) + abs(clean.x2 - c.x2) + abs(clean.y2 - c.y2) +
                    abs(clean.start - c.start) + abs(clean.end - c.end) > 1e-4f) {
                    curve = clean
                    changed(clean)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = -1; invalidate() }
        }
        return true
    }
}
