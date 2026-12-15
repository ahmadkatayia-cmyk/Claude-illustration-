package com.creatiq.penprobe

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.RenderNode
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Timelapse frames per second, frames per segment file, and the long side of the video. */
internal const val TIMELAPSE_FPS = 30
internal const val TIMELAPSE_SEGMENT_FRAMES = 900
internal const val TIMELAPSE_LONG_SIDE = 1920

/**
 * Records a timelapse while the artist draws: after each change the canvas (paper and layers, no tools)
 * is drawn by the GPU straight into the phone's video encoder. No pixels pass through the CPU, so
 * drawing is not slowed down. Each sitting becomes one or more short .mp4 segments next to the artwork;
 * an export joins them without encoding again.
 *
 * UI thread only, except the encoder drain, which runs on its own thread.
 */
@TargetApi(29)
internal class TimelapseRecorder(private val work: File) {
    private class Session(val codec: MediaCodec, val surface: Surface, val renderer: HardwareRenderer,
                          val root: RenderNode, val file: File, val muxer: MediaMuxer, val width: Int, val height: Int) {
        @Volatile var track = -1
        @Volatile var written = 0
        var frames = 0
        var drain: Thread? = null
    }

    private var session: Session? = null
    private var docW = 0f
    private var docH = 0f
    private val closer = Executors.newSingleThreadExecutor { r -> Thread(r, "timelapse-close") }
    /** Last error, for the diagnostics line. */
    @Volatile var problem: String? = null
        private set
    /** Frames recorded in this sitting (all segments). */
    var framesThisSitting = 0
        private set
    var lastFrameMs = 0L
        private set

    /** Records one frame of the artwork; [draw] paints it into a [width] × [height] canvas. */
    fun frame(documentWidth: Float, documentHeight: Float, draw: (Canvas, Int, Int) -> Unit,
              finished: (File) -> Unit) {
        if (documentWidth <= 0f || documentHeight <= 0f) return
        if (session != null && (documentWidth != docW || documentHeight != docH)) finish(finished)
        val s = session ?: start(documentWidth, documentHeight) ?: return
        val began = SystemClock.uptimeMillis()
        try {
            val c = s.root.beginRecording(s.width, s.height)
            try { draw(c, s.width, s.height) } finally { s.root.endRecording() }
            s.renderer.createRenderRequest().setVsyncTime(System.nanoTime()).syncAndDraw()
            s.frames++
            framesThisSitting++
        } catch (e: Throwable) {
            problem = "frame: ${e.javaClass.simpleName} ${e.message}"
            finish(finished)
            return
        }
        lastFrameMs = SystemClock.uptimeMillis() - began
        // Short segments: a crash or a killed app loses at most one segment.
        if (s.frames >= TIMELAPSE_SEGMENT_FRAMES) finish(finished)
    }

