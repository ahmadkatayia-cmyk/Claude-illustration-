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

internal fun MainActivity.showGallery(requestedPage: Int, keepSelection: Boolean = false) {
    if (busy) return
    if (!keepSelection) setGallerySelection(false)
    drawing.completeCurrentStroke()
    if (fullScreen) setFullScreen(false)
    endTimelapse()
    inGallery = true
    editor.visibility = View.INVISIBLE
    gallery.visibility = View.VISIBLE
    galleryStatus.text = "Loading sketches…"
    markBusy(true)
    io.execute {
        val result = runCatching {
            val migration = runCatching { store.migrateLegacy() }
            val ids = store.list()
            val index = requestedPage.coerceIn(0, ((ids.size - 1).coerceAtLeast(0)) / PAGE_SIZE)
            val cards = ids.drop(index * PAGE_SIZE).take(PAGE_SIZE).map { id ->
                val size = runCatching { store.dimensions(id) }.getOrNull()
                val edited = runCatching { store.modified(id) }.getOrDefault(0L)
                val ago = if (edited > 0) " · " + android.text.format.DateUtils.getRelativeTimeSpanString(edited,
                    System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS) else ""
                val subtitle = size?.let { "${it.first} × ${it.second} px$ago" } ?: "Unreadable project"
                val cached = store.preview(id)
                val bitmap = (if (cached.lastModified() >= store.modified(id) && cached.isFile)
                    BitmapFactory.decodeFile(cached.absolutePath) else null)
                    // Previews from before the bigger cards are redrawn once, sharper.
                    ?.takeIf { maxOf(it.width, it.height) >= PREVIEW_SIDE * 3 / 4 ||
                        size == null || maxOf(size.first, size.second) <= maxOf(it.width, it.height) }
                val thumbnail = bitmap ?: runCatching {
                    val sketch = store.load(id)
                    renderPreview(sketch).also { preview ->
                        runCatching { store.savePreview(id) { out -> check(preview.compress(Bitmap.CompressFormat.PNG, 100, out)) } }
                    }
                }.getOrNull()
                Card(id, runCatching { store.title(id) }.getOrDefault("Untitled Artwork"), subtitle, thumbnail)
            }
            GalleryPage(index, ids.size, migration.isFailure, cards)
        }
        runOnUiThread {
            if (!isDestroyed) {
                val data = result.getOrNull()
                page = data?.page ?: 0
                hasNext = data != null && (page + 1) * PAGE_SIZE < data.count
                galleryStatus.text = when {
                    data == null -> "Could not read Gallery"
                    data.warning -> "Could not import the 0.2 sketch. Original kept."
                    data.count == 0 -> "No artworks yet · tap + to start a new canvas"
                    else -> ""
                }
                showCards(data?.cards.orEmpty())
                markBusy(false)
                val waiting = queuedImport
                queuedImport = null
                val waitingPhoto = queuedPhoto
                queuedPhoto = null
                if (waiting != null) importProject(waiting)
                else if (waitingPhoto != null) importPhoto(waitingPhoto)
            }
        }
    }
}

