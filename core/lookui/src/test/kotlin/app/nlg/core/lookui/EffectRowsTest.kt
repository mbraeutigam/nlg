package app.nlg.core.lookui

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLayer
import app.nlg.core.presets.Layer
import app.nlg.core.presets.ParamArt
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** One row for every effect (docs/51 §4.2): complete, named in both languages, found by the search, and off again without a trace. */
class EffectRowsTest {
    private val film = Viewfinder.FilmSettings(halation = 0.5f, bloom = 0.2f)
    private val look = Look("warm400", "neutral", SceneLight.AUTO, null, null, false)
    private fun row(id: String) = SpecialEffects.ALL.single { it.id == id }

    /** Modules without own controls in the app (docs/51 §2.3, L); the app sets the filter and the ageing through the look. */
    private val labOnly = setOf("filter", "pinhole", "starburst", "defocus", "film_aging")

    @Test
    fun everyEffectOfTheLayerHasARow() {
        val modules = ModuleCatalog.MODULES.filter { EffectLayer.of(it.id) == Layer.EFFECTS }
        assertEquals(emptySet<String>(), modules.map { it.id }.toSet() - SpecialEffects.ALL.map { it.module }.toSet() - labOnly)
        assertTrue("not in the app", labOnly.none { id -> SpecialEffects.ALL.any { it.module == id } })
        for (m in labOnly) assertEquals(Layer.EFFECTS, EffectLayer.of(m))
        // Every live control belongs to a row; a module with several rows needs one for each control
        val live = modules.filter { it.id !in labOnly }.flatMap { m -> m.params.filter { ModuleCatalog.param(it)!!.art == ParamArt.LIVE } }
        assertEquals(emptySet<String>(), live.toSet() - SpecialEffects.NAMES.toSet())
        for (id in listOf("dust", "aging")) {
            val shown = SpecialEffects.ALL.filter { it.module == id }.flatMap { it.on.keys + it.extraNames }
            assertEquals(id, ModuleCatalog.MODULES.single { it.id == id }.params.toSet(), shown.toSet())
        }
        assertEquals(SpecialEffects.ALL.size, SpecialEffects.ALL.map { it.id }.distinct().size)
        assertTrue(SpecialEffects.ALL.all { EffectLayer.of(it.module) == Layer.EFFECTS || it.id in listOf(SpecialEffects.FILTER, SpecialEffects.EXPIRED) })
    }

    @Test
    fun variantsExist() {
        val pack = org.json.JSONObject(File("../presets/src/main/assets/packs/creative.json").readText())
        fun ids(list: String) = pack.getJSONArray(list).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
        for (e in SpecialEffects.ALL.filter { it.isChoice }) assertTrue(e.id, e.variant!! in when (e.id) {
            SpecialEffects.FILTER -> ids("filters")
            SpecialEffects.EXPIRED -> ids("aging")
            else -> ids("modules").also { assertTrue(it.contains(e.variant)) } intersect ModuleCatalog.MODULES.single { it.id == e.module }.variants.toSet()
        })
    }

    private fun strings(dir: String): Map<String, String> = listOf("strings.xml", "module_strings.xml").flatMap { f ->
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(File("src/main/res/$dir/$f").readText()).map { it.groupValues[1] to it.groupValues[2] }
    }.toMap()

    private val resNames = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun texts(e: SpecialEffect, s: Map<String, String>): List<String> =
        listOf(s.getValue(e.title?.let { resNames.getValue(it) } ?: "module_${e.id}_title"), s.getValue(resNames.getValue(e.hint)))

    @Test
    fun everyRowHasNameAndShortTextInBothLanguages() {
        for (dir in listOf("values", "values-de")) {
            val s = strings(dir)
            for (e in SpecialEffects.ALL) {
                val (title, hint) = texts(e, s)
                assertTrue("$dir ${e.id}", title.isNotBlank())
                assertTrue("$dir ${e.id}: $hint", hint.trim().split(' ').size in 1..3 && hint.length <= 32)
            }
            assertEquals("$dir: short texts differ", SpecialEffects.ALL.size, SpecialEffects.ALL.map { texts(it, s)[1] }.distinct().size)
        }
    }

