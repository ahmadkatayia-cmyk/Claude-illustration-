package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** The shape stamped at every dab, drawn in code (never copied from another app). */
internal enum class StampShape { HARD, SOFT, CHALK, BRISTLE, ROUGH, SPECKLE, GRUNGE, FLAT,
    HATCH, SPONGE, DOTS, CLOUD, BLADES, SPARKLE, LEAF, RAIN,
    // 0.101: Decor, Hair & Fur, Grunge. Appended only: brush files store the shape's position.
    HEART, STAR, FLOWER, DIAMOND, STRANDS, FUR, SCRATCH, SPLATTER }

/** Paper texture that shows through the stroke, fixed to the canvas (it does not slide with the brush). */
internal enum class GrainKind { NONE, PAPER, CANVAS, COARSE, WATERCOLOR }

/** How each dab is turned. */
internal enum class StampAngle { NONE, FOLLOW, FIXED_45, RANDOM }

/**
 * A library brush: everything about how it paints. Values are fixed once released, because strokes
 * store only the brush's id and are redrawn from it (a changed brush gets a new id).
 */
internal data class LibraryBrush(
    val shape: StampShape,
    /** Dab spacing as a fraction of the dab diameter. */
    val spacing: Float,
    /** Width at no pressure, as a fraction of full width. */
    val minSize: Float = .1f,
    /** Pressure response: 1 = linear, below 1 = full width sooner. */
    val pressureGamma: Float = 1f,
    /** Opacity of each dab (dabs build up where they overlap). */
    val flow: Float = 1f,
    /** How much pressure lowers flow at a light touch (0 = not at all). */
    val pressureFlow: Float = 0f,
    val sizeJitter: Float = 0f,
    /** Random offset of each dab, as a fraction of its radius. */
    val scatter: Float = 0f,
    val angle: StampAngle = StampAngle.NONE,
    /** Height of the stamp relative to its width (1 = round). */
    val roundness: Float = 1f,
    val grain: GrainKind = GrainKind.NONE,
    /** Grain tile size in canvas pixels. */
    val grainScale: Float = 1f,
    /** Added to the stamp's turn (a flat brush is held across its stroke). */
    val angleOffset: Float = 0f
) {
    /** The ranges Brush Studio offers; files are checked against them. */
    fun valid() = spacing.isFinite() && spacing in .02f..2f && minSize in 0f..1f && pressureGamma in .25f..4f &&
        flow in .01f..1f && pressureFlow in 0f..1f && sizeJitter in 0f..1f && scatter in 0f..3f &&
        roundness in .1f..1f && grainScale in .25f..4f && angleOffset in -180f..180f

    /** Width at [force], as a fraction of full width. */
    fun width(force: Float): Float {
        val f = force.coerceIn(0f, 1f)
        return minSize + (1f - minSize) * Math.pow(f.toDouble(), pressureGamma.toDouble()).toFloat()
    }

    /** How far a dab can reach from its point, in point radii (scatter, plus a rotated square stamp). */
    val reach: Float get() = (1f + scatter) * if (angle == StampAngle.NONE) 1f else 1.42f

    fun write(out: java.io.DataOutputStream) {
        out.writeByte(shape.ordinal); out.writeFloat(spacing); out.writeFloat(minSize); out.writeFloat(pressureGamma)
        out.writeFloat(flow); out.writeFloat(pressureFlow); out.writeFloat(sizeJitter); out.writeFloat(scatter)
        out.writeByte(angle.ordinal); out.writeFloat(roundness); out.writeByte(grain.ordinal)
        out.writeFloat(grainScale); out.writeFloat(angleOffset)
    }

    companion object {
        fun read(input: java.io.DataInputStream): LibraryBrush {
            val shape = StampShape.entries[input.readUnsignedByte().also { require(it < StampShape.entries.size) }]
            val spacing = input.readFloat(); val minSize = input.readFloat(); val gamma = input.readFloat()
            val flow = input.readFloat(); val pressureFlow = input.readFloat(); val jitter = input.readFloat()
            val scatter = input.readFloat()
            val angle = StampAngle.entries[input.readUnsignedByte().also { require(it < StampAngle.entries.size) }]
            val roundness = input.readFloat()
            val grain = GrainKind.entries[input.readUnsignedByte().also { require(it < GrainKind.entries.size) }]
            val brush = LibraryBrush(shape, spacing, minSize, gamma, flow, pressureFlow, jitter, scatter, angle,
                roundness, grain, input.readFloat(), input.readFloat())
            require(brush.valid())
            return brush
        }
    }
}

