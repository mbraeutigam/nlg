package app.nlg.core.media

import app.nlg.core.media.ContactSheetLayout.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Geometry of the film borders (docs/31) in millimeters, per the dimensions of real films and prints, without drawing (JVM test).
 * Everything lies in the "natural" orientation of the format (35 mm sideways, instant mini upright …); a photo in the other
 * orientation is rotated by the drawer together with the border.
 */
object FilmBorderLayout {

    /** Border kinds (docs/31 §2). */
    enum class Style(val family: Family) {
        NEGATIVE_35(Family.SMALL),     // 35 mm negative: orange mask, perforation, edge lettering, barcode
        SLIDE_35(Family.SMALL),        // 35 mm slide: black, yellowish lettering
        BW_35(Family.SMALL),           // 35 mm B/W: black, gray lettering
        SPROCKET_35(Family.SMALL),     // 35 mm film exposed over its full width, perforation in the image
        SLIDE_MOUNT(Family.MOUNT),     // slide in a 50 × 50 mm mount
        LANTERN_SLIDE(Family.GLASS),   // glass lantern slide: whole photo in a paper mask, binding tape
        MEDIUM_66(Family.MEDIUM),      // 120 6 × 6
        MEDIUM_67(Family.MEDIUM),      // 120 6 × 7
        INSTANT_SQUARE(Family.INSTANT),// instant square
        INSTANT_MINI(Family.INSTANT),  // instant small (upright)
        INSTANT_WIDE(Family.INSTANT),  // instant wide
        SHEET_45(Family.SHEET),        // sheet film 4 × 5 with notch code
    }

    enum class Family { SMALL, MOUNT, GLASS, MEDIUM, INSTANT, SHEET }

    /** Hole of the perforation or notch; [round] = corner radius. */
    data class Hole(val rect: Rect, val round: Float)

    /** Notch on sheet film: shape and position (center at the edge). */
    enum class NotchShape { V, U, SQUARE }
    data class Notch(val shape: NotchShape, val center: Float, val size: Float)

    /**
     * [width] × [height]: whole area (piece of film, mount, card, sheet). [window]: image window. [holes]: perforation.
     * [bands]: strips for edge lettering (top, bottom). [notches]: notches at the top edge (sheet film only).
     */
    data class Layout(
        val style: Style,
        val width: Float,
        val height: Float,
        val window: Rect,
        val windowRound: Float,
        val holes: List<Hole> = emptyList(),
        val topBand: Rect? = null,
        val bottomBand: Rect? = null,
        val notches: List<Notch> = emptyList(),
        val textSize: Float,
    )

    // 35 mm (ISO 1007, SMPTE 139): KS hole 2.794 × 1.981 mm, pitch 4.75 mm, radius 0.51 mm, 8 holes per frame
    const val FILM_35 = 35f
    const val PITCH_35 = 4.75f
    const val HOLE_LONG = 2.794f
    const val HOLE_ACROSS = 1.981f
    const val HOLE_ROUND = 0.51f
    const val HOLES_INNER = 25.4f       // distance of the inner hole edges
    const val FRAME_35 = 8 * PITCH_35   // 38 mm from frame to frame

    /**
     * [length]: length of the piece of film in mm (35 mm and 120 only); null = one frame with half a gap on each side. In
     * the mode "Bild bis an den Rand" (image to the edge) the drawer adapts the length to the aspect ratio of the photo.
     */
    fun layout(style: Style, length: Float? = null): Layout = when (style) {
        Style.NEGATIVE_35, Style.SLIDE_35, Style.BW_35, Style.SPROCKET_35 -> small(style, length)
        Style.SLIDE_MOUNT -> Layout(style, 50f, 50f, rect(8f, 13.5f, 34f, 23f), 0.8f, textSize = 2.2f,
            bottomBand = Rect(8f, 39f, 42f, 46f))
        Style.LANTERN_SLIDE -> lanternSlide(1.5f)  // default 3:2; FilmBorders.render takes the photo's ratio
        Style.MEDIUM_66 -> medium(style, 56f, length)
        Style.MEDIUM_67 -> medium(style, 70f, length)
        // Instant: own proportions (not the dimensions of commercially available cards), border almost uniform
        Style.INSTANT_SQUARE -> Layout(style, 92f, 96f, rect(6f, 6f, 80f, 80f), 0.3f, textSize = 3f,
            bottomBand = Rect(6f, 86f, 86f, 96f))
        Style.INSTANT_MINI -> Layout(style, 58f, 77f, rect(5f, 5f, 48f, 64f), 1.2f, textSize = 2.4f,
            bottomBand = Rect(5f, 69f, 53f, 77f))
        Style.INSTANT_WIDE -> Layout(style, 106f, 77f, rect(5f, 5f, 96f, 64f), 1.2f, textSize = 2.6f,
            bottomBand = Rect(5f, 69f, 101f, 77f))
        // Sheet film 4 × 5 (≈ 100 × 125 mm), upright, image in the holder ≈ 94 × 119 mm, notches top right
        Style.SHEET_45 -> Layout(style, 100f, 125f, rect(3f, 3.5f, 94f, 119f), 0.4f, textSize = 2f,
            notches = listOf(Notch(NotchShape.V, 92f, 2.6f), Notch(NotchShape.U, 87.5f, 2.4f),
                Notch(NotchShape.SQUARE, 83f, 2.2f)),
            bottomBand = Rect(3f, 122.5f, 97f, 125f))
    }

