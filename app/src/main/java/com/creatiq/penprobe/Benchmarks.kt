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

internal fun MainActivity.confirmStressBenchmark() {
    val counts = intArrayOf(16, 32, 48, 64, 96)
    val sparse = booleanArrayOf(false, false, false, false, true)
    AlertDialog.Builder(this).setTitle("Stress benchmark · 3840×2160")
        .setItems(counts.indices.map { "${counts[it]} layers" + if (sparse[it]) " · patches, like real artwork" else "" }
            .toTypedArray()) { _, which ->
            replaceDraft("Replace the current canvas?") { runStressBenchmark(counts[which], sparse[which]) }
        }
        .setNegativeButton("Cancel", null)
        .show()
    Toast.makeText(this, "Opens a generated project, then selects, hides and shows every layer. " +
        "Don't touch the screen while it runs.", Toast.LENGTH_LONG).show()
}

internal fun MainActivity.runStressBenchmark(count: Int, sparse: Boolean = false) {
    if (busy) return
    closeLayersPanel()
    colorPanel?.close()
    layerFrames.cancel()
    layerTiming.clear()
    openFrames.cancel()
    lastOpenTiming = null
    val memoryBefore = BenchmarkReport.memory(this)
    drawing.bakingPaused = true
    val sketch = stressProject(count, sparse)
    val openStart = SystemClock.elapsedRealtimeNanos()
    val opened = drawing.openSketch(sketch, measurePhases = true)
    val openNs = SystemClock.elapsedRealtimeNanos() - openStart
    activeProject = null
    persistedActiveLayer = null
    dirty = false
    showEditor("Stress benchmark running…")
    markBusy(true)
    val n = sketch.layers.size
    val home = sketch.active
    val steps = ArrayList<BenchmarkStep>()
    fun select(group: String, i: Int) =
        steps.add(BenchmarkStep(group, "$group → ${sketch.layers[i].name}") { drawing.selectLayer(i) })
    for (i in 0 until n) select("Select up", i)
    for (i in n - 2 downTo 0) select("Select down", i)
    for (k in 0 until n / 2) { select("Select jump", n - 1 - k); select("Select jump", k) }
    select("Select jump", home)
    for (i in 0 until n) {
        if (i == home) continue
        val name = sketch.layers[i].name
        steps.add(BenchmarkStep("Hide", "Hide $name") { drawing.toggleLayer(i) })
        steps.add(BenchmarkStep("Show", "Show $name") { drawing.toggleLayer(i) })
    }
    // Pan and zoom like a gesture: measures plain frames with nothing changing in the layers.
    for (k in 0 until 60) {
        val dx = if ((k / 15) % 2 == 0) 24f else -24f
        val zoom = if (k % 30 < 15) 1.01f else 1f / 1.01f
        steps.add(BenchmarkStep("Pan/zoom", "Pan/zoom $k") { drawing.benchmarkNudge(dx, zoom); null })
    }
    // Keep the screen on: a long run used to end when the phone turned the screen off.
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val title = "4K · $n layers" + if (sparse) " (patches)" else ""
    fun report(results: List<StressBenchmark.Result>, note: String) = BenchmarkReport.build(this, title + note,
        openNs, opened.phases, results,
        "Layers ready (background, parallel): $layersReadyMs ms after open\n" +
            "Layer limit for this canvas on this device: ${drawing.layerLimit}\n" +
            drawing.renderBufferSummary() + "\n" + drawing.readbackSummary() + "\n" +
            drawing.rasterEventSummary(), memoryBefore)
    val run = StressBenchmark(steps,
        onProgress = { done, total -> status.text = "Stress benchmark · $done / $total" },
        onFinished = { results ->
            benchmark = null
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            markBusy(false)
            dirty = false
            drawing.bakingPaused = false
            val text = report(results, "")
            lastBenchmarkReport = text
            showBenchmarkReport(text)
        })
    benchmarkPartial = { note -> report(run.partial, note) }
    benchmark = run
    status.text = "Stress benchmark · loading layers…"
    drawing.whenLayersLoaded { ms ->
        layersReadyMs = ms
        if (benchmark === run) run.start()
    }
}

/**
 * Draws strokes with every brush at three sizes (and one at 60% opacity) on the 48-layer 4K project,
 * one pen event per frame, timing the event's work and the frame it lands in.
 */
