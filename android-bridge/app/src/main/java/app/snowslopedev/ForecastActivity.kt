package app.snowslopedev

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 14-day snow forecast per elevation (top / mid / base), split into AM, PM and night.
 * Open-Meteo downscales temperature to the requested elevation; snow vs rain is decided
 * here from each hour's precipitation and temperature at that elevation (1 mm water ≈ 1 cm snow).
 */
class ForecastActivity : Activity() {
    data class Level(val label: String, val lat: Double, val lon: Double, val ele: Int)
    /** One period (AM/PM/night) at one level. */
    class Cell { var snow = 0.0; var rain = 0.0; var tMin = 99.0; var tMax = -99.0; var wind = 0.0; var gust = 0.0; var code = -1; var n = 0 }
    class DayFc(val date: String) {
        val cells = HashMap<Pair<Int, Int>, Cell>()          // (level, period) -> cell
        var fzMin = Double.MAX_VALUE; var fzMax = 0.0
        fun cell(l: Int, p: Int) = cells.getOrPut(l to p) { Cell() }
    }

    private var dp = 1f
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val PERIODS = arrayOf("AM", "PM", "NIGHT")
    private val SNOW = Color.rgb(125, 211, 252)
    private val RAIN = Color.rgb(96, 165, 250)

    private fun px(v: Int) = (v * dp).toInt()
    private fun round(c: Int, r: Float) = GradientDrawable().apply { setColor(c); cornerRadius = r * dp }
    private fun text(size: Float, colour: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(colour); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        Ui.edgeToEdge(this)
        val name = intent.getStringExtra("name") ?: "Resort"
        val tLat = intent.getDoubleExtra("topLat", 0.0); val tLon = intent.getDoubleExtra("topLon", 0.0)
        val bLat = intent.getDoubleExtra("baseLat", 0.0); val bLon = intent.getDoubleExtra("baseLon", 0.0)
        var tEle = intent.getDoubleExtra("topEle", Double.NaN); var bEle = intent.getDoubleExtra("baseEle", Double.NaN)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(12), px(12), px(24)) }
        list.addView(text(22f, Ui.ON, true).apply { text = name })
        list.addView(text(12f, MainActivity.MUTED).apply { text = "14-day snow forecast by elevation · Open-Meteo"; setPadding(0, px(2), 0, px(10)) })
        status = text(14f, MainActivity.MUTED).apply { text = "Loading…" }
        list.addView(status)
        setContentView(ScrollView(this).apply { setBackgroundColor(MainActivity.BG); clipToPadding = false; addView(list); Ui.insets(this, top = true, bottom = true) })

        io.execute {
            try {
                if (tEle.isNaN() || bEle.isNaN()) {
                    val e = OpenMeteo.elevations(listOf(tLat to tLon, bLat to bLon))
                    if (tEle.isNaN()) tEle = e[0]; if (bEle.isNaN()) bEle = e[1]
                }
                val hi = max(tEle, bEle); val lo = min(tEle, bEle)
                val levels = listOf(
                    Level("TOP", tLat, tLon, hi.roundToInt()),
                    Level("MID", (tLat + bLat) / 2, (tLon + bLon) / 2, ((hi + lo) / 2).roundToInt()),
                    Level("BASE", bLat, bLon, lo.roundToInt()))
                val days = load(levels)
                runOnUiThread { render(levels, days) }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Couldn't load the forecast. Check your internet." }
            }
        }
    }

    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun load(levels: List<Level>): List<DayFc> {
        fun j(f: (Level) -> String) = levels.joinToString(",") { f(it) }
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${j { "%.5f".format(java.util.Locale.US, it.lat) }}" +
            "&longitude=${j { "%.5f".format(java.util.Locale.US, it.lon) }}&elevation=${j { "${it.ele}" }}" +
            "&hourly=temperature_2m,precipitation,freezing_level_height,wind_speed_10m,wind_gusts_10m,weather_code" +
            "&forecast_days=14&timezone=auto"
        val body = Http.get(url).trim()
        val arr = if (body.startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
        val days = LinkedHashMap<String, DayFc>()
        for (li in 0 until arr.length()) {
            val h = arr.getJSONObject(li).getJSONObject("hourly")
            val time = h.getJSONArray("time")
            fun v(k: String, i: Int) = h.optJSONArray(k)?.let { if (it.isNull(i)) null else it.getDouble(i) }
            for (i in 0 until time.length()) {
                val t = time.getString(i)                       // 2026-12-08T05:00
                val hour = t.substring(11, 13).toInt()
                // AM 06-12, PM 12-18, night 18-06 (early hours belong to the previous day's night)
                val p = when (hour) { in 6..11 -> 0; in 12..17 -> 1; else -> 2 }
                val date = if (hour < 6) prevDate(t.take(10)) ?: continue else t.take(10)
                val d = days.getOrPut(date) { DayFc(date) }
                val c = d.cell(li, p)
                val temp = v("temperature_2m", i) ?: continue
                val pr = v("precipitation", i) ?: 0.0
                when {
                    temp <= 0.5 -> c.snow += pr
                    temp < 2.0 -> { c.snow += pr / 2; c.rain += pr / 2 }
                    else -> c.rain += pr
                }
                c.tMin = min(c.tMin, temp); c.tMax = max(c.tMax, temp)
                c.wind = max(c.wind, v("wind_speed_10m", i) ?: 0.0); c.gust = max(c.gust, v("wind_gusts_10m", i) ?: 0.0)
                val code = v("weather_code", i)?.toInt() ?: -1
                if (code > c.code) c.code = code                   // most significant weather in the period
                c.n++
                if (li == 0) v("freezing_level_height", i)?.let { d.fzMin = min(d.fzMin, it); d.fzMax = max(d.fzMax, it) }
            }
        }
        // Drop a first day that started too late to have anything but night, and empty tails
        // (00-05 of the first day count as the previous evening's night, which made a "yesterday" row with empty AM/PM)
        return days.values.filter { d -> d.cells.any { (k, c) -> k.second != 2 && c.n > 0 } }
    }

    private fun prevDate(s: String): String? = try { java.time.LocalDate.parse(s).minusDays(1).toString() } catch (e: Exception) { null }

    private fun render(levels: List<Level>, days: List<DayFc>) {
        list.removeView(status)
        // 14-day totals per level
        list.addView(LinearLayout(this).apply {
            setPadding(0, 0, 0, px(8))
            levels.forEachIndexed { li, l ->
                val tot = days.sumOf { d -> (0..2).sumOf { d.cells[li to it]?.snow ?: 0.0 } }
                addView(LinearLayout(this@ForecastActivity).apply {
                    orientation = LinearLayout.VERTICAL; background = round(MainActivity.TILE, 14f); setPadding(px(10), px(8), px(10), px(8))
                    addView(text(10f, MainActivity.MUTED).apply { text = "${l.label} ${l.ele} M"; letterSpacing = 0.06f })
                    addView(text(20f, SNOW, true).apply { text = "${tot.roundToInt()} cm" })
                    addView(text(10f, MainActivity.MUTED).apply { text = "next 14 days" })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(3), px(3), px(3), px(3)) })
            }
        })
        val names = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        days.forEachIndexed { di, d ->
            val ld = try { java.time.LocalDate.parse(d.date) } catch (e: Exception) { null }
            val title = when (di) { 0 -> "Today"; 1 -> "Tomorrow"; else -> ld?.let { "${names[it.dayOfWeek.value - 1]} ${it.dayOfMonth}" } ?: d.date }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = round(MainActivity.CARD, 16f); setPadding(px(10), px(10), px(10), px(10))
            }
            val dayTotal = (0..2).sumOf { d.cells[0 to it]?.snow ?: 0.0 }
            card.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(text(16f, Ui.ON, true).apply { text = title }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (d.fzMax > 0) addView(text(11f, MainActivity.MUTED).apply {
                    text = "❄ line ${(d.fzMin / 100).roundToInt() * 100}–${(d.fzMax / 100).roundToInt() * 100} m" })
                if (dayTotal >= 1) addView(text(14f, SNOW, true).apply { text = "  ${dayTotal.roundToInt()} cm"; })
            })
            // header row
            card.addView(row("", PERIODS.map { text(10f, MainActivity.MUTED).apply { text = it; gravity = Gravity.CENTER; letterSpacing = 0.06f } }))
            levels.forEachIndexed { li, l ->
                card.addView(row("${l.label}\n${l.ele}", (0..2).map { p -> cellView(d.cells[li to p], li == 0) }))
            }
            list.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(0, px(5), 0, px(5)) })
        }
    }

    private fun row(label: String, cells: List<TextView>) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(3), 0, px(3))
        addView(text(10f, MainActivity.MUTED).apply { text = label }, LinearLayout.LayoutParams(px(46), WRAP_CONTENT))
        for (c in cells) addView(c, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(2), 0, px(2), 0) })
    }

    private fun cellView(c: Cell?, top: Boolean): TextView = text(12f, Ui.ON).apply {
        gravity = Gravity.CENTER; setPadding(px(2), px(5), px(2), px(5))
        if (c == null || c.n == 0) { text = "·"; setTextColor(MainActivity.MUTED); return@apply }
        val sb = StringBuilder(Forecast.icon(c.code))
        val snow = c.snow; val rain = c.rain
        when {
            snow >= 0.5 -> sb.append(" ").append(if (snow < 1) "<1" else snow.roundToInt().toString()).append(" cm")
            rain >= 0.5 -> sb.append(" ").append(rain.roundToInt()).append(" mm")
        }
        sb.append("\n").append(c.tMax.roundToInt()).append("°")
        if (c.tMin.roundToInt() != c.tMax.roundToInt()) sb.append(" / ").append(c.tMin.roundToInt()).append("°")
        if (top) sb.append("\n").append(c.wind.roundToInt()).append(" km/h")
        text = sb
        val bg = when {
            snow >= 10 -> Color.rgb(30, 64, 120); snow >= 3 -> Color.rgb(28, 52, 92); snow >= 0.5 -> Color.rgb(28, 42, 66)
            rain >= 0.5 -> Color.rgb(40, 40, 48); else -> MainActivity.TILE
        }
        background = round(bg, 10f)
        if (snow >= 0.5) setTextColor(SNOW) else if (rain >= 0.5) setTextColor(RAIN)
    }
}
