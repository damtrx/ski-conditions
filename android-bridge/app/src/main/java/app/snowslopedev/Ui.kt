package app.snowslopedev

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.TextView

/** One look for every screen: Material 3 style dark surfaces, rounded shapes, tonal buttons. */
object Ui {
    /** Day (light) or night (dark) palette; set by applyTheme() before an activity builds its views. */
    @Volatile var day = false
    private fun dn(d: Int, n: Int) = if (day) d else n
    // Surfaces (darkest -> lightest at night)
    val BG get() = dn(Color.rgb(246, 248, 252), Color.rgb(13, 16, 21))
    val SURFACE get() = dn(Color.rgb(255, 255, 255), Color.rgb(20, 24, 31))
    val SURFACE_HI get() = dn(Color.rgb(236, 240, 247), Color.rgb(29, 34, 43))
    val SURFACE_TOP get() = dn(Color.rgb(222, 228, 238), Color.rgb(39, 45, 56))
    val OUTLINE get() = dn(Color.rgb(196, 203, 214), Color.rgb(52, 59, 72))
    // Content
    val ON get() = dn(Color.rgb(20, 24, 31), Color.rgb(232, 236, 243))
    val MUTED get() = dn(Color.rgb(84, 93, 108), Color.rgb(154, 163, 178))
    // Brand
    val PRIMARY get() = dn(Color.rgb(21, 101, 192), Color.rgb(96, 165, 250))
    val PRIMARY_C get() = dn(Color.rgb(214, 230, 255), Color.rgb(28, 54, 92))
    val ON_PRIMARY_C get() = dn(Color.rgb(8, 40, 90), Color.rgb(214, 230, 255))
    val FRIEND = Color.rgb(255, 79, 216)
    val SNOW get() = dn(Color.rgb(2, 132, 199), Color.rgb(125, 211, 252))
    val DANGER get() = dn(Color.rgb(186, 26, 26), Color.rgb(255, 138, 128))
    val DANGER_C get() = dn(Color.rgb(255, 218, 214), Color.rgb(74, 30, 34))

