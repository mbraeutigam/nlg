package app.nlg.feature.viewfinder

import app.nlg.core.presets.EffectLabel
import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.ResolvedLook
import app.nlg.core.presets.Adjustments
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Last look across the restart (docs/22 §2): everything comes back as it was. */
class LookMemoryTest {
    @Test
    fun lookRoundTrip() {
        val s = FilmState.Snapshot("green200", "print-glanz", SceneLight.DAYLIGHT, "orange", "zimmer10", false,
            Adjustments(modules = listOf("rueckwand")), "eigen-1",
            Viewfinder.FilmSettings(ev = 0.5f, contrast = 1.2f, grain = 1.5f, halation = 2f))
        val back = LookMemory.decode(LookMemory.encode(s))!!
        assertEquals(s.copy(settings = null), back.copy(settings = null))
        assertEquals(0.5f, back.settings!!.ev, 1e-6f)
        assertEquals(1.2f, back.settings!!.contrast, 1e-6f)
        assertEquals(1.5f, back.settings!!.grain, 1e-6f)
        assertEquals(2f, back.settings!!.halation, 1e-6f)
    }

    @Test
    fun brokenOrEmptyEntryIsIgnored() {
        assertNull(LookMemory.decode("kein json"))
        assertNull(LookMemory.decode("{}"))
        val plain = FilmState.Snapshot("warm400", null, SceneLight.AUTO, null, null, false, Adjustments(), null, null)
        assertEquals(plain, LookMemory.decode(LookMemory.encode(plain)))
    }

    /**
     * Baseline before the recipe format /3 (Plan 4a, task 1): a saved entry from today resolves into
     * the same engine inputs as in the snapshot. If the snapshot is missing, the test writes it and
     * fails ("recorded, please check"); otherwise it compares exactly.
     */
    @Test
    fun oldEntryResolvesLikeBefore() {
        val dir = File(System.getProperty("user.dir"), "src/test/resources/lookmemory_v1")
        val s = LookMemory.decode(File(dir, "last_look.json").readText())!!
        val actual = ResolvedLook.of(s.selected!!, s.output, listOfNotNull(s.filter), s.aging, s.cross, s.light.cctK,
            s.adjustments, s.settings, emptyMap())
        val expected = File(dir, "expected/last_look.resolved.json")
        if (!expected.exists()) {
            expected.parentFile.mkdirs()
            expected.writeText(actual)
            fail("recorded, please check: ${expected.name}")
        }
        val diffs = ResolvedLook.diff(JSONObject(expected.readText()), JSONObject(actual), "last_look.json")
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }

    /** New entry in format 3: all values come back the same, controls under their qualified names. */
    @Test
    fun newEntryRoundTrips() {
        val s = FilmState.Snapshot("warm400", "neutral", SceneLight.TUNGSTEN, "warm112", "dachboden20", true,
            Adjustments(groups = mapOf("halation" to "cinemanight400"), values = mapOf("grain.sizeFactor" to 1.25),
                modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5)), "u-1",
            Viewfinder.FilmSettings(ev = 0.5f, strength = 0.7f, filtrationCc = listOf(1f, 2f, 3f), bloom = 1.25f))
        val text = LookMemory.encode(s)
        val o = JSONObject(text)
        assertEquals(3, o.getInt("format"))
        assertEquals(0.5, o.getJSONObject("settings").getDouble("core.ev"), 0.0)
        assertEquals("warm112", o.getJSONObject("settings").getJSONArray("core.filters").getString(0))
        assertEquals(listOf("graduated"), o.getJSONArray("modules").let { a -> List(a.length()) { a.getString(it) } })
        assertEquals(false, o.has("adjust") || o.has("filter") || o.has("aging") || o.has("cross"))
        assertEquals(s, LookMemory.decode(text))
        // Without controls and filter
        val plain = FilmState.Snapshot("warm400", null, SceneLight.AUTO, null, null, false, Adjustments(), null, null)
        assertEquals(plain, LookMemory.decode(LookMemory.encode(plain)))
    }

    @Test
    fun effectLabelRoundTrips() {
        val s = FilmState.Snapshot("warm400", "neutral", SceneLight.AUTO, null, null, false, Adjustments(), null, null,
            EffectLabel("newsprint", "Zeitungsdruck", listOf("core.contrast")))
        assertEquals(s, LookMemory.decode(LookMemory.encode(s)))
    }
}