internal fun MainActivity.runBrushBenchmark() {
    if (busy) return
    closeLayersPanel()
    colorPanel?.close()
    val memoryBefore = BenchmarkReport.memory(this)
    drawing.bakingPaused = true
    val sketch = stressProject(48)
    val openStart = SystemClock.elapsedRealtimeNanos()
    val opened = drawing.openSketch(sketch, measurePhases = true)
    val openNs = SystemClock.elapsedRealtimeNanos() - openStart
    markBusy(true)
    showEditor("Brush benchmark running…")
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val saved = toolSettings
    val steps = ArrayList<BenchmarkStep>()
    val cases = ArrayList<Triple<BrushTip, Int, Int>>()
    for (tip in BrushTip.entries) for (size in intArrayOf(12, 60, 200)) cases += Triple(tip, size, 100)
    cases += Triple(BrushTip.GOUACHE, 60, 60)
    for ((tip, size, opacity) in cases) {
        val group = "${tip.label} · ${size}px" + if (opacity < 100) " · $opacity%" else ""
        var downTime = 0L
        val w = drawing.width.toFloat()
        val h = drawing.height.toFloat()
        steps += BenchmarkStep(group, "$group setup") {
            drawing.setBrushTip(tip)
            drawing.setBrushSettings(BrushSettings(size, opacity, size))
            downTime = SystemClock.uptimeMillis()
            drawing.benchmarkPen(MotionEvent.ACTION_DOWN, downTime, w * .1f, h * .5f, .6f)
            null
        }
        for (k in 1..40) {
            val t = k / 40f
            val x = w * (.1f + .8f * t)
            val y = h * (.5f + .18f * kotlin.math.sin(t * 6.28f * 2))
            val p = (.35f + .6f * kotlin.math.abs(kotlin.math.sin(t * 3.14f))).toFloat()
            steps += BenchmarkStep(group, "$group point $k") {
                drawing.benchmarkPen(MotionEvent.ACTION_MOVE, downTime, x, y, p); null
            }
        }
        steps += BenchmarkStep(group, "$group lift") {
            drawing.benchmarkPen(MotionEvent.ACTION_UP, downTime, w * .9f, h * .5f, .4f); null
        }
    }
    val run = StressBenchmark(steps,
        onProgress = { done, total -> status.text = "Brush benchmark · $done / $total" },
        onFinished = { results ->
            benchmark = null
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            drawing.setBrushSettings(saved)
            drawing.setBrushTip(brushTip, customBrush?.recipe ?: BrushRecipe.BASE)
            markBusy(false)
            dirty = false
            drawing.bakingPaused = false
            // Only the pen moves count; setup and lift are listed but not part of the per-brush rows.
            val moves = results.filter { it.label.contains(" point ") }
            val text = BenchmarkReport.build(this, "4K · 48 layers · brushes", openNs, opened.phases, moves,
                "One pen move per frame, 40 per brush. Work = the pen event; frame = until the next frame,\n" +
                    "which includes showing the updated layer.\n" + drawing.renderBufferSummary(), memoryBefore)
            lastBenchmarkReport = text
            showBenchmarkReport(text)
        })
    benchmark = run
    benchmarkPartial = { note -> "Brush benchmark$note" }
    status.text = "Brush benchmark · loading layers…"
    drawing.whenLayersLoaded { if (benchmark === run) run.start() }
}

internal fun MainActivity.showBenchmarkReport(report: String) {
    if (isDestroyed || isFinishing) return
    AlertDialog.Builder(this).setTitle("Benchmark results").setMessage(report)
        .setPositiveButton("Done", null)
        .setNeutralButton("Copy") { _, _ ->
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Creatiq benchmark", report))
            Toast.makeText(this, "Results copied. Paste them in the chat.", Toast.LENGTH_LONG).show()
        }.show()
}

internal fun MainActivity.cancelBenchmark() {
    val run = benchmark ?: return
    run.cancel()
    benchmark = null
    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    // Keep what was measured: it is shown from Diagnostics → Last benchmark report.
    lastBenchmarkReport = runCatching { benchmarkPartial?.invoke(" · stopped early after ${run.partial.size} steps") }.getOrNull()
    drawing.bakingPaused = false
    markBusy(false)
    status.text = "Benchmark stopped · its results so far are in Diagnostics → Last benchmark report"
}

internal fun MainActivity.showLayerDiagnostics() {
    val labels = arrayOf("Last benchmark report", "Memory details", "Layer timing", "Open timing", "Pen latency",
        "Pen prediction: " + if (drawing.penPrediction) "On → turn off" else "Off → turn on", "Last crash report")
    AlertDialog.Builder(this).setTitle("Diagnostics").setItems(labels) { _, picked ->
        if (picked == labels.size - 1) {
            val exits = CrashLog.exitReasons(this)
            val report = (exits?.let { "How the last runs ended (from Android):\n$it\n\n" } ?: "") +
                (UiWatchdog.read(filesDir)?.let { "Last time the screen froze (2 s or more):\n$it\n\n" } ?: "") +
                (CrashLog.read(filesDir)?.let { "Last uncaught error:\n$it" } ?: "No uncaught error recorded.")
            AlertDialog.Builder(this).setTitle("Last crash report").setMessage(report)
                .setPositiveButton("Done", null).show()
            return@setItems
        }
        if (picked == 0) {
            lastBenchmarkReport?.let { showBenchmarkReport(it) }
                ?: Toast.makeText(this, "Run a stress benchmark first (Actions)", Toast.LENGTH_SHORT).show()
            return@setItems
        }
        val index = picked - 1
        if (index == 4) {
            drawing.penPrediction = !drawing.penPrediction
            drawing.penLatency.clear()
            status.text = "Pen prediction " + if (drawing.penPrediction) "on" else "off"
            return@setItems
        }
        val details = when (index) {
            0 -> drawing.renderMemoryDetails()
            1 -> layerTiming.report()
            3 -> drawing.penLatency.report(drawing.penPrediction)
            else -> lastOpenTiming?.report() ?: "Open a saved project from Gallery first."
        }
        AlertDialog.Builder(this).setTitle(labels[picked]).setMessage(details).setPositiveButton("Done", null).show()
    }.setNegativeButton("Close", null).show()
}

