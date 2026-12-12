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

internal fun MainActivity.chooseExport() {
    AlertDialog.Builder(this).setTitle("Export current canvas")
        .setItems(arrayOf("PNG image", "Photoshop (.psd) with layers", "Editable project (.creatiq)")) { _, selection ->
            startExport(when (selection) { 0 -> ExportKind.PNG; 1 -> ExportKind.PSD; else -> ExportKind.PROJECT })
        }.show()
}

internal fun MainActivity.showPngProgress(stage: String) {
    if (isDestroyed || isFinishing) return
    pngStageLabel?.let { it.text = stage; return }
    val body = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(20)) }
    val spinner = ProgressBar(this).apply {
        isIndeterminate = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    body.addView(spinner, LinearLayout.LayoutParams(dp(28), dp(28)))
    val stageLabel = label(stage).apply {
        setPadding(dp(14), 0, 0, 0)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    body.addView(stageLabel, LinearLayout.LayoutParams(0, -2, 1f))
    pngStageLabel = stageLabel
    pngProgress = AlertDialog.Builder(this)
        .setTitle("Exporting")
        .setView(body)
        .setCancelable(false)
        .show()
}

internal fun MainActivity.dismissPngProgress() {
    pngProgress?.dismiss()
    pngProgress = null
    pngStageLabel = null
}

internal fun MainActivity.startExport(kind: ExportKind) {
    if (busy) return
    val sketch = drawing.snapshot() ?: return
    markBusy(true)
    status.text = "Preparing export…"
    if (kind == ExportKind.PNG) showPngProgress("Rendering layers at full resolution…")
    if (kind == ExportKind.PSD) showPngProgress("Preparing the Photoshop file…")
    var psdTiming = ""
    io.execute {
        var staged: File? = null
        var timing: PngPreparation? = null
        val result = runCatching {
            val file = File.createTempFile("creatiq-export-", ".tmp", cacheDir)
            staged = file
            file.outputStream().buffered().use { out ->
                when (kind) {
                    ExportKind.PNG -> timing = writePng(sketch, out) {
                        runOnUiThread { showPngProgress("Preparing the PNG image…") }
                    }
                    ExportKind.PROJECT -> DataOutputStream(out).let { data ->
                        SketchCodec.write(data, sketch)
                        data.flush()
                    }
                    ExportKind.PSD -> psdTiming = writePsd(sketch, out, cacheDir) { done, total ->
                        runOnUiThread { showPngProgress("Layer $done of $total…") }
                    }
                }
            }
            if (kind == ExportKind.PROJECT) {
                val checkSketch = DataInputStream(file.inputStream().buffered()).use(SketchCodec::read)
                check(checkSketch == sketch)
            }
            file
        }
        if (result.isFailure) staged?.delete()
        runOnUiThread {
            if (isDestroyed) {
                result.getOrNull()?.delete()
            } else {
                dismissPngProgress()
                markBusy(false)
                val file = result.getOrNull()
                if (file == null) {
                    status.text = if (result.exceptionOrNull() is ExportSizeException)
                        "Canvas is too large for PNG export on this test build" else "Could not prepare export"
                } else {
                    if (kind == ExportKind.PSD) status.text = "PSD · ${sketch.layers.size} layers · " +
                        "${file.length() / 1024 / 1024} MB · $psdTiming"
                    preparedExport = file
                    preparedPngTiming = timing
                    val tag = activeProject?.takeLast(4)?.uppercase(Locale.ROOT) ?: "Sketch"
                    val picker = Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(kind.mime)
                        .putExtra(Intent.EXTRA_TITLE, "Creatiq-$tag.${kind.extension}")
                    try {
                        startActivityForResult(picker, SAVE_EXPORT)
                    } catch (_: android.content.ActivityNotFoundException) {
                        preparedExport = null
                        preparedPngTiming = null
                        file.delete()
                        status.text = "No file picker is available"
                    }
                }
            }
        }
    }
}

internal fun MainActivity.finishExport(resultCode: Int, data: Intent?) {
    val file = preparedExport
    val timing = preparedPngTiming
    preparedExport = null
    preparedPngTiming = null
    val uri = data?.data
    if (resultCode != android.app.Activity.RESULT_OK || uri == null) {
        file?.delete()
        status.text = "Export cancelled"
        if (!hasEditor) { markBusy(false); showGallery(0) }
        return
    }
    if (file == null || !file.isFile) {
        status.text = "Prepared export unavailable. Choose Export again."
        if (!hasEditor) { markBusy(false); showGallery(0) }
        return
    }
    markBusy(true)
    status.text = "Writing export…"
    if (timing != null) showPngProgress("Saving the PNG to the chosen folder…")
    io.execute {
        val writeStart = SystemClock.elapsedRealtimeNanos()
        val result = runCatching {
            checkNotNull(contentResolver.openOutputStream(uri, "w")).use { out ->
                file.inputStream().buffered().use { source -> source.copyTo(out) }
            }
        }
        val writeNs = SystemClock.elapsedRealtimeNanos() - writeStart
        file.delete()
        runOnUiThread {
            if (!isDestroyed) {
                dismissPngProgress()
                val message = if (result.isSuccess) "Export saved" else "Could not write export"
                status.text = message
                markBusy(false)
                if (!hasEditor) showGallery(0)
                val bytes = result.getOrNull()
                if (timing != null && bytes != null) {
                    val summary = AlertDialog.Builder(this).setTitle("PNG saved · Export timing")
                        .setMessage(timing.report(writeNs, bytes))
                        .setPositiveButton("Done", null)
                    if (timing.renderDetails.isNotBlank()) summary.setNeutralButton("Render details") { _, _ ->
                        AlertDialog.Builder(this).setTitle("PNG render details")
                            .setMessage("${timing.width}×${timing.height} · ${timing.layers} layers\n\n" + timing.renderDetails)
                            .setPositiveButton("Done", null).show()
                    }
                    summary.show()
                } else Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal fun MainActivity.exportGalleryCards(cards: List<Card>, kind: ExportKind) {
    if (busy || cards.isEmpty()) return
    val batch = cards.size > 1
    fun stem(title: String) = title.replace(Regex("[^\\p{L}\\p{M}\\p{N} ._-]"), "_")
        .trim('.', ' ').ifEmpty { "Artwork" }
    val destination = if (batch) "Creatiq-${cards.size}-${kind.extension}.zip"
        else "${stem(cards[0].title)}.${kind.extension}"
    markBusy(true)
    galleryStatus.text = "Preparing export…"
    if (kind == ExportKind.PNG) showPngProgress("Rendering selected artwork…")
    io.execute {
        var staging: File? = null
        var timing: PngPreparation? = null
        val result = runCatching {
            val file = File.createTempFile("creatiq-export-", ".tmp", cacheDir)
            staging = file
            fun write(card: Card, output: OutputStream, index: Int) {
                val sketch = store.load(card.id)
                when (kind) {
                    ExportKind.PNG -> {
                        runOnUiThread { showPngProgress("Rendering ${index + 1} of ${cards.size}…") }
                        val measured = writePng(sketch, output) {
                            runOnUiThread { showPngProgress("Preparing PNG ${index + 1} of ${cards.size}…") }
                        }
                        if (!batch) timing = measured
                    }
                    ExportKind.PROJECT -> {
                        val data = DataOutputStream(output)
                        SketchCodec.write(data, sketch)
                        data.flush()
                    }
                    ExportKind.PSD -> writePsd(sketch, output, cacheDir) { done, total ->
                        runOnUiThread { showPngProgress("${index + 1} of ${cards.size} · layer $done of $total…") }
                    }
                }
            }
            if (batch) ZipOutputStream(file.outputStream().buffered()).use { zip ->
                if (kind == ExportKind.PNG) zip.setLevel(0)
                cards.forEachIndexed { index, card ->
                    zip.putNextEntry(ZipEntry("${index + 1}-${stem(card.title)}.${kind.extension}"))
                    write(card, zip, index)
                    zip.closeEntry()
                }
            } else file.outputStream().buffered().use { write(cards.single(), it, 0) }
            file
        }
        if (result.isFailure) staging?.delete()
        runOnUiThread {
            val file = result.getOrNull()
            if (isDestroyed) file?.delete() else {
                dismissPngProgress()
                galleryStatus.text = ""
                markBusy(false)
                if (file == null) galleryStatus.text = "Could not prepare the selected export."
                else {
                    preparedExport = file
                    preparedPngTiming = timing
                    val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(if (batch) "application/zip" else kind.mime)
                        .putExtra(Intent.EXTRA_TITLE, destination)
                    try { startActivityForResult(picker, SAVE_EXPORT) }
                    catch (_: android.content.ActivityNotFoundException) {
                        preparedExport = null
                        preparedPngTiming = null
                        file.delete()
                        galleryStatus.text = "No file picker is available"
                    }
                }
            }
        }
    }
}

