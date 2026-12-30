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
    val itemsFor = HashMap<String?, List<Item>>()
    val signals = LinkedHashMap<Pair<String, Long>, Signal>()
    var past: List<List<PastOffer>> = emptyList()
    override fun signal(signal: Signal) { signals[signal.kind to signal.from] = signal }
    override fun history(viewedMs: Long, tab: String, parts: List<List<PastOffer>>) { past = parts }
    val messages = ArrayList<String>()
    val earned = LinkedHashMap<Int, Earned>()
    override fun earned(atMs: Long, page: DashPage, index: Int, row: Earned) { earned[index] = row }
    override fun stop(stop: Stop) { stops[stop.id] = stop }
    override fun finalPay(offerStartedMs: Long, pay: FinalPay) { this.pay[offerStartedMs] = pay }
    override fun items(key: Long, offerStartedMs: Long, customer: String?, items: List<Item>) { this.items[key] = items; itemsFor[customer] = items }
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
    // Dropping an order through Help.
    fun radio(on: Boolean) = Node(null, null, cls = "RadioButton", extra = mapOf("checked" to "$on"))
    val help = listOf(n("Let us know what happened"), radio(false), n("Line is too long"), radio(true), n("Other reason"), n("Order not found in system"), n("For Pat Q. \u2022 Test Diner"))
    val dropped = help + n("You've been unassigned from this order") + n("Got it")
    Memory().let { m -> val t = Tracker(m)
        t.frame(1_000, finding); t.frame(60_000, now(40)); t.frame(70_000, blank); t.frame(71_000, atStore); t.click(300_000, n("Arrived at store"))
        t.frame(400_000, listOf(radio(true), n("Unassign with no pay"), n("Worry-free unassign"))); t.frame(401_000, help); t.frame(402_000, dropped); t.frame(403_000, atStore); t.frame(410_000, finding)
        val s = m.stops.values.single()
        check("unassigned: $s", s.status == "unassigned" && s.unassignedMs == 402_000L && s.unassignIssue == "Order not found in system" && s.unassignReason == "Other reason" && s.completionProtected == true && s.doneMs == null)
        t.frame(420_000, done); check("dropped order not paid", m.pay.isEmpty())
        t.frame(900_000, now(40)); check("wait since unassigned", m.offers[900_000L]!!.offer.let { it.idleSince == 402_000L && it.idleFrom!!.startsWith("unassigned") })
    }
    // Dropping one order of a stack leaves the other going.
    Memory().let { m -> val t = Tracker(m)
        val other = listOf(n("Pick up by 5:20 PM"), i("user_name_label", "Pickup from"), i("user_name", "Sample Noodles"), i("address_line_1", "9 Main Street"), i("address_line_2", "Sampleton, ME 04000, USA"))
        t.frame(1_000, stack); t.frame(2_000, blank); t.frame(9_000, atStore); t.frame(20_000, dropped); t.frame(60_000, other); t.click(90_000, n("Confirm pickup"))
        t.frame(91_000, card); t.frame(200_000, steps); t.frame(300_000, done)
        check("stack goes on", m.stops.values.map { it.status } == listOf("unassigned", "done", "done") && m.pay.keys == setOf(1_000L))
    }
    // The logger restarts while you are at the store.
    Memory().let { m -> val t = Tracker(m)
        t.resume(listOf(Stop(71_000, 60_000, "pickup", "Test Diner (Main St)", "12 Main Street", "Sampleton, ME 04000, USA", arrivedMs = 300_000, arrivedBy = "tap")), mapOf(71_000L to "Pat Q"), mapOf(60_000L to Offer(payCents = 975, store = "Test Diner")))
        t.frame(400_000, inStore); t.click(520_000, n("Confirm pickup")); t.frame(521_000, card); t.frame(920_000, steps); t.frame(960_000, done)
        val (a, b) = m.stops.values.toList()
        check("carried on: $a $b", m.stops.size == 2 && a.id == 71_000L && a.status == "done" && a.arrivedMs == 300_000L && b.offerStartedMs == 60_000L && b.pickupId == a.id && m.pay.keys == setOf(60_000L))
    }
    Memory().let { m -> val t = Tracker(m)
        t.frame(1000, now(40)); t.frame(2000, ask(38)); t.frame(3000, listOf(n("You've paused offers from this store. Tell us why."), n("Submit")))
        check("paused store", m.offers.values.single().offer.let { it.pausedStore && it.outcomeGuess == "declined" })
    }
    check("screen names", listOf(now(40), ask(38), finding, atStore, card, done, help, dropped).map { Catalog.name(it) } ==
        listOf("Offer", "Offer: decline prompt", "Waiting for offers", "Pickup: overview", "Drop-off: overview", "Delivery summary", "Unassign: reason", "Unassign: confirmed"))
    check("new screen", Catalog.name(listOf(n("Something else 12"))) == "New: Something else #")
    // GPSLogger's file. Every position is made up.
    val head = "time,lat,lon,elevation,accuracy,bearing,speed,satellites,provider,annotation,timestamp_ms"
    val csv = GpsCsv.from(head)!!
    check("csv line", csv.point("x,10.5,-20.25,60.0,1.5,,0.0,9,gps,\"a, \"\"b\"\"\",5000") == Point(5000, "gps", 10.5, -20.25, 1.5, 0.0, null, 60.0))
    check("comma decimals", GpsCsv.from("lat;lon;provider;timestamp_ms")!!.point("10,5;-20,25;gps;5000")?.lat == 10.5)
    check("not ours", GpsCsv.from("a,b,c") == null && csv.point("half a li") == null)
    val f = java.io.File.createTempFile("gps", ".csv"); var place = 0L; var kept: String? = null; val got = ArrayList<Point>()
    fun tail(chunk: Int = 64) = java.io.FileInputStream(f).channel.use { c -> Tail.follow(c, place, kept, chunk) { p, n, h -> got.addAll(p); place = n; kept = h } }
    fun line(ms: Long) = "x,10.0,20.0,,2.0,,,9,gps,,$ms\n"
    f.writeText(head); tail(1024); check("header half written", place == 0L && got.isEmpty())
    f.appendText("\n" + line(1000) + line(2000).dropLast(3)); tail(1024); check("half a line waits", got.map { it.ms } == listOf(1000L))
    f.appendText(line(2000).takeLast(3) + (3..200).joinToString("") { line(it * 1000L) }); tail(200); check("caught up", got.map { it.ms } == (1..200).map { it * 1000L })
    tail(); check("nothing new", got.size == 200)
    f.writeText(head + "\n" + line(900_000)); tail(1024); check("started over", got.last().ms == 900_000L && got.size == 201); f.delete()
    // 0.001 degrees of latitude is 111.2 m.
    fun at(s: Int, lat: Double, p: String = "gps", acc: Double = 2.0) = Point(s * 1000L, p, lat, 20.0, acc, null, null, null)
    val drive2 = (0..100).map { at(it, 10 + it * 0.0001) }
    val straight = Track.route(drive2, 0, 100_000)!!
    check("distance: $straight", Math.abs(straight.meters - 1112) < 12 && straight.covered == 1.0)
    check("network and bad points ignored", Track.route(drive2 + at(50, 11.0, "network") + at(51, 12.0, "fused", 400.0) + at(52, 13.0), 0, 100_000)!!.meters.let { Math.abs(it - 1112) < 25 })
    check("parked", Track.route((0..100).map { at(it, 10 + (it % 2) * 0.00003) }, 0, 100_000)!!.meters == 0.0)
    check("gap noticed", Track.route(drive2.filter { it.ms < 50_000 }, 0, 100_000)!!.covered in 0.45..0.55)
    check("parked indoors", Track.route(drive2.filter { it.ms < 40_000 } + (40..100).map { at(it, 10.0042, "fused", 60.0) }, 0, 100_000)!!.covered == 1.0)
    // Drive 200 s, park, walk in, wait, walk back, drive 100 s. 12 m/s is 27 mph.
    fun trip(charge: (Int) -> Boolean?): List<Point> { var lat = 10.0; return (0..600).map { t ->
        val v = when (t) { in 1..200 -> if (t in 90..130) 0.0 else 12.0; in 211..230, in 471..490 -> 1.3; in 501..600 -> 12.0; else -> 0.0 }
        lat += v / 111_195; Point(t * 1000L, "gps", lat, 20.0, 3.0, v, null, null, charge(t)) } }
    val visit = listOf(Visit(205_000, 470_000))
    fun Split.at(s: Int) = moves.first { s * 1000L < it.to }.doing
    val sp = Moves.split(trip { null }, visit, 0, 600_000)!!
    check("light is driving: ${sp.moves}", sp.at(110) == Doing.DRIVING && sp.at(150) == Doing.DRIVING)
    check("walk and wait", sp.at(220) == Doing.ON_FOOT && sp.at(350) == Doing.WAITING && sp.at(480) == Doing.ON_FOOT && sp.at(550) == Doing.DRIVING)
    check("only driving counts", Math.abs(sp.miles(Doing.DRIVING) * 1609.344 - 12 * 259) < 60 && sp.miles(Doing.ON_FOOT) > 0.01 && sp.miles(Doing.WAITING) == 0.0)
    check("whole time covered", sp.moves.sumOf { it.to - it.from } == 600_000L && sp.moves.zipWithNext().all { (a, b) -> a.to == b.from })
    check("walk with no visit is unsure", Moves.split(trip { null }, emptyList(), 0, 600_000)!!.at(220) == Doing.UNSURE)
    check("creeping while plugged in is the car", Moves.split(trip { true }, visit, 0, 600_000)!!.at(220) == Doing.DRIVING)
    check("silence is unsure", Moves.split(trip { null }.filter { it.ms !in 250_000..450_000 }, visit, 0, 600_000)!!.at(350) == Doing.UNSURE)
    val wander = trip { null }.map { p -> val t = (p.ms / 1000).toInt(); if (t in 340..355) p.copy(lat = p.lat + (t - 339) * 12 / 111_195.0, speed = 12.0) else p }
    check("GPS wander in a store is not a drive", Moves.split(wander, visit, 0, 600_000)!!.let { it.at(348) == Doing.WAITING && Math.abs(it.miles(Doing.DRIVING) - sp.miles(Doing.DRIVING)) < 0.02 })
    // From Dec 29: a parked phone reads exactly 0, a carried one wobbles by less than walking speed.
    fun stop(len: IntRange, wobble: IntRange): List<Point> { var lat = 10.0; return (0..400).map { t ->
        val v = if (t in len) (if (t in wobble) 0.3 else 0.0) else 12.0
        lat += (if (v > 1) v else 0.0) / 111_195; Point(t * 1000L, "fused", lat, 20.0, 3.0, v, null, null, null) } }
    val door = stop(150..210, 160..200)
    check("short walk to a door", Moves.split(door, listOf(Visit(150_000, 205_000, true)), 0, 400_000)!!.let { it.at(180) == Doing.ON_FOOT && it.ms(Doing.ON_FOOT) in 35_000..60_000 })
    val shop = Moves.split(stop(100..300, 110..290), listOf(Visit(105_000, 280_000)), 0, 400_000)!!
    check("store: way in and out, waiting between: ${shop.moves}", shop.at(112) == Doing.ON_FOOT && shop.at(200) == Doing.WAITING && shop.at(288) == Doing.ON_FOOT && shop.ms(Doing.ON_FOOT) < 30_000)
    check("wobble with no visit is not walking", Moves.split(door, emptyList(), 0, 400_000)!!.ms(Doing.ON_FOOT) == 0L)
    check("long light, unplugged", Moves.split(stop(150..266, 0..0), emptyList(), 0, 400_000)!!.at(200) == Doing.DRIVING)
    check("a long wait is not a light", Moves.split(stop(50..350, 0..0), emptyList(), 0, 400_000)!!.at(200) == Doing.WAITING)
    // The offline map. Degrees here are around latitude 10: 0.001 is about 110 m.
    val area = AreaMap.read("kind,name,south,west,north,east\nlight,\"First St, at Oak\",10.01600,20.0,,\nparking,,10.0300,19.9990,10.0330,20.0010\napartments,,10.0500,19.9999,10.0502,20.0001\nparking,,bad\n")!!
    check("map read: ${area.summary}", area.summary == "1 traffic lights, 1 parking lots, 1 apartment buildings" && AreaMap.read("lat,lon") == null)
    check("map files told apart", AreaMap.isMap("dash-map.csv") && AreaMap.isMap("dash-map (1).csv") && !AreaMap.isMap("20261229.csv"))
    check("map distances", area.light(10.0162, 20.0)?.first == "First St, at Oak" && area.light(10.018, 20.0) == null && area.inLot(10.031, 20.0) && !area.inLot(10.034, 20.0) && area.atApartments(10.05025, 20.0) && !area.atApartments(10.0505, 20.0))
    // Stops 1800 m up the road at 150 s, 16.2 m short of nothing in particular: shift it onto the light or into the lot.
    fun drive(len: Int, end: Double, v: Double) = (0..500).map { t -> val s = t - 150
        Point(t * 1000L, "fused", end + (if (s < 0) s * 12.0 else if (s <= len) 0.0 else (s - len) * 12.0) / 111_195, 20.0, 3.0, if (s in 0..len) v else 12.0, null, null, null) }
    fun of(len: Int, end: Double, v: Double, m: AreaMap?) = Moves.split(drive(len, end, v), emptyList(), 0, 500_000, m)!!
    of(120, 10.0159, 0.2, area).let { check("at a light, phone handled: ${it.lights}", it.at(200) == Doing.DRIVING && it.lights.size == 1 && it.lights[0].seconds in 110..122) }
    check("same stop without a map", of(120, 10.0159, 0.2, null).let { it.at(200) == Doing.WAITING && it.lights.isEmpty() })
    check("wait in a lot", of(180, 10.0315, 0.0, area).at(200) == Doing.WAITING && of(180, 10.0315, 0.0, null).at(200) == Doing.DRIVING)
    check("short stop in a lot", of(40, 10.0315, 0.0, area).at(170) == Doing.DRIVING)
    // Two customers' orders from one store, one of them opened twice.
    Memory().let { m -> val t = Trips(m); fun i(id: String?, s: String) = Node(id, s)
        fun order(who: String, vararg names: String) = listOf(i(null, "Pick up by 6:38 PM"), i("user_name_label", "Pickup from"), i("user_name", "Test Grill"), i("customer_name", who),
            i("items_title_v2", "${names.size} items")) + names.flatMap { listOf(i("order_item_count", "1 \u00d7"), i("order_item_name", it)) }
        t.frame(1000, order("Ann B", "Lemonade", "Sub")); t.frame(2000, order("Bo C", "Sticks", "Sub")); t.frame(3000, order("Ann B", "Lemonade", "Sub"))
        check("items kept per customer: ${m.itemsFor}", m.itemsFor["Ann B"]?.map { it.name } == listOf("Lemonade", "Sub") && m.itemsFor["Bo C"]?.map { it.name } == listOf("Sticks", "Sub"))
        check("one pickup, both counted: ${m.stops}", m.stops.size == 1 && m.stops.values.first().itemCount == 4) }
    Trips.offerItems(listOf(Node("title_text_view", "Smoothie"), Node("description_text_view", "Flavor: Mango"), Node("quantity", "2 x"),
        Node("title_text_view", "Ground bar kit"), Node("description_text_view", "1 X Ground bar kit"), Node("quantity", "1 x"))).let {
        check("item options: $it", it == listOf(Item("Smoothie", 2, "Flavor: Mango"), Item("Ground bar kit", 1))) }
    fun say(vararg s: String) = s.map { Node(null, it) }
    Memory().let { m -> val g = Signals(m)
        for (s in 0..60) g.frame(s * 1000L, say("Zone offer wait", if (s < 40) "1-6 min" else "[icon] 2-12 min", "You\u2019re in a good place to wait for offers"))
        check("zone wait spans: ${m.signals.values}", m.signals.values.filter { it.kind == "zone_wait" }.map { listOf(it.value, it.from, it.to) }.let { it[0] == listOf("1-6", 0L, 39_000L) && it[1][0] == "2-12" && it.size == 2 })
        check("good place", m.signals.values.any { it.kind == "place" && it.value == "good" }) }
    check("peak pay", Signals.read(say("+$2.00/order until 12:40 AM"))["peak_pay"] == "$2.00 until 12:40 AM")
    check("promos", Signals.read(say("Now - 4:59am \u2022 Peak Pay", "$1 added to every delivery", "Now - Today, 12:40am \u2022 Peak Pay", "$1 added to every delivery", "Tomorrow, 5pm \u2022 Peak Pay", "$3 added to every delivery"))["peak_pay_promos"] == "$1 until 4:59am + $1 until 12:40am")
    val list = (1..12).map { PastOffer("Store $it", "Dec ${20 - it}", if (it % 3 == 0) "Accepted" else "Declined") }
    check("history joins", History.join(History.join(listOf(list.subList(0, 5)), list.subList(3, 8)), list.subList(6, 12)) == listOf(list))
    check("history gap stays apart, then closes", History.join(listOf(list.subList(0, 4)), list.subList(7, 12)).size == 2 && History.join(listOf(list.subList(0, 4), list.subList(7, 12)), list.subList(2, 9)) == listOf(list))
    check("cut-off line skipped", History.read(say("Dec 20 \u2022 Timed out", "Diner", "Dec 20 \u2022 Declined", "Cafe", "Close")) == listOf(PastOffer("Diner", "Dec 20", "Declined")))
    check("offer map labels", OfferReader.read(say("Very busy", "+$1", "Decline", "$13.45", "2 stops (11.7 mi) \u2022 25 min", "Test Diner", "1 Main St, Town, 12345 NY"))?.let { it.mapLabels == listOf("Very busy", "+$1") && it.payCents == 1345 } == true)
    check("photo screen named", Catalog.name(say("Close", "1 of 1")) == "Photo, full screen")
    check("charging column", GpsCsv.from("lat,lon,provider,timestamp_ms,battery_charging")!!.point("1,2,gps,5,true")?.charging == true)
    GpsAlarm().let { a -> val m = 60_000L; fun s(now: Long, last: Long, dash: Boolean = true, hide: Boolean = false, seen: Long = now) = a.check(now, dash, seen, last, hide)
        check("quiet at first", s(100 * m, 0) == GpsAlarm.State(false, false))
        check("then warns once", s(100 * m + 46_000, 0) == GpsAlarm.State(true, true) && s(100 * m + 56_000, 0) == GpsAlarm.State(true, false))
        check("repeats", s(104 * m, 0) == GpsAlarm.State(true, true))
        check("fixed", !s(104 * m + 1000, 104 * m).warn && s(106 * m, 104 * m) == GpsAlarm.State(true, true))
        check("not in a store", !s(110 * m, 104 * m, hide = true).warn && s(110 * m + 1000, 104 * m).buzz)
        a.silence(); check("silenced", !s(120 * m, 104 * m).warn); s(121 * m, 0, dash = false); s(122 * m, 0); check("next dash warns", s(123 * m, 0).buzz)
        check("dasher forgotten", !s(200 * m, 0, seen = 123 * m).warn)
    }
    // The pay overlay.
    check("dragging stays on screen", Spot(0.9f, -1f).inside(400, 100, 1000, 2000) == Spot(0.3f, 0f) && Spot(-0.1f, 0.99f).inside(400, 100, 1000, 2000) == Spot(-0.1f, 0.95f))
    Glance().let { g ->
        fun wait(total: String) = total.map { n("$it") } + n("This dash") + n("Finding offers") + n("Zone offer wait")
        val drive = atStore.take(5) + i("stepDistance", "200 ft") + i("bottom_sheet_eta_v2", "5:00 pm")
        val min = 60_000L
        g.frame(0, wait("$0.00")); g.frame(2_000, wait("$0.00"))
        check("nothing earned yet", g.frame(10 * min, wait("$0.00")) == "Shift  \u2014/hr")
        g.frame(10 * min + 100, wait("$6.00")); check("shift", g.frame(10 * min + 500, wait("$6.00"))?.startsWith("Shift  $3") == true)
        val o = g.frame(10 * min + 1000, now(40)); check("offer rate: $o", o != null && o.startsWith("Offer  $") && o.contains("/mi  \u2022  est. $") && o.endsWith("/hr"))
        check("kept on prompt", g.frame(10 * min + 2000, ask(38)) == o)
        check("driving to store", g.frame(12 * min, drive)?.startsWith("Shift") == true)
        check("shown before the store", listOf(atStore, listOf(n("merchant/line")), card + n("Copy address"), listOf(i("arriving_at_title", "Arriving at"))).all { g.frame(12 * min, it)?.startsWith("Shift") == true })
        g.click("Arrived at store")
        check("hidden in store", listOf(drive, atStore, inStore, blank, listOf(n("Something else"))).all { g.frame(15 * min, it) == null })
        check("looking ahead in store", g.frame(15 * min + 1, card + n("Copy address")) == null && g.frame(15 * min + 2, drive) == null)
        check("offer in store", g.frame(16 * min, now(40)) == o && g.frame(16 * min + 1000, inStore) == null)
        check("delivery screens", listOf(card, steps, listOf(n("Something else"))).all { g.frame(20 * min, it)?.startsWith("Shift") == true })
        check("hidden in chat", listOf(listOf(i("message_other_message", "hi")), listOf(n("DoorDash Support")), listOf(Node("box", null, extra = mapOf("input" to "true")))).all { g.frame(25 * min, it) == null } && g.frame(25 * min + 100, blank) == null)
        val end = listOf(n("This dash so far")) + "$12.00".map { n("$it") } + n("Total online time") + n("30 min") + n("Continue dashing")
        g.frame(30 * min, end); check("summary shown", g.frame(30 * min + 1500, end)?.startsWith("Shift") == true)
        check("shift rate", g.frame(30 * min + 3000, wait("$12.00")).let { it == "Shift  $24.00/hr" || it == "Shift  $23.96/hr" })
        g.frame(31 * min, wait("$1.00")); check("rolling digits ignored", g.shift!!.cents == 1200)
        check("dasher gone", g.frame(32 * min, emptyList()) == null)
    }
    Glance().let { g -> // Started partway through; the summary closes before its total settles.
        fun wait(total: String) = total.map { n("$it") } + n("This dash") + n("Finding offers") + n("Zone offer wait")
        val m = 60_000L
        check("start unknown", g.frame(100 * m, wait("$20.00")) == "Shift  \u2014/hr")
        g.frame(120 * m, listOf(n("This dash so far")) + "$25.00".map { n("$it") } + n("Total online time") + n("2 hr 0 min"))
        g.frame(120 * m + 500, wait("$30.00")); check("quick summary", g.frame(120 * m + 3000, wait("$30.00")).let { it == "Shift  $14.99/hr" || it == "Shift  $15.00/hr" })
    }
    Glance().let { g -> // Two stores, then the end of the dash.
        val drive = atStore.take(5) + i("stepDistance", "200 ft") + i("bottom_sheet_eta_v2", "5:00 pm")
        g.click("Arrived at store"); check("first store", g.frame(1000, drive) == null && g.frame(2000, inStore) == null)
        g.click("Start pickup"); g.click("Confirm pickup"); check("still inside", g.frame(3000, inStore) == null)
        check("driving to second store", g.frame(9000, drive) != null && g.frame(9500, atStore) != null)
        g.click("Arrived at store"); check("second store", g.frame(10_000, atStore) == null)
        g.frame(20_000, finding); check("not dashing", g.frame(30_000, listOf(n("dx.home_screen.schedule"))) == null && g.frame(31_000, listOf(n("Your rating factors"))) == null)
    }
    Glance().let { g -> // Pickup screen that says you are inside, though the tap was never reported.
        g.frame(0, inStore); check("missed tap", g.frame(1000, atStore + i("stepDistance", "0 ft")) == null)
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
    fun job(o: Row?, st: List<Row> = emptyList()) = Job(o, st, emptyMap(), emptyMap(), emptyList(), emptyList(), emptyList(), null, null, null, null, emptyMap(), 0, 0)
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
    java.io.File(System.getProperty("out") + ".sql").writeText((Schema.CREATE + Schema.V2 + Schema.V3 + Schema.V5 + Schema.V6 + Schema.V7 + Schema.V8 + Schema.V9 + Schema.V10 + Schema.V11).joinToString(";\n", postfix = ";\n") +
        listOf(Schema.OFFERS, Schema.EARNINGS, Schema.TIPS, Schema.STOPS, Schema.ITEMS, Schema.MESSAGES, Schema.CUSTOMERS, Schema.DROPS.replace("?", "5"), Schema.NOTICES, Schema.HEALTH, Schema.CLICKS, Schema.RECENT.replace("?", "5"), Schema.SCREEN.replace("?", "1")).joinToString(";\n", postfix = ";\n"))
    println("$checks checks passed")
}
