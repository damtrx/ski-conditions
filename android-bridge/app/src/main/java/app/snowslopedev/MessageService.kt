package app.snowslopedev

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.google.firebase.firestore.ListenerRegistration

/**
 * Keeps listening for chat messages while the app is closed and shows one notification per chat.
 * Runs as a small foreground service (Android needs the "listening" notification); no server or push needed.
 * Switch: ☰ › Message notifications (pref chat/notify, default on). Restarts after a reboot.
 */
class MessageService : Service() {
    companion object {
        const val CHANNEL = "chat"            // same id as before, so the user's sound/vibration choice stays
        const val SILENT = "chat_listen"
        fun enabled(c: Context) = c.getSharedPreferences("chat", 0).getBoolean("listener", false)
        fun setEnabled(c: Context, on: Boolean) {
            c.getSharedPreferences("chat", 0).edit().putBoolean("listener", on).apply()
            if (on) start(c) else c.stopService(Intent(c, MessageService::class.java))
        }
        /** Start when it's wanted and there is something to listen to. Safe to call often. */
        fun start(c: Context) {
            if (!enabled(c) || Chat.codes(c).isEmpty()) return
            try {
                val i = Intent(c, MessageService::class.java)
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } catch (_: Exception) {}   // background-start limits: the next app start tries again
        }
        @Volatile var running = false
    }

    private var regs: List<ListenerRegistration> = emptyList()
    private var dmReg: ListenerRegistration? = null
    private var startedAt = 0L
    private val prefs by lazy { getSharedPreferences("chat", 0) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true; startedAt = System.currentTimeMillis()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Chat messages", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(SILENT, "Listening for messages", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 5, Intent(this, ChatActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, SILENT).setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Listening for messages").setContentText("Turn off in ⚙ Settings › Always-on message listener").setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(3, n)
        if (!enabled(this)) { stopSelf(); return }    // push notifications took over
        listen()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { if (intent?.action == "relisten") listen(); return START_STICKY }

    /** All groups and private chats; restarted when someone opens a new private chat with you. */
    private fun listen() {
        regs.forEach { it.remove() }; regs = emptyList()
        Chat.signIn(this) { uid ->
            if (uid == null) return@signIn
            if (dmReg == null) dmReg = Chat.listenDms(this) { listen() }
            regs = Chat.listenAllMessages(this) { code, msgs -> onMessages(uid, code, msgs) }
        }
    }

    private fun onMessages(me: String, code: String, msgs: List<Chat.Msg>) {
        val seen = prefs.getLong("notified_$code", 0L)
        val fresh = msgs.filter { it.uid != me && !it.pending && it.ts > seen && it.ts > startedAt - 10 * 60_000L }
        if (fresh.isEmpty()) return
        prefs.edit().putLong("notified_$code", fresh.maxOf { it.ts }).apply()
        if (MainActivity.visible || ChatActivity.visible) return            // the app shows it itself
        if (Chat.muted(this, code)) return
        if (Chat.dmDeclined(this, code)) return
        val isDm = Chat.dmPeer(this, code) != null
        val title = Chat.cachedName(this, code)
        val pi = PendingIntent.getActivity(this, code.hashCode(), Intent(this, ChatActivity::class.java).putExtra("group", code),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val style = Notification.InboxStyle()
        val shown = fresh.takeLast(5)
        shown.forEach { style.addLine(if (isDm) it.text else "${it.name}: ${it.text}") }
        if (fresh.size > 5) style.setSummaryText("+${fresh.size - 5} more")
        val last = fresh.last()
        val b = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(if (isDm) title else "$title · ${last.name}")
            .setContentText(last.text).setStyle(style).setWhen(last.ts).setShowWhen(true)
            .setNumber(fresh.size).setContentIntent(pi).setAutoCancel(true).setCategory(Notification.CATEGORY_MESSAGE)
            .setGroup("chats")
        if (Chat.dmNeedsMyOk(this, code)) b.setContentTitle("Message request from $title")
        Avatars.cached(Chat.dmPeer(this, code) ?: last.uid)?.let { b.setLargeIcon(it) }
        getSystemService(NotificationManager::class.java).notify("chat_$code", 7, b.build())
    }

    override fun onDestroy() {
        regs.forEach { it.remove() }; dmReg?.remove(); running = false
        super.onDestroy()
    }
}

/** Start the listener again after a reboot or an app update. */
class MessageBoot : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { MessageService.start(c) }
}
