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

internal fun MainActivity.closeBrushLibrary() {
    brushOverlay?.let { editorWorkspace.removeView(it) }
    brushOverlay = null
}

internal fun MainActivity.selectBrushTip() {
    if (brushOverlay != null) { closeBrushLibrary(); return }
    closeLayersPanel()
    colorPanel?.close()
    val sets = BrushTip.library
    val setOrder = BrushSet.entries.filter { it == BrushSet.CLASSIC || sets.containsKey(it) }
    // Open on the set holding the selected brush (null = My Brushes).
    val tool = brushTool
    val (toolTip, toolNamed) = brushOf(tool)
    var shown: BrushSet? = when {
        toolNamed != null && customBrushes.contains(toolNamed) -> null
        toolTip.def != null -> toolTip.set
        else -> BrushSet.CLASSIC
    }
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(0x33000000)
        setOnClickListener { closeBrushLibrary() }
    }
    val card = column().apply {
        background = galleryShape(0xf2181c22.toInt(), 20, 0xff2f3743.toInt())
        elevation = dp(16).toFloat()
        isClickable = true
        setPadding(dp(10), dp(8), dp(10), dp(10))
    }
    val header = row()
    header.addView(label(if (tool == BrushTool.PAINT) "Brush Library" else "Brush Library · ${tool.title}").apply {
        textSize = 16f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    header.addView(galleryButton("Files") { closeBrushLibrary(); showBrushFiles() }.apply {
        textSize = 12f; setPadding(dp(10), 0, dp(10), 0)
    }, LinearLayout.LayoutParams(-2, dp(34)))
    header.addView(galleryButton("+") { closeBrushLibrary(); showBrushStudio() }.apply {
        textSize = 20f; setTextColor(0xff3d9bff.toInt()); setPadding(0, 0, 0, 0)
        contentDescription = "New brush (Brush Studio)"
    }, LinearLayout.LayoutParams(dp(40), dp(34)))
    card.addView(header)
    val columns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val setList = column()
    val brushList = column()
    columns.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(setList) },
        LinearLayout.LayoutParams(0, -1, .36f))
    columns.addView(View(this).apply { setBackgroundColor(0xff2a313b.toInt()) }, LinearLayout.LayoutParams(dp(1), -1).apply {
        leftMargin = dp(6); rightMargin = dp(6)
    })
    columns.addView(ScrollView(this).apply { addView(brushList) }, LinearLayout.LayoutParams(0, -1, .64f))
    card.addView(columns, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })

    lateinit var fillSets: () -> Unit
    fun fillBrushes() {
        brushList.removeAllViews()
        val entries: List<Pair<BrushTip, NamedBrush?>> = when (val set = shown) {
            null -> customBrushes.map { it.base to it }
            BrushSet.CLASSIC -> BrushTip.choices.map { it to null }
            else -> sets[set].orEmpty().map { it to null }
        }
        for ((tip, named) in entries) {
            val chosen = tip == toolTip && named == toolNamed
            val item = column().apply {
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = galleryShape(if (chosen) 0xff0a6fe0.toInt() else 0x00000000, 12,
                    if (chosen) 0xff3d9bff.toInt() else 0x00000000)
                setOnClickListener {
                    useBrush(tip, named)
                    closeBrushLibrary()
                }
                // Touch and hold: open this brush in Brush Studio (the Brush tool's brush).
                if (tool == BrushTool.PAINT) setOnLongClickListener {
                    useBrush(tip, named)
                    closeBrushLibrary()
                    showBrushStudio()
                    true
                }
                contentDescription = (named?.name ?: tip.label) + if (chosen) ", selected" else ""
            }
            item.addView(label(named?.name ?: tip.label).apply {
                textSize = 12f
                setTextColor(if (chosen) Color.WHITE else 0xffd5dbe3.toInt())
            })
            item.addView(ImageView(this).apply {
                setImageBitmap(brushPreview(tip, named?.recipe ?: BrushRecipe.BASE))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(-1, dp(40)))
            brushList.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
        }
    }
    fillSets = {
        setList.removeAllViews()
        val rows = setOrder.map { it.label to it } + (if (customBrushes.isNotEmpty()) listOf("My Brushes" to null) else emptyList())
        for ((name, set) in rows) {
            val active = set == shown
            val first = when (set) { null -> customBrushes.firstOrNull()?.base; BrushSet.CLASSIC -> BrushTip.INK; else -> sets[set]?.first() }
            val item = row().apply {
                setPadding(dp(6), dp(8), dp(4), dp(8))
                gravity = Gravity.CENTER_VERTICAL
                background = if (active) galleryShape(0xff1d2b3d.toInt(), 10) else null
                setOnClickListener { shown = set; brushLibrarySet = set; fillSets(); fillBrushes() }
            }
            item.addView(ImageView(this).apply {
                first?.let { setImageBitmap(brushIcon(it)) }
                setColorFilter(if (active) 0xff3d9bff.toInt() else 0xffaab3bf.toInt())
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
            item.addView(label(name).apply {
                textSize = 13f
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (active) 0xff3d9bff.toInt() else 0xffd5dbe3.toInt())
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            setList.addView(item)
        }
    }
    fillSets()
    fillBrushes()
    val w = (editorWorkspace.width * .94f).toInt().coerceAtMost(dp(560))
    val h = (editorWorkspace.height * .72f).toInt().coerceAtLeast(dp(320))
    overlay.addView(card, FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.END).apply {
        topMargin = dp(8); rightMargin = dp(8)
    })
    editorWorkspace.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    brushOverlay = overlay
}

/** A small icon for a set: the stamp of its first brush. */
internal fun MainActivity.brushIcon(tip: BrushTip): Bitmap {
    val n = dp(26)
    val bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
    val def = tip.def
    if (def == null) canvas.drawCircle(n / 2f, n / 2f, n * .36f, paint)
    else canvas.drawBitmap(BrushStamps.stamp(def.shape), null, RectF(0f, 0f, n.toFloat(), n.toFloat()), paint)
    return bitmap
}

/** A short S-shaped stroke with rising then falling pressure, drawn with the brush. */
internal fun MainActivity.brushPreview(tip: BrushTip, recipe: BrushRecipe): Bitmap {
    val key = "${tip.id}:${recipe.grain}:${recipe.spacing}:${recipe.pressure}:${recipe.custom.hashCode()}"
    brushPreviews.get(key)?.let { return it }
    val w = dp(240); val h = dp(40)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val ink = StrokeInk()
    ink.bind(0xffe8ecf2.toInt(), false, tip, 1f, 0f, 0f, recipe)
    var last: Dot? = null
    for (i in 0..60) {
        val t = i / 60f
        val p = kotlin.math.sin(t * Math.PI).toFloat().coerceAtLeast(.05f)
        val x = dp(12) + t * (w - dp(24))
        val y = h / 2f + kotlin.math.sin(t * Math.PI * 2).toFloat() * h * .22f
        val radius = h * .28f * recipe.width(tip, p)
        val dot = Dot(x, y, radius, if (tip.hasGrain) recipe.grainForce(p) else p)
        val before = last
        if (before == null) ink.dab(canvas, tip, x, y, radius, dot.force)
        else paintSegment(canvas, ink, tip, 1f, 0f, 0f, before, dot, recipe)
        last = dot
    }
    brushPreviews.put(key, bitmap)
    return bitmap
}

internal fun MainActivity.showBrushFiles() {
    AlertDialog.Builder(this).setTitle("Brush files")
        .setItems(arrayOf("Import brush", "Export selected brush")) { _, index ->
            if (index == 0) pickBrushFile() else createBrushFile()
        }.setNegativeButton("Close", null).show()
}

internal fun MainActivity.pickBrushFile() {
    if (customBrushes.size >= MAX_CUSTOM_BRUSHES) {
        status.text = "Brush library is full. Delete a copy before importing."
        return
    }
    drawing.completeCurrentStroke()
    markBusy(true)
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }
    if (runCatching { startActivityForResult(intent, PICK_BRUSH_FILE) }.isFailure) {
        markBusy(false)
        status.text = "Could not open the file picker"
    }
}

internal fun MainActivity.createBrushFile() {
    drawing.completeCurrentStroke()
    val chosen = customBrush ?: NamedBrush(brushTip.label, brushTip, BrushRecipe.BASE)
    pendingBrushFile = BrushFile.encode(chosen)
    markBusy(true)
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_TITLE, BrushFile.suggestedName(chosen))
    }
    if (runCatching { startActivityForResult(intent, CREATE_BRUSH_FILE) }.isFailure) {
        pendingBrushFile = null
        markBusy(false)
        status.text = "Could not open the file picker"
    }
}

