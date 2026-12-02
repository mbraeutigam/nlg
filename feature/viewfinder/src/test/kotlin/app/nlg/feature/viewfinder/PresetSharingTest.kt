package app.nlg.feature.viewfinder

import app.nlg.core.presets.PresetShare
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Read a preset file limited (PresetSharing.readLimited): without readNBytes, which exists only from API 33. */
class PresetSharingTest {
    private val max = PresetSharing.MAX_FILE

    @Test
    fun exactlyTheLimitIsRead() {
        val data = ByteArray(max) { (it % 251).toByte() }
        assertArrayEquals(data, PresetSharing.readLimited(ByteArrayInputStream(data)))
        assertEquals(0, PresetSharing.readLimited(ByteArrayInputStream(ByteArray(0))).size)
    }

    @Test
    fun oneByteMoreIsRejected() {
        try {
            PresetSharing.readLimited(ByteArrayInputStream(ByteArray(max + 1)))
            fail("file that is too large was accepted")
        } catch (_: PresetShare.InvalidPreset) {
        }
    }

    /** A stream that delivers in small chunks (like a ContentProvider over a pipe). */
    @Test
    fun smallChunksAreJoined() {
        val data = ByteArray(10_000) { (it * 7).toByte() }
        val chunky = object : InputStream() {
            private val src = ByteArrayInputStream(data)
            override fun read() = src.read()
            override fun read(b: ByteArray, off: Int, len: Int) = src.read(b, off, minOf(len, 7))
        }
        assertArrayEquals(data, PresetSharing.readLimited(chunky))
        val big = object : InputStream() {
            private val src = ByteArrayInputStream(ByteArray(max + 100))
            override fun read() = src.read()
            override fun read(b: ByteArray, off: Int, len: Int) = src.read(b, off, minOf(len, 1000))
        }
        try {
            PresetSharing.readLimited(big)
            fail("file that is too large was accepted in chunks")
        } catch (_: PresetShare.InvalidPreset) {
        }
    }
}
