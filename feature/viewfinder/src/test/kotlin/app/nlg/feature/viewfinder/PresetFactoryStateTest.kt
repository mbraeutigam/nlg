package app.nlg.feature.viewfinder

import app.nlg.core.design.SceneLight
import app.nlg.core.lookui.LookSection
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.UserPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Open factory across a configuration change ([FactoryState.encode] / [FactoryState.decode]). */
class PresetFactoryStateTest {
    private val edited = UserPreset(id = "u-alt", name = "Alt", film = "warm400", output = "neutral")
    private val base = FilmState.Snapshot("warm400", "neutral", SceneLight.AUTO, null, null, false, Adjustments(), "u-alt", null)
    private val current = base.copy(light = SceneLight.DAYLIGHT, cross = true)

    private fun open(): FactoryState = FactoryState(FactoryMode.EDIT, edited).apply {
        base = this@PresetFactoryStateTest.base
        section = LookSection.TUNE
        saving = true
    }

    @Test
    fun roundTrip() {
        val back = FactoryState.decode(open().encode(current)) { id -> edited.takeIf { it.id == id } }!!
        assertEquals(FactoryMode.EDIT, back.mode)
        assertEquals(edited, back.editing)
        assertEquals(LookSection.TUNE, back.section)
        assertTrue(back.saving)
        assertEquals(false, back.asking)
        assertEquals(base, back.base)
        assertEquals(current, back.pending)
    }

    @Test
    fun deletedPresetBecomesNew() {
        val back = FactoryState.decode(open().encode(current)) { null }!!
        assertEquals(FactoryMode.NEW, back.mode)
        assertNull(back.editing)
    }

    @Test
    fun brokenEntryIsNull() {
        assertNull(FactoryState.decode("kein json") { null })
    }
}
