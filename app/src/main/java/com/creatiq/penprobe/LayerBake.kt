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
    return state.layers.indices
        .filter { i ->
            val l = state.layers[i]
            l.strokes.isNotEmpty() && (pressure || l.strokes.size >= BAKE_MIN_STROKES ||
                l.strokes.sumOf { it.points.size } >= BAKE_MIN_POINTS)
        }
        .maxByOrNull { i -> state.layers[i].strokes.sumOf { it.points.size + if (it.selection != null) 2_000 else 0 } }
}

/** Render a layer's photo and strokes (not its mask) at full document size and store them as a PNG. */
internal fun bakeLayerPixels(layer: SketchLayer, width: Int, height: Int, cancelled: () -> Boolean): LayerImage? {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        drawVectorLayer(canvas, layer.copy(mask = null), StrokeInk(), 1f, 0f, 0f, isolated = bitmap,
            documentWidth = width, documentHeight = height, shouldCancel = cancelled)
        if (cancelled()) return null
        val out = ByteArrayOutputStream(width * height / 4)
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
        return LayerImage(out.toByteArray())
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
