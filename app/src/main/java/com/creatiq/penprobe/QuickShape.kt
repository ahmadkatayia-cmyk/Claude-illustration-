package com.creatiq.penprobe

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class ShapeKind(val label: String) {
    LINE("Line"), CIRCLE("Circle"), ELLIPSE("Ellipse"), POLYGON("Polygon"), POLYLINE("Polyline"), ARC("Arc")
}

/** A clean shape for a hand-drawn stroke: [xy] holds its points as x0, y0, x1, y1… */
internal class FittedShape(val kind: ShapeKind, val xy: FloatArray) {
    val size get() = xy.size / 2
    val closed get() = kind == ShapeKind.CIRCLE || kind == ShapeKind.ELLIPSE || kind == ShapeKind.POLYGON
    /** The point the shape scales and turns around: its centre, or the start of an open shape. */
    fun pivot(): Pair<Float, Float> {
        if (!closed) return xy[0] to xy[1]
        val count = size - 1 // the last point repeats the first
        var x = 0f; var y = 0f
        for (k in 0 until count) { x += xy[2 * k]; y += xy[2 * k + 1] }
        return x / count to y / count
    }
    /** A label for the shape, naming triangles and quadrilaterals. */
    val label get() = when {
        kind == ShapeKind.POLYGON && size - 1 == 3 -> "Triangle"
        kind == ShapeKind.POLYGON && size - 1 == 4 -> "Quadrilateral"
        else -> kind.label
    }
}

/** The perfect version (circle, square, equilateral triangle, regular polygon), or null when there is none. */
internal fun perfectShape(shape: FittedShape): FittedShape? {
    if (!shape.closed || shape.kind == ShapeKind.CIRCLE) return null
    val (cx, cy) = shape.pivot()
    val count = shape.size - 1
    var r = 0f
    for (k in 0 until count) r += hypot(shape.xy[2 * k] - cx, shape.xy[2 * k + 1] - cy)
    r /= count
    val start = atan2(shape.xy[1] - cy, shape.xy[0] - cx).toDouble()
    // Keep the way round the shape was drawn.
    var area = 0f
    for (k in 0 until count) {
        val n = (k + 1) % count
        area += shape.xy[2 * k] * shape.xy[2 * n + 1] - shape.xy[2 * n] * shape.xy[2 * k + 1]
    }
    val direction = if (area >= 0f) 1.0 else -1.0
    val corners = if (shape.kind == ShapeKind.POLYGON) count else 0
    val steps = if (corners > 0) corners else (2 * PI * r / 6.0).toInt().coerceIn(32, 400)
    val xy = FloatArray((steps + 1) * 2)
    for (k in 0..steps) {
        val t = start + direction * 2.0 * PI * k / steps
        xy[2 * k] = (cx + r * cos(t)).toFloat()
        xy[2 * k + 1] = (cy + r * sin(t)).toFloat()
    }
    return FittedShape(if (corners > 0) ShapeKind.POLYGON else ShapeKind.CIRCLE, xy)
}

/**
 * QuickShape: decide whether the stroke through [xs]/[ys] was meant as a line, circle, ellipse,
 * polygon (closed, 3–6 corners) or polyline (open, 2–4 bends), and return it drawn cleanly.
 * Null when nothing fits well enough; the stroke then stays as drawn.
 */
internal fun fitQuickShape(xs: FloatArray, ys: FloatArray): FittedShape? {
    val n = min(xs.size, ys.size)
    if (n < 3) return null
    var length = 0f
    for (i in 1 until n) length += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    if (length < 8f) return null
    // Even spacing along the path, so slow parts of the stroke don't weigh more.
    val m = 96
    val rx = FloatArray(m)
    val ry = FloatArray(m)
    run {
        val step = length / (m - 1)
        var seg = 1
        var segStart = 0f
        var segLen = hypot(xs[1] - xs[0], ys[1] - ys[0])
        for (k in 0 until m) {
            val target = k * step
            while (seg < n - 1 && segStart + segLen < target) {
                segStart += segLen
                seg++
                segLen = hypot(xs[seg] - xs[seg - 1], ys[seg] - ys[seg - 1])
            }
            val t = if (segLen <= 0f) 0f else ((target - segStart) / segLen).coerceIn(0f, 1f)
            rx[k] = xs[seg - 1] + (xs[seg] - xs[seg - 1]) * t
            ry[k] = ys[seg - 1] + (ys[seg] - ys[seg - 1]) * t
        }
    }
    var minX = rx[0]; var maxX = rx[0]; var minY = ry[0]; var maxY = ry[0]
    for (k in 1 until m) {
        minX = min(minX, rx[k]); maxX = max(maxX, rx[k]); minY = min(minY, ry[k]); maxY = max(maxY, ry[k])
    }
    val diag = hypot(maxX - minX, maxY - minY)
    if (diag < 6f) return null

    val chord = hypot(rx[m - 1] - rx[0], ry[m - 1] - ry[0])
    // A line: nothing strays far from the segment between the ends.
    if (chord > .5f * length) {
        var dev = 0f
        for (k in 0 until m) dev = max(dev, segmentDistance(rx[k], ry[k], rx[0], ry[0], rx[m - 1], ry[m - 1]))
        if (dev <= max(.06f * chord, 2f)) return FittedShape(ShapeKind.LINE, floatArrayOf(rx[0], ry[0], rx[m - 1], ry[m - 1]))
    }

    val closed = chord <= .25f * diag && length > 1.8f * diag
    if (closed) {
        val ellipse = fitEllipse(rx, ry, m - 1)
        val polygon = simplify(rx, ry, m, .06f * diag, closed = true)
            ?.takeIf { it.size / 2 in 3..6 }
        val polygonError = polygon?.let { pathError(rx, ry, it, closed = true) / diag }
        val ellipseError = ellipse?.let { it.second / diag }
        return when {
            polygonError != null && polygonError < .045f && (ellipseError == null || polygonError < ellipseError * .8f) ->
                FittedShape(ShapeKind.POLYGON, polygon + floatArrayOf(polygon[0], polygon[1]))
            ellipse != null && ellipseError!! < .05f -> ellipse.first
            else -> null
        }
    }
    val polyline = simplify(rx, ry, m, .05f * diag, closed = false)?.takeIf { it.size / 2 in 3..5 }
    // Only real corners: a smooth curve is not a polyline.
    if (polyline != null && pathError(rx, ry, polyline, closed = false) / diag < .02f && sharpCorners(polyline))
        return FittedShape(ShapeKind.POLYLINE, polyline)
    return fitArc(rx, ry, m, diag)
}

