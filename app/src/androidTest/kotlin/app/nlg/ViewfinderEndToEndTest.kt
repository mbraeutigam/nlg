package app.nlg

import android.Manifest
import android.content.Intent
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M1 end to end: camera → HardwareBuffer → Vulkan (YCbCr sampler) → swapchain of the SurfaceView. */
@RunWith(AndroidJUnit4::class)
class ViewfinderEndToEndTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun cameraFramesReachTheDisplay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            var frames = 0L
            while (waited < 15_000) {
                frames = ViewfinderDiagnostics.active?.stats()?.frames ?: 0L
                if (frames >= 60) break
                Thread.sleep(250)
                waited += 250
            }
            val controller = ViewfinderDiagnostics.active
            val stats = controller?.stats()
            Log.i("nlg.test", "Viewfinder: $stats, error: ${controller?.lastError}")
            assertTrue("Viewfinder not started (${controller?.lastError})", stats != null)
            assertTrue("only ${stats!!.frames} frames shown: ${controller.lastError ?: stats.lastError}", stats.frames >= 60)
            assertTrue("too many dropped frames: ${stats.dropped}", stats.dropped <= stats.frames / 10 + 3)
            assertTrue("Buffer size unknown", stats.bufferWidth > 0 && stats.surfaceWidth > 0)

            // M2: switch on the film preview (baked on the device from the preset pack), set controls, keep showing frames
            // Check with all prepasses (halation, adjacency effects …), independent of the HQ preview default (docs/09 §4.1)
            controller!!.setHqPreview(true)
            val settings = runBlocking { controller.selectFilm("warm400") }
            assertTrue("Film default values missing", settings != null)
            controller.setFilmSettings(settings!!.copy(ev = 1f, push = 1f))
            val before = controller.stats().frames
            waited = 0
            while (waited < 15_000 && controller.stats().frames < before + 30) {
                Thread.sleep(250)
                waited += 250
            }
            val film = controller.stats()
            Log.i("nlg.test", "Viewfinder with film: $film")
            assertTrue("Film not active: ${film.lastError}", film.filmActive)
            assertTrue("with film only ${film.frames - before} frames", film.frames >= before + 30)

            // Scene light from the camera white balance (docs/12 §9): estimate arrives, preview follows it
            if (controller.cameraInfo?.hasRaw == true) {
                waited = 0
                while (waited < 10_000 && controller.sceneCct == null) {
                    Thread.sleep(250)
                    waited += 250
                }
                val cct = controller.sceneCct
                Log.i("nlg.test", "Scene light of the camera: $cct K, baked with ${controller.bakedCct} K")
                assertTrue("no light estimate", cct != null && cct in 1500.0..15000.0)
                waited = 0
                while (waited < 8_000 && kotlin.math.abs(1e6 / controller.bakedCct!! - 1e6 / cct!!) >= 10.0) {
                    Thread.sleep(250)
                    waited += 250
                }
                assertTrue("Preview does not follow the light (${controller.bakedCct} K instead of $cct K)",
                    kotlin.math.abs(1e6 / controller.bakedCct!! - 1e6 / controller.sceneCct!!) < 12.0)
            }

            // Live preview off (09 §4.1): neutral viewfinder image, film stays selected for the photo; on again
            controller.setPreviewMode(app.nlg.core.settings.PreviewMode.OFF)
            waited = 0
            while (waited < 5_000 && controller.stats().filmActive) {
                Thread.sleep(250)
                waited += 250
            }
            assertTrue("Preview off still shows the film", !controller.stats().filmActive)
            controller.setPreviewMode(app.nlg.core.settings.PreviewMode.BALANCED)
            waited = 0
            while (waited < 10_000 && !controller.stats().filmActive) {
                Thread.sleep(250)
                waited += 250
            }
            assertTrue("Preview on again without film", controller.stats().filmActive)

            // Film change with crossfade (07 §6): the previous film is faded out over at least one frame
            val beforeSwitch = controller.stats()
            val fadesBefore = beforeSwitch.crossfadeFrames
            val changesBefore = beforeSwitch.filmChanges
            runBlocking { controller.selectFilm("teal100") }
            val switched = controller.stats().frames
            waited = 0
            while (waited < 15_000 && controller.stats().frames < switched + 8) {
                Thread.sleep(250)
                waited += 250
            }
            val faded = controller.stats()
            Log.i("nlg.test", "Crossfade: ${faded.crossfadeFrames - fadesBefore} Frames")
            assertTrue("no crossfade on film change", faded.crossfadeFrames > fadesBefore)
            // At most four frames per change; on the device a second change may fall into the window (preview on again,
            // new scene light), then both count
            val changes = (faded.filmChanges - changesBefore).coerceAtLeast(1)
            assertTrue("Crossfade too long: ${faded.crossfadeFrames - fadesBefore} frames with $changes changes",
                faded.crossfadeFrames - fadesBefore <= 4 * changes)
            assertTrue("Film not active after change: ${faded.lastError}", faded.filmActive)

            // Quality governor (docs/07 §9, docs/38 §13): it steps down only under overload (late frames or
            // heat), not merely because of long frame times. Observe for 10 s: without overload the tier must hold,
            // under sustained overload it must drop.
            val governor = app.nlg.feature.viewfinder.QualityGovernor
            val startTier = controller.tier
            val start = controller.stats()
            var worst = startTier
            waited = 0
            while (waited < 10_000) {
                Thread.sleep(250)
                waited += 250
                if (controller.tier > worst) worst = controller.tier
            }
            val end = controller.stats()
            val newFrames = end.frames - start.frames
            val lateShare = if (newFrames > 0) (end.lateFrames - start.lateFrames).toDouble() / newFrames else 1.0
            val power = context.getSystemService(android.os.PowerManager::class.java)
            val headroom = if (android.os.Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(10).takeIf { !it.isNaN() } else null
            val hot = (headroom != null && headroom >= governor.HOT_HEADROOM) ||
                power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE
            Log.i("nlg.test", "Quality tier $startTier → ${controller.tier} (highest $worst), late " +
                "${"%.1f".format(lateShare * 100)} % of $newFrames images, mean ${"%.1f".format(end.meanMs)} ms, " +
                "headroom $headroom, target ${controller.targetFps} fps")
            assertTrue("no frames in 10 s", newFrames > 0)
            if (!hot && lateShare < governor.RELAXED_SLOW_SHARE)
                assertTrue("stepped down without overload: $startTier → $worst", worst == startTier)
            if (hot || lateShare > 2 * governor.SLOW_SHARE)
                assertTrue("not stepped down under overload", worst > startTier ||
                    controller.tier == app.nlg.feature.viewfinder.QualityTier.L3)
        }
    }

    /** Quality tiers L2/L3 shrink the surface with setFixedSize; the swapchain must follow (docs/49 VF-01). */
    @Test
    fun swapchainFollowsTheSurfaceScale() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            fun waitFor(ms: Int, done: () -> Boolean): Boolean {
                var waited = 0
                while (waited < ms && !done()) {
                    Thread.sleep(250)
                    waited += 250
                }
                return done()
            }
            assertTrue("viewfinder not started", waitFor(15_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) >= 30 })
            val controller = ViewfinderDiagnostics.active!!
            val mode = controller.previewMode
            instrumentation.runOnMainSync { controller.setPreviewMode(app.nlg.core.settings.PreviewMode.MAX) }
            assertTrue("tier L0 not reached", waitFor(5_000) { controller.tier.surfaceScale >= 1f })
            Thread.sleep(500)
            val full = controller.stats().surfaceWidth
            try {
                instrumentation.runOnMainSync { controller.setPreviewMode(app.nlg.core.settings.PreviewMode.SAVER) }
                val expected = (full * controller.tier.surfaceScale).toInt()
                val shrunk = waitFor(5_000) { controller.stats().surfaceWidth == expected }
                Log.i("nlg.test", "Surface ${controller.tier}: ${controller.stats().surfaceWidth} px (full $full, expected $expected)")
                assertTrue("swapchain keeps $full px at ${controller.tier}, expected $expected px", shrunk)
                instrumentation.runOnMainSync { controller.setPreviewMode(app.nlg.core.settings.PreviewMode.MAX) }
                assertTrue("swapchain does not grow back to $full px", waitFor(5_000) { controller.stats().surfaceWidth == full })
            } finally {
                instrumentation.runOnMainSync { controller.setPreviewMode(mode) }
            }
        }
    }
}
