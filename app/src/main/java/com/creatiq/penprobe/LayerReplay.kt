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
import android.graphics.BlurMaskFilter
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

internal fun outlinePath(path: Path, points: List<SelectionPoint>, scale: Float = 1f,
                        dx: Float = 0f, dy: Float = 0f, closed: Boolean = true) {
    path.rewind()
    path.fillType = Path.FillType.EVEN_ODD
    for (i in points.indices) {
        val p = points[i]
        val x = p.x * scale + dx
        val y = p.y * scale + dy
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (closed && points.isNotEmpty()) path.close()
}

internal fun selectionPath(path: Path, move: SelectionMove, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f): Boolean {
    if (move.parts.isEmpty()) {
        if (move.isLasso) outlinePath(path, move.outline, scale, dx, dy)
        else {
            path.rewind()
            path.addRect(move.left * scale + dx, move.top * scale + dy,
                move.right * scale + dx, move.bottom * scale + dy, Path.Direction.CW)
        }
        return true
    }
    path.rewind()
    val operand = Path()
    for (part in move.parts) {
        selectionPath(operand, part.shape)
        if (!path.op(operand, if (part.subtract) Path.Op.DIFFERENCE else Path.Op.UNION)) return false
    }
    // Defensive clamp for a decoded selection. Never modify pixels beyond the stored source bounds.
    operand.rewind()
    operand.addRect(move.left.toFloat(), move.top.toFloat(), move.right.toFloat(), move.bottom.toFloat(), Path.Direction.CW)
    if (!path.op(operand, Path.Op.INTERSECT)) return false
    if (scale != 1f || dx != 0f || dy != 0f) path.transform(Matrix().apply {
        setScale(scale, scale)
        postTranslate(dx, dy)
    })
    return true
}

internal fun applySelectionTransform(canvas: Canvas, m: SelectionMove, scale: Float, dx: Float, dy: Float) {
    distortMatrix(m, scale)?.let { canvas.translate(dx, dy); canvas.concat(it); return }
    val pivotX = m.centerX * scale
    val pivotY = m.centerY * scale
    canvas.translate(dx, dy)
    canvas.rotate(m.degrees, pivotX, pivotY)
    canvas.scale(m.scaleX, m.scaleY, pivotX, pivotY)
}

/** Distort: the source rectangle onto the corners, at [scale] (null for an ordinary transform). */
internal fun distortMatrix(m: SelectionMove, scale: Float): Matrix? {
    val q = m.corners ?: return null
    val src = floatArrayOf(m.left * scale, m.top * scale, m.right * scale, m.top * scale,
        m.right * scale, m.bottom * scale, m.left * scale, m.bottom * scale)
    val dst = FloatArray(8) { q[it] * scale }
    return Matrix().takeIf { it.setPolyToPoly(src, 0, dst, 0, 4) }
}

/** A bounded cropped copy handles pixels that rotate or scale across source rows. */
internal fun transformLayerPixels(bitmap: Bitmap, canvas: Canvas, area: SelectionMove,
                                 raster: SelectionMove, scale: Float, originX: Int, originY: Int) {
    val cut = Path()
    if (area.hasPath) {
        if (!selectionPath(cut, area, scale) || cut.isEmpty) return
    }
    else cut.addRect(raster.left.toFloat(), raster.top.toFloat(), raster.right.toFloat(),
        raster.bottom.toFloat(), Path.Direction.CW)
    val crop = Bitmap.createBitmap(raster.width, raster.height, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    try {
        val cropped = Canvas(crop)
        cropped.translate(-raster.left.toFloat(), -raster.top.toFloat())
        cropped.clipPath(cut)
        cropped.drawBitmap(bitmap, null,
            Rect(originX, originY, originX + bitmap.width, originY + bitmap.height), null)
        canvas.save()
        if (canvas.clipPath(cut)) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
        canvas.save()
        applySelectionTransform(canvas, area, scale, raster.dx.toFloat(), raster.dy.toFloat())
        canvas.drawBitmap(crop, null, Rect(raster.left, raster.top, raster.right, raster.bottom), paint)
        canvas.restore()
    } finally {
        crop.recycle()
    }
}

/** Cut and paste in overlapping-safe blocks. Only a 64-row temporary is needed. */
internal fun moveLayerPixels(bitmap: Bitmap, canvas: Canvas, area: SelectionMove, scale: Float,
                            region: ReplayRegion?, documentWidth: Int, documentHeight: Int) {
    val originX = region?.left ?: 0
    val originY = region?.top ?: 0
    val m = area.raster(scale, documentWidth, documentHeight)
    if (area.transformed) {
        transformLayerPixels(bitmap, canvas, area, m, scale, originX, originY)
        return
    }
    if (!m.moved) return
    val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    val source = Rect(m.left, m.top, m.right, m.bottom)
    val cut = if (area.hasPath) {
        val shape = Path()
        if (!selectionPath(shape, area, scale) || shape.isEmpty) return
        shape
    } else null
    val scratch = Bitmap.createBitmap(m.width, minOf(64, m.height), Bitmap.Config.ARGB_8888)
    val temporary = Canvas(scratch)
    val paste = cut?.let { Path(it).apply { offset(m.dx.toFloat(), m.dy.toFloat()) } }
    val read = Rect()
    val block = Rect()
    val write = Rect()
    try {
        var processed = 0
        while (processed < m.height) {
            val count = minOf(scratch.height, m.height - processed)
            val y = m.blockTop(processed, count)
            read.set(m.left, y, m.right, y + count)
            block.set(0, 0, m.width, count)
            write.set(read)
            write.offset(m.dx, m.dy)
            read.offset(-originX, -originY)
            temporary.drawBitmap(bitmap, read, block, replace)
            // Pixels under the destination that were inside the cut must be transparent.
            canvas.save()
            if (canvas.clipRect(write)) {
                if (paste != null) canvas.clipPath(paste)
                canvas.save()
                if (if (cut == null) canvas.clipRect(source) else canvas.clipPath(cut)) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                }
                canvas.restore()
                canvas.drawBitmap(scratch, block, write, null)
            }
            canvas.restore()
            processed += count
        }
        val dest = Rect(source).apply { offset(m.dx, m.dy) }
        canvas.save()
        val cleared = if (cut != null && paste != null) canvas.clipPath(cut) && canvas.clipOutPath(paste)
            else canvas.clipRect(source) && canvas.clipOutRect(dest)
        if (cleared) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
    } finally {
        scratch.recycle()
    }
}

internal fun drawVectorLayer(canvas: Canvas, layer: SketchLayer, brush: StrokeInk, scale: Float,
                            left: Float, top: Float, isolated: Bitmap? = null,
                            region: ReplayRegion? = null, documentWidth: Int = isolated?.width ?: 0,
                            documentHeight: Int = isolated?.height ?: 0, profile: PngRenderProfile? = null,
                            shouldCancel: (() -> Boolean)? = null) {
    val replayStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
    var selectionsNs = 0L
    val clearOutside by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    }
    val clip = canvas.clipBounds
    layer.image?.let { brush.drawPhoto(canvas, it, scale, left, top) }
    // Strokes painted inside a selection: the same selection is usually shared by many in a row.
    var clipShape: SelectionMove? = null
    val clipPath = Path()
    // Feathered: the stroke is drawn in a layer, kept only where the soft edge reaches (SRC_IN over the blurred shape).
    var softShape: SelectionMove? = null
    val softPath = Path()
    val softEdge by lazy(LazyThreadSafetyMode.NONE) { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK } }
    val softIn by lazy(LazyThreadSafetyMode.NONE) { Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) } }
    val softOut by lazy(LazyThreadSafetyMode.NONE) { Paint() }
    for (stroke in layer.strokes) {
        if (shouldCancel?.invoke() == true) throw CancellationException()
        val edit = stroke.selection
        if (edit != null) {
            val selectionStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            if (stroke.retainSelection) {
                val path = Path()
                check(selectionPath(path, edit, scale, left, top))
                path.toggleInverseFillType()
                canvas.drawPath(path, clearOutside)
            } else {
                moveLayerPixels(checkNotNull(isolated), canvas, edit, scale, region, documentWidth, documentHeight)
            }
            if (profile != null) selectionsNs += SystemClock.elapsedRealtimeNanos() - selectionStart
            continue
        }
        val bbox = stroke.bounds
        val l = left + bbox.left * scale - 1f
        val t = top + bbox.top * scale - 1f
        val r = left + bbox.right * scale + 1f
        val b = top + bbox.bottom * scale + 1f
        if (r <= clip.left || b <= clip.top || l >= clip.right || t >= clip.bottom) continue
        val limit = stroke.clip
        val soft = limit?.takeIf { it.feather > 0f }
        val clipped = if (limit != null && soft == null) {
            if (limit !== clipShape) {
                clipShape = limit
                if (!selectionPath(clipPath, limit, scale, left, top)) clipPath.rewind()
            }
            canvas.save().also { canvas.clipPath(clipPath) }
        } else -1
        val alpha = if (stroke.erase) 255 else stroke.color ushr 24
        val boxL = maxOf(l, clip.left.toFloat())
        val boxT = maxOf(t, clip.top.toFloat())
        val boxR = minOf(r, clip.right.toFloat())
        val boxB = minOf(b, clip.bottom.toFloat())
        val softLayer = if (soft != null) {
            if (soft !== softShape) {
                softShape = soft
                if (!selectionPath(softPath, soft, scale, left, top)) softPath.rewind()
                softEdge.maskFilter = BlurMaskFilter(soft.feather * scale, BlurMaskFilter.Blur.NORMAL)
            }
            softOut.xfermode = when {
                stroke.erase -> PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                stroke.alphaLocked -> CLIP_BLEND
                else -> null
            }
            softOut.alpha = alpha
            val outer = canvas.saveLayer(boxL, boxT, boxR, boxB, softOut)
            canvas.drawPath(softPath, softEdge)
            canvas.saveLayer(boxL, boxT, boxR, boxB, softIn)
            outer
        } else -1
        val group = if (soft != null) -1 else when {
            stroke.alphaLocked -> {
                brush.alphaLockPaint.alpha = alpha
                canvas.saveLayer(maxOf(l, clip.left.toFloat()), maxOf(t, clip.top.toFloat()),
                    minOf(r, clip.right.toFloat()), minOf(b, clip.bottom.toFloat()), brush.alphaLockPaint)
            }
            alpha < 255 -> canvas.saveLayerAlpha(maxOf(l, clip.left.toFloat()), maxOf(t, clip.top.toFloat()),
                minOf(r, clip.right.toFloat()), minOf(b, clip.bottom.toFloat()), alpha)
            else -> -1
        }
        if (soft != null && stroke.erase) brush.bind(Color.BLACK, false, stroke.tip, scale, left, top, stroke.recipe)
        else brush.bind(stroke.color, stroke.erase, stroke.tip, scale, left, top, stroke.recipe)
        var last = stroke.points.first()
        brush.dab(canvas, stroke.tip, left + last.x * scale, top + last.y * scale, last.radius * scale, last.force,
            last.x, last.y)
        for (i in 1 until stroke.points.size) {
            val dot = stroke.points[i]
            val margin = maxOf(last.radius, dot.radius) * scale + 1f
            if (left + maxOf(last.x, dot.x) * scale + margin >= clip.left &&
                left + minOf(last.x, dot.x) * scale - margin <= clip.right &&
                top + maxOf(last.y, dot.y) * scale + margin >= clip.top &&
                top + minOf(last.y, dot.y) * scale - margin <= clip.bottom) {
                paintSegment(canvas, brush, stroke.tip, scale, left, top, last, dot, stroke.recipe)
            }
            last = dot
        }
        if (group != -1) canvas.restoreToCount(group)
        if (softLayer != -1) canvas.restoreToCount(softLayer)
        if (clipped != -1) canvas.restoreToCount(clipped)
    }
    brush.paint.xfermode = null
    if (profile != null) profile.replay(SystemClock.elapsedRealtimeNanos() - replayStart, selectionsNs)
}

internal inline fun tracePngBlend(profile: PngRenderProfile?, draw: () -> Unit) {
    if (profile == null) {
        draw()
        return
    }
    val start = SystemClock.elapsedRealtimeNanos()
    draw()
    profile.blend(SystemClock.elapsedRealtimeNanos() - start)
}

