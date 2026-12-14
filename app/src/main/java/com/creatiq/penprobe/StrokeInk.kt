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

// All erase operations run on transparent, software-backed layer surfaces before compositing.
internal val ERASE_BLEND = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
internal val CLIP_BLEND = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)

internal fun maskCoveragePaint(filtered: Boolean = false) = Paint(if (filtered) Paint.FILTER_BITMAP_FLAG else 0).apply {
    // Red contains the coverage to hide. Convert it to alpha for destination-out.
    colorFilter = ColorMatrixColorFilter(floatArrayOf(
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        1f, 0f, 0f, 0f, 0f
    ))
    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
}

internal fun applySavedMask(canvas: Canvas, layer: SketchLayer, brush: StrokeInk, scale: Float,
                           offset: Int, paint: Paint, profile: PngRenderProfile? = null) {
    val strokes = layer.mask?.takeIf { it.isNotEmpty() } ?: return
    // The layer itself is already isolated. Replaying on a strip bounds the mask workspace.
    val save = canvas.saveLayer(null, paint)
    try {
        canvas.drawColor(Color.BLACK)
        drawVectorLayer(canvas, SketchLayer(strokes = strokes), brush, scale,
            0f, -offset.toFloat(), profile = profile)
    } finally {
        tracePngBlend(profile) { canvas.restoreToCount(save) }
    }
}

internal object BrushGrain {
    private const val EDGE = 96
    private val cache = LinkedHashMap<Int, List<Bitmap>>(16, .75f, true)

    @Synchronized
    fun tiles(tip: BrushTip, amount: Int): List<Bitmap> {
        val key = tip.id * 256 + amount
        return cache[key] ?: List(if (tip == BrushTip.HB) 3 else 1) { level ->
            val pixels = IntArray(EDGE * EDGE) { i ->
                if (tip.grainOn(i % EDGE, i / EDGE, level, amount)) Color.WHITE else Color.TRANSPARENT
            }
            Bitmap.createBitmap(pixels, EDGE, EDGE, Bitmap.Config.ARGB_8888)
        }.also {
            cache[key] = it
            if (cache.size > 12) cache.remove(cache.keys.first())
        }
    }
}

/** A renderer owns its Paint/shaders; immutable tile pixels can be shared by editor and export. */
internal class StrokeInk {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var photoKey = java.lang.ref.WeakReference<LayerImage>(null)
    private var photoBitmap = java.lang.ref.WeakReference<Bitmap>(null)
    private var photoSample = 0
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val photoBounds = RectF()

    private val photoClip = android.graphics.Rect()

    fun drawPhoto(canvas: Canvas, image: LayerImage, scale: Float, left: Float, top: Float) {
        var sample = 1
        while (sample * 2 * scale <= 1f && sample < 64) sample *= 2
        // Drawing a strip (export, PNG renders): decode only the tiles it touches.
        if (image.tiled && sample == 1 && canvas.getClipBounds(photoClip)) {
            val x0 = kotlin.math.floor((photoClip.left - left) / scale).toInt().coerceIn(0, image.width)
            val y0 = kotlin.math.floor((photoClip.top - top) / scale).toInt().coerceIn(0, image.height)
            val x1 = kotlin.math.ceil((photoClip.right - left) / scale).toInt().coerceIn(0, image.width)
            val y1 = kotlin.math.ceil((photoClip.bottom - top) / scale).toInt().coerceIn(0, image.height)
            if (x1 <= x0 || y1 <= y0) return
            if ((x1 - x0).toLong() * (y1 - y0) * 2 < image.width.toLong() * image.height) {
                val size = image.tileSize
                val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                for (row in y0 / size..(y1 - 1) / size) for (col in x0 / size..(x1 - 1) / size) {
                    val bytes = image.tiles[row * image.columns + col] ?: continue
                    val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: continue
                    photoBounds.set(left + col * size * scale, top + row * size * scale,
                        left + (col * size + tile.width) * scale, top + (row * size + tile.height) * scale)
                    canvas.drawBitmap(tile, null, photoBounds, photoPaint)
                    tile.recycle()
                }
                return
            }
        }
        val cached = photoBitmap.get()
        val bitmap = if (cached != null && photoKey.get() === image && photoSample == sample) cached else {
            val decoded = image.decode(sample) ?: return
            photoKey = java.lang.ref.WeakReference(image)
            photoBitmap = java.lang.ref.WeakReference(decoded)
            photoSample = sample
            decoded
        }
        photoBounds.set(left, top, left + image.width * scale, top + image.height * scale)
        canvas.drawBitmap(bitmap, null, photoBounds, photoPaint)
    }
    val alphaLockPaint = Paint().apply { xfermode = CLIP_BLEND }
    private var textureKey = -1
    private var textures = emptyList<BitmapShader>()
    private val matrix = Matrix()
    private var shading: List<BitmapShader>? = null
    private var filterColor = 0
    private var tint: PorterDuffColorFilter? = null
    private var boundTip = BrushTip.CLASSIC
    private var boundScale = 0f
    private var boundLeft = 0f
    private var boundTop = 0f
    private var boundLevel = -1
    private var boundAmount = 0

