package app.nlg

import android.Manifest
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.media.PhotoStore
import app.nlg.core.media.RecipeFocus
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewFace
import app.nlg.feature.viewfinder.ViewPoint
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focus circle and automatic focus point (docs/18 §4). The emulator does not detect faces; they are fed in as by the
 * camera (viewfinder coordinates), the path afterwards (selection, area, circle, recipe) is the same.
 */
@RunWith(AndroidJUnit4::class)
class AutoFocusTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val context = instr.targetContext
    private val face = ViewFace(0.3f, 0.35f, 0.18f, 0.22f, score = 90, id = 7)

    private fun withViewfinder(block: (ViewfinderController) -> Unit) {
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 30_000 && ((ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10 ||
                    ViewfinderDiagnostics.active?.effectiveSettings() == null)) {
                Thread.sleep(250)
                waited += 250
            }
            val c = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", c)
            // The tests run on the rear camera; faces are on there only with "always" (default: front only)
            instr.runOnMainSync { c!!.setAutoFocusMode(app.nlg.core.settings.AutoFocusMode.ALWAYS_FACES) }
            try {
                block(c!!)
            } finally {
                instr.runOnMainSync { c!!.setAutoFocusMode(app.nlg.core.settings.AutoFocusMode.FRONT_FACES) }
            }
        }
    }

    /** Report faces like the camera: every 100 ms for [ms] milliseconds. */
    private fun feed(c: ViewfinderController, faces: List<ViewFace>, ms: Long) {
        var t = 0L
        while (t <= ms) {
            instr.runOnMainSync { c.injectFaces(faces) }
            Thread.sleep(100)
            t += 100
        }
    }

    @Test
    fun ringJumpsToAFaceAndBackToTheCenter() = withViewfinder { c ->
        // Idle: circle in the center, no point
        assertNull(c.focusPoint)
        assertNull(c.autoPoint)
        // One face, detected for longer than 300 ms: the circle jumps there
        feed(c, listOf(face), 600)
        assertEquals(7, c.autoPoint?.id)
        assertEquals(face.u, c.autoPoint!!.u, 1e-6f)
        // Photo carries the face point
        if (c.cameraInfo?.hasRaw == true) {
            runBlocking { c.takePhoto() }
            val state = c.capture.state.value as CaptureState.Saved
            val recipe = PhotoStore(context).readRecipe(state.dng)!!
            assertEquals(RecipeFocus.FACE, recipe.focus?.source)
            assertEquals(face.u.toDouble(), recipe.focus!!.x, 1e-4)
            runBlocking { c.capture.service.store.delete(state.dng) }
        }
        // Face gone: held for 1 s, then back to center (see it once more first: the photo takes long in the emulator)
        feed(c, listOf(face), 600)  // re-acquire after the photo if needed (≥ 300 ms)
        assertEquals(7, c.autoPoint?.id)
        feed(c, emptyList(), 100)  // right after: still held (the emulator is sluggish after the photo, longer pauses distort)
        assertEquals(7, c.autoPoint?.id)
        feed(c, emptyList(), 900)
        assertNull(c.autoPoint)
    }

    @Test
    fun tapGoesBeforeFaces() = withViewfinder { c ->
        feed(c, listOf(face), 600)
        assertNotNull(c.autoPoint)
        instr.runOnMainSync { c.focusAt(0.7f, 0.7f, lockExposure = false) }
        assertNull("Tapping displaces the face", c.autoPoint)
        feed(c, listOf(face), 600)
        assertNull("Face takes over while tapping", c.autoPoint)
        assertEquals(0.7f, c.focusPoint!!.u, 1e-6f)
        instr.runOnMainSync { c.clearFocus() }
        feed(c, listOf(face), 600)
        assertEquals(7, c.autoPoint?.id)
    }

    /** Eye focus (docs/18 §7): large face with eyes → the nearer eye, in the recipe as `eye`. */
    @Test
    fun largeFaceWithEyesFocusesOnTheNearerEye() = withViewfinder { c ->
        // Head looks to the right (eyes shifted to the right): the left eye is the nearer one
        val portrait = ViewFace(0.45f, 0.45f, 0.35f, 0.3f, score = 95, id = 3,
            eyes = listOf(ViewPoint(0.41f, 0.40f), ViewPoint(0.55f, 0.40f)))
        feed(c, listOf(portrait), 600)
        assertEquals(3, c.autoPoint?.id)
        assertEquals(0.41f, c.autoEye!!.u, 1e-3f)
        if (c.cameraInfo?.hasRaw == true) {
            runBlocking { c.takePhoto() }
            val state = c.capture.state.value as CaptureState.Saved
            val recipe = PhotoStore(context).readRecipe(state.dng)!!
            assertEquals(RecipeFocus.EYE, recipe.focus?.source)
            assertEquals(0.41, recipe.focus!!.x, 1e-2)
            runBlocking { c.capture.service.store.delete(state.dng) }
        }
        // small face: only the face center
        feed(c, listOf(portrait.copy(width = 0.1f, height = 0.1f)), 300)
        assertNull(c.autoEye)
    }

    @Test
    fun centerOnlyIgnoresFaces() = withViewfinder { c ->
        instr.runOnMainSync { c.setAutoFocusMode(app.nlg.core.settings.AutoFocusMode.CENTER) }
        try {
            feed(c, listOf(face), 600)
            assertNull(c.autoPoint)
        } finally {
            instr.runOnMainSync { c.setAutoFocusMode(app.nlg.core.settings.AutoFocusMode.ALWAYS_FACES) }
        }
    }
}
