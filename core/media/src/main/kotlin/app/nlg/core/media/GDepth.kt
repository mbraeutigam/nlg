package app.nlg.core.media

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.roundToInt

/**
 * Depth map of the photo in the JPEG as GDepth XMP (Google depth map metadata, 2014; spec CC BY 4.0). The main XMP
 * packet gets the fields Format, Near, Far and Mime; the depth itself (16-bit grey PNG, base64) goes into extended XMP
 * segments (XMP spec part 3, "http://ns.adobe.com/xmp/extension/").
 *
 * Deliberately not written: the newer Dynamic Depth format (patent US 11,949,848 B2) and the original image
 * (GImage:Data; a file with original, depth and effect image is claimed by US 12,052,409 B2).
 *
 * Values: the map is relative inverse depth r (1 = near, 0 = far), upright and cropped like the developed image. With
 * Format = RangeInverse the inverse depth is linear in the stored value d_n (0 = Near, 1 = Far), so d_n = 1 − r. Near
 * 1 and Far 100 are only a scale: the depth is relative, not in meters. The depth model stretches the image to its
 * square input, so the stored map covers the whole photo; before embedding it is resampled to the aspect ratio of the
 * JPEG (long side as before), because readers may expect the depth image in the shape of the photo.
 */
object GDepth {
    const val NS = "http://ns.google.com/photos/1.0/depthmap/"
    private const val NOTE_NS = "http://ns.adobe.com/xmp/note/"
    internal const val EXT_HEADER = "http://ns.adobe.com/xmp/extension/"
    /** Largest chunk of the extended packet per APP1 segment (65,533 − header 35 − GUID 32 − length 4 − offset 4). */
    private const val MAX_CHUNK = 65_400
    private const val NEAR = 1
    private const val FAR = 100