internal fun MainActivity.onBrushFileResult(request: Int, result: Int, uri: Uri?) {
    val bytes = pendingBrushFile
    pendingBrushFile = null
    if (result != android.app.Activity.RESULT_OK || uri == null) {
        markBusy(false)
        return
    }
    markBusy(true)
    if (request == CREATE_BRUSH_FILE) {
        io.execute {
            val written = runCatching {
                val payload = checkNotNull(bytes)
                checkNotNull(contentResolver.openOutputStream(uri, "w")).use { out ->
                    out.write(payload)
                }
            }.isSuccess
            runOnUiThread {
                if (!isDestroyed) {
                    markBusy(false)
                    val message = if (written) "Brush file exported" else "Could not export brush"
                    status.text = message
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        return
    }
    io.execute {
        val brush = runCatching {
            checkNotNull(contentResolver.openInputStream(uri)).buffered().use(BrushFile::read)
        }.getOrNull()
        runOnUiThread {
            if (!isDestroyed) {
                markBusy(false)
                if (brush == null) {
                    status.text = "Not a valid Creatiq .creatiqbrush file"
                } else if (customBrushes.size >= MAX_CUSTOM_BRUSHES) {
                    status.text = "Brush library is full"
                } else {
                    val local = BrushFile.avoidCollision(brush, customBrushes)
                    saveCatalog(customBrushes + local)
                    useBrush(local.base, local)
                    status.text = "Imported: " + local.name
                    Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

/** Paint, Smudge and Erase share one brush library; each keeps its own brush. */
internal enum class BrushTool(val title: String) { PAINT("Brush"), ERASE("Eraser"), SMUDGE("Smudge") }

internal val MainActivity.brushTool get() = when {
    drawing.smudging -> BrushTool.SMUDGE
    drawing.erasing -> BrushTool.ERASE
    else -> BrushTool.PAINT
}

internal fun MainActivity.brushOf(tool: BrushTool): Pair<BrushTip, NamedBrush?> = when (tool) {
    BrushTool.PAINT -> brushTip to customBrush
    BrushTool.ERASE -> eraserTip to eraserBrush
    BrushTool.SMUDGE -> smudgeTip to smudgeBrush
}

/** Switch between Brush, Eraser and Smudge; each comes back with the brush it had. */
internal fun MainActivity.switchBrushTool(tool: BrushTool) {
    drawing.setSmudge(tool == BrushTool.SMUDGE)
    drawing.setTool(tool == BrushTool.ERASE, activeInk.argb)
    val (tip, named) = brushOf(tool)
    drawing.setBrushTip(tip, named?.recipe ?: BrushRecipe.BASE)
    val name = named?.name ?: tip.label
    status.text = when (tool) {
        BrushTool.PAINT -> "Brush · $name"
        BrushTool.ERASE -> "Eraser · $name · tap again to choose its brush"
        BrushTool.SMUDGE -> "Smudge · $name · opacity sets the strength · tap again to choose its brush"
    }
    refreshButtons()
}

/** A brush picked in the library goes to the tool in use. */
internal fun MainActivity.useBrush(tip: BrushTip, named: NamedBrush?) {
    val tool = brushTool
    val prefs = getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
    when (tool) {
        BrushTool.PAINT -> {
            brushTip = tip; customBrush = named
            prefs.putInt("brushTip", tip.id).putString("selectedBrushName", named?.name)
        }
        BrushTool.ERASE -> {
            eraserTip = tip; eraserBrush = named
            prefs.putInt("eraserTip", tip.id).putString("eraserTipName", named?.name)
        }
        BrushTool.SMUDGE -> {
            smudgeTip = tip; smudgeBrush = named
            prefs.putInt("smudgeTip", tip.id).putString("smudgeTipName", named?.name)
        }
    }
    prefs.apply()
    drawing.setBrushTip(tip, named?.recipe ?: BrushRecipe.BASE)
    status.text = if (tool == BrushTool.PAINT) brushLabel else "${tool.title} · ${named?.name ?: tip.label}"
    refreshButtons()
}

/** Edit how S Pen pressure maps to brush pressure, with a pad to test it live. */
internal fun MainActivity.showPressureCurve() {
    drawing.completeCurrentStroke()
    val body = column().apply { setPadding(dp(18), dp(6), dp(18), dp(4)) }
    val scroll = ScrollView(this).apply { addView(body) }
    var curve = drawing.pressureCurve
    val pad = BrushTrial(this, brushTip, toolSettings, activeInk.argb, customBrush?.recipe ?: BrushRecipe.BASE)
    pad.curve = curve
    val editor = PressureCurveEditor(this, curve) { next ->
        curve = next
        pad.curve = next
    }
    pad.pressureSeen = { p -> editor.marker = p }
    body.addView(label("Drag the points. Light pressure is on the left, hard on the right."))
    body.addView(editor, LinearLayout.LayoutParams(-1, -2))
    val presets = row()
    fun preset(name: String, value: PressureCurve) = button(presets, name) {
        curve = value
        editor.curve = value
        pad.curve = value
    }
    preset("Soft", PressureCurve.SOFT)
    preset("Default", PressureCurve.LINEAR)
    preset("Firm", PressureCurve.FIRM)
    body.addView(presets)
    body.addView(label("Test with the S Pen:"))
    body.addView(pad, LinearLayout.LayoutParams(-1, dp(112)))
    val clearRow = row()
    button(clearRow, "Clear test") { pad.clear() }
    body.addView(clearRow)
    val dialog = AlertDialog.Builder(this)
        .setTitle("Pressure curve")
        .setView(scroll)
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Reset", null)
        .setPositiveButton("Done") { _, _ ->
            drawing.pressureCurve = curve
            getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
                .putString("pressureCurve", curve.encode()).apply()
            status.text = if (curve.isLinear) "Pressure curve: default" else "Pressure curve: custom"
        }.show()
    // Back to the original pen response; the dialog stays open so it can be tried before Done.
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        curve = PressureCurve.LINEAR
        editor.curve = curve
        pad.curve = curve
    }
}

internal fun MainActivity.showBrushStudio() {
    drawing.completeCurrentStroke()
    if (brushTip.def != null) { showLibraryStudio(brushTip, customBrush); return }
    val base = brushTip
    val source = customBrush
    val start = source?.recipe ?: BrushRecipe.BASE
    val section = column().apply {
        setPadding(dp(18), dp(7), dp(18), dp(8))
        isFocusableInTouchMode = true
    }
    val scroll = ScrollView(this).apply { addView(section) }
    section.addView(label("Base: $brushLabel · Draw below to test"))
    val preview = BrushTrial(this, base, toolSettings,
        activeInk.argb, start)
    section.addView(preview, LinearLayout.LayoutParams(-1, dp(112)))
    val clearRow = row()
    button(clearRow, "Clear preview") { preview.clear() }
    section.addView(clearRow)
    fun adjustment(title: String, min: Int, max: Int, initial: Int, step: Int = 1):
        Pair<TextView, SeekBar> {
        val label = label("$title · ${initial}%")
        section.addView(label)
        val slider = SeekBar(this).apply {
            this.max = (max - min) / step
            progress = ((initial - min) / step).coerceIn(0, this.max)
            contentDescription = title
        }
        section.addView(slider)
        return label to slider
    }
    val grain = adjustment(if (base.hasGrain) "Grain coverage" else "Grain · smooth tip", 25, 175, start.grain, 5)
    grain.second.isEnabled = base.hasGrain
    val spacing = adjustment("Stamp spacing", 50, 160, start.spacing)
    val pressure = adjustment("Pressure response", 0, 150, start.pressure)
    val name = EditText(this).apply {
        hint = "New brush name"
        contentDescription = "New brush name"
        setSingleLine(true)
        filters = arrayOf(InputFilter.LengthFilter(MAX_BRUSH_NAME))
        setText((brushLabel.take(MAX_BRUSH_NAME - 5) + " Copy").trim())
    }
    section.addView(name)
    fun currentRecipe(): BrushRecipe = BrushRecipe(25 + grain.second.progress * 5,
        50 + spacing.second.progress, pressure.second.progress)
    fun updatePreview() {
        val recipe = currentRecipe()
        if (base.hasGrain) grain.first.text = "Grain coverage · ${recipe.grain}%"
        else grain.first.text = "Smooth Ink has no grain"
        spacing.first.text = "Stamp spacing · ${recipe.spacing}%"
        pressure.first.text = "Pressure response · ${recipe.pressure}%"
        preview.recipe = recipe
    }
    val listener = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = updatePreview()
        override fun onStartTrackingTouch(bar: SeekBar?) = Unit
        override fun onStopTrackingTouch(bar: SeekBar?) = Unit
    }
    listOf(grain.second, spacing.second, pressure.second).forEach { it.setOnSeekBarChangeListener(listener) }
    updatePreview()
    val builder = AlertDialog.Builder(this).setTitle("Brush Studio").setView(scroll)
        .setPositiveButton("Save copy", null).setNegativeButton("Cancel", null)
    if (source != null) builder.setNeutralButton("Delete copy", null)
    val dialog = builder.create()
    dialog.show()
    section.requestFocus()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val cleaned = name.text.toString().trim()
        when {
            !validBrushName(cleaned) -> name.error = "Enter a name up to $MAX_BRUSH_NAME characters"
            customBrushes.any { it.name.equals(cleaned, ignoreCase = true) } ||
                BrushTip.choices.any { it.label.equals(cleaned, ignoreCase = true) } ->
                name.error = "This brush name is already in use"
            customBrushes.size >= MAX_CUSTOM_BRUSHES -> name.error = "Brush library is full. Delete a copy first."
            else -> {
                val brush = NamedBrush(cleaned, base, currentRecipe())
                saveCatalog(customBrushes + brush)
                useBrush(base, brush)
                dialog.dismiss()
            }
        }
    }
    if (source != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        AlertDialog.Builder(this).setTitle("Delete ${source.name}?")
            .setMessage("Existing drawings keep their brush appearance.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                saveCatalog(customBrushes.filterNot { it == source })
                useBrush(source.base, null)
                dialog.dismiss()
            }.show()
    }
}

/** Brush Studio for library brushes: every setting of the brush, with a live test pad. */
internal fun MainActivity.showLibraryStudio(base: BrushTip, source: NamedBrush?) {
    val original = checkNotNull(base.def)
    var def = source?.recipe?.custom ?: original
    val section = column().apply {
        setPadding(dp(16), dp(6), dp(16), dp(8))
        isFocusableInTouchMode = true
    }
    val scroll = ScrollView(this).apply { addView(section) }
    section.addView(label("Based on ${base.label} · draw below to test").apply { textSize = 12f })
    val preview = BrushTrial(this, base, toolSettings, activeInk.argb, BrushRecipe(custom = def))
    section.addView(preview, LinearLayout.LayoutParams(-1, dp(120)))
    val clearRow = row()
    button(clearRow, "Clear test") { preview.clear() }
    section.addView(clearRow)
    val refreshers = ArrayList<() -> Unit>()
    fun changed(next: LibraryBrush) {
        if (!next.valid()) return
        def = next
        preview.recipe = BrushRecipe(custom = def)
        preview.clear()
        refreshers.forEach { it() }
    }
    fun heading(text: String) = section.addView(label(text).apply {
        textSize = 13f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(0xff7fb8ff.toInt())
        setPadding(0, dp(12), 0, dp(2))
    })
    /** A row of choices; [icon] draws a picture for each, otherwise its name is shown. */
    fun <T> chips(options: List<T>, name: (T) -> String, current: () -> T, icon: ((T) -> Bitmap)? = null,
                  pick: (T) -> Unit) {
        val strip = row()
        val views = options.map { option ->
            val view: View = if (icon != null) ImageView(this).apply {
                setImageBitmap(icon(option))
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
            } else label(name(option)).apply { textSize = 12f; setPadding(dp(10), dp(6), dp(10), dp(6)) }
            view.contentDescription = name(option)
            view.setOnClickListener { pick(option) }
            strip.addView(view, LinearLayout.LayoutParams(if (icon != null) dp(46) else -2, dp(if (icon != null) 46 else 34))
                .apply { rightMargin = dp(4) })
            option to view
        }
        fun refresh() {
            val now = current()
            for ((option, view) in views) view.background = galleryShape(
                if (option == now) 0xff0a6fe0.toInt() else 0xff232a33.toInt(), 10,
                if (option == now) 0xff3d9bff.toInt() else 0xff39424f.toInt())
        }
        refreshers += ::refresh
        refresh()
        section.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }, LinearLayout.LayoutParams(-1, -2))
    }
    /** A slider from [min] to [max] (in steps of [step]); [show] formats the value. */
    fun slider(title: String, min: Float, max: Float, step: Float, get: (LibraryBrush) -> Float,
               show: (Float) -> String, set: (LibraryBrush, Float) -> LibraryBrush) {
        val text = label("")
        section.addView(text)
        val steps = ((max - min) / step).roundToInt()
        val bar = SeekBar(this).apply { this.max = steps; contentDescription = title }
        var syncing = false
        fun refresh() {
            val v = get(def)
            text.text = "$title · ${show(v)}"
            syncing = true
            bar.progress = ((v - min) / step).roundToInt().coerceIn(0, steps)
            syncing = false
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, progress: Int, fromUser: Boolean) {
                if (syncing || !fromUser) return
                val v = (min + progress * step).coerceIn(min, max)
                text.text = "$title · ${show(v)}"
            }
            override fun onStartTrackingTouch(b: SeekBar?) = Unit
            override fun onStopTrackingTouch(b: SeekBar?) {
                changed(set(def, (min + bar.progress * step).coerceIn(min, max)))
            }
        })
        refreshers += ::refresh
        refresh()
        section.addView(bar)
    }
    fun pct(v: Float) = "${(v * 100).roundToInt()}%"

    heading("Shape")
    chips(StampShape.entries, { it.name.lowercase().replaceFirstChar(Char::titlecase) }, { def.shape },
        icon = { BrushStamps.stamp(it) }) { changed(def.copy(shape = it)) }
    slider("Roundness", .1f, 1f, .01f, { it.roundness }, ::pct) { d, v -> d.copy(roundness = v) }
    heading("Stroke")
    slider("Spacing", .02f, 2f, .01f, { it.spacing }, ::pct) { d, v -> d.copy(spacing = v) }
    slider("Scatter", 0f, 3f, .05f, { it.scatter }, ::pct) { d, v -> d.copy(scatter = v) }
    slider("Size jitter", 0f, 1f, .01f, { it.sizeJitter }, ::pct) { d, v -> d.copy(sizeJitter = v) }
    slider("Flow", .01f, 1f, .01f, { it.flow }, ::pct) { d, v -> d.copy(flow = v) }
    heading("Angle")
    chips(StampAngle.entries, { when (it) {
        StampAngle.NONE -> "Fixed"; StampAngle.FOLLOW -> "Follow stroke"
        StampAngle.FIXED_45 -> "45°"; StampAngle.RANDOM -> "Random" } }, { def.angle }) { changed(def.copy(angle = it)) }
    slider("Angle offset", -180f, 180f, 1f, { it.angleOffset }, { "${it.roundToInt()}°" }) { d, v -> d.copy(angleOffset = v) }
    heading("Pressure")
    slider("Size at light pressure", 0f, 1f, .01f, { it.minSize }, ::pct) { d, v -> d.copy(minSize = v) }
    slider("Size response", .25f, 4f, .05f, { it.pressureGamma },
        { v -> String.format(Locale.US, "%.2f", v) + when { v < .95f -> " (fast)"; v > 1.05f -> " (slow)"; else -> " (linear)" } }) { d, v -> d.copy(pressureGamma = v) }
    slider("Pressure → flow", 0f, 1f, .01f, { it.pressureFlow }, ::pct) { d, v -> d.copy(pressureFlow = v) }
    heading("Grain")
    chips(GrainKind.entries, { it.name.lowercase().replaceFirstChar(Char::titlecase) }, { def.grain }) { changed(def.copy(grain = it)) }
    slider("Grain scale", .25f, 4f, .05f, { it.grainScale }, ::pct) { d, v -> d.copy(grainScale = v) }

    heading("Name")
    val name = EditText(this).apply {
        hint = "Brush name"
        contentDescription = "Brush name"
        setSingleLine(true)
        filters = arrayOf(InputFilter.LengthFilter(MAX_BRUSH_NAME))
        setText(source?.name ?: run {
            val stem = base.label.take(MAX_BRUSH_NAME - 8)
            (1..99).map { if (it == 1) "$stem Custom" else "$stem Custom $it" }
                .first { n -> customBrushes.none { it.name.equals(n, ignoreCase = true) } }
        })
    }
    section.addView(name)
    section.addView(label(if (source != null) "Keep the name to update this brush, or change it to save a new one. Drawings keep how their strokes looked."
        else "Saved brushes are in My Brushes.").apply { textSize = 11f; setTextColor(0xff8c96a3.toInt()) })

    val builder = AlertDialog.Builder(this).setTitle("Brush Studio").setView(scroll)
        .setPositiveButton("Save", null).setNegativeButton("Cancel", null)
        .setNeutralButton(if (source != null) "Delete" else "Reset", null)
    val dialog = builder.create()
    dialog.show()
    section.requestFocus()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val cleaned = name.text.toString().trim()
        val updating = source != null && source.name.equals(cleaned, ignoreCase = true)
        when {
            !validBrushName(cleaned) -> name.error = "Enter a name up to $MAX_BRUSH_NAME characters"
            !updating && customBrushes.any { it.name.equals(cleaned, ignoreCase = true) } ->
                name.error = "This brush name is already in use"
            !updating && customBrushes.size >= MAX_CUSTOM_BRUSHES -> name.error = "My Brushes is full. Delete one first."
            else -> {
                val brush = NamedBrush(cleaned, base, BrushRecipe(custom = def))
                saveCatalog(if (updating) customBrushes.map { if (it == source) brush else it } else customBrushes + brush)
                brushLibrarySet = null
                useBrush(base, brush)
                status.text = (if (updating) "Updated: " else "Saved to My Brushes: ") + brush.name
                dialog.dismiss()
            }
        }
    }
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        if (source == null) { changed(original); return@setOnClickListener }
        AlertDialog.Builder(this).setTitle("Delete ${source.name}?")
            .setMessage("Drawings keep how their strokes looked.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                saveCatalog(customBrushes.filterNot { it == source })
                useBrush(source.base, null)
                dialog.dismiss()
            }.show()
    }
}

