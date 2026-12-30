package com.dashlogger.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Vibrator
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** The red warning that GPSLogger is not recording. Tap to open GPSLogger, hold to silence it for this dash. */
class Alert(private val service: AccessibilityService, private val silence: () -> Unit) {
    private val windows = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: TextView? = null
    val showing: Boolean get() = view != null

    fun show() {
        if (view != null) return
        val d = service.resources.displayMetrics.density
        val v = TextView(service).apply {
            text = "GPSLogger isn\u2019t recording\nTap to open \u2022 Hold to silence"
            textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply { setColor(Color.parseColor("#F2B3261E")); setCornerRadius(16 * d) }
            setOnClickListener { openLogger(service) }
            setOnLongClickListener { silence(); hide(); true }
        }
        windows.addView(v, WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (service.resources.displayMetrics.heightPixels * 0.31f).toInt(); title = "Dash Logger warning" })
        view = v
    }

    fun hide() {
        val v = view ?: return
        view = null
        try { windows.removeViewImmediate(v) } catch (e: IllegalArgumentException) { android.util.Log.w("DashLogger", "warning already gone") }
    }

    /** Follows the phone's own notification sound and silent mode. */
    fun buzz() {
        try {
            val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
            (service.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).vibrate(longArrayOf(0, 400, 200, 400, 200, 400), -1, use)
            RingtoneManager.getRingtone(service, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play()
        } catch (e: Exception) { android.util.Log.e("DashLogger", "warning sound failed", e) }
    }

    companion object {
        fun openLogger(c: Context) {
            val i = c.packageManager.getLaunchIntentForPackage(GpsFeed.APP)
            if (i == null) android.widget.Toast.makeText(c, "GPSLogger isn't installed.", android.widget.Toast.LENGTH_LONG).show()
            else c.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
