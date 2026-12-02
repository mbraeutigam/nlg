package app.nlg.core.presets

import app.nlg.core.presets.OutputKind.ColorControl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OutputKindTest {
    @Test
    fun mapsEveryKnownKind() {
        assertEquals(OutputKind.SCAN, OutputKind.of("scan"))
        assertEquals(OutputKind.PRINT, OutputKind.of("print"))
        assertEquals(OutputKind.PAPER, OutputKind.of("paper"))
        assertEquals(OutputKind.PROJECTION, OutputKind.of("projection"))
        assertEquals(OutputKind.NEUTRAL, OutputKind.of("neutral"))
    }

    @Test
    fun unknownAndNullAreRobust() {
        for (k in listOf(null, "", "Scan", "film", "unknown")) {
            val o = OutputKind.of(k)
            assertEquals(OutputKind.UNKNOWN, o)
            assertEquals(ColorControl.NONE, o.colorControl)
            assertFalse(o.isPaper)
        }
    }

    @Test
    fun colorControlAndPaper() {
        assertEquals(ColorControl.FILTRATION, OutputKind.SCAN.colorControl)
        assertEquals(ColorControl.FILTRATION, OutputKind.PROJECTION.colorControl)
        assertEquals(ColorControl.FILTRATION, OutputKind.NEUTRAL.colorControl)
        assertEquals(ColorControl.PRINTER_POINTS, OutputKind.PRINT.colorControl)
        assertEquals(ColorControl.NONE, OutputKind.PAPER.colorControl)
        assertEquals(listOf(OutputKind.PAPER), OutputKind.entries.filter { it.isPaper })
    }

    /** All outputs of the bundled packs have a known kind, in index.json as in output.json. */
    @Test
    fun packKindsAreKnown() {
        val packs = File("src/main/assets/packs")
        val outputs = JSONObject(File(packs, "index.json").readText()).getJSONArray("outputs")
        val kinds = (0 until outputs.length()).map { outputs.getJSONObject(it).getString("kind") }
        assertTrue(kinds.isNotEmpty())
        for (k in kinds) assertTrue("unknown kind $k", OutputKind.of(k) != OutputKind.UNKNOWN)
        val files = File(packs, "outputs").listFiles().orEmpty().map { File(it, "output.json") }.filter { it.exists() }
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val k = JSONObject(f.readText()).getString("kind")
            assertTrue("unbekannte Art $k in $f", OutputKind.of(k) != OutputKind.UNKNOWN)
        }
        assertEquals(OutputKind.entries.filter { it != OutputKind.UNKNOWN }.toSet(), kinds.map(OutputKind::of).toSet())
    }
}
