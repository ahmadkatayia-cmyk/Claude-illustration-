package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import java.nio.ByteBuffer

/** How much of each pixel of a w×h raster a selection covers (0..255). */
internal class ClipCoverage(val w: Int, val h: Int, private val stride: Int, private val a: ByteArray) {
    fun at(x: Int, y: Int) = a[y * stride + x].toInt() and 255
}

/** The selection drawn as an alpha mask, at [scale] and shifted by ([dx], [dy]). */
/**
 * [config] ALPHA_8 is for reading coverage. To draw as a mask (DST_IN) use ARGB_8888: an ALPHA_8 bitmap is
 * drawn as coverage of the paint's opaque color, so DST_IN would keep everything.
 */
internal fun clipBitmap(clip: SelectionMove, w: Int, h: Int, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f,
                        config: Bitmap.Config = Bitmap.Config.ALPHA_8): Bitmap? {
    if (w <= 0 || h <= 0) return null
    val path = Path()
    if (!selectionPath(path, clip, scale, dx, dy)) return null
    val b = try { Bitmap.createBitmap(w, h, config) } catch (_: OutOfMemoryError) { return null }
    Canvas(b).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // Feathered: the edge fades over the feather radius (at this scale).
        if (clip.feather > 0f) maskFilter = android.graphics.BlurMaskFilter(clip.feather * scale, android.graphics.BlurMaskFilter.Blur.NORMAL)
    })
    return b
}

internal fun clipCoverage(clip: SelectionMove, w: Int, h: Int, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f): ClipCoverage? {
    val b = clipBitmap(clip, w, h, scale, dx, dy) ?: return null
    val stride = b.rowBytes
    val out = ByteArray(stride * h)
    b.copyPixelsToBuffer(ByteBuffer.wrap(out))
    b.recycle()
    return ClipCoverage(w, h, stride, out)
}

/** [edited] where the mask covers the pixel, [original] where it does not; mixed on the edge. */
internal fun keepInside(original: Int, edited: Int, m: Int): Int {
    if (m >= 255 || original == edited) return edited
    if (m <= 0) return original
    val oa = original ushr 24
    val ea = edited ushr 24
    val a = (oa * (255 - m) + ea * m + 127) / 255
    if (a == 0) return 0
    fun ch(shift: Int): Int {
        val o = ((original shr shift) and 255) * oa
        val e = ((edited shr shift) and 255) * ea
        return ((o * (255 - m) + e * m) / 255 / a).coerceIn(0, 255)
    }
    return (a shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/**
 * Put back every pixel of [px] (w×h document pixels) outside [clip], from [original], which holds the
 * rectangle ([x0], [y0], [rw], [rh]) as it was before the edit. Pixels outside that rectangle were not touched.
 */
internal fun restoreOutside(px: IntArray, w: Int, original: IntArray, x0: Int, y0: Int, rw: Int, rh: Int, clip: SelectionMove) {
    val cover = clipCoverage(clip, rw, rh, 1f, -x0.toFloat(), -y0.toFloat())
    for (y in 0 until rh) for (x in 0 until rw) {
        val i = (y0 + y) * w + x0 + x
        val o = original[y * rw + x]
        px[i] = if (cover == null) o else keepInside(o, px[i], cover.at(x, y))
    }
}

/** Pixels of [px] that a selection does not cover are given a cost no fill reaches. */
internal fun blockOutside(cost: ByteArray, clip: SelectionMove, w: Int, h: Int) {
    val cover = clipCoverage(clip, w, h) ?: return
    val blocked = (DROP_UNREACHED - 1).toByte()
    // A soft edge fills wherever the selection reaches at all, then is blended by its coverage.
    val limit = if (clip.feather > 0f) 1 else 128
    for (y in 0 until h) for (x in 0 until w) {
        if (cover.at(x, y) < limit) cost[y * w + x] = blocked
    }
}
