package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Lookup functions of the generated module catalog (gen/ModuleCatalog.kt) against its own tables and the pack. */
class ModuleCatalogTest {
    private val creative = JSONObject(File("src/main/assets/packs/creative.json").readText())

    private val MODULES_AT_PLAN_4B = listOf(
        "adjacency", "aging", "core", "crossover", "diffusion", "dodge", "dust", "fringe", "glow", "graduated", "grain",
        "halation", "highlights", "lateral_ca", "light_leak", "matte", "misregister", "multi_exposure", "paper_texture",
        "sabattier_film", "sabattier_paper", "scene_optics", "split_tone", "toning", "veil", "vignette",
    )

    @Test
    fun paramFindsByQualifiedName() {
        val p = ModuleCatalog.param("core.filtration_cc_0")!!
        assertEquals("core", p.module)
        assertEquals(ParamArt.LIVE, p.art)
        assertEquals(ParamKind.NUMBER, p.kind)
        assertEquals("filtrationCc[0]", p.kotlinName)
        assertEquals(-100.0..100.0, p.range)
        assertNull(ModuleCatalog.param("filtration_cc_0"))
        assertNull(ModuleCatalog.param("core.unbekannt"))
    }

    @Test
    fun byPackKeyFindsCoreAndModuleParams() {
        val r = ModuleCatalog.byPackKey("reciprocity.amount")!!
        assertEquals("core.reciprocity_amount", r.name)
        assertEquals(ParamArt.BAKED, r.art)
        assertEquals(1.0, r.default)
        assertEquals("grain.size_factor", ModuleCatalog.byPackKey("grain.sizeFactor")?.name)
        assertNull(ModuleCatalog.byPackKey("reciprocity.unbekannt"))
        assertNull(ModuleCatalog.byPackKey("core.ev"))
    }

    @Test
    fun moduleOfVariantFindsModule() {
        assertEquals("multi_exposure", ModuleCatalog.moduleOfVariant("doppel"))
        assertEquals("diffusion", ModuleCatalog.moduleOfVariant("flou1-4"))
        assertNull(ModuleCatalog.moduleOfVariant("unbekannt"))
        assertNull(ModuleCatalog.moduleOfVariant("diffusion"))
    }

    @Test
    fun lookupsCoverWholeTable() {
        // Every parameter name and every pack key resolves uniquely to its entry
        val names = ModuleCatalog.PARAMS.map { it.name }
        assertEquals(names.size, names.toSet().size)
        for (p in ModuleCatalog.PARAMS) {
            assertSame(p, ModuleCatalog.param(p.name))
            p.packKey?.let { assertSame(p, ModuleCatalog.byPackKey(it)) }
        }
        val keys = ModuleCatalog.PARAMS.mapNotNull { it.packKey }
        assertEquals(keys.size, keys.toSet().size)
        // The parameter lists of the modules match PARAMS, core comes first
        assertEquals("core", ModuleCatalog.MODULES.first().id)
        assertEquals(names, ModuleCatalog.MODULES.flatMap { it.params })
        for (m in ModuleCatalog.MODULES) assertTrue(m.id, m.params.all { ModuleCatalog.param(it)?.module == m.id })
    }

    @Test
    fun uiAndGroupFromCatalog() {
        // Start of Plan 4b: all modules of that time keep their own card, the core has none (fixed list like
        // MODULES_AT_PLAN_4B in lab/tests/test_gen_modules.py; later modules may have ui: standard)
        assertEquals(26, MODULES_AT_PLAN_4B.size)
        val byId = ModuleCatalog.MODULES.associateBy { it.id }
        for (id in MODULES_AT_PLAN_4B) assertEquals(id, if (id == "core") "none" else "own", byId.getValue(id).ui)
        // Object from pack.path (attenuation.green), no object without a dot in the path
        assertEquals("attenuation", ModuleCatalog.param("light_leak.attenuation_green")?.group)
        assertEquals("strength", ModuleCatalog.param("halation.strength_red")?.group)
        assertNull(ModuleCatalog.param("halation.strength")!!.group)
    }

    @Test
    fun allVariantsOfCreativePackHaveTheirModule() {
        val entries = creative.getJSONArray("modules")
        assertEquals(25, entries.length())
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            assertEquals(e.getString("id"), e.getString("module"), ModuleCatalog.moduleOfVariant(e.getString("id")))
        }
        assertEquals(25, ModuleCatalog.MODULES.sumOf { it.variants.size })
        // Variants only for selectable modules; a selectable module without a variant is allowed (selection with
        // default values)
        for (m in ModuleCatalog.MODULES) if (m.variants.isNotEmpty()) assertTrue(m.id, m.selectable)
    }
}
