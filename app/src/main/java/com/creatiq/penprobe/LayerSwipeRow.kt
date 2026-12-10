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
    private var marking = false
    /** Swipe right: add the row to (or take it out of) the selection. */
    var onSwipeRight: (() -> Unit)? = null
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
                marking = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x-startX
                val dy = event.y-startY
                if (event.pointerCount == 1 && dx > slop && dx > abs(dy) * 1.35f && !revealed && onSwipeRight != null) {
                    marking = true
                    front.animate().cancel()
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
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
        if (marking) {
            val dx = event.x - startX
            val limit = resources.displayMetrics.density * 56f
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> front.translationX = dx.coerceIn(0f, limit)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && dx > limit * .5f) onSwipeRight?.invoke()
                    front.animate().translationX(0f).setDuration(120).start()
                    marking = false
                    parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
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
