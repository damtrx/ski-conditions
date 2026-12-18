package app.snowslopedev

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.*

/** Blocking HTTP helpers. Call from a background thread. */
object Http {
    fun get(url: String): String = request(url, null)
    fun post(url: String, form: String): String = request(url, form)

    private fun request(url: String, form: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "SnowSlope-DEV/0.1 (personal watch bridge)")
        if (form != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(form.toByteArray()) }
        }
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode} for $url")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}

fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(a))
}

/** Resorts, lifts and runs from OpenStreetMap through the Overpass API. */
object Osm {
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    private val LIFT_TYPES = setOf(
        "cable_car", "gondola", "mixed_lift", "chair_lift", "drag_lift", "t-bar", "j-bar",
        "platter", "rope_tow", "magic_carpet", "zip_line"
    ) - "zip_line"

    private fun query(q: String): JSONObject =
        JSONObject(Http.post(OVERPASS, "data=" + URLEncoder.encode(q, "UTF-8")))

    private fun bestName(tags: JSONObject?): String? {
        if (tags == null) return null
        for (k in listOf("name:en", "int_name", "name")) tags.optString(k).takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    /** Nearest mapped ski area (landuse=winter_sports) within radiusM, named ones first. */
    fun nearestResort(lat: Double, lon: Double, radiusM: Int = 25000): Resort? {
        val q = """
            [out:json][timeout:25];
            (way["landuse"="winter_sports"](around:$radiusM,$lat,$lon);
             relation["landuse"="winter_sports"](around:$radiusM,$lat,$lon););
            out tags center;
        """.trimIndent()
        val els = query(q).getJSONArray("elements")
        var best: Resort? = null; var bestScore = Double.MAX_VALUE
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val c = e.optJSONObject("center") ?: continue
            val name = bestName(e.optJSONObject("tags"))
            val d = distanceM(lat, lon, c.getDouble("lat"), c.getDouble("lon"))
            val score = d + (if (name == null) 50000 else 0)   // unnamed only as last resort
            if (score < bestScore) {
                bestScore = score
                best = Resort(e.getString("type"), e.getLong("id"), name ?: "SKI AREA", c.getDouble("lat"), c.getDouble("lon"))
            }
        }
        return best
    }

    /** Counts lifts and downhill runs inside the ski area and finds the top and bottom lift stations. */
    fun resortInfo(r: Resort): ResortInfo {
        val sel = if (r.osmType == "relation") "rel(${r.osmId})" else "way(${r.osmId})"
        val q = """
            [out:json][timeout:60];
            $sel; map_to_area->.a;
            (way(area.a)["aerialway"];
             way(area.a)["piste:type"="downhill"];);
            out tags geom;
        """.trimIndent()
        val els = query(q).getJSONArray("elements")
        val runNames = HashSet<String>(); var unnamedRuns = 0; var lifts = 0
        val ends = ArrayList<Pair<Double, Double>>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val t = e.optJSONObject("tags") ?: continue
            val lift = t.optString("aerialway")
            if (lift in LIFT_TYPES) {
                lifts++
                val g = e.optJSONArray("geometry")
                if (g != null && g.length() >= 2) {
                    for (j in listOf(0, g.length() - 1)) {
                        val p = g.getJSONObject(j); ends.add(p.getDouble("lat") to p.getDouble("lon"))
                    }
                }
            } else if (t.optString("piste:type") == "downhill" && t.optString("area") != "yes") {
                val n = t.optString("piste:name").ifBlank { t.optString("name") }
                if (n.isNotBlank()) runNames.add(n.lowercase()) else unnamedRuns++
            }
        }
        // Unnamed pieces are often fragments of named runs: count them only if there are no names at all.
        val runs = if (runNames.isNotEmpty()) runNames.size else unnamedRuns
        var top = Triple(r.lat, r.lon, null as Double?); var base = top
        if (ends.isNotEmpty()) {
            val pts = ends.take(100)
            val ele = OpenMeteo.elevations(pts)
            val iMax = ele.indices.maxByOrNull { ele[it] }!!; val iMin = ele.indices.minByOrNull { ele[it] }!!
            top = Triple(pts[iMax].first, pts[iMax].second, ele[iMax])
            base = Triple(pts[iMin].first, pts[iMin].second, ele[iMin])
        }
        return ResortInfo(r, lifts, runs, top.first, top.second, top.third, base.first, base.second, base.third)
    }
}

