package app.nlg.core.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime

class RollStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = LocalDateTime.of(2026, 11, 7, 10, 15, 0)

    @Test fun loadExposeFullAndLab() {
        val store = RollStore(tmp.newFolder("rolls"))
        val r = store.load("orange400", "neutral", 3, 1.0, t0)
        assertEquals("ROLL_20261107_101500", r.id)
        assertEquals(r, store.loaded())
        store.exposeWith(r.id, "a.dng") {}; store.exposeWith(r.id, "b.dng") {}
        val full = store.exposeWith(r.id, "c.dng") {}!!
        assertTrue(full.full)
        assertEquals(listOf("a.dng", "b.dng", "c.dng"), full.shots)
        assertNull(store.exposeWith(r.id, "d.dng") {})
        val lab = store.toLab(r.id, t0.plusHours(1))
        assertEquals(Roll.State.IN_LAB, lab.state)
        assertNull(store.loaded())
        val dev = store.developed(r.id, "content://sheet", t0.plusHours(2))
        assertEquals(Roll.State.DEVELOPED, dev.state)
        assertEquals("content://sheet", store.get(r.id)?.contactSheet)
    }

    @Test fun exposeWithWritesRecipeBeforeSavingAndFallsBackWhenClosed() {
        val store = RollStore(tmp.newFolder("rolls"))
        val r = store.load("orange400", "neutral", 2, 0.0, t0)
        // Frame number from the roll including the new image
        var frame = 0
        val one = store.exposeWith(r.id, "a.dng") { frame = it.exposed }
        assertEquals(1, frame); assertEquals(listOf("a.dng"), one?.shots)
        // If the recipe fails, the roll stays unchanged
        assertTrue(runCatching { store.exposeWith(r.id, "b.dng") { error("disk full") } }.isFailure)
        assertEquals(listOf("a.dng"), store.get(r.id)?.shots)
        store.exposeWith(r.id, "b.dng") {}
        // Full, rewound or discarded: null, without writing the recipe (normal photo)
        var called = false
        assertNull(store.exposeWith(r.id, "c.dng") { called = true })
        store.toLab(r.id, t0)
        assertNull(store.exposeWith(r.id, "c.dng") { called = true })
        store.delete(r.id)
        assertNull(store.exposeWith(r.id, "c.dng") { called = true })
        assertFalse(called)
    }

    @Test fun openOnlyWhenLoadedAndNotFull() {
        val r = Roll("ROLL_1", "orange400", "neutral", 2)
        assertTrue(r.open)
        assertFalse(r.copy(shots = listOf("a.dng", "b.dng")).open)
        assertFalse(r.copy(state = Roll.State.IN_LAB).open)
        assertFalse(r.copy(state = Roll.State.DEVELOPED).open)
    }

    @Test fun exposeOnRewoundRollFails() {
        val store = RollStore(tmp.newFolder("rolls"))
        val r = store.load("orange400", "neutral", 36, 0.0, t0)
        store.toLab(r.id, t0)
        assertNull(store.exposeWith(r.id, "a.dng") {})
    }

    @Test fun onlyOneLoadedRoll() {
        val store = RollStore(tmp.newFolder("rolls"))
        store.load("orange400", "neutral", 24, 0.0, t0)
        assertTrue(runCatching { store.load("bwwarm400", "baryta-matte", 36, 0.0, t0.plusMinutes(1)) }.isFailure)
    }

    @Test fun jsonRoundTripAndRecipeFields() {
        val r = Roll("ROLL_1", "orange400", "neutral", 36, -1.0, "x", Roll.State.IN_LAB, listOf("a.dng"), "y", null, null)
        assertEquals(r, Roll.fromJson(JSONObject(r.toJson().toString())))
        val recipe = Recipe(film = "orange400", output = "neutral", roll = "ROLL_1", frame = 7,
            long = RecipeLong(4.0, 120, "TRAILS"))
        val back = Recipe.fromJson(JSONObject(recipe.toJson().toString()))
        assertEquals("ROLL_1", back.roll); assertEquals(7, back.frame); assertEquals(RecipeLong(4.0, 120, "TRAILS"), back.long)
        val plain = Recipe.fromJson(JSONObject(Recipe(film = "a", output = "b").toJson().toString()))
        assertNull(plain.roll); assertNull(plain.frame); assertNull(plain.long)
    }
}
