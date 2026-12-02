package app.nlg.core.media

import app.nlg.core.settings.FileFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoExportFormatTest {
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    @Test
    fun webpAnRiffUndWebp() {
        val b = ascii("RIFF") + byteArrayOf(0x10, 0, 0, 0) + ascii("WEBPVP8 ")
        assertEquals(FileFormat.WEBP, PhotoExport.formatOf(b))
    }

    @Test
    fun jxlAmContainer() {
        val b = byteArrayOf(0, 0, 0, 0x0c) + ascii("JXL ") + byteArrayOf(0x0d, 0x0a, 0x87.toByte(), 0x0a)
        assertEquals(FileFormat.JXL, PhotoExport.formatOf(b))
    }

    @Test
    fun sonstJpeg() {
        assertEquals(FileFormat.JPEG, PhotoExport.formatOf(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe1.toByte())))
        assertEquals(FileFormat.JPEG, PhotoExport.formatOf(ascii("RIFF") + byteArrayOf(0, 0, 0, 0) + ascii("AVI ")))
        assertEquals(FileFormat.JPEG, PhotoExport.formatOf(ascii("RIFF")))  // zu kurz
    }
}
