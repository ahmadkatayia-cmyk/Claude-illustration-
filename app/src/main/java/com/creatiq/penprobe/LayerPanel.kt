package com.creatiq.penprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.InputType
import android.provider.OpenableColumns
import android.os.Build
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.InputFilter
import android.text.TextUtils
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.EOFException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.creatiq.penprobe.MainActivity.Card
import com.creatiq.penprobe.MainActivity.GalleryPage
import com.creatiq.penprobe.MainActivity.ThumbnailSession
import com.creatiq.penprobe.MainActivity.PhotoSizeException

internal fun MainActivity.closeLayerOptions(): Boolean {
    val options = layerOptionsOverlay ?: return false
    layerOverlay?.removeView(options)
    layerOptionsOverlay = null
    return true
}

internal fun MainActivity.closeLayersPanel() {
    val layerPanel = layerOverlay ?: return
    closeLayerOptions()
    layerOverlay = null
    editorWorkspace.removeView(layerPanel)
    onLayerThumbnailReady = null
    editorStrip[EditorTool.LAYERS].isSelected = false
    editorStrip[EditorTool.LAYERS].invalidate()
}

internal fun MainActivity.resetLayerThumbnails() {
    closeLayersPanel()
    thumbnailSession?.cancelled?.set(true)
    thumbnailSession?.cache?.clear()
    thumbnailSession = null
}

internal fun MainActivity.queueLayerThumbnails(width: Float, height: Float) {
    val session = thumbnailSession ?: return
    if (session.busy || layerOverlay == null) return
    val requests = session.cache.missing(drawing.layerState.layers.asReversed())
    if (requests.isEmpty()) return
    session.busy = true
    layerThumbnailWorker.execute {
        for ((key, layer) in requests) {
            if (session.cancelled.get()) break
            val bitmap = runCatching {
                layerPanelPreview(width, height, layer, session.cancelled::get)
            }.getOrNull()
            runOnUiThread {
                if (thumbnailSession === session && !isDestroyed &&
                    session.cache.publish(key, bitmap, drawing.layerState.layers)) {
                    onLayerThumbnailReady?.invoke(key, bitmap)
                } else {
                    // This result was never handed to a view.
                    bitmap?.recycle()
                }
            }
        }
        runOnUiThread {
            if (thumbnailSession === session && !isDestroyed) {
                session.busy = false
                queueLayerThumbnails(width, height)
            }
        }
    }
}

