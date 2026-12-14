package com.creatiq.penprobe

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Worker threads for pixel work: every core but one, so the UI stays smooth. */
private val pixelPool: java.util.concurrent.ExecutorService by lazy {
    java.util.concurrent.Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 7)) { r ->
        Thread({ onPixelThread.set(true); r.run() }, "pixels")
    }
}
private val pixelThreads get() = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 7)
/** Work started from a pixel thread runs inline: waiting on the same pool from inside it could deadlock. */
private val onPixelThread = ThreadLocal<Boolean>()

/** Run [body] for each of 0 until [count] on the pixel threads (tasks are handed out as threads free up). */
internal fun parallelTasks(count: Int, body: (Int) -> Unit) {
    val threads = minOf(pixelThreads, count)
    if (threads <= 1 || onPixelThread.get() == true) { for (i in 0 until count) body(i); return }
    val next = java.util.concurrent.atomic.AtomicInteger()
    val futures = (0 until threads).map {
        pixelPool.submit {
            while (true) {
                val i = next.getAndIncrement()
                if (i >= count) break
                body(i)
            }
        }
    }
    futures.forEach { it.get() }
}

/** Run [body] over 0 until [count] in slices on the pixel threads; each slice must touch only its own rows. */
internal fun parallelRows(count: Int, body: (from: Int, to: Int) -> Unit) {
    val threads = pixelThreads
    if (threads == 1 || count < 64 || onPixelThread.get() == true) { body(0, count); return }
    val slices = threads * 2
    val futures = (0 until slices).map { k ->
        val from = count * k / slices
        val to = count * (k + 1) / slices
        pixelPool.submit { body(from, to) }
    }
    futures.forEach { it.get() }
}

/** The adjustments and filters, in the dock's order. Only finished ones are listed in the dock. */
internal enum class AdjustKind(val label: String) {
    HSL("HSL"),
    BALANCE("Balance"),
    CURVES("Curves"),
    GRADIENT("Gradient"),
    FILL("Gradient Fill"),
    BLUR("Blur"),
    MOTION("Motion"),
    PERSPECTIVE("Perspective"),
    NOISE("Noise"),
    SHARPEN("Sharpen"),
    BLOOM("Bloom"),
    GLITCH("Glitch"),
    HALFTONE("Halftone"),
    CHROMATIC("Aberration"),
    LIQUIFY("Liquify"),
    CLONE("Clone")
}

/** Everything an adjustment needs, copied so the background work never sees later slider moves. */
internal data class AdjustParams(
    val kind: AdjustKind,
    val hue: Float = 0f, val saturation: Float = 0f, val brightness: Float = 0f,
    val amount: Float = 0f,
    /** Curves: 256 entries each for red, green and blue (0..255), or null when unchanged. */
    val lut: IntArray? = null,
    /** Motion Blur direction in degrees. */
    val angle: Float = 0f,
    /** Perspective Blur focal point, as fractions of the canvas. */
    val centerX: Float = .5f, val centerY: Float = .5f,
    /** Color Balance: cyan–red, magenta–green, yellow–blue (−100..100) for shadows, midtones, highlights. */
    val balance: FloatArray? = null,
    /** Gradient Map: 256 ARGB colors from dark to light. */
    val gradient: IntArray? = null,
    /** A tool's style (Noise type, Glitch type, Halftone type, Aberration type). */
    val mode: Int = 0,
    /** A tool's extra sliders (0..100 each). */
    val p1: Float = 50f, val p2: Float = 50f, val p3: Float = 50f,
    val seed: Int = 1,
    /** Liquify: the warp painted so far. */
    val liquify: LiquifyField? = null,
    /** Clone: where painted pixels are copied from, relative to where they land (document pixels). */
    val cloneDx: Float = 0f, val cloneDy: Float = 0f,
    /** Gradient Fill: start and end as fractions of the canvas (x0, y0, x1, y1), and its two colors. */
    val fill: FloatArray? = null, val colorA: Int = 0, val colorB: Int = 0
)

/**
 * A curve through points (x, y in 0..1, sorted by x, the first at x 0 and the last at x 1) as 256
 * values, joined by Fritsch–Carlson cubic pieces so it never overshoots between points.
 */
