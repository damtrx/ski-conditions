package app.snowslopedev

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Weather on the map, the way wind maps show it: a smooth colour field for the chosen layer
 * plus animated wind streaks drifting with the wind. Data: Open-Meteo hourly forecast on a 9×9 grid
 * around the visible map, 3 days ahead (slider picks the hour).
 */
class WeatherLayer(private val ctx: Context, private val map: MapView) : Overlay() {

    /** A colour scale: stops of (value, colour) in the layer's base unit. */
    class Scale(val stops: List<Pair<Double, Int>>, val ticks: List<Double>, val fmt: (Double) -> String) {
        val lo = stops.first().first; val hi = stops.last().first
        /** 256-entry lookup from lo..hi. */
        val lut = IntArray(256) { i -> at(lo + (hi - lo) * i / 255.0) }
        fun at(v: Double): Int {
            if (v <= stops.first().first) return stops.first().second
            for (k in 1 until stops.size) if (v <= stops[k].first) {
                val (a, ca) = stops[k - 1]; val (b, cb) = stops[k]; val t = ((v - a) / (b - a)).toFloat()
                return Color.argb((Color.alpha(ca) + (Color.alpha(cb) - Color.alpha(ca)) * t).toInt(),
                    (Color.red(ca) + (Color.red(cb) - Color.red(ca)) * t).toInt(),
                    (Color.green(ca) + (Color.green(cb) - Color.green(ca)) * t).toInt(),
                    (Color.blue(ca) + (Color.blue(cb) - Color.blue(ca)) * t).toInt())
            }
            return stops.last().second
        }
        fun colour(v: Double): Int = lut[(((v - lo) / (hi - lo)) * 255).toInt().coerceIn(0, 255)]
    }

    enum class Layer(val title: String, val unit: String) {
        WIND("Wind", "km/h"), GUST("Gusts", "km/h"), TEMP("Temperature", "°C"), SNOW("Snowfall", "cm/h"), RAIN("Rain", "mm/h"), CLOUD("Clouds", "%")
    }

