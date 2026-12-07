package app.snowslopedev

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Self-update: every build puts version.json next to SnowSlope-DEV.apk in the public GitHub release "latest".
 * On start (at most every 6 h) and from the menu: newer version -> ask -> download -> Android's installer.
 */
object Updater {
    private const val BASE = "https://github.com/damtrx/ski-conditions/releases/download/latest/"
    private val io = Executors.newSingleThreadExecutor()

    private fun current(a: Activity): Long =
        if (Build.VERSION.SDK_INT >= 28) a.packageManager.getPackageInfo(a.packageName, 0).longVersionCode
        else @Suppress("DEPRECATION") a.packageManager.getPackageInfo(a.packageName, 0).versionCode.toLong()

    /** [manual] = from the menu: also says "up to date" / errors. */
    fun check(a: Activity, manual: Boolean = false) {
        val p = a.getSharedPreferences("ui", 0)
        if (!manual && System.currentTimeMillis() - p.getLong("updCheck", 0) < 6 * 3600_000L) return
        p.edit().putLong("updCheck", System.currentTimeMillis()).apply()
        io.execute {
            val j = try { JSONObject(Http.get(BASE + "version.json")) } catch (e: Exception) { null }
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (j == null) { if (manual) toast(a, "Couldn't check for updates"); return@runOnUiThread }
                val code = j.optLong("versionCode"); val name = j.optString("versionName")
                if (code <= current(a)) { if (manual) toast(a, "You have the latest version"); return@runOnUiThread }
                if (!manual && p.getLong("updSkip", 0) == code) return@runOnUiThread
                AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Update to $name?")
                    .setMessage(j.optString("notes").ifBlank { "A new version of SnowSlope-DEV is ready." } +
                        "\n\nIt downloads (about ${j.optLong("size") / 1_000_000} MB) and installs over this one. Your groups and settings stay.")
                    .setPositiveButton("Update") { _, _ -> download(a, BASE + j.optString("apk", "SnowSlope-DEV.apk"), name) }
                    .setNegativeButton("Later", null)
                    .setNeutralButton("Skip this version") { _, _ -> p.edit().putLong("updSkip", code).apply() }
                    .show()
            }
        }
    }

    private fun download(a: Activity, url: String, name: String) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            toast(a, "Allow SnowSlope-DEV to install updates, then tap Update again")
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            a.getSharedPreferences("ui", 0).edit().putLong("updCheck", 0).apply()   // ask again on return
            return
        }
        toast(a, "Downloading $name…")
        io.execute {
            val f = File(a.cacheDir, "update/SnowSlope-DEV.apk").apply { parentFile?.mkdirs(); delete() }
            val ok = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 20000; c.readTimeout = 60000
                c.inputStream.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                f.length() > 100_000
            } catch (e: Exception) { false }
            a.runOnUiThread {
                if (!ok) { toast(a, "Download failed. Try again later."); return@runOnUiThread }
                val uri = androidx.core.content.FileProvider.getUriForFile(a, a.packageName + ".files", f)
                a.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
    }

    private fun toast(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()
}
