package com.creatiq.penprobe

/** Bottom-to-top: each clipped layer belongs to the closest unclipped base below it. */
internal data class ClipGroup(val first: Int, val base: SketchLayer, val children: List<SketchLayer>) {
    val end get() = first + 1 + children.size
}

internal fun clipGroups(layers: List<SketchLayer>): List<ClipGroup> {
    if (layers.isEmpty()) return emptyList()
    val groups = ArrayList<ClipGroup>()
    var start = 0
    for (next in 1..layers.size) {
        if (next == layers.size || !layers[next].clipped) {
            groups.add(ClipGroup(start, layers[start], layers.subList(start + 1, next)))
            start = next
        }
    }
    return groups
}

internal fun SketchLayer.drawsInk() = visible && opacity > 0 && hasPixels()

internal data class ClipBands(val below: List<ClipGroup>, val activeGroup: ClipGroup,
                              val middle: SketchLayer?, val beneathActive: List<SketchLayer>,
                              val aboveActive: List<SketchLayer>, val above: List<ClipGroup>, val activeIsBase: Boolean) {
    val grouped get() = activeGroup.children.isNotEmpty()
    val base get() = activeGroup.base

    companion object {
        fun from(state: LayerState): ClipBands {
            val groups = clipGroups(state.layers)
            val index = groups.indexOfFirst { state.active >= it.first && state.active < it.end }
            val group = groups[index]
            val childIndex = state.active - group.first - 1
            val before = if (childIndex > 0) group.children.subList(0, childIndex) else emptyList()
            return ClipBands(groups.subList(0, index).filter { it.base.drawsInk() }, group,
                state.layer.takeIf { it.visible && it.hasPixels() }, before.filter { it.drawsInk() },
                group.children.subList(childIndex + 1, group.children.size).filter { it.drawsInk() },
                groups.subList(index + 1, groups.size).filter { it.base.drawsInk() }, childIndex < 0)
        }
    }
}

internal fun sameClipGroup(x: ClipGroup, y: ClipGroup): Boolean =
    x.base.visible == y.base.visible && x.base.image === y.base.image && x.base.strokes === y.base.strokes &&
        x.base.opacity == y.base.opacity && x.base.mask === y.base.mask &&
        sameBand(x.children.filter { it.drawsInk() }, y.children.filter { it.drawsInk() })

internal fun sameClipGroups(a: List<ClipGroup>, b: List<ClipGroup>): Boolean =
    a.size == b.size && a.indices.all { sameClipGroup(a[it], b[it]) }

internal fun commonClipSuffix(a: List<ClipGroup>, b: List<ClipGroup>): Int {
    var n = 0
    val limit = minOf(a.size, b.size)
    while (n < limit && sameClipGroup(a[a.lastIndex - n], b[b.lastIndex - n])) n++
    return n
}

internal data class UpperSuffixPlan(val count: Int, val cached: Int, val copyPrevious: Boolean)

/** Never subtract from a flattened raster, and never cut through a clipping group. */
internal fun planUpperSuffix(previous: List<ClipGroup>, next: List<ClipGroup>,
                             saved: List<ClipGroup>): UpperSuffixPlan {
    val cached = saved.size.takeIf { it > 0 && commonClipSuffix(saved, next) == it } ?: 0
    val stable = commonClipSuffix(previous, next)
    val count = maxOf(cached, stable)
    if (count < 2) return UpperSuffixPlan(0, 0, false)
    return UpperSuffixPlan(count, cached, stable > cached && stable == previous.size)
}

/** Whole clip groups only: a cached prefix must never cut through a base and its children. */
internal fun matchingClipPrefix(prefix: List<ClipGroup>, groups: List<ClipGroup>): Boolean =
    prefix.isNotEmpty() && prefix.size <= groups.size &&
        sameClipGroups(prefix, groups.subList(0, prefix.size))

