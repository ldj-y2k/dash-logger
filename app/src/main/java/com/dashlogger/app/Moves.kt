package com.dashlogger.app

/** What you were doing during a stretch of time. */
enum class Doing(val word: String) { DRIVING("Driving"), ON_FOOT("On foot"), WAITING("Waiting"), UNSURE("Unsure") }

/** Time spent at a store or a customer, as seen on Dasher's screens. */
data class Visit(val from: Long, val to: Long)

data class Move(val from: Long, val to: Long, val doing: Doing, val meters: Double)

data class Split(val moves: List<Move>) {
    fun ms(d: Doing) = moves.filter { it.doing == d }.sumOf { it.to - it.from }
    fun miles(d: Doing) = moves.filter { it.doing == d }.sumOf { it.meters } / 1609.344
}

/** Miles, and what you were doing, between two times. */
class Trip(val route: Track.Route?, val split: Split?)

/**
 * Sorts a stretch of time into driving, on foot, waiting and unsure.
 * Slow movement only counts as walking near a store or customer visit, and never while the phone is charging in the car.
 * Labels are worked out fresh each time from the saved points, so better rules also correct the past.
 */
object Moves {
    private class Sec(val s: Long, val point: Point?, val charging: Boolean?) { var speed = 0.0; var known = true; var doing: Doing? = null }

    fun split(points: List<Point>, visits: List<Visit>, from: Long, to: Long): Split? {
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
        drives(secs, visits)
        stops(secs, visits)
        tidy(secs)
        return Split(join(secs, from, to))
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
                last = i
            } else raw[i] = if (last >= 0 && i - last <= 5) raw[last] else 0.0
            out.add(sec)
        }
        // The middle of 5 seconds, so one odd reading changes nothing.
        for (i in 0 until n) out[i].speed = (Math.max(0, i - 2)..Math.min(n - 1, i + 2)).map { raw[it] }.sorted().let { it[it.size / 2] }
        return out
    }

    private fun during(visits: List<Visit>, s: Long, before: Long = 0, after: Long = 0) =
        visits.any { s * 1000 >= it.from - before && s * 1000 <= it.to + after }

    /** Anything too fast for walking is a drive, along with the slow parts joined to it. */
    private fun drives(secs: List<Sec>, visits: List<Visit>) {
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
            val limit = if ((i..e).all { secs[it].charging == true }) TRAFFIC_PLUGGED else TRAFFIC
            if (inside && !out && e - i < limit) for (k in i..e) secs[k].doing = Doing.DRIVING
            i = e + 1
        }
    }

    private fun lastFast(secs: List<Sec>, e: Int): Int { var k = e; while (k > 0 && secs[k].speed < FAST) k--; return k }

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
    private const val TRAFFIC = 100
    private const val TRAFFIC_PLUGGED = 240
    private const val SILENT = 20
    private const val WANDER = 45
    private const val BLINK = 8
    private const val NEAR_BEFORE = 90_000L
    private const val NEAR_AFTER = 180_000L
}
