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
                val subtitle = size?.let { "${it.first} × ${it.second} px" } ?: "Unreadable project"
                val cached = store.preview(id)
                val bitmap = if (cached.lastModified() >= store.modified(id) && cached.isFile)
                    BitmapFactory.decodeFile(cached.absolutePath) else null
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
                    data.count == 0 -> "No saved sketches. Start a new canvas."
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
            val thumbSide = dp(if (grid.numColumns == 2) 100 else 96)
            return column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(4), dp(2), dp(2))
                val thumbnail = FrameLayout(this@showCards).apply {
                    clipToOutline = true
                    background = galleryShape(0xff333333.toInt(), 11)
                    addView(ImageView(this@showCards).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageBitmap(card.bitmap)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(-1, -1))
                    foreground = gallerySurface(Color.TRANSPARENT, 11,
                        if (marked) 0xff54c7eb.toInt() else Color.TRANSPARENT, if (marked) 2 else 0)
                    if (selectingCards) addView(label(if (marked) "✓" else "").apply {
                        gravity = Gravity.CENTER
                        setTextColor(if (marked) Color.BLACK else Color.WHITE)
                        background = galleryShape(if (marked) 0xff54c7eb.toInt() else 0xdd222222.toInt(),
                            14, 0xffb0b0b0.toInt())
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    })
                    contentDescription = if (selectingCards) "${card.title}, ${if (marked) "selected" else "not selected"}"
                        else "Open ${card.title}"
                    setOnClickListener { galleryCardClick(card) }
                }
                addView(thumbnail, LinearLayout.LayoutParams(thumbSide, thumbSide))
                addView(label(card.title).apply {
                    setTextColor(0xffeeeeee.toInt())
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    contentDescription = if (selectingCards) card.title else "Rename ${card.title}"
                    setOnClickListener {
                        if (!busy) {
                            if (selectingCards) galleryCardClick(card) else renameGalleryCard(card)
                        }
                    }
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                addView(label(card.subtitle).apply {
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(0xffb3b3b3.toInt())
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }
    grid.setOnItemClickListener { _, _, position, _ ->
        cards.getOrNull(position)?.let(::galleryCardClick)
    }
}

internal fun MainActivity.updateGalleryColumns(view: GridView) {
    val config = resources.configuration
    val minCard = if (config.fontScale >= 1.3f) 150 else 105
    view.numColumns = ((config.screenWidthDp - 28 + 8) / (minCard + 8)).coerceIn(2, 6)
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

internal fun MainActivity.chooseCanvasSize() {
    val sizes = listOf(1080 to 1080, 2048 to 2048, 1920 to 1080, 3840 to 2160, 2480 to 3508)
    val names = arrayOf("Square · 1080 × 1080", "Square · 2048 × 2048", "HD · 1920 × 1080",
        "4K · 3840 × 2160", "A4 at 300 DPI · 2480 × 3508", "Custom Size")
    AlertDialog.Builder(this).setTitle("New Canvas").setItems(names) { _, which ->
        if (which == sizes.size) showCustomCanvas() else sizes[which].let { (w, h) -> startCanvas(w, h) }
    }.show()
}

internal fun MainActivity.showCustomCanvas() {
    val body = column().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
    fun field(hintText: String) = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(InputFilter.LengthFilter(4))
        body.addView(this)
    }
    val width = field("Width (px)")
    val height = field("Height (px)")
    val dialog = AlertDialog.Builder(this).setTitle("Custom Size").setView(body)
        .setNegativeButton("Cancel", null).setPositiveButton("Create", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val w = width.text.toString().toIntOrNull() ?: 0
        val h = height.text.toString().toIntOrNull() ?: 0
        when {
            w !in 1..8192 -> width.error = "Enter 1–8192 px"
            h !in 1..8192 -> height.error = "Enter 1–8192 px"
            w.toLong() * h > 16_777_216L -> height.error = "Use at most 16,777,216 total pixels"
            else -> { dialog.dismiss(); startCanvas(w, h) }
        }
    }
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
                        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                        val checkPhoto = requireNotNull(BitmapFactory.decodeByteArray(image.png, 0, image.png.size, options))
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

