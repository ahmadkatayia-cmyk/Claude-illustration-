package com.creatiq.penprobe

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class BrushSettings(
    val diameter: Int = 24,
    val opacity: Int = 100,
    val eraserDiameter: Int = 64
) {
    fun normalized() = BrushSettings(diameter.coerceIn(1, 200), opacity.coerceIn(1, 100),
        eraserDiameter.coerceIn(1, 320))

    fun colorFor(ink: Int, erase: Boolean): Int {
        val alpha = if (erase) 255 else (opacity.coerceIn(1, 100) * 255f / 100).roundToInt()
        return (ink and 0x00ffffff) or (alpha shl 24)
    }

    fun radius(pressure: Float, stylus: Boolean, erase: Boolean, tip: BrushTip = BrushTip.CLASSIC,
               recipe: BrushRecipe = BrushRecipe.BASE): Float {
        val size = if (erase) eraserDiameter.coerceIn(1, 320) else diameter.coerceIn(1, 200)
        if (!stylus) return size * 0.5f * if (erase) 1f else tip.pressureWidth(1f)
        val force = pressure.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        val width = if (erase) .35f + .65f * sqrt(force) else recipe.width(tip, force)
        return (size * .5f * width).coerceAtLeast(.05f)
    }
}
