package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF

internal class MergedPixels(val bitmap: Bitmap, val decodeMs: Long, val drawMs: Long)

/**
 * Draw [layers] (already prepared for the merge: no folders, all visible) onto a transparent
 * full-size bitmap. Each layer is drawn once at full size, its picture decoded once, and every
 * drawing and blending step is split into row bands on the pixel threads.
 */
internal fun renderMerged(layers: List<SketchLayer>, docW: Float, docH: Float, w: Int, h: Int): MergedPixels {
    val start = System.nanoTime()
    if (layers.any { l -> l.strokes.any(Stroke::readsOtherRows) }) {
        // A selection move reads rows outside a band: draw the slow, exact way.
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        renderClippedProject(Sketch(docW, docH, layers), bitmap, 1f, null, Color.TRANSPARENT)
        return MergedPixels(bitmap, 0, (System.nanoTime() - start) / 1_000_000)
    }
    var decodeNs = 0L
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    var base: Bitmap? = null
    var child: Bitmap? = null

    fun draw(target: Bitmap, layer: SketchLayer) {
        val t0 = System.nanoTime()
        val photo = layer.image?.let { image ->
            BitmapFactory.decodeByteArray(image.png, 0, image.png.size,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
        }
        decodeNs += System.nanoTime() - t0
        try {
            val vector = layer.copy(image = null, mask = null)
            parallelRows(h) { y0, y1 ->
                val c = Canvas(target)
                c.clipRect(0, y0, w, y1)
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                if (photo != null) {
                    val image = layer.image!!
                    c.drawBitmap(photo, null, RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG))
                }
                val ink = StrokeInk()
                drawVectorLayer(c, vector, ink, 1f, 0f, 0f, isolated = target, documentWidth = w, documentHeight = h)
                if (!layer.mask.isNullOrEmpty()) applySavedMask(c, layer, ink, 1f, 0, maskCoveragePaint())
            }
        } finally {
            photo?.recycle()
        }
    }

    try {
        for (group in clipGroups(layers)) {
            if (!group.base.drawsInk()) continue
            val children = group.children.filter { it.drawsInk() }
            val b = base ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { base = it }
            draw(b, group.base)
            for (c in children) {
                val t = child ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { child = it }
                draw(t, c)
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
            }
            parallelRows(h) { y0, y1 ->
                Canvas(out).apply { clipRect(0, y0, w, y1) }.drawBitmap(b, 0f, 0f,
                    Paint().apply { alpha = layerAlpha(group.base.opacity); applyBlend(group.base.blend) })
            }
        }
    } catch (e: Throwable) {
        out.recycle()
        throw e
    } finally {
        base?.recycle()
        child?.recycle()
    }
    val total = (System.nanoTime() - start) / 1_000_000
    val decodeMs = decodeNs / 1_000_000
    return MergedPixels(out, decodeMs, total - decodeMs)
}
