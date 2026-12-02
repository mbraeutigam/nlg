package app.nlg.core.lookui

import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.engine.get
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.ModuleInfo
import app.nlg.core.presets.ParamArt
import app.nlg.core.presets.ParamInfo
import app.nlg.core.presets.ParamKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Logic of the standard card (Plan 4b, task 4) with a toy catalog of hand-written modules and controls. */
class ModuleCardModelTest {
    private fun param(name: String, art: ParamArt, kind: ParamKind = ParamKind.NUMBER, default: Any? = 0.5,
                      range: ClosedFloatingPointRange<Double>? = 0.0..1.0, expert: Boolean = false, pack: Boolean = true,
                      choices: List<String> = emptyList(), group: String? = null) =
        ParamInfo(name, name.substringBefore('.'), art, kind, default, range, unit = null, expert = expert,
            packKey = if (pack) "spiel-plugin." + name.substringAfter('.') else null, kotlinName = null,
            choices = choices, group = group)

    // Not selectable: two live controls (one expert), one baked value (not shown)
    private val liveParams = listOf(
        param("spiel.staerke", ParamArt.LIVE),
        param("spiel.radius", ParamArt.LIVE, default = 2.0, range = 0.0..10.0, expert = true),
        param("spiel.tabelle", ParamArt.BAKED))
    private val live = ModuleInfo("spiel", "exposure", "standard", selectable = false, plugin = "spiel-plugin",
        variants = emptyList(), params = liveParams.map { it.name })

    // Selectable: number, choice, switch, list (not shown), baked value without pack (not shown), object with two values
    private val bakeParams = listOf(
        param("wahl.menge", ParamArt.BAKED),
        param("wahl.art", ParamArt.BAKED, ParamKind.ENUM, default = "weich", range = null, choices = listOf("weich", "hart", "rau")),
        param("wahl.umkehren", ParamArt.BAKED, ParamKind.BOOL, default = false, range = null),
        param("wahl.striche", ParamArt.BAKED, ParamKind.LIST, default = emptyList<Any>(), range = null),
        param("wahl.intern", ParamArt.BAKED, pack = false),
        param("wahl.anteil_rot", ParamArt.BAKED, group = "anteil", expert = true),
        param("wahl.anteil_gruen", ParamArt.BAKED, group = "anteil", expert = true),
        param("wahl.zuletzt", ParamArt.BAKED))
    private val selectable = ModuleInfo("wahl", "exposure", "standard", selectable = true, plugin = "wahl-plugin",
        variants = emptyList(), params = bakeParams.map { it.name })

    private val catalog = (liveParams + bakeParams).associateBy { it.name }
    private val lookup: (String) -> ParamInfo? = { catalog[it] }

    private fun p(name: String) = catalog.getValue(name)

    @Test
    fun liveParamWritesFilmSettings() {
        // Control with a property (name from the control table): via FilmSettings.with
        val ev = param("core.ev", ParamArt.LIVE, default = 0.0, range = -3.0..3.0)
        val s = ModuleCardModel.withLive(ev, 1.25f)(FilmSettings())
        assertEquals(1.25f, s.ev)
        assertEquals(1.25f, ModuleCardModel.liveValue(ev, s))
        // Control without a property: in extra, default as long as not set
        val staerke = p("spiel.staerke")
        assertEquals(0.5f, ModuleCardModel.liveValue(staerke, FilmSettings()))
        val t = ModuleCardModel.withLive(staerke, 0.8f)(FilmSettings())
        assertEquals(mapOf("spiel.staerke" to 0.8f), t.extra)
        assertEquals(0.8f, ModuleCardModel.liveValue(staerke, t))
        assertNull(t["spiel.staerke"])  // unknown names do not go to the engine
    }

    @Test
    fun moduleValueWritesAdjustments() {
        var a = Adjustments()
        assertEquals(0.5, ModuleCardModel.moduleValue(p("wahl.menge"), a))
        assertEquals("weich", ModuleCardModel.moduleValue(p("wahl.art"), a))
        assertEquals(false, ModuleCardModel.moduleValue(p("wahl.umkehren"), a))
        a = ModuleCardModel.withModuleValue(p("wahl.menge"), 0.75f, a)
        a = ModuleCardModel.withModuleValue(p("wahl.art"), "hart", a)
        a = ModuleCardModel.withModuleValue(p("wahl.umkehren"), true, a)
        assertEquals(mapOf<String, Any>("spiel-plugin.menge" to 0.75, "spiel-plugin.art" to "hart",
            "spiel-plugin.umkehren" to true), a.moduleValues)
        assertTrue(a.moduleValues["spiel-plugin.menge"] is Double)
        assertEquals(0.75, ModuleCardModel.moduleValue(p("wahl.menge"), a))
        assertEquals("hart", ModuleCardModel.moduleValue(p("wahl.art"), a))
        assertEquals(true, ModuleCardModel.moduleValue(p("wahl.umkehren"), a))
    }

