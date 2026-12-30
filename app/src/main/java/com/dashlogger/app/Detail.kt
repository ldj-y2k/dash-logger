package com.dashlogger.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

typealias Row = Map<String, String?>

/** [value] is null when Dasher never showed it. [calculated] marks numbers worked out by this app. */
data class Field(val label: String, val value: String?, val calculated: Boolean = false)
data class Section(val title: String, val fields: List<Field>)

/** Everything saved about one offer and its deliveries. */
class Job(
    val offer: Row?, val stops: List<Row>, val people: Map<String, String>, val notes: Map<String, Row>, val items: List<Row>,
    val messages: List<Row>, val tips: List<Row>, val earning: Row?, val earlier: Row?, val nextOfferMs: Long?, val trip: Trip?,
    val visits: Map<String, Int>, val screens: Int, val taps: Int,
    /** Drop-offs checked against the map: true if at an apartment building. */
    val apartments: Map<String, Boolean> = emptyMap(),
)

/** Lays every job out the same way: same sections, same labels, same order. */
object Detail {
    const val NA = "Doesn't apply"
    const val ROUTE = "Route"

    fun build(j: Job): List<Section> {
        val o = j.offer ?: emptyMap()
        val decision = o["decision"]?.takeIf { it != "unsure" } ?: o["outcome_guess"]
        val refused = decision == "declined" || decision == "timed_out"
        val pickups = j.stops.filter { it["kind"] == "pickup" }
        val drops = j.stops.filter { it["kind"] == "dropoff" }
        val gone = j.stops.firstOrNull { it["status"] == "unassigned" }
        val lost = gone != null && j.stops.none { it["status"] == "done" }
        val out = ArrayList<Section>()

        val pay = cents(o["pay_cents"]); val paid = cents(o["final_cents"])
        val offeredMin = o["minutes"]?.toIntOrNull(); val miles = o["miles"]?.toDoubleOrNull()
        val start = ms(o["started_ms"]) ?: j.stops.mapNotNull { ms(it["id"]) }.minOrNull()
        val lastDone = drops.mapNotNull { ms(it["done_ms"]) }.maxOrNull()
        val spent = if (start != null && lastDone != null && ms(o["ended_ms"]) != null) lastDone - ms(o["ended_ms"])!! else null
        fun na(v: String?) = v ?: if (refused || lost) NA else null
        fun un(v: String?) = v ?: if (refused || gone == null) NA else null

        out += Section("Offer", listOf(
            Field("Date and time", start?.let { day(it) }),
            Field("Pay offered", pay?.let { money(it) + if (o["tips_included"] == "1") ", tips included" else "" }),
            Field("Distance", miles?.let { "$it mi" }),
            Field("Time estimate", offeredMin?.let { "$it min" }),
            Field("Stops", o["stops"]),
            Field("Items listed before accepting", o["offered_items"]),
            Field("Deliver by", o["deliver_by"]),
            Field("May pay more than shown", yes(o["may_pay_more"])),
            Field("Priority label", listOfNotNull(o["badge"], "Platinum priority".takeIf { o["platinum"] == "1" }).joinToString(", ").ifEmpty { null }),
            Field("Offered pay per mile", if (pay != null && miles != null && miles > 0) money((pay / miles).toInt()) else null, true),
            Field("Offered pay per hour", if (pay != null && offeredMin != null && offeredMin > 0) money(pay * 60 / offeredMin) else null, true),
        ))
        out += Section("Decision", listOf(
            Field("Outcome, read by the app", words(o["outcome_guess"])),
            Field("Outcome, marked by you", words(o["decision"])),
            Field("Time on screen", span(ms(o["started_ms"]), ms(o["ended_ms"])), true),
            Field("Countdown at first / at end", listOf(o["countdown_start"], o["seconds_left"]).takeIf { l -> l.any { it != null } }?.joinToString(" / ") { it?.let { s -> "$s s" } ?: "?" }),
            Field("Times \"Decline\" was opened", o["decline_prompts"]),
            Field("Effect on acceptance rate", o["decline_note"]),
            Field("Acceptance rate shown", o["acceptance_rate"]),
            Field("Paused this store", if (o["paused_store"] == "1") "Yes" else if (decision == "declined") "No" else NA),
            Field("Unassigned", ms(gone?.get("unassigned_ms"))?.let { time(it) } ?: if (refused) NA else "No"),
            Field("What went wrong", un(gone?.get("unassign_issue"))),
            Field("Reason you gave", un(gone?.get("unassign_reason"))),
            Field("Completion rate protected", un(yes(gone?.get("completion_protected")))),
            Field("Time spent before unassigning", un(span(ms(o["ended_ms"]), ms(gone?.get("unassigned_ms")))), true),
            Field("Came back from an earlier offer", j.earlier?.let { e ->
                val was = cents(e["pay_cents"])
                val gap = span(ms(e["ended_ms"]), ms(o["started_ms"]))
                listOfNotNull(was?.let { "was ${money(it)}" }, gap?.let { "came back $it after it ended" },
                    if (was != null && pay != null) "change ${if (pay >= was) "+" else "-"}${money(Math.abs(pay - was))}" else null).joinToString(", ")
            }),
        ))
        out += Section("Waiting", listOf(
            Field("Waiting since", ms(o["idle_since_ms"])?.let { time(it) }),
            Field("Waiting began", o["idle_from"]?.let { if (it.startsWith("dropoff")) "after a drop-off" else if (it.startsWith("unassigned")) "after you were unassigned" else if (it == "started_waiting") "when offers were turned on" else "after a trip ended early" }),
            Field("Wait before this offer", span(ms(o["idle_since_ms"]), ms(o["started_ms"])), true),
            Field("DoorDash's wait estimate", o["zone_wait"]),
            Field("Wait after the last drop-off", na(span(lastDone, j.nextOfferMs)), true),
        ))
        val base = cents(o["final_base_cents"]); val peak = cents(o["final_peak_cents"]); val tip = cents(o["final_tip_cents"])
        // The same tips can be seen on two screens. Earnings is the later, final word.
        val tips = j.tips.filter { it["source"] == "earnings" }.ifEmpty { j.tips }
        out += Section("Final pay", listOf(
            Field("Total", na(paid?.let { money(it) })),
            Field("Base pay", na(base?.let { money(it) })),
            Field("Peak pay", na(peak?.let { money(it) } ?: if (base != null) money(0) else null)),
            Field("Tips", na(tip?.let { money(it) })),
            Field("Tips by store", na(tips.joinToString("\n") { "${clean(it["store"])}: ${money(cents(it["cents"]) ?: 0)}" }.ifEmpty { null })),
            Field("Difference from offer", na(if (paid == null || pay == null) null else if (paid == pay) "None" else (if (paid > pay) "+" else "-") + money(Math.abs(paid - pay))), true),
            Field("Changed after first shown", na(j.earning?.let { e ->
                val a = cents(e["first_total_cents"]); val b = cents(e["total_cents"])
                if (a == null || b == null) null else if (a == b) "No" else "Yes, was ${money(a)}" })),
            Field("Accept to last drop-off", na(spent?.let { length(it) }), true),
            Field("Actual pay per hour", na(if (paid != null && spent != null && spent > 60_000) money((paid * 3_600_000.0 / spent).toInt()) else null), true),
        ))

        val split = j.trip?.split; val driven = split?.miles(Doing.DRIVING); val part = j.trip?.route?.let { it.covered < 0.9 } == true
        fun mi(v: Double) = String.format(Locale.US, "%.1f mi", v)
        fun spent(d: Doing) = split?.let { length(it.ms(d)) } ?: if (refused) NA else null
        out += Section(ROUTE, listOf(
            Field("Miles driven", driven?.let { mi(it) + if (part) ", with part of the route not recorded" else "" } ?: if (refused) NA else null, true),
            Field("Compared with the estimate", if (driven == null || miles == null || part) (if (refused) NA else null) else String.format(Locale.US, "%+.1f mi", driven - miles), true),
            Field("Pay per mile driven", na(if (paid != null && driven != null && driven > 0.1 && !part) money((paid / driven).toInt()) else null), true),
            Field("Time driving", spent(Doing.DRIVING), true),
            Field("Time on foot", spent(Doing.ON_FOOT), true),
            Field("Time waiting, in the car or a store", spent(Doing.WAITING), true),
            Field("Stopped at traffic lights", split?.takeIf { j.trip.mapped }?.lights?.let { l ->
                if (l.isEmpty()) "None" else length(l.sumOf { it.seconds } * 1000L) + (if (l.size == 1) ", 1 stop" else ", ${l.size} stops") +
                    l.groupBy { it.light }.entries.joinToString("") { (n, s) -> "\n$n: ${length(s.sumOf { it.seconds } * 1000L)}" } } ?: if (refused) NA else null, true),
            Field("Unsure", split?.let { length(it.ms(Doing.UNSURE)) + it.miles(Doing.UNSURE).let { m -> if (m >= 0.05) ", " + mi(m) else "" } } ?: if (refused) NA else null, true),
            Field("Timeline", split?.moves?.joinToString("\n") { m -> "${time(m.from)}  ${m.doing.word}, ${length(m.to - m.from)}" +
                (if (m.doing == Doing.DRIVING && m.meters >= 80) ", " + mi(m.meters / 1609.344) else "") } ?: if (refused) NA else null, true),
        ))

        // Before accepting, the offer itself names the stores.
        val named = o["store"]?.split(" + ") ?: emptyList()
        val at = o["store_address"]?.split(" + ") ?: emptyList()
        val shown = pickups.ifEmpty { named.mapIndexed { i, n -> mapOf("store" to n, "street" to at.getOrNull(i)?.substringBefore(","), "city" to at.getOrNull(i)?.substringAfter(", ", "")) } }
            .ifEmpty { listOf(emptyMap()) }
        shown.forEachIndexed { i, s ->
            val list = if (pickups.isEmpty()) (if (i == 0) j.items else emptyList()) else j.items.filter { it["stop_id"] == s["id"] }
            val none = if (refused && s["id"] == null) NA else null
            val due = dueMs(s["due"], ms(s["arrived_ms"]) ?: ms(s["id"])); val done = ms(s["done_ms"])
            out += Section(if (shown.size > 1) "Pickup ${i + 1} of ${shown.size}" else "Pickup", listOf(
                Field("Store", clean(s["store"])),
                Field("Address", s["street"]),
                Field("Town", town(s["city"])),
                Field("Store directions", s["id"]?.let { j.notes[it]?.get("instructions") }?.replace(" | ", "\n") ?: none),
                Field("Store warning", s["store_alert"] ?: none),
                Field("Order for", s["id"]?.let { p -> j.people[p] ?: drops.filter { it["pickup_id"] == p }.mapNotNull { j.people[it["id"]] }.joinToString(", ").ifEmpty { null } } ?: none),
                Field("DoorDash's note about the customer", s["customer_hint"] ?: none),
                Field("Priority customer", s["id"]?.let { yes(s["priority"]) } ?: none),
                Field("Pick up by", s["due"] ?: none),
                Field("Arrived", ms(s["arrived_ms"])?.let { time(it) + if (s["arrived_by"] == "tap") "" else " (estimated)" } ?: none),
                Field("Left with order", done?.let { time(it) } ?: none),
                Field("Time at store", span(ms(s["arrived_ms"]), done ?: ms(s["unassigned_ms"])) ?: none, true),
                Field("Compared with pickup time", (if (due != null && done != null) late(done - due) else null) ?: none, true),
                Field("Number of items", s["item_count"] ?: none),
                Field("Items", list.joinToString("\n") { (if (list.distinctBy { r -> r["part"] }.size > 1) "Order ${(it["part"]?.toIntOrNull() ?: 0) + 1}: " else "") + "${it["count"]} x ${it["name"]}" }.ifEmpty { null } ?: none),
                Field("Customer requests", list.filter { it["request"] != null }.joinToString("\n") { "${it["name"]}: ${it["request"]}" }.ifEmpty { null } ?: none),
                Field("Menu choices", list.mapNotNull { r -> choices(r)?.let { "${r["name"]}: $it" } }.joinToString("\n").ifEmpty { null } ?: none),
                Field("Status", words(s["status"]) ?: none),
            ))
        }

        // Pins tapped on the map, leaving out addresses already listed.
        val listed = (shown + drops).mapNotNull { it["street"]?.let { s -> Places.street(s) } }.toSet()
        val pins = o["pins"]?.split(" + ")?.filter { it.isNotBlank() && Places.street(it.substringBefore(",")) !in listed } ?: emptyList()
        val ends = drops.ifEmpty { pins.map { mapOf("street" to "$it (from the map)") } }.ifEmpty { listOf(emptyMap()) }
        ends.forEachIndexed { i, s ->
            val id = s["id"]; val none = if ((refused || lost) && id == null) NA else null
            val chat = j.messages.filter { it["stop_id"] == id && id != null && it["support"] != "1" }
            val due = dueMs(s["due"], ms(s["arrived_ms"]) ?: ms(id)); val done = ms(s["done_ms"])
            val from = pickups.firstOrNull { it["id"] == s["pickup_id"] && s["pickup_id"] != null }
            out += Section(if (ends.size > 1) "Drop-off ${i + 1} of ${ends.size}" else "Drop-off", listOf(
                Field("Customer ID", s["customer_id"] ?: none),
                Field("Customer name", id?.let { j.people[it] } ?: none),
                Field("Visits logged", s["customer_id"]?.let { j.visits[it]?.toString() } ?: none),
                Field("Address", s["street"]),
                Field("Apartment", s["unit"] ?: none),
                Field("Building", s["building"] ?: none),
                Field("Apartment building on the map", id?.let { j.apartments[it] }?.let { if (it) "Yes" else "No" } ?: none, true),
                Field("Town", town(s["city"]) ?: none),
                Field("Order from", clean(from?.get("store")) ?: none),
                Field("How to hand off", s["handoff"] ?: none),
                Field("Instructions", id?.let { j.notes[it]?.get("instructions") }?.trim()?.replace(" | ", "\n") ?: none),
                Field("Gate or door code", id?.let { j.notes[it]?.get("code") } ?: none),
                Field("Deliver by", s["due"] ?: none),
                Field("Arrived", ms(s["arrived_ms"])?.let { time(it) + " (estimated)" } ?: none),
                Field("Finished", done?.let { time(it) } ?: none),
                Field("Time at drop-off", span(ms(s["arrived_ms"]), done) ?: none, true),
                Field("Compared with deadline", (if (due != null && done != null) late(done - due) else null) ?: none, true),
                Field("Calls / messages", if (id != null) "${s["calls"] ?: 0} / ${chat.size}" else none),
                Field("Messages", chat.joinToString("\n") { "${if (it["who"] == "me") "You" else "Customer"}, ${time(ms(it["at_ms"])!!)}: ${it["text"]}" }.ifEmpty { null } ?: none),
                Field("Difficulty, marked by you", words(s["difficulty"]) ?: none),
                Field("Status", words(s["status"]) ?: none),
            ))
        }
        val support = j.messages.filter { it["support"] == "1" }
        out += Section("DoorDash support", listOf(Field("Messages", na(support.joinToString("\n") {
            "${if (it["who"] == "me") "You" else "Support"}, ${time(ms(it["at_ms"])!!)}: ${it["text"]}" }.ifEmpty { null }))))
        out += Section("Record keeping", listOf(
            Field("Offer record number", o["started_ms"]),
            Field("DoorDash's offer ID", o["dd_offer_id"]),
            Field("How the offer left the screen", words(o["end_reason"])),
            Field("Other map pins tapped", if (drops.isEmpty()) null else pins.joinToString("\n").ifEmpty { null }),
            Field("Saved screens / taps", "${j.screens} / ${j.taps}"),
        ))
        return out
    }

