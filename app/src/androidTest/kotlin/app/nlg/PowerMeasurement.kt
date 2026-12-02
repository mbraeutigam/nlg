package app.nlg

import android.Manifest
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.settings.AutoFocusMode
import app.nlg.core.settings.PreviewMode
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Power measurement of the viewfinder (docs/19 §2), only on explicit call:
 * `am instrument -w -e class app.nlg.PowerMeasurement -e phase <name> -e seconds 75 …`
 * Keeps the viewfinder open for [seconds], with exactly one component off. Measured from outside via
 * `dumpsys batterystats` (energy meter of the Pixel per component). Phases:
 * - `base`: as shipped, idle (15 fps after 10 s)
 * - `active`: like `base`, but interaction every second (30 fps)
 * - `noring`: without raw ring buffer
 * - `nopreview`: film preview off
 * - `nofaces`: autofocus center only (no face detection)
 */
@RunWith(AndroidJUnit4::class)
class PowerMeasurement {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun hold() {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("phase")
        assumeTrue("only on call (-e phase …)", phase != null)
        val seconds = args.getString("seconds")?.toIntOrNull() ?: 75
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SettingsRepository.get(context)
        val before = repo.current
        runBlocking {
            repo.update {
                when (phase) {
                    "nopreview" -> it.copy(preview = PreviewMode.OFF)
                    "nofaces" -> it.copy(autoFocus = AutoFocusMode.CENTER)
                    else -> it
                }
            }
        }
        ViewfinderController.burstOverride = if (phase == "noring") 0 else null
        try {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                val end = System.currentTimeMillis() + seconds * 1000L
                while (System.currentTimeMillis() < end) {
                    if (phase == "active") ViewfinderDiagnostics.active?.activity()
                    Thread.sleep(1_000)
                }
                android.util.Log.i("nlg.power", "$phase: ${ViewfinderDiagnostics.active?.stats()}")
            }
        } finally {
            ViewfinderController.burstOverride = null
            runBlocking { repo.update { before } }
        }
    }
}
