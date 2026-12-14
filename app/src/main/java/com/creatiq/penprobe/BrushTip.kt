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
        BrushSet.TEXTURES),
    SKETCH_PENCIL(28, "Sketch Pencil", lib(LibraryBrush(StampShape.HARD, .15f, minSize = .3f, flow = .8f, pressureFlow = .6f,
        grain = GrainKind.PAPER)), BrushSet.SKETCHING),
    CRAYON(29, "Crayon", lib(LibraryBrush(StampShape.CHALK, .12f, minSize = .6f, flow = .9f, angle = StampAngle.RANDOM,
        grain = GrainKind.COARSE)), BrushSet.SKETCHING),
    SOFT_GRAPHITE(30, "Soft Graphite", lib(LibraryBrush(StampShape.CHALK, .1f, minSize = .2f, pressureGamma = .7f,
        pressureFlow = .7f, angle = StampAngle.RANDOM, grain = GrainKind.PAPER, grainScale = .7f)), BrushSet.SKETCHING),
    HATCHING(31, "Hatching", lib(LibraryBrush(StampShape.HATCH, .5f, minSize = .6f, flow = .9f, angle = StampAngle.NONE)),
        BrushSet.SKETCHING),
    TECHNICAL_PEN(32, "Technical Pen", lib(LibraryBrush(StampShape.HARD, .06f, minSize = .9f)), BrushSet.INKING),
    FINE_LINER(33, "Fine Liner", lib(LibraryBrush(StampShape.HARD, .05f, minSize = .7f)), BrushSet.INKING),
    GEL_PEN(34, "Gel Pen", lib(LibraryBrush(StampShape.HARD, .06f, minSize = .45f, flow = .9f, roundness = .9f,
        angle = StampAngle.FOLLOW)), BrushSet.INKING),
    TAPER_PEN(35, "Taper Pen", lib(LibraryBrush(StampShape.HARD, .04f, minSize = .02f, pressureGamma = 2.2f)), BrushSet.INKING),
    MARKER(36, "Marker", lib(LibraryBrush(StampShape.HARD, .08f, minSize = .9f, flow = .45f, roundness = .6f,
        angle = StampAngle.FIXED_45)), BrushSet.DRAWING),
    FELT_TIP(37, "Felt Tip", lib(LibraryBrush(StampShape.HARD, .08f, minSize = .8f, flow = .7f, grain = GrainKind.PAPER)),
        BrushSet.DRAWING),
    BALLPOINT(38, "Ballpoint", lib(LibraryBrush(StampShape.HARD, .1f, minSize = .5f, flow = .75f, pressureFlow = .7f)),
        BrushSet.DRAWING),
    CONTE(39, "Conté", lib(LibraryBrush(StampShape.ROUGH, .12f, minSize = .5f, flow = .9f, angle = StampAngle.RANDOM,
        grain = GrainKind.COARSE)), BrushSet.DRAWING),
    OIL_PASTEL(40, "Oil Pastel", lib(LibraryBrush(StampShape.CHALK, .1f, minSize = .6f, roundness = .7f, angle = StampAngle.FOLLOW,
        grain = GrainKind.CANVAS)), BrushSet.DRAWING),
    GOUACHE_FLAT(41, "Gouache Flat", lib(LibraryBrush(StampShape.FLAT, .08f, minSize = .55f, flow = .9f, angle = StampAngle.FOLLOW,
        angleOffset = 90f, grain = GrainKind.PAPER)), BrushSet.PAINTING),
    ACRYLIC(42, "Acrylic", lib(LibraryBrush(StampShape.BRISTLE, .08f, minSize = .6f, scatter = .05f, angle = StampAngle.FOLLOW)),
        BrushSet.PAINTING),
    WATERCOLOR_WASH(43, "Watercolor Wash", lib(LibraryBrush(StampShape.SOFT, .1f, minSize = .8f, flow = .18f, pressureFlow = .5f,
        grain = GrainKind.WATERCOLOR, grainScale = 2f)), BrushSet.PAINTING),
    WET_ROUND(44, "Wet Round", lib(LibraryBrush(StampShape.SOFT, .08f, minSize = .4f, flow = .45f)), BrushSet.PAINTING),
    FAN_BRUSH(45, "Fan Brush", lib(LibraryBrush(StampShape.BRISTLE, .1f, minSize = .7f, flow = .7f, roundness = .35f,
        angle = StampAngle.FOLLOW, angleOffset = 90f)), BrushSet.PAINTING),
    IMPASTO(46, "Impasto", lib(LibraryBrush(StampShape.BRISTLE, .07f, minSize = .7f, sizeJitter = .2f, angle = StampAngle.FOLLOW,
        grain = GrainKind.CANVAS)), BrushSet.ARTISTIC),
    PALETTE_KNIFE(47, "Palette Knife", lib(LibraryBrush(StampShape.FLAT, .04f, minSize = .8f, roundness = .5f,
        angle = StampAngle.FOLLOW, angleOffset = 90f)), BrushSet.ARTISTIC),
    SPONGE(48, "Sponge", lib(LibraryBrush(StampShape.SPONGE, .3f, minSize = .8f, sizeJitter = .2f, angle = StampAngle.RANDOM)),
        BrushSet.ARTISTIC),
    DRY_BRUSH(49, "Dry Brush", lib(LibraryBrush(StampShape.BRISTLE, .1f, minSize = .6f, flow = .9f, angle = StampAngle.FOLLOW,
        grain = GrainKind.COARSE)), BrushSet.ARTISTIC),
    POINTILLISM(50, "Pointillism", lib(LibraryBrush(StampShape.HARD, .9f, minSize = .8f, scatter = 1f, sizeJitter = .5f)),
        BrushSet.ARTISTIC),
    MONOLINE(51, "Monoline", lib(LibraryBrush(StampShape.HARD, .04f, minSize = 1f)), BrushSet.CALLIGRAPHY),
    BRUSH_LETTERING(52, "Brush Lettering", lib(LibraryBrush(StampShape.HARD, .04f, minSize = .04f, pressureGamma = 1.8f,
        roundness = .75f, angle = StampAngle.FOLLOW)), BrushSet.CALLIGRAPHY),
    RIBBON(53, "Ribbon", lib(LibraryBrush(StampShape.HARD, .04f, minSize = .9f, roundness = .12f, angle = StampAngle.FIXED_45)),
        BrushSet.CALLIGRAPHY),
    HARD_AIRBRUSH(54, "Hard Airbrush", lib(LibraryBrush(StampShape.HARD, .08f, minSize = .8f, flow = .3f, pressureFlow = .5f)),
        BrushSet.AIRBRUSHING),
    MIST(55, "Mist", lib(LibraryBrush(StampShape.SOFT, .25f, minSize = .8f, flow = .08f, scatter = .8f, sizeJitter = .3f)),
        BrushSet.AIRBRUSHING),
    SPRAY_CAN(56, "Spray Can", lib(LibraryBrush(StampShape.SPECKLE, .15f, minSize = .7f, flow = .8f, scatter = .25f,
        angle = StampAngle.RANDOM)), BrushSet.SPRAYPAINTS),
    FAT_CAP(57, "Fat Cap", lib(LibraryBrush(StampShape.SPECKLE, .12f, minSize = .9f, flow = .6f, scatter = .4f,
        angle = StampAngle.RANDOM)), BrushSet.SPRAYPAINTS),
    STENCIL_SPRAY(58, "Stencil Spray", lib(LibraryBrush(StampShape.SPECKLE, .3f, minSize = .8f, flow = .6f, scatter = .1f,
        sizeJitter = .3f, angle = StampAngle.RANDOM)), BrushSet.SPRAYPAINTS),
    COMPRESSED_CHARCOAL(59, "Compressed Charcoal", lib(LibraryBrush(StampShape.CHALK, .1f, minSize = .5f, angle = StampAngle.RANDOM,
        grain = GrainKind.COARSE, grainScale = 1.2f)), BrushSet.CHARCOALS),
    CHARCOAL_SMUDGE(60, "Charcoal Blender", lib(LibraryBrush(StampShape.SOFT, .1f, minSize = .7f, flow = .25f, pressureFlow = .5f,
        grain = GrainKind.COARSE, grainScale = 2f)), BrushSet.CHARCOALS),
    VINE_CHARCOAL(61, "Vine Charcoal", lib(LibraryBrush(StampShape.ROUGH, .12f, minSize = .4f, flow = .7f, roundness = .5f,
        angle = StampAngle.FOLLOW, grain = GrainKind.PAPER)), BrushSet.CHARCOALS),
    CONCRETE(62, "Concrete", lib(LibraryBrush(StampShape.GRUNGE, .5f, minSize = .8f, scatter = .5f, sizeJitter = .4f,
        angle = StampAngle.RANDOM, grain = GrainKind.COARSE)), BrushSet.TEXTURES),
    HALFTONE_DOTS(63, "Halftone Dots", lib(LibraryBrush(StampShape.DOTS, .9f, minSize = .9f)), BrushSet.TEXTURES),
    CROSSHATCH(64, "Crosshatch", lib(LibraryBrush(StampShape.HATCH, .6f, minSize = .7f, sizeJitter = .2f,
        angle = StampAngle.RANDOM)), BrushSet.TEXTURES),
    NOISE(65, "Noise", lib(LibraryBrush(StampShape.SPECKLE, .2f, minSize = .8f, flow = .7f, scatter = .6f, sizeJitter = .5f)),
        BrushSet.TEXTURES),
    CLOUDS(66, "Clouds", lib(LibraryBrush(StampShape.CLOUD, .3f, minSize = .7f, flow = .35f, scatter = .3f, sizeJitter = .35f,
        angle = StampAngle.RANDOM)), BrushSet.ELEMENTS),
    GRASS(67, "Grass", lib(LibraryBrush(StampShape.BLADES, .35f, minSize = .6f, scatter = .2f, sizeJitter = .4f)), BrushSet.ELEMENTS),
    STARS(68, "Stars", lib(LibraryBrush(StampShape.SPARKLE, 1.6f, minSize = .6f, scatter = 1.4f, sizeJitter = .8f,
        angle = StampAngle.RANDOM)), BrushSet.ELEMENTS),
    LEAVES(69, "Leaves", lib(LibraryBrush(StampShape.LEAF, .8f, minSize = .7f, scatter = .8f, sizeJitter = .5f,
        angle = StampAngle.RANDOM)), BrushSet.ELEMENTS),
    RAIN(70, "Rain", lib(LibraryBrush(StampShape.RAIN, 1.2f, minSize = .8f, flow = .6f, scatter = 1.5f, sizeJitter = .5f)),
        BrushSet.ELEMENTS),
    SNOW(71, "Snow", lib(LibraryBrush(StampShape.SOFT, 1.4f, minSize = .3f, flow = .95f, scatter = 1.6f, sizeJitter = .8f)),
        BrushSet.ELEMENTS),
    // Decor
    HEARTS(72, "Hearts", lib(LibraryBrush(StampShape.HEART, 1.3f, minSize = .6f, scatter = .7f, sizeJitter = .5f)), BrushSet.DECOR),
    STAR_TRAIL(73, "Star Trail", lib(LibraryBrush(StampShape.STAR, 1.2f, minSize = .5f, scatter = .5f, sizeJitter = .6f,
        angle = StampAngle.RANDOM)), BrushSet.DECOR),
    POLKA_DOTS(74, "Polka Dots", lib(LibraryBrush(StampShape.HARD, 1.8f, minSize = .9f)), BrushSet.DECOR),
    FLOWERS(75, "Flowers", lib(LibraryBrush(StampShape.FLOWER, 1.4f, minSize = .6f, scatter = .7f, sizeJitter = .5f,
        angle = StampAngle.RANDOM)), BrushSet.DECOR),
    DIAMOND_CHAIN(76, "Diamond Chain", lib(LibraryBrush(StampShape.DIAMOND, .85f, minSize = .8f, angle = StampAngle.FOLLOW)),
        BrushSet.DECOR),
    // Hair & Fur
    FINE_HAIR(77, "Fine Hair", lib(LibraryBrush(StampShape.STRANDS, .03f, minSize = .3f, pressureGamma = 1.4f, flow = .9f,
        angle = StampAngle.FOLLOW)), BrushSet.HAIR),
    WAVY_HAIR(78, "Wavy Hair", lib(LibraryBrush(StampShape.STRANDS, .04f, minSize = .45f, flow = .85f, scatter = .06f,
        sizeJitter = .1f, angle = StampAngle.FOLLOW)), BrushSet.HAIR),
    HAIR_HIGHLIGHT(79, "Hair Highlight", lib(LibraryBrush(StampShape.STRANDS, .04f, minSize = .2f, flow = .45f, pressureFlow = .8f,
        angle = StampAngle.FOLLOW)), BrushSet.HAIR),
    FUR(80, "Fur", lib(LibraryBrush(StampShape.FUR, .25f, minSize = .6f, scatter = .2f, sizeJitter = .3f,
        angle = StampAngle.FOLLOW, angleOffset = 90f)), BrushSet.HAIR),
    SOFT_FUR(81, "Soft Fur", lib(LibraryBrush(StampShape.FUR, .3f, minSize = .7f, flow = .55f, scatter = .35f, sizeJitter = .4f,
        angle = StampAngle.RANDOM)), BrushSet.HAIR),
    // Grunge
    RUST(82, "Rust", lib(LibraryBrush(StampShape.GRUNGE, .35f, minSize = .7f, flow = .75f, scatter = .4f, sizeJitter = .3f,
        angle = StampAngle.RANDOM, grain = GrainKind.COARSE, grainScale = 1.5f)), BrushSet.GRUNGE),
    SCRATCHES(83, "Scratches", lib(LibraryBrush(StampShape.SCRATCH, .6f, minSize = .7f, scatter = .6f, sizeJitter = .5f,
        angle = StampAngle.RANDOM)), BrushSet.GRUNGE),
    PAINT_SPLATTER(84, "Paint Splatter", lib(LibraryBrush(StampShape.SPLATTER, 1.2f, minSize = .6f, scatter = 1.2f, sizeJitter = .7f,
        angle = StampAngle.RANDOM)), BrushSet.GRUNGE),
    DIRT(85, "Dirt", lib(LibraryBrush(StampShape.SPECKLE, .4f, minSize = .7f, flow = .5f, scatter = .8f, sizeJitter = .6f,
        angle = StampAngle.RANDOM, grain = GrainKind.COARSE)), BrushSet.GRUNGE),
    WORN_EDGE(86, "Worn Edge", lib(LibraryBrush(StampShape.ROUGH, .15f, minSize = .5f, flow = .85f, angle = StampAngle.RANDOM,
        grain = GrainKind.COARSE, grainScale = 1.5f)), BrushSet.GRUNGE);

    constructor(id: Int, label: String, pair: Pair<Float, LibraryBrush>, set: BrushSet) : this(id, label, pair.first, pair.second, set)

    val hasGrain get() = this == HB || this == GOUACHE

    /** How far a dab can reach from its point, in point radii (scatter, plus a rotated square stamp). */
    val reach: Float get() = def?.reach ?: 1f

    fun pressureWidth(force: Float): Float {
        def?.let { return it.width(force) }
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
