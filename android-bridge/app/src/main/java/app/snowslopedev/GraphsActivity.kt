package app.snowslopedev

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 14-day graphs for the resort: snow, temperature at top and base, wind, freezing level. Open-Meteo. */
class GraphsActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var col: LinearLayout
    private lateinit var status: TextView
    private fun px(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(this)
        val name = intent.getStringExtra("name") ?: "Resort"
        val tLat = intent.getDoubleExtra("topLat", 0.0); val tLon = intent.getDoubleExtra("topLon", 0.0)
        val bLat = intent.getDoubleExtra("baseLat", 0.0); val bLon = intent.getDoubleExtra("baseLon", 0.0)
        val tEle = intent.getDoubleExtra("topEle", Double.NaN).takeIf { !it.isNaN() }
        val bEle = intent.getDoubleExtra("baseEle", Double.NaN).takeIf { !it.isNaN() }

        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(4), px(12), px(24)) }
        status = Ui.text(this, 14f, Ui.MUTED).apply { text = "Loading 14 days…"; setPadding(px(8), px(12), px(8), px(12)) }
        col.addView(status)
        val bar = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; setBackgroundColor(Ui.SURFACE); setPadding(px(4), px(10), px(8), px(10))
            Ui.insets(this, top = true, bottom = false)
            addView(Ui.iconButton(this@GraphsActivity, R.drawable.ic_back) { finish() })
            addView(LinearLayout(this@GraphsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@GraphsActivity, 18f, Ui.ON, 600).apply { text = "Graphs · $name" })
                addView(Ui.text(this@GraphsActivity, 12f, Ui.MUTED).apply {
                    text = "Next 14 days" + (if (tEle != null && bEle != null) " · top ${tEle.roundToInt()} m, base ${bEle.roundToInt()} m" else "")
                })
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG)
            addView(bar)
            addView(ScrollView(this@GraphsActivity).apply { addView(col); Ui.insets(this, false, true); clipToPadding = false }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })

        io.execute {
            try {
                fun q(lat: Double, lon: Double, ele: Double?, daily: String, hourly: String = "") = JSONObject(Http.get(
                    "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" + (ele?.let { "&elevation=${it.roundToInt()}" } ?: "") +
                        "&daily=$daily" + (if (hourly.isNotEmpty()) "&hourly=$hourly" else "") + "&forecast_days=14&timezone=auto"))
                val top = q(tLat, tLon, tEle, "snowfall_sum,rain_sum,temperature_2m_max,temperature_2m_min,wind_speed_10m_max,wind_gusts_10m_max", "snow_depth,freezing_level_height")
                val base = q(bLat, bLon, bEle, "temperature_2m_max,temperature_2m_min,snowfall_sum,rain_sum")
                runOnUiThread { show(top, base, tEle, bEle) }
            } catch (e: Exception) { runOnUiThread { status.text = "Couldn't load the forecast. Check your internet." } }
        }
    }

    private fun show(top: JSONObject, base: JSONObject, tEle: Double?, bEle: Double?) {
        col.removeView(status)
        val d = top.getJSONObject("daily"); val bd = base.getJSONObject("daily")
        val dates = List(d.getJSONArray("time").length()) { d.getJSONArray("time").getString(it) }
        fun arr(o: JSONObject, k: String) = o.optJSONArray(k)?.let { a -> List(dates.size) { if (it < a.length() && !a.isNull(it)) a.getDouble(it) else Double.NaN } }
            ?: List(dates.size) { Double.NaN }
        val labels = dates.map {
            try { java.text.SimpleDateFormat("EEE d", java.util.Locale.getDefault()).format(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it)!!) } catch (e: Exception) { it }
        }
        // hourly -> per day: max snow depth (m -> cm), max freezing level
        val h = top.getJSONObject("hourly"); val ht = h.getJSONArray("time")
        val depth = DoubleArray(dates.size) { Double.NaN }; val fz = DoubleArray(dates.size) { Double.NaN }; val fzMin = DoubleArray(dates.size) { Double.NaN }
        val sd = h.optJSONArray("snow_depth"); val fl = h.optJSONArray("freezing_level_height")
        for (i in 0 until ht.length()) {
            val k = dates.indexOf(ht.getString(i).take(10)); if (k < 0) continue
            sd?.let { if (!it.isNull(i)) depth[k] = max(if (depth[k].isNaN()) 0.0 else depth[k], it.getDouble(i) * 100) }
            fl?.let { if (!it.isNull(i)) { val v = it.getDouble(i); fz[k] = if (fz[k].isNaN()) v else max(fz[k], v); fzMin[k] = if (fzMin[k].isNaN()) v else min(fzMin[k], v) } }
        }
        val snowTop = arr(d, "snowfall_sum"); val rainTop = arr(d, "rain_sum"); val snowBase = arr(bd, "snowfall_sum")
        val tot = snowTop.filter { !it.isNaN() }.sum()
        val depthNow = depth.firstOrNull { !it.isNaN() }; val depthEnd = depth.lastOrNull { !it.isNaN() }
        card("❄  Snow and freezing level",
            "Bars: new snow per day at the top and base (cm, left). Purple band: freezing level, lowest to highest each day (m, right). " +
            "Snow falls where the band is below the dashed top/base lines; above the top it rains or melts on the whole mountain. " +
            "${"%.0f".format(tot)} cm expected at the top in 14 days" + (if (depthNow != null && depthEnd != null) "; depth ${depthNow.roundToInt()} → ${depthEnd.roundToInt()} cm." else "."),
            Chart(this, labels, listOfNotNull(
                Chart.Bars(snowTop, Color.rgb(125, 211, 252), "top cm"), Chart.Bars(snowBase, Color.rgb(59, 130, 246), "base cm"),
                Chart.Bars(rainTop, Color.rgb(250, 204, 21), "rain mm (top)"),
                Chart.Band(fzMin.toList(), fz.toList(), Color.rgb(167, 139, 250), "freezing level m", right = true),
                tEle?.let { Chart.HLine(it, Color.rgb(125, 211, 252), "top ${it.roundToInt()} m", right = true) },
                bEle?.let { Chart.HLine(it, Color.rgb(96, 165, 250), "base ${it.roundToInt()} m", right = true) }), unit = "cm  ·  m"))
        card("🌡  Temperature", "Daily low to high at the top and at the base. Below the 0° line it stays frozen.",
            Chart(this, labels, listOf(
                Chart.Band(arr(d, "temperature_2m_min"), arr(d, "temperature_2m_max"), Color.rgb(96, 165, 250), "top"),
                Chart.Band(arr(bd, "temperature_2m_min"), arr(bd, "temperature_2m_max"), Color.rgb(251, 146, 60), "base"),
                Chart.HLine(0.0, Color.argb(160, 255, 255, 255), "0°")), unit = "°C"))
        card("💨  Wind at the top", "Strongest wind and gusts each day. Above ~50 km/h chairlifts often stop; gondolas a bit later.",
            Chart(this, labels, listOf(
                Chart.Line(arr(d, "wind_speed_10m_max"), Color.rgb(74, 222, 128), "wind"),
                Chart.Line(arr(d, "wind_gusts_10m_max"), Color.rgb(248, 113, 113), "gusts", dashed = true),
                Chart.HLine(50.0, Color.rgb(239, 68, 68), "lifts may stop")), unit = "km/h", minTop = 60.0))
        col.addView(Ui.text(this, 11f, Ui.MUTED).apply { text = "Model forecast from Open-Meteo for the resort's top and base. 1 mm of water ≈ 1 cm of snow."; setPadding(px(8), px(4), px(8), 0) })
    }

    private fun card(title: String, sub: String, chart: Chart) {
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.shape(this@GraphsActivity, Ui.SURFACE, 24); setPadding(px(14), px(14), px(14), px(10))
            addView(Ui.text(this@GraphsActivity, 16f, Ui.ON, 600).apply { text = title })
            addView(Ui.text(this@GraphsActivity, 12f, Ui.MUTED).apply { text = sub; setPadding(0, px(3), 0, px(8)); setLineSpacing(0f, 1.15f) })
            addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, px(200)))
            addView(chart.legend(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(12) })
    }
}

