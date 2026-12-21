package app.songling.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** The player widget's picture: a record with the cover as its label, or a tape with the cover as its sticker. */
object PlayerArt {
    private const val S = 320

    /** [zoom] draws the same record bigger, for the pet widget whose pixel pet needs room to stay sharp (#91). */
    fun record(cover: Bitmap?, accent: Int, zoom: Int = 1): Bitmap {
        val b = Bitmap.createBitmap(S * zoom, S * zoom, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { scale(zoom.toFloat(), zoom.toFloat()) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val m = S / 2f
        val r = S / 2f - 4
        p.color = Color.argb(70, 0, 0, 0); c.drawCircle(m + 3, m + 5, r, p)
        p.color = Color.rgb(24, 20, 20); c.drawCircle(m, m, r, p)
        // Grooves, and a soft shine across them.
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f
        var g = r - 8
        var i = 0
        while (g > r * .42f) { p.color = if (i % 3 == 0) Color.rgb(46, 40, 40) else Color.rgb(34, 29, 29); c.drawCircle(m, m, g, p); g -= 4.5f; i++ }
        p.style = Paint.Style.FILL
        p.color = Color.argb(16, 255, 240, 220)
        c.drawArc(RectF(m - r, m - r, m + r, m + r), 210f, 24f, true, p)
        c.drawArc(RectF(m - r, m - r, m + r, m + r), 30f, 24f, true, p)
        // The label: the cover cut round, or the accent colour.
        val lr = r * .42f
        if (cover != null) {
            val k = lr * 2 / minOf(cover.width, cover.height)
            c.save()
            c.clipPath(Path().apply { addCircle(m, m, lr, Path.Direction.CW) })
            c.drawBitmap(cover, Matrix().apply { setScale(k, k); postTranslate(m - cover.width * k / 2, m - cover.height * k / 2) }, Paint(Paint.FILTER_BITMAP_FLAG))
            c.restore()
        } else { p.color = accent; c.drawCircle(m, m, lr, p) }
        p.color = Color.rgb(24, 20, 20); c.drawCircle(m, m, 7f, p)
        p.color = Color.rgb(200, 190, 176); c.drawCircle(m, m, 3.5f, p)
        return b
    }

    /**
     * The pet in place of the cover (#89): it sits on the record (or in front of the tape), big and pixel-sharp,
     * with a soft shadow under it. The record's label keeps the accent colour, so the pet is the picture.
     */
    /** A pet's frame as a bitmap, cropped to what's drawn. */
    fun petOf(look: app.songling.ui.art.Look): Bitmap {
        val b = app.songling.ui.art.PetArt.frame(look, 0)
        val full = Bitmap.createBitmap(b.d, b.fw, b.fh, Bitmap.Config.ARGB_8888)
        var l = full.width; var t = full.height; var r = -1; var bo = -1
        for (y in 0 until full.height) for (x in 0 until full.width) if (full.getPixel(x, y) ushr 24 > 16) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bo) bo = y }
        return if (r < 0) full else Bitmap.createBitmap(full, l, t, r - l + 1, bo - t + 1)
    }

    fun withPet(pet: Bitmap, accent: Int, tape: Boolean): Bitmap {
        // three times the size: the pet scaled by a fraction into 320 px, then stretched by the launcher, came out blurred (#91);
        // now each of its pixels is five or six wide, and the launcher only shrinks the picture
        val base = if (tape) tape(null, accent, 3) else record(null, accent, 3)
        val b = base.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // dim the record a little, so the pet stands out
        p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
        p.color = Color.argb(70, 20, 16, 16); c.drawRect(0f, 0f, b.width.toFloat(), b.height.toFloat(), p)
        p.xfermode = null
        val k = minOf(b.width * .86f / pet.width, b.height * .86f / pet.height)
        val w = pet.width * k; val h = pet.height * k
        val left = ((b.width - w) / 2).toInt().toFloat(); val top = (b.height * .97f - h).toInt().toFloat()
        p.color = Color.argb(90, 0, 0, 0)
        c.drawOval(RectF(b.width / 2f - w * .32f, b.height * .93f, b.width / 2f + w * .32f, b.height * .99f), p)
        c.drawBitmap(pet, null, RectF(left, top, left + w, top + h), Paint())   // no filtering: pixels stay crisp
        base.recycle()
        return b
    }

    fun tape(cover: Bitmap?, accent: Int, zoom: Int = 1): Bitmap {
        val w = S; val h = (S * .66f).toInt()
        val b = Bitmap.createBitmap(w * zoom, S * zoom, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { scale(zoom.toFloat(), zoom.toFloat()) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = (S - h) / 2f
        val body = RectF(6f, top, w - 6f, top + h)
        p.color = Color.argb(70, 0, 0, 0); c.drawRoundRect(RectF(body.left + 3, body.top + 5, body.right + 3, body.bottom + 5), 18f, 18f, p)
        p.color = Color.rgb(52, 44, 40); c.drawRoundRect(body, 18f, 18f, p)
        for ((x, y) in listOf(body.left + 14 to body.top + 14, body.right - 14 to body.top + 14, body.left + 14 to body.bottom - 14, body.right - 14 to body.bottom - 14)) {
            p.color = Color.rgb(96, 86, 78); c.drawCircle(x, y, 5f, p)
        }
        // The sticker: the cover as a strip, with a cream band for the window.
        val label = RectF(body.left + 22, body.top + 16, body.right - 22, body.bottom - 46)
        p.color = Color.rgb(240, 230, 212); c.drawRoundRect(label, 8f, 8f, p)
        if (cover != null) {
            val strip = RectF(label.left, label.top, label.right, label.top + label.height() * .34f)
            c.save(); c.clipRect(strip)
            val k = strip.width() / cover.width
            c.drawBitmap(cover, Matrix().apply { setScale(k, k); postTranslate(strip.left, strip.centerY() - cover.height * k / 2) }, p)
            c.restore()
        } else { p.color = accent; c.drawRect(label.left, label.top, label.right, label.top + label.height() * .34f, p) }
        val win = RectF(label.left + label.width() * .2f, label.top + label.height() * .46f, label.right - label.width() * .2f, label.bottom - 10)
        p.color = Color.rgb(36, 30, 28); c.drawRoundRect(win, win.height() / 2, win.height() / 2, p)
        val rr = win.height() * .36f
        for (x in listOf(win.left + win.height() * .55f, win.right - win.height() * .55f)) {
            p.color = Color.rgb(230, 222, 208); c.drawCircle(x, win.centerY(), rr, p)
            p.color = Color.rgb(36, 30, 28)
            for (a in 0 until 6) {
                val t = Math.toRadians(a * 60.0)
                c.drawCircle(x + (rr * .55f * Math.cos(t)).toFloat(), win.centerY() + (rr * .55f * Math.sin(t)).toFloat(), rr * .14f, p)
            }
        }
        // The trapezoid at the bottom with its two holes.
        val tr = Path().apply {
            moveTo(body.left + w * .2f, body.bottom); lineTo(body.left + w * .25f, body.bottom - 34)
            lineTo(body.right - w * .25f, body.bottom - 34); lineTo(body.right - w * .2f, body.bottom); close()
        }
        p.color = Color.rgb(70, 60, 54); c.drawPath(tr, p)
        p.color = Color.rgb(30, 25, 23)
        c.drawCircle(w * .38f, body.bottom - 16, 6f, p); c.drawCircle(w * .62f, body.bottom - 16, 6f, p)
        return b
    }
}
