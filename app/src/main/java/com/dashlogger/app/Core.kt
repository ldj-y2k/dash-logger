package com.dashlogger.app

/** Pure logic with no Android classes, so it can be tested on a computer. */

/** One element on the Dasher screen, in the order it appears. */
data class Node(
    val id: String?,
    val text: String?,
    val desc: String? = null,
    val cls: String? = null,
    val depth: Int = 0,
    val clickable: Boolean = false,
    val enabled: Boolean = true,
    val hidden: Boolean = false,
    /** Other details Android exposes, such as position (box) or progress (range). */
    val extra: Map<String, String> = emptyMap(),
) {
    val label: String get() = (if (!text.isNullOrBlank()) text else desc ?: "").trim()
}

data class Offer(
    val ddOfferId: String? = null,
    val payCents: Int? = null,
    val miles: Double? = null,
    val store: String? = null,
    val stores: Int? = null,
    val deliverBy: String? = null,
    val mayPayMore: Boolean = false,
    val platinum: Boolean = false,
    val foundBy: String = "id",
    val storeAddress: String? = null,
    /** You chose "Decline & pause store". */
    val pausedStore: Boolean = false,
    val stops: Int? = null,
    val minutes: Int? = null,
    val tipsIncluded: Boolean = false,
    /** What happened to it. Filled in by the Tracker. */
    val countdownStart: Int? = null,
    val secondsLeft: Int? = null,
    val declinePrompts: Int = 0,
    val declineNote: String? = null,
    val acceptanceRate: String? = null,
    val outcomeGuess: String? = null,
    /** Street names shown on the map when a pin was tapped. */
    val pins: List<String> = emptyList(),
    val itemCount: Int? = null,
    val badge: String? = null,
    val returnedFrom: Long? = null,
    val returnedWhy: String? = null,
    val idleSince: Long? = null,
    val idleFrom: String? = null,
    val zoneWait: String? = null,
    /** Demand shown on the offer's map, such as "Very busy" and "+$1". */
    val mapLabels: List<String> = emptyList(),
)

/** The "Are you sure you want to decline?" pop-up. */
data class DeclinePrompt(val note: String?, val acceptanceRate: String?)

