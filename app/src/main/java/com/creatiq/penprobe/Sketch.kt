package com.creatiq.penprobe

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.math.abs

internal data class Dot(val x: Float, val y: Float, val radius: Float, val force: Float = 1f)
internal const val DEFAULT_INK = 0xff23273e.toInt()
internal const val MAX_POINTS = 100_000
internal const val MAX_ACTIONS = 1_500
/** Hard cap for project files. The editor limit depends on device memory: see History.layerLimit. */
internal const val MAX_LAYERS = 128
internal const val MIN_LAYER_LIMIT = 16
internal const val MAX_LAYER_NAME = 32
private val LEGACY_LAYER_NAME = Regex("Layer [1-8]")

internal fun validLayerName(name: String) = name.length in 1..MAX_LAYER_NAME &&
    name == name.trim() && name.none { it.isISOControl() }
internal const val MAX_MOVES = 96

/** Colors below encode hidden coverage, not the UI-facing mask shade. */
internal enum class MaskShade(val label: String, val coverageColor: Int) {
    BLACK("Black · Hide", 0xffffffff.toInt()),
    GRAY("Gray · 50%", 0xff808080.toInt()),
    WHITE("White · Reveal", 0xff000000.toInt());
}

internal fun Stroke.validMaskStroke() =
    points.isNotEmpty() && selection == null && !erase && tip == BrushTip.CLASSIC &&
        recipe == BrushRecipe.BASE && !alphaLocked && MaskShade.entries.any { it.coverageColor == color }


internal data class InkBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun union(o: InkBounds) = InkBounds(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
}

internal data class Stroke(val points: List<Dot>, val color: Int = DEFAULT_INK, val erase: Boolean = false,
                           val tip: BrushTip = BrushTip.CLASSIC, val selection: SelectionMove? = null,
                           val recipe: BrushRecipe = BrushRecipe.BASE, val alphaLocked: Boolean = false,
                           val retainSelection: Boolean = false,
                           /** Painted inside this selection only (an unmoved selection shape). */
                           val clip: SelectionMove? = null) {
    // A cutout only clears local pixels; a move can read from different rows.
    val readsOtherRows get() = selection != null && !retainSelection
    // The sketch can be rendered by gallery IO and the editor at the same time.
    val bounds by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        // Scattered and rotated library stamps land outside the pen path.
        val reach = recipe.reach(tip)
        for (p in points) {
            val pr = p.radius * reach
            l = minOf(l, p.x - pr); t = minOf(t, p.y - pr)
            r = maxOf(r, p.x + pr); b = maxOf(b, p.y + pr)
        }
        InkBounds(l, t, r, b)
    }
}

internal data class RenderBands(val below: List<SketchLayer>, val middle: SketchLayer?, val above: List<SketchLayer>) {
    companion object {
        fun from(state: LayerState) = RenderBands(
            state.layers.subList(0, state.active).filter { it.shown && it.opacity > 0 && it.hasPixels() },
            state.layer.takeIf { it.shown && it.hasPixels() },
            state.layers.subList(state.active + 1, state.layers.size).filter { it.shown && it.opacity > 0 && it.hasPixels() })
    }
}

internal fun sameBand(a: List<SketchLayer>, b: List<SketchLayer>): Boolean =
    a.size == b.size && a.indices.all { a[it].opacity == b[it].opacity && a[it].image === b[it].image && a[it].strokes === b[it].strokes && a[it].mask === b[it].mask }

/** Return only a true tail edit, comparing shared immutable strokes by reference. */
internal fun addedTail(before: List<Stroke>, after: List<Stroke>): Stroke? =
    if (after.size == before.size + 1 && before.indices.all { before[it] === after[it] }) after.last() else null

/** Tracks what is in the existing active artwork bitmap, independently of visibility. */
internal sealed interface ActiveReplay {
    data object Keep : ActiveReplay
    data object Full : ActiveReplay
    data class Append(val stroke: Stroke) : ActiveReplay
    data class Repair(val removed: Stroke) : ActiveReplay
}

internal fun planActiveReplay(previous: List<Stroke>?, next: List<Stroke>, visible: Boolean): ActiveReplay {
    if (!visible || previous === next) return ActiveReplay.Keep
    if (previous == null) return ActiveReplay.Full
    val removed = addedTail(next, previous)
    if (removed != null) return if (removed.selection != null) ActiveReplay.Full else ActiveReplay.Repair(removed)
    return addedTail(previous, next)?.let(ActiveReplay::Append) ?: ActiveReplay.Full
}

internal fun layerAlpha(percent: Int): Int = (percent.coerceIn(0, 100) * 255 + 50) / 100

internal data class SketchLayer(
    val name: String = "Layer 1",
    val visible: Boolean = true,
    val strokes: List<Stroke> = emptyList(),
    val opacity: Int = 100,
    val clipped: Boolean = false,
    val mask: List<Stroke>? = null,
    val alphaLock: Boolean = false,
    val image: LayerImage? = null,
    val blend: LayerBlend = LayerBlend.NORMAL,
    /** ColorDrop on any other layer follows this layer's lines. At most one layer is the reference. */
    val reference: Boolean = false,
    /** The folder this layer is in, or null. A group's layers are always next to each other. */
    val group: LayerGroup? = null,
    /** Text it was made from; editable while the layer still shows exactly that text ([editableText]). */
    val text: TextSpec? = null
) {
    /** Drawn: the layer and its group are both visible. */
    val shown get() = visible && group?.visible != false
    /** The text can be edited: the layer's picture is still the one made from it, with nothing drawn on top. */
    val editableText get() = text?.takeIf { image != null && it.madeImage === image && strokes.isEmpty() && mask == null }
}

/**
 * An editable text layer's text and style. Fonts are the built-in families by index; sizes are fractions
 * of the canvas height and the position is the text's centre in canvas pixels.
 */
internal data class TextSpec(
    val text: String, val font: Int = 0, val bold: Boolean = false, val italic: Boolean = false,
    val sizeFraction: Float = .06f, val align: Int = 1, val tracking: Float = 0f, val leading: Float = 1f,
    val underline: Boolean = false, val outline: Boolean = false, val caps: Boolean = false, val opacity: Float = 1f,
    val color: Int = 0xff000000.toInt(), val cx: Float = 0f, val cy: Float = 0f,
    /** The picture this text was rendered into (identity). */
    val madeImage: LayerImage? = null
) {
    fun valid(w: Float, h: Float) = text.isNotBlank() && text.length <= MAX_TEXT_LENGTH && font in 0 until TEXT_FONT_COUNT &&
        sizeFraction in .01f..MAX_TEXT_SIZE && align in 0..2 && tracking in -.1f..0.5f && leading in .5f..2.5f &&
        opacity in 0f..1f && color ushr 24 == 255 && cx in 0f..w && cy in 0f..h
}

internal const val MAX_TEXT_LENGTH = 2000
internal const val TEXT_FONT_COUNT = 10
internal const val MAX_TEXT_SIZE = .3f
/** A layer folder. Every member layer holds the same value, so the group exists while it has layers. */
internal data class LayerGroup(val id: Int, val name: String, val visible: Boolean = true,
                                val opacity: Int = 100,
                                /** null = Pass Through: the layers blend with what is below as if there were no folder. */
                                val blend: LayerBlend? = null) {
    /** Drawn as one image (then faded and blended), rather than layer by layer. */
    val isolated get() = opacity < 100 || blend != null
}
internal fun SketchLayer.hasPixels() = image != null || strokes.isNotEmpty()
internal const val MAX_IMAGE_BYTES = 192 * 1024 * 1024
internal const val MAX_IMAGE_PIXELS = 12_000_000L
internal data class Sketch(
    val width: Float,
    val height: Float,
    val layers: List<SketchLayer> = listOf(SketchLayer()),
    val active: Int = 0,
    /** Selections the artist saved to load again (Selection › Save). */
    val savedSelections: List<SelectionMove> = emptyList()
)

