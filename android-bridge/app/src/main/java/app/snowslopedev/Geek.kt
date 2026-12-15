package app.snowslopedev

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/** "Geek area" (About): cheap counters kept in memory and saved every 25 updates, plus a device / app snapshot. */
object Geek {
    private val mem = ConcurrentHashMap<String, Long>()
    private var app: Context? = null
    private fun p(c: Context) = c.getSharedPreferences("geek", Context.MODE_PRIVATE)
    fun init(c: Context) { if (app == null) { app = c.applicationContext; if (!p(c).contains("since")) p(c).edit().putLong("since", System.currentTimeMillis()).apply() } }
    /** Add [n] to a counter (no disk write most of the time). */
    fun count(key: String, n: Long = 1) {
        val c = app ?: return
        val v = mem.merge(key, n) { a, b -> a + b } ?: n
        if (v >= 25 || key == "crashes" || key == "starts") flush(c)
    }
    fun flush(c: Context) {
        val e = p(c).edit()
        for (k in mem.keys.toList()) { val v = mem.remove(k) ?: continue; e.putLong(k, p(c).getLong(k, 0) + v) }
        e.apply()
    }
    fun get(c: Context, key: String) = p(c).getLong(key, 0) + (mem[key] ?: 0)
    fun reset(c: Context) { mem.clear(); p(c).edit().clear().putLong("since", System.currentTimeMillis()).apply() }
    fun since(c: Context) = p(c).getLong("since", System.currentTimeMillis())
}
