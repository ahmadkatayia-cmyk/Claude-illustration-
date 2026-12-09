package com.creatiq.penprobe

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver

/** One-shot, bounded probes for the canvas and the separate layers dialog window. */
internal class LayerFrameProbe {
    private val main = Handler(Looper.getMainLooper())
    private var pending: (() -> Unit)? = null

    fun cancel() {
        pending?.invoke()
        pending = null
    }

    fun arm(tapMs: Long, frames: LayerResponseFrames, canvas: View, controls: View? = null) {
        cancel()
        val stopCanvas = watch(canvas, tapMs, frames::canvas)
        val stopControls = controls?.let { watch(it, tapMs, frames::controls) }
        val timeout = Runnable { cancel() }
        pending = {
            main.removeCallbacks(timeout)
            stopCanvas()
            stopControls?.invoke()
        }
        main.postDelayed(timeout, 2_000)
    }

    private fun watch(view: View, tapMs: Long, set: (LayerFrameResult) -> Unit): () -> Unit {
        val observer = view.viewTreeObserver
        if (!view.isAttachedToWindow || !observer.isAlive) {
            set(LayerFrameResult.Unavailable)
            return {}
        }
        // All updates to a sample are on the main thread. Capture the timestamp first,
        // without adding any delay from dispatching the callback to the report.
        var finished = false
        fun publish(stage: LayerFrameStage) {
            val ms = (SystemClock.uptimeMillis() - tapMs).coerceAtLeast(0)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!finished) { finished = true; set(LayerFrameResult.Measured(ms, stage)) }
            } else main.post {
                if (!finished) { finished = true; set(LayerFrameResult.Measured(ms, stage)) }
            }
        }
        fun expire() {
            if (!finished) { finished = true; set(LayerFrameResult.Unavailable) }
        }
        if (Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated) {
            val commit = Runnable { publish(LayerFrameStage.SUBMITTED) }
            observer.registerFrameCommitCallback(commit)
            return {
                expire()
                if (observer.isAlive) observer.unregisterFrameCommitCallback(commit)
            }
        }
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (finished) return
                publish(LayerFrameStage.DRAW_START)
                main.post { if (observer.isAlive) observer.removeOnDrawListener(this) }
            }
        }
        observer.addOnDrawListener(listener)
        return {
            expire()
            if (observer.isAlive) observer.removeOnDrawListener(listener)
        }
    }
}
