package app.snowslopedev

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.location.Location
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/** You on the map, Google Maps style: blue dot with a white ring, a pale circle for the GPS accuracy, a cone for the direction you face. */
class MyLocation(private val density: Float) : Overlay() {
    var fix: Location? = null
    /** Degrees from north, NaN = unknown. */
    var heading = Float.NaN
    var name = ""
    var status = ""
    var onTap: (() -> Unit)? = null
    private var lastX = Float.NaN; private var lastY = Float.NaN

    private val blue = Color.rgb(66, 133, 244)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue; alpha = 38 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue; alpha = 110; style = Paint.Style.STROKE; strokeWidth = density * 1.2f }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(density * 2.5f, 0f, density * 0.8f, Color.argb(90, 0, 0, 0)) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cone = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pt = android.graphics.Point()

    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val l = fix ?: return
        val pr = mv.projection
        pr.toPixels(GeoPoint(l.latitude, l.longitude), pt)
        val x = pt.x.toFloat(); val y = pt.y.toFloat()
        // accuracy circle (metres -> pixels at this latitude and zoom)
        if (l.hasAccuracy()) {
            val r = pr.metersToPixels(l.accuracy, l.latitude, pr.zoomLevel)
            if (r > density * 10) { c.drawCircle(x, y, r, fill); c.drawCircle(x, y, r, edge) }
        }
        val stale = System.currentTimeMillis() - l.time > 180_000   // no fix for 3 min (indoors, no signal): grey
        val col = if (stale) Color.rgb(140, 146, 156) else blue
        // direction: GPS course when moving, else the compass
        val dir = if (l.hasBearing() && l.hasSpeed() && l.speed > 1.5f) l.bearing else heading
        if (!dir.isNaN()) {
            val len = density * 46; val r0 = density * 8
            cone.shader = RadialGradient(x, y, len, intArrayOf(Color.argb(150, Color.red(col), Color.green(col), Color.blue(col)), Color.argb(0, Color.red(col), Color.green(col), Color.blue(col))), null, Shader.TileMode.CLAMP)
            c.save(); c.rotate(dir, x, y)
            c.drawPath(Path().apply {
                moveTo(x - r0 * 0.9f, y - r0 * 0.4f); lineTo(x - len * 0.42f, y - len); quadTo(x, y - len * 1.12f, x + len * 0.42f, y - len); lineTo(x + r0 * 0.9f, y - r0 * 0.4f); close()
            }, cone)
            c.restore()
        }
        c.drawCircle(x, y, density * 10, ring)
        dot.color = col; c.drawCircle(x, y, density * 7.5f, dot)
        // bubble + name stay upright when the map turns
        c.save(); c.rotate(-mv.mapOrientation, x, y)
        MapPins.callout(c, x, y - density * 12, status, density)
        if (name.isNotBlank()) MapPins.name(c, x, y + density * 12, name, density)
        c.restore()
        val sp = pr.rotateAndScalePoint(pt.x, pt.y, null); lastX = sp.x.toFloat(); lastY = sp.y.toFloat()
    }

    override fun onSingleTapConfirmed(e: android.view.MotionEvent, mv: MapView): Boolean {
        if (lastX.isNaN() || onTap == null) return false
        val dx = e.x - lastX; val dy = e.y - lastY
        // the dot, or the bubble above it
        val hit = (Math.abs(dx) < density * 28 && dy in -density * 50..density * 28) || (Math.abs(dx) < density * 100 && dy in -density * 50..-density * 10 && status.isNotBlank())
        if (hit) { onTap?.invoke(); return true }
        return false
    }
}
