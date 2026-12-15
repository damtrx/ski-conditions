package app.snowslopedev

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Friends: your groups (list), one group's chat, and joining by code or invite link. */
class ChatActivity : Activity() {
    private lateinit var root: FrameLayout
    private var regs: List<ListenerRegistration> = emptyList()
    private val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dayFmt = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    /** Code from an invite link (https://snowslope-dev.web.app/j/CODE or snowslope://join/CODE). */
    private var linkCode: String? = null
    /** Group whose chat is open, null = group list. */
    private var openCode: String? = null
    private var members: List<String> = emptyList()
    private var receipts: Map<String, Chat.Receipt> = emptyMap()
    private var lastMsgs: List<Chat.Msg> = emptyList()
    private var drawMsgs: (() -> Unit)? = null
    private var dmReg: ListenerRegistration? = null

    companion object {
        const val LINK = "https://snowslope-dev.web.app/j/"
        private const val PICK_PHOTO = 41
        private const val CHAT_GALLERY = 42
        private const val CHAT_CAMERA = 43
        @Volatile var visible = false
        fun codeFrom(i: Intent?): String? {
            val u = i?.data ?: return null
            val c = u.getQueryParameter("c") ?: u.lastPathSegment?.takeIf { it != "j" } ?: return null
            return c.uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length in 4..10 }
        }
    }

    private fun px(v: Int) = Ui.dp(this, v)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun lp(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(bottom) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.applyTheme(this)
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(this)
        root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        setContentView(root)
        linkCode = codeFrom(intent)
        openCode = intent.getStringExtra("group")?.takeIf { it in Chat.codes(this) }
        if (intent.getBooleanExtra("find", false)) root.post { newMessage() }   // "Find friends" from the map's Friends sheet
        Chat.signIn(this) { uid ->
            if (uid == null) toast("Couldn't sign in. Check your internet.")
            Chat.restoreGroups(this) { render(); handleLink() }
            if (uid != null) { Chat.publishMe(this); dmReg = Chat.listenDms(this) { if (openCode == null) render() } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("group")?.takeIf { it in Chat.codes(this) }?.let { openCode = it; render() }
        if (intent.getBooleanExtra("find", false)) newMessage()
        codeFrom(intent)?.let { linkCode = it; render(); handleLink() }
    }

    @Deprecated("Back from a chat goes to the group list")
    override fun onBackPressed() {
        if (openCode != null && linkCode == null) { openCode = null; render() } else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** Opened from an invite link: join right away when we know your name, else ask for it first. */
    private fun handleLink() {
        val c = linkCode ?: return
        if (c in Chat.codes(this)) { linkCode = null; openCode = c; render(); return }
        if (Chat.hasName(this)) joinLink(c) else render()
    }

    private fun joinLink(c: String) = Chat.join(this, c) { err ->
        linkCode = null
        if (err != null) toast(err) else { toast("Joined ${Chat.cachedName(this, c)}"); openCode = c; render() }
    }

    override fun onResume() { super.onResume(); Avatars.attach(this); Avatars.watchGroups(this, Chat.codes(this)); visible = true; openCode?.let { Chat.markSeen(this, it) }; drawMsgs?.invoke(); Chat.showShareTips(this) }
    override fun onPause() { stopPlay(); visible = false; openCode?.let { Chat.markSeen(this, it) }; super.onPause() }
    override fun onDestroy() { regs.forEach { it.remove() }; dmReg?.remove(); super.onDestroy() }

    private fun render() {
        regs.forEach { it.remove() }; regs = emptyList(); drawMsgs = null
        root.removeAllViews()
        val c = openCode?.takeIf { it in Chat.codes(this) }
        if (visible) root.post { if (!isFinishing) Chat.showShareTips(this) }
        when {
            linkCode != null || Chat.codes(this).isEmpty() -> renderJoin()
            c != null -> renderChat(c)
            else -> renderGroups()
        }
    }

    // ---------------------------------------------------------------- top bar
    private fun topBar(title: String, sub: String?, back: Boolean, vararg actions: View) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Ui.SURFACE)
        setPadding(px(if (back) 4 else 20), px(10), px(8), px(10))
        Ui.insets(this, top = true, bottom = false)
        if (back) addView(Ui.iconButton(this@ChatActivity, R.drawable.ic_back) { if (linkCode != null) finish() else { openCode = null; render() } })
        addView(LinearLayout(this@ChatActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(if (back) 4 else 0), 0, 0, 0)
            addView(Ui.text(this@ChatActivity, if (back) 18f else 24f, Ui.ON, 600).apply { text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (sub != null) addView(Ui.text(this@ChatActivity, 12f, Ui.MUTED).apply { text = sub; setPadding(0, px(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for (a in actions) addView(a)
    }
    private fun iconBtn(t: String, f: (View) -> Unit) = Ui.text(this, 20f, Ui.ON).apply {
        text = t; gravity = Gravity.CENTER; background = Ui.pressable(this@ChatActivity, Color.TRANSPARENT, 24)
        layoutParams = LinearLayout.LayoutParams(px(48), px(48)); isClickable = true; setOnClickListener { f(it) }
    }

    // ---------------------------------------------------------------- join / first run
    private fun renderJoin() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(16), px(20), px(24)) }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar(if (linkCode != null) "You're invited" else "Friends", null, Chat.codes(this@ChatActivity).isNotEmpty() || linkCode != null))
            addView(ScrollView(this@ChatActivity).apply { addView(col); clipToPadding = false; Ui.insets(this, false, true) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        root.addView(page)
        val name = Ui.field(this, "Your name", if (Chat.hasName(this)) Chat.myName(this) else "")
        fun saveName(): Boolean { val n = name.text.toString().trim(); if (n.isEmpty()) { toast("Enter your name"); return false }; Chat.setName(this, n); return true }
        col.addView(Ui.text(this, 15f, Ui.MUTED).apply {
            text = if (linkCode != null) "Enter your name to join group $linkCode. Friends see it next to your messages and on the map."
                   else "Ski with friends: a group chat, everyone on the map, and messages on your watch."
            setLineSpacing(0f, 1.25f)
        }, lp(20))
        accountRow()?.let { col.addView(it, lp(16)) }
        col.addView(Ui.label(this, "Your name"), lp(8)); col.addView(name, lp(20))
        val lc = linkCode
        if (lc != null) {
            col.addView(Ui.button(this, "Join group $lc") { if (saveName()) joinLink(lc) }, lp(10))
            col.addView(Ui.button(this, "Not now", 1) { linkCode = null; render() }, lp())
            return
        }
        val group = Ui.field(this, "e.g. Bansko crew")
        val codeF = Ui.field(this, "6-letter code").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        col.addView(Ui.label(this, "New group"), lp(8)); col.addView(group, lp(10))
        col.addView(Ui.button(this, "Create group") {
            if (!saveName()) return@button
            Chat.create(this, group.text.toString().ifBlank { "Ski group" }) { c, err -> if (c == null) toast("Couldn't create: $err") else { openCode = c; render(); share(c) } }
        }, lp(24))
        col.addView(Ui.label(this, "Join with a code"), lp(8)); col.addView(codeF, lp(10))
        col.addView(Ui.button(this, "Join", 1) {
            if (!saveName()) return@button
            Chat.join(this, codeF.text.toString()) { err -> if (err != null) toast(err) else { openCode = Chat.code(this); render() } }
        }, lp())
    }

    /** Me: photo (tap to change) and name. */
    private fun profileRow(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; background = Ui.pressable(this@ChatActivity, Ui.SURFACE_HI, 20); setPadding(px(12), px(12), px(16), px(12))
        isClickable = true
        setOnClickListener { v ->
            Ui.menu(this@ChatActivity, "You", listOf("Change name" to { renameDialog() },
                (if (Avatars.hasMine(this@ChatActivity)) "Change photo" else "Add photo") to { pickPhoto() }))
        }
        val av = Ui.avatar(this@ChatActivity, Chat.myName(this@ChatActivity), 52, Chat.uid())
        if (Chat.uid() == null) Avatars.mine(this@ChatActivity)?.let { Ui.showPhoto(av, it) }
        addView(FrameLayout(this@ChatActivity).apply {
            addView(av, FrameLayout.LayoutParams(px(52), px(52)))
            addView(Ui.icon(this@ChatActivity, R.drawable.ic_cam, Ui.ON).apply {
                background = Ui.shape(this@ChatActivity, Ui.PRIMARY_C, 12); scaleX = 0.7f; scaleY = 0.7f
            }, FrameLayout.LayoutParams(px(24), px(24), Gravity.END or Gravity.BOTTOM))
        }, LinearLayout.LayoutParams(px(56), px(56)).apply { marginEnd = px(12) })
        addView(LinearLayout(this@ChatActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(this@ChatActivity, 16f, Ui.ON, 600).apply { text = Chat.myName(this@ChatActivity) })
            addView(Ui.text(this@ChatActivity, 12f, Ui.MUTED).apply {
                text = "Tap to change your name or photo"; setPadding(0, px(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    /** Preview card under a message with a link: picture, title, site; tap = open in the browser. */
    private fun linkCard(url: String, mine: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        background = Ui.shape(this@ChatActivity, if (mine) Color.argb(40, 0, 0, 0) else Ui.SURFACE_TOP, 12)
        setPadding(px(8), px(8), px(8), px(8))
        layoutParams = LinearLayout.LayoutParams(px(240), WRAP_CONTENT).apply { topMargin = px(6) }
        isClickable = true; setOnClickListener {
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) { toast("No browser found") } }
        val card = this
        LinkPreview.get(url) { p ->
            if (p == null) return@get
            p.image?.let { b -> card.addView(android.widget.ImageView(this@ChatActivity).apply {
                setImageBitmap(b); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(8).toFloat()) } }
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(120)).apply { bottomMargin = px(6) }) }
            card.addView(Ui.text(this@ChatActivity, 14f, if (mine) Ui.ON_PRIMARY_C else Ui.ON, 600).apply { text = p.title; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (p.desc.isNotBlank()) card.addView(Ui.text(this@ChatActivity, 12f, if (mine) Ui.ON_PRIMARY_C else Ui.MUTED).apply { text = p.desc; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            card.addView(Ui.text(this@ChatActivity, 11f, if (mine) Ui.ON_PRIMARY_C else Ui.MUTED).apply { text = "🔗 " + p.site; setPadding(0, px(3), 0, 0) })
            card.visibility = View.VISIBLE
        }
    }

    // ---- pictures in chat ----
    private var photoTo: String? = null
    private var cameraUri: android.net.Uri? = null
    private fun openCamera(code: String) { photoTo = code; startActivityForResult(Intent(this, CameraActivity::class.java), CHAT_GALLERY) }

    // ---- sending queue (several photos / videos) + upload progress bar ----
    private val sendQueue = ArrayDeque<android.net.Uri>()
    private var sendingNow = false; private var sendTotal = 0; private var sendDone = 0
    private val upText by lazy { Ui.text(this, 13f, Ui.ON) }
    private val upProg by lazy { com.google.android.material.progressindicator.LinearProgressIndicator(this).apply { max = 100; trackCornerRadius = px(2) } }
    private val upBar by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(8), px(16), px(4)); setBackgroundColor(Ui.SURFACE)
        visibility = View.GONE; addView(upText); addView(upProg, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(4) }) } }
    private fun enqueue(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        sendQueue.addAll(uris); sendTotal += uris.size
        if (!sendingNow) sendNext()
    }
    private fun showUp(what: String, pct: Int) {
        upBar.visibility = View.VISIBLE
        upText.text = (if (sendTotal > 1) "Sending ${sendDone + 1} of $sendTotal · " else "Sending ") + what + (if (pct >= 0) "  $pct%" else "…")
        upProg.isIndeterminate = pct < 0; if (pct >= 0) upProg.setProgressCompat(pct, true)
    }
    private fun sendNext() {
        val u = sendQueue.removeFirstOrNull()
        if (u == null) { sendingNow = false; sendTotal = 0; sendDone = 0; upBar.visibility = View.GONE; return }
        sendingNow = true
        val done: (String?) -> Unit = { err -> runOnUiThread { if (err != null) mediaError(err); sendDone++; sendNext() } }
        val mime = contentResolver.getType(u) ?: if (u.toString().endsWith(".mp4")) "video/mp4" else "image/jpeg"
        when {
            mime.startsWith("video/") -> sendVideo(u, mime, done)
            mime == "image/gif" -> sendGif(u, done)
            else -> sendPicture(u, done)
        }
    }
    private fun sizeOf(uri: android.net.Uri): Long = try {
        if (uri.scheme == "file") java.io.File(uri.path ?: "").length()
        else contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
    } catch (e: Exception) { -1L }
    private fun sendGif(uri: android.net.Uri, done: (String?) -> Unit) {
        val code = photoTo ?: return done(null)
        val size = sizeOf(uri)
        if (size > 15_000_000) return done("GIF too big (max 15 MB)")
        showUp("GIF", -1)
        Chat.sendMedia(this, code, "gif", { contentResolver.openInputStream(uri) }, size, "image/gif", null, { p -> runOnUiThread { showUp("GIF", p) } }, done)
    }
    private fun sendVideo(uri: android.net.Uri, mime: String, done: (String?) -> Unit) {
        val code = photoTo ?: return done(null)
        val size = sizeOf(uri)
        if (size > 50_000_000) return done("Video too big (max 50 MB). Try a shorter clip.")
        showUp("video", -1)
        Thread {
            val thumb = try {
                val r = android.media.MediaMetadataRetriever(); r.setDataSource(this, uri)
                val f = r.getFrameAtTime(0); r.release()
                f?.let { b -> val sc = minOf(1f, 480f / maxOf(b.width, b.height))
                    val t = android.graphics.Bitmap.createScaledBitmap(b, (b.width * sc).toInt().coerceAtLeast(1), (b.height * sc).toInt().coerceAtLeast(1), true)
                    val out = java.io.ByteArrayOutputStream(); t.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, out)
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP) }
            } catch (e: Exception) { null }
            runOnUiThread { Chat.sendMedia(this, code, "video", { contentResolver.openInputStream(uri) }, size, mime.ifBlank { "video/mp4" }, thumb,
                { p -> runOnUiThread { showUp("video", p) } }, done) }
        }.start()
    }
    private fun mediaError(err: String) { android.util.Log.w("ChatMedia", err); toast("Not sent: $err") }

    // ---- voice messages ----
    private var recorder: android.media.MediaRecorder? = null
    private var recFile: java.io.File? = null
    private var recStart = 0L
    private val recAmps = ArrayList<Int>()
    // recording bar shown in place of the message box: ● 0:05 ……… ‹ Slide to cancel (moves with your finger)
    private val recDot by lazy { View(this).apply { background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Ui.DANGER) } } }
    private val recTime by lazy { Ui.text(this, 16f, Ui.ON, 600).apply { text = "0:00"; minWidth = px(48) } }
    private val recCancel by lazy { Ui.text(this, 14f, Ui.MUTED).apply { text = "‹  Slide to cancel" } }
    private val recBar by lazy { LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(px(16), 0, px(12), 0)
        background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 24); minimumHeight = px(48)
        addView(recDot, LinearLayout.LayoutParams(px(10), px(10)).apply { marginEnd = px(10) })
        addView(recTime)
        addView(View(this@ChatActivity), LinearLayout.LayoutParams(0, 1, 1f))
        addView(recCancel)
    } }
    private val recTick = object : Runnable { override fun run() {
        val r = recorder ?: return
        try { recAmps += r.maxAmplitude } catch (e: Exception) {}
        val sec = (System.currentTimeMillis() - recStart) / 1000
        recTime.text = "%d:%02d".format(sec / 60, sec % 60)
        recDot.alpha = if ((System.currentTimeMillis() - recStart) / 500 % 2 == 0L) 1f else 0.25f   // gentle blink
        recBar.postDelayed(this, 100)
    } }
    /** 40 bars, 0-9, from the loudness while recording. */
    private fun waveString(): String {
        if (recAmps.isEmpty()) return ""
        val n = 40; val mx = (recAmps.maxOrNull() ?: 1).coerceAtLeast(1)
        return (0 until n).joinToString("") { i -> val a = recAmps.subList(i * recAmps.size / n, maxOf(i * recAmps.size / n + 1, (i + 1) * recAmps.size / n)).maxOrNull() ?: 0
            (Math.sqrt(a.toDouble() / mx) * 9).toInt().coerceIn(0, 9).toString() }
    }
    private var recInput: android.widget.EditText? = null
    private fun startVoice(input: android.widget.EditText) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 9); return }
        if (recorder != null) return
        val f = java.io.File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        try {
            recorder = (if (android.os.Build.VERSION.SDK_INT >= 31) android.media.MediaRecorder(this) else @Suppress("DEPRECATION") android.media.MediaRecorder()).apply {
                setAudioSource(android.media.MediaRecorder.AudioSource.MIC); setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC); setAudioEncodingBitRate(48_000); setAudioSamplingRate(44_100); setAudioChannels(1)
                setMaxDuration(5 * 60_000); setOutputFile(f.path); prepare(); start()
            }
            recFile = f; recStart = System.currentTimeMillis(); recInput = input; recAmps.clear()
            input.visibility = View.GONE; recBar.visibility = View.VISIBLE; recCancel.translationX = 0f; recTick.run()
            input.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)   // no permission needed
        } catch (e: Exception) { recorder?.release(); recorder = null; toast("Can't record: ${e.message}") }
    }
    private fun stopVoice(input: android.widget.EditText, code: String, cancel: Boolean) {
        val r = recorder ?: return
        recorder = null; recInput = null; recBar.visibility = View.GONE; input.visibility = View.VISIBLE
        val wave = waveString()
        val ms = System.currentTimeMillis() - recStart
        try { r.stop() } catch (e: Exception) {}
        r.release()
        val f = recFile ?: return
        if (cancel || ms < 1000) { f.delete(); toast(if (cancel) "Voice message cancelled" else "Hold the mic to record"); return }
        showUp("voice message", -1)
        Chat.sendMedia(this, code, "audio", { f.inputStream() }, f.length(), "audio/mp4", null, { p -> runOnUiThread { showUp("voice message", p) } },
            { err -> runOnUiThread { if (err != null) mediaError(err); f.delete(); if (!sendingNow) upBar.visibility = View.GONE } }, mapOf("dur" to (ms / 1000).toInt(), "wave" to wave))
    }
    // playback: one at a time
    private var player: android.media.MediaPlayer? = null
    private var playingUrl: String? = null
    private var playBtn: android.widget.ImageView? = null
    private var playBar: WaveView? = null
    private var playTime: TextView? = null
    private val playTick = object : Runnable { override fun run() {
        val p = player ?: return
        try { if (p.duration > 0) { playBar?.progress = p.currentPosition.toFloat() / p.duration
            val s = p.currentPosition / 1000; playTime?.text = "%d:%02d".format(s / 60, s % 60) } } catch (e: Exception) {}
        playBar?.postDelayed(this, 100)
    } }
    private fun stopPlay() {
        player?.release(); player = null; playingUrl = null
        playBtn?.setImageResource(R.drawable.ic_play); playBar?.progress = 0f
        (playTime?.tag as? String)?.let { playTime?.text = it }
        playBtn = null; playBar = null; playTime = null
    }
    /** Voice message waveform: bars from the recording's loudness, the played part in full colour. */
    class WaveView(c: android.content.Context, val wave: String, val col: Int) : View(c) {
        var progress = 0f; set(v) { field = v; invalidate() }
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeCap = android.graphics.Paint.Cap.ROUND }
        override fun onDraw(cv: android.graphics.Canvas) {
            val bars = wave.ifEmpty { "3455676543456787654345676543234567654321" }
            val n = bars.length; val w = width.toFloat() / n; p.strokeWidth = w * 0.55f
            for (i in 0 until n) {
                val h = (0.18f + 0.82f * (bars[i] - '0') / 9f) * height
                p.color = if ((i + 0.5f) / n <= progress) col else Color.argb(90, Color.red(col), Color.green(col), Color.blue(col))
                val x = i * w + w / 2; cv.drawLine(x, (height - h) / 2, x, (height + h) / 2, p)
            }
        }
    }
    private fun voiceView(m: Chat.Msg, mine: Boolean): View {
        val fg = if (mine) Ui.ON_PRIMARY_C else Ui.ON
        val accent = if (mine) Ui.ON_PRIMARY_C else Ui.PRIMARY
        val bar = WaveView(this, m.wave, accent)
        val len = "%d:%02d".format(m.dur / 60, m.dur % 60)
        val time = Ui.text(this, 12f, fg).apply { text = len; tag = len }
        // round play button, filled
        val btn = Ui.icon(this, R.drawable.ic_play, if (mine) Ui.PRIMARY_C else Color.WHITE).apply {
            setPadding(px(9), px(9), px(9), px(9))
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(accent) } }
        btn.setOnClickListener {
            val url = m.media ?: run { toast("Still uploading"); return@setOnClickListener }
            if (playingUrl == url) { player?.let { if (it.isPlaying) { it.pause(); btn.setImageResource(R.drawable.ic_play) } else { it.start(); btn.setImageResource(R.drawable.ic_pause) } }; return@setOnClickListener }
            stopPlay()
            playingUrl = url; playBtn = btn; playBar = bar; playTime = time; btn.setImageResource(R.drawable.ic_pause)
            player = android.media.MediaPlayer().apply {
                setAudioAttributes(android.media.AudioAttributes.Builder().setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).setUsage(android.media.AudioAttributes.USAGE_MEDIA).build())
                setDataSource(url); setOnPreparedListener { it.start(); playTick.run() }
                setOnCompletionListener { stopPlay() }; setOnErrorListener { _, _, _ -> toast("Can't play this voice message"); stopPlay(); true }
                prepareAsync()
            }
        }
        // tap the waveform to jump
        var touchX = 0f
        bar.setOnTouchListener { _, e -> if (e.action == android.view.MotionEvent.ACTION_DOWN) touchX = e.x; false }
        bar.setOnClickListener { v -> player?.takeIf { playingUrl == m.media && it.duration > 0 }?.let { it.seekTo((it.duration * (touchX / v.width)).toInt()) } }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(4), 0, px(2))
            addView(btn, LinearLayout.LayoutParams(px(40), px(40)))
            addView(bar, LinearLayout.LayoutParams(0, px(30), 1f).apply { setMargins(px(10), 0, px(10), 0) })
            addView(time)
        }
    }

    // ---- GIFs and videos in the bubbles ----
    private val mediaCache = android.util.LruCache<String, ByteArray>(8)
    private fun mediaBytes(m: Chat.Msg): ByteArray? {
        m.gif?.let { return try { android.util.Base64.decode(it, android.util.Base64.DEFAULT) } catch (e: Exception) { null } }
        val url = m.media ?: return null
        val f = java.io.File(java.io.File(cacheDir, "media").apply { mkdirs() }, url.hashCode().toString() + ".gif")
        if (f.length() > 0) return f.readBytes()
        return try { java.net.URL(url).openStream().use { it.readBytes() }.also { f.writeBytes(it) } } catch (e: Exception) { null }
    }
    private fun showGif(iv: android.widget.ImageView, b: ByteArray) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(b)))
                iv.setImageDrawable(d); (d as? android.graphics.drawable.AnimatedImageDrawable)?.start()
            } else iv.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size))
        } catch (e: Exception) {}
    }
    private fun rounded(v: View) { v.clipToOutline = true
        v.outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(x: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, x.width, x.height, px(12).toFloat()) } } }
    private fun gifView(m: Chat.Msg): View {
        val key = m.media ?: m.id
        val iv = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Ui.SURFACE); rounded(this) }
        val cached = mediaCache.get(key)
        if (cached != null) showGif(iv, cached) else Thread { mediaBytes(m)?.let { b -> mediaCache.put(key, b); runOnUiThread { showGif(iv, b) } } }.start()
        iv.setOnClickListener { mediaCache.get(key)?.let { showFullGif(it) } }
        return iv
    }
    private fun showFullGif(b: ByteArray) {
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(android.widget.ImageView(this@ChatActivity).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; showGif(this, b); setOnClickListener { d.dismiss() } })
            addView(saveBtn { saveGif(b) },
                FrameLayout.LayoutParams(px(52), px(52), Gravity.BOTTOM or Gravity.END).apply { setMargins(px(16), px(16), px(16), px(48)) })
        })
        d.show()
    }
    /** Round download-arrow button (save to the phone). */
    private fun saveBtn(f: () -> Unit) = Ui.icon(this, R.drawable.ic_download, Color.WHITE).apply {
        setPadding(px(14), px(14), px(14), px(14)); background = Ui.pressable(this@ChatActivity, 0x66000000, 26)
        isClickable = true; contentDescription = "Save"; setOnClickListener { f() } }
    private fun saveGif(b: ByteArray) {
        try {
            val v = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "SnowSlope_${System.currentTimeMillis()}.gif")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/gif")
                if (android.os.Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SnowSlope")
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: throw Exception("no gallery")
            contentResolver.openOutputStream(uri)?.use { it.write(b) }
            toast("Saved to Pictures/SnowSlope")
        } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
    }
    private fun videoView(m: Chat.Msg): View = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK); rounded(this)
        m.img?.let { b64 -> try { val b = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            addView(android.widget.ImageView(this@ChatActivity).apply { setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP })
        } catch (e: Exception) {} }
        addView(TextView(this@ChatActivity).apply { text = "▶"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = Ui.shape(this@ChatActivity, 0x88000000.toInt(), 32) }, FrameLayout.LayoutParams(px(64), px(64), Gravity.CENTER))
        setOnClickListener { m.media?.let { playVideo(it) } ?: toast("Video still uploading") }
    }
    /** Full-screen player inside the app (ExoPlayer streams the video; loops; tap for controls). */
    private fun playVideo(url: String) {
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(this).build().apply {
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url)); repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
            playWhenReady = true; prepare()
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) { toast("Can't play this video: ${e.errorCodeName}") }
            })
        }
        val pv = androidx.media3.ui.PlayerView(this).apply { this.player = player; setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_ALWAYS); setBackgroundColor(Color.BLACK) }
        d.setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(pv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(saveBtn { saveVideo(url) },
                FrameLayout.LayoutParams(px(52), px(52), Gravity.TOP or Gravity.END).apply { setMargins(px(16), px(48), px(16), px(16)) })
            addView(Ui.iconButton(this@ChatActivity, R.drawable.ic_close, Color.WHITE) { d.dismiss() },
                FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP or Gravity.START).apply { setMargins(px(12), px(48), 0, 0) })
        })
        d.setOnDismissListener { player.release() }
        d.show()
    }
    private fun saveVideo(url: String) {
        try {
            val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
            dm.enqueue(android.app.DownloadManager.Request(android.net.Uri.parse(url)).setTitle("SnowSlope video")
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_MOVIES, "SnowSlope/SnowSlope_${System.currentTimeMillis()}.mp4"))
            toast("Saving to Movies/SnowSlope…")
        } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
    }
    /** Shrink to max 1280 px, JPEG, under ~700 KB, upright (EXIF), then send. */
    private fun sendPicture(uri: android.net.Uri, done: (String?) -> Unit) {
        val code = photoTo ?: return done(null)
        showUp("photo", -1)
        Thread {
            val b64 = try {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
                var sample = 1; while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1280) sample *= 2
                var bmp = contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }
                    ?: throw Exception("Can't read the picture")
                val rot = try { contentResolver.openInputStream(uri)?.use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees } ?: 0 } catch (e: Exception) { 0 }
                val scale = minOf(1f, 1280f / maxOf(bmp.width, bmp.height))
                val mtx = android.graphics.Matrix().apply { postScale(scale, scale); postRotate(rot.toFloat()) }
                bmp = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mtx, true)
                var q = 80; var bytes: ByteArray
                do { val out = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, out); bytes = out.toByteArray(); q -= 10 } while (bytes.size > 700_000 && q >= 30)
                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            } catch (e: Exception) { done("Couldn't read the picture: ${e.message}"); null }
            if (b64 != null) runOnUiThread { Chat.sendPhoto(this, code, b64, "") { err -> done(err) } }
        }.start()
    }
    private val photoCache = android.util.LruCache<Int, android.graphics.Bitmap>(24)
    private fun photoView(b64: String): View? {
        val key = b64.hashCode()
        val bmp = photoCache.get(key) ?: try {
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { photoCache.put(key, it) }
        } catch (e: Exception) { null } ?: return null
        return android.widget.ImageView(this).apply {
            setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(12).toFloat()) } }
            setOnClickListener { showFullPhoto(bmp) }
        }
    }
    private fun showFullPhoto(bmp: android.graphics.Bitmap) {
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(android.widget.ImageView(this@ChatActivity).apply { setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; setOnClickListener { d.dismiss() } })
            // save to the phone's gallery (Pictures/SnowSlope)
            addView(saveBtn { savePhoto(bmp) },
                FrameLayout.LayoutParams(px(52), px(52), Gravity.BOTTOM or Gravity.END).apply { setMargins(px(16), px(16), px(16), px(48)) })
        })
        d.show()
    }

    private fun savePhoto(bmp: android.graphics.Bitmap) {
        try {
            val v = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "SnowSlope_${System.currentTimeMillis()}.jpg")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (android.os.Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SnowSlope")
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: throw Exception("no gallery")
            contentResolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
            toast("Saved to Pictures/SnowSlope")
        } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
    }

    /** Photo picker target: null = my photo, else a group code. */
    private var photoFor: String? = null
    private fun renameDialog() {
        val f = Ui.field(this, "Your name", if (Chat.hasName(this)) Chat.myName(this) else "").apply { filters = arrayOf(android.text.InputFilter.LengthFilter(30)) }
        Ui.ask(this, "Your name", "Friends see it on the map, next to your messages, and when they search for you.", "Save", content = f) {
            val n = f.text.toString().trim()
            if (n.isEmpty()) { toast("Enter a name"); false } else { Chat.setName(this, n); toast("You're now $n"); render(); true }
        }
    }

    private fun pickPhoto(group: String? = null) {
        photoFor = group
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(Intent.createChooser(i, "Your photo"), PICK_PHOTO) } catch (e: Exception) { toast("No photo picker on this phone") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CHAT_GALLERY) {
            if (resultCode == RESULT_OK) enqueue(@Suppress("DEPRECATION") (data?.getParcelableArrayListExtra<android.net.Uri>("uris") ?: arrayListOf()))
            return
        }
        val uri = data?.data
        if (requestCode != PICK_PHOTO || resultCode != RESULT_OK || uri == null) return
        val g = photoFor
        if (g != null) Avatars.setGroup(this, g, uri) { err -> if (err != null) toast(err) else toast("Group photo updated"); render() }
        else Chat.signIn(this) { _ -> Avatars.setMine(this, uri) { err -> if (err != null) toast(err) else toast("Photo updated"); render() } }
    }

    /** Google account line: sign in to keep your groups on a new phone. */
    private fun accountRow(): View? {
        val email = Chat.googleEmail()
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 20); setPadding(px(16), px(12), px(12), px(12))
            addView(Ui.text(this@ChatActivity, 18f).apply { text = if (email != null) "✓" else "G"; setTextColor(if (email != null) Ui.SNOW else Ui.ON) },
                LinearLayout.LayoutParams(px(28), WRAP_CONTENT))
            addView(LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@ChatActivity, 14f, Ui.ON, 600).apply { text = if (email != null) "Signed in with Google" else "Sign in with Google" })
                addView(Ui.text(this@ChatActivity, 12f, Ui.MUTED).apply { text = email ?: "Keeps your groups if you change phones"; setPadding(0, px(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (email == null) {
                background = Ui.pressable(this@ChatActivity, Ui.SURFACE_HI, 20); isClickable = true
                setOnClickListener { Chat.googleSignIn(this@ChatActivity) { err -> if (err != null) toast(err) else { toast("Signed in"); render() } } }
            }
        }
    }

    // ---------------------------------------------------------------- group list
    private val askedNames = HashSet<String>()
    private fun renderGroups() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(12), px(12), px(12)) }
        val add = Ui.iconButton(this, R.drawable.ic_add) { v ->
            Ui.menu(this, "New", listOf("New message" to { newMessage() }, "New group" to { newGroupDialog() }, "Join with a code" to { joinDialog() }))
        }
        val share = Chat.sharing(this)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar("Chats", Chat.myName(this@ChatActivity) + (Chat.googleEmail()?.let { " · $it" } ?: ""), false, add))
            addView(ScrollView(this@ChatActivity).apply { addView(list); clipToPadding = false; Ui.insets(this, false, true) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })
        list.addView(profileRow(), lp(12))
        // location sharing (all groups shown on the map)
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 20); setPadding(px(16), px(10), px(12), px(10))
            addView(LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.text(this@ChatActivity, 14f, Ui.ON, 600).apply { text = "Share my location" })
                addView(Ui.text(this@ChatActivity, 12f, Ui.MUTED).apply { text = "With the groups you show on the map"; setPadding(0, px(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(Ui.switch(this@ChatActivity, share) { on -> Chat.setSharing(this@ChatActivity, on); BridgeService.sync(this@ChatActivity) })
        }, lp(12))
        if (Chat.googleEmail() == null) accountRow()?.let { list.addView(it, lp(12)) }
        val me = Chat.uid()
        Chat.refreshDmNames(this) { if (openCode == null && !isFinishing) render() }
        for (c in Chat.codes(this)) {
            val name = Ui.text(this, 16f, Ui.ON, 600).apply { text = Chat.cachedName(this@ChatActivity, c); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            val last = Ui.text(this, 13f, Ui.MUTED).apply {
                text = when { Chat.dmNeedsMyOk(this@ChatActivity, c) -> "📩 Message request"; Chat.dmWaiting(this@ChatActivity, c) -> "Request sent · waiting"
                    Chat.dmPeer(this@ChatActivity, c) != null -> "Private chat"; else -> "Code $c" }
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val time = Ui.text(this, 12f, Ui.MUTED)
            val badge = Ui.badge(this)
            val muted = Chat.muted(this, c)
            if (muted) badge.alpha = 0.45f
            val vis = Chat.visible(this, c)
            val eye = Ui.iconButton(this, if (vis) R.drawable.ic_eye else R.drawable.ic_eye_off, if (vis) Ui.PRIMARY else Ui.MUTED) {
                Chat.setVisible(this, c, !Chat.visible(this, c))
                toast(if (Chat.visible(this, c)) "${Chat.cachedName(this, c)} is on the map and watch" else "${Chat.cachedName(this, c)} hidden from the map and watch")
                render()
            }
            val peer = Chat.dmPeer(this, c)
            val av = if (peer != null) Ui.avatar(this, Chat.cachedName(this, c), 48, peer) else Ui.groupAvatar(this, c, 48)
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = Ui.pressable(this@ChatActivity, Ui.SURFACE, 20); setPadding(px(12), px(12), px(4), px(12))
                isClickable = true; setOnClickListener { openCode = c; render() }
                setOnLongClickListener { groupActions(c); true }
                addView(av, LinearLayout.LayoutParams(px(48), px(48)).apply { marginEnd = px(12) })
                addView(LinearLayout(this@ChatActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(LinearLayout(this@ChatActivity).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(time)
                    })
                    addView(LinearLayout(this@ChatActivity).apply {
                        gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(4), 0, 0)
                        addView(last, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(badge)
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (peer == null) addView(eye) else addView(View(this@ChatActivity), LinearLayout.LayoutParams(px(12), 1))
            }, lp(8))
            Chat.groupName(this, c) { n -> name.text = if (muted) "$n 🔕" else n }
            regs = regs + Chat.listenMessages(this, c, 30) { msgs ->
                val m = msgs.lastOrNull()
                if (m != null) {
                    last.text = (if (Chat.dmNeedsMyOk(this, c)) "📩 Message request · " else "") + (if (m.uid == me) "You: " else "${m.name}: ") + m.text
                    time.text = when0(m.ts)
                }
                val unread = msgs.count { it.uid != me && it.ts > Chat.seenTs(this, c) }
                badge.text = if (unread > 99) "99+" else "$unread"; badge.visibility = if (unread > 0) View.VISIBLE else View.GONE
                name.setTextColor(Ui.ON); last.setTextColor(if (unread > 0) Ui.ON else Ui.MUTED)
            }
        }
        list.addView(Ui.text(this, 12f, Ui.MUTED).apply {
            text = "The eye shows a group's friends on the map and watch, and shares your location with them. Messages arrive from every group."
            setLineSpacing(0f, 1.2f); setPadding(px(8), px(8), px(8), 0)
        }, lp())
    }

    private fun when0(ts: Long): String {
        val now = Calendar.getInstance(); val t = Calendar.getInstance().apply { timeInMillis = ts }
        return if (now.get(Calendar.YEAR) == t.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)) clock.format(Date(ts))
               else SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ts))
    }

    private fun confirmRemoveFriend(who: String, name: String) {
        Ui.confirm(this, "Remove $name?", "Your private chat is deleted for both of you. $name won't show on your map or watch (also in shared groups) and can't send you message requests. Undo in ⚙ › Removed friends.", "Remove", danger = true) { Chat.removeFriend(this, who, name) { toast("$name removed"); openCode = null; render() } }
    }

    private fun confirmLeave(code: String) {
        val dm = Chat.dmPeer(this, code) != null
        Ui.confirm(this, (if (dm) "Delete chat with " else "Leave ") + Chat.cachedName(this, code) + "?", if (dm) "It disappears from your list." else "You can join again with the code $code.", if (dm) "Delete" else "Leave", danger = true) { Chat.leave(this, code); openCode = null; render() }
    }

    /** Press and hold a group in the list: members, invite, rename, mute, leave or (moderator) delete. */
    private fun groupActions(code: String) {
        val dm = Chat.dmPeer(this, code) != null
        val title = Chat.cachedName(this, code)
        fun build(d: com.google.firebase.firestore.DocumentSnapshot?) {
            val isMod = d != null && Chat.isMod(d); val isOwner = d != null && Chat.modOf(d) == Chat.uid()
            val closed = d?.getBoolean("closed") == true; val meet = d?.get("meet") != null
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
            lateinit var dlg: android.app.Dialog
            fun action(icon: Int, t: String, sub: String?, tint: Int = Ui.PRIMARY, f: () -> Unit) = box.addView(Ui.row(this, t, sub, Ui.icon(this, icon, tint).apply { setPadding(px(8), px(8), px(8), px(8)) }).apply {
                isClickable = true; setOnClickListener { dlg.dismiss(); f() } })
            if (!dm) {
                action(R.drawable.ic_people, "Members", if (isOwner) "You're the moderator" else if (isMod) "You're a co-moderator" else null) { membersSheet(code) }
                if (!closed || isMod) action(R.drawable.ic_share, "Invite / share", if (closed) "Invite-only: only moderators can add people" else "Link or code") { share(code) }
                if (isMod) {
                    action(R.drawable.ic_add, "Add people", "Search by name; they're added right away") { newMessage(addTo = code) }
                    action(R.drawable.ic_more, "Rename group", null) { renameDialog(code) }
                    action(if (closed) R.drawable.ic_eye else R.drawable.ic_eye_off, if (closed) "Let anyone with the link join" else "Make invite-only",
                        if (closed) null else "The link stops working; only moderators can add people") {
                        Chat.setClosed(code, !closed) { err -> toast(err?.let { "Couldn't change: $it" } ?: if (closed) "Anyone with the link can join" else "Invite-only") }
                    }
                    action(R.drawable.ic_share, "New invite link", "Links shared before stop working") {
                        Chat.resetInvite(code) { t, err -> if (t == null) toast("Couldn't reset: $err") else { toast("New link ready"); shareToken(code, t) } }
                    }
                    action(R.drawable.ic_my_location, "Set meeting point", "Press and hold the map where to meet") {
                        startActivity(Intent(this, MainActivity::class.java).putExtra("pickMeet", code).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    }
                    if (meet) action(R.drawable.ic_remove, "Remove meeting point", null) { Chat.clearMeet(this, code) { err -> toast(err?.let { "Couldn't remove: $it" } ?: "Meeting point removed") } }
                }
            }
            val m = Chat.muteLabel(this, code)
            action(if (m != null) R.drawable.ic_eye_off else R.drawable.ic_eye, if (m != null) "Turn notifications on" else "Mute notifications", m) {
                muteSheet(code)
            }
            val v = Chat.visible(this, code)
            if (!dm) action(R.drawable.ic_my_location, if (v) "Hide from map and watch" else "Show on map and watch", null) { Chat.setVisible(this, code, !v); render() }
            action(R.drawable.ic_back, if (dm) "Delete chat" else "Leave group", null, Ui.DANGER) { confirmLeave(code) }
            if (dm) Chat.dmPeer(this, code)?.let { peer -> action(R.drawable.ic_remove, "Remove friend", "Deletes the chat for both and hides them", Ui.DANGER) { confirmRemoveFriend(peer, title) } }
            if (isOwner && !dm) action(R.drawable.ic_remove, "Delete group for everyone", "Everyone is removed and notified", Ui.DANGER) {
                Ui.confirm(this, "Delete $title for everyone?", "All members are removed and get a notification. This can't be undone.", "Delete", danger = true) { Chat.deleteGroup(this, code) { err -> toast(err?.let { "Couldn't delete: $it" } ?: "$title deleted"); openCode = null; render() } }
            }
            dlg = Ui.sheet(this, title, ScrollView(this).apply { addView(box) }); dlg.show()
        }
        if (dm) build(null)
        else com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("groups").document(code).get()
            .addOnSuccessListener { d -> build(d) }.addOnFailureListener { build(null) }
    }

    private fun renameDialog(code: String) {
        val f = Ui.field(this, "Group name").apply { setText(Chat.cachedName(this@ChatActivity, code)) }
        Ui.ask(this, "Rename group", null, "Save", content = f) {
            val n = f.text.toString().trim()
            if (n.isEmpty()) false else { Chat.rename(this, code, n) { err -> if (err != null) toast("Couldn't rename: $err") else render() }; true }
        }
    }

    /** Who's in the group. The moderator (creator) can add people, share the invite link and remove people. */
    private fun membersSheet(code: String) {
        val me = Chat.uid()
        com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("groups").document(code).get().addOnSuccessListener { d ->
            @Suppress("UNCHECKED_CAST") val members = (d.get("members") as? List<String>) ?: emptyList()
            val owner = Chat.modOf(d); val co = Chat.coMods(d)
            val iMod = Chat.isMod(d); val iOwner = owner != null && owner == me
            Chat.names(code, members) { names -> Chat.positions(code) { pos ->
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
                lateinit var dlg: android.app.Dialog
                fun action(icon: Int, t: String, sub: String, f: () -> Unit) = box.addView(Ui.row(this, t, sub, Ui.icon(this, icon, Ui.PRIMARY).apply { setPadding(px(8), px(8), px(8), px(8)) }).apply {
                    isClickable = true; setOnClickListener { dlg.dismiss(); f() } })
                if (iMod) {
                    action(R.drawable.ic_add, "Add people", "Search by name; they're added right away") { newMessage(addTo = code) }
                    action(R.drawable.ic_share, "Invite with a link", if (d.getBoolean("closed") == true) "Invite-only: the link doesn't work" else "Anyone with the link can join") { share(code) }
                }
                val now = System.currentTimeMillis()
                // on the slopes now first, then the rest
                val order = members.sortedWith(compareBy({ if (it == owner) 0 else if (it in co) 1 else 2 }, { -(pos[it]?.ts ?: 0L) }))
                for (u in order) {
                    val n = if (u == me) "You" else names[u] ?: pos[u]?.name ?: "No name yet"
                    val p = pos[u]
                    val where = when {
                        p == null -> null
                        now - p.ts < 20 * 60_000L -> "🟢 On the slopes" + (if (p.on.isNotBlank()) " · ${p.on}" else "") + " · " + ago(now - p.ts)
                        else -> "Last seen " + ago(now - p.ts)
                    }
                    val role = when (u) { owner -> "Moderator"; in co -> "Co-moderator"; else -> null }
                    val row = Ui.row(this, n, listOfNotNull(role, where).joinToString(" · ").ifBlank { null }, Ui.avatar(this, names[u] ?: n, 40, u))
                    // owner: tap someone to make them co-moderator or the new owner
                    if (iOwner && u != me) { row.isClickable = true; row.setOnClickListener { dlg.dismiss(); memberActions(code, u, names[u] ?: n, u in co) } }
                    if (iMod && u != me && u != owner) row.addView(Ui.iconButton(this, R.drawable.ic_remove, Ui.DANGER) {
                        Ui.confirm(this, "Remove ${names[u] ?: "this person"}?", "They leave ${Chat.cachedName(this, code)} and get a notification.", "Remove", danger = true) { Chat.kick(this, code, u) { err -> toast(err?.let { "Couldn't remove: $it" } ?: "Removed"); dlg.dismiss() } }
                    }.apply { setPadding(px(10), px(10), px(10), px(10)) }, LinearLayout.LayoutParams(px(44), px(44)))
                    box.addView(row)
                }
                if (iOwner && members.size > 1) box.addView(Ui.text(this, 12f, Ui.MUTED).apply { text = "Tap someone to make them co-moderator or hand the group over."; setPadding(px(24), px(8), px(24), 0) })
                dlg = Ui.sheet(this, "Members · ${members.size}", ScrollView(this).apply { addView(box) }, tall = members.size > 5); dlg.show()
            } }
        }.addOnFailureListener { toast("Couldn't load members: ${it.message}") }
    }

    private fun ago(ms: Long): String = when { ms < 120_000 -> "now"; ms < 3600_000 -> "${ms / 60_000} min ago"; ms < 86_400_000 -> "${ms / 3600_000} h ago"; else -> "${ms / 86_400_000} d ago" }

    /** Owner only: co-moderator on/off, or hand the group over. */
    private fun memberActions(code: String, who: String, name: String, isCo: Boolean) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        lateinit var dlg: android.app.Dialog
        fun action(icon: Int, t: String, sub: String?, tint: Int = Ui.PRIMARY, f: () -> Unit) = box.addView(Ui.row(this, t, sub, Ui.icon(this, icon, tint).apply { setPadding(px(8), px(8), px(8), px(8)) }).apply {
            isClickable = true; setOnClickListener { dlg.dismiss(); f() } })
        action(R.drawable.ic_people, if (isCo) "Remove co-moderator" else "Make co-moderator", if (isCo) null else "They can add and remove people, set the meeting point and manage the invite link") {
            Chat.setCoMod(code, who, !isCo) { err -> toast(err?.let { "Couldn't change: $it" } ?: if (isCo) "$name is no longer co-moderator" else "$name is co-moderator") }
        }
        action(R.drawable.ic_star, "Make $name the moderator", "You stay as co-moderator") {
            Ui.confirm(this, "Hand the group over to $name?", "$name becomes the moderator. Only they can undo it.", "Hand over", danger = false) { Chat.makeOwner(code, who) { err -> toast(err?.let { "Couldn't hand over: $it" } ?: "$name is the moderator now") } }
        }
        dlg = Ui.sheet(this, name, box); dlg.show()
    }

    /** Find someone by name and send a message request (they accept before you chat, like WhatsApp). */
    private fun newMessage(addTo: String? = null) {
        if (!Chat.hasName(this)) { Chat.needName(this, "Set your name first.") { newMessage(addTo) }; return }
        Chat.removed(this)   // leaves removed friends out of the search
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = Ui.field(this, "Search people by name")
        lateinit var dlg: android.app.Dialog
        val h = android.os.Handler(mainLooper); var seq = 0
        fun show(q: String) {
            val my = ++seq
            if (q.trim().length < 2) { results.removeAllViews(); results.addView(Ui.text(this, 13f, Ui.MUTED).apply { text = "Type at least 2 letters."; setPadding(px(24), px(12), px(24), 0) }); return }
            Chat.searchPeople(q) { people ->
                if (my != seq) return@searchPeople
                results.removeAllViews()
                if (people.isEmpty()) results.addView(Ui.text(this, 13f, Ui.MUTED).apply { text = "Nobody found. They need SnowSlope-DEV 3.0+ and a name set in Chats."; setPadding(px(24), px(12), px(24), 0) })
                for (p in people) results.addView(Ui.row(this, p.name, if (addTo != null) "Add to the group" else "Send a message request", Ui.avatar(this, p.name, 40, p.uid)).apply {
                    isClickable = true
                    setOnClickListener {
                        if (addTo != null) {
                            Chat.addMember(this@ChatActivity, addTo, p.uid) { err -> if (err != null) toast("Couldn't add: $err") else { toast("${p.name} added"); dlg.dismiss() } }
                            return@setOnClickListener
                        }
                        Chat.openDm(this@ChatActivity, p.uid, p.name, request = true) { c, err ->
                            if (c == null) toast("Couldn't start the chat: $err") else { dlg.dismiss(); openCode = c; render() }
                        }
                    }
                })
            }
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { h.removeCallbacksAndMessages(null); h.postDelayed({ show(e.toString()) }, 350) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val findMe = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(24), px(8), px(16), px(8))
            addView(Ui.text(this@ChatActivity, 13f, Ui.MUTED).apply { text = "Others can find me as “${Chat.myName(this@ChatActivity)}”" }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(Ui.switch(this@ChatActivity, Chat.findable(this@ChatActivity)) { on -> Chat.setFindable(this@ChatActivity, on) })
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(20), 0, px(20), px(4)) })
            addView(findMe)
            addView(ScrollView(this@ChatActivity).apply { addView(results) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        dlg = Ui.sheet(this, if (addTo != null) "Add people" else "New message", col, tall = true); dlg.show()
        show("")
        field.requestFocus()
    }

    private fun newGroupDialog() {
        if (!Chat.hasName(this)) { Chat.needName(this, "Set your name first.") { newGroupDialog() }; return }
        val f = Ui.field(this, "Group name, e.g. Bansko crew")
        Ui.ask(this, "New group", "You become its moderator and can invite people with a link.", "Create", content = f) {
            Chat.create(this, f.text.toString().ifBlank { "Ski group" }) { c, err -> if (c == null) toast("Couldn't create: $err") else { openCode = c; render(); share(c) } }; true
        }
    }
    private fun joinDialog() {
        if (!Chat.hasName(this)) { Chat.needName(this, "Set your name first.") { joinDialog() }; return }
        val f = Ui.field(this, "6-letter code").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        Ui.ask(this, "Join a group", "Paste the code from the invite.", "Join", content = f) {
            val c = f.text.toString().trim().uppercase()
            if (c.isEmpty()) false else { Chat.join(this, c) { err -> if (err != null) toast(err) else { openCode = c.take(6); render() } }; true }
        }
    }

    // ---------------------------------------------------------------- one group's chat
    /** Mute a noisy chat for a while: no notifications, pop-ups or watch messages (unread counts stay). */
    private fun muteSheet(code: String) {
        if (Chat.muted(this, code)) { Chat.muteFor(this, code, 0L); toast("Notifications on"); render(); return }
        val h = 3_600_000L
        Ui.menu(this, "Mute ${Chat.cachedName(this, code)}", listOf(
            "1 hour" to { Chat.muteFor(this, code, h); toast("Muted for 1 hour"); render() },
            "8 hours" to { Chat.muteFor(this, code, 8 * h); toast("Muted for 8 hours"); render() },
            "1 day" to { Chat.muteFor(this, code, 24 * h); toast("Muted for 1 day"); render() },
            "Until I turn it back on" to { Chat.muteFor(this, code, Long.MAX_VALUE); toast("Muted"); render() }))
    }

    private fun renderChat(code: String) {
        Chat.open(this, code); Chat.markSeen(this, code)
        val vis = Chat.visible(this, code)
        val more = Ui.iconButton(this, R.drawable.ic_more) { v ->
            val dmMenu = Chat.dmPeer(this, code) != null
            Ui.menu(this, Chat.cachedName(this, code), listOfNotNull(
                if (!dmMenu) "Members" to { membersSheet(code) } else null,
                (if (Chat.muted(this, code)) "Turn notifications on" else "Mute notifications") to { muteSheet(code) },
                (if (Chat.visible(this, code)) "Hide from map and watch" else "Show on map and watch") to { Chat.setVisible(this, code, !Chat.visible(this, code)); render() },
                "Copy code" to { Chat.inviteToken(code) { t -> (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("code", t)); toast("Code copied") } },
                if (!dmMenu) "Change group photo" to { pickPhoto(code) } else null,
                (if (dmMenu) "Delete chat" else "Leave group") to { confirmLeave(code) },
                if (dmMenu) "Remove friend" to { Chat.dmPeer(this, code)?.let { peer -> confirmRemoveFriend(peer, Chat.cachedName(this, code)) }; Unit } else null))
        }
        val invite = Ui.iconButton(this, R.drawable.ic_share) { share(code) }
        val dm = Chat.dmPeer(this, code) != null
        // moderator: + add people, − remove people (shown once we know who the moderator is)
        val plus = Ui.iconButton(this, R.drawable.ic_add) { newMessage(addTo = code) }.apply { visibility = View.GONE }
        val minus = Ui.iconButton(this, R.drawable.ic_remove) { membersSheet(code) }.apply { visibility = View.GONE }
        if (!dm) com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("groups").document(code).get().addOnSuccessListener { d ->
            if (Chat.isMod(d) && openCode == code) { plus.visibility = View.VISIBLE; minus.visibility = View.VISIBLE }
        }
        val bar = if (dm) topBar(Chat.cachedName(this, code), "Private chat", true, more)
                  else topBar(Chat.cachedName(this, code), (if (vis) "On the map · " else "Hidden from map · ") + "code $code", true, plus, minus, invite, more)
        Chat.groupName(this, code) { n -> (0 until bar.childCount).map { bar.getChildAt(it) }.filterIsInstance<LinearLayout>().firstOrNull()?.let { (it.getChildAt(0) as? TextView)?.text = n } }
        // group icon / friend's photo next to the title (tap a group icon to set a photo)
        val peerUid = Chat.dmPeer(this, code)
        bar.addView((if (peerUid != null) Ui.avatar(this, Chat.cachedName(this, code), 38, peerUid) else Ui.groupAvatar(this, code, 38).apply {
            isClickable = true; setOnClickListener { pickPhoto(code) }
        }), 1, LinearLayout.LayoutParams(px(38), px(38)).apply { marginStart = px(2); marginEnd = px(8) })

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(8), px(12), px(8)) }
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        val input = Ui.field(this, "Message").apply {
            background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 24); setSingleLine(false); maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val sendNow = {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) Chat.needName(this, "Set your name before your first message.") { input.setText(""); Chat.send(this, code, t) { err -> if (err != null) toast("Not sent: $err") } }
        }
        // send arrow when there is text; mic (hold to record a voice message, slide left to cancel) when empty
        val send = Ui.icon(this, R.drawable.ic_mic, Ui.PRIMARY).apply {
            setPadding(px(9), px(9), px(9), px(9))
            background = Ui.pressable(this@ChatActivity, Ui.SURFACE_HI, 20)
            isClickable = true; setOnClickListener { if (input.text.isNotBlank()) sendNow() }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { send.setImageResource(if (e.isNullOrBlank()) R.drawable.ic_mic else R.drawable.ic_arrow_up) }
            override fun beforeTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        var downX = 0f
        send.setOnTouchListener { v, e ->
            if (input.text.isNotBlank()) return@setOnTouchListener false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; v.parent.requestDisallowInterceptTouchEvent(true)
                    if (!Chat.hasName(this)) { Chat.needName(this, "Set your name before your first message.") {}; return@setOnTouchListener true }
                    startVoice(input) }
                android.view.MotionEvent.ACTION_MOVE -> { recCancel.translationX = -(downX - e.rawX).coerceIn(0f, px(90).toFloat())
                    if (downX - e.rawX > px(90)) stopVoice(input, code, cancel = true) }
                android.view.MotionEvent.ACTION_UP -> stopVoice(input, code, cancel = false)
                android.view.MotionEvent.ACTION_CANCEL -> stopVoice(input, code, cancel = true)
            }
            true
        }
        val peerName = Chat.cachedName(this, code)
        val bottom: View = when {
            // WhatsApp-style: a request from someone new; accept before chatting
            dm && Chat.dmNeedsMyOk(this, code) -> LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.SURFACE); setPadding(px(16), px(14), px(16), px(12))
                Ui.insets(this, top = false, bottom = true)
                addView(Ui.text(this@ChatActivity, 14f, Ui.ON).apply { text = "$peerName isn't in any of your groups and wants to message you."; gravity = Gravity.CENTER }, lp(12))
                addView(LinearLayout(this@ChatActivity).apply {
                    addView(Ui.button(this@ChatActivity, "Decline", 2) {
                        Ui.confirm(this@ChatActivity, "Decline $peerName?", "The chat is removed and $peerName can't send you more messages here.", "Decline", danger = true) {
                            Chat.declineDm(this@ChatActivity, code) { openCode = null; render() }
                        }
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
                    addView(Ui.button(this@ChatActivity, "Accept") { Chat.acceptDm(this@ChatActivity, code) { err -> if (err != null) toast(err) else render() } },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                })
            }
            dm && Chat.dmDeclined(this, code) -> Ui.text(this, 14f, Ui.MUTED).apply {
                text = "$peerName declined your message request."; gravity = Gravity.CENTER; setBackgroundColor(Ui.SURFACE); setPadding(px(16), px(18), px(16), px(18))
                Ui.insets(this, top = false, bottom = true)
            }
            else -> LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.SURFACE)
                Ui.insets(this, top = false, bottom = true)
                if (dm && Chat.dmWaiting(this@ChatActivity, code)) addView(Ui.text(this@ChatActivity, 12f, Ui.MUTED).apply {
                    text = "Message request sent. $peerName can read it and accept or decline."; gravity = Gravity.CENTER; setPadding(px(16), px(8), px(16), 0)
                })
                addView(LinearLayout(this@ChatActivity).apply {
                    gravity = Gravity.BOTTOM; setPadding(px(10), px(8), px(10), px(8))
                    // + = photo from the gallery or the camera
                    // camera / gallery screen and GIFs, one tap each (no menu)
                    addView(Ui.iconButton(this@ChatActivity, R.drawable.ic_camera, Ui.PRIMARY) {
                        Chat.needName(this@ChatActivity, "Set your name before your first message.") { openCamera(code) }
                    }, LinearLayout.LayoutParams(px(42), px(48)))
                    addView(Ui.text(this@ChatActivity, 13f, Ui.PRIMARY, 700).apply {
                        text = "GIF"; gravity = Gravity.CENTER; background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 8); isClickable = true
                        setOnClickListener { Chat.needName(this@ChatActivity, "Set your name before your first message.") {
                            GifPicker.show(this@ChatActivity) { url -> Chat.sendGifUrl(this@ChatActivity, code, url) { err -> if (err != null) toast("Not sent: $err") } } } }
                    }, LinearLayout.LayoutParams(px(40), px(30)).apply { gravity = Gravity.CENTER_VERTICAL; setMargins(px(2), 0, px(8), 0) })
                    addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
                    (recBar.parent as? android.view.ViewGroup)?.removeView(recBar)
                    addView(recBar, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(8) })
                    addView(send, LinearLayout.LayoutParams(px(40), px(40)).apply { gravity = Gravity.BOTTOM; bottomMargin = px(4) })
                })
            }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar); addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            (upBar.parent as? android.view.ViewGroup)?.removeView(upBar); addView(upBar); addView(bottom)
        })

        val me = Chat.uid()
        regs = (if (dm) listOf(Chat.listenDm(this, code) { if (openCode == code) render() }) else emptyList()) +
            Chat.listenReceipts(code) { m, r ->
                members = m; receipts = r; drawMsgs?.invoke()
                val me = Chat.uid()
                if (me != null && m.isNotEmpty() && me !in m && Chat.dmPeer(this, code) == null && openCode == code) {
                    Chat.removedFromGroup(this, code); toast("You were removed from ${Chat.cachedName(this, code)}"); openCode = null; render()
                }
            } +
            Chat.listenMessages(this, code) { msgs ->
                lastMsgs = msgs; drawMsgs?.invoke()
                // senders' current names (old messages keep the name they were sent with, e.g. "Skier")
                val unknown = msgs.map { it.uid }.distinct().filter { it != me && !Chat.nameCache.containsKey(it) && it !in askedNames }
                if (unknown.isNotEmpty()) { askedNames += unknown; Chat.names(code, unknown) { if (it.isNotEmpty()) drawMsgs?.invoke() } }
            }
        drawMsgs = {
            val msgs = lastMsgs
            if (visible) { msgs.filter { it.uid != me }.maxOfOrNull { it.ts }?.let { Chat.markRead(this, code, it) }; Chat.markSeen(this, code) }
            val others = members.filter { it != me }
            list.removeAllViews()
            if (msgs.isEmpty()) list.addView(Ui.text(this, 14f, Ui.MUTED).apply {
                text = "No messages yet. Say hi!\nInvite friends with the share button at the top."; gravity = Gravity.CENTER; setPadding(0, px(40), 0, 0)
            }, lp())
            var lastDay = ""; var prev: Chat.Msg? = null
            for (m in msgs) {
                val day = dayFmt.format(Date(m.ts))
                if (day != lastDay) {
                    lastDay = day
                    list.addView(Ui.text(this, 11f, Ui.MUTED, 600).apply {
                        text = day; gravity = Gravity.CENTER; background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 12)
                        setPadding(px(10), px(4), px(10), px(4))
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(10); bottomMargin = px(6) })
                    prev = null
                }
                val mine = m.uid == me
                val grouped = prev?.uid == m.uid && m.ts - (prev?.ts ?: 0) < 5 * 60_000
                val bubble = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Ui.shape(this@ChatActivity, if (mine) Ui.PRIMARY_C else Ui.SURFACE_HI, 18)
                    setPadding(px(12), px(8), px(12), px(6))
                    if (!mine && !grouped) addView(Ui.text(this@ChatActivity, 12f, Ui.PRIMARY, 600).apply { text = Chat.nameCache[m.uid] ?: m.name; setPadding(0, 0, 0, px(3)) })
                    // photos / videos / GIFs: no "📷 Photo" caption above the picture
                    val label = (m.img != null || m.mt != null) && m.text in listOf("📷 Photo", "🎬 Video", "🎞 GIF", "🎤 Voice message")
                    if (!label) addView(Ui.text(this@ChatActivity, 15f, if (mine) Ui.ON_PRIMARY_C else Ui.ON).apply { text = m.text; setLineSpacing(0f, 1.15f)
                        // links open in the default browser
                        if (android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)) {
                            setLinkTextColor(if (mine) Ui.ON_PRIMARY_C else Ui.PRIMARY); movementMethod = android.text.method.LinkMovementMethod.getInstance()
                            setOnLongClickListener { (parent as? View)?.performLongClick(); true }
                        }
                    })
                    LinkPreview.firstUrl(m.text)?.let { url -> addView(linkCard(url, mine)) }
                    if (m.mt == "audio") addView(voiceView(m, mine), LinearLayout.LayoutParams(px(230), WRAP_CONTENT))
                    else if (m.mt == "video") addView(videoView(m), LinearLayout.LayoutParams(px(220), px(220)).apply { topMargin = px(4) })
                    else if (m.mt == "gif") addView(gifView(m), LinearLayout.LayoutParams(px(220), px(220)).apply { topMargin = px(4) })
                    else m.img?.let { b64 -> photoView(b64)?.let { v -> addView(v, LinearLayout.LayoutParams(px(220), px(220)).apply { topMargin = px(4) }) } }
                    // holding the photo / video / GIF / voice message works like holding the bubble (react, edit, delete)
                    val host = this
                    fun forward(v: View) { if (v is TextView) return; v.setOnLongClickListener { host.performLongClick(); true }
                        if (v is android.view.ViewGroup) for (k in 0 until v.childCount) forward(v.getChildAt(k)) }
                    for (k in 0 until childCount) forward(getChildAt(k))
                    if (m.meetLat != null && m.meetLon != null) {   // meeting point: tap for the route
                        isClickable = true; foreground = Ui.pressable(this@ChatActivity, Color.TRANSPARENT, 18)
                        setOnClickListener {
                            // only while it's still the group's meeting point
                            Chat.currentMeet(code) { cur ->
                                if (cur == null || distanceM(cur.first, cur.second, m.meetLat, m.meetLon) > 5) { toast("This meeting point was removed or replaced"); return@currentMeet }
                                startActivity(Intent(this@ChatActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    .putExtra("routeLat", m.meetLat).putExtra("routeLon", m.meetLon).putExtra("routeName", "📍 " + Chat.cachedName(this@ChatActivity, code)))
                            }
                        }
                    }
                    // time + ticks: ⏱ sending · ✓ sent · ✓✓ grey on everyone's phone · ✓✓ blue read by everyone
                    var meta = (if (m.edited) "edited · " else "") + clock.format(Date(m.ts)); var metaCol = Ui.MUTED
                    if (mine) {
                        val got = others.count { (receipts[it]?.got ?: 0) >= m.ts }
                        val read = others.count { (receipts[it]?.read ?: 0) >= m.ts }
                        val (tick, col) = when {
                            m.pending -> "⏱" to Ui.MUTED
                            others.isNotEmpty() && read == others.size -> "✓✓" to Ui.SNOW
                            others.isNotEmpty() && got == others.size -> "✓✓" to Ui.MUTED
                            else -> "✓" to Ui.MUTED
                        }
                        meta = if (others.size > 1 && !m.pending && read in 1 until others.size) "$meta  read by $read/${others.size}  $tick" else "$meta  $tick"
                        metaCol = col
                    }
                    // long-press any message: react (and, on yours, who has read it)
                    if (m.id.isNotEmpty() && !m.pending) setOnLongClickListener { reactSheet(code, m, if (mine) others else null); true }
                    addView(Ui.text(this@ChatActivity, 11f, metaCol, 500).apply { text = meta; gravity = Gravity.END; setPadding(0, px(3), 0, 0) },
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                val chips = reactionChips(code, m)
                if (mine) {
                    list.addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        setMargins(px(56), px(if (grouped) 2 else 6), 0, 0); gravity = Gravity.END
                    })
                    chips?.let { list.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = -px(6); marginEnd = px(8) }) }
                } else {
                    list.addView(LinearLayout(this).apply {
                        gravity = Gravity.TOP
                        // photo on the first message of a run, a gap the same width on the rest
                        addView(if (grouped) View(this@ChatActivity) else Ui.avatar(this@ChatActivity, m.name, 32, m.uid),
                            LinearLayout.LayoutParams(px(32), px(32)).apply { marginEnd = px(8) })
                        addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        setMargins(0, px(if (grouped) 2 else 6), px(48), 0); gravity = Gravity.START
                    })
                    chips?.let { list.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.START; topMargin = -px(6); marginStart = px(48) }) }
                }
                prev = m
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    /** Reactions under a message: one pill per emoji with its count; mine is highlighted. Tap = who reacted. */
    private fun reactionChips(code: String, m: Chat.Msg): View? {
        if (m.reactions.isEmpty()) return null
        val me = Chat.uid()
        val counts = m.reactions.values.groupingBy { it }.eachCount().toList().sortedBy { (e, _) -> Chat.REACTIONS.indexOf(e).let { if (it < 0) 99 else it } }
        return LinearLayout(this).apply {
            for ((e, n) in counts) {
                val mineR = m.reactions[me] == e
                addView(Ui.text(this@ChatActivity, 13f, Ui.ON, 500).apply {
                    text = if (n > 1) "$e $n" else e; gravity = Gravity.CENTER
                    background = Ui.pressable(this@ChatActivity, if (mineR) Ui.PRIMARY_C else Ui.SURFACE_TOP, 14, if (mineR) Ui.PRIMARY else Ui.BG)
                    setPadding(px(8), px(3), px(8), px(3)); isClickable = true
                    setOnClickListener { whoReacted(code, m) }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(4) })
            }
        }
    }
    /** Long-press a message: the reaction bar, plus "Who has read it" on your own messages. */
    private fun reactSheet(code: String, m: Chat.Msg, receiptsFor: List<String>?) {
        lateinit var dlg: android.app.Dialog
        val mineNow = m.reactions[Chat.uid()]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16)) }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(px(8), 0, px(8), px(12))
            for (e in Chat.REACTIONS) addView(Ui.text(this@ChatActivity, 26f).apply {
                text = e; gravity = Gravity.CENTER
                background = Ui.pressable(this@ChatActivity, if (e == mineNow) Ui.PRIMARY_C else Color.TRANSPARENT, 28)
                isClickable = true
                setOnClickListener {
                    dlg.dismiss()
                    Chat.react(code, m.id, if (e == mineNow) null else e) { err -> if (err != null) toast("Couldn't react: $err") }
                }
            }, LinearLayout.LayoutParams(0, px(52), 1f).apply { setMargins(px(2), 0, px(2), 0) })   // 7 fit any phone width
        })
        if (mineNow != null) box.addView(Ui.row(this, "Remove my reaction", null).apply { isClickable = true; setOnClickListener { dlg.dismiss(); Chat.react(code, m.id, null) } })
        if (m.reactions.isNotEmpty()) box.addView(Ui.row(this, "Who reacted", m.reactions.size.toString() + (if (m.reactions.size == 1) " person" else " people")).apply { isClickable = true; setOnClickListener { dlg.dismiss(); whoReacted(code, m) } })
        if (receiptsFor != null) box.addView(Ui.row(this, "Message info", "Who has received and read it").apply { isClickable = true; setOnClickListener { dlg.dismiss(); showReceipts(m, receiptsFor) } })
        if (m.uid == Chat.uid()) {
            val plain = m.mt == null && m.img == null && m.meetLat == null
            if (plain) box.addView(Ui.row(this, "Edit", "Change the text (shows \"edited\")").apply { isClickable = true; setOnClickListener { dlg.dismiss()
                val f = Ui.field(this@ChatActivity, "Message", m.text).apply { setSingleLine(false); maxLines = 6; filters = arrayOf(android.text.InputFilter.LengthFilter(500)) }
                Ui.ask(this@ChatActivity, "Edit message", null, "Save", content = f) {
                    val t = f.text.toString().trim()
                    if (t.isEmpty() || t == m.text) true else { Chat.editMsg(code, m.id, t) { err -> if (err != null) toast("Couldn't edit: $err") }; true }
                } } })
            box.addView(Ui.row(this, "Delete", "Removes it for everyone").apply { isClickable = true; setOnClickListener { dlg.dismiss()
                Ui.confirm(this@ChatActivity, "Delete this message?", "It disappears for everyone in the chat.", "Delete", danger = true) {
                    Chat.deleteMsg(code, m.id) { err -> if (err != null) toast("Couldn't delete: $err") } } } }.also { r -> (r.getChildAt(r.childCount - 1) as? TextView)?.setTextColor(Ui.DANGER) })
        }
        box.addView(Ui.row(this, "Copy text", null).apply { isClickable = true; setOnClickListener {
            dlg.dismiss(); (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("message", m.text)); toast("Copied") } })
        dlg = Ui.sheet(this, "React", box); dlg.show()
    }
    private fun whoReacted(code: String, m: Chat.Msg) {
        Chat.names(code, m.reactions.keys.toList()) { names ->
            val me = Chat.uid()
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16))
                for ((u, e) in m.reactions) addView(Ui.row(this@ChatActivity, if (u == me) "You" else names[u] ?: "Friend", null, Ui.avatar(this@ChatActivity, names[u] ?: "?", 40, u), e)) }
            Ui.sheet(this, "Reactions", ScrollView(this).apply { addView(box) }).show()
        }
    }

    /** Who has it: read / on their phone / not yet (long-press your message). */
    private fun showReceipts(m: Chat.Msg, others: List<String>) {
        if (others.isEmpty()) { toast("Nobody else in the group yet"); return }
        val lines = others.map { u ->
            val r = receipts[u]
            val st = when { r == null -> "not yet"; r.read >= m.ts -> "✓✓ read"; r.got >= m.ts -> "✓✓ delivered"; else -> "✓ not yet" }
            "${r?.name ?: "Friend"}  ·  $st"
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16))
            for (l in lines) addView(Ui.row(this@ChatActivity, l.substringBefore("  ·  "), l.substringAfter("  ·  "))) }
        Ui.sheet(this, "Message info", ScrollView(this).apply { addView(box) }).show()
    }

    private fun share(code: String) = Chat.inviteToken(code) { t -> shareToken(code, t) }
    private fun shareToken(code: String, t: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Join my ski group \"${Chat.cachedName(this@ChatActivity, code)}\" in SnowSlope-DEV: $LINK$t\n(or Chats › ＋ › Join with a code › $t)")
        }
        startActivity(Intent.createChooser(i, "Invite friends"))
    }
}
