package app.snowslopedev

import android.app.Activity
import android.app.AlertDialog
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
        @Volatile var visible = false
        fun codeFrom(i: Intent?): String? {
            val u = i?.data ?: return null
            val c = u.lastPathSegment ?: u.getQueryParameter("c") ?: return null
            return c.uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length in 4..10 }
        }
    }

    private fun px(v: Int) = Ui.dp(this, v)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun lp(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(bottom) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(this)
        root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        setContentView(root)
        linkCode = codeFrom(intent)
        openCode = intent.getStringExtra("group")?.takeIf { it in Chat.codes(this) }
        Chat.signIn(this) { uid ->
            if (uid == null) toast("Couldn't sign in. Check your internet.")
            Chat.restoreGroups(this) { render(); handleLink() }
            if (uid != null) dmReg = Chat.listenDms(this) { if (openCode == null) render() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("group")?.takeIf { it in Chat.codes(this) }?.let { openCode = it; render() }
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
        if (Chat.myName(this) != "Skier") joinLink(c) else render()
    }

    private fun joinLink(c: String) = Chat.join(this, c) { err ->
        linkCode = null
        if (err != null) toast(err) else { toast("Joined ${Chat.cachedName(this, c)}"); openCode = c; render() }
    }

    override fun onResume() { super.onResume(); visible = true; openCode?.let { Chat.markSeen(this, it) }; drawMsgs?.invoke() }
    override fun onPause() { visible = false; openCode?.let { Chat.markSeen(this, it) }; super.onPause() }
    override fun onDestroy() { regs.forEach { it.remove() }; dmReg?.remove(); super.onDestroy() }

    private fun render() {
        regs.forEach { it.remove() }; regs = emptyList(); drawMsgs = null
        root.removeAllViews()
        val c = openCode?.takeIf { it in Chat.codes(this) }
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
        val name = Ui.field(this, "Your name", if (Chat.myName(this) == "Skier") "" else Chat.myName(this))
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
        isClickable = true; setOnClickListener { pickPhoto() }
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
                text = if (Avatars.hasMine(this@ChatActivity)) "Tap to change your photo" else "Tap to add your photo"; setPadding(0, px(2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun pickPhoto() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(Intent.createChooser(i, "Your photo"), PICK_PHOTO) } catch (e: Exception) { toast("No photo picker on this phone") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != PICK_PHOTO || resultCode != RESULT_OK || uri == null) return
        Chat.signIn(this) { _ -> Avatars.setMine(this, uri) { err -> if (err != null) toast(err) else toast("Photo updated"); render() } }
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
    private fun renderGroups() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(12), px(12), px(12)) }
        val add = Ui.iconButton(this, R.drawable.ic_add) { v ->
            val pm = android.widget.PopupMenu(this, v)
            pm.menu.add(0, 1, 0, "New group"); pm.menu.add(0, 2, 1, "Join with a code")
            pm.setOnMenuItemClickListener { if (it.itemId == 1) newGroupDialog() else joinDialog(); true }
            pm.show()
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
            addView(android.widget.Switch(this@ChatActivity).apply { isChecked = share; setOnCheckedChangeListener { _, on -> Chat.setSharing(this@ChatActivity, on) } })
        }, lp(12))
        if (Chat.googleEmail() == null) accountRow()?.let { list.addView(it, lp(12)) }
        val me = Chat.uid()
        for (c in Chat.codes(this)) {
            val name = Ui.text(this, 16f, Ui.ON, 600).apply { text = Chat.cachedName(this@ChatActivity, c); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            val last = Ui.text(this, 13f, Ui.MUTED).apply { text = "Code $c"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            val time = Ui.text(this, 12f, Ui.MUTED)
            val badge = Ui.badge(this)
            val vis = Chat.visible(this, c)
            val eye = Ui.iconButton(this, if (vis) R.drawable.ic_eye else R.drawable.ic_eye_off, if (vis) Ui.PRIMARY else Ui.MUTED) {
                Chat.setVisible(this, c, !Chat.visible(this, c))
                toast(if (Chat.visible(this, c)) "${Chat.cachedName(this, c)} is on the map and watch" else "${Chat.cachedName(this, c)} hidden from the map and watch")
                render()
            }
            val peer = Chat.dmPeer(this, c)
            val av = Ui.avatar(this, Chat.cachedName(this, c), 48, peer)
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = Ui.pressable(this@ChatActivity, Ui.SURFACE, 20); setPadding(px(12), px(12), px(4), px(12))
                isClickable = true; setOnClickListener { openCode = c; render() }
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
            Chat.groupName(this, c) { n -> name.text = n }
            regs = regs + Chat.listenMessages(this, c, 30) { msgs ->
                val m = msgs.lastOrNull()
                if (m != null) {
                    last.text = (if (m.uid == me) "You: " else "${m.name}: ") + m.text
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

    private fun newGroupDialog() {
        val f = Ui.field(this, "Group name, e.g. Bansko crew")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("New group").setView(FrameLayout(this).apply { setPadding(px(20), px(8), px(20), 0); addView(f) })
            .setPositiveButton("Create") { _, _ ->
                Chat.create(this, f.text.toString().ifBlank { "Ski group" }) { c, err -> if (c == null) toast("Couldn't create: $err") else { openCode = c; render(); share(c) } }
            }.setNegativeButton("Cancel", null).show()
    }
    private fun joinDialog() {
        val f = Ui.field(this, "6-letter code").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Join a group").setView(FrameLayout(this).apply { setPadding(px(20), px(8), px(20), 0); addView(f) })
            .setPositiveButton("Join") { _, _ ->
                val c = f.text.toString().trim().uppercase()
                Chat.join(this, c) { err -> if (err != null) toast(err) else { openCode = c; render() } }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- one group's chat
    private fun renderChat(code: String) {
        Chat.open(this, code); Chat.markSeen(this, code)
        val vis = Chat.visible(this, code)
        val more = Ui.iconButton(this, R.drawable.ic_more) { v ->
            val pm = android.widget.PopupMenu(this, v)
            pm.menu.add(0, 1, 0, if (Chat.visible(this, code)) "Hide from map and watch" else "Show on map and watch")
            pm.menu.add(0, 2, 1, "Copy code $code")
            pm.menu.add(0, 3, 2, "Leave group")
            pm.setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> { Chat.setVisible(this, code, !Chat.visible(this, code)); render() }
                    2 -> { (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("code", code)); toast("Code copied") }
                    3 -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Leave ${Chat.cachedName(this, code)}?")
                        .setMessage("You can join again with the code $code.").setPositiveButton("Leave") { _, _ -> Chat.leave(this, code); openCode = null; render() }
                        .setNegativeButton("Cancel", null).show()
                }
                true
            }
            pm.show()
        }
        val invite = Ui.iconButton(this, R.drawable.ic_share) { share(code) }
        val dm = Chat.dmPeer(this, code) != null
        val bar = if (dm) topBar(Chat.cachedName(this, code), "Private chat", true, more)
                  else topBar(Chat.cachedName(this, code), (if (vis) "On the map · " else "Hidden from map · ") + "code $code", true, invite, more)
        Chat.groupName(this, code) { n -> ((bar.getChildAt(1) as LinearLayout).getChildAt(0) as TextView).text = n }

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(8), px(12), px(8)) }
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        val input = Ui.field(this, "Message").apply {
            background = Ui.shape(this@ChatActivity, Ui.SURFACE_HI, 24); setSingleLine(false); maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val sendNow = {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) { input.setText(""); Chat.send(this, code, t) { err -> if (err != null) toast("Not sent: $err") } }
        }
        val send = Ui.icon(this, R.drawable.ic_send, Color.rgb(8, 22, 44)).apply {
            background = Ui.pressable(this@ChatActivity, Ui.PRIMARY, 24)
            isClickable = true; setOnClickListener { sendNow() }
        }
        val bottom = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM; setBackgroundColor(Ui.SURFACE); setPadding(px(10), px(8), px(10), px(8))
            Ui.insets(this, top = false, bottom = true)
            addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
            addView(send, LinearLayout.LayoutParams(px(48), px(48)))
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar); addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)); addView(bottom)
        })

        val me = Chat.uid()
        regs = Chat.listenReceipts(code) { m, r -> members = m; receipts = r; drawMsgs?.invoke() } +
            Chat.listenMessages(this, code) { msgs -> lastMsgs = msgs; drawMsgs?.invoke() }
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
                    if (!mine && !grouped) addView(Ui.text(this@ChatActivity, 12f, Ui.PRIMARY, 600).apply { text = m.name; setPadding(0, 0, 0, px(3)) })
                    addView(Ui.text(this@ChatActivity, 15f, if (mine) Ui.ON_PRIMARY_C else Ui.ON).apply { text = m.text; setLineSpacing(0f, 1.15f) })
                    // time + ticks: ⏱ sending · ✓ sent · ✓✓ grey on everyone's phone · ✓✓ blue read by everyone
                    var meta = clock.format(Date(m.ts)); var metaCol = Ui.MUTED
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
                        setOnLongClickListener { showReceipts(m, others); true }
                    }
                    addView(Ui.text(this@ChatActivity, 11f, metaCol, 500).apply { text = meta; gravity = Gravity.END; setPadding(0, px(3), 0, 0) },
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                if (mine) list.addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    setMargins(px(56), px(if (grouped) 2 else 6), 0, 0); gravity = Gravity.END
                }) else list.addView(LinearLayout(this).apply {
                    gravity = Gravity.TOP
                    // photo on the first message of a run, a gap the same width on the rest
                    addView(if (grouped) View(this@ChatActivity) else Ui.avatar(this@ChatActivity, m.name, 32, m.uid),
                        LinearLayout.LayoutParams(px(32), px(32)).apply { marginEnd = px(8) })
                    addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    setMargins(0, px(if (grouped) 2 else 6), px(48), 0); gravity = Gravity.START
                })
                prev = m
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
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Message info")
            .setItems(lines.toTypedArray(), null).setPositiveButton("OK", null).show()
    }

    private fun share(code: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Join my ski group \"${Chat.cachedName(this@ChatActivity, code)}\" in SnowSlope-DEV: $LINK$code\n(or Chats › ＋ › Join with a code › $code)")
        }
        startActivity(Intent.createChooser(i, "Invite friends"))
    }
}
