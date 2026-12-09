package com.creatiq.penprobe

internal enum class CanvasTap { UNDO, REDO }

/** Classifies only overlapping, stationary finger chords, once all fingers are up. */
internal class FingerTaps(private val slop: Float, private val maxTime: Long = 300L) {
    private val down = BooleanArray(32)
    private val originX = FloatArray(32)
    private val originY = FloatArray(32)
    private var started = 0L
    private var count = 0
    private var peak = 0
    private var released = false
    private var blocked = false
    var moved = false
        private set

    fun reset(time: Long) {
        down.fill(false)
        started = time
        count = 0
        peak = 0
        released = false
        blocked = false
        moved = false
    }

    fun block() { blocked = true }

    fun press(id: Int, x: Float, y: Float, time: Long) {
        if (id !in down.indices || down[id]) { block(); return }
        if (released || (peak != 0 && time - started > 150L)) block()
        down[id] = true
        originX[id] = x
        originY[id] = y
        count++
        peak = maxOf(peak, count)
        if (peak > 3) block()
    }

    fun position(id: Int, x: Float, y: Float) {
        if (moved || id !in down.indices || !down[id]) return
        val dx = x - originX[id]
        val dy = y - originY[id]
        if (dx * dx + dy * dy > slop * slop) moved = true
    }

    fun release(id: Int, time: Long, final: Boolean): CanvasTap? {
        if (id !in down.indices || !down[id]) { block(); return null }
        released = true
        down[id] = false
        count--
        if (!final || count != 0 || blocked || moved || time - started !in 0L..maxTime) return null
        blocked = true
        return when (peak) { 2 -> CanvasTap.UNDO; 3 -> CanvasTap.REDO; else -> null }
    }
}
