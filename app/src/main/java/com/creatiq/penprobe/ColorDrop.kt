package com.creatiq.penprobe

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** Cost value for pixels a fill can never reach. Real costs are 0..254. */
internal const val DROP_UNREACHED = 255

/** Percent shown to the artist → highest cost that is filled. 100% stops short of flooding everything. */
internal fun dropLevel(percent: Int): Int = percent.coerceIn(0, 100) * 250 / 100

/**
 * ColorDrop threshold map. For every pixel, the smallest threshold (0..254) at which a fill started at
 * (sx, sy) reaches it: the largest color difference from the seed met along the easiest path there;
 * [DROP_UNREACHED] until known. Buckets are processed in order, so a pixel's first cost is final and it
 * is visited once. The map can be built in steps: after [runTo] a level, it is exact for every
 * threshold up to that level, so the preview can show before the whole canvas is explored.
 */
internal class DropCosts(private val px: IntArray, private val w: Int, private val h: Int, sx: Int, sy: Int,
                         /**
                          * The C++ map is faster for the whole canvas, but the artist waits for the first
                          * preview, which Kotlin already gives in a few ms, and the C++ steps pin the arrays
                          * (felt slower on the phone). So drawing uses Kotlin; Engine check compares both.
                          */
                         native: Boolean = false) {
    val cost = ByteArray(w * h).also { java.util.Arrays.fill(it, DROP_UNREACHED.toByte()) }
    /** Every threshold up to this level is final. -1 before any work. */
    @Volatile var doneLevel = -1
        private set
    private val n = w * h
    private val seed = px[sy * w + sx]
    private val sa = seed ushr 24
    private val sr = (((seed shr 16) and 255) * sa + 128) * 257 ushr 16
    private val sg = (((seed shr 8) and 255) * sa + 128) * 257 ushr 16
    private val sb = ((seed and 255) * sa + 128) * 257 ushr 16
    private val buckets = arrayOfNulls<IntArray>(255)
    private val sizes = IntArray(255)
    private val neighbor = IntArray(4)

    /** The C++ map (Creatiq GL), 0 when the Kotlin queues are used. */
    @Volatile private var handle = 0L

    init {
        val start = sy * w + sx
        cost[start] = 0
        if (native) handle = NativeEngine.dropCreate(w, h, start, seed)
        else {
            buckets[0] = IntArray(4096).also { it[0] = start }
            sizes[0] = 1
        }
    }

    /** Explore up to [level]. Returns false if [stop] asked to stop first. */
    fun runTo(level: Int, stop: () -> Boolean = { false }): Boolean {
        if (handle != 0L) {
            while (true) {
                // Same pixel budget between stop checks as the Kotlin loop.
                // Short steps: the cost map is pinned only while one step runs.
                val r = NativeEngine.dropRun(handle, px, cost, level, 0x10000)
                check(r != -3) { "ColorDrop pixels unavailable" }
                if (r > -50) { doneLevel = r; return true }
                doneLevel = -100 - r
                if (stop()) return false
            }
        }
        val last = level.coerceIn(0, 254)
        var work = 0
        var bucket = doneLevel + 1
        while (bucket <= last) {
            while (sizes[bucket] > 0) {
                val list = buckets[bucket]!!
                val p = list[--sizes[bucket]]
                val y = p / w
                val x = p - y * w
                var count = 0
                if (x > 0) neighbor[count++] = p - 1
                if (x < w - 1) neighbor[count++] = p + 1
                if (y > 0) neighbor[count++] = p - w
                if (y < h - 1) neighbor[count++] = p + w
                for (k in 0 until count) {
                    val q = neighbor[k]
                    if (cost[q].toInt() != -1) continue // already has its final cost
                    val c0 = px[q]
                    val a = c0 ushr 24
                    var d = a - sa; if (d < 0) d = -d
                    var e = ((((c0 shr 16) and 255) * a + 128) * 257 ushr 16) - sr; if (e < 0) e = -e; if (e > d) d = e
                    e = ((((c0 shr 8) and 255) * a + 128) * 257 ushr 16) - sg; if (e < 0) e = -e; if (e > d) d = e
                    e = (((c0 and 255) * a + 128) * 257 ushr 16) - sb; if (e < 0) e = -e; if (e > d) d = e
                    var c = if (d > bucket) d else bucket
                    if (c > 254) c = 254
                    cost[q] = c.toByte()
                    var target = buckets[c]
                    if (target == null) { target = IntArray(1024); buckets[c] = target }
                    else if (sizes[c] == target.size) { target = target.copyOf(target.size * 2); buckets[c] = target }
                    target[sizes[c]++] = q
                }
                if (++work and 0x3ffff == 0 && stop()) return false
            }
            buckets[bucket] = null
            doneLevel = bucket
            bucket++
        }
        return true
    }

    /** Free the queues once no more levels are needed. */
    @Synchronized fun finish() {
        java.util.Arrays.fill(buckets, null)
        if (handle != 0L) { NativeEngine.dropFree(handle); handle = 0L }
    }

    protected fun finalize() = finish()
}

