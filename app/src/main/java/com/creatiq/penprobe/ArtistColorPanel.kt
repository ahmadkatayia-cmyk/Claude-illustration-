package com.creatiq.penprobe

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.*

internal fun colorHex(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0').uppercase(Locale.ROOT)

internal class ArtistColorPanel(
    private val context: Context,
    initial: ArtistColor,
    private val previous: ArtistColor,
    private val host: FrameLayout,
    tab: ColorTab,
    harmony: ColorHarmony,
    private val onColor: (ArtistColor) -> Unit,
    private val onClose: (ColorTab, ColorHarmony) -> Unit
) {
    private val picker = ColorPanelState(initial, tab, harmony)
    /** Tablets get the whole panel 30% larger: wheel, swatches, tabs and text. */
    private val scale = if (context.resources.configuration.smallestScreenWidthDp >= 600) 1.3f else 1f
    private val dp: (Int) -> Int = { (context.resources.displayMetrics.density * scale * it + .5f).toInt() }
    private val body = column()
    private val contents = column()
    private val inner = column()
    private val tabs = horizontal()
    private val scroller = ScrollView(context)
    private val tabButtons = mutableListOf<Pair<LinearLayout, View>>()
    private val swatch = View(context)
    private val backdrop = FrameLayout(context)
    private var sync: () -> Unit = {}
    private var opened = false
    private var panelWidth = 0

    fun show() {
        if (opened) return
        opened = true
        val availableWidth = host.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        panelWidth = minOf(dp(302), (availableWidth - dp(32)).coerceAtLeast(1))
        backdrop.setOnClickListener { close() }
        backdrop.isFocusable = false
        backdrop.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val top = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(text("Colors", 22f).apply { setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(swatch, LinearLayout.LayoutParams(dp(42), dp(28)))
        val previousChip = View(context).apply {
            background = shape(previous.argb, 0xff999ca4.toInt())
            contentDescription = "Use previous color, ${colorHex(previous.argb)}"
            isFocusable = true
            setOnClickListener { change(previous) }
        }
        top.addView(previousChip, LinearLayout.LayoutParams(dp(42), dp(28)).apply { leftMargin = dp(7) })
        body.setPadding(dp(12), dp(6), dp(12), dp(5))
        body.background = panelShape()
        body.elevation = dp(9).toFloat()
        body.isClickable = true
        val handle = View(context).apply {
            background = shape(0xff86878a.toInt(), Color.TRANSPARENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        body.addView(handle, LinearLayout.LayoutParams(dp(35), dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        body.addView(top, LinearLayout.LayoutParams(-1, dp(44)))

        inner.addView(contents, LinearLayout.LayoutParams(-1, -2))
        inner.addView(basics(), LinearLayout.LayoutParams(-1, -2))
        scroller.addView(inner, FrameLayout.LayoutParams(-1, -2))
        scroller.isVerticalScrollBarEnabled = false
        body.addView(scroller, LinearLayout.LayoutParams(-1, -2))
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(0, dp(3), 0, 0)
        for (item in ColorTab.entries) {
            val tabButton = column().apply {
                gravity = Gravity.CENTER
                contentDescription = item.label
                isFocusable = true
                setOnClickListener {
                    if (picker.tab != item) {
                        picker.show(item)
                        renderTab()
                    }
                }
            }
            val dot = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            val caption = text(item.label, 11.5f).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tabButton.addView(dot, LinearLayout.LayoutParams(dp(17), dp(17)))
            tabButton.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            tabButtons.add(tabButton to dot)
            tabs.addView(tabButton, LinearLayout.LayoutParams(0, dp(43), 1f))
        }
        val close = button("×") { close() }.apply {
            contentDescription = "Close colors"
            textSize = 23f * scale
            background = shape(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        tabs.addView(close, LinearLayout.LayoutParams(dp(44), dp(44)))
        body.addView(tabs, LinearLayout.LayoutParams(-1, -2))
        val align = if (availableWidth >= dp(540)) Gravity.RIGHT else Gravity.CENTER_HORIZONTAL
        backdrop.addView(body, FrameLayout.LayoutParams(panelWidth, -2, Gravity.TOP or align).apply {
            topMargin = dp(8)
            if (align == Gravity.RIGHT) rightMargin = dp(18)
        })
        host.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        renderTab()
    }

    fun close() {
        if (!opened) return
        opened = false
        host.removeView(backdrop)
        onClose(picker.tab, picker.harmony)
    }

    private fun basics(): LinearLayout = column().apply {
        addView(text("Basics", 13f).apply { setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(-1, dp(20)))
        val colors = arrayOf(
            intArrayOf(0xffffff,0xe5e5e5,0xbbbbbb,0x949494,0x606060,0x333333,0x000000,0xe73633,0xff734c),
            intArrayOf(0xffbd00,0x8fc045,0x009987,0x00aee7,0x4351ad,0x613db0,0xe71971,0xffcbd3,0xffe1b4),
            intArrayOf(0xfff89b,0xc7e2aa,0xafe1de,0xb9e6fa,0xc8cce5,0xe3bee8,0xffc0d4)
        )
        val swatchGrid = column().apply {
            background = shape(Color.TRANSPARENT, Color.TRANSPARENT)
            clipToOutline = true
        }
        for (line in colors) {
            val row = horizontal()
            for (i in 0 until 9) {
                val rgb = line.getOrNull(i)?.let { it or 0xff000000.toInt() }
                row.addView(View(context).apply {
                    if (rgb != null) {
                        background = android.graphics.drawable.RippleDrawable(
                            ColorStateList.valueOf(0x48ffffff), android.graphics.drawable.ColorDrawable(rgb), null)
                        contentDescription = "Basics ${colorHex(rgb)}"
                        isFocusable = true
                        setOnClickListener { change(ArtistColor.from(rgb)) }
                    } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(0, dp(24), 1f))
            }
            swatchGrid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        addView(swatchGrid, LinearLayout.LayoutParams(-1, -2))
    }

    private fun panelShape() = GradientDrawable().apply {
        setColor(0xff323337.toInt())
        cornerRadius = dp(20).toFloat()
    }

    private fun renderTab() {
        contents.removeAllViews()
        for ((index, views) in tabButtons.withIndex()) {
            val selected = index == picker.tab.ordinal
            views.first.isSelected = selected
            views.second.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) 0xff188aff.toInt() else 0xffb5b6ba.toInt())
            }
        }
        sync = when (picker.tab) {
            ColorTab.DISC -> bindDisc()
            ColorTab.CLASSIC -> bindClassic()
            ColorTab.HARMONY -> bindHarmony()
        }
        repaint()
        val contentWidth = (panelWidth - dp(24)).coerceAtLeast(1)
        inner.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val availableHeight = host.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        scroller.layoutParams = scroller.layoutParams.apply {
            height = inner.measuredHeight.coerceAtMost((availableHeight - dp(117)).coerceAtLeast(dp(40)))
        }
        scroller.scrollTo(0, 0)
    }

    private fun bindDisc(): () -> Unit {
        val wheel = ColorSurface(context, ColorTab.DISC, ::change) {}
        wheel.contentDescription = "Hue ring and saturation-brightness disc. Classic offers sliders."
        contents.addView(wheel, LinearLayout.LayoutParams(-1, dp(202)))
        return { wheel.display(picker.active, emptyList(), picker.active) }
    }

    private fun bindClassic(): () -> Unit {
        val field = ColorSurface(context, ColorTab.CLASSIC, ::change) {}
        field.contentDescription = "Saturation and brightness color field"
        contents.addView(field, LinearLayout.LayoutParams(-1, dp(124)))
        val h = slider("Hue", 359) { change(picker.active.copy(hue = it.toFloat())) }
        val s = slider("Saturation", 100) { change(picker.active.copy(saturation = it / 100f)) }
        val v = slider("Brightness", 100) { change(picker.active.copy(brightness = it / 100f)) }
        return {
            val color = picker.active
            field.display(color, emptyList(), color)
            h.update(color.hue.roundToInt().coerceIn(0, 359), "°")
            s.update((color.saturation * 100).roundToInt(), "%")
            v.update((color.brightness * 100).roundToInt(), "%")
        }
    }

    private fun bindHarmony(): () -> Unit {
        val mode = button("${picker.harmony.label} ▾") {}.apply {
            background = shape(Color.TRANSPARENT, Color.TRANSPARENT)
            gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            setOnClickListener { anchor ->
                val menu = PopupMenu(context, anchor)
                for (scheme in ColorHarmony.entries) menu.menu.add(0, scheme.ordinal, scheme.ordinal, scheme.label)
                menu.setOnMenuItemClickListener {
                    picker.harmony = ColorHarmony.entries[it.itemId]
                    repaint()
                    true
                }
                menu.show()
            }
        }
        contents.addView(mode, LinearLayout.LayoutParams(-1, dp(33)))
        val wheel = ColorSurface(context, ColorTab.HARMONY, ::change, ::pickHarmony)
        wheel.contentDescription = "Harmony color wheel. Choose suggested colors below."
        contents.addView(wheel, LinearLayout.LayoutParams(-1, dp(172)))
        val v = slider("Brightness", 100) { change(picker.base.copy(brightness = it / 100f)) }
        val tones = horizontal()
        val buttons = List(4) { index ->
            button("") { if (index < picker.harmony.offsets.size) pickHarmony(index) }.also {
                tones.addView(it, LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                    if (index > 0) leftMargin = dp(6)
                })
            }
        }
        contents.addView(tones, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
        return {
            mode.text = "${picker.harmony.label} ▾"
            val colors = picker.suggested
            wheel.display(picker.base, colors, picker.active)
            v.update((picker.base.brightness * 100).roundToInt(), "%")
            buttons.forEachIndexed { index, b ->
                val tone = colors.getOrNull(index)
                b.visibility = if (tone == null) View.GONE else View.VISIBLE
                if (tone != null) {
                    val color = tone.argb
                    val selected = tone == picker.active
                    b.isSelected = selected
                    b.text = if (selected) "✓" else ""
                    b.setTextColor(if (tone.brightness > .65f) Color.BLACK else Color.WHITE)
                    b.contentDescription = if (index == 0) "Base color, ${colorHex(color)}" else "Harmony color ${index + 1}, ${colorHex(color)}"
                    b.background = shape(color, if (selected) Color.WHITE else 0xff68686b.toInt())
                }
            }
        }
    }

    private fun pickHarmony(index: Int) {
        picker.pickHarmony(index)
        onColor(picker.active)
        repaint()
    }

    private fun change(color: ArtistColor) {
        picker.edit(color)
        onColor(picker.active)
        repaint()
    }

    private fun repaint() {
        val color = picker.active.argb
        swatch.contentDescription = "Current color, ${colorHex(color)}"
        swatch.background = shape(color, 0xffb3b5ba.toInt())
        sync()
    }

    private class ColorSlider(val caption: TextView, val seek: SeekBar, val title: String) {
        fun update(value: Int, suffix: String) {
            seek.progress = value
            caption.text = "$title · $value$suffix"
        }
    }

    private fun slider(title: String, limit: Int, change: (Int) -> Unit): ColorSlider {
        val row = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        val caption = text(title, 12f)
        val seek = SeekBar(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            max = limit
            contentDescription = title
            progressTintList = ColorStateList.valueOf(0xff76c5f3.toInt())
            thumbTintList = ColorStateList.valueOf(0xffd9ecf9.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) change(value)
                }
            })
        }
        row.addView(caption, LinearLayout.LayoutParams(dp(99), -2))
        row.addView(seek, LinearLayout.LayoutParams(0, dp(33), 1f))
        contents.addView(row, LinearLayout.LayoutParams(-1, -2))
        return ColorSlider(caption, seek, title)
    }

    private fun text(value: String, size: Float) = TextView(context).apply {
        text = value; textSize = size * scale; setTextColor(0xffeeeeef.toInt())
    }

    private fun button(value: String, click: () -> Unit) = Button(context).apply {
        text = value
        textSize = 14f * scale
        isAllCaps = false
        minWidth = 0
        minHeight = 0
        setPadding(dp(4), 0, dp(4), 0)
        setTextColor(0xffeeeeef.toInt())
        background = shape(0xff303033.toInt(), 0xff535357.toInt())
        setOnClickListener { click() }
    }

    private fun shape(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(9).toFloat(); if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
    }

    private fun horizontal() = LinearLayout(context).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
}

private class ColorSurface(
    context: Context, private val kind: ColorTab, private val change: (ArtistColor) -> Unit,
    private val pick: (Int) -> Unit
) : View(context) {
    private var color = ArtistColor(0f, 1f, 1f)
    private var active = color
    private var suggestions: List<ArtistColor> = emptyList()
    private var pointer = -1
    private var candidate = -1
    private var downX = 0f
    private var downY = 0f
    private var ringTouch = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private val target = RectF()
    private val d = resources.displayMetrics.density
    private var radius = 0f
    private var inner = 0f
    private var xCenter = 0f
    private var yCenter = 0f
    private var hueRing: SweepGradient? = null
    private var lightToDark: LinearGradient? = null
    private var fieldHue = Float.NaN
    private var diskPalette: ColorMatrixColorFilter? = null
    private var squarePalette: LinearGradient? = null

    init { isClickable = true }

    fun display(base: ArtistColor, candidates: List<ArtistColor>, selected: ArtistColor) {
        color = base
        suggestions = candidates
        active = selected
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(width, height, oldw, oldh)
        xCenter = width / 2f
        yCenter = height / 2f
        radius = (minOf(width, height) / 2f - 12f * d).coerceAtLeast(1f)
        inner = radius * .74f
        val pad = 10f * d
        bounds.set(pad, pad, (width - pad).coerceAtLeast(pad + 1f), (height - pad).coerceAtLeast(pad + 1f))
        hueRing = SweepGradient(xCenter, yCenter, intArrayOf(Color.RED, Color.YELLOW, Color.GREEN,
            Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED), null)
        lightToDark = LinearGradient(0f, bounds.top, 0f, bounds.bottom,
            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
        fieldHue = Float.NaN
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        paint.style = Paint.Style.FILL
        val h = color.hue
        if (kind == ColorTab.CLASSIC) {
            if (fieldHue != h) {
                squarePalette = LinearGradient(bounds.left, 0f, bounds.right, 0f,
                    Color.WHITE, ArtistColor(h, 1f, 1f).argb, Shader.TileMode.CLAMP)
                fieldHue = h
            }
            paint.shader = squarePalette
            c.drawRoundRect(bounds, 7f*d, 7f*d, paint)
            paint.shader = lightToDark
            c.drawRoundRect(bounds, 7f*d, 7f*d, paint)
            paint.shader = null
            marker(c, bounds.left + bounds.width()*color.saturation, bounds.top + bounds.height()*(1f-color.brightness),
                color.argb, true)
        } else if (kind == ColorTab.DISC) {
            paint.shader = hueRing
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = radius * .18f
            val ringR = radius * .91f
            c.drawCircle(xCenter, yCenter, ringR, paint)
            paint.shader = null
            paint.style = Paint.Style.FILL
            if (fieldHue != h) {
                val rgb = ArtistColor(h, 1f, 1f).argb
                diskPalette = ColorMatrixColorFilter(floatArrayOf(
                    1f, (rgb ushr 16 and 255) / 255f, 0f, 0f, 0f,
                    1f, (rgb ushr 8 and 255) / 255f, 0f, 0f, 0f,
                    1f, (rgb and 255) / 255f, 0f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f))
                fieldHue = h
            }
            paint.colorFilter = diskPalette
            image(c, svDisk, inner)
            paint.colorFilter = null
            val hp = pointAtHue(h, ringR)
            val sv = svToDisc(color.saturation, color.brightness)
            marker(c, xCenter+hp.x, yCenter+hp.y, ArtistColor(h, 1f, 1f).argb, false)
            marker(c, xCenter+sv.x*inner, yCenter+sv.y*inner, color.argb, true)
        } else {
            image(c, harmonyDisk, radius)
            paint.color = ((1f - color.brightness) * 255).roundToInt() shl 24
            c.drawCircle(xCenter, yCenter, radius, paint)
            for (tone in suggestions) {
                val p = pointAtHue(tone.hue, radius * tone.saturation)
                marker(c, xCenter+p.x, yCenter+p.y, tone.argb, tone == active)
            }
        }
    }

    private fun image(c: Canvas, bitmap: Bitmap, r: Float) {
        target.set(xCenter-r, yCenter-r, xCenter+r, yCenter+r)
        paint.alpha = 255
        c.drawBitmap(bitmap, null, target, paint)
    }

    private fun marker(c: Canvas, x: Float, y: Float, rgb: Int, selected: Boolean) {
        val r = (if (selected) 8f else 6f) * d
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        c.drawCircle(x, y, r + 2.5f*d, paint)
        paint.color = if (selected) Color.WHITE else 0xffe1e1e1.toInt()
        c.drawCircle(x, y, r + d, paint)
        paint.color = rgb
        c.drawCircle(x, y, r - d, paint)
    }

    private fun nearbySuggestion(x: Float, y: Float): Int {
        var found = -1
        var closest = 14f*d
        for ((index, tone) in suggestions.withIndex()) {
            val p = pointAtHue(tone.hue, radius*tone.saturation)
            val distance = hypot(x - xCenter - p.x, y - yCenter - p.y)
            if (distance < closest) { closest = distance; found = index }
        }
        return found
    }

    private fun update(x: Float, y: Float) {
        val dx = x-xCenter
        val dy = y-yCenter
        val h = if (hypot(dx,dy) < .5f) color.hue else pointHue(dx, dy)
        change(when (kind) {
            ColorTab.CLASSIC -> color.copy(
                saturation = ((x-bounds.left)/bounds.width()).coerceIn(0f,1f),
                brightness = (1f-(y-bounds.top)/bounds.height()).coerceIn(0f,1f))
            ColorTab.DISC -> if (ringTouch) color.copy(hue = h) else {
                val sv = discToSv(dx/inner, dy/inner)
                color.copy(saturation = sv.x, brightness = sv.y)
            }
            ColorTab.HARMONY -> color.copy(hue = h, saturation = (hypot(dx,dy)/radius).coerceIn(0f,1f))
        })
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            val dist = hypot(event.x - xCenter, event.y - yCenter)
            if (kind != ColorTab.CLASSIC && dist > radius + 10f*d) return false
            pointer = event.getPointerId(0)
            parent.requestDisallowInterceptTouchEvent(true)
            downX = event.x
            downY = event.y
            ringTouch = kind == ColorTab.DISC && dist > inner + 4f*d
            candidate = if (kind == ColorTab.HARMONY) nearbySuggestion(event.x,event.y) else -1
            if (candidate == -1) update(event.x,event.y)
            return true
        }
        val index = event.findPointerIndex(pointer)
        if (action == MotionEvent.ACTION_CANCEL || index < 0) {
            pointer = -1
            candidate = -1
            parent.requestDisallowInterceptTouchEvent(false)
            return true
        }
        val x = event.getX(index)
        val y = event.getY(index)
        if (action == MotionEvent.ACTION_MOVE) {
            if (candidate != -1 && hypot(x-downX,y-downY) > 7f*d) candidate = -1
            if (candidate == -1) update(x,y)
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP && event.actionIndex == index) {
            if (candidate != -1) pick(candidate) else update(x,y)
            pointer = -1
            candidate = -1
            parent.requestDisallowInterceptTouchEvent(false)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private companion object {
        const val SIZE = 224
        // Hue-independent saturation/brightness map. The two encoded channels
        // are mixed with the selected hue by a color filter, so drags don't rebuild it.
        val svDisk: Bitmap by lazy { disk { x,y,r ->
            val sv = discToSv(x,y)
            val light = (sv.y * (1f-sv.x) * 255f).roundToInt()
            val chroma = (sv.y * sv.x * 255f).roundToInt()
            edgeAlpha(r) or (light shl 16) or (chroma shl 8)
        } }
        val harmonyDisk: Bitmap by lazy { disk { x,y,r ->
            edgeAlpha(r) or (ArtistColor(pointHue(x,y), r.coerceAtMost(1f), 1f).argb and 0xffffff)
        } }
        fun edgeAlpha(r: Float) = (((1f-r)*SIZE*.5f + .5f).coerceIn(0f,1f)*255f).roundToInt() shl 24
        fun disk(pixel: (Float,Float,Float) -> Int): Bitmap {
            val pixels = IntArray(SIZE*SIZE) { i ->
                val x = (i % SIZE + .5f)*2f/SIZE - 1f
                val y = (i / SIZE + .5f)*2f/SIZE - 1f
                val r = hypot(x,y)
                if (r > 1f + 2f/SIZE) 0 else pixel(x,y,r)
            }
            return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        }
    }
}
