package com.creatiq.penprobe

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/**
 * The Brush and Smudge icons of the published Creatiq, redrawn as vectors on a 48-unit grid
 * (traced from the app). Parts are drawn with a thin outline in the background color, so where
 * they touch (handle, ferrule, head; hand and smear) a small gap shows, as in the original.
 */
internal enum class ClassicIcon {
    BRUSH, SMUDGE;

    private val parts: List<Path> by lazy {
        when (this) {
            BRUSH -> listOf(
                path { moveTo(14f, 41.6f); cubicTo(15.5f, 39.4f, 24f, 38.6f, 31.8f, 36.6f)
                    cubicTo(31.4f, 38.8f, 28f, 40.6f, 24f, 41.4f); cubicTo(20f, 42.2f, 16.5f, 42.4f, 14f, 41.6f) },
                path { moveTo(18.4f, 24f); cubicTo(23.4f, 23.4f, 27.2f, 26.8f, 26.6f, 31f)
                    cubicTo(26.1f, 34.4f, 22.6f, 36.4f, 18.8f, 36.6f); lineTo(11f, 37.2f)
                    cubicTo(13.2f, 35.6f, 14.4f, 34f, 14.8f, 31.8f); cubicTo(15f, 28f, 15.8f, 24.6f, 18.4f, 24f) },
                path { moveTo(21.8f, 21.9f); lineTo(25.8f, 19.6f); lineTo(29.6f, 23.4f); lineTo(27.2f, 26.2f) },
                path { moveTo(35.2f, 6.2f); quadTo(37.8f, 5.4f, 38.4f, 7.6f); lineTo(32.4f, 19.6f)
                    quadTo(31.4f, 21.6f, 29.6f, 21.4f); lineTo(26.6f, 19.6f); quadTo(27.4f, 13.2f, 35.2f, 6.2f) },
            )
            SMUDGE -> listOf(
                path { moveTo(10.8f, 34.4f); cubicTo(12.4f, 33.8f, 14.2f, 34.4f, 15.2f, 35.6f)
                    cubicTo(17.6f, 36.2f, 21.6f, 35.8f, 26f, 35.8f); lineTo(26.4f, 38.6f)
                    cubicTo(24.8f, 40.4f, 22f, 41.8f, 17f, 41.8f); cubicTo(12f, 41.8f, 9f, 40f, 9.2f, 37.4f)
                    cubicTo(9.3f, 36f, 9.8f, 34.9f, 10.8f, 34.4f) },
                path { moveTo(31f, 6.8f); cubicTo(37f, 7f, 40.8f, 11f, 40.6f, 16f); cubicTo(40.4f, 20f, 38.8f, 23f, 37f, 24.6f)
                    lineTo(35.6f, 26.4f); quadTo(33f, 27.8f, 30.6f, 27.6f); lineTo(28f, 28.2f); quadTo(26f, 28f, 24.2f, 27.6f)
                    lineTo(21f, 33.2f); quadTo(19.6f, 35.2f, 17.4f, 34.8f); quadTo(15.4f, 34.2f, 15.8f, 32.4f)
                    lineTo(18.6f, 26.4f); quadTo(17.4f, 24f, 17.2f, 21f); quadTo(17f, 18.6f, 18.6f, 17.6f)
                    cubicTo(19.4f, 12f, 24.6f, 7.2f, 31f, 6.8f) },
            )
        }
    }
    /** Smudge: the fading end of the smear, drawn first at part strength. */
    private val faint: Path? by lazy {
        if (this == SMUDGE) path { moveTo(25.6f, 35.2f); lineTo(32.6f, 35f); lineTo(32.4f, 37f); lineTo(30f, 38.4f); lineTo(25.8f, 38.8f) }
        else null
    }
    /** Smudge: the lines between the curled fingers and around the thumb. */
    private val cuts: Path? by lazy {
        if (this != SMUDGE) null else Path().apply {
            moveTo(26.6f, 23f); lineTo(24.6f, 27.6f)
            moveTo(31.6f, 23f); lineTo(29.4f, 27.4f)
            moveTo(34.6f, 23f); lineTo(32.8f, 26.6f)
            moveTo(21.4f, 18.8f); quadTo(21.8f, 20.6f, 20.6f, 21.8f)
        }
    }

    /** Draws the icon centered at ([x], [y]) filling about 80% of [size]. */
    fun draw(canvas: Canvas, paint: Paint, x: Float, y: Float, size: Float, fill: Int, background: Int, alpha: Int) {
        val k = size * .8f / 36f
        val saved = canvas.save()
        canvas.translate(x - 25f * k, y - 24f * k)
        canvas.scale(k, k)
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        faint?.let {
            paint.style = Paint.Style.FILL
            paint.color = fill
            paint.alpha = alpha * 115 / 255
            canvas.drawPath(it, paint)
        }
        for (part in parts) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f
            paint.color = background
            canvas.drawPath(part, paint)
            paint.style = Paint.Style.FILL
            paint.color = fill
            paint.alpha = alpha
            canvas.drawPath(part, paint)
        }
        cuts?.let {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = background
            canvas.drawPath(it, paint)
        }
        canvas.restoreToCount(saved)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    companion object {
        fun of(tool: EditorTool) = when (tool) {
            EditorTool.BRUSH -> BRUSH
            EditorTool.SMUDGE -> SMUDGE
            else -> null
        }
        private inline fun path(build: Path.() -> Unit) = Path().apply { build(); close() }
    }
}
