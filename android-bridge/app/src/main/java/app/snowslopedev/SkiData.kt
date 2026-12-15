package app.snowslopedev

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import kotlin.math.*

/** One run or lift. Runs are drawn downhill, lifts bottom -> top (OpenStreetMap convention). */
data class Element(
    val id: Int, val isLift: Boolean, val name: String, val kind: String,   // kind: difficulty or lift type
    val lat: DoubleArray, val lon: DoubleArray,
    /** Seats per chair/cabin (0 = unknown), OSM status when not operating ("disused", "abandoned"…), bubble/heated chair. */
    val seats: Int = 0, val osmStatus: String = "", val bubble: Boolean = false, val heated: Boolean = false,
) {
    val length: Double by lazy { (1 until lat.size).sumOf { distanceM(lat[it - 1], lon[it - 1], lat[it], lon[it]) } }
}

data class ResortMap(val resort: Resort, val elements: List<Element>) {
    val lifts get() = elements.filter { it.isLift }
}

/** Distance in metres from a point to a polyline (flat-earth, fine at resort scale). */
fun distToLine(lat: Double, lon: Double, e: Element): Double {
    val k = cos(Math.toRadians(lat)) * 111320.0
    var best = Double.MAX_VALUE
    for (i in 1 until e.lat.size) {
        val ax = (e.lon[i - 1] - lon) * k; val ay = (e.lat[i - 1] - lat) * 111320.0
        val bx = (e.lon[i] - lon) * k;     val by = (e.lat[i] - lat) * 111320.0
        val dx = bx - ax; val dy = by - ay
        val l2 = (dx * dx + dy * dy).takeIf { it > 0 } ?: 1.0
        val u = (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        best = min(best, hypot(ax + u * dx, ay + u * dy))
    }
    return best
}

object SkiData {
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    private val LIFTS = setOf("cable_car", "gondola", "mixed_lift", "chair_lift", "drag_lift", "t-bar", "j-bar",
        "platter", "rope_tow", "magic_carpet")

    private fun name(t: JSONObject?, fallback: String): String {
        if (t == null) return fallback
        for (k in listOf("piste:name", "name:en", "name", "piste:ref", "ref"))
            t.optString(k).takeIf { it.isNotBlank() }?.let { return Translit.toAscii(it) }
        return fallback
    }

    /** Resorts bundled in the APK (OpenSkiMap extract, tools/openskimap_extract.py). */
    private var bundled: List<Resort>? = null
    private val bundledSize = HashMap<String, Int>()   // runs + lifts per bundled resort
    private val bundledCounts = HashMap<String, Pair<Int, Int>>()   // runs to lifts
    private val bundledWeb = HashMap<String, String>()
    /** The resort's own website from OpenStreetMap / OpenSkiMap, when mapped. */
    fun website(r: Resort): String? = bundledWeb[r.osmType]

    // ---- favourites (pref ski/favs = osmType ids) ----
    fun favs(ctx: Context): Set<String> = ctx.getSharedPreferences("ski", 0).getStringSet("favs", emptySet()) ?: emptySet()
    fun isFav(ctx: Context, r: Resort) = r.osmType in favs(ctx)
    fun toggleFav(ctx: Context, r: Resort): Boolean {
        val s = favs(ctx).toMutableSet(); val on = s.add(r.osmType) || run { s.remove(r.osmType); false }
        ctx.getSharedPreferences("ski", 0).edit().putStringSet("favs", s).apply(); return on
    }
    fun bundledResorts(ctx: Context): List<Resort> = bundled ?: try {
        val a = JSONArray(ctx.assets.open("resorts/index.json").bufferedReader().use { it.readText() })
        List(a.length()) { i -> val o = a.getJSONObject(i)
            val r = Resort("bundled:" + o.getString("id"), 0, o.getString("name"), o.getDouble("lat"), o.getDouble("lon"))
            bundledSize[r.osmType] = o.optInt("runs") + o.optInt("lifts")
            bundledCounts[r.osmType] = o.optInt("runs") to o.optInt("lifts")
            o.optString("country").takeIf { it.isNotBlank() }?.let { bundledCountry[r.osmType] = it }
            o.optString("web").takeIf { it.startsWith("http") }?.let { bundledWeb[r.osmType] = it }
            r }.let { it + aliases(it) } + worldResorts(ctx)
    } catch (e: Exception) { emptyList() }.also { bundled = it }

    /** Villages OpenStreetMap maps inside a bigger area: listed under their own name, opening that area's map. */
    private val ALIASES = listOf(Triple("LA TANIA", "COURCHEVEL", 45.4316 to 6.5947))
    private fun aliases(all: List<Resort>): List<Resort> = ALIASES.mapNotNull { (name, target, ll) ->
        all.firstOrNull { it.name == target }?.copy(name = name, lat = ll.first, lon = ll.second)
    }

    /** Ski areas outside Europe/TR/GE: listed in the APK, runs and lifts downloaded from OpenStreetMap on first open. */
    private fun worldResorts(ctx: Context): List<Resort> = try {
        val a = JSONArray(ctx.assets.open("resorts/world.json").bufferedReader().use { it.readText() })
        List(a.length()) { i -> val o = a.getJSONArray(i)
            val r = Resort("world:" + o.getString(0), 0, o.getString(1), o.getDouble(2), o.getDouble(3))
            bundledSize[r.osmType] = o.optInt(5) + o.optInt(6)
            bundledCounts[r.osmType] = o.optInt(5) to o.optInt(6)
            o.optString(4).takeIf { it.isNotBlank() }?.let { bundledCountry[r.osmType] = it }
            o.optString(7).takeIf { it.startsWith("http") }?.let { bundledWeb[r.osmType] = it }
            r }
    } catch (e: Exception) { emptyList() }

    /** True when the resort's runs/lifts still have to be downloaded (not in the APK, not cached yet). */
    fun needsDownload(ctx: Context, r: Resort) = r.osmType.startsWith("world:") && !File(ctx.filesDir, "resort-${r.osmType}-${r.osmId}.json").exists()

    /** Runs + lifts of a bundled resort, or -1 if unknown. */
    fun size(r: Resort): Int = bundledSize[r.osmType] ?: -1
    fun counts(r: Resort): Pair<Int, Int>? = bundledCounts[r.osmType]
    private val bundledCountry = HashMap<String, String>()
    fun country(r: Resort): String? = bundledCountry[r.osmType]

    /** Ranking distance: a big resort a bit further away beats a lone nameless drag lift.
     *  Inside an area (under 1.5 km) plain distance wins. */
    private fun rank(r: Resort, d: Double): Double {
        if (d < 1500) return d
        val size = bundledSize[r.osmType] ?: 1
        val unnamed = if (r.name == "SKI AREA") 2.0 else 1.0
        return d * unnamed / Math.sqrt(1.0 + size)
    }

    /** Bundled resorts within the radius, best first (empty when none: no live query). */
    fun nearby(ctx: Context, lat: Double, lon: Double, radiusM: Int = 100_000): List<Pair<Resort, Double>> {
        val b = bundledResorts(ctx).map { it to distanceM(lat, lon, it.lat, it.lon) }.filter { it.second <= radiusM }
            .sortedBy { rank(it.first, it.second) }
        return b   // the APK lists every ski area OpenSkiMap knows (Europe + world): no slow live OpenStreetMap query when none is near
    }

    private fun loadBundled(r: Resort): ResortMap {
        val id = r.osmType.removePrefix("bundled:")
        return parseCompact(r, JSONObject(ctxApp!!.assets.open("resorts/$id.json").bufferedReader().use { it.readText() }))
    }

    /** Our own compact format {r:[[name,kind,[lat,lon,...],meta?]], l:[...]} (bundled assets and the world-data branch). */
    private fun parseCompact(r: Resort, o: JSONObject): ResortMap {
        val list = ArrayList<Element>()
        for ((key, lift) in listOf("l" to true, "r" to false)) {
            val a = o.getJSONArray(key)
            for (i in 0 until a.length()) {
                val e = a.getJSONArray(i); val f = e.getJSONArray(2)
                if (f.length() < 4) continue
                val n = f.length() / 2
                val nm = e.getString(0).ifBlank { if (lift) "LIFT" else "RUN" }
                val meta = e.optJSONObject(3)
                list.add(Element(list.size, lift, nm, e.getString(1), DoubleArray(n) { f.getDouble(2 * it) }, DoubleArray(n) { f.getDouble(2 * it + 1) },
                    meta?.optInt("o") ?: 0, meta?.optString("s") ?: "", meta?.optInt("b") == 1, meta?.optInt("h") == 1))
            }
        }
        return ResortMap(r, list)
    }
    private var ctxApp: Context? = null

    /** Ski areas (landuse=winter_sports) within radius, nearest first, from live OpenStreetMap. */
    fun nearbyResorts(lat: Double, lon: Double, radiusM: Int = 100_000): List<Pair<Resort, Double>> {
        val q = """
            [out:json][timeout:60];
            (way["landuse"="winter_sports"]["name"](around:$radiusM,$lat,$lon);
             relation["landuse"="winter_sports"]["name"](around:$radiusM,$lat,$lon););
            out tags center;
        """.trimIndent()
        val els = JSONObject(Http.post(OVERPASS, "data=" + URLEncoder.encode(q, "UTF-8"))).getJSONArray("elements")
        val out = ArrayList<Pair<Resort, Double>>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i); val c = e.optJSONObject("center") ?: continue
            val r = Resort(e.getString("type"), e.getLong("id"), name(e.optJSONObject("tags"), "SKI AREA"),
                c.getDouble("lat"), c.getDouble("lon"))
            out.add(r to distanceM(lat, lon, r.lat, r.lon))
        }
        return out.distinctBy { it.first.name }.sortedBy { it.second }
    }

    /** Piste maps for resorts outside the bundle, built by CI from OpenSkiMap (branch world-data). */
    // our own hosting (the code repo is private); GitHub as a fallback while it is still public
    private val WORLD_URLS = listOf("https://snowslope-dev.web.app/w/", "https://raw.githubusercontent.com/damtrx/ski-conditions/world-data/")
    private val OVERPASS_MIRRORS = listOf(OVERPASS, "https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter")

    /** Runs and lifts within 6 km of the resort centre. Cached on the phone so it works without signal. */
    fun load(ctx: Context, r: Resort, allowNetwork: Boolean = true): ResortMap? {
        ctxApp = ctx.applicationContext
        if (r.osmType.startsWith("bundled:")) { remember(ctx, r); return loadBundled(r) }
        val f = File(ctx.filesDir, "resort-${r.osmType}-${r.osmId}.json")
        // world resorts: our prebuilt file first (fast, reliable), Overpass only as a fallback
        if (r.osmType.startsWith("world:")) {
            if (!f.exists() && allowNetwork) for (u in WORLD_URLS) try {
                val t = Http.get(u + r.osmType.removePrefix("world:") + ".json")
                if (t.trimStart().startsWith("{\"r\"")) { f.writeText(t); break }
            } catch (_: Exception) {}
            if (f.exists()) {
                val o = JSONObject(f.readText())
                if (o.has("r")) { remember(ctx, r); return parseCompact(r, o) }
            }
        }
        val txt = if (allowNetwork) try {
            val q = """
                [out:json][timeout:90];
                (way["piste:type"="downhill"](around:6000,${r.lat},${r.lon});
                 way["aerialway"](around:6000,${r.lat},${r.lon}););
                out tags geom;
            """.trimIndent()
            var last: Exception? = null; var got: String? = null
            for (u in OVERPASS_MIRRORS) {
                got = try { Http.post(u, "data=" + URLEncoder.encode(q, "UTF-8")) } catch (e: Exception) { last = e; null }
                if (got != null && got.trimStart().startsWith("{")) break else got = null
            }
            (got ?: throw (last ?: Exception("No map data"))).also { f.writeText(it) }
        } catch (e: Exception) { if (f.exists()) f.readText() else throw e }
        else if (f.exists()) f.readText() else return null
        val els = JSONObject(txt).getJSONArray("elements")
        val list = ArrayList<Element>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i); val t = e.optJSONObject("tags") ?: continue
            val g = e.optJSONArray("geometry") ?: continue
            if (g.length() < 2) continue
            val lat = DoubleArray(g.length()) { g.getJSONObject(it).getDouble("lat") }
            val lon = DoubleArray(g.length()) { g.getJSONObject(it).getDouble("lon") }
            val lift = t.optString("aerialway")
            if (lift in LIFTS) list.add(Element(list.size, true, name(t, "LIFT"), lift, lat, lon))
            else if (t.optString("piste:type") == "downhill" && t.optString("area") != "yes")
                list.add(Element(list.size, false, name(t, "RUN"), t.optString("piste:difficulty"), lat, lon))
        }
        remember(ctx, r)
        return ResortMap(r, list)
    }

    /** Remember the last resort for offline start. */
    private fun remember(ctx: Context, r: Resort) {
        ctx.getSharedPreferences("ski", 0).edit()
            .putString("resort", JSONObject().put("t", r.osmType).put("id", r.osmId).put("n", r.name)
                .put("lat", r.lat).put("lon", r.lon).toString()).apply()
    }

    fun lastResort(ctx: Context): Resort? = ctx.getSharedPreferences("ski", 0).getString("resort", null)?.let {
        val o = JSONObject(it); Resort(o.getString("t"), o.getLong("id"), o.getString("n"), o.getDouble("lat"), o.getDouble("lon"))
    }

    /** Which run or lift is closest (within maxM)? Prefers the previous one to avoid flicker. */
    fun locate(m: ResortMap, lat: Double, lon: Double, prev: Element?, maxM: Double = 45.0): Element? {
        var best: Element? = null; var bd = Double.MAX_VALUE
        for (e in m.elements) {
            var d = distToLine(lat, lon, e)
            if (e === prev) d -= 15
            if (d < bd) { bd = d; best = e }
        }
        return if (bd <= maxM) best else null
    }
}

