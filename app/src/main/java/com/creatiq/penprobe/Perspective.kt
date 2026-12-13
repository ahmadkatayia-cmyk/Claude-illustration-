package com.creatiq.penprobe

import kotlin.math.abs

/**
 * Distort: the selection's rectangle mapped onto any convex four-corner shape (TL, TR, BR, BL),
 * as a 3×3 projective matrix (row-major): x' = (a x + b y + c) / (g x + h y + 1).
 */
internal fun rectToQuad(l: Float, t: Float, r: Float, b: Float, q: List<Float>): DoubleArray? {
    if (q.size != 8 || r <= l || b <= t) return null
    val x0 = q[0].toDouble(); val y0 = q[1].toDouble(); val x1 = q[2].toDouble(); val y1 = q[3].toDouble()
    val x2 = q[4].toDouble(); val y2 = q[5].toDouble(); val x3 = q[6].toDouble(); val y3 = q[7].toDouble()
    // Unit square (0,0) (1,0) (1,1) (0,1) onto the four corners.
    val sx = x0 - x1 + x2 - x3
    val sy = y0 - y1 + y2 - y3
    val a: Double; val bb: Double; val d: Double; val e: Double; val g: Double; val h: Double
    if (abs(sx) < 1e-9 && abs(sy) < 1e-9) {
        a = x1 - x0; bb = x3 - x0; d = y1 - y0; e = y3 - y0; g = 0.0; h = 0.0
    } else {
        val dx1 = x1 - x2; val dx2 = x3 - x2; val dy1 = y1 - y2; val dy2 = y3 - y2
        val det = dx1 * dy2 - dx2 * dy1
        if (abs(det) < 1e-12) return null
        g = (sx * dy2 - dx2 * sy) / det
        h = (dx1 * sy - sx * dy1) / det
        a = x1 - x0 + g * x1; bb = x3 - x0 + h * x3
        d = y1 - y0 + g * y1; e = y3 - y0 + h * y3
    }
    val w = (r - l).toDouble(); val hh = (b - t).toDouble()
    // Then the rectangle onto the unit square: u = (x - l) / w, v = (y - t) / h.
    return doubleArrayOf(
        a / w, bb / hh, x0 - a * l / w - bb * t / hh,
        d / w, e / hh, y0 - d * l / w - e * t / hh,
        g / w, h / hh, 1.0 - g * l / w - h * t / hh)
}

internal fun invert3(m: DoubleArray): DoubleArray? {
    val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
    if (abs(det) < 1e-18) return null
    val k = 1.0 / det
    return doubleArrayOf(
        (m[4] * m[8] - m[5] * m[7]) * k, (m[2] * m[7] - m[1] * m[8]) * k, (m[1] * m[5] - m[2] * m[4]) * k,
        (m[5] * m[6] - m[3] * m[8]) * k, (m[0] * m[8] - m[2] * m[6]) * k, (m[2] * m[3] - m[0] * m[5]) * k,
        (m[3] * m[7] - m[4] * m[6]) * k, (m[1] * m[6] - m[0] * m[7]) * k, (m[0] * m[4] - m[1] * m[3]) * k)
}

/** Maps (x, y); null when the point falls behind the horizon. */
internal fun project(m: DoubleArray, x: Float, y: Float): Pair<Float, Float>? {
    val w = m[6] * x + m[7] * y + m[8]
    if (abs(w) < 1e-12) return null
    return ((m[0] * x + m[1] * y + m[2]) / w).toFloat() to ((m[3] * x + m[4] * y + m[5]) / w).toFloat()
}

/** Four corners that make a convex shape (either winding), not too thin. */
internal fun convexQuad(q: List<Float>): Boolean {
    if (q.size != 8 || q.any { !it.isFinite() }) return false
    var sign = 0
    for (i in 0 until 4) {
        val ax = q[2 * i]; val ay = q[2 * i + 1]
        val bx = q[2 * ((i + 1) % 4)]; val by = q[2 * ((i + 1) % 4) + 1]
        val cx = q[2 * ((i + 2) % 4)]; val cy = q[2 * ((i + 2) % 4) + 1]
        val cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
        if (abs(cross) < 1f) return false
        val s = if (cross > 0) 1 else -1
        if (sign == 0) sign = s else if (s != sign) return false
    }
    return true
}