    // --- Day / Night / Auto (sunrise-sunset where you are) ---
    fun dayMode(c: Context): String {   // light by default, even at night (user, 2026-12-18); "auto" saved before 0.5.1 goes back to light once
        val p = c.getSharedPreferences("ui", 0)
        if (!p.getBoolean("dn_reset1", false)) { p.edit().putBoolean("dn_reset1", true).apply { if (p.getString("daynight", null) == "auto") remove("daynight") }.apply() }
        return p.getString("daynight", "day") ?: "day"
    }
    fun setDayMode(c: Context, m: String) = c.getSharedPreferences("ui", 0).edit().putString("daynight", m).apply()
    fun wantDay(c: Context): Boolean = when (dayMode(c)) {
        "day" -> true; "night" -> false
        else -> {
            val p = c.getSharedPreferences("ui", 0)
            sunUp(p.getFloat("lat", 42.7f).toDouble(), p.getFloat("lon", 23.3f).toDouble(), System.currentTimeMillis())
        }
    }
    /** Remember roughly where you are, for Auto. */
    fun rememberPlace(c: Context, lat: Double, lon: Double) = c.getSharedPreferences("ui", 0).edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).apply()
    /** Sun above the horizon (simple solar position, good to a few minutes). */
    fun sunUp(lat: Double, lon: Double, ms: Long): Boolean {
        val d = ms / 86_400_000.0 - 10_957.5                       // days since J2000
        val g = Math.toRadians((357.529 + 0.98560028 * d) % 360); val q = (280.459 + 0.98564736 * d) % 360
        val l = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)); val e = Math.toRadians(23.439 - 0.00000036 * d)
        val dec = Math.asin(Math.sin(e) * Math.sin(l))
        val ra = Math.toDegrees(Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l)))
        val gmst = (18.697374558 + 24.06570982441908 * d) % 24
        val ha = Math.toRadians(((gmst * 15 + lon - ra) % 360 + 360) % 360)
        val la = Math.toRadians(lat)
        val alt = Math.asin(Math.sin(la) * Math.sin(dec) + Math.cos(la) * Math.cos(dec) * Math.cos(ha))
        return Math.toDegrees(alt) > -0.83
    }
    /** Call first in onCreate: picks the palette and the Material theme. */
    fun applyTheme(a: android.app.Activity) {
        day = wantDay(a)
        a.setTheme(if (day) R.style.Theme_SnowSlope_Light else R.style.Theme_SnowSlope)
        a.window.decorView.setBackgroundColor(BG)
        androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).apply { isAppearanceLightStatusBars = day; isAppearanceLightNavigationBars = day }
    }

    fun weight(w: Int): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), w, false)
        else if (w >= 500) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun shape(c: Context, color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(c, radius).toFloat(); if (stroke != 0) setStroke(dp(c, 1), stroke)
    }
    /** Ripple on a rounded background. */
    fun pressable(c: Context, color: Int, radius: Int, stroke: Int = 0) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), shape(c, color, radius, stroke), null)

    fun text(c: Context, size: Float, color: Int = ON, w: Int = 400) = TextView(c).apply {
        textSize = size; setTextColor(color); typeface = weight(w); includeFontPadding = false
    }
    /** Section label: small, spaced, muted. */
    fun label(c: Context, t: String) = text(c, 11f, MUTED, 600).apply { text = t.uppercase(); letterSpacing = 0.1f }

    /** Material 3 buttons: 0 filled (primary), 1 tonal, 2 danger (error container), 3 text. 40 dp, fully rounded, optional icon. */
    /** One button style for the whole app: icon + text on a soft neutral pill (no bright fills).
     *  kind 0 = main action (accent icon, bold), 1 = normal, 2 = danger (red icon and text), 3 = text only. */
    fun button(c: Context, t: String, kind: Int = 0, icon: Int? = null, f: () -> Unit) = com.google.android.material.button.MaterialButton(c).apply {
        text = t; isAllCaps = false; textSize = 14f; typeface = weight(if (kind == 0) 600 else 500); letterSpacing = 0.01f
        insetTop = 0; insetBottom = 0; minHeight = dp(c, 40); minimumHeight = dp(c, 40); cornerRadius = dp(c, 14)
        setPadding(dp(c, if (icon != null) 14 else 18), 0, dp(c, 18), 0)
        val fg = if (kind == 2) DANGER else ON
        val bg = if (kind == 3) Color.TRANSPARENT else Color.argb(if (day) 20 else 34, Color.red(ON), Color.green(ON), Color.blue(ON))
        backgroundTintList = ColorStateList.valueOf(bg); setTextColor(if (kind == 3) PRIMARY else fg)
        rippleColor = ColorStateList.valueOf(Color.argb(40, Color.red(fg), Color.green(fg), Color.blue(fg)))
        elevation = 0f; stateListAnimator = null
        if (icon != null) { setIconResource(icon); iconTint = ColorStateList.valueOf(when (kind) { 2 -> DANGER; 1 -> fg; else -> PRIMARY }); iconSize = dp(c, 18); iconPadding = dp(c, 8) }
        setOnClickListener { f() }
    }
    /** Same style on photos, video and dark banners: translucent black, white icon + text. */
    fun overlayButton(c: Context, t: String, icon: Int?, f: () -> Unit) = button(c, t, 1, icon, f).apply {
        backgroundTintList = ColorStateList.valueOf(Color.argb(110, 0, 0, 0)); setTextColor(Color.WHITE)
        iconTint = ColorStateList.valueOf(Color.WHITE)
    }
    /** Material 3 switch. */
    fun switch(c: Context, on: Boolean, f: ((Boolean) -> Unit)? = null) = com.google.android.material.materialswitch.MaterialSwitch(c).apply {
        isChecked = on; if (f != null) setOnCheckedChangeListener { _, v -> f(v) }
    }
    fun field(c: Context, hint: String, value: String = "") = EditText(c).apply {
        this.hint = hint; setText(value); setTextColor(ON); setHintTextColor(MUTED); textSize = 16f
        val idle = shape(c, Color.TRANSPARENT, 4, OUTLINE)
        val focus = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(c, 4).toFloat(); setStroke(dp(c, 2), PRIMARY) }
        background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), focus); addState(intArrayOf(), idle) }
        setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16)); setSingleLine(); highlightColor = PRIMARY_C
    }
    /** Round avatar with an initial, colour picked from the name. */
    /** Round avatar: the user's photo when [uid] has one (loaded in the background), else the initial on a colour. */
    fun avatar(c: Context, name: String, size: Int = 40, uid: String? = null) = text(c, size * 0.42f, Color.WHITE, 600).apply {
        text = name.trim().take(1).uppercase().ifEmpty { "?" }; gravity = Gravity.CENTER
        val hues = intArrayOf(Color.rgb(59, 130, 246), Color.rgb(236, 72, 153), Color.rgb(16, 185, 129), Color.rgb(245, 158, 11),
            Color.rgb(139, 92, 246), Color.rgb(239, 68, 68), Color.rgb(20, 184, 166))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(hues[Math.abs(name.hashCode()) % hues.size]) }
        layoutParams = android.view.ViewGroup.LayoutParams(dp(c, size), dp(c, size))
        if (uid != null) { tag = uid; Avatars.get(c, uid) { b -> if (b != null && tag == uid) showPhoto(this, b) } }
    }
    /** Group icon: a fun auto emoji on a colour picked from the code, replaced by the group photo when someone set one. */
    private val GROUP_EMOJI = listOf("🏂", "⛷️", "🎿", "🏔️", "❄️", "☃️", "🚡", "🍻", "🔥", "🐧", "🦅", "🐻", "🦊", "🐺", "🌨️", "⚡", "🚀", "🧊", "🍕", "☕", "🌲", "🦌", "🐐", "🥶")
    fun groupEmoji(code: String) = GROUP_EMOJI[Math.abs(code.hashCode()) % GROUP_EMOJI.size]
    fun groupAvatar(c: Context, code: String, size: Int = 48) = text(c, size * 0.5f, Color.WHITE).apply {
        text = groupEmoji(code); gravity = Gravity.CENTER
        val hues = intArrayOf(Color.rgb(37, 99, 235), Color.rgb(219, 39, 119), Color.rgb(5, 150, 105), Color.rgb(217, 119, 6),
            Color.rgb(124, 58, 237), Color.rgb(220, 38, 38), Color.rgb(13, 148, 136), Color.rgb(71, 85, 105))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(hues[Math.abs((code + "h").hashCode()) % hues.size]) }
        layoutParams = android.view.ViewGroup.LayoutParams(dp(c, size), dp(c, size))
        val id = "g:$code"; tag = id
        Avatars.get(c, id) { b -> if (b != null && tag == id) showPhoto(this, b) }
    }
    fun showPhoto(v: TextView, b: android.graphics.Bitmap) {
        v.text = ""
        v.background = androidx.core.graphics.drawable.RoundedBitmapDrawableFactory.create(v.resources, b).apply { isCircular = true; setAntiAlias(true) }
    }
    /** Vector icon (res/drawable/ic_*.xml), tinted. */
    fun icon(c: Context, res: Int, tint: Int = ON) = android.widget.ImageView(c).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint); scaleType = android.widget.ImageView.ScaleType.CENTER
    }
    /** 48 dp round touch target with a 24 dp icon. */
    fun iconButton(c: Context, res: Int, tint: Int = ON, f: (View) -> Unit) = icon(c, res, tint).apply {
        background = pressable(c, Color.TRANSPARENT, 24); isClickable = true; setOnClickListener { f(it) }
        layoutParams = android.widget.LinearLayout.LayoutParams(dp(c, 48), dp(c, 48))
    }

    fun badge(c: Context) = text(c, 11f, Color.WHITE, 700).apply {
        gravity = Gravity.CENTER; minWidth = dp(c, 20); setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 2))
        background = shape(c, FRIEND, 10); visibility = View.GONE
    }

    /** Draw behind the status and navigation bars (edge to edge, as Android 15 requires): dark bar icons in day mode, light at night
     *  (3-button bars and the gesture handle both follow it). */
    fun edgeToEdge(a: android.app.Activity) {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(a.window, false)
        a.window.statusBarColor = Color.TRANSPARENT; a.window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) a.window.isNavigationBarContrastEnforced = false
        androidx.core.view.WindowInsetsControllerCompat(a.window, a.window.decorView).apply {
            isAppearanceLightStatusBars = day; isAppearanceLightNavigationBars = day
        }
    }
    /**
     * Pad a view by the system bars (top and/or bottom; bottom also lifts it above the keyboard).
     * Views added later (screens are rebuilt) ask for the insets again when they attach.
     */
    fun insets(v: View, top: Boolean, bottom: Boolean) {
        val l = v.paddingLeft; val t = v.paddingTop; val r = v.paddingRight; val b = v.paddingBottom
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { view, ins ->
            val bars = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(l + 0, t + (if (top) bars.top else 0), r, b + (if (bottom) maxOf(bars.bottom, ime.bottom) else 0))
            ins
        }
        if (v.isAttachedToWindow) androidx.core.view.ViewCompat.requestApplyInsets(v)
        else v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { androidx.core.view.ViewCompat.requestApplyInsets(x) }
            override fun onViewDetachedFromWindow(x: View) {}
        })
    }

    /**
     * Modal bottom sheet (Material 3): rounded top, drag handle, title, then [content].
     * Returns the dialog; [tall] = 85 % of the screen (lists), else wraps its content.
     */
    /** Weather screen tabs: 14 days (table) | Graphs; switching keeps the same resort extras. */
    fun weatherTabs(a: android.app.Activity, graphs: Boolean): View = android.widget.LinearLayout(a).apply {
        setPadding(0, dp(a, 4), 0, dp(a, 8))
        for ((i, t) in listOf("📅  14 days", "📈  Graphs").withIndex()) addView(text(a, 14f, ON, 600).apply {
            val on = (i == 1) == graphs
            text = t; gravity = Gravity.CENTER; setPadding(dp(a, 16), dp(a, 8), dp(a, 16), dp(a, 8))
            background = shape(a, if (on) PRIMARY_C else SURFACE_HI, 18); setTextColor(if (on) ON_PRIMARY_C else ON)
            if (!on) setOnClickListener {
                a.startActivity(android.content.Intent(a, if (graphs) ForecastActivity::class.java else GraphsActivity::class.java).putExtras(a.intent))
                a.finish(); @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
            }
        }, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 0) marginEnd = dp(a, 8) })
    }

    fun sheet(a: android.app.Activity, title: String, content: View, tall: Boolean = false, onSearch: ((String) -> Unit)? = null): android.app.Dialog {
        val d = com.google.android.material.bottomsheet.BottomSheetDialog(a)
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // tap the handle or the title = close
            addView(com.google.android.material.bottomsheet.BottomSheetDragHandleView(a).apply { setOnClickListener { d.dismiss() } })
            val head = text(a, 22f, ON, 400).apply { text = title; setPadding(dp(a, 24), 0, dp(a, 24), dp(a, 16)); setOnClickListener { d.dismiss() } }
            if (onSearch == null) addView(head)
            else {
                // 🔍 at the top right opens a search bar under the title
                val f = field(a, "Search").apply { visibility = View.GONE; isSingleLine = true
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun afterTextChanged(e: android.text.Editable?) { onSearch(e?.toString()?.trim() ?: "") }
                        override fun beforeTextChanged(x: CharSequence?, b: Int, c: Int, e: Int) {}
                        override fun onTextChanged(x: CharSequence?, b: Int, c: Int, e: Int) {}
                    }) }
                addView(android.widget.LinearLayout(a).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(a, 12), 0)
                    addView(head, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                    addView(iconButton(a, R.drawable.ic_search) {
                        if (f.visibility == View.VISIBLE) { f.setText(""); f.visibility = View.GONE
                            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(f.windowToken, 0) }
                        else { f.visibility = View.VISIBLE; f.requestFocus()
                            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(f, 0) }
                    }.apply { (layoutParams as android.widget.LinearLayout.LayoutParams).bottomMargin = dp(a, 16) })
                }, android.widget.LinearLayout.LayoutParams(-1, -2))
                addView(f, android.widget.LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(a, 24), 0, dp(a, 24), dp(a, 12)) })
            }
            addView(content, android.widget.LinearLayout.LayoutParams(-1, if (tall) 0 else -2, 1f))
        }
        // keyboard: lift the content above it (the sheet itself already pads for the navigation bar)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(box) { v, ins ->
            val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            val nav = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(0, 0, 0, maxOf(0, ime - nav)); ins
        }
        val h = (a.resources.displayMetrics.heightPixels * 0.85).toInt()
        d.setContentView(box, android.view.ViewGroup.LayoutParams(-1, if (tall) h else -2))
        d.setOnShowListener { d.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightNavigationBars = day } }
        d.behavior.apply { skipCollapsed = true; state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED; if (!tall) maxHeight = h }
        return d
    }

    /**
     * Every prompt in the app's sheet style: optional message, optional [content] (fields), then buttons:
     * [neutral] (tonal, left), [cancel] (tonal) and [action] (filled, or red when [danger]).
     * [f] returns false to keep the sheet open (e.g. an empty field).
     */
    fun ask(a: android.app.Activity, title: String, msg: String?, action: String, danger: Boolean = false, content: View? = null,
            neutral: String? = null, onNeutral: () -> Unit = {}, cancel: String? = "Cancel", onCancel: () -> Unit = {}, f: () -> Boolean): android.app.Dialog {
        lateinit var d: android.app.Dialog
        var done = false
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(a, 24), 0, dp(a, 24), dp(a, 20))
            if (!msg.isNullOrBlank()) addView(text(a, 15f, MUTED).apply { text = msg; setLineSpacing(0f, 1.2f); setPadding(0, 0, 0, if (content != null) dp(a, 14) else 0) })
            if (content != null) addView(content, android.widget.LinearLayout.LayoutParams(-1, -2))
            addView(android.widget.LinearLayout(a).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL; setPadding(0, dp(a, 20), 0, 0)
                if (neutral != null) {
                    addView(button(a, neutral, 3) { done = true; d.dismiss(); onNeutral() })
                    addView(View(a), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
                }
                if (cancel != null) addView(button(a, cancel, 3) { d.dismiss() }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(a, 8) })
                addView(button(a, action, if (danger) 2 else 0) { if (f()) { done = true; d.dismiss() } },
                    android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(a, 8) })
            })
        }
        val field = content?.let { firstField(it) }
        // typing: a centred dialog that stays above the keyboard; otherwise a bottom sheet
        d = if (field != null) dialog(a, title, box) else sheet(a, title, box)
        d.setOnDismissListener { if (!done) onCancel() }
        if (field != null) {
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            field.requestFocus(); field.setSelection(field.text.length)
        }
        d.show(); return d
    }
    /** Material 3 basic dialog: centred, 28 dp corners, headline, then [content]; moves up when the keyboard opens. */
    fun dialog(a: android.app.Activity, title: String, content: View): android.app.Dialog {
        val d = android.app.Dialog(a, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = shape(a, SURFACE_HI, 28); setPadding(0, dp(a, 24), 0, 0)
            addView(text(a, 24f, ON, 400).apply { text = title; setPadding(dp(a, 24), 0, dp(a, 24), dp(a, 16)) })
            addView(content, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        d.setContentView(android.widget.ScrollView(a).apply { addView(box); isFillViewport = false })
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            val w = minOf(a.resources.displayMetrics.widthPixels - dp(a, 48), dp(a, 560))
            setLayout(w, -2); setGravity(Gravity.CENTER); setDimAmount(0.6f)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        return d
    }
    private fun firstField(v: View): EditText? = when (v) {
        is EditText -> v
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { firstField(v.getChildAt(it)) }
        else -> null
    }
    /** Yes/no prompt: message, Cancel and the action. */
    fun confirm(a: android.app.Activity, title: String, msg: String, action: String, danger: Boolean = false, f: () -> Unit) =
        ask(a, title, msg, action, danger) { f(); true }
    /** Menu as a sheet of rows (replaces popup menus). */
    fun menu(a: android.app.Activity, title: String, items: List<Pair<String, () -> Unit>>): android.app.Dialog {
        lateinit var d: android.app.Dialog
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(a, 12))
            for ((t, f) in items) addView(row(a, t, null).apply { minimumHeight = dp(a, 52); isClickable = true; setOnClickListener { d.dismiss(); f() } })
        }
        d = sheet(a, title, box); d.show(); return d
    }

    /** List row for sheets: optional leading view, title, subtitle, optional trailing text. */
    fun row(c: Context, title: String, sub: String?, lead: View? = null, trail: String? = null, selected: Boolean = false) =
        android.widget.LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(c, 24), dp(c, 12), dp(c, 20), dp(c, 12)); minimumHeight = dp(c, 64)
            background = pressable(c, if (selected) PRIMARY_C else Color.TRANSPARENT, 0)
            if (lead != null) addView(lead, android.widget.LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)).apply { marginEnd = dp(c, 16) })
            addView(android.widget.LinearLayout(c).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(text(c, 16f, if (selected) ON_PRIMARY_C else ON, 500).apply { text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                if (!sub.isNullOrBlank()) addView(text(c, 13f, MUTED).apply { text = sub; setPadding(0, dp(c, 3), 0, 0); maxLines = 2 })
            }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            if (trail != null) addView(text(c, 13f, MUTED, 500).apply { text = trail; setPadding(dp(c, 12), 0, 0, 0) })
        }

    /** Round tonal chip with a short text (country code, kind…). */
    fun chip(c: Context, t: String, bg: Int = SURFACE_TOP, fg: Int = ON) = text(c, 13f, fg, 600).apply {
        text = t; gravity = Gravity.CENTER; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
    }
}
