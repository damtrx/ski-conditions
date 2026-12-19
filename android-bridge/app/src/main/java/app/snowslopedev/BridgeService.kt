package app.snowslopedev

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

/**
 * Foreground service: follows GPS, finds the nearest resort, refreshes its
 * conditions and keeps sending them to the watch.
 */
class BridgeService : Service() {
    companion object {
        const val CHANNEL = "snowslope"
        const val MSG_CHANNEL = "chat"
        const val RESORT_RADIUS_M = 25000
        const val REFIND_AFTER_M = 3000.0           // look for a new resort after moving this far
        const val WEATHER_EVERY_MS = 15 * 60_000L
        const val STATUS_EVERY_MS = 5 * 60_000L
        const val SEND_EVERY_MS = 5_000L
        @Volatile var lastText: String = "Stopped"
        @Volatile var listener: ((String) -> Unit)? = null
        /** Structured state for the app screen. */
        @Volatile var snap: Snap? = null
        /** Resort the user picked in the app; null = nearest. */
        @Volatile var chosen: Resort? = null
        @Volatile var chosenChanged = false
        @Volatile var running = false
        /** Route packets from the app (types 5 and 6); null = no route. */
        @Volatile var nav: List<ByteArray>? = null
        @Volatile var navChanged = false
        /** Where you are (type 11), worked out by the app's map screen; null = not known. */
        @Volatile var where: ByteArray? = null
        /** Group meeting point for the watch (type 12). */
        @Volatile var meet: ByteArray? = null
        fun pushMeet() { instance?.let { s -> s.main.post { s.sendMeet() } } }
        fun pushWhere() { instance?.let { s -> s.main.post { s.sendWhere() } } }
        @Volatile var instance: BridgeService? = null
        /** Push the route to the watch right away (called by the app when it changes). */
        fun pushNav() { instance?.let { s -> s.main.post { s.sendNav() } } }
        fun pushFriends() { instance?.let { s -> s.main.post { s.lastFriendCount = -1; s.sendFriends() } } }
        fun start(ctx: Context) {
            val i = Intent(ctx, BridgeService::class.java)
            // Android 12+ refuses a foreground-service start when it thinks the app isn't in the foreground
            // (e.g. onResume behind the lock screen): don't crash, try once more a bit later.
            try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
            catch (e: Exception) {
                android.util.Log.w("BridgeService", "start refused: $e")
                if (!retried) { retried = true; android.os.Handler(Looper.getMainLooper()).postDelayed({ try { if (!running) sync(ctx) } catch (_: Exception) {} finally { retried = false } }, 5000) }
            }
        }
        @Volatile private var retried = false
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, BridgeService::class.java))
        fun linkWanted(ctx: Context) = ctx.getSharedPreferences("ui", 0).getBoolean("link", true)
        /** Location goes to friends in the background while sharing is on, you have a name and are in a group or chat. */
        fun shareWanted(ctx: Context) = Chat.sharing(ctx) && Chat.hasName(ctx) && Chat.codes(ctx).isNotEmpty()
        /** Runs the service only when the watch link or background sharing needs it (restarts it if the link setting changed). */
        fun sync(ctx: Context) {
            val gps = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val want = gps && (linkWanted(ctx) || shareWanted(ctx) || Tracker.on(ctx))
            when {
                !want -> if (running) stop(ctx)
                !running -> start(ctx)
                instance?.linkOn != linkWanted(ctx) -> { stop(ctx); android.os.Handler(Looper.getMainLooper()).postDelayed({ start(ctx) }, 300) }
            }
        }
    }
    /** Whether this run has the Bluetooth watch link (else it only shares your location). */
    var linkOn = false

    internal val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var ble: BleServer
    private var bleState = "Starting"
    private var here: Location? = null
    private var lookupAt: Location? = null
    private var info: ResortInfo? = null
    private var top: Weather? = null
    private var base: Weather? = null
    private var status: LiveStatus? = null
    private var aval: Avalanche? = null
    private var weatherAt = 0L
    private var statusAt = 0L
    private var lastError: String? = null
    private var busy = false
    private var msgRegs: List<com.google.firebase.firestore.ListenerRegistration> = emptyList()
    private var friendRegs: List<com.google.firebase.firestore.ListenerRegistration> = emptyList()
    private var friends: List<Chat.Friend> = emptyList()
    private var lastMsgTs = 0L
    private var startedAt = 0L

    private var slowGps = false
    private val locListener = LocationListener { loc -> if (goodFix(loc)) { Geek.count("fix_bg"); here = loc; refresh(); adaptGps(); share(loc); track(loc) } }
    private var lastGpsAt = 0L
    /** Same as the map: ignore the rough network location while GPS answered in the last 45 s (no jumps in tracking or sharing). */
    private fun goodFix(l: Location): Boolean {
        if (l.provider == LocationManager.GPS_PROVIDER) { lastGpsAt = System.currentTimeMillis(); return true }
        return System.currentTimeMillis() - lastGpsAt > 45_000
    }
    @Volatile private var trackMap: ResortMap? = null
    private var trackEl: Element? = null
    private val onPiste = OnPiste()
    private fun track(l: Location) {
        if (!Tracker.on(this)) return
        val m = trackMap
        trackEl = if (m != null && !slowGps) onPiste.locate(m, l, trackEl, Tracker.baroAlt) else null
        Tracker.resortName = m?.resort?.name ?: ""
        Tracker.onFix(this, l, trackEl)
    }
    /** Restart GPS at the rate tracking needs (called when it's switched on or off). */
    fun retrack() { main.post { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener); startLocation(); if (!Tracker.on(this)) Tracker.stopBaro() } }
    /** Watch "Meet me here": meeting point at your GPS position in the groups you moderate, a 📍 message in the others. */
    private var meetAt = 0L
    private fun meetMeHere() {
        val l = here ?: run { ble.send(listOf(Packets.message("PHONE", "NO GPS YET"))); return }
        if (System.currentTimeMillis() - meetAt < 10_000L) return   // one press = one request
        meetAt = System.currentTimeMillis()
        val groups = Chat.visibleCodes(this).filter { Chat.dmPeer(this, it) == null }
        if (groups.isEmpty()) { ble.send(listOf(Packets.message("PHONE", "NO GROUP"))); return }
        Chat.signIn(this) { uid ->
            if (uid == null) return@signIn
            for (c in groups) Chat.setMeet(this, c, l.latitude, l.longitude, "Meet me here (from the watch)") { err ->
                if (err != null) Chat.send(this, c, "📍 Meet me here: https://maps.google.com/?q=%.5f,%.5f".format(java.util.Locale.US, l.latitude, l.longitude))
            }
            ble.send(listOf(Packets.message("PHONE", "MEET POINT SENT")))
        }
    }
    private var sharedAt = 0L
    private var sharedLoc: Location? = null
    /** Background sharing: about every minute (or 50 m) near a resort, every 5 min elsewhere. The map screen posts itself while open. */
    private fun share(l: Location) {
        if (MainActivity.visible || !shareWanted(this)) return
        val now = System.currentTimeMillis(); val moved = sharedLoc?.distanceTo(l) ?: Float.MAX_VALUE
        val every = if (slowGps) 5 * 60_000L else 60_000L
        if (now - sharedAt < every && !(moved > 50f && now - sharedAt > 20_000L)) return
        sharedAt = now; sharedLoc = l
        Chat.signIn(this) { uid -> if (uid != null) Chat.postPosition(this, l.latitude, l.longitude, current()?.takeIf { it.distanceM < RESORT_RADIUS_M }?.info?.resort?.name ?: "", Chat.myStatus(this)) }
    }
    /** Switch GPS rate when you get near (or leave) a ski resort. */
    private fun adaptGps() {
        val c = current()
        val slow = c == null || c.distanceM > RESORT_RADIUS_M
        if (slow == slowGps) return
        slowGps = slow
        (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
        startLocation()
    }

    private val tick = object : Runnable {
        override fun run() { refresh(); sendNow(); main.postDelayed(this, SEND_EVERY_MS) }
    }

    private var dmReg: com.google.firebase.firestore.ListenerRegistration? = null
    /** Chat messages of all groups and private chats -> watch + notifications. Restarted when someone opens a new private chat with you. */
    private fun startMsgs() {
        msgRegs.forEach { it.remove() }; msgRegs = emptyList()
        Chat.signIn(this) { uid -> if (uid == null) return@signIn
        if (dmReg == null) dmReg = Chat.listenDms(this) { startMsgs() }
        msgRegs = Chat.listenAllMessages(this) { code, msgs ->
            // newest message from someone else, newer than anything sent before -> to the watch (visible groups only)
            val m = msgs.lastOrNull { it.uid != uid && it.ts > lastMsgTs && it.ts > startedAt - 120_000 } ?: return@listenAllMessages
            lastMsgTs = m.ts
            if (!Chat.visible(this, code) && Chat.dmPeer(this, code) == null) return@listenAllMessages
            if (Chat.muted(this, code)) return@listenAllMessages
            if (::ble.isInitialized && ble.watchCount() > 0) ble.send(listOf(Packets.message(m.name, m.text)))
            // notifications: MessageService
        } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Geek.init(this); Geek.count("service_starts")
        running = true; instance = this
        Tracker.onIdle = { retrack() }
        startedAt = System.currentTimeMillis()
        if (Chat.codes(this).isNotEmpty() || Chat.testFriendOn(this)) Chat.signIn(this) { uid -> if (uid != null || Chat.testFriendOn(this)) friendRegs = Chat.listenFriends(this) { friends = it } }
        startMsgs()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "SnowSlope-DEV", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(MSG_CHANNEL, "Chat messages", NotificationManager.IMPORTANCE_HIGH))
        linkOn = linkWanted(this)
        val n = notification(if (linkOn) "Starting" else if (shareWanted(this)) "Sharing your location with friends" else "Tracking your ski day")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, if (linkOn) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else startForeground(1, n)
        ble = BleServer(this) { s -> bleState = s; publish() }
        ble.onSubscribed = { sendNow() }
        ble.onWrite = { v -> when (v[0].toInt()) {
            13 -> meetMeHere()
            14 -> if (v.size >= 7) Tracker.onWatch(this, ((v[1].toInt() and 255) or ((v[2].toInt() and 255) shl 8)) * 10,
                (v[3].toInt() and 255) or ((v[4].toInt() and 255) shl 8), (v[5].toInt() and 255) or ((v[6].toInt() and 255) shl 8))
        } }
        if (linkOn) ble.start() else bleState = "Off"
        startLocation()
        main.post(tick)
    }

    override fun onDestroy() {
        instance = null; msgRegs.forEach { it.remove() }; dmReg?.remove(); friendRegs.forEach { it.remove() }
        main.removeCallbacksAndMessages(null)
        if (motionOn) (getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager).unregisterListener(motion)
        (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
        ble.stop(); io.shutdownNow()
        running = false
        lastText = "Stopped"; snap = null; listener?.invoke(lastText)
        super.onDestroy()
    }

    // ---- GPS off while the phone is still (accelerometer), back on at the first movement; never while on a lift ----
    private var gpsOn = true
    private var offAt = 0L
    @Volatile private var lastMoveAt = System.currentTimeMillis()
    private var motionOn = false
    private val motion = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val a = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            if (Math.abs(a - 9.81) > 0.6) {
                lastMoveAt = System.currentTimeMillis()
                if (!gpsOn) { gpsOn = true; Geek.count("still_off_ms", System.currentTimeMillis() - offAt); Log.i("SnowSlope-DEV", "moving: GPS on"); startLocation() }
            }
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }
    private val stillCheck = object : Runnable { override fun run() {
        val still = System.currentTimeMillis() - lastMoveAt > 90_000L && trackEl?.isLift != true && (here?.speed ?: 0f) < 1f
        if (gpsOn && still && Gps.motionOff(this@BridgeService)) {
            gpsOn = false; offAt = System.currentTimeMillis(); Geek.count("still_off"); Log.i("SnowSlope-DEV", "still: GPS off")
            (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener)
            armWake()
        }
        main.postDelayed(this, 30_000L)
    } }
    /** With the screen off the CPU sleeps and a normal accelerometer stops reporting, so GPS would stay off in a pocket.
     *  Significant motion is a wake-up sensor: it wakes the phone when you start moving again. */
    private val sigMotion = object : android.hardware.TriggerEventListener() {
        override fun onTrigger(e: android.hardware.TriggerEvent?) {
            if (instance !== this@BridgeService) return
            lastMoveAt = System.currentTimeMillis()
            if (!gpsOn) { gpsOn = true; Geek.count("still_off_ms", System.currentTimeMillis() - offAt); Log.i("SnowSlope-DEV", "significant motion: GPS on"); startLocation() }
        }
    }
    private fun armWake() {
        val sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        sm.getDefaultSensor(android.hardware.Sensor.TYPE_SIGNIFICANT_MOTION)?.let { try { sm.requestTriggerSensor(sigMotion, it) } catch (_: Exception) {} }
    }
    private fun watchMotion() {
        val want = Gps.motionOff(this)
        val sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        if (want && !motionOn) (sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER, true) ?: sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER))?.let {   // wake-up version if the phone has one
            motionOn = sm.registerListener(motion, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL, 2_000_000)
            lastMoveAt = System.currentTimeMillis(); main.removeCallbacks(stillCheck); main.postDelayed(stillCheck, 30_000L)
        }
        if (!want && motionOn) { sm.unregisterListener(motion); motionOn = false; main.removeCallbacks(stillCheck) }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        watchMotion(); gpsOn = true; lastMoveAt = maxOf(lastMoveAt, System.currentTimeMillis() - 60_000L)
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) {
                    // Battery: full rate only near a resort; far away (home, on the road) once a minute / 250 m
                    if (slowGps) lm.requestLocationUpdates(p, 60_000L, 250f, locListener, Looper.getMainLooper())
                    else if (Tracker.idle(this)) lm.requestLocationUpdates(p, 10_000L, 15f, locListener, Looper.getMainLooper())   // tracking paused
                    else if (Tracker.on(this)) Gps.level(this).let { g -> lm.requestLocationUpdates(p, g.trackMs, g.trackM, locListener, Looper.getMainLooper()) }   // ski-day tracking
                    else Gps.level(this).let { g -> lm.requestLocationUpdates(p, g.normalMs, g.normalM, locListener, Looper.getMainLooper()) }
                    lm.getLastKnownLocation(p)?.let { if (here == null) here = it }
                }
            } catch (e: Exception) { Log.w("SnowSlope-DEV", "location $p: $e") }
        }
    }

    /** Runs the network steps that are due, one at a time, off the main thread. */
    private fun refresh() {
        val loc = here ?: return
        if (busy) return
        val now = System.currentTimeMillis()
        val needResort = chosenChanged || info == null || lookupAt == null || loc.distanceTo(lookupAt!!) > REFIND_AFTER_M
        val needWeather = info != null && now - weatherAt > WEATHER_EVERY_MS
        val needStatus = info != null && now - statusAt > STATUS_EVERY_MS
        if (!needResort && !needWeather && !needStatus) return
        busy = true
        io.execute {
            try {
                if (needResort) {
                    chosenChanged = false
                    val r = chosen ?: SkiData.nearby(this, loc.latitude, loc.longitude, RESORT_RADIUS_M).firstOrNull()?.first
                    lookupAt = loc
                    if (r == null) { info = null; lastError = "No ski area within ${RESORT_RADIUS_M / 1000} km" }
                    else if (info?.resort != r) {
                        val m = SkiData.load(this, r)
                        info = if (m != null) infoFromMap(m) else null; weatherAt = 0; statusAt = 0
                        trackMap = m
                    }
                }
                val i = info
                if (i != null && System.currentTimeMillis() - weatherAt > WEATHER_EVERY_MS) {
                    top = OpenMeteo.weather(i.topLat, i.topLon, i.topEle)
                    base = OpenMeteo.weather(i.baseLat, i.baseLon, i.baseEle)
                    weatherAt = System.currentTimeMillis()
                }
                if (i != null && System.currentTimeMillis() - statusAt > STATUS_EVERY_MS) {
                    status = statusProviders.firstNotNullOfOrNull { p -> try { p.status(i.resort) } catch (e: Exception) { null } }
                    aval = avalancheProviders.firstNotNullOfOrNull { p -> try { p.danger(i.resort) } catch (e: Exception) { null } }
                    statusAt = System.currentTimeMillis()
                }
                lastError = if (info == null) lastError else null
            } catch (e: Exception) {
                lastError = e.message ?: e.toString()
                Log.w("SnowSlope-DEV", "refresh", e)
            } finally {
                main.post { busy = false; sendNow(); publish() }
            }
        }
    }

    private fun current(): Conditions? {
        val i = info ?: return null
        val loc = here ?: return null
        return Conditions(i, top, base, status,
            distanceM(loc.latitude, loc.longitude, i.resort.lat, i.resort.lon), weatherAt)
    }

    private var statusLogAt = 0L
    private fun sendNow() {
        if (ble.watchCount() == 0) return
        val now = System.currentTimeMillis()
        if (now - statusLogAt > 60_000) {   // once a minute: what the watch is getting (helps when something is missing)
            statusLogAt = now
            val near = here?.let { l -> Chat.nearest(friends, l.latitude, l.longitude).size }
            ble.note("to watch: GPS " + (if (here == null) "none" else "ok") + ", resort " + (info?.resort?.name ?: "none") +
                ", friends " + (near ?: "?") + " of " + friends.size)
        }
        here?.let { ble.sendChanged(listOf(Packets.position(it.latitude, it.longitude))) }   // watch falls back to it without GPS
        ble.send(listOf(byteArrayOf(0)))         // keep-alive every 5 s: an idle link was being dropped by the watch
        sendFriends(); sendNav(); sendWhere(); sendMeet()   // these don't need a resort
        val c = current() ?: return
        ble.sendChanged(listOf(Packets.name(c.info.resort.name), Packets.status(c, System.currentTimeMillis()),
            avalanchePacket(aval)))
    }

    /** Up to 3 nearest friends (seen in the last 30 min) with distance and bearing from you. */
    internal var lastFriendCount = -1
    internal fun sendFriends() {
        val loc = here ?: return
        if (ble.watchCount() == 0) return
        val all = Chat.nearest(friends, loc.latitude, loc.longitude)
        val pick = Chat.watchFriend(this)
        // the friend picked in the Friends sheet goes first, then the nearest ones
        // the picked friend is sent even when their position is old (up to a day); the watch shows how old
        val picked = if (pick == null) emptyList() else Chat.nearest(friends.filter { it.uid == pick }, loc.latitude, loc.longitude, 24 * 60)
        val near = (picked + all.filter { it.f.uid != pick }).take(1)   // the watch follows one friend
        if (near.size != lastFriendCount) { lastFriendCount = near.size; ble.note("Friends to watch: " + if (near.isEmpty()) "none" else near.joinToString { it.f.name + " " + it.distM.toInt() + " m" }) }
        if (near.isEmpty()) { ble.sendChanged(listOf(Packets.friend(0, 0, 0, 0.0, 0, ""))); return }
        ble.sendChanged(near.mapIndexed { i, n -> Packets.friend(i, near.size, n.distM.toInt(), n.bearing.toDouble(), n.ageMin, n.f.name) })
        // where the friend is heading: from their last two positions at least 15 m apart (255 = unknown)
        val f = near[0].f
        val prev = trail[f.uid]
        val r = FloatArray(2)
        if (prev == null) trail[f.uid] = doubleArrayOf(f.lat, f.lon)
        else {
            android.location.Location.distanceBetween(prev[0], prev[1], f.lat, f.lon, r)
            if (r[0] >= 15f) { course[f.uid] = (r[1] + 360f) % 360f; trail[f.uid] = doubleArrayOf(f.lat, f.lon) }
        }
        val c = course[f.uid]
        ble.sendChanged(listOf(byteArrayOf(10, if (c == null || near[0].ageMin > 10) 255.toByte() else (c / 2).toInt().coerceIn(0, 179).toByte())))
    }
    private val trail = HashMap<String, DoubleArray>()
    private val course = HashMap<String, Float>()

    internal fun sendMeet() {
        if (!::ble.isInitialized || ble.watchCount() == 0) return
        meet?.let { ble.sendChanged(listOf(it)) }
    }

    internal fun sendWhere() {
        if (!::ble.isInitialized || ble.watchCount() == 0) return
        where?.let { ble.sendChanged(listOf(it)) }
    }

    internal fun sendNav() {
        if (!::ble.isInitialized || ble.watchCount() == 0) return
        ble.sendChanged(nav ?: listOf(Packets.nav(0, 0, 0, 0, false, "")))
    }

    private fun publish() {
        val c = current()
        val sb = StringBuilder()
        sb.append("Bluetooth: ").append(bleState).append('\n')
        if (here == null) sb.append("Waiting for GPS\n")
        if (c != null) {
            val i = c.info
            sb.append("Resort: ").append(i.resort.name).append(" (%.1f km)".format(c.distanceM / 1000)).append('\n')
            sb.append("Lifts: ").append(c.status?.liftsOpen ?: "?").append('/').append(i.liftsTotal)
              .append("   Runs: ").append(c.status?.runsOpen ?: "?").append('/').append(i.runsTotal).append('\n')
            sb.append("Top ${i.topEle?.toInt() ?: "?"} m: ${fmt(c.top)}\n")
            sb.append("Base ${i.baseEle?.toInt() ?: "?"} m: ${fmt(c.base)}\n")
            sb.append("Live lift status: ").append(if (c.status != null) "yes" else "not available").append('\n')
        }
        lastError?.let { sb.append("Note: ").append(it).append('\n') }
        lastText = sb.toString().trim()
        snap = Snap(bleState, ble.watchCount() > 0, c, lastError, here != null)
        listener?.invoke(lastText)
        getSystemService(NotificationManager::class.java).notify(1, notification(
            if (!linkOn) (if (shareWanted(this)) "Sharing your location with friends" else "Tracking your ski day") + (c?.let { " · ${it.info.resort.name}" } ?: "")
            else (c?.let { "${it.info.resort.name}: watch $bleState" } ?: "Watch $bleState")))
    }

    private fun fmt(w: Weather?) = if (w == null) "?" else
        "${w.tempC?.let { "%.0f°C".format(it) } ?: "?"}, wind ${w.windKmh?.toInt() ?: "?"} km/h, " +
        "snow ${w.snowDepthCm ?: "?"} cm, new ${w.newSnow24hCm ?: "?"} cm"

    private fun notification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_peak)
            .setContentTitle("SnowSlope-DEV").setContentText(text)
            .setContentIntent(pi).setOngoing(true).build()
    }
}

data class Snap(val ble: String, val watchOn: Boolean, val cond: Conditions?, val error: String?, val gps: Boolean)
