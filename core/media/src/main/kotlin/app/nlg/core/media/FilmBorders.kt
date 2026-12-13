package app.nlg.core.media

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import app.nlg.core.media.ContactSheetLayout.Rect
import app.nlg.core.media.FilmBorderLayout.Family
import app.nlg.core.media.FilmBorderLayout.NotchShape
import app.nlg.core.media.FilmBorderLayout.Style
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Film borders for a single photo (docs/31): style of real borders (dimensions from [FilmBorderLayout]), lettered with the
 * app's film name, without brands.
 *
 * [inImage] = false: classic, the photo sits in the image window, the full border outside.
 * [inImage] = true: the photo fills the whole area; the border color fades softly from the outer edge into the image,
 * perforation, notches and lettering lie on top.
 * [Style.SPROCKET_35] has no border: the photo always fills the whole film strip, whatever [inImage] says.
 * [Style.LANTERN_SLIDE] shows the whole photo in its mask, also whatever [inImage] says: mask and tape are opaque.
 */
object FilmBorders {

    /** Colors of a border: base, lettering, light through holes and notches. */
    data class Palette(val base: Int, val ink: Int, val light: Int)

    private const val LIGHT = 0xFFF3EEE4.toInt()          // scanner light through the perforation
    val ORANGE = Palette(0xFFC0692E.toInt(), 0xFFF6C77A.toInt(), LIGHT)   // orange mask, exposed lettering
    val SLIDE = Palette(0xFF0E0D0C.toInt(), 0xFFE6D38C.toInt(), LIGHT)    // slide: black, yellowish lettering
    val BW = Palette(0xFF121212.toInt(), 0xFFCFCCC6.toInt(), LIGHT)       // B/W reversed: black, gray
    private const val HOLE_PRINT = 0xFF0B0B0B.toInt()     // hole in the print of a negative: all light passes, so it shows black
    val MOUNT = Palette(0xFFF1EFEA.toInt(), 0xFF8A8680.toInt(), LIGHT)    // plastic mount
    // Black paper mask, linear 0.012 as in the module lantern_slide
    val LANTERN = Palette(0xFF1D1D1D.toInt(), 0xFF1D1D1D.toInt(), LIGHT)
    val INSTANT = Palette(0xFFF5F3EE.toInt(), 0xFF9A958C.toInt(), LIGHT)  // instant film card

    /** Colors for border [style] and film type [filmType] (medium format and sheet film follow the film). */
    fun palette(style: Style, filmType: String?): Palette = when (style) {
        Style.NEGATIVE_35 -> ORANGE
        Style.SLIDE_35 -> SLIDE
        Style.BW_35 -> BW
        // A hole lets all light through: light on a slide, black in the positive of a negative
        Style.SPROCKET_35 -> when (FilmBorderLayout.defaultFor(filmType)) {
            Style.SLIDE_35 -> SLIDE
            Style.BW_35 -> BW.copy(light = HOLE_PRINT)
            else -> ORANGE.copy(light = HOLE_PRINT)
        }
        Style.SLIDE_MOUNT -> MOUNT
        Style.LANTERN_SLIDE -> LANTERN
        Style.INSTANT_SQUARE, Style.INSTANT_MINI, Style.INSTANT_WIDE -> INSTANT
        Style.MEDIUM_66, Style.MEDIUM_67, Style.SHEET_45 -> when (FilmBorderLayout.defaultFor(filmType)) {
            Style.SLIDE_35 -> SLIDE
            Style.BW_35 -> BW
            else -> ORANGE
        }
    }

    private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    /** Largest long side of the output; otherwise the photo determines the scale (pixels per mm). */
    const val MAX_SIDE = 6000

