package app.nlg

import android.Manifest
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.get
import app.nlg.core.lookui.sameLookSettings
import app.nlg.core.media.DevelopService
import app.nlg.core.settings.UiMode
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.nlg.core.lookui.R as LR
import app.nlg.feature.viewfinder.R as VR

/** Effect recipes in the look card (docs/51 §4.1): on, changed, replaced, undone and off; on a photo and in the darkroom. */
@RunWith(AndroidJUnit4::class)
class EffectRecipesTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val mode = UiModeRule(UiMode.SIMPLE, noHorizon = true)

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val slides = context.getString(LR.string.effect_recipe_rainy_slides)

    /** Opens the factory on a color film without effects. */
    private fun factory(): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
        compose.pickFilmTile("warm400")
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith("warm") == true && c.effectiveSettings() != null }
        compose.openLookSections()
        return c
    }

    private fun discard() {
        compose.onNodeWithTag("factory_cancel").performClick()
        compose.onNodeWithText(context.getString(VR.string.factory_discard)).performClick()
        compose.waitForIdle()
    }

    private fun tap(recipe: String) {
        compose.onNodeWithTag("effect_recipe_row").performScrollTo().performScrollToNode(hasTestTag("effect_recipe_$recipe"))
        compose.onNodeWithTag("effect_recipe_$recipe").performClick()
        compose.waitForIdle()
    }

    private fun waitState(res: Int, vararg name: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasTestTag("effect_recipe_state") and hasText(context.getString(res, *name))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun undo() = compose.onNodeWithText(context.getString(VR.string.factory_undo)).performClick()

    private fun value(c: ViewfinderController, name: String) = c.effectiveSettings()?.get(name) ?: 0f

    @Test
    fun onChangedReplacedUndoneAndOff() {
        val c = factory()
        try {
            val film = c.effectiveSettings()!!
            waitState(LR.string.effect_recipe_inactive)
            tap("rainy_slides")
            waitState(LR.string.effect_recipe_active, slides)
            compose.onNodeWithTag("effect_recipe_rainy_slides").assertIsSelected()
            assertEquals(1f, value(c, "projector.amount"), 1e-4f)

            // A single effect on top: the same recipe, changed
            compose.openLookSections()
            if (compose.onAllNodes(hasTestTag("special_lantern_slide")).fetchSemanticsNodes().isEmpty())
                compose.onNodeWithTag("look_section_special").performScrollTo().performClick()
            compose.onNodeWithTag("special_lantern_slide").performScrollTo().performClick()
            waitState(LR.string.effect_recipe_changed, slides)

            // Replaced as one step, with a front filter and borrowed brightness
            tap("day_for_night")
            waitState(LR.string.effect_recipe_active, context.getString(LR.string.effect_recipe_day_for_night))
            compose.waitUntil(20_000) { c.selectedLook?.filters == listOf("kalt131") }
            assertEquals(0f, value(c, "projector.amount"), 0f)
            assertEquals(-1.5f, value(c, "core.brightness_ev"), 1e-4f)
            undo()
            waitState(LR.string.effect_recipe_changed, slides)
            compose.waitUntil(20_000) { c.selectedLook?.filters == emptyList<String>() }
            assertEquals(1f, value(c, "lantern_slide.amount"), 1e-4f)
            assertEquals(film.brightnessEv, value(c, "core.brightness_ev"), 1e-4f)

            // Tap on the active tile: exactly the film again
            tap("rainy_slides")
            waitState(LR.string.effect_recipe_inactive)
            assertTrue(sameLookSettings(film, c.effectiveSettings()!!))
            assertNull(c.effects)
        } finally {
            discard()
        }
    }

    /** The recipe stays with the speed gesture, is stored in the photo and shows in the darkroom, also after a film change. */
    @Test
    fun photoWithRecipeInTheDarkroom() {
        val c = factory()
        tap("rainy_slides")
        waitState(LR.string.effect_recipe_active, slides)
        compose.onNodeWithTag("factory_save").performClick()
        compose.onNodeWithTag("factory_try_only").performClick()
        compose.waitForIdle()
        val service = DevelopService.get(context)
        run {
            // ISO gesture on the pill, as TalkBack triggers it
            val speed = c.filmLibrary.film(c.selectedFilm!!).speed!!
            val bar = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode()
            val label = context.getString(VR.string.carousel_speed_up)
            compose.runOnUiThread { bar.config[SemanticsActions.CustomActions].single { it.label == label }.action() }
            compose.waitUntil(20_000) { c.filmLibrary.film(c.selectedFilm!!).speed!! > speed }
            compose.waitForIdle()
            assertEquals(1f, value(c, "projector.amount"), 1e-4f)
            assertEquals("rainy_slides", c.effects?.id)

            runBlocking { c.takePhoto() }
            val dng = (c.capture.state.value as CaptureState.Saved).dng
            try {
                val r = service.store.readRecipe(dng)!!
                assertEquals("rainy_slides", r.effects?.id)
                assertEquals(1f, r.settings["projector.amount"] ?: 0f, 1e-4f)
                compose.activityRule.scenario.close()
                val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.DARKROOM.name)
                    .putExtra(MainActivity.EXTRA_DNG, dng.absolutePath)
                ActivityScenario.launch<MainActivity>(intent).use {
                    compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("simple_card")).fetchSemanticsNodes().isNotEmpty() }
                    compose.openLookSections()
                    waitState(LR.string.effect_recipe_active, slides)
                    compose.onNodeWithTag("simple_speed_warm200").performScrollTo().performClick()
                    compose.waitUntil(20_000) { compose.onNodeWithTag("simple_speed_warm200").fetchSemanticsNode().config
                        .getOrElse(SemanticsProperties.Selected) { false } }
                    waitState(LR.string.effect_recipe_active, slides)
                    compose.onNodeWithTag("darkroom_develop").performClick()
                    compose.waitUntil(60_000) { service.store.readRecipe(dng)?.film == "warm200" }
                    val after = service.store.readRecipe(dng)!!
                    assertEquals("rainy_slides", after.effects?.id)
                    assertEquals(r.settings["dust.amount"], after.settings["dust.amount"])
                }
            } finally {
                runBlocking { service.store.delete(dng) }
            }
        }
    }
}