/** The whole threshold map in one call, or only what fills at [maxLevel]. */
internal fun colorDropCosts(px: IntArray, w: Int, h: Int, sx: Int, sy: Int, maxLevel: Int = 254,
                            cancelled: () -> Boolean = { false }): ByteArray? {
    val map = DropCosts(px, w, h, sx, sy)
    if (!map.runTo(maxLevel, cancelled)) return null
    map.finish()
    return map.cost
}

/** The threshold map as an alpha-only bitmap (alpha = cost) for the live GPU preview. */
internal fun dropPreviewBitmap(cost: ByteArray, w: Int, h: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
    if (bitmap.rowBytes == w) bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(cost))
    else {
        val padded = ByteArray(bitmap.rowBytes * h)
        for (y in 0 until h) System.arraycopy(cost, y * w, padded, y * bitmap.rowBytes, w)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(padded))
    }
    return bitmap
}

private fun srcOver(src: Int, dst: Int): Int {
    val sa = src ushr 24
    if (sa == 255) return src
    if (sa == 0) return dst
    val da = dst ushr 24
    val outA = sa + da * (255 - sa) / 255
    if (outA == 0) return 0
    fun ch(shift: Int): Int {
        val s = (src shr shift) and 255
        val d = (dst shr shift) and 255
        return ((s * sa + d * da * (255 - sa) / 255) / outA).coerceIn(0, 255)
    }
    return (outA shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/**
 * Paint [color] into [px] wherever the cost is within [level]. One extra pixel around the area is
 * filled behind the existing pixels, so no light seam is left under anti-aliased line edges.
 * With alpha lock, only pixels that already have paint change color.
 */
internal fun applyColorDrop(px: IntArray, cost: ByteArray, w: Int, h: Int, level: Int, color: Int, alphaLock: Boolean,
                            native: Boolean = NativeEngine.enabled) {
    if (native && NativeEngine.applyColorDrop(px, cost, w, h, level, color, alphaLock)) return
    fun inside(i: Int) = (cost[i].toInt() and 255) <= level
    // Only the filled area (plus its one-pixel edge) needs work.
    var minX = w; var minY = h; var maxX = -1; var maxY = -1
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) if ((cost[row + x].toInt() and 255) <= level) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            maxY = y
        }
    }
    if (maxX < 0) return
    for (y in (minY - 1).coerceAtLeast(0)..(maxY + 1).coerceAtMost(h - 1)) {
        val row = y * w
        for (x in (minX - 1).coerceAtLeast(0)..(maxX + 1).coerceAtMost(w - 1)) {
            val i = row + x
            val old = px[i]
            if (inside(i)) {
                px[i] = if (alphaLock) {
                    val a = old ushr 24
                    if (a == 0) old else (srcOver(color, old) and 0xffffff) or (a shl 24)
                } else srcOver(color, old)
            } else if (!alphaLock) {
                var edge = false
                for (dy in -1..1) {
                    val yy = y + dy
                    if (yy < 0 || yy >= h) continue
                    for (dx in -1..1) {
                        val xx = x + dx
                        if (xx < 0 || xx >= w || (dx == 0 && dy == 0)) continue
                        if (inside(yy * w + xx)) { edge = true; break }
                    }
                    if (edge) break
                }
                if (edge) px[i] = srcOver(old, color)
            }
        }
    }
}

/**
 * PNG of unpremultiplied ARGB pixels at the fastest deflate level, compressed in slices on all cores
 * (each slice its own raw-deflate run, joined with sync flushes; the checksums are combined), so any
 * PNG reader opens it. Much quicker than Bitmap.compress on large canvases.
 */
