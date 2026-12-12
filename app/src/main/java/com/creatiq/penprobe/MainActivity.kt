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

private const val PAGE_SIZE = 24
private const val PICK_SKETCH = 17
private const val SAVE_EXPORT = 18
private const val PICK_BRUSH_FILE = 19
private const val CREATE_BRUSH_FILE = 20
private const val PICK_PHOTO = 21
private enum class ExportKind(val mime: String, val extension: String) {
    PNG("image/png", "png"),
    PROJECT("application/octet-stream", "creatiq"),
    PSD("image/vnd.adobe.photoshop", "psd")
}

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val layerTiming = LayerTiming()
    private val layerFrames = LayerFrameProbe()
    private val openFrames = LayerFrameProbe()
    private var lastOpenTiming: ProjectOpenTiming? = null
    private var benchmark: StressBenchmark? = null
    private var layersReadyMs = 0L
    private val coldComposite by lazy { ColdCompositeFile(File(cacheDir, "creatiq-lower-cache.bin")) }
    private lateinit var store: ProjectStore
    private lateinit var editor: LinearLayout
    private lateinit var gallery: LinearLayout
    private lateinit var drawing: PenCanvas
    private lateinit var status: TextView
    private lateinit var galleryStatus: TextView
    private lateinit var grid: GridView
    private lateinit var undo: Button
    private lateinit var redo: Button
    private lateinit var applySelection: Button
    private lateinit var selectionModeButton: Button
    private lateinit var selectionShapeButton: Button
    private lateinit var transformSelection: Button
    private lateinit var editorStrip: EditorStrip
    private lateinit var editorWorkspace: FrameLayout
    private var layerOverlay: FrameLayout? = null
    private var layerOptionsOverlay: View? = null
    /** Folders folded in the layers panel (not saved). */
    private val collapsedGroups = HashSet<Int>()
    private val layerThumbnailWorker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "Creatiq-layer-thumbnails")
    }
    private class ThumbnailSession {
        val cancelled = AtomicBoolean(false)
        val cache = LayerThumbnailCache<Bitmap>()
        var busy = false
    }
    private var thumbnailSession: ThumbnailSession? = null
    private var onLayerThumbnailReady: ((LayerThumbnailKey, Bitmap?) -> Unit)? = null
    private lateinit var selectionScroll: HorizontalScrollView
    private lateinit var rail: LinearLayout
    private lateinit var sizeSlider: VerticalToolSlider
    private lateinit var opacitySlider: VerticalToolSlider
    private lateinit var railColor: EditorIcon
    private var fillChip: TextView? = null
    private lateinit var maskDone: Button
    private var railShowing = true
    private lateinit var copySelection: Button
    private lateinit var selectionToolbar: LinearLayout
    private lateinit var opacityToolbar: LinearLayout
    private lateinit var layerOpacitySlider: SeekBar
    private lateinit var applyOpacity: Button
    private var editingOpacity = false
    private var pendingBrushFile: ByteArray? = null
    private var brushTip = BrushTip.INK
    private var customBrush: NamedBrush? = null
    private var customBrushes: List<NamedBrush> = emptyList()
    private val brushLabel get() = customBrush?.name ?: brushTip.label
    private var toolSettings = BrushSettings()
    private var activeInk = ArtistColor.from(DEFAULT_INK)
    private var previousInk = ArtistColor.from(Color.WHITE)
    private var colorPanel: ArtistColorPanel? = null
    private var colorTab = ColorTab.DISC
    private var harmonyMode = ColorHarmony.COMPLEMENTARY
    private lateinit var next: Button
    private lateinit var previous: Button
    private lateinit var newCanvas: Button
    private lateinit var importSketch: Button
    private lateinit var photo: Button
    private lateinit var gallerySelect: Button
    private lateinit var galleryOperations: Button
    private lateinit var galleryNormalBar: LinearLayout
    private lateinit var gallerySelectionBar: LinearLayout
    private var selectingCards = false
    private val selectedCards = linkedMapOf<String, Card>()
    private var queuedPhoto: Uri? = null
    private var activeProject: String? = null
    private var persistedActiveLayer: Int? = null
    private var hasEditor = false
    private var dirty = false
    /** Counts edits, so an autosave knows whether the drawing changed while it was writing. */
    private var editGeneration = 0L
    private var autosaving = false
    private var autosaveScheduled = false
    private val autosaveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val autosaveTask = Runnable { autosaveScheduled = false; runAutosave() }
    private var busy = false
    private var inGallery = true
    private var page = 0
    private var hasNext = false
    private var preparedExport: File? = null
    private var preparedPngTiming: PngPreparation? = null
    private var pngProgress: AlertDialog? = null
    private var pngStageLabel: TextView? = null
    private var queuedImport: Uri? = null

    private data class Card(val id: String, val title: String, val subtitle: String, val bitmap: Bitmap?)
    private data class GalleryPage(val page: Int, val count: Int, val warning: Boolean, val cards: List<Card>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BuildConfigInfo.version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        CrashLog.install(filesDir)
        pendingBrushFile = savedInstanceState?.getByteArray("pendingBrushFile")
        store = ProjectStore(filesDir)
        val preferences = getSharedPreferences("creatiq-tools", MODE_PRIVATE)
        customBrushes = BrushCatalog.decode(preferences.getString("brushCatalog", null))
        railShowing = preferences.getBoolean("editorRailShowing", true)
        activeInk = ArtistColor(preferences.getFloat("inkHue", activeInk.hue),
            preferences.getFloat("inkSaturation", activeInk.saturation),
            preferences.getFloat("inkBrightness", activeInk.brightness)).normalized()
        previousInk = ArtistColor.from(preferences.getInt("previousInk", Color.WHITE))
        colorTab = ColorTab.entries.firstOrNull { it.name == preferences.getString("colorTab", null) } ?: ColorTab.DISC
        harmonyMode = ColorHarmony.entries.firstOrNull { it.name == preferences.getString("harmonyMode", null) }
            ?: ColorHarmony.COMPLEMENTARY
        val lastNamed = preferences.getString("selectedBrushName", null)
        customBrush = customBrushes.firstOrNull { it.name == lastNamed }
        brushTip = customBrush?.base ?: BrushTip.fromId(preferences.getInt("brushTip", BrushTip.INK.id))
            ?.takeIf { it in BrushTip.choices || it.def != null } ?: BrushTip.INK
        toolSettings = BrushSettings(preferences.getInt("brushPx", 24),
            preferences.getInt("brushOpacity", 100), preferences.getInt("eraserPx", 64)).normalized()
        val container = FrameLayout(this).apply { setBackgroundColor(0xff17191e.toInt()) }
        editor = column()
        status = label("Creatiq • Draw with S Pen").apply {
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setPadding(dp(12), dp(7), dp(12), dp(2))
        }
        selectionToolbar = row()
        opacityToolbar = row().apply { visibility = View.GONE }
        drawing = PenCanvas(this) { _, _ -> }
        drawing.quickShape = preferences.getBoolean("quickShape", true)
        drawing.quickShapeDelayMs = preferences.getInt("quickShapeDelay", 650).coerceIn(300, 1500).toLong()
        drawing.onQuickShape = { shape ->
            status.text = "QuickShape: $shape · drag to resize and turn · another finger: perfect shape, 15° steps"
        }
        drawing.setBrushSettings(toolSettings)
        drawing.streamline = preferences.getInt("streamline", 0).coerceIn(0, 100)
        drawing.pressureCurve = PressureCurve.decode(preferences.getString("pressureCurve", null))
        drawing.fillThreshold = preferences.getInt("fillThreshold", 40).coerceIn(0, 100)
        drawing.fillThresholdChanged = { percent ->
            getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit().putInt("fillThreshold", percent).apply()
        }
        drawing.fillStatus = { message -> status.text = message }
        drawing.fillModeChanged = { on -> fillChip?.visibility = if (on) View.VISIBLE else View.GONE }
        drawing.colorPicked = { argb ->
            val picked = ArtistColor.from(argb)
            if (picked.argb != activeInk.argb) {
                previousInk = activeInk
                activeInk = picked
                drawing.setTool(drawing.erasing, activeInk.argb)
                updateColorChrome()
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
                    .putFloat("inkHue", activeInk.hue)
                    .putFloat("inkSaturation", activeInk.saturation)
                    .putFloat("inkBrightness", activeInk.brightness)
                    .putInt("previousInk", previousInk.argb)
                    .apply()
            }
            status.text = String.format(Locale.US, "Color picked · #%06X", argb and 0xffffff)
        }
        drawing.setTool(false, activeInk.argb)
        drawing.setBrushTip(brushTip, customBrush?.recipe ?: BrushRecipe.BASE)
        applySelection = button(selectionToolbar, "Apply") {
            if (drawing.applySelection()) status.text = "Selection updated"
            else status.text = "Not applied. Try a larger change or a smaller selection."
        }
        selectionShapeButton = button(selectionToolbar, "Shape") {
            AlertDialog.Builder(this).setTitle("Selection shape")
                .setItems(arrayOf("Rectangle", "Lasso")) { _, index ->
                    drawing.useSelectionShape(SelectionShape.entries[index])
                }.setNegativeButton("Cancel", null).show()
        }
        selectionModeButton = button(selectionToolbar, "New") {
            AlertDialog.Builder(this).setTitle("Selection mode")
                .setSingleChoiceItems(SelectionMode.entries.map { it.label }.toTypedArray(), drawing.selectionMode.ordinal) { dialog, index ->
                    dialog.dismiss()
                    if (!drawing.useSelectionMode(SelectionMode.entries[index])) {
                        status.text = "Apply or cancel the current transform first"
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        transformSelection = button(selectionToolbar, "Transform") { showSelectionTransform() }
        copySelection = button(selectionToolbar, "Copy to\nLayer") {
            val result = when {
                drawing.layerState.layers.size >= drawing.layerLimit ->
                    "No layer added: ${drawing.layerLimit} layers is the most this canvas size allows on this device."
                !drawing.canMoveSelection -> "Finish drawing a selection first."
                !drawing.canCopySelection -> "Apply or cancel the move, then select an area to copy."
                drawing.copySelectedArtwork() ->
                    "New layer: ${drawing.layerState.layer.name} (${drawing.layerState.layers.size}/${drawing.layerLimit})"
                else -> "No layer added: this copy exceeds the project limits."
            }
            status.text = result
            Toast.makeText(this, result, Toast.LENGTH_LONG).show()
        }.apply { contentDescription = "Copy to New Layer" }
        button(selectionToolbar, "Cancel") { drawing.cancelSelection() }
        drawing.selectionChanged = {
            status.text = if (!drawing.selecting) "Selection closed"
                else when (drawing.selectionMode) {
                    SelectionMode.ADD -> "Add · Draw another area, then choose Move"
                    SelectionMode.SUBTRACT -> "Subtract · Draw over the area to remove"
                    SelectionMode.MOVE -> "Drag inside to move · Use handles to transform"
                    SelectionMode.REPLACE -> if (drawing.canMoveSelection) "Drag inside to move · Use handles to transform"
                        else if (drawing.selectionShape == SelectionShape.LASSO) "Trace around the artwork"
                        else "Drag a rectangle over the artwork"
                }
            refreshButtons()
        }
        layerOpacitySlider = SeekBar(this).apply {
            max = 100
            contentDescription = "Active layer opacity"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (editingOpacity) previewLayerOpacity(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        opacityToolbar.addView(layerOpacitySlider, LinearLayout.LayoutParams(0, dp(48), 1f))
        applyOpacity = button(opacityToolbar, "Apply") { endLayerOpacity(true) }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(48))
        }
        button(opacityToolbar, "Cancel") { endLayerOpacity(false) }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(48))
        }
        drawing.layerLoadProgress = { done, total, ms ->
            if (!busy) status.text = if (done < total) "Loading layers · $done / $total"
                else if (total > 0) "$total layers ready · ${String.format(Locale.US, "%.1f", ms / 1000.0)} s"
                else status.text
        }
        drawing.bakeFinished = { name ->
            if (!busy && drawing.maskShade == null) status.text = "$name: strokes stored as pixels · no stroke limit"
        }
        drawing.historyChanged = {
            dirty = true
            editGeneration++
            scheduleAutosave()
            refreshButtons()
        }
        drawing.tapFeedback = { tap ->
            status.text = if (tap == CanvasTap.UNDO) "Undo · two-finger tap" else "Redo · three-finger tap"
        }
        bindEditorLayout()
        container.addView(editor, FrameLayout.LayoutParams(-1, -1))

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = 0xff202020.toInt()
        gallery = column().apply { setBackgroundColor(0xff202020.toInt()) }
        val header = row().apply {
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24), 0, dp(22), 0)
        }
        header.addView(label("").apply {
            text = SpannableString("Creatiq").apply {
                setSpan(ForegroundColorSpan(0xff54c7eb.toInt()), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, -2, 1f))
        newCanvas = galleryButton("+") { chooseCanvasSize() }.apply {
            textSize = 31f
            contentDescription = "New canvas"
            background = gallerySurface(0xff171717.toInt(), 28, 0xff3b3b3b.toInt())
        }
        header.addView(newCanvas, LinearLayout.LayoutParams(dp(56), dp(56)))
        gallery.addView(header, LinearLayout.LayoutParams(-1, dp(76)))

        galleryStatus = label("").apply {
            setTextColor(0xffc3c3c3.toInt())
            setPadding(dp(18), dp(6), dp(18), dp(4))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
            visibility = View.GONE
        }
        gallery.addView(galleryStatus)
        grid = GridView(this).apply {
            updateGalleryColumns(this)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(8)
            verticalSpacing = dp(14)
            setPadding(dp(14), dp(20), dp(14), dp(12))
            clipToPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
        }
        gallery.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        val pager = row()
        previous = button(pager, "Previous") { showGallery(page - 1, keepSelection = true) }
        next = button(pager, "Next") { showGallery(page + 1, keepSelection = true) }
        gallery.addView(pager)

        galleryNormalBar = galleryPill().apply {
            gallerySelect = galleryAction(this, "Select") { setGallerySelection(true) }
            importSketch = galleryAction(this, "Import") { pickGalleryFile(false) }.apply {
                contentDescription = "Import editable Creatiq project"
            }
            photo = galleryAction(this, "Photo") { pickGalleryFile(true) }.apply {
                contentDescription = "Create canvas from photo"
            }
        }
        gallerySelectionBar = galleryPill().apply {
            galleryOperations = galleryAction(this, "0 selected") { showGalleryActions() }.apply { minWidth = dp(126) }
            galleryAction(this, "Done") { if (!busy) setGallerySelection(false) }
        }
        val footer = row().apply { setPadding(dp(12), dp(4), dp(18), dp(12)) }
        footer.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        for (bar in listOf(galleryNormalBar, gallerySelectionBar)) {
            footer.addView(bar, LinearLayout.LayoutParams(-2, dp(52)))
        }
        gallery.addView(footer)
        container.addView(gallery, FrameLayout.LayoutParams(-1, -1))

        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            container.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        setContentView(container)
        preparedExport = savedInstanceState?.getString("pendingExportName")
            ?.takeIf { it.matches(Regex("creatiq-export-[A-Za-z0-9_-]+[.]tmp")) }
            ?.let { File(cacheDir, it) }
        preparedPngTiming = if (preparedExport != null)
            PngPreparation.unpack(savedInstanceState?.getLongArray("preparedPngTiming"),
                savedInstanceState?.getString("preparedPngDetails")) else null
        if (preparedExport == null) showGallery(0)
        else {
            editor.visibility = View.INVISIBLE
            setBusy(true)
        }
    }

    private fun bindEditorLayout() {
        editor.setBackgroundColor(0xff202020.toInt())
        editorStrip = EditorStrip(this, ::onEditorTool)
        colorDragSource(editorStrip[EditorTool.COLOR])
        editor.addView(editorStrip, LinearLayout.LayoutParams(-1, dp(56)))
        val workspace = FrameLayout(this).also { editorWorkspace = it }
        workspace.addView(drawing, FrameLayout.LayoutParams(-1, -1))
        editor.addView(workspace, LinearLayout.LayoutParams(-1, 0, 1f))

        rail = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(5), dp(9), dp(5), dp(5))
            background = galleryShape(0xf02a2a2a.toInt(), 22)
        }
        sizeSlider = VerticalToolSlider(this, "Brush size")
        opacitySlider = VerticalToolSlider(this, "Brush opacity")
        railColor = EditorIcon(this, null, null, "Color", square = true).apply {
            setOnClickListener { chooseColor() }
        }
        rail.addView(sizeSlider, LinearLayout.LayoutParams(dp(34), dp(110)))
        rail.addView(railColor, LinearLayout.LayoutParams(dp(34), dp(36)))
        colorDragSource(railColor)
        fillChip = TextView(this).apply {
            text = "Continue filling  ✕"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = galleryShape(0xf02f80ff.toInt(), 18)
            visibility = View.GONE
            setOnClickListener { drawing.exitFillMode() }
        }
        workspace.addView(fillChip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(40)
        })
        rail.addView(opacitySlider, LinearLayout.LayoutParams(dp(34), dp(110)))
        undo = railButton("↶", "Undo") { drawing.undo() }
        redo = railButton("↷", "Redo") { drawing.redo() }
        workspace.addView(rail, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(7)
        })
        workspace.addOnLayoutChangeListener { _, _, t, _, b, _, oldTop, _, oldBottom ->
            if (b - t != oldBottom - oldTop && b > t) {
                val height = ((b - t - dp(150)) / 2).coerceIn(dp(46), dp(112))
                for (slider in listOf(sizeSlider, opacitySlider)) {
                    if (slider.layoutParams.height != height) {
                        slider.layoutParams = slider.layoutParams.apply { this.height = height }
                    }
                }
            }
        }
        setupRailSlider(sizeSlider.seek, true)
        setupRailSlider(opacitySlider.seek, false)

        val bottom = column()
        selectionScroll = HorizontalScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xf0191919.toInt())
        }
        for (n in 0 until selectionToolbar.childCount) {
            val child = selectionToolbar.getChildAt(n)
            child.layoutParams = LinearLayout.LayoutParams(dp(if (child == copySelection) 86 else 66), dp(48))
        }
        selectionScroll.addView(selectionToolbar, FrameLayout.LayoutParams(-2, -2))
        bottom.addView(selectionScroll, LinearLayout.LayoutParams(-1, -2))
        opacityToolbar.setBackgroundColor(0xf0191919.toInt())
        bottom.addView(opacityToolbar, LinearLayout.LayoutParams(-1, -2))
        workspace.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        status.setPadding(dp(9), dp(5), dp(9), dp(5))
        status.setTextColor(0xffeeeeee.toInt())
        status.textSize = 12f
        status.ellipsize = TextUtils.TruncateAt.END
        status.background = galleryShape(0xd7222222.toInt(), 10)
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val hideNotice = Runnable { status.visibility = View.GONE }
        status.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                status.removeCallbacks(hideNotice)
                status.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (!s.isNullOrEmpty()) status.postDelayed(hideNotice, 2800L)
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        status.visibility = View.GONE
        workspace.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP).apply {
            setMargins(dp(9), dp(7), dp(9), 0)
        })
        maskDone = galleryButton("Done Mask") { leaveEditorMask() }.apply {
            textSize = 12f
            background = gallerySurface(0xf02a2a2a.toInt(), 14, 0xff4889d3.toInt())
        }
        workspace.addView(maskDone, FrameLayout.LayoutParams(-2, dp(44), Gravity.RIGHT or Gravity.TOP).apply {
            setMargins(dp(9), dp(7), dp(9), 0)
        })
    }

    private fun railButton(glyph: String, title: String, run: () -> Unit) = galleryButton(glyph, run).apply {
        setPadding(0, 0, 0, 0)
        textSize = 23f
        contentDescription = title
        tooltipText = title
        rail.addView(this, LinearLayout.LayoutParams(dp(44), dp(44)))
    }

    private val saveToolSettings = Runnable {
        getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
            .putInt("brushPx", toolSettings.diameter)
            .putInt("brushOpacity", toolSettings.opacity)
            .putInt("eraserPx", toolSettings.eraserDiameter).apply()
    }

    private fun setupRailSlider(bar: SeekBar, size: Boolean) {
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(view: SeekBar) { drawing.completeCurrentStroke() }
            override fun onStopTrackingTouch(view: SeekBar) {
                view.removeCallbacks(saveToolSettings)
                saveToolSettings.run()
            }
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val value = progress + 1
                val erase = drawing.erasing && drawing.maskShade == null
                toolSettings = when {
                    !size -> toolSettings.copy(opacity = value)
                    erase -> toolSettings.copy(eraserDiameter = value)
                    else -> toolSettings.copy(diameter = value)
                }
                drawing.setBrushSettings(toolSettings)
                status.text = if (size) (if (erase) "Eraser size · " else "Brush size · ") + "${value}px"
                    else "Brush opacity · ${value}%"
                view.removeCallbacks(saveToolSettings)
                view.postDelayed(saveToolSettings, 260L)
            }
        })
    }

    private fun editorColor() = when (drawing.maskShade) {
        MaskShade.BLACK -> Color.BLACK
        MaskShade.GRAY -> 0xff808080.toInt()
        MaskShade.WHITE -> Color.WHITE
        null -> activeInk.argb
    }

    private fun leaveEditorMask() {
        drawing.leaveMask()
        drawing.setTool(false, activeInk.argb)
        status.text = "Drawing on artwork"
        refreshButtons()
    }

    /** Drag the current color out of [view] onto the canvas to fill an area (ColorDrop). A tap still opens colors. */
    private fun colorDragSource(view: View) {
        var downX = 0f
        var downY = 0f
        var dragging = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 1.5f
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false; false }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && Math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble()) > slop &&
                        drawing.colorDragStart(e.rawX, e.rawY, activeInk.argb)) {
                        dragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        v.isPressed = false
                        v.cancelLongPress()
                        colorPanel?.close()
                        closeLayersPanel()
                    }
                    if (dragging) drawing.colorDragMove(e.rawX, e.rawY)
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        drawing.colorDragEnd(e.rawX, e.rawY, cancel = e.actionMasked == MotionEvent.ACTION_CANCEL)
                        dragging = false
                        v.isPressed = false
                        true
                    } else false
                }
                else -> dragging
            }
        }
    }

    private fun onEditorTool(action: EditorTool) {
        if (busy) return
        if (action != EditorTool.COLOR && action != EditorTool.SIZE_OPACITY) drawing.exitFillMode()
        if (action != EditorTool.ADJUSTMENTS && action != EditorTool.SIZE_OPACITY && adjustDock != null) closeAdjustDock(apply = true)
        if (action != EditorTool.LAYERS) closeLayersPanel()
        if (action != EditorTool.BRUSH) closeBrushLibrary()
        if (action != EditorTool.COLOR) colorPanel?.close()
        when (action) {
            EditorTool.GALLERY -> saveAndReturnToGallery()
            EditorTool.ACTIONS -> showEditorActions()
            EditorTool.COLOR -> chooseColor()
            EditorTool.LAYERS -> showLayers()
            EditorTool.SIZE_OPACITY -> {
                railShowing = !railShowing
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
                    .putBoolean("editorRailShowing", railShowing).apply()
                refreshButtons()
            }
            EditorTool.BRUSH -> when {
                drawing.smudging -> { drawing.setSmudge(false); status.text = "Brush"; refreshButtons() }
                drawing.maskShade != null -> leaveEditorMask()
                drawing.erasing -> {
                    drawing.setTool(false, activeInk.argb)
                    refreshButtons()
                }
                else -> selectBrushTip()
            }
            EditorTool.ERASER -> {
                drawing.setSmudge(false)
                drawing.setTool(true, activeInk.argb)
                refreshButtons()
            }
            EditorTool.SELECTION -> if (drawing.selecting) drawing.cancelSelection() else chooseSelectionShape()
            EditorTool.TRANSFORM -> when {
                drawing.canMoveSelection -> showSelectionTransform()
                drawing.selecting -> status.text = "Select an area first, then tap Transform"
                else -> chooseSelectionShape(forTransform = true)
            }
            EditorTool.ADJUSTMENTS -> if (adjustDock != null) closeAdjustDock(apply = true) else showAdjustDock()
            EditorTool.SMUDGE -> {
                // A third tool next to brush and eraser; size and opacity (= strength) come from the sliders.
                if (drawing.erasing) drawing.setTool(false, activeInk.argb)
                drawing.setSmudge(!drawing.smudging)
                status.text = if (drawing.smudging) "Smudge · drag to blend · opacity sets the strength" else "Brush"
                refreshButtons()
            }
        }
    }

    // ---- Adjustments dock (bottom): choose a tool, tune it above the dock, Apply or Cancel. ----
    private var adjustDock: View? = null
    private var adjustControls: View? = null
    private val adjustTiles = ArrayList<AdjustTile>()
    private var adjustMain: SeekBar? = null

    private fun showAdjustDock() {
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
            adjustMain = null
            adjustTiles.forEach { it.isSelected = false; it.invalidate() }
        }
        drawing.adjustDragged = { fraction ->
            adjustMain?.let { it.progress = (it.progress + fraction * it.max).roundToInt().coerceIn(0, it.max) }
        }
        status.text = "Adjustments · choose a tool"
        refreshButtons()
    }

    private fun closeAdjustDock(apply: Boolean) {
        val finish = {
            adjustControls?.let { editorWorkspace.removeView(it) }
            adjustControls = null
            adjustMain = null
            adjustDock?.let { editorWorkspace.removeView(it) }
            adjustDock = null
            refreshButtons()
        }
        if (apply && drawing.adjusting) applyAdjust { finish() } else { drawing.cancelAdjust(); finish() }
    }

    private fun applyAdjust(then: () -> Unit = {}) {
        if (!drawing.adjusting) return then()
        status.text = "Applying…"
        drawing.applyAdjust { message ->
            if (message.isNotEmpty()) status.text = message
            adjustControls?.let { editorWorkspace.removeView(it) }
            adjustControls = null
            adjustMain = null
            adjustTiles.forEach { it.isSelected = false; it.invalidate() }
            refreshButtons()
            then()
        }
    }

    private fun chooseAdjust(kind: AdjustKind) {
        if (drawing.adjustBusy) return
        if (drawing.adjusting) drawing.cancelAdjust()
        drawing.beginAdjust(kind)?.let { reason ->
            Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
            return
        }
        adjustTiles.forEach { it.isSelected = it.kind == kind; it.invalidate() }
        adjustControls?.let { editorWorkspace.removeView(it) }
        val panel = column().apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = galleryShape(0xf0161a20.toInt(), 22, 0xff2c333d.toInt())
            elevation = dp(10).toFloat()
            isClickable = true
        }
        val sliders = ArrayList<Pair<SeekBar, Int>>()
        var curvesReset: (() -> Unit)? = null
        drawing.adjustDraggedFrom = { _, _ -> }
        drawing.adjustDragDoc = { _, _, _, _ -> }
        drawing.adjustTapped = { _, _ -> }
        fun slider(name: String, min: Int, max: Int, suffix: String, changed: () -> Unit): SeekBar {
            val title = label("$name · 0$suffix").apply { textSize = 12f }
            panel.addView(title)
            val bar = SeekBar(this).apply {
                this.max = max - min
                progress = -min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(b: SeekBar) { adjustMain = b }
                    override fun onStopTrackingTouch(b: SeekBar) = Unit
                    override fun onProgressChanged(b: SeekBar, value: Int, fromUser: Boolean) {
                        title.text = "$name · ${value + min}$suffix"
                        status.text = "${kind.label} · $name ${value + min}$suffix"
                        changed()
                    }
                })
            }
            sliders += bar to min
            panel.addView(bar, LinearLayout.LayoutParams(-1, dp(36)))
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
                hue = slider("Hue", -180, 180, "°") { update() }
                sat = slider("Saturation", -100, 100, "%") { update() }
                bright = slider("Brightness", -100, 100, "%") { update() }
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
                cr = slider("Cyan ↔ Red", -100, 100, "") { update() }
                mg = slider("Magenta ↔ Green", -100, 100, "") { update() }
                yb = slider("Yellow ↔ Blue", -100, 100, "") { update() }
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
                        brushTitle.text = "Pencil size · $value%"
                        drawing.setPencilSize(value.toFloat())
                    }
                })
            }
            drawing.setPencilSize(35f)
            lateinit var layerButton: Button
            lateinit var pencilButton: Button
            fun pick(pencil: Boolean) {
                drawing.setAdjustPencil(pencil)
                layerButton.alpha = if (pencil) .55f else 1f
                pencilButton.alpha = if (pencil) 1f else .55f
                val shown = if (pencil) View.VISIBLE else View.GONE
                pencilRow.visibility = shown; brushTitle.visibility = shown; brush.visibility = shown
                status.text = if (pencil) "${kind.label} · Pencil: paint where it applies" else "${kind.label} · whole layer"
            }
            layerButton = button(modeRow, "Layer") { pick(false) }
            pencilButton = button(modeRow, "Pencil") { pick(true) }.also { it.alpha = .55f }
            button(pencilRow, "Clear painting") { drawing.clearPencil() }
            if (kind == AdjustKind.CLONE) {
                // Clone is always painted: no Layer/Pencil choice.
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
                panel.addView(modeRow, 0)
                panel.addView(brushTitle, 1)
                panel.addView(brush, 2, LinearLayout.LayoutParams(-1, dp(36)))
                panel.addView(pencilRow, 3)
            }
        }
        val buttons = row()
        button(buttons, "Reset") {
            sliders.forEach { (bar, min) -> bar.progress = -min }
            curvesReset?.invoke()
        }
        button(buttons, "Cancel") {
            drawing.cancelAdjust()
            adjustControls?.let { editorWorkspace.removeView(it) }
            adjustControls = null
            adjustMain = null
            adjustTiles.forEach { it.isSelected = false; it.invalidate() }
            status.text = "${kind.label} cancelled"
        }
        button(buttons, "Apply") { applyAdjust() }
        panel.addView(buttons)
        panel.addView(label(when (kind) {
            AdjustKind.CURVES -> "Touch the curve to add a point · drag a point out to remove it · hold the canvas to compare"
            AdjustKind.MOTION -> "Drag across the canvas: the direction sets the angle, the length the amount · hold to compare"
            AdjustKind.PERSPECTIVE -> "Tap the canvas to place the focal point · slide to change the amount · hold to compare"
            AdjustKind.GRADIENT -> "Tap the bar to add a stop · drag a stop down to remove it · hold the canvas to compare"
            AdjustKind.CHROMATIC -> "Perspective: tap the canvas to place the focal point · slide to change the amount · hold to compare"
            AdjustKind.LIQUIFY -> "Paint on the canvas with the pen or a finger · two fingers move the canvas · Reset undoes the warp"
            AdjustKind.CLONE -> "Tap (or hold) to set the source, then paint elsewhere to copy it · hold again for a new source"
            AdjustKind.FILL -> "Drag on the canvas from where the color starts to where it ends · hold to compare"
            AdjustKind.HSL -> "Slide across the canvas to change the last slider · hold to compare"
            else -> "Slide across the canvas to change the amount · hold to compare"
        }).apply {
            textSize = 11f
            setTextColor(0xff9aa4b2.toInt())
        })
        editorWorkspace.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(10) + dp(86) + dp(8)
        })
        adjustControls = panel
        status.text = "${kind.label} · ${drawing.layerState.layer.name}"
    }

    private fun chooseSelectionShape(forTransform: Boolean = false) {
        AlertDialog.Builder(this)
            .setTitle(if (forTransform) "Select an area to transform" else "Selection")
            .setItems(arrayOf("Rectangle", "Lasso")) { _, index ->
                if (!drawing.startSelection(SelectionShape.entries[index])) {
                    status.text = "Select a visible layer with artwork"
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showEditorActions() {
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

    private fun showQuickShapeSettings() {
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
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
                    .putBoolean("quickShape", drawing.quickShape)
                    .putInt("quickShapeDelay", drawing.quickShapeDelayMs.toInt()).apply()
                status.text = if (drawing.quickShape) "QuickShape on · hold ${"%.2f".format(Locale.US, drawing.quickShapeDelayMs / 1000f)} s"
                    else "QuickShape off"
            }.show()
    }

    private fun showTextTool() {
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

    private fun chooseSymmetry() {
        val modes = Symmetry.entries
        AlertDialog.Builder(this).setTitle("Symmetry")
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(drawing.symmetry)) { dialog, which ->
                drawing.symmetry = modes[which]
                status.text = if (modes[which] == Symmetry.OFF) "Symmetry off"
                    else "Symmetry: ${modes[which].label} · strokes repeat around the canvas centre"
                dialog.dismiss()
            }.setNegativeButton("Close", null).show()
    }

    private fun closeLayerOptions(): Boolean {
        val options = layerOptionsOverlay ?: return false
        layerOverlay?.removeView(options)
        layerOptionsOverlay = null
        return true
    }

    private fun closeLayersPanel() {
        val layerPanel = layerOverlay ?: return
        closeLayerOptions()
        layerOverlay = null
        editorWorkspace.removeView(layerPanel)
        onLayerThumbnailReady = null
        editorStrip[EditorTool.LAYERS].isSelected = false
        editorStrip[EditorTool.LAYERS].invalidate()
    }

    private fun resetLayerThumbnails() {
        closeLayersPanel()
        thumbnailSession?.cancelled?.set(true)
        thumbnailSession?.cache?.clear()
        thumbnailSession = null
    }

    private fun queueLayerThumbnails(width: Float, height: Float) {
        val session = thumbnailSession ?: return
        if (session.busy || layerOverlay == null) return
        val requests = session.cache.missing(drawing.layerState.layers.asReversed())
        if (requests.isEmpty()) return
        session.busy = true
        layerThumbnailWorker.execute {
            for ((key, layer) in requests) {
                if (session.cancelled.get()) break
                val bitmap = runCatching {
                    layerPanelPreview(width, height, layer, session.cancelled::get)
                }.getOrNull()
                runOnUiThread {
                    if (thumbnailSession === session && !isDestroyed &&
                        session.cache.publish(key, bitmap, drawing.layerState.layers)) {
                        onLayerThumbnailReady?.invoke(key, bitmap)
                    } else {
                        // This result was never handed to a view.
                        bitmap?.recycle()
                    }
                }
            }
            runOnUiThread {
                if (thumbnailSession === session && !isDestroyed) {
                    session.busy = false
                    queueLayerThumbnails(width, height)
                }
            }
        }
    }

    private fun showLayers() {
        if (layerOverlay != null) { closeLayersPanel(); return }
        val doc = drawing.snapshot() ?: return
        val workspaceWidth = editorWorkspace.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val workspaceHeight = editorWorkspace.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val panelWidth = (workspaceWidth - dp(14)).coerceIn(1, dp(384))
        val verticalLimit = (workspaceHeight - dp(146)).coerceIn(dp(58), dp(386))
        val rowHeight = dp(64)
        val rowSpacing = dp(6)
        val overlay = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setOnClickListener { if (!closeLayerOptions()) closeLayersPanel() }
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val body = column().apply {
            isClickable = true
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = galleryShape(0xff20252d.toInt(), 24, 0xff3b4350.toInt())
            elevation = dp(8).toFloat()
            setPadding(dp(10), dp(7), dp(10), dp(10))
        }
        overlay.addView(body, FrameLayout.LayoutParams(panelWidth, -2, Gravity.TOP or Gravity.RIGHT).apply {
            topMargin = dp(4)
            rightMargin = dp(4)
        })
        val header = row().apply { setPadding(dp(3), 0, 0, dp(6)) }
        val glyph = LayerPanelGlyph(this, LayerGlyph.STACK).apply {
            background = galleryShape(0xff293d55.toInt(), 12)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(glyph, LinearLayout.LayoutParams(dp(36), dp(36)))
        val heading = galleryButton("Layers  ⌄") { closeLayerOptions(); showLayerDiagnostics() }.apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            textSize = 21f
            contentDescription = "Layers menu: diagnostics"
        }
        header.addView(heading, LinearLayout.LayoutParams(0, dp(46), 1f))
        val add = galleryButton("+") {}.apply {
            textSize = 26f
            setPadding(0, 0, 0, 0)
            contentDescription = "Add layer"
        }
        header.addView(add, LinearLayout.LayoutParams(dp(44), dp(44)))
        body.addView(header)

        val layerList = column()
        val scroll = ScrollView(this).apply {
            addView(FrameLayout(this@MainActivity).apply { addView(layerList, FrameLayout.LayoutParams(-1, -2)) })
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        body.addView(scroll, LinearLayout.LayoutParams(-1, rowHeight + rowSpacing))
        val backgroundRow = row().apply {
            setPadding(dp(5), dp(3), dp(5), dp(3))
            background = galleryShape(0xff272d36.toInt(), 16, 0xff3b4350.toInt())
        }
        backgroundRow.addView(View(this).apply {
            background = galleryShape(Color.WHITE, 10, 0xffa9b2c1.toInt())
        }, LinearLayout.LayoutParams(dp(80), dp(38)))
        backgroundRow.addView(label("Background color").apply {
            setPadding(dp(12), 0, 0, 0)
            setTextColor(0xffd1d6de.toInt())
            contentDescription = "White canvas background, read only"
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(backgroundRow, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(3) })
        val session = thumbnailSession ?: ThumbnailSession().also { thumbnailSession = it }
        val thumbViews = HashMap<LayerThumbnailKey, MutableList<ImageView>>()
        val updateRowSelection = HashMap<Int, () -> Unit>()
        var revealed: LayerSwipeRow? = null
        lateinit var redraw: () -> Unit

        // ---- Selecting several layers: swipe right on rows; the active layer is always included. ----
        val selected = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SketchLayer, Boolean>())
        fun selectedIndices(): List<Int> {
            val state = drawing.layerState
            if (selected.isEmpty()) return listOf(state.active)
            return state.layers.indices.filter { state.layers[it] in selected || it == state.active }
        }
        val selectionBar = row().apply {
            setPadding(dp(8), 0, dp(4), 0)
            background = galleryShape(0xff1d3550.toInt(), 14, 0xff5aa9ff.toInt())
            visibility = View.GONE
        }
        val selectionCount = label("").apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
        selectionBar.addView(selectionCount, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(selectionBar, 1, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(6) })
        fun barButton(text: String, tint: Int, run: () -> Unit) {
            selectionBar.addView(galleryButton(text) { run() }.apply {
                textSize = 13f
                setPadding(dp(10), 0, dp(10), 0)
                background = gallerySurface(tint, 10)
            }, LinearLayout.LayoutParams(-2, dp(36)).apply { leftMargin = dp(4) })
        }
        barButton("Group", 0xff087bf2.toInt()) {
            val chosen = selectedIndices()
            if (drawing.groupLayers(chosen)) {
                selected.clear()
                status.text = "${drawing.layerState.layer.group?.name ?: "Group"} · ${chosen.size} layers"
                refreshButtons()
            } else Toast.makeText(this, "These layers can't be grouped here", Toast.LENGTH_SHORT).show()
            redraw()
        }
        barButton("Merge", 0xff6a4fd8.toInt()) {
            val chosen = selectedIndices()
            if (chosen.size < 2) {
                Toast.makeText(this, "Select at least two layers", Toast.LENGTH_SHORT).show()
                return@barButton
            }
            status.text = "Merging ${chosen.size} layers…"
            drawing.mergeLayers(chosen, down = false) { message ->
                selected.clear()
                status.text = message
                refreshButtons()
                redraw()
            }
        }
        barButton("Delete", 0xffed4146.toInt()) {
            val chosen = selectedIndices()
            if (chosen.size >= drawing.layerState.layers.size) {
                Toast.makeText(this, "At least one layer must remain", Toast.LENGTH_SHORT).show()
                return@barButton
            }
            AlertDialog.Builder(this).setTitle("Delete ${chosen.size} layers?")
                .setMessage("You can undo this.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    if (drawing.deleteLayers(chosen)) { selected.clear(); refreshButtons(); redraw() }
                }.show()
        }
        barButton("✕", 0xff39424f.toInt()) { selected.clear(); redraw() }
        fun updateSelectionBar() {
            val live = drawing.layerState.layers
            selected.removeIf { s -> live.none { it === s } }
            val n = selectedIndices().size
            selectionBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
            selectionCount.text = "$n selected"
        }

        // ---- Drag and drop: touch and hold a layer or folder, slide it, let go. ----
        /** Panel rows top to bottom, matching layerList's children: a folder header is -(id), a layer its index. */
        val rowIds = ArrayList<Int>()
        val dropLine = View(this).apply {
            background = galleryShape(0xff2f80ff.toInt(), 2)
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }
        (layerList.parent as FrameLayout).addView(dropLine, FrameLayout.LayoutParams(-1, dp(4)))
        class Drag(val owner: View, val row: View, val ranges: List<IntRange>, val folder: Int,
                   val startRawY: Float, val startScroll: Int) {
            var lastRawY = startRawY
            var below = Int.MIN_VALUE
            var group: LayerGroup? = null
            val dimmed = ArrayList<View>()
        }
        var drag: Drag? = null
        var downRawY = 0f
        fun dragMoved(d: Drag) {
            d.row.translationY = d.lastRawY - d.startRawY + (scroll.scrollY - d.startScroll)
            val at = IntArray(2).also { layerList.getLocationOnScreen(it) }
            val y = d.lastRawY - at[1]
            val state = drawing.layerState
            fun inUnit(id: Int) = if (id >= 0) d.ranges.any { id in it } else -id == d.folder
            val candidates = (0 until layerList.childCount).filter { !inUnit(rowIds[it]) }
            var slot = candidates.size
            for ((k, child) in candidates.withIndex()) {
                val v = layerList.getChildAt(child)
                if (y < v.top + v.height / 2f) { slot = k; break }
            }
            val aboveId = candidates.getOrNull(slot - 1)?.let { rowIds[it] }
            val belowId = candidates.getOrNull(slot)?.let { rowIds[it] }
            // Directly above the row beneath; a folder header stands for its top layer.
            d.below = when {
                belowId == null -> -1
                belowId >= 0 -> belowId
                else -> state.layers.indexOfLast { it.group?.id == -belowId }
            }
            // The slot belongs to the folder of the row above it.
            d.group = when {
                aboveId == null -> null
                aboveId < 0 -> state.layers.firstOrNull { it.group?.id == -aboveId }?.group
                else -> state.layers.getOrNull(aboveId)?.group
            }
            val valid = d.folder == 0 || d.group == null
            val lineY = candidates.getOrNull(slot)?.let { layerList.getChildAt(it).top - rowSpacing / 2f - dp(2) }
                ?: candidates.lastOrNull()?.let { layerList.getChildAt(it).bottom + dp(1).toFloat() } ?: 0f
            dropLine.translationY = lineY
            dropLine.translationX = if (d.group != null && d.folder == 0) dp(20).toFloat() else 0f
            dropLine.visibility = if (valid) View.VISIBLE else View.GONE
        }

        val edgeScroll = object : Runnable {
            override fun run() {
                val d = drag ?: return
                val at = IntArray(2).also { scroll.getLocationOnScreen(it) }
                val edge = dp(44)
                val step = when {
                    d.lastRawY < at[1] + edge -> -dp(10)
                    d.lastRawY > at[1] + scroll.height - edge -> dp(10)
                    else -> 0
                }
                if (step != 0) { scroll.scrollBy(0, step); dragMoved(d) }
                scroll.postOnAnimation(this)
            }
        }

        fun endDrag(drop: Boolean) {
            val d = drag ?: return
            drag = null
            scroll.removeCallbacks(edgeScroll)
            dropLine.visibility = View.GONE
            d.row.animate().cancel()
            d.row.translationY = 0f
            d.row.scaleX = 1f; d.row.scaleY = 1f
            d.row.elevation = 0f
            d.dimmed.forEach { it.alpha = 1f }
            d.owner.isPressed = false
            if (drop && d.below != Int.MIN_VALUE && (d.folder == 0 || d.group == null)) {
                val moved = drawing.moveLayerUnits(d.ranges, d.below, d.group, setGroup = d.folder == 0)
                if (moved) { refreshButtons(); selected.clear() }
            }
            redraw()
        }

        /** Touches on a row's parts: while that row is being dragged, they move it. */
        fun dragAware(view: View, event: MotionEvent): Boolean {
            val d = drag
            if (d == null || d.owner !== view) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) downRawY = event.rawY
                return false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> { d.lastRawY = event.rawY; dragMoved(d) }
                MotionEvent.ACTION_UP -> endDrag(true)
                MotionEvent.ACTION_CANCEL -> endDrag(false)
            }
            return true
        }

        fun startDrag(owner: View, row: View, rowId: Int): Boolean {
            if (drag != null) return false
            closeLayerOptions()
            revealed?.close()
            val state = drawing.layerState
            val ranges: List<IntRange>
            var folder = 0
            if (rowId >= 0) {
                val layer = state.layers.getOrNull(rowId) ?: return false
                val chosen = selectedIndices()
                ranges = when {
                    // Dragging a selected layer (or the active one while others are selected) moves them all.
                    chosen.size > 1 && rowId in chosen -> drawing.layerBlocks(chosen)
                    layer.clipped -> listOf(rowId..rowId)
                    else -> drawing.layerBlocks(listOf(rowId))
                }
            } else {
                folder = -rowId
                val run = state.layers.indices.filter { state.layers[it].group?.id == folder }
                if (run.isEmpty()) return false
                ranges = listOf(run.first()..run.last())
            }
            val d = Drag(owner, row, ranges, folder, downRawY, scroll.scrollY)
            for (i in 0 until layerList.childCount) {
                val id = rowIds[i]
                val mine = if (id >= 0) ranges.any { id in it } else -id == folder
                if (mine && layerList.getChildAt(i) !== row) {
                    d.dimmed += layerList.getChildAt(i)
                    layerList.getChildAt(i).alpha = .3f
                }
            }
            drag = d
            owner.parent?.requestDisallowInterceptTouchEvent(true)
            owner.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            row.elevation = dp(10).toFloat()
            row.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
            scroll.postOnAnimation(edgeScroll)
            dragMoved(d)
            return true
        }

        fun bindLayerTap(view: View, click: (Long) -> Unit) {
            var releaseMs = -1L
            view.setOnTouchListener { v, event ->
                if (dragAware(v, event)) return@setOnTouchListener true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL -> releaseMs = -1L
                    MotionEvent.ACTION_UP -> releaseMs = event.eventTime
                }
                false
            }
            view.setOnClickListener {
                val now = SystemClock.uptimeMillis()
                val tap = releaseMs.takeIf { it >= 0 && now - it in 0..10_000L } ?: now
                releaseMs = -1L
                click(tap)
            }
        }

        fun timeLayerAction(action: LayerAction, layer: SketchLayer, tapMs: Long,
                            update: () -> LayerRebuildTiming?, refresh: () -> Unit) {
            val start = SystemClock.elapsedRealtimeNanos()
            val rebuild = update()
            val canvasFinished = SystemClock.elapsedRealtimeNanos()
            refresh()
            val controlsFinished = SystemClock.elapsedRealtimeNanos()
            val frames = LayerResponseFrames()
            layerTiming.record(LayerTimingSample(action, layer.name, drawing.layerState.layers.size,
                canvasFinished - start, controlsFinished - canvasFinished, rebuild, frames))
            layerFrames.arm(tapMs, frames, drawing, body)
        }

        val headerHeight = dp(46)
        /** Panel rows top to bottom: a folder header is -(id), a layer is its index. */
        fun panelRows(state: LayerState): List<Int> = buildList {
            for (index in state.layers.indices.reversed()) {
                val g = state.layers[index].group
                if (g != null && (index == state.layers.lastIndex || state.layers[index + 1].group?.id != g.id)) add(-g.id)
                if (g == null || g.id !in collapsedGroups) add(index)
            }
        }
        fun rowsHeight(rows: List<Int>) = rows.sumOf { (if (it < 0) headerHeight else rowHeight) + rowSpacing }

        fun updateCapacity() {
            val n = drawing.layerState.layers.size
            add.isEnabled = n < drawing.layerLimit
            add.contentDescription = if (add.isEnabled) "Add layer, $n of ${drawing.layerLimit} used" else "Layer limit reached"
            add.background = gallerySurface(if (add.isEnabled) 0xff087bf2.toInt() else 0xff424853.toInt(), 13)
            val target = rowsHeight(panelRows(drawing.layerState)).coerceAtMost(verticalLimit)
            if (scroll.layoutParams.height != target) scroll.layoutParams = scroll.layoutParams.apply { height = target }
        }

        fun scrollToActive() {
            val state = drawing.layerState
            val rows = panelRows(state)
            var pos = rows.indexOf(state.active)
            if (pos < 0) pos = rows.indexOf(-(state.layer.group?.id ?: 0)).coerceAtLeast(0)
            scroll.post { scroll.smoothScrollTo(0, rowsHeight(rows.take(pos))) }
        }

        fun duplicate(index: Int) {
            revealed?.close()
            if (drawing.duplicateLayer(index)) {
                redraw()
                scrollToActive()
            } else Toast.makeText(this, "This copy would exceed the project limits", Toast.LENGTH_SHORT).show()
        }

        fun deletion(index: Int, intended: SketchLayer) {
            if (drawing.layerState.layers.size <= 1) return
            AlertDialog.Builder(this).setTitle("Delete ${intended.name}?")
                .setMessage("You can bring it back with Undo.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    if (drawing.layerState.layers.getOrNull(index) === intended && drawing.deleteLayer(index)) {
                        redraw()
                    }
                }.show()
        }

        fun editMask(layer: SketchLayer) {
            drawing.enterMask(drawing.maskShade ?: MaskShade.BLACK, create = layer.mask == null)
            if (drawing.maskShade != null) {
                closeLayersPanel()
                status.text = "Mask on ${layer.name} · ${drawing.maskShade?.label}"
                if (!layer.hasPixels()) Toast.makeText(this,
                    "This layer is empty. The mask only affects artwork on this layer.",
                    Toast.LENGTH_LONG).show()
            }
            refreshButtons()
        }

        /** Opacity and blend mode for the active layer, applied live. */
        fun blendOptions() {
            if (closeLayerOptions()) return
            val index = drawing.layerState.active
            val start = drawing.layerState.layer
            val card = column().apply {
                isClickable = true
                setPadding(dp(12), dp(10), dp(12), dp(8))
            }
            val title = row()
            title.addView(label("Opacity").apply {
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val percent = label("${start.opacity}%").apply {
                textSize = 14f
                setTextColor(0xff8fc6ff.toInt())
            }
            title.addView(percent)
            card.addView(title)
            val slider = SeekBar(this).apply {
                max = 100
                progress = start.opacity
                contentDescription = "Layer opacity"
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                        percent.text = "$value%"
                        if (fromUser) drawing.previewLayerOpacity(value)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {
                        drawing.previewLayerOpacity(null)
                        if (drawing.layerState.active == index && bar.progress != drawing.layerState.layer.opacity) {
                            drawing.setLayerOpacity(bar.progress)
                            redraw()
                        }
                    }
                })
            }
            card.addView(slider, LinearLayout.LayoutParams(-1, dp(40)))
            card.addView(View(this).apply { setBackgroundColor(0xff3b4350.toInt()) },
                LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) })
            val modes = column()
            val rows = LinkedHashMap<LayerBlend, Button>()
            fun paintRows() {
                val current = drawing.layerState.layers.getOrNull(index)?.blend ?: return
                for ((mode, button) in rows) {
                    val chosen = mode == current
                    button.background = gallerySurface(if (chosen) 0xff2f6fb5.toInt() else Color.TRANSPARENT, 9)
                    button.setTextColor(if (!mode.supported) 0xff6c7380.toInt()
                        else if (chosen) Color.WHITE else 0xffdde3ec.toInt())
                }
            }
            var section = ""
            for (mode in LayerBlend.entries) {
                if (mode.section != section && mode != LayerBlend.NORMAL) {
                    modes.addView(View(this).apply { setBackgroundColor(0xff2e3540.toInt()) },
                        LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(3); bottomMargin = dp(3) })
                }
                section = mode.section
                val button = galleryButton(mode.label) {
                    if (drawing.layerState.active != index) return@galleryButton
                    if (drawing.setLayerBlend(mode)) {
                        status.text = "${drawing.layerState.layer.name} · ${mode.label}"
                        redraw()
                    }
                    paintRows()
                }.apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                    setPadding(dp(12), 0, dp(10), 0)
                    textSize = 14f
                    isEnabled = mode.supported
                    contentDescription = mode.label + if (mode.supported) "" else ", needs Android 10"
                }
                val line = FrameLayout(this)
                line.addView(button, FrameLayout.LayoutParams(-1, -1))
                line.addView(label(mode.letter).apply {
                    textSize = 12f
                    setTextColor(0xff8a94a3.toInt())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12) })
                modes.addView(line, LinearLayout.LayoutParams(-1, dp(38)))
                rows[mode] = button
            }
            paintRows()
            val list = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                addView(modes)
            }
            card.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            val popover = FrameLayout(this).apply {
                isClickable = true
                elevation = dp(16).toFloat()
                clipToOutline = true
                background = galleryShape(0xf5212731.toInt(), 19, 0xff455265.toInt())
                addView(card, FrameLayout.LayoutParams(-1, -1))
            }
            val popWidth = minOf(dp(250), (workspaceWidth * .7f).toInt()).coerceAtLeast(1)
            val popHeight = minOf(dp(520), (workspaceHeight - dp(16)).coerceAtLeast(1))
            overlay.addView(popover, FrameLayout.LayoutParams(popWidth, popHeight, Gravity.TOP or Gravity.LEFT).apply {
                topMargin = dp(4)
                leftMargin = dp(4)
            })
            layerOptionsOverlay = popover
            list.post {
                val selected = rows[drawing.layerState.layer.blend] ?: return@post
                list.scrollTo(0, ((selected.parent as View).top - dp(80)).coerceAtLeast(0))
            }
        }

        fun showMenu(items: List<Pair<String, () -> Unit>>) {
            if (closeLayerOptions()) return
            val menuBody = column().apply {
                isClickable = true
                setPadding(dp(5), dp(5), dp(5), dp(5))
            }
            for ((name, run) in items) {
                menuBody.addView(galleryButton(name) { closeLayerOptions(); run() }.apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                    setPadding(dp(13), 0, dp(8), 0)
                    background = gallerySurface(Color.TRANSPARENT, 9)
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(-1, dp(43)))
            }
            val sideMenu = ScrollView(this).apply {
                isClickable = true
                isVerticalScrollBarEnabled = false
                elevation = dp(16).toFloat()
                clipToOutline = true
                background = galleryShape(0xf5212731.toInt(), 19, 0xff455265.toInt())
                addView(menuBody)
            }
            val sideWidth = minOf(dp(208), (workspaceWidth * .65f).toInt()).coerceAtLeast(1)
            val sideHeight = minOf(dp(43) * items.size + dp(10), (workspaceHeight - dp(16)).coerceAtLeast(1))
            overlay.addView(sideMenu, FrameLayout.LayoutParams(sideWidth, sideHeight, Gravity.TOP or Gravity.LEFT).apply {
                topMargin = dp(4)
                leftMargin = dp(4)
            })
            layerOptionsOverlay = sideMenu
        }

        fun renameGroup(group: LayerGroup) {
            val body = column().apply { setPadding(dp(20), dp(5), dp(20), dp(5)) }
            val input = EditText(this).apply {
                setSingleLine(true)
                filters = arrayOf(InputFilter.LengthFilter(MAX_LAYER_NAME))
                hint = "Group name"
                setText(group.name)
                selectAll()
            }
            body.addView(input)
            val dialog = AlertDialog.Builder(this).setTitle("Rename group").setView(body)
                .setNegativeButton("Cancel", null).setPositiveButton("Rename", null).create()
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (!validLayerName(name)) input.error = "Enter a name up to $MAX_LAYER_NAME characters"
                else {
                    if (name != group.name) drawing.renameGroup(group.id, name)
                    dialog.dismiss()
                    redraw()
                }
            }
        }

        /** Folder opacity and blend mode, previewed live; Pass Through is the default. */
        fun folderStyle(group: LayerGroup) {
            closeLayerOptions()
            var opacity = group.opacity
            var blend = group.blend
            val body = column().apply { setPadding(dp(20), dp(6), dp(20), dp(4)) }
            val opacityLabel = label("Opacity · $opacity%")
            body.addView(opacityLabel)
            val slider = SeekBar(this).apply {
                max = 100
                progress = opacity
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        opacity = value
                        opacityLabel.text = "Opacity · $value%"
                        drawing.previewGroupStyle(group.id, opacity, blend)
                    }
                })
            }
            body.addView(slider, LinearLayout.LayoutParams(-1, dp(46)))
            body.addView(label("Blend mode"))
            val choices = listOf<LayerBlend?>(null) + LayerBlend.entries.filter { it.supported }
            val radios = android.widget.RadioGroup(this)
            for ((i, choice) in choices.withIndex()) {
                radios.addView(android.widget.RadioButton(this).apply {
                    id = 1000 + i
                    text = choice?.label ?: "Pass Through (default)"
                    setTextColor(Color.WHITE)
                    isChecked = choice == blend
                })
            }
            radios.setOnCheckedChangeListener { _, checked ->
                blend = choices.getOrNull(checked - 1000)
                drawing.previewGroupStyle(group.id, opacity, blend)
            }
            body.addView(radios)
            body.addView(label("Pass Through blends each layer as if there were no folder. Any other mode, " +
                "or opacity below 100%, merges the folder first.").apply { textSize = 11f })
            var done = false
            AlertDialog.Builder(this)
                .setTitle(group.name)
                .setView(ScrollView(this).apply { addView(body) })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Done") { _, _ ->
                    done = true
                    if (drawing.setGroupStyle(group.id, opacity, blend)) refreshButtons()
                    redraw()
                }
                .setOnDismissListener { if (!done) drawing.setGroupStyle(group.id, group.opacity, group.blend) }
                .show()
        }

        fun groupOptions(group: LayerGroup) {
            revealed?.close()
            val state = drawing.layerState
            val count = state.layers.count { it.group?.id == group.id }
            val items = mutableListOf<Pair<String, () -> Unit>>()
            items += "Rename group" to { renameGroup(group) }
            items += "Opacity & blend · ${group.blend?.label ?: "Pass Through"} ${group.opacity}%" to { folderStyle(group) }
            items += (if (group.id in collapsedGroups) "Expand" else "Collapse") to {
                if (!collapsedGroups.remove(group.id)) collapsedGroups += group.id
                redraw()
            }
            items += "Ungroup" to {
                drawing.ungroup(group.id)
                collapsedGroups -= group.id
                status.text = "${group.name} ungrouped · its layers stay"
                redraw()
            }
            if (count < state.layers.size) items += "Delete group…" to {
                AlertDialog.Builder(this).setTitle("Delete ${group.name}?")
                    .setMessage("Deletes the group and its $count layer${if (count == 1) "" else "s"}. You can undo this.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        if (drawing.deleteGroup(group.id)) { collapsedGroups -= group.id; refreshButtons(); redraw() }
                    }.show()
            }
            showMenu(items)
        }

        fun options() {
            val state = drawing.layerState
            val layer = state.layer
            val index = state.active
            revealed?.close()
            val items = mutableListOf<Pair<String, () -> Unit>>()
            items += "Rename" to { showLayerRename { redraw() } }
            items += "Opacity · ${layer.opacity}%" to { closeLayersPanel(); beginLayerOpacity() }
            items += "Blend mode · ${layer.blend.label}" to { blendOptions() }
            items += (if (layer.alphaLock) "Turn Alpha Lock off" else "Alpha Lock") to {
                drawing.toggleAlphaLock()
                redraw()
            }
            items += (if (layer.reference) "Turn Reference off" else "Reference") to {
                drawing.toggleReference()
                status.text = if (drawing.layerState.layer.reference)
                    "Reference: ColorDrop on other layers follows ${layer.name}" else "Reference off"
                redraw()
            }
            if (index > 0) items += (if (layer.clipped) "Remove Clipping Mask" else "Clipping Mask") to {
                drawing.toggleClip()
                redraw()
            }
            if (layer.visible) items += (if (layer.mask == null) "Add Mask" else "Edit Mask") to { editMask(layer) }
            if (layer.mask != null) items += "Mask options…" to { showMaskTools { redraw() } }
            if (layer.hasPixels() && !layer.alphaLock && drawing.maskShade == null) {
                items += "Clear layer…" to {
                    AlertDialog.Builder(this).setTitle("Clear ${layer.name}?")
                        .setMessage("Only the contents of this layer are cleared. You can undo this change.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Clear") { _, _ -> drawing.clearDrawing(); redraw() }.show()
                }
            }
            val group = clipGroups(state.layers).first { index in it.first until it.end }
            // At the top or bottom, a layer in a folder can still move out of it.
            val canUp = if (layer.clipped) index < state.layers.lastIndex else group.end < state.layers.size || layer.group != null
            val canDown = if (layer.clipped) index > 1 else index > 0 || layer.group != null
            if (layer.group == null) items += "New group" to {
                if (drawing.newGroup()) {
                    status.text = "${drawing.layerState.layer.group?.name} · move layers up or down to add them"
                    redraw()
                }
            } else items += "Remove from ${layer.group.name}" to {
                if (drawing.leaveGroup()) { redraw(); scrollToActive() }
            }
            if (canUp) items += "Move up" to { if (drawing.moveLayer(1)) { redraw(); scrollToActive() } }
            if (canDown) items += "Move down" to { if (drawing.moveLayer(-1)) { redraw(); scrollToActive() } }
            if (state.layers.size < drawing.layerLimit) items += "Duplicate" to { duplicate(index) }
            if (drawing.canMergeDown(index)) items += "Merge Down" to {
                status.text = "Merging ${layer.name} down…"
                drawing.mergeLayers(listOf(index - 1, index), down = true) { message ->
                    status.text = message
                    refreshButtons()
                    redraw()
                }
            }
            if (state.layers.size > 1) items += "Delete…" to { deletion(index, layer) }
            showMenu(items)
        }

        fun groupHeader(group: LayerGroup, state: LayerState): View {
            val count = state.layers.count { it.group?.id == group.id }
            val folded = group.id in collapsedGroups
            val header = row().apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding(dp(4), 0, dp(4), 0)
                background = galleryShape(0xff1f2a38.toInt(), 12, 0xff3e5674.toInt())
            }
            val arrow = galleryButton(if (folded) "▸" else "▾") {
                closeLayerOptions()
                if (!collapsedGroups.remove(group.id)) collapsedGroups += group.id
                redraw()
            }.apply {
                textSize = 18f
                setPadding(0, 0, 0, 0)
                contentDescription = (if (folded) "Expand " else "Collapse ") + group.name
            }
            header.addView(arrow, LinearLayout.LayoutParams(dp(40), -1))
            val title = column().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label("📁 " + group.name).apply {
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                addView(label("$count layer" + (if (count == 1) "" else "s") +
                    (if (group.isolated) " · ${group.blend?.label ?: "Normal"} ${group.opacity}%" else "") +
                    if (group.visible) "" else " · hidden").apply {
                    textSize = 10f
                    setTextColor(0xffd0ddf0.toInt())
                })
                setOnClickListener { groupOptions(group) }
                setOnTouchListener { v, e -> dragAware(v, e) }
                setOnLongClickListener { startDrag(this, header, -group.id) }
                contentDescription = "${group.name}, group options"
            }
            header.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
            if (!group.visible) header.alpha = .7f
            val style = galleryButton(group.blend?.letter ?: "P") { folderStyle(group) }.apply {
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(0xff66adee.toInt())
                setPadding(0, 0, 0, 0)
                background = gallerySurface(0xff1d2733.toInt(), 9, 0xff495364.toInt())
                contentDescription = "${group.name}, ${group.blend?.label ?: "Pass Through"}, opacity ${group.opacity} percent"
            }
            header.addView(FrameLayout(this).apply {
                addView(style, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(40), -1))
            val eye = galleryButton(if (group.visible) "✓" else "") {}.apply {
                setPadding(0, 0, 0, 0)
                textSize = 16f
                setTextColor(0xff26303a.toInt())
                background = gallerySurface(if (group.visible) 0xffc8ced7.toInt() else 0xff202631.toInt(), 7,
                    if (group.visible) Color.TRANSPARENT else 0xff6d7787.toInt())
                contentDescription = (if (group.visible) "Hide " else "Show ") + group.name
            }
            val eyeDock = FrameLayout(this).apply {
                addView(eye, FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val toggle = View.OnClickListener {
                closeLayerOptions()
                drawing.toggleGroup(group.id)
                refreshButtons()
                redraw()
            }
            eye.setOnClickListener(toggle)
            eyeDock.setOnClickListener(toggle)
            header.addView(eyeDock, LinearLayout.LayoutParams(dp(44), -1))
            return header
        }

        redraw = {
            val state = drawing.layerState
            val offset = scroll.scrollY
            revealed = null
            thumbViews.clear()
            updateRowSelection.clear()
            layerList.removeAllViews()
            rowIds.clear()
            for (index in state.layers.indices.reversed()) {
                val layer = state.layers[index]
                val folder = layer.group
                if (folder != null && (index == state.layers.lastIndex || state.layers[index + 1].group?.id != folder.id)) {
                    rowIds += -folder.id
                    layerList.addView(groupHeader(folder, state), LinearLayout.LayoutParams(-1, headerHeight).apply {
                        bottomMargin = rowSpacing
                    })
                }
                if (folder != null && folder.id in collapsedGroups) continue
                val entry = row().apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(if (folder != null) dp(20) else dp(5), 0, dp(4), 0)
                    if (!layer.shown) alpha = .55f
                }
                val key = LayerThumbnailKey.of(layer)
                val image = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = galleryShape(0xff191d25.toInt(), 6, 0xff555f6d.toInt())
                    if (key != null) setImageBitmap(session.cache[key])
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                if (key != null) thumbViews.getOrPut(key) { ArrayList(1) }.add(image)
                val titleBox = column().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), 0, 0, 0)
                    addView(label((if (layer.clipped) "↳ " else "") + layer.name).apply {
                        setSingleLine(true)
                        ellipsize = TextUtils.TruncateAt.END
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    val flags = listOfNotNull(
                        "Mask".takeIf { layer.mask != null },
                        "Alpha Lock".takeIf { layer.alphaLock },
                        "Reference".takeIf { layer.reference },
                        "Clipping".takeIf { layer.clipped }
                    )
                    if (flags.isNotEmpty()) addView(label(flags.joinToString(" · ")).apply {
                        textSize = 10f
                        setTextColor(0xffd0ddf0.toInt())
                        setSingleLine(true)
                        ellipsize = TextUtils.TruncateAt.END
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                }
                val opacity = galleryButton(layer.blend.letter) {
                    revealed?.close(); revealed = null
                    if (drawing.layerState.active != index) {
                        drawing.selectLayer(index)
                        updateRowSelection.values.forEach { it() }
                    }
                    blendOptions()
                }.apply {
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(0xff66adee.toInt())
                    setPadding(0, 0, 0, 0)
                    background = gallerySurface(0xff1d2733.toInt(), 9, 0xff495364.toInt())
                    contentDescription = "${layer.name}, ${layer.blend.label}, opacity ${layer.opacity} percent. Change blend mode and opacity"
                    tooltipText = "${layer.blend.label} · ${layer.opacity}%"
                }
                val visible = galleryButton("") {}.apply { setPadding(0, 0, 0, 0); textSize = 16f }
                fun updateVisibility() {
                    val active = drawing.layerState.active == index
                    val shown = drawing.layerState.layers[index].visible
                    visible.text = if (shown) "✓" else ""
                    visible.setTextColor(if (active) 0xff071929.toInt() else 0xff26303a.toInt())
                    visible.background = gallerySurface(
                        if (!shown) 0xff202631.toInt() else if (active) 0xff369af8.toInt() else 0xffc8ced7.toInt(),
                        7, if (shown) Color.TRANSPARENT else 0xff6d7787.toInt())
                    visible.contentDescription = (if (shown) "Hide " else "Show ") + layer.name
                }
                val updateSelection: () -> Unit = {
                    val active = drawing.layerState.active == index
                    val picked = !active && drawing.layerState.layers.getOrNull(index)?.let { it in selected } == true
                    entry.background = galleryShape(when {
                        active -> 0xff263b53.toInt()
                        picked -> 0xff1d3550.toInt()
                        else -> 0xff272d36.toInt()
                    }, 12, if (active) 0xff258cfc.toInt() else if (picked) 0xff5aa9ff.toInt() else 0xff3b4350.toInt())
                    titleBox.contentDescription = layer.name +
                        if (active) ", active, open layer options" else ", select layer"
                    updateVisibility()
                }
                updateSelection()
                updateRowSelection[index] = updateSelection
                fun toggleVisibility(tap: Long) {
                    revealed?.close(); revealed = null
                    val action = if (drawing.layerState.layers[index].visible) LayerAction.HIDE else LayerAction.SHOW
                    timeLayerAction(action, layer, tap, { drawing.toggleLayer(index) }, ::updateVisibility)
                }
                bindLayerTap(visible, ::toggleVisibility)
                val actions = row()
                fun actionTile(kind: LayerGlyph, title: String, tint: Int,
                               enabled: Boolean, invoke: () -> Unit) {
                    val icon = LayerPanelGlyph(this, kind).apply {
                        background = gallerySurface(if (enabled) tint else 0xff454953.toInt(), 12)
                        contentDescription = title
                        tooltipText = title
                        isFocusable = true
                        setOnClickListener { invoke() }
                        isEnabled = enabled
                    }
                    actions.addView(icon, LinearLayout.LayoutParams(0, rowHeight, 1f).apply { leftMargin = dp(4) })
                }
                actionTile(LayerGlyph.DUPLICATE, "Duplicate ${layer.name}", 0xff39424f.toInt(),
                    state.layers.size < drawing.layerLimit) { duplicate(index) }
                actionTile(LayerGlyph.DELETE, "Delete ${layer.name}", 0xffed4146.toInt(),
                    state.layers.size > 1) { drawing.layerState.layers.getOrNull(index)?.let { deletion(index, it) } }
                entry.addView(image, LinearLayout.LayoutParams(dp(if (panelWidth < dp(300)) 58 else 82), dp(52)))
                entry.addView(titleBox, LinearLayout.LayoutParams(0, -1, 1f))
                val opacityDock = FrameLayout(this).apply {
                    addView(opacity, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
                }
                val toggleDock = FrameLayout(this).apply {
                    addView(visible, FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER))
                    bindLayerTap(this, ::toggleVisibility)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                entry.addView(opacityDock, LinearLayout.LayoutParams(dp(40), dp(48)))
                entry.addView(toggleDock, LinearLayout.LayoutParams(dp(44), dp(48)))
                val swipeRow = LayerSwipeRow(this, entry, actions, dp(142)) { next ->
                    closeLayerOptions()
                    if (revealed !== next) revealed?.close()
                    revealed = next
                }
                swipeRow.onSwipeRight = {
                    closeLayerOptions()
                    val current = drawing.layerState.layers.getOrNull(index)
                    if (current != null && index != drawing.layerState.active) {
                        if (!selected.remove(current)) selected += current
                        swipeRow.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        updateRowSelection[index]?.invoke()
                        updateSelectionBar()
                    }
                }
                fun choose(tap: Long) {
                    if (revealed?.revealed == true) {
                        revealed?.close()
                        revealed = null
                        return
                    }
                    if (drawing.layerState.active == index) options()
                    else {
                        closeLayerOptions()
                        val previous = drawing.layerState.active
                        timeLayerAction(LayerAction.SELECT, layer, tap, { drawing.selectLayer(index) }) {
                            if (drawing.layerState.active != previous) {
                                refreshButtons()
                                updateRowSelection[previous]?.invoke()
                                updateRowSelection[index]?.invoke()
                            }
                        }
                    }
                }
                bindLayerTap(image, ::choose)
                bindLayerTap(titleBox, ::choose)
                titleBox.setOnLongClickListener { startDrag(titleBox, swipeRow, index) }
                image.setOnLongClickListener { startDrag(image, swipeRow, index) }
                rowIds += index
                layerList.addView(swipeRow, LinearLayout.LayoutParams(-1, rowHeight).apply { bottomMargin = rowSpacing })
            }
            updateCapacity()
            updateSelectionBar()
            scroll.post { scroll.scrollTo(0, offset) }
            queueLayerThumbnails(doc.width, doc.height)
        }
        add.setOnClickListener { if (drawing.addLayer()) { redraw(); scrollToActive() } }
        onLayerThumbnailReady = { key, bitmap ->
            thumbViews[key]?.forEach { it.setImageBitmap(bitmap) }
        }
        layerOverlay = overlay
        editorWorkspace.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        editorStrip[EditorTool.LAYERS].isSelected = true
        editorStrip[EditorTool.LAYERS].invalidate()
        redraw()
        scrollToActive()
    }

    private fun confirmStressBenchmark() {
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

    private fun runStressBenchmark(count: Int, sparse: Boolean = false) {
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
        setBusy(true)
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
                setBusy(false)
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
    private fun runBrushBenchmark() {
        if (busy) return
        closeLayersPanel()
        colorPanel?.close()
        val memoryBefore = BenchmarkReport.memory(this)
        drawing.bakingPaused = true
        val sketch = stressProject(48)
        val openStart = SystemClock.elapsedRealtimeNanos()
        val opened = drawing.openSketch(sketch, measurePhases = true)
        val openNs = SystemClock.elapsedRealtimeNanos() - openStart
        setBusy(true)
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
                setBusy(false)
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

    private fun showBenchmarkReport(report: String) {
        if (isDestroyed || isFinishing) return
        AlertDialog.Builder(this).setTitle("Benchmark results").setMessage(report)
            .setPositiveButton("Done", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Creatiq benchmark", report))
                Toast.makeText(this, "Results copied. Paste them in the chat.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun cancelBenchmark() {
        val run = benchmark ?: return
        run.cancel()
        benchmark = null
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Keep what was measured: it is shown from Diagnostics → Last benchmark report.
        lastBenchmarkReport = runCatching { benchmarkPartial?.invoke(" · stopped early after ${run.partial.size} steps") }.getOrNull()
        drawing.bakingPaused = false
        setBusy(false)
        status.text = "Benchmark stopped · its results so far are in Diagnostics → Last benchmark report"
    }

    /** The last benchmark report (finished or stopped early), shown again from Diagnostics. */
    private var lastBenchmarkReport: String? = null
    private var benchmarkPartial: ((String) -> String)? = null

    private fun showLayerDiagnostics() {
        val labels = arrayOf("Last benchmark report", "Memory details", "Layer timing", "Open timing", "Pen latency",
            "Pen prediction: " + if (drawing.penPrediction) "On → turn off" else "Off → turn on", "Last crash report")
        AlertDialog.Builder(this).setTitle("Diagnostics").setItems(labels) { _, picked ->
            if (picked == labels.size - 1) {
                val exits = CrashLog.exitReasons(this)
                val report = (exits?.let { "How the last runs ended (from Android):\n$it\n\n" } ?: "") +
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

    private fun showMaskTools(onChange: () -> Unit) {
        AlertDialog.Builder(this).setTitle("Mask options")
            .setItems(arrayOf("Reset mask", "Remove mask")) { _, position ->
            if (position == 0) drawing.resetMask() else drawing.removeMask()
            status.text = if (drawing.maskShade != null) "Layer Mask · ${drawing.maskShade?.label}"
                else "Drawing on artwork"
            refreshButtons()
            onChange()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun showLayerRename(onRenamed: () -> Unit) {
        val previous = drawing.layerState.layer.name
        val body = column().apply { setPadding(dp(20), dp(5), dp(20), dp(5)) }
        val input = EditText(this).apply {
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(MAX_LAYER_NAME))
            hint = "Layer name"
            contentDescription = "Layer name"
            setText(previous)
            selectAll()
        }
        body.addView(input)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Rename layer").setView(body)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Rename", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            when {
                !validLayerName(name) -> input.error = "Enter a name up to $MAX_LAYER_NAME characters"
                !drawing.canRenameLayer(name) -> input.error = "This layer name is already in use"
                else -> {
                    if (previous != name && drawing.renameLayer(name)) onRenamed()
                    dialog.dismiss()
                }
            }
        }
    }

    private fun beginLayerOpacity() {
        drawing.completeCurrentStroke()
        val layer = drawing.layerState.layer
        editingOpacity = true
        layerOpacitySlider.progress = layer.opacity
        previewLayerOpacity(layer.opacity)
        refreshButtons()
    }

    private fun previewLayerOpacity(percent: Int) {
        val layer = drawing.layerState.layer
        drawing.previewLayerOpacity(percent)
        applyOpacity.isEnabled = !busy && percent != layer.opacity
        status.text = "${layer.name} opacity · ${percent}%" + if (layer.visible) "" else " · hidden"
    }

    private fun endLayerOpacity(apply: Boolean) {
        if (!editingOpacity) return
        val percent = layerOpacitySlider.progress
        editingOpacity = false
        drawing.previewLayerOpacity(null)
        if (apply) drawing.setLayerOpacity(percent)
        status.text = if (apply) "Layer opacity · ${percent}%" else "Layer opacity unchanged"
        refreshButtons()
    }

    private fun showSelectionTransform() {
        val original = drawing.selectionDraft() ?: return
        if (!original.canTransform) {
            status.text = "This selection is too large to transform. Select a smaller area."
            return
        }
        val body = column().apply { setPadding(dp(22), dp(5), dp(22), dp(8)) }
        val sizeLabel = label("")
        val angleLabel = label("")
        val size = SeekBar(this).apply {
            max = MAX_TRANSFORM_PERCENT - MIN_TRANSFORM_PERCENT
            progress = (original.factor * 100f).roundToInt() - MIN_TRANSFORM_PERCENT
            contentDescription = "Selection size"
        }
        val angle = SeekBar(this).apply {
            max = 360
            progress = original.degrees.roundToInt() + 180
            contentDescription = "Selection rotation"
        }
        body.addView(sizeLabel)
        body.addView(size)
        body.addView(angleLabel)
        body.addView(angle)
        body.addView(label("Parts outside the canvas are clipped when you apply."))
        fun preview() {
            val percent = size.progress + MIN_TRANSFORM_PERCENT
            val degrees = angle.progress - 180
            sizeLabel.text = "Size · ${percent}%"
            angleLabel.text = "Rotation · ${degrees}°"
            drawing.previewTransform(percent / 100f, degrees.toFloat())
        }
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = preview()
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        size.setOnSeekBarChangeListener(listener)
        angle.setOnSeekBarChangeListener(listener)
        preview()
        fun restore() = drawing.previewTransform(original.factor, original.degrees)
        val dialog = AlertDialog.Builder(this).setTitle("Transform selection")
            .setView(body).setPositiveButton("Done", null)
            .setNegativeButton("Cancel") { _, _ -> restore() }
            .setNeutralButton("Reset", null).create()
        dialog.setOnCancelListener { restore() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            size.progress = 100 - MIN_TRANSFORM_PERCENT
            angle.progress = 180
        }
    }

    // ---- Brush library: a two-column panel like Procreate's — sets on the left, brushes with stroke previews on the right. ----
    private var brushOverlay: View? = null
    private var brushLibrarySet: BrushSet? = null

    private fun closeBrushLibrary() {
        brushOverlay?.let { editorWorkspace.removeView(it) }
        brushOverlay = null
    }

    private fun selectBrushTip() {
        if (brushOverlay != null) { closeBrushLibrary(); return }
        closeLayersPanel()
        colorPanel?.close()
        val sets = BrushTip.library
        val setOrder = BrushSet.entries.filter { it == BrushSet.CLASSIC || sets.containsKey(it) }
        // Open on the set holding the selected brush (null = My Brushes).
        var shown: BrushSet? = when {
            customBrush != null && customBrushes.contains(customBrush) -> null
            brushTip.def != null -> brushTip.set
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
        header.addView(label("Brush Library").apply {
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
                val chosen = tip == brushTip && named == customBrush
                val item = column().apply {
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = galleryShape(if (chosen) 0xff0a6fe0.toInt() else 0x00000000, 12,
                        if (chosen) 0xff3d9bff.toInt() else 0x00000000)
                    setOnClickListener {
                        useBrush(tip, named)
                        closeBrushLibrary()
                    }
                    // Touch and hold: open this brush in Brush Studio.
                    setOnLongClickListener {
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
    private fun brushIcon(tip: BrushTip): Bitmap {
        val n = dp(26)
        val bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE }
        val def = tip.def
        if (def == null) canvas.drawCircle(n / 2f, n / 2f, n * .36f, paint)
        else canvas.drawBitmap(BrushStamps.stamp(def.shape), null, RectF(0f, 0f, n.toFloat(), n.toFloat()), paint)
        return bitmap
    }

    private val brushPreviews = object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** A short S-shaped stroke with rising then falling pressure, drawn with the brush. */
    private fun brushPreview(tip: BrushTip, recipe: BrushRecipe): Bitmap {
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

    private fun showBrushFiles() {
        AlertDialog.Builder(this).setTitle("Brush files")
            .setItems(arrayOf("Import brush", "Export selected brush")) { _, index ->
                if (index == 0) pickBrushFile() else createBrushFile()
            }.setNegativeButton("Close", null).show()
    }

    private fun pickBrushFile() {
        if (customBrushes.size >= MAX_CUSTOM_BRUSHES) {
            status.text = "Brush library is full. Delete a copy before importing."
            return
        }
        drawing.completeCurrentStroke()
        setBusy(true)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        if (runCatching { startActivityForResult(intent, PICK_BRUSH_FILE) }.isFailure) {
            setBusy(false)
            status.text = "Could not open the file picker"
        }
    }

    private fun createBrushFile() {
        drawing.completeCurrentStroke()
        val chosen = customBrush ?: NamedBrush(brushTip.label, brushTip, BrushRecipe.BASE)
        pendingBrushFile = BrushFile.encode(chosen)
        setBusy(true)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, BrushFile.suggestedName(chosen))
        }
        if (runCatching { startActivityForResult(intent, CREATE_BRUSH_FILE) }.isFailure) {
            pendingBrushFile = null
            setBusy(false)
            status.text = "Could not open the file picker"
        }
    }

    private fun onBrushFileResult(request: Int, result: Int, uri: Uri?) {
        val bytes = pendingBrushFile
        pendingBrushFile = null
        if (result != RESULT_OK || uri == null) {
            setBusy(false)
            return
        }
        setBusy(true)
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
                        setBusy(false)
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
                    setBusy(false)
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

    private fun useBrush(tip: BrushTip, named: NamedBrush?) {
        brushTip = tip
        customBrush = named
        drawing.setBrushTip(tip, named?.recipe ?: BrushRecipe.BASE)
        if (drawing.erasing) drawing.setTool(false, activeInk.argb)
        getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
            .putInt("brushTip", tip.id).putString("selectedBrushName", named?.name).apply()
        status.text = brushLabel
        refreshButtons()
    }

    /** Edit how S Pen pressure maps to brush pressure, with a pad to test it live. */
    private fun showPressureCurve() {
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
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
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

    private fun showBrushStudio() {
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
    private fun showLibraryStudio(base: BrushTip, source: NamedBrush?) {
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

    private fun saveCatalog(brushes: List<NamedBrush>) {
        customBrushes = brushes
        getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
            .putString("brushCatalog", BrushCatalog.encode(brushes)).apply()
    }

    private fun showBrushSettings() {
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
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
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

    private fun chooseColor() {
        drawing.completeCurrentStroke()
        if (drawing.maskShade != null) {
            AlertDialog.Builder(this).setTitle("Mask shade")
                .setItems(MaskShade.entries.map { it.label }.toTypedArray()) { _, index ->
                    drawing.enterMask(MaskShade.entries[index])
                    refreshButtons()
                }.setNegativeButton("Cancel", null).show()
            return
        }
        colorPanel?.let { it.close(); return }
        closeLayersPanel()
        val startingInk = activeInk
        colorPanel = ArtistColorPanel(this, activeInk, previousInk, editorWorkspace, colorTab, harmonyMode,
            onColor = { picked ->
                if (picked != activeInk) {
                    activeInk = picked
                    val erasing = drawing.erasing
                    drawing.setTool(false, activeInk.argb)
                    if (erasing) refreshButtons() else updateColorChrome()
                }
            },
            onClose = { tab, mode ->
                colorPanel = null
                if (activeInk.argb != startingInk.argb) previousInk = startingInk
                colorTab = tab
                harmonyMode = mode
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
                    .putFloat("inkHue", activeInk.hue)
                    .putFloat("inkSaturation", activeInk.saturation)
                    .putFloat("inkBrightness", activeInk.brightness)
                    .putInt("previousInk", previousInk.argb)
                    .putString("colorTab", tab.name)
                    .putString("harmonyMode", mode.name)
                    .apply()
            })
        colorPanel?.show()
    }

    private fun updateColorChrome() {
        val label = drawing.maskShade?.label?.let { "Mask shade, $it" } ?: "Color, ${colorHex(activeInk.argb)}"
        val swatch = editorColor()
        editorStrip[EditorTool.COLOR].contentDescription = label
        editorStrip[EditorTool.COLOR].swatch = swatch
        railColor.contentDescription = label
        railColor.swatch = swatch
    }

    private fun chooseExport() {
        AlertDialog.Builder(this).setTitle("Export current canvas")
            .setItems(arrayOf("PNG image", "Photoshop (.psd) with layers", "Editable project (.creatiq)")) { _, selection ->
                startExport(when (selection) { 0 -> ExportKind.PNG; 1 -> ExportKind.PSD; else -> ExportKind.PROJECT })
            }.show()
    }

    private fun showPngProgress(stage: String) {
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

    private fun dismissPngProgress() {
        pngProgress?.dismiss()
        pngProgress = null
        pngStageLabel = null
    }

    private fun startExport(kind: ExportKind) {
        if (busy) return
        val sketch = drawing.snapshot() ?: return
        setBusy(true)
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
                    setBusy(false)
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

    private fun finishExport(resultCode: Int, data: Intent?) {
        val file = preparedExport
        val timing = preparedPngTiming
        preparedExport = null
        preparedPngTiming = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            file?.delete()
            status.text = "Export cancelled"
            if (!hasEditor) { setBusy(false); showGallery(0) }
            return
        }
        if (file == null || !file.isFile) {
            status.text = "Prepared export unavailable. Choose Export again."
            if (!hasEditor) { setBusy(false); showGallery(0) }
            return
        }
        setBusy(true)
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
                    setBusy(false)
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

    override fun onSaveInstanceState(outState: Bundle) {
        preparedExport?.let { file ->
            outState.putString("pendingExportName", file.name)
            preparedPngTiming?.let {
                outState.putLongArray("preparedPngTiming", it.packed())
                outState.putString("preparedPngDetails", it.renderDetails)
            }
        }
        pendingBrushFile?.let { outState.putByteArray("pendingBrushFile", it) }
        super.onSaveInstanceState(outState)
    }


    private fun saveAndReturnToGallery() {
        if (busy || inGallery) return
        if (drawing.selectionGestureInProgress) {
            status.text = "Finish the selection gesture first"
            return
        }
        if (drawing.selecting) {
            if (drawing.canApplySelection && !drawing.applySelection()) {
                status.text = "Could not apply the transform. Adjust or cancel it before leaving."
                return
            }
            drawing.cancelSelection()
        }
        if (editingOpacity) endLayerOpacity(true)
        saveSketch(closeAfter = true)
    }

    private fun scheduleAutosave(delay: Long = AUTOSAVE_DELAY_MS) {
        if (autosaveScheduled) return
        autosaveScheduled = true
        autosaveHandler.postDelayed(autosaveTask, delay)
    }

    /**
     * Save the open drawing in the background a little after it changes, so a crash or a phone that
     * closes the app loses at most the last few seconds. Drawing is never blocked while it writes.
     */
    private fun runAutosave() {
        if (!dirty || inGallery || isFinishing || isDestroyed) return
        if (autosaving || busy || benchmark != null || drawing.editInProgress) { scheduleAutosave(5_000L); return }
        val sketch = drawing.snapshot() ?: return
        val generation = editGeneration
        val naming = activeProject == null
        val id = activeProject ?: store.newId()
        // Claim the id now, so a save started meanwhile writes the same project.
        activeProject = id
        autosaving = true
        io.execute {
            val result = runCatching {
                if (naming) runCatching { store.saveTitle(id, store.uniqueTitle("Untitled Artwork")) }
                runCatching { store.preview(id).delete() }
                store.save(id, sketch)
            }
            if (result.isSuccess) runCatching { writePreview(id, sketch) }
            runOnUiThread {
                autosaving = false
                if (isDestroyed) return@runOnUiThread
                if (result.isSuccess) {
                    persistedActiveLayer = sketch.active
                    if (editGeneration == generation) dirty = false else scheduleAutosave()
                    if (!busy && drawing.maskShade == null) status.text = "Autosaved"
                } else {
                    if (naming && activeProject == id) activeProject = null
                    scheduleAutosave(30_000L)
                }
            }
        }
    }

    private fun saveSketch(closeAfter: Boolean = false, quiet: Boolean = false) {
        if (busy) return
        // snapshot finalizes a pending stroke before testing whether the document has changed.
        val sketch = drawing.snapshot() ?: return
        if (closeAfter && !needsGalleryExitSave(activeProject, dirty, persistedActiveLayer, sketch.active)) {
            finishGalleryExit()
            return
        }
        val id = activeProject ?: store.newId()
        val naming = activeProject == null
        setBusy(true)
        status.text = if (closeAfter) "Saving before returning to Gallery…" else "Saving…"
        io.execute {
            val result = runCatching {
                val title = if (naming) runCatching { store.uniqueTitle("Untitled Artwork") }.getOrNull() else null
                // The thumbnail is disposable. Removing it before the atomic write also covers
                // filesystem timestamp ties; a failed write leaves the old project intact.
                runCatching { store.preview(id).delete() }
                val key = if (closeAfter) store.saveVersioned(id, sketch) else {
                    store.save(id, sketch)
                    null
                }
                if (title != null) runCatching { store.saveTitle(id, title) }
                key
            }
            if (!closeAfter && result.isSuccess) runCatching { writePreview(id, sketch) }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    if (result.isSuccess) {
                        activeProject = id
                        persistedActiveLayer = sketch.active
                        dirty = false
                        setBusy(false)
                        if (closeAfter) {
                            result.getOrNull()?.let(::writeColdCheckpoint)
                            finishGalleryExit()
                        } else {
                            status.text = "Saved to Gallery"
                            if (!quiet) Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        // Do not leave the canvas, clear undo, or move the saved/dirty marker.
                        setBusy(false)
                        status.text = "Could not save. Your drawing is still open."
                        Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun finishGalleryExit() {
        editor.visibility = View.INVISIBLE
        layerFrames.cancel()
        layerTiming.clear()
        openFrames.cancel()
        lastOpenTiming = null
        resetLayerThumbnails()
        drawing.closeSketch()
        activeProject = null
        persistedActiveLayer = null
        dirty = false
        hasEditor = false
        showGallery(0)
    }

    private fun showGallery(requestedPage: Int, keepSelection: Boolean = false) {
        if (busy) return
        if (!keepSelection) setGallerySelection(false)
        drawing.completeCurrentStroke()
        inGallery = true
        editor.visibility = View.INVISIBLE
        gallery.visibility = View.VISIBLE
        galleryStatus.text = "Loading sketches…"
        setBusy(true)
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
                    setBusy(false)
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

    private fun showCards(cards: List<Card>) {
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
                    val thumbnail = FrameLayout(this@MainActivity).apply {
                        clipToOutline = true
                        background = galleryShape(0xff333333.toInt(), 11)
                        addView(ImageView(this@MainActivity).apply {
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closeLayersPanel()
        colorPanel?.close()
        if (::grid.isInitialized) {
            updateGalleryColumns(grid)
            (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
        }
    }

    private fun updateGalleryColumns(view: GridView) {
        val config = resources.configuration
        val minCard = if (config.fontScale >= 1.3f) 150 else 105
        view.numColumns = ((config.screenWidthDp - 28 + 8) / (minCard + 8)).coerceIn(2, 6)
    }

    private fun galleryShape(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT, width: Int = 1) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (stroke != Color.TRANSPARENT && width > 0) setStroke(dp(width), stroke)
        }

    private fun gallerySurface(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT, width: Int = 1) =
        RippleDrawable(ColorStateList.valueOf(0x33ffffff), galleryShape(fill, radius, stroke, width),
            galleryShape(Color.WHITE, radius))

    private fun galleryPill() = row().apply {
        setPadding(dp(6), 0, dp(6), 0)
        background = galleryShape(0xff202020.toInt(), 26, 0xff555555.toInt())
    }

    private fun galleryButton(caption: String, click: () -> Unit) = Button(this).apply {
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

    private fun galleryAction(bar: LinearLayout, caption: String, click: () -> Unit) =
        galleryButton(caption, click).also { bar.addView(it, LinearLayout.LayoutParams(-2, dp(48))) }

    private fun chooseCanvasSize() {
        val sizes = listOf(1080 to 1080, 2048 to 2048, 1920 to 1080, 3840 to 2160, 2480 to 3508)
        val names = arrayOf("Square · 1080 × 1080", "Square · 2048 × 2048", "HD · 1920 × 1080",
            "4K · 3840 × 2160", "A4 at 300 DPI · 2480 × 3508", "Custom Size")
        AlertDialog.Builder(this).setTitle("New Canvas").setItems(names) { _, which ->
            if (which == sizes.size) showCustomCanvas() else sizes[which].let { (w, h) -> startCanvas(w, h) }
        }.show()
    }

    private fun showCustomCanvas() {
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

    private fun startCanvas(width: Int, height: Int) {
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

    private fun setGallerySelection(value: Boolean) {
        selectingCards = value
        selectedCards.clear()
        (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
        refreshButtons()
    }

    private fun galleryCardClick(card: Card) {
        if (busy) return
        if (selectingCards) {
            if (selectedCards.remove(card.id) == null) selectedCards[card.id] = card
            refreshButtons()
            (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
        } else {
            replaceDraft("Open this project?") { openSketch(card.id) }
        }
    }

    private fun renameGalleryCard(card: Card) {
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
                setBusy(true)
                io.execute {
                    val renamed = runCatching { store.saveTitle(card.id, title) }.isSuccess
                    runOnUiThread {
                        if (!isDestroyed) {
                            setBusy(false)
                            if (renamed) showGallery(page) else galleryStatus.text = "Could not rename artwork"
                        }
                    }
                }
            }
        }
    }

    private fun showGalleryActions() {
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

    private fun confirmGalleryDelete(cards: List<Card>) {
        val title = if (cards.size == 1) "Delete ${cards[0].title}?" else "Delete ${cards.size} projects?"
        val draft = dirty && cards.any { it.id == activeProject }
        val message = "This can’t be undone." + if (draft) " Unsaved edits to the open project will also be discarded." else ""
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
                mutateGalleryCards(cards, delete = true)
            }.show()
    }

    private fun mutateGalleryCards(cards: List<Card>, delete: Boolean) {
        if (busy) return
        setBusy(true)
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
                    setBusy(false)
                    showGallery(if (delete) page else 0)
                }
            }
        }
    }

    private fun cleanGalleryName(raw: String): String? = raw.trim().take(64).trimEnd()
        .trimEnd { it.isHighSurrogate() }.takeIf(ProjectStore::validTitle)

    private fun galleryFileName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun pickGalleryFile(image: Boolean) {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (image) "image/*" else "*/*")
        try { startActivityForResult(picker, if (image) PICK_PHOTO else PICK_SKETCH) }
        catch (_: android.content.ActivityNotFoundException) {
            (if (inGallery) galleryStatus else status).text = "No file picker is available"
        }
    }

    private fun importPhoto(uri: Uri) {
        if (busy) return
        replaceDraft("Create a project from this photo?") {
            setBusy(true)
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
                        setBusy(false)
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

    private class PhotoSizeException : IllegalArgumentException()

    private fun decodeGalleryPhoto(uri: Uri): Bitmap {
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

    private fun exportGalleryCards(cards: List<Card>, kind: ExportKind) {
        if (busy || cards.isEmpty()) return
        val batch = cards.size > 1
        fun stem(title: String) = title.replace(Regex("[^\\p{L}\\p{M}\\p{N} ._-]"), "_")
            .trim('.', ' ').ifEmpty { "Artwork" }
        val destination = if (batch) "Creatiq-${cards.size}-${kind.extension}.zip"
            else "${stem(cards[0].title)}.${kind.extension}"
        setBusy(true)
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
                    setBusy(false)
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

    private fun openSketch(id: String) {
        val requestUptime = SystemClock.uptimeMillis()
        val requested = SystemClock.elapsedRealtimeNanos()
        openFrames.cancel()
        lastOpenTiming = null
        setBusy(true)
        (if (inGallery) galleryStatus else status).text = "Opening sketch…"
        val readCheckpoint = activeProject != id && drawing.canLoadDiskCheckpoint()
        io.execute {
            val readStart = SystemClock.elapsedRealtimeNanos()
            val result = runCatching { store.loadVersioned(id) }
            val readEnd = SystemClock.elapsedRealtimeNanos()
            val loaded = result.getOrNull()
            val cache = if (readCheckpoint && loaded != null && ClipBands.from(
                    LayerState(loaded.first.layers, loaded.first.active)).below.size >= LOWER_CHECKPOINT_GROUPS) {
                try {
                    coldComposite.read(loaded.second) { w, h, stride, pixels ->
                        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            if (bitmap.rowBytes == stride && bitmap.allocationByteCount.toLong() <= LOWER_CHECKPOINT_BYTES) {
                                bitmap.copyPixelsFromBuffer(pixels)
                                bitmap
                            } else { bitmap.recycle(); null }
                        } catch (t: Throwable) {
                            bitmap.recycle()
                            throw t
                        }
                    }
                } catch (_: RuntimeException) { null } catch (_: OutOfMemoryError) { null }
            } else null
            val cacheEnd = SystemClock.elapsedRealtimeNanos()
            runOnUiThread {
                if (!isDestroyed) {
                    val sketch = loaded?.first
                    if (sketch != null) {
                        val prepareStart = SystemClock.elapsedRealtimeNanos()
                        layerFrames.cancel()
                        layerTiming.clear()
                        val opened = drawing.openSketch(sketch, measurePhases = true,
                            allowRetainedCanvas = activeProject == id, diskBitmap = cache)
                        val prepareEnd = SystemClock.elapsedRealtimeNanos()
                        activeProject = id
                        persistedActiveLayer = sketch.active
                        dirty = false
                        showEditor("Saved sketch opened")
                        setBusy(false)
                        val uiEnd = SystemClock.elapsedRealtimeNanos()
                        val frames = LayerResponseFrames()
                        lastOpenTiming = ProjectOpenTiming(sketch.width.roundToInt(), sketch.height.roundToInt(),
                            sketch.layers.size, readStart - requested, readEnd - readStart,
                            prepareStart - cacheEnd, prepareEnd - prepareStart, uiEnd - prepareEnd,
                            opened.phases, frames, retainedCanvas = opened.retainedCanvas,
                            diskCheckpoint = opened.diskCheckpoint, cacheReadNs = if (readCheckpoint) cacheEnd - readEnd else 0)
                        openFrames.arm(requestUptime, frames, drawing)
                        drawing.scheduleLowerWarmup()
                        if (!opened.diskCheckpoint && !opened.retainedCanvas) writeColdCheckpoint(checkNotNull(loaded).second)
                    } else {
                        (if (inGallery) galleryStatus else status).text = "Could not open this sketch"
                        setBusy(false)
                    }
                } else cache?.recycle()
            }
        }
    }

    private fun writeColdCheckpoint(key: ByteArray) {
        val bitmap = drawing.borrowColdCheckpoint() ?: return
        io.execute {
            try {
                coldComposite.write(key, bitmap.width, bitmap.height, bitmap.rowBytes, bitmap::copyPixelsToBuffer)
            } catch (_: Exception) {
                // Cache failure is never a project error.
            } catch (_: OutOfMemoryError) {
                // The authoritative project remains available.
            } finally {
                runOnUiThread { drawing.finishColdCheckpointWrite(bitmap) }
            }
        }
    }

    private fun showEditor(message: String?) {
        resetLayerThumbnails()
        hasEditor = true
        inGallery = false
        editor.visibility = View.VISIBLE
        gallery.visibility = View.GONE
        grid.adapter = null
        editorStrip.showFromColor()
        if (message != null) status.text = message
        refreshButtons()
    }

    private fun replaceDraft(title: String, proceed: () -> Unit) {
        if (!dirty) proceed()
        else AlertDialog.Builder(this).setTitle(title)
            .setMessage("This will discard unsaved changes on the current canvas.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> proceed() }
            .show()
    }

    private fun setBusy(value: Boolean) {
        if (value) drawing.cancelLowerWarmup()
        busy = value
        drawing.locked = value
        refreshButtons()
    }

    private fun refreshButtons() {
        val editing = !busy && !drawing.selecting && !editingOpacity
        selectionScroll.visibility = if (drawing.selecting) View.VISIBLE else View.GONE
        opacityToolbar.visibility = if (editingOpacity) View.VISIBLE else View.GONE
        applyOpacity.isEnabled = !busy && layerOpacitySlider.progress != drawing.layerState.layer.opacity
        val maskMode = drawing.maskShade != null
        val alphaLock = drawing.layerState.layer.alphaLock
        selectionModeButton.text = drawing.selectionMode.label
        selectionModeButton.contentDescription = "Selection mode, ${drawing.selectionMode.label}"
        selectionShapeButton.text = if (drawing.selectionShape == SelectionShape.LASSO) "Lasso" else "Rect"
        applySelection.isEnabled = !busy && drawing.canApplySelection
        transformSelection.isEnabled = !busy && drawing.canMoveSelection
        copySelection.isEnabled = !busy
        undo.isEnabled = editing && drawing.canUndo
        redo.isEnabled = editing && drawing.canRedo
        val erase = drawing.erasing && !maskMode
        for (tool in EditorTool.entries) {
            val icon = editorStrip[tool]
            val enabled = when (tool) {
                EditorTool.SMUDGE -> editing && !maskMode
                EditorTool.ADJUSTMENTS -> editing && !maskMode && !drawing.adjustBusy
                EditorTool.GALLERY, EditorTool.SIZE_OPACITY -> !busy
                EditorTool.SELECTION, EditorTool.TRANSFORM -> !busy && !editingOpacity && !maskMode && !alphaLock
                EditorTool.ERASER -> editing && !maskMode
                else -> editing
            }
            if (icon.isEnabled != enabled) { icon.isEnabled = enabled; icon.invalidate() }
            val selected = when (tool) {
                EditorTool.LAYERS -> layerOverlay != null
                EditorTool.ADJUSTMENTS -> adjustDock != null
                EditorTool.SMUDGE -> drawing.smudging && adjustDock == null
                EditorTool.BRUSH -> !erase && adjustDock == null && !drawing.smudging
                EditorTool.ERASER -> erase && adjustDock == null && !drawing.smudging
                EditorTool.SELECTION -> drawing.selecting && !drawing.canMoveSelection
                EditorTool.TRANSFORM -> drawing.selecting && drawing.canMoveSelection
                else -> false
            }
            if (icon.isSelected != selected) { icon.isSelected = selected; icon.invalidate() }
        }
        val layer = drawing.layerState.layer
        editorStrip[EditorTool.LAYERS].contentDescription = "Layers, ${layer.name}" + if (layer.visible) "" else ", hidden"
        editorStrip[EditorTool.BRUSH].contentDescription = if (maskMode) "Done editing mask" else "Brush, $brushLabel"
        editorStrip[EditorTool.SIZE_OPACITY].contentDescription = if (railShowing) "Hide size and opacity" else "Show size and opacity"
        updateColorChrome()
        railColor.isEnabled = editing
        rail.visibility = if (railShowing) View.VISIBLE else View.GONE
        maskDone.visibility = if (maskMode) View.VISIBLE else View.GONE
        maskDone.isEnabled = editing
        val size = sizeSlider.seek
        size.isEnabled = editing
        size.contentDescription = if (erase) "Eraser size" else "Brush size"
        size.max = if (erase) 319 else 199
        size.progress = (if (erase) toolSettings.eraserDiameter else toolSettings.diameter) - 1
        opacitySlider.seek.isEnabled = editing && !erase && !maskMode
        opacitySlider.seek.progress = toolSettings.opacity - 1
        galleryNormalBar.visibility = if (selectingCards) View.GONE else View.VISIBLE
        gallerySelectionBar.visibility = if (selectingCards) View.VISIBLE else View.GONE
        galleryOperations.text = "${selectedCards.size} selected" + if (selectedCards.isEmpty()) "" else "  ⋯"
        galleryOperations.contentDescription = "${selectedCards.size} selected, project actions"
        galleryOperations.isEnabled = !busy && selectedCards.isNotEmpty()
        gallerySelect.isEnabled = !busy
        photo.isEnabled = !busy
        newCanvas.isEnabled = !busy && !selectingCards
        importSketch.isEnabled = !busy
        previous.visibility = if (page > 0 || hasNext) View.VISIBLE else View.GONE
        next.visibility = previous.visibility
        previous.isEnabled = !busy && page > 0
        next.isEnabled = !busy && hasNext
        grid.isEnabled = !busy
    }

    @Deprecated("Legacy back callback for this app's supported devices")
    override fun onBackPressed() {
        if (busy) return
        colorPanel?.let { it.close(); return }
        if (closeLayerOptions()) return
        if (layerOverlay != null) { closeLayersPanel(); return }
        if (inGallery && selectingCards) { setGallerySelection(false); return }
        if (editingOpacity) { endLayerOpacity(false); return }
        if (drawing.selecting) { drawing.cancelSelection(); return }
        if (!inGallery && drawing.maskShade != null) {
            drawing.leaveMask()
            status.text = "Drawing on artwork"
            refreshButtons()
            return
        }
        if (!inGallery) saveAndReturnToGallery() else super.onBackPressed()
    }

    @Deprecated("One-shot system document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_BRUSH_FILE || requestCode == CREATE_BRUSH_FILE) {
            onBrushFileResult(requestCode, resultCode, data?.data)
            return
        }
        if (requestCode == SAVE_EXPORT) {
            finishExport(resultCode, data)
            return
        }
        if (requestCode == PICK_PHOTO) {
            if (resultCode == RESULT_OK) data?.data?.let { if (busy) queuedPhoto = it else importPhoto(it) }
            return
        }
        if (requestCode != PICK_SKETCH || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (busy) queuedImport = uri else importProject(uri)
    }

    private fun importProject(uri: Uri) {
        setBusy(true)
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
                    setBusy(false)
                    if (stored?.isSuccess == true) {
                        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                        if (inGallery) showGallery(0) else status.text = message
                    } else (if (inGallery) galleryStatus else status).text = message
                }
            }
        }
    }

    override fun onStop() {
        // Leaving the app (home, app switcher, screen off): keep the open drawing safe in the gallery.
        if (::drawing.isInitialized && !inGallery && dirty && !busy && benchmark == null &&
            !drawing.selectionGestureInProgress && !drawing.selecting) saveSketch(quiet = true)
        super.onStop()
    }

    override fun onPause() {
        cancelBenchmark()
        openFrames.cancel()
        if (::drawing.isInitialized) drawing.cancelLowerWarmup()
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::drawing.isInitialized) {
            drawing.cancelLowerWarmup()
            drawing.trimMemory(level)
        }
    }

    override fun onDestroy() {
        benchmark?.cancel()
        benchmark = null
        colorPanel?.close()
        resetLayerThumbnails()
        layerThumbnailWorker.shutdown()
        if (::sizeSlider.isInitialized) {
            sizeSlider.seek.removeCallbacks(saveToolSettings)
            opacitySlider.seek.removeCallbacks(saveToolSettings)
            saveToolSettings.run()
        }
        if (::drawing.isInitialized) {
            drawing.cancelLowerWarmup()
            drawing.releaseRenderCheckpoints()
        }
        layerFrames.cancel()
        openFrames.cancel()
        dismissPngProgress()
        io.shutdown()
        super.onDestroy()
    }

    private fun writePreview(id: String, sketch: Sketch) {
        val bitmap = renderPreview(sketch)
        try {
            store.savePreview(id) { out -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun label(value: String) = TextView(this).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        text = value
    }
    private fun button(row: LinearLayout, name: String, click: () -> Unit) = Button(this).apply {
        text = name
        isAllCaps = false
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setPadding(0, 0, 0, 0)
        setOnClickListener { click() }
        row.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f))
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()
}
