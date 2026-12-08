package app.snowslopedev

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** "Reply" on a chat notification: sends the typed text to the chat, even when the app is closed. */
class ReplyReceiver : BroadcastReceiver() {
    companion object { const val KEY = "reply_text"; const val ACTION = "app.snowslopedev.REPLY" }

    override fun onReceive(ctx: Context, i: Intent) {
        val code = i.getStringExtra("group") ?: return
        val text = android.app.RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        val pending = goAsync()
        val app = ctx.applicationContext
        val finish = { err: String? -> try { Push.replied(app, code, text, err) } finally { pending.finish() } }
        Chat.signIn(app) { uid ->
            if (uid == null) { finish("Not signed in"); return@signIn }
            Chat.send(app, code, text) { err -> if (err == null) Chat.markSeen(app, code); finish(err) }
        }
    }
}