internal const val MAX_SAVED_SELECTIONS = 12

/** Closing a clean saved document does not rewrite it or change its gallery order. */
internal fun needsGalleryExitSave(savedId: String?, dirty: Boolean, persistedActive: Int?, active: Int) =
    savedId == null || dirty || persistedActive != active

internal data class LayerState(val layers: List<SketchLayer> = listOf(SketchLayer()), val active: Int = 0) {
    val layer get() = layers[active]
    val strokes get() = layers.sumOf { it.strokes.size + (it.mask?.size ?: 0) }
    val points get() = layers.sumOf { l -> l.strokes.sumOf { it.points.size } + (l.mask?.sumOf { it.points.size } ?: 0) }
    val moves get() = layers.sumOf { l -> l.strokes.count { it.selection != null } }
}

/** A reopened project may reuse in-memory compositing only for the exact saved document and active layer. */
internal fun retainOpenLayerState(loaded: Sketch, currentWidth: Float, currentHeight: Float,
                                  current: LayerState, canReuse: Boolean): Sketch? =
    if (canReuse && loaded.width == currentWidth && loaded.height == currentHeight &&
        loaded.active == current.active && loaded.layers == current.layers) {
        // Render cache keys use immutable stroke and mask list identity.
        loaded.copy(layers = current.layers)
    } else null

internal class LayerHistory {
    private val before = ArrayDeque<LayerState>()
    private val after = ArrayDeque<LayerState>()
    var state = LayerState()
        private set
    val canUndo get() = before.isNotEmpty()

    /** Undo memory: picture-layer PNGs kept only by undo/redo steps (shared ones counted once). */
    fun memorySummary(): String {
        val mb = 1024.0 * 1024.0
        val current = state.layers.mapNotNull { it.image }
        val currentTiles = pictureTiles(current)
        val history = (before.asSequence() + after.asSequence()).flatMap { it.layers.asSequence() }
            .mapNotNull { it.image }.toList()
        val extraBytes = pictureBytes(history, exclude = currentTiles)
        val currentBytes = pictureBytes(current)
        val tiled = current.count { it.tiled }
        return String.format(java.util.Locale.US,
            "Undo history: %d undo + %d redo steps · pictures only in history: %.1f of %.0f MB · pictures in the drawing: %d (%d tiled), %.1f MB",
            before.size, after.size, extraBytes / mb, pictureBudget / mb, current.size, tiled, currentBytes / mb)
    }
    val canRedo get() = after.isNotEmpty()

    private fun commit(next: LayerState): Boolean {
        if (next == state) return false
        before.addLast(state)
        if (before.size > 72) before.removeFirst()
        state = next
        after.clear()
        // Picture steps (fills, filters, smudge, merges) keep a whole layer each; drop the oldest
        // steps rather than let them fill the app's memory.
        while (before.size > 1 && historyOnlyPictureBytes() > pictureBudget) before.removeFirst()
        return true
    }

    /** Most memory the undo steps may keep in pictures the drawing no longer shows. */
    var pictureBudget: Long = (Runtime.getRuntime().maxMemory() / 4).coerceIn(48L shl 20, 256L shl 20)

    /** Bytes of picture tiles that only undo steps hold (tiles shared with the drawing cost nothing extra). */
    private fun historyOnlyPictureBytes(): Long =
        pictureBytes(before.flatMap { s -> s.layers.mapNotNull { it.image } },
            exclude = pictureTiles(state.layers.mapNotNull { it.image }))

    private fun edit(index: Int = state.active, change: (SketchLayer) -> SketchLayer): Boolean {
        if (index !in state.layers.indices) return false
        val next = state.layers.toMutableList()
        next[index] = change(next[index])
        return commit(state.copy(layers = next))
    }

    /** Swap a layer for one that draws the same pixels (baked strokes). Not an undo step. */
    fun replaceEquivalent(index: Int, layer: SketchLayer) {
        if (index !in state.layers.indices) return
        state = state.copy(layers = state.layers.toMutableList().also { it[index] = layer })
    }

    /** The same pixels in a new form (a single PNG re-stored as tiles), in the drawing and every undo step. */
    fun replaceImageEverywhere(old: LayerImage, new: LayerImage) {
        fun fix(s: LayerState) = if (s.layers.none { it.image === old }) s
            else s.copy(layers = s.layers.map {
                if (it.image !== old) it
                else it.copy(image = new, text = it.text?.let { t -> if (t.madeImage === old) t.copy(madeImage = new) else t })
            })
        state = fix(state)
        for (i in before.indices) before[i] = fix(before[i])
        for (i in after.indices) after[i] = fix(after[i])
    }

    /** Edited text: the layer's picture and text are replaced (one undo step). */
    fun replaceText(index: Int, image: LayerImage, spec: TextSpec): Boolean =
        edit(index) { it.copy(image = image, strokes = emptyList(), text = spec.copy(madeImage = image)) }

    /** ColorDrop result: the layer's pixels become [image] (its strokes are already in it). An undo step. */
    fun fillLayer(index: Int, image: LayerImage, strokes: List<Stroke> = emptyList()): Boolean =
        edit(index) { it.copy(image = image, strokes = strokes) }

    fun select(index: Int): Boolean {
        if (index !in state.layers.indices || index == state.active) return false
        state = state.copy(active = index)
        return true
    }

    private fun nameAvailable(name: String, ignoreIndex: Int = -1): Boolean =
        state.layers.indices.none { i -> i != ignoreIndex && state.layers[i].name.equals(name, ignoreCase = true) }

    /** How many layers this document may have on this device (set by the editor from its memory budget). */
    var layerLimit = MIN_LAYER_LIMIT

    private fun insertAbove(layer: SketchLayer, afterIndex: Int = state.active): Boolean {
        if (state.layers.size >= layerLimit) return false
        val next = state.layers.toMutableList()
        // New independent layers go above the group so existing clipping links don't change.
        var target = afterIndex + 1
        if (!layer.clipped) while (target < next.size && next[target].clipped) target++
        // A new layer goes into the folder of the layer beneath it, so folders stay in one piece.
        next.add(target, layer.copy(group = next.getOrNull(target - 1)?.group))
        return commit(LayerState(next, target))
    }

    fun addLayer(): Boolean {
        if (state.layers.size >= layerLimit) return false
        val unused = (1..MAX_LAYERS).first { nameAvailable("Layer $it") }
        return insertAbove(SketchLayer(name = "Layer $unused"))
    }

    /** A new picture layer above the active one (text, imports), named from [wanted] and kept unique. */
    fun addPictureLayer(wanted: String, image: LayerImage, text: TextSpec? = null, atTop: Boolean = false): Boolean {
        if (state.layers.size >= layerLimit) return false
        if (state.layers.sumOf { it.image?.bytes ?: 0L } + image.bytes > MAX_IMAGE_BYTES) return false
        val stem = wanted.replace('\n', ' ').trim().ifEmpty { "Text" }.take(MAX_LAYER_NAME - 3).trim()
        val name = (sequenceOf(stem) + (2..MAX_LAYERS).asSequence().map { "$stem $it" })
            .first { validLayerName(it) && nameAvailable(it) }
        val layer = SketchLayer(name = name, image = image, text = text?.copy(madeImage = image))
        return if (atTop) insertAbove(layer, state.layers.lastIndex) else insertAbove(layer)
    }

