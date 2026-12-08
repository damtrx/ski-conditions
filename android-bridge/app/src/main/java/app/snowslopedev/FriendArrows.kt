package app.snowslopedev

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

/**
 * Friends who are off the visible map get a round marker at the screen edge with an arrow pointing to them,
 * their initial and distance from you. Tap one to look at them. Touches elsewhere fall through to the map.
 */
@SuppressLint("ViewConstructor")
class FriendArrows(c: Context, private val map: MapView, private val onTap: (Chat.Friend) -> Unit) : View(c) {
    var friends: List<Chat.Friend> = emptyList(); set(v) { field = v; invalidate() }
    var me: GeoPoint? = null; set(v) { field = v; invalidate() }
    /** Screen areas covered by the top card / bottom controls (px). */
    var insetTop = 0f; var insetBottom = 0f

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 60, 240) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15 * d; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11 * d; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 20, 24, 31) }
    private val hits = ArrayList<Pair<RectF, Chat.Friend>>()
    private val pt = Point()

    override fun onDraw(cv: Canvas) {
        hits.clear()
        val w = width.toFloat(); val h = height.toFloat(); if (w == 0f) return
        val r = 17 * d; val m = r + 6 * d
        val left = m; val right = w - m; val top = insetTop + m; val bottom = h - insetBottom - m
        val cx = w / 2; val cy = (top + bottom) / 2
        val now = System.currentTimeMillis()
        for (f in friends) {
            if (now - f.ts > 6 * 3600_000L) continue
            map.projection.toPixels(GeoPoint(f.lat, f.lon), pt)
            val x = pt.x.toFloat(); val y = pt.y.toFloat()
            if (x in -10 * d..w + 10 * d && y in -10 * d..h + 10 * d) continue    // on screen (even under the top card): the pin shows them
            // where the line from the centre to the friend leaves the inner rectangle
            val dx = x - cx; val dy = y - cy
            val t = minOf(if (dx != 0f) ((if (dx > 0) right else left) - cx) / dx else Float.MAX_VALUE,
                          if (dy != 0f) ((if (dy > 0) bottom else top) - cy) / dy else Float.MAX_VALUE).coerceAtMost(1f)
            val ex = cx + dx * t; val ey = cy + dy * t
            val ang = Math.atan2(dy.toDouble(), dx.toDouble())
            // arrow tip pointing outwards
            val tip = Path().apply {
                val a1 = ang - 0.45; val a2 = ang + 0.45
                moveTo((ex + Math.cos(ang) * (r + 9 * d)).toFloat(), (ey + Math.sin(ang) * (r + 9 * d)).toFloat())
                lineTo((ex + Math.cos(a1) * r * 0.92).toFloat(), (ey + Math.sin(a1) * r * 0.92).toFloat())
                lineTo((ex + Math.cos(a2) * r * 0.92).toFloat(), (ey + Math.sin(a2) * r * 0.92).toFloat()); close()
            }
            cv.drawPath(tip, fill)
            cv.drawCircle(ex, ey, r, fill); cv.drawCircle(ex, ey, r, ring)
            cv.drawText(f.name.trim().take(1).uppercase(), ex, ey + 5.5f * d, letter)
            me?.let { p ->
                val dist = p.distanceToAsDouble(GeoPoint(f.lat, f.lon))
                val s = if (dist >= 1000) "%.1f km".format(dist / 1000) else "${(dist / 10).toInt() * 10} m"
                // label on the inner side of the marker
                val lx = (ex - Math.cos(ang) * (r + 20 * d)).toFloat(); val ly = (ey - Math.sin(ang) * (r + 14 * d)).toFloat()
                val tw = small.measureText(s) / 2 + 6 * d
                cv.drawRoundRect(RectF(lx - tw, ly - 12 * d, lx + tw, ly + 5 * d), 8 * d, 8 * d, chip)
                cv.drawText(s, lx, ly, small)
            }
            hits += RectF(ex - r * 1.4f, ey - r * 1.4f, ex + r * 1.4f, ey + r * 1.4f) to f
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val hit = hits.firstOrNull { it.first.contains(e.x, e.y) } ?: return false
        if (e.action == MotionEvent.ACTION_UP) onTap(hit.second)
        return true
    }
}
