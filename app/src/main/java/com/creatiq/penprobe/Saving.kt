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

internal fun MainActivity.saveAndReturnToGallery() {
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

internal fun MainActivity.scheduleAutosave(delay: Long = AUTOSAVE_DELAY_MS) {
    if (autosaveScheduled) return
    autosaveScheduled = true
    autosaveHandler.postDelayed(autosaveTask, delay)
}

/**
 * Save the open drawing in the background a little after it changes, so a crash or a phone that
 * closes the app loses at most the last few seconds. Drawing is never blocked while it writes.
 */
internal fun MainActivity.runAutosave() {
    if (!dirty || inGallery || isFinishing || isDestroyed) return
    if (autosaving || busy || benchmark != null || drawing.editInProgress) { scheduleAutosave(5_000L); return }
    val sketch = drawing.snapshot() ?: return
    val generation = editGeneration
    val naming = activeProject == null
    val id = activeProject ?: store.newId()
    // Claim the id now, so a save started meanwhile writes the same project.
    activeProject = id
    if (naming) timelapseSaved(id)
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

internal fun MainActivity.saveSketch(closeAfter: Boolean = false, quiet: Boolean = false) {
    if (busy) return
    // snapshot finalizes a pending stroke before testing whether the document has changed.
    val sketch = drawing.snapshot() ?: return
    if (closeAfter && !needsGalleryExitSave(activeProject, dirty, persistedActiveLayer, sketch.active)) {
        finishGalleryExit()
        return
    }
    val id = activeProject ?: store.newId()
    val naming = activeProject == null
    markBusy(true)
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
                    timelapseSaved(id)
                    persistedActiveLayer = sketch.active
                    dirty = false
                    markBusy(false)
                    if (closeAfter) {
                        result.getOrNull()?.let(::writeColdCheckpoint)
                        finishGalleryExit()
                    } else {
                        status.text = "Saved to Gallery"
                        if (!quiet) Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    // Do not leave the canvas, clear undo, or move the saved/dirty marker.
                    markBusy(false)
                    status.text = "Could not save. Your drawing is still open."
                    Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

internal fun MainActivity.finishGalleryExit() {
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

internal fun MainActivity.openSketch(id: String) {
    val requestUptime = SystemClock.uptimeMillis()
    val requested = SystemClock.elapsedRealtimeNanos()
    openFrames.cancel()
    lastOpenTiming = null
    markBusy(true)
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
                    markBusy(false)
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
                    markBusy(false)
                }
            } else cache?.recycle()
        }
    }
}

internal fun MainActivity.writeColdCheckpoint(key: ByteArray) {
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

internal fun MainActivity.writePreview(id: String, sketch: Sketch) {
    val bitmap = renderPreview(sketch)
    try {
        store.savePreview(id) { out -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
    } finally {
        bitmap.recycle()
    }
}