/** Route over runs and lifts: from the end of one element you can join a lift's bottom station or any point of a run. */
class SkiGraph(private val m: ResortMap) {
    private val adj: List<List<Pair<Int, Double>>>
    private val JOIN = 120.0
    private val WALK = 450.0

    init {
        val n = m.elements.size
        adj = List(n) { ArrayList<Pair<Int, Double>>() }
        // bounding box per element, grown by WALK, so far-away pairs skip the per-point distance (big resorts froze the app here)
        val g = WALK / 111_320.0
        val box = m.elements.map { e -> doubleArrayOf(e.lat.min() - g, e.lat.max() + g,
            e.lon.min() - g / Math.cos(Math.toRadians(e.lat[0])).coerceAtLeast(0.2), e.lon.max() + g / Math.cos(Math.toRadians(e.lat[0])).coerceAtLeast(0.2)) }
        for (a in m.elements) {
            val eLat = a.lat.last(); val eLon = a.lon.last()
            for (b in m.elements) {
                if (a === b) continue
                val bb = box[b.id]
                if (eLat < bb[0] || eLat > bb[1] || eLon < bb[2] || eLon > bb[3]) continue
                val d = if (b.isLift) distanceM(eLat, eLon, b.lat[0], b.lon[0]) else distToLine(eLat, eLon, b)
                if (d <= JOIN) (adj[a.id] as ArrayList).add(b.id to (b.length * (if (b.isLift) 0.3 else 1.0) + d))
                else if (b.isLift && d <= WALK) (adj[a.id] as ArrayList).add(b.id to (b.length * 0.3 + d * 6))
            }
        }
    }

