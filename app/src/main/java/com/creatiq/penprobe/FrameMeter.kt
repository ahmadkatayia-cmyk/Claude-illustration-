package com.creatiq.penprobe

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window

/**
 * Creatiq GL (testing): measures every frame while two fingers move the canvas, then shows how
 * smooth it was: frames per second, slow frames, and where a frame's time went (app, GPU).
 */
internal class FrameMeter(private val window: Window, private val navigating: () -> Boolean,
                          private val layers: () -> Int, private val report: (String) -> Unit) {
    private val thread = HandlerThread("frame-meter").apply { start() }
    private val handler = Handler(thread.looper)
    private val totals = ArrayList<Long>()
    private val gpus = ArrayList<Long>()
    private var first = 0L
    private var last = 0L

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        if (!navigating()) return@OnFrameMetricsAvailableListener
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val start = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (totals.isEmpty()) first = start
        last = start
        totals += total
        if (Build.VERSION.SDK_INT >= 31) gpus += metrics.getMetric(FrameMetrics.GPU_DURATION)
    }

    fun start() = window.addOnFrameMetricsAvailableListener(listener, handler)

    /** Called when a gesture ends: report after the last frames arrive. */
    fun gestureEnded() {
        val count = layers()
        handler.postDelayed({
            if (totals.size >= 8) {
                val refresh = window.windowManager.defaultDisplay.refreshRate.coerceAtLeast(30f)
                val budget = 1_000_000_000L / refresh
                val seconds = (last - first) / 1e9
                val fps = if (seconds > 0) (totals.size - 1) / seconds else 0.0
                val sorted = totals.sorted()
                val slow = totals.count { it > budget * 1.5 }
                fun ms(ns: Long) = "%.1f".format(ns / 1e6)
                val gpu = if (gpus.isEmpty()) "" else " · GPU avg ${ms(gpus.sum() / gpus.size)} max ${ms(gpus.max())} ms"
                val text = "Pan/zoom · $count layers · ${"%.0f".format(fps)} fps (screen ${"%.0f".format(refresh)}) · " +
                    "$slow slow of ${totals.size} · frame avg ${ms(totals.sum() / totals.size)} " +
                    "worst ${ms(sorted.last())} ms$gpu"
                report(text)
            }
            totals.clear(); gpus.clear()
        }, 300)
    }
}
