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

internal enum class HandleKind { SCALE, ROTATE }

internal data class SelectionHandles(val center: HandlePoint, val corners: List<HandlePoint>,
                                     val arm: HandlePoint, val rotation: HandlePoint, val side: Int) {
    fun hit(x: Float, y: Float, radius: Float): HandleKind? {
        val r2 = radius * radius
        val turn = rotation.distanceSq(x, y)
        val corner = corners.minOf { it.distanceSq(x, y) }
        return when {
            turn <= r2 && turn <= corner -> HandleKind.ROTATE
            corner <= r2 -> HandleKind.SCALE
            else -> null
        }
    }

    companion object {
        fun build(edit: SelectionMove, view: Viewport, width: Int, height: Int, density: Float,
                  keepSide: Int = 0): SelectionHandles {
            val cx = edit.centerX + edit.dx
            val cy = edit.centerY + edit.dy
            val center = HandlePoint(view.screenX(cx, cy), view.screenY(cx, cy))
            val radians = Math.toRadians((edit.degrees + view.rotation).toDouble())
            val c = cos(radians).toFloat()
            val s = sin(radians).toFloat()
            fun at(x: Float, y: Float) = HandlePoint(center.x + c * x - s * y, center.y + s * x + c * y)
            val factor = edit.factor * view.scale
            val halfW = maxOf(edit.width * factor * .5f, 17f * density)
            val halfH = maxOf(edit.height * factor * .5f, 17f * density)
            val reach = halfH + 30f * density
            val upper = at(0f, -reach)
            val lower = at(0f, reach)
            val inset = 12f * density
            fun visible(p: HandlePoint) = p.x >= inset && p.x <= width - inset && p.y >= inset && p.y <= height - inset
            val side = if (keepSide != 0) keepSide else if (!visible(upper) && visible(lower)) 1 else -1
            return SelectionHandles(center,
                listOf(at(-halfW, -halfH), at(halfW, -halfH), at(halfW, halfH), at(-halfW, halfH)),
                at(0f, side * halfH), if (side > 0) lower else upper, side)
        }
    }
}

internal data class HandleDrag(val kind: HandleKind, val center: HandlePoint, val down: HandlePoint, val side: Int) {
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
            HandleKind.SCALE -> {
                val ratio = (ax * bx + ay * by) / len
                val factor = (edit.factor * ratio).coerceIn(MIN_TRANSFORM_PERCENT / 100f, MAX_TRANSFORM_PERCENT / 100f)
                edit.copy(factor = factor)
            }
            HandleKind.ROTATE -> {
                if (bx * bx + by * by < 4f) return null
                val change = atan2((ax * by - ay * bx).toDouble(), (ax * bx + ay * by).toDouble())
                edit.copy(degrees = wrappedDegrees(edit.degrees + Math.toDegrees(change).toFloat()))
            }
        }
    }
}
