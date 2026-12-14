package app.nlg

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource

/**
 * Mode for a test (docs/34 §11): set before, afterwards the settings as before. The mode applies through
 * [UiMode.testOverride], so Pro works even while the switch is hidden in the build (UiMode.SWITCH_VISIBLE).
 * [noHorizon] turns the horizon off: its angle comes continuously from the sensor, so Compose would never settle.
 */
class UiModeRule(private val mode: UiMode, private val noHorizon: Boolean = false) : ExternalResource() {
    private val repo = SettingsRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)
    private var before: AppSettings? = null

    override fun before() {
        before = repo.stored()
        UiMode.testOverride.value = mode
        runBlocking { repo.update { it.copy(uiMode = mode, horizon = if (noHorizon) Horizon.OFF else it.horizon) } }
    }

    override fun after() {
        UiMode.testOverride.value = null
        before?.let { b -> runBlocking { repo.update { b } } }
    }
}

/** Starts the viewfinder on the default film without effects that another test left behind; restores the remembered look after the test. */
class PlainLookRule : ExternalResource() {
    private val prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("nlg_ui", Context.MODE_PRIVATE)
    private var before: String? = null

    override fun before() {
        before = prefs.getString("last_look", null)
        prefs.edit().remove("last_look").commit()
    }

    override fun after() {
        prefs.edit().putString("last_look", before).commit()
    }
}

/**
 * Stored settings, read while writing (atomic). [SettingsRepository.current] follows the storage with a slight
 * delay; right after a previous test resets it, it may still show the old value.
 */
fun SettingsRepository.stored(): AppSettings = runBlocking {
    var s: AppSettings? = null
    update { it.also { v -> s = v } }
    s!!
}