    /** Elements to follow from `from` (exclusive) to `to` (inclusive), or null. */
    fun route(from: Element, to: Element): List<Element>? {
        val dist = HashMap<Int, Double>(); val prev = HashMap<Int, Int>()
        val pq = java.util.PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        dist[from.id] = 0.0; pq.add(0.0 to from.id)
        while (pq.isNotEmpty()) {
            val (d, v) = pq.poll()
            if (v == to.id) break
            if (d > (dist[v] ?: Double.MAX_VALUE)) continue
            for ((u, w) in adj[v]) {
                val nd = d + w
                if (nd < (dist[u] ?: Double.MAX_VALUE)) { dist[u] = nd; prev[u] = v; pq.add(nd to u) }
            }
        }
        if (to.id != from.id && prev[to.id] == null) return null
        val path = ArrayList<Element>(); var c = to.id
        while (c != from.id) { path.add(m.elements[c]); c = prev[c] ?: return null }
        return path.reversed()
    }

    /** Off piste: start from the element nearest to us. */
    fun nearest(lat: Double, lon: Double): Element? = m.elements.minByOrNull { distToLine(lat, lon, it) }
}

/** GPX route the Suunto app can import (then it syncs to the watch and shows on its map). */
object Gpx {
    data class Wpt(val lat: Double, val lon: Double, val name: String)

