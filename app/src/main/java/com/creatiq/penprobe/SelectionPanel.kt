package com.creatiq.penprobe

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast

/**
 * Selection: shape (Freehand, Rectangle, Ellipse) on one strip, and the actions in a 4 × 2 grid,
 * all visible at once. Tapping the Selection button again finishes (applies a move).
 */
internal fun MainActivity.showSelectionPanel() {
    if (selectionPanel != null) return
    val panel = column().apply {
        setPadding(dp(10), dp(8), dp(10), dp(6))
        background = galleryShape(0xf0161a20.toInt(), 24, 0xff2c333d.toInt())
        elevation = dp(10).toFloat()
        isClickable = true
    }
    val shapes = row().apply {
        background = galleryShape(0xff232a33.toInt(), 18)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    val shapeButtons = listOf(SelectionShape.AUTOMATIC to "Automatic", SelectionShape.LASSO to "Freehand",
        SelectionShape.RECTANGLE to "Rectangle", SelectionShape.ELLIPSE to "Ellipse").map { (shape, name) ->
        shape to galleryButton(name) {
            drawing.useSelectionShape(shape)
            getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
                .putString("selectionShape", shape.name).apply()
            selectionPanelRefresh?.invoke()
        }.also {
            it.textSize = 12.5f
            it.setPadding(dp(2), 0, dp(2), 0)
            shapes.addView(it, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
    }
    panel.addView(shapes, LinearLayout.LayoutParams(-1, -2))
    val grid = column().apply { setPadding(0, dp(4), 0, 0) }
    fun gridRow() = row().also { grid.addView(it, LinearLayout.LayoutParams(-1, -2)) }
    fun cell(row: LinearLayout, symbol: String, name: String, click: () -> Unit) =
        toolCell(symbol, name, click).also { row.addView(it, LinearLayout.LayoutParams(0, dp(58), 1f)) }
    val first = gridRow()
    val second = gridRow()
    fun mode(target: SelectionMode) {
        val next = if (drawing.selectionMode == target) SelectionMode.REPLACE else target
        if (!drawing.useSelectionMode(next)) status.text = "Finish the move first (Done), then add or remove"
        selectionPanelRefresh?.invoke()
    }
    val add = cell(first, "⊕", "Add") { mode(SelectionMode.ADD) }
    val remove = cell(first, "⊖", "Remove") { mode(SelectionMode.SUBTRACT) }
    val invert = cell(first, "◐", "Invert") {
        status.text = if (drawing.invertSelection()) "Selection inverted"
            else "Invert works on one shape that hasn't been moved"
    }
    val transform = cell(first, "⤡", "Transform") { showTransformPanel() }
    val copy = cell(second, "⧉", "Copy") {
        val result = when {
            drawing.layerState.layers.size >= drawing.layerLimit ->
                "No layer added: ${drawing.layerLimit} layers is the most this canvas size allows on this device."
            !drawing.canMoveSelection -> "Select an area first."
            !drawing.canCopySelection -> "Finish the move first (Done), then copy."
            drawing.copySelectedArtwork() -> "Copied to a new layer: ${drawing.layerState.layer.name}"
            else -> "No layer added: this copy exceeds the project limits."
        }
        status.text = result
    }
    fun paint(clear: Boolean) {
        status.text = if (clear) "Clearing…" else "Filling…"
        drawing.paintSelection(clear, activeInk.argb) { message -> status.text = message; refreshButtons() }
    }
    val fill = cell(second, "◼", "Fill") { paint(false) }
    val clear = cell(second, "⌫", "Clear") { paint(true) }
    // Deselect clears the selection and keeps the panel; the Selection button in the toolbar closes it.
    cell(second, "✕", "Deselect") {
        drawing.deselectArea()
        status.text = "Selection cleared · tap Selection in the toolbar to close"
        selectionPanelRefresh?.invoke()
    }.apply {
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xff54c7eb.toInt())
    }
    panel.addView(grid, LinearLayout.LayoutParams(-1, -2))

    // Feather: a slider that softens the selection's edge (shown under the grid while open).
    val featherBox = column().apply { visibility = View.GONE; setPadding(dp(4), dp(4), dp(4), 0) }
    val featherHead = row()
    featherHead.addView(label("Feather").apply { textSize = 13f; setTextColor(0xffa9b1bc.toInt()) },
        LinearLayout.LayoutParams(0, -2, 1f))
    val featherValue = label("0 px").apply { textSize = 13f; setTextColor(android.graphics.Color.WHITE) }
    featherHead.addView(featherValue)
    featherBox.addView(featherHead)
    // Squared so small radii get most of the slider.
    fun featherOf(progress: Int) = (progress / 100f).let { it * it } * MAX_FEATHER
    fun progressOf(radius: Float) = (kotlin.math.sqrt(radius / MAX_FEATHER) * 100f).toInt()
    val featherBar = android.widget.SeekBar(this).apply {
        max = 100
        contentDescription = "Feather"
        thumb = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(android.graphics.Color.WHITE)
            setStroke(dp(2), 0xff1b2027.toInt())
            setSize(dp(20), dp(20))
        }
        setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(b: android.widget.SeekBar) = Unit
            override fun onStopTrackingTouch(b: android.widget.SeekBar) = Unit
            override fun onProgressChanged(b: android.widget.SeekBar, v: Int, fromUser: Boolean) {
                if (!fromUser) return
                val radius = featherOf(v)
                featherValue.text = "${radius.toInt()} px"
                if (!drawing.setSelectionFeather(radius)) status.text = "Select an area first (not moved), then feather it"
            }
        })
    }
    featherBox.addView(featherBar, LinearLayout.LayoutParams(-1, dp(32)))
    panel.addView(featherBox, LinearLayout.LayoutParams(-1, -2))

    // Saved selections: Save on the left, then a thumbnail per saved one. Tap to load, hold to delete.
    val savedRow = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
    val featherButton = galleryButton("◌ Feather") {
        featherBox.visibility = if (featherBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        val radius = drawing.selectionDraft()?.feather ?: 0f
        featherBar.progress = progressOf(radius)
        featherValue.text = "${radius.toInt()} px"
        selectionPanelRefresh?.invoke()
    }.apply {
        textSize = 13f
        setPadding(dp(12), 0, dp(12), 0)
    }
    savedRow.addView(featherButton, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(6) })
    val save = galleryButton("＋ Save") {
        status.text = when {
            drawing.selectionDraft() == null -> "Select an area first, then save it"
            drawing.selectionDraft()?.moved == true -> "Finish the move first, then save"
            drawing.savedSelections.size >= MAX_SAVED_SELECTIONS -> "$MAX_SAVED_SELECTIONS selections saved: delete one first (touch and hold)"
            drawing.saveSelection() -> "Selection saved with this project"
            else -> "Could not save this selection"
        }
        selectionPanelRefresh?.invoke()
    }.apply {
        textSize = 13f
        setPadding(dp(12), 0, dp(12), 0)
        background = gallerySurface(0xff232a33.toInt(), 14)
        setTextColor(0xff54c7eb.toInt())
    }
    savedRow.addView(save, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(6) })
    val thumbs = row()
    val emptyHint = label("Saved selections appear here").apply {
        textSize = 11.5f
        setTextColor(0xff6f7985.toInt())
    }
    savedRow.addView(android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(thumbs)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    savedRow.addView(emptyHint)
    panel.addView(savedRow, LinearLayout.LayoutParams(-1, -2))
    var shownSaved: List<SelectionMove>? = null
    fun fillSaved() {
        val list = drawing.savedSelections
        if (list === shownSaved) return
        shownSaved = list
        thumbs.removeAllViews()
        emptyHint.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        list.forEachIndexed { i, m ->
            thumbs.addView(SelectionThumb(this, m, drawing.documentWidth, drawing.documentHeight).apply {
                contentDescription = "Saved selection ${i + 1}"
                background = gallerySurface(0xff232a33.toInt(), 12)
                setOnClickListener {
                    status.text = if (drawing.loadSelection(i)) "Saved selection ${i + 1} loaded" else "Could not load this selection"
                    selectionPanelRefresh?.invoke()
                }
                setOnLongClickListener {
                    android.app.AlertDialog.Builder(this@showSelectionPanel).setTitle("Delete saved selection ${i + 1}?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ ->
                            drawing.deleteSavedSelection(i)
                            status.text = "Saved selection deleted"
                            selectionPanelRefresh?.invoke()
                        }.show()
                    true
                }
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(6) })
        }
    }
    val bottom = FrameLayout(this)
    bottom.addView(panel, FrameLayout.LayoutParams(-1, -2))
    editorWorkspace.addView(bottom, FrameLayout.LayoutParams(panelWidth(), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(10)
    })
    selectionPanel = bottom
    selectionPanelRefresh = {
        for ((shape, button) in shapeButtons) {
            val on = drawing.selectionShape == shape
            button.background = galleryShape(if (on) 0xff0a6fe0.toInt() else 0x00000000, 15)
            button.setTextColor(if (on) 0xffffffff.toInt() else 0xffb4bcc6.toInt())
        }
        fun mark(button: Button, on: Boolean) {
            button.background = galleryShape(if (on) 0xff0a6fe0.toInt() else 0x00000000, 14)
        }
        mark(add, drawing.selectionMode == SelectionMode.ADD)
        mark(remove, drawing.selectionMode == SelectionMode.SUBTRACT)
        val has = drawing.canMoveSelection
        for (b in listOf(invert, transform, copy, fill, clear)) b.isEnabled = has
        save.isEnabled = has && drawing.selectionDraft()?.moved != true
        save.alpha = if (save.isEnabled) 1f else .45f
        featherButton.isEnabled = save.isEnabled
        featherButton.alpha = save.alpha
        val open = featherBox.visibility == View.VISIBLE
        featherButton.background = if (open) galleryShape(0xff2b3a48.toInt(), 14, 0xff54c7eb.toInt())
            else gallerySurface(0xff232a33.toInt(), 14)
        if (!save.isEnabled && open) featherBox.visibility = View.GONE
        // Follow the selection (a loaded one brings its own feather).
        if (open && !featherBar.isPressed) drawing.selectionDraft()?.let {
            featherBar.progress = progressOf(it.feather); featherValue.text = "${it.feather.toInt()} px"
        }
        fillSaved()
        bottom.visibility = if (transformPanel != null) View.GONE else View.VISIBLE
    }
    selectionPanelRefresh?.invoke()
}

