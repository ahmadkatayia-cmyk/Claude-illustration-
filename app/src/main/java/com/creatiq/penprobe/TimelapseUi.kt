package com.creatiq.penprobe

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import java.io.File

/** Where segments wait while the artwork has no id yet (a new canvas before its first save). */
private fun MainActivity.timelapsePending() = File(cacheDir, "timelapse/pending")

@Suppress("UNCHECKED_CAST")
private fun MainActivity.recorder(): TimelapseRecorder? {
    if (!timelapseSupported) return null
    return (timelapseRecorder as TimelapseRecorder?) ?: TimelapseRecorder(File(cacheDir, "timelapse/recording"))
        .also { timelapseRecorder = it }
}

private var frameQueued = false

/** Settings: record a timelapse while drawing (on unless the artist turns it off). */
internal var MainActivity.timelapseOn: Boolean
    get() = getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).getBoolean("timelapseOn", true)
    set(value) {
        getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit().putBoolean("timelapseOn", value).apply()
        if (!value) endTimelapse()
    }

/** Actions → Timelapse recording: turns it on or off. */
internal fun MainActivity.toggleTimelapse() {
    if (!timelapseSupported) { status.text = "Timelapse needs Android 10 or newer"; return }
    timelapseOn = !timelapseOn
    status.text = if (timelapseOn) "Timelapse recording on · it records as you draw"
        else "Timelapse recording off · what was recorded stays and can still be exported"
}

/** After a change to the artwork: one timelapse frame, at most every 100 ms (coalesced). */
internal fun MainActivity.recordTimelapseFrame() {
    if (!timelapseSupported || inGallery || frameQueued || !timelapseOn) return
    frameQueued = true
    drawing.postDelayed({
        frameQueued = false
        if (inGallery || busy) return@postDelayed
        val rec = recorder() ?: return@postDelayed
        val id = activeProject
        rec.frame(drawing.documentWidth, drawing.documentHeight, { c, w, h -> drawing.drawArtworkFrame(c, w, h) }) { file ->
            keepSegment(file, id)
        }
    }, 100)
}

/** A finished segment goes next to its artwork, or waits until the artwork is saved. */
private fun MainActivity.keepSegment(file: File, id: String?) {
    val dir = if (id != null) store.timelapseDir(id) else timelapsePending()
    dir.mkdirs()
    if (!file.renameTo(File(dir, file.name))) file.delete()
}

/** Ends the current segment (leaving the artwork, the app, or exporting). */
internal fun MainActivity.endTimelapse() {
    val rec = (timelapseRecorder as TimelapseRecorder?) ?: return
    val id = activeProject
    rec.finish { file -> keepSegment(file, id) }
}

/** A new or another artwork opens: segments left waiting belonged to one that was never saved. */
internal fun MainActivity.timelapseNewArtwork() {
    val rec = (timelapseRecorder as TimelapseRecorder?) ?: return
    endTimelapse()
    rec.afterClosing { timelapsePending().deleteRecursively() }
}

/** The artwork was saved for the first time: its waiting segments join it. */
internal fun MainActivity.timelapseSaved(id: String) {
    val rec = (timelapseRecorder as TimelapseRecorder?) ?: return
    rec.afterClosing {
        val dir = store.timelapseDir(id)
        timelapsePending().listFiles().orEmpty().forEach { f -> dir.mkdirs(); if (!f.renameTo(File(dir, f.name))) f.delete() }
    }
}

/** Actions → Export timelapse: closes the current segment, then asks where to save the video. */
internal fun MainActivity.exportTimelapse() {
    if (!timelapseSupported) { status.text = "Timelapse needs Android 10 or newer"; return }
    val id = activeProject ?: run { status.text = "Timelapse: save the artwork first"; return }
    val rec = recorder() ?: return
    endTimelapse()
    status.text = "Preparing the timelapse…"
    rec.afterClosing {
        val segments = timelapseSegments(store.timelapseDir(id))
        runOnUiThread {
            if (segments.isEmpty()) {
                status.text = "No timelapse yet: it records from now on, as you draw" +
                    (rec.problem?.let { " · $it" } ?: "")
                return@runOnUiThread
            }
            val title = runCatching { store.title(id) }.getOrDefault("Artwork")
            val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("video/mp4").putExtra(Intent.EXTRA_TITLE, "$title timelapse.mp4")
            pendingTimelapseExport = id
            try { startActivityForResult(picker, TIMELAPSE_EXPORT) }
            catch (_: android.content.ActivityNotFoundException) { status.text = "No file picker is available" }
        }
    }
}

/** The picked destination: the segments joined into one video there. */
internal fun MainActivity.writeTimelapse(uri: Uri) {
    val id = pendingTimelapseExport ?: return
    pendingTimelapseExport = null
    status.text = "Saving the timelapse…"
    io.execute {
        val started = SystemClock.uptimeMillis()
        val result = runCatching {
            contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                joinTimelapse(timelapseSegments(store.timelapseDir(id)), fd.fileDescriptor)
            }
        }
        runOnUiThread {
            status.text = result.fold(
                { frames -> "Timelapse saved · $frames frames · ${"%.1f".format(frames * timelapseFrameUs(frames) / 1_000_000f)} s · " +
                    "${SystemClock.uptimeMillis() - started} ms · last frame ${(timelapseRecorder as TimelapseRecorder?)?.lastFrameMs ?: 0} ms on screen thread" },
                { e -> "Could not save the timelapse: ${e.javaClass.simpleName}" })
        }
    }
}
