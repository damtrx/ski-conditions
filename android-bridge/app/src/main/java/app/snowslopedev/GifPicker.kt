package app.snowslopedev

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONObject
import java.util.concurrent.Executors

/** WhatsApp-style GIF picker: online GIFs from KLIPY (free API, key from the CI variable KLIPY_KEY), search + category chips, 3-column grid.
 *  Picking one calls [onPick] with the GIF URL (sent as a link: nothing is uploaded). */
object GifPicker {
    private val io = Executors.newFixedThreadPool(4)
    private val CATS = listOf("Trending", "Hi", "Haha", "Love", "Sad", "Yes", "No", "Wow", "Thanks", "Ski", "Snow", "Party")

    fun show(a: Activity, onPick: (String) -> Unit) {
        val key = BuildConfig.KLIPY_KEY
        if (key.isBlank()) { Ui.ask(a, "GIFs not set up yet", "The GIF library needs a free KLIPY key in the app build. Until then, pick a GIF from your gallery.", "OK", cancel = null) { true }; return }
        val dp = a.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        lateinit var d: android.app.Dialog
        val grid = android.widget.GridLayout(a).apply { columnCount = 3; setPadding(px(8), 0, px(8), px(8)) }
        val status = Ui.text(a, 13f, Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, px(16), 0, px(16)) }
        val cell = (a.resources.displayMetrics.widthPixels - px(16)) / 3
        var gen = 0
        fun load(q: String) {
            val my = ++gen
            grid.removeAllViews(); status.text = "Loading…"; status.visibility = View.VISIBLE
            val cid = (Chat.uid() ?: "x").hashCode().toString()
            val url = if (q.isBlank()) "https://api.klipy.com/api/v1/$key/gifs/trending?per_page=36&customer_id=$cid&rating=pg-13"
                else "https://api.klipy.com/api/v1/$key/gifs/search?per_page=36&customer_id=$cid&rating=pg-13&q=" + java.net.URLEncoder.encode(q, "UTF-8")
            io.execute {
                val items = try {
                    val arr = JSONObject(Http.get(url)).getJSONObject("data").getJSONArray("data")
                    (0 until arr.length()).mapNotNull { i -> val o = arr.getJSONObject(i)
                        val prev = gif(o, listOf("xs", "sm", "md")) ?: return@mapNotNull null
                        prev to (gif(o, listOf("md", "sm", "hd")) ?: prev) }
                } catch (e: Exception) { null }
                a.runOnUiThread {
                    if (my != gen) return@runOnUiThread
                    if (items == null) { status.text = "Couldn't load GIFs. Check the internet."; return@runOnUiThread }
                    status.text = "No GIFs found"; status.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                    for ((prev, full) in items) {
                        val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Ui.SURFACE_HI)
                            setOnClickListener { d.dismiss(); onPick(full) } }
                        grid.addView(iv, android.widget.GridLayout.LayoutParams().apply { width = cell - px(4); height = cell - px(4); setMargins(px(2), px(2), px(2), px(2)) })
                        io.execute {
                            val b = try { java.net.URL(prev).openStream().use { it.readBytes() } } catch (e: Exception) { null } ?: return@execute
                            a.runOnUiThread {
                                if (my != gen) return@runOnUiThread
                                try {
                                    if (android.os.Build.VERSION.SDK_INT >= 28) {
                                        val dr = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(b)))
                                        iv.setImageDrawable(dr); (dr as? android.graphics.drawable.AnimatedImageDrawable)?.start()
                                    } else iv.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size))
                                } catch (e: Exception) {}
                            }
                        }
                    }
                }
            }
        }
        val search = Ui.field(a, "Search GIFs").apply { isSingleLine = true }
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { h.removeCallbacksAndMessages(null); h.postDelayed({ load(e?.toString()?.trim() ?: "") }, 450) }
            override fun beforeTextChanged(x: CharSequence?, b: Int, c: Int, e: Int) {}
            override fun onTextChanged(x: CharSequence?, b: Int, c: Int, e: Int) {}
        })
        val chips = LinearLayout(a).apply {
            setPadding(px(16), 0, px(16), px(8))
            for (c in CATS) addView(Ui.chip(a, c).apply { isClickable = true
                setOnClickListener { search.setText(if (c == "Trending") "" else c); h.removeCallbacksAndMessages(null); load(if (c == "Trending") "" else c) } },
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
        }
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), 0, px(16), px(8)) })
            addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            addView(android.widget.ScrollView(a).apply { addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(status, -1, -2); addView(grid) }) },
                LinearLayout.LayoutParams(-1, 0, 1f))
            addView(Ui.text(a, 10f, Ui.MUTED).apply { text = "Powered by KLIPY"; gravity = Gravity.END; setPadding(0, px(2), px(16), px(4)) })
        }
        d = Ui.sheet(a, "GIFs", content, tall = true); d.show()
        load("")
    }

    /** URL of the first available size's GIF in a KLIPY item (file.<size>.gif.url). */
    private fun gif(o: JSONObject, sizes: List<String>): String? {
        val f = o.optJSONObject("file") ?: o.optJSONObject("files") ?: return null
        for (s in sizes) f.optJSONObject(s)?.optJSONObject("gif")?.optString("url")?.takeIf { it.startsWith("http") }?.let { return it }
        return null
    }
}
