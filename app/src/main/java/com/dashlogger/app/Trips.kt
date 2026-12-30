package com.dashlogger.app

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One pickup or drop-off. Times are UTC milliseconds. */
data class Stop(
    val id: Long,
    val offerStartedMs: Long? = null,
    val kind: String,
    /** Store name for a pickup. For a drop-off, the customer; never used to link records. */
    val name: String? = null,
    val street: String? = null,
    val city: String? = null,
    val unit: String? = null,
    val building: String? = null,
    val due: String? = null,
    val nearMs: Long? = null,
    val arrivedMs: Long? = null,
    val arrivedBy: String? = null,
    val startedMs: Long? = null,
    val doneMs: Long? = null,
    val status: String = "open",
    val itemCount: Int? = null,
    val handoff: String? = null,
    val instructions: String? = null,
    val code: String? = null,
    val calls: Int = 0,
    val texts: Int = 0,
    /** For a drop-off, the pickup this order came from. */
    val pickupId: Long? = null,
    /** DoorDash support called this a priority customer. */
    val priority: Boolean = false,
    /** DoorDash's note about the customer, such as "tends to leave higher tips". */
    val hint: String? = null,
    /** A warning about the store, such as "Have staff check DoorDash tablet". */
    val alert: String? = null,
    val unassignedMs: Long? = null,
    /** The problem picked in Help, then the reason picked for unassigning. */
    val unassignIssue: String? = null,
    val unassignReason: String? = null,
    val completionProtected: Boolean? = null,
)

data class Item(val name: String, val count: Int, val note: String? = null) {
    /** What the customer actually wrote, as opposed to menu choices such as "Bread: Italian". */
    val request: String? get() = note?.lines()?.takeWhile { !OPTION.containsMatchIn(it) }?.joinToString(" ") { it.trim() }?.trim()?.ifEmpty { null }
    private companion object { val OPTION = Regex("^[^:]{2,80}:") }
}
data class FinalPay(val totalCents: Int, val baseCents: Int?, val peakCents: Int?, val tips: List<Tip> = emptyList())

/** What a pickup or delivery screen says about the current stop. */
data class Leg(
    val kind: String, val name: String? = null, val street: String? = null, val city: String? = null,
    val unit: String? = null, val building: String? = null, val due: String? = null, val customer: String? = null,
    val handoff: String? = null, val instructions: List<String> = emptyList(), val code: String? = null, val hint: String? = null,
    val alert: String? = null,
)

object LegReader {
    private val DUE = Regex("""^(Pick up|Deliver) by (.+)$""", RegexOption.IGNORE_CASE)
    private val BY = Regex("""^by (\d{1,2}:\d{2} [AP]M)$""", RegexOption.IGNORE_CASE)
    private val CITY = Regex("""^.+,\s*[A-Z]{2}\s+\d{5}""")
    private val ONE_LINE = Regex("""^(.+?),\s*(.+\b\d{5}\b.*)$""")
    private val HANDOFF = Regex("""^(Leave (it )?(at|on|with|in)|Hand (it )?(to|directly)|Meet )""", RegexOption.IGNORE_CASE)
    private val INSTRUCTION_IDS = setOf("bottom_sheet_instructions", "dasher_instruction_content_expanded", "dasher_instruction_content_collapsed", "dasher_instruction_content")
    private val CODE = Regex("""\b(?:code|gate|key ?pad|buzzer)\b\D{0,15}?([#*]{0,2}\d{3,8}[#*]{0,2})(?!\d)""", RegexOption.IGNORE_CASE)
    private val CODE_LABEL = Regex("""^(entry|gate|door|access|building) code$""", RegexOption.IGNORE_CASE)

    fun read(nodes: List<Node>): Leg? {
        val ls = nodes.filter { it.label.isNotEmpty() }
        if (ls.any { it.label == "Copy address" }) return null // Looking ahead at a different stop.
        val due = ls.firstNotNullOfOrNull { DUE.find(it.label) }
        if (due != null) return withIds(ls, due)
        // Drop-off card: "Deliver to ...", "by 12:44 PM", address, notes.
        val i = ls.indexOfFirst { it.label.startsWith("Deliver to ") }
        if (i < 0 || ls.none { it.label == "Directions" }) return null
        val by = ls.drop(i).firstNotNullOfOrNull { BY.find(it.label)?.groupValues?.get(1) } ?: return null
        val c = ls.indexOfFirst { CITY.containsMatchIn(it.label) }
        return Leg("dropoff", ls[i].label.removePrefix("Deliver to "), ls.getOrNull(c - 1)?.label?.takeIf { c > 0 },
            ls.getOrNull(c)?.label, after(ls, "Apt/Suite"), after(ls, "Building Name"), by,
            handoff = handoff(ls), instructions = notes(ls), code = code(ls))
    }

