package com.dashlogger.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView

/** A small label drawn over Dasher. Drag it anywhere. Touches outside it go to Dasher as usual. */
class Overlay(private val service: AccessibilityService, private var spot: Spot, private val moved: (Spot) -> Unit) {
    private val windows = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: TextView? = null
    private val screen get() = service.resources.displayMetrics

    val showing: Boolean get() = view != null
    var dragging = false; private set

    fun show(text: String?) {
        if (text == null) { hide(); return }
        val v = view
        if (v != null) { if (v.text.toString() != text) v.text = text; return }
        val d = screen.density
        val made = TextView(service).apply {
            this.text = text; textSize = 15f; maxLines = 1
            setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
            background = GradientDrawable().apply { setColor(Color.parseColor("#E6202124")); setCornerRadius(20 * d) }
        }
        val place = layout()
        drag(made, place)
        windows.addView(made, place)
        view = made
    }

    private fun drag(v: TextView, place: WindowManager.LayoutParams) {
        var fromX = 0f; var fromY = 0f; var start = spot
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dragging = true; fromX = e.rawX; fromY = e.rawY; start = spot }
                MotionEvent.ACTION_MOVE -> {
                    spot = Spot(start.x + (e.rawX - fromX) / screen.widthPixels, start.y + (e.rawY - fromY) / screen.heightPixels)
                        .inside(v.width, v.height, screen.widthPixels, screen.heightPixels)
                    put(v, place)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; if (spot != start) moved(spot) }
            }
            true
        }
    }

    private fun put(v: TextView, place: WindowManager.LayoutParams) {
        place.x = (spot.x * screen.widthPixels).toInt()
        place.y = (spot.y * screen.heightPixels).toInt()
        if (view === v) windows.updateViewLayout(v, place)
    }

    fun reset() {
        spot = Spot.START
        moved(spot)
        view?.let { put(it, it.layoutParams as WindowManager.LayoutParams) }
    }

    fun hide() {
        val v = view ?: return
        view = null
        dragging = false
        try { windows.removeViewImmediate(v) } catch (e: IllegalArgumentException) { android.util.Log.w("DashLogger", "overlay already gone") }
    }

    private fun layout() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Measured from the center, so it stays put when the text gets longer or shorter.
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = (spot.x * screen.widthPixels).toInt()
        y = (spot.y * screen.heightPixels).toInt()
        title = "Dash Logger"
    }
}
