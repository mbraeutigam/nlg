package app.nlg

import android.Manifest
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.Viewfinder
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measurement (docs/32 phase 0, docs/33 §4.3), only on call (`-e probe cost`): time per viewfinder frame (CPU call until the
 * GPU is done) per film, full and with individually disabled steps. The difference is the computation time of the
 * step in the viewfinder. Interaction is reported every 0.5 s so that the viewfinder stays at 30 fps. Result in the log
 * (nlg.probe), the look is restored at the end.
 */
@RunWith(AndroidJUnit4::class)
class ViewfinderCostProbe {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun probe() {
        assumeTrue("only on call (-e probe cost)", InstrumentationRegistry.getArguments().getString("probe") == "cost")
        ActivityScenario.launch(MainActivity::class.java).use {
            var waited = 0
            while (waited < 20_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) { Thread.sleep(250); waited += 250 }
            val c = ViewfinderDiagnostics.active
            assertNotNull("Viewfinder not started", c)
            c!!
            val before = c.selectedFilm
            val beforeSettings = c.effectiveSettings()
            // p50/p95 come from the last 256 frames (≈ 8.5 s at 30 fps): wait 6 s plus the 3 s of the samples
            fun measure(): Pair<Double, Double> {
                Thread.sleep(6_000)
                val f0 = c.stats().frames
                val d0 = c.stats().dropped
                var sum = 0.0
                var n = 0
                repeat(15) {
                    c.activity()
                    Thread.sleep(200)
                    sum += c.stats().lastMs
                    n++
                }
                val frames = c.stats().frames - f0
                return sum / n to frames / 3.0
            }
            for (film in listOf("warm400", "cinemanight400", "bwneutral400")) {
                val d = runBlocking { c.selectFilm(film) } ?: continue
                val variants = listOf<Pair<String, (Viewfinder.FilmSettings) -> Viewfinder.FilmSettings>>(
                    "full" to { s -> s },
                    "without halation" to { s -> s.copy(halation = 0f) },
                    "without adjacency" to { s -> s.copy(adjacency = 0f) },
                    "without grain" to { s -> s.copy(grain = 0f) },
                    "all three off" to { s -> s.copy(halation = 0f, adjacency = 0f, grain = 0f) },
                )
                val base = measure()
                for ((name, change) in variants) {
                    c.setFilmSettings(change(d))
                    val (ms, fps) = if (name == "full") base else measure()
                    val st = c.stats()
                    Log.i(
                        "nlg.probe",
                        "Cost $film · $name: %.2f ms per frame, p50 %.2f, p95 %.2f, GPU meter %.2f, pre %.2f, film %.2f ms, %.1f fps"
                            .format(ms, st.p50Ms, st.p95Ms, st.gpuMeterMs, st.gpuPreMs, st.gpuFilmMs, fps),
                    )
                }
                c.setFilmSettings(d)
            }
            before?.let { runBlocking { c.selectFilm(it) } }
            beforeSettings?.let { c.setFilmSettings(it) }
        }
    }
}
