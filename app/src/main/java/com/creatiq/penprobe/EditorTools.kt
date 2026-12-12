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

internal fun MainActivity.chooseSelectionShape(forTransform: Boolean = false) {
    AlertDialog.Builder(this)
        .setTitle(if (forTransform) "Select an area to transform" else "Selection")
        .setItems(arrayOf("Rectangle", "Lasso")) { _, index ->
            if (!drawing.startSelection(SelectionShape.entries[index])) {
                status.text = "Select a visible layer with artwork"
            }
        }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.showEditorActions() {
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    actions += "Save to Gallery" to { saveSketch() }
    actions += "Import Creatiq project" to { pickGalleryFile(false) }
    actions += "New canvas from photo" to { pickGalleryFile(true) }
    actions += "Export…" to { chooseExport() }
    actions += "Fit canvas" to { drawing.fitCanvas(); status.text = "Canvas fitted to screen" }
    actions += "Stress benchmark (4K)…" to { confirmStressBenchmark() }
    actions += "Brush benchmark (4K)…" to {
        replaceDraft("Replace the current canvas?") { runBrushBenchmark() }
    }
    actions += "Add text…" to { showTextTool() }
    actions += "Symmetry: ${drawing.symmetry.label}…" to { chooseSymmetry() }
    actions += "QuickShape: " + (if (drawing.quickShape) "On" else "Off") + "…" to { showQuickShapeSettings() }
    actions += "Brush & eraser settings" to { showBrushSettings() }
    if (drawing.hasInk && drawing.maskShade == null && !drawing.layerState.layer.alphaLock) {
        actions += "Clear active layer…" to {
            AlertDialog.Builder(this).setTitle("Clear this layer?")
                .setMessage("The other layers stay as they are. You can undo this change.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ -> drawing.clearDrawing() }.show()
        }
    }
    AlertDialog.Builder(this).setTitle("Actions").setItems(actions.map { it.first }.toTypedArray()) { _, index ->
        actions[index].second()
    }.setNegativeButton("Close", null).show()
}

internal fun MainActivity.showQuickShapeSettings() {
    val section = column().apply { setPadding(dp(20), dp(8), dp(20), dp(4)) }
    val toggle = android.widget.Switch(this).apply {
        text = "Hold at the end of a stroke to snap a shape"
        isChecked = drawing.quickShape
    }
    section.addView(toggle)
    val delayText = label("")
    section.addView(delayText.apply { setPadding(0, dp(14), 0, 0) })
    fun showDelay(ms: Int) { delayText.text = String.format(Locale.US, "Hold time · %.2f s", ms / 1000f) }
    val delay = SeekBar(this).apply {
        max = (1500 - 300) / 50
        progress = ((drawing.quickShapeDelayMs - 300) / 50).toInt()
        contentDescription = "Hold time"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, value: Int, fromUser: Boolean) = showDelay(300 + value * 50)
            override fun onStartTrackingTouch(b: SeekBar?) = Unit
            override fun onStopTrackingTouch(b: SeekBar?) = Unit
        })
    }
    showDelay(drawing.quickShapeDelayMs.toInt())
    section.addView(delay)
    section.addView(label("While still holding: drag to resize and turn the shape. Put another finger down for a " +
        "perfect circle, square or equal triangle, and 15° steps.").apply {
        textSize = 12f
        setTextColor(0xff8c96a3.toInt())
        setPadding(0, dp(10), 0, 0)
    })
    AlertDialog.Builder(this).setTitle("QuickShape").setView(section)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Done") { _, _ ->
            drawing.quickShape = toggle.isChecked
            drawing.quickShapeDelayMs = 300L + delay.progress * 50L
            getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("quickShape", drawing.quickShape)
                .putInt("quickShapeDelay", drawing.quickShapeDelayMs.toInt()).apply()
            status.text = if (drawing.quickShape) "QuickShape on · hold ${"%.2f".format(Locale.US, drawing.quickShapeDelayMs / 1000f)} s"
                else "QuickShape off"
        }.show()
}