/** Lift/run counts and top/bottom lift stations from already-loaded map data (no Overpass). */
fun infoFromMap(m: ResortMap): ResortInfo {
    val lifts = m.lifts
    val names = m.elements.filter { !it.isLift && it.name != "RUN" }.map { it.name }.toSet()
    val runs = if (names.isNotEmpty()) names.size else m.elements.count { !it.isLift }
    val ends = lifts.flatMap { listOf(it.lat.first() to it.lon.first(), it.lat.last() to it.lon.last()) }.take(100)
    if (ends.isEmpty()) return ResortInfo(m.resort, 0, runs, m.resort.lat, m.resort.lon, null, m.resort.lat, m.resort.lon, null)
    val ele = (0..1).firstNotNullOfOrNull { k -> if (k > 0) Thread.sleep(2000); try { OpenMeteo.elevations(ends) } catch (e: Exception) { null } }
    if (ele == null) return ResortInfo(m.resort, lifts.size, runs, m.resort.lat, m.resort.lon, null, m.resort.lat, m.resort.lon, null)
    val iMax = ele.indices.maxByOrNull { ele[it] }!!; val iMin = ele.indices.minByOrNull { ele[it] }!!
    return ResortInfo(m.resort, lifts.size, runs, ends[iMax].first, ends[iMax].second, ele[iMax], ends[iMin].first, ends[iMin].second, ele[iMin])
}

/** Weather and modelled snow from Open-Meteo (free, no key). Snow depth is a model value, not the resort's report. */
object OpenMeteo {
    fun elevations(pts: List<Pair<Double, Double>>): List<Double> {
        val lat = pts.joinToString(",") { "%.5f".format(java.util.Locale.US, it.first) }
        val lon = pts.joinToString(",") { "%.5f".format(java.util.Locale.US, it.second) }
        val a = JSONObject(Http.get("https://api.open-meteo.com/v1/elevation?latitude=$lat&longitude=$lon")).getJSONArray("elevation")
        return List(a.length()) { a.getDouble(it) }
    }

    fun weather(lat: Double, lon: Double, ele: Double?): Weather {
        val e = if (ele != null) "&elevation=${ele.roundToInt()}" else ""
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon$e" +
            "&current=temperature_2m,wind_speed_10m,weather_code" +
            "&hourly=snow_depth,snowfall&past_days=1&forecast_days=1&timezone=auto"
        val j = JSONObject(Http.get(url))
        val cur = j.getJSONObject("current")
        val hourly = j.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        val nowHour = cur.getString("time").take(13)          // "2026-12-07T11"
        var idx = -1
        for (i in 0 until times.length()) if (times.getString(i).startsWith(nowHour)) { idx = i; break }
        var depthCm: Int? = null; var newCm: Int? = null
        if (idx >= 0) {
            val sd = hourly.getJSONArray("snow_depth")
            if (!sd.isNull(idx)) depthCm = (sd.getDouble(idx) * 100).roundToInt()
            val sf = hourly.getJSONArray("snowfall")
            var sum = 0.0
            for (i in max(0, idx - 23)..idx) if (!sf.isNull(i)) sum += sf.getDouble(i)
            newCm = sum.roundToInt()
        }
        return Weather(
            cur.optDouble("temperature_2m").takeIf { !it.isNaN() },
            cur.optDouble("wind_speed_10m").takeIf { !it.isNaN() },
            if (cur.isNull("weather_code")) null else cur.getInt("weather_code"),
            depthCm, newCm
        )
    }
}