internal fun MainActivity.closeSelectionPanel() {
    val panel = selectionPanel ?: return
    editorWorkspace.removeView(panel)
    selectionPanel = null
    selectionPanelRefresh = null
}

/** Done: apply a move or transform if there is one; otherwise keep the selection as the painting area. */
internal fun MainActivity.finishSelection() {
    val moved = drawing.selectionDraft()?.moved == true
    if (moved && !drawing.applySelection()) {
        status.text = "Not applied. Try a larger change or a smaller selection."
        Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
        return
    }
    // Done on a selection that was not moved: it stays on, and painting keeps inside it.
    if (!moved && drawing.selectionDraft() != null) keepSelectionForPainting() else drawing.cancelSelection()
}

/** Start selecting with the last used shape (Freehand the first time). */
internal fun MainActivity.beginSelection() {
    val saved = getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE)
        .getString("selectionShape", null)
    val shape = SelectionShape.entries.firstOrNull { it.name == saved } ?: SelectionShape.LASSO
    if (!drawing.startSelection(shape)) status.text = "Show this layer to select on it"
}

/** A painting tool was picked while selecting: the selection stays on as the area to paint inside. */
internal fun MainActivity.keepSelectionForPainting() {
    if (!drawing.selecting || !drawing.canKeepSelection) return
    val had = drawing.selectionDraft() != null
    drawing.keepSelectionAsClip()
    if (had) status.text = "Painting inside the selection · tap Selection to edit it"
}