/** A set in the brush library. */
internal enum class BrushSet(val label: String) {
    SKETCHING("Sketching"), INKING("Inking"), DRAWING("Drawing"), PAINTING("Painting"), ARTISTIC("Artistic"),
    CALLIGRAPHY("Calligraphy"), AIRBRUSHING("Airbrushing"), SPRAYPAINTS("Spraypaints"), CHARCOALS("Charcoals"),
    TEXTURES("Textures"), ELEMENTS("Elements"), DECOR("Decor"), HAIR("Hair & Fur"), GRUNGE("Grunge"),
    CLASSIC("Classic")
}

internal object BrushStamps {
    const val SIZE = 128
    private val stamps = HashMap<StampShape, Bitmap>()
    private val grains = HashMap<GrainKind, Bitmap>()

    @Synchronized fun stamp(shape: StampShape): Bitmap = stamps.getOrPut(shape) { makeStamp(shape) }
    @Synchronized fun grain(kind: GrainKind): Bitmap? = if (kind == GrainKind.NONE) null else grains.getOrPut(kind) { makeGrain(kind) }
    private val stampBytes = HashMap<StampShape, ByteArray>()
    private val grainBytes = HashMap<GrainKind, ByteArray>()
    /** The stamp's 128 × 128 alpha bytes (for the C++ dabs). */
    @Synchronized fun stampAlpha(shape: StampShape): ByteArray = stampBytes.getOrPut(shape) {
        ByteArray(SIZE * SIZE).also { stamp(shape).copyPixelsToBuffer(java.nio.ByteBuffer.wrap(it)) }
    }
    /** The grain tile's alpha bytes, or null for no grain. */
    @Synchronized fun grainAlpha(kind: GrainKind): ByteArray? = if (kind == GrainKind.NONE) null else grainBytes.getOrPut(kind) {
        val tile = grain(kind)!!
        val px = IntArray(SIZE * SIZE)
        tile.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        ByteArray(SIZE * SIZE) { (px[it] ushr 24).toByte() }
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695040
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xffff) / 65535f
    }

    private fun noise(x: Float, y: Float, seed: Int): Float {
        val xi = floor(x).toInt(); val yi = floor(y).toInt()
        val xf = x - xi; val yf = y - yi
        val u = xf * xf * (3 - 2 * xf); val v = yf * yf * (3 - 2 * yf)
        val a = hash(xi, yi, seed); val b = hash(xi + 1, yi, seed)
        val c = hash(xi, yi + 1, seed); val d = hash(xi + 1, yi + 1, seed)
        val top = a + (b - a) * u
        return top + (c + (d - c) * u - top) * v
    }

    private fun fbm(x: Float, y: Float, seed: Int, octaves: Int): Float {
        var sum = 0f; var amp = 1f; var f = 1f; var total = 0f
        repeat(octaves) { o -> sum += noise(x * f, y * f, seed + o) * amp; total += amp; amp *= .5f; f *= 2f }
        return sum / total
    }

    private fun makeStamp(shape: StampShape): Bitmap {
        val n = SIZE
        val alpha = ByteArray(n * n)
        val c = (n - 1) / 2f
        // Bristles: a band of small soft tips.
        val bristles = if (shape == StampShape.BRISTLE) List(26) { k ->
            val a = hash(k, 1, 77) * 2 * PI.toFloat()
            val r = sqrt(hash(k, 2, 77)) * .78f
            floatArrayOf(cos(a) * r, sin(a) * r * .55f, .16f + .12f * hash(k, 3, 77), .55f + .45f * hash(k, 4, 77))
        } else emptyList()
        // Hair: thin strands across the stamp; drawn along the stroke they become continuous hairs.
        val strands = if (shape == StampShape.STRANDS) List(16) { k ->
            floatArrayOf((hash(k, 1, 131) - .5f) * 1.5f, .012f + .022f * hash(k, 2, 131), .45f + .55f * hash(k, 3, 131))
        } else emptyList()
        // Fur: short tapered tufts leaning up, rooted all over the stamp.
        val tufts = if (shape == StampShape.FUR) List(60) { k ->
            val a = hash(k, 1, 151) * 2 * PI.toFloat(); val r = sqrt(hash(k, 2, 151)) * .7f
            val lean = (hash(k, 3, 151) - .5f) * 1.2f
            val len = .22f + .25f * hash(k, 4, 151)
            val bx = cos(a) * r; val by = sin(a) * r * .8f + .15f
            floatArrayOf(bx, by, bx + sin(lean) * len, by - cos(lean) * len, .018f + .012f * hash(k, 5, 151), .5f + .5f * hash(k, 6, 151))
        } else emptyList()
        // Scratches: a few thin straight marks at random angles.
        val scratches = if (shape == StampShape.SCRATCH) List(7) { k ->
            val a = hash(k, 1, 171) * PI.toFloat(); val half = .3f + .55f * hash(k, 2, 171)
            val cx = (hash(k, 3, 171) - .5f) * .8f; val cy = (hash(k, 4, 171) - .5f) * .8f
            floatArrayOf(cx - cos(a) * half, cy - sin(a) * half, cx + cos(a) * half, cy + sin(a) * half,
                .008f + .014f * hash(k, 5, 171), .55f + .45f * hash(k, 6, 171))
        } else emptyList()
        // Splatter drops around the main blob.
        val drops = if (shape == StampShape.SPLATTER) List(16) { k ->
            val a = hash(k, 1, 191) * 2 * PI.toFloat(); val r = .5f + .42f * hash(k, 2, 191)
            floatArrayOf(cos(a) * r, sin(a) * r, .025f + .07f * hash(k, 3, 191) * hash(k, 4, 191))
        } else emptyList()
        fun segment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Pair<Float, Float> {
            val vx = bx - ax; val vy = by - ay
            val t = (((px - ax) * vx + (py - ay) * vy) / (vx * vx + vy * vy)).coerceIn(0f, 1f)
            val ex = px - ax - vx * t; val ey = py - ay - vy * t
            return sqrt(ex * ex + ey * ey) to t
        }
        for (y in 0 until n) for (x in 0 until n) {
            val dx = (x - c) / c; val dy = (y - c) / c
            val d = sqrt(dx * dx + dy * dy)
            val v = when (shape) {
                StampShape.HARD -> ((1f - d) * c * .9f).coerceIn(0f, 1f)
                StampShape.SOFT -> if (d >= 1f) 0f else exp(-d * d * 4.5f) * (1f - d * d)
                StampShape.CHALK -> {
                    val edge = ((1f - d) * 6f).coerceIn(0f, 1f)
                    val tex = fbm(x / 9f, y / 9f, 11, 3)
                    (edge * ((tex - .32f) * 2.6f).coerceIn(0f, 1f))
                }
                StampShape.ROUGH -> {
                    val a = kotlin.math.atan2(dy, dx)
                    val rim = .82f + .18f * fbm(a * 3f + 10f, 0f, 5, 3)
                    ((rim - d) * 14f).coerceIn(0f, 1f)
                }
                StampShape.SPECKLE -> if (d >= 1f) 0f else {
                    val cell = hash(x / 6, y / 6, 31)
                    if (cell > .55f && hash(x, y, 9) > .25f) (1f - d * d) else 0f
                }
                StampShape.GRUNGE -> if (d >= 1f) 0f else {
                    val t = fbm(x / 14f, y / 14f, 3, 4)
                    ((t - .42f) * 3.2f).coerceIn(0f, 1f) * (1f - d * d)
                }
                StampShape.FLAT -> {
                    // A flat brush: wide, thin, with streaks along its width.
                    val inside = ((1f - kotlin.math.abs(dx)) * 8f).coerceIn(0f, 1f) * ((.35f - kotlin.math.abs(dy)) * 18f).coerceIn(0f, 1f)
                    inside * (.7f + .3f * hash(x / 3, 0, 21))
                }
                StampShape.HATCH -> {
                    val edge = ((1f - d) * 8f).coerceIn(0f, 1f)
                    val f = ((dx - dy) * 5f).let { it - floor(it) }
                    edge * ((.16f - kotlin.math.abs(f - .5f)) * 30f + .5f).coerceIn(0f, 1f)
                }
                StampShape.SPONGE -> if (d >= 1f) 0f else {
                    val t = fbm(x / 7f, y / 7f, 23, 3)
                    ((t - .47f) * 9f).coerceIn(0f, 1f) * ((1f - d) * 5f).coerceIn(0f, 1f)
                }
                StampShape.DOTS -> if (d >= 1f) 0f else {
                    val gx = (x % 16) - 7.5f; val gy = (y % 16) - 7.5f
                    ((5f - sqrt(gx * gx + gy * gy)) * .9f).coerceIn(0f, 1f)
                }
                StampShape.CLOUD -> if (d >= 1f) 0f else {
                    val t = fbm(x / 22f, y / 22f, 61, 4)
                    (exp(-d * d * 3f) * (.35f + t)).coerceIn(0f, 1f) * (1f - d * d)
                }
                StampShape.BLADES -> {
                    // Blades of grass growing up from the bottom middle.
                    var m = 0f
                    for (k in 0 until 7) {
                        val lean = (hash(k, 5, 91) - .5f) * 1.1f
                        val tall = .55f + .45f * hash(k, 6, 91)
                        val t = ((1f - dy) / 2f / tall)
                        if (t < 0f || t > 1f) continue
                        val bx = (hash(k, 7, 91) - .5f) * .5f + lean * t * t
                        val wdt = .07f * (1f - t)
                        m = maxOf(m, ((wdt - kotlin.math.abs(dx - bx)) * c * .8f).coerceIn(0f, 1f))
                    }
                    m
                }
                StampShape.SPARKLE -> {
                    val ax = kotlin.math.abs(dx); val ay = kotlin.math.abs(dy)
                    val ray = maxOf(exp(-ay * ay * 900f) * (1f - ax).coerceAtLeast(0f), exp(-ax * ax * 900f) * (1f - ay).coerceAtLeast(0f))
                    (ray + exp(-d * d * 30f)).coerceIn(0f, 1f)
                }
                StampShape.LEAF -> {
                    val half = .42f * (1f - dx * dx).coerceAtLeast(0f)
                    val inside = ((half - kotlin.math.abs(dy)) * c * .5f).coerceIn(0f, 1f)
                    val rib = if (kotlin.math.abs(dy) < .025f && kotlin.math.abs(dx) < .9f) .55f else 1f
                    inside * rib
                }
                StampShape.RAIN -> {
                    val t = ((1f - dy) / 2f).coerceIn(0f, 1f)
                    ((.04f * t + .008f - kotlin.math.abs(dx)) * c).coerceIn(0f, 1f) * t
                }
                StampShape.HEART -> {
                    // Two round lobes and a kite down to the point, its sides tangent to the lobes.
                    val lobes = maxOf(.44f - sqrt((dx + .4f) * (dx + .4f) + (dy + .2f) * (dy + .2f)),
                        .44f - sqrt((dx - .4f) * (dx - .4f) + (dy + .2f) * (dy + .2f)))
                    fun edge(ax: Float, ay: Float, bx: Float, by: Float): Float {
                        val nx = ay - by; val ny = bx - ax
                        return ((dx - ax) * nx + (dy - ay) * ny) / sqrt(nx * nx + ny * ny)
                    }
                    val kite = minOf(minOf(edge(-.727f, .095f, 0f, -.25f), edge(0f, -.25f, .727f, .095f)),
                        minOf(edge(.727f, .095f, 0f, .9f), edge(0f, .9f, -.727f, .095f)))
                    (maxOf(lobes, kite) * c * .9f).coerceIn(0f, 1f)
                }
                StampShape.STAR -> {
                    val a = kotlin.math.atan2(dx, -dy).let { if (it < 0) it + 2 * PI.toFloat() else it }
                    val t = (a / (2 * PI.toFloat() / 5f)).let { it - floor(it) }
                    val tri = kotlin.math.abs(t - .5f) * 2f
                    val r = .4f + .55f * tri * tri
                    ((r - d) * c * .55f).coerceIn(0f, 1f)
                }
                StampShape.FLOWER -> {
                    val a = kotlin.math.atan2(dy, dx)
                    val r = .42f + .5f * kotlin.math.abs(cos(a * 2.5f))
                    val petal = ((r - d) * c * .5f).coerceIn(0f, 1f)
                    if (d < .17f) petal * .45f else petal
                }
                StampShape.DIAMOND -> ((.95f - (kotlin.math.abs(dx) + kotlin.math.abs(dy) * 1.7f)) * c * .45f).coerceIn(0f, 1f)
                StampShape.STRANDS -> {
                    val ends = ((1f - kotlin.math.abs(dx)) * 5f).coerceIn(0f, 1f)
                    var m = 0f
                    for (h in strands) m = maxOf(m, ((h[1] - kotlin.math.abs(dy - h[0])) * c * 1.2f).coerceIn(0f, 1f) * h[2])
                    m * ends
                }
                StampShape.FUR -> {
                    var m = 0f
                    for (f in tufts) {
                        val (dist, t) = segment(dx, dy, f[0], f[1], f[2], f[3])
                        val w = f[4] * (1f - t)
                        m = maxOf(m, ((w - dist) * c * 1.1f).coerceIn(0f, 1f) * f[5])
                    }
                    m
                }
                StampShape.SCRATCH -> {
                    var m = 0f
                    for (sc in scratches) {
                        val (dist, t) = segment(dx, dy, sc[0], sc[1], sc[2], sc[3])
                        val taper = (1f - kotlin.math.abs(t - .5f) * 2f).coerceIn(0f, 1f)
                        m = maxOf(m, ((sc[4] * (.3f + .7f * taper) - dist) * c * 1.4f).coerceIn(0f, 1f) * sc[5])
                    }
                    m * ((1f - d) * 8f).coerceIn(0f, 1f)
                }
                StampShape.SPLATTER -> {
                    val a = kotlin.math.atan2(dy, dx)
                    val rim = .34f + .14f * fbm(cos(a) * 2f + 5f, sin(a) * 2f + 5f, 201, 3)
                    var m = ((rim - d) * c * .5f).coerceIn(0f, 1f)
                    for (dr in drops) {
                        val ex = dx - dr[0]; val ey = dy - dr[1]
                        m = maxOf(m, ((dr[2] - sqrt(ex * ex + ey * ey)) * c * .6f).coerceIn(0f, 1f))
                    }
                    m
                }
                StampShape.BRISTLE -> {
                    var m = 0f
                    for (b in bristles) {
                        val bx = dx - b[0]; val by = dy - b[1]
                        val dd = (bx * bx + by * by) / (b[2] * b[2])
                        if (dd < 1f) m = maxOf(m, (1f - dd) * b[3])
                    }
                    m
                }
            }
            alpha[y * n + x] = (v.coerceIn(0f, 1f) * 255).toInt().toByte()
        }
        return Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8).also { it.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(alpha)) }
    }

    /** A white, repeatable tile whose alpha is the texture (tinted by the brush color when drawn). */
    private fun makeGrain(kind: GrainKind): Bitmap {
        val n = SIZE
        val px = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val v = when (kind) {
                GrainKind.PAPER -> {
                    // Tileable: noise on a torus.
                    val a = x * 2 * PI / n; val b = y * 2 * PI / n
                    val t = fbm((cos(a) * 6 + 10).toFloat(), (sin(a) * 6 + sin(b) * 4 + 10).toFloat(), 41, 4) * .6f +
                        hash(x, y, 13) * .4f
                    (.25f + t).coerceIn(0f, 1f)
                }
                GrainKind.CANVAS -> {
                    val weave = (sin(x * 2 * PI / 8) * sin(y * 2 * PI / 8)).toFloat()
                    (.62f + .3f * weave + .12f * (hash(x, y, 5) - .5f)).coerceIn(0f, 1f)
                }
                GrainKind.COARSE -> if (hash(x / 2, y / 2, 17) > .38f) 1f else .1f
                GrainKind.WATERCOLOR -> {
                    val a = x * 2 * PI / n; val b = y * 2 * PI / n
                    val t = fbm((cos(a) * 3 + 20).toFloat(), (sin(a) * 3 + sin(b) * 3 + 20).toFloat(), 71, 5)
                    (.45f + .7f * (t - .5f) + .1f * hash(x, y, 29)).coerceIn(0f, 1f)
                }
                GrainKind.NONE -> 1f
            }
            px[y * n + x] = ((v * 255).toInt() shl 24) or 0xffffff
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    /** A grain shader placed in canvas space. */
    fun grainShader(kind: GrainKind, grainScale: Float, scale: Float, left: Float, top: Float): BitmapShader? {
        val tile = grain(kind) ?: return null
        return BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also {
            it.setLocalMatrix(Matrix().apply { setScale(scale * grainScale, scale * grainScale); postTranslate(left, top) })
        }
    }
}

