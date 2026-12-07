package app.snowslopedev

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface

/** Map pins for people: a speech bubble (status) above the dot and the name under it. */
object MapPins {
    private fun bubblePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private fun textPaint(d: Float, size: Float, col: Int, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = col; textSize = size * d; textAlign = Paint.Align.CENTER; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    private fun fit(p: Paint, s: String, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var t = s; while (t.length > 1 && p.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }

    /** Bubble whose tail tip is at (x, tipY). Returns its height. */
    fun callout(c: Canvas, x: Float, tipY: Float, text: String, d: Float) {
        if (text.isBlank()) return
        val tp = textPaint(d, 12.5f, Color.rgb(28, 30, 36), false)
        val t = fit(tp, text, 190 * d)
        val w = tp.measureText(t) + 22 * d; val h = 28 * d; val tail = 7 * d
        val r = RectF(x - w / 2, tipY - tail - h, x + w / 2, tipY - tail)
        val bp = bubblePaint().apply { setShadowLayer(3 * d, 0f, 1 * d, Color.argb(80, 0, 0, 0)) }
        val path = Path().apply {
            addRoundRect(r, 14 * d, 14 * d, Path.Direction.CW)
            moveTo(x - 6 * d, r.bottom - 1); lineTo(x, tipY); lineTo(x + 6 * d, r.bottom - 1); close()
        }
        c.drawPath(path, bp)
        c.drawText(t, x, r.centerY() - (tp.descent() + tp.ascent()) / 2, tp)
    }
    fun calloutHeight(d: Float) = 35 * d

    /** Name tag under a dot: white bold text with a dark halo, readable on any map. */
    fun name(c: Canvas, x: Float, topY: Float, name: String, d: Float) {
        val tp = textPaint(d, 12f, Color.WHITE, true)
        val t = fit(tp, name, 140 * d)
        val halo = textPaint(d, 12f, Color.argb(200, 20, 22, 28), true).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * d; strokeJoin = Paint.Join.ROUND }
        val y = topY - tp.ascent()
        c.drawText(t, x, y, halo); c.drawText(t, x, y, tp)
    }

    /** Friend pin bitmap: bubble, round photo (or initial) with a coloured ring, name. Returns bitmap + anchor (0..1) of the dot centre. */
    fun friend(name: String, status: String, photo: Bitmap?, d: Float, ring: Int = Color.rgb(255, 60, 240)): Triple<Bitmap, Float, Float> {
        val dot = 34 * d; val top = if (status.isBlank()) 0f else calloutHeight(d)
        val w = 220 * d; val h = top + dot + 20 * d
        val b = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val cx = w / 2; val cy = top + dot / 2
        callout(c, cx, top, status, d)
        if (photo != null) c.drawBitmap(Avatars.round(photo, dot.toInt(), ring, 3 * d), cx - dot / 2, top, null)
        else {
            c.drawCircle(cx, cy, dot / 2 - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring })
            c.drawCircle(cx, cy, dot / 2 - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2 * d })
            val tp = textPaint(d, 16f, Color.WHITE, true)
            c.drawText(name.take(1).uppercase(), cx, cy - (tp.descent() + tp.ascent()) / 2, tp)
        }
        name(c, cx, top + dot + 1 * d, name, d)
        return Triple(b, 0.5f, cy / h)
    }
}
