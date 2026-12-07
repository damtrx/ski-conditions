package app.skibridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.util.concurrent.Executors

/** Piste map with you on it, which run/lift you're on, conditions, and a route to any lift. */
class MainActivity : Activity() {
    companion object { val SUUNTO_PKGS = listOf("com.stt.android.suunto", "com.stt.android") }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var map: MapView
    private lateinit var title: TextView
    private lateinit var where: TextView
    private lateinit var routeText: TextView
    private lateinit var linkPill: TextView
    private lateinit var linkBtn: TextView
    private lateinit var tiles: List<Pair<TextView, TextView>>
    private lateinit var hint: TextView
    private lateinit var logText: TextView
    private lateinit var logPanel: View
    private var dp = 1f
    private var autoPick = true
    private var me: Marker? = null
    private var here: Location? = null
    private var resort: ResortMap? = null
    private var graph: SkiGraph? = null
    private var current: Element? = null
    private var target: Element? = null
    private var routeLine: Polyline? = null
    private var route: List<Element>? = null
    private var centred = false
    private var loading = false
    private var pendingSync = false
    private var cond: Conditions? = null
    private var condLoading = false

    private val perms: Array<String> get() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_ADVERTISE; p += Manifest.permission.BLUETOOTH_CONNECT }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    private val locListener = LocationListener { onLocation(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = "SkiBridge/0.3 (personal ski map)"
        Configuration.getInstance().osmdroidBasePath = File(filesDir, "osmdroid")
        Configuration.getInstance().osmdroidTileCache = File(cacheDir, "tiles")
        dp = resources.displayMetrics.density
        window.statusBarColor = Color.rgb(16, 18, 22)
        window.navigationBarColor = Color.rgb(16, 18, 22)

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(41.80, 23.45))
        }

        // Top card: resort (tap to change), where you are, route
        title = text(20f, Color.WHITE, bold = true).apply { text = "Finding you…  ▾" }
        where = text(15f, Color.rgb(220, 224, 230))
        routeText = text(14f, Color.rgb(0, 215, 255)).apply { visibility = View.GONE }
        val topCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.argb(235, 22, 25, 31), 18f)
            setPadding(px(16), px(12), px(16), px(12)); elevation = px(6).toFloat()
            addView(title); addView(where); addView(routeText)
            setOnClickListener { pickResort() }
        }

        // Round map buttons on the right
        val fabs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(fab("◎") { here?.let { map.controller.animateTo(GeoPoint(it.latitude, it.longitude)) } ?: toast("Waiting for GPS") })
            addView(fab("ALL", 12f) { fitResort() })
            addView(fab("+") { map.controller.zoomIn() })
            addView(fab("−") { map.controller.zoomOut() })
        }

        // Bottom sheet: watch link, conditions, actions
        linkPill = text(14f, Color.WHITE, bold = true).apply { setOnClickListener { logPanel.visibility = if (logPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE } }
        linkBtn = text(14f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(px(14), px(8), px(14), px(8)); setOnClickListener { toggleBridge() }
        }
        val linkRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(linkPill, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(linkBtn)
        }
        logText = text(11f, Color.rgb(150, 158, 170)).apply { typeface = Typeface.MONOSPACE; setPadding(0, px(6), 0, 0) }
        val logBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; addView(logText) }
        logPanel = logBox
        val labels = listOf("LIFTS", "RUNS", "SNOW", "TOP", "BASE", "NEW SNOW")
        tiles = labels.map { text(17f, Color.WHITE, bold = true).apply { text = "–"; maxLines = 1 } to text(10f, Color.rgb(140, 148, 160)).apply { text = it; letterSpacing = 0.06f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, px(10), 0, px(4))
            for (r in 0..1) addView(LinearLayout(this@MainActivity).apply {
                for (c in 0..2) {
                    val (v, l) = tiles[r * 3 + c]
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; background = round(Color.rgb(34, 38, 46), 12f)
                        setPadding(px(10), px(8), px(10), px(8)); addView(v); addView(l)
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(3), px(3), px(3), px(3)) })
                }
            })
        }
        hint = text(12f, Color.rgb(150, 158, 170)).apply { text = "Loading conditions…"; setPadding(px(3), 0, 0, px(4)) }
        val actions = LinearLayout(this).apply {
            setPadding(0, px(8), 0, 0)
            addView(pill("Go to lift", Color.rgb(0, 122, 255)) { pickLift() }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(4) })
            addView(pill("Sync to Suunto", Color.rgb(52, 58, 70)) { exportRoute() }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginStart = px(4) })
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Color.argb(240, 16, 18, 22)); cornerRadii = floatArrayOf(px(22).toFloat(), px(22).toFloat(), px(22).toFloat(), px(22).toFloat(), 0f, 0f, 0f, 0f) }
            setPadding(px(16), px(14), px(16), px(14)); elevation = px(8).toFloat()
            addView(linkRow); addView(logPanel); addView(grid); addView(hint); addView(actions)
        }
        // Map area (with the card and buttons) above the sheet, so the sheet never covers the buttons
        val mapArea = FrameLayout(this).apply {
            addView(this@MainActivity.map as View, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(topCard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply { setMargins(px(12), px(12), px(12), 0) })
            addView(fabs, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(12), px(28)) })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(16, 18, 22))
            addView(mapArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(sheet, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -px(20) })
        })
        renderLink()
        pendingSync = intent?.getBooleanExtra(SyncReceiver.EXTRA_SYNC, false) == true
        SyncReceiver.schedule(this)

        // Offline start: last resort from the phone's cache
        SkiData.lastResort(this)?.let { r -> io.execute { val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null }; main.post { m?.let { show(it) } } } }

        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1) else startLocation()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocation()
        else where.text = "SkiBridge needs location permission."
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.getBooleanExtra(SyncReceiver.EXTRA_SYNC, false)) { if (resort != null) exportRoute() else pendingSync = true }
    }

    override fun onResume() {
        super.onResume(); map.onResume()
        BridgeService.listener = { _ -> runOnUiThread { renderLink() } }
        resort?.let { m -> if (cond?.info?.resort != m.resort || System.currentTimeMillis() - (cond?.fetchedAtMs ?: 0) > 30 * 60_000L) loadConditions(m) }
        renderLink()
    }
    override fun onPause() { BridgeService.listener = null; map.onPause(); super.onPause() }
    override fun onDestroy() { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener); io.shutdownNow(); super.onDestroy() }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, 3000L, 5f, locListener, Looper.getMainLooper())
                    lm.getLastKnownLocation(p)?.let { if (here == null) onLocation(it) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun onLocation(l: Location) {
        here = l
        val p = GeoPoint(l.latitude, l.longitude)
        val m = me ?: Marker(map).also {
            it.title = "You"; it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            it.icon = getDrawable(android.R.drawable.presence_online); map.overlays.add(it); me = it
        }
        m.position = p
        if (!centred) { map.controller.setCenter(p); centred = true }
        val r = resort
        if (autoPick && (r == null || distanceM(l.latitude, l.longitude, r.resort.lat, r.resort.lon) > 15000)) autoResort(l) else updatePosition()
        map.invalidate()
    }

    private fun autoResort(l: Location) {
        if (loading) return
        loading = true; where.text = "Looking for ski areas near you…"
        io.execute {
            try {
                val near = SkiData.nearby(this, l.latitude, l.longitude, 25_000).firstOrNull()?.first
                val m = near?.let { SkiData.load(this, it) }
                main.post { loading = false; if (m != null) show(m) else { title.text = "No ski area nearby  ▾"; where.text = "Tap here to pick a resort" } }
            } catch (e: Exception) {
                main.post { loading = false; where.text = "Couldn't load ski areas: ${e.message}" }
            }
        }
    }

    private fun pickResort() {
        val l = here
        io.execute {
            val all = try { SkiData.bundledResorts(this) } catch (e: Exception) { emptyList() }
            if (all.isEmpty()) { main.post { toast("No ski areas found") }; return@execute }
            val byDist = if (l != null) all.map { it to distanceM(l.latitude, l.longitude, it.lat, it.lon) }.sortedBy { it.second }
                         else all.sortedBy { it.name }.map { it to -1.0 }
            main.post { showPicker(byDist) }
        }
    }

    /** Searchable resort list: nearest first; typing searches every bundled European resort. */
    private fun showPicker(all: List<Pair<Resort, Double>>) {
        var shown: List<Pair<Resort, Double>> = all.take(60)
        lateinit var dlg: AlertDialog
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size + 1
            override fun getItem(i: Int) = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup?): View = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(20), px(12), px(20), px(12))
                if (i == 0) {
                    addView(text(16f, Color.WHITE, bold = true).apply { text = "◎  Nearest resort" })
                    addView(text(13f, Color.rgb(150, 158, 170)).apply { text = if (autoPick) "Selected · follows your position" else "Follow your position" })
                    return@apply
                }
                val (r, d) = shown[i - 1]
                val c = SkiData.counts(r)
                val parts = ArrayList<String>()
                SkiData.country(r)?.let { parts += it }
                if (c != null) { parts += "${c.first} runs"; parts += "${c.second} lifts" }
                if (d >= 0) parts += "%.0f km".format(d / 1000)
                val sel = !autoPick && resort?.resort == r
                addView(text(16f, Color.WHITE, bold = true).apply { text = (if (sel) "✓  " else "") + r.name })
                addView(text(13f, Color.rgb(150, 158, 170)).apply { text = parts.joinToString(" · ") })
            }
        }
        val search = android.widget.EditText(this).apply {
            hint = "Search ${all.size} resorts in Europe"; setTextColor(Color.WHITE); setHintTextColor(Color.rgb(130, 138, 150))
            setSingleLine(); setPadding(px(20), px(12), px(20), px(12))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    val q = Translit.toAscii(e?.toString() ?: "").uppercase().trim()
                    shown = if (q.isEmpty()) all.take(60)
                            else all.filter { (r, _) -> r.name.contains(q) || SkiData.country(r) == q }.take(200)
                    adapter.notifyDataSetChanged()
                }
            })
        }
        val list = android.widget.ListView(this).apply {
            this.adapter = adapter
            setOnItemClickListener { _, _, i, _ ->
                dlg.dismiss()
                if (i == 0) { autoPick = true; BridgeService.chosen = null; BridgeService.chosenChanged = true; here?.let { resort = null; autoResort(it) } }
                else {
                    val r = shown[i - 1].first
                    autoPick = false; BridgeService.chosen = r; BridgeService.chosenChanged = true
                    io.execute {
                        val m = try { SkiData.load(this@MainActivity, r) } catch (e: Exception) { null }
                        main.post { if (m != null) { show(m); fitResort() } else toast("Couldn't load ${r.name}") }
                    }
                }
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search); addView(list, LinearLayout.LayoutParams(MATCH_PARENT, px(420)))
        }
        dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Ski resorts")
            .setView(box).setNegativeButton("Cancel", null).create()
        dlg.show()
    }

    /** Dark list dialog with a title and a grey subtitle per row. */
    private fun choose(heading: String, rows: List<Pair<String, String>>, onPick: (Int) -> Unit) {
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(i: Int) = rows[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup?): View = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(20), px(12), px(20), px(12))
                addView(text(16f, Color.WHITE, bold = true).apply { text = rows[i].first })
                if (rows[i].second.isNotBlank()) addView(text(13f, Color.rgb(150, 158, 170)).apply { text = rows[i].second })
            }
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(heading)
            .setAdapter(adapter) { _, i -> onPick(i) }.setNegativeButton("Cancel", null).show()
    }

    private fun fitResort() {
        val m = resort ?: run { toast("No resort loaded"); return }
        var n = -90.0; var s = 90.0; var e = -180.0; var w = 180.0
        for (el in m.elements) for (i in el.lat.indices) {
            n = maxOf(n, el.lat[i]); s = minOf(s, el.lat[i]); e = maxOf(e, el.lon[i]); w = minOf(w, el.lon[i])
        }
        if (n < s) { map.controller.animateTo(GeoPoint(m.resort.lat, m.resort.lon)); return }
        map.post { map.zoomToBoundingBox(org.osmdroid.util.BoundingBox(n, e, s, w), true, px(60)) }
    }

    private fun renderLink() {
        val on = BridgeService.running
        val sn = BridgeService.snap
        val lines = (sn?.ble ?: "").split('\n')
        val (dotColour, label) = when {
            !on -> Color.rgb(120, 126, 136) to "Watch link off"
            sn?.watchOn == true -> Color.rgb(52, 199, 89) to "Watch connected"
            else -> Color.rgb(255, 179, 0) to "Waiting for watch…"
        }
        linkPill.text = SpannableStringBuilder("●  ").apply {
            setSpan(ForegroundColorSpan(dotColour), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); append(label); append("  ▾")
        }
        linkBtn.text = if (on) "Stop" else "Start link"
        linkBtn.background = round(if (on) Color.rgb(52, 58, 70) else Color.rgb(52, 199, 89), 20f)
        logText.text = (listOf(lines.firstOrNull() ?: "") + lines.drop(1) + listOfNotNull(sn?.error?.let { "note: $it" }))
            .filter { it.isNotBlank() }.joinToString("\n").ifBlank { "No Bluetooth events yet" }

        // Newest of: what the watch link fetched for this resort, or the phone's own fetch
        val linkCond = sn?.cond?.takeIf { it.info.resort == resort?.resort }
        val c = if (linkCond != null && linkCond.fetchedAtMs >= (cond?.fetchedAtMs ?: 0)) linkCond else cond
        hint.visibility = if (c == null) View.VISIBLE else View.GONE
        hint.text = if (resort == null) "Pick a resort to see conditions." else if (condLoading) "Loading conditions…" else "Couldn't load conditions. Check your internet."
        fun t(i: Int, s: String) { tiles[i].first.text = s }
        if (c == null) { for (i in tiles.indices) t(i, "–"); return }
        val i = c.info
        val live = c.status
        t(0, if (live?.liftsOpen != null) "${live.liftsOpen}/${live.liftsTotal ?: i.liftsTotal}" else "${i.liftsTotal}")
        t(1, if (live?.kmOpen != null) "${live.kmOpen}/${live.kmTotal} km" else "${i.runsTotal}")
        tiles[0].second.text = if (live?.liftsOpen != null) "LIFTS OPEN" else "LIFTS"
        tiles[1].second.text = if (live?.kmOpen != null) "SLOPES OPEN" else "RUNS"
        t(2, (live?.snowTopCm ?: c.top?.snowDepthCm)?.let { "$it cm" } ?: "–")
        t(3, c.top?.tempC?.let { "%.0f°".format(it) } ?: "–")
        t(4, c.base?.tempC?.let { "%.0f°".format(it) } ?: "–")
        t(5, c.top?.newSnow24hCm?.let { "$it cm" } ?: "–")
        tiles[3].second.text = c.top?.windKmh?.let { "TOP · ${it.toInt()} KM/H" } ?: ("TOP " + (i.topEle?.let { "${it.toInt()} M" } ?: ""))
        tiles[4].second.text = "BASE " + (i.baseEle?.let { "${it.toInt()} M" } ?: "")
    }

    // --- small view helpers
    private fun px(v: Int) = (v * dp).toInt()
    private fun round(c: Int, r: Float) = GradientDrawable().apply { setColor(c); cornerRadius = r * dp }
    private fun text(size: Float, colour: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(colour); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun pill(t: String, bg: Int, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); background = round(bg, 24f)
        isClickable = true; setOnClickListener { f() }
    }
    private fun fab(t: String, size: Float = 20f, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = size; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(30, 34, 40)); gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        elevation = px(4).toFloat(); isClickable = true; setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(px(46), px(46)).apply { setMargins(0, px(5), 0, px(5)) }
    }

    private fun colour(e: Element): Int = if (e.isLift) Color.rgb(255, 200, 0) else when (e.kind) {
        "novice" -> Color.rgb(40, 170, 70); "easy" -> Color.rgb(30, 100, 255)
        "intermediate" -> Color.rgb(230, 30, 30); "advanced", "expert" -> Color.BLACK
        "freeride" -> Color.rgb(255, 140, 0); else -> Color.DKGRAY
    }

    private fun show(m: ResortMap) {
        resort = m; graph = SkiGraph(m); current = null; target = null; route = null
        if (pendingSync) { pendingSync = false; main.post { exportRoute() } }
        map.overlays.removeAll { it is Polyline }
        for (e in m.elements) {
            val pl = Polyline(map)
            pl.setPoints(e.lat.indices.map { GeoPoint(e.lat[it], e.lon[it]) })
            pl.outlinePaint.color = colour(e)
            pl.outlinePaint.strokeWidth = if (e.isLift) 8f else 9f
            if (e.isLift) pl.outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(18f, 10f), 0f)
            pl.title = (if (e.isLift) "Lift: " else "Run: ") + e.name + (if (!e.isLift && e.kind.isNotBlank()) " (${e.kind})" else "")
            if (e.isLift) pl.setOnClickListener { _, _, _ -> liftTapped(e); true }
            map.overlays.add(0, pl)
        }
        updatePosition(); map.invalidate()
        if (cond?.info?.resort != m.resort) { cond = null; renderLink() }
        loadConditions(m)
    }

    /** Fetches weather (Open-Meteo) and lift/slope status straight from the phone: no watch link needed. */
    private fun loadConditions(m: ResortMap) {
        if (condLoading) return
        condLoading = true; renderLink()
        io.execute {
            val info = infoFromMap(m)
            val top = try { OpenMeteo.weather(info.topLat, info.topLon, info.topEle) } catch (e: Exception) { null }
            val base = try { OpenMeteo.weather(info.baseLat, info.baseLon, info.baseEle) } catch (e: Exception) { null }
            val live = statusProviders.firstNotNullOfOrNull { p -> try { p.status(m.resort) } catch (e: Exception) { null } }
            val d = here?.let { distanceM(it.latitude, it.longitude, m.resort.lat, m.resort.lon) } ?: 0.0
            val c = Conditions(info, top, base, live, d, System.currentTimeMillis())
            main.post { condLoading = false; if (resort?.resort == m.resort) cond = c; renderLink() }
        }
    }

    private fun updatePosition() {
        val m = resort ?: return
        val l = here
        title.text = m.resort.name + (if (autoPick) "" else "  ·  pinned") + "  ▾"
        if (l == null) { where.text = "Waiting for GPS…"; return }
        val far = distanceM(l.latitude, l.longitude, m.resort.lat, m.resort.lon)
        current = SkiData.locate(m, l.latitude, l.longitude, current)
        val cur = current
        where.text = when {
            cur != null -> SpannableStringBuilder("●  ").apply {
                setSpan(ForegroundColorSpan(colour(cur)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(if (cur.isLift) "On lift " else "On run "); append(cur.name)
                if (!cur.isLift && cur.kind.isNotBlank()) append(" · ").append(cur.kind)
            }
            far > 5000 -> "%.0f km away".format(far / 1000)
            else -> "Off piste"
        }
        val t = target
        if (t == null) { routeText.visibility = View.GONE; return }
        val d = distanceM(l.latitude, l.longitude, t.lat[0], t.lon[0])
        val sb = StringBuilder("➜ ").append(t.name).append("  %.1f km".format(d / 1000))
        if (current === t) sb.append(" · you're on it")
        else route?.firstOrNull { it !== current }?.let { sb.append("\nNext: ").append(if (it.isLift) "lift " else "run ").append(it.name) }
        routeText.text = sb; routeText.visibility = View.VISIBLE
    }

    private fun pickLift() {
        val m = resort ?: run { toast("No resort loaded"); return }
        val l = here
        val lifts = m.lifts.sortedBy { if (l == null) 0.0 else distanceM(l.latitude, l.longitude, it.lat[0], it.lon[0]) }
        if (lifts.isEmpty()) { toast("No lifts mapped here"); return }
        val rows = lifts.map { it.name to (if (l != null) "%.1f km to the bottom".format(distanceM(l.latitude, l.longitude, it.lat[0], it.lon[0]) / 1000) else "") }
        choose("Go to lift", rows) { i -> setTarget(lifts[i]) }
    }

    /** Tap on a lift: name, route there, and the resort's webcams. */
    private fun liftTapped(e: Element) {
        val m = resort ?: return
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(e.name.ifBlank { "Lift" })
            .setMessage(listOf(e.kind.replace('_', ' '), m.resort.name).filter { it.isNotBlank() }.joinToString(" · "))
            .setPositiveButton("Webcams") { _, _ -> openWebcams(m.resort) }
            .setNeutralButton("Go here") { _, _ -> setTarget(e) }
            .setNegativeButton("Close", null).show()
    }

    private fun openWebcams(r: Resort) {
        toast("Finding webcams…")
        io.execute {
            val url = SkiresortInfo.webcams(r)
                ?: "https://www.google.com/search?q=" + java.net.URLEncoder.encode("${r.name} ski webcam", "UTF-8")
            main.post {
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (ex: Exception) { toast("No browser found") }
            }
        }
    }

    private fun setTarget(t: Element) {
        val l = here ?: run { toast("Waiting for GPS"); return }
        val g = graph ?: return
        target = t
        val from = current ?: g.nearest(l.latitude, l.longitude)
        route = from?.let { if (it === t) emptyList() else g.route(it, t) }
        routeLine?.let { map.overlays.remove(it) }
        val r = route
        if (r == null) { toast("No way down/up found to ${t.name} on the mapped runs"); routeLine = null }
        else {
            val pts = ArrayList<GeoPoint>().apply { add(GeoPoint(l.latitude, l.longitude)) }
            for (e in r) for (i in e.lat.indices) pts.add(GeoPoint(e.lat[i], e.lon[i]))
            routeLine = Polyline(map).apply {
                setPoints(pts); outlinePaint.color = Color.argb(200, 0, 215, 255); outlinePaint.strokeWidth = 16f
                outlinePaint.strokeCap = Paint.Cap.ROUND
            }
            map.overlays.add(routeLine)
        }
        updatePosition(); map.invalidate()
    }

    /**
     * The day's file for the watch: route to the chosen lift (or base to top) plus waypoints named
     * with today's conditions. Opened in the Suunto app, it syncs to the watch map like any route.
     */
    private fun exportRoute() {
        val m = resort ?: run { toast("No resort loaded"); return }
        val l = here
        toast("Syncing today's conditions to Suunto…")
        io.execute {
            val snapCond = cond?.takeIf { it.info.resort == m.resort }
            val info = snapCond?.info ?: infoFromMap(m)
            val top = snapCond?.top ?: try { OpenMeteo.weather(info.topLat, info.topLon, info.topEle) } catch (e: Exception) { null }
            val base = snapCond?.base ?: try { OpenMeteo.weather(info.baseLat, info.baseLon, info.baseEle) } catch (e: Exception) { null }
            val live = snapCond?.status ?: statusProviders.firstNotNullOfOrNull { p -> try { p.status(m.resort) } catch (e: Exception) { null } }
            fun t(w: Weather?) = w?.tempC?.let { "%.0fC".format(it) } ?: "?C"
            val snowTop = live?.snowTopCm ?: top?.snowDepthCm
            val snowBase = live?.snowBaseCm ?: base?.snowDepthCm
            val w = ArrayList<Gpx.Wpt>()
            // Waypoint names are what the watch shows: keep them short.
            w += Gpx.Wpt(m.resort.lat, m.resort.lon,
                if (live?.liftsOpen != null) "LIFTS ${live.liftsOpen}/${live.liftsTotal} OPEN" else "LIFTS ${info.liftsTotal} (NO STATUS)")
            if (live?.kmOpen != null) w += Gpx.Wpt(info.baseLat + 0.0004, info.baseLon, "SLOPES ${live.kmOpen}/${live.kmTotal} KM")
            w += Gpx.Wpt(info.topLat, info.topLon, "TOP ${t(top)} SNOW ${snowTop ?: "?"}CM W${top?.windKmh?.toInt() ?: "?"}")
            w += Gpx.Wpt(info.baseLat, info.baseLon, "BASE ${t(base)} SNOW ${snowBase ?: "?"}CM NEW ${top?.newSnow24hCm ?: "?"}")
            val day = java.text.SimpleDateFormat("dd.MM", java.util.Locale.US).format(java.util.Date())
            val tg = target; val r = route
            val gpx: String; val nm: String
            if (tg != null && r != null && l != null) {
                nm = "${m.resort.name} $day TO ${tg.name}".take(60)
                gpx = Gpx.route(nm, l.latitude, l.longitude, r, w)
            } else {
                nm = "${m.resort.name} $day".take(60)
                gpx = Gpx.route(nm, info.baseLat, info.baseLon, emptyList(), w).replace("</trkseg>",
                    "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>\n</trkseg>".format(java.util.Locale.US, info.topLat, info.topLon))
            }
            val dir = File(cacheDir, "routes").apply { mkdirs() }
            val f = File(dir, nm.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') + ".gpx")
            f.writeText(gpx)
            main.post {
                val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/gpx+xml"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                // Straight to the Suunto app when it's installed; otherwise let the user pick.
                val direct = SUUNTO_PKGS.firstNotNullOfOrNull { pkg ->
                    listOf(Intent(send).setPackage(pkg),
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/gpx+xml").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).setPackage(pkg))
                        .firstOrNull { it.resolveActivity(packageManager) != null }
                }
                try { startActivity(direct ?: Intent.createChooser(send, "Sync to Suunto")) }
                catch (e: Exception) { startActivity(Intent.createChooser(send, "Sync to Suunto")) }
            }
        }
    }

    private fun toggleBridge() {
        if (BridgeService.running) BridgeService.stop(this) else BridgeService.start(this)
        if (!autoPick) { BridgeService.chosen = resort?.resort; BridgeService.chosenChanged = true }
        main.postDelayed({ renderLink() }, 500)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
