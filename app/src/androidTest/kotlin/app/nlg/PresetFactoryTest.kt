package app.nlg

import android.Manifest
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.media.DevelopService
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.UserPreset
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.ExternalResource
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import app.nlg.feature.viewfinder.R as VR

/**
 * Presets Factory (docs/15 §8): open, choose film and push, save (preset with preview image); open again,
 * change, cancel and discard (look as before). The viewfinder keeps running meanwhile.
 */
@RunWith(AndroidJUnit4::class)
class PresetFactoryTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    /** Without horizon: its angle comes continuously from the sensor, Compose would never settle for the test. */
    @get:Rule(order = 1)
    val noHorizon = object : ExternalResource() {
        private val repo = SettingsRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)
        private var before: AppSettings? = null
        override fun before() {
            before = repo.stored()
            runBlocking { repo.update { it.copy(horizon = Horizon.OFF) } }
        }
        override fun after() {
            before?.let { b -> runBlocking { repo.update { b } } }
        }
    }

    @get:Rule(order = 2)
    val plain = PlainLookRule()

    @get:Rule(order = 3)
    val compose = createAndroidComposeRule<MainActivity>()

    private val name = "Factory-Test Grün"

    @Test
    fun buildSaveAndDiscard() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", app.nlg.core.settings.UiMode.SWITCH_VISIBLE)
        val context = compose.activity
        val store = DevelopService.get(context).library.userPresets
        store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        uiMode(simple = false)
        try {
            // Open via the controls button of the simple view
            compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
            compose.onNodeWithTag("factory_film_family_green400").performScrollTo().performClick()  // family, then sensitivity
            compose.waitForIdle()
            compose.onNodeWithTag("factory_film_green200").performScrollTo().performClick()
            compose.waitUntil(20_000) { c.selectedFilm == "green200" }
            compose.onNodeWithTag("factory_tab_develop").performClick()
            compose.onNodeWithTag("factory_push").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
            compose.waitForIdle()
            val frames = c.stats().frames
            // Save with own name
            compose.onNodeWithTag("factory_save").performClick()
            compose.onNodeWithTag("factory_name").performTextReplacement(name)
            compose.onNodeWithTag("factory_save_confirm").performClick()
            compose.waitUntil(10_000) { store.all().any { it.name == name } }
            val p = store.all().first { it.name == name }
            assertEquals("green200", p.film)
            assertEquals("green200", p.basedOn)
            val push = RecipeSettings.fromNamed(p.settings).push
            assertTrue("Push in the preset: $push", abs(push - 1f) < 1e-3f)
            assertTrue("Preview image missing", store.thumbnail(p.id).exists())
            compose.waitUntil(5_000) { c.stats().frames > frames + 5 }  // viewfinder kept running

            // Open again, choose another film, cancel and discard: the look returns
            compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
            compose.onNodeWithTag("factory_film_family_warm400").performScrollTo().performClick()
            compose.waitUntil(20_000) { c.selectedFilm == "warm400" }
            compose.onNodeWithTag("factory_cancel").performClick()
            compose.onNodeWithText(context.getString(VR.string.factory_discard)).performClick()
            compose.waitUntil(20_000) { c.selectedFilm == "green200" }

            // Edit own preset (long press in the preset bar) and save as new under a new name
            // entry = row of icon (factory/own) and name; the row is clickable
            compose.onAllNodes(hasClickAction() and hasAnyDescendant(hasText(name)), useUnmergedTree = true).onFirst()
                .performTouchInput { longClick() }
            compose.onNodeWithTag("factory_save").performClick()
            compose.onNodeWithTag("factory_save_overwrite").assertIsSelected()
            compose.onNodeWithTag("factory_name").performTextReplacement("$name Kopie")
            compose.onNodeWithTag("factory_save_as_new").assertIsSelected()  // different name → new preset
            compose.onNodeWithTag("factory_save_confirm").performClick()
            compose.waitUntil(10_000) { store.all().any { it.name == "$name Kopie" } }
            val copy = store.all().first { it.name == "$name Kopie" }
            assertTrue("no new preset", copy.id != p.id)
            assertEquals("Original changed", name, store.get(p.id)?.name)
        } finally {
            store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        }
    }

    /**
     * Simple mode (docs/34 §4.1): choose family and sensitivity, set expired film and grain, save; the
     * look card has no tabs.
     */
    @Test
    fun simpleModeBuildsAPreset() {
        val context = compose.activity
        val store = DevelopService.get(context).library.userPresets
        val simpleName = "$name einfach"
        store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        uiMode(simple = true)
        try {
            compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
            // Card with rows; one tap expands the stages. One entry per simulation: green (representative 400), then
            // sensitivity 200; no halo variant
            fun pick(row: String, option: String) {
                compose.openLookSections()
                compose.onNodeWithTag("simple_row_$row").performScrollTo().performClick()
                compose.onNodeWithTag(option).performScrollTo().performClick()
            }
            pickFilmTile("green400")
            // Green family; if a green was already selected (previous test), it keeps that sensitivity
            compose.waitUntil(20_000) { c.selectedFilm?.startsWith("green") == true }
            assertTrue(compose.onAllNodes(hasTestTag("simple_film_cinemanight400-halo")).fetchSemanticsNodes().isEmpty())
            pick("speed", "simple_speed_green200")
            compose.waitUntil(20_000) { c.selectedFilm == "green200" }
            compose.toggleEffect("expired_film")
            compose.waitUntil(20_000) { c.selectedLook?.aging == "zimmer10" }
            pick("grain", "simple_grain_3")  // "Mehr" (more) = 1.5
            compose.waitForIdle()
            // Simple has no tabs, only the hint to Pro at the end of the card (docs/34 §4.1)
            assertTrue(compose.onAllNodes(hasTestTag("factory_tab_develop")).fetchSemanticsNodes().isEmpty())
            // Hint to Pro only as long as the switch exists (UiMode.SWITCH_VISIBLE)
            if (app.nlg.core.settings.UiMode.SWITCH_VISIBLE) compose.onNodeWithTag("look_more_in_pro").performScrollTo().assertExists()
            else assertTrue(compose.onAllNodes(hasTestTag("look_more_in_pro")).fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("factory_save").performClick()
            compose.onNodeWithTag("factory_name").performTextReplacement(simpleName)
            compose.onNodeWithTag("factory_save_confirm").performClick()
            compose.waitUntil(10_000) { store.all().any { it.name == simpleName } }
            val p = store.all().first { it.name == simpleName }
            assertEquals("green200", p.film)
            assertEquals("zimmer10", p.aging)
            val grain = RecipeSettings.fromNamed(p.settings).grain
            assertTrue("Grain in the preset: $grain", abs(grain - 1.5f) < 0.05f)
        } finally {
            store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        }
    }

    /** Same name as an own preset (docs/15 §4): confirmation prompt, then overwritten (identifier stays, only one). */
    @Test
    fun sameNameAsksAndOverwrites() {
        val context = compose.activity
        val store = DevelopService.get(context).library.userPresets
        val same = "$name gleich"
        store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        val old = UserPreset(UserPreset.newId(), same, "warm400", "neutral", createdAt = 1)
        store.save(old)
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        uiMode(simple = true)
        try {
            compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
            // Tile of the family (representative), then sensitivity 100
            pickFilmTile(FilmLibrary(context.applicationContext).carouselFilmFor("saturated100")!!.id)
            compose.waitUntil(20_000) { c.selectedFilm?.startsWith("saturated") == true }
            compose.onNodeWithTag("simple_row_speed").performScrollTo().performClick()
            compose.onNodeWithTag("simple_speed_saturated100").performScrollTo().performClick()
            compose.waitUntil(20_000) { c.selectedFilm == "saturated100" }
            compose.onNodeWithTag("factory_save").performClick()
            compose.onNodeWithTag("factory_name").performTextReplacement(same)
            compose.onNodeWithTag("factory_save_confirm").performClick()
            compose.onNodeWithTag("preset_overwrite_confirm").assertExists().performClick()
            compose.waitUntil(10_000) { store.get(old.id)?.film == "saturated100" }
            assertEquals(1, store.all().count { it.name == same })
        } finally {
            store.all().filter { it.name.startsWith(name) }.forEach { store.delete(it.id) }
        }
    }

    /**
     * Choose film tile [id] of the look card. The tiles are in a LazyRow: only visible ones are composed,
     * so first scroll the bar to the tile.
     */
    private fun pickFilmTile(id: String) {
        compose.onNodeWithTag("simple_row_film").performScrollTo().performClick()
        val filmTile = SemanticsMatcher("Film tile") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("simple_film_") == true
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
            hasScrollToIndexAction() and hasAnyDescendant(filmTile), useUnmergedTree = true)
            .performScrollToNode(hasTestTag("simple_film_$id"))
        compose.onNodeWithTag("simple_film_$id").performScrollTo().performClick()
    }

    /** Mode of the app (docs/34): Simple shows the look card, Pro all tabs at once. The rule resets it afterwards. */
    private fun uiMode(simple: Boolean) {
        runBlocking { SettingsRepository.get(compose.activity).update {
            it.copy(uiMode = if (simple) app.nlg.core.settings.UiMode.SIMPLE else app.nlg.core.settings.UiMode.PRO) } }
        compose.waitForIdle()
    }
}
