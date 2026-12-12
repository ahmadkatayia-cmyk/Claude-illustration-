package com.creatiq.penprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.InputType
import android.provider.OpenableColumns
import android.os.Build
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.InputFilter
import android.text.TextUtils
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.EOFException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** PNG/thumbnail replay uses the same stack rules as the editor.
 *  Strips suffice unless an operation has to read pixels from another row. */
internal fun renderClippedProject(sketch: Sketch, bitmap: Bitmap, scale: Float, profile: PngRenderProfile?,
                                  background: Int = Color.WHITE, rowOffset: Int = 0) {
    val out = Canvas(bitmap)
    if (background != Color.TRANSPARENT) out.drawColor(background)
    val ink = StrokeInk()
    val over = Paint()
    val atop = Paint().apply { xfermode = CLIP_BLEND }
    val blended = Paint()
    val toBase = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    val coveragePaint by lazy(LazyThreadSafetyMode.NONE) { maskCoveragePaint() }
    val w = bitmap.width
    val h = bitmap.height
    val from = Rect()
    val to = Rect()
    val stripRows = minOf(256, h)
    var smallBase: Bitmap? = null
    var smallChild: Bitmap? = null
    var fullBase: Bitmap? = null
    var fullChild: Bitmap? = null

    fun replay(surface: Bitmap, layer: SketchLayer, offset: Int, count: Int) {
        surface.eraseColor(Color.TRANSPARENT)
        val c = Canvas(surface)
        c.clipRect(0, 0, w, count)
        // [bitmap] may be a band of the picture starting [rowOffset] rows down.
        drawVectorLayer(c, layer, ink, scale, 0f, -(offset + rowOffset).toFloat(), surface, profile = profile)
        if (!layer.mask.isNullOrEmpty()) applySavedMask(c, layer, ink, scale, offset + rowOffset, coveragePaint, profile)
    }

    // A folder with its own opacity or blend mode is merged in its own layer, then applied.
    val folderPaint = Paint()
    var folder: LayerGroup? = null
    var folderSave = -1
    try {
        for (group in clipGroups(sketch.layers)) {
            val owner = group.base.group?.takeIf { it.isolated && it.visible }
            if (owner?.id != folder?.id) {
                if (folderSave >= 0) out.restoreToCount(folderSave)
                folderSave = -1
                folder = owner
                if (owner != null) {
                    folderPaint.alpha = layerAlpha(owner.opacity)
                    folderPaint.applyBlend(owner.blend ?: LayerBlend.NORMAL)
                    folderSave = out.saveLayer(null, folderPaint)
                }
            }
            if (!group.base.drawsInk()) continue
            val children = group.children.filter { it.drawsInk() }
            val groupStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            try {
                val baseMoves = group.base.strokes.any(Stroke::readsOtherRows)
                val childMoves = children.any { l -> l.strokes.any(Stroke::readsOtherRows) }
                over.alpha = layerAlpha(group.base.opacity)
                over.applyBlend(group.base.blend)
                /** Draw a clipped layer: Normal uses SRC_ATOP; other modes are cut to the base, then blended. */
                fun clipOnto(dest: Canvas, baseBitmap: Bitmap, child: SketchLayer, layer: Bitmap, src: Rect?, dst: Rect?) {
                    if (child.blend == LayerBlend.NORMAL) {
                        atop.alpha = layerAlpha(child.opacity)
                        tracePngBlend(profile) {
                            if (src == null) dest.drawBitmap(layer, 0f, 0f, atop) else dest.drawBitmap(layer, src, dst!!, atop)
                        }
                        return
                    }
                    val cut = Canvas(layer)
                    if (src == null) cut.drawBitmap(baseBitmap, 0f, 0f, toBase) else cut.drawBitmap(baseBitmap, dst, src, toBase)
                    blended.alpha = layerAlpha(child.opacity)
                    blended.applyBlend(child.blend)
                    tracePngBlend(profile) {
                        if (src == null) dest.drawBitmap(layer, 0f, 0f, blended) else dest.drawBitmap(layer, src, dst!!, blended)
                    }
                }
                if (baseMoves || childMoves) {
                    if (childMoves && w.toLong() * h > 8_388_608L) throw ExportSizeException()
                    val base = fullBase ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fullBase = it }
                    replay(base, group.base, 0, h)
                    val dest = Canvas(base)
                    for (child in children) {
                        if (child.strokes.any(Stroke::readsOtherRows)) {
                            val layer = fullChild ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fullChild = it }
                            replay(layer, child, 0, h)
                            clipOnto(dest, base, child, layer, null, null)
                        } else {
                            val layer = smallChild ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallChild = it }
                            for (y in 0 until h step stripRows) {
                                val rows = minOf(stripRows, h - y)
                                replay(layer, child, y, rows)
                                from.set(0, 0, w, rows); to.set(0, y, w, y + rows)
                                clipOnto(dest, base, child, layer, from, to)
                            }
                        }
                    }
                    tracePngBlend(profile) { out.drawBitmap(base, 0f, 0f, over) }
                    continue
                }
                val base = smallBase ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallBase = it }
                for (y in 0 until h step stripRows) {
                    val rows = minOf(stripRows, h - y)
                    replay(base, group.base, y, rows)
                    if (children.isNotEmpty()) {
                        val temp = smallChild ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallChild = it }
                        val dest = Canvas(base)
                        for (child in children) {
                            replay(temp, child, y, rows)
                            clipOnto(dest, base, child, temp, null, null)
                        }
                    }
                    from.set(0, 0, w, rows); to.set(0, y, w, y + rows)
                    tracePngBlend(profile) { out.drawBitmap(base, from, to, over) }
                }
            } finally {
                if (profile != null) profile.group(group.base.name, children.size,
                    SystemClock.elapsedRealtimeNanos() - groupStart)
            }
        }
        if (folderSave >= 0) out.restoreToCount(folderSave)
    } finally {
        smallBase?.recycle(); smallChild?.recycle()
        fullBase?.recycle(); fullChild?.recycle()
    }
}

