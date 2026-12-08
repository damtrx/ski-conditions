package app.snowslopedev

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONArray

/** Push notifications for chat messages: the server function (firebase/functions) sends a data message per new message. */
object Push {
    private const val CHANNEL = "chat"

    /** Save this phone's push token under tokens/{uid} so the server can reach it. */
    fun register(ctx: Context) {
        val c = ctx.applicationContext
        Chat.signIn(c) { uid ->
            if (uid == null) return@signIn
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t -> save(uid, t) }
        }
    }
    fun save(uid: String, token: String) {
        FirebaseFirestore.getInstance().collection("tokens").document(uid)
            .set(mapOf("t" to FieldValue.arrayUnion(token), "at" to System.currentTimeMillis()), SetOptions.merge())
    }

    /** One notification per chat with its last 5 lines; cleared when the chat is opened. */
    fun show(ctx: Context, code: String, fromUid: String, name: String, text: String, ts: Long, dm: Boolean, group: String) {
        if (MainActivity.visible || ChatActivity.visible) return            // the app shows it itself
        if (fromUid == Chat.uid()) return
        if (Chat.dmDeclined(ctx, code)) return
        if (Chat.muted(ctx, code)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Chat messages", NotificationManager.IMPORTANCE_HIGH))
        val p = ctx.getSharedPreferences("chat", 0)
        val lines = JSONArray(p.getString("nlines_$code", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
            .plus(if (dm) text else "$name: $text").takeLast(5)
        val count = p.getInt("ncount_$code", 0) + 1
        p.edit().putString("nlines_$code", JSONArray(lines).toString()).putInt("ncount_$code", count).apply()
        val title = when { dm -> Chat.cachedName(ctx, code).takeUnless { it.startsWith("Group ") } ?: name
                           group.isNotBlank() -> group; else -> Chat.cachedName(ctx, code) }
        val pi = PendingIntent.getActivity(ctx, code.hashCode(), Intent(ctx, ChatActivity::class.java).putExtra("group", code),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val style = Notification.InboxStyle().also { st -> lines.forEach { st.addLine(it) }; if (count > 5) st.setSummaryText("+${count - 5} more") }
        val b = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(if (dm) title else "$title · $name").setContentText(text).setStyle(style)
            .setWhen(ts).setShowWhen(true).setNumber(count).setContentIntent(pi).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE).setGroup("chats")
        if (Chat.dmNeedsMyOk(ctx, code)) b.setContentTitle("Message request from $title")
        Avatars.cached(fromUid)?.let { b.setLargeIcon(it) }
        nm.notify("chat_$code", 7, b.build())
    }

    /** A moderator added you to a group or removed you from it. */
    fun member(ctx: Context, code: String, what: String, group: String, by: String, note: String = "") {
        val added = what == "added"
        val g = group.ifBlank { Chat.cachedName(ctx, code) }
        if (what == "meet") {
            if (Chat.muted(ctx, code) || !Chat.visible(ctx, code)) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("groups", "Group changes", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(ctx, ("meet" + code).hashCode(), Intent(ctx, MainActivity::class.java).putExtra("meet", code),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify("meet_$code", 9, Notification.Builder(ctx, "groups").setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle("📍 Meet here · $g").setContentText(listOf(note, if (by.isNotBlank()) "set by $by" else "").filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "New meeting point on the map" })
                .setContentIntent(pi).setAutoCancel(true).build())
            return
        }
        if (added) Chat.addedToGroup(ctx, code, group) else Chat.removedFromGroup(ctx, code)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("groups", "Group changes", NotificationManager.IMPORTANCE_DEFAULT))
        val i = Intent(ctx, ChatActivity::class.java).apply { if (added) putExtra("group", code) }
        val pi = PendingIntent.getActivity(ctx, ("m" + code).hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val who = if (by.isNotBlank()) " by $by" else ""
        nm.notify("member_$code", 8, Notification.Builder(ctx, "groups").setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(when (what) { "added" -> "Added to $g"; "deleted" -> "$g was deleted"; else -> "Removed from $g" })
            .setContentText(when (what) { "added" -> "You were added$who. Tap to open the chat."; "deleted" -> "The moderator deleted the group."; else -> "You were removed$who." })
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    /** The chat is open: drop its notification and line history. */
    fun clear(ctx: Context, code: String) {
        ctx.getSharedPreferences("chat", 0).edit().remove("nlines_$code").remove("ncount_$code").apply()
        ctx.getSystemService(NotificationManager::class.java).cancel("chat_$code", 7)
    }
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { Chat.uid()?.let { Push.save(it, token) } ?: Push.register(this) }
    override fun onMessageReceived(m: RemoteMessage) {
        val d = m.data; val code = d["code"] ?: return
        if (d["kind"] == "member") { Push.member(this, code, d["what"] ?: "", d["group"] ?: "", d["by"] ?: "", d["note"] ?: ""); return }
        Push.show(this, code, d["uid"] ?: "", d["name"] ?: "?", d["text"] ?: "", d["ts"]?.toLongOrNull() ?: System.currentTimeMillis(),
            d["dm"] == "1", d["group"] ?: "")
    }
}
