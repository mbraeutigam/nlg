package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageContainersTest {
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private val exif = ascii("Exif") + byteArrayOf(0, 0) + ascii("II*\u0000TIFF")
    private val xmp = ascii("http://ns.adobe.com/xap/1.0/") + byteArrayOf(0) + ascii("<x:xmpmeta/>")

    /** Chunks of a RIFF as (id, content). */
    private fun chunks(b: ByteArray): List<Pair<String, ByteArray>> {
        assertEquals("RIFF", String(b, 0, 4)); assertEquals(b.size - 8, java.nio.ByteBuffer.wrap(b, 4, 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
        val out = mutableListOf<Pair<String, ByteArray>>()
        var p = 12
        while (p + 8 <= b.size) {
            val len = java.nio.ByteBuffer.wrap(b, p + 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            out += String(b, p, 4) to b.copyOfRange(p + 8, p + 8 + len)
            p += 8 + len + (len and 1)
        }
        return out
    }

    @Test fun webpGetsVp8xIccExifAndXmp() {
        val vp8 = byteArrayOf(1, 2, 3)  // odd length: padding byte
        val simple = ascii("RIFF") + le32(4 + 8 + 4) + ascii("WEBP") + ascii("VP8 ") + le32(3) + vp8 + byteArrayOf(0)
        val icc = byteArrayOf(9, 9)
        val out = ImageContainers.webp(simple, 4080, 2720, icc, exif, xmp)
        val c = chunks(out)
        assertEquals(listOf("VP8X", "ICCP", "VP8 ", "EXIF", "XMP "), c.map { it.first })
        assertEquals(0x20 or 0x08 or 0x04, c[0].second[0].toInt())
        assertEquals(4079, (c[0].second[4].toInt() and 0xFF) or ((c[0].second[5].toInt() and 0xFF) shl 8))
        assertArrayEquals(vp8, c[2].second)
        assertArrayEquals(ascii("II*\u0000TIFF"), c[3].second)  // without "Exif\0\0"
        assertArrayEquals(ascii("<x:xmpmeta/>"), c[4].second)

        val stripped = ascii("Exif") + byteArrayOf(0, 0) + ascii("II*\u0000NOGPS")
        val again = chunks(ImageContainers.replaceExifInWebp(out, stripped))
        assertEquals(c.map { it.first }, again.map { it.first })
        assertArrayEquals(ascii("II*\u0000NOGPS"), again[3].second)
        assertArrayEquals(ascii("<x:xmpmeta/>"), again[4].second)
        assertArrayEquals(icc, again[1].second)
    }

    @Test fun jxlBoxesGoBeforeCodestream() {
        fun box(type: String, data: ByteArray) = be32(data.size + 8) + ascii(type) + data
        val sig = box("JXL ", byteArrayOf(0x0D, 0x0A, 0x87.toByte(), 0x0A))
        val container = sig + box("ftyp", ascii("jxl ") + be32(0) + ascii("jxl ")) + box("jxlc", byteArrayOf(5, 6, 7))
        val out = ImageContainers.jxl(container, exif, xmp)
        val types = mutableListOf<String>()
        var p = 0
        while (p < out.size) {
            val size = java.nio.ByteBuffer.wrap(out, p, 4).int
            types += String(out, p + 4, 4); p += size
        }
        assertEquals(listOf("JXL ", "ftyp", "Exif", "xml ", "jxlc"), types)
        assertTrue(out.size == container.size + 8 + 4 + 8 + 8 + 12)

        val replaced = ImageContainers.replaceExifInJxl(out, ascii("Exif") + byteArrayOf(0, 0) + ascii("X"))
        assertTrue(String(replaced, Charsets.ISO_8859_1).contains("X") && !String(replaced, Charsets.ISO_8859_1).contains("TIFF"))
        assertTrue(String(replaced, Charsets.ISO_8859_1).contains("<x:xmpmeta/>"))
    }
}
