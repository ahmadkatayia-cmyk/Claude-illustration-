package com.creatiq.penprobe

import java.util.Locale
import kotlin.math.hypot

/**
 * Short-horizon prediction of where the pen is going, from its recent velocity.
 * The predicted segment is only drawn on screen for one frame, never stored.
 */
internal class PenPredictor {
    private val xs = FloatArray(4)
    private val ys = FloatArray(4)
    private val ts = LongArray(4)
    private var count = 0

    fun reset() { count = 0 }

    /** Screen-space sample with its event time in milliseconds. */
    fun add(x: Float, y: Float, timeMs: Long) {
        if (count > 0 && ts[(count - 1) % 4] == timeMs) return
        xs[count % 4] = x; ys[count % 4] = y; ts[count % 4] = timeMs
        count++
    }

    /**
     * Predicted screen point [horizonMs] after the newest sample, or null when too few samples or the
     * pen is barely moving. The jump is capped at [maxDistance] pixels so a stop never overshoots far.
     */
    fun predict(horizonMs: Float, maxDistance: Float, out: FloatArray): Boolean {
        if (count < 3) return false
        val n = (count - 1) % 4
        val o = (count - 3) % 4
        val dt = (ts[n] - ts[o]).toFloat()
        if (dt <= 0f || dt > 60f) return false
        var vx = (xs[n] - xs[o]) / dt
        var vy = (ys[n] - ys[o]) / dt
        val speed = hypot(vx, vy)
        if (speed < 0.05f) return false
        val reach = speed * horizonMs
        if (reach > maxDistance) { vx *= maxDistance / reach; vy *= maxDistance / reach }
        out[0] = xs[n] + vx * horizonMs
        out[1] = ys[n] + vy * horizonMs
        return true
    }
}

/** Pen event to on-screen draw call (UI thread), over the last strokes. */
internal class PenLatencyStats(private val capacity: Int = 600) {
    private val samples = ArrayDeque<Long>()
    var strokes = 0
        private set

    fun add(ms: Long) {
        if (ms < 0 || ms > 1000) return
        if (samples.size == capacity) samples.removeFirst()
        samples.addLast(ms)
    }

    fun strokeDone() { strokes++ }

    fun clear() { samples.clear(); strokes = 0 }

    fun report(prediction: Boolean): String {
        if (samples.isEmpty()) return "Draw a few strokes with the S Pen, then open this again."
        val sorted = samples.sorted()
        fun p(q: Double) = sorted[((sorted.size - 1) * q).toInt()]
        return String.format(Locale.US,
            "Pen event → canvas drawn (UI thread)\nSamples: %d from %d strokes\nMedian: %d ms · p90: %d ms · max: %d ms\n\n" +
                "Prediction: %s\nThe screen shows each frame about 1–2 frames (16–33 ms) after it is drawn; " +
                "prediction draws the line that far ahead.",
            sorted.size, strokes, p(.5), p(.9), sorted.last(), if (prediction) "on" else "off")
    }
}

/** How far ahead the predicted segment reaches: about one displayed frame. */
internal const val PREDICTION_MS = 16f

/**
 * StreamLine-style stabilizer in screen space: the stroke follows the pen through a time-based
 * smoothing filter, so it ignores small tremors while staying independent of the pen's sample rate.
 */
internal class Stabilizer {
    var x = 0f
        private set
    var y = 0f
        private set
    private var lastMs = 0L

    fun reset(x: Float, y: Float, timeMs: Long) {
        this.x = x; this.y = y; lastMs = timeMs
    }

    /** Move toward the pen sample. [strength] 0..100: 0 follows exactly, 100 is about 140 ms of lag. */
    fun follow(px: Float, py: Float, timeMs: Long, strength: Int) {
        if (strength <= 0) { x = px; y = py; lastMs = timeMs; return }
        val dt = (timeMs - lastMs).coerceIn(1L, 50L).toFloat()
        lastMs = timeMs
        val tau = 140f * (strength / 100f) * (strength / 100f) + 4f
        val a = 1f - kotlin.math.exp(-dt / tau)
        x += (px - x) * a
        y += (py - y) * a
    }
}

/** Touch and hold this long without moving to pick a color. */
internal const val HOLD_TO_PICK_MS = 380L

/** Touch-and-hold before the eyedropper opens while drawing (longer, so slow small strokes don't pick). */
internal const val EYEDROPPER_HOLD_MS = 650L
