package com.dashlogger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var body: LinearLayout
    private var allDrops = false
    private val store by lazy { Store.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(48)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(body) })
    }

    override fun onResume() { super.onResume(); store.catchUp(); refresh() }

    private fun refresh() {
        store.io.execute {
            val offers = store.recentOffers(100)
            val drops = store.recentDrops(30)
            val counts = "${store.count("offers")} offers, ${store.count("screens")} screens, ${store.count("clicks")} taps, ${store.count("notices")} notifications saved"
            runOnUiThread { if (!isDestroyed) draw(offers, drops, counts) }
        }
    }

    private fun draw(offers: List<OfferRow>, drops: List<DropRow>, counts: String) {
        body.removeAllViews()
        val on = serviceOn()
        body.addView(text(if (on) "Logging is on" else "Logging is off", 22f, true).apply {
            setTextColor(Color.parseColor(if (on) "#1B7F3B" else "#B3261E"))
        })
        val prefs = getSharedPreferences(WatchService.PREFS, Context.MODE_PRIVATE)
        val seen = getSharedPreferences(WatchService.PREFS, Context.MODE_PRIVATE).getLong(WatchService.LAST_SEEN, 0)
        body.addView(text("Version " + packageManager.getPackageInfo(packageName, 0).versionName, 14f))
        body.addView(text("Dasher app last read: " + if (seen == 0L) "never" else time(seen), 14f))
        body.addView(text(counts, 14f))
        body.addView(button(if (on) "Accessibility settings" else "Turn on in Accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        body.addView(Switch(this).apply {
            text = "Save every Dasher screen"; textSize = 16f; isChecked = prefs.getBoolean(WatchService.EVERYTHING, false)
            setPadding(0, dp(12), 0, dp(4))
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(WatchService.EVERYTHING, on).apply() }
        })
        body.addView(text("For test dashes. When off, only screens around offers are saved. " +
            "When on, this includes delivery addresses, instructions and messages shown on screen.", 14f))
        body.addView(Switch(this).apply {
            text = "Show pay overlay on Dasher"; textSize = 16f; isChecked = prefs.getBoolean(WatchService.OVERLAY, true)
            setPadding(0, dp(12), 0, dp(4))
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(WatchService.OVERLAY, on).apply(); if (on) preview() }
        })
        body.addView(text("Offers: pay per mile and estimated pay per hour. Between offers: pay per hour for this dash, waiting included. " +
            "Hidden from \"Arrived at store\" until the delivery screen appears. Drag the label to move it, but keep it off Accept and Decline: it catches taps that land on it.", 14f))
        prefs.getString(WatchService.OVERLAY_NOTE, null)?.let {
            body.addView(text("Overlay on Dasher: $it (since ${time(prefs.getLong(WatchService.OVERLAY_NOTE_AT, 0))})", 14f))
        }
        body.addView(LinearLayout(this).apply {
            for ((label, reset) in listOf("Show a sample" to false, "Reset position" to true)) addView(button(label) { preview(reset) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        body.addView(button("Screen types") { startActivity(Intent(this, DetailActivity::class.java).putExtra(DetailActivity.TYPES, true)) })
        body.addView(button("Export") { startExport() })
        body.addView(button("Delete saved screens") { confirmDelete() })
        if (drops.isNotEmpty()) {
            body.addView(text("Deliveries", 20f, true).apply { setPadding(0, dp(20), 0, 0) })
            body.addView(text("Tap a delivery for details. Mark how hard the drop-off was when you're parked.", 14f))
            drops.take(if (allDrops) 30 else 5).forEach { body.addView(dropView(it)) }
            if (drops.size > 5) body.addView(button(if (allDrops) "Show fewer" else "Show more") { allDrops = !allDrops; refresh() })
        }
        body.addView(text("Offers", 20f, true).apply { setPadding(0, dp(20), 0, 0) })
        body.addView(text("Tap an offer to see everything saved about it. Mark what you did when you're parked.", 14f))
        if (offers.isEmpty()) body.addView(text("No offers yet.", 16f).apply { setPadding(0, dp(12), 0, 0) })
        offers.forEach { body.addView(offerView(it)) }
    }

    private fun preview(reset: Boolean = false) {
        val s = WatchService.running
        if (s != null) s.preview(reset) else Toast.makeText(this, "Turn logging on to see the overlay.", Toast.LENGTH_SHORT).show()
    }

    private fun offerView(o: OfferRow): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(16), 0, 0) }
        val pay = o.payCents?.let { String.format(Locale.US, "$%.2f", it / 100.0) } ?: "$?"
        box.setOnClickListener { open(DetailActivity.OFFER, o.startedMs) }
        box.addView(text("$pay  •  ${o.miles ?: "?"} mi  •  ${o.store ?: "Unknown store"}", 16f, true))
        box.addView(text(time(o.startedMs) + (o.minutes?.let { "  •  $it min" } ?: ""), 14f))
        GUESSES[o.guess]?.let { box.addView(text("My guess: $it", 14f)) }
        if (o.dropped) box.addView(text("Unassigned", 14f))
        o.finalCents?.let { box.addView(text("Paid " + money(it) + (o.tipCents?.let { t -> " (" + money(t) + " in tips)" } ?: ""), 14f)) }
        o.returnedCents?.let { box.addView(text("Came back. Was " + money(it) + " before.", 14f)) }
        box.addView(choices(CHOICES, o.decision) { store.setDecision(o.startedMs, it) })
        return box
    }

    private fun open(key: String, id: Long) = startActivity(Intent(this, DetailActivity::class.java).putExtra(key, id))

    private fun money(cents: Int) = String.format(Locale.US, "$%.2f", cents / 100.0)

    private fun dropView(d: DropRow): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(16), 0, 0) }
        box.setOnClickListener { open(DetailActivity.STOP, d.id) }
        box.addView(text((d.street ?: "Unknown address") + (d.unit?.let { " #$it" } ?: ""), 16f, true))
        val spent = d.seconds?.let { "  •  ${it / 60} min ${it % 60} s at the stop" } ?: ""
        box.addView(text(time(d.id) + spent + if (d.visits > 1) "  •  ${d.visits} visits" else "", 14f))
        box.addView(choices(LEVELS, d.difficulty) { store.setDifficulty(d.id, it) })
        return box
    }

    private fun choices(options: List<Pair<String, String>>, current: String?, save: (String?) -> Unit): View {
        val row = LinearLayout(this)
        for ((value, label) in options) {
            val picked = current == value
            row.addView(Button(this).apply {
                text = if (picked) "✓ $label" else label
                textSize = 12f
                setAllCaps(false)
                setTypeface(null, if (picked) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dp(2), 0, dp(2), 0)
                setOnClickListener { save(if (picked) null else value); refreshKeepingPlace() }
            }, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        return row
    }

    private fun refreshKeepingPlace() {
        val scroll = body.parent as ScrollView
        val y = scroll.scrollY
        refresh()
        scroll.postDelayed({ scroll.scrollTo(0, y) }, 150)
    }

    private fun serviceOn(): Boolean {
        val me = ComponentName(this, WatchService::class.java)
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun startExport() {
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "dash-logger-$stamp.zip")
        startActivityForResult(i, EXPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != EXPORT || resultCode != RESULT_OK || uri == null) return
        store.io.execute {
            val message = try {
                val out = contentResolver.openOutputStream(uri) ?: throw java.io.IOException("Could not open the file")
                store.export(out)
                "Exported"
            } catch (e: Exception) { "Export failed: ${e.message}" }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete saved screens?")
            .setMessage("This deletes the saved Dasher screens, taps and notifications, including customer names and addresses. " +
                "Your offers, deliveries, addresses, instructions and messages stay. This can't be undone.")
            .setPositiveButton("Delete") { _, _ -> store.deleteScreens(); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; if (bold) setTypeface(null, Typeface.BOLD)
    }
    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label; setAllCaps(false); setOnClickListener { action() }
    }
    private fun time(ms: Long) = SimpleDateFormat("EEE MMM d, h:mm:ss a", Locale.US).format(Date(ms))
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXPORT = 1
        private val GUESSES = mapOf("declined" to "declined", "timed_out" to "timed out", "likely_accepted" to "accepted", "accepted" to "accepted (confirmed)", "unclear" to "not sure")
        private val LEVELS = listOf("easy" to "Easy", "normal" to "Normal", "hard" to "Hard")
        private val CHOICES = listOf("accepted" to "Accepted", "declined" to "Declined", "timed_out" to "Timed out", "unsure" to "Not sure")
    }
}
