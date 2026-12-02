package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatic focus point (docs/18 §2.2–2.3, §4). */
class AutoFocusPickerTest {
    private val small = ViewFace(0.2f, 0.3f, 0.10f, 0.10f, id = 1)
    private val big = ViewFace(0.7f, 0.6f, 0.20f, 0.25f, id = 2)

    /** Report faces over [ms] milliseconds every 100 ms, from [from]; returns whether the region was ever set anew. */
    private fun AutoFocusPicker.feed(faces: List<ViewFace>, from: Long, ms: Long): Boolean {
        var changed = false
        var t = from
        while (t <= from + ms) {
            changed = update(faces, t) || changed
            t += 100
        }
        return changed
    }

    @Test
    fun largestFaceAfterItWasSeenLongEnough() {
        val p = AutoFocusPicker()
        assertFalse(p.update(listOf(small, big), 0))
        assertFalse(p.update(listOf(small, big), 200))
        assertNull("adopted too early", p.point)
        assertTrue(p.update(listOf(small, big), 300))
        assertEquals(2, p.point!!.id)
        assertEquals(2, p.region!!.id)
    }

    @Test
    fun similarSizeTakesTheOneNearerToTheCenter() {
        val left = ViewFace(0.15f, 0.5f, 0.20f, 0.20f, id = 1)
        val middle = ViewFace(0.55f, 0.5f, 0.19f, 0.19f, id = 2)  // 10 % smaller, but central
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(left, middle), 0)
        assertEquals(2, p.point!!.id)
    }

    @Test
    fun keepsItsFaceUntilAnotherIsMuchBigger() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(small), 0)
        assertEquals(1, p.point!!.id)
        // 1.4× as large: stays with the first
        val larger = ViewFace(0.7f, 0.6f, 0.1183f, 0.1183f, id = 3)
        p.update(listOf(small, larger), 100)
        assertEquals(1, p.point!!.id)
        // 4× as large: switches
        p.update(listOf(small, big), 200)
        assertEquals(2, p.point!!.id)
    }

    @Test
    fun switchingToABiggerFaceWaitsTheAdoptTime() {
        val p = AutoFocusPicker()
        p.feed(listOf(small), 0, 400)
        assertEquals(1, p.point!!.id)
        p.update(listOf(small, big), 500)
        assertEquals("sofort gewechselt", 1, p.point!!.id)
        p.update(listOf(small, big), 800)
        assertEquals(2, p.point!!.id)
    }

    @Test
    fun lostFaceIsHeldForOneSecondThenCenter() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(big), 0)
        assertFalse(p.update(emptyList(), 500))
        assertEquals(2, p.point!!.id)
        assertFalse(p.update(emptyList(), 1_000))
        assertTrue(p.update(emptyList(), 1_100))
        assertNull(p.point)
        assertNull(p.region)
    }

    @Test
    fun smallMovesFollowTheRingButNotTheCamera() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(big), 0)
        val moved = big.copy(u = big.u + 0.03f)
        assertFalse("camera anew on small movement", p.feed(listOf(moved), 100, 1_000))
        assertEquals(moved.u, p.point!!.u, 0.005f)  // the circle arrives (damped, to within a fifth of the threshold)
        assertEquals(big.u, p.region!!.u, 1e-6f)    // the region stays
        val far = big.copy(u = big.u + 0.08f)
        assertTrue(p.feed(listOf(far), 1_200, 1_000))
        assertTrue("region not updated", p.region!!.u > big.u + 0.04f)  // set anew from 5 % distance
    }

    @Test
    fun withoutIdsFacesAreMatchedByOverlap() {
        val p = AutoFocusPicker(adoptMs = 0)
        val a = big.copy(id = -1)
        p.update(listOf(a), 0)
        val b = a.copy(u = a.u + 0.03f)
        assertFalse(p.update(listOf(b), 100))
        assertTrue("did not follow", p.point!!.u > a.u && p.point!!.u <= b.u)
    }

    /** Seen on the Pixel: the rectangles jitter by a few pixels with a still head; the circle stays put. */
    @Test
    fun jitterDoesNotMoveTheRing() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(big), 0)
        val noise = listOf(0.008f, -0.01f, 0.012f, -0.006f, 0.01f, -0.012f)
        noise.forEachIndexed { k, d ->
            assertFalse(p.update(listOf(big.copy(u = big.u + d, v = big.v - d, width = big.width * (1f + d))), 100L * (k + 1)))
            assertEquals(big.u, p.point!!.u, 1e-6f)
            assertEquals(big.v, p.point!!.v, 1e-6f)
            assertEquals(big.width, p.point!!.width, 1e-6f)
        }
    }

    // --- Eyes (docs/18 §7) ---
    private fun withEyes(face: ViewFace, shift: Float) = face.copy(eyes = listOf(
        ViewPoint(face.u - face.width * 0.2f + face.width * shift, face.v - face.height * 0.1f),
        ViewPoint(face.u + face.width * 0.2f + face.width * shift, face.v - face.height * 0.1f)))
    private val portrait = ViewFace(0.4f, 0.45f, 0.3f, 0.35f, id = 7)

    @Test
    fun largeFaceFocusesOnTheNearerEye() {
        val p = AutoFocusPicker(adoptMs = 0)
        // Head looks to the right: eyes move to the right, the nearer one is the left one
        p.update(listOf(withEyes(portrait, 0.1f)), 0)
        val left = p.eye!!
        assertTrue(left.u < portrait.u + portrait.width * 0.1f)
        assertEquals(portrait.width * 0.4f, p.eyeSpan, 1e-4f)
        assertEquals(left, p.regionEye)
        // Head turns to the left: the right eye, and the camera gets the new region
        assertTrue("camera not on the other eye", p.feed(listOf(withEyes(portrait, -0.1f)), 100, 1_000))
        assertTrue(p.eye!!.u > portrait.u)
        assertTrue(p.regionEye!!.u > portrait.u)
    }

    @Test
    fun frontalFaceKeepsItsEye() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(withEyes(portrait, 0.1f)), 0)
        val chosen = p.eye!!.u < portrait.u
        // frontal with slight wobble: stays with the chosen eye
        listOf(0.02f, -0.03f, 0.01f, -0.02f).forEachIndexed { k, s ->
            p.update(listOf(withEyes(portrait, s)), 100L * (k + 1))
            assertEquals(chosen, p.eye!!.u < portrait.u)
        }
    }

    @Test
    fun smallFacesAndFacesWithoutEyesUseTheFaceCenter() {
        val p = AutoFocusPicker(adoptMs = 0)
        p.update(listOf(withEyes(portrait.copy(width = 0.1f, height = 0.12f), 0.1f)), 0)
        assertNotNull(p.point)
        assertNull("eyes with a small face", p.eye)
        val q = AutoFocusPicker(adoptMs = 0)
        q.update(listOf(portrait), 0)  // tier SIMPLE: no eyes
        assertNull(q.eye)
        assertNull(q.regionEye)
    }

    @Test
    fun lowScoresAndFacesOutsideTheFrameDoNotCount() {
        val p = AutoFocusPicker(adoptMs = 0)
        assertFalse(p.update(listOf(big.copy(score = 30)), 0))
        assertNull(p.point)
        // 1:1 mask on a portrait image: covered at top and bottom
        val square = ViewArea(0f, 0.2f, 1f, 0.8f)
        assertFalse(p.update(listOf(ViewFace(0.5f, 0.1f, 0.2f, 0.1f, id = 4)), 100, square))
        assertNull(p.point)
        assertTrue(p.update(listOf(ViewFace(0.5f, 0.5f, 0.2f, 0.1f, id = 5)), 200, square))
    }

    @Test
    fun ringRadiusFollowsTheFaceWithinBounds() {
        val face = ViewFace(0.5f, 0.5f, 0.2f, 0.15f)
        assertEquals(125f, AutoFocusPicker.ringRadius(face, 1000f, 1000f, 50f, 200f), 1e-3f)
        assertEquals(50f, AutoFocusPicker.ringRadius(face.copy(width = 0.01f, height = 0.01f), 1000f, 1000f, 50f, 200f), 1e-3f)
        assertEquals(200f, AutoFocusPicker.ringRadius(face.copy(width = 0.9f, height = 0.9f), 1000f, 1000f, 50f, 200f), 1e-3f)
    }
}
