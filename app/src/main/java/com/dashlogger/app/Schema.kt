package com.dashlogger.app

object Schema {
    /** Added in 0.2. */
    val V2 = listOf(
        "CREATE TABLE notices (id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL, kind TEXT NOT NULL, text TEXT)",
        "CREATE TABLE health (id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL, event TEXT NOT NULL, detail TEXT)",
    )
    /** Added in 0.3. */
    val V3 = listOf(
        "store_address TEXT", "stops INTEGER", "minutes INTEGER", "tips_included INTEGER", "countdown_start INTEGER",
        "seconds_left INTEGER", "decline_prompts INTEGER", "decline_note TEXT", "acceptance_rate TEXT", "outcome_guess TEXT",
    ).map { "ALTER TABLE offers ADD COLUMN $it" }
    /** Added in 0.4. Names, notes and messages sit in their own tables so they can be masked later. */
    val V5 = listOf(
        "pins TEXT", "offered_items INTEGER", "badge TEXT", "returned_from_ms INTEGER", "returned_why TEXT", "idle_since_ms INTEGER",
        "idle_from TEXT", "zone_wait TEXT", "final_cents INTEGER", "final_base_cents INTEGER", "final_peak_cents INTEGER",
    ).map { "ALTER TABLE offers ADD COLUMN $it" } + listOf(
        """CREATE TABLE stops (
            id INTEGER PRIMARY KEY, utc_offset_min INTEGER NOT NULL, offer_started_ms INTEGER, pickup_id INTEGER,
            kind TEXT NOT NULL, store TEXT, street TEXT, unit TEXT, building TEXT, city TEXT, customer_id TEXT, building_id TEXT,
            due TEXT, near_ms INTEGER, arrived_ms INTEGER, arrived_by TEXT, started_ms INTEGER, done_ms INTEGER, status TEXT,
            item_count INTEGER, handoff TEXT, calls INTEGER, texts INTEGER, difficulty TEXT, difficulty_marked_ms INTEGER)""",
        "CREATE TABLE people (stop_id INTEGER PRIMARY KEY, name TEXT)",
        "CREATE TABLE notes (stop_id INTEGER PRIMARY KEY, instructions TEXT, code TEXT)",
        "CREATE TABLE items (id INTEGER PRIMARY KEY AUTOINCREMENT, stop_id INTEGER, offer_started_ms INTEGER, name TEXT, count INTEGER, note TEXT)",
        "CREATE TABLE messages (at_ms INTEGER, stop_id INTEGER, who TEXT, support INTEGER, text TEXT, UNIQUE (stop_id, who, text))",
    )
    /** Added in 0.4.1. */
    val V6 = listOf("ALTER TABLE items ADD COLUMN request TEXT", "ALTER TABLE stops ADD COLUMN priority INTEGER")
    /** Added in 0.4.2. */
    val V7 = listOf(
        "ALTER TABLE offers ADD COLUMN final_tip_cents INTEGER",
        """CREATE TABLE earnings (
            dash TEXT NOT NULL, position INTEGER NOT NULL, dash_start_ms INTEGER, dash_end_ms INTEGER, title TEXT, total_cents INTEGER,
            first_total_cents INTEGER, doordash_cents INTEGER, base_cents INTEGER, peak_cents INTEGER, tip_cents INTEGER,
            offer_started_ms INTEGER, first_seen_ms INTEGER, seen_ms INTEGER, PRIMARY KEY (dash, position))""",
        "CREATE TABLE tips (source TEXT NOT NULL, offer_started_ms INTEGER, dash TEXT, position INTEGER, line INTEGER, store TEXT, cents INTEGER)",
    )
    /** Added in 0.4.3. */
    val V8 = listOf("ALTER TABLE stops ADD COLUMN customer_hint TEXT")
    /** Added in 0.5. */
    val V9 = listOf(
        "ALTER TABLE stops ADD COLUMN unassigned_ms INTEGER", "ALTER TABLE stops ADD COLUMN unassign_issue TEXT",
        "ALTER TABLE stops ADD COLUMN unassign_reason TEXT", "ALTER TABLE stops ADD COLUMN completion_protected INTEGER",
        "ALTER TABLE stops ADD COLUMN store_alert TEXT", "ALTER TABLE offers ADD COLUMN paused_store INTEGER",
        "ALTER TABLE screens ADD COLUMN type TEXT",
        "CREATE TABLE screen_types (name TEXT PRIMARY KEY, first_ms INTEGER NOT NULL, last_ms INTEGER NOT NULL, count INTEGER NOT NULL)",
    )
    /** Added in 0.7: positions read from GPSLogger. */
    val V10 = listOf(
        "CREATE TABLE points (fix_ms INTEGER NOT NULL, provider TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, accuracy REAL, speed REAL, " +
            "bearing REAL, altitude REAL, read_ms INTEGER NOT NULL, PRIMARY KEY (fix_ms, provider)) WITHOUT ROWID",
        "CREATE TABLE gps_files (name TEXT PRIMARY KEY, place INTEGER NOT NULL, header TEXT NOT NULL)",
    )
    /** Added in 0.8. Files are read again to fill in charging. */
    val V11 = listOf(
        "ALTER TABLE points ADD COLUMN charging INTEGER", "DELETE FROM gps_files",
        "CREATE TABLE checks (offer_started_ms INTEGER PRIMARY KEY, verdict TEXT NOT NULL, marked_ms INTEGER NOT NULL)",
    )
    /** Added in 0.10: items per customer, demand over time, and the offer history from Ratings. */
    val V12 = listOf(
        "ALTER TABLE items ADD COLUMN part INTEGER NOT NULL DEFAULT 0",
        "CREATE TABLE parts (stop_id INTEGER NOT NULL, part INTEGER NOT NULL, name TEXT, PRIMARY KEY (stop_id, part))",
        "ALTER TABLE offers ADD COLUMN map_labels TEXT",
        "CREATE TABLE signals (kind TEXT NOT NULL, from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, value TEXT NOT NULL, PRIMARY KEY (kind, from_ms))",
        "CREATE TABLE past_offers (viewed_ms INTEGER NOT NULL, tab TEXT NOT NULL, part INTEGER NOT NULL, position INTEGER NOT NULL, " +
            "store TEXT, day TEXT, result TEXT, PRIMARY KEY (viewed_ms, tab, part, position))",
        // The offline map, read from a file in GPSLogger's folder.
        "CREATE TABLE map_file (id INTEGER PRIMARY KEY, text TEXT NOT NULL, loaded_ms INTEGER NOT NULL)",
    )
    const val SIGNALS = "SELECT kind, from_ms, to_ms, value FROM signals ORDER BY from_ms, kind"
    const val PAST = "SELECT viewed_ms, tab, part, position, store, day, result FROM past_offers ORDER BY viewed_ms, tab, part, position"
    const val POINTS = "SELECT fix_ms, provider, lat, lon, accuracy, speed, bearing, altitude, charging, read_ms FROM points ORDER BY fix_ms"
    /** Offers you accepted, from accepting until the last drop-off or being unassigned. */
    const val DRIVES = "SELECT o.started_ms, o.ended_ms, MAX(COALESCE(s.done_ms, s.unassigned_ms)) AS finished, o.miles, o.minutes, o.pay_cents, o.final_cents FROM offers o " +
        "JOIN stops s ON s.offer_started_ms = o.started_ms WHERE o.ended_ms IS NOT NULL AND (s.kind = 'dropoff' AND s.done_ms IS NOT NULL OR s.unassigned_ms IS NOT NULL) " +
        "GROUP BY o.started_ms ORDER BY o.started_ms"
    /** Offers you were unassigned from completely. */
    const val DROPPED = "SELECT offer_started_ms FROM stops WHERE offer_started_ms IS NOT NULL GROUP BY offer_started_ms " +
        "HAVING SUM(status = 'unassigned') > 0 AND SUM(status = 'done') = 0"
    const val TYPES = "SELECT name, count, first_ms, last_ms FROM screen_types ORDER BY name"
    val CREATE = listOf(
        """CREATE TABLE offers (
            started_ms INTEGER PRIMARY KEY, utc_offset_min INTEGER NOT NULL,
            last_seen_ms INTEGER NOT NULL, ended_ms INTEGER, end_reason TEXT,
            dd_offer_id TEXT, pay_cents INTEGER, miles REAL, store TEXT, store_count INTEGER,
            deliver_by TEXT, may_pay_more INTEGER, platinum INTEGER, found_by TEXT,
            decision TEXT, decision_marked_ms INTEGER)""",
        """CREATE TABLE screens (
            id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL,
            offer_started_ms INTEGER NOT NULL, kind TEXT NOT NULL, nodes TEXT NOT NULL)""",
        """CREATE TABLE clicks (
            id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL,
            offer_started_ms INTEGER NOT NULL, view_id TEXT, label TEXT, class TEXT)""",
    )
    const val RECENT = "SELECT o.started_ms, o.pay_cents, o.miles, o.store, o.decision, o.minutes, o.outcome_guess, o.final_cents, " +
        "o.final_tip_cents, " +
        "(SELECT p.pay_cents FROM offers p WHERE p.started_ms = o.returned_from_ms), o.started_ms IN ($DROPPED) FROM offers o ORDER BY o.started_ms DESC LIMIT ?"
    const val DROPS = "SELECT id, street, unit, arrived_ms, done_ms, difficulty, customer_id, " +
        "(SELECT COUNT(*) FROM stops x WHERE x.customer_id = s.customer_id AND x.kind = 'dropoff') " +
        "FROM stops s WHERE kind = 'dropoff' ORDER BY id DESC LIMIT ?"
    private const val STOP_COLS = "s.id,s.utc_offset_min,s.offer_started_ms,s.pickup_id,s.kind,s.store,s.customer_id,s.building_id," +
        "s.street,s.unit,s.building,s.city,s.due,s.near_ms,s.arrived_ms,s.arrived_by,s.started_ms,s.done_ms,s.status," +
        "s.item_count,s.handoff,s.calls,s.texts,s.priority,s.customer_hint,s.unassigned_ms,s.unassign_issue,s.unassign_reason,s.completion_protected,s.store_alert,s.difficulty"
    const val STOPS = "SELECT $STOP_COLS, (s.done_ms - s.arrived_ms) / 1000, p.name, n.instructions, n.code FROM stops s " +
        "LEFT JOIN people p ON p.stop_id = s.id LEFT JOIN notes n ON n.stop_id = s.id ORDER BY s.id"
    val STOP_HEADER = "first_seen_utc,first_seen_local," + STOP_COLS.replace("s.", "") + ",seconds_at_stop,customer_name,instructions,code,at_apartments"
    const val ITEMS = "SELECT i.stop_id, i.offer_started_ms, i.name, i.count, i.request, i.note, i.part, " +
        "(SELECT s.customer_id FROM stops s JOIN people q ON q.stop_id = s.id JOIN parts p ON p.stop_id = i.stop_id AND p.part = i.part " +
        "WHERE s.pickup_id = i.stop_id AND q.name = p.name LIMIT 1) FROM items i ORDER BY i.id"
    const val EARNINGS = "SELECT dash, position, dash_start_ms, dash_end_ms, title, total_cents, first_total_cents, doordash_cents, base_cents, " +
        "peak_cents, tip_cents, offer_started_ms, first_seen_ms, seen_ms FROM earnings ORDER BY dash_start_ms, position"
    const val TIPS = "SELECT source, offer_started_ms, dash, position, store, cents FROM tips ORDER BY rowid"
    const val MESSAGES = "SELECT at_ms, stop_id, who, support, text FROM messages ORDER BY at_ms"
    const val CUSTOMERS = "SELECT customer_id, building_id, street, unit, city, COUNT(*), " +
        "ROUND(AVG(CASE WHEN status = 'done' THEN (done_ms - arrived_ms) / 1000.0 END)), " +
        "SUM(difficulty = 'easy'), SUM(difficulty = 'normal'), SUM(difficulty = 'hard'), MAX(id) " +
        "FROM stops WHERE kind = 'dropoff' AND customer_id IS NOT NULL GROUP BY customer_id ORDER BY 6 DESC"
    const val CUSTOMER_HEADER = "customer_id,building_id,street,unit,city,visits,average_seconds_at_stop,easy,normal,hard,last_visit_ms"
    private const val COLS = "started_ms,utc_offset_min,last_seen_ms,ended_ms,end_reason,dd_offer_id,pay_cents,miles," +
        "store,store_count,deliver_by,may_pay_more,platinum,found_by,decision,decision_marked_ms," +
        "store_address,stops,minutes,tips_included,countdown_start,seconds_left,decline_prompts,decline_note,acceptance_rate,outcome_guess," +
        "pins,offered_items,badge,returned_from_ms,returned_why,idle_since_ms,idle_from,zone_wait,final_cents,final_base_cents,final_peak_cents,final_tip_cents,paused_store,map_labels"
    const val OFFERS = "SELECT $COLS FROM offers ORDER BY started_ms"
    const val OFFER_HEADER = "started_utc,started_local,$COLS"
    const val CLICKS = "SELECT at_ms, NULLIF(offer_started_ms, 0), view_id, label, class FROM clicks ORDER BY id"
    const val NOTICES = "SELECT at_ms, kind, text FROM notices ORDER BY id"
    const val HEALTH = "SELECT at_ms, event, detail FROM health ORDER BY at_ms, id"
    const val SCREEN = "SELECT at_ms, NULLIF(offer_started_ms, 0), kind, nodes, type FROM screens WHERE id = ?"
}
