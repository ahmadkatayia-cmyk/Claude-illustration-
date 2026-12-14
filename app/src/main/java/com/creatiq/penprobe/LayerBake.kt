package com.creatiq.penprobe

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.ByteArrayOutputStream

/** Layers with this much vector history are turned into pixels in the background. */
internal const val BAKE_MIN_STROKES = 40
internal const val BAKE_MIN_POINTS = 6_000

/** Document-wide share of the stroke/point limits at which any layer with strokes is baked. */
internal const val BAKE_PRESSURE = 0.4

/**
 * Picks the layer whose strokes should become pixels next, or null.
 * Masks stay vector: they are small and are edited separately.
 */
internal fun bakeCandidate(state: LayerState, width: Float, height: Float, imageBytes: Long): Int? {
    if (width != width.toInt().toFloat() || height != height.toInt().toFloat()) return null
    if (width.toLong() * height.toLong() > MAX_IMAGE_PIXELS) return null
    if (imageBytes > MAX_IMAGE_BYTES * 3 / 4) return null
    val pressure = state.strokes >= MAX_ACTIONS * BAKE_PRESSURE || state.points >= MAX_POINTS * BAKE_PRESSURE ||
        state.moves >= MAX_MOVES / 2
    val area = width * height
    return state.layers.indices
        .filter { i ->
            val l = state.layers[i]
            l.strokes.isNotEmpty() && (pressure || l.strokes.size >= BAKE_MIN_STROKES ||
                l.strokes.sumOf { it.points.size } >= BAKE_MIN_POINTS ||
                // Few but wide strokes can still take seconds to replay at full size (merge, filters,
                // export). The active layer stays vector for Edit Shape and quick edits.
                (i != state.active && l.strokes.sumOf { paintCost(it).toDouble() } >= BAKE_MIN_COVER * area))
        }
        .maxByOrNull { i -> state.layers[i].strokes.sumOf { it.points.size + if (it.selection != null) 2_000 else 0 } }
}

/** A layer is baked once replaying it paints this many times the canvas area (dabs overlap). */
internal const val BAKE_MIN_COVER = 6f

/**
 * Pixels a stroke's dabs cover when replayed at full size, counting overlaps: each segment is about
 * π·r·length/spacing. Library stamps (a scaled, rotated picture per dab) count double.
 */
internal fun paintCost(stroke: Stroke): Float {
    if (stroke.selection != null || stroke.points.isEmpty()) return 0f
    val spacing = maxOf(0.05f, stroke.tip.spacing * stroke.recipe.spacing / 100f)
    var cost = 0f
    var last = stroke.points[0]
    cost += 3.14f * last.radius * last.radius
    for (k in 1 until stroke.points.size) {
        val d = stroke.points[k]
        val r = maxOf(0.5f, (last.radius + d.radius) / 2f)
        cost += 3.14f * r * kotlin.math.hypot(d.x - last.x, d.y - last.y) / spacing
        last = d
    }
    return if (stroke.recipe.def(stroke.tip) != null) cost * 2f else cost
}

/** Render a layer's photo and strokes (not its mask) at full document size and store them as a PNG. */
internal fun bakeLayerPixels(layer: SketchLayer, width: Int, height: Int, cancelled: () -> Boolean): LayerImage? {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        drawVectorLayer(canvas, layer.copy(mask = null), StrokeInk(), 1f, 0f, 0f, isolated = bitmap,
            documentWidth = width, documentHeight = height, shouldCancel = cancelled)
        if (cancelled()) return null
        val px = IntArray(width * height)
        bitmap.getPixels(px, 0, width, 0, 0, width, height)
        return LayerImage.fromPixels(px, width, height, layer.image)
    } finally {
        bitmap.recycle()
    }
}

/** True when [layer] still begins with exactly the strokes and photo that were baked. */
internal fun startsWithBaked(layer: SketchLayer, source: SketchLayer): Boolean {
    val n = source.strokes.size
    return layer.image === source.image && layer.strokes.size >= n &&
        (0 until n).all { layer.strokes[it] === source.strokes[it] }
}
