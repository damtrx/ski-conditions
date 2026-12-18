package app.snowslopedev

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.firestore.ListenerRegistration
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Free 3D map (no Mapbox account): MapLibre GL JS in a WebView (assets/map3d.html) with AWS Terrain Tiles,
 * OpenTopoMap / OpenStreetMap / Esri imagery, pistes, open/closed dots, route, friends, meeting points and
 * falling snow drawn on top when it is snowing at the resort. Routing and search come from the 2D map.
 */
class MapLibreActivity : androidx.activity.ComponentActivity() {
    private lateinit var web: WebView
    private val io = Executors.newSingleThreadExecutor()
    private var ready = false
    private var friendsRegs: List<ListenerRegistration> = emptyList()
    private var friends: List<Chat.Friend> = emptyList()
    private var meets: List<Chat.Meet> = emptyList()
    private var me: Location? = null
    private var skiMap: ResortMap? = null
    private var tilted = true
    private var northArrow: android.widget.ImageView? = null
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val redraw = object : Runnable { override fun run() { drawFriends(); drawRoute(); ticker.postDelayed(this, 30_000L) } }
    private fun px(v: Int) = Ui.dp(this, v)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun js(s: String) { if (ready) web.evaluateJavascript(s, null) }
    private fun prefs() = getSharedPreferences("ui", 0)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.allowFileAccess = true
            setBackgroundColor(Color.rgb(207, 214, 220))
            addJavascriptInterface(Bridge(), "Android")
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // top: back, resort, search; route card under it
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.shape(this@MapLibreActivity, Ui.SURFACE_HI, 28); elevation = px(6).toFloat()
            setPadding(px(4), px(4), px(8), px(4))
            addView(Ui.iconButton(this@MapLibreActivity, R.drawable.ic_back) { finish() })
            addView(Ui.text(this@MapLibreActivity, 17f, Ui.ON, 600).apply { text = SkiData.lastResort(this@MapLibreActivity)?.name ?: "3D map" })
            addView(Ui.iconButton(this@MapLibreActivity, R.drawable.ic_search) { search() }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(8) })
        }
        routeTitle = Ui.text(this, 15f, Ui.ON, 600).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        routeText = Ui.text(this, 14f, Ui.ON).apply { maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END }
        routeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; background = Ui.shape(this@MapLibreActivity, Ui.SURFACE_HI, 20); elevation = px(6).toFloat()
            setPadding(px(14), px(10), px(8), px(10)); isClickable = true
            setOnClickListener { routeText.maxLines = if (routeText.maxLines == 4) 40 else 4 }
            addView(LinearLayout(this@MapLibreActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(routeTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(FrameLayout(this@MapLibreActivity).apply {
                    background = Ui.pressable(this@MapLibreActivity, Ui.SURFACE_TOP, 18); isClickable = true
                    setOnClickListener { MainActivity.inst?.get()?.clearRoute(); drawRoute(); updateRouteCard() }
                    addView(Ui.icon(this@MapLibreActivity, R.drawable.ic_close, Ui.DANGER), FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER))
                }, LinearLayout.LayoutParams(px(36), px(36)))
            })
            addView(routeText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4) })
        }
        root.addView(FrameLayout(this).apply {
            Ui.insets(this, top = true, bottom = false)
            addView(LinearLayout(this@MapLibreActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(routeCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8); marginEnd = px(72) })
                addView(pickCard(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8); marginEnd = px(72) })
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(12), px(8), px(12), 0) })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        // right: north, map look, 2D/3D, my location
        northArrow = Ui.icon(this, R.drawable.ic_route, Color.rgb(255, 92, 92))
        fun square(v: View, f: () -> Unit) = v.apply { background = Ui.pressable(this@MapLibreActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat(); isClickable = true; setOnClickListener { f() } }
        val fabs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            Ui.insets(this, top = false, bottom = true)
            addView(square(FrameLayout(this@MapLibreActivity).apply {
                addView(northArrow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(px(14), px(14), px(14), px(14)) })
            }) { js("north()") }, LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            addView(square(Ui.icon(this@MapLibreActivity, R.drawable.ic_layers)) { pickLook() }, LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            val t = Ui.text(this@MapLibreActivity, 15f, Ui.ON, 700).apply { text = "2D"; gravity = Gravity.CENTER }
            addView(square(t) { tilted = !tilted; t.text = if (tilted) "2D" else "3D"; js("tilt($tilted)") }, LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            addView(square(Ui.icon(this@MapLibreActivity, R.drawable.ic_my_location)) { me?.let { js("fly(${it.latitude},${it.longitude},16)") } ?: toast("Waiting for GPS") }, LinearLayout.LayoutParams(px(52), px(52)))
        }
        root.addView(fabs, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(14), px(28)) })
        setContentView(root)

        val r = SkiData.lastResort(this)
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldInterceptRequest(v: WebView?, req: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? =
                req?.url?.toString()?.let { Offline.intercept(this@MapLibreActivity, it) }
            override fun onPageFinished(v: WebView?, url: String?) {
                web.evaluateJavascript("init(${r?.lat ?: 41.8}, ${r?.lon ?: 23.45}, '${look()}', true)", null)
            }
        }
        web.loadUrl("file:///android_asset/map3d.html")
        startLocation()
    }

    inner class Bridge {
        @JavascriptInterface fun ready() = runOnUiThread { ready = true; loadPistes(); drawRoute(); drawFriends(); drawMeets(); showFriends(); me?.let { onLoc(it) }; checkSnow() }
        @JavascriptInterface fun tapPiste(id: Int) = runOnUiThread { tapPisteId(id) }
        @JavascriptInterface fun tapEmpty() = runOnUiThread { clearPick() }
        @JavascriptInterface fun tapFriend(uid: String) = runOnUiThread { friends.find { it.uid == uid }?.let { personCard(it) } }
        @JavascriptInterface fun tapMeet(code: String) = runOnUiThread { meets.find { it.code == code }?.let { meetCard(it) } }
        @JavascriptInterface fun bearing(deg: Double) = runOnUiThread { northArrow?.rotation = -deg.toFloat() }
    }

    // ---- looks: free imagery ----
    private val looks = listOf("topo" to ("Topo" to "Contours and terrain (OpenTopoMap)"), "streets" to ("Streets" to "OpenStreetMap"), "satellite" to ("Satellite" to "Photo (Esri World Imagery)"))
    private fun look() = prefs().getString("map3dl", "topo") ?: "topo"
    private fun pickLook() {
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16))
            addView(LinearLayout(this@MapLibreActivity).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(px(24), px(4), px(16), px(12))
                addView(Ui.text(this@MapLibreActivity, 16f, Ui.ON, 500).apply { text = "❄ Snow when it's snowing at the resort" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.switch(this@MapLibreActivity, snowOn()) { v -> prefs().edit().putBoolean("snow3d", v).apply(); applySnow() })
            })
            for ((id, t) in looks) addView(Ui.row(this@MapLibreActivity, t.first, t.second, selected = id == look()).apply {
                isClickable = true
                setOnClickListener { dlg.dismiss(); prefs().edit().putString("map3dl", id).apply(); js("setLook('$id')") }
            })
        }
        dlg = Ui.sheet(this, "3D map", android.widget.ScrollView(this).apply { addView(box) }, tall = true); dlg.show()
    }

    // ---- snow: Open-Meteo current snowfall at the resort ----
    private fun snowOn() = prefs().getBoolean("snow3d", true)
    @Volatile private var snowNow: Double? = null
    private fun checkSnow() {
        val r = SkiData.lastResort(this) ?: return
        io.execute {
            val v = try {
                val c = JSONObject(Http.get("https://api.open-meteo.com/v1/forecast?latitude=${r.lat}&longitude=${r.lon}&current=snowfall,weather_code")).getJSONObject("current")
                val code = c.optInt("weather_code", 0)
                maxOf(c.optDouble("snowfall", 0.0), if (code in 71..77 || code == 85 || code == 86) 0.1 else 0.0)
            } catch (e: Exception) { 0.0 }
            snowNow = v; runOnUiThread { applySnow() }
        }
    }
    private fun applySnow() {
        if (prefs().getBoolean("chobansko", false) && SkiData.lastResort(this)?.name?.lowercase()?.contains("bansko") == true) { js("setSnow(0);setMeteors(true)"); return }   // special weather (Geek area › Chobansko)
        js("setSnow(${if (snowOn()) snowNow ?: 0.0 else 0.0})")
    }

    // ---- pistes ----
    private fun colour(e: Element): String = if (e.isLift) "#19191e" else when (e.kind) {
        "novice" -> "#00a854"; "easy" -> "#145aff"; "intermediate" -> "#eb1e2d"; "advanced", "expert" -> "#0f0f12"; "freeride" -> "#ff8200"; else -> "#6e6e78"
    }
    private fun line(lat: DoubleArray, lon: DoubleArray) = JSONObject().put("type", "LineString").put("coordinates", JSONArray().apply { for (i in lat.indices) put(JSONArray().put(lon[i]).put(lat[i])) })
    private fun fc(feats: List<JSONObject>) = JSONObject().put("type", "FeatureCollection").put("features", JSONArray(feats)).toString()
    private fun loadPistes() {
        val r = SkiData.lastResort(this) ?: return
        io.execute {
            val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null } ?: return@execute
            val ski = fc(m.elements.map { e ->
                JSONObject().put("type", "Feature").put("geometry", line(e.lat, e.lon)).put("properties", JSONObject()
                    .put("lift", e.isLift).put("color", colour(e)).put("name", e.name.trim().takeUnless { it == "LIFT" || it == "RUN" } ?: "").put("id", e.id)
                    .put("st", MainActivity.liveById[e.id] ?: -1).put("sel", e.id in MainActivity.selectedIds))
            })
            val dots = fc(m.elements.mapNotNull { e ->
                val st = MainActivity.liveById[e.id] ?: return@mapNotNull null
                val k = e.lat.size / 2
                JSONObject().put("type", "Feature").put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(e.lon[k]).put(e.lat[k]))).put("properties", JSONObject().put("st", st))
            })
            runOnUiThread { skiMap = m; js("set('ski',$ski);set('dots',$dots)") }
        }
    }

    // ---- route (from the 2D map) ----
    private fun drawRoute() {
        fun f(p: List<Pair<Double, Double>>, a: Boolean) = if (p.size < 2) null else
            JSONObject().put("type", "Feature").put("geometry", line(DoubleArray(p.size) { p[it].first }, DoubleArray(p.size) { p[it].second })).put("properties", JSONObject().put("a", a))
        js("set('route',${fc(listOfNotNull(f(MainActivity.route3d, false), f(MainActivity.approach3d, true)))})")
    }
    private lateinit var routeCard: LinearLayout
    private lateinit var routeTitle: TextView
    private lateinit var routeText: TextView
    private fun updateRouteCard() {
        val rl = MainActivity.inst?.get()?.routeLines()
        if (rl == null) { routeCard.visibility = View.GONE; return }
        routeTitle.text = rl.first
        routeText.text = rl.second.mapIndexed { i, x -> "${i + 1}. $x" }.joinToString("\n")
        routeCard.visibility = View.VISIBLE
    }
    private fun routeTo(lat: Double, lon: Double, name: String) {
        MainActivity.inst?.get()?.let { it.routeToSpot(lat, lon, name); drawRoute(); updateRouteCard(); return }
        startActivity(Intent(this, MainActivity::class.java).putExtra("routeLat", lat).putExtra("routeLon", lon).putExtra("routeName", name).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }
    private fun search() {
        val main = MainActivity.inst?.get() ?: run { toast("Open the resort on the 2D map first"); return }
        main.searchAll(this) { lat, lon, name ->
            js("fly($lat,$lon,15.5)")
            Ui.ask(this, name, listOfNotNull(distTo(lat, lon)).joinToString(" "), "Route here", cancel = "Close") { routeTo(lat, lon, name); true }
        }
    }
    private fun tapPisteId(id: Int) {
        val m = skiMap ?: return
        val e = m.elements.getOrNull(id) ?: return
        val st = when (MainActivity.liveById[e.id]) { 1 -> "Open"; 0 -> "Closed"; else -> null }
        val kind = if (e.isLift) e.kind.replace('_', ' ').ifBlank { "lift" } else e.kind.ifBlank { "run" }
        val name = e.name.takeUnless { it.isBlank() || it == "LIFT" || it == "RUN" } ?: if (e.isLift) "Lift" else "Run"
        // yellow glow on the whole run / lift (all parts with the same name), like the 2D map; Close clears it
        MainActivity.selectedIds = (if (name == e.name) m.elements.filter { it.name == e.name && it.kind == e.kind && it.isLift == e.isLift } else listOf(e)).map { it.id }.toSet()
        loadPistes()
        // small card (no popup): the map keeps moving, rotating and zooming; ✕ or a tap on empty map clears
        pickTitle.text = name
        pickText.text = listOfNotNull(kind.replaceFirstChar { it.uppercase() }, "%.1f km".format(e.length / 1000), st).joinToString(" · ")
        val base = pickText.text.toString()
        MainActivity.inst?.get()?.topBottom(m, e) { h -> if (h != null && pickTitle.text == name) pickText.text = "$base\n▲ ${h.first} m · ▼ ${h.second} m · ↕ ${h.first - h.second} m" }
        pickRoute = {
            clearPick()
            val main = MainActivity.inst?.get()
            if (main != null && main.routeToElement(m, e.id)) { drawRoute(); updateRouteCard() } else { val k = e.lat.size / 2; routeTo(e.lat[k], e.lon[k], name) }
        }
        pick.visibility = View.VISIBLE
    }
    private lateinit var pick: LinearLayout
    private lateinit var pickTitle: android.widget.TextView
    private lateinit var pickText: android.widget.TextView
    private var pickRoute: () -> Unit = {}
    private fun clearPick() {
        if (!::pick.isInitialized || pick.visibility != View.VISIBLE) return
        pick.visibility = View.GONE
        if (MainActivity.selectedIds.isNotEmpty()) { MainActivity.selectedIds = emptySet(); loadPistes() }
    }
    private fun pickCard(): View {
        pickTitle = Ui.text(this, 15f, Ui.ON, 600).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        pickText = Ui.text(this, 13f, Ui.MUTED).apply { maxLines = 2 }
        pick = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; background = Ui.shape(this@MapLibreActivity, Ui.SURFACE_HI, 20); elevation = px(6).toFloat()
            setPadding(px(14), px(8), px(8), px(8)); isClickable = true
            addView(LinearLayout(this@MapLibreActivity).apply {
                orientation = LinearLayout.VERTICAL; addView(pickTitle); addView(pickText)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(FrameLayout(this@MapLibreActivity).apply {
                background = Ui.pressable(this@MapLibreActivity, Ui.SURFACE_TOP, 18); isClickable = true
                setOnClickListener { pickRoute() }
                addView(Ui.icon(this@MapLibreActivity, R.drawable.ic_navigation, Ui.PRIMARY), FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER))
            }, LinearLayout.LayoutParams(px(36), px(36)).apply { marginEnd = px(6) })
            addView(FrameLayout(this@MapLibreActivity).apply {
                background = Ui.pressable(this@MapLibreActivity, Ui.SURFACE_TOP, 18); isClickable = true
                setOnClickListener { clearPick() }
                addView(Ui.icon(this@MapLibreActivity, R.drawable.ic_close, Ui.DANGER), FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER))
            }, LinearLayout.LayoutParams(px(36), px(36)))
        }
        return pick
    }

    // ---- you ----
    private val locListener = LocationListener { onLoc(it) }
    private fun onLoc(l: Location) { me = l; js("setMe(${l.latitude},${l.longitude})") }
    private fun startLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            (lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { me = it }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 3f, locListener)
        } catch (_: SecurityException) {} catch (_: Exception) {}
    }
    private fun distTo(lat: Double, lon: Double): String? = me?.let { p ->
        val m = distanceM(p.latitude, p.longitude, lat, lon)
        if (m >= 1000) "%.1f km".format(m / 1000) else "${(m / 10).toInt() * 10} m"
    }

    // ---- friends and meeting points ----
    private fun showFriends() {
        friendsRegs.forEach { it.remove() }
        if (Chat.visibleCodes(this).isEmpty() && !Chat.testFriendOn(this)) return
        Chat.signIn(this) { uid ->
            if (uid == null && !Chat.testFriendOn(this)) return@signIn
            friendsRegs = Chat.listenFriends(this) { all -> friends = Chat.onMap(this, all) { it.uid }; drawFriends() } +
                Chat.listenMeets(this) { list -> meets = list; drawMeets() }
        }
    }
    private fun photo(b: Bitmap?): String? = b?.let {
        val s = Bitmap.createScaledBitmap(it, 72, 72, true); val o = java.io.ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.JPEG, 80, o); "data:image/jpeg;base64," + android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP)
    }
    private fun drawFriends() {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        for (f in friends) {
            if (now - f.ts > 6 * 3600_000L) continue
            val m = (now - f.ts) / 60000
            val ago = when { m < 2 -> "just now"; m < 60 -> "$m min ago"; else -> "${m / 60} h ${m % 60} min ago" }
            val ph = Avatars.cached(f.uid)
            if (ph == null) Avatars.get(this, f.uid) { b -> if (b != null) runOnUiThread { drawFriends() } }
            arr.put(JSONObject().put("uid", f.uid).put("name", f.name).put("lat", f.lat).put("lon", f.lon)
                .put("st", f.st.ifBlank { f.on.takeIf { it.isNotBlank() }?.let { "On $it" } ?: "" })
                .put("ago", listOfNotNull(distTo(f.lat, f.lon), ago).joinToString(" · ")).put("stale", now - f.ts > 10 * 60_000L)
                .put("photo", photo(ph) ?: JSONObject.NULL))
        }
        js("setFriends($arr)")
    }
    private fun drawMeets() {
        val arr = JSONArray()
        for (m in meets) arr.put(JSONObject().put("code", m.code).put("lat", m.lat).put("lon", m.lon).put("label", m.group + if (m.note.isNotBlank()) " · " + m.note else ""))
        js("setMeets($arr)")
    }
    private fun personCard(f: Chat.Friend) {
        js("fly(${f.lat},${f.lon},16)")
        val m = (System.currentTimeMillis() - f.ts) / 60000
        val ago = when { m < 2 -> "just now"; m < 60 -> "$m min ago"; else -> "${m / 60} h ${m % 60} min ago" }
        val info = listOf(f.st, f.on.takeIf { it.isNotBlank() }?.let { "On $it" } ?: "", listOfNotNull(distTo(f.lat, f.lon), ago).joinToString(" · "))
        Ui.ask(this, f.name, info.filter { it.isNotBlank() }.joinToString("\n"), "Message", cancel = "Close",
            neutral = "Route", onNeutral = { routeTo(f.lat, f.lon, f.name) }) {
            Chat.openDm(this, f.uid, f.name) { c, err -> if (c == null) toast("Couldn't open the chat: $err") else startActivity(Intent(this, ChatActivity::class.java).putExtra("group", c)) }; true
        }
    }
    private fun meetCard(m: Chat.Meet) {
        Ui.ask(this, "📍 " + m.group, listOf(m.note, distTo(m.lat, m.lon) ?: "").filter { it.isNotBlank() }.joinToString("\n"), "Route", cancel = "Close") { routeTo(m.lat, m.lon, "📍 " + m.group); true }
    }

    override fun onResume() {
        super.onResume()
        MainActivity.routeListener = { drawRoute(); updateRouteCard() }
        drawRoute(); updateRouteCard(); ticker.removeCallbacks(redraw); ticker.postDelayed(redraw, 30_000L)
    }
    override fun onPause() { MainActivity.routeListener = null; ticker.removeCallbacks(redraw); super.onPause() }
    override fun onDestroy() {
        friendsRegs.forEach { it.remove() }
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        io.shutdownNow(); web.destroy(); super.onDestroy()
    }
}
