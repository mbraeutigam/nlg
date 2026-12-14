package app.nlg

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.IntentCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.get
import app.nlg.core.lookui.sameLookSettings
import app.nlg.core.media.DevelopService
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.EffectStacks
import app.nlg.core.presets.PresetNames
import app.nlg.core.presets.PresetShare
import app.nlg.core.presets.Shared
import app.nlg.core.presets.UserPreset
import app.nlg.core.settings.UiMode
import app.nlg.feature.viewfinder.CaptureState
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.nlg.core.lookui.R as LR
import app.nlg.feature.viewfinder.R as VR

/**
 * Own effect recipes in the app (docs/51 §9.4): save, overwrite, rename, delete with undo, the label of a deleted recipe,
 * share and import.
 */
@RunWith(AndroidJUnit4::class)
class OwnRecipesTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val mode = UiModeRule(UiMode.SIMPLE, noHorizon = true)

    @get:Rule(order = 2)
    val plain = PlainLookRule()

    @get:Rule(order = 3)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val service = DevelopService.get(context)
    private val store = service.library.ownEffects
    private val before = store.all().map { it.id }.toSet()

    @After
    fun removeOwn() = store.all().filter { it.id !in before }.forEach { store.delete(it.id) }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(tag: String) = compose.waitUntil(20_000) { exists(tag) }

    private fun value(c: ViewfinderController, name: String) = c.effectiveSettings()?.get(name) ?: 0f

    private fun created(): List<EffectStack> = store.all().filter { it.id !in before }

    private fun viewfinder(): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        return ViewfinderDiagnostics.active!!
    }

    private fun openCard() {
        compose.onNodeWithContentDescription(context.getString(VR.string.viewfinder_open_factory)).performClick()
        compose.openLookSections()
    }

    private fun keepLook() {
        compose.onNodeWithTag("factory_save").performClick()
        compose.onNodeWithTag("factory_try_only").performClick()
        compose.waitForIdle()
    }

    private fun tile(id: String) {
        compose.onNodeWithTag("effect_recipe_row").performScrollTo().performScrollToNode(hasTestTag("effect_recipe_$id"))
        compose.onNodeWithTag("effect_recipe_$id").performClick()
        compose.waitForIdle()
    }

    private fun waitState(res: Int, vararg name: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasTestTag("effect_recipe_state") and hasText(context.getString(res, *name))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openSave() {
        compose.onNodeWithTag("effect_save").performScrollTo().performClick()
        waitFor("effect_save_confirm")
    }

    private fun confirmSave() {
        compose.onNodeWithTag("effect_save_confirm").performClick()
        compose.waitUntil(5_000) { !exists("effect_save_confirm") }
    }

    /** The app on its start page [screen]. */
    private fun launch(screen: Screen, more: Intent.() -> Unit = {}, test: () -> Unit) {
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, screen.name).apply(more)
        ActivityScenario.launch<MainActivity>(intent).use { test() }
    }

    @Test
    fun savedOverwrittenAndOff() {
        val c = viewfinder()
        openCard()
        compose.pickFilmTile("warm400")
        compose.waitUntil(20_000) { c.selectedFilm?.startsWith("warm") == true && c.effectiveSettings() != null }
        assertTrue("nothing to save without effects", !exists("effect_save"))

        // One effect: its name is the suggestion
        compose.toggleEffect("dust")
        openSave()
        compose.onNodeWithTag("effect_save_name").assertTextContains(context.getString(LR.string.modules_dust))
        assertTrue("no recipe to overwrite", !exists("effect_save_overwrite"))
        compose.onNodeWithTag("effect_save_name").performTextReplacement("  ")
        compose.onNodeWithTag("effect_save_confirm").assertIsNotEnabled()
        // The name of a starter is taken
        val newsprint = context.getString(LR.string.effect_recipe_newsprint)
        compose.onNodeWithTag("effect_save_name").performTextReplacement(newsprint)
        confirmSave()
        val own = created().single()
        assertEquals("$newsprint (2)", own.name)
        assertEquals(mapOf("dust.amount" to 0.4f), own.values.live)
        waitState(LR.string.effect_recipe_active, own.name)
        compose.onNodeWithTag("effect_recipe_${own.id}").assertIsSelected()

        // Changed: overwrite keeps ID and name
        compose.toggleEffect("expired_film")
        waitState(LR.string.effect_recipe_changed, own.name)
        compose.waitUntil(20_000) { c.selectedLook?.aging == "zimmer10" }
        openSave()
        compose.onNodeWithTag("effect_save_new").assertIsSelected()
        compose.onNodeWithTag("effect_save_name").assertTextContains("${own.name} (2)")
        compose.onNodeWithTag("effect_save_overwrite").performClick()
        confirmSave()
        assertEquals("zimmer10", created().single().aging)
        assertEquals(own.id to own.name, created().single().let { it.id to it.name })
        waitState(LR.string.effect_recipe_active, own.name)
        val on = c.effectiveSettings()!!

        // Off and on again: the same look
        tile("none")
        waitState(LR.string.effect_recipe_inactive)
        compose.waitUntil(20_000) { c.selectedLook?.aging == null }
        assertTrue(sameLookSettings(c.filmDefaults, c.effectiveSettings()))
        tile(own.id)
        waitState(LR.string.effect_recipe_active, own.name)
        compose.waitUntil(20_000) { c.selectedLook?.aging == "zimmer10" }
        assertTrue(sameLookSettings(on, c.effectiveSettings()))

        // A changed starter cannot be overwritten; with its borrowed value it becomes a second recipe
        tile("newsprint")
        compose.toggleEffect("vignette")
        openSave()
        assertTrue(!exists("effect_save_overwrite"))
        compose.onNodeWithTag("effect_save_name").performTextReplacement("Probe")
        confirmSave()
        val second = created().single { it.name == "Probe" }
        assertEquals(mapOf("core.contrast" to 1.4f, "halftone.amount" to 1f, "halftone.kind" to 1f, "vignette.ev" to 1f), second.values.live)
        keepLook()
        compose.onNodeWithTag("effect_chip").assertContentDescriptionEquals(context.getString(VR.string.viewfinder_effects_active, "Probe"))
    }

    /** Rename and delete in "Meine Presets" (my presets) change no look: the chip shows the new name, after deleting the one in the label. */
    @Test
    fun renamedAndDeletedWhileActive() {
        viewfinder()
        openCard()
        tile("newsprint")
        openSave()
        compose.onNodeWithTag("effect_save_name").performTextReplacement("Erster")
        confirmSave()
        keepLook()
        val own = created().single()
        val c = ViewfinderDiagnostics.active!!
        val on = c.effectiveSettings()!!
        runBlocking { c.takePhoto() }
        val dng = (c.capture.state.value as CaptureState.Saved).dng
        try {
            assertEquals("Erster", service.store.readRecipe(dng)!!.effects?.name)
            compose.activityRule.scenario.close()

            launch(Screen.PRESETS) {
                waitFor("presets_tab_effects")
                compose.onNodeWithTag("presets_tab_effects").performClick()
                waitFor("recipe_${own.id}")
                compose.onNodeWithTag("recipe_more_${own.id}").performClick()
                compose.onNodeWithTag("recipe_rename_${own.id}").performClick()
                compose.onNodeWithTag("presets_rename_name").performTextReplacement("Zweiter")
                compose.onNodeWithTag("presets_rename_confirm").performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(hasText("Zweiter")).fetchSemanticsNodes().isNotEmpty() }
                // Back in the viewfinder: the current name, same values
                compose.onNodeWithTag("back").performClick()
                waitFor("effect_chip")
                compose.onNodeWithTag("effect_chip").assertContentDescriptionEquals(context.getString(VR.string.viewfinder_effects_active, "Zweiter"))
            }
            assertEquals("the photo keeps its label", "Erster", service.store.readRecipe(dng)!!.effects?.name)

            launch(Screen.PRESETS) {
                waitFor("presets_tab_effects")
                compose.onNodeWithTag("presets_tab_effects").performClick()
                fun delete() {
                    waitFor("recipe_${own.id}")
                    compose.onNodeWithTag("recipe_more_${own.id}").performClick()
                    compose.onNodeWithTag("recipe_delete_${own.id}").performClick()
                    compose.waitUntil(5_000) { !exists("recipe_${own.id}") }
                }
                val stored = store.get(own.id)
                delete()
                assertNull(store.get(own.id))
                compose.onNodeWithTag("undo").performClick()
                waitFor("recipe_${own.id}")
                assertEquals(stored, store.get(own.id))
                delete()

                // The look still has its effects and the name of the label; nothing is "changed"
                compose.onNodeWithTag("back").performClick()
                waitFor("effect_chip")
                val v = viewfinder()
                compose.waitUntil(20_000) { v.effectiveSettings()?.let { sameLookSettings(on, it) } == true }
                compose.onNodeWithTag("effect_chip").assertContentDescriptionEquals(context.getString(VR.string.viewfinder_effects_active, "Erster"))
                assertTrue("no Pro values because of the borrowed contrast", !exists("more_adjustments"))
                compose.onNodeWithTag("effect_chip").performClick()
                waitFor("effect_recipe_state")
                waitState(LR.string.effect_recipe_active, "Erster")
                tile("none")
                waitState(LR.string.effect_recipe_inactive)
                assertTrue(sameLookSettings(v.filmDefaults, v.effectiveSettings()))
                compose.onNodeWithText(context.getString(VR.string.factory_undo)).performClick()
                waitState(LR.string.effect_recipe_active, "Erster")
                keepLook()
                compose.onNodeWithTag("effect_chip_off").performClick()
                compose.waitUntil(20_000) { !exists("effect_chip") }
                assertNull(v.effects)
            }

            // The photo in the darkroom: name of the label, and its effects can be saved as a new recipe
            launch(Screen.DARKROOM, { putExtra(MainActivity.EXTRA_DNG, dng.absolutePath) }) {
                compose.waitUntil(30_000) { exists("simple_card") }
                compose.openLookSections()
                waitState(LR.string.effect_recipe_active, "Erster")
                compose.onNodeWithTag("special_halftone_amount").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
                compose.waitForIdle()
                waitState(LR.string.effect_recipe_active, "Erster")
                openSave()
                compose.onNodeWithTag("effect_save_name").assertTextContains("Erster")
                confirmSave()
                val again = created().single()
                assertEquals(0.5f, again.values.live["halftone.amount"]!!, 1e-4f)
                assertEquals(listOf("core.contrast"), again.borrowed)
                waitState(LR.string.effect_recipe_active, "Erster")
                compose.onNodeWithTag("effect_recipe_${again.id}").assertIsSelected()
            }
        } finally {
            runBlocking { service.store.delete(dng) }
        }
    }

    /** Runs [act] while [file] answers the file picker and the share menu stays closed; gives what would have been shared. */
    private fun withFiles(file: Uri?, act: () -> Unit): Intent? {
        var shared: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? = when (intent.action) {
                Intent.ACTION_CHOOSER -> Instrumentation.ActivityResult(Activity.RESULT_OK, null).also {
                    shared = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                }
                Intent.ACTION_OPEN_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(file))
                else -> null
            }
        }
        val ins = InstrumentationRegistry.getInstrumentation()
        ins.addMonitor(monitor)
        try {
            act()
            compose.waitForIdle()
        } finally {
            ins.removeMonitor(monitor)
        }
        return shared
    }

    private fun import(file: Uri, message: String) {
        withFiles(file) {
            compose.onNodeWithTag("presets_import").performClick()
            compose.onNodeWithText(context.getString(VR.string.presets_import_file)).performClick()
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(VR.string.presets_close)).performClick()
        compose.waitForIdle()
    }

    /** Recipe as a file and as a QR code out of the app and back in; a look through the same import goes to the other tab. */
    @Test
    fun sharedAndImported() {
        compose.activityRule.scenario.close()
        val presets = service.library.userPresets
        val looksBefore = presets.all().map { it.id }.toSet()
        val starter = service.library.effectStack("rainy_slides")!!
        val own = starter.copy(id = EffectStacks.newId(), name = "Opas Dias", createdAt = System.currentTimeMillis())
        store.save(own)
        val broken = File(context.cacheDir, "share/broken.json").apply { parentFile!!.mkdirs(); writeText("{\"format\":\"nlg.effects-share/1\"}") }
        try {
            launch(Screen.PRESETS) {
                waitFor("presets_tab_effects")
                compose.onNodeWithTag("presets_tab_effects").performClick()
                waitFor("recipe_${own.id}")

                // File
                compose.onNodeWithTag("recipe_more_${own.id}").performClick()
                val send = withFiles(null) { compose.onNodeWithTag("recipe_file_${own.id}").performClick() }!!
                val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)!!
                assertEquals("Opas Dias.nlgeffects.json", uri.lastPathSegment)
                val text = context.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) }
                assertEquals("nlg.effects-share/1", JSONObject(text).getString("format"))

                // QR code: the bitmap on the screen, read by the same library as the scanner
                compose.onNodeWithTag("recipe_more_${own.id}").performClick()
                compose.onNodeWithTag("recipe_qr_${own.id}").performClick()
                waitFor("preset_qr")
                val bmp = compose.onNodeWithTag("preset_qr").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
                val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
                val qr = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bmp.width, bmp.height, px)))).text
                val read = Shared.read(PresetShare.unpackQr(qr), PresetShare.LibraryCatalog(service.library)) as Shared.Effects
                assertEquals(own.name to own.values, read.stack.name to read.stack.values)
                compose.onNodeWithText(context.getString(VR.string.presets_close)).performClick()

                // Import from the tab "Looks": the recipe appears in the tab "Effekte" under a new unique name
                compose.onNodeWithTag("presets_tab_looks").performClick()
                import(uri, context.getString(VR.string.presets_effects_imported, "Opas Dias (2)"))
                compose.onNodeWithTag("presets_tab_effects").assertIsSelected()
                val copy = created().single { it.id != own.id }
                assertEquals(own.values, copy.values)
                waitFor("recipe_${copy.id}")

                // A look through the same menu entry
                val look = UserPreset(id = "u-x", name = "Testlook", film = "warm400", output = service.library.films.first { it.id == "warm400" }.outputs.first(),
                    settings = mapOf("core.strength" to 1f))
                val lookFile = File(context.cacheDir, "share/look.json").apply { writeText(PresetShare.toJson(look).toString()) }
                val name = PresetNames.unique("Testlook", presets.all().map { it.name })
                import(Uri.fromFile(lookFile), context.getString(VR.string.presets_imported, name))
                compose.onNodeWithTag("presets_tab_looks").assertIsSelected()
                assertEquals(1, presets.all().count { it.id !in looksBefore })
                lookFile.delete()

                import(Uri.fromFile(broken), context.getString(VR.string.presets_import_failed))
                assertEquals(2, created().size)
            }
        } finally {
            broken.delete()
            File(context.cacheDir, "share/Opas Dias.nlgeffects.json").delete()
            presets.all().filter { it.id !in looksBefore }.forEach { presets.delete(it.id) }
        }
    }
}
