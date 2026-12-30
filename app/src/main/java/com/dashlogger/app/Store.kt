package com.dashlogger.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfferRow(
    val startedMs: Long, val payCents: Int?, val miles: Double?, val store: String?, val decision: String?,
    val minutes: Int?, val guess: String?, val finalCents: Int?, val tipCents: Int?, val returnedCents: Int?, val dropped: Boolean,
)

class DropRow(val id: Long, val street: String?, val unit: String?, val seconds: Long?, val difficulty: String?, val visits: Int)

/** The app's own database. Nothing here leaves the phone unless you export it. */
class Store private constructor(context: Context) : SQLiteOpenHelper(context, "dash-logger.db", null, 12), Sink {
    /** All writes happen in order on one background thread. */
    val io = Executors.newSingleThreadExecutor()

    override fun onCreate(db: SQLiteDatabase) { (Schema.CREATE + Schema.V2 + Schema.V3 + Schema.V5 + Schema.V6 + Schema.V7 + Schema.V8 + Schema.V9 + Schema.V10 + Schema.V11 + Schema.V12).forEach { db.execSQL(it) } }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) Schema.V2.forEach { db.execSQL(it) }
        if (oldVersion < 3) Schema.V3.forEach { db.execSQL(it) }
        if (oldVersion < 5) Schema.V5.forEach { db.execSQL(it) }
        if (oldVersion < 6) Schema.V6.forEach { db.execSQL(it) }
        if (oldVersion < 7) Schema.V7.forEach { db.execSQL(it) }
        if (oldVersion < 8) Schema.V8.forEach { db.execSQL(it) }
        if (oldVersion < 9) Schema.V9.forEach { db.execSQL(it) }
        if (oldVersion < 10) Schema.V10.forEach { db.execSQL(it) }
        if (oldVersion < 11) Schema.V11.forEach { db.execSQL(it) }
        if (oldVersion < 12) Schema.V12.forEach { db.execSQL(it) }
    }

    private val prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)

    /** Random key for customer IDs. It never leaves this phone. */
    private val secret: ByteArray by lazy {
        val saved = prefs.getString("secret", null)
        if (saved != null) android.util.Base64.decode(saved, android.util.Base64.NO_WRAP)
        else ByteArray(32).also {
            java.security.SecureRandom().nextBytes(it)
            prefs.edit().putString("secret", android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)).commit()
        }
    }

    /** Once after updating: runs the saved screens through the current reader to fill in and correct earlier dashes. */
    fun catchUp() = io.execute {
        if (prefs.getInt("caught_up", 0) >= READER) return@execute
        try {
            replay(writableDatabase)
            prefs.edit().putInt("caught_up", READER).apply()
            health(System.currentTimeMillis(), "caught_up", "reader=$READER")
        } catch (e: Exception) {
            android.util.Log.e("DashLogger", "catch-up failed", e)
            health(System.currentTimeMillis(), "catch_up_failed", e.toString().take(200))
        }
    }

    private class Found(val last: Long, val ended: Long?, val why: String?, val offer: Offer)

    private fun replay(db: SQLiteDatabase) {
        val events = ArrayList<Triple<Long, Boolean, Long>>()
        db.rawQuery("SELECT at_ms, id FROM screens WHERE kind != 'before' AND kind NOT LIKE '%withheld'", null)
            .use { c -> while (c.moveToNext()) events.add(Triple(c.getLong(0), false, c.getLong(1))) }
        db.rawQuery("SELECT at_ms, id FROM clicks", null).use { c -> while (c.moveToNext()) events.add(Triple(c.getLong(0), true, c.getLong(1))) }
        if (events.isEmpty()) return
        val offers = LinkedHashMap<Long, Found>()
        val later = ArrayList<() -> Unit>()
        val stops = LinkedHashMap<Long, Stop>()
        val me = this
        // Anything already recorded live is more exact than what saved screens can show.
        fun none(table: String) = db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) } == 0
        val newSignals = none("signals"); val newHistory = none("past_offers")
        val signals = LinkedHashMap<Pair<String, Long>, Signal>()
        val histories = LinkedHashMap<Pair<Long, String>, List<List<PastOffer>>>()
        val types = HashMap<String, LongArray>()
        val tracker = Tracker(object : Sink {
            override fun offer(startedMs: Long, lastSeenMs: Long, endedMs: Long?, endReason: String?, offer: Offer) {
                offers[startedMs] = Found(lastSeenMs, endedMs, endReason, offer)
            }
            override fun screen(atMs: Long, offerStartedMs: Long, kind: String, nodes: List<Node>) = Unit
            override fun click(atMs: Long, offerStartedMs: Long, node: Node) = Unit
            override fun stop(stop: Stop) { stops[stop.id] = stop }
            override fun items(key: Long, offerStartedMs: Long, customer: String?, items: List<Item>) { later.add { me.items(key, offerStartedMs, customer, items) } }
            override fun message(atMs: Long, stopId: Long, who: String, support: Boolean, text: String) { later.add { me.message(atMs, stopId, who, support, text) } }
            override fun finalPay(offerStartedMs: Long, pay: FinalPay) { later.add { me.finalPay(offerStartedMs, pay) } }
            override fun earned(atMs: Long, page: DashPage, index: Int, row: Earned) { later.add { me.earned(atMs, page, index, row) } }
            override fun signal(signal: Signal) { signals[signal.kind to signal.from] = signal }
            override fun history(viewedMs: Long, tab: String, parts: List<List<PastOffer>>) { histories[viewedMs to tab] = parts }
        })
        tracker.everything = true
        for ((at, click, id) in events.sortedBy { it.first }) {
            if (click) db.rawQuery("SELECT view_id, label FROM clicks WHERE id = ?", arrayOf(id.toString()))
                .use { c -> if (c.moveToFirst()) tracker.click(at, Node(c.getString(0), c.getString(1))) }
            else db.rawQuery("SELECT nodes FROM screens WHERE id = ?", arrayOf(id.toString()))
                .use { c -> if (c.moveToFirst()) nodes(c.getString(0) ?: "[]").let { n ->
                    tracker.frame(at, n)
                    val type = Catalog.name(n)
                    db.execSQL("UPDATE screens SET type = ? WHERE id = ?", arrayOf(type, id))
                    types.getOrPut(type) { longArrayOf(at, at, 0) }.let { it[1] = at; it[2]++ }
                } }
        }
        // Screens saved just before an offer repeat ones seen above, so they are named and counted but not followed.
        val early = ArrayList<Pair<Long, Long>>()
        db.rawQuery("SELECT id, at_ms FROM screens WHERE kind = 'before'", null).use { c -> while (c.moveToNext()) early.add(c.getLong(0) to c.getLong(1)) }
        for ((id, at) in early) db.rawQuery("SELECT nodes FROM screens WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                val type = Catalog.name(nodes(c.getString(0) ?: "[]"))
                db.execSQL("UPDATE screens SET type = ? WHERE id = ?", arrayOf(type, id))
                types.getOrPut(type) { longArrayOf(at, at, 0) }.let { it[0] = Math.min(it[0], at); it[1] = Math.max(it[1], at); it[2]++ }
            }
        }
        db.delete("screen_types", "first_ms >= ?", arrayOf(minOf(events.minOf { it.first }, early.minOfOrNull { it.second } ?: Long.MAX_VALUE).toString()))
        for ((name, t) in types) db.execSQL("INSERT OR REPLACE INTO screen_types (name, first_ms, last_ms, count) VALUES (?, ?, ?, ?)", arrayOf(name, t[0], t[1], t[2]))
        // One offer that an older version logged as several becomes one again.
        val old = ArrayList<Long>()
        db.rawQuery("SELECT started_ms FROM offers WHERE decision IS NULL", null).use { c -> while (c.moveToNext()) old.add(c.getLong(0)) }
        for (o in old) {
            if (o in offers) continue
            val into = offers.entries.firstOrNull { o > it.key && o <= (it.value.ended ?: it.value.last) }?.key ?: continue
            db.execSQL("UPDATE screens SET offer_started_ms = ? WHERE offer_started_ms = ?", arrayOf(into, o))
            db.execSQL("UPDATE clicks SET offer_started_ms = ? WHERE offer_started_ms = ?", arrayOf(into, o))
            db.delete("offers", "started_ms = ?", arrayOf(o.toString()))
        }
        // Rereading replaces the same deliveries. Drop leftovers you have not marked.
        val span = arrayOf(events.minOf { it.first }.toString(), events.maxOf { it.first }.toString())
        val oldStops = ArrayList<Long>()
        db.rawQuery("SELECT id FROM stops WHERE difficulty IS NULL AND id BETWEEN ? AND ?", span).use { c -> while (c.moveToNext()) oldStops.add(c.getLong(0)) }
        for (o in oldStops) if (o !in stops) {
            db.delete("stops", "id = ?", arrayOf(o.toString()))
            for (t in listOf("people", "notes", "items", "parts")) db.delete(t, "stop_id = ?", arrayOf(o.toString()))
        }
        // These join the same queue, ahead of nothing that depends on them.
        offers.forEach { (started, f) -> offer(started, f.last, f.ended, f.why, f.offer) }
        stops.values.forEach { stop(it) }
        later.forEach { it() }
        if (newSignals) signals.values.forEach { signal(it) }
        if (newHistory) histories.forEach { (k, v) -> history(k.first, k.second, v) }
    }

    private fun nodes(json: String): List<Node> {
        val list = org.json.JSONArray(json)
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            fun s(k: String) = if (o.has(k)) o.getString(k) else null
            Node(s("id"), s("t"), s("desc"), s("c"),
                extra = listOf("box", "title", "pane", "checked", "state", "selected").mapNotNull { k -> s(k)?.let { k to it } }.toMap())
        }
    }

    private fun write(work: (SQLiteDatabase) -> Unit) {
        io.execute {
            try { work(writableDatabase) } catch (e: Exception) { android.util.Log.e("DashLogger", "write failed", e) }
        }
    }

    override fun offer(startedMs: Long, lastSeenMs: Long, endedMs: Long?, endReason: String?, offer: Offer) {
        val offset = TimeZone.getDefault().getOffset(startedMs) / 60_000
        write { db ->
            val key = ContentValues().apply {
                put("started_ms", startedMs); put("utc_offset_min", offset); put("last_seen_ms", lastSeenMs)
            }
            db.insertWithOnConflict("offers", null, key, SQLiteDatabase.CONFLICT_IGNORE)
            val v = ContentValues().apply {
                put("last_seen_ms", lastSeenMs)
                put("ended_ms", endedMs)
                put("end_reason", endReason)
                put("dd_offer_id", offer.ddOfferId)
                put("pay_cents", offer.payCents)
                put("miles", offer.miles)
                put("store", offer.store)
                put("store_count", offer.stores)
                put("deliver_by", offer.deliverBy)
                put("may_pay_more", if (offer.mayPayMore) 1 else 0)
                put("platinum", if (offer.platinum) 1 else 0)
                put("found_by", offer.foundBy)
                put("store_address", offer.storeAddress)
                put("stops", offer.stops)
                put("minutes", offer.minutes)
                put("tips_included", if (offer.tipsIncluded) 1 else 0)
                put("countdown_start", offer.countdownStart)
                put("seconds_left", offer.secondsLeft)
                put("decline_prompts", offer.declinePrompts)
                put("decline_note", offer.declineNote)
                put("acceptance_rate", offer.acceptanceRate)
                put("outcome_guess", offer.outcomeGuess)
                put("paused_store", if (offer.pausedStore) 1 else 0)
                put("pins", offer.pins.joinToString(" + ").ifEmpty { null })
                put("offered_items", offer.itemCount)
                put("badge", offer.badge)
                put("returned_from_ms", offer.returnedFrom)
                put("returned_why", offer.returnedWhy)
                put("idle_since_ms", offer.idleSince)
                put("idle_from", offer.idleFrom)
                put("zone_wait", offer.zoneWait); put("map_labels", offer.mapLabels.joinToString("; ").ifEmpty { null })
            }
            db.update("offers", v, "started_ms = ?", arrayOf(startedMs.toString()))
        }
    }

    override fun screen(atMs: Long, offerStartedMs: Long, kind: String, nodes: List<Node>) = write { db ->
        val idCheck = Format.isIdCheck(nodes)
        val type = Catalog.name(nodes)
        val mayShowId = !idCheck && Format.mayShowId(nodes)
        db.insert("screens", null, ContentValues().apply {
            put("at_ms", atMs); put("offer_started_ms", offerStartedMs); put("type", type)
            put("kind", kind + if (idCheck) "_id_check_text_withheld" else if (mayShowId) "_numbers_hidden" else "")
            put("nodes", Format.json(if (idCheck) Format.withoutText(nodes) else if (mayShowId) Format.hideNumbers(nodes) else nodes))
        })
        db.execSQL("INSERT OR IGNORE INTO screen_types (name, first_ms, last_ms, count) VALUES (?, ?, ?, 0)", arrayOf(type, atMs, atMs))
        db.execSQL("UPDATE screen_types SET count = count + 1, last_ms = ? WHERE name = ?", arrayOf(atMs, type))
    }

    override fun click(atMs: Long, offerStartedMs: Long, node: Node) = write { db ->
        db.insert("clicks", null, ContentValues().apply {
            put("at_ms", atMs); put("offer_started_ms", offerStartedMs)
            put("view_id", node.id); put("label", node.label); put("class", node.cls)
        })
    }

    override fun stop(stop: Stop) {
        val offset = TimeZone.getDefault().getOffset(stop.id) / 60_000
        write { db ->
            db.insertWithOnConflict("stops", null, ContentValues().apply {
                put("id", stop.id); put("utc_offset_min", offset); put("kind", stop.kind)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            val drop = stop.kind == "dropoff"
            db.update("stops", ContentValues().apply {
                put("offer_started_ms", stop.offerStartedMs)
                put("pickup_id", stop.pickupId)
                put("store", if (drop) null else stop.name)
                put("street", stop.street)
                put("unit", stop.unit)
                put("building", stop.building)
                put("city", stop.city)
                put("customer_id", if (drop) Places.customerId(secret, stop) else null)
                put("building_id", Places.buildingId(secret, stop))
                put("due", stop.due)
                put("near_ms", stop.nearMs)
                put("arrived_ms", stop.arrivedMs)
                put("arrived_by", stop.arrivedBy)
                put("started_ms", stop.startedMs)
                put("done_ms", stop.doneMs)
                put("status", stop.status)
                put("item_count", stop.itemCount)
                put("handoff", stop.handoff)
                put("calls", stop.calls)
                put("texts", stop.texts)
                put("customer_hint", stop.hint)
                put("store_alert", stop.alert)
                put("unassigned_ms", stop.unassignedMs)
                put("unassign_issue", stop.unassignIssue)
                put("unassign_reason", stop.unassignReason)
                put("completion_protected", stop.completionProtected?.let { if (it) 1 else 0 })
                put("priority", if (stop.priority) 1 else 0)
            }, "id = ?", arrayOf(stop.id.toString()))
            if (drop && stop.name != null) person(db, stop.id, stop.name)
            if (stop.instructions != null || stop.code != null) db.insertWithOnConflict("notes", null, ContentValues().apply {
                put("stop_id", stop.id); put("instructions", stop.instructions); put("code", stop.code)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun person(db: SQLiteDatabase, stopId: Long, name: String) {
        db.insertWithOnConflict("people", null, ContentValues().apply { put("stop_id", stopId); put("name", name) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** [key] is the pickup, or the offer itself when the list was opened before accepting. A pickup can hold orders for several customers. */
    override fun items(key: Long, offerStartedMs: Long, customer: String?, items: List<Item>) = write { db ->
        val known = HashMap<String?, Int>()
        db.rawQuery("SELECT name, part FROM parts WHERE stop_id = ?", arrayOf(key.toString())).use { c -> while (c.moveToNext()) known[c.getString(0)] = c.getInt(1) }
        val part = known[customer] ?: if (customer == null) 0 else known.size
        if (customer != null) db.insertWithOnConflict("parts", null, ContentValues().apply { put("stop_id", key); put("part", part); put("name", customer) }, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("DELETE FROM items WHERE stop_id = ? AND part = ?", arrayOf(key, part))
        for (i in items) db.insert("items", null, ContentValues().apply {
            put("stop_id", key); put("offer_started_ms", offerStartedMs); put("name", i.name); put("count", i.count); put("note", i.note); put("request", i.request); put("part", part)
        })
        if (customer != null && part == 0) person(db, key, customer)
    }

    override fun signal(signal: Signal) = write { db ->
        db.execSQL("INSERT OR REPLACE INTO signals VALUES (?, ?, ?, ?)", arrayOf<Any?>(signal.kind, signal.from, signal.to, signal.value))
    }

    override fun history(viewedMs: Long, tab: String, parts: List<List<PastOffer>>) = write { db ->
        db.execSQL("DELETE FROM past_offers WHERE viewed_ms = ? AND tab = ?", arrayOf<Any?>(viewedMs, tab))
        parts.forEachIndexed { p, rows -> rows.forEachIndexed { i, r ->
            db.execSQL("INSERT INTO past_offers VALUES (?, ?, ?, ?, ?, ?, ?)", arrayOf<Any?>(viewedMs, tab, p, i, r.store, r.day, r.result))
        } }
    }

    override fun message(atMs: Long, stopId: Long, who: String, support: Boolean, text: String) = write { db ->
        db.insertWithOnConflict("messages", null, ContentValues().apply {
            put("at_ms", atMs); put("stop_id", stopId); put("who", who); put("support", if (support) 1 else 0); put("text", text)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun finalPay(offerStartedMs: Long, pay: FinalPay) = write { db ->
        db.update("offers", ContentValues().apply {
            put("final_cents", pay.totalCents)
            pay.baseCents?.let { put("final_base_cents", it) }
            pay.peakCents?.let { put("final_peak_cents", it) }
            if (pay.baseCents != null) put("final_tip_cents", pay.totalCents - pay.baseCents - (pay.peakCents ?: 0))
        }, "started_ms = ?", arrayOf(offerStartedMs.toString()))
        if (pay.tips.isNotEmpty()) {
            db.delete("tips", "source = 'summary' AND offer_started_ms = ?", arrayOf(offerStartedMs.toString()))
            tips(db, "summary", offerStartedMs, null, null, pay.tips)
        }
    }

    private fun tips(db: SQLiteDatabase, source: String, offer: Long?, dash: String?, position: Int?, tips: List<Tip>) =
        tips.forEachIndexed { i, t -> db.insert("tips", null, ContentValues().apply {
            put("source", source); put("offer_started_ms", offer); put("dash", dash); put("position", position)
            put("line", i); put("store", t.store); put("cents", t.cents)
        }) }

    override fun earned(atMs: Long, page: DashPage, index: Int, row: Earned) = write { db ->
        val f = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
        val start = f.parse(page.date + " " + page.start)!!.time
        val end = f.parse(page.date + " " + page.end)!!.time.let { if (it < start) it + 86_400_000L else it }
        val first = ContentValues().apply {
            put("dash", page.key); put("position", index); put("first_total_cents", row.totalCents); put("first_seen_ms", atMs)
        }
        db.insertWithOnConflict("earnings", null, first, SQLiteDatabase.CONFLICT_IGNORE)
        val offer = offerFor(db, row, start, end)
        db.execSQL("UPDATE earnings SET dash_start_ms = ?, dash_end_ms = ?, title = ?, total_cents = ?, seen_ms = ?, " +
            "doordash_cents = COALESCE(?, doordash_cents), base_cents = COALESCE(?, base_cents), peak_cents = COALESCE(?, peak_cents), " +
            "tip_cents = COALESCE(?, tip_cents), offer_started_ms = COALESCE(?, offer_started_ms) WHERE dash = ? AND position = ?",
            arrayOf(start, end, row.title, row.totalCents, atMs, row.payCents, row.baseCents, row.peakCents, row.tipCents, offer, page.key, index))
        if (row.tips.isNotEmpty()) {
            db.execSQL("DELETE FROM tips WHERE source = 'earnings' AND dash = ? AND position = ?", arrayOf(page.key, index))
            tips(db, "earnings", offer, page.key, index, row.tips)
        }
        if (offer != null) db.update("offers", ContentValues().apply {
            put("final_cents", row.totalCents)
            row.baseCents?.let { put("final_base_cents", it) }
            row.peakCents?.let { put("final_peak_cents", it) }
            row.tipCents?.let { put("final_tip_cents", it) }
        }, "started_ms = ?", arrayOf(offer.toString()))
    }

    /** The logged offer this pay belongs to, only when exactly one accepted offer in that dash fits. */
    private fun offerFor(db: SQLiteDatabase, row: Earned, start: Long, end: Long): Long? {
        fun plain(s: String) = s.substringBefore(" (").substringBefore("(").lowercase().filter { it.isLetterOrDigit() }
        val stores = row.title.split(", ").map { plain(it) }.filter { it.length >= 3 }
        val fits = ArrayList<Long>()
        db.rawQuery("SELECT started_ms, store FROM offers WHERE started_ms BETWEEN ? AND ? AND outcome_guess IN ('accepted', 'likely_accepted') " +
            "AND started_ms NOT IN (${Schema.DROPPED})",
            arrayOf((start - 60_000).toString(), (end + 60_000).toString())).use { c ->
            while (c.moveToNext()) {
                val names = (c.getString(1) ?: "").split(" + ").map { plain(it) }.filter { it.length >= 3 }
                if (names.size == stores.size && names.isNotEmpty() && names.all { n -> stores.any { it.startsWith(n) || n.startsWith(it) } }) fits.add(c.getLong(0))
            }
        }
        return fits.singleOrNull()
    }

    private fun rows(sql: String, vararg args: String): List<Row> = readableDatabase.rawQuery(sql, arrayOf(*args)).use { c ->
        val out = ArrayList<Row>()
        while (c.moveToNext()) out.add((0 until c.columnCount).associate { c.getColumnName(it) to (if (c.isNull(it)) null else c.getString(it)) })
        out
    }

    /** Gathers everything saved about an offer, or about a delivery whose offer is unknown. */
    fun job(offerMs: Long, stopId: Long): Job? {
        val id = if (offerMs != 0L) offerMs else rows("SELECT offer_started_ms FROM stops WHERE id = ?", "$stopId").firstOrNull()?.get("offer_started_ms")?.toLongOrNull() ?: 0L
        val offer = rows("SELECT * FROM offers WHERE started_ms = ?", "$id").firstOrNull()
        val stops = if (offer != null) rows("SELECT * FROM stops WHERE offer_started_ms = ? ORDER BY id", "$id") else rows("SELECT * FROM stops WHERE id = ?", "$stopId")
        if (offer == null && stops.isEmpty()) return null
        val ids = stops.mapNotNull { it["id"] }
        val people = HashMap<String, String>(); val notes = HashMap<String, Row>(); val messages = ArrayList<Row>(); val visits = HashMap<String, Int>()
        for (s in ids) {
            rows("SELECT name FROM people WHERE stop_id = ?", s).firstOrNull()?.get("name")?.let { people[s] = it }
            rows("SELECT * FROM notes WHERE stop_id = ?", s).firstOrNull()?.let { notes[s] = it }
            messages += rows("SELECT * FROM messages WHERE stop_id = ? ORDER BY at_ms", s)
        }
        for (c in stops.mapNotNull { it["customer_id"] }.distinct())
            visits[c] = rows("SELECT COUNT(*) AS n FROM stops WHERE kind = 'dropoff' AND customer_id = ?", c)[0]["n"]!!.toInt()
        // Items opened before accepting belong to the offer; after pickup the store's own list replaces them.
        var items = ids.flatMap { rows("SELECT * FROM items WHERE stop_id = ? ORDER BY id", it) }
        val before = rows("SELECT * FROM items WHERE stop_id = ? ORDER BY id", "$id")
        if (items.isEmpty() && stops.isEmpty()) items = before
        val last = stops.filter { it["kind"] == "dropoff" }.mapNotNull { it["done_ms"]?.toLongOrNull() }.maxOrNull()
        return Job(offer, stops, people, notes, items, messages,
            rows("SELECT * FROM tips WHERE offer_started_ms = ? ORDER BY rowid", "$id"),
            rows("SELECT * FROM earnings WHERE offer_started_ms = ?", "$id").firstOrNull(),
            offer?.get("returned_from_ms")?.let { rows("SELECT * FROM offers WHERE started_ms = ?", it).firstOrNull() },
            last?.let { rows("SELECT started_ms FROM offers WHERE idle_since_ms = ? AND idle_from LIKE 'dropoff%' ORDER BY started_ms LIMIT 1", "$it").firstOrNull()?.get("started_ms")?.toLongOrNull() },
            offer?.get("ended_ms")?.toLongOrNull()?.let { a ->
                val b = if (stops.any { it["status"] == "open" }) null else stops.mapNotNull { (if (it["kind"] == "dropoff") it["done_ms"] else it["unassigned_ms"])?.toLongOrNull() }.maxOrNull()
                b?.let { trip(a, it) }
            },
            visits, count("SELECT id FROM screens", id, stops), count("SELECT id FROM clicks", id, stops),
            stops.mapNotNull { s -> atApartments(s["kind"], s["arrived_ms"]?.toLongOrNull(), s["done_ms"]?.toLongOrNull())?.let { s["id"]!! to it } }.toMap())
    }

    // Positions from GPSLogger.

    /** Files last written before this are of no use: nothing was logged yet. */
    fun gpsNeededFrom(): Long = (rows("SELECT MIN(started_ms) AS t FROM offers")[0]["t"]?.toLongOrNull() ?: System.currentTimeMillis()) - 6 * 3_600_000L

    /** How far into a file we have read, and its header line. */
    fun gpsPlace(name: String): Pair<Long, String?> =
        rows("SELECT place, header FROM gps_files WHERE name = ?", name).firstOrNull()?.let { it["place"]!!.toLong() to it["header"] } ?: (0L to null)

    /** Saves points and the reading place together, so nothing is lost or read twice. */
    fun addPoints(points: List<Point>, file: String, place: Long, header: String, readMs: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in points) db.execSQL("INSERT OR IGNORE INTO points (fix_ms, provider, lat, lon, accuracy, speed, bearing, altitude, read_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(p.ms, p.provider, p.lat, p.lon, p.accuracy, p.speed, p.bearing, p.altitude, readMs))
            for (p in points) if (p.charging != null) db.execSQL("UPDATE points SET charging = ? WHERE fix_ms = ? AND provider = ? AND charging IS NULL",
                arrayOf<Any?>(if (p.charging) 1 else 0, p.ms, p.provider))
            db.execSQL("INSERT OR REPLACE INTO gps_files VALUES (?, ?, ?)", arrayOf<Any?>(file, place, header))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** The offline map, or null until a map file is found. */
    val map: AreaMap? get() {
        if (!mapRead) { areaMap = rows("SELECT text FROM map_file").firstOrNull()?.get("text")?.let { AreaMap.read(it) }; mapRead = true }
        return areaMap
    }
    @Volatile private var areaMap: AreaMap? = null
    @Volatile private var mapRead = false

    /** Keeps a copy, so the map still works if the file goes away. False if it is not a map; the old one then stays. */
    fun setMap(text: String): Boolean {
        val m = AreaMap.read(text) ?: return false
        writableDatabase.execSQL("INSERT OR REPLACE INTO map_file VALUES (1, ?, ?)", arrayOf<Any?>(text, System.currentTimeMillis()))
        areaMap = m; mapRead = true
        return true
    }

    /** Whether a drop-off was at a mapped apartment building. Null without a map or a good position. */
    private fun atApartments(kind: String?, arrived: Long?, done: Long?): Boolean? {
        val m = map ?: return null
        if (kind != "dropoff" || arrived == null || done == null) return null
        // The middle of the best positions taken while you were there.
        val at = readableDatabase.rawQuery("SELECT lat, lon FROM points WHERE fix_ms BETWEEN ? AND ? AND provider != 'network' AND accuracy <= 20 ORDER BY accuracy LIMIT 15",
            arrayOf("$arrived", "$done")).use { c -> val out = ArrayList<Pair<Double, Double>>(); while (c.moveToNext()) out.add(c.getDouble(0) to c.getDouble(1)); out }
        if (at.size < 3) return null
        return m.atApartments(at.map { it.first }.sorted()[at.size / 2], at.map { it.second }.sorted()[at.size / 2])
    }

    fun trip(from: Long, to: Long): Trip {
        val points = readableDatabase.rawQuery("SELECT fix_ms, provider, lat, lon, accuracy, speed, charging FROM points WHERE fix_ms BETWEEN ? AND ? ORDER BY fix_ms", arrayOf("$from", "$to")).use { c ->
            val out = ArrayList<Point>()
            while (c.moveToNext()) out.add(Point(c.getLong(0), c.getString(1) ?: "", c.getDouble(2), c.getDouble(3), if (c.isNull(4)) null else c.getDouble(4),
                if (c.isNull(5)) null else c.getDouble(5), null, null, if (c.isNull(6)) null else c.getInt(6) == 1))
            out
        }
        val visits = rows("SELECT kind, arrived_ms, COALESCE(done_ms, unassigned_ms) AS left_ms FROM stops WHERE arrived_ms IS NOT NULL AND left_ms >= ? AND arrived_ms <= ?", "$from", "$to")
            .map { Visit(it["arrived_ms"]!!.toLong(), it["left_ms"]!!.toLong(), it["kind"] == "dropoff") }
        return Trip(Track.route(points, from, to), Moves.split(points, visits, from, to, map), map != null)
    }

    private class Window(val offer: Long, val from: Long, val to: Long, val row: Row?)

    /** Each accepted order, and the time between one order and the next. */
    private fun windows(): List<Window> {
        val out = ArrayList<Window>(); var end = 0L
        for (d in rows(Schema.DRIVES)) {
            val a = d["ended_ms"]!!.toLong(); val b = d["finished"]!!.toLong()
            if (end != 0L && a - end in 1..3 * 3_600_000L) out.add(Window(0, end, a, null))
            if (b > a) out.add(Window(d["started_ms"]!!.toLong(), a, b, d))
            end = Math.max(end, b)
        }
        return out
    }

    /** Whether the timeline was right, as marked by you. Kept to measure the labels against. */
    fun check(offerMs: Long): String? = rows("SELECT verdict FROM checks WHERE offer_started_ms = ?", "$offerMs").firstOrNull()?.get("verdict")
    fun setCheck(offerMs: Long, verdict: String?) = write { db ->
        if (verdict == null) db.delete("checks", "offer_started_ms = ?", arrayOf(offerMs.toString()))
        else db.execSQL("INSERT OR REPLACE INTO checks VALUES (?, ?, ?)", arrayOf<Any?>(offerMs, verdict, System.currentTimeMillis()))
    }

    fun deletePoints() = write { db -> db.delete("points", null, null) }

    private fun window(offerMs: Long, stops: List<Row>): Pair<Long, Long> {
        val from = if (offerMs != 0L) offerMs else stops.minOf { it["id"]!!.toLong() }
        val ended = rows("SELECT ended_ms FROM offers WHERE started_ms = ?", "$from").firstOrNull()?.get("ended_ms")?.toLongOrNull() ?: from
        val done = stops.flatMap { listOf(it["id"], it["arrived_ms"], it["done_ms"], it["unassigned_ms"]) }.mapNotNull { it?.toLongOrNull() }.maxOrNull()
        // After the last drop-off, the pay summary follows within a few seconds.
        return from to (done?.let { it + 20_000 } ?: ended)
    }

    private fun count(select: String, offerMs: Long, stops: List<Row>): Int {
        val (a, b) = window(offerMs, stops)
        return rows(select.replace("SELECT id", "SELECT COUNT(*) AS n") + " WHERE at_ms BETWEEN ? AND ?", "$a", "$b")[0]["n"]!!.toInt()
    }

    fun unusedText(offerMs: Long, stopId: Long, sections: List<Section>): List<Field> {
        val j = job(offerMs, stopId) ?: return emptyList()
        val (a, b) = window(j.offer?.get("started_ms")?.toLongOrNull() ?: 0L, j.stops)
        val seen = LinkedHashSet<Node>()
        for (r in rows("SELECT id FROM screens WHERE at_ms BETWEEN ? AND ? ORDER BY id", "$a", "$b"))
            for (n in nodes(rows("SELECT nodes FROM screens WHERE id = ?", r["id"]!!)[0]["nodes"] ?: "[]")) if (n.label.isNotEmpty()) seen.add(Node(n.id, n.label))
        return Detail.unused(seen.toList(), sections)
    }

    fun setDifficulty(stopId: Long, value: String?) = write { db ->
        db.update("stops", ContentValues().apply {
            put("difficulty", value)
            put("difficulty_marked_ms", if (value == null) null else System.currentTimeMillis())
        }, "id = ?", arrayOf(stopId.toString()))
    }

    fun recentDrops(limit: Int): List<DropRow> = readableDatabase.rawQuery(Schema.DROPS, arrayOf(limit.toString())).use { c ->
        val out = ArrayList<DropRow>()
        while (c.moveToNext()) out.add(DropRow(c.getLong(0), c.getString(1), c.getString(2),
            if (c.isNull(3) || c.isNull(4)) null else (c.getLong(4) - c.getLong(3)) / 1000, c.getString(5), c.getInt(7)))
        out
    }

    /** Notification or pop-up message text from the Dasher app. */
    fun notice(atMs: Long, kind: String, text: String) = write { db ->
        db.insert("notices", null, ContentValues().apply { put("at_ms", atMs); put("kind", kind); put("text", text) })
    }

    /** When logging started, stopped or lost sight of Dasher. */
    fun health(atMs: Long, event: String, detail: String? = null) = write { db ->
        db.insert("health", null, ContentValues().apply { put("at_ms", atMs); put("event", event); put("detail", detail) })
    }

    /** A catch-up queues its corrections as it runs, so wait for those too, or the old values would be read. */
    private fun afterWrites(work: () -> Unit) = io.execute { io.execute { work() } }

    /** Deliveries still underway, for a logger that has just restarted. */
    fun underway(ready: (List<Stop>, Map<Long, String>, Map<Long, Offer>) -> Unit) = afterWrites {
        val stops = ArrayList<Stop>(); val people = HashMap<Long, String>(); val offers = LinkedHashMap<Long, Offer>()
        try {
            for (r in rows("SELECT s.*, p.name AS person, n.instructions, n.code FROM stops s LEFT JOIN people p ON p.stop_id = s.id " +
                "LEFT JOIN notes n ON n.stop_id = s.id WHERE s.status = 'open' AND s.id > ? ORDER BY s.id", "${System.currentTimeMillis() - RESUME_MS}")) {
                val id = r["id"]!!.toLong()
                fun n(k: String) = r[k]?.toLongOrNull()
                r["person"]?.let { people[id] = it }
                stops.add(Stop(id, n("offer_started_ms"), r["kind"]!!, if (r["kind"] == "dropoff") r["person"] else r["store"], r["street"], r["city"], r["unit"], r["building"],
                    r["due"], n("near_ms"), n("arrived_ms"), r["arrived_by"], n("started_ms"), n("done_ms"), "open", n("item_count")?.toInt(), r["handoff"], r["instructions"], r["code"],
                    n("calls")?.toInt() ?: 0, n("texts")?.toInt() ?: 0, n("pickup_id"), r["priority"] == "1", r["customer_hint"], r["store_alert"]))
                n("offer_started_ms")?.let { o -> rows("SELECT * FROM offers WHERE started_ms = ?", "$o").firstOrNull()?.let {
                    offers[o] = Offer(payCents = it["pay_cents"]?.toIntOrNull(), store = it["store"], storeAddress = it["store_address"], outcomeGuess = "accepted") } }
            }
        } catch (e: Exception) { android.util.Log.e("DashLogger", "resume failed", e) }
        ready(stops, people, offers)
    }

    /** Works out the current dash from saved screens, for an overlay that has just started. */
    fun shiftSoFar(ready: (Shift?) -> Unit) = afterWrites {
        var found: Shift? = null
        try {
            val g = Glance()
            for (r in rows("SELECT id, at_ms FROM screens WHERE at_ms > ? AND type IN ('Waiting for offers', 'Delivery summary', 'Dash menu', 'Home') ORDER BY at_ms, id",
                "${System.currentTimeMillis() - 12 * 3_600_000L}"))
                g.frame(r["at_ms"]!!.toLong(), nodes(rows("SELECT nodes FROM screens WHERE id = ?", r["id"]!!)[0]["nodes"] ?: "[]"))
            found = g.shift
        } catch (e: Exception) { android.util.Log.e("DashLogger", "shift lookup failed", e) }
        ready(found)
    }

    /** Every kind of Dasher screen met so far, and the ones still to come. */
    fun screenTypes(): List<Section> {
        val when_ = SimpleDateFormat("EEE MMM d, h:mm a", Locale.US)
        val all = rows(Schema.TYPES)
        fun list(l: List<Row>) = l.map { Field(it["name"]!!.removePrefix(Catalog.NEW), "${it["count"]} saved, last ${when_.format(Date(it["last_ms"]!!.toLong()))}") }
        val (new, known) = all.partition { it["name"]!!.startsWith(Catalog.NEW) }
        return listOf(Section("Not recognized (${new.size})", list(new.sortedByDescending { it["last_ms"]!!.toLong() })), Section("Recognized (${known.size})", list(known)),
            Section("Not seen yet", (Catalog.names - known.map { it["name"]!! }.toSet()).map { Field(it, null) }))
    }

    fun setDecision(startedMs: Long, decision: String?) = write { db ->
        db.update("offers", ContentValues().apply {
            put("decision", decision)
            put("decision_marked_ms", if (decision == null) null else System.currentTimeMillis())
        }, "started_ms = ?", arrayOf(startedMs.toString()))
    }

    fun deleteScreens() = write { db ->
        db.delete("screens", null, null); db.delete("clicks", null, null); db.delete("notices", null, null); db.execSQL("VACUUM")
    }

    fun recentOffers(limit: Int): List<OfferRow> =
        readableDatabase.rawQuery(Schema.RECENT, arrayOf(limit.toString())).use { c ->
            val out = ArrayList<OfferRow>()
            while (c.moveToNext()) out.add(OfferRow(
                c.getLong(0), if (c.isNull(1)) null else c.getInt(1),
                if (c.isNull(2)) null else c.getDouble(2), c.getString(3), c.getString(4),
                if (c.isNull(5)) null else c.getInt(5), c.getString(6),
                if (c.isNull(7)) null else c.getInt(7), if (c.isNull(8)) null else c.getInt(8),
                if (c.isNull(9)) null else c.getInt(9), c.getInt(10) == 1,
            ))
            out
        }

    fun count(table: String): Long =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }

    /** Writes a zip holding the CSV files and screens.jsonl. */
    fun export(out: OutputStream) = ZipOutputStream(out).use { zip ->
        fun file(name: String, body: ((String) -> Unit) -> Unit) {
            zip.putNextEntry(ZipEntry(name))
            body { line -> zip.write((line + "\n").toByteArray(Charsets.UTF_8)) }
            zip.closeEntry()
        }
        file("offers.csv") { line ->
            line(Schema.OFFER_HEADER)
            each(Schema.OFFERS) { c ->
                val off = c.getInt(1)
                line(Format.csv(listOf(utc(c.getLong(0)), local(c.getLong(0), off)) +
                    (0 until c.columnCount).map { text(c, it) }))
            }
        }
        file("clicks.csv") { line ->
            line("at_utc,at_ms,offer_started_ms,view_id,label,class")
            each(Schema.CLICKS) { c -> line(Format.csv(listOf(utc(c.getLong(0))) + (0 until c.columnCount).map { text(c, it) })) }
        }
        file("stops.csv") { line ->
            line(Schema.STOP_HEADER)
            each(Schema.STOPS) { c ->
                fun at(name: String) = c.getColumnIndex(name).let { if (it < 0 || c.isNull(it)) null else c.getLong(it) }
                line(Format.csv(listOf(utc(c.getLong(0)), local(c.getLong(0), c.getInt(1))) + (0 until c.columnCount).map { text(c, it) } +
                    atApartments(c.getString(c.getColumnIndex("kind")), at("arrived_ms"), at("done_ms"))?.let { if (it) 1 else 0 }))
            }
        }
        for ((name, header, sql) in listOf(
            Triple("customers.csv", Schema.CUSTOMER_HEADER, Schema.CUSTOMERS),
            Triple("earnings.csv", Schema.EARNINGS.substringAfter("SELECT ").substringBefore(" FROM").replace(", ", ","), Schema.EARNINGS),
            Triple("tips.csv", "source,offer_started_ms,dash,position,store,cents", Schema.TIPS),
            Triple("screen_types.csv", "name,count,first_ms,last_ms", Schema.TYPES),
            Triple("items.csv", "stop_id,offer_started_ms,name,count,request,note,order_part,customer_id", Schema.ITEMS),
            Triple("signals.csv", "kind,from_ms,to_ms,value", Schema.SIGNALS),
            Triple("past_offers.csv", "viewed_ms,tab,part,position,store,day,result", Schema.PAST),
        )) file(name) { line ->
            line(header)
            each(sql) { c -> line(Format.csv((0 until c.columnCount).map { text(c, it) })) }
        }
        for ((name, header, sql) in listOf(
            Triple("messages.csv", "at_utc,at_ms,stop_id,who,support,text", Schema.MESSAGES),
            Triple("notices.csv", "at_utc,at_ms,kind,text", Schema.NOTICES),
            Triple("health.csv", "at_utc,at_ms,event,detail", Schema.HEALTH),
        )) file(name) { line ->
            line(header)
            each(sql) { c -> line(Format.csv(listOf(utc(c.getLong(0))) + (0 until c.columnCount).map { text(c, it) })) }
        }
        val moves = ArrayList<String>(); val lights = ArrayList<String>()
        file("drives.csv") { line ->
            line("kind,offer_started_ms,from_ms,to_ms,miles_driven,miles_on_foot,miles_unsure,minutes_driving,minutes_on_foot,minutes_waiting,minutes_unsure," +
                "share_recorded,miles_estimated,minutes_taken,minutes_estimated,pay_offered_cents,pay_final_cents,your_check,light_stops,minutes_at_lights")
            fun f(v: Double?) = v?.let { String.format(Locale.US, "%.2f", it) }
            for (w in windows()) {
                val t = trip(w.from, w.to); val s = t.split; val offer = w.offer.takeIf { it != 0L }
                fun min(d: Doing) = f(s?.let { it.ms(d) / 60_000.0 })
                line(Format.csv(listOf(if (offer == null) "between" else "order", offer, w.from, w.to, f(s?.miles(Doing.DRIVING)), f(s?.miles(Doing.ON_FOOT)), f(s?.miles(Doing.UNSURE)),
                    min(Doing.DRIVING), min(Doing.ON_FOOT), min(Doing.WAITING), min(Doing.UNSURE), f(t.route?.covered), w.row?.get("miles"),
                    f((w.to - w.from) / 60_000.0), w.row?.get("minutes"), w.row?.get("pay_cents"), w.row?.get("final_cents"), offer?.let { check(it) }, s?.takeIf { t.mapped }?.lights?.size, f(s?.takeIf { t.mapped }?.let { it.lights.sumOf { l -> l.seconds } / 60.0 }))))
                s?.lights?.forEach { lights.add(Format.csv(listOf(it.from, it.seconds, it.light, offer))) }
                s?.moves?.forEach { moves.add(Format.csv(listOf(it.from, it.to, it.doing.word, Math.round(it.meters), offer))) }
            }
        }
        file("lights.csv") { line -> line("from_ms,seconds,light,offer_started_ms"); lights.forEach(line) }
        file("moves.csv") { line -> line("from_ms,to_ms,doing,meters,offer_started_ms"); moves.forEach(line) }
        file("locations.csv") { line ->
            line("fix_utc,fix_ms,provider,lat,lon,accuracy,speed,bearing,altitude,charging,read_ms")
            each(Schema.POINTS) { c -> line(Format.csv(listOf(utc(c.getLong(0))) + (0 until c.columnCount).map { text(c, it) })) }
        }
        file("screens.jsonl") { line ->
            // Read one at a time: a single long screen could overflow a shared cursor.
            val ids = ArrayList<Long>()
            each("SELECT id FROM screens ORDER BY id") { ids.add(it.getLong(0)) }
            for (id in ids) readableDatabase.rawQuery(Schema.SCREEN, arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) line("{\"at_utc\":\"${utc(c.getLong(0))}\",\"at_ms\":${c.getLong(0)}," +
                    "\"offer_started_ms\":${c.getString(1)},\"kind\":\"${c.getString(2)}\",\"type\":${Format.quote(c.getString(4) ?: "")},\"nodes\":${c.getString(3)}}")
            }
        }
    }

    /** Android shortens decimals to 6 digits when they are read as text, which moves a position by up to 10 meters. */
    private fun text(c: Cursor, i: Int): String? = if (c.getType(i) == Cursor.FIELD_TYPE_FLOAT) c.getDouble(i).toString() else c.getString(i)

    private fun each(sql: String, row: (Cursor) -> Unit) =
        readableDatabase.rawQuery(sql, null).use { c -> while (c.moveToNext()) row(c) }

    private fun utc(ms: Long) = fmt("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", TimeZone.getTimeZone("UTC"), ms)
    private fun local(ms: Long, offsetMin: Int): String =
        fmt("yyyy-MM-dd HH:mm:ss", TimeZone.getTimeZone("UTC"), ms + offsetMin * 60_000L)
    private fun fmt(p: String, z: TimeZone, ms: Long) =
        SimpleDateFormat(p, Locale.US).apply { timeZone = z }.format(Date(ms))

    companion object {
        private const val RESUME_MS = 3 * 3_600_000L
        /** Raise this when the reader improves, so saved screens are read again. */
        private const val READER = 10
        @Volatile private var instance: Store? = null
        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(context.applicationContext).also { instance = it }
        }
    }
}
