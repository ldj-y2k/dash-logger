package com.dashlogger.app

/** One position from GPSLogger. */
data class Point(
    val ms: Long, val provider: String, val lat: Double, val lon: Double,
    val accuracy: Double?, val speed: Double?, val bearing: Double?, val altitude: Double?,
    /** Plugged in, which almost always means in the car. */
    val charging: Boolean? = null,
)

/** Reads lines of a GPSLogger CSV file. Columns are found by name, so their order can change. */
class GpsCsv private constructor(private val cut: Char, private val at: Map<String, Int>) {
    fun point(line: String): Point? {
        val c = split(line, cut)
        fun s(k: String) = at[k]?.let { c.getOrNull(it) }?.trim()?.ifEmpty { null }
        fun n(k: String) = s(k)?.let { if (cut == ',') it else it.replace(',', '.') }?.toDoubleOrNull()
        val ms = s("timestamp_ms")?.toLongOrNull() ?: return null
        val lat = n("lat") ?: return null
        val lon = n("lon") ?: return null
        if (ms <= 0 || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Point(ms, s("provider") ?: "unknown", lat, lon, n("accuracy"), n("speed"), n("bearing"), n("elevation"),
            when (s("battery_charging")) { "true" -> true; "false" -> false; else -> null })
    }

    companion object {
        /** Null if this is not a GPSLogger CSV header. */
        fun from(header: String): GpsCsv? {
            val h = header.trim().removePrefix("\uFEFF")
            val cut = listOf(',', ';', '\t', '|').maxByOrNull { d -> h.count { it == d } } ?: return null
            val at = split(h, cut).mapIndexed { i, s -> s.trim().lowercase() to i }.toMap()
            return if (listOf("lat", "lon", "timestamp_ms", "provider").all { it in at }) GpsCsv(cut, at) else null
        }

        fun split(line: String, cut: Char): List<String> {
            val out = ArrayList<String>(); val b = StringBuilder(); var quoted = false; var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    quoted && ch == '"' && line.getOrNull(i + 1) == '"' -> { b.append('"'); i++ }
                    ch == '"' -> quoted = !quoted
                    ch == cut && !quoted -> { out.add(b.toString()); b.setLength(0) }
                    else -> b.append(ch)
                }
                i++
            }
            out.add(b.toString())
            return out
        }
    }
}

/** Reads what has been added to a file since last time. */
object Tail {
    /** Calls [save] with each batch of points, the place to continue from, and the header line. */
    fun follow(ch: java.nio.channels.FileChannel, from: Long, known: String?, chunk: Int = 512 * 1024, save: (List<Point>, Long, String) -> Unit) {
        var place = from; var header = known
        val size = ch.size()
        if (size < place) { place = 0; header = null } // The file was started over.
        while (place < size) {
            val buf = java.nio.ByteBuffer.allocate(Math.min(chunk.toLong(), size - place).toInt())
            ch.position(place)
            while (buf.hasRemaining() && ch.read(buf) >= 0) { /* fill */ }
            val bytes = buf.array()
            // The last line may still be half written. Leave it for next time.
            var end = buf.position()
            while (end > 0 && bytes[end - 1] != 10.toByte()) end--
            if (end == 0) return
            var lines = String(bytes, 0, end, Charsets.UTF_8).split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
            if (header == null) { header = lines.firstOrNull() ?: return; lines = lines.drop(1) }
            val csv = GpsCsv.from(header) ?: return // Some other CSV file.
            place += end
            save(lines.mapNotNull { csv.point(it) }, place, header)
        }
    }
}

/** Distance driven, from points of mixed quality. */
object Track {
    /** [covered] is the share of the time with any point at all. A vague point still shows the phone was recording. */
    data class Route(val meters: Double, val covered: Double) { val miles get() = meters / 1609.344 }

    fun route(points: List<Point>, from: Long, to: Long): Route? {
        if (to <= from) return null
        // One point a second: GPS if there is one, or else the best fused point. Network points jump too far to add up.
        val best = java.util.TreeMap<Long, Point>()
        for (p in points) {
            if (p.ms < from || p.ms > to || p.provider == "network" || (p.accuracy ?: 999.0) > MAX_ACCURACY) continue
            val s = Math.round(p.ms / 1000.0)
            val o = best[s]
            val gps = p.provider == "gps"; val had = o?.provider == "gps"
            if (o == null || (gps && !had) || (gps == had && p.accuracy!! < o.accuracy!!)) best[s] = p
        }
        if (best.size < 2) return null
        var sum = 0.0; var missing = 0L
        var last = from
        for (t in points.map { it.ms }.filter { it in from..to }.sorted() + to) { if (t - last > GAP_MS) missing += t - last; last = t }
        var ref: Point? = null
        for (p in best.values) {
            val r = ref
            if (r == null) { ref = p; continue }
            val d = distance(r, p)
            val secs = Math.max(1.0, (p.ms - r.ms) / 1000.0)
            // Smaller moves are GPS drift while stopped. Faster ones are not a car.
            if (d >= Math.max(MIN_STEP, Math.min(p.accuracy!!, 15.0)) && d / secs < MAX_SPEED) { sum += d; ref = p }
        }
        return Route(sum, 1 - missing.toDouble() / (to - from))
    }

    fun distance(a: Point, b: Point) = distance(a.lat, a.lon, b.lat, b.lon)

    fun distance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val p = Math.toRadians(aLat); val q = Math.toRadians(bLat)
        val x = sq(Math.sin((q - p) / 2)) + Math.cos(p) * Math.cos(q) * sq(Math.sin(Math.toRadians(bLon - aLon) / 2))
        return 2 * 6_371_008.8 * Math.asin(Math.sqrt(x))
    }
    private fun sq(v: Double) = v * v
    private const val MAX_ACCURACY = 25.0
    const val MIN_STEP = 8.0
    const val MAX_SPEED = 50.0
    private const val GAP_MS = 30_000L
}

/** Decides when to warn that GPSLogger is not recording during a dash. */
class GpsAlarm {
    private var since = 0L
    private var buzzed = 0L
    private var quiet = false

    /** Stops the warning until this dash ends. */
    fun silence() { quiet = true }

    data class State(val warn: Boolean, val buzz: Boolean)

    /** [lastPoint] is when GPSLogger last wrote something. [hidden] is true inside a store or a chat. */
    fun check(now: Long, dashing: Boolean, dasherSeen: Long, lastPoint: Long, hidden: Boolean): State {
        if (!dashing || now - dasherSeen > FORGOTTEN_MS) { since = 0; buzzed = 0; quiet = false; return OFF }
        if (since == 0L) since = now
        if (now - Math.max(since, lastPoint) < SILENT_MS) { buzzed = 0; return OFF }
        if (quiet || hidden) return OFF
        val buzz = buzzed == 0L || now - buzzed >= REPEAT_MS
        if (buzz) buzzed = now
        return State(true, buzz)
    }

    companion object {
        private val OFF = State(false, false)
        /** The longest pause in two real logs was 12 seconds. */
        const val SILENT_MS = 45_000L
        const val REPEAT_MS = 180_000L
        const val FORGOTTEN_MS = 30 * 60_000L
    }
}
