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

internal const val PAGE_SIZE = 24
internal const val PICK_SKETCH = 17
internal const val SAVE_EXPORT = 18
internal const val PICK_BRUSH_FILE = 19
internal const val CREATE_BRUSH_FILE = 20
internal const val PICK_PHOTO = 21
internal const val INSERT_PHOTO = 23
internal const val TIMELAPSE_EXPORT = 24
internal enum class ExportKind(val mime: String, val extension: String) {
    PNG("image/png", "png"),
    PROJECT("application/octet-stream", "creatiq"),
    PSD("image/vnd.adobe.photoshop", "psd")
}

class MainActivity : Activity() {
    internal val io = Executors.newSingleThreadExecutor()
    internal val layerTiming = LayerTiming()
    internal val layerFrames = LayerFrameProbe()
    internal val openFrames = LayerFrameProbe()
    internal var lastOpenTiming: ProjectOpenTiming? = null
    internal var benchmark: StressBenchmark? = null
    internal var layersReadyMs = 0L
    internal val coldComposite by lazy { ColdCompositeFile(File(cacheDir, "creatiq-lower-cache.bin")) }
    internal lateinit var store: ProjectStore
    internal lateinit var editor: LinearLayout
    internal lateinit var gallery: LinearLayout
    internal lateinit var drawing: PenCanvas
    internal lateinit var status: TextView
    internal lateinit var galleryStatus: TextView
    internal lateinit var grid: GridView
    internal lateinit var undo: Button
    internal lateinit var redo: Button
    internal lateinit var applySelection: Button
    internal lateinit var selectionModeButton: Button
    internal lateinit var selectionShapeButton: Button
    internal lateinit var transformSelection: Button
    internal lateinit var editorStrip: EditorStrip
    internal lateinit var editorWorkspace: FrameLayout
    internal var layerOverlay: FrameLayout? = null
    internal var layerOptionsOverlay: View? = null
    /** Folders folded in the layers panel (not saved). */
    internal val collapsedGroups = HashSet<Int>()
    internal val layerThumbnailWorker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "Creatiq-layer-thumbnails")
    }
    internal class ThumbnailSession {
        val cancelled = AtomicBoolean(false)
        val cache = LayerThumbnailCache<Bitmap>()
        var busy = false
    }
    internal var thumbnailSession: ThumbnailSession? = null
    internal var onLayerThumbnailReady: ((LayerThumbnailKey, Bitmap?) -> Unit)? = null
    internal lateinit var selectionScroll: HorizontalScrollView
    internal lateinit var rail: LinearLayout
    internal var fullScreen = false
    /** TimelapseRecorder (Android 10+), kept as Any so older Android never loads the class. */
    internal var timelapseRecorder: Any? = null
    internal var pendingTimelapseExport: String? = null
    internal var fullScreenExit: View? = null
    internal lateinit var sizeSlider: VerticalToolSlider
    internal lateinit var opacitySlider: VerticalToolSlider
    internal lateinit var railColor: EditorIcon
    internal var fillChip: TextView? = null
    internal lateinit var maskDone: Button
    internal var railShowing = true
    internal lateinit var copySelection: Button
    internal lateinit var selectionToolbar: LinearLayout
    internal lateinit var opacityToolbar: LinearLayout
    internal lateinit var layerOpacitySlider: SeekBar
    internal lateinit var applyOpacity: Button
    internal var editingOpacity = false
    internal var pendingBrushFile: ByteArray? = null
    internal var brushTip = BrushTip.INK
    internal var customBrush: NamedBrush? = null
    /** Eraser and Smudge pick their own brush from the same library (like Procreate). */
    internal var eraserTip = BrushTip.INK
    internal var eraserBrush: NamedBrush? = null
    internal var smudgeTip = BrushTip.MEDIUM_AIRBRUSH
    internal var smudgeBrush: NamedBrush? = null
    internal var customBrushes: List<NamedBrush> = emptyList()
    internal val brushLabel get() = customBrush?.name ?: brushTip.label
    internal var toolSettings = BrushSettings()
    internal var activeInk = ArtistColor.from(DEFAULT_INK)
    internal var previousInk = ArtistColor.from(Color.WHITE)
    internal var colorPanel: ArtistColorPanel? = null
    internal var colorTab = ColorTab.DISC
    internal var harmonyMode = ColorHarmony.COMPLEMENTARY
    internal lateinit var next: Button
    internal lateinit var previous: Button
    internal lateinit var newCanvas: Button
    internal lateinit var importSketch: Button
    internal lateinit var photo: Button
    internal lateinit var gallerySelect: Button
    internal lateinit var galleryOperations: Button
    internal lateinit var galleryRename: Button
    internal lateinit var galleryDuplicate: Button
    internal lateinit var galleryDelete: Button
    internal lateinit var galleryNormalBar: LinearLayout
    internal lateinit var gallerySelectionBar: LinearLayout
    internal var selectingCards = false
    internal val selectedCards = linkedMapOf<String, Card>()
    internal var queuedPhoto: Uri? = null
    internal var activeProject: String? = null
    internal var persistedActiveLayer: Int? = null
    internal var hasEditor = false
    internal var dirty = false
    /** Counts edits, so an autosave knows whether the drawing changed while it was writing. */
    internal var editGeneration = 0L
    internal var autosaving = false
    internal var autosaveScheduled = false
    internal val autosaveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    internal val autosaveTask = Runnable { autosaveScheduled = false; runAutosave() }
    internal var busy = false
    internal var inGallery = true
    internal var page = 0
    internal var hasNext = false
    internal var preparedExport: File? = null
    internal var preparedPngTiming: PngPreparation? = null
    internal var pngProgress: AlertDialog? = null
    internal var pngStageLabel: TextView? = null
    internal var queuedImport: Uri? = null

    internal data class Card(val id: String, val title: String, val subtitle: String, val bitmap: Bitmap?)
    internal data class GalleryPage(val page: Int, val count: Int, val warning: Boolean, val cards: List<Card>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BuildConfigInfo.version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        CrashLog.install(filesDir)
        UiWatchdog.start(filesDir)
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
        fun savedTip(key: String, fallback: BrushTip): Pair<BrushTip, NamedBrush?> {
            val named = customBrushes.firstOrNull { it.name == preferences.getString("${key}Name", null) }
            val tip = named?.base ?: BrushTip.fromId(preferences.getInt(key, fallback.id))
                ?.takeIf { it in BrushTip.choices || it.def != null } ?: fallback
            return tip to named
        }
        savedTip("eraserTip", BrushTip.INK).let { (t, n) -> eraserTip = t; eraserBrush = n }
        savedTip("smudgeTip", BrushTip.MEDIUM_AIRBRUSH).let { (t, n) -> smudgeTip = t; smudgeBrush = n }
        toolSettings = BrushSettings(preferences.getInt("brushPx", 24),
            preferences.getInt("brushOpacity", 100), preferences.getInt("eraserPx", 64)).normalized()
        val container = FrameLayout(this).apply { setBackgroundColor(0xff17191e.toInt()) }
        editor = column()
        status = label("Creatiq • Draw with S Pen").apply {
            // Up to two lines, so long readings (timings, frame meter) are not cut off.
            maxLines = 2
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
        drawing.pickArmedChanged = { railColor.armed = it }
        drawing.shapeEditChanged = { state -> showShapeChip(state) }
        drawing.autoThreshold = getSharedPreferences("creatiq-tools", MODE_PRIVATE).getFloat("autoThreshold", .15f).coerceIn(0f, 1f)
        drawing.autoStatus = { message ->
            status.text = message
            getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit().putFloat("autoThreshold", drawing.autoThreshold).apply()
        }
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
        transformSelection = button(selectionToolbar, "Transform") { showTransformPanel() }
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
            if (!drawing.selecting) { closeTransformPanel(); closeSelectionPanel() }
            else if (selectionPanel == null) showSelectionPanel()
            selectionPanelRefresh?.invoke()
            if (transformPanel == null) status.text = if (!drawing.selecting) "Selection closed"
                else when (drawing.selectionMode) {
                    SelectionMode.ADD -> "Add · Draw another area, then choose Move"
                    SelectionMode.SUBTRACT -> "Subtract · Draw over the area to remove"
                    SelectionMode.MOVE -> "Drag inside to move · Use handles to transform"
                    SelectionMode.REPLACE -> if (drawing.canMoveSelection) "Drag inside to move · Use handles to transform"
                        else if (drawing.selectionShape == SelectionShape.LASSO) "Trace around the artwork"
                        else if (drawing.selectionShape == SelectionShape.ELLIPSE) "Drag an ellipse over the artwork"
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
            recordTimelapseFrame()
        }
        drawing.tapFeedback = { tap ->
            status.text = if (tap == CanvasTap.UNDO) "Undo · two-finger tap" else "Redo · three-finger tap"
        }
        drawing.tapMissed = { why -> status.text = "Finger tap not taken: $why" }
        drawing.mergeProgress = { done, total ->
            status.text = if (done >= total) "Saving the layer…" else "Drawing layers… $done / $total"
        }
        // Creatiq GL: how smooth panning and zooming are, measured frame by frame.
        if (BuildConfig.NATIVE_ENGINE) {
            val meter = FrameMeter(window, { drawing.navigating }, { drawing.layerState.layers.size }) { text ->
                runOnUiThread { status.text = text }
            }
            meter.start()
            drawing.navigationEnded = { meter.gestureEnded() }
        }
        drawing.toggleFullScreen = { setFullScreen(!fullScreen) }
        bindEditorLayout()
        container.addView(editor, FrameLayout.LayoutParams(-1, -1))

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = 0xff202020.toInt()
        gallery = column().apply { setBackgroundColor(0xff202020.toInt()) }
        val header = row().apply {
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24), 0, dp(22), 0)
        }
        // The brush-stroke C is the first letter of "Creatiq".
        val wordmark = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Creatiq"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        wordmark.addView(ImageView(this).apply {
            setImageResource(R.drawable.creatiq_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        wordmark.addView(label("reatiq").apply {
            textSize = 31f
            setTextColor(Color.WHITE)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            letterSpacing = -0.02f
            includeFontPadding = false
            maxLines = 1
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = -dp(3); bottomMargin = dp(2) })
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(wordmark, LinearLayout.LayoutParams(0, -2, 1f))
        newCanvas = galleryButton("+") { chooseCanvasSize(newCanvas) }.apply {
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
            horizontalSpacing = dp(14)
            verticalSpacing = dp(18)
            setPadding(dp(16), dp(18), dp(16), dp(12))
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
        // Selecting artworks: the actions are buttons, not a hidden menu.
        gallerySelectionBar = galleryPill().apply {
            gravity = Gravity.CENTER_VERTICAL
            fun action(caption: String, color: Int = 0xffededed.toInt(), click: () -> Unit) =
                galleryButton(caption) { if (!busy) click() }.also {
                    it.textSize = 14f
                    it.setPadding(dp(6), 0, dp(6), 0)
                    if (color != 0xffededed.toInt()) it.setTextColor(ColorStateList(
                        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(0xff6b6b6b.toInt(), color)))
                    // Tablets: buttons keep a set width and sit together in the middle.
                    addView(it, if (wideScreen) LinearLayout.LayoutParams(dp(108), dp(48))
                        else LinearLayout.LayoutParams(0, dp(48), 1f))
                }
            galleryRename = action("Rename") { selectedCards.values.singleOrNull()?.let { renameGalleryCard(it) } }
            galleryDuplicate = action("Duplicate") { mutateGalleryCards(selectedCards.values.toList(), delete = false) }
            galleryOperations = action("Export", 0xff54c7eb.toInt()) { chooseGalleryExport(selectedCards.values.toList()) }
            galleryDelete = action("Delete", 0xffff6b6b.toInt()) { confirmGalleryDelete(selectedCards.values.toList()) }
            action("Done", 0xff4d9bff.toInt()) { setGallerySelection(false) }.apply { typeface = Typeface.DEFAULT_BOLD }
        }
        val footer = FrameLayout(this).apply { setPadding(dp(12), dp(4), dp(12), dp(12)) }
        footer.addView(galleryNormalBar, FrameLayout.LayoutParams(-2, dp(52), Gravity.END))
        footer.addView(gallerySelectionBar, if (wideScreen)
            FrameLayout.LayoutParams(-2, dp(52), Gravity.CENTER_HORIZONTAL) else FrameLayout.LayoutParams(-1, dp(52)))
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
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                // At the gallery the app goes to the background, as Back did before.
                if (!handleBack()) moveTaskToBack(true)
            }
        }
        preparedExport = savedInstanceState?.getString("pendingExportName")
            ?.takeIf { it.matches(Regex("creatiq-export-[A-Za-z0-9_-]+[.]tmp")) }
            ?.let { File(cacheDir, it) }
        preparedPngTiming = if (preparedExport != null)
            PngPreparation.unpack(savedInstanceState?.getLongArray("preparedPngTiming"),
                savedInstanceState?.getString("preparedPngDetails")) else null
        if (preparedExport == null) showGallery(0)
        else {
            editor.visibility = View.INVISIBLE
            markBusy(true)
        }
    }

    internal fun bindEditorLayout() {
        editor.setBackgroundColor(0xff202020.toInt())
        editorStrip = EditorStrip(this, ::onEditorTool)
        colorDragSource(editorStrip[EditorTool.COLOR])
        // Tools scroll; the color swatch is pinned at the end so it can always be dragged out for ColorDrop.
        val toolbar = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        toolbar.addView(editorStrip, LinearLayout.LayoutParams(0, -1, 1f))
        toolbar.addView(editorStrip.colorIcon, LinearLayout.LayoutParams(dp(54), dp(55)).apply { rightMargin = dp(2) })
        editor.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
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
        // Procreate-style: the square under the sliders is an eyedropper. Tap it, then touch the canvas.
        railColor = EditorIcon(this, null, null, "Eyedropper", square = true).apply {
            dropper = true
            setOnClickListener {
                val on = !drawing.pickArmed
                drawing.pickArmed = on
                status.text = if (on) "Touch the canvas to pick a color" else "Eyedropper off"
            }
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
        // Just under the toolbar, left of the middle; Edit Shape sits right of it, so both can show.
        workspace.addView(fillChip, FrameLayout.LayoutParams(-2, dp(34), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(6)
        })
        fillChip?.gravity = Gravity.CENTER
        fillChip?.setPadding(dp(14), 0, dp(14), 0)
        fillChip?.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.translationX = -(v.width / 2f + dp(5)) }
        rail.addView(opacitySlider, LinearLayout.LayoutParams(dp(34), dp(110)))
        // Undo and redo leave the Selection panel open.
        undo = railButton("↶", "Undo") { drawing.undo(); refreshButtons() }
        redo = railButton("↷", "Redo") { drawing.redo(); refreshButtons() }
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
        // While a notice shows, the chips under the toolbar (Continue filling, Edit Shape, Selection on)
        // step down below it, so neither covers the other.
        fun moveChips() {
            val drop = if (status.visibility == View.VISIBLE) (status.height + dp(6)).toFloat() else 0f
            for (chip in listOf(fillChip, shapeChip, clipChip)) chip?.animate()?.translationY(drop)?.setDuration(150)?.start()
        }
        status.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moveChips() }
        val hideNotice = Runnable { status.visibility = View.GONE; moveChips() }
        status.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                status.removeCallbacks(hideNotice)
                status.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (!s.isNullOrEmpty()) status.postDelayed(hideNotice, 2800L)
                status.post { moveChips() }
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

    internal fun railButton(glyph: String, title: String, run: () -> Unit) = galleryButton(glyph, run).apply {
        setPadding(0, 0, 0, 0)
        textSize = 23f
        contentDescription = title
        tooltipText = title
        rail.addView(this, LinearLayout.LayoutParams(dp(44), dp(44)))
    }

    internal val saveToolSettings = Runnable {
        getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
            .putInt("brushPx", toolSettings.diameter)
            .putInt("brushOpacity", toolSettings.opacity)
            .putInt("eraserPx", toolSettings.eraserDiameter).apply()
    }

    internal fun setupRailSlider(bar: SeekBar, size: Boolean) {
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

    internal fun editorColor() = when (drawing.maskShade) {
        MaskShade.BLACK -> Color.BLACK
        MaskShade.GRAY -> 0xff808080.toInt()
        MaskShade.WHITE -> Color.WHITE
        null -> activeInk.argb
    }

    internal fun leaveEditorMask() {
        drawing.leaveMask()
        switchBrushTool(BrushTool.PAINT)
        status.text = "Drawing on artwork"
        refreshButtons()
    }

    /** Drag the current color out of [view] onto the canvas to fill an area (ColorDrop). A tap still opens colors. */
    internal fun colorDragSource(view: View) {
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

    internal fun onEditorTool(action: EditorTool) {
        if (busy) return
        if (action != EditorTool.COLOR && action != EditorTool.SIZE_OPACITY) drawing.exitFillMode()
        if (action != EditorTool.ADJUSTMENTS && action != EditorTool.SIZE_OPACITY && adjustDock != null) closeAdjustDock(apply = true)
        if (action != EditorTool.LAYERS) closeLayersPanel()
        // Brush, Eraser and Smudge toggle their own library (a second tap on the active one closes it);
        // closing it here first made Eraser and Smudge open it again at once.
        if (action != EditorTool.BRUSH && action != EditorTool.ERASER && action != EditorTool.SMUDGE) closeBrushLibrary()
        if (action != EditorTool.COLOR) colorPanel?.close()
        drawing.finishShapeEdit()
        // Another tool while writing: the text is added as it is (Cancel is the ✕).
        if (action != EditorTool.COLOR && action != EditorTool.SIZE_OPACITY) textPanelClose?.invoke(true)
        // Coming from Selection, Brush/Eraser/Smudge just become active again; a second tap opens the library.
        val fromSelection = drawing.selecting
        when (action) {
            EditorTool.BRUSH, EditorTool.ERASER, EditorTool.SMUDGE, EditorTool.ADJUSTMENTS -> keepSelectionForPainting()
            else -> {}
        }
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
            // Brush, Smudge and Eraser: the first tap picks the tool (with its own brush), a second tap opens the library.
            EditorTool.BRUSH -> when {
                drawing.maskShade != null && !drawing.smudging && !drawing.erasing -> leaveEditorMask()
                drawing.smudging || drawing.erasing || fromSelection -> { closeBrushLibrary(); switchBrushTool(BrushTool.PAINT) }
                else -> selectBrushTip()
            }
            EditorTool.ERASER -> if (drawing.erasing && !fromSelection) selectBrushTip()
                else { closeBrushLibrary(); switchBrushTool(BrushTool.ERASE) }
            EditorTool.SELECTION -> if (drawing.selecting) finishSelection() else beginSelection()
            // Tap Transform again to apply. With nothing selected it takes the whole layer's artwork.
            EditorTool.TRANSFORM -> when {
                transformPanel != null -> applyTransform()
                // The kept painting area becomes the selection to transform.
                !drawing.selecting && drawing.activeClip != null -> {
                    beginSelection()
                    if (drawing.canMoveSelection) showTransformPanel()
                }
                drawing.canMoveSelection -> showTransformPanel()
                drawing.selecting -> status.text = "Select an area first, then tap Transform"
                drawing.selectLayerContent() -> {
                    showTransformPanel()
                    // Transform did not open (too large): don't leave a selection behind it.
                    if (transformPanel == null) { drawing.cancelSelection(); refreshButtons() }
                }
                else -> status.text = "This layer is empty: nothing to transform"
            }
            EditorTool.ADJUSTMENTS -> if (adjustDock != null) closeAdjustDock(apply = true) else showAdjustDock()
            // Size and opacity (= strength) come from the sliders.
            EditorTool.SMUDGE -> if (drawing.smudging && !fromSelection) selectBrushTip()
                else { closeBrushLibrary(); switchBrushTool(BrushTool.SMUDGE) }
        }
    }

    // ---- Adjustments dock (bottom): choose a tool, tune it above the dock, Apply or Cancel. ----
    internal var adjustDock: View? = null
    internal var adjustControls: View? = null
    internal var transformPanel: View? = null
    internal var selectionPanel: View? = null
    internal var clipChip: View? = null
    internal var shapeChip: android.widget.Button? = null
    internal var textPanel: View? = null
    internal var textPanelClose: ((Boolean) -> Unit)? = null
    internal var selectionPanelRefresh: (() -> Unit)? = null
    internal var transformActions: View? = null
    internal var adjustTitle: View? = null
    internal var adjustActionsView: View? = null
    internal val adjustTiles = ArrayList<AdjustTile>()
    internal var adjustMain: SeekBar? = null

    /** The last benchmark report (finished or stopped early), shown again from Diagnostics. */
    internal var lastBenchmarkReport: String? = null
    internal var benchmarkPartial: ((String) -> String)? = null

    internal fun showSelectionTransform() {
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
    internal var brushOverlay: View? = null
    internal var brushLibrarySet: BrushSet? = null

    internal val brushPreviews = object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    internal fun chooseColor() {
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
                    // Choosing a color while erasing goes back to the Brush (with its own brush).
                    if (drawing.erasing) switchBrushTool(BrushTool.PAINT)
                    else { drawing.setTool(false, activeInk.argb); updateColorChrome() }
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

    internal fun updateColorChrome() {
        val label = drawing.maskShade?.label?.let { "Mask shade, $it" } ?: "Color, ${colorHex(activeInk.argb)}"
        val swatch = editorColor()
        editorStrip[EditorTool.COLOR].contentDescription = label
        editorStrip[EditorTool.COLOR].swatch = swatch
        railColor.contentDescription = "Eyedropper · $label"
        railColor.swatch = swatch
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


    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closeLayersPanel()
        colorPanel?.close()
        if (::grid.isInitialized) {
            updateGalleryColumns(grid)
            (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
        }
    }

    internal class PhotoSizeException : IllegalArgumentException()

    internal fun showEditor(message: String?) {
        timelapseNewArtwork()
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

    internal fun replaceDraft(title: String, proceed: () -> Unit) {
        if (!dirty) proceed()
        else AlertDialog.Builder(this).setTitle(title)
            .setMessage("This will discard unsaved changes on the current canvas.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> proceed() }
            .show()
    }

    internal fun markBusy(value: Boolean) {
        if (value) drawing.cancelLowerWarmup()
        busy = value
        drawing.locked = value
        refreshButtons()
    }

    internal fun refreshButtons() {
        // An unmoved selection does not block painting: picking a tool keeps it as the painting area.
        val editing = !busy && !editingOpacity && (!drawing.selecting || drawing.canKeepSelection)
        refreshClipChip()
        // The Selection and Transform panels replace the old selection strip.
        selectionScroll.visibility = View.GONE
        selectionPanelRefresh?.invoke()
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
                // While selecting, the painting tools are not in use: only Selection (or Transform) shows active.
                EditorTool.SMUDGE -> drawing.smudging && adjustDock == null && !drawing.selecting
                EditorTool.BRUSH -> !erase && adjustDock == null && !drawing.smudging && !drawing.selecting
                EditorTool.ERASER -> erase && adjustDock == null && !drawing.smudging && !drawing.selecting
                EditorTool.SELECTION -> drawing.selecting && transformPanel == null
                EditorTool.TRANSFORM -> transformPanel != null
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
        galleryOperations.isEnabled = !busy && selectedCards.isNotEmpty()
        galleryDuplicate.isEnabled = !busy && selectedCards.isNotEmpty()
        galleryDelete.isEnabled = !busy && selectedCards.isNotEmpty()
        galleryRename.isEnabled = !busy && selectedCards.size == 1
        if (inGallery && selectingCards && !busy) galleryStatus.text =
            if (selectedCards.isEmpty()) "Tap artworks to select them" else "${selectedCards.size} selected"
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

    @Deprecated("Android 12 and older; newer versions use the back callback registered in onCreate")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    /**
     * Back: closes what is open, else leaves the artwork. False at the gallery (nothing left to close).
     * From Android 13 on, back arrives through an OnBackInvokedCallback: apps targeting Android 16
     * no longer get onBackPressed there.
     */
    private fun handleBack(): Boolean {
        if (busy) return true
        if (fullScreen) { setFullScreen(false); return true }
        handleBackSteps()
        return backHandled
    }

    private var backHandled = true

    private fun handleBackSteps() {
        backHandled = true
        colorPanel?.let { it.close(); return }
        textPanelClose?.let { it(false); return }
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
        if (!inGallery) saveAndReturnToGallery() else backHandled = false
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
        if (requestCode == TIMELAPSE_EXPORT) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) writeTimelapse(uri) else pendingTimelapseExport = null
            return
        }
        if (requestCode == INSERT_PHOTO) {
            if (resultCode == RESULT_OK) data?.data?.let { if (!busy) insertPhotoLayer(it) }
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

    override fun onStop() {
        if (::drawing.isInitialized) endTimelapse()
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

    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    internal fun label(value: String) = TextView(this).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        text = value
    }
    internal fun button(row: LinearLayout, name: String, click: () -> Unit) = Button(this).apply {
        text = name
        isAllCaps = false
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setPadding(0, 0, 0, 0)
        setOnClickListener { click() }
        row.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f))
    }

    internal fun dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()

    /** Tablets (smallest width ≥ 600 dp): panels float at a set width instead of spanning the screen. */
    internal val wideScreen get() = resources.configuration.smallestScreenWidthDp >= 600

    /** Width of a bottom panel: the whole width on phones, [tablet] dp (at most the screen) on tablets. */
    internal fun panelWidth(tablet: Int = 560): Int = if (wideScreen) dp(tablet) else -1
}