internal fun fastPng(px: IntArray, w: Int, h: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(w * h / 8 + 1024)
    val data = java.io.DataOutputStream(out)
    fun chunk(type: String, body: ByteArray) {
        data.writeInt(body.size)
        val crc = java.util.zip.CRC32()
        val t = type.toByteArray(Charsets.US_ASCII)
        data.write(t); data.write(body)
        crc.update(t); crc.update(body)
        data.writeInt(crc.value.toInt())
    }
    data.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
    chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h)
        .put(8).put(6).put(0).put(0).put(0).array())
    val slices = (Runtime.getRuntime().availableProcessors()).coerceIn(1, 8).let { if (h < 64) 1 else it }
    val parts = arrayOfNulls<ByteArray>(slices)
    val sums = LongArray(slices)
    val lengths = LongArray(slices)
    // One slice per task (parallelRows would run so few rows inline, on one thread).
    parallelTasks(slices) { s ->
        run {
            val y0 = h * s / slices
            val y1 = h * (s + 1) / slices
            val bytes = java.io.ByteArrayOutputStream((y1 - y0) * w / 2 + 64)
            val deflater = java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED, true)
            val z = java.util.zip.DeflaterOutputStream(bytes, deflater, 1 shl 16, true)
            val adler = java.util.zip.Adler32()
            val line = ByteArray(1 + w * 4)
            for (y in y0 until y1) {
                line[0] = 0
                var o = 1
                val row = y * w
                for (x in 0 until w) {
                    val c = px[row + x]
                    if (c ushr 24 == 0) { line[o] = 0; line[o + 1] = 0; line[o + 2] = 0; line[o + 3] = 0 }
                    else {
                        line[o] = (c shr 16).toByte(); line[o + 1] = (c shr 8).toByte()
                        line[o + 2] = c.toByte(); line[o + 3] = (c ushr 24).toByte()
                    }
                    o += 4
                }
                z.write(line)
                adler.update(line)
            }
            if (s == slices - 1) z.finish() else z.flush()
            deflater.end()
            parts[s] = bytes.toByteArray()
            sums[s] = adler.value
            lengths[s] = (y1 - y0).toLong() * line.size
        }
    }
    var adler = sums[0]
    for (s in 1 until slices) adler = adler32Combine(adler, sums[s], lengths[s])
    val idat = java.io.ByteArrayOutputStream(parts.sumOf { it!!.size } + 6)
    idat.write(0x78); idat.write(0x01)
    for (p in parts) idat.write(p!!)
    idat.write((adler ushr 24).toInt() and 255); idat.write((adler ushr 16).toInt() and 255)
    idat.write((adler ushr 8).toInt() and 255); idat.write(adler.toInt() and 255)
    chunk("IDAT", idat.toByteArray())
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}

/** One PNG of the [w] × [h] region at ([x0], [y0]) of an image [stride] pixels wide, on this thread. */
internal fun pngRegion(px: IntArray, stride: Int, x0: Int, y0: Int, w: Int, h: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(w * h / 4 + 128)
    val data = java.io.DataOutputStream(out)
    fun chunk(type: String, body: ByteArray) {
        data.writeInt(body.size)
        val crc = java.util.zip.CRC32()
        val t = type.toByteArray(Charsets.US_ASCII)
        data.write(t); data.write(body)
        crc.update(t); crc.update(body)
        data.writeInt(crc.value.toInt())
    }
    data.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
    chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(6).put(0).put(0).put(0).array())
    val bytes = java.io.ByteArrayOutputStream(w * h / 4 + 64)
    val deflater = java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)
    java.util.zip.DeflaterOutputStream(bytes, deflater, 1 shl 15).use { z ->
        val line = ByteArray(1 + w * 4)
        for (y in y0 until y0 + h) {
            line[0] = 0
            var o = 1
            val row = y * stride + x0
            for (x in 0 until w) {
                val c = px[row + x]
                if (c ushr 24 == 0) { line[o] = 0; line[o + 1] = 0; line[o + 2] = 0; line[o + 3] = 0 }
                else {
                    line[o] = (c shr 16).toByte(); line[o + 1] = (c shr 8).toByte()
                    line[o + 2] = c.toByte(); line[o + 3] = (c ushr 24).toByte()
                }
                o += 4
            }
            z.write(line)
        }
    }
    deflater.end()
    chunk("IDAT", bytes.toByteArray())
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}

/** zlib's adler32_combine: the checksum of A followed by B from both checksums and B's length. */
internal fun adler32Combine(a1: Long, a2: Long, len2: Long): Long {
    val base = 65521L
    val rem = len2 % base
    var sum1 = a1 and 0xffff
    var sum2 = (rem * sum1) % base
    sum1 += (a2 and 0xffff) + base - 1
    sum2 += ((a1 shr 16) and 0xffff) + ((a2 shr 16) and 0xffff) + base - rem
    if (sum1 >= base) sum1 -= base
    if (sum1 >= base) sum1 -= base
    if (sum2 >= base shl 1) sum2 -= base shl 1
    if (sum2 >= base) sum2 -= base
    return sum1 or (sum2 shl 16)
}
