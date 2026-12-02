package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Horizon from gravity: a start while lying down must leave no offset when raised. */
class HorizonFilterTest {
    private val g = 9.81f

    /** Gravity at roll angle [roll] (degrees) and pitch [pitch] (0 = held upright, 90 = flat). */
    private fun HorizonFilter.hold(roll: Float, pitch: Float, seconds: Float = 1f) {
        val r = Math.toRadians(roll.toDouble())
        val p = Math.toRadians(pitch.toDouble())
        val inPlane = g * cos(p).toFloat()
        repeat((seconds / 0.02f).toInt()) {
            update(inPlane * sin(r).toFloat(), inPlane * cos(r).toFloat(), g * sin(p).toFloat(), 0.02f)
        }
    }

    @Test
    fun uprightAfterStartingLyingDownIsLevel() {
        val f = HorizonFilter()
        f.hold(roll = 0f, pitch = 89f)    // started lying down, screen almost horizontal
        f.hold(roll = 150f, pitch = 85f)  // turned while lying down
        f.hold(roll = 0f, pitch = 0f)     // raised
        assertEquals(0f, f.roll, 0.1f)
        assertTrue(f.level)
    }

    @Test
    fun flatPhoneKeepsLastAngle() {
        val f = HorizonFilter()
        f.hold(roll = 10f, pitch = 0f)
        f.hold(roll = 120f, pitch = 89f)  // flat: roll angle undetermined, no line
        assertEquals(10f, f.roll, 0.1f)
        assertTrue(f.flat)
        f.hold(roll = 10f, pitch = 75f)   // just above the limit: stays flat (hysteresis)
        assertTrue(f.flat)
        f.hold(roll = 10f, pitch = 40f)   // raised: line is back
        assertTrue(!f.flat)
    }

    @Test
    fun followsTiltAndTakesTheShortWayAroundTheCircle() {
        val f = HorizonFilter()
        f.hold(roll = 179f, pitch = 20f)
        f.update(g * sin(Math.toRadians(-179.0)).toFloat(), g * cos(Math.toRadians(-179.0)).toFloat(), 0f, 0.02f)
        assertTrue("turns the long way: ${f.roll}", kotlin.math.abs(HorizonFilter.wrap(f.roll - 179f)) < 3f)
        f.hold(roll = 5f, pitch = 30f)
        assertEquals(5f, f.roll, 0.1f)
        assertTrue(!f.level)
    }

    @Test
    fun landscapeSnapsToo() {
        val f = HorizonFilter()
        f.hold(roll = 0f, pitch = 0f)
        assertEquals(0, f.quarter)
        f.hold(roll = 90.3f, pitch = 0f)   // turned to landscape
        assertEquals(1, f.quarter)
        assertEquals(0.3f, f.tilt, 0.05f)
        assertTrue(f.level)
        f.hold(roll = -89.6f, pitch = 10f)  // the other way round
        assertEquals(-1, f.quarter)
        assertTrue(f.level)
        f.hold(roll = 178f, pitch = 0f)     // upside down, 2° crooked
        assertEquals(2, f.quarter)
        assertEquals(-2f, f.tilt, 0.05f)
        assertTrue(!f.level)
    }

    @Test
    fun orientationSwitchesWithAGap() {
        val f = HorizonFilter()
        f.hold(roll = 50f, pitch = 0f)   // from upright at 50°: nearest landscape
        assertEquals(1, f.quarter)
        f.hold(roll = 40f, pitch = 0f)   // back below 45°, but not yet 55° away: stays
        assertEquals(1, f.quarter)
        f.hold(roll = 30f, pitch = 0f)   // 60° away from landscape: portrait
        assertEquals(0, f.quarter)
        f.hold(roll = 50f, pitch = 0f)
        assertEquals(0, f.quarter)
    }

    @Test
    fun snapsOnceWhenLevel() {
        val f = HorizonFilter()
        f.hold(roll = 3f, pitch = 0f)
        var snaps = 0
        repeat(100) { if (f.update(0f, g, 0f, 0.02f)) snaps++ }
        assertEquals(1, snaps)
    }
}
