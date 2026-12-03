package app.nlg

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baking on the device (docs/12 §5): every film with every compatible output from the app packs. */
@RunWith(AndroidJUnit4::class)
class FilmPackTest {
    @Test
    fun everyFilmAndOutputBakes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = FilmLibrary(context)
        // One directory per film in the index within the pack (packs/films/<id>); the number follows the lab export
        val packDirs = context.assets.list("packs/films").orEmpty().toSet()
        assertTrue("Pack without films", packDirs.isNotEmpty())
        assertEquals("Films in the pack", packDirs, library.films.map { it.id }.toSet())
        val viewfinder = Viewfinder.create()
        try {
            var pairs = 0
            var slowest = 0L
            for (film in library.films) {
                for (output in film.outputs) {
                    val dir = library.prepare(film.id, output)
                    val t0 = System.nanoTime()
                    viewfinder.setFilmFromPack(dir.absolutePath, film.id, output, film.balanceCctK)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    slowest = maxOf(slowest, ms)
                    val s = viewfinder.filmSettings()
                    assertTrue("${film.id} × $output: values invalid ($s)", s.contrast.isFinite() && s.contrast > 0f)
                    pairs++
                }
            }
            // Every lens filter and every aging (docs/13)
            val warm = library.prepare("warm400", "neutral")
            for (f in library.filters) viewfinder.setFilmFromPack(warm.absolutePath, "warm400", "neutral", 5503.0, filters = listOf(f.id))
            for (a in library.agings) viewfinder.setFilmFromPack(warm.absolutePath, "warm400", "neutral", 5503.0, aging = a.id)
            assertTrue("Creative blocks missing", library.filters.size >= 9 && library.agings.size >= 4)
            // Creative blocks in the viewfinder (docs/13 §7): every block; toning and Sabattier on paper with black-and-white paper
            val baryt = library.prepare("bwneutral400", "baryta-glossy")
            for (m in library.modules) {
                val adjust = """{"modules": ["${m.id}"]}"""
                if (m.paperOnly) viewfinder.setFilmFromPack(baryt.absolutePath, "bwneutral400", "baryta-glossy", 5503.0, adjust = adjust)
                else viewfinder.setFilmFromPack(warm.absolutePath, "warm400", "neutral", 5503.0, adjust = adjust)
            }
            assertTrue("too few creative blocks: ${library.modules.size}", library.modules.size >= 20)
            assertEquals(5, library.modules.map { it.kind }.toSet().size)
            assertEquals(2, library.module("doppel")!!.exposures)
            assertEquals(3, library.module("dreifach")!!.exposures)
            // Cross processing: every color film with every crossed output
            var crossed = 0
            for (film in library.films) for (output in film.crossOutputs) {
                val dir = library.prepare(film.id, output)
                viewfinder.setFilmFromPack(dir.absolutePath, film.id, output, film.balanceCctK, cross = true)
                crossed++
            }
            Log.i("nlg.test", "Cross: $crossed pairs baked")
            assertTrue("too few crossed pairs: $crossed", crossed >= 20)
            // Scene light deviating from the tuning of the film
            val cinema = library.prepare("cinemanight400", "cinema")
            for (cct in doubleArrayOf(3200.0, 5503.0, 7500.0)) viewfinder.setFilmFromPack(cinema.absolutePath, "cinemanight400", "cinema", cct)
            Log.i("nlg.test", "Packs: $pairs pairs baked, slowest ${slowest} ms")
            assertTrue("too few pairs: $pairs", pairs >= 80)
        } finally {
            viewfinder.close()
        }
    }
}
