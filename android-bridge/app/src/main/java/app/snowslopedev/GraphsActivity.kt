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
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(this)
        val name = intent.getStringExtra("name") ?: "Resort"
        val tLat = intent.getDoubleExtra("topLat", 0.0); val tLon = intent.getDoubleExtra("topLon", 0.0)
        val bLat = intent.getDoubleExtra("baseLat", 0.0); val bLon = intent.getDoubleExtra("baseLon", 0.0)
        val tEle = intent.getDoubleExtra("topEle", Double.NaN).takeIf { !it.isNaN() }
        val bEle = intent.getDoubleExtra("baseEle", Double.NaN).takeIf { !it.isNaN() }

        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(4), px(12), px(24)) }
        status = Ui.text(this, 14f, Ui.MUTED).apply { text = "Loading 14 days…"; setPadding(px(8), px(12), px(8), px(12)) }
        col.addView(Ui.weatherTabs(this, true)); col.addView(status)
        val bar = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; setBackgroundColor(Ui.SURFACE); setPadding(px(4), px(10), px(8), px(10))
            Ui.insets(this, top = true, bottom = false)
            addView(Ui.iconButton(this@GraphsActivity, R.drawable.ic_back) { finish() })
            addView(LinearLayout(this@GraphsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@GraphsActivity, 18f, Ui.ON, 600).apply { text = "Weather · $name" })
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
                fun q(lat: Double, lon: Double, ele: Double?, hourly: String) = JSONObject(Http.get(
                    "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" + (ele?.let { "&elevation=${it.roundToInt()}" } ?: "") +
                        "&hourly=$hourly&wind_speed_unit=kmh&forecast_days=14&timezone=auto"))
                val top = q(tLat, tLon, tEle, "temperature_2m,snowfall,rain,wind_speed_10m,wind_gusts_10m,wind_direction_10m,snow_depth,freezing_level_height")
                val base = q(bLat, bLon, bEle, "temperature_2m,snowfall,rain")
                runOnUiThread { show(top, base, tEle, bEle) }
            } catch (e: Exception) { runOnUiThread { status.text = "Couldn't load the forecast. Check your internet." } }
        }
    }

    private val charts = mutableListOf<Chart>()

    private fun show(top: JSONObject, base: JSONObject, tEle: Double?, bEle: Double?) {
        col.removeView(status)
        val h = top.getJSONObject("hourly"); val bh = base.getJSONObject("hourly")
        val ta = h.getJSONArray("time"); val times = List(ta.length()) { ta.getString(it) }
        fun arr(o: JSONObject, k: String, f: Double = 1.0) = o.optJSONArray(k)?.let { a -> List(times.size) { if (it < a.length() && !a.isNull(it)) a.getDouble(it) * f else Double.NaN } }
            ?: List(times.size) { Double.NaN }
        // "now" in the resort's local time (the API answers in local time)
        val off = top.optInt("utc_offset_seconds", 0) * 1000L
        val nowKey = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date(System.currentTimeMillis() + off))
        val nowIdx = times.indexOfFirst { it.startsWith(nowKey) }
        val snowTop = arr(h, "snowfall"); val rainTop = arr(h, "rain"); val snowBase = arr(bh, "snowfall")
        val depth = arr(h, "snow_depth", 100.0); val fz = arr(h, "freezing_level_height")
        val wind = arr(h, "wind_speed_10m"); val gust = arr(h, "wind_gusts_10m"); val dir = arr(h, "wind_direction_10m")
        val tot = snowTop.filter { !it.isNaN() }.sum()
        val depthNow = depth.getOrNull(max(nowIdx, 0))?.takeIf { !it.isNaN() } ?: depth.firstOrNull { !it.isNaN() }
        val depthEnd = depth.lastOrNull { !it.isNaN() }
        val gp = getSharedPreferences("ui", 0)
        if (!gp.getBoolean("graphs_tip", false)) { gp.edit().putBoolean("graphs_tip", true).apply(); android.widget.Toast.makeText(this, "Pinch to zoom · tap for values · double-tap to zoom out", android.widget.Toast.LENGTH_LONG).show() }
        card("❄  Snow and freezing level",
            "+${"%.0f".format(tot)} cm at the top in 14 days" + (if (depthNow != null && depthEnd != null) " · depth ${depthNow.roundToInt()} → ${depthEnd.roundToInt()} cm" else ""),
            "Bars: new snow at the top and base (cm, left axis). Yellow: rain (mm). Purple line: freezing level (m, right axis). " +
            "Snow falls where the purple line is below the dashed top/base lines.\n\nModel forecast from Open-Meteo for the resort's top and base. 1 mm of water ≈ 1 cm of snow.",
            Chart(this, times, nowIdx, listOfNotNull(
                Chart.Bars(snowTop, Color.rgb(125, 211, 252), "snow top", "cm"), Chart.Bars(snowBase, Color.rgb(59, 130, 246), "snow base", "cm"),
                Chart.Bars(rainTop, Color.rgb(250, 204, 21), "rain top", "mm"),
                Chart.Line(fz, Color.rgb(167, 139, 250), "freezing level", "m", right = true),
                tEle?.let { Chart.HLine(it, if (Ui.day) Color.rgb(2, 132, 199) else Color.rgb(125, 211, 252), "top ${it.roundToInt()} m", right = true) },
                bEle?.let { Chart.HLine(it, if (Ui.day) Color.rgb(29, 78, 216) else Color.rgb(96, 165, 250), "base ${it.roundToInt()} m", right = true) }), unit = "cm  ·  m"))
        val tt = arr(h, "temperature_2m").getOrNull(max(nowIdx, 0))?.takeIf { !it.isNaN() }
        val tb = arr(bh, "temperature_2m").getOrNull(max(nowIdx, 0))?.takeIf { !it.isNaN() }
        card("🌡  Temperature", "Now: top ${tt?.let { "%.0f°".format(it) } ?: "–"} · base ${tb?.let { "%.0f°".format(it) } ?: "–"}",
            "Hourly temperature at the top and at the base (°C). Below the 0° line it stays frozen.",
            Chart(this, times, nowIdx, listOf(
                Chart.Line(arr(h, "temperature_2m"), Color.rgb(96, 165, 250), "top", "°C"),
                Chart.Line(arr(bh, "temperature_2m"), Color.rgb(251, 146, 60), "base", "°C"),
                Chart.HLine(0.0, Ui.ON, "0°")), unit = "°C"))
        val compass = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val wNow = wind.getOrNull(max(nowIdx, 0))?.takeIf { !it.isNaN() }; val gMax = gust.filter { !it.isNaN() }.maxOrNull()
        card("💨  Wind at the top", "Now ${wNow?.roundToInt() ?: "–"} km/h · max gust ${gMax?.roundToInt() ?: "–"} km/h",
            "Average wind and gusts each hour (km/h), 10 m above the ground at the top station. Above ~50 km/h chairlifts often stop; gondolas a bit later.\n\nMountain-top wind in a model is smoothed over several km, so real gusts on ridges can be stronger.",
            Chart(this, times, nowIdx, listOf(
                Chart.Line(wind, Color.rgb(74, 222, 128), "wind", "km/h"),
                Chart.Line(gust, Color.rgb(248, 113, 113), "gusts", "km/h", dashed = true),
                Chart.HLine(50.0, Color.rgb(239, 68, 68), "lifts may stop")), unit = "km/h", minTop = 60.0,
                extra = { i -> dir.getOrNull(i)?.takeIf { !it.isNaN() }?.let { "from " + compass[((it + 22.5) / 45).toInt() % 8] } }))
        for (c in charts) c.onView = { src -> for (o in charts) if (o !== src) o.copyView(src) }
    }

    /** Chart card: title + ⓘ (explanation in a sheet), one short line of key numbers, the chart and its legend. */
    private fun card(title: String, sub: String, info: String, chart: Chart) {
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.shape(this@GraphsActivity, Ui.SURFACE, 24); setPadding(px(14), px(8), px(6), px(10))
            addView(LinearLayout(this@GraphsActivity).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(Ui.text(this@GraphsActivity, 16f, Ui.ON, 600).apply { text = title }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.text(this@GraphsActivity, 18f, Ui.MUTED).apply {
                    text = "ⓘ"; gravity = android.view.Gravity.CENTER; isClickable = true; background = Ui.pressable(this@GraphsActivity, Ui.SURFACE, 20)
                    setOnClickListener { Ui.sheet(this@GraphsActivity, title, Ui.text(this@GraphsActivity, 14f, Ui.ON).apply { text = info; setPadding(px(24), 0, px(24), px(24)); setLineSpacing(0f, 1.2f) }).show() }
                }, LinearLayout.LayoutParams(px(40), px(40)))
            })
            addView(Ui.text(this@GraphsActivity, 13f, Ui.MUTED).apply { text = sub; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, px(8), px(8)) })
            charts += chart
            addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, px(220)))
            addView(chart.legend(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(12) })
    }
}

