package app.nlg

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.engine.NlgEngine
import app.nlg.core.settings.CrashReports
import app.nlg.core.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** M6: settings page, storage, crash reports (local, only on request). */
@RunWith(AndroidJUnit4::class)
class SettingsTest {

    @Test
    fun settingsPersistAndPagesOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SettingsRepository.get(context)
        val before = repo.stored()
        try {
            runBlocking { repo.update { it.copy(grid = app.nlg.core.settings.Grid.FIBONACCI, gridDiagonals = true,
                uiMode = app.nlg.core.settings.UiMode.PRO) } }
            val file = java.io.File(context.filesDir, "settings/app.json")
            assertTrue("Settings not saved", file.readText().contains("FIBONACCI"))
            for (screen in listOf(Screen.SETTINGS, Screen.PRIVACY, Screen.CRASHES)) {
                val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, screen.name)
                ActivityScenario.launch<MainActivity>(intent).use { sc ->
                    Thread.sleep(1_000)
                    assertEquals(Lifecycle.State.RESUMED, sc.state)
                }
            }
        } finally {
            runBlocking { repo.update { before } }
        }
    }

    @Test
    fun crashReportsOnlyWhenEnabled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SettingsRepository.get(context)
        val before = repo.stored()
        CrashReports.install(context) { NlgEngine.crashReports(it) }
        CrashReports.deleteAll(context)
        try {
            runBlocking { repo.update { it.copy(crashReports = false) } }
            Thread.sleep(500)
            assertFalse("native report despite \"off\"", NlgEngine.crashTestWrite())
            runBlocking { repo.update { it.copy(crashReports = true) } }
            var waited = 0
            while (waited < 3_000 && !NlgEngine.crashTestWrite()) {
                Thread.sleep(100)
                waited += 100
            }
            CrashReports.write(context, "test", IllegalStateException("Test crash"))
            val files = CrashReports.list(context)
            assertTrue("Reports missing: ${files.map { it.name }}", files.any { it.name.startsWith("native_") } &&
                files.any { it.name.startsWith("crash_") && it.readText().contains("Test crash") })
            CrashReports.deleteAll(context)
            assertTrue(CrashReports.list(context).isEmpty())
        } finally {
            runBlocking { repo.update { before } }
        }
    }
}
