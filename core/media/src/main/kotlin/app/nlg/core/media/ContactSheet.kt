package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import app.nlg.core.media.ContactSheetLayout.Gauge
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Film border (docs/24 §2): own design modeled on film, no manufacturer borders. Negative film with
 * orange mask, slide and black-and-white black; the lettering is "exposed" bright.
 */
object FilmEdge {
    enum class Kind(val base: Int, val ink: Int) {
        NEGATIVE(0xFFB8622E.toInt(), 0xFFF6C77A.toInt()),
        DARK(0xFF111010.toInt(), 0xFFE9E3D2.toInt()),
    }

    /** Film type from the pack (`type`): color-negative → orange mask, otherwise black. */
    fun kindOf(type: String?): Kind = if (type == "color-negative") Kind.NEGATIVE else Kind.DARK

    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    /**
     * Border of a strip: base, perforation or notch, frame numbers, film name. [cells] are the image fields in the
     * strip, [band] the height of the border above and below the images, [hole] the color through the perforation.
     */
    fun drawStrip(c: Canvas, strip: RectF, cells: List<Pair<RectF, Int>>, band: Float, gap: Float, gauge: Gauge,
                  kind: Kind, filmName: String, hole: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = kind.base
        c.drawRect(strip, p)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = kind.ink; typeface = mono }
        when (gauge) {
            Gauge.SMALL -> {
                // 8 holes per frame, top and bottom, rounded rectangles
                p.color = hole
                val fw = cells.first().first.width()
                val pitch = (fw + gap) / 8f
                val hw = pitch * 0.42f
                val hh = band * 0.36f
                val r = hw * 0.18f
                var x = strip.left + pitch * 0.3f
                while (x + hw < strip.right) {
                    c.drawRoundRect(RectF(x, strip.top + band * 0.30f, x + hw, strip.top + band * 0.30f + hh), r, r, p)
                    c.drawRoundRect(RectF(x, strip.bottom - band * 0.30f - hh, x + hw, strip.bottom - band * 0.30f), r, r, p)
                    x += pitch
                }
                text.textSize = band * 0.22f
                for ((rect, n) in cells) {
                    val y = strip.bottom - band * 0.06f
                    c.drawText("▸$n", rect.left + rect.width() * 0.04f, y, text)
                    c.drawText("${n}A", rect.right - rect.width() * 0.06f, y, text)
                    c.drawText(filmName.uppercase(), rect.left + rect.width() * 0.30f, strip.top + band * 0.22f, text)
                }
            }
            Gauge.MEDIUM, Gauge.LARGE -> {
                text.textSize = band * 0.55f
                for ((rect, n) in cells) {
                    c.drawText("$n", rect.left + rect.width() * 0.04f, strip.bottom - band * 0.22f, text)
                    c.drawText(filmName.uppercase(), rect.left + rect.width() * 0.25f, strip.top + band * 0.70f, text)
                    if (gauge == Gauge.LARGE) {  // notch top right as a simple shape
                        p.color = hole
                        val k = band * 0.8f
                        val path = android.graphics.Path().apply {
                            moveTo(rect.right - 2 * k, strip.top); lineTo(rect.right - k, strip.top + k)
                            lineTo(rect.right, strip.top); close()
                        }
                        c.drawPath(path, p)
                    }
                }
            }
        }
    }
}

/** Contact sheet (docs/24 §3): strips of the photos on paper, as JPEG (sRGB). */
class ContactSheet(private val context: Context) {

    /**
     * [dng]: capture of the frame, for the fallback of [render].
     * [strip]: photo booth; the photo keeps its narrow format and lies whole in the frame of the sheet.
     */
    data class Frame(val uri: Uri, val number: Int, val dng: java.io.File? = null, val strip: Boolean = false)
    data class Info(val filmName: String, val edge: FilmEdge.Kind, val aspect: Double, val caption: String)

    /**
     * Sheet as JPEG. A frame whose file cannot be decoded (JPEG XL) comes from [fallback] (frame, long side); if that
     * gives nothing either, the sheet fails instead of showing an empty frame.
     */
    suspend fun render(frames: List<Frame>, info: Info, quality: Int = 92,
                       fallback: suspend (Frame, Int) -> Bitmap? = { _, _ -> null }): ByteArray {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        val scale = if (am?.isLowRamDevice == true) 2 else 1
        val sheet = ContactSheetLayout.compute(frames.map { it.number }, max(info.aspect, 1.0), 4000 / scale, 5000 / scale)
        val bmp = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bmp)
            val paper = 0xFFF3EEE4.toInt()
            c.drawColor(paper)
            val filter = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            for (strip in sheet.strips) {
                val b = strip.bounds
                c.save()
                c.rotate(strip.rotationDeg, (b.left + b.right) / 2, (b.top + b.bottom) / 2)
                val cells = strip.cells.map { RectF(it.frame.left, it.frame.top, it.frame.right, it.frame.bottom) to it.number }
                FilmEdge.drawStrip(c, RectF(b.left, b.top, b.right, b.bottom), cells, sheet.band, sheet.gap, sheet.gauge,
                    info.edge, info.filmName, paper)
                for ((cell, rect) in strip.cells.zip(cells.map { it.first })) {
                    val frame = frames[cell.index]
                    val side = rect.width().roundToInt()
                    val photo = decode(frame.uri, side) ?: fallback(frame, side)
                        ?: throw IllegalStateException("contact sheet: frame ${frame.number} not readable")
                    val upright = if (photo.height > photo.width)  // portrait lies sideways on the film
                        Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, Matrix().apply { postRotate(-90f) }, true)
                            .also { photo.recycle() } else photo
                    // The strip is not stretched to the frame: full width, own height, centered
                    val h = rect.width() * upright.height / upright.width
                    val place = if (frame.strip) RectF(rect.left, rect.centerY() - h / 2, rect.right, rect.centerY() + h / 2) else rect
                    c.drawBitmap(upright, null, place, filter)
                    upright.recycle()
                }
                c.restore()
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF3A3632.toInt(); typeface = Typeface.MONOSPACE; textSize = sheet.caption.height * 0.38f
            }
            c.drawText(info.caption, sheet.caption.left, sheet.caption.top + sheet.caption.height * 0.6f, text)
            val out = ByteArrayOutputStream()
            check(bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "contact sheet: JPEG encoding failed" }
            return out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    /** Decode photo downscaled (long side ≈ [longSide]); null if the format is not readable. */
    private fun decode(uri: Uri, longSide: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, i, _ ->
            val s = max(1, max(i.size.width, i.size.height) / max(1, longSide))
            d.setTargetSize(i.size.width / s, i.size.height / s)
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()

    companion object {
        /** Line below the strips: roll (null = selection), film, date, push. */
        fun caption(rollId: String?, filmName: String, loadedAt: String, push: Double): String {
            val date = runCatching { LocalDateTime.parse(loadedAt).format(DateTimeFormatter.ofPattern("d.M.yyyy")) }
                .getOrDefault("")
            val p = when {
                push > 0.0 -> " · Push +${push.roundToInt()}"
                push < 0.0 -> " · Pull ${push.roundToInt()}"
                else -> ""
            }
            return (rollId?.let { "Rolle $it · " } ?: "") + "$filmName · $date$p"
        }
    }
}
