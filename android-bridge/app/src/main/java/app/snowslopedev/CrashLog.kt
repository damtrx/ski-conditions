package app.snowslopedev

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.io.File

/** Saves the stack trace of a crash, so the next start can show it and the user can copy it to us. */
object CrashLog {
    private fun file(c: Context) = File(c.filesDir, "crash.txt")

    fun install(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try { file(app).writeText("SnowSlope-DEV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}\n" + android.util.Log.getStackTraceString(e)) } catch (_: Exception) {}
            prev?.uncaughtException(t, e)
        }
    }

    /** If the last run crashed, show the error once with a Copy button. */
    fun showIfAny(a: Activity) {
        val f = file(a); if (!f.exists()) return
        val txt = f.readText(); f.delete()
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("The app crashed last time")
            .setMessage(txt.take(1500))
            .setPositiveButton("Copy error") { _, _ ->
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", txt))
                android.widget.Toast.makeText(a, "Copied. Paste it to Claude.", android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Close", null).show()
    }
}