/**
 * Draw one library dab. (docX, docY) seed the brush's randomness, so a stroke redraws the same at any
 * size; [direction] is the stroke's direction in radians.
 */
internal fun drawLibraryDab(canvas: Canvas, paint: Paint, brush: LibraryBrush, x: Float, y: Float, radius: Float,
                            force: Float, docX: Float, docY: Float, direction: Float, matrix: Matrix) {
    val p = DAB_SCRATCH.get()!!
    if (!libraryDabPlacement(brush, x, y, radius, force, docX, docY, direction, paint.alpha, p, 0)) return
    val oldAlpha = paint.alpha
    paint.alpha = p[6].toInt()
    matrix.reset()
    matrix.postTranslate(-BrushStamps.SIZE / 2f, -BrushStamps.SIZE / 2f)
    matrix.postScale(p[4], p[5])
    matrix.postRotate(p[7])
    matrix.postTranslate(p[0], p[1])
    canvas.drawBitmap(BrushStamps.stamp(brush.shape), matrix, paint)
    paint.alpha = oldAlpha
}

private val DAB_SCRATCH = ThreadLocal.withInitial { FloatArray(8) }

/**
 * Where and how one library dab lands: out[o..o+6] = center x, y, cos, sin of the turn, x and y scale
 * of the 128-unit stamp, and alpha (0..255); out[o+7] is the turn in degrees (if the array has room).
 * False when the dab is too small to draw. (docX, docY) seed the brush's randomness.
 */
