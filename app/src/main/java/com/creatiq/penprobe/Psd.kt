package com.creatiq.penprobe

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Photoshop (PSD, version 1) writer: layers with names, opacity, blend modes, visibility, clipping,
 * alpha lock and masks, folders (with opacity and blend, Pass Through included), and the merged image.
 * Pixel data is cropped to each layer's content and PackBits-compressed, written to a scratch file
 * first so only one layer is in memory at a time.
 */
internal class PsdWriter(private val width: Int, private val height: Int, scratchDir: File) {

    /** One entry of the layer list, bottom to top. */
    sealed class Entry {
        class Pixels(val name: String, val opacity: Int, val blend: String, val visible: Boolean,
                     val clipped: Boolean, val alphaLock: Boolean, val pixels: IntArray, val mask: ByteArray?) : Entry()
        /** The start (bottom) of a folder. */
        object FolderEnd : Entry()
        /** The folder itself, after (above) its layers. */
        class Folder(val name: String, val opacity: Int, val blend: String, val visible: Boolean) : Entry()
    }

    private class Record(val bytes: ByteArray)

    private val scratch = File.createTempFile("creatiq-psd-", ".bin", scratchDir)
    private val data = scratch.outputStream().buffered(1 shl 16)
    private var dataLength = 0L
    private val records = ArrayList<Record>()

    /** Add the next layer up. Pixels are unpremultiplied ARGB, width × height; mask bytes 255 = shown. */
    fun add(entry: Entry) {
        when (entry) {
            is Entry.Pixels -> addPixels(entry)
            is Entry.FolderEnd -> records += Record(record(0, 0, 0, 0, emptyChannels(), "norm", 255, false, 0x08 or 0x10,
                null, "</Layer group>", sectionType = 3, sectionBlend = null))
            is Entry.Folder -> records += Record(record(0, 0, 0, 0, emptyChannels(), if (entry.blend == "pass") "pass" else entry.blend,
                entry.opacity * 255 / 100, false, 0x08 or 0x10 or (if (entry.visible) 0 else 0x02), null, entry.name,
                sectionType = 1, sectionBlend = entry.blend))
        }
    }

    private fun emptyChannels() = listOf(-1 to 2L, 0 to 2L, 1 to 2L, 2 to 2L).also {
        repeat(4) { writeData(byteArrayOf(0, 0)) }
    }

    private fun writeData(bytes: ByteArray) { data.write(bytes); dataLength += bytes.size }

    private fun addPixels(e: Entry.Pixels) {
        val px = e.pixels
        // Crop to the visible content.
        var top = height; var left = width; var bottom = 0; var right = 0
        for (y in 0 until height) {
            val row = y * width
            var any = false
            for (x in 0 until width) if (px[row + x] ushr 24 != 0) {
                any = true
                if (x < left) left = x
                if (x >= right) right = x + 1
            }
            if (any) { if (y < top) top = y; bottom = y + 1 }
        }
        val channels = ArrayList<Pair<Int, Long>>()
        if (bottom <= top) {
            top = 0; left = 0; bottom = 0; right = 0
            channels += emptyChannels()
        } else {
            for (id in intArrayOf(-1, 0, 1, 2)) {
                val shift = when (id) { -1 -> 24; 0 -> 16; 1 -> 8; else -> 0 }
                val bytes = packInts(px, width, left, top, right - left, bottom - top, shift)
                writeData(bytes)
                channels += id to bytes.size.toLong()
            }
        }
        val mask = e.mask
        if (mask != null) {
            val bytes = packRows(width, height) { y, line -> System.arraycopy(mask, y * width, line, 0, width) }
            writeData(bytes)
            channels += -2 to bytes.size.toLong()
        }
        val flags = 0x08 or (if (e.visible) 0 else 0x02) or (if (e.alphaLock) 0x01 else 0)
        records += Record(record(top, left, bottom, right, channels, e.blend, e.opacity * 255 / 100, e.clipped, flags,
            if (mask != null) intArrayOf(0, 0, height, width) else null, e.name, null, null))
    }

    /** One 8-bit channel (at [shift]) of a rectangle of ARGB pixels, PackBits-compressed. */
    private fun packInts(px: IntArray, stride: Int, left: Int, top: Int, w: Int, h: Int, shift: Int): ByteArray =
        packRows(w, h) { y, line ->
            val row = (top + y) * stride + left
            for (x in 0 until w) line[x] = (px[row + x] ushr shift).toByte()
        }

    /** PackBits rows: compression 1, the byte count of every row, then the rows. [fill] writes one row. */
    private fun packRows(w: Int, h: Int, fill: (Int, ByteArray) -> Unit): ByteArray {
        val rows = arrayOfNulls<ByteArray>(h)
        parallelRows(h) { y0, y1 ->
            val line = ByteArray(w)
            for (y in y0 until y1) {
                fill(y, line)
                rows[y] = packBits(line)
            }
        }
        val out = ByteArrayOutputStream(rows.sumOf { it!!.size } + h * 2 + 2)
        out.write(0); out.write(1)
        for (r in rows) { out.write(r!!.size ushr 8); out.write(r.size and 255) }
        for (r in rows) out.write(r!!)
        return out.toByteArray()
    }

