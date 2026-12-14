package app.nlg.core.lookui

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Special effects of the look card: checkbox on/off, carried values, change marker. */
class SpecialEffectsTest {
    private val live = SpecialEffects.ALL.filter { !it.isChoice }
    private val film = Viewfinder.FilmSettings(filtrationCc = listOf(0f, 10f, 20f), printerPoints = listOf(25f, 25f, 25f))

    @Test
    fun everyEffectIsAModuleThatIsOffAtTheFilm() {
        assertTrue(SpecialEffects.ALL.isNotEmpty())
        for (e in live) {
            val m = ModuleCatalog.MODULES.single { it.id == e.module }
            for (k in e.on.keys) assertTrue("${e.id}: $k", k in m.params)
            assertFalse(e.id, e.isOn(film))
            for ((k, v) in e.on) {
                if (k == "misregister.r_y_um" || k == "misregister.b_x_um") continue  // only switch off, as in the Pro tab
                val r = ModuleCatalog.param(k)!!.range!!
                // the strength is not 0 (that is off); negative for two-sided controls such as distortion.amount (barrel).
                // Only a further control with its own slider may start at 0 (distortion.shift_v)
                assertTrue("${e.id}: $k = $v in $r", (v != 0f || (k != e.main && k in e.extraNames)) && v.toDouble() in r)
            }
        }
    }

