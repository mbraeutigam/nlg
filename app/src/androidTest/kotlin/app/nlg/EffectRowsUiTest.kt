package app.nlg

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.design.NlgTheme
import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.lookui.EffectPick
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.LookCard
import app.nlg.core.lookui.SpecialEffects
import app.nlg.core.media.DevelopService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.nlg.core.lookui.R as LR

/**
 * Section "Effekte" (effects) and its sheet (docs/51 §4.1, §4.2) with a look held by the test: only active effects have a
 * row, search and groups, locked effects, and a row that stays while its strength is 0. Screenshots in `files/ui-check`.
 */
@RunWith(AndroidJUnit4::class)
class EffectRowsUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = DevelopService.get(context).library
    private val film = Viewfinder.FilmSettings()
    private var look by mutableStateOf(Look("warm400", library.film("warm400").defaultOutput, SceneLight.AUTO, null, null, false))
    private var s by mutableStateOf(film)

    private fun show(series: Boolean = true, dark: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                this.fontScale = fontScale
            }
            CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NlgTheme(systemBars = false) {
                    Surface {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            LookCard(library, look.film, s, film, library.outputKind(look.output), onFilm = {}, onSpeed = {},
                                onSettings = { s = it }, onPro = null, effects = EffectPick(look, null, series,
                                    onChange = { l, n -> look = l; s = n }, onPick = {}))
                        }
                    }
                }
            }
        }
        compose.openLookSections()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun openSheet() {
        compose.onNodeWithTag("effect_add").performScrollTo().performClick()
        compose.waitUntil(5_000) { exists("effect_list") }
    }

    private fun row(id: String) = compose.run {
        onNodeWithTag("effect_list").performScrollToNode(hasTestTag("add_$id"))
        onNodeWithTag("add_$id")
    }

    private fun drag(tag: String, v: Float) {
        compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(v) }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val dir = File(context.filesDir, "ui-check").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bmp ->
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun onlyActiveEffectsHaveARowAndTheSheetStaysOpen() {
        show()
        assertTrue(SpecialEffects.ALL.none { exists("effect_row_${it.id}") })
        openSheet()
        row("cyanotype").assertIsOff().assertHeightIsAtLeast(48.dp).performClick()
        row("cyanotype").assertIsOn()
        row("light_leak").performClick()
        row("light_leak").assertIsOn()
        // A tap on an active effect switches it off again
        row("cyanotype").performClick()
        row("cyanotype").assertIsOff()
        assertTrue("the sheet stays open", exists("effect_sheet"))
        androidx.test.espresso.Espresso.pressBack()
        compose.waitUntil(5_000) { !exists("effect_sheet") }
        assertEquals(listOf("light_leak"), SpecialEffects.ALL.map { it.id }.filter { exists("effect_row_$it") })
        assertEquals(listOf("rueckwand"), look.adjustments.modules)
        // The variant of the row is chosen; × takes the block out
        compose.onNodeWithTag("special_light_leak_rueckwand").assertIsSelected()
        compose.onNodeWithTag("special_light_leak_off").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), look.adjustments.modules)
        assertTrue(!exists("effect_row_light_leak"))
    }

    @Test
    fun searchAndGroups() {
        show()
        openSheet()
        val blue = context.getString(LR.string.effect_hint_cyanotype)
        compose.onNodeWithTag("effect_search").performTextReplacement(blue.uppercase())
        compose.waitUntil(5_000) { !exists("add_haze") }
        assertTrue("found by its short text", exists("add_cyanotype"))
        compose.onNodeWithTag("effect_search").performTextReplacement("xyzxyz")
        compose.waitUntil(5_000) { exists("effect_none_found") }
        compose.onNodeWithTag("effect_search").performTextReplacement("")
        compose.onNodeWithTag("effect_group_ageing").performScrollTo().performClick()
        compose.waitUntil(5_000) { !exists("add_haze") }
        for (id in listOf("dust", "scratches", "fading", "yellowing", "silvering", "expired_film")) row(id).assertExists()
    }

    /** Color film, print without paper and a photo without further frames: the rows say why they are locked. */
    @Test
    fun lockedEffectsShowTheReason() {
        show(series = false)
        openSheet()
        for ((id, reason) in listOf("metal_toning" to LR.string.look_special_mono_only, "toning" to LR.string.look_special_paper_only,
            "trichrome" to LR.string.look_special_capture_only)) {
            row(id).assertIsNotEnabled()
            compose.onNode(hasTestTag("add_$id") and hasText(context.getString(reason))).assertExists()
        }
        // The multi-lens and photo booth kinds work on a single frame
        row("sequence").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(3f, s["sequence.kind"])
    }

    @Test
    fun aRowStaysWhileItsStrengthIsZero() {
        s = SpecialEffects.ALL.single { it.id == "vignette" }.set(film, true)
        show()
        drag("special_vignette_amount", 0f)
        assertEquals(0f, s["vignette.ev"])
        assertTrue("row gone under the finger", exists("effect_row_vignette"))
        drag("special_vignette_amount", 0.5f)
        assertEquals(0.5f, s["vignette.ev"]!!, 1e-4f)
        // Extra controls behind "Mehr" (more)
        assertTrue(!exists("special_vignette_shape"))
        compose.onNodeWithTag("special_vignette_more").performScrollTo().performClick()
        compose.onNodeWithTag("special_vignette_shape").performScrollTo().assertExists()
        drag("special_vignette_amount", 0f)
        compose.onNodeWithTag("special_vignette_off").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("× removes the row", !exists("effect_row_vignette"))
    }

    /** × sets the strength to 0; the other controls keep their value. */
    @Test
    fun switchingOffKeepsTheOtherControls() {
        s = SpecialEffects.ALL.single { it.id == "halftone" }.set(film, true)
        show()
        compose.onNodeWithTag("special_halftone_more").performScrollTo().performClick()
        drag("special_halftone_kind", 1f)
        compose.onNodeWithTag("special_halftone_off").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(0f, s["halftone.amount"])
        assertEquals(1f, s["halftone.kind"])
        assertNull(look.filter)
    }

    /** Pictures of the section with no, one and five effects and of the sheet (search, group, locked rows). */
    private fun pictures(name: String, dark: Boolean, fontScale: Float) {
        show(series = false, dark = dark, fontScale = fontScale)
        fun at(tag: String, file: String) {
            compose.onNodeWithTag(tag).performScrollTo()
            compose.waitForIdle()
            save("${name}_$file")
        }
        at("effect_add", "0")
        fun on(id: String) = SpecialEffects.ALL.single { it.id == id }.set(look, s, true).let { (l, n) -> look = l; s = n }
        on("vignette")
        compose.waitForIdle()
        at("effect_add", "1")
        for (id in listOf("light_leak", "halftone", "dust", "fading")) on(id)
        compose.waitForIdle()
        at("effect_add", "5")
        openSheet()
        compose.waitForIdle()
        save("${name}_sheet")
        compose.onNodeWithTag("effect_group_print").performScrollTo().performClick()
        compose.waitForIdle()
        save("${name}_group")
        row("toning").assertExists()
        compose.waitForIdle()
        save("${name}_locked")
        compose.onNodeWithTag("effect_group_all").performScrollTo().performClick()
        compose.onNodeWithTag("effect_search").performTextReplacement(context.getString(LR.string.effect_hint_cyanotype).take(4))
        compose.waitForIdle()
        save("${name}_search")
    }

    @Test
    fun picturesLight() = pictures("effects_light", dark = false, fontScale = 1f)

    @Test
    fun picturesDark() = pictures("effects_dark", dark = true, fontScale = 1f)

    @Test
    fun picturesLargeFont() = pictures("effects_font2", dark = true, fontScale = 2f)
}
