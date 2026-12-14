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

internal fun MainActivity.showAdjustDock() {
    if (adjustDock != null) return
    closeLayersPanel()
    colorPanel?.close()
    drawing.exitFillMode()
    val scroller = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
    }
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }
    adjustTiles.clear()
    for (kind in AdjustKind.entries) {
        val tile = AdjustTile(this, kind).apply { setOnClickListener { chooseAdjust(kind) } }
        adjustTiles += tile
        row.addView(tile, LinearLayout.LayoutParams(dp(74), dp(74)))
    }
    scroller.addView(row)
    val dock = FrameLayout(this).apply {
        background = galleryShape(0xf0161a20.toInt(), 30, 0xff2c333d.toInt())
        elevation = dp(10).toFloat()
        addView(scroller, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        isClickable = true
    }
    editorWorkspace.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
        leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(10)
    })
    adjustDock = dock
    drawing.smudgeStatus = { message -> status.text = message }
    drawing.adjustEnded = {
        adjustControls?.let { editorWorkspace.removeView(it) }
        adjustControls = null
        adjustTitle?.let { editorWorkspace.removeView(it) }
        adjustTitle = null
        adjustMain = null
        adjustTiles.forEach { it.isSelected = false; it.invalidate() }
        adjustDock?.visibility = View.VISIBLE
    }
    drawing.adjustDragged = { fraction ->
        adjustMain?.let { it.progress = (it.progress + fraction * it.max).roundToInt().coerceIn(0, it.max) }
    }
    status.text = "Adjustments · choose a tool"
    refreshButtons()
}

internal fun MainActivity.closeAdjustDock(apply: Boolean) {
    val finish = {
        adjustControls?.let { editorWorkspace.removeView(it) }
        adjustControls = null
        adjustTitle?.let { editorWorkspace.removeView(it) }
        adjustTitle = null
        adjustMain = null
        adjustDock?.let { editorWorkspace.removeView(it) }
        adjustDock = null
        refreshButtons()
    }
    if (apply && drawing.adjusting) applyAdjust { finish() } else { drawing.cancelAdjust(); finish() }
}

internal fun MainActivity.applyAdjust(then: () -> Unit = {}) {
    if (!drawing.adjusting) return then()
    status.text = "Applying…"
    drawing.applyAdjust { message ->
        if (message.isNotEmpty()) status.text = message
        adjustControls?.let { editorWorkspace.removeView(it) }
        adjustControls = null
        adjustTitle?.let { editorWorkspace.removeView(it) }
        adjustTitle = null
        adjustDock?.visibility = View.VISIBLE
        adjustMain = null
        adjustTiles.forEach { it.isSelected = false; it.invalidate() }
        refreshButtons()
        then()
    }
}

