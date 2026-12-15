package com.creatiq.penprobe

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView

/** Line icons for the Actions menu, drawn on a 24-unit grid. */
internal enum class ActionIcon { SAVE, EXPORT, IMPORT, PHOTO, FIT, TEXT, SYMMETRY, SHAPE, SETTINGS, CLEAR, GAUGE, BRUSH_TEST }

internal class ActionIconDrawable(private val icon: ActionIcon, private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = this@ActionIconDrawable.color
    }
    private val path = Path()
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val k = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.left + (b.width() - 24 * k) / 2, b.top + (b.height() - 24 * k) / 2)
        canvas.scale(k, k)
        paint.strokeWidth = 1.8f
        paint.style = Paint.Style.STROKE
        path.rewind()
        fun line(vararg p: Float) { path.moveTo(p[0], p[1]); var i = 2; while (i < p.size) { path.lineTo(p[i], p[i + 1]); i += 2 } }
        when (icon) {
            ActionIcon.SAVE -> { line(12f, 3f, 12f, 14f); line(7.5f, 9.5f, 12f, 14f, 16.5f, 9.5f); line(4f, 15f, 4f, 20f, 20f, 20f, 20f, 15f) }
            ActionIcon.EXPORT -> { line(12f, 15f, 12f, 3.5f); line(7.5f, 8f, 12f, 3.5f, 16.5f, 8f); line(4f, 14f, 4f, 20f, 20f, 20f, 20f, 14f) }
            ActionIcon.IMPORT -> { line(3f, 6.5f, 3f, 19f, 21f, 19f, 21f, 8.5f, 11.5f, 8.5f, 9.5f, 5f, 3f, 5f, 3f, 6.5f); line(12f, 11f, 12f, 16.5f); line(9.5f, 14f, 12f, 16.5f, 14.5f, 14f) }
            ActionIcon.PHOTO -> {
                oval.set(3f, 4.5f, 21f, 19.5f); path.addRoundRect(oval, 2.5f, 2.5f, Path.Direction.CW)
                line(3.5f, 17f, 9f, 11.5f, 13f, 15.5f, 15.5f, 13f, 20.5f, 18f)
                path.addCircle(16f, 8.8f, 1.7f, Path.Direction.CW)
            }
            ActionIcon.FIT -> { line(4f, 9f, 4f, 4f, 9f, 4f); line(15f, 4f, 20f, 4f, 20f, 9f); line(20f, 15f, 20f, 20f, 15f, 20f); line(9f, 20f, 4f, 20f, 4f, 15f) }
            ActionIcon.TEXT -> { line(5f, 7f, 5f, 4.5f, 19f, 4.5f, 19f, 7f); line(12f, 4.5f, 12f, 19.5f); line(9f, 19.5f, 15f, 19.5f) }
            ActionIcon.SYMMETRY -> {
                line(10f, 6f, 3.5f, 18f, 10f, 18f, 10f, 6f); line(14f, 6f, 20.5f, 18f, 14f, 18f, 14f, 6f)
                line(12f, 2.5f, 12f, 3.8f); line(12f, 20.2f, 12f, 21.5f)
            }
            ActionIcon.SHAPE -> { path.addCircle(8.5f, 9f, 5f, Path.Direction.CW); path.addRect(13f, 13f, 20.5f, 20.5f, Path.Direction.CW); line(3.5f, 20.5f, 10f, 14f) }
            ActionIcon.SETTINGS -> {
                line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f)
                canvas.drawPath(path, paint); path.rewind()
                paint.style = Paint.Style.FILL
                path.addCircle(9f, 7f, 2.3f, Path.Direction.CW); path.addCircle(15f, 12f, 2.3f, Path.Direction.CW)
                path.addCircle(7f, 17f, 2.3f, Path.Direction.CW)
            }
            ActionIcon.CLEAR -> { line(4f, 6.5f, 20f, 6.5f); line(9.5f, 6.5f, 9.5f, 4f, 14.5f, 4f, 14.5f, 6.5f); line(6f, 6.5f, 7f, 20f, 17f, 20f, 18f, 6.5f); line(10f, 10.5f, 10f, 16f); line(14f, 10.5f, 14f, 16f) }
            ActionIcon.GAUGE -> {
                oval.set(3f, 5f, 21f, 23f); path.addArc(oval, 180f, 180f)
                line(3f, 14f, 21f, 14f); line(12f, 14f, 16f, 8.5f)
            }
            ActionIcon.BRUSH_TEST -> { line(14f, 4f, 20f, 10f, 11f, 19f, 5f, 13f, 14f, 4f); line(5f, 13f, 3.5f, 20.5f, 11f, 19f) }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** One row of the Actions menu. */
