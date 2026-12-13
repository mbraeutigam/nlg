package app.nlg

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.get
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.nlg.core.design.R as DR
import app.nlg.core.lookui.R as LR
import app.nlg.feature.viewfinder.R as VR

/**
 * Effects stay when the film, the speed or the front filter changes; those that need a black-and-white image go off on a
 * color film (docs/51 §3.1, §3.2). Each test discards its look.
 */
@RunWith(AndroidJUnit4::class)
class EffectsStayTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val mode = UiModeRule(UiMode.SIMPLE, noHorizon = true)

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    private val frame = "lantern_slide.amount"

    /** Opens the factory, switches the slide frame on, runs [test] and discards the look again. */
    private fun withSlideFrame(test: (ViewfinderController) -> Unit) {
        val context = compose.activity
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
        try {
            pickFilmTile("warm400")
            compose.waitUntil(20_000) { c.selectedFilm?.startsWith("warm") == true }
            compose.waitForIdle()
            if (compose.onAllNodes(hasTestTag("special_lantern_slide")).fetchSemanticsNodes().isEmpty())
                compose.onNodeWithTag("look_section_special").performScrollTo().performClick()
            compose.onNodeWithTag("special_lantern_slide").performScrollTo().performClick()
            compose.waitUntil(5_000) { c.effectiveSettings()?.get(frame) == 1f }
            test(c)
        } finally {
            compose.onNodeWithTag("factory_cancel").performClick()
            compose.onNodeWithText(context.getString(VR.string.factory_discard)).performClick()
            compose.waitForIdle()
        }
    }

    private fun assertFrame(c: ViewfinderController, what: String) {
        compose.waitForIdle()
        assertEquals("slide frame after $what", 1f, c.effectiveSettings()?.get(frame) ?: 0f, 1e-4f)
    }

    @Test
    fun filmAndSpeedInTheLookCard() = withSlideFrame { c ->
        pickFilmTile("bwneutral400")
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith("bwneutral") == true }
        assertFrame(c, "film")
        val speed = if (c.selectedFilm == "bwneutral200") "bwneutral400" else "bwneutral200"
        compose.onNodeWithTag("simple_speed_$speed").performScrollTo().performClick()
        compose.waitUntil(20_000) { c.selectedFilm == speed }
        assertFrame(c, "speed")
    }

    /** Metal toning needs a black-and-white image: off on a color film, back with undo (docs/51 §3.2). */
    @Test
    fun monoEffectGoesOffOnAColorFilm() = withSlideFrame { c ->
        pickFilmTile("bwneutral400")
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith("bwneutral") == true }
        compose.onNodeWithTag("special_metal_toning").performScrollTo().performClick()
        compose.waitUntil(5_000) { c.effectiveSettings()?.get("metal_toning.amount") == 1f }
        pickFilmTile("warm400")
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith("warm") == true }
        assertFrame(c, "color film")
        assertEquals(0f, c.effectiveSettings()?.get("metal_toning.amount") ?: 0f, 0f)
        compose.onNodeWithText(compose.activity.getString(LR.string.look_effect_mono_off,
            compose.activity.getString(LR.string.module_metal_toning_title))).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(VR.string.factory_undo)).performClick()
        compose.waitUntil(20_000) { c.effectiveSettings()?.get("metal_toning.amount") == 1f }
        assertFrame(c, "undo")
    }

    /** Regression: choosing a front filter in Pro removed the live effects until Undo. */
    @Test
    fun filterInPro() = withSlideFrame { c ->
        UiMode.testOverride.value = UiMode.PRO
        runBlocking { SettingsRepository.get(compose.activity).update { it.copy(uiMode = UiMode.PRO) } }  // recomposes the screen
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("factory_tab_light")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("factory_tab_light").performClick()
        compose.onNodeWithText(compose.activity.getString(DR.string.filter_yellow)).performScrollTo().performClick()
        compose.waitUntil(20_000) { c.selectedLook?.filters == listOf("gelb") }
        assertFrame(c, "filter")
    }

    private fun pickFilmTile(id: String) {
        compose.onNodeWithTag("simple_row_film").performScrollTo()
        val filmTile = SemanticsMatcher("Film tile") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("simple_film_") == true
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
            hasScrollToIndexAction() and hasAnyDescendant(filmTile), useUnmergedTree = true)
            .performScrollToNode(hasTestTag("simple_film_$id"))
        compose.onNodeWithTag("simple_film_$id").performScrollTo().performClick()
    }
}
