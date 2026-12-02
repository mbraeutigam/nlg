package app.nlg

import android.Manifest
import android.content.Intent
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.settings.FileFormat
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A photo with JPEG XL as output (docs/09 §3) gets finished. With libjxl in the debug build without optimization, encoding took
 * minutes; if it hangs, the threads of the app are in the log.
 */
@RunWith(AndroidJUnit4::class)
class JxlCaptureTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun jxlPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SettingsRepository.get(context)
        val before = repo.settings.value.fileFormat
        runBlocking { repo.update { it.copy(fileFormat = FileFormat.JXL) } }
        try {
            val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, Screen.VIEWFINDER.name)
            ActivityScenario.launch<MainActivity>(intent).use {
                var waited = 0
                while (waited < 15_000 && (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) < 10) { Thread.sleep(250); waited += 250 }
                val c = ViewfinderDiagnostics.active!!
                val t0 = System.currentTimeMillis()
                val uri = runBlocking { kotlinx.coroutines.withTimeoutOrNull(60_000) { c.takePhoto() } }
                Log.i("nlg.test", "JXL: $uri after ${System.currentTimeMillis() - t0} ms, state ${c.capture.state.value}")
                if (uri == null) Thread.getAllStackTraces().forEach { (t, st) ->
                    if (st.any { it.className.startsWith("app.nlg") })
                        Log.i("nlg.test", "Thread ${t.name} ${t.state}:\n" + st.take(25).joinToString("\n") { "  at $it" })
                }
                assertNotNull("JXL photo not finished", uri)
            }
        } finally {
            runBlocking { repo.update { it.copy(fileFormat = before) } }
        }
    }
}
