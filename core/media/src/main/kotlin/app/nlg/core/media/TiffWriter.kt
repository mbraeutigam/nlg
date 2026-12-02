package app.nlg.core.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared building blocks for TIFF structures in little endian: EXIF of the JPEGs ([Exif]) and DNG of the import
 * ([ImageImport]). Values over 4 bytes are placed after the IFD, each padded to even length.
 */
internal object TiffWriter {

    /** Header "II", 42, first IFD at offset 8. */
    val HEADER: ByteArray get() = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0)

    /** A tag: [type] per TIFF (1 BYTE, 2 ASCII, 3 SHORT, 4 LONG, 5 RATIONAL, 7 UNDEFINED, 10 SRATIONAL). */
    class Entry(val tag: Int, val type: Int, val count: Int, val data: ByteArray)

    fun le(n: Int): ByteBuffer = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    fun ascii(tag: Int, s: String) = (s.toByteArray(Charsets.US_ASCII) + 0).let { Entry(tag, 2, it.size, it) }
    fun shorts(tag: Int, vararg v: Int) = Entry(tag, 3, v.size, le(2 * v.size).apply { v.forEach { putShort(it.toShort()) } }.array())
    fun longs(tag: Int, vararg v: Long) = Entry(tag, 4, v.size, le(4 * v.size).apply { v.forEach { putInt(it.toInt()) } }.array())
    fun bytes(tag: Int, v: ByteArray) = Entry(tag, 1, v.size, v)
    fun rationals(tag: Int, vararg v: Pair<Long, Long>) = Entry(tag, 5, v.size, pairs(v))
    fun srationals(tag: Int, vararg v: Pair<Long, Long>) = Entry(tag, 10, v.size, pairs(v))

    private fun pairs(v: Array<out Pair<Long, Long>>) =
        le(8 * v.size).apply { v.forEach { (a, b) -> putInt(a.toInt()); putInt(b.toInt()) } }.array()

    /**
     * IFD at offset [base] (relative to the TIFF start), tags sorted ascending, next IFD 0. Returns: bytes of the
     * IFD including additional data.
     */
    fun ifd(entries: List<Entry>, base: Int): ByteArray {
        val sorted = entries.sortedBy { it.tag }
        val head = 2 + 12 * sorted.size + 4
        val out = ByteArrayOutputStream()
        val extra = ByteArrayOutputStream()
        out.write(le(2).putShort(sorted.size.toShort()).array())
        for (e in sorted) {
            val b = le(12).putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            if (e.data.size <= 4) b.put(e.data.copyOf(4)) else {
                b.putInt(base + head + extra.size())
                extra.write(e.data)
                if (extra.size() % 2 == 1) extra.write(0)
            }
            out.write(b.array())
        }
        out.write(le(4).putInt(0).array())
        out.write(extra.toByteArray())
        return out.toByteArray()
    }

    /** Length that [ifd] writes for [entries]. */
    fun size(entries: List<Entry>): Int =
        2 + 12 * entries.size + 4 + entries.sumOf { if (it.data.size <= 4) 0 else it.data.size + it.data.size % 2 }
}
