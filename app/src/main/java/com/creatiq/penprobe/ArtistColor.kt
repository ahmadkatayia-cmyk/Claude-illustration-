package com.creatiq.penprobe

import kotlin.math.*

internal fun wrapHue(hue: Float) = if (hue.isFinite()) ((hue % 360f + 360f) % 360f) else 0f
private fun unit(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

internal data class ArtistColor(val hue: Float, val saturation: Float, val brightness: Float) {
    fun normalized() = ArtistColor(wrapHue(hue), unit(saturation), unit(brightness))
    fun rotated(offset: Int) = copy(hue = wrapHue(hue + offset))
    val argb: Int get() {
        val h = wrapHue(hue) / 60f
        val v = unit(brightness)
        val c = v * unit(saturation)
        val x = c * (1f - abs(h % 2f - 1f))
        val m = v - c
        fun channel(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255)
        val sector = h.toInt()
        val r = channel(when (sector) { 0, 5 -> c; 1, 4 -> x; else -> 0f })
        val g = channel(when (sector) { 1, 2 -> c; 0, 3 -> x; else -> 0f })
        val b = channel(when (sector) { 3, 4 -> c; 2, 5 -> x; else -> 0f })
        return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    companion object {
        fun from(argb: Int): ArtistColor {
            val r = (argb ushr 16 and 255) / 255f
            val g = (argb ushr 8 and 255) / 255f
            val b = (argb and 255) / 255f
            val hi = maxOf(r, g, b)
            val delta = hi - minOf(r, g, b)
            val hue = when {
                delta == 0f -> 0f
                hi == r -> (g - b) / delta
                hi == g -> 2f + (b - r) / delta
                else -> 4f + (r - g) / delta
            }
            return ArtistColor(wrapHue(hue * 60f), if (hi == 0f) 0f else delta / hi, hi)
        }
    }
}

internal enum class ColorTab(val label: String) { DISC("Disc"), CLASSIC("Classic"), HARMONY("Harmony") }

internal enum class ColorHarmony(val label: String, vararg val offsets: Int) {
    COMPLEMENTARY("Complementary", 0, 180),
    SPLIT_COMPLEMENTARY("Split Complementary", 0, 150, 210),
    ANALOGOUS("Analogous", 0, -30, 30),
    TRIADIC("Triadic", 0, 120, 240),
    TETRADIC("Tetradic", 0, 90, 180, 270)
}

internal class ColorPanelState(initial: ArtistColor, tab: ColorTab, var harmony: ColorHarmony) {
    var tab = tab
        private set
    var active = initial.normalized()
        private set
    var base = active
        private set
    val suggested get() = harmony.offsets.map(base::rotated)
    fun show(next: ColorTab) {
        if (tab != next && next == ColorTab.HARMONY) base = active
        tab = next
    }
    fun edit(color: ArtistColor) {
        active = color.normalized()
        if (tab == ColorTab.HARMONY) base = active
    }
    fun pickHarmony(index: Int) {
        active = base.rotated(harmony.offsets[index])
    }
}

internal data class ColorPoint(val x: Float, val y: Float)
internal fun pointHue(x: Float, y: Float) = wrapHue(atan2(y, x) * (180f / PI.toFloat()))
internal fun pointAtHue(hue: Float, radius: Float): ColorPoint {
    val angle = hue * (PI.toFloat() / 180f)
    return ColorPoint(cos(angle) * radius, sin(angle) * radius)
}

/** Maps the full saturation/brightness square onto a disc, including all four corners. */
internal fun svToDisc(s: Float, v: Float): ColorPoint {
    val x = 2f * unit(s) - 1f
    val y = 1f - 2f * unit(v)
    val length = hypot(x, y)
    if (length == 0f) return ColorPoint(0f, 0f)
    val factor = max(abs(x), abs(y)) / length
    return ColorPoint(x * factor, y * factor)
}

internal fun discToSv(x: Float, y: Float): ColorPoint {
    val r = hypot(x, y).coerceAtMost(1f)
    val edge = max(abs(x), abs(y))
    if (edge == 0f) return ColorPoint(.5f, .5f)
    return ColorPoint(unit((x * r / edge + 1f) * .5f), unit((1f - y * r / edge) * .5f))
}
