package com.dashlogger.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Reads the Dasher app's screen and can show a small label over it. It never taps, types, takes screenshots or records typed text. */
class WatchService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val store by lazy { Store.get(this) }
    private val presence = Presence()
    private lateinit var tracker: Tracker
    private var queuedFor = 0L
    private var ready = false
    private val overlay by lazy {
        Overlay(this, Spot(prefs.getFloat(PLACE_X, Spot.START.x), prefs.getFloat(PLACE_Y, Spot.START.y))) {
            prefs.edit().putFloat(PLACE_X, it.x).putFloat(PLACE_Y, it.y).apply()
        }
    }
    private var previewUntil = 0L
    private val feed by lazy { GpsFeed.get(this) }
    private val gpsAlarm = GpsAlarm()
    private val alert by lazy { Alert(this) { gpsAlarm.silence(); store.health(System.currentTimeMillis(), "gps_warning_silenced") } }
    private var dasherSeen = 0L
    private var warned = false
    private var testUntil = 0L
    /** Follows GPSLogger's file during a dash. */
    private val gps = object : Runnable {
        override fun run() {
            if (feed.folder != null && glance.onDash) feed.poll { handler.post { checkGps() } } else if (System.currentTimeMillis() > testUntil) checkGps()
            handler.postDelayed(this, GPS_MS)
        }
    }

    private fun checkGps() {
        val now = System.currentTimeMillis()
        if (now < testUntil) return
        val on = feed.folder != null && prefs.getBoolean(GPS_ALERT, true)
        val s = gpsAlarm.check(now, on && glance.onDash, dasherSeen, feed.lastWrite, glance.hidden)
        if (s.warn != warned) {
            warned = s.warn
            store.health(now, if (warned) "gps_warning" else "gps_warning_over", "last_point_ms=${feed.lastWrite}")
        }
        if (s.buzz) alert.buzz()
        showAlert()
    }

    private fun showAlert() {
        try { if (warned && !glance.hidden && dasherInFront()) { alert.show(); watchFront() } else alert.hide() } catch (e: Exception) {
            android.util.Log.e("DashLogger", "warning failed", e)
            store.health(System.currentTimeMillis(), "gps_warning_failed", e.toString().take(200))
        }
    }

    /** Shows and sounds the warning for a few seconds. */
    fun testAlert() {
        testUntil = System.currentTimeMillis() + 6_000
        alert.show(); alert.buzz()
        handler.postDelayed({ testUntil = 0; alert.hide(); checkGps() }, 6_000)
    }

    private fun watchFront() { handler.removeCallbacks(lookout); handler.postDelayed(lookout, LOOKOUT_MS) }
    private val glance by lazy {
        val start = prefs.getLong(SHIFT_START, 0)
        Glance(if (start == 0L) null else Shift(start, prefs.getInt(SHIFT_CENTS, 0), prefs.getLong(SHIFT_SEEN, 0))) {
            prefs.edit().putLong(SHIFT_START, it.startMs).putInt(SHIFT_CENTS, it.cents).putLong(SHIFT_SEEN, it.seenMs).apply()
        }
    }
    /** While the label is up, checks every second that Dasher is still in front. */
    private val lookout = object : Runnable {
        override fun run() {
            if (!overlay.showing && !alert.showing) return
            val now = System.currentTimeMillis()
            if (now >= previewUntil && now >= testUntil && !dasherInFront()) { glance.frame(now, emptyList()); overlay.hide(); alert.hide() } else handler.postDelayed(this, LOOKOUT_MS)
        }
    }
    private var lastAlive = 0L
    private var lastRead = 0L
    private var lastNotice = ""

    private val look = Runnable { queuedFor = 0; capture() }
    private val alive = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            // The timer stops while the phone sleeps, so a long gap means we were not watching.
            if (lastAlive != 0L && now - lastAlive > GAP_MS) store.health(now, "not_running_since", lastAlive.toString())
            lastAlive = now
            prefs.edit().putLong(LAST_ALIVE, now).apply()
            handler.postDelayed(this, ALIVE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        tracker = Tracker(store)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = this
        val now = System.currentTimeMillis()
        val before = prefs.getLong(LAST_ALIVE, 0)
        store.health(now, "logger_on", "logger=${version(packageName)} dasher=${version(DASHER)} " +
            "android=${android.os.Build.VERSION.SDK_INT} last_alive_ms=$before")
        store.catchUp()
        // Pick up any delivery already underway before reading the screen.
        store.underway { stops, people, offers -> handler.post { tracker.resume(stops, people, offers); glance.resume(stops.any { it.kind == "pickup" && it.arrivedMs != null }); ready = true; schedule(SETTLE_MS) } }
        store.shiftSoFar { s -> handler.post { if (s != null && s.seenMs > (glance.shift?.seenMs ?: 0L)) glance.shift = s } }
        handler.removeCallbacks(alive)
        lastAlive = 0
        alive.run()
        handler.removeCallbacks(gps)
        gps.run()
    }

    private fun version(pkg: String): String =
        try { packageManager.getPackageInfo(pkg, 0).versionName ?: "unknown" } catch (e: Exception) { "not_found" }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() != DASHER) return
        tracker.everything = prefs.getBoolean(EVERYTHING, false)
        when (event.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> { notice(event); return }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> clicked(event)
        }
        // Wait a moment for the screen to settle. The last change in a burst is always read.
        schedule(SETTLE_MS)
    }

    private fun notice(event: AccessibilityEvent) {
        val n = event.parcelableData as? Notification
        val parts = LinkedHashSet<String>()
        for (key in listOf("android.title", "android.text", "android.bigText", "android.subText"))
            n?.extras?.getCharSequence(key)?.toString()?.trim()?.let { if (it.isNotEmpty()) parts.add(it) }
        if (parts.isEmpty()) event.text?.forEach { t -> t?.toString()?.trim()?.let { if (it.isNotEmpty()) parts.add(it) } }
        val text = parts.joinToString(" | ")
        if (text == lastNotice) return
        lastNotice = text
        store.notice(System.currentTimeMillis(), if (n != null) "notification" else "message", text)
    }

    private fun clicked(event: AccessibilityEvent) {
        val src = event.source
        val typed = src?.isEditable == true || event.className?.contains("EditText") == true
        val label = if (typed) null else event.text?.joinToString(" ")?.ifBlank { null } ?: src?.text?.toString()
        if (label != null) { glance.click(label); if (label == "Arrived at store") { overlay.hide(); alert.hide() } }
        tracker.click(System.currentTimeMillis(), Node(
            src?.let { shortId(it) }, label, event.contentDescription?.toString(), event.className?.toString(),
        ))
    }

    /** Looks at the screen after [delay], unless a sooner look is already waiting. */
    private fun schedule(delay: Long) {
        val at = android.os.SystemClock.uptimeMillis() + delay
        if (queuedFor != 0L && queuedFor <= at) return
        handler.removeCallbacks(look)
        queuedFor = at
        handler.postAtTime(look, at)
    }

    private fun capture() {
        if (!ready) return
        val now = System.currentTimeMillis()
        try {
            tracker.everything = prefs.getBoolean(EVERYTHING, false)
            val nodes = readDasher()
            presence.see(now, nodes.isNotEmpty())?.let { (event, at) ->
                store.health(at, event, if (event == "dasher_visible") "dasher=${version(DASHER)}" else null)
            }
            if (nodes.isNotEmpty() && now - lastRead > 30_000) {
                lastRead = now
                prefs.edit().putLong(LAST_SEEN, now).apply()
            }
            tracker.frame(now, nodes)
            label(now, nodes)
        } catch (e: Exception) {
            android.util.Log.e("DashLogger", "read failed", e)
            store.health(now, "read_failed", e.toString().take(200))
            overlay.hide()
        }
        if (tracker.busy(now)) schedule(POLL_MS) else if (presence.showing) schedule(IDLE_POLL_MS)
    }

    private fun label(now: Long, nodes: List<Node>) {
        // Read every frame even when the overlay is off, so the shift total is right when it is turned on.
        val text = glance.frame(now, nodes)
        if (nodes.isNotEmpty()) dasherSeen = now
        if (warned || alert.showing) if (now >= testUntil) showAlert()
        if (now < previewUntil) return
        val on = prefs.getBoolean(OVERLAY, true); val front = dasherInFront()
        put(if (on && front) text else null)
        if (!failed) note(if (overlay.showing) "showing" else if (!on) "off" else if (!front) "hidden, Dasher not in front" else "hidden on \u201c${glance.lastType}\u201d")
    }

    private var failed = false
    private var lastNote = ""
    /** Kept for the main page, so a missing label explains itself. */
    private fun note(s: String) {
        if (s == lastNote) return
        lastNote = s
        prefs.edit().putString(OVERLAY_NOTE, s).putLong(OVERLAY_NOTE_AT, System.currentTimeMillis()).apply()
    }

    private fun put(text: String?) {
        val was = overlay.showing
        try { overlay.show(text); failed = false } catch (e: Exception) {
            failed = true
            note("failed: ${e.toString().take(120)}")
            android.util.Log.e("DashLogger", "overlay failed", e)
            store.health(System.currentTimeMillis(), "overlay_failed", e.toString().take(200))
        }
        if (!was && overlay.showing) { handler.removeCallbacks(lookout); handler.postDelayed(lookout, LOOKOUT_MS) }
    }

    /** Shows a sample to drag into place. It goes away on its own. */
    fun preview(reset: Boolean = false) {
        if (reset) overlay.reset()
        previewUntil = System.currentTimeMillis() + PREVIEW_MS
        put("Offer  $1.77/mi  \u2022  est. $26/hr")
        handler.removeCallbacks(endPreview)
        handler.postDelayed(endPreview, PREVIEW_MS)
    }
    private val endPreview = object : Runnable {
        override fun run() {
            if (overlay.dragging) { previewUntil = System.currentTimeMillis() + LOOKOUT_MS * 3; handler.postDelayed(this, LOOKOUT_MS * 2) } else overlay.hide()
        }
    }

    /** Dasher is the app in front, and the phone is unlocked. */
    private fun dasherInFront(): Boolean {
        if ((getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked) return false
        val apps = windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
        val front = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.layer } ?: return false
        val name = front.root?.packageName?.toString() ?: return overlay.showing || alert.showing // Briefly unreadable: leave it as it was.
        return name == DASHER
    }

    private fun readDasher(): List<Node> {
        val out = ArrayList<Node>()
        for (w in windows) {
            val root = w.root ?: continue
            if (root.packageName?.toString() != DASHER) continue
            val title = Newer.windowTitle(w)
            val info = LinkedHashMap<String, String>()
            title?.let { info["title"] = it }
            info["layer"] = w.layer.toString()
            out.add(Node(null, null, null, "Window", 0, extra = info))
            walk(root, 1, out)
        }
        if (out.isEmpty()) rootInActiveWindow?.let { if (it.packageName?.toString() == DASHER) walk(it, 1, out) }
        return out
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, out: MutableList<Node>) {
        if (depth > 100 || out.size >= 5000) return
        val input = n.isEditable || n.isPassword
        val id = shortId(n)
        val text = if (input) null else n.text?.toString()?.ifBlank { null }
        val desc = if (input) null else n.contentDescription?.toString()?.ifBlank { null }
        val extra = details(n, input)
        if (id != null || text != null || desc != null || n.isClickable || extra.isNotEmpty()) {
            val r = Rect().also { n.getBoundsInScreen(it) }
            extra["box"] = "${r.left},${r.top},${r.right},${r.bottom}"
            out.add(Node(id, text, desc, n.className?.toString()?.substringAfterLast('.'),
                depth, n.isClickable, n.isEnabled, !n.isVisibleToUser, extra))
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1, out) }
    }

    private fun details(n: AccessibilityNodeInfo, input: Boolean): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        fun put(k: String, v: CharSequence?) { if (!v.isNullOrBlank()) m[k] = v.toString() }
        if (input) m["input"] = "true"
        n.rangeInfo?.let { m["range"] = "${it.current} of ${it.min} to ${it.max}" }
        if (n.isSelected) m["selected"] = "true"
        if (n.isCheckable) m["checked"] = n.isChecked.toString()
        n.collectionInfo?.let { m["list"] = "${it.rowCount} rows, ${it.columnCount} columns" }
        n.collectionItemInfo?.let { m["item"] = "row ${it.rowIndex}, column ${it.columnIndex}" }
        put("actions", n.actionList.mapNotNull { it.label?.toString()?.ifBlank { null } }.joinToString("; "))
        if (Newer.heading(n)) m["heading"] = "true"
        put("pane", Newer.text(n, "getPaneTitle"))
        put("hint", Newer.text(n, "getHintText"))
        if (!input) {
            put("error", n.error)
            put("state", Newer.text(n, "getStateDescription"))
            put("tip", Newer.text(n, "getTooltipText"))
        }
        return m
    }

    private fun shortId(n: AccessibilityNodeInfo) = n.viewIdResourceName?.substringAfterLast('/')

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        store.health(System.currentTimeMillis(), "logger_off")
        handler.removeCallbacksAndMessages(null)
        overlay.hide()
        alert.hide()
        running = null
        super.onDestroy()
    }

    companion object {
        const val DASHER = "com.doordash.driverapp"
        const val PREFS = "status"
        const val LAST_SEEN = "last_seen"
        const val EVERYTHING = "everything"
        const val OVERLAY = "overlay"
        const val GPS_ALERT = "gps_alert"
        const val OVERLAY_NOTE = "overlay_note"
        const val OVERLAY_NOTE_AT = "overlay_note_at"
        /** The service while it is on, so the app can show a preview. */
        var running: WatchService? = null
            private set
        private const val PLACE_X = "overlay_x"
        private const val PLACE_Y = "overlay_y"
        private const val SHIFT_START = "shift_start"
        private const val SHIFT_CENTS = "shift_cents"
        private const val SHIFT_SEEN = "shift_seen"
        private const val GPS_MS = 10_000L
        private const val LOOKOUT_MS = 1_000L
        private const val PREVIEW_MS = 10_000L
        private const val LAST_ALIVE = "last_alive"
        private const val SETTLE_MS = 200L
        private const val POLL_MS = 1_000L
        private const val IDLE_POLL_MS = 5_000L
        private const val ALIVE_MS = 60_000L
        private const val GAP_MS = 300_000L
    }
}

/** Public Android features added after version 6, looked up by name so older phones still work. */
private object Newer {
    private val found = HashMap<String, java.lang.reflect.Method?>()
    private fun method(c: Class<*>, name: String) = found.getOrPut("${c.name}.$name") {
        try { c.getMethod(name) } catch (e: NoSuchMethodException) { null }
    }
    private fun call(on: Any, c: Class<*>, name: String): Any? =
        try { method(c, name)?.invoke(on) } catch (e: Exception) { null }

    fun text(n: AccessibilityNodeInfo, name: String) = call(n, AccessibilityNodeInfo::class.java, name) as? CharSequence
    fun heading(n: AccessibilityNodeInfo) = call(n, AccessibilityNodeInfo::class.java, "isHeading") == true
    fun windowTitle(w: android.view.accessibility.AccessibilityWindowInfo) =
        (call(w, w.javaClass, "getTitle") as? CharSequence)?.toString()?.ifBlank { null }
}
