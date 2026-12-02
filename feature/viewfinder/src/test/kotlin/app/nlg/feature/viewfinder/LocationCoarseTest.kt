package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Test

/** "Ungefähr" (approximate, docs/09 §3.5): two decimal places, about 1 km. */
class LocationCoarseTest {
    @Test
    fun roundsToTwoDecimals() {
        assertEquals(52.52, coarse(52.5249), 0.0)
        assertEquals(13.41, coarse(13.4061), 0.0)
        assertEquals(48.0, coarse(47.9973), 0.0)
    }

    @Test
    fun negativeValuesRoundToTheNearest() {
        assertEquals(-0.13, coarse(-0.126), 0.0)
        assertEquals(-0.12, coarse(-0.124), 0.0)
        assertEquals(-122.42, coarse(-122.4194), 0.0)
    }
}
