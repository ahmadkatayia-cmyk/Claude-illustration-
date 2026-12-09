package com.creatiq.penprobe

import kotlin.math.sqrt

/** Render IDs are permanent. An updated preset gets a new ID, not new behavior for old ink. */
internal enum class BrushTip(val id: Int, val label: String, val spacing: Float) {
    CLASSIC(0, "Classic", 0.65f),
    INK(1, "Smooth Ink", 0.57f),
    HB(2, "HB Pencil", 0.70f),
    GOUACHE(3, "Dry Gouache", 0.82f);

    val hasGrain get() = this == HB || this == GOUACHE

    fun pressureWidth(force: Float) = when (this) {
        CLASSIC -> .12f + .88f * sqrt(force)
        INK -> .08f + .92f * force
        HB -> .18f + .48f * sqrt(force)
        GOUACHE -> .48f + .52f * sqrt(force)
    }

    fun grainLevel(force: Float): Int = if (this == HB) when {
        force < .33f -> 0
        force < .67f -> 1
        else -> 2
    } else 0

    fun grainOn(x: Int, y: Int, level: Int, amount: Int = 100): Boolean {
        if (!hasGrain) return true
        return if (this == HB) grainHash(x, y, 0x03a9312f) % 100 < ((41 + level * 14) * amount / 100).coerceIn(8, 97)
        else {
            // Long skips give gouache a dry bristle pattern rather than pencil speckle.
            val row = grainHash(x / 5, y, 0x156c359b) % 100
            row < (71 * amount / 100).coerceIn(8, 100) && grainHash(x, y, 0x07cd1f41) % 100 < 91
        }
    }

    companion object {
        val choices = listOf(HB, INK, GOUACHE)
        fun fromId(id: Int): BrushTip? = entries.firstOrNull { it.id == id }

        private fun grainHash(x: Int, y: Int, seed: Int): Int {
            var n = (x * 805459861) xor (y * 367465679) xor seed
            n = (n xor (n ushr 16)) * 73244475
            return (n xor (n ushr 16)) and Int.MAX_VALUE
        }
    }
}
