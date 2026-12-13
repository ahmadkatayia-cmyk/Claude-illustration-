package com.creatiq.penprobe

import kotlin.math.sqrt

/**
 * Smudge: the brush carries paint. Each dab lays down what it carries (soft round edge, by strength)
 * and picks up some of what is under it, so colors drag and blend like a finger in wet paint.
 * Works on premultiplied ARGB pixels; the same dabs give the same result at any resolution.
 */
internal class Smudger(private val radius: Float) {
    private val size = (radius * 2).toInt().coerceAtLeast(2) + 1
    private val carry = FloatArray(size * size * 4)
    private var started = false

    /** Fill the carried paint from under the brush at (cx, cy). */
    fun pickUp(px: IntArray, w: Int, h: Int, cx: Float, cy: Float) {
        val ox = (cx - radius).toInt()
        val oy = (cy - radius).toInt()
        for (j in 0 until size) for (i in 0 until size) {
            val x = (ox + i).coerceIn(0, w - 1)
            val y = (oy + j).coerceIn(0, h - 1)
            val c = px[y * w + x]
            val k = (j * size + i) * 4
            carry[k] = (c ushr 24).toFloat(); carry[k + 1] = ((c shr 16) and 255).toFloat()
            carry[k + 2] = ((c shr 8) and 255).toFloat(); carry[k + 3] = (c and 255).toFloat()
        }
        started = true
    }

    /**
     * One dab at (cx, cy): strength 0..1 is how much of the carried paint is laid down.
     * Returns the touched area [x0, y0, x1, y1) or null.
     */
    fun dab(px: IntArray, w: Int, h: Int, cx: Float, cy: Float, strength: Float): IntArray? {
        if (!started) { pickUp(px, w, h, cx, cy); return null }
        val ox = (cx - radius).toInt()
        val oy = (cy - radius).toInt()
        val x0 = ox.coerceAtLeast(0); val y0 = oy.coerceAtLeast(0)
        val x1 = (ox + size).coerceAtMost(w); val y1 = (oy + size).coerceAtMost(h)
        if (x0 >= x1 || y0 >= y1) return null
        val r2 = radius * radius
        val s = strength.coerceIn(0f, 1f)
        // How much fresh paint the brush takes back: a strong smudge keeps more of what it carries.
        val pickup = .12f + .55f * (1f - s)
        for (y in y0 until y1) {
            val j = y - oy
            val dy = y + .5f - cy
            for (x in x0 until x1) {
                val i = x - ox
                val dx = x + .5f - cx
                val d2 = dx * dx + dy * dy
                if (d2 >= r2) continue
                val t = 1f - d2 / r2
                val f = t * t * s
                val k = (j * size + i) * 4
                val idx = y * w + x
                val c = px[idx]
                val a = (c ushr 24).toFloat(); val r = ((c shr 16) and 255).toFloat()
                val g = ((c shr 8) and 255).toFloat(); val b = (c and 255).toFloat()
                val na = a + (carry[k] - a) * f
                val nr = r + (carry[k + 1] - r) * f
                val ng = g + (carry[k + 2] - g) * f
                val nb = b + (carry[k + 3] - b) * f
                px[idx] = (na.toInt().coerceIn(0, 255) shl 24) or (nr.toInt().coerceIn(0, 255) shl 16) or
                    (ng.toInt().coerceIn(0, 255) shl 8) or nb.toInt().coerceIn(0, 255)
                val p = pickup * t
                carry[k] += (na - carry[k]) * p
                carry[k + 1] += (nr - carry[k + 1]) * p
                carry[k + 2] += (ng - carry[k + 2]) * p
                carry[k + 3] += (nb - carry[k + 3]) * p
            }
        }
        return intArrayOf(x0, y0, x1, y1)
    }
}

/** One recorded smudge dab in document pixels, to redo the stroke at full size. */
internal class SmudgeDab(val x: Float, val y: Float, val strength: Float)

/** Replay a smudge stroke on unpremultiplied full-size pixels, in place. */
internal fun replaySmudge(px: IntArray, w: Int, h: Int, radius: Float, dabs: List<SmudgeDab>, alphaLock: Boolean,
                          clip: SelectionMove? = null) {
    if (clip != null && dabs.isNotEmpty()) {
        // Only the area the dabs reach can change: keep a copy of it, smudge, then put back what is outside.
        val reach = radius + 3f
        val x0 = (dabs.minOf { it.x } - reach).toInt().coerceIn(0, w)
        val y0 = (dabs.minOf { it.y } - reach).toInt().coerceIn(0, h)
        val x1 = (dabs.maxOf { it.x } + reach).toInt().coerceIn(0, w)
        val y1 = (dabs.maxOf { it.y } + reach).toInt().coerceIn(0, h)
        if (x1 <= x0 || y1 <= y0) return
        val rw = x1 - x0; val rh = y1 - y0
        val original = IntArray(rw * rh)
        for (y in 0 until rh) System.arraycopy(px, (y0 + y) * w + x0, original, y * rw, rw)
        replaySmudge(px, w, h, radius, dabs, alphaLock)
        restoreOutside(px, w, original, x0, y0, rw, rh, clip)
        return
    }
    val keep = if (alphaLock) ByteArray(px.size) { (px[it] ushr 24).toByte() } else null
    premultiplyPixels(px)
    val smudger = Smudger(radius)
    for (d in dabs) smudger.dab(px, w, h, d.x, d.y, d.strength)
    unpremultiplyPixels(px)
    if (keep != null) for (i in px.indices) {
        val a = keep[i].toInt() and 255
        px[i] = if (a == 0) 0 else (px[i] and 0xffffff) or (a shl 24)
    }
}

/** Dab spacing for a smudge brush of [radius]: close enough that the paint drags smoothly. */
internal fun smudgeSpacing(radius: Float) = (radius * .18f).coerceAtLeast(1f)

internal fun distance(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
