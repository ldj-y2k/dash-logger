package com.dashlogger.app

import java.util.Locale

/** Where the label sits, as parts of the screen: [x] is its middle's distance from the center, [y] its top. */
data class Spot(val x: Float, val y: Float) {
    /** Keeps the whole label on screen. */
    fun inside(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Spot {
        val side = Math.max(0f, (screenWidth - width) / 2f / screenWidth)
        val low = Math.max(0f, (screenHeight - height).toFloat() / screenHeight)
        return Spot(x.coerceIn(-side, side), y.coerceIn(0f, low))
    }
    companion object { val START = Spot(0f, 0.24f) }
}

/** Money earned this dash and when it began. */
data class Shift(val startMs: Long, val cents: Int, val seenMs: Long)

/** Decides what the small overlay says. During a dash it is hidden only inside a store and in chats. */
class Glance(var shift: Shift? = null, private val saved: (Shift) -> Unit = {}) {
    private var offer: Offer? = null
    private var inStore = false
    /** This store's order is picked up, so the next drive means you have left. */
    private var pickedUp = false
    var onDash = false; private set
    /** Inside a store or a chat, where nothing extra should show. */
    var hidden = false; private set
    private var shown: String? = null
    private var blankSince = 0L
    private var candidate: Pair<Int, Long>? = null
    private var awayFromDash = false
    /** When the dash began, by Dasher's online time, until a settled total can go with it. */
    private var began: Long? = null
    var lastType = ""; private set

    /** For a logger that restarts while you are at a store. */
    fun resume(atStore: Boolean) { inStore = inStore || atStore }

    fun click(label: String) {
        when (label) {
            "Arrived at store" -> { inStore = true; pickedUp = false; shown = null }
            "Start pickup" -> pickedUp = false
            "Confirm pickup" -> pickedUp = true
        }
    }

    /** What to show, or null for nothing. Call with an empty list when Dasher is not on screen. */
    fun frame(now: Long, nodes: List<Node>): String? {
        if (nodes.isEmpty()) { shown = null; return null }
        var type = Catalog.name(nodes)
        // Looking ahead at a later stop is not the same as being on the way to it.
        if (type == "Drop-off: overview" && LegReader.read(nodes)?.kind != "dropoff") type = "Later stop"
        lastType = type
        earned(now, type, nodes)
        when {
            type == "Waiting for offers" || type == "Drop-off: driving" || type == "Drop-off: overview" -> inStore = false
            type == "Pickup: driving" && pickedUp -> { inStore = false; pickedUp = false }
            type.startsWith("Pickup:") && type != "Pickup: driving" && nodes.any { it.label in AT_STORE } -> inStore = true
            type in IN_STORE -> inStore = true
        }
        if (type == "Home") onDash = false
        else if (type == "Waiting for offers" || type.startsWith("Offer") || type.startsWith("Pickup") || type.startsWith("Drop-off") || type == "Dash menu") onDash = true
        if (type != "Blank or loading") blankSince = 0L else if (blankSince == 0L) blankSince = now
        // A typing box means a chat, even one with no messages yet.
        val chat = type.startsWith("Chat") || nodes.any { it.extra["input"] == "true" }
        hidden = inStore || chat
        shown = when {
            type == "Offer" -> { val o = OfferReader.read(nodes); val r = o?.let { rate(it) }
                // While it reloads, part of the offer can be missing.
                if (r != null) { offer = o; r } else shown?.takeIf { it.startsWith("Offer") } }
            type == "Offer: decline prompt" || type == "Offer: item list" -> offer?.let { rate(it) }
            inStore || chat || !onDash -> null
            // Dasher blinks between screens. Keep what was there, hidden or not.
            type == "Blank or loading" && now - blankSince <= BLANK_MS -> shown
            else -> shiftRate(now)
        }
        return shown
    }

