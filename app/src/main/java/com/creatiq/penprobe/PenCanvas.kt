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
import android.graphics.BlurMaskFilter
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.graphics.LinearGradient
import android.graphics.RadialGradient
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

internal class PenCanvas(context: Context, private val report: (Boolean, Float) -> Unit) : View(context) {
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
    private val hasStrokeOverlay get() = !strokeIsMask &&
        (strokeSoft != null || (!strokeErase && (strokeAlpha < 255 || strokeAlphaLocked || shapeOverlay)))
    /** The feathered selection the current stroke stays inside (null: none, or a hard edge). */
    private var strokeSoft: SelectionMove? = null
    private var softMask: Bitmap? = null
    private var softMaskKey: Any? = null
    private val softMaskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val softLivePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** The soft edge at the work buffer's size, made once per selection and buffer. */
    private fun softMaskFor(soft: SelectionMove, w: Int, h: Int): Bitmap? {
        val key = listOf(soft, w, h, workScale, workBounds.left, workBounds.top)
        if (key != softMaskKey || softMask == null) {
            softMask?.recycle()
            softMask = clipBitmap(soft, w, h, workScale, workBounds.left, workBounds.top, Bitmap.Config.ARGB_8888)
            softMaskKey = key
        }
        return softMask
    }

    /** How the masked overlay joins the layer: erasing cuts, alpha lock keeps to the paint, else paints over. */
    private fun softLive(): Paint = softLivePaint.apply {
        xfermode = when {
            strokeErase -> PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            strokeAlphaLocked -> CLIP_BLEND
            else -> null
        }
        alpha = if (strokeErase) 255 else strokeAlpha
    }