/** Can keep a rasterized band only when it is the exact bottom prefix of the next band. */
internal fun appendableBandPrefix(previous: List<ClipGroup>?, next: List<ClipGroup>): Int =
    if (previous != null && matchingClipPrefix(previous, next)) previous.size else 0

// Cached groups must already be isolated in the ordinary renderer. Never flatten
// the direct-to-band fast path or combine an active group with its companions.
internal fun SketchLayer.needsBandIsolation(): Boolean =
    opacity != 100 || !mask.isNullOrEmpty() || strokes.any { it.erase || it.alphaLocked || it.selection != null }

internal fun ClipGroup.rasterCacheScore(): Long {
    if (!base.drawsInk()) return 0
    val visible = children.filter { it.drawsInk() }
    if (visible.isEmpty() && !base.needsBandIsolation()) return 0
    fun work(layer: SketchLayer): Long {
        fun strokesCost(strokes: List<Stroke>) = strokes.sumOf {
            if (it.selection != null) 2_000L else it.points.size.toLong() * if (it.tip.hasGrain) 3L else 1L
        }
        return strokesCost(layer.strokes) + strokesCost(layer.mask.orEmpty()) +
            if (layer.image != null) 3_000 else 0
    }
    return work(base) + visible.sumOf(::work)
}

internal const val RASTER_GROUP_CACHE_BYTES = 16L * 1024 * 1024
internal const val RASTER_GROUP_CACHE_COUNT = 2

/** Optional software-only preview rasters, ranked by replay cost. No allocation on a cache hit. */
internal class RasterGroupCache<T>(private val budget: Long = RASTER_GROUP_CACHE_BYTES,
                                   private val maxCount: Int = RASTER_GROUP_CACHE_COUNT,
                                   private val release: (T) -> Unit) {
    private data class Entry<T>(val group: ClipGroup, val score: Long, val bytes: Long, val item: T)
    private val entries = ArrayList<Entry<T>>()
    val size get() = entries.size
    val bytes get() = entries.sumOf { it.bytes }

    fun get(group: ClipGroup): T? = entries.firstOrNull { sameClipGroup(it.group, group) }?.item

    fun retain(live: List<ClipGroup>) {
        for (index in entries.indices.reversed()) {
            if (live.none { sameClipGroup(entries[index].group, it) }) release(entries.removeAt(index).item)
        }
    }

    fun admit(group: ClipGroup, score: Long, estimatedBytes: Long, allocate: () -> Pair<T, Long>?): T? {
        if (score < 1_000 || estimatedBytes !in 1..budget || maxCount < 1) return null
        if (size == maxCount || bytes > budget - estimatedBytes) {
            val victim = entries.indices.minByOrNull { entries[it].score } ?: return null
            val old = entries[victim]
            // Do not churn on a repeated traversal of similarly expensive groups.
            if (score <= old.score || bytes - old.bytes > budget - estimatedBytes) return null
            release(entries.removeAt(victim).item)
        }
        val (item, actualBytes) = allocate() ?: return null
        if (actualBytes !in 1..(budget - bytes)) {
            release(item)
            return null
        }
        entries.add(Entry(group, score, actualBytes, item))
        return item
    }

    fun clear() {
        entries.forEach { release(it.item) }
        entries.clear()
    }
}

internal const val LOWER_CHECKPOINT_GROUPS = 6
internal const val LOWER_CHECKPOINT_BYTES = 8L * 1024 * 1024
internal const val UPPER_CHECKPOINT_BYTES = 8L * 1024 * 1024

/** Only warm a prefix that could be below another painted group in this document. */
internal fun warmLowerPrefix(layers: List<SketchLayer>): List<ClipGroup>? {
    val groups = clipGroups(layers).filter { it.base.drawsInk() }
    return if (groups.size > LOWER_CHECKPOINT_GROUPS) groups.take(LOWER_CHECKPOINT_GROUPS) else null
}