    /**
     * JPEG [jpeg] with the depth map [map]: adds the GDepth fields to the XMP packet of NLG (or a minimal packet without
     * one) and puts the extended segments right after it. Earlier extended segments are replaced. Returns [jpeg]
     * unchanged if the main packet would then no longer fit into one segment.
     */
    fun embed(jpeg: ByteArray, map: DepthMap): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "no JPEG" }
        val segments = segments(jpeg)
        val ext = extendedPacket(segments.firstNotNullOfOrNull { it.frameSize(jpeg) }?.let { (w, h) -> toAspect(map, w, h) } ?: map)
        val guid = md5Hex(ext)
        val main = segments.firstOrNull { it.isXmp(jpeg) }
        val packet = main?.let { String(jpeg, it.start + 4 + Xmp.HEADER.length + 1, it.length - 2 - Xmp.HEADER.length - 1, Charsets.UTF_8) }
        val newPacket = withFields(packet ?: MINIMAL, guid)
        val app1 = Xmp.HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + newPacket.toByteArray(Charsets.UTF_8)
        if (app1.size + 2 > 0xFFFF) return jpeg

        // Plan: ranges of jpeg to copy, -1 marks the place of our segments; then one presized array (docs/49 KT-08)
        val ours = listOf(app1) + extendedSegments(ext, guid)
        val starts = ArrayList<Int>()
        val lengths = ArrayList<Int>()
        fun keep(from: Int, len: Int) { starts += from; lengths += len }
        fun writeOurs() = keep(-1, ours.sumOf { it.size + 4 })
        keep(0, 2)
        var written = false
        var pos = 2
        for (s in segments) {
            pos = s.start + s.length + 2
            when {
                s.isXmp(jpeg) -> if (!written) { writeOurs(); written = true }
                s.isExtendedXmp(jpeg) -> Unit  // replaced
                s.marker == 0xE0 || s.isExif(jpeg) -> keep(s.start, s.length + 2)
                else -> {
                    if (!written) { writeOurs(); written = true }
                    keep(s.start, s.length + 2)
                }
            }
        }
        if (!written) writeOurs()
        keep(pos, jpeg.size - pos)
        val out = ByteArray(lengths.sum())
        var at = 0
        for (i in starts.indices) {
            val from = starts[i]
            if (from < 0) {
                var o = at
                for (seg in ours) {
                    out[o] = 0xFF.toByte()
                    out[o + 1] = 0xE1.toByte()
                    out[o + 2] = ((seg.size + 2) shr 8).toByte()
                    out[o + 3] = ((seg.size + 2) and 0xFF).toByte()
                    seg.copyInto(out, o + 4)
                    o += seg.size + 4
                }
            } else {
                jpeg.copyInto(out, at, from, from + lengths[i])
            }
            at += lengths[i]
        }
        return out
    }

    /**
     * [map] resampled to the aspect ratio of an image of [w] × [h] pixels, with its long side as the longer of the two
     * sides of [map]; bilinear over texel centers, the map stretched over the whole image as before. Returns [map] if
     * the size already fits.
     */
    internal fun toAspect(map: DepthMap, w: Int, h: Int): DepthMap {
        val long = maxOf(map.width, map.height)
        val tw = if (w >= h) long else maxOf(1, (long.toLong() * w / h).toInt())
        val th = if (w >= h) maxOf(1, (long.toLong() * h / w).toInt()) else long
        if (tw == map.width && th == map.height) return map
        val out = FloatArray(tw * th)
        for (y in 0 until th) {
            val fy = ((y + 0.5f) * map.height / th - 0.5f).coerceIn(0f, (map.height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, map.height - 1)
            val ay = fy - y0
            for (x in 0 until tw) {
                val fx = ((x + 0.5f) * map.width / tw - 0.5f).coerceIn(0f, (map.width - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, map.width - 1)
                val ax = fx - x0
                val v = map.values
                val top = v[y0 * map.width + x0] * (1 - ax) + v[y0 * map.width + x1] * ax
                val bottom = v[y1 * map.width + x0] * (1 - ax) + v[y1 * map.width + x1] * ax
                out[y * tw + x] = top * (1 - ay) + bottom * ay
            }
        }
        return DepthMap(tw, th, out, map.kind)
    }

    /** Stored value d_n per pixel as 16 bit: 0 = near (r = 1), 65,535 = far (r = 0). */
    internal fun encodedValue(r: Float): Int = ((1f - r.coerceIn(0f, 1f)) * 65_535f).roundToInt()

    /** Extended XMP packet with GDepth:Data (UTF-8). */
    internal fun extendedPacket(map: DepthMap): ByteArray {
        val data = Base64.getEncoder().encodeToString(png16(map))
        return ("""<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
            """<rdf:Description rdf:about="" xmlns:GDepth="$NS" GDepth:Data="$data"/></rdf:RDF></x:xmpmeta>""")
            .toByteArray(Charsets.UTF_8)
    }

    /** GDepth fields and the reference to the extended packet in the first rdf:Description of [packet]. */
    internal fun withFields(packet: String, guid: String): String {
        // An earlier embedding: drop its fields first
        val clean = packet.replace(Regex("""\s+(xmlns:GDepth|xmlns:xmpNote|GDepth:\w+|xmpNote:HasExtendedXMP)="[^"]*""""), "")
        val at = clean.indexOf("<rdf:Description").takeIf { it >= 0 } ?: throw IllegalArgumentException("no rdf:Description")
        val end = at + "<rdf:Description".length
        val fields = "\n    xmlns:GDepth=\"$NS\"\n    xmlns:xmpNote=\"$NOTE_NS\"\n    GDepth:Format=\"RangeInverse\"" +
            "\n    GDepth:Near=\"$NEAR\"\n    GDepth:Far=\"$FAR\"\n    GDepth:Mime=\"image/png\"" +
            "\n    xmpNote:HasExtendedXMP=\"$guid\""
        return clean.substring(0, end) + fields + clean.substring(end)
    }

    /** Depth map as PNG, 16-bit greyscale, values from [encodedValue]. */
    internal fun png16(map: DepthMap): ByteArray {
        val w = map.width
        val h = map.height
        val raw = ByteArray(h * (1 + 2 * w))
        var i = 0
        for (y in 0 until h) {
            raw[i++] = 0  // filter: none
            for (x in 0 until w) {
                val v = encodedValue(map.values[y * w + x])
                raw[i++] = (v shr 8).toByte()
                raw[i++] = v.toByte()
            }
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        val idat = ByteArrayOutputStream(raw.size / 2)
        try {
            deflater.setInput(raw)
            deflater.finish()
            val buf = ByteArray(64 * 1024)
            while (!deflater.finished()) idat.write(buf, 0, deflater.deflate(buf))
        } finally {
            deflater.end()
        }
        val out = ByteArrayOutputStream(idat.size() + 64)
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream(13).apply {
            write(int32(w)); write(int32(h))
            write(16)  // bit depth
            write(0)  // color type: greyscale
            write(0); write(0); write(0)  // compression, filter, interlace
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", idat.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** APP1 contents of the extended packet [ext], in chunks of at most [MAX_CHUNK] bytes. */
    internal fun extendedSegments(ext: ByteArray, guid: String): List<ByteArray> {
        val head = EXT_HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + guid.toByteArray(Charsets.US_ASCII)
        return (ext.indices step MAX_CHUNK).map { off ->
            val n = minOf(MAX_CHUNK, ext.size - off)
            head + int32(ext.size) + int32(off) + ext.copyOfRange(off, off + n)
        }
    }

    private fun md5Hex(b: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    private fun int32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.US_ASCII)
        out.write(int32(data.size))
        out.write(t)
        out.write(data)
        val crc = CRC32().apply { update(t); update(data) }
        out.write(int32(crc.value.toInt()))
    }

    /** Segment before the image data: [start] at its 0xFF, [length] as in the file (without the marker). */
    private class Segment(val start: Int, val marker: Int, val length: Int) {
        fun startsWith(jpeg: ByteArray, header: String) = marker == 0xE1 && length >= header.length + 3 &&
            String(jpeg, start + 4, header.length, Charsets.US_ASCII) == header && jpeg[start + 4 + header.length] == 0.toByte()
        fun isXmp(jpeg: ByteArray) = startsWith(jpeg, Xmp.HEADER)
        fun isExtendedXmp(jpeg: ByteArray) = startsWith(jpeg, EXT_HEADER)
        fun isExif(jpeg: ByteArray) = marker == 0xE1 && length >= 6 && String(jpeg, start + 4, 4, Charsets.US_ASCII) == "Exif"
        /** Width and height from a start-of-frame segment (SOF0 … SOF15 without DHT, JPG and DAC), else null. */
        fun frameSize(jpeg: ByteArray): Pair<Int, Int>? {
            if (marker !in 0xC0..0xCF || marker == 0xC4 || marker == 0xC8 || marker == 0xCC || length < 7) return null
            val h = ((jpeg[start + 5].toInt() and 0xFF) shl 8) or (jpeg[start + 6].toInt() and 0xFF)
            val w = ((jpeg[start + 7].toInt() and 0xFF) shl 8) or (jpeg[start + 8].toInt() and 0xFF)
            return if (w > 0 && h > 0) w to h else null
        }
    }

    private fun segments(jpeg: ByteArray): List<Segment> = buildList {
        var pos = 2
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            add(Segment(pos, marker, len))
            pos += len + 2
        }
    }

    private val MINIMAL = """<?xpacket begin="${'﻿'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""/>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
}
