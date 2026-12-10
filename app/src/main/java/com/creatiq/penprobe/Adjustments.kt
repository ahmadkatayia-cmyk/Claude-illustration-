package com.creatiq.penprobe

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The adjustments and filters, in the dock's order. Only finished ones are listed in the dock. */
internal enum class AdjustKind(val label: String) {
    HSL("HSL"),
    BLUR("Blur")
}

/**
 * Hue (−180..180°), saturation and brightness (−100..100) as one 4×5 color matrix (Android ColorMatrix
 * layout, offsets in 0..255). Hue turns around the luminance axis, so brightness is kept while the hue
 * changes; saturation 0 is grey and 200% doubles it; brightness moves toward white or black.
 */
internal fun hslMatrix(hue: Float, saturation: Float, brightness: Float): FloatArray {
    val r = Math.toRadians(hue.toDouble())
    val c = cos(r).toFloat()
    val s = sin(r).toFloat()
    val lr = .213f; val lg = .715f; val lb = .072f
    val hueM = floatArrayOf(
        lr + c * (1 - lr) - s * lr, lg - c * lg - s * lg, lb - c * lb + s * (1 - lb),
        lr - c * lr + s * .143f, lg + c * (1 - lg) + s * .140f, lb - c * lb - s * .283f,
        lr - c * lr - s * (1 - lr), lg - c * lg + s * lg, lb + c * (1 - lb) + s * lb
    )
    val sat = (1f + saturation / 100f).coerceIn(0f, 2f)
    val sr = (1 - sat) * .3086f; val sg = (1 - sat) * .6094f; val sb = (1 - sat) * .0820f
    val satM = floatArrayOf(sr + sat, sg, sb, sr, sg + sat, sb, sr, sg, sb + sat)
    // m = sat × hue (3×3)
    val m = FloatArray(9)
    for (i in 0..2) for (j in 0..2) m[i * 3 + j] = (0..2).sumOf { k -> (satM[i * 3 + k] * hueM[k * 3 + j]).toDouble() }.toFloat()
    val b = (brightness / 100f).coerceIn(-1f, 1f)
    val scale = if (b >= 0) 1 - b else 1 + b
    val offset = if (b >= 0) 255f * b else 0f
    return floatArrayOf(
        m[0] * scale, m[1] * scale, m[2] * scale, 0f, offset,
        m[3] * scale, m[4] * scale, m[5] * scale, 0f, offset,
        m[6] * scale, m[7] * scale, m[8] * scale, 0f, offset,
        0f, 0f, 0f, 1f, 0f
    )
}

/** Gaussian blur radius (σ, in document pixels) for 0..100%: gentle at the start, strong at the end. */
internal fun blurSigma(percent: Float, longestSide: Float): Float {
    val t = (percent / 100f).coerceIn(0f, 1f)
    return t * t * longestSide * .04f
}

/**
 * Gaussian blur of unpremultiplied ARGB pixels in place, approximated by three box blurs per axis.
 * Works on premultiplied values so transparent edges do not turn dark. With [keepAlpha] (alpha lock)
 * the original transparency is kept and only colors blur.
 */
internal fun gaussianBlur(px: IntArray, w: Int, h: Int, sigma: Float, keepAlpha: Boolean = false,
                          cancelled: () -> Boolean = { false }): Boolean {
    if (sigma < .3f || w < 2 || h < 2) return true
    val alpha = if (keepAlpha) ByteArray(px.size) { (px[it] ushr 24).toByte() } else null
    for (i in px.indices) {
        val c = px[i]
        val a = c ushr 24
        px[i] = if (a == 255) c else if (a == 0) 0 else
            (a shl 24) or ((((c shr 16) and 255) * a + 127) / 255 shl 16) or
                ((((c shr 8) and 255) * a + 127) / 255 shl 8) or (((c and 255) * a + 127) / 255)
    }
    val tmp = IntArray(px.size)
    for (box in boxSizes(sigma)) {
        val r = (box - 1) / 2
        if (r < 1) continue
        boxPass(px, tmp, w, h, r, horizontal = true)
        if (cancelled()) return false
        boxPass(tmp, px, w, h, r, horizontal = false)
        if (cancelled()) return false
    }
    for (i in px.indices) {
        val c = px[i]
        var a = c ushr 24
        if (alpha != null) {
            val keep = alpha[i].toInt() and 255
            // Color from the blur (unpremultiplied), transparency from before.
            if (a == 0 || keep == 0) { px[i] = 0; continue }
            val r = (((c shr 16) and 255) * 255 + a / 2) / a
            val g = (((c shr 8) and 255) * 255 + a / 2) / a
            val b = ((c and 255) * 255 + a / 2) / a
            px[i] = (keep shl 24) or (r.coerceAtMost(255) shl 16) or (g.coerceAtMost(255) shl 8) or b.coerceAtMost(255)
            continue
        }
        if (a == 0) { px[i] = 0; continue }
        if (a == 255) continue
        val r = (((c shr 16) and 255) * 255 + a / 2) / a
        val g = (((c shr 8) and 255) * 255 + a / 2) / a
        val b = ((c and 255) * 255 + a / 2) / a
        px[i] = (a shl 24) or (r.coerceAtMost(255) shl 16) or (g.coerceAtMost(255) shl 8) or b.coerceAtMost(255)
    }
    return true
}

