package app.nlg.core.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

/**
 * Lens correction for DNGs without GainMap (docs/04 §3). Until 2026-11-06 the shading map was missing in photos from the
 * ring buffer and the exposure bracket; these photos had dark corners. Every DNG with a GainMap (OpcodeList2) stores it
 * per camera (camera ID, size and color matrix of the module); a DNG of the same camera without GainMap gets the
 * remembered list added. For that, a copy of IFD0 with the additional entry goes to the end of the file and the
 * pointer in the header points to it; until then the file stays valid.
 */
object DngShading {
    private const val OPCODE_LIST2 = 51009
    private const val WIDTH = 256
    private const val HEIGHT = 257
    private const val COLOR_MATRIX1 = 50721
    private const val COLOR_MATRIX2 = 50722
    private const val UNDEFINED = 7

    enum class Outcome { LEARNED, REPAIRED, NONE }

    private class Entry(val tag: Int, val type: Int, val count: Long, val field: ByteArray)

    private class Ifd(val order: ByteOrder, val offset: Long, val entries: List<Entry>, val next: Long)

    private fun typeSize(type: Int) = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11, 13 -> 4
        5, 10, 12 -> 8
        else -> 1
    }

    private fun readIfd0(f: RandomAccessFile): Ifd? {
        if (f.length() < 8) return null
        val head = ByteArray(8).also { f.seek(0); f.readFully(it) }
        val order = when {
            head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val hb = ByteBuffer.wrap(head).order(order)
        if (hb.getShort(2).toInt() != 42) return null
        val offset = hb.getInt(4).toLong() and 0xFFFFFFFFL
        if (offset + 2 > f.length()) return null
        f.seek(offset)
        val nb = ByteArray(2).also { f.readFully(it) }
        val n = ByteBuffer.wrap(nb).order(order).short.toInt() and 0xFFFF
        if (offset + 2 + n * 12L + 4 > f.length()) return null
        val body = ByteArray(n * 12 + 4).also { f.readFully(it) }
        val b = ByteBuffer.wrap(body).order(order)
        val entries = (0 until n).map { i ->
            val p = i * 12
            Entry(b.getShort(p).toInt() and 0xFFFF, b.getShort(p + 2).toInt() and 0xFFFF,
                b.getInt(p + 4).toLong() and 0xFFFFFFFFL, body.copyOfRange(p + 8, p + 12))
        }
        return Ifd(order, offset, entries, b.getInt(n * 12).toLong() and 0xFFFFFFFFL)
    }

    private fun value(f: RandomAccessFile, ifd: Ifd, e: Entry): ByteArray {
        val size = (e.count * typeSize(e.type)).toInt()
        if (size <= 4) return e.field.copyOf(size)
        val at = ByteBuffer.wrap(e.field).order(ifd.order).int.toLong() and 0xFFFFFFFFL
        return ByteArray(size).also { f.seek(at); f.readFully(it) }
    }

    private fun number(f: RandomAccessFile, ifd: Ifd, tag: Int): Long? {
        val e = ifd.entries.firstOrNull { it.tag == tag } ?: return null
        val b = ByteBuffer.wrap(value(f, ifd, e)).order(ifd.order)
        return when (e.type) { 3 -> b.short.toLong() and 0xFFFF; 4 -> b.int.toLong() and 0xFFFFFFFFL; else -> null }
    }

    /** Key of the camera: ID, size of the raw image and color matrices (distinguish modules of the same size). */
    private fun key(f: RandomAccessFile, ifd: Ifd, cameraId: String): String? {
        val w = number(f, ifd, WIDTH) ?: return null
        val h = number(f, ifd, HEIGHT) ?: return null
        val crc = CRC32()
        for (tag in listOf(COLOR_MATRIX1, COLOR_MATRIX2)) ifd.entries.firstOrNull { it.tag == tag }?.let { crc.update(value(f, ifd, it)) }
        val id = cameraId.filter { it.isLetterOrDigit() }.ifEmpty { "x" }
        return "${id}_${w}x${h}_${java.lang.Long.toHexString(crc.value)}"
    }

    /**
     * Remember the GainMap ([Outcome.LEARNED]) or add it ([Outcome.REPAIRED]). [cache] is the directory of the
     * remembered lists, [cameraId] the camera from the recipe (null = unknown, then nothing).
     */
    @Synchronized
    fun learnOrRepair(dng: File, cache: File, cameraId: String?): Outcome {
        if (cameraId == null || !dng.exists()) return Outcome.NONE
        RandomAccessFile(dng, "r").use { f ->
            val ifd = readIfd0(f) ?: return Outcome.NONE
            val k = key(f, ifd, cameraId) ?: return Outcome.NONE
            val stored = File(cache, "$k.opcodes")
            ifd.entries.firstOrNull { it.tag == OPCODE_LIST2 }?.let { e ->
                val ops = value(f, ifd, e)
                if (!stored.exists() || !stored.readBytes().contentEquals(ops)) {
                    cache.mkdirs()
                    val tmp = File(cache, "$k.tmp")
                    tmp.writeBytes(ops)
                    if (!tmp.renameTo(stored)) { stored.delete(); tmp.renameTo(stored) }
                }
                return Outcome.LEARNED
            }
            if (!stored.exists()) return Outcome.NONE
            // Reading uses only "r"; writing is only for appending and without CREATE. The photo may be deleted in between
            // (PhotoStore.delete runs without the development lock), "rw" would have created a new empty DNG that
            // no cleanup finds. If the file is gone, nothing is added (Outcome.NONE).
            val ch = try {
                FileChannel.open(dng.toPath(), StandardOpenOption.WRITE)
            } catch (_: NoSuchFileException) {
                return Outcome.NONE
            }
            ch.use { append(it, ifd, stored.readBytes()) }
            return Outcome.REPAIRED
        }
    }

    /** Write OpcodeList2 and an extended copy of IFD0 to the end, then switch the pointer in the header. */
    private fun append(f: FileChannel, ifd: Ifd, ops: ByteArray) {
        var end = f.size()
        if (end % 2 != 0L) { f.write(ByteBuffer.wrap(byteArrayOf(0)), end); end++ }
        val dataAt = end
        val ifdAt = dataAt + ops.size + (ops.size and 1)
        val entries = (ifd.entries + Entry(OPCODE_LIST2, UNDEFINED, ops.size.toLong(),
            ByteBuffer.allocate(4).order(ifd.order).putInt(dataAt.toInt()).array())).sortedBy { it.tag }
        val b = ByteBuffer.allocate(ops.size + (ops.size and 1) + 2 + entries.size * 12 + 4).order(ifd.order)
        b.put(ops)
        if (ops.size and 1 == 1) b.put(0)
        b.putShort(entries.size.toShort())
        for (e in entries) {
            b.putShort(e.tag.toShort()); b.putShort(e.type.toShort()); b.putInt(e.count.toInt()); b.put(e.field)
        }
        b.putInt(ifd.next.toInt())
        writeFully(f, b.flip() as ByteBuffer, dataAt)
        f.force(true)
        writeFully(f, ByteBuffer.allocate(4).order(ifd.order).putInt(ifdAt.toInt()).flip() as ByteBuffer, 4)
        f.force(true)
    }

    private fun writeFully(f: FileChannel, b: ByteBuffer, at: Long) {
        var pos = at
        while (b.hasRemaining()) pos += f.write(b, pos)
    }
}
