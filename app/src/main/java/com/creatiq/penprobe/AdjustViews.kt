package com.creatiq.penprobe

/** A tile of the adjustments dock: a drawn silver icon over its name, glowing blue when chosen. */
internal class AdjustTile(context: android.content.Context, val kind: AdjustKind) : android.view.View(context) {
    private val d = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private val box = android.graphics.RectF()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = kind.label
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (isSelected) {
            box.set(3 * d, 3 * d, w - 3 * d, h - 3 * d)
            paint.style = android.graphics.Paint.Style.FILL
            paint.shader = android.graphics.RadialGradient(w / 2, h * .4f, w * .7f,
                0xff1a4f9c.toInt(), 0xff0d2240.toInt(), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRoundRect(box, 16 * d, 16 * d, paint)
            paint.shader = null
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.color = 0xff2f8bff.toInt()
            canvas.drawRoundRect(box, 16 * d, 16 * d, paint)
        }
        val cx = w / 2
        val cy = h * .4f
        val s = minOf(w, h) * .2f
        val silver = if (isSelected) 0xff3e9bff.toInt() else 0xffd9dde3.toInt()
        paint.shader = null
        paint.color = silver
        when (kind) {
            AdjustKind.HSL -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                paint.strokeWidth = 2.6f * d
                val knobs = floatArrayOf(.35f, -.3f, .15f)
                for (i in 0..2) {
                    val y = cy - s * .75f + i * s * .75f
                    canvas.drawLine(cx - s, y, cx + s, y, paint)
                    paint.style = android.graphics.Paint.Style.FILL
                    canvas.drawCircle(cx + knobs[i] * s * 2, y, 3.6f * d, paint)
                    paint.style = android.graphics.Paint.Style.STROKE
                }
            }
            AdjustKind.CURVES -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                canvas.drawLine(cx - s, cy + s, cx + s, cy - s, paint)
                paint.strokeWidth = 2.6f * d
                path.reset()
                path.moveTo(cx - s, cy + s)
                path.cubicTo(cx - s * .2f, cy + s * .9f, cx + s * .2f, cy - s * .9f, cx + s, cy - s)
                canvas.drawPath(path, paint)
                paint.style = android.graphics.Paint.Style.FILL
                canvas.drawCircle(cx - s * .45f, cy + s * .55f, 3.4f * d, paint)
                canvas.drawCircle(cx + s * .45f, cy - s * .55f, 3.4f * d, paint)
            }
            AdjustKind.SHARPEN -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.LinearGradient(cx - s, cy - s, cx + s, cy + s,
                    if (isSelected) 0xff8cc4ff.toInt() else 0xfff4f6f8.toInt(), if (isSelected) 0xff1f6fd6.toInt() else 0xff8a9099.toInt(),
                    android.graphics.Shader.TileMode.CLAMP)
                path.reset()
                path.moveTo(cx, cy - s * 1.05f)
                path.lineTo(cx + s * 1.1f, cy + s * .85f)
                path.lineTo(cx - s * 1.1f, cy + s * .85f)
                path.close()
                canvas.drawPath(path, paint)
                paint.shader = null
                paint.color = 0xff161a20.toInt()
                path.reset()
                path.moveTo(cx, cy - s * .35f)
                path.lineTo(cx + s * .6f, cy + s * .62f)
                path.lineTo(cx - s * .6f, cy + s * .62f)
                path.close()
                canvas.drawPath(path, paint)
            }
            AdjustKind.BALANCE -> {
                paint.style = android.graphics.Paint.Style.FILL
                val cols = intArrayOf(0xffff5a5a.toInt(), 0xff4fd36b.toInt(), 0xff4d9dff.toInt())
                for (i in 0..2) {
                    val ang = Math.toRadians((i * 120 - 90).toDouble())
                    paint.color = cols[i]
                    paint.alpha = 210
                    canvas.drawCircle(cx + (s * .38f * kotlin.math.cos(ang)).toFloat(), cy + (s * .38f * kotlin.math.sin(ang)).toFloat(), s * .62f, paint)
                }
                paint.alpha = 255
            }
            AdjustKind.FILL -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.LinearGradient(cx - s, cy + s * .8f, cx + s, cy - s * .8f,
                    if (isSelected) 0xff8cc4ff.toInt() else 0xfff4f6f8.toInt(), 0x00f4f6f8, android.graphics.Shader.TileMode.CLAMP)
                box.set(cx - s, cy - s * .8f, cx + s, cy + s * .8f)
                canvas.drawRoundRect(box, 4 * d, 4 * d, paint)
                paint.shader = null
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                canvas.drawLine(cx - s * .6f, cy + s * .45f, cx + s * .6f, cy - s * .45f, paint)
                paint.style = android.graphics.Paint.Style.FILL
                canvas.drawCircle(cx - s * .6f, cy + s * .45f, 2.6f * d, paint)
                canvas.drawCircle(cx + s * .6f, cy - s * .45f, 2f * d, paint)
            }
            AdjustKind.GRADIENT -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.LinearGradient(cx - s, cy, cx + s, cy,
                    0xff1b1f26.toInt(), if (isSelected) 0xff8cc4ff.toInt() else 0xfff4f6f8.toInt(), android.graphics.Shader.TileMode.CLAMP)
                box.set(cx - s, cy - s * .8f, cx + s, cy + s * .8f)
                canvas.drawRoundRect(box, 4 * d, 4 * d, paint)
                paint.shader = null
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 1.5f * d
                paint.color = silver
                canvas.drawRoundRect(box, 4 * d, 4 * d, paint)
            }
            AdjustKind.MOTION -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                for (i in 0..2) {
                    paint.strokeWidth = (4f - i) * d
                    paint.alpha = 255 - i * 60
                    val y = cy - s * .6f + i * s * .6f
                    canvas.drawLine(cx - s + i * s * .3f, y, cx + s, y, paint)
                }
                paint.alpha = 255
            }
            AdjustKind.PERSPECTIVE -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                for (i in 0..3) {
                    val f = i / 3f
                    canvas.drawLine(cx - s * .35f + f * s * .7f, cy - s * .7f, cx - s * 1.1f + f * s * 2.2f, cy + s * .8f, paint)
                    val y = cy - s * .7f + f * f * s * 1.5f
                    val half = s * (.35f + .75f * (y - (cy - s * .7f)) / (s * 1.5f))
                    canvas.drawLine(cx - half, y, cx + half, y, paint)
                }
            }
            AdjustKind.NOISE -> {
                paint.style = android.graphics.Paint.Style.FILL
                for (i in 0 until 26) {
                    val px = cx - s + ((i * 37) % 23) / 23f * 2 * s
                    val py = cy - s + ((i * 53) % 19) / 19f * 2 * s
                    paint.alpha = 120 + (i * 41) % 135
                    canvas.drawCircle(px, py, (1.2f + (i % 3) * .7f) * d, paint)
                }
                paint.alpha = 255
            }
            AdjustKind.BLOOM -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.RadialGradient(cx, cy, s * 1.3f,
                    intArrayOf(0xffffffff.toInt(), if (isSelected) 0x993e9bff.toInt() else 0x88ffffff.toInt(), 0x00ffffff),
                    floatArrayOf(0f, .35f, 1f), android.graphics.Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, s * 1.3f, paint)
                paint.shader = null
            }
            AdjustKind.GLITCH -> {
                paint.style = android.graphics.Paint.Style.FILL
                val rows = floatArrayOf(-.9f, -.45f, 0f, .45f)
                val shifts = floatArrayOf(.2f, -.35f, .4f, -.1f)
                for (i in rows.indices) {
                    paint.color = 0xffff5a5a.toInt(); paint.alpha = 170
                    canvas.drawRect(cx - s + shifts[i] * s - 2 * d, cy + rows[i] * s, cx + s * .7f + shifts[i] * s - 2 * d, cy + (rows[i] + .3f) * s, paint)
                    paint.color = 0xff4db8ff.toInt(); paint.alpha = 170
                    canvas.drawRect(cx - s + shifts[i] * s + 2 * d, cy + rows[i] * s, cx + s * .7f + shifts[i] * s + 2 * d, cy + (rows[i] + .3f) * s, paint)
                }
                paint.alpha = 255
            }
            AdjustKind.HALFTONE -> {
                paint.style = android.graphics.Paint.Style.FILL
                for (r in 0..3) for (c in 0..3) {
                    val f = (r + c) / 6f
                    canvas.drawCircle(cx - s * .75f + c * s * .5f, cy - s * .75f + r * s * .5f, (.8f + 2.6f * f) * d, paint)
                }
            }
            AdjustKind.CHROMATIC -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 2.4f * d
                paint.color = 0xffff5a5a.toInt()
                canvas.drawCircle(cx - 2.5f * d, cy, s * .8f, paint)
                paint.color = 0xff4db8ff.toInt()
                canvas.drawCircle(cx + 2.5f * d, cy, s * .8f, paint)
                paint.color = silver
                canvas.drawCircle(cx, cy, s * .8f, paint)
            }
            AdjustKind.LIQUIFY -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 2.4f * d
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                path.reset()
                var first = true
                var t = 0f
                while (t < 5.5f) {
                    val rr = s * (.12f + t * .16f)
                    val x = cx + rr * kotlin.math.cos(t * 2.2f)
                    val y = cy + rr * kotlin.math.sin(t * 2.2f)
                    if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
                    t += .1f
                }
                canvas.drawPath(path, paint)
            }
            AdjustKind.CLONE -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 2.2f * d
                canvas.drawCircle(cx - s * .35f, cy - s * .3f, s * .5f, paint)
                paint.style = android.graphics.Paint.Style.FILL
                canvas.drawCircle(cx + s * .4f, cy + s * .35f, s * .5f, paint)
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                canvas.drawLine(cx - s * .35f, cy - s * .9f, cx - s * .35f, cy + s * .3f, paint)
                canvas.drawLine(cx - s * .95f, cy - s * .3f, cx + s * .25f, cy - s * .3f, paint)
            }
            AdjustKind.BLUR -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.LinearGradient(cx - s, cy - s, cx + s, cy + s,
                    if (isSelected) 0xff8cc4ff.toInt() else 0xfff4f6f8.toInt(), if (isSelected) 0xff1f6fd6.toInt() else 0xff8a9099.toInt(),
                    android.graphics.Shader.TileMode.CLAMP)
                path.reset()
                path.moveTo(cx, cy - s * 1.1f)
                path.cubicTo(cx + s * .9f, cy - s * .1f, cx + s * .8f, cy + s * .9f, cx, cy + s * .9f)
                path.cubicTo(cx - s * .8f, cy + s * .9f, cx - s * .9f, cy - s * .1f, cx, cy - s * 1.1f)
                canvas.drawPath(path, paint)
                paint.shader = null
            }
        }
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (isSelected) 0xffffffff.toInt() else 0xffc7ccd3.toInt()
        paint.textSize = 12f * d
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(kind.label, cx, h - 9 * d, paint)
    }
}

