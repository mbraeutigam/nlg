package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Presets Factory (docs/15 §8): history, name suggestion, preset format with order and origin. */
class PresetFactoryLogicTest {
    @Test
    fun undoStepsBackAndDragCountsOnce() {
        val h = LookHistory<Int>(limit = 3)
        h.push(1)
        h.begin(2)  // control drag: only the state before it counts
        h.push(3)
        h.push(4)
        h.end()
        assertEquals(2, h.size)
        assertEquals(2, h.undo())
        assertEquals(1, h.undo())
        assertNull(h.undo())
        assertFalse(h.canUndo)
        repeat(5) { h.push(it) }  // limit: the oldest drop out
        assertEquals(3, h.size)
        assertEquals(4, h.undo())
    }

    @Test
    fun namesAreSuggestedAndUnique() {
        assertEquals("Warm 400 · Push 1", PresetNames.suggest("Warm 400", "Push 1", emptyList()))
        assertEquals("Warm 400", PresetNames.suggest("Warm 400", null, emptyList()))
        assertEquals("Warm 400 · Push 1 (2)", PresetNames.suggest("Warm 400", "Push 1", listOf("warm 400 · push 1")))
        assertEquals("Mein Look (3)", PresetNames.unique("Mein Look", listOf("Mein Look", "Mein Look (2)")))
    }

    @Test
    fun presetKeepsOrderAndOriginAndOldOnesStillLoad() {
        val p = UserPreset(id = "u-1", name = "Warm", film = "warm400", output = "neutral", order = -2, basedOn = "warm400")
        assertEquals(p, UserPreset.fromJson(JSONObject(p.toJson().toString())))
        val old = JSONObject(p.toJson().toString()).apply { remove("order"); remove("basedOn") }
        val back = UserPreset.fromJson(old)
        assertEquals(0, back.order)
        assertNull(back.basedOn)
    }

    @Test
    fun oldFilmIdInOriginIsMappedToTodaysId() {
        val p = UserPreset(id = "u-1", name = "Warm", film = "warm400", output = "neutral")
        fun origin(v: String) = UserPreset.fromJson(JSONObject(p.toJson().toString()).put("basedOn", v)).basedOn
        assertEquals("warm400", origin("sienna400"))
        assertEquals("cinemanight400", origin("kinema500t"))
        // Own presets and current identifiers stay, an empty value counts as no origin
        assertEquals("u-abc", origin("u-abc"))
        assertEquals("green200", origin("green200"))
        assertNull(origin(""))
    }

    @Test
    fun listIsSortedByOrderThenCreation() {
        val dir = Files.createTempDirectory("presets").toFile()
        try {
            val store = UserPresets(dir)
            store.save(UserPreset("u-a", "A", "warm400", "neutral", createdAt = 1, order = 0))
            store.save(UserPreset("u-b", "B", "warm400", "neutral", createdAt = 2, order = 0))
            store.save(UserPreset("u-c", "C", "warm400", "neutral", createdAt = 3, order = store.frontOrder()))
            assertEquals(listOf("C", "A", "B"), store.all().map { it.name })
            assertEquals(1, store.backOrder())
            File(dir, "u-c.jpg").writeText("x")
            assertTrue(store.thumbnail("u-c").exists())
            store.delete("u-c")
            assertFalse(store.thumbnail("u-c").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clashFindsOwnPresetWithSameNameOnly() {  // docs/15 §4: same name → confirmation, then overwrite
        val a = UserPreset("u-a", "Mein Warm", "warm400", "neutral")
        val b = UserPreset("u-b", "Kalt", "green400", "neutral")
        assertEquals(a, PresetNames.clash("  mein warm ", listOf(a, b)))
        assertNull(PresetNames.clash("Mein Warm", listOf(a, b), except = "u-a"))  // the preset itself
        assertNull(PresetNames.clash("Warm 400", listOf(a, b)))  // factory names do not count: copy
    }
}
