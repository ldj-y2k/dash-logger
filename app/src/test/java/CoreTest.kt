import com.dashlogger.app.*

/** Plain checks that run without Android. All data is made up. */
private var checks = 0
private fun check(name: String, ok: Boolean) { checks++; if (!ok) throw AssertionError("FAILED: $name") }

private fun offer(id: String?, pay: String, mi: String, store: String?, clock: Int = 40) = listOfNotNull(
    Node("assignment_id_text", id), Node("text_field", pay), Node("text_field", "$mi mi"),
    store?.let { Node("display_name", it) }, Node("display_name", "Customer dropoff"),
    Node(null, "Deliver by 7:45 PM"), Node("timer", "$clock"), Node(null, "Decline", clickable = true),
)
private val waiting = listOf(Node("looking", "Looking for offers"))
private val pickup = listOf(Node(null, "Pickup from"), Node("restaurant_name", "Test Diner"))

private class Memory : Sink {
    class O(var last: Long, var end: Long?, var why: String?, var offer: Offer)
    val offers = LinkedHashMap<Long, O>()
    val screens = ArrayList<Triple<Long, Long, String>>()
    val clicks = ArrayList<Pair<Long, String>>()
    val stops = LinkedHashMap<Long, Stop>()
    val pay = HashMap<Long, FinalPay>()
    val items = HashMap<Long, List<Item>>()
    val messages = ArrayList<String>()
    val earned = LinkedHashMap<Int, Earned>()
    override fun earned(atMs: Long, page: DashPage, index: Int, row: Earned) { earned[index] = row }
    override fun stop(stop: Stop) { stops[stop.id] = stop }
    override fun finalPay(offerStartedMs: Long, pay: FinalPay) { this.pay[offerStartedMs] = pay }
    override fun items(key: Long, offerStartedMs: Long, customer: String?, items: List<Item>) { this.items[key] = items }
    override fun message(atMs: Long, stopId: Long, who: String, support: Boolean, text: String) { messages.add("$who:$text") }
    override fun offer(startedMs: Long, lastSeenMs: Long, endedMs: Long?, endReason: String?, offer: Offer) {
        offers[startedMs] = O(lastSeenMs, endedMs, endReason, offer)
    }
    override fun screen(atMs: Long, offerStartedMs: Long, kind: String, nodes: List<Node>) { screens.add(Triple(atMs, offerStartedMs, kind)) }
    override fun click(atMs: Long, offerStartedMs: Long, node: Node) { clicks.add(offerStartedMs to node.label) }
}