internal fun MainActivity.showCards(cards: List<Card>) {
    grid.adapter = object : BaseAdapter() {
        override fun getCount() = cards.size
        override fun getItem(position: Int) = cards[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val card = getItem(position)
            val marked = selectedCards.containsKey(card.id)
            // Every card has the same 4:3 frame filling its column; the artwork sits inside it whole.
            return column().apply {
                setPadding(0, 0, 0, dp(2))
                val thumbnail = object : FrameLayout(this@showCards) {
                    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                        val w = MeasureSpec.getSize(widthSpec)
                        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(w * 3 / 4, MeasureSpec.EXACTLY))
                    }
                }.apply {
                    clipToOutline = true
                    elevation = dp(3).toFloat()
                    background = galleryShape(0xff2c2c2c.toInt(), 14)
                    addView(ImageView(this@showCards).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        setImageBitmap(card.bitmap)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(-1, -1))
                    foreground = gallerySurface(Color.TRANSPARENT, 14,
                        if (marked) 0xff54c7eb.toInt() else Color.TRANSPARENT, if (marked) 3 else 0)
                    if (selectingCards) addView(label(if (marked) "✓" else "").apply {
                        gravity = Gravity.CENTER
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.BLACK)
                        background = galleryShape(if (marked) 0xff54c7eb.toInt() else 0xaa1c1c1c.toInt(),
                            14, if (marked) 0xff54c7eb.toInt() else 0xffd0d0d0.toInt(), 2)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                        setMargins(dp(8), dp(8), dp(8), dp(8))
                    })
                    contentDescription = if (selectingCards) "${card.title}, ${if (marked) "selected" else "not selected"}"
                        else "Open ${card.title}"
                    setOnClickListener { galleryCardClick(card) }
                    setOnLongClickListener { selectFromLongPress(card); true }
                }
                addView(thumbnail, LinearLayout.LayoutParams(-1, -2))
                addView(label(card.title).apply {
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(0xffeeeeee.toInt())
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); leftMargin = dp(2) })
                addView(label(card.subtitle).apply {
                    textSize = 12f
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(0xff9a9a9a.toInt())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(2) })
            }
        }
    }
    grid.setOnItemClickListener { _, _, position, _ ->
        cards.getOrNull(position)?.let(::galleryCardClick)
    }
}

/** Touch and hold an artwork: start selecting, with it selected. */
internal fun MainActivity.selectFromLongPress(card: Card) {
    if (busy) return
    if (!selectingCards) setGallerySelection(true)
    if (!selectedCards.containsKey(card.id)) selectedCards[card.id] = card
    refreshButtons()
    (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
}

internal fun MainActivity.updateGalleryColumns(view: GridView) {
    val config = resources.configuration
    // About 150 dp per card: two columns on a phone, four to six on a tablet.
    val minCard = if (config.fontScale >= 1.3f) 190 else 150
    view.numColumns = ((config.screenWidthDp - 32 + 14) / (minCard + 14)).coerceIn(2, 6)
}

internal fun MainActivity.galleryShape(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT, width: Int = 1) =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != Color.TRANSPARENT && width > 0) setStroke(dp(width), stroke)
    }

internal fun MainActivity.gallerySurface(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT, width: Int = 1) =
    RippleDrawable(ColorStateList.valueOf(0x33ffffff), galleryShape(fill, radius, stroke, width),
        galleryShape(Color.WHITE, radius))

internal fun MainActivity.galleryPill() = row().apply {
    setPadding(dp(6), 0, dp(6), 0)
    background = galleryShape(0xff202020.toInt(), 26, 0xff555555.toInt())
}

internal fun MainActivity.galleryButton(caption: String, click: () -> Unit) = Button(this).apply {
    isAllCaps = false
    text = caption
    textSize = 15f
    minWidth = 0
    minHeight = 0
    setPadding(dp(12), 0, dp(12), 0)
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(0xff808080.toInt(), 0xffededed.toInt())))
    background = gallerySurface(Color.TRANSPARENT, 24)
    setOnClickListener { click() }
}

internal fun MainActivity.galleryAction(bar: LinearLayout, caption: String, click: () -> Unit) =
    galleryButton(caption, click).also { bar.addView(it, LinearLayout.LayoutParams(-2, dp(48))) }

/** A canvas preset: pixel size, and the print size it stands for (if any). */
internal class CanvasPreset(val name: String, val width: Int, val height: Int, val note: String? = null)

