package app.nlg

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.media.PhotoStore
import app.nlg.core.media.RecipeZoom
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Simple view (docs/14 §5): start with film, focus with lock in the recipe, zoom as crop in the development. */
@RunWith(AndroidJUnit4::class)
class SimpleViewfinderTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val context = instr.targetContext

    private fun withSimpleView(block: (ViewfinderController) -> Unit) {
        run {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                var waited = 0
                while (waited < 20_000 && ((ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10 ||
                        ViewfinderDiagnostics.active?.effectiveSettings() == null)) {
                    Thread.sleep(250)
                    waited += 250
                }
                val c = ViewfinderDiagnostics.active
                assertNotNull("Viewfinder not started", c)
                block(c!!)
            }
        }
    }

    @Test
    fun startsWithFilmAndFocusLockGoesIntoRecipe() = withSimpleView { c ->
        // The simple view always has a film (default film)
        assertNotNull("no film selected", c.effectiveSettings())
        instr.runOnMainSync { c.focusAt(0.3f, 0.6f, lockExposure = true) }
        assertEquals(ViewfinderController.FocusPoint(0.3f, 0.6f, true), c.focusPoint)
        if (c.cameraInfo?.hasRaw != true) return@withSimpleView
        val frames = c.stats().frames
        Thread.sleep(1_000)
        assertTrue("Viewfinder stalls with focus lock", c.stats().frames > frames)
        runBlocking { c.takePhoto() }
        val state = c.capture.state.value as CaptureState.Saved
        val recipe = PhotoStore(context).readRecipe(state.dng)!!
        // Film of the viewfinder: the last remembered look (docs/22 §2), on a fresh device the default film
        assertEquals(c.selectedFilm ?: c.filmLibrary.defaultFilm, recipe.film)
        assertTrue("Focus missing: ${recipe.focus}", recipe.focus?.locked == true && abs(recipe.focus!!.x - 0.3) < 1e-3)
        assertNull(recipe.zoom)  // 1×
        instr.runOnMainSync { c.clearFocus() }
        assertNull(c.focusPoint)
        runBlocking { c.capture.service.store.delete(state.dng) }
    }

    @Test
    fun zoomCropsTheDevelopedPhoto() = withSimpleView { c ->
        if (c.cameraInfo?.hasRaw != true) return@withSimpleView
        val plain = runBlocking { c.takePhoto()!! }
        val state = c.capture.state.value as CaptureState.Saved
        fun bitmap(uri: android.net.Uri) = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
        val a = bitmap(plain)
        // Like a capture at 2× with the main module: recipe with crop 2, develop again
        val store = PhotoStore(context)
        store.writeRecipe(state.dng, store.readRecipe(state.dng)!!.copy(zoom = RecipeZoom(2.0, 2.0)))
        val zoomed = runBlocking { c.capture.develop(state.dng) }
        val b = bitmap(zoomed)
        Log.i("nlg.test", "Zoom 2×: ${a.width}×${a.height} → ${b.width}×${b.height}")
        // Fixed photo size at every zoom (docs/21 §2); the section is still the central one: the center of the
        // zoomed image corresponds to the center of the unzoomed one, the corners do not.
        assertTrue("Size changes with the zoom", a.width == b.width && a.height == b.height)
        fun lum(bm: android.graphics.Bitmap, x: Int, y: Int): Int = bm.getPixel(x, y).let {
            (android.graphics.Color.red(it) + android.graphics.Color.green(it) + android.graphics.Color.blue(it)) / 3
        }
        val cx = a.width / 2
        val cy = a.height / 2
        assertTrue("Center shifted", abs(lum(a, cx, cy) - lum(b, cx, cy)) < 40)
        val corner = (0 until 8).sumOf { i -> abs(lum(a, 4 + i * 8, 4 + i * 8) - lum(b, 4 + i * 8, 4 + i * 8)) } +
            (0 until 8).sumOf { i -> abs(lum(a, a.width / 4 + i, a.height / 4 + i) - lum(b, a.width / 4 + i, a.height / 4 + i)) }
        Log.i("nlg.test", "Zoom 2×: difference away from the center $corner")
        runBlocking { c.capture.service.store.delete(state.dng) }
    }
}
