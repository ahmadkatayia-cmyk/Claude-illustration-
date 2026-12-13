package com.creatiq.penprobe

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.Editable
import android.text.Layout
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import java.util.Locale

/** Fonts that ship with Android: every phone has them. */
private val textFonts: List<Pair<String, Typeface>> by lazy {
    listOf(
        "Sans" to Typeface.SANS_SERIF,
        "Serif" to Typeface.SERIF,
        "Mono" to Typeface.MONOSPACE,
        "Condensed" to Typeface.create("sans-serif-condensed", Typeface.NORMAL),
        "Light" to Typeface.create("sans-serif-light", Typeface.NORMAL),
        "Medium" to Typeface.create("sans-serif-medium", Typeface.NORMAL),
        "Black" to Typeface.create("sans-serif-black", Typeface.NORMAL),
        "Casual" to Typeface.create("casual", Typeface.NORMAL),
        "Cursive" to Typeface.create("cursive", Typeface.NORMAL),
        "Small caps" to Typeface.create("sans-serif-smallcaps", Typeface.NORMAL),
    )
}

/** What the artist chose last time, for the next text (this session). */
private class TextChoices(var font: Int = 0, var bold: Boolean = false, var italic: Boolean = false,
                          var style: TextStyle = TextStyle())
private val lastText = TextChoices()

private fun TextChoices.typeface(): Typeface =
    Typeface.create(textFonts[font].second, (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0))

private val alignments = listOf(Layout.Alignment.ALIGN_NORMAL, Layout.Alignment.ALIGN_CENTER, Layout.Alignment.ALIGN_OPPOSITE)

/** What is stored on the layer, to edit the text again later. */
private fun TextChoices.spec(text: String, color: Int, cx: Float, cy: Float) = TextSpec(
    text, font, bold, italic, style.sizeFraction, alignments.indexOf(style.align).coerceAtLeast(0), style.tracking,
    style.leading, style.underline, style.outline, style.caps, style.opacity, color or 0xff000000.toInt(), cx, cy)

private fun TextSpec.choices() = TextChoices(font.coerceIn(0, textFonts.size - 1), bold, italic, TextStyle(
    sizeFraction = sizeFraction, align = alignments[align], tracking = tracking, leading = leading,
    underline = underline, outline = outline, caps = caps, opacity = opacity))

/**
 * Add text: write on the canvas itself. A bar at the top holds the text field and tabs (Keyboard, Font,
 * Style, Design); the text shows live on the canvas in the brush color and is dragged into place.
 */
