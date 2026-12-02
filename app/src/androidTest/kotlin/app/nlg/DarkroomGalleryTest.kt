package app.nlg

import android.content.Intent
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.DevelopService
import app.nlg.core.media.PhotoExport
import app.nlg.core.media.Recipe
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.UserPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** M5: development space session, redevelopment, gallery and deletion with an own Pixel capture (DNG, crop, lab/tools/make_test_dng.py). */
@RunWith(AndroidJUnit4::class)
class DarkroomGalleryTest {

    @Test
    fun darkroomRendersAndDevelopsAndGalleryDeletes() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        val service = DevelopService.get(context)
        val dng = service.store.newShot()
        instr.context.assets.open("pixel_raw.dng").use { input -> dng.outputStream().use { input.copyTo(it) } }
        service.store.writeRecipe(dng, Recipe(film = "warm400", output = "neutral", capturedAt = "2026-10-25T00:00:00Z"))

        // Development space: change look (bakes), controls (render only)
        service.openDarkroom(dng, 640).use { s ->
            val pack = service.library.prepare("cinemanight400", "cinema")
            s.setLook(pack.absolutePath, "cinemanight400", "cinema")
            val info = s.info()
            assertTrue("Preview image ${info.width}×${info.height}", maxOf(info.width, info.height) <= 640 && info.width > 0)
            assertEquals(2866.0, info.measuredCctK, 10.0)  // incandescent light of the capture (app: 2890 K)
            val d = s.defaults()
            fun meanGreen(settings: Viewfinder.FilmSettings): Double {
                val buf = s.render(settings)
                var sum = 0L
                for (i in 0 until info.width * info.height) sum += buf.get(i * 4 + 1).toInt() and 0xFF
                return sum.toDouble() / (info.width * info.height)
            }
            val t0 = System.nanoTime()
            val base = meanGreen(d)
            val brighter = meanGreen(d.copy(ev = d.ev + 1f))
            Log.i("nlg.test", "Development space: center $base → $brighter, two renderings ${(System.nanoTime() - t0) / 1_000_000} ms")
            assertTrue("+1 EV brighter ($base → $brighter)", brighter > base + 5)
            val gelb = service.library.prepare("bwneutral400", "neutral")
            s.setLook(gelb.absolutePath, "bwneutral400", "neutral", filters = listOf("rot"), aging = "zimmer10")
            assertEquals("estimate", s.info().status)
        }

        // Develop after a changed recipe
        service.store.writeRecipe(dng, service.store.readRecipe(dng)!!.let {
            it.copy(look = it.look.copy(film = "teal100", output = "neutral", cross = true))
        })
        val uri = runBlocking { service.develop(dng) }
        val recipe = service.store.readRecipe(dng)!!
        assertEquals(uri.toString(), recipe.developed["jpeg"])
        assertEquals("estimate", recipe.developed["status"])