/** A small pill over the canvas while a selection limits painting; ✕ clears it. */
internal fun MainActivity.refreshClipChip() {
    val on = drawing.activeClip != null && !drawing.selecting
    val chip = clipChip
    if (!on) { chip?.visibility = android.view.View.GONE; return }
    if (chip == null) {
        val pill = galleryButton("Selection on   ✕") {
            drawing.clearClip()
            status.text = "Selection cleared"
        }.apply {
            textSize = 13f
            background = galleryShape(0xe6161a20.toInt(), 18, 0xff3d8bff.toInt())
            setPadding(dp(14), 0, dp(14), 0)
            contentDescription = "Clear selection"
            elevation = dp(6).toFloat()
        }
        editorWorkspace.addView(pill, android.widget.FrameLayout.LayoutParams(-2, dp(34),
            android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(46) })
        clipChip = pill
    } else chip.visibility = android.view.View.VISIBLE
}

/** A saved selection drawn small: its shape in white on the panel, scaled to the canvas. */
internal class SelectionThumb(context: android.content.Context, private val move: SelectionMove,
                              private val docW: Float, private val docH: Float) : View(context) {
    private val path = android.graphics.Path()
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xffdde3ea.toInt() }
    private val frame = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = 0xff4a5462.toInt()
    }
    private var builtFor = -1

    init { isClickable = true; isFocusable = true }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (docW < 1f || docH < 1f) return
        val pad = 6f * resources.displayMetrics.density
        val k = minOf((width - 2 * pad) / docW, (height - 2 * pad) / docH)
        val ox = (width - docW * k) / 2f
        val oy = (height - docH * k) / 2f
        if (builtFor != width) {
            builtFor = width
            if (!selectionPath(path, move, k, ox, oy)) path.rewind()
        }
        frame.strokeWidth = resources.displayMetrics.density
        canvas.drawRect(ox, oy, ox + docW * k, oy + docH * k, frame)
        canvas.drawPath(path, fill)
    }
}