internal fun MainActivity.showTextTool(edit: Int = -1) {
    if (textPanel != null) return
    if (drawing.selecting) drawing.cancelSelection()
    // Editing: the layer's own text and style come back; its picture is hidden while the draft shows.
    val editing = drawing.layerState.layers.getOrNull(edit)?.editableText
    if (edit >= 0 && editing == null) { status.text = "This layer's text can no longer be edited"; return }
    if (editing != null && drawing.layerState.active != edit) { drawing.selectLayer(edit); refreshButtons() }
    val choices = editing?.choices() ?: lastText
    val startInk = activeInk.argb
    // The text keeps its color unless a new one is picked while editing.
    val color = { if (editing != null && activeInk.argb == startInk) editing.color else activeInk.argb }
    val draft = TextDraft(editing?.text ?: "", choices.style.copy(typeface = choices.typeface()),
        editing?.cx ?: (drawing.documentWidth / 2f), editing?.cy ?: (drawing.documentHeight / 2f), color)
    drawing.textDraft = draft
    if (editing != null) drawing.editingTextLayer = edit
    val oldInputMode = window.attributes.softInputMode
    // The bar is at the top, so the keyboard never needs to push the screen up.
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    val ime = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    val accent = 0xff54c7eb.toInt()

    val panel = column().apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = galleryShape(0xf2191c21.toInt(), 20, 0xff2f363f.toInt())
        elevation = dp(10).toFloat()
        isClickable = true
    }
    fun update() {
        draft.style = choices.style.copy(typeface = choices.typeface())
        drawing.textDraftChanged()
    }

    // Row 1: close · text · done.
    val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
    val input = EditText(this).apply {
        hint = "Type your text"
        textSize = 17f
        setTextColor(Color.WHITE)
        setHintTextColor(0xff6f7985.toInt())
        maxLines = 3
        background = galleryShape(0xff262c34.toInt(), 14)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        if (editing != null) { setText(editing.text); setSelection(editing.text.length) }
        filters = arrayOf(android.text.InputFilter.LengthFilter(MAX_TEXT_LENGTH))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) { draft.text = s?.toString() ?: ""; drawing.textDraftChanged() }
        })
    }
    fun close(commit: Boolean) {
        ime.hideSoftInputFromWindow(input.windowToken, 0)
        window.setSoftInputMode(oldInputMode)
        editorWorkspace.removeView(panel)
        textPanel = null
        textPanelClose = null
        if (commit && draft.text.isNotBlank()) {
            draft.text = draft.text.trimEnd()
            status.text = if (editing != null) "Changing text…" else "Adding text…"
            val spec = choices.spec(draft.text.take(MAX_TEXT_LENGTH), draft.color(),
                draft.cx.coerceIn(0f, drawing.documentWidth), draft.cy.coerceIn(0f, drawing.documentHeight))
            drawing.addTextLayer(draft, spec, if (editing != null) edit else -1) { message ->
                drawing.textDraft = null
                status.text = message
                refreshButtons()
            }
        } else {
            drawing.textDraft = null
            drawing.editingTextLayer = -1
            status.text = if (commit) "No text to add" else if (editing != null) "Text unchanged" else "Text cancelled"
        }
        refreshButtons()
    }
    fun round(caption: String, fill: Int, color: Int, click: () -> Unit) = galleryButton(caption, click).apply {
        textSize = 18f
        setTextColor(color)
        background = gallerySurface(fill, 22)
        setPadding(0, 0, 0, 0)
    }
    top.addView(round("✕", 0xff262c34.toInt(), 0xffc7ced6.toInt()) { close(false) }.apply { contentDescription = "Cancel text" },
        LinearLayout.LayoutParams(dp(42), dp(42)))
    top.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
    top.addView(round("✓", accent, 0xff0d1116.toInt()) { close(true) }.apply { contentDescription = "Add text" },
        LinearLayout.LayoutParams(dp(42), dp(42)))
    panel.addView(top)

    // Row 2: tabs.
    val tabs = row().apply {
        background = galleryShape(0xff232a33.toInt(), 16)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    panel.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    val content = FrameLayout(this)
    panel.addView(content, LinearLayout.LayoutParams(-1, -2))

    fun chip(caption: String, click: () -> Unit) = galleryButton(caption, click).apply { textSize = 14f }
    fun mark(button: Button, on: Boolean) {
        button.background = if (on) galleryShape(0xff2b3a48.toInt(), 14, accent) else gallerySurface(0xff262c34.toInt(), 14)
        button.setTextColor(if (on) Color.WHITE else 0xffb9c1cb.toInt())
    }

    // Font: each name written in its own font.
    val fontPage = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setPadding(0, dp(10), 0, dp(2)) }
    val fontRow = row()
    val fontButtons = textFonts.mapIndexed { i, (name, face) ->
        chip(name) {}.apply {
            typeface = face
            textSize = 16f
            setPadding(dp(14), 0, dp(14), 0)
            fontRow.addView(this, LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(6) })
        }
    }
    fun markFonts() = fontButtons.forEachIndexed { i, b -> mark(b, i == choices.font) }
    fontButtons.forEachIndexed { i, b -> b.setOnClickListener { choices.font = i; markFonts(); update() } }
    markFonts()
    fontPage.addView(fontRow)

    // Style: weight, decoration and alignment.
    val stylePage = column().apply { setPadding(0, dp(10), 0, dp(2)) }
    val toggles = row()
    stylePage.addView(toggles)
    fun toggle(caption: String, face: Int = Typeface.NORMAL, on: () -> Boolean, flip: () -> Unit): Button {
        lateinit var b: Button
        b = chip(caption) { flip(); mark(b, on()); update() }.apply { setTypeface(typeface, face) }
        mark(b, on())
        toggles.addView(b, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(5) })
        return b
    }
    toggle("B", Typeface.BOLD, { choices.bold }) { choices.bold = !choices.bold }
    toggle("I", Typeface.ITALIC, { choices.italic }) { choices.italic = !choices.italic }
    toggle("U̲", on = { choices.style.underline }) { choices.style = choices.style.copy(underline = !choices.style.underline) }
    toggle("Outline", on = { choices.style.outline }) { choices.style = choices.style.copy(outline = !choices.style.outline) }
    toggle("AA", on = { choices.style.caps }) { choices.style = choices.style.copy(caps = !choices.style.caps) }.apply {
        contentDescription = "All caps"
    }
    val aligns = row()
    stylePage.addView(aligns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    val alignChoices = listOf(Layout.Alignment.ALIGN_NORMAL to "Left", Layout.Alignment.ALIGN_CENTER to "Center",
        Layout.Alignment.ALIGN_OPPOSITE to "Right")
    val alignButtons = alignChoices.map { (a, name) -> chip(name) {}.also { aligns.addView(it, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(5) }) } to a }
    fun markAligns() = alignButtons.forEach { (b, a) -> mark(b, a == choices.style.align) }
    alignButtons.forEach { (b, a) -> b.setOnClickListener { choices.style = choices.style.copy(align = a); markAligns(); update() } }
    markAligns()

    // Design: sliders, name left and value right; double-tap resets.
    val designPage = column().apply { setPadding(dp(4), dp(6), dp(4), 0) }
    fun slider(name: String, max: Int, start: Int, reset: Int, show: (Int) -> String, set: (Int) -> Unit) {
        val head = row()
        head.addView(label(name).apply { textSize = 13f; setTextColor(0xffa9b1bc.toInt()) }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = label(show(start)).apply { textSize = 13f; setTextColor(Color.WHITE) }
        head.addView(value)
        designPage.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        var lastStart = 0L
        designPage.addView(SeekBar(this).apply {
            this.max = max
            progress = start
            contentDescription = name
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(2), 0xff1b2027.toInt())
                setSize(dp(20), dp(20))
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastStart < 300) b.progress = reset
                    lastStart = now
                }
                override fun onStopTrackingTouch(b: SeekBar) = Unit
                override fun onProgressChanged(b: SeekBar, v: Int, fromUser: Boolean) { value.text = show(v); set(v); update() }
            })
        }, LinearLayout.LayoutParams(-1, dp(32)))
    }
    val st = choices.style
    slider("Size", 290, (st.sizeFraction * 1000 - 10).toInt().coerceIn(0, 290), 50,
        { String.format(Locale.US, "%.1f%%", (10 + it) / 10f) }) { choices.style = choices.style.copy(sizeFraction = (10 + it) / 1000f) }
    slider("Letter spacing", 60, (st.tracking * 100 + 10).toInt().coerceIn(0, 60), 10,
        { "${it - 10}" }) { choices.style = choices.style.copy(tracking = (it - 10) / 100f) }
    slider("Line spacing", 20, ((st.leading - .5f) * 10).toInt().coerceIn(0, 20), 5,
        { String.format(Locale.US, "%.1f×", .5f + it / 10f) }) { choices.style = choices.style.copy(leading = .5f + it / 10f) }
    slider("Opacity", 100, (st.opacity * 100).toInt(), 100, { "$it%" }) { choices.style = choices.style.copy(opacity = it / 100f) }

    val pages = listOf(null, fontPage, stylePage, designPage)
    pages.forEach { it?.let { p -> content.addView(p); p.visibility = View.GONE } }
    val tabButtons = ArrayList<Button>()
    fun show(tab: Int) {
        pages.forEachIndexed { i, p -> p?.visibility = if (i == tab) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, b ->
            b.background = if (i == tab) galleryShape(0xff3a4554.toInt(), 13) else gallerySurface(Color.TRANSPARENT, 13)
            b.setTextColor(if (i == tab) Color.WHITE else 0xff9aa3ae.toInt())
        }
        if (tab == 0) { input.requestFocus(); ime.showSoftInput(input, 0) }
        else ime.hideSoftInputFromWindow(input.windowToken, 0)
    }
    listOf("Keyboard", "Font", "Style", "Design").forEachIndexed { i, name ->
        tabButtons += galleryButton(name) { show(i) }.apply { textSize = 13.5f }
            .also { tabs.addView(it, LinearLayout.LayoutParams(0, dp(34), 1f)) }
    }
    panel.addView(label("Drag the text on the canvas to place it · it uses the brush color").apply {
        textSize = 11.5f
        setTextColor(0xff7d8794.toInt())
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(8), 0, 0)
    })

    val width = minOf(resources.displayMetrics.widthPixels - dp(16), dp(520))
    editorWorkspace.addView(panel, FrameLayout.LayoutParams(width, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
        topMargin = dp(8)
    })
    textPanel = panel
    textPanelClose = { close(it) }
    status.text = "Type, then drag the text into place"
    show(0)
    input.post { input.requestFocus(); ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
}
