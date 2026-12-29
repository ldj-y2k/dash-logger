package com.dashlogger.app

/** One offer on a finished dash's page in Earnings. Null means that part was not opened. */
data class Earned(
    val title: String, val totalCents: Int, val payCents: Int? = null, val baseCents: Int? = null, val peakCents: Int? = null,
    val tipCents: Int? = null, val tips: List<Tip> = emptyList(),
)

data class Tip(val store: String, val cents: Int)
data class DashPage(val date: String, val start: String, val end: String) { val key get() = "$date $start-$end" }

/** Reads the per-offer pay and tips on a dash's page. It only fills in what you open and scroll past. */
class Earnings(private val sink: Sink) {
    private var page: DashPage? = null
    private val rows = HashMap<String, MutableList<Earned>>()

    fun frame(now: Long, nodes: List<Node>) {
        val ls = nodes.map { it.label }.filter { it.isNotEmpty() }
        val date = ls.lastOrNull { DATE.matches(it) } ?: return
        fun after(t: String) = ls.indexOf(t).takeIf { it >= 0 }?.let { ls.getOrNull(it + 1) }
        val start = after("Start Time"); val end = after("End Time")
        if (start != null && end != null && CLOCK.matches(start) && CLOCK.matches(end)) page = DashPage(date, start, end)
        val p = page?.takeIf { it.date == date && (end == null || it.end == end) } ?: return
        val h = ls.indexOfFirst { COUNT.matches(it) }
        val seen = parse(if (h >= 0) ls.drop(h + 1) else ls)
        if (seen.isEmpty()) return
        val have = rows.getOrPut(p.key) { ArrayList() }
        val whole = h >= 0 && COUNT.find(ls[h])!!.groupValues[1].toInt() == seen.size
        if (whole) {
            // Every offer is in view, so the order is certain. Keep details opened earlier.
            val old = have.toMutableList()
            have.clear()
            for (s in seen) {
                val o = old.firstOrNull { it.title == s.title && it.totalCents == s.totalCents }
                if (o != null) old.remove(o)
                have.add(if (o == null) s else merge(o, s))
            }
            have.forEachIndexed { i, e -> sink.earned(now, p, i, e) }
        } else for (s in seen) {
            val same = have.indices.filter { have[it].title == s.title && have[it].totalCents == s.totalCents }
            if (same.size != 1) continue // Two identical offers cannot be told apart while scrolled.
            val m = merge(have[same[0]], s)
            if (m != have[same[0]]) { have[same[0]] = m; sink.earned(now, p, same[0], m) }
        }
    }

    private fun merge(a: Earned, b: Earned) = b.copy(payCents = b.payCents ?: a.payCents, baseCents = b.baseCents ?: a.baseCents,
        peakCents = b.peakCents ?: a.peakCents, tipCents = b.tipCents ?: a.tipCents, tips = if (b.tips.size >= a.tips.size) b.tips else a.tips)

    companion object {
        private val DATE = Regex("""^[A-Z][a-z]{2} \d{1,2}, \d{4}$""")
        private val CLOCK = Regex("""^\d{1,2}:\d{2} [AP]M$""")
        private val COUNT = Regex("""^(\d+) DoorDash Offers?$""")
        private val MONEY = Regex("""^\$[\d,]+\.\d{2}$""")
        private val TOGGLE = setOf("Expand", "Collapse")
        private val PARTS = setOf("DoorDash pay", "Base pay", "Peak pay", "Customer tips")

        private fun money(s: String?) = s?.takeIf { MONEY.matches(it) }?.let { OfferReader.cents(it) }

        /** Lines after "Customer tips": a store, then its tip. */
        fun tips(ls: List<String>): List<Tip> {
            var i = ls.indexOf("Customer tips") + 1
            if (i == 0) return emptyList()
            if (ls.getOrNull(i) in TOGGLE) i += 2
            val out = ArrayList<Tip>()
            while (true) {
                val name = ls.getOrNull(i) ?: break
                val cents = money(ls.getOrNull(i + 1)) ?: break
                if (name in PARTS || name in TOGGLE || MONEY.matches(name)) break
                out.add(Tip(name, cents)); i += 2
            }
            return out
        }

        /**
         * The leading tips that add up to the tip total, or none. While scrolling, the next
         * offer's name and total can look like one more tip.
         */
        fun exact(tips: List<Tip>, total: Int?): List<Tip> {
            var sum = 0
            for ((i, t) in tips.withIndex()) { sum += t.cents; if (sum == total) return tips.take(i + 1) }
            return emptyList()
        }

        fun parse(ls: List<String>): List<Earned> {
            // An offer starts with its store names, then Expand or Collapse, then the total.
            val starts = ls.indices.filter { ls[it] !in PARTS && ls[it] !in TOGGLE && !MONEY.matches(ls[it]) && ls.getOrNull(it + 1) in TOGGLE && money(ls.getOrNull(it + 2)) != null }
            return starts.mapIndexed { n, i ->
                val part = ls.subList(i + 3, starts.getOrNull(n + 1) ?: ls.size)
                fun opened(t: String) = part.indexOf(t).takeIf { it >= 0 }?.let { j -> money(part.getOrNull(j + 1)) ?: money(part.getOrNull(j + 2)) }
                val tip = opened("Customer tips")
                Earned(ls[i], money(ls[i + 2])!!, opened("DoorDash pay"), opened("Base pay"), opened("Peak pay"), tip, exact(tips(part), tip))
            }
        }
    }
}