    private fun withIds(ls: List<Node>, due: MatchResult): Leg {
        val kind = if (due.groupValues[1].startsWith("P", true)) "pickup" else "dropoff"
        fun id(name: String) = ls.firstOrNull { it.id == name }?.label
        fun person(title: String): String? {
            val i = ls.indexOfFirst { it.id == "user_name_label" && it.label.equals(title, true) }
            return if (i < 0) null else ls.drop(i + 1).firstOrNull { it.id == "user_name" }?.label
        }
        val task = id("bottom_sheet_task_title")
        val customer = (person("Delivery for") ?: id("customer_name") ?: task?.takeIf { it.startsWith("Deliver to ") }?.removePrefix("Deliver to "))
            ?.takeIf { it != "Customer" } // A placeholder shown before the name loads.
        val name = if (kind == "pickup") person("Pickup from") ?: task?.takeIf { it.startsWith("Heading to ") }?.removePrefix("Heading to ") else customer
        // A pickup screen's address belongs to the store only while the store is named on it.
        var street = if (kind == "pickup" && name == null) null else id("address_line_1") ?: id("bottom_sheet_address_line_1")
        var city = if (street == null) null else id("address_line_2") ?: id("bottom_sheet_address_line_2")
        ONE_LINE.find(street ?: "")?.let { street = it.groupValues[1]; city = city ?: it.groupValues[2] }
        val drop = kind == "dropoff"
        return Leg(kind, name, street, city, if (drop) after(ls, "Apt/Suite") else null, if (drop) after(ls, "Building Name") else null,
            due.groupValues[2], customer, if (drop) handoff(ls) else null, if (drop) notes(ls) else storeNotes(ls), if (drop) code(ls) else null,
            ls.firstOrNull { it.label.startsWith("This customer ") }?.label,
            id("order_not_in_system_banner"))
    }

    /** Notes on the drop-off steps, which show no name or address. */
    fun steps(nodes: List<Node>): Leg? {
        val ls = nodes.filter { it.label.isNotEmpty() }
        if (ls.none { it.id == "step_title" && it.label.contains("drop-off", true) } &&
            ls.none { it.id == "textView_navBar_title" && it.label.equals("Drop off steps", true) }) return null
        val h = ls.indexOfFirst { HANDOFF.containsMatchIn(it.label) }
        val note = ls.drop(h + 1).takeWhile { it.id == null }.map { it.label }.filter { h >= 0 && !it.startsWith("Apt/Suite") }
        val unit = ls.firstOrNull { it.label.startsWith("Apt/Suite ") }?.label?.removePrefix("Apt/Suite ")
        return Leg("dropoff", unit = unit, handoff = handoff(ls), instructions = note, code = code(ls))
    }

    private fun after(ls: List<Node>, title: String): String? =
        ls.indexOfFirst { it.label.equals(title, true) }.takeIf { it >= 0 }?.let { ls.getOrNull(it + 1)?.label }

    private fun handoff(ls: List<Node>) = ls.firstOrNull { HANDOFF.containsMatchIn(it.label) && it.label.length < 40 }?.label

    private fun notes(ls: List<Node>) = ls.filter { it.id in INSTRUCTION_IDS || (it.id == null && it.label.length > 2 && it.label.first() in "\"\u201c") }
        .map { it.label.trim('"', '\u201c', '\u201d') }.filter { it.isNotBlank() }.distinct()

    /** Store directions, such as "Parking instructions: ..." */
    private fun storeNotes(ls: List<Node>): List<String> = ls.zipWithNext()
        .filter { (a, b) -> a.id == "instructions_title" && b.id?.startsWith("instructions_line_2") == true }
        .map { (a, b) -> a.label + ": " + b.label }.distinct()

    private fun code(ls: List<Node>): String? {
        val i = ls.indexOfFirst { CODE_LABEL.matches(it.label) }
        if (i >= 0) return ls.getOrNull(i + 1)?.label
        return notes(ls).firstNotNullOfOrNull { findCode(it) }
    }

