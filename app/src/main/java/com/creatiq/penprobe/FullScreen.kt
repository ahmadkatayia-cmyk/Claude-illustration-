package com.creatiq.penprobe

import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Full screen: only the canvas. The toolbar, the side rail and the system bars hide; a small button
 * in the corner, a four-finger tap or Back bring them back.
 */
internal fun MainActivity.setFullScreen(on: Boolean) {
    if (on == fullScreen) return
    if (on && inGallery) return
    fullScreen = on
    val show = if (on) View.GONE else View.VISIBLE
    editor.getChildAt(0)?.visibility = show
    rail.visibility = show
    if (on) {
        val exit = fullScreenExit ?: TextView(this).apply {
            text = "⤡"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Exit full screen"
            background = galleryShape(0x99222222.toInt(), 18)
            setOnClickListener { setFullScreen(false) }
            fullScreenExit = this
        }
        if (exit.parent == null) editorWorkspace.addView(exit, FrameLayout.LayoutParams(dp(38), dp(38),
            Gravity.LEFT or Gravity.BOTTOM).apply { setMargins(dp(10), 0, 0, dp(10)) })
        exit.visibility = View.VISIBLE
    } else fullScreenExit?.visibility = View.GONE
    systemBarsHidden(on)
    status.text = if (on) "Full screen · four-finger tap to leave" else "Full screen off"
}

@Suppress("DEPRECATION")
private fun MainActivity.systemBarsHidden(hidden: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val c = window.insetsController ?: return
        if (hidden) {
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsets.Type.systemBars())
        } else c.show(WindowInsets.Type.systemBars())
    } else {
        window.decorView.systemUiVisibility = if (hidden) View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE else 0
    }
}