    /** Text seen on Dasher during a job that no field above uses, with repeats merged. */
    fun unused(seen: List<Node>, sections: List<Section>): List<Field> {
        val used = sections.flatMap { it.fields }.mapNotNull { it.value }.filter { it != NA }.flatMap { it.split("\n") }
            .flatMap { listOf(it, it.substringAfter(": "), it.substringBefore(", ")) }.map { plain(it) }.filter { it.length > 3 }.distinct().sortedByDescending { it.length }
        class Group(val id: String?, var last: String) { val versions = HashSet<String>() }
        val groups = LinkedHashMap<String, Group>()
        for (n in seen) {
            val s = n.label.replace("\n", " / ")
            if (s.length < 3 || s.none { it.isLetter() } || s in CONTROLS || SUMMARY.containsMatchIn(s)) continue
            if (n.id != null && NOISE.containsMatchIn(n.id)) continue
            val p = plain(s)
            if (p.isEmpty() || used.any { it.contains(p) }) continue
            // Skip text that is a fact shown above with a few words around it, such as "Heading to ..."
            var left = p
            for (u in used) left = left.replace(u, "")
            left = left.replace("unitedstates", "").replace("usa", "").replace(Regex("^\\d{4}$"), "")
            left = left.replace("mintocomplete", "")
            if (left != p && (left.length <= 12 || (p.length > 60 && left.length < p.length / 3))) continue
            val g = groups.getOrPut(p.replace(Regex("\\d+"), "#")) { Group(n.id, s) }
            g.last = s; g.versions.add(s)
        }
        return groups.values.groupBy { it.id ?: "No internal name" }.map { (id, list) ->
            Field(id, list.joinToString("\n") { it.last + if (it.versions.size > 1) "  [${it.versions.size} versions]" else "" })
        }.sortedBy { it.label == "No internal name" }
    }

