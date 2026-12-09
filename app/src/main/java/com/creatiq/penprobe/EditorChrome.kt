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
    ADJUSTMENTS("Adjustments · not available yet", Rect(562, 116, 751, 297)),
    TRANSFORM("Transform", Rect(803, 115, 1000, 306)),
    SELECTION("Selection", Rect(1050, 116, 1240, 310)),
    SIZE_OPACITY("Show or hide size and opacity", Rect(57, 442, 253, 653)),
    SMUDGE("Smudge · not available yet", Rect(298, 433, 527, 659)),
    BRUSH("Brush", Rect(550, 429, 758, 656)),
    ERASER("Eraser", Rect(803, 451, 1026, 660)),
    LAYERS("Layers", Rect(1050, 445, 1240, 618)),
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
            inPreferredConfig = Bitmap.Config.RGB_565
        })
        val row = LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        for (tool in EditorTool.entries) {
            val icon = EditorIcon(context, tool.asset, sheet, tool.label)
            icon.setOnClickListener { onTool(tool) }
            row.addView(icon, LinearLayout.LayoutParams(dp(50), dp(55)))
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
    private fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
}

internal class EditorIcon(context: Context, private val source: Rect?, private val sheet: Bitmap?,
                          title: String, private val square: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val area = RectF()
    private val box = RectF()
    private val clip = Path()
    private val d get() = resources.displayMetrics.density
    var swatch = 0xff176dff.toInt()
        set(value) { if (field != value) { field = value; invalidate() } }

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
            paint.color = 0xffbdc7d1.toInt()
            if (square) canvas.drawRoundRect(box, 6f * d, 6f * d, paint)
            else canvas.drawCircle(x, y, radius - d, paint)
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