/** A circular arc through the samples (least-squares circle), from the first sample to the last. */
private fun fitArc(rx: FloatArray, ry: FloatArray, m: Int, diag: Float): FittedShape? {
    // x² + y² + Dx + Ey + F = 0, solved on coordinates relative to the mean for stability.
    var mx = 0.0; var my = 0.0
    for (k in 0 until m) { mx += rx[k]; my += ry[k] }
    mx /= m; my /= m
    var suu = 0.0; var svv = 0.0; var suv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
    for (k in 0 until m) {
        val u = rx[k] - mx; val v = ry[k] - my
        suu += u * u; svv += v * v; suv += u * v
        suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
    }
    val det = suu * svv - suv * suv
    if (abs(det) < 1e-9) return null
    val bu = .5 * (suuu + suvv)
    val bv = .5 * (svvv + svuu)
    val uc = (bu * svv - bv * suv) / det
    val vc = (bv * suu - bu * suv) / det
    val cx = uc + mx
    val cy = vc + my
    val r = sqrt(uc * uc + vc * vc + (suu + svv) / m)
    if (!r.isFinite() || r > 4.0 * diag || r < 3.0) return null
    var error = 0.0
    for (k in 0 until m) error += abs(hypot(rx[k] - cx, ry[k] - cy) - r)
    if (error / m / diag > .025) return null
    // Unwrap the angle along the stroke to get its direction and span.
    var previous = atan2(ry[0] - cy, rx[0] - cx)
    val start = previous
    var total = 0.0
    for (k in 1 until m) {
        val a = atan2(ry[k] - cy, rx[k] - cx)
        var d = a - previous
        while (d > PI) d -= 2 * PI
        while (d < -PI) d += 2 * PI
        total += d
        previous = a
    }
    if (abs(total) < PI / 9 || abs(total) > 1.85 * PI) return null
    val steps = (abs(total) * r / 6.0).toInt().coerceIn(12, 300)
    val xy = FloatArray((steps + 1) * 2)
    for (k in 0..steps) {
        val t = start + total * k / steps
        xy[2 * k] = (cx + r * cos(t)).toFloat()
        xy[2 * k + 1] = (cy + r * sin(t)).toFloat()
    }
    return FittedShape(ShapeKind.ARC, xy)
}

/** Every bend turns by at least 40°. */
private fun sharpCorners(xy: FloatArray): Boolean {
    for (v in 1 until xy.size / 2 - 1) {
        val ax = xy[2 * v] - xy[2 * v - 2]; val ay = xy[2 * v + 1] - xy[2 * v - 1]
        val bx = xy[2 * v + 2] - xy[2 * v]; val by = xy[2 * v + 3] - xy[2 * v + 1]
        val turn = abs(atan2(ax * by - ay * bx, ax * bx + ay * by))
        if (turn < .7f) return false
    }
    return true
}

private fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val l2 = dx * dx + dy * dy
    val t = if (l2 <= 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
    return hypot(px - (ax + dx * t), py - (ay + dy * t))
}

/** Mean distance from the samples to the path through [xy] (closed adds the last edge). */
private fun pathError(rx: FloatArray, ry: FloatArray, xy: FloatArray, closed: Boolean): Float {
    val v = xy.size / 2
    val edges = if (closed) v else v - 1
    var sum = 0f
    for (k in rx.indices) {
        var best = Float.MAX_VALUE
        for (e in 0 until edges) {
            val a = e
            val b = (e + 1) % v
            best = min(best, segmentDistance(rx[k], ry[k], xy[2 * a], xy[2 * a + 1], xy[2 * b], xy[2 * b + 1]))
        }
        sum += best
    }
    return sum / rx.size
}