    // Glass lantern slide: plates 3¼ × 3¼ and 3¼ × 4 inch. Formats and construction are facts from museum and library
    // descriptions; width of mask and tape and the rounding are the defaults of the module lantern_slide, own choices
    // (README there)
    const val SLIDE_SHORT = 82.55f      // mm, 3¼ inch
    const val SLIDE_LONG = 101.6f       // mm, 4 inch
    const val SLIDE_MASK = 9f           // mm, edge of the glass to the largest opening
    const val SLIDE_CORNER = 0.15f      // corner radius, share of half the short side of the opening
    const val SLIDE_TAPE = 5f           // mm, binding tape from the edge of the glass inward

    /**
     * Lantern slide for a photo with the aspect ratio [photo] (width : height): the plate whose largest opening fits
     * this ratio better, the longer one turned with the photo. The opening has the ratio of the photo, so the photo is
     * not cropped; the paper mask takes the rest of the plate.
     */
    fun lanternSlide(photo: Float): Layout {
        val short = SLIDE_SHORT - 2 * SLIDE_MASK
        val long = SLIDE_LONG - 2 * SLIDE_MASK
        val ratio = max(photo, 1 / photo)
        val square = ratio * ratio < long / short  // ratio nearer to 1 than to long : short (compared as factors)
        val w = if (!square && photo > 1f) SLIDE_LONG else SLIDE_SHORT
        val h = if (!square && photo < 1f) SLIDE_LONG else SLIDE_SHORT
        val ww = min(w - 2 * SLIDE_MASK, (h - 2 * SLIDE_MASK) * photo)
        val wh = ww / photo
        return Layout(Style.LANTERN_SLIDE, w, h, rect((w - ww) / 2f, (h - wh) / 2f, ww, wh),
            SLIDE_CORNER * min(ww, wh) / 2f, textSize = 2f)
    }

    private fun small(style: Style, length: Float?): Layout {
        // One frame with half a gap each on the left and right: 38 mm long, 35 mm wide (or [length] long)
        val w = length ?: FRAME_35
        val h = FILM_35
        val inner = (h - HOLES_INNER) / 2f          // inner hole edge from the border
        val outer = inner - HOLE_ACROSS             // outer hole edge = width of the lettering strip
        val window = when {
            style == Style.SPROCKET_35 -> rect(0f, 0f, w, h)  // no film gate: the image covers the film edge to edge
            length == null -> rect((w - 36f) / 2f, (h - 24f) / 2f, 36f, 24f)
            else -> rect(1f, (h - 24f) / 2f, w - 2f, 24f)
        }
        val n = (w / PITCH_35).toInt()
        val start = (w - n * PITCH_35) / 2f
        val holes = (0 until n).flatMap { i ->
            val x = start + (i + 0.5f) * PITCH_35 - HOLE_LONG / 2f
            listOf(Hole(Rect(x, outer, x + HOLE_LONG, inner), HOLE_ROUND),
                Hole(Rect(x, h - inner, x + HOLE_LONG, h - outer), HOLE_ROUND))
        }
        return Layout(style, w, h, window, 0.25f, holes, topBand = Rect(0f, 0f, w, outer),
            bottomBand = Rect(0f, h - outer, w, h), textSize = 1.35f)
    }

    private fun medium(style: Style, frame: Float, length: Float?): Layout {
        // 120: 61 mm wide, image 56 mm high, border ≈ 2.5 mm, between the images ≈ 4 mm
        val gap = 4f
        val w = length ?: (frame + gap)
        val h = 61f
        return Layout(style, w, h, rect(gap / 2f, 2.5f, w - gap, 56f), 0.6f, topBand = Rect(0f, 0f, w, 2.5f),
            bottomBand = Rect(0f, h - 2.5f, w, h), textSize = 1.6f)
    }

    private fun rect(x: Float, y: Float, w: Float, h: Float) = Rect(x, y, x + w, y + h)

    /** Is the image window sideways? A portrait photo in a sideways window rotates the border (and vice versa). */
    fun rotateFor(style: Style, photoWidth: Int, photoHeight: Int): Boolean {
        if (style == Style.INSTANT_SQUARE) return false  // card stays upright, the image is almost square
        if (style == Style.LANTERN_SLIDE) return false  // the plate follows the photo
        val l = layout(style)
        if (l.window.width == l.window.height) return false
        return (photoWidth > photoHeight) != (l.window.width > l.window.height)
    }

    /**
     * Barcode in the style of the edge code (clock and data track, per half frame): widths of the bars in mm from the
     * film name, so that the same film always has the same code. Not a real DX code.
     */
    fun barcode(seed: String, bars: Int = 23): List<Boolean> {
        var h = seed.hashCode().toLong() and 0xffffffffL
        return List(bars) { i ->
            if (i == 0 || i == bars - 1) true else {
                h = (h * 1103515245L + 12345L) and 0x7fffffffL
                (h shr 16) and 1L == 1L
            }
        }
    }

    /** Suggestion by the film type in the pack (`type`): negative, slide, black-and-white. */
    fun defaultFor(type: String?): Style = when (type) {
        "reversal" -> Style.SLIDE_35
        "bw" -> Style.BW_35
        else -> Style.NEGATIVE_35  // negative, motion-picture film (daylight, tungsten)
    }
}