    @Test
    fun checkboxSwitchesOnAndOff() {
        for (e in live) {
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
    fun shiftAloneKeepsTheDistortionRowOn() {
        val e = SpecialEffects.ALL.single { it.id == "distortion" }
        val shift = e.set(film, true).with("distortion.shift_v", 0.5f).with("distortion.amount", 0f)
        assertTrue(e.isOn(shift))
        assertEquals(0f, e.set(shift, false)["distortion.shift_v"])
    }

    @Test
    fun copyFromTakesAllSpecialValues() {
        val card = live.fold(film) { acc, e -> e.set(acc, true) }
        val t = SpecialEffects.copyFrom(film, card)
        for (e in live) assertTrue(e.id, e.isOn(t))
        assertFalse(SpecialEffects.changed(SpecialEffects.copyFrom(card, film), film))
    }

    @Test
    fun rowsFollowTheGroups() {
        val groups = SpecialEffects.ALL.map { it.group }
        // each group once, in the order of the enum, none empty
        assertEquals(EffectGroup.entries.toList(), groups.distinct())
        assertEquals(groups.sortedBy { it.ordinal }, groups)
    }

    @Test
    fun trichromeIsASeriesRowWithTheInterval() {
        val e = SpecialEffects.ALL.single { it.id == "trichrome" }
        assertEquals(EffectGroup.SERIES, e.group)
        assertEquals(listOf("trichrome.interval_s"), e.extraNames)
        assertEquals("%.2f s", SpecialEffects.format("trichrome.interval_s"))
    }

    @Test
    fun sequenceIsASeriesRowWithTheIntervalAsItsSlider() {
        val e = SpecialEffects.ALL.single { it.id == "sequence" }
        assertEquals(EffectGroup.SERIES, e.group)
        assertEquals("sequence.interval_s", e.main)
        assertEquals(listOf("sequence.kind", "sequence.slit", "sequence.reverse"), e.extraNames)
        assertEquals(3, SpecialEffects.steps("sequence.kind"))  // 0 … 4
        assertEquals("%.2f s", SpecialEffects.format("sequence.interval_s"))
    }

    /** Wet plate and photo booth expose longer in low light when the card turns them on (the booth without a slider). */
    @Test
    fun platesStartWithTheLongerExposure() {
        for (id in listOf("collodion", "sequence")) {
            val e = SpecialEffects.ALL.single { it.id == id }
            assertEquals(1f, e.on["$id.auto_exposure"])
            assertTrue("$id.auto_exposure" in e.names)
        }
        assertTrue("collodion.auto_exposure" in SpecialEffects.ALL.single { it.id == "collodion" }.extraNames)
    }

    @Test
    fun lanternSlideIsAPresentationRow() {
        val e = SpecialEffects.ALL.single { it.id == "lantern_slide" }
        assertEquals(EffectGroup.PRESENTATION, e.group)
        assertEquals(listOf("lantern_slide.mask_mm", "lantern_slide.corner", "lantern_slide.tape_mm"), e.extraNames)
        assertEquals("%.2f mm", SpecialEffects.format("lantern_slide.mask_mm"))
        assertFalse(e.monoOnly)  // also for colour slides; hand_color adds the tint
    }

    @Test
    fun extraControlsAreControlsOfTheModule() {
        for (e in SpecialEffects.ALL) {
            assertTrue(e.id, e.extras.size <= 3)
            for (n in e.extraNames) {
                val p = ModuleCatalog.param(n)
                assertTrue(n, p != null && n in e.names && n != e.main && p.range != null)
            }
        }
        val zoom = SpecialEffects.ALL.single { it.id == "zoom_burst" }
        assertEquals(listOf("zoom_burst.protect", "zoom_burst.dolly"), zoom.extraNames)
        assertEquals(listOf("metal_toning", "hand_color"), SpecialEffects.ALL.filter { it.monoOnly }.map { it.id })
    }

    @Test
    fun wholeNumberControlsAndValueTexts() {
        assertEquals(6, SpecialEffects.steps("alt_print.kind"))  // 0 … 7
        assertEquals(1, SpecialEffects.steps("gum_print.coats"))  // 1 … 3
        assertEquals(0, SpecialEffects.steps("screen_print.inks"))  // 2 … 3: no tick between, but it snaps
        assertTrue(SpecialEffects.isWhole("screen_print.inks"))
        assertEquals(1, SpecialEffects.steps("posterize.tones"))  // 2 … 4 tones
        assertFalse(SpecialEffects.isWhole("zoom_burst.protect"))
        assertEquals("%.2f", SpecialEffects.format("zoom_burst.protect"))
        assertEquals("%.0f°", SpecialEffects.format("prism.angle"))
        assertEquals("%.0f µm", SpecialEffects.format("reticulation.cell_um"))
        assertEquals("%.1f EV", SpecialEffects.format("redscale.ev"))
    }

    @Test
    fun kindNamesComeFromTheHelpTextsInBothLanguages() {
        assertEquals(listOf("Platin", "Palladium"), SpecialEffects.kindNames("0 Platin (kühl, neutral), 1 Palladium (warm); Rest."))
        assertTrue(SpecialEffects.kindNames("Zahl der Schichten (1 bis 3).").isEmpty())
        // paper_texture has a hand-written card in LookModules.kt with chips for the kinds
        val kinds = SpecialEffects.ALL.flatMap { it.extraNames }.filter { SpecialEffects.isKind(it) } + "paper_texture.kind"
        assertTrue(kinds.isNotEmpty())
        for (dir in listOf("values", "values-de")) {
            val xml = File("src/main/res/$dir/module_strings.xml").readText()
            for (n in kinds) {
                val key = "module_${n.replace('.', '_')}_help"
                val help = Regex("<string name=\"$key\">([^<]*)</string>").find(xml)!!.groupValues[1]
                val r = ModuleCatalog.param(n)!!.range!!
                val count = (r.endInclusive - r.start).toInt() + 1
                assertEquals("$dir $n", count, SpecialEffects.kindNames(help).size)
            }
        }
    }

    @Test
    fun preflashBelongsToTheCard() {
        assertEquals(listOf("preflash.amount", "preflash.ev"), SpecialEffects.PREFLASH)
        val card = film.with("preflash.amount", 0.5f).with("preflash.ev", -2f)
        val t = SpecialEffects.copyFrom(film, card)
        assertEquals(0.5f, t["preflash.amount"])
        assertEquals(-2f, t["preflash.ev"])
        assertTrue(LookSteps.toneChanged(card, film, app.nlg.core.presets.OutputKind.PRINT))
        assertFalse(LookSteps.toneChanged(film, film, app.nlg.core.presets.OutputKind.PRINT))
    }
}
