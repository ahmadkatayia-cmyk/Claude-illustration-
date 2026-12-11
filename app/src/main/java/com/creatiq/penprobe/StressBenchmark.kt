package com.creatiq.penprobe

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.view.Choreographer
import java.util.Locale

/** One measured step: [work] runs on the UI thread and its duration is recorded. */
internal class BenchmarkStep(val group: String, val label: String, val work: () -> LayerRebuildTiming?)

/**
 * Runs steps one per frame so each result includes a real chance to draw.
 * Records the synchronous work time and the time until the next frame callback.
 */
internal class StressBenchmark(
    private val steps: List<BenchmarkStep>,
    private val onProgress: (done: Int, total: Int) -> Unit,
    private val onFinished: (List<Result>) -> Unit
) {
    class Result(val group: String, val label: String, val workNs: Long, val frameNs: Long,
                 val phases: LayerRebuildTiming?)

    private val results = ArrayList<Result>(steps.size)
    /** The steps measured so far (for a report when the run is stopped early). */
    val partial: List<Result> get() = results.toList()
    private var index = 0
    private var stepStart = 0L
    private var pendingWork = 0L
    private var pendingPhases: LayerRebuildTiming? = null
    @Volatile private var cancelled = false

    fun start() {
        // Let the opened project draw once before the first measured step.
        Choreographer.getInstance().postFrameCallback { Choreographer.getInstance().postFrameCallback(::next) }
    }

    fun cancel() { cancelled = true }

    private fun next(@Suppress("UNUSED_PARAMETER") frameTimeNs: Long) {
        if (cancelled) return
        if (index > 0) {
            val step = steps[index - 1]
            results += Result(step.group, step.label, pendingWork, SystemClock.elapsedRealtimeNanos() - stepStart,
                pendingPhases)
            onProgress(index, steps.size)
        }
        if (index == steps.size) {
            onFinished(results)
            return
        }
        val step = steps[index++]
        stepStart = SystemClock.elapsedRealtimeNanos()
        pendingPhases = step.work()
        pendingWork = SystemClock.elapsedRealtimeNanos() - stepStart
        Choreographer.getInstance().postFrameCallback(::next)
    }
}

internal object BenchmarkReport {
    private fun ms(ns: Long) = String.format(Locale.US, "%.1f", ns / 1_000_000.0)

    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)]

    fun memory(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val system = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        fun mb(bytes: Long) = "${bytes / 1_048_576} MB"
        return "App total (PSS): ${info.totalPss / 1024} MB\n" +
            "Native heap: ${mb(Debug.getNativeHeapAllocatedSize())}\n" +
            "Java heap: ${mb(runtime.totalMemory() - runtime.freeMemory())} of ${mb(runtime.maxMemory())}\n" +
            "Graphics: ${info.getMemoryStat("summary.graphics") ?: "?"} KB\n" +
            "Device RAM: ${mb(system.totalMem)} · Free: ${mb(system.availMem)}" +
            (if (system.lowMemory) " · LOW" else "")
    }

    fun build(context: Context, title: String, openNs: Long, openPhases: LayerRebuildTiming?,
              results: List<StressBenchmark.Result>, buffers: String, memoryBefore: String): String = buildString {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        append("Creatiq benchmark · ").append(title).append('\n')
        append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" · heap class ").append(am.memoryClass).append('/').append(am.largeMemoryClass).append(" MB\n\n")
        append("Open project: ").append(ms(openNs)).append(" ms")
        openPhases?.let {
            append(" (below ").append(ms(it.belowNs)).append(", above ").append(ms(it.aboveNs))
                .append(", active ").append(ms(it.activeNs)).append(')')
        }
        append("\n\n")
        append("Work = tap handler on UI thread. Frame = until next frame.\n")
        append("Group · count · work median / p90 / max · frame median / max (ms)\n")
        for ((group, items) in results.groupBy { it.group }) {
            val work = items.map { it.workNs }.sorted()
            val frame = items.map { it.frameNs }.sorted()
            append(group).append(" · ").append(items.size).append(" · ")
                .append(ms(percentile(work, .5))).append(" / ").append(ms(percentile(work, .9)))
                .append(" / ").append(ms(work.last())).append(" · ")
                .append(ms(percentile(frame, .5))).append(" / ").append(ms(frame.last())).append('\n')
        }
        val slowest = results.sortedByDescending { it.workNs }.take(5)
        append("\nSlowest steps:\n")
        for (r in slowest) {
            append("  ").append(r.label).append(" · ").append(ms(r.workNs)).append(" ms\n")
            r.phases?.let {
                append("    layers ").append(ms(it.belowNs + it.aboveNs)).append(" · active ").append(ms(it.activeNs))
                    .append(" · mask/setup ").append(ms(it.masksAndClipsNs))
                    .append(" · cache hits ").append(it.rasterGroupHits).append('/').append(it.rasterGroupsHeld)
                    .append(if (it.activeKind.isNotEmpty()) " · active: ${it.activeKind}" else "").append('\n')
            }
        }
        append("\nMemory before:\n").append(memoryBefore).append("\n\nMemory after:\n").append(memory(context))
        append("\n").append(buffers)
    }
}
