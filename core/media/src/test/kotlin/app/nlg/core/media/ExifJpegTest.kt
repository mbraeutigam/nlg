package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Share copy without location (09 §3.5): [Exif.replaceInJpeg] swaps only the EXIF block. */
class ExifJpegTest {
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)
    private fun segment(marker: Int, content: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((content.size + 2) shr 8).toByte(), (content.size + 2).toByte()) + content

    /** Segments before SOS as (marker, content), plus the offset of SOS. */
    private fun segments(jpeg: ByteArray): Pair<List<Pair<Int, ByteArray>>, Int> {
        assertEquals(0xFF, jpeg[0].toInt() and 0xFF); assertEquals(0xD8, jpeg[1].toInt() and 0xFF)
        val out = mutableListOf<Pair<Int, ByteArray>>()
        var p = 2
        while (jpeg[p + 1].toInt() and 0xFF != 0xDA) {
            val len = ((jpeg[p + 2].toInt() and 0xFF) shl 8) or (jpeg[p + 3].toInt() and 0xFF)
            out += (jpeg[p + 1].toInt() and 0xFF) to jpeg.copyOfRange(p + 4, p + 2 + len)
            p += 2 + len
        }
        return out to p
    }

    /** Tags of IFD0 of an EXIF block ("Exif\0\0" + TIFF, little endian). */
    private fun ifd0Tags(exif: ByteArray): List<Int> {
        val t = exif.copyOfRange(6, exif.size)
        assertEquals("II", String(t, 0, 2, Charsets.US_ASCII))
        fun u16(at: Int) = (t[at].toInt() and 0xFF) or ((t[at + 1].toInt() and 0xFF) shl 8)
        val ifd = u16(4) or (u16(6) shl 16)
        return (0 until u16(ifd)).map { u16(ifd + 2 + it * 12) }
    }

    @Test
    fun locationIsRemovedAndEverythingElseStays() {
        val info = Exif.Info(make = "Google", model = "Pixel", dateTime = "2026:12:01 10:00:00", iso = 100,
            location = Exif.Location(53.55, 9.99, 12.0))
        val withGps = Exif.build(info)
        assertTrue(GPS in ifd0Tags(withGps))  // the test starts from a block with GPS

        val app0 = ascii("JFIF") + byteArrayOf(0, 1, 2, 0, 0, 1, 0, 1, 0, 0)
        val xmp = ascii(Xmp.HEADER) + byteArrayOf(0) + ascii("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"/>")
        val icc = ascii("ICC_PROFILE") + byteArrayOf(0, 1, 1) + ByteArray(40) { it.toByte() }
        val dqt = byteArrayOf(0) + ByteArray(64) { (it + 1).toByte() }
        val sof = byteArrayOf(8, 0, 16, 0, 16, 1, 1, 0x11, 0)
        val sos = byteArrayOf(1, 1, 0, 0, 63, 0)
        // Entropy data with a stuffed 0xFF 0x00 and a restart marker, then EOI
        val entropy = byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0, 0x56, 0xFF.toByte(), 0xD0.toByte(), 0x78,
            0xFF.toByte(), 0xD9.toByte())
        val tail = segment(0xDA, sos) + entropy
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + segment(0xE0, app0) + segment(0xE1, withGps) +
            segment(0xE1, xmp) + segment(0xE2, icc) + segment(0xDB, dqt) + segment(0xC0, sof) + tail

        val noGps = Exif.build(info.copy(location = null))
        val out = Exif.replaceInJpeg(jpeg, noGps)

        val (segs, sosAt) = segments(out)
        assertEquals(listOf(0xE0, 0xE1, 0xE1, 0xE2, 0xDB, 0xC0), segs.map { it.first })
        val exifs = segs.filter { it.first == 0xE1 && String(it.second, 0, 4, Charsets.US_ASCII) == "Exif" }
        assertEquals(1, exifs.size)
        assertArrayEquals(noGps, exifs.single().second)
        assertFalse(GPS in ifd0Tags(exifs.single().second))
        assertArrayEquals(app0, segs[0].second)
        assertArrayEquals(xmp, segs[2].second)
        assertArrayEquals(icc, segs[3].second)
        assertArrayEquals(dqt, segs[4].second)
        assertArrayEquals(sof, segs[5].second)
        assertArrayEquals(tail, out.copyOfRange(sosAt, out.size))
    }

    @Test
    fun exifIsAddedAfterJfifIfMissing() {
        val app0 = ascii("JFIF") + byteArrayOf(0, 1, 2, 0, 0, 1, 0, 1, 0, 0)
        val tail = segment(0xDA, byteArrayOf(1, 1, 0, 0, 63, 0)) + byteArrayOf(1, 2, 0xFF.toByte(), 0xD9.toByte())
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + segment(0xE0, app0) + segment(0xDB, ByteArray(65)) + tail
        val exif = Exif.build(Exif.Info(make = "Google"))
        val (segs, sosAt) = segments(Exif.replaceInJpeg(jpeg, exif))
        assertEquals(listOf(0xE0, 0xE1, 0xDB), segs.map { it.first })
        assertArrayEquals(exif, segs[1].second)
        assertEquals(jpeg.size + exif.size + 4, sosAt + tail.size)
    }

    private companion object {
        const val GPS = 34853
    }
}
