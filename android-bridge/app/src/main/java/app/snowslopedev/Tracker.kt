package app.snowslopedev

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location

/**
 * Ski day totals (off by default, it keeps GPS fast): km skied and on lifts, metres down and up, lift rides, top speed.
 * Fed by the background service. Height comes from the barometer when the phone has one (GPS height is jumpy).
 * When the watch is linked and recording an exercise, its own totals (packet 14) are shown as well.
 */
object Tracker {
    private fun p(c: Context) = c.getSharedPreferences("track", Context.MODE_PRIVATE)
    fun on(c: Context) = p(c).getBoolean("on", false)
    fun setOn(c: Context, v: Boolean) { p(c).edit().putBoolean("on", v).putBoolean("paused", false).apply(); autoPaused = false; anchor = null; if (!v) stopBaro() }

    // --- pause: by hand (button) or automatic (still for 2 min, e.g. hut or queue); paused = nothing counted, GPS slower ---
    fun paused(c: Context) = p(c).getBoolean("paused", false)
    fun setPaused(c: Context, v: Boolean) { p(c).edit().putBoolean("paused", v).apply(); autoPaused = false; anchor = null; last = null; refAlt = Double.NaN; onIdle?.invoke() }
    @Volatile var autoPaused = false; private set
    /** True when GPS can run slow (paused by hand or automatically). */
    fun idle(c: Context) = on(c) && (paused(c) || autoPaused)
    var onIdle: (() -> Unit)? = null
    private var anchor: Location? = null

