package app.skibridge

import android.content.Context
import org.json.JSONArray

/** Piste maps built into the watch app (watch-app/map<id>.png). Bounds come from assets/maps.json. */
class Maps(ctx: Context) {
    data class MapInfo(val id: Int, val name: String, val size: Int,
                       val north: Double, val south: Double, val west: Double, val east: Double)

    private val maps: List<MapInfo> = try {
        val a = JSONArray(ctx.assets.open("maps.json").bufferedReader().use { it.readText() })
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            MapInfo(o.getInt("id"), o.getString("name"), o.getInt("size"),
                o.getDouble("north"), o.getDouble("south"), o.getDouble("west"), o.getDouble("east"))
        }
    } catch (e: Exception) { emptyList() }

    /** Packet type 3: which map to show and where the dot goes (pixels). */
    fun packet(lat: Double, lon: Double): ByteArray {
        // Pick the map whose area contains us, else the one whose centre is nearest (within 15 km).
        val inside = maps.firstOrNull { lat in it.south..it.north && lon in it.west..it.east }
        val m = inside ?: maps.minByOrNull { distanceM(lat, lon, (it.north + it.south) / 2, (it.west + it.east) / 2) }
            ?.takeIf { distanceM(lat, lon, (it.north + it.south) / 2, (it.west + it.east) / 2) < 15000 }
        if (m == null) return byteArrayOf(3, 255.toByte(), -1, -1, -1, -1)
        var x = 65535; var y = 65535
        if (inside != null) {
            x = ((lon - m.west) / (m.east - m.west) * m.size).toInt().coerceIn(0, m.size - 1)
            y = ((m.north - lat) / (m.north - m.south) * m.size).toInt().coerceIn(0, m.size - 1)
        }
        return byteArrayOf(3, m.id.toByte(), (x and 255).toByte(), (x shr 8).toByte(), (y and 255).toByte(), (y shr 8).toByte())
    }
}
