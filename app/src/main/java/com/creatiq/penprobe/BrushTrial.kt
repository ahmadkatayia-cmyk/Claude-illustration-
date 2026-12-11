package com.creatiq.penprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.InputType
import android.provider.OpenableColumns
import android.os.Build
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.InputFilter
import android.text.TextUtils
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.EOFException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Small, isolated pad. Changing its recipe never changes document state or history. */
internal class BrushTrial(context: Context, private val tip: BrushTip, private val settings: BrushSettings,
                         private val color: Int, initial: BrushRecipe) : View(context) {
    private data class Sample(val x: Float, val y: Float, val force: Float, val pen: Boolean)
    private val ink = StrokeInk()
    private val samples = ArrayDeque<ArrayList<Sample>>()
    private var active: ArrayList<Sample>? = null
    private var pointer = -1
    private val opacity = settings.colorFor(color, false) ushr 24
    var recipe = initial
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    /** The pen pressure curve to test; raw pressure is kept so a new curve redraws the same strokes. */
    var curve = PressureCurve.LINEAR
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }
    /** Raw pen pressure while drawing on the pad, -1 when lifted. */
    var pressureSeen: (Float) -> Unit = {}

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        contentDescription = "Brush preview drawing pad"
    }

    fun clear() {
        samples.clear()
        active = null
        pointer = -1
        invalidate()
    }

    private fun stylize(p: Sample): Dot {
        val force = if (p.pen) curve.map(p.force) else p.force
        return Dot(p.x, p.y, settings.radius(force, p.pen, false, tip, recipe),
            if (p.pen && recipe.usesForce(tip)) recipe.grainForce(force) else 1f)
    }

    private fun render(canvas: Canvas, points: List<Sample>) {
        if (points.isEmpty()) return
        val layer = if (opacity < 255) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), opacity)
            else -1
        ink.bind(color, false, tip, 1f, 0f, 0f, recipe)
        var last = stylize(points.first())
        ink.dab(canvas, tip, last.x, last.y, last.radius, last.force)
        for (i in 1 until points.size) {
            val p = stylize(points[i])
            paintSegment(canvas, ink, tip, 1f, 0f, 0f, last, p, recipe)
            last = p
        }
        if (layer != -1) canvas.restoreToCount(layer)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (samples.isEmpty() && active == null) {
            val line = List(28) { i ->
                val t = i / 27f
                Sample(width * (.12f + .76f * t),
                    height * (.5f + .17f * kotlin.math.sin(t * 6.2831855f)), .16f + .84f * t, true)
            }
            render(canvas, line)
        } else {
            for (stroke in samples) render(canvas, stroke)
            active?.let { render(canvas, it) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        fun add(x: Float, y: Float, force: Float, pen: Boolean) {
            val points = active ?: return
            val point = Sample(x.coerceIn(0f, width.toFloat()), y.coerceIn(0f, height.toFloat()),
                if (force.isFinite()) force.coerceIn(0f, 1f) else 0f, pen)
            if (pen) pressureSeen(point.force)
            if (points.lastOrNull() == point) return
            if (points.size < 300) points.add(point)
            else points[points.lastIndex] = point
        }
        fun pen(i: Int) = event.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                pointer = event.getPointerId(index)
                active = ArrayList()
                add(event.getX(index), event.getY(index), event.getPressure(index), pen(index))
            }
            MotionEvent.ACTION_MOVE -> {
                val i = if (pointer < 0) -1 else event.findPointerIndex(pointer)
                if (i >= 0) {
                    for (j in 0 until event.historySize) {
                        add(event.getHistoricalX(i, j), event.getHistoricalY(i, j),
                            event.getHistoricalPressure(i, j), pen(i))
                    }
                    add(event.getX(i), event.getY(i), event.getPressure(i), pen(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(index) == pointer) {
                pressureSeen(-1f)
                active?.let {
                    if (samples.size >= 6) samples.removeFirst()
                    samples.addLast(it)
                }
                pointer = -1
                active = null
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                pointer = -1
                active = null
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        postInvalidateOnAnimation()
        return true
    }
}

