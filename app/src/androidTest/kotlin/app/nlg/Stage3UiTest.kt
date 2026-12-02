package app.nlg

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.media.DevelopService
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UX stage 3 and strength (docs/27, docs/28 §5) on the device. Inputs go through the Compose test rule only to NLG, never to
 * other apps. The strength is reset to 100 % at the end.
 */
@RunWith(AndroidJUnit4::class)
class Stage3UiTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val pro = UiModeRule(app.nlg.core.settings.UiMode.PRO, noHorizon = true)

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun started(): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.effectiveSettings() != null }
        return ViewfinderDiagnostics.active!!
    }

    /** Tapping the selected pill opens the control; 50 % take effect in the viewfinder and appear in the pill. */
    @Test
    fun strengthSliderFromThePill() {
        val c = started()
        compose.waitForIdle()
        val name = c.filmLibrary.film(c.selectedFilm!!).name
        compose.onAllNodes(hasText(name) and hasClickAction()).onFirst().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("preset_strength")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("preset_strength").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.waitUntil(5_000) { kotlin.math.abs((c.effectiveSettings()?.strength ?: 1f) - 0.5f) < 0.01f }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("$name · 50 %")).fetchSemanticsNodes().isNotEmpty() }
        // back to 100 %
        compose.onNodeWithTag("preset_strength").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.waitUntil(5_000) { (c.effectiveSettings()?.strength ?: 0f) > 0.99f }
    }

    /**
     * Info sheet of a photo: the value list shows the controls as before format 3 under the earlier keys (ev,
     * filtrationCc, lens …), no qualified names (UI unchanged, spec §5.9).
     */
    @Test
    fun infoValuesLookLikeBefore() {
        val service = DevelopService.get(context)
        val shot = service.store.shots().firstOrNull {
            service.store.readRecipe(it)?.let { r -> r.developed["jpeg"] != null && r.settings.isNotEmpty() } == true
        }
        assumeTrue("developed photo with controls required", shot != null)
        // The value list exists only in Pro
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", app.nlg.core.settings.UiMode.SWITCH_VISIBLE)
        started()
        val res = context.resources
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("viewfinder_menu")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText(res.getString(app.nlg.feature.viewfinder.R.string.viewfinder_menu_gallery))).onFirst().performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasClickAction() and hasTestTag("gallery_shot_${shot!!.name}")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasTestTag("gallery_loading")).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodes(hasClickAction() and hasTestTag("gallery_shot_${shot!!.name}")).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("photo_viewer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("photo_info").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("photo_info_sheet")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("photo_info_values_toggle").performSemanticsAction(SemanticsActions.OnClick)  // button may lie below the edge of the sheet
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("photo_info_values")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText("ev  ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText("lens  ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, compose.onAllNodes(hasText("core.", substring = true)).fetchSemanticsNodes().size)
        androidx.test.espresso.Espresso.pressBack()
    }

    /** Menu as sheet → gallery → photo view (info, swiping) → darkroom, in Pro right away with all settings. */
    @Test
    fun menuGalleryViewerDarkroom() {
        val service = DevelopService.get(context)
        val developed = service.store.shots().count { service.store.readRecipe(it)?.developed?.get("jpeg") != null }
        assumeTrue("at least two developed photos required", developed >= 2)
        // The darkroom with tabs exists only in Pro
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", app.nlg.core.settings.UiMode.SWITCH_VISIBLE)
        started()
        val res = context.resources
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("viewfinder_menu")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText(res.getString(app.nlg.feature.viewfinder.R.string.viewfinder_menu_gallery))).onFirst().performClick()
        // Gallery: open the first photo (grid loads briefly)
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size > 3 &&
                compose.onAllNodes(hasTestTag("gallery_loading")).fetchSemanticsNodes().isEmpty()
        }
        val first = service.store.shots().first { service.store.readRecipe(it)?.developed?.get("jpeg") != null }
        compose.onAllNodes(hasClickAction() and hasTestTag("gallery_shot_${first.name}")).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("photo_viewer")).fetchSemanticsNodes().isNotEmpty() }
        // Counter "k / n" at the top right
        fun counter(): String? = compose.onAllNodes(hasText(" / ", substring = true)).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text }
        compose.waitUntil(5_000) { counter() != null }
        val before = counter()
        // Info sheet
        compose.onNodeWithTag("photo_info").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("photo_info_sheet")).fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("photo_info_sheet")).fetchSemanticsNodes().isEmpty() }
        // Swipe to the next photo
        compose.onNodeWithTag("photo_viewer").performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { counter() != null && counter() != before }
        // Edit → darkroom: Pro opens right away with the tabs, without look card (docs/34 §4.2)
        compose.onNodeWithTag("photo_edit").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("darkroom_tab_film")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodes(hasTestTag("simple_card")).fetchSemanticsNodes().size)
    }

    /** Factory, tab "Bausteine" (blocks) (docs/33 §4.2): halation off → engine gets 0, on again → value of the film. */
    @Test
    fun modulesTabSwitchesSteps() {
        // The Factory tabs exist only in Pro
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", app.nlg.core.settings.UiMode.SWITCH_VISIBLE)
        val c = started()
        val res = context.resources
        compose.onAllNodes(hasContentDescription(res.getString(app.nlg.feature.viewfinder.R.string.viewfinder_open_factory)))
            .onFirst().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("factory_tab_modules")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("factory_tab_modules").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("module_halation")).fetchSemanticsNodes().isNotEmpty() }
        val before = c.effectiveSettings()!!.halation
        if (before > 0f) {
            compose.onNodeWithTag("module_halation").performClick()
            compose.waitUntil(5_000) { c.effectiveSettings()?.halation == 0f }
            compose.onNodeWithTag("module_halation").performClick()
            compose.waitUntil(5_000) { (c.effectiveSettings()?.halation ?: 0f) > 0f }
        }
    }
}
