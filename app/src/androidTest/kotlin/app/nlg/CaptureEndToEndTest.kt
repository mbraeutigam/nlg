package app.nlg

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.with
import app.nlg.core.media.DevelopService
import app.nlg.core.media.PhotoFrame
import app.nlg.core.media.PhotoStore
import app.nlg.core.presets.Adjustments
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.Resolution
import app.nlg.core.settings.OutputColorSpace
import app.nlg.core.settings.LocationMode
import app.nlg.core.settings.Aspect
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M3 end to end: viewfinder → raw → DNG + recipe → development at full quality → JPEG in the MediaStore. */
@RunWith(AndroidJUnit4::class)
class CaptureEndToEndTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun photoIsCapturedDevelopedAndPublished() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) {
                Thread.sleep(250)
                waited += 250
            }
            val controller = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", controller)
            runBlocking { controller!!.selectFilm("cinemanight400") }
            val uri = runBlocking { controller!!.takePhoto()!! }
            val state = controller!!.capture.state.value
            assertTrue("Zustand: $state", state is CaptureState.Saved)
            state as CaptureState.Saved

            // JPEG in the MediaStore, upright (portrait with sensor 90°)
            val bitmap = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            assertNotNull("JPEG not readable", bitmap)
            Log.i("nlg.test", "Photo: ${bitmap.width}×${bitmap.height}, ${state.millis} ms, $uri")
            assertTrue("Image too small", bitmap.width >= 640 && bitmap.height >= 480)
            val info = controller.cameraInfo!!
            if (info.sensorOrientation % 180 == 90) assertTrue("not upright", bitmap.height > bitmap.width)
            // Not an empty image: brightness varies
            var min = 255
            var max = 0
            for (y in 0 until bitmap.height step 16) for (x in 0 until bitmap.width step 16) {
                val p = bitmap.getPixel(x, y)
                val g = (p shr 8) and 0xFF
                min = minOf(min, g)
                max = maxOf(max, g)
            }
            assertTrue("Image without content ($min … $max)", max - min > 20)

            // DNG and recipe in the app
            val store = PhotoStore(context)
            assertTrue("DNG missing", state.dng.exists() && state.dng.length() > 100_000)
            val recipe = store.readRecipe(state.dng)
            assertNotNull("Recipe missing", recipe)
            assertEquals("cinemanight400", recipe!!.film)
            assertEquals("cinema", recipe.output)
            // Viewfinder meter reading for the exposure of the development (docs/22 §4)
            assertTrue("Viewfinder meter reading missing", (recipe.viewMeter ?: 0.0) > 0.0)
            assertEquals(uri.toString(), recipe.developed["jpeg"])
            // Look in the metadata (docs/09 §3.6): short form in EXIF, all values and the recipe as XMP, without location
            val jpegBytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val text = String(jpegBytes, Charsets.ISO_8859_1)
            assertTrue("XMP missing", text.contains("http://ns.adobe.com/xap/1.0/") && text.contains("nlg:Film=\"cinemanight400\""))
            assertTrue("Recipe missing in XMP", text.contains("nlg:Recipe="))
            // Controls under their qualified names, recipe in format 3
            assertTrue("Controls missing in XMP", text.contains("nlg:Setting.core.ev=\"") &&!text.contains("nlg:Setting.ev="))
            assertTrue("Recipe not in format 3", Regex("nlg\\.recipe(\\\\)?/3").containsMatchIn(text))
            assertTrue("Location in XMP", !text.contains("&quot;location&quot;"))
            val description = context.contentResolver.openInputStream(uri)!!.use {
                android.media.ExifInterface(it).getAttribute(android.media.ExifInterface.TAG_IMAGE_DESCRIPTION)
            }
            Log.i("nlg.test", "Description: $description")
            assertTrue("Description: $description", description?.let { "Kino Nacht" in it || "Cinema Night" in it } == true)
            Log.i("nlg.test", "Recipe: ${recipe.toJson()}")

            // Develop again from DNG + recipe (development space): replaces the earlier JPEG
            val again = runBlocking { controller.capture.develop(state.dng) }
            assertTrue("second development", again != uri)
            assertEquals(again.toString(), store.readRecipe(state.dng)!!.developed["jpeg"])
            val old = context.contentResolver.query(uri, null, null, null, null)?.use { it.count } ?: 0
            assertEquals("earlier JPEG not replaced", 0, old)
        }
    }

    /** M3 stage A: raw ring buffer (zero shutter lag) → series → merge in Bayer space → one DNG → development. */
    @Test
    fun burstFromRingBufferIsMerged() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Force an HDR series: the automatic mode may choose a single frame depending on the scene.
        val repo = SettingsRepository.get(context)
        val before = repo.current
        runBlocking { repo.update { it.copy(hdr = app.nlg.core.settings.HdrMode.SERIES) } }
        ViewfinderController.burstOverride = 4
        ViewfinderController.nightOverride = 0.0  // no trailing frames, even if it is dark
        try {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                var waited = 0
                while (waited < 20_000 && (ViewfinderDiagnostics.active?.burstFill ?: 0) < 4) {
                    Thread.sleep(250)
                    waited += 250
                }
                val controller = ViewfinderDiagnostics.active
                assertNotNull("Viewfinder not started", controller)
                if (controller!!.cameraInfo?.hasRaw != true) return@use  // camera without raw: nothing to check
                assertTrue("Ring buffer not running", controller.burstActive)
                assertTrue("Ring buffer not filled (${controller.burstFill})", controller.burstFill >= 4)
                // The HDR plan starts as a single frame and is updated only with the first raw statistics.
                // Therefore wait until it is a series, otherwise the test triggers too early.
                waited = 0
                while (waited < 10_000 && controller.hdrPlan.method != app.nlg.core.camera.HdrMethod.SERIES) {
                    Thread.sleep(100)
                    waited += 100
                }
                assertEquals("HDR plan", app.nlg.core.camera.HdrMethod.SERIES, controller.hdrPlan.method)
                val frames = controller.stats().frames
                val uri = runBlocking { controller.takePhoto()!! }
                val state = controller.capture.state.value as CaptureState.Saved
                val recipe = PhotoStore(context).readRecipe(state.dng)!!
                Log.i("nlg.test", "Series: ${recipe.camera}, ${state.millis} ms")
                // 4 from the ring buffer (burstOverride), with underexposure plus trailing frames up to framesFor(k) (audit 2026-11-24)
                val under = recipe.hdr?.underEv ?: 0.0
                assertEquals(4 + app.nlg.core.camera.HdrPolicy.trailingFor(0.0, under), (recipe.camera["mergedFrames"] as Number).toInt())
                assertTrue("hardly merged: ${recipe.camera["nEff"]}", (recipe.camera["nEff"] as Number).toDouble() > 1.5)
                assertEquals(uri.toString(), recipe.developed["jpeg"])
                // Viewfinder keeps running after the series, ring buffer fills up again
                waited = 0
                while (waited < 10_000 && (controller.stats().frames < frames + 10 || controller.burstFill < 4)) {
                    Thread.sleep(250)
                    waited += 250
                }
                assertTrue("Viewfinder stalls after the series", controller.stats().frames >= frames + 10)
                assertTrue("Ring buffer does not run again", controller.burstActive && controller.burstFill >= 4)
                runBlocking { controller.capture.service.store.delete(state.dng) }
            }
        } finally {
            ViewfinderController.burstOverride = null
            ViewfinderController.nightOverride = null
            runBlocking { repo.update { before } }
        }
    }

    /**
     * Creative blocks in the viewfinder (docs/13 §7): graduated filter, light sources, light leak, dodge and burn and multiple exposure
     * run along in the viewfinder; a double exposure collects the first capture as a partial exposure and develops both.
     */
    @Test
    fun creativeModulesAndDoubleExposure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) {
                Thread.sleep(250)
                waited += 250
            }
            val controller = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", controller)
            controller!!
            val modules = listOf("verlauf2-weich", "aura135", "rueckwand", "rand-nachbelichten", "doppel")
            runBlocking {
                controller.selectFilm("warm400", "neutral", 5503.0, emptyList(), null, false, Adjustments(modules = modules))
            }
            val frames = controller.stats().frames
            waited = 0
            while (waited < 10_000 && controller.stats().frames < frames + 10) {
                Thread.sleep(250)
                waited += 250
            }
            assertTrue("Viewfinder stalls with creative blocks", controller.stats().frames >= frames + 10)
            if (controller.cameraInfo?.hasRaw != true) return@use
            val first = runBlocking { controller.takePhoto() }
            assertEquals("first partial exposure does not develop", null, first)
            assertEquals(CaptureState.Exposure(1, 2), controller.capture.state.value)
            Thread.sleep(500)  // ghost image in the viewfinder
            val uri = runBlocking { controller.takePhoto() }
            assertNotNull("second exposure does not develop", uri)
            val state = controller.capture.state.value as CaptureState.Saved
            val recipe = PhotoStore(context).readRecipe(state.dng)!!
            assertEquals(modules, recipe.adjustments.modules)
            assertEquals(1, recipe.exposures.size)
            val part = java.io.File(state.dng.parentFile, recipe.exposures[0].file)
            assertTrue("Partial exposure missing", part.exists())
            val bitmap = context.contentResolver.openInputStream(uri!!)!!.use { BitmapFactory.decodeStream(it) }
            assertNotNull("JPEG not readable", bitmap)
            Log.i("nlg.test", "Double exposure: ${bitmap.width}×${bitmap.height}, ${state.millis} ms")
            runBlocking { controller.capture.service.store.delete(state.dng) }
            assertTrue("Partial exposure not deleted", !part.exists())
        }
    }

    /** Frame sequence (docs/50 #41 to #45): the shutter takes a burst, the further frames stay next to the DNG, the photo is folded. */
    @Test
    fun frameSequenceIsCapturedAndFolded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) {
                Thread.sleep(250)
                waited += 250
            }
            val controller = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", controller)
            if (controller!!.cameraInfo?.hasRaw != true) return@use
            val film = runBlocking { controller.selectFilm("warm400") }!!
            val store = PhotoStore(context)
            for ((kind, frames) in listOf(0 to 7, 4 to 4)) {
                controller.setFilmSettings(film.with("sequence.interval_s", 0.2f).with("sequence.kind", kind.toFloat()))
                val t0 = System.nanoTime()
                val uri = runBlocking { controller.takePhoto()!! }
                val state = controller.capture.state.value
                assertTrue("State: $state", state is CaptureState.Saved)
                val dng = (state as CaptureState.Saved).dng
                val parts = store.readRecipe(dng)!!.exposures.map { java.io.File(dng.parentFile, it.file) }
                Log.i("nlg.test", "Sequence kind $kind: ${parts.size + 1} frames, ${(System.nanoTime() - t0) / 1_000_000} ms " +
                    "from the shutter to the JPEG, ${(parts.sumOf { it.length() } + dng.length()) / 1_000_000} MB, $uri")
                assertEquals("frames of kind $kind", frames - 1, parts.size)
                assertTrue("frame file missing", parts.all { it.length() > 100_000 })
                if (kind != 4) continue
                // Photo booth: the photo has the format of the strip, exposed up to its edge
                val bitmap = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                val ratio = maxOf(bitmap.width, bitmap.height).toDouble() / minOf(bitmap.width, bitmap.height)
                assertEquals("format of the strip", PhotoFrame.STRIP.ratio, ratio, 0.01)
                fun mean(x0: Double, x1: Double): Double {
                    val xs = (bitmap.width * x0).toInt() until (bitmap.width * x1).toInt() step 8
                    return (0 until bitmap.height step 8).flatMap { y -> xs.map { x -> (bitmap.getPixel(x, y) shr 8) and 0xFF } }.average()
                }
                val edge = minOf(mean(0.0, 0.05), mean(0.95, 1.0))
                Log.i("nlg.test", "Strip ${bitmap.width} x ${bitmap.height}, edge $edge, center ${mean(0.4, 0.6)}")
                if (bitmap.height > bitmap.width) assertTrue("unexposed beside the strip: $edge", edge > 10)
                // Same format when developed again from the recipe
                val again = runBlocking { DevelopService.get(context).develop(dng) }
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(again)!!.use { BitmapFactory.decodeStream(it, null, size) }
                assertEquals(bitmap.width to bitmap.height, size.outWidth to size.outHeight)
            }
        }
    }

    /** Settings phase 1 (09): film format 1:1, 2 MP, Display P3, precise location → photo, EXIF, recipe. */
    @Test
    fun settingsShapeThePhoto() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        instr.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        instr.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        val repo = SettingsRepository.get(context)
        val before = repo.current
        runBlocking {
            repo.update { it.copy(aspect = Aspect.R1_1, resolution = Resolution.MP2, colorSpace = OutputColorSpace.DISPLAY_P3,
                location = LocationMode.FINE) }
        }
        try {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                var waited = 0
                while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) {
                    Thread.sleep(250)
                    waited += 250
                }
                val controller = ViewfinderDiagnostics.active!!
                runBlocking { controller.selectFilm("teal100", output = "lighttable") }
                Thread.sleep(2_000)  // location after warm-up
                val uri = runBlocking { controller.takePhoto()!! }
                val bitmap = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                Log.i("nlg.test", "Format 1:1, level 2 MP: ${bitmap.width}×${bitmap.height}")
                assertEquals(bitmap.width, bitmap.height)
                // Level "2 MP": frame 1632 × 1224, 1:1 cut from it → 1224², even if the crop is smaller
                // (emulator sensor 1.2 MP): fixed size, upscaled (docs/21)
                assertEquals(1224, bitmap.width)
                val state = controller.capture.state.value as CaptureState.Saved
                // Zoomed (smaller section of the raw): same size
                val maxZoom = controller.zoomRange?.second ?: 1f
                if (maxZoom >= 2f) {
                    controller.setZoom(2f)
                    Thread.sleep(1_000)
                    val zoomed = runBlocking { controller.takePhoto()!! }
                    val z = context.contentResolver.openInputStream(zoomed)!!.use { BitmapFactory.decodeStream(it) }
                    Log.i("nlg.test", "Format 1:1, 2 MP, 2×: ${z.width}×${z.height}")
                    assertEquals("2× has a different size than 1×", bitmap.width to bitmap.height, z.width to z.height)
                    val zs = controller.capture.state.value as CaptureState.Saved
                    runBlocking { controller.capture.service.store.delete(zs.dng) }
                    controller.setZoom(1f)
                }
                val recipe = PhotoStore(context).readRecipe(state.dng)!!
                assertEquals("R1_1", recipe.file?.aspect)
                assertEquals("DISPLAY_P3", recipe.file?.colorSpace)
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    val exif = android.media.ExifInterface(input)
                    val latLong = FloatArray(2)
                    val hasGps = exif.getLatLong(latLong)
                    Log.i("nlg.test", "EXIF: location ${if (hasGps) latLong.toList() else null}, recipe ${recipe.location}")
                    if (recipe.location != null) {  // only if the emulator has a position (adb emu geo fix)
                        assertTrue("GPS missing in EXIF", hasGps && kotlin.math.abs(latLong[0] - recipe.location!!.latitude) < 1e-4)
                    }
                    assertEquals("NLG", exif.getAttribute(android.media.ExifInterface.TAG_SOFTWARE))
                }
                runBlocking { controller.capture.service.store.delete(state.dng) }
            }
        } finally {
            runBlocking { repo.update { before } }
        }
    }

    /** Switch to the gallery during development (docs/16 §6.3): viewfinder gone, the photo is finished anyway. */
    @Test
    fun developmentSurvivesLeavingTheViewfinder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = PhotoStore(context)
        val before = store.shots().map { it.name }.toSet()
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
        val capture = ActivityScenario.launch<MainActivity>(intent).use {
            var waited = 0
            while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) {
                Thread.sleep(250)
                waited += 250
            }
            val controller = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", controller)
            if (controller!!.cameraInfo?.hasRaw != true) return
            // Trigger like the button, in the screen scope; then leave the screen (scope cancelled)
            val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                runCatching { controller.takePhoto() }
            }
            waited = 0
            while (waited < 15_000 && controller.capture.state.value !is CaptureState.Developing) {
                Thread.sleep(20)
                waited += 20
            }
            assertTrue("Development does not start: ${controller.capture.state.value}",
                controller.capture.state.value is CaptureState.Developing)
            job.cancel()
            controller.capture
        }
        // Activity closed, viewfinder released: the development finishes in the background
        var waited = 0
        while (waited < 60_000 && capture.state.value !is CaptureState.Saved && capture.state.value !is CaptureState.Failed) {
            Thread.sleep(250)
            waited += 250
        }
        val state = capture.state.value
        assertTrue("not fully developed: $state", state is CaptureState.Saved)
        state as CaptureState.Saved
        assertTrue("no new photo", state.dng.name !in before)
        assertNotNull("JPEG missing in the recipe", store.readRecipe(state.dng)?.developed?.get("jpeg"))
        runBlocking { capture.service.store.delete(state.dng) }
    }
}
