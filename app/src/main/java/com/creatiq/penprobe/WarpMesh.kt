package com.creatiq.penprobe

/**
 * Warp: a 4×4 grid of control points (row by row, x then y, in canvas pixels) bending the selection
 * as a smooth surface (a bicubic Bézier patch). The pixels are moved with Canvas.drawBitmapMesh.
 */
internal const val WARP_SIDE = 4
/** Mesh cells per side used to draw the surface. */
internal const val WARP_MESH = 24

/** Control points spread evenly over a four-corner shape (TL, TR, BR, BL): the surface starts flat. */
internal fun initialWarpGrid(quad: List<Float>): FloatArray {
    val g = FloatArray(WARP_SIDE * WARP_SIDE * 2)
    for (j in 0 until WARP_SIDE) for (i in 0 until WARP_SIDE) {
        val u = i / (WARP_SIDE - 1f); val v = j / (WARP_SIDE - 1f)
        for (k in 0..1) {
            val top = quad[k] + (quad[2 + k] - quad[k]) * u
            val bottom = quad[6 + k] + (quad[4 + k] - quad[6 + k]) * u
            g[(j * WARP_SIDE + i) * 2 + k] = top + (bottom - top) * v
        }
    }
    return g
}

private fun bernstein(t: Float, out: FloatArray) {
    val s = 1f - t
    out[0] = s * s * s; out[1] = 3f * t * s * s; out[2] = 3f * t * t * s; out[3] = t * t * t
}

/** The surface at (u, v) in 0..1. */
internal fun warpPoint(grid: FloatArray, u: Float, v: Float, out: FloatArray = FloatArray(2)): FloatArray {
    val bu = FloatArray(4); val bv = FloatArray(4)
    bernstein(u, bu); bernstein(v, bv)
    var x = 0f; var y = 0f
    for (j in 0 until 4) for (i in 0 until 4) {
        val w = bu[i] * bv[j]
        x += w * grid[(j * 4 + i) * 2]; y += w * grid[(j * 4 + i) * 2 + 1]
    }
    out[0] = x; out[1] = y
    return out
}

/** (n + 1)² vertices for drawBitmapMesh, row by row. */
internal fun warpVertices(grid: FloatArray, n: Int = WARP_MESH): FloatArray {
    val verts = FloatArray((n + 1) * (n + 1) * 2)
    val p = FloatArray(2)
    for (j in 0..n) for (i in 0..n) {
        warpPoint(grid, i / n.toFloat(), j / n.toFloat(), p)
        verts[(j * (n + 1) + i) * 2] = p[0]; verts[(j * (n + 1) + i) * 2 + 1] = p[1]
    }
    return verts
}