/** Road/path routing (OSRM servers of FOSSGIS, routing.openstreetmap.de): car, bike or on foot. */
object RoadRoute {
    /** One instruction: where it happens, what to do there, street name. */
    data class Step(val lat: Double, val lon: Double, val type: String, val modifier: String, val name: String, val exit: Int, val distM: Double)
    data class Leg(val pts: List<Pair<Double, Double>>, val distM: Double, val durS: Double, val steps: List<Step> = emptyList())
    fun route(mode: String, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Leg? {
        val prof = when (mode) { "bike" -> "routed-bike"; "foot" -> "routed-foot"; else -> "routed-car" }
        val u = "https://routing.openstreetmap.de/$prof/route/v1/driving/" +
            "%.6f,%.6f;%.6f,%.6f".format(java.util.Locale.US, fromLon, fromLat, toLon, toLat) + "?overview=full&geometries=geojson&steps=true"
        val j = JSONObject(Http.get(u))
        if (j.optString("code") != "Ok") return null
        val r = j.getJSONArray("routes").optJSONObject(0) ?: return null
        val c = r.getJSONObject("geometry").getJSONArray("coordinates")
        val steps = ArrayList<Step>()
        r.optJSONArray("legs")?.optJSONObject(0)?.optJSONArray("steps")?.let { a ->
            for (i in 0 until a.length()) {
                val st = a.getJSONObject(i); val m = st.optJSONObject("maneuver") ?: continue
                val loc = m.optJSONArray("location") ?: continue
                steps += Step(loc.getDouble(1), loc.getDouble(0), m.optString("type"), m.optString("modifier"),
                    st.optString("name").ifBlank { st.optString("ref") }, m.optInt("exit", 0), st.optDouble("distance", 0.0))
            }
        }
        return Leg(List(c.length()) { c.getJSONArray(it).let { p -> p.getDouble(1) to p.getDouble(0) } }, r.optDouble("distance"), r.optDouble("duration"), steps)
    }
}

/** One forecast day at a point (summit by default). */
data class Day(val date: String, val code: Int?, val tMax: Double?, val tMin: Double?, val snowCm: Double?, val windKmh: Double?)

object Forecast {
    fun days(lat: Double, lon: Double, ele: Double?, n: Int = 6): List<Day> {
        val e = if (ele != null) "&elevation=${ele.roundToInt()}" else ""
        val j = JSONObject(Http.get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon$e" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,snowfall_sum,wind_speed_10m_max&forecast_days=$n&timezone=auto"))
            .getJSONObject("daily")
        val t = j.getJSONArray("time")
        fun d(k: String, i: Int) = j.optJSONArray(k)?.let { if (it.isNull(i)) null else it.getDouble(i) }
        return List(t.length()) { i ->
            Day(t.getString(i), d("weather_code", i)?.toInt(), d("temperature_2m_max", i), d("temperature_2m_min", i),
                d("snowfall_sum", i), d("wind_speed_10m_max", i))
        }
    }

    /** WMO weather code -> emoji. */
    fun icon(code: Int?): String = when (code) {
        null -> "·"; 0 -> "☀️"; 1, 2 -> "🌤️"; 3 -> "☁️"; 45, 48 -> "🌫️"
        in 51..67, in 80..82 -> "🌧️"; in 71..77, 85, 86 -> "🌨️"; in 95..99 -> "⛈️"; else -> "☁️"
    }
}

/** Live lift status. Liftie covers mostly North American resorts; others return null. */
interface StatusProvider { fun status(r: Resort): LiveStatus? }

object Liftie : StatusProvider {
    private fun slug(s: String) = Translit.toAscii(s).lowercase()
        .replace(Regex("\\b(ski|resort|area|mountain|ski area)\\b"), " ")
        .trim().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    override fun status(r: Resort): LiveStatus? {
        val candidates = linkedSetOf(slug(r.name), Translit.toAscii(r.name).lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-'))
        for (id in candidates) {
            if (id.isBlank()) continue
            val j = try { JSONObject(Http.get("https://liftie.info/api/resort/$id")) } catch (e: Exception) { continue }
            val stats = j.optJSONObject("lifts")?.optJSONObject("stats") ?: continue
            var total = 0
            for (k in stats.keys()) { val v = stats.opt(k); if (v is Int) total += v }
            if (total == 0) continue
            val per = j.optJSONObject("lifts")?.optJSONObject("status")?.let { st -> st.keys().asSequence().associateWith { st.optString(it) } }
            return LiveStatus(stats.optInt("open"), total, null, null, source = "liftie.info", perLift = per)
        }
        return null
    }
}

/** Resort-specific scrapers get added here when a resort's own site has a status page. */
/**
 * skiresort.info snow report page: "6 of 14 lifts", "12 of 75 km of slopes", "50 cm top", "35 cm base".
 * Counts only (not which lifts), reported by the resorts. Read for personal use, once per refresh.
 */
object SkiresortInfo : StatusProvider {
    private val alias = mapOf("vitosha" to "vitosha-aleko-sofia")
    private fun slug(s: String) = Translit.toAscii(s).lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    fun id(r: Resort) = slug(r.name).let { alias[it] ?: it }

