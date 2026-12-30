package com.dashlogger.app

/** Names each kind of Dasher screen, so new or changed ones stand out. */
object Catalog {
    private class Kind(val name: String, val fits: (Seen) -> Boolean)
    private class Seen(val nodes: List<Node>) {
        val labels = nodes.mapTo(HashSet()) { it.label }
        val ids = nodes.mapNotNullTo(HashSet()) { it.id }
        val words get() = labels.filterTo(HashSet()) { it.isNotEmpty() }
        fun says(vararg s: String) = s.any { it in labels }
        fun starts(vararg s: String) = labels.any { l -> s.any { l.startsWith(it) } }
        fun id(vararg s: String) = s.any { it in ids }
        fun window(s: String) = nodes.any { it.extra["title"] == s || it.extra["pane"] == s }
        val leg by lazy { LegReader.read(nodes) }
        val driving get() = id("primaryManeuverText", "stepDistance", "bottom_sheet_eta_v2")
    }

    /** The first match wins, so pop-ups come before the screens they cover. */
    private val KINDS = listOf(
        Kind("ID check") { Format.isIdCheck(it.nodes) },
        Kind("Offer") { OfferReader.read(it.nodes) != null },
        Kind("Offer: decline prompt") { OfferReader.declinePrompt(it.nodes) != null },
        Kind("Offer: item list") { OfferReader.isItemList(it.nodes) },
        Kind("Unassign: confirmed") { it.says(Trips.UNASSIGNED) },
        Kind("Unassign: reason") { it.says(Trips.WHY) },
        Kind("Unassign: options") { it.says("Worry-free unassign", "Unassign with no pay", "Unassign order") },
        Kind("Help: choose an issue") { it.says("Select an issue") || it.starts("What pickup issues", "What delivery issues", "What issues") },
        Kind("Help: order not found") { it.says("Has the DoorDash tablet been checked?") },
        Kind("Help: survey") { it.id("textView_question_number") },
        Kind("Chat: support") { it.starts("DoorDash Support") || it.ids.any { i -> i.startsWith("chatbot") } },
        Kind("Chat: customer") { it.id("message_other_message", "message_self_message") },
        Kind("Delivery summary") { it.says("This dash so far") },
        Kind("Dash summary") { it.says("Dash summary") },
        Kind("Platinum passes") { it.starts("Keep going to earn a Platinum Pass", "Platinum streak since") },
        Kind("Paused stores") { it.starts("Pause offers from up to") && it.says("Close sheet") },
        Kind("Photo, full screen") { it.words.size == 2 && it.says("Close") && it.words.any { w -> OF.matches(w) } },
        Kind("Tip: swipe up") { it.id("first_time_text") },
        Kind("Store paused") { it.starts("You've paused offers from this store") },
        Kind("Announcement") { it.id("celebrations_animation_view") },
        Kind("Dash menu") { it.says("End dash") },
        Kind("Dash paused") { it.says("Dash Paused") || it.window("Dash Paused") },
        Kind("Waiting for offers") { OfferReader.isWaiting(it.nodes) },
        Kind("Ratings: offer history") { it.says("Last 100 offers", "View all offers") || !it.says("Last 100 orders") && it.words.any { w -> PAST_OFFER.matches(w) } },
        Kind("Ratings: order history") { it.says("Last 100 orders", "View all orders") || it.words.any { w -> PAST_ORDER.matches(w) } },
        Kind("Ratings: declined offer") { it.starts("Counted as a decline") },
        Kind("Ratings") { it.says("Your rating factors", "Points toward your overall rating") || it.says("Last 30 days") && it.words.any { w -> w.endsWith(" pts") } },
        Kind("Earnings: dash details") { it.says("Earn per offer", "Dash time") || it.says("Customer tips", "DoorDash pay") && it.says("Expand", "Collapse") },
        Kind("Earnings") { it.window("Earnings") || it.id("earnings_recycler_view") || it.words == setOf("Earnings") || it.nodes.any { n -> n.extra["title"]?.let { t -> WEEK.matches(t) } == true } },
        Kind("Camera") { it.id("capture_button", "flash_button", "camera_preview", "camera_fragment_container", "bottom_instruction", "dasher_camera") },
        Kind("Pickup: verify items") { it.id("order_verification_checklist_title") || it.says("Can\u2019t verify items") },
        Kind("Pickup: wrong order warning") { it.says("I returned the order", "You may have picked up the wrong order") },
        Kind("Pickup: steps") { it.id("title_pickup_steps", "pick_up_action_view") },
        Kind("Drop-off: confirm order") { it.starts("Confirm you have the correct order") },
        Kind("Drop-off: confirm hand-off") { it.starts("Confirm you handed order", "Confirm to complete delivery") },
        Kind("Reminder: easily forgotten items") { it.starts("Remember to grab") },
        Kind("Arriving") { it.id("arriving_at_title") },
        Kind("Drop-off: steps") { LegReader.steps(it.nodes) != null },
        Kind("Pickup: driving") { it.leg?.kind == "pickup" && it.driving },
        Kind("Pickup: order details") { it.leg?.kind == "pickup" && it.id("order_item_name", "items_title_v2") },
        Kind("Pickup: overview") { it.leg?.kind == "pickup" || it.id("batch_view") },
        Kind("Drop-off: driving") { it.leg?.kind == "dropoff" && it.driving },
        Kind("Drop-off: overview") { it.leg?.kind == "dropoff" },
        Kind("List of stops") { it.says("merchant/line", "home/line") },
        Kind("Drop-off: overview") { it.starts("Deliver to ") || it.id("drop_off_workflow_host_fragment") },
        Kind("Stop details, still loading") { it.id("address_divider") },
        Kind("Driving: map only") { it.driving || it.id("roadNameView", "postedSpeedMutcd") },
        Kind("How was this task?") { it.says("How was this task?") },
        Kind("Main menu") { it.says("Close navigation menu") || it.starts("Schedule") && it.says("Account") },
        Kind("Home") { it.id("earnings_pill", "main_fragment") || it.says("dx.home_screen.schedule") },
        Kind("Starting up") { it.id("image_logo") || it.says("Starting?") },
        Kind("Blank or loading") { it.labels.all { l -> l.isEmpty() || l in IDLE } },
    )
    private val OF = Regex("""\d+ of \d+""")
    private val PAST_OFFER = Regex("""[A-Z][a-z]{2} \d{1,2} \u2022 (Accepted|Declined|Timed out)""")
    private val PAST_ORDER = Regex("""[A-Z][a-z]{2} \d{1,2} (\u2022 (Completed|Unassigned)|\u00b7)""")
    private val WEEK = Regex("""[A-Z][a-z]{2} \d{1,2} - ([A-Z][a-z]{2} )?\d{1,2}""")
    val names get() = KINDS.map { it.name }.distinct()
    private val IDLE = setOf("Loading", "Loading\u2026", "Close sheet", "Drag handle", "Navigate up", "Side Menu", "Safety tools", "Dash Preferences", "Close", "Chat", "Current dash")
    private val COMMON = setOf("action_bar_root", "content", "container", "fragment", "main_fragment", "button_layout")

    const val NEW = "New: "

    fun name(nodes: List<Node>): String {
        val s = Seen(nodes)
        KINDS.firstOrNull { it.fits(s) }?.let { return it.name }
        // Unknown: named by its layout, or by its first words where Dasher gives no internal names.
        val ids = (s.ids - COMMON).sorted()
        return NEW + if (ids.size >= 2) ids.take(3).joinToString(", ") else nodes.firstOrNull { it.label.length > 3 }?.label?.replace(Regex("\\d+"), "#")?.replace("\n", " ")?.take(50)
    }
}
