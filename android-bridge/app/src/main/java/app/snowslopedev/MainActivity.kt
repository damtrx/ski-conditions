package app.snowslopedev

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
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
    companion object {
        val BG get() = Ui.BG; val CARD get() = Ui.SURFACE; val TILE get() = Ui.SURFACE_HI
        val MUTED get() = Ui.MUTED; val ACCENT get() = Ui.PRIMARY
        @Volatile var visible = false
        /** Open (1) / closed (0) per element id, shared with the 3D map. */
        @Volatile var liveById: Map<Int, Int> = emptyMap()
        /** Run / lift picked in search or on the map: highlighted on the 2D and 3D maps. */
        @Volatile var selectedIds: Set<Int> = emptySet()
        /** Current route for the 3D map: slope part and the road/path approach ([lat, lon] points). */
        @Volatile var route3d: List<Pair<Double, Double>> = emptyList()
        @Volatile var approach3d: List<Pair<Double, Double>> = emptyList()
        private var askedName = false
        /** The live 2D map, so the 3D map can search and route through it (routing lives here). */
        @Volatile var inst: java.lang.ref.WeakReference<MainActivity>? = null
        /** Called on the main thread when the route or its steps change (the 3D map redraws). */
        var routeListener: (() -> Unit)? = null
    }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var map: MapView
    private lateinit var wx: WeatherLayer
    private lateinit var wxPanel: LinearLayout
    private lateinit var wxChips: LinearLayout
    private lateinit var wxLegend: WeatherLayer.Legend
    private lateinit var wxTime: TextView
    private lateinit var wxValue: TextView
    private lateinit var wxSeek: android.widget.SeekBar
    private lateinit var title: TextView
    private lateinit var where: TextView
    private lateinit var routeText: TextView
    // ---- turn-by-turn ----
    private lateinit var navBtn: TextView
    private lateinit var topCard: LinearLayout
    private lateinit var menuBtn: View
    private lateinit var navBanner: LinearLayout
    private lateinit var navArrow: TextView; private lateinit var navDist: TextView; private lateinit var navText: TextView
    private lateinit var navRest: TextView; private lateinit var navVoice: TextView
    private var navOn = false
    private var navTurns: List<Nav.Turn> = emptyList()
    private var navSrc: Pair<Any?, Any?>? = null       // approach + route the turns were built from
    private var navIdx = 0; private var navSaidFar = -1; private var navSaidNear = -1; private var navOff = 0
    private var navMin = Double.MAX_VALUE; private var navMinIdx = -1; private var pisteOff = 0
    private lateinit var linkPill: TextView
    private lateinit var linkBtn: TextView
    private lateinit var tiles: List<Pair<TextView, TextView>>
    private lateinit var fcRow: LinearLayout
    private var forecast: List<Day>? = null
    private lateinit var hint: TextView
    private lateinit var logText: TextView
    private lateinit var logPanel: View
    private var dp = 1f
    private var autoPick = true
    private var me: MyLocation? = null
    private var here: Location? = null
    private var resort: ResortMap? = null
    private var graph: SkiGraph? = null
    private var current: Element? = null
    private var target: Element? = null
    private var routeLine: Polyline? = null
    private var routeCase: Polyline? = null      // white casing under the route
    private var approachCase: Polyline? = null
    private val ROUTE = Color.rgb(147, 51, 234)    // violet: no piste uses it, so the route stands out from blue runs
    private var routeGlow: Polyline? = null
    private fun casing(pts: List<GeoPoint>, w: Float, dash: FloatArray? = null) = Polyline(map).apply {
        setPoints(pts); outlinePaint.color = Color.WHITE; outlinePaint.strokeWidth = w
        outlinePaint.strokeCap = Paint.Cap.ROUND; outlinePaint.strokeJoin = Paint.Join.ROUND
        dash?.let { outlinePaint.pathEffect = android.graphics.DashPathEffect(it, 0f) }
        setOnClickListener { _, _, _ -> false }
    }
    private var approachLine: Polyline? = null
    private var approach: RoadRoute.Leg? = null
    private var approachFrom: Location? = null
    private var approachTo: GeoPoint? = null
    private var approachBusy = false
    private var route: List<Element>? = null
    private var centred = false
    /** The map keeps your dot in the middle until you drag it; the my-location button turns this back on. */
    private var follow = true
    private var loading = false
    private var camUrl: String? = null
    private var lastRouteFrom: Element? = null
    private var friendsRegs: List<com.google.firebase.firestore.ListenerRegistration> = emptyList()
    private val friendMarkers = ArrayList<Marker>()
    private var friendList: List<Chat.Friend> = emptyList()
    // group meeting points (set by moderators)
    private var meetRegs: List<com.google.firebase.firestore.ListenerRegistration> = emptyList()
    private var meets: List<Chat.Meet> = emptyList()
    private val meetMarkers = ArrayList<Marker>()
    private var pickMeetFor: String? = null      // "Set meeting point" from a group: next long-press goes to it
    private var focusMeet: String? = null        // opened from a meeting-point notification
    private var msgRegs: List<com.google.firebase.firestore.ListenerRegistration> = emptyList()
    private var lastToastTs = 0L
    private lateinit var chatBadge: TextView
    private lateinit var arrows: FriendArrows
    private lateinit var condBody: LinearLayout
    private lateinit var condSummary: TextView
    private lateinit var poiBar: android.widget.ProgressBar
    private lateinit var routeCard: LinearLayout
    private lateinit var routeCardTitle: TextView
    private lateinit var routeCardText: TextView
    private var routeNavBtn: View? = null
    private var routeFold: TextView? = null
    /** Route card folded to its title line (▾ / ▴). */
    private var routeCardSmall = false
    /** Places of the shown resort, downloaded in the background when it opens. */
    private var places: List<Poi.P>? = null
    private lateinit var condArrow: TextView
    private lateinit var friendStrip: LinearLayout
    private var lastConeAt = 0L
    private var heading = Float.NaN          // phone compass, degrees from north
    private var lastStripAt = 0L
    private var lastRot = 0L
    private var headingUp = false             // map turns with the phone
    private lateinit var northBtn: android.widget.ImageView
    private lateinit var northBox: FrameLayout
    private val compass = object : android.hardware.SensorEventListener {
        private val rot = FloatArray(9); private val ori = FloatArray(3)
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            android.hardware.SensorManager.getRotationMatrixFromVector(rot, e.values)
            android.hardware.SensorManager.getOrientation(rot, ori)
            heading = ((Math.toDegrees(ori[0].toDouble()) + 360) % 360).toFloat()
            me?.let { if (System.currentTimeMillis() - lastConeAt > 150) { lastConeAt = System.currentTimeMillis(); it.heading = heading; map.invalidate() } }
            if (System.currentTimeMillis() - lastStripAt > 250) renderFriendStrip()
            if (headingUp && System.currentTimeMillis() - lastRot > 100) {
                lastRot = System.currentTimeMillis()
                val target = -heading
                var diff = ((target - map.mapOrientation) % 360 + 540) % 360 - 180
                if (Math.abs(diff) > 1.5f) map.mapOrientation = map.mapOrientation + diff * 0.5f   // smooth
            }
            updateNorth()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }
    private var lastPosPost = 0L
    private var lastPosAt: Location? = null
    private var speedRun: Element? = null
    private var lastPlaceLat = -999.0
    private lateinit var camBtn: View
    private lateinit var favBtn: android.widget.ImageView
    private lateinit var linkSwitch: com.google.android.material.materialswitch.MaterialSwitch
    private lateinit var linkRow: LinearLayout   // watch status in the sheet; only while the link is on (switch is in ☰)
    private var camMarker: Marker? = null
    private var cond: Conditions? = null
    private var condLoading = false
    private var condFor: Resort? = null   // resort whose conditions are loading (a new pick must not wait for the old one)

    private val perms: Array<String> get() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_ADVERTISE; p += Manifest.permission.BLUETOOTH_CONNECT }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    private val locListener = LocationListener { if (goodFix(it)) { Geek.count("fix_map"); onLocation(it) } }
    private var lastGps: Location? = null
    /** GPS and the coarse network location both report: when GPS drops for a moment, keep the last GPS spot
     *  instead of jumping to the network guess (hundreds of metres off), and skip much worse fixes. */
    private fun goodFix(l: Location): Boolean {
        val now = System.currentTimeMillis()
        if (l.provider == LocationManager.GPS_PROVIDER) { lastGps = l; return true }
        val g = lastGps ?: return true
        if (now - g.time < 45_000) return false                                   // GPS was fine a moment ago: wait for it
        val h = here
        if (h != null && now - h.time < 120_000 && l.accuracy > 3 * h.accuracy.coerceAtLeast(10f)) return false
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        inst = java.lang.ref.WeakReference(this)
        MessageService.start(this)   // only if the always-on listener was turned on
        Push.register(this)
        Geek.init(this); Geek.count("starts"); CrashLog.install(this); window.decorView.postDelayed({ if (!isFinishing) CrashLog.showIfAny(this) }, 800)
        LiftRadar.cacheDir = cacheDir
        Configuration.getInstance().userAgentValue = "SnowSlope-DEV/0.3 (personal ski map)"
        Configuration.getInstance().osmdroidBasePath = File(filesDir, "osmdroid")
        Configuration.getInstance().osmdroidTileCache = File(cacheDir, "tiles")
        // free tile servers (OSM, OpenTopoMap) ask for few parallel downloads
        Configuration.getInstance().apply {
            tileDownloadThreads = 4.toShort(); tileFileSystemThreads = 4.toShort()
            tileDownloadMaxQueueSize = 200.toShort(); tileFileSystemMaxQueueSize = 200.toShort()
            cacheMapTileCount = 60.toShort()
            tileFileSystemCacheMaxBytes = 600L * 1024 * 1024; tileFileSystemCacheTrimBytes = 500L * 1024 * 1024
            expirationOverrideDuration = 30L * 86_400_000L   // keep downloaded tiles a month: fewer downloads, works offline
        }
        dp = resources.displayMetrics.density
        Ui.edgeToEdge(this)

        map = MapView(this).apply {
            // base map: free tiles (Topo, Satellite, OSM styles)
            MapStyles.apply(this@MainActivity, this)
            isTilesScaledToDpi = true
            setMultiTouchControls(true)
            // two-finger rotate
            overlays.add(org.osmdroid.views.overlay.gestures.RotationGestureOverlay(this).apply { isEnabled = true })
            // turning the map fires no scroll/zoom event: redraw the friend edge arrows and the buddy strip arrow when it turns
            overlays.add(object : org.osmdroid.views.overlay.Overlay() {
                var last = Float.NaN
                override fun draw(c: android.graphics.Canvas?, mv: MapView?, shadow: Boolean) {
                    val o = mv?.mapOrientation ?: return
                    if (shadow || o == last) return
                    last = o; main.post { if (::arrows.isInitialized) arrows.invalidate(); stripSoon() }
                }
            })
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            // dragging the map slides the resort card away (the mountain button brings it back)
            val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop * 2
            var x0 = 0f; var y0 = 0f
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y }
                    android.view.MotionEvent.ACTION_MOVE -> if (Math.hypot((e.x - x0).toDouble(), (e.y - y0).toDouble()) > slop) { hideTopCard(); follow = false }   // you moved the map: stop following
                }
                false
            }
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(41.80, 23.45))
        }
        // Weather layer (colour field + wind streaks), under the pistes and markers added later
        wx = WeatherLayer(this, map)
        map.overlays.add(0, wx)
        // press and hold the map: set a meeting point for a group
        map.overlays.add(0, org.osmdroid.views.overlay.MapEventsOverlay(object : org.osmdroid.events.MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean { if (selectedIds.isNotEmpty()) highlight(null); return false }
            override fun longPressHelper(p: GeoPoint?): Boolean { p?.let { meetSheet(it) }; return p != null }
        }))
        handleMeetIntent(intent)
        map.addMapListener(org.osmdroid.events.DelayedMapListener(object : org.osmdroid.events.MapListener {
            override fun onScroll(e: org.osmdroid.events.ScrollEvent?): Boolean { wx.refresh(); renderWx(); return false }
            override fun onZoom(e: org.osmdroid.events.ZoomEvent?): Boolean { wx.refresh(); renderWx(); return false }
        }, 600))
        map.addMapListener(object : org.osmdroid.events.MapListener {   // edge arrows follow every pan/zoom
            override fun onScroll(e: org.osmdroid.events.ScrollEvent?): Boolean { if (::arrows.isInitialized) arrows.invalidate(); stripSoon(); pistesSoon(); return false }
            override fun onZoom(e: org.osmdroid.events.ZoomEvent?): Boolean { if (::arrows.isInitialized) arrows.invalidate(); stripSoon(); pistesSoon(); return false }
        })
        wx.listener = { renderWx() }
        buildWxPanel()

        // Top bar: menu, resort (tap to change) + where you are + route, webcams
        title = text(19f, Ui.ON, bold = true).apply { text = "Finding you…  ▾"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        where = text(14f, MUTED).apply { maxLines = 2 }
        routeText = text(14f, ACCENT).apply { visibility = View.GONE; setOnClickListener { chooseMode() } }
        navBtn = pill("Navigate", ACCENT, R.drawable.ic_navigation) { startNav() }.apply { visibility = View.GONE }
        menuBtn = Ui.iconButton(this, R.drawable.ic_settings) { v -> openMenu(v) }
        camBtn = Ui.iconButton(this, R.drawable.ic_cam) { openWebcams() }.apply { visibility = View.GONE }
        favBtn = Ui.iconButton(this, R.drawable.ic_star_border, Ui.MUTED) {
            val r = resort?.resort ?: return@iconButton
            toast(if (SkiData.toggleFav(this, r)) "★ ${r.name} added to favourites" else "${r.name} removed from favourites"); renderFav()
        }.apply { visibility = View.GONE }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(10), 0, px(6), 0)
            addView(title); addView(where)
            setOnClickListener { pickResort() }
        }
        // route text + Navigate get the card's full width, under the header row
        val routeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16), 0, px(12), px(4))
            addView(routeText)
            addView(navBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(8) })
        }
        navBtn.maxLines = 1
        topCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 28f)
            setPadding(px(4), px(8), px(6), px(8)); elevation = px(6).toFloat()
        }
        topCard.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(menuBtn); addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))   // run/lift search lives in the LIFTS / RUNS lists
            // day / night in one tap (long-press: Auto by sunrise and sunset)
            addView(Ui.text(this@MainActivity, 20f, Ui.ON).apply {
                text = if (Ui.day) "☾" else "☀"; gravity = Gravity.CENTER; isClickable = true
                background = Ui.pressable(this@MainActivity, Color.TRANSPARENT, 20); contentDescription = "Day / night"
                setOnClickListener { Ui.setDayMode(this@MainActivity, if (Ui.day) "night" else "day"); recreate() }
                setOnLongClickListener { Ui.setDayMode(this@MainActivity, "auto"); toast("Auto: light from sunrise to sunset"); recreate(); true }
            }, LinearLayout.LayoutParams(px(40), px(40)))
            addView(favBtn); addView(camBtn)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        topCard.addView(routeBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Round map buttons on the right
        // North arrow: points to north on the rotated map. Tap = north up / turn with the phone.
        // the button stays square; only the arrow inside turns
        northBtn = Ui.icon(this, R.drawable.ic_route, Color.rgb(255, 92, 92))
        northBox = fab(R.drawable.ic_route) { toggleNorth() }.let { f ->
            FrameLayout(this).apply {
                background = f.background; foreground = f.foreground; elevation = f.elevation; isClickable = true; setOnClickListener { toggleNorth() }
                layoutParams = f.layoutParams
                addView(northBtn, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(px(12), px(12), px(12), px(12)) })
            }
        }
        val fabs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(northBox)
            // "3D" written on the button (an icon alone wasn't clear)
            addView(Ui.text(this@MainActivity, 16f, Ui.ON, 700).apply {
                text = "3D"; gravity = Gravity.CENTER; letterSpacing = 0.02f
                background = Ui.shape(this@MainActivity, Ui.SURFACE_HI, 16)
                foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), null, Ui.shape(this@MainActivity, Color.WHITE, 16))
                elevation = px(6).toFloat(); isClickable = true; contentDescription = "3D map"
                setOnClickListener { startActivity(Intent(this@MainActivity, MapLibreActivity::class.java)) }
                layoutParams = LinearLayout.LayoutParams(px(48), px(48)).apply { setMargins(0, px(5), 0, px(5)) }
            })
            addView(fab(R.drawable.ic_layers) { wxOpen = !(wxOpen || wx.layer != null); if (!wxOpen) setWxLayer(null) else renderWx() })
            addView(fab(R.drawable.ic_my_location) { follow = true; here?.let { focusOn(it.latitude, it.longitude) } ?: toast("Waiting for GPS") })
            syncBtn = Ui.text(this@MainActivity, 12f, Ui.ON, 700).apply {
                gravity = Gravity.CENTER; setLineSpacing(0f, 0.9f)
                background = Ui.shape(this@MainActivity, Ui.SURFACE_HI, 16)
                foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), null, Ui.shape(this@MainActivity, Color.WHITE, 16))
                elevation = px(6).toFloat(); isClickable = true; contentDescription = "Sync my location"
                setOnClickListener { syncNow() }
                layoutParams = LinearLayout.LayoutParams(px(48), px(48)).apply { setMargins(0, px(5), 0, px(5)) }
            }
            addView(syncBtn); renderSync()
            addView(fab(R.drawable.ic_terrain) { showTopCard(); fitResort() })   // resort: card back + whole resort in view
        }

        // Bottom sheet: watch link, conditions, actions
        linkPill = text(15f, Ui.ON, bold = true).apply { setOnClickListener { logPanel.visibility = if (logPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE } }
        linkBtn = text(12f, MUTED)   // status line under the title
        linkSwitch = Ui.switch(this, linkWanted()) { on -> setLinkWanted(on) }
        linkRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(Ui.SURFACE_HI, 20f); setPadding(px(16), px(10), px(12), px(10))
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; addView(linkPill); addView(linkBtn) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(linkSwitch.apply { visibility = View.GONE })   // on/off lives in the ☰ menu
        }
        logText = text(11f, Color.rgb(150, 158, 170)).apply {
            typeface = Typeface.MONOSPACE; setPadding(0, px(6), 0, 0)
            // tap the log to copy it all (easier than screenshots)
            setOnClickListener {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("SnowSlope-DEV watch log",
                    "SnowSlope-DEV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" + text))
                Toast.makeText(this@MainActivity, "Watch log copied", Toast.LENGTH_SHORT).show()
            }
        }
        val logBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; addView(logText) }
        logPanel = logBox
        val labels = listOf("LIFTS", "RUNS", "SNOW TOP/BASE", "TOP", "BASE", "NEW SNOW")
        tiles = labels.map { text(20f, Ui.ON, bold = true).apply { text = "–"; maxLines = 1 } to Ui.text(this, 11f, MUTED, 600).apply { text = it; letterSpacing = 0.08f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, px(10), 0, px(4))
            for (r in 0..1) addView(LinearLayout(this@MainActivity).apply {
                for (c in 0..2) {
                    val (v, l) = tiles[r * 3 + c]
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 20f)
                        setPadding(px(12), px(10), px(12), px(10)); addView(l); addView(v)
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(3), px(3), px(3), px(3)) })
                }
            })
        }
        (tiles[0].first.parent as View).apply { isClickable = true; background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 20); setOnClickListener { showStatusList(true) } }
        (tiles[1].first.parent as View).apply { isClickable = true; background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 20); setOnClickListener { showStatusList(false) } }
        tiles[2].first.apply { setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }
        // weather tiles and the "Updated …" line: tap to fetch the conditions again
        for (k in 2..5) (tiles[k].first.parent as View).apply { isClickable = true; background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 20); setOnClickListener { refreshConditions() } }
        fcRow = LinearLayout(this).apply { setPadding(0, px(2), 0, px(4)); visibility = View.GONE }
        hint = text(12f, Color.rgb(150, 158, 170)).apply { text = "Loading conditions…"; setPadding(px(3), px(6), 0, px(6)); setOnClickListener { refreshConditions() } }
        poiBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, px(4)).apply { bottomMargin = px(6) }
        }
        routeCardText = text(14f, Ui.ON).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        routeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 20)
            setPadding(px(14), px(10), px(14), px(10)); isClickable = true; setOnClickListener { directionsSheet() }
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.icon(this@MainActivity, R.drawable.ic_route, ACCENT), LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(8) })
                addView(text(15f, Ui.ON, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }.also { routeCardTitle = it }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                // small round buttons: navigate (arrow), cancel (✕), fold (▾)
                fun roundBtn(icon: Int, tint: Int, f: () -> Unit) = FrameLayout(this@MainActivity).apply {
                    background = Ui.pressable(this@MainActivity, Ui.SURFACE_TOP, 18); isClickable = true; setOnClickListener { f() }
                    addView(Ui.icon(this@MainActivity, icon, tint), FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER))
                }
                addView(roundBtn(R.drawable.ic_navigation, ACCENT) { startNav() }.also { routeNavBtn = it }, LinearLayout.LayoutParams(px(36), px(36)).apply { marginStart = px(6) })
                addView(roundBtn(R.drawable.ic_close, Ui.DANGER) { clearTarget() }, LinearLayout.LayoutParams(px(36), px(36)).apply { marginStart = px(6) })
                addView(text(18f, MUTED).apply { text = "▾"; gravity = Gravity.CENTER; setOnClickListener { routeCardSmall = !routeCardSmall; updateRouteCard() } }.also { routeFold = it }, LinearLayout.LayoutParams(px(32), px(36)))
            })
            addView(routeCardText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6) })
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) }
        }
        // Collapsible conditions: header (summary + ▾) always visible, the rest folds away
        condSummary = text(14f, Ui.ON, bold = true).apply { text = "Conditions"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        condArrow = text(16f, MUTED).apply { gravity = Gravity.CENTER }
        val condHead = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(4), px(2), px(4), px(8))
            addView(condSummary, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(FrameLayout(this@MainActivity).apply {   // search lifts, runs and places
                background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 16); isClickable = true; setOnClickListener { searchAll() }
                addView(Ui.icon(this@MainActivity, R.drawable.ic_search, Ui.ON), FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER))
            }, LinearLayout.LayoutParams(px(40), px(32)).apply { marginStart = px(8) })
            addView(condArrow, LinearLayout.LayoutParams(px(32), px(28)))
            setOnClickListener { setExpanded(!expanded()) }
        }
        condBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(linkRow); addView(logPanel); addView(grid)
            // 14 days, swipe sideways for more
            addView(android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; isFillViewport = true; addView(fcRow)
            })
            addView(hint)
            // the resort's own website (from OpenStreetMap) or a web search for it
            addView(Ui.button(this@MainActivity, "Resort website", 1, R.drawable.ic_web) { openWebsite() }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4); bottomMargin = px(4) })
        }
        val sheet = object : LinearLayout(this) {
            // Drag the drawer: down folds the conditions away, up opens them (taps still reach the tiles)
            private var y0 = 0f; private var dragging = false
            private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
            override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { y0 = e.rawY; dragging = false }
                    android.view.MotionEvent.ACTION_MOVE -> if (Math.abs(e.rawY - y0) > slop * 2) dragging = true
                }
                return dragging
            }
            override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
                val dy = e.rawY - y0
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { y0 = e.rawY; return true }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        // follow the finger: pull the open drawer down (or nudge up when folded)
                        translationY = if (expanded()) dy.coerceIn(0f, condBody.height.toFloat()) else (dy / 3).coerceIn(-px(40).toFloat(), 0f)
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        if (dy > px(40) && expanded()) setExpanded(false)
                        else if (dy < -px(30) && !expanded()) setExpanded(true)
                        else if (Math.abs(dy) < slop) setExpanded(!expanded())
                        animate().translationY(0f).setDuration(150).start(); dragging = false
                    }
                }
                return true
            }
        }.apply {
            orientation = LinearLayout.VERTICAL; layoutTransition = android.animation.LayoutTransition()
            background = GradientDrawable().apply { setColor(Ui.SURFACE); cornerRadii = floatArrayOf(px(28).toFloat(), px(28).toFloat(), px(28).toFloat(), px(28).toFloat(), 0f, 0f, 0f, 0f) }
            setPadding(px(16), px(10), px(16), px(8)); elevation = px(8).toFloat()
            addView(View(this@MainActivity).apply { background = round(Ui.OUTLINE, 3f) },
                LinearLayout.LayoutParams(px(32), px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(8) })
            addView(routeCard); addView(condHead); addView(poiBar); addView(condBody)
        }
        // Bottom bar: the main actions, always one tap away
        chatBadge = Ui.badge(this)
        val bar = LinearLayout(this).apply {
            setBackgroundColor(Ui.SURFACE); setPadding(px(4), 0, px(4), 0)
            Ui.insets(this, top = false, bottom = true)
            addView(navBtn(R.drawable.ic_cloud, "Weather") { openForecast() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(navBtn(R.drawable.ic_people, "Friends") { friendsSheet() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(navBtn(R.drawable.ic_chat, "Chat", chatBadge, main = true) { startActivity(Intent(this@MainActivity, ChatActivity::class.java)) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(navBtn(R.drawable.ic_pin, "Pin") { pinMode(true) }.apply { setOnLongClickListener { meetsSheet(); true } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))   // hold = meeting points
            addView(navBtn(if (Chat.snowboard(this@MainActivity)) R.drawable.ic_snowboard else R.drawable.ic_track, "My day") { daySheet() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        setExpanded(expanded())
        // Map area (with the card and buttons) above the sheet, so the sheet never covers the buttons
        val mapArea = FrameLayout(this).apply {
            addView(this@MainActivity.map as View, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            arrows = FriendArrows(this@MainActivity, this@MainActivity.map) { f -> focusOn(f.lat, f.lon); personSheet(f) }.apply { insetTop = px(150).toFloat(); insetBottom = px(40).toFloat() }
            addView(arrows, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // dark fade behind the status bar, so its icons stay readable over a light map
            addView(View(this@MainActivity).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(170, 0, 0, 0), Color.TRANSPARENT))
            }, FrameLayout.LayoutParams(MATCH_PARENT, px(72), Gravity.TOP))
            // below the status bar (the map itself runs edge to edge)
            addView(FrameLayout(this@MainActivity).apply {
                chrome += this; Ui.insets(this, top = true, bottom = false)
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(gearPill); addView(topCard)
                    addView(buildNavBanner())
                    addView(wxPanel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) })
                }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(12), px(8), px(12), 0) })
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            friendStrip = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            addView(friendStrip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply { setMargins(px(12), 0, 0, px(28)) })
            addView(fabs, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(12), px(28)) })
            pinUi = buildPinUi(); addView(pinUi, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        chrome += fabs; chrome += sheet; chrome += bar
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            addView(mapArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(sheet, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -px(20) })
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        applyOrientation(resources.configuration)
        renderLink()

        // Offline start: last resort from the phone's cache
        SkiData.lastResort(this)?.let { r -> io.execute { val m = try { SkiData.load(this, r, false) } catch (e: Exception) { null }; main.post { m?.let { show(it) } } } }

        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { startLocation(); autoLink() }
        // first start, or something the app needs is off: a short guide (location always; the rest at most every 3 days)
        val p = getSharedPreferences("ui", 0)
        val due = System.currentTimeMillis() - p.getLong("setup_at", 0) > 3 * 86_400_000L
        if (setupItems().any { !it.ok } && (due || !locOk())) window.decorView.postDelayed({ if (!isFinishing) setupSheet() }, 600)
    }

    // --- First-start guide: everything the app needs, each with its own Allow button ---
    private class SetupItem(val icon: Int, val title: String, val why: String, val ok: Boolean, val fix: () -> Unit)
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun locOk() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    /** Ask in the system dialog; if Android won't show it any more (denied twice), open the app's settings page. */
    private fun askPerm(vararg ps: String) {
        val asked = getSharedPreferences("ui", 0).getStringSet("asked", emptySet()) ?: emptySet()
        if (ps.any { it in asked } && ps.none { shouldShowRequestPermissionRationale(it) }) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))); return
        }
        getSharedPreferences("ui", 0).edit().putStringSet("asked", asked + ps).apply()
        requestPermissions(arrayOf(*ps), 1)
    }
    private fun setupItems(): List<SetupItem> {
        val l = mutableListOf(SetupItem(R.drawable.ic_my_location, "Precise location", "You on the map, routes, your ski day, and friends seeing you", locOk()) {
            askPerm(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) })
        if (Build.VERSION.SDK_INT >= 33) l += SetupItem(R.drawable.ic_chat, "Notifications", "Chat messages, meet-ups, and the tracking notice that keeps GPS running in your pocket", granted(Manifest.permission.POST_NOTIFICATIONS)) {
            askPerm(Manifest.permission.POST_NOTIFICATIONS) }
        if (Build.VERSION.SDK_INT >= 31) l += SetupItem(R.drawable.ic_watch, "Nearby devices", "The link to your Suunto watch", granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_ADVERTISE)) {
            askPerm(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT) }
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        l += SetupItem(R.drawable.ic_update, "Unrestricted battery", "So Android doesn't pause tracking and sharing when the phone is in your pocket", pm.isIgnoringBatteryOptimizations(packageName)) {
            try { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))) }
            catch (e: Exception) { try { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {} } }
        return l
    }
    /** "Allow all": goes through every missing item one after another (each system screen in turn). */
    private var setupChain: MutableSet<String>? = null
    private fun setupNext() {
        val done = setupChain ?: return
        val next = setupItems().firstOrNull { !it.ok && it.title !in done }
        if (next == null) { setupChain = null; setupFill?.invoke(); return }
        done += next.title; next.fix()
    }
    private val setupTick = Runnable { setupNext() }
    private fun setupNextSoon() { if (setupChain != null) { main.removeCallbacks(setupTick); main.postDelayed(setupTick, 500) } }
    private var setupDlg: android.app.Dialog? = null
    private var setupFill: (() -> Unit)? = null
    private fun setupSheet() {
        if (setupDlg?.isShowing == true) return
        getSharedPreferences("ui", 0).edit().putLong("setup_at", System.currentTimeMillis()).apply()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(20)) }
        fun fill() {
            box.removeAllViews()
            val items = setupItems()
            box.addView(Ui.text(this, 14f, MUTED).apply {
                text = if (items.all { it.ok }) "All set. SnowSlope-DEV has everything it needs." else "SnowSlope-DEV works best with these turned on. Tap Allow on each one."
                setLineSpacing(0f, 1.2f); setPadding(0, 0, 0, px(10))
            })
            if (items.count { !it.ok } > 1) box.addView(Ui.button(this, "Allow all", 0, R.drawable.ic_settings) { setupChain = mutableSetOf(); setupNext() },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = px(6) })
            for (it in items) box.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10), 0, px(10))
                addView(Ui.icon(this@MainActivity, it.icon, if (it.ok) Ui.PRIMARY else MUTED), LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(16) })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(this@MainActivity, 16f, Ui.ON, 500).apply { text = it.title })
                    addView(Ui.text(this@MainActivity, 13f, MUTED).apply { text = it.why; setPadding(0, px(2), 0, 0) })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (it.ok) addView(Ui.text(this@MainActivity, 18f, Ui.PRIMARY, 700).apply { text = "✓"; setPadding(px(12), 0, px(8), 0) })
                else addView(Ui.button(this@MainActivity, "Allow", 0) { it.fix() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8) })
            })
            if (Build.MANUFACTURER.equals("samsung", true)) box.addView(Ui.text(this, 12f, MUTED).apply {
                text = "Samsung: also check Settings › Battery › Background usage limits, and keep SnowSlope-DEV out of Sleeping apps."
                setPadding(0, px(12), 0, 0)
            })
        }
        fill(); setupFill = { fill() }
        setupDlg = Ui.sheet(this, "Set up SnowSlope-DEV", androidx.core.widget.NestedScrollView(this).apply { addView(box) }).apply {
            setOnDismissListener { setupFill = null; setupDlg = null }; show()
        }
    }

    // --- watch link switch (on by default) ---
    private fun linkWanted() = getSharedPreferences("ui", 0).getBoolean("link", true)
    private fun setLinkWanted(on: Boolean) {
        getSharedPreferences("ui", 0).edit().putBoolean("link", on).apply()
        BridgeService.sync(this)
        if (!autoPick) { BridgeService.chosen = resort?.resort; BridgeService.chosenChanged = true }
        main.postDelayed({ renderLink() }, 800)
    }
    private fun autoLink() {
        val ok = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        if (linkWanted() && !ok) return
        val was = BridgeService.running
        BridgeService.sync(this)   // watch link and/or background location sharing
        if (!was && BridgeService.running && !autoPick) { BridgeService.chosen = resort?.resort; BridgeService.chosenChanged = true }
    }

    // --- hamburger menu: bottom sheet in the app's style ---
    private fun openMenu(@Suppress("UNUSED_PARAMETER") anchor: View) {
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(12)) }
        fun go(f: () -> Unit) = { dlg.dismiss(); f() }
        fun header(t: String) = box.addView(Ui.text(this, 13f, Ui.MUTED, 600).apply { text = t.uppercase(); letterSpacing = 0.08f; setPadding(px(24), px(12), px(24), px(4)) })
        val ver = packageManager.getPackageInfo(packageName, 0).versionName
        // profile at the top: photo, name, ski / snowboard
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.pressable(this@MainActivity, Ui.SURFACE_HI, 20); setPadding(px(12), px(12), px(16), px(12))
            isClickable = true; setOnClickListener { dlg.dismiss(); profileSheet() }
            val av = Ui.avatar(this@MainActivity, Chat.myName(this@MainActivity), 48, Chat.uid())
            addView(av, LinearLayout.LayoutParams(px(48), px(48)).apply { marginEnd = px(12) })
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@MainActivity, 16f, Ui.ON, 600).apply { text = if (Chat.hasName(this@MainActivity)) Chat.myName(this@MainActivity) else "Set up your profile" })
                addView(Ui.text(this@MainActivity, 12f, MUTED).apply { text = (if (Chat.snowboard(this@MainActivity)) "🏂 Snowboard" else "⛷️ Ski") + " · tap to edit your profile" })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(16), 0, px(16), px(8)) })
        header("Ski")
        box.addView(actionRow(R.drawable.ic_search, "Ski resorts", resort?.resort?.name?.let { "Now: $it" }) { go { pickResort() }() })
        box.addView(actionRow(R.drawable.ic_route, "Route to a lift or run", null, resort != null) { go { pickLift() }() })
        box.addView(actionRow(R.drawable.ic_search, "Places in the resort", "Huts, food, rental, parking, toilets, first aid", resort != null) { go { poiSheet() }() })
        if (target != null) box.addView(actionRow(R.drawable.ic_remove, "Clear route", target?.name, tint = Ui.DANGER) { go { clearTarget() }() })
        box.addView(actionRow(R.drawable.ic_cloud, "Weather", "14-day forecast and graphs") { go { openForecast() }() })
        box.addView(actionRow(R.drawable.ic_cam, "Webcams", if (camUrl == null) "None found for this resort" else null, camUrl != null) { go { openWebcams() }() })
        box.addView(actionRow(R.drawable.ic_web, "Resort website", null, resort != null) { go { openWebsite() }() })
        box.addView(actionRow(R.drawable.ic_my_location, "GPS & battery", "Every ${Gps.secs(this)} s" + if (Gps.motionOff(this)) " · off when still" else "") { go { gpsSheet() }() })
        header("Friends")
        box.addView(actionRow(R.drawable.ic_eye, if (Chat.friendsHidden(this)) "Show friends on the map" else "Hide friends on the map",
            if (Chat.friendsHidden(this)) "Hidden on your map · they still see you if you share" else null) { go {
                Chat.setFriendsHidden(this, !Chat.friendsHidden(this)); arrows.friends = Chat.onMap(this, friendList) { it.uid }
                drawFriendMarkers(); renderFriendStrip(); toast(if (Chat.friendsHidden(this)) "Friends hidden on the map" else "Friends shown on the map") }() })
        box.addView(actionRow(R.drawable.ic_near_me, "Friends on the map", friendList.size.let { if (it == 0) "Nobody sharing right now" else "$it sharing their position" }) { go { friendsSheet() }() })
        box.addView(actionRow(R.drawable.ic_chat, "Friends & chat", null) { go { startActivity(Intent(this, ChatActivity::class.java)) }() })
        if (Chat.removed(this).isNotEmpty()) box.addView(actionRow(R.drawable.ic_remove, "Removed friends", "${Chat.removed(this).size} · tap to undo") { go { removedSheet() }() })
        box.addView(actionRow(R.drawable.ic_send, "Your status bubble", Chat.myStatus(this).ifBlank { "Auto" }) { go { editStatus() }() })
        if (MessageService.enabled(this)) MessageService.setEnabled(this, false)   // the always-on listener option was removed
        box.addView(actionRow(R.drawable.ic_chat, "Mute notifications", if (Chat.muteAll(this)) "On · no chat notifications, toasts or watch messages" else "Off · per-chat mute is in each chat") {
            go { Chat.setMuteAll(this, !Chat.muteAll(this)); toast(if (Chat.muteAll(this)) "Notifications muted" else "Notifications on") }() })
        header("Map")
        box.addView(actionRow(R.drawable.ic_pin, "Pins", if (meets.isEmpty() && Chat.manualPin(this) == null) "None set" else "Show, route or remove") { go { meetsSheet() }() })
        box.addView(actionRow(R.drawable.ic_layers, "Map colours", MapStyles.chosen(this).title) { go { pickMapStyle() }() })
        box.addView(actionRow(R.drawable.ic_eye, "Day / night", when (Ui.dayMode(this)) { "day" -> "Day (light)"; "night" -> "Night (dark)"; else -> "Auto · sunrise to sunset" }) { go {
            Ui.menu(this, "Day / night", listOf(
                "Day (light, for sunlight)" to { Ui.setDayMode(this, "day"); recreate() },
                "Night (dark)" to { Ui.setDayMode(this, "night"); recreate() },
                "Auto (sunrise to sunset)" to { Ui.setDayMode(this, "auto"); recreate() }))
        }() })
        box.addView(actionRow(R.drawable.ic_terrain, "3D map", "Free 3D terrain, pistes and friends") { go { startActivity(Intent(this, MapLibreActivity::class.java)) }() })
        box.addView(actionRow(R.drawable.ic_near_me, if (showNorth()) "Hide north arrow" else "Show north arrow", null) {
            go { getSharedPreferences("ui", 0).edit().putBoolean("north", !showNorth()).apply(); updateNorth() }() })
        header("App")
        box.addView(actionRow(R.drawable.ic_near_me, if (Chat.testFriendOn(this)) "Remove test friend" else "Test friend nearby",
            "A fake person walking 300 m around you, to try the map and the watch") {
            go {
                if (Chat.testFriendOn(this)) { Chat.setTestFriend(this, null, null); toast("Test friend removed") }
                else { val l = here ?: run { toast("Waiting for GPS"); return@go }; Chat.setTestFriend(this, l.latitude, l.longitude); toast("Test Buddy is walking around you") }
                showFriends()
                if (BridgeService.running) { BridgeService.stop(this); BridgeService.start(this) }   // the watch link picks it up
            }() })
        // watch link: a switch (tap the row or the switch)
        val sw = Ui.switch(this, linkWanted()).apply { isClickable = false; isFocusable = false }
        box.addView((actionRow(R.drawable.ic_watch, "Suunto watch", if (linkWanted()) "Connected to the watch app" else "Off · watch icons are hidden") {
            val on = !linkWanted(); sw.isChecked = on
            if (linkSwitch.isChecked == on) setLinkWanted(on) else linkSwitch.isChecked = on
            renderLink()
        } as LinearLayout).apply { addView(sw) })
        if (linkWanted()) box.addView(actionRow(R.drawable.ic_more, "Watch link log", null) { go { logPanel.visibility = if (logPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }() })
        box.addView(actionRow(R.drawable.ic_settings, "Permissions", if (setupItems().all { it.ok }) "All set" else "Something is off · tap to fix") { go { setupSheet() }() })
        box.addView(actionRow(R.drawable.ic_download, "Offline maps", Offline.running?.let { "Downloading $it…" } ?: "Download a resort's 2D and 3D map for no signal") { go { offlineSheet() }() })
        box.addView(actionRow(R.drawable.ic_info, "About", "Version $ver · what's new · updates") { go { showAbout(ver) }() })
        box.addView(actionRow(R.drawable.ic_back, "Exit", "Close the app and stop the watch link", tint = Ui.DANGER) { go { confirmExit() }() })
        dlg = Ui.sheet(this, "Settings", android.widget.ScrollView(this).apply { addView(box) }, tall = true); dlg.show()
    }

    /** Settings › Offline maps: download the current resort or any other; list of downloaded ones (Update / Remove). */
    private fun offlineSheet() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(24)) }
        val status = Ui.text(this, 14f, Ui.ON)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dlg: android.app.Dialog
        val df = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())
        fun render() {
            val r = Offline.running
            bar.visibility = if (r != null) View.VISIBLE else View.GONE
            bar.isIndeterminate = r != null && Offline.total == 0
            if (Offline.total > 0) bar.progress = 100 * Offline.done / Offline.total
            status.text = when {
                r != null -> if (Offline.total == 0) "Getting $r ready…" else "Downloading $r · ${Offline.done} / ${Offline.total}"
                else -> Offline.lastResult?.let { (ok, t) -> if (t > 0 && ok < t) "Done, but ${t - ok} pieces failed (2D map ${Offline.f2d.get()}, 3D map ${Offline.f3d.get()}, terrain ${Offline.fDem.get()}). Tap the resort › Update to get only the missing ones." else null } ?: ""
            }
            status.visibility = if (status.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            list.removeAllViews()
            val l = Offline.list(this)
            if (l.isNotEmpty()) list.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "ON THIS PHONE"; letterSpacing = 0.08f; setPadding(0, px(18), 0, px(4)) })
            for ((k, o) in l) list.addView(Ui.row(this, o.optString("n"), "${o.optString("s")} · ${df.format(java.util.Date(o.optLong("t")))}", trail = null).apply {
                setPadding(0, px(10), 0, px(10)); isClickable = true
                setOnClickListener {
                    Ui.menu(this@MainActivity, o.optString("n"), listOf(
                        "Update" to { Offline.resortOf(o)?.let { Offline.download(this@MainActivity, it) } },
                        "Remove" to { Offline.remove(this@MainActivity, k); render() }))
                }
            })
        }
        val cur = SkiData.lastResort(this)
        if (cur != null) box.addView(Ui.button(this, "Download ${cur.name}", 0, R.drawable.ic_download) { if (Offline.running == null) Offline.download(this, cur) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = px(8) })
        box.addView(Ui.button(this, "Choose a resort", 1, R.drawable.ic_search) { if (Offline.running == null) offlinePick { Offline.download(this, it) } },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = px(12) })
        box.addView(status); box.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(list)
        box.addView(Ui.text(this, 13f, MUTED).apply {
            text = "Saves the pistes, lifts, places and the map (2D and 3D terrain) for the resort area, about 10-40 MB. " +
                "Uses the Topo look, or Satellite if you picked it in Map colours (OpenStreetMap doesn't allow bulk downloads). Weather still needs signal."
            setLineSpacing(0f, 1.25f); setPadding(0, px(18), 0, 0)
        })
        Offline.listener = { main.post { if (dlg.isShowing) render() } }
        render()
        dlg = Ui.sheet(this, "Offline maps", androidx.core.widget.NestedScrollView(this).apply { addView(box) }, tall = true)
        dlg.setOnDismissListener { Offline.listener = null }
        dlg.show()
    }

    /** Resort list for offline download: favourites, then nearest; the search bar searches every resort. */
    private fun offlinePick(pick: (Resort) -> Unit) {
        val l = here
        io.execute {
            val all = try { SkiData.bundledResorts(this) } catch (e: Exception) { emptyList() }
            fun d(r: Resort) = if (l == null) 0f else FloatArray(1).also { android.location.Location.distanceBetween(l.latitude, l.longitude, r.lat, r.lon, it) }[0]
            val favs = SkiData.favs(this)
            val sorted = all.sortedWith(compareBy<Resort>({ it.osmType !in favs }, { if (l == null) 0f else d(it) }, { it.name }))
            main.post {
                lateinit var dlg: android.app.Dialog
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                fun fill(q: String) {
                    list.removeAllViews()
                    val src = if (q.isBlank()) sorted.take(60) else sorted.filter { it.name.lowercase().contains(q.lowercase()) }.take(80)
                    for (r in src) list.addView(Ui.row(this, r.name, listOfNotNull(SkiData.country(r), if (Offline.has(this, r)) "downloaded" else null).joinToString(" · ")).apply {
                        isClickable = true; setOnClickListener { dlg.dismiss(); pick(r) }
                    })
                }
                fill("")
                dlg = Ui.sheet(this, "Choose a resort", android.widget.ScrollView(this).apply { addView(list) }, tall = true, onSearch = { q -> fill(q) })
                dlg.show()
            }
        }
    }

    private fun showAbout(ver: String?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(24)) }
        lateinit var dlg: android.app.Dialog
        box.addView(Ui.button(this, "Check for updates", 0, R.drawable.ic_update) { dlg.dismiss(); Updater.check(this, manual = true) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = px(16) })
        box.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "WHAT'S NEW"; letterSpacing = 0.08f; setPadding(0, 0, 0, px(6)) })
        box.addView(Ui.text(this, 14f, Ui.ON).apply { text = WHATS_NEW.joinToString("\n") { "• $it" }; setLineSpacing(0f, 1.3f) })
        box.addView(Ui.text(this, 13f, MUTED).apply {
            text = "Ski map, conditions and the link to your Suunto watch.\n\nMap data © OpenStreetMap contributors, OpenSkiMap, OpenTopoMap, Esri World Imagery, AWS Terrain Tiles; 3D: MapLibre. Weather: Open-Meteo. " +
                "Lift status: the resorts' own sites, LiftRadar (liftradar.eu, CC BY 4.0), Liftie and skiresort.info. Webcams: skiresort.info."
            setLineSpacing(0f, 1.25f); setPadding(0, px(18), 0, 0)
        })
        box.addView(Ui.button(this, "Geek area", 1, R.drawable.ic_info) { dlg.dismiss(); geekSheet() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(16) })
        dlg = Ui.sheet(this, "SnowSlope-DEV $ver", androidx.core.widget.NestedScrollView(this).apply { addView(box) }); dlg.show()
    }
    /** Latest updates, newest first (keep it short; update with each release). */
    /** About › Geek area: counters and a snapshot of the app, GPS, battery, permissions and storage. Copy = send it to us. */
    private fun geekSheet() {
        Geek.flush(this)
        fun g(k: String) = Geek.get(this, k)
        val hrs = ((System.currentTimeMillis() - Geek.since(this)) / 3_600_000.0).coerceAtLeast(0.01)
        val df = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
        val bm = getSystemService(BATTERY_SERVICE) as android.os.BatteryManager
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        fun perm(p: String) = if (checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED) "yes" else "no"
        fun size(f: java.io.File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { size(it) } ?: 0L) else f.length()
        fun mb(b: Long) = "%.1f MB".format(b / 1048576.0)
        val l = here
        val sections = linkedMapOf(
            "APP" to listOf(
                "Version" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "Android" to "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
                "Phone" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                "Map tiles" to MapStyles.lastCheck,
                "Counting since" to df.format(java.util.Date(Geek.since(this))) + " (%.1f h)".format(hrs),
                "App starts" to "${g("starts")}",
                "Crashes" to "${g("crashes")}" + (g("last_crash").takeIf { it > 0 }?.let { " · last " + df.format(java.util.Date(it)) } ?: ""),
                "Account id" to (Chat.uid()?.take(8)?.let { "$it…" } ?: "not signed in")),
            "GPS" to listOf(
                "Refresh" to "every ${Gps.secs(this)} s" + if (Gps.motionOff(this)) " · off when still" else "",
                "Fixes (background)" to "${g("fix_bg")} · %.0f / h".format(g("fix_bg") / hrs),
                "Fixes (map open)" to "${g("fix_map")} · %.0f / h".format(g("fix_map") / hrs),
                "Switched off when still" to "${g("still_off")}× · %.0f min saved".format(g("still_off_ms") / 60000.0),
                "Last fix" to (l?.let { "±%.0f m · %s · %d s ago".format(it.accuracy, it.provider ?: "?", (System.currentTimeMillis() - it.time) / 1000) } ?: "none yet"),
                "Day tracking" to (if (Tracker.on(this)) (if (Tracker.idle(this)) "on · paused" else "on") else "off")),
            "BATTERY" to listOf(
                "Level" to "${bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" + if (bm.isCharging) " · charging" else "",
                "Battery saver" to if (pm.isPowerSaveMode) "on" else "off",
                "Unrestricted for this app" to if (pm.isIgnoringBatteryOptimizations(packageName)) "yes" else "no (Android may stop it in the background)"),
            "PERMISSIONS" to listOf(
                "Location" to perm(android.Manifest.permission.ACCESS_FINE_LOCATION),
                "Notifications" to if (android.os.Build.VERSION.SDK_INT >= 33) perm(android.Manifest.permission.POST_NOTIFICATIONS) else "yes",
                "Camera" to perm(android.Manifest.permission.CAMERA),
                "Microphone" to perm(android.Manifest.permission.RECORD_AUDIO)),
            "WATCH & CHAT" to listOf(
                "Background service" to if (BridgeService.running) "running · ${g("service_starts")} starts" else "stopped",
                "Watch link" to BridgeService.lastText,
                "Packets to the watch" to "${g("ble_packets")}",
                "Push messages received" to "${g("push")}",
                "Uploads ok / failed" to "${g("uploads_ok")} / ${g("uploads_fail")}",
                "Chats / friends on map" to "${Chat.codes(this).size} / ${Chat.onMap(this, friendList) { it.uid }.size}"),
            "STORAGE" to listOf(
                "App data" to mb(size(filesDir)),
                "Cache (maps, media)" to mb(size(cacheDir)),
                "Map tiles" to mb(size(java.io.File(filesDir, "osmdroid")) + size(java.io.File(cacheDir, "osmdroid")))))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(20)) }
        for ((title, rows) in sections) {
            box.addView(Ui.text(this, 12f, MUTED, 600).apply { text = title; letterSpacing = 0.08f; setPadding(0, px(14), 0, px(4)) })
            for ((k, v) in rows) box.addView(LinearLayout(this).apply {
                setPadding(0, px(3), 0, px(3))
                addView(Ui.text(this@MainActivity, 14f, MUTED).apply { text = k }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.text(this@MainActivity, 14f, Ui.ON, 500).apply { text = v; gravity = Gravity.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.2f))
            })
        }
        val all = sections.entries.joinToString("\n\n") { (t, rows) -> t + "\n" + rows.joinToString("\n") { (k, v) -> "$k: $v" } }
        val lastCrash = CrashLog.last(this)
        box.addView(LinearLayout(this).apply {
            setPadding(0, px(18), 0, 0)
            addView(Ui.button(this@MainActivity, "Copy all", 0, R.drawable.ic_send) {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("geek",
                    all + (lastCrash?.let { "\n\nLAST CRASH\n$it" } ?: "")))
                toast("Copied: paste it to us") })
            addView(View(this@MainActivity), LinearLayout.LayoutParams(px(8), 1))
            addView(Ui.button(this@MainActivity, "Reset counters", 1, R.drawable.ic_remove) { Geek.reset(this@MainActivity); toast("Counters reset") })
        })
        box.addView(LinearLayout(this).apply {   // the Bansko "weather" on the 3D map
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(16), 0, 0)
            addView(Ui.text(this@MainActivity, 16f, Ui.ON, 500).apply { text = "Chobansko" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(Ui.switch(this@MainActivity, getSharedPreferences("ui", 0).getBoolean("chobansko", false)) { v -> getSharedPreferences("ui", 0).edit().putBoolean("chobansko", v).apply() })
        })
        if (lastCrash != null) {
            val crashBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(14), 0, 0) }
            crashBox.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "LAST CRASH · " + lastCrash.substringBefore('\n').removePrefix("SnowSlope-DEV ").uppercase(); letterSpacing = 0.06f })
            crashBox.addView(Ui.text(this, 11f, MUTED).apply { text = lastCrash.substringAfter('\n').take(800); typeface = android.graphics.Typeface.MONOSPACE; setPadding(0, px(6), 0, px(8)) })
            crashBox.addView(LinearLayout(this).apply {
                addView(Ui.button(this@MainActivity, "Copy crash", 0, R.drawable.ic_send) {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("crash", lastCrash)); toast("Copied") })
                addView(View(this@MainActivity), LinearLayout.LayoutParams(px(8), 1))
                addView(Ui.button(this@MainActivity, "Clear", 2, R.drawable.ic_remove) { CrashLog.clear(this@MainActivity); crashBox.visibility = View.GONE; toast("Crash log cleared") })
            })
            crashBox.addView(Ui.text(this, 12f, MUTED).apply { text = "Cleared by itself when you update the app."; setPadding(0, px(6), 0, 0) })
            box.addView(crashBox)
        } else box.addView(Ui.text(this, 13f, MUTED).apply { text = "No crash since this version was installed."; setPadding(0, px(14), 0, 0) })
        Ui.sheet(this, "Geek area", androidx.core.widget.NestedScrollView(this).apply { addView(box) }, tall = true).show()
    }

    private val WHATS_NEW = listOf(
        "0.5.14 · The map no longer turns when you turn the phone (also in navigation: it follows your direction of travel)",
        "0.5.13 · Lifts / slopes list: title uses the resort's own count (same as the summary) and explains grey ones",
        "0.5.12 · My snow day: runs count, time on snow, and today's runs by name with how many times",
        "0.5.11 · My snow day updates live every 10 s while it's open",
        "0.5.10 · Smarter lift / run detection: speed, direction along the cable and climbing; a stopped lift keeps you on it",
        "0.5.9 · My day: a lift that stops halfway is one ride, and a run made of several pieces is one run",
        "0.5.8 · Friends list: distance and how old the position is come first (status under it); old ones say 'N days ago'",
        "0.5.7 · Ski-day tracking and sharing in the background also ignore the rough network location while GPS works",
        "0.5.6 · Steadier position: the dot no longer jumps to the rough network location when GPS drops for a moment",
        "0.5.5 · Map follows your dot until you drag it (my-location button follows again); status bubble no longer flips back and forth",
        "0.5.4 · Layers panel: each icon has its name under it; gusts got their own icon",
        "0.5.3 · Geek area: last crash shows its version and time, with Copy and Clear; an update clears it",
        "0.5.2 · 3D map: tapped run or lift shows its top and bottom height",
        "0.5.1 · Light theme by default, also at night (change it in Settings › Day / night)",
        "0.5.0 · Top tile shows the top height like Base; wind moved next to the temperature",
        "0.4.99 · Setup guide: location, notifications, watch and battery, each with an Allow button (also in Settings › Permissions)",
        "0.4.98 · Tracking in your pocket: GPS wakes again when you move with the screen off; asks to run unrestricted",
        "0.4.97 · Your dot stays blue when you stand still (it turned grey after a minute without moving)",
        "0.4.96 · Navigation re-routes when you leave the planned runs, and moves on when you pass a turn",
        "0.4.95 · Fixed a crash when returning to the app (Android refused to start the background service)",
        "0.4.94 · Fixed a crash when joining a group with an empty code; crash notice says where to find the log",
        "0.4.93 · Layers panel: icons instead of words, clear ‹ › buttons",
        "0.4.92 · Layers panel: ‹ and › arrows show there is more to scroll either way",
        "0.4.91 · Layers button: map chip cycles Satellite, Topo, OpenStreetMap; weather chips scroll (› shows more)",
        "0.4.90 · Friend arrows turn with the map when you rotate it",
        "0.4.89 · Picked run or lift: brighter yellow with a dark edge, easy to see on Topo",
        "0.4.88 · Lifts stand out more on the map: thicker, white-edged and drawn over the runs (2D and 3D)",
        "0.4.86 · 3D map: tapping a run or lift shows a small card, so you can still move, turn and zoom the map",
        "0.4.85 · 3D map: the run or lift you tap glows yellow",
        "0.4.84 · Offline maps: retries busy map servers, Update gets only missing pieces",
        "0.4.83 · Offline maps (Settings): download your resort or any other, 2D and 3D, for no signal",
        "0.4.82 · Map colours: real preview of each map at your spot, and which map service it uses",
        "0.4.81 · Performance increase",
        "0.4.80 · Performance increase",
        "0.4.79 · Mapbox removed: 2D map uses the same free maps as 3D (Topo is the new default, Satellite, OSM styles); smaller app",
        "0.4.78 · New free 3D map (MapLibre, no Mapbox account): terrain, Topo/Streets/Satellite, pistes, route, friends, falling snow",
        "0.4.77 · Weather strip retries when the forecast service is busy; terrain heights asked for far fewer points",
        "0.4.76 · Map tiles kept for a month (fewer downloads); if Mapbox refuses tiles the map switches to OpenStreetMap and says why",
        "0.4.75 · Route card: small arrow (navigate) and ✕ (cancel) buttons, 3 steps shown; while navigating it stays folded, ▴ opens it",
        "0.4.74 · Simpler route: one compact card (where to, next step, Navigate, Cancel; tap for all steps, ▾ folds it); hidden while navigating; no route lines in the top card",
        "0.4.73 · Route drawn in violet with a glow, so it stands out from blue runs (2D and 3D)",
        "0.4.72 · Tapping the route card opens all the steps",
        "0.4.71 · Route card: Navigate and Cancel route buttons",
        "0.4.70 · 3D map: tap a run or lift to route there; search grouped into lifts, runs and places",
        "0.4.69 · Routing from town tries the next lifts until one leads there; the first lift is step 1",
        "0.4.68 · Routing finds a way when the map has small gaps (falls back to a longer walk) and turns round runs mapped uphill",
        "0.4.67 · 3D map: 🔍 search lifts, runs and places, route there, route card with the steps",
        "0.4.66 · 🔍 in the conditions bar searches lifts, runs and places; places download by themselves; route card with the steps",
        "0.4.65 · Places search in the resort (☰ › Places): huts, food, rental, parking, toilets, first aid; route there",
        "0.4.64 · Ski routing: down the runs, up the lifts, short walks only, open lifts first; numbered directions (tap the route line), route zooms into view",
        "0.4.63 · Updates and world maps now download from snowslope-dev.web.app",
        "0.4.62 · About › Geek area: GPS fixes, crashes, battery, permissions, storage (Copy all)",
        "0.4.61 · Lifts / slopes lists: no explanation text, straight to the list",
        "0.4.60 · Chat: steady recording bar; hold a photo, video or voice message to edit / delete / react",
        "0.4.59 · Chat: hold your message to edit or delete it; voice messages with a waveform",
        "0.4.58 · Fix: voice messages failed to start recording",
        "0.4.57 · Bottom bar: Weather first, Pin where Weather was; demo days removed from My snow day",
        "0.4.56 · Chat: voice messages (hold the mic, slide left to cancel)",
        "0.4.55 · Compact 5-day weather under the conditions (tap = that day in Weather); dark navigation buttons in day mode",
        "0.4.54 · Removed the extra 🔍 on the resort card (search is in the lifts / runs lists)",
        "0.4.53 · Friends: Hide all / Show all next to Find friends",
        "0.4.52 · Friends: distance slider for who shows on the map (default 40 km … any)",
        "0.4.51 · 🔍 with no resort nearby searches ski resorts",
        "0.4.50 · GPS slider: any refresh from 1 to 60 s",
        "0.4.49 · Settings › GPS & battery: refresh slider, GPS off when the phone is still",
        "0.4.48 · Lifts/runs lists highlight like search; highlight drawn under the slope",
        "0.4.47 · Your route shows on the 3D map too",
        "0.4.46 · The run or lift you pick (search or tap) is highlighted on the 2D and 3D maps",
        "0.4.45 · One button style everywhere (icon + text); no caption on photos, videos and GIFs",
        "0.4.44 · Friend eye and group eye: a person shows if either is on",
        "0.4.43 · New send arrow and round save button for photos and videos",
        "0.4.42 · Camera: check your photo or video first, Retake or Send",
        "0.4.41 · Friends: eye button hides or shows one person on your map",
        "0.4.40 · Chat: clearer message when a video or GIF can't be sent",
        "0.4.39 · Chat: camera and GIF buttons right in the message bar",
        "0.4.38 · Chat videos play inside the app",
        "0.4.37 · Chat: new camera screen (photo/video, recent gallery, pick several) and upload progress",
        "0.4.36 · Chat: GIF library with search and categories (like WhatsApp)",
        "0.4.35 · Photos, videos and GIFs show their picture in notifications and chat toasts",
        "0.4.34 · Chat: send videos and GIFs (+ button: Photo or video, GIF, record a video)",
        "0.4.33 · 3D map snows only when it's really snowing at the resort",
        "0.4.32 · Hide friends on the map (Settings); save chat pictures to your gallery",
        "0.4.31 · Faster when no resort is nearby (no slow online search)",
        "0.4.30 · Chat: send pictures from the gallery or the camera (+ button)",
        "0.4.29 · New friends and groups see your position right away",
        "0.4.28 · Chat: links open in your browser, with a preview card",
        "0.4.27 · Weather: 14-day forecast and graphs in one place (bottom bar)",
        "0.4.26 · Friends on the map: each friend's status",
        "0.4.25 · Exit explains what stops (watch link, sharing, day tracking)",
        "0.4.24 · Settings: Mute notifications for all chats; clearer About and update icons",
        "0.4.22 · Navigation banner: black Exit button, white text",
        "0.4.21 · No internet: route on the slopes still works, Retry and auto-retry for the way there",
        "0.4.20 · Profile in Settings: photo, name, ski or snowboard, status",
        "My snow day: 7-day history, tap a day for top runs and time on slopes / lifts",
        "Track my snow day with pause and autopause",
        "14-day forecast as a sideways table: AM / PM / night, wind, feels-like, freezing level",
        "3D map: open / closed runs and lifts, falling snow",
        "Big resorts load gradually (no more freezing)",
        "Top / bottom height on every run and lift",
        "Search in the Lifts and Slopes lists",
        "Pins list: hold Pin, remove one by one; I'm here pin shown on your map",
        "Day / night theme, snowboarder icon for boarders")

    /** Camera button + map marker when the resort has a webcam page. */
    private fun findWebcams(m: ResortMap) {
        camUrl = null; camBtn.visibility = View.GONE
        camMarker?.let { map.overlays.remove(it) }; camMarker = null
        io.execute {
            // the resort's own website first (its webcam page), else skiresort.info
            val url = try { officialWebcams(m.resort) } catch (e: Exception) { null } ?: try { SkiresortInfo.webcams(m.resort) } catch (e: Exception) { null }
            main.post {
                if (url == null || resort?.resort != m.resort) return@post
                camUrl = url; camBtn.visibility = View.VISIBLE
                camMarker = Marker(map).apply {
                    position = GeoPoint(m.resort.lat, m.resort.lon); title = "Webcams"
                    icon = android.graphics.drawable.BitmapDrawable(resources, camBitmap())
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    setOnMarkerClickListener { _, _ -> openWebcams(); true }
                }
                map.overlays.add(camMarker); map.invalidate()
            }
        }
    }

    /** Webcam page linked from the resort's official website (home page links like "Webcams", "Камери", "Kameras"), cached per resort. */
    private fun officialWebcams(r: Resort): String? {
        val cp = getSharedPreferences("webcams", 0)
        cp.getString(r.osmType, null)?.let { return it.ifBlank { null } }
        val site = SkiData.website(r) ?: return null
        val html = Http.get(site).take(400_000)
        val a = Regex("<a\\s[^>]*href\\s*=\\s*[\"']([^\"'#]+)[\"'][^>]*>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val keys = listOf("webcam", "web-cam", "livecam", "live-cam", "camera", "kamera", "камер", "уеб камер", "cams")
        val hit = a.findAll(html).firstOrNull { m ->
            val h = m.groupValues[1].lowercase(); val t = m.groupValues[2].replace(Regex("<[^>]+>"), " ").lowercase()
            keys.any { h.contains(it) || t.contains(it) } && !h.startsWith("mailto:") && !h.startsWith("javascript:")
        }?.groupValues?.get(1)
        val url = hit?.let { try { java.net.URI(site).resolve(it.trim()).toString() } catch (e: Exception) { null } }
        cp.edit().putString(r.osmType, url ?: "").apply()
        return url
    }

    private fun camBitmap(): android.graphics.Bitmap {
        val n = px(40); val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawCircle(n / 2f, n / 2f, n / 2f - 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        c.drawCircle(n / 2f, n / 2f, n / 2f - 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT; style = Paint.Style.STROKE; strokeWidth = px(2).toFloat() })
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = n * 0.5f; textAlign = Paint.Align.CENTER }
        c.drawText("📷", n / 2f, n / 2f - (tp.descent() + tp.ascent()) / 2, tp)
        return b
    }

    private fun openWebcams() {
        val m = resort ?: return
        camUrl?.let { u -> try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) } catch (e: Exception) { toast("No browser found") } } ?: openWebcams(m.resort)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        setupFill?.invoke()
        setupNextSoon()
        autoLink()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocation()
        else where.text = "SnowSlope-DEV needs location permission."
    }

    // Back: closes navigation / the log first; then press back twice to get the exit prompt
    private var backAt = 0L
    @Deprecated("Activity back handling")
    override fun onBackPressed() {
        when {
            navOn -> stopNav(true)
            ::pinUi.isInitialized && pinUi.visibility == View.VISIBLE -> pinMode(false)
            ::logPanel.isInitialized && logPanel.visibility == View.VISIBLE -> logPanel.visibility = View.GONE
            System.currentTimeMillis() - backAt < 2000 -> { backAt = 0; confirmExit() }
            else -> { backAt = System.currentTimeMillis(); toast("Press back again to exit") }
        }
    }

    /** Exit: stops the watch link and background chat listener and closes the app (push notifications still arrive). */
    private fun confirmExit() {
        Ui.confirm(this, "Exit SnowSlope-DEV?", "The watch link, location sharing and My snow day tracking stop until you open the app again. Chat notifications still arrive (use Mute notifications to stop them).", "Exit", danger = true) { exitApp() }
    }
    private fun exitApp() {
        if (navOn) stopNav(false)
        if (BridgeService.running) BridgeService.stop(this)
        try { stopService(Intent(this, MessageService::class.java)) } catch (_: Exception) {}
        finishAndRemoveTask()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); handleMeetIntent(intent)
    }

    private fun handleMeetIntent(i: Intent?) {
        i?.getStringExtra("pickMeet")?.let { pickMeetFor = it; i.removeExtra("pickMeet"); toast("Press and hold the map where to meet") }
        i?.getStringExtra("meet")?.let { focusMeet = it; i.removeExtra("meet"); meets.firstOrNull { m -> m.code == it }?.let { m -> focusMeet = null; routeToMeet(m.lat, m.lon, "📍 " + m.group) } }
        if (i?.hasExtra("routeLat") == true) {
            pendingRoute = Triple(i.getDoubleExtra("routeLat", 0.0), i.getDoubleExtra("routeLon", 0.0), i.getStringExtra("routeName") ?: "Meeting point")
            i.removeExtra("routeLat"); i.removeExtra("routeLon"); runPendingRoute()
        }
    }

    private var pendingRoute: Triple<Double, Double, String>? = null
    /** Route to a meeting point (waits for the first GPS fix). */
    private fun runPendingRoute() {
        val r = pendingRoute ?: return
        if (here == null) { toast("Waiting for GPS, then the route to the meeting point"); return }
        pendingRoute = null; routeToMeet(r.first, r.second, r.third)
    }
    private fun routeToMeet(lat: Double, lon: Double, name: String) {
        focusOn(lat, lon)
        if (here == null) { pendingRoute = Triple(lat, lon, name); return }
        routeToFriend(Chat.Friend("meet", name, lat, lon, System.currentTimeMillis(), ""))
        followUid = null   // a meeting point doesn't move
    }

    // --- Pin: a cursor in the middle of the map; pan to the spot, then "I'm here" or a meeting point ---
    private lateinit var pinUi: FrameLayout
    private lateinit var syncBtn: TextView
    private fun buildPinUi() = FrameLayout(this).apply {
        visibility = View.GONE
        addView(Ui.icon(this@MainActivity, R.drawable.ic_pin, Color.rgb(239, 68, 68)).apply { elevation = px(4).toFloat() },
            FrameLayout.LayoutParams(px(44), px(44), Gravity.CENTER).apply { bottomMargin = px(44) })   // tip of the pin on the centre
        addView(View(this@MainActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK); setStroke(px(2), Color.WHITE) } },
            FrameLayout.LayoutParams(px(8), px(8), Gravity.CENTER))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 24f); setPadding(px(16), px(12), px(16), px(12)); elevation = px(8).toFloat()
            addView(Ui.text(this@MainActivity, 13f, MUTED).apply { text = "Move the map to put the pin on the spot" ; setPadding(0, 0, 0, px(8)) })
            addView(LinearLayout(this@MainActivity).apply {
                addView(Ui.button(this@MainActivity, "I'm here", 0, R.drawable.ic_pin) { imHere() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
                addView(Ui.button(this@MainActivity, "Meet here", 1) { val c = map.mapCenter; pinMode(false); meetSheet(GeoPoint(c.latitude, c.longitude)) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            addView(Ui.button(this@MainActivity, "Cancel", 3) { pinMode(false) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(px(12), 0, px(12), px(16)) })
    }
    private fun pinMode(on: Boolean) {
        if (on && Chat.codes(this).isEmpty()) { toast("Join a group or start a chat to share a pin"); return }
        pinUi.visibility = if (on) View.VISIBLE else View.GONE
        if (on) hideTopCard()
    }
    private fun imHere() {
        if (!Chat.sharing(this)) { toast("Location sharing is off (Chat › your card)"); return }
        if (Chat.visibleCodes(this).isEmpty()) { toast("All your groups are hidden from the map: show one to share a pin"); return }
        val c = map.mapCenter
        val f = Ui.field(this, "Note (optional), e.g. At the chairlift top")
        Ui.ask(this, "📍 I'm here", "Friends see you at the pin instead of your GPS position for 30 minutes.", "Share", content = f) {
            pinMode(false)
            if (!Chat.hasName(this)) { Chat.needName(this); return@ask true }
            Chat.signIn(this) { uid -> if (uid != null) Chat.postManual(this, c.latitude, c.longitude, f.text.toString().trim().ifBlank { autoName(c.latitude, c.longitude, "I'm here") }) }
            toast(if (online()) "Friends now see you at the pin" else "Saved · it goes out when there's signal"); renderSync(); drawMeets(); true
        }
    }
    private fun online(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }
    /** Send my position now and reload friends; without signal it is queued and goes out when there is one. */
    private fun syncNow() {
        val l = here ?: run { toast("Waiting for GPS"); return }
        if (!Chat.sharing(this)) { toast("Location sharing is off (Chat › your card)"); return }
        if (!Chat.hasName(this)) { Chat.needName(this); return }
        Chat.clearManual(this)
        lastPosPost = System.currentTimeMillis(); lastPosAt = l
        Chat.signIn(this) { uid -> if (uid != null) Chat.postPosition(this, l.latitude, l.longitude, current?.name ?: (resort?.resort?.name ?: ""), myStatusLine(l)) }
        showFriends()
        toast(if (online()) "Location sent · friends reloaded" else "No signal: it goes out when there's signal")
        renderSync()
    }
    private fun renderSync() {
        if (!::syncBtn.isInitialized) return
        val t = Chat.posSentAt(this)
        val m = if (t == 0L) -1L else (System.currentTimeMillis() - t) / 60_000L
        syncBtn.text = "⟳\n" + when { m < 0 -> "–"; !online() -> "off"; m < 1 -> "now"; m < 60 -> "${m}m"; else -> "${m / 60}h" }
    }

    /** Name for a pin left without one: the run or lift it's on ("At Banderitsa 1"), else "Meet 14:20". */
    private fun autoName(lat: Double, lon: Double, what: String): String {
        val e = resort?.let { SkiData.locate(it, lat, lon, null, 150.0) }
        if (e != null && e.name.isNotBlank()) return (if (e.isLift) "At lift " else "At run ") + e.name.trim()
        // off the slopes: something silly
        return OFF_PISTE.random()
    }
    private val OFF_PISTE = listOf(
        "Just hit a tree 🌲", "Negotiating with a goat 🐐", "Found a shortcut (it wasn't)", "Hugging a pine 🌲", "Snow angel in progress",
        "Interviewing a squirrel 🐿️", "Off piste, on purpose (no)", "Waiting for the St Bernard 🐕", "Making friends with a snowdrift",
        "Taking the scenic route", "Yeti spotted 🦶", "Powder day, face first", "Gone looking for après-ski 🍺", "Following the fox 🦊",
        "Pretending this was the plan", "Ski school dropout", "Somewhere in Narnia", "Mid-air, back soon",
        "Teaching a snowman to ski ⛄", "Hot chocolate emergency ☕", "My skis went left, I went right", "Asking a cow for directions 🐄",
        "Practising my yodel 🎶", "Building an igloo, RSVP", "Selfie with a marmot", "Officially a mountain goat now")

    /** All meeting points in one list: look, route, or remove one by one (moderators of that group). */
    private fun meetsSheet() {
        val mine = Chat.manualPin(this)
        if (meets.isEmpty() && mine == null) { toast("No pins yet. Tap Pin to set one."); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        lateinit var dlg: android.app.Dialog
        val now = System.currentTimeMillis()
        if (mine != null) box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(16), px(6), px(8), px(6))
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                isClickable = true; setOnClickListener { dlg.dismiss(); focusOn(mine.first, mine.second) }
                addView(Ui.text(this@MainActivity, 15f, Ui.ON, 600).apply { text = "📍 I'm here (you)" })
                addView(Ui.text(this@MainActivity, 12f, MUTED).apply { text = mine.third + " · until " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(Chat.manualUntil(this@MainActivity))) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(Ui.iconButton(this@MainActivity, R.drawable.ic_close, Ui.DANGER) {
                Ui.confirm(this@MainActivity, "Remove your I'm here pin?", "Friends see your GPS position again.", "Remove", danger = true) {
                    Chat.clearManual(this@MainActivity); syncNow(); drawMeets(); dlg.dismiss() }
            })
        })
        for (m in meets.sortedByDescending { it.ts }) {
            val dist = here?.let { val d = distanceM(it.latitude, it.longitude, m.lat, m.lon); if (d >= 1000) "%.1f km".format(d / 1000) else "${(d / 10).toInt() * 10} m" }
            val age = ((now - m.ts) / 60_000L).let { if (it < 60) "$it min ago" else "${it / 60} h ago" }
            box.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(px(16), px(6), px(8), px(6))
                addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                    isClickable = true; setOnClickListener { dlg.dismiss(); focusOn(m.lat, m.lon) }
                    addView(Ui.text(this@MainActivity, 15f, Ui.ON, 600).apply { text = "📍 " + m.group })
                    addView(Ui.text(this@MainActivity, 12f, MUTED).apply { text = listOfNotNull(m.note.ifBlank { null }, dist, "by ${m.by}", age).joinToString(" · ") })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.iconButton(this@MainActivity, R.drawable.ic_route, Ui.PRIMARY) { dlg.dismiss(); routeToMeet(m.lat, m.lon, "📍 " + m.group) })
                addView(Ui.iconButton(this@MainActivity, R.drawable.ic_close, Ui.DANGER) {
                    Ui.confirm(this@MainActivity, "Remove this meeting point?", "${m.group}: everyone in the group stops seeing it.", "Remove", danger = true) {
                        Chat.clearMeet(this@MainActivity, m.code) { err -> toast(when { err == null -> "Meeting point removed"; err.contains("PERMISSION") -> "Only the group's moderators can remove it"; else -> "Couldn't remove: $err" }) }
                        dlg.dismiss()
                    }
                })
            })
        }
        dlg = Ui.sheet(this, "Pins", android.widget.ScrollView(this).apply { addView(box) }, tall = meets.size > 3); dlg.show()
    }

    /** Long-press on the map: pick the group (moderators only) and an optional note. */
    private fun meetSheet(p: GeoPoint) {
        val groups = Chat.codes(this).filter { Chat.dmPeer(this, it) == null }
        if (groups.isEmpty()) { toast("Meeting points are for groups: create or join one in Chat"); return }
        val only = pickMeetFor?.takeIf { it in groups }
        fun ask(c: String) {
            val f = Ui.field(this, "Note (optional), e.g. Lunch at the hut")
            Ui.ask(this, "📍 Meet here · ${Chat.cachedName(this, c)}", "Everyone in the group gets a notification and can get a route to it.", "Set", content = f,
                onCancel = { pickMeetFor = null }) {
                pickMeetFor = null
                Chat.setMeet(this, c, p.latitude, p.longitude, f.text.toString().trim().ifBlank { autoName(p.latitude, p.longitude, "Meet") }) { err ->
                    toast(if (err == null) "Meeting point set. Everyone gets a notification." else if (err.contains("PERMISSION")) "Only the group's moderators can set the meeting point" else "Couldn't set it: $err")
                }; true
            }
        }
        if (only != null) { ask(only); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        lateinit var dlg: android.app.Dialog
        for (c in groups) box.addView(Ui.row(this, Chat.cachedName(this, c), "Moderators only", Ui.groupAvatar(this, c, 40)).apply {
            isClickable = true; setOnClickListener { dlg.dismiss(); ask(c) } })
        dlg = Ui.sheet(this, "📍 Meet here", android.widget.ScrollView(this).apply { addView(box) }); dlg.show()
    }

    private fun drawMeets() {
        if (isFinishing || isDestroyed || map.repository == null) return
        meetMarkers.forEach { map.overlays.remove(it) }; meetMarkers.clear()
        Chat.manualPin(this)?.let { (la, lo, note) -> meetMarkers += Marker(map).apply {
            position = GeoPoint(la, lo); setInfoWindow(null)
            icon = android.graphics.drawable.BitmapDrawable(resources, meetPin(Chat.Meet("", "I'm here", la, lo, note, "", 0L))); setAnchor(0.5f, 1f)
            setOnMarkerClickListener { _, _ ->
                Ui.confirm(this@MainActivity, "📍 I'm here", "Friends see you here until " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(Chat.manualUntil(this@MainActivity))) + ". Go back to your GPS position now?", "Use GPS") { syncNow(); drawMeets() }; true }
        } }
        for (m in meets) meetMarkers += Marker(map).apply {
            position = GeoPoint(m.lat, m.lon); setInfoWindow(null)
            icon = android.graphics.drawable.BitmapDrawable(resources, meetPin(m)); setAnchor(0.5f, 1f)
            setOnMarkerClickListener { _, _ ->
                focusOn(m.lat, m.lon)
                val box = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
                lateinit var dlg: android.app.Dialog
                val far = here?.let { "%.1f km away".format(distanceM(it.latitude, it.longitude, m.lat, m.lon) / 1000) }
                box.addView(Ui.text(this@MainActivity, 14f, MUTED).apply {
                    text = listOf(m.note, if (m.by.isNotBlank()) "Set by ${m.by} · " + ago(System.currentTimeMillis() - m.ts) else "", far ?: "").filter { it.isNotBlank() }.joinToString("\n")
                    setPadding(px(24), 0, px(24), px(8)); setLineSpacing(0f, 1.2f) })
                box.addView(actionRow(R.drawable.ic_route, "Route to the meeting point", null) { dlg.dismiss(); routeToMeet(m.lat, m.lon, "📍 " + m.group) })
                box.addView(actionRow(R.drawable.ic_remove, "Remove meeting point", "Moderators only · the group gets a message", tint = Ui.DANGER) {
                    dlg.dismiss()
                    Chat.clearMeet(this@MainActivity, m.code) { err -> toast(when { err == null -> "Meeting point removed"; err.contains("PERMISSION") -> "Only the group's moderators can remove it"; else -> "Couldn't remove: $err" }) }
                })
                dlg = Ui.sheet(this@MainActivity, "📍 Meet here · ${m.group}", box); dlg.show(); true
            }
        }
        map.overlays.addAll(meetMarkers); me?.let { map.overlays.remove(it); map.overlays.add(it) }
        focusMeet?.let { c -> meets.firstOrNull { it.code == c }?.let { focusMeet = null; focusOn(it.lat, it.lon) } }
        map.invalidate(); pushMeet()
    }

    /** Red pin with the group name (and note) under it. */
    private fun meetPin(m: Chat.Meet): android.graphics.Bitmap {
        val label = (m.group + if (m.note.isNotBlank()) " · " + m.note else "").take(32)
        val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * dp; color = Color.WHITE; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val w = maxOf(tp.measureText(label) + 16 * dp, 36 * dp).toInt(); val h = (58 * dp).toInt()
        val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888); val cv = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val cx = w / 2f
        p.color = Color.argb(220, 20, 24, 32); cv.drawRoundRect(0f, 0f, w.toFloat(), 22 * dp, 11 * dp, 11 * dp, p)
        cv.drawText(label, (w - tp.measureText(label)) / 2, 15.5f * dp, tp)
        p.color = Color.rgb(239, 68, 68); cv.drawCircle(cx, 36 * dp, 11 * dp, p)
        val path = android.graphics.Path().apply { moveTo(cx - 8 * dp, 42 * dp); lineTo(cx + 8 * dp, 42 * dp); lineTo(cx, h.toFloat()); close() }
        cv.drawPath(path, p)
        p.color = Color.WHITE; cv.drawCircle(cx, 36 * dp, 4.5f * dp, p)
        return b
    }

    /** Nearest meeting point to the watch (type 12), else none. */
    private fun pushMeet() {
        val l = here
        val m = meets.maxByOrNull { it.ts }
        val pk = if (m == null || l == null) Packets.meet(-1, 0.0, "")
                 else { val r = FloatArray(2); Location.distanceBetween(l.latitude, l.longitude, m.lat, m.lon, r); Packets.meet(r[0].toInt(), r[1].toDouble(), m.group) }
        if (!pk.contentEquals(BridgeService.meet)) { BridgeService.meet = pk; BridgeService.pushMeet() }
    }

    override fun onResume() {
        super.onResume(); map.onResume()
        setupFill?.invoke(); setupNextSoon()   // back from a settings screen of the setup guide
        BridgeService.listener = { _ -> runOnUiThread { renderLink() } }
        visible = true; showFriends(); listenChat()
        Avatars.attach(this); Avatars.watchGroups(this, Chat.codes(this))
        // greet: ask for a name once per app start until there is one (after a moment, so the map shows first)
        if (!askedName && !Chat.hasName(this)) { askedName = true; main.postDelayed({ if (visible && !isFinishing && !Chat.hasName(this)) Chat.needName(this) }, 1500) }
        Chat.showShareTips(this)
        wx.paused = false; map.invalidate()
        main.removeCallbacks(minuteTick); main.postDelayed(minuteTick, 60_000)
        Updater.check(this)
        updateCompass()
        // GPS only while the map is on screen (the watch link service keeps its own, slower when far from resorts)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocation()
        resort?.let { m -> if (cond?.info?.resort != m.resort || System.currentTimeMillis() - (cond?.fetchedAtMs ?: 0) > 30 * 60_000L) loadConditions(m) }
        renderLink()
        main.removeCallbacks(ageTick); main.postDelayed(ageTick, 60_000L)
        autoLink()
        if (Ui.wantDay(this) != Ui.day) { recreate(); return }   // Auto: sunrise / sunset passed
    }
    /** Keeps "Updated X min ago" current while the screen is open. */
    private val ageTick = object : Runnable { override fun run() { if (visible) { renderLink(); renderSync(); main.postDelayed(this, 60_000L) } } }
    override fun onPause() {
        visible = false; wx.paused = true; BridgeService.listener = null; friendsRegs.forEach { it.remove() }; friendsRegs = emptyList(); meetRegs.forEach { it.remove() }; meetRegs = emptyList(); msgRegs.forEach { it.remove() }; msgRegs = emptyList()
        updateCompass()
        (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
        map.onPause(); super.onPause()
    }

    // --- status bubble on your dot ---
    private val onPiste = OnPiste()   // run / lift detection from speed, course and climb, not only the nearest line
    private var stLast: Element? = null; private var stLastAt = 0L
    private fun myStatusLine(l: Location?): String {
        // a GPS fix that briefly misses the run/lift must not flip the bubble to a generic line: keep the last one for 90 s
        val now = System.currentTimeMillis()
        val c = current?.also { stLast = it; stLastAt = now } ?: stLast?.takeIf { now - stLastAt < 90_000 }
        val run = if (c != null && !c.isLift) c.name.ifBlank { (if (c.kind.isBlank()) "a" else (if (c.kind.first().lowercaseChar() in "aeiou") "an " else "a ") + c.kind) + " run" } else null
        return Chat.statusLine(this, if (c?.isLift == true) c.name.ifBlank { "the lift" } else null, run, l?.speed ?: 0f)
    }

    /** Profile: photo, name, ski or snowboard, status bubble. */
    private fun profileSheet() {
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        fun go(f: () -> Unit) = { dlg.dismiss(); f() }
        val av = Ui.avatar(this, Chat.myName(this), 88, Chat.uid())
        box.addView(FrameLayout(this).apply {
            addView(av, FrameLayout.LayoutParams(px(88), px(88), Gravity.CENTER))
            isClickable = true; setOnClickListener { dlg.dismiss(); pickMyPhoto() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, px(96)))
        box.addView(Ui.text(this, 12f, MUTED).apply { text = "Tap the photo to change it"; gravity = Gravity.CENTER; setPadding(0, px(4), 0, px(12)) })
        box.addView(actionRow(R.drawable.ic_send, "Name", if (Chat.hasName(this)) Chat.myName(this) else "Not set") { go {
            val f = Ui.field(this, "Your name", if (Chat.hasName(this)) Chat.myName(this) else "").apply { filters = arrayOf(android.text.InputFilter.LengthFilter(30)) }
            Ui.ask(this, "Your name", "Friends see it on the map, next to your messages, and when they search for you.", "Save", content = f) {
                val n = f.text.toString().trim(); if (n.isEmpty()) { toast("Enter a name"); false } else { Chat.setName(this, n); toast("You're now $n"); true }
            }
        }() })
        // ski or snowboard: saved at once; the My snow day icon follows
        val ski = Ui.text(this, 14f, Ui.ON, 600); val snb = Ui.text(this, 14f, Ui.ON, 600)
        fun paint() { val b = Chat.snowboard(this)
            for ((v, on) in listOf(ski to !b, snb to b)) { v.background = round(if (on) Ui.PRIMARY_C else Ui.SURFACE_TOP, 18f); v.setTextColor(if (on) Ui.ON_PRIMARY_C else Ui.ON) } }
        ski.apply { text = "⛷️  Ski"; gravity = Gravity.CENTER; setPadding(px(14), px(10), px(14), px(10)); setOnClickListener { Chat.setSnowboard(this@MainActivity, false); paint(); sportChanged = true } }
        snb.apply { text = "🏂  Snowboard"; gravity = Gravity.CENTER; setPadding(px(14), px(10), px(14), px(10)); setOnClickListener { Chat.setSnowboard(this@MainActivity, true); paint(); sportChanged = true } }
        paint()
        box.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "I RIDE"; letterSpacing = 0.08f; setPadding(px(24), px(12), px(24), px(8)) })
        box.addView(LinearLayout(this).apply { setPadding(px(24), 0, px(24), px(8))
            addView(ski, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) }); addView(snb, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) })
        box.addView(actionRow(R.drawable.ic_chat, "Status bubble", Chat.myStatus(this).ifBlank { "Auto" }) { go { editStatus() }() })
        box.addView(actionRow(R.drawable.ic_eye, "Share my location", if (Chat.sharing(this)) "On · friends in your groups see you" else "Off") { go {
            Chat.setSharing(this, !Chat.sharing(this)); toast(if (Chat.sharing(this)) "Sharing your location" else "Location sharing off"); BridgeService.sync(this) }() })
        box.addView(actionRow(R.drawable.ic_chat, "Account, groups and Google sign-in", null) { go { startActivity(Intent(this, ChatActivity::class.java)) }() })
        dlg = Ui.sheet(this, "Profile", androidx.core.widget.NestedScrollView(this).apply { addView(box) })
        dlg.setOnDismissListener { if (sportChanged) { sportChanged = false; recreate() } }   // bottom-bar icon follows ski / snowboard
        dlg.show()
    }
    private var sportChanged = false
    private fun pickMyPhoto() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(Intent.createChooser(i, "Your photo"), 77) } catch (e: Exception) { toast("No photo picker on this phone") }
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 77 || resultCode != RESULT_OK || uri == null) return
        Chat.signIn(this) { _ -> Avatars.setMine(this, uri) { err -> toast(err ?: "Photo updated") } }
    }

    private fun editStatus() {
        val field = Ui.field(this, "What's on your mind?", Chat.myStatus(this)).apply { filters = arrayOf(android.text.InputFilter.LengthFilter(60)) }
        var board = Chat.snowboard(this)
        val ski = Ui.text(this, 14f, Ui.ON, 600); val snb = Ui.text(this, 14f, Ui.ON, 600)
        fun paint() {
            for ((v, on) in listOf(ski to !board, snb to board)) { v.background = round(if (on) Ui.PRIMARY_C else Ui.SURFACE_TOP, 18f); v.setTextColor(if (on) Ui.ON_PRIMARY_C else Ui.ON) }
        }
        ski.apply { text = "⛷️  Ski"; gravity = Gravity.CENTER; setPadding(px(14), px(10), px(14), px(10)); setOnClickListener { board = false; paint() } }
        snb.apply { text = "🏂  Snowboard"; gravity = Gravity.CENTER; setPadding(px(14), px(10), px(14), px(10)); setOnClickListener { board = true; paint() } }
        paint()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(this@MainActivity, 13f, MUTED).apply { text = "Shown in a bubble over your dot, for you and your friends. Leave it empty for fun automatic lines." ; setPadding(0, 0, 0, px(12)) })
            addView(field)
            addView(Ui.label(this@MainActivity, "I ride"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(16); bottomMargin = px(8) })
            addView(LinearLayout(this@MainActivity).apply {
                addView(ski, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) }); addView(snb, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
        }
        val done = {
            Chat.setSnowboard(this, board); lastPosPost = 0L
            me?.status = myStatusLine(here); map.invalidate()
            here?.let { Chat.postPosition(this, it.latitude, it.longitude, current?.name ?: (resort?.resort?.name ?: ""), myStatusLine(it)) }
        }
        Ui.ask(this, "Your status", null, "Save", content = col, neutral = "Auto", onNeutral = { Chat.setStatus(this, ""); done() }) {
            Chat.setStatus(this, field.text.toString()); done(); true
        }
    }

    // --- weather on the map ---
    private var wxOpen = false
    private lateinit var wxMore: TextView
    private lateinit var wxRow: View
    /** First chip: the map itself, cycles Satellite -> Topo -> OpenStreetMap. */
    private val MAP_CYCLE = listOf("satellite", "topo", "osm-classic")
    /** Chip = big icon over a small word, so similar icons (wind / gusts) are easy to tell apart. */
    private fun chip(icon: String, word: String): CharSequence = android.text.SpannableString("$icon\n$word").apply {
        setSpan(android.text.style.RelativeSizeSpan(0.5f), icon.length + 1, length, 0)
    }
    private fun mapChipText() = when (MapStyles.chosen(this).id) { "satellite" -> chip("🛰", "Satellite"); "topo" -> chip("⛰", "Topo"); else -> chip("🗺", "OSM") }
    private fun mapName() = when (MapStyles.chosen(this).id) { "satellite" -> "Satellite"; "topo" -> "Topo"; "osm-classic" -> "OpenStreetMap"; else -> MapStyles.chosen(this).title }
    private fun wxIcon(l: WeatherLayer.Layer) = when (l) { WeatherLayer.Layer.WIND -> "💨"; WeatherLayer.Layer.GUST -> "🌪"; WeatherLayer.Layer.TEMP -> "🌡"; WeatherLayer.Layer.SNOW -> "❄"; WeatherLayer.Layer.RAIN -> "🌧"; WeatherLayer.Layer.CLOUD -> "☁" }
    private fun buildWxPanel() {
        wxChips = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        wxChips.addView(Ui.text(this, 13f, Ui.ON, 600).apply {
            text = mapChipText(); tag = "map"; textSize = 20f; gravity = Gravity.CENTER; setLineSpacing(0f, 0.85f); setPadding(px(10), px(4), px(10), px(4)); contentDescription = "Map"
            isClickable = true
            setOnClickListener {
                val i = MAP_CYCLE.indexOf(MapStyles.chosen(this@MainActivity).id)
                MapStyles.setCurrent(this@MainActivity, MAP_CYCLE[(i + 1) % MAP_CYCLE.size]); MapStyles.apply(this@MainActivity, map)
                text = mapChipText(); map.invalidate(); toast("Map: ${mapName()}")
            }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(10) })
        for (l in WeatherLayer.Layer.values()) wxChips.addView(Ui.text(this, 13f, Ui.ON, 600).apply {
            text = chip(wxIcon(l), when (l) { WeatherLayer.Layer.TEMP -> "Temp"; WeatherLayer.Layer.SNOW -> "Snow"; else -> l.title }); tag = l; textSize = 20f; gravity = Gravity.CENTER
            setLineSpacing(0f, 0.85f); setPadding(px(10), px(4), px(10), px(4)); contentDescription = l.title
            isClickable = true; setOnClickListener { setWxLayer(if (wx.layer == l) null else l); if (wx.layer == l) toast(l.title) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(6) })
        wxLegend = WeatherLayer.Legend(this)
        wxTime = text(12f, Color.WHITE, bold = true)
        wxValue = text(12f, MUTED).apply { gravity = Gravity.END; maxLines = 1 }
        wxSeek = android.widget.SeekBar(this).apply {
            max = WeatherLayer.HOURS - 1
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, user: Boolean) { if (user) wx.setHour(p) }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        wxPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.argb(235, 24, 27, 33), 20f); elevation = px(6).toFloat()
            setPadding(px(10), px(8), px(10), px(6)); visibility = View.GONE
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                // chips scroll sideways: ‹ / › hints on each side while there's more that way
                val hs = android.widget.HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false; addView(wxChips) }
                fun arrowBtn(t: String, dx: Int) = Ui.text(this@MainActivity, 20f, Ui.ON, 700).apply {
                    text = t; gravity = Gravity.CENTER; background = Ui.pressable(this@MainActivity, Ui.SURFACE_TOP, 16)
                    isClickable = true; setOnClickListener { hs.smoothScrollBy(px(dx), 0) }
                }
                wxMore = arrowBtn("›", 160)
                val wxLess = arrowBtn("‹", -160)
                fun hint() {
                    wxMore.alpha = if (hs.canScrollHorizontally(1)) 1f else 0.3f
                    wxLess.alpha = if (hs.canScrollHorizontally(-1)) 1f else 0.3f
                }
                hs.setOnScrollChangeListener { _, _, _, _, _ -> hint() }
                hs.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> hint() }
                addView(wxLess, LinearLayout.LayoutParams(px(32), px(36)).apply { marginEnd = px(4) })
                addView(hs, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(wxMore, LinearLayout.LayoutParams(px(32), px(36)).apply { marginStart = px(4) })
                addView(Ui.text(this@MainActivity, 18f, MUTED).apply { text = "✕"; gravity = Gravity.CENTER; isClickable = true; background = Ui.pressable(this@MainActivity, Color.TRANSPARENT, 18); setOnClickListener { wxOpen = false; setWxLayer(null) } },
                    LinearLayout.LayoutParams(px(36), px(36)))
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; wxRow = this
                addView(wxLegend, LinearLayout.LayoutParams(MATCH_PARENT, px(18)).apply { topMargin = px(8) })
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(px(2), px(6), px(2), 0)
                    addView(wxTime); addView(wxValue, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(8) })
                })
                addView(wxSeek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            })
        }
        getSharedPreferences("ui", 0).getString("wx", null)?.let { n -> WeatherLayer.Layer.values().find { it.name == n }?.let { map.post { setWxLayer(it) } } }
    }

    private fun setWxLayer(l: WeatherLayer.Layer?) {
        getSharedPreferences("ui", 0).edit().putString("wx", l?.name).apply()
        wx.setLayer(l); renderWx()
    }

    private fun renderWx() {
        if (!::wxPanel.isInitialized) return
        val l = wx.layer
        wxPanel.visibility = if (l == null && !wxOpen) View.GONE else View.VISIBLE
        for (i in 0 until wxChips.childCount) {
            val c = wxChips.getChildAt(i) as TextView; val on = c.tag == l || c.tag == "map"
            if (c.tag == "map") c.text = mapChipText()
            c.background = round(if (on) Ui.PRIMARY_C else Ui.SURFACE_TOP, 16f); c.setTextColor(if (on) Ui.ON_PRIMARY_C else Ui.ON)
        }
        wxRow.visibility = if (l == null) View.GONE else View.VISIBLE
        if (l == null) return
        wxLegend.scale = wx.scale(l)
        wxSeek.max = (wx.hours - 1).coerceAtLeast(1); wxSeek.progress = wx.hour
        wxTime.text = wx.error ?: (l.title + " · " + wx.timeLabel())
        val c = map.mapCenter
        wxValue.text = wx.describe(GeoPoint(c.latitude, c.longitude))?.let { "Map centre: $it" } ?: if (wx.isLoading) "Loading weather…" else ""
    }

    private val stripTask = Runnable { if (friendList.isNotEmpty()) renderFriendStrip() }
    private fun stripSoon() { main.removeCallbacks(stripTask); main.postDelayed(stripTask, 300) }

    /** Nearest friends as chips: arrow (turned by the compass, so it points the way to go), name, distance. */
    private fun renderFriendStrip() {
        lastStripAt = System.currentTimeMillis()
        val l = here
        // only friends you can't see on the map right now (the pin already shows the others)
        val bb = map.boundingBox
        val near = if (l == null) emptyList() else Chat.nearest(Chat.onMap(this, friendList) { it.uid }, l.latitude, l.longitude)
            .filter { !bb.contains(it.f.lat, it.f.lon) }.take(3)
        // fade the chips out when everyone is on screen, back in when someone leaves it
        if (near.isEmpty()) {
            if (friendStrip.visibility == View.VISIBLE && friendStrip.tag != "out") {
                friendStrip.tag = "out"
                friendStrip.animate().alpha(0f).setDuration(700).withEndAction { if (friendStrip.tag == "out") friendStrip.visibility = View.GONE }.start()
            }
            return
        }
        if (friendStrip.visibility != View.VISIBLE || friendStrip.tag == "out") {
            friendStrip.tag = null; friendStrip.animate().cancel()
            if (friendStrip.visibility != View.VISIBLE) friendStrip.alpha = 0f
            friendStrip.visibility = View.VISIBLE
            friendStrip.animate().alpha(1f).setDuration(400).start()
        }
        while (friendStrip.childCount > near.size) friendStrip.removeViewAt(friendStrip.childCount - 1)
        near.forEachIndexed { i, n ->
            val chip = (friendStrip.getChildAt(i) as? LinearLayout) ?: LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = round(Ui.SURFACE_HI, 20f); setPadding(px(8), px(5), px(14), px(5)); elevation = px(4).toFloat()
                addView(TextView(this@MainActivity).apply {
                    text = "➤"; textSize = 20f; setTextColor(Color.rgb(255, 60, 240)); gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(px(30), px(30)))
                addView(View(this@MainActivity), LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(8) })
                addView(text(13f, Ui.ON, bold = true))
                friendStrip.addView(this, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(6) })
            }
            val arrow = chip.getChildAt(0) as TextView; val label = chip.getChildAt(2) as TextView
            if (chip.getChildAt(1).tag != n.f.uid) {
                chip.removeViewAt(1)
                chip.addView(Ui.avatar(this, n.f.name, 26, n.f.uid), 1, LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(8) })
            }
            // ➤ points east at 0°: rotate to the bearing as drawn on the map (follows the map when you turn it)
            arrow.rotation = n.bearing + map.mapOrientation - 90f
            val d = if (n.distM >= 1000) "%.1f km".format(n.distM / 1000) else "${(n.distM / 10).toInt() * 10} m"
            label.text = "${n.f.name}  $d" + if (n.ageMin >= 2) "  · ${n.ageMin} min" else ""
            chip.setOnClickListener { focusOn(n.f.lat, n.f.lon) }
        }
    }

    /** Everyone sharing their position: look at them on the map, route to them, or message them. */
    private fun friendsSheet() {
        val l = here; val now = System.currentTimeMillis()
        val list = friendList.sortedBy { f -> l?.let { val r = FloatArray(1); Location.distanceBetween(it.latitude, it.longitude, f.lat, f.lon, r); r[0] } ?: 0f }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        lateinit var dlg: android.app.Dialog
        if (list.isEmpty()) box.addView(Ui.text(this, 14f, MUTED).apply {
            text = "Nobody in your groups is sharing their position right now. Friends show up here when they have the app open with map sharing on."
            setPadding(px(24), 0, px(24), px(16)); setLineSpacing(0f, 1.2f) })
        // which friends show on the map: within N km (default 40) … unlimited
        val rangeTxt = Ui.text(this, 14f, Ui.ON).apply { setPadding(px(24), 0, px(24), 0) }
        fun rangeShow(i: Int) { val k = Chat.RANGE_KM[i]; rangeTxt.text = "Show friends on the map: " + if (k < 0) "any distance" else "within $k km" }
        rangeShow(Chat.rangeIdx(this))
        box.addView(rangeTxt)
        box.addView(com.google.android.material.slider.Slider(this).apply {
            valueFrom = 0f; valueTo = (Chat.RANGE_KM.size - 1).toFloat(); stepSize = 1f; value = Chat.rangeIdx(this@MainActivity).toFloat()
            setLabelFormatter { Chat.RANGE_KM[it.toInt()].let { k -> if (k < 0) "∞" else "$k km" } }
            addOnChangeListener { _, v, _ -> rangeShow(v.toInt()) }
            addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(sl: com.google.android.material.slider.Slider) {}
                override fun onStopTrackingTouch(sl: com.google.android.material.slider.Slider) {
                    Chat.setRangeIdx(this@MainActivity, sl.value.toInt()); arrows.friends = Chat.onMap(this@MainActivity, friendList) { it.uid }
                    drawFriendMarkers(); renderFriendStrip() }
            })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(12), 0, px(12), px(4)) })
        // Find friends | Hide all (or Show all), split by a thin line
        val hidden = Chat.friendsHidden(this)
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(actionRow(R.drawable.ic_people, "Find friends", "Search by name") {
                dlg.dismiss(); startActivity(Intent(this@MainActivity, ChatActivity::class.java).putExtra("find", true))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(View(this@MainActivity).apply { setBackgroundColor(Ui.OUTLINE) }, LinearLayout.LayoutParams(px(1), px(40)))
            addView(actionRow(if (hidden) R.drawable.ic_eye else R.drawable.ic_eye_off, if (hidden) "Show all" else "Hide all", "on the map") {
                Chat.setFriendsHidden(this@MainActivity, !hidden); arrows.friends = Chat.onMap(this@MainActivity, friendList) { it.uid }
                drawFriendMarkers(); renderFriendStrip(); dlg.dismiss(); friendsSheet()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        for (f in list) {
            val d = l?.let { val r = FloatArray(1); Location.distanceBetween(it.latitude, it.longitude, f.lat, f.lon, r); r[0] }
            val sub = listOfNotNull(d?.let { if (it >= 1000) "%.1f km".format(it / 1000) else "${(it / 10).toInt() * 10} m" }, f.on.ifBlank { null }, ago(now - f.ts)).joinToString(" · ")
                .let { if (f.st.isNotBlank()) it + "\n💬 " + f.st else it }   // where/when first (the row shows 2 lines), then their status
            val row = Ui.row(this, f.name, sub, Ui.avatar(this, f.name, 40, f.uid))
            row.isClickable = true; row.setOnClickListener { dlg.dismiss(); focusOn(f.lat, f.lon) }
            if (f.uid != Chat.TEST_UID) row.setOnLongClickListener { dlg.dismiss(); confirmRemoveFriend(f.uid, f.name); true }
            fun small(icon: Int, cb: () -> Unit) = Ui.icon(this, icon, Ui.PRIMARY).apply {
                setPadding(px(10), px(10), px(10), px(10)); background = Ui.pressable(this@MainActivity, Ui.SURFACE_TOP, 20); isClickable = true; setOnClickListener { cb() }
            }
            // eye: hide / show just this person on my map
            // friend eye = your private chat with them. They show if it OR any of their groups is shown.
            val dmc = Chat.friendDm(this, f.uid)
            if (dmc != null) {
                val on = Chat.visible(this, dmc)
                row.addView(small(if (on) R.drawable.ic_eye else R.drawable.ic_eye_off) {
                    Chat.setVisible(this, dmc, !on); dlg.dismiss(); showFriends()
                    val viaGroup = Chat.friendCodes[f.uid]?.any { it != dmc && Chat.visible(this, it) } == true
                    toast(when { !on -> "${f.name} shown on your map"; viaGroup -> "Friend eye off · ${f.name} still shows through a group you show"; else -> "${f.name} hidden on your map" })
                }.apply { if (!on) alpha = 0.5f }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(6) })
            }
            if (!Chat.shownOnMap(this, f.uid)) row.alpha = 0.6f
            row.addView(small(R.drawable.ic_my_location) { dlg.dismiss(); focusOn(f.lat, f.lon) }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(6) })
            row.addView(small(R.drawable.ic_route) { dlg.dismiss(); routeToFriend(f) }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(6) })
            // watch: show this friend first on the watch (tap again for the nearest ones)
            val chosen = Chat.watchFriend(this) == f.uid
            if (linkWanted()) row.addView(small(R.drawable.ic_watch) {
                Chat.setWatchFriend(this, if (chosen) null else f.uid); BridgeService.pushFriends(); dlg.dismiss()
                toast(if (chosen) "Watch shows the nearest friends" else "Watch follows ${f.name}")
            }.apply { if (!chosen) alpha = 0.35f }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(6) })
            if (f.uid != Chat.TEST_UID) row.addView(small(R.drawable.ic_chat) {
                if (!Chat.hasName(this)) Chat.needName(this, "Set your name first.") else Chat.openDm(this, f.uid, f.name) { c, err -> if (c == null) toast("Couldn't open the chat: $err") else { dlg.dismiss(); startActivity(Intent(this, ChatActivity::class.java).putExtra("group", c)) } }
            }, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(6) })
            box.addView(row)
        }
        dlg = Ui.sheet(this, "Friends on the map", android.widget.ScrollView(this).apply { addView(box) }, tall = list.size > 4); dlg.show()
    }

    /** Friends of your group on the map (name, what they're on, how long ago). */
    private fun showFriends() {
        friendsRegs.forEach { it.remove() }; friendsRegs = emptyList()
        meetRegs.forEach { it.remove() }; meetRegs = emptyList()
        Chat.signIn(this) { uid -> if (uid != null && !isFinishing) meetRegs = Chat.listenMeets(this) { list ->
            // the meeting point you're routing to was removed: stop
            val t = target
            if (t != null && t.kind == "friend" && t.name.startsWith("📍") && list.none { distanceM(it.lat, it.lon, t.lat[0], t.lon[0]) < 5 }) {
                toast("The meeting point was removed"); clearTarget()
            }
            meets = list; drawMeets()
        } }
        if (Chat.codes(this).isEmpty() && !Chat.testFriendOn(this)) { friendMarkers.forEach { map.overlays.remove(it) }; friendMarkers.clear(); friendList = emptyList(); renderFriendStrip(); return }
        Chat.signIn(this) { uid ->
            if (uid == null && !Chat.testFriendOn(this)) return@signIn
            friendsRegs = Chat.listenFriends(this, all = true) { list ->
                friendList = list; renderFriendStrip(); updateCompass(); followFriend(list); arrows.friends = Chat.onMap(this, list) { it.uid }
                drawFriendMarkers()
            }
        }
    }

    /** Friend pins: bubble, photo, name and how long ago their position was updated (grey when old). */
    private fun drawFriendMarkers() {
        if (isFinishing || isDestroyed || map.repository == null) return   // map already torn down (activity closing / rebuilt)
        friendMarkers.forEach { map.overlays.remove(it) }; friendMarkers.clear()
        val now = System.currentTimeMillis()
        for (f in Chat.onMap(this, friendList) { it.uid }) {
            if (now - f.ts > 6 * 3600_000L) continue   // older than 6 h: not on the hill any more
            friendMarkers += Marker(map).apply {
                position = GeoPoint(f.lat, f.lon); title = f.name
                snippet = listOf(f.on, "updated " + ago(now - f.ts)).filter { it.isNotBlank() }.joinToString(" · ")
                val mk = this
                fun pin(photo: android.graphics.Bitmap?) {
                    val (bmp, ax, ay) = MapPins.friend(f.name, f.st, photo, dp, ago = listOf(Chat.speedTag(f), ago(now - f.ts)).filter { it.isNotBlank() }.joinToString(" · "), stale = now - f.ts > 10 * 60_000L)
                    mk.icon = android.graphics.drawable.BitmapDrawable(resources, bmp); mk.setAnchor(ax, ay)
                }
                val ph = Avatars.cached(f.uid)
                pin(ph)
                if (ph == null) Avatars.get(this@MainActivity, f.uid) { b -> if (b != null) { pin(b); map.invalidate() } }
                setInfoWindow(null)
                setOnMarkerClickListener { _, _ -> focusOn(f.lat, f.lon); personSheet(f); true }
            }
        }
        map.overlays.addAll(friendMarkers)
        me?.let { map.overlays.remove(it); map.overlays.add(it) }
        map.invalidate()
    }

    /** Fly to a point and zoom in to street level (never zooms out if you're already closer). */
    private fun focusOn(lat: Double, lon: Double) {
        map.controller.animateTo(GeoPoint(lat, lon), maxOf(map.zoomLevelDouble, 16.5), 600L)
    }

    /** Tap a person on the map: who, status, how fresh, and a private message. */
    /** Phone in the pocket: Android (and Samsung's "sleeping apps") may pause the app unless its battery use is unrestricted. */
    private fun askBatteryUnrestricted() {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        Ui.confirm(this, "Keep tracking in your pocket", "With the screen off, Android may pause SnowSlope-DEV to save battery and your day stops counting. " +
            "Allow it to run in the background? (Samsung: also Settings › Battery › Background usage limits, and keep SnowSlope-DEV out of sleeping apps.)", "Allow") {
            try { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))) }
            catch (e: Exception) { try { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {} }
        }
    }
    /** Ski day: tracking on/off (off by default: it keeps GPS fast) and today's totals. */
    private fun daySheet() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), 0, px(16), px(16)) }
        lateinit var dlg: android.app.Dialog
        fun km(m: Double) = if (m >= 1000) "%.1f km".format(m / 1000) else "${m.toInt()} m"
        fun fill() {
            box.removeAllViews()
            val on = Tracker.on(this)
            box.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = round(Ui.SURFACE_HI, 20f); setPadding(px(16), px(10), px(12), px(10))
                addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                    addView(Ui.text(this@MainActivity, 15f, Ui.ON, 600).apply { text = "Track my snow day" })
                    addView(Ui.text(this@MainActivity, 12f, MUTED).apply { text = when { !on -> "Off · saves battery"; Tracker.paused(this@MainActivity) -> "Paused · nothing counted, GPS slower"; Tracker.autoPaused -> "Auto-paused · you're not moving"; else -> "On · GPS every 3 s at the resort · pauses itself when you stop" } })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Ui.switch(this@MainActivity, on) { v ->
                    Tracker.setOn(this@MainActivity, v); BridgeService.sync(this@MainActivity); BridgeService.instance?.retrack()
                    if (v) askBatteryUnrestricted()
                    toast(if (v) "Tracking your ski day" else "Tracking off"); fill()
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(12) })
            val d = Tracker.day(this)
            fun tile(v: String, l: String) = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 20f); setPadding(px(12), px(10), px(12), px(10))
                addView(Ui.text(this@MainActivity, 11f, MUTED, 600).apply { text = l; letterSpacing = 0.08f })
                addView(Ui.text(this@MainActivity, 20f, Ui.ON, 700).apply { text = v })
            }
            val rows = listOf(listOf(km(d.skiM) to "SKIED", "${d.downM.toInt()} m" to "DESCENT"),
                listOf(km(d.liftM) to "ON LIFTS", "${d.upM.toInt()} m" to "ASCENT"),
                listOf("${d.rides}" to "LIFT RIDES", (if (d.maxKmh > 0) "${d.maxKmh} km/h" else "–") to "TOP SPEED"),
                listOf("${d.nRuns}" to "RUNS", (if (d.activeS > 0) "${d.activeS / 3600} h ${(d.activeS % 3600) / 60} min" else "–") to "TIME ON SNOW"))
            for (r in rows) box.addView(LinearLayout(this).apply {
                for ((v, l) in r) addView(tile(v, l), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(3), px(3), px(3), px(3)) })
            })
            // today's runs by name, most skied first
            if (d.runs.isNotEmpty()) {
                box.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "RUNS TODAY"; letterSpacing = 0.08f; setPadding(px(4), px(14), px(4), px(4)) })
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 16f); setPadding(px(14), px(8), px(14), px(8))
                    for ((n, c) in d.runs.entries.sortedByDescending { it.value }) addView(LinearLayout(this@MainActivity).apply {
                        setPadding(0, px(4), 0, px(4))
                        addView(Ui.text(this@MainActivity, 14f, Ui.ON).apply { text = "🎿 $n"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(Ui.text(this@MainActivity, 14f, Ui.ON, 700).apply { text = "×$c" })
                    })
                })
            } else if (d.nRuns > 0) box.addView(Ui.text(this, 12f, MUTED).apply { text = "Runs without a name on the map are counted but not listed."; setPadding(px(4), px(8), px(4), 0) })
            if (d.wAt > 0) box.addView(Ui.text(this, 13f, Ui.ON).apply {
                text = "⌚ Watch exercise: ${km(d.wDistM.toDouble())} · ↑ ${d.wUpM} m · ↓ ${d.wDownM} m"; setPadding(px(4), px(12), px(4), 0) })
            // last 7 days
            Tracker.purgeDemo(this); val hist = Tracker.history(this)
            if (hist.isNotEmpty()) {
                box.addView(Ui.text(this, 13f, MUTED, 600).apply { text = "LAST 7 DAYS"; letterSpacing = 0.08f; setPadding(px(4), px(16), px(4), px(6)) })
                val f = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US); val out = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
                for ((k, h) in hist) box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; background = round(Ui.SURFACE_HI, 16f); setPadding(px(14), px(10), px(14), px(10))
                    // date · resort        time on snow
                    addView(LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL
                        addView(Ui.text(this@MainActivity, 14f, Ui.ON, 600).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                            text = (try { out.format(f.parse(k)!!) } catch (e: Exception) { k }) + if (h.resort.isNotBlank()) " · " + h.resort else "" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        if (h.activeS > 0) addView(Ui.text(this@MainActivity, 13f, MUTED).apply { text = "⏱ ${h.activeS / 3600} h ${(h.activeS % 3600) / 60} min" })
                    })
                    val stats = listOf("⛷ " + km(h.skiM), "↓ ${h.downM.toInt()} m", "↑ ${h.upM.toInt()} m",
                        "🎿 ${h.nRuns} runs", "🚡 ${h.rides} lifts", "🏁 " + (if (h.maxKmh > 0) "${h.maxKmh} km/h" else "–"))
                    for (r in stats.chunked(3)) addView(LinearLayout(this@MainActivity).apply { setPadding(0, px(6), 0, 0)
                        for (v in r) addView(Ui.text(this@MainActivity, 13f, Ui.ON).apply { text = v; maxLines = 1 }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    })
                    // tap = more: time on slopes / lifts, km on lifts, top runs
                    fun hm(sec: Int) = "${sec / 3600} h ${(sec % 3600) / 60} min"
                    val more = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(0, px(10), 0, 0)
                        addView(View(this@MainActivity).apply { setBackgroundColor(Ui.OUTLINE) }, LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { bottomMargin = px(8) })
                        addView(Ui.text(this@MainActivity, 13f, Ui.ON).apply { text = "⛷ On slopes: ${hm(h.skiS)}\n🚡 On lifts: ${hm(h.liftS)} · " + km(h.liftM); setLineSpacing(0f, 1.3f) })
                        if (h.runs.isNotEmpty()) {
                            addView(Ui.text(this@MainActivity, 12f, MUTED, 600).apply { text = "TOP RUNS · ${h.nRuns} IN TOTAL"; letterSpacing = 0.06f; setPadding(0, px(10), 0, px(4)) })
                            for ((n, c) in h.runs.entries.sortedByDescending { it.value }.take(5)) addView(LinearLayout(this@MainActivity).apply {
                                addView(Ui.text(this@MainActivity, 13f, Ui.ON).apply { text = n; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                                addView(Ui.text(this@MainActivity, 13f, Ui.ON, 600).apply { text = "×$c" })
                            })
                        }
                    }
                    addView(more)
                    isClickable = true; setOnClickListener { more.visibility = if (more.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(0, px(3), 0, px(3)) })
            }
            box.addView(Ui.text(this, 12f, MUTED).apply {
                text = "Today starts again at midnight; the last 7 days are kept. Height from the phone's barometer when it has one. The watch adds its own totals while an exercise is recording."
                setPadding(px(4), px(10), px(4), px(8)); setLineSpacing(0f, 1.15f) })
            if (on) box.addView(Ui.button(this, if (Tracker.paused(this)) "Resume" else "Pause", 0) {
                val p = !Tracker.paused(this); Tracker.setPaused(this, p); toast(if (p) "Tracking paused" else "Tracking resumed"); fill() })
            box.addView(Ui.button(this, "Reset today", 3) { Ui.confirm(this, "Reset today's totals?", "Distances, heights and lift rides go back to zero.", "Reset", danger = true) { Tracker.reset(this); fill() } })
        }
        fill()
        box.setOnClickListener { dlg.dismiss() }   // tap the open sheet (not a button) = close it
        val sv = androidx.core.widget.NestedScrollView(this).apply { addView(box) }
        dlg = Ui.sheet(this, "My snow day", sv); dlg.show()   // nested: scrolls back up before the sheet drags
        // live: refresh the numbers every 10 s while the sheet is open (keeps where you scrolled to)
        val tick = object : Runnable { override fun run() { if (!dlg.isShowing) return; val y = sv.scrollY; fill(); sv.post { sv.scrollTo(0, y) }; main.postDelayed(this, 10_000L) } }
        main.postDelayed(tick, 10_000L)
        dlg.setOnDismissListener { main.removeCallbacks(tick) }
    }

    // --- landscape: only the map and the buddies; tapping a buddy goes back to portrait with all controls ---
    private val chrome = ArrayList<View>()
    private var portraitWait: android.view.OrientationEventListener? = null
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c); applyOrientation(c)
    }
    private fun applyOrientation(c: android.content.res.Configuration) {
        val land = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        for (v in chrome) v.visibility = if (land) View.GONE else View.VISIBLE
        if (!land && cardHidden) { cardHidden = false; topCard.translationX = 0f; topCard.translationY = 0f; topCard.alpha = 1f; gearPill.visibility = View.GONE; if (!navOn) topCard.visibility = View.VISIBLE }
        arrows.insetTop = px(if (land) 24 else 150).toFloat()
    }
    /** Back to portrait now; the phone's own rotation takes over again once it is held upright. */
    private fun forcePortrait() {
        if (resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) return
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        portraitWait?.disable()
        portraitWait = object : android.view.OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg != ORIENTATION_UNKNOWN && (deg < 25 || deg > 335)) {
                    disable(); portraitWait = null
                    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }.also { it.enable() }
    }

    private fun personSheet(f: Chat.Friend) {
        forcePortrait()
        val now = System.currentTimeMillis()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(24)) }
        val d = here?.let { val r = FloatArray(1); Location.distanceBetween(it.latitude, it.longitude, f.lat, f.lon, r); r[0] }
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.avatar(this@MainActivity, f.name, 56, f.uid), LinearLayout.LayoutParams(px(56), px(56)).apply { marginEnd = px(14) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                if (f.st.isNotBlank()) addView(Ui.text(this@MainActivity, 15f, Ui.ON).apply { text = "“${f.st}”" })
                addView(Ui.text(this@MainActivity, 13f, MUTED).apply {
                    text = listOfNotNull(f.on.ifBlank { null }, d?.let { if (it >= 1000) "%.1f km away".format(it / 1000) else "${it.toInt()} m away" },
                        "updated " + ago(now - f.ts)).joinToString(" · ")
                    setPadding(0, px(4), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })
        lateinit var dlg: android.app.Dialog
        if (f.uid != Chat.TEST_UID) col.addView(Ui.button(this, "Message ${f.name}") {
            if (!Chat.hasName(this)) Chat.needName(this, "Set your name first.") else Chat.openDm(this, f.uid, f.name) { c, err ->
                if (c == null) toast("Couldn't open the chat: $err")
                else { dlg.dismiss(); startActivity(Intent(this, ChatActivity::class.java).putExtra("group", c)) }
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
        col.addView(Ui.button(this, "Route to ${f.name}", 1) { dlg.dismiss(); routeToFriend(f) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
        col.addView(Ui.button(this, "Show on map", 1) { dlg.dismiss(); focusOn(f.lat, f.lon) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
        if (f.uid != Chat.TEST_UID) col.addView(Ui.button(this, "Remove friend", 2) { dlg.dismiss(); confirmRemoveFriend(f.uid, f.name) })
        dlg = Ui.sheet(this, f.name, col); dlg.show()
    }

    private fun confirmRemoveFriend(who: String, name: String) {
        Ui.confirm(this, "Remove $name?", "Your private chat is deleted for both of you. $name won't show on your map or watch (also in shared groups) and can't send you message requests. Undo in ⚙ › Removed friends.", "Remove", danger = true) {
            Chat.removeFriend(this, who, name) { toast("$name removed") }
            if (target?.kind == "friend" && followUid == who) clearTarget()
            BridgeService.pushFriends(); showFriends()
        }
    }

    /** People you removed, with undo. */
    private fun removedSheet() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        lateinit var dlg: android.app.Dialog
        val list = Chat.removed(this)
        if (list.isEmpty()) box.addView(Ui.text(this, 14f, MUTED).apply { text = "Nobody removed."; setPadding(px(24), 0, px(24), px(8)) })
        for ((u, n) in list) box.addView(Ui.row(this, n, "Hidden from map, watch and search", Ui.avatar(this, n, 40, u)).apply {
            addView(Ui.iconButton(this@MainActivity, R.drawable.ic_undo, Ui.PRIMARY) { Chat.undoRemove(this@MainActivity, u); toast("$n is back"); dlg.dismiss(); showFriends(); BridgeService.pushFriends() }
                .apply { setPadding(px(10), px(10), px(10), px(10)); contentDescription = "Undo" }, LinearLayout.LayoutParams(px(44), px(44)))
        })
        dlg = Ui.sheet(this, "Removed friends", android.widget.ScrollView(this).apply { addView(box) }); dlg.show()
    }

    private fun ago(ms: Long): String { val m = ms / 60000; return when { m < 2 -> "just now"; m < 60 -> "$m min ago"; m < 48 * 60 -> "${m / 60} h ${m % 60} min ago"; else -> "${m / 1440} days ago" } }
    private val minuteTick = object : Runnable {
        override fun run() {
            if (!visible || isFinishing || isDestroyed) return
            if (friendList.isNotEmpty()) runCatching { drawFriendMarkers() }
            // heartbeat: still here even when GPS sends nothing new (standing still)
            here?.let { l -> if (Chat.visibleCodes(this@MainActivity).isNotEmpty() && System.currentTimeMillis() - lastPosPost > 120_000) {
                lastPosPost = System.currentTimeMillis(); Chat.postPosition(this@MainActivity, l.latitude, l.longitude, current?.name ?: (resort?.resort?.name ?: ""), myStatusLine(l)) } }
            main.postDelayed(this, 60_000)
        }
    }

    private fun friendBitmap(name: String): android.graphics.Bitmap {
        val n = px(34); val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawCircle(n / 2f, n / 2f, n / 2f - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 60, 240) })
        c.drawCircle(n / 2f, n / 2f, n / 2f - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = px(2).toFloat() })
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = n * 0.5f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        c.drawText(name.take(1).uppercase(), n / 2f, n / 2f - (tp.descent() + tp.ascent()) / 2, tp)
        return b
    }
    override fun onDestroy() { if (inst?.get() === this) inst = null; netCb?.let { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: Exception) {} }; Nav.stopVoice(); main.removeCallbacks(minuteTick); (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener); io.shutdownNow(); super.onDestroy() }

    /** Battery: the compass only runs while something uses it (map turning with you, or friend arrows). */
    private fun updateCompass() {
        val sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        val need = visible && (headingUp || friendList.isNotEmpty())
        if (need == compassOn) return
        compassOn = need
        if (need) sm.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(compass, it, android.hardware.SensorManager.SENSOR_DELAY_UI) }
        else { sm.unregisterListener(compass); heading = Float.NaN; me?.heading = Float.NaN }
    }
    private var compassOn = false

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, 3000L, 0f, locListener, Looper.getMainLooper())
                    lm.getLastKnownLocation(p)?.let { if (here == null) onLocation(it) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun onLocation(l: Location) {
        val first = here == null
        here = l; Chat.myPos = l.latitude to l.longitude; if (first && pendingRoute != null) main.post { runPendingRoute() }; if (::arrows.isInitialized) arrows.me = GeoPoint(l.latitude, l.longitude)
        if (friendList.isNotEmpty()) renderFriendStrip()
        val p = GeoPoint(l.latitude, l.longitude)
        val m = me ?: MyLocation(dp).also { map.overlays.add(it); me = it; it.onTap = { editStatus() } }
        m.fix = l; m.heading = heading; m.name = Chat.myName(this); m.status = myStatusLine(l)
        // keep the dot above pistes, routes and friends
        if (map.overlays.lastOrNull() !== m) { map.overlays.remove(m); map.overlays.add(m) }
        if (!centred) { map.controller.setCenter(p); centred = true }
        else if (follow && !navOn) map.controller.animateTo(p)   // follow you while you move (navigation has its own camera)
        if (Math.abs(l.latitude - lastPlaceLat) > 0.5) { lastPlaceLat = l.latitude; Ui.rememberPlace(this, l.latitude, l.longitude) }
        // top speed on the run you're on (GPS speed; spikes and poor fixes ignored); starts again on the next run
        val onRun = current?.takeIf { !it.isLift }
        if (onRun !== speedRun) { speedRun = onRun; Chat.topSpeed = 0; Chat.topSpeedWatch = false }
        if (onRun != null && l.hasSpeed() && l.accuracy < 25f) {
            val v = (l.speed * 3.6f).toInt()
            if (v in (Chat.topSpeed + 1)..140) Chat.topSpeed = v
        }
        // Battery/data: post when moved 25 m+ (at most every 30 s), or every 2 min to show you're still there
        val since = System.currentTimeMillis() - lastPosPost
        val movedPos = lastPosAt?.distanceTo(l) ?: Float.MAX_VALUE
        if (Chat.visibleCodes(this).isNotEmpty() && ((since > 30_000 && movedPos > 25f) || since > 120_000)) {
            lastPosPost = System.currentTimeMillis(); lastPosAt = l
            Chat.postPosition(this, l.latitude, l.longitude, current?.name ?: (resort?.resort?.name ?: ""), myStatusLine(l))
        }
        val r = resort
        if (autoPick && (r == null || distanceM(l.latitude, l.longitude, r.resort.lat, r.resort.lon) > 15000)) autoResort(l) else updatePosition()
        if (navOn) navUpdate(l)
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

    private fun pickResort(typing: Boolean = false) {
        val l = here
        io.execute {
            val all = try { SkiData.bundledResorts(this) } catch (e: Exception) { emptyList() }
            if (all.isEmpty()) { main.post { toast("No ski areas found") }; return@execute }
            val byDist = if (l != null) all.map { it to distanceM(l.latitude, l.longitude, it.lat, it.lon) }.sortedBy { it.second }
                         else all.sortedBy { it.name }.map { it to -1.0 }
            main.post { showPicker(byDist, typing) }
        }
    }

    /** Searchable resort list: nearest first; typing searches every bundled European resort. */
    /** Resort search: a bottom sheet with a search bar, "nearest" first, then resorts by distance. */
    private fun showPicker(all: List<Pair<Resort, Double>>, typing: Boolean = false) {
        fun favFirst(l: List<Pair<Resort, Double>>): List<Pair<Resort, Double>> {
            val f = SkiData.favs(this)
            return all.filter { it.first.osmType in f }.sortedBy { it.first.name } + l.filter { it.first.osmType !in f }.take(60)
        }
        var shown: List<Pair<Resort, Double>> = favFirst(all)
        lateinit var dlg: android.app.Dialog
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size + 1
            override fun getItem(i: Int) = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup?): View {
                if (i == 0) return Ui.row(this@MainActivity, "Nearest resort",
                    if (autoPick) "Selected · follows your position" else "Follow your position",
                    Ui.icon(this@MainActivity, R.drawable.ic_near_me, Ui.ON_PRIMARY_C).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.PRIMARY_C) } }, null, autoPick)
                val (r, d) = shown[i - 1]
                val c = SkiData.counts(r)
                val parts = ArrayList<String>()
                if (c != null) { parts += "${c.first} runs"; parts += "${c.second} lifts" }
                if (SkiData.needsDownload(this@MainActivity, r)) parts += "downloads on first open"
                val sel = !autoPick && resort?.resort == r
                val cc = SkiData.country(r) ?: "?"
                return Ui.row(this@MainActivity, r.name.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } },
                    parts.joinToString(" · "), Ui.chip(this@MainActivity, cc.take(2)),
                    (if (SkiData.isFav(this@MainActivity, r)) "★ " else "") + (if (d >= 0) "%.0f km".format(d / 1000) else ""), sel).apply {
                        if (SkiData.isFav(this@MainActivity, r)) (getChildAt(childCount - 1) as? TextView)?.setTextColor(Color.rgb(250, 204, 21))
                    }
            }
        }
        val search = Ui.field(this, "Search ${all.size} resorts worldwide").apply {
            background = Ui.shape(this@MainActivity, Ui.SURFACE_HI, 28)
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.ic_search)?.mutate()?.apply { setTint(Ui.MUTED) }, null, null, null)
            compoundDrawablePadding = px(12); setPadding(px(16), px(14), px(16), px(14))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    val q = Translit.toAscii(e?.toString() ?: "").uppercase().trim()
                    shown = if (q.isEmpty()) favFirst(all)
                            else all.filter { (r, _) -> r.name.contains(q) || SkiData.country(r) == q }.take(200)
                    adapter.notifyDataSetChanged()
                }
            })
        }
        val list = android.widget.ListView(this).apply {
            this.adapter = adapter; divider = null; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setOnItemClickListener { _, _, i, _ ->
                dlg.dismiss()
                if (i == 0) { autoPick = true; BridgeService.chosen = null; BridgeService.chosenChanged = true; here?.let { resort = null; autoResort(it) } }
                else {
                    val r = shown[i - 1].first
                    autoPick = false; BridgeService.chosen = r; BridgeService.chosenChanged = true
                    where.text = "Loading ${r.name}…"
                    io.execute {
                        if (SkiData.needsDownload(this@MainActivity, r)) main.post { toast("Downloading ${r.name} from OpenStreetMap…") }
                        val m = try { SkiData.load(this@MainActivity, r) } catch (e: Exception) { null }
                        main.post { if (m != null) { show(m); fitResort() } else toast("Couldn't load ${r.name}") }
                    }
                }
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            if (i == 0) return@setOnItemLongClickListener false
            val r = shown[i - 1].first
            toast(if (SkiData.toggleFav(this, r)) "★ ${r.name} added to favourites" else "${r.name} removed from favourites")
            adapter.notifyDataSetChanged(); renderFav(); true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(this@MainActivity, 12f, MUTED).apply { text = "Long-press a resort to add it to ★ favourites (shown first)."; setPadding(px(24), 0, px(24), px(8)) })
            addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(16), 0, px(16), px(8)) })
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        dlg = Ui.sheet(this, "Ski resorts", box, tall = true)
        dlg.show()
        if (typing) search.postDelayed({ search.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(search, 0) }, 250)
    }

    /** Bottom-sheet list with a title and a grey subtitle per row (lifts, runs, menus). */
    private fun choose(heading: String, rows: List<Pair<String, String>>, onPick: (Int) -> Unit) {
        lateinit var dlg: android.app.Dialog
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(i: Int) = rows[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup?): View = Ui.row(this@MainActivity, rows[i].first, rows[i].second)
        }
        val list = android.widget.ListView(this).apply {
            this.adapter = adapter; divider = null; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setOnItemClickListener { _, _, i, _ -> dlg.dismiss(); onPick(i) }
        }
        dlg = Ui.sheet(this, heading, list, tall = rows.size > 6)
        dlg.show()
    }

    private var cardHidden = false
    private fun hideTopCard() {
        if (cardHidden || navOn || topCard.visibility != View.VISIBLE) return
        cardHidden = true
        // slide off to the left; a small round › pill stays (tap it = card back)
        topCard.animate().translationX(-(topCard.width + px(16)).toFloat()).setDuration(180).withEndAction {
            if (!cardHidden) return@withEndAction
            topCard.visibility = View.GONE; gearPill.visibility = View.VISIBLE
        }.start()
    }
    private val gearPill by lazy {
        Ui.iconButton(this, R.drawable.ic_chevron_right) { showTopCard() }.apply {
            background = round(Ui.SURFACE_HI, 28f); elevation = px(6).toFloat(); visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(px(56), px(56))
        }
    }
    private fun showTopCard() {
        if (!cardHidden) return
        cardHidden = false
        if (navOn) return
        gearPill.visibility = View.GONE
        topCard.visibility = View.VISIBLE
        topCard.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(180).start()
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
        val on = BridgeService.running && BridgeService.instance?.linkOn == true
        val sn = BridgeService.snap
        val lines = (sn?.ble ?: "").split('\n')
        val (dotColour, label) = when {
            !on -> Color.rgb(120, 126, 136) to "Watch link off"
            sn?.watchOn == true -> Color.rgb(52, 199, 89) to "Watch connected"
            else -> Color.rgb(255, 179, 0) to "Waiting for watch…"
        }
        linkPill.text = SpannableStringBuilder("●  ").apply {
            setSpan(ForegroundColorSpan(dotColour), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); append("Watch link")
        }
        linkBtn.text = label + "  ·  tap for log"
        if (linkSwitch.isChecked != linkWanted()) linkSwitch.isChecked = linkWanted()   // follow the saved choice, never the service state
        linkRow.visibility = if (linkWanted()) View.VISIBLE else View.GONE
        if (!linkWanted()) logPanel.visibility = View.GONE
        logText.text = (listOf(lines.firstOrNull() ?: "") + lines.drop(1) + listOfNotNull(sn?.error?.let { "note: $it" }))
            .filter { it.isNotBlank() }.joinToString("\n").ifBlank { "No Bluetooth events yet" }

        // Newest of: what the watch link fetched for this resort, or the phone's own fetch
        val linkCond = sn?.cond?.takeIf { it.info.resort == resort?.resort }
        val c = if (linkCond != null && linkCond.fetchedAtMs >= (cond?.fetchedAtMs ?: 0)) linkCond else cond
        hint.visibility = View.VISIBLE
        hint.text = when {
            resort == null -> "Pick a resort to see conditions."
            condLoading -> if (c == null) "Loading conditions…" else "Refreshing…"
            c == null -> "Couldn't load conditions. Tap to try again."
            else -> ((System.currentTimeMillis() - c.fetchedAtMs) / 60_000L).let { m -> "Updated " + (if (m < 1) "just now" else if (m < 60) "$m min ago" else "${m / 60} h ago") + "  ·  tap to refresh" }
        }
        summarize(c)
        fun t(i: Int, s: String) { tiles[i].first.text = s }
        if (c == null) { for (i in tiles.indices) t(i, "–"); return }
        val i = c.info
        val live = c.status
        t(0, if (live?.liftsOpen != null) "${live.liftsOpen}/${live.liftsTotal ?: i.liftsTotal}" else "${i.liftsTotal}")
        t(1, if (live?.kmOpen != null) "${live.kmOpen}/${live.kmTotal} km" else "${i.runsTotal}")
        tiles[0].second.text = if (live?.liftsOpen != null) "LIFTS OPEN" else "LIFTS"
        tiles[1].second.text = if (live?.kmOpen != null) "SLOPES OPEN" else "RUNS"
        val sTop = live?.snowTopCm ?: c.top?.snowDepthCm; val sBase = live?.snowBaseCm ?: c.base?.snowDepthCm
        t(2, if (sTop == null && sBase == null) "–" else "${sTop ?: "–"}/${sBase ?: "–"} cm")
        t(3, (c.top?.tempC?.let { "%.0f°".format(it) } ?: "–") + (c.top?.windKmh?.let { "  💨${it.toInt()}" } ?: ""))   // wind (km/h) after the temperature
        t(4, c.base?.tempC?.let { "%.0f°".format(it) } ?: "–")
        t(5, c.top?.newSnow24hCm?.let { "$it cm" } ?: "–")
        tiles[3].second.text = "TOP " + (i.topEle?.let { "${it.toInt()} M" } ?: "")
        tiles[4].second.text = "BASE " + (i.baseEle?.let { "${it.toInt()} M" } ?: "")
    }

    /** Summit forecast: one small card per day (icon, day, max/min, new snow). Tap = details. */
    private fun renderForecast() {
        fcRow.removeAllViews()
        val f = forecast
        if (f.isNullOrEmpty()) { fcRow.visibility = View.GONE; return }
        fcRow.visibility = View.VISIBLE
        val names = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        // compact: the next 5 days, filling the width; tap = that day in Weather
        f.take(5).forEachIndexed { i, d ->
            val ld = try { java.time.LocalDate.parse(d.date) } catch (e: Exception) { null }
            val day = if (i == 0) "Today" else ld?.let { names[it.dayOfWeek.value - 1] + " " + it.dayOfMonth } ?: d.date.takeLast(5)
            val weekend = ld != null && ld.dayOfWeek.value >= 6
            val snow = d.snowCm?.takeIf { it >= 0.5 }
            fcRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = round(if (i == 0) Ui.PRIMARY_C else TILE, 14f)
                setPadding(px(2), px(6), px(2), px(6))
                addView(Ui.text(this@MainActivity, 11f, if (i == 0) ACCENT else if (weekend) Ui.ON else MUTED, 600).apply { text = day; maxLines = 1 })
                addView(text(17f, Ui.ON).apply { text = Forecast.icon(d.code) })
                addView(text(12f, Ui.ON, bold = true).apply { text = (d.tMax?.let { "%.0f°".format(it) } ?: "–") + (d.tMin?.let { " / %.0f°".format(it) } ?: "") })
                if (snow != null) addView(text(11f, Color.rgb(125, 211, 252)).apply { text = "❄ %.0f cm".format(snow) })
                isClickable = true
                setOnClickListener { openForecast(day = d.date) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(3), px(3), px(3), px(3)) })
        }
    }

    private fun openForecast(graphs: Boolean = false, day: String? = null) {
        val m = resort ?: run { toast("Pick a resort first"); return }
        val known = cond?.info?.takeIf { it.resort == m.resort && it.topEle != null }
        if (known == null) { io.execute { val i = infoFromMap(m); main.post { startForecast(m, i, graphs, day) } }; return }
        startForecast(m, known, graphs, day)
    }

    private fun startForecast(m: ResortMap, i: ResortInfo, graphs: Boolean = false, day: String? = null) {
        startActivity(Intent(this, if (graphs) GraphsActivity::class.java else ForecastActivity::class.java).apply {
            putExtra("name", m.resort.name); day?.let { putExtra("day", it) }
            putExtra("topLat", i.topLat); putExtra("topLon", i.topLon); putExtra("baseLat", i.baseLat); putExtra("baseLon", i.baseLon)
            i.topEle?.let { putExtra("topEle", it) }; i.baseEle?.let { putExtra("baseEle", it) }
        })
    }

    private fun showNorth() = getSharedPreferences("ui", 0).getBoolean("north", true)

    private fun updateNorth() {
        if (!::northBox.isInitialized) return
        northBox.visibility = if (showNorth() || headingUp || Math.abs(map.mapOrientation % 360) > 0.5f) View.VISIBLE else View.GONE
        northBtn.rotation = map.mapOrientation
        (northBox.background as? GradientDrawable)?.setColor(if (headingUp) Ui.PRIMARY_C else Ui.SURFACE_HI)
    }

    /** Rotated or heading-up -> north up. North up -> heading up (map turns with the phone's compass). */
    private fun toggleNorth() {
        when {
            headingUp -> { headingUp = false; map.mapOrientation = 0f; toast("North up") }
            Math.abs(map.mapOrientation % 360) > 0.5f -> map.mapOrientation = 0f
            else -> toast("North up · turn the map with two fingers")   // no compass-driven turning (user, 2026-12-19)
        }
        updateNorth()
        updateCompass()
    }

    private fun expanded() = getSharedPreferences("ui", 0).getBoolean("expanded", true)
    private fun setExpanded(on: Boolean) {
        getSharedPreferences("ui", 0).edit().putBoolean("expanded", on).apply()
        condBody.visibility = if (on) View.VISIBLE else View.GONE
        condArrow.text = if (on) "▾" else "▴"
    }

    /** One-line summary for the folded conditions panel. */
    private fun summarize(c: Conditions?) {
        if (c == null) { condSummary.text = resort?.resort?.name?.let { "Conditions · $it" } ?: "Conditions"; return }
        val live = c.status; val i = c.info
        val parts = ArrayList<String>()
        parts += "Lifts " + (if (live?.liftsOpen != null) "${live.liftsOpen}/${live.liftsTotal ?: i.liftsTotal}" else "${i.liftsTotal}")
        (live?.snowTopCm ?: c.top?.snowDepthCm)?.let { parts += "Snow $it cm" }
        c.top?.tempC?.let { parts += "Top %.0f°".format(it) }
        c.top?.newSnow24hCm?.takeIf { it > 0 }?.let { parts += "+$it cm" }
        condSummary.text = parts.joinToString("  ·  ")
    }

    // Material 3 navigation bar item: icon in a 64x32 pill, label below. The main item (Chat) sits in a filled pill.
    private fun navBtn(res: Int, label: String, badge: TextView? = null, main: Boolean = false, f: () -> Unit) = FrameLayout(this).apply {
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, px(10), 0, px(10))
            addView(Ui.icon(this@MainActivity, res, if (main) Ui.ON_PRIMARY_C else Ui.ON).apply {
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(60, 96, 165, 250)),
                    if (main) Ui.shape(this@MainActivity, Ui.PRIMARY_C, 16) else null, Ui.shape(this@MainActivity, Color.WHITE, 16))
            }, LinearLayout.LayoutParams(px(64), px(32)))
            addView(Ui.text(this@MainActivity, 12f, if (main) Ui.ON else Ui.MUTED, if (main) 600 else 500).apply { text = label; gravity = Gravity.CENTER; setPadding(0, px(4), 0, 0) })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // unread count, top-right of the icon pill
        if (badge != null) addView(badge, FrameLayout.LayoutParams(WRAP_CONTENT, px(20), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { leftMargin = px(30); topMargin = px(2) })
        isClickable = true; setOnClickListener { f() }
    }

    /** New chat messages while the map is open: a toast + the unread badge on Chat. */
    private fun listenChat() {
        msgRegs.forEach { it.remove() }; msgRegs = emptyList()
        val unreadBy = HashMap<String, Int>()
        Chat.signIn(this) { uid ->
            if (uid == null) return@signIn
            if (lastToastTs == 0L) lastToastTs = System.currentTimeMillis()
            msgRegs = listOfNotNull(Chat.listenDms(this) { listenChat(); showFriends() }) + Chat.listenAllMessages(this) { code, msgs ->
                val seen = Chat.seenTs(this, code)
                unreadBy[code] = msgs.count { it.uid != uid && it.ts > seen }
                val unread = unreadBy.values.sum()
                SnowWidget.save(this, unread = unread)
                chatBadge.text = if (unread > 9) "9+" else "$unread"; chatBadge.visibility = if (unread > 0) View.VISIBLE else View.GONE
                val fresh = msgs.filter { it.uid != uid && it.ts > lastToastTs }
                if (fresh.isNotEmpty()) {
                    lastToastTs = fresh.maxOf { it.ts }
                    if (Chat.muted(this, code)) return@listenAllMessages
                    val m = fresh.last()
                    val line = "💬 ${m.name} · ${Chat.cachedName(this, code)}\n${m.text.take(80)}"
                    if (m.img == null && m.gif == null && m.media == null) Toast.makeText(this, line, Toast.LENGTH_LONG).show()
                    else io.execute { val b = Chat.preview(m.img, m.gif, m.media, m.mt, 240); runOnUiThread { picToast(line, b) } }
                }
            }
        }
    }

    // --- small view helpers
    private fun px(v: Int) = (v * dp).toInt()
    private fun round(c: Int, r: Float) = GradientDrawable().apply { setColor(c); cornerRadius = r * dp }
    private fun text(size: Float, colour: Int, bold: Boolean = false) = Ui.text(this, size, colour, if (bold) 600 else 400)
    /** Material 3 filled button with an icon (Navigate, Exit). */
    private fun pill(t: String, bg: Int, icon: Int? = null, f: () -> Unit) = Ui.button(this, t, if (bg == Ui.DANGER) 2 else 0, icon, f).apply {
    }
    private fun iconBtn(t: String, f: (View) -> Unit) = Ui.text(this, 20f, Ui.ON).apply {
        text = t; gravity = Gravity.CENTER
        background = Ui.pressable(this@MainActivity, Color.TRANSPARENT, 24); isClickable = true; setOnClickListener { f(it) }
        layoutParams = LinearLayout.LayoutParams(px(48), px(48))
    }
    // Material 3 small FAB: 48 dp rounded square, tonal surface, 24 dp icon
    private fun fab(res: Int, tint: Int = Ui.ON, f: () -> Unit) = Ui.icon(this, res, tint).apply {
        background = Ui.shape(this@MainActivity, Ui.SURFACE_HI, 16)
        foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), null, Ui.shape(this@MainActivity, Color.WHITE, 16))
        elevation = px(6).toFloat(); isClickable = true; setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(px(48), px(48)).apply { setMargins(0, px(5), 0, px(5)) }
    }

    private fun colour(e: Element): Int = if (e.isLift) Color.rgb(30, 30, 34) else when (e.kind) {
        "novice" -> Color.rgb(0, 168, 84); "easy" -> Color.rgb(20, 90, 255)
        "intermediate" -> Color.rgb(235, 30, 45); "advanced", "expert" -> Color.rgb(15, 15, 18)
        "freeride" -> Color.rgb(255, 130, 0); else -> Color.rgb(110, 110, 120)
    }

    private fun renderFav() {
        val r = resort?.resort
        favBtn.visibility = if (r == null) View.GONE else View.VISIBLE
        if (r == null) return
        val on = SkiData.isFav(this, r)
        favBtn.setImageResource(if (on) R.drawable.ic_star else R.drawable.ic_star_border)
        favBtn.imageTintList = android.content.res.ColorStateList.valueOf(if (on) Color.rgb(250, 204, 21) else Ui.MUTED)
    }

    private val previewCache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    /** Map colours: a grid of preview cards; tap one to switch at once. */
    private fun pickMapStyle() {
        val cur = MapStyles.chosen(this)
        lateinit var dlg: android.app.Dialog
        val grid = android.widget.GridLayout(this).apply { columnCount = 2; setPadding(px(16), 0, px(16), px(20)) }
        for (st in MapStyles.available(this)) {
            val sel = st.id == cur.id
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(10), px(10), px(10), px(12))
                background = Ui.pressable(this@MainActivity, if (sel) Ui.PRIMARY_C else Ui.SURFACE_HI, 16, if (sel) Ui.PRIMARY else 0)
                isClickable = true
                setOnClickListener { dlg.dismiss(); MapStyles.setCurrent(this@MainActivity, st.id); MapStyles.apply(this@MainActivity, map); toast("Map: ${st.title}") }
                // preview: a real tile of where the map is now (drawn colours until it arrives)
                addView(object : View(this@MainActivity) {
                    val pt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    var tile: android.graphics.Bitmap? = null
                    init {
                        val c = map.mapCenter; val url = MapStyles.previewUrl(st, c.latitude, c.longitude)
                        previewCache[url]?.let { tile = it } ?: io.execute {
                            val b = try { (java.net.URL(url).openConnection() as java.net.HttpURLConnection).run {
                                setRequestProperty("User-Agent", org.osmdroid.config.Configuration.getInstance().userAgentValue); connectTimeout = 8000; readTimeout = 8000
                                inputStream.use { android.graphics.BitmapFactory.decodeStream(it) } } } catch (e: Exception) { null }
                            if (b != null) { previewCache[url] = b; post { tile = b; invalidate() } }
                        }
                    }
                    override fun onDraw(cv: android.graphics.Canvas) {
                        val w = width.toFloat(); val h = height.toFloat(); val r = px(10).toFloat()
                        val clip = android.graphics.Path().apply { addRoundRect(0f, 0f, w, h, r, r, android.graphics.Path.Direction.CW) }
                        cv.save(); cv.clipPath(clip)
                        tile?.let { b ->   // centre crop, with the style's colour filter
                            val sc = maxOf(w / b.width, h / b.height); val dw = b.width * sc; val dh = b.height * sc
                            val p = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { colorFilter = MapStyles.colorFilter(st) }
                            cv.drawBitmap(b, null, android.graphics.RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
                            cv.restore(); return
                        }
                        pt.style = android.graphics.Paint.Style.FILL; pt.color = st.swatch[0]; cv.drawRect(0f, 0f, w, h, pt)
                        pt.color = st.swatch[2]; cv.drawCircle(w * 0.18f, h * 0.2f, h * 0.55f, pt)
                        pt.color = st.swatch[1]; cv.drawOval(w * 0.55f, h * 0.5f, w * 1.1f, h * 1.2f, pt)
                        pt.style = android.graphics.Paint.Style.STROKE; pt.strokeWidth = px(4).toFloat(); pt.strokeCap = android.graphics.Paint.Cap.ROUND
                        pt.color = Color.rgb(20, 90, 255); cv.drawLine(w * 0.1f, h * 0.85f, w * 0.45f, h * 0.15f, pt)
                        pt.color = Color.rgb(235, 30, 45); cv.drawLine(w * 0.35f, h * 0.9f, w * 0.7f, h * 0.25f, pt)
                        cv.restore()
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, px(96)))
                addView(Ui.text(this@MainActivity, 14f, if (sel) Ui.ON_PRIMARY_C else Ui.ON, 500).apply { text = st.title + if (sel) "  ✓" else ""; setPadding(px(2), px(8), 0, 0); maxLines = 1 })
                addView(Ui.text(this@MainActivity, 12f, Ui.MUTED).apply { text = MapStyles.provider(st); setPadding(px(2), px(2), 0, 0); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            grid.addView(card, android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                width = 0; setMargins(px(4), px(4), px(4), px(4))
            })
        }
        dlg = Ui.sheet(this, "Map colours", android.widget.ScrollView(this).apply { addView(grid) }, tall = true); dlg.show()
    }
    private fun openWebsite() {
        val r = resort?.resort ?: run { toast("Pick a resort first"); return }
        val url = SkiData.website(r) ?: run {
            toast("No website mapped for ${r.name}. Searching for it…")
            "https://www.google.com/search?q=" + java.net.URLEncoder.encode("${r.name} ski resort official website", "UTF-8")
        }
        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) { toast("No browser found") }
    }

    private fun show(m: ResortMap) {
        resort = m; renderFav(); graph = null
        io.execute {   // heavy for big resorts: off the main thread; terrain heights (cached) cap uphill walks
            val cached = Elevations.cached(this, m)
            val g = SkiGraph(m, cached); main.post { if (resort === m) { graph = g; updatePosition() } }
            loadPlaces(m)
            if (cached == null && online()) Elevations.fetch(this, m)?.let { e -> val g2 = SkiGraph(m, e); main.post { if (resort === m) { graph = g2; lastRouteFrom = null; updatePosition() } } }
        }
        // the watch link follows the resort shown here (it used to keep its own, so the watch could get another one)
        if (BridgeService.chosen != m.resort) { BridgeService.chosen = m.resort; BridgeService.chosenChanged = true }
        current = null; target = null; route = null
        forecast = null; renderForecast()
        lastRouteFrom = null; BridgeService.nav = null
        map.overlays.removeAll { it is Polyline }
        // big resorts have thousands of lines: only the ones in view are on the map, made when first needed (see updatePistes)
        attachedPistes = emptyList()
        pisteLines = m.elements.map { e -> PisteLine(e, e.lat.min(), e.lat.max(), e.lon.min(), e.lon.max()) }
        updatePistes()
        // names along runs and lifts, above the lines and below the markers
        map.overlays.removeAll { it is PisteLabels }
        labels = PisteLabels(m.elements, { colour(it) }, resources.displayMetrics.density).apply { isEnabled = getSharedPreferences("ui", 0).getBoolean("labels", true) }
        map.overlays.add(map.overlays.indexOfFirst { it !is Polyline && it !is org.osmdroid.views.overlay.MapEventsOverlay && it !== wx }.let { if (it < 0) map.overlays.size else it }, labels!!)
        refreshStatusDots()
        updatePosition(); map.invalidate()
        if (cond?.info?.resort != m.resort) { cond = null; renderLink() }
        refreshStatusDots()
        loadConditions(m)
        findWebcams(m)
    }

    private class PisteLine(val e: Element, val s: Double, val n: Double, val w: Double, val east: Double) {
        var casing: Polyline? = null; var line: Polyline? = null; var coarse: Polyline? = null
    }
    private var pisteLines: List<PisteLine> = emptyList()
    private var attachedPistes: List<Polyline> = emptyList()
    private val pisteTick = Runnable { updatePistes() }
    private fun pistesSoon() { main.removeCallbacks(pisteTick); main.postDelayed(pisteTick, 120) }
    private fun pistePoly(e: Element, step: Int, width: Float, col: Int, tap: Boolean) = Polyline(map).apply {
        val idx = (e.lat.indices step step).toMutableList().also { if (it.last() != e.lat.lastIndex) it += e.lat.lastIndex }
        setPoints(idx.map { GeoPoint(e.lat[it], e.lon[it]) })
        outlinePaint.color = col; outlinePaint.strokeWidth = width; outlinePaint.strokeCap = Paint.Cap.ROUND
        if (e.isLift && tap) outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(22f, 9f), 0f)
        title = (if (e.isLift) "Lift: " else "Run: ") + e.name + (if (!e.isLift && e.kind.isNotBlank()) " (${e.kind})" else "")
        setOnClickListener { _, _, _ -> if (tap) { liftTapped(e); true } else false }
    }
    /** Put on the map only the runs and lifts in view (+ a margin); zoomed out on a big resort: thin simplified lines, no casing. */
    private fun updatePistes() {
        if (isFinishing || isDestroyed || map.repository == null) return
        val bb = map.boundingBox
        val dLat = (bb.latNorth - bb.latSouth) * 0.3; val dLon = (bb.lonEast - bb.lonWest) * 0.3
        val detail = map.zoomLevelDouble >= 13.5 || pisteLines.size < 250
        val casings = ArrayList<Polyline>(); val lines = ArrayList<Polyline>()
        for (p in pisteLines) {
            if (p.n < bb.latSouth - dLat || p.s > bb.latNorth + dLat || p.east < bb.lonWest - dLon || p.w > bb.lonEast + dLon) continue
            val e = p.e
            if (detail) {
                casings += p.casing ?: pistePoly(e, 1, if (e.isLift) 14f else 15f, Color.WHITE, false).also { p.casing = it }
                lines += p.line ?: pistePoly(e, 1, if (e.isLift) 7f else 9f, colour(e), true).also { p.line = it }
            } else lines += p.coarse ?: pistePoly(e, maxOf(1, e.lat.size / 12), if (e.isLift) 3f else 5f, colour(e), true).also { p.coarse = it }
        }
        fun lift(p: Polyline) = p.title.startsWith("Lift")
        val now = casings.filterNot(::lift) + lines.filterNot(::lift) + casings.filter(::lift) + lines.filter(::lift)   // lifts (white-cased) drawn over runs
        if (now == attachedPistes) return
        map.overlays.removeAll(attachedPistes.toSet()); map.overlays.addAll(0, now); attachedPistes = now
        if (hlLines.isNotEmpty()) { map.overlays.removeAll(hlLines.toSet()); map.overlays.addAll(0, hlLines) }   // highlight stays under the pistes
        map.invalidate()
    }

    private fun refreshConditions() {
        val m = resort ?: return
        if (condLoading && condFor == m.resort) return
        loadConditions(m); toast("Refreshing conditions…")
    }

    /** Fetches weather (Open-Meteo) and lift/slope status straight from the phone: no watch link needed. */
    private fun loadConditions(m: ResortMap) {
        if (condLoading && condFor == m.resort) return
        condLoading = true; condFor = m.resort; renderLink()
        io.execute {
            val info = infoFromMap(m)
            val top = try { OpenMeteo.weather(info.topLat, info.topLon, info.topEle) } catch (e: Exception) { null }
            val base = try { OpenMeteo.weather(info.baseLat, info.baseLon, info.baseEle) } catch (e: Exception) { null }
            // Open-Meteo sometimes answers "too many requests": try again a little later before giving up
            val fc = (0..2).firstNotNullOfOrNull { k -> if (k > 0) Thread.sleep(2500L * k); try { Forecast.days(info.topLat, info.topLon, info.topEle, 14) } catch (e: Exception) { null } }
            main.post { if (resort?.resort == m.resort) { forecast = fc; renderForecast() } }
            val live = statusProviders.firstNotNullOfOrNull { p -> try { p.status(m.resort) } catch (e: Exception) { null } }
            val d = here?.let { distanceM(it.latitude, it.longitude, m.resort.lat, m.resort.lon) } ?: 0.0
            val c = Conditions(info, top, base, live, d, System.currentTimeMillis())
            main.post { if (condFor == m.resort) condLoading = false; if (resort?.resort == m.resort) cond = c; renderLink(); refreshStatusDots() }
            SnowWidget.save(this, resort = m.resort.name,
                lifts = if (live?.liftsOpen != null) "${live.liftsOpen}/${live.liftsTotal ?: info.liftsTotal}" else "${info.liftsTotal}",
                snowCm = live?.snowTopCm ?: top?.snowDepthCm, topC = top?.tempC, newCm = top?.newSnow24hCm, days = fc,
                top = Triple(info.topLat, info.topLon, info.topEle))
        }
    }

    private fun updatePosition() {
        val m = resort ?: return
        val l = here
        title.text = m.resort.name + (if (autoPick) "" else "  ·  pinned") + "  ▾"
        if (l == null) { where.text = "Waiting for GPS…"; return }
        val far = distanceM(l.latitude, l.longitude, m.resort.lat, m.resort.lon)
        current = onPiste.locate(m, l, current)
        val cur = current
        val w = when {
            cur != null -> Packets.where(cur.name, if (cur.isLift) "LIFT" else cur.kind.ifBlank { "RUN" })
            far > 5000 -> Packets.where(m.resort.name, "%.0f KM".format(far / 1000))
            else -> Packets.where("OFF PISTE", "")
        }
        if (!w.contentEquals(BridgeService.where)) { BridgeService.where = w; BridgeService.pushWhere() }
        if (meets.isNotEmpty()) pushMeet()
        where.text = when {
            cur != null -> SpannableStringBuilder("●  ").apply {
                setSpan(ForegroundColorSpan(colour(cur)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(if (cur.isLift) "On lift " else "On run "); append(cur.name)
                if (!cur.isLift && cur.kind.isNotBlank()) append(" · ").append(cur.kind)
                if (!cur.isLift && Chat.topSpeed > 0) append(" · 🏁 ${Chat.topSpeed} km/h")
            }
            far > 5000 -> "%.0f km away".format(far / 1000)
            else -> "Off piste"
        }
        val t = target
        if (t == null) { routeText.visibility = View.GONE; navBtn.visibility = View.GONE; routeCard.visibility = View.GONE; return }
        navBtn.visibility = View.GONE
        val g = graph
        if (g != null && cur != null && cur !== lastRouteFrom && t.kind != "friend") {   // moved to another run/lift: route again from here
            lastRouteFrom = cur
            route = if (cur === t) emptyList() else g.route(cur, t) ?: route
            drawRoute(l)
        }
        pushNav(l)
        if (approachTo != null && (approachFrom?.distanceTo(l) ?: 0f) > 250) drawRoute(l)   // moved on: route the way there again
        val d = distanceM(l.latitude, l.longitude, t.lat[0], t.lon[0])
        val sb = StringBuilder("➜ ").append(t.name).append("  %.1f km".format(d / 1000))
        approach?.let { a ->
            sb.append("\n").append(modeIcon(effMode(a.distM))).append(" ").append(fmtLeg(a)).append(if (t.kind == "friend") "  ·  tap to change" else " to the slopes  ·  tap to change")
        }
        if (current === t) sb.append(" · you're on it")
        routeText.text = sb; routeText.visibility = View.GONE   // route lives in the route card now
        updateRouteCard()
        navBtn.visibility = View.GONE
    }

    // --- lifts / slopes list with open-closed status ---
    private fun liftIcon(kind: String) = when (kind.lowercase()) {
        "chair_lift", "chairlift", "mixed_lift" -> R.drawable.ic_lift_chair
        "gondola", "funitel" -> R.drawable.ic_lift_gondola
        "cable_car", "funicular" -> R.drawable.ic_lift_cablecar
        "magic_carpet", "conveyor" -> R.drawable.ic_lift_carpet
        else -> R.drawable.ic_lift_drag   // t-bar, j-bar, platter, rope tow, drag lift
    }
    private fun liftType(e: Element): String {
        val k = e.kind.lowercase()
        val t = when (k) {
            "chair_lift", "chairlift" -> "chairlift"; "mixed_lift" -> "chair + gondola"; "gondola" -> "gondola"; "cable_car" -> "cable car"
            "funicular" -> "funicular"; "t-bar" -> "T-bar"; "j-bar" -> "J-bar"; "platter" -> "platter lift"; "rope_tow" -> "rope tow"
            "magic_carpet" -> "magic carpet"; "drag_lift" -> "drag lift"; "" -> "lift"; else -> k.replace('_', ' ')
        }
        val seats = if (e.seats > 0) (if (k == "gondola" || k == "cable_car") "${e.seats}-person " else "${e.seats}-seat ") else ""
        val extra = listOfNotNull(if (e.bubble) "bubble" else null, if (e.heated) "heated" else null)
        return (seats + t).replaceFirstChar { it.uppercase() } + if (extra.isEmpty()) "" else " (" + extra.joinToString(", ") + ")"
    }
    private fun diffName(k: String) = when (k) {
        "novice" -> "Beginner"; "easy" -> "Easy · blue"; "intermediate" -> "Intermediate · red"; "advanced" -> "Advanced · black"
        "expert" -> "Expert · double black"; "freeride" -> "Freeride"; "extreme" -> "Extreme"; "" -> "Difficulty not mapped"; else -> k.replaceFirstChar { it.uppercase() }
    }
    private fun normName(s: String) = Translit.toAscii(s).lowercase().replace(Regex("[^a-z0-9]"), "")

    private var labels: PisteLabels? = null
    /** Green/red dots on the map from the same live status as the lift and slope lists. */
    private fun refreshStatusDots() {
        val l = labels ?: return; val m = resort ?: return
        val live = cond?.status
        if (live == null) { l.status = emptyMap(); liveById = emptyMap(); map.invalidate(); return }
        io.execute {   // name matching for thousands of lines: not on the main thread
            val st = m.elements.associateWith { liftOpen(it, live) }.filterValues { it >= 0 }
            liveById = st.mapKeys { it.key.id }
            main.post { if (labels === l) { l.status = st; map.invalidate() } }
        }
    }

    /** 1 open, 0 closed, -1 not known. Uses a per-lift source when there is one, else the resort's count when it settles it (all or none open). */
    private fun liftOpen(e: Element, live: LiveStatus?): Int {
        if (e.osmStatus in setOf("disused", "abandoned", "proposed", "planned", "construction")) return 0
        (if (e.isLift) live?.perLift else live?.perRun)?.let { per -> matchStatus(e, per)?.let { return it } }
        val open = (if (e.isLift) live?.liftsOpen else live?.runsOpen ?: live?.kmOpen) ?: return -1
        val total = (if (e.isLift) live?.liftsTotal else live?.runsTotal ?: live?.kmTotal) ?: return -1
        return when { open == 0 -> 0; total > 0 && open >= total -> 1; else -> -1 }
    }

    /** Official names ("Cabin", "Banderitsa 1") vs OpenStreetMap names ("BANSKO - BANDERISHKA POLYANA"): exact, then contained, then by type. */
    private fun matchStatus(e: Element, per: Map<String, String>): Int? {
        val n = normName(e.name)
        fun v(s: String): Int? = when (s) { "open" -> 1; "unknown", "" -> null; else -> 0 }   // "preparation" counts as closed
        per.entries.firstOrNull { normName(it.key) == n }?.let { return v(it.value) ?: -1 }
        // OSM often has "A, B" or "X - Y": try every part
        val parts = e.name.split(",", " - ", "/").map { normName(it) }.filter { it.length >= 4 }
        per.entries.firstOrNull { o -> val k = normName(o.key); k.length >= 4 && parts.any { it == k || it.startsWith(k) || k.startsWith(it) } }?.let { return v(it.value) ?: -1 }
        per.entries.firstOrNull { o -> val k = normName(o.key); k.length >= 5 && (n.contains(k) || k.contains(n)) }?.let { return v(it.value) ?: -1 }
        // the only gondola / cabin
        if (e.isLift && e.kind == "gondola") per.entries.firstOrNull { normName(it.key) in setOf("cabin", "gondola", "kabinkov", "kabina") }?.let { return v(it.value) ?: -1 }
        return null
    }

    private fun showStatusList(lifts: Boolean) {
        val m = resort ?: run { toast("No resort loaded"); return }
        val live = cond?.status
        // one row per named lift/run (OSM often splits one into several pieces)
        val els = m.elements.filter { it.isLift == lifts && it.osmStatus !in setOf("proposed", "planned") }
            .groupBy { if (it.name == "LIFT" || it.name == "RUN") "#${it.id}" else it.name + "|" + it.kind }.values
            .map { g -> g.maxBy { it.length } to g.sumOf { it.length } }
        val st = els.map { (e, _) -> liftOpen(e, live) }
        val order = els.indices.sortedWith(compareBy<Int>({ -st[it] }, { if (lifts) els[it].first.kind else diffOrder(els[it].first.kind) }, { els[it].first.name }))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        val open = st.count { it == 1 }; val closed = st.count { it == 0 }
        val head = when {
            live?.perLift != null && lifts -> "Live status per lift from ${live.source}: ${live.liftsOpen} of ${live.liftsTotal} open." +
                if (st.contains(-1)) " Grey = a mapped lift we couldn't match to the resort's list." else ""
            live?.perRun != null && !lifts -> "Live status per slope from ${live.source}: ${live.runsOpen} of ${live.runsTotal} open." +
                if (st.contains(-1)) " Grey = a mapped slope we couldn't match to the resort's list." else ""
            lifts && live?.liftsOpen != null -> "${live.liftsOpen} of ${live.liftsTotal} lifts open today (${live.source})." +
                if (st.contains(-1)) " The resort doesn't publish which ones, so those show grey." else ""
            !lifts && live?.kmOpen != null -> "${live.kmOpen} of ${live.kmTotal} km of slopes open today (${live.source})." +
                if (st.contains(-1)) " Which slopes isn't published, so those show grey." else ""
            else -> "No open/closed report for this resort today. Grey = not known."
        }
        lateinit var dlg: android.app.Dialog
        list.addView(Ui.text(this, 13f, MUTED).apply { text = head; setLineSpacing(0f, 1.2f); setPadding(px(24), 0, px(24), px(10)) })
        for (i in order) {
            val (e, len) = els[i]; val s = st[i]
            val col = when (s) { 1 -> Color.rgb(46, 204, 113); 0 -> Color.rgb(239, 68, 68); else -> Color.rgb(120, 126, 138) }
            val icon = FrameLayout(this).apply {
                background = Ui.shape(this@MainActivity, Color.argb(40, Color.red(col), Color.green(col), Color.blue(col)), 20)
                addView(Ui.icon(this@MainActivity, if (lifts) liftIcon(e.kind) else R.drawable.ic_run, col), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            val name = if (e.name == "LIFT" || e.name == "RUN") (if (lifts) "Unnamed " + liftType(e).lowercase() else "Unnamed run") else e.name
            val sub = if (lifts) liftType(e) + " · " + "%.1f km".format(len / 1000)
                      else diffName(e.kind) + " · " + "%.1f km".format(len / 1000)
            val row = Ui.row(this, name, sub, icon, when (s) { 1 -> "Open"; 0 -> if (e.osmStatus.isNotBlank()) "Out of service" else "Closed"; else -> "—" })
            // difficulty colour bar for slopes
            if (!lifts) row.addView(View(this).apply { background = Ui.shape(this@MainActivity, colour(e), 3) }, 1, LinearLayout.LayoutParams(px(6), px(36)).apply { marginEnd = px(12) })
            (row.getChildAt(row.childCount - 1) as? TextView)?.setTextColor(col)
            // same as search: show it on the map (highlighted) with its card
            row.isClickable = true; row.setOnClickListener { dlg.dismiss(); val k = e.lat.size / 2; focusOn(e.lat[k], e.lon[k]); liftTapped(e) }
            row.tag = (name + " " + sub).lowercase()
            list.addView(row)
        }
        // the resort's own total wins over what we could match lift by lift (e.g. 8 of 12 open, but only 2 matched by name)
        val title = when {
            lifts && live?.liftsOpen != null -> "Lifts · ${live.liftsOpen} of ${live.liftsTotal ?: els.size} open"
            !lifts && live?.runsOpen != null -> "Slopes · ${live.runsOpen} of ${live.runsTotal ?: els.size} open"
            !lifts && live?.kmOpen != null -> "Slopes · ${live.kmOpen} of ${live.kmTotal} km open"
            else -> (if (lifts) "Lifts · $open open" else "Slopes · $open open") + (if (closed > 0) " · $closed closed" else "")
        }
        dlg = Ui.sheet(this, title, android.widget.ScrollView(this).apply { addView(list) }, tall = true, onSearch = { q ->
            for (i in 1 until list.childCount) list.getChildAt(i).let { v -> v.visibility = if (q.isEmpty() || (v.tag as? String)?.contains(q.lowercase()) == true) View.VISIBLE else View.GONE }
        }); dlg.show()
    }
    private fun diffOrder(k: String) = listOf("novice", "easy", "intermediate", "advanced", "expert", "freeride", "extreme").indexOf(k).let { if (it < 0) 9 else it }

    // --- Places (POI) in the current resort ---
    private var poiMarker: Marker? = null
    /** Background download (cached 7 days) with a thin progress bar under the conditions header. */
    private fun loadPlaces(m: ResortMap) {
        places = null
        main.post { poiBar.visibility = View.VISIBLE }
        val p = try { Poi.load(this, m) } catch (e: Exception) { null }
        main.post { if (resort === m) { places = p; poiBar.visibility = View.GONE } }
    }
    private fun poiSheet() {
        val m = resort ?: run { toast("No resort loaded"); return }
        val ready = places
        if (ready == null) toast("Loading places…")
        io.execute {
            val r = if (ready != null) Result.success(ready) else try { Result.success(Poi.load(this, m)) } catch (e: Exception) { Result.failure(e) }
            main.post {
                if (resort !== m || isFinishing) return@post
                val list = r.getOrElse { toast(it.message ?: "Couldn't load places"); return@post }
                places = list
                if (list.isEmpty()) { toast("No places mapped in ${m.resort.name}"); return@post }
                val l = here
                fun d(p: Poi.P) = if (l == null) distanceM(m.resort.lat, m.resort.lon, p.lat, p.lon) else distanceM(l.latitude, l.longitude, p.lat, p.lon)
                val sorted = list.sortedBy { d(it) }
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(12)) }
                lateinit var dlg: android.app.Dialog
                for (p in sorted) {
                    val icon = TextView(this).apply { text = p.emoji; textSize = 22f; gravity = Gravity.CENTER }
                    val dist = d(p).let { if (it < 1000) "%.0f m".format(it) else "%.1f km".format(it / 1000) }
                    val row = Ui.row(this, p.name, if (p.name == p.type) dist else "${p.type} · $dist", icon, null)
                    row.isClickable = true; row.setOnClickListener { dlg.dismiss(); showPoi(p) }
                    row.tag = (p.name + " " + p.type).lowercase()
                    box.addView(row)
                }
                dlg = Ui.sheet(this, "Places · ${m.resort.name}", android.widget.ScrollView(this).apply { addView(box) }, tall = true, onSearch = { q ->
                    for (i in 0 until box.childCount) box.getChildAt(i).let { v -> v.visibility = if (q.isEmpty() || (v.tag as? String)?.contains(q.lowercase()) == true) View.VISIBLE else View.GONE }
                }); dlg.show()
            }
        }
    }
    /** One search for lifts, runs and places of the current resort, nearest first. */
    /** host: the activity showing the sheet; pick: what a tap does there (null = this 2D map). */
    fun searchAll(h: android.app.Activity = this, pick: ((Double, Double, String) -> Unit)? = null) {
        val m = resort ?: run { toast("No resort loaded"); return }
        val l = here
        fun d(lat: Double, lon: Double) = if (l == null) distanceM(m.resort.lat, m.resort.lon, lat, lon) else distanceM(l.latitude, l.longitude, lat, lon)
        fun km(x: Double) = if (x < 1000) "%.0f m".format(x) else "%.1f km".format(x / 1000)
        class Hit(val title: String, val sub: String, val lead: View, val dist: Double, val go: () -> Unit)
        val liftHits = ArrayList<Hit>(); val runHits = ArrayList<Hit>(); val placeHits = ArrayList<Hit>()
        val seen = HashSet<String>()
        for (e in m.elements) {
            if (e.name.isBlank() || e.name == "LIFT" || e.name == "RUN" || !seen.add("${e.isLift}|${e.name}")) continue
            val k = e.lat.size / 2; val dd = d(e.lat[k], e.lon[k])
            val st = MainActivity.liveById[e.id]
            val lead = Ui.icon(h, if (e.isLift) liftIcon(e.kind) else R.drawable.ic_run, if (e.isLift) Ui.ON else colour(e))
            (if (e.isLift) liftHits else runHits).add(Hit(e.name, (if (e.isLift) liftType(e) else diffName(e.kind)) + (if (st == 0) " · closed" else if (st == 1) " · open" else "") + " · " + km(dd), lead, dd) { if (pick != null) pick(e.lat[k], e.lon[k], e.name) else { focusOn(e.lat[k], e.lon[k]); liftTapped(e) } })
        }
        for (p in places.orEmpty()) {
            val dd = d(p.lat, p.lon)
            placeHits.add(Hit(p.name, (if (p.name == p.type) "" else p.type + " · ") + km(dd), TextView(h).apply { text = p.emoji; textSize = 20f; gravity = Gravity.CENTER }, dd) { if (pick != null) pick(p.lat, p.lon, p.name) else showPoi(p) })
        }
        if (liftHits.isEmpty() && runHits.isEmpty() && placeHits.isEmpty()) { toast("Nothing mapped here yet"); return }
        val box = LinearLayout(h).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(12)) }
        lateinit var dlg: android.app.Dialog
        // sections: lifts, runs, then places; nearest first in each
        for ((head, list) in listOf("Lifts" to liftHits, "Runs" to runHits, "Places" to placeHits)) {
            if (list.isEmpty() && !(head == "Places" && places == null)) continue
            box.addView(Ui.text(h, 13f, MUTED, 600).apply { text = "${head.uppercase()} · ${list.size}"; letterSpacing = 0.08f; setPadding(px(24), px(14), px(24), px(4)) })
            if (head == "Places" && places == null) box.addView(Ui.text(h, 12f, MUTED).apply { text = "Still downloading…"; setPadding(px(24), px(4), px(24), px(8)) })
            for (x in list.sortedBy { it.dist }) {
                val row = Ui.row(h, x.title, x.sub, x.lead, null)
                row.isClickable = true; row.setOnClickListener { dlg.dismiss(); x.go() }
                row.tag = (x.title + " " + x.sub + " " + head).lowercase()
                box.addView(row)
            }
        }
        dlg = Ui.sheet(h, "Search ${m.resort.name}", android.widget.ScrollView(h).apply { addView(box) }, tall = true, onSearch = { q ->
            for (i in 0 until box.childCount) box.getChildAt(i).let { v -> if (v.tag != null) v.visibility = if (q.isEmpty() || (v.tag as String).contains(q.lowercase())) View.VISIBLE else View.GONE }
        }); dlg.show()
    }
    private fun showPoi(p: Poi.P) {
        poiMarker?.let { map.overlays.remove(it) }
        poiMarker = Marker(map).apply {
            position = GeoPoint(p.lat, p.lon); title = "${p.emoji} ${p.name}"; snippet = p.type
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            setOnMarkerClickListener { _, _ -> poiActions(p); true }
        }
        map.overlays.add(poiMarker); focusOn(p.lat, p.lon); map.invalidate()
        poiActions(p)
    }
    private fun poiActions(p: Poi.P) {
        lateinit var dlg: android.app.Dialog
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(12)) }
        box.addView(actionRow(R.drawable.ic_route, "Route here", "Down the runs and up the lifts") { dlg.dismiss(); routeToFriend(Chat.Friend("poi", p.name, p.lat, p.lon, System.currentTimeMillis(), "")); followUid = null; fitRoute() })
        box.addView(actionRow(R.drawable.ic_remove, "Remove the marker", null, tint = Ui.DANGER) { dlg.dismiss(); poiMarker?.let { map.overlays.remove(it) }; poiMarker = null; map.invalidate() })
        dlg = Ui.sheet(this, "${p.emoji} ${p.name}", box); dlg.show()
    }

    private fun pickLift() {
        val m = resort ?: run { toast("No resort loaded"); return }
        val l = here
        val all = m.elements.filter { it.name.isNotBlank() }
            .sortedWith(compareBy<Element>({ !it.isLift }, { if (l == null) 0.0 else distanceM(l.latitude, l.longitude, it.lat[0], it.lon[0]) }))
        if (all.isEmpty()) { toast("Nothing mapped here"); return }
        val rows = all.map { (if (it.isLift) "🚡  " else "⛷  ") + it.name to listOfNotNull(
            if (!it.isLift && it.kind.isNotBlank()) it.kind else null,
            l?.let { h -> "%.1f km".format(distanceM(h.latitude, h.longitude, it.lat[0], it.lon[0]) / 1000) }).joinToString(" · ") }
        choose("Route to a lift or run", rows) { i -> setTarget(all[i]) }
    }

    /** Sheet row with a round tinted icon; greyed and inert when disabled. */
    private fun actionRow(icon: Int, title: String, sub: String?, enabled: Boolean = true, tint: Int = Ui.PRIMARY, f: () -> Unit): View {
        val lead = FrameLayout(this).apply {
            background = Ui.shape(this@MainActivity, Ui.SURFACE_TOP, 20)
            addView(Ui.icon(this@MainActivity, icon, tint).apply { setPadding(px(9), px(9), px(9), px(9)) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        return Ui.row(this, title, sub, lead).apply {
            if (enabled) { isClickable = true; setOnClickListener { f() } } else alpha = 0.38f
        }
    }

    /** Tap on a lift or run: what it is, its status, route there, webcams. Same bottom sheet style as the rest of the app. */
    /** Find a run or lift by name in the resort shown (big resorts are hard to search by eye). */
    private fun searchPistes() {
        val m = resort ?: run { pickResort(typing = true); return }   // no resort here: 🔍 searches resorts
        val all = m.elements.filter { it.name.isNotBlank() }.distinctBy { it.name.trim().lowercase() + it.isLift }.sortedBy { it.name.lowercase() }
        var shown = all
        lateinit var dlg: android.app.Dialog
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup?): View {
                val e = shown[i]
                return Ui.row(this@MainActivity, e.name, (if (e.isLift) "Lift" else "Run") + (if (e.kind.isNotBlank()) " · ${e.kind}" else ""),
                    View(this@MainActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour(e)) }; layoutParams = LinearLayout.LayoutParams(px(14), px(14)) })
            }
        }
        val search = Ui.field(this, "Search ${all.size} runs and lifts").apply {
            background = Ui.shape(this@MainActivity, Ui.SURFACE_HI, 28)
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.ic_search)?.mutate()?.apply { setTint(Ui.MUTED) }, null, null, null)
            compoundDrawablePadding = px(12); setPadding(px(16), px(14), px(16), px(14))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(t: android.text.Editable?) {
                    val q = Translit.toAscii(t?.toString() ?: "").lowercase().trim()
                    shown = if (q.isEmpty()) all else all.filter { Translit.toAscii(it.name).lowercase().contains(q) || it.kind.lowercase().contains(q) }
                    adapter.notifyDataSetChanged()
                }
            })
        }
        val list = android.widget.ListView(this).apply {
            this.adapter = adapter; divider = null; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setOnItemClickListener { _, _, i, _ ->
                val e = shown[i]; dlg.dismiss()
                val k = e.lat.size / 2; focusOn(e.lat[k], e.lon[k]); liftTapped(e)
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(16), 0, px(16), px(8)) })
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        dlg = Ui.sheet(this, "Runs and lifts", box, tall = true); dlg.show()
    }

    private val eleCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()
    /** Top and bottom height (m) of a run / lift (all its parts with the same name); cached; answer on the main thread. Used by 2D and 3D. */
    fun topBottom(m: ResortMap, e: Element, cb: (Pair<Int, Int>?) -> Unit) {
        val key = e.name + "|" + e.kind + "|" + e.isLift + "|" + e.id.takeIf { e.name == "LIFT" || e.name == "RUN" }
        if (eleCache.containsKey(key)) { cb(eleCache[key]); return }
        val segs = if (e.name == "LIFT" || e.name == "RUN") listOf(e) else m.elements.filter { it.name == e.name && it.kind == e.kind && it.isLift == e.isLift }
        val ends = segs.flatMap { listOf(it.lat.first() to it.lon.first(), it.lat.last() to it.lon.last()) }.distinct().take(40)
        io.execute {
            val h = try { OpenMeteo.elevations(ends).let { l -> l.max().toInt() to l.min().toInt() } } catch (x: Exception) { null }
            if (h != null) eleCache[key] = h
            main.post { cb(h) }
        }
    }
    /** GPS refresh slider (battery vs accuracy) + "turn GPS off while the phone is still". */
    private fun gpsSheet() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(20)) }
        val name = Ui.text(this, 18f, Ui.ON, 600); val info = Ui.text(this, 14f, Ui.MUTED).apply { setPadding(0, px(2), 0, px(8)) }
        fun show(v: Int) { name.text = "GPS position every $v s"; info.text = Gps.describe(v) + " · day tracking every ${maxOf(1, (v * 0.6).toInt())} s" }
        show(Gps.secs(this))
        box.addView(name); box.addView(info)
        box.addView(com.google.android.material.slider.Slider(this).apply {
            valueFrom = 1f; valueTo = 60f; stepSize = 1f; value = Gps.secs(this@MainActivity).toFloat()
            setLabelFormatter { "${it.toInt()} s" }
            addOnChangeListener { _, v, _ -> show(v.toInt()) }
            addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(sl: com.google.android.material.slider.Slider) {}
                override fun onStopTrackingTouch(sl: com.google.android.material.slider.Slider) { Gps.setSecs(this@MainActivity, sl.value.toInt()) }
            })
        })
        box.addView(LinearLayout(this).apply {
            addView(Ui.text(this@MainActivity, 12f, Ui.MUTED).apply { text = "1 s · more accurate 🎯" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(Ui.text(this@MainActivity, 12f, Ui.MUTED).apply { text = "🔋 longer battery · 60 s" })
        })
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(20), 0, 0)
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@MainActivity, 16f, Ui.ON).apply { text = "Turn GPS off when the phone is still" })
                addView(Ui.text(this@MainActivity, 13f, Ui.MUTED).apply { text = "After 1.5 min without movement (lunch, queues). Back on as soon as you move. Stays on while you ride a lift."; setLineSpacing(0f, 1.15f) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(12) })
            addView(Ui.switch(this@MainActivity, Gps.motionOff(this@MainActivity)) { Gps.setMotionOff(this@MainActivity, it) })
        })
        box.addView(Ui.text(this, 12f, Ui.MUTED).apply { text = "Applies in the background (tracking, sharing, watch). The map uses fast GPS while it's on screen."; setPadding(0, px(16), 0, 0) })
        Ui.sheet(this, "GPS & battery", box).show()
    }

    /** Yellow glow under the picked run / lift (all its parts with the same name); tap the map to clear. */
    private val hlLines = ArrayList<Polyline>()
    private fun highlight(e: Element?) {
        hlLines.forEach { map.overlays.remove(it) }; hlLines.clear()
        val m = resort
        val group = if (e == null || m == null) emptyList() else if (e.name == "LIFT" || e.name == "RUN" || e.name.isBlank()) listOf(e)
            else m.elements.filter { it.name == e.name && it.kind == e.kind && it.isLift == e.isLift }
        selectedIds = group.map { it.id }.toSet()
        for (g in group) hlLines += Polyline(map).apply {     // dark edge first, so the yellow shows on light (topo/snow) maps too
            setPoints(g.lat.indices.map { GeoPoint(g.lat[it], g.lon[it]) })
            outlinePaint.color = Color.argb(150, 26, 20, 0); outlinePaint.strokeWidth = 19 * dp
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND; outlinePaint.strokeJoin = android.graphics.Paint.Join.ROUND
            infoWindow = null; setOnClickListener { _, _, _ -> false }
        }
        for (g in group) hlLines += Polyline(map).apply {
            setPoints(g.lat.indices.map { GeoPoint(g.lat[it], g.lon[it]) })
            outlinePaint.color = Color.argb(245, 255, 214, 0); outlinePaint.strokeWidth = 14 * dp
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND; outlinePaint.strokeJoin = android.graphics.Paint.Join.ROUND
            infoWindow = null; setOnClickListener { _, _, _ -> false }
        }
        if (hlLines.isNotEmpty()) map.overlays.addAll(0, hlLines)   // index 0 = under the pistes and lifts
        map.invalidate()
    }

    private fun liftTapped(e: Element) {
        val m = resort ?: return
        highlight(e)
        val s = liftOpen(e, cond?.status)
        val col = when (s) { 1 -> Color.rgb(46, 204, 113); 0 -> Color.rgb(239, 68, 68); else -> Color.rgb(120, 126, 138) }
        val len = m.elements.filter { it.name == e.name && it.kind == e.kind && it.isLift == e.isLift }.sumOf { it.length }.takeIf { e.name != "LIFT" && e.name != "RUN" } ?: e.length
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(12)) }
        lateinit var dlg: android.app.Dialog
        // what it is: icon in status colour, type or difficulty, length, status
        val icon = FrameLayout(this).apply {
            background = Ui.shape(this@MainActivity, Color.argb(40, Color.red(col), Color.green(col), Color.blue(col)), 20)
            addView(Ui.icon(this@MainActivity, if (e.isLift) liftIcon(e.kind) else R.drawable.ic_run, if (e.isLift) col else colour(e)).apply { setPadding(px(8), px(8), px(8), px(8)) },
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val info = Ui.row(this, if (e.isLift) liftType(e) else diffName(e.kind), "%.1f km".format(len / 1000) + " · " + m.resort.name, icon,
            when (s) { 1 -> "Open"; 0 -> if (e.osmStatus.isNotBlank()) "Out of service" else "Closed"; else -> "Status —" })
        (info.getChildAt(info.childCount - 1) as? TextView)?.setTextColor(col)
        box.addView(info)
        // top / bottom height (Open-Meteo elevation of the ends; cached per run/lift)
        val heights = Ui.text(this, 14f, Ui.ON).apply { setPadding(px(24), px(2), px(24), px(6)) }
        box.addView(heights)
        fun showH(h: Pair<Int, Int>?) { heights.text = if (h == null) "Top / bottom: no data" else "▲ Top ${h.first} m · ▼ Bottom ${h.second} m · ↕ ${h.first - h.second} m" }
        heights.text = "Top / bottom: loading…"
        topBottom(m, e) { showH(it) }
        box.addView(View(this).apply { setBackgroundColor(Ui.OUTLINE) }, LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { setMargins(px(24), px(4), px(24), px(4)) })
        box.addView(actionRow(R.drawable.ic_route, "Route here", "Lifts and runs to get you there") { dlg.dismiss(); setTarget(e); fitRoute() })
        box.addView(actionRow(R.drawable.ic_cam, "Webcams", "Live cameras at ${m.resort.name}") { dlg.dismiss(); openWebcams(m.resort) })
        box.addView(actionRow(if (e.isLift) R.drawable.ic_lift_gondola else R.drawable.ic_run, if (e.isLift) "All lifts" else "All slopes", "Open and closed today") { dlg.dismiss(); showStatusList(e.isLift) })
        val title = if (e.name == "LIFT" || e.name == "RUN") (if (e.isLift) "Unnamed lift" else "Unnamed run") else e.name
        dlg = Ui.sheet(this, title, box); dlg.show()
    }

    private fun openWebcams(r: Resort) {
        toast("Finding webcams…")
        io.execute {
            val url = (try { officialWebcams(r) } catch (e: Exception) { null }) ?: SkiresortInfo.webcams(r)
                ?: "https://www.google.com/search?q=" + java.net.URLEncoder.encode("${r.name} ski webcam", "UTF-8")
            main.post {
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (ex: Exception) { toast("No browser found") }
            }
        }
    }

    /** Friend we're routing to: follows them when they move to another lift or run. */
    private var followUid: String? = null
    private fun nearestElement(lat: Double, lon: Double): Element? = resort?.elements?.minByOrNull { distToLine(lat, lon, it) }
    private fun routeToFriend(f: Chat.Friend) {
        val e = nearestElement(f.lat, f.lon)
        if (graph != null && e != null && distToLine(f.lat, f.lon, e) <= 400) {
            setTarget(e); followUid = f.uid; routeFor = f.name
            fitRoute()
            toast("Route to ${f.name}, near ${e.name.takeUnless { it == "LIFT" || it == "RUN" } ?: if (e.isLift) "a lift" else "a run"}")
            return
        }
        // not on a mapped resort: road / path route straight to where they are
        val l = here ?: run { toast("Waiting for GPS"); return }
        followUid = null
        target = Element(-1, false, f.name, "friend", doubleArrayOf(f.lat, f.lat), doubleArrayOf(f.lon, f.lon))
        route = null; lastRouteFrom = null; approach = null; approachTo = null; approachFrom = null
        followUid = f.uid
        drawRoute(l); updatePosition(); map.invalidate()
        toast("Route to ${f.name} (${modeName(effMode(distanceM(l.latitude, l.longitude, f.lat, f.lon)))})")
    }
    /** Zoom out so the whole highlighted route is in view. */
    private fun fitRoute() {
        val pts = route3d.map { GeoPoint(it.first, it.second) } + listOfNotNull(here?.let { GeoPoint(it.latitude, it.longitude) })
        if (pts.size < 2) return
        try { map.zoomToBoundingBox(org.osmdroid.util.BoundingBox.fromGeoPoints(pts).increaseByScale(1.3f), true) } catch (_: Exception) {}
    }
    private fun modeName(m: String) = when (m) { "car" -> "by car"; "bike" -> "by bike"; else -> "on foot" }
    /** Called with fresh friend positions: re-route when the followed friend has moved. */
    private fun followFriend(list: List<Chat.Friend>) {
        val f = list.find { it.uid == followUid } ?: return
        val t = target ?: return
        if (t.kind == "friend") {   // off-resort: re-route when they've moved 60 m
            if (distanceM(t.lat[0], t.lon[0], f.lat, f.lon) > 60) routeToFriend(f)
            return
        }
        val e = nearestElement(f.lat, f.lon) ?: return
        if (e !== t && distToLine(f.lat, f.lon, e) <= 400) { setTarget(e); followUid = f.uid; routeFor = f.name }
    }

    /** Who/what the route is for, shown in the last step ("to reach Mitko"). */
    private var routeFor: String? = null
    /** Numbered directions: consecutive pieces of the same run/lift merged, e.g. "Take the chairlift Plato", "Ski Tomba (red)". */
    private fun steps(): List<String> {
        val r = (route ?: return emptyList()).let { p -> lastRouteFrom?.takeIf { current == null && target?.id != it.id }?.let { listOf(it) + p } ?: p }   // off the slopes: the first lift is a step too
        val out = ArrayList<String>(); var last: Element? = null
        for (e in r) {
            if (e === current) continue
            if (last != null && last.isLift == e.isLift && last.name == e.name && e.name != "RUN" && e.name != "LIFT") continue
            last = e
            val closed = if (MainActivity.liveById[e.id] == 0) " (closed now)" else ""
            out.add(if (e.isLift) {
                val type = liftType(e).substringBefore(" ·").substringBefore(",")
                if (e.name == "LIFT" || e.name.isBlank()) "Take the $type$closed" else "Take the lift ${e.name} ($type)$closed"
            } else {
                val c = when (e.kind) { "novice" -> "green"; "easy" -> "blue"; "intermediate" -> "red"; "advanced" -> "black"; "expert" -> "double black"; "freeride" -> "freeride"; else -> "" }
                val name = if (e.name == "RUN" || e.name.isBlank()) "the ${c.ifBlank { "" }} run".replace("  ", " ") else "${e.name}${if (c.isNotBlank()) " ($c)" else ""}"
                "Ski $name$closed"
            })
        }
        val dest = routeFor ?: target?.name ?: "there"
        if (out.isNotEmpty() && !out.last().contains(dest)) out[out.size - 1] = out.last() + " to reach " + dest
        return out
    }
    /** Card at the top of the sheet: how to get there, step by step. Tap = all steps, ✕ = clear the route. */
    private fun updateRouteCard() {
        val rl = routeLines()
        if (rl == null) { routeCard.visibility = View.GONE; routeListener?.invoke(); return }
        val t = target
        val km = if (t != null) here?.let { "  ·  %.1f km".format(distanceM(it.latitude, it.longitude, t.lat[0], t.lon[0]) / 1000) } ?: "" else ""
        routeCardTitle.text = "➜ " + (routeFor ?: t?.name ?: "") + km
        val lines = rl.second
        val sb = StringBuilder()
        lines.take(3).forEachIndexed { i, x -> if (i > 0) sb.append("\n"); sb.append(i + 1).append(". ").append(x) }
        if (lines.size > 3) sb.append("\n+${lines.size - 3} more · tap for all")
        routeCardText.text = sb
        routeCardText.maxLines = 8
        // while navigating it starts folded (the banner shows the next turn); ▴ brings the steps back
        val small = routeCardSmall
        routeCardText.visibility = if (small) View.GONE else View.VISIBLE
        routeFold?.text = if (small) "▴" else "▾"
        routeCard.visibility = View.VISIBLE
        routeNavBtn?.visibility = if (navOn) View.GONE else View.VISIBLE
        routeListener?.invoke()
    }
    /** Title + steps of the current route (also shown on the 3D map), or null without a route. */
    fun routeLines(): Pair<String, List<String>>? {
        val t = target ?: return null
        val lines = ArrayList<String>()
        approach?.let { a -> lines.add(modeIcon(effMode(a.distM)) + " " + fmtLeg(a) + if (t.kind == "friend") "" else " to the slopes") }
        if (current === t) lines.add("You're on it")
        lines.addAll(steps())
        if (lines.isEmpty()) lines.add(if (route == null && !approachBusy && t.kind != "friend") "No way found on the mapped runs and lifts" else "Finding the way…")
        return ("How to reach " + (routeFor ?: t.name)) to lines
    }
    /** Route to any spot (place, friend, meeting point), from the 3D map too. */
    fun routeToSpot(lat: Double, lon: Double, name: String) {
        routeToFriend(Chat.Friend("poi", name, lat, lon, System.currentTimeMillis(), "")); followUid = null; fitRoute(); updatePosition()
    }
    fun clearRoute() = clearTarget()
    /** Route to a run/lift picked on the 3D map (same resort, same element ids). */
    fun routeToElement(m: ResortMap, id: Int): Boolean {
        val r = resort ?: return false
        if (r.resort.osmId != m.resort.osmId || r.resort.osmType != m.resort.osmType) return false
        val e = r.elements.getOrNull(id) ?: return false
        setTarget(e); fitRoute(); return true
    }
    private fun directionsSheet() {
        val t = target ?: return
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(4), px(16), px(16)) }
        val st = steps()
        if (approachTo != null) list.addView(Ui.text(this, 15f, Ui.ON).apply { text = "0. Get to the slopes " + modeName(effMode(approach?.distM ?: 0.0)) + (approach?.let { "  ·  " + fmtLeg(it) } ?: ""); setPadding(0, px(8), 0, px(8)) })
        if (current === t) list.addView(Ui.text(this, 15f, Ui.ON).apply { text = "You're on it"; setPadding(0, px(8), 0, px(8)) })
        st.forEachIndexed { i, x -> list.addView(Ui.text(this, 15f, Ui.ON).apply { text = "${i + 1}. $x"; setPadding(0, px(8), 0, px(8)) }) }
        if (st.isEmpty() && current !== t) list.addView(Ui.text(this, 14f, MUTED).apply { text = "No way found on the mapped runs and lifts" })
        lateinit var d: android.app.Dialog
        if (approachTo != null) list.addView(Ui.button(this, "Way to the slopes", 1, R.drawable.ic_route) { d.dismiss(); chooseMode() }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) })
        d = Ui.sheet(this, "Directions to ${routeFor ?: t.name}", android.widget.ScrollView(this).apply { addView(list) }); d.show()
    }

    private fun setTarget(t: Element) {
        followUid = null; routeFor = null
        val l = here ?: run { toast("Waiting for GPS"); return }
        val g = graph ?: run { toast("Still preparing routes, try again in a moment"); return }
        target = t
        var from = g.start(l.latitude, l.longitude, current)
        route = from?.let { if (it.id == t.id) emptyList() else g.route(it, t) }
        if (route == null && current == null) g.lifts(l.latitude, l.longitude).take(12).firstNotNullOfOrNull { s -> g.route(s, t)?.let { s to it } }?.let { from = it.first; route = it.second }   // off the slopes: try the next lifts
        lastRouteFrom = from
        if (route == null) toast("No way found to ${t.name} on the mapped runs")
        drawRoute(l)
        updatePosition(); map.invalidate()
    }

    private fun clearTarget() {
        if (navOn) stopNav(false)
        followUid = null; target = null; route = null; lastRouteFrom = null; route3d = emptyList(); approach3d = emptyList()
        routeLine?.let { map.overlays.remove(it) }; routeLine = null; routeCase?.let { map.overlays.remove(it) }; routeCase = null; routeGlow?.let { map.overlays.remove(it) }; routeGlow = null
        approachLine?.let { map.overlays.remove(it) }; approachLine = null; approachCase?.let { map.overlays.remove(it) }; approachCase = null; approach = null; approachFrom = null; approachTo = null
        BridgeService.nav = null; BridgeService.pushNav()
        updatePosition(); map.invalidate()
    }

    // ================================================================ turn-by-turn navigation
    private fun buildNavBanner(): LinearLayout {
        navArrow = text(40f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER; minWidth = px(56) }
        navDist = text(26f, Color.WHITE, bold = true)
        navText = text(16f, Color.WHITE).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        navRest = text(13f, Color.WHITE)   // banner is dark green in day and night: white reads in both
        navVoice = text(20f, Color.WHITE).apply { setPadding(px(10), px(6), px(10), px(6)); setOnClickListener { Nav.setVoice(this@MainActivity, !Nav.voiceOn(this@MainActivity)); renderVoice() } }
        val exit = Ui.overlayButton(this, "Exit", R.drawable.ic_close) { stopNav(true) }
        navBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.rgb(20, 83, 45), 24f); elevation = px(8).toFloat()
            setPadding(px(14), px(12), px(12), px(10)); visibility = View.GONE
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(navArrow)
                addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), 0, 0, 0); addView(navDist); addView(navText) },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(navVoice)
            })
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8), 0, 0)
                addView(navRest, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(exit)
            })
        }
        return navBanner
    }
    private fun renderVoice() { navVoice.text = if (Nav.voiceOn(this)) "🔊" else "🔇" }

    private fun startNav() {
        val l = here ?: run { toast("Waiting for GPS"); return }
        if (target == null) return
        navOn = true; navSrc = null; navIdx = 0; navSaidFar = -1; navSaidNear = -1; navOff = 0; navMinIdx = -1; pisteOff = 0
        Nav.startVoice(this); renderVoice()
        topCard.visibility = View.GONE; gearPill.visibility = View.GONE; navBanner.visibility = View.VISIBLE; navBtn.visibility = View.GONE
        routeCardSmall = true; updateRouteCard()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        headingUp = false
        map.controller.setZoom(if (approach != null && effMode(approach!!.distM) == "car") 16.5 else 17.5)
        navUpdate(l)
        main.postDelayed({ navTurns.getOrNull(navIdx)?.let { t -> Nav.say(this, Nav.sayIn(distanceM(l.latitude, l.longitude, t.lat, t.lon), t)) } }, 800)
    }

    private fun stopNav(byUser: Boolean) {
        if (!navOn) return
        navOn = false
        cardHidden = false; topCard.translationX = 0f; topCard.translationY = 0f; topCard.alpha = 1f; gearPill.visibility = View.GONE
        topCard.visibility = View.VISIBLE; navBanner.visibility = View.GONE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        map.mapOrientation = 0f; updateNorth()
        Nav.stopVoice()
        updateRouteCard()
        if (byUser) toast("Navigation stopped · the route stays on the map")
    }

    /** Every GPS fix while navigating: next turn, voice, re-route, follow camera. */
    private fun navUpdate(l: Location) {
        val t = target ?: run { stopNav(false); return }
        val car = approach != null && effMode(approach!!.distM) == "car"
        // turns: road part (until the slopes) + lifts and runs
        val src = approach to route
        if (src != navSrc) {
            navSrc = src
            val onRoad = approach != null
            navTurns = (approach?.steps?.let { Nav.fromRoad(it) } ?: emptyList()).let { road ->
                val pistes = route?.takeIf { it.isNotEmpty() && t.kind != "friend" }?.let { Nav.fromPistes(it.filter { e -> e !== current }, t) } ?: emptyList()
                if (onRoad && pistes.isNotEmpty()) road.filter { it.arrow != "🏁" } + pistes else road.ifEmpty { pistes }
            }.ifEmpty { listOf(Nav.Turn(t.lat.last(), t.lon.last(), "Go to ${t.name}", "⬆", "Head to ${t.name}", false)) }
            navIdx = 0; navSaidFar = -1; navSaidNear = -1; navMinIdx = -1
        }
        val pass = if (car) 35.0 else 20.0
        // skip turns already behind you (also when a later one is closer)
        while (navIdx < navTurns.size - 1) {
            val a = navTurns[navIdx]; val b = navTurns[navIdx + 1]
            val da = distanceM(l.latitude, l.longitude, a.lat, a.lon); val db = distanceM(l.latitude, l.longitude, b.lat, b.lon)
            if (da < pass || (a.road && db < da && distanceM(a.lat, a.lon, b.lat, b.lon) > db)) navIdx++ else break
        }
        // passed a turn without coming within `pass` of it: we got close, now it's getting further away -> next one
        run {
            val dn = distanceM(l.latitude, l.longitude, navTurns[navIdx].lat, navTurns[navIdx].lon)
            if (navMinIdx != navIdx) { navMinIdx = navIdx; navMin = dn }
            navMin = minOf(navMin, dn)
            if (navIdx < navTurns.size - 1 && navMin < (if (car) 150.0 else 90.0) && dn > navMin + (if (car) 60.0 else 35.0)) { navIdx++; navMinIdx = -1 }
        }
        // off the planned runs and lifts for 3 fixes (missed a turn, took another way): route again from here
        if (approach == null || !navTurns[navIdx].road) graph?.let { g ->
            val r = route
            if (r != null && t.kind != "friend") {
                val off = (r + t).minOf { distToLine(l.latitude, l.longitude, it) }
                pisteOff = if (off > 60) pisteOff + 1 else 0
                if (pisteOff >= 3) {
                    pisteOff = 0
                    val from = g.start(l.latitude, l.longitude, current)
                    val nr = from?.let { if (it.id == t.id) emptyList() else g.route(it, t) }
                        ?: if (current == null) g.lifts(l.latitude, l.longitude).take(12).firstNotNullOfOrNull { s0 -> g.route(s0, t) } else null
                    if (nr != null && nr != r) { route = nr; lastRouteFrom = from; Nav.say(this, "Rerouting"); toast("Rerouting"); drawRoute(l); updateRouteCard(); return }
                }
            }
        }
        val turn = navTurns[navIdx]
        val d = distanceM(l.latitude, l.longitude, turn.lat, turn.lon)
        if (navIdx == navTurns.size - 1 && (d < pass || current === t)) {
            Nav.say(this, "You have arrived"); toast("You have arrived at ${t.name}"); stopNav(false); return
        }
        // voice: once a bit before the turn, once at it
        val far = if (car) 400.0 else if (turn.road) 120.0 else 150.0
        val near = if (car) 70.0 else 30.0
        if (d <= near && navSaidNear != navIdx) { navSaidNear = navIdx; navSaidFar = navIdx; Nav.say(this, turn.say) }
        else if (d <= far && navSaidFar != navIdx) { navSaidFar = navIdx; Nav.say(this, Nav.sayIn(d, turn)) }
        // off the road route for 3 fixes: route again from here
        approach?.takeIf { turn.road }?.let { a ->
            var best = Double.MAX_VALUE
            for (i in 0 until a.pts.size step 2) best = minOf(best, distanceM(l.latitude, l.longitude, a.pts[i].first, a.pts[i].second))
            navOff = if (best > (if (car) 80.0 else 45.0)) navOff + 1 else 0
            if (navOff >= 3 && !approachBusy) { navOff = 0; Nav.say(this, "Rerouting"); approachFrom = null; drawRoute(l) }
        }
        // banner
        navArrow.text = turn.arrow; navDist.text = Nav.distText(d); navText.text = turn.text
        val restM = d + (navIdx + 1 until navTurns.size).sumOf { i -> distanceM(navTurns[i - 1].lat, navTurns[i - 1].lon, navTurns[i].lat, navTurns[i].lon) }
        val speed = if (car) 13.0 else if (approach != null && effMode(approach!!.distM) == "bike") 4.5 else if (turn.road) 1.3 else 6.0
        val min = (restM / speed / 60).toInt()
        val eta = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(System.currentTimeMillis() + (restM / speed * 1000).toLong()))
        navRest.text = "${Nav.distText(restM)} · ${if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"} · arrive $eta"
        // follow: centre on you, way ahead up (GPS course when moving, else compass)
        val course = if (l.hasBearing() && l.speed > 1.5f) l.bearing else Float.NaN   // GPS course only: turning the phone doesn't turn the map
        map.controller.animateTo(GeoPoint(l.latitude, l.longitude))
        if (!course.isNaN()) map.mapOrientation = -course
        updateNorth()
        // watch: the next turn
        val res = FloatArray(2); Location.distanceBetween(l.latitude, l.longitude, turn.lat, turn.lon, res)
        BridgeService.nav = listOf(Packets.target(t.name), Packets.navKind(1, d.toInt(), res[1].toInt(), navTurns.size - navIdx, if (turn.road) 2 else if (turn.arrow == "🚡") 1 else 0,
            turn.text.replace("Turn ", "").replace(" onto", "").replace("Take the lift ", "").replace("Ski down ", "").replace("Roundabout: ", "")))
        BridgeService.pushNav()
    }

    /** Route state for the watch: next step, distance and compass bearing to where it starts. */
    private fun pushNav(l: Location) {
        if (navOn) return   // navUpdate sends the next turn
        val t = target ?: return
        val r = route
        val pk = if (current === t) Packets.nav(2, 0, 0, 0, t.isLift, t.name)
        else {
            val next = r?.firstOrNull { it !== current } ?: t
            val d = distanceM(l.latitude, l.longitude, next.lat[0], next.lon[0]).toInt()
            val res = FloatArray(2); Location.distanceBetween(l.latitude, l.longitude, next.lat[0], next.lon[0], res)
            Packets.nav(1, d, res[1].toInt(), (r?.count { it !== current } ?: 1), next.isLift, next.name)
        }
        BridgeService.nav = listOf(Packets.target(t.name), pk)
        BridgeService.pushNav()
    }

    /** car / bike / foot for the way to the slopes; "auto" = car when more than 3 km away, else on foot. */
    private fun mode(): String = getSharedPreferences("ui", 0).getString("mode", "auto")!!
    private fun effMode(distM: Double) = mode().let { if (it == "auto") (if (distM > 3000) "car" else "foot") else it }
    private fun modeIcon(m: String) = when (m) { "car" -> "🚗"; "bike" -> "🚲"; else -> "🚶" }

    private fun fmtLeg(a: RoadRoute.Leg?): String {
        if (a == null) return "no route"
        val min = (a.durS / 60).toInt()
        return "%.1f km · ".format(a.distM / 1000) + (if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min")
    }

    /** Pick car / bike / foot, with the distance and time of each way to the slopes. */
    private fun chooseMode() {
        val t = target ?: return
        val l = here ?: return
        val to = approachTo ?: GeoPoint(t.lat[0], t.lon[0])
        toast("Checking routes…")
        io.execute {
            val legs = listOf("car", "bike", "foot").associateWith { m ->
                try { RoadRoute.route(m, l.latitude, l.longitude, to.latitude, to.longitude) } catch (e: Exception) { null }
            }
            main.post {
                val cur = mode()
                fun mark(m: String) = if (cur == m) "  ✓" else ""
                choose("Way to ${t.name}", listOf(
                    "Auto" + mark("auto") to "Car when far away, else on foot",
                    "🚗  By car" + mark("car") to fmtLeg(legs["car"]),
                    "🚲  By bike" + mark("bike") to fmtLeg(legs["bike"]),
                    "🚶  On foot" + mark("foot") to fmtLeg(legs["foot"]),
                    "Navigate in Google Maps" to "Turn-by-turn with voice")) { w ->
                        if (w == 4) { openNavigation(); return@choose }
                        val m = arrayOf("auto", "car", "bike", "foot")[w]
                        getSharedPreferences("ui", 0).edit().putString("mode", m).apply()
                        legs[m]?.let { approach = it; approachFrom = l; approachTo = to; drawApproach(); updatePosition() }
                            ?: run { approachFrom = null; drawRoute(l); updatePosition() }
                    }
            }
        }
    }

    /** Turn-by-turn to the start of the route in Google Maps (or any maps app). */
    private fun openNavigation() {
        val p = approachTo ?: target?.let { GeoPoint(it.lat[0], it.lon[0]) } ?: return
        val m = when (effMode(here?.let { distanceM(it.latitude, it.longitude, p.latitude, p.longitude) } ?: 0.0)) { "bike" -> "b"; "foot" -> "w"; else -> "d" }
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=${p.latitude},${p.longitude}&mode=$m"))
        try { startActivity(i) } catch (e: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:${p.latitude},${p.longitude}?q=${p.latitude},${p.longitude}")))
        }
    }

    private fun drawRoute(l: Location) {
        routeLine?.let { map.overlays.remove(it) }; routeLine = null; routeCase?.let { map.overlays.remove(it) }; routeCase = null
        routeGlow?.let { map.overlays.remove(it) }; routeGlow = null
        val t = target ?: return
        val r = route
        // on the slopes: runs and lifts from the piste graph
        val pts = ArrayList<GeoPoint>()
        val g = graph
        if (r != null && g != null) for ((la, lo) in g.polyline(l.latitude, l.longitude, lastRouteFrom, r)) pts.add(GeoPoint(la, lo))
        else if (r != null) for (e in r) for (i in e.lat.indices) pts.add(GeoPoint(e.lat[i], e.lon[i]))
        route3d = pts.map { it.latitude to it.longitude }
        if (pts.isNotEmpty()) {
            routeGlow = casing(pts, 44f).apply { outlinePaint.color = Color.argb(90, 147, 51, 234) }; map.overlays.add(routeGlow)   // soft halo
            routeCase = casing(pts, 24f); map.overlays.add(routeCase)
            routeLine = Polyline(map).apply {
                setPoints(pts); outlinePaint.color = ROUTE; outlinePaint.strokeWidth = 14f
                outlinePaint.strokeCap = Paint.Cap.ROUND; outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            map.overlays.add(routeLine)
        }
        // getting there: real roads / paths from you to where the slope part starts
        val start = pts.firstOrNull() ?: GeoPoint(t.lat[0], t.lon[0])
        val d = distanceM(l.latitude, l.longitude, start.latitude, start.longitude)
        if (d < 120) { approach3d = emptyList(); approachLine?.let { map.overlays.remove(it) }; approachLine = null; approachCase?.let { map.overlays.remove(it) }; approachCase = null; approach = null; approachTo = null; map.invalidate(); return }
        val moved = approachFrom?.distanceTo(l) ?: Float.MAX_VALUE
        val sameEnd = approachTo?.let { distanceM(it.latitude, it.longitude, start.latitude, start.longitude) < 30 } ?: false
        if (approach != null && sameEnd && moved < 250) { drawApproach(); return }
        if (approachBusy) return
        approachBusy = true; approachFrom = l; approachTo = start
        val m = effMode(d)
        io.execute {
            val leg = try { RoadRoute.route(m, l.latitude, l.longitude, start.latitude, start.longitude) } catch (e: Exception) { null }
            main.post {
                approachBusy = false
                if (target !== t) return@post
                approach = leg
                if (leg == null && !online()) noNetRoute(t)
                else if (leg == null) toast("No ${if (m == "car") "road" else "path"} route found; showing the direct line")
                drawApproach(); updatePosition()
            }
        }
    }

    /** Offline: the slope part is already drawn (it needs no internet); the way there waits for a connection. Asks once per target, retries by itself. */
    private var offlineAskedFor: Element? = null
    private var netCb: android.net.ConnectivityManager.NetworkCallback? = null
    private fun noNetRoute(t: Element) {
        watchNetwork()
        if (offlineAskedFor === t) return
        offlineAskedFor = t
        Ui.ask(this, "No internet", "The route on the slopes works offline and is on the map. The way there by road or path needs internet, so for now you see a straight dotted line. It updates by itself when you're back online.", "Retry", cancel = "OK") {
            if (!online()) { toast("Still offline"); false } else { retryApproach(); true }
        }
    }
    private fun retryApproach() { approachFrom = null; approach = null; here?.let { drawRoute(it) } }
    private fun watchNetwork() {
        if (netCb != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        netCb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: android.net.Network) { main.postDelayed({ if (target != null && approach == null && approachTo != null) retryApproach() }, 2000) }
        }
        try { cm.registerDefaultNetworkCallback(netCb!!) } catch (e: Exception) { netCb = null }
    }

    /** The way there: dashed, white-cased; a straight dotted line when no road route was found. */
    private fun drawApproach() {
        approachLine?.let { map.overlays.remove(it) }; approachLine = null; approachCase?.let { map.overlays.remove(it) }; approachCase = null
        val to = approachTo ?: return
        val l = here ?: return
        val leg = approach
        val pts = leg?.pts?.map { GeoPoint(it.first, it.second) } ?: listOf(GeoPoint(l.latitude, l.longitude), to)
        approach3d = pts.map { it.latitude to it.longitude }
        approachLine = Polyline(map).apply {
            setPoints(pts)
            outlinePaint.color = if (leg != null) ROUTE else Color.argb(230, 147, 51, 234)
            outlinePaint.strokeWidth = 12f; outlinePaint.strokeCap = Paint.Cap.ROUND; outlinePaint.strokeJoin = Paint.Join.ROUND
            outlinePaint.pathEffect = android.graphics.DashPathEffect(if (leg != null) floatArrayOf(28f, 14f) else floatArrayOf(4f, 18f), 0f)
        }
        approachCase = casing(pts, 20f); map.overlays.add(approachCase)
        map.overlays.add(approachLine); map.invalidate()
    }

    private fun toggleBridge() {
        if (BridgeService.running) BridgeService.stop(this) else BridgeService.start(this)
        if (!autoPick) { BridgeService.chosen = resort?.resort; BridgeService.chosenChanged = true }
        main.postDelayed({ renderLink() }, 500)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    /** Chat toast with the picture of a photo / video / GIF message. */
    @Suppress("DEPRECATION")
    private fun picToast(line: String, pic: android.graphics.Bitmap?) {
        if (pic == null) { Toast.makeText(this, line, Toast.LENGTH_LONG).show(); return }
        val v = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(8), px(8), px(14), px(8)); background = round(Ui.SURFACE_HI, 18f)
            addView(android.widget.ImageView(this@MainActivity).apply { setImageBitmap(pic); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(x: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, x.width, x.height, px(10).toFloat()) } } },
                LinearLayout.LayoutParams(px(64), px(64)).apply { marginEnd = px(10) })
            addView(text(14f, Ui.ON).apply { text = line; maxLines = 3 })
        }
        Toast(this).apply { view = v; duration = Toast.LENGTH_LONG; setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, px(80)) }.show()
    }
}
