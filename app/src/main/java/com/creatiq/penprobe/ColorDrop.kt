package com.creatiq.penprobe

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** Cost value for pixels a fill can never reach. Real costs are 0..254. */
internal const val DROP_UNREACHED = 255

/** Percent shown to the artist → highest cost that is filled. 100% stops short of flooding everything. */
internal fun dropLevel(percent: Int): Int = percent.coerceIn(0, 100) * 250 / 100

/**
 * ColorDrop threshold map. For every pixel, the smallest threshold (0..254) at which a fill started at
 * (sx, sy) reaches it: the largest color difference from the seed met along the easiest path there.
 * Computed once per drop, so moving the threshold only compares this map with a number (on the GPU).
 * Buckets are processed in order, so a pixel's first cost is final and it is visited exactly once.
 */
internal fun colorDropCosts(px: IntArray, w: Int, h: Int, sx: Int, sy: Int, cancelled: () -> Boolean = { false }): ByteArray? {
    val n = w * h
    val cost = ByteArray(n) // 0 = not visited yet, otherwise cost + 1
    val seed = px[sy * w + sx]
    val sa = seed ushr 24
    val sr = (((seed shr 16) and 255) * sa + 127) / 255
    val sg = (((seed shr 8) and 255) * sa + 127) / 255
    val sb = ((seed and 255) * sa + 127) / 255
    val buckets = arrayOfNulls<IntArray>(255)
    val sizes = IntArray(255)
    fun push(index: Int, bucket: Int) {
        var list = buckets[bucket]
        if (list == null) { list = IntArray(1024); buckets[bucket] = list }
        else if (sizes[bucket] == list.size) { list = list.copyOf(list.size * 2); buckets[bucket] = list }
        list[sizes[bucket]++] = index
    }
    fun visit(q: Int, from: Int) {
        if (cost[q].toInt() != 0) return
        val p = px[q]
        val a = p ushr 24
        val r = (((p shr 16) and 255) * a + 127) / 255
        val g = (((p shr 8) and 255) * a + 127) / 255
        val b = ((p and 255) * a + 127) / 255
        var d = kotlin.math.abs(a - sa)
        d = maxOf(d, kotlin.math.abs(r - sr), kotlin.math.abs(g - sg), kotlin.math.abs(b - sb))
        val c = minOf(maxOf(from, d), 254)
        cost[q] = (c + 1).toByte()
        push(q, c)
    }
    val start = sy * w + sx
    cost[start] = 1
    push(start, 0)
    var work = 0
    for (bucket in 0 until 255) {
        while (sizes[bucket] > 0) {
            val p = buckets[bucket]!![--sizes[bucket]]
            val x = p % w
            if (x > 0) visit(p - 1, bucket)
            if (x < w - 1) visit(p + 1, bucket)
            if (p >= w) visit(p - w, bucket)
            if (p < n - w) visit(p + w, bucket)
            if (++work and 0xfffff == 0 && cancelled()) return null
        }
        buckets[bucket] = null
    }
    for (i in 0 until n) {
        val v = cost[i].toInt() and 255
        cost[i] = (if (v == 0) DROP_UNREACHED else v - 1).toByte()
    }
    return cost
}

/** The threshold map as an alpha-only bitmap (alpha = cost) for the live GPU preview. */
internal fun dropPreviewBitmap(cost: ByteArray, w: Int, h: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
    if (bitmap.rowBytes == w) bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(cost))
    else {
        val padded = ByteArray(bitmap.rowBytes * h)
        for (y in 0 until h) System.arraycopy(cost, y * w, padded, y * bitmap.rowBytes, w)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(padded))
    }
    return bitmap
}

private fun srcOver(src: Int, dst: Int): Int {
    val sa = src ushr 24
    if (sa == 255) return src
    if (sa == 0) return dst
    val da = dst ushr 24
    val outA = sa + da * (255 - sa) / 255
    if (outA == 0) return 0
    fun ch(shift: Int): Int {
        val s = (src shr shift) and 255
        val d = (dst shr shift) and 255
        return ((s * sa + d * da * (255 - sa) / 255) / outA).coerceIn(0, 255)
    }
    return (outA shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/**
 * Paint [color] into [px] wherever the cost is within [level]. One extra pixel around the area is
 * filled behind the existing pixels, so no light seam is left under anti-aliased line edges.
 * With alpha lock, only pixels that already have paint change color.
 */
internal fun applyColorDrop(px: IntArray, cost: ByteArray, w: Int, h: Int, level: Int, color: Int, alphaLock: Boolean) {
    fun inside(i: Int) = (cost[i].toInt() and 255) <= level
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            val i = row + x
            val old = px[i]
            if (inside(i)) {
                px[i] = if (alphaLock) {
                    val a = old ushr 24
                    if (a == 0) old else (srcOver(color, old) and 0xffffff) or (a shl 24)
                } else srcOver(color, old)
            } else if (!alphaLock) {
                var edge = false
                for (dy in -1..1) {
                    val yy = y + dy
                    if (yy < 0 || yy >= h) continue
                    for (dx in -1..1) {
                        val xx = x + dx
                        if (xx < 0 || xx >= w || (dx == 0 && dy == 0)) continue
                        if (inside(yy * w + xx)) { edge = true; break }
                    }
                    if (edge) break
                }
                if (edge) px[i] = srcOver(old, color)
            }
        }
    }
}