/** New canvas: a dark panel under the + button with presets and a custom size. */
internal fun MainActivity.chooseCanvasSize(anchor: View) {
    val metrics = android.util.DisplayMetrics()
    @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(metrics)
    val screenW = minOf(metrics.widthPixels, metrics.heightPixels)
    val screenH = maxOf(metrics.widthPixels, metrics.heightPixels)
    val presets = listOf(
        CanvasPreset("Square", 2048, 2048),
        CanvasPreset("HD", 1920, 1080),
        CanvasPreset("4K UHD", 3840, 2160),
        CanvasPreset("A4", 2480, 3508, "300 DPI"),
        CanvasPreset("US Letter", 2550, 3300, "300 DPI"),
        CanvasPreset("4 × 6 Photo", 1800, 1200, "300 DPI"),
        CanvasPreset("Comic page", 1988, 3075, "300 DPI"),
        CanvasPreset("Social post", 1080, 1350, "4:5"),
        CanvasPreset("Story", 1080, 1920, "9:16"))
    val panelWidth = minOf(resources.displayMetrics.widthPixels - dp(24), dp(400))
    val panel = column().apply {
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = galleryShape(0xff2a2a2a.toInt(), 22, 0xff3e3e3e.toInt())
        elevation = dp(12).toFloat()
    }
    lateinit var popup: android.widget.PopupWindow
    val titleRow = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, 0, dp(10)) }
    titleRow.addView(label("New canvas").apply {
        textSize = 24f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    titleRow.addView(galleryButton("Custom") { popup.dismiss(); showCustomCanvas() }.apply {
        textSize = 14f
        setTextColor(0xff54c7eb.toInt())
        background = gallerySurface(0xff1f1f1f.toInt(), 16, 0xff454545.toInt())
        contentDescription = "Custom canvas size"
    }, LinearLayout.LayoutParams(-2, dp(36)))
    panel.addView(titleRow)
    fun chip(text: String) = label(text).apply {
        textSize = 12f
        setTextColor(0xffd6d6d6.toInt())
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = galleryShape(0xff3a3a3a.toInt(), 10)
    }
    fun presetRow(preset: CanvasPreset) = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(50)
        setPadding(dp(12), 0, dp(8), 0)
        background = gallerySurface(Color.TRANSPARENT, 12)
        contentDescription = "${preset.name}, ${preset.width} by ${preset.height} pixels"
        addView(label(preset.name).apply { textSize = 16f; setTextColor(0xffeeeeee.toInt()); setSingleLine(true) },
            LinearLayout.LayoutParams(0, -2, 1f))
        preset.note?.let { addView(chip(it), LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }) }
        addView(chip("${preset.width} × ${preset.height} px"))
        setOnClickListener { popup.dismiss(); startCanvas(preset.width, preset.height) }
    }
    val screenOk = screenW <= 8192 && screenH <= 8192 && screenW.toLong() * screenH <= MAX_IMAGE_PIXELS
    if (screenOk) panel.addView(column().apply {
        background = galleryShape(0xff353535.toInt(), 14)
        addView(presetRow(CanvasPreset("Screen size", screenW, screenH)))
    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    val list = column().apply { background = galleryShape(0xff303030.toInt(), 14) }
    presets.forEachIndexed { i, preset ->
        if (i > 0) list.addView(View(this).apply { setBackgroundColor(0xff3c3c3c.toInt()) },
            LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(12) })
        list.addView(presetRow(preset))
    }
    panel.addView(list)
    val scroll = ScrollView(this).apply { addView(panel); isVerticalScrollBarEnabled = false }
    popup = android.widget.PopupWindow(scroll, panelWidth, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
        elevation = dp(12).toFloat()
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        isOutsideTouchable = true
    }
    popup.showAsDropDown(anchor, -(panelWidth - anchor.width), dp(6))
}

/**
 * Custom canvas size. As one side is typed, the other shows the most it can be (the engine allows
 * 8192 px a side and MAX_IMAGE_PIXELS in all), so a size is never refused without a reason.
 */