    /** The resort's webcam page on skiresort.info, or null when the page doesn't exist. */
    fun webcams(r: Resort): String? {
        val id = id(r); if (id.isBlank() || id == "ski-area") return null
        val url = "https://www.skiresort.info/ski-resort/$id/webcams/"
        return try { if (Http.get(url).contains("webcam", ignoreCase = true)) url else null } catch (e: Exception) { null }
    }

    override fun status(r: Resort): LiveStatus? {
        val id = id(r)
        if (id.isBlank() || id == "ski-area") return null
        val html = Http.get("https://www.skiresort.com/en/ski-resort/$id/snow-report/")
        val text = html.replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace(Regex("\\s+"), " ")
        val lifts = Regex("(\\d+) of (\\d+) lifts").find(text) ?: return null
        val km = Regex("(\\d+) of (\\d+) km of slopes").find(text)
        val top = Regex("(\\d+) cm top").find(text)
        val base = Regex("(\\d+) cm base").find(text)
        return LiveStatus(lifts.groupValues[1].toInt(), lifts.groupValues[2].toInt(), null, null,
            km?.groupValues?.get(1)?.toInt(), km?.groupValues?.get(2)?.toInt(),
            top?.groupValues?.get(1)?.toInt(), base?.groupValues?.get(1)?.toInt(), "skiresort.info")
    }
}

/**
 * The resort's own website, when it publishes open/closed per lift and slope. Read once per refresh, for personal use.
 * Bansko (banskoski.com/en/page/lifts-and-ski-slopes): each lift/slope name is followed by an open.png or close.png icon.
 * Snow depth still comes from skiresort.info when it has it.
 */
object OfficialSites : StatusProvider {
    /** Text before each open/close icon, split into the lifts part and the slopes part. */
    fun parseIcons(html: String): Pair<Map<String, String>, Map<String, String>> {
        val marked = html
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<img[^>]*?(open|close|closed)\\.(png|svg|gif|jpg|webp)[^>]*>")) { m -> if (m.groupValues[1].lowercase() == "open") " \u0001O " else " \u0001C " }
            .replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace("&amp;", "&").replace(Regex("\\s+"), " ")
        val lifts = LinkedHashMap<String, String>(); val runs = LinkedHashMap<String, String>()
        var inRuns = false
        val parts = marked.split("\u0001")
        for (k in 1 until parts.size) {
            val st = if (parts[k].startsWith("O")) "open" else "closed"
            var name = parts[k - 1].let { if (k > 1) it.drop(1) else it }.trim()
            // a heading between the two lists ("Ski slopes", "Писти") switches to slopes
            val h = Regex("(?i)(slopes|pistes|runs|писти)").findAll(name).lastOrNull()
            if (h != null && lifts.isNotEmpty()) { inRuns = true; name = name.substring(h.range.last + 1) }
            if (k == 1) Regex("(?i)(lifts|лифтове)").findAll(name).lastOrNull()?.let { name = name.substring(it.range.last + 1) }
            name = name.trim().split(" ").takeLast(4).joinToString(" ").replace(Regex("^\\d+\\.?\\s*"), "").trim()
            if (name.isEmpty() || name.length > 40) continue
            (if (inRuns) runs else lifts)[name] = st
        }
        return lifts to runs
    }

    override fun status(r: Resort): LiveStatus? {
        val web = SkiData.website(r) ?: ""
        val url = when {
            "banskoski.com" in web || Translit.toAscii(r.name).uppercase() == "BANSKO" -> "https://banskoski.com/en/page/lifts-and-ski-slopes"
            else -> return null
        }
        val (lifts, runs) = parseIcons(Http.get(url))
        if (lifts.size < 3) return null
        val snow = try { SkiresortInfo.status(r) } catch (e: Exception) { null }
        return LiveStatus(lifts.values.count { it == "open" }, lifts.size, if (runs.isEmpty()) null else runs.values.count { it == "open" },
            if (runs.isEmpty()) null else runs.size, snowTopCm = snow?.snowTopCm, snowBaseCm = snow?.snowBaseCm,
            source = java.net.URI(url).host.removePrefix("www."), perLift = lifts, perRun = runs.ifEmpty { null })
    }
}

/**
 * LiftRadar (liftradar.eu, CC BY 4.0): open lifts/slopes and snow for resorts in AD AT BG CH CZ DE ES FI FR IT NO PL SI SK,
 * gathered from the resorts' own reports ~3 times a day; per-lift status where the source lists lifts.
 * The index is read at most once an hour (their request) and cached.
 */
object LiftRadar : StatusProvider {
    private const val BASE = "https://liftradar.eu/json/"
    var cacheDir: java.io.File? = null
    private var index: JSONArray? = null
    private var indexAt = 0L

