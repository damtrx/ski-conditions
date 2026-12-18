package app.snowslopedev

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/**
 * Offline resort maps (Settings › Offline maps).
 * 2D: tiles go into osmdroid's own cache (SqlTileWriter). 3D: tiles go to filesDir/off3d and the 3D WebView serves them
 * through [intercept] (which also caches what you browse in cacheDir/t3d).
 * Only Topo or Satellite are downloaded: OpenStreetMap's tile policy forbids bulk downloads. Zoom 10-16 only (policy: no bulk at 17+).
 */
object Offline {
    private const val ZMIN = 10; private const val ZMAX = 16; private const val DEM_MAX = 14
    private val TOPO3D = listOf("a", "b", "c").map { "https://$it.tile.opentopomap.org/{z}/{x}/{y}.png" }
    private const val SAT3D = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
    private const val DEM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
    private val HOSTS = listOf("tile.opentopomap.org", "tile.openstreetmap.org", "arcgisonline.com", "elevation-tiles-prod", "demotiles.maplibre.org")

    @Volatile var running: String? = null; private set       // resort name being downloaded
    @Volatile var done = 0; @Volatile var total = 0
    var listener: (() -> Unit)? = null                         // called on any thread; post to main yourself
    private val pool = Executors.newSingleThreadExecutor()

    private fun prefs(c: Context) = c.getSharedPreferences("offline", 0)
    fun key(r: Resort) = "${r.osmType}:${r.osmId}"
    /** Downloaded resorts: key -> JSON {n, t (ms), c (tiles), s (look), b [s,w,n,e]}. */
    fun list(c: Context): List<Pair<String, JSONObject>> = prefs(c).all.mapNotNull { (k, v) -> try { k to JSONObject(v as String) } catch (e: Exception) { null } }
        .sortedBy { it.second.optString("n") }
    fun has(c: Context, r: Resort) = prefs(c).contains(key(r))

    private fun ua() = org.osmdroid.config.Configuration.getInstance().userAgentValue ?: "SnowSlope-DEV"
    private fun fetch1(url: String): ByteArray? = try {
        (URL(url).openConnection() as HttpURLConnection).run {
            setRequestProperty("User-Agent", ua()); connectTimeout = 10000; readTimeout = 15000
            if (responseCode == 200) inputStream.use { it.readBytes() } else null
        }
    } catch (e: Exception) { null }
    /** Up to 3 tries (busy tile servers answer 429/5xx to bursts). */
    private fun fetch(url: String, tries: Int = 1): ByteArray? {
        for (k in 0 until tries) { fetch1(url)?.let { return it }; if (k < tries - 1) Thread.sleep(1500L * (k + 1)) }
        return null
    }

