package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.Canvas
import java.util.concurrent.Future

/** Threads that draw row bands of one full-size layer. Its own pool: band work never waits on itself. */
private val bandPool by lazy {
    java.util.concurrent.Executors.newFixedThreadPool(bandCount()) { r ->
        Thread(r, "layer-band").apply { priority = Thread.NORM_PRIORITY }
    }
}

private fun bandCount() = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

/**
 * A layer's photo and strokes (not its mask) drawn at full document size, split into row bands that
 * are drawn at the same time. Each band replays the layer at the same document coordinates, only
 * shifted up, so the pixels are the same as drawing it whole (the screen already draws in strips).
 * A selection move reads pixels from other rows, so such a layer is drawn whole.
 */
internal fun renderLayerFull(layer: SketchLayer, w: Int, h: Int, bands: Int = bandCount()): Bitmap {
    val target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val source = layer.copy(mask = null)
    if (bands <= 1 || h < 512 || source.strokes.any(Stroke::readsOtherRows)) {
        try {
            drawVectorLayer(Canvas(target), source, StrokeInk(), 1f, 0f, 0f, isolated = target,
                documentWidth = w, documentHeight = h)
        } catch (e: Throwable) { target.recycle(); throw e }
        return target
    }
    // Bands follow picture tiles, so each tile is decoded by one band only.
    val tile = LayerImage.TILE
    val rows = ((h + bands - 1) / bands + tile - 1) / tile * tile
    val jobs = ArrayList<Future<*>>()
    val copy = Any()
    try {
        var offset = 0
        while (offset < h) {
            val top = offset
            val count = minOf(rows, h - top)
            jobs += bandPool.submit {
                val band = Bitmap.createBitmap(w, count, Bitmap.Config.ARGB_8888)
                try {
                    drawVectorLayer(Canvas(band), source, StrokeInk(), 1f, 0f, -top.toFloat(), isolated = band,
                        documentWidth = w, documentHeight = h)
                    synchronized(copy) { Canvas(target).drawBitmap(band, 0f, top.toFloat(), null) }
                } finally { band.recycle() }
            }
            offset += count
        }
        for (job in jobs) job.get()
    } catch (e: Throwable) {
        for (job in jobs) job.cancel(false)
        for (job in jobs) runCatching { job.get() }
        target.recycle()
        throw (e as? java.util.concurrent.ExecutionException)?.cause ?: e
    }
    return target
}

/** Row height of each band [renderLayerFull] uses for a [h]-row canvas. */
internal fun bandRows(h: Int, bands: Int = bandCount()): Int {
    val tile = LayerImage.TILE
    return ((h + bands - 1) / bands + tile - 1) / tile * tile
}

/** How two same-size bitmaps differ: pixel count, largest channel difference, and pixels near band edges. */
internal class PixelDiff(val count: Int, val maxChannel: Int, val nearEdges: Int, val firstRow: Int, val lastRow: Int)

internal fun comparePixels(a: Bitmap, b: Bitmap, bandRows: Int): PixelDiff {
    val w = a.width
    val pa = IntArray(w)
    val pb = IntArray(w)
    var count = 0; var max = 0; var near = 0; var first = -1; var last = -1
    for (y in 0 until a.height) {
        a.getPixels(pa, 0, w, 0, y, w, 1)
        b.getPixels(pb, 0, w, 0, y, w, 1)
        val m = y % bandRows
        val edge = m < 4 || m >= bandRows - 4
        for (x in 0 until w) {
            val p = pa[x]; val q = pb[x]
            if (p == q) continue
            count++
            if (edge) near++
            if (first < 0) first = y
            last = y
            for (s in 0..24 step 8) {
                val d = kotlin.math.abs(((p ushr s) and 255) - ((q ushr s) and 255))
                if (d > max) max = d
            }
        }
    }
    return PixelDiff(count, max, near, first, last)
}