    private fun record(top: Int, left: Int, bottom: Int, right: Int, channels: List<Pair<Int, Long>>, blend: String,
                       opacity: Int, clipped: Boolean, flags: Int, maskRect: IntArray?, name: String,
                       sectionType: Int?, sectionBlend: String?): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeInt(top); out.writeInt(left); out.writeInt(bottom); out.writeInt(right)
        out.writeShort(channels.size)
        for ((id, length) in channels) { out.writeShort(id); out.writeInt(length.toInt()) }
        out.writeBytes("8BIM")
        out.writeBytes(blend.padEnd(4).take(4))
        out.writeByte(opacity.coerceIn(0, 255))
        out.writeByte(if (clipped) 1 else 0)
        out.writeByte(flags)
        out.writeByte(0)
        val extra = ByteArrayOutputStream()
        val x = DataOutputStream(extra)
        if (maskRect != null) {
            x.writeInt(20)
            maskRect.forEach { x.writeInt(it) }
            x.writeByte(0) // default color outside the rectangle: hidden
            x.writeByte(0) // flags
            x.writeShort(0)
        } else x.writeInt(0)
        x.writeInt(0) // blending ranges
        val ascii = name.map { if (it.code in 32..126) it.code.toByte() else '?'.code.toByte() }.take(255).toByteArray()
        x.writeByte(ascii.size)
        x.write(ascii)
        var padded = 1 + ascii.size
        while (padded % 4 != 0) { x.writeByte(0); padded++ }
        // Unicode name.
        x.writeBytes("8BIM"); x.writeBytes("luni")
        val chars = name.take(255)
        val luniLength = 4 + chars.length * 2
        x.writeInt(luniLength + (luniLength % 4).let { if (it == 0) 0 else 4 - it })
        x.writeInt(chars.length)
        for (c in chars) x.writeShort(c.code)
        repeat((luniLength % 4).let { if (it == 0) 0 else 4 - it }) { x.writeByte(0) }
        if (sectionType != null) {
            x.writeBytes("8BIM"); x.writeBytes("lsct")
            if (sectionBlend != null) {
                x.writeInt(12); x.writeInt(sectionType); x.writeBytes("8BIM"); x.writeBytes(sectionBlend.padEnd(4).take(4))
            } else { x.writeInt(4); x.writeInt(sectionType) }
        }
        out.writeInt(extra.size())
        out.write(extra.toByteArray())
        return bytes.toByteArray()
    }

    /** Write the file: header, layers, then the merged image ([merged] unpremultiplied ARGB, shown on white). */
    fun finish(target: OutputStream, merged: IntArray) {
        data.flush()
        data.close()
        val out = DataOutputStream(target.buffered(1 shl 16))
        out.writeBytes("8BPS")
        out.writeShort(1)
        repeat(6) { out.writeByte(0) }
        out.writeShort(3)
        out.writeInt(height); out.writeInt(width)
        out.writeShort(8)
        out.writeShort(3)
        out.writeInt(0) // color mode data
        out.writeInt(0) // image resources
        val recordBytes = records.sumOf { it.bytes.size.toLong() }
        var layerInfo = 2 + recordBytes + dataLength
        val pad = (layerInfo % 2).toInt()
        layerInfo += pad
        out.writeInt((4 + layerInfo + 4).toInt())
        out.writeInt(layerInfo.toInt())
        out.writeShort(records.size)
        for (r in records) out.write(r.bytes)
        scratch.inputStream().buffered(1 shl 16).use { it.copyTo(out) }
        repeat(pad) { out.writeByte(0) }
        out.writeInt(0) // global layer mask
        // Merged image: R, G, B over white.
        val planes = (0..2).map { c ->
            val shift = 16 - c * 8
            packRows(width, height) { y, line ->
                val row = y * width
                for (x in 0 until width) {
                    val p = merged[row + x]
                    val a = p ushr 24
                    line[x] = ((((p shr shift) and 255) * a + 255 * (255 - a) + 127) / 255).toByte()
                }
            }
        }
        out.writeShort(1)
        // Every row count of every plane first, then every plane's rows.
        for (plane in planes) out.write(plane, 2, height * 2)
        for (plane in planes) out.write(plane, 2 + height * 2, plane.size - 2 - height * 2)
        out.flush()
        scratch.delete()
    }

    fun discard() { runCatching { data.close() }; scratch.delete() }
}

/** PackBits (Apple RLE) for one row. */
internal fun packBits(src: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(src.size / 2 + 8)
    var i = 0
    val n = src.size
    while (i < n) {
        // A run of equal bytes?
        var run = 1
        while (i + run < n && run < 128 && src[i + run] == src[i]) run++
        if (run >= 2) {
            out.write(1 - run)
            out.write(src[i].toInt())
            i += run
            continue
        }
        // Literal bytes until the next run of 2+.
        val start = i
        var len = 0
        while (i < n && len < 128) {
            if (i + 1 < n && src[i] == src[i + 1]) break
            i++; len++
        }
        out.write(len - 1)
        out.write(src, start, len)
    }
    return out.toByteArray()
}

