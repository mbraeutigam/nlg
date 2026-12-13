package app.nlg.feature.viewfinder

import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.with
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Burst of the look (docs/50 C1 and #41 to #45): which effect asks for how many frames at which interval. */
class BurstPlanTest {
    private val off = Viewfinder.FilmSettings()

    @Test
    fun noBurstWithoutABurstEffect() {
        assertNull(BurstPlan.of(null))
        assertNull(BurstPlan.of(off))
        assertNull(BurstPlan.of(off.with("sequence.kind", 3f)))  // the interval switches it on
    }

    @Test
    fun trichromeTakesThreeFrames() {
        val p = BurstPlan.of(off.with("trichrome.amount", 1f).with("trichrome.interval_s", 1f))
        assertEquals(BurstPlan(3, 1.0), p)
    }

    @Test
    fun everyKindOfTheSequenceHasItsFrames() {
        val on = off.with("sequence.interval_s", 0.5f)
        val kinds = ModuleCatalog.param("sequence.kind")!!.range!!
        val frames = (kinds.start.toInt()..kinds.endInclusive.toInt()).map { BurstPlan.of(on.with("sequence.kind", it.toFloat()))!! }
        assertEquals(listOf(7, 7, 5, 4, 4), frames.map { it.frames })
        assertTrue(frames.all { it.intervalS == 0.5 && it.frames <= 1 + ViewfinderCamera.MAX_TRAILING })
    }

    @Test
    fun theSequenceGoesBeforeTheSeparation() {
        val both = off.with("trichrome.amount", 1f).with("sequence.interval_s", 0.25f).with("sequence.kind", 4f)
        assertEquals(BurstPlan(4, 0.25), BurstPlan.of(both))
    }
}