internal fun MainActivity.showCustomCanvas() {
    val maxSide = 8192
    val body = column().apply { setPadding(dp(20), dp(8), dp(20), dp(4)) }
    val fields = row().apply { gravity = Gravity.CENTER_VERTICAL }
    fun field(hintText: String) = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(InputFilter.LengthFilter(4))
        setSingleLine(true)
    }
    val width = field("Width")
    val height = field("Height")
    fun limitFor(other: Int?): Int =
        if (other == null || other <= 0) maxSide else minOf(maxSide.toLong(), MAX_IMAGE_PIXELS / other).toInt()
    fun hint() = label("").apply { textSize = 12f; setTextColor(0xff8c96a3.toInt()) }
    val widthHint = hint()
    val heightHint = hint()
    val widthColumn = column().apply { addView(width); addView(widthHint) }
    val heightColumn = column().apply { addView(height); addView(heightHint) }
    fields.addView(widthColumn, LinearLayout.LayoutParams(0, -2, 1f))
    val swap = galleryButton("⇄") {
        val w = width.text.toString()
        width.setText(height.text.toString())
        height.setText(w)
    }.apply { textSize = 22f; contentDescription = "Swap width and height" }
    fields.addView(swap, LinearLayout.LayoutParams(dp(48), dp(48)))
    fields.addView(heightColumn, LinearLayout.LayoutParams(0, -2, 1f))
    body.addView(fields)
    val summary = label("").apply { textSize = 12f; setTextColor(0xff8c96a3.toInt()); setPadding(0, dp(8), 0, 0) }
    body.addView(summary)
    val dialog = AlertDialog.Builder(this).setTitle("Custom canvas").setView(body)
        .setNegativeButton("Cancel", null).setPositiveButton("Create", null).create()
    fun refresh() {
        val w = width.text.toString().toIntOrNull()
        val h = height.text.toString().toIntOrNull()
        val wMax = limitFor(h)
        val hMax = limitFor(w)
        val wBad = w != null && (w < 16 || w > wMax)
        val hBad = h != null && (h < 16 || h > hMax)
        widthHint.text = "Max $wMax px"
        heightHint.text = "Max $hMax px"
        widthHint.setTextColor(if (wBad) 0xffff6b6b.toInt() else 0xff8c96a3.toInt())
        heightHint.setTextColor(if (hBad) 0xffff6b6b.toInt() else 0xff8c96a3.toInt())
        summary.text = when {
            w == null || h == null -> "Up to $maxSide px a side and ${MAX_IMAGE_PIXELS / 1_000_000} million pixels in all."
            wBad || hBad -> if ((w < 16) || (h < 16)) "At least 16 px a side." else "Too large: lower one side."
            else -> String.format(Locale.US, "%d × %d px · %.1f million pixels", w, h, w.toLong() * h / 1_000_000.0)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = w != null && h != null && !wBad && !hBad
    }
    val watcher = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: android.text.Editable?) = refresh()
    }
    width.addTextChangedListener(watcher)
    height.addTextChangedListener(watcher)
    dialog.show()
    refresh()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val w = width.text.toString().toIntOrNull() ?: return@setOnClickListener
        val h = height.text.toString().toIntOrNull() ?: return@setOnClickListener
        if (w in 16..limitFor(h) && h in 16..limitFor(w)) { dialog.dismiss(); startCanvas(w, h) }
    }
    width.requestFocus()
}

internal fun MainActivity.startCanvas(width: Int, height: Int) {
    replaceDraft("Start a new canvas?") {
        layerFrames.cancel()
        layerTiming.clear()
        openFrames.cancel()
        lastOpenTiming = null
        drawing.openSketch(Sketch(width.toFloat(), height.toFloat()))
        activeProject = null
        persistedActiveLayer = null
        dirty = false
        showEditor("New canvas · ${width}×${height}")
    }
}

