package com.creatiq.penprobe

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val MAX_LASSO_POINTS = 1536
internal const val MAX_SELECTION_PARTS = 16
internal const val MAX_SELECTION_PATH_POINTS = 4096
/** Up to 4096 × 4096 (a 4K or a 2550 × 3300 canvas whole) can be transformed in one piece. */
internal const val MAX_TRANSFORM_PIXELS = 16_777_216L
/** Per-axis scale reachable with Freeform and edge handles (with the uniform factor). */
internal const val MIN_AXIS_SCALE = 0.05f
internal const val MAX_AXIS_SCALE = 8f
internal const val MIN_TRANSFORM_PERCENT = 25
internal const val MAX_TRANSFORM_PERCENT = 300
/** Softest selection edge, in canvas pixels. */
internal const val MAX_FEATHER = 250f
internal enum class SelectionShape { RECTANGLE, LASSO, ELLIPSE, AUTOMATIC }
internal enum class SelectionMode(val label: String) { REPLACE("New"), ADD("Add"), SUBTRACT("Subtract"), MOVE("Move") }
internal data class SelectionPoint(val x: Int, val y: Int)
internal data class SelectionPart(val subtract: Boolean, val shape: SelectionMove)

/** Coordinates are half-open document pixels. The source and destination stay on the canvas. */
internal data class SelectionMove(val left: Int, val top: Int, val right: Int, val bottom: Int,
                                  val dx: Int = 0, val dy: Int = 0,
                                  val outline: List<SelectionPoint> = emptyList(),
                                  val factor: Float = 1f, val degrees: Float = 0f,
                                  val parts: List<SelectionPart> = emptyList(),
                                  /** Extra per-axis scale on top of [factor]; negative flips. */
                                  val sx: Float = 1f, val sy: Float = 1f,
                                  /** Soft edge (blur radius in canvas pixels) for painting, fills and adjustments. */
                                  val feather: Float = 0f,
                                  /**
                                   * Distort: where the source rectangle's corners land (TL, TR, BR, BL; x, y each), in
                                   * canvas pixels. Replaces dx/dy, factor, degrees and the axis scales.
                                   */
                                  val corners: List<Float>? = null) {
    /** Scale along the selection's own x and y (after [factor]); negative means flipped. */
    val scaleX get() = factor * sx
    val scaleY get() = factor * sy
    val stretched get() = sx != 1f || sy != 1f
    val width get() = right - left
    val height get() = bottom - top
    val transformed get() = factor != 1f || degrees != 0f || stretched || corners != null
    val distorted get() = corners != null
    val moved get() = dx != 0 || dy != 0 || transformed
    val centerX get() = (left + right) * .5f
    val centerY get() = (top + bottom) * .5f
    val canTransform get() = width.toLong() * height <= MAX_TRANSFORM_PIXELS
    val isLasso get() = outline.isNotEmpty()
    val hasPath get() = isLasso || parts.isNotEmpty()

    private fun validParts(w: Int, h: Int): Boolean {
        if (parts.isEmpty()) return true
        if (isLasso || parts.size !in 2..MAX_SELECTION_PARTS || parts.first().subtract ||
            parts.sumOf { it.shape.outline.size } > MAX_SELECTION_PATH_POINTS) return false
        if (parts.any { it.shape.parts.isNotEmpty() || it.shape.moved || !it.shape.valid(w, h) }) return false
        val added = parts.filterNot { it.subtract }
        return left >= added.minOf { it.shape.left } && right <= added.maxOf { it.shape.right } &&
            top >= added.minOf { it.shape.top } && bottom <= added.maxOf { it.shape.bottom }
    }

    fun combinedWith(shape: SelectionMove, subtract: Boolean): SelectionMove? {
        if (moved || shape.moved || shape.parts.isNotEmpty()) return null
        val old = parts.ifEmpty { listOf(SelectionPart(false, this)) }
        val next = old + SelectionPart(subtract, shape)
        if (next.size > MAX_SELECTION_PARTS || next.sumOf { it.shape.outline.size } > MAX_SELECTION_PATH_POINTS) return null
        val added = next.filterNot { it.subtract }
        return SelectionMove(added.minOf { it.shape.left }, added.minOf { it.shape.top },
            added.maxOf { it.shape.right }, added.maxOf { it.shape.bottom }, parts = next)
    }

    fun valid(w: Int, h: Int): Boolean =
        left in 0 until w && right in (left + 1)..w &&
        top in 0 until h && bottom in (top + 1)..h &&
        dx in -left..(w - right) && dy in -top..(h - bottom) &&
        factor in (MIN_TRANSFORM_PERCENT / 100f)..(MAX_TRANSFORM_PERCENT / 100f) &&
        degrees in -180f..180f && (!transformed || canTransform) &&
        sx.isFinite() && sy.isFinite() && kotlin.math.abs(scaleX) in MIN_AXIS_SCALE..MAX_AXIS_SCALE &&
        kotlin.math.abs(scaleY) in MIN_AXIS_SCALE..MAX_AXIS_SCALE && feather in 0f..MAX_FEATHER &&
        (corners == null || (dx == 0 && dy == 0 && factor == 1f && degrees == 0f && sx == 1f && sy == 1f &&
            convexQuad(corners) && corners.withIndex().all { (i, v) ->
                if (i % 2 == 0) v in -w.toFloat()..2f * w else v in -h.toFloat()..2f * h } &&
            rectToQuad(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), corners) != null)) &&
        (!isLasso || polygon(outline)?.let {
            it.left == left && it.top == top && it.right == right && it.bottom == bottom
        } == true) && validParts(w, h)

    fun translate(x: Int, y: Int, w: Int, h: Int) =
        if (corners != null) copy(corners = corners.mapIndexed { i, v -> v + if (i % 2 == 0) x - dx else y - dy })
        else copy(dx = x.coerceIn(-left, w - right), dy = y.coerceIn(-top, h - bottom))

    /** Where the four corners of the source rectangle land (TL, TR, BR, BL), in canvas pixels. */
    fun destinationQuad(): List<Float> {
        corners?.let { return it }
        val rad = Math.toRadians(degrees.toDouble())
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        fun px(x: Float, y: Float) = centerX + dx + (x - centerX) * scaleX * c - (y - centerY) * scaleY * s
        fun py(x: Float, y: Float) = centerY + dy + (x - centerX) * scaleX * s + (y - centerY) * scaleY * c
        val l = left.toFloat(); val t = top.toFloat(); val r = right.toFloat(); val b = bottom.toFloat()
        return listOf(px(l, t), py(l, t), px(r, t), py(r, t), px(r, b), py(r, b), px(l, b), py(l, b))
    }

    /** The same placement expressed as four free corners (for Distort). */
    fun asDistort(): SelectionMove = if (corners != null) this
        else copy(corners = destinationQuad(), dx = 0, dy = 0, factor = 1f, degrees = 0f, sx = 1f, sy = 1f)

    fun containsDestination(x: Float, y: Float): Boolean {
        if (corners != null) {
            val m = rectToQuad(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), corners) ?: return false
            val back = invert3(m)?.let { project(it, x, y) } ?: return false
            return containsSource(back.first, back.second)
        }
        var px = x - dx
        var py = y - dy
        if (transformed) {
            val rx = px - centerX
            val ry = py - centerY
            val radians = Math.toRadians(degrees.toDouble())
            val c = cos(radians).toFloat()
            val s = sin(radians).toFloat()
            px = centerX + (rx * c + ry * s) / scaleX
            py = centerY + (ry * c - rx * s) / scaleY
        }
        return containsSource(px, py)
    }

    private fun containsSource(px: Float, py: Float): Boolean {
        if (px < left || px >= right || py < top || py >= bottom) return false
        if (parts.isNotEmpty()) {
            var inside = false
            for (part in parts) if (part.shape.containsSource(px, py)) inside = !part.subtract
            return inside
        }
        if (!isLasso) return true
        var inside = false
        var a = outline.last()
        for (b in outline) {
            if ((a.y > py) != (b.y > py)) {
                val crossX = a.x + (b.x - a.x) * (py - a.y) / (b.y - a.y)
                if (px < crossX) inside = !inside
            }
            a = b
        }
        return inside
    }

    fun raster(scale: Float, w: Int, h: Int): SelectionMove {
        fun start(v: Int) = if (hasPath) floor(v * scale).toInt() else (v * scale).roundToInt()
        fun end(v: Int) = if (hasPath) ceil(v * scale).toInt() else (v * scale).roundToInt()
        val l = start(left).coerceIn(0, w - 1)
        val t = start(top).coerceIn(0, h - 1)
        val r = end(right).coerceIn(l + 1, w)
        val b = end(bottom).coerceIn(t + 1, h)
        return SelectionMove(l, t, r, b).translate((dx * scale).roundToInt(), (dy * scale).roundToInt(), w, h)
    }

    /** Source blocks are visited in memmove order so overlap never reads moved pixels. */
    fun blockTop(processed: Int, rows: Int) =
        if (dy > 0) bottom - processed - rows else top + processed

    companion object {
        fun polygon(points: List<SelectionPoint>): SelectionMove? {
            if (points.size !in 3..MAX_LASSO_POINTS) return null
            if (points.any { it.x !in 0..8192 || it.y !in 0..8192 }) return null
            val first = points.first()
            val second = points.firstOrNull { it != first } ?: return null
            if (points.none { (second.x - first.x) * (it.y - first.y) !=
                    (second.y - first.y) * (it.x - first.x) }) return null
            return SelectionMove(points.minOf { it.x }, points.minOf { it.y },
                points.maxOf { it.x }, points.maxOf { it.y }, outline = points.toList())
        }


        /** An ellipse inside the box from (x0, y0) to (x1, y1), as a lasso outline. */
        fun ellipse(x0: Int, y0: Int, x1: Int, y1: Int): SelectionMove? {
            val l = minOf(x0, x1); val r = maxOf(x0, x1); val t = minOf(y0, y1); val b = maxOf(y0, y1)
            if (r - l < 2 || b - t < 2) return null
            val cx = (l + r) / 2.0; val cy = (t + b) / 2.0
            val rx = (r - l) / 2.0; val ry = (b - t) / 2.0
            val steps = (Math.PI * (rx + ry) / 6).toInt().coerceIn(24, 180)
            val points = ArrayList<SelectionPoint>(steps)
            for (k in 0 until steps) {
                val a = 2 * Math.PI * k / steps
                val p = SelectionPoint(Math.round(cx + rx * cos(a)).toInt().coerceIn(l, r),
                    Math.round(cy + ry * sin(a)).toInt().coerceIn(t, b))
                if (points.lastOrNull() != p) points += p
            }
            return polygon(points)
        }

        fun between(x0: Int, y0: Int, x1: Int, y1: Int): SelectionMove? =
            if (x0 == x1 || y0 == y1) null
            else SelectionMove(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }
}