    private val everything = EffectScope(mono = true, paper = true, series = true)

    @Test
    fun onlyActiveEffectsHaveARow() {
        assertEquals(emptyList<SpecialEffect>(), SpecialEffects.rows(look, film, emptySet(), everything))
        val s = row("dust").set(row("vignette").set(film, true), true)
        assertEquals(listOf("vignette", "front_filter", "dust"),
            SpecialEffects.rows(look.copy(filter = "gelb"), s, emptySet(), everything).map { it.id })
    }

    /** A strength dragged to 0 must not take the row away under the finger. */
    @Test
    fun aKeptRowStaysAtZeroUnlessItsEffectIsLocked() {
        for (id in listOf("vignette", "distortion", "dust")) {
            val zero = row(id).withStrength(row(id).set(film, true), 0f)
            assertEquals(id, listOf(id), SpecialEffects.rows(look, zero, setOf(id), everything).map { it.id })
        }
        val kept = setOf("metal_toning")
        assertEquals(1, SpecialEffects.rows(look, film, kept, everything).size)
        assertEquals(0, SpecialEffects.rows(look, film, kept, everything.copy(mono = false)).size)
        // an effect that is on always has its row, so it can be switched off
        assertEquals(1, SpecialEffects.rows(look, row("metal_toning").set(film, true), emptySet(), everything.copy(mono = false)).size)
    }

    @Test
    fun lockedEffectsSayWhy() {
        fun locked(scope: EffectScope) = SpecialEffects.ALL.mapNotNull { e -> e.locked(scope)?.let { e.id to it } }.toMap()
        assertEquals(emptyMap<String, Int>(), locked(everything))
        assertEquals(mapOf("metal_toning" to R.string.look_special_mono_only, "hand_color" to R.string.look_special_mono_only),
            locked(everything.copy(mono = false)))
        assertEquals(mapOf("toning" to R.string.look_special_paper_only, "sabattier_paper" to R.string.look_special_paper_only),
            locked(everything.copy(paper = false)))
        assertEquals(mapOf("trichrome" to R.string.look_special_capture_only), locked(everything.copy(series = false)))
    }

    /** Kinds 3 and 4 of the sequence also arrange a single frame (docs/51 §3.2). */
    @Test
    fun sequenceOnASingleFrameStartsWithAKindThatWorks() {
        val e = row("sequence")
        assertEquals(0f, e.toggle(look, film, everything).second["sequence.kind"] ?: 0f)
        val single = everything.copy(series = false)
        assertEquals(3..4, e.kinds(single))
        val on = e.toggle(look, film, single).second
        assertEquals(3f, on["sequence.kind"])
        assertEquals(4f, e.toggle(look, film.with("sequence.kind", 4f), single).second["sequence.kind"])
        assertFalse(e.isOn(e.toggle(look, on, single).second))
        assertNull(row("trichrome").kinds(single))
    }

    @Test
    fun everyControlOfARowHasALabel() {
        for (e in SpecialEffects.ALL.filter { !it.isChoice }) for (n in listOf(e.main) + e.extraNames) {
            assertTrue(n, SpecialEffects.label(n) != null)
            SpecialEffects.KINDS[n]?.let { assertEquals(n, SpecialEffects.steps(n) + 2, it.size) }
        }
    }

    private fun found(query: String, dir: String): List<String> =
        strings(dir).let { s -> SpecialEffects.ALL.filter { matchesSearch(query, texts(it, s)) }.map { it.id } }

