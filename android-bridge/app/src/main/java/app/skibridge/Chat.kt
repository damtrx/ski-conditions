package app.skibridge

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

/**
 * Friends: groups joined by a 6-letter invite code (Firestore, project snowslope-dev, rules in firebase/firestore.rules).
 *   groups/{code}                {name, members[uid], created}
 *   groups/{code}/messages/{id}  {uid, name, text, ts}
 *   groups/{code}/pos/{uid}      {name, lat, lon, ts, on}   (your position, while sharing is on)
 */
object Chat {
    data class Msg(val uid: String, val name: String, val text: String, val ts: Long)
    data class Friend(val uid: String, val name: String, val lat: Double, val lon: Double, val ts: Long, val on: String)

    private const val ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chat", 0)
    fun code(ctx: Context): String? = prefs(ctx).getString("code", null)
    fun myName(ctx: Context): String = prefs(ctx).getString("name", null) ?: "Skier"
    fun setName(ctx: Context, n: String) = prefs(ctx).edit().putString("name", n.trim().take(30)).apply()
    fun sharing(ctx: Context) = prefs(ctx).getBoolean("share", true)
    fun setSharing(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("share", on).apply()
    fun uid(): String? = try { FirebaseAuth.getInstance().currentUser?.uid } catch (e: Exception) { null }

    private fun db() = FirebaseFirestore.getInstance()

    /** False when the APK was built without google-services.json (chat disabled). */
    fun ready(ctx: Context): Boolean = try {
        FirebaseApp.getApps(ctx).isNotEmpty() || FirebaseApp.initializeApp(ctx) != null
    } catch (_: Exception) { false }

    /** Anonymous sign-in (once per install). */
    fun signIn(ctx: Context, done: (String?) -> Unit) {
        if (!ready(ctx)) { done(null); return }
        val a = FirebaseAuth.getInstance()
        a.currentUser?.let { done(it.uid); return }
        a.signInAnonymously().addOnSuccessListener { done(it.user?.uid) }.addOnFailureListener { done(null) }
    }

    fun create(ctx: Context, groupName: String, done: (String?, String?) -> Unit) = signIn(ctx) { uid ->
        if (uid == null) { done(null, "Sign-in failed (is Anonymous sign-in turned on?)"); return@signIn }
        val code = (1..6).map { ABC.random() }.joinToString("")
        db().collection("groups").document(code)
            .set(mapOf("name" to groupName.take(40), "members" to listOf(uid), "created" to System.currentTimeMillis()))
            .addOnSuccessListener { prefs(ctx).edit().putString("code", code).apply(); done(code, null) }
            .addOnFailureListener { done(null, it.message) }
    }

    fun join(ctx: Context, code: String, done: (String?) -> Unit) = signIn(ctx) { uid ->
        if (uid == null) { done("Sign-in failed (is Anonymous sign-in turned on?)"); return@signIn }
        val c = code.trim().uppercase()
        db().collection("groups").document(c).update("members", FieldValue.arrayUnion(uid))
            .addOnSuccessListener { prefs(ctx).edit().putString("code", c).apply(); done(null) }
            .addOnFailureListener { done(if (it.message?.contains("NOT_FOUND") == true) "No group with code $c" else it.message) }
    }

    fun leave(ctx: Context) = prefs(ctx).edit().remove("code").apply()

    fun groupName(ctx: Context, done: (String) -> Unit) {
        val c = code(ctx) ?: return
        db().collection("groups").document(c).get().addOnSuccessListener { done(it.getString("name") ?: c) }
    }

    fun send(ctx: Context, text: String, done: (String?) -> Unit = {}) {
        val c = code(ctx) ?: return done("Join a group first")
        val u = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).collection("messages")
            .add(mapOf("uid" to u, "name" to myName(ctx), "text" to text.take(500), "ts" to System.currentTimeMillis()))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    fun listenMessages(ctx: Context, onMsgs: (List<Msg>) -> Unit): ListenerRegistration? {
        val c = code(ctx) ?: return null
        return db().collection("groups").document(c).collection("messages")
            .orderBy("ts", Query.Direction.DESCENDING).limit(100)
            .addSnapshotListener { s, _ ->
                if (s == null) return@addSnapshotListener
                onMsgs(s.documents.mapNotNull { d ->
                    Msg(d.getString("uid") ?: return@mapNotNull null, d.getString("name") ?: "?", d.getString("text") ?: "", d.getLong("ts") ?: 0)
                }.reversed())
            }
    }

    fun postPosition(ctx: Context, lat: Double, lon: Double, on: String) {
        val c = code(ctx) ?: return; val u = uid() ?: return
        if (!sharing(ctx)) return
        db().collection("groups").document(c).collection("pos").document(u)
            .set(mapOf("name" to myName(ctx), "lat" to lat, "lon" to lon, "ts" to System.currentTimeMillis(), "on" to on.take(40)))
    }

    fun listenFriends(ctx: Context, onFriends: (List<Friend>) -> Unit): ListenerRegistration? {
        val c = code(ctx) ?: return null
        return db().collection("groups").document(c).collection("pos").addSnapshotListener { s, _ ->
            if (s == null) return@addSnapshotListener
            val me = uid()
            onFriends(s.documents.mapNotNull { d ->
                if (d.id == me) return@mapNotNull null
                Friend(d.id, d.getString("name") ?: "?", d.getDouble("lat") ?: return@mapNotNull null,
                    d.getDouble("lon") ?: return@mapNotNull null, d.getLong("ts") ?: 0, d.getString("on") ?: "")
            })
        }
    }
}