    @Synchronized private fun index(): JSONArray? {
        val now = System.currentTimeMillis()
        if (index != null && now - indexAt < 3600_000L) return index
        val f = cacheDir?.let { java.io.File(it, "liftradar-index.json") }
        val txt = if (f != null && f.exists() && now - f.lastModified() < 3600_000L) f.readText()
                  else try { Http.get(BASE + "index.json").also { t -> f?.writeText(t) } } catch (e: Exception) { f?.takeIf { it.exists() }?.readText() }
        index = txt?.let { try { JSONObject(it).getJSONArray("resorts") } catch (e: Exception) { null } }
        indexAt = now
        return index
    }
    private fun norm(s: String) = Translit.toAscii(s).lowercase().replace(Regex("[^a-z0-9]"), "")

    /** The LiftRadar entry for a resort: near it (< 15 km) with a matching name, else the nearest within 4 km. */
    fun find(r: Resort): JSONObject? {
        val a = index() ?: return null
        val n = norm(r.name)
        var best: JSONObject? = null; var bestScore = Double.MAX_VALUE
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val loc = o.optJSONObject("location") ?: continue
            val d = distanceM(r.lat, r.lon, loc.optDouble("lat"), loc.optDouble("lon"))
            if (d.isNaN() || d > 15000) continue
            val names = listOf(o.optString("name")) + (o.optJSONArray("aliases")?.let { al -> List(al.length()) { al.optString(it) } } ?: emptyList())
            val hit = names.any { val m = norm(it); m.length >= 4 && n.length >= 4 && (m.contains(n) || n.contains(m)) }
            val score = if (hit) d else if (d < 4000) d + 20000 else continue
            if (score < bestScore) { bestScore = score; best = o }
        }
        return best
    }

    override fun status(r: Resort): LiveStatus? {
        val o = find(r) ?: return null
        if (o.optString("status") == "no_report") return null
        val lifts = o.optJSONObject("lifts"); val slopes = o.optJSONObject("slopes"); val snow = o.optJSONObject("snow")
        fun num(j: JSONObject?, k: String): Int? = if (j == null || j.isNull(k) || !j.has(k)) null else j.optDouble(k).roundToInt()
        // per lift / slope (experimental file, only for some resorts)
        var perLift: Map<String, String>? = null; var perRun: Map<String, String>? = null
        try {
            val d = JSONObject(Http.get(BASE + o.getString("country") + "/" + o.getString("id") + ".details.json"))
            fun list(k: String): Map<String, String>? = d.optJSONArray(k)?.let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("name").isNotBlank() }
                    .associate { it.optString("name") to it.optString("status", "unknown") } }
            perLift = list("lifts")?.ifEmpty { null }; perRun = list("slopes")?.ifEmpty { null }
        } catch (e: Exception) { }
        return LiveStatus(num(lifts, "open"), num(lifts, "total"), num(slopes, "open"), num(slopes, "total"),
            num(slopes, "open_km"), num(slopes, "total_km"), num(snow, "mountain_cm"), num(snow, "valley_cm"),
            "LiftRadar (liftradar.eu)", perLift, perRun)
    }
}

/** Official site first (live, per lift), then LiftRadar (Europe), Liftie (mostly N. America), skiresort.info (counts only). */
val statusProviders: List<StatusProvider> = listOf(OfficialSites, LiftRadar, Liftie, SkiresortInfo)


/** Avalanche danger (European 1-5 scale). Returns null when no bulletin covers the resort. */
data class Avalanche(val level: Int, val trend: Int, val ageHours: Int)
interface AvalancheProvider { fun danger(r: Resort): Avalanche? }

/** No machine-readable Bulgarian bulletin found yet (Bulgaria is not in EAWS); add a provider here. */
val avalancheProviders: List<AvalancheProvider> = emptyList()

fun avalanchePacket(a: Avalanche?): ByteArray =
    if (a == null) byteArrayOf(4, 255.toByte(), 0, 255.toByte())
    else byteArrayOf(4, a.level.coerceIn(1, 5).toByte(), a.trend.toByte(), a.ageHours.coerceIn(0, 254).toByte())