/**
 * The Curves editor: points on a square over the image's histogram. Drag a point; touch the curve
 * elsewhere to add one; drag an inner point out of the square to remove it. The ends move up and down.
 */
internal class CurvesEditor(context: android.content.Context, private val changed: () -> Unit) : android.view.View(context) {
    val channels = List(4) { mutableListOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 1f)) }
    var channel = 0
        set(value) { field = value; invalidate() }
    var histogram: IntArray? = null
        set(value) { field = value; invalidate() }

    private val d = resources.displayMetrics.density
    private val pad = 14f * d
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private var dragging: FloatArray? = null
    private val colors = intArrayOf(0xffe8ecf2.toInt(), 0xffff5a5a.toInt(), 0xff4fd36b.toInt(), 0xff4d9dff.toInt())

    init { contentDescription = "Curves editor" }

    fun reset() {
        for (c in channels) { c.clear(); c += floatArrayOf(0f, 0f); c += floatArrayOf(1f, 1f) }
        invalidate()
    }

    private val box get() = minOf(width.toFloat(), height.toFloat()) - 2 * pad
    private val left get() = (width - box) / 2f
    private fun sx(x: Float) = left + x * box
    private fun sy(y: Float) = pad + (1f - y) * box

    override fun onDraw(canvas: android.graphics.Canvas) {
        canvas.drawColor(0xff11151a.toInt())
        histogram?.let { bins ->
            val top = (bins.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
            path.reset()
            path.moveTo(sx(0f), sy(0f))
            for (i in 0..255) path.lineTo(sx(i / 255f), sy(kotlin.math.sqrt(bins[i] / top) * .9f))
            path.lineTo(sx(1f), sy(0f))
            path.close()
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = 0x33ffffff
            canvas.drawPath(path, paint)
        }
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = 0x26ffffff
        for (i in 0..4) {
            val f = i / 4f
            canvas.drawLine(sx(f), sy(0f), sx(f), sy(1f), paint)
            canvas.drawLine(sx(0f), sy(f), sx(1f), sy(f), paint)
        }
        val table = curveTable(channels[channel])
        path.reset()
        for (i in 0..255) {
            val px = sx(i / 255f)
            val py = sy(table[i])
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        paint.strokeWidth = 2.5f * d
        paint.color = colors[channel]
        canvas.drawPath(path, paint)
        paint.style = android.graphics.Paint.Style.FILL
        for (p in channels[channel]) {
            paint.color = if (p === dragging) 0xff2f80ff.toInt() else colors[channel]
            canvas.drawCircle(sx(p[0]), sy(p[1]), 7f * d, paint)
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val points = channels[channel]
        val x = (event.x - left) / box
        val y = 1f - (event.y - pad) / box
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = points.minByOrNull { kotlin.math.hypot(sx(it[0]) - event.x, sy(it[1]) - event.y) }
                    ?.takeIf { kotlin.math.hypot(sx(it[0]) - event.x, sy(it[1]) - event.y) < 30f * d }
                if (dragging == null && x in .02f..0.98f && points.size < 12) {
                    val added = floatArrayOf(x, curveTable(points)[(x * 255).toInt().coerceIn(0, 255)])
                    points += added
                    points.sortBy { it[0] }
                    dragging = added
                    changed()
                }
                invalidate()
            }
            android.view.MotionEvent.ACTION_MOVE -> dragging?.let { p ->
                val i = points.indexOf(p)
                val end = i == 0 || i == points.lastIndex
                if (!end) {
                    val lo = points[i - 1][0] + .02f
                    val hi = points[i + 1][0] - .02f
                    p[0] = x.coerceIn(lo, maxOf(lo, hi))
                }
                p[1] = if (!end && (y < -.12f || y > 1.12f)) y else y.coerceIn(0f, 1f)
                if (!end) p[1] = p[1].coerceIn(-.2f, 1.2f)
                changed()
                invalidate()
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                dragging?.let { p ->
                    val i = points.indexOf(p)
                    if (i > 0 && i < points.lastIndex && (p[1] < -.1f || p[1] > 1.1f)) points.removeAt(i)
                    else p[1] = p[1].coerceIn(0f, 1f)
                }
                dragging = null
                changed()
                invalidate()
            }
        }
        return true
    }
}


