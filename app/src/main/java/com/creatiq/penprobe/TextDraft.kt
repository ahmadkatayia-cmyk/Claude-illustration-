package com.creatiq.penprobe

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** How text looks. Sizes are fractions of the canvas height, so the preview and the result match. */
internal data class TextStyle(
    val typeface: Typeface = Typeface.SANS_SERIF,
    val sizeFraction: Float = .06f,
    val align: Layout.Alignment = Layout.Alignment.ALIGN_CENTER,
    /** Space between letters, in em (Paint.letterSpacing). */
    val tracking: Float = 0f,
    /** Line height multiplier. */
    val leading: Float = 1f,
    val underline: Boolean = false,
    val outline: Boolean = false,
    val caps: Boolean = false,
    val opacity: Float = 1f,
)

/** Text being written on the canvas: placed by its center in document pixels. */
internal class TextDraft(var text: String, var style: TextStyle, var cx: Float, var cy: Float, val color: () -> Int)

/** The same layout draws the live preview and the final layer. */
internal fun buildTextLayout(text: String, s: TextStyle, color: Int, docW: Int, docH: Int): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = s.typeface
        this.color = color or 0xff000000.toInt()
        alpha = (s.opacity * 255).toInt().coerceIn(0, 255)
        textSize = (docH * s.sizeFraction).coerceAtLeast(4f)
        letterSpacing = s.tracking
        isUnderlineText = s.underline
        if (s.outline) {
            style = Paint.Style.STROKE
            strokeWidth = textSize * .045f
            strokeJoin = Paint.Join.ROUND
        }
    }
    val shown = if (s.caps) text.uppercase() else text
    val width = (docW * .9f).toInt().coerceAtLeast(1)
    return StaticLayout.Builder.obtain(shown, 0, shown.length, paint, width)
        .setAlignment(s.align).setLineSpacing(0f, s.leading).setIncludePad(false).build()
}