    fun canRename(name: String): Boolean = validLayerName(name) && nameAvailable(name, state.active)

    fun renameLayer(name: String): Boolean =
        canRename(name) && edit { it.copy(name = name) }

    private fun insertCopy(source: SketchLayer, selection: SelectionMove? = null, sourceIndex: Int = state.active): Boolean {
        if (state.layers.size >= layerLimit) return false
        val sourceImage = source.image
        if (sourceImage != null && state.layers.sumOf { it.image?.bytes ?: 0L } + sourceImage.bytes > MAX_IMAGE_BYTES) return false
        val extra = if (selection == null) 0 else 1
        if (state.strokes + source.strokes.size + (source.mask?.size ?: 0) + extra > MAX_ACTIONS ||
            state.points + source.strokes.sumOf { it.points.size } + (source.mask?.sumOf { it.points.size } ?: 0) > MAX_POINTS ||
            state.moves + source.strokes.count { it.selection != null } + extra > MAX_MOVES) return false
        for (i in 1..MAX_LAYERS + 1) {
            val suffix = if (i == 1) " Copy" else " Copy $i"
            var stem = source.name.take(MAX_LAYER_NAME - suffix.length)
            if (stem.lastOrNull()?.isHighSurrogate() == true) stem = stem.dropLast(1)
            val name = stem.trimEnd() + suffix
            if (nameAvailable(name)) {
                val copy = if (selection == null) source.copy(name = name, reference = false) else source.copy(reference = false,
                    name = name, alphaLock = false,
                    strokes = source.strokes + Stroke(emptyList(), selection = selection, retainSelection = true))
                return insertAbove(copy, sourceIndex)
            }
        }
        return false
    }

    fun duplicateLayer(index: Int = state.active): Boolean =
        state.layers.getOrNull(index)?.let { insertCopy(it, sourceIndex = index) } ?: false

    /** The snapshot shares immutable strokes and mask data, not subsequent edits. */
    fun copySelection(selection: SelectionMove, width: Int, height: Int): Boolean {
        val source = state.layer
        if (!source.shown || !source.hasPixels() || selection.moved || !selection.valid(width, height)) return false
        return insertCopy(source, selection)
    }

    fun move(delta: Int): Boolean {
        if (delta !in listOf(-1, 1)) return false
        val active = state.active
        val target = active + delta
        if (target !in state.layers.indices) return false
        val next = state.layers.toMutableList()
        if (state.layer.clipped) {
            // Moving a clipped layer to immediately above another base reassigns it.
            // It can never move beneath every base.
            if (target == 0) return false
            val moved = next.removeAt(active)
            next.add(target, moved)
            // It belongs to its (possibly new) base's folder.
            val base = (target - 1 downTo 0).first { !next[it].clipped }
            next[target] = moved.copy(group = next[base].group)
            return commit(LayerState(next, target))
        }
        val groups = clipGroups(state.layers)
        val from = groups.indexOfFirst { it.first == active }
        val to = from + delta
        val blocks = groups.map { listOf(it.base) + it.children }.toMutableList()
        val mine = state.layer.group
        val theirs = blocks.getOrNull(to)?.first()?.group
        if (mine?.id != theirs?.id) {
            // At a folder's edge a move first leaves the folder, or joins the folder next to it.
            val joined = if (mine != null) null else theirs
            blocks[from] = blocks[from].map { it.copy(group = joined) }
            return commit(state.copy(layers = blocks.flatten()))
        }
        if (to !in groups.indices) return false
        val moved = blocks.removeAt(from)
        blocks.add(to, moved)
        return commit(LayerState(blocks.flatten(), blocks.take(to).sumOf { it.size }))
    }

    /**
     * Drag and drop in the layers panel: move layers [first, end) so they sit directly above the layer
     * now at [below] (-1: at the bottom). Non-clipped layers take folder [group] when [setGroup] (a
     * dragged folder keeps its own). A clipped layer takes its new base's folder, and loses clipping
     * at the bottom. Refused if it would split a folder or a base from its clipped layers.
     */
    fun moveTo(first: Int, end: Int, below: Int, group: LayerGroup?, setGroup: Boolean): Boolean =
        moveUnits(listOf(first until end), below, group, setGroup)

    /** The clip blocks (a base and its clipped layers) covering [indices], bottom to top. */
    fun blocksOf(indices: Collection<Int>): List<IntRange> {
        val blocks = clipGroups(state.layers)
        return blocks.filter { b -> indices.any { it in b.first until b.end } }.map { it.first until it.end }
    }

    /**
     * Move several runs of layers together, in their order, so they sit directly above the layer at
     * [below] (-1: at the bottom). See moveTo for folders and clipping.
     */
    fun moveUnits(ranges: List<IntRange>, below: Int, group: LayerGroup?, setGroup: Boolean,
                  newState: Boolean = true): Boolean {
        val layers = state.layers
        if (ranges.isEmpty() || ranges.any { it.isEmpty() || it.first < 0 || it.last >= layers.size }) return false
        val inUnit = BooleanArray(layers.size)
        for (r in ranges) for (i in r) inUnit[i] = true
        if (below < -1 || below >= layers.size) return false
        var anchor = below
        while (anchor >= 0 && inUnit[anchor]) anchor--
        val activeLayer = layers[state.active]
        val unitIndices = layers.indices.filter { inUnit[it] }
        var unit = unitIndices.map { layers[it] }
        val rest = layers.filterIndexed { i, _ -> !inUnit[i] }.toMutableList()
        var at = if (anchor < 0) 0 else rest.indexOf(layers[anchor]) + 1
        val single = unit.size == 1 && unit[0].clipped
        if (!single) while (at < rest.size && rest[at].clipped) at++ // never between a base and its clipped layers
        if (single) {
            unit = if (at == 0) listOf(unit[0].copy(clipped = false, group = if (setGroup) group else unit[0].group))
                else listOf(unit[0].copy(group = rest[(at - 1 downTo 0).first { !rest[it].clipped }].group))
        } else {
            if (unit[0].clipped) return false
            if (setGroup) unit = unit.map { it.copy(group = group) }
        }
        rest.addAll(at, unit)
        if (rest == layers) return false
        // Every folder must stay one run, and clipped layers must share their base's folder.
        val seen = HashSet<Int>()
        for (i in rest.indices) {
            val id = rest[i].group?.id
            if (id != null && (i == 0 || rest[i - 1].group?.id != id) && !seen.add(id)) return false
            if (rest[i].clipped && (i == 0 || rest[i - 1].group?.id != id)) return false
        }
        val activeInUnit = unitIndices.indexOf(state.active)
        val active = if (activeInUnit >= 0) at + activeInUnit else rest.indexOfFirst { it === activeLayer }
        return commit(LayerState(rest, active.coerceIn(0, rest.lastIndex)))
    }

    /** Gather the selected layers (with their clipped layers) into a new folder where the top one was. */
    fun groupLayers(indices: Collection<Int>): Boolean {
        val ranges = blocksOf(indices)
        if (ranges.isEmpty()) return false
        val id = (state.layers.maxOfOrNull { it.group?.id ?: 0 } ?: 0) + 1
        val used = state.layers.mapNotNull { it.group?.name }.toSet()
        val group = LayerGroup(id, (1..MAX_LAYERS).map { "Group $it" }.first { it !in used })
        val top = ranges.last()
        val below = top.first - 1
        if (moveUnits(ranges, below, group, setGroup = true)) return true
        // That spot is inside another folder: put the new folder just above it.
        val other = state.layers.getOrNull(below)?.group ?: return false
        val otherTop = state.layers.indexOfLast { it.group?.id == other.id }
        return moveUnits(ranges, otherTop, group, setGroup = true)
    }

