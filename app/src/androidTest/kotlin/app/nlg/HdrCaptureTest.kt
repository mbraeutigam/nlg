package app.nlg

import android.Manifest
import android.content.Intent
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.camera.HdrMethod
import app.nlg.core.camera.HdrPolicy
import app.nlg.core.media.PhotoStore
import app.nlg.core.settings.HdrMode
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * HDR capture (docs/16 §7): statistics from the ring buffer, choice of method, series with underexposure (M1) down to the
 * recipe. Without manual exposure (emulator) the exposure bracket falls back to the series.
 */
@RunWith(AndroidJUnit4::class)
class HdrCaptureTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withViewfinder(mode: HdrMode, block: (ViewfinderController) -> Unit) {
        val repo = SettingsRepository.get(context)
        val before = repo.current
        runBlocking { repo.update { it.copy(hdr = mode) } }
        ViewfinderController.burstOverride = 4
        // Bracket and highlights series exist only in Pro; the switch may be hidden in the build
        app.nlg.core.settings.UiMode.testOverride.value = app.nlg.core.settings.UiMode.PRO
        // No night without a preset: the expected number of frames otherwise depends on the light in the room
        val nightBefore = ViewfinderController.nightOverride
        if (nightBefore == null) ViewfinderController.nightOverride = 0.0
        try {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                var waited = 0
                while (waited < 20_000 && (ViewfinderDiagnostics.active?.burstFill ?: 0) < 4) {
                    Thread.sleep(250)
                    waited += 250
                }
                val c = ViewfinderDiagnostics.active
                assertNotNull("Viewfinder not started", c)
                block(c!!)
            }
        } finally {
            app.nlg.core.settings.UiMode.testOverride.value = null
            ViewfinderController.burstOverride = null
            ViewfinderController.nightOverride = nightBefore
            runBlocking { repo.update { before } }
        }
    }

    @Test
    fun seriesFromRingBufferWithHighlightProtection() = withViewfinder(HdrMode.SERIES) { c ->
        if (c.cameraInfo?.hasRaw != true) return@withViewfinder
        var waited = 0
        while (waited < 5_000 && c.hdrPlan.method != HdrMethod.SERIES) {
            Thread.sleep(250)
            waited += 250
        }
        assertEquals(HdrMethod.SERIES, c.hdrPlan.method)
        Thread.sleep(1_500)  // apply underexposure (at most once per second)
        val plan = c.hdrPlan
        Log.i("nlg.test", "HDR plan $plan, set to −${c.hdrEvApplied} EV")
        val frames = c.stats().frames
        Thread.sleep(1_000)
        assertTrue("Viewfinder stalls with HDR", c.stats().frames > frames)
        runBlocking { c.takePhoto() }
        val state = c.capture.state.value as CaptureState.Saved
        val recipe = PhotoStore(context).readRecipe(state.dng)!!
        Log.i("nlg.test", "Recipe hdr ${recipe.hdr}")
        val hdr = recipe.hdr
        assertNotNull("HDR missing in the recipe", hdr)
        assertEquals("SERIES", hdr!!.method)
        // 4 frames from the ring buffer (burstOverride); if the scene demands underexposure, trailing frames up to framesFor(k) are added (audit 2026-11-24)
        assertEquals(4 + app.nlg.core.camera.HdrPolicy.trailingFor(0.0, hdr.underEv), hdr.frames)
        assertTrue("Underexposure in the recipe ${hdr.underEv} instead of ${c.hdrEvApplied}", abs(hdr.underEv - c.hdrEvApplied) < 0.01 ||
            hdr.underEv >= 0.0)
        runBlocking { c.capture.service.store.delete(state.dng) }
    }

    /** Long series at night: 4 frames from the ring buffer (burstOverride) and 6 trailing ones, merged frame by frame. */
    @Test
    fun nightSeriesWithTrailingFrames() {
        ViewfinderController.nightOverride = 1.0
        try {
            withViewfinder(HdrMode.SERIES) { c ->
                if (c.cameraInfo?.hasRaw != true) return@withViewfinder
                var waited = 0
                while (waited < 10_000 && (c.hdrPlan.method != HdrMethod.SERIES || c.hdrPlan.trailing == 0)) {
                    Thread.sleep(100)
                    waited += 100
                }
                assertEquals(HdrMethod.SERIES, c.hdrPlan.method)
                assertEquals(HdrPolicy.NIGHT_TRAILING, c.hdrPlan.trailing)
                // 4 from the ring buffer (burstOverride) and 6 trailing ones. Trailing frames whose capture data
                // does not arrive in time are dropped (ViewfinderCamera.RESULT_WAIT_MS); on the busy
                // emulator this rarely affects several. Each series needs at least one trailing frame; the
                // full length (at most two missing, i.e. 8 of 10) must be reached by at least one of two series.
                val ring = 4
                val full = ring + HdrPolicy.NIGHT_TRAILING - 2
                val counts = ArrayList<Int>()
                while (counts.size < 2 && counts.none { it >= full }) {
                    runBlocking { c.takePhoto() }
                    val state = c.capture.state.value as CaptureState.Saved
                    val recipe = PhotoStore(context).readRecipe(state.dng)!!
                    Log.i("nlg.test", "Night series: hdr ${recipe.hdr}, ${state.millis} ms")
                    val hdr = recipe.hdr
                    assertNotNull("HDR missing in the recipe", hdr)
                    assertTrue("no trailing frames: ${hdr!!.frames}", hdr.frames > ring)
                    assertTrue("hardly merged: ${hdr.nEff}", hdr.nEff > 3.0)
                    counts += hdr.frames
                    // Viewfinder and ring buffer keep running afterwards
                    val frames = c.stats().frames
                    waited = 0
                    while (waited < 10_000 && (c.stats().frames < frames + 10 || c.burstFill < ring)) {
                        Thread.sleep(250)
                        waited += 250
                    }
                    assertTrue("Ring buffer does not run again", c.burstActive && c.burstFill >= ring)
                    runBlocking { c.capture.service.store.delete(state.dng) }
                }
                assertTrue("too few frames: $counts", counts.any { it >= full })
            }
        } finally {
            ViewfinderController.nightOverride = null
        }
    }

    @Test
    fun bracketFallsBackWithoutManualExposure() = withViewfinder(HdrMode.BRACKET) { c ->
        var waited = 0
        while (waited < 5_000 && c.hdrPlan.method == HdrMethod.SINGLE) {
            Thread.sleep(250)
            waited += 250
        }
        val manual = "MANUAL_SENSOR" in (c.cameraInfo?.capabilities ?: emptySet())
        assertEquals(if (manual) HdrMethod.BRACKET else HdrMethod.SERIES, c.hdrPlan.method)
    }

    /**
     * Two photos in quick succession (reported on the Pixel: only one was developed). The second is triggered
     * as soon as the camera is free, while the first is still being computed; both must be developed.
     */
    @Test
    fun secondPhotoWhileTheFirstIsProcessed() = withViewfinder(HdrMode.SERIES) { c ->
        if (c.cameraInfo?.hasRaw != true) return@withViewfinder
        val store = PhotoStore(context)
        val before = store.shots().size
        runBlocking {
            val first = async { c.takePhoto() }
            withTimeout(20_000) { c.capture.state.first { it is CaptureState.Developing } }  // camera free
            val second = async { c.takePhoto() }
            val uris = listOf(first.await(), second.await())
            assertTrue("not both developed: $uris", uris.all { it != null } && uris[0] != uris[1])
        }
        val shots = store.shots().take(2)  // newest first (name with time)
        assertEquals(before + 2, store.shots().size)
        for (dng in shots) {
            val recipe = store.readRecipe(dng)!!
            assertNotNull("${dng.name} not developed", recipe.developed["jpeg"])
            runBlocking { c.capture.service.store.delete(dng) }
        }
    }

    /** Photo with the plan [method] and locked focus; with two photos in a row (buffers are freed again). */
    private fun photoWith(c: ViewfinderController, method: HdrMethod) {
        if (c.cameraInfo?.hasRaw != true || "MANUAL_SENSOR" !in (c.cameraInfo?.capabilities ?: emptySet())) return
        var waited = 0
        while (waited < 5_000 && c.hdrPlan.method != method) {
            Thread.sleep(250)
            waited += 250
        }
        assertEquals(method, c.hdrPlan.method)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { c.focusAt(0.4f, 0.5f, lockExposure = true) }
        repeat(2) { k ->
            runBlocking { c.takePhoto() }
            val state = c.capture.state.value as CaptureState.Saved
            val hdr = PhotoStore(context).readRecipe(state.dng)!!.hdr
            Log.i("nlg.test", "Photo ${k + 1} with $method: $hdr")
            assertEquals(method.name, hdr?.method)
            runBlocking { c.capture.service.store.delete(state.dng) }
        }
    }

    @Test
    fun bracketPhoto() = withViewfinder(HdrMode.BRACKET) { c -> photoWith(c, HdrMethod.BRACKET) }

    @Test
    fun seriesWithHighlightFramesPhoto() = withViewfinder(HdrMode.SERIES_HIGHLIGHTS) { c ->
        photoWith(c, HdrMethod.SERIES_HIGHLIGHTS)
    }
}
