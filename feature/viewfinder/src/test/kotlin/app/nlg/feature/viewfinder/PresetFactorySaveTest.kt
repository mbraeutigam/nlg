package app.nlg.feature.viewfinder

import app.nlg.core.presets.LookFile
import app.nlg.core.presets.LookSpec
import app.nlg.core.presets.UserPreset
import app.nlg.core.presets.UserPresets
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Saving in the preset factory ([savedPreset]): unknowns of the edited preset are preserved (Spec §5.4). */
class PresetFactorySaveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val unknown = LookFile.Unknown(settings = mapOf("zukunft.regler" to 0.5), modules = listOf("zukunft_modul"),
        variants = mapOf("zukunft_modul" to "neu"), modulesAt = listOf(0))
    private val edited = UserPreset(id = "u-alt", name = "Alt", film = "warm400", output = "neutral",
        settings = mapOf("core.ev" to 0.3f), createdAt = 5L, order = 2, unknown = unknown)
    private val look = LookSpec("warm400", "neutral", cross = true)

    private fun save(old: UserPreset?, keep: UserPreset?) = savedPreset(old = old, keep = keep, newId = "u-neu",
        name = "Neu", look = look, settings = mapOf("core.ev" to 0.7f), order = { 9 }, basedOn = "warm400", now = 7L)

    @Test
    fun editingKeepsUnknown() {
        val p = save(old = edited, keep = edited)
        assertEquals(unknown, p.unknown)
        assertEquals("u-alt", p.id)
        assertEquals(5L, p.createdAt)
        assertEquals(2, p.order)
        // also after saving and reading the file
        val store = UserPresets(tmp.newFolder("presets"))
        store.save(p)
        assertEquals(p, store.get("u-alt"))
    }

    @Test
    fun newOrOverwrittenPresetHasNoUnknown() {
        // saved as a new preset
        val p = save(old = null, keep = null)
        assertEquals(LookFile.Unknown(), p.unknown)
        assertEquals("u-neu", p.id)
        assertEquals(9, p.order)
        assertEquals(7L, p.createdAt)
        // another preset of the same name overwritten: its look is replaced entirely
        val q = save(old = null, keep = edited)
        assertEquals(LookFile.Unknown(), q.unknown)
        assertEquals("u-alt", q.id)
    }

    @Test
    fun editingKeepsHigherFormat() {
        val newer = edited.copy(format = "nlg.userpreset/4")
        assertEquals("nlg.userpreset/4", save(old = newer, keep = newer).format)
        // overwritten or new: current format
        assertEquals(UserPreset.FORMAT, save(old = null, keep = newer).format)
        assertEquals(UserPreset.FORMAT, save(old = edited, keep = edited).format)
    }
}
