package com.dashlogger.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** One page for an offer and its deliveries. Every job uses the same layout. */
class DetailActivity : Activity() {
    private lateinit var body: LinearLayout
    private val store by lazy { Store.get(this) }
    private var unused: List<Field>? = null
    private val types by lazy { intent.getBooleanExtra(TYPES, false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(48)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(body) })
        body.addView(text("Loading\u2026", 16f))
        load()
    }

    private fun load() {
        val offer = intent.getLongExtra(OFFER, 0); val stop = intent.getLongExtra(STOP, 0)
        store.io.execute {
            val sections = try { if (types) store.screenTypes() else store.job(offer, stop)?.let { Detail.build(it) } } catch (e: Exception) {
                android.util.Log.e("DashLogger", "detail failed", e); null
            }
            runOnUiThread { if (!isDestroyed) draw(sections, offer, stop) }
        }
    }

    private fun draw(sections: List<Section>?, offer: Long, stop: Long) {
        body.removeAllViews()
        if (sections == null) { body.addView(text("Couldn't load this record.", 16f)); return }
        val prefs = getSharedPreferences(WatchService.PREFS, Context.MODE_PRIVATE)
        val hide = !types && prefs.getBoolean(HIDE, false)
        if (types) body.addView(text("Each kind of Dasher screen that has been saved. Not recognized means it is saved but not used yet, or Dasher has changed it.", 14f))
        else body.addView(Switch(this).apply {
            text = "Hide empty fields"; textSize = 16f; isChecked = hide
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(HIDE, on).apply(); draw(sections, offer, stop) }
        })
        if (!types) body.addView(text("\u2014 means Dasher never showed it. * means worked out by this app.", 13f, GREY))
        for (s in sections) {
            val fields = if (hide) s.fields.filter { it.value != null && it.value != Detail.NA } else s.fields
            if (fields.isEmpty()) continue
            body.addView(text(s.title, 20f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
            fields.forEach { addField(it) }
            if (s.title == Detail.ROUTE && fields.any { it.label == "Timeline" && it.value != null && it.value != Detail.NA }) addCheck(sections, offer, stop)
        }
        if (types) return
        body.addView(text("Not used yet", 20f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        val more = unused
        if (more != null) {
            if (more.isEmpty()) body.addView(text("Nothing else was seen.", 16f))
            more.forEach { addField(it) }
        } else {
            body.addView(text("Other text Dasher showed during this job, with its internal name. Repeats are merged.", 13f, GREY))
            body.addView(Button(this).apply {
                text = "Show"; setAllCaps(false)
                setOnClickListener {
                    text = "Loading\u2026"; isEnabled = false
                    store.io.execute {
                        val found = try { store.unusedText(offer, stop, sections) } catch (e: Exception) { emptyList<Field>() }
                        runOnUiThread { if (!isDestroyed) { unused = found; draw(sections, offer, stop) } }
                    }
                }
            })
        }
    }

    /** Your answer is what the labels get measured against. */
    private fun addCheck(sections: List<Section>, offer: Long, stop: Long) {
        val id = sections.flatMap { it.fields }.firstOrNull { it.label == "Offer record number" }?.value?.toLongOrNull() ?: return
        body.addView(text("Does that timeline match what you did?", 14f).apply { setPadding(0, dp(12), 0, 0) })
        val row = LinearLayout(this); body.addView(row)
        fun fill(now: String?) {
            row.removeAllViews()
            for ((value, label) in listOf("right" to "Right", "wrong" to "Something\u2019s off")) row.addView(Button(this).apply {
                text = if (now == value) "\u2713 $label" else label; setAllCaps(false)
                setOnClickListener { val next = if (now == value) null else value; store.setCheck(id, next); fill(next) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        fill(null)
        store.io.execute { val v = store.check(id); runOnUiThread { if (!isDestroyed) fill(v) } }
    }

    private fun addField(f: Field) {
        body.addView(text(f.label + if (f.calculated) " *" else "", 13f, GREY).apply { setPadding(0, dp(8), 0, 0) })
        body.addView(text(f.value ?: "\u2014", 16f).apply { setTextIsSelectable(true) })
    }

    private fun text(s: String, size: Float, color: Int = Color.parseColor("#1B1B1B"), bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val OFFER = "offer"
        const val STOP = "stop"
        const val TYPES = "types"
        private const val HIDE = "hide_empty"
        private val GREY = Color.parseColor("#5F5F5F")
    }
}
