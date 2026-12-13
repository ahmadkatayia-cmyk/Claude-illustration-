package com.creatiq.penprobe

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal data class HandlePoint(val x: Float, val y: Float) {
    fun distanceSq(x: Float, y: Float): Float {
        val dx = this.x - x
        val dy = this.y - y
        return dx * dx + dy * dy
    }
}

internal enum class HandleKind { SCALE, ROTATE, STRETCH_X, STRETCH_Y }

/** [edges]: middle of the right, bottom, left and top sides (empty in Uniform mode). [angle]: screen radians. */
internal data class SelectionHandles(val center: HandlePoint, val corners: List<HandlePoint>,
                                     val arm: HandlePoint, val rotation: HandlePoint, val side: Int,
                                     val edges: List<HandlePoint> = emptyList(), val angle: Float = 0f,
                                     /** Distort: only the four corners, each moved on its own. */
                                     val distort: Boolean = false) {
    /** The corner nearest to (x, y). */
    fun nearestCorner(x: Float, y: Float) = corners.indices.minBy { corners[it].distanceSq(x, y) }

    fun hit(x: Float, y: Float, radius: Float): HandleKind? {
        val r2 = radius * radius
        if (distort) return if (corners.minOf { it.distanceSq(x, y) } <= r2) HandleKind.SCALE else null
        val turn = rotation.distanceSq(x, y)
        val corner = corners.minOf { it.distanceSq(x, y) }
        val edge = edges.withIndex().minByOrNull { it.value.distanceSq(x, y) }
        val edgeDistance = edge?.value?.distanceSq(x, y) ?: Float.MAX_VALUE
        return when {
            turn <= r2 && turn <= corner && turn <= edgeDistance -> HandleKind.ROTATE
            corner <= r2 && corner <= edgeDistance -> HandleKind.SCALE
            edgeDistance <= r2 -> if (edge!!.index % 2 == 0) HandleKind.STRETCH_X else HandleKind.STRETCH_Y
            else -> null
        }
    }

    companion object {
        /** Corner handles where a distorted selection's corners are on screen. */
        fun distort(edit: SelectionMove, view: Viewport): SelectionHandles {
            val q = edit.destinationQuad()
            val pts = (0 until 4).map { HandlePoint(view.screenX(q[2 * it], q[2 * it + 1]), view.screenY(q[2 * it], q[2 * it + 1])) }
            val center = HandlePoint(pts.sumOf { it.x.toDouble() }.toFloat() / 4, pts.sumOf { it.y.toDouble() }.toFloat() / 4)
            return SelectionHandles(center, pts, center, center, 1, distort = true)
        }

        fun build(edit: SelectionMove, view: Viewport, width: Int, height: Int, density: Float,
                  keepSide: Int = 0, withEdges: Boolean = false): SelectionHandles {
            val cx = edit.centerX + edit.dx
            val cy = edit.centerY + edit.dy
            val center = HandlePoint(view.screenX(cx, cy), view.screenY(cx, cy))
            val radians = Math.toRadians((edit.degrees + view.rotation).toDouble())
            val c = cos(radians).toFloat()
            val s = sin(radians).toFloat()
            fun at(x: Float, y: Float) = HandlePoint(center.x + c * x - s * y, center.y + s * x + c * y)
            val halfW = maxOf(edit.width * kotlin.math.abs(edit.scaleX) * view.scale * .5f, 17f * density)
            val halfH = maxOf(edit.height * kotlin.math.abs(edit.scaleY) * view.scale * .5f, 17f * density)
            val reach = halfH + 30f * density
            val upper = at(0f, -reach)
            val lower = at(0f, reach)
            val inset = 12f * density
            fun visible(p: HandlePoint) = p.x >= inset && p.x <= width - inset && p.y >= inset && p.y <= height - inset
            val side = if (keepSide != 0) keepSide else if (!visible(upper) && visible(lower)) 1 else -1
            return SelectionHandles(center,
                listOf(at(-halfW, -halfH), at(halfW, -halfH), at(halfW, halfH), at(-halfW, halfH)),
                at(0f, side * halfH), if (side > 0) lower else upper, side,
                if (withEdges) listOf(at(halfW, 0f), at(0f, halfH), at(-halfW, 0f), at(0f, -halfH)) else emptyList(),
                radians.toFloat())
        }
    }
}