    private fun start(documentWidth: Float, documentHeight: Float): Session? {
        val k = TIMELAPSE_LONG_SIDE / maxOf(documentWidth, documentHeight)
        val w = ((documentWidth * k / 16f).toInt() * 16).coerceAtLeast(64)
        val h = ((documentHeight * k / 16f).toInt() * 16).coerceAtLeast(64)
        work.mkdirs()
        val file = File(work, "segment-${System.currentTimeMillis()}.mp4")
        var codec: MediaCodec? = null
        var surface: Surface? = null
        var renderer: HardwareRenderer? = null
        var muxer: MediaMuxer? = null
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 3).coerceIn(2_000_000, 12_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, TIMELAPSE_FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val root = RenderNode("creatiq-timelapse").apply { setPosition(0, 0, w, h) }
            renderer = HardwareRenderer().apply {
                setSurface(surface)
                setContentRoot(root)
                isOpaque = true
            }
            docW = documentWidth
            docH = documentHeight
            Session(codec, surface, renderer, root, file, muxer, w, h).also { s ->
                s.drain = Thread({ drain(s) }, "timelapse-drain").apply { start() }
                session = s
            }
        } catch (e: Throwable) {
            problem = "start ${w}×$h: ${e.javaClass.simpleName} ${e.message}"
            runCatching { renderer?.destroy() }
            runCatching { codec?.release() }
            runCatching { surface?.release() }
            runCatching { muxer?.release() }
            file.delete()
            null
        }
    }

    /** Moves encoded frames into the file. Every frame gets the next 1/30 s, whatever the clock said. */
    private fun drain(s: Session) {
        val info = MediaCodec.BufferInfo()
        val frameUs = 1_000_000L / TIMELAPSE_FPS
        try {
            while (true) {
                val index = s.codec.dequeueOutputBuffer(info, 50_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        s.track = s.muxer.addTrack(s.codec.outputFormat)
                        s.muxer.start()
                    }
                    index >= 0 -> {
                        val buffer = s.codec.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && !config && info.size > 0 && s.track >= 0) {
                            info.presentationTimeUs = s.written * frameUs
                            buffer.position(info.offset).limit(info.offset + info.size)
                            s.muxer.writeSampleData(s.track, buffer, info)
                            s.written++
                        }
                        s.codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        } catch (e: Throwable) {
            problem = "encode: ${e.javaClass.simpleName} ${e.message}"
        }
    }

    /** Ends the current segment (in the background); [finished] gets the file if it holds frames. */
    fun finish(finished: (File) -> Unit) {
        val s = session ?: return
        session = null
        runCatching { s.renderer.stop() }
        closer.execute {
            runCatching { s.codec.signalEndOfInputStream() }
            s.drain?.join(3000)
            runCatching { s.codec.stop() }
            runCatching { s.codec.release() }
            runCatching { s.renderer.destroy() }
            runCatching { s.surface.release() }
            val ok = s.track >= 0 && s.written > 0 && runCatching { s.muxer.stop() }.isSuccess
            runCatching { s.muxer.release() }
            if (ok) finished(s.file) else s.file.delete()
        }
    }

    /** Runs [action] after every segment still closing has closed. */
    fun afterClosing(action: () -> Unit) = closer.execute(action)
}

/** One artwork's timelapse segments, oldest first. */
internal fun timelapseSegments(dir: File): List<File> =
    dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".mp4") && it.length() > 0 }.sortedBy { it.name }

/**
 * Joins [segments] into one video at [out], without encoding again: samples are copied, their times
 * shifted to follow on. Segments of another size than the last one (the canvas was resized) are left out.
 * Returns the number of frames written.
 */
internal fun joinTimelapse(segments: List<File>, out: FileDescriptor): Int {
    data class Part(val file: File, val format: MediaFormat)
    val parts = segments.mapNotNull { file ->
        runCatching {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(file.path)
                (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                    .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    ?.let { Part(file, it) }
            } finally { ex.release() }
        }.getOrNull()
    }
    if (parts.isEmpty()) return 0
    val last = parts.last().format
    val same = parts.filter {
        it.format.getInteger(MediaFormat.KEY_WIDTH) == last.getInteger(MediaFormat.KEY_WIDTH) &&
            it.format.getInteger(MediaFormat.KEY_HEIGHT) == last.getInteger(MediaFormat.KEY_HEIGHT)
    }
    val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var frames = 0
    try {
        val track = muxer.addTrack(same.first().format)
        muxer.start()
        val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        val total = same.sumOf { part ->
            val ex = MediaExtractor()
            try {
                ex.setDataSource(part.file.path)
                ex.selectTrack((0 until ex.trackCount).first {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                })
                var n = 0
                while (ex.sampleTime >= 0) { n++; ex.advance() }
                n
            } finally { ex.release() }
        }
        val frameUs = timelapseFrameUs(total)
        for (part in same) {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(part.file.path)
                val index = (0 until ex.trackCount).first {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                }
                ex.selectTrack(index)
                while (true) {
                    buffer.clear()
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, frames * frameUs,
                        if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(track, buffer, info)
                    frames++
                    ex.advance()
                }
            } finally { ex.release() }
        }
        muxer.stop()
    } finally { runCatching { muxer.release() } }
    return frames
}

/** Short recordings play slower, so a quick sketch still lasts about [TIMELAPSE_MIN_SECONDS]:
 *  each frame shows for 1/30 s up to 1/10 s. Long recordings stay at 30 frames a second. */
internal fun timelapseFrameUs(frames: Int): Long =
    if (frames <= 0) 1_000_000L / TIMELAPSE_FPS
    else (TIMELAPSE_MIN_SECONDS * 1_000_000L / frames).coerceIn(1_000_000L / TIMELAPSE_FPS, 100_000L)

internal const val TIMELAPSE_MIN_SECONDS = 15

internal val timelapseSupported get() = Build.VERSION.SDK_INT >= 29
