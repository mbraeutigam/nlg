package app.nlg.core.media

import kotlin.math.ceil
import kotlin.math.min

/**
 * Geometry of the contact sheet (docs/24 §3), without Android: strips with images in the film format on a sheet.
 * All dimensions in pixels of the sheet. Images always lie sideways in the strip (portrait is rotated when drawing).
 */
object ContactSheetLayout {

    /** Border of the strip: perforation (35 mm), narrow border (medium format) or notch (large format). */
    enum class Gauge { SMALL, MEDIUM, LARGE }

    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
        fun overlaps(o: Rect) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    }

    data class Cell(val frame: Rect, val number: Int, val index: Int)
    data class Strip(val bounds: Rect, val cells: List<Cell>, val rotationDeg: Float)
    data class Sheet(val width: Int, val height: Int, val gauge: Gauge, val strips: List<Strip>, val caption: Rect,
                     val band: Float, val gap: Float)

    /** 35 mm from 1.4 : 1 (also 16:9 and panorama), 5:4 large format, otherwise medium format. */
    fun gaugeFor(aspect: Double): Gauge = when {
        aspect >= 1.4 -> Gauge.SMALL
        kotlin.math.abs(aspect - 1.25) < 0.02 -> Gauge.LARGE
        else -> Gauge.MEDIUM
    }

    fun perStrip(gauge: Gauge): Int = when (gauge) { Gauge.SMALL -> 6; Gauge.MEDIUM -> 3; Gauge.LARGE -> 2 }

    /**
     * [numbers]: frame numbers in order; [aspect]: long : short side of the images (≥ 1). Sheet [width] × [height].
     * Strips of [perStrip] images, starting at the top; room for the lettering at the bottom.
     */
    fun compute(numbers: List<Int>, aspect: Double, width: Int = 4000, height: Int = 5000, seed: Long = 7L): Sheet {
        require(numbers.isNotEmpty() && aspect >= 1.0)
        val gauge = gaugeFor(aspect)
        val n = perStrip(gauge)
        // Proportions as on film: 35 mm 24 mm image height, 5.5 mm border per side, 2 mm web
        val bandRatio = when (gauge) { Gauge.SMALL -> 5.5f / 24f; Gauge.MEDIUM -> 0.10f; Gauge.LARGE -> 0.06f }
        val gapRatio = when (gauge) { Gauge.SMALL -> 2f / 36f; Gauge.MEDIUM -> 0.06f; Gauge.LARGE -> 0.08f }
        val margin = width * 0.06f
        val captionH = height * 0.05f
        val strips = ceil(numbers.size / n.toDouble()).toInt()
        val usableW = width - 2 * margin
        val usableH = height - 2 * margin - captionH
        val a = aspect.toFloat()
        // Image width from the width; if the height does not fit, from the height (spacing between strips ¼ image height)
        var fw = usableW / (n + (n + 1) * gapRatio)
        val stripHFor = { w: Float -> (w / a) * (1 + 2 * bandRatio) }
        val totalH = { w: Float -> strips * stripHFor(w) + (strips - 1) * (w / a) * 0.25f }
        if (totalH(fw) > usableH) fw *= usableH / totalH(fw)
        val fh = fw / a
        val band = fh * bandRatio
        val gap = fw * gapRatio
        val stripW = n * fw + (n + 1) * gap
        val stripH = fh + 2 * band
        val rnd = java.util.Random(seed)
        val out = ArrayList<Strip>(strips)
        var y = margin
        for (s in 0 until strips) {
            val x0 = margin + (usableW - stripW) / 2 + (rnd.nextFloat() - 0.5f) * gap  // laid on by hand
            val cells = (0 until n).mapNotNull { i ->
                val idx = s * n + i
                if (idx >= numbers.size) return@mapNotNull null
                val l = x0 + gap + i * (fw + gap)
                Cell(Rect(l, y + band, l + fw, y + band + fh), numbers[idx], idx)
            }
            // Strip ends after the last image (short remainder at the end of the roll)
            val right = min(x0 + stripW, cells.last().frame.right + gap)
            out += Strip(Rect(x0, y, right, y + stripH), cells, (rnd.nextFloat() - 0.5f) * 0.8f)
            y += stripH + fh * 0.25f
        }
        val caption = Rect(margin, height - margin - captionH, width - margin, height - margin)
        return Sheet(width, height, gauge, out, caption, band, gap)
    }
}