    /** Replace the layers at [indices] with [result], placed where the lowest of them was. One undo step. */
    fun mergeLayers(indices: Collection<Int>, result: SketchLayer): Boolean {
        val set = indices.filter { it in state.layers.indices }.toSet()
        if (set.size < 2) return false
        val bottom = set.min()
        val kept = state.layers.filterIndexed { i, _ -> i !in set }.sumOf { it.image?.bytes ?: 0L }
        if (kept + (result.image?.bytes ?: 0L) > MAX_IMAGE_BYTES) return false
        val next = ArrayList<SketchLayer>(state.layers.size - set.size + 1)
        var active = 0
        for ((i, layer) in state.layers.withIndex()) {
            if (i == bottom) { active = next.size; next += result } else if (i !in set) next += layer
        }
        if (next[0].clipped) next[0] = next[0].copy(clipped = false)
        return commit(LayerState(next, active))
    }

    /** Delete several layers in one step. At least one layer must remain. */
    fun deleteLayers(indices: Collection<Int>): Boolean {
        val doomed = indices.filter { it in state.layers.indices }.toSet()
        if (doomed.isEmpty() || doomed.size >= state.layers.size) return false
        val next = ArrayList<SketchLayer>()
        var unclip = false
        for ((i, layer) in state.layers.withIndex()) {
            if (i in doomed) { if (!layer.clipped) unclip = true; continue }
            if (!layer.clipped) unclip = false
            next += if (layer.clipped && (unclip || next.isEmpty())) layer.copy(clipped = false) else layer
        }
        val activeLayer = state.layer
        val active = next.indexOfFirst { it === activeLayer }.takeIf { it >= 0 }
            ?: (state.active - doomed.count { it < state.active }).coerceIn(0, next.lastIndex)
        return commit(LayerState(next, active))
    }

    private fun groupOf(id: Int) = state.layers.firstOrNull { it.group?.id == id }?.group

    /** Put the active layer (with its clipped layers) in a new folder. */
    fun newGroup(): Boolean {
        if (state.layer.group != null) return false
        val clip = clipGroups(state.layers).first { state.active in it.first until it.end }
        val id = (state.layers.maxOfOrNull { it.group?.id ?: 0 } ?: 0) + 1
        val used = state.layers.mapNotNull { it.group?.name }.toSet()
        val group = LayerGroup(id, (1..MAX_LAYERS).map { "Group $it" }.first { it !in used })
        return commit(state.copy(layers = state.layers.mapIndexed { i, l ->
            if (i in clip.first until clip.end) l.copy(group = group) else l
        }))
    }

    private fun updateGroup(id: Int, change: (LayerGroup) -> LayerGroup?): Boolean {
        val group = groupOf(id) ?: return false
        val next = change(group)
        if (next == group) return false
        return commit(state.copy(layers = state.layers.map { if (it.group?.id == id) it.copy(group = next) else it }))
    }

    fun toggleGroup(id: Int) = updateGroup(id) { it.copy(visible = !it.visible) }
    fun renameGroup(id: Int, name: String) = validLayerName(name) && updateGroup(id) { it.copy(name = name) }
    fun ungroup(id: Int) = updateGroup(id) { null }
    fun setGroupStyle(id: Int, opacity: Int, blend: LayerBlend?) =
        opacity in 0..100 && updateGroup(id) { it.copy(opacity = opacity, blend = blend) }

    /** Take the active layer out of its folder, placing it just above the folder. */
    fun leaveGroup(): Boolean {
        val group = state.layer.group ?: return false
        val groups = clipGroups(state.layers)
        val blocks = groups.map { listOf(it.base) + it.children }.toMutableList()
        val from = groups.indexOfFirst { state.active in it.first until it.end }
        val moved = blocks.removeAt(from).map { it.copy(group = null) }
        val last = blocks.indexOfLast { it.first().group?.id == group.id }
        val to = if (last < 0) from else last + 1
        blocks.add(to, moved)
        val base = blocks.take(to).sumOf { it.size }
        return commit(LayerState(blocks.flatten(), base + (state.active - groups[from].first)))
    }

    /** Delete a folder and its layers. At least one layer must remain. */
    fun deleteGroup(id: Int): Boolean {
        val run = state.layers.indices.filter { state.layers[it].group?.id == id }
        if (run.isEmpty() || run.size >= state.layers.size) return false
        val next = state.layers.filterIndexed { i, _ -> i !in run }
        val active = when {
            state.active < run.first() -> state.active
            state.active > run.last() -> state.active - run.size
            else -> (run.first() - 1).coerceAtLeast(0)
        }
        return commit(LayerState(next, active.coerceIn(0, next.lastIndex)))
    }

    fun removeActive(): Boolean = removeLayer(state.active)

    fun removeLayer(index: Int): Boolean {
        if (state.layers.size <= 1 || index !in state.layers.indices) return false
        val next = state.layers.toMutableList()
        val deleted = next.removeAt(index)
        if (!deleted.clipped) {
            var i = index
            while (i < next.size && next[i].clipped) {
                next[i] = next[i].copy(clipped = false)
                i++
            }
        }
        val active = when {
            index < state.active -> state.active - 1
            else -> state.active.coerceAtMost(next.lastIndex)
        }
        return commit(LayerState(next, active))
    }

    fun toggleClip(): Boolean =
        state.active > 0 && edit { it.copy(clipped = !it.clipped) }

    fun toggle(index: Int = state.active) = edit(index) { it.copy(visible = !it.visible) }
    fun clear() = !state.layer.alphaLock && edit { it.copy(strokes = emptyList(), image = null) }
    fun toggleAlphaLock() = edit { it.copy(alphaLock = !it.alphaLock) }
    fun toggleReference(): Boolean {
        val on = !state.layer.reference
        val next = state.layers.mapIndexed { i, l ->
            val want = on && i == state.active
            if (l.reference == want) l else l.copy(reference = want)
        }
        return commit(state.copy(layers = next))
    }
    fun setBlend(blend: LayerBlend): Boolean =
        blend != state.layer.blend && edit { it.copy(blend = blend) }
    fun setOpacity(percent: Int): Boolean =
        percent in 0..100 && edit { it.copy(opacity = percent) }

    fun addStroke(stroke: Stroke): Boolean {
        val locked = state.layer.alphaLock
        if (stroke.points.isEmpty() || stroke.selection != null || !state.layer.shown ||
            (locked && stroke.erase) || state.strokes >= MAX_ACTIONS ||
            state.points + stroke.points.size > MAX_POINTS) return false
        return edit { it.copy(strokes = it.strokes + stroke.copy(alphaLocked = locked)) }
    }

    /** Several strokes as one undo step (a symmetric stroke and its mirrors). */
    fun addStrokes(strokes: List<Stroke>): Boolean {
        if (strokes.size == 1) return addStroke(strokes[0])
        val locked = state.layer.alphaLock
        if (strokes.isEmpty() || strokes.any { it.points.isEmpty() || it.selection != null || (locked && it.erase) } ||
            !state.layer.shown || state.strokes + strokes.size > MAX_ACTIONS ||
            state.points + strokes.sumOf { it.points.size } > MAX_POINTS) return false
        return edit { it.copy(strokes = it.strokes + strokes.map { s -> s.copy(alphaLocked = locked) }) }
    }

