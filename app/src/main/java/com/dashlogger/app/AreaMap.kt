package com.dashlogger.app

/** One stop at a traffic light. [seconds] is time standing still, even if the line crept forward in between. */
data class LightStop(val from: Long, val light: String, val seconds: Int)

/**
 * A small offline map of the area you drive in: traffic lights, parking lots and apartment buildings.
 * It comes from a file you keep in GPSLogger's folder, never from the app itself, so the app does not reveal where you work.
 * Lots and buildings are rectangles around the real shape, so their edges are rough.
 */
class AreaMap private constructor(private val lights: List<Light>, private val lots: List<Box>, private val apartments: List<Box>) {
    private class Light(val name: String, val lat: Double, val lon: Double)
    private class Box(val south: Double, val west: Double, val north: Double, val east: Double) {
        /** Meters from the rectangle, or 0 inside it. */
        fun away(lat: Double, lon: Double): Double =
            Track.distance(lat, lon, Math.max(south, Math.min(north, lat)), Math.max(west, Math.min(east, lon)))
    }

    val summary get() = "${lights.size} traffic lights, ${lots.size} parking lots, ${apartments.size} apartment buildings"

    /** The nearest light and how far it is, if you could be waiting at it. */
    fun light(lat: Double, lon: Double): Pair<String, Double>? =
        lights.map { it.name to Track.distance(lat, lon, it.lat, it.lon) }.minByOrNull { it.second }?.takeIf { it.second <= AT_LIGHT }

    fun inLot(lat: Double, lon: Double) = lots.any { it.away(lat, lon) == 0.0 }
    fun atApartments(lat: Double, lon: Double) = apartments.any { it.away(lat, lon) <= AT_DOOR }

    companion object {
        const val FILE = "dash-map"
        private const val AT_LIGHT = 80.0
        private const val AT_DOOR = 12.0
        private const val HEADER = "kind,name,south,west,north,east"

        fun isMap(name: String) = name.startsWith(FILE, true) && name.endsWith(".csv", true)

        /** Null if this is not a map file. Lines it can't read are skipped. */
        fun read(text: String): AreaMap? {
            val ls = text.removePrefix("\uFEFF").lines()
            if (ls.first().trim() != HEADER) return null
            val lights = ArrayList<Light>(); val lots = ArrayList<Box>(); val homes = ArrayList<Box>()
            for (l in ls.drop(1)) {
                val c = GpsCsv.split(l, ',')
                val n = (2..5).map { c.getOrNull(it)?.trim()?.toDoubleOrNull() }
                if (n[0] == null || n[1] == null) continue
                if (c[0] == "light") { lights.add(Light(c[1], n[0]!!, n[1]!!)); continue }
                if (n[2] == null || n[3] == null || n[2]!! < n[0]!! || n[3]!! < n[1]!!) continue
                val box = Box(n[0]!!, n[1]!!, n[2]!!, n[3]!!)
                when (c[0]) { "parking" -> lots.add(box); "apartments" -> homes.add(box) }
            }
            return if (lights.isEmpty() && lots.isEmpty() && homes.isEmpty()) null else AreaMap(lights, lots, homes)
        }
    }
}
