package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import java.util.concurrent.Future

internal class MergedPixels(val bitmap: Bitmap, val waitMs: Long, val drawMs: Long, val workers: Int)

private val mergeLayerPool by lazy {
    java.util.concurrent.Executors.newFixedThreadPool(
        (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)) { r ->
        Thread(r, "merge-layer").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
}

/** One layer at full size: its picture, strokes and mask. */
private fun drawMergeLayer(layer: SketchLayer, w: Int, h: Int): Bitmap {
    val target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        val c = Canvas(target)
        layer.image?.let { image ->
            val photo = BitmapFactory.decodeByteArray(image.png, 0, image.png.size,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            if (photo != null) {
                c.drawBitmap(photo, null, RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()),
                    Paint(Paint.FILTER_BITMAP_FLAG))
                photo.recycle()
            }
        }
        val ink = StrokeInk()
        drawVectorLayer(c, layer.copy(image = null, mask = null), ink, 1f, 0f, 0f,
            isolated = target, documentWidth = w, documentHeight = h)
        if (!layer.mask.isNullOrEmpty()) applySavedMask(c, layer, ink, 1f, 0, maskCoveragePaint())
        return target
    } catch (e: Throwable) {
        target.recycle()
        throw e
    }
}

/**
 * Draw [layers] (already prepared for the merge: no folders, all visible) onto a transparent
 * full-size bitmap. Layers are drawn whole, several at once on worker threads (as many as memory
 * allows), and blended in order as they finish; blending is split into row bands.
 */
internal fun renderMerged(layers: List<SketchLayer>, docW: Float, docH: Float, w: Int, h: Int): MergedPixels {
    val start = System.nanoTime()
    if (layers.any { l -> l.strokes.any(Stroke::readsOtherRows) }) {
        // A selection move needs the exporter's exact replay.
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        renderClippedProject(Sketch(docW, docH, layers), bitmap, 1f, null, Color.TRANSPARENT)
        return MergedPixels(bitmap, 0, (System.nanoTime() - start) / 1_000_000, 1)
    }
    val perLayer = w.toLong() * h * 4
    val workers = ((Runtime.getRuntime().maxMemory() / 2) / perLayer).toInt()
        .coerceIn(1, (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4))
    val inked = layers.indices.filter { layers[it].drawsInk() }.toSet()
    val futures = arrayOfNulls<Future<Bitmap>>(layers.size)
    var waitNs = 0L
    var next = 0
    var live = 0
    fun fill() {
        while (live < workers + 1 && next < layers.size) {
            val i = next++
            if (i !in inked) continue
            val layer = layers[i]
            futures[i] = mergeLayerPool.submit<Bitmap> { drawMergeLayer(layer, w, h) }
            live++
        }
    }
    fun take(i: Int): Bitmap? {
        val f = futures[i] ?: return null
        futures[i] = null
        val t0 = System.nanoTime()
        val b = f.get()
        waitNs += System.nanoTime() - t0
        return b
    }
    fun drop(b: Bitmap) { b.recycle(); live--; fill() }

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        fill()
        var index = 0
        for (group in clipGroups(layers)) {
            val baseIndex = index
            index += 1 + group.children.size
            val b = take(baseIndex) ?: run {
                // No base ink: its clipped layers show nothing.
                for (k in 1..group.children.size) take(baseIndex + k)?.let { drop(it) }
                null
            } ?: continue
            for (k in 1..group.children.size) {
                val c = group.children[k - 1]
                val t = take(baseIndex + k) ?: continue
                parallelRows(h) { y0, y1 ->
                    val dest = Canvas(b).apply { clipRect(0, y0, w, y1) }
                    if (c.blend == LayerBlend.NORMAL) {
                        dest.drawBitmap(t, 0f, 0f, Paint().apply { xfermode = CLIP_BLEND; alpha = layerAlpha(c.opacity) })
                    } else {
                        Canvas(t).apply { clipRect(0, y0, w, y1) }
                            .drawBitmap(b, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
                        dest.drawBitmap(t, 0f, 0f, Paint().apply { alpha = layerAlpha(c.opacity); applyBlend(c.blend) })
                    }
                }
                drop(t)
            }
            parallelRows(h) { y0, y1 ->
                Canvas(out).apply { clipRect(0, y0, w, y1) }.drawBitmap(b, 0f, 0f,
                    Paint().apply { alpha = layerAlpha(group.base.opacity); applyBlend(group.base.blend) })
            }
            drop(b)
        }
    } catch (e: Throwable) {
        out.recycle()
        for (i in futures.indices) futures[i]?.let { f -> runCatching { f.get().recycle() } }
        throw e
    }
    val total = (System.nanoTime() - start) / 1_000_000
    return MergedPixels(out, waitNs / 1_000_000, total, workers)
}
