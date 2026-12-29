package com.dashlogger.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** A small label drawn over Dasher. It ignores touches, so every tap goes to Dasher. */
class Overlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: TextView? = null
    private var place = -1

    val showing: Boolean get() = view != null

    fun show(text: String?, percent: Int) {
        if (text == null) { hide(); return }
        val v = view
        if (v != null) {
            if (v.text.toString() != text) v.text = text
            if (place != percent) { place = percent; windows.updateViewLayout(v, layout(percent)) }
            return
        }
        val d = service.resources.displayMetrics.density
        val made = TextView(service).apply {
            this.text = text; textSize = 15f; maxLines = 1
            setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply { setColor(Color.parseColor("#E6202124")); setCornerRadius(18 * d) }
        }
        windows.addView(made, layout(percent))
        view = made
        place = percent
    }

    fun hide() {
        val v = view ?: return
        view = null
        try { windows.removeViewImmediate(v) } catch (e: IllegalArgumentException) { android.util.Log.w("DashLogger", "overlay already gone") }
    }

    private fun layout(percent: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = service.resources.displayMetrics.heightPixels * percent / 100
        title = "Dash Logger"
    }
}