    private val SUMMARY = Regex("""^\d+ stops? \(|^(Pick up|Deliver) by |^by \d{1,2}:\d{2}""")
    private val NOISE = Regex("maneuver|roadName|speed|stepDistance|bottom_sheet_(eta|remaining)|button_title|^title_text_view$|order_item|toggle_button", RegexOption.IGNORE_CASE)
    private val CONTROLS = setOf("Close", "Close sheet", "Drag handle", "Navigate up", "Side Menu", "Open Settings", "Settings", "Safety", "Help", "Exit",
        "Directions", "Expand", "Collapse", "chevron/right", "merchant/line", "home/line", "Current dash", "Current task", "Loading", "Loading\u2026", "Done",
        "Continue", "Confirm", "Accept", "Decline", "Chat", "Call", "Message", "Copy address", "Item list", "This dash", "Got it", "Go back", "incl. tips", "Zone offer wait",
        "Customer dropoff", "Decline offer", "View offer details", "Finding offers", "Dash Preferences", "Expand Button", "Safety tools", "This offer", "Other", "Earnings", "Info")

    /** Same text whether it says "Street" or "St", and whatever the punctuation. */
    private fun plain(s: String) = Places.street(s).replace(" ", "")
    private fun choices(r: Row): String? {
        val note = r["note"] ?: return null
        val rest = r["request"]?.let { q -> note.lines().dropWhile { l -> l.isBlank() || q.contains(l.trim()) } } ?: note.lines()
        return rest.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ").ifEmpty { null }
    }
    private fun cents(s: String?) = s?.toIntOrNull()
    private fun ms(s: String?) = s?.toLongOrNull()
    private fun yes(s: String?) = when (s) { "1" -> "Yes"; "0" -> "No"; else -> null }
    private fun money(c: Int) = String.format(Locale.US, "$%.2f", c / 100.0)
    private fun clean(s: String?) = s?.trim()?.ifEmpty { null }
    private fun town(s: String?): String? = s?.replace(", United States", "")?.replace(", USA", "")?.replace(Regex("-\\d{4}$"), "")
        ?.replace(Regex("^([^,]+) ([A-Z]{2} \\d{5})$"), "$1, $2")?.replace(Regex(", (\\d{5}) ([A-Z]{2})$"), ", $2 $1")?.ifBlank { null }
    private fun day(ms: Long) = SimpleDateFormat("EEE MMM d, yyyy, h:mm:ss a", Locale.US).format(Date(ms))
    private fun time(ms: Long) = SimpleDateFormat("h:mm:ss a", Locale.US).format(Date(ms))
    private fun length(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "${s / 3600} h ${s / 60 % 60} min" else if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s" }
    private fun span(a: Long?, b: Long?) = if (a == null || b == null || b < a) null else length(b - a)
    private fun late(d: Long) = if (Math.abs(d) < 60_000) "on time" else length(Math.abs(d)) + if (d > 0) " after" else " before"
    private fun words(s: String?): String? = when (s) {
        null -> null; "likely_accepted" -> "Accepted (likely)"; "timed_out" -> "Timed out"; "unclear", "unsure" -> "Not sure"
        "screen_changed" -> "Another screen replaced it"; "dasher_not_visible" -> "Dasher left the screen"; "replaced" -> "Another offer replaced it"
        else -> s.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** "12:23 PM" on the same day as [near]. */
    private fun dueMs(due: String?, near: Long?): Long? {
        if (due == null || near == null) return null
        return try {
            val date = SimpleDateFormat("yyyy-MM-dd ", Locale.US).format(Date(near))
            var t = SimpleDateFormat("yyyy-MM-dd h:mm a", Locale.US).parse(date + due)!!.time
            if (t - near > 12 * 3_600_000L) t -= 86_400_000L
            if (near - t > 12 * 3_600_000L) t += 86_400_000L
            t
        } catch (e: java.text.ParseException) { null }
    }
}
