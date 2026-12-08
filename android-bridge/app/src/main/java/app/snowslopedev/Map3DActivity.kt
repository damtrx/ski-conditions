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
    private var styleReady: Style? = null
    private var tilted = true
    private fun px(v: Int) = Ui.dp(this, v)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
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
        }
        root.addView(FrameLayout(this).apply {
            Ui.insets(this, top = true, bottom = false)
            addView(bar, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins(px(12), px(8), px(12), 0) })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        fun fab(t: String, f: () -> Unit) = Ui.text(this, 15f, Ui.ON, 700).apply {
            text = t; gravity = Gravity.CENTER; background = Ui.pressable(this@Map3DActivity, Ui.SURFACE_HI, 16); elevation = px(6).toFloat()
            isClickable = true; setOnClickListener { f() }
        }
        val fabs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            Ui.insets(this, top = false, bottom = true)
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
        mapView.mapboxMap.addOnMapClickListener { p ->
            val sc = mapView.mapboxMap.pixelForCoordinate(p)
            mapView.mapboxMap.queryRenderedFeatures(RenderedQueryGeometry(ScreenCoordinate(sc.x, sc.y)), RenderedQueryOptions(listOf("friends"), null)) { res ->
                val uid = res.value?.firstOrNull()?.queriedFeature?.feature?.getStringProperty("uid") ?: return@queryRenderedFeatures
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
        return looks.find { it.id == id } ?: looks.find { "mapbox://styles/" + MapStyles.current(this).style3d == it.uri && it.light == null } ?: looks[0]
    }
    private fun pickLook() {
        val cur = currentLook()
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16))
            for (l in looks) addView(Ui.row(this@Map3DActivity, l.title, l.sub, selected = l.id == cur.id).apply {
                isClickable = true
                setOnClickListener { dlg.dismiss(); getSharedPreferences("ui", 0).edit().putString("map3d", l.id).apply(); loadMapStyle(l) }
            })
        }
        dlg = Ui.sheet(this, "3D map colours", android.widget.ScrollView(this).apply { addView(box) }, tall = true); dlg.show()
    }
    private fun loadMapStyle(look: Look) {
        mapView.mapboxMap.loadStyle(look.uri) { style ->
            try {
                look.light?.let { style.setStyleImportConfigProperty("basemap", "lightPreset", com.mapbox.bindgen.Value.valueOf(it)) }
                look.theme?.let { style.setStyleImportConfigProperty("basemap", "theme", com.mapbox.bindgen.Value.valueOf(it)) }
            } catch (_: Exception) {}

            styleReady = style
            // 3D terrain
            style.addSource(rasterDemSource("dem") { url("mapbox://mapbox.mapbox-terrain-dem-v1"); tileSize(514) })
            style.setTerrain(terrain("dem") { exaggeration(1.4) })
            // pistes + lifts
            style.addSource(geoJsonSource("ski") { featureCollection(FeatureCollection.fromFeatures(emptyList())) })
            style.addLayer(lineLayer("lifts", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(true)))
                lineColor(Color.rgb(25, 25, 30)); lineWidth(2.2); lineDasharray(listOf(2.0, 1.0))
            })
            style.addLayer(lineLayer("runs-case", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(false)))
                lineColor(Color.WHITE); lineWidth(6.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            style.addLayer(lineLayer("runs", "ski") {
                filter(Expression.eq(Expression.get("lift"), Expression.literal(false)))
                lineColor(Expression.get("color")); lineWidth(3.6); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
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
            loadPistes()
            showFriends()
                }
    }

    private fun colour(e: Element): String = if (e.isLift) "#19191e" else when (e.kind) {
        "novice" -> "#00a854"; "easy" -> "#145aff"; "intermediate" -> "#eb1e2d"; "advanced", "expert" -> "#0f0f12"; "freeride" -> "#ff8200"; else -> "#6e6e78"
    }

    private fun loadPistes() {
        val r = SkiData.lastResort(this) ?: return
        io.execute {
            val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null } ?: return@execute
            val fc = FeatureCollection.fromFeatures(m.elements.map { e ->
                Feature.fromGeometry(LineString.fromLngLats(e.lat.indices.map { Point.fromLngLat(e.lon[it], e.lat[it]) })).apply {
                    addBooleanProperty("lift", e.isLift); addStringProperty("color", colour(e)); addStringProperty("name", e.name.trim())
                }
            })
            runOnUiThread { styleReady?.getSourceAs<GeoJsonSource>("ski")?.featureCollection(fc) }
        }
    }

    private fun showFriends() {
        friendsRegs.forEach { it.remove() }
        if (Chat.visibleCodes(this).isEmpty() && !Chat.testFriendOn(this)) return
        Chat.signIn(this) { uid ->
            if (uid == null && !Chat.testFriendOn(this)) return@signIn
            friendsRegs = Chat.listenFriends(this) { list -> friends = list; drawFriends() }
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
            fun put(photo: Bitmap?) {
                val (b, _, ay) = MapPins.friend(f.name, f.st, photo, d, ago = ago, stale = now - f.ts > 10 * 60_000L)
                style.addImage("pin_" + f.uid, centred(b, ay * b.height))
            }
            val ph = Avatars.cached(f.uid); put(ph)
            if (ph == null) Avatars.get(this, f.uid) { b -> if (b != null) put(b) }
            feats += Feature.fromGeometry(Point.fromLngLat(f.lon, f.lat)).apply { addStringProperty("icon", "pin_" + f.uid); addStringProperty("uid", f.uid) }
        }
        style.getSourceAs<GeoJsonSource>("friends")?.featureCollection(FeatureCollection.fromFeatures(feats))
    }

    private fun personCard(f: Chat.Friend) {
        mapView.mapboxMap.flyTo(CameraOptions.Builder().center(Point.fromLngLat(f.lon, f.lat)).zoom(maxOf(mapView.mapboxMap.cameraState.zoom, 16.0)).build(),
            MapAnimationOptions.mapAnimationOptions { duration(800) })
        Ui.ask(this, f.name, listOf(f.st, f.on).filter { it.isNotBlank() }.joinToString("\n"), "Message", cancel = "Close") {
            Chat.openDm(this, f.uid, f.name) { c, err -> if (c == null) toast("Couldn't open the chat: $err") else startActivity(Intent(this, ChatActivity::class.java).putExtra("group", c)) }; true
        }
    }

    override fun onDestroy() { friendsRegs.forEach { it.remove() }; io.shutdownNow(); super.onDestroy() }
}
