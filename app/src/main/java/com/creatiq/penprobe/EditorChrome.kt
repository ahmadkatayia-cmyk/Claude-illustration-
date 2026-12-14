package com.creatiq.penprobe

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar

/** Physical left-to-right order, independently of the system locale. */
internal enum class EditorTool(val label: String, val asset: Rect?) {
    GALLERY("Gallery", Rect(51, 104, 265, 317)),
    ACTIONS("Actions", Rect(308, 95, 525, 306)),
    ADJUSTMENTS("Adjustments", Rect(562, 116, 751, 297)),
    TRANSFORM("Transform", Rect(803, 115, 1000, 306)),
    SELECTION("Selection", Rect(1050, 116, 1240, 310)),
    SIZE_OPACITY("Show or hide size and opacity", Rect(57, 442, 253, 653)),
    SMUDGE("Smudge", Rect(27, 875, 218, 1090)),
    BRUSH("Brush", Rect(302, 859, 472, 1089)),
    ERASER("Eraser", Rect(546, 897, 741, 1075)),
    LAYERS("Layers", Rect(804, 889, 988, 1081)),
    COLOR("Color", null)
}

internal class EditorStrip(context: Context, onTool: (EditorTool) -> Unit) : HorizontalScrollView(context) {
    private val icons = mutableMapOf<EditorTool, EditorIcon>()

