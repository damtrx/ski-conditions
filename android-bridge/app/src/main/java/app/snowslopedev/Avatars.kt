package app.snowslopedev

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import com.google.firebase.firestore.FirebaseFirestore
import java.io.File
import java.net.URL
import java.util.concurrent.Executors

/**
 * Profile photos. Each user's photo is a small square JPEG (160 px, ~8 KB) stored as base64 in
 * Firestore avatars/{uid} (no Firebase Storage needed). Phones cache them in memory and in cacheDir/av.
 */
object Avatars {
    private const val SIZE = 160
    private const val TTL = 6 * 3600_000L
    private val mem = LruCache<String, Bitmap>(80)
    /** uid -> time we last looked it up and found no photo (don't ask Firestore again for a while). */
    private val none = HashMap<String, Long>()
    private val waiting = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.cacheDir, "av").apply { mkdirs() }
    private fun file(ctx: Context, uid: String) = File(dir(ctx), uid.replace(':', '_') + ".jpg")
    /** "g:CODE" = a group's photo (gphotos/CODE), anything else = a user's (avatars/UID). */
    private fun doc(id: String) = if (id.startsWith("g:")) FirebaseFirestore.getInstance().collection("gphotos").document(id.removePrefix("g:"))
                                  else FirebaseFirestore.getInstance().collection("avatars").document(id)
    private fun mineFile(ctx: Context) = File(ctx.filesDir, "avatar.jpg")

    fun hasMine(ctx: Context) = mineFile(ctx).exists()
    fun mine(ctx: Context): Bitmap? = Chat.uid()?.let { mem.get(it) } ?: mineFile(ctx).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    // ---- live refresh: group photos follow Firestore in real time; user photos are re-checked after 30 min ----
    private val memAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val watched = HashMap<String, com.google.firebase.firestore.ListenerRegistration>()
    private val screens = ArrayList<java.lang.ref.WeakReference<android.app.Activity>>()
    /** Screens whose avatars update in place when a photo changes. */
    fun attach(a: android.app.Activity) { screens.removeAll { it.get() == null || it.get() === a }; screens += java.lang.ref.WeakReference(a) }
    /** Keep the photos of these groups live: a new photo shows at once on every attached screen. */
    fun watchGroups(ctx: Context, codes: Collection<String>) {
        val app = ctx.applicationContext
        val want = codes.map { "g:$it" }.toSet()
        watched.keys.filter { it !in want }.forEach { watched.remove(it)?.remove() }
        for (id in want) if (id !in watched) watched[id] = doc(id).addSnapshotListener { d, _ ->
            if (d == null) return@addSnapshotListener
            val s = d.getString("img")
            io.execute {
                val f = file(app, id)
                if (s == null) { if (f.exists() || mem.get(id) != null) { f.delete(); mem.remove(id); changed(id, null) }; return@execute }
                val bytes = try { Base64.decode(s, Base64.DEFAULT) } catch (e: Exception) { return@execute }
                if (f.exists() && f.readBytes().contentEquals(bytes) && mem.get(id) != null) return@execute
                val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
                f.writeBytes(bytes); mem.put(id, b); memAt[id] = System.currentTimeMillis(); synchronized(none) { none.remove(id) }
                changed(id, b)
            }
        }
    }
    /** Update every avatar view showing [id] (views carry the id as their tag). */
    private fun changed(id: String, b: Bitmap?) = main.post {
        for (r in screens.toList()) {
            val a = r.get() ?: continue
            if (a.isFinishing) continue
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView && v.tag == id && b != null) Ui.showPhoto(v, b)
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(a.window.decorView)
        }
    }
    /** A user's photo shown from memory for over 30 min: check Firestore quietly and update the views if it changed. */
    private fun revalidate(app: Context, id: String) {
        memAt[id] = System.currentTimeMillis()
        try {
            doc(id).get().addOnSuccessListener { d ->
                val s = d.getString("img") ?: return@addOnSuccessListener
                io.execute {
                    val bytes = try { Base64.decode(s, Base64.DEFAULT) } catch (e: Exception) { return@execute }
                    val f = file(app, id)
                    if (f.exists() && f.readBytes().contentEquals(bytes)) { f.setLastModified(System.currentTimeMillis()); return@execute }
                    val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
                    f.writeBytes(bytes); mem.put(id, b); changed(id, b)
                }
            }
        } catch (_: Exception) {}
    }

    /** Cached photo now (memory only), or null. */
    fun cached(uid: String?): Bitmap? = uid?.let { mem.get(it) }

    /** Photo of a user (callback on the main thread; at once when cached). Null = no photo, show initials. */
    fun get(ctx: Context, uid: String?, cb: (Bitmap?) -> Unit) {
        if (uid.isNullOrEmpty()) { cb(null); return }
        mem.get(uid)?.let {
            cb(it)
            if (uid != Chat.uid() && !uid.startsWith("g:") && System.currentTimeMillis() - (memAt[uid] ?: 0) > 30 * 60_000L) revalidate(ctx.applicationContext, uid)
            return
        }
        if (uid == Chat.uid()) mine(ctx)?.let { mem.put(uid, it); cb(it); return }
        if (System.currentTimeMillis() - (none[uid] ?: 0) < TTL) { cb(null); return }
        val app = ctx.applicationContext
        synchronized(waiting) {
            waiting[uid]?.let { it += cb; return }
            waiting[uid] = mutableListOf(cb)
        }
        io.execute {
            val f = file(app, uid)
            val disk = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
            if (disk != null && System.currentTimeMillis() - f.lastModified() < TTL) { done(uid, disk); return@execute }
            try {
                doc(uid).get()
                    .addOnSuccessListener { d ->
                        val s = d.getString("img")
                        if (s == null) { f.delete(); done(uid, null); return@addOnSuccessListener }
                        io.execute {
                            val bytes = try { Base64.decode(s, Base64.DEFAULT) } catch (e: Exception) { null }
                            val b = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                            if (b != null && bytes != null) f.writeBytes(bytes)
                            done(uid, b)
                        }
                    }
                    .addOnFailureListener { done(uid, disk) }
            } catch (e: Exception) { done(uid, disk) }
        }
    }

    private fun done(uid: String, b: Bitmap?) {
        if (b != null) { mem.put(uid, b); memAt[uid] = System.currentTimeMillis() } else synchronized(none) { none[uid] = System.currentTimeMillis() }
        val cbs = synchronized(waiting) { waiting.remove(uid) } ?: return
        main.post { cbs.forEach { it(b) } }
    }

    /** Set my photo from a picked image (content uri): crop to a square, shrink, upload. */
    fun setMine(ctx: Context, uri: Uri, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val src = try {
                if (android.os.Build.VERSION.SDK_INT >= 28)
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(app.contentResolver, uri)) { dec, info, _ ->
                        val s = minOf(info.size.width, info.size.height); val k = maxOf(1, s / (SIZE * 2))
                        dec.setTargetSize(info.size.width / k, info.size.height / k); dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                else app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 }) }
            } catch (e: Exception) { null }
            if (src == null) { main.post { done("Couldn't open that picture") }; return@execute }
            upload(app, src, done)
        }
    }

    /** Group photo from a picked image. */
    fun setGroup(ctx: Context, code: String, uri: Uri, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val src = decode(app, uri) ?: run { main.post { done("Couldn't open that picture") }; return@execute }
            val (out, bytes) = square(src)
            val id = "g:$code"
            mem.put(id, out); file(app, id).writeBytes(bytes); synchronized(none) { none.remove(id) }; changed(id, out)
            main.post {
                doc(id).set(mapOf("img" to Base64.encodeToString(bytes, Base64.NO_WRAP), "ts" to System.currentTimeMillis()))
                    .addOnSuccessListener { done(null) }.addOnFailureListener { done("Upload failed: ${it.message}") }
            }
        }
    }
    private fun decode(app: Context, uri: Uri): Bitmap? = try {
        if (android.os.Build.VERSION.SDK_INT >= 28)
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(app.contentResolver, uri)) { dec, info, _ ->
                val s = minOf(info.size.width, info.size.height); val k = maxOf(1, s / (SIZE * 2))
                dec.setTargetSize(info.size.width / k, info.size.height / k); dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        else app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 }) }
    } catch (e: Exception) { null }
    private fun square(src: Bitmap): Pair<Bitmap, ByteArray> {
        val s = minOf(src.width, src.height)
        val out = Bitmap.createScaledBitmap(Bitmap.createBitmap(src, (src.width - s) / 2, (src.height - s) / 2, s, s), SIZE, SIZE, true)
        return out to java.io.ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
    }

    /** First Google sign-in: use the Google profile picture unless I already chose one. */
    fun fromUrlIfNone(ctx: Context, url: String?) {
        if (url.isNullOrEmpty() || hasMine(ctx)) return
        val app = ctx.applicationContext
        io.execute {
            val b = try { URL(url.replace(Regex("=s\\d+-c$"), "=s${SIZE * 2}-c")).openStream().use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
            if (b != null) upload(app, b) { }
        }
    }

    private fun upload(app: Context, src: Bitmap, done: (String?) -> Unit) {
        val s = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - s) / 2, (src.height - s) / 2, s, s)
        val out = Bitmap.createScaledBitmap(sq, SIZE, SIZE, true)
        val bytes = java.io.ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        mineFile(app).writeBytes(bytes)
        val uid = Chat.uid()
        if (uid != null) { mem.put(uid, out); file(app, uid).writeBytes(bytes) }
        main.post {
            if (uid == null) { done(null); return@post }
            FirebaseFirestore.getInstance().collection("avatars").document(uid)
                .set(mapOf("img" to Base64.encodeToString(bytes, Base64.NO_WRAP), "ts" to System.currentTimeMillis()))
                .addOnSuccessListener { done(null) }
                .addOnFailureListener { done("Saved on this phone; upload failed: ${it.message}") }
        }
    }

    /** Uploads my saved photo again (e.g. after switching to another account). */
    fun syncMine(ctx: Context) {
        val f = mineFile(ctx); val uid = Chat.uid() ?: return
        if (!f.exists()) return
        FirebaseFirestore.getInstance().collection("avatars").document(uid)
            .set(mapOf("img" to Base64.encodeToString(f.readBytes(), Base64.NO_WRAP), "ts" to System.currentTimeMillis()))
    }

    /** Round bitmap of [b] with a white ring, for map markers. */
    fun round(b: Bitmap, n: Int, ring: Int = Color.WHITE, ringW: Float = 4f): Bitmap {
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val sh = BitmapShader(Bitmap.createScaledBitmap(b, n, n, true), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        c.drawCircle(n / 2f, n / 2f, n / 2f - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = sh })
        c.drawCircle(n / 2f, n / 2f, n / 2f - ringW / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring; style = Paint.Style.STROKE; strokeWidth = ringW })
        return out
    }
}
