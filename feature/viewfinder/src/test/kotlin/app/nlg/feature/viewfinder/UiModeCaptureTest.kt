package app.nlg.feature.viewfinder

import app.nlg.core.media.Roll
import app.nlg.core.settings.Aspect
import app.nlg.core.settings.HdrMode
import app.nlg.core.settings.UiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Capture techniques and formats by mode (docs/34 §1 point 4, §3.1). */
class UiModeCaptureTest {
    private val chosen = CaptureChoices(HdrMode.BRACKET, LongPlan(4.0, trails = true),
        double = 2, roll = Roll("r1", "warm400", "neutral", 36))

    @Test
    fun simpleRunsOnAutomaticAndOff() {
        val e = effectiveCapture(chosen, UiMode.SIMPLE)
        assertEquals(HdrMode.AUTO, e.hdr)
        assertNull(e.long)
        assertNull(e.double)
        assertNull(e.roll)  // paused
    }

    @Test
    fun simpleHdrFollowsItsOwnChoiceNotThePro() {
        for (m in HdrMode.entries) {
            assertEquals(HdrMode.AUTO, effectiveCapture(chosen.copy(hdr = m), UiMode.SIMPLE).hdr)
            assertEquals(HdrMode.OFF, effectiveCapture(chosen.copy(hdr = m, hdrSimpleOff = true), UiMode.SIMPLE).hdr)
        }
        // Simple off does not touch the Pro choice
        assertEquals(HdrMode.BRACKET, effectiveCapture(chosen.copy(hdrSimpleOff = true), UiMode.PRO).hdr)
    }

    @Test
    fun proKeepsTheChosenValues() {
        assertEquals(chosen, effectiveCapture(chosen, UiMode.PRO))
    }

    @Test
    fun simpleFormatChipCyclesFourFormats() {
        var a = Aspect.R3_2
        val seen = mutableListOf<Aspect>()
        repeat(4) { a = nextAspect(a, pro = false); seen += a }
        assertEquals(listOf(Aspect.R4_3, Aspect.R1_1, Aspect.R16_9, Aspect.R3_2), seen)
        // A Pro format continues to apply; the next tap jumps to 3:2
        assertEquals(Aspect.R3_2, nextAspect(Aspect.R65_24, pro = false))
        assertEquals(Aspect.R5_4, nextAspect(Aspect.R1_1, pro = true))
    }
}
