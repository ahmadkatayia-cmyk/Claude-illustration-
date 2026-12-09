package com.creatiq.penprobe

import java.util.Locale

/** Completed PNG preparation; this snapshot stays with the file while the picker is open. */
internal data class PngPreparation(val width: Int, val height: Int, val layers: Int,
                                   val renderNs: Long, val encodeNs: Long,
                                   val renderDetails: String = "") {
    fun packed() = longArrayOf(width.toLong(), height.toLong(), layers.toLong(), renderNs, encodeNs)

    fun report(writeNs: Long, encodedBytes: Long): String {
        fun seconds(ns: Long) = String.format(Locale.US, "%.2f s", ns / 1_000_000_000.0)
        val size = String.format(Locale.US, "%.2f MiB", encodedBytes / 1_048_576.0)
        return "${width}×${height} · $layers layers · $size\n\n" +
            "Render layers: ${seconds(renderNs)}\n" +
            "Encode PNG + cache: ${seconds(encodeNs)}\n" +
            "Write to destination: ${seconds(writeNs)}\n" +
            "Total measured: ${seconds(renderNs + encodeNs + writeNs)}\n\n" +
            "Time spent choosing a file location is excluded."
    }

    companion object {
        fun unpack(values: LongArray?, details: String? = null): PngPreparation? {
            if (values == null || values.size != 5 || values[0] !in 1L..8192L ||
                values[1] !in 1L..8192L || values[2] !in 1L..MAX_LAYERS.toLong() ||
                values[3] < 0L || values[4] < 0L) return null
            return PngPreparation(values[0].toInt(), values[1].toInt(), values[2].toInt(), values[3], values[4], details.orEmpty())
        }
    }
}

/** Export-only counters. Brush time excludes timed selection replay. */
internal class PngRenderProfile {
    private data class Group(val layer: String, val clippedChildren: Int, val nanos: Long)

    private var brushNs = 0L
    private var selectionNs = 0L
    private var blendNs = 0L
    private val groups = ArrayList<Group>()

    fun replay(totalNs: Long, selectionsNs: Long) {
        selectionNs += selectionsNs
        brushNs += (totalNs - selectionsNs).coerceAtLeast(0L)
    }

    fun blend(nanos: Long) { blendNs += nanos }

    fun group(name: String, clippedChildren: Int, nanos: Long) {
        groups.add(Group(name, clippedChildren, nanos))
    }

    fun report(totalNs: Long): String {
        fun seconds(ns: Long) = String.format(Locale.US, "%.2f s", ns / 1_000_000_000.0)
        val remaining = (totalNs - brushNs - selectionNs - blendNs).coerceAtLeast(0L)
        return buildString {
            appendLine("Full-resolution render: ${seconds(totalNs)}")
            appendLine("Brush replay: ${seconds(brushNs)}")
            appendLine("Selection moves / transforms: ${seconds(selectionNs)}")
            appendLine("Layer blending / clipping: ${seconds(blendNs)}")
            appendLine("Setup / other: ${seconds(remaining)}")
            if (groups.isNotEmpty()) {
                appendLine()
                appendLine("Slowest layers / groups:")
                val ranked = groups.sortedByDescending { it.nanos }.take(3)
                ranked.forEachIndexed { index, item ->
                    append(item.layer)
                    if (item.clippedChildren > 0) append(" + ${item.clippedChildren} clipped")
                    append(": ").append(seconds(item.nanos))
                    if (index < ranked.lastIndex) appendLine()
                }
            }
        }.trimEnd()
    }
}