    fun findCode(s: String): String? = CODE.find(s)?.groupValues?.get(1)
}

/** Follows accepted offers through each pickup and drop-off. */
class Trips(private val sink: Sink) {
    private val stops = ArrayList<Stop>()
    private var current: Stop? = null
    private val waitingOffers = LinkedHashMap<Long, Pair<Offer, Long>>()
    private val active = LinkedHashMap<Long, Offer>()
    private var lastTrip: Pair<Long, Map<Long, Offer>>? = null
    private val customerOffer = HashMap<String, Long>()
    private val customerPickup = HashMap<String, Long>()
    /** Per pickup and customer: one store can hold orders for several. */
    private val savedItems = HashMap<Pair<Long, String?>, List<Item>>()
    private val counts = HashMap<Pair<Long, String?>, Int>()
    private val lastCustomer = HashMap<Long, String>()
    private val savedMessages = HashSet<String>()
    private var stepsSeen = false
    private var issue: String? = null
    private var reason: String? = null
    private var guarded: Boolean? = null
    private var dropped: Stop? = null

    fun resume(open: List<Stop>, customers: Map<Long, String>, offers: Map<Long, Offer>) {
        if (stops.isNotEmpty() || current != null) return
        stops.addAll(open)
        active.putAll(offers)
        for (s in open) if (s.kind == "pickup") customers[s.id]?.let { n -> customerPickup[n] = s.id; s.offerStartedMs?.let { customerOffer[n] = it } }
        current = open.lastOrNull { it.status == "open" }
    }

    var idleSince: Long? = null; private set
    var idleFrom: String? = null; private set
    var zoneWait: String? = null; private set

    fun offerClosed(started: Long, offer: Offer, ended: Long) {
        if (offer.outcomeGuess == "declined" || offer.outcomeGuess == "timed_out") waitingOffers.remove(started)
        else waitingOffers[started] = offer to ended
    }

    /** Handles a screen that is not an offer. Returns offers now known to be accepted. */
    fun frame(now: Long, nodes: List<Node>): List<Long> {
        val accepted = ArrayList<Long>()
        val summary = nodes.any { it.label == "This dash so far" }
        val waiting = OfferReader.isWaiting(nodes)
        if (summary || waiting) {
            finish(now, summary || stepsSeen)
            if (summary) finalPay(now, nodes)
            if (waiting) {
                if (idleSince == null) { idleSince = now; idleFrom = "started_waiting" }
                val i = nodes.indexOfFirst { it.label == "Zone offer wait" }
                if (i >= 0) nodes.drop(i + 1).firstOrNull { it.label.isNotEmpty() }?.let { zoneWait = it.label.removePrefix("[icon] ") }
            }
            return accepted
        }
        if (nodes.any { it.label == "Dash Paused" } || nodes.any { it.label == "dx.home_screen.schedule" }) {
            idleSince = null; idleFrom = null; zoneWait = null
        }
        if (unassign(now, nodes)) return accepted
        messages(now, nodes)
        val leg = LegReader.read(nodes)
        // The dropped order can stay on screen for a moment.
        if (leg != null && current == null && dropped?.let { now - it.unassignedMs!! < 10_000 && matches(it, leg) } == true) return accepted
        if (leg != null) {
            onLeg(now, leg, accepted)
            items(nodes, leg)
        } else LegReader.steps(nodes)?.let { s ->
            val c = current
            if (c?.kind == "dropoff") {
                stepsSeen = true
                save(add(c, s).let { if (it.startedMs == null) it.copy(startedMs = now) else it }
                    .let { if (it.arrivedMs == null) it.copy(arrivedMs = now, arrivedBy = "steps") else it })
            }
        }
        val c = current ?: return accepted
        if (nodes.any { it.label == "Arriving soon" } && c.nearMs == null) {
            save(if (c.kind == "dropoff" && c.arrivedMs == null) c.copy(nearMs = now, arrivedMs = now, arrivedBy = "arriving_soon") else c.copy(nearMs = now))
        }
        if (c.kind == "pickup" && c.arrivedMs == null && nodes.any { it.label == "Start pickup" }) save(c.copy(arrivedMs = now, arrivedBy = "screen"))
        return accepted
    }

