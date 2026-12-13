package com.creatiq.penprobe

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** View-only mapping. Document points and export dimensions never change. */
internal class Viewport {
    private var viewW = 1f
    private var viewH = 1f
    private var docW = 1f
    private var docH = 1f
    private var fitScale = 1f
    private var cosA = 1f
    private var sinA = 0f
    var rotation = 0f
        private set
    var zoom = 1f
        private set
    var scale = 1f
        private set
    var left = 0f
        private set
    var top = 0f
        private set
    val right get() = left + docW * scale
    val bottom get() = top + docH * scale

    fun document(w: Float, h: Float, width: Float, height: Float) {
        docW = w
        docH = h
        viewW = width.coerceAtLeast(1f)
        viewH = height.coerceAtLeast(1f)
        fit()
    }

    fun resize(width: Float, height: Float) {
        val centerX = documentX(viewW / 2, viewH / 2)
        val centerY = documentY(viewW / 2, viewH / 2)
        viewW = width.coerceAtLeast(1f)
        viewH = height.coerceAtLeast(1f)
        fitScale = minOf(viewW / docW, viewH / docH)
        scale = fitScale * zoom
        anchor(centerX, centerY, viewW / 2, viewH / 2)
    }

    fun fit() {
        fitScale = minOf(viewW / docW, viewH / docH)
        zoom = 1f
        scale = fitScale
        setRotation(0f)
        // Fit starts centered; after that the canvas can be moved freely.
        move((viewW - docW * scale) / 2, (viewH - docH * scale) / 2)
    }

    fun documentX(x: Float, y: Float) = ((x - left) * cosA + (y - top) * sinA) / scale
    fun documentY(x: Float, y: Float) = ((y - top) * cosA - (x - left) * sinA) / scale
    fun screenX(x: Float, y: Float) = left + scale * (x * cosA - y * sinA)
    fun screenY(x: Float, y: Float) = top + scale * (x * sinA + y * cosA)

    fun transform(oldX: Float, oldY: Float, newX: Float, newY: Float, factor: Float, degrees: Float = 0f): Boolean {
        if (!factor.isFinite() || factor <= 0f || !degrees.isFinite() ||
            !oldX.isFinite() || !oldY.isFinite() || !newX.isFinite() || !newY.isFinite()) return false
        val x = documentX(oldX, oldY)
        val y = documentY(oldX, oldY)
        val beforeLeft = left
        val beforeTop = top
        val beforeScale = scale
        val beforeRotation = rotation
        zoom = (zoom * factor).coerceIn(0.25f, 8f)
        scale = fitScale * zoom
        setRotation(wrappedDegrees(rotation + degrees))
        anchor(x, y, newX, newY)
        return abs(left - beforeLeft) > 0.001f || abs(top - beforeTop) > 0.001f ||
            abs(scale - beforeScale) > 0.000001f || abs(rotation - beforeRotation) > 0.0001f
    }

    private fun setRotation(degrees: Float) {
        rotation = degrees
        val radians = Math.toRadians(degrees.toDouble())
        cosA = cos(radians).toFloat()
        sinA = sin(radians).toFloat()
    }

    private fun anchor(docX: Float, docY: Float, x: Float, y: Float) {
        move(x - scale * (docX * cosA - docY * sinA), y - scale * (docX * sinA + docY * cosA))
    }

    private fun move(newLeft: Float, newTop: Float) {
        val xx = docW * scale * cosA
        val xy = -docH * scale * sinA
        val yx = docW * scale * sinA
        val yy = docH * scale * cosA
        left = clampOrigin(newLeft, viewW, minOf(0f, xx) + minOf(0f, xy), maxOf(0f, xx) + maxOf(0f, xy))
        top = clampOrigin(newTop, viewH, minOf(0f, yx) + minOf(0f, yy), maxOf(0f, yx) + maxOf(0f, yy))
    }

    /**
     * The canvas moves freely, so any edge or corner can be brought to the middle of the screen to draw on.
     * Only a quarter of it (or of the screen, if smaller) must stay visible, so it cannot be lost off-screen.
     */
    private fun clampOrigin(origin: Float, viewport: Float, lo: Float, hi: Float): Float {
        val keep = minOf(hi - lo, viewport) * .25f
        return origin.coerceIn(keep - hi, viewport - keep - lo)
    }
}

internal fun wrappedDegrees(degrees: Float): Float {
    val value = degrees % 360f
    return when {
        value > 180f -> value - 360f
        value < -180f -> value + 360f
        else -> value
    }
}