/** Edit Shape (after a QuickShape) and Done (while its handles show): a pill over the canvas. */
internal fun MainActivity.showShapeChip(state: Int) {
    if (state == 0) { shapeChip?.visibility = android.view.View.GONE; return }
    val chip = shapeChip ?: galleryButton("Edit Shape") {
        if (drawing.shapeEditingNow) { drawing.finishShapeEdit(); status.text = "Shape done" }
        else if (drawing.editLastShape()) status.text = "Edit Shape · drag the points · tap elsewhere when done"
        else status.text = "Draw a new shape to edit it"
    }.apply {
        textSize = 13f
        setPadding(dp(16), 0, dp(16), 0)
        elevation = dp(6).toFloat()
        editorWorkspace.addView(this, android.widget.FrameLayout.LayoutParams(-2, dp(34),
            android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6) })
        // Right of the middle; Continue filling sits left of it.
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.translationX = v.width / 2f + dp(5) }
        shapeChip = this
    }
    chip.visibility = android.view.View.VISIBLE
    chip.text = if (state == 2) "✓ Done" else "Edit Shape"
    chip.contentDescription = if (state == 2) "Finish editing the shape" else "Edit the last shape"
    chip.background = if (state == 2) gallerySurface(0xff54c7eb.toInt(), 18)
        else galleryShape(0xe6161a20.toInt(), 18, 0xff3d8bff.toInt())
    chip.setTextColor(if (state == 2) 0xff0d1116.toInt() else android.graphics.Color.WHITE)
}

/**
 * A tool button of Selection and Transform: a large symbol over a short name. Off (nothing selected)
 * it turns a clear dim grey, not just faint.
 */
internal fun MainActivity.toolCell(symbol: String, name: String, click: () -> Unit): Button =
    galleryButton("") { click() }.also {
        val text = android.text.SpannableString("$symbol\n$name")
        text.setSpan(android.text.style.RelativeSizeSpan(1.6f), 0, symbol.length, 0)
        it.text = text
        it.textSize = 12f
        it.setLineSpacing(0f, .95f)
        it.setPadding(0, dp(3), 0, dp(3))
        it.setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0xff59626d.toInt(), 0xffededed.toInt())))
    }
