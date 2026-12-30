package com.dashlogger.app

/** What you were doing during a stretch of time. */
enum class Doing(val word: String) { DRIVING("Driving"), ON_FOOT("On foot"), WAITING("Waiting"), UNSURE("Unsure") }

/** Time spent at a store or a customer, as seen on Dasher's screens. [door] is true for a drop-off. */
data class Visit(val from: Long, val to: Long, val door: Boolean = false)

data class Move(val from: Long, val to: Long, val doing: Doing, val meters: Double)

data class Split(val moves: List<Move>, val lights: List<LightStop> = emptyList()) {
    fun ms(d: Doing) = moves.filter { it.doing == d }.sumOf { it.to - it.from }
    fun miles(d: Doing) = moves.filter { it.doing == d }.sumOf { it.meters } / 1609.344
}

/** Miles, and what you were doing, between two times. */
class Trip(val route: Track.Route?, val split: Split?, val mapped: Boolean = false)

/**
 * Sorts a stretch of time into driving, on foot, waiting and unsure.
 * Slow movement only counts as walking near a store or customer visit, and never while the phone is charging in the car.
 * A phone left in the parked car reads exactly 0 and its position freezes. In a hand or pocket it always wobbles a little.
 * That shows walks too short or slow to see from speed alone.
 * Labels are worked out fresh each time from the saved points, so better rules also correct the past.
 */
object Moves {
    private class Sec(val s: Long, val point: Point?, val charging: Boolean?) { var speed = 0.0; var known = true; var still: Boolean? = null; var carried = false; var doing: Doing? = null }

    fun split(points: List<Point>, visits: List<Visit>, from: Long, to: Long, map: AreaMap? = null): Split? {
        if (to - from < 5_000) return null
        val a = from / 1000; val n = ((to / 1000) - a + 1).toInt()
        if (n > 86_400) return null
        // One slot a second, holding the best precise point. Vague points only prove the phone was recording.
        val best = arrayOfNulls<Point>(n); val heard = BooleanArray(n); val plug = arrayOfNulls<Boolean>(n)
        for (p in points) {
            val i = (Math.round(p.ms / 1000.0) - a).toInt()
            if (i !in 0 until n) continue
            heard[i] = true
            if (p.charging != null) plug[i] = p.charging
            if (p.provider == "network" || (p.accuracy ?: 999.0) > PRECISE) continue
            val o = best[i]; val gps = p.provider == "gps"; val had = o?.provider == "gps"
            if (o == null || (gps && !had) || (gps == had && p.accuracy!! < o.accuracy!!)) best[i] = p
        }
        if (best.count { it != null } < 5) return null
        val secs = fill(a, n, best, heard, plug)
        drives(secs, visits, map)
        carried(secs, visits)
        stops(secs, visits)
        tidy(secs)
        return Split(join(secs, from, to), if (map == null) emptyList() else lights(secs, map))
    }

    private fun fill(a: Long, n: Int, best: Array<Point?>, heard: BooleanArray, plug: Array<Boolean?>): List<Sec> {
        val out = ArrayList<Sec>(n); var on: Boolean? = plug.firstOrNull { it != null }; var last = -1; var silent = 0
        val raw = DoubleArray(n)
        for (i in 0 until n) {
            if (plug[i] != null) on = plug[i]
            val sec = Sec(a + i, best[i], on)
            silent = if (heard[i]) 0 else silent + 1
            sec.known = silent <= SILENT
            val p = best[i]
            if (p != null) {
                // Speed reported by the phone, checked against how far the point really moved.
                val before = (Math.max(0, i - 6)..i - 1).firstOrNull { best[it] != null }?.let { best[it]!! }
                val moved = before?.let { Track.distance(it, p) / Math.max(1.0, (p.ms - it.ms) / 1000.0) }
                raw[i] = when { p.speed == null -> moved ?: 0.0; moved == null -> p.speed; else -> Math.min(p.speed, moved + 1.5) }
                sec.still = (p.speed ?: moved)?.let { it < STILL }
                last = i
            } else raw[i] = if (last >= 0 && i - last <= 5) raw[last] else 0.0
            out.add(sec)
        }
        // The middle of 5 seconds, so one odd reading changes nothing.
        for (i in 0 until n) out[i].speed = (Math.max(0, i - 2)..Math.min(n - 1, i + 2)).map { raw[it] }.sorted().let { it[it.size / 2] }
        for (i in 0 until n) {
            val near = (Math.max(0, i - 4)..Math.min(n - 1, i + 4)).mapNotNull { out[it].still }
            // With no precise point nearby, as happens indoors, nothing has changed.
            out[i].carried = on(out[i]) && if (near.isEmpty()) i > 0 && out[i - 1].carried else near.count { !it } >= near.size * 0.6
        }
        return out
    }

