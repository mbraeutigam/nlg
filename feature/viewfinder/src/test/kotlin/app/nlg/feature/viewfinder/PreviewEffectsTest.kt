package app.nlg.feature.viewfinder

import app.nlg.core.settings.PreviewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** HQ preview in the viewfinder (docs/09 §4.1) together with "Live-Vorschau" (live preview) and the quality regulation (docs/07 §9). */
class PreviewEffectsTest {
    private val none = QualityGovernor.Thermal.NONE

    @Test
    fun hqOnKeepsTheTiersAsBefore() {
        for (t in QualityTier.entries) {
            assertEquals(PreviewEffects(true, t.adjacency, t.halation, t.surfaceScale), PreviewEffects.of(t, hq = true))
        }
    }

    @Test
    fun hqOffSwitchesExtrasOffOnEveryTierButKeepsTheSurface() {
        for (t in QualityTier.entries) {
            val e = PreviewEffects.of(t, hq = false)
            assertFalse(e.hq)
            assertEquals(0f, e.adjacency)
            assertEquals(0f, e.halation)
            assertEquals(t.surfaceScale, e.surfaceScale)  // the regulation may still shrink the surface
        }
    }

    @Test
    fun offWinsOverPreviewModeMax() {
        val e = PreviewEffects.of(previewTier(PreviewMode.MAX, QualityTier.L0, none), hq = false)
        assertEquals(PreviewEffects(false, 0f, 0f, 1f), e)
    }

    @Test
    fun saverStillShrinksTheSurfaceWithHqOff() {
        val e = PreviewEffects.of(previewTier(PreviewMode.SAVER, QualityTier.L0, none), hq = false)
        assertEquals(PreviewEffects(false, 0f, 0f, QualityTier.L2.surfaceScale), e)
    }

    @Test
    fun previewTierFollowsTheSetting() {
        assertEquals(QualityTier.L0, previewTier(PreviewMode.MAX, QualityTier.L2, none))
        assertEquals(QualityTier.L3, previewTier(PreviewMode.MAX, QualityTier.L0, QualityGovernor.Thermal.SEVERE))
        assertEquals(QualityTier.L2, previewTier(PreviewMode.SAVER, QualityTier.L1, none))
        assertEquals(QualityTier.L3, previewTier(PreviewMode.SAVER, QualityTier.L3, none))
        assertEquals(QualityTier.L1, previewTier(PreviewMode.BALANCED, QualityTier.L1, none))
    }

    @Test
    fun hqOnAtL0ComputesEverything() {
        val e = PreviewEffects.of(QualityTier.L0, hq = true)
        assertTrue(e.hq && e.adjacency == 1f && e.halation == 1f && e.surfaceScale == 1f)
    }
}