    private fun shaders(tip: BrushTip, amount: Int): List<BitmapShader> {
        val key = tip.id * 256 + amount
        if (textureKey != key) {
            textures = BrushGrain.tiles(tip, amount)
                .map { BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
            textureKey = key
        }
        return textures
    }

    fun warm(tip: BrushTip, recipe: BrushRecipe) { if (tip.hasGrain) shaders(tip, recipe.grain) }

    private val libraryMatrix = Matrix()
    private var libraryGrainKey: Any? = null
    /** The library definition set by bind (a Brush Studio brush or the tip's own). */
    private var boundDef: LibraryBrush? = null
    private var libraryGrain: BitmapShader? = null

    fun bind(color: Int, erase: Boolean, tip: BrushTip, scale: Float, left: Float, top: Float,
             recipe: BrushRecipe = BrushRecipe.BASE) {
        val opaque = color or Color.BLACK
        paint.color = if (erase) Color.BLACK else opaque
        paint.xfermode = if (erase) ERASE_BLEND else null
        paint.alpha = 255
        val def = recipe.def(tip)
        boundDef = def
        libraryScale = scale
        boundErase = erase
        if (def != null) {
            // Library brushes: the stamp's alpha masks the color (or the grain, tinted by the color).
            boundTip = BrushTip.CLASSIC
            shading = null
            if (def.grain == GrainKind.NONE || erase) {
                paint.shader = null
                paint.colorFilter = null
            } else {
                // A stamp is drawn through its own matrix, which also moves the shader: the grain sits in
                // stamp space. A strip's offset (left/top) must not enter it, or a stroke drawn in strips or
                // bands gets a different grain than drawn whole (seen as 2 M changed pixels on the tablet).
                // Nor may the drawing scale: the grain lives in stamp space, so scaling it again made the
                // specks finer on the screen raster (by the screen scale) than at full size. A stroke looked finer while
                // drawn and coarser once filled, filtered, merged or exported (seen on a ColorDrop heart).
                // At full size (scale 1) nothing changes, so saved and exported artwork looks the same.
                val key = listOf(def.grain, def.grainScale)
                if (key != libraryGrainKey) {
                    libraryGrain = BrushStamps.grainShader(def.grain, def.grainScale, 1f, 0f, 0f)
                    libraryGrainKey = key
                }
                if (tint == null || filterColor != opaque) {
                    tint = PorterDuffColorFilter(opaque, PorterDuff.Mode.SRC_IN)
                    filterColor = opaque
                }
                paint.shader = libraryGrain
                paint.colorFilter = tint
            }
            return
        }
        if (erase || !tip.hasGrain) {
            paint.shader = null
            paint.colorFilter = null
            shading = null
            boundTip = BrushTip.CLASSIC
        } else {
            if (tint == null || filterColor != opaque) {
                tint = PorterDuffColorFilter(opaque, PorterDuff.Mode.SRC_IN)
                filterColor = opaque
            }
            paint.colorFilter = tint
            if (tip != boundTip || recipe.grain != boundAmount ||
                scale != boundScale || left != boundLeft || top != boundTop) {
                shading = shaders(tip, recipe.grain)
                val pixelSize = scale * if (tip == BrushTip.HB) 1f else 1.25f
                matrix.setScale(pixelSize, pixelSize)
                matrix.postTranslate(left, top)
                shading?.forEach { it.setLocalMatrix(matrix) }
                boundTip = tip
                boundAmount = recipe.grain
                boundScale = scale
                boundLeft = left
                boundTop = top
                boundLevel = -1
            }
        }
    }

    // ---- Library dabs in C++ (Creatiq GL): a segment's dabs become one coverage bitmap, drawn once. ----
    private var dabBuffer: Bitmap? = null
    private var dabList = FloatArray(7 * 64)
    private val dabClip = android.graphics.Rect()
    private val dabSrc = android.graphics.Rect()
    private val dabDst = android.graphics.Rect()
    private val dabPaint = Paint()
    private var libraryScale = 1f
    private var boundErase = false

    /**
     * Draws a library brush segment with the C++ engine. Dabs of one color laid source-over equal their
     * combined coverage laid once, so the canvas (clip, layers, erase) treats it as before.
     * False when it does not apply (no library brush, engine off, a turned or scaled canvas).
     */
    fun nativeSegment(c: Canvas, tip: BrushTip, startX: Float, startY: Float, dx: Float, dy: Float,
                      r0: Float, dr: Float, a: Dot, b: Dot, steps: Int, direction: Float): Boolean {
        if (!NativeDabs.active) return false
        val def = boundDef ?: tip.def ?: return false
        @Suppress("DEPRECATION")
        if (!c.matrix.isIdentity) return false
        if (dabList.size < steps * 7) dabList = FloatArray(steps * 7)
        var count = 0
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (j in 1..steps) {
            val t = j.toFloat() / steps
            if (!libraryDabPlacement(def, startX + dx * t, startY + dy * t, r0 + dr * t, a.force + (b.force - a.force) * t,
                    a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, direction, paint.alpha, dabList, count * 7)) continue
            val o = count * 7
            val reach = 64f * 1.4143f * maxOf(dabList[o + 4], dabList[o + 5])
            minX = minOf(minX, dabList[o] - reach); maxX = maxOf(maxX, dabList[o] + reach)
            minY = minOf(minY, dabList[o + 1] - reach); maxY = maxOf(maxY, dabList[o + 1] + reach)
            count++
        }
        if (count == 0) return true
        if (!c.getClipBounds(dabClip)) return true
        val x0 = maxOf(dabClip.left, kotlin.math.floor(minX).toInt())
        val y0 = maxOf(dabClip.top, kotlin.math.floor(minY).toInt())
        val x1 = minOf(dabClip.right, kotlin.math.ceil(maxX).toInt() + 1)
        val y1 = minOf(dabClip.bottom, kotlin.math.ceil(maxY).toInt() + 1)
        if (x1 <= x0 || y1 <= y0) return true
        val w = x1 - x0; val h = y1 - y0
        var buffer = dabBuffer
        if (buffer == null || buffer.width < w || buffer.height < h) {
            buffer?.recycle()
            buffer = runCatching {
                Bitmap.createBitmap(maxOf(w, buffer?.width ?: 0), maxOf(h, buffer?.height ?: 0), Bitmap.Config.ALPHA_8)
            }.getOrNull() ?: return false
            dabBuffer = buffer
        }
        val erase = boundErase
        val grain = if (erase) null else BrushStamps.grainAlpha(def.grain)
        if (!NativeEngine.libraryDabs(buffer, w, h, x0, y0, BrushStamps.stampAlpha(def.shape), grain,
                1f / def.grainScale, dabList, count)) return false
        dabPaint.color = paint.color or Color.BLACK
        dabPaint.xfermode = paint.xfermode
        dabSrc.set(0, 0, w, h)
        dabDst.set(x0, y0, x1, y1)
        c.drawBitmap(buffer, dabSrc, dabDst, dabPaint)
        return true
    }

    fun dab(canvas: Canvas, tip: BrushTip, x: Float, y: Float, radius: Float, force: Float,
            docX: Float = x, docY: Float = y, direction: Float = 0f) {
        (boundDef ?: tip.def)?.let { drawLibraryDab(canvas, paint, it, x, y, radius, force, docX, docY, direction, libraryMatrix); return }
        val grain = shading
        if (grain != null) {
            val level = tip.grainLevel(force)
            if (level != boundLevel) {
                paint.shader = grain[level]
                boundLevel = level
            }
        }
        when (tip) {
            BrushTip.HB -> canvas.drawOval(x - radius, y - radius * .73f,
                x + radius, y + radius * .73f, paint)
            BrushTip.GOUACHE -> canvas.drawRoundRect(x - radius, y - radius * .82f,
                x + radius, y + radius * .82f, radius * .27f, radius * .27f, paint)
            else -> canvas.drawCircle(x, y, radius, paint)
        }
    }
}


internal fun paintSegment(c: Canvas, ink: StrokeInk, tip: BrushTip, scale: Float, left: Float, top: Float,
                         a: Dot, b: Dot, recipe: BrushRecipe = BrushRecipe.BASE) {
    val dx = (b.x - a.x) * scale
    val dy = (b.y - a.y) * scale
    val startX = left + a.x * scale
    val startY = top + a.y * scale
    val r0 = a.radius * scale
    val dr = (b.radius - a.radius) * scale
    val custom = recipe.custom
    val spacing = if (custom != null) custom.spacing * 2f
        else if (recipe.spacing == 100) tip.spacing else tip.spacing * recipe.spacing / 100f
    val steps = ceil(hypot(dx, dy) / maxOf(0.45f, minOf(r0, r0 + dr) * spacing))
        .toInt().coerceIn(1, 4096)
    val direction = if (recipe.def(tip) != null) kotlin.math.atan2(b.y - a.y, b.x - a.x) else 0f
    if (ink.nativeSegment(c, tip, startX, startY, dx, dy, r0, dr, a, b, steps, direction)) return
    for (j in 1..steps) {
        val t = j.toFloat() / steps
        ink.dab(c, tip, startX + dx * t, startY + dy * t, r0 + dr * t, a.force + (b.force - a.force) * t,
            a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, direction)
    }

}

/**
 * Library dabs through the C++ engine (Creatiq GL only). Off: on the phone it was only 1.5× faster
 * (276 → 179 ms) than Android's own drawing and changed 934k pixels (up to 225/255), so drawing
 * stays with Android. The render check still turns it on to compare.
 */
internal object NativeDabs {
    @Volatile var on = false
    val active get() = on && NativeEngine.enabled
}
