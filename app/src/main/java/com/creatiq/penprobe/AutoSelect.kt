package com.creatiq.penprobe

import kotlin.math.abs
import kotlin.math.max

/**
 * Automatic selection: the area of similar color connected to a tapped point, turned into the same
 * outline selection the other tools make (an outline, with holes as subtracted parts), so moving,
 * transforming, filling, clipping and saving all work on it unchanged.
 */
internal class AutoSource(val pixels: IntArray, val w: Int, val h: Int, val scale: Float) {
    companion object {
        /** Largest side used to find the area: big enough for clean edges, small enough to follow a slide. */
        const val MAX_SIDE = 2048

        /** [px] is w×h document pixels (unpremultiplied ARGB); large canvases are sampled down. */
        fun of(px: IntArray, w: Int, h: Int): AutoSource {
            val s = minOf(1f, MAX_SIDE.toFloat() / maxOf(w, h))
            if (s >= 1f) return AutoSource(px, w, h, 1f)
            val gw = (w * s).toInt().coerceAtLeast(1)
            val gh = (h * s).toInt().coerceAtLeast(1)
            val out = IntArray(gw * gh)
            for (y in 0 until gh) {
                val sy = ((y + .5f) * h / gh).toInt().coerceIn(0, h - 1)
                for (x in 0 until gw) out[y * gw + x] = px[sy * w + ((x + .5f) * w / gw).toInt().coerceIn(0, w - 1)]
            }
            return AutoSource(out, gw, gh, gw.toFloat() / w)
        }
    }
}

/** Premultiplied channels, so fully transparent pixels match each other whatever color they hold. */
private fun premul(c: Int): Int {
    val a = c ushr 24
    fun ch(v: Int) = (v * a + 127) / 255
    return (a shl 24) or (ch((c shr 16) and 255) shl 16) or (ch((c shr 8) and 255) shl 8) or ch(c and 255)
}

private fun distance(a: Int, b: Int): Int = max(max(abs((a ushr 24) - (b ushr 24)), abs(((a shr 16) and 255) - ((b shr 16) and 255))),
    max(abs(((a shr 8) and 255) - ((b shr 8) and 255)), abs((a and 255) - (b and 255))))

/** The 4-connected area around (sx, sy) within [threshold] (0..1) of its color: 1 inside, 0 outside. */
internal fun autoRegion(src: AutoSource, sx: Int, sy: Int, threshold: Float, native: Boolean = NativeEngine.enabled): ByteArray {
    val w = src.w; val h = src.h
    val mask = ByteArray(w * h)
    if (sx !in 0 until w || sy !in 0 until h) return mask
    val limit = (threshold.coerceIn(0f, 1f) * 255f).toInt()
    if (native && NativeEngine.autoRegion(src.pixels, w, h, sx, sy, limit, mask)) return mask
    val seed = premul(src.pixels[sy * w + sx])
    fun ok(i: Int) = mask[i].toInt() == 0 && distance(premul(src.pixels[i]), seed) <= limit
    var stack = IntArray(1024)
    var top = 0
    fun push(v: Int) { if (top == stack.size) stack = stack.copyOf(stack.size * 2); stack[top++] = v }
    push(sy * w + sx)
    while (top > 0) {
        val p = stack[--top]
        if (!ok(p)) continue
        val y = p / w
        var l = p % w
        var r = l
        while (l > 0 && ok(y * w + l - 1)) l--
        while (r < w - 1 && ok(y * w + r + 1)) r++
        for (x in l..r) mask[y * w + x] = 1
        // Seed one point per run in the rows above and below.
        for (ny in intArrayOf(y - 1, y + 1)) {
            if (ny !in 0 until h) continue
            var x = l
            while (x <= r) {
                if (ok(ny * w + x)) {
                    push(ny * w + x)
                    while (x <= r && mask[ny * w + x].toInt() == 0 && distance(premul(src.pixels[ny * w + x]), seed) <= limit) x++
                } else x++
            }
        }
    }
    return mask
}

/** Closed outlines around the area, on the pixel grid: area > 0 for the outer edge, < 0 for holes. */
internal class GridLoop(val xs: IntArray, val ys: IntArray, val area: Long)

internal fun traceLoops(mask: ByteArray, w: Int, h: Int): List<GridLoop> {
    val vw = w + 1
    // Outgoing edges per grid corner: bit 0 right, 1 down, 2 left, 3 up. The area is on the right of each edge.
    val out = ByteArray(vw * (h + 1))
    fun inside(x: Int, y: Int) = x in 0 until w && y in 0 until h && mask[y * w + x].toInt() != 0
    fun add(x: Int, y: Int, dir: Int) { val v = y * vw + x; out[v] = (out[v].toInt() or (1 shl dir)).toByte() }
    for (y in 0 until h) for (x in 0 until w) {
        if (mask[y * w + x].toInt() == 0) continue
        if (!inside(x, y - 1)) add(x, y, 0)
        if (!inside(x + 1, y)) add(x + 1, y, 1)
        if (!inside(x, y + 1)) add(x + 1, y + 1, 2)
        if (!inside(x - 1, y)) add(x, y + 1, 3)
    }
    val stepX = intArrayOf(1, 0, -1, 0)
    val stepY = intArrayOf(0, 1, 0, -1)
    val loops = ArrayList<GridLoop>()
    val xs = ArrayList<Int>(); val ys = ArrayList<Int>()
    for (start in out.indices) {
        while (out[start].toInt() != 0) {
            var x = start % vw
            var y = start / vw
            var dir = Integer.numberOfTrailingZeros(out[start].toInt())
            xs.clear(); ys.clear()
            var lastDir = -1
            var area = 0L
            while (true) {
                val v = y * vw + x
                val bits = out[v].toInt()
                if (bits == 0) break
                if (lastDir != -1) {
                    // Where two edges leave a corner, turn right: the area stays 4-connected.
                    val right = (lastDir + 1) and 3
                    dir = when {
                        bits and (1 shl right) != 0 -> right
                        bits and (1 shl lastDir) != 0 -> lastDir
                        else -> Integer.numberOfTrailingZeros(bits)
                    }
                }
                out[v] = (bits and (1 shl dir).inv()).toByte()
                if (dir != lastDir) { xs += x; ys += y }
                val nx = x + stepX[dir]; val ny = y + stepY[dir]
                area += x.toLong() * ny - nx.toLong() * y
                x = nx; y = ny
                lastDir = dir
                if (y * vw + x == start) break
            }
            if (xs.size >= 4) loops += GridLoop(xs.toIntArray(), ys.toIntArray(), area)
        }
    }
    return loops
}

