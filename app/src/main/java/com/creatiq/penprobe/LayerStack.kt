package com.creatiq.penprobe

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap

internal fun deviceRamBytes(context: Context): Long =
    ActivityManager.MemoryInfo().also {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
    }.totalMem

/** Marks a cache entry as a mask raster rather than a layer raster. */
internal object MaskKey

/**
 * Rasters keyed by object identity: a layer by (strokes, image) and a mask by (mask strokes, MaskKey).
 * Immutable document lists make identity a precise "unchanged" test. Least recently used entries are
 * dropped first. Entries are never recycled here: a hardware display list may still draw them.
 */
internal class IdentityRasterCache<T>(private val budget: Long) {
    private class Entry<T>(val a: Any, val b: Any?, val bytes: Long, val item: T, var used: Long)
    private val entries = ArrayList<Entry<T>>()
    private var clock = 0L
    var hits = 0
    val size get() = entries.size
    val bytes get() = entries.sumOf { it.bytes }
    val capacity get() = budget

    /** Look without counting it as a use. */
    fun peek(a: Any, b: Any?): T? = entries.firstOrNull { it.a === a && it.b === b }?.item

    fun get(a: Any, b: Any?): T? {
        val hit = entries.firstOrNull { it.a === a && it.b === b } ?: return null
        hit.used = ++clock
        hits++
        return hit.item
    }

    fun put(a: Any, b: Any?, item: T, bytes: Long) {
        entries.removeAll { it.a === a && it.b === b }
        while (entries.isNotEmpty() && this.bytes + bytes > budget) {
            entries.removeAt(entries.indices.minBy { entries[it].used })
        }
        entries.add(Entry(a, b, bytes, item, ++clock))
    }

    /** The same pixels now belong to a new (strokes, image) identity. */
    fun rekey(a: Any, b: Any?, newA: Any, newB: Any?) {
        val e = entries.firstOrNull { it.a === a && it.b === b } ?: return
        entries.remove(e)
        entries.removeAll { it.a === newA && it.b === newB }
        entries.add(Entry(newA, newB, e.bytes, e.item, e.used))
    }

    /** Keep only rasters whose layer content or mask still exists in [layers]. */
    fun retain(layers: List<SketchLayer>) {
        entries.removeAll { e ->
            layers.none { l ->
                if (e.b === MaskKey) l.mask === e.a else l.strokes === e.a && l.image === e.b
            }
        }
    }

    fun clear() = entries.clear()
}

/** One drawable layer of the GPU stack. The active layer is drawn live from the editor bitmap. */
internal class StackMember(val active: Boolean, val raster: Bitmap?, val mask: Bitmap?,
                           val alpha: Int, val clipped: Boolean, val blend: LayerBlend = LayerBlend.NORMAL)

/** A base layer and the layers clipped to it, blended as one unit with the base opacity. */
internal class StackGroup(val activeIsBase: Boolean, val baseAlpha: Int, val members: List<StackMember>,
                          val blend: LayerBlend = LayerBlend.NORMAL,
                          val baseRaster: Bitmap? = null, val baseMask: Bitmap? = null,
                          /** A folder drawn as one image: these groups, then faded by baseAlpha and blended. */
                          val inner: List<StackGroup>? = null) {
    val hasActive: Boolean get() = activeIsBase || members.any { it.active } || inner?.any { it.hasActive } == true
    fun layerCount(): Int = members.size + (inner?.sumOf { it.layerCount() } ?: 0)
}

/** Normal-blend groups per cached GPU chunk: small enough that a change re-merges little. */
internal const val COMPOSITE_CHUNK = 6

/**
 * Move a finished layer raster to GPU memory. Hardware bitmaps are already textures, so the renderer
 * never has to upload them again each frame, and they leave the app's CPU heap. Falls back to [this].
 */
internal fun Bitmap.toGpuRaster(): Bitmap {
    val gpu = try { copy(Bitmap.Config.HARDWARE, false) } catch (_: RuntimeException) { null } ?: return this
    recycle()
    return gpu
}

internal fun rasterBytes(bitmap: Bitmap): Long = bitmap.width.toLong() * bitmap.height * 4
