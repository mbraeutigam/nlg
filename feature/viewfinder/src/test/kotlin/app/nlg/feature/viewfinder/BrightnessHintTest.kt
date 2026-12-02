package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Brightness hint in the viewfinder: "EV" only in Pro (docs/34 §7). */
class BrightnessHintTest {
    @Test
    fun unitOnlyInPro() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("+0,7", brightnessHintValue(0.7f, pro = false))
            assertEquals("+0,7 EV", brightnessHintValue(0.7f, pro = true))
            assertEquals("-1,0", brightnessHintValue(-1f, pro = false))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