internal fun libraryDabPlacement(brush: LibraryBrush, x: Float, y: Float, radius: Float, force: Float,
                                 docX: Float, docY: Float, direction: Float, baseAlpha: Int,
                                 out: FloatArray, o: Int): Boolean {
    val qx = (docX * 8).toInt(); val qy = (docY * 8).toInt()
    fun rnd(k: Int): Float {
        var h = qx * 374761393 + qy * 668265263 + k * 1442695040
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xffff) / 65535f
    }
    val r = radius * (1f - brush.sizeJitter * rnd(1))
    if (r < .3f) return false
    var cx = x; var cy = y
    if (brush.scatter > 0f) {
        val a = rnd(2) * 2 * PI.toFloat()
        val d = rnd(3) * brush.scatter * radius
        cx += cos(a) * d; cy += sin(a) * d
    }
    val flow = brush.flow * (1f - brush.pressureFlow * (1f - force.coerceIn(0f, 1f)))
    val rotation = when (brush.angle) {
        StampAngle.NONE -> 0f
        StampAngle.FOLLOW -> Math.toDegrees(direction.toDouble()).toFloat() + brush.angleOffset
        StampAngle.FIXED_45 -> -45f
        StampAngle.RANDOM -> rnd(4) * 360f
    }
    val s = r * 2 / BrushStamps.SIZE
    val rad = Math.toRadians(rotation.toDouble())
    out[o] = cx; out[o + 1] = cy
    out[o + 2] = cos(rad).toFloat(); out[o + 3] = sin(rad).toFloat()
    out[o + 4] = s; out[o + 5] = s * brush.roundness
    out[o + 6] = (baseAlpha * flow).toInt().coerceIn(1, 255).toFloat()
    if (out.size > o + 7) out[o + 7] = rotation
    return true
}
