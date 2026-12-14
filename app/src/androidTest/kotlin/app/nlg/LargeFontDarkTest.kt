package app.nlg

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.design.ModeSwitch
import app.nlg.core.design.NlgTheme
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.OutputKind
import app.nlg.core.lookui.LookCard
import androidx.compose.ui.test.assertIsSelected
import app.nlg.core.design.SceneLight
import app.nlg.core.lookui.withEffects
import app.nlg.core.lookui.isMono
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.EffectPick
import app.nlg.core.lookui.LookRow
import app.nlg.core.lookui.LookSteps
import app.nlg.core.lookui.ToneColor
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Simple mode with font scale 2.0 and in dark mode (docs/34 §7, §11). The test reproduces both only within the app
 * (font scale and night mode of the configuration); the device settings stay. Screenshots end up in
 * files/ui-check (to view: adb shell run-as de.mb.nlg.dev ls files/ui-check).
 */
@RunWith(AndroidJUnit4::class)
class LargeFontDarkTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = FilmLibrary(context)

    /** Film with family and output scan or print: all ten rows visible. */
    private val film = library.carouselFilms.first { f ->
        library.familyOf(library.variantBase(f.id)?.id ?: f.id).size > 1 &&
            library.outputKind(f.defaultOutput) in setOf(OutputKind.SCAN, OutputKind.PRINT)
    }

    @Composable
    private fun Variant(dark: Boolean, fontScale: Float, content: @Composable () -> Unit) {
        val base = LocalConfiguration.current
        val config = Configuration(base).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            this.fontScale = fontScale
        }
        val d = LocalDensity.current
        CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(d.density, fontScale)) {
            NlgTheme(systemBars = false) { Surface { content() } }
        }
    }

    private fun check(name: String, dark: Boolean, fontScale: Float) {
        val kind = library.outputKind(film.defaultOutput)
        // With toning and bloom: only then does the card also show balance and color of the glow (all rows)
        val d = Viewfinder.FilmSettings()
        val tuned = LookSteps.withToneShadows(d, ToneColor.BLUE).copy(bloom = LookSteps.BLOOM.last())
        // Recipe as after a tap on its tile
        val recipe = library.effectStack("rainy_slides")!!
        val (look, s) = withEffects(Look(film.id, film.defaultOutput, SceneLight.AUTO, null, null, false), tuned, d, null,
            recipe, library.isMono(film.id, kind))
        compose.setContent {
            Variant(dark, fontScale) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("ui_check")) {
                    ModeSwitch(pro = false, onChange = {})
                    LookCard(library, film.id, s, d, kind, onFilm = {}, onSpeed = {}, onSettings = {},
                        onPro = {}, effects = EffectPick(look, recipe.label(), onChange = { _, _ -> }, onPick = {}))
                }
            }
        }
        compose.openLookSections()
        // Every row present, touch targets at least 48 dp (beads of 36 dp sit in a 56 dp high string)
        for (r in LookRow.visible(family = true, kind = kind)) compose.onNodeWithTag("simple_row_${r.key}").performScrollTo()
        compose.onNodeWithTag("mode_simple").assertHeightIsAtLeast(40.dp)
        compose.onNodeWithTag("simple_speed_${film.id}").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("look_more_in_pro").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("effect_recipe_state").performScrollTo()
        compose.onNodeWithTag("effect_recipe_${recipe.id}").assertIsSelected().assertHeightIsAtLeast(48.dp)
        // One row per effect of the recipe, switched off with a target of 48 dp
        for (id in listOf("vignette", "dust", "scratches", "fading", "projector")) {
            compose.onNodeWithTag("effect_row_$id").performScrollTo()
            compose.onNodeWithTag("special_${id}_off").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("effect_add").performScrollTo().assertHeightIsAtLeast(48.dp)
        // Images top, middle, bottom
        for ((i, tag) in listOf("mode_simple", "simple_row_contrast", "effect_recipe_row", "effect_add", "look_more_in_pro").withIndex()) {
            compose.onNodeWithTag(tag).performScrollTo()
            compose.waitForIdle()
            save("${name}_$i", compose.onRoot().captureToImage().asAndroidBitmap())
        }
    }

    private fun save(name: String, bmp: Bitmap) {
        val dir = File(context.filesDir, "ui-check").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(File(dir, "$name.png").length() > 0)
    }

    @Test
    fun lookCardLargeFontLight() = check("look_font2_light", dark = false, fontScale = 2f)

    @Test
    fun lookCardLargeFontDark() = check("look_font2_dark", dark = true, fontScale = 2f)

    @Test
    fun lookCardLight() = check("look_light", dark = false, fontScale = 1f)

    @Test
    fun lookCardDark() = check("look_dark", dark = true, fontScale = 1f)
}
