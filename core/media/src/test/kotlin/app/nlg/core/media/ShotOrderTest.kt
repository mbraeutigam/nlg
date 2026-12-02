package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Order of the captures by capture time instead of by file name (audit 18). */
class ShotOrderTest {
    @Test
    fun newestByCaptureTimeAfterTimeZoneChange() {
        // Berlin 12:00 (+01:00) = 11:00 UTC, then New York 08:00 (-05:00) = 13:00 UTC: by name Berlin would come first
        val berlin = File("NLG_20261101_120000_000.dng")
        val newYork = File("NLG_20261101_080000_000.dng")
        val captured = mapOf(berlin to "2026-11-01T12:00:00.000+01:00", newYork to "2026-11-01T08:00:00.000-05:00")
        assertEquals(listOf(newYork, berlin), newestFirst(listOf(berlin, newYork)) { captured[it] })
    }

    @Test
    fun withoutCaptureTimeFallsBackToShotMillis() {
        val dir = Files.createTempDirectory("shots").toFile()
        val old = File(dir, "import_a.dng").apply { writeText("a"); setLastModified(1_000_000L) }
        val new = File(dir, "import_b.dng").apply { writeText("b"); setLastModified(2_000_000L) }
        assertEquals(listOf(new, old), newestFirst(listOf(old, new)) { if (it == old) "kaputt" else "" })
        dir.deleteRecursively()
    }
}
