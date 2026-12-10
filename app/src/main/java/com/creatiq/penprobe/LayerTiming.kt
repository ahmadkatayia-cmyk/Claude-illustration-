package com.creatiq.penprobe

import java.util.Locale

internal enum class LayerAction(val label: String) {
    SELECT("Select"), HIDE("Hide"), SHOW("Show")
}

internal data class LayerRebuildTiming(
    val belowNs: Long,
    val aboveNs: Long,
    val activeNs: Long,
    val masksAndClipsNs: Long,
    val belowReused: Int = 0,
    val belowTotal: Int = 0,
    val aboveReused: Int = 0,
    val aboveTotal: Int = 0,
    val rasterGroupHits: Int = 0,
    val rasterGroupsHeld: Int = 0,
    /** How the active layer was prepared: keep, gpu (shown from its GPU copy), copy, replay, repair, append. */
    val activeKind: String = ""
)

internal enum class LayerFrameStage(val label: String) { SUBMITTED("submitted"), DRAW_START("draw start") }

internal sealed interface LayerFrameResult {
    data object Pending : LayerFrameResult
    data object Unavailable : LayerFrameResult
    data class Measured(val ms: Long, val stage: LayerFrameStage) : LayerFrameResult
}

internal class LayerResponseFrames {
    var canvas: LayerFrameResult = LayerFrameResult.Pending
    var controls: LayerFrameResult = LayerFrameResult.Pending

    fun canvas(result: LayerFrameResult) { canvas = result }
    fun controls(result: LayerFrameResult) { controls = result }
}

internal data class LayerTimingSample(
    val action: LayerAction,
    val layer: String,
    val layerCount: Int,
    val canvasNs: Long,
    val controlsNs: Long,
    val rebuild: LayerRebuildTiming? = null,
    val frames: LayerResponseFrames? = null
)

internal class LayerTiming(private val capacity: Int = 6) {
    private val samples = ArrayDeque<LayerTimingSample>()

    init { require(capacity > 0) }

    fun record(sample: LayerTimingSample) {
        if (samples.size == capacity) samples.removeFirst()
        samples.addLast(sample)
    }

    fun clear() = samples.clear()

    fun report(): String {
        if (samples.isEmpty()) return "Select a different layer, then tap Hide or Show, to collect timings."
        return samples.reversed().joinToString("\n\n", postfix =
            "\n\nTotal is work during the tap handler. Frame timings run from touch release (or click for keyboard) to frame submission or draw start, not physical screen display.") {
            "${it.action.label} · ${it.layer} · ${it.layerCount} layers\n" +
                "Canvas update: ${timingMs(it.canvasNs)}\n" +
                "Layer controls: ${timingMs(it.controlsNs)}\n" +
                "Total: ${timingMs(it.canvasNs + it.controlsNs)}" +
                (it.rebuild?.let { phase ->
                    "\nBelow: ${timingMs(phase.belowNs)} · Above: ${timingMs(phase.aboveNs)}" +
                        "\nActive: ${timingMs(phase.activeNs)} · Mask/clip setup: ${timingMs(phase.masksAndClipsNs)}" +
                        (if (phase.belowTotal > 0) "\nBelow groups reused: ${phase.belowReused}/${phase.belowTotal}" else "") +
                        (if (phase.aboveTotal > 0) "\nAbove groups reused: ${phase.aboveReused}/${phase.aboveTotal}" else "") +
                        (if (phase.rasterGroupsHeld > 0)
                            "\nIndependent group hits: ${phase.rasterGroupHits} · Cached: ${phase.rasterGroupsHeld}" else "")
                } ?: "") +
                (it.frames?.let { frames ->
                    "\nTap to canvas frame: ${describeFrame(frames.canvas)}" +
                        "\nTap to layer list frame: ${describeFrame(frames.controls)}"
                } ?: "")
        }
    }
}

private fun timingMs(ns: Long): String = String.format(Locale.US, "%.1f ms", ns / 1_000_000.0)

private fun describeFrame(result: LayerFrameResult): String = when (result) {
    LayerFrameResult.Pending -> "pending"
    LayerFrameResult.Unavailable -> "not captured"
    is LayerFrameResult.Measured -> "${result.ms} ms (${result.stage.label})"
}

/** One successful gallery open, timed from the accepted open request. */
internal data class ProjectOpenTiming(
    val width: Int,
    val height: Int,
    val layerCount: Int,
    val beforeReadNs: Long,
    val readNs: Long,
    val beforePrepareNs: Long,
    val prepareNs: Long,
    val finishUiNs: Long,
    val rebuild: LayerRebuildTiming?,
    val frames: LayerResponseFrames,
    val retainedCanvas: Boolean = false,
    val diskCheckpoint: Boolean = false,
    val cacheReadNs: Long = 0L
) {
    fun report(): String = buildString {
        append("${width}×${height} · ${layerCount} layers\n\n")
        append("Read & decode project: ${timingMs(readNs)}\n")
        append("Prepare canvas: ${timingMs(prepareNs)}\n")
        append(when {
            retainedCanvas -> "Canvas buffers: reused\n"
            diskCheckpoint -> "Canvas buffers: disk checkpoint\n"
            else -> "Canvas buffers: rebuilt\n"
        })
        if (cacheReadNs > 0) append("Read disk checkpoint: ${timingMs(cacheReadNs)}\n")
        rebuild?.let {
            append("  Below: ${timingMs(it.belowNs)} · Above: ${timingMs(it.aboveNs)}\n")
            append("  Active: ${timingMs(it.activeNs)} · Mask/clip setup: ${timingMs(it.masksAndClipsNs)}\n")
        }
        append("Before file read: ${timingMs(beforeReadNs)}\n")
        append("Wait for editor: ${timingMs(beforePrepareNs)}\n")
        append("Show editor controls: ${timingMs(finishUiNs)}\n\n")
        append("Open request to first canvas frame: ${describeFrame(frames.canvas)}\n\n")
        append("Frame submission (or draw start) is not physical screen display. Background warmup is separate.")
    }
}

internal data class CanvasOpenResult(val phases: LayerRebuildTiming?, val retainedCanvas: Boolean,
                                    val diskCheckpoint: Boolean = false)
