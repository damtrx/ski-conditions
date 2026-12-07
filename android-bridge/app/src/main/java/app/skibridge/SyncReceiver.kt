package app.skibridge

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

/** Daily 8:00 reminder: one tap opens SkiBridge and shares today's conditions GPX to the Suunto app. */
class SyncReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) { schedule(ctx); return }
        if (!enabled(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Morning sync", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 2,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_SYNC, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val resort = SkiData.lastResort(ctx)?.name ?: "your resort"
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Sync today's conditions to Suunto")
            .setContentText("Tap to send $resort lifts, snow and weather to your watch.")
            .setContentIntent(open).setAutoCancel(true).build()
        try { nm.notify(NOTE_ID, n) } catch (_: SecurityException) {}
    }

    companion object {
        const val CHANNEL = "skibridge.sync"
        const val EXTRA_SYNC = "sync"
        const val NOTE_ID = 8
        private const val PREF = "sync"

        fun enabled(ctx: Context) = ctx.getSharedPreferences(PREF, 0).getBoolean("morning", true)
        fun setEnabled(ctx: Context, on: Boolean) { ctx.getSharedPreferences(PREF, 0).edit().putBoolean("morning", on).apply(); schedule(ctx) }

        /** Inexact daily alarm around 8:00 local time (no exact-alarm permission needed). */
        fun schedule(ctx: Context) {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, SyncReceiver::class.java).setAction("app.skibridge.MORNING"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.cancel(pi)
            if (!enabled(ctx)) return
            val c = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 8); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, c.timeInMillis, AlarmManager.INTERVAL_DAY, pi)
        }
    }
}
