package com.creatiq.penprobe

import kotlin.math.PI
import kotlin.math.sin

/** Deterministic UHD drawing with the same first 8 layers in both fixtures. */
internal fun stressProject(count: Int, sparse: Boolean = false): Sketch {
    require(count in 8..MAX_LAYERS)
    val palette = intArrayOf(0x173f5f, 0x2b9a91, 0x6b4b91, 0xd35850, 0xe4a34f, 0x2d5680)
    val layers = List(count) { layer ->
        val clipped = layer % 4 == 1
        val strokes = (0 until 20).map { line ->
            val erasing = line == 19
            val tip = if (erasing) BrushTip.CLASSIC
                else listOf(BrushTip.INK, BrushTip.HB, BrushTip.GOUACHE)[(layer + line) % 3]
            val alpha = if (!erasing && (line % 4 == 0 || clipped)) 150 else 255
            val color = (alpha shl 24) or palette[(line + layer) % palette.size]
            val dots = List(112) { i ->
                val t = i / 111.0
                // Sparse: each layer is a patch about a quarter of the canvas, like most layers of real artwork.
                val x = if (sparse) (100.0 + (layer * 397) % 2700 + 900.0 * t).toFloat() else (128.0 + 3584.0 * t).toFloat()
                val offset = if (sparse) (layer * 211) % 1300 + (line * 23) % 300 else (layer * 283 + line * 119) % 1590
                val phase = layer * 0.6 + line * 0.16
                val y = (300 + offset + 161 * sin(t * 4 * PI + phase) + 68 * sin(t * 8 * PI - phase)).toFloat()
                val pressure = (0.53 + 0.44 * sin(t * PI * 3 + phase)).toFloat()
                Dot(x, y, (if (erasing) 46f else 22f) * tip.pressureWidth(pressure),
                    if (tip.hasGrain) pressure else 1f)
            }
            Stroke(dots, color, erasing, tip)
        }.toMutableList()
        if (layer % 4 == 2) {
            val rect = SelectionMove(1180, 640, 2510, 1430, dx = 140, dy = 80, factor = 1.13f, degrees = -13f)
            strokes += Stroke(emptyList(), selection = rect)
        }
        SketchLayer("Stress ${layer + 1}", strokes = strokes,
            opacity = if (layer % 4 == 3) 65 else 100, clipped = clipped)
    }
    return Sketch(3840f, 2160f, layers, active = 3)
}