/** Douglas–Peucker on a closed loop: keeps corners within [eps] of the outline. */
internal fun simplifyLoop(xs: IntArray, ys: IntArray, eps: Float): List<Int> {
    val n = xs.size
    if (n <= 4) return (0 until n).toList()
    // Split at the point farthest from the first, then simplify both halves.
    var far = 0; var best = -1L
    for (i in 1 until n) {
        val d = (xs[i] - xs[0]).toLong().let { it * it } + (ys[i] - ys[0]).toLong().let { it * it }
        if (d > best) { best = d; far = i }
    }
    val keep = BooleanArray(n)
    keep[0] = true; keep[far] = true
    val e2 = eps * eps
    fun run(a: Int, b: Int) {
        val stack = ArrayList<Long>()
        stack += (a.toLong() shl 32) or b.toLong()
        while (stack.isNotEmpty()) {
            val pair = stack.removeAt(stack.size - 1)
            val i0 = (pair ushr 32).toInt(); val i1 = pair.toInt()
            val ax = xs[i0 % n].toFloat(); val ay = ys[i0 % n].toFloat()
            val bx = xs[i1 % n].toFloat(); val by = ys[i1 % n].toFloat()
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var worst = -1f; var at = -1
            for (k in i0 + 1 until i1) {
                val px = xs[k % n] - ax; val py = ys[k % n] - ay
                val d2 = if (len2 == 0f) px * px + py * py else (px * dy - py * dx).let { it * it } / len2
                if (d2 > worst) { worst = d2; at = k }
            }
            if (at >= 0 && worst > e2) {
                keep[at % n] = true
                stack += (i0.toLong() shl 32) or at.toLong()
                stack += (at.toLong() shl 32) or i1.toLong()
            }
        }
    }
    run(0, far)
    run(far, n)
    return (0 until n).filter { keep[it] }
}

/**
 * The selection for the area around document point ([docX], [docY]): an outline, plus holes as subtracted
 * parts (the largest that fit the selection limits). Null when the area is empty or too small.
 */
internal fun autoSelection(src: AutoSource, docX: Float, docY: Float, threshold: Float, docW: Int, docH: Int): SelectionMove? {
    val gx = (docX * src.scale).toInt().coerceIn(0, src.w - 1)
    val gy = (docY * src.scale).toInt().coerceIn(0, src.h - 1)
    val mask = autoRegion(src, gx, gy, threshold)
    val loops = traceLoops(mask, src.w, src.h)
    val outer = loops.filter { it.area > 0 }.maxByOrNull { it.area } ?: return null
    // Tiny holes are noise (soft edges, grain); bigger ones are kept, largest first.
    val minHole = maxOf(6L, outer.area / 4000)
    val holes = loops.filter { it.area < 0 && -it.area >= minHole }.sortedBy { it.area }.take(MAX_SELECTION_PARTS - 1)
    fun points(loop: GridLoop, eps: Float): List<SelectionPoint> {
        val idx = simplifyLoop(loop.xs, loop.ys, eps)
        val pts = ArrayList<SelectionPoint>(idx.size)
        for (i in idx) {
            val p = SelectionPoint((loop.xs[i].toLong() * docW / src.w).toInt().coerceIn(0, docW),
                (loop.ys[i].toLong() * docH / src.h).toInt().coerceIn(0, docH))
            if (pts.lastOrNull() != p) pts += p
        }
        if (pts.size > 1 && pts.first() == pts.last()) pts.removeAt(pts.size - 1)
        return pts
    }
    var eps = .75f
    repeat(14) {
        val outline = points(outer, eps)
        val shape = if (outline.size <= MAX_LASSO_POINTS) SelectionMove.polygon(outline) else null
        if (shape != null) {
            var budget = MAX_SELECTION_PATH_POINTS - outline.size
            val parts = ArrayList<SelectionPart>()
            for (hole in holes) {
                val pts = points(hole, eps)
                if (pts.size > budget || pts.size > MAX_LASSO_POINTS) continue
                val cut = SelectionMove.polygon(pts) ?: continue
                parts += SelectionPart(true, cut)
                budget -= pts.size
            }
            if (parts.isEmpty()) return shape.takeIf { it.valid(docW, docH) }
            val whole = SelectionMove(shape.left, shape.top, shape.right, shape.bottom,
                parts = listOf(SelectionPart(false, shape)) + parts)
            return if (whole.valid(docW, docH)) whole else shape.takeIf { it.valid(docW, docH) }
        }
        eps *= 1.5f
    }
    return null
}