private class MenuAction(val icon: ActionIcon, val title: String, val value: String? = null,
                         val danger: Boolean = false, val run: () -> Unit)

/** Actions: a dark panel in the app's style, grouped, with icons. Test tools explain themselves before running. */
internal fun MainActivity.showEditorActions() {
    lateinit var popup: PopupWindow
    val file = listOf(
        MenuAction(ActionIcon.SAVE, "Save to Gallery") { saveSketch() },
        MenuAction(ActionIcon.EXPORT, "Export…") { chooseExport() },
        MenuAction(ActionIcon.IMPORT, "Import Creatiq project") { pickGalleryFile(false) },
        MenuAction(ActionIcon.PHOTO, "Insert photo as layer") { pickPhotoLayer() },
        MenuAction(ActionIcon.PHOTO, "Export timelapse") { exportTimelapse() },
        MenuAction(ActionIcon.SETTINGS, "Timelapse recording", if (timelapseOn) "On" else "Off") { toggleTimelapse() },
        MenuAction(ActionIcon.PHOTO, "New canvas from photo") { pickGalleryFile(true) },
    )
    val canvas = listOf(
        MenuAction(ActionIcon.FIT, "Fit canvas") { drawing.fitCanvas(); status.text = "Canvas fitted to screen" },
        MenuAction(ActionIcon.TEXT, "Add text…") { showTextTool() },
        MenuAction(ActionIcon.PHOTO, "Create layer from canvas") {
            status.text = "Copying the canvas…"
            drawing.addCanvasLayer { message -> status.text = message; refreshButtons() }
        },
    ) + (drawing.layerState.layer.editableText?.let {
        listOf(MenuAction(ActionIcon.TEXT, "Edit text", it.text.lineSequence().first().take(14)) {
            showTextTool(edit = drawing.layerState.active)
        })
    } ?: emptyList()) + listOf(
        MenuAction(ActionIcon.SYMMETRY, "Symmetry", drawing.symmetry.label) { chooseSymmetry() },
        MenuAction(ActionIcon.SHAPE, "QuickShape", if (drawing.quickShape) "On" else "Off") { showQuickShapeSettings() },
        MenuAction(ActionIcon.SETTINGS, "Brush & eraser settings") { showBrushSettings() },
    )
    val layer = if (drawing.hasInk && drawing.maskShade == null && !drawing.layerState.layer.alphaLock) listOf(
        MenuAction(ActionIcon.CLEAR, "Clear active layer…", danger = true) {
            AlertDialog.Builder(this).setTitle("Clear this layer?")
                .setMessage("The other layers stay as they are. You can undo this change.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ -> drawing.clearDrawing() }.show()
        }) else emptyList()
    val tests = listOf(
        MenuAction(ActionIcon.GAUGE, "Stress benchmark", "4K") {
            explainTest("Stress benchmark",
                "A speed test for checking the app, not a drawing tool.\n\n" +
                "It creates a 4K test project with many layers, then selects, hides and shows every layer " +
                "and measures how long each step takes.\n\n" +
                "It replaces the canvas that is open now. Save your work first. Don't touch the screen while it runs.") {
                confirmStressBenchmark()
            }
        },
        MenuAction(ActionIcon.BRUSH_TEST, "Brush benchmark", "4K") {
            explainTest("Brush benchmark",
                "A speed test for checking the app, not a drawing tool.\n\n" +
                "It draws test strokes with the brushes on a 4K canvas by itself and measures how fast they are drawn.\n\n" +
                "It replaces the canvas that is open now. Save your work first. Don't touch the screen while it runs.") {
                replaceDraft("Replace the current canvas?") { runBrushBenchmark() }
            }
        },
        MenuAction(ActionIcon.GAUGE, "Layer render check", "full size") {
            explainTest("Layer render check",
                "A speed test for checking the app, not a drawing tool.\n\n" +
                "It draws the active layer at full canvas size twice: the old way (one core) and the new way " +
                "(row bands on all cores), then compares the pixels and the times.\n\n" +
                "Your drawing is not changed. Don't touch the screen while it runs.") { runLayerRenderCheck() }
        },
    )

    // Creatiq GL: check the C++ engine against Kotlin on this phone.
    val engine = if (NativeEngine.enabled) listOf(MenuAction(ActionIcon.GAUGE, "Engine check", "C++") { runEngineCheck() })
        else emptyList()

    val panel = column().apply {
        setPadding(dp(8), dp(10), dp(8), dp(8))
        background = galleryShape(0xf2191c21.toInt(), 18, 0xff2f363f.toInt())
    }
    panel.addView(label("Actions").apply {
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(dp(8), 0, 0, dp(2))
    })
    fun header(text: String) = label(text.uppercase()).apply {
        textSize = 10f
        letterSpacing = .08f
        setTextColor(0xff7d8794.toInt())
        setPadding(dp(8), dp(8), 0, dp(4))
    }
    fun actionRow(action: MenuAction, muted: Boolean) = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(40)
        setPadding(dp(10), 0, dp(10), 0)
        background = gallerySurface(Color.TRANSPARENT, 10)
        contentDescription = action.title + (action.value?.let { ", $it" } ?: "")
        val tint = when {
            action.danger -> 0xffff6b6b.toInt()
            muted -> 0xff9aa3ae.toInt()
            else -> 0xffdde3ea.toInt()
        }
        addView(ImageView(this@showEditorActions).apply {
            setImageDrawable(ActionIconDrawable(action.icon, if (action.danger) tint else if (muted) tint else 0xff54c7eb.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(12) })
        addView(label(action.title).apply {
            textSize = 14f
            setTextColor(tint)
            setSingleLine(true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        action.value?.let {
            addView(label(it).apply {
                textSize = 11f
                setTextColor(0xffcfd5dc.toInt())
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = galleryShape(0xff2c333c.toInt(), 9)
            })
        }
        setOnClickListener { popup.dismiss(); action.run() }
    }
    fun group(title: String, actions: List<MenuAction>, muted: Boolean = false) {
        if (actions.isEmpty()) return
        panel.addView(header(title))
        val box = column().apply { background = galleryShape(if (muted) 0xff1d2127.toInt() else 0xff242a32.toInt(), 12) }
        actions.forEachIndexed { i, a ->
            if (i > 0) box.addView(View(this).apply { setBackgroundColor(0xff313842.toInt()) },
                LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(40) })
            box.addView(actionRow(a, muted))
        }
        panel.addView(box)
    }
    group("File", file)
    group("Canvas", canvas)
    group("Layer", layer)
    group("Testing", engine + tests, muted = true)

    val screenW = resources.displayMetrics.widthPixels
    val width = minOf(screenW - dp(24), dp(290))
    val anchor = editorStrip[EditorTool.ACTIONS]
    val at = IntArray(2).also { anchor.getLocationInWindow(it) }
    val top = at[1] + anchor.height + dp(6)
    // Never past the bottom of the screen: a long menu scrolls instead of covering the toolbar.
    panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
    val height = minOf(panel.measuredHeight, resources.displayMetrics.heightPixels - top - dp(64))
    val scroll = ScrollView(this).apply { addView(panel); isVerticalScrollBarEnabled = false }
    popup = PopupWindow(scroll, width, height, true).apply {
        elevation = dp(14).toFloat()
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        isOutsideTouchable = true
    }
    // Under the Actions icon, kept on screen.
    val x = (at[0] + anchor.width / 2 - width / 2).coerceIn(dp(12), screenW - width - dp(12))
    popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, top)
}

/** Test tools say what they do first, so a curious tap does not replace the artwork. */
/** The active layer at full size, drawn whole and in bands: same pixels? how much faster? */
private fun MainActivity.runLayerRenderCheck() {
    val layer = drawing.layerState.layer
    val w = drawing.documentWidth.toInt()
    val h = drawing.documentHeight.toInt()
    if (w <= 0 || h <= 0) return
    status.text = "Layer render check running…"
    drawing.bakingPaused = true
    Thread {
        val report = try {
            val clock = { android.os.SystemClock.elapsedRealtime() }
            val rows = bandRows(h)
            fun describe(d: PixelDiff) = if (d.count == 0) "same pixels" else
                "${d.count} pixels differ · largest ${d.maxChannel}/255 · ${d.nearEdges} near band edges · rows ${d.firstRow}–${d.lastRow}"
            fun pair(l: SketchLayer): Triple<Long, Long, PixelDiff> {
                val t0 = clock()
                val whole = renderLayerFull(l, w, h, bands = 1)
                val t1 = clock()
                val banded = renderLayerFull(l, w, h)
                val t2 = clock()
                try { return Triple(t1 - t0, t2 - t1, comparePixels(whole, banded, rows)) }
                finally { whole.recycle(); banded.recycle() }
            }
            val (oldMs, newMs, all) = pair(layer)
            val parts = if (all.count == 0) "" else buildString {
                if (layer.image != null) append("\nPicture only: ").append(describe(pair(layer.copy(strokes = emptyList())).third))
                if (layer.strokes.isNotEmpty() && layer.image != null)
                    append("\nStrokes only: ").append(describe(pair(layer.copy(image = null)).third))
                val tips = layer.strokes.map { it.tip.name }.distinct().take(4)
                if (tips.isNotEmpty()) append("\nBrush tips: ").append(tips.joinToString())
            }
            // Creatiq GL: library-brush dabs drawn by Android (Skia) and by the C++ engine.
            val dabs = if (!NativeEngine.enabled || layer.strokes.none { it.recipe.def(it.tip) != null }) "" else try {
                NativeDabs.on = false
                val t0 = clock()
                val skia = renderLayerFull(layer, w, h)
                val t1 = clock()
                NativeDabs.on = true
                val native = try { renderLayerFull(layer, w, h) } catch (e: Throwable) { skia.recycle(); throw e }
                val t2 = clock()
                val d = try { comparePixels(skia, native, rows) } finally { skia.recycle(); native.recycle() }
                "\n\nLibrary brushes: Android ${t1 - t0} ms · C++ ${t2 - t1} ms\n" +
                    (if (d.count == 0) "same pixels" else "${d.count} pixels differ · largest ${d.maxChannel}/255")
            } finally { NativeDabs.on = false }
            val cores = Runtime.getRuntime().availableProcessors()
            val engine = if (!BuildConfig.NATIVE_ENGINE) "" else
                "App ${BuildConfigInfo.version} · C++ " + (if (NativeEngine.enabled) "on" else "off (${NativeEngine.loadError})") + "\n"
            engine + "${layer.name} · ${w}×$h · ${layer.strokes.size} strokes · " +
                "${layer.strokes.sumOf { it.points.size }} points" + (if (layer.image != null) " · picture" else "") +
                "\n\nWhole (old): $oldMs ms\nBands (new): $newMs ms · $cores cores · bands of $rows rows\n\n" +
                (if (all.count == 0) "Same pixels." else "Whole layer: " + describe(all)) + parts + dabs
        } catch (e: OutOfMemoryError) { "Not enough memory for the check" }
        catch (e: Throwable) { "Check failed: ${e.javaClass.simpleName} ${e.message}" }
        runOnUiThread {
            drawing.bakingPaused = false
            status.text = "Layer render check done"
            AlertDialog.Builder(this).setTitle("Layer render check").setMessage(report)
                .setPositiveButton("OK", null).show()
        }
    }.start()
}

private fun MainActivity.explainTest(title: String, message: String, run: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Run test") { _, _ -> run() }
        .show()
}

/**
 * The same smudge strokes through Kotlin and through C++ on a 4K test image: are the pixels identical,
 * and how long does each take on this phone.
 */
private fun MainActivity.runEngineCheck() {
    status.text = "Engine check running…"
    Thread {
        val report = try {
            val w = 3840; val h = 2160
            val rnd = java.util.Random(7)
            val px = IntArray(w * h) { i ->
                val x = i % w; val y = i / w
                val a = if ((x / 300 + y / 240) % 3 == 0) 0 else if ((x / 160) % 2 == 0) 160 else 255
                (a shl 24) or (((x * 3) and 255) shl 16) or (((y * 5) and 255) shl 8) or ((x + y) and 255)
            }
            val dabs = ArrayList<SmudgeDab>()
            var x = 300f; var y = 300f
            repeat(1500) {
                x += rnd.nextFloat() * 9f - 2f; y += rnd.nextFloat() * 7f - 2.5f
                dabs += SmudgeDab(x, y, .3f + rnd.nextFloat() * .6f)
            }
            val cover = FloatArray(64 * 64) { i -> ((i * 37) % 97) / 96f }
            val lines = ArrayList<String>()
            var allSame = true
            for ((name, shape) in listOf("Round" to null, "Brush stamp" to SmudgeShape(64, cover))) {
                val a = px.copyOf(); val b = px.copyOf()
                val t0 = android.os.SystemClock.elapsedRealtime()
                replaySmudge(a, w, h, 48f, dabs, false, shape = shape, native = false)
                val t1 = android.os.SystemClock.elapsedRealtime()
                replaySmudge(b, w, h, 48f, dabs, false, shape = shape, native = true)
                val t2 = android.os.SystemClock.elapsedRealtime()
                var diff = 0
                for (i in a.indices) if (a[i] != b[i]) diff++
                if (diff != 0) allSame = false
                lines += "Smudge, $name: Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms · ${if (diff == 0) "identical" else "$diff pixels differ"}"
            }
            fun clock() = android.os.SystemClock.elapsedRealtime()
            // ColorDrop on lines like a drawing: the threshold map, then the fill.
            val art = IntArray(w * h) { i ->
                val x = i % w; val y = i / w
                val line = (x + 2 * y) % 197 < 4 || (3 * x - y + 20000) % 263 < 3
                val a = if (line) 255 else if ((x / 400 + y / 320) % 4 == 0) ((x * y) % 200) else 0
                (a shl 24) or (((x / 7) and 255) shl 16) or (((y / 5) and 255) shl 8) or ((x xor y) and 255)
            }
            // What the artist waits for: the first preview, a small area at 30%.
            var t0 = clock()
            DropCosts(art, w, h, 900, 700, native = false).runTo(dropLevel(30))
            var t1 = clock()
            DropCosts(art, w, h, 900, 700, native = true).also { it.runTo(dropLevel(30)); it.finish() }
            var t2 = clock()
            lines += "ColorDrop first preview: Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms"
            t0 = clock()
            val kc = DropCosts(art, w, h, 900, 700, native = false).also { it.runTo(254) }.cost
            t1 = clock()
            val nc = DropCosts(art, w, h, 900, 700, native = true).also { it.runTo(254); it.finish() }.cost
            t2 = clock()
            val sameCost = kc.contentEquals(nc)
            if (!sameCost) allSame = false
            lines += "ColorDrop map: Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms · ${if (sameCost) "identical" else "differ"}"
            val fa = art.copyOf(); val fb = art.copyOf()
            t0 = clock(); applyColorDrop(fa, kc, w, h, 125, 0xcc3366aa.toInt(), false, native = false)
            t1 = clock(); applyColorDrop(fb, kc, w, h, 125, 0xcc3366aa.toInt(), false, native = true)
            t2 = clock()
            val sameFill = fa.contentEquals(fb)
            if (!sameFill) allSame = false
            lines += "ColorDrop fill: Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms · ${if (sameFill) "identical" else "differ"}"
            // Automatic selection, on the 2048-px grid it works at.
            val src = AutoSource.of(art, w, h)
            t0 = clock(); val ma = autoRegion(src, 400, 300, .2f, native = false)
            t1 = clock(); val mb = autoRegion(src, 400, 300, .2f, native = true)
            t2 = clock()
            val sameMask = ma.contentEquals(mb)
            if (!sameMask) allSame = false
            lines += "Automatic: Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms · ${if (sameMask) "identical" else "differ"}"
            // Noise filter, whole picture, all cores both ways.
            for ((type, oct) in listOf(0 to 5, 2 to 7)) {
                val na = art.copyOf(); val nb = art.copyOf()
                t0 = clock(); applyNoise(na, w, h, 1f, 30f, oct, type, .7f, 11, native = false)
                t1 = clock(); applyNoise(nb, w, h, 1f, 30f, oct, type, .7f, 11, native = true)
                t2 = clock()
                val same = na.contentEquals(nb)
                if (!same) allSame = false
                lines += "Noise ${if (type == 0) "Clouds" else "Ridges"} ($oct): Kotlin ${t1 - t0} ms · C++ ${t2 - t1} ms · ${if (same) "identical" else "differ"}"
            }
            // Blur preview (the first OpenGL step): a screen-size copy, CPU (as today) vs GPU.
            val pw = 2048; val ph = 1152
            val preview = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888).also { bm ->
                bm.setPixels(IntArray(pw * ph) { i -> art[(i / pw) * 15 / 8 * w + (i % pw) * 15 / 8] }, 0, pw, 0, 0, pw, ph)
            }
            // Each compared with an exact blur of the full preview (premultiplied, as it shows on screen).
            fun premulDiff(x: IntArray, y: IntArray): Double {
                var sum = 0L
                for (i in x.indices) {
                    val ax = x[i] ushr 24; val ay = y[i] ushr 24
                    sum += kotlin.math.abs(ax - ay)
                    for (shift in intArrayOf(0, 8, 16)) sum += kotlin.math.abs(((x[i] shr shift) and 255) * ax / 255 - ((y[i] shr shift) and 255) * ay / 255)
                }
                return sum / (x.size * 4.0)
            }
            val base = IntArray(pw * ph).also { preview.getPixels(it, 0, pw, 0, 0, pw, ph) }
            for (sigma in listOf(6f, 20f, 60f)) {
                val exact = base.copyOf().also { gaussianBlur(it, pw, ph, sigma) }
                t0 = clock()
                val factor = (sigma / 3f).toInt().coerceIn(1, 8)
                val small = Bitmap.createScaledBitmap(preview, pw / factor, ph / factor, true)
                val spx = IntArray(small.width * small.height)
                small.getPixels(spx, 0, small.width, 0, 0, small.width, small.height)
                gaussianBlur(spx, small.width, small.height, sigma / factor)
                small.setPixels(spx, 0, small.width, 0, 0, small.width, small.height)
                val cpu = Bitmap.createScaledBitmap(small, pw, ph, true)
                t1 = clock()
                val gpu = GpuFilters.blur(preview, sigma)
                t2 = clock()
                val c = IntArray(pw * ph).also { cpu.getPixels(it, 0, pw, 0, 0, pw, ph) }
                small.recycle(); cpu.recycle()
                if (gpu == null) { lines += "Blur σ${sigma.toInt()}: ${GpuFilters.problem ?: "GPU could not run"}"; continue }
                val g = IntArray(pw * ph).also { gpu.getPixels(it, 0, pw, 0, 0, pw, ph) }
                gpu.recycle()
                lines += String.format(java.util.Locale.US, "Blur σ%d: CPU %d ms (off by %.1f) · GPU %d ms (off by %.1f)",
                    sigma.toInt(), t1 - t0, premulDiff(c, exact), t2 - t1, premulDiff(g, exact))
            }
            preview.recycle()
            (if (allSame) "Same pixels from both engines (C++ parts).\n\n" else "The engines differ!\n\n") + lines.joinToString("\n")
        } catch (e: Throwable) { "Engine check failed: ${e.javaClass.simpleName} ${e.message}" }
        runOnUiThread {
            status.text = "Engine check done"
            AlertDialog.Builder(this).setTitle("Engine check · 4K").setMessage(report +
                "\n\nBlur: 2048×1152 preview; \"off by\" = average difference from an exact blur, out of 255.")
                .setPositiveButton("OK", null).show()
        }
    }.start()
}