    /** Follows Help > Unassign. Returns true once Dasher confirms it. */
    private fun unassign(now: Long, nodes: List<Node>): Boolean {
        val ls = nodes.filter { it.label.isNotEmpty() }
        val sure = ls.any { it.label == UNASSIGNED }
        val why = ls.any { it.label == WHY }
        if (sure || why || ls.any { it.label == "Unassign with no pay" }) {
            ls.zipWithNext().firstOrNull { (_, b) -> ORDER_FOR.matches(b.label) }?.let { issue = it.first.label }
            if (ls.any { it.label == "Worry-free unassign" }) guarded = true
        }
        if (why) {
            val i = nodes.indexOfFirst { it.cls == "RadioButton" && it.extra["checked"] == "true" }
            if (i >= 0) nodes.drop(i + 1).firstOrNull { it.label.isNotEmpty() }?.let { reason = it.label }
        }
        if (!sure) return false
        val c = current ?: return true
        val s = c.copy(status = "unassigned", unassignedMs = now, unassignIssue = issue, unassignReason = reason, completionProtected = guarded)
        save(s)
        dropped = s
        current = null
        issue = null; reason = null; guarded = null
        return true
    }

    fun click(now: Long, node: Node) {
        val c = current ?: return
        when {
            c.kind == "pickup" && node.label == "Arrived at store" -> if (c.arrivedBy != "tap") save(c.copy(arrivedMs = now, arrivedBy = "tap"))
            c.kind == "pickup" && node.label == "Start pickup" -> if (c.startedMs == null) save(c.copy(startedMs = now))
            c.kind == "pickup" && node.label == "Confirm pickup" -> save(c.copy(doneMs = now, status = "done"))
            node.label == "Call" -> save(c.copy(calls = c.calls + 1))
        }
    }

    private fun onLeg(now: Long, leg: Leg, accepted: MutableList<Long>) {
        val c = current
        val same = c != null && matches(c, leg)
        if (!same) {
            if (c != null) leave(c, now, leg)
            val known = stops.firstOrNull { it.status == "open" && it !== c && matches(it, leg) && (leg.name != null || leg.street != null) }
            stepsSeen = false
            idleSince = null; idleFrom = null
            save(known ?: Stop(now, kind = leg.kind))
        }
        var s = add(current!!, leg)
        if (leg.kind == "pickup") {
            val from = matchOffer(now, leg.name)
            if (from != null) {
                waitingOffers.remove(from.first)
                active[from.first] = from.second
                accepted.add(from.first)
                sink.accepted(from.first)
            }
            if (s.offerStartedMs == null) s = s.copy(offerStartedMs = from?.first ?: offerNaming(leg.name))
            leg.customer?.let { n -> customerPickup[n] = s.id; s.offerStartedMs?.let { customerOffer[n] = it } }
        } else {
            if (s.offerStartedMs == null) s = s.copy(offerStartedMs = leg.name?.let { customerOffer[it] } ?: active.keys.singleOrNull())
            if (s.pickupId == null) s = s.copy(pickupId = leg.name?.let { customerPickup[it] })
        }
        if (s != current) save(s)
    }

    /** The offer that led to this pickup: the one naming the store, or a very recent one if nothing else is underway. */
    private fun matchOffer(now: Long, store: String?): Pair<Long, Offer>? {
        waitingOffers.entries.removeAll { now - it.value.second > OFFER_LIFE_MS }
        val named = waitingOffers.entries.lastOrNull { names(it.value.first, store) }
        if (named != null) return named.key to named.value.first
        if (active.isNotEmpty()) return null
        return waitingOffers.entries.lastOrNull { now - it.value.second < 120_000 }?.let { it.key to it.value.first }
    }

    private fun offerNaming(store: String?) = active.entries.lastOrNull { names(it.value, store) }?.key ?: active.keys.singleOrNull()

    private fun names(o: Offer, store: String?): Boolean {
        val a = plain(store ?: return false)
        if (a.length < 3) return false
        return o.store?.split(" + ")?.any { val b = plain(it); b.length >= 3 && (a.startsWith(b) || b.startsWith(a)) } == true
    }
    private fun plain(s: String) = s.substringBefore(" (").lowercase().filter { it.isLetterOrDigit() }

