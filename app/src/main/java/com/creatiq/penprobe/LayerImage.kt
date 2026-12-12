package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas

/**
 * A picture layer's pixels, kept compressed.
 *
 * Old pictures (imports, baked strokes, projects saved before 0.66) are one PNG. Pictures made by
 * fills, filters, smudge, merges and text are tiles of [TILE] pixels: each tile is its own PNG, an
 * empty tile is null, and a tile whose pixels did not change shares the previous picture's bytes.
 * So an undo step after a small edit keeps only the tiles that changed, and saving it only
 * compresses those.
 */
internal class LayerImage private constructor(
    val width: Int,
    val height: Int,
    /** 0 for a single PNG (in tiles[0]); otherwise the tile edge in pixels. */
    val tileSize: Int,
    val tiles: Array<ByteArray?>,
    /** Per tile, a hash of its pixels (0 = empty), to find unchanged tiles. Null for a single PNG. */
    val hashes: LongArray?
) {
    constructor(png: ByteArray) : this(pngInt(png, 16), pngInt(png, 20), 0, arrayOf(png), null)

    val tiled get() = tileSize > 0
    val columns get() = if (tiled) (width + tileSize - 1) / tileSize else 1
    val rows get() = if (tiled) (height + tileSize - 1) / tileSize else 1

    /** Compressed size: what the picture costs in memory and in the file. */
    val bytes: Long by lazy { tiles.sumOf { it?.size?.toLong() ?: 0L } }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerImage || width != other.width || height != other.height ||
            tileSize != other.tileSize || tiles.size != other.tiles.size) return false
        for (i in tiles.indices) {
            val a = tiles[i]
            val b = other.tiles[i]
            if (a !== b && (a == null || b == null || !a.contentEquals(b))) return false
        }
        return true
    }

    private val contentHash: Int by lazy {
        var h = width * 31 + height
        for (t in tiles) h = h * 31 + (t?.contentHashCode() ?: 0)
        h
    }
    override fun hashCode() = contentHash

    /** The pixels at 1/[sample] size (a power of two), or null if they can't be decoded. */
    fun decode(sample: Int = 1): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        if (!tiled) return tiles[0]?.let { BitmapFactory.decodeByteArray(it, 0, it.size, options) }
        val out = Bitmap.createBitmap(((width + sample - 1) / sample).coerceAtLeast(1),
            ((height + sample - 1) / sample).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val filled = tiles.indices.filter { tiles[it] != null }
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        parallelTasks(filled.size) { k ->
            val t = filled[k]
            val bytes = tiles[t]!!
            val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            if (tile == null) { failed.set(true); return@parallelTasks }
            // Each tile writes only its own area of the shared bitmap.
            Canvas(out).drawBitmap(tile, ((t % columns) * tileSize / sample).toFloat(),
                ((t / columns) * tileSize / sample).toFloat(), null)
            tile.recycle()
        }
        if (failed.get()) { out.recycle(); return null }
        return out
    }

    companion object {
        const val TILE = 256

        private fun pngInt(png: ByteArray, at: Int) =
            if (png.size >= at + 4) java.nio.ByteBuffer.wrap(png, at, 4).int else 0

        /** A tiled picture read from a file; the caller has checked every tile. */
        fun fromTiles(width: Int, height: Int, tileSize: Int, tiles: Array<ByteArray?>, hashes: LongArray) =
            LayerImage(width, height, tileSize, tiles, hashes)

        /**
         * Compress [px] (w × h, ARGB) as tiles. Tiles whose pixels match [previous]'s keep its bytes,
         * so only changed tiles are compressed and an undo step only holds those.
         */
        fun fromPixels(px: IntArray, w: Int, h: Int, previous: LayerImage? = null): LayerImage {
            val size = TILE
            val columns = (w + size - 1) / size
            val rows = (h + size - 1) / size
            val count = columns * rows
            val reuse = previous?.takeIf {
                it.tiled && it.width == w && it.height == h && it.tileSize == size && it.hashes != null
            }
            val tiles = arrayOfNulls<ByteArray>(count)
            val hashes = LongArray(count)
            parallelTasks(count) { t ->
                val x0 = (t % columns) * size
                val y0 = (t / columns) * size
                val tw = minOf(size, w - x0)
                val th = minOf(size, h - y0)
                var hash = -0x340d631b7bdddcdbL // FNV offset basis
                var empty = true
                for (y in y0 until y0 + th) {
                    val row = y * w
                    for (x in x0 until x0 + tw) {
                        var c = px[row + x]
                        if (c ushr 24 == 0) c = 0 else empty = false
                        hash = (hash xor c.toLong()) * 0x100000001b3L
                    }
                }
                if (empty) return@parallelTasks
                if (hash == 0L) hash = 1L
                hashes[t] = hash
                val old = reuse?.takeIf { it.hashes!![t] == hash }?.tiles?.get(t)
                tiles[t] = old ?: pngRegion(px, w, x0, y0, tw, th)
            }
            return LayerImage(w, h, size, tiles, hashes)
        }
    }
}

/** Memory the pictures take, counting a tile shared by several pictures once. */
internal fun pictureBytes(images: Iterable<LayerImage>, exclude: Set<ByteArray> = emptySet()): Long {
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ByteArray, Boolean>())
    var total = 0L
    for (image in images) for (tile in image.tiles) {
        if (tile != null && tile !in exclude && seen.add(tile)) total += tile.size
    }
    return total
}

/** The tile byte arrays of [images], by identity. */
internal fun pictureTiles(images: Iterable<LayerImage>): Set<ByteArray> {
    val set = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ByteArray, Boolean>())
    for (image in images) for (tile in image.tiles) if (tile != null) set.add(tile)
    return set
}
