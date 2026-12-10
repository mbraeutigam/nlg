package app.nlg.core.media

import java.io.ByteArrayOutputStream

/**
 * Metadata in WebP and JPEG XL files (docs/09 §3.1, §3.6): ICC profile, EXIF and XMP as own chunks or boxes.
 * [exif] is in each case the APP1 content from [Exif.build] ("Exif\0\0" + TIFF), [xmp] the APP1 segment from [Xmp.app1]
 * (header + packet); both are trimmed here to what the format expects.
 */
object ImageContainers {

    // --- WebP (RIFF) --------------------------------------------------------------------------------------

    // A chunk is a view into [src], not a copy: the image chunk is almost the whole file.
    private class Chunk(val id: String, val src: ByteArray, val off: Int, val len: Int) {
        constructor(id: String, data: ByteArray) : this(id, data, 0, data.size)
        val data: ByteArray get() = if (off == 0 && len == src.size) src else src.copyOfRange(off, off + len)
    }

    private fun riffChunks(webp: ByteArray): List<Chunk> {
        require(webp.size >= 12 && String(webp, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(webp, 8, 4, Charsets.US_ASCII) == "WEBP") { "no WebP" }
        val out = mutableListOf<Chunk>()
        var pos = 12
        while (pos + 8 <= webp.size) {
            val id = String(webp, pos, 4, Charsets.US_ASCII)
            val len = le32(webp, pos + 4)
            require(len >= 0 && pos + 8 + len <= webp.size) { "WebP: broken chunk $id" }
            out += Chunk(id, webp, pos + 8, len)
            pos += 8 + len + (len and 1)
        }
        return out
    }

    /**
     * Extended WebP (VP8X) from the result of Bitmap.compress: image data stays, ICC, EXIF and XMP are
     * set (null = omit). [width] × [height]: image size.
     */
    fun webp(encoded: ByteArray, width: Int, height: Int, icc: ByteArray?, exif: ByteArray?, xmp: ByteArray?): ByteArray {
        val image = riffChunks(encoded).filter { it.id == "VP8 " || it.id == "VP8L" || it.id == "ALPH" }
        require(image.any { it.id == "VP8 " || it.id == "VP8L" }) { "WebP: no image data" }
        val tiff = exif?.let(::exifTiff)
        val packet = xmp?.let(::xmpPacket)
        var flags = 0
        if (icc != null) flags = flags or 0x20
        if (image.any { it.id == "ALPH" }) flags = flags or 0x10
        if (tiff != null) flags = flags or 0x08
        if (packet != null) flags = flags or 0x04
        val vp8x = ByteArray(10)
        vp8x[0] = flags.toByte()
        put24(vp8x, 4, width - 1)
        put24(vp8x, 7, height - 1)
        val chunks = buildList {
            add(Chunk("VP8X", vp8x))
            icc?.let { add(Chunk("ICCP", it)) }
            addAll(image)
            tiff?.let { add(Chunk("EXIF", it)) }
            packet?.let { add(Chunk("XMP ", it)) }
        }
        // Written straight into the final array: one copy of the image data instead of four.
        val bodySize = 4 + chunks.sumOf { 8 + it.len + (it.len and 1) }
        val out = ByteArray(8 + bodySize)
        var pos = 0
        fun put(b: ByteArray, off: Int = 0, len: Int = b.size) { System.arraycopy(b, off, out, pos, len); pos += len }
        put("RIFF".toByteArray(Charsets.US_ASCII)); put(le32Bytes(bodySize)); put("WEBP".toByteArray(Charsets.US_ASCII))
        for (c in chunks) {
            put(c.id.toByteArray(Charsets.US_ASCII)); put(le32Bytes(c.len)); put(c.src, c.off, c.len)
            if (c.len and 1 == 1) pos++  // padding byte, already 0
        }
        return out
    }

    /** Replace the EXIF of an extended WebP (e.g. without location for sharing); the rest stays. */
    fun replaceExifInWebp(webp: ByteArray, exif: ByteArray): ByteArray {
        val chunks = riffChunks(webp)
        val vp8x = chunks.firstOrNull { it.id == "VP8X" } ?: return webp
        val w = 1 + get24(vp8x.data, 4)
        val h = 1 + get24(vp8x.data, 7)
        val xmp = chunks.firstOrNull { it.id == "XMP " }?.data
        val image = chunks.filter { it.id == "VP8 " || it.id == "VP8L" || it.id == "ALPH" }
        val rebuilt = ByteArrayOutputStream().apply {
            write("WEBP".toByteArray(Charsets.US_ASCII))
            for (c in image) {
                write(c.id.toByteArray(Charsets.US_ASCII)); write(le32Bytes(c.len)); write(c.src, c.off, c.len)
                if (c.len and 1 == 1) write(0)
            }
        }.toByteArray()
        val bare = "RIFF".toByteArray(Charsets.US_ASCII) + le32Bytes(rebuilt.size) + rebuilt
        return webp(bare, w, h, chunks.firstOrNull { it.id == "ICCP" }?.data, exif,
            xmp?.let { Xmp.HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + it })
    }

    // --- JPEG XL (ISO BMFF container) -----------------------------------------------------------------------

    private class Box(val type: String, val data: ByteArray)

    private fun boxes(jxl: ByteArray): List<Box> {
        require(jxl.size >= 12 && String(jxl, 4, 4, Charsets.US_ASCII) == "JXL ") { "no JPEG XL container" }
        val out = mutableListOf<Box>()
        var pos = 0
        while (pos + 8 <= jxl.size) {
            var size = be32(jxl, pos).toLong() and 0xFFFFFFFFL
            val type = String(jxl, pos + 4, 4, Charsets.US_ASCII)
            var header = 8
            if (size == 1L) {
                size = be64(jxl, pos + 8); header = 16
            } else if (size == 0L) {
                size = (jxl.size - pos).toLong()
            }
            require(size >= header && pos + size <= jxl.size) { "JPEG XL: broken box $type" }
            out += Box(type, jxl.copyOfRange(pos + header, (pos + size).toInt()))
            pos += size.toInt()
        }
        return out
    }

    private fun writeBox(out: ByteArrayOutputStream, b: Box) {
        out.write(be32Bytes(b.data.size + 8))
        out.write(b.type.toByteArray(Charsets.US_ASCII))
        out.write(b.data)
    }

    /** EXIF and XMP boxes into a JPEG XL file (container); existing ones are replaced, null = omit. */
    fun jxl(container: ByteArray, exif: ByteArray?, xmp: ByteArray?): ByteArray {
        val all = boxes(container).filter { it.type != "Exif" && it.type != "xml " }
        val meta = buildList {
            exif?.let { add(Box("Exif", byteArrayOf(0, 0, 0, 0) + exifTiff(it))) }  // offset of the TIFF header: 0
            xmp?.let { add(Box("xml ", xmpPacket(it))) }
        }
        // After signature, ftyp and jxll, before the codestream
        val head = all.indexOfFirst { it.type != "JXL " && it.type != "ftyp" && it.type != "jxll" }.let { if (it < 0) all.size else it }
        val out = ByteArrayOutputStream(container.size + 4096)
        all.take(head).forEach { writeBox(out, it) }
        meta.forEach { writeBox(out, it) }
        all.drop(head).forEach { writeBox(out, it) }
        return out.toByteArray()
    }

    /** Replace the EXIF of a JPEG XL file; XMP and image stay. */
    fun replaceExifInJxl(jxl: ByteArray, exif: ByteArray): ByteArray {
        val xmp = boxes(jxl).firstOrNull { it.type == "xml " }?.data
        return jxl(jxl, exif, xmp?.let { Xmp.HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + it })
    }

    // --- Helpers ------------------------------------------------------------------------------------------------

    /** APP1 content "Exif\0\0" + TIFF → TIFF. */
    private fun exifTiff(app1: ByteArray): ByteArray =
        if (app1.size >= 6 && String(app1, 0, 4, Charsets.US_ASCII) == "Exif" && app1[4] == 0.toByte() && app1[5] == 0.toByte())
            app1.copyOfRange(6, app1.size) else app1

    /** APP1 segment "http://ns.adobe.com/xap/1.0/\0" + packet → packet. */
    private fun xmpPacket(app1: ByteArray): ByteArray {
        val head = Xmp.HEADER.toByteArray(Charsets.US_ASCII)
        return if (app1.size > head.size && app1.copyOfRange(0, head.size).contentEquals(head) && app1[head.size] == 0.toByte())
            app1.copyOfRange(head.size + 1, app1.size) else app1
    }

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
    private fun be32(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)
    private fun be64(b: ByteArray, o: Int) = ((be32(b, o).toLong() and 0xFFFFFFFFL) shl 32) or (be32(b, o + 4).toLong() and 0xFFFFFFFFL)
    private fun le32Bytes(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be32Bytes(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun put24(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte(); b[o + 2] = (v shr 16).toByte() }
    private fun get24(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)
}