    @Test
    fun searchFindsNameAndShortText() {
        assertTrue("cyanotype" in found("blau", "values-de"))
        assertTrue("cyanotype" in found("BLUE", "values"))
        assertEquals(listOf("vignette"), found("vign", "values-de"))
        assertEquals(listOf("gravure"), found("heliogravüre", "values-de"))
        assertEquals(listOf("gravure"), found("heliograv\u0075\u0308re", "values-de"))  // ü as two characters
        assertEquals(listOf("gravure"), found("gravure", "values-de"))
        assertEquals(listOf("gravure"), found("GRAVUERE", "values-de"))
        assertEquals(found("präsent", "values-de"), found("praesent", "values-de"))
        assertEquals(listOf("trichrome"), found("bewegungssaeume", "values-de"))
        assertEquals(listOf("vignette"), found(" ecken  dunkle ", "values-de"))  // every word, in any order
        assertEquals(emptyList<String>(), found("blau xyz", "values-de"))
        assertEquals(SpecialEffects.ALL.size, found("", "values-de").size)
        assertEquals(SpecialEffects.ALL.size, found("  ", "values").size)
    }

    @Test
    fun onAndOffReturnsToTheFilm() {
        for (e in SpecialEffects.ALL) {
            assertFalse(e.id, e.isOn(look, film))
            val (l, s) = e.set(look, film, true)
            assertTrue(e.id, e.isOn(l, s))
            assertEquals("${e.id} changes the look or the controls", e.isChoice, l != look)
            val (back, off) = e.set(l, s, false)
            assertEquals(e.id, look, back)
            assertTrue(e.id, sameLookSettings(film, off))
            assertFalse(e.id, e.isOn(back, off))
        }
    }

    @Test
    fun onlyOneBlockOfAKind() {
        // Toning replaces the dodging block (same kind); the dodging values stay, as in the Pro tab
        val start = look.copy(adjustments = Adjustments(modules = listOf("doppel", "pinsel"), moduleValues = mapOf("dodge-burn.edgeEv" to 0.5)))
        val toned = row("toning").choose(start, "selen")
        assertEquals(listOf("doppel", "selen"), toned.adjustments.modules)
        assertEquals(mapOf("dodge-burn.edgeEv" to 0.5), toned.adjustments.moduleValues)
        assertEquals("selen", row("toning").chosen(toned))
        val film2 = row("sabattier_film").choose(toned, "sabattier-film")
        assertEquals(listOf("doppel", "sabattier-film"), film2.adjustments.modules)
        assertNull(row("toning").chosen(film2))
        val veil = row("veil").set(row("glow").choose(film2, "aura135"), film, true).first
        assertEquals(listOf("doppel", "sabattier-film", "patina35"), veil.adjustments.modules)
        // Off removes only the own block
        assertEquals(veil, row("glow").choose(veil, null))
        assertEquals(listOf("doppel", "sabattier-film"), row("veil").choose(veil, null).adjustments.modules)
    }

    /** A recipe may carry own values of a block (toy camera); another variant or switching off drops them. */
    @Test
    fun blockValuesGoWithTheBlock() {
        val e = row("light_leak")
        val toy = look.copy(adjustments = Adjustments(modules = listOf("rueckwand"), moduleValues = mapOf("light-leak.strengthEv" to 3.5)))
        assertEquals(look, e.choose(toy, null))
        assertEquals(Adjustments(modules = listOf("balgen")), e.choose(toy, "balgen").adjustments)
    }

    @Test
    fun strengthMovesTheLinkedControl() {
        val e = row("misregister")
        val s = e.withStrength(e.set(film, true), 40f)
        assertEquals(40f, s["misregister.r_x_um"])
        assertEquals(40f, s["misregister.b_y_um"])
        // A direction set in another way counts as on and goes with the switch
        val up = film.with("misregister.r_y_um", 5f)
        assertTrue(e.isOn(up))
        assertTrue(sameLookSettings(film, e.set(up, false)))
    }

    /** The sliders show a useful part of the range; no value of a starter recipe lies outside. */
    @Test
    fun recipeValuesLieInTheRangeOfTheSliders() {
        for (id in app.nlg.core.presets.EffectStack.STARTERS) {
            val e = app.nlg.core.presets.EffectStack.fromJson(org.json.JSONObject(File("../presets/src/main/assets/effects/$id.json").readText()))
            for ((n, v) in e.values.live.filterKeys { EffectLayer.isEffect(it) })
                assertTrue("$id: $n = $v", v.toDouble() in SpecialEffects.range(n)!!)
        }
    }
}
