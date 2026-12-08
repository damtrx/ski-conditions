package app.snowslopedev

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Turn-by-turn: instructions for road steps and piste steps, and the voice. */
object Nav {
    /** A navigation step: where it is, the banner text, the arrow, and what to say. */
    data class Turn(val lat: Double, val lon: Double, val text: String, val arrow: String, val say: String, val road: Boolean)

    private fun dir(mod: String) = when (mod) {
        "left" -> "left"; "right" -> "right"; "slight left" -> "slightly left"; "slight right" -> "slightly right"
        "sharp left" -> "sharp left"; "sharp right" -> "sharp right"; "uturn" -> "around"; else -> ""
    }
    private fun arrow(mod: String) = when (mod) {
        "left" -> "⬅"; "right" -> "➡"; "slight left" -> "↖"; "slight right" -> "↗"; "sharp left" -> "↙"; "sharp right" -> "↘"; "uturn" -> "↩"; else -> "⬆"
    }

    /** Road steps (OSRM) into turns; the first "depart" is skipped once you're moving. */
    fun fromRoad(steps: List<RoadRoute.Step>): List<Turn> = steps.mapNotNull { s ->
        val onto = if (s.name.isNotBlank()) " onto ${s.name}" else ""
        when (s.type) {
            "depart" -> Turn(s.lat, s.lon, "Head off" + (if (s.name.isNotBlank()) " on ${s.name}" else ""), "⬆", "Start" + (if (s.name.isNotBlank()) " on ${s.name}" else ""), true)
            "arrive" -> Turn(s.lat, s.lon, "Arrive at the slopes", "🏁", "You have arrived", true)
            "roundabout", "rotary", "roundabout turn" ->
                Turn(s.lat, s.lon, "Roundabout: exit ${s.exit}$onto", "⟳", "At the roundabout, take exit ${s.exit}$onto", true)
            "new name", "continue" -> if (s.modifier in setOf("left", "right", "sharp left", "sharp right", "uturn"))
                Turn(s.lat, s.lon, "Turn ${dir(s.modifier)}$onto", arrow(s.modifier), "Turn ${dir(s.modifier)}$onto", true) else null
            "fork" -> Turn(s.lat, s.lon, "Keep ${dir(s.modifier).ifBlank { "straight" }}$onto", arrow(s.modifier), "Keep ${dir(s.modifier).ifBlank { "straight" }}$onto", true)
            "merge" -> Turn(s.lat, s.lon, "Merge$onto", arrow(s.modifier), "Merge$onto", true)
            "on ramp", "off ramp" -> Turn(s.lat, s.lon, "Take the ramp$onto", arrow(s.modifier), "Take the ramp$onto", true)
            "end of road" -> Turn(s.lat, s.lon, "Turn ${dir(s.modifier)}$onto", arrow(s.modifier), "At the end of the road, turn ${dir(s.modifier)}$onto", true)
            else -> if (s.modifier.isBlank() || s.modifier == "straight") null
                    else Turn(s.lat, s.lon, "Turn ${dir(s.modifier)}$onto", arrow(s.modifier), "Turn ${dir(s.modifier)}$onto", true)
        }
    }

    /** Piste route: one turn at the start of every lift and run. */
    fun fromPistes(route: List<Element>, target: Element): List<Turn> = route.map { e ->
        val n = e.name.takeUnless { it == "LIFT" || it == "RUN" }
        if (e.isLift) Turn(e.lat[0], e.lon[0], "Take the lift" + (n?.let { " $it" } ?: ""), "🚡", "Take the lift" + (n?.let { " $it" } ?: ""), false)
        else Turn(e.lat[0], e.lon[0], "Ski down" + (n?.let { " $it" } ?: "") + (if (e.kind.isNotBlank()) " (${e.kind})" else ""), "⛷", "Ski down" + (n?.let { " $it" } ?: ""), false)
    } + Turn(target.lat.last(), target.lon.last(), "Arrive: ${target.name}", "🏁", "You have arrived", false)

    fun distText(m: Double) = when { m >= 1000 -> "%.1f km".format(m / 1000); m >= 100 -> "${(m / 50).toInt() * 50} m"; else -> "${(m / 10).toInt() * 10} m" }
    private fun distSay(m: Double) = when { m >= 1000 -> "%.1f kilometres".format(Locale.US, m / 1000); else -> "${(m / 50).toInt().coerceAtLeast(1) * 50} metres" }
    fun sayIn(m: Double, t: Turn) = "In ${distSay(m)}, ${t.say.replaceFirstChar { it.lowercase() }}"

    // ---- voice ----
    private var tts: TextToSpeech? = null; private var ready = false
    fun voiceOn(c: Context) = c.getSharedPreferences("ui", 0).getBoolean("nav_voice", true)
    fun setVoice(c: Context, on: Boolean) = c.getSharedPreferences("ui", 0).edit().putBoolean("nav_voice", on).apply()
    fun startVoice(c: Context) {
        if (tts != null) return
        tts = TextToSpeech(c.applicationContext) { st -> ready = st == TextToSpeech.SUCCESS; if (ready) tts?.language = Locale.UK }
    }
    fun say(c: Context, text: String) { if (ready && voiceOn(c)) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav") }
    fun stopVoice() { tts?.shutdown(); tts = null; ready = false }
}