    /** Draw the live overlay through the soft edge onto [canvas] (the screen, or the layer at the end). */
    private fun drawSoftOverlay(canvas: Canvas, dst: RectF?) {
        val live = liveStroke?.bitmap ?: return
        val soft = strokeSoft ?: return
        val mask = softMaskFor(soft, live.width, live.height) ?: return
        val layer = if (dst != null) canvas.saveLayer(dst, softLive()) else canvas.saveLayer(null, softLive())
        if (dst != null) canvas.drawBitmap(live, null, dst, null) else canvas.drawBitmap(live, 0f, 0f, null)
        if (dst != null) canvas.drawBitmap(mask, null, dst, softMaskPaint) else canvas.drawBitmap(mask, 0f, 0f, softMaskPaint)
        canvas.restoreToCount(layer)
    }
    private val lockedLivePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = CLIP_BLEND }
    private val maskBrush = StrokeInk()
    private val maskApplyPaint = maskCoveragePaint()
    private val maskDisplayPaint = maskCoveragePaint(filtered = true)
    private var high: Buffer? = null
    // Software-only; the hardware canvas sees only the composed high band.
    private var upperCheckpoint: Buffer? = null
    private var upperCheckpointGroups: List<ClipGroup> = emptyList()
    private var upperCheckpointDisabled = false
    private val rasterGroups = RasterGroupCache<Buffer>(budget = rasterCacheBudget(
        android.app.ActivityManager.MemoryInfo().also {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it)
        }.totalMem)) { /* May still be in a display list: drop the reference, never recycle. */ }
    // GPU stack: band groups are drawn one by one on the hardware canvas instead of CPU-merged bands.
    private val gpuStack = true
    private class StackItem(val bitmap: Bitmap, val alpha: Int)
    private var belowStack: List<StackItem>? = null
    private var aboveStack: List<StackItem>? = null
    private val stackPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Layer stack: every layer and mask is its own raster; clipping, masks and opacity are applied
    // on the hardware canvas each frame. Falls back to the band pipeline if rasters cannot be held.
    private val layerStackMode = true
    private val layerRasters = IdentityRasterCache<Bitmap>(rasterCacheBudget(deviceRamBytes(context)))
    private var layerRastersDisabled = false
    // Why layer rasters were lost or skipped this session, for the benchmark report.
    private val rasterEvents = linkedMapOf<String, Int>()
    private fun noteRasterEvent(reason: String) { rasterEvents[reason] = (rasterEvents[reason] ?: 0) + 1 }
    private var layerStack: List<StackGroup>? = null

    // Opening: missing layer and mask rasters render in parallel off the UI thread. The canvas shows
    // the layers that are ready; drawing input waits until all of them are.
    private val rasterPool = Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().minus(1).coerceIn(1, 4)) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY); r.run() },
            "creatiq-raster").apply { isDaemon = true }
    }
    private var loadingLayers = false
    private var loadSession = 0
    private var loadStartNs = 0L
    private var loadTotal = 0
    private var loadDone = 0
    private val pendingRasters = ArrayList<Pair<Any, Any?>>()
    private val loadWaiters = ArrayList<(Long) -> Unit>()
    /** Progress of an open: done/total rasters, and total time once done == total. */
    var layerLoadProgress: (done: Int, total: Int, ms: Long) -> Unit = { _, _, _ -> }
    val layersLoading get() = loadingLayers
    val layerLimit get() = history.layerLimit

    /** Benchmark helper: pan and zoom like a two-finger gesture around the view center. */
    /** Brush benchmark: one synthetic S Pen event at view position (x, y), through the normal touch path. */
    fun benchmarkPen(action: Int, downTime: Long, x: Float, y: Float, pressure: Float) {
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; this.pressure = pressure; size = 1f }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
        onTouchEvent(event)
        event.recycle()
    }

    fun benchmarkNudge(dx: Float, zoom: Float) {
        val cx = width / 2f
        val cy = height / 2f
        if (viewport.transform(cx, cy, cx + dx, cy, zoom)) invalidate()
    }

    /** Run [action] once every layer of the open document is on screen (immediately if already so). */
    fun whenLayersLoaded(action: (Long) -> Unit) {
        if (!loadingLayers) post { action(0L) } else loadWaiters += action
    }

    private fun isPending(a: Any, b: Any?) = pendingRasters.any { it.first === a && it.second === b }

    private fun requestRaster(a: Any, b: Any?, layer: SketchLayer?, mask: List<Stroke>?) {
        if (isPending(a, b)) return
        val base = current ?: return
        pendingRasters += a to b
        loadTotal++
        val session = loadSession
        val w = base.bitmap.width
        val h = base.bitmap.height
        val density = base.bitmap.density
        val scale = workScale
        val bounds = RectF(workBounds)
        rasterPool.execute {
            val buffer = try {
                Buffer(w, h).also { buffer ->
                    buffer.bitmap.density = density
                    val ink = StrokeInk()
                    val c = buffer.canvas
                    if (mask != null) {
                        buffer.bitmap.eraseColor(Color.BLACK)
                        c.clipRect(bounds)
                        drawVectorLayer(c, SketchLayer(strokes = mask), ink, scale, 0f, 0f)
                    } else {
                        c.clipRect(0f, 0f, bounds.right, bounds.bottom)
                        drawVectorLayer(c, checkNotNull(layer), ink, scale, 0f, 0f, buffer.bitmap)
                    }
                }
            } catch (_: OutOfMemoryError) { null } catch (_: RuntimeException) { null }
            val gpu = buffer?.bitmap?.let { if (mask == null) cropRaster(it) else it.toGpuRaster() }
            post { finishRaster(session, a, b, gpu) }
        }
    }

    private fun finishRaster(session: Int, a: Any, b: Any?, buffer: Bitmap?) {
        if (session != loadSession) return
        pendingRasters.removeAll { it.first === a && it.second === b }
        loadDone++
        if (buffer == null) {
            // Render the rest the ordinary way (or fall back to bands) rather than leaving gaps.
            endLoading()
            rebuild(allowAsync = false)
            return
        }
        layerRasters.put(a, b, buffer, rasterBytes(buffer))
        if (pendingRasters.isEmpty()) endLoading()
        else layerLoadProgress(loadDone, loadTotal, 0L)
        current?.let { layerStack = prepareLayerStack(it.bitmap.density) ?: layerStack }
        invalidate()
    }

    private fun startLoading() {
        loadSession++
        pendingRasters.clear()
        loadingLayers = true
        loadStartNs = SystemClock.elapsedRealtimeNanos()
        loadTotal = 0
        loadDone = 0
    }

    private fun endLoading() {
        if (!loadingLayers) return
        loadingLayers = false
        pendingRasters.clear()
        val ms = (SystemClock.elapsedRealtimeNanos() - loadStartNs) / 1_000_000
        layerLoadProgress(loadDone, loadDone, ms)
        val waiters = loadWaiters.toList()
        loadWaiters.clear()
        waiters.forEach { it(ms) }
    }

    private fun cancelLoading() {
        loadSession++
        pendingRasters.clear()
        loadingLayers = false
        loadWaiters.clear()
    }
    private val stackClipPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = CLIP_BLEND }
    private val stackGroupPaint = Paint()
    private val blendChildPaint = Paint()
    private val stackBlendPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val baseClipPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val rasterGroupPaint = Paint()
    private var rasterGroupHits = 0
    private var captureRasterGroups = false
    private var rasterGroupsDisabled = false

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

    /** Drawing guide: strokes are repeated in mirror image around the canvas centre. */
    var symmetry = Symmetry.OFF
        set(value) { field = value; invalidate() }
    /** Hold the pen still at the end of a stroke to turn it into a clean line or shape. */
    var quickShape = true
    /** Called with the shape's name when QuickShape snaps a stroke. */
    var onQuickShape: ((String) -> Unit)? = null
    private var strokeMirrors: List<(Dot) -> Dot> = emptyList()
    private var shapeLocked = false
    /** How long the pen rests before QuickShape snaps. */
    var quickShapeDelayMs = 650L
    /** After a snap the shape is drawn on the overlay, so dragging it never touches the layer. */
    private var shapeOverlay = false
    private var shapeBase: FittedShape? = null
    private var shapePerfect: FittedShape? = null
    private var shapePivotX = 0f
    private var shapePivotY = 0f
    private var shapeGrabX = 0f
    private var shapeGrabY = 0f
    private var shapeScale = 1f
    private var shapeTurn = 0f
    private var shapeRadius = 1f
    private var shapeForce = 1f
    private var shapeDrawnKind = ShapeKind.LINE

    // ---- Edit Shape: after a QuickShape, its handles can be moved one by one. ----
    private class ShapeRecord(val kind: ShapeKind, val nodes: FloatArray, val radius: Float, val force: Float,
                              val layer: Int, val stroke: Stroke)
    /** The last snapped shape, while it is still the newest stroke of its layer. */
    private var lastShape: ShapeRecord? = null
    private var shapeEditing = false
    private var shapeUndoInternal = false
    val shapeEditingNow get() = shapeEditing
    private var editKind = ShapeKind.LINE
    private var editNodes: FloatArray? = null
    private var editNode = -1
    private var editStart: FloatArray? = null
    private var editDownX = 0f
    private var editDownY = 0f
    /** 0: nothing to edit, 1: the last shape can be edited, 2: editing. */
    var shapeEditChanged: (Int) -> Unit = {}
    private fun shapeEditState(state: Int) = shapeEditChanged(state)

    /** Edit Shape: take the last QuickShape back and show its handles. */
    fun editLastShape(): Boolean {
        val r = lastShape ?: return false
        val state = history.state
        if (pending != null || selecting || adjust != null || merging || smudgePending > 0 || warp != null ||
            state.active != r.layer || state.layers.getOrNull(r.layer)?.strokes?.lastOrNull() !== r.stroke) {
            lastShape = null; shapeEditState(0); return false
        }
        shapeUndoInternal = true
        val undone = try { undo() } finally { shapeUndoInternal = false }
        if (!undone || history.state.layers[r.layer].strokes.lastOrNull() === r.stroke) return false
        settleActivePixels()
        val buffer = current ?: return false
        strokeIsMask = false
        strokeErase = false
        strokeTip = r.stroke.tip
        strokeRecipe = r.stroke.recipe
        strokeColor = r.stroke.color
        strokeAlphaLocked = history.state.layer.alphaLock
        strokeSoft = clipNow?.takeIf { it.feather > 0f }
        strokeMirrors = emptyList()
        stylus = false
        active = -1
        resetShape()
        val live = liveStroke ?: Buffer(buffer.bitmap.width, buffer.bitmap.height).also { liveStroke = it }
        live.bitmap.eraseColor(Color.TRANSPARENT)
        shapeOverlay = true
        pending = ArrayList()
        shapeLocked = true
        shapeRadius = r.radius; shapeForce = r.force
        shapeScale = 1f; shapeTurn = 0f; shapePivotX = 0f; shapePivotY = 0f
        editKind = if (r.kind == ShapeKind.CIRCLE) ShapeKind.ELLIPSE else r.kind
        editNodes = r.nodes.copyOf()
        shapeEditing = true
        lastShape = null
        applyEditNodes()
        shapeEditState(2)
        return true
    }

    private fun applyEditNodes() {
        val nodes = editNodes ?: return
        shapeBase = shapeFromNodes(editKind, nodes) ?: return
        renderShape()
    }

    /** Done editing: the shape becomes a stroke again (one undo step). */
    fun finishShapeEdit() {
        if (!shapeEditing) return
        finishStroke()
        invalidate()
    }

    private fun trackShapeEdit(event: MotionEvent): Boolean {
        val nodes = editNodes ?: return true
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val px = event.getX(index); val py = event.getY(index)
                var best = -1; var bestD = (28f * density).let { it * it }
                for (i in 0 until nodes.size / 2) {
                    val dx = viewport.screenX(nodes[2 * i], nodes[2 * i + 1]) - px
                    val dy = viewport.screenY(nodes[2 * i], nodes[2 * i + 1]) - py
                    if (dx * dx + dy * dy <= bestD) { bestD = dx * dx + dy * dy; best = i }
                }
                // Touching away from the handles finishes the edit.
                if (best < 0) { finishShapeEdit(); return true }
                editNode = best
                editStart = nodes.copyOf()
                editDownX = viewport.documentX(px, py); editDownY = viewport.documentY(px, py)
            }
            MotionEvent.ACTION_MOVE -> {
                val start = editStart ?: return true
                if (editNode < 0) return true
                val i = event.findPointerIndex(event.getPointerId(0))
                val x = viewport.documentX(event.getX(i), event.getY(i)) - editDownX + start[2 * editNode]
                val y = viewport.documentY(event.getX(i), event.getY(i)) - editDownY + start[2 * editNode + 1]
                editNodes = moveShapeNode(editKind, start, editNode, x.coerceIn(0f, docWidth), y.coerceIn(0f, docHeight))
                applyEditNodes()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { editNode = -1; editStart = null; invalidate() }
        }
        return true
    }

    private fun drawShapeNodes(canvas: Canvas) {
        val nodes = editNodes ?: return
        handlePaint.style = Paint.Style.FILL
        for (i in 0 until nodes.size / 2) {
            val x = viewport.screenX(nodes[2 * i], nodes[2 * i + 1]); val y = viewport.screenY(nodes[2 * i], nodes[2 * i + 1])
            handlePaint.color = handleBlue
            canvas.drawCircle(x, y, 9f * density, handlePaint)
            handlePaint.color = if (i == editNode) 0xffbdd6ff.toInt() else Color.WHITE
            canvas.drawCircle(x, y, 6.5f * density, handlePaint)
        }
    }

    /** A finger held down beside the pen: perfect shape and 15° steps. */
    private var perfectFinger = -1
    private var shapeHoldX = 0f
    private var shapeHoldY = 0f
    private val quickShapeHold = Runnable { snapQuickShape() }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xcc3d9bff.toInt()
    }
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
    /**
     * A selection kept while drawing: brush, eraser, smudge, fills and adjustments only change what is
     * inside it. Set when the artist leaves selection mode for a painting tool; Selection opens it again.
     */
    var activeClip: SelectionMove? = null
        private set
    private val clipNow get() = activeClip?.takeIf { docWidth >= 1f && it.valid(docWidth.toInt(), docHeight.toInt()) }
    private val livePath = Path()
    private var livePathFor: SelectionMove? = null
    private var livePathScale = 0f
    private var smudgeCover: ClipCoverage? = null
    private var smudgeCoverFor: SelectionMove? = null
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
    /** A selection that is drawn but not moved can stay on as the area painting tools work inside. */
    val canKeepSelection get() = selecting && selectionPointer == -1 && !drawingMarquee && selection?.moved != true

    /** Leave selection mode and keep the selection (if any) as the painting area. */
    fun keepSelectionAsClip(): Boolean {
        if (!canKeepSelection) return false
        val kept = selection
        activeClip = kept
        cancelSelection()
        if (kept != null) contentDescription = "Drawing canvas · painting inside the selection"
        invalidate()
        return true
    }

    /** Clear the painting area: the whole layer can be painted again. */
    fun clearClip() {
        if (activeClip == null) return
        activeClip = null
        contentDescription = "Drawing canvas"
        selectionChanged()
        invalidate()
    }
    private var firstFinger = -1
    private var secondFinger = -1
    private var previousX = 0f
    private var previousY = 0f
    private var previousSpan = 0f
    private var previousAngle = 0f
    private var rotating = false
    private var docWidth = 0f
    val documentWidth get() = docWidth
    val documentHeight get() = docHeight
    private var docHeight = 0f
    private val scale get() = viewport.scale
    private var backingScale = 1f
    private val workScale get() = backingScale
    private var active = -1
    private var stylus = false
    private var pending: ArrayList<Dot>? = null
    // Pen latency: prediction draws a short segment ahead of the pen; stats measure event → draw.
    var penPrediction = true
    /** StreamLine strength 0..100 for brush, eraser and mask strokes. */
    var streamline = 0
    private val stabilizer = Stabilizer()
    private val predictor = PenPredictor()
    private val predicted = FloatArray(2)
    private var lastPenEventMs = 0L
    val penLatency = PenLatencyStats()
    private val predictionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var fingerStartPending = false
    private var startX = 0f
    private var startY = 0f
    private var startPressure = 0f
    private var strokeBudget = 0
    private var lastReported = -1
    private var nextReport = 0L
    private val density = resources.displayMetrics.density
    private val taps = FingerTaps(12f * density)
    var tapFeedback: (CanvasTap) -> Unit = {}
    /** A chord of 3+ fingers did nothing: why (fingers moved, landed apart, system gesture…). */
    var tapMissed: (String) -> Unit = {}
    /** Four-finger tap. */
    var toggleFullScreen: () -> Unit = {}
    var locked = false
    var historyChanged: () -> Unit = {}
    var bakeFinished: (layerName: String) -> Unit = {}

    // Background baking: long stroke histories become layer pixels, so the stroke limits stop mattering.
    private val bakeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() },
            "creatiq-bake")
    }
    private var bakeCancel: java.util.concurrent.atomic.AtomicBoolean? = null
    private var bakeBlocked = false
    var bakesDone = 0
        private set
    val baking get() = bakeCancel != null
    /** Benchmarks pause baking so background work does not skew their timings. */
    var bakingPaused = false
        set(value) {
            field = value
            if (value) cancelBake() else scheduleBake()
        }

    private fun afterHistoryChange() {
        historyChanged()
        scheduleBake()
    }

    private fun cancelBake() {
        bakeCancel?.set(true)
        bakeCancel = null
    }

    private fun scheduleBake() {
        if (bakeCancel != null || bakeBlocked || bakingPaused || docWidth == 0f) return
        val state = history.state
        val imageBytes = state.layers.sumOf { it.image?.bytes ?: 0L }
        val index = bakeCandidate(state, docWidth, docHeight, imageBytes) ?: return scheduleRetile()
        val source = state.layers[index]
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        bakeCancel = cancel
        bakeExecutor.execute {
            val image = try {
                bakeLayerPixels(source, w, h, cancel::get)
            } catch (_: CancellationException) { null } catch (_: OutOfMemoryError) { null } catch (_: RuntimeException) { null }
            post { finishBake(cancel, source, image) }
        }
    }

    /**
     * Older single-PNG pictures (imports, earlier versions) are re-stored as tiles in the background,
     * one at a time, so undo, saving and exports get the tile savings. Same pixels; no undo step.
     */
    private fun scheduleRetile() {
        val state = history.state
        val old = state.layers.firstNotNullOfOrNull { l -> l.image?.takeIf { !it.tiled } } ?: return
        if (old.width.toFloat() != docWidth || old.height.toFloat() != docHeight) return
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        bakeCancel = cancel
        bakeExecutor.execute {
            val tiled = try {
                val bitmap = old.decode(1)
                bitmap?.let {
                    try {
                        val w = it.width
                        val h = it.height
                        val px = IntArray(w * h)
                        it.getPixels(px, 0, w, 0, 0, w, h)
                        if (cancel.get()) null else LayerImage.fromPixels(px, w, h)
                    } finally { it.recycle() }
                }
            } catch (_: OutOfMemoryError) { null } catch (_: RuntimeException) { null }
            post {
                if (cancel.get() || bakeCancel !== cancel) return@post
                bakeCancel = null
                if (tiled == null || tiled.width != old.width || tiled.height != old.height) { bakeBlocked = true; return@post }
                val before = history.state.layers.map { it.strokes to it.image }
                history.replaceImageEverywhere(old, tiled)
                for ((strokes, image) in before) if (image === old) layerRasters.rekey(strokes, old, strokes, tiled)
                if (currentImage === old) currentImage = tiled
                rendered = ClipBands.from(history.state)
                historyChanged()
                scheduleBake()
            }
        }
    }

    private fun finishBake(cancel: java.util.concurrent.atomic.AtomicBoolean, source: SketchLayer, image: LayerImage?) {
        if (cancel.get() || bakeCancel !== cancel) return
        bakeCancel = null
        if (image == null) {
            bakeBlocked = true // Do not retry in a loop; a new document resets this.
            return
        }
        val state = history.state
        val index = state.layers.indexOfFirst { startsWithBaked(it, source) }
        if (index < 0) { scheduleBake(); return }
        val old = state.layers[index]
        val others = state.layers.sumOf { if (it === old) 0L else it.image?.bytes ?: 0L }
        if (others + image.bytes > MAX_IMAGE_BYTES) { bakeBlocked = true; return }
        val baked = old.copy(image = image, strokes = old.strokes.subList(source.strokes.size, old.strokes.size).toList())
        history.replaceEquivalent(index, baked)
        if (index == state.active && currentStrokes === old.strokes && currentImage === old.image) {
            // The live bitmap already shows these pixels.
            currentStrokes = baked.strokes
            currentImage = baked.image
        } else {
            layerRasters.rekey(old.strokes, old.image, baked.strokes, baked.image)
        }
        rendered = ClipBands.from(history.state)
        bakesDone++
        historyChanged()
        bakeFinished(baked.name)
        scheduleBake()
    }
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
            belowStack = null
            layerStack = null
            layerRasters.clear()
            current = Buffer(w, h)
            // Every painted layer needs one raster of this size on screen: the budget sets the layer limit.
            history.layerLimit = (layerRasters.capacity / (w.toLong() * h * 4)).toInt()
                .coerceIn(MIN_LAYER_LIMIT, MAX_LAYERS)
            baseLayerLimit = history.layerLimit
            currentStrokes = null
            currentImage = null
            currentMask = null
            maskSnapshot = null
            high = null
            aboveStack = null
            rendered = null
            clipUnderlay = null
            clipOverlay = null
            liveStroke = null
        }
        documentBounds.set(0f, 0f, docWidth, docHeight)
        workBounds.set(0f, 0f, docWidth * backingScale, docHeight * backingScale)
        displayBounds.set(0f, 0f, w / backingScale, h / backingScale)
    }

    // Coming back from the background, redraw at once: this re-records any GPU chunk Android emptied
    // instead of showing an incomplete canvas until the next change.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) invalidate()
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
        val active = history.state.layer
        val alpha = if (active.shown) layerAlpha(layerOpacityDraft ?: active.opacity) else 0
        val stack = layerStack
        if (stack != null) {
            drawLayerStack(canvas, stack, alpha)
            drawDropPreview(canvas)
            drawAdjustFocus(canvas)
            drawCloneMarks(canvas)
            drawMarquee(canvas)
            drawTextDraft(canvas)
            drawSymmetryGuide(canvas)
            canvas.restore()
            drawTransformHandles(canvas)
            drawPickerRing(canvas)
            drawDropChrome(canvas)
            return
        }
        belowStack?.let { drawStack(canvas, it) } ?: low?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
        val plan = rendered
        if (plan?.grouped != true) {
            drawCurrent(canvas, alpha, clipped = false)
        } else {
            val baseAlpha = when {
                !plan.base.shown -> 0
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
        aboveStack?.let { drawStack(canvas, it) } ?: high?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
        drawDropPreview(canvas)
        drawAdjustFocus(canvas)
        drawCloneMarks(canvas)
        drawMarquee(canvas)
        drawTextDraft(canvas)
        drawSymmetryGuide(canvas)
        canvas.restore()
        drawTransformHandles(canvas)
        drawPickerRing(canvas)
        drawDropChrome(canvas)
    }

    /**
     * The artwork alone (paper and layers, no tools, selection or guides) fitted into a [w] × [h] frame,
     * for the timelapse. Layers are drawn from their GPU rasters one by one: the screen's chunk nodes
     * belong to the screen's renderer and are not shared with the video's.
     */
    fun drawArtworkFrame(canvas: Canvas, w: Int, h: Int) {
        canvas.drawColor(0xff000000.toInt())
        if (docWidth == 0f) return
        val k = minOf(w / docWidth, h / docHeight)
        canvas.translate((w - docWidth * k) / 2f, (h - docHeight * k) / 2f)
        canvas.scale(k, k)
        canvas.clipRect(documentBounds)
        canvas.drawRect(documentBounds, paper)
        val active = history.state.layer
        val alpha = if (active.shown) layerAlpha(active.opacity) else 0
        val stack = layerStack
        if (stack != null) { drawGroups(canvas, stack, alpha); return }
        belowStack?.let { drawStack(canvas, it) } ?: low?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
        val plan = rendered
        if (plan?.grouped != true) drawCurrent(canvas, alpha, clipped = false)
        else {
            val baseAlpha = when {
                !plan.base.shown -> 0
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
        aboveStack?.let { drawStack(canvas, it) } ?: high?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, filtered) }
    }

    // ---- ColorDrop: drag the color onto the canvas to fill; hold and slide sideways for the threshold. ----
    private class DropSession(val index: Int, val source: SketchLayer, val color: Int, val alphaLock: Boolean,
                              val w: Int, val h: Int, val seedX: Int, val seedY: Int) {
        @Volatile var cancelled = false
        /** The kept selection the fill stays inside (soft-edged when feathered). */
        var clip: SelectionMove? = null
        var pixels: IntArray? = null
        var cost: ByteArray? = null
        var preview: Bitmap? = null
        var ready = false
        var commitWhenReady = false
        var prepareMs = 0L
        var renderMs = 0L
        var reused = false
        var usedReference = false
        var rasterW = 0
        var rasterH = 0
        var map: DropCosts? = null
        /** Highest level the map is final for; a commit above it waits for the rest. */
        @Volatile var readyLevel = -1
        @Volatile var commitRequested = false
    }

    /** The active layer's pixels left by the last fill, so Continue filling skips rendering the layer. */
    private class FillPixels(val strokes: List<Stroke>, val image: LayerImage, val pixels: IntArray)
    private var fillPixels: FillPixels? = null
    /** The reference layer's pixels, kept while filling (it is read, never changed). */
    private class RefPixels(val strokes: List<Stroke>, val image: LayerImage?, val pixels: IntArray)
    private var refPixels: RefPixels? = null

    private fun renderLayerPixels(layer: SketchLayer, w: Int, h: Int, cancelled: () -> Boolean): IntArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawVectorLayer(Canvas(bitmap), layer.copy(mask = null), StrokeInk(), 1f, 0f, 0f,
            isolated = bitmap, documentWidth = w, documentHeight = h, shouldCancel = cancelled)
        return IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h); bitmap.recycle() }
    }

    fun toggleReference() = change { history.toggleReference() }

    /** Threshold in percent; the activity loads and saves it. */
    var fillThreshold = 40
    var fillThresholdChanged: (Int) -> Unit = {}
    var fillModeChanged: (Boolean) -> Unit = {}
    var fillStatus: (String) -> Unit = {}
    var fillMode = false
        private set
    private var drop: DropSession? = null
    private var dropAdjusting = false
    private var dropBusy = false
    private var dropBakeWasPaused = false
    private var colorDragging = false
    private var dragColor = 0
    private var dropX = 0f
    private var dropY = 0f
    private var dropHoldX = 0f
    private var dropHoldY = 0f
    private var dropTapDown = false
    private var adjustStartX = 0f
    private var adjustStartPercent = 0
    private val dropHold = Runnable { beginDropAdjust() }
    private val fillExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val dropPaint = Paint()
    private val dropChromePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dropTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun viewPoint(rawX: Float, rawY: Float): Pair<Float, Float> {
        val at = IntArray(2)
        getLocationOnScreen(at)
        return (rawX - at[0]) to (rawY - at[1])
    }

    private fun dropAllowed() = docWidth > 0f && !locked && !loadingLayers && maskShade == null && !selecting && !dropBusy

    /** The toolbar color was dragged out. Returns false when a fill cannot start now. */
    fun colorDragStart(rawX: Float, rawY: Float, color: Int): Boolean {
        if (!dropAllowed() || drop != null) return false
        finishStroke()
        cancelHold()
        colorDragging = true
        dragColor = color
        val (x, y) = viewPoint(rawX, rawY)
        dropX = x; dropY = y
        scheduleDropHold(x, y)
        invalidate()
        return true
    }

    fun colorDragMove(rawX: Float, rawY: Float) {
        if (!colorDragging) return
        val (x, y) = viewPoint(rawX, rawY)
        trackDropPointer(x, y)
    }

    fun colorDragEnd(rawX: Float, rawY: Float, cancel: Boolean) {
        if (!colorDragging) return
        colorDragging = false
        removeCallbacks(dropHold)
        val (x, y) = viewPoint(rawX, rawY)
        when {
            cancel -> cancelDrop()
            dropAdjusting -> commitDrop()
            drop == null -> startDrop(x, y, commit = true)
        }
        invalidate()
    }

    fun exitFillMode() {
        if (!fillMode) return
        fillMode = false
        if (!dropBusy) { fillPixels = null; refPixels = null }
        removeCallbacks(dropHold)
        if (!dropBusy) cancelDrop()
        fillModeChanged(false)
        invalidate()
    }

    private fun scheduleDropHold(x: Float, y: Float) {
        dropHoldX = x; dropHoldY = y
        removeCallbacks(dropHold)
        postDelayed(dropHold, HOLD_TO_PICK_MS)
    }

    private fun trackDropPointer(x: Float, y: Float) {
        dropX = x; dropY = y
        if (dropAdjusting) adjustDrop(x)
        else if (hypot(x - dropHoldX, y - dropHoldY) > 10f * density) {
            if (colorDragging) scheduleDropHold(x, y)
            else { dropTapDown = false; removeCallbacks(dropHold) }
        }
        invalidate()
    }

    private fun beginDropAdjust() {
        if (drop != null || !dropAllowed()) return
        if (!startDrop(dropHoldX, dropHoldY, commit = false)) return
        dropAdjusting = true
        adjustStartX = dropX
        adjustStartPercent = fillThreshold
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun adjustDrop(x: Float) {
        val span = (width * 0.5f).coerceAtLeast(1f)
        val next = (adjustStartPercent + (x - adjustStartX) / span * 100f).roundToInt().coerceIn(0, 100)
        if (next != fillThreshold) {
            fillThreshold = next
            invalidate()
        }
    }

    /** Begin a fill at a view point: render the layer and build its threshold map in the background. */
    private fun startDrop(x: Float, y: Float, commit: Boolean): Boolean {
        if (!dropAllowed() || drop != null) return false
        val dx = viewport.documentX(x, y)
        val dy = viewport.documentY(x, y)
        if (dx < 0f || dy < 0f || dx >= docWidth || dy >= docHeight) return false
        finishStroke()
        val state = history.state
        val layer = state.layer
        if (!layer.shown) { fillStatus("ColorDrop: the layer is hidden"); return false }
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val session = DropSession(state.active, layer, if (colorDragging) dragColor else color or 0xff000000.toInt(),
            layer.alphaLock, w, h, dx.toInt().coerceIn(0, w - 1), dy.toInt().coerceIn(0, h - 1))
        session.commitWhenReady = commit
        current?.bitmap?.let { session.rasterW = it.width; session.rasterH = it.height }
        val cached = fillPixels?.takeIf { it.strokes === layer.strokes && it.image === layer.image && it.pixels.size == w * h }
        fillPixels = null
        val maxLevel = if (commit) dropLevel(fillThreshold) else 254
        val refLayer = state.layers.firstOrNull { it.reference }?.takeIf { it !== layer }
        val refCached = refPixels?.takeIf { refLayer != null && it.strokes === refLayer.strokes &&
            it.image === refLayer.image && it.pixels.size == w * h }
        session.usedReference = refLayer != null
        val dropClip = clipNow
        session.clip = dropClip
        drop = session
        dropBakeWasPaused = bakingPaused
        bakingPaused = true
        fillExecutor.execute {
            val started = SystemClock.uptimeMillis()
            try {
                val pixels = if (cached != null) {
                    session.reused = true
                    cached.pixels
                } else renderLayerPixels(session.source, w, h) { session.cancelled }
                session.pixels = pixels
                // With a reference layer, the edges come from its lines; the color still goes on this layer.
                val edges = when {
                    refLayer == null -> pixels
                    refCached != null -> refCached.pixels
                    else -> renderLayerPixels(refLayer, w, h) { session.cancelled }.also {
                        post { refPixels = RefPixels(refLayer.strokes, refLayer.image, it) }
                    }
                }
                session.renderMs = SystemClock.uptimeMillis() - started
                if (session.cancelled) return@execute
                val map = DropCosts(edges, w, h, session.seedX, session.seedY)
                dropClip?.let { blockOutside(map.cost, it, w, h) }
                session.map = map
                session.cost = map.cost
                // First only what the current threshold fills, so the preview shows quickly.
                val first = if (commit) maxLevel else dropLevel(fillThreshold)
                if (!map.runTo(first) { session.cancelled }) return@execute
                session.readyLevel = map.doneLevel
                session.prepareMs = SystemClock.uptimeMillis() - started
                publishDropPreview(session, map)
                if (commit) { map.finish(); return@execute }
                // Then the rest, for sliding the threshold up; a commit stops it once it has what it needs.
                map.runTo(254) { session.cancelled || (session.commitRequested && map.doneLevel >= dropLevel(fillThreshold)) }
                map.finish()
                if (session.cancelled) return@execute
                session.readyLevel = map.doneLevel
                publishDropPreview(session, map)
            } catch (_: OutOfMemoryError) {
                post {
                    if (drop === session) {
                        cancelDrop()
                        fillStatus("ColorDrop: not enough memory for this canvas")
                    }
                }
            }
        }
        invalidate()
        return true
    }

    /** Hand a preview of the map (exact up to its ready level) to the UI thread. */
    private fun publishDropPreview(session: DropSession, map: DropCosts) {
        val preview = dropPreviewBitmap(map.cost, session.w, session.h)
        val level = map.doneLevel
        post {
            if (drop !== session) { preview.recycle(); return@post }
            session.preview?.recycle()
            session.preview = preview
            session.readyLevel = level
            session.ready = true
            if (session.commitWhenReady && level >= dropLevel(fillThreshold)) commitDrop() else invalidate()
        }
    }

    private fun commitDrop() {
        val session = drop ?: return
        dropAdjusting = false
        session.commitRequested = true
        if (!session.ready || session.readyLevel < dropLevel(fillThreshold)) {
            session.commitWhenReady = true
            invalidate()
            return
        }
        val pixels = session.pixels ?: return cancelDrop()
        val cost = session.cost ?: return cancelDrop()
        val percent = fillThreshold
        fillThresholdChanged(percent)
        dropBusy = true
        fillExecutor.execute {
            val started = SystemClock.uptimeMillis()
            var pngMs = 0L
            var raster: Bitmap? = null
            val image = try {
                val soft = session.clip?.takeIf { it.feather > 0f }
                val before = if (soft != null) pixels.copyOf() else null
                applyColorDrop(pixels, cost, session.w, session.h, dropLevel(percent), session.color, session.alphaLock)
                if (soft != null && before != null) restoreOutside(pixels, session.w, before, 0, 0, session.w, session.h, soft)
                val pngStart = SystemClock.uptimeMillis()
                val tiled = LayerImage.fromPixels(pixels, session.w, session.h, session.source.image)
                pngMs = SystemClock.uptimeMillis() - pngStart
                // The layer raster at display size, so the canvas does not decode the new PNG again.
                if (session.rasterW > 0) raster = try {
                    val full = Bitmap.createBitmap(pixels, session.w, session.h, Bitmap.Config.ARGB_8888)
                    if (full.width == session.rasterW && full.height == session.rasterH) full
                    else Bitmap.createScaledBitmap(full, session.rasterW, session.rasterH, true).also { full.recycle() }
                } catch (_: OutOfMemoryError) { null }
                tiled
            } catch (_: OutOfMemoryError) { null }
            val applyMs = SystemClock.uptimeMillis() - started
            post {
                dropBusy = false
                val stillSame = drop === session && history.state.layers.getOrNull(session.index) === session.source
                if (image != null && stillSame) {
                    val strokes = emptyList<Stroke>()
                    change {
                        history.fillLayer(session.index, image, strokes).also { done ->
                            if (done) raster?.let { seedFillRaster(strokes, image, it) }
                        }
                    }
                    fillPixels = FillPixels(strokes, image, pixels)
                    fillStatus((if (session.usedReference) "ColorDrop (reference) " else "ColorDrop ") +
                        "$percent% · prepare ${session.prepareMs} ms" +
                        (if (session.reused) " (layer reused)" else " (layer ${session.renderMs} ms)") +
                        " · fill $applyMs ms (png $pngMs ms)")
                    if (!fillMode) { fillMode = true; fillModeChanged(true) }
                } else if (image == null) fillStatus("ColorDrop: could not fill (memory)")
                raster?.recycle()
                session.pixels = null
                if (drop === session) cancelDrop()
            }
        }
        invalidate()
    }

    private fun seedFillRaster(strokes: List<Stroke>, image: LayerImage, bitmap: Bitmap) {
        if (layerStack == null || layerRastersDisabled) return
        try {
            val copy = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
            layerRasters.put(strokes, image, copy, rasterBytes(copy))
            recropLater(strokes, image, copy)
        } catch (_: OutOfMemoryError) {
        }
    }

    private fun cancelDrop() {
        val session = drop ?: return
        session.cancelled = true
        // An unused drop leaves the layer unchanged, so its pixels stay good for the next one.
        val pixels = session.pixels
        val layer = history.state.layers.getOrNull(session.index)
        if (pixels != null && session.reused && !dropBusy && layer === session.source && layer.image != null)
            fillPixels = FillPixels(layer.strokes, layer.image, pixels)
        drop = null
        dropAdjusting = false
        session.preview?.recycle()
        session.preview = null
        session.pixels = null
        session.cost = null
        bakingPaused = dropBakeWasPaused
        invalidate()
    }

    /** Touches while "Continue filling" is on. Returns null to let the normal handler run (two-finger pan). */
    private fun fillTouch(event: MotionEvent): Boolean? {
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (drop != null || dropBusy || !dropAllowed()) return true
                dropTapDown = true
                dropX = event.getX(index); dropY = event.getY(index)
                scheduleDropHold(dropX, dropY)
            }
            MotionEvent.ACTION_MOVE -> if (dropTapDown || dropAdjusting) trackDropPointer(event.getX(0), event.getY(0))
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(dropHold)
                dropTapDown = false
                if (dropAdjusting) cancelDrop()
                return null
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(dropHold)
                if (dropAdjusting) commitDrop()
                else if (dropTapDown) startDrop(event.getX(index), event.getY(index), commit = true)
                dropTapDown = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(dropHold)
                dropTapDown = false
                if (dropAdjusting) cancelDrop()
            }
        }
        return true
    }

    /** The fill area preview: the threshold map compared with the threshold by a color matrix on the GPU. */
    private fun drawDropPreview(canvas: Canvas) {
        val session = drop ?: return
        val preview = session.preview ?: return
        if (!session.ready) return
        val t = dropLevel(fillThreshold).toFloat()
        val c = session.color
        dropPaint.color = 0xff000000.toInt()
        dropPaint.colorFilter = ColorMatrixColorFilter(floatArrayOf(
            0f, 0f, 0f, 0f, ((c shr 16) and 255).toFloat(),
            0f, 0f, 0f, 0f, ((c shr 8) and 255).toFloat(),
            0f, 0f, 0f, 0f, (c and 255).toFloat(),
            0f, 0f, 0f, -255f, 255f * (t + 1f)
        ))
        canvas.drawBitmap(preview, null, documentBounds, dropPaint)
    }

    /** The dragged color dot and the threshold bar across the top. */
    private fun drawDropChrome(canvas: Canvas) {
        if (colorDragging && !dropAdjusting) {
            dropChromePaint.style = Paint.Style.FILL
            dropChromePaint.color = dragColor or 0xff000000.toInt()
            canvas.drawCircle(dropX, dropY - 36f * density, 16f * density, dropChromePaint)
            dropChromePaint.style = Paint.Style.STROKE
            dropChromePaint.strokeWidth = 2.5f * density
            dropChromePaint.color = 0xffffffff.toInt()
            canvas.drawCircle(dropX, dropY - 36f * density, 16f * density, dropChromePaint)
        }
        val session = drop ?: return
        if (!dropAdjusting && session.ready && !dropBusy) return
        dropChromePaint.style = Paint.Style.FILL
        dropChromePaint.color = 0x66000000
        val barTop = 6f * density
        val barH = 4f * density
        canvas.drawRect(0f, barTop, width.toFloat(), barTop + barH, dropChromePaint)
        dropChromePaint.color = 0xff2f80ff.toInt()
        canvas.drawRect(0f, barTop, width * fillThreshold / 100f, barTop + barH, dropChromePaint)
        dropTextPaint.textSize = 14f * density
        dropTextPaint.color = 0xffffffff.toInt()
        dropTextPaint.setShadowLayer(3f * density, 0f, 0f, 0xff000000.toInt())
        val label = when {
            dropBusy -> "Filling…"
            !session.ready -> "ColorDrop ${fillThreshold}% · preparing…"
            else -> "ColorDrop ${fillThreshold}%"
        }
        canvas.drawText(label, width / 2f, barTop + barH + 20f * density, dropTextPaint)
    }

    // ---- Eyedropper: touch and hold (or hold the S Pen button) to pick the color under the pen. ----
    var colorPicked: (argb: Int) -> Unit = {}
    /** The eyedropper button was tapped: the next touch on the canvas picks a color. */
    var pickArmed = false
        set(value) { if (field != value) { field = value; pickArmedChanged(value) } }
    var pickArmedChanged: (Boolean) -> Unit = {}
    private var picking = false
    private var pickX = 0f
    private var pickY = 0f
    private var pickColor = 0
    private var pickReady = false
    private var pickInFlight = false
    private var pickAgain = false
    private val pickPixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private var holdX = 0f
    private var holdY = 0f
    private val holdToPick = Runnable { startPicking() }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringOval = RectF()

    private var holdLastX = 0f
    private var holdLastY = 0f
    private var holdTravel = 0f

    private fun scheduleHold(x: Float, y: Float) {
        holdX = x
        holdY = y
        holdLastX = x
        holdLastY = y
        holdTravel = 0f
        removeCallbacks(holdToPick)
        postDelayed(holdToPick, EYEDROPPER_HOLD_MS)
    }

    private fun cancelHold() = removeCallbacks(holdToPick)

    private fun startPicking() {
        if (picking || maskShade != null || selecting) return
        // The hold started a stroke; take it back before picking.
        if (pending != null) cancelPending()
        picking = true
        pickReady = false
        pickX = holdX
        pickY = holdY
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        samplePick()
        invalidate()
    }

    /** Copy the one screen pixel under the pen: exactly the color the artist sees. */
    private fun samplePick() {
        if (pickInFlight) { pickAgain = true; return }
        val window = (context as? android.app.Activity)?.window ?: return
        val where = IntArray(2)
        getLocationInWindow(where)
        val x = (where[0] + pickX).toInt()
        val y = (where[1] + pickY).toInt()
        if (x < 0 || y < 0) return
        pickInFlight = true
        try {
            android.view.PixelCopy.request(window, android.graphics.Rect(x, y, x + 1, y + 1), pickPixel, { result ->
                pickInFlight = false
                if (result == android.view.PixelCopy.SUCCESS && picking) {
                    pickColor = pickPixel.getPixel(0, 0) or 0xff000000.toInt()
                    pickReady = true
                    invalidate()
                }
                if (pickAgain) { pickAgain = false; if (picking) samplePick() }
            }, handler ?: android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            pickInFlight = false
        }
    }

    private fun movePick(x: Float, y: Float) {
        pickX = x
        pickY = y
        samplePick()
        invalidate()
    }

    private fun endPicking(commit: Boolean) {
        if (!picking) return
        picking = false
        if (commit && pickReady) colorPicked(pickColor)
        invalidate()
    }

    /** A ring around the pen: the picked color on top, the current color below, open in the middle. */
    private fun drawPickerRing(canvas: Canvas) {
        if (!picking) return
        val outer = 58f * density
        val inner = 30f * density
        val mid = (outer + inner) / 2f
        ringOval.set(pickX - mid, pickY - mid, pickX + mid, pickY + mid)
        ringPaint.strokeWidth = outer - inner
        ringPaint.color = if (pickReady) pickColor else color or 0xff000000.toInt()
        canvas.drawArc(ringOval, 180f, 180f, false, ringPaint)
        ringPaint.color = color or 0xff000000.toInt()
        canvas.drawArc(ringOval, 0f, 180f, false, ringPaint)
        ringPaint.strokeWidth = 1.5f * density
        ringPaint.color = 0x99000000.toInt()
        canvas.drawCircle(pickX, pickY, outer, ringPaint)
        canvas.drawCircle(pickX, pickY, inner, ringPaint)
        ringPaint.color = 0xccffffff.toInt()
        canvas.drawCircle(pickX, pickY, outer + 1.5f * density, ringPaint)
    }

    // GPU composite cache (Android 10+): runs of Normal-blend groups are cut into small chunks, and each
    // chunk is a RenderNode with its own GPU layer. A chunk is merged once and reused while its layers are
    // unchanged, so a change re-merges one or two chunks, and each frame draws a few cached textures plus
    // the live active group and any non-Normal groups (which must blend with what is beneath them).
    private var compositePlan: List<StackGroup>? = null
    private var compositeKey: Any? = null
    private var compositeItems: List<Any> = emptyList() // RenderNode or StackGroup drawn live
    private var chunkNodes = HashMap<List<Any?>, Any>() // chunk key -> RenderNode
    var compositeRebuilds = 0
        private set
    private var compositeRestores = 0

    private fun drawLayerStack(canvas: Canvas, stack: List<StackGroup>, activeAlpha: Int) {
        if (!canvas.isHardwareAccelerated) return // Layer rasters live on the GPU; nothing draws this view in software.
        if (Build.VERSION.SDK_INT >= 29) {
            drawComposite(canvas, stack, activeAlpha)
            return
        }
        drawGroups(canvas, stack, activeAlpha)
    }

    @android.annotation.TargetApi(29)
    private fun drawComposite(canvas: Canvas, stack: List<StackGroup>, activeAlpha: Int) {
        val base = current ?: return drawGroups(canvas, stack, activeAlpha)
        // When the app goes to the background, Android frees GPU resources and can empty these nodes.
        // An emptied chunk would draw nothing, so it is recorded again.
        val emptied = compositeItems.any { it is android.graphics.RenderNode && !it.hasDisplayList() }
        if (emptied) compositeRestores++
        if (emptied || compositePlan !== stack || compositeKey !== base) {
            buildComposite(stack, base.bitmap.width, base.bitmap.height)
            compositePlan = stack
            compositeKey = base
        }
        val unscale = 1f / backingScale
        if (navigation) {
            // While two fingers move the canvas nothing in it changes: the whole stack (paper, every
            // chunk, the active layer and blend-mode layers) is flattened once into one GPU texture,
            // and each frame draws that single picture. The tablet spent ~10 ms of GPU per frame
            // drawing 49 layers one by one, more than a 120 Hz frame allows.
            val w = base.bitmap.width
            val h = base.bitmap.height
            var nav = navigationNode as android.graphics.RenderNode?
            if (nav == null || !nav.hasDisplayList() || navigationItems !== compositeItems || navigationAlpha != activeAlpha ||
                nav.width != w || nav.height != h) {
                if (nav == null) nav = android.graphics.RenderNode("creatiq-navigation").also { navigationNode = it }
                nav.setPosition(0, 0, w, h)
                nav.setUseCompositingLayer(true, null)
                val c = nav.beginRecording(w, h)
                try {
                    c.scale(backingScale, backingScale)
                    c.drawRect(documentBounds, paper)
                    drawItems(c, activeAlpha, unscale)
                } finally {
                    nav.endRecording()
                }
                navigationItems = compositeItems
                navigationAlpha = activeAlpha
            }
            val save = canvas.save()
            canvas.scale(unscale, unscale)
            canvas.drawRenderNode(nav)
            canvas.restoreToCount(save)
            return
        }
        (navigationNode as android.graphics.RenderNode?)?.let { if (it.hasDisplayList()) it.discardDisplayList() }
        navigationItems = null
        drawItems(canvas, activeAlpha, unscale)
    }

    private var navigationNode: Any? = null // RenderNode (API 29+)
    private var navigationItems: List<Any>? = null
    private var navigationAlpha = -1

    @android.annotation.TargetApi(29)
    private fun drawItems(canvas: Canvas, activeAlpha: Int, unscale: Float) {
        for (item in compositeItems) {
            if (item is StackGroup) drawGroups(canvas, listOf(item), activeAlpha)
            else {
                val save = canvas.save()
                canvas.scale(unscale, unscale)
                canvas.drawRenderNode(item as android.graphics.RenderNode)
                canvas.restoreToCount(save)
            }
        }
    }

    /** Everything that decides how a group looks; bitmaps compare by identity. */
    private fun groupKey(g: StackGroup): List<Any?> = buildList {
        add(g.baseAlpha); add(g.blend); add(g.activeIsBase); add(g.baseRaster); add(g.baseMask)
        for (m in g.members) { add(m.raster); add(m.mask); add(m.alpha); add(m.clipped); add(m.blend); add(m.active) }
        g.inner?.let { add("folder"); for (inner in it) addAll(groupKey(inner)); add("end") }
    }

    @android.annotation.TargetApi(29)
    private fun buildComposite(stack: List<StackGroup>, w: Int, h: Int) {
        val activeIndex = stack.indexOfFirst { it.hasActive }
        val items = ArrayList<Any>()
        val keep = HashMap<List<Any?>, Any>()
        fun node(chunk: List<StackGroup>): Any {
            val key = chunk.flatMap(::groupKey)
            val node = keep[key]
                ?: chunkNodes[key]?.takeIf { (it as android.graphics.RenderNode).hasDisplayList() }
                ?: android.graphics.RenderNode("creatiq-chunk").apply {
                compositeRebuilds++
                setPosition(0, 0, w, h)
                setUseCompositingLayer(true, null)
                val c = beginRecording(w, h)
                try {
                    c.scale(backingScale, backingScale)
                    drawGroups(c, chunk, 0)
                } finally {
                    endRecording()
                }
            }
            keep[key] = node
            return node
        }
        // Chunks below the active layer are counted from the bottom and chunks above it from the top,
        // so moving the active layer by one changes only the chunk next to it.
        fun addRun(run: List<StackGroup>, fromTop: Boolean) {
            if (run.isEmpty()) return
            val size = COMPOSITE_CHUNK
            if (!fromTop) run.chunked(size).forEach { items += node(it) }
            else {
                val first = run.size % size
                if (first > 0) items += node(run.subList(0, first))
                run.subList(first, run.size).chunked(size).forEach { items += node(it) }
            }
        }
        val run = ArrayList<StackGroup>()
        for ((i, group) in stack.withIndex()) {
            val above = activeIndex in 0 until i
            if (i == activeIndex || group.blend != LayerBlend.NORMAL) {
                addRun(run.toList(), above)
                run.clear()
                items += group
            } else {
                if (i == activeIndex + 1 && activeIndex >= 0 && run.isNotEmpty()) { addRun(run.toList(), false); run.clear() }
                run += group
            }
        }
        addRun(run, activeIndex >= 0)
        for ((key, old) in chunkNodes) if (key !in keep) (old as android.graphics.RenderNode).discardDisplayList()
        chunkNodes = keep
        compositeItems = items
    }

    private fun drawGroups(canvas: Canvas, stack: List<StackGroup>, activeAlpha: Int) {
        for (group in stack) {
            group.inner?.let { inner ->
                // A folder with its own opacity or blend mode: its layers are merged alone, then applied.
                if (group.baseAlpha <= 0) return@let
                folderPaint.alpha = group.baseAlpha
                folderPaint.applyBlend(group.blend)
                val saved = canvas.saveLayer(documentBounds, folderPaint)
                drawGroups(canvas, inner, activeAlpha)
                canvas.restoreToCount(saved)
            }
            if (group.inner != null) continue
            val groupAlpha = if (group.activeIsBase) activeAlpha else group.baseAlpha
            if (groupAlpha <= 0) continue
            val only = group.members.singleOrNull()
            if (only != null && only.mask == null && group.blend == LayerBlend.NORMAL) {
                if (only.active) drawCurrent(canvas, groupAlpha, clipped = false)
                else only.raster?.let {
                    stackPaint.alpha = groupAlpha
                    drawRaster(canvas, it, stackPaint)
                }
                continue
            }
            // The group is isolated, then blended onto everything below with the base layer's mode.
            stackGroupPaint.alpha = groupAlpha
            stackGroupPaint.applyBlend(group.blend)
            val saved = canvas.saveLayer(documentBounds, stackGroupPaint)
            for (member in group.members) {
                if (member.clipped && member.blend != LayerBlend.NORMAL) {
                    drawBlendedChild(canvas, group, member, activeAlpha)
                    continue
                }
                if (member.active) {
                    drawCurrent(canvas, if (member.clipped) activeAlpha else 255, clipped = member.clipped)
                    continue
                }
                val raster = member.raster ?: continue
                val mask = member.mask
                if (mask == null) {
                    val paint = if (member.clipped) stackClipPaint else stackPaint
                    paint.alpha = member.alpha
                    drawRaster(canvas, raster, paint)
                } else {
                    // Isolate so the mask only removes this layer's pixels.
                    val isolated = if (member.clipped) {
                        stackClipPaint.alpha = member.alpha
                        canvas.saveLayer(documentBounds, stackClipPaint)
                    } else canvas.saveLayer(documentBounds, null)
                    stackPaint.alpha = 255
                    drawRaster(canvas, raster, stackPaint)
                    canvas.drawBitmap(mask, null, displayBounds, maskDisplayPaint)
                    canvas.restoreToCount(isolated)
                }
            }
            canvas.restoreToCount(saved)
        }
    }

    /**
     * A clipped layer with its own blend mode: draw it alone, cut it to the base layer's coverage
     * (base pixels, then the base mask), and blend the result onto the group.
     */
    private val folderPaint = Paint()

    /** Live folder opacity/blend while its popup is open: (folder id, opacity, blend). */
    private var folderDraft: Triple<Int, Int, LayerBlend?>? = null

    fun previewGroupStyle(id: Int, opacity: Int, blend: LayerBlend?) {
        folderDraft = Triple(id, opacity.coerceIn(0, 100), blend)
        rebuild("Folder style preview")
        invalidate()
    }

    fun setGroupStyle(id: Int, opacity: Int, blend: LayerBlend?): Boolean {
        folderDraft = null
        val changed = change { history.setGroupStyle(id, opacity, blend) }
        if (!changed) { rebuild("Folder style"); invalidate() }
        return changed
    }

    private fun drawBlendedChild(canvas: Canvas, group: StackGroup, member: StackMember, activeAlpha: Int) {
        val alpha = if (member.active) activeAlpha else member.alpha
        if (alpha <= 0) return
        blendChildPaint.alpha = alpha
        blendChildPaint.applyBlend(member.blend)
        val saved = canvas.saveLayer(documentBounds, blendChildPaint)
        if (member.active) drawCurrent(canvas, 255, clipped = false)
        else member.raster?.let {
            stackBlendPaint.alpha = 255
            drawRaster(canvas, it, stackBlendPaint)
            member.mask?.let { mask -> canvas.drawBitmap(mask, null, displayBounds, maskDisplayPaint) }
        }
        val base = if (group.activeIsBase) activeStandIn ?: current?.bitmap else group.baseRaster
        if (base != null) drawRasterDstIn(canvas, base, baseClipPaint)
        else canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val baseMask = if (group.activeIsBase) currentMask?.bitmap else group.baseMask
        baseMask?.let { canvas.drawBitmap(it, null, displayBounds, maskDisplayPaint) }
        canvas.restoreToCount(saved)
    }

    private fun renderLayerRaster(a: Any, b: Any?, density: Int, draw: (Buffer) -> Unit): Bitmap? {
        layerRasters.get(a, b)?.let { return it }
        val base = current ?: return null
        return try {
            val buffer = Buffer(base.bitmap.width, base.bitmap.height)
            buffer.bitmap.density = density
            draw(buffer)
            val gpu = if (b === MaskKey) buffer.bitmap.toGpuRaster() else cropRaster(buffer.bitmap)
            layerRasters.put(a, b, gpu, rasterBytes(gpu))
            gpu
        } catch (_: OutOfMemoryError) {
            layerRasters.clear()
            layerRastersDisabled = true
            noteRasterEvent("out of memory (render)")
            null
        }
    }

    private fun maskRaster(mask: List<Stroke>, density: Int): Bitmap? = renderLayerRaster(mask, MaskKey, density) { buffer ->
        buffer.bitmap.eraseColor(Color.BLACK)
        val c = buffer.canvas
        val save = c.save()
        clipWork(c)
        drawVectorLayer(c, SketchLayer(strokes = mask), maskBrush, workScale, 0f, 0f)
        c.restoreToCount(save)
    }

    /** Keep the outgoing active layer's live pixels so it never has to be replayed. */
    private fun seedLayerRaster() {
        if (activeStandIn != null) return // the live bitmap is not filled yet; its GPU copy is cached
        val strokes = currentStrokes ?: return
        val source = current ?: return
        val image = currentImage
        val state = history.state
        if (state.layer.strokes === strokes && state.layer.image === image) return
        if (strokes.isEmpty() && image == null) return
        if (state.layers.none { it.strokes === strokes && it.image === image }) return
        if (layerRasters.get(strokes, image) != null) return
        try {
            // A GPU copy of the live pixels: one upload, no extra CPU memory.
            val copy = source.bitmap.copy(Bitmap.Config.HARDWARE, false)
                ?: source.bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
            layerRasters.put(strokes, image, copy, rasterBytes(copy))
            recropLater(strokes, image, copy)
        } catch (_: OutOfMemoryError) {
            layerRasters.clear()
            layerRastersDisabled = true
            noteRasterEvent("out of memory (seed)")
        }
    }

    /** The layer limit if every layer covered the whole canvas. */
    private var baseLayerLimit = MIN_LAYER_LIMIT

    /**
     * With cropped rasters, layers usually take less than a full canvas each: the limit follows what the
     * painted layers really use (never less than the full-canvas limit, never above MAX_LAYERS).
     */
    private fun updateLayerLimit() {
        val full = (current?.bitmap?.let { it.width.toLong() * it.height * 4 } ?: return).coerceAtLeast(1)
        val painted = history.state.layers.count { it.hasPixels() }
        if (painted < 4 || layerRasters.size < 4) { history.layerLimit = baseLayerLimit; return }
        // Average raster per painted layer, with a margin, and never below an eighth of the canvas.
        val average = maxOf(layerRasters.bytes / layerRasters.size * 5 / 4, full / 8)
        history.layerLimit = (layerRasters.capacity / average).toInt().coerceIn(baseLayerLimit, MAX_LAYERS)
    }

    /** Estimated sizes by stroke list, so the estimate is not redone on every rebuild. */
    private val rasterEstimates = java.util.IdentityHashMap<List<Stroke>, Long>()

    /**
     * How much a layer's raster will take: its real size when it is already made, otherwise the bounding
     * box of its strokes (a whole canvas for pictures, selection moves, or layers covering most of it).
     */
    private fun estimatedRasterBytes(layer: SketchLayer, perRaster: Long): Long {
        layerRasters.peek(layer.strokes, layer.image)?.let { return rasterBytes(it) }
        if (layer.image != null) return perRaster
        rasterEstimates[layer.strokes]?.let { return it }
        if (rasterEstimates.size > 512) rasterEstimates.clear()
        val full = current?.bitmap ?: return perRaster
        val sx = full.width / docWidth.coerceAtLeast(1f)
        val sy = full.height / docHeight.coerceAtLeast(1f)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var estimate: Long? = null
        for (stroke in layer.strokes) {
            if (stroke.selection != null) { estimate = perRaster; break }
            if (stroke.erase) continue
            for (d in stroke.points) {
                if (d.x - d.radius < l) l = d.x - d.radius
                if (d.y - d.radius < t) t = d.y - d.radius
                if (d.x + d.radius > r) r = d.x + d.radius
                if (d.y + d.radius > b) b = d.y + d.radius
            }
        }
        if (estimate == null) estimate = if (r < l) 4L else {
            val w = ((r - l) * sx + 4).coerceIn(1f, full.width.toFloat())
            val h = ((b - t) * sy + 4).coerceIn(1f, full.height.toFloat())
            val bytes = (w * h * 4).toLong()
            if (bytes * 10 > perRaster * 8) perRaster else bytes
        }
        rasterEstimates[layer.strokes] = estimate
        return estimate
    }

    // ---- Cropped rasters: a layer raster holds only its painted area (plus where that sits). ----
    /** Where each cropped raster sits in the full raster, in raster pixels. Rasters not listed are full size. */
    private val rasterCrop: MutableMap<Bitmap, Rect> =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<Bitmap, Rect>()) // Bitmap keys compare by identity
    private val cropDst = RectF()
    var rasterBytesSaved = 0L
        private set

    /**
     * Turn a full-size software layer raster into a GPU raster of just its painted area. Layers that cover
     * most of the canvas stay full size. Runs off the UI thread where possible.
     */
    private fun cropRaster(full: Bitmap): Bitmap {
        val w = full.width
        val h = full.height
        val px = IntArray(w * h)
        full.getPixels(px, 0, w, 0, 0, w, h)
        var top = 0
        while (top < h && rowEmpty(px, w, top)) top++
        if (top == h) {
            full.recycle()
            val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            rasterCrop[empty] = Rect(0, 0, 1, 1)
            synchronized(this) { rasterBytesSaved += w.toLong() * h * 4 - 4 }
            return empty
        }
        var bottom = h
        while (bottom > top && rowEmpty(px, w, bottom - 1)) bottom--
        var left = w
        var right = 0
        for (y in top until bottom) {
            val row = y * w
            var x = 0
            while (x < left && px[row + x] ushr 24 == 0) x++
            if (x < left) left = x
            x = w - 1
            while (x >= right && px[row + x] ushr 24 == 0) x--
            if (x + 1 > right) right = x + 1
        }
        left = (left - 1).coerceAtLeast(0); top = (top - 1).coerceAtLeast(0)
        right = (right + 1).coerceAtMost(w); bottom = (bottom + 1).coerceAtMost(h)
        val area = (right - left).toLong() * (bottom - top)
        if (area * 10 > w.toLong() * h * 8) return full.toGpuRaster() // covers most of the canvas: keep it whole
        val part = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
        full.recycle()
        val gpu = part.toGpuRaster()
        rasterCrop[gpu] = Rect(left, top, right, bottom)
        synchronized(this) { rasterBytesSaved += w.toLong() * h * 4 - area * 4 }
        return gpu
    }

    private fun rowEmpty(px: IntArray, w: Int, y: Int): Boolean {
        val row = y * w
        for (x in 0 until w) if (px[row + x] ushr 24 != 0) return false
        return true
    }

    /** A full-size copy made on the UI thread is cropped in the background, then swapped in. */
    private fun recropLater(a: Any, b: Any?, copy: Bitmap) {
        if (rasterCrop.containsKey(copy)) return
        rasterPool.execute {
            val soft = try {
                if (copy.config == Bitmap.Config.HARDWARE) copy.copy(Bitmap.Config.ARGB_8888, false) else copy.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: RuntimeException) { null } catch (_: OutOfMemoryError) { null } ?: return@execute
            val cropped = try { cropRaster(soft) } catch (_: OutOfMemoryError) { null } ?: return@execute
            post {
                if (layerRasters.peek(a, b) === copy && rasterCrop.containsKey(cropped)) {
                    layerRasters.put(a, b, cropped, rasterBytes(cropped))
                    invalidate()
                }
            }
        }
    }

    /** Where a raster is drawn: the whole layer area, or just its cropped part. */
    private fun rasterDst(bitmap: Bitmap): RectF {
        val c = rasterCrop[bitmap] ?: return displayBounds
        val full = current?.bitmap ?: return displayBounds
        val sx = displayBounds.width() / full.width
        val sy = displayBounds.height() / full.height
        cropDst.set(displayBounds.left + c.left * sx, displayBounds.top + c.top * sy,
            displayBounds.left + c.right * sx, displayBounds.top + c.bottom * sy)
        return cropDst
    }

    private fun drawRaster(canvas: Canvas, bitmap: Bitmap, paint: Paint?) {
        canvas.drawBitmap(bitmap, null, rasterDst(bitmap), paint)
    }

    /** For DST_IN: outside a cropped raster there is nothing, so that area is cleared too. */
    private fun drawRasterDstIn(canvas: Canvas, bitmap: Bitmap, paint: Paint) {
        val dst = rasterDst(bitmap)
        canvas.drawBitmap(bitmap, null, dst, paint)
        if (dst === displayBounds) return
        canvas.save()
        canvas.clipOutRect(dst)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
    }

    private fun restoreFromLayerRaster(middle: Buffer, layer: SketchLayer?): Boolean {
        if (layer == null || layerStack == null) return false
        val raster = layerRasters.get(layer.strokes, layer.image) ?: return false
        val crop = rasterCrop[raster]
        if (crop == null && (raster.width != middle.bitmap.width || raster.height != middle.bitmap.height)) return false
        if (raster.config != Bitmap.Config.HARDWARE) {
            if (crop != null) middle.bitmap.eraseColor(Color.TRANSPARENT)
            middle.canvas.drawBitmap(raster, (crop?.left ?: 0).toFloat(), (crop?.top ?: 0).toFloat(), checkpointCopyPaint)
            return true
        }
        // The GPU copy is shown at once; its pixels are read back in the background so the live layer
        // can be drawn on. Anything that needs those pixels earlier settles the read-back first.
        val token = ++readbackToken
        activeStandIn = raster
        rasterPool.execute {
            val pixels = try { raster.copy(Bitmap.Config.ARGB_8888, false) } catch (_: RuntimeException) { null }
            post {
                if (token != readbackToken) { pixels?.recycle(); return@post }
                applyReadback(pixels)
            }
        }
        return true
    }

    private var activeStandIn: Bitmap? = null
    private var readbackToken = 0

    var readbacksAsync = 0
        private set
    var readbacksSettled = 0
        private set

    private fun applyReadback(pixels: Bitmap?) {
        val standIn = activeStandIn ?: return
        if (pixels != null) readbacksAsync++ else readbacksSettled++
        readbackToken++
        activeStandIn = null
        val target = current ?: return
        val copy = pixels ?: try { standIn.copy(Bitmap.Config.ARGB_8888, false) } catch (_: RuntimeException) { null }
        if (copy != null) {
            val crop = rasterCrop[standIn]
            if (crop != null) target.bitmap.eraseColor(Color.TRANSPARENT)
            target.canvas.drawBitmap(copy, (crop?.left ?: 0).toFloat(), (crop?.top ?: 0).toFloat(), checkpointCopyPaint)
            copy.recycle()
        } else {
            // Read-back failed: redraw the layer from its strokes instead.
            renderMiddle(target, history.state.layer)
        }
        invalidate()
    }

    var readbacksDropped = 0
        private set

    private fun cancelReadback() {
        if (activeStandIn == null) return
        readbackToken++
        activeStandIn = null
        readbacksDropped++
    }

    /** Finish a pending read-back now, before anything reads or draws on the live layer. */
    private fun settleActivePixels() {
        if (activeStandIn != null) applyReadback(null)
    }

    /** Build the per-layer draw plan, rendering any missing raster once. Null means use the band pipeline. */
    private fun prepareLayerStack(density: Int): List<StackGroup>? {
        if (!layerStackMode || layerRastersDisabled) return null
        val base = current ?: return null
        val state = history.state
        val perRaster = base.bitmap.width.toLong() * base.bitmap.height * 4
        // With cropped rasters a layer needs its painted area, not the whole canvas.
        val needed = state.layers.withIndex().sumOf { (i, l) ->
            if (i == state.active || !l.drawsInk()) 0L
            else estimatedRasterBytes(l, perRaster) + (if (l.mask.isNullOrEmpty()) 0L else perRaster)
        }
        if (needed > layerRasters.capacity) {
            noteRasterEvent("over budget: fallback")
            return null
        }
        seedLayerRaster()
        layerRasters.retain(state.layers)
        val plan = ArrayList<StackGroup>()
        // Groups of an isolated folder are gathered and added to the plan as one folder entry.
        var folder: LayerGroup? = null
        val folderItems = ArrayList<StackGroup>()
        fun flushFolder() {
            val f = folder ?: return
            if (folderItems.isNotEmpty()) plan += StackGroup(false, layerAlpha(f.opacity), emptyList(),
                f.blend ?: LayerBlend.NORMAL, inner = folderItems.toList())
            folderItems.clear()
            folder = null
        }
        fun styled(g: LayerGroup?): LayerGroup? {
            val draft = folderDraft
            return if (g != null && draft != null && draft.first == g.id) g.copy(opacity = draft.second, blend = draft.third) else g
        }
        for (group in clipGroups(state.layers)) {
            val baseLayer = group.base
            val owner = styled(baseLayer.group)?.takeIf { it.isolated }
            if (owner?.id != folder?.id) { flushFolder(); folder = owner }
            if (!baseLayer.shown) continue
            val activeIsBase = group.first == state.active
            if (!activeIsBase && !baseLayer.drawsInk()) continue
            val members = ArrayList<StackMember>(1 + group.children.size)
            var baseRaster: Bitmap? = null
            var baseMask: Bitmap? = null
            for ((offset, layer) in (listOf(baseLayer) + group.children).withIndex()) {
                val clipped = offset > 0
                if (group.first + offset == state.active) {
                    members += StackMember(true, null, null, 0, clipped, layer.blend)
                    continue
                }
                if (!layer.drawsInk()) continue
                val maskStrokes = layer.mask?.takeIf { it.isNotEmpty() }
                val raster: Bitmap?
                val mask: Bitmap?
                if (loadingLayers) {
                    raster = layerRasters.get(layer.strokes, layer.image)
                        ?: null.also { requestRaster(layer.strokes, layer.image, layer, null) }
                    mask = maskStrokes?.let { m ->
                        layerRasters.get(m, MaskKey) ?: null.also { requestRaster(m, MaskKey, null, m) }
                    }
                    if (raster == null || (maskStrokes != null && mask == null)) {
                        // Not ready yet: a missing base hides its whole group, a missing child only itself.
                        if (clipped) continue else { members.clear(); break }
                    }
                } else {
                    raster = renderLayerRaster(layer.strokes, layer.image, density) {
                        bandReplay.rawInto(it, layer, masked = false)
                    } ?: return null
                    mask = maskStrokes?.let { maskRaster(it, density) ?: return null }
                }
                if (raster == null) continue
                if (!clipped) { baseRaster = raster; baseMask = mask }
                members += StackMember(false, raster, mask,
                    if (clipped) layerAlpha(layer.opacity) else 255, clipped, layer.blend)
            }
            if (members.isEmpty()) continue
            val entry = StackGroup(activeIsBase, layerAlpha(baseLayer.opacity), members, baseLayer.blend,
                baseRaster, baseMask)
            if (folder != null) folderItems += entry else plan += entry
        }
        flushFolder()
        updateLayerLimit()
        return plan
    }

    private fun drawCurrent(canvas: Canvas, alpha: Int, clipped: Boolean) {
        if (alpha <= 0) return
        adjust?.let { drawAdjusted(canvas, it, alpha, clipped); return }
        val hasLiveInk = pending != null && hasStrokeOverlay
        val activeMask = currentMask
        val hidingText = editingTextLayer == history.state.active
        val multi = hasLiveInk || selection?.moved == true || warp != null || hidingText || activeMask != null
        if (!multi) {
            val paint = if (clipped) clipDisplayPaint else if (alpha < 255) activeOpacityPaint else filtered
            paint.alpha = alpha
            (activeStandIn ?: current?.bitmap)?.let { drawRaster(canvas, it, paint) }
            drawPrediction(canvas)
            return
        }
        val group = if (clipped) {
            clipDisplayPaint.alpha = alpha
            canvas.saveLayer(documentBounds, clipDisplayPaint)
        } else if (alpha < 255 || activeMask != null || (hasLiveInk && (strokeAlphaLocked || strokeSoft != null)))
            canvas.saveLayerAlpha(documentBounds, alpha) else -1
        if (!hidingText) (activeStandIn ?: current?.bitmap)?.let { drawActiveLayer(canvas, it) }
        if (hasLiveInk && strokeSoft != null) drawSoftOverlay(canvas, displayBounds)
        else if (hasLiveInk) {
            val paint = if (strokeAlphaLocked) lockedLivePaint else livePaint
            paint.alpha = strokeAlpha
            liveStroke?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, paint) }
        }
        drawPrediction(canvas)
        if (activeMask != null) canvas.drawBitmap(activeMask.bitmap, null, displayBounds, maskDisplayPaint)
        if (group != -1) canvas.restoreToCount(group)
    }

    /** A short line from the last pen sample to where the pen is predicted to be when this frame shows. */
    private fun drawPrediction(canvas: Canvas) {
        val stroke = pending ?: return
        if (lastPenEventMs > 0L) {
            penLatency.add(SystemClock.uptimeMillis() - lastPenEventMs)
            lastPenEventMs = 0L
        }
        // The prediction is a plain round line; on a textured or scattered library brush it shows
        // as a solid dot riding the pen tip, so only the classic tips get it.
        if (!penPrediction || !stylus || strokeErase || strokeIsMask || strokeAlphaLocked || strokeRecipe.def(strokeTip) != null ||
            strokeMirrors.isNotEmpty() || shapeLocked || clipNow != null) return
        val last = stroke.lastOrNull() ?: return
        if (!predictor.predict(PREDICTION_MS, 24f * density, predicted)) return
        val px = viewport.documentX(predicted[0], predicted[1]).coerceIn(0f, docWidth)
        val py = viewport.documentY(predicted[0], predicted[1]).coerceIn(0f, docHeight)
        predictionPaint.color = strokeColor
        predictionPaint.alpha = if (hasStrokeOverlay) strokeAlpha else 255
        predictionPaint.strokeWidth = last.radius * 2f
        canvas.drawLine(last.x, last.y, px, py, predictionPaint)
    }

    /** Handles and dragging the selection only while Transform is open; selecting just draws shapes. */
    var transforming = false
        set(value) { field = value; invalidate() }

    private fun screenHandles(): SelectionHandles? {
        if (warp != null) return null
        val m = selection ?: return null
        if (!transforming || !selecting || drawingMarquee || !m.canTransform ||
            selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT) return null
        if (transformDistort || m.distorted) return SelectionHandles.distort(m, viewport)
        return SelectionHandles.build(m, viewport, width, height, density, handleDrag?.side ?: 0, withEdges = transformFreeform)
    }

    private fun drawTransformHandles(canvas: Canvas) {
        if (shapeEditing) { drawShapeNodes(canvas); return }
        warp?.let { drawWarpHandles(canvas, it); return }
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
            if (!frame.distort) canvas.drawLine(frame.arm.x, frame.arm.y, frame.rotation.x, frame.rotation.y, handlePaint)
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
        for (edge in frame.edges) {
            handlePaint.color = handleBlue
            canvas.drawCircle(edge.x, edge.y, 6f * density, handlePaint)
            handlePaint.color = if (handleDrag?.kind == HandleKind.STRETCH_X || handleDrag?.kind == HandleKind.STRETCH_Y)
                0xffbdd6ff.toInt() else Color.WHITE
            canvas.drawCircle(edge.x, edge.y, 4.3f * density, handlePaint)
        }
        if (frame.distort) return
        handlePaint.color = handleBlue
        canvas.drawCircle(frame.rotation.x, frame.rotation.y, 7.2f * density, handlePaint)
        handlePaint.color = if (handleDrag?.kind == HandleKind.ROTATE) 0xffbdd6ff.toInt() else Color.WHITE
        canvas.drawCircle(frame.rotation.x, frame.rotation.y, 5.5f * density, handlePaint)
    }

    private fun drawMarquee(canvas: Canvas) {
        val combining = drawingMarquee && (selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT)
        val shown = selection
        if (shown != null) { drawFeather(canvas, shown); drawSelectionOutline(canvas, shown) }
        else if (!selecting) clipNow?.let { drawFeather(canvas, it); drawSelectionOutline(canvas, it) }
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
        val distort = m?.let { distortMatrix(it, scale) }
        if (distort != null) marqueePath.transform(distort)
        canvas.save()
        canvas.scale(1f / scale, 1f / scale)
        if (m != null && transforming && distort == null) applySelectionTransform(canvas, m, scale, m.dx * scale, m.dy * scale)
        val span = if (transforming && distort == null) kotlin.math.sqrt(kotlin.math.abs(m!!.scaleX * m.scaleY)).coerceAtLeast(.05f) else 1f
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
        warp?.let { drawWarp(canvas, bitmap, it); return }
        val chosen = selection
        if (chosen?.moved != true) {
            drawRaster(canvas, bitmap, filtered)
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
        // An empty layer can be selected too: the selection is then the area to paint inside.
        if (!history.state.layer.shown || docWidth < 1f || docHeight < 1f) return false
        stopNavigation()
        selecting = true
        selectionShape = shape
        selectionMode = SelectionMode.REPLACE
        contentDescription = "Drawing canvas · selection mode"
        lasso.clear()
        // Selection again over a kept painting area: edit that selection.
        clipNow?.let { selection = it }
        activeClip = null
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

    // ---- Automatic selection: tap an area, slide left or right to change how similar a color must be. ----
    /** How close a color must be to the tapped one, 0..1. Kept for the next tap. */
    var autoThreshold = .15f
    var autoStatus: (String) -> Unit = {}
    private class AutoTap(val token: Int, val docX: Float, val docY: Float, val startX: Float, val base: Float,
                          val old: SelectionMove?, val mode: SelectionMode)
    private var autoTap: AutoTap? = null
    private var autoToken = 0
    private var autoSource: AutoSource? = null
    private var autoSourceKey: Any? = null
    private var autoRunning = false
    private var autoWanted: Float? = null
    private val autoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun startAuto(docX: Float, docY: Float, screenX: Float) {
        autoTap = AutoTap(++autoToken, docX, docY, screenX, autoThreshold, selectionGestureStart, selectionMode)
        autoStatus("Automatic · finding the area…")
        requestAuto(autoThreshold)
    }

    private fun autoSlide(screenX: Float) {
        val tap = autoTap ?: return
        val t = (tap.base + (screenX - tap.startX) / (width * .8f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (kotlin.math.abs(t - autoThreshold) < .004f) return
        autoThreshold = t
        requestAuto(t)
    }

    /** One search at a time; while one runs only the latest slider value waits. */
    private fun requestAuto(threshold: Float) {
        val tap = autoTap ?: return
        if (autoRunning) { autoWanted = threshold; return }
        autoRunning = true
        autoWanted = null
        val state = history.state
        val layer = state.layer
        // With a reference layer the area comes from its lines, as with ColorDrop.
        val source = state.layers.firstOrNull { it.reference } ?: layer
        val key = Pair(source.strokes, source.image)
        val cached = autoSource?.takeIf { autoSourceKey == key }
        val w = docWidth.toInt(); val h = docHeight.toInt()
        autoExecutor.execute {
            val result = try {
                val src = cached ?: AutoSource.of(renderLayerPixels(source, w, h) { false }, w, h)
                src to autoSelection(src, tap.docX, tap.docY, threshold, w, h)
            } catch (_: OutOfMemoryError) { null }
            post {
                autoRunning = false
                if (result != null) { autoSource = result.first; autoSourceKey = key }
                if (tap.token == autoToken && selecting) {
                    val found = result?.second
                    if (tap.mode == SelectionMode.ADD || tap.mode == SelectionMode.SUBTRACT) {
                        // Holes are left out when adding to or taking from a selection.
                        acceptMarquee(found?.let { it.parts.firstOrNull()?.shape ?: it }, tap.old)
                    } else selection = found
                    autoStatus(if (result == null) "Not enough memory to select this canvas"
                        else String.format(java.util.Locale.US, "Automatic · threshold %d%% · slide left or right to change",
                            (threshold * 100).roundToInt()))
                    selectionChanged()
                    invalidate()
                }
                autoWanted?.let { requestAuto(it) }
            }
        }
    }

    fun useSelectionShape(shape: SelectionShape) {
        if (!selecting || selectionPointer != -1) return
        selectionShape = shape
        selectionChanged()
    }

    private fun acceptMarquee(candidate: SelectionMove?, old: SelectionMove? = selectionGestureStart) {
        if (selectionMode != SelectionMode.ADD && selectionMode != SelectionMode.SUBTRACT) {
            selection = candidate
            return
        }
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
        selection = if (l < r && t < b) next.copy(left = l, top = t, right = r, bottom = b, feather = old.feather) else null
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

    /**
     * Invert the selection: everything on the canvas except it. A second invert gives the shape
     * back. Works on one shape (rectangle, lasso, ellipse) that has not been moved.
     */
    fun invertSelection(): Boolean {
        val m = selectionDraft() ?: return false
        if (m.moved) return false
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val whole = m.parts.size == 2 && !m.parts[0].subtract && m.parts[1].subtract && m.parts[0].shape.let {
            it.left == 0 && it.top == 0 && it.right == w && it.bottom == h && !it.isLasso
        }
        val next = when {
            whole -> m.parts[1].shape
            m.parts.isNotEmpty() -> return false
            else -> SelectionMove(0, 0, w, h).combinedWith(m, subtract = true) ?: return false
        }
        if (next.parts.isNotEmpty() && !selectionPath(compoundPath, next)) return false
        selection = next
        selectionMode = SelectionMode.REPLACE
        selectionChanged()
        invalidate()
        return true
    }

    /** Clear the selected area (keep selecting). */
    /** Soften the selection's edge (canvas pixels). Not for a moved selection. */
    fun setSelectionFeather(radius: Float): Boolean {
        val m = selection ?: return false
        if (!selecting || m.moved) return false
        selection = m.copy(feather = radius.coerceIn(0f, MAX_FEATHER))
        invalidate()
        return true
    }

    private val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x553d8bff }
    private val featherPath = Path()
    private var featherRadius = -1f

    /** A soft blue wash showing how far a feathered selection reaches. */
    private fun drawFeather(canvas: Canvas, m: SelectionMove) {
        if (m.feather <= 0f || m.moved) return
        if (!selectionPath(featherPath, m)) return
        if (featherRadius != m.feather) {
            featherRadius = m.feather
            featherPaint.maskFilter = BlurMaskFilter(m.feather, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawPath(featherPath, featherPaint)
    }

    /** Selections saved with the project (Selection › Save), newest last. Not part of undo. */
    var savedSelections: List<SelectionMove> = emptyList()
        private set

    /** Save the current selection; false when there is none, it is moved, or the list is full. */
    fun saveSelection(): Boolean {
        val m = selection ?: return false
        if (!selecting || m.moved || savedSelections.size >= MAX_SAVED_SELECTIONS) return false
        if (savedSelections.any { it == m }) return true
        savedSelections = savedSelections + m
        historyChanged()
        return true
    }

    /** Load a saved selection as the current one (replacing it), in selection mode. */
    fun loadSelection(index: Int): Boolean {
        val m = savedSelections.getOrNull(index) ?: return false
        if (!m.valid(docWidth.toInt(), docHeight.toInt())) return false
        if (!selecting && !startSelection(selectionShape)) return false
        if (selectionPointer != -1) return false
        selection = m
        selectionMode = SelectionMode.REPLACE
        selectionChanged()
        invalidate()
        return true
    }

    fun deleteSavedSelection(index: Int) {
        if (index !in savedSelections.indices) return
        savedSelections = savedSelections.filterIndexed { i, _ -> i != index }
        historyChanged()
    }

    fun deselectArea() {
        if (!selecting) return
        selection = null
        selectionMode = SelectionMode.REPLACE
        selectionChanged()
        invalidate()
    }

    /**
     * Fill the selected area of the active layer with [color] (inside painted pixels only when the
     * layer's alpha is locked), or [clear] it. One undo step; drawn off the UI thread.
     */
    fun paintSelection(clear: Boolean, color: Int, done: (String) -> Unit) {
        val m = selectionDraft() ?: return done("Select an area first")
        if (m.moved) return done("Apply or cancel the move first")
        if (merging || smudgePending > 0 || adjust != null) return done("Busy, try again in a moment")
        val state = history.state
        val layer = state.layer
        val index = state.active
        if (!layer.shown) return done("The layer is hidden")
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        merging = true
        bakingPaused = true
        mergeExecutor.execute {
            var raster: Bitmap? = null
            val image = try {
                val px = renderLayerPixels(layer, w, h) { false }
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(px, 0, w, 0, 0, w, h)
                    val path = Path()
                    if (!selectionPath(path, m)) null else {
                        Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            if (m.feather > 0f) maskFilter = BlurMaskFilter(m.feather, BlurMaskFilter.Blur.NORMAL)
                            // DST_OUT keeps the soft edge partly (CLEAR would not).
                            if (clear) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                            else {
                                this.color = color or 0xff000000.toInt()
                                if (layer.alphaLock) xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                            }
                        })
                        bitmap.getPixels(px, 0, w, 0, 0, w, h)
                        if (rasterW > 0 && rasterH > 0) raster = runCatching {
                            Bitmap.createScaledBitmap(bitmap, rasterW, rasterH, true)
                        }.getOrNull()
                        LayerImage.fromPixels(px, w, h, layer.image)
                    }
                } finally { bitmap.recycle() }
            } catch (_: OutOfMemoryError) { null }
            post {
                merging = false
                bakingPaused = false
                if (image == null) { raster?.recycle(); return@post done("Could not change the selected area") }
                if (history.state.layers.getOrNull(index) !== layer) { raster?.recycle(); return@post done("The layer changed; nothing done") }
                val strokes = emptyList<Stroke>()
                val ok = change {
                    history.fillLayer(index, image, strokes).also { filled -> if (filled) raster?.let { seedFillRaster(strokes, image, it) } }
                }
                raster?.recycle()
                done(if (ok) (if (clear) "Selection cleared" else "Selection filled") else "Could not change this layer")
            }
        }
    }

    /** Transform tool: corners scale each axis on its own, and side handles appear. */
    var transformFreeform = false
        set(value) { field = value; invalidate() }
    /** Transform tool: rotation keeps to 15° steps. */
    var transformSnap = false
    /** A tap during a selection that missed the selection and its handles. */
    var selectionTapped: () -> Unit = {}
    private var selectionDownX = 0f
    private var selectionDownY = 0f

    /** Change the open selection's transform; false if the result is not allowed. */
    fun transformSelectionBy(change: (SelectionMove) -> SelectionMove?): Boolean {
        val m = selectionDraft() ?: return false
        if (!m.canTransform) return false
        val next = change(m) ?: return false
        if (!next.valid(docWidth.toInt(), docHeight.toInt())) return false
        val before = canApplySelection
        selection = next
        if (selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT) {
            selectionMode = SelectionMode.MOVE
            selectionChanged()
        } else if (before != canApplySelection) selectionChanged()
        postInvalidateOnAnimation()
        return true
    }

    /** Transform tool: corners move one by one (perspective). */
    var transformDistort = false
        set(value) {
            field = value
            // Entering Distort turns the current placement into four free corners.
            if (value) selectionDraft()?.takeIf { !it.distorted }?.let { m ->
                val next = m.asDistort()
                if (next.valid(docWidth.toInt(), docHeight.toInt())) selection = next
            }
            invalidate()
        }

    // ---- Warp: a 4×4 grid bends the selected pixels; Apply bakes the result into the layer. ----
    private class WarpSession(val source: SelectionMove, val grid: FloatArray, val crop: Bitmap)
    private var warp: WarpSession? = null
    val warping get() = warp != null
    val canApplyWarp get() = warp != null && !merging && smudgePending == 0 && adjust == null
    private var warpPoint = -1
    private var warpStart: FloatArray? = null
    private var warpDownX = 0f
    private var warpDownY = 0f
    private var warpMoved = false
    private val warpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Start warping the selection (from where Freeform, Uniform or Distort left it). */
    fun startWarp(): String? {
        if (warp != null) return null
        val m = selectionDraft() ?: return "Select an area first"
        if (!m.canTransform) return "This selection is too large to warp"
        if (history.state.layer.alphaLock) return "Turn off Alpha Lock to warp"
        settleActivePixels()
        val raw = current?.bitmap ?: return "The layer is not ready yet"
        val bitmap = if (raw.config == Bitmap.Config.HARDWARE) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
        val source = m.copy(dx = 0, dy = 0, factor = 1f, degrees = 0f, sx = 1f, sy = 1f, corners = null)
        val k = backingScale
        val l = (source.left * k).toInt(); val t = (source.top * k).toInt()
        val cw = ((source.right * k).toInt() - l).coerceAtLeast(1)
        val ch = ((source.bottom * k).toInt() - t).coerceAtLeast(1)
        val crop = try { Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888) } catch (_: OutOfMemoryError) { return "Not enough memory to warp" }
        val c = Canvas(crop)
        c.translate(-l.toFloat(), -t.toFloat())
        val path = Path()
        if (source.hasPath && selectionPath(path, source, k)) c.clipPath(path)
        c.drawBitmap(bitmap, 0f, 0f, null)
        if (bitmap !== raw) bitmap.recycle()
        warp = WarpSession(source, initialWarpGrid(m.destinationQuad()), crop)
        invalidate()
        return null
    }

    fun stopWarp() {
        warp?.crop?.recycle()
        warp = null
        warpPoint = -1
        invalidate()
    }

    fun resetWarp(): Boolean {
        val w = warp ?: return false
        initialWarpGrid(w.source.destinationQuad()).copyInto(w.grid)
        invalidate()
        return true
    }

    private fun drawWarp(canvas: Canvas, bitmap: Bitmap, w: WarpSession) {
        canvas.save()
        if (w.source.hasPath) {
            if (selectionPath(cutPath, w.source)) canvas.clipOutPath(cutPath)
        } else canvas.clipOutRect(w.source.left.toFloat(), w.source.top.toFloat(), w.source.right.toFloat(), w.source.bottom.toFloat())
        canvas.drawBitmap(bitmap, null, displayBounds, filtered)
        canvas.restore()
        canvas.drawBitmapMesh(w.crop, WARP_MESH, WARP_MESH, warpVertices(w.grid), 0, null, 0, warpPaint)
    }

    private fun drawWarpHandles(canvas: Canvas, w: WarpSession) {
        // The surface's grid lines, then the 16 points.
        val p = FloatArray(2)
        val line = Path()
        for (pass in 0..1) {
            handlePaint.style = Paint.Style.STROKE
            handlePaint.color = if (pass == 0) 0xb0ffffff.toInt() else handleBlue
            handlePaint.strokeWidth = density * if (pass == 0) 2.2f else 1f
            for (k in 0 until WARP_SIDE) for (dir in 0..1) {
                line.rewind()
                for (s in 0..24) {
                    val a = k / (WARP_SIDE - 1f); val b = s / 24f
                    warpPoint(w.grid, if (dir == 0) a else b, if (dir == 0) b else a, p)
                    val x = viewport.screenX(p[0], p[1]); val y = viewport.screenY(p[0], p[1])
                    if (s == 0) line.moveTo(x, y) else line.lineTo(x, y)
                }
                canvas.drawPath(line, handlePaint)
            }
        }
        handlePaint.style = Paint.Style.FILL
        for (i in 0 until WARP_SIDE * WARP_SIDE) {
            val x = viewport.screenX(w.grid[2 * i], w.grid[2 * i + 1]); val y = viewport.screenY(w.grid[2 * i], w.grid[2 * i + 1])
            handlePaint.color = handleBlue
            canvas.drawCircle(x, y, 6.5f * density, handlePaint)
            handlePaint.color = if (i == warpPoint) 0xffbdd6ff.toInt() else Color.WHITE
            canvas.drawCircle(x, y, 4.8f * density, handlePaint)
        }
    }

    /** One finger: a point follows it, or (away from the points) the whole grid moves. Tap: Apply / Cancel. */
    private fun trackWarp(event: MotionEvent): Boolean {
        val w = warp ?: return true
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selectionPointer = event.getPointerId(index)
                val px = event.getX(index); val py = event.getY(index)
                warpDownX = viewport.documentX(px, py); warpDownY = viewport.documentY(px, py)
                warpStart = w.grid.copyOf()
                warpMoved = false
                val reach = 24f * density
                var best = -1; var bestD = reach * reach
                for (i in 0 until WARP_SIDE * WARP_SIDE) {
                    val dx = viewport.screenX(w.grid[2 * i], w.grid[2 * i + 1]) - px
                    val dy = viewport.screenY(w.grid[2 * i], w.grid[2 * i + 1]) - py
                    if (dx * dx + dy * dy <= bestD) { bestD = dx * dx + dy * dy; best = i }
                }
                warpPoint = if (best >= 0) best else -2
                selectionDownX = px; selectionDownY = py
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(selectionPointer)
                val start = warpStart
                if (i < 0 || start == null || warpPoint == -1) return true
                val px = event.getX(i); val py = event.getY(i)
                if (hypot(px - selectionDownX, py - selectionDownY) > 6f * density) warpMoved = true
                if (!warpMoved) return true
                val ddx = viewport.documentX(px, py) - warpDownX
                val ddy = viewport.documentY(px, py) - warpDownY
                if (warpPoint >= 0) {
                    w.grid[2 * warpPoint] = start[2 * warpPoint] + ddx
                    w.grid[2 * warpPoint + 1] = start[2 * warpPoint + 1] + ddy
                } else for (k in 0 until WARP_SIDE * WARP_SIDE) {
                    w.grid[2 * k] = start[2 * k] + ddx; w.grid[2 * k + 1] = start[2 * k + 1] + ddy
                }
                postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP && !warpMoved) selectionTapped()
                warpPoint = -1
                selectionPointer = -1
                warpStart = null
                invalidate()
            }
        }
        return true
    }

    /** Bake the warp into the layer at full size (one undo step). */
    fun applyWarp(done: (String) -> Unit) {
        val wp = warp ?: return done("Nothing to warp")
        if (merging || smudgePending > 0 || adjust != null) return done("Busy, try again in a moment")
        val state = history.state
        val layer = state.layer
        val index = state.active
        val w = docWidth.toInt(); val h = docHeight.toInt()
        val source = wp.source
        val verts = warpVertices(wp.grid)
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        merging = true
        bakingPaused = true
        mergeExecutor.execute {
            var raster: Bitmap? = null
            val image = try {
                val px = renderLayerPixels(layer, w, h) { false }
                val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    full.setPixels(px, 0, w, 0, 0, w, h)
                    val crop = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
                    try {
                        val cut = Path()
                        val shaped = source.hasPath && selectionPath(cut, source)
                        if (!shaped) cut.addRect(source.left.toFloat(), source.top.toFloat(), source.right.toFloat(),
                            source.bottom.toFloat(), Path.Direction.CW)
                        Canvas(crop).apply { translate(-source.left.toFloat(), -source.top.toFloat()); clipPath(cut); drawBitmap(full, 0f, 0f, null) }
                        val c = Canvas(full)
                        c.save(); c.clipPath(cut); c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR); c.restore()
                        c.drawBitmapMesh(crop, WARP_MESH, WARP_MESH, verts, 0, null, 0,
                            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                    } finally { crop.recycle() }
                    full.getPixels(px, 0, w, 0, 0, w, h)
                    if (rasterW > 0 && rasterH > 0) raster = runCatching { Bitmap.createScaledBitmap(full, rasterW, rasterH, true) }.getOrNull()
                    LayerImage.fromPixels(px, w, h, layer.image)
                } finally { full.recycle() }
            } catch (_: OutOfMemoryError) { null }
            post {
                merging = false
                bakingPaused = false
                if (image == null) { raster?.recycle(); return@post done("Not enough memory to warp this canvas") }
                if (history.state.layers.getOrNull(index) !== layer) { raster?.recycle(); return@post done("The layer changed; nothing done") }
                val strokes = emptyList<Stroke>()
                val ok = change {
                    history.fillLayer(index, image, strokes).also { filled -> if (filled) raster?.let { seedFillRaster(strokes, image, it) } }
                }
                raster?.recycle()
                stopWarp()
                cancelSelection()
                done(if (ok) "Warp applied" else "Could not change this layer")
            }
        }
    }

    /** Each corner of a distorted selection mapped about the shape's middle. */
    private fun SelectionMove.mapCorners(f: (Float, Float, Float, Float) -> Pair<Float, Float>): SelectionMove {
        val q = destinationQuad()
        val mx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val my = (q[1] + q[3] + q[5] + q[7]) / 4f
        val out = ArrayList<Float>(8)
        for (i in 0 until 4) { val (x, y) = f(q[2 * i] - mx, q[2 * i + 1] - my, mx, my); out += x; out += y }
        return copy(corners = out)
    }

    fun flipSelection(horizontal: Boolean) = transformSelectionBy {
        if (it.distorted) it.mapCorners { x, y, mx, my -> if (horizontal) mx - x to my + y else mx + x to my - y }
        else if (horizontal) it.copy(sx = -it.sx) else it.copy(sy = -it.sy)
    }

    fun turnSelection(degrees: Float) = transformSelectionBy {
        if (it.distorted) {
            val rad = Math.toRadians(degrees.toDouble())
            val c = kotlin.math.cos(rad).toFloat(); val sn = kotlin.math.sin(rad).toFloat()
            it.mapCorners { x, y, mx, my -> mx + x * c - y * sn to my + x * sn + y * c }
        } else it.copy(degrees = wrappedDegrees(it.degrees + degrees))
    }

    fun resetSelectionTransform() = transformSelectionBy {
        val plain = it.copy(factor = 1f, degrees = 0f, sx = 1f, sy = 1f, dx = 0, dy = 0, corners = null)
        if (transformDistort) plain.asDistort() else plain
    }

    /** Scale the selection to fit the canvas, upright and centred. */
    fun fitSelectionToCanvas() = transformSelectionBy { m ->
        if (m.distorted) {
            // Scale the corners about their middle until the shape fits, then centre it.
            val q = m.destinationQuad()
            val xs = (0 until 4).map { q[2 * it] }; val ys = (0 until 4).map { q[2 * it + 1] }
            val k = minOf(docWidth / (xs.max() - xs.min()), docHeight / (ys.max() - ys.min()))
            val mx = (xs.max() + xs.min()) / 2f; val my = (ys.max() + ys.min()) / 2f
            return@transformSelectionBy m.copy(corners = List(8) { i ->
                if (i % 2 == 0) docWidth / 2f + (q[i] - mx) * k else docHeight / 2f + (q[i] - my) * k })
        }
        val k = minOf(docWidth / m.width, docHeight / m.height)
        val factor = k.coerceIn(MIN_TRANSFORM_PERCENT / 100f, MAX_TRANSFORM_PERCENT / 100f)
        val rest = k / factor
        m.copy(factor = factor, degrees = 0f,
            sx = kotlin.math.sign(m.sx).let { if (it == 0f) 1f else it } * rest,
            sy = kotlin.math.sign(m.sy).let { if (it == 0f) 1f else it } * rest)
            .translate((docWidth / 2f - m.centerX).roundToInt(), (docHeight / 2f - m.centerY).roundToInt(),
                docWidth.toInt(), docHeight.toInt())
    }

    /**
     * Where the active layer's pixels are not transparent, in document units (padded by one screen
     * pixel), read from its live buffer. Null if the buffer is unavailable or empty.
     */
    private fun visibleInkBounds(): RectF? {
        settleActivePixels()
        val bitmap = current?.bitmap ?: return null
        if (bitmap.config == Bitmap.Config.HARDWARE) return null
        val bw = bitmap.width
        val bh = bitmap.height
        val px = try { IntArray(bw * bh) } catch (_: OutOfMemoryError) { return null }
        bitmap.getPixels(px, 0, bw, 0, 0, bw, bh)
        var top = -1
        var bottom = -1
        var left = bw
        var right = -1
        for (y in 0 until bh) {
            val row = y * bw
            var first = -1
            for (x in 0 until bw) if (px[row + x] ushr 24 != 0) { first = x; break }
            if (first < 0) continue
            if (top < 0) top = y
            bottom = y
            if (first < left) left = first
            var last = bw - 1
            while (last > right && px[row + last] ushr 24 == 0) last--
            if (last > right) right = last
        }
        if (top < 0 || right < left) return null
        val k = workScale
        val pad = 1f / k + 1f
        return RectF(((left - workBounds.left) / k - pad).coerceAtLeast(0f),
            ((top - workBounds.top) / k - pad).coerceAtLeast(0f),
            ((right + 1 - workBounds.left) / k + pad).coerceAtMost(docWidth),
            ((bottom + 1 - workBounds.top) / k + pad).coerceAtMost(docHeight))
    }

    /** Transform with nothing selected: select what the active layer holds. */
    fun selectLayerContent(): Boolean {
        val layer = history.state.layer
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        fun include(x0: Float, y0: Float, x1: Float, y1: Float) {
            l = minOf(l, x0); t = minOf(t, y0); r = maxOf(r, x1); b = maxOf(b, y1)
        }
        val image = layer.image
        if (image != null) {
            if (image.tiled) image.tiles.forEachIndexed { i, tile ->
                if (tile != null) {
                    val x0 = (i % image.columns) * image.tileSize.toFloat()
                    val y0 = (i / image.columns) * image.tileSize.toFloat()
                    include(x0, y0, x0 + image.tileSize, y0 + image.tileSize)
                }
            } else include(0f, 0f, docWidth, docHeight)
        }
        for (stroke in layer.strokes) {
            if (stroke.erase) continue
            if (stroke.selection != null) { include(0f, 0f, docWidth, docHeight); continue }
            val bounds = stroke.bounds
            include(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
        if (l >= r || t >= b) return false
        // Tighten to the pixels actually painted: tile and brush-reach bounds can be loose.
        visibleInkBounds()?.let { tight ->
            l = maxOf(l, tight.left); t = maxOf(t, tight.top); r = minOf(r, tight.right); b = minOf(b, tight.bottom)
            if (l >= r || t >= b) { l = tight.left; t = tight.top; r = tight.right; b = tight.bottom }
        }
        val box = SelectionMove.between(floor(l).toInt().coerceIn(0, w - 1), floor(t).toInt().coerceIn(0, h - 1),
            ceil(r).toInt().coerceIn(1, w), ceil(b).toInt().coerceIn(1, h)) ?: return false
        if (!startSelection(SelectionShape.RECTANGLE)) return false
        selection = box
        selectionMode = SelectionMode.MOVE
        selectionChanged()
        invalidate()
        return true
    }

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
        afterHistoryChange()
        return true
    }

    fun applySelection(): Boolean {
        val m = selection ?: return false
        settleActivePixels()
        val bitmap = current?.bitmap ?: return false
        if (!canApplySelection || (!m.transformed && !m.raster(backingScale, bitmap.width, bitmap.height).moved) ||
            !history.moveSelection(m, docWidth.toInt(), docHeight.toInt())) return false
        cancelSelection()
        rebuild()
        afterHistoryChange()
        return true
    }

    // ---- Text: written live on the canvas, dragged into place, then made a layer. ----
    var textDraft: TextDraft? = null
        set(value) { field = value; textLayoutKey = null; textGrab = -1; invalidate() }
    private var textLayout: android.text.StaticLayout? = null
    private var textLayoutKey: Any? = null
    private var textGrab = -1
    private var textGrabX = 0f
    private var textGrabY = 0f
    private val textBox = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Something about the draft changed: lay it out again on the next frame. */
    fun textDraftChanged() { textLayoutKey = null; invalidate() }

    private fun draftLayout(d: TextDraft): android.text.StaticLayout {
        val color = d.color()
        val shown = d.text.ifEmpty { "Text" }
        val key = Triple(shown, d.style, color)
        textLayout?.takeIf { key == textLayoutKey }?.let { return it }
        return buildTextLayout(shown, d.style, if (d.text.isEmpty()) (color and 0xffffff) or 0x66000000 else color,
            docWidth.toInt(), docHeight.toInt()).also { textLayout = it; textLayoutKey = key }
    }

    private fun drawTextDraft(canvas: Canvas) {
        val d = textDraft ?: return
        if (docWidth < 1f) return
        val layout = draftLayout(d)
        val left = d.cx - layout.width / 2f
        val top = d.cy - layout.height / 2f
        canvas.save()
        canvas.translate(left, top)
        if (d.text.isEmpty()) layout.paint.alpha = 100
        layout.draw(canvas)
        canvas.restore()
        // A box around the lines, like the selection outline.
        var l = Float.MAX_VALUE; var r = -Float.MAX_VALUE
        for (i in 0 until layout.lineCount) { l = minOf(l, layout.getLineLeft(i)); r = maxOf(r, layout.getLineRight(i)) }
        if (l > r) return
        val pad = 6f / scale
        textBox.strokeWidth = 1.5f / scale
        textBox.pathEffect = DashPathEffect(floatArrayOf(6f / scale, 4f / scale), 0f)
        textBox.color = 0xff1455c7.toInt()
        canvas.drawRect(left + l - pad, top - pad, left + r + pad, top + layout.height + pad, textBox)
    }

    /** One finger or the pen drags the text; more fingers are ignored. */
    private fun dragText(event: MotionEvent): Boolean {
        val d = textDraft ?: return true
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                textGrab = event.getPointerId(index)
                textGrabX = viewport.documentX(event.getX(index), event.getY(index))
                textGrabY = viewport.documentY(event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_POINTER_DOWN -> textGrab = -1
            MotionEvent.ACTION_MOVE -> {
                val i = if (textGrab == -1) -1 else event.findPointerIndex(textGrab)
                if (i >= 0) {
                    val x = viewport.documentX(event.getX(i), event.getY(i))
                    val y = viewport.documentY(event.getX(i), event.getY(i))
                    d.cx = (d.cx + x - textGrabX).coerceIn(0f, docWidth)
                    d.cy = (d.cy + y - textGrabY).coerceIn(0f, docHeight)
                    textGrabX = x; textGrabY = y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> textGrab = -1
        }
        return true
    }

    /** Two or more fingers while selecting: pinch, pan and turn the canvas, or tap to undo and redo. */
    private var selectionFingers = false

    private fun trackSelection(event: MotionEvent): Boolean {
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val index = event.actionIndex
        val tap = trackTap(event)
        if (selectionFingers) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> moveNavigation(event)
                MotionEvent.ACTION_POINTER_DOWN -> if (firstFinger == -1) resetPair(event) else Unit
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(index)
                    if (lifted == firstFinger || lifted == secondFinger) resetPair(event, index)
                }
                MotionEvent.ACTION_CANCEL -> { selectionFingers = false; endNavigation(tap) }
                MotionEvent.ACTION_UP -> {
                    selectionFingers = false
                    // A moved selection is shown from the layer as it is now: no undo under it.
                    endNavigation(if (selection?.moved == true) null else tap)
                    dropInvalidSelection()
                    selectionChanged()
                }
            }
            postInvalidateOnAnimation()
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && isFinger(event, index)) {
            val first = if (selectionPointer == -1) -1 else event.findPointerIndex(selectionPointer)
            // A palm next to the S Pen does not interrupt it; a second finger turns the touch into navigation.
            if (first == -1 || isFinger(event, first)) {
                if (selectionPointer != -1) {
                    selection = selectionGestureStart
                    marqueeDraft = null
                    handleDrag = null
                    lasso.clear()
                    selectionPointer = -1
                    drawingMarquee = false
                    selectionGestureStart = null
                }
                selectionFingers = true
                navigation = true
                resetPair(event)
                selectionChanged()
                postInvalidateOnAnimation()
                return true
            }
        }
        if (warp != null) return trackWarp(event)
        fun x(px: Float, py: Float) = viewport.documentX(px, py).coerceIn(0f, w.toFloat())
        fun y(px: Float, py: Float) = viewport.documentY(px, py).coerceIn(0f, h.toFloat())
        fun position(px: Float, py: Float, final: Boolean = false) {
            val drag = handleDrag
            if (drag != null && drag.corner >= 0) {
                // Distort: this corner follows the finger; the others stay.
                selectionGestureStart?.let { previous ->
                    val start = previous.asDistort()
                    val q = start.corners!!.toMutableList()
                    q[2 * drag.corner] += viewport.documentX(px, py) - viewport.documentX(drag.down.x, drag.down.y)
                    q[2 * drag.corner + 1] += viewport.documentY(px, py) - viewport.documentY(drag.down.x, drag.down.y)
                    val next = start.copy(corners = q)
                    if (next.valid(w, h)) selection = next
                }
                return
            }
            if (drag != null) {
                selectionGestureStart?.let { previous -> drag.update(previous, px, py)?.let { selection = it } }
                return
            }
            val x = x(px, py)
            val y = y(px, py)
            if (drawingMarquee && selectionShape == SelectionShape.AUTOMATIC) {
                // Slide right for a wider match, left for a tighter one.
                autoSlide(px)
                return
            }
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
            } else if (drawingMarquee && selectionShape == SelectionShape.ELLIPSE) {
                marqueeDraft = SelectionMove.ellipse(anchorX.roundToInt(), anchorY.roundToInt(), x.roundToInt(), y.roundToInt())
                if (final) acceptMarquee(marqueeDraft)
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
                    HandleDrag(hit, controls.center, HandlePoint(px, py), controls.side, controls.angle,
                        transformFreeform, transformSnap, if (controls.distort) controls.nearestCorner(px, py) else -1) else null
                selectionDownX = px
                selectionDownY = py
                val combining = selectionMode == SelectionMode.ADD || selectionMode == SelectionMode.SUBTRACT
                // Automatic: every tap starts a new area (move it with Transform).
                grabbedSelection = transforming && !combining && selection?.containsDestination(anchorX, anchorY) == true
                drawingMarquee = combining || (selectionMode == SelectionMode.REPLACE &&
                    handleDrag == null && !grabbedSelection)
                if (drawingMarquee) {
                    if (!combining) selection = null
                    marqueeDraft = null
                    lasso.clear()
                    if (selectionShape == SelectionShape.AUTOMATIC) startAuto(anchorX, anchorY, px)
                    else position(px, py)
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
                    val tapped = handleDrag == null && !grabbedSelection && !drawingMarquee &&
                        hypot(event.getX(index) - selectionDownX, event.getY(index) - selectionDownY) < 10f * density
                    position(event.getX(index), event.getY(index), final = true)
                    if (tapped) selectionTapped()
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
        settleActivePixels()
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

    /** A layer drawn alone with no mask: its isolated group raster equals its raw pixels. */
    private fun soloKey(layer: SketchLayer?): ClipGroup? =
        if (layer == null || !layer.mask.isNullOrEmpty()) null else ClipGroup(0, layer, emptyList())

    /** Before re-splitting bands, keep the outgoing active layer's pixels instead of replaying them later. */
    private fun seedActiveRaster(before: ClipBands?) {
        if (rasterGroupsDisabled || before == null || before.activeGroup.children.any { it.drawsInk() }) return
        val layer = before.middle ?: return
        val key = soloKey(layer) ?: return
        val source = current ?: return
        if (currentStrokes !== layer.strokes || currentImage !== layer.image || rasterGroups.get(key) != null) return
        val w = source.bitmap.width
        val h = source.bitmap.height
        rasterGroups.admit(key, key.rasterCacheScore(), w.toLong() * h * 4) {
            val copy = try { Buffer(w, h) } catch (_: OutOfMemoryError) {
                rasterGroups.clear()
                rasterGroupsDisabled = true
                return@admit null
            }
            copy.bitmap.density = source.bitmap.density
            copy.canvas.drawBitmap(source.bitmap, 0f, 0f, checkpointCopyPaint)
            copy to copy.bitmap.allocationByteCount.toLong()
        }
    }

    /** Fill the active bitmap from a cached raster when the layer was already rendered in a band. */
    private fun restoreActiveRaster(middle: Buffer, layer: SketchLayer?): Boolean {
        val key = soloKey(layer) ?: return false
        val raster = rasterGroups.get(key) ?: return false
        if (raster.bitmap.width != middle.bitmap.width || raster.bitmap.height != middle.bitmap.height) return false
        middle.canvas.drawBitmap(raster.bitmap, 0f, 0f, checkpointCopyPaint)
        rasterGroupHits++
        return true
    }

    /** Cached isolated raster for a group (base opacity 100), rendered once on a miss. */
    private fun groupRaster(group: ClipGroup, w: Int, h: Int, density: Int, workspace: ComposeBuffers): Buffer? {
        rasterGroups.get(group)?.let { rasterGroupHits++; return it }
        if (rasterGroupsDisabled) return null
        return rasterGroups.admit(group, group.rasterCacheScore(), w.toLong() * h * 4) {
            val scratch = try { Buffer(w, h) } catch (_: OutOfMemoryError) {
                rasterGroups.clear()
                rasterGroupsDisabled = true
                return@admit null
            }
            scratch.bitmap.density = density
            try {
                clipWork(scratch.canvas)
                bandReplay.compositeGroup(group.copy(base = group.base.copy(opacity = 100)), scratch, workspace)
                scratch to scratch.bitmap.allocationByteCount.toLong()
            } catch (_: OutOfMemoryError) {
                scratch.bitmap.recycle()
                rasterGroups.clear()
                rasterGroupsDisabled = true
                null
            }
        }
    }

    /** Every group as its own raster for the GPU stack, or null to fall back to a CPU-merged band. */
    private fun stackRasters(groups: List<ClipGroup>, w: Int, h: Int, density: Int,
                             workspace: ComposeBuffers): List<StackItem>? {
        if (!gpuStack || rasterGroupsDisabled) return null
        val out = ArrayList<StackItem>(groups.size)
        for (group in groups) {
            val raster = groupRaster(group, w, h, density, workspace) ?: return null
            out += StackItem(raster.bitmap, layerAlpha(group.base.opacity))
        }
        return out
    }

    private fun drawStack(canvas: Canvas, items: List<StackItem>) {
        for (item in items) {
            stackPaint.alpha = item.alpha
            canvas.drawBitmap(item.bitmap, null, displayBounds, stackPaint)
        }
    }

    private fun drawEditorGroup(group: ClipGroup, target: Buffer, workspace: ComposeBuffers) {
        val raster = if (captureRasterGroups) groupRaster(group, target.bitmap.width, target.bitmap.height,
            target.bitmap.density, workspace) else rasterGroups.get(group)
        if (raster == null) {
            bandReplay.compositeGroup(group, target, workspace)
        } else {
            rasterGroupPaint.alpha = layerAlpha(group.base.opacity)
            target.canvas.drawBitmap(raster.bitmap, 0f, 0f, rasterGroupPaint)
        }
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

    /**
     * Memory warning from the system. Layer rasters that the stack is drawing stay alive through the
     * plan anyway, so dropping them frees nothing and forces a slow re-render: keep those, release the rest.
     */
    fun trimMemory(level: Int) {
        noteRasterEvent("system memory warning $level")
        releaseLowerCheckpoint()
        upperCheckpoint = null
        upperCheckpointGroups = emptyList()
        rasterGroups.clear()
        if (layerStack != null) layerRasters.retain(history.state.layers) else layerRasters.clear()
    }

    fun readbackSummary(): String =
        "Active layer read-back: $readbacksAsync in background, $readbacksSettled waited for, " +
            "$readbacksDropped not needed"

    fun rasterEventSummary(): String =
        (if (rasterEvents.isEmpty()) "Raster cache resets: none"
        else "Raster cache resets: " + rasterEvents.entries.joinToString(", ") { "${it.key} ×${it.value}" }) +
            "\n" + rasterMemorySummary()

    /** Layer raster memory: used of the budget, how much cropping saved, and the layer limit it allows. */
    fun rasterMemorySummary(): String {
        val mb = 1024 * 1024
        return "Layer rasters: ${layerRasters.bytes / mb} of ${layerRasters.capacity / mb} MB in ${layerRasters.size} · " +
            "cropping saved ${rasterBytesSaved / mb} MB · layer limit ${history.layerLimit} (full-canvas limit $baseLayerLimit)" +
            "\n" + history.memorySummary() + "\nJava heap: ${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / mb} " +
            "of ${Runtime.getRuntime().maxMemory() / mb} MB"
    }

    fun releaseRenderCheckpoints() {
        releaseLowerCheckpoint()
        upperCheckpoint?.bitmap?.recycle()
        upperCheckpoint = null
        upperCheckpointGroups = emptyList()
        rasterGroups.clear()
        rasterGroupsDisabled = false
        layerRasters.clear()
        layerRastersDisabled = false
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
        if (gpuStack) return // the GPU stack never reads a merged lower band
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
        if (now.grouped && !now.activeIsBase && now.base.shown && now.base.hasPixels()) {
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
        .sumOf { it.bitmap.allocationByteCount.toLong() } + lowerCheckpointBytes() + upperCheckpointBytes() + rasterGroups.bytes +
        layerRasters.bytes

    private fun lowerCheckpointBytes() = lowerCheckpoint?.bitmap?.allocationByteCount?.toLong() ?: 0L
    private fun upperCheckpointBytes() = upperCheckpoint?.bitmap?.allocationByteCount?.toLong() ?: 0L

    private fun mib(bytes: Long) = String.format(Locale.US, "%.1f MiB", bytes / 1048576.0)

    fun renderBufferSummary(): String = "GPU composite: " + (if (compositePlan != null)
        "${chunkNodes.size} cached chunks · ${compositeItems.count { it is StackGroup }} live groups · " +
            "chunks merged $compositeRebuilds× · restored after background $compositeRestores×" else "off") + "\n" +
        "Layer stack: " + (layerStack?.let { "${it.sumOf { g -> g.layerCount() }} layers in ${it.size} groups · ${layerRasters.size} rasters" } ?: "off") + "\n" +
        "GPU bands: " + (if (belowStack != null || aboveStack != null)
        "${belowStack?.size ?: 0} below · ${aboveStack?.size ?: 0} above" else "off") + "\n" +
        "Render buffers: ${mib(residentBufferBytes())} · " +
        "Last rebuild scratch: ${mib(lastRenderMemory?.scratchBytes ?: 0L)}"

    fun renderMemoryDetails(): String = buildString {
        append(rasterMemorySummary()).append("\n\n")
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
        append("\nScratch shows the first request per buffer, or largest bounded layer if no full layer was needed. It excludes other app or GPU memory.")
    }

    /** Other layers whose screen raster (or mask raster) is not cached and would have to be replayed. */
    private fun missingRasters(): Int {
        val s = history.state
        return s.layers.withIndex().count { (i, l) ->
            i != s.active && l.shown && l.drawsInk() && (layerRasters.get(l.strokes, l.image) == null ||
                l.mask?.takeIf { it.isNotEmpty() }?.let { m -> layerRasters.get(m, MaskKey) == null } == true)
        }
    }

    private fun rebuild(action: String = "Rebuild", projectOpen: Boolean = false,
                        measurePhases: Boolean = false, allowAsync: Boolean = true): LayerRebuildTiming? {
        // A pending read-back is settled only if this rebuild edits the live pixels (see below).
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
        if (rasterGroups.size != 0) rasterGroups.retain(clipGroups(history.state.layers))
        rasterGroupHits = 0
        // No extra capture on project open, stroke, zoom or Undo/Redo.
        captureRasterGroups = true
        // The band seed is only for the fallback pipeline; with the layer stack it is a wasted full copy.
        if (!layerStackMode || layerRastersDisabled) seedActiveRaster(before)
        var activeKind = "keep"
        var belowReused = 0
        var aboveReused = 0
        // Layers that must be replayed (Undo of a merge or filter brings back layers with no raster) are drawn
        // off the UI thread, the way a project opens: replaying them here froze the screen on the tablet (ANR).
        val loadsAsync = allowAsync && !projectOpen && !loadingLayers && layerStackMode && !layerRastersDisabled &&
            missingRasters() > 0
        if (loadsAsync) startLoading()
        layerRasters.hits = 0
        ComposeBuffers(w, h).use { workspace ->
            mark(1)
            val density = middle.bitmap.density
            val stack = prepareLayerStack(density)
            layerStack = stack
            if (stack != null) {
                // The layer stack replaces every merged band and clip companion.
                low = null; high = null; belowStack = null; aboveStack = null
                clipUnderlay = null; clipOverlay = null
                rasterGroups.clear()
                belowReused = now.below.size
                aboveReused = now.above.size
                mark(2); mark(3); mark(4)
            } else {
            belowStack = stackRasters(now.below, w, h, density, workspace)
            if (belowStack != null) {
                low = null
                belowReused = now.below.size
            } else if (now.below.isEmpty()) low = null
            else {
                val original = low
                val target = original ?: Buffer(w, h).also { low = it }
                if (original == null || before == null || !sameClipGroups(before.below, now.below)) {
                    val previous = if (original != null) before?.below.orEmpty() else emptyList()
                    belowReused = updateLowerBand(target, previous, now.below, workspace)
                } else belowReused = now.below.size
            }
            mark(2)
            aboveStack = stackRasters(now.above, w, h, density, workspace)
            if (aboveStack != null) {
                high = null
                aboveReused = now.above.size
            } else if (now.above.isEmpty()) high = null
            else {
                val original = high
                val target = original ?: Buffer(w, h).also { high = it }
                aboveReused = updateUpperBand(target,
                    if (original == null) emptyList() else before?.above.orEmpty(), now.above, workspace)
            }
            mark(3)
            prepareClipCompanions(now, before, middle, workspace)
            mark(4)
            }
            val strokes = now.middle?.strokes.orEmpty()
            // drawCurrent already gates visibility; keep the raw pixels alive while hidden.
            val visible = history.state.layer.shown
            val replay = if (visible && currentImage !== history.state.layer.image) ActiveReplay.Full
                else planActiveReplay(currentStrokes, strokes, visible)
            when (replay) {
                // A different layer replaces the live pixels: the old ones are still cached on the GPU,
                // so an unfinished read-back is simply dropped. Edits of the same layer need it first.
                ActiveReplay.Full -> cancelReadback()
                ActiveReplay.Keep -> Unit
                else -> settleActivePixels()
            }
            when (replay) {
                ActiveReplay.Keep -> Unit
                ActiveReplay.Full -> activeKind = when {
                    restoreFromLayerRaster(middle, now.middle) -> if (activeStandIn != null) "gpu" else "copy"
                    restoreActiveRaster(middle, now.middle) -> "group copy"
                    else -> { renderMiddle(middle, now.middle); "replay" }
                }
                is ActiveReplay.Repair -> { activeKind = "repair"; repairMiddle(now.middle, replay.removed.bounds) }
                is ActiveReplay.Append -> {
                    activeKind = "append"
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
        captureRasterGroups = false
        rendered = now
        if (loadsAsync) {
            if (pendingRasters.isEmpty()) post { endLoading() } else layerLoadProgress(0, loadTotal, 0L)
        }
        invalidate()
        return times?.let {
            LayerRebuildTiming(it[2] - it[1], it[3] - it[2], it[5] - it[4],
                (it[1] - it[0]) + (it[4] - it[3]), belowReused, now.below.size,
                aboveReused, now.above.size,
                if (layerStack != null) layerRasters.hits else rasterGroupHits,
                if (layerStack != null) layerRasters.size else rasterGroups.size, activeKind)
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
            else repairMiddle(history.state.layer, pendingBounds(uncommitted))
        }
        removeCallbacks(quickShapeHold)
        resetShape()
        postInvalidateOnAnimation()
    }

    fun snapshot(): Sketch? {
        finishStroke()
        if (docWidth == 0f) return null
        return Sketch(docWidth, docHeight, history.state.layers, history.state.active, savedSelections)
    }

    /** End the editor session without retaining the open project behind Gallery. */
    fun closeSketch() {
        readbackToken++
        activeStandIn = null
        compositePlan = null
        compositeKey = null
        compositeItems = emptyList()
        chunkNodes = HashMap()
        cancelLoading()
        cancelBake()
        bakeBlocked = false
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
        savedSelections = emptyList()
        docWidth = 0f
        docHeight = 0f
        documentBounds.setEmpty()
        workBounds.setEmpty()
        displayBounds.setEmpty()
        // Drop display refcounts rather than explicitly recycling bitmaps while
        // a hardware display list may still be using them.
        low = null
        belowStack = null
        layerStack = null
        layerRasters.clear()
        current = null
        high = null
        aboveStack = null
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

    /** Something is mid-way (a stroke, merge, smudge save, filter or selection): not the moment to snapshot. */
    val editInProgress get() = pending != null || merging || smudgePending > 0 || adjust != null || selecting

    fun openSketch(sketch: Sketch, measurePhases: Boolean = false,
                   allowRetainedCanvas: Boolean = false, diskBitmap: Bitmap? = null): CanvasOpenResult {
        activeClip = null
        cancelLowerWarmup()
        cancelBake()
        bakeBlocked = false
        val retained = retainOpenLayerState(sketch, docWidth, docHeight, history.state,
            allowRetainedCanvas && current != null && rendered != null && pending == null)
        if (retained == null) {
            lastWarmup = "not started"
            rasterEvents.clear()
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
        savedSelections = sketch.savedSelections.filter { it.valid(sketch.width.toInt(), sketch.height.toInt()) }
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
        startLoading()
        val phases = rebuild("Project open", projectOpen = true, measurePhases = measurePhases)
        if (pendingRasters.isEmpty()) post { endLoading() }
        else layerLoadProgress(0, loadTotal, 0L)
        afterHistoryChange()
        return CanvasOpenResult(phases, reused, diskUsed)
    }

    private inline fun change(action: () -> Boolean): Boolean {
        cancelLowerWarmup()
        finishStroke()
        if (!action()) return false
        rebuild()
        afterHistoryChange()
        return true
    }

    fun selectLayer(index: Int): LayerRebuildTiming? {
        cancelAdjust()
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
        if (create && history.addMask()) { rebuild(); afterHistoryChange() }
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
        afterHistoryChange()
        return timing
    }
    fun previewLayerOpacity(percent: Int?) {
        layerOpacityDraft = percent
        postInvalidateOnAnimation()
    }
    fun setLayerOpacity(percent: Int) = change { history.setOpacity(percent) }
    fun setLayerBlend(blend: LayerBlend) = change { history.setBlend(blend) }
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
    fun moveLayersTo(first: Int, end: Int, below: Int, group: LayerGroup?, setGroup: Boolean) =
        historyStep { history.moveTo(first, end, below, group, setGroup) }
    fun moveLayerUnits(ranges: List<IntRange>, below: Int, group: LayerGroup?, setGroup: Boolean) =
        historyStep { history.moveUnits(ranges, below, group, setGroup) }
    fun layerBlocks(indices: Collection<Int>) = history.blocksOf(indices)
    fun groupLayers(indices: Collection<Int>) = historyStep { history.groupLayers(indices) }
    fun deleteLayers(indices: Collection<Int>) = historyStep { history.deleteLayers(indices) }

    /** True when the layer at [index] can merge into the one below: same folder, and an unclipped
     *  layer never merges into a clipped one (its pixels would be cut to that base). */
    fun canMergeDown(index: Int): Boolean {
        val layers = history.state.layers
        val upper = layers.getOrNull(index) ?: return false
        val lower = layers.getOrNull(index - 1) ?: return false
        return upper.group?.id == lower.group?.id && (upper.clipped || !lower.clipped)
    }

    /**
     * Text as a new picture layer: [text] laid out (with Arabic and mixed-direction shaping) at
     * [sizeFraction] of the canvas height, centred, in [color]. Move or scale it with Transform.
     */
    /** While a text layer is edited its old picture is hidden; the draft shows the new text in its place. */
    var editingTextLayer = -1
        set(value) { field = value; invalidate() }

    /**
     * Render [draft] and either add it as a new text layer or, with [edit] (a layer index), replace that
     * layer's text. The layer keeps [spec], so it can be edited again.
     */
    fun addTextLayer(draft: TextDraft, spec: TextSpec, edit: Int = -1, done: (String) -> Unit) {
        val text = draft.text
        val style = draft.style
        val color = draft.color()
        val cx = draft.cx
        val cy = draft.cy
        if (merging || smudgePending > 0 || adjust != null || docWidth == 0f) return done("Busy, try again in a moment")
        finishStroke()
        if (edit < 0 && history.state.layers.size >= history.layerLimit) return done("Layer limit reached")
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        merging = true
        mergeExecutor.execute {
            var raster: Bitmap? = null
            val image = try {
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val layout = buildTextLayout(text, style, color, w, h)
                    val c = Canvas(bitmap)
                    c.translate(cx - layout.width / 2f, cy - layout.height / 2f)
                    layout.draw(c)
                    val px = IntArray(w * h)
                    bitmap.getPixels(px, 0, w, 0, 0, w, h)
                    if (rasterW > 0 && rasterH > 0) raster = runCatching {
                        Bitmap.createScaledBitmap(bitmap, rasterW, rasterH, true)
                    }.getOrNull()
                    LayerImage.fromPixels(px, w, h)
                } finally { bitmap.recycle() }
            } catch (_: OutOfMemoryError) { null }
            post {
                merging = false
                if (image == null) { raster?.recycle(); return@post done("Not enough memory for the text") }
                val strokes = emptyList<Stroke>()
                val ok = if (edit >= 0) change {
                    history.replaceText(edit, image, spec).also { made -> if (made) raster?.let { seedFillRaster(strokes, image, it) } }
                } else historyStep {
                    history.addPictureLayer(text, image, spec).also { added -> if (added) raster?.let { seedFillRaster(strokes, image, it) } }
                }
                raster?.recycle()
                editingTextLayer = -1
                done(when {
                    !ok -> "Could not ${if (edit >= 0) "change" else "add"} the text layer"
                    edit >= 0 -> "Text changed · edit it again from Actions or the layer menu"
                    else -> "Text added as a new layer · edit it from Actions or the layer menu"
                })
            }
        }
    }

    /**
     * [photo] as a new picture layer above the active one: fitted inside the canvas (never enlarged)
     * and centred, for reference or tracing. The caller then opens Transform on it.
     */
    fun addPhotoLayer(photo: Bitmap, name: String, done: (Boolean, String) -> Unit) {
        if (merging || smudgePending > 0 || adjust != null || docWidth == 0f) { photo.recycle(); return done(false, "Busy, try again in a moment") }
        finishStroke()
        if (history.state.layers.size >= history.layerLimit) { photo.recycle(); return done(false, "Layer limit reached") }
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        merging = true
        mergeExecutor.execute {
            var raster: Bitmap? = null
            val image = try {
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val k = minOf(1f, w / photo.width.toFloat(), h / photo.height.toFloat())
                    val dw = photo.width * k
                    val dh = photo.height * k
                    val left = (w - dw) / 2f
                    val top = (h - dh) / 2f
                    Canvas(bitmap).drawBitmap(photo, null, RectF(left, top, left + dw, top + dh),
                        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                    val px = IntArray(w * h)
                    bitmap.getPixels(px, 0, w, 0, 0, w, h)
                    if (rasterW > 0 && rasterH > 0) raster = runCatching {
                        Bitmap.createScaledBitmap(bitmap, rasterW, rasterH, true)
                    }.getOrNull()
                    LayerImage.fromPixels(px, w, h)
                } finally { bitmap.recycle(); photo.recycle() }
            } catch (_: OutOfMemoryError) { null }
            post {
                merging = false
                if (image == null) { raster?.recycle(); return@post done(false, "Not enough memory for the photo") }
                val strokes = emptyList<Stroke>()
                val ok = historyStep {
                    history.addPictureLayer(name, image).also { added -> if (added) raster?.let { seedFillRaster(strokes, image, it) } }
                }
                raster?.recycle()
                done(ok, if (ok) "Photo added as a new layer" else "Could not add the photo (layer or memory limit)")
            }
        }
    }

    /**
     * Actions → Create layer from canvas: everything visible now (layers, folders, blend modes; not the
     * background color) as one new layer on top. The layers it came from stay as they are.
     */
    fun addCanvasLayer(done: (String) -> Unit) {
        if (merging || smudgePending > 0 || adjust != null || docWidth == 0f) return done("Busy, try again in a moment")
        finishStroke()
        val state = history.state
        if (state.layers.size >= history.layerLimit) return done("Layer limit reached")
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val docW = docWidth
        val docH = docHeight
        val layers = state.layers
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        merging = true
        bakingPaused = true
        val started = SystemClock.uptimeMillis()
        mergeExecutor.execute {
            var raster: Bitmap? = null
            var drawMs = 0L
            var pngMs = 0L
            val image = try {
                // Without folders, the merge path draws it: layers in row bands on all cores, baked
                // layers read as pixels. Hidden layers are left out, and a hidden clipping base takes
                // its clipped layers with it. Folders use the exporter's (slower, exact) drawing.
                val prepared: List<SketchLayer>? = if (layers.any { it.group != null }) null else buildList<SketchLayer> {
                    var i = 0
                    while (i < layers.size) {
                        var j = i + 1
                        while (j < layers.size && layers[j].clipped) j++
                        if (layers[i].visible) {
                            add(layers[i].copy(reference = false))
                            for (k in i + 1 until j) if (layers[k].visible) add(layers[k].copy(reference = false))
                        }
                        i = j
                    }
                }
                val bitmap = if (prepared != null) {
                    if (prepared.isEmpty()) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    else renderMerged(prepared, docW, docH, w, h, ::postProgress).bitmap
                } else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    renderClippedProject(Sketch(docW, docH, layers), it, 1f, null, Color.TRANSPARENT)
                }
                drawMs = SystemClock.uptimeMillis() - started
                try {
                    val px = IntArray(w * h)
                    bitmap.getPixels(px, 0, w, 0, 0, w, h)
                    if (rasterW > 0 && rasterH > 0) raster = runCatching {
                        if (rasterW == w && rasterH == h) bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        else Bitmap.createScaledBitmap(bitmap, rasterW, rasterH, true)
                    }.getOrNull()
                    val t0 = SystemClock.uptimeMillis()
                    (if (px.all { it ushr 24 == 0 }) null else LayerImage.fromPixels(px, w, h))
                        .also { pngMs = SystemClock.uptimeMillis() - t0 }
                } finally { bitmap.recycle() }
            } catch (_: OutOfMemoryError) { null } catch (_: ExportSizeException) { null }
            post {
                merging = false
                bakingPaused = false
                if (image == null) { raster?.recycle(); return@post done("Nothing to copy, or not enough memory") }
                val strokes = emptyList<Stroke>()
                val ok = historyStep {
                    history.addPictureLayer("Canvas", image, atTop = true).also { added ->
                        if (added) raster?.let { seedFillRaster(strokes, image, it) }
                    }
                }
                raster?.recycle()
                done(if (ok) "New layer from the canvas · ${SystemClock.uptimeMillis() - started} ms (draw $drawMs · png $pngMs)"
                    else "Could not add the layer (layer or memory limit)")
            }
        }
    }

    /** Layers drawn so far while merging or copying the canvas (for a progress line). */
    var mergeProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    private var lastProgressPost = 0L
    /** Called on the merge thread: passes progress to the UI at most every 100 ms. */
    private fun postProgress(done: Int, total: Int) {
        val now = SystemClock.uptimeMillis()
        if (done < total && now - lastProgressPost < 100) return
        lastProgressPost = now
        post { if (merging) mergeProgress(done, total) }
    }

    var merging = false
        private set
    private val mergeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Merge layers into one picture layer where the lowest was. Merge Down ([down]) keeps the lower
     * layer's opacity, blend mode and clipping and bakes the upper layer onto it; merging a selection
     * (whole clipping groups) bakes everything as it looks into a Normal, 100% layer.
     */
    fun mergeLayers(indices: Collection<Int>, down: Boolean, done: (String) -> Unit) {
        if (merging || smudgePending > 0 || adjust != null) return done("Busy, try again in a moment")
        cancelLowerWarmup()
        finishStroke()
        val state = history.state
        val set = (if (down) indices.toList() else history.blocksOf(indices).flatMap { it.toList() })
            .filter { it in state.layers.indices }.distinct().sorted()
        if (set.size < 2) return done("Choose at least two layers")
        val sources = set.map { state.layers[it] }
        val inSet = set.toHashSet()
        val render = set.mapIndexed { k, i ->
            val layer = state.layers[i]
            var base = i
            while (base > 0 && state.layers[base].clipped) base--
            // A clipped layer stays clipped only to a base that is merged with it; the result is
            // clipped to an outside base again (Merge Down keeps the lower layer's clipping).
            var copy = layer.copy(visible = true, group = null, reference = false,
                clipped = k > 0 && layer.clipped && base != i && base in inSet)
            if (k == 0 && down) copy = copy.copy(opacity = 100, blend = LayerBlend.NORMAL)
            copy
        }
        val bottom = sources[0]
        // Plain layers merge without drawing: the upper strokes simply continue the lower layer's.
        // Only when that looks identical: no masks, the bottom keeps its style (Merge Down) or is
        // already Normal 100%, and every layer above is Normal, 100%, unclipped, no picture, and has
        // nothing that erases, is alpha-locked or moves pixels.
        fun plainAbove(l: SketchLayer) = l.blend == LayerBlend.NORMAL && l.opacity == 100 && !l.clipped &&
            l.mask == null && l.image == null &&
            l.strokes.none { it.erase || it.alphaLocked || it.selection != null }
        val bottomOk = bottom.mask == null &&
            (down || (bottom.blend == LayerBlend.NORMAL && bottom.opacity == 100 && !bottom.clipped))
        if (bottomOk && sources.drop(1).all(::plainAbove)) {
            val t0 = SystemClock.uptimeMillis()
            val result = bottom.copy(strokes = sources.flatMap { it.strokes }, visible = true)
            val ok = historyStep { history.mergeLayers(set, result) }
            return done(if (ok) "Merged ${set.size} layers · ${SystemClock.uptimeMillis() - t0} ms (strokes kept)"
                else "These layers can't be merged")
        }
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        merging = true
        bakingPaused = true
        val started = SystemClock.uptimeMillis()
        val rasterW = current?.bitmap?.width ?: 0
        val rasterH = current?.bitmap?.height ?: 0
        val docW = docWidth
        val docH = docHeight
        mergeExecutor.execute {
            var timing = ""
            var raster: Bitmap? = null
            var rasterStart = 0L
            val image = try {
                val merged = renderMerged(render, docW, docH, w, h, ::postProgress)
                val bitmap = merged.bitmap
                try {
                    val t0 = SystemClock.uptimeMillis()
                    val px = IntArray(w * h)
                    bitmap.getPixels(px, 0, w, 0, 0, w, h)
                    val tiled = LayerImage.fromPixels(px, w, h)
                    val pngMs = SystemClock.uptimeMillis() - t0
                    // The screen raster comes from these pixels, so the new layer shows without decoding.
                    rasterStart = SystemClock.uptimeMillis()
                    if (rasterW > 0 && rasterH > 0) raster = runCatching {
                        if (rasterW == w && rasterH == h) bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        else Bitmap.createScaledBitmap(bitmap, rasterW, rasterH, true)
                    }.getOrNull()
                    timing = "layers ${merged.drawMs} (waiting ${merged.waitMs}) · png $pngMs · ${merged.workers} at once"
                    tiled
                } finally { bitmap.recycle() }
            } catch (_: OutOfMemoryError) { null } catch (_: ExportSizeException) { null }
            if (rasterStart > 0) timing += " · screen ${SystemClock.uptimeMillis() - rasterStart}"
            val queued = SystemClock.uptimeMillis()
            post {
                merging = false
                bakingPaused = false
                val now = history.state.layers
                val same = set.all { now.getOrNull(it) === state.layers[it] } && now.size == state.layers.size
                if (image == null) { raster?.recycle(); return@post done("Not enough memory to merge these layers") }
                if (!same) { raster?.recycle(); return@post done("The layers changed; nothing merged") }
                val strokes = emptyList<Stroke>()
                val result = bottom.copy(image = image, strokes = strokes, mask = null, visible = true,
                    reference = sources.any { it.reference } && bottom.reference,
                    opacity = if (down) bottom.opacity else 100,
                    blend = if (down) bottom.blend else LayerBlend.NORMAL,
                    clipped = down && bottom.clipped)
                val applyStart = SystemClock.uptimeMillis()
                val ok = historyStep {
                    history.mergeLayers(set, result).also { merged -> if (merged) raster?.let { seedFillRaster(strokes, image, it) } }
                }
                timing += " · UI wait ${applyStart - queued} · apply ${SystemClock.uptimeMillis() - applyStart}"
                raster?.recycle()
                done(if (ok) "Merged ${set.size} layers · ${SystemClock.uptimeMillis() - started} ms ($timing)"
                    else "These layers can't be merged (too much picture data)")
            }
        }
    }
    fun newGroup() = change { history.newGroup() }
    fun leaveGroup() = historyStep { history.leaveGroup() }
    fun renameGroup(id: Int, name: String) = change { history.renameGroup(id, name) }
    fun ungroup(id: Int) = change { history.ungroup(id) }
    fun deleteGroup(id: Int) = historyStep { history.deleteGroup(id) }
    fun toggleGroup(id: Int): LayerRebuildTiming? {
        cancelLowerWarmup()
        finishStroke()
        if (!history.toggleGroup(id)) return null
        val shown = history.state.layers.firstOrNull { it.group?.id == id }?.group?.visible == true
        val timing = rebuild(if (shown) "Group shown" else "Group hidden", measurePhases = true)
        afterHistoryChange()
        return timing
    }
    fun undo(): Boolean {
        // Undo while editing a shape takes the shape away (Redo brings back the shape as it was).
        if (shapeEditing) {
            shapeEditing = false
            editNodes = null
            liveStroke?.bitmap?.eraseColor(Color.TRANSPARENT)
            cancelPending()
            shapeEditState(0)
            return true
        }
        if (lastShape != null && !shapeUndoInternal) { lastShape = null; shapeEditState(0) }
        if (smudgePending > 0 || warp != null || (selecting && selection?.moved == true)) return false
        cancelAdjust()
        return historyStep { history.undo() }.also { dropInvalidSelection() }
    }
    fun redo(): Boolean {
        if (shapeEditing) return false
        if (lastShape != null) { lastShape = null; shapeEditState(0) }
        if (smudgePending > 0 || warp != null || (selecting && selection?.moved == true)) return false
        cancelAdjust()
        return historyStep { history.redo() }.also { dropInvalidSelection() }
    }

    /** After undo or redo the canvas may have a different size: a selection that no longer fits goes. */
    private fun dropInvalidSelection() {
        val w = docWidth.toInt(); val h = docHeight.toInt()
        if (selection?.valid(w, h) == false) { selection = null; selectionChanged() }
    }

    // ---- Smudge: drag paint around on the active layer. Shown at once on screen; each stroke is then
    // redone on the full-size layer in the background and saved as one undo step. ----
    var smudging = false
        private set
    /** Strokes still being saved; other edits wait for them. */
    var smudgePending = 0
        private set
    var smudgeStatus: (String) -> Unit = {}
    private var smudger: Smudger? = null
    /** The smudge brush's stamp (null: soft round), kept for the full-size replay of the stroke. */
    private var smudgeShape: SmudgeShape? = null
    private val smudgeShapes = HashMap<StampShape, SmudgeShape>()

    private fun smudgeShapeOf(tip: BrushTip): SmudgeShape? {
        val shape = tip.def?.shape ?: return null
        return smudgeShapes.getOrPut(shape) {
            val stamp = BrushStamps.stamp(shape)
            val side = stamp.width
            val px = IntArray(side * stamp.height)
            stamp.getPixels(px, 0, side, 0, 0, side, stamp.height)
            SmudgeShape.of(side, px)
        }
    }
    private var smudgeDabs = ArrayList<SmudgeDab>()
    private var smudgeRadiusDoc = 0f
    private var smudgeLastX = 0f
    private var smudgeLastY = 0f
    private val smudgeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Full-size pixels the saved smudges are applied to, kept from stroke to stroke. */
    private var smudgeDoc: IntArray? = null
    private var smudgeDocFor: SketchLayer? = null
    private val smudgeQueued = java.util.concurrent.atomic.AtomicInteger()

    fun setSmudge(on: Boolean) {
        if (on == smudging) return
        finishStroke()
        smudging = on
        invalidate()
    }

    private fun smudgeTouch(event: MotionEvent): Boolean? {
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> { endSmudgeStroke(); return null }
            MotionEvent.ACTION_DOWN -> {
                val state = history.state
                if (!state.layer.shown || maskShade != null || selecting || loadingLayers) return true
                settleActivePixels()
                val target = current ?: return true
                if (smudgePending > 0 && smudgeDocFor == null) return true
                val ratio = target.bitmap.width / docWidth
                // The brush size, in canvas pixels like the other brushes.
                smudgeRadiusDoc = (brushSettings.diameter / 2f).coerceAtLeast(2f)
                smudgeShape = smudgeShapeOf(selectedTip)
                smudger = Smudger(smudgeRadiusDoc * ratio, smudgeShape)
                smudgeDabs = ArrayList()
                val x = viewport.documentX(event.x, event.y); val y = viewport.documentY(event.x, event.y)
                smudgeLastX = x; smudgeLastY = y
                smudgeAt(x, y, pressureOf(event))
            }
            MotionEvent.ACTION_MOVE -> {
                if (smudger == null) return true
                val x = viewport.documentX(event.x, event.y); val y = viewport.documentY(event.x, event.y)
                val step = smudgeSpacing(smudgeRadiusDoc)
                val d = distance(smudgeLastX, smudgeLastY, x, y)
                if (d < step) return true
                val n = (d / step).toInt().coerceIn(1, 200)
                val p = pressureOf(event)
                for (k in 1..n) {
                    val t = k / n.toFloat()
                    smudgeAt(smudgeLastX + (x - smudgeLastX) * t, smudgeLastY + (y - smudgeLastY) * t, p)
                }
                smudgeLastX = x; smudgeLastY = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endSmudgeStroke()
        }
        return true
    }

    private fun pressureOf(event: MotionEvent) =
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) pressureCurve.map(event.pressure).coerceIn(.05f, 1f) else 1f

    /** One dab on screen now, and recorded for the full-size redo. */
    private fun smudgeAt(x: Float, y: Float, pressure: Float) {
        val target = current ?: return
        val smudge = smudger ?: return
        val strength = brushSettings.opacity / 100f * pressure
        smudgeDabs += SmudgeDab(x, y, strength)
        val bmp = target.bitmap
        val ratio = bmp.width / docWidth
        val r = smudgeRadiusDoc * ratio
        val cx = x * ratio; val cy = y * ratio
        // Work on just the area around the dab.
        val x0 = (cx - r - 2).toInt().coerceIn(0, bmp.width); val y0 = (cy - r - 2).toInt().coerceIn(0, bmp.height)
        val x1 = (cx + r + 3).toInt().coerceIn(0, bmp.width); val y1 = (cy + r + 3).toInt().coerceIn(0, bmp.height)
        val w = x1 - x0; val h = y1 - y0
        if (w <= 0 || h <= 0) return
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, x0, y0, w, h)
        val limit = clipNow
        val before = if (limit != null) px.copyOf() else null
        premultiplyPixels(px)
        smudge.dab(px, w, h, cx - x0, cy - y0, strength)
        unpremultiplyPixels(px)
        if (limit != null && before != null) {
            // Inside a selection: the smudge may pull paint in from outside, but only changes what is inside.
            if (smudgeCoverFor !== limit || smudgeCover?.w != bmp.width || smudgeCover?.h != bmp.height) {
                smudgeCoverFor = limit
                smudgeCover = clipCoverage(limit, bmp.width, bmp.height, ratio)
            }
            val cover = smudgeCover
            for (yy in 0 until h) for (xx in 0 until w) {
                val i = yy * w + xx
                px[i] = keepInside(before[i], px[i], cover?.at(x0 + xx, y0 + yy) ?: 0)
            }
        }
        if (history.state.layer.alphaLock) {
            val orig = IntArray(w * h)
            bmp.getPixels(orig, 0, w, x0, y0, w, h)
            for (i in px.indices) { val a = orig[i] ushr 24; px[i] = if (a == 0) 0 else (px[i] and 0xffffff) or (a shl 24) }
        }
        bmp.setPixels(px, 0, w, x0, y0, w, h)
        invalidate()
    }

    private fun endSmudgeStroke() {
        val dabs = smudgeDabs
        smudger = null
        smudgeDabs = ArrayList()
        if (dabs.size < 2) return
        val state = history.state
        val index = state.active
        val source = state.layer
        val w = docWidth.toInt(); val h = docHeight.toInt()
        val radius = smudgeRadiusDoc
        val alphaLock = source.alphaLock
        val smudgeClip = clipNow
        val shape = smudgeShape
        val cached = fillPixels?.takeIf { it.strokes === source.strokes && it.image === source.image && it.pixels.size == w * h }
        val chainStart = smudgeDocFor === source && smudgeDoc != null
        if (smudgePending == 0 && !chainStart) { smudgeDoc = null; smudgeDocFor = null }
        smudgePending++
        smudgeQueued.incrementAndGet()
        smudgeStatus("Saving smudge…")
        smudgeExecutor.execute {
            val started = SystemClock.uptimeMillis()
            val image = try {
                val px = smudgeDoc ?: (cached?.pixels ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).let { b ->
                    drawVectorLayer(Canvas(b), source.copy(mask = null), StrokeInk(), 1f, 0f, 0f,
                        isolated = b, documentWidth = w, documentHeight = h)
                    IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h); b.recycle() }
                })
                smudgeDoc = px
                replaySmudge(px, w, h, radius, dabs, alphaLock, smudgeClip, shape)
                // Strokes made in quick succession are saved together: only the last one writes the file.
                if (smudgeQueued.get() > 1) null else LayerImage.fromPixels(px, w, h, source.image)
            } catch (_: OutOfMemoryError) { null }
            val skipped = smudgeQueued.decrementAndGet() > 0
            val ms = SystemClock.uptimeMillis() - started
            post {
                smudgePending--
                if (skipped && image == null) return@post
                val layer = history.state.layers.getOrNull(index)
                if (image != null && layer != null) {
                    val strokes = emptyList<Stroke>()
                    // The screen already shows the result: keep it as the layer's raster instead of decoding.
                    val shown = if (index == history.state.active && smudgePending == 0)
                        current?.bitmap?.copy(Bitmap.Config.ARGB_8888, false) else null
                    change {
                        history.fillLayer(index, image, strokes).also { ok ->
                            if (ok) shown?.let { seedFillRaster(strokes, image, it) }
                        }
                    }
                    shown?.recycle()
                    smudgeDocFor = history.state.layers.getOrNull(index)
                    smudgeDoc?.let { fillPixels = FillPixels(strokes, image, it) }
                    if (smudgePending == 0) smudgeStatus("Smudge · saved in $ms ms")
                } else {
                    smudgeDoc = null
                    smudgeDocFor = null
                    if (smudgePending == 0) { rebuild("Smudge dropped"); smudgeStatus("Smudge could not be saved") }
                }
            }
        }
    }

    // ---- Adjustments: a live preview of the active layer, applied to its full-size pixels on Apply. ----
    private class AdjustSession(val kind: AdjustKind, val index: Int, val source: SketchLayer, val base: Bitmap) {
        var params = AdjustParams(kind)
        var preview: Bitmap? = null
        var filter: ColorMatrixColorFilter? = null
        var comparing = false
        var pencil = false
        var pencilMask: Bitmap? = null
        /** The kept selection: the adjustment only changes what is inside it. */
        var clip: SelectionMove? = null
        var clipMask: Bitmap? = null
        var pencilPainted = false
        @Volatile var token = 0
        @Volatile var cancelled = false
        /** The layer at full size, drawn in the background while the artist sets the values. */
        var full: java.util.concurrent.Future<Bitmap?>? = null
    }
    private var adjust: AdjustSession? = null
    private val fullRenderExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "adjust-full").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    /** Stops a background full-size render and frees its picture whenever it finishes. */
    private fun dropFull(a: AdjustSession) {
        val f = a.full ?: return
        a.full = null
        fullRenderExecutor.execute { runCatching { f.get() }.getOrNull()?.recycle() }
    }
    private val adjustExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val adjustPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    val adjusting get() = adjust != null
    var adjustBusy = false
        private set
    /** Horizontal drags on the canvas while adjusting: the change as a fraction of the view width. */
    var adjustDragged: (Float) -> Unit = {}
    /** The whole drag so far in view pixels (for Motion Blur's direction and length). */
    var adjustDraggedFrom: (Float, Float) -> Unit = { _, _ -> }
    /** A drag on the canvas, from where it started to where the finger is, as fractions of the canvas. */
    var adjustDragDoc: (Float, Float, Float, Float) -> Unit = { _, _, _, _ -> }
    /** A tap on the canvas while adjusting, as fractions of the canvas (for Perspective Blur's focal point). */
    var adjustTapped: (Float, Float) -> Unit = { _, _ -> }
    /** Any tap during an adjustment (on or off the canvas). */
    var adjustTap: () -> Unit = {}

    /** Start adjusting the active layer. Returns a reason when it cannot. */
    fun beginAdjust(kind: AdjustKind): String? {
        if (adjustBusy) return "Still applying the last adjustment"
        adjust?.let { if (it.kind == kind) return null; cancelAdjust() }
        if (docWidth == 0f || loadingLayers) return "The canvas is still opening"
        if (maskShade != null) return "Leave the mask first"
        if (selection != null) return "Finish the selection first"
        finishStroke()
        val state = history.state
        if (!state.layer.shown) return "Show this layer to adjust it"
        if (!state.layer.hasPixels() && kind != AdjustKind.FILL) return "This layer is empty"
        settleActivePixels()
        val base = current?.bitmap ?: return "The canvas is not ready"
        adjust = AdjustSession(kind, state.active, state.layer, base)
        clipNow?.let { c ->
            adjust!!.clip = c
            adjust!!.clipMask = clipBitmap(c, base.width, base.height, base.width / docWidth, config = Bitmap.Config.ARGB_8888)
        }
        if (kind == AdjustKind.LIQUIFY) startLiquify(adjust!!)
        if (kind == AdjustKind.CLONE) {
            adjust!!.pencil = true
            adjust!!.pencilMask = try { Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ALPHA_8) } catch (_: OutOfMemoryError) { null }
            cloneSource = null
            cloneLocked = false
        }
        bakingPaused = true
        // Apply needs the layer at full size; drawing it can take most of a second on a tablet, so it is
        // drawn now, while the values are being chosen (unless a filter just left those pixels).
        val session = adjust!!
        val w = docWidth.toInt(); val h = docHeight.toInt()
        val reusable = fillPixels?.let { it.strokes === state.layer.strokes && it.image === state.layer.image && it.pixels.size == w * h } == true
        if (!reusable && state.layer.hasPixels() && kind != AdjustKind.LIQUIFY && kind != AdjustKind.CLONE) {
            val layer = state.layer
            session.full = fullRenderExecutor.submit<Bitmap?> {
                if (session.cancelled) null else try { renderLayerFull(layer, w, h) } catch (_: OutOfMemoryError) { null }
            }
        }
        invalidate()
        return null
    }

    /** New adjustment values: HSL previews as a GPU color filter, the rest are computed in the background. */
    fun setAdjust(params: AdjustParams) {
        val a = adjust ?: return
        if (params.kind != a.kind) return
        a.params = params
        if (a.kind == AdjustKind.HSL) {
            a.filter = if (adjustIsIdentity(params)) null
                else ColorMatrixColorFilter(hslMatrix(params.hue, params.saturation, params.brightness))
            invalidate()
            return
        }
        val token = ++a.token
        if (adjustIsIdentity(params)) { a.preview?.recycle(); a.preview = null; invalidate(); return }
        val source = a.base
        val keep = a.source.alphaLock
        val scale = backingScale
        adjustExecutor.execute {
            if (a.token != token || a.cancelled) return@execute
            val out = try { processAdjust(source, params, scale, keep, preview = true) { a.token != token || a.cancelled } }
                catch (_: OutOfMemoryError) { null }
            post {
                if (out == null) return@post
                if (adjust !== a || a.token != token) { out.recycle(); return@post }
                a.preview?.recycle()
                a.preview = out
                invalidate()
            }
        }
    }

    private fun adjustIsIdentity(p: AdjustParams) = when (p.kind) {
        AdjustKind.HSL -> p.hue == 0f && p.saturation == 0f && p.brightness == 0f
        AdjustKind.CURVES -> p.lut == null
        AdjustKind.BLUR -> blurSigma(p.amount, maxOf(docWidth, docHeight)) < .3f
        AdjustKind.SHARPEN -> p.amount <= 0f
        AdjustKind.BALANCE -> p.balance?.all { it == 0f } != false
        AdjustKind.GRADIENT -> p.gradient == null || p.amount <= 0f
        AdjustKind.MOTION -> motionLength(p.amount) < 1f
        AdjustKind.PERSPECTIVE -> p.amount <= 0f
        AdjustKind.NOISE, AdjustKind.BLOOM, AdjustKind.GLITCH, AdjustKind.HALFTONE, AdjustKind.CHROMATIC -> p.amount <= 0f
        AdjustKind.LIQUIFY -> p.liquify?.touched != true
        AdjustKind.CLONE -> false
        AdjustKind.FILL -> p.fill == null || p.amount <= 0f
    }

    private val longestSide get() = maxOf(docWidth, docHeight)

    /** Motion Blur streak length in document pixels for 0..100%. */
    private fun motionLength(percent: Float): Float {
        val t = (percent / 100f).coerceIn(0f, 1f)
        return t * t * maxOf(docWidth, docHeight) * .12f
    }

    /**
     * Run a pixel operation on [source], optionally on a copy [factor] times smaller that is scaled back
     * (for wide blurs: the same look for a fraction of the work). Alpha lock keeps the original transparency.
     */
    private fun pixelOp(source: Bitmap, factor: Int, keepAlpha: Boolean,
                        op: (IntArray, Int, Int) -> Boolean): Bitmap? {
        val small = if (factor > 1) Bitmap.createScaledBitmap(source, (source.width / factor).coerceAtLeast(1),
            (source.height / factor).coerceAtLeast(1), true) else source
        val w = small.width
        val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (!op(px, w, h)) { if (small !== source) small.recycle(); return null }
        val done = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }
        if (small !== source) small.recycle()
        val out = if (factor > 1) Bitmap.createScaledBitmap(done, source.width, source.height, true).also { done.recycle() }
            else done
        if (!keepAlpha) return out
        val n = source.width * source.height
        val orig = IntArray(n)
        val got = IntArray(n)
        source.getPixels(orig, 0, source.width, 0, 0, source.width, source.height)
        out.getPixels(got, 0, out.width, 0, 0, out.width, out.height)
        for (i in 0 until n) {
            val a = orig[i] ushr 24
            got[i] = if (a == 0 || got[i] ushr 24 == 0) 0 else (got[i] and 0xffffff) or (a shl 24)
        }
        val result = if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
        result.setPixels(got, 0, result.width, 0, 0, result.width, result.height)
        return result
    }

    /** Sharpening detail size in document pixels. */
    private val sharpenSigma get() = (maxOf(docWidth, docHeight) / 1600f).coerceIn(.8f, 3f)

    /**
     * The adjustment applied to [source], a copy of the layer at [scale] (screen copy for the preview,
     * 1 for the full-size result), so the preview and the result are the same operation.
     */
    private fun processAdjust(source: Bitmap, p: AdjustParams, scale: Float, keepAlpha: Boolean,
                              preview: Boolean = false, cancelled: () -> Boolean): Bitmap? = when (p.kind) {
        AdjustKind.HSL -> Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(source, 0f, 0f, Paint().apply {
                colorFilter = ColorMatrixColorFilter(hslMatrix(p.hue, p.saturation, p.brightness))
            })
        }
        AdjustKind.BLUR -> blurBitmap(source, blurSigma(p.amount, maxOf(docWidth, docHeight)) * scale, keepAlpha, cancelled)
        AdjustKind.BALANCE -> pixelOp(source, 1, false) { px, _, _ -> p.balance?.let { colorBalance(px, it) }; true }
        AdjustKind.GRADIENT -> pixelOp(source, 1, false) { px, _, _ ->
            p.gradient?.let { gradientMap(px, it, p.amount / 100f) }; true
        }
        AdjustKind.MOTION -> {
            val length = motionLength(p.amount) * scale
            val factor = (length / 48f).toInt().coerceIn(1, 8)
            pixelOp(source, factor, keepAlpha) { px, w, h -> motionBlur(px, w, h, length / factor, p.angle, cancelled) }
        }
        AdjustKind.PERSPECTIVE -> {
            // The preview works on a smaller copy; Apply uses every pixel.
            val factor = if (preview) (maxOf(source.width, source.height) / 1024).coerceIn(1, 4) else 1
            pixelOp(source, factor, keepAlpha) { px, w, h ->
                zoomBlur(px, w, h, p.centerX * w, p.centerY * h, p.amount, cancelled)
            }
        }
        AdjustKind.NOISE -> {
            val factor = if (preview) (maxOf(source.width, source.height) / 1024).coerceIn(1, 3) else 1
            val feature = longestSide * (.004f + .2f * (p.p1 / 100f) * (p.p1 / 100f))
            pixelOp(source, factor, false) { px, w, h ->
                applyNoise(px, w, h, scale / factor, feature, 1 + (p.p2 / 100f * 6).roundToInt(), p.mode,
                    p.amount / 100f, p.seed, cancelled)
            }
        }
        AdjustKind.BLOOM -> {
            val w = source.width
            val h = source.height
            val px = IntArray(w * h)
            source.getPixels(px, 0, w, 0, 0, w, h)
            val glowBits = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            glowBits.setPixels(brightPass(px, p.p1 / 100f), 0, w, 0, 0, w, h)
            val sigma = longestSide * (.003f + .05f * (p.p2 / 100f)) * scale
            val blurred = blurBitmap(glowBits, sigma, false, cancelled)
            glowBits.recycle()
            if (blurred == null) null else {
                val glow = IntArray(w * h)
                blurred.getPixels(glow, 0, w, 0, 0, w, h)
                blurred.recycle()
                bloomCombine(px, glow, p.amount, p.p3)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }
            }
        }
        AdjustKind.GLITCH -> pixelOp(source, 1, false) { px, w, h ->
            glitch(px, w, h, p.mode, p.amount, longestSide * (.004f + .05f * p.p1 / 100f) * scale, p.seed); true
        }
        AdjustKind.HALFTONE -> {
            val factor = if (preview) (maxOf(source.width, source.height) / 1400).coerceIn(1, 2) else 1
            pixelOp(source, factor, false) { px, w, h ->
                halftone(px, w, h, p.mode, longestSide * (.003f + .03f * p.p1 / 100f) * scale / factor, p.amount / 100f); true
            }
        }
        AdjustKind.CHROMATIC -> pixelOp(source, 1, keepAlpha) { px, w, h ->
            chromatic(px, w, h, p.mode, longestSide * .025f * (p.amount / 100f) * scale, p.angle, p.centerX * w, p.centerY * h); true
        }
        AdjustKind.FILL -> p.fill?.let { f ->
            val w = source.width
            val h = source.height
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { out ->
                val c = Canvas(out)
                // p1: 0 over the artwork, 1 only on painted pixels, 2 behind it. Alpha lock keeps to painted pixels.
                val place = if (keepAlpha) 1 else p.p1.roundToInt()
                if (place != 2) c.drawBitmap(source, 0f, 0f, null)
                val x0 = f[0] * w; val y0 = f[1] * h; val x1 = f[2] * w; val y1 = f[3] * h
                val shader = if (p.mode == 1) RadialGradient(x0, y0, maxOf(1f, hypot(x1 - x0, y1 - y0)),
                        p.colorA, p.colorB, Shader.TileMode.CLAMP)
                    else LinearGradient(x0, y0, x1, y1, p.colorA, p.colorB, Shader.TileMode.CLAMP)
                val paint = Paint().apply {
                    this.shader = shader
                    isDither = true
                    alpha = (p.amount * 2.55f).roundToInt().coerceIn(0, 255)
                    if (place == 1) xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                if (place == 2) c.drawBitmap(source, 0f, 0f, null)
            }
        }
        AdjustKind.CLONE -> Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also {
            // What lands at a point is what is at the source offset from it.
            Canvas(it).drawBitmap(source, -p.cloneDx * scale, -p.cloneDy * scale, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        AdjustKind.LIQUIFY -> p.liquify?.let { field ->
            pixelOp(source, 1, false) { px, w, h -> field.warp(px, w, h, keepAlpha); true }
        }
        AdjustKind.CURVES, AdjustKind.SHARPEN -> {
            val w = source.width
            val h = source.height
            val px = IntArray(w * h)
            source.getPixels(px, 0, w, 0, 0, w, h)
            val ok = if (p.kind == AdjustKind.CURVES) { p.lut?.let { applyCurves(px, it) }; true }
                else sharpen(px, w, h, p.amount, sharpenSigma * scale, cancelled)
            if (!ok) null else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }
        }
    }

    /** Luminance histogram of the layer being adjusted (for Curves). */
    fun adjustHistogram(): IntArray? {
        val base = adjust?.base ?: return null
        val w = base.width
        val h = base.height
        val px = IntArray(w * h)
        base.getPixels(px, 0, w, 0, 0, w, h)
        return luminanceHistogram(px, step = 3)
    }

    /** Blur a bitmap; a large blur runs on a smaller copy and is scaled back, which looks the same. */
    private fun blurBitmap(source: Bitmap, sigma: Float, keepAlpha: Boolean, cancelled: () -> Boolean): Bitmap? {
        val factor = (sigma / 3f).toInt().coerceIn(1, 8)
        val small = if (factor > 1) Bitmap.createScaledBitmap(source, (source.width / factor).coerceAtLeast(1),
            (source.height / factor).coerceAtLeast(1), true) else source.copy(Bitmap.Config.ARGB_8888, true)
        val w = small.width
        val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (!gaussianBlur(px, w, h, sigma / factor, keepAlpha = false, cancelled = cancelled)) { small.recycle(); return null }
        small.setPixels(px, 0, w, 0, 0, w, h)
        val out = if (factor > 1) Bitmap.createScaledBitmap(small, source.width, source.height, true).also { small.recycle() }
            else small
        if (keepAlpha) {
            // Alpha lock: colors from the blur, transparency from the original.
            val n = source.width * source.height
            val orig = IntArray(n)
            val blurred = IntArray(n)
            source.getPixels(orig, 0, source.width, 0, 0, source.width, source.height)
            out.getPixels(blurred, 0, out.width, 0, 0, out.width, out.height)
            for (i in 0 until n) {
                val a = orig[i] ushr 24
                blurred[i] = if (a == 0 || blurred[i] ushr 24 == 0) 0 else (blurred[i] and 0xffffff) or (a shl 24)
            }
            val result = if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
            result.setPixels(blurred, 0, result.width, 0, 0, result.width, result.height)
            return result
        }
        return out
    }

    // ---- Liquify: brush dabs bend a warp field; the preview is redrawn only around the brush. ----
    private var liquifySource: IntArray? = null
    private var liquifyPixels: IntArray? = null
    private var liquifyMode = LiquifyMode.PUSH
    private var liquifySize = 40f
    private var liquifyPressure = 50f
    private var liquifyLastX = 0f
    private var liquifyLastY = 0f
    private var liquifyDown = false

    private fun startLiquify(a: AdjustSession) {
        val w = a.base.width
        val h = a.base.height
        val px = IntArray(w * h)
        a.base.getPixels(px, 0, w, 0, 0, w, h)
        liquifyPixels = px.copyOf()
        premultiplyPixels(px)
        liquifySource = px
        a.preview = a.base.copy(Bitmap.Config.ARGB_8888, true)
        a.params = AdjustParams(AdjustKind.LIQUIFY, liquify = LiquifyField(w, h))
    }

    fun setLiquify(mode: LiquifyMode, size: Float, pressure: Float) {
        liquifyMode = mode; liquifySize = size; liquifyPressure = pressure
    }

    fun resetLiquify() {
        val a = adjust ?: return
        val field = a.params.liquify ?: return
        field.clear()
        val px = liquifyPixels ?: return
        a.base.getPixels(px, 0, a.base.width, 0, 0, a.base.width, a.base.height)
        a.preview?.setPixels(px, 0, a.base.width, 0, 0, a.base.width, a.base.height)
        invalidate()
    }

    /** Brush radius in working-copy pixels for 0..100. */
    private fun liquifyRadius(a: AdjustSession): Float {
        val t = (liquifySize / 100f).coerceIn(0f, 1f)
        return (maxOf(docWidth, docHeight) * (.006f + .12f * t * t)) * a.base.width / docWidth
    }

    private fun liquifyTouch(a: AdjustSession, event: MotionEvent) {
        val field = a.params.liquify ?: return
        val src = liquifySource ?: return
        val out = liquifyPixels ?: return
        val preview = a.preview ?: return
        val ratio = a.base.width / docWidth
        val bx = viewport.documentX(event.x, event.y) * ratio
        val by = viewport.documentY(event.x, event.y) * ratio
        val pressure = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) pressureCurve.map(event.pressure).coerceIn(.1f, 1f) else 1f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { liquifyDown = true; liquifyLastX = bx; liquifyLastY = by; return }
            MotionEvent.ACTION_MOVE -> if (!liquifyDown) return
            else -> { liquifyDown = false; return }
        }
        val r = liquifyRadius(a)
        val strength = liquifyPressure / 100f * pressure
        val dist = hypot(bx - liquifyLastX, by - liquifyLastY)
        val spacing = (r * .2f).coerceAtLeast(1f)
        if (dist < spacing && liquifyMode == LiquifyMode.PUSH) return
        val steps = (dist / spacing).toInt().coerceIn(1, 64)
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = 0; var y1 = 0
        for (k in 1..steps) {
            val t = k / steps.toFloat()
            val cx = liquifyLastX + (bx - liquifyLastX) * t
            val cy = liquifyLastY + (by - liquifyLastY) * t
            val vx = (bx - liquifyLastX) / steps
            val vy = (by - liquifyLastY) / steps
            val box = field.dab(liquifyMode, cx, cy, r, strength, vx, vy) ?: continue
            x0 = minOf(x0, box[0]); y0 = minOf(y0, box[1]); x1 = maxOf(x1, box[2]); y1 = maxOf(y1, box[3])
        }
        liquifyLastX = bx; liquifyLastY = by
        if (x0 >= x1 || y0 >= y1) return
        val w = a.base.width
        field.render(src, out, x0, y0, x1, y1)
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            val c = out[i]
            val al = c ushr 24
            out[i] = if (al == 255) c else if (al == 0) 0 else
                (al shl 24) or (((((c shr 16) and 255) * 255 + al / 2) / al).coerceAtMost(255) shl 16) or
                    (((((c shr 8) and 255) * 255 + al / 2) / al).coerceAtMost(255) shl 8) or
                    ((((c and 255) * 255 + al / 2) / al).coerceAtMost(255))
        }
        preview.setPixels(out, y0 * w + x0, w, x0, y0, x1 - x0, y1 - y0)
        invalidate()
    }

    /** Show the layer before the adjustment while held. */
    fun compareAdjust(on: Boolean) {
        val a = adjust ?: return
        if (a.comparing != on) { a.comparing = on; invalidate() }
    }

    private fun drawAdjusted(canvas: Canvas, a: AdjustSession, alpha: Int, clipped: Boolean) {
        adjustLayerPaint.alpha = alpha
        adjustLayerPaint.xfermode = if (clipped) clipDisplayPaint.xfermode else null
        val saved = canvas.saveLayer(documentBounds, adjustLayerPaint)
        drawAdjustContent(canvas, a)
        currentMask?.let { canvas.drawBitmap(it.bitmap, null, displayBounds, maskDisplayPaint) }
        canvas.restoreToCount(saved)
    }

    private val adjustLayerPaint = Paint()
    private val pencilMaskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    /** The layer as adjusted; in Pencil mode the adjustment shows only where it was painted. */
    private fun drawAdjustContent(canvas: Canvas, a: AdjustSession) {
        adjustPaint.alpha = 255
        adjustPaint.xfermode = null
        if (a.comparing) {
            adjustPaint.colorFilter = null
            canvas.drawBitmap(a.base, null, displayBounds, adjustPaint)
            return
        }
        val effect = a.preview ?: a.base
        val filter = if (a.kind == AdjustKind.HSL) a.filter else null
        val mask = a.pencilMask?.takeIf { a.pencil }
        val clipMask = a.clipMask
        if (mask == null && clipMask == null) {
            adjustPaint.colorFilter = filter
            canvas.drawBitmap(effect, null, displayBounds, adjustPaint)
            return
        }
        adjustPaint.colorFilter = null
        canvas.drawBitmap(a.base, null, displayBounds, adjustPaint)
        val saved = canvas.saveLayer(documentBounds, null)
        adjustPaint.colorFilter = filter
        canvas.drawBitmap(effect, null, displayBounds, adjustPaint)
        if (mask != null) canvas.drawBitmap(mask, null, displayBounds, pencilMaskPaint)
        if (clipMask != null) canvas.drawBitmap(clipMask, null, displayBounds, pencilMaskPaint)
        canvas.restoreToCount(saved)
    }

    // ---- Pencil mode: paint where the adjustment applies. ----
    private var pencilSize = 35f
    private var pencilDown = false
    private var pencilLastX = 0f
    private var pencilLastY = 0f
    private val pencilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }

    /** Switch between the whole layer and painting the adjustment on. */
    fun setAdjustPencil(on: Boolean) {
        val a = adjust ?: return
        if (a.kind == AdjustKind.LIQUIFY || a.kind == AdjustKind.CLONE) return
        a.pencil = on
        if (on && a.pencilMask == null) {
            a.pencilMask = try { Bitmap.createBitmap(a.base.width, a.base.height, Bitmap.Config.ALPHA_8) } catch (_: OutOfMemoryError) { null }
        }
        invalidate()
    }

    fun setPencilSize(size: Float) { pencilSize = size }

    fun clearPencil() {
        val a = adjust ?: return
        a.pencilMask?.eraseColor(Color.TRANSPARENT)
        a.pencilPainted = false
        invalidate()
    }

    // ---- Clone: hold to set the source; painting copies from it, keeping the same offset (aligned). ----
    /** The source point in document pixels, or null before it is set. */
    private var cloneSource: PointF? = null
    private var cloneLocked = false
    private var cloneDownX = 0f
    private var cloneDownY = 0f
    private var clonePainting = false
    private var cloneHoldPending = false
    /** Asked to set a new source after painting: the activity applies what was painted first. */
    var cloneNewSource: (Float, Float) -> Unit = { _, _ -> }
    private val cloneHold = Runnable {
        cloneHoldPending = false
        val a = adjust ?: return@Runnable
        if (a.kind != AdjustKind.CLONE || clonePainting) return@Runnable
        val x = viewport.documentX(cloneDownX, cloneDownY)
        val y = viewport.documentY(cloneDownX, cloneDownY)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        if (a.pencilPainted) { cloneNewSource(x, y); return@Runnable }
        cloneSource = PointF(x, y)
        cloneLocked = false
        invalidate()
    }

    /** Start a new Clone with its source already placed (after applying the last one). */
    fun setCloneSource(x: Float, y: Float) {
        cloneSource = PointF(x, y)
        cloneLocked = false
        invalidate()
    }

    private fun cloneTouch(a: AdjustSession, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cloneDownX = event.x; cloneDownY = event.y
                clonePainting = false
                cloneHoldPending = true
                postDelayed(cloneHold, HOLD_TO_PICK_MS)
                return
            }
            MotionEvent.ACTION_MOVE -> {
                if (!clonePainting) {
                    if (hypot(event.x - cloneDownX, event.y - cloneDownY) < 8f * density) return
                    removeCallbacks(cloneHold)
                    cloneHoldPending = false
                    val source = cloneSource ?: return
                    clonePainting = true
                    if (!cloneLocked) {
                        // Aligned: the first stroke fixes the offset between source and brush.
                        val x = viewport.documentX(cloneDownX, cloneDownY)
                        val y = viewport.documentY(cloneDownX, cloneDownY)
                        a.params = a.params.copy(cloneDx = source.x - x, cloneDy = source.y - y)
                        a.preview?.recycle()
                        a.preview = processAdjust(a.base, a.params, a.base.width / docWidth, false) { false }
                        cloneLocked = true
                    }
                    val down = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_DOWN; setLocation(cloneDownX, cloneDownY) }
                    pencilTouch(a, down)
                    down.recycle()
                }
                pencilTouch(a, event)
            }
            else -> {
                removeCallbacks(cloneHold)
                if (cloneHoldPending && cloneSource == null && event.actionMasked == MotionEvent.ACTION_UP) {
                    // The first tap places the source.
                    cloneSource = PointF(viewport.documentX(event.x, event.y), viewport.documentY(event.x, event.y))
                    invalidate()
                }
                cloneHoldPending = false
                if (clonePainting) pencilTouch(a, event)
                clonePainting = false
            }
        }
    }

    private fun drawCloneMarks(canvas: Canvas) {
        val a = adjust ?: return
        if (a.kind != AdjustKind.CLONE || a.comparing) return
        val source = cloneSource ?: return
        val r = 16f * density / scale
        fun ring(x: Float, y: Float, cross: Boolean) {
            adjustFocusPaint.strokeWidth = 3f * density / scale
            adjustFocusPaint.color = 0xcc000000.toInt()
            canvas.drawCircle(x, y, r, adjustFocusPaint)
            adjustFocusPaint.strokeWidth = 1.5f * density / scale
            adjustFocusPaint.color = 0xffffffff.toInt()
            canvas.drawCircle(x, y, r, adjustFocusPaint)
            if (cross) {
                canvas.drawLine(x - r * 1.6f, y, x + r * 1.6f, y, adjustFocusPaint)
                canvas.drawLine(x, y - r * 1.6f, x, y + r * 1.6f, adjustFocusPaint)
            }
        }
        if (clonePainting && cloneLocked) {
            val ratio = a.base.width / docWidth
            ring(pencilLastX / ratio + a.params.cloneDx, pencilLastY / ratio + a.params.cloneDy, true)
        } else ring(source.x, source.y, true)
    }

    private fun pencilTouch(a: AdjustSession, event: MotionEvent) {
        val mask = a.pencilMask ?: return
        val ratio = a.base.width / docWidth
        val bx = viewport.documentX(event.x, event.y) * ratio
        val by = viewport.documentY(event.x, event.y) * ratio
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pencilDown = true; pencilLastX = bx; pencilLastY = by }
            MotionEvent.ACTION_MOVE -> if (!pencilDown) return
            else -> { pencilDown = false; return }
        }
        val pressure = if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) pressureCurve.map(event.pressure).coerceIn(.15f, 1f) else 1f
        val t = (pencilSize / 100f).coerceIn(0f, 1f)
        val width = maxOf(docWidth, docHeight) * (.004f + .1f * t * t) * ratio * 2f * pressure
        pencilPaint.strokeWidth = width
        pencilPaint.maskFilter = if (width > 6f) BlurMaskFilter(width * .25f, BlurMaskFilter.Blur.NORMAL) else null
        val c = Canvas(mask)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pencilPaint.style = Paint.Style.FILL
            c.drawCircle(bx, by, width / 2f, pencilPaint)
            pencilPaint.style = Paint.Style.STROKE
        } else c.drawLine(pencilLastX, pencilLastY, bx, by, pencilPaint)
        pencilLastX = bx; pencilLastY = by
        a.pencilPainted = true
        invalidate()
    }

    fun cancelAdjust() {
        val a = adjust ?: return
        if (adjustBusy) return
        a.cancelled = true
        adjust = null
        dropFull(a)
        a.preview?.recycle()
        a.pencilMask?.recycle()
        a.clipMask?.recycle()
        liquifySource = null
        liquifyPixels = null
        bakingPaused = false
        invalidate()
        adjustEnded()
    }
    /** Called when an adjustment is dropped from the canvas side (undo, another layer). */
    var adjustEnded: () -> Unit = {}

    /** Apply at full document size in the background: one undo step. */
    fun applyAdjust(done: (String) -> Unit) {
        val a = adjust ?: return done("")
        if (adjustBusy) return
        val params = a.params
        if (adjustIsIdentity(params) || (a.pencil && !a.pencilPainted)) { cancelAdjust(); return done("No change") }
        // Pencil mode: the painted area, scaled to the full canvas on the worker.
        val pencilMask = if (a.pencil) a.pencilMask?.copy(Bitmap.Config.ALPHA_8, false) else null
        val clipShape = a.clip
        adjustBusy = true
        val w = docWidth.toInt()
        val h = docHeight.toInt()
        val rasterW = a.base.width
        val rasterH = a.base.height
        val label = when (a.kind) {
            AdjustKind.HSL -> "HSL"
            AdjustKind.CURVES -> "Curves"
            AdjustKind.BLUR -> "Gaussian Blur ${params.amount.roundToInt()}%"
            AdjustKind.SHARPEN -> "Sharpen ${params.amount.roundToInt()}%"
            AdjustKind.BALANCE -> "Color Balance"
            AdjustKind.GRADIENT -> "Gradient Map ${params.amount.roundToInt()}%"
            AdjustKind.MOTION -> "Motion Blur ${params.amount.roundToInt()}%"
            AdjustKind.PERSPECTIVE -> "Perspective Blur ${params.amount.roundToInt()}%"
            AdjustKind.NOISE -> "Noise ${params.amount.roundToInt()}%"
            AdjustKind.BLOOM -> "Bloom ${params.amount.roundToInt()}%"
            AdjustKind.GLITCH -> "Glitch ${params.amount.roundToInt()}%"
            AdjustKind.HALFTONE -> "Halftone ${params.amount.roundToInt()}%"
            AdjustKind.CHROMATIC -> "Chromatic Aberration ${params.amount.roundToInt()}%"
            AdjustKind.LIQUIFY -> "Liquify"
            AdjustKind.CLONE -> "Clone"
            AdjustKind.FILL -> "Gradient Fill"
        } + if (a.pencil && a.kind != AdjustKind.CLONE) " (Pencil)" else ""
        // The full-size pixels left by the last adjustment or fill on this layer, if still current.
        val cached = fillPixels?.takeIf { it.strokes === a.source.strokes && it.image === a.source.image && it.pixels.size == w * h }
        var resultPixels: IntArray? = null
        val early = a.full
        a.full = null
        adjustExecutor.execute {
            val started = SystemClock.uptimeMillis()
            var raster: Bitmap? = null
            var renderMs = 0L; var effectMs = 0L; var pngMs = 0L
            val image = try {
                // Drawn while the values were set (waits if not quite done), else drawn now.
                val ready = early?.let { f -> runCatching { f.get() }.getOrNull() }?.takeIf { it.width == w && it.height == h }
                val layerPixels = if (cached != null) { ready?.recycle(); Bitmap.createBitmap(cached.pixels, w, h, Bitmap.Config.ARGB_8888) }
                else ready ?: renderLayerFull(a.source, w, h)
                renderMs = SystemClock.uptimeMillis() - started
                val original = if (pencilMask != null || clipShape != null) IntArray(w * h).also { layerPixels.getPixels(it, 0, w, 0, 0, w, h) } else null
                var result = (processAdjust(layerPixels, params, 1f, a.source.alphaLock) { false } ?: layerPixels).also {
                    if (it !== layerPixels) layerPixels.recycle()
                }
                val px = IntArray(w * h)
                result.getPixels(px, 0, w, 0, 0, w, h)
                if ((pencilMask != null || clipShape != null) && original != null) {
                    val m = IntArray(w * h)
                    if (pencilMask != null) {
                        val full = Bitmap.createScaledBitmap(pencilMask, w, h, true)
                        pencilMask.recycle()
                        full.getPixels(m, 0, w, 0, 0, w, h)
                        full.recycle()
                    } else java.util.Arrays.fill(m, -0x1000000)
                    val inside = clipShape?.let { clipBitmap(it, w, h) }
                    if (clipShape != null) {
                        val c = IntArray(w * h)
                        inside?.getPixels(c, 0, w, 0, 0, w, h)
                        inside?.recycle()
                        for (i in m.indices) m[i] = ((m[i] ushr 24) * (c[i] ushr 24) / 255) shl 24
                    }
                    blendByMask(original, px, m)
                    if (!result.isMutable) result = result.copy(Bitmap.Config.ARGB_8888, true).also { result.recycle() }
                    result.setPixels(px, 0, w, 0, 0, w, h)
                }
                effectMs = SystemClock.uptimeMillis() - started - renderMs
                raster = if (result.width == rasterW && result.height == rasterH) result
                    else Bitmap.createScaledBitmap(result, rasterW, rasterH, true).also { result.recycle() }
                val pngStart = SystemClock.uptimeMillis()
                resultPixels = px
                LayerImage.fromPixels(px, w, h, a.source.image).also { pngMs = SystemClock.uptimeMillis() - pngStart }
            } catch (_: OutOfMemoryError) { null }
            val ms = SystemClock.uptimeMillis() - started
            val cores = Runtime.getRuntime().availableProcessors()
            post {
                adjustBusy = false
                val same = adjust === a && history.state.layers.getOrNull(a.index) === a.source
                if (image != null && same) {
                    adjust = null
                    a.preview?.recycle()
                    liquifySource = null
                    liquifyPixels = null
                    val strokes = emptyList<Stroke>()
                    change {
                        history.fillLayer(a.index, image, strokes).also { ok ->
                            if (ok) raster?.let { seedFillRaster(strokes, image, it) }
                        }
                    }
                    resultPixels?.let { fillPixels = FillPixels(strokes, image, it) }
                    bakingPaused = false
                    done("$label · $ms ms (layer ${if (cached != null) "reused" else "$renderMs"} · effect $effectMs · png $pngMs · ${w}×$h · $cores cores)")
                } else {
                    cancelAdjust()
                    done(if (image == null) "Not enough memory for this adjustment" else "The layer changed; nothing applied")
                }
                raster?.recycle()
                invalidate()
            }
        }
    }

    private var adjustDownX = 0f
    private var adjustDownY = 0f
    private var adjustLastX = 0f
    private var adjustMoved = false
    private val adjustHold = Runnable { compareAdjust(true) }

    /** While adjusting: one finger slides the main value or, held still, shows the original. */
    private fun adjustTouch(event: MotionEvent): Boolean? {
        val session = adjust
        if (session != null && session.kind == AdjustKind.CLONE) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                removeCallbacks(cloneHold); pencilDown = false; clonePainting = false; return null
            }
            if (!adjustBusy) cloneTouch(session, event)
            return true
        }
        if (session != null && session.pencil) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) { pencilDown = false; return null }
            if (!adjustBusy) pencilTouch(session, event)
            return true
        }
        if (session != null && session.kind == AdjustKind.LIQUIFY) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) { liquifyDown = false; return null }
            if (!adjustBusy) liquifyTouch(session, event)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                adjustDownX = event.x; adjustDownY = event.y; adjustLastX = event.x
                adjustMoved = false
                postDelayed(adjustHold, HOLD_TO_PICK_MS)
            }
            MotionEvent.ACTION_MOVE -> if (!navigation) {
                if (!adjustMoved && hypot(event.x - adjustDownX, event.y - adjustDownY) > 10f * density) {
                    adjustMoved = true
                    removeCallbacks(adjustHold)
                }
                if (adjustMoved) {
                    adjustDragged((event.x - adjustLastX) / width.coerceAtLeast(1))
                    adjustDraggedFrom(event.x - adjustDownX, event.y - adjustDownY)
                    if (docWidth > 0f) adjustDragDoc(viewport.documentX(adjustDownX, adjustDownY) / docWidth,
                        viewport.documentY(adjustDownX, adjustDownY) / docHeight,
                        viewport.documentX(event.x, event.y) / docWidth, viewport.documentY(event.x, event.y) / docHeight)
                    adjustLastX = event.x
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(adjustHold)
                compareAdjust(false)
                return null // two fingers: pan and zoom as usual
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(adjustHold)
                val wasComparing = adjust?.comparing == true
                compareAdjust(false)
                if (event.actionMasked == MotionEvent.ACTION_UP && !adjustMoved && !wasComparing) adjustTap()
                if (event.actionMasked == MotionEvent.ACTION_UP && !adjustMoved && !wasComparing && docWidth > 0f) {
                    val fx = viewport.documentX(event.x, event.y) / docWidth
                    val fy = viewport.documentY(event.x, event.y) / docHeight
                    if (fx in 0f..1f && fy in 0f..1f) adjustTapped(fx, fy)
                }
            }
        }
        return true
    }

    /** Perspective Blur's focal point, drawn as a ring on the canvas. */
    private fun drawAdjustFocus(canvas: Canvas) {
        val a = adjust ?: return
        if (a.kind == AdjustKind.FILL) {
            val f = a.params.fill ?: return
            if (a.comparing) return
            val x0 = f[0] * docWidth; val y0 = f[1] * docHeight; val x1 = f[2] * docWidth; val y1 = f[3] * docHeight
            for ((width, color) in listOf(3f to 0xcc000000.toInt(), 1.5f to 0xffffffff.toInt())) {
                adjustFocusPaint.strokeWidth = width * density / scale
                adjustFocusPaint.color = color
                canvas.drawLine(x0, y0, x1, y1, adjustFocusPaint)
                canvas.drawCircle(x0, y0, 9f * density / scale, adjustFocusPaint)
                canvas.drawCircle(x1, y1, 6f * density / scale, adjustFocusPaint)
            }
            return
        }
        val focal = a.kind == AdjustKind.PERSPECTIVE || (a.kind == AdjustKind.CHROMATIC && a.params.mode == 0)
        if (!focal || a.comparing) return
        val x = a.params.centerX * docWidth
        val y = a.params.centerY * docHeight
        val r = 22f * density / scale
        adjustFocusPaint.strokeWidth = 3f * density / scale
        adjustFocusPaint.color = 0xcc000000.toInt()
        canvas.drawCircle(x, y, r, adjustFocusPaint)
        adjustFocusPaint.strokeWidth = 1.5f * density / scale
        adjustFocusPaint.color = 0xffffffff.toInt()
        canvas.drawCircle(x, y, r, adjustFocusPaint)
        canvas.drawCircle(x, y, 3f * density / scale, adjustFocusPaint)
    }
    private val adjustFocusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun isPen(event: MotionEvent, index: Int): Boolean =
        event.getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS

    private fun begin(event: MotionEvent, index: Int) {
        if (smudgePending > 0) return
        settleActivePixels()
        val x = event.getX(index)
        val y = event.getY(index)
        if (viewport.documentX(x, y) !in 0f..docWidth ||
            viewport.documentY(x, y) !in 0f..docHeight) return
        finishStroke()
        val state = history.state
        if (!state.layer.shown) {
            Toast.makeText(context, "Show this layer or select a visible layer to draw.", Toast.LENGTH_SHORT).show()
            return
        }
        if (maskShade == null && state.layer.alphaLock && erasing) {
            Toast.makeText(context, "Turn off Alpha Lock to erase.", Toast.LENGTH_SHORT).show()
            return
        }
        strokeBudget = MAX_POINTS - state.points
        if (state.strokes >= MAX_ACTIONS || strokeBudget <= 0) {
            Toast.makeText(context, if (baking) "Saving strokes into the layer… try again in a moment."
                else "Sketch limit reached. Undo, clear a layer, or open a new canvas.", Toast.LENGTH_SHORT).show()
            return
        }
        active = event.getPointerId(index)
        stylus = isPen(event, index)
        predictor.reset()
        lastPenEventMs = 0L
        // Get every pen sample as it arrives instead of once per frame.
        if (stylus) requestUnbufferedDispatch(event)
        val shade = maskShade
        strokeIsMask = shade != null
        strokeAlphaLocked = !strokeIsMask && state.layer.alphaLock
        strokeErase = !strokeIsMask && erasing
        // The eraser paints with its own brush shape (picked in the library), like the brush.
        strokeTip = if (strokeIsMask) BrushTip.CLASSIC else selectedTip
        strokeRecipe = if (strokeIsMask) BrushRecipe.BASE else selectedRecipe
        // Inside a feathered selection the stroke is drawn on the overlay and masked by the soft edge.
        strokeSoft = if (strokeIsMask) null else clipNow?.takeIf { it.feather > 0f }
        strokeColor = shade?.coverageColor ?: brushSettings.colorFor(color, strokeErase)
        resetShape()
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
        if (lastShape != null) { lastShape = null; shapeEditState(0) }
        strokeMirrors = if (strokeIsMask) emptyList() else symmetry.mirrors(docWidth, docHeight)
        shapeLocked = false
        shapeHoldX = x
        shapeHoldY = y
        removeCallbacks(quickShapeHold)
        if (quickShape && !strokeIsMask) postDelayed(quickShapeHold, quickShapeDelayMs)
        stabilizer.reset(x, y, event.eventTime)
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

    /** With StreamLine, the smoothed line catches up with where the pen was lifted. */
    private fun catchUp(x: Float, y: Float, pressure: Float) {
        if (streamline <= 0 || pending.isNullOrEmpty()) return
        val dx = x - stabilizer.x
        val dy = y - stabilizer.y
        val steps = (hypot(dx, dy) / (2f * density)).toInt().coerceIn(0, 24)
        for (k in 1 until steps) {
            val t = k.toFloat() / steps
            // Ease out so the tail bends smoothly into the end point.
            val e = 1f - (1f - t) * (1f - t)
            addPoint(stabilizer.x + dx * e, stabilizer.y + dy * e, pressure, keepRadius = true)
        }
    }

    // Don't dirty the artwork for the first finger of a pinch or undo tap.
    private fun flushFingerStart() {
        if (!fingerStartPending) return
        fingerStartPending = false
        addPoint(startX, startY, startPressure)
    }

    private fun finishStroke() {
        removeCallbacks(quickShapeHold)
        // A shape redraw still waiting for the next frame: draw it now, with the last pen position.
        if (shapeRenderQueued) {
            removeCallbacks(shapeRender)
            shapeRenderQueued = false
            if (shapeLocked) renderShape()
        }
        try { finishStrokeInner() } finally { resetShape() }
    }

    private fun resetShape() {
        shapeLocked = false
        shapeOverlay = false
        shapeBase = null
        shapePerfect = null
        perfectFinger = -1
    }

    private fun finishStrokeInner() {
        val wasEditing = shapeEditing
        shapeEditing = false
        editNodes = null
        if (wasEditing) shapeEditState(0)
        // Only a brush QuickShape without mirror images can be edited afterwards.
        val snapped = shapeLocked && shapeBase != null && !strokeErase && !strokeIsMask && strokeMirrors.isEmpty()
        val snappedKind = shapeDrawnKind
        if (pending != null && stylus) penLatency.strokeDone()
        predictor.reset()
        // Only a real stroke writes to the live pixels; begin() has already settled any read-back then.
        if (!pending.isNullOrEmpty()) settleActivePixels()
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
                    afterHistoryChange()
                } else refreshActiveMask(force = true)
                invalidate()
                return
            }
            val main = Stroke(stroke, strokeColor, strokeErase, strokeTip, recipe = strokeRecipe, clip = clipNow)
            val all = listOf(main) + strokeMirrors.map { m -> main.copy(points = stroke.map(m)) }
            if (history.addStrokes(all)) {
                if (hasStrokeOverlay && strokeSoft != null) current?.canvas?.let { drawSoftOverlay(it, null) }
                else if (hasStrokeOverlay) {
                    val paint = if (strokeAlphaLocked) lockedLivePaint else livePaint
                    paint.alpha = strokeAlpha
                    liveStroke?.let { current?.canvas?.drawBitmap(it.bitmap, 0f, 0f, paint) }
                }
                currentStrokes = history.state.layer.strokes
                currentImage = history.state.layer.image
                rendered = ClipBands.from(history.state)
                afterHistoryChange()
                if (snapped && stroke.size >= 2) {
                    val xy = FloatArray(stroke.size * 2) { if (it % 2 == 0) stroke[it / 2].x else stroke[it / 2].y }
                    // The layer keeps its own copy of the stroke (alpha lock is stamped on it): remember that one.
                    val stored = history.state.layer.strokes.lastOrNull()
                    lastShape = if (stored == null) null else ShapeRecord(snappedKind, shapeNodes(snappedKind, xy),
                        shapeRadius, shapeForce, history.state.active, stored)
                    shapeEditState(if (lastShape != null) 1 else 0)
                } else if (wasEditing) shapeEditState(0)
            } else {
                if (!hasStrokeOverlay) repairMiddle(history.state.layer, pendingBounds(stroke))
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

    /** Two fingers are moving the canvas (for the frame meter of the GL build). */
    val navigating get() = navigation
    /** A pan / zoom / turn just ended (moved, not a tap). */
    var navigationEnded: () -> Unit = {}

    private fun stopNavigation(): Boolean {
        val wasNavigating = navigation
        if (wasNavigating && taps.moved) navigationEnded()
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
            CanvasTap.FULL_SCREEN -> { toggleFullScreen(); false }
            CanvasTap.FIT -> { viewport.fit(); invalidate(); false }
            null -> false
        }
        if (changed && tap != null) {
            rebuild()
            afterHistoryChange()
            tapFeedback(tap)
        }
    }

    private fun trackTap(event: MotionEvent): CanvasTap? {
        val action = event.actionMasked
        val index = event.actionIndex
        if (action == MotionEvent.ACTION_CANCEL) {
            val taken = taps.cancel(event.eventTime)
            if (taken == null) taps.missed?.let(tapMissed)
            taps.reset(event.eventTime)
            return taken
        }
        if (action == MotionEvent.ACTION_DOWN) {
            taps.reset(event.eventTime)
        }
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
                .also { if (it == null && action == MotionEvent.ACTION_UP) taps.missed?.let(tapMissed) }
        } else null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelLowerWarmup()
        if (locked || loadingLayers || layerOpacityDraft != null) return true
        if (selecting) return trackSelection(event)
        if (textDraft != null) return dragText(event)
        if (shapeEditing) return trackShapeEdit(event)
        val action = event.actionMasked
        val index = event.actionIndex
        if (picking) {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    movePick(event.getX(0), event.getY(0))
                }
                MotionEvent.ACTION_UP -> endPicking(commit = true)
                MotionEvent.ACTION_CANCEL -> endPicking(commit = false)
            }
            return true
        }
        if (pickArmed && action == MotionEvent.ACTION_DOWN) {
            pickArmed = false
            if (maskShade == null && !fillMode && adjust == null) {
                holdX = event.getX(index); holdY = event.getY(index)
                startPicking()
                if (picking) return true
            }
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> if (maskShade == null && !fillMode && adjust == null) {
                // Holding the S Pen side button picks a color at once.
                if (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0 && isPen(event, index)) {
                    holdX = event.getX(index); holdY = event.getY(index)
                    startPicking()
                    return true
                }
                scheduleHold(event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = 10f * density
                for (p in 0 until event.pointerCount) {
                    if (hypot(event.getX(p) - holdX, event.getY(p) - holdY) > slop) { cancelHold(); break }
                }
                // Drawing small back-and-forth strokes stays near the start but travels: that is drawing, not a hold.
                for (j in 0..event.historySize) {
                    val x = if (j < event.historySize) event.getHistoricalX(0, j) else event.getX(0)
                    val y = if (j < event.historySize) event.getHistoricalY(0, j) else event.getY(0)
                    holdTravel += hypot(x - holdLastX, y - holdLastY)
                    holdLastX = x
                    holdLastY = y
                }
                if (holdTravel > 4f * density) cancelHold()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelHold()
        }
        val tap = trackTap(event)
        if (fillMode && !navigation) fillTouch(event)?.let { return it }
        if (adjust != null && !navigation) adjustTouch(event)?.let { return it }
        if (smudging && !navigation) smudgeTouch(event)?.let { return it }
        if (navigation) {
            when (action) {
                MotionEvent.ACTION_MOVE -> moveNavigation(event)
                MotionEvent.ACTION_POINTER_DOWN -> if (firstFinger == -1) resetPair(event) else Unit
                MotionEvent.ACTION_POINTER_UP -> {
                    val lifted = event.getPointerId(index)
                    if (lifted == firstFinger || lifted == secondFinger) resetPair(event, index)
                }
                MotionEvent.ACTION_CANCEL -> endNavigation(tap)
                MotionEvent.ACTION_UP -> endNavigation(tap)
                MotionEvent.ACTION_DOWN -> { endNavigation(); begin(event, index) }
            }
            return true
        }
        // While a QuickShape is held, another finger asks for its perfect form.
        if (shapeLocked && pending != null) {
            if (action == MotionEvent.ACTION_POINTER_DOWN && perfectFinger == -1 &&
                event.getPointerId(index) != active && isFinger(event, index)) {
                perfectFinger = event.getPointerId(index)
                renderShape()
                return true
            }
            if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(index) == perfectFinger) {
                perfectFinger = -1
                renderShape()
                return true
            }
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
                    if (shapeLocked) {
                        dragShape(event.getX(i), event.getY(i))
                        return true
                    }
                    for (j in 0 until event.historySize) {
                        stabilizer.follow(event.getHistoricalX(i, j), event.getHistoricalY(i, j),
                            event.getHistoricalEventTime(j), streamline)
                        addPoint(stabilizer.x, stabilizer.y, event.getHistoricalPressure(i, j))
                        predictor.add(stabilizer.x, stabilizer.y, event.getHistoricalEventTime(j))
                    }
                    if (quickShape && !shapeLocked && hypot(event.getX(i) - shapeHoldX, event.getY(i) - shapeHoldY) > 4f * density) {
                        shapeHoldX = event.getX(i)
                        shapeHoldY = event.getY(i)
                        removeCallbacks(quickShapeHold)
                        postDelayed(quickShapeHold, quickShapeDelayMs)
                    }
                    if (active != -1) {
                        stabilizer.follow(event.getX(i), event.getY(i), event.eventTime, streamline)
                        predictor.add(stabilizer.x, stabilizer.y, event.eventTime)
                        if (stylus) lastPenEventMs = event.eventTime
                        addPoint(stabilizer.x, stabilizer.y, event.getPressure(i))
                        if (active != -1) showPressure(event.getPressure(i))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(index) == active) {
                    flushFingerStart()
                    catchUp(event.getX(index), event.getY(index), event.getPressure(index))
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

    /** S Pen pressure curve, applied to new strokes. */
    var pressureCurve = PressureCurve.LINEAR

    private fun addPoint(x: Float, y: Float, rawPressure: Float, keepRadius: Boolean = false) {
        if (shapeLocked) return
        val p = if (stylus) pressureCurve.map(rawPressure) else rawPressure
        val stroke = pending ?: return
        if (stroke.size >= strokeBudget) {
            finishStroke()
            return
        }
        val old = stroke.lastOrNull()
        val radius = brushSettings.radius(p, stylus, strokeErase, strokeTip, strokeRecipe)
        val force = if (strokeRecipe.usesForce(strokeTip) && stylus)
            strokeRecipe.grainForce(if (p.isFinite()) p.coerceIn(0f, 1f) else 0f) else 1f
        val point = Dot(
            viewport.documentX(x, y).coerceIn(0f, docWidth),
            viewport.documentY(x, y).coerceIn(0f, docHeight),
            if (keepRadius && old != null) old.radius else radius,
            if (keepRadius && old != null) old.force else force
        )
        if (point == old) return
        stroke.add(point)
        paintPiece(old, point)
    }

    /** Draw one new piece of the live stroke, and its mirror images. */
    private fun paintPiece(old: Dot?, point: Dot) {
        val destination = if (strokeIsMask) currentMask
            else if (hasStrokeOverlay) liveStroke else current
        val c = destination?.canvas ?: return
        val ink = if (strokeIsMask) maskBrush else ink
        val soft = strokeSoft != null
        ink.bind(if (soft && strokeErase) Color.BLACK else strokeColor, strokeErase && !soft, strokeTip, workScale,
            workBounds.left, workBounds.top, strokeRecipe)
        c.save()
        clipWork(c)
        val limit = if (strokeIsMask || soft) null else clipNow
        if (limit != null) {
            if (limit !== livePathFor || livePathScale != workScale) {
                livePathFor = limit
                livePathScale = workScale
                if (!selectionPath(livePath, limit, workScale, workBounds.left, workBounds.top)) livePath.rewind()
            }
            c.clipPath(livePath)
        }
        fun piece(a: Dot?, b: Dot) {
            if (a == null) {
                ink.dab(c, strokeTip, workBounds.left + b.x * workScale, workBounds.top + b.y * workScale,
                    b.radius * workScale, b.force, b.x, b.y)
            } else paintSegment(c, ink, strokeTip, workScale, workBounds.left, workBounds.top, a, b, strokeRecipe)
        }
        piece(old, point)
        for (m in strokeMirrors) piece(old?.let(m), m(point))
        c.restore()
        ink.paint.xfermode = null
    }

    /** Area the live stroke (and its mirrors) has painted. */
    private fun pendingBounds(points: List<Dot>): InkBounds {
        var bounds = Stroke(points, tip = strokeTip, recipe = strokeRecipe).bounds
        for (m in strokeMirrors) bounds = bounds.union(Stroke(points.map(m), tip = strokeTip, recipe = strokeRecipe).bounds)
        return bounds
    }

    /** QuickShape: the pen has rested; redraw the stroke as the clean shape it looks like. */
    private fun snapQuickShape() {
        val stroke = pending ?: return
        if (!quickShape || shapeLocked || strokeIsMask || stroke.size < 3) return
        val xs = FloatArray(stroke.size) { stroke[it].x }
        val ys = FloatArray(stroke.size) { stroke[it].y }
        val shape = fitQuickShape(xs, ys) ?: return
        if (shape.size > strokeBudget) return
        // Take the hand-drawn stroke off the live pixels; from here the shape lives on the overlay.
        if (hasStrokeOverlay) liveStroke?.bitmap?.eraseColor(Color.TRANSPARENT)
        else {
            repairMiddle(history.state.layer, pendingBounds(stroke))
            if (!strokeErase) {
                val buffer = current ?: return
                val live = liveStroke ?: Buffer(buffer.bitmap.width, buffer.bitmap.height).also { liveStroke = it }
                live.bitmap.eraseColor(Color.TRANSPARENT)
                shapeOverlay = true
            }
        }
        shapeRadius = stroke.map { it.radius }.sorted()[stroke.size / 2]
        shapeForce = stroke.map { it.force }.sorted()[stroke.size / 2]
        shapeBase = shape
        shapePerfect = perfectShape(shape)
        val (px, py) = shape.pivot()
        shapePivotX = px
        shapePivotY = py
        // The pen is where the stroke ended; dragging it from there scales and turns the shape.
        shapeGrabX = stroke.last().x
        shapeGrabY = stroke.last().y
        shapeScale = 1f
        shapeTurn = 0f
        shapeLocked = true
        predictor.reset()
        renderShape()
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        onQuickShape?.invoke(shape.label)
    }

    /** The pen moved while holding a snapped shape: scale and turn it around its pivot. */
    private fun dragShape(screenX: Float, screenY: Float) {
        if (shapeBase == null) return
        val x = viewport.documentX(screenX, screenY)
        val y = viewport.documentY(screenX, screenY)
        val gx = shapeGrabX - shapePivotX
        val gy = shapeGrabY - shapePivotY
        val grab = hypot(gx, gy)
        if (grab < 1f) return
        val vx = x - shapePivotX
        val vy = y - shapePivotY
        shapeScale = (hypot(vx, vy) / grab).coerceIn(.05f, 20f)
        shapeTurn = kotlin.math.atan2(vy, vx) - kotlin.math.atan2(gy, gx)
        // The S Pen sends unbuffered events (several per frame): redraw the shape once per frame,
        // with the latest scale and turn, instead of once per event.
        if (!shapeRenderQueued) {
            shapeRenderQueued = true
            postOnAnimation(shapeRender)
        }
    }

    private var shapeRenderQueued = false
    private val shapeRender = Runnable {
        shapeRenderQueued = false
        if (shapeLocked) renderShape()
    }

    /** Draw the snapped shape as it stands (scale, turn, perfect form) and make it the pending stroke. */
    private fun renderShape() {
        val base0 = shapeBase ?: return
        val stroke = pending ?: return
        val perfect = perfectFinger != -1
        val base = if (perfect) shapePerfect ?: base0 else base0
        shapeDrawnKind = base.kind
        val step = (Math.PI / 12).toFloat()
        val turn = if (perfect && base.kind != ShapeKind.LINE) kotlin.math.round(shapeTurn / step) * step else shapeTurn
        val c = kotlin.math.cos(turn)
        val sn = kotlin.math.sin(turn)
        val xy = FloatArray(base.xy.size)
        for (k in 0 until base.size) {
            val dx = (base.xy[2 * k] - shapePivotX) * shapeScale
            val dy = (base.xy[2 * k + 1] - shapePivotY) * shapeScale
            xy[2 * k] = shapePivotX + dx * c - dy * sn
            xy[2 * k + 1] = shapePivotY + dx * sn + dy * c
        }
        if (perfect && base.kind == ShapeKind.LINE) {
            // A line held with a second finger keeps to 15° directions.
            val dx = xy[2] - xy[0]
            val dy = xy[3] - xy[1]
            val angle = kotlin.math.round(kotlin.math.atan2(dy, dx) / step) * step
            val length = hypot(dx, dy)
            xy[2] = xy[0] + length * kotlin.math.cos(angle)
            xy[3] = xy[1] + length * kotlin.math.sin(angle)
        }
        // Clear what the shape drew last time.
        if (shapeOverlay || hasStrokeOverlay) liveStroke?.bitmap?.eraseColor(Color.TRANSPARENT)
        else if (stroke.isNotEmpty()) repairMiddle(history.state.layer, pendingBounds(stroke))
        stroke.clear()
        var previous: Dot? = null
        for (k in 0 until base.size) {
            val d = Dot(xy[2 * k].coerceIn(-docWidth, 2 * docWidth), xy[2 * k + 1].coerceIn(-docHeight, 2 * docHeight),
                shapeRadius, shapeForce)
            if (d == previous) continue
            stroke.add(d)
            paintPiece(previous, d)
            previous = d
        }
        postInvalidateOnAnimation()
    }

    private fun drawSymmetryGuide(canvas: Canvas) {
        if (symmetry == Symmetry.OFF) return
        guidePaint.strokeWidth = 1.5f * density / scale
        val cx = docWidth / 2f
        val cy = docHeight / 2f
        when (symmetry) {
            Symmetry.VERTICAL -> canvas.drawLine(cx, 0f, cx, docHeight, guidePaint)
            Symmetry.HORIZONTAL -> canvas.drawLine(0f, cy, docWidth, cy, guidePaint)
            Symmetry.QUADRANT -> {
                canvas.drawLine(cx, 0f, cx, docHeight, guidePaint)
                canvas.drawLine(0f, cy, docWidth, cy, guidePaint)
            }
            Symmetry.RADIAL -> {
                val r = hypot(docWidth, docHeight)
                for (k in 0 until RADIAL_SEGMENTS) {
                    val a = 2.0 * Math.PI * k / RADIAL_SEGMENTS - Math.PI / 2
                    canvas.drawLine(cx, cy, cx + r * kotlin.math.cos(a).toFloat(), cy + r * kotlin.math.sin(a).toFloat(), guidePaint)
                }
            }
            Symmetry.OFF -> Unit
        }
    }
}

