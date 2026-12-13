package com.creatiq.penprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.InputType
import android.provider.OpenableColumns
import android.os.Build
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.InputFilter
import android.text.TextUtils
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.EOFException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.creatiq.penprobe.MainActivity.Card
import com.creatiq.penprobe.MainActivity.GalleryPage
import com.creatiq.penprobe.MainActivity.ThumbnailSession
import com.creatiq.penprobe.MainActivity.PhotoSizeException

internal fun MainActivity.chooseSelectionShape(forTransform: Boolean = false) {
    AlertDialog.Builder(this)
        .setTitle(if (forTransform) "Select an area to transform" else "Selection")
        .setItems(arrayOf("Rectangle", "Lasso")) { _, index ->
            if (!drawing.startSelection(SelectionShape.entries[index])) {
                status.text = "Select a visible layer with artwork"
            }
        }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.showQuickShapeSettings() {
    val section = column().apply { setPadding(dp(20), dp(8), dp(20), dp(4)) }
    val toggle = android.widget.Switch(this).apply {
        text = "Hold at the end of a stroke to snap a shape"
        isChecked = drawing.quickShape
    }
    section.addView(toggle)
    val delayText = label("")
    section.addView(delayText.apply { setPadding(0, dp(14), 0, 0) })
    fun showDelay(ms: Int) { delayText.text = String.format(Locale.US, "Hold time · %.2f s", ms / 1000f) }
    val delay = SeekBar(this).apply {
        max = (1500 - 300) / 50
        progress = ((drawing.quickShapeDelayMs - 300) / 50).toInt()
        contentDescription = "Hold time"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, value: Int, fromUser: Boolean) = showDelay(300 + value * 50)
            override fun onStartTrackingTouch(b: SeekBar?) = Unit
            override fun onStopTrackingTouch(b: SeekBar?) = Unit
        })
    }
    showDelay(drawing.quickShapeDelayMs.toInt())
    section.addView(delay)
    section.addView(label("While still holding: drag to resize and turn the shape. Put another finger down for a " +
        "perfect circle, square or equal triangle, and 15° steps.").apply {
        textSize = 12f
        setTextColor(0xff8c96a3.toInt())
        setPadding(0, dp(10), 0, 0)
    })
    AlertDialog.Builder(this).setTitle("QuickShape").setView(section)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Done") { _, _ ->
            drawing.quickShape = toggle.isChecked
            drawing.quickShapeDelayMs = 300L + delay.progress * 50L
            getSharedPreferences("creatiq-tools", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("quickShape", drawing.quickShape)
                .putInt("quickShapeDelay", drawing.quickShapeDelayMs.toInt()).apply()
            status.text = if (drawing.quickShape) "QuickShape on · hold ${"%.2f".format(Locale.US, drawing.quickShapeDelayMs / 1000f)} s"
                else "QuickShape off"
        }.show()
}

internal fun MainActivity.chooseSymmetry() {
    val modes = Symmetry.entries
    AlertDialog.Builder(this).setTitle("Symmetry")
        .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(drawing.symmetry)) { dialog, which ->
            drawing.symmetry = modes[which]
            status.text = if (modes[which] == Symmetry.OFF) "Symmetry off"
                else "Symmetry: ${modes[which].label} · strokes repeat around the canvas centre"
            dialog.dismiss()
        }.setNegativeButton("Close", null).show()
}

