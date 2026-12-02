package app.nlg

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.media.DevelopService
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Comparison on the device (docs/20), only on explicit call:
 * `am instrument -w -e class app.nlg.DevelopCompare -e dng NLG_….dng [-e grain 1.0,2.0] [-e warm 1] [-e bokeh klar,1.8,0.5,0.4] …`
 * Redevelops a copy of an existing photo according to its recipe, once per grain strength, and stores the JPEGs
 * under files/compare/ (to be fetched via `run-as … cat`). The copy is deleted afterwards, the original stays.
 */
@RunWith(AndroidJUnit4::class)
class DevelopCompare {
    @Test
    fun develop() {
        val args = InstrumentationRegistry.getArguments()
        val name = args.getString("dng")
        assumeTrue("only on call (-e dng …)", name != null)
        val grains = args.getString("grain")?.split(",")?.map { it.trim().toDouble() } ?: listOf(Double.NaN)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = DevelopService.get(context)
        // `-e warm 1`: as after the app start, precompile the shaders first, then develop (docs/41 §7)
        if (args.getString("warm") == "1") {
            service.warmUpLater()
            Thread.sleep(10_000)
        }
        val src = File(service.store.shotsDir, name!!)
        val recipe = service.store.readRecipe(src) ?: error("no recipe for $name")
        val out = File(context.filesDir, "compare").apply { mkdirs() }
        for (g in grains) {
            val copy = service.store.newShot()
            src.copyTo(copy, overwrite = true)
            val settings = if (g.isNaN()) recipe.settings else recipe.settings + ("grain.strength" to g.toFloat())
            // `-e bokeh klar,1.8,0.5,0.4`: bokeh with lens, aperture and focus point; the depth map is copied along
            val bokeh = args.getString("bokeh")?.split(",")?.let { p ->
                app.nlg.core.media.DepthMap.fileFor(src).copyTo(app.nlg.core.media.DepthMap.fileFor(copy), overwrite = true)
                app.nlg.core.media.RecipeBokeh(p[0], p.getOrNull(1)?.toDouble() ?: 2.0, p.getOrNull(2)?.toDouble() ?: 0.5,
                    p.getOrNull(3)?.toDouble() ?: 0.5)
            } ?: recipe.bokeh
            service.store.writeRecipe(copy, recipe.copy(settings = settings, developed = emptyMap(), bokeh = bokeh))
            try {
                val uri = runBlocking { service.develop(copy) }
                val label = if (g.isNaN()) "rezept" else "korn$g"
                val target = File(out, "${src.nameWithoutExtension}_$label.jpg")
                context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
                Log.i("nlg.compare", "$name, $label → ${target.absolutePath}")
            } finally {
                runBlocking { service.store.delete(copy) }
            }
        }
    }
}
