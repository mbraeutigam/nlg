package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DngImportTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Small TIFF (little endian) with an IFD at [ifd] and one entry [tag]. */
    private fun tiff(ifd: Int, tag: Int): ByteArray {
        val b = ByteArray(ifd + 2 + 12 + 4)
        fun u16(at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
        b[0] = 'I'.code.toByte(); b[1] = 'I'.code.toByte(); u16(2, 42)
        u16(4, ifd and 0xffff); u16(6, ifd ushr 16)
        u16(ifd, 1); u16(ifd + 2, tag)
        return b
    }

    @Test fun dngIsRecognisedAndPlainTiffNot() {
        assertTrue(DngImport.isDng(tmp.newFile("a.dng").apply { writeBytes(tiff(8, 50706)) }))
        assertFalse(DngImport.isDng(tmp.newFile("b.tif").apply { writeBytes(tiff(8, 256)) }))
    }

    @Test fun ifdBehindTheProbeCountsOnlyForAPrefix() {
        // Only the start of the file: The IFD lies beyond it
        val head = tiff(4096, 50706).copyOf(1024)
        val f = tmp.newFile("head.dng").apply { writeBytes(head) }
        assertTrue(DngImport.isDng(f, prefix = true))
        assertFalse(DngImport.isDng(f))
        // No TIFF stays no DNG even as a start
        assertFalse(DngImport.isDng(tmp.newFile("x.jpg").apply { writeBytes(ByteArray(1024) { 0x7f }) }, prefix = true))
    }

    @Test fun copyStopsAboveTheLimit() {
        val data = ByteArray(10_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(10_000L, DngImport.copyLimited(ByteArrayInputStream(data), out, 10_000))
        assertArrayEquals(data, out.toByteArray())
        val thrown = runCatching { DngImport.copyLimited(ByteArrayInputStream(data), ByteArrayOutputStream(), 9_999) }
        assertTrue(thrown.exceptionOrNull() is DngImport.NotDngException)
    }

    /** The header is checked on the first bytes, before the rest is copied (audit 2026-12-01). */
    @Test fun copyCheckedStopsAfterTheHeadOfANonDng() {
        val junk = ByteArrayInputStream(ByteArray(1 shl 20) { 0x7f })
        val f = tmp.newFile("junk.part")
        val thrown = runCatching { f.outputStream().use { DngImport.copyChecked(junk, it, f) } }
        assertTrue(thrown.exceptionOrNull() is DngImport.NotDngException)
        assertTrue(junk.available() > 0)  // rest not read
        assertTrue(f.length() < (1 shl 20))

        val dng = tiff(8, 50706) + ByteArray(200_000) { it.toByte() }
        val g = tmp.newFile("ok.part")
        assertEquals(dng.size.toLong(), g.outputStream().use { DngImport.copyChecked(ByteArrayInputStream(dng), it, g) })
        assertArrayEquals(dng, g.readBytes())
        // Small file: read completely, so the full check applies
        val small = tiff(8, 50706)
        val h = tmp.newFile("small.part")
        assertEquals(small.size.toLong(), h.outputStream().use { DngImport.copyChecked(ByteArrayInputStream(small), it, h) })
    }

    @Test fun shotTimeComesFromTheName() {
        val at = Date(1_764_000_000_123L)
        val base = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(at)  // scheme as PhotoStore.newShot
        for (name in listOf("NLG_$base.dng", "NLG_${base}_2.dng", "NLG_${base}_m1.exp", "NLG_${base}_g1.exp")) {
            // Changed later (e.g. new recipe written): does not count
            val f = File(tmp.root, name).apply { writeText("x"); setLastModified(at.time + 86_400_000L) }
            assertEquals(name, at.time, shotMillis(f))
        }
    }

    /** Name in the future (e.g. after a time zone change westward): at most the modification time. */
    @Test fun shotTimeIsNeverAfterTheModificationTime() {
        val at = Date(1_764_000_000_123L)
        val base = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(at)
        val f = File(tmp.root, "NLG_$base.dng").apply { writeText("x"); setLastModified(at.time - 3 * 3_600_000L) }
        assertEquals(f.lastModified(), shotMillis(f))
    }

    @Test fun otherNamesFallBackToTheModificationTime() {
        val f = tmp.newFile("IMG_1234.dng").apply { setLastModified(1_700_000_000_000L) }
        assertEquals(f.lastModified(), shotMillis(f))
        val bad = tmp.newFile("NLG_20261399_250000_000.dng")  // not a valid date
        assertEquals(bad.lastModified(), shotMillis(bad))
    }

    /** The import writes to a .tmp file; only the finished DNG gets the final name, an error leaves nothing behind. */
    @Test fun importWritesIntoTmpAndLeavesNoHalfDng() {
        RecipeCache.clear()
        val store = PhotoStore(android.content.ContextWrapper(null))
        val dng = File(tmp.root, "NLG_20261126_120000_000.dng")
        val json = File(tmp.root, "NLG_20261126_120000_000.json")
        val recipe = Recipe(film = "warm400", output = "neutral")
        val bytes = tiff(8, 50706)
        store.saveImported(dng, recipe) { part ->
            assertTrue(part.name.endsWith(".tmp"))
            assertFalse(dng.exists())
            part.writeBytes(bytes)
        }
        assertArrayEquals(bytes, dng.readBytes())
        assertTrue(json.exists())
        assertEquals(listOf(dng.name, json.name).sorted(), tmp.root.list()!!.sorted())

        val broken = File(tmp.root, "NLG_20261126_120001_000.dng")
        val result = runCatching {
            store.saveImported(broken, recipe) { part -> part.writeBytes(bytes.copyOf(4)); throw DngImport.NotDngException() }
        }
        assertTrue(result.exceptionOrNull() is DngImport.NotDngException)
        assertEquals(listOf(dng.name, json.name).sorted(), tmp.root.list()!!.sorted())
        RecipeCache.clear()
    }
}