/** Photoshop's key for each blend mode. */
internal fun LayerBlend.psdKey() = when (this) {
    LayerBlend.NORMAL -> "norm"; LayerBlend.DARKEN -> "dark"; LayerBlend.MULTIPLY -> "mul "
    LayerBlend.COLOR_BURN -> "idiv"; LayerBlend.LIGHTEN -> "lite"; LayerBlend.SCREEN -> "scrn"
    LayerBlend.COLOR_DODGE -> "div "; LayerBlend.ADD -> "lddg"; LayerBlend.OVERLAY -> "over"
    LayerBlend.SOFT_LIGHT -> "sLit"; LayerBlend.HARD_LIGHT -> "hLit"; LayerBlend.DIFFERENCE -> "diff"
    LayerBlend.EXCLUSION -> "smud"; LayerBlend.HUE -> "hue "; LayerBlend.SATURATION -> "sat "
    LayerBlend.COLOR -> "colr"; LayerBlend.LUMINOSITY -> "lum "
}

/** Write [sketch] as a layered PSD. [progress] gets (layer done, layer count). Returns a timing summary. */
internal fun writePsd(sketch: Sketch, out: OutputStream, scratchDir: File, progress: (Int, Int) -> Unit): String {
    val (w, h) = exportDimensions(sketch.width, sketch.height)
    val writer = PsdWriter(w, h, scratchDir)
    // Layers are drawn a few at a time on worker threads (as many as memory allows), and written in order.
    val perLayer = w.toLong() * h * 9
    val workers = ((Runtime.getRuntime().maxMemory() / 3) / perLayer).toInt().coerceIn(1, 3)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
    val started = android.os.SystemClock.elapsedRealtime()
    val renderNs = java.util.concurrent.atomic.AtomicLong()
    var writeMs = 0L
    class Drawn(val pixels: IntArray, val mask: ByteArray?)
    fun draw(layer: SketchLayer): Drawn {
        val t0 = System.nanoTime()
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            drawVectorLayer(android.graphics.Canvas(bitmap), layer.copy(mask = null), StrokeInk(), 1f, 0f, 0f,
                isolated = bitmap, documentWidth = w, documentHeight = h)
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            val mask = layer.mask?.takeIf { it.isNotEmpty() }?.let { strokes ->
                // Saved masks hold the hidden coverage in red; Photoshop's mask is white where shown.
                bitmap.eraseColor(android.graphics.Color.BLACK)
                drawVectorLayer(android.graphics.Canvas(bitmap), SketchLayer(strokes = strokes), StrokeInk(), 1f, 0f, 0f)
                val mp = IntArray(w * h)
                bitmap.getPixels(mp, 0, w, 0, 0, w, h)
                ByteArray(w * h) { (255 - ((mp[it] shr 16) and 255)).toByte() }
            }
            return Drawn(px, mask)
        } finally {
            bitmap.recycle()
            renderNs.addAndGet(System.nanoTime() - t0)
        }
    }
    try {
        val layers = sketch.layers
        val pending = ArrayDeque<java.util.concurrent.Future<Drawn>>()
        var next = 0
        fun refill() { while (pending.size < workers && next < layers.size) { val l = layers[next++]; pending += pool.submit<Drawn> { draw(l) } } }
        refill()
        var folder: LayerGroup? = null
        for ((i, layer) in layers.withIndex()) {
            val drawn = pending.removeFirst().get()
            refill()
            val t0 = android.os.SystemClock.elapsedRealtime()
            val group = layer.group
            if (group?.id != folder?.id) {
                folder?.let { writer.add(PsdWriter.Entry.Folder(it.name, it.opacity, it.blend?.psdKey() ?: "pass", it.visible)) }
                if (group != null) writer.add(PsdWriter.Entry.FolderEnd)
                folder = group
            }
            writer.add(PsdWriter.Entry.Pixels(layer.name, layer.opacity, layer.blend.psdKey(), layer.visible,
                layer.clipped, layer.alphaLock, drawn.pixels, drawn.mask))
            writeMs += android.os.SystemClock.elapsedRealtime() - t0
            progress(i + 1, layers.size)
        }
        folder?.let { writer.add(PsdWriter.Entry.Folder(it.name, it.opacity, it.blend?.psdKey() ?: "pass", it.visible)) }
        val t0 = android.os.SystemClock.elapsedRealtime()
        val merged = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h)
        try {
            renderFlattened(sketch, merged, 1f)
            merged.getPixels(px, 0, w, 0, 0, w, h)
        } finally { merged.recycle() }
        val mergeMs = android.os.SystemClock.elapsedRealtime() - t0
        val t1 = android.os.SystemClock.elapsedRealtime()
        writer.finish(out, px)
        writeMs += android.os.SystemClock.elapsedRealtime() - t1
        val total = android.os.SystemClock.elapsedRealtime() - started
        return "$total ms (draw ${renderNs.get() / 1_000_000} ms on $workers threads · compress ${writeMs} ms · merged $mergeMs ms)"
    } catch (failure: Throwable) {
        writer.discard()
        throw failure
    } finally {
        pool.shutdownNow()
    }
}