/**
 * The whole picture in horizontal bands drawn at the same time on the pixel threads (each band
 * its own strips), when no stroke needs rows outside its band. Bands start on 256-row lines, so a
 * tiled picture's tiles are each decoded once. Returns false when it can't (the caller draws
 * the usual way).
 */
internal fun renderProjectInBands(sketch: Sketch, bitmap: Bitmap, scale: Float): Boolean {
    val w = bitmap.width
    val h = bitmap.height
    if (h < 512 || sketch.layers.any { l -> l.strokes.any(Stroke::readsOtherRows) }) return false
    val workers = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 7)
    if (workers < 2) return false
    val bandRows = (((h + workers - 1) / workers + 255) / 256 * 256).coerceAtLeast(256)
    val bands = (h + bandRows - 1) / bandRows
    val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
    parallelTasks(bands) { b ->
        val y0 = b * bandRows
        val rows = minOf(bandRows, h - y0)
        if (rows <= 0 || failure.get() != null) return@parallelTasks
        try {
            val band = Bitmap.createBitmap(w, rows, Bitmap.Config.ARGB_8888)
            try {
                renderClippedProject(sketch, band, scale, null, Color.WHITE, rowOffset = y0)
                Canvas(bitmap).drawBitmap(band, 0f, y0.toFloat(), null)
            } finally { band.recycle() }
        } catch (t: Throwable) { failure.compareAndSet(null, t) }
    }
    failure.get()?.let { throw it }
    return true
}

