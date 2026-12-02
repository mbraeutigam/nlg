package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngShadingTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Small TIFF: IFD0 with width, height, color matrix and optionally OpcodeList2, then image data. */
    private fun tiff(order: ByteOrder, w: Int, matrix: Int, ops: ByteArray?): ByteArray {
        val entries = mutableListOf<Triple<Int, Int, ByteArray>>()  // tag, type, value
        fun short(v: Int) = ByteBuffer.allocate(2).order(order).putShort(v.toShort()).array()
        entries += Triple(256, 3, short(w))
        entries += Triple(257, 3, short(3))
        entries += Triple(50721, 10, ByteBuffer.allocate(72).order(order).apply { repeat(9) { putInt(matrix); putInt(1000) } }.array())
        ops?.let { entries += Triple(51009, 7, it) }
        val ifdAt = 8
        var dataAt = ifdAt + 2 + entries.size * 12 + 4
        val b = ByteBuffer.allocate(4096).order(order)
        b.put(if (order == ByteOrder.LITTLE_ENDIAN) "II".toByteArray() else "MM".toByteArray()).putShort(42).putInt(ifdAt)
        b.putShort(entries.size.toShort())
        val extra = mutableListOf<Pair<Int, ByteArray>>()
        for ((tag, type, v) in entries) {
            val size = when (type) { 3 -> 2; 10 -> 8; else -> 1 }
            b.putShort(tag.toShort()).putShort(type.toShort()).putInt(v.size / size)
            if (v.size <= 4) b.put(v.copyOf(4)) else { b.putInt(dataAt); extra += dataAt to v; dataAt += v.size + (v.size and 1) }
        }
        b.putInt(0)
        for ((at, v) in extra) { b.position(at); b.put(v) }
        b.position(dataAt)
        b.put(ByteArray(16) { it.toByte() })  // "image data"
        return b.array().copyOf(b.position())
    }

    private fun opcodeList2(bytes: ByteArray, order: ByteOrder): ByteArray? {
        val b = ByteBuffer.wrap(bytes).order(order)
        val ifd = b.getInt(4)
        val n = b.getShort(ifd).toInt()
        for (i in 0 until n) {
            val p = ifd + 2 + i * 12
            if ((b.getShort(p).toInt() and 0xFFFF) == 51009) {
                val count = b.getInt(p + 4)
                val at = b.getInt(p + 8)
                return bytes.copyOfRange(at, at + count)
            }
        }
        return null
    }

    @Test fun learnsFromOnePhotoAndRepairsAnotherOfTheSameCamera() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val cache = tmp.newFolder()
            val ops = ByteArray(37) { (it * 7).toByte() }
            val good = File(tmp.root, "good.dng").apply { writeBytes(tiff(order, 40, 5, ops)) }
            val old = File(tmp.root, "old.dng").apply { writeBytes(tiff(order, 40, 5, null)) }
            val before = old.readBytes()
            assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(old, cache, "0"))
            assertEquals(DngShading.Outcome.LEARNED, DngShading.learnOrRepair(good, cache, "0"))
            assertEquals(DngShading.Outcome.REPAIRED, DngShading.learnOrRepair(old, cache, "0"))
            val after = old.readBytes()
            assertArrayEquals(ops, opcodeList2(after, order))
            // Old content unchanged except for the pointer to IFD0
            assertArrayEquals(before.copyOfRange(8, before.size), after.copyOfRange(8, before.size))
            // Now it has the list itself: no second adding
            assertEquals(DngShading.Outcome.LEARNED, DngShading.learnOrRepair(old, cache, "0"))
        }
    }

    @Test fun otherCameraOrModuleIsNotRepaired() {
        val cache = tmp.newFolder()
        val order = ByteOrder.LITTLE_ENDIAN
        File(tmp.root, "good.dng").apply { writeBytes(tiff(order, 40, 5, ByteArray(8) { 1 })) }
            .let { DngShading.learnOrRepair(it, cache, "0") }
        val otherModule = File(tmp.root, "m.dng").apply { writeBytes(tiff(order, 40, 6, null)) }
        val otherSize = File(tmp.root, "s.dng").apply { writeBytes(tiff(order, 42, 5, null)) }
        val otherId = File(tmp.root, "i.dng").apply { writeBytes(tiff(order, 40, 5, null)) }
        assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(otherModule, cache, "0"))
        assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(otherSize, cache, "0"))
        assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(otherId, cache, "1"))
        assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(otherId, cache, null))
    }

    @Test fun deletedPhotoIsNotCreatedAgain() {
        val cache = tmp.newFolder()
        val order = ByteOrder.LITTLE_ENDIAN
        val good = File(tmp.root, "good.dng").apply { writeBytes(tiff(order, 40, 5, ByteArray(8) { 1 })) }
        // Learning only reads, so it also works with a write-protected file; afterwards: a deleted photo is not
        // created again.
        good.setWritable(false)
        assertEquals(DngShading.Outcome.LEARNED, DngShading.learnOrRepair(good, cache, "0"))
        val gone = File(tmp.root, "gone.dng")
        assertEquals(DngShading.Outcome.NONE, DngShading.learnOrRepair(gone, cache, "0"))
        assertFalse(gone.exists())
    }
}
