package com.creatiq.penprobe

import android.graphics.BlendMode
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build

/** Layer blend modes, grouped and lettered like common painting apps. [id] is stored in project files. */
internal enum class LayerBlend(val id: Int, val letter: String, val label: String, val section: String) {
    NORMAL(0, "N", "Normal", "Normal"),
    DARKEN(1, "D", "Darken", "Darken"),
    MULTIPLY(2, "M", "Multiply", "Darken"),
    COLOR_BURN(3, "Cb", "Color Burn", "Darken"),
    LIGHTEN(4, "L", "Lighten", "Lighten"),
    SCREEN(5, "S", "Screen", "Lighten"),
    COLOR_DODGE(6, "Cd", "Color Dodge", "Lighten"),
    ADD(7, "A", "Add", "Lighten"),
    OVERLAY(8, "O", "Overlay", "Contrast"),
    SOFT_LIGHT(9, "Sl", "Soft Light", "Contrast"),
    HARD_LIGHT(10, "Hl", "Hard Light", "Contrast"),
    DIFFERENCE(11, "Di", "Difference", "Difference"),
    EXCLUSION(12, "E", "Exclusion", "Difference"),
    HUE(13, "H", "Hue", "Color"),
    SATURATION(14, "Sa", "Saturation", "Color"),
    COLOR(15, "C", "Color", "Color"),
    LUMINOSITY(16, "Lu", "Luminosity", "Color");

    /** Android 10+ has every mode. Older versions only have the Porter-Duff modes that blend correctly. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 29 || legacyMode() != null || this == NORMAL

    private fun legacyMode(): PorterDuff.Mode? = when (this) {
        DARKEN -> PorterDuff.Mode.DARKEN
        LIGHTEN -> PorterDuff.Mode.LIGHTEN
        SCREEN -> PorterDuff.Mode.SCREEN
        OVERLAY -> PorterDuff.Mode.OVERLAY
        ADD -> PorterDuff.Mode.ADD
        else -> null
    }

    fun modern(): BlendMode? = if (Build.VERSION.SDK_INT < 29) null else when (this) {
        NORMAL -> null
        DARKEN -> BlendMode.DARKEN
        MULTIPLY -> BlendMode.MULTIPLY
        COLOR_BURN -> BlendMode.COLOR_BURN
        LIGHTEN -> BlendMode.LIGHTEN
        SCREEN -> BlendMode.SCREEN
        COLOR_DODGE -> BlendMode.COLOR_DODGE
        ADD -> BlendMode.PLUS
        OVERLAY -> BlendMode.OVERLAY
        SOFT_LIGHT -> BlendMode.SOFT_LIGHT
        HARD_LIGHT -> BlendMode.HARD_LIGHT
        DIFFERENCE -> BlendMode.DIFFERENCE
        EXCLUSION -> BlendMode.EXCLUSION
        HUE -> BlendMode.HUE
        SATURATION -> BlendMode.SATURATION
        COLOR -> BlendMode.COLOR
        LUMINOSITY -> BlendMode.LUMINOSITY
    }

    fun legacyXfermode(): PorterDuffXfermode? = legacyMode()?.let(::PorterDuffXfermode)

    companion object {
        fun fromId(id: Int): LayerBlend? = entries.firstOrNull { it.id == id }
    }
}

/** Set (or clear, for Normal) the paint's blend mode. */
internal fun Paint.applyBlend(blend: LayerBlend) {
    if (Build.VERSION.SDK_INT >= 29) {
        xfermode = null
        blendMode = blend.modern()
    } else {
        xfermode = blend.legacyXfermode()
    }
}
