package app.snowslopedev

import android.content.Context
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView

/** Base map: grey OpenStreetMap (no key) or Mapbox raster styles (needs the user's public token "pk.…"). */
object MapStyles {
    /**
     * [mapbox] = Mapbox style id (needs the build's token), else OpenStreetMap tiles recoloured with [filter].
     * [swatch] = land, water, accent colours for the picker preview. [style3d] = Mapbox style for the 3D map.
     */
    data class Style(val id: String, val title: String, val sub: String, val mapbox: String?, val filter: String?, val swatch: IntArray, val style3d: String = "mapbox/outdoors-v12")
    private fun c(hex: String) = android.graphics.Color.parseColor(hex)
    val ALL = listOf(
        Style("osm", "Soft grey", "Calm, pistes stand out", null, "grey", intArrayOf(c("#D9D9D6"), c("#B9C4CC"), c("#9AA19A"))),
        Style("osm-classic", "Classic", "OpenStreetMap colours", null, null, intArrayOf(c("#F2EFE9"), c("#AAD3DF"), c("#ADD19E"))),
        Style("osm-night", "Night", "Dark map, easy on the eyes", null, "night", intArrayOf(c("#1E232B"), c("#2C3B4C"), c("#3A4250")), "mapbox/dark-v11"),
        Style("osm-snow", "Snow", "Bright white, high contrast", null, "snow", intArrayOf(c("#FAFBFC"), c("#DCE6EE"), c("#C9CFD6")), "mapbox/light-v11"),
        Style("osm-warm", "Warm", "Sepia, old-map look", null, "warm", intArrayOf(c("#EDE0C8"), c("#C9BFA6"), c("#B8A27A"))),
        Style("outdoors", "Outdoors", "Terrain shading, contours", "mapbox/outdoors-v12", null, intArrayOf(c("#E8E4D8"), c("#75CFF0"), c("#C5DDB0"))),
        Style("streets", "Streets", "Roads and places", "mapbox/streets-v12", null, intArrayOf(c("#F4F3F0"), c("#8CC9F0"), c("#FFD27A")), "mapbox/streets-v12"),
        Style("light", "Light", "Minimal light grey", "mapbox/light-v11", null, intArrayOf(c("#F4F4F4"), c("#D6DEE3"), c("#E2E2E2")), "mapbox/light-v11"),
        Style("dark", "Dark", "Minimal dark", "mapbox/dark-v11", null, intArrayOf(c("#343332"), c("#191A1A"), c("#4A4A48")), "mapbox/dark-v11"),
        Style("satellite", "Satellite", "Photo with labels", "mapbox/satellite-streets-v12", null, intArrayOf(c("#5B6B4A"), c("#2E4057"), c("#E8E8E8")), "mapbox/satellite-streets-v12"),
        Style("satellite-plain", "Satellite plain", "Photo only", "mapbox/satellite-v9", null, intArrayOf(c("#6B7558"), c("#30455A"), c("#D9D6CC")), "mapbox/satellite-v9"),
        Style("nav-night", "Navigation night", "Dark blue, bright roads", "mapbox/navigation-night-v1", null, intArrayOf(c("#1C2A3C"), c("#0F1826"), c("#6F8AB0")), "mapbox/navigation-night-v1"),
    )
    /** Styles the user can pick (Mapbox ones only when the build has a token). */
    fun available(c: Context) = ALL.filter { it.mapbox == null || token(c) != null }
    private fun prefs(c: Context) = c.getSharedPreferences("ui", 0)
    /** Baked in by the build (CI variable MAPBOX_TOKEN); there is no token setting in the app. */
    fun token(@Suppress("UNUSED_PARAMETER") c: Context): String? = BuildConfig.MAPBOX_TOKEN.takeIf { it.startsWith("pk.") }
    /** The map follows night mode: a light style becomes a dark one (Mapbox dark with a token, else the OSM night filter). */
    fun current(c: Context): Style {
        val s = chosen(c)
        if (Ui.day || s.id in setOf("osm-night", "dark", "nav-night", "satellite", "satellite-plain")) return s
        return ALL.find { it.id == "dark" }?.takeIf { s.mapbox != null && token(c) != null } ?: ALL.first { it.id == "osm-night" }
    }
    fun chosen(c: Context): Style = ALL.find { it.id == prefs(c).getString("map_style", "outdoors") }?.takeIf { it.mapbox == null || token(c) != null } ?: ALL[0]
    fun setCurrent(c: Context, id: String) = prefs(c).edit().putString("map_style", id).apply()

