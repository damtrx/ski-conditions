package app.snowslopedev

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.hypot

/**
 * Run and lift names drawn along their lines on the 2D map (from zoom 14.5), in the run's colour with a white halo.
 * Longest lines are labelled first; a label that would overlap one already drawn is skipped.
 */
class PisteLabels(els: List<Element>, private val colour: (Element) -> Int, density: Float) : Overlay() {
    private val items = els.filter { it.name.isNotBlank() && it.lat.size >= 2 }.sortedByDescending { it.length }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * density; isFakeBoldText = true }
    private val halo = Paint(fill).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = Color.WHITE; strokeJoin = Paint.Join.ROUND }
    private val pad = 4 * density
    var minZoom = 14.5
    /** Open (1) / closed (0) per element from the live status; unknown ones get no dot (never guessed). */
    var status: Map<Element, Int> = emptyMap()
        set(v) { field = v; dotItems = items + v.keys.filter { it.name.isBlank() } }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * density; color = Color.WHITE }
    private val dotR = 5f * density
    // per-item lat/lon box: lines off screen are skipped without projecting every point (big resorts were slow to pan/rotate)
    private val boxes = items.map { e -> doubleArrayOf(e.lat.min(), e.lat.max(), e.lon.min(), e.lon.max()) }
    private var dotItems: List<Element> = items
    /** While a finger is on the map only the dots are drawn; names come back when it lifts. */
    private var touching = false

    override fun onTouchEvent(ev: android.view.MotionEvent, mv: MapView): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> touching = true
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { touching = false; mv.postDelayed({ mv.invalidate() }, 50) }
        }
        return false
    }

    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        if (mv.zoomLevelDouble >= 13.5 && status.isNotEmpty()) drawDots(c, mv)
        if (mv.zoomLevelDouble < minZoom || touching) return
        val pj = mv.projection
        val bb = pj.boundingBox
        val mLat = (bb.latNorth - bb.latSouth) * 0.2; val mLon = (bb.lonEast - bb.lonWest) * 0.2
        val screen = RectF(0f, 0f, mv.width.toFloat(), mv.height.toFloat()).apply { inset(-mv.width * 0.2f, -mv.height * 0.2f) }
        val placed = ArrayList<RectF>()
        val p = Point()
        for ((k, e) in items.withIndex()) {
            val b = boxes[k]
            if (b[1] < bb.latSouth - mLat || b[0] > bb.latNorth + mLat || b[3] < bb.lonWest - mLon || b[2] > bb.lonEast + mLon) continue
            val n = e.lat.size
            val xs = FloatArray(n); val ys = FloatArray(n)
            for (i in 0 until n) { pj.toPixels(GeoPoint(e.lat[i], e.lon[i]), p); xs[i] = p.x.toFloat(); ys[i] = p.y.toFloat() }
            // length along the line on screen
            val acc = FloatArray(n); for (i in 1 until n) acc[i] = acc[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            val len = acc[n - 1]
            val label = e.name.trim()
            val tw = fill.measureText(label)
            if (len < tw * 1.25f) continue
            val s0 = (len - tw) / 2; val s1 = s0 + tw
            fun at(s: Float): Pair<Float, Float> {
                var i = 1; while (i < n - 1 && acc[i] < s) i++
                val seg = (acc[i] - acc[i - 1]).coerceAtLeast(1e-3f); val t = ((s - acc[i - 1]) / seg).coerceIn(0f, 1f)
                return (xs[i - 1] + (xs[i] - xs[i - 1]) * t) to (ys[i - 1] + (ys[i] - ys[i - 1]) * t)
            }
            val (ax, ay) = at(s0); val (bx, by) = at(s1)
            if (!screen.contains((ax + bx) / 2, (ay + by) / 2)) continue
            // the piece of line under the label, as a path (reversed if it runs right-to-left so text is upright)
            val ptsX = ArrayList<Float>(); val ptsY = ArrayList<Float>()
            ptsX += ax; ptsY += ay
            for (i in 0 until n) if (acc[i] > s0 && acc[i] < s1) { ptsX += xs[i]; ptsY += ys[i] }
            ptsX += bx; ptsY += by
            if (bx < ax) { ptsX.reverse(); ptsY.reverse() }
            val box = RectF(ptsX.min(), ptsY.min(), ptsX.max(), ptsY.max()).apply { inset(-fill.textSize * 0.6f - pad, -fill.textSize * 0.6f - pad) }
            if (placed.any { RectF.intersects(it, box) }) continue
            // too sharp a bend makes text unreadable
            var bad = false
            for (k in 1 until ptsX.size - 1) {
                val a1 = Math.atan2((ptsY[k] - ptsY[k - 1]).toDouble(), (ptsX[k] - ptsX[k - 1]).toDouble())
                val a2 = Math.atan2((ptsY[k + 1] - ptsY[k]).toDouble(), (ptsX[k + 1] - ptsX[k]).toDouble())
                var d = Math.abs(a2 - a1); if (d > Math.PI) d = 2 * Math.PI - d
                if (d > Math.toRadians(50.0)) { bad = true; break }
            }
            if (bad) continue
            val path = Path().apply { moveTo(ptsX[0], ptsY[0]); for (k in 1 until ptsX.size) lineTo(ptsX[k], ptsY[k]) }
            val dy = -fill.textSize * 0.55f   // just above the line
            fill.color = if (e.isLift) Color.rgb(30, 30, 34) else colour(e)
            c.drawTextOnPath(label, path, 0f, dy, halo)
            c.drawTextOnPath(label, path, 0f, dy, fill)
            placed += box
        }
    }

    /** Green/red dot in the middle of each run and lift (one per name; OSM splits long runs into pieces). */
    private fun drawDots(c: Canvas, mv: MapView) {
        val pj = mv.projection; val p = Point(); val done = HashSet<String>()
        for (e in dotItems) {
            val st = status[e] ?: continue
            if (st < 0) continue
            val key = if (e.name.isBlank()) "#${e.id}" else e.name + "|" + e.isLift
            if (!done.add(key)) continue
            val m = e.lat.size / 2
            pj.toPixels(GeoPoint(e.lat[m], e.lon[m]), p)
            dot.color = if (st == 1) Color.rgb(34, 197, 94) else Color.rgb(239, 68, 68)
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), dotR, dot); c.drawCircle(p.x.toFloat(), p.y.toFloat(), dotR, ring)
        }
    }
}