fun main() {
    val p = OfferReader.read(offer("A1", "$1,012.50+", "6.4", "Test Diner"))!!
    check("pay with comma", p.payCents == 101250)
    check("miles", p.miles == 6.4); check("store", p.store == "Test Diner"); check("stores", p.stores == 1)
    check("deliver by", p.deliverBy == "7:45 PM"); check("offer id", p.ddOfferId == "A1")
    check("whole dollars", OfferReader.cents("$7") == 700)
    check("not an offer", OfferReader.read(waiting) == null && OfferReader.read(pickup) == null)
    val renamed = listOf(Node("x", "$8.25"), Node("y", "3 mi"), Node("z", "Decline"))
    check("fallback", OfferReader.read(renamed)?.let { it.foundBy == "text" && it.payCents == 825 && it.miles == 3.0 } == true)
    check("minutes are not miles", OfferReader.read(offer(null, "$5", "2", null).map { if (it.label == "2 mi") Node("text_field", "12 min") else it })!!.miles == null)

    // Normal offer with a ticking countdown, then waiting screen.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, waiting)
        for (i in 0..5) t.frame(2000 + i * 1000L, offer("A1", "$9.50", "4", "Test Diner", 40 - i))
        t.click(7100, Node("btn", "Decline"))
        t.frame(7500, waiting); t.frame(8500, waiting)
        check("one offer", m.offers.size == 1)
        val o = m.offers[2000]!!
        check("times", o.last == 7000L && o.end == 7500L && o.why == "screen_changed")
        check("screens kept: " + m.screens, m.screens.map { it.third } == listOf("before", "offer", "offer_last", "after"))
        check("click linked", m.clicks == listOf(2000L to "Decline"))
        check("busy then idle", t.busy(8500) && !t.busy(7000 + Tracker.AFTER_MS + 1))
        t.frame(200_000, pickup)
        check("nothing saved after window", m.screens.size == 4)
        t.click(200_100, Node("btn", "Other")); check("late click ignored", m.clicks.size == 1)
    }
    // Same details twice with a gap: two offers. This is the case a time-window rule would merge.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, offer(null, "$6", "2", "Cafe")); t.frame(2000, waiting)
        t.frame(30_000, offer(null, "$6", "2", "Cafe")); check("repeat offers kept apart", m.offers.size == 2)
    }
    // Flicker: same offer.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, offer("A", "$6", "2", "Cafe")); t.frame(1500, listOf(Node("loading", null))); t.frame(2500, offer("A", "$6", "2", "Cafe"))
        check("flicker", m.offers.size == 1 && m.offers[1000]!!.end == null)
    }
    // Replaced directly by another offer.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, offer("A", "$6", "2", "Cafe")); t.frame(2000, offer("B", "$6", "2", "Cafe"))
        check("new id is new offer", m.offers.size == 2 && m.offers[1000]!!.why == "replaced")
    }
    // Fields that appear late are filled in, not treated as a new offer.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, offer(null, "…", "2", null)); t.frame(1300, offer(null, "$6", "2", "Cafe")); t.frame(1600, offer(null, "$6", "2", null))
        check("late fields", m.offers.size == 1 && m.offers[1000]!!.offer.let { it.payCents == 600 && it.store == "Cafe" })
    }
    // Leaving the Dasher app.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, offer("A", "$6", "2", "Cafe")); t.frame(2000, emptyList()); check("grace", m.offers[1000]!!.end == null)
        t.frame(5000, emptyList()); check("hidden", m.offers[1000]!!.why == "dasher_not_visible")
    }
    for (s in listOf("ID required", "Must verify ID at dropoff", "Verify age 21+", "Check customer's driver's license", "Scan the front of the ID")) {
        check("offer saying '$s' is kept", !Format.isIdCheck(offer("A", "$6", "2", "Cafe") + Node(null, s)))
        check("other screen saying '$s' is kept", !Format.isIdCheck(pickup + Node(null, s)))
    }
    check("offer kept even with an ID view", !Format.isIdCheck(offer("A", "$6", "2", "Cafe") + Node("scan_hint_text", "x")))
    val idScreen = listOf(Node("verify_id_title", "Jane Doe"), Node("scan_hint_text", "Scan"))
    check("real id screen", Format.isIdCheck(idScreen))
    check("words dropped, layout kept", Format.json(Format.withoutText(idScreen)).let { !it.contains("Jane") && it.contains("verify_id_title") })
    // Save-every-screen switch.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, waiting); check("off by default", m.screens.isEmpty())
        t.everything = true
        t.frame(2000, waiting); t.frame(3000, waiting); t.frame(4000, pickup); t.click(4100, Node("b", "Arrived"))
        check("every screen once", m.screens == listOf(Triple(2000L, 0L, "other"), Triple(4000L, 0L, "other")))
        check("tap without offer", m.clicks == listOf(0L to "Arrived"))
        t.frame(5000, offer("A", "$6", "2", "Cafe")); t.frame(6000, waiting); t.frame(7000, waiting)
        check("around offer: " + m.screens, m.screens.drop(2).map { it.third } == listOf("before", "offer", "after"))
        t.frame(5000 + Tracker.AFTER_MS + 1, waiting); check("no duplicate after window", m.screens.size == 5)
        t.frame(5000 + Tracker.AFTER_MS + 2, pickup); check("resumes", m.screens.last().third == "other")
    }
    fun ring(at: Int, sel: Boolean) = listOf(Node("ring", null, extra = mapOf("range" to "$at of 0 to 40", "box" to "0,$at,9,9") + if (sel) mapOf("selected" to "true") else emptyMap()))
    check("progress is not a new screen", Tracker.shape(ring(40, false)) == Tracker.shape(ring(12, false)))
    check("selection is a new screen", Tracker.shape(ring(40, false)) != Tracker.shape(ring(40, true)))
    check("extras exported", Format.json(ring(12, true)).contains("\"range\":\"12 of 0 to 40\""))
    check("id check drops worded extras", Format.withoutText(listOf(Node("verify_id_x", "a", extra = mapOf("state" to "Jane", "box" to "1")))).single().extra == mapOf("box" to "1"))
    Presence().let { p ->
        check("appears", p.see(1000, true) == ("dasher_visible" to 1000L)); check("steady", p.see(2000, true) == null)
        check("blink", p.see(3000, false) == null && p.see(3500, true) == null)
        check("gone", p.see(4000, false) == null && p.see(8000, false) == ("dasher_gone" to 4000L) && !p.showing)
    }
    // Current Dasher layout: no internal names, a map with peak pay labels, and a decline pop-up. Made-up details.
    fun n(s: String, box: String = "0,0,9,50") = Node(null, s, extra = mapOf("box" to box))
    fun now(clock: Int?, map: Boolean = true, stop: String = "2 stops (5.2 mi) • 18 min") =
        (if (map) listOf(n("Very busy"), n("+$1")) else emptyList()) + listOf(n("Decline"), n("$9.75", "0,0,9,120"), n("incl. tips"),
            n(stop), n("Test Diner"), n("12 Main St, Sampleton, 04000 ME"), n("Customer dropoff"), n("Accept")) +
            listOfNotNull(clock?.let { n("0:" + it.toString().padStart(2, '0')) })
    fun ask(clock: Int) = listOf(n("Are you sure you want to decline this offer?"), n("Does not lower acceptance rate"), n("47%"), n("Decline offer"), n("0:$clock"), n("View offer details"))
    val blank = listOf(Node("content", null)); val finding = listOf(n("Finding offers.."), n("+$1"))
    OfferReader.read(now(40))!!.let { check("new layout: $it", it.payCents == 975 && it.miles == 5.2 && it.minutes == 18 && it.stops == 2 &&
        it.store == "Test Diner" && it.stores == 1 && it.storeAddress!!.startsWith("12 Main") && it.tipsIncluded && it.foundBy == "layout") }
    check("hours", OfferReader.read(now(40, stop = "3 stops (30 mi) • 1 hr 5 min"))!!.minutes == 65)
    check("waiting is not an offer", OfferReader.read(finding) == null)
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(40)); t.frame(2000, blank); t.frame(2400, ask(38)); t.frame(4000, blank); t.frame(4400, now(36))
        t.frame(6000, blank); t.frame(6400, ask(34)); t.frame(8000, blank); t.frame(9000, finding)
        val o = m.offers.values.single()
        check("decline: " + o.offer, o.offer.outcomeGuess == "declined" && o.offer.declinePrompts == 2 && o.end == 8000L && o.offer.secondsLeft == 33 && o.offer.acceptanceRate == "47%" && o.offer.countdownStart == 40)
    }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(2)); t.frame(3000, blank); t.frame(4000, finding)
        check("timeout", m.offers.values.single().offer.outcomeGuess == "timed_out")
    }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, ask(5)); t.frame(2000, now(4)); t.frame(3000, ask(3)); t.frame(7000, finding)
        check("timeout on pop-up", m.offers.values.single().offer.outcomeGuess == "timed_out")
    }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(40)); t.frame(3000, pickup); check("wait before guessing", m.offers.values.single().offer.outcomeGuess == null)
        t.frame(14_000, pickup); check("accept", m.offers.values.single().offer.outcomeGuess == "likely_accepted")
    }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(40)); t.frame(3000, finding); t.frame(30_000, finding)
        check("vanished", m.offers.values.single().offer.outcomeGuess == "unclear")
    }
    check("dots are not a new screen", Tracker.shape(listOf(Node(null, "Finding offers.\u200c.\u200c"))) == Tracker.shape(listOf(Node(null, "Finding offers"))))
    val idText = listOf(Node(null, "Scan the front of the ID"), Node(null, "DOB 01/02/1990"), Node(null, "S1234567"), Node(null, "Continue"))
    check("possible id screen", Format.mayShowId(idText) && Format.hideNumbers(idText).map { it.label } == listOf("Scan the front of the ID", "DOB [hidden]", "[hidden]", "Continue"))
    for (s in listOf("Scan the ID at dropoff", "Photo of ID required", "Check date of birth"))
        check("offer untouched: $s", !Format.mayShowId(now(40) + n(s)) && !Format.isIdCheck(now(40) + n(s)))
    check("ordinary delivery untouched", !Format.mayShowId(listOf(n("Take a photo"), n("12 Main St, Sampleton, ME 04000"), n("Verify ID at the door"))))
    // Stacked offer: every store is named as soon as it is on screen.
    val stack = listOf(n("Decline"), n("$16.00", "0,0,9,120"), n("4 stops (9 mi) • 37 min"), n("Test Diner"), n("12 Main St, Sampleton, 04000 ME"),
        n("Sample Noodles"), n("9 Main St, Sampleton, 04000 ME"), n("Multiple dropoffs (2 stops)"), n("Accept"), n("0:46"))
    OfferReader.read(stack)!!.let { check("stack: $it", it.store == "Test Diner + Sample Noodles" && it.stores == 2 && it.storeAddress!!.contains(" + 9 Main")) }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, stack.filterNot { it.label.contains("Noodles") || it.label.startsWith("9 Main") }); t.frame(1500, stack)
        t.frame(2000, stack.filterNot { it.label.contains("Main St") })
        check("late second store", m.offers.values.single().offer.let { it.store == "Test Diner + Sample Noodles" && it.stores == 2 })
    }
    // A whole delivery, from offer to final pay. Every detail is made up.
    fun i(id: String, s: String) = Node(id, s)
    val atStore = listOf(n("Pick up by 5:10 PM"), i("user_name_label", "Pickup from"), i("user_name", "Test Diner (Main St)"), i("address_line_1", "12 Main Street"),
        i("address_line_2", "Sampleton, ME 04000, USA"), i("user_name_label", "Delivery for"), i("user_name", "Pat Q"))
    val inStore = listOf(n("Pick up by 5:10 PM"), n("Arrived on time"), i("customer_name", "Pat Q"), i("items_title_v2", "2 items"),
        i("order_item_count", "2 \u00d7"), i("order_item_name", "Soup"), i("order_item_instructions", "no onions"), i("textView_prism_button_title", "Start pickup"))
    val card = listOf(n("Deliver to Pat Q"), n("by 5:30 PM"), n("Call"), n("Message"), n("7 Sample Rd"), n("Sampleton, ME 04000"), n("Apt/Suite"), n("4B"),
        n("Leave it at the door"), n("\"Gate code is #4321, side stairs\""), n("Directions"))
    val steps = listOf(n("Leave it at the door"), n("Gate code is #4321, side stairs"), n("Apt/Suite 4B"), i("step_title", "Take photo of drop-off location"))
    val done = listOf(n("This dash so far"), n("This offer"), n("Collapse"), n("$9.75"), n("Base pay"), n("$2.25"), n("Peak pay"), n("$1.00"), n("Customer tips"), n("Test Diner (Main St)"), n("$6.50"), n("Continue dashing"))
    Memory().let { m -> val t = Tracker(m)
        t.frame(1_000, finding); t.frame(60_000, now(40)); t.frame(70_000, blank); t.frame(71_000, atStore)
        check("accept confirmed", m.offers.values.single().offer.let { it.outcomeGuess == "accepted" && it.idleSince == 1_000L })
        t.click(300_000, n("Arrived at store")); t.frame(301_000, inStore); t.click(500_000, n("Start pickup")); t.click(520_000, n("Confirm pickup"))
        t.frame(521_000, card); t.frame(900_000, card + n("Arriving soon")); t.frame(920_000, steps); t.frame(960_000, done); t.frame(961_000, finding)
        val (a, b) = m.stops.values.toList()
        check("pickup: $a", a.kind == "pickup" && a.arrivedMs == 300_000L && a.arrivedBy == "tap" && a.doneMs == 520_000L && a.status == "done" && a.itemCount == 2 && a.offerStartedMs == 60_000L)
        check("dropoff: $b", b.kind == "dropoff" && b.street == "7 Sample Rd" && b.unit == "4B" && b.arrivedMs == 900_000L && b.doneMs == 960_000L && b.code == "#4321" &&
            b.pickupId == a.id && b.offerStartedMs == 60_000L && b.instructions == "Gate code is #4321, side stairs")
        check("items", m.items[a.id] == listOf(Item("Soup", 2, "no onions")))
        check("final pay", m.pay[60_000L] == FinalPay(975, 225, 100, listOf(Tip("Test Diner (Main St)", 650))))
        t.frame(1_500_000, now(40)); check("wait since drop-off", m.offers[1_500_000L]!!.offer.let { it.idleSince == 960_000L && it.idleFrom!!.startsWith("dropoff") })
    }
    // Declined, then offered again as part of a stack.
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(40, stop = "2 stops (9 mi) \u2022 30 min")); t.frame(2000, ask(38)); t.frame(3000, blank); t.frame(4000, finding)
        t.frame(80_000, stack); t.frame(82_000, blank); t.frame(83_000, finding)
        check("came back", m.offers[80_000L]!!.offer.let { it.returnedFrom == 1000L && it.returnedWhy == "same_store_and_miles" })
    }
    // Opening the item list for longer than a moment is still one offer.
    Memory().let { m -> val t = Tracker(m)
        fun list(name: String) = listOf(i("title_text_view", name), i("quantity", "2 x"), n("Item list"))
        t.frame(1000, now(40)); t.frame(2000, blank); t.frame(3000, list("Soup")); t.frame(12_000, list("Pie")); t.frame(20_000, now(21))
        check("item list", m.offers.size == 1 && m.items[1000L] == listOf(Item("Soup", 2), Item("Pie", 2)))
    }
    // Two different customers at one store, with the store's own pin tapped both times.
    Memory().let { m -> val t = Tracker(m)
        fun o(miles: String, pin: String) = listOf(n(pin), n("12 Main St")) + now(40, stop = "2 stops ($miles mi) \u2022 18 min")
        t.frame(1000, o("5.2", "3 Oak St")); t.frame(2000, ask(38)); t.frame(3000, blank); t.frame(4000, finding)
        t.frame(60_000, o("2.0", "9 Elm St")); t.frame(61_000, ask(38)); t.frame(62_000, blank); t.frame(63_000, finding)
        check("store pin is not a match", m.offers[60_000L]!!.offer.returnedFrom == null)
        t.frame(150_000, o("2.9", "9 Elm Street")); t.frame(151_000, blank); t.frame(152_000, finding)
        check("customer pin is", m.offers[150_000L]!!.offer.let { it.returnedFrom == 60_000L && it.returnedWhy == "same_address" })
    }
    check("menu choices are not requests", Item("a", 1, "Bread: Rye\nToasted").request == null && Item("a", 1, "extra pickles please\n\nBread: Rye").request == "extra pickles please" && Item("a", 1, "no onions").request == "no onions")
    LegReader.read(atStore + listOf(i("instructions_title", "Parking instructions"), i("instructions_line_2_expanded", "Use the side lot.")))!!.let {
        check("store directions", it.instructions == listOf("Parking instructions: Use the side lot.") && it.customer == "Pat Q") }
    // A dash's page in Earnings, opened piece by piece and scrolled.
    Memory().let { m -> val e = Earnings(m); fun f(s: String) = s.split("|").map { n(it) }
        val head = "$30.00|Expand|Earn per offer|Start Time|4:00 PM|End Time|6:00 PM|Offers|2|2 DoorDash Offers|"
        e.frame(1, f(head + "Test Diner (Main St)|Expand|$10.00|Test Diner (Main St), Cafe, Inc.|Expand|$20.00|Jan 2, 2030"))
        e.frame(2, f(head + "Test Diner (Main St)|Expand|$10.00|Test Diner (Main St), Cafe, Inc.|Collapse|$20.00|DoorDash pay|Collapse|$5.00|Base pay|$3.00|Peak pay|$2.00|Customer tips|Expand|$15.00|Jan 2, 2030"))
        e.frame(3, f("Test Diner (Main St), Cafe, Inc.|Collapse|$20.00|Customer tips|Collapse|$15.00|Test Diner (Main St)|$9.00|Cafe, Inc.|$6.00|Jan 2, 2030"))
        check("earnings: ${m.earned}", m.earned == mapOf(0 to Earned("Test Diner (Main St)", 1000),
            1 to Earned("Test Diner (Main St), Cafe, Inc.", 2000, 500, 300, 200, 1500, listOf(Tip("Test Diner (Main St)", 900), Tip("Cafe, Inc.", 600)))))
    }
    val run = "Cafe|Collapse|$20.00|Customer tips|Collapse|$15.00|Cafe|$9.00|Deli|$6.00|Next Store|$8.25|Jan 2, 2030".split("|")
    check("next offer is not a tip", Earnings.parse(run).first().tips == listOf(Tip("Cafe", 900), Tip("Deli", 600)))
    check("partly hidden tips are ignored", Earnings.exact(listOf(Tip("Cafe", 900)), 1500).isEmpty())
    // Every detail page has the same layout, whatever is known.
    fun job(o: Row?, st: List<Row> = emptyList()) = Job(o, st, emptyMap(), emptyMap(), emptyList(), emptyList(), emptyList(), null, null, null, emptyMap(), 0, 0)
    fun layout(x: List<Section>) = x.map { it.title.substringBefore(" ") to it.fields.map { f -> f.label } }.distinct()
    val full = Detail.build(job(mapOf("started_ms" to "1000", "ended_ms" to "9000", "pay_cents" to "1000", "miles" to "4.0", "minutes" to "20", "store" to "Cafe + Deli", "store_address" to "1 A St, Sampleton, 04000 ME + 2 B St, Sampleton, 04000 ME", "outcome_guess" to "declined")))
    check("same layout", layout(full) == layout(Detail.build(job(null, listOf(mapOf("id" to "5", "kind" to "dropoff"))))) && layout(full) == layout(Detail.build(job(mapOf("started_ms" to "1")))))
    check("detail values", full[0].fields.let { f -> f.any { it.value == "$2.50" } && f.any { it.value == "$30.00" } } && full.count { it.title.startsWith("Pickup") } == 2 && full.any { s -> s.fields.any { it.value == "Sampleton, ME 04000" } })
    val rest = Detail.unused(listOf(Node("task", "Heading to Cafe"), Node("addr", "1 A Street, Sampleton, ME 04000, USA"), Node("tip", "Bring a bag 1"), Node("tip", "Bring a bag 2"), Node(null, "Close")), full)
    check("unused text: $rest", rest == listOf(Field("tip", "Bring a bag 2  [2 versions]")))
    // Customer IDs.
    val key = ByteArray(32) { 3 }
    fun cid(s: String, u: String?, z: String = "Sampleton, ME 04000") = Places.customerId(key, Stop(1, kind = "dropoff", street = s, unit = u, city = z))
    check("same place, written differently", cid("7 Sample Road", "Apt 4B") == cid("7 Sample Rd.", "4b", "Sampleton ME 04000-1234, United States"))
    check("different apartment, house or town", setOf(cid("7 Sample Rd", "4B"), cid("7 Sample Rd", "5"), cid("9 Sample Rd", "4B"), cid("7 Sample Rd", "4B", "Other, ME 04001")).size == 4)
    check("codes", LegReader.findCode("gate code 1234#") == "1234#" && LegReader.findCode("Call 555 when here") == null && LegReader.findCode("code: *0912") == "*0912")
    check("csv", Format.csv(listOf("a,b", "q\"x", null, 5)) == "\"a,b\",\"q\"\"x\",,5")
    java.io.File(System.getProperty("out")).writeText(Format.json(listOf(Node("a", "x\"\\\n\t😀é", "d", "Button", 2, true, false))))
    java.io.File(System.getProperty("out") + ".sql").writeText((Schema.CREATE + Schema.V2 + Schema.V3 + Schema.V5 + Schema.V6 + Schema.V7 + Schema.V8).joinToString(";\n", postfix = ";\n") +
        listOf(Schema.OFFERS, Schema.EARNINGS, Schema.TIPS, Schema.STOPS, Schema.ITEMS, Schema.MESSAGES, Schema.CUSTOMERS, Schema.DROPS.replace("?", "5"), Schema.NOTICES, Schema.HEALTH, Schema.CLICKS, Schema.RECENT.replace("?", "5"), Schema.SCREEN.replace("?", "1")).joinToString(";\n", postfix = ";\n"))
    println("$checks checks passed")
}
