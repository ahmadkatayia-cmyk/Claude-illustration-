package com.creatiq.penprobe

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Transform: handles on the canvas, and below them the mode (Freeform / Uniform) and quick tools
 * (Flip, 45°, Fit, Snap, Reset), all visible at once. A tap on the canvas away from the selection
 * shows Cancel / Apply; tapping the Transform button again applies.
 */
internal fun MainActivity.showTransformPanel() {
    if (transformPanel != null) return
    val draft = drawing.selectionDraft() ?: return
    if (!draft.canTransform) {
        status.text = "This selection is too large to transform. Select a smaller area."
        return
    }
    drawing.useSelectionMode(SelectionMode.MOVE)
    val panel = column().apply {
        setPadding(dp(10), dp(8), dp(10), dp(6))
        background = galleryShape(0xf0161a20.toInt(), 24, 0xff2c333d.toInt())
        elevation = dp(10).toFloat()
        isClickable = true
    }
    // Modes: three equal parts of one rounded strip.
    val modes = row().apply {
        background = galleryShape(0xff232a33.toInt(), 18)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    val modeButtons = ArrayList<Button>()
    fun showMode() {
        modeButtons.forEachIndexed { i, b ->
            val on = when (i) {
                3 -> drawing.warping
                2 -> !drawing.warping && drawing.transformDistort
                0 -> !drawing.warping && !drawing.transformDistort && drawing.transformFreeform
                else -> !drawing.warping && !drawing.transformDistort && !drawing.transformFreeform
            }
            b.background = galleryShape(if (on) 0xff0a6fe0.toInt() else 0x00000000, 15)
            b.setTextColor(if (on) 0xffffffff.toInt() else 0xffb4bcc6.toInt())
        }
    }
    for ((i, name) in listOf("Freeform", "Uniform", "Distort", "Warp").withIndex()) {
        modeButtons += galleryButton(name) {
            if (i == 3) {
                val problem = drawing.startWarp()
                showMode()
                status.text = problem ?: "Warp · drag a point to bend · drag elsewhere to move · tap for Apply"
                return@galleryButton
            }
            // Leaving Warp drops the bend (it is only kept by Apply).
            if (drawing.warping) drawing.stopWarp()
            if (i < 2) drawing.transformFreeform = i == 0
            drawing.transformDistort = i == 2
            showMode()
            val distorted = drawing.selectionDraft()?.distorted == true
            status.text = when {
                i == 2 -> "Distort · drag each corner on its own · drag inside to move"
                distorted -> "This selection is distorted: Reset to use ${if (i == 0) "Freeform" else "Uniform"} handles"
                i == 0 -> "Freeform · corners and sides stretch each direction"
                else -> "Uniform · corners keep the proportions"
            }
        }.also {
            it.textSize = 13f
            it.setPadding(dp(2), 0, dp(2), 0)
            modes.addView(it, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
    }
    showMode()
    panel.addView(modes, LinearLayout.LayoutParams(-1, -2))
    // Quick tools: six equal cells, symbol above a short name.
    val tools = row().apply { setPadding(0, dp(6), 0, 0) }
    lateinit var snapButton: Button
    fun tool(symbol: String, name: String, click: () -> Unit) = galleryButton("$symbol\n$name") { click() }.also {
        it.textSize = 12f
        it.setLineSpacing(0f, .9f)
        it.setPadding(0, dp(4), 0, dp(4))
        tools.addView(it, LinearLayout.LayoutParams(0, dp(54), 1f))
    }
    fun report(done: Boolean, what: String) {
        status.text = when {
            drawing.warping -> "In Warp, drag the points (Reset makes it flat again)"
            done -> what
            else -> "Not possible: the result would be too small, too big or off the canvas"
        }
    }
    tool("⇆", "Flip H") { report(drawing.flipSelection(true), "Flipped horizontally") }
    tool("⇅", "Flip V") { report(drawing.flipSelection(false), "Flipped vertically") }
    tool("↻", "45°") { report(drawing.turnSelection(45f), "Turned 45°") }
    tool("⤢", "Fit") { report(drawing.fitSelectionToCanvas(), "Fitted to the canvas") }
    snapButton = tool("◎", "Snap") {
        drawing.transformSnap = !drawing.transformSnap
        snapButton.alpha = if (drawing.transformSnap) 1f else .5f
        snapButton.setTextColor(if (drawing.transformSnap) 0xff54c7eb.toInt() else 0xffededed.toInt())
        status.text = if (drawing.transformSnap) "Snap on · rotation in 15° steps" else "Snap off"
    }
    snapButton.alpha = if (drawing.transformSnap) 1f else .5f
    if (drawing.transformSnap) snapButton.setTextColor(0xff54c7eb.toInt())
    tool("↺", "Reset") {
        if (drawing.warping) { drawing.resetWarp(); status.text = "Warp reset" }
        else report(drawing.resetSelectionTransform(), "Transform reset")
    }
    panel.addView(tools, LinearLayout.LayoutParams(-1, -2))

    val actions = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = galleryShape(0xf0161a20.toInt(), 22, 0xff2c333d.toInt())
        elevation = dp(8).toFloat()
        setPadding(dp(4), 0, dp(4), 0)
        isClickable = true
        visibility = View.INVISIBLE
    }
    actions.addView(galleryButton("Cancel") { cancelTransform() }.apply { textSize = 14f; setPadding(dp(14), 0, dp(14), 0) },
        LinearLayout.LayoutParams(-2, dp(42)))
    actions.addView(galleryButton("Apply") { applyTransform() }.apply {
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xff54c7eb.toInt())
        setPadding(dp(14), 0, dp(14), 0)
    }, LinearLayout.LayoutParams(-2, dp(42)))
    val bottom = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
    bottom.addView(actions, LinearLayout.LayoutParams(-2, dp(44)).apply { bottomMargin = dp(8) })
    bottom.addView(panel, LinearLayout.LayoutParams(-1, -2))
    editorWorkspace.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
        leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(10)
    })
    transformPanel = bottom
    drawing.transforming = true
    transformActions = actions
    drawing.selectionTapped = {
        actions.visibility = if (actions.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
    }
    status.text = "Drag inside to move · corners scale · the round handle turns · tap the canvas for Apply"
    refreshButtons()
}

internal fun MainActivity.closeTransformPanel() {
    val panel = transformPanel ?: return
    editorWorkspace.removeView(panel)
    transformPanel = null
    drawing.transforming = false
    drawing.transformDistort = false
    transformActions = null
    drawing.selectionTapped = {}
    refreshButtons()
}

internal fun MainActivity.applyTransform() {
    if (drawing.warping) {
        if (!drawing.canApplyWarp) { status.text = "Busy, try again in a moment"; return }
        status.text = "Warping…"
        drawing.applyWarp { message -> status.text = message; refreshButtons() }
        closeTransformPanel()
        return
    }
    val changed = drawing.selectionDraft()?.moved == true
    if (changed && drawing.applySelection()) status.text = "Transform applied"
    else {
        if (changed) status.text = "Not applied. Try a larger change or a smaller selection."
        drawing.cancelSelection()
    }
    closeTransformPanel()
}

internal fun MainActivity.cancelTransform() {
    drawing.stopWarp()
    drawing.cancelSelection()
    closeTransformPanel()
    status.text = "Transform cancelled"
}
