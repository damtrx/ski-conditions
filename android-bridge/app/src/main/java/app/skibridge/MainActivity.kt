package app.skibridge

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var text: TextView

    private val perms: Array<String> get() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_ADVERTISE; p += Manifest.permission.BLUETOOTH_CONNECT }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        text = TextView(this).apply { textSize = 16f; setPadding(0, pad, 0, pad) }
        val start = Button(this).apply { text = "Start bridge"; setOnClickListener { startBridge() } }
        val stop = Button(this).apply { text = "Stop"; setOnClickListener { BridgeService.stop(this@MainActivity) } }
        val hint = TextView(this).apply {
            textSize = 13f
            text = "Start this before you ski. Then add the Ski Conditions app to your ski sport mode on the watch. " +
                "Data: OpenStreetMap (lifts/runs), Open-Meteo (weather, modelled snow), Liftie (lift status where available)."
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP; setPadding(pad, pad * 2, pad, pad)
            addView(start); addView(stop); addView(text); addView(hint)
        })
    }

    override fun onResume() {
        super.onResume()
        text.text = BridgeService.lastText
        BridgeService.listener = { s -> runOnUiThread { text.text = s } }
    }

    override fun onPause() { BridgeService.listener = null; super.onPause() }

    private fun startBridge() {
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        else BridgeService.start(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val needed = perms.filter { it != Manifest.permission.POST_NOTIFICATIONS && it != Manifest.permission.ACCESS_COARSE_LOCATION }
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) BridgeService.start(this)
        else text.text = "SkiBridge needs location and Bluetooth permissions."
    }
}