internal data class HandleDrag(val kind: HandleKind, val center: HandlePoint, val down: HandlePoint, val side: Int,
                                val angle: Float = 0f, val freeform: Boolean = false, val snap: Boolean = false,
                                /** Distort: the corner being moved (0 TL, 1 TR, 2 BR, 3 BL); -1 otherwise. */
                                val corner: Int = -1) {
    /** Projection along the original corner ray avoids re-expanding past the center. */
    fun update(edit: SelectionMove, x: Float, y: Float): SelectionMove? {
        val ax = down.x - center.x
        val ay = down.y - center.y
        val bx = x - center.x
        val by = y - center.y
        if (!x.isFinite() || !y.isFinite()) return null
        val len = ax * ax + ay * ay
        if (len < 4f) return null
        return when (kind) {
            HandleKind.SCALE -> if (!freeform) {
                val ratio = (ax * bx + ay * by) / len
                val factor = (edit.factor * ratio).coerceIn(MIN_TRANSFORM_PERCENT / 100f, MAX_TRANSFORM_PERCENT / 100f)
                edit.copy(factor = factor)
            } else {
                // Freeform: each axis follows the pen along the box's own (rotated) axes.
                val c = cos(angle); val s = sin(angle)
                val ua = ax * c + ay * s; val va = -ax * s + ay * c
                val ub = bx * c + by * s; val vb = -bx * s + by * c
                if (kotlin.math.abs(ua) < 2f || kotlin.math.abs(va) < 2f) return null
                stretched(edit, ub / ua, vb / va)
            }
            HandleKind.STRETCH_X, HandleKind.STRETCH_Y -> {
                val c = cos(angle); val s = sin(angle)
                if (kind == HandleKind.STRETCH_X) {
                    val ua = ax * c + ay * s
                    if (kotlin.math.abs(ua) < 2f) return null
                    stretched(edit, (bx * c + by * s) / ua, 1f)
                } else {
                    val va = -ax * s + ay * c
                    if (kotlin.math.abs(va) < 2f) return null
                    stretched(edit, 1f, (-bx * s + by * c) / va)
                }
            }
            HandleKind.ROTATE -> {
                if (bx * bx + by * by < 4f) return null
                val change = atan2((ax * by - ay * bx).toDouble(), (ax * bx + ay * by).toDouble())
                var degrees = wrappedDegrees(edit.degrees + Math.toDegrees(change).toFloat())
                if (snap) degrees = wrappedDegrees(kotlin.math.round(degrees / 15f) * 15f)
                edit.copy(degrees = degrees)
            }
        }
    }
}

/** Scale the selection's axes by [rx] and [ry] (negative flips), kept within the per-axis limits. */
internal fun stretched(edit: SelectionMove, rx: Float, ry: Float): SelectionMove? {
    if (!rx.isFinite() || !ry.isFinite()) return null
    fun limit(s: Float, r: Float): Float {
        var next = s * r
        if (kotlin.math.abs(next) < 1e-4f) next = if (next < 0) -1e-4f else 1e-4f
        val axis = kotlin.math.abs(edit.factor * next)
        return when {
            axis < MIN_AXIS_SCALE -> MIN_AXIS_SCALE / edit.factor * kotlin.math.sign(next)
            axis > MAX_AXIS_SCALE -> MAX_AXIS_SCALE / edit.factor * kotlin.math.sign(next)
            else -> next
        }
    }
    return edit.copy(sx = limit(edit.sx, rx), sy = limit(edit.sy, ry))
}
