package app.nlg.core.media

import app.nlg.core.media.FilmBorderLayout.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Geometry of the film borders (docs/31 §2) against the dimensions of real films and prints. */
class FilmBorderLayoutTest {

    private val card = { l: FilmBorderLayout.Layout -> ContactSheetLayout.Rect(0f, 0f, l.width, l.height) }

    @Test
    fun windowsHaveTheRealSizes() {
        fun size(s: Style) = FilmBorderLayout.layout(s).window.let { it.width to it.height }
        assertEquals(36f to 24f, size(Style.NEGATIVE_35))
        assertEquals(34f to 23f, size(Style.SLIDE_MOUNT))
        assertEquals(56f to 56f, size(Style.MEDIUM_66))
        assertEquals(70f to 56f, size(Style.MEDIUM_67))
        assertEquals(80f to 80f, size(Style.INSTANT_SQUARE))
        assertEquals(48f to 64f, size(Style.INSTANT_MINI))
        assertEquals(96f to 64f, size(Style.INSTANT_WIDE))
        assertEquals(94f to 119f, size(Style.SHEET_45))
    }

    @Test
    fun everythingInsideTheCard() {
        for (s in Style.entries) {
            val l = FilmBorderLayout.layout(s)
            assertTrue("$s window", l.window.inside(card(l), 0f))
            l.holes.forEach { assertTrue("$s hole", it.rect.inside(card(l), 0f)) }
            listOfNotNull(l.topBand, l.bottomBand).forEach { assertTrue("$s strip", it.inside(card(l), 0f)) }
        }
    }

    @Test
    fun perforationLikeKs() {
        val l = FilmBorderLayout.layout(Style.NEGATIVE_35)
        assertEquals(16, l.holes.size)  // 8 per frame, top and bottom
        val top = l.holes.filter { it.rect.top < l.height / 2 }.sortedBy { it.rect.left }
        top.zipWithNext().forEach { (a, b) -> assertEquals(4.75f, b.rect.left - a.rect.left, 1e-4f) }
        assertEquals(2.794f, top.first().rect.width, 1e-4f)
        assertEquals(1.981f, top.first().rect.height, 1e-4f)
        // Holes lie outside the image, the edge lettering outside the holes
        l.holes.forEach { assertFalse(it.rect.overlaps(l.window)) }
        assertTrue(l.topBand!!.bottom <= top.first().rect.top + 1e-4f)
        assertEquals(25.4f, l.height - 2 * top.first().rect.bottom, 1e-3f)
    }

    @Test
    fun imageOverPerforationCoversTheWholeFilm() {
        // 3:2 photo on film of 35 mm width: strip as long as the photo, the image reaches all film edges
        val l = FilmBorderLayout.layout(Style.SPROCKET_35, 35f * 1.5f)
        assertEquals(card(l), l.window)
        assertEquals(35f, l.height, 0f)
        assertEquals(1.5f, l.width / l.height, 1e-5f)
        l.holes.forEach { assertTrue(it.rect.inside(l.window, 0f)) }  // the perforation lies in the image
        // same perforation as the film with a border
        assertEquals(FilmBorderLayout.layout(Style.NEGATIVE_35, 35f * 1.5f).holes, l.holes)
        assertTrue(FilmBorderLayout.rotateFor(Style.SPROCKET_35, 3000, 4000))  // portrait: film runs vertically
        assertFalse(FilmBorderLayout.rotateFor(Style.SPROCKET_35, 4000, 3000))
    }

    @Test
    fun instantHasNoWideBottomMargin() {
        for (s in listOf(Style.INSTANT_SQUARE, Style.INSTANT_MINI, Style.INSTANT_WIDE)) {
            val l = FilmBorderLayout.layout(s)
            assertTrue(s.name, l.height - l.window.bottom < 2f * l.window.top)
        }
    }

    @Test
    fun rotation() {
        assertTrue(FilmBorderLayout.rotateFor(Style.NEGATIVE_35, 3000, 4000))   // portrait: film runs vertically
        assertFalse(FilmBorderLayout.rotateFor(Style.NEGATIVE_35, 4000, 3000))
        assertFalse(FilmBorderLayout.rotateFor(Style.INSTANT_SQUARE, 4000, 3000))  // card stays upright
        assertTrue(FilmBorderLayout.rotateFor(Style.INSTANT_MINI, 4000, 3000))
        assertFalse(FilmBorderLayout.rotateFor(Style.MEDIUM_66, 3000, 4000))
    }

    @Test
    fun suggestionByFilmType() {
        assertEquals(Style.NEGATIVE_35, FilmBorderLayout.defaultFor("color-negative"))
        assertEquals(Style.SLIDE_35, FilmBorderLayout.defaultFor("reversal"))
        assertEquals(Style.BW_35, FilmBorderLayout.defaultFor("bw"))
        assertEquals(FilmBorderLayout.barcode("WARM 400"), FilmBorderLayout.barcode("WARM 400"))
    }
}
