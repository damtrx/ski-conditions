package app.snowslopedev

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/** Places in the current resort from OpenStreetMap (Overpass): huts, food, rental, parking, toilets, first aid… cached for 7 days. */
object Poi {
    data class P(val name: String, val type: String, val emoji: String, val lat: Double, val lon: Double)

    private val MIRRORS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter")

    private fun kind(t: JSONObject): Pair<String, String>? {
        val a = t.optString("amenity"); val tu = t.optString("tourism"); val s = t.optString("shop"); val e = t.optString("emergency")
        return when {
            tu == "alpine_hut" || tu == "wilderness_hut" -> "Mountain hut" to "🛖"
            a == "restaurant" -> "Restaurant" to "🍽️"
            a == "cafe" -> "Café" to "☕"
            a == "bar" || a == "pub" -> "Bar" to "🍺"
            a == "fast_food" -> "Fast food" to "🍔"
            s == "ski" || t.optString("service:ski:rental") == "yes" -> "Ski shop / rental" to "🎿"
            s == "sports" || s == "outdoor" -> "Sports shop" to "🛍️"
            a == "ski_school" || t.optString("sport") == "skiing" && t.optString("office") == "educational_institution" -> "Ski school" to "🧑‍🏫"
            a == "toilets" -> "Toilets" to "🚻"
            a == "first_aid" || e == "ambulance_station" || t.optString("healthcare") == "first_aid" -> "First aid" to "⛑️"
            e == "defibrillator" -> "Defibrillator" to "❤️"
            a == "pharmacy" -> "Pharmacy" to "💊"
            a == "clinic" || a == "doctors" -> "Doctor" to "🩺"
            a == "atm" -> "Cash machine" to "🏧"
            a == "parking" -> "Parking" to "🅿️"
            tu == "hotel" || tu == "guest_house" || tu == "chalet" -> "Place to stay" to "🏨"
            tu == "viewpoint" -> "Viewpoint" to "🏔️"
            t.optString("aerialway") == "station" -> "Lift station" to "🚡"
            else -> null
        }
    }

    /** Area = all mapped runs and lifts plus ~800 m around them. Network first time (or after 7 days), then from the cache. */
    fun load(ctx: Context, m: ResortMap): List<P> {
        val f = File(ctx.filesDir, "poi/${m.resort.osmType}_${m.resort.osmId}.json")
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 7 * 86_400_000L
        val txt = if (fresh) f.readText() else {
            val els = m.elements
            val s: Double; val w: Double; val n: Double; val e: Double
            if (els.isEmpty()) { s = m.resort.lat - 0.03; n = m.resort.lat + 0.03; w = m.resort.lon - 0.04; e = m.resort.lon + 0.04 }
            else { s = els.minOf { it.lat.min() } - 0.007; n = els.maxOf { it.lat.max() } + 0.007; w = els.minOf { it.lon.min() } - 0.01; e = els.maxOf { it.lon.max() } + 0.01 }
            val bb = "%.5f,%.5f,%.5f,%.5f".format(java.util.Locale.US, s, w, n, e)
            val q = """
                [out:json][timeout:40];
                (nwr["amenity"~"^(restaurant|cafe|bar|pub|fast_food|toilets|parking|atm|pharmacy|clinic|doctors|first_aid|ski_school)$"]($bb);
                 nwr["tourism"~"^(alpine_hut|wilderness_hut|hotel|guest_house|chalet|viewpoint)$"]($bb);
                 nwr["shop"~"^(ski|sports|outdoor)$"]($bb);
                 nwr["emergency"~"^(ambulance_station|defibrillator)$"]($bb);
                 nwr["aerialway"="station"]["name"]($bb););
                out center tags 600;
            """.trimIndent()
            var got: String? = null
            for (u in MIRRORS) {
                got = try { Http.post(u, "data=" + URLEncoder.encode(q, "UTF-8")) } catch (_: Exception) { null }
                if (got != null && got.trimStart().startsWith("{")) break else got = null
            }
            if (got != null) { f.parentFile?.mkdirs(); f.writeText(got); got }
            else if (f.exists()) f.readText() else throw Exception("Places need internet the first time")
        }
        val a = JSONObject(txt).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<P>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val t = o.optJSONObject("tags") ?: continue
            val (type, emoji) = kind(t) ?: continue
            val lat = if (o.has("lat")) o.getDouble("lat") else o.optJSONObject("center")?.getDouble("lat") ?: continue
            val lon = if (o.has("lon")) o.getDouble("lon") else o.optJSONObject("center")?.getDouble("lon") ?: continue
            val name = t.optString("name:en").ifBlank { t.optString("name") }.let { if (it.isNotBlank()) Translit.toAscii(it) else "" }
            if (name.isBlank() && type in setOf("Place to stay", "Lift station", "Sports shop")) continue   // unnamed ones are noise
            out.add(P(name.ifBlank { type }, type, emoji, lat, lon))
        }
        return out
    }
}