internal fun MainActivity.setGallerySelection(value: Boolean) {
    if (selectingCards && !value) galleryStatus.text = ""
    selectingCards = value
    selectedCards.clear()
    (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
    refreshButtons()
}

internal fun MainActivity.galleryCardClick(card: Card) {
    if (busy) return
    if (selectingCards) {
        if (selectedCards.remove(card.id) == null) selectedCards[card.id] = card
        refreshButtons()
        (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
    } else {
        replaceDraft("Open this project?") { openSketch(card.id) }
    }
}

internal fun MainActivity.renameGalleryCard(card: Card) {
    val field = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true)
        filters = arrayOf(InputFilter.LengthFilter(64))
        setText(card.title)
        setSelectAllOnFocus(true)
    }
    val body = column().apply { setPadding(dp(20), 0, dp(20), 0); addView(field) }
    val dialog = AlertDialog.Builder(this).setTitle("Rename artwork").setView(body)
        .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val title = field.text.toString().trim()
        if (!ProjectStore.validTitle(title)) field.error = "Enter a valid name"
        else {
            dialog.dismiss()
            markBusy(true)
            io.execute {
                val renamed = runCatching { store.saveTitle(card.id, title) }.isSuccess
                runOnUiThread {
                    if (!isDestroyed) {
                        markBusy(false)
                        if (renamed) showGallery(page) else galleryStatus.text = "Could not rename artwork"
                    }
                }
            }
        }
    }
}

/** Export the selected artworks: PNG, PSD or an editable Creatiq project (several go in a ZIP). */
internal fun MainActivity.chooseGalleryExport(cards: List<Card>) {
    if (busy || cards.isEmpty()) return
    val suffix = if (cards.size > 1) " (ZIP)" else ""
    val kinds = listOf(ExportKind.PNG to "PNG image$suffix", ExportKind.PSD to "Photoshop PSD$suffix",
        ExportKind.PROJECT to "Creatiq project$suffix")
    AlertDialog.Builder(this).setTitle(if (cards.size == 1) "Export ${cards[0].title}" else "Export ${cards.size} artworks")
        .setItems(kinds.map { it.second }.toTypedArray()) { _, which -> exportGalleryCards(cards, kinds[which].first) }
        .setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.showGalleryActions() {
    if (busy || selectedCards.isEmpty()) return
    val cards = selectedCards.values.toList()
    val single = cards.singleOrNull()
    val options = mutableListOf<Pair<String, () -> Unit>>()
    if (single != null) options += "Open in Editor" to {
        replaceDraft("Open this project?") { setGallerySelection(false); openSketch(single.id) }
    }
    val suffix = if (single == null) " (ZIP)" else ""
    options += "Duplicate" to { mutateGalleryCards(cards, delete = false) }
    options += ("Export PNG" + suffix) to { exportGalleryCards(cards, ExportKind.PNG) }
    options += ("Export Creatiq" + suffix) to { exportGalleryCards(cards, ExportKind.PROJECT) }
    options += ("Export PSD" + suffix) to { exportGalleryCards(cards, ExportKind.PSD) }
    options += "Delete…" to { confirmGalleryDelete(cards) }
    AlertDialog.Builder(this).setTitle("${cards.size} selected")
        .setItems(options.map { it.first }.toTypedArray()) { _, item -> options[item].second() }.show()
}

internal fun MainActivity.confirmGalleryDelete(cards: List<Card>) {
    val title = if (cards.size == 1) "Delete ${cards[0].title}?" else "Delete ${cards.size} projects?"
    val draft = dirty && cards.any { it.id == activeProject }
    val message = "This can’t be undone." + if (draft) " Unsaved edits to the open project will also be discarded." else ""
    AlertDialog.Builder(this).setTitle(title).setMessage(message)
        .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
            mutateGalleryCards(cards, delete = true)
        }.show()
}