internal fun MainActivity.saveCatalog(brushes: List<NamedBrush>) {
    customBrushes = brushes
    getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
        .putString("brushCatalog", BrushCatalog.encode(brushes)).apply()
}

internal fun MainActivity.showBrushSettings() {
    drawing.completeCurrentStroke()
    val body = column().apply { setPadding(dp(18), dp(8), dp(18), dp(4)) }
    fun slider(title: String, unit: String, upper: Int, initial: Int): SeekBar {
        val value = label("$title: $initial$unit")
        body.addView(value)
        return SeekBar(this).apply {
            max = upper - 1
            progress = initial - 1
            contentDescription = title
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    value.text = "$title: ${progress + 1}$unit"
                }
            })
            body.addView(this, LinearLayout.LayoutParams(-1, dp(46)))
        }
    }
    val brush = slider("Brush size", " px", 200, toolSettings.diameter)
    val opacity = slider("Brush opacity", "%", 100, toolSettings.opacity)
    val eraser = slider("Eraser size", " px", 320, toolSettings.eraserDiameter)
    // StreamLine 0..100 (the slider shows 1..101, so it is shifted by one).
    val streamlineValue = label("StreamLine: ${drawing.streamline}%")
    body.addView(streamlineValue)
    val streamline = SeekBar(this).apply {
        max = 100
        progress = drawing.streamline
        contentDescription = "StreamLine, stroke stabilization"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                streamlineValue.text = "StreamLine: $progress%" + if (progress == 0) " (off)" else ""
            }
        })
    }
    body.addView(streamline, LinearLayout.LayoutParams(-1, dp(46)))
    val curveRow = row()
    button(curveRow, "Pressure curve…" + if (drawing.pressureCurve.isLinear) "" else " (custom)") {
        showPressureCurve()
    }
    body.addView(curveRow)
    val dialog = AlertDialog.Builder(this)
        .setTitle("Brush & eraser")
        .setView(body)
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Reset", null)
        .setPositiveButton("Done") { _, _ ->
            toolSettings = BrushSettings(brush.progress + 1, opacity.progress + 1, eraser.progress + 1)
            drawing.setBrushSettings(toolSettings)
            drawing.streamline = streamline.progress
            getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
                .putInt("streamline", drawing.streamline)
                .putInt("brushPx", toolSettings.diameter)
                .putInt("brushOpacity", toolSettings.opacity)
                .putInt("eraserPx", toolSettings.eraserDiameter).apply()
            refreshButtons()
            status.text = (if (drawing.erasing) "Eraser · ${toolSettings.eraserDiameter} px"
                else "Brush · ${toolSettings.diameter} px · ${toolSettings.opacity}%") +
                if (drawing.streamline > 0) " · StreamLine ${drawing.streamline}%" else ""
        }.show()
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        val defaults = BrushSettings()
        brush.progress = defaults.diameter - 1
        opacity.progress = defaults.opacity - 1
        eraser.progress = defaults.eraserDiameter - 1
        streamline.progress = 0
    }
}

