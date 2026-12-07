package app.skibridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Friends: create or join a group by code, chat, share your position on the map. */
class ChatActivity : Activity() {
    private var dp = 1f
    private lateinit var root: LinearLayout
    private var reg: ListenerRegistration? = null
    private var receiptRegs: List<ListenerRegistration> = emptyList()
    private var members: List<String> = emptyList()
    private var receipts: Map<String, Chat.Receipt> = emptyMap()
    private var lastMsgs: List<Chat.Msg> = emptyList()
    private var drawMsgs: (() -> Unit)? = null
    private val clock = SimpleDateFormat("HH:mm", Locale.US)
    /** Code from an invite link (https://snowslope-dev.web.app/j/CODE or snowslope://join/CODE). */
    private var linkCode: String? = null

    companion object {
        const val LINK = "https://snowslope-dev.web.app/j/"
        @Volatile var visible = false
        fun codeFrom(i: Intent?): String? {
            val u = i?.data ?: return null
            val c = u.lastPathSegment ?: u.getQueryParameter("c") ?: return null
            return c.uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length in 4..10 }
        }
    }

    private fun px(v: Int) = (v * dp).toInt()
    private fun round(c: Int, r: Float) = GradientDrawable().apply { setColor(c); cornerRadius = r * dp }
    private fun text(size: Float, colour: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(colour); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun button(t: String, bg: Int, f: () -> Unit) = text(15f, Color.WHITE, true).apply {
        text = t; gravity = Gravity.CENTER; background = round(bg, 24f); setPadding(px(18), px(12), px(18), px(12))
        setOnClickListener { f() }
    }
    private fun field(hintText: String, value: String = "") = EditText(this).apply {
        hint = hintText; setText(value); setTextColor(Color.WHITE); setHintTextColor(MainActivity.MUTED)
        background = round(MainActivity.TILE, 16f); setPadding(px(14), px(12), px(14), px(12)); setSingleLine()
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        window.statusBarColor = MainActivity.BG; window.navigationBarColor = MainActivity.BG
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(MainActivity.BG); setPadding(px(16), px(16), px(16), px(16)) }
        setContentView(root)
        linkCode = codeFrom(intent)
        Chat.signIn(this) { uid -> if (uid == null) toast("Couldn't sign in. Check your internet."); render(); handleLink() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        codeFrom(intent)?.let { linkCode = it; render(); handleLink() }
    }

    /** Opened from an invite link: join right away when we know your name, else prefill the code. */
    private fun handleLink() {
        val c = linkCode ?: return
        val cur = Chat.code(this)
        if (cur == c) { linkCode = null; return }
        val hasName = Chat.myName(this) != "Skier"
        if (cur != null) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Switch group?")
                .setMessage("You're in group $cur. Leave it and join $c?")
                .setPositiveButton("Join $c") { _, _ -> Chat.leave(this); if (hasName) joinLink(c) else render() }
                .setNegativeButton("Stay") { _, _ -> linkCode = null }.show()
        } else if (hasName) joinLink(c)
    }

    private fun joinLink(c: String) = Chat.join(this, c) { err ->
        linkCode = null
        if (err != null) toast(err) else { toast("Joined the group"); render() }
    }

    override fun onResume() { super.onResume(); visible = true; Chat.markSeen(this); drawMsgs?.invoke() }
    override fun onPause() { visible = false; Chat.markSeen(this); super.onPause() }
    override fun onDestroy() { reg?.remove(); receiptRegs.forEach { it.remove() }; super.onDestroy() }

    private fun render() {
        reg?.remove(); reg = null; receiptRegs.forEach { it.remove() }; receiptRegs = emptyList(); drawMsgs = null
        root.removeAllViews()
        root.addView(text(22f, Color.WHITE, true).apply { text = "Friends" })
        val email = Chat.googleEmail()
        root.addView(text(12f, MainActivity.MUTED).apply {
            text = if (email != null) "Signed in as $email" else "Not signed in · tap to sign in with Google"
            setPadding(0, px(2), 0, px(8))
            if (email == null) setOnClickListener {
                Chat.googleSignIn(this@ChatActivity) { err -> if (err != null) toast(err) else { toast("Signed in"); render() } }
            }
        })
        val code = Chat.code(this)
        if (code == null) renderJoin() else renderChat(code)
    }

    private fun renderJoin() {
        val name = field("Your name", if (Chat.myName(this) == "Skier") "" else Chat.myName(this))
        val group = field("Group name, e.g. Bansko crew")
        val codeF = field("Invite code", linkCode ?: "").apply { isAllCaps = true }
        fun saveName(): Boolean { val n = name.text.toString().trim(); if (n.isEmpty()) { toast("Enter your name"); return false }; Chat.setName(this, n); return true }
        root.addView(text(14f, MainActivity.MUTED).apply {
            text = if (linkCode != null) "You were invited to group $linkCode. Enter your name and tap Join."
                   else "Make a group and send the invite link, or join a friend's group with their code."
            setPadding(0, px(6), 0, px(14)) })
        if (Chat.googleEmail() == null) root.addView(button("Sign in with Google", Color.WHITE) {
            Chat.googleSignIn(this) { err -> if (err != null) toast(err) else { toast("Signed in"); render(); handleLink() } }
        }.apply { setTextColor(Color.rgb(31, 31, 31)) }, lp(14))
        root.addView(name, lp(10))
        root.addView(text(13f, MainActivity.MUTED, true).apply { text = "NEW GROUP" }, lp(6))
        root.addView(group, lp(8))
        root.addView(button("Create group", MainActivity.ACCENT) {
            if (!saveName()) return@button
            Chat.create(this, group.text.toString().ifBlank { "Ski group" }) { c, err -> if (c == null) toast("Couldn't create: $err") else { share(c); render() } }
        }, lp(18))
        root.addView(text(13f, MainActivity.MUTED, true).apply { text = "JOIN WITH A CODE" }, lp(6))
        root.addView(codeF, lp(8))
        root.addView(button("Join", Color.rgb(52, 58, 70)) {
            if (!saveName()) return@button
            Chat.join(this, codeF.text.toString()) { err -> linkCode = null; if (err != null) toast(err) else render() }
        }, lp(0))
    }

    private fun renderChat(code: String) {
        val head = text(14f, MainActivity.MUTED).apply { text = "Code $code" }
        Chat.groupName(this) { n -> head.text = "$n  ·  code $code" }
        val actions = LinearLayout(this).apply {
            addView(button("Invite", MainActivity.ACCENT) { share(code) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(4) })
            addView(button(if (Chat.sharing(this@ChatActivity)) "Sharing location" else "Location off", Color.rgb(52, 58, 70)) {
                Chat.setSharing(this@ChatActivity, !Chat.sharing(this@ChatActivity)); render()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(4); marginEnd = px(4) })
            addView(button("Leave", Color.rgb(90, 40, 44)) {
                AlertDialog.Builder(this@ChatActivity, android.R.style.Theme_Material_Dialog_Alert).setTitle("Leave the group?")
                    .setMessage("You can join again with the code $code.").setPositiveButton("Leave") { _, _ -> Chat.leave(this@ChatActivity); render() }
                    .setNegativeButton("Cancel", null).show()
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(4) })
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        val input = field("Message")
        val send = button("Send", MainActivity.ACCENT) {
            val t = input.text.toString().trim(); if (t.isEmpty()) return@button
            input.setText(""); Chat.send(this, t) { err -> if (err != null) toast("Not sent: $err") }
        }
        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) }); addView(send)
        }
        root.addView(head, lp(10)); root.addView(actions, lp(10))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(bottom, lp(0))
        val me = Chat.uid()
        receiptRegs = Chat.listenReceipts(this) { m, r -> members = m; receipts = r; drawMsgs?.invoke() }
        reg = Chat.listenMessages(this) { msgs -> lastMsgs = msgs; drawMsgs?.invoke() }
        drawMsgs = draw@{
            val msgs = lastMsgs
            if (visible) msgs.filter { it.uid != me }.maxOfOrNull { it.ts }?.let { Chat.markRead(this, it) }
            val others = members.filter { it != me }
            list.removeAllViews()
            if (msgs.isEmpty()) list.addView(text(14f, MainActivity.MUTED).apply { text = "No messages yet. Say hi!" })
            for (m in msgs) {
                val mine = m.uid == me
                list.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = round(if (mine) Color.rgb(28, 70, 130) else MainActivity.TILE, 16f)
                    setPadding(px(12), px(8), px(12), px(8))
                    addView(text(12f, if (mine) Color.rgb(170, 200, 255) else MainActivity.ACCENT, true).apply { text = (if (mine) "You" else m.name) + "  ·  " + clock.format(Date(m.ts)) })
                    addView(text(15f, Color.WHITE).apply { text = m.text })
                    if (mine) {
                        val got = others.count { (receipts[it]?.got ?: 0) >= m.ts }
                        val read = others.count { (receipts[it]?.read ?: 0) >= m.ts }
                        // ⏱ waiting · ✓ sent · ✓✓ grey: on everyone's phone · ✓✓ blue: read by everyone
                        val (tick, col) = when {
                            m.pending -> "⏱" to Color.rgb(150, 170, 200)
                            others.isNotEmpty() && read == others.size -> "✓✓" to Color.rgb(83, 189, 255)
                            others.isNotEmpty() && got == others.size -> "✓✓" to Color.rgb(170, 185, 205)
                            else -> "✓" to Color.rgb(170, 185, 205)
                        }
                        val group = others.size > 1 && !m.pending && read in 1 until others.size
                        addView(text(12f, col, true).apply {
                            text = if (group) "$tick  read by $read of ${others.size}" else tick
                            gravity = Gravity.END
                        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                        setOnLongClickListener { showReceipts(m, others); true }
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    setMargins(if (mine) px(48) else 0, px(4), if (mine) 0 else px(48), px(4)); gravity = if (mine) Gravity.END else Gravity.START
                })
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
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
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Message info")
            .setItems(lines.toTypedArray(), null).setPositiveButton("OK", null).show()
    }

    private fun share(code: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Join my ski group in SnowSlope-DEV: $LINK$code\n(or ☰ › Friends & chat › code $code)")
        }
        startActivity(Intent.createChooser(i, "Invite friends"))
    }

    private fun lp(bottom: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(bottom) }
}
