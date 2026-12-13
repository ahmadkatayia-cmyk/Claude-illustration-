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

/** Number of pixels that differ between two same-size bitmaps (for the render check). */
internal fun differentPixels(a: Bitmap, b: Bitmap): Int {
    val w = a.width
    val pa = IntArray(w)
    val pb = IntArray(w)
    var diff = 0
    for (y in 0 until a.height) {
        a.getPixels(pa, 0, w, 0, y, w, 1)
        b.getPixels(pb, 0, w, 0, y, w, 1)
        for (x in 0 until w) if (pa[x] != pb[x]) diff++
    }
    return diff
}