        // Screens start without a crash
        for (screen in listOf(Screen.GALLERY, Screen.DARKROOM)) {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, screen.name)
                .putExtra(MainActivity.EXTRA_DNG, dng.absolutePath)
            ActivityScenario.launch<MainActivity>(intent).use { sc ->
                Thread.sleep(if (screen == Screen.DARKROOM) 8_000 else 2_000)
                assertEquals(Lifecycle.State.RESUMED, sc.state)
            }
        }

        // Delete: DNG, recipe, JPEG
        runBlocking { service.store.delete(dng) }
        assertFalse(dng.exists())
        assertTrue("JPEG still there", context.contentResolver.query(uri, null, null, null, null)?.use { it.count == 0 } ?: true)
    }

    /** M5: groups from other films, baked values, own presets and development with them (docs/12 M5). */
    @Test
    fun groupsValuesAndUserPresets() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        val service = DevelopService.get(context)
        val library = service.library
        val dng = service.store.newShot()
        instr.context.assets.open("pixel_raw.dng").use { input -> dng.outputStream().use { input.copyTo(it) } }

        service.openDarkroom(dng, 480).use { s ->
            fun render(adjust: Adjustments): ByteArray {
                val pack = library.prepare("warm400", "neutral", adjust.groups.values)
                s.setLook(pack.absolutePath, "warm400", "neutral", 5503.0, adjust = adjust.engineJson())
                val buf = s.render(s.defaults().copy(grain = 2f))
                return ByteArray(buf.remaining()).also { buf.get(it) }
            }
            fun diff(a: ByteArray, b: ByteArray): Double =
                a.indices.sumOf { kotlin.math.abs((a[it].toInt() and 0xFF) - (b[it].toInt() and 0xFF)).toLong() }.toDouble() / a.size
            val plain = render(Adjustments())
            assertEquals("same image with same look", 0.0, diff(plain, render(Adjustments())), 1e-9)
            val bwGrain = render(Adjustments(groups = mapOf("grain" to "bwneutral400")))
            val bigGrain = render(Adjustments(values = mapOf("grain.sizeFactor" to 3.0)))
            Log.i("nlg.test", "Grain of B/W neutral 400: Δ ${diff(plain, bwGrain)}, grain size ×3: Δ ${diff(plain, bigGrain)}")
            assertTrue("Grain of B/W neutral 400 changes the image", diff(plain, bwGrain) > 0.05)
            assertTrue("Grain size changes the image", diff(plain, bigGrain) > 0.05)
            // Values that only the lab can compute are rejected by the engine
            assertTrue(runCatching {
                s.setLook(library.prepare("warm400", "neutral").absolutePath, "warm400", "neutral",
                    adjust = Adjustments(values = mapOf("grain.rmsGranularity" to 20.0)).engineJson())
            }.isFailure)
        }

        // Save an own preset and develop with it
        val preset = UserPreset(id = UserPreset.newId(), name = "Test-Mischung", film = "warm400", output = "neutral",
            settings = mapOf("core.push" to 1f), createdAt = System.currentTimeMillis(),
            adjustments = Adjustments(mapOf("halation" to "cinemanight400", "grain" to "bwneutral400"), mapOf("halation.radiusUm" to 200.0)))
        library.userPresets.save(preset)
        try {
            assertEquals(preset, library.userPresets.all().first { it.id == preset.id })
            service.store.writeRecipe(dng, Recipe(film = preset.film, output = preset.output, settings = preset.settings,
                adjustments = preset.adjustments, userPreset = preset.id, capturedAt = "2026-11-01T00:00:00Z"))
            val uri = runBlocking { service.develop(dng) }
            val recipe = service.store.readRecipe(dng)!!
            assertEquals(uri.toString(), recipe.developed["jpeg"])
            assertEquals(preset.adjustments, recipe.adjustments)

            // Development space with groups and own preset starts without a crash
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.DARKROOM.name)
                .putExtra(MainActivity.EXTRA_DNG, dng.absolutePath)
            ActivityScenario.launch<MainActivity>(intent).use { sc ->
                Thread.sleep(8_000)
                assertEquals(Lifecycle.State.RESUMED, sc.state)
            }
            runBlocking { service.store.delete(dng) }
        } finally {
            library.userPresets.delete(preset.id)
        }
    }

    /** M6: export (DNG, TIFF 16 bit with ICC) and sharing without location (privacy, 09 §3.5). */
    @Test
    fun exportAndShareWithoutLocation() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        val service = DevelopService.get(context)
        val dng = service.store.newShot()
        instr.context.assets.open("pixel_raw.dng").use { input -> dng.outputStream().use { input.copyTo(it) } }
        val place = app.nlg.core.media.Exif.Location(48.1372, 11.5756, 519.0, System.currentTimeMillis())
        service.store.writeRecipe(dng, Recipe(film = "warm400", output = "neutral", capturedAt = "2026-11-01T12:00:00Z",
            location = place))
        val jpeg = runBlocking { service.develop(dng) }
        try {
            // Original with GPS
            context.contentResolver.openInputStream(jpeg)!!.use {
                val ll = FloatArray(2)
                assertTrue("Original without GPS", android.media.ExifInterface(it).getLatLong(ll) && kotlin.math.abs(ll[0] - 48.1372) < 1e-3)
            }
            // shared copy without GPS (default), otherwise identical
            val copy = runBlocking { PhotoExport.get(context).shareCopy(dng, java.io.File(context.cacheDir, "share")) }
            val exif = android.media.ExifInterface(copy.absolutePath)
            assertFalse("shared copy with location", exif.getLatLong(FloatArray(2)))
            assertEquals("NLG", exif.getAttribute(android.media.ExifInterface.TAG_SOFTWARE))
            val bmp = android.graphics.BitmapFactory.decodeFile(copy.absolutePath)
            assertTrue("Copy not readable", bmp != null && bmp.width > 0)
            // Export: DNG and TIFF into the MediaStore
            val dngUri = runBlocking { PhotoExport.get(context).exportDng(dng) }
            val tiffUri = runBlocking { service.exportTiff(dng) }
            val dngSize = context.contentResolver.openInputStream(dngUri)!!.use { it.readBytes().size }
            assertEquals(dng.length().toInt(), dngSize)
            val tiff = context.contentResolver.openInputStream(tiffUri)!!.use { it.readBytes() }
            Log.i("nlg.test", "Export: DNG $dngSize bytes, TIFF ${tiff.size} bytes")
            assertTrue("no TIFF", tiff[0] == 'I'.code.toByte() && tiff[2] == 42.toByte() && tiff.size > 1_000_000)
            context.contentResolver.delete(dngUri, null, null)
            context.contentResolver.delete(tiffUri, null, null)
        } finally {
            runBlocking { service.store.delete(dng) }
        }
    }
}
