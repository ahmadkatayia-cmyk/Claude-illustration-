package com.creatiq.penprobe

import kotlin.math.sqrt

/**
 * Smudge: the brush carries paint. Each dab lays down what it carries (soft round edge, by strength)
 * and picks up some of what is under it, so colors drag and blend like a finger in wet paint.
 * Works on premultiplied ARGB pixels; the same dabs give the same result at any resolution.
 */
internal class Smudger(private val radius: Float, shape: SmudgeShape? = null) {
    private val size = (radius * 2).toInt().coerceAtLeast(2) + 1
    private val carry = FloatArray(size * size * 4)
    private var started = false
    /**
     * How much each pixel of the dab takes part (0..1), offset by the dab's fraction of a pixel ignored:
     * the brush's own stamp when it has one, else a soft round falloff.
     */
    private val weight = FloatArray(size * size).also { wt ->
        for (j in 0 until size) for (i in 0 until size) {
            val dx = i + .5f - size / 2f
            val dy = j + .5f - size / 2f
            val d2 = (dx * dx + dy * dy) / (radius * radius)
            wt[j * size + i] = when {
                d2 >= 1f -> 0f
                shape != null -> shape.at((i + .5f) / size, (j + .5f) / size)
                else -> (1f - d2).let { it * it }
            }
        }
    }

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
        val s = strength.coerceIn(0f, 1f)
        // How much fresh paint the brush takes back: a strong smudge keeps more of what it carries.
        val pickup = .12f + .55f * (1f - s)
        for (y in y0 until y1) {
            val j = y - oy
            for (x in x0 until x1) {
                val i = x - ox
                val t = weight[j * size + i]
                if (t <= 0f) continue
                val f = t * s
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

/** A brush stamp as coverage 0..1 on a square grid, sampled by position (0..1, 0..1). */
internal class SmudgeShape(val side: Int, val cover: FloatArray) {
    fun at(u: Float, v: Float): Float {
        val x = (u * side).toInt().coerceIn(0, side - 1)
        val y = (v * side).toInt().coerceIn(0, side - 1)
        return cover[y * side + x]
    }

    companion object {
        /** From ARGB pixels of a stamp (its alpha is the coverage). */
        fun of(side: Int, argb: IntArray) = SmudgeShape(side, FloatArray(side * side) { (argb[it] ushr 24) / 255f })
    }
}

/** Replay a smudge stroke on unpremultiplied full-size pixels, in place. */
internal fun replaySmudge(px: IntArray, w: Int, h: Int, radius: Float, dabs: List<SmudgeDab>, alphaLock: Boolean,
                          clip: SelectionMove? = null, shape: SmudgeShape? = null, native: Boolean = NativeEngine.enabled) {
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
        replaySmudge(px, w, h, radius, dabs, alphaLock, shape = shape, native = native)
        restoreOutside(px, w, original, x0, y0, rw, rh, clip)
        return
    }
    // The C++ engine (Creatiq GL builds) gives the same pixels, faster.
    if (native && dabs.isNotEmpty() && NativeEngine.replaySmudge(px, w, h, radius, FloatArray(dabs.size * 3) { i ->
            val d = dabs[i / 3]; when (i % 3) { 0 -> d.x; 1 -> d.y; else -> d.strength } },
            shape?.cover, shape?.side ?: 0, alphaLock)) return
    if (dabs.isEmpty()) return
    // Only the area the dabs can read or write is converted (premultiplied and back): the rest of the
    // canvas is left exactly as it was.
    val (x0, y0, x1, y1) = smudgeArea(dabs, radius, w, h) ?: return
    val rw = x1 - x0
    val keep = if (alphaLock) ByteArray(rw * (y1 - y0)) { i -> (px[(y0 + i / rw) * w + x0 + i % rw] ushr 24).toByte() } else null
    for (y in y0 until y1) premultiplyRange(px, y * w + x0, rw)
    val smudger = Smudger(radius, shape)
    for (d in dabs) smudger.dab(px, w, h, d.x, d.y, d.strength)
    for (y in y0 until y1) unpremultiplyRange(px, y * w + x0, rw)
    if (keep != null) for (y in y0 until y1) for (x in x0 until x1) {
        val a = keep[(y - y0) * rw + x - x0].toInt() and 255
        val i = y * w + x
        px[i] = if (a == 0) 0 else (px[i] and 0xffffff) or (a shl 24)
    }
}

/** Every pixel a smudge stroke can read or change: the dabs' reach (a dab spans up to radius + 2). */
internal fun smudgeArea(dabs: List<SmudgeDab>, radius: Float, w: Int, h: Int): IntArray? {
    val reach = radius + 3f
    val x0 = (dabs.minOf { it.x } - reach).toInt().coerceIn(0, w)
    val y0 = (dabs.minOf { it.y } - reach).toInt().coerceIn(0, h)
    val x1 = (dabs.maxOf { it.x } + reach + 1f).toInt().coerceIn(0, w)
    val y1 = (dabs.maxOf { it.y } + reach + 1f).toInt().coerceIn(0, h)
    return if (x1 > x0 && y1 > y0) intArrayOf(x0, y0, x1, y1) else null
}

private fun premultiplyRange(px: IntArray, from: Int, count: Int) {
    for (i in from until from + count) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        px[i] = if (a == 0) 0 else (a shl 24) or ((((c shr 16) and 255) * a + 127) / 255 shl 16) or
            ((((c shr 8) and 255) * a + 127) / 255 shl 8) or (((c and 255) * a + 127) / 255)
    }
}

private fun unpremultiplyRange(px: IntArray, from: Int, count: Int) {
    for (i in from until from + count) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        if (a == 0) { px[i] = 0; continue }
        val r = ((((c shr 16) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val g = ((((c shr 8) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val b = (((c and 255) * 255 + a / 2) / a).coerceAtMost(255)
        px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Dab spacing for a smudge brush of [radius]: close enough that the paint drags smoothly. */
internal fun smudgeSpacing(radius: Float) = (radius * .18f).coerceAtLeast(1f)

internal fun distance(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
