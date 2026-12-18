package app.snowslopedev

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import com.google.firebase.firestore.ListenerRegistration
import com.mapbox.common.MapboxOptions
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.MapView
import com.mapbox.maps.RenderedQueryGeometry
import com.mapbox.maps.RenderedQueryOptions
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.precipitations.generated.setSnow
import com.mapbox.maps.extension.style.precipitations.generated.removeSnow
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.layers.properties.generated.IconAnchor
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.layers.properties.generated.SymbolPlacement
import com.mapbox.maps.extension.style.layers.properties.generated.TextPitchAlignment
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.generated.rasterDemSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.extension.style.terrain.generated.terrain
import com.mapbox.maps.extension.style.terrain.generated.setTerrain
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.plugin.animation.flyTo
import com.mapbox.maps.plugin.gestures.addOnMapClickListener
import com.mapbox.maps.plugin.locationcomponent.createDefault2DPuck
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.compass.compass
import java.util.concurrent.Executors

/**
 * The Mapbox map: Outdoors style with 3D terrain, pistes and lifts, you (blue dot with accuracy ring and heading),
 * friends with photo, name and status bubble. Mapbox token is built in (CI variable MAPBOX_TOKEN).
 */
class Map3DActivity : androidx.activity.ComponentActivity() {
    private lateinit var mapView: MapView
    private val io = Executors.newSingleThreadExecutor()
    private var friendsRegs: List<ListenerRegistration> = emptyList()
    private var friends: List<Chat.Friend> = emptyList()
    private var meets: List<Chat.Meet> = emptyList()
    private var me: Point? = null
    private var arrows: FriendArrows? = null
    private var strip: LinearLayout? = null
    private var stripAt = 0L
    private fun renderStrip(force: Boolean = false) {
        val st = strip ?: return; val p = me ?: return
        val now = System.currentTimeMillis(); if (!force && now - stripAt < 300) return; stripAt = now
        val w = mapView.width; val h = mapView.height
        val near = Chat.nearest(friends, p.latitude(), p.longitude()).filter { n ->
            val sc = mapView.mapboxMap.pixelForCoordinate(Point.fromLngLat(n.f.lon, n.f.lat))
            !(sc.x in 0.0..w.toDouble() && sc.y in 0.0..h.toDouble())
        }.take(3)
        val cam = mapView.mapboxMap.cameraState.bearing.toFloat()
        st.removeAllViews()
        for (n in near) st.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 20); setPadding(px(8), px(5), px(14), px(5)); elevation = px(4).toFloat()
            addView(android.widget.TextView(this@Map3DActivity).apply { text = "➤"; textSize = 20f; setTextColor(Color.rgb(255, 60, 240)); gravity = Gravity.CENTER; rotation = n.bearing - cam - 90f },
                LinearLayout.LayoutParams(px(30), px(30)))
            addView(Ui.avatar(this@Map3DActivity, n.f.name, 26, n.f.uid), LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(8) })
            val d = if (n.distM >= 1000) "%.1f km".format(n.distM / 1000) else "${(n.distM / 10).toInt() * 10} m"
            addView(Ui.text(this@Map3DActivity, 13f, Ui.ON, 600).apply { text = "${n.f.name}  $d" + if (n.ageMin >= 2) "  · ${n.ageMin} min" else "" })
            isClickable = true; setOnClickListener { personCard(n.f) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(6) })
    }
    private var northArrow: android.widget.ImageView? = null
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val redraw = object : Runnable { override fun run() { drawFriends(); drawRoute(); ticker.postDelayed(this, 30_000L) } }
    /** Route from the 2D map (slopes + approach), blue with a white casing. */
    private fun drawRoute() {
        val st = styleReady ?: return
        fun line(p: List<Pair<Double, Double>>, a: Boolean) = if (p.size < 2) null else
            Feature.fromGeometry(LineString.fromLngLats(p.map { Point.fromLngLat(it.second, it.first) })).apply { addBooleanProperty("a", a) }
        st.getSourceAs<GeoJsonSource>("route")?.featureCollection(FeatureCollection.fromFeatures(listOfNotNull(line(MainActivity.route3d, false), line(MainActivity.approach3d, true))))
    }   // ages and distances stay current
    private fun distTo(lat: Double, lon: Double): String? = me?.let { p ->
        val m = distanceM(p.latitude(), p.longitude(), lat, lon)
        if (m >= 1000) "%.1f km".format(m / 1000) else "${(m / 10).toInt() * 10} m"
    }
    private fun dirTo(lat: Double, lon: Double): String? = me?.let { p ->
        val y = Math.sin(Math.toRadians(lon - p.longitude())) * Math.cos(Math.toRadians(lat))
        val x = Math.cos(Math.toRadians(p.latitude())) * Math.sin(Math.toRadians(lat)) - Math.sin(Math.toRadians(p.latitude())) * Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(lon - p.longitude()))
        val b = (Math.toDegrees(Math.atan2(y, x)) + 360) % 360
        arrayOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[((b + 22.5) / 45).toInt() % 8]
    }
    private var styleReady: Style? = null
    private var tilted = true
    private fun px(v: Int) = Ui.dp(this, v)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        val token = MapStyles.token(this)
        if (token == null) { toast("This build has no Mapbox token"); finish(); return }
        MapboxOptions.accessToken = token
        Ui.edgeToEdge(this)
        mapView = MapView(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        root.addView(mapView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // top: back + title; right: 2D/3D, my location
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.shape(this@Map3DActivity, Ui.SURFACE_HI, 28); elevation = px(6).toFloat()
            setPadding(px(4), px(4), px(16), px(4))
            addView(Ui.iconButton(this@Map3DActivity, R.drawable.ic_back) { finish() })
            addView(Ui.text(this@Map3DActivity, 17f, Ui.ON, 600).apply { text = SkiData.lastResort(this@Map3DActivity)?.name ?: "3D map" })
            addView(Ui.iconButton(this@Map3DActivity, R.drawable.ic_search) { search() }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(8) })
        }
        // route card under the bar: how to get there, step by step (tap = all steps, ✕ = clear)
        routeTitle = Ui.text(this, 15f, Ui.ON, 600)
        routeText = Ui.text(this, 14f, Ui.ON).apply { maxLines = 5; ellipsize = android.text.TextUtils.TruncateAt.END }
        routeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; background = Ui.shape(this@Map3DActivity, Ui.SURFACE_HI, 20); elevation = px(6).toFloat()
            setPadding(px(14), px(10), px(8), px(10)); isClickable = true
            setOnClickListener { routeText.maxLines = if (routeText.maxLines == 5) 40 else 5 }
            addView(LinearLayout(this@Map3DActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(routeTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.text(this@Map3DActivity, 18f, Ui.MUTED).apply { text = "✕"; gravity = Gravity.CENTER; setOnClickListener { MainActivity.inst?.get()?.clearRoute(); drawRoute(); updateRouteCard() } }, LinearLayout.LayoutParams(px(36), px(28)))
            })
            addView(routeText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4) })
        }
        root.addView(FrameLayout(this).apply {
            Ui.insets(this, top = true, bottom = false)
            addView(LinearLayout(this@Map3DActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(routeCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8); marginEnd = px(72) })
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(12), px(8), px(12), 0) })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        fun fab(t: String, f: () -> Unit) = Ui.text(this, 15f, Ui.ON, 700).apply {
            text = t; gravity = Gravity.CENTER; background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat()
            isClickable = true; setOnClickListener { f() }
        }
        // north arrow like the 2D map's (Mapbox's own compass sat under the status bar): turns with the map, tap = north up
        northArrow = Ui.icon(this, R.drawable.ic_route, Color.rgb(255, 92, 92))
        val fabs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            Ui.insets(this, top = false, bottom = true)
            addView(FrameLayout(this@Map3DActivity).apply {
                background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat(); isClickable = true
                contentDescription = "North up"
                setOnClickListener { mapView.mapboxMap.flyTo(CameraOptions.Builder().bearing(0.0).build(), MapAnimationOptions.mapAnimationOptions { duration(500) }) }
                addView(northArrow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(px(14), px(14), px(14), px(14)) })
            }, LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            addView(Ui.icon(this@Map3DActivity, R.drawable.ic_layers).apply {
                background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat(); isClickable = true
                contentDescription = "Map colours"; setOnClickListener { pickLook() }
            }, LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            addView(fab("2D") {}.also { b -> b.setOnClickListener { tilted = !tilted; (b as android.widget.TextView).text = if (tilted) "2D" else "3D"
                mapView.mapboxMap.flyTo(CameraOptions.Builder().pitch(if (tilted) 62.0 else 0.0).build(), MapAnimationOptions.mapAnimationOptions { duration(700) }) } },
                LinearLayout.LayoutParams(px(52), px(52)).apply { bottomMargin = px(10) })
            addView(Ui.icon(this@Map3DActivity, R.drawable.ic_my_location).apply {
                background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat(); isClickable = true
                setOnClickListener { centreOnMe() }
            }, LinearLayout.LayoutParams(px(52), px(52)))
        }
        root.addView(fabs, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(14), px(28)) })
        // buddies off screen, bottom left: arrow, photo, name and distance (like the 2D map)
        strip = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; Ui.insets(this, top = false, bottom = true) }
        root.addView(strip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply { setMargins(px(12), 0, 0, px(28)) })
        setContentView(root)

        // start over the resort, tilted
        val r = SkiData.lastResort(this)
        mapView.mapboxMap.setCamera(CameraOptions.Builder().center(Point.fromLngLat(r?.lon ?: 23.45, r?.lat ?: 41.8))
            .zoom(13.2).pitch(62.0).bearing(-15.0).build())

        loadMapStyle(currentLook())
        // you: blue dot, accuracy ring, heading
        mapView.location.updateSettings {
            enabled = true; locationPuck = createDefault2DPuck(withBearing = true); puckBearingEnabled = true; showAccuracyRing = true
        }
        // edge arrows for buddies off screen, like on the 2D map
        arrows = FriendArrows(this, { lat, lon, p ->
            val sc = mapView.mapboxMap.pixelForCoordinate(Point.fromLngLat(lon, lat))
            if (sc.x.isNaN() || sc.y.isNaN() || (sc.x < 0 && sc.y < 0) || (sc.x == -1.0 && sc.y == -1.0)) {
                // beyond the horizon of the tilted map: put them far off screen in their direction from the map centre
                val c = mapView.mapboxMap.cameraState.center
                val y = Math.sin(Math.toRadians(lon - c.longitude())) * Math.cos(Math.toRadians(lat))
                val x = Math.cos(Math.toRadians(c.latitude())) * Math.sin(Math.toRadians(lat)) - Math.sin(Math.toRadians(c.latitude())) * Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(lon - c.longitude()))
                val a = Math.atan2(y, x) - Math.toRadians(mapView.mapboxMap.cameraState.bearing)
                p.x = (mapView.width / 2 + Math.sin(a) * 100_000).toInt(); p.y = (mapView.height / 2 - Math.cos(a) * 100_000).toInt()
            } else { p.x = sc.x.toInt(); p.y = sc.y.toInt() }
        }, { val c = mapView.mapboxMap.cameraState.center; org.osmdroid.util.GeoPoint(c.latitude(), c.longitude()) }) { f -> personCard(f) }
            .apply { insetTop = 90 * resources.displayMetrics.density; insetBottom = 24 * resources.displayMetrics.density }
        (mapView.parent as? android.view.ViewGroup)?.addView(arrows, (mapView.parent as android.view.ViewGroup).indexOfChild(mapView) + 1,
            android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        mapView.compass.updateSettings { enabled = false }
        mapView.mapboxMap.subscribeCameraChanged { arrows?.invalidate(); northArrow?.rotation = -mapView.mapboxMap.cameraState.bearing.toFloat(); renderStrip() }
        mapView.location.addOnIndicatorPositionChangedListener { p -> val first = me == null; me = p; if (first) drawFriends(); renderStrip() }
        mapView.mapboxMap.addOnMapClickListener { p ->
            val sc = mapView.mapboxMap.pixelForCoordinate(p)
            mapView.mapboxMap.queryRenderedFeatures(RenderedQueryGeometry(ScreenCoordinate(sc.x, sc.y)), RenderedQueryOptions(listOf("friends", "meets"), null)) { res ->
                val ft = res.value?.firstOrNull()?.queriedFeature?.feature ?: run { runOnUiThread { tapPiste(sc) }; return@queryRenderedFeatures }
                ft.getStringProperty("meet")?.let { c -> meets.find { it.code == c }?.let { m -> runOnUiThread { meetCard(m) } }; return@queryRenderedFeatures }
                val uid = ft.getStringProperty("uid") ?: return@queryRenderedFeatures
                friends.find { it.uid == uid }?.let { runOnUiThread { personCard(it) } }
            }
            false
        }
    }

    private fun centreOnMe() {
        val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val l = try { lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER) } catch (e: SecurityException) { null }
        if (l == null) { toast("Waiting for GPS"); return }
        mapView.mapboxMap.flyTo(CameraOptions.Builder().center(Point.fromLngLat(l.longitude, l.latitude)).zoom(16.0).build(), MapAnimationOptions.mapAnimationOptions { duration(900) })
    }

    // ---- map looks: Mapbox Standard with its light presets, plus classic styles ----
    data class Look(val id: String, val title: String, val sub: String, val uri: String, val light: String? = null, val theme: String? = null)
    private val looks = listOf(
        Look("day", "Day", "Mapbox Standard, bright daylight", "mapbox://styles/mapbox/standard", "day"),
        Look("dawn", "Dawn", "Soft pink morning light", "mapbox://styles/mapbox/standard", "dawn"),
        Look("dusk", "Dusk", "Warm evening light", "mapbox://styles/mapbox/standard", "dusk"),
        Look("night", "Night", "Dark with lit roads and towns", "mapbox://styles/mapbox/standard", "night"),
        Look("faded", "Faded", "Calm, washed-out colours", "mapbox://styles/mapbox/standard", "day", "faded"),
        Look("mono", "Monochrome", "Grey map, only pistes in colour", "mapbox://styles/mapbox/standard", "day", "monochrome"),
        Look("outdoors", "Outdoors", "Contours and terrain shading", "mapbox://styles/mapbox/outdoors-v12"),
        Look("satellite", "Satellite", "Photo with labels", "mapbox://styles/mapbox/satellite-streets-v12"),
        Look("light", "Winter white", "Minimal light", "mapbox://styles/mapbox/light-v11"),
        Look("dark", "Dark", "Minimal dark", "mapbox://styles/mapbox/dark-v11"),
    )
    private fun currentLook(): Look {
        val id = getSharedPreferences("ui", 0).getString("map3d", null)
        val l = looks.find { it.id == id } ?: looks.find { "mapbox://styles/" + MapStyles.current(this).style3d == it.uri && it.light == null } ?: looks[0]
        return if (!Ui.day && l.light != null && l.theme == null) looks.first { it.id == "night" } else l   // night mode: Standard at night
    }
    private fun pickLook() {
        val cur = currentLook()
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16))
            // falling snow on the map (Mapbox style "snow", experimental)
            addView(LinearLayout(this@Map3DActivity).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(px(24), px(4), px(16), px(12))
                addView(Ui.text(this@Map3DActivity, 16f, Ui.ON, 500).apply { text = "❄ Snow when it's snowing at the resort" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.switch(this@Map3DActivity, snowOn()) { v -> getSharedPreferences("ui", 0).edit().putBoolean("snow3d", v).apply(); styleReady?.let { applySnow(it) } })
            })
            for (l in looks) addView(Ui.row(this@Map3DActivity, l.title, l.sub, selected = l.id == cur.id).apply {
                isClickable = true
                setOnClickListener { dlg.dismiss(); getSharedPreferences("ui", 0).edit().putString("map3d", l.id).apply(); loadMapStyle(l) }
            })
        }
        dlg = Ui.sheet(this, "3D map colours", android.widget.ScrollView(this).apply { addView(box) }, tall = true); dlg.show()
    }
    private fun snowOn() = getSharedPreferences("ui", 0).getBoolean("snow3d", true)
    /** Falling snow only when it is snowing at the resort now (Open-Meteo current weather); heavier snow = denser flakes. */
    @Volatile private var snowNow: Double? = null   // cm/h now; null = not checked yet
    @OptIn(com.mapbox.maps.MapboxExperimental::class)
    private fun applySnow(style: Style) {
        val cm = snowNow
        if (cm == null && snowOn()) {
            val r = SkiData.lastResort(this)
            if (r != null) io.execute {
                val v = try {
                    val c = org.json.JSONObject(Http.get("https://api.open-meteo.com/v1/forecast?latitude=${r.lat}&longitude=${r.lon}&current=snowfall,weather_code")).getJSONObject("current")
                    val code = c.optInt("weather_code", 0)
                    maxOf(c.optDouble("snowfall", 0.0), if (code in 71..77 || code == 85 || code == 86) 0.1 else 0.0)
                } catch (e: Exception) { 0.0 }
                snowNow = v
                runOnUiThread { styleReady?.let { applySnow(it) } }
            }
        }
        try {
            val k = cm ?: 0.0
            if (snowOn() && k > 0) style.setSnow(com.mapbox.maps.extension.style.precipitations.generated.Snow()
                .density((0.35 + k * 0.4).coerceAtMost(0.9)).intensity((0.5 + k * 0.5).coerceAtMost(1.0)).opacity(0.9).vignette(0.3))
            else style.removeSnow()
        } catch (_: Throwable) {}
    }
    private fun loadMapStyle(look: Look) {
        mapView.mapboxMap.loadStyle(look.uri) { style ->
            try {
                look.light?.let { style.setStyleImportConfigProperty("basemap", "lightPreset", com.mapbox.bindgen.Value.valueOf(it)) }
                look.theme?.let { style.setStyleImportConfigProperty("basemap", "theme", com.mapbox.bindgen.Value.valueOf(it)) }
            } catch (_: Exception) {}

            styleReady = style
            applySnow(style)
            // 3D terrain
            style.addSource(rasterDemSource("dem") { url("mapbox://mapbox.mapbox-terrain-dem-v1"); tileSize(514) })
            style.setTerrain(terrain("dem") { exaggeration(1.4) })
            // pistes + lifts
            style.addSource(geoJsonSource("ski") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            // the run / lift picked on the 2D map: yellow glow underneath
            style.addLayer(lineLayer("sel", "ski") {
                filter(Expression.eq(Expression.get("sel"), Expression.literal(true)))
                lineColor(Color.rgb(255, 214, 0)); lineWidth(11.0); lineOpacity(0.6); lineBlur(1.5); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            style.addLayer(lineLayer("lifts", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(true)))
                lineColor(Color.rgb(25, 25, 30)); lineWidth(2.2); lineDasharray(listOf(2.0, 1.0)); lineOpacity(closedFade())
            })
            style.addLayer(lineLayer("runs-case", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(false)))
                lineColor(Color.WHITE); lineWidth(6.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            style.addLayer(lineLayer("runs", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(false)))
                lineColor(Expression.get("color")); lineWidth(3.6); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND); lineOpacity(closedFade())
            })
            // your route (from the 2D map)
            style.addSource(geoJsonSource("route") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            style.addLayer(lineLayer("route-glow", "route") { lineColor(Color.rgb(147, 51, 234)); lineOpacity(0.35); lineWidth(18.0); lineBlur(4.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND) })
            style.addLayer(lineLayer("route-case", "route") { lineColor(Color.WHITE); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND) })
            style.addLayer(lineLayer("route", "route") {
                lineColor(Color.rgb(147, 51, 234)); lineWidth(5.5); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            drawRoute()
            // open / closed dots (green / red) in the middle of each run and lift, like the 2D map
            style.addSource(geoJsonSource("status") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            style.addLayer(com.mapbox.maps.extension.style.layers.generated.circleLayer("status", "status") {
                circleColor(Expression.match(Expression.get("st"), Expression.literal(1L), Expression.color(Color.rgb(46, 204, 113)), Expression.color(Color.rgb(239, 68, 68))))
                circleRadius(5.0); circleStrokeColor(Color.WHITE); circleStrokeWidth(1.5); circlePitchAlignment(com.mapbox.maps.extension.style.layers.properties.generated.CirclePitchAlignment.VIEWPORT)
            })
            // names along runs and lifts (placed by Mapbox so they don't overlap; runs in their colour, lifts dark)
            style.addLayer(symbolLayer("ski-names", "ski") {
                filter(Expression.neq(Expression.get("name"), Expression.literal("")))
                minZoom(12.5)
                symbolPlacement(SymbolPlacement.LINE); symbolSpacing(260.0)
                textField(Expression.get("name")); textFont(listOf("DIN Pro Medium", "Arial Unicode MS Regular"))
                textSize(Expression.interpolate { linear(); zoom(); stop { literal(13.0); literal(11.0) }; stop { literal(17.0); literal(14.0) } })
                textColor(Expression.get("color")); textHaloColor(Color.WHITE); textHaloWidth(1.8); textHaloBlur(0.3)
                textMaxAngle(35.0); textLetterSpacing(0.02); textPitchAlignment(TextPitchAlignment.VIEWPORT)
            })
            // friends: one prerendered pin image each (bubble + photo + name)
            style.addSource(geoJsonSource("friends") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            style.addLayer(symbolLayer("friends", "friends") {
                iconImage(Expression.get("icon")); iconAllowOverlap(true); iconIgnorePlacement(true); iconAnchor(IconAnchor.CENTER)
            })
            // group meeting points
            style.addSource(geoJsonSource("meets") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            style.addLayer(symbolLayer("meets", "meets") {
                iconImage(Expression.get("icon")); iconAllowOverlap(true); iconIgnorePlacement(true); iconAnchor(IconAnchor.BOTTOM)
            })
            loadPistes()
            showFriends()
                }
    }

    private fun colour(e: Element): String = if (e.isLift) "#19191e" else when (e.kind) {
        "novice" -> "#00a854"; "easy" -> "#145aff"; "intermediate" -> "#eb1e2d"; "advanced", "expert" -> "#0f0f12"; "freeride" -> "#ff8200"; else -> "#6e6e78"
    }

    /** Closed runs and lifts (st 0) faded, open and unknown at full strength. */
    private fun closedFade() = Expression.match(Expression.get("st"), Expression.literal(0L), Expression.literal(0.35), Expression.literal(1.0))
    private fun loadPistes() {
        val r = SkiData.lastResort(this) ?: return
        io.execute {
            val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null } ?: return@execute
            val fc = FeatureCollection.fromFeatures(m.elements.map { e ->
                Feature.fromGeometry(LineString.fromLngLats(e.lat.indices.map { Point.fromLngLat(e.lon[it], e.lat[it]) })).apply {
                    addBooleanProperty("lift", e.isLift); addStringProperty("color", colour(e)); addStringProperty("name", e.name.trim()); addNumberProperty("id", e.id)
                    addNumberProperty("st", MainActivity.liveById[e.id] ?: -1)
                    addBooleanProperty("sel", e.id in MainActivity.selectedIds)
                }
            })
            val dots = FeatureCollection.fromFeatures(m.elements.mapNotNull { e ->
                val st = MainActivity.liveById[e.id] ?: return@mapNotNull null
                val k = e.lat.size / 2
                Feature.fromGeometry(Point.fromLngLat(e.lon[k], e.lat[k])).apply { addNumberProperty("st", st) }
            })
            runOnUiThread { skiMap = m; styleReady?.getSourceAs<GeoJsonSource>("ski")?.featureCollection(fc); styleReady?.getSourceAs<GeoJsonSource>("status")?.featureCollection(dots) }
        }
    }

    private fun showFriends() {
        friendsRegs.forEach { it.remove() }
        if (Chat.visibleCodes(this).isEmpty() && !Chat.testFriendOn(this)) return
        Chat.signIn(this) { uid ->
            if (uid == null && !Chat.testFriendOn(this)) return@signIn
            friendsRegs = Chat.listenFriends(this) { all -> val list = Chat.onMap(this, all) { it.uid }
                friends = list; drawFriends(); arrows?.friends = list; renderStrip(true) } +
                Chat.listenMeets(this) { list -> meets = list; drawMeets() }
        }
    }

    /** Pin bitmap with the dot exactly in the middle, so it sits on the friend's position. */
    private fun centred(b: Bitmap, cy: Float): Bitmap {
        val half = maxOf(cy, b.height - cy); val out = Bitmap.createBitmap(b.width, (half * 2).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, half - cy, null); return out
    }

    private fun drawFriends() {
        val style = styleReady ?: return
        val now = System.currentTimeMillis(); val d = resources.displayMetrics.density
        val feats = ArrayList<Feature>()
        for (f in friends) {
            if (now - f.ts > 6 * 3600_000L) continue
            val m = (now - f.ts) / 60000
            val ago = when { m < 2 -> "just now"; m < 60 -> "$m min ago"; else -> "${m / 60} h ${m % 60} min ago" }
            val line = listOfNotNull(Chat.speedTag(f).ifBlank { null }, distTo(f.lat, f.lon), ago).joinToString(" · ")
            val bubble = f.st.ifBlank { f.on.takeIf { it.isNotBlank() }?.let { "On $it" } ?: "" }
            fun put(photo: Bitmap?) {
                val (b, _, ay) = MapPins.friend(f.name, bubble, photo, d, ago = line, stale = now - f.ts > 10 * 60_000L)
                style.addImage("pin_" + f.uid, centred(b, ay * b.height))
            }
            val ph = Avatars.cached(f.uid); put(ph)
            if (ph == null) Avatars.get(this, f.uid) { b -> if (b != null) put(b) }
            feats += Feature.fromGeometry(Point.fromLngLat(f.lon, f.lat)).apply { addStringProperty("icon", "pin_" + f.uid); addStringProperty("uid", f.uid) }
        }
        style.getSourceAs<GeoJsonSource>("friends")?.featureCollection(FeatureCollection.fromFeatures(feats))
    }

    private fun drawMeets() {
        val style = styleReady ?: return
        val d = resources.displayMetrics.density
        val feats = meets.map { m ->
            style.addImage("meet_" + m.code, meetBitmap("📍 " + m.group + (if (m.note.isNotBlank()) " · " + m.note else ""), d))
            Feature.fromGeometry(Point.fromLngLat(m.lon, m.lat)).apply { addStringProperty("icon", "meet_" + m.code); addStringProperty("meet", m.code) }
        }
        style.getSourceAs<GeoJsonSource>("meets")?.featureCollection(FeatureCollection.fromFeatures(feats))
    }
    private fun meetBitmap(label: String, d: Float): Bitmap {
        val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * d; color = Color.WHITE; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val t = label.take(32); val w = (tp.measureText(t) + 24 * d).toInt().coerceAtLeast((40 * d).toInt()); val h = (46 * d).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(239, 68, 68) }
        c.drawRoundRect(android.graphics.RectF(0f, 0f, w.toFloat(), 30 * d), 15 * d, 15 * d, p)
        c.drawPath(android.graphics.Path().apply { moveTo(w / 2f - 8 * d, 29 * d); lineTo(w / 2f + 8 * d, 29 * d); lineTo(w / 2f, h.toFloat()); close() }, p)
        c.drawText(t, 12 * d, 20 * d, tp); return b
    }
    private fun meetCard(m: Chat.Meet) {
        val where = listOfNotNull(distTo(m.lat, m.lon), dirTo(m.lat, m.lon)).joinToString(" ")
        Ui.ask(this, "📍 " + m.group, listOf(m.note, where).filter { it.isNotBlank() }.joinToString("\n"), "Route", cancel = "Close") { routeTo(m.lat, m.lon, "📍 " + m.group); true }
    }
    /** Runs and lifts shown here (for taps). */
    private var skiMap: ResortMap? = null
    /** Tap on a run or lift: what it is, and Route here. */
    private fun tapPiste(sc: ScreenCoordinate) {
        val r = 22.0
        mapView.mapboxMap.queryRenderedFeatures(RenderedQueryGeometry(com.mapbox.maps.ScreenBox(ScreenCoordinate(sc.x - r, sc.y - r), ScreenCoordinate(sc.x + r, sc.y + r))),
            RenderedQueryOptions(listOf("lifts", "runs"), null)) { res ->
            val hits = res.value.orEmpty().mapNotNull { it.queriedFeature.feature.getNumberProperty("id")?.toInt() }
            val m = skiMap ?: return@queryRenderedFeatures
            // lifts win (they are thin and sit on top of runs)
            val e = hits.mapNotNull { m.elements.getOrNull(it) }.sortedBy { !it.isLift }.firstOrNull() ?: return@queryRenderedFeatures
            runOnUiThread {
                val st = when (MainActivity.liveById[e.id]) { 1 -> "Open"; 0 -> "Closed"; else -> null }
                val kind = if (e.isLift) e.kind.replace('_', ' ').ifBlank { "lift" } else e.kind.ifBlank { "run" }
                val name = e.name.takeUnless { it.isBlank() || it == "LIFT" || it == "RUN" } ?: if (e.isLift) "Lift" else "Run"
                Ui.ask(this, name, listOfNotNull(kind.replaceFirstChar { it.uppercase() }, "%.1f km".format(e.length / 1000), st).joinToString(" · "), "Route here", cancel = "Close") {
                    val main = MainActivity.inst?.get()
                    if (main != null && main.routeToElement(m, e.id)) { drawRoute(); updateRouteCard() } else { val k = e.lat.size / 2; routeTo(e.lat[k], e.lon[k], name) }
                    true
                }
            }
        }
    }
    private lateinit var routeCard: LinearLayout
    private lateinit var routeTitle: android.widget.TextView
    private lateinit var routeText: android.widget.TextView
    private fun updateRouteCard() {
        val rl = MainActivity.inst?.get()?.routeLines()
        if (rl == null) { routeCard.visibility = View.GONE; return }
        routeTitle.text = rl.first
        routeText.text = rl.second.mapIndexed { i, x -> "${i + 1}. $x" }.joinToString("\n")
        routeCard.visibility = View.VISIBLE
    }
    /** Search lifts, runs and places (from the 2D map's data); tap = fly there, then route. */
    private fun search() {
        val main = MainActivity.inst?.get() ?: run { toast("Open the resort on the 2D map first"); return }
        main.searchAll(this) { lat, lon, name ->
            mapView.mapboxMap.flyTo(CameraOptions.Builder().center(Point.fromLngLat(lon, lat)).zoom(maxOf(mapView.mapboxMap.cameraState.zoom, 15.5)).build(),
                MapAnimationOptions.mapAnimationOptions { duration(800) })
            Ui.ask(this, name, listOfNotNull(distTo(lat, lon), dirTo(lat, lon)).joinToString(" "), "Route here", cancel = "Close") { routeTo(lat, lon, name); true }
        }
    }
    /** Routing lives in the 2D map; the route and its steps show here. */
    private fun routeTo(lat: Double, lon: Double, name: String) {
        MainActivity.inst?.get()?.let { it.routeToSpot(lat, lon, name); drawRoute(); updateRouteCard(); return }
        startActivity(Intent(this, MainActivity::class.java).putExtra("routeLat", lat).putExtra("routeLon", lon).putExtra("routeName", name).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }

    private fun personCard(f: Chat.Friend) {
        mapView.mapboxMap.flyTo(CameraOptions.Builder().center(Point.fromLngLat(f.lon, f.lat)).zoom(maxOf(mapView.mapboxMap.cameraState.zoom, 16.0)).build(),
            MapAnimationOptions.mapAnimationOptions { duration(800) })
        val m = (System.currentTimeMillis() - f.ts) / 60000
        val ago = when { m < 2 -> "just now"; m < 60 -> "$m min ago"; else -> "${m / 60} h ${m % 60} min ago" }
        val info = listOf(f.st, f.on.takeIf { it.isNotBlank() }?.let { "On $it" } ?: "",
            listOfNotNull(listOfNotNull(distTo(f.lat, f.lon), dirTo(f.lat, f.lon)).joinToString(" ").ifBlank { null }, ago).joinToString(" · "))
        Ui.ask(this, f.name, info.filter { it.isNotBlank() }.joinToString("\n"), "Message", cancel = "Close",
            neutral = "Route", onNeutral = { routeTo(f.lat, f.lon, f.name) }) {
            Chat.openDm(this, f.uid, f.name) { c, err -> if (c == null) toast("Couldn't open the chat: $err") else startActivity(Intent(this, ChatActivity::class.java).putExtra("group", c)) }; true
        }
    }

    override fun onResume() { super.onResume(); MainActivity.routeListener = { drawRoute(); updateRouteCard() }; drawRoute(); updateRouteCard(); ticker.removeCallbacks(redraw); ticker.postDelayed(redraw, 30_000L) }
    override fun onPause() { MainActivity.routeListener = null; ticker.removeCallbacks(redraw); super.onPause() }
    override fun onDestroy() { friendsRegs.forEach { it.remove() }; io.shutdownNow(); super.onDestroy() }
}