object OfferReader {
    private val MONEY = Regex("""\$\s?(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{2}))?""")
    private val PAY = Regex("""^\$\s?\d[\d,]*(\.\d{2})?\+?$""")
    private val MILES = Regex("""(\d+(?:\.\d+)?)\s*mi\b""", RegexOption.IGNORE_CASE)
    private val MINUTES = Regex("""(?:(\d+)\s*hr?s?\s*)?(\d+)\s*min\b""", RegexOption.IGNORE_CASE)
    private val STOPS = Regex("""^(\d+)\s+stops?\b""", RegexOption.IGNORE_CASE)
    private val DELIVER_BY = Regex("""^Deliver by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val CLOCK = Regex("""^(\d{1,2}):([0-5]\d)$""")
    private val ADDRESS = Regex(""",.*\b\d{5}\b|,\s*[A-Z]{2}$""")
    private val PERCENT = Regex("""^\d{1,3}%$""")
    private val PIN = Regex("""^\d+[A-Za-z]?\s+[A-Za-z]""")
    private val ORDER_ITEMS = Regex("""^Pick up \d+ orders? \((\d+) items?\)$""", RegexOption.IGNORE_CASE)
    private val MAP_LABEL = Regex("""^\+\$\d[\d.]*$|^(very |usually )?busy$""", RegexOption.IGNORE_CASE)
    private const val OFFER_ID = "assignment_id_text"

    /** Returns the offer on screen, or null when this is not an offer screen. */
    fun read(nodes: List<Node>): Offer? {
        if (declinePrompt(nodes) != null) return null
        val byId = nodes.any { it.id == OFFER_ID }
        val hasDecline = nodes.any { it.label.equals("Decline", true) }
        // Current layout: "2 stops (11.7 mi) • 25 min" plus a Decline button, with no internal names.
        val at = nodes.indexOfFirst { STOPS.containsMatchIn(it.label) && MILES.containsMatchIn(it.label) }
        val byLayout = !byId && hasDecline && at >= 0
        val byText = !byId && !byLayout && hasDecline && pay(nodes) != null && nodes.any { MILES.containsMatchIn(it.label) }
        if (!byId && !byLayout && !byText) return null

        val summary = nodes.getOrNull(at)?.label
        val fields = nodes.filter { it.id == "text_field" }
        val offer = Offer(
            ddOfferId = nodes.firstOrNull { it.id == OFFER_ID }?.label?.ifEmpty { null },
            payCents = fields.firstNotNullOfOrNull { cents(it.label) } ?: pay(nodes),
            miles = summary?.let { miles(it) } ?: fields.firstNotNullOfOrNull { miles(it.label) } ?: nodes.firstNotNullOfOrNull { miles(it.label) },
            deliverBy = nodes.firstNotNullOfOrNull { DELIVER_BY.find(it.label)?.groupValues?.get(1) },
            mayPayMore = nodes.any { it.label.contains("Total will be higher", true) },
            platinum = nodes.any { it.label.contains("Platinum status gave you priority", true) },
            foundBy = if (byId) "id" else if (byLayout) "layout" else "text",
            stops = summary?.let { STOPS.find(it)?.groupValues?.get(1)?.toIntOrNull() },
            minutes = summary?.let { MINUTES.find(it) }?.let { m ->
                (m.groupValues[1].toIntOrNull() ?: 0) * 60 + m.groupValues[2].toInt()
            },
            tipsIncluded = nodes.any { it.label.contains("incl. tips", true) },
            pins = nodes.take(maxOf(0, nodes.indexOfFirst { it.label.equals("Decline", true) }))
                .map { it.label }.filter { PIN.containsMatchIn(it) }.distinct(),
            itemCount = nodes.mapNotNull { ORDER_ITEMS.find(it.label)?.groupValues?.get(1)?.toIntOrNull() }.takeIf { it.isNotEmpty() }?.sum(),
            mapLabels = nodes.map { it.label }.filter { MAP_LABEL.matches(it) }.distinct(),
            badge = nodes.firstOrNull { it.label.startsWith("[icon] High pay") }?.label?.removePrefix("[icon] "),
        )
        if (byLayout) {
            // Below the summary, each pickup is a name followed by its address.
            val below = nodes.drop(at + 1).map { it.label }.filter { it.isNotEmpty() }
            val pickups = below.zipWithNext().filter { (a, b) -> !isDropoff(a) && !isAddress(a) && isAddress(b) }
            if (pickups.isEmpty()) return offer.copy(store = below.firstOrNull()?.takeIf { !isDropoff(it) && !isAddress(it) })
            return offer.copy(
                store = pickups.joinToString(" + ") { it.first },
                storeAddress = pickups.joinToString(" + ") { it.second },
                stores = pickups.size,
            )
        }
        val names = nodes.filter { it.id == "display_name" }.map { it.label }.filter { it.isNotEmpty() && !isDropoff(it) }
        return offer.copy(store = names.joinToString(" + ").ifEmpty { null }, stores = names.size.takeIf { it > 0 })
    }

    fun declinePrompt(nodes: List<Node>): DeclinePrompt? {
        if (nodes.none { it.label.contains("want to decline", true) }) return null
        return DeclinePrompt(
            nodes.firstOrNull { it.label.contains("lower", true) && it.label.contains("acceptance rate", true) }?.label,
            nodes.map { it.label }.filter { PERCENT.matches(it) }.distinct().joinToString(" / ").ifEmpty { null },
        )
    }

    /** The list of items, opened from an offer. */
    fun isItemList(nodes: List<Node>) = nodes.any { it.label.equals("Item list", true) }

    /** Seconds on the countdown, such as "0:46". */
    fun countdown(nodes: List<Node>): Int? = nodes.firstNotNullOfOrNull { CLOCK.find(it.label) }
        ?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }

    fun isWaiting(nodes: List<Node>) = nodes.any {
        it.label.startsWith("Finding offers", true) || it.label.startsWith("Looking for offers", true)
    }

    /** The biggest plain amount. Map labels such as "+$1" are peak pay, not the offer. */
    private fun pay(nodes: List<Node>): Int? =
        nodes.filter { PAY.matches(it.label) }.maxByOrNull { height(it) }?.let { cents(it.label) }

    private fun height(n: Node): Int {
        val b = n.extra["box"]?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return 0
        return if (b.size == 4) b[3] - b[1] else 0
    }

    private fun isDropoff(s: String) = s.contains("dropoff", true) || s.contains("drop-off", true)
    private fun isAddress(s: String) = ADDRESS.containsMatchIn(s)

    fun cents(s: String): Int? {
        val m = MONEY.find(s) ?: return null
        val dollars = m.groupValues[1].replace(",", "").toLongOrNull() ?: return null
        val total = dollars * 100 + (m.groupValues[2].toLongOrNull() ?: 0)
        return if (total <= 1_000_000) total.toInt() else null
    }

    private fun miles(s: String): Double? = MILES.find(s)?.groupValues?.get(1)?.toDoubleOrNull()
}

interface Sink {
    fun offer(startedMs: Long, lastSeenMs: Long, endedMs: Long?, endReason: String?, offer: Offer)
    fun screen(atMs: Long, offerStartedMs: Long, kind: String, nodes: List<Node>)
    fun click(atMs: Long, offerStartedMs: Long, node: Node)
    fun stop(stop: Stop) {}
    fun items(key: Long, offerStartedMs: Long, customer: String?, items: List<Item>) {}
    fun message(atMs: Long, stopId: Long, who: String, support: Boolean, text: String) {}
    fun accepted(offerStartedMs: Long) {}
    fun finalPay(offerStartedMs: Long, pay: FinalPay) {}
    fun earned(atMs: Long, page: DashPage, index: Int, row: Earned) {}
    fun signal(signal: Signal) {}
    fun history(viewedMs: Long, tab: String, parts: List<List<PastOffer>>) {}
}

/** Turns a stream of screens into separate offers, plus the screens around each one. */
class Tracker(private val sink: Sink) {
    private val trips = Trips(sink)
    private val earnings = Earnings(sink)
    private val signals = Signals(sink)
    private val history = History(sink)
    private val past = ArrayList<Live>()

    /** When on, screens and taps away from offers are saved too. */
    var everything = false
    private var otherShape: Int? = null

    private class Live(val started: Long, var offer: Offer, var lastSeen: Long, var lastNodes: List<Node>) {
        val items = LinkedHashMap<String, Item>()
        var savedShape: Int? = null
        var savedNodes: List<Node>? = null
        var clock: Pair<Long, Int>? = null
        var onPrompt = false
        /** When the offer first vanished, while we wait to see what replaces it. */
        var blankSince: Long? = null
        var ended: Long? = null
        var why: String? = null
        fun expires(): Long = clock?.let { (at, secs) -> at + secs * 1000L } ?: 0L
    }

    private var live: Live? = null
    private var recent: Live? = null
    private var afterShape: Int? = null
    private var before: Pair<Long, List<Node>>? = null

    /** True while the service should keep checking the screen even if no event arrives. */
    fun busy(now: Long): Boolean = live != null || inAfterWindow(now)

    private fun inAfterWindow(now: Long): Boolean {
        val r = recent ?: return false
        return now - r.lastSeen in 0..AFTER_MS
    }

    /** Call with an empty list when the Dasher app is not on screen. */
    fun frame(now: Long, nodes: List<Node>) {
        val cur = live
        if (nodes.isEmpty()) {
            if (cur != null && now - cur.lastSeen > HIDDEN_GRACE_MS) close(cur, now, "dasher_not_visible")
            return
        }
        val listed = if (OfferReader.isItemList(nodes)) cur ?: recent?.takeIf { now <= it.expires() }?.also { reopen(it) } else null
        if (listed != null) {
            visible(listed, now, nodes, "offer_items")
            val had = listed.items.toMap()
            for (i in Trips.offerItems(nodes)) {
                // The same item with different options is a different item. One without options may just be cut off at the edge.
                if (i.note != null) listed.items.remove(i.name)
                else if (listed.items.keys.any { it.startsWith(i.name + "\n") }) continue
                listed.items[if (i.note == null) i.name else i.name + "\n" + i.note] = i
            }
            if (listed.items != had) sink.items(listed.started, listed.started, null, listed.items.values.toList())
            return
        }
        val prompt = OfferReader.declinePrompt(nodes)
        if (prompt != null) {
            val o = cur ?: recent?.takeIf { now - it.lastSeen <= FLICKER_MS }?.also { reopen(it) }
            if (o != null) { onPrompt(o, now, nodes, prompt); return }
        }
        val seen = OfferReader.read(nodes)
        if (seen == null) { notOffer(now, nodes, cur); return }

        val target: Live = when {
            cur != null && sameOffer(cur.offer, seen) -> cur
            cur != null -> { close(cur, now, "replaced"); open(now, seen, nodes) }
            else -> {
                val r = recent
                // The same details before the countdown runs out is still the same offer.
                if (r != null && (now - r.lastSeen <= FLICKER_MS || now <= r.expires()) && sameOffer(r.offer, seen)) r.also { reopen(it) }
                else open(now, seen, nodes)
            }
        }
        target.offer = merge(target.offer, seen)
        target.onPrompt = false
        visible(target, now, nodes, "offer")
    }

    private fun onPrompt(o: Live, now: Long, nodes: List<Node>, p: DeclinePrompt) {
        o.offer = o.offer.copy(
            declinePrompts = o.offer.declinePrompts + if (o.onPrompt) 0 else 1,
            declineNote = p.note ?: o.offer.declineNote,
            acceptanceRate = p.acceptanceRate ?: o.offer.acceptanceRate,
        )
        o.onPrompt = true
        visible(o, now, nodes, "decline_prompt")
    }

    /** The offer, or its decline pop-up, is on screen. */
    private fun visible(o: Live, now: Long, nodes: List<Node>, kind: String) {
        o.lastSeen = now
        o.lastNodes = nodes
        o.blankSince = null
        OfferReader.countdown(nodes)?.let { secs ->
            o.clock = now to secs
            if (o.offer.countdownStart == null) o.offer = o.offer.copy(countdownStart = secs)
        }
        sink.offer(o.started, now, null, null, o.offer)
        val shape = shape(nodes)
        if (shape != o.savedShape) {
            o.savedShape = shape
            o.savedNodes = nodes
            sink.screen(now, o.started, kind, nodes)
        }
    }

    private fun notOffer(now: Long, nodes: List<Node>, cur: Live?) {
        if (cur != null) {
            if (cur.blankSince == null) cur.blankSince = now
            // Between screens Dasher is briefly blank. Wait to see what comes next.
            if (nodes.all { it.label.isEmpty() } && now - cur.blankSince!! < BLANK_MS) return
            close(cur, cur.blankSince!!, "screen_changed")
        }
        val r = recent?.takeIf { inAfterWindow(now) }
        earnings.frame(now, nodes)
        signals.frame(now, nodes)
        history.frame(now, nodes)
        for (id in trips.frame(now, nodes)) past.firstOrNull { it.started == id }?.let { o ->
            if (o.offer.outcomeGuess != "accepted") {
                o.offer = o.offer.copy(outcomeGuess = "accepted")
                sink.offer(o.started, o.lastSeen, o.ended, o.why, o.offer)
            }
        }
        if (r != null && !r.offer.pausedStore && nodes.any { it.label.startsWith("You've paused offers from this store") }) {
            r.offer = r.offer.copy(pausedStore = true)
            sink.offer(r.started, r.lastSeen, r.ended, r.why, r.offer)
        }
        if (r != null) settle(r, now, nodes)
        if (r != null || everything) {
            val shape = shape(nodes)
            if (r != null && shape != afterShape) sink.screen(now, r.started, "after", nodes)
            else if (r == null && shape != otherShape) sink.screen(now, NO_OFFER, "other", nodes)
            if (r != null) afterShape = shape
            otherShape = shape
        }
        before = now to nodes
    }

    /** With no decline pop-up and time left, what follows is the only clue. */
    private fun settle(r: Live, now: Long, nodes: List<Node>) {
        if (r.offer.outcomeGuess != null || r.why != "screen_changed") return
        val guess = when {
            OfferReader.isWaiting(nodes) -> "unclear"
            now - r.ended!! >= ACCEPT_MS && nodes.any { it.label.isNotEmpty() } -> "likely_accepted"
            else -> return
        }
        r.offer = r.offer.copy(outcomeGuess = guess)
        sink.offer(r.started, r.lastSeen, r.ended, r.why, r.offer)
    }

    /** After a restart: carry on with stops that were underway. */
    fun resume(stops: List<Stop>, customers: Map<Long, String>, offers: Map<Long, Offer>) = trips.resume(stops, customers, offers)

    fun click(now: Long, node: Node) {
        trips.click(now, node)
        val o = live ?: recent?.takeIf { inAfterWindow(now) }
        if (o != null || everything) sink.click(now, o?.started ?: NO_OFFER, node)
    }

    private fun open(now: Long, offer: Offer, nodes: List<Node>): Live {
        val l = Live(now, offer.copy(idleSince = trips.idleSince, idleFrom = trips.idleFrom, zoneWait = trips.zoneWait), now, nodes)
        past.add(l)
        if (past.size > 60) past.removeAt(0)
        live = l
        recent = null
        otherShape = null
        afterShape = null
        sink.offer(now, now, null, null, l.offer)
        before?.takeIf { now - it.first <= BEFORE_MS }?.let { sink.screen(it.first, now, "before", it.second) }
        before = null
        return l
    }

    private fun reopen(l: Live) {
        l.offer = l.offer.copy(outcomeGuess = null, secondsLeft = null)
        l.ended = null
        l.why = null
        live = l
    }

    private fun close(l: Live, ended: Long, reason: String) {
        // The final frame shows how much time was left on the countdown.
        if (l.lastNodes != l.savedNodes) {
            sink.screen(l.lastSeen, l.started, "offer_last", l.lastNodes)
            l.savedNodes = l.lastNodes
        }
        val left = l.clock?.let { (at, secs) -> maxOf(0, secs - ((ended - at) / 1000).toInt()) }
        val guess = when {
            reason != "screen_changed" || left == null -> null
            left <= TIMEOUT_SLACK_S -> "timed_out"
            l.onPrompt -> "declined"
            else -> null
        }
        l.offer = l.offer.copy(secondsLeft = left, outcomeGuess = guess)
        l.ended = ended
        l.why = reason
        findEarlier(l)
        sink.offer(l.started, l.lastSeen, ended, reason, l.offer)
        trips.offerClosed(l.started, l.offer, ended)
        live = null
        recent = l
        afterShape = null
    }

    /** Was this offered before, and turned down or missed? */
    private fun findEarlier(l: Live) {
        if (l.offer.returnedFrom != null) return
        val names = l.offer.store?.split(" + ") ?: return
        for (p in past.asReversed()) {
            if (p === l || p.ended == null || l.started - p.ended!! > RETURN_MS) continue
            if (p.offer.outcomeGuess !in setOf("declined", "timed_out", "unclear")) continue
            if (p.offer.store?.split(" + ")?.none { it in names } != false) continue
            val pin = customerPins(p.offer).any { it in customerPins(l.offer) }
            val miles = p.offer.miles != null && l.offer.miles != null && Math.abs(p.offer.miles!! - l.offer.miles!!) <= 0.2
            if (!pin && !miles) continue
            l.offer = l.offer.copy(returnedFrom = p.started, returnedWhy = if (pin) "same_address" else "same_store_and_miles")
            return
        }
    }

    /** Pins can also show the store, which proves nothing about the customer. */
    private fun customerPins(o: Offer): Set<String> {
        val stores = o.storeAddress?.split(" + ")?.map { Places.street(it.substringBefore(",")) } ?: emptyList()
        return o.pins.map { Places.street(it.substringBefore(",")) }.filter { it !in stores }.toSet()
    }

    companion object {
        const val RETURN_MS = 45 * 60_000L
        const val NO_OFFER = 0L
        const val AFTER_MS = 120_000L
        const val BEFORE_MS = 600_000L
        const val FLICKER_MS = 4_000L
        const val HIDDEN_GRACE_MS = 3_000L
        const val BLANK_MS = 5_000L
        const val ACCEPT_MS = 10_000L
        const val TIMEOUT_SLACK_S = 2

        fun sameOffer(a: Offer, b: Offer): Boolean {
            if (a.ddOfferId != null && b.ddOfferId != null) return a.ddOfferId == b.ddOfferId
            var differ = 0
            if (a.payCents != null && b.payCents != null && a.payCents != b.payCents) differ++
            if (a.miles != null && b.miles != null && a.miles != b.miles) differ++
            if (a.store != null && b.store != null && a.store != b.store) differ++
            return differ < 2
        }

        fun merge(a: Offer, b: Offer) = a.copy(
            ddOfferId = b.ddOfferId ?: a.ddOfferId,
            payCents = b.payCents ?: a.payCents,
            miles = b.miles ?: a.miles,
            // Part of a stack can appear a moment late, so keep whichever view named the most stores.
            store = if ((b.stores ?: 0) > (a.stores ?: 0)) b.store else a.store ?: b.store,
            stores = listOfNotNull(a.stores, b.stores).maxOrNull(),
            deliverBy = b.deliverBy ?: a.deliverBy,
            mayPayMore = a.mayPayMore || b.mayPayMore,
            platinum = a.platinum || b.platinum,
            storeAddress = if ((b.stores ?: 0) > (a.stores ?: 0)) b.storeAddress else a.storeAddress ?: b.storeAddress,
            stops = b.stops ?: a.stops,
            minutes = b.minutes ?: a.minutes,
            tipsIncluded = a.tipsIncluded || b.tipsIncluded,
            pins = (a.pins + b.pins).distinct(),
            itemCount = listOfNotNull(a.itemCount, b.itemCount).maxOrNull(),
            badge = a.badge ?: b.badge,
            mapLabels = (a.mapLabels + b.mapLabels).distinct(),
        )

        private val DIGITS = Regex("\\d+")
        private val MOVING = setOf("box", "range")
        /** "Finding offers", "Finding offers." and "Finding offers..." are the same screen. */
        private val DOTS = Regex("[.\\u2026\\u200b-\\u200d\\s]+$")
        private fun plain(s: String) = s.replace(DOTS, "").replace(DIGITS, "#")

        /** Ignores digits, positions and progress, so a ticking countdown is not a new screen. */
        fun shape(nodes: List<Node>): Int = nodes.map { n ->
            listOf(n.id, plain(n.label), n.enabled,
                (n.extra - MOVING).mapValues { it.value.replace(DIGITS, "#") })
        }.hashCode()
    }
}

/** Notices when the Dasher app comes and goes, ignoring brief blanks. */
class Presence {
    private var visible = false
    private var emptySince = 0L
    val showing get() = visible

    /** Returns an event name and the time it happened, or null if nothing changed. */
    fun see(now: Long, nowVisible: Boolean): Pair<String, Long>? {
        if (nowVisible) {
            emptySince = 0
            if (visible) return null
            visible = true
            return "dasher_visible" to now
        }
        if (!visible) return null
        if (emptySince == 0L) { emptySince = now; return null }
        if (now - emptySince < 3_000) return null
        visible = false
        return ("dasher_gone" to emptySince).also { emptySince = 0 }
    }
}

object Format {
    private val ID_VIEWS = setOf("id_type_selector", "scan_hint_text", "issue_with_verification")

    /**
     * True only for the ID-checking screen itself, recognized by its view IDs.
     * Wording alone never counts, and an offer is never treated as an ID check:
     * an offer may well say that an ID is required.
     */
    fun isIdCheck(nodes: List<Node>) = OfferReader.read(nodes) == null &&
        nodes.any { it.id in ID_VIEWS || it.id?.startsWith("verify_id_") == true }

    private val ID_WORDS = Regex(
        """\b(scan|photo of|picture of)\b.{0,30}\b(id|license|front|back|barcode)\b|date of birth|birth ?date|\bdob\b|(license|id) number""",
        RegexOption.IGNORE_CASE,
    )
    private val DATE_OR_NUMBER = Regex("""\d{1,4}[/.-]\d{1,2}[/.-]\d{1,4}|(?=[A-Z0-9-]*\d{3})[A-Z0-9-]{5,}""")

    /**
     * A backup for ID screens with no internal names. Never applies to an offer.
     * Words stay, so nothing is lost if this is wrong; dates and long numbers become [hidden].
     */
    fun mayShowId(nodes: List<Node>) = OfferReader.read(nodes) == null && OfferReader.declinePrompt(nodes) == null &&
        nodes.any { ID_WORDS.containsMatchIn(it.label) }

    fun hideNumbers(nodes: List<Node>) = nodes.map { n ->
        fun hide(s: String) = s.replace(DATE_OR_NUMBER, "[hidden]")
        n.copy(text = n.text?.let(::hide), desc = n.desc?.let(::hide),
            extra = n.extra.mapValues { (k, v) -> if (k in WORDLESS) v else hide(v) })
    }

    /** Keeps the layout and view IDs but drops the words. */
    fun withoutText(nodes: List<Node>) = nodes.map { n ->
        n.copy(text = null, desc = null, extra = n.extra.filterKeys { it in WORDLESS })
    }
    private val WORDLESS = setOf("box", "range", "selected", "checked", "heading", "list", "item", "input")

    fun json(nodes: List<Node>): String = nodes.joinToString(",", "[", "]") { n ->
        buildList {
            add("\"d\":${n.depth}")
            n.id?.let { add("\"id\":${quote(it)}") }
            n.text?.let { add("\"t\":${quote(it)}") }
            n.desc?.let { add("\"desc\":${quote(it)}") }
            n.cls?.let { add("\"c\":${quote(it)}") }
            if (n.clickable) add("\"click\":true")
            if (!n.enabled) add("\"off\":true")
            if (n.hidden) add("\"hidden\":true")
            n.extra.forEach { (k, v) -> add("${quote(k)}:${quote(v)}") }
        }.joinToString(",", "{", "}")
    }

    fun quote(s: String): String = buildString {
        append('"')
        for (ch in s) when {
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch == '\n' -> append("\\n")
            ch < ' ' || ch in '\uD800'..'\uDFFF' || ch == '\u2028' || ch == '\u2029' ->
                append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            else -> append(ch)
        }
        append('"')
    }

    fun csv(cells: List<Any?>): String = cells.joinToString(",") { c ->
        val s = c?.toString() ?: ""
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
