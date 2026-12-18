package app.snowslopedev

import android.content.Context
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView

/** Base map: free tiles only (no account or key): OpenTopoMap, OpenStreetMap (recoloured) and Esri satellite, like the 3D map. */
object MapStyles {
    /**
     * [src] = tile source (topo, satellite), else OpenStreetMap tiles recoloured with [filter].
     * [swatch] = land, water, accent colours for the picker preview.
     */
    data class Style(val id: String, val title: String, val sub: String, val src: String?, val filter: String?, val swatch: IntArray)
    private fun c(hex: String) = android.graphics.Color.parseColor(hex)
    val ALL = listOf(
        Style("topo", "Topo", "Contours and terrain (OpenTopoMap)", "topo", null, intArrayOf(c("#E8E4D8"), c("#9CC8E8"), c("#B5D29A"))),
        Style("satellite", "Satellite", "Photo (Esri World Imagery)", "satellite", null, intArrayOf(c("#5B6B4A"), c("#2E4057"), c("#E8E8E8"))),
        Style("osm", "Soft grey", "Calm, pistes stand out", null, "grey", intArrayOf(c("#D9D9D6"), c("#B9C4CC"), c("#9AA19A"))),
        Style("osm-classic", "Streets", "OpenStreetMap colours", null, null, intArrayOf(c("#F2EFE9"), c("#AAD3DF"), c("#ADD19E"))),
        Style("osm-night", "Night", "Dark map, easy on the eyes", null, "night", intArrayOf(c("#1E232B"), c("#2C3B4C"), c("#3A4250"))),
        Style("osm-snow", "Snow", "Bright white, high contrast", null, "snow", intArrayOf(c("#FAFBFC"), c("#DCE6EE"), c("#C9CFD6"))),
        Style("osm-warm", "Warm", "Sepia, old-map look", null, "warm", intArrayOf(c("#EDE0C8"), c("#C9BFA6"), c("#B8A27A"))),
    )
    fun available(@Suppress("UNUSED_PARAMETER") c: Context) = ALL
    private fun prefs(c: Context) = c.getSharedPreferences("ui", 0)
    /** The map follows night mode: light styles become the dark OSM one (satellite stays). */
    fun current(c: Context): Style {
        val s = chosen(c)
        if (Ui.day || s.id in setOf("osm-night", "satellite")) return s
        return ALL.first { it.id == "osm-night" }
    }
    /** Old Mapbox choices (outdoors, streets…) fall back to Topo. */
    fun chosen(c: Context): Style = ALL.find { it.id == prefs(c).getString("map_style", "topo") } ?: ALL[0]
    fun setCurrent(c: Context, id: String) = prefs(c).edit().putString("map_style", id).apply()
    @Volatile var lastCheck = "free tiles (no account)"

    internal val TOPO = org.osmdroid.tileprovider.tilesource.XYTileSource("OpenTopoMap", 0, 17, 256, ".png",
        arrayOf("https://a.tile.opentopomap.org/", "https://b.tile.opentopomap.org/", "https://c.tile.opentopomap.org/"), "© OpenStreetMap contributors, SRTM · © OpenTopoMap (CC-BY-SA)")
    /** Esri tiles are z/y/x. */
    internal val SAT = object : OnlineTileSourceBase("EsriWorldImagery", 0, 18, 256, "", arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"), "Imagery © Esri, Maxar, Earthstar Geographics") {
        override fun getTileURLString(i: Long) = baseUrl + MapTileIndex.getZoom(i) + "/" + MapTileIndex.getY(i) + "/" + MapTileIndex.getX(i)
    }

    /** Apply the chosen style; OSM tiles get the style's colour filter. */
    fun apply(@Suppress("UNUSED_PARAMETER") c: Context, map: MapView) {
        val s = current(c)
        when (s.src) {
            "topo" -> { map.setTileSource(TOPO); map.overlayManager.tilesOverlay.setColorFilter(null) }
            "satellite" -> { map.setTileSource(SAT); map.overlayManager.tilesOverlay.setColorFilter(null) }
            else -> { map.setTileSource(TileSourceFactory.MAPNIK); map.overlayManager.tilesOverlay.setColorFilter(filter(s.filter)) }
        }
        map.invalidate()
    }
    /** Who draws the map, for the picker. */
    fun provider(s: Style) = when (s.src) { "topo" -> "OpenTopoMap"; "satellite" -> "Esri World Imagery"; else -> "OpenStreetMap" + if (s.filter != null) " · recoloured" else "" }
    /** One real tile of the given spot for the picker preview (zoom 13). */
    fun previewUrl(s: Style, lat: Double, lon: Double, z: Int = 13): String {
        val n = 1 shl z
        val x = ((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
        val r = Math.toRadians(lat)
        val y = ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n).toInt().coerceIn(0, n - 1)
        return when (s.src) {
            "topo" -> "https://a.tile.opentopomap.org/$z/$x/$y.png"
            "satellite" -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
            else -> "https://tile.openstreetmap.org/$z/$x/$y.png"
        }
    }
    fun colorFilter(s: Style) = filter(s.filter)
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