/** Corners of the path (Douglas–Peucker). A closed path starts from its point farthest from the start. */
private fun simplify(rx: FloatArray, ry: FloatArray, m: Int, epsilon: Float, closed: Boolean): FloatArray? {
    val keep = BooleanArray(m)
    fun split(a: Int, b: Int) {
        var worst = -1
        var dist = epsilon
        for (k in a + 1 until b) {
            val d = segmentDistance(rx[k], ry[k], rx[a], ry[a], rx[b], ry[b])
            if (d > dist) { dist = d; worst = k }
        }
        if (worst >= 0) { keep[worst] = true; split(a, worst); split(worst, b) }
    }
    keep[0] = true
    keep[m - 1] = true
    if (closed) {
        var far = 0
        var best = 0f
        for (k in 0 until m) {
            val d = hypot(rx[k] - rx[0], ry[k] - ry[0])
            if (d > best) { best = d; far = k }
        }
        keep[far] = true
        split(0, far)
        split(far, m - 1)
    } else split(0, m - 1)
    val out = ArrayList<Float>()
    for (k in 0 until m) if (keep[k]) { out += rx[k]; out += ry[k] }
    if (closed) {
        // The start and end are one corner: use their middle, and drop it if the corner is straight.
        val last = out.size - 2
        out[0] = (out[0] + out[last]) / 2f
        out[1] = (out[1] + out[last + 1]) / 2f
        out.removeAt(last); out.removeAt(last)
        val v = out.size / 2
        if (v >= 4) {
            val px = out[2 * (v - 1)]; val py = out[2 * (v - 1) + 1]
            if (segmentDistance(out[0], out[1], px, py, out[2], out[3]) < epsilon) { out.removeAt(0); out.removeAt(0) }
        }
    }
    return if (out.size >= 4) out.toFloatArray() else null
}

/** Ellipse (or circle) through the samples, by their spread; returns the shape and its mean error. */
private fun fitEllipse(rx: FloatArray, ry: FloatArray, count: Int): Pair<FittedShape, Float>? {
    var cx = 0.0; var cy = 0.0
    for (k in 0 until count) { cx += rx[k]; cy += ry[k] }
    cx /= count; cy /= count
    var sxx = 0.0; var syy = 0.0; var sxy = 0.0
    for (k in 0 until count) {
        val dx = rx[k] - cx; val dy = ry[k] - cy
        sxx += dx * dx; syy += dy * dy; sxy += dx * dy
    }
    sxx /= count; syy /= count; sxy /= count
    val half = (sxx + syy) / 2.0
    val spread = sqrt((sxx - syy) * (sxx - syy) / 4.0 + sxy * sxy)
    val major = sqrt(2.0 * (half + spread))
    val minor = sqrt(2.0 * max(0.0, half - spread))
    if (major < 2.0 || minor < .5) return null
    val circle = minor / major > .85
    var a = major; var b = minor
    val theta = .5 * atan2(2.0 * sxy, sxx - syy)
    if (circle) {
        var r = 0.0
        for (k in 0 until count) r += hypot(rx[k] - cx, ry[k] - cy)
        a = r / count; b = a
    }
    val ct = cos(theta); val st = sin(theta)
    var error = 0.0
    for (k in 0 until count) {
        val dx = rx[k] - cx; val dy = ry[k] - cy
        val u = dx * ct + dy * st
        val v = -dx * st + dy * ct
        val t = atan2(v / b, u / a)
        error += hypot(u - a * cos(t), v - b * sin(t))
    }
    val perimeter = PI * (3 * (a + b) - sqrt((3 * a + b) * (a + 3 * b)))
    val steps = (perimeter / 6.0).toInt().coerceIn(32, 400)
    // Start where the stroke started, going the same way round.
    val sx = rx[0] - cx; val sy = ry[0] - cy
    val start = atan2((-sx * st + sy * ct) / b, (sx * ct + sy * st) / a)
    val mx = rx[count / 4] - cx; val my = ry[count / 4] - cy
    val quarter = atan2((-mx * st + my * ct) / b, (mx * ct + my * st) / a)
    var turn = quarter - start
    while (turn > PI) turn -= 2 * PI
    while (turn < -PI) turn += 2 * PI
    val direction = if (turn >= 0) 1.0 else -1.0
    val xy = FloatArray((steps + 1) * 2)
    for (k in 0..steps) {
        val t = start + direction * 2.0 * PI * k / steps
        val u = a * cos(t); val v = b * sin(t)
        xy[2 * k] = (cx + u * ct - v * st).toFloat()
        xy[2 * k + 1] = (cy + u * st + v * ct).toFloat()
    }
    return FittedShape(if (circle) ShapeKind.CIRCLE else ShapeKind.ELLIPSE, xy) to (error / count).toFloat()
}
