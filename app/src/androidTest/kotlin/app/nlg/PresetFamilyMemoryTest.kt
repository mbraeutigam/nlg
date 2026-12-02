package app.nlg

import android.Manifest
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.design.SceneLight
import app.nlg.core.presets.Adjustments
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.FilmState
import app.nlg.feature.viewfinder.LookMemory
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Checks that a family keeps its chosen sensitivity when paging away and back and does not jump to the representative. */
@RunWith(AndroidJUnit4::class)
class PresetFamilyMemoryTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val settings = object : ExternalResource() {
        private val repo = SettingsRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)
        private var before: AppSettings? = null
        override fun before() {
            before = repo.current
            runBlocking { repo.update { it.copy(horizon = Horizon.OFF) } }
        }
        override fun after() {
            before?.let { b -> runBlocking { repo.update { b } } }
        }
    }

    @get:Rule(order = 2)
    val look = object : ExternalResource() {
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        private val prefs = context.getSharedPreferences("nlg_ui", Context.MODE_PRIVATE)
        private var before: Map<String, *> = emptyMap<String, Any>()
        override fun before() {
            before = prefs.all.toMap()
            prefs.edit().remove("family_$ENTRY").commit()
            LookMemory(context).save(FilmState.Snapshot(MEMBER, null, SceneLight.AUTO, null, null, false, Adjustments(), null, null))
            prefs.edit().commit()
        }
        override fun after() {
            val e = prefs.edit().clear()
            before.forEach { (k, v) ->
                when (v) {
                    is String -> e.putString(k, v)
                    is Float -> e.putFloat(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                }
            }
            e.commit()
        }
    }

    @get:Rule(order = 3)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun familyKeepsItsSpeedWhenSteppingAwayAndBack() {
        compose.waitUntil(30_000) { ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        assertEquals(MEMBER, c.selectedFilm)
        val res = compose.activity.resources
        fun perform(label: Int) {
            val text = res.getString(label)
            val action = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode()
                .config[SemanticsActions.CustomActions].first { it.label == text }
            compose.runOnUiThread { action.action() }
        }
        perform(app.nlg.feature.viewfinder.R.string.carousel_next)
        compose.waitUntil(20_000) { c.selectedFilm != MEMBER }
        compose.waitForIdle()
        perform(app.nlg.feature.viewfinder.R.string.carousel_previous)
        compose.waitUntil(20_000) { c.selectedFilm == MEMBER }
    }

    private companion object {
        const val ENTRY = "warm400"
        const val MEMBER = "warm100"
    }
}
