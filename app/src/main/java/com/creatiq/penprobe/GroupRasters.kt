package com.creatiq.penprobe

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pixels of one clip group do not depend on the base's visibility or opacity: the cached
 * raster is rendered at 100% and the opacity is applied once when it is blitted. Hiding and
 * showing a layer, or changing its opacity, therefore keeps its raster reusable.
 */
internal fun sameGroupPixels(x: ClipGroup, y: ClipGroup): Boolean =
    x.base.image === y.base.image && x.base.strokes === y.base.strokes && x.base.mask === y.base.mask &&
        sameBand(x.children.filter { it.drawsInk() }, y.children.filter { it.drawsInk() })

/**
 * Integer bitmap area that can hold every visible pixel of a group. Clipped children only paint
 * where the base has alpha, and masks, erasing and alpha-locked strokes only remove or recolour
 * existing pixels, so the base's own painted strokes bound the whole group. Photos and saved
 * selection moves can place pixels outside their recorded points, so those use the full canvas.
 */
internal fun groupRasterRegion(group: ClipGroup, scale: Float, width: Int, height: Int): ReplayRegion? {
    if (width < 1 || height < 1) return null
    val base = group.base
    if (base.image != null || base.strokes.any { it.selection != null }) return ReplayRegion(0, 0, width, height)
    var l = Double.POSITIVE_INFINITY
    var t = Double.POSITIVE_INFINITY
    var r = Double.NEGATIVE_INFINITY
    var b = Double.NEGATIVE_INFINITY
    for (stroke in base.strokes) {
        if (stroke.erase || stroke.points.isEmpty()) continue
        val bounds = stroke.bounds
        l = minOf(l, bounds.left * scale.toDouble())
        t = minOf(t, bounds.top * scale.toDouble())
        r = maxOf(r, bounds.right * scale.toDouble())
        b = maxOf(b, bounds.bottom * scale.toDouble())
    }
    if (l > r || t > b) return null
    // Include anti-aliasing, grain and float rounding at the edges.
    val left = floor(l - 3.0).toInt().coerceIn(0, width)
    val top = floor(t - 3.0).toInt().coerceIn(0, height)
    val right = ceil(r + 3.0).toInt().coerceIn(0, width)
    val bottom = ceil(b + 3.0).toInt().coerceIn(0, height)
    if (left >= right || top >= bottom) return null
    return ReplayRegion(left, top, right, bottom)
}

/** The active layer's raw pixels equal its cached group raster only for a plain, unmasked base. */
internal fun ClipGroup.rasterMatchesRawBase(): Boolean =
    base.mask.isNullOrEmpty() && children.none { it.drawsInk() }

internal const val GROUP_RASTER_MIN_BYTES = 24L * 1024 * 1024
internal const val GROUP_RASTER_MAX_BYTES = 160L * 1024 * 1024

/** Scale the cache with the device: about 1/32 of physical RAM, within fixed limits. */
internal fun groupRasterBudget(totalMemoryBytes: Long, lowRamDevice: Boolean): Long =
    if (lowRamDevice) GROUP_RASTER_MIN_BYTES
    else (totalMemoryBytes / 32).coerceIn(GROUP_RASTER_MIN_BYTES, GROUP_RASTER_MAX_BYTES)

/**
 * Least-recently-used rasters of whole clip groups, keyed by their pixels rather than by
 * position, visibility or opacity. Owned by the UI thread.
 */
internal class GroupRasterCache<T>(var budget: Long, private val maxCount: Int, private val release: (T) -> Unit) {
    private class Entry<T>(val group: ClipGroup, val item: T, val bytes: Long, var used: Long)
    private val entries = ArrayList<Entry<T>>()
    private var clock = 0L
    val size get() = entries.size
    val bytes get() = entries.sumOf { it.bytes }

    fun get(group: ClipGroup): T? {
        val entry = entries.firstOrNull { sameGroupPixels(it.group, group) } ?: return null
        entry.used = ++clock
        return entry.item
    }

    fun contains(group: ClipGroup) = entries.any { sameGroupPixels(it.group, group) }

    /** Takes ownership of [item]: it is either stored or released. */
    fun put(group: ClipGroup, item: T, itemBytes: Long): Boolean {
        if (itemBytes !in 1..budget || maxCount < 1) {
            release(item)
            return false
        }
        val old = entries.indexOfFirst { sameGroupPixels(it.group, group) }
        if (old >= 0) release(entries.removeAt(old).item)
        while (entries.size >= maxCount || bytes + itemBytes > budget) {
            val victim = entries.indices.minByOrNull { entries[it].used } ?: break
            release(entries.removeAt(victim).item)
        }
        entries.add(Entry(group, item, itemBytes, ++clock))
        return true
    }

    /** Keep rasters that still belong to some layer in the document, hidden ones included. */
    fun retain(live: List<ClipGroup>) {
        for (index in entries.indices.reversed()) {
            if (live.none { sameGroupPixels(entries[index].group, it) }) release(entries.removeAt(index).item)
        }
    }

    fun trimTo(limit: Long) {
        while (entries.isNotEmpty() && bytes > limit) {
            val victim = entries.indices.minBy { entries[it].used }
            release(entries.removeAt(victim).item)
        }
    }

    fun clear() {
        entries.forEach { release(it.item) }
        entries.clear()
    }
}