    fun addMask(): Boolean = state.layer.mask == null && edit { it.copy(mask = emptyList()) }
    fun removeMask(): Boolean = state.layer.mask != null && edit { it.copy(mask = null) }
    fun clearMask(): Boolean = state.layer.mask?.isNotEmpty() == true && edit { it.copy(mask = emptyList()) }
    fun paintMask(stroke: Stroke): Boolean {
        val mask = state.layer.mask ?: return false
        if (!state.layer.shown || !stroke.validMaskStroke() || state.strokes >= MAX_ACTIONS ||
            state.points + stroke.points.size > MAX_POINTS) return false
        return edit { it.copy(mask = mask + stroke) }
    }

    fun moveSelection(move: SelectionMove, width: Int, height: Int): Boolean {
        if (!move.moved || !move.valid(width, height) || !state.layer.shown || state.layer.alphaLock ||
            !state.layer.hasPixels() || state.strokes >= MAX_ACTIONS || state.moves >= MAX_MOVES) return false
        return edit { it.copy(strokes = it.strokes + Stroke(emptyList(), selection = move)) }
    }

    fun undo(): Boolean {
        if (!canUndo) return false
        after.addLast(state)
        state = before.removeLast()
        return true
    }

    fun redo(): Boolean {
        if (!canRedo) return false
        before.addLast(state)
        state = after.removeLast()
        return true
    }

    fun replace(sketch: Sketch) {
        state = LayerState(sketch.layers, sketch.active)
        before.clear()
        after.clear()
    }
}

internal class SketchTypeException(val isImage: Boolean) :
    IOException(if (isImage) "Image, not an editable project" else "Unsupported project signature")

internal object SketchCodec {
    private const val LEGACY = 0x43525132
    private const val LAYERED = 0x43525133
    private const val COLORED = 0x43525134
    private const val OPACITY = 0x43525135
    private const val TIPS = 0x43525136
    private const val MOVES = 0x43525137
    private const val LASSO = 0x43525138
    private const val TRANSFORM = 0x43525139
    private const val RECIPES = 0x43525141
    private const val LAYER_ALPHA = 0x43525142
    private const val LAYER_NAMES = 0x43525143
    private const val CLIPPING = 0x43525144
    private const val MASKS = 0x43525145
    private const val ALPHA_LOCK = 0x43525146
    private const val COMPOUND_SELECTION = 0x43525147

    private const val SELECTION_COPY = 0x43525148

    private const val PHOTO_LAYER = 0x43525149

    private const val BLEND_MODES = 0x4352514A

    private const val REFERENCE_LAYER = 0x4352514B

    private const val LAYER_GROUPS = 0x4352514C

    private const val GROUP_STYLE = 0x4352514D

    /** Strokes may carry a Brush Studio brush definition. */
    private const val CUSTOM_BRUSHES = 0x4352514E

    /** Pictures may be stored as tiles (each a PNG, with a pixel hash). */
    private const val TILED_IMAGES = 0x4352514F

    /** Selection moves may scale each axis on its own (and flip). */
    private const val SELECTION_STRETCH = 0x43525150

    /** Strokes may be limited to a selection. */
    private const val STROKE_CLIP = 0x43525151

    /** Saved selections follow the layers. */
    private const val SAVED_SELECTIONS = 0x43525152

    /** Clip and saved selections carry a feather radius. */
    private const val FEATHER = 0x43525153

    /** Selection moves may be distorted onto four free corners. */
    private const val DISTORT = 0x43525154

    /** Text layers keep their text, to be edited again. */
    private const val TEXT_LAYERS = 0x43525155

    private fun writeClipShape(out: DataOutputStream, m: SelectionMove, withFeather: Boolean = false) {
        if (withFeather) out.writeFloat(m.feather)
        out.writeInt(m.left); out.writeInt(m.top); out.writeInt(m.right); out.writeInt(m.bottom)
        out.writeShort(m.outline.size)
        for (p in m.outline) { out.writeShort(p.x); out.writeShort(p.y) }
        out.writeByte(m.parts.size)
        for ((subtract, shape) in m.parts) { out.writeBoolean(subtract); writeClipShape(out, shape) }
    }

    private fun readClipShape(input: DataInputStream, w: Int, h: Int, nested: Boolean, withFeather: Boolean = false): SelectionMove {
        val feather = if (withFeather) input.readFloat() else 0f
        require(feather in 0f..MAX_FEATHER)
        val l = input.readInt(); val t = input.readInt(); val r = input.readInt(); val b = input.readInt()
        val n = input.readUnsignedShort()
        require(n == 0 || n in 3..MAX_LASSO_POINTS)
        val outline = List(n) { SelectionPoint(input.readUnsignedShort(), input.readUnsignedShort()) }
        val partCount = input.readUnsignedByte()
        require(partCount == 0 || (!nested && partCount in 2..MAX_SELECTION_PARTS))
        val parts = List(partCount) { SelectionPart(input.readBoolean(), readClipShape(input, w, h, true)) }
        val m = SelectionMove(l, t, r, b, outline = outline, parts = parts, feather = feather)
        require(m.valid(w, h) && !m.moved)
        return m
    }

    fun readSize(input: DataInputStream): Pair<Int, Int> {
        val signature = input.readInt()
        require(signature == LEGACY || signature in LAYERED..TEXT_LAYERS)
        val width = input.readFloat()
        val height = input.readFloat()
        require(width in 1f..8192f && height in 1f..8192f)
        return Math.round(width) to Math.round(height)
    }

    private fun validateImage(png: ByteArray, width: Float, height: Float) {
        require(png.size >= 33)
        val header = java.nio.ByteBuffer.wrap(png)
        require(header.long == 0x89504e470d0a1a0aUL.toLong())
        require(header.int == 13 && header.int == 0x49484452)
        val w = header.int
        val h = header.int
        require(w in 1..8192 && h in 1..8192 && w.toLong() * h <= MAX_IMAGE_PIXELS)
        require(w.toFloat() == width && h.toFloat() == height)
    }

