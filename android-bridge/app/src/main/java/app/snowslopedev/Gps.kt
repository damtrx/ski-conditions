package app.snowslopedev

import android.content.Context

/** GPS battery settings (Settings › GPS & battery): refresh level and "stop GPS while the phone is still". */
object Gps {
    data class Level(val name: String, val info: String, val normalMs: Long, val normalM: Float, val trackMs: Long, val trackM: Float)
    private fun p(c: Context) = c.getSharedPreferences("gps", Context.MODE_PRIVATE)
    /** Seconds between positions, 1-60 (default 5). Day tracking uses ~60% of it (at least 1 s). */
    fun secs(c: Context) = p(c).getInt("secs", 5).coerceIn(1, 60)
    fun setSecs(c: Context, s: Int) { p(c).edit().putInt("secs", s.coerceIn(1, 60)).apply(); BridgeService.instance?.retrack() }
    fun describe(s: Int) = when { s <= 2 -> "Most accurate, most battery"; s <= 5 -> "Balanced"; s <= 15 -> "Saves battery"; else -> "Longest battery, rough position" }
    fun level(c: Context): Level { val s = secs(c); val t = maxOf(1, (s * 0.6).toInt())
        return Level("Every $s s", describe(s), s * 1000L, minOf(s * 2f, 50f), t * 1000L, if (t <= 3) 0f else minOf(t * 2f, 30f)) }
    fun motionOff(c: Context) = p(c).getBoolean("still_off", true)
    fun setMotionOff(c: Context, on: Boolean) { p(c).edit().putBoolean("still_off", on).apply(); BridgeService.instance?.retrack() }
}
