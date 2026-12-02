package app.nlg.core.media

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecipeCacheTest {
    private lateinit var dir: File
    private var parses = 0
    private val parse: (File) -> Recipe = { parses++; Recipe.fromJson(JSONObject(it.readText())) }

    @Before fun setUp() { dir = Files.createTempDirectory("recipes").toFile(); RecipeCache.clear() }
    @After fun tearDown() { dir.deleteRecursively(); RecipeCache.clear() }

    private fun write(f: File, r: Recipe) = RecipeCache.write(f) { it.writeText(r.toJson().toString(2)) }

    @Test
    fun unchangedFileIsParsedOnce() {
        val f = File(dir, "a.json")
        write(f, Recipe(film = "warm400", output = "neutral"))
        val first = RecipeCache.read(f, parse)
        assertSame(first, RecipeCache.read(f, parse))
        assertEquals(1, parses)
    }

    @Test
    fun writeInvalidates() {
        val f = File(dir, "a.json")
        write(f, Recipe(film = "warm400", output = "neutral"))
        RecipeCache.read(f, parse)
        write(f, Recipe(film = "warm400", output = "neutral", capturedAt = "2026-11-18T00:00:00Z"))
        assertEquals("2026-11-18T00:00:00Z", RecipeCache.read(f, parse)!!.capturedAt)
        assertEquals(2, parses)
    }

    @Test
    fun outsideChangeIsSeen() {
        val f = File(dir, "a.json")
        write(f, Recipe(film = "warm400", output = "neutral"))
        RecipeCache.read(f, parse)
        f.writeText(Recipe(film = "green400", output = "neutral").toJson().toString(2))  // ohne PhotoStore
        f.setLastModified(f.lastModified() + 2000)
        assertEquals("green400", RecipeCache.read(f, parse)!!.film)
    }

    @Test
    fun missingFileGivesNull() {
        val f = File(dir, "a.json")
        assertNull(RecipeCache.read(f, parse))
        write(f, Recipe(film = "warm400", output = "neutral"))
        RecipeCache.read(f, parse)
        f.delete()
        assertNull(RecipeCache.read(f, parse))
    }
}
