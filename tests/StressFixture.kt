package com.creatiq.penprobe

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

// stressProject() now lives in app/src/main/.../StressProject.kt so the app can open it too.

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