    fun write(out: DataOutputStream, sketch: Sketch) {
        // Retain backwards readability for projects that only contain classic strokes.
        val hasMoves = sketch.layers.any { l -> l.strokes.any { it.selection != null } }
        val hasCompound = sketch.layers.any { l -> l.strokes.any { it.selection?.parts?.isNotEmpty() == true } }
        val hasCopy = sketch.layers.any { l -> l.strokes.any(Stroke::retainSelection) }
        val hasText = sketch.layers.any { it.editableText?.valid(sketch.width, sketch.height) == true }
        val hasDistort = hasText || sketch.layers.any { l -> l.strokes.any { it.selection?.corners != null } }
        val hasFeather = hasDistort || sketch.savedSelections.any { it.feather > 0f } ||
            sketch.layers.any { l -> l.strokes.any { (it.clip?.feather ?: 0f) > 0f } }
        val hasSaved = hasFeather || sketch.savedSelections.isNotEmpty()
        require(sketch.savedSelections.size <= MAX_SAVED_SELECTIONS)
        val hasStrokeClip = hasSaved || sketch.layers.any { l -> l.strokes.any { it.clip != null } }
        val hasStretch = hasStrokeClip || sketch.layers.any { l -> l.strokes.any { it.selection?.stretched == true } }
        val hasTiled = hasStretch || sketch.layers.any { it.image?.tiled == true }
        val hasCustom = hasTiled || sketch.layers.any { l -> l.strokes.any { it.recipe.custom != null } || l.mask?.any { it.recipe.custom != null } == true }
        val hasGroupStyle = hasCustom || sketch.layers.any { it.group?.isolated == true }
        val hasGroups = hasGroupStyle || sketch.layers.any { it.group != null }
        val hasReference = hasGroups || sketch.layers.any { it.reference }
        val hasBlend = hasReference || sketch.layers.any { it.blend != LayerBlend.NORMAL }
        val hasPhoto = hasBlend || sketch.layers.any { it.image != null }
        require(sketch.layers.sumOf { it.image?.bytes ?: 0L } <= MAX_IMAGE_BYTES)
        val hasLock = hasPhoto || hasCopy || hasCompound || sketch.layers.any { it.alphaLock || it.strokes.any(Stroke::alphaLocked) }
        val hasMask = hasLock || sketch.layers.any { it.mask != null }
        val hasClip = hasMask || sketch.layers.any { it.clipped }
        val hasNames = hasClip || sketch.layers.any { !it.name.matches(LEGACY_LAYER_NAME) }
        val hasLayerAlpha = hasNames || sketch.layers.any { it.opacity != 100 }
        val hasRecipes = hasLayerAlpha || sketch.layers.any { l -> l.strokes.any { it.recipe != BrushRecipe.BASE } }
        val hasTips = hasRecipes || hasMoves || sketch.layers.any { l -> l.strokes.any { it.tip != BrushTip.CLASSIC } }
        val hasLasso = hasMoves && sketch.layers.any { l -> l.strokes.any { it.selection?.isLasso == true } }
        val hasTransform = hasMoves && sketch.layers.any { l -> l.strokes.any { it.selection?.transformed == true } }
        out.writeInt(when {
            hasText -> TEXT_LAYERS
            hasDistort -> DISTORT
            hasFeather -> FEATHER
            hasSaved -> SAVED_SELECTIONS
            hasStrokeClip -> STROKE_CLIP
            hasStretch -> SELECTION_STRETCH
            hasTiled -> TILED_IMAGES
            hasCustom -> CUSTOM_BRUSHES
            hasGroupStyle -> GROUP_STYLE
            hasGroups -> LAYER_GROUPS
            hasReference -> REFERENCE_LAYER
            hasBlend -> BLEND_MODES
            hasPhoto -> PHOTO_LAYER
            hasCopy -> SELECTION_COPY
            hasCompound -> COMPOUND_SELECTION
            hasLock -> ALPHA_LOCK
            hasMask -> MASKS
            hasClip -> CLIPPING
            hasNames -> LAYER_NAMES
            hasLayerAlpha -> LAYER_ALPHA
            hasRecipes -> RECIPES
            hasTransform -> TRANSFORM
            hasLasso -> LASSO
            hasMoves -> MOVES
            hasTips -> TIPS
            else -> OPACITY
        })
        out.writeFloat(sketch.width)
        out.writeFloat(sketch.height)
        out.writeInt(sketch.layers.size)
        out.writeInt(sketch.active)
        var lastClip: SelectionMove? = null
        fun writeStrokes(strokes: List<Stroke>) {
            out.writeInt(strokes.size)
            for (stroke in strokes) {
                val move = stroke.selection
                if (stroke.retainSelection) {
                    check(move != null && !move.moved && !stroke.alphaLocked)
                    out.writeByte(7)
                }
                if (hasMoves || hasRecipes) out.writeByte(when {
                    stroke.alphaLocked -> 5
                    move == null -> 0
                    move.parts.isNotEmpty() -> 6
                    move.transformed && move.isLasso -> 4
                    move.transformed -> 3
                    move.isLasso -> 2
                    else -> 1
                })
                if (move != null) {
                    out.writeInt(move.left); out.writeInt(move.top); out.writeInt(move.right)
                    out.writeInt(move.bottom); out.writeInt(move.dx); out.writeInt(move.dy)
                    if (move.transformed || move.parts.isNotEmpty()) {
                        out.writeFloat(move.factor); out.writeFloat(move.degrees)
                        if (hasStretch) { out.writeFloat(move.sx); out.writeFloat(move.sy) }
                        if (hasDistort) {
                            val q = move.corners
                            out.writeBoolean(q != null)
                            q?.forEach { out.writeFloat(it) }
                        }
                    }
                    if (move.parts.isNotEmpty()) {
                        out.writeByte(move.parts.size)
                        for ((subtract, shape) in move.parts) {
                            out.writeBoolean(subtract)
                            out.writeShort(shape.left); out.writeShort(shape.top)
                            out.writeShort(shape.right); out.writeShort(shape.bottom)
                            out.writeShort(shape.outline.size)
                            shape.outline.forEach { out.writeShort(it.x); out.writeShort(it.y) }
                        }
                    } else if (move.isLasso) {
                        out.writeShort(move.outline.size)
                        move.outline.forEach { out.writeShort(it.x); out.writeShort(it.y) }
                    }
                    continue
                }
                out.writeInt(stroke.color)
                out.writeBoolean(stroke.erase)
                if (hasTips) out.writeByte(stroke.tip.id)
                if (hasRecipes) {
                    out.writeByte(stroke.recipe.grain)
                    out.writeByte(stroke.recipe.spacing)
                    out.writeByte(stroke.recipe.pressure)
                }
                if (hasCustom) {
                    val custom = stroke.recipe.custom
                    out.writeBoolean(custom != null)
                    custom?.write(out)
                }
                if (hasStrokeClip) {
                    // 0: none, 1: the same selection as the stroke before, 2: a selection follows.
                    val clip = stroke.clip
                    when {
                        clip == null -> out.writeByte(0)
                        clip == lastClip -> out.writeByte(1)
                        else -> { out.writeByte(2); writeClipShape(out, clip, hasFeather); lastClip = clip }
                    }
                }
                out.writeInt(stroke.points.size)
                for (dot in stroke.points) {
                    out.writeFloat(dot.x)
                    out.writeFloat(dot.y)
                    out.writeFloat(dot.radius)
                    if (hasTips) out.writeFloat(if (stroke.recipe.usesForce(stroke.tip)) dot.force else 1f)
                }
            }
        }
        for (layer in sketch.layers) {
            out.writeUTF(layer.name)
            out.writeBoolean(layer.visible)
            if (hasLayerAlpha) out.writeByte(layer.opacity)
            if (hasClip) out.writeBoolean(layer.clipped)
            if (hasLock) out.writeBoolean(layer.alphaLock)
            if (hasBlend) out.writeByte(layer.blend.id)
            if (hasReference) out.writeBoolean(layer.reference)
            if (hasGroups) {
                val group = layer.group
                out.writeInt(group?.id ?: 0)
                if (group != null) {
                    out.writeUTF(group.name)
                    out.writeBoolean(group.visible)
                    if (hasGroupStyle) {
                        out.writeByte(group.opacity)
                        out.writeByte(group.blend?.id ?: 255)
                    }
                }
            }
            if (hasPhoto) {
                val image = layer.image
                if (hasTiled) out.writeByte(when { image == null -> 0; image.tiled -> 2; else -> 1 })
                if (image != null && image.tiled) {
                    require(image.width.toFloat() == sketch.width && image.height.toFloat() == sketch.height)
                    out.writeShort(image.tileSize)
                    for ((t, tile) in image.tiles.withIndex()) {
                        out.writeInt(tile?.size ?: 0)
                        if (tile != null) {
                            out.write(tile)
                            out.writeLong(image.hashes!![t])
                        }
                    }
                } else if (hasTiled && image == null) {
                    // nothing more
                } else {
                    val png = image?.tiles?.get(0)
                    out.writeInt(png?.size ?: 0)
                    if (png != null) {
                        validateImage(png, sketch.width, sketch.height)
                        out.write(png)
                    }
                }
            }
            writeStrokes(layer.strokes)
            if (hasMask) {
                val mask = layer.mask
                out.writeBoolean(mask != null)
                if (mask != null) writeStrokes(mask)
            }
            if (hasText) {
                val t = layer.editableText?.takeIf { it.valid(sketch.width, sketch.height) }
                out.writeBoolean(t != null)
                if (t != null) {
                    out.writeUTF(t.text); out.writeByte(t.font); out.writeBoolean(t.bold); out.writeBoolean(t.italic)
                    out.writeFloat(t.sizeFraction); out.writeByte(t.align); out.writeFloat(t.tracking); out.writeFloat(t.leading)
                    out.writeBoolean(t.underline); out.writeBoolean(t.outline); out.writeBoolean(t.caps)
                    out.writeFloat(t.opacity); out.writeInt(t.color); out.writeFloat(t.cx); out.writeFloat(t.cy)
                }
            }
        }
        if (hasSaved) {
            out.writeByte(sketch.savedSelections.size)
            for (m in sketch.savedSelections) writeClipShape(out, m, hasFeather)
        }
    }