    /**
     * Photo [photo] with border [style]. [number]: frame number, [filmName]: name of the app's film, [filmType]: film type in
     * the pack. [maxSide] limits the long side (preview).
     */
    fun render(photo: Bitmap, style: Style, inImage: Boolean, filmName: String, filmType: String?, number: Int,
               maxSide: Int = MAX_SIDE): Bitmap {
        val rotate = FilmBorderLayout.rotateFor(style, photo.width, photo.height)
        val src = if (rotate) photo.rotated(-90f) else photo
        val full = (inImage && style.family != Family.GLASS) || style == Style.SPROCKET_35
        // In image: film strip long enough to show the whole photo (35 mm, 120); cards stay as they are
        val strip = style.family == Family.SMALL || style.family == Family.MEDIUM
        val base = if (style == Style.LANTERN_SLIDE) FilmBorderLayout.lanternSlide(photo.width.toFloat() / photo.height)
            else FilmBorderLayout.layout(style)
        val l = if (full && strip) FilmBorderLayout.layout(style, base.height * src.width / src.height) else base
        // Scale: photo fills the window (classic) or the area (in image) at about full resolution
        val fill = if (full) max(l.width, l.height) else max(l.window.width, l.window.height)
        var mm = max(src.width, src.height) / fill
        mm = min(mm, maxSide / max(l.width, l.height))
        val out = Bitmap.createBitmap(max(1, (l.width * mm).roundToInt()), max(1, (l.height * mm).roundToInt()),
            Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(out.width / l.width, out.height / l.height)  // from here on in mm
        val pal = palette(style, filmType)
        if (full) drawInImage(c, l, src, pal) else drawClassic(c, l, src, pal)
        drawPerforation(c, l, pal, inImage && style != Style.SPROCKET_35)  // real holes are opaque
        drawNotches(c, l, pal, full)
        if (style.family == Family.GLASS) drawTape(c, l, out.width / l.width)
        drawText(c, l, pal, filmName, number, full, out.width / l.width)
        if (src !== photo) src.recycle()
        return if (rotate) out.rotated(90f).also { out.recycle() } else out
    }

    // --- Base and photo -----------------------------------------------------------------------------------------

    private fun drawClassic(c: Canvas, l: FilmBorderLayout.Layout, photo: Bitmap, pal: Palette) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = pal.base
        c.drawRect(0f, 0f, l.width, l.height, p)
        if (l.style.family == Family.INSTANT || l.style.family == Family.MOUNT) paperTexture(c, l)
        val w = l.window.rectF()
        drawCover(c, photo, w, l.windowRound)
        when (l.style.family) {
            // Instant film and mount: image lies slightly lower, fine shadow at the edge
            Family.INSTANT, Family.MOUNT -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 0.35f
                p.color = 0x33000000
                c.drawRoundRect(w, l.windowRound, l.windowRound, p)
            }
            Family.GLASS -> Unit  // sharp edge of the cut paper
            // Film: image edge slightly soft, like the edge of the image window in the camera
            else -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 0.25f
                p.color = (pal.base and 0x00FFFFFF) or 0x66000000
                c.drawRoundRect(w, l.windowRound, l.windowRound, p)
            }
        }
    }

    private fun drawInImage(c: Canvas, l: FilmBorderLayout.Layout, photo: Bitmap, pal: Palette) {
        drawCover(c, photo, RectF(0f, 0f, l.width, l.height), 0f)
        // Border color strong on the outside, fading toward the image window. Mask by the distance to the window, per side
        // relative to the width of the border (so without steps in the corners), drawn on a coarse grid and filtered.
        val w = l.window
        val res = 4f  // mask points per mm
        val mw = max(2, (l.width * res).roundToInt())
        val mh = max(2, (l.height * res).roundToInt())
        val px = IntArray(mw * mh)
        val rgb = pal.base and 0x00FFFFFF
        for (j in 0 until mh) {
            val y = (j + 0.5f) / res
            val ty = when {
                y < w.top -> (w.top - y) / max(w.top, 1e-3f)
                y > w.bottom -> (y - w.bottom) / max(l.height - w.bottom, 1e-3f)
                else -> 0f
            }
            for (i in 0 until mw) {
                val x = (i + 0.5f) / res
                val tx = when {
                    x < w.left -> (w.left - x) / max(w.left, 1e-3f)
                    x > w.right -> (x - w.right) / max(l.width - w.right, 1e-3f)
                    else -> 0f
                }
                val t = min(1f, max(tx, ty))
                val a = (OVERLAY_ALPHA * t * t * (3f - 2f * t)).roundToInt()  // soft start and tail
                px[j * mw + i] = (a shl 24) or rgb
            }
        }
        val mask = Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888)
        c.drawBitmap(mask, null, RectF(0f, 0f, l.width, l.height), Paint(Paint.FILTER_BITMAP_FLAG))
        mask.recycle()
    }

    /** Photo fills [dst] (center, cropped), with rounded corners [round]. */
    private fun drawCover(c: Canvas, photo: Bitmap, dst: RectF, round: Float) {
        val s = max(dst.width() / photo.width, dst.height() / photo.height)
        val m = Matrix().apply {
            postScale(s, s)
            postTranslate(dst.centerX() - photo.width * s / 2f, dst.centerY() - photo.height * s / 2f)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
        if (round > 0f) c.drawRoundRect(dst, round, round, p) else c.drawRect(dst, p)
    }

    /** Fine, calm texture on card and mount (fixed random, so that every image looks the same). */
    private fun paperTexture(c: Canvas, l: FilmBorderLayout.Layout) {
        val p = Paint()
        val rnd = java.util.Random(7)
        val step = 0.25f
        var y = 0f
        while (y < l.height) {
            var x = 0f
            while (x < l.width) {
                val v = rnd.nextInt(5) - 2
                if (v != 0) {
                    p.color = if (v > 0) (v * 4 shl 24) or 0xFFFFFF else (-v * 4 shl 24)
                    c.drawRect(x, y, x + step, y + step, p)
                }
                x += step
            }
            y += step
        }
    }

    /**
     * Binding tape of the lantern slide, same computation as modules/lantern_slide (stage.glsl): edge laid by hand
     * (± 0.3 mm), fibres in two crossing directions, linear 0.035 ± 40 %. Drawn on a grid of at most 16 points per mm
     * (a fibre is 0.12 mm wide) and filtered.
     */
    private fun drawTape(c: Canvas, l: FilmBorderLayout.Layout, pxPerMm: Float) {
        val res = min(16f, pxPerMm)
        val w = max(2, (l.width * res).roundToInt())
        val h = max(2, (l.height * res).roundToInt())
        val s = 1f / res
        val soft = 0.7f * s  // half width of the soft tape edge: about one grid point
        val gain = 0.4f * min(1f, FIBRE_WIDTH / s)  // fibres thinner than a grid point lose contrast
        val reach = FilmBorderLayout.SLIDE_TAPE + 0.3f + soft  // no tape further inside
        val px = IntArray(w * h)
        for (j in 0 until h) {
            val y = (j + 0.5f) * l.height / h
            val ey = min(y, l.height - y)
            for (i in 0 until w) {
                val x = (i + 0.5f) * l.width / w
                val edge = min(ey, min(x, l.width - x))  // distance to the nearest edge of the glass
                if (edge >= reach) continue
                val qx = x - l.width / 2f
                val qy = y - l.height / 2f
                val e = edge + 0.3f * (2f * valueNoise(qx / 15f, qy / 15f, 141) - 1f)
                val t = ((FilmBorderLayout.SLIDE_TAPE + soft - e) / (2f * soft)).coerceIn(0f, 1f)
                // Two fibre layers at 0.5 and -0.6 rad
                val n = 0.5f * (fibre(qx, qy, 0.87758256f, 0.47942554f, 142) + fibre(qx, qy, 0.82533561f, -0.56464247f, 143))
                val v = (srgb(TAPE * (1f + gain * (2f * n - 1f))) * 255f).roundToInt()
                px[j * w + i] = ((t * t * (3f - 2f * t) * 255f).roundToInt() shl 24) or (v * 0x010101)
            }
        }
        val tape = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        c.drawBitmap(tape, null, RectF(0f, 0f, l.width, l.height), Paint(Paint.FILTER_BITMAP_FLAG))
        tape.recycle()
    }

    private const val TAPE = 0.035f          // linear brightness of the tape
    private const val FIBRE_LENGTH = 1.4f    // mm
    private const val FIBRE_WIDTH = 0.12f

    private fun fibre(x: Float, y: Float, dx: Float, dy: Float, seed: Int): Float =
        valueNoise((x * dx + y * dy) / FIBRE_LENGTH, (y * dx - x * dy) / FIBRE_WIDTH, seed)

    private fun srgb(v: Float): Float = if (v <= 0.0031308f) 12.92f * v else 1.055f * v.pow(1 / 2.4f) - 0.055f

    /** value_noise of the shader core: 0 … 1, smooth between the grid points of a lowbias32 hash. */
    private fun valueNoise(x: Float, y: Float, seed: Int): Float {
        val fx = floor(x)
        val fy = floor(y)
        val i = fx.toInt()
        val j = fy.toInt()
        fun smooth(t: Float) = t * t * (3f - 2f * t)
        val tx = smooth(x - fx)
        val ty = smooth(y - fy)
        val hs = hash(seed)
        fun cell(cx: Int, cy: Int) = ((hash((cx * 73856093) xor (cy * 19349663) xor hs) ushr 8) + 0.5f) / 16777216f
        val a = cell(i, j)
        val b = cell(i, j + 1)
        val top = a + (cell(i + 1, j) - a) * tx
        val bottom = b + (cell(i + 1, j + 1) - b) * tx
        return top + (bottom - top) * ty
    }

    /** lowbias32 (hash_u32 of the shader core). */
    private fun hash(v: Int): Int {
        var x = v
        x = (x xor (x ushr 16)) * 0x7FEB352D
        x = (x xor (x ushr 15)) * 0x846CA68B.toInt()
        return x xor (x ushr 16)
    }

    // --- Perforation and notches -----------------------------------------------------------------------------------

    private fun drawPerforation(c: Canvas, l: FilmBorderLayout.Layout, pal: Palette, inImage: Boolean) {
        if (l.holes.isEmpty()) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (inImage) (pal.light and 0x00FFFFFF) or (HOLE_ALPHA shl 24) else pal.light
        for (h in l.holes) c.drawRoundRect(h.rect.rectF(), h.round, h.round, p)
    }

    private fun drawNotches(c: Canvas, l: FilmBorderLayout.Layout, pal: Palette, inImage: Boolean) {
        if (l.notches.isEmpty()) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (inImage) (pal.light and 0x00FFFFFF) or (HOLE_ALPHA shl 24) else pal.light
        for (n in l.notches) {
            val r = n.size / 2f
            val path = Path()
            when (n.shape) {
                NotchShape.V -> { path.moveTo(n.center - r, 0f); path.lineTo(n.center, n.size); path.lineTo(n.center + r, 0f) }
                NotchShape.U -> { path.addArc(RectF(n.center - r, -r, n.center + r, r), 0f, 180f) }
                NotchShape.SQUARE -> { path.addRect(n.center - r * 0.8f, 0f, n.center + r * 0.8f, n.size * 0.8f, Path.Direction.CW) }
            }
            path.close()
            c.drawPath(path, p)
        }
    }

    // --- Lettering ---------------------------------------------------------------------------------------------

    private fun drawText(c: Canvas, l: FilmBorderLayout.Layout, pal: Palette, filmName: String, number: Int, inImage: Boolean,
                         pxPerMm: Float) {
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (inImage) (pal.ink and 0x00FFFFFF) or (INK_ALPHA shl 24) else pal.ink
            textSize = l.textSize
        }
        val name = filmName.uppercase()
        // Draw text in pixels: in mm it would be only 1–3 px tall, and Android then composes it incorrectly
        fun text(s: String, x: Float, y: Float) {
            c.save()
            c.scale(1f / pxPerMm, 1f / pxPerMm)
            c.drawText(s, x * pxPerMm, y * pxPerMm, Paint(ink).apply { textSize = ink.textSize * pxPerMm })
            c.restore()
        }
        fun baseline(band: Rect) = band.top + (band.height + l.textSize * 0.72f) / 2f
        when (l.style.family) {
            Family.SMALL -> {
                // Top: film name like the latent edge lettering; bottom: frame numbers with arrow and edge code
                val top = l.topBand ?: return
                val bottom = l.bottomBand ?: return
                ink.typeface = condensed
                ink.letterSpacing = 0.08f
                // every 19 mm (half frame) film name or number and edge code, continuous on a long strip
                var x = 0f
                while (x + 15f < l.width) {
                    text(name, x + 3f, baseline(top))
                    x += 19f
                }
                ink.typeface = mono
                ink.letterSpacing = 0f
                val y0 = bottom.top + bottom.height * 0.2f
                val y1 = bottom.bottom - bottom.height * 0.2f
                var k = 0
                while (k * FilmBorderLayout.FRAME_35 < l.width) {
                    val f = k * FilmBorderLayout.FRAME_35
                    val n = number + k
                    text("$n", f + 1.2f, baseline(bottom))
                    if (f + 17.6f <= l.width) barcode(c, Rect(f + 5.2f, y0, f + 17.6f, y1), name, ink)
                    if (f + 22f <= l.width) text("▸${n}A", f + 19.6f, baseline(bottom))
                    if (f + 37.4f <= l.width) barcode(c, Rect(f + 25.2f, y0, f + 37.4f, y1), name, ink)
                    k++
                }
            }
            Family.MEDIUM -> {
                val top = l.topBand ?: return
                val bottom = l.bottomBand ?: return
                ink.typeface = condensed
                ink.letterSpacing = 0.1f
                text(name, l.window.left + 4f, baseline(top))
                ink.typeface = mono
                ink.letterSpacing = 0f
                text("◂ $number", l.window.left + 2f, baseline(bottom))
                text("$number", l.window.right - 6f, baseline(top))
            }
            Family.MOUNT -> {
                val band = l.bottomBand ?: return
                ink.typeface = condensed
                ink.letterSpacing = 0.06f
                ink.textAlign = Paint.Align.CENTER
                text("$name  ·  $number", (band.left + band.right) / 2f, baseline(band))
            }
            Family.SHEET -> {
                val band = l.bottomBand ?: return
                ink.typeface = condensed
                ink.letterSpacing = 0.1f
                text(name, l.window.left + 6f, baseline(band))
            }
            Family.INSTANT, Family.GLASS -> Unit  // card and slide without lettering
        }
    }

    /** Edge code in the style of the DX code: clock track on top (uniform), data track from the film name below. */
    private fun barcode(c: Canvas, r: Rect, seed: String, ink: Paint) {
        val bits = FilmBorderLayout.barcode(seed)
        val bar = r.width / (bits.size * 2f)
        val mid = (r.top + r.bottom) / 2f
        val p = Paint(ink).apply { style = Paint.Style.FILL }
        for (i in bits.indices) {
            val x = r.left + i * 2f * bar
            c.drawRect(x, r.top, x + bar, mid - bar * 0.2f, p)  // clock
            if (bits[i]) c.drawRect(x, mid + bar * 0.2f, x + bar, r.bottom, p)  // data
        }
    }

    private const val OVERLAY_ALPHA = 0xC0  // border color at the very outside in the mode "im Bild" (in image)
    private const val HOLE_ALPHA = 0xD8
    private const val INK_ALPHA = 0xE6

    private fun Rect.rectF() = RectF(left, top, right, bottom)

    private fun Bitmap.rotated(deg: Float): Bitmap =
        Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(deg) }, true)
}
