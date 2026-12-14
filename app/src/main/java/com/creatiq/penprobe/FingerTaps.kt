package com.creatiq.penprobe

internal enum class CanvasTap { UNDO, REDO, FULL_SCREEN, FIT }

/**
 * Classifies only overlapping, stationary finger chords, once all fingers are up:
 * two fingers undo, three redo, four toggle full screen. A quick two-finger pinch in fits the canvas. When a chord of three or more is not
 * taken, [missed] says why, so a tap that "does nothing" can be explained.
 */
internal class FingerTaps(private val slop: Float, private val maxTime: Long = 600L,
                          private val landing: Long = 350L) {
    private val down = BooleanArray(32)
    private val originX = FloatArray(32)
    private val originY = FloatArray(32)
    private val lastX = FloatArray(32)
    private val lastY = FloatArray(32)
    private val order = IntArray(2)
    private var started = 0L
    private var count = 0
    private var peak = 0
    private var released = false
    private var blocked = false
    private var why: String? = null
    var moved = false
        private set
    /** Why the last chord of 3+ fingers did nothing, once all fingers are up (cleared by the next touch). */
    var missed: String? = null
        private set
    val fingers get() = peak

    fun reset(time: Long) {
        down.fill(false)
        started = time
        count = 0
        peak = 0
        released = false
        blocked = false
        why = null
        moved = false
        missed = null
    }

    fun block(reason: String = "a pen or palm touched too") {
        if (!blocked) why = reason
        blocked = true
    }

    /**
     * The system took the touch. A still, short chord of three or four fingers still counts as the
     * tap: Xiaomi tablets take close-together fingers before they lift (CanvasLab, built on Compose,
     * gets a cancel as fingers lifting, which is why its redo always worked there).
     */
    fun cancel(time: Long): CanvasTap? {
        if (peak < 3) return null
        val held = time - started
        val reason = when {
            blocked -> why
            moved -> "fingers moved"
            held !in 0L..maxTime -> "held $held ms (max $maxTime)"
            else -> null
        }
        if (reason != null) { missed = "the system took the gesture ($reason)"; return null }
        blocked = true
        return if (peak == 3) CanvasTap.REDO else if (peak == 4) CanvasTap.FULL_SCREEN else null
    }

    fun press(id: Int, x: Float, y: Float, time: Long) {
        if (id !in down.indices || down[id]) { block(); return }
        if (released) block("a finger touched after another lifted")
        else if (peak != 0 && time - started > landing) block("fingers landed ${time - started} ms apart (max $landing)")
        down[id] = true
        originX[id] = x
        originY[id] = y
        lastX[id] = x
        lastY[id] = y
        if (peak < 2 && count < 2) order[count] = id
        count++
        peak = maxOf(peak, count)
        if (peak > 4) block("more than four fingers")
    }

    fun position(id: Int, x: Float, y: Float) {
        if (id !in down.indices || !down[id]) return
        lastX[id] = x
        lastY[id] = y
        if (moved) return
        val dx = x - originX[id]
        val dy = y - originY[id]
        if (dx * dx + dy * dy > slop * slop) moved = true
    }

    fun release(id: Int, time: Long, final: Boolean): CanvasTap? {
        if (id !in down.indices || !down[id]) { block(); return null }
        released = true
        down[id] = false
        count--
        if (!final || count != 0) return null
        val held = time - started
        if (peak == 2 && moved && !blocked && held <= QUICK_PINCH_MS) {
            val a = order[0]; val b = order[1]
            val before = kotlin.math.hypot(originX[b] - originX[a], originY[b] - originY[a])
            val after = kotlin.math.hypot(lastX[b] - lastX[a], lastY[b] - lastY[a])
            if (before > 0f && after / before < QUICK_PINCH_RATIO) { blocked = true; return CanvasTap.FIT }
        }
        val reason = when {
            blocked -> why
            moved -> "fingers moved"
            held !in 0L..maxTime -> "held $held ms (max $maxTime)"
            else -> null
        }
        if (reason != null) {
            if (peak >= 3) missed = reason
            return null
        }
        blocked = true
        return when (peak) { 2 -> CanvasTap.UNDO; 3 -> CanvasTap.REDO; 4 -> CanvasTap.FULL_SCREEN; else -> null }
    }
}

/** A pinch in to under this share of its start span, within this time, fits the canvas. */
private const val QUICK_PINCH_MS = 350L
private const val QUICK_PINCH_RATIO = .6f
