package com.creatiq.penprobe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

internal enum class LayerGlyph { STACK, DUPLICATE, DELETE }

internal class LayerPanelGlyph(context: Context, private val kind: LayerGlyph) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    private val rect = RectF()
    private val density get() = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = 24f * density
        val saved = canvas.save()
        canvas.translate((width - side) / 2, (height - side) / 2)
        canvas.scale(side / 24, side / 24)
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 1.8f
        paint.color = when (kind) {
            LayerGlyph.STACK -> 0xff78bdfb.toInt()
            else -> if (isEnabled) 0xfff2f5fc.toInt() else 0xff92959c.toInt()
        }
        when (kind) {
            LayerGlyph.STACK -> {
                line.rewind()
                line.moveTo(12f, 4f); line.lineTo(21f, 9f); line.lineTo(12f,14f); line.lineTo(3f,9f)
                line.close()
                canvas.drawPath(line,paint)
                line.rewind()
                line.moveTo(3f,13f); line.lineTo(12f,18f); line.lineTo(21f,13f)
                canvas.drawPath(line,paint)
                line.rewind()
                line.moveTo(3f,17f); line.lineTo(12f,22f); line.lineTo(21f,17f)
                canvas.drawPath(line,paint)
            }
            LayerGlyph.DUPLICATE -> {
                line.rewind()
                line.moveTo(4f, 15f); line.lineTo(4f, 4f); line.lineTo(15f, 4f); line.lineTo(15f, 7f)
                canvas.drawPath(line,paint)
                rect.set(8f, 8f, 21f, 21f)
                canvas.drawRoundRect(rect, 2f, 2f, paint)
                canvas.drawLine(11f, 14.5f, 18f, 14.5f, paint)
                canvas.drawLine(14.5f, 11f, 14.5f, 18f, paint)
            }
            LayerGlyph.DELETE -> {
                canvas.drawLine(4f, 6f, 20f, 6f, paint)
                canvas.drawLine(9f, 3f, 15f, 3f, paint)
                line.rewind()
                line.moveTo(6f, 7f); line.lineTo(7.5f, 21f); line.lineTo(16.5f, 21f); line.lineTo(18f, 7f)
                canvas.drawPath(line, paint)
                canvas.drawLine(10f, 10f, 10.5f, 17f, paint)
                canvas.drawLine(14f, 10f, 13.5f, 17f, paint)
            }
        }
        canvas.restoreToCount(saved)
    }
}
