package app.nlg.core.media

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** An unreadable recipe must not block the deletion of the capture (audit 2026-11-26). */
class PhotoStoreDeleteTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = Files.createTempDirectory("delete").toFile(); RecipeCache.clear() }

    @After fun tearDown() { dir.deleteRecursively(); RecipeCache.clear() }

    @Test
    fun brokenRecipeIsDeletedWithTheDng() = runBlocking {
        val dng = File(dir, "a.dng").apply { writeText("x") }
        val json = File(dir, "a.json").apply { writeText("{kaputt") }
        // Without a readable recipe the context (MediaStore) is not needed
        PhotoStore(android.content.ContextWrapper(null)).delete(dng)
        assertFalse(dng.exists())
        assertFalse(json.exists())
    }

    /** Partial exposures (each a full DNG) of an unreadable recipe come from the raw JSON (audit 2026-12-01). */
    @Test
    fun exposuresOfAnUnparsableRecipeAreDeleted() = runBlocking {
        val dng = File(dir, "c.dng").apply { writeText("x") }
        val g1 = File(dir, "c_g1.exp").apply { writeText("x") }
        val m1 = File(dir, "c_m1.exp").apply { writeText("x") }
        val outside = File(dir.parentFile, "outside_${dir.name}.exp").apply { writeText("x") }
        // Valid JSON, but not a recipe (location without coordinates); exposures in both forms, plus a path out of the folder
        val json = File(dir, "c.json").apply {
            writeText("""{"location":{},"exposures":[{"file":"c_g1.exp"},"c_m1.exp",{"file":"../${outside.name}"}]}""")
        }
        assertEquals(null, runCatching { PhotoStore(android.content.ContextWrapper(null)).readRecipe(dng) }.getOrNull())
        PhotoStore(android.content.ContextWrapper(null)).delete(dng)
        assertFalse(g1.exists())
        assertFalse(m1.exists())
        assertFalse(json.exists())
        assertFalse(dng.exists())
        assertTrue(outside.exists())
        outside.delete()
        Unit
    }

    /**
     * Deletion while a development enters its state into the recipe: deleteShots no longer waits behind the
     * developments, so the recipe lock must prevent the recipe from reappearing without DNG (finding 6).
     */
    @Test
    fun deleteDuringRecipeUpdateLeavesNoRecipe() {
        val dng = File(dir, "b.dng").apply { writeText("x") }
        val json = File(dir, "b.json")
        val store = PhotoStore(android.content.ContextWrapper(null))
        store.writeRecipe(dng, Recipe(film = "warm400", output = "neutral"))
        var deleter: Thread? = null
        store.updateRecipe(dng) { cur ->
            // Deletion in the middle of entering; with the lock it waits until the entering is finished
            deleter = Thread { runBlocking { store.delete(dng) } }.apply { start() }
            Thread.sleep(300)
            cur!!.copy(developed = mapOf("status" to "ok"))
        }
        deleter!!.join(5_000)
        assertFalse(json.exists())
        assertFalse(dng.exists())
        // A development that finishes afterwards finds no recipe anymore and creates none
        val late = runCatching { store.updateRecipe(dng) { cur -> cur ?: throw IllegalStateException("recipe missing") } }
        assertTrue(late.isFailure)
        assertFalse(json.exists())
    }
}
