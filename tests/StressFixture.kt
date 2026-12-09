package com.creatiq.penprobe

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** Deterministic UHD drawing with the same first 8 layers in both fixtures. */
internal fun stressProject(count: Int): Sketch {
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
                val x = (128.0 + 3584.0 * t).toFloat()
                val offset = (layer * 283 + line * 119) % 1590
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

fun main(args: Array<String>) {
    val out = File(args.single()).apply { mkdirs() }
    val control = stressProject(8)
    val dense = stressProject(MAX_LAYERS)
    check(control.layers == dense.layers.take(8) && control.active == dense.active)
    check(dense.layers.count { it.clipped } == 4 && dense.layers.count { it.opacity < 100 } == 4)
    check(dense.layers.sumOf { layer -> layer.strokes.sumOf { it.points.size } } == 35_840)
    check(clipGroups(dense.layers).size == 12)
    for (sketch in listOf(control, dense)) {
        val file = File(out, "Creatiq-Stress-4K-${sketch.layers.size}L.creatiq")
        DataOutputStream(file.outputStream().buffered()).use { SketchCodec.write(it, sketch) }
        val parsed = DataInputStream(file.inputStream().buffered()).use(SketchCodec::read)
        check(parsed == sketch)
        val history = LayerHistory().apply { replace(parsed) }
        check(history.addStroke(Stroke(listOf(Dot(40f, 40f, 8f)))))
        check(history.undo() && history.state.layers == parsed.layers)
        check(history.redo() && history.state.layer.strokes.size == parsed.layers[parsed.active].strokes.size + 1)
        check(history.select(parsed.layers.lastIndex))
        if (parsed.layers.size == MAX_LAYERS) {
            check(!history.addLayer() && !history.duplicateLayer())
        }
        println("Verified ${file.name}: ${file.length()} bytes, ${parsed.layers.size} valid layers")
    }
}