/**
 * Hourly canvas chart: bars (summed into 1/3/6/24 h buckets to stay readable), lines and reference lines.
 * Pinch to zoom and pan, one finger shows a cursor with the values at that hour, double-tap zooms out.
 */
class Chart(c: Context, private val times: List<String>, private val nowIdx: Int, private val series: List<Series>, private val unit: String,
            private val minTop: Double? = null, private val extra: ((Int) -> String?)? = null) : View(c) {
    sealed class Series(val colour: Int, val name: String)
    class Bars(val v: List<Double>, col: Int, name: String, val u: String) : Series(col, name)
    class Line(val v: List<Double>, col: Int, name: String, val u: String, val dashed: Boolean = false, val right: Boolean = false) : Series(col, name)
    class HLine(val y: Double, col: Int, name: String, val right: Boolean = false) : Series(col, name)
    private fun isRight(s: Series) = when (s) { is Line -> s.right; is HLine -> s.right; else -> false }

    private val n = times.size
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Text colour of the theme (dark by day, light at night) with alpha: grid and guide lines visible in both. */
    private fun fg(a: Int) = Color.argb(a, Color.red(Ui.ON), Color.green(Ui.ON), Color.blue(Ui.ON))
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; textSize = 10 * d }
    private val hourOf = IntArray(n) { times[it].substring(11, 13).toIntOrNull() ?: 0 }
    private val dayName = List(n) {
        try { java.text.SimpleDateFormat("EEE d", java.util.Locale.getDefault()).format(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(times[it].take(10))!!) } catch (e: Exception) { times[it].take(10) }
    }

    // view window in hours, cursor hour (-1 = none)
    private var x0 = 0.0
    private var span = n.toDouble()
    private var cursor = -1
    var onView: ((Chart) -> Unit)? = null
    fun copyView(o: Chart) { x0 = o.x0; span = o.span; cursor = o.cursor; invalidate() }
    private fun changed() { invalidate(); onView?.invoke(this) }

    private val left get() = 34 * d
    private val rightPad get() = if (series.any { isRight(it) }) 34 * d else 8 * d
    private val plotW get() = width - left - rightPad
    private fun hourAt(x: Float) = x0 + (x - left) / plotW * span
    private fun xOf(h: Double) = (left + (h - x0) / span * plotW).toFloat()
    private fun clamp() { span = span.coerceIn(min(12.0, n.toDouble()), n.toDouble()); x0 = x0.coerceIn(0.0, n - span) }

    private var prevFocus = 0f
    private val scaler = android.view.ScaleGestureDetector(c, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(g: android.view.ScaleGestureDetector): Boolean { prevFocus = g.focusX; return true }
        override fun onScale(g: android.view.ScaleGestureDetector): Boolean {
            val h = hourAt(prevFocus)
            span /= g.scaleFactor.toDouble(); span = span.coerceIn(min(12.0, n.toDouble()), n.toDouble())
            x0 = h - (g.focusX - left) / plotW * span; clamp(); prevFocus = g.focusX; changed(); return true
        }
    })
    private val taps = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: android.view.MotionEvent): Boolean { x0 = 0.0; span = n.toDouble(); cursor = -1; changed(); return true }
    })
    private val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var mode = 0 // 0 undecided, 1 cursor, 2 pinch, 3 page scroll

    private fun setCursor(x: Float) {
        val h = floor(hourAt(x)).toInt().coerceIn(0, n - 1)
        if (h != cursor) { cursor = h; changed() }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (n == 0) return false
        scaler.onTouchEvent(e); taps.onTouchEvent(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; mode = 0; parent?.requestDisallowInterceptTouchEvent(true) }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> mode = 2
            android.view.MotionEvent.ACTION_MOVE -> {
                if (mode == 0 && e.pointerCount == 1) {
                    val dx = Math.abs(e.x - downX); val dy = Math.abs(e.y - downY)
                    if (dy > slop && dy > dx) { mode = 3; parent?.requestDisallowInterceptTouchEvent(false) }
                    else if (dx > slop) mode = 1
                }
                if (mode == 1) setCursor(e.x)
            }
            android.view.MotionEvent.ACTION_UP -> if (mode == 0) setCursor(e.x)
        }
        return true
    }

    private fun range(vals: List<Double>, forceZero: Boolean, useMinTop: Boolean): Pair<Double, Double> {
        val ok = vals.filter { !it.isNaN() }
        var lo = ok.minOrNull() ?: 0.0; var hi = ok.maxOrNull() ?: 1.0
        if (forceZero) lo = min(lo, 0.0)
        if (useMinTop) minTop?.let { hi = max(hi, it) }
        if (hi - lo < 1e-6) hi = lo + 1
        val step = niceStep((hi - lo) / 4)
        return floor(lo / step) * step to ceil(hi / step) * step
    }
    private fun niceStep(raw: Double): Double {
        val m = Math.pow(10.0, floor(Math.log10(raw)))
        return listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * m }.first { it >= raw }
    }
    /** Bar bucket size in hours: the smallest of 1, 3, 6, 24 that gives bars at least 5 dp wide. */
    private fun bucket(): Int { val pph = plotW / span; return listOf(1, 3, 6, 24).firstOrNull { pph * it >= 5 * d } ?: 24 }
    private fun bucketSum(v: List<Double>, b0: Int, b: Int): Double {
        var s = 0.0; var any = false
        for (i in b0 until min(b0 + b, n)) { val x = v.getOrNull(i) ?: continue; if (!x.isNaN()) { s += x; any = true } }
        return if (any) s else Double.NaN
    }

    override fun onDraw(cv: Canvas) {
        if (n == 0) return
        clamp()
        val left = left; val w = plotW; val top = 8 * d; val bottom = height - 20 * d
        val i0 = max(0, floor(x0).toInt() - 1); val i1 = min(n - 1, ceil(x0 + span).toInt() + 1)
        val b = bucket(); val bars = series.filterIsInstance<Bars>()
        // visible values decide the axes, so zooming in rescales
        val leftVals = ArrayList<Double>(); val rightVals = ArrayList<Double>()
        for (s in series) when (s) {
            is Bars -> { var k = (i0 / b) * b; while (k <= i1) { leftVals += bucketSum(s.v, k, b); k += b } }
            is Line -> (if (s.right) rightVals else leftVals).addAll(s.v.subList(i0, i1 + 1))
            is HLine -> if (!s.right) leftVals += s.y
        }
        if (series.any { it is HLine && it.right }) series.filterIsInstance<HLine>().filter { it.right }.forEach { rightVals += it.y }
        val (rlo, rhi) = if (rightVals.isEmpty()) 0.0 to 1.0 else range(rightVals, false, false)
        fun ry(v: Double) = (bottom - (v - rlo) / (rhi - rlo) * (bottom - top)).toFloat()
        val (lo, hi) = range(leftVals, bars.isNotEmpty(), true)
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()

        // grid + left axis
        val step = niceStep((hi - lo) / 4)
        p.color = fg(40); p.strokeWidth = d; p.style = Paint.Style.STROKE; p.pathEffect = null
        var g = lo; txt.textAlign = Paint.Align.RIGHT
        while (g <= hi + 1e-9) { cv.drawLine(left, y(g), left + w, y(g), p); cv.drawText(fmt(g), left - 4 * d, y(g) + 3.5f * d, txt); g += step }
        // x labels: days when zoomed out, hours when zoomed in
        val pph = w / span
        val lstep = listOf(1, 3, 6, 12, 24, 48, 72).firstOrNull { it * pph >= 44 * d } ?: 72
        txt.textAlign = Paint.Align.CENTER
        for (i in i0..i1) {
            val x = xOf(i.toDouble())
            if (hourOf[i] == 0) { p.color = fg(28); cv.drawLine(x, top, x, bottom, p) }
            if (x < left - 1 || x > left + w + 1) continue
            if (lstep >= 24) { if (hourOf[i] == 0 && (i / 24) % (lstep / 24) == 0) cv.drawText(dayName[i], xOf(i + 12.0).coerceIn(left + 14 * d, left + w - 14 * d), height - 5 * d, txt) }
            else if (hourOf[i] % lstep == 0) cv.drawText(if (hourOf[i] == 0) dayName[i] else "%02d".format(hourOf[i]), x, height - 5 * d, txt)
        }
        cv.save(); cv.clipRect(left, 0f, left + w, height.toFloat())
        // now
        if (nowIdx >= 0) { p.color = fg(110); p.pathEffect = DashPathEffect(floatArrayOf(2 * d, 3 * d), 0f)
            val x = xOf(nowIdx + 0.5); cv.drawLine(x, top, x, bottom, p); p.pathEffect = null }
        // bars, side by side within each bucket
        if (bars.isNotEmpty()) {
            val bw = (pph * b * 0.8f / bars.size).toFloat()
            var k = (i0 / b) * b
            while (k <= i1) {
                bars.forEachIndexed { j, s ->
                    val v = bucketSum(s.v, k, b); if (!v.isNaN() && v > 0) {
                        p.style = Paint.Style.FILL; p.color = s.colour
                        val xx = xOf(k.toDouble()) + (pph * b * 0.1f).toFloat() + bw * j
                        cv.drawRoundRect(xx, y(v), xx + max(bw - d, d), y(max(lo, 0.0)), 2 * d, 2 * d, p)
                    }
                }
                k += b
            }
        }
        // lines
        for (s in series.filterIsInstance<Line>()) {
            p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 2.2f * d
            p.pathEffect = if (s.dashed) DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) else null
            val path = Path(); var started = false
            for (i in i0..i1) { val v = s.v[i]; if (v.isNaN()) { started = false; continue }
                val xx = xOf(i + 0.5); val yy = if (s.right) ry(v) else y(v)
                if (!started) { path.moveTo(xx, yy); started = true } else path.lineTo(xx, yy) }
            cv.drawPath(path, p); p.pathEffect = null
        }
        // reference lines
        for (s in series.filterIsInstance<HLine>()) {
            if (if (s.right) (s.y < rlo || s.y > rhi) else (s.y < lo || s.y > hi)) continue
            val yy = if (s.right) ry(s.y) else y(s.y)
            p.style = Paint.Style.STROKE; p.color = s.colour; p.strokeWidth = 1.5f * d; p.pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f)
            cv.drawLine(left, yy, left + w, yy, p); p.pathEffect = null
            txt.textAlign = Paint.Align.RIGHT; val c0 = txt.color; txt.color = s.colour; txt.isFakeBoldText = true
            cv.drawText(s.name, left + w - 2 * d, yy - 3 * d, txt); txt.color = c0; txt.isFakeBoldText = false
        }
        cv.restore()
        // right axis
        if (rightVals.isNotEmpty()) {
            txt.textAlign = Paint.Align.LEFT; val c0 = txt.color
            txt.color = series.first { isRight(it) }.colour
            val rs = niceStep((rhi - rlo) / 4); var r = rlo
            while (r <= rhi + 1e-9) { cv.drawText(fmt(r), left + w + 4 * d, ry(r) + 3.5f * d, txt); r += rs }
            txt.color = c0
        }
        // cursor + values
        if (cursor in 0 until n) drawReadout(cv, top, bottom, b, bars)
    }

    private fun drawReadout(cv: Canvas, top: Float, bottom: Float, b: Int, bars: List<Bars>) {
        val x = xOf(cursor + 0.5)
        if (x < left - 1 || x > left + plotW + 1) return
        p.style = Paint.Style.STROKE; p.color = Ui.ON; p.strokeWidth = 1.2f * d; p.pathEffect = null
        cv.drawLine(x, top, x, bottom, p)
        val rows = ArrayList<Pair<Int, String>>()
        val head = dayName[cursor] + "  " + times[cursor].substring(11, 16)
        val k = (cursor / b) * b
        val per = when (b) { 1 -> ""; 24 -> " that day"; else -> " in ${b} h" }
        for (s in series) when (s) {
            is Bars -> { val v = if (b == 1) s.v[cursor] else bucketSum(s.v, k, b); if (!v.isNaN()) rows += s.colour to "${s.name}  ${val1(v)} ${s.u}$per" }
            is Line -> { val v = s.v[cursor]; if (!v.isNaN()) {
                rows += s.colour to "${s.name}  ${val1(v)} ${s.u}" } }
            is HLine -> {}
        }
        extra?.invoke(cursor)?.let { rows += Ui.MUTED to it }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d }
        val hp = Paint(tp).apply { color = Ui.ON; isFakeBoldText = true }
        val lh = 15 * d; val pad = 8 * d
        val bw = (listOf(hp.measureText(head)) + rows.map { tp.measureText(it.second) + 10 * d }).maxOrNull()!! + pad * 2
        val bh = lh * (rows.size + 1) + pad * 1.4f
        var bx = if (x + 8 * d + bw < width) x + 8 * d else x - 8 * d - bw
        bx = bx.coerceIn(0f, max(0f, width - bw)); val by = top
        p.style = Paint.Style.FILL; p.color = (Ui.SURFACE_TOP and 0x00FFFFFF) or (0xF0 shl 24)
        cv.drawRoundRect(bx, by, bx + bw, by + bh, 10 * d, 10 * d, p)
        var ty = by + pad + 10 * d
        cv.drawText(head, bx + pad, ty, hp)
        for ((col, t) in rows) { ty += lh; p.color = col; cv.drawCircle(bx + pad + 3 * d, ty - 4 * d, 3.2f * d, p); tp.color = Ui.ON; cv.drawText(t, bx + pad + 10 * d, ty, tp) }
    }
    private fun val1(v: Double) = if (Math.abs(v) >= 100) "${v.roundToInt()}" else "%.1f".format(v)
    private fun fmt(v: Double) = if (Math.abs(v) >= 1000) "%.1fk".format(v / 1000) else if (v % 1.0 == 0.0) "${v.toInt()}" else "%.1f".format(v)

    fun legend(): View = LinearLayout(context).apply {
        setPadding(0, (6 * d).toInt(), 0, 0)
        for (s in series.filter { it !is HLine }) {
            addView(TextView(context).apply {
                text = "●  ${s.name}"; textSize = 11f; setTextColor(s.colour); setPadding(0, 0, (14 * d).toInt(), 0); maxLines = 1
            })
        }
    }
}
