package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * EXIF block and DNG header of the import byte for byte as before the merge into [TiffWriter]. The references in
 * src/test/resources/tiff were generated with the old state of Exif.kt and ImageImport.kt.
 */
class TiffWriterTest {
    private fun golden(name: String): ByteArray =
        javaClass.getResourceAsStream("/tiff/$name.bin").also { assertNotNull(name, it) }!!.use { it.readBytes() }

    @Test
    fun exifBytesUnchanged() {
        for ((name, info) in TiffGoldenCases.exif) assertArrayEquals(name, golden(name), Exif.build(info))
    }

    @Test
    fun dngHeaderBytesUnchanged() {
        for ((name, c) in TiffGoldenCases.dng) assertArrayEquals(name, golden(name), ImageImport.dngHeader(c.first, c.second, c.third))
    }
}