internal fun MainActivity.showLayers() {
    if (layerOverlay != null) { closeLayersPanel(); return }
    val doc = drawing.snapshot() ?: return
    val workspaceWidth = editorWorkspace.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    val workspaceHeight = editorWorkspace.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    val panelWidth = (workspaceWidth - dp(14)).coerceIn(1, dp(384))
    val verticalLimit = (workspaceHeight - dp(146)).coerceIn(dp(58), dp(386))
    val rowHeight = dp(64)
    val rowSpacing = dp(6)
    val overlay = FrameLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setOnClickListener { if (!closeLayerOptions()) closeLayersPanel() }
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val body = column().apply {
        isClickable = true
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        background = galleryShape(0xff20252d.toInt(), 24, 0xff3b4350.toInt())
        elevation = dp(8).toFloat()
        setPadding(dp(10), dp(7), dp(10), dp(10))
    }
    /**
     * Where a layer menu opens: right next to the Layers panel when the screen has room beside it
     * (tablets), else over the panel's left side at the screen edge (phones, where the panel is wide).
     */
    fun besidePanel(width: Int, height: Int): FrameLayout.LayoutParams {
        val gap = dp(8)
        return if (workspaceWidth - panelWidth - dp(4) - gap >= width + dp(4))
            FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.RIGHT).apply {
                topMargin = dp(4)
                rightMargin = dp(4) + panelWidth + gap
            }
        else FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.LEFT).apply {
            topMargin = dp(4)
            leftMargin = dp(4)
        }
    }
    overlay.addView(body, FrameLayout.LayoutParams(panelWidth, -2, Gravity.TOP or Gravity.RIGHT).apply {
        topMargin = dp(4)
        rightMargin = dp(4)
    })
    val header = row().apply { setPadding(dp(3), 0, 0, dp(6)) }
    val glyph = LayerPanelGlyph(this, LayerGlyph.STACK).apply {
        background = galleryShape(0xff293d55.toInt(), 12)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    header.addView(glyph, LinearLayout.LayoutParams(dp(36), dp(36)))
    val heading = galleryButton("Layers  ⌄") { closeLayerOptions(); showLayerDiagnostics() }.apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        textSize = 21f
        contentDescription = "Layers menu: diagnostics"
    }
    header.addView(heading, LinearLayout.LayoutParams(0, dp(46), 1f))
    val add = galleryButton("+") {}.apply {
        textSize = 26f
        setPadding(0, 0, 0, 0)
        contentDescription = "Add layer"
    }
    header.addView(add, LinearLayout.LayoutParams(dp(44), dp(44)))
    body.addView(header)

    val layerList = column()
    val scroll = ScrollView(this).apply {
        addView(FrameLayout(this@showLayers).apply { addView(layerList, FrameLayout.LayoutParams(-1, -2)) })
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    body.addView(scroll, LinearLayout.LayoutParams(-1, rowHeight + rowSpacing))
    val backgroundRow = row().apply {
        setPadding(dp(5), dp(3), dp(5), dp(3))
        background = galleryShape(0xff272d36.toInt(), 16, 0xff3b4350.toInt())
    }
    backgroundRow.addView(View(this).apply {
        background = galleryShape(Color.WHITE, 10, 0xffa9b2c1.toInt())
    }, LinearLayout.LayoutParams(dp(80), dp(38)))
    backgroundRow.addView(label("Background color").apply {
        setPadding(dp(12), 0, 0, 0)
        setTextColor(0xffd1d6de.toInt())
        contentDescription = "White canvas background, read only"
    }, LinearLayout.LayoutParams(0, -2, 1f))
    body.addView(backgroundRow, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(3) })
    val session = thumbnailSession ?: ThumbnailSession().also { thumbnailSession = it }
    val thumbViews = HashMap<LayerThumbnailKey, MutableList<ImageView>>()
    val updateRowSelection = HashMap<Int, () -> Unit>()
    var revealed: LayerSwipeRow? = null
    lateinit var redraw: () -> Unit

    // ---- Selecting several layers: swipe right on rows; the active layer is always included. ----
    val selected = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SketchLayer, Boolean>())
    fun selectedIndices(): List<Int> {
        val state = drawing.layerState
        if (selected.isEmpty()) return listOf(state.active)
        return state.layers.indices.filter { state.layers[it] in selected || it == state.active }
    }
    val selectionBar = row().apply {
        setPadding(dp(8), 0, dp(4), 0)
        background = galleryShape(0xff1d3550.toInt(), 14, 0xff5aa9ff.toInt())
        visibility = View.GONE
    }
    // Compact, so Group · Merge · Delete · ✕ fit on narrow screens; the count gives way first.
    val selectionCount = label("").apply {
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        textSize = 13f
        setSingleLine(true)
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    selectionBar.addView(selectionCount, LinearLayout.LayoutParams(0, -2, 1f))
    body.addView(selectionBar, 1, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(6) })
    fun barButton(text: String, tint: Int, run: () -> Unit) {
        selectionBar.addView(galleryButton(text) { run() }.apply {
            textSize = 12f
            minWidth = 0; minimumWidth = 0
            setPadding(dp(8), 0, dp(8), 0)
            background = gallerySurface(tint, 9)
            if (text == "✕") contentDescription = "Cancel selection"
        }, LinearLayout.LayoutParams(if (text == "✕") dp(32) else -2, dp(32)).apply { leftMargin = dp(3) })
    }
    barButton("Group", 0xff087bf2.toInt()) {
        val chosen = selectedIndices()
        if (drawing.groupLayers(chosen)) {
            selected.clear()
            status.text = "${drawing.layerState.layer.group?.name ?: "Group"} · ${chosen.size} layers"
            refreshButtons()
        } else Toast.makeText(this, "These layers can't be grouped here", Toast.LENGTH_SHORT).show()
        redraw()
    }
    barButton("Merge", 0xff6a4fd8.toInt()) {
        val chosen = selectedIndices()
        if (chosen.size < 2) {
            Toast.makeText(this, "Select at least two layers", Toast.LENGTH_SHORT).show()
            return@barButton
        }
        status.text = "Merging ${chosen.size} layers…"
        drawing.mergeLayers(chosen, down = false) { message ->
            selected.clear()
            status.text = message
            refreshButtons()
            redraw()
        }
    }
    barButton("Delete", 0xffed4146.toInt()) {
        val chosen = selectedIndices()
        if (chosen.size >= drawing.layerState.layers.size) {
            Toast.makeText(this, "At least one layer must remain", Toast.LENGTH_SHORT).show()
            return@barButton
        }
        AlertDialog.Builder(this).setTitle("Delete ${chosen.size} layers?")
            .setMessage("You can undo this.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (drawing.deleteLayers(chosen)) { selected.clear(); refreshButtons(); redraw() }
            }.show()
    }
    barButton("✕", 0xff39424f.toInt()) { selected.clear(); redraw() }
    fun updateSelectionBar() {
        val live = drawing.layerState.layers
        selected.removeIf { s -> live.none { it === s } }
        val n = selectedIndices().size
        selectionBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        selectionCount.text = "$n selected"
        selectionCount.contentDescription = "$n layers selected"
    }

    // ---- Drag and drop: touch and hold a layer or folder, slide it, let go. ----
    /** Panel rows top to bottom, matching layerList's children: a folder header is -(id), a layer its index. */
    val rowIds = ArrayList<Int>()
    val dropLine = View(this).apply {
        background = galleryShape(0xff2f80ff.toInt(), 2)
        visibility = View.GONE
        elevation = dp(12).toFloat()
    }
    (layerList.parent as FrameLayout).addView(dropLine, FrameLayout.LayoutParams(-1, dp(4)))
    class Drag(val owner: View, val row: View, val ranges: List<IntRange>, val folder: Int,
               val startRawY: Float, val startScroll: Int) {
        var lastRawY = startRawY
        var below = Int.MIN_VALUE
        var group: LayerGroup? = null
        val dimmed = ArrayList<View>()
    }
    var drag: Drag? = null
    var downRawY = 0f
    fun dragMoved(d: Drag) {
        d.row.translationY = d.lastRawY - d.startRawY + (scroll.scrollY - d.startScroll)
        val at = IntArray(2).also { layerList.getLocationOnScreen(it) }
        val y = d.lastRawY - at[1]
        val state = drawing.layerState
        fun inUnit(id: Int) = if (id >= 0) d.ranges.any { id in it } else -id == d.folder
        val candidates = (0 until layerList.childCount).filter { !inUnit(rowIds[it]) }
        var slot = candidates.size
        for ((k, child) in candidates.withIndex()) {
            val v = layerList.getChildAt(child)
            if (y < v.top + v.height / 2f) { slot = k; break }
        }
        val aboveId = candidates.getOrNull(slot - 1)?.let { rowIds[it] }
        val belowId = candidates.getOrNull(slot)?.let { rowIds[it] }
        // Directly above the row beneath; a folder header stands for its top layer.
        d.below = when {
            belowId == null -> -1
            belowId >= 0 -> belowId
            else -> state.layers.indexOfLast { it.group?.id == -belowId }
        }
        // The slot belongs to the folder of the row above it.
        d.group = when {
            aboveId == null -> null
            aboveId < 0 -> state.layers.firstOrNull { it.group?.id == -aboveId }?.group
            else -> state.layers.getOrNull(aboveId)?.group
        }
        val valid = d.folder == 0 || d.group == null
        val lineY = candidates.getOrNull(slot)?.let { layerList.getChildAt(it).top - rowSpacing / 2f - dp(2) }
            ?: candidates.lastOrNull()?.let { layerList.getChildAt(it).bottom + dp(1).toFloat() } ?: 0f
        dropLine.translationY = lineY
        dropLine.translationX = if (d.group != null && d.folder == 0) dp(20).toFloat() else 0f
        dropLine.visibility = if (valid) View.VISIBLE else View.GONE
    }

    val edgeScroll = object : Runnable {
        override fun run() {
            val d = drag ?: return
            val at = IntArray(2).also { scroll.getLocationOnScreen(it) }
            val edge = dp(44)
            val step = when {
                d.lastRawY < at[1] + edge -> -dp(10)
                d.lastRawY > at[1] + scroll.height - edge -> dp(10)
                else -> 0
            }
            if (step != 0) { scroll.scrollBy(0, step); dragMoved(d) }
            scroll.postOnAnimation(this)
        }
    }

    fun endDrag(drop: Boolean) {
        val d = drag ?: return
        drag = null
        scroll.removeCallbacks(edgeScroll)
        dropLine.visibility = View.GONE
        d.row.animate().cancel()
        d.row.translationY = 0f
        d.row.scaleX = 1f; d.row.scaleY = 1f
        d.row.elevation = 0f
        d.dimmed.forEach { it.alpha = 1f }
        d.owner.isPressed = false
        if (drop && d.below != Int.MIN_VALUE && (d.folder == 0 || d.group == null)) {
            val moved = drawing.moveLayerUnits(d.ranges, d.below, d.group, setGroup = d.folder == 0)
            if (moved) { refreshButtons(); selected.clear() }
        }
        redraw()
    }

    /** Touches on a row's parts: while that row is being dragged, they move it. */
    fun dragAware(view: View, event: MotionEvent): Boolean {
        val d = drag
        if (d == null || d.owner !== view) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) downRawY = event.rawY
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> { d.lastRawY = event.rawY; dragMoved(d) }
            MotionEvent.ACTION_UP -> endDrag(true)
            MotionEvent.ACTION_CANCEL -> endDrag(false)
        }
        return true
    }

    fun startDrag(owner: View, row: View, rowId: Int): Boolean {
        if (drag != null) return false
        closeLayerOptions()
        revealed?.close()
        val state = drawing.layerState
        val ranges: List<IntRange>
        var folder = 0
        if (rowId >= 0) {
            val layer = state.layers.getOrNull(rowId) ?: return false
            val chosen = selectedIndices()
            ranges = when {
                // Dragging a selected layer (or the active one while others are selected) moves them all.
                chosen.size > 1 && rowId in chosen -> drawing.layerBlocks(chosen)
                layer.clipped -> listOf(rowId..rowId)
                else -> drawing.layerBlocks(listOf(rowId))
            }
        } else {
            folder = -rowId
            val run = state.layers.indices.filter { state.layers[it].group?.id == folder }
            if (run.isEmpty()) return false
            ranges = listOf(run.first()..run.last())
        }
        val d = Drag(owner, row, ranges, folder, downRawY, scroll.scrollY)
        for (i in 0 until layerList.childCount) {
            val id = rowIds[i]
            val mine = if (id >= 0) ranges.any { id in it } else -id == folder
            if (mine && layerList.getChildAt(i) !== row) {
                d.dimmed += layerList.getChildAt(i)
                layerList.getChildAt(i).alpha = .3f
            }
        }
        drag = d
        owner.parent?.requestDisallowInterceptTouchEvent(true)
        owner.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        row.elevation = dp(10).toFloat()
        row.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
        scroll.postOnAnimation(edgeScroll)
        dragMoved(d)
        return true
    }

    fun bindLayerTap(view: View, click: (Long) -> Unit) {
        var releaseMs = -1L
        view.setOnTouchListener { v, event ->
            if (dragAware(v, event)) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL -> releaseMs = -1L
                MotionEvent.ACTION_UP -> releaseMs = event.eventTime
            }
            false
        }
        view.setOnClickListener {
            val now = SystemClock.uptimeMillis()
            val tap = releaseMs.takeIf { it >= 0 && now - it in 0..10_000L } ?: now
            releaseMs = -1L
            click(tap)
        }
    }

    fun timeLayerAction(action: LayerAction, layer: SketchLayer, tapMs: Long,
                        update: () -> LayerRebuildTiming?, refresh: () -> Unit) {
        val start = SystemClock.elapsedRealtimeNanos()
        val rebuild = update()
        val canvasFinished = SystemClock.elapsedRealtimeNanos()
        refresh()
        val controlsFinished = SystemClock.elapsedRealtimeNanos()
        val frames = LayerResponseFrames()
        layerTiming.record(LayerTimingSample(action, layer.name, drawing.layerState.layers.size,
            canvasFinished - start, controlsFinished - canvasFinished, rebuild, frames))
        layerFrames.arm(tapMs, frames, drawing, body)
    }

    val headerHeight = dp(46)
    /** Panel rows top to bottom: a folder header is -(id), a layer is its index. */
    fun panelRows(state: LayerState): List<Int> = buildList {
        for (index in state.layers.indices.reversed()) {
            val g = state.layers[index].group
            if (g != null && (index == state.layers.lastIndex || state.layers[index + 1].group?.id != g.id)) add(-g.id)
            if (g == null || g.id !in collapsedGroups) add(index)
        }
    }
    fun rowsHeight(rows: List<Int>) = rows.sumOf { (if (it < 0) headerHeight else rowHeight) + rowSpacing }

    fun updateCapacity() {
        val n = drawing.layerState.layers.size
        add.isEnabled = n < drawing.layerLimit
        add.contentDescription = if (add.isEnabled) "Add layer, $n of ${drawing.layerLimit} used" else "Layer limit reached"
        add.background = gallerySurface(if (add.isEnabled) 0xff087bf2.toInt() else 0xff424853.toInt(), 13)
        val target = rowsHeight(panelRows(drawing.layerState)).coerceAtMost(verticalLimit)
        if (scroll.layoutParams.height != target) scroll.layoutParams = scroll.layoutParams.apply { height = target }
    }

    fun scrollToActive() {
        val state = drawing.layerState
        val rows = panelRows(state)
        var pos = rows.indexOf(state.active)
        if (pos < 0) pos = rows.indexOf(-(state.layer.group?.id ?: 0)).coerceAtLeast(0)
        scroll.post { scroll.smoothScrollTo(0, rowsHeight(rows.take(pos))) }
    }

    fun duplicate(index: Int) {
        revealed?.close()
        if (drawing.duplicateLayer(index)) {
            redraw()
            scrollToActive()
        } else Toast.makeText(this, "This copy would exceed the project limits", Toast.LENGTH_SHORT).show()
    }

    fun deletion(index: Int, intended: SketchLayer) {
        if (drawing.layerState.layers.size <= 1) return
        AlertDialog.Builder(this).setTitle("Delete ${intended.name}?")
            .setMessage("You can bring it back with Undo.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (drawing.layerState.layers.getOrNull(index) === intended && drawing.deleteLayer(index)) {
                    redraw()
                }
            }.show()
    }

    fun editMask(layer: SketchLayer) {
        drawing.enterMask(drawing.maskShade ?: MaskShade.BLACK, create = layer.mask == null)
        if (drawing.maskShade != null) {
            closeLayersPanel()
            status.text = "Mask on ${layer.name} · ${drawing.maskShade?.label}"
            if (!layer.hasPixels()) Toast.makeText(this,
                "This layer is empty. The mask only affects artwork on this layer.",
                Toast.LENGTH_LONG).show()
        }
        refreshButtons()
    }

    /** Opacity and blend mode for the active layer, applied live. */
    fun blendOptions() {
        if (closeLayerOptions()) return
        val index = drawing.layerState.active
        val start = drawing.layerState.layer
        val card = column().apply {
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        val title = row()
        title.addView(label("Opacity").apply {
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val percent = label("${start.opacity}%").apply {
            textSize = 14f
            setTextColor(0xff8fc6ff.toInt())
        }
        title.addView(percent)
        card.addView(title)
        val slider = SeekBar(this).apply {
            max = 100
            progress = start.opacity
            contentDescription = "Layer opacity"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    percent.text = "$value%"
                    if (fromUser) drawing.previewLayerOpacity(value)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {
                    drawing.previewLayerOpacity(null)
                    if (drawing.layerState.active == index && bar.progress != drawing.layerState.layer.opacity) {
                        drawing.setLayerOpacity(bar.progress)
                        redraw()
                    }
                }
            })
        }
        card.addView(slider, LinearLayout.LayoutParams(-1, dp(40)))
        card.addView(View(this).apply { setBackgroundColor(0xff3b4350.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        val modes = column()
        val rows = LinkedHashMap<LayerBlend, Button>()
        fun paintRows() {
            val current = drawing.layerState.layers.getOrNull(index)?.blend ?: return
            for ((mode, button) in rows) {
                val chosen = mode == current
                button.background = gallerySurface(if (chosen) 0xff2f6fb5.toInt() else Color.TRANSPARENT, 9)
                button.setTextColor(if (!mode.supported) 0xff6c7380.toInt()
                    else if (chosen) Color.WHITE else 0xffdde3ec.toInt())
            }
        }
        var section = ""
        for (mode in LayerBlend.entries) {
            if (mode.section != section && mode != LayerBlend.NORMAL) {
                modes.addView(View(this).apply { setBackgroundColor(0xff2e3540.toInt()) },
                    LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(3); bottomMargin = dp(3) })
            }
            section = mode.section
            val button = galleryButton(mode.label) {
                if (drawing.layerState.active != index) return@galleryButton
                if (drawing.setLayerBlend(mode)) {
                    status.text = "${drawing.layerState.layer.name} · ${mode.label}"
                    redraw()
                }
                paintRows()
            }.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                setPadding(dp(12), 0, dp(10), 0)
                textSize = 14f
                isEnabled = mode.supported
                contentDescription = mode.label + if (mode.supported) "" else ", needs Android 10"
            }
            val line = FrameLayout(this)
            line.addView(button, FrameLayout.LayoutParams(-1, -1))
            line.addView(label(mode.letter).apply {
                textSize = 12f
                setTextColor(0xff8a94a3.toInt())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12) })
            modes.addView(line, LinearLayout.LayoutParams(-1, dp(38)))
            rows[mode] = button
        }
        paintRows()
        val list = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(modes)
        }
        card.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val popover = FrameLayout(this).apply {
            isClickable = true
            elevation = dp(16).toFloat()
            clipToOutline = true
            background = galleryShape(0xf5212731.toInt(), 19, 0xff455265.toInt())
            addView(card, FrameLayout.LayoutParams(-1, -1))
        }
        val popWidth = minOf(dp(250), (workspaceWidth * .7f).toInt()).coerceAtLeast(1)
        val popHeight = minOf(dp(520), (workspaceHeight - dp(16)).coerceAtLeast(1))
        overlay.addView(popover, besidePanel(popWidth, popHeight))
        layerOptionsOverlay = popover
        list.post {
            val selected = rows[drawing.layerState.layer.blend] ?: return@post
            list.scrollTo(0, ((selected.parent as View).top - dp(80)).coerceAtLeast(0))
        }
    }

    fun showMenu(items: List<Pair<String, () -> Unit>>) {
        if (closeLayerOptions()) return
        val menuBody = column().apply {
            isClickable = true
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        for ((name, run) in items) {
            menuBody.addView(galleryButton(name) { closeLayerOptions(); run() }.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                setPadding(dp(13), 0, dp(8), 0)
                background = gallerySurface(Color.TRANSPARENT, 9)
                textSize = 14f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, dp(43)))
        }
        val sideMenu = ScrollView(this).apply {
            isClickable = true
            isVerticalScrollBarEnabled = false
            elevation = dp(16).toFloat()
            clipToOutline = true
            background = galleryShape(0xf5212731.toInt(), 19, 0xff455265.toInt())
            addView(menuBody)
        }
        val sideWidth = minOf(dp(208), (workspaceWidth * .65f).toInt()).coerceAtLeast(1)
        val sideHeight = minOf(dp(43) * items.size + dp(10), (workspaceHeight - dp(16)).coerceAtLeast(1))
        overlay.addView(sideMenu, besidePanel(sideWidth, sideHeight))
        layerOptionsOverlay = sideMenu
    }

    fun renameGroup(group: LayerGroup) {
        val body = column().apply { setPadding(dp(20), dp(5), dp(20), dp(5)) }
        val input = EditText(this).apply {
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(MAX_LAYER_NAME))
            hint = "Group name"
            setText(group.name)
            selectAll()
        }
        body.addView(input)
        val dialog = AlertDialog.Builder(this).setTitle("Rename group").setView(body)
            .setNegativeButton("Cancel", null).setPositiveButton("Rename", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (!validLayerName(name)) input.error = "Enter a name up to $MAX_LAYER_NAME characters"
            else {
                if (name != group.name) drawing.renameGroup(group.id, name)
                dialog.dismiss()
                redraw()
            }
        }
    }

    /** Folder opacity and blend mode, previewed live; Pass Through is the default. */
    fun folderStyle(group: LayerGroup) {
        closeLayerOptions()
        var opacity = group.opacity
        var blend = group.blend
        val body = column().apply { setPadding(dp(20), dp(6), dp(20), dp(4)) }
        val opacityLabel = label("Opacity · $opacity%")
        body.addView(opacityLabel)
        val slider = SeekBar(this).apply {
            max = 100
            progress = opacity
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    opacity = value
                    opacityLabel.text = "Opacity · $value%"
                    drawing.previewGroupStyle(group.id, opacity, blend)
                }
            })
        }
        body.addView(slider, LinearLayout.LayoutParams(-1, dp(46)))
        body.addView(label("Blend mode"))
        val choices = listOf<LayerBlend?>(null) + LayerBlend.entries.filter { it.supported }
        val radios = android.widget.RadioGroup(this)
        for ((i, choice) in choices.withIndex()) {
            radios.addView(android.widget.RadioButton(this).apply {
                id = 1000 + i
                text = choice?.label ?: "Pass Through (default)"
                setTextColor(Color.WHITE)
                isChecked = choice == blend
            })
        }
        radios.setOnCheckedChangeListener { _, checked ->
            blend = choices.getOrNull(checked - 1000)
            drawing.previewGroupStyle(group.id, opacity, blend)
        }
        body.addView(radios)
        body.addView(label("Pass Through blends each layer as if there were no folder. Any other mode, " +
            "or opacity below 100%, merges the folder first.").apply { textSize = 11f })
        var done = false
        AlertDialog.Builder(this)
            .setTitle(group.name)
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Done") { _, _ ->
                done = true
                if (drawing.setGroupStyle(group.id, opacity, blend)) refreshButtons()
                redraw()
            }
            .setOnDismissListener { if (!done) drawing.setGroupStyle(group.id, group.opacity, group.blend) }
            .show()
    }

    fun groupOptions(group: LayerGroup) {
        revealed?.close()
        val state = drawing.layerState
        val count = state.layers.count { it.group?.id == group.id }
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "Rename group" to { renameGroup(group) }
        items += "Opacity & blend · ${group.blend?.label ?: "Pass Through"} ${group.opacity}%" to { folderStyle(group) }
        items += (if (group.id in collapsedGroups) "Expand" else "Collapse") to {
            if (!collapsedGroups.remove(group.id)) collapsedGroups += group.id
            redraw()
        }
        items += "Ungroup" to {
            drawing.ungroup(group.id)
            collapsedGroups -= group.id
            status.text = "${group.name} ungrouped · its layers stay"
            redraw()
        }
        if (count < state.layers.size) items += "Delete group…" to {
            AlertDialog.Builder(this).setTitle("Delete ${group.name}?")
                .setMessage("Deletes the group and its $count layer${if (count == 1) "" else "s"}. You can undo this.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    if (drawing.deleteGroup(group.id)) { collapsedGroups -= group.id; refreshButtons(); redraw() }
                }.show()
        }
        showMenu(items)
    }

    fun options() {
        val state = drawing.layerState
        val layer = state.layer
        val index = state.active
        revealed?.close()
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (layer.editableText != null) items += "Edit text" to { closeLayersPanel(); showTextTool(edit = index) }
        items += "Rename" to { showLayerRename { redraw() } }
        items += "Opacity · ${layer.opacity}%" to { closeLayersPanel(); beginLayerOpacity() }
        items += "Blend mode · ${layer.blend.label}" to { blendOptions() }
        items += (if (layer.alphaLock) "Turn Alpha Lock off" else "Alpha Lock") to {
            drawing.toggleAlphaLock()
            redraw()
        }
        items += (if (layer.reference) "Turn Reference off" else "Reference") to {
            drawing.toggleReference()
            status.text = if (drawing.layerState.layer.reference)
                "Reference: ColorDrop on other layers follows ${layer.name}" else "Reference off"
            redraw()
        }
        if (index > 0) items += (if (layer.clipped) "Remove Clipping Mask" else "Clipping Mask") to {
            drawing.toggleClip()
            redraw()
        }
        if (layer.visible) items += (if (layer.mask == null) "Add Mask" else "Edit Mask") to { editMask(layer) }
        if (layer.mask != null) items += "Mask options…" to { showMaskTools { redraw() } }
        if (layer.hasPixels() && !layer.alphaLock && drawing.maskShade == null) {
            items += "Clear layer…" to {
                AlertDialog.Builder(this).setTitle("Clear ${layer.name}?")
                    .setMessage("Only the contents of this layer are cleared. You can undo this change.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> drawing.clearDrawing(); redraw() }.show()
            }
        }
        val group = clipGroups(state.layers).first { index in it.first until it.end }
        // At the top or bottom, a layer in a folder can still move out of it.
        val canUp = if (layer.clipped) index < state.layers.lastIndex else group.end < state.layers.size || layer.group != null
        val canDown = if (layer.clipped) index > 1 else index > 0 || layer.group != null
        if (layer.group == null) items += "New group" to {
            if (drawing.newGroup()) {
                status.text = "${drawing.layerState.layer.group?.name} · move layers up or down to add them"
                redraw()
            }
        } else items += "Remove from ${layer.group.name}" to {
            if (drawing.leaveGroup()) { redraw(); scrollToActive() }
        }
        if (canUp) items += "Move up" to { if (drawing.moveLayer(1)) { redraw(); scrollToActive() } }
        if (canDown) items += "Move down" to { if (drawing.moveLayer(-1)) { redraw(); scrollToActive() } }
        if (state.layers.size < drawing.layerLimit) items += "Duplicate" to { duplicate(index) }
        if (drawing.canMergeDown(index)) items += "Merge Down" to {
            status.text = "Merging ${layer.name} down…"
            drawing.mergeLayers(listOf(index - 1, index), down = true) { message ->
                status.text = message
                refreshButtons()
                redraw()
            }
        }
        if (state.layers.size > 1) items += "Delete…" to { deletion(index, layer) }
        showMenu(items)
    }

    fun groupHeader(group: LayerGroup, state: LayerState): View {
        val count = state.layers.count { it.group?.id == group.id }
        val folded = group.id in collapsedGroups
        val header = row().apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(4), 0, dp(4), 0)
            background = galleryShape(0xff1f2a38.toInt(), 12, 0xff3e5674.toInt())
        }
        val arrow = galleryButton(if (folded) "▸" else "▾") {
            closeLayerOptions()
            if (!collapsedGroups.remove(group.id)) collapsedGroups += group.id
            redraw()
        }.apply {
            textSize = 18f
            setPadding(0, 0, 0, 0)
            contentDescription = (if (folded) "Expand " else "Collapse ") + group.name
        }
        header.addView(arrow, LinearLayout.LayoutParams(dp(40), -1))
        val title = column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label("📁 " + group.name).apply {
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(label("$count layer" + (if (count == 1) "" else "s") +
                (if (group.isolated) " · ${group.blend?.label ?: "Normal"} ${group.opacity}%" else "") +
                if (group.visible) "" else " · hidden").apply {
                textSize = 10f
                setTextColor(0xffd0ddf0.toInt())
            })
            setOnClickListener { groupOptions(group) }
            setOnTouchListener { v, e -> dragAware(v, e) }
            setOnLongClickListener { startDrag(this, header, -group.id) }
            contentDescription = "${group.name}, group options"
        }
        header.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        if (!group.visible) header.alpha = .7f
        val style = galleryButton(group.blend?.letter ?: "P") { folderStyle(group) }.apply {
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xff66adee.toInt())
            setPadding(0, 0, 0, 0)
            background = gallerySurface(0xff1d2733.toInt(), 9, 0xff495364.toInt())
            contentDescription = "${group.name}, ${group.blend?.label ?: "Pass Through"}, opacity ${group.opacity} percent"
        }
        header.addView(FrameLayout(this).apply {
            addView(style, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(40), -1))
        val eye = galleryButton(if (group.visible) "✓" else "") {}.apply {
            setPadding(0, 0, 0, 0)
            textSize = 16f
            setTextColor(0xff26303a.toInt())
            background = gallerySurface(if (group.visible) 0xffc8ced7.toInt() else 0xff202631.toInt(), 7,
                if (group.visible) Color.TRANSPARENT else 0xff6d7787.toInt())
            contentDescription = (if (group.visible) "Hide " else "Show ") + group.name
        }
        val eyeDock = FrameLayout(this).apply {
            addView(eye, FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val toggle = View.OnClickListener {
            closeLayerOptions()
            drawing.toggleGroup(group.id)
            refreshButtons()
            redraw()
        }
        eye.setOnClickListener(toggle)
        eyeDock.setOnClickListener(toggle)
        header.addView(eyeDock, LinearLayout.LayoutParams(dp(44), -1))
        return header
    }

    redraw = {
        val state = drawing.layerState
        val offset = scroll.scrollY
        revealed = null
        thumbViews.clear()
        updateRowSelection.clear()
        layerList.removeAllViews()
        rowIds.clear()
        for (index in state.layers.indices.reversed()) {
            val layer = state.layers[index]
            val folder = layer.group
            if (folder != null && (index == state.layers.lastIndex || state.layers[index + 1].group?.id != folder.id)) {
                rowIds += -folder.id
                layerList.addView(groupHeader(folder, state), LinearLayout.LayoutParams(-1, headerHeight).apply {
                    bottomMargin = rowSpacing
                })
            }
            if (folder != null && folder.id in collapsedGroups) continue
            val entry = row().apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(if (folder != null) dp(20) else dp(5), 0, dp(4), 0)
                if (!layer.shown) alpha = .55f
            }
            val key = LayerThumbnailKey.of(layer)
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = galleryShape(0xff191d25.toInt(), 6, 0xff555f6d.toInt())
                if (key != null) setImageBitmap(session.cache[key])
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (key != null) thumbViews.getOrPut(key) { ArrayList(1) }.add(image)
            val titleBox = column().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
                addView(label((if (layer.clipped) "↳ " else "") + layer.name).apply {
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                val flags = listOfNotNull(
                    "Text".takeIf { layer.editableText != null },
                    "Mask".takeIf { layer.mask != null },
                    "Alpha Lock".takeIf { layer.alphaLock },
                    "Reference".takeIf { layer.reference },
                    "Clipping".takeIf { layer.clipped }
                )
                if (flags.isNotEmpty()) addView(label(flags.joinToString(" · ")).apply {
                    textSize = 10f
                    setTextColor(0xffd0ddf0.toInt())
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }
            val opacity = galleryButton(layer.blend.letter) {
                revealed?.close(); revealed = null
                if (drawing.layerState.active != index) {
                    drawing.selectLayer(index)
                    updateRowSelection.values.forEach { it() }
                }
                blendOptions()
            }.apply {
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(0xff66adee.toInt())
                setPadding(0, 0, 0, 0)
                background = gallerySurface(0xff1d2733.toInt(), 9, 0xff495364.toInt())
                contentDescription = "${layer.name}, ${layer.blend.label}, opacity ${layer.opacity} percent. Change blend mode and opacity"
                tooltipText = "${layer.blend.label} · ${layer.opacity}%"
            }
            val visible = galleryButton("") {}.apply { setPadding(0, 0, 0, 0); textSize = 16f }
            fun updateVisibility() {
                val active = drawing.layerState.active == index
                val shown = drawing.layerState.layers[index].visible
                visible.text = if (shown) "✓" else ""
                visible.setTextColor(if (active) 0xff071929.toInt() else 0xff26303a.toInt())
                visible.background = gallerySurface(
                    if (!shown) 0xff202631.toInt() else if (active) 0xff369af8.toInt() else 0xffc8ced7.toInt(),
                    7, if (shown) Color.TRANSPARENT else 0xff6d7787.toInt())
                visible.contentDescription = (if (shown) "Hide " else "Show ") + layer.name
            }
            val updateSelection: () -> Unit = {
                val active = drawing.layerState.active == index
                val picked = !active && drawing.layerState.layers.getOrNull(index)?.let { it in selected } == true
                entry.background = galleryShape(when {
                    active -> 0xff263b53.toInt()
                    picked -> 0xff1d3550.toInt()
                    else -> 0xff272d36.toInt()
                }, 12, if (active) 0xff258cfc.toInt() else if (picked) 0xff5aa9ff.toInt() else 0xff3b4350.toInt())
                titleBox.contentDescription = layer.name +
                    if (active) ", active, open layer options" else ", select layer"
                updateVisibility()
            }
            updateSelection()
            updateRowSelection[index] = updateSelection
            fun toggleVisibility(tap: Long) {
                revealed?.close(); revealed = null
                val action = if (drawing.layerState.layers[index].visible) LayerAction.HIDE else LayerAction.SHOW
                timeLayerAction(action, layer, tap, { drawing.toggleLayer(index) }, ::updateVisibility)
            }
            bindLayerTap(visible, ::toggleVisibility)
            val actions = row()
            fun actionTile(kind: LayerGlyph, title: String, tint: Int,
                           enabled: Boolean, invoke: () -> Unit) {
                val icon = LayerPanelGlyph(this, kind).apply {
                    background = gallerySurface(if (enabled) tint else 0xff454953.toInt(), 12)
                    contentDescription = title
                    tooltipText = title
                    isFocusable = true
                    setOnClickListener { invoke() }
                    isEnabled = enabled
                }
                actions.addView(icon, LinearLayout.LayoutParams(0, rowHeight, 1f).apply { leftMargin = dp(4) })
            }
            actionTile(LayerGlyph.DUPLICATE, "Duplicate ${layer.name}", 0xff39424f.toInt(),
                state.layers.size < drawing.layerLimit) { duplicate(index) }
            actionTile(LayerGlyph.DELETE, "Delete ${layer.name}", 0xffed4146.toInt(),
                state.layers.size > 1) { drawing.layerState.layers.getOrNull(index)?.let { deletion(index, it) } }
            entry.addView(image, LinearLayout.LayoutParams(dp(if (panelWidth < dp(300)) 58 else 82), dp(52)))
            entry.addView(titleBox, LinearLayout.LayoutParams(0, -1, 1f))
            val opacityDock = FrameLayout(this).apply {
                addView(opacity, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            }
            val toggleDock = FrameLayout(this).apply {
                addView(visible, FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER))
                bindLayerTap(this, ::toggleVisibility)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            entry.addView(opacityDock, LinearLayout.LayoutParams(dp(40), dp(48)))
            entry.addView(toggleDock, LinearLayout.LayoutParams(dp(44), dp(48)))
            val swipeRow = LayerSwipeRow(this, entry, actions, dp(142)) { next ->
                closeLayerOptions()
                if (revealed !== next) revealed?.close()
                revealed = next
            }
            swipeRow.onSwipeRight = {
                closeLayerOptions()
                val current = drawing.layerState.layers.getOrNull(index)
                if (current != null && index != drawing.layerState.active) {
                    if (!selected.remove(current)) selected += current
                    swipeRow.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    updateRowSelection[index]?.invoke()
                    updateSelectionBar()
                }
            }
            fun choose(tap: Long) {
                if (revealed?.revealed == true) {
                    revealed?.close()
                    revealed = null
                    return
                }
                if (drawing.layerState.active == index) options()
                else {
                    closeLayerOptions()
                    val previous = drawing.layerState.active
                    timeLayerAction(LayerAction.SELECT, layer, tap, { drawing.selectLayer(index) }) {
                        if (drawing.layerState.active != previous) {
                            refreshButtons()
                            updateRowSelection[previous]?.invoke()
                            updateRowSelection[index]?.invoke()
                        }
                    }
                }
            }
            bindLayerTap(image, ::choose)
            bindLayerTap(titleBox, ::choose)
            titleBox.setOnLongClickListener { startDrag(titleBox, swipeRow, index) }
            image.setOnLongClickListener { startDrag(image, swipeRow, index) }
            rowIds += index
            layerList.addView(swipeRow, LinearLayout.LayoutParams(-1, rowHeight).apply { bottomMargin = rowSpacing })
        }
        updateCapacity()
        updateSelectionBar()
        scroll.post { scroll.scrollTo(0, offset) }
        queueLayerThumbnails(doc.width, doc.height)
    }
    add.setOnClickListener { if (drawing.addLayer()) { redraw(); scrollToActive() } }
    onLayerThumbnailReady = { key, bitmap ->
        thumbViews[key]?.forEach { it.setImageBitmap(bitmap) }
    }
    layerOverlay = overlay
    editorWorkspace.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    editorStrip[EditorTool.LAYERS].isSelected = true
    editorStrip[EditorTool.LAYERS].invalidate()
    redraw()
    scrollToActive()
}

internal fun MainActivity.showMaskTools(onChange: () -> Unit) {
    AlertDialog.Builder(this).setTitle("Mask options")
        .setItems(arrayOf("Reset mask", "Remove mask")) { _, position ->
        if (position == 0) drawing.resetMask() else drawing.removeMask()
        status.text = if (drawing.maskShade != null) "Layer Mask · ${drawing.maskShade?.label}"
            else "Drawing on artwork"
        refreshButtons()
        onChange()
    }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.showLayerRename(onRenamed: () -> Unit) {
    val previous = drawing.layerState.layer.name
    val body = column().apply { setPadding(dp(20), dp(5), dp(20), dp(5)) }
    val input = EditText(this).apply {
        setSingleLine(true)
        filters = arrayOf(InputFilter.LengthFilter(MAX_LAYER_NAME))
        hint = "Layer name"
        contentDescription = "Layer name"
        setText(previous)
        selectAll()
    }
    body.addView(input)
    val dialog = AlertDialog.Builder(this)
        .setTitle("Rename layer").setView(body)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Rename", null).create()
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val name = input.text.toString().trim()
        when {
            !validLayerName(name) -> input.error = "Enter a name up to $MAX_LAYER_NAME characters"
            !drawing.canRenameLayer(name) -> input.error = "This layer name is already in use"
            else -> {
                if (previous != name && drawing.renameLayer(name)) onRenamed()
                dialog.dismiss()
            }
        }
    }
}

internal fun MainActivity.beginLayerOpacity() {
    drawing.completeCurrentStroke()
    val layer = drawing.layerState.layer
    editingOpacity = true
    layerOpacitySlider.progress = layer.opacity
    previewLayerOpacity(layer.opacity)
    refreshButtons()
}

internal fun MainActivity.previewLayerOpacity(percent: Int) {
    val layer = drawing.layerState.layer
    drawing.previewLayerOpacity(percent)
    applyOpacity.isEnabled = !busy && percent != layer.opacity
    status.text = "${layer.name} opacity · ${percent}%" + if (layer.visible) "" else " · hidden"
}

internal fun MainActivity.endLayerOpacity(apply: Boolean) {
    if (!editingOpacity) return
    val percent = layerOpacitySlider.progress
    editingOpacity = false
    drawing.previewLayerOpacity(null)
    if (apply) drawing.setLayerOpacity(percent)
    status.text = if (apply) "Layer opacity · ${percent}%" else "Layer opacity unchanged"
    refreshButtons()
}

