package app.snowslopedev

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.GoogleAuthProvider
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
    data class Msg(val uid: String, val name: String, val text: String, val ts: Long, val pending: Boolean = false,
                   val meetLat: Double? = null, val meetLon: Double? = null, val id: String = "", val reactions: Map<String, String> = emptyMap(), val img: String? = null,
                   val mt: String? = null, val media: String? = null, val gif: String? = null, val dur: Int = 0,
                   val edited: Boolean = false, val wave: String = "")
    /** The reactions offered on messages (one per person per message; tap again to take it back). */
    val REACTIONS = listOf("🌲", "👍", "👎", "🪨", "💧", "😊", "😠")
    /** Set (or with null remove) my reaction on a message. */
    /** Your own message: delete it for everyone, or change its text (marked "edited"). */
    fun deleteMsg(c: String, msgId: String, done: (String?) -> Unit = {}) {
        db().collection("groups").document(c).collection("messages").document(msgId).delete()
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }
    fun editMsg(c: String, msgId: String, text: String, done: (String?) -> Unit = {}) {
        db().collection("groups").document(c).collection("messages").document(msgId).update(mapOf("text" to text.take(500), "ed" to true))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }
    fun react(c: String, msgId: String, emoji: String?, done: (String?) -> Unit = {}) {
        val u = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).collection("messages").document(msgId)
            .update("r.$u", emoji ?: FieldValue.delete())
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }
    /** Per member: newest message time their phone received (got) and read on the chat screen (read). */
    data class Receipt(val name: String, val got: Long, val read: Long)
    data class Friend(val uid: String, val name: String, val lat: Double, val lon: Double, val ts: Long, val on: String, val st: String = "",
                      val vmax: Int = 0, val vWatch: Boolean = false)   // top speed (km/h) on the run they are on; from the watch?

    private const val ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chat", 0)

    // ---- groups you're in (several). "code" = the one open in Chat; "visible" = groups shown on map + watch
    fun codes(ctx: Context): List<String> {
        val p = prefs(ctx)
        val l = p.getString("codes", null)?.split(",")?.filter { it.isNotBlank() }
        if (l != null) return l
        val old = p.getString("code", null)                    // migrate from one group
        return if (old != null) listOf(old) else emptyList()
    }
    private fun saveCodes(ctx: Context, l: List<String>) {
        prefs(ctx).edit().putString("codes", l.distinct().joinToString(",")).apply()
        // let the background listener pick up new or left chats
        if (MessageService.running) try { ctx.startService(android.content.Intent(ctx, MessageService::class.java).setAction("relisten")) } catch (_: Exception) {}
        else MessageService.start(ctx)
    }
    fun code(ctx: Context): String? = prefs(ctx).getString("code", null)?.takeIf { it in codes(ctx) } ?: codes(ctx).firstOrNull()
    fun open(ctx: Context, c: String) = prefs(ctx).edit().putString("code", c).apply()
    fun visible(ctx: Context, c: String) = !prefs(ctx).getBoolean("hide_$c", false)
    fun setVisible(ctx: Context, c: String, on: Boolean) = prefs(ctx).edit().putBoolean("hide_$c", !on).apply()
    fun visibleCodes(ctx: Context) = codes(ctx).filter { visible(ctx, it) }
    fun cachedName(ctx: Context, c: String) = prefs(ctx).getString("gname_$c", null) ?: "Group $c"
    private fun addGroup(ctx: Context, c: String, name: String?) {
        saveCodes(ctx, codes(ctx) + c); open(ctx, c)
        if (name != null) prefs(ctx).edit().putString("gname_$c", name).apply()
        syncMyGroups(ctx); shareNow(ctx)
    }

    fun myName(ctx: Context): String = prefs(ctx).getString("name", null) ?: "Skier"
    fun setName(ctx: Context, n: String) {
        val v = n.trim().take(30)
        prefs(ctx).edit().putString("name", v).apply(); publishMe(ctx)
        // friends' private chat titles come from names.<uid> in the chat; group members' from reads/<uid>.name
        val u = uid() ?: return
        for (c in codes(ctx)) {
            if (dmPeer(ctx, c) != null) db().collection("groups").document(c).update("names.$u", v)
            db().collection("groups").document(c).collection("reads").document(u).set(mapOf("name" to v), com.google.firebase.firestore.SetOptions.merge())
        }
    }
    /** Current names by uid (people directory / group receipts), so old messages and chats show today's names. */
    val nameCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Private chats: refresh each title from the friend's current name; [changed] runs when one was renamed. */
    fun refreshDmNames(ctx: Context, changed: () -> Unit) {
        for (c in codes(ctx)) {
            val peer = dmPeer(ctx, c) ?: continue
            names(c, listOf(peer)) { m ->
                val n = m[peer]?.trim()?.takeIf { it.isNotEmpty() && it != "Skier" } ?: return@names
                nameCache[peer] = n
                if (prefs(ctx).getString("gname_$c", null) != n) { prefs(ctx).edit().putString("gname_$c", n).apply(); changed() }
            }
        }
    }
    /** The user has typed a real name (the "Skier" placeholder doesn't count). */
    fun hasName(ctx: Context) = prefs(ctx).getString("name", null)?.trim()?.let { it.isNotEmpty() && it != "Skier" } == true
    /** Asks for the name (sheet) and then runs [then]; runs it at once when the name is already set. */
    fun needName(a: android.app.Activity, why: String? = null, then: () -> Unit = {}) {
        if (hasName(a)) { then(); return }
        val f = Ui.field(a, "Your name, e.g. Maria").apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(30))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(Ui.text(a, 15f, Ui.MUTED).apply { text = why ?: "Welcome to SnowSlope-DEV! Pick the name your friends will see."; setLineSpacing(0f, 1.2f); setPadding(0, 0, 0, Ui.dp(a, 12)) })
            for ((icon, t) in listOf(
                "🔎" to "Friends can find you and send you a message request",
                "💬" to "Your messages and meeting points show who sent them",
                "🗺️" to "Your dot on their map and watch carries your name",
                "👥" to "Group moderators know who they're adding")) {
                addView(android.widget.LinearLayout(a).apply {
                    setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4))
                    addView(Ui.text(a, 16f).apply { text = icon; setPadding(0, 0, Ui.dp(a, 12), 0) })
                    addView(Ui.text(a, 14f, Ui.ON).apply { text = t; setLineSpacing(0f, 1.15f) }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                })
            }
            addView(Ui.text(a, 12f, Ui.MUTED).apply { text = "Until you set it, your location isn't shared and nobody can find you. You can change it any time in Chats."; setLineSpacing(0f, 1.15f); setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 14)) })
            addView(f)
        }
        Ui.ask(a, "👋 What's your name?", null, "Save", content = box, cancel = "Later") {
            val n = f.text.toString().trim()
            if (n.isEmpty() || n.equals("Skier", true)) { android.widget.Toast.makeText(a, "Enter your name", android.widget.Toast.LENGTH_SHORT).show(); false }
            else { setName(a, n); android.widget.Toast.makeText(a, "Hi $n!", android.widget.Toast.LENGTH_SHORT).show(); then(); true }
        }
    }

    // ---- people directory: find someone by name and send a message request ----
    data class Person(val uid: String, val name: String)
    fun findable(ctx: Context) = prefs(ctx).getBoolean("findable", true)
    fun setFindable(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("findable", on).apply(); publishMe(ctx) }
    fun publishMe(ctx: Context) {
        val u = uid() ?: return
        val ref = try { db().collection("people").document(u) } catch (e: Exception) { return }
        val n = myName(ctx)
        if (!findable(ctx) || !hasName(ctx)) { ref.delete(); return }
        ref.set(mapOf("name" to n, "q" to Translit.toAscii(n).lowercase(), "ts" to System.currentTimeMillis()))
    }
    /** Set by the app (removed friends), so search can leave them out. */
    var removedCache: Set<String> = emptySet()
    fun searchPeople(q: String, done: (List<Person>) -> Unit) {
        val s = Translit.toAscii(q.trim()).lowercase()
        if (s.length < 2) { done(emptyList()); return }
        db().collection("people").orderBy("q").startAt(s).endAt(s + "\uf8ff").limit(25).get()
            .addOnSuccessListener { r -> done(r.documents.filter { it.id != uid() && it.id !in removedCache }.map { Person(it.id, it.getString("name") ?: "?") }) }
            .addOnFailureListener { done(emptyList()) }
    }
    // ---- removed friends: hidden from map, watch, search and message requests; private chat deleted ----
    fun removed(ctx: Context): Map<String, String> = prefs(ctx).getString("removed", "")!!.split("\n").filter { "\t" in it }
        .associate { it.substringBefore("\t") to it.substringAfter("\t") }.also { removedCache = it.keys }
    private fun saveRemoved(ctx: Context, m: Map<String, String>) {
        prefs(ctx).edit().putString("removed", m.entries.joinToString("\n") { it.key + "\t" + it.value.replace("\n", " ").replace("\t", " ") }).apply()
        uid()?.let { u -> db().collection("users").document(u).set(mapOf("removed" to m.keys.toList()), com.google.firebase.firestore.SetOptions.merge()) }
    }
    fun isRemoved(ctx: Context, who: String) = who in removed(ctx)
    fun removeFriend(ctx: Context, who: String, name: String, done: (String?) -> Unit) {
        val me = uid() ?: return done("Not signed in")
        saveRemoved(ctx, removed(ctx) + (who to name))
        if (watchFriend(ctx) == who) setWatchFriend(ctx, null)
        val c = dmCode(me, who)
        prefs(ctx).edit().putBoolean("dmgone_$c", true).apply()
        if (c in codes(ctx)) { saveCodes(ctx, codes(ctx) - c); syncMyGroups(ctx) }
        // the private chat goes for both of you
        db().collection("groups").document(c).delete().addOnCompleteListener { done(null) }
    }
    fun undoRemove(ctx: Context, who: String) {
        saveRemoved(ctx, removed(ctx) - who)
        uid()?.let { prefs(ctx).edit().remove("dmgone_" + dmCode(it, who)).apply() }
    }
    fun sharing(ctx: Context) = prefs(ctx).getBoolean("share", true)
    /** Friends hidden on your own maps (they still see you if you share). */
    fun friendsHidden(ctx: Context) = prefs(ctx).getBoolean("hide_map", false)
    /** Which chats (groups and private chats) each person was seen in. A person is on my map when ANY of them is shown:
     *  the friend eye (= your private chat with them) or the eye of any group they are in. */
    val friendCodes = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    fun shownOnMap(ctx: Context, uid: String) = friendCodes[uid]?.any { visible(ctx, it) } ?: true
    /** The private chat with this person, if you are friends. */
    fun friendDm(ctx: Context, uid: String): String? = uid()?.let { dmCode(it, uid) }?.takeIf { it in codes(ctx) }
    fun onMap(ctx: Context, list: List<Friend>, uid: (Friend) -> String): List<Friend> {
        if (friendsHidden(ctx)) return emptyList()
        val km = rangeKm(ctx); val me = myPos
        return list.filter { f -> shownOnMap(ctx, uid(f)) && (km == null || me == null || uid(f) == TEST_UID || run {
            val r = FloatArray(1); android.location.Location.distanceBetween(me.first, me.second, f.lat, f.lon, r); r[0] <= km * 1000 }) }
    }
    /** Map range for friends (Friends sheet slider): km steps, last = unlimited (null). Default 40 km. */
    val RANGE_KM = listOf(1, 2, 5, 10, 20, 40, 60, 100, 200, 500, 1000, -1)
    fun rangeIdx(ctx: Context) = prefs(ctx).getInt("range_idx", RANGE_KM.indexOf(40)).coerceIn(0, RANGE_KM.size - 1)
    fun setRangeIdx(ctx: Context, i: Int) = prefs(ctx).edit().putInt("range_idx", i).apply()
    fun rangeKm(ctx: Context): Int? = RANGE_KM[rangeIdx(ctx)].takeIf { it > 0 }
    /** My last position (set by the map screens) for the range filter. */
    @Volatile var myPos: Pair<Double, Double>? = null
    fun setFriendsHidden(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("hide_map", on).apply()
    fun setSharing(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("share", on).apply()
    // ---- status bubble ("what's on your mind"); empty = auto-generated ski/snowboard line ----
    fun myStatus(ctx: Context): String = prefs(ctx).getString("status", "") ?: ""
    fun setStatus(ctx: Context, s: String) = prefs(ctx).edit().putString("status", s.trim().take(60)).apply()
    fun snowboard(ctx: Context) = prefs(ctx).getBoolean("board", false)
    fun setSnowboard(ctx: Context, b: Boolean) = prefs(ctx).edit().putBoolean("board", b).apply()

    private val SKI = listOf("Carving all day 🎿", "Hunting fresh powder ❄️", "One more run!", "Bluebird day ☀️", "Legs on fire 🔥",
        "Send it! 🚀", "First chair crew ⛷️", "Lost a pole, brb", "Après-ski soon? 🍻", "Pizza… french fries… pizza 🍕",
        "Edges sharp, mind sharper", "Moguls are my cardio", "Hot chocolate break ☕", "Who's up for black runs?")
    private val BOARD = listOf("Shredding the pow 🏂", "Buttering around 🧈", "Sitting in the snow, as usual 😅", "Strapping in…",
        "Hunting kickers 🚀", "Tree run time 🌲", "One more run!", "Bluebird day ☀️", "Catching edges & vibes",
        "Goofy and proud", "Park lap? 🛹", "Après soon? 🍻", "Waiting for the skiers 😎", "Hot chocolate break ☕")
    /** The bubble text: your own words, else a line that fits what you're doing (on a lift, fast, or a rotating fun one). */
    fun statusLine(ctx: Context, onLift: String?, onRun: String?, speedMs: Float): String {
        myStatus(ctx).takeIf { it.isNotBlank() }?.let { return it }
        val board = snowboard(ctx)
        val turn = (System.currentTimeMillis() / 600_000 % 3).toInt()
        if (onLift != null) return listOf("Chairlift chill on $onLift 🚡", "Going up: $onLift", "Riding $onLift ⬆️")[turn]
        if (onRun != null) {
            if (speedMs > 14f) return "Flying down $onRun · ${(speedMs * 3.6).toInt()} km/h 💨"
            return if (board) listOf("Shredding $onRun 🏂", "On $onRun 🏂", "Riding $onRun")[turn] else listOf("Carving $onRun 🎿", "On $onRun ⛷️", "Skiing $onRun")[turn]
        }
        if (speedMs > 14f) return "Flying at ${(speedMs * 3.6).toInt()} km/h 💨"
        val l = if (board) BOARD else SKI
        val k = System.currentTimeMillis() / 900_000 + Math.abs((uid() ?: myName(ctx)).hashCode())
        return l[(k % l.size).toInt()]
    }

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

    /** Your group list in users/{uid}, so a Google sign-in on a new phone brings the groups back. */
    private fun syncMyGroups(ctx: Context) {
        val u = uid() ?: return
        db().collection("users").document(u).set(mapOf("groups" to codes(ctx), "name" to myName(ctx)), com.google.firebase.firestore.SetOptions.merge())
    }
    fun restoreGroups(ctx: Context, done: () -> Unit) {
        val u = uid() ?: return done()
        db().collection("users").document(u).get().addOnSuccessListener { d ->
            @Suppress("UNCHECKED_CAST") val l = (d.get("groups") as? List<String>) ?: emptyList()
            if (l.isNotEmpty()) saveCodes(ctx, codes(ctx) + l)
            done()
            pruneGone(ctx, done)
        }.addOnFailureListener { done() }
    }

    /** Chats deleted on the server (e.g. the other person's account was removed) drop off this phone's list. */
    private fun pruneGone(ctx: Context, changed: () -> Unit) {
        for (c in codes(ctx)) {
            db().collection("groups").document(c).get(com.google.firebase.firestore.Source.SERVER).addOnSuccessListener { d ->
                @Suppress("UNCHECKED_CAST") val m = d.get("members") as? List<String>
                val out = !d.exists() || (d.getBoolean("dm") != true && m != null && uid() != null && uid() !in m)
                if (out && c in codes(ctx)) {
                    saveCodes(ctx, codes(ctx) - c)
                    if (prefs(ctx).getString("code", null) == c) prefs(ctx).edit().remove("code").apply()
                    syncMyGroups(ctx); changed()
                }
            }.addOnFailureListener { e ->   // members only can read a group: denied = you were removed
                if (e.message?.contains("PERMISSION_DENIED") == true && dmPeer(ctx, c) == null && c in codes(ctx)) { removedFromGroup(ctx, c); changed() }
            }
        }
    }

    fun create(ctx: Context, groupName: String, done: (String?, String?) -> Unit) = signIn(ctx) { uid ->
        if (uid == null) { done(null, "Couldn't sign in. Check your internet."); return@signIn }
        val code = (1..6).map { ABC.random() }.joinToString("")
        val n = groupName.take(40)
        db().collection("groups").document(code)
            .set(mapOf("name" to n, "members" to listOf(uid), "mod" to uid, "created" to System.currentTimeMillis()))
            .addOnSuccessListener { addGroup(ctx, code, n); done(code, null) }
            .addOnFailureListener { done(null, it.message) }
    }

    fun join(ctx: Context, code: String, done: (String?) -> Unit) {
        // invite token = 6-letter group code + invite key (groups whose link was reset); plain codes still work for older groups
        val t = code.trim().uppercase().filter { it.isLetterOrDigit() }
        if (t.length < 6) { done("Enter the 6-letter group code"); return }   // an empty code crashed Firestore (document(""))
        join2(ctx, t, done)
    }
    private fun join2(ctx: Context, t: String, done: (String?) -> Unit) = signIn(ctx) { uid ->
        if (uid == null) { done("Couldn't sign in. Check your internet."); return@signIn }
        val c = t.take(6); val key = t.drop(6)
        db().collection("groups").document(c).update(mapOf("members" to FieldValue.arrayUnion(uid), "jk" to key))
            .addOnSuccessListener { addGroup(ctx, c, null); prefs(ctx).edit().remove("left_$c").apply(); groupName(ctx, c) {}; done(null) }
            .addOnFailureListener { done(when {
                it.message?.contains("NOT_FOUND") == true -> "No group with code $c"
                it.message?.contains("PERMISSION_DENIED") == true -> "This invite doesn't work any more, or the group is invite-only. Ask its moderator to add you."
                else -> it.message }) }
    }

    /** Newest message time you have seen in group [c]. */
    fun seenTs(ctx: Context, c: String) = prefs(ctx).getLong("seen_$c", if (c == prefs(ctx).getString("code", null)) prefs(ctx).getLong("seen", 0) else 0)
    fun markSeen(ctx: Context, c: String) { prefs(ctx).edit().putLong("seen_$c", System.currentTimeMillis()).apply(); Push.clear(ctx, c) }

    fun leave(ctx: Context, c: String) {
        prefs(ctx).edit().putLong("left_$c", System.currentTimeMillis()).apply()
        saveCodes(ctx, codes(ctx) - c)
        if (prefs(ctx).getString("code", null) == c) prefs(ctx).edit().remove("code").apply()
        val u = uid()
        if (u != null) db().collection("groups").document(c).collection("pos").document(u).delete()
        // take yourself out of the members too (else a moderator's list still shows you); a leaving moderator hands over
        if (u != null && dmPeer(ctx, c) == null) {
            val g = db().collection("groups").document(c)
            g.get().addOnSuccessListener { d ->
                @Suppress("UNCHECKED_CAST") val m = (d.get("members") as? List<String>) ?: return@addOnSuccessListener
                val upd = HashMap<String, Any>(); upd["members"] = FieldValue.arrayRemove(u)
                if (modOf(d) == u) (coMods(d).firstOrNull { it != u && it in m } ?: m.firstOrNull { it != u })?.let { upd["mod"] = it }
                if (u in coMods(d)) upd["mods"] = FieldValue.arrayRemove(u)
                g.update(upd)
            }
        }
        syncMyGroups(ctx)
    }

    // ---- moderators: whoever created the group (older groups: the first member) ----
    fun modOf(d: com.google.firebase.firestore.DocumentSnapshot): String? {
        @Suppress("UNCHECKED_CAST") return d.getString("mod") ?: (d.get("members") as? List<String>)?.firstOrNull()
    }
    @Suppress("UNCHECKED_CAST")
    fun coMods(d: com.google.firebase.firestore.DocumentSnapshot): List<String> = (d.get("mods") as? List<String>) ?: emptyList()
    /** Owner or co-moderator. */
    fun isMod(d: com.google.firebase.firestore.DocumentSnapshot, who: String? = uid()) = who != null && (modOf(d) == who || who in coMods(d))
    private fun upd(c: String, m: Map<String, Any>, done: (String?) -> Unit) =
        db().collection("groups").document(c).update(m).addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    /** Owner: make [who] a co-moderator, or not. */
    fun setCoMod(c: String, who: String, on: Boolean, done: (String?) -> Unit) =
        upd(c, mapOf("mods" to if (on) FieldValue.arrayUnion(who) else FieldValue.arrayRemove(who)), done)
    /** Owner: hand the group over to [who] (you stay as co-moderator). */
    fun makeOwner(c: String, who: String, done: (String?) -> Unit) {
        val me = uid() ?: return done("Not signed in")
        upd(c, mapOf("mod" to who, "mods" to FieldValue.arrayUnion(me)), done)
    }
    /** Only moderators can add people (the invite link stops working). */
    fun setClosed(c: String, on: Boolean, done: (String?) -> Unit) = upd(c, mapOf("closed" to on), done)
    /** New invite key: links shared before stop working. Returns the new invite token. */
    fun resetInvite(c: String, done: (String?, String?) -> Unit) {
        val k = (1..4).map { ABC.random() }.joinToString("")
        upd(c, mapOf("key" to k)) { err -> done(if (err == null) c + k else null, err) }
    }
    /** Invite token for links: code + key (just the code for groups never reset). */
    fun inviteToken(c: String, done: (String) -> Unit) {
        db().collection("groups").document(c).get().addOnSuccessListener { d -> done(c + (d.getString("key") ?: "")) }.addOnFailureListener { done(c) }
    }
    /** Meeting point for the group: everyone sees it on the map and watch and gets a notification. */
    fun setMeet(ctx: Context, c: String, lat: Double, lon: Double, note: String, done: (String?) -> Unit) =
        upd(c, mapOf("meet" to mapOf("lat" to lat, "lon" to lon, "note" to note.take(60), "by" to myName(ctx), "uid" to (uid() ?: ""), "ts" to System.currentTimeMillis()))) { err ->
            // and a message in the group chat; tapping it routes there
            if (err == null) uid()?.let { u -> db().collection("groups").document(c).collection("messages").add(mapOf("uid" to u, "name" to myName(ctx),
                "text" to ("📍 Meeting point" + if (note.isNotBlank()) ": " + note.take(60) else "") + "\nTap for the route", "ts" to System.currentTimeMillis(),
                "meet" to mapOf("lat" to lat, "lon" to lon))) }
            done(err)
        }
    /** Remove the meeting point; the group gets a chat message (and its notification). */
    fun clearMeet(ctx: Context, c: String, done: (String?) -> Unit) = upd(c, mapOf("meet" to FieldValue.delete())) { err ->
        if (err == null) uid()?.let { u -> db().collection("groups").document(c).collection("messages").add(mapOf("uid" to u, "name" to myName(ctx),
            "text" to "📍 Meeting point removed", "ts" to System.currentTimeMillis())) }
        done(err)
    }
    /** The group's current meeting point (null = none). */
    fun currentMeet(c: String, done: (Pair<Double, Double>?) -> Unit) {
        db().collection("groups").document(c).get().addOnSuccessListener { d ->
            val m = d.get("meet") as? Map<*, *>
            done(m?.let { ((it["lat"] as? Number)?.toDouble() ?: return@let null) to ((it["lon"] as? Number)?.toDouble() ?: return@let null) })
        }.addOnFailureListener { done(null) }
    }
    data class Meet(val code: String, val group: String, val lat: Double, val lon: Double, val note: String, val by: String, val ts: Long)
    /** Meeting points of the groups shown on the map. */
    fun listenMeets(ctx: Context, cb: (List<Meet>) -> Unit): List<ListenerRegistration> {
        val per = HashMap<String, Meet?>()
        return visibleCodes(ctx).filter { dmPeer(ctx, it) == null }.map { c ->
            db().collection("groups").document(c).addSnapshotListener { d, _ ->
                if (d == null) return@addSnapshotListener
                val m = d.get("meet") as? Map<*, *>
                per[c] = if (m == null) null else Meet(c, d.getString("name") ?: cachedName(ctx, c), (m["lat"] as? Number)?.toDouble() ?: 0.0,
                    (m["lon"] as? Number)?.toDouble() ?: 0.0, m["note"] as? String ?: "", m["by"] as? String ?: "", (m["ts"] as? Number)?.toLong() ?: 0)
                cb(per.values.filterNotNull().filter { System.currentTimeMillis() - it.ts < 12 * 3600_000L })   // a meeting point lasts the day
            }
        }
    }
    /** Where each member was last seen (map positions), for the member list. */
    fun positions(c: String, done: (Map<String, Friend>) -> Unit) {
        db().collection("groups").document(c).collection("pos").get().addOnSuccessListener { s ->
            done(s.documents.mapNotNull { d -> Friend(d.id, d.getString("name") ?: "?", d.getDouble("lat") ?: return@mapNotNull null,
                d.getDouble("lon") ?: return@mapNotNull null, d.getLong("ts") ?: 0, d.getString("on") ?: "", d.getString("st") ?: "") }.associateBy { it.uid })
        }.addOnFailureListener { done(emptyMap()) }
    }
    private fun act(ctx: Context) = mapOf("by" to myName(ctx), "ts" to System.currentTimeMillis())
    /** Moderator adds someone straight in (they get a notification). */
    fun addMember(ctx: Context, c: String, who: String, done: (String?) -> Unit) {
        db().collection("groups").document(c).update(mapOf("members" to FieldValue.arrayUnion(who), "act" to act(ctx)))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }
    /** Moderator removes someone: out of the members and off the map (they get a notification). */
    fun kick(ctx: Context, c: String, who: String, done: (String?) -> Unit) {
        val g = db().collection("groups").document(c)
        db().batch().update(g, mapOf("members" to FieldValue.arrayRemove(who), "act" to act(ctx)))
            .delete(g.collection("pos").document(who)).commit()
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }
    /** Muted chat: no notifications, toasts or watch messages until mute_until_<code> (Long.MAX_VALUE = until turned back on). */
    fun muted(ctx: Context, c: String): Boolean {
        val p = prefs(ctx)
        if (p.getBoolean("mute_all", false)) return true     // Settings › Mute notifications
        if (p.getBoolean("mute_$c", false)) return true      // older "always" mute
        return System.currentTimeMillis() < p.getLong("mute_until_$c", 0L)
    }
    fun muteAll(ctx: Context) = prefs(ctx).getBoolean("mute_all", false)
    fun setMuteAll(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("mute_all", on).apply()
    fun mutedUntil(ctx: Context, c: String): Long = if (prefs(ctx).getBoolean("mute_$c", false)) Long.MAX_VALUE else prefs(ctx).getLong("mute_until_$c", 0L)
    fun setMuted(ctx: Context, c: String, on: Boolean) = muteFor(ctx, c, if (on) Long.MAX_VALUE else 0L)
    /** ms = how long; Long.MAX_VALUE = until turned back on; 0 = unmute. */
    fun muteFor(ctx: Context, c: String, ms: Long) {
        val until = when { ms <= 0L -> 0L; ms == Long.MAX_VALUE -> Long.MAX_VALUE; else -> System.currentTimeMillis() + ms }
        prefs(ctx).edit().remove("mute_$c").putLong("mute_until_$c", until).apply()
    }
    /** "Muted for 7 h", "Muted until you turn it on", or null. */
    fun muteLabel(ctx: Context, c: String): String? {
        if (!muted(ctx, c)) return null
        val u = mutedUntil(ctx, c)
        if (u == Long.MAX_VALUE) return "Muted"
        val m = (u - System.currentTimeMillis()) / 60_000L
        return if (m >= 60) "Muted ${(m + 30) / 60} h" else "Muted ${maxOf(1, m)} min"
    }
    /** Moderator renames the group. */
    fun rename(ctx: Context, c: String, name: String, done: (String?) -> Unit) {
        val n = name.trim().take(40)
        db().collection("groups").document(c).update(mapOf("name" to n, "act" to act(ctx)))
            .addOnSuccessListener { prefs(ctx).edit().putString("gname_$c", n).apply(); done(null) }.addOnFailureListener { done(it.message) }
    }
    /** Moderator deletes the group for everyone (they get a notification). */
    fun deleteGroup(ctx: Context, c: String, done: (String?) -> Unit) {
        db().collection("groups").document(c).delete()
            .addOnSuccessListener { removedFromGroup(ctx, c); done(null) }.addOnFailureListener { done(it.message) }
    }

    /** Names of [uids] from the people directory, else from read receipts. */
    fun names(c: String, uids: List<String>, done: (Map<String, String>) -> Unit) {
        if (uids.isEmpty()) return done(emptyMap())
        val out = HashMap<String, String>(); var left = uids.size
        for (u in uids) db().collection("people").document(u).get().addOnCompleteListener { t ->
            if (t.isSuccessful) t.result?.getString("name")?.takeIf { it != "Skier" }?.let { out[u] = it; nameCache[u] = it }
            if (out[u] != null) { if (--left == 0) done(out); return@addOnCompleteListener }
            db().collection("groups").document(c).collection("reads").document(u).get().addOnCompleteListener { r ->
                if (r.isSuccessful) r.result?.getString("name")?.takeIf { it != "Skier" }?.let { out[u] = it; nameCache[u] = it }
                if (--left == 0) done(out)
            }
        }
    }
    /** From a push or the group listener: you were added by a moderator / removed. */
    fun addedToGroup(ctx: Context, c: String, name: String) {
        if (c in codes(ctx)) return
        saveCodes(ctx, codes(ctx) + c); if (name.isNotBlank()) prefs(ctx).edit().putString("gname_$c", name).apply(); syncMyGroups(ctx); shareNow(ctx)
    }
    fun removedFromGroup(ctx: Context, c: String) {
        prefs(ctx).edit().putLong("left_$c", System.currentTimeMillis()).apply()
        if (c !in codes(ctx)) return
        saveCodes(ctx, codes(ctx) - c)
        if (prefs(ctx).getString("code", null) == c) prefs(ctx).edit().remove("code").apply()
        syncMyGroups(ctx)
    }

    fun groupName(ctx: Context, c: String, done: (String) -> Unit) {
        db().collection("groups").document(c).get().addOnSuccessListener {
            if (it.getBoolean("dm") == true) { rememberDm(ctx, c, it); done(cachedName(ctx, c)); return@addOnSuccessListener }
            val n = it.getString("name") ?: c
            prefs(ctx).edit().putString("gname_$c", n).apply(); done(n)
        }
    }

    // ---- private chats: a two-person group with a fixed code per pair (D + 9 letters), not shown on the map ----
    fun dmPeer(ctx: Context, c: String): String? = prefs(ctx).getString("dm_$c", null)
    fun dmCode(a: String, b: String): String {
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(listOf(a, b).sorted().joinToString("|").toByteArray())
        return "D" + (0 until 9).joinToString("") { ABC[(h[it].toInt() and 0xff) % ABC.length].toString() }
    }
    private fun rememberDm(ctx: Context, c: String, d: com.google.firebase.firestore.DocumentSnapshot): Boolean {
        val me = uid() ?: return false
        @Suppress("UNCHECKED_CAST") val members = (d.get("members") as? List<String>) ?: return false
        val peer = members.firstOrNull { it != me } ?: return false
        @Suppress("UNCHECKED_CAST") val names = (d.get("names") as? Map<String, String>) ?: emptyMap()
        val p = prefs(ctx)
        if (p.getBoolean("dmgone_$c", false)) return false        // you declined it
        if (isRemoved(ctx, peer)) return false                      // you removed this person
        val isNew = c !in codes(ctx)
        @Suppress("UNCHECKED_CAST") val acc = (d.get("accepted") as? List<String>)?.joinToString(",")
        val decl = d.getString("declined")
        val changed = isNew || p.getString("dmacc_$c", null) != acc || p.getString("dmdecl_$c", null) != decl
        p.edit().putString("dm_$c", peer).putString("gname_$c", nameCache[peer] ?: names[peer]?.takeIf { it.isNotBlank() && it != "Skier" } ?: p.getString("gname_$c", null) ?: names[peer] ?: "Friend")
            .putString("dmacc_$c", acc).putString("dmdecl_$c", decl)
            .apply { if (isNew) putBoolean("hide_$c", true) }.apply()
        if (isNew) saveCodes(ctx, codes(ctx) + c)
        autoShareDm(ctx, c)
        return changed
    }
    /**
     * Once both sides of a private chat have accepted, share locations with each other automatically (once per chat;
     * if the user hides it later we leave it hidden). A tip saying where to turn it off is queued for the next screen.
     */
    fun autoShareDm(ctx: Context, c: String) {
        val p = prefs(ctx); val peer = dmPeer(ctx, c) ?: return; val me = uid() ?: return
        val a = dmAccepted(ctx, c) ?: return
        if (me !in a || peer !in a || dmDeclined(ctx, c) || p.getBoolean("dmshare_$c", false)) return
        p.edit().putBoolean("dmshare_$c", true).putBoolean("hide_$c", false).putBoolean("dmsharetip_$c", true).apply()
        shareNow(ctx)   // new friend: they see you right away, not at the next scheduled update
    }
    /** Send my last known position now (new group or friend), so the first position doesn't wait for the next timed update. */
    fun shareNow(ctx: Context) {
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val l = listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: SecurityException) { null } }.maxByOrNull { it.time } ?: return
        postPosition(ctx, l.latitude, l.longitude, "", myStatus(ctx))
    }
    /** Shows the queued "you're now sharing your location with …" sheets (one per chat, once). */
    fun showShareTips(a: android.app.Activity) {
        val p = prefs(a)
        val c = codes(a).firstOrNull { p.getBoolean("dmsharetip_$it", false) } ?: return
        p.edit().remove("dmsharetip_$c").apply()
        if (a.isFinishing) return
        val n = cachedName(a, c)
        Ui.ask(a, "📍 Sharing location with $n",
            "You're chatting now, so you and $n see each other on the map and on the watch." +
                (if (!sharing(a)) "\n\nYour location sharing is switched off overall, so $n won't see you until you turn on Chats › Share my location." else "") +
                "\n\nTo stop: open the chat with $n › ⋮ › Hide from map and watch. To stop for everyone: Chats › Share my location.",
            "OK", cancel = null, neutral = "Stop sharing", onNeutral = { setVisible(a, c, false); android.widget.Toast.makeText(a, "Not sharing with $n", android.widget.Toast.LENGTH_SHORT).show() }) { true }
            .setOnDismissListener { showShareTips(a) }
    }
    private fun dmAccepted(ctx: Context, c: String): List<String>? = prefs(ctx).getString("dmacc_$c", null)?.split(",")
    /** Someone asked to message you and you haven't accepted yet. */
    fun dmNeedsMyOk(ctx: Context, c: String): Boolean { val a = dmAccepted(ctx, c) ?: return false; return dmPeer(ctx, c) != null && uid() !in a && !dmDeclined(ctx, c) }
    /** You asked; they haven't accepted yet. */
    fun dmWaiting(ctx: Context, c: String): Boolean { val a = dmAccepted(ctx, c) ?: return false; return dmPeer(ctx, c)?.let { it !in a } == true && !dmDeclined(ctx, c) }
    fun dmDeclined(ctx: Context, c: String) = prefs(ctx).getString("dmdecl_$c", null) != null
    fun acceptDm(ctx: Context, c: String, done: (String?) -> Unit) {
        val me = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).update("accepted", FieldValue.arrayUnion(me))
            .addOnSuccessListener { prefs(ctx).edit().putString("dmacc_$c", ((dmAccepted(ctx, c) ?: emptyList()) + me).joinToString(",")).apply(); autoShareDm(ctx, c); done(null) }
            .addOnFailureListener { done(it.message) }
    }
    fun declineDm(ctx: Context, c: String, done: (String?) -> Unit) {
        val me = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).update("declined", me).addOnCompleteListener {
            prefs(ctx).edit().putBoolean("dmgone_$c", true).apply()
            leave(ctx, c); done(null)
        }
    }
    /** Changes to one private chat (accepted / declined). */
    fun listenDm(ctx: Context, c: String, onChange: () -> Unit): ListenerRegistration =
        db().collection("groups").document(c).addSnapshotListener { d, _ -> if (d != null && d.exists() && rememberDm(ctx, c, d)) onChange() }
    /** Open (or start) a private chat with [peer]. */
    fun openDm(ctx: Context, peer: String, peerName: String, request: Boolean = false, done: (String?, String?) -> Unit) = signIn(ctx) { me ->
        if (me == null) { done(null, "Couldn't sign in. Check your internet."); return@signIn }
        if (peer == me) { done(null, "That's you"); return@signIn }
        val c = dmCode(me, peer)
        val ref = db().collection("groups").document(c)
        val ok = {
            val p = prefs(ctx); val isNew = c !in codes(ctx)
            p.edit().putString("dm_$c", peer).putString("gname_$c", peerName).remove("dmgone_$c").apply { if (isNew) putBoolean("hide_$c", true) }.apply()
            addGroup(ctx, c, peerName); autoShareDm(ctx, c); done(c, null)
        }
        ref.get().addOnSuccessListener { d ->
            if (d.exists()) ok()
            else ref.set(mapOf("name" to "", "dm" to true, "members" to listOf(me, peer), "names" to mapOf(me to myName(ctx), peer to peerName),
                // a request from search: the other side has to accept first (friends from a shared group are accepted already)
                "accepted" to (if (request) listOf(me) else listOf(me, peer)),
                "created" to System.currentTimeMillis())).addOnSuccessListener {
                    prefs(ctx).edit().putString("dmacc_$c", (if (request) listOf(me) else listOf(me, peer)).joinToString(",")).apply(); ok()
                }.addOnFailureListener { done(null, it.message) }
        }.addOnFailureListener { done(null, it.message) }
    }
    /** Private chats someone else started with you show up here (realtime). [onNew] runs when one is added. */
    fun listenDms(ctx: Context, onNew: () -> Unit): ListenerRegistration? {
        val me = uid() ?: return null
        return db().collection("groups").whereArrayContains("members", me).addSnapshotListener { s, _ ->
            if (s == null) return@addSnapshotListener
            var added = false
            for (d in s.documents) {
                if (d.getBoolean("dm") == true) { if (rememberDm(ctx, d.id, d)) added = true }
                else if (d.id !in codes(ctx)) {
                    // new to this phone, or a moderator added you again after you left / were removed
                    val p = prefs(ctx); val known = p.contains("gname_${d.id}")
                    val actTs = (d.get("act") as? Map<*, *>)?.get("ts") as? Long ?: 0L
                    if (!known || actTs > p.getLong("left_${d.id}", 0)) { addedToGroup(ctx, d.id, d.getString("name") ?: ""); added = true }
                }
            }
            if (added) { syncMyGroups(ctx); onNew() }
        }
    }

    /** Picture message: JPEG as base64 in the message (max ~700 KB, fits a Firestore document); text = caption or "📷 Photo". */
    fun sendPhoto(ctx: Context, c: String, jpegB64: String, caption: String, done: (String?) -> Unit = {}) {
        val u = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).collection("messages")
            .add(mapOf("uid" to u, "name" to myName(ctx), "text" to caption.ifBlank { "📷 Photo" }.take(500), "img" to jpegB64, "ts" to System.currentTimeMillis()))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    /** GIF or video message. Small GIFs (<= 500 KB) go inline in the message ("gif" base64); bigger GIFs and all videos
     *  are uploaded to Firebase Storage chat/<code>/<id> and the message keeps the download URL ("media") + a JPEG thumbnail ("img"). */
    fun sendMedia(ctx: Context, c: String, kind: String, open: () -> java.io.InputStream?, size: Long, mime: String, thumbB64: String?, progress: (Int) -> Unit = {}, done: (String?) -> Unit = {}, extra: Map<String, Any> = emptyMap()) {
        val u = uid() ?: return done("Not signed in")
        val msg = mutableMapOf<String, Any>("uid" to u, "name" to myName(ctx), "text" to (when (kind) { "video" -> "🎬 Video"; "audio" -> "🎤 Voice message"; else -> "🎞 GIF" }), "mt" to kind, "ts" to System.currentTimeMillis())
        thumbB64?.let { msg["img"] = it }; msg.putAll(extra)
        val col = db().collection("groups").document(c).collection("messages")
        if (kind == "gif" && size in 1..500_000) {
            val b = try { open()?.use { it.readBytes() } } catch (e: Exception) { null } ?: return done("Can't read the GIF")
            msg["gif"] = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
            col.add(msg).addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }; return
        }
        val ins = try { open() } catch (e: Exception) { null } ?: return done("Can't read the file")
        val ext = when (kind) { "gif" -> "gif"; "audio" -> "m4a"; else -> mime.substringAfter('/', "mp4").take(5) }
        val ref = com.google.firebase.storage.FirebaseStorage.getInstance().reference.child("chat/$c/${java.util.UUID.randomUUID()}.$ext")
        ref.putStream(ins, com.google.firebase.storage.StorageMetadata.Builder().setContentType(mime).build())
            .addOnProgressListener { t -> val tot = if (t.totalByteCount > 0) t.totalByteCount else size; if (tot > 0) progress((100 * t.bytesTransferred / tot).toInt().coerceIn(0, 100)) }
            .continueWithTask { t -> if (!t.isSuccessful) throw t.exception ?: Exception("Upload failed"); ref.downloadUrl }
            .addOnCompleteListener { t ->
                try { ins.close() } catch (_: Exception) {}
                Geek.count(if (t.isSuccessful) "uploads_ok" else "uploads_fail")
                if (!t.isSuccessful) return@addOnCompleteListener done(t.exception?.let { e ->
                    val se = e as? com.google.firebase.storage.StorageException ?: e.cause as? com.google.firebase.storage.StorageException
                    (se?.let { "${it.errorCode} (HTTP ${it.httpResultCode}) " } ?: "") + (e.message ?: "") + (e.cause?.message?.let { " · $it" } ?: "") } ?: "Upload failed")
                msg["media"] = t.result.toString()
                col.add(msg).addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
            }
    }

    /** GIF from the online library: sent as its URL. */
    fun sendGifUrl(ctx: Context, c: String, url: String, done: (String?) -> Unit = {}) {
        val u = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).collection("messages")
            .add(mapOf("uid" to u, "name" to myName(ctx), "text" to "🎞 GIF", "mt" to "gif", "media" to url, "ts" to System.currentTimeMillis()))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    /** Small preview picture of a photo / video / GIF message (for notifications and toasts); may download a GIF. Not on the main thread for URL GIFs. */
    fun preview(img: String?, gif: String?, media: String?, mt: String?, maxPx: Int = 720): android.graphics.Bitmap? = try {
        val bytes = (img ?: gif)?.let { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }
            ?: if (mt == "gif" && media != null) java.net.URL(media).openStream().use { it.readBytes() } else null
        bytes?.let { b ->
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
        }
    } catch (e: Exception) { null }
    /** Same, reading the message from Firestore (blocking: background threads only). */
    fun previewOf(code: String, mid: String): android.graphics.Bitmap? = try {
        val d = com.google.android.gms.tasks.Tasks.await(db().collection("groups").document(code).collection("messages").document(mid).get(), 8, java.util.concurrent.TimeUnit.SECONDS)
        preview(d.getString("img"), d.getString("gif"), d.getString("media"), d.getString("mt"))
    } catch (e: Exception) { null }

    fun send(ctx: Context, c: String, text: String, done: (String?) -> Unit = {}) {
        val u = uid() ?: return done("Not signed in")
        db().collection("groups").document(c).collection("messages")
            .add(mapOf("uid" to u, "name" to myName(ctx), "text" to text.take(500), "ts" to System.currentTimeMillis()))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    fun listenMessages(ctx: Context, c: String, limit: Long = 100, onMsgs: (List<Msg>) -> Unit): ListenerRegistration =
        db().collection("groups").document(c).collection("messages")
            .orderBy("ts", Query.Direction.DESCENDING).limit(limit)
            .addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { s, _ ->
                if (s == null) return@addSnapshotListener
                val list = s.documents.mapNotNull { d ->
                    val mt = d.get("meet") as? Map<*, *>
                    Msg(d.getString("uid") ?: return@mapNotNull null, d.getString("name") ?: "?", d.getString("text") ?: "",
                        d.getLong("ts") ?: 0, d.metadata.hasPendingWrites(), (mt?.get("lat") as? Number)?.toDouble(), (mt?.get("lon") as? Number)?.toDouble(),
                        d.id, (d.get("r") as? Map<*, *>)?.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }?.toMap() ?: emptyMap(), d.getString("img"),
                        d.getString("mt"), d.getString("media"), d.getString("gif"), (d.getLong("dur") ?: 0L).toInt(),
                        d.getBoolean("ed") == true, d.getString("wave") ?: "")
                }.reversed()
                if (!s.metadata.isFromCache) markGot(ctx, c, list.filter { it.uid != uid() }.maxOfOrNull { it.ts } ?: 0)
                onMsgs(list)
            }

    /** Messages of all your groups: (group code, messages). */
    fun listenAllMessages(ctx: Context, onMsgs: (String, List<Msg>) -> Unit): List<ListenerRegistration> =
        codes(ctx).map { c -> listenMessages(ctx, c, 30) { onMsgs(c, it) } }

    private val gotSent = HashMap<String, Long>()
    /** "Delivered": this phone has received messages up to [ts]. */
    private fun markGot(ctx: Context, c: String, ts: Long) {
        if (ts <= (gotSent[c] ?: 0)) return
        val u = uid() ?: return
        gotSent[c] = ts
        db().collection("groups").document(c).collection("reads").document(u)
            .set(mapOf("got" to ts, "name" to myName(ctx)), com.google.firebase.firestore.SetOptions.merge())
    }
    private val readSent = HashMap<String, Long>()
    /** "Read": you saw messages up to [ts] on the chat screen. */
    fun markRead(ctx: Context, c: String, ts: Long) {
        if (ts <= (readSent[c] ?: 0)) return
        val u = uid() ?: return
        readSent[c] = ts; if (ts > (gotSent[c] ?: 0)) gotSent[c] = ts
        db().collection("groups").document(c).collection("reads").document(u)
            .set(mapOf("read" to ts, "got" to ts, "name" to myName(ctx)), com.google.firebase.firestore.SetOptions.merge())
    }

    /** Receipts of the other members (uid -> Receipt), plus everyone in the group (members list). */
    fun listenReceipts(c: String, cb: (members: List<String>, r: Map<String, Receipt>) -> Unit): List<ListenerRegistration> {
        var members: List<String> = emptyList(); var receipts: Map<String, Receipt> = emptyMap()
        val g = db().collection("groups").document(c)
        return listOf(
            g.addSnapshotListener { d, e -> @Suppress("UNCHECKED_CAST")
                if (e?.message?.contains("PERMISSION_DENIED") == true) { cb(listOf("-"), receipts); return@addSnapshotListener }   // removed from the group
                members = (d?.get("members") as? List<String>) ?: return@addSnapshotListener; cb(members, receipts) },
            g.collection("reads").addSnapshotListener { s, _ ->
                if (s == null) return@addSnapshotListener
                receipts = s.documents.associate { it.id to Receipt(it.getString("name") ?: "?", it.getLong("got") ?: 0, it.getLong("read") ?: 0) }
                cb(members, receipts)
            })
    }

    /** Your position to every visible group (only while sharing is on). */
    /** Your top speed on the run you are on (km/h), set by the map screen; 0 = none. */
    /** "🏁 52 km/h" (⌚ when it came from the watch), or "" */
    fun speedTag(f: Friend) = if (f.vmax <= 0) "" else "🏁 ${f.vmax} km/h" + (if (f.vWatch) " ⌚" else "")
    @Volatile var topSpeed = 0
    @Volatile var topSpeedWatch = false
    fun postPosition(ctx: Context, lat: Double, lon: Double, on: String, st: String = "", manual: Boolean = false) {
        val u = uid() ?: return
        if (!sharing(ctx) || !hasName(ctx)) return   // no nameless "Skier" dots on friends' maps
        if (!manual && System.currentTimeMillis() < manualUntil(ctx)) return   // an "I'm here" pin wins over GPS for a while
        if (!manual) prefs(ctx).edit().putLong("pos_sent", System.currentTimeMillis()).apply()
        val doc = mapOf("name" to myName(ctx), "lat" to lat, "lon" to lon, "ts" to System.currentTimeMillis(), "on" to on.take(40), "st" to st.take(60), "man" to manual, "vmax" to (if (manual) 0 else topSpeed), "vsrc" to (if (topSpeedWatch) "watch" else "phone"))
        for (c in visibleCodes(ctx)) db().collection("groups").document(c).collection("pos").document(u).set(doc)
    }

    /** "I'm here": your position set by hand (GPS off, wrong or no signal); GPS updates wait 30 min. */
    fun postManual(ctx: Context, lat: Double, lon: Double, note: String) {
        prefs(ctx).edit().putLong("manual_until", System.currentTimeMillis() + 30 * 60_000L)
            .putFloat("man_lat", lat.toFloat()).putFloat("man_lon", lon.toFloat()).putString("man_note", note.ifBlank { "I'm here" }).apply()
        postPosition(ctx, lat, lon, "", "📍 " + note.ifBlank { "I'm here" }, manual = true)
    }
    fun manualUntil(ctx: Context) = prefs(ctx).getLong("manual_until", 0L)
    /** Your own "I'm here" pin while it is active: lat, lon, note. */
    fun manualPin(ctx: Context): Triple<Double, Double, String>? = prefs(ctx).let { p ->
        if (System.currentTimeMillis() >= manualUntil(ctx) || !p.contains("man_lat")) null
        else Triple(p.getFloat("man_lat", 0f).toDouble(), p.getFloat("man_lon", 0f).toDouble(), p.getString("man_note", "") ?: "") }
    fun clearManual(ctx: Context) = prefs(ctx).edit().remove("manual_until").apply()
    /** When your GPS position last went out (for "Synced X min ago"). */
    fun posSentAt(ctx: Context) = prefs(ctx).getLong("pos_sent", 0L)

    /** Friends of all visible groups (someone in two groups counts once, newest position wins). */
    // --- test friend: a fake person walking ~300 m around where you were when you turned it on (local only, nobody else sees it) ---
    const val TEST_UID = "test-buddy"
    fun testFriendOn(ctx: Context) = prefs(ctx).getBoolean("test_friend", false)
    fun setTestFriend(ctx: Context, lat: Double?, lon: Double?) {
        val e = prefs(ctx).edit()
        if (lat == null || lon == null) e.putBoolean("test_friend", false) else e.putBoolean("test_friend", true).putFloat("tf_lat", lat.toFloat()).putFloat("tf_lon", lon.toFloat())
        e.apply()
    }
    fun testFriend(ctx: Context): Friend? {
        if (!testFriendOn(ctx)) return null
        val p = prefs(ctx); val lat = p.getFloat("tf_lat", 0f).toDouble(); val lon = p.getFloat("tf_lon", 0f).toDouble()
        val a = (System.currentTimeMillis() % 600_000L) / 600_000.0 * 2 * Math.PI     // one lap in 10 min
        val dLat = 300.0 * Math.cos(a) / 111_320.0; val dLon = 300.0 * Math.sin(a) / (111_320.0 * Math.cos(Math.toRadians(lat)))
        return Friend(TEST_UID, "Test Buddy", lat + dLat, lon + dLon, System.currentTimeMillis(), "", "Testing the watch")
    }

    /** [all] = also hidden groups/friends (the Friends sheet lists them; maps filter with [onMap]). */
    fun listenFriends(ctx: Context, all: Boolean = false, onFriends: (List<Friend>) -> Unit): List<ListenerRegistration> {
        val per = HashMap<String, List<Friend>>()
        fun emit() {
            per.flatMap { (c, l) -> l.map { it.uid to c } }.groupBy({ it.first }, { it.second }).forEach { (u, cs) -> friendCodes[u] = cs.toSet() }
            onFriends(per.values.flatten().groupBy { it.uid }.map { (_, l) -> l.maxBy { it.ts }.let { f -> nameCache[f.uid]?.let { n -> f.copy(name = n) } ?: f } } + listOfNotNull(testFriend(ctx))) }
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val tick = object : Runnable { override fun run() { if (testFriendOn(ctx)) { emit(); h.postDelayed(this, 15_000) } } }
        if (testFriendOn(ctx)) h.post(tick)
        val fake = ListenerRegistration { h.removeCallbacksAndMessages(null) }
        return listOf(fake) + (if (all) codes(ctx) else visibleCodes(ctx)).map { c ->
            db().collection("groups").document(c).collection("pos").addSnapshotListener { s, _ ->
                if (s == null) return@addSnapshotListener
                val me = uid()
                val gone = removed(ctx).keys
                // positions carry the name they were sent with; use the friend's current name when we know it
                val stale = s.documents.filter { d -> d.id != me && !nameCache.containsKey(d.id) && d.getString("name").let { it == null || it == "Skier" || it == "?" } }.map { it.id }
                if (stale.isNotEmpty()) names(c, stale) { if (it.isNotEmpty()) emit() }
                per[c] = s.documents.mapNotNull { d ->
                    if (d.id == me || d.id in gone) return@mapNotNull null
                    Friend(d.id, nameCache[d.id] ?: d.getString("name") ?: "?", d.getDouble("lat") ?: return@mapNotNull null,
                        d.getDouble("lon") ?: return@mapNotNull null, d.getLong("ts") ?: 0, d.getString("on") ?: "", d.getString("st") ?: "",
                        (d.getLong("vmax") ?: 0L).toInt(), d.getString("vsrc") == "watch")
                }
                emit()
            }
        }
    }

    /** Friends seen in the last [maxAgeMin] minutes, nearest first, with distance (m) and bearing (deg from north). */
    data class Near(val f: Friend, val distM: Float, val bearing: Float, val ageMin: Int)
    /** Friend the watch follows first (null = the nearest ones). */
    fun watchFriend(c: Context): String? = c.getSharedPreferences("chat", Context.MODE_PRIVATE).getString("watch_uid", null)
    fun setWatchFriend(c: Context, uid: String?) { c.getSharedPreferences("chat", Context.MODE_PRIVATE).edit().putString("watch_uid", uid).apply() }

    fun nearest(friends: List<Friend>, lat: Double, lon: Double, maxAgeMin: Int = 30): List<Near> {
        val now = System.currentTimeMillis()
        val r = FloatArray(2)
        return friends.mapNotNull { f ->
            val age = ((now - f.ts) / 60000).toInt()
            if (age > maxAgeMin) return@mapNotNull null
            android.location.Location.distanceBetween(lat, lon, f.lat, f.lon, r)
            Near(f, r[0], (r[1] + 360) % 360, age)
        }.sortedBy { it.distM }
    }

    /** Google account of the signed-in user, or null while anonymous. */
    fun googleEmail(): String? = try {
        FirebaseAuth.getInstance().currentUser?.providerData?.firstOrNull { it.providerId == "google.com" }?.email
    } catch (e: Exception) { null }

    /**
     * Sign in with Google (Credential Manager). The anonymous account is upgraded in place, so groups stay;
     * if that Google account was already used on another phone, we switch to it and re-join the current group.
     */
    fun googleSignIn(a: Activity, done: (String?) -> Unit) {
        if (!ready(a)) { done("Firebase isn't set up"); return }
        val id = a.resources.getIdentifier("default_web_client_id", "string", a.packageName)
        if (id == 0) { done("Google sign-in isn't switched on in Firebase yet"); return }
        val opt = GetGoogleIdOption.Builder().setServerClientId(a.getString(id)).setFilterByAuthorizedAccounts(false).build()
        val req = GetCredentialRequest.Builder().addCredentialOption(opt).build()
        CredentialManager.create(a).getCredentialAsync(a, req, null, a.mainExecutor,
            object : androidx.credentials.CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onError(e: GetCredentialException) { done(e.message ?: "Google sign-in cancelled") }
                override fun onResult(r: GetCredentialResponse) {
                    val c = r.credential
                    if (c !is CustomCredential || c.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) { done("No Google account"); return }
                    val g = GoogleIdTokenCredential.createFrom(c.data)
                    val cred = GoogleAuthProvider.getCredential(g.idToken, null)
                    val auth = FirebaseAuth.getInstance()
                    if (!hasName(a)) g.givenName?.let { setName(a, it) } ?: g.displayName?.let { setName(a, it) }
                    val pic = g.profilePictureUri?.toString()
                    // switched to an existing Google account: re-join this phone's groups, then bring back that account's groups
                    val after: (String?) -> Unit = { err ->
                        if (err != null) done(err) else {
                            val mine = codes(a)
                            fun next(i: Int) { if (i >= mine.size) restoreGroups(a) { syncMyGroups(a); Avatars.syncMine(a); Avatars.fromUrlIfNone(a, pic); done(null) } else join(a, mine[i]) { next(i + 1) } }
                            next(0)
                        }
                    }
                    val u = auth.currentUser
                    if (u == null) auth.signInWithCredential(cred).addOnSuccessListener { after(null) }.addOnFailureListener { after(it.message) }
                    else u.linkWithCredential(cred).addOnSuccessListener { syncMyGroups(a); Avatars.fromUrlIfNone(a, pic); done(null) }.addOnFailureListener { e ->
                        if (e is FirebaseAuthUserCollisionException)
                            auth.signInWithCredential(cred).addOnSuccessListener { after(null) }.addOnFailureListener { after(it.message) }
                        else done(e.message)
                    }
                }
            })
    }

    fun signOutGoogle(ctx: Context) { try { FirebaseAuth.getInstance().signOut() } catch (_: Exception) {} }
}
