package app.snowslopedev

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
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
    class Cell { var snow = 0.0; var rain = 0.0; var tMin = 99.0; var tMax = -99.0; var wind = 0.0; var gust = 0.0; var code = -1; var n = 0
        var feels = 99.0; var hum = 0.0; var dir = -1.0; var fz = 0.0; var fzN = 0 }
    class DayFc(val date: String) {
        val cells = HashMap<Pair<Int, Int>, Cell>()          // (level, period) -> cell
        var fzMin = Double.MAX_VALUE; var fzMax = 0.0
        var sunrise = ""; var sunset = ""
        fun cell(l: Int, p: Int) = cells.getOrPut(l to p) { Cell() }
    }

    private var dp = 1f
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val PERIODS = arrayOf("AM", "PM", "NIGHT")
    private val SNOW get() = if (Ui.day) Color.rgb(3, 105, 161) else Color.rgb(125, 211, 252)   // dark blue by day
    private val RAIN get() = if (Ui.day) Color.rgb(30, 64, 175) else Color.rgb(96, 165, 250)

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
        list.addView(Ui.weatherTabs(this, false))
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
            "&hourly=temperature_2m,precipitation,freezing_level_height,wind_speed_10m,wind_gusts_10m,weather_code,apparent_temperature,relative_humidity_2m,wind_direction_10m" +
            "&daily=sunrise,sunset&forecast_days=14&timezone=auto"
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
                val w = v("wind_speed_10m", i) ?: 0.0
                if (w >= c.wind) v("wind_direction_10m", i)?.let { c.dir = it }
                v("apparent_temperature", i)?.let { c.feels = min(c.feels, it) }
                c.hum += v("relative_humidity_2m", i) ?: 0.0
                v("freezing_level_height", i)?.let { c.fz += it; c.fzN++ }
                c.wind = max(c.wind, w); c.gust = max(c.gust, v("wind_gusts_10m", i) ?: 0.0)
                val code = v("weather_code", i)?.toInt() ?: -1
                if (code > c.code) c.code = code                   // most significant weather in the period
                c.n++
                if (li == 0) v("freezing_level_height", i)?.let { d.fzMin = min(d.fzMin, it); d.fzMax = max(d.fzMax, it) }
            }
            if (li == 0) arr.getJSONObject(li).optJSONObject("daily")?.let { dl ->
                val dt = dl.optJSONArray("time"); val sr = dl.optJSONArray("sunrise"); val ss = dl.optJSONArray("sunset")
                if (dt != null) for (k in 0 until dt.length()) days[dt.getString(k)]?.let { d ->
                    d.sunrise = sr?.optString(k)?.drop(11) ?: ""; d.sunset = ss?.optString(k)?.drop(11) ?: "" }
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
        // level picker: the table below shows one height
        val tableBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chips = LinearLayout(this).apply { setPadding(0, px(6), 0, px(8)) }
        fun pick(li: Int) {
            for (i in 0 until chips.childCount) (chips.getChildAt(i) as TextView).apply {
                val on = i == li; background = round(if (on) Ui.PRIMARY_C else MainActivity.TILE, 16f); setTextColor(if (on) Ui.ON_PRIMARY_C else Ui.ON) }
            tableBox.removeAllViews(); tableBox.addView(table(levels, days, li))
        }
        levels.forEachIndexed { li, l -> chips.addView(text(13f, Ui.ON, true).apply {
            text = "${l.label.lowercase().replaceFirstChar { it.uppercase() }} ${l.ele} m"; setPadding(px(14), px(7), px(14), px(7)); setOnClickListener { pick(li) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(6) }) }
        list.addView(chips); list.addView(tableBox)
        pick(0)
    }

    /** Sideways-scrolling table: AM / PM / night per day; snow+rain bars for every height on top, details for the picked height below. */
    private fun table(levels: List<Level>, days: List<DayFc>, li: Int): android.view.View {
        val colW = px(54); val gap = px(6); val labW = px(64)
        val names = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun line(label: String, h: Int, bold: Boolean = false, cell: (DayFc, Int, Cell?) -> android.view.View) {
            labels.addView(text(11f, if (bold) Ui.ON else MainActivity.MUTED, bold).apply { text = label; gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(labW, px(h)))
            grid.addView(LinearLayout(this).apply {
                days.forEach { d -> for (p in 0..2) addView(cell(d, p, d.cells[li to p]?.takeIf { it.n > 0 }),
                    LinearLayout.LayoutParams(colW, px(h)).apply { if (p == 2) marginEnd = gap }) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        fun t(v: String, size: Float = 13f, col: Int = Ui.ON, bg: Int? = null) = text(size, col, true).apply {
            text = v; gravity = Gravity.CENTER; if (bg != null) background = round(bg, 6f) }
        fun tempBg(x: Double) = when { x <= -15 -> Color.rgb(76, 29, 149); x <= -8 -> Color.rgb(49, 46, 129); x <= -3 -> Color.rgb(30, 64, 175)
            x <= 0 -> Color.rgb(14, 116, 144); x <= 5 -> Color.rgb(21, 128, 61); else -> Color.rgb(180, 83, 9) }
        // day names (only over the AM column, spanning visually)
        labels.addView(android.view.View(this), LinearLayout.LayoutParams(labW, px(26)))
        grid.addView(LinearLayout(this).apply {
            days.forEachIndexed { di, d ->
                val ld = try { java.time.LocalDate.parse(d.date) } catch (e: Exception) { null }
                addView(text(14f, Ui.ON, true).apply { text = if (di == 0) "Today" else ld?.let { "${names[it.dayOfWeek.value - 1]} ${it.dayOfMonth}" } ?: d.date; setPadding(px(6), 0, 0, 0) },
                    LinearLayout.LayoutParams(colW * 3, px(26)).apply { marginEnd = gap })
            }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        line("", 22) { _, p, _ -> t(arrayOf("AM", "PM", "night")[p], 11f, MainActivity.MUTED) }
        // snow / rain bars at every height
        levels.forEachIndexed { lv, l ->
            labels.addView(text(11f, if (lv == li) Ui.ON else MainActivity.MUTED, lv == li).apply { text = "${l.ele} m"; gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(labW, px(30)))
            grid.addView(LinearLayout(this).apply {
                days.forEach { d -> for (p in 0..2) {
                    val c = d.cells[lv to p]
                    addView(FrameLayout(this@ForecastActivity).apply {
                        background = round(MainActivity.TILE, 4f)
                        val snow = c?.snow ?: 0.0; val rain = c?.rain ?: 0.0
                        val v = max(snow, rain)
                        if (v >= 0.3) addView(android.view.View(this@ForecastActivity).apply { background = round(if (snow >= rain) SNOW else RAIN, 3f) },
                            FrameLayout.LayoutParams(px(14), px((4 + min(v, 20.0) * 1.1).roundToInt()), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
                    }, LinearLayout.LayoutParams(colW - px(2), px(28)).apply { setMargins(px(1), px(1), px(1), px(1)); if (p == 2) marginEnd = gap + px(1) })
                } }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        labels.addView(text(9f, MainActivity.MUTED).apply {
            text = android.text.SpannableString("▮snow ▮rain").apply {
                setSpan(android.text.style.ForegroundColorSpan(SNOW), 0, 1, 0); setSpan(android.text.style.ForegroundColorSpan(RAIN), 6, 7, 0) }
            gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(labW, px(18)))
        grid.addView(android.view.View(this), LinearLayout.LayoutParams(1, px(18)))
        line("", 44) { _, p, c -> t(if (c == null) "·" else if (p == 2 && c.code in 0..2) "🌙" else Forecast.icon(c.code), 24f) }
        line("km/h", 48) { _, _, c ->
            if (c == null) t("·") else LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(t(c.wind.roundToInt().toString(), 13f, if (c.wind >= 50) Color.rgb(239, 68, 68) else if (c.wind >= 30) Color.rgb(245, 158, 11) else Ui.ON))
                if (c.dir >= 0) addView(t("↓", 15f, MainActivity.MUTED).apply { rotation = c.dir.toFloat() })   // arrow = where the wind blows to
            } }
        line("❄ cm", 34, true) { _, _, c -> val v = c?.snow ?: 0.0; t(if (v < 0.5) "–" else if (v < 1) "<1" else v.roundToInt().toString(), 14f, if (v >= 0.5) SNOW else MainActivity.MUTED) }
        line("💧 mm", 30) { _, _, c -> val v = c?.rain ?: 0.0; t(if (v < 0.5) "–" else v.roundToInt().toString(), 13f, if (v >= 0.5) RAIN else MainActivity.MUTED) }
        line("Max °C", 34) { _, _, c -> if (c == null) t("·") else t(c.tMax.roundToInt().toString(), 14f, Color.WHITE, tempBg(c.tMax)) }
        line("Feels °C", 34) { _, _, c -> if (c == null || c.feels > 98) t("·") else t(c.feels.roundToInt().toString(), 14f, Color.WHITE, tempBg(c.feels)) }
        line("Humid %", 30) { _, _, c -> if (c == null) t("·") else t("${(c.hum / c.n).roundToInt()}%", 12f, MainActivity.MUTED) }
        line("Freeze m", 30) { _, _, c -> if (c == null || c.fzN == 0) t("·") else t("${((c.fz / c.fzN) / 50).roundToInt() * 50}", 12f, Ui.ON) }
        line("Sun", 52) { d, p, _ -> when (p) { 0 -> t(if (d.sunrise.isBlank()) "–" else "☀↑\n" + d.sunrise, 11f); 1 -> t(if (d.sunset.isBlank()) "–" else "☀↓\n" + d.sunset, 11f); else -> t("", 11f) } }
        return LinearLayout(this).apply {
            background = round(MainActivity.CARD, 16f); setPadding(px(8), px(10), px(4), px(10))
            isBaselineAligned = false
            addView(labels, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(android.widget.HorizontalScrollView(this@ForecastActivity).apply { isHorizontalScrollBarEnabled = false
                addView(grid, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                // opened from a day on the main screen: start at that day
                val di = days.indexOfFirst { it.date == intent.getStringExtra("day") }
                if (di > 0) post { scrollTo(di * (colW * 3 + gap), 0) } },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