    private fun on(s: Sec) = s.charging != true && s.known

    private fun during(visits: List<Visit>, s: Long, before: Long = 0, after: Long = 0) =
        visits.any { s * 1000 >= it.from - before && s * 1000 <= it.to + after }

    /** Anything too fast for walking is a drive, along with the slow parts joined to it. */
    private fun drives(secs: List<Sec>, visits: List<Visit>, map: AreaMap?) {
        var i = 0
        while (i < secs.size) {
            if (secs[i].speed < FAST) { i++; continue }
            var b = i; while (b > 0 && secs[b - 1].doing == null && secs[b - 1].speed > ROLLING && i - b < 40) b--
            var e = i; while (e < secs.size - 1 && (secs[e + 1].speed >= FAST || (secs[e + 1].speed > ROLLING && e + 1 - lastFast(secs, e) < 40))) e++
            for (k in b..e) secs[k].doing = Doing.DRIVING
            i = e + 1
        }
        // A short burst in the middle of a visit is GPS wandering indoors, not a drive.
        i = 0
        while (i < secs.size) {
            if (secs[i].doing != Doing.DRIVING) { i++; continue }
            var e = i; while (e < secs.size - 1 && secs[e + 1].doing == Doing.DRIVING) e++
            if (e - i < WANDER && (i..e).none { secs[it].charging == true } && visits.any { secs[i].s * 1000 >= it.from + 15_000 && secs[e].s * 1000 <= it.to - 15_000 })
                for (k in i..e) { secs[k].doing = null; secs[k].speed = 0.0 }
            i = e + 1
        }
        // Lights, stop signs and queues: a short stop between drives is still driving, unless you got out.
        i = 0
        while (i < secs.size) {
            if (secs[i].doing != null) { i++; continue }
            var e = i; while (e < secs.size - 1 && secs[e + 1].doing == null) e++
            val inside = i > 0 && e < secs.size - 1
            val out = (i..e).any { during(visits, secs[it].s) } || (i > 0 && secs[i - 1].charging == true && (i..e).any { secs[it].charging == false })
            val seen = (i..e).mapNotNull { secs[it].still }
            val parked = seen.size >= 5 && seen.count { it } >= seen.size * 0.8
            // A longer stop in a parking lot is a wait, and one at a light is traffic even if you handled the phone.
            val spot = (i..e).firstNotNullOfOrNull { secs[it].point }
            val light = spot?.let { map?.light(it.lat, it.lon) }?.second
            val lot = spot != null && map?.inLot(spot.lat, spot.lon) == true && (light == null || light > IN_LINE)
            val limit = if (lot) TRAFFIC else if (light != null || parked || (i..e).all { secs[it].charging == true }) TRAFFIC_STILL else TRAFFIC
            if (inside && !out && e - i < limit) for (k in i..e) secs[k].doing = Doing.DRIVING
            i = e + 1
        }
    }

    /** Standing still at a traffic light, during a drive. Creeping forward in the line stays one stop. */
    private fun lights(secs: List<Sec>, map: AreaMap): List<LightStop> {
        val out = ArrayList<LightStop>(); var ended = 0L; var i = 0
        while (i < secs.size) {
            if (secs[i].doing != Doing.DRIVING || secs[i].speed >= STOPPED) { i++; continue }
            var e = i; while (e < secs.size - 1 && secs[e + 1].doing == Doing.DRIVING && secs[e + 1].speed < STOPPED) e++
            val p = (i..e).firstNotNullOfOrNull { secs[it].point }; val n = e - i + 1
            val name = if (n < 4 || p == null) null else map.light(p.lat, p.lon)?.first
            if (name != null) {
                val last = out.lastOrNull()
                if (last != null && last.light == name && secs[i].s - ended < 45) out[out.size - 1] = last.copy(seconds = last.seconds + n)
                else out.add(LightStop(secs[i].s * 1000, name, n))
                ended = secs[e].s
            }
            i = e + 1
        }
        return out
    }