    private fun tx(lon: Double, z: Int) = floor((lon + 180) / 360 * (1 shl z)).toInt()
    private fun ty(lat: Double, z: Int): Int { val r = Math.toRadians(lat); return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * (1 shl z)).toInt() }
    private fun tiles(b: DoubleArray, z0: Int, z1: Int) = sequence {
        for (z in z0..z1) for (x in tx(b[1], z)..tx(b[3], z)) for (y in ty(b[2], z)..ty(b[0], z)) yield(Triple(z, x, y))
    }
    private fun url(t: String, z: Int, x: Int, y: Int) = t.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
    private fun file3d(c: Context, url: String, offline: Boolean): File {
        val u = URL(url); val name = (u.host + u.path).replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(if (offline) File(c.filesDir, "off3d") else File(c.cacheDir, "t3d"), name)
    }

    /** Resort area: all runs and lifts, plus ~1 km around. */
    fun bbox(m: ResortMap): DoubleArray {
        val la = m.elements.flatMap { it.lat.toList() }; val lo = m.elements.flatMap { it.lon.toList() }
        if (la.isEmpty()) return doubleArrayOf(m.resort.lat - 0.03, m.resort.lon - 0.04, m.resort.lat + 0.03, m.resort.lon + 0.04)
        return doubleArrayOf(la.min() - 0.01, lo.min() - 0.013, la.max() + 0.01, lo.max() + 0.013)
    }

    /** Download a resort: map data, places, 2D tiles and 3D terrain + tiles in the chosen look (topo or satellite). */
    fun download(ctx: Context, r: Resort, force: Boolean = false) {
        val c = ctx.applicationContext
        if (running != null) return
        running = r.name; done = 0; total = 0; listener?.invoke()
        pool.execute {
            var ok = 0
            try {
                val keep = c.getSharedPreferences("ski", 0).getString("resort", null)      // load() remembers the resort; keep the current one
                val m = SkiData.load(c, r)
                c.getSharedPreferences("ski", 0).edit().putString("resort", keep).apply()
                if (m == null) { running = null; listener?.invoke(); return@execute }
                try { Poi.load(c, m) } catch (e: Exception) {}
                try { Elevations.fetch(c, m) } catch (e: Exception) {}
                val b = bbox(m)
                val sat = MapStyles.chosen(c).id == "satellite"
                val src2d: org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase = if (sat) MapStyles.SAT else MapStyles.TOPO
                val jobs = ArrayList<() -> Boolean>(); f2d.set(0); f3d.set(0); fDem.set(0)
                val writer = org.osmdroid.tileprovider.modules.SqlTileWriter()
                for ((z, x, y) in tiles(b, ZMIN, ZMAX)) jobs += fun(): Boolean {
                    val idx = org.osmdroid.util.MapTileIndex.getTileIndex(z, x, y)
                    if (!force && writer.exists(src2d, idx)) return true
                    val bytes = fetch(src2d.getTileURLString(idx), 3)
                    if (bytes == null) f2d.incrementAndGet()
                    return bytes != null && writer.saveFile(src2d, idx, bytes.inputStream(), System.currentTimeMillis() + 30L * 86_400_000)
                }
                val t3d = if (sat) listOf(SAT3D) else TOPO3D
                for ((z, x, y) in tiles(b, ZMIN, DEM_MAX)) jobs += { save3d(c, url(DEM, z, x, y)).also { if (!it) fDem.incrementAndGet() } }
                var i = 0
                for ((z, x, y) in tiles(b, ZMIN, ZMAX)) { val t = t3d[i++ % t3d.size]; jobs += { save3d(c, url(t, z, x, y)).also { if (!it) f3d.incrementAndGet() } } }
                total = jobs.size; listener?.invoke()
                val workers = Executors.newFixedThreadPool(2); val n = AtomicInteger(); val good = AtomicInteger()
                jobs.forEach { j -> workers.execute { if (try { j() } catch (e: Exception) { false }) good.incrementAndGet(); done = n.incrementAndGet(); if (done % 10 == 0) listener?.invoke() } }
                workers.shutdown(); workers.awaitTermination(1, java.util.concurrent.TimeUnit.HOURS)
                try { writer.onDetach() } catch (e: Exception) {}
                ok = good.get()
                if (ok > 0) prefs(c).edit().putString(key(r), JSONObject().put("n", r.name).put("t", System.currentTimeMillis()).put("c", ok)
                    .put("s", if (sat) "Satellite" else "Topo").put("b", org.json.JSONArray(b.toList()))
                    .put("r", JSONObject().put("t", r.osmType).put("id", r.osmId).put("lat", r.lat).put("lon", r.lon)).toString()).apply()
            } finally { lastResult = ok to total; running = null; listener?.invoke() }
        }
    }
    @Volatile var lastResult: Pair<Int, Int>? = null
    val f2d = AtomicInteger(); val f3d = AtomicInteger(); val fDem = AtomicInteger()   // failed: 2D map, 3D map, 3D terrain

    private fun save3d(c: Context, url: String): Boolean {
        val f = file3d(c, url, true)
        if (f.exists() && f.length() > 0) return true
        val b = fetch(url, 3) ?: return false
        f.parentFile?.mkdirs(); f.writeBytes(b); return true
    }

    fun resortOf(o: JSONObject): Resort? = o.optJSONObject("r")?.let { Resort(it.getString("t"), it.getLong("id"), o.optString("n"), it.getDouble("lat"), it.getDouble("lon")) }

    /** Remove a resort's 3D files (2D tiles stay in osmdroid's cache, which trims itself). */
    fun remove(c: Context, k: String) {
        val o = try { JSONObject(prefs(c).getString(k, null) ?: return) } catch (e: Exception) { return }
        prefs(c).edit().remove(k).apply()
        val a = o.optJSONArray("b") ?: return
        val b = DoubleArray(4) { a.getDouble(it) }
        val others = list(c).mapNotNull { it.second.optJSONArray("b")?.let { x -> DoubleArray(4) { i -> x.getDouble(i) } } }
        pool.execute {
            for (t in TOPO3D + SAT3D + DEM) for ((z, x, y) in tiles(b, ZMIN, ZMAX)) {
                if (others.any { o2 -> x in tx(o2[1], z)..tx(o2[3], z) && y in ty(o2[2], z)..ty(o2[0], z) }) continue
                file3d(c, url(t, z, x, y), true).delete()
            }
        }
    }

    fun sizeMb(c: Context): Double = (File(c.filesDir, "off3d").listFiles()?.sumOf { it.length() } ?: 0L) / 1048576.0

    /** 3D WebView: serve tiles from the offline files or the browse cache; otherwise fetch, keep in cacheDir and serve. */
    fun intercept(c: Context, url: String): android.webkit.WebResourceResponse? {
        if (!url.startsWith("https://") || HOSTS.none { url.contains(it) }) return null
        return try {
            val off = file3d(c, url, true); val tmp = file3d(c, url, false)
            val bytes = when {
                off.exists() && off.length() > 0 -> off.readBytes()
                tmp.exists() && tmp.length() > 0 && System.currentTimeMillis() - tmp.lastModified() < 30L * 86_400_000 -> tmp.readBytes()
                else -> fetch(url)?.also { tmp.parentFile?.mkdirs(); tmp.writeBytes(it) } ?: (if (tmp.exists()) tmp.readBytes() else return null)
            }
            val mime = if (url.endsWith(".pbf")) "application/x-protobuf" else if (url.contains("arcgisonline")) "image/jpeg" else "image/png"
            android.webkit.WebResourceResponse(mime, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), bytes.inputStream())
        } catch (e: Exception) { null }
    }
}
