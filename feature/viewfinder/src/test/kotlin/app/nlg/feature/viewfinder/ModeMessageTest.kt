package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Test
import app.nlg.core.design.R as DesignR

/** Snackbar text after a mode switch (docs/34 §2.3). */
class ModeMessageTest {
    @Test
    fun proIgnoresRollAndLong() {
        assertEquals(DesignR.string.mode_pro_on, modeMessage(toPro = true, rollLoaded = true, longChosen = true))
    }

    @Test
    fun simpleNamesWhatStops() {
        assertEquals(DesignR.string.mode_simple_on, modeMessage(toPro = false, rollLoaded = false, longChosen = false))
        assertEquals(DesignR.string.mode_simple_on_roll, modeMessage(toPro = false, rollLoaded = true, longChosen = false))
        assertEquals(DesignR.string.mode_simple_on_long, modeMessage(toPro = false, rollLoaded = false, longChosen = true))
        // Both: one note names the roll and the long exposure
        assertEquals(DesignR.string.mode_simple_on_roll_long, modeMessage(toPro = false, rollLoaded = true, longChosen = true))
    }
}