    init {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        background = null
        setBackgroundColor(Color.BLACK)
        overScrollMode = View.OVER_SCROLL_NEVER
        val source = resources.getIdentifier("creatiq_editor_icons", "raw", context.packageName)
        val sheet = BitmapFactory.decodeResource(resources, source, BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
        val row = LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        // Tablets: Gallery, Actions, Adjustments, Transform and Selection sit on the left, the painting
        // tools on the right (a stretching gap between them). Phones keep one row at the right.
        val wide = resources.configuration.smallestScreenWidthDp >= 600
        if (wide) row.setPadding(dp(10), 0, 0, 0)
        for (tool in EditorTool.entries) {
            val icon = EditorIcon(context, tool.asset, sheet, tool.label, classic = ClassicIcon.of(tool))
            icon.setOnClickListener { onTool(tool) }
            // Color stays put outside the scrolling row (see [colorIcon]), so dragging it never scrolls the bar.
            if (tool != EditorTool.COLOR) row.addView(icon, LinearLayout.LayoutParams(dp(50), dp(55)))
            if (wide && tool == EditorTool.SELECTION) row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            icons[tool] = icon
        }
        addView(row, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    private var openAtEnd = true
    private var lastWidth = -1

    fun showFromColor() {
        openAtEnd = true
        post {
            if (openAtEnd && isShown && width > 0 && !isLayoutRequested) {
                anchorEnd()
                openAtEnd = false
            }
        }
    }

    private fun anchorEnd() {
        scrollTo((getChildAt(0).width - width).coerceAtLeast(0), 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (width > 0 && (openAtEnd || width != lastWidth)) {
            anchorEnd()
            openAtEnd = false
        }
        lastWidth = width
    }

    operator fun get(tool: EditorTool) = checkNotNull(icons[tool])
    /** The color swatch, placed by the activity at the fixed end of the toolbar. */
    val colorIcon get() = get(EditorTool.COLOR)
    private fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
}

internal class EditorIcon(context: Context, private val source: Rect?, private val sheet: Bitmap?,
                          title: String, private val square: Boolean = false,
                          private val classic: ClassicIcon? = null) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val area = RectF()
    private val box = RectF()
    private val clip = Path()
    private val d get() = resources.displayMetrics.density
    var swatch = 0xff176dff.toInt()
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Draw an eyedropper on the swatch: this button picks a color from the canvas. */
    var dropper = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The picker is waiting for a touch on the canvas. */
    var armed = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val glyph = Path()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = title
        tooltipText = title
        background = RippleDrawable(ColorStateList.valueOf(0x22ffffff), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = (minOf(width, height).toFloat() - 4f * d).coerceAtLeast(0f)
        val x = width / 2f
        val y = height / 2f
        val radius = size / 2f
        box.set(x - radius, y - radius, x + radius, y + radius)
        paint.style = Paint.Style.FILL
        if (source == null) {
            paint.color = swatch
            if (square) canvas.drawRoundRect(box, 6f * d, 6f * d, paint)
            else canvas.drawCircle(x, y, radius - d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = if (armed) 0xff54c7eb.toInt() else 0xffbdc7d1.toInt()
            if (armed) paint.strokeWidth = 2.5f * d
            if (square) canvas.drawRoundRect(box, 6f * d, 6f * d, paint)
            else canvas.drawCircle(x, y, radius - d, paint)
            if (dropper) {
                // An eyedropper, white or black, whichever reads on the swatch.
                val light = (Color.red(swatch) * 299 + Color.green(swatch) * 587 + Color.blue(swatch) * 114) / 1000 > 150
                val k = size / 24f
                glyph.rewind()
                glyph.moveTo(14.5f, 6.5f); glyph.lineTo(17.5f, 9.5f)
                glyph.moveTo(16f, 8f); glyph.lineTo(7.5f, 16.5f); glyph.lineTo(6.5f, 19f); glyph.lineTo(5f, 17.5f)
                glyph.lineTo(7.5f, 16.5f)
                glyph.moveTo(15.5f, 5.5f); glyph.lineTo(17f, 4f); glyph.lineTo(20f, 7f); glyph.lineTo(18.5f, 8.5f)
                canvas.save()
                canvas.translate(x - 12f * k, y - 12f * k)
                canvas.scale(k, k)
                paint.strokeWidth = 1.9f
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.color = if (light) 0xff15181c.toInt() else Color.WHITE
                canvas.drawPath(glyph, paint)
                canvas.restore()
            }
        } else if (classic != null) {
            // Brush and Smudge as in the first Creatiq: flat white, blue while chosen.
            paint.color = 0xff0d0d0e.toInt()
            canvas.drawCircle(x, y, radius, paint)
            classic.draw(canvas, paint, x, y, size, if (isSelected) 0xff3d9df5.toInt() else 0xfff2f2f4.toInt(),
                0xff0d0d0e.toInt(), if (isEnabled) 255 else 70)
            return
        } else if (sheet != null) {
            val factor = (size * .86f) / maxOf(source.width(), source.height())
            val halfW = source.width() * factor / 2f
            val halfH = source.height() * factor / 2f
            area.set(x - halfW, y - halfH, x + halfW, y + halfH)
            paint.color = 0xff0d0d0e.toInt()
            canvas.drawCircle(x, y, radius, paint)
            clip.rewind()
            clip.addCircle(x, y, radius, Path.Direction.CW)
            val saved = canvas.save()
            canvas.clipPath(clip)
            paint.alpha = if (isEnabled) 255 else 70
            canvas.drawBitmap(sheet, source, area, paint)
            canvas.restoreToCount(saved)
        }
        if (isSelected) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.color = 0xff258bfd.toInt()
            canvas.drawCircle(x, y, (radius - d).coerceAtLeast(0f), paint)
        }
    }
}

internal class VerticalToolSlider(context: Context, name: String) : FrameLayout(context) {
    val seek = SeekBar(context).apply {
        rotation = -90f
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        contentDescription = name
        max = 99
        splitTrack = false
        progressTintList = ColorStateList.valueOf(0xffa9a9ac.toInt())
        progressBackgroundTintList = ColorStateList.valueOf(0xff808087.toInt())
        thumbTintList = ColorStateList.valueOf(0xffefeff3.toInt())
        val d = resources.displayMetrics.density
        setPadding((10*d).toInt(), 0, (10*d).toInt(), 0)
    }

    init {
        background = GradientDrawable().apply {
            cornerRadius = 19f * resources.displayMetrics.density
            setColor(0xff515154.toInt())
            setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1), 0xff939396.toInt())
        }
        addView(seek, LayoutParams(0, 0))
    }

    // The seek bar is measured as horizontal but its hit-testing and drawing rotate together.
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = MeasureSpec.getSize(h)
        seek.measure(MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val childWidth = seek.measuredWidth
        val childHeight = seek.measuredHeight
        val x = (width - childWidth) / 2
        val y = (height - childHeight) / 2
        seek.layout(x, y, x + childWidth, y + childHeight)
    }
}