internal fun MainActivity.chooseAdjust(kind: AdjustKind) {
    if (drawing.adjustBusy) return
    if (drawing.adjusting) drawing.cancelAdjust()
    drawing.beginAdjust(kind)?.let { reason ->
        Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        return
    }
    adjustTiles.forEach { it.isSelected = it.kind == kind; it.invalidate() }
    adjustControls?.let { editorWorkspace.removeView(it) }
    adjustTitle?.let { editorWorkspace.removeView(it) }
    // While a tool is open the tile strip steps aside, leaving the canvas as much room as possible.
    adjustDock?.visibility = View.GONE
    val panel = column().apply {
        setPadding(dp(16), dp(10), dp(16), dp(8))
        background = galleryShape(0xf0161a20.toInt(), 24, 0xff2c333d.toInt())
        elevation = dp(10).toFloat()
        isClickable = true
    }
    val sliders = ArrayList<Pair<SeekBar, Int>>()
    var curvesReset: (() -> Unit)? = null
    drawing.adjustDraggedFrom = { _, _ -> }
    drawing.adjustDragDoc = { _, _, _, _ -> }
    drawing.adjustTapped = { _, _ -> }
    /** A slider: name on the left, value on the right; [track] colors the bar by what it does. Double-tap resets. */
    fun slider(name: String, min: Int, max: Int, suffix: String, track: IntArray? = null, changed: () -> Unit): SeekBar {
        val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(name).apply { textSize = 13f; setTextColor(0xffa9b1bc.toInt()) }, LinearLayout.LayoutParams(0, -2, 1f))
        val valueText = label("0$suffix").apply { textSize = 13f; setTextColor(Color.WHITE) }
        head.addView(valueText)
        panel.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        var lastStart = 0L
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = -min
            if (track != null) {
                progressDrawable = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, track).apply {
                    cornerRadius = dp(3).toFloat()
                    setSize(-1, dp(5))
                }
                splitTrack = false
            }
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(2), 0xff1b2027.toInt())
                setSize(dp(20), dp(20))
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) {
                    adjustMain = b
                    val now = SystemClock.uptimeMillis()
                    if (now - lastStart < 300) b.progress = -min
                    lastStart = now
                }
                override fun onStopTrackingTouch(b: SeekBar) = Unit
                override fun onProgressChanged(b: SeekBar, value: Int, fromUser: Boolean) {
                    valueText.text = "${value + min}$suffix"
                    changed()
                }
            })
        }
        sliders += bar to min
        panel.addView(bar, LinearLayout.LayoutParams(-1, dp(34)))
        return bar
    }
    when (kind) {
        AdjustKind.HSL -> {
            lateinit var hue: SeekBar
            lateinit var sat: SeekBar
            lateinit var bright: SeekBar
            val update = {
                drawing.setAdjust(AdjustParams(kind, hue = (hue.progress - 180).toFloat(),
                    saturation = (sat.progress - 100).toFloat(), brightness = (bright.progress - 100).toFloat()))
            }
            hue = slider("Hue", -180, 180, "°", intArrayOf(0xff00ffff.toInt(), 0xff0000ff.toInt(), 0xffff00ff.toInt(),
                0xffff0000.toInt(), 0xffffff00.toInt(), 0xff00ff00.toInt(), 0xff00ffff.toInt())) { update() }
            sat = slider("Saturation", -100, 100, "%", intArrayOf(0xff8a8a8a.toInt(), 0xffe0443a.toInt())) { update() }
            bright = slider("Brightness", -100, 100, "%", intArrayOf(Color.BLACK, Color.WHITE)) { update() }
            adjustMain = hue
        }
        AdjustKind.BLUR -> {
            lateinit var amount: SeekBar
            amount = slider("Gaussian Blur", 0, 100, "%") { drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat())) }
            adjustMain = amount
        }
        AdjustKind.SHARPEN -> {
            lateinit var amount: SeekBar
            amount = slider("Sharpen", 0, 100, "%") { drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat())) }
            adjustMain = amount
        }
        AdjustKind.BALANCE -> {
            val values = FloatArray(9)
            var range = 1
            var loading = false
            lateinit var cr: SeekBar
            lateinit var mg: SeekBar
            lateinit var yb: SeekBar
            val update = {
                if (!loading) {
                    values[range * 3] = (cr.progress - 100).toFloat()
                    values[range * 3 + 1] = (mg.progress - 100).toFloat()
                    values[range * 3 + 2] = (yb.progress - 100).toFloat()
                    drawing.setAdjust(AdjustParams(kind, balance = values.copyOf()))
                }
            }
            val tabs = row()
            val tabButtons = ArrayList<Button>()
            for ((i, name) in listOf("Shadows", "Midtones", "Highlights").withIndex()) {
                tabButtons += button(tabs, name) {
                    range = i
                    loading = true
                    cr.progress = values[i * 3].toInt() + 100
                    mg.progress = values[i * 3 + 1].toInt() + 100
                    yb.progress = values[i * 3 + 2].toInt() + 100
                    loading = false
                    tabButtons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
                }.also { it.alpha = if (i == 1) 1f else .55f }
            }
            panel.addView(tabs)
            cr = slider("Cyan ↔ Red", -100, 100, "", intArrayOf(0xff00e5ff.toInt(), 0xff7d7d7d.toInt(), 0xffff3b30.toInt())) { update() }
            mg = slider("Magenta ↔ Green", -100, 100, "", intArrayOf(0xffff2bd6.toInt(), 0xff7d7d7d.toInt(), 0xff34c759.toInt())) { update() }
            yb = slider("Yellow ↔ Blue", -100, 100, "", intArrayOf(0xffffd60a.toInt(), 0xff7d7d7d.toInt(), 0xff0a84ff.toInt())) { update() }
            curvesReset = {
                values.fill(0f)
                drawing.setAdjust(AdjustParams(kind, balance = values.copyOf()))
            }
            adjustMain = cr
        }
        AdjustKind.GRADIENT -> {
            lateinit var bar: GradientBar
            lateinit var strength: SeekBar
            val update = { drawing.setAdjust(AdjustParams(kind, amount = strength.progress.toFloat(), gradient = bar.table())) }
            bar = GradientBar(this) { update() }
            val first = GRADIENT_PRESETS.first()
            bar.set(first.second, first.third)
            val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((name, positions, colors) in GRADIENT_PRESETS) {
                presets.addView(galleryButton(name) {
                    bar.set(positions, colors)
                    update()
                }.apply {
                    textSize = 12f
                    setPadding(dp(12), 0, dp(12), 0)
                    background = gallerySurface(0xff2a313b.toInt(), 10)
                }, LinearLayout.LayoutParams(-2, dp(36)).apply { rightMargin = dp(6) })
            }
            panel.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(presets)
            })
            panel.addView(bar, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(6) })
            val colorRow = row()
            button(colorRow, "Use brush color for the stop") { bar.setSelectedColor(activeInk.argb) }
            panel.addView(colorRow)
            strength = slider("Strength", 0, 100, "%") { update() }
            strength.progress = 100
            curvesReset = { bar.set(first.second, first.third); strength.progress = 100; update() }
            adjustMain = strength
        }
        AdjustKind.MOTION -> {
            lateinit var amount: SeekBar
            lateinit var angle: SeekBar
            val update = { drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat(), angle = angle.progress.toFloat())) }
            amount = slider("Motion Blur", 0, 100, "%") { update() }
            angle = slider("Direction", 0, 180, "°") { update() }
            drawing.adjustDraggedFrom = { dx, dy ->
                val length = kotlin.math.hypot(dx, dy)
                if (length > dp(16)) {
                    var deg = Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()).toFloat()
                    if (deg < 0) deg += 180f
                    if (deg >= 180f) deg -= 180f
                    angle.progress = deg.roundToInt()
                    amount.progress = (length / editorWorkspace.width.coerceAtLeast(1) * 160f).roundToInt().coerceIn(0, 100)
                }
            }
            adjustMain = null
        }
        AdjustKind.PERSPECTIVE -> {
            lateinit var amount: SeekBar
            var cx = .5f
            var cy = .5f
            val update = { drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat(), centerX = cx, centerY = cy)) }
            amount = slider("Perspective Blur", 0, 100, "%") { update() }
            drawing.adjustTapped = { fx, fy -> cx = fx; cy = fy; update() }
            update()
            adjustMain = amount
        }
        AdjustKind.NOISE, AdjustKind.BLOOM, AdjustKind.GLITCH, AdjustKind.HALFTONE, AdjustKind.CHROMATIC -> {
            var mode = 0
            var seed = 1
            var cx = .5f
            var cy = .5f
            var angle = 0f
            lateinit var amount: SeekBar
            var e1: SeekBar? = null
            var e2: SeekBar? = null
            var e3: SeekBar? = null
            val update = {
                drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat(), mode = mode, seed = seed,
                    p1 = (e1?.progress ?: 50).toFloat(), p2 = (e2?.progress ?: 50).toFloat(), p3 = (e3?.progress ?: 50).toFloat(),
                    centerX = cx, centerY = cy, angle = angle))
            }
            val modes = when (kind) {
                AdjustKind.NOISE -> listOf("Clouds", "Billows", "Ridges")
                AdjustKind.GLITCH -> listOf("Artifact", "Wave", "Signal", "Diverge")
                AdjustKind.HALFTONE -> listOf("Full Color", "Screen Print", "Newspaper")
                AdjustKind.CHROMATIC -> listOf("Perspective", "Displace")
                else -> emptyList()
            }
            if (modes.isNotEmpty()) {
                val tabs = row()
                val tabButtons = ArrayList<Button>()
                for ((i, name) in modes.withIndex()) {
                    tabButtons += button(tabs, name) {
                        mode = i
                        tabButtons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
                        update()
                    }.also { it.alpha = if (i == 0) 1f else .55f }
                }
                panel.addView(tabs)
            }
            val title = when (kind) {
                AdjustKind.NOISE -> "Noise"; AdjustKind.BLOOM -> "Bloom"; AdjustKind.GLITCH -> "Glitch"
                AdjustKind.HALFTONE -> "Halftone"; else -> "Chromatic Aberration"
            }
            amount = slider(title, 0, 100, "%") { update() }
            fun extra(name: String, start: Int) = slider(name, 0, 100, "%") { update() }.also { it.progress = start }
            when (kind) {
                AdjustKind.NOISE -> { e1 = extra("Scale", 40); e2 = extra("Octaves", 50) }
                AdjustKind.BLOOM -> { e1 = extra("Transition", 55); e2 = extra("Size", 40); e3 = extra("Burn", 20) }
                AdjustKind.GLITCH -> e1 = extra("Block size", 40)
                AdjustKind.HALFTONE -> e1 = extra("Dot size", 35)
                else -> {
                    lateinit var dir: SeekBar
                    dir = slider("Direction (Displace)", 0, 360, "°") { angle = dir.progress.toFloat(); update() }
                    drawing.adjustTapped = { fx, fy -> cx = fx; cy = fy; update() }
                }
            }
            if (kind == AdjustKind.NOISE || kind == AdjustKind.GLITCH) {
                val shuffle = row()
                button(shuffle, "Shuffle") { seed = (seed * 1103515245 + 12345) and 0x7fffffff; update() }
                panel.addView(shuffle)
            }
            curvesReset = { mode = 0; seed = 1; cx = .5f; cy = .5f; angle = 0f; update() }
            adjustMain = amount
        }
        AdjustKind.CLONE -> { adjustMain = null; curvesReset = { drawing.clearPencil() } }
        AdjustKind.FILL -> {
            var type = 0
            var place = 0
            var toTransparent = true
            var swapped = false
            var from = floatArrayOf(.5f, .2f, .5f, .8f)
            lateinit var amount: SeekBar
            val update = {
                val a = activeInk.argb
                val b = if (toTransparent) a and 0x00ffffff else previousInk.argb
                drawing.setAdjust(AdjustParams(kind, amount = amount.progress.toFloat(), mode = type, p1 = place.toFloat(),
                    fill = from.copyOf(), colorA = if (swapped) b else a, colorB = if (swapped) a else b))
            }
            fun tabs(names: List<String>, pick: (Int) -> Unit) {
                val strip = row()
                val buttons = ArrayList<Button>()
                for ((i, name) in names.withIndex()) {
                    buttons += button(strip, name) {
                        pick(i)
                        buttons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
                        update()
                    }.also { it.alpha = if (i == 0) 1f else .55f }
                }
                panel.addView(strip)
            }
            tabs(listOf("Linear", "Radial")) { type = it }
            tabs(listOf("Over", "On paint", "Behind")) { place = it }
            tabs(listOf("Color → clear", "Color → previous")) { toTransparent = it == 0 }
            val swapRow = row()
            button(swapRow, "Swap ends") { swapped = !swapped; update() }
            panel.addView(swapRow)
            amount = slider("Opacity", 0, 100, "%") { update() }
            amount.progress = 100
            drawing.adjustDragDoc = { x0, y0, x1, y1 -> from = floatArrayOf(x0, y0, x1, y1); update() }
            curvesReset = { from = floatArrayOf(.5f, .2f, .5f, .8f); swapped = false; update() }
            update()
            adjustMain = null
        }
        AdjustKind.LIQUIFY -> {
            var mode = LiquifyMode.PUSH
            lateinit var size: SeekBar
            lateinit var pressure: SeekBar
            val update = { drawing.setLiquify(mode, size.progress.toFloat(), pressure.progress.toFloat()) }
            val tabButtons = ArrayList<Button>()
            for (rowModes in LiquifyMode.entries.chunked(3)) {
                val tabs = row()
                for (m in rowModes) {
                    tabButtons += button(tabs, m.label) {
                        mode = m
                        tabButtons.forEachIndexed { j, b -> b.alpha = if (LiquifyMode.entries[j] == m) 1f else .55f }
                        update()
                    }.also { it.alpha = if (m == LiquifyMode.PUSH) 1f else .55f }
                }
                panel.addView(tabs)
            }
            size = slider("Size", 0, 100, "%") { update() }
            pressure = slider("Pressure", 0, 100, "%") { update() }
            size.progress = 40
            pressure.progress = 50
            curvesReset = { drawing.resetLiquify() }
            adjustMain = null
        }
        AdjustKind.CURVES -> {
            lateinit var editor: CurvesEditor
            editor = CurvesEditor(this) {
                drawing.setAdjust(AdjustParams(kind, lut = curvesLut(editor.channels[0], editor.channels[1],
                    editor.channels[2], editor.channels[3])))
            }
            editor.histogram = drawing.adjustHistogram()
            val tabs = row()
            val names = listOf("Gamma", "Red", "Green", "Blue")
            val tabButtons = ArrayList<Button>()
            for ((i, name) in names.withIndex()) {
                tabButtons += button(tabs, name) {
                    editor.channel = i
                    tabButtons.forEachIndexed { j, b -> b.alpha = if (j == i) 1f else .55f }
                }.also { it.alpha = if (i == 0) 1f else .55f }
            }
            panel.addView(tabs)
            panel.addView(editor, LinearLayout.LayoutParams(-1, dp(210)))
            curvesReset = { editor.reset(); drawing.setAdjust(AdjustParams(kind)) }
            adjustMain = null
        }
    }
    // Title chip at the top: ‹ goes back to the tools; the name opens Layer / Pencil.
    val title = column().apply { gravity = Gravity.CENTER_HORIZONTAL; isClickable = false }
    val chip = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = galleryShape(0xe6161a20.toInt(), 20, 0xff2c333d.toInt())
        elevation = dp(8).toFloat()
        setPadding(dp(4), 0, dp(14), 0)
    }
    val options = column().apply {
        visibility = View.GONE
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = galleryShape(0xf0161a20.toInt(), 18, 0xff2c333d.toInt())
        elevation = dp(8).toFloat()
        isClickable = true
    }
    val back = galleryButton("‹") {
        drawing.cancelAdjust()
        status.text = "Adjustments · choose a tool"
    }.apply { textSize = 22f; contentDescription = "Back to adjustments" }
    chip.addView(back, LinearLayout.LayoutParams(dp(40), dp(40)))
    val name = label("").apply { textSize = 15f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
    chip.addView(name)
    var pencilOn = kind == AdjustKind.CLONE
    fun showName() {
        name.text = kind.label + (if (kind == AdjustKind.LIQUIFY || kind == AdjustKind.CLONE) "" else
            if (pencilOn) " · Pencil" else "") + if (kind == AdjustKind.LIQUIFY) "" else "  ⌄"
    }
    showName()
    if (kind != AdjustKind.LIQUIFY) chip.setOnClickListener {
        options.visibility = if (options.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }
    title.addView(chip, LinearLayout.LayoutParams(-2, dp(42)))
    title.addView(options, LinearLayout.LayoutParams(dp(260), -2).apply { topMargin = dp(6) })
    if (kind != AdjustKind.LIQUIFY) {
        // Layer: the whole layer. Pencil: paint where the adjustment applies.
        val modeRow = row()
        val pencilRow = row().apply { visibility = View.GONE }
        val brushTitle = label("Pencil size · 35%").apply { textSize = 12f; visibility = View.GONE }
        val brush = SeekBar(this).apply {
            max = 100
            progress = 35
            visibility = View.GONE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) = Unit
                override fun onProgressChanged(b: SeekBar, value: Int, fromUser: Boolean) {
                    brushTitle.text = (if (kind == AdjustKind.CLONE) "Brush size · " else "Pencil size · ") + "$value%"
                    drawing.setPencilSize(value.toFloat())
                }
            })
        }
        drawing.setPencilSize(35f)
        lateinit var layerButton: Button
        lateinit var pencilButton: Button
        fun pick(pencil: Boolean) {
            pencilOn = pencil
            drawing.setAdjustPencil(pencil)
            layerButton.alpha = if (pencil) .55f else 1f
            pencilButton.alpha = if (pencil) 1f else .55f
            val shown = if (pencil) View.VISIBLE else View.GONE
            pencilRow.visibility = shown; brushTitle.visibility = shown; brush.visibility = shown
            status.text = if (pencil) "${kind.label} · Pencil: paint where it applies" else "${kind.label} · whole layer"
            showName()
            adjustActionsShown(pencil || touchTool(kind))
        }
        layerButton = button(modeRow, "Layer") { pick(false) }
        pencilButton = button(modeRow, "Pencil") { pick(true) }.also { it.alpha = .55f }
        button(pencilRow, "Clear painting") { drawing.clearPencil() }
        if (kind == AdjustKind.CLONE) {
            // Clone is always painted: no Layer/Pencil choice; its brush size sits in the panel.
            brushTitle.text = "Brush size · 35%"
            pencilRow.visibility = View.VISIBLE; brushTitle.visibility = View.VISIBLE; brush.visibility = View.VISIBLE
            panel.addView(brushTitle, 0)
            panel.addView(brush, 1, LinearLayout.LayoutParams(-1, dp(36)))
            panel.addView(pencilRow, 2)
            drawing.cloneNewSource = { x, y ->
                status.text = "Applying the clone, then the new source…"
                applyAdjust {
                    if (adjustDock != null) {
                        chooseAdjust(AdjustKind.CLONE)
                        drawing.setCloneSource(x, y)
                    }
                }
            }
        } else {
            options.addView(modeRow)
            options.addView(brushTitle)
            options.addView(brush, LinearLayout.LayoutParams(-1, dp(36)))
            options.addView(pencilRow)
        }
    }

    // Actions: a slim bar. Tools that use the canvas (and Pencil mode) keep it shown; for sliders,
    // tap the canvas to show or hide it. Tapping the Adjustments button again also applies.
    val actions = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = galleryShape(0xf0161a20.toInt(), 22, 0xff2c333d.toInt())
        elevation = dp(8).toFloat()
        setPadding(dp(4), 0, dp(4), 0)
        isClickable = true
    }
    fun action(caption: String, color: Int = 0xffededed.toInt(), click: () -> Unit) =
        galleryButton(caption) { click() }.also {
            it.textSize = 14f
            it.setPadding(dp(10), 0, dp(10), 0)
            it.setTextColor(color)
            actions.addView(it, LinearLayout.LayoutParams(-2, dp(42)))
        }
    action("Reset") {
        sliders.forEach { (bar, min) -> bar.progress = -min }
        curvesReset?.invoke()
    }
    var before = false
    lateinit var compare: Button
    compare = action("Before") {
        before = !before
        drawing.compareAdjust(before)
        compare.text = if (before) "After" else "Before"
    }
    action("Cancel") {
        drawing.cancelAdjust()
        status.text = "${kind.label} cancelled"
    }
    action("Apply", 0xff54c7eb.toInt()) { applyAdjust() }
    val bottom = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
    bottom.addView(actions, LinearLayout.LayoutParams(-2, dp(44)).apply { bottomMargin = dp(8) })
    bottom.addView(panel, LinearLayout.LayoutParams(-1, -2))
    adjustActionsView = actions
    adjustActionsShown(touchTool(kind) || pencilOn)
    drawing.adjustTap = {
        if (!touchTool(kind) && !pencilOn) adjustActionsShown(actions.visibility != View.VISIBLE)
        options.visibility = View.GONE
    }
    status.text = when (kind) {
        AdjustKind.CURVES -> "Touch the curve to add a point · drag a point out to remove it · hold the canvas to compare"
        AdjustKind.MOTION -> "Drag across the canvas: the direction sets the angle, the length the amount · hold to compare"
        AdjustKind.PERSPECTIVE -> "Tap the canvas to place the focal point · slide to change the amount · hold to compare"
        AdjustKind.GRADIENT -> "Tap the bar to add a stop · drag a stop down to remove it · hold the canvas to compare"
        AdjustKind.CHROMATIC -> "Perspective: tap the canvas to place the focal point · slide to change the amount · hold to compare"
        AdjustKind.LIQUIFY -> "Paint on the canvas with the pen or a finger · two fingers move the canvas · Reset undoes the warp"
        AdjustKind.CLONE -> "Tap (or hold) to set the source, then paint elsewhere to copy it · hold again for a new source"
        AdjustKind.FILL -> "Drag on the canvas from where the color starts to where it ends · hold to compare"
        else -> "Slide across the canvas to change the amount · tap it for Apply / Cancel · hold to compare"
    }
    editorWorkspace.addView(title, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
        topMargin = dp(8)
    })
    adjustTitle = title
    // Tablets: a floating card in the middle, not a bar across the whole screen.
    editorWorkspace.addView(bottom, FrameLayout.LayoutParams(panelWidth(), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(10)
    })
    panel.post { if (panel.childCount == 0) panel.visibility = View.GONE }
    adjustControls = bottom
}

/** Tools whose work happens by touching the canvas: their actions stay on screen. */
internal fun touchTool(kind: AdjustKind) = kind == AdjustKind.LIQUIFY || kind == AdjustKind.CLONE ||
    kind == AdjustKind.FILL || kind == AdjustKind.MOTION || kind == AdjustKind.PERSPECTIVE || kind == AdjustKind.CHROMATIC

internal fun MainActivity.adjustActionsShown(shown: Boolean) {
    adjustActionsView?.visibility = if (shown) View.VISIBLE else View.INVISIBLE
}


