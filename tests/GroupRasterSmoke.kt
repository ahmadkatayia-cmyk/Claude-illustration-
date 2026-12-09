package com.creatiq.penprobe

/** Pure checks for the layer raster cache used by Select, Hide and Show. */
object GroupRasterSmoke {
    @JvmStatic
    fun main(args: Array<String>) {
        fun stroke(x: Float, y: Float, erase: Boolean = false) =
            Stroke(listOf(Dot(x, y, 10f), Dot(x + 100f, y + 50f, 10f)), erase = erase)
        val plain = SketchLayer("Plain", strokes = listOf(stroke(100f, 200f), stroke(400f, 300f, erase = true)))
        val group = ClipGroup(0, plain, emptyList())

        // Bounds follow painted strokes, ignore erasers, and pad for anti-aliasing.
        val region = checkNotNull(groupRasterRegion(group, 0.5f, 1000, 1000))
        check(region == ReplayRegion(42, 92, 108, 133)) { region }
        check(groupRasterRegion(group, 1f, 300, 220) == ReplayRegion(87, 187, 213, 220))
        check(groupRasterRegion(group, 1f, 150, 150) == null) // ink entirely below this canvas
        check(groupRasterRegion(ClipGroup(0, SketchLayer(), emptyList()), 1f, 100, 100) == null)
        val moved = plain.copy(strokes = plain.strokes + Stroke(emptyList(), selection = SelectionMove(0, 0, 10, 10, dx = 5, dy = 5)))
        check(groupRasterRegion(ClipGroup(0, moved, emptyList()), 1f, 640, 480) == ReplayRegion(0, 0, 640, 480))
        println("Layer raster bounds: painted strokes, erasers, padding, empty layers and saved moves passed.")

        // Pixels are keyed by content: hiding, showing, opacity and position keep the raster.
        check(sameGroupPixels(group, group.copy(first = 7, base = plain.copy(visible = false, opacity = 30, name = "x"))))
        check(!sameGroupPixels(group, group.copy(base = plain.copy(strokes = plain.strokes.toList()))))
        check(!sameGroupPixels(group, group.copy(base = plain.copy(mask = listOf(stroke(1f, 1f))))))
        val child = SketchLayer("Child", strokes = listOf(stroke(120f, 220f)), clipped = true)
        val withChild = group.copy(children = listOf(child))
        check(!sameGroupPixels(group, withChild))
        check(sameGroupPixels(group, group.copy(children = listOf(child.copy(visible = false)))))
        check(group.rasterMatchesRawBase() && !withChild.rasterMatchesRawBase())
        check(!group.copy(base = plain.copy(mask = listOf(stroke(1f, 1f)))).rasterMatchesRawBase())
        println("Layer raster keys: visibility, opacity, edits, masks and clipped children passed.")

        val released = mutableListOf<String>()
        val cache = GroupRasterCache<String>(budget = 30, maxCount = 3) { released += it }
        val a = group
        val b = ClipGroup(1, SketchLayer("B", strokes = listOf(stroke(1f, 1f))), emptyList())
        val c = ClipGroup(2, SketchLayer("C", strokes = listOf(stroke(2f, 2f))), emptyList())
        val d = ClipGroup(3, SketchLayer("D", strokes = listOf(stroke(3f, 3f))), emptyList())
        check(cache.put(a, "a", 10) && cache.put(b, "b", 10) && cache.put(c, "c", 10))
        check(cache.get(a) == "a") // a is now most recently used
        check(cache.put(d, "d", 10) && released == listOf("b") && cache.get(b) == null)
        check(cache.get(a.copy(base = a.base.copy(visible = false))) == "a")
        check(!cache.put(b, "huge", 31) && released.last() == "huge" && cache.size == 3)
        check(cache.put(a, "a2", 10) && released.last() == "a" && cache.get(a) == "a2" && cache.bytes == 30L)
        cache.retain(listOf(a.copy(base = a.base.copy(visible = false)), d))
        check(cache.size == 2 && released.last() == "c")
        cache.trimTo(10)
        check(cache.size == 1 && cache.bytes == 10L)
        cache.clear()
        check(cache.size == 0 && cache.bytes == 0L)
        println("Layer raster cache: LRU eviction, budget, replacement, retain and trim passed.")

        val mib = 1024L * 1024
        check(groupRasterBudget(6L * 1024 * mib, false) == 160 * mib)
        check(groupRasterBudget(3L * 1024 * mib, false) == 96 * mib)
        check(groupRasterBudget(512 * mib, false) == GROUP_RASTER_MIN_BYTES)
        check(groupRasterBudget(8L * 1024 * mib, true) == GROUP_RASTER_MIN_BYTES)
        println("Layer raster budget: scales with device memory within limits passed.")
    }
}
