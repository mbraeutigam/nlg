package app.nlg.core.lookui

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Special effects of the look card: checkbox on/off, carried values, change marker. */
class SpecialEffectsTest {
    private val film = Viewfinder.FilmSettings(filtrationCc = listOf(0f, 10f, 20f), printerPoints = listOf(25f, 25f, 25f))

    @Test
    fun everyEffectIsAModuleThatIsOffAtTheFilm() {
        assertTrue(SpecialEffects.ALL.isNotEmpty())
        for (e in SpecialEffects.ALL) {
            val m = ModuleCatalog.MODULES.single { it.id == e.id }
            for (k in e.on.keys) assertTrue("${e.id}: $k", k in m.params)
            assertFalse(e.id, e.isOn(film))
            for ((k, v) in e.on) {
                val r = ModuleCatalog.param(k)!!.range!!
                // not 0 (that is off); negative for two-sided controls such as distortion.amount (barrel)
                assertTrue("${e.id}: $k = $v in $r", v != 0f && v.toDouble() in r)
            }
        }
    }

    @Test
    fun checkboxSwitchesOnAndOff() {
        for (e in SpecialEffects.ALL) {
            val on = e.set(film, true)
            assertTrue(e.id, e.isOn(on))
            assertEquals(e.on.getValue(e.main), on[e.main])
            assertTrue(e.id, SpecialEffects.changed(on, film))
            // the value is a block control, so presets store it
            assertEquals(e.on.getValue(e.main), RecipeSettings.toNamed(on)[e.main])
            val off = e.set(on, false)
            assertFalse(e.id, e.isOn(off))
            assertFalse(e.id, SpecialEffects.changed(off, film))
        }
    }

    @Test
    fun copyFromTakesAllSpecialValues() {
        val card = SpecialEffects.ALL.fold(film) { acc, e -> e.set(acc, true) }
        val t = SpecialEffects.copyFrom(film, card)
        for (e in SpecialEffects.ALL) assertTrue(e.id, e.isOn(t))
        assertFalse(SpecialEffects.changed(SpecialEffects.copyFrom(card, film), film))
    }
}
