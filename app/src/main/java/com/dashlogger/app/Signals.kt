package com.dashlogger.app

/** Something Dasher showed for a while, such as "zone_wait" = "2-12" minutes. */
data class Signal(val kind: String, val from: Long, val to: Long, val value: String)

/** Follows what Dasher says about demand: the zone wait, where to wait, and peak pay. */
class Signals(private val sink: Sink) {
    private class Span(val from: Long, var to: Long, val value: String, var saved: Long)
    private val open = HashMap<String, Span>()

    fun frame(now: Long, nodes: List<Node>) { for ((kind, value) in read(nodes)) see(now, kind, value) }

    private fun see(now: Long, kind: String, value: String) {
        val s = open[kind]
        if (s != null && s.value == value && now - s.to <= GAP_MS) {
            s.to = now
            if (now - s.saved >= SAVE_MS) { s.saved = now; sink.signal(Signal(kind, s.from, now, value)) }
            return
        }
        if (s != null && s.to > s.saved) sink.signal(Signal(kind, s.from, s.to, s.value))
        open[kind] = Span(now, now, value, now)
        sink.signal(Signal(kind, now, now, value))
    }

    companion object {
        private const val GAP_MS = 180_000L
        private const val SAVE_MS = 15_000L
        private val WAIT = Regex("""^(?:\[icon] )?(\d+)\s*-\s*(\d+) min$""")
        private val PER_ORDER = Regex("""^\+(\$[\d.]+)/order until (.+)$""")
        private val ADDED = Regex("""^(\$[\d.]+) added to every delivery$""")
        private const val NEAR = "You're more likely to get offers at the hotspot near "

        fun read(nodes: List<Node>): Map<String, String> {
            val ls = nodes.map { it.label.replace('\u2019', '\'') }.filter { it.isNotEmpty() }
            val out = LinkedHashMap<String, String>()
            val z = ls.indexOf("Zone offer wait")
            if (z >= 0) ls.getOrNull(z + 1)?.let { WAIT.find(it) }?.let { out["zone_wait"] = it.groupValues[1] + "-" + it.groupValues[2] }
            for (l in ls) when {
                l.startsWith("You're in a good place to wait") -> out["place"] = "good"
                l.startsWith(NEAR) -> out["place"] = "hotspot near " + l.removePrefix(NEAR)
                l.startsWith("You're more likely to get offers at hotspots") -> out["place"] = "hotspots are elsewhere"
                l.contains("busy in your area") || l.contains(" rush is ") -> out["busy"] = l
            }
            for ((i, l) in ls.withIndex()) {
                PER_ORDER.find(l)?.let { out["peak_pay"] = it.groupValues[1] + " until " + it.groupValues[2] }
            }
            // Each running promo is a time such as "Now - 4:59am • Peak Pay", then its amount. Later ones start with another day or time.
            val promos = ArrayList<String>(); var time = ""
            for (l in ls) {
                if (l.endsWith("Peak Pay")) time = l
                ADDED.find(l)?.let { m ->
                    if (time.startsWith("Now")) promos.add(m.groupValues[1] + " until " + time.substringBefore(" \u2022").removePrefix("Now - ").removePrefix("Today, "))
                    time = ""
                }
            }
            if (promos.isNotEmpty()) out["peak_pay_promos"] = promos.joinToString(" + ")
            return out
        }
    }
}

/** A line in Ratings > offer history. */
data class PastOffer(val store: String, val day: String, val result: String)

/**
 * Pieces together the offer history as it scrolls by. Each tab (All, Accepted, Declined, Excluded) is its own list, newest first.
 * Parts that never overlapped on screen stay apart, because something may be missing between them.
 */
class History(private val sink: Sink) {
    private var viewed = 0L
    private var last = 0L
    private val tabs = HashMap<String, List<List<PastOffer>>>()

    fun frame(now: Long, nodes: List<Node>) {
        val rows = read(nodes)
        if (rows.isEmpty()) return
        val tab = tab(nodes) ?: return
        if (now - last > SESSION_MS) { viewed = now; tabs.clear() }
        last = now
        val had = tabs[tab] ?: emptyList()
        val have = join(had, rows)
        if (have != had) { tabs[tab] = have; sink.history(viewed, tab, have) }
    }

    companion object {
        private const val SESSION_MS = 600_000L
        private val LINE = Regex("""^([A-Z][a-z]{2} \d{1,2}) \u2022 (Accepted|Declined|Timed out|Heavy or oversized|Excluded.*)$""")
        private val TABS = listOf("All", "Accepted", "Declined", "Excluded")

        fun read(nodes: List<Node>): List<PastOffer> {
            val ls = nodes.map { it.label }.filter { it.isNotEmpty() }
            // A line whose store has scrolled out of view is skipped.
            return ls.zipWithNext().mapNotNull { (store, line) ->
                LINE.find(line)?.takeIf { !LINE.matches(store) }?.let { PastOffer(store, it.groupValues[1], it.groupValues[2]) }
            }
        }

        /** The chosen tab, if Dasher says which. */
        fun tab(nodes: List<Node>): String? {
            if (nodes.none { it.label == "Last 100 offers" }) return null
            val on = nodes.indices.filter { nodes[it].extra["state"] == "Selected" || nodes[it].extra["selected"] == "true" || nodes[it].extra["checked"] == "true" }
            for (i in on) nodes.drop(i).take(3).firstOrNull { it.label in TABS }?.let { return it.label }
            return null
        }

        fun join(parts: List<List<PastOffer>>, seen: List<PastOffer>): List<List<PastOffer>> {
            var now = seen; val rest = parts.toMutableList(); var again = true
            while (again) {
                again = false
                for (p in rest) { val m = merge(p, now) ?: continue; now = m; rest.remove(p); again = true; break }
            }
            return rest + listOf(now)
        }

        private fun merge(a: List<PastOffer>, b: List<PastOffer>): List<PastOffer>? {
            if (holds(a, b)) return a
            if (holds(b, a)) return b
            for (n in minOf(a.size, b.size) - 1 downTo 2) {
                // Two of the same line in a row prove nothing.
                if (a.takeLast(n) == b.take(n) && b.take(n).distinct().size > 1) return a + b.drop(n)
                if (b.takeLast(n) == a.take(n) && a.take(n).distinct().size > 1) return b + a.drop(n)
            }
            return null
        }
        private fun holds(a: List<PastOffer>, b: List<PastOffer>) = b.size <= a.size && (0..a.size - b.size).any { a.subList(it, it + b.size) == b }
    }
}