    companion object {
        private fun rgb(r: Int, g: Int, b: Int) = Color.rgb(r, g, b)
        private fun kmh(ms: Double) = "${(ms * 3.6).roundToInt()}"
        // Wind for skiers (stops in km/h, stored in m/s): calm = clear map, then green -> yellow -> orange -> red (lifts may stop) -> purple (storm)
        private fun k(kmh: Double) = kmh / 3.6
        val WIND_SCALE = Scale(listOf(k(0.0) to Color.argb(0, 120, 200, 120), k(8.0) to Color.argb(0, 120, 200, 120), k(15.0) to Color.argb(150, 110, 200, 110),
            k(25.0) to Color.argb(185, 205, 215, 60), k(35.0) to Color.argb(205, 250, 175, 40), k(45.0) to Color.argb(215, 240, 100, 40),
            k(60.0) to Color.argb(225, 215, 40, 50), k(80.0) to Color.argb(235, 150, 40, 160), k(100.0) to Color.argb(240, 90, 30, 120)),
            listOf(k(15.0), k(30.0), k(45.0), k(60.0), k(80.0))) { kmh(it) }
        /** Plain words for a wind speed in m/s. */
        fun windWord(ms: Double): String { val v = ms * 3.6; return when {
            v < 10 -> "calm"; v < 20 -> "light"; v < 30 -> "breezy"; v < 45 -> "strong"; v < 60 -> "very strong · lifts may stop"; else -> "storm · lifts likely closed" } }
        // Temperature (°C): purples deep cold, blues to 0, greens mild, yellow-orange-red warm
        val TEMP_SCALE = Scale(listOf(-40.0 to rgb(162, 70, 145), -30.0 to rgb(143, 89, 169), -20.0 to rgb(157, 219, 217), -15.0 to rgb(106, 191, 181),
            -10.0 to rgb(100, 166, 189), -5.0 to rgb(93, 133, 198), 0.0 to rgb(68, 125, 99), 10.0 to rgb(128, 147, 24), 21.0 to rgb(243, 183, 4),
            30.0 to rgb(232, 83, 25), 40.0 to rgb(71, 14, 0)), listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0)) { "${it.roundToInt()}" }
        // Precipitation (mm/h, snow cm/h): clear below a trace, then blue, teal, green, yellow, red, magenta
        val RAIN_SCALE = Scale(listOf(0.0 to Color.TRANSPARENT, 0.1 to Color.argb(0, 60, 116, 160), 0.3 to rgb(60, 116, 160), 1.0 to rgb(59, 161, 161),
            2.0 to rgb(59, 161, 61), 4.0 to rgb(130, 161, 59), 7.0 to rgb(161, 161, 59), 10.0 to rgb(161, 59, 59), 20.0 to rgb(161, 59, 141)),
            listOf(0.5, 2.0, 5.0, 10.0, 20.0)) { if (it < 1) "%.1f".format(it) else "${it.roundToInt()}" }
        val SNOW_SCALE = Scale(listOf(0.0 to Color.TRANSPARENT, 0.05 to Color.argb(0, 120, 170, 255), 0.2 to rgb(120, 170, 255), 0.5 to rgb(70, 120, 230),
            1.0 to rgb(110, 70, 210), 2.0 to rgb(190, 60, 200), 4.0 to rgb(240, 120, 220), 6.0 to rgb(255, 230, 250)),
            listOf(0.2, 0.5, 1.0, 2.0, 4.0)) { if (it < 1) "%.1f".format(it) else "${it.roundToInt()}" }
        val CLOUD_SCALE = Scale(listOf(0.0 to Color.argb(0, 200, 200, 200), 20.0 to Color.argb(0, 200, 200, 200), 50.0 to Color.argb(150, 175, 180, 188),
            80.0 to Color.argb(210, 215, 218, 222), 100.0 to Color.argb(235, 245, 246, 248)), listOf(25.0, 50.0, 75.0, 100.0)) { "${it.roundToInt()}" }
        const val N = 9
        const val HOURS = 72
    }

    fun scale(l: Layer) = when (l) { Layer.WIND, Layer.GUST -> WIND_SCALE; Layer.TEMP -> TEMP_SCALE; Layer.SNOW -> SNOW_SCALE; Layer.RAIN -> RAIN_SCALE; Layer.CLOUD -> CLOUD_SCALE }

    // ---- data (grid j = row from north, i = column from west) ----
    private class Grid(val n: Double, val s: Double, val w: Double, val e: Double, val times: List<String>,
                       val v: Map<String, Array<DoubleArray>>)   // var -> [point][hour]
    private var grid: Grid? = null
    private var loading = false
    var layer: Layer? = null; private set
    var hour = 0; private set
    var listener: (() -> Unit)? = null
    var paused = false
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun setLayer(l: Layer?) { layer = l; fieldBmp = null; resetParticles(); if (l != null) refresh(); map.invalidate(); listener?.invoke() }
    fun setHour(h: Int) { hour = h.coerceIn(0, HOURS - 1); fieldBmp = null; map.invalidate(); listener?.invoke() }

    /** Call after the map moved or zoomed: fetch again when the view left the loaded area. */
    fun refresh() {
        if (layer == null || loading) return
        val bb = map.boundingBox
        val clat = (bb.latNorth + bb.latSouth) / 2; val clon = (bb.lonEast + bb.lonWest) / 2
        val half = max(max(bb.latNorth - bb.latSouth, bb.lonEast - bb.lonWest) * 0.8, 0.25)
        grid?.let { g ->
            val gh = (g.n - g.s) / 2
            val inside = clat in g.s + gh * 0.4..g.n - gh * 0.4 && clon in g.w + gh * 0.4..g.e - gh * 0.4
            if (inside && half in gh * 0.5..gh * 2.0 && System.currentTimeMillis() - fetchedAt < 3 * 3600_000L) return
        }
        loading = true; listener?.invoke()
        val n = clat + half; val s = clat - half; val w = clon - half; val e = clon + half
        io.execute {
            val g = try { fetch(n, s, w, e) } catch (ex: Exception) { null }
            main.post {
                loading = false
                if (g != null) { grid = g; fetchedAt = System.currentTimeMillis(); fieldBmp = null; resetParticles() }
                else error = "Weather couldn't load"
                map.invalidate(); listener?.invoke()
            }
        }
    }
    private var fetchedAt = 0L
    var error: String? = null; private set
    val isLoading get() = loading

    private fun fetch(n: Double, s: Double, w: Double, e: Double): Grid {
        val lats = ArrayList<String>(); val lons = ArrayList<String>()
        for (j in 0 until N) for (i in 0 until N) {
            lats += "%.3f".format(java.util.Locale.US, n - (n - s) * j / (N - 1)); lons += "%.3f".format(java.util.Locale.US, w + (e - w) * i / (N - 1))
        }
        val vars = listOf("temperature_2m", "wind_speed_10m", "wind_direction_10m", "wind_gusts_10m", "rain", "snowfall", "cloud_cover")
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${lats.joinToString(",")}&longitude=${lons.joinToString(",")}" +
            "&hourly=${vars.joinToString(",")}&wind_speed_unit=ms&forecast_days=4&timezone=auto"
        val body = Http.get(url).trim()
        val arr = if (body.startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
        // start at the current hour (local time of the area)
        val h0 = arr.getJSONObject(0).getJSONObject("hourly")
        val t = h0.getJSONArray("time")
        val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone(arr.getJSONObject(0).optString("timezone", "UTC"))
        }.format(java.util.Date())
        var start = 0
        for (k in 0 until t.length()) if (t.getString(k).startsWith(now)) { start = k; break }
        val hours = min(HOURS, t.length() - start)
        val times = List(hours) { t.getString(start + it) }
        val v = vars.associateWith { name ->
            Array(arr.length()) { p ->
                val a = arr.getJSONObject(p).getJSONObject("hourly").getJSONArray(name)
                DoubleArray(hours) { k -> if (a.isNull(start + k)) 0.0 else a.getDouble(start + k) }
            }
        }
        error = null
        return Grid(n, s, w, e, times, v)
    }

    // ---- sampling ----
    private fun value(g: Grid, name: String, gx: Double, gy: Double): Double {
        val a = g.v[name] ?: return 0.0
        val h = hour.coerceAtMost(g.times.size - 1)
        val x = (gx * (N - 1)).coerceIn(0.0, N - 1.0); val y = (gy * (N - 1)).coerceIn(0.0, N - 1.0)
        val i = min(x.toInt(), N - 2); val j = min(y.toInt(), N - 2); val fx = x - i; val fy = y - j
        fun p(ii: Int, jj: Int) = a[jj * N + ii][h]
        return (p(i, j) * (1 - fx) + p(i + 1, j) * fx) * (1 - fy) + (p(i, j + 1) * (1 - fx) + p(i + 1, j + 1) * fx) * fy
    }
    /** Wind vector (east, north) in m/s; interpolated by components so directions blend correctly. */
    private var uv: Array<DoubleArray>? = null
    private var uvHour = -1
    private fun wind(g: Grid, gx: Double, gy: Double): Pair<Double, Double> {
        if (uv == null || uvHour != hour) {
            val h = hour.coerceAtMost(g.times.size - 1)
            val sp = g.v["wind_speed_10m"]!!; val dir = g.v["wind_direction_10m"]!!
            uv = Array(N * N) { p -> val r = Math.toRadians(dir[p][h]); doubleArrayOf(-sp[p][h] * sin(r), -sp[p][h] * cos(r)) }
            uvHour = hour
        }
        val a = uv!!
        val x = (gx * (N - 1)).coerceIn(0.0, N - 1.0); val y = (gy * (N - 1)).coerceIn(0.0, N - 1.0)
        val i = min(x.toInt(), N - 2); val j = min(y.toInt(), N - 2); val fx = x - i; val fy = y - j
        fun c(k: Int) = (a[j * N + i][k] * (1 - fx) + a[j * N + i + 1][k] * fx) * (1 - fy) + (a[(j + 1) * N + i][k] * (1 - fx) + a[(j + 1) * N + i + 1][k] * fx) * fy
        return c(0) to c(1)
    }
    private fun layerValue(g: Grid, l: Layer, gx: Double, gy: Double) = when (l) {
        Layer.WIND -> { val (u, v) = wind(g, gx, gy); hypot(u, v) }
        Layer.GUST -> value(g, "wind_gusts_10m", gx, gy)
        Layer.TEMP -> value(g, "temperature_2m", gx, gy)
        Layer.SNOW -> value(g, "snowfall", gx, gy)
        Layer.RAIN -> value(g, "rain", gx, gy)
        Layer.CLOUD -> value(g, "cloud_cover", gx, gy)
    }

    /** "18 km/h from NW" etc. at a point, for the panel. */
    fun describe(p: GeoPoint): String? {
        val g = grid ?: return null; val l = layer ?: return null
        val gx = (p.longitude - g.w) / (g.e - g.w); val gy = (g.n - p.latitude) / (g.n - g.s)
        if (gx !in 0.0..1.0 || gy !in 0.0..1.0) return null
        val v = layerValue(g, l, gx, gy)
        val (u, vv) = wind(g, gx, gy)
        val from = (Math.toDegrees(atan2(-u, -vv)) + 360) % 360
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val windTxt = "${(hypot(u, vv) * 3.6).roundToInt()} km/h ${dirs[((from + 22.5) / 45).toInt() % 8]}"
        return when (l) {
            Layer.WIND -> "$windTxt · ${windWord(v)}"
            Layer.GUST -> "gusts ${(v * 3.6).roundToInt()} km/h · ${windWord(v)}"
            Layer.TEMP -> "${"%.0f".format(v)} °C · wind $windTxt"
            Layer.SNOW -> "${"%.1f".format(v)} cm/h"
            Layer.RAIN -> "${"%.1f".format(v)} mm/h"
            Layer.CLOUD -> "${v.roundToInt()}% cloud"
        }
    }
    fun timeLabel(): String {
        val g = grid ?: return if (loading) "Loading…" else ""
        val t = g.times.getOrNull(hour) ?: return ""
        return try {
            val d = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.US).parse(t)!!
            java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault()).format(d) + if (hour == 0) " · now" else " · +${hour} h"
        } catch (e: Exception) { t }
    }
    val hours get() = grid?.times?.size ?: HOURS

    // ---- drawing: colour field ----
    private var fieldBmp: Bitmap? = null
    private val fieldPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 170 }
    private fun buildField(g: Grid, l: Layer): Bitmap {
        val W = 96; val bmp = Bitmap.createBitmap(W, W, Bitmap.Config.ARGB_8888); val px = IntArray(W * W); val sc = scale(l)
        for (y in 0 until W) for (x in 0 until W) px[y * W + x] = sc.colour(layerValue(g, l, x / (W - 1.0), y / (W - 1.0)))
        bmp.setPixels(px, 0, W, 0, 0, W, W); return bmp
    }

    // ---- drawing: wind streaks ----
    private val P = 420; private val TRAIL = 7
    private val gxs = Array(P) { DoubleArray(TRAIL) }; private val gys = Array(P) { DoubleArray(TRAIL) }
    private val age = IntArray(P); private val life = IntArray(P)
    private val rnd = java.util.Random()
    private val streak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 40, 60); strokeCap = Paint.Cap.ROUND; strokeWidth = ctx.resources.displayMetrics.density * 1.6f }
    private val seg = Array(TRAIL) { FloatArray(P * 4) }
    private fun resetParticles() { for (k in 0 until P) { age[k] = 0; life[k] = 0 } }

    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        scheduled = false
        val l = layer ?: return; val g = grid ?: return
        val pr = mv.projection
        val nw = pr.toPixels(GeoPoint(g.n, g.w), null); val se = pr.toPixels(GeoPoint(g.s, g.e), null)
        val w = (se.x - nw.x).toFloat(); val h = (se.y - nw.y).toFloat()
        if (w <= 0 || h <= 0) return
        val f = fieldBmp ?: buildField(g, l).also { fieldBmp = it }
        c.drawBitmap(f, null, RectF(nw.x.toFloat(), nw.y.toFloat(), se.x.toFloat(), se.y.toFloat()), fieldPaint)
        if (paused) return
        // streaks live in grid space (0..1), move in screen pixels: 10 m/s ≈ 2.6 dp per frame
        val d = mv.resources.displayMetrics.density; val k = 0.26 * d
        val counts = IntArray(TRAIL)
        val sw = mv.width.toFloat(); val sh = mv.height.toFloat()
        for (p in 0 until P) {
            if (age[p] >= life[p]) {
                // respawn somewhere on screen (unrotated pixels; a little beyond the edges for rotated maps)
                val sx = -0.2 * sw + rnd.nextDouble() * 1.4 * sw; val sy = -0.2 * sh + rnd.nextDouble() * 1.4 * sh
                val gx = (sx - nw.x) / w; val gy = (sy - nw.y) / h
                gxs[p].fill(gx); gys[p].fill(gy); age[p] = 0; life[p] = 40 + rnd.nextInt(70)
                if (gx !in 0.0..1.0 || gy !in 0.0..1.0) { life[p] = 0; continue }
            }
            val gx = gxs[p][0]; val gy = gys[p][0]
            val (u, v) = wind(g, gx, gy)
            System.arraycopy(gxs[p], 0, gxs[p], 1, TRAIL - 1); System.arraycopy(gys[p], 0, gys[p], 1, TRAIL - 1)
            gxs[p][0] = gx + u * k / w; gys[p][0] = gy - v * k / h
            age[p]++
            if (gxs[p][0] !in 0.0..1.0 || gys[p][0] !in 0.0..1.0) { age[p] = life[p]; continue }
            for (s in 0 until TRAIL - 1) {
                val a = seg[s]; val o = counts[s] * 4
                a[o] = (nw.x + gxs[p][s] * w).toFloat(); a[o + 1] = (nw.y + gys[p][s] * h).toFloat()
                a[o + 2] = (nw.x + gxs[p][s + 1] * w).toFloat(); a[o + 3] = (nw.y + gys[p][s + 1] * h).toFloat()
                counts[s]++
            }
        }
        for (s in 0 until TRAIL - 1) {
            streak.alpha = (200 * (1 - s / (TRAIL - 1f))).toInt()
            c.drawLines(seg[s], 0, counts[s] * 4, streak)
        }
        if (!scheduled) { scheduled = true; mv.postInvalidateDelayed(40) }
    }
    private var scheduled = false

    /** Colour bar with tick values, for the panel. */
    class Legend(c: Context) : View(c) {
        var scale: Scale? = null; set(v) { field = v; invalidate() }
        var unit = ""
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 10.5f * c.resources.displayMetrics.density; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        override fun onDraw(cv: Canvas) {
            val s = scale ?: return; val d = resources.displayMetrics.density
            val r = RectF(0f, 0f, width.toFloat(), height.toFloat())
            val n = 32
            bar.shader = LinearGradient(0f, 0f, r.width(), 0f, IntArray(n) { Color.argb(255, Color.red(s.lut[it * 255 / (n - 1)]), Color.green(s.lut[it * 255 / (n - 1)]), Color.blue(s.lut[it * 255 / (n - 1)])) .let { col -> if (Color.alpha(s.lut[it * 255 / (n - 1)]) < 40) Color.rgb(70, 74, 82) else col } },
                null, Shader.TileMode.CLAMP)
            cv.drawRoundRect(r, 8 * d, 8 * d, bar)
            val y = r.height() / 2 - (txt.descent() + txt.ascent()) / 2
            for (t in s.ticks) {
                val x = ((t - s.lo) / (s.hi - s.lo) * r.width()).toFloat().coerceIn(14 * d, r.width() - 14 * d)
                txt.setShadowLayer(2 * d, 0f, 0f, Color.BLACK); cv.drawText(s.fmt(t), x, y, txt)
            }
        }
    }
}
