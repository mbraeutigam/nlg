package app.nlg

import android.Manifest
import android.content.Intent
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.media.ExposurePose
import app.nlg.core.media.PhotoStore
import app.nlg.core.media.RecipeExposure
import app.nlg.core.media.Roll
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.LongPlan
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device tests for double exposure (docs/26 §9), film roll (docs/23 §7) and long exposure (docs/25 §7). */
@RunWith(AndroidJUnit4::class)
class DoubleRollLongTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    /** Double exposure, roll and long exist only in Pro (docs/34 §1). */
    @get:Rule(order = 1)
    val pro = UiModeRule(app.nlg.core.settings.UiMode.PRO)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun <T> withViewfinder(block: (ViewfinderController) -> T): T {
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        val previous = ViewfinderDiagnostics.active  // viewfinder of a previous test is being torn down
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 15_000 && (ViewfinderDiagnostics.active.let { it == null || it === previous || it.stats().frames < 10 })) {
                Thread.sleep(250)
                waited += 250
            }
            val c = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", c)
            return block(c!!)
        }
    }

    /** 2×, weighting and pose: the recipe holds EV and pose (in the sensor pose), the photo is created. */
    @Test
    fun doubleExposureWithWeightingAndPose() {
        withViewfinder { c ->
            if (!(c.cameraInfo?.hasRaw == true)) { Log.w("nlg.test", "skipped: camera without raw"); return@withViewfinder }
            runBlocking { c.setDoubleMode(null); c.setDoubleMode(2) }
            assertEquals(null, runBlocking { c.takePhoto() })
            assertEquals(1, c.doubleDone)
            c.changeDoubleBalance(1f)
            c.changeGhostPose(ExposurePose(dx = 0.1, rotDeg = 10.0))
            Thread.sleep(500)
            val uri = runBlocking { c.takePhoto() }
            assertNotNull("second exposure does not develop", uri)
            val state = c.capture.state.value as CaptureState.Saved
            val r = PhotoStore(context).readRecipe(state.dng)!!
            assertEquals(1, r.exposures.size)
            val part = r.exposures[0]
            assertEquals(-0.5, r.exposureEv!!, 1e-6)       // −1 + 1/2
            assertEquals(-1.5, part.ev!!, 1e-6)            // −1 − 1/2
            assertTrue("Pose missing", ExposurePose.shift(ExposurePose.of(part)) > 0.05)
            assertEquals(10.0, kotlin.math.abs(part.rotDeg), 1e-6)
            assertEquals(0, c.doubleDone)
            runBlocking { c.setDoubleMode(null); c.capture.service.store.delete(state.dng) }
        }
    }

    /** First exposure, new viewfinder (as after a restart), second exposure: one photo with two parts. */
    @Test
    fun pendingExposureSurvivesNewViewfinder() {
        val first = withViewfinder { c ->
            if (c.cameraInfo?.hasRaw != true) return@withViewfinder null
            runBlocking { c.setDoubleMode(null); c.setDoubleMode(2) }
            assertEquals(null, runBlocking { c.takePhoto() })
            c.capture.pendingExposures
        } ?: return Log.w("nlg.test", "skipped: camera without raw").let {}
        assertEquals(1, first)
        withViewfinder { c ->
            runBlocking { c.refreshDouble() }
            assertEquals("Partial exposure lost", 1, c.doubleDone)
            assertEquals(2, c.doubleCount)
            Thread.sleep(1_000)  // ghost image from the DNG
            assertTrue("Ghost image missing", c.viewfinderExposureCount() > 0)
            val uri = runBlocking { c.takePhoto() }
            assertNotNull(uri)
            val state = c.capture.state.value as CaptureState.Saved
            assertEquals(1, PhotoStore(context).readRecipe(state.dng)!!.exposures.size)
            runBlocking { c.setDoubleMode(null); c.capture.service.store.delete(state.dng) }
        }
    }

    /** Photo from the gallery as the first exposure: film and output of the photo, origin "gallery". */
    @Test
    fun galleryPhotoAsFirstExposure() {
        val dng = withViewfinder { c ->
            if (c.cameraInfo?.hasRaw != true) return@withViewfinder null
            runBlocking { c.setDoubleMode(null); c.selectFilm("bwwarm400") }
            runBlocking { c.takePhoto() }
            (c.capture.state.value as CaptureState.Saved).dng
        } ?: return Log.w("nlg.test", "skipped: camera without raw").let {}
        val service = app.nlg.core.media.DevelopService.get(context)
        val look = runBlocking { service.useAsFirstExposure(dng) }
        withViewfinder { c ->
            runBlocking { c.refreshDouble() }
            assertEquals(look.first, c.selectedFilm)
            assertEquals(1, c.doubleDone)
            val uri = runBlocking { c.takePhoto() }
            assertNotNull(uri)
            val state = c.capture.state.value as CaptureState.Saved
            val r = PhotoStore(context).readRecipe(state.dng)!!
            assertEquals("bwwarm400", r.film)
            assertEquals(RecipeExposure.GALLERY, r.exposures.single().source)
            runBlocking { c.setDoubleMode(null); service.store.delete(state.dng); service.store.delete(dng) }
        }
    }

    /** Roll with 3 frames: expose, full, develop; then photos and contact sheet. */
    @Test
    fun rollOfThreeIsDevelopedWithContactSheet() {
        withViewfinder { c ->
            if (!(c.cameraInfo?.hasRaw == true)) { Log.w("nlg.test", "skipped: camera without raw"); return@withViewfinder }
            val service = c.capture.rollService
            service.rolls.loaded()?.let { runBlocking { service.discardRoll(it.id) } }
            runBlocking { c.loadRoll("orange400", "neutral", 3, 1.0) }
            repeat(3) { assertEquals("Roll shows photos", null, runBlocking { c.takePhoto() }) }
            val roll = c.roll!!
            assertTrue("Roll not full", roll.full)
            val id = roll.id
            runBlocking { c.rewindRoll() }
            var waited = 0
            while (waited < 120_000 && service.rolls.get(id)?.state != Roll.State.DEVELOPED) {
                Thread.sleep(500)
                waited += 500
            }
            val done = service.rolls.get(id)!!
            assertEquals(Roll.State.DEVELOPED, done.state)
            assertNotNull("Contact sheet missing", done.contactSheet)
            done.shots.forEachIndexed { i, name ->
                val r = PhotoStore(context).readRecipe(File(PhotoStore(context).shotsDir, name))!!
                assertEquals(id, r.roll); assertEquals(i + 1, r.frame)
                assertEquals(1f, r.settings["core.push"] ?: 0f, 1e-6f)
                assertNotNull("Frame ${i + 1} not developed", r.developed["jpeg"])
            }
            Log.i("nlg.test", "Roll $id: ${done.shots.size} frames, contact sheet ${done.contactSheet}")
            if (InstrumentationRegistry.getArguments().getString("keep") != "1") runBlocking { service.discardRoll(id) }  // -e keep 1: for viewing
        }
    }

    /** Long exposure 1 s: DNG with many frames, recipe with long, photo developed. */
    @Test
    fun longExposureOneSecond() {
        withViewfinder { c ->
            if (!(c.longAvailable)) { Log.w("nlg.test", "skipped: camera without fixed times or raw"); return@withViewfinder }
            c.longPlan = LongPlan(1.0)
            val uri = runBlocking { c.takePhoto() }
            c.longPlan = null
            assertNotNull(uri)
            val state = c.capture.state.value as CaptureState.Saved
            val r = PhotoStore(context).readRecipe(state.dng)!!
            val long = r.long!!
            Log.i("nlg.test", "Long exposure: ${long.frames} frames, ${long.durationS} s")
            assertTrue("too few frames: ${long.frames}", long.frames >= 5)
            assertTrue("Duration ${long.durationS}", long.durationS >= 0.9)
            runBlocking { c.capture.service.store.delete(state.dng) }
        }
    }

    /**
     * 15 s long exposure (audit 2026-11-24): after 10 s without interaction the control lowers the frame rate. Previously
     * the long-exposure request was replaced by the viewfinder request without raw, and the capture ran into the timeout.
     */
    @Test
    fun longExposureOutlastsTheIdleFrameRate() {
        withViewfinder { c ->
            if (!(c.longAvailable)) { Log.w("nlg.test", "skipped: camera without fixed times or raw"); return@withViewfinder }
            c.longPlan = LongPlan(15.0, tripod = true)
            val uri = runBlocking { c.takePhoto() }
            c.longPlan = null
            assertNotNull(uri)
            val state = c.capture.state.value as CaptureState.Saved
            val long = PhotoStore(context).readRecipe(state.dng)!!.long!!
            Log.i("nlg.test", "Long exposure 15 s: ${long.frames} frames, ${long.durationS} s")
            assertTrue("Duration ${long.durationS}", long.durationS >= 14.5)
            runBlocking { c.capture.service.store.delete(state.dng) }
        }
    }

    /**
     * Leaving the viewfinder during a long exposure or a night series (audit 2026-11-24): no crash
     * (previously access to the already closed stack or reader), and the viewfinder starts again afterwards.
     */
    @Test
    fun leavingDuringACaptureDoesNotCrash() {
        for (night in listOf(false, true)) {
            if (night) ViewfinderController.nightOverride = 1.0
            try {
                val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
                val previous = ViewfinderDiagnostics.active
                val scenario = ActivityScenario.launch<MainActivity>(intent)
                var waited = 0
                while (waited < 15_000 && ViewfinderDiagnostics.active.let { it == null || it === previous || it.stats().frames < 10 }) {
                    Thread.sleep(250)
                    waited += 250
                }
                val c = ViewfinderDiagnostics.active!!
                if (!night) {
                    if (!c.longAvailable) { scenario.close(); continue }
                    c.longPlan = LongPlan(8.0)
                }
                val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { runCatching { c.takePhoto() } }
                Thread.sleep(if (night) 150 else 3_000)  // wait until the capture is running
                scenario.close()  // The viewfinder ends, camera and reader are closed
                runBlocking { kotlinx.coroutines.withTimeoutOrNull(30_000) { job.await() } }
                c.longPlan = null
            } finally {
                ViewfinderController.nightOverride = null
            }
        }
        // The process is still alive, and a new viewfinder shows images
        withViewfinder { c -> assertTrue(c.stats().frames >= 10) }
    }
}
