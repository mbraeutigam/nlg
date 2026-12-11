package app.nlg.feature.darkroom

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Size of the sharp darkroom crop from the visible part (docs/49 KT-04). */
class DetailSizeTest {
    // Pixel: image area 1344 × 1000, 12 MP photo 4000 × 3000 upright, preview fitted to 1333 × 1000
    private val box = IntSize(1344, 1000)
    private val fit = fitRect(box, 1360, 1020)

    @Test
    fun visiblePartPlusQuarter() {
        // zoom 8: visible about 1/8 of the fitted width → 4000 · 1344 / (8 · 1333) ≈ 504 px, plus 25 %
        val s = detailSize(box, 8f, fit, 4000, 3000)
        assertEquals(4000f * 1344 / (8f * fit.width) * 1.25f, s.width.toFloat(), 1f)
        assertEquals(3000f * 1000 / (8f * fit.height) * 1.25f, s.height.toFloat(), 1f)
    }

    @Test
    fun atMostTwoAndAHalfPerSide() {
        // just above the threshold the visible part is larger than the area: capped at 2.5 times the area per side
        val s = detailSize(box, 1.1f, fit, 4000, 3000)
        assertEquals(IntSize(3360, 2500), s)
    }

    @Test
    fun atMostTheImage() {
        assertEquals(IntSize(1500, 1000), detailSize(box, 1.1f, fit, 1500, 1000))
    }

    @Test
    fun keepOnlyWhileCoveringAndNotMuchLarger() {
        val want = IntSize(1000, 800)
        assertTrue(detailKeep(want, want))
        assertTrue(detailKeep(IntSize(1300, 1000), want))  // 1.6 times the area: kept
        assertFalse(detailKeep(IntSize(1500, 1200), want))  // 2.25 times the area: smaller crop
        assertFalse(detailKeep(IntSize(700, 800), want))  // no longer covers the visible width
        assertTrue(detailKeep(IntSize(800, 640), want))  // visible part (want / 1.25) still covered
    }
}
