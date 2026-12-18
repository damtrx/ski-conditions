package app.snowslopedev

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.io.File

/** Saves the stack trace of a crash, so the next start can show it and the user can copy it to us. */
object CrashLog {
    private fun file(c: Context) = File(c.filesDir, "crash.txt")

    /** The Geek area's "Last crash" (with its version). A new version clears it: that crash is fixed or will show again. */
    fun last(c: Context): String? = File(c.filesDir, "last_crash.txt").takeIf { it.exists() }?.readText()
    fun clear(c: Context) { File(c.filesDir, "last_crash.txt").delete(); File(c.filesDir, "last_crash.vc").delete() }
    private fun clearIfOld(c: Context) {
        val vc = File(c.filesDir, "last_crash.vc").takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
        if (File(c.filesDir, "last_crash.txt").exists() && vc != BuildConfig.VERSION_CODE) clear(c)
    }

    fun install(c: Context) {
        val app = c.applicationContext
        try { clearIfOld(app) } catch (_: Exception) {}
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try { app.getSharedPreferences("geek", Context.MODE_PRIVATE).edit().putLong("crashes", app.getSharedPreferences("geek", Context.MODE_PRIVATE).getLong("crashes", 0) + 1)
                    .putLong("last_crash", System.currentTimeMillis()).commit() } catch (_: Exception) {}
            try {
                val head = "SnowSlope-DEV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · " + java.text.SimpleDateFormat("d MMM yyyy HH:mm", java.util.Locale.US).format(java.util.Date()) + "\n"
                File(app.filesDir, "last_crash.txt").writeText(head + android.util.Log.getStackTraceString(e).take(4000))
                File(app.filesDir, "last_crash.vc").writeText("${BuildConfig.VERSION_CODE}")
            } catch (_: Exception) {}
            try { file(app).writeText("SnowSlope-DEV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}\n" + android.util.Log.getStackTraceString(e)) } catch (_: Exception) {}
            prev?.uncaughtException(t, e)
        }
    }

    /** If the last run crashed, show the error once with a Copy button. */
    fun showIfAny(a: Activity) {
        val f = file(a); if (!f.exists()) return
        val txt = f.readText(); f.delete()
        val body = android.widget.ScrollView(a).apply {
            addView(Ui.text(a, 12f, Ui.MUTED).apply { text = txt.take(1500); typeface = android.graphics.Typeface.MONOSPACE })
        }
        Ui.ask(a, "The app crashed last time", "Sorry about that. You can copy the error now, or find it later in ⚙ Settings › About › Geek area (Last crash).", "Copy error", content = android.widget.FrameLayout(a).apply { addView(body, android.widget.FrameLayout.LayoutParams(-1, Ui.dp(a, 260))) }, cancel = "Close") {
            (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", txt))
            android.widget.Toast.makeText(a, "Copied. Paste it to Claude.", android.widget.Toast.LENGTH_LONG).show(); true
        }
    }
}
