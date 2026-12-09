package com.creatiq.penprobe

/** Only the immutable data the standalone thumbnail painter actually uses. */
internal class LayerThumbnailKey private constructor(private val strokes: List<Stroke>,
                                                     private val mask: List<Stroke>?,
                                                     private val image: LayerImage?) {
    override fun equals(other: Any?): Boolean =
        other is LayerThumbnailKey && strokes === other.strokes && mask === other.mask && image === other.image

    override fun hashCode(): Int =
        (System.identityHashCode(strokes) * 31 + System.identityHashCode(mask)) * 31 + System.identityHashCode(image)

    companion object {
        fun of(layer: SketchLayer): LayerThumbnailKey? = if (layer.hasPixels()) {
            LayerThumbnailKey(layer.strokes, layer.mask?.takeIf { it.isNotEmpty() }, layer.image)
        } else null
    }
}

/** One per open drawing; accessed on the main thread. No history or project-file changes. */
internal class LayerThumbnailCache<T : Any> {
    private val entries = HashMap<LayerThumbnailKey, T?>()

    operator fun get(key: LayerThumbnailKey): T? = entries[key]

    fun missing(layers: List<SketchLayer>): List<Pair<LayerThumbnailKey, SketchLayer>> {
        val live = LinkedHashMap<LayerThumbnailKey, SketchLayer>()
        for (layer in layers) LayerThumbnailKey.of(layer)?.let { live.putIfAbsent(it, layer) }
        entries.keys.retainAll(live.keys)
        return live.entries.mapNotNull { (key, layer) -> if (entries.containsKey(key)) null else key to layer }
    }

    fun publish(key: LayerThumbnailKey, value: T?, layers: List<SketchLayer>): Boolean {
        if (layers.none { LayerThumbnailKey.of(it) == key }) return false
        entries[key] = value // Remember failures too, to avoid retry loops.
        return true
    }

    fun clear() = entries.clear()
}
