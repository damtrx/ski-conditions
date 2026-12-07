package app.skibridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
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
import android.widget.Button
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
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var map: MapView
    private lateinit var topText: TextView
    private lateinit var info: TextView
    private lateinit var bridgeBtn: Button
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

    private val perms: Array<String> get() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_ADVERTISE; p += Manifest.permission.BLUETOOTH_CONNECT }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    private val locListener = LocationListener { onLocation(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = "SkiBridge/0.2 (personal ski map)"
        Configuration.getInstance().osmdroidBasePath = File(filesDir, "osmdroid")
        Configuration.getInstance().osmdroidTileCache = File(cacheDir, "tiles")
        val dp = resources.displayMetrics.density
        val pad = (10 * dp).toInt()

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(41.80, 23.45))
        }
        topText = TextView(this).apply {
            setBackgroundColor(Color.argb(200, 0, 0, 0)); setTextColor(Color.WHITE); textSize = 18f
            setPadding(pad, pad * 3, pad, pad); text = "Finding you…"
        }
        info = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding(0, 0, 0, pad / 2) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply {
            text = t; textSize = 12f; setOnClickListener { f() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        bridgeBtn = btn("Watch link") { toggleBridge() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn("Resorts") { pickResort() })
            addView(btn("Go to lift") { pickLift() })
            addView(btn("Send to watch") { exportRoute() })
            addView(bridgeBtn)
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.argb(210, 0, 0, 0)); setPadding(pad, pad, pad, pad)
            addView(info); addView(row)
        }
        setContentView(FrameLayout(this).apply {
            addView(this@MainActivity.map as android.view.View, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(topText, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            addView(bottom, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        })

        // Offline start: last resort from the phone's cache
        SkiData.lastResort(this)?.let { r -> io.execute { val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null }; main.post { m?.let { show(it) } } } }

        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1) else startLocation()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocation()
        else topText.text = "SkiBridge needs location permission."
    }

    override fun onResume() {
        super.onResume(); map.onResume()
        BridgeService.listener = { s -> runOnUiThread { info.text = s } }
        info.text = BridgeService.lastText
        bridgeBtn.text = if (BridgeService.running) "Stop link" else "Watch link"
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
        if (r == null || distanceM(l.latitude, l.longitude, r.resort.lat, r.resort.lon) > 15000) autoResort(l) else updatePosition()
        map.invalidate()
    }

    private fun autoResort(l: Location) {
        if (loading) return
        loading = true; topText.text = "Looking for ski areas near you…"
        io.execute {
            try {
                val near = SkiData.nearbyResorts(l.latitude, l.longitude, 25_000).firstOrNull()?.first
                val m = near?.let { SkiData.load(this, it) }
                main.post { loading = false; if (m != null) show(m) else topText.text = "No ski area within 25 km. Tap Resorts." }
            } catch (e: Exception) {
                main.post { loading = false; topText.text = "Can't reach OpenStreetMap: ${e.message}" }
            }
        }
    }

    private fun pickResort() {
        val l = here ?: run { toast("Waiting for GPS"); return }
        toast("Searching ski areas within 100 km…")
        io.execute {
            val list = try { SkiData.nearbyResorts(l.latitude, l.longitude) } catch (e: Exception) { main.post { toast("OpenStreetMap busy, try again") }; return@execute }
            main.post {
                if (list.isEmpty()) { toast("No ski areas found"); return@post }
                AlertDialog.Builder(this).setTitle("Ski areas")
                    .setItems(list.map { "${it.first.name}  (%.0f km)".format(it.second / 1000) }.toTypedArray()) { _, i ->
                        val r = list[i].first
                        io.execute {
                            val m = try { SkiData.load(this, r) } catch (e: Exception) { null }
                            main.post { if (m != null) { show(m); map.controller.animateTo(GeoPoint(r.lat, r.lon)) } else toast("Couldn't load ${r.name}") }
                        }
                    }.show()
            }
        }
    }

    private fun colour(e: Element): Int = if (e.isLift) Color.rgb(255, 200, 0) else when (e.kind) {
        "novice" -> Color.rgb(40, 170, 70); "easy" -> Color.rgb(30, 100, 255)
        "intermediate" -> Color.rgb(230, 30, 30); "advanced", "expert" -> Color.BLACK
        "freeride" -> Color.rgb(255, 140, 0); else -> Color.DKGRAY
    }

    private fun show(m: ResortMap) {
        resort = m; graph = SkiGraph(m); current = null; target = null; route = null
        map.overlays.removeAll { it is Polyline }
        for (e in m.elements) {
            val pl = Polyline(map)
            pl.setPoints(e.lat.indices.map { GeoPoint(e.lat[it], e.lon[it]) })
            pl.outlinePaint.color = colour(e)
            pl.outlinePaint.strokeWidth = if (e.isLift) 5f else 9f
            if (e.isLift) pl.outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(18f, 10f), 0f)
            pl.title = (if (e.isLift) "Lift: " else "Run: ") + e.name + (if (!e.isLift && e.kind.isNotBlank()) " (${e.kind})" else "")
            map.overlays.add(0, pl)
        }
        updatePosition(); map.invalidate()
    }

    private fun updatePosition() {
        val m = resort ?: return
        val l = here
        val sb = StringBuilder(m.resort.name)
        if (l != null) {
            current = SkiData.locate(m, l.latitude, l.longitude, current)
            sb.append('\n').append(current?.let { (if (it.isLift) "On lift " else "On run ") + it.name +
                (if (!it.isLift && it.kind.isNotBlank()) " · ${it.kind}" else "") } ?: "Off piste")
            target?.let { t ->
                val d = distanceM(l.latitude, l.longitude, t.lat[0], t.lon[0])
                sb.append("\nTo ").append(t.name).append(": %.1f km".format(d / 1000))
                route?.firstOrNull { it !== current }?.let { sb.append(" · next: ").append(if (it.isLift) "lift " else "run ").append(it.name) }
                if (current === t) sb.append(" · you're on it")
            }
        }
        topText.text = sb.toString()
    }

    private fun pickLift() {
        val m = resort ?: run { toast("No resort loaded"); return }
        val l = here
        val lifts = m.lifts.sortedBy { if (l == null) 0.0 else distanceM(l.latitude, l.longitude, it.lat[0], it.lon[0]) }
        if (lifts.isEmpty()) { toast("No lifts mapped here"); return }
        AlertDialog.Builder(this).setTitle("Go to lift")
            .setItems(lifts.map { it.name + if (l != null) "  (%.1f km)".format(distanceM(l.latitude, l.longitude, it.lat[0], it.lon[0]) / 1000) else "" }.toTypedArray()) { _, i ->
                setTarget(lifts[i])
            }.show()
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

    /** Hands the route to the Suunto app as GPX; it syncs to the watch and shows on the watch map. */
    private fun exportRoute() {
        val l = here; val t = target; val r = route
        if (l == null || t == null || r == null) { toast("Pick a lift first (Go to lift)"); return }
        val dir = File(cacheDir, "routes").apply { mkdirs() }
        val f = File(dir, "to-" + t.name.lowercase().replace(Regex("[^a-z0-9]+"), "-") + ".gpx")
        f.writeText(Gpx.route("To " + t.name, l.latitude, l.longitude, r))
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Open the route in the Suunto app"))
    }

    private fun toggleBridge() {
        if (BridgeService.running) BridgeService.stop(this) else BridgeService.start(this)
        main.postDelayed({ bridgeBtn.text = if (BridgeService.running) "Stop link" else "Watch link" }, 500)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
