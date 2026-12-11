package com.creatiq.penprobe

import kotlin.math.sqrt

/** Per-radius spacing and the brush, for a library entry (top level: enum entries are built before the companion). */
private fun lib(def: LibraryBrush) = def.spacing * 2f to def

/** Render IDs are permanent. An updated preset gets a new ID, not new behavior for old ink. */
internal enum class BrushTip(val id: Int, val label: String, val spacing: Float,
                             val def: LibraryBrush? = null, val set: BrushSet = BrushSet.CLASSIC) {
    CLASSIC(0, "Classic", 0.65f),
    INK(1, "Smooth Ink", 0.57f),
    HB(2, "HB Pencil", 0.70f),
    GOUACHE(3, "Dry Gouache", 0.82f),

    // Library brushes. Spacing below is per radius (twice the def's per-diameter spacing).
    PENCIL_6B(10, "6B Pencil", lib(LibraryBrush(StampShape.CHALK, .12f, minSize = .25f, pressureGamma = .8f, flow = .85f,
        pressureFlow = .5f, angle = StampAngle.RANDOM, grain = GrainKind.PAPER)), BrushSet.SKETCHING),
    TECH_PENCIL(11, "Technical Pencil", lib(LibraryBrush(StampShape.HARD, .2f, minSize = .55f, flow = .9f, pressureFlow = .3f,
        grain = GrainKind.PAPER)), BrushSet.SKETCHING),
    SOFT_PASTEL(12, "Soft Pastel", lib(LibraryBrush(StampShape.CHALK, .15f, minSize = .5f, flow = .7f, pressureFlow = .4f,
        sizeJitter = .15f, angle = StampAngle.RANDOM, grain = GrainKind.COARSE, grainScale = 1.5f)), BrushSet.SKETCHING),
    STUDIO_PEN(13, "Studio Pen", lib(LibraryBrush(StampShape.HARD, .08f, minSize = .05f, pressureGamma = 1.2f)), BrushSet.INKING),
    DRY_INK(14, "Dry Ink", lib(LibraryBrush(StampShape.ROUGH, .1f, minSize = .2f, angle = StampAngle.RANDOM,
        grain = GrainKind.PAPER, grainScale = .8f)), BrushSet.INKING),
    BRUSH_PEN(15, "Brush Pen", lib(LibraryBrush(StampShape.HARD, .06f, minSize = .02f, pressureGamma = 1.6f, roundness = .8f,
        angle = StampAngle.FOLLOW)), BrushSet.INKING),
    FLAT_BRUSH(16, "Flat Brush", lib(LibraryBrush(StampShape.FLAT, .08f, minSize = .5f, angle = StampAngle.FOLLOW,
        angleOffset = 90f)), BrushSet.PAINTING),
    ROUND_BRISTLE(17, "Round Bristle", lib(LibraryBrush(StampShape.BRISTLE, .1f, minSize = .35f, flow = .8f,
        angle = StampAngle.FOLLOW)), BrushSet.PAINTING),
    OIL_PAINT(18, "Oil Paint", lib(LibraryBrush(StampShape.BRISTLE, .07f, minSize = .5f, flow = .95f, angle = StampAngle.FOLLOW,
        grain = GrainKind.CANVAS)), BrushSet.PAINTING),
    SOFT_AIRBRUSH(19, "Soft Airbrush", lib(LibraryBrush(StampShape.SOFT, .08f, minSize = .9f, flow = .12f, pressureFlow = .8f)),
        BrushSet.AIRBRUSHING),
    MEDIUM_AIRBRUSH(20, "Medium Airbrush", lib(LibraryBrush(StampShape.SOFT, .08f, minSize = .6f, flow = .35f, pressureFlow = .6f)),
        BrushSet.AIRBRUSHING),
    SPLATTER(21, "Splatter", lib(LibraryBrush(StampShape.SPECKLE, .6f, minSize = .7f, scatter = 1.2f, sizeJitter = .6f,
        angle = StampAngle.RANDOM)), BrushSet.AIRBRUSHING),
    CHISEL(22, "Chisel", lib(LibraryBrush(StampShape.HARD, .05f, minSize = .4f, roundness = .22f, angle = StampAngle.FIXED_45)),
        BrushSet.CALLIGRAPHY),
    SCRIPT(23, "Script", lib(LibraryBrush(StampShape.HARD, .05f, minSize = .15f, pressureGamma = 1.3f, roundness = .35f,
        angle = StampAngle.FIXED_45)), BrushSet.CALLIGRAPHY),
    CHARCOAL(24, "Charcoal Stick", lib(LibraryBrush(StampShape.CHALK, .1f, minSize = .4f, flow = .9f, pressureFlow = .5f,
        angle = StampAngle.RANDOM, grain = GrainKind.COARSE, grainScale = 2f)), BrushSet.CHARCOALS),
    WILLOW(25, "Willow Charcoal", lib(LibraryBrush(StampShape.ROUGH, .12f, minSize = .5f, flow = .5f, pressureFlow = .6f,
        angle = StampAngle.RANDOM, grain = GrainKind.PAPER, grainScale = 1.5f)), BrushSet.CHARCOALS),
    GRUNGE(26, "Grunge", lib(LibraryBrush(StampShape.GRUNGE, .35f, minSize = .8f, angle = StampAngle.RANDOM, sizeJitter = .3f,
        scatter = .3f)), BrushSet.TEXTURES),
    STIPPLE(27, "Stipple", lib(LibraryBrush(StampShape.SPECKLE, .45f, minSize = .8f, angle = StampAngle.RANDOM, scatter = .4f)),
        BrushSet.TEXTURES);

    constructor(id: Int, label: String, pair: Pair<Float, LibraryBrush>, set: BrushSet) : this(id, label, pair.first, pair.second, set)

    val hasGrain get() = this == HB || this == GOUACHE

    fun pressureWidth(force: Float): Float {
        def?.let { d ->
            val f = force.coerceIn(0f, 1f)
            return d.minSize + (1f - d.minSize) * Math.pow(f.toDouble(), d.pressureGamma.toDouble()).toFloat()
        }
        return when (this) {
            CLASSIC -> .12f + .88f * sqrt(force)
            INK -> .08f + .92f * force
            HB -> .18f + .48f * sqrt(force)
            GOUACHE -> .48f + .52f * sqrt(force)
            else -> force
        }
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
        /** Library brushes by set, in display order. */
        val library: Map<BrushSet, List<BrushTip>> get() = entries.filter { it.def != null }.groupBy { it.set }

        fun fromId(id: Int): BrushTip? = entries.firstOrNull { it.id == id }

        private fun grainHash(x: Int, y: Int, seed: Int): Int {
            var n = (x * 805459861) xor (y * 367465679) xor seed
            n = (n xor (n ushr 16)) * 73244475
            return (n xor (n ushr 16)) and Int.MAX_VALUE
        }
    }
}