/** Box widths whose three passes approximate a Gaussian of [sigma]. */
internal fun boxSizes(sigma: Float): IntArray {
    val ideal = sqrt(12f * sigma * sigma / 3 + 1)
    var wl = ideal.toInt()
    if (wl % 2 == 0) wl--
    val wu = wl + 2
    val m = Math.round((12 * sigma * sigma - 3 * wl * wl - 12 * wl - 9) / (-4f * wl - 4))
    return IntArray(3) { if (it < m) wl else wu }
}

/** One running-sum box pass (edges clamp), from [src] to [dst], over premultiplied ARGB. */
private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val lines = if (horizontal) h else w
    val len = if (horizontal) w else h
    val step = if (horizontal) 1 else w
    val div = 2 * r + 1
    for (line in 0 until lines) {
        val start = if (horizontal) line * w else line
        var sa = 0; var sr = 0; var sg = 0; var sb = 0
        for (k in -r..r) {
            val c = src[start + k.coerceIn(0, len - 1) * step]
            sa += c ushr 24; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
        }
        var idx = start
        for (i in 0 until len) {
            dst[idx] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
            val out = src[start + (i - r).coerceAtLeast(0) * step]
            val inn = src[start + (i + r + 1).coerceAtMost(len - 1) * step]
            sa += (inn ushr 24) - (out ushr 24)
            sr += ((inn shr 16) and 255) - ((out shr 16) and 255)
            sg += ((inn shr 8) and 255) - ((out shr 8) and 255)
            sb += (inn and 255) - (out and 255)
            idx += step
        }
    }
}

/** A tile of the adjustments dock: a drawn silver icon over its name, glowing blue when chosen. */
internal class AdjustTile(context: android.content.Context, val kind: AdjustKind) : android.view.View(context) {
    private val d = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private val box = android.graphics.RectF()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = kind.label
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (isSelected) {
            box.set(3 * d, 3 * d, w - 3 * d, h - 3 * d)
            paint.style = android.graphics.Paint.Style.FILL
            paint.shader = android.graphics.RadialGradient(w / 2, h * .4f, w * .7f,
                0xff1a4f9c.toInt(), 0xff0d2240.toInt(), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRoundRect(box, 16 * d, 16 * d, paint)
            paint.shader = null
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.color = 0xff2f8bff.toInt()
            canvas.drawRoundRect(box, 16 * d, 16 * d, paint)
        }
        val cx = w / 2
        val cy = h * .4f
        val s = minOf(w, h) * .2f
        val silver = if (isSelected) 0xff3e9bff.toInt() else 0xffd9dde3.toInt()
        paint.shader = null
        paint.color = silver
        when (kind) {
            AdjustKind.HSL -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                paint.strokeWidth = 2.6f * d
                val knobs = floatArrayOf(.35f, -.3f, .15f)
                for (i in 0..2) {
                    val y = cy - s * .75f + i * s * .75f
                    canvas.drawLine(cx - s, y, cx + s, y, paint)
                    paint.style = android.graphics.Paint.Style.FILL
                    canvas.drawCircle(cx + knobs[i] * s * 2, y, 3.6f * d, paint)
                    paint.style = android.graphics.Paint.Style.STROKE
                }
            }
            AdjustKind.BLUR -> {
                paint.style = android.graphics.Paint.Style.FILL
                paint.shader = android.graphics.LinearGradient(cx - s, cy - s, cx + s, cy + s,
                    if (isSelected) 0xff8cc4ff.toInt() else 0xfff4f6f8.toInt(), if (isSelected) 0xff1f6fd6.toInt() else 0xff8a9099.toInt(),
                    android.graphics.Shader.TileMode.CLAMP)
                path.reset()
                path.moveTo(cx, cy - s * 1.1f)
                path.cubicTo(cx + s * .9f, cy - s * .1f, cx + s * .8f, cy + s * .9f, cx, cy + s * .9f)
                path.cubicTo(cx - s * .8f, cy + s * .9f, cx - s * .9f, cy - s * .1f, cx, cy - s * 1.1f)
                canvas.drawPath(path, paint)
                paint.shader = null
            }
        }
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (isSelected) 0xffffffff.toInt() else 0xffc7ccd3.toInt()
        paint.textSize = 12f * d
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(kind.label, cx, h - 9 * d, paint)
    }
}