/**
 * The Gradient Map editor: a gradient bar with stops below it. Tap a stop to choose it, drag it along,
 * tap the bar to add one, drag a stop down off the bar to remove it (two always stay).
 */
internal class GradientBar(context: android.content.Context, private val changed: () -> Unit) : android.view.View(context) {
    val positions = ArrayList<Float>()
    val colors = ArrayList<Int>()
    var selected = 0
        private set
    private val d = resources.displayMetrics.density
    private val pad = 16f * d
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val box = android.graphics.RectF()
    private var dragging = -1
    private var downY = 0f

    fun set(newPositions: FloatArray, newColors: IntArray) {
        positions.clear(); colors.clear()
        newPositions.forEach { positions += it }
        newColors.forEach { colors += it }
        selected = 0
        invalidate()
    }

    fun setSelectedColor(color: Int) {
        if (selected in colors.indices) { colors[selected] = color or (0xff shl 24); invalidate(); changed() }
    }

    fun table(): IntArray = gradientTable(positions.toFloatArray(), colors.toIntArray())

    override fun onDraw(canvas: android.graphics.Canvas) {
        val barTop = 6 * d
        val barBottom = height * .55f
        val tab = table()
        val w = width - 2 * pad
        for (i in 0 until 256) {
            paint.color = tab[i]
            canvas.drawRect(pad + w * i / 256f, barTop, pad + w * (i + 1) / 256f + 1, barBottom, paint)
        }
        for (i in positions.indices) {
            val x = pad + positions[i] * w
            box.set(x - 9 * d, barBottom + 6 * d, x + 9 * d, barBottom + 26 * d)
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = colors[i]
            canvas.drawRoundRect(box, 5 * d, 5 * d, paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = (if (i == selected) 3f else 1.5f) * d
            paint.color = if (i == selected) 0xff2f80ff.toInt() else 0xffdfe4ea.toInt()
            canvas.drawRoundRect(box, 5 * d, 5 * d, paint)
            paint.style = android.graphics.Paint.Style.FILL
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val w = width - 2 * pad
        val x = ((event.x - pad) / w).coerceIn(0f, 1f)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downY = event.y
                dragging = positions.indices.minByOrNull { kotlin.math.abs(positions[it] - x) }
                    ?.takeIf { kotlin.math.abs(positions[it] - x) * w < 22 * d } ?: -1
                if (dragging < 0) {
                    // The color at x comes from the gradient as it is, before the new stop exists:
                    // adding the position first made the table read a color that was not there yet.
                    val color = table()[(x * 255).toInt().coerceIn(0, 255)]
                    positions += x
                    colors += color
                    dragging = positions.lastIndex
                    changed()
                }
                selected = dragging
                invalidate()
            }
            android.view.MotionEvent.ACTION_MOVE -> if (dragging >= 0) {
                positions[dragging] = x
                changed()
                invalidate()
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (dragging >= 0 && event.y - downY > 60 * d && positions.size > 2) {
                    positions.removeAt(dragging); colors.removeAt(dragging)
                    selected = 0
                    changed()
                }
                dragging = -1
                invalidate()
            }
        }
        return true
    }
}