internal fun MainActivity.mutateGalleryCards(cards: List<Card>, delete: Boolean) {
    if (busy) return
    markBusy(true)
    galleryStatus.text = if (delete) "Deleting artwork…" else "Duplicating artwork…"
    io.execute {
        val changed = cards.filter { card ->
            runCatching {
                if (delete) store.delete(card.id) else store.duplicate(card.id)
            }.isSuccess
        }
        runOnUiThread {
            if (!isDestroyed) {
                if (delete && changed.any { it.id == activeProject }) {
                    activeProject = null
                    hasEditor = false
                    dirty = false
                    persistedActiveLayer = null
                    resetLayerThumbnails()
                    drawing.closeSketch()
                }
                val past = if (delete) "deleted" else "duplicated"
                Toast.makeText(this, "${changed.size} of ${cards.size} $past", Toast.LENGTH_SHORT).show()
                markBusy(false)
                showGallery(if (delete) page else 0)
            }
        }
    }
}

internal fun MainActivity.cleanGalleryName(raw: String): String? = raw.trim().take(64).trimEnd()
    .trimEnd { it.isHighSurrogate() }.takeIf(ProjectStore::validTitle)

internal fun MainActivity.galleryFileName(uri: Uri): String? = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull()

internal fun MainActivity.pickGalleryFile(image: Boolean) {
    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType(if (image) "image/*" else "*/*")
    try { startActivityForResult(picker, if (image) PICK_PHOTO else PICK_SKETCH) }
    catch (_: android.content.ActivityNotFoundException) {
        (if (inGallery) galleryStatus else status).text = "No file picker is available"
    }
}

internal fun MainActivity.importPhoto(uri: Uri) {
    if (busy) return
    replaceDraft("Create a project from this photo?") {
        markBusy(true)
        (if (inGallery) galleryStatus else status).text = "Importing photo…"
        io.execute {
            val result = runCatching {
                val photo = decodeGalleryPhoto(uri)
                val sketch = try {
                    val bytes = ByteArrayOutputStream()
                    val capped = object : OutputStream() {
                        override fun write(value: Int) { checkLimit(1); bytes.write(value) }
                        override fun write(data: ByteArray, offset: Int, length: Int) {
                            checkLimit(length); bytes.write(data, offset, length)
                        }
                        private fun checkLimit(count: Int) {
                            if (bytes.size().toLong() + count > MAX_IMAGE_BYTES) throw PhotoSizeException()
                        }
                    }
                    check(photo.compress(Bitmap.CompressFormat.PNG, 100, capped))
                    Sketch(photo.width.toFloat(), photo.height.toFloat(),
                        listOf(SketchLayer(name = "Photo", image = LayerImage(bytes.toByteArray()))))
                } finally { photo.recycle() }
                val name = store.uniqueTitle(galleryFileName(uri)?.substringBeforeLast('.')
                    ?.let(::cleanGalleryName) ?: "Photo")
                val id = store.newId()
                store.save(id, sketch)
                runCatching { store.saveTitle(id, name) }
                runCatching { writePreview(id, sketch) }
                id
            }
            runOnUiThread {
                if (!isDestroyed) {
                    markBusy(false)
                    val id = result.getOrNull()
                    if (id != null) openSketch(id) else (if (inGallery) galleryStatus else status).text = when (result.exceptionOrNull()) {
                        is PhotoSizeException, is OutOfMemoryError -> "Photo is too large. Try an image under 12 megapixels."
                        else -> "Could not read or save this photo."
                    }
                }
            }
        }
    }
}

internal fun MainActivity.decodeGalleryPhoto(uri: Uri): Bitmap {
    fun checkSize(w: Int, h: Int) {
        if (w !in 1..8192 || h !in 1..8192 || w.toLong() * h > MAX_IMAGE_PIXELS) throw PhotoSizeException()
    }
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
            checkSize(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }
    }
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    checkNotNull(contentResolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, opts) }
    checkSize(opts.outWidth, opts.outHeight)
    val orientation = runCatching {
        checkNotNull(contentResolver.openInputStream(uri)).use {
            android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
        }
    }.getOrDefault(1)
    val bitmap = checkNotNull(contentResolver.openInputStream(uri)).use {
        checkNotNull(BitmapFactory.decodeStream(it))
    }
    val transform = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    if (transform.isIdentity) return bitmap
    return try { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true) }
    finally { bitmap.recycle() }
}

