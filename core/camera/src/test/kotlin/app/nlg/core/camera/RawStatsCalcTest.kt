package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class RawStatsCalcTest {
    private val black = 64
    private val white = 1023

    /** Row pairs: every fourth quad per row bright (above 90 %), otherwise mid gray. */
    private fun rows(width: Int, height: Int, bright: Int): List<Pair<ShortArray, ShortArray>> =
        RawStatsCalc.sampledRows(height).map {
            val r0 = ShortArray(width) { x -> (if ((x / 8) % 4 == 0) bright else 300).toShort() }
            r0 to r0.copyOf()
        }

    @Test
    fun readsEveryFourthQuadRow() {
        assertEquals(listOf(0, 8, 16, 24), RawStatsCalc.sampledRows(32))
        assertEquals(emptyList<Int>(), RawStatsCalc.sampledRows(1))
    }

    @Test
    fun clippedShareAndMedian() {
        val s = RawStatsCalc.compute(rows(64, 32, 1000), 64, black, white)
        assertEquals(0.25, s.clippedShare, 1e-9)  // a quarter of the quads read are bright
        assertEquals((300.0 - black) / (white - black), s.median, 0.05)
    }

    /**
     * At the actual exposure (2026-11-21): A frame exposed lower shows fewer clipped highlights.
     * HdrPolicy backs out the applied compensation itself; before, statsOf additionally backed it out.
     */
    @Test
    fun statsAreAtTheRealExposure() {
        val s = RawStatsCalc.compute(rows(64, 32, 300), 64, black, white)
        assertEquals(0.0, s.clippedShare, 1e-9)
        assertEquals((300.0 - black) / (white - black), s.high, 0.05)
    }

    /** Colored light (2026-11-24): red close to the white level, the quad mean far below; peak follows the brightest channel. */
    @Test
    fun peakFollowsTheBrightestChannel() {
        val red = RawStatsCalc.sampledRows(32).map {
            val r0 = ShortArray(64) { x -> (if (x % 2 == 0) 900 else 150).toShort() }  // R bright, G dark
            val r1 = ShortArray(64) { 150.toShort() }                                     // G, B dark
            r0 to r1
        }
        val s = RawStatsCalc.compute(red, 64, black, white)
        assertEquals(0.0, s.clippedShare, 1e-9)
        assertEquals((900.0 - black) / (white - black), s.peak, 0.08)
        assertEquals(s.peak, s.headroomHigh, 0.0)
        assert(s.high < s.peak / 2.0)
    }

    /** Unequal channel offsets: each CFA position is measured from its own black level, so a black frame stays black. */
    @Test
    fun blackLevelPerChannel() {
        val blacks = floatArrayOf(60f, 64f, 64f, 68f)
        val dark = RawStatsCalc.sampledRows(32).map {
            ShortArray(64) { x -> (if (x % 2 == 0) 60 else 64).toShort() } to
                ShortArray(64) { x -> (if (x % 2 == 0) 64 else 68).toShort() }
        }
        val s = RawStatsCalc.compute(dark, 64, blacks, 1023f)
        assertEquals(RawStatsCalc.LOW_FLOOR, s.high, RawStatsCalc.LOW_FLOOR)  // all quads in the lowest bin
        assertEquals(RawStatsCalc.LOW_FLOOR, s.peak, RawStatsCalc.LOW_FLOOR)
        // With one black level (60) for all channels the same frame reads as brighter than black
        val one = RawStatsCalc.compute(dark, 64, 60, 1023)
        assert(one.high > 10 * RawStatsCalc.LOW_FLOOR)
    }
}