internal fun curveTable(points: List<FloatArray>): FloatArray {
    val n = points.size
    val x = FloatArray(n) { points[it][0] }
    val y = FloatArray(n) { points[it][1] }
    if (n < 2) return FloatArray(256) { it / 255f }
    val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]).coerceAtLeast(1e-4f) }
    val m = FloatArray(n)
    m[0] = d[0]; m[n - 1] = d[n - 2]
    for (k in 1 until n - 1) m[k] = if (d[k - 1] * d[k] <= 0f) 0f else (d[k - 1] + d[k]) / 2f
    for (k in 0 until n - 1) {
        if (d[k] == 0f) { m[k] = 0f; m[k + 1] = 0f; continue }
        val a = m[k] / d[k]
        val b = m[k + 1] / d[k]
        val s = a * a + b * b
        if (s > 9f) {
            val tau = 3f / sqrt(s)
            m[k] = tau * a * d[k]
            m[k + 1] = tau * b * d[k]
        }
    }
    return FloatArray(256) { i ->
        val px = i / 255f
        var k = 0
        while (k < n - 2 && px > x[k + 1]) k++
        val h = (x[k + 1] - x[k]).coerceAtLeast(1e-4f)
        val t = ((px - x[k]) / h).coerceIn(0f, 1f)
        val t2 = t * t
        val t3 = t2 * t
        ((2 * t3 - 3 * t2 + 1) * y[k] + (t3 - 2 * t2 + t) * h * m[k] +
            (-2 * t3 + 3 * t2) * y[k + 1] + (t3 - t2) * h * m[k + 1]).coerceIn(0f, 1f)
    }
}

/** Curves for Gamma (all colors), red, green and blue combined into one lookup: color = channel(gamma(v)). */
internal fun curvesLut(gamma: List<FloatArray>, red: List<FloatArray>, green: List<FloatArray>, blue: List<FloatArray>): IntArray? {
    val g = curveTable(gamma)
    val channels = listOf(curveTable(red), curveTable(green), curveTable(blue))
    val lut = IntArray(768)
    var identity = true
    for (c in 0..2) for (i in 0..255) {
        val mid = g[i]
        val v = (channels[c][(mid * 255f).roundToInt().coerceIn(0, 255)] * 255f).roundToInt().coerceIn(0, 255)
        lut[c * 256 + i] = v
        if (v != i) identity = false
    }
    return if (identity) null else lut
}

/** Apply a curves lookup to unpremultiplied ARGB pixels in place; transparency is unchanged. */
internal fun applyCurves(px: IntArray, lut: IntArray) {
    for (i in px.indices) {
        val c = px[i]
        if (c ushr 24 == 0) continue
        px[i] = (c and -0x1000000) or (lut[(c shr 16) and 255] shl 16) or
            (lut[256 + ((c shr 8) and 255)] shl 8) or lut[512 + (c and 255)]
    }
}