    private fun rate(o: Offer): String? {
        val pay = o.payCents ?: return null
        val parts = ArrayList<String>()
        o.miles?.takeIf { it > 0 }?.let { parts.add(money(pay / it) + "/mi") }
        o.minutes?.takeIf { it > 0 }?.let { parts.add("est. $" + Math.round(pay * 0.6 / it) + "/hr") }
        return if (parts.isEmpty()) null else "Offer  " + parts.joinToString("  \u2022  ")
    }

    /** A dash stands in until there is a rate, so a missing label always means it is hidden. */
    private fun shiftRate(now: Long): String {
        val none = "Shift  \u2014/hr"
        val s = shift ?: return none
        val ms = now - s.startMs
        if (s.cents == 0 || ms < MIN_MS || now - s.seenMs > STALE_MS) return none
        return "Shift  " + money(s.cents * 3_600_000.0 / ms) + "/hr"
    }

    private fun money(cents: Double) = String.format(Locale.US, "$%.2f", cents / 100)

    /** Reads the dash total, and the online time when Dasher gives it. */
    private fun earned(now: Long, type: String, nodes: List<Node>) {
        if (type == "Home") { awayFromDash = true; candidate = null; began = null; return }
        val ls = nodes.map { it.label }.filter { it.isNotEmpty() }
        val time = if (type == "Delivery summary") ls.getOrNull(ls.indexOf("Total online time") + 1)?.let { online(it) } else null
        if (time != null) began = now - time
        val cents = when (type) {
            "Waiting for offers" -> ls.indexOf("This dash").takeIf { it > 0 }?.let { i -> ls.take(i).takeLastWhile { DIGIT.matches(it) }.joinToString("") }
            "Delivery summary" -> ls.drop(ls.indexOf("This dash so far") + 1).takeWhile { DIGIT.matches(it) }.joinToString("")
            "Dash menu" -> ls.getOrNull(ls.indexOf("This dash") + 1)
            else -> null
        }?.takeIf { TOTAL.matches(it) }?.let { OfferReader.cents(it) } ?: return
        // The digits roll while they change, so wait until the same total is seen twice.
        val c = candidate
        if (c == null || c.first != cents) { candidate = cents to now; if (cents != shift?.cents || awayFromDash) return }
        val since = candidate!!.second
        val old = shift
        var next = when {
            old != null && cents >= old.cents && now - old.seenMs < STALE_MS && !(awayFromDash && cents == 0) -> old.copy(cents = cents, seenMs = now)
            now - since < SURE_MS -> return
            cents == 0 -> Shift(since, 0, now)
            began != null -> Shift(began!!, cents, now)
            else -> return // Joined partway through: the start is unknown until the next summary.
        }
        // Dasher's own online time wins when it differs, for example after a pause.
        began?.let { if (Math.abs(it - next.startMs) > 90_000) next = next.copy(startMs = it) }
        began = null
        awayFromDash = false
        shift = next
        if (old == null || old.cents != next.cents || old.startMs != next.startMs || now - lastSaved > 60_000) { lastSaved = now; saved(next) }
    }
    private var lastSaved = 0L

    private fun online(s: String): Long? {
        val m = ONLINE.find(s) ?: return null
        if (m.value.isBlank()) return null
        return ((m.groupValues[1].toLongOrNull() ?: 0) * 60 + (m.groupValues[2].toLongOrNull() ?: 0)) * 60_000
    }

    private companion object {
        val AT_STORE = setOf("Start pickup", "Arrived on time", "Confirm pickup", "View instructions")
        val IN_STORE = setOf("Pickup: steps", "Pickup: verify items", "Pickup: wrong order warning", "Help: order not found")
        val DIGIT = Regex("""[$.\d]""")
        val TOTAL = Regex("""^\$\d{1,4}\.\d{2}$""")
        val ONLINE = Regex("""(?:(\d+) hr)? ?(?:(\d+) min)?""")
        const val BLANK_MS = 3_000L
        const val SURE_MS = 1_000L
        const val MIN_MS = 60_000L
        const val STALE_MS = 6 * 3_600_000L
    }
}
