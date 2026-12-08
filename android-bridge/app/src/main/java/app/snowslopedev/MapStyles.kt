package app.snowslopedev

import android.content.Context
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView

/** Base map: grey OpenStreetMap (no key) or Mapbox raster styles (needs the user's public token "pk.…"). */
object MapStyles {
    data class Style(val id: String, val title: String, val mapbox: String?)
    val ALL = listOf(
        Style("osm", "OpenStreetMap (grey)", null),
        Style("outdoors", "Mapbox Outdoors · terrain, contours", "mapbox/outdoors-v12"),
        Style("satellite", "Mapbox Satellite", "mapbox/satellite-streets-v12"),
        Style("light", "Mapbox Light", "mapbox/light-v11"),
        Style("dark", "Mapbox Dark", "mapbox/dark-v11"),
    )
    private fun prefs(c: Context) = c.getSharedPreferences("ui", 0)
    /** The user's own token if pasted in the app, else the one baked in by the build (CI variable MAPBOX_TOKEN). */
    fun token(c: Context): String? = prefs(c).getString("mapbox_token", null)?.takeIf { it.startsWith("pk.") }
        ?: BuildConfig.MAPBOX_TOKEN.takeIf { it.startsWith("pk.") }
    fun setToken(c: Context, t: String) = prefs(c).edit().putString("mapbox_token", t.trim()).apply()
    fun current(c: Context): Style = ALL.find { it.id == prefs(c).getString("map_style", "outdoors") }?.takeIf { it.mapbox == null || token(c) != null } ?: ALL[0]
    fun setCurrent(c: Context, id: String) = prefs(c).edit().putString("map_style", id).apply()

    private class Mapbox(style: String, private val token: String) :
        OnlineTileSourceBase("mapbox-" + style.substringAfter('/'), 0, 20, 512, "", arrayOf("https://api.mapbox.com/styles/v1/$style/tiles/512/"), "© Mapbox © OpenStreetMap") {
        override fun getTileURLString(i: Long) =
            baseUrl + MapTileIndex.getZoom(i) + "/" + MapTileIndex.getX(i) + "/" + MapTileIndex.getY(i) + "@2x?access_token=" + token
    }

    /** Apply the chosen style; OSM gets the calm grey filter so pistes stand out, Mapbox keeps its own colours. */
    fun apply(c: Context, map: MapView) {
        val s = current(c); val t = token(c)
        if (s.mapbox != null && t != null) {
            map.setTileSource(Mapbox(s.mapbox, t))
            map.overlayManager.tilesOverlay.setColorFilter(null)
        } else {
            map.setTileSource(TileSourceFactory.MAPNIK)
            map.overlayManager.tilesOverlay.setColorFilter(android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply {
                setSaturation(0.2f)
                postConcat(android.graphics.ColorMatrix(floatArrayOf(0.85f, 0f, 0f, 0f, 38f, 0f, 0.85f, 0f, 0f, 38f, 0f, 0f, 0.85f, 0f, 38f, 0f, 0f, 0f, 1f, 0f)))
            }))
        }
        map.invalidate()
    }
}