    fun read(input: DataInputStream): Sketch {
        val signature = input.readInt()
        if (signature != LEGACY && signature != LAYERED && signature != COLORED && signature != OPACITY && signature != TIPS && signature != MOVES && signature != LASSO && signature != TRANSFORM && signature != RECIPES && signature != LAYER_ALPHA && signature != LAYER_NAMES && signature != CLIPPING && signature != MASKS && signature != ALPHA_LOCK && signature != COMPOUND_SELECTION && signature != SELECTION_COPY && signature != PHOTO_LAYER && signature != BLEND_MODES && signature != REFERENCE_LAYER && signature != LAYER_GROUPS && signature != GROUP_STYLE && signature != CUSTOM_BRUSHES && signature != TILED_IMAGES && signature != SELECTION_STRETCH && signature != STROKE_CLIP && signature != SAVED_SELECTIONS && signature != FEATHER && signature != DISTORT && signature != TEXT_LAYERS) {
            val isImage = signature == 0x89504e47.toInt() ||
                signature ushr 8 == 0x00ffd8ff || signature == 0x47494638 || signature == 0x52494646
            throw SketchTypeException(isImage)
        }
        val width = input.readFloat()
        val height = input.readFloat()
        require(width in 1f..8192f && height in 1f..8192f)
        var remainingImageBytes = MAX_IMAGE_BYTES
        var remainingPoints = MAX_POINTS
        var remainingStrokes = MAX_ACTIONS
        var remainingMoves = MAX_MOVES
        val hasText = signature == TEXT_LAYERS
        val hasDistort = signature == DISTORT || hasText
        val hasFeather = signature == FEATHER || hasDistort
        val hasSaved = signature == SAVED_SELECTIONS || hasFeather
        val hasStrokeClip = signature == STROKE_CLIP || hasSaved
        val hasStretch = signature == SELECTION_STRETCH || hasStrokeClip
        var lastClip: SelectionMove? = null
        val hasTiled = signature == TILED_IMAGES || hasStretch
        val hasCustom = signature == CUSTOM_BRUSHES || hasTiled
        val hasGroupStyle = signature == GROUP_STYLE || hasCustom
        val hasGroups = signature == LAYER_GROUPS || hasGroupStyle
        val hasReference = signature == REFERENCE_LAYER || hasGroups
        val hasPhotoLayers = signature == PHOTO_LAYER || signature == BLEND_MODES || hasReference
        val hasLock = signature == ALPHA_LOCK || signature == COMPOUND_SELECTION || signature == SELECTION_COPY || hasPhotoLayers
        val hasMask = signature == MASKS || hasLock
        val hasClip = signature == CLIPPING || hasMask
        val hasNames = signature == LAYER_NAMES || hasClip
        val hasLayerAlpha = signature == LAYER_ALPHA || hasNames
        val hasRecipes = signature == RECIPES || hasLayerAlpha
        val hasMoves = signature == MOVES || signature == LASSO || signature == TRANSFORM || hasRecipes
        val hasTips = signature == TIPS || hasMoves
        fun readStrokes(legacyColor: Int = DEFAULT_INK): List<Stroke> {
            val count = input.readInt()
            require(count in 0..remainingStrokes)
            remainingStrokes -= count
            return List(count) {
                var locked = false
                if (hasMoves) {
                    val tag = input.readUnsignedByte()
                    val highestKind = when (signature) {
                        SELECTION_COPY, PHOTO_LAYER, BLEND_MODES, REFERENCE_LAYER, LAYER_GROUPS, GROUP_STYLE, CUSTOM_BRUSHES, TILED_IMAGES, SELECTION_STRETCH, STROKE_CLIP, SAVED_SELECTIONS, FEATHER, DISTORT, TEXT_LAYERS -> 7
                        COMPOUND_SELECTION -> 6
                        ALPHA_LOCK -> 5
                        TRANSFORM, RECIPES, LAYER_ALPHA, LAYER_NAMES, CLIPPING, MASKS -> 4
                        LASSO -> 2
                        else -> 1
                    }
                    require(tag in 0..highestKind)
                    val retain = tag == 7
                    val kind = if (retain) input.readUnsignedByte().also { require(it == 1 || it == 2 || it == 6) } else tag
                    locked = kind == 5
                    if (kind in 1..4 || kind == 6) {
                        var base = SelectionMove(input.readInt(), input.readInt(), input.readInt(),
                            input.readInt(), input.readInt(), input.readInt())
                        if (kind >= 3) {
                            base = base.copy(factor = input.readFloat(), degrees = input.readFloat())
                            if (hasStretch) base = base.copy(sx = input.readFloat(), sy = input.readFloat())
                            if (hasDistort && input.readBoolean()) base = base.copy(corners = List(8) { input.readFloat() })
                            require(kind == 6 || base.transformed)
                        }
                        val move = if (kind == 6) {
                            val n = input.readUnsignedByte()
                            require(n in 2..MAX_SELECTION_PARTS)
                            var pointsLeft = MAX_SELECTION_PATH_POINTS
                            val parts = List(n) {
                                val subtract = input.readBoolean()
                                val left = input.readUnsignedShort(); val top = input.readUnsignedShort()
                                val right = input.readUnsignedShort(); val bottom = input.readUnsignedShort()
                                val count = input.readUnsignedShort()
                                require(count == 0 || count in 3..minOf(pointsLeft, MAX_LASSO_POINTS))
                                pointsLeft -= count
                                val outline = List(count) { SelectionPoint(input.readUnsignedShort(), input.readUnsignedShort()) }
                                SelectionPart(subtract, SelectionMove(left, top, right, bottom, outline = outline))
                            }
                            base.copy(parts = parts)
                        } else if (kind == 2 || kind == 4) {
                            val n = input.readUnsignedShort()
                            require(n in 3..MAX_LASSO_POINTS)
                            base.copy(outline = List(n) { SelectionPoint(input.readUnsignedShort(), input.readUnsignedShort()) })
                        } else base
                        require(--remainingMoves >= 0 && move.moved != retain && move.valid(width.toInt(), height.toInt()))
                        return@List Stroke(emptyList(), selection = move, retainSelection = retain)
                    }
                }
                val perStroke = signature == COLORED || signature == OPACITY || hasTips
                val color = if (perStroke) input.readInt() else legacyColor
                val erase = perStroke && input.readBoolean()
                require(!locked || !erase)
                val tip = if (hasTips) requireNotNull(BrushTip.fromId(input.readUnsignedByte()))
                    else BrushTip.CLASSIC
                var recipe = if (hasRecipes) BrushRecipe(input.readUnsignedByte(), input.readUnsignedByte(),
                    input.readUnsignedByte()) else BrushRecipe.BASE
                if (hasCustom && input.readBoolean()) {
                    require(tip.def != null)
                    recipe = recipe.copy(custom = LibraryBrush.read(input))
                }
                val clip = if (!hasStrokeClip) null else when (input.readUnsignedByte()) {
                    0 -> null
                    1 -> requireNotNull(lastClip)
                    2 -> readClipShape(input, width.toInt(), height.toInt(), false, hasFeather).also { lastClip = it }
                    else -> throw IllegalArgumentException("clip")
                }
                // Erasers paint with their own brush since 0.79 (any tip and recipe).
                require(recipe.valid())
                require(tip != BrushTip.CLASSIC || recipe == BrushRecipe.BASE)
                if ((signature == OPACITY || hasTips) && !erase) require(color ushr 24 > 0)
                else require(color ushr 24 == 255)
                val n = input.readInt()
                require(n in 1..remainingPoints)
                remainingPoints -= n
                val points = List(n) {
                    val x = input.readFloat()
                    val y = input.readFloat()
                    val radius = input.readFloat()
                    require(abs(x) <= 32768f && abs(y) <= 32768f && radius in 0.01f..512f)
                    val force = if (hasTips) input.readFloat() else 1f
                    require(force in 0f..1f && (recipe.usesForce(tip) || force == 1f))
                    Dot(x, y, radius, force)
                }
                Stroke(points, color, erase, tip, recipe = recipe, alphaLocked = locked, clip = clip)
            }
        }
        val active: Int
        val groupsRead = HashMap<Int, LayerGroup>()
        val layers = if (signature == LEGACY) {
            active = 0
            listOf(SketchLayer(strokes = readStrokes()))
        } else {
            val n = input.readInt()
            require(n in 1..MAX_LAYERS)
            active = input.readInt()
            require(active in 0 until n)
            List(n) {
                val name = input.readUTF()
                require(if (hasNames) validLayerName(name) else name.matches(LEGACY_LAYER_NAME))
                val visible = input.readBoolean()
                val opacity = if (hasLayerAlpha) input.readUnsignedByte() else 100
                require(opacity in 0..100)
                val clipped = hasClip && input.readBoolean()
                require(it != 0 || !clipped)
                val alphaLock = hasLock && input.readBoolean()
                val blend = if (signature == BLEND_MODES || hasReference)
                    requireNotNull(LayerBlend.fromId(input.readUnsignedByte())) else LayerBlend.NORMAL
                val reference = hasReference && input.readBoolean()
                val group = if (hasGroups) {
                    val id = input.readInt()
                    require(id >= 0)
                    if (id == 0) null else {
                        val name = input.readUTF()
                        val shown = input.readBoolean()
                        val opacity = if (hasGroupStyle) input.readUnsignedByte() else 100
                        require(opacity in 0..100)
                        val blend = if (hasGroupStyle) input.readUnsignedByte().let {
                            if (it == 255) null else requireNotNull(LayerBlend.fromId(it))
                        } else null
                        val read = LayerGroup(id, name, shown, opacity, blend)
                        require(validLayerName(read.name))
                        val known = groupsRead[id]
                        require(known == null || known == read)
                        known ?: read.also { groupsRead[id] = it }
                    }
                } else null
                val color = if (signature == LAYERED) input.readInt() else DEFAULT_INK
                require(color ushr 24 == 255)
                val imageKind = if (hasTiled) input.readUnsignedByte().also { require(it <= 2) } else -1
                val image = if (imageKind == 0) null else if (imageKind == 2) {
                    val tileSize = input.readUnsignedShort()
                    require(tileSize in 64..1024)
                    val w = width.toInt(); val h = height.toInt()
                    require(w.toFloat() == width && h.toFloat() == height)
                    val columns = (w + tileSize - 1) / tileSize
                    val rows = (h + tileSize - 1) / tileSize
                    val tiles = arrayOfNulls<ByteArray>(columns * rows)
                    val hashes = LongArray(tiles.size)
                    for (t in tiles.indices) {
                        val size = input.readInt()
                        require(size == 0 || size in 33..remainingImageBytes)
                        if (size == 0) continue
                        remainingImageBytes -= size
                        val png = ByteArray(size)
                        input.readFully(png)
                        val tw = minOf(tileSize, w - (t % columns) * tileSize)
                        val th = minOf(tileSize, h - (t / columns) * tileSize)
                        validateImage(png, tw.toFloat(), th.toFloat())
                        tiles[t] = png
                        hashes[t] = input.readLong().also { require(it != 0L) }
                    }
                    LayerImage.fromTiles(w, h, tileSize, tiles, hashes)
                } else if (hasPhotoLayers) {
                    val size = input.readInt()
                    require(size == 0 || size in 33..remainingImageBytes)
                    remainingImageBytes -= size
                    if (size == 0) null else {
                        val png = ByteArray(size)
                        input.readFully(png)
                        validateImage(png, width, height)
                        LayerImage(png)
                    }
                } else null
                val strokes = readStrokes(color)
                val mask = if (hasMask && input.readBoolean())
                    readStrokes().also { require(it.all(Stroke::validMaskStroke)) } else null
                val text = if (hasText && input.readBoolean()) {
                    TextSpec(input.readUTF(), input.readUnsignedByte(), input.readBoolean(), input.readBoolean(),
                        input.readFloat(), input.readUnsignedByte(), input.readFloat(), input.readFloat(),
                        input.readBoolean(), input.readBoolean(), input.readBoolean(),
                        input.readFloat(), input.readInt(), input.readFloat(), input.readFloat(), madeImage = image)
                        .also { require(it.valid(width, height) && image != null && strokes.isEmpty() && mask == null) }
                } else null
                SketchLayer(name, visible, strokes, opacity, clipped, mask, alphaLock, image, blend, reference, group, text)
            }.also { layers ->
                // Each folder is one run of layers, and a clipped layer shares its base's folder.
                val seen = HashSet<Int>()
                for (i in layers.indices) {
                    val id = layers[i].group?.id ?: continue
                    if (i == 0 || layers[i - 1].group?.id != id) require(seen.add(id))
                    if (layers[i].clipped) require(layers[i - 1].group?.id == id)
                }
                require(layers.count { it.reference } <= 1)
                require(layers.indices.all { i -> (0 until i).none { j ->
                    layers[i].name.equals(layers[j].name, ignoreCase = true)
                } })
            }
        }
        val saved = if (!hasSaved) emptyList() else {
            val n = input.readUnsignedByte()
            require(n <= MAX_SAVED_SELECTIONS)
            List(n) { readClipShape(input, width.toInt(), height.toInt(), false, hasFeather) }
        }
        require(input.read() == -1)
        return Sketch(width, height, layers, active, saved)
    }
}

internal class ExportSizeException : IllegalArgumentException("Unsupported PNG dimensions")

internal fun exportDimensions(width: Float, height: Float): Pair<Int, Int> {
    if (width !in 1f..8192f || height !in 1f..8192f) throw ExportSizeException()
    val w = Math.round(width)
    val h = Math.round(height)
    if (w.toLong() * h > 16_777_216L) throw ExportSizeException()
    return w to h
}
