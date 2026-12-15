package app.snowslopedev

import android.content.Context

/** GPS battery settings (Settings › GPS & battery): refresh level and "stop GPS while the phone is still". */
object Gps {
    data class Level(val name: String, val info: String, val normalMs: Long, val normalM: Float, val trackMs: Long, val trackM: Float)
    val LEVELS = listOf(
        Level("Battery saver", "Position every 10 s (6 s when tracking your day)", 10_000L, 25f, 6_000L, 10f),
        Level("Balanced", "Every 5 s (3 s when tracking your day)", 5_000L, 10f, 3_000L, 0f),
        Level("Precise", "Every 3 s (2 s when tracking)", 3_000L, 5f, 2_000L, 0f),
        Level("Maximum", "Every second: most accurate, most battery", 1_000L, 0f, 1_000L, 0f))
    private fun p(c: Context) = c.getSharedPreferences("gps", Context.MODE_PRIVATE)
    fun level(c: Context) = LEVELS[p(c).getInt("level", 1).coerceIn(0, LEVELS.size - 1)]
    fun levelIdx(c: Context) = p(c).getInt("level", 1).coerceIn(0, LEVELS.size - 1)
    fun setLevel(c: Context, i: Int) { p(c).edit().putInt("level", i).apply(); BridgeService.instance?.retrack() }
    fun motionOff(c: Context) = p(c).getBoolean("still_off", true)
    fun setMotionOff(c: Context, on: Boolean) { p(c).edit().putBoolean("still_off", on).apply(); BridgeService.instance?.retrack() }
}