    private fun lastFast(secs: List<Sec>, e: Int): Int { var k = e; while (k > 0 && secs[k].speed < FAST) k--; return k }

    /** Out of the car: all of it at a customer's door, but at a store only the way in and the way out. The middle is mostly waiting. */
    private fun carried(secs: List<Sec>, visits: List<Visit>) {
        val runs = ArrayList<IntRange>(); var i = 0
        while (i < secs.size) {
            if (secs[i].doing != null || !secs[i].carried) { i++; continue }
            var e = i; while (e < secs.size - 1 && secs[e + 1].doing == null && secs[e + 1].carried) e++
            if (e - i + 1 >= BLINK) runs.add(i..e)
            i = e + 1
        }
        fun foot(r: IntRange) { for (k in r) secs[k].doing = Doing.ON_FOOT }
        val inStore = HashSet<IntRange>()
        for (v in visits.filter { !it.door }) {
            val near = runs.filter { secs[it.last].s * 1000 >= v.from - 30_000 && secs[it.first].s * 1000 <= v.to + 10_000 }
            if (near.isEmpty()) continue
            inStore.addAll(near)
            near.first().let { foot(it.first..Math.min(it.last, it.first + WALK - 1)) }
            near.last().let { foot(Math.max(it.first, it.last - WALK + 1)..it.last) }
        }
        for (r in runs) if (r !in inStore && r.last - r.first < DOOR &&
            visits.any { it.door && secs[r.last].s * 1000 >= it.from - 30_000 && secs[r.first].s * 1000 <= it.to + 30_000 }) foot(r)
    }

    /** Sorts out what happened while the car was stopped. */
    private fun stops(secs: List<Sec>, visits: List<Visit>) {
        for (s in secs) {
            if (s.doing != null) continue
            val moving = s.speed > STEP
            s.doing = when {
                !s.known -> Doing.UNSURE
                !moving -> Doing.WAITING
                s.charging == true -> Doing.DRIVING // Creeping forward or parking.
                during(visits, s.s, NEAR_BEFORE, NEAR_AFTER) -> Doing.ON_FOOT
                else -> Doing.UNSURE
            }
        }
    }

    /** Blinks of a few seconds take the label around them. */
    private fun tidy(secs: List<Sec>) {
        for (pass in 0 until 2) {
            var i = 0
            while (i < secs.size) {
                var e = i; while (e < secs.size - 1 && secs[e + 1].doing == secs[i].doing) e++
                if (e - i + 1 < BLINK && i > 0 && (secs[i].doing != Doing.DRIVING || (e < secs.size - 1 && secs[i - 1].doing == secs[e + 1].doing))) for (k in i..e) secs[k].doing = secs[i - 1].doing.let { d ->
                    if (d == Doing.DRIVING && e < secs.size - 1) secs[e + 1].doing else d }
                i = e + 1
            }
        }
    }

    private fun join(secs: List<Sec>, from: Long, to: Long): List<Move> {
        val out = ArrayList<Move>(); var i = 0; var ref: Point? = null
        while (i < secs.size) {
            var e = i; while (e < secs.size - 1 && secs[e + 1].doing == secs[i].doing) e++
            var sum = 0.0
            for (k in i..e) {
                val p = secs[k].point ?: continue
                val r = ref
                if (r == null) { ref = p; continue }
                val d = Track.distance(r, p); val t = Math.max(1.0, (p.ms - r.ms) / 1000.0)
                if (d >= Math.max(Track.MIN_STEP, Math.min(p.accuracy!!, 15.0)) && d / t < Track.MAX_SPEED) { sum += d; ref = p }
            }
            out.add(Move(Math.max(from, secs[i].s * 1000), if (e == secs.size - 1) to else secs[e].s * 1000 + 1000, secs[i].doing!!, if (secs[i].doing == Doing.WAITING) 0.0 else sum))
            i = e + 1
        }
        return out
    }

    private const val PRECISE = 25.0
    private const val FAST = 4.5
    private const val ROLLING = 0.7
    private const val STEP = 0.6
    private const val STILL = 0.03
    private const val DOOR = 300
    private const val WALK = 10
    private const val TRAFFIC = 100
    private const val TRAFFIC_STILL = 240
    private const val STOPPED = 0.5
    private const val IN_LINE = 50.0
    private const val SILENT = 20
    private const val WANDER = 45
    private const val BLINK = 8
    private const val NEAR_BEFORE = 90_000L
    private const val NEAR_AFTER = 180_000L
}
