package app.nlg

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.get
import app.nlg.core.lookui.sameLookSettings
import app.nlg.core.presets.UserPreset
import app.nlg.core.settings.UiMode
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.nlg.core.design.R as DR
import app.nlg.core.lookui.R as LR
import app.nlg.feature.viewfinder.R as VR

/**
 * Effects in the viewfinder (docs/51 §3.1, §4.3): the chip in the header with ×, and what the preset bar does with them.
 * Screenshots in `files/ui-check`.
 */
@RunWith(AndroidJUnit4::class)
class EffectChipTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val mode = UiModeRule(UiMode.SIMPLE, noHorizon = true)

    @get:Rule(order = 2)
    val plain = PlainLookRule()

    @get:Rule(order = 3)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    // Read late: the app language is applied only after the activity starts
    private val toy by lazy { context.getString(LR.string.effect_recipe_toy_camera) }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun value(c: ViewfinderController, name: String) = c.effectiveSettings()?.get(name) ?: 0f

    /** Started viewfinder; [change] works in the look card on film [film], "Nur ausprobieren" (try only) keeps the look. */
    private fun withLook(film: String = "warm400", change: (ViewfinderController) -> Unit): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        assertTrue("no chip without effects", !exists("effect_chip"))
        compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
        compose.pickFilmTile(film)
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith(film.trimEnd { it.isDigit() }) == true && c.effectiveSettings() != null }
        compose.openLookSections()
        change(c)
        compose.onNodeWithTag("factory_save").performClick()
        compose.onNodeWithTag("factory_try_only").performClick()
        compose.waitForIdle()
        return c
    }

    private fun recipe(id: String) {
        compose.onNodeWithTag("effect_recipe_row").performScrollTo().performScrollToNode(hasTestTag("effect_recipe_$id"))
        compose.onNodeWithTag("effect_recipe_$id").performClick()
        compose.waitForIdle()
    }

    private fun chipSays(text: String) =
        compose.onNodeWithTag("effect_chip").assertContentDescriptionEquals(context.getString(VR.string.viewfinder_effects_active, text))

    /** Next or previous entry of the bar, as TalkBack does it; [also] runs at once, while the look is being baked. */
    private fun step(next: Boolean, also: () -> Unit = {}) {
        val label = context.getString(if (next) VR.string.carousel_next else VR.string.carousel_previous)
        val action = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
        compose.runOnUiThread { action.action(); also() }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val dir = File(context.filesDir, "ui-check").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bmp ->
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun recipeStaysInTheBarAndTheCrossSwitchesItOff() {
        val c = withLook { recipe("toy_camera") }
        compose.waitUntil(20_000) { c.selectedLook?.adjustments?.modules == listOf("rueckwand") }
        chipSays(toy)
        compose.onNodeWithTag("effect_chip").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithTag("effect_chip_off").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        save("chip_recipe")

        val film = c.selectedFilm
        step(next = true)
        compose.waitUntil(20_000) { c.selectedFilm != film }
        compose.waitForIdle()
        chipSays(toy)
        assertEquals("toy_camera", c.effects?.id)
        assertEquals(listOf("rueckwand"), c.selectedLook?.adjustments?.modules)
        assertEquals(1.2f, value(c, "vignette.ev"), 1e-4f)
        assertEquals("borrowed value", 25f, value(c, "lateral_ca.strength"), 1e-3f)
        val on = c.effectiveSettings()!!

        // ×: exactly the film again, Undo brings the recipe back
        compose.onNodeWithTag("effect_chip_off").performClick()
        compose.waitUntil(20_000) { c.selectedLook?.adjustments?.modules == emptyList<String>() && !exists("effect_chip") }
        assertNull(c.effects)
        assertTrue(sameLookSettings(c.filmDefaults!!, c.effectiveSettings()!!))
        compose.onNodeWithText(context.getString(VR.string.viewfinder_effects_off)).assertIsDisplayed()
        save("chip_off")
        compose.onNodeWithText(context.getString(DR.string.mode_undo)).performClick()
        compose.waitUntil(20_000) { c.selectedLook?.adjustments?.modules == listOf("rueckwand") && exists("effect_chip") }
        compose.waitForIdle()
        chipSays(toy)
        assertTrue(sameLookSettings(on, c.effectiveSettings()!!))
    }

    @Test
    fun theChipCountsAndOpensTheSection() {
        withLook {
            compose.toggleEffect("lantern_slide")
            compose.toggleEffect("dust")
            compose.toggleEffect("expired_film")
        }
        chipSays(context.resources.getQuantityString(VR.plurals.viewfinder_effects, 3, 3))
        save("chip_count")
        compose.onNodeWithTag("effect_chip").performClick()
        compose.waitUntil(5_000) { exists("look_section_effects") }
        compose.waitForIdle()
        compose.onNodeWithTag("look_section_effects").assertIsDisplayed()
        compose.onNodeWithTag("effect_recipe_row").assertIsDisplayed()
        save("chip_opens_card")
        // One effect less: singular
        compose.onNodeWithTag("special_dust_off").performScrollTo().performClick()
        compose.onNodeWithTag("special_expired_film_off").performScrollTo().performClick()
        compose.onNodeWithTag("factory_save").performClick()
        compose.onNodeWithTag("factory_try_only").performClick()
        compose.waitForIdle()
        chipSays(context.resources.getQuantityString(VR.plurals.viewfinder_effects, 1, 1))
    }

    /** A control moved while the next film is being baked keeps its value, the others come from the film. */
    @Test
    fun aControlMovedDuringTheBakingStays() {
        val c = withLook { compose.toggleEffect("dust") }
        val film = c.selectedFilm
        val brightness = compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_quick_brightness))
            .fetchSemanticsNode().config[SemanticsActions.SetProgress].action!!
        step(next = true) { brightness(1f) }
        compose.waitUntil(20_000) { c.selectedFilm != film }
        compose.waitForIdle()
        Thread.sleep(500)
        val s = c.effectiveSettings()!!
        assertEquals(1f, s.ev, 1e-3f)
        assertEquals(c.filmDefaults!!.contrast, s.contrast, 1e-4f)
        assertEquals(0.4f, s["dust.amount"]!!, 1e-4f)
    }

    @Test
    fun monoEffectGoesOffOnAColorFilm() {
        val c = withLook("bwneutral400") { compose.toggleEffect("metal_toning") }
        assertEquals(1f, value(c, "metal_toning.amount"), 1e-4f)
        val off = context.getString(LR.string.look_effect_mono_off, context.getString(LR.string.module_metal_toning_title))
        // Towards the color films at the start of the bar
        var steps = 0
        while (value(c, "metal_toning.amount") > 0f) {
            assertTrue("no color film found", steps++ < 8)
            val film = c.selectedFilm
            step(next = false)
            compose.waitUntil(20_000) { c.selectedFilm != film }
            compose.waitForIdle()
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(off)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(!exists("effect_chip"))
    }

    /** The effects of an own preset leave with it; choosing it replaces the effects of the look. */
    @Test
    fun ownPresetKeepsItsEffectsToItself() {
        val store = app.nlg.core.media.DevelopService.get(context).library.userPresets
        val name = "Chip-Test"
        store.all().filter { it.name == name }.forEach { store.delete(it.id) }
        try {
            store.save(UserPreset(UserPreset.newId(), name, "warm400", "neutral", createdAt = 1, aging = "zimmer10"))
            compose.activityRule.scenario.recreate()
            val c = withLook { recipe("rainy_slides") }
            // Own presets stand before the first film
            var steps = 0
            while (c.selectedLook?.aging != "zimmer10") {
                assertTrue("preset not found", steps++ < 40)
                val film = c.selectedLook
                step(next = false)
                compose.waitUntil(20_000) { c.selectedLook != film }
                compose.waitForIdle()
            }
            assertNull(c.effects)
            assertEquals(0f, value(c, "projector.amount"), 0f)
            chipSays(context.resources.getQuantityString(VR.plurals.viewfinder_effects, 1, 1))
            step(next = true)
            compose.waitUntil(20_000) { c.selectedLook?.aging == null }
            compose.waitForIdle()
            assertTrue(!exists("effect_chip"))
        } finally {
            store.all().filter { it.name == name }.forEach { store.delete(it.id) }
        }
    }
}
