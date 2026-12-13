package com.creatiq.penprobe

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal const val EDITOR_STRIP_ROWS = 256

internal inline fun editorStrips(height: Int, draw: (offset: Int, rows: Int) -> Unit) {
    for (y in 0 until height step EDITOR_STRIP_ROWS) draw(y, minOf(EDITOR_STRIP_ROWS, height - y))
}

internal fun argbBytes(width: Int, height: Int): Long = width.toLong() * height * 4

internal enum class ScratchSurface(val label: String) {
    STRIP_LAYER("Layer strip"), STRIP_GROUP("Clipping group strip"),
    REGION_LAYER("Bounded layer"), FULL_LAYER("Full-canvas layer"), FULL_GROUP("Full-canvas clipping group")
}

internal data class ScratchAllocation(val surface: ScratchSurface, val bytes: Long, val reason: String)

internal class ScratchLedger {
    private val first = linkedMapOf<ScratchSurface, ScratchAllocation>()

    fun allocated(surface: ScratchSurface, bytes: Long, reason: String) {
        if (surface == ScratchSurface.FULL_LAYER) first.remove(ScratchSurface.REGION_LAYER)
        if (surface !in first) first[surface] = ScratchAllocation(surface, bytes, reason)
    }

    // Regional buffers of different dimensions replace one another, rather than coexist.
    fun boundedLayer(bytes: Long, reason: String) {
        if (ScratchSurface.FULL_LAYER in first) return
        val previous = first[ScratchSurface.REGION_LAYER]
        if (previous == null || bytes > previous.bytes)
            first[ScratchSurface.REGION_LAYER] = ScratchAllocation(ScratchSurface.REGION_LAYER, bytes, reason)
    }

    fun snapshot(): List<ScratchAllocation> = first.values.toList()
}

internal data class RenderMemoryReading(val action: String, val activeLayer: String,
                                        val backingWidth: Int, val backingHeight: Int,
                                        val residentBytes: Long, val scratch: List<ScratchAllocation>) {
    val scratchBytes get() = scratch.sumOf { it.bytes }
}

internal fun savedSelectionReason(layer: SketchLayer): String = when {
    layer.strokes.any { it.selection?.transformed == true } -> "saved scale/rotation"
    layer.strokes.any { it.selection?.parts?.isNotEmpty() == true } -> "saved combined selection"
    layer.strokes.any { it.selection?.isLasso == true } -> "saved lasso move"
    else -> "saved rectangular move"
}


internal data class ReplayRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/** One integer-aligned backing for all commands in a layer. Include source pixels
 * as well as destinations, so a later move can still read an earlier move's output. */
internal fun boundedReplayRegion(layer: SketchLayer, scale: Float, width: Int, height: Int): ReplayRegion? {
    if (layer.strokes.none { it.selection?.transformed == true }) return null
    var l = width
    var t = height
    var r = 0
    var b = 0
    fun include(x0: Double, y0: Double, x1: Double, y1: Double) {
        // Include AA and filtered edges, and leave room for float matrix rounding.
        val xLeft = floor(x0 - 3.0).toInt().coerceIn(0, width)
        val yTop = floor(y0 - 3.0).toInt().coerceIn(0, height)
        val xRight = ceil(x1 + 3.0).toInt().coerceIn(0, width)
        val yBottom = ceil(y1 + 3.0).toInt().coerceIn(0, height)
        if (xLeft >= xRight || yTop >= yBottom) return
        l = minOf(l, xLeft)
        t = minOf(t, yTop)
        r = maxOf(r, xRight)
        b = maxOf(b, yBottom)
    }
    for (stroke in layer.strokes) {
        val edit = stroke.selection
        if (edit == null) {
            if (stroke.points.isEmpty()) continue
            val bounds = stroke.bounds
            include((bounds.left * scale).toDouble(), (bounds.top * scale).toDouble(),
                (bounds.right * scale).toDouble(), (bounds.bottom * scale).toDouble())
            continue
        }
        val source = edit.raster(scale, width, height)
        include(source.left.toDouble(), source.top.toDouble(), source.right.toDouble(), source.bottom.toDouble())
        if (!edit.transformed) {
            include((source.left + source.dx).toDouble(), (source.top + source.dy).toDouble(),
                (source.right + source.dx).toDouble(), (source.bottom + source.dy).toDouble())
            continue
        }
        val q = edit.corners
        if (q != null) {
            val xs = (0 until 4).map { q[2 * it] * scale.toDouble() }
            val ys = (0 until 4).map { q[2 * it + 1] * scale.toDouble() }
            include(xs.min(), ys.min(), xs.max(), ys.max())
            continue
        }
        val cx = (edit.centerX * scale).toDouble()
        val cy = (edit.centerY * scale).toDouble()
        val rad = Math.toRadians(edit.degrees.toDouble())
        val cosA = cos(rad)
        val sinA = sin(rad)
        val kx = edit.scaleX.toDouble()
        val ky = edit.scaleY.toDouble()
        fun x(x: Int, y: Int) = cx + source.dx + (x - cx) * kx * cosA - (y - cy) * ky * sinA
        fun y(x: Int, y: Int) = cy + source.dy + (x - cx) * kx * sinA + (y - cy) * ky * cosA
        val x0 = x(source.left, source.top); val x1 = x(source.right, source.top)
        val x2 = x(source.left, source.bottom); val x3 = x(source.right, source.bottom)
        val y0 = y(source.left, source.top); val y1 = y(source.right, source.top)
        val y2 = y(source.left, source.bottom); val y3 = y(source.right, source.bottom)
        include(minOf(x0, x1, x2, x3), minOf(y0, y1, y2, y3), maxOf(x0, x1, x2, x3), maxOf(y0, y1, y2, y3))
    }
    if (l >= r || t >= b || (r - l).toLong() * (b - t) * 4 >= width.toLong() * height * 3) return null
    return ReplayRegion(l, t, r, b)
}
