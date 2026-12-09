package com.creatiq.penprobe

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Catches only deliberate horizontal row gestures; vertical scrolling stays with the parent. */
internal class LayerSwipeRow(
    context: Context,
    private val front: View,
    private val actions: View,
    private val actionWidth: Int,
    private val willReveal: (LayerSwipeRow) -> Unit
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var dragging = false
    var revealed = false
        private set

    init {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(actions, LayoutParams(actionWidth, -1, Gravity.RIGHT))
        addView(front, LayoutParams(-1, -1))
        actions.visibility = View.INVISIBLE
    }

    fun reveal() {
        if (!revealed) willReveal(this)
        settle(true)
    }

    fun close() = settle(false)

    private fun settle(open: Boolean) {
        front.animate().cancel()
        revealed = open
        front.translationX = if (open) -actionWidth.toFloat() else 0f
        actions.visibility = if (open) View.VISIBLE else View.INVISIBLE
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x-startX
                val dy = event.y-startY
                if (event.pointerCount == 1 && abs(dx) > slop && abs(dx) > abs(dy)*1.35f &&
                    (dx < 0f && !revealed || dx > 0f && revealed)) {
                    dragging = true
                    front.animate().cancel()
                    actions.visibility = View.VISIBLE
                    if (!revealed) willReveal(this)
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(event)
        val dx = event.x - startX
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> front.translationX =
                (dx - if (revealed) actionWidth.toFloat() else 0f).coerceIn(-actionWidth.toFloat(), 0f)
            MotionEvent.ACTION_UP -> {
                val threshold = maxOf(slop * 2f, actionWidth * .23f)
                settle(if (revealed) dx < threshold else dx < -threshold)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                settle(revealed)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