internal fun MainActivity.showTextTool() {
    val fonts = listOf(
        "Sans" to android.graphics.Typeface.SANS_SERIF, "Serif" to android.graphics.Typeface.SERIF,
        "Mono" to android.graphics.Typeface.MONOSPACE,
        "Condensed" to android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL),
        "Light" to android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL),
        "Black" to android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL),
        "Casual" to android.graphics.Typeface.create("casual", android.graphics.Typeface.NORMAL),
        "Cursive" to android.graphics.Typeface.create("cursive", android.graphics.Typeface.NORMAL),
        "Small caps" to android.graphics.Typeface.create("sans-serif-smallcaps", android.graphics.Typeface.NORMAL))
    var font = 0
    var bold = false
    var italic = false
    var align = 1
    val section = column().apply { setPadding(dp(18), dp(6), dp(18), dp(4)) }
    val input = EditText(this).apply {
        hint = "Your text"
        setText("")
        minLines = 2
        textSize = 24f
        setTextColor(activeInk.argb or 0xff000000.toInt())
        setBackgroundColor(0xff2a2f36.toInt())
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }
    fun style() {
        val s = (if (bold) android.graphics.Typeface.BOLD else 0) or (if (italic) android.graphics.Typeface.ITALIC else 0)
        input.typeface = android.graphics.Typeface.create(fonts[font].second, s)
        input.gravity = when (align) { 0 -> Gravity.START; 2 -> Gravity.END; else -> Gravity.CENTER_HORIZONTAL } or Gravity.TOP
    }
    section.addView(input)
    val fontRow = row()
    val fontButtons = ArrayList<Button>()
    for ((i, f) in fonts.withIndex()) fontButtons += button(fontRow, f.first) {
        font = i
        fontButtons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
        style()
    }.also { it.typeface = f.second; it.isAllCaps = false; it.alpha = if (i == 0) 1f else .55f }
    section.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(fontRow) })
    val styleRow = row()
    lateinit var boldButton: Button
    lateinit var italicButton: Button
    boldButton = button(styleRow, "Bold") { bold = !bold; boldButton.alpha = if (bold) 1f else .55f; style() }.also { it.alpha = .55f }
    italicButton = button(styleRow, "Italic") { italic = !italic; italicButton.alpha = if (italic) 1f else .55f; style() }.also { it.alpha = .55f }
    val alignButtons = ArrayList<Button>()
    for ((i, name) in listOf("Left", "Center", "Right").withIndex()) alignButtons += button(styleRow, name) {
        align = i
        alignButtons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
        style()
    }.also { it.alpha = if (i == 1) 1f else .55f }
    section.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(styleRow) })
    val sizeText = label("")
    section.addView(sizeText)
    val size = SeekBar(this).apply {
        max = 290
        progress = 50
        contentDescription = "Text size"
    }
    fun showSize() { sizeText.text = String.format(Locale.US, "Size · %.1f%% of the canvas height", (10 + size.progress) / 10f) }
    size.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(b: SeekBar?, v: Int, fromUser: Boolean) = showSize()
        override fun onStartTrackingTouch(b: SeekBar?) = Unit
        override fun onStopTrackingTouch(b: SeekBar?) = Unit
    })
    showSize()
    section.addView(size)
    section.addView(label("Uses the brush color. The text becomes a new layer; move or scale it with Transform.").apply {
        textSize = 11f
        setTextColor(0xff8c96a3.toInt())
    })
    style()
    val dialog = AlertDialog.Builder(this).setTitle("Add text").setView(ScrollView(this).apply { addView(section) })
        .setNegativeButton("Cancel", null).setPositiveButton("Add", null).create()
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val text = input.text.toString().trimEnd()
        if (text.isBlank()) { input.error = "Type some text"; return@setOnClickListener }
        val s = (if (bold) android.graphics.Typeface.BOLD else 0) or (if (italic) android.graphics.Typeface.ITALIC else 0)
        val alignment = when (align) {
            0 -> android.text.Layout.Alignment.ALIGN_NORMAL
            2 -> android.text.Layout.Alignment.ALIGN_OPPOSITE
            else -> android.text.Layout.Alignment.ALIGN_CENTER
        }
        dialog.dismiss()
        status.text = "Adding text…"
        drawing.addTextLayer(text, android.graphics.Typeface.create(fonts[font].second, s), (10 + size.progress) / 1000f,
            activeInk.argb or 0xff000000.toInt(), alignment) { message ->
            status.text = message
            refreshButtons()
        }
    }
}

internal fun MainActivity.chooseSymmetry() {
    val modes = Symmetry.entries
    AlertDialog.Builder(this).setTitle("Symmetry")
        .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(drawing.symmetry)) { dialog, which ->
            drawing.symmetry = modes[which]
            status.text = if (modes[which] == Symmetry.OFF) "Symmetry off"
                else "Symmetry: ${modes[which].label} · strokes repeat around the canvas centre"
            dialog.dismiss()
        }.setNegativeButton("Close", null).show()
}

