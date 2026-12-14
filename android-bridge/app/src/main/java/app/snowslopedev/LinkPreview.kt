package app.snowslopedev

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Link previews for chat messages: page title, description and picture (Open Graph tags), cached for the session. */
object LinkPreview {
    data class Preview(val url: String, val title: String, val desc: String, val site: String, val image: Bitmap?)
    private val cache = ConcurrentHashMap<String, Preview>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val URL_RE = Regex("""https?://[^\s<>"]+""")

    fun firstUrl(text: String): String? = URL_RE.find(text)?.value?.trimEnd('.', ',', ')', '!', '?')

    fun get(url: String, done: (Preview?) -> Unit) {
        cache[url]?.let { done(it); return }
        if (url in failed) { done(null); return }
        pool.execute {
            val p = try { load(url) } catch (e: Exception) { null }
            if (p != null) cache[url] = p else failed += url
            main.post { done(p) }
        }
    }

    private fun open(u: String): HttpURLConnection = (URL(u).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 8000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) SnowSlope-DEV link preview")
    }

    private fun load(url: String): Preview? {
        val c = open(url)
        if (c.contentType?.startsWith("text/html") != true) { c.disconnect(); return null }
        val html = c.inputStream.use { s -> val b = ByteArray(256 * 1024); var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
            String(b, 0, n, Charsets.UTF_8) }
        fun meta(vararg keys: String): String? {
            for (k in keys) {
                Regex("""<meta[^>]+(?:property|name)=["']$k["'][^>]*content=["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(html)?.let { return unescape(it.groupValues[1]) }
                Regex("""<meta[^>]+content=["']([^"']*)["'][^>]*(?:property|name)=["']$k["']""", RegexOption.IGNORE_CASE).find(html)?.let { return unescape(it.groupValues[1]) }
            }
            return null
        }
        val title = meta("og:title", "twitter:title") ?: Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.trim()?.let { unescape(it) } ?: return null
        val desc = meta("og:description", "twitter:description", "description") ?: ""
        val site = meta("og:site_name") ?: (try { URL(url).host.removePrefix("www.") } catch (e: Exception) { "" })
        val img = meta("og:image", "twitter:image")?.let { i -> try { bitmap(URL(URL(url), i).toString()) } catch (e: Exception) { null } }
        return Preview(url, title.take(120), desc.take(200), site, img)
    }

    private fun bitmap(u: String): Bitmap? {
        val bytes = open(u).inputStream.use { it.readBytes() }
        if (bytes.size > 4 * 1024 * 1024) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1; while (o.outWidth / (s * 2) >= 480) s *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&#x27;", "'")
}