    @Test
    fun expertHiddenWithoutSwitch() {
        assertEquals(listOf("spiel.staerke"), ModuleCardModel.visibleParams(live, false, lookup).map { it.name })
        assertEquals(listOf("spiel.staerke", "spiel.radius"), ModuleCardModel.visibleParams(live, true, lookup).map { it.name })
        assertTrue(ModuleCardModel.hasExpert(live, lookup))
        assertTrue(!ModuleCardModel.hasExpert(live.copy(params = listOf("spiel.staerke")), lookup))
    }

    @Test
    fun enumIndexRoundTrips() {
        val art = p("wahl.art")
        art.choices.indices.forEach { i ->
            val a = ModuleCardModel.withModuleValue(art, ModuleCardModel.choiceAt(art, i), Adjustments())
            assertEquals(i, ModuleCardModel.choiceIndex(art, ModuleCardModel.moduleValue(art, a)))
        }
        // without an entry the default applies, an unknown text falls back to it
        assertEquals(0, ModuleCardModel.choiceIndex(art, ModuleCardModel.moduleValue(art, Adjustments())))
        assertEquals(0, ModuleCardModel.choiceIndex(art, "gibtsnicht"))
    }

    @Test
    fun listParamsHidden() {
        val shown = ModuleCardModel.visibleParams(selectable, true, lookup).map { it.name }
        assertTrue("wahl.striche" !in shown)
        assertTrue("wahl.intern" !in shown)  // without pack no place in moduleValues
        assertEquals(listOf("wahl.menge", "wahl.art", "wahl.umkehren", "wahl.anteil_rot", "wahl.anteil_gruen", "wahl.zuletzt"),
            shown)
    }

    @Test
    fun baseValuesOfNonSelectableHidden() {
        assertTrue("spiel.tabelle" !in ModuleCardModel.visibleParams(live, true, lookup).map { it.name })
        // The card does not show live controls of selectable modules (the generator does not allow them at all)
        val mixed = selectable.copy(params = selectable.params + "spiel.staerke")
        assertTrue("spiel.staerke" !in ModuleCardModel.visibleParams(mixed, true, lookup).map { it.name })
        // unknown names are dropped
        assertEquals(emptyList<ParamInfo>(), ModuleCardModel.visibleParams(live.copy(params = listOf("x.y")), true, lookup))
    }

    @Test
    fun objectParamsGrouped() {
        val sections = ModuleCardModel.sections(ModuleCardModel.visibleParams(selectable, true, lookup))
        assertEquals(listOf(null to listOf("wahl.menge", "wahl.art", "wahl.umkehren"),
            "anteil" to listOf("wahl.anteil_rot", "wahl.anteil_gruen"), null to listOf("wahl.zuletzt")),
            sections.map { (g, ps) -> g to ps.map { it.name } })
        // without expert the group drops out entirely
        assertEquals(listOf<String?>(null), ModuleCardModel.sections(ModuleCardModel.visibleParams(selectable, false, lookup))
            .map { it.first })
    }

    @Test
    fun rangeFromCatalog() {
        assertEquals(0f..10f, ModuleCardModel.range(p("spiel.radius")))
        // without range (the generator does not allow that for numbers shown): no silent substitute range
        assertThrows(IllegalStateException::class.java) {
            ModuleCardModel.range(param("x.y", ParamArt.LIVE, default = 3.0, range = null))
        }
    }

    @Test
    fun effectKeysAndReset() {
        // only selectable standard modules, all their pack keys; the non-selectable "spiel" belongs to "Bausteine" (blocks)
        val keys = standardEffectKeys(listOf(live, selectable, selectable.copy(id = "eigen", ui = "own")), lookup)
        assertEquals(bakeParams.mapNotNull { it.packKey }.toSet(), keys)
        val strokes = listOf(mapOf("x" to 0.5))
        val base = Adjustments(modules = listOf("wahl"), moduleValues = mapOf("spiel-plugin.menge" to 0.25))
        val cur = Adjustments(modules = listOf("wahl"), moduleValues = mapOf("spiel-plugin.menge" to 0.9,
            "spiel-plugin.art" to "hart", "dodge-burn.strokes" to strokes))
        assertTrue(effectsDiffer(cur, base, keys))
        assertTrue(effectsDiffer(base.copy(modules = emptyList()), base, keys))
        assertFalse(effectsDiffer(base.copy(moduleValues = base.moduleValues + ("dodge-burn.strokes" to strokes)), base, keys))
        val reset = cur.withEffectsOf(base, keys)
        assertEquals(mapOf("spiel-plugin.menge" to 0.25, "dodge-burn.strokes" to strokes), reset.moduleValues)
        assertFalse(effectsDiffer(reset, base, keys))
    }
}
