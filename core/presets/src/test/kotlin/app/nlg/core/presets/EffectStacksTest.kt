package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Store of the own effect recipes (docs/51 §2.2, package 4). */
class EffectStacksTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun recipe(id: String, at: Long, name: String = id, dust: Double = 0.4) = EffectStack.fromJson(JSONObject(
        """{"format":"nlg.effects/1","id":"$id","name":"$name","createdAt":$at,"settings":{"dust.amount":$dust,"core.contrast":1.2,
            "core.filters":["gelb"],"light_leak.size_mm":3,"new_effect.amount":0.5},"modules":["light_leak"],"variants":{"light_leak":"rueckwand"}}"""))

    @Test
    fun savesOverwritesAndDeletes() {
        val dir = File(tmp.root, "effects")
        val store = EffectStacks(dir)
        assertEquals(emptyList<EffectStack>(), store.all())
        val a = recipe("e-a", 1)
        val b = recipe("e-b", 2)
        store.save(a)
        store.save(b)
        assertEquals("newest first", listOf(b, a), store.all())
        assertEquals("read from the files", listOf(b, a), EffectStacks(dir).all())
        store.save(a.copy(name = "Neu"))
        assertEquals("a new name keeps the place", listOf("e-b", "Neu"), store.all().map { it.name })
        assertEquals(0.5, EffectStacks(dir).get("e-a")!!.values.unknown.settings["new_effect.amount"])
        store.delete("e-b")
        assertNull(store.get("e-b"))
        assertEquals(setOf("e-a.json"), dir.list()!!.toSet())
    }

    @Test
    fun brokenFilesDoNotHideTheOthers() {
        val store = EffectStacks(tmp.root)
        store.save(recipe("e-a", 1))
        val good = File(tmp.root, "e-a.json").readText()
        mapOf("e-empty" to "", "e-text" to "{", "e-film" to """{"format":"nlg.effects/1","id":"e-film","name":"X","settings":{"core.ev":1}}""",
            "e-other" to good,  // content of another recipe
            "newsprint" to good.replace("e-a", "newsprint"),  // takes the place of a starter
            "e-half.json" to good).forEach { (n, t) -> File(tmp.root, "$n.json").writeText(t) }
        File(tmp.root, "e-b.json.tmp").writeText(good)
        assertEquals(listOf("e-a"), EffectStacks(tmp.root).all().map { it.id })
    }

    @Test
    fun ownIdsNeverCollideWithAStarter() {
        assertTrue(EffectStack.STARTERS.none(EffectStacks::isOwn))
        repeat(20) { assertTrue(EffectStacks.isOwn(EffectStacks.newId())) }
        val store = EffectStacks(tmp.root)
        for (id in listOf("newsprint", "", "e-", "e-../x", "../e-x"))
            assertThrows(id, IllegalArgumentException::class.java) { store.save(recipe("e-a", 1).copy(id = id)) }
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test
    fun startersKeepTheirText() {
        val s = EffectStack.fromJson(JSONObject(File("src/main/assets/effects/newsprint.json").readText()))
        assertFalse(s.toJson().has("createdAt"))
        assertNotNull(s)
    }
}