    private fun matches(s: Stop, leg: Leg): Boolean {
        if (s.kind != leg.kind) return false
        if (leg.street != null && s.street != null) return Places.street(leg.street) == Places.street(s.street) &&
            (leg.name == null || s.name == null || leg.kind == "pickup" || leg.name == s.name)
        if (leg.name != null && s.name != null) return leg.name == s.name
        return true
    }

    private fun add(s: Stop, l: Leg): Stop {
        val notes = l.instructions.fold(s.instructions) { have, n ->
            when {
                have == null -> n
                have.contains(n.removeSuffix("\u2026").removeSuffix("...").trim()) -> have
                n.startsWith(have.removeSuffix("\u2026").removeSuffix("...").trim()) -> n
                else -> "$have | $n"
            }
        }
        return s.copy(name = s.name ?: l.name, street = s.street ?: l.street, city = s.city ?: l.city, unit = s.unit ?: l.unit,
            building = s.building ?: l.building, due = l.due ?: s.due, handoff = s.handoff ?: l.handoff, instructions = notes, code = s.code ?: l.code, hint = s.hint ?: l.hint, alert = s.alert ?: l.alert)
    }

    /** Moving on to another stop. */
    private fun leave(c: Stop, now: Long, next: Leg) {
        if (c.status != "open") return
        when {
            c.kind == "dropoff" && stepsSeen -> save(c.copy(doneMs = now, status = "done"))
            c.kind == "pickup" && c.arrivedMs != null && next.kind == "dropoff" -> save(c.copy(doneMs = now, status = "done"))
        }
    }

    /** Back to waiting, or the end-of-delivery summary: the trip is over. */
    private fun finish(now: Long, completed: Boolean) {
        val c = current ?: stops.lastOrNull() ?: return
        if (c.status == "open") save(if (c.kind == "dropoff" && completed) c.copy(doneMs = now, status = "done") else c.copy(status = "not_finished"))
        val last = stops.first { it.id == c.id }
        for (s in stops.filter { it.status == "open" }) sink.stop(s.copy(status = "not_finished"))
        idleSince = last.doneMs ?: last.unassignedMs ?: now
        idleFrom = when (last.status) { "done" -> "dropoff:${last.id}"; "unassigned" -> "unassigned:${last.id}"; else -> "stopped" }
        // An offer you were fully unassigned from is not the one being paid.
        lastTrip = now to active.filterKeys { o -> stops.filter { it.offerStartedMs == o }.let { s -> s.isEmpty() || s.any { it.status != "unassigned" } } }
        current = null
        stops.clear(); active.clear(); customerOffer.clear(); customerPickup.clear()
        stepsSeen = false
    }

    private fun save(s: Stop) {
        val i = stops.indexOfFirst { it.id == s.id }
        if (i >= 0) stops[i] = s else stops.add(s)
        current = s
        sink.stop(s)
    }

    private fun finalPay(now: Long, nodes: List<Node>) {
        val (at, offers) = lastTrip ?: return
        if (now - at > 300_000) return
        val ls = nodes.map { it.label }.filter { it.isNotEmpty() }
        val i = ls.indexOf("This offer")
        if (i < 0) return
        fun next(title: String): Int? = ls.indexOf(title).takeIf { it >= 0 }?.let { ls.getOrNull(it + 1) }?.takeIf { it.startsWith("$") }?.let { OfferReader.cents(it) }
        val total = ls.drop(i + 1).take(3).firstOrNull { it.startsWith("$") && it.length > 1 }?.let { OfferReader.cents(it) } ?: return
        val offer = offers.minByOrNull { Math.abs((it.value.payCents ?: 0) - total) }?.key ?: return
        sink.finalPay(offer, next("Base pay").let { base -> FinalPay(total, base, next("Peak pay"),
            if (base == null) emptyList() else Earnings.exact(Earnings.tips(ls.drop(i)), total - base - (next("Peak pay") ?: 0))) })
    }