internal fun renderFlattened(sketch: Sketch, bitmap: Bitmap, scale: Float, maxStripRows: Int = 256,
                            profile: PngRenderProfile? = null) {
    if (sketch.layers.any { it.clipped || it.blend != LayerBlend.NORMAL || it.group?.isolated == true }) {
        renderClippedProject(sketch, bitmap, scale, profile)
        return
    }
    val destination = Canvas(bitmap)
    destination.drawColor(Color.WHITE)
    val brush = StrokeInk()
    val layers = sketch.layers.filter { it.shown && it.opacity > 0 }
    fun needsLayerBuffer(layer: SketchLayer) =
        layer.opacity < 100 || !layer.mask.isNullOrEmpty() || layer.strokes.any { it.erase || it.alphaLocked || it.retainSelection || it.color ushr 24 < 255 }
    val needScratch = layers.any { layer -> layer.strokes.none(Stroke::readsOtherRows) && needsLayerBuffer(layer) }
    val width = bitmap.width
    val height = bitmap.height
    val stripHeight = minOf(height, maxStripRows)
    val strip = if (needScratch) Bitmap.createBitmap(width, stripHeight, Bitmap.Config.ARGB_8888) else null
    val stripCanvas = strip?.let(::Canvas)
    val src = Rect()
    val dst = Rect()
    var moveBuffer: Bitmap? = null
    val layerPaint = Paint()
    val coveragePaint by lazy(LazyThreadSafetyMode.NONE) { maskCoveragePaint() }
    try {
        for (layer in layers) {
            val groupStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            try {
                layerPaint.alpha = layerAlpha(layer.opacity)
                if (layer.strokes.any(Stroke::readsOtherRows)) {
                    val moved = moveBuffer ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        .also { moveBuffer = it }
                    moved.eraseColor(Color.TRANSPARENT)
                    val moveCanvas = Canvas(moved)
                    drawVectorLayer(moveCanvas, layer, brush, scale, 0f, 0f, moved, profile = profile)
                    if (!layer.mask.isNullOrEmpty()) applySavedMask(moveCanvas, layer, brush, scale, 0, coveragePaint, profile)
                    tracePngBlend(profile) { destination.drawBitmap(moved, 0f, 0f, layerPaint) }
                    continue
                }
                if (strip == null || stripCanvas == null || !needsLayerBuffer(layer)) {
                    drawVectorLayer(destination, layer, brush, scale, 0f, 0f, profile = profile)
                    continue
                }
                for (y in 0 until height step stripHeight) {
                    val h = minOf(stripHeight, height - y)
                    strip.eraseColor(Color.TRANSPARENT)
                    stripCanvas.save()
                    stripCanvas.clipRect(0, 0, width, h)
                    drawVectorLayer(stripCanvas, layer, brush, scale, 0f, -y.toFloat(), profile = profile)
                    if (!layer.mask.isNullOrEmpty()) applySavedMask(stripCanvas, layer, brush, scale, y, coveragePaint, profile)
                    stripCanvas.restore()
                    src.set(0, 0, width, h)
                    dst.set(0, y, width, y + h)
                    tracePngBlend(profile) { destination.drawBitmap(strip, src, dst, layerPaint) }
                }
            } finally {
                if (profile != null) profile.group(layer.name, 0,
                    SystemClock.elapsedRealtimeNanos() - groupStart)
            }
        }
    } finally {
        strip?.recycle()
        moveBuffer?.recycle()
    }
}

internal fun writePng(sketch: Sketch, out: OutputStream, onEncoding: () -> Unit): PngPreparation {
    val (w, h) = exportDimensions(sketch.width, sketch.height)
    val profile = PngRenderProfile()
    val start = SystemClock.elapsedRealtimeNanos()
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        if (!renderProjectInBands(sketch, bitmap, 1f)) renderFlattened(sketch, bitmap, 1f, profile = profile)
        val renderNs = SystemClock.elapsedRealtimeNanos() - start
        onEncoding()
        val encodedStart = SystemClock.elapsedRealtimeNanos()
        // The parallel encoder: several times faster than Bitmap.compress on one core.
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        out.write(fastPng(px, w, h))
        out.flush()
        val encodeNs = SystemClock.elapsedRealtimeNanos() - encodedStart
        return PngPreparation(w, h, sketch.layers.size, renderNs, encodeNs, profile.report(renderNs))
    } finally {
        bitmap.recycle()
    }
}

internal fun layerPanelPreview(width: Float, height: Float, layer: SketchLayer,
                              cancelled: () -> Boolean): Bitmap {
    val scale = 50f / maxOf(width, height)
    val bitmap = Bitmap.createBitmap(ceil(width * scale).toInt().coerceIn(1, 50),
        ceil(height * scale).toInt().coerceIn(1, 50), Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        val brush = StrokeInk()
        drawVectorLayer(canvas, layer, brush, scale, 0f, 0f, bitmap, shouldCancel = cancelled)
        if (!layer.mask.isNullOrEmpty()) applySavedMask(canvas, layer, brush, scale, 0, maskCoveragePaint())
        return bitmap
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
}

/** Gallery cards are about 450 px wide on a phone; previews are drawn to fit that sharply. */
internal const val PREVIEW_SIDE = 480

internal fun renderPreview(sketch: Sketch): Bitmap {
    val side = PREVIEW_SIDE.toFloat()
    val scale = minOf(side / sketch.width, side / sketch.height)
    val preview = Bitmap.createBitmap(
        ceil(sketch.width * scale).toInt().coerceIn(1, PREVIEW_SIDE),
        ceil(sketch.height * scale).toInt().coerceIn(1, PREVIEW_SIDE),
        Bitmap.Config.ARGB_8888
    )
    renderFlattened(sketch, preview, scale)
    return preview
}

