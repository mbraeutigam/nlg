package app.nlg

import android.Manifest
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.camera.HdrMethod
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.HdrMode
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** HDR in the header (docs/16 §4.1): tapping opens the choice, the choice counts as a setting and applies to the capture. */
@RunWith(AndroidJUnit4::class)
class HdrChipTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repo = SettingsRepository.get(context)

    @get:Rule(order = 1)
    val settings = object : ExternalResource() {
        private var before: AppSettings? = null
        override fun before() {
            before = repo.stored()
            runBlocking { repo.update { it.copy(horizon = Horizon.OFF, hdr = HdrMode.AUTO, uiMode = app.nlg.core.settings.UiMode.PRO) } }
        }
        override fun after() {
            before?.let { b -> runBlocking { repo.update { b } } }
        }
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun choose(label: Int) {
        compose.onNodeWithTag("hdr_chip").performClick()
        compose.onNodeWithText(context.getString(label)).performClick()
    }

    @Test
    fun tapChoosesTheHdrMode() = try {
        assumeTrue("Pro switch hidden (UiMode.SWITCH_VISIBLE)", app.nlg.core.settings.UiMode.SWITCH_VISIBLE)
        // Force daytime: at night "HDR aus" (HDR off) would record a series, the chip would show "Nacht ×N" (night ×N) (HdrPolicy.nightSeries)
        app.nlg.feature.viewfinder.ViewfinderController.nightOverride = 0.0
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 }
        val c = ViewfinderDiagnostics.active!!
        choose(app.nlg.core.settings.R.string.set_hdr_off)
        compose.waitUntil(5_000) { repo.current.hdr == HdrMode.OFF && c.hdrPlan.method == HdrMethod.SINGLE }
        compose.onNodeWithText(context.getString(app.nlg.feature.viewfinder.R.string.viewfinder_hdr_off)).assertExists()
        val modes = c.hdrModes()
        assertTrue("Auto and Off missing: $modes", HdrMode.AUTO in modes && HdrMode.OFF in modes)
        if (HdrMode.SERIES in modes) {
            choose(app.nlg.core.settings.R.string.set_hdr_series)
            compose.waitUntil(5_000) { c.hdrPlan.method == HdrMethod.SERIES }
        }
        choose(app.nlg.core.settings.R.string.set_hdr_auto)
        compose.waitUntil(5_000) { repo.current.hdr == HdrMode.AUTO }
        assertEquals(HdrMode.AUTO, repo.current.hdr)
    } finally {
        app.nlg.feature.viewfinder.ViewfinderController.nightOverride = null
    }
}
