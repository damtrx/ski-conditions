package app.snowslopedev

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Home-screen widget: resort conditions (lifts, snow, top temperature, new snow), the next 3 days and unread chats.
 * The app saves a snapshot whenever it loads conditions; the widget refreshes weather itself about once an hour.
 */
class SnowWidget : AppWidgetProvider() {

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("widget", 0)

        /** Called by the app with fresh data. Null fields keep the previous value. */
        fun save(c: Context, resort: String? = null, lifts: String? = null, snowCm: Int? = null, topC: Double? = null, newCm: Int? = null,
                 days: List<Day>? = null, unread: Int? = null, top: Triple<Double, Double, Double?>? = null) {
            val e = prefs(c).edit()
            resort?.let { e.putString("resort", it) }; lifts?.let { e.putString("lifts", it) }
            snowCm?.let { e.putInt("snow", it) }; topC?.let { e.putFloat("top", it.toFloat()) }; newCm?.let { e.putInt("new", it) }
            unread?.let { e.putInt("unread", it) }
            top?.let { (la, lo, el) -> e.putString("pt", "$la,$lo,${el ?: ""}") }
            days?.let { d -> e.putString("days", JSONArray(d.take(3).map { JSONArray(listOf(it.date, it.code ?: -1, it.tMax ?: Double.NaN, it.snowCm ?: 0.0)) }).toString()) }
            if (resort != null || snowCm != null || topC != null || days != null) e.putLong("ts", System.currentTimeMillis())
            e.apply()
            refreshAll(c)
        }

        fun refreshAll(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            val ids = m.getAppWidgetIds(ComponentName(c, SnowWidget::class.java))
            if (ids.isNotEmpty()) for (id in ids) m.updateAppWidget(id, views(c))
        }

        private fun views(c: Context): RemoteViews {
            val p = prefs(c)
            val v = RemoteViews(c.packageName, R.layout.widget_conditions)
            v.setTextViewText(R.id.w_title, p.getString("resort", null) ?: "SnowSlope-DEV")
            val ts = p.getLong("ts", 0)
            v.setTextViewText(R.id.w_sub, if (ts == 0L) "Open the app once to pick a resort" else {
                val min = (System.currentTimeMillis() - ts) / 60000
                "Updated " + when { min < 2 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} d ago" }
            })
            v.setTextViewText(R.id.w_v0, p.getString("lifts", null) ?: "–")
            v.setTextViewText(R.id.w_v1, if (p.contains("snow")) "${p.getInt("snow", 0)} cm" else "–")
            v.setTextViewText(R.id.w_v2, if (p.contains("top")) "${p.getFloat("top", 0f).roundToInt()}°" else "–")
            v.setTextViewText(R.id.w_v3, if (p.contains("new")) "${p.getInt("new", 0)} cm" else "–")
            val dayIds = intArrayOf(R.id.w_d0, R.id.w_d1, R.id.w_d2)
            val days = try { JSONArray(p.getString("days", "[]")) } catch (e: Exception) { JSONArray() }
            val fmtIn = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US); val fmtOut = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault())
            for (i in 0..2) {
                val d = days.optJSONArray(i)
                if (d == null) { v.setTextViewText(dayIds[i], "–"); continue }
                val dow = try { fmtOut.format(fmtIn.parse(d.getString(0))!!) } catch (e: Exception) { d.getString(0) }
                val code = d.optInt(1, -1).takeIf { it >= 0 }
                val t = d.optDouble(2).takeIf { !it.isNaN() }?.let { " ${it.roundToInt()}°" } ?: ""
                val sn = d.optDouble(3, 0.0)
                v.setTextViewText(dayIds[i], "$dow ${Forecast.icon(code)}$t" + if (sn >= 0.5) "\n❄ ${sn.roundToInt()} cm" else "\nno snow")
            }
            val unread = p.getInt("unread", 0)
            v.setViewVisibility(R.id.w_chat, if (unread > 0) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.w_chat, "💬 " + if (unread > 9) "9+" else "$unread")
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 10, Intent(c, MainActivity::class.java), flags))
            v.setOnClickPendingIntent(R.id.w_days, PendingIntent.getActivity(c, 11, Intent(c, ForecastActivity::class.java), flags))
            v.setOnClickPendingIntent(R.id.w_chat, PendingIntent.getActivity(c, 12, Intent(c, ChatActivity::class.java), flags))
            return v
        }
    }

    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        for (id in ids) m.updateAppWidget(id, views(c))
        // background refresh of the weather at the resort's top (lift counts come from the app)
        val pt = prefs(c).getString("pt", null)?.split(",") ?: return
        val la = pt.getOrNull(0)?.toDoubleOrNull() ?: return; val lo = pt.getOrNull(1)?.toDoubleOrNull() ?: return
        val el = pt.getOrNull(2)?.toDoubleOrNull()
        if (System.currentTimeMillis() - prefs(c).getLong("ts", 0) < 30 * 60_000L) return
        val pending = goAsync()
        Thread {
            try {
                val w = try { OpenMeteo.weather(la, lo, el) } catch (e: Exception) { null }
                val d = try { Forecast.days(la, lo, el, 3) } catch (e: Exception) { null }
                if (w != null || d != null) save(c, snowCm = w?.snowDepthCm, topC = w?.tempC, newCm = w?.newSnow24hCm, days = d)
            } finally { pending.finish() }
        }.start()
    }
}
