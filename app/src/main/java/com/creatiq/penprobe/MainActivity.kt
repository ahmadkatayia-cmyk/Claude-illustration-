package com.creatiq.penprobe

import android.app.Activity
import android.app.ActivityManager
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
    PROJECT("application/octet-stream", "creatiq")
}

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val layerTiming = LayerTiming()
    private val layerFrames = LayerFrameProbe()
    private val openFrames = LayerFrameProbe()
    private var lastOpenTiming: ProjectOpenTiming? = null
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
            ?.takeIf { it in BrushTip.choices } ?: BrushTip.INK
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
        drawing.setBrushSettings(toolSettings)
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
                drawing.layerState.layers.size >= MAX_LAYERS ->
                    "No layer added: this project has all $MAX_LAYERS layers."
                !drawing.canMoveSelection -> "Finish drawing a selection first."
                !drawing.canCopySelection -> "Apply or cancel the move, then select an area to copy."
                drawing.copySelectedArtwork() ->
                    "New layer: ${drawing.layerState.layer.name} (${drawing.layerState.layers.size}/$MAX_LAYERS)"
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
        drawing.historyChanged = {
            dirty = true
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

    private fun onEditorTool(action: EditorTool) {
        if (busy) return
        if (action != EditorTool.LAYERS) closeLayersPanel()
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
                drawing.maskShade != null -> leaveEditorMask()
                drawing.erasing -> {
                    drawing.setTool(false, activeInk.argb)
                    refreshButtons()
                }
                else -> selectBrushTip()
            }
            EditorTool.ERASER -> {
                drawing.setTool(true, activeInk.argb)
                refreshButtons()
            }
            EditorTool.SELECTION -> if (drawing.selecting) drawing.cancelSelection() else chooseSelectionShape()
            EditorTool.TRANSFORM -> when {
                drawing.canMoveSelection -> showSelectionTransform()
                drawing.selecting -> status.text = "Select an area first, then tap Transform"
                else -> chooseSelectionShape(forTransform = true)
            }
            EditorTool.SMUDGE, EditorTool.ADJUSTMENTS -> Unit
        }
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
            addView(layerList)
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

        fun bindLayerTap(view: View, click: (Long) -> Unit) {
            var releaseMs = -1L
            view.setOnTouchListener { _, event ->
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

        fun updateCapacity() {
            val n = drawing.layerState.layers.size
            add.isEnabled = n < MAX_LAYERS
            add.contentDescription = if (add.isEnabled) "Add layer, $n of $MAX_LAYERS used" else "Layer limit reached"
            add.background = gallerySurface(if (add.isEnabled) 0xff087bf2.toInt() else 0xff424853.toInt(), 13)
            val target = ((rowHeight + rowSpacing) * n).coerceAtMost(verticalLimit)
            if (scroll.layoutParams.height != target) scroll.layoutParams = scroll.layoutParams.apply { height = target }
        }

        fun scrollToActive() {
            val state = drawing.layerState
            val pos = state.layers.lastIndex - state.active
            scroll.post { scroll.smoothScrollTo(0, (rowHeight + rowSpacing) * pos) }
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

        fun options() {
            val state = drawing.layerState
            val layer = state.layer
            val index = state.active
            revealed?.close()
            val items = mutableListOf<Pair<String, () -> Unit>>()
            items += "Rename" to { showLayerRename { redraw() } }
            items += "Opacity · ${layer.opacity}%" to { closeLayersPanel(); beginLayerOpacity() }
            items += (if (layer.alphaLock) "Turn Alpha Lock off" else "Alpha Lock") to {
                drawing.toggleAlphaLock()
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
            val canUp = if (layer.clipped) index < state.layers.lastIndex else group.end < state.layers.size
            val canDown = if (layer.clipped) index > 1 else index > 0
            if (canUp) items += "Move up" to { if (drawing.moveLayer(1)) { redraw(); scrollToActive() } }
            if (canDown) items += "Move down" to { if (drawing.moveLayer(-1)) { redraw(); scrollToActive() } }
            if (state.layers.size < MAX_LAYERS) items += "Duplicate" to { duplicate(index) }
            if (state.layers.size > 1) items += "Delete…" to { deletion(index, layer) }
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

        redraw = {
            val state = drawing.layerState
            val offset = scroll.scrollY
            revealed = null
            thumbViews.clear()
            updateRowSelection.clear()
            layerList.removeAllViews()
            for (index in state.layers.indices.reversed()) {
                val layer = state.layers[index]
                val entry = row().apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    setPadding(dp(5), 0, dp(4), 0)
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
                val opacity = galleryButton("N") {
                    if (drawing.layerState.active != index) drawing.selectLayer(index)
                    closeLayersPanel()
                    beginLayerOpacity()
                }.apply {
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(0xff66adee.toInt())
                    setPadding(0, 0, 0, 0)
                    background = gallerySurface(0xff1d2733.toInt(), 9, 0xff495364.toInt())
                    contentDescription = "${layer.name}, Normal, opacity ${layer.opacity} percent"
                    tooltipText = "Opacity ${layer.opacity}%"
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
                    entry.background = galleryShape(if (active) 0xff263b53.toInt() else 0xff272d36.toInt(),
                        12, if (active) 0xff258cfc.toInt() else 0xff3b4350.toInt())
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
                    state.layers.size < MAX_LAYERS) { duplicate(index) }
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
                titleBox.setOnLongClickListener { swipeRow.reveal(); true }
                image.setOnLongClickListener { swipeRow.reveal(); true }
                layerList.addView(swipeRow, LinearLayout.LayoutParams(-1, rowHeight).apply { bottomMargin = rowSpacing })
            }
            updateCapacity()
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

    private fun showLayerDiagnostics() {
        val labels = arrayOf("Memory details", "Layer timing", "Open timing")
        AlertDialog.Builder(this).setTitle("Diagnostics").setItems(labels) { _, index ->
            val details = when (index) {
                0 -> drawing.renderMemoryDetails()
                1 -> layerTiming.report()
                else -> lastOpenTiming?.report() ?: "Open a saved project from Gallery first."
            }
            AlertDialog.Builder(this).setTitle(labels[index]).setMessage(details).setPositiveButton("Done", null).show()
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

    private fun selectBrushTip() {
        val tips = BrushTip.choices
        val names = listOf("HB Pencil · soft graphite grain", "Smooth Ink · clean solid line",
            "Dry Gouache · broad bristle texture") + customBrushes.map { "${it.name} · Custom" }
        val selected = customBrush?.let { tips.size + customBrushes.indexOf(it) } ?: tips.indexOf(brushTip)
        AlertDialog.Builder(this).setTitle("Brush tips")
            .setSingleChoiceItems(names.toTypedArray(), selected) { dialog, index ->
                if (index < tips.size) useBrush(tips[index], null)
                else customBrushes[index - tips.size].let { useBrush(it.base, it) }
                dialog.dismiss()
            }
            .setNeutralButton("Brush Studio") { _, _ -> showBrushStudio() }
            .setPositiveButton("Brush files") { _, _ -> showBrushFiles() }
            .setNegativeButton("Close", null).show()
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

    private fun showBrushStudio() {
        drawing.completeCurrentStroke()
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
        val dialog = AlertDialog.Builder(this)
            .setTitle("Brush & eraser")
            .setView(body)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset", null)
            .setPositiveButton("Done") { _, _ ->
                toolSettings = BrushSettings(brush.progress + 1, opacity.progress + 1, eraser.progress + 1)
                drawing.setBrushSettings(toolSettings)
                getSharedPreferences("creatiq-tools", MODE_PRIVATE).edit()
                    .putInt("brushPx", toolSettings.diameter)
                    .putInt("brushOpacity", toolSettings.opacity)
                    .putInt("eraserPx", toolSettings.eraserDiameter).apply()
                refreshButtons()
                status.text = if (drawing.erasing) "Eraser · ${toolSettings.eraserDiameter} px"
                    else "Brush · ${toolSettings.diameter} px · ${toolSettings.opacity}%"
            }.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val defaults = BrushSettings()
            brush.progress = defaults.diameter - 1
            opacity.progress = defaults.opacity - 1
            eraser.progress = defaults.eraserDiameter - 1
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
            .setItems(arrayOf("PNG image", "Editable project (.creatiq)")) { _, selection ->
                startExport(if (selection == 0) ExportKind.PNG else ExportKind.PROJECT)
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
            .setTitle("Exporting PNG")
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

    private fun saveSketch(closeAfter: Boolean = false) {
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
                            Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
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
                EditorTool.SMUDGE, EditorTool.ADJUSTMENTS -> false
                EditorTool.GALLERY, EditorTool.SIZE_OPACITY -> !busy
                EditorTool.SELECTION, EditorTool.TRANSFORM -> !busy && !editingOpacity && !maskMode && !alphaLock
                EditorTool.ERASER -> editing && !maskMode
                else -> editing
            }
            if (icon.isEnabled != enabled) { icon.isEnabled = enabled; icon.invalidate() }
            val selected = when (tool) {
                EditorTool.LAYERS -> layerOverlay != null
                EditorTool.BRUSH -> !erase
                EditorTool.ERASER -> erase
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

    override fun onPause() {
        openFrames.cancel()
        if (::drawing.isInitialized) drawing.cancelLowerWarmup()
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::drawing.isInitialized) {
            drawing.cancelLowerWarmup()
            drawing.releaseRenderCheckpoints()
        }
    }

    override fun onDestroy() {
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

// All erase operations run on transparent, software-backed layer surfaces before compositing.
private val ERASE_BLEND = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
private val CLIP_BLEND = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)

private fun groupRasterBudget(context: Context): Long {
    val manager = context.getSystemService(ActivityManager::class.java)
        ?: return GROUP_RASTER_MIN_BYTES
    val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    return groupRasterBudget(info.totalMem, manager.isLowRamDevice)
}

private fun maskCoveragePaint(filtered: Boolean = false) = Paint(if (filtered) Paint.FILTER_BITMAP_FLAG else 0).apply {
    // Red contains the coverage to hide. Convert it to alpha for destination-out.
    colorFilter = ColorMatrixColorFilter(floatArrayOf(
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        1f, 0f, 0f, 0f, 0f
    ))
    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
}

private fun applySavedMask(canvas: Canvas, layer: SketchLayer, brush: StrokeInk, scale: Float,
                           offset: Int, paint: Paint, profile: PngRenderProfile? = null) {
    val strokes = layer.mask?.takeIf { it.isNotEmpty() } ?: return
    // The layer itself is already isolated. Replaying on a strip bounds the mask workspace.
    val save = canvas.saveLayer(null, paint)
    try {
        canvas.drawColor(Color.BLACK)
        drawVectorLayer(canvas, SketchLayer(strokes = strokes), brush, scale,
            0f, -offset.toFloat(), profile = profile)
    } finally {
        tracePngBlend(profile) { canvas.restoreToCount(save) }
    }
}

private object BrushGrain {
    private const val EDGE = 96
    private val cache = LinkedHashMap<Int, List<Bitmap>>(16, .75f, true)

    @Synchronized
    fun tiles(tip: BrushTip, amount: Int): List<Bitmap> {
        val key = tip.id * 256 + amount
        return cache[key] ?: List(if (tip == BrushTip.HB) 3 else 1) { level ->
            val pixels = IntArray(EDGE * EDGE) { i ->
                if (tip.grainOn(i % EDGE, i / EDGE, level, amount)) Color.WHITE else Color.TRANSPARENT
            }
            Bitmap.createBitmap(pixels, EDGE, EDGE, Bitmap.Config.ARGB_8888)
        }.also {
            cache[key] = it
            if (cache.size > 12) cache.remove(cache.keys.first())
        }
    }
}

/** A renderer owns its Paint/shaders; immutable tile pixels can be shared by editor and export. */
private class StrokeInk {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var photoKey = java.lang.ref.WeakReference<LayerImage>(null)
    private var photoBitmap = java.lang.ref.WeakReference<Bitmap>(null)
    private var photoSample = 0
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val photoBounds = RectF()

    fun drawPhoto(canvas: Canvas, image: LayerImage, scale: Float, left: Float, top: Float) {
        var sample = 1
        while (sample * 2 * scale <= 1f && sample < 64) sample *= 2
        val cached = photoBitmap.get()
        val bitmap = if (cached != null && photoKey.get() === image && photoSample == sample) cached else {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(image.png, 0, image.png.size, options) ?: return
            photoKey = java.lang.ref.WeakReference(image)
            photoBitmap = java.lang.ref.WeakReference(decoded)
            photoSample = sample
            decoded
        }
        photoBounds.set(left, top, left + image.width * scale, top + image.height * scale)
        canvas.drawBitmap(bitmap, null, photoBounds, photoPaint)
    }
    val alphaLockPaint = Paint().apply { xfermode = CLIP_BLEND }
    private var textureKey = -1
    private var textures = emptyList<BitmapShader>()
    private val matrix = Matrix()
    private var shading: List<BitmapShader>? = null
    private var filterColor = 0
    private var tint: PorterDuffColorFilter? = null
    private var boundTip = BrushTip.CLASSIC
    private var boundScale = 0f
    private var boundLeft = 0f
    private var boundTop = 0f
    private var boundLevel = -1
    private var boundAmount = 0

    private fun shaders(tip: BrushTip, amount: Int): List<BitmapShader> {
        val key = tip.id * 256 + amount
        if (textureKey != key) {
            textures = BrushGrain.tiles(tip, amount)
                .map { BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
            textureKey = key
        }
        return textures
    }

    fun warm(tip: BrushTip, recipe: BrushRecipe) { if (tip.hasGrain) shaders(tip, recipe.grain) }

    fun bind(color: Int, erase: Boolean, tip: BrushTip, scale: Float, left: Float, top: Float,
             recipe: BrushRecipe = BrushRecipe.BASE) {
        val opaque = color or Color.BLACK
        paint.color = if (erase) Color.BLACK else opaque
        paint.xfermode = if (erase) ERASE_BLEND else null
        if (erase || !tip.hasGrain) {
            paint.shader = null
            paint.colorFilter = null
            shading = null
            boundTip = BrushTip.CLASSIC
        } else {
            if (tint == null || filterColor != opaque) {
                tint = PorterDuffColorFilter(opaque, PorterDuff.Mode.SRC_IN)
                filterColor = opaque
            }
            paint.colorFilter = tint
            if (tip != boundTip || recipe.grain != boundAmount ||
                scale != boundScale || left != boundLeft || top != boundTop) {
                shading = shaders(tip, recipe.grain)
                val pixelSize = scale * if (tip == BrushTip.HB) 1f else 1.25f
                matrix.setScale(pixelSize, pixelSize)
                matrix.postTranslate(left, top)
                shading?.forEach { it.setLocalMatrix(matrix) }
                boundTip = tip
                boundAmount = recipe.grain
                boundScale = scale
                boundLeft = left
                boundTop = top
                boundLevel = -1
            }
        }
    }

    fun dab(canvas: Canvas, tip: BrushTip, x: Float, y: Float, radius: Float, force: Float) {
        val grain = shading
        if (grain != null) {
            val level = tip.grainLevel(force)
            if (level != boundLevel) {
                paint.shader = grain[level]
                boundLevel = level
            }
        }
        when (tip) {
            BrushTip.HB -> canvas.drawOval(x - radius, y - radius * .73f,
                x + radius, y + radius * .73f, paint)
            BrushTip.GOUACHE -> canvas.drawRoundRect(x - radius, y - radius * .82f,
                x + radius, y + radius * .82f, radius * .27f, radius * .27f, paint)
            else -> canvas.drawCircle(x, y, radius, paint)
        }
    }
}

private fun outlinePath(path: Path, points: List<SelectionPoint>, scale: Float = 1f,
                        dx: Float = 0f, dy: Float = 0f, closed: Boolean = true) {
    path.rewind()
    path.fillType = Path.FillType.EVEN_ODD
    for (i in points.indices) {
        val p = points[i]
        val x = p.x * scale + dx
        val y = p.y * scale + dy
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (closed && points.isNotEmpty()) path.close()
}

private fun selectionPath(path: Path, move: SelectionMove, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f): Boolean {
    if (move.parts.isEmpty()) {
        if (move.isLasso) outlinePath(path, move.outline, scale, dx, dy)
        else {
            path.rewind()
            path.addRect(move.left * scale + dx, move.top * scale + dy,
                move.right * scale + dx, move.bottom * scale + dy, Path.Direction.CW)
        }
        return true
    }
    path.rewind()
    val operand = Path()
    for (part in move.parts) {
        selectionPath(operand, part.shape)
        if (!path.op(operand, if (part.subtract) Path.Op.DIFFERENCE else Path.Op.UNION)) return false
    }
    // Defensive clamp for a decoded selection. Never modify pixels beyond the stored source bounds.
    operand.rewind()
    operand.addRect(move.left.toFloat(), move.top.toFloat(), move.right.toFloat(), move.bottom.toFloat(), Path.Direction.CW)
    if (!path.op(operand, Path.Op.INTERSECT)) return false
    if (scale != 1f || dx != 0f || dy != 0f) path.transform(Matrix().apply {
        setScale(scale, scale)
        postTranslate(dx, dy)
    })
    return true
}

private fun applySelectionTransform(canvas: Canvas, m: SelectionMove, scale: Float, dx: Float, dy: Float) {
    val pivotX = m.centerX * scale
    val pivotY = m.centerY * scale
    canvas.translate(dx, dy)
    canvas.rotate(m.degrees, pivotX, pivotY)
    canvas.scale(m.factor, m.factor, pivotX, pivotY)
}

/** A bounded cropped copy handles pixels that rotate or scale across source rows. */
private fun transformLayerPixels(bitmap: Bitmap, canvas: Canvas, area: SelectionMove,
                                 raster: SelectionMove, scale: Float, originX: Int, originY: Int) {
    val cut = Path()
    if (area.hasPath) {
        if (!selectionPath(cut, area, scale) || cut.isEmpty) return
    }
    else cut.addRect(raster.left.toFloat(), raster.top.toFloat(), raster.right.toFloat(),
        raster.bottom.toFloat(), Path.Direction.CW)
    val crop = Bitmap.createBitmap(raster.width, raster.height, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    try {
        val cropped = Canvas(crop)
        cropped.translate(-raster.left.toFloat(), -raster.top.toFloat())
        cropped.clipPath(cut)
        cropped.drawBitmap(bitmap, null,
            Rect(originX, originY, originX + bitmap.width, originY + bitmap.height), null)
        canvas.save()
        if (canvas.clipPath(cut)) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
        canvas.save()
        applySelectionTransform(canvas, area, scale, raster.dx.toFloat(), raster.dy.toFloat())
        canvas.drawBitmap(crop, null, Rect(raster.left, raster.top, raster.right, raster.bottom), paint)
        canvas.restore()
    } finally {
        crop.recycle()
    }
}

/** Cut and paste in overlapping-safe blocks. Only a 64-row temporary is needed. */
private fun moveLayerPixels(bitmap: Bitmap, canvas: Canvas, area: SelectionMove, scale: Float,
                            region: ReplayRegion?, documentWidth: Int, documentHeight: Int) {
    val originX = region?.left ?: 0
    val originY = region?.top ?: 0
    val m = area.raster(scale, documentWidth, documentHeight)
    if (area.transformed) {
        transformLayerPixels(bitmap, canvas, area, m, scale, originX, originY)
        return
    }
    if (!m.moved) return
    val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    val source = Rect(m.left, m.top, m.right, m.bottom)
    val cut = if (area.hasPath) {
        val shape = Path()
        if (!selectionPath(shape, area, scale) || shape.isEmpty) return
        shape
    } else null
    val scratch = Bitmap.createBitmap(m.width, minOf(64, m.height), Bitmap.Config.ARGB_8888)
    val temporary = Canvas(scratch)
    val paste = cut?.let { Path(it).apply { offset(m.dx.toFloat(), m.dy.toFloat()) } }
    val read = Rect()
    val block = Rect()
    val write = Rect()
    try {
        var processed = 0
        while (processed < m.height) {
            val count = minOf(scratch.height, m.height - processed)
            val y = m.blockTop(processed, count)
            read.set(m.left, y, m.right, y + count)
            block.set(0, 0, m.width, count)
            write.set(read)
            write.offset(m.dx, m.dy)
            read.offset(-originX, -originY)
            temporary.drawBitmap(bitmap, read, block, replace)
            // Pixels under the destination that were inside the cut must be transparent.
            canvas.save()
            if (canvas.clipRect(write)) {
                if (paste != null) canvas.clipPath(paste)
                canvas.save()
                if (if (cut == null) canvas.clipRect(source) else canvas.clipPath(cut)) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                }
                canvas.restore()
                canvas.drawBitmap(scratch, block, write, null)
            }
            canvas.restore()
            processed += count
        }
        val dest = Rect(source).apply { offset(m.dx, m.dy) }
        canvas.save()
        val cleared = if (cut != null && paste != null) canvas.clipPath(cut) && canvas.clipOutPath(paste)
            else canvas.clipRect(source) && canvas.clipOutRect(dest)
        if (cleared) canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
    } finally {
        scratch.recycle()
    }
}

private fun drawVectorLayer(canvas: Canvas, layer: SketchLayer, brush: StrokeInk, scale: Float,
                            left: Float, top: Float, isolated: Bitmap? = null,
                            region: ReplayRegion? = null, documentWidth: Int = isolated?.width ?: 0,
                            documentHeight: Int = isolated?.height ?: 0, profile: PngRenderProfile? = null,
                            shouldCancel: (() -> Boolean)? = null) {
    val replayStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
    var selectionsNs = 0L
    val clearOutside by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    }
    val clip = canvas.clipBounds
    layer.image?.let { brush.drawPhoto(canvas, it, scale, left, top) }
    for (stroke in layer.strokes) {
        if (shouldCancel?.invoke() == true) throw CancellationException()
        val edit = stroke.selection
        if (edit != null) {
            val selectionStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            if (stroke.retainSelection) {
                val path = Path()
                check(selectionPath(path, edit, scale, left, top))
                path.toggleInverseFillType()
                canvas.drawPath(path, clearOutside)
            } else {
                moveLayerPixels(checkNotNull(isolated), canvas, edit, scale, region, documentWidth, documentHeight)
            }
            if (profile != null) selectionsNs += SystemClock.elapsedRealtimeNanos() - selectionStart
            continue
        }
        val bbox = stroke.bounds
        val l = left + bbox.left * scale - 1f
        val t = top + bbox.top * scale - 1f
        val r = left + bbox.right * scale + 1f
        val b = top + bbox.bottom * scale + 1f
        if (r <= clip.left || b <= clip.top || l >= clip.right || t >= clip.bottom) continue
        val alpha = if (stroke.erase) 255 else stroke.color ushr 24
        val group = when {
            stroke.alphaLocked -> {
                brush.alphaLockPaint.alpha = alpha
                canvas.saveLayer(maxOf(l, clip.left.toFloat()), maxOf(t, clip.top.toFloat()),
                    minOf(r, clip.right.toFloat()), minOf(b, clip.bottom.toFloat()), brush.alphaLockPaint)
            }
            alpha < 255 -> canvas.saveLayerAlpha(maxOf(l, clip.left.toFloat()), maxOf(t, clip.top.toFloat()),
                minOf(r, clip.right.toFloat()), minOf(b, clip.bottom.toFloat()), alpha)
            else -> -1
        }
        brush.bind(stroke.color, stroke.erase, stroke.tip, scale, left, top, stroke.recipe)
        var last = stroke.points.first()
        brush.dab(canvas, stroke.tip, left + last.x * scale, top + last.y * scale, last.radius * scale, last.force)
        for (i in 1 until stroke.points.size) {
            val dot = stroke.points[i]
            val margin = maxOf(last.radius, dot.radius) * scale + 1f
            if (left + maxOf(last.x, dot.x) * scale + margin >= clip.left &&
                left + minOf(last.x, dot.x) * scale - margin <= clip.right &&
                top + maxOf(last.y, dot.y) * scale + margin >= clip.top &&
                top + minOf(last.y, dot.y) * scale - margin <= clip.bottom) {
                paintSegment(canvas, brush, stroke.tip, scale, left, top, last, dot, stroke.recipe)
            }
            last = dot
        }
        if (group != -1) canvas.restoreToCount(group)
    }
    brush.paint.xfermode = null
    if (profile != null) profile.replay(SystemClock.elapsedRealtimeNanos() - replayStart, selectionsNs)
}

private inline fun tracePngBlend(profile: PngRenderProfile?, draw: () -> Unit) {
    if (profile == null) {
        draw()
        return
    }
    val start = SystemClock.elapsedRealtimeNanos()
    draw()
    profile.blend(SystemClock.elapsedRealtimeNanos() - start)
}

/** PNG/thumbnail replay uses the same stack rules as the editor.
 *  Strips suffice unless an operation has to read pixels from another row. */
private fun renderClippedProject(sketch: Sketch, bitmap: Bitmap, scale: Float, profile: PngRenderProfile?) {
    val out = Canvas(bitmap)
    out.drawColor(Color.WHITE)
    val ink = StrokeInk()
    val over = Paint()
    val atop = Paint().apply { xfermode = CLIP_BLEND }
    val coveragePaint by lazy(LazyThreadSafetyMode.NONE) { maskCoveragePaint() }
    val w = bitmap.width
    val h = bitmap.height
    val from = Rect()
    val to = Rect()
    val stripRows = minOf(256, h)
    var smallBase: Bitmap? = null
    var smallChild: Bitmap? = null
    var fullBase: Bitmap? = null
    var fullChild: Bitmap? = null

    fun replay(surface: Bitmap, layer: SketchLayer, offset: Int, count: Int) {
        surface.eraseColor(Color.TRANSPARENT)
        val c = Canvas(surface)
        c.clipRect(0, 0, w, count)
        drawVectorLayer(c, layer, ink, scale, 0f, -offset.toFloat(), surface, profile = profile)
        if (!layer.mask.isNullOrEmpty()) applySavedMask(c, layer, ink, scale, offset, coveragePaint, profile)
    }

    try {
        for (group in clipGroups(sketch.layers)) {
            if (!group.base.drawsInk()) continue
            val children = group.children.filter { it.drawsInk() }
            val groupStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            try {
                val baseMoves = group.base.strokes.any(Stroke::readsOtherRows)
                val childMoves = children.any { l -> l.strokes.any(Stroke::readsOtherRows) }
                over.alpha = layerAlpha(group.base.opacity)
                if (baseMoves || childMoves) {
                    if (childMoves && w.toLong() * h > 8_388_608L) throw ExportSizeException()
                    val base = fullBase ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fullBase = it }
                    replay(base, group.base, 0, h)
                    val dest = Canvas(base)
                    for (child in children) {
                        atop.alpha = layerAlpha(child.opacity)
                        if (child.strokes.any(Stroke::readsOtherRows)) {
                            val layer = fullChild ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fullChild = it }
                            replay(layer, child, 0, h)
                            tracePngBlend(profile) { dest.drawBitmap(layer, 0f, 0f, atop) }
                        } else {
                            val layer = smallChild ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallChild = it }
                            for (y in 0 until h step stripRows) {
                                val rows = minOf(stripRows, h - y)
                                replay(layer, child, y, rows)
                                from.set(0, 0, w, rows); to.set(0, y, w, y + rows)
                                tracePngBlend(profile) { dest.drawBitmap(layer, from, to, atop) }
                            }
                        }
                    }
                    tracePngBlend(profile) { out.drawBitmap(base, 0f, 0f, over) }
                    continue
                }
                val base = smallBase ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallBase = it }
                for (y in 0 until h step stripRows) {
                    val rows = minOf(stripRows, h - y)
                    replay(base, group.base, y, rows)
                    if (children.isNotEmpty()) {
                        val temp = smallChild ?: Bitmap.createBitmap(w, stripRows, Bitmap.Config.ARGB_8888).also { smallChild = it }
                        val dest = Canvas(base)
                        for (child in children) {
                            replay(temp, child, y, rows)
                            atop.alpha = layerAlpha(child.opacity)
                            tracePngBlend(profile) { dest.drawBitmap(temp, 0f, 0f, atop) }
                        }
                    }
                    from.set(0, 0, w, rows); to.set(0, y, w, y + rows)
                    tracePngBlend(profile) { out.drawBitmap(base, from, to, over) }
                }
            } finally {
                if (profile != null) profile.group(group.base.name, children.size,
                    SystemClock.elapsedRealtimeNanos() - groupStart)
            }
        }
    } finally {
        smallBase?.recycle(); smallChild?.recycle()
        fullBase?.recycle(); fullChild?.recycle()
    }
}

private fun renderFlattened(sketch: Sketch, bitmap: Bitmap, scale: Float, maxStripRows: Int = 256,
                            profile: PngRenderProfile? = null) {
    if (sketch.layers.any { it.clipped }) {
        renderClippedProject(sketch, bitmap, scale, profile)
        return
    }
    val destination = Canvas(bitmap)
    destination.drawColor(Color.WHITE)
    val brush = StrokeInk()
    val layers = sketch.layers.filter { it.visible && it.opacity > 0 }
    fun needsLayerBuffer(layer: SketchLayer) =
        layer.opacity < 100 || !layer.mask.isNullOrEmpty() || layer.strokes.any { it.erase || it.alphaLocked || it.retainSelection || it.color ushr 24 < 255 }
    val needScratch = layers.any { layer -> layer.strokes.none(Stroke::readsOtherRows) && needsLayerBuffer(layer) }
    val width = bitmap.width
    val height = bitmap.height
    val stripHeight = minOf(height, maxStripRows)
    val strip = if (needScratch) Bitmap.createBitmap(width, stripHeight, Bitmap.Config.ARGB_8888) else null
    val stripCanvas = strip?.let(::Canvas)
    val src = Rect()
    val dst = Rect()
    var moveBuffer: Bitmap? = null
    val layerPaint = Paint()
    val coveragePaint by lazy(LazyThreadSafetyMode.NONE) { maskCoveragePaint() }
    try {
        for (layer in layers) {
            val groupStart = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            try {
                layerPaint.alpha = layerAlpha(layer.opacity)
                if (layer.strokes.any(Stroke::readsOtherRows)) {
                    val moved = moveBuffer ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        .also { moveBuffer = it }
                    moved.eraseColor(Color.TRANSPARENT)
                    val moveCanvas = Canvas(moved)
                    drawVectorLayer(moveCanvas, layer, brush, scale, 0f, 0f, moved, profile = profile)
                    if (!layer.mask.isNullOrEmpty()) applySavedMask(moveCanvas, layer, brush, scale, 0, coveragePaint, profile)
                    tracePngBlend(profile) { destination.drawBitmap(moved, 0f, 0f, layerPaint) }
                    continue
                }
                if (strip == null || stripCanvas == null || !needsLayerBuffer(layer)) {
                    drawVectorLayer(destination, layer, brush, scale, 0f, 0f, profile = profile)
                    continue
                }
                for (y in 0 until height step stripHeight) {
                    val h = minOf(stripHeight, height - y)
                    strip.eraseColor(Color.TRANSPARENT)
                    stripCanvas.save()
                    stripCanvas.clipRect(0, 0, width, h)
                    drawVectorLayer(stripCanvas, layer, brush, scale, 0f, -y.toFloat(), profile = profile)
                    if (!layer.mask.isNullOrEmpty()) applySavedMask(stripCanvas, layer, brush, scale, y, coveragePaint, profile)
                    stripCanvas.restore()
                    src.set(0, 0, width, h)
                    dst.set(0, y, width, y + h)
                    tracePngBlend(profile) { destination.drawBitmap(strip, src, dst, layerPaint) }
                }
            } finally {
                if (profile != null) profile.group(layer.name, 0,
                    SystemClock.elapsedRealtimeNanos() - groupStart)
            }
        }
    } finally {
        strip?.recycle()
        moveBuffer?.recycle()
    }
}

private fun writePng(sketch: Sketch, out: OutputStream, onEncoding: () -> Unit): PngPreparation {
    val (w, h) = exportDimensions(sketch.width, sketch.height)
    val profile = PngRenderProfile()
    val start = SystemClock.elapsedRealtimeNanos()
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        renderFlattened(sketch, bitmap, 1f, profile = profile)
        val renderNs = SystemClock.elapsedRealtimeNanos() - start
        onEncoding()
        val encodedStart = SystemClock.elapsedRealtimeNanos()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        out.flush()
        val encodeNs = SystemClock.elapsedRealtimeNanos() - encodedStart
        return PngPreparation(w, h, sketch.layers.size, renderNs, encodeNs, profile.report(renderNs))
    } finally {
        bitmap.recycle()
    }
}

private fun layerPanelPreview(width: Float, height: Float, layer: SketchLayer,
                              cancelled: () -> Boolean): Bitmap {
    val scale = 50f / maxOf(width, height)
    val bitmap = Bitmap.createBitmap(ceil(width * scale).toInt().coerceIn(1, 50),
        ceil(height * scale).toInt().coerceIn(1, 50), Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        val brush = StrokeInk()
        drawVectorLayer(canvas, layer, brush, scale, 0f, 0f, bitmap, shouldCancel = cancelled)
        if (!layer.mask.isNullOrEmpty()) applySavedMask(canvas, layer, brush, scale, 0, maskCoveragePaint())
        return bitmap
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
}

private fun renderPreview(sketch: Sketch): Bitmap {
    val scale = minOf(160f / sketch.width, 160f / sketch.height)
    val preview = Bitmap.createBitmap(
        ceil(sketch.width * scale).toInt().coerceIn(1, 160),
        ceil(sketch.height * scale).toInt().coerceIn(1, 160),
        Bitmap.Config.ARGB_8888
    )
    renderFlattened(sketch, preview, scale)
    return preview
}

private class PenCanvas(context: Context, private val report: (Boolean, Float) -> Unit) : View(context) {
    private class Buffer(w: Int, h: Int) {
        val bitmap: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
    }

    /** Owned by one replay and never submitted to the hardware canvas. */
    private class ComposeBuffers(private val w: Int, private val h: Int) : AutoCloseable {
        private var stripLayer: Buffer? = null
        private var stripGroup: Buffer? = null
        private var fullLayer: Buffer? = null
        private var fullGroup: Buffer? = null
        private var boundedLayer: Buffer? = null

        val src = Rect()
        val dst = Rect()
        private val ledger = ScratchLedger()
        fun allocations() = ledger.snapshot()

        private fun allocate(surface: ScratchSurface, height: Int, reason: String): Buffer =
            Buffer(w, height).also { ledger.allocated(surface, it.bitmap.allocationByteCount.toLong(), reason) }

        fun layer(full: Boolean, reason: String): Buffer = if (full) {
            fullLayer ?: run {
                boundedLayer?.bitmap?.recycle()
                boundedLayer = null
                allocate(ScratchSurface.FULL_LAYER, h, reason).also { fullLayer = it }
            }
        } else stripLayer ?: allocate(ScratchSurface.STRIP_LAYER, minOf(h, EDITOR_STRIP_ROWS), reason)
            .also { stripLayer = it }

        fun group(full: Boolean, reason: String): Buffer = if (full) {
            fullGroup ?: allocate(ScratchSurface.FULL_GROUP, h, reason).also { fullGroup = it }
        } else stripGroup ?: allocate(ScratchSurface.STRIP_GROUP, minOf(h, EDITOR_STRIP_ROWS), reason)
            .also { stripGroup = it }

        fun hasFullLayer() = fullLayer != null

        fun boundedLayer(region: ReplayRegion, reason: String): Buffer {
            check(!hasFullLayer())
            val previous = boundedLayer
            if (previous != null && previous.bitmap.width == region.width &&
                previous.bitmap.height == region.height) return previous
            previous?.bitmap?.recycle()
            boundedLayer = null
            return Buffer(region.width, region.height).also {
                boundedLayer = it
                ledger.boundedLayer(it.bitmap.allocationByteCount.toLong(), reason)
            }
        }

        override fun close() {
            for (item in listOfNotNull(stripLayer, stripGroup, fullLayer, fullGroup, boundedLayer)) item.bitmap.recycle()
        }
    }

    private class BandReplay(
        private val scale: () -> Float,
        private val workBounds: RectF,
        private val ink: StrokeInk,
        private val maskBrush: StrokeInk,
        private val maskApplyPaint: Paint,
        private val cancelled: (() -> Boolean)? = null
    ) {
        private val workScale get() = scale()
        private val bandLayerPaint = Paint()
        private val maskPaint = Paint().apply { xfermode = CLIP_BLEND }
        private fun clipWork(canvas: Canvas) { canvas.clipRect(workBounds) }

        fun rawInto(destination: Buffer, layer: SketchLayer, offset: Int = 0,
                            rows: Int = destination.bitmap.height, masked: Boolean = true) {
            destination.bitmap.eraseColor(Color.TRANSPARENT)
            val c = destination.canvas
            val save = c.save()
            try {
                c.clipRect(0f, 0f, workBounds.right, minOf(rows.toFloat(), workBounds.bottom - offset))
                drawVectorLayer(c, layer, ink, workScale, 0f, -offset.toFloat(), destination.bitmap, shouldCancel = cancelled)
                if (masked) applySavedMask(c, layer, maskBrush, workScale, offset, maskApplyPaint)
            } finally {
                c.restoreToCount(save)
            }
        }

        private fun copyStrip(source: Buffer, target: Buffer, offset: Int, rows: Int,
                              paint: Paint, workspace: ComposeBuffers) {
            val width = target.bitmap.width
            workspace.src.set(0, 0, width, rows)
            workspace.dst.set(0, offset, width, offset + rows)
            target.canvas.drawBitmap(source.bitmap, workspace.src, workspace.dst, paint)
        }

        private fun blendLayer(layer: SketchLayer, target: Buffer, paint: Paint, workspace: ComposeBuffers,
                               context: String) {
            paint.alpha = layerAlpha(layer.opacity)
            if (layer.strokes.any(Stroke::readsOtherRows)) {
                val reason = "$context · ${layer.name} (${savedSelectionReason(layer)})"
                val w = target.bitmap.width
                val h = target.bitmap.height
                val region = if (workspace.hasFullLayer() || !layer.mask.isNullOrEmpty()) null
                    else boundedReplayRegion(layer, workScale, w, h)
                if (region == null) {
                    val temp = workspace.layer(full = true, reason)
                    rawInto(temp, layer)
                    target.canvas.drawBitmap(temp.bitmap, 0f, 0f, paint)
                } else {
                    val temp = workspace.boundedLayer(region, "$reason · ${region.width}×${region.height}")
                    temp.bitmap.eraseColor(Color.TRANSPARENT)
                    val c = temp.canvas
                    val save = c.save()
                    try {
                        // Replay at the same document coordinates; only the bitmap origin changes.
                        c.translate(-region.left.toFloat(), -region.top.toFloat())
                        clipWork(c)
                        drawVectorLayer(c, layer, ink, workScale, 0f, 0f, temp.bitmap, region, w, h, shouldCancel = cancelled)
                    } finally {
                        c.restoreToCount(save)
                    }
                    target.canvas.drawBitmap(temp.bitmap, region.left.toFloat(), region.top.toFloat(), paint)
                }
            } else {
                val temp = workspace.layer(full = false, "$context · ${layer.name}")
                editorStrips(target.bitmap.height) { offset, rows ->
                    rawInto(temp, layer, offset, rows)
                    copyStrip(temp, target, offset, rows, paint, workspace)
                }
            }
        }

        fun compositeLayer(layer: SketchLayer, destination: Buffer, workspace: ComposeBuffers) {
            if (!layer.needsBandIsolation()) {
                drawVectorLayer(destination.canvas, layer, ink, workScale, 0f, 0f, shouldCancel = cancelled)
            } else blendLayer(layer, destination, bandLayerPaint, workspace,
                if (layer.opacity < 100) "Blend layer opacity" else "Compose isolated layer")
        }

        fun renderClipBase(buffer: Buffer, base: SketchLayer, children: List<SketchLayer>,
                                   workspace: ComposeBuffers) {
            rawInto(buffer, base)
            for (child in children) if (child.drawsInk()) {
                blendLayer(child, buffer, maskPaint, workspace, "Clip onto ${base.name}")
            }
        }

        fun compositeGroup(group: ClipGroup, target: Buffer, workspace: ComposeBuffers) {
            if (cancelled?.invoke() == true) throw CancellationException()
            val visible = group.children.filter { it.drawsInk() }
            if (visible.isEmpty()) {
                compositeLayer(group.base, target, workspace)
                return
            }

            bandLayerPaint.alpha = layerAlpha(group.base.opacity)
            if (group.base.strokes.any(Stroke::readsOtherRows) || visible.any { l -> l.strokes.any(Stroke::readsOtherRows) }) {
                // A saved move may read pixels on a different strip; replay this group whole.
                val needsFull = (listOf(group.base) + visible).filter { l -> l.strokes.any(Stroke::readsOtherRows) }
                val reasons = needsFull.joinToString("; ") { "${it.name} (${savedSelectionReason(it)})" }
                val working = workspace.group(full = true, "Replay clipping group · $reasons")
                renderClipBase(working, group.base, visible, workspace)
                target.canvas.drawBitmap(working.bitmap, 0f, 0f, bandLayerPaint)
            } else {
                val working = workspace.group(full = false, "Compose clipping group · ${group.base.name}")
                val childTile = workspace.layer(full = false, "Clip onto ${group.base.name} · ${visible.first().name}")
                editorStrips(target.bitmap.height) { offset, rows ->
                    rawInto(working, group.base, offset, rows)
                    for (child in visible) {
                        rawInto(childTile, child, offset, rows)
                        maskPaint.alpha = layerAlpha(child.opacity)
                        working.canvas.drawBitmap(childTile.bitmap, 0f, 0f, maskPaint)
                    }
                    copyStrip(working, target, offset, rows, bandLayerPaint, workspace)
                }
            }
        }

    }

    private val ink = StrokeInk()
    private val filtered = Paint(Paint.FILTER_BITMAP_FLAG)
    private val history = LayerHistory()
    private var low: Buffer? = null
    private data class LowerCheckpoint(val bitmap: Bitmap, val groups: List<ClipGroup>)
    private var lowerCheckpoint: LowerCheckpoint? = null
    // An immutable checkpoint can be shared with one disk write, but not recycled while borrowed.
    private var diskWriterBitmap: Bitmap? = null
    private var lowerCheckpointDisabled = false
    private val warmHandler = Handler(Looper.getMainLooper())
    private var warmRequest: Runnable? = null
    private var warmJob: AtomicBoolean? = null
    private var lastWarmup = "not started"
    private val checkpointCopyPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private var current: Buffer? = null
    // Null means the active bitmap must be replayed before it can be shown.
    private var currentStrokes: List<Stroke>? = null
    private var currentImage: LayerImage? = null
    private var currentMask: Buffer? = null
    private var maskSnapshot: List<Stroke>? = null
    var maskShade: MaskShade? = null
        private set
    private var strokeIsMask = false
    private var strokeAlphaLocked = false
    private val hasStrokeOverlay get() = !strokeIsMask && !strokeErase && (strokeAlpha < 255 || strokeAlphaLocked)
    private val lockedLivePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = CLIP_BLEND }
    private val maskBrush = StrokeInk()
    private val maskApplyPaint = maskCoveragePaint()
    private val maskDisplayPaint = maskCoveragePaint(filtered = true)
    private var high: Buffer? = null
    // Software-only; the hardware canvas sees only the composed high band.
    private var upperCheckpoint: Buffer? = null
    private var upperCheckpointGroups: List<ClipGroup> = emptyList()
    private var upperCheckpointDisabled = false
    private class GroupRaster(val bitmap: Bitmap, val left: Int, val top: Int)
    // Software-only rasters of whole clip groups, cropped to their ink, so changing the active
    // layer or a layer's visibility blits pixels instead of replaying every stroke.
    private val groupRasters = GroupRasterCache<GroupRaster>(groupRasterBudget(context), MAX_LAYERS) {
        it.bitmap.recycle()
    }
    private var rasterScratch: Buffer? = null
    private val rasterGroupPaint = Paint()
    private var rasterGroupHits = 0
    private var groupRastersDisabled = false

    private var lastRenderMemory: RenderMemoryReading? = null
    private var openRenderMemory: RenderMemoryReading? = null
    private var clipUnderlay: Buffer? = null
    private var clipOverlay: Buffer? = null
    private var liveStroke: Buffer? = null
    private val livePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bandReplay by lazy(LazyThreadSafetyMode.NONE) {
        BandReplay({ workScale }, workBounds, ink, maskBrush, maskApplyPaint)
    }
    private val clipDisplayPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = CLIP_BLEND }
    private val groupDisplayPaint = Paint()
    private val activeOpacityPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var layerOpacityDraft: Int? = null
    private var brushSettings = BrushSettings()
    var erasing = false
        private set
    private var color = DEFAULT_INK
    private var strokeErase = false
    private var strokeColor = DEFAULT_INK
    private var selectedTip = BrushTip.INK
    private var selectedRecipe = BrushRecipe.BASE
    private var strokeRecipe = BrushRecipe.BASE
    private var strokeTip = BrushTip.CLASSIC
    private val strokeAlpha get() = strokeColor ushr 24
    private val workBounds = RectF()
    private val displayBounds = RectF()
    private val viewport = Viewport()
    private var rendered: ClipBands? = null
    private val documentBounds = RectF()
    private val paper = Paint().apply { color = Color.WHITE }
    private var navigation = false
    var selecting = false
        private set
    var selectionShape = SelectionShape.RECTANGLE
        private set
    var selectionMode = SelectionMode.REPLACE
        private set
    private var marqueeDraft: SelectionMove? = null
    private val compoundPath = Path()
    private var lastCompound: SelectionMove? = null
    private val shapeMatrix = Matrix()
    private var selection: SelectionMove? = null
    private val lasso = ArrayList<SelectionPoint>()
    private val marqueePath = Path()
    private val cutPath = Path()
    private val pastePath = Path()
    private var selectionPointer = -1
    private var drawingMarquee = false
    private var grabbedSelection = false
    private var selectionGestureStart: SelectionMove? = null
    private var handleDrag: HandleDrag? = null
    private var anchorX = 0f
    private var anchorY = 0f
    private val sourcePixels = Rect()
    private val sourceDoc = RectF()
    private val targetDoc = RectF()
    private val marquee = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dashes = DashPathEffect(floatArrayOf(5f, 4f), 0f)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleBlue = 0xff1455c7.toInt()
    var selectionChanged: () -> Unit = {}
    val canMoveSelection get() = selection != null && selectionPointer == -1 && !drawingMarquee
    val canCopySelection get() = canMoveSelection && selection?.moved == false
    val canApplySelection get() = selection?.moved == true && selectionPointer == -1
    val selectionGestureInProgress get() = selecting && selectionPointer != -1
    private var firstFinger = -1
    private var secondFinger = -1
    private var previousX = 0f
    private var previousY = 0f
    private var previousSpan = 0f
    private var previousAngle = 0f
    private var rotating = false
    private var docWidth = 0f
    private var docHeight = 0f
    private val scale get() = viewport.scale
    private var backingScale = 1f
    private val workScale get() = backingScale
    private var active = -1
    private var stylus = false
    private var pending: ArrayList<Dot>? = null
    private var fingerStartPending = false
    private var startX = 0f
    private var startY = 0f
    private var startPressure = 0f
    private var strokeBudget = 0
    private var lastReported = -1
    private var nextReport = 0L
    private val density = resources.displayMetrics.density
    private val taps = FingerTaps(9f * density)
    var tapFeedback: (CanvasTap) -> Unit = {}
    var locked = false
    var historyChanged: () -> Unit = {}
    val canUndo get() = history.canUndo
    val canRedo get() = history.canRedo
    val hasInk get() = history.state.layer.hasPixels()
    val layerState get() = history.state

    init {
        contentDescription = "Drawing canvas"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private var boardGrid = FloatArray(0)
    private val boardGridPaint = Paint().apply { color = 0xff292929.toInt(); strokeWidth = 1f }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val gap = (32f * density).roundToInt().coerceAtLeast(12)
        boardGrid = FloatArray(((w - 1) / gap + (h - 1) / gap) * 4)
        var line = 0
        fun addLine(x: Float, y: Float, x2: Float, y2: Float) {
            boardGrid[line++] = x; boardGrid[line++] = y
            boardGrid[line++] = x2; boardGrid[line++] = y2
        }
        for (x in gap until w step gap) addLine(x.toFloat(), 0f, x.toFloat(), h.toFloat())
        for (y in gap until h step gap) addLine(0f, y.toFloat(), w.toFloat(), y.toFloat())
        stopNavigation()
        finishStroke()
        if (docWidth == 0f) return
        viewport.resize(w.toFloat(), h.toFloat())
        ensureBuffers()
        rebuild()
    }

    // The camera never changes these surfaces. Browsing and drawing share the
    // same document-space pixels, including newly exposed areas on zoom-out.
    private fun ensureBuffers() {
        backingScale = minOf(1f, 2560f / maxOf(docWidth, docHeight),
            sqrt(1_900_000f / (docWidth * docHeight)))
        val w = ceil(docWidth * backingScale).toInt().coerceAtLeast(1)
        val h = ceil(docHeight * backingScale).toInt().coerceAtLeast(1)
        if (current?.bitmap?.width != w || current?.bitmap?.height != h) {
            cancelLowerWarmup()
            releaseRenderCheckpoints()
            lowerCheckpointDisabled = false
            upperCheckpointDisabled = false
            low = null
            current = Buffer(w, h)
            currentStrokes = null
            currentImage = null
            currentMask = null
            maskSnapshot = null
            high = null
            rendered = null
            clipUnderlay = null
            clipOverlay = null
            liveStroke = null
        }
        documentBounds.set(0f, 0f, docWidth, docHeight)
        workBounds.set(0f, 0f, docWidth * backingScale, docHeight * backingScale)
        displayBounds.set(0f, 0f, w / backingScale, h / backingScale)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xff202020.toInt())
        canvas.drawLines(boardGrid, boardGridPaint)
        if (docWidth == 0f) return
        canvas.save()
        canvas.translate(viewport.left, viewport.top)
        if (viewport.rotation != 0f) canvas.rotate(viewport.rotation)
        canvas.scale(scale, scale)
        canvas.clipRect(documentBounds)
        canvas.drawRect(documentBounds, paper)
        low?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
        val active = history.state.layer
        val alpha = if (active.visible) layerAlpha(layerOpacityDraft ?: active.opacity) else 0
        val plan = rendered
        if (plan?.grouped != true) {
            drawCurrent(canvas, alpha, clipped = false)
        } else {
            val baseAlpha = when {
                !plan.base.visible -> 0
                plan.activeIsBase -> alpha
                else -> layerAlpha(plan.base.opacity)
            }
            if (baseAlpha > 0) {
                groupDisplayPaint.alpha = baseAlpha
                val group = canvas.saveLayer(documentBounds, groupDisplayPaint)
                if (plan.activeIsBase) drawCurrent(canvas, 255, clipped = false)
                else {
                    clipUnderlay?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
                    drawCurrent(canvas, alpha, clipped = true)
                }
                clipDisplayPaint.alpha = 255
                clipOverlay?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, clipDisplayPaint) }
                canvas.restoreToCount(group)
            }
        }
        high?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
        drawMarquee(canvas)
        canvas.restore()
        drawTransformHandles(canvas)
    }

    private fun drawCurrent(canvas: Canvas, alpha: Int, clipped: Boolean) {
        if (alpha <= 0) return
        val hasLiveInk = pending != null && hasStrokeOverlay
        val activeMask = currentMask
        val multi = hasLiveInk || selection?.moved == true || activeMask != null
        if (!multi) {
            val paint = if (clipped) clipDisplayPaint else if (alpha < 255) activeOpacityPaint else filtered
            paint.alpha = alpha
            current?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, paint) }
            return
        }
        val group = if (clipped) {
            clipDisplayPaint.alpha = alpha
            canvas.saveLayer(documentBounds, clipDisplayPaint)
        } else if (alpha < 255 || activeMask != null || (hasLiveInk && strokeAlphaLocked))
            canvas.saveLayerAlpha(documentBounds, alpha) else -1
        current?.let { drawActiveLayer(canvas, it.bitmap) }
        if (hasLiveInk) {
            val paint = if (strokeAlphaLocked) lockedLivePaint else livePaint
            paint.alpha = strokeAlpha
            liveStroke?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, paint) }
        }
        if (activeMask != null) canvas.drawBitmap(activeMask.bitmap, null, displayBounds, maskDisplayPaint)
        if (group != -1) canvas.restoreToCount(group)
    }

    private fun screenHandles(): SelectionHandles? {
        val m = selection ?: return null
        if (!selecting || drawingMarquee || !m.canTransform ||
            selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT) return null
        return SelectionHandles.build(m, viewport, width, height, density, handleDrag?.side ?: 0)
    }

    private fun drawTransformHandles(canvas: Canvas) {
        val frame = screenHandles() ?: return
        handlePaint.style = Paint.Style.STROKE
        for (pass in 0..1) {
            handlePaint.color = if (pass == 0) Color.WHITE else handleBlue
            handlePaint.strokeWidth = density * if (pass == 0) 2.5f else 1f
            for (i in frame.corners.indices) {
                val a = frame.corners[i]
                val b = frame.corners[(i + 1) % frame.corners.size]
                canvas.drawLine(a.x, a.y, b.x, b.y, handlePaint)
            }
            canvas.drawLine(frame.arm.x, frame.arm.y, frame.rotation.x, frame.rotation.y, handlePaint)
        }
        handlePaint.style = Paint.Style.FILL
        val cornerEdge = 5.5f * density
        for (corner in frame.corners) {
            handlePaint.color = handleBlue
            canvas.drawRect(corner.x - cornerEdge, corner.y - cornerEdge,
                corner.x + cornerEdge, corner.y + cornerEdge, handlePaint)
            val inset = cornerEdge - 1.7f * density
            handlePaint.color = if (handleDrag?.kind == HandleKind.SCALE) 0xffbdd6ff.toInt() else Color.WHITE
            canvas.drawRect(corner.x - inset, corner.y - inset, corner.x + inset, corner.y + inset, handlePaint)
        }
        handlePaint.color = handleBlue
        canvas.drawCircle(frame.rotation.x, frame.rotation.y, 7.2f * density, handlePaint)
        handlePaint.color = if (handleDrag?.kind == HandleKind.ROTATE) 0xffbdd6ff.toInt() else Color.WHITE
        canvas.drawCircle(frame.rotation.x, frame.rotation.y, 5.5f * density, handlePaint)
    }

    private fun drawMarquee(canvas: Canvas) {
        val combining = drawingMarquee && (selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT)
        if (selection != null) drawSelectionOutline(canvas, selection)
        if (drawingMarquee && (marqueeDraft != null || lasso.size >= 2)) {
            drawSelectionOutline(canvas, marqueeDraft, when {
                !combining -> 0xff1455c7.toInt()
                selectionMode == SelectionMode.ADD -> 0xff25855e.toInt()
                else -> 0xffd94448.toInt()
            })
        }
    }

    private fun previewPath(path: Path, move: SelectionMove, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f): Boolean {
        if (move.parts.isEmpty()) return selectionPath(path, move, scale, dx, dy)
        val old = lastCompound
        if (old == null || old.parts !== move.parts || old.left != move.left || old.top != move.top ||
            old.right != move.right || old.bottom != move.bottom) {
            if (!selectionPath(compoundPath, move)) { lastCompound = null; return false }
            lastCompound = move
        }
        path.set(compoundPath)
        if (scale != 1f || dx != 0f || dy != 0f) {
            shapeMatrix.setScale(scale, scale)
            shapeMatrix.postTranslate(dx, dy)
            path.transform(shapeMatrix)
        }
        return true
    }

    private fun drawSelectionOutline(canvas: Canvas, m: SelectionMove?, accent: Int = 0xff1455c7.toInt()) {
        val transforming = m?.transformed == true
        val dx = if (transforming) 0 else m?.dx ?: 0
        val dy = if (transforming) 0 else m?.dy ?: 0
        if (m == null) outlinePath(marqueePath, lasso, scale, closed = false)
        else if (!previewPath(marqueePath, m, scale, dx * scale, dy * scale)) return
        canvas.save()
        canvas.scale(1f / scale, 1f / scale)
        if (m != null && transforming) applySelectionTransform(canvas, m, scale, m.dx * scale, m.dy * scale)
        val span = if (transforming) m!!.factor else 1f
        marquee.strokeWidth = 2.5f * density / span
        marquee.color = Color.WHITE
        marquee.pathEffect = null
        canvas.drawPath(marqueePath, marquee)
        marquee.strokeWidth = 1.6f * density / span
        marquee.color = accent
        marquee.pathEffect = dashes
        canvas.drawPath(marqueePath, marquee)
        canvas.restore()
    }

    private fun drawActiveLayer(canvas: Canvas, bitmap: Bitmap) {
        val chosen = selection
        if (chosen?.moved != true) {
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            return
        }
        val m = chosen.raster(backingScale, bitmap.width, bitmap.height)
        sourcePixels.set(m.left, m.top, m.right, m.bottom)
        sourceDoc.set(m.left / backingScale, m.top / backingScale, m.right / backingScale, m.bottom / backingScale)
        targetDoc.set(sourceDoc)
        targetDoc.offset(m.dx / backingScale, m.dy / backingScale)
        canvas.save()
        if (chosen.transformed) {
            if (chosen.hasPath) {
                if (!previewPath(cutPath, chosen)) {
                    canvas.restore()
                    canvas.drawBitmap(bitmap, null, displayBounds, filtered)
                    return
                }
            } else {
                cutPath.rewind()
                cutPath.addRect(sourceDoc, Path.Direction.CW)
            }
            canvas.clipOutPath(cutPath)
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            canvas.restore()
            canvas.save()
            applySelectionTransform(canvas, chosen, 1f, m.dx / backingScale, m.dy / backingScale)
            canvas.clipPath(cutPath)
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            canvas.restore()
        } else if (chosen.hasPath) {
            val x = m.dx / backingScale
            val y = m.dy / backingScale
            if (!previewPath(cutPath, chosen)) {
                canvas.restore()
                canvas.drawBitmap(bitmap, null, displayBounds, filtered)
                return
            }
            pastePath.set(cutPath)
            pastePath.offset(x, y)
            canvas.clipOutPath(cutPath)
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            canvas.restore()
            canvas.save()
            canvas.clipPath(pastePath)
            canvas.translate(x, y)
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            canvas.restore()
        } else {
            canvas.clipOutRect(sourceDoc)
            canvas.drawBitmap(bitmap, null, displayBounds, filtered)
            canvas.restore()
            canvas.drawBitmap(bitmap, sourcePixels, targetDoc, filtered)
        }
    }

    fun startSelection(shape: SelectionShape): Boolean {
        finishStroke()
        if (!history.state.layer.visible || !hasInk || docWidth < 1f || docHeight < 1f) return false
        stopNavigation()
        selecting = true
        selectionShape = shape
        selectionMode = SelectionMode.REPLACE
        contentDescription = "Drawing canvas · selection mode"
        lasso.clear()
        selectionChanged()
        return true
    }

    fun useSelectionMode(mode: SelectionMode): Boolean {
        if (!selecting || selectionPointer != -1) return false
        if (selection?.moved == true && (mode == SelectionMode.ADD || mode == SelectionMode.SUBTRACT)) return false
        selectionMode = mode
        selectionChanged()
        invalidate()
        return true
    }

    fun useSelectionShape(shape: SelectionShape) {
        if (!selecting || selectionPointer != -1) return
        selectionShape = shape
        selectionChanged()
    }

    private fun acceptMarquee(candidate: SelectionMove?) {
        if (selectionMode != SelectionMode.ADD && selectionMode != SelectionMode.SUBTRACT) {
            selection = candidate
            return
        }
        val old = selectionGestureStart
        if (candidate == null || (old == null && selectionMode == SelectionMode.SUBTRACT)) {
            selection = old
            return
        }
        if (old == null) { selection = candidate; return }
        val next = old.combinedWith(candidate, selectionMode == SelectionMode.SUBTRACT)
        if (next == null || !selectionPath(compoundPath, next)) {
            lastCompound = null
            Toast.makeText(context, "Selection is too complex. Move or start a new selection.", Toast.LENGTH_SHORT).show()
            selection = old
            return
        }
        lastCompound = null
        if (compoundPath.isEmpty) { selection = null; return }
        val bounds = RectF()
        compoundPath.computeBounds(bounds, true)
        val l = floor(bounds.left).toInt().coerceIn(next.left, next.right)
        val t = floor(bounds.top).toInt().coerceIn(next.top, next.bottom)
        val r = ceil(bounds.right).toInt().coerceIn(next.left, next.right)
        val b = ceil(bounds.bottom).toInt().coerceIn(next.top, next.bottom)
        selection = if (l < r && t < b) next.copy(left = l, top = t, right = r, bottom = b) else null
    }

    fun cancelSelection() {
        if (!selecting) return
        selecting = false
        contentDescription = "Drawing canvas"
        selection = null
        marqueeDraft = null
        lastCompound = null
        handleDrag = null
        lasso.clear()
        selectionPointer = -1
        selectionGestureStart = null
        drawingMarquee = false
        selectionChanged()
        invalidate()
    }

    fun selectionDraft(): SelectionMove? = if (canMoveSelection) selection else null

    fun previewTransform(factor: Float, degrees: Float) {
        val m = selectionDraft() ?: return
        val before = canApplySelection
        val next = m.copy(factor = factor, degrees = degrees)
        if (!next.valid(docWidth.toInt(), docHeight.toInt())) return
        selection = next
        if (selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT) {
            selectionMode = SelectionMode.MOVE
            selectionChanged()
        } else if (before != canApplySelection) selectionChanged()
        postInvalidateOnAnimation()
    }

    fun copySelectedArtwork(): Boolean {
        val m = selection ?: return false
        if (!canCopySelection || !history.copySelection(m, docWidth.toInt(), docHeight.toInt())) return false
        cancelSelection()
        rebuild("Copy to New Layer")
        historyChanged()
        return true
    }

    fun applySelection(): Boolean {
        val m = selection ?: return false
        val bitmap = current?.bitmap ?: return false
        if (!canApplySelection || (!m.transformed && !m.raster(backingScale, bitmap.width, bitmap.height).moved) ||
            !history.moveSelection(m, docWidth.toInt(), docHeight.toInt())) return false
        cancelSelection()
        rebuild()
        historyChanged()
        return true
    }

    private fun trackSelection(event: MotionEvent): Boolean {
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val index = event.actionIndex
        fun x(px: Float, py: Float) = viewport.documentX(px, py).coerceIn(0f, w.toFloat())
        fun y(px: Float, py: Float) = viewport.documentY(px, py).coerceIn(0f, h.toFloat())
        fun position(px: Float, py: Float, final: Boolean = false) {
            val drag = handleDrag
            if (drag != null) {
                selectionGestureStart?.let { previous -> drag.update(previous, px, py)?.let { selection = it } }
                return
            }
            val x = x(px, py)
            val y = y(px, py)
            if (drawingMarquee && selectionShape == SelectionShape.LASSO) {
                val next = SelectionPoint(x.roundToInt(), y.roundToInt())
                val last = lasso.lastOrNull()
                if (last != next && (last == null || final || hypot((next.x - last.x).toFloat(),
                        (next.y - last.y).toFloat()) * scale >= 1.35f * density)) {
                    if (lasso.size < MAX_LASSO_POINTS) lasso.add(next)
                    else lasso[lasso.lastIndex] = next
                }
                if (final) {
                    acceptMarquee(SelectionMove.polygon(lasso))
                    lasso.clear()
                }
            } else if (drawingMarquee) {
                marqueeDraft = SelectionMove.between(anchorX.roundToInt(), anchorY.roundToInt(), x.roundToInt(), y.roundToInt())
                if (final) acceptMarquee(marqueeDraft)
            } else selectionGestureStart?.let {
                if (grabbedSelection) {
                    selection = it.translate(it.dx + (x - anchorX).roundToInt(), it.dy + (y - anchorY).roundToInt(), w, h)
                }
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selectionPointer = event.getPointerId(index)
                val px = event.getX(index)
                val py = event.getY(index)
                anchorX = x(px, py)
                anchorY = y(px, py)
                selectionGestureStart = selection
                val controls = screenHandles()
                val hit = controls?.hit(px, py, 17f * density)
                handleDrag = if (controls != null && hit != null)
                    HandleDrag(hit, controls.center, HandlePoint(px, py), controls.side) else null
                val combining = selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT
                grabbedSelection = !combining && selection?.containsDestination(anchorX, anchorY) == true
                drawingMarquee = combining || (selectionMode == SelectionMode.REPLACE &&
                    handleDrag == null && !grabbedSelection)
                if (drawingMarquee) {
                    if (!combining) selection = null
                    marqueeDraft = null
                    lasso.clear()
                    position(px, py)
                }
                selectionChanged()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = if (selectionPointer == -1) -1 else event.findPointerIndex(selectionPointer)
                if (i >= 0) {
                    if (drawingMarquee && selectionShape == SelectionShape.LASSO) {
                        for (j in 0 until event.historySize) {
                            position(event.getHistoricalX(i, j), event.getHistoricalY(i, j))
                        }
                    }
                    position(event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(index) == selectionPointer) {
                    position(event.getX(index), event.getY(index), final = true)
                    handleDrag = null
                    selectionPointer = -1
                    drawingMarquee = false
                    marqueeDraft = null
                    selectionGestureStart = null
                    selectionChanged()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                selection = selectionGestureStart
                marqueeDraft = null
                handleDrag = null
                lasso.clear()
                selectionPointer = -1
                drawingMarquee = false
                selectionGestureStart = null
                selectionChanged()
            }
        }
        postInvalidateOnAnimation()
        return true
    }

    private fun clipWork(canvas: Canvas) { canvas.clipRect(workBounds) }

    fun fitCanvas() {
        finishStroke()
        stopNavigation()
        viewport.fit()
        invalidate()
    }

    private fun renderBand(buffer: Buffer, layers: List<SketchLayer>, workspace: ComposeBuffers) {
        buffer.bitmap.eraseColor(Color.TRANSPARENT)
        buffer.canvas.save()
        clipWork(buffer.canvas)
        for (layer in layers) bandReplay.compositeLayer(layer, buffer, workspace)
        buffer.canvas.restore()
    }

    private fun renderMiddle(buffer: Buffer, layer: SketchLayer?) {
        if (layer == null) buffer.bitmap.eraseColor(Color.TRANSPARENT) else bandReplay.rawInto(buffer, layer, masked = false)
    }

    private fun repairMiddle(layer: SketchLayer?, area: InkBounds) {
        val buffer = current ?: return
        if (layer?.strokes?.any { it.selection != null } == true) {
            renderMiddle(buffer, layer)
            return
        }
        val c = buffer.canvas
        c.save()
        clipWork(c)
        if (c.clipRect(floor(area.left * workScale - 2f), floor(area.top * workScale - 2f),
                ceil(area.right * workScale + 2f), ceil(area.bottom * workScale + 2f))) {
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            if (layer != null) drawVectorLayer(c, layer, ink, workScale, 0f, 0f, buffer.bitmap)
        }
        c.restore()
    }

    private fun drawEditorGroup(group: ClipGroup, target: Buffer, workspace: ComposeBuffers) {
        val cached = groupRasters.get(group)
        if (cached != null) rasterGroupHits++
        val raster = cached ?: rasterizeGroup(group, target, workspace)
        if (raster == null) {
            bandReplay.compositeGroup(group, target, workspace)
            return
        }
        rasterGroupPaint.alpha = layerAlpha(group.base.opacity)
        target.canvas.drawBitmap(raster.bitmap, raster.left.toFloat(), raster.top.toFloat(), rasterGroupPaint)
    }

    /** Replay a group once into a cropped raster at 100% opacity; null means draw it directly. */
    private fun rasterizeGroup(group: ClipGroup, target: Buffer, workspace: ComposeBuffers): GroupRaster? {
        if (groupRastersDisabled) return null
        val w = target.bitmap.width
        val h = target.bitmap.height
        val region = groupRasterRegion(group, workScale, w, h) ?: return null
        if (region.width.toLong() * region.height * 4 > groupRasters.budget) return null
        try {
            val scratch = rasterScratch?.takeIf { it.bitmap.width == w && it.bitmap.height == h }
                ?: Buffer(w, h).also { rasterScratch?.bitmap?.recycle(); rasterScratch = it }
            scratch.bitmap.density = target.bitmap.density
            val c = scratch.canvas
            val save = c.save()
            try {
                clipWork(c)
                c.clipRect(region.left, region.top, region.right, region.bottom)
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                bandReplay.compositeGroup(group.copy(base = group.base.copy(opacity = 100)), scratch, workspace)
            } finally {
                c.restoreToCount(save)
            }
            val bitmap = Bitmap.createBitmap(scratch.bitmap, region.left, region.top, region.width, region.height)
            if (bitmap === scratch.bitmap) rasterScratch = null // ownership moved to the cache
            bitmap.density = target.bitmap.density
            val raster = GroupRaster(bitmap, region.left, region.top)
            return if (groupRasters.put(group, raster, bitmap.allocationByteCount.toLong())) raster else null
        } catch (_: OutOfMemoryError) {
            releaseGroupRasters()
            groupRastersDisabled = true
            return null
        }
    }

    private fun releaseRasterScratch() {
        rasterScratch?.bitmap?.recycle()
        rasterScratch = null
    }

    private fun releaseGroupRasters() {
        groupRasters.clear()
        releaseRasterScratch()
    }

    /** Keep the outgoing active layer's raw pixels so it joins a band as a blit, not a replay. */
    private fun keepOutgoingActive(before: ClipBands, middle: Buffer) {
        val group = before.activeGroup
        if (groupRastersDisabled || selecting || pending != null || !before.activeIsBase ||
            !group.base.hasPixels() || !group.rasterMatchesRawBase() ||
            currentStrokes !== group.base.strokes || currentImage !== group.base.image ||
            groupRasters.contains(group)) return
        val w = middle.bitmap.width
        val h = middle.bitmap.height
        val region = groupRasterRegion(group, workScale, w, h) ?: return
        if (region.width.toLong() * region.height * 4 > groupRasters.budget) return
        val bitmap = try {
            Bitmap.createBitmap(middle.bitmap, region.left, region.top, region.width, region.height)
        } catch (_: OutOfMemoryError) { return }
        if (bitmap === middle.bitmap) return
        bitmap.density = middle.bitmap.density
        groupRasters.put(group, GroupRaster(bitmap, region.left, region.top), bitmap.allocationByteCount.toLong())
    }

    /** The incoming active layer's raw pixels, if a plain base layer already has a raster. */
    private fun restoreActiveFromRaster(middle: Buffer, now: ClipBands): Boolean {
        val group = now.activeGroup
        if (now.middle == null || !now.activeIsBase || !group.rasterMatchesRawBase()) return false
        val raster = groupRasters.get(group) ?: return false
        middle.bitmap.eraseColor(Color.TRANSPARENT)
        val save = middle.canvas.save()
        try {
            clipWork(middle.canvas)
            middle.canvas.drawBitmap(raster.bitmap, raster.left.toFloat(), raster.top.toFloat(), null)
        } finally {
            middle.canvas.restoreToCount(save)
        }
        rasterGroupHits++
        return true
    }

    private fun renderGroupRange(buffer: Buffer, groups: List<ClipGroup>, workspace: ComposeBuffers,
                                 start: Int, end: Int, clear: Boolean, tail: Bitmap? = null) {
        if (clear) buffer.bitmap.eraseColor(Color.TRANSPARENT)
        val save = buffer.canvas.save()
        try {
            clipWork(buffer.canvas)
            for (index in start until end) drawEditorGroup(groups[index], buffer, workspace)
            if (tail != null) buffer.canvas.drawBitmap(tail, 0f, 0f, null)
        } finally {
            buffer.canvas.restoreToCount(save)
        }
    }

    private fun updateUpperBand(target: Buffer, previous: List<ClipGroup>, groups: List<ClipGroup>,
                                workspace: ComposeBuffers): Int {
        val prefix = appendableBandPrefix(previous, groups)
        if (prefix > 0) {
            if (prefix < groups.size) renderGroupRange(target, groups, workspace, prefix, groups.size, clear = false)
            return prefix
        }
        val plan = planUpperSuffix(previous, groups, upperCheckpointGroups)
        val checkpoint = if (plan.count > 0) upperCheckpoint ?: allocateUpperCheckpoint(target) else null
        if (checkpoint == null) {
            renderGroupRange(target, groups, workspace, 0, groups.size, clear = true)
            return 0
        }
        val start = groups.size - plan.count
        val reused = when {
            plan.copyPrevious -> {
                checkpoint.canvas.drawBitmap(target.bitmap, 0f, 0f, checkpointCopyPaint)
                plan.count
            }
            plan.cached == plan.count -> plan.cached
            plan.cached > 0 -> {
                // Extend downwards using the existing high buffer as temporary workspace.
                // The checkpoint is not overwritten until its old pixels are no longer needed.
                renderGroupRange(target, groups, workspace, start, groups.size - plan.cached,
                    clear = true, tail = checkpoint.bitmap)
                checkpoint.canvas.drawBitmap(target.bitmap, 0f, 0f, checkpointCopyPaint)
                plan.cached
            }
            else -> {
                renderGroupRange(checkpoint, groups, workspace, start, groups.size, clear = true)
                0
            }
        }
        upperCheckpointGroups = groups.subList(start, groups.size).toList()
        renderGroupRange(target, groups, workspace, 0, start, clear = true, tail = checkpoint.bitmap)
        return reused
    }

    private fun allocateUpperCheckpoint(source: Buffer): Buffer? {
        val w = source.bitmap.width
        val h = source.bitmap.height
        if (upperCheckpointDisabled || w.toLong() * h * 4 > UPPER_CHECKPOINT_BYTES) return null
        val target = try { Buffer(w, h) } catch (_: OutOfMemoryError) {
            upperCheckpointDisabled = true
            return null
        }
        if (target.bitmap.allocationByteCount.toLong() > UPPER_CHECKPOINT_BYTES) {
            target.bitmap.recycle()
            upperCheckpointDisabled = true
            return null
        }
        target.bitmap.density = source.bitmap.density
        upperCheckpoint = target
        return target
    }

    fun releaseRenderCheckpoints() {
        releaseLowerCheckpoint()
        upperCheckpoint?.bitmap?.recycle()
        upperCheckpoint = null
        upperCheckpointGroups = emptyList()
        releaseGroupRasters()
        groupRastersDisabled = false
    }

    fun cancelLowerWarmup() {
        warmRequest?.let {
            warmHandler.removeCallbacks(it)
            warmRequest = null
            lastWarmup = "cancelled before start"
        }
        warmJob?.let {
            if (!it.getAndSet(true)) lastWarmup = "cancelled by interaction"
        }
    }

    fun scheduleLowerWarmup() {
        if (lowerCheckpoint != null || diskWriterBitmap != null || lowerCheckpointDisabled ||
            warmRequest != null || warmJob != null) return
        val backing = current?.bitmap ?: return
        val width = backing.width
        val height = backing.height
        if (width.toLong() * height * 4L > LOWER_CHECKPOINT_BYTES ||
            warmLowerPrefix(history.state.layers) == null) return
        val request = Runnable {
            warmRequest = null
            if (locked || !isShown || !isAttachedToWindow || lowerCheckpoint != null || lowerCheckpointDisabled ||
                warmJob != null || diskWriterBitmap != null || pending != null) return@Runnable
            val prefix = warmLowerPrefix(history.state.layers) ?: return@Runnable
            val cancellation = AtomicBoolean(false)
            warmJob = cancellation
            lastWarmup = "running"
            val scale = workScale
            val bounds = RectF(workBounds)
            val density = backing.density
            Thread({
                val start = SystemClock.uptimeMillis()
                var output: Bitmap? = null
                var success = false
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    if (cancellation.get()) throw CancellationException()
                    val target = Buffer(width, height)
                    output = target.bitmap
                    if (target.bitmap.allocationByteCount.toLong() <= LOWER_CHECKPOINT_BYTES) {
                        target.bitmap.density = density
                        val replay = BandReplay({ scale }, bounds, StrokeInk(), StrokeInk(),
                            maskCoveragePaint(), cancellation::get)
                        target.canvas.clipRect(bounds)
                        ComposeBuffers(width, height).use { workspace ->
                            for (group in prefix) replay.compositeGroup(group, target, workspace)
                        }
                        success = !cancellation.get()
                    }
                } catch (_: CancellationException) {
                    // User input takes priority. Partial pixels are never published.
                } catch (_: OutOfMemoryError) {
                    // Optional optimization: leave ordinary rendering available.
                } catch (e: RuntimeException) {
                    android.util.Log.w("Creatiq", "Lower layer warmup not available", e)
                } finally {
                    val result = output
                    if (!success) result?.recycle()
                    val prepared = if (success) result else null
                    val elapsed = SystemClock.uptimeMillis() - start
                    if (!warmHandler.post {
                        if (warmJob === cancellation) warmJob = null
                        val latest = warmLowerPrefix(history.state.layers)
                        if (prepared != null && !cancellation.get() && isAttachedToWindow && !locked &&
                            lowerCheckpoint == null && current?.bitmap?.width == width &&
                            current?.bitmap?.height == height && workScale == scale && workBounds == bounds &&
                            latest != null && sameClipGroups(prefix, latest)) {
                            lowerCheckpoint = LowerCheckpoint(prepared, prefix)
                            lastWarmup = "ready in ${elapsed} ms"
                        } else {
                            prepared?.recycle()
                            if (!cancellation.get()) lastWarmup = "not used"
                        }
                    }) prepared?.recycle()
                }
            }, "Creatiq-lower-warmup").start()
        }
        warmRequest = request
        lastWarmup = "waiting for idle"
        warmHandler.postDelayed(request, 750)
    }

    fun releaseLowerCheckpoint() {
        // This bitmap is drawn only into software targets, never held by the display renderer.
        lowerCheckpoint?.bitmap?.let { if (it !== diskWriterBitmap) it.recycle() }
        lowerCheckpoint = null
    }

    fun canLoadDiskCheckpoint() = lowerCheckpoint == null && diskWriterBitmap == null && warmJob == null

    fun borrowColdCheckpoint(): Bitmap? {
        if (diskWriterBitmap != null) return null
        val checkpoint = lowerCheckpoint ?: return null
        val currentBelow = ClipBands.from(history.state).below
        if (currentBelow.size < checkpoint.groups.size ||
            !sameClipGroups(checkpoint.groups, currentBelow.take(checkpoint.groups.size))) return null
        return checkpoint.bitmap.also { diskWriterBitmap = it }
    }

    fun finishColdCheckpointWrite(bitmap: Bitmap) {
        if (diskWriterBitmap !== bitmap) return
        diskWriterBitmap = null
        if (lowerCheckpoint?.bitmap !== bitmap) bitmap.recycle()
    }

    private fun saveLowerCheckpoint(buffer: Buffer, prefix: List<ClipGroup>) {
        val source = buffer.bitmap
        val limitBytes = LOWER_CHECKPOINT_BYTES
        if (lowerCheckpoint != null || diskWriterBitmap != null || warmJob != null || lowerCheckpointDisabled ||
            source.width.toLong() * source.height * 4L > limitBytes) return
        val snapshot = try {
            Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            lowerCheckpointDisabled = true
            return
        }
        if (snapshot.allocationByteCount.toLong() > limitBytes) {
            snapshot.recycle()
            lowerCheckpointDisabled = true
            return
        }
        snapshot.density = source.density
        Canvas(snapshot).drawBitmap(source, 0f, 0f, checkpointCopyPaint)
        lowerCheckpoint = LowerCheckpoint(snapshot, prefix.toList())
    }

    private fun updateLowerBand(target: Buffer, previous: List<ClipGroup>, groups: List<ClipGroup>,
                                workspace: ComposeBuffers): Int {
        val checkpointSize = LOWER_CHECKPOINT_GROUPS
        val checkpoint = lowerCheckpoint
        // Keep a deeper checkpoint on a short jump down only if its overlapping visible groups match.
        if (checkpoint != null) {
            val shared = minOf(checkpoint.groups.size, groups.size)
            if (!sameClipGroups(checkpoint.groups.subList(0, shared), groups.subList(0, shared))) {
                releaseLowerCheckpoint()
            }
        }
        val cached = lowerCheckpoint
        val from = when {
            // Appending to the live composite avoids a bitmap copy as well as replay.
            matchingClipPrefix(previous, groups) &&
                (cached == null || previous.size >= cached.groups.size || !matchingClipPrefix(cached.groups, groups)) ->
                previous.size
            cached != null && matchingClipPrefix(cached.groups, groups) -> {
                target.canvas.drawBitmap(cached.bitmap, 0f, 0f, checkpointCopyPaint)
                cached.groups.size
            }
            else -> {
                target.bitmap.eraseColor(Color.TRANSPARENT)
                0
            }
        }
        val save = target.canvas.save()
        try {
            clipWork(target.canvas)
            for (index in from until groups.size) {
                drawEditorGroup(groups[index], target, workspace)
                if (index + 1 == checkpointSize && lowerCheckpoint == null)
                    saveLowerCheckpoint(target, groups.subList(0, checkpointSize))
            }
        } finally {
            target.canvas.restoreToCount(save)
        }
        return from
    }

    private fun prepareClipCompanions(now: ClipBands, before: ClipBands?, middle: Buffer,
                                      workspace: ComposeBuffers) {
        val w = middle.bitmap.width
        val h = middle.bitmap.height
        if (now.grouped && !now.activeIsBase && now.base.visible && now.base.hasPixels()) {
            val hasOld = clipUnderlay != null
            val beneath = clipUnderlay ?: Buffer(w, h).also { clipUnderlay = it }
            if (!hasOld || before == null || before.base.image !== now.base.image || before.base.strokes !== now.base.strokes ||
                before.base.mask !== now.base.mask || !sameBand(before.beneathActive, now.beneathActive)) bandReplay.renderClipBase(beneath, now.base, now.beneathActive, workspace)
        } else clipUnderlay = null
        if (now.grouped && now.aboveActive.isNotEmpty()) {
            val hasOld = clipOverlay != null
            val overlay = clipOverlay ?: Buffer(w, h).also { clipOverlay = it }
            if (!hasOld || before == null || !sameBand(before.aboveActive, now.aboveActive)) {
                renderBand(overlay, now.aboveActive, workspace)
            }
        } else clipOverlay = null
    }

    private fun refreshActiveMask(force: Boolean = false) {
        val strokes = history.state.layer.mask
        val base = current
        if (strokes == null || base == null || (strokes.isEmpty() && maskShade == null)) {
            currentMask = null
            maskSnapshot = null
            return
        }
        val old = currentMask
        if (!force && old != null && maskSnapshot === strokes) return
        val buffer = old ?: Buffer(base.bitmap.width, base.bitmap.height).also { currentMask = it }
        buffer.bitmap.eraseColor(Color.BLACK)
        val c = buffer.canvas
        val save = c.save()
        clipWork(c)
        drawVectorLayer(c, SketchLayer(strokes = strokes), maskBrush, workScale, 0f, 0f)
        c.restoreToCount(save)
        maskSnapshot = strokes
    }

    private fun residentBufferBytes() = listOfNotNull(low, current, high, liveStroke, clipUnderlay, clipOverlay, currentMask)
        .sumOf { it.bitmap.allocationByteCount.toLong() } + lowerCheckpointBytes() + upperCheckpointBytes() + groupRasters.bytes

    private fun lowerCheckpointBytes() = lowerCheckpoint?.bitmap?.allocationByteCount?.toLong() ?: 0L
    private fun upperCheckpointBytes() = upperCheckpoint?.bitmap?.allocationByteCount?.toLong() ?: 0L

    private fun mib(bytes: Long) = String.format(Locale.US, "%.1f MiB", bytes / 1048576.0)

    fun renderBufferSummary(): String = "Render buffers: ${mib(residentBufferBytes())} · " +
        "Last rebuild scratch: ${mib(lastRenderMemory?.scratchBytes ?: 0L)}"

    fun renderMemoryDetails(): String = buildString {
        fun appendReading(title: String, reading: RenderMemoryReading?) {
            append(title).append('\n')
            if (reading == null) {
                append("Open a saved project to record this reading.\n")
                return
            }
            append(reading.action).append(" · ").append(reading.activeLayer)
                .append(" · ").append(reading.backingWidth).append('×').append(reading.backingHeight).append('\n')
            append("Render buffers: ").append(mib(reading.residentBytes))
                .append(" · Scratch: ").append(mib(reading.scratchBytes)).append('\n')
            if (reading.scratch.isEmpty()) append("No compositor scratch allocated.\n")
            for (item in reading.scratch) {
                append(item.surface.label).append(" · ").append(mib(item.bytes))
                    .append("\n").append(item.reason).append('\n')
            }
        }
        appendReading("Last project open", openRenderMemory)
        if (lastRenderMemory !== openRenderMemory) {
            append('\n')
            appendReading("Latest rebuild", lastRenderMemory)
        }
        append("\nLower-layer checkpoint: ").append(mib(lowerCheckpointBytes())).append('\n')
        append("Background warmup: ").append(lastWarmup).append('\n')
        append("Layer rasters: ").append(mib(groupRasters.bytes)).append(" · ")
            .append(groupRasters.size).append(" held · budget ").append(mib(groupRasters.budget)).append('\n')
        append("\nScratch shows the first request per buffer, or largest bounded layer if no full layer was needed. It excludes other app or GPU memory.")
    }

    private fun rebuild(action: String = "Rebuild", projectOpen: Boolean = false,
                        measurePhases: Boolean = false): LayerRebuildTiming? {
        val middle = current ?: return null
        val times = if (measurePhases) LongArray(6) else null
        fun mark(index: Int) { if (times != null) times[index] = SystemClock.elapsedRealtimeNanos() }
        mark(0)
        val w = middle.bitmap.width
        val h = middle.bitmap.height
        if (history.state.layer.mask == null) maskShade = null
        refreshActiveMask()
        val now = ClipBands.from(history.state)
        val before = rendered
        rasterGroupHits = 0
        // Only a pure selection change guarantees the view's raw pixels match the old active layer.
        if (before != null && action == "Layer selected") keepOutgoingActive(before, middle)
        if (groupRasters.size != 0) groupRasters.retain(clipGroups(history.state.layers))
        var belowReused = 0
        var aboveReused = 0
        ComposeBuffers(w, h).use { workspace ->
            mark(1)
            if (now.below.isEmpty()) low = null
            else {
                val original = low
                val target = original ?: Buffer(w, h).also { low = it }
                if (original == null || before == null || !sameClipGroups(before.below, now.below)) {
                    val previous = if (original != null) before?.below.orEmpty() else emptyList()
                    belowReused = updateLowerBand(target, previous, now.below, workspace)
                } else belowReused = now.below.size
            }
            mark(2)
            if (now.above.isEmpty()) high = null
            else {
                val original = high
                val target = original ?: Buffer(w, h).also { high = it }
                aboveReused = updateUpperBand(target,
                    if (original == null) emptyList() else before?.above.orEmpty(), now.above, workspace)
            }
            mark(3)
            prepareClipCompanions(now, before, middle, workspace)
            mark(4)
            val strokes = now.middle?.strokes.orEmpty()
            // drawCurrent already gates visibility; keep the raw pixels alive while hidden.
            val visible = history.state.layer.visible
            when (val replay = if (visible && currentImage !== history.state.layer.image) ActiveReplay.Full else planActiveReplay(currentStrokes, strokes, visible)) {
                ActiveReplay.Keep -> Unit
                ActiveReplay.Full -> if (!restoreActiveFromRaster(middle, now)) renderMiddle(middle, now.middle)
                is ActiveReplay.Repair -> repairMiddle(now.middle, replay.removed.bounds)
                is ActiveReplay.Append -> {
                    val save = middle.canvas.save()
                    try {
                        clipWork(middle.canvas)
                        drawVectorLayer(middle.canvas, SketchLayer(strokes = listOf(replay.stroke)), ink,
                            workScale, 0f, 0f, middle.bitmap)
                    } finally { middle.canvas.restoreToCount(save) }
                }
            }
            if (visible) { currentStrokes = strokes; currentImage = history.state.layer.image }
            mark(5)
            val reading = RenderMemoryReading(action, history.state.layer.name, w, h,
                residentBufferBytes(), workspace.allocations())
            lastRenderMemory = reading
            if (projectOpen) openRenderMemory = reading
        }
        releaseRasterScratch()
        rendered = now
        invalidate()
        return times?.let {
            LayerRebuildTiming(it[2] - it[1], it[3] - it[2], it[5] - it[4],
                (it[1] - it[0]) + (it[4] - it[3]), belowReused, now.below.size,
                aboveReused, now.above.size, rasterGroupHits, groupRasters.size)
        }
    }

    private fun cancelPending() {
        val uncommitted = pending
        pending = null
        fingerStartPending = false
        active = -1
        stylus = false
        if (!uncommitted.isNullOrEmpty() && !hasStrokeOverlay) {
            if (strokeIsMask) refreshActiveMask(force = true)
            else repairMiddle(history.state.layer, Stroke(uncommitted).bounds)
        }
        postInvalidateOnAnimation()
    }

    fun snapshot(): Sketch? {
        finishStroke()
        if (docWidth == 0f) return null
        return Sketch(docWidth, docHeight, history.state.layers, history.state.active)
    }

    /** End the editor session without retaining the open project behind Gallery. */
    fun closeSketch() {
        stopNavigation()
        cancelLowerWarmup()
        releaseRenderCheckpoints()
        upperCheckpointDisabled = false
        cancelSelection()
        pending = null
        fingerStartPending = false
        active = -1
        stylus = false
        maskShade = null
        layerOpacityDraft = null
        history.replace(Sketch(1f, 1f))
        docWidth = 0f
        docHeight = 0f
        documentBounds.setEmpty()
        workBounds.setEmpty()
        displayBounds.setEmpty()
        // Drop display refcounts rather than explicitly recycling bitmaps while
        // a hardware display list may still be using them.
        low = null
        current = null
        high = null
        currentMask = null
        maskSnapshot = null
        currentStrokes = null
        currentImage = null
        clipUnderlay = null
        clipOverlay = null
        liveStroke = null
        rendered = null
        lastRenderMemory = null
        openRenderMemory = null
        invalidate()
    }

    fun completeCurrentStroke() = finishStroke()

    fun openSketch(sketch: Sketch, measurePhases: Boolean = false,
                   allowRetainedCanvas: Boolean = false, diskBitmap: Bitmap? = null): CanvasOpenResult {
        cancelLowerWarmup()
        val retained = retainOpenLayerState(sketch, docWidth, docHeight, history.state,
            allowRetainedCanvas && current != null && rendered != null && pending == null)
        if (retained == null) {
            lastWarmup = "not started"
            releaseRenderCheckpoints()
            upperCheckpointDisabled = false
            currentStrokes = null
            currentImage = null
            lowerCheckpointDisabled = false
            currentMask = null
            maskSnapshot = null
            rendered = null
        }
        maskShade = null
        layerOpacityDraft = null
        cancelSelection()
        pending = null
        fingerStartPending = false
        active = -1
        stylus = false
        docWidth = sketch.width
        docHeight = sketch.height
        history.replace(retained ?: sketch)
        stopNavigation()
        viewport.document(docWidth, docHeight, width.toFloat(), height.toFloat())
        ensureBuffers()
        val reused = retained != null && rendered != null
        val bitmap = current?.bitmap
        val below = ClipBands.from(history.state).below
        val diskUsed = diskBitmap != null && !reused && lowerCheckpoint == null && diskWriterBitmap == null &&
            bitmap != null && bitmap.width == diskBitmap.width && bitmap.height == diskBitmap.height &&
            below.size >= LOWER_CHECKPOINT_GROUPS
        if (diskUsed && diskBitmap != null && bitmap != null) {
            diskBitmap.density = bitmap.density
            lowerCheckpoint = LowerCheckpoint(diskBitmap, below.take(LOWER_CHECKPOINT_GROUPS))
        } else diskBitmap?.recycle()
        val phases = rebuild("Project open", projectOpen = true, measurePhases = measurePhases)
        historyChanged()
        return CanvasOpenResult(phases, reused, diskUsed)
    }

    private inline fun change(action: () -> Boolean): Boolean {
        cancelLowerWarmup()
        finishStroke()
        if (!action()) return false
        rebuild()
        historyChanged()
        return true
    }

    fun selectLayer(index: Int): LayerRebuildTiming? {
        cancelLowerWarmup()
        finishStroke()
        if (!history.select(index)) return null
        maskShade = null
        return rebuild("Layer selected", measurePhases = true)
    }
    fun addLayer() = historyStep { history.addLayer() }
    fun canRenameLayer(name: String) = history.canRename(name)
    fun renameLayer(name: String) = change { history.renameLayer(name) }
    fun toggleClip() = change { history.toggleClip() }
    fun toggleAlphaLock() = change { history.toggleAlphaLock() }
    fun enterMask(shade: MaskShade, create: Boolean = false) {
        finishStroke()
        if (create && history.addMask()) { rebuild(); historyChanged() }
        if (history.state.layer.mask == null) return
        cancelSelection()
        maskShade = shade
        refreshActiveMask()
        invalidate()
    }
    fun leaveMask() {
        finishStroke()
        maskShade = null
        refreshActiveMask()
        invalidate()
    }
    fun resetMask() = change { history.clearMask() }
    fun removeMask() = change { history.removeMask() }
    fun duplicateLayer(index: Int = history.state.active) = historyStep {
        history.duplicateLayer(index).also { if (it) maskShade = null }
    }
    fun toggleLayer(index: Int): LayerRebuildTiming? {
        cancelLowerWarmup()
        finishStroke()
        if (!history.toggle(index)) return null
        val timing = rebuild(if (history.state.layers[index].visible) "Layer shown" else "Layer hidden",
            measurePhases = true)
        historyChanged()
        return timing
    }
    fun previewLayerOpacity(percent: Int?) {
        layerOpacityDraft = percent
        postInvalidateOnAnimation()
    }
    fun setLayerOpacity(percent: Int) = change { history.setOpacity(percent) }
    fun moveLayer(delta: Int) = change { history.move(delta) }
    fun setBrushSettings(settings: BrushSettings) {
        finishStroke()
        brushSettings = settings.normalized()
        if (brushSettings.opacity == 100) liveStroke = null
    }

    fun setBrushTip(tip: BrushTip, recipe: BrushRecipe = BrushRecipe.BASE) {
        finishStroke()
        selectedTip = tip
        selectedRecipe = recipe
        ink.warm(tip, recipe)
    }

    fun setTool(erase: Boolean, newColor: Int) {
        finishStroke()
        erasing = erase
        color = newColor
    }
    fun deleteLayer(index: Int = history.state.active) = change {
        val deletedActive = index == history.state.active
        history.removeLayer(index).also { if (it && deletedActive) maskShade = null }
    }
    fun clearDrawing() = change { history.clear() }
    private inline fun historyStep(step: () -> Boolean): Boolean = change {
        val target = history.state.active
        val changed = step()
        if (changed && target != history.state.active) maskShade = null
        changed
    }
    fun undo() = historyStep { history.undo() }
    fun redo() = historyStep { history.redo() }

    private fun isPen(event: MotionEvent, index: Int): Boolean =
        event.getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS

    private fun begin(event: MotionEvent, index: Int) {
        val x = event.getX(index)
        val y = event.getY(index)
        if (viewport.documentX(x, y) !in 0f..docWidth ||
            viewport.documentY(x, y) !in 0f..docHeight) return
        finishStroke()
        val state = history.state
        if (!state.layer.visible) {
            Toast.makeText(context, "Show this layer or select a visible layer to draw.", Toast.LENGTH_SHORT).show()
            return
        }
        if (maskShade == null && state.layer.alphaLock && erasing) {
            Toast.makeText(context, "Turn off Alpha Lock to erase.", Toast.LENGTH_SHORT).show()
            return
        }
        strokeBudget = MAX_POINTS - state.points
        if (state.strokes >= MAX_ACTIONS || strokeBudget <= 0) {
            Toast.makeText(context, "Test sketch limit reached. Undo, clear a layer, or open a new canvas.", Toast.LENGTH_SHORT).show()
            return
        }
        active = event.getPointerId(index)
        stylus = isPen(event, index)
        val shade = maskShade
        strokeIsMask = shade != null
        strokeAlphaLocked = !strokeIsMask && state.layer.alphaLock
        strokeErase = !strokeIsMask && erasing
        strokeTip = if (strokeErase || strokeIsMask) BrushTip.CLASSIC else selectedTip
        strokeRecipe = if (strokeErase || strokeIsMask) BrushRecipe.BASE else selectedRecipe
        strokeColor = shade?.coverageColor ?: brushSettings.colorFor(color, strokeErase)
        if (hasStrokeOverlay) {
            val buffer = current
            if (buffer == null) {
                active = -1
                return
            }
            val live = liveStroke ?: Buffer(buffer.bitmap.width, buffer.bitmap.height).also { liveStroke = it }
            live.bitmap.eraseColor(Color.TRANSPARENT)
        }
        pending = ArrayList()
        fingerStartPending = isFinger(event, index)
        if (fingerStartPending) {
            startX = x
            startY = y
            startPressure = event.getPressure(index)
        } else addPoint(x, y, event.getPressure(index))
        lastReported = -1
        nextReport = 0L
        showPressure(event.getPressure(index))
    }

    // Don't dirty the artwork for the first finger of a pinch or undo tap.
    private fun flushFingerStart() {
        if (!fingerStartPending) return
        fingerStartPending = false
        addPoint(startX, startY, startPressure)
    }

    private fun finishStroke() {
        val stroke = pending
        pending = null
        fingerStartPending = false
        active = -1
        stylus = false
        if (!stroke.isNullOrEmpty()) {
            if (strokeIsMask) {
                if (history.paintMask(Stroke(stroke, strokeColor))) {
                    maskSnapshot = history.state.layer.mask
                    rendered = ClipBands.from(history.state)
                    historyChanged()
                } else refreshActiveMask(force = true)
                invalidate()
                return
            }
            if (history.addStroke(Stroke(stroke, strokeColor, strokeErase, strokeTip, recipe = strokeRecipe))) {
                if (hasStrokeOverlay) {
                    val paint = if (strokeAlphaLocked) lockedLivePaint else livePaint
                    paint.alpha = strokeAlpha
                    liveStroke?.let { current?.canvas?.drawBitmap(it.bitmap, 0f, 0f, paint) }
                }
                currentStrokes = history.state.layer.strokes
                currentImage = history.state.layer.image
                rendered = ClipBands.from(history.state)
                historyChanged()
            } else {
                if (!hasStrokeOverlay) repairMiddle(history.state.layer, Stroke(stroke).bounds)
                invalidate()
            }
        }
    }

    private fun isFinger(event: MotionEvent, index: Int): Boolean =
        event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER

    private fun resetPair(event: MotionEvent, skipIndex: Int = -1): Boolean {
        var a = -1
        var b = -1
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex || !isFinger(event, i)) continue
            if (a == -1) a = i
            else { b = i; break }
        }
        if (b == -1) {
            firstFinger = -1
            secondFinger = -1
            return false
        }
        firstFinger = event.getPointerId(a)
        secondFinger = event.getPointerId(b)
        val ax = event.getX(a)
        val ay = event.getY(a)
        val bx = event.getX(b)
        val by = event.getY(b)
        previousX = (ax + bx) / 2
        previousY = (ay + by) / 2
        previousSpan = hypot(bx - ax, by - ay)
        previousAngle = pairAngle(ax, ay, bx, by)
        rotating = false
        return true
    }

    private fun beginNavigation() {
        navigation = true
        cancelPending()
    }

    private fun moveNavigation(event: MotionEvent) {
        // Tiny tap jitter must not nudge the viewport, or be applied after the tap.
        if (!taps.moved) return
        val a = if (firstFinger == -1) -1 else event.findPointerIndex(firstFinger)
        val b = if (secondFinger == -1) -1 else event.findPointerIndex(secondFinger)
        if (a < 0 || b < 0) {
            resetPair(event)
            return
        }
        val ax = event.getX(a)
        val ay = event.getY(a)
        val bx = event.getX(b)
        val by = event.getY(b)
        val x = (ax + bx) / 2
        val y = (ay + by) / 2
        val span = hypot(bx - ax, by - ay)
        val angle = pairAngle(ax, ay, bx, by)
        val validPair = previousSpan >= 8f * density && span >= 8f * density
        val factor = if (validPair) span / previousSpan else 1f
        val turn = wrappedDegrees(angle - previousAngle)
        // Let pinches drift a few degrees without rotating; deliberate twists unlock rotation.
        if (!validPair) {
            rotating = false
            previousAngle = angle
        } else if (kotlin.math.abs(turn) >= 5f) rotating = true
        val degrees = if (validPair && rotating) turn else 0f
        if (viewport.transform(previousX, previousY, x, y, factor, degrees)) {
            postInvalidateOnAnimation()
        }
        previousX = x
        previousY = y
        previousSpan = span
        if (rotating) previousAngle = angle
    }

    private fun pairAngle(ax: Float, ay: Float, bx: Float, by: Float): Float =
        Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble())).toFloat()

    private fun stopNavigation(): Boolean {
        val wasNavigating = navigation
        navigation = false
        firstFinger = -1
        secondFinger = -1
        return wasNavigating
    }

    private fun endNavigation(tap: CanvasTap? = null) {
        if (!stopNavigation()) return
        val changed = when (tap) {
            CanvasTap.UNDO -> history.undo()
            CanvasTap.REDO -> history.redo()
            null -> false
        }
        if (changed && tap != null) {
            rebuild()
            historyChanged()
            tapFeedback(tap)
        }
    }

    private fun trackTap(event: MotionEvent): CanvasTap? {
        val action = event.actionMasked
        val index = event.actionIndex
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
            taps.reset(event.eventTime)
        }
        if (action == MotionEvent.ACTION_CANCEL) return null
        // Touch batches may include an excursion that is absent from the final sample.
        for (i in 0 until event.pointerCount) {
            if (!isFinger(event, i)) {
                taps.block()
                continue
            }
            val id = event.getPointerId(i)
            for (j in 0 until event.historySize) {
                taps.position(id, event.getHistoricalX(i, j), event.getHistoricalY(i, j))
            }
            taps.position(id, event.getX(i), event.getY(i))
        }
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && isFinger(event, index)) {
            taps.press(event.getPointerId(index), event.getX(index), event.getY(index), event.eventTime)
        }
        return if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && isFinger(event, index)) {
            taps.release(event.getPointerId(index), event.eventTime, action == MotionEvent.ACTION_UP)
        } else null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelLowerWarmup()
        if (locked || layerOpacityDraft != null) return true
        if (selecting) return trackSelection(event)
        val action = event.actionMasked
        val index = event.actionIndex
        val tap = trackTap(event)
        if (navigation) {
            when (action) {
                MotionEvent.ACTION_MOVE -> moveNavigation(event)
                MotionEvent.ACTION_POINTER_DOWN -> if (firstFinger == -1) resetPair(event) else Unit
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(index)
                    if (lifted == firstFinger || lifted == secondFinger) resetPair(event, index)
                }
                MotionEvent.ACTION_CANCEL -> endNavigation()
                MotionEvent.ACTION_UP -> endNavigation(tap)
                MotionEvent.ACTION_DOWN -> { endNavigation(); begin(event, index) }
            }
            return true
        }
        // Finger/palm contacts do not interrupt an active S Pen stroke.
        if (action == MotionEvent.ACTION_POINTER_DOWN && !stylus &&
            isFinger(event, index) && resetPair(event)) {
            beginNavigation()
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> begin(event, index)
            MotionEvent.ACTION_POINTER_DOWN -> if (isPen(event, index) && !stylus) {
                if (pending != null) cancelPending()
                begin(event, index)
            }
            MotionEvent.ACTION_MOVE -> if (active != -1) {
                val i = event.findPointerIndex(active)
                if (i >= 0) {
                    if (fingerStartPending) {
                        val min = 2f * density
                        var moved = hypot(event.getX(i) - startX, event.getY(i) - startY) >= min
                        for (j in 0 until event.historySize) {
                            if (hypot(event.getHistoricalX(i, j) - startX, event.getHistoricalY(i, j) - startY) >= min) {
                                moved = true
                                break
                            }
                        }
                        if (moved) flushFingerStart()
                    }
                    if (fingerStartPending) return true
                    for (j in 0 until event.historySize) {
                        addPoint(event.getHistoricalX(i, j), event.getHistoricalY(i, j), event.getHistoricalPressure(i, j))
                    }
                    if (active != -1) {
                        addPoint(event.getX(i), event.getY(i), event.getPressure(i))
                        if (active != -1) showPressure(event.getPressure(i))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(index) == active) {
                    flushFingerStart()
                    addPoint(event.getX(index), event.getY(index), event.getPressure(index), keepRadius = true)
                    finishStroke()
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelPending()
        }
        postInvalidateOnAnimation()
        return true
    }

    override fun onDetachedFromWindow() {
        stopNavigation()
        super.onDetachedFromWindow()
    }

    private fun showPressure(p: Float) {
        val bucket = (p * 100).toInt()
        val time = SystemClock.uptimeMillis()
        if (bucket != lastReported && time >= nextReport) {
            report(stylus, p)
            lastReported = bucket
            nextReport = time + 125L
        }
    }

    private fun addPoint(x: Float, y: Float, p: Float, keepRadius: Boolean = false) {
        val stroke = pending ?: return
        if (stroke.size >= strokeBudget) {
            finishStroke()
            return
        }
        val old = stroke.lastOrNull()
        val radius = brushSettings.radius(p, stylus, strokeErase, strokeTip, strokeRecipe)
        val force = if (strokeTip.hasGrain && stylus)
            strokeRecipe.grainForce(if (p.isFinite()) p.coerceIn(0f, 1f) else 0f) else 1f
        val point = Dot(
            viewport.documentX(x, y).coerceIn(0f, docWidth),
            viewport.documentY(x, y).coerceIn(0f, docHeight),
            if (keepRadius && old != null) old.radius else radius,
            if (keepRadius && old != null) old.force else force
        )
        if (point == old) return
        stroke.add(point)
        val destination = if (strokeIsMask) currentMask
            else if (hasStrokeOverlay) liveStroke else current
        val c = destination?.canvas ?: return
        val ink = if (strokeIsMask) maskBrush else ink
        ink.bind(strokeColor, strokeErase, strokeTip, workScale, workBounds.left, workBounds.top, strokeRecipe)
        c.save()
        clipWork(c)
        if (old == null) {
            ink.dab(c, strokeTip, workBounds.left + point.x * workScale, workBounds.top + point.y * workScale,
                point.radius * workScale, point.force)
        } else paintSegment(c, ink, strokeTip, workScale, workBounds.left, workBounds.top, old, point, strokeRecipe)
        c.restore()
        ink.paint.xfermode = null
    }
}

/** Small, isolated pad. Changing its recipe never changes document state or history. */
private class BrushTrial(context: Context, private val tip: BrushTip, private val settings: BrushSettings,
                         private val color: Int, initial: BrushRecipe) : View(context) {
    private data class Sample(val x: Float, val y: Float, val force: Float, val pen: Boolean)
    private val ink = StrokeInk()
    private val samples = ArrayDeque<ArrayList<Sample>>()
    private var active: ArrayList<Sample>? = null
    private var pointer = -1
    private val opacity = settings.colorFor(color, false) ushr 24
    var recipe = initial
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        contentDescription = "Brush preview drawing pad"
    }

    fun clear() {
        samples.clear()
        active = null
        pointer = -1
        invalidate()
    }

    private fun stylize(p: Sample) = Dot(p.x, p.y,
        settings.radius(p.force, p.pen, false, tip, recipe),
        if (p.pen) recipe.grainForce(p.force) else 1f)

    private fun render(canvas: Canvas, points: List<Sample>) {
        if (points.isEmpty()) return
        val layer = if (opacity < 255) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), opacity)
            else -1
        ink.bind(color, false, tip, 1f, 0f, 0f, recipe)
        var last = stylize(points.first())
        ink.dab(canvas, tip, last.x, last.y, last.radius, last.force)
        for (i in 1 until points.size) {
            val p = stylize(points[i])
            paintSegment(canvas, ink, tip, 1f, 0f, 0f, last, p, recipe)
            last = p
        }
        if (layer != -1) canvas.restoreToCount(layer)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (samples.isEmpty() && active == null) {
            val line = List(28) { i ->
                val t = i / 27f
                Sample(width * (.12f + .76f * t),
                    height * (.5f + .17f * kotlin.math.sin(t * 6.2831855f)), .16f + .84f * t, true)
            }
            render(canvas, line)
        } else {
            for (stroke in samples) render(canvas, stroke)
            active?.let { render(canvas, it) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        fun add(x: Float, y: Float, force: Float, pen: Boolean) {
            val points = active ?: return
            val point = Sample(x.coerceIn(0f, width.toFloat()), y.coerceIn(0f, height.toFloat()),
                if (force.isFinite()) force.coerceIn(0f, 1f) else 0f, pen)
            if (points.lastOrNull() == point) return
            if (points.size < 300) points.add(point)
            else points[points.lastIndex] = point
        }
        fun pen(i: Int) = event.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                pointer = event.getPointerId(index)
                active = ArrayList()
                add(event.getX(index), event.getY(index), event.getPressure(index), pen(index))
            }
            MotionEvent.ACTION_MOVE -> {
                val i = if (pointer < 0) -1 else event.findPointerIndex(pointer)
                if (i >= 0) {
                    for (j in 0 until event.historySize) {
                        add(event.getHistoricalX(i, j), event.getHistoricalY(i, j),
                            event.getHistoricalPressure(i, j), pen(i))
                    }
                    add(event.getX(i), event.getY(i), event.getPressure(i), pen(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(index) == pointer) {
                active?.let {
                    if (samples.size >= 6) samples.removeFirst()
                    samples.addLast(it)
                }
                pointer = -1
                active = null
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                pointer = -1
                active = null
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        postInvalidateOnAnimation()
        return true
    }
}

private fun paintSegment(c: Canvas, ink: StrokeInk, tip: BrushTip, scale: Float, left: Float, top: Float,
                         a: Dot, b: Dot, recipe: BrushRecipe = BrushRecipe.BASE) {
    val dx = (b.x - a.x) * scale
    val dy = (b.y - a.y) * scale
    val startX = left + a.x * scale
    val startY = top + a.y * scale
    val r0 = a.radius * scale
    val dr = (b.radius - a.radius) * scale
    val steps = ceil(hypot(dx, dy) / maxOf(0.45f, minOf(r0, r0 + dr) * (if (recipe.spacing == 100) tip.spacing else tip.spacing * recipe.spacing / 100f)))
        .toInt().coerceIn(1, 4096)
    for (j in 1..steps) {
        val t = j.toFloat() / steps
        ink.dab(c, tip, startX + dx * t, startY + dy * t, r0 + dr * t, a.force + (b.force - a.force) * t)
    }
}