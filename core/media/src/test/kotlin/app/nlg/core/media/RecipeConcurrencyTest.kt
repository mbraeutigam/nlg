package app.nlg.core.media

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Concurrent recipe writers (audit 2026-11-26): development and development space write the same recipe.
 * No write may delete the recipe, and whoever sets only a part must not overwrite an intermediate change.
 */
class RecipeConcurrencyTest {
    private lateinit var dir: File
    private lateinit var store: PhotoStore
    private lateinit var dng: File

    @Before fun setUp() {
        dir = Files.createTempDirectory("recipes").toFile()
        RecipeCache.clear()
        // Recipes are read and written only next to the DNG; the context is not needed for that
        store = PhotoStore(android.content.ContextWrapper(null))
        dng = File(dir, "a.dng")
        store.writeRecipe(dng, Recipe(film = "warm400", output = "neutral"))
    }

    @After fun tearDown() { dir.deleteRecursively(); RecipeCache.clear() }

    private fun parallel(threads: Int, block: (Int) -> Unit): List<Throwable> {
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val start = CountDownLatch(1)
        (0 until threads).map { i -> thread { start.await(); runCatching { block(i) }.onFailure { errors += it } } }
            .also { start.countDown() }.forEach { it.join() }
        return errors
    }

    @Test
    fun parallelWritesNeverLoseTheFile() {
        val f = File(dir, "b.json")
        f.writeTextAtomic("{}")
        val errors = parallel(8) { i -> repeat(200) { f.writeTextAtomic("{\"t\":$i}") } }
        assertEquals(emptyList<Throwable>(), errors)
        assertTrue(f.exists())
        assertTrue(f.readText().startsWith("{\"t\":"))
        assertEquals(listOf("a.json", "b.json"), dir.list()!!.filter { it.endsWith(".json") || it.endsWith(".tmp") }.sorted())
    }

    /** Like development (sets only the development state) and development space (sets the look) at the same time. */
    @Test
    fun parallelUpdatesKeepEveryChange() {
        val errors = parallel(8) { i ->
            repeat(25) { n -> store.updateRecipe(dng) { cur -> cur!!.copy(developed = cur.developed + ("t$i-$n" to true)) } }
        }
        assertEquals(emptyList<Throwable>(), errors)
        assertEquals(8 * 25, store.readRecipe(dng)!!.developed.size)
    }
}