/** Small canvas chart: bars, lines, min-max bands and reference lines over days. */
class Chart(c: Context, private val labels: List<String>, private val series: List<Series>, private val unit: String, private val minTop: Double? = null) : View(c) {
    sealed class Series(val colour: Int, val name: String)
    class Bars(val v: List<Double>, col: Int, name: String) : Series(col, name)
    class Line(val v: List<Double>, col: Int, name: String, val dashed: Boolean = false, val right: Boolean = false) : Series(col, name)
    class Band(val lo: List<Double>, val hi: List<Double>, col: Int, name: String, val right: Boolean = false) : Series(col, name)
    class HLine(val y: Double, col: Int, name: String, val right: Boolean = false) : Series(col, name)
    private fun isRight(s: Series) = when (s) { is Line -> s.right; is Band -> s.right; is HLine -> s.right; else -> false }

    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; textSize = 10 * d }

    private fun range(vals: List<Double>, forceZero: Boolean): Pair<Double, Double> {
        val ok = vals.filter { !it.isNaN() }
        var lo = ok.minOrNull() ?: 0.0; var hi = ok.maxOrNull() ?: 1.0
        if (forceZero) lo = min(lo, 0.0)
        minTop?.let { hi = max(hi, it) }
        if (hi - lo < 1e-6) hi = lo + 1
        val step = niceStep((hi - lo) / 4)
        return floor(lo / step) * step to ceil(hi / step) * step
    }
    private fun niceStep(raw: Double): Double {
        val m = Math.pow(10.0, floor(Math.log10(raw)))
        return listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * m }.first { it >= raw }
    }

    override fun onDraw(cv: Canvas) {
        val n = labels.size; if (n == 0) return
        val left = 34 * d; val rightPad = if (series.any { isRight(it) }) 34 * d else 8 * d
        val top = 8 * d; val bottom = height - 20 * d; val w = width - left - rightPad; val cw = w / n
        fun vals(s: Series) = when (s) { is Bars -> s.v; is Line -> s.v; is Band -> s.lo + s.hi; is HLine -> listOf(s.y) }
        val leftVals = series.filter { !isRight(it) }.flatMap { vals(it) }
        val rightVals = series.filter { isRight(it) }.flatMap { vals(it) }
        val (rlo, rhi) = if (rightVals.isEmpty()) 0.0 to 1.0 else range(rightVals, false)
        fun ry(v: Double) = (bottom - (v - rlo) / (rhi - rlo) * (bottom - top)).toFloat()
        val hasBars = series.any { it is Bars }
        val (lo, hi) = range(leftVals, hasBars)
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()
        // grid + left axis
        val step = niceStep((hi - lo) / 4)
        p.color = Color.argb(40, 255, 255, 255); p.strokeWidth = d; p.style = Paint.Style.STROKE; p.pathEffect = null
        var g = lo; txt.textAlign = Paint.Align.RIGHT
        while (g <= hi + 1e-9) { cv.drawLine(left, y(g), left + w, y(g), p); cv.drawText(fmt(g), left - 4 * d, y(g) + 3.5f * d, txt); g += step }
        // x labels every other day
        txt.textAlign = Paint.Align.CENTER
        for (i in 0 until n step 2) cv.drawText(labels[i], left + cw * (i + 0.5f), height - 5 * d, txt)
        // bands
        for (s in series.filterIsInstance<Band>()) {
            val yy: (Double) -> Float = if (s.right) { v -> ry(v) } else { v -> y(v) }
            val path = Path(); var started = false
            for (i in 0 until n) { val v = s.hi[i]; if (v.isNaN()) continue; val x = left + cw * (i + 0.5f); if (!started) { path.moveTo(x, yy(v)); started = true } else path.lineTo(x, yy(v)) }
            for (i in n - 1 downTo 0) { val v = s.lo[i]; if (v.isNaN()) continue; path.lineTo(left + cw * (i + 0.5f), yy(v)) }
            path.close()
            p.style = Paint.Style.FILL; p.color = Color.argb(if (s.right) 60 else 90, Color.red(s.colour), Color.green(s.colour), Color.blue(s.colour)); cv.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 1.5f * d
            line(cv, s.hi, left, cw, yy); line(cv, s.lo, left, cw, yy)
        }
        // bars (side by side)
        val bars = series.filterIsInstance<Bars>()
        if (bars.isNotEmpty()) {
            val bw = cw * 0.8f / bars.size
            bars.forEachIndexed { k, s ->
                p.style = Paint.Style.FILL; p.color = s.colour
                for (i in 0 until n) { val v = s.v[i]; if (v.isNaN() || v <= 0) continue
                    val x0 = left + cw * i + cw * 0.1f + bw * k
                    cv.drawRoundRect(x0, y(v), x0 + bw - d, y(max(lo, 0.0)), 2 * d, 2 * d, p) }
            }
        }
        // lines on the left axis
        for (s in series.filterIsInstance<Line>().filter { !it.right }) {
            p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 2.2f * d
            p.pathEffect = if (s.dashed) DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) else null
            line(cv, s.v, left, cw) { y(it) }; p.pathEffect = null
        }
        // right axis (e.g. snow depth, freezing level)
        if (rightVals.isNotEmpty()) {
            for (s in series.filterIsInstance<Line>().filter { it.right }) {
                p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 2.2f * d
                line(cv, s.v, left, cw) { ry(it) }
            }
            txt.textAlign = Paint.Align.LEFT; val c0 = txt.color
            txt.color = series.first { isRight(it) }.colour
            val rs = niceStep((rhi - rlo) / 4); var r = rlo
            while (r <= rhi + 1e-9) { cv.drawText(fmt(r), left + w + 4 * d, ry(r) + 3.5f * d, txt); r += rs }
            txt.color = c0
        }
        // reference lines
        for (s in series.filterIsInstance<HLine>()) {
            val yy = if (s.right) ry(s.y) else y(s.y)
            if (if (s.right) (s.y < rlo || s.y > rhi) else (s.y < lo || s.y > hi)) continue
            p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 1.5f * d; p.pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f)
            cv.drawLine(left, yy, left + w, yy, p); p.pathEffect = null
            txt.textAlign = Paint.Align.RIGHT; val c0 = txt.color; txt.color = s.colour
            cv.drawText(s.name, left + w - 2 * d, yy - 3 * d, txt); txt.color = c0
        }
    }
    private fun line(cv: Canvas, v: List<Double>, left: Float, cw: Float, y: (Double) -> Float) {
        val path = Path(); var started = false
        for (i in v.indices) { val x = v[i]; if (x.isNaN()) { started = false; continue }
            val px = left + cw * (i + 0.5f); if (!started) { path.moveTo(px, y(x)); started = true } else path.lineTo(px, y(x)) }
        cv.drawPath(path, p)
    }
    private fun fmt(v: Double) = if (Math.abs(v) >= 1000) "%.1fk".format(v / 1000) else if (v % 1.0 == 0.0) "${v.toInt()}" else "%.1f".format(v)

    fun legend(): View = LinearLayout(context).apply {
        setPadding(0, (6 * d).toInt(), 0, 0)
        for (s in series.filter { it !is HLine }) {
            addView(TextView(context).apply {
                text = "●  ${s.name}"; textSize = 11f; setTextColor(s.colour); setPadding(0, 0, (14 * d).toInt(), 0)
            })
        }
        addView(TextView(context).apply { text = unit; textSize = 11f; setTextColor(Ui.MUTED) })
    }
}
