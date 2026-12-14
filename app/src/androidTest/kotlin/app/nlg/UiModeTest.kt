package app.nlg

import android.Manifest
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.media.DevelopService
import app.nlg.core.media.RollService
import app.nlg.core.presets.OutputKind
import app.nlg.core.settings.Aspect
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Simple mode and Pro mode on the device (docs/34 §11). Inputs go through the Compose test rule only to NLG. */
@RunWith(AndroidJUnit4::class)
class UiModeTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val simple = UiModeRule(UiMode.SIMPLE, noHorizon = true)

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repo = SettingsRepository.get(context)

    private fun started(): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.effectiveSettings() != null }
        return ViewfinderDiagnostics.active!!
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun switchInMenu(toPro: Boolean) {
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { exists("viewfinder_menu") }
        compose.onNodeWithTag(if (toPro) "mode_pro" else "mode_simple").performClick()
        compose.waitUntil(5_000) { repo.current.uiMode == (if (toPro) UiMode.PRO else UiMode.SIMPLE) }
        androidx.test.espresso.Espresso.pressBack()  // close menu
        compose.waitUntil(5_000) { !exists("viewfinder_menu") }
    }

    /**
     * Simple: no chips for long, 2× and roll (the color temperature is also here); HDR only auto/off via tap; the
     * format cycles through four.
     */
    @Test
    fun simpleHidesProControlsAndCyclesFourFormats() {
        started()
        compose.waitForIdle()
        for (tag in listOf("hdr_chip", "long_chip", "double_chip", "roll_chip", "bokeh_chip", "factory_all_settings"))
            assertTrue("$tag visible in simple mode", !exists(tag))
        // HDR: one tap toggles between auto and off; the pro choice in hdr stays
        val proHdr = app.nlg.core.settings.HdrMode.BRACKET
        runBlocking { repo.update { it.copy(hdr = proHdr, hdrSimpleOff = false) } }
        compose.onNodeWithTag("hdr_toggle").performClick()
        compose.waitUntil(3_000) { repo.current.hdrSimpleOff }
        compose.onNodeWithTag("hdr_toggle").performClick()
        compose.waitUntil(3_000) { !repo.current.hdrSimpleOff }
        assertTrue("pro HDR kept", repo.current.hdr == proHdr)
        runBlocking { repo.update { it.copy(aspect = Aspect.R3_2) } }
        compose.waitForIdle()
        val seen = mutableListOf<Aspect>()
        repeat(4) {
            compose.onNodeWithTag("aspect_chip").performClick()
            compose.waitUntil(3_000) { repo.current.aspect != (seen.lastOrNull() ?: Aspect.R3_2) }
            seen += repo.current.aspect
        }
        assertEquals(listOf(Aspect.R4_3, Aspect.R1_1, Aspect.R16_9, Aspect.R3_2), seen)
    }

    /**
     * Pro switch hidden (UiMode.SWITCH_VISIBLE = false): neither in the menu nor in the settings; even a
     * stored PRO leaves the app in simple mode.
     */
    @Test
    fun proSwitchHiddenKeepsSimple() {
        assumeTrue("Pro switch visible", !UiMode.SWITCH_VISIBLE)
        runBlocking { repo.update { it.copy(uiMode = UiMode.PRO) } }
        try {
            val c = started()
            compose.waitForIdle()
            assertEquals(UiMode.SIMPLE, c.uiMode)
            assertTrue("Pro chip visible", !exists("long_chip"))
            compose.onNodeWithTag("viewfinder_menu_button").performClick()
            compose.waitUntil(5_000) { exists("viewfinder_menu") }
            assertTrue("Switch in the menu", !exists("mode_pro") && !exists("mode_simple"))
            compose.onAllNodes(androidx.compose.ui.test.hasText(text(app.nlg.feature.viewfinder.R.string.viewfinder_settings)))
                .onFirst().performClick()
            compose.waitUntil(5_000) { exists("settings_list") }
            assertTrue("Switch in the settings", !exists("mode_pro") && !exists("setting_uiMode"))
        } finally {
            runBlocking { repo.update { it.copy(uiMode = UiMode.SIMPLE) } }
        }
    }

    /** Switch via the menu: the chips appear, the viewfinder keeps running (the same one, frame counter rises). */
    @Test
    fun switchingToProKeepsTheViewfinderRunning() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        val c = started()
        val frames = c.stats().frames
        switchInMenu(toPro = true)
        compose.waitUntil(5_000) { exists("long_chip") }
        assertSame("Viewfinder reopened", c, ViewfinderDiagnostics.active)
        compose.waitUntil(5_000) { c.stats().frames > frames + 10 }
        assertEquals(UiMode.PRO, c.uiMode)
    }

    /** Back to Simple with a loaded roll: the roll pauses, a photo does not land on it. */
    @Test
    fun rollPausesInSimpleMode() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        val c = started()
        assumeTrue("Camera without raw", c.cameraInfo?.hasRaw == true)
        val service = DevelopService.get(context)
        assumeTrue("a roll is already loaded", RollService.get(context).rolls.loaded() == null)
        switchInMenu(toPro = true)
        runBlocking { c.loadRoll("orange400", "neutral", 3, 0.0) }
        compose.waitUntil(5_000) { c.roll != null }
        val rollId = c.roll!!.id
        try {
            switchInMenu(toPro = false)
            compose.waitUntil(5_000) { c.uiMode == UiMode.SIMPLE }
            assertNull("Roll not paused", c.roll)
            assertTrue(c.rollPaused)
            val uri = runBlocking { c.takePhoto() }
            val state = c.capture.state.value
            assertTrue("Photo not developed: $state", uri != null && state is CaptureState.Saved)
            assertEquals("Photo on the roll", 0, RollService.get(context).rolls.loaded()!!.exposed)
            runBlocking { service.store.delete((state as CaptureState.Saved).dng) }
            // in Pro the roll continues
            switchInMenu(toPro = true)
            compose.waitUntil(5_000) { c.roll?.id == rollId }
        } finally {
            runBlocking { RollService.get(context).discardRoll(rollId) }
        }
    }

    /** Look card in the darkroom with all ten rows (film with family and output scan or print). */
    @Test
    fun darkroomLookCardHasTenRows() {
        val service = DevelopService.get(context)
        val dng = service.store.shots().firstOrNull { service.store.readRecipe(it)?.developed?.get("jpeg") != null }
        assumeTrue("a developed photo required", dng != null)
        val lib = service.library
        val film = lib.carouselFilms.firstOrNull { f ->
            lib.familyOf(lib.variantBase(f.id)?.id ?: f.id).size > 1 &&
                lib.outputKind(f.defaultOutput) in setOf(OutputKind.SCAN, OutputKind.PRINT)
        }
        assumeTrue("no film with family and scan/print", film != null)
        started()
        // Menu → gallery → photo → edit (like a user in simple mode)
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { exists("viewfinder_menu") }
        compose.onAllNodes(androidx.compose.ui.test.hasText(context.getString(app.nlg.feature.viewfinder.R.string.viewfinder_menu_gallery)))
            .onFirst().performClick()
        compose.waitUntil(15_000) { exists("gallery_shot_${dng!!.name}") && !exists("gallery_loading") }
        compose.onNodeWithTag("gallery_shot_${dng!!.name}").performScrollTo().performClick()
        compose.waitUntil(10_000) { exists("photo_edit") }
        compose.onNodeWithTag("photo_edit").performClick()
        compose.waitUntil(20_000) { exists("simple_row_film") }
        // Choose a film with family and scan/print: then there are sensitivity and warmth
        compose.onNodeWithTag("simple_row_film").performScrollTo().performClick()
        if (exists("simple_film_${film!!.id}")) compose.onNodeWithTag("simple_film_${film.id}").performScrollTo().performClick()
        compose.openLookSections()
        compose.waitUntil(20_000) { exists("simple_row_speed") && exists("simple_row_warmth") }
        for (r in listOf("film", "speed", "strength", "push", "exposure", "contrast", "highlights", "shadows", "warmth", "tone_shadows", "tone_highlights", "grain", "glow", "bloom", "sharpness", "matte"))
            compose.onNodeWithTag("simple_row_$r").performScrollTo().assertExists()
        compose.onNodeWithTag("effect_add").performScrollTo().assertExists()
        // Hint to Pro only as long as the switch exists (UiMode.SWITCH_VISIBLE)
        if (UiMode.SWITCH_VISIBLE) compose.onNodeWithTag("look_more_in_pro").performScrollTo().assertExists()
        else assertTrue("Hint to Pro despite hidden switch", !exists("look_more_in_pro"))
        assertTrue("Pro values visible in the darkroom", !exists("darkroom_tab_film"))
    }

    /**
     * Simple mode: menu → gallery → photo view (info, swiping) → darkroom with the look card and without the
     * tabs of Pro (docs/34 §4). Counterpart to Stage3UiTest.menuGalleryViewerDarkroom, also runs without the Pro switch.
     */
    @Test
    fun menuGalleryViewerDarkroomSimple() {
        val service = DevelopService.get(context)
        fun developed() = service.store.shots().filter { service.store.readRecipe(it)?.developed?.get("jpeg") != null }
        val c = started()
        // If developed photos are missing (fresh emulator), the test captures them itself and deletes them again at the end
        val taken = ArrayList<java.io.File>()
        repeat(2 - developed().size.coerceAtMost(2)) {
            runBlocking { c.takePhoto() }
            (c.capture.state.value as? CaptureState.Saved)?.let { taken += it.dng }
        }
        try {
            browseToDarkroom(developed())
        } finally {
            runBlocking { taken.forEach { service.store.delete(it) } }
        }
    }

    private fun browseToDarkroom(developed: List<java.io.File>) {
        assumeTrue("at least two developed photos required", developed.size >= 2)
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { exists("viewfinder_menu") }
        compose.onAllNodes(androidx.compose.ui.test.hasText(text(app.nlg.feature.viewfinder.R.string.viewfinder_menu_gallery)))
            .onFirst().performClick()
        // Gallery: open the newest developed photo (grid loads briefly)
        val first = developed.first()
        compose.waitUntil(15_000) { exists("gallery_shot_${first.name}") && !exists("gallery_loading") }
        compose.onNodeWithTag("gallery_shot_${first.name}").performScrollTo().performClick()
        compose.waitUntil(10_000) { exists("photo_viewer") }
        // Counter "k / n" at the top right
        fun counter(): String? = compose.onAllNodes(androidx.compose.ui.test.hasText(" / ", substring = true))
            .fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text }
        compose.waitUntil(5_000) { counter() != null }
        val before = counter()
        // Open and close the info sheet
        compose.onNodeWithTag("photo_info").performClick()
        compose.waitUntil(5_000) { exists("photo_info_sheet") }
        androidx.test.espresso.Espresso.pressBack()
        compose.waitUntil(5_000) { !exists("photo_info_sheet") }
        // Swipe to the next photo
        compose.onNodeWithTag("photo_viewer").performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { counter() != null && counter() != before }
        // Edit → darkroom: Simple shows the look card, no tabs
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("photo_edit") and androidx.compose.ui.test.isEnabled())
            .fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("photo_edit").performClick()
        compose.waitUntil(20_000) { exists("simple_card") && exists("darkroom_image") }
        assertTrue("Pro tab in simple mode", !exists("darkroom_tab_film"))
        compose.onNodeWithTag("simple_row_film").performScrollTo().assertExists()
    }

    private fun text(res: Int) = context.getString(res)
    private fun hasTextNow(t: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(t, substring = true))
        .fetchSemanticsNodes().isNotEmpty()

    /** Pro → Simple during a running double exposure: confirmation prompt first; "Abbrechen" (cancel) stays in Pro, "Verwerfen" (discard) switches. */
    @Test
    fun doubleExposureAsksBeforeSimple() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        runBlocking { repo.update { it.copy(uiMode = UiMode.PRO) } }
        val c = started()
        assumeTrue("Camera without raw", c.cameraInfo?.hasRaw == true)
        try {
            runBlocking { c.setDoubleMode(2) }
            assertNull("first exposure already develops", runBlocking { c.takePhoto() })
            compose.waitUntil(5_000) { c.doubleDone == 1 }
            compose.onNodeWithTag("viewfinder_menu_button").performClick()
            compose.waitUntil(5_000) { exists("viewfinder_menu") }
            compose.onNodeWithTag("mode_simple").performClick()
            compose.waitUntil(5_000) { exists("discard_double") }
            assertTrue(hasTextNow(text(app.nlg.core.design.R.string.mode_discard_double_title)))
            // Cancel: stays Pro, the exposure stays
            compose.onNode(androidx.compose.ui.test.hasText(text(app.nlg.core.design.R.string.common_cancel)) and
                androidx.compose.ui.test.hasClickAction()).performClick()
            compose.waitUntil(5_000) { !exists("discard_double") }
            assertEquals(UiMode.PRO, repo.current.uiMode)
            assertEquals(1, c.doubleDone)
            // Discard: exposure gone, Simple on
            compose.onNodeWithTag("mode_simple").performClick()
            compose.waitUntil(5_000) { exists("discard_double") }
            compose.onNodeWithTag("discard_double").performClick()
            compose.waitUntil(5_000) { repo.current.uiMode == UiMode.SIMPLE && c.uiMode == UiMode.SIMPLE }
            assertEquals(0, c.doubleDone)
            assertNull("Double exposure applies in simple mode", c.doubleCount)
        } finally {
            runBlocking { repo.update { it.copy(uiMode = UiMode.PRO) } }
            compose.waitUntil(5_000) { c.uiMode == UiMode.PRO }
            runBlocking { c.setDoubleMode(null) }
        }
    }

    /**
     * Pro → Simple with long exposure selected: hint "Langzeitbelichtung ist aus" (long exposure is off); in Pro it
     * applies again.
     */
    @Test
    fun longExposureOffInSimpleWithHint() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        runBlocking { repo.update { it.copy(uiMode = UiMode.PRO) } }
        val c = started()
        val plan = app.nlg.feature.viewfinder.LongPlan(2.0)
        try {
            c.longPlan = plan
            switchInMenu(toPro = false)
            compose.waitUntil(5_000) { hasTextNow(text(app.nlg.core.design.R.string.mode_simple_on_long)) }
            compose.waitUntil(5_000) { c.uiMode == UiMode.SIMPLE }
            assertNull(c.longPlan)
            assertTrue(c.longChosen)
            switchInMenu(toPro = true)
            compose.waitUntil(5_000) { c.uiMode == UiMode.PRO }
            assertEquals(plan, c.longPlan)
        } finally {
            c.longPlan = null
        }
    }

    /** Switch in the settings: Simple shows few entries without search, Pro all; hint with "Rückgängig" (undo). */
    @Test
    fun settingsSwitchShowsLevels() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        started()
        compose.onNodeWithTag("viewfinder_menu_button").performClick()
        compose.waitUntil(5_000) { exists("viewfinder_menu") }
        compose.onAllNodes(androidx.compose.ui.test.hasText(text(app.nlg.feature.viewfinder.R.string.viewfinder_settings)))
            .onFirst().performClick()
        compose.waitUntil(5_000) { exists("settings_list") }
        assertTrue("Pro setting in simple mode", !exists("setting_fileQuality"))
        assertTrue("Developer area in simple mode", !exists("setting_cameraReport"))
        compose.onNodeWithTag("setting_aspect").assertExists()
        compose.onNodeWithTag("mode_pro").performClick()
        compose.waitUntil(5_000) { repo.current.uiMode == UiMode.PRO && exists("setting_fileQuality") }
        compose.waitUntil(5_000) { hasTextNow(text(app.nlg.core.design.R.string.mode_pro_on)) }
        // Undo in the hint restores
        compose.onNode(androidx.compose.ui.test.hasText(text(app.nlg.core.design.R.string.mode_undo)) and
            androidx.compose.ui.test.hasClickAction()).performClick()
        compose.waitUntil(5_000) { repo.current.uiMode == UiMode.SIMPLE && !exists("setting_fileQuality") }
    }

    /**
     * "+ Anpassungen" (+ adjustments) in simple mode: sheet with the Pro values; "Auf den Film zurücksetzen"
     * (reset to the film) removes them.
     */
    @Test
    fun proValuesSheetListsAndResets() {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", UiMode.SWITCH_VISIBLE)
        runBlocking { repo.update { it.copy(uiMode = UiMode.PRO) } }
        val c = started()
        val store = app.nlg.core.media.DevelopService.get(context).library.userPresets
        val name = "UiMode-Test Rotfilter"
        store.all().filter { it.name == name }.forEach { store.delete(it.id) }
        try {
            // Choose a lens filter in Pro and save as preset (the look stays in the viewfinder afterwards)
            compose.onNodeWithTag("viewfinder_menu_button").assertExists()
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(
                text(app.nlg.feature.viewfinder.R.string.viewfinder_open_factory))).onFirst().performClick()
            compose.waitUntil(10_000) { exists("factory_tab_light") }
            compose.onNodeWithTag("factory_tab_light").performScrollTo().performClick()
            val red = text(app.nlg.core.design.R.string.filter_red)
            compose.waitUntil(5_000) { hasTextNow(red) }
            compose.onAllNodes(androidx.compose.ui.test.hasText(red) and androidx.compose.ui.test.hasClickAction())
                .onFirst().performScrollTo().performClick()
            compose.onNodeWithTag("factory_save").performClick()
            compose.onNodeWithTag("factory_name").performTextReplacement(name)
            compose.onNodeWithTag("factory_save_confirm").performClick()
            compose.waitUntil(10_000) { store.all().any { it.name == name } && !exists("factory_save") }
            // Simple: label and sheet
            switchInMenu(toPro = false)
            compose.waitUntil(5_000) { exists("more_adjustments") }
            compose.onNodeWithTag("more_adjustments").performClick()
            compose.waitUntil(5_000) { exists("pro_values_sheet") }
            assertTrue("Filter missing in the sheet", hasTextNow(red))
            compose.onNodeWithTag("reset_to_film").performClick()
            compose.waitUntil(20_000) { !exists("pro_values_sheet") && !exists("more_adjustments") }
        } finally {
            store.all().filter { it.name == name }.forEach { store.delete(it.id) }
        }
    }

    /** Gallery in simple mode: long press selects, "Löschen" (delete) asks for confirmation and removes only this photo. */
    @Test
    fun galleryDeletesSelectedPhoto() {
        val c = started()
        assumeTrue("Camera without raw", c.cameraInfo?.hasRaw == true)
        assumeTrue("Roll loaded", c.roll == null)
        runBlocking { c.takePhoto() }
        val state = c.capture.state.value
        assumeTrue("Photo not developed: $state", state is CaptureState.Saved)
        val dng = (state as CaptureState.Saved).dng
        try {
            compose.onNodeWithTag("viewfinder_menu_button").performClick()
            compose.waitUntil(5_000) { exists("viewfinder_menu") }
            compose.onAllNodes(androidx.compose.ui.test.hasText(text(app.nlg.feature.viewfinder.R.string.viewfinder_menu_gallery)))
                .onFirst().performClick()
            compose.waitUntil(15_000) { exists("gallery_shot_${dng.name}") && !exists("gallery_loading") }
            compose.onNodeWithTag("gallery_shot_${dng.name}").performScrollTo()
                .performTouchInput { longClick() }
            compose.waitUntil(5_000) { exists("gallery_delete_selected") }
            assertTrue("Contact sheet in simple mode", !hasTextNow(text(app.nlg.feature.gallery.R.string.gallery_contact_sheet)))
            compose.onNodeWithTag("gallery_delete_selected").performClick()
            compose.onNodeWithTag("gallery_delete_confirm").performClick()
            compose.waitUntil(10_000) { !dng.exists() && !exists("gallery_shot_${dng.name}") }
        } finally {
            if (dng.exists()) runBlocking { DevelopService.get(context).store.delete(dng) }
        }
    }
}