    data class Day(val skiM: Double, val liftM: Double, val downM: Double, val upM: Double, val rides: Int, val maxKmh: Int,
                   val wDistM: Int, val wUpM: Int, val wDownM: Int, val wAt: Long, val resort: String = "", val activeS: Int = 0,
                   val skiS: Int = 0, val liftS: Int = 0, val nRuns: Int = 0, val runs: Map<String, Int> = emptyMap())
    private fun runsJson(m: Map<String, Int>) = org.json.JSONObject(m as Map<*, *>).toString()
    private fun runsOf(j: String?): Map<String, Int> = try { val o = org.json.JSONObject(j ?: "{}"); o.keys().asSequence().associateWith { o.getInt(it) } } catch (e: Exception) { emptyMap() }
    private var lastRunName: String? = null
    /** Resort name of the current fixes (set by the service). */
    @Volatile var resortName: String = ""
    private fun today() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    private fun roll(c: Context) {
        val t = today()
        val prev = p(c).getString("day", "") ?: ""
        if (prev != t) {
            // keep the finished day (if anything was skied) for the 7-day history
            val hist = history(c).filter { it.first != prev }.toMutableList()
            val d = rawDay(c)
            if (prev.isNotBlank() && (d.skiM > 0 || d.liftM > 0 || d.wDistM > 0)) hist += prev to d
            val keep = hist.sortedByDescending { it.first }.take(7)
            val arr = org.json.JSONArray(); for ((k, v) in keep) arr.put(org.json.JSONArray(listOf(k, v.skiM, v.liftM, v.downM, v.upM, v.rides, v.maxKmh, v.wDistM, v.wUpM, v.wDownM, v.resort, v.activeS, v.skiS, v.liftS, v.nRuns, runsJson(v.runs))))
            p(c).edit().clear().putBoolean("on", on(c)).putBoolean("paused", paused(c)).putString("day", t).putString("hist", arr.toString()).apply()
        }
    }
    // TEMPORARY demo (remove later): fake past days to preview the list
    fun demoHistory(c: Context, on: Boolean) {
        if (!on) { p(c).edit().remove("hist").apply(); return }
        val f = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US); val cal = java.util.Calendar.getInstance()
        val r = java.util.Random(7); val arr = org.json.JSONArray()
        for (i in 1..7) {
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            if (i == 4) continue   // a rest day
            val ski = 18000.0 + r.nextInt(22000); val rides = 9 + r.nextInt(14)
            arr.put(org.json.JSONArray(listOf(f.format(cal.time), ski, rides * 1300.0, ski * 0.17, ski * 0.17, rides, 58 + r.nextInt(30), 0, 0, 0, listOf("BANSKO", "BOROVETS", "PAMPOROVO")[i % 3], 9000 + r.nextInt(9000),
                6000 + r.nextInt(5000), 3000 + r.nextInt(3000), rides + 2,
                runsJson(listOf("Plato", "Tomba", "Shiligarnika", "Kolarski", "Strazhite", "Banderitsa").shuffled(r).take(4).withIndex().associate { (j, n) -> n to 5 - j + r.nextInt(2) }))))
        }
        p(c).edit().putString("hist", arr.toString()).apply()
    }
    /** Past days, newest first: (yyyyMMdd, totals). */
    fun history(c: Context): List<Pair<String, Day>> = try {
        val a = org.json.JSONArray(p(c).getString("hist", "[]"))
        List(a.length()) { i -> val r = a.getJSONArray(i)
            r.getString(0) to Day(r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getDouble(4), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getInt(9), 0L, r.optString(10, ""), r.optInt(11, 0),
                r.optInt(12, 0), r.optInt(13, 0), r.optInt(14, 0), runsOf(r.optString(15, "{}"))) }
    } catch (e: Exception) { emptyList() }
    fun day(c: Context): Day { roll(c); return rawDay(c) }
    private fun rawDay(c: Context): Day { val s = p(c)
        return Day(s.getFloat("ski", 0f).toDouble(), s.getFloat("lift", 0f).toDouble(), s.getFloat("down", 0f).toDouble(), s.getFloat("up", 0f).toDouble(),
            s.getInt("rides", 0), s.getInt("vmax", 0), s.getInt("wd", 0), s.getInt("wu", 0), s.getInt("wdn", 0), s.getLong("wat", 0L), s.getString("res", "") ?: "", s.getInt("act", 0),
            s.getInt("tski", 0), s.getInt("tlift", 0), s.getInt("nruns", 0), runsOf(s.getString("runs", "{}"))) }
    fun reset(c: Context) { val h = p(c).getString("hist", "[]"); p(c).edit().clear().putBoolean("on", on(c)).putString("day", today()).putString("hist", h).apply(); last = null; refAlt = Double.NaN }

    // --- barometer height ---
    @Volatile private var baroAlt = Double.NaN
    private var sm: SensorManager? = null
    private val baro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) { val a = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, e.values[0]).toDouble()
            baroAlt = if (baroAlt.isNaN()) a else baroAlt * 0.8 + a * 0.2 }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    fun startBaro(c: Context) {
        if (sm != null) return
        val m = c.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = m.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return
        sm = m; m.registerListener(baro, s, SensorManager.SENSOR_DELAY_NORMAL)
    }
    fun stopBaro() { sm?.unregisterListener(baro); sm = null; baroAlt = Double.NaN }

    private var last: Location? = null
    private var refAlt = Double.NaN
    private var lastEl: Element? = null

    /** One GPS fix; `el` = run or lift you are on (null = off piste / not at a resort). */
    fun onFix(c: Context, l: Location, el: Element?) {
        if (!on(c) || paused(c)) return
        roll(c); startBaro(c)
        if (l.accuracy <= 30f) {
            val a = anchor
            if (a == null || a.distanceTo(l) > (if (autoPaused) 25f else 20f)) {
                anchor = l
                if (autoPaused) { autoPaused = false; last = l; refAlt = Double.NaN; onIdle?.invoke() }   // moving again
            } else if (!autoPaused && el?.isLift != true && l.time - a.time > 120_000L) { autoPaused = true; onIdle?.invoke() }
        }
        if (autoPaused) return
        val s = p(c); val e = s.edit()
        val prev = last
        if (l.accuracy <= 30f) {
            if (prev != null) {
                val d = prev.distanceTo(l).toDouble()
                val dt = (l.time - prev.time) / 1000.0
                if (d in 2.0..400.0 && dt in 0.5..120.0 && d / dt < 45) {   // < 160 km/h: no GPS jumps
                    e.putInt("act", s.getInt("act", 0) + dt.toInt())   // time on snow (moving or on a lift)
                    if (el?.isLift == true) e.putInt("tlift", s.getInt("tlift", 0) + dt.toInt()) else if (d / dt > 1.5) e.putInt("tski", s.getInt("tski", 0) + dt.toInt())
                    if (el != null && resortName.isNotBlank()) e.putString("res", resortName)
                    if (el?.isLift == true) e.putFloat("lift", (s.getFloat("lift", 0f) + d).toFloat())
                    else if (d / dt > 1.5) e.putFloat("ski", (s.getFloat("ski", 0f) + d).toFloat())   // moving, not standing in a queue
                }
            }
            last = l
        }
        // height: 6 m steps so noise doesn't add up; up on a lift = lift metres, down = skied metres
        val alt = if (!baroAlt.isNaN()) baroAlt else if (l.hasAltitude() && l.vAcc() < 20) l.altitude else Double.NaN
        if (!alt.isNaN()) {
            if (refAlt.isNaN()) refAlt = alt
            if (alt - refAlt > 6) { if (el?.isLift == true) e.putFloat("up", (s.getFloat("up", 0f) + (alt - refAlt)).toFloat()); refAlt = alt }
            else if (refAlt - alt > 6) { if (el?.isLift != true) e.putFloat("down", (s.getFloat("down", 0f) + (refAlt - alt)).toFloat()); refAlt = alt }
        }
        if (el != null && el !== lastEl && el.isLift) { e.putInt("rides", s.getInt("rides", 0) + 1); lastRunName = null }
        // runs: a new one each time you get onto a run with another name (or after a lift)
        if (el != null && !el.isLift && el !== lastEl && el.name != lastRunName) {
            lastRunName = el.name; e.putInt("nruns", s.getInt("nruns", 0) + 1)
            if (el.name != "RUN" && el.name.isNotBlank()) { val m = runsOf(s.getString("runs", "{}")).toMutableMap(); m[el.name.trim()] = (m[el.name.trim()] ?: 0) + 1; e.putString("runs", runsJson(m)) }
        }
        if (el != null) lastEl = el
        if (el?.isLift == false && l.hasSpeed() && l.accuracy < 25f) {
            val v = (l.speed * 3.6f).toInt(); if (v in (s.getInt("vmax", 0) + 1)..140) e.putInt("vmax", v)
        }
        e.apply()
    }
    private fun Location.vAcc(): Float = if (android.os.Build.VERSION.SDK_INT >= 26 && hasVerticalAccuracy()) verticalAccuracyMeters else 99f

    /** Watch exercise totals (packet 14). */
    fun onWatch(c: Context, distM: Int, upM: Int, downM: Int) {
        roll(c); p(c).edit().putInt("wd", distM).putInt("wu", upM).putInt("wdn", downM).putLong("wat", System.currentTimeMillis()).apply()
    }
}