internal fun MainActivity.importProject(uri: Uri) {
    markBusy(true)
    (if (inGallery) galleryStatus else status).text = "Importing project…"
    io.execute {
        val input = runCatching { contentResolver.openInputStream(uri) }
        val rawStream = input.getOrNull()
        val project = rawStream?.let { raw ->
            runCatching {
                DataInputStream(BufferedInputStream(raw)).use(SketchCodec::read).also { sketch ->
                    for (layer in sketch.layers) layer.image?.let { image ->
                        val checkPhoto = requireNotNull(image.decode(8))
                        checkPhoto.recycle()
                    }
                }
            }
        }
        val sketch = project?.getOrNull()
        val stored = sketch?.let {
            runCatching {
                val id = store.newId()
                val name = store.uniqueTitle(galleryFileName(uri)?.substringBeforeLast('.')
                    ?.let(::cleanGalleryName) ?: "Imported Artwork")
                store.save(id, it)
                runCatching { store.saveTitle(id, name) }
                runCatching { writePreview(id, it) }
            }
        }
        val type = project?.exceptionOrNull()
        val message = when {
            stored?.isSuccess == true -> "Project imported into Gallery"
            sketch != null -> "Project read correctly, but Gallery could not save it. Check available storage."
            rawStream == null -> "Could not open the file. Try saving it to Downloads first."
            type is SketchTypeException && type.isImage ->
                "This is an image. Use Photo to create a canvas from it, or choose a .creatiq project here."
            type is SketchTypeException -> "Not a Creatiq project. Select the .creatiq file from Export."
            type is EOFException || type is IllegalArgumentException ->
                "The project is incomplete or damaged. Export it again and choose the new file."
            else -> "Could not read this file. Try saving it to Downloads first."
        }
        runOnUiThread {
            if (!isDestroyed) {
                markBusy(false)
                if (stored?.isSuccess == true) {
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                    if (inGallery) showGallery(0) else status.text = message
                } else (if (inGallery) galleryStatus else status).text = message
            }
        }
    }
}

/** Actions → Insert photo: pick an image for the open artwork. */
internal fun MainActivity.pickPhotoLayer() {
    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
    try { startActivityForResult(picker, INSERT_PHOTO) }
    catch (_: android.content.ActivityNotFoundException) { status.text = "No file picker is available" }
}

/** The picked photo becomes a new layer, then Transform opens on it to place and size it. */
internal fun MainActivity.insertPhotoLayer(uri: Uri) {
    if (busy || inGallery) return
    status.text = "Adding photo…"
    io.execute {
        val photo = runCatching { decodeGalleryPhoto(uri) }
        val name = galleryFileName(uri)?.substringBeforeLast('.')?.let(::cleanGalleryName) ?: "Photo"
        runOnUiThread {
            if (isDestroyed) { photo.getOrNull()?.recycle(); return@runOnUiThread }
            val bitmap = photo.getOrNull() ?: run {
                status.text = when (photo.exceptionOrNull()) {
                    is MainActivity.PhotoSizeException, is OutOfMemoryError -> "Photo is too large. Try an image under 12 megapixels."
                    else -> "Could not read this photo."
                }
                return@runOnUiThread
            }
            drawing.addPhotoLayer(bitmap, name) { ok, message ->
                status.text = message
                refreshButtons()
                if (ok && drawing.selectLayerContent()) {
                    showTransformPanel()
                    if (transformPanel == null) drawing.cancelSelection()
                    refreshButtons()
                }
            }
        }
    }
}