/** Sharpen (unsharp mask) unpremultiplied ARGB in place: amount 0..100%, detail size [sigma] pixels. */
internal fun sharpen(px: IntArray, w: Int, h: Int, amount: Float, sigma: Float, cancelled: () -> Boolean = { false }): Boolean {
    val k = (amount / 100f).coerceIn(0f, 1f) * 2.5f
    if (k <= 0f) return true
    val soft = px.copyOf()
    if (!gaussianBlur(soft, w, h, sigma.coerceAtLeast(.6f), cancelled = cancelled)) return false
    for (i in px.indices) {
        val c = px[i]
        val a = c ushr 24
        if (a == 0) continue
        val s = soft[i]
        fun ch(shift: Int): Int {
            val o = (c shr shift) and 255
            val b = (s shr shift) and 255
            return (o + k * (o - b)).roundToInt().coerceIn(0, 255)
        }
        px[i] = (a shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    return true
}

/** Luminance histogram (256 bins) of visible pixels, for the Curves editor. */
internal fun luminanceHistogram(px: IntArray, step: Int = 1): IntArray {
    val bins = IntArray(256)
    var i = 0
    while (i < px.size) {
        val c = px[i]
        if (c ushr 24 != 0) bins[(((c shr 16) and 255) * 54 + ((c shr 8) and 255) * 183 + (c and 255) * 19) shr 8]++
        i += step
    }
    return bins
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
    parallelRows(lines) { fromLine, toLine -> for (line in fromLine until toLine) {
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
    } }
}



/** Color Balance in place: each tone range shifts toward red/green/blue (or away), keeping brightness. */
internal fun colorBalance(px: IntArray, balance: FloatArray) {
    // Weights of shadows, midtones and highlights by luminance; they always add up to 1.
    val shiftR = FloatArray(256); val shiftG = FloatArray(256); val shiftB = FloatArray(256)
    for (l in 0..255) {
        val t = l / 255f
        val w = floatArrayOf((1 - t) * (1 - t), 2 * t * (1 - t), t * t)
        var r = 0f; var g = 0f; var b = 0f
        for (range in 0..2) {
            r += w[range] * balance[range * 3]
            g += w[range] * balance[range * 3 + 1]
            b += w[range] * balance[range * 3 + 2]
        }
        val mean = (r + g + b) / 3f
        shiftR[l] = (r - mean) * 1.2f; shiftG[l] = (g - mean) * 1.2f; shiftB[l] = (b - mean) * 1.2f
    }
    for (i in px.indices) {
        val c = px[i]
        if (c ushr 24 == 0) continue
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        val l = (r * 54 + g * 183 + b * 19) shr 8
        val nr = (r + shiftR[l]).roundToInt().coerceIn(0, 255)
        val ng = (g + shiftG[l]).roundToInt().coerceIn(0, 255)
        val nb = (b + shiftB[l]).roundToInt().coerceIn(0, 255)
        px[i] = (c and -0x1000000) or (nr shl 16) or (ng shl 8) or nb
    }
}

/** A gradient (stops: positions 0..1 with colors) as 256 colors from dark to light. */
internal fun gradientTable(positions: FloatArray, colors: IntArray): IntArray {
    val count = minOf(positions.size, colors.size)
    if (count == 0) return IntArray(256) { 0xff000000.toInt() }
    val order = (0 until count).sortedBy { positions[it] }
    return IntArray(256) { i ->
        val t = i / 255f
        val upper = order.firstOrNull { positions[it] >= t } ?: order.last()
        val lowerIdx = order.lastOrNull { positions[it] <= t } ?: order.first()
        if (upper == lowerIdx) colors[upper] else {
            val span = (positions[upper] - positions[lowerIdx]).coerceAtLeast(1e-4f)
            val f = ((t - positions[lowerIdx]) / span).coerceIn(0f, 1f)
            val a = colors[lowerIdx]; val b = colors[upper]
            fun mix(shift: Int) = (((a shr shift) and 255) * (1 - f) + ((b shr shift) and 255) * f).roundToInt()
            (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
    }
}

/** Gradient Map in place: each pixel's brightness picks a gradient color, mixed in by [strength] 0..1. */
internal fun gradientMap(px: IntArray, table: IntArray, strength: Float) {
    val k = strength.coerceIn(0f, 1f)
    for (i in px.indices) {
        val c = px[i]
        if (c ushr 24 == 0) continue
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        val m = table[(r * 54 + g * 183 + b * 19) shr 8]
        val nr = (r + (((m shr 16) and 255) - r) * k).roundToInt()
        val ng = (g + (((m shr 8) and 255) - g) * k).roundToInt()
        val nb = (b + ((m and 255) - b) * k).roundToInt()
        px[i] = (c and -0x1000000) or (nr shl 16) or (ng shl 8) or nb
    }
}

private fun premultiply(px: IntArray) {
    for (i in px.indices) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        px[i] = if (a == 0) 0 else (a shl 24) or ((((c shr 16) and 255) * a + 127) / 255 shl 16) or
            ((((c shr 8) and 255) * a + 127) / 255 shl 8) or (((c and 255) * a + 127) / 255)
    }
}

private fun unpremultiply(px: IntArray) {
    for (i in px.indices) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        if (a == 0) { px[i] = 0; continue }
        val r = ((((c shr 16) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val g = ((((c shr 8) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val b = (((c and 255) * 255 + a / 2) / a).coerceAtMost(255)
        px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Motion blur in place: the average along a line of [length] pixels at [angle] degrees. */
internal fun motionBlur(px: IntArray, w: Int, h: Int, length: Float, angle: Float, cancelled: () -> Boolean = { false }): Boolean {
    val taps = (length / 2f).roundToInt().coerceIn(1, 24)
    if (length < 1f) return true
    premultiply(px)
    val rad = Math.toRadians(angle.toDouble())
    val step = length / (2 * taps)
    val ox = IntArray(2 * taps + 1) { ((it - taps) * step * cos(rad)).roundToInt() }
    val oy = IntArray(2 * taps + 1) { ((it - taps) * step * sin(rad)).roundToInt() }
    val src = px.copyOf()
    val n = ox.size
    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
    parallelRows(h) { y0, y1 -> for (y in y0 until y1) {
        if (y and 63 == 0 && (stop.get() || cancelled())) { stop.set(true); return@parallelRows }
        for (x in 0 until w) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in 0 until n) {
                val c = src[(y + oy[k]).coerceIn(0, h - 1) * w + (x + ox[k]).coerceIn(0, w - 1)]
                sa += c ushr 24; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            px[y * w + x] = ((sa / n) shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
        }
    } }
    if (stop.get()) return false
    unpremultiply(px)
    return true
}

/**
 * Perspective (zoom) blur in place around (cx, cy) in pixels: each pixel averages samples on the line
 * toward the focal point; [amount] 0..100%. Three passes of four samples, each pass four times longer,
 * give a smooth streak for the cost of twelve samples.
 */
internal fun zoomBlur(px: IntArray, w: Int, h: Int, cx: Float, cy: Float, amount: Float,
                      cancelled: () -> Boolean = { false }): Boolean {
    val total = (amount / 100f).coerceIn(0f, 1f) * .35f
    if (total <= .001f) return true
    premultiply(px)
    var src = px.copyOf()
    var dst = px
    var step = total / 63f
    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
    for (pass in 0..2) {
        val from = src
        val into = dst
        val passStep = step
        parallelRows(h) { y0, y1 -> for (y in y0 until y1) {
            if (y and 63 == 0 && (stop.get() || cancelled())) { stop.set(true); return@parallelRows }
            val dy = y - cy
            for (x in 0 until w) {
                val dx = x - cx
                var sa = 0; var sr = 0; var sg = 0; var sb = 0
                for (k in 0..3) {
                    val f = 1f - k * passStep
                    val sx = (cx + dx * f).roundToInt().coerceIn(0, w - 1)
                    val sy = (cy + dy * f).roundToInt().coerceIn(0, h - 1)
                    val c = from[sy * w + sx]
                    sa += c ushr 24; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
                }
                into[y * w + x] = ((sa shr 2) shl 24) or ((sr shr 2) shl 16) or ((sg shr 2) shl 8) or (sb shr 2)
            }
        } }
        if (stop.get()) return false
        step *= 4f
        if (pass < 2) { val t = src; src = dst; dst = t }
    }
    if (dst !== px) System.arraycopy(dst, 0, px, 0, px.size)
    unpremultiply(px)
    return true
}

/** Ready-made gradients for Gradient Map: name, stop positions, colors. */
internal val GRADIENT_PRESETS: List<Triple<String, FloatArray, IntArray>> = listOf(
    Triple("Noir", floatArrayOf(0f, 1f), intArrayOf(0xff000000.toInt(), 0xffffffff.toInt())),
    Triple("Sunset", floatArrayOf(0f, .35f, .7f, 1f), intArrayOf(0xff1a0b2e.toInt(), 0xffc0392b.toInt(), 0xfff39c12.toInt(), 0xfffff1c1.toInt())),
    Triple("Neon", floatArrayOf(0f, .45f, .8f, 1f), intArrayOf(0xff0b0033.toInt(), 0xff7b2ff7.toInt(), 0xff00e5ff.toInt(), 0xffeaffff.toInt())),
    Triple("Ocean", floatArrayOf(0f, .5f, 1f), intArrayOf(0xff021526.toInt(), 0xff1f7a8c.toInt(), 0xffbfeaf5.toInt())),
    Triple("Vintage", floatArrayOf(0f, .5f, 1f), intArrayOf(0xff2b1d0e.toInt(), 0xffa0522d.toInt(), 0xfff5deb3.toInt())),
    Triple("Mint", floatArrayOf(0f, .55f, 1f), intArrayOf(0xff0f2a24.toInt(), 0xff3fb68b.toInt(), 0xffe6fff5.toInt()))
)


private fun hash01(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1442695040
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xffff) / 65535f
}

private fun valueNoise(x: Float, y: Float, seed: Int): Float {
    val xi = kotlin.math.floor(x).toInt()
    val yi = kotlin.math.floor(y).toInt()
    val xf = x - xi
    val yf = y - yi
    val u = xf * xf * (3 - 2 * xf)
    val v = yf * yf * (3 - 2 * yf)
    val a = hash01(xi, yi, seed); val b = hash01(xi + 1, yi, seed)
    val c = hash01(xi, yi + 1, seed); val d = hash01(xi + 1, yi + 1, seed)
    return (a + (b - a) * u) + ((c + (d - c) * u) - (a + (b - a) * u)) * v
}

/** Noise 0..1 at document position (x, y): 0 Clouds, 1 Billows, 2 Ridges. */
internal fun noiseAt(x: Float, y: Float, type: Int, octaves: Int, seed: Int): Float {
    var sum = 0f; var amp = 1f; var freq = 1f; var total = 0f
    for (o in 0 until octaves) {
        var n = valueNoise(x * freq, y * freq, seed + o * 31)
        n = when (type) {
            1 -> kotlin.math.abs(n * 2 - 1)
            2 -> (1 - kotlin.math.abs(n * 2 - 1)).let { it * it }
            else -> n
        }
        sum += n * amp; total += amp
        amp *= .5f; freq *= 2f
    }
    return sum / total
}

/** Noise blended over the colors (overlay), [mix] 0..1; [pxPerDoc] converts pixels to document units. */
internal fun applyNoise(px: IntArray, w: Int, h: Int, pxPerDoc: Float, feature: Float, octaves: Int, type: Int,
                        mix: Float, seed: Int, cancelled: () -> Boolean = { false },
                        native: Boolean = NativeEngine.enabled): Boolean {
    val k = mix.coerceIn(0f, 1f)
    if (k <= 0f) return true
    val inv = 1f / (pxPerDoc * feature.coerceAtLeast(.5f))
    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
    if (native) {
        // Creatiq GL: the same math in C++ (identical pixels), in bands of rows on all cores.
        val band = 16
        parallelRows((h + band - 1) / band) { b0, b1 -> for (b in b0 until b1) {
            if (stop.get()) return@parallelRows
            if (cancelled()) { stop.set(true); return@parallelRows }
            NativeEngine.noiseRows(px, w, b * band, minOf(h, (b + 1) * band), inv, type, octaves, k, seed)
        } }
        return !stop.get()
    }
    parallelRows(h) { y0, y1 -> for (y in y0 until y1) {
        if (stop.get()) return@parallelRows
        if (y and 31 == 0 && cancelled()) { stop.set(true); return@parallelRows }
        for (x in 0 until w) {
            val i = y * w + x
            val c = px[i]
            if (c ushr 24 == 0) continue
            val n = noiseAt(x * inv, y * inv, type, octaves, seed)
            fun ch(shift: Int): Int {
                val b = ((c shr shift) and 255) / 255f
                val o = if (b < .5f) 2 * b * n else 1 - 2 * (1 - b) * (1 - n)
                return ((b + (o - b) * k) * 255f).roundToInt().coerceIn(0, 255)
            }
            px[i] = (c and -0x1000000) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    } }
    return !stop.get()
}

/** Bloom step 1: the bright parts (above [threshold] 0..1, softly), opaque on black. */
internal fun brightPass(px: IntArray, threshold: Float): IntArray {
    val t = threshold.coerceIn(0f, .95f)
    return IntArray(px.size) { i ->
        val c = px[i]
        val a = (c ushr 24) / 255f
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        val l = (r * 54 + g * 183 + b * 19) shr 8
        val e = ((l / 255f - t) / (1 - t)).coerceIn(0f, 1f)
        val f = e * e * (3 - 2 * e) * a
        (0xff shl 24) or ((r * f).toInt() shl 16) or ((g * f).toInt() shl 8) or (b * f).toInt()
    }
}

/** Bloom step 2: screen the blurred glow over the pixels; [burn] pushes the glow to white. It may spill into empty areas. */
internal fun bloomCombine(px: IntArray, glow: IntArray, amount: Float, burn: Float) {
    val k = (amount / 100f).coerceIn(0f, 1f) * 2f
    val white = (burn / 100f).coerceIn(0f, 1f)
    for (i in px.indices) {
        val g0 = glow[i]
        var gr = ((g0 shr 16) and 255) * k; var gg = ((g0 shr 8) and 255) * k; var gb = (g0 and 255) * k
        val gl = maxOf(gr, gg, gb).coerceAtMost(255f)
        gr += (gl - gr) * white; gg += (gl - gg) * white; gb += (gl - gb) * white
        gr = gr.coerceAtMost(255f); gg = gg.coerceAtMost(255f); gb = gb.coerceAtMost(255f)
        val c = px[i]
        val a = c ushr 24
        if (a == 0 && gl < 1f) continue
        fun screen(base: Int, add: Float) = (255 - (255 - base) * (255 - add) / 255f).roundToInt().coerceIn(0, 255)
        val na = maxOf(a, gl.roundToInt())
        if (a == 0) { px[i] = (na shl 24) or (screen(0, gr) shl 16) or (screen(0, gg) shl 8) or screen(0, gb); continue }
        px[i] = (na shl 24) or (screen((c shr 16) and 255, gr) shl 16) or (screen((c shr 8) and 255, gg) shl 8) or screen(c and 255, gb)
    }
}

/** Glitch in place: 0 Artifact, 1 Wave, 2 Signal, 3 Diverge. [block] is the block size in pixels. */
internal fun glitch(px: IntArray, w: Int, h: Int, mode: Int, amount: Float, block: Float, seed: Int) {
    val k = (amount / 100f).coerceIn(0f, 1f)
    if (k <= 0f) return
    val src = px.copyOf()
    val b = block.coerceAtLeast(2f)
    fun at(x: Int, y: Int) = src[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
    parallelRows(h) { y0, y1 -> for (y in y0 until y1) {
        val band = (y / b).toInt()
        var dx = 0f
        var split = 0f
        var dim = 1f
        when (mode) {
            0 -> if (hash01(band, 0, seed) < k * .6f) {
                dx = (hash01(band, 1, seed) - .5f) * 8f * b * k
                split = b * .5f * k
            }
            1 -> { dx = kotlin.math.sin(y / (b * 2f) * 6.2832f + seed) * b * 2f * k; split = b * .25f * k }
            2 -> {
                val thin = (y / (b * .5f)).toInt()
                if (hash01(thin, 3, seed) < k * .5f) dx = (hash01(thin, 4, seed) - .5f) * 6f * b * k
                if ((y / maxOf(1f, b / 6f)).toInt() % 2 == 0) dim = 1f - .25f * k
            }
            else -> {
                split = b * 1.5f * k
                if ((y / maxOf(1f, b / 5f)).toInt() % 2 == 0) dim = 1f - .2f * k
            }
        }
        for (x in 0 until w) {
            var ox = dx
            if (mode == 0) {
                val bx = (x / (b * 2f)).toInt()
                if (hash01(bx, band, seed + 7) < k * .25f) ox += (hash01(bx, band, seed + 9) - .5f) * b * 3f
            }
            val sx = (x - ox).roundToInt()
            val g = at(sx, y)
            val r = at((sx + split).roundToInt(), y)
            val bl = at((sx - split).roundToInt(), y)
            val a = maxOf(g ushr 24, r ushr 24, bl ushr 24)
            var rr = (r shr 16) and 255; var gg = (g shr 8) and 255; var bb = bl and 255
            if (dim < 1f) { rr = (rr * dim).toInt(); gg = (gg * dim).toInt(); bb = (bb * dim).toInt() }
            if (mode == 2 && hash01(x, y, seed + 11) < .015f * k) { rr = 255; gg = 255; bb = 255 }
            px[y * w + x] = if (a == 0) 0 else (a shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
    } }
}

/**
 * One halftone screen: a dot grid at an angle, with every cell's dot radius (and color) worked out once
 * from the cell's center, so each pixel only measures its distance to the dot.
 */
private class DotGrid(angle: Float, private val size: Float, w: Int, h: Int, src: IntArray, ink: (Int) -> Float) {
    private val c = cos(angle)
    private val s = sin(angle)
    private val u0: Int
    private val v0: Int
    private val nv: Int
    val radius: FloatArray
    val color: IntArray

    init {
        val us = floatArrayOf(0f, w * c, h * s, w * c + h * s).map { it / size }
        val vs = floatArrayOf(0f, -w * s, h * c, -w * s + h * c).map { it / size }
        u0 = kotlin.math.floor(us.minOrNull()!!).toInt() - 1
        v0 = kotlin.math.floor(vs.minOrNull()!!).toInt() - 1
        val nu = kotlin.math.ceil(us.maxOrNull()!!).toInt() + 2 - u0
        nv = kotlin.math.ceil(vs.maxOrNull()!!).toInt() + 2 - v0
        radius = FloatArray(nu * nv)
        color = IntArray(nu * nv)
        for (iu in 0 until nu) for (iv in 0 until nv) {
            val cu = iu + u0 + .5f
            val cv = iv + v0 + .5f
            val x = ((cu * c - cv * s) * size).roundToInt().coerceIn(0, w - 1)
            val y = ((cu * s + cv * c) * size).roundToInt().coerceIn(0, h - 1)
            val sample = src[y * w + x]
            radius[iu * nv + iv] = sqrt(ink(sample).coerceIn(0f, 1f)) * .7071f
            color[iu * nv + iv] = sample
        }
    }

    /** Ink coverage 0..1 at pixel (x, y), anti-aliased. */
    fun cover(x: Int, y: Int): Float {
        val u = (x * c + y * s) / size
        val v = (-x * s + y * c) / size
        val iu = kotlin.math.floor(u).toInt()
        val iv = kotlin.math.floor(v).toInt()
        val du = u - iu - .5f
        val dv = v - iv - .5f
        return ((radius[(iu - u0) * nv + (iv - v0)] - sqrt(du * du + dv * dv)) * size + .5f).coerceIn(0f, 1f)
    }

    /** The color at the center of the cell holding pixel (x, y). */
    fun colorAt(x: Int, y: Int): Int {
        val iu = kotlin.math.floor((x * c + y * s) / size).toInt()
        val iv = kotlin.math.floor((-x * s + y * c) / size).toInt()
        return color[(iu - u0) * nv + (iv - v0)]
    }
}

private fun luma(q: Int) = (((q shr 16) and 255) * 54 + ((q shr 8) and 255) * 183 + (q and 255) * 19 shr 8) / 255f

/** Halftone in place: 0 Full Color (CMY dots), 1 Screen Print (colored dots), 2 Newspaper (black dots). */
internal fun halftone(px: IntArray, w: Int, h: Int, mode: Int, cell: Float, mix: Float) {
    val k = mix.coerceIn(0f, 1f)
    if (k <= 0f) return
    val size = cell.coerceAtLeast(3f)
    val src = px.copyOf()
    val grids = when (mode) {
        0 -> listOf(
            DotGrid(.2618f, size, w, h, src) { 1f - ((it shr 16) and 255) / 255f },
            DotGrid(1.309f, size, w, h, src) { 1f - ((it shr 8) and 255) / 255f },
            DotGrid(0f, size, w, h, src) { 1f - (it and 255) / 255f })
        1 -> listOf(DotGrid(.7854f, size, w, h, src) { (1f - luma(it)) * .85f + .15f })
        else -> listOf(DotGrid(.7854f, size, w, h, src) { 1f - luma(it) })
    }
    parallelRows(h) { y0, y1 ->
        val mine = grids
        for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x
            val c = src[i]
            if (c ushr 24 == 0) continue
            val r: Float; val g: Float; val b: Float
            when (mode) {
                0 -> { r = 255 * (1 - mine[0].cover(x, y)); g = 255 * (1 - mine[1].cover(x, y)); b = 255 * (1 - mine[2].cover(x, y)) }
                1 -> {
                    val grid = mine[0]
                    val cov = grid.cover(x, y)
                    val center = grid.colorAt(x, y)
                    r = 255 + (((center shr 16) and 255) - 255) * cov
                    g = 255 + (((center shr 8) and 255) - 255) * cov
                    b = 255 + ((center and 255) - 255) * cov
                }
                else -> { val v = 255 * (1 - mine[0].cover(x, y)) * .96f + 8; r = v; g = v; b = v * .94f }
            }
            fun ch(shift: Int, value: Float): Int {
                val base = (c shr shift) and 255
                return (base + (value - base) * k).roundToInt().coerceIn(0, 255)
            }
            px[i] = (c and -0x1000000) or (ch(16, r) shl 16) or (ch(8, g) shl 8) or ch(0, b)
        }
    }
}

/**
 * Chromatic aberration in place: red and blue are pulled apart by [shift] pixels. Mode 0 Perspective:
 * away from / toward (cx, cy). Mode 1 Displace: along [angle] degrees.
 */
internal fun chromatic(px: IntArray, w: Int, h: Int, mode: Int, shift: Float, angle: Float, cx: Float, cy: Float) {
    if (shift < .3f) return
    premultiplyPixels(px)
    val src = px.copyOf()
    fun at(x: Float, y: Float) = src[y.roundToInt().coerceIn(0, h - 1) * w + x.roundToInt().coerceIn(0, w - 1)]
    val far = maxOf(kotlin.math.hypot(cx, cy), kotlin.math.hypot(w - cx, cy), kotlin.math.hypot(cx, h - cy),
        kotlin.math.hypot(w - cx, h - cy)).coerceAtLeast(1f)
    val rad = Math.toRadians(angle.toDouble())
    val dxs = (cos(rad) * shift).toFloat(); val dys = (sin(rad) * shift).toFloat()
    parallelRows(h) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) {
        val r: Int; val b: Int
        if (mode == 0) {
            val k = shift / far
            r = at(cx + (x - cx) * (1 - k), cy + (y - cy) * (1 - k))
            b = at(cx + (x - cx) * (1 + k), cy + (y - cy) * (1 + k))
        } else {
            r = at(x - dxs, y - dys)
            b = at(x + dxs, y + dys)
        }
        val g = src[y * w + x]
        val ar = r ushr 24; val ag = g ushr 24; val ab = b ushr 24
        // Premultiplied channels from three places; alpha is the strongest so a colored fringe can show.
        val a = maxOf(ar, ag, ab)
        px[y * w + x] = (a shl 24) or (((r shr 16) and 255).coerceAtMost(a) shl 16) or
            (((g shr 8) and 255).coerceAtMost(a) shl 8) or (b and 255).coerceAtMost(a)
    } }
    unpremultiplyPixels(px)
}

internal fun premultiplyPixels(px: IntArray) {
    for (i in px.indices) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        px[i] = if (a == 0) 0 else (a shl 24) or ((((c shr 16) and 255) * a + 127) / 255 shl 16) or
            ((((c shr 8) and 255) * a + 127) / 255 shl 8) or (((c and 255) * a + 127) / 255)
    }
}

internal fun unpremultiplyPixels(px: IntArray) {
    for (i in px.indices) {
        val c = px[i]; val a = c ushr 24
        if (a == 255) continue
        if (a == 0) { px[i] = 0; continue }
        val r = ((((c shr 16) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val g = ((((c shr 8) and 255) * 255 + a / 2) / a).coerceAtMost(255)
        val b = (((c and 255) * 255 + a / 2) / a).coerceAtMost(255)
        px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Liquify brushes. */
internal enum class LiquifyMode(val label: String) {
    PUSH("Push"), TWIRL_RIGHT("Twirl ↻"), TWIRL_LEFT("Twirl ↺"), PINCH("Pinch"), EXPAND("Expand"), RECONSTRUCT("Reconstruct")
}

/**
 * A Liquify warp: for every pixel of a working copy (w × h), where to read the original from, as an
 * offset in pixels. Brush dabs change the offsets near the brush; the same field, scaled, warps the
 * full-size layer on Apply.
 */
internal class LiquifyField(val w: Int, val h: Int) {
    val dx = FloatArray(w * h)
    val dy = FloatArray(w * h)
    var touched = false
        private set

    fun clear() { dx.fill(0f); dy.fill(0f); touched = false }

    /**
     * One dab at (cx, cy) with radius [r], strength 0..1 and, for Push, the brush motion (vx, vy).
     * Returns the changed area as [x0, y0, x1, y1) or null.
     */
    fun dab(mode: LiquifyMode, cx: Float, cy: Float, r: Float, strength: Float, vx: Float, vy: Float): IntArray? {
        if (r < 1f || strength <= 0f) return null
        val x0 = (cx - r).toInt().coerceIn(0, w); val x1 = (cx + r + 1).toInt().coerceIn(0, w)
        val y0 = (cy - r).toInt().coerceIn(0, h); val y1 = (cy + r + 1).toInt().coerceIn(0, h)
        if (x0 >= x1 || y0 >= y1) return null
        val r2 = r * r
        val angle = .35f * strength * (if (mode == LiquifyMode.TWIRL_LEFT) -1 else 1)
        for (y in y0 until y1) for (x in x0 until x1) {
            val ox = x - cx; val oy = y - cy
            val d2 = ox * ox + oy * oy
            if (d2 >= r2) continue
            val t = 1f - d2 / r2
            val f = t * t
            val i = y * w + x
            when (mode) {
                LiquifyMode.PUSH -> { dx[i] -= vx * f * strength; dy[i] -= vy * f * strength }
                LiquifyMode.TWIRL_RIGHT, LiquifyMode.TWIRL_LEFT -> {
                    val a = angle * f
                    val c = cos(a); val s = sin(a)
                    dx[i] += (ox * c - oy * s) - ox
                    dy[i] += (ox * s + oy * c) - oy
                }
                LiquifyMode.PINCH -> { dx[i] += ox * f * strength * .12f; dy[i] += oy * f * strength * .12f }
                LiquifyMode.EXPAND -> { dx[i] -= ox * f * strength * .12f; dy[i] -= oy * f * strength * .12f }
                LiquifyMode.RECONSTRUCT -> { val k = 1f - f * strength * .5f; dx[i] *= k; dy[i] *= k }
            }
        }
        touched = true
        return intArrayOf(x0, y0, x1, y1)
    }

    /** Warp [src] (premultiplied, w × h) into [out] over the area [x0, y0, x1, y1). */
    fun render(src: IntArray, out: IntArray, x0: Int, y0: Int, x1: Int, y1: Int) {
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            out[i] = bilinear(src, w, h, x + dx[i], y + dy[i])
        }
    }

    /** The warp applied to a full-size layer ([px] unpremultiplied, width × height), in place. */
    fun warp(px: IntArray, width: Int, height: Int, keepAlpha: Boolean) {
        val src = px.copyOf()
        premultiplyPixels(src)
        val sx = w.toFloat() / width
        val sy = h.toFloat() / height
        parallelRows(height) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until width) {
                val fx = (x * sx).coerceAtMost(w - 1f)
                val fy = (y * sy).coerceAtMost(h - 1f)
                val ox = sampleField(dx, fx, fy) / sx
                val oy = sampleField(dy, fx, fy) / sy
                val i = y * width + x
                val c = bilinear(src, width, height, x + ox, y + oy)
                px[i] = if (keepAlpha) {
                    // Alpha lock: keep the transparency, take the warped color.
                    val a = c ushr 24
                    val keep = px[i] ushr 24
                    if (a == 0 || keep == 0) 0 else {
                        val r = ((((c shr 16) and 255) * 255 + a / 2) / a).coerceAtMost(255)
                        val g = ((((c shr 8) and 255) * 255 + a / 2) / a).coerceAtMost(255)
                        val b = (((c and 255) * 255 + a / 2) / a).coerceAtMost(255)
                        (keep shl 24) or (r shl 16) or (g shl 8) or b
                    }
                } else c
            }
        }
        if (!keepAlpha) unpremultiplyPixels(px)
    }

    private fun sampleField(f: FloatArray, x: Float, y: Float): Float {
        val xi = x.toInt().coerceIn(0, w - 1); val yi = y.toInt().coerceIn(0, h - 1)
        val x2 = (xi + 1).coerceAtMost(w - 1); val y2 = (yi + 1).coerceAtMost(h - 1)
        val tx = x - xi; val ty = y - yi
        val a = f[yi * w + xi]; val b = f[yi * w + x2]; val c = f[y2 * w + xi]; val d = f[y2 * w + x2]
        return (a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty
    }
}

/** Bilinear sample of premultiplied ARGB at (x, y), clamped to the edges. */
internal fun bilinear(src: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
    val cx = x.coerceIn(0f, w - 1f); val cy = y.coerceIn(0f, h - 1f)
    val xi = cx.toInt(); val yi = cy.toInt()
    val x2 = (xi + 1).coerceAtMost(w - 1); val y2 = (yi + 1).coerceAtMost(h - 1)
    val tx = ((cx - xi) * 256).toInt(); val ty = ((cy - yi) * 256).toInt()
    val a = src[yi * w + xi]; val b = src[yi * w + x2]; val c = src[y2 * w + xi]; val d = src[y2 * w + x2]
    var out = 0
    var shift = 0
    while (shift <= 24) {
        val pa = (a ushr shift) and 255; val pb = (b ushr shift) and 255
        val pc = (c ushr shift) and 255; val pd = (d ushr shift) and 255
        val top = pa * (256 - tx) + pb * tx
        val bottom = pc * (256 - tx) + pd * tx
        out = out or (((top * (256 - ty) + bottom * ty) ushr 16) shl shift)
        shift += 8
    }
    return out
}


/** Pencil mode: [effect] becomes original + (effect − original) × mask alpha, per pixel. */
internal fun blendByMask(original: IntArray, effect: IntArray, mask: IntArray) {
    parallelRows(effect.size) { i0, i1 ->
        for (i in i0 until i1) {
            val m = mask[i] ushr 24
            if (m == 255) continue
            val o = original[i]
            if (m == 0) { effect[i] = o; continue }
            val e = effect[i]
            var out = 0
            var shift = 0
            while (shift <= 24) {
                val a = (o ushr shift) and 255
                val b = (e ushr shift) and 255
                out = out or (((a * (255 - m) + b * m + 127) / 255) shl shift)
                shift += 8
            }
            effect[i] = out
        }
    }
}
