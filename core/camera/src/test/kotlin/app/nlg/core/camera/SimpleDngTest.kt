package app.nlg.core.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fallback DNG writer ([SimpleDng]): byte layout of [SimpleDng.encode] and the CFA pattern. */
class SimpleDngTest {
    private val tags = listOf(
        SimpleDng.Tag.longs(256, 3),
        SimpleDng.Tag.longs(257, 2),
        SimpleDng.Tag.shorts(258, 16),
        SimpleDng.Tag.ascii(271, "ABCD"),  // 5 bytes with NUL: outside the IFD, padded to even length
        SimpleDng.Tag.longs(273, 0),  // strip offset, set by encode
        SimpleDng.Tag.bytes(33422, SimpleDng.cfaPattern(0)),
        SimpleDng.Tag.shorts(50713, 2, 2),
        SimpleDng.Tag.bytes(50706, byteArrayOf(1, 4, 0, 0, 7)),  // 5 bytes: second odd payload
    ).sortedBy { it.code }
    private val pixels = ByteArray(3 * 2 * 2) { (it + 1).toByte() }

    @Test
    fun encodeLayout() {
        val dng = SimpleDng.encode(tags, pixels)
        val b = ByteBuffer.wrap(dng).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals('I'.code.toByte(), dng[0])
        assertEquals('I'.code.toByte(), dng[1])
        assertEquals(42, b.getShort(2).toInt())
        assertEquals(8, b.getInt(4))
        assertEquals(tags.size, b.getShort(8).toInt())
        val entry = { k: Int -> 10 + 12 * k }
        assertEquals(tags.map { it.code }, tags.indices.map { b.getShort(entry(it)).toInt() and 0xFFFF })
        assertEquals(0, b.getInt(10 + 12 * tags.size))  // no next IFD
        // Data outside the IFD directly behind it, each padded to an even length
        val extraBase = 8 + 2 + 12 * tags.size + 4
        val ascii = tags.indexOfFirst { it.code == 271 }
        assertEquals(2, b.getShort(entry(ascii) + 2).toInt())
        assertEquals(5, b.getInt(entry(ascii) + 4))
        assertEquals(extraBase, b.getInt(entry(ascii) + 8))
        assertArrayEquals("ABCD".toByteArray() + 0, dng.copyOfRange(extraBase, extraBase + 5))
        val odd = tags.indexOfFirst { it.code == 50706 }
        assertEquals(extraBase + 6, b.getInt(entry(odd) + 8))
        // Short payloads inline: width, CFA pattern
        assertEquals(3, b.getInt(entry(tags.indexOfFirst { it.code == 256 }) + 8))
        assertArrayEquals(byteArrayOf(0, 1, 1, 2), dng.copyOfRange(entry(tags.indexOfFirst { it.code == 33422 }) + 8,
            entry(tags.indexOfFirst { it.code == 33422 }) + 12))
        // Strip offset (tag 273) points to the pixels at the end of the file
        val pixelOffset = extraBase + 6 + 6
        assertEquals(pixelOffset, b.getInt(entry(tags.indexOfFirst { it.code == 273 }) + 8))
        assertEquals(pixelOffset + pixels.size, dng.size)
        assertArrayEquals(pixels, dng.copyOfRange(pixelOffset, dng.size))
    }

    @Test
    fun headerIsEncodeWithoutPixels() {
        val header = SimpleDng.header(tags)
        assertArrayEquals(header + pixels, SimpleDng.encode(tags, pixels))
    }

    @Test
    fun cfaPatternPerArrangement() {
        assertArrayEquals(byteArrayOf(0, 1, 1, 2), SimpleDng.cfaPattern(0))  // RGGB
        assertArrayEquals(byteArrayOf(1, 0, 2, 1), SimpleDng.cfaPattern(1))  // GRBG
        assertArrayEquals(byteArrayOf(1, 2, 0, 1), SimpleDng.cfaPattern(2))  // GBRG
        assertArrayEquals(byteArrayOf(2, 1, 1, 0), SimpleDng.cfaPattern(3))  // BGGR
        assertArrayEquals(byteArrayOf(0, 1, 1, 2), SimpleDng.cfaPattern(5))  // unknown: RGGB
    }
}