    private class Mapbox(style: String, private val token: String) :
        OnlineTileSourceBase("mapbox-" + style.substringAfter('/'), 0, 20, 512, "", arrayOf("https://api.mapbox.com/styles/v1/$style/tiles/512/"), "© Mapbox © OpenStreetMap") {
        override fun getTileURLString(i: Long) =
            baseUrl + MapTileIndex.getZoom(i) + "/" + MapTileIndex.getX(i) + "/" + MapTileIndex.getY(i) + "@2x?access_token=" + token
    }

    /** Apply the chosen style; OSM tiles get the style's colour filter, Mapbox keeps its own colours. */
    /** Set when Mapbox refused a test tile (limit reached, token blocked): OpenStreetMap for the rest of this session. */
    @Volatile private var refused = false
    @Volatile var lastCheck = "not checked"
    fun apply(c: Context, map: MapView) {
        val s = current(c); val t = token(c)
        if (s.mapbox != null && t != null && !refused) {
            map.setTileSource(Mapbox(s.mapbox, t))
            map.overlayManager.tilesOverlay.setColorFilter(null)
            probe(c.applicationContext, map, s.mapbox, t)
        } else {
            map.setTileSource(TileSourceFactory.MAPNIK)
            map.overlayManager.tilesOverlay.setColorFilter(filter(s.filter))
        }
        map.invalidate()
    }
    /** One test tile, so a grey grid gets a reason: HTTP 401/403 = token refused, 429 = too many requests / free limit used up. */
    private fun probe(c: Context, map: MapView, style: String, token: String) = Thread {
        val code = try {
            val u = java.net.URL("https://api.mapbox.com/styles/v1/$style/tiles/512/10/580/380@2x?access_token=$token")
            (u.openConnection() as java.net.HttpURLConnection).run { connectTimeout = 8000; readTimeout = 8000; val r = responseCode; disconnect(); r }
        } catch (e: Exception) { -1 }
        val why = when (code) { 200 -> "OK"; -1 -> "no connection"; 401, 403 -> "token refused"; 402 -> "billing needed"; 429 -> "rate or free limit reached"; else -> "error" }
        lastCheck = "Mapbox tiles: HTTP $code ($why)"
        if (code in setOf(401, 402, 403, 429)) {
            refused = true
            map.post {
                apply(c, map)
                android.widget.Toast.makeText(c, "Mapbox map not available ($why, HTTP $code). Showing OpenStreetMap instead.", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }.start()

    private fun filter(kind: String?): android.graphics.ColorFilter? {
        val m = android.graphics.ColorMatrix()
        when (kind) {
            "grey" -> { m.setSaturation(0.2f); m.postConcat(android.graphics.ColorMatrix(floatArrayOf(0.85f, 0f, 0f, 0f, 38f, 0f, 0.85f, 0f, 0f, 38f, 0f, 0f, 0.85f, 0f, 38f, 0f, 0f, 0f, 1f, 0f))) }
            // invert brightness, keep a hint of colour, then a cool blue tint
            "night" -> { m.setSaturation(0.25f); m.postConcat(android.graphics.ColorMatrix(floatArrayOf(-0.78f, 0f, 0f, 0f, 222f, 0f, -0.76f, 0f, 0f, 224f, 0f, 0f, -0.72f, 0f, 232f, 0f, 0f, 0f, 1f, 0f))) }
            "snow" -> { m.setSaturation(0.05f); m.postConcat(android.graphics.ColorMatrix(floatArrayOf(0.6f, 0f, 0f, 0f, 105f, 0f, 0.6f, 0f, 0f, 107f, 0f, 0f, 0.6f, 0f, 110f, 0f, 0f, 0f, 1f, 0f))) }
            "warm" -> { m.setSaturation(0f); m.postConcat(android.graphics.ColorMatrix(floatArrayOf(0.95f, 0f, 0f, 0f, 30f, 0f, 0.85f, 0f, 0f, 22f, 0f, 0f, 0.68f, 0f, 10f, 0f, 0f, 0f, 1f, 0f))) }
            else -> return null
        }
        return android.graphics.ColorMatrixColorFilter(m)
    }
}
