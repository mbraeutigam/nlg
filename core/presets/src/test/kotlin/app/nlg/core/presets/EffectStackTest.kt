package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Effect recipes (docs/51 §2.2, §5): starter set, reader and writer, label in own and shared presets. */
class EffectStackTest {
    private val dir = File("src/main/assets/effects")
    private fun starter(id: String) = EffectStack.fromJson(JSONObject(File(dir, "$id.json").readText()))

    @Test
    fun everyStarterIsValid() {
        assertEquals(EffectStack.STARTERS.toSet(), dir.listFiles()!!.map { it.nameWithoutExtension }.toSet())
        val creative = JSONObject(File("src/main/assets/packs/creative.json").readText())
        fun ids(key: String) = creative.getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
        for (id in EffectStack.STARTERS) {
            val e = starter(id)
            assertEquals(id, e.id)
            assertEquals(id, LookFile.Unknown(), e.values.unknown)
            // Nothing was clamped: the file holds the values that act
            val raw = JSONObject(File(dir, "$id.json").readText()).getJSONObject("settings")
            e.values.live.forEach { (k, v) -> assertEquals("$id: $k", raw.getDouble(k).toFloat(), v, 0f) }
            e.filter?.let { assertTrue("$id: $it", it in ids("filters")) }
            e.aging?.let { assertTrue("$id: $it", it in ids("aging")) }
            e.values.adjustments.modules.forEach { assertTrue("$id: $it", it in ids("modules")) }
            // Nothing that needs a black-and-white image, its paper or a slow shutter
            assertTrue(id, e.values.live.keys.none { it.startsWith("metal_toning") || it.startsWith("hand_color") })
            assertTrue(id, e.values.adjustments.modules.none { it.moduleId in setOf("toning", "sabattier_paper", "multi_exposure") })
        }
    }

    @Test
    fun recipeRoundTrip() {
        for (id in EffectStack.STARTERS) starter(id).let { assertEquals(it, EffectStack.fromJson(JSONObject(it.toJson().toString()))) }
        assertFalse(starter("newsprint").toJson().has("groups"))
        assertEquals(listOf("core.contrast"), starter("newsprint").borrowed)
    }

    @Test
    fun onlyEffectsAndBorrowedNamesAreAllowed() {
        fun read(settings: String, more: String = "") =
            EffectStack.fromJson(JSONObject("""{"format":"nlg.effects/1","id":"x","name":"X","settings":{$settings}$more}"""))
        read(""""dust.amount":0.2,"core.push":1,"split_tone.high":0.2""")
        for (bad in listOf(""""core.ev":1""", """"core.shadows":0.1""", """"core.filtration_cc_2":5""", """"core.strength":0.5""",
            """"preflash.amount":0.1""", """"core.cross_process":true""", """"core.filters":["gelb","rot"]""", """"dust.amount":"viel""""))
            assertThrows(bad, IllegalArgumentException::class.java) { read(bad) }
        for (bad in listOf(""","modules":["dodge"],"variants":{"dodge":"himmel-nachbelichten"}""",
            ""","modules":["multi_exposure"],"variants":{"multi_exposure":"doppel"}""", ""","groups":{"grain":"warm400"}"""))
            assertThrows(bad, IllegalArgumentException::class.java) { read("", bad) }
        assertThrows(IllegalArgumentException::class.java) {
            EffectStack.fromJson(starter("newsprint").toJson().put("format", "nlg.userpreset/3"))
        }
        // A name of a newer version is kept
        val newer = read(""""new_effect.amount":0.5""")
        assertEquals(0.5, newer.toJson().getJSONObject("settings").getDouble("new_effect.amount"), 0.0)
    }

    @Test
    fun labelTravelsWithPresetAndShare() {
        val label = starter("newsprint").label("Zeitungsdruck")
        val p = UserPreset(id = "u-x", name = "X", film = "warm400", output = "neutral").copy(effects = label)
        assertEquals(p, UserPreset.fromJson(JSONObject(p.toJson().toString())))
        val catalog = object : PresetShare.Catalog {
            override fun hasFilm(id: String) = true
            override fun outputsOf(film: String) = listOf("neutral")
            override fun hasFilter(id: String) = true
            override fun hasAging(id: String) = true
            override fun hasModule(id: String) = true
            override fun bakeParam(key: String) = null
            override fun isMixable(group: String) = false
        }
        assertEquals(label, PresetShare.fromQr(PresetShare.toQr(p), catalog).effects)
        assertFalse(p.copy(effects = null).toJson().has(EffectLabel.KEY))
    }

    @Test
    fun brokenLabelNeverBreaksALook() {
        fun label(text: String) = EffectLabel.of(JSONObject(text))
        for (t in listOf("{}", """{"effects":null}""", """{"effects":"x"}""", """{"effects":{"id":"a"}}""", """{"effects":{"id":7,"name":"A"}}"""))
            assertNull(t, label(t))
        assertEquals(EffectLabel("a", "A B", listOf("core.push")),
            label("""{"effects":{"id":"a","name":" A\n B ","borrowed":["core.push","core.ev",3,"core.push"]}}"""))
    }
}
