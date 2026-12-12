package com.creatiq.penprobe

import kotlin.math.cos
import kotlin.math.sin

internal const val RADIAL_SEGMENTS = 8
internal const val QUICK_SHAPE_HOLD_MS = 450L

/** Drawing guides that repeat each stroke around the canvas centre. */
internal enum class Symmetry(val label: String) {
    OFF("Off"), VERTICAL("Vertical"), HORIZONTAL("Horizontal"), QUADRANT("Quadrant"), RADIAL("Radial ×$RADIAL_SEGMENTS");

    /** The copies drawn besides the stroke itself, as point maps in document space. */
    fun mirrors(width: Float, height: Float): List<(Dot) -> Dot> {
        val cx = width / 2f
        val cy = height / 2f
        return when (this) {
            OFF -> emptyList()
            VERTICAL -> listOf { d -> d.copy(x = 2 * cx - d.x) }
            HORIZONTAL -> listOf { d -> d.copy(y = 2 * cy - d.y) }
            QUADRANT -> listOf(
                { d -> d.copy(x = 2 * cx - d.x) },
                { d -> d.copy(y = 2 * cy - d.y) },
                { d -> d.copy(x = 2 * cx - d.x, y = 2 * cy - d.y) })
            RADIAL -> (1 until RADIAL_SEGMENTS).map { k ->
                val a = 2.0 * Math.PI * k / RADIAL_SEGMENTS
                val c = cos(a).toFloat()
                val s = sin(a).toFloat()
                val f: (Dot) -> Dot = { d ->
                    val x = d.x - cx
                    val y = d.y - cy
                    d.copy(x = cx + x * c - y * s, y = cy + x * s + y * c)
                }
                f
            }
        }
    }
}