    private fun items(nodes: List<Node>, leg: Leg) {
        val c = current ?: return
        val total = nodes.firstOrNull { it.id == "items_title_v2" }?.label?.let { Regex("""(\d+) items?""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        if (c.kind != "pickup") return
        leg.customer?.let { lastCustomer[c.id] = it }
        val whose = c.id to lastCustomer[c.id]
        if (total != null) {
            if (whose.second != null) counts.remove(c.id to null)
            counts[whose] = total
            val all = counts.filterKeys { it.first == c.id }.values.sum()
            if (c.itemCount != all) save(c.copy(itemCount = all))
        }
        val found = ArrayList<Item>()
        var count = 1
        for (n in nodes) when (n.id) {
            "order_item_count" -> count = Regex("""\d+""").find(n.label)?.value?.toIntOrNull() ?: 1
            "order_item_name" -> if (n.label.isNotEmpty()) { found.add(Item(n.label, count)); count = 1 }
            "order_item_instructions" -> if (found.isNotEmpty() && n.label.isNotEmpty()) found[found.size - 1] = found.last().copy(note = n.label)
        }
        // The list scrolls, so keep the fullest view.
        if (found.isEmpty() || found.size < (savedItems[whose]?.size ?: 0) || found == savedItems[whose]) return
        savedItems[whose] = found
        sink.items(c.id, c.offerStartedMs ?: 0L, whose.second, found)
    }

    private fun messages(now: Long, nodes: List<Node>) {
        val support = nodes.any { it.id?.startsWith("chatbot") == true || it.label == "DoorDash Support" }
        for (n in nodes) {
            val who = when (n.id) { "message_other_message" -> "them"; "message_self_message" -> "me"; else -> null } ?: continue
            if (n.label.isEmpty()) continue
            val stop = current?.id ?: 0L
            if (!savedMessages.add("$stop|$support|$who|${n.label}")) continue
            sink.message(now, stop, who, support, n.label)
            val c = current
            if (c != null && support && n.label.contains("priority customer", true)) save(c.copy(priority = true))
            if (c != null && !support) save(c.copy(texts = c.texts + 1, code = c.code ?: if (who == "them") LegReader.findCode(n.label) else null))
        }
    }

    companion object {
        const val UNASSIGNED = "You've been unassigned from this order"
        const val WHY = "Let us know what happened"
        private val ORDER_FOR = Regex("^For .+ \u2022 .+")
        private const val OFFER_LIFE_MS = 3 * 3600_000L

        fun offerItems(nodes: List<Node>): List<Item> {
            val out = ArrayList<Item>()
            for (n in nodes) when (n.id) {
                "title_text_view" -> if (n.label.isNotEmpty()) out.add(Item(n.label, 1))
                // Chosen options, one per line. Some stores repeat the item's own name here.
                "description_text_view" -> if (out.isNotEmpty() && n.label.isNotEmpty() && !n.label.contains(out.last().name.trimEnd('.', '\u2026').take(30), true))
                    out[out.size - 1] = out.last().let { it.copy(note = listOfNotNull(it.note, n.label).joinToString("\n")) }
                "quantity" -> Regex("""\d+""").find(n.label)?.value?.toIntOrNull()?.let { if (out.isNotEmpty()) out[out.size - 1] = out.last().copy(count = it) }
            }
            return out
        }
    }
}

/** Turns an address into a stable ID, so repeat visits can be linked without a name. */
object Places {
    private val SHORT = mapOf("street" to "st", "road" to "rd", "avenue" to "ave", "drive" to "dr", "lane" to "ln", "court" to "ct",
        "boulevard" to "blvd", "terrace" to "ter", "circle" to "cir", "place" to "pl", "highway" to "hwy", "parkway" to "pkwy",
        "extension" to "ext", "north" to "n", "south" to "s", "east" to "e", "west" to "w")

    fun street(s: String): String = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim().split(Regex("\\s+")).joinToString(" ") { SHORT[it] ?: it }
    fun zip(city: String?): String = Regex("""\b(\d{5})(?:-\d{4})?\b""").findAll(city ?: "").lastOrNull()?.groupValues?.get(1) ?: ""
    private fun unit(u: String?) = (u ?: "").lowercase().replace(Regex("\\b(apt|apartment|unit|suite|ste)\\b"), "").filter { it.isLetterOrDigit() }

    fun customerId(secret: ByteArray, s: Stop): String? = s.street?.let { "C-" + code(secret, "${street(it)}|${zip(s.city)}|${unit(s.unit)}") }
    fun buildingId(secret: ByteArray, s: Stop): String? = s.street?.let { "B-" + code(secret, "${street(it)}|${zip(s.city)}") }

    private fun code(secret: ByteArray, text: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }
        return mac.doFinal(text.toByteArray(Charsets.UTF_8)).take(5).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }.uppercase()
    }
}