    fun route(name: String, startLat: Double, startLon: Double, path: List<Element>, wpts: List<Wpt> = emptyList()): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"SnowSlope-DEV\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        // Waypoints carry the day's conditions; the Suunto app shows them as POIs on the watch map.
        for (w in wpts) sb.append("<wpt lat=\"%.6f\" lon=\"%.6f\"><name>".format(java.util.Locale.US, w.lat, w.lon)).append(esc(w.name)).append("</name></wpt>\n")
        sb.append("<trk><name>").append(esc(name)).append("</name><trkseg>\n")
        fun pt(la: Double, lo: Double) = sb.append("<trkpt lat=\"%.6f\" lon=\"%.6f\"/>\n".format(java.util.Locale.US, la, lo))
        pt(startLat, startLon)
        var lastLat = startLat; var lastLon = startLon
        for (e in path) {
            // join a run where it is closest to where we are, then follow it down
            var i0 = 0
            if (!e.isLift) i0 = e.lat.indices.minByOrNull { distanceM(lastLat, lastLon, e.lat[it], e.lon[it]) } ?: 0
            for (i in i0 until e.lat.size) pt(e.lat[i], e.lon[i])
            lastLat = e.lat.last(); lastLon = e.lon.last()
        }
        sb.append("</trkseg></trk>\n</gpx>\n")
        return sb.toString()
    }
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
