package app.nlg

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.design.NlgTheme
import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.engine.get
import app.nlg.core.lookui.EffectsControls
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.ModuleCards
import app.nlg.core.lookui.ModuleControls
import app.nlg.core.lookui.SelectableModuleGroups
import app.nlg.core.lookui.SettingsEdit
import app.nlg.core.lookui.gen.ModuleOwnCards
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.ModuleInfo
import app.nlg.core.presets.ParamArt
import app.nlg.core.presets.ParamInfo
import app.nlg.core.presets.ParamKind
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Standard card (plan 4b, task 4) without camera: toy modules made of hand-written controls and the real catalog.
 * The cards run solely in the Compose test rule, not in the app.
 */
@RunWith(AndroidJUnit4::class)
class ModuleCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun param(name: String, art: ParamArt, kind: ParamKind = ParamKind.NUMBER, default: Any? = 0.0,
                      range: ClosedFloatingPointRange<Double>? = 0.0..1.0, expert: Boolean = false, pack: String? = null,
                      choices: List<String> = emptyList()) =
        ParamInfo(name, name.substringBefore('.'), art, kind, default, range, unit = null, expert = expert,
            packKey = pack, kotlinName = null, choices = choices, group = null)

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private val modcard = SemanticsMatcher("Test tag starts with modcard_") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("modcard_") == true
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        NlgTheme(systemBars = false) { Surface { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
    }

    /** Set slider [tag] to [v] (like a drag: onValueChange, then onValueChangeFinished). */
    private fun slide(tag: String, v: Float) {
        compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(v) }
        compose.waitForIdle()
    }

    /**
     * End of the slider that is farther from the default (the value also changes for a default at
     * range.max). range is required for displayed numbers (gen_modules.py).
     */
    private fun far(p: ParamInfo): Float {
        val r = p.range!!
        val d = (p.default as Number).toDouble()
        return (if (kotlin.math.abs(r.endInclusive - d) >= kotlin.math.abs(r.start - d)) r.endInclusive else r.start).toFloat()
    }

    private fun look(): Look {
        val library = FilmLibrary(context)
        val f = library.carouselFilms.first()
        return Look(f.id, f.defaultOutput, SceneLight.AUTO, null, null, false)
    }

    /**
     * Toy module "aging" (names from the control table so that FilmSettings knows them) with two live controls, one of them
     * expert: the slider changes FilmSettings[name], the expert control appears only after the "Experte" (expert) switch.
     */
    @Test
    fun syntheticLiveModuleSlider() {
        val ps = listOf(param("aging.fade", ParamArt.LIVE), param("aging.yellowing", ParamArt.LIVE, expert = true))
        val m = ModuleInfo("aging", "aging", "standard", selectable = false, plugin = null, variants = emptyList(),
            params = ps.map { it.name })
        var s by mutableStateOf(FilmSettings())
        show { ModuleCards(listOf(m), s, FilmSettings(), SettingsEdit(tap = { f -> s = f(s) }), params = { n -> ps.firstOrNull { it.name == n } }) }
        assertTrue(exists("modcard_aging"))
        assertTrue(exists("modcard_aging_fade"))
        assertTrue("Expert control visible without switch", !exists("modcard_aging_yellowing"))
        slide("modcard_aging_fade", 1f)
        assertTrue("fade ${s["aging.fade"]}", s["aging.fade"]!! > 0.9f)
        compose.onNodeWithTag("modcard_aging_expert").performClick()
        compose.waitForIdle()
        assertTrue(exists("modcard_aging_yellowing"))
        slide("modcard_aging_yellowing", 1f)
        assertTrue("yellowing ${s["aging.yellowing"]}", s["aging.yellowing"]!! > 0.9f)
    }

    /**
     * Selectable toy module with number, choice and switch: switching on puts the module ID into Adjustments.modules, each
     * change writes Adjustments.moduleValues (key = packKey).
     */
    @Test
    fun syntheticSelectableModuleShowsAllKinds() {
        val ps = listOf(
            param("wahl.menge", ParamArt.BAKED, default = 0.25, pack = "wahl-plugin.menge"),
            param("wahl.art", ParamArt.BAKED, ParamKind.ENUM, default = "weich", range = null, pack = "wahl-plugin.art",
                choices = listOf("weich", "hart")),
            param("wahl.umkehren", ParamArt.BAKED, ParamKind.BOOL, default = false, range = null, pack = "wahl-plugin.umkehren"))
        val m = ModuleInfo("wahl", "exposure", "standard", selectable = true, plugin = "wahl-plugin", variants = emptyList(),
            params = ps.map { it.name })
        var look by mutableStateOf(look())
        show { SelectableModuleGroups(listOf(m), look, { look = it }, params = { n -> ps.firstOrNull { it.name == n } }) }
        compose.onNodeWithTag("modcard_wahl").performClick()  // expand group
        compose.waitForIdle()
        assertTrue("Control visible before switching on", !exists("modcard_wahl_menge"))
        compose.onNodeWithTag("modcard_wahl_on").performClick()
        compose.waitForIdle()
        assertEquals(listOf("wahl"), look.adjustments.modules)
        compose.onNodeWithTag("modcard_wahl_art_hart").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("hart", look.adjustments.moduleValues["wahl-plugin.art"])
        compose.onNodeWithTag("modcard_wahl_umkehren").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(true, look.adjustments.moduleValues["wahl-plugin.umkehren"])
        slide("modcard_wahl_menge", 1f)
        val menge = look.adjustments.moduleValues["wahl-plugin.menge"]
        assertTrue("menge $menge", menge is Double && menge > 0.9)
        // Switching off removes only the module, the values stay
        compose.onNodeWithTag("modcard_wahl_on").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), look.adjustments.modules)
        assertEquals("hart", look.adjustments.moduleValues["wahl-plugin.art"])
    }

    /** Test tags of all nodes with prefix modcard_ (cards and their controls). */
    private fun modcardTags(): List<String> =
        compose.onAllNodes(modcard).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }

    /** How many nodes carry exactly the tag of the card modcard_<id>. */
    private fun cardCount(id: String) = compose.onAllNodes(hasTestTag("modcard_$id")).fetchSemanticsNodes().size

    /**
     * "Bausteine" (blocks) and "Effekte" (effects) with the real catalog draw cards with tag modcard_ only for the modules with
     * ui: standard and the modules with an own card in ui/ (ModuleOwnCards.ids). Every node modcard_… belongs to
     * one of these cards (modcard_<id> or modcard_<id>_…); no other module gets a card. Without such
     * modules there is no node modcard_.
     */
    @Test
    fun onlyStandardAndOwnCardNodes() {
        val allowed = (ModuleCatalog.MODULES.filter { it.ui == "standard" }.map { it.id } + ModuleOwnCards.ids).toSet()
        val library = FilmLibrary(context)
        val look = look()
        show {
            ModuleControls(FilmSettings(), FilmSettings(), SettingsEdit(tap = {}))
            EffectsControls(library, look) {}
        }
        compose.waitForIdle()
        assertTrue(exists("module_halation"))  // the blocks are there
        val tags = modcardTags()
        val foreign = tags.filter { t -> allowed.none { t == "modcard_$it" || t.startsWith("modcard_${it}_") } }
        assertEquals("Nodes without standard or own card", emptyList<String>(), foreign)
        if (allowed.isEmpty()) assertEquals(emptyList<String>(), tags)
        // No card of another module of the catalog
        for (m in ModuleCatalog.MODULES.filter { it.id !in allowed }) assertEquals(m.id, 0, cardCount(m.id))
    }

    /**
     * Plan 5b, acceptance U2: for every module with an own card in ui/ (ModuleOwnCards.ids) exactly its tab draws
     * the card exactly once: "Bausteine" (ModuleControls) if it is not selectable, "Effekte" (EffectsControls)
     * if it is selectable. In the other tab it is absent. Skipped without such modules.
     */
    @Test
    fun ownCardsShowInTheirTab() {
        val ids = ModuleOwnCards.ids
        assumeTrue("no module with an own card in ui/", ids.isNotEmpty())
        val library = FilmLibrary(context)
        var effects by mutableStateOf(false)
        val look = look()
        show {
            if (effects) EffectsControls(library, look) {}
            else ModuleControls(FilmSettings(), FilmSettings(), SettingsEdit(tap = {}))
        }
        val selectable = ids.associateWith { id -> ModuleCatalog.MODULES.first { it.id == id }.selectable }
        for (tab in listOf(false, true)) {
            effects = tab
            compose.waitForIdle()
            assertEquals("Tab switched", !tab, exists("module_halation"))  // only "Bausteine" has the halation
            for (id in ids) {
                val expected = if (selectable.getValue(id) == tab) 1 else 0
                assertEquals("$id in tab ${if (tab) "Effekte" else "Bausteine"}", expected, cardCount(id))
            }
        }
    }

    /**
     * Acceptance for task 5: for every module of the catalog with ui: standard the card is there and a slider changes the
     * value. Today there is none, the test passes vacuously.
     */
    @Test
    fun catalogStandardModulesShowCards() {
        val standard = ModuleCatalog.MODULES.filter { it.ui == "standard" }
        if (standard.isEmpty()) return
        var s by mutableStateOf(FilmSettings())
        var look by mutableStateOf(look())
        show {
            ModuleCards(standard.filter { !it.selectable }, s, FilmSettings(), SettingsEdit(tap = { f -> s = f(s) }))
            SelectableModuleGroups(standard.filter { it.selectable }, look, { look = it })
        }
        for (m in standard) {
            assertTrue(m.id, exists("modcard_${m.id}"))
            val ps = m.params.mapNotNull { ModuleCatalog.param(it) }.filter { !it.expert && it.kind == ParamKind.NUMBER }
            if (!m.selectable) {
                val p = ps.firstOrNull { it.art == ParamArt.LIVE } ?: continue
                val before = s[p.name]
                slide("modcard_${m.id}_${p.name.removePrefix("${m.id}.")}", far(p))
                assertNotEquals(p.name, before, s[p.name])
            } else {
                compose.onNodeWithTag("modcard_${m.id}").performScrollTo().performClick()
                compose.waitForIdle()
                compose.onNodeWithTag("modcard_${m.id}_on").performScrollTo().performClick()
                compose.waitForIdle()
                assertTrue(m.id in look.adjustments.modules)
                val p = ps.firstOrNull { it.art == ParamArt.BAKED && it.packKey != null } ?: continue
                slide("modcard_${m.id}_${p.name.removePrefix("${m.id}.")}", far(p))
                assertTrue(p.name, p.packKey in look.adjustments.moduleValues)
            }
        }
    }
}
