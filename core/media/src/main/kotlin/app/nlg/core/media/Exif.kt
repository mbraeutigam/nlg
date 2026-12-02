package app.nlg.core.media

import app.nlg.core.media.TiffWriter.Entry
import app.nlg.core.media.TiffWriter.ascii
import app.nlg.core.media.TiffWriter.bytes
import app.nlg.core.media.TiffWriter.ifd
import app.nlg.core.media.TiffWriter.rationals
import app.nlg.core.media.TiffWriter.size
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * EXIF for the app's JPEGs (docs/09 §3.1, §3.5): camera, time, exposure, color space and – only if wanted – GPS.
 * The result is the content of APP1 ("Exif\0\0" + TIFF, little endian).
 */
object Exif {

    data class Location(val latitude: Double, val longitude: Double, val altitude: Double? = null, val timeMs: Long = 0L)

    data class Info(
        val make: String = "",
        val model: String = "",
        /** "yyyy:MM:dd HH:mm:ss" */
        val dateTime: String = "",
        val exposureNs: Long? = null,
        val iso: Int? = null,
        val displayP3: Boolean = false,
        val location: Location? = null,
        /** Short form of the look (ImageDescription, ASCII; docs/09 §3.6); empty = none. */
        val description: String = "",
    )

    private fun short(tag: Int, v: Int) = TiffWriter.shorts(tag, v)
    private fun long(tag: Int, v: Long) = TiffWriter.longs(tag, v)

    private fun dms(v: Double): Array<Pair<Long, Long>> {
        val a = abs(v)
        val d = a.toLong()
        val m = ((a - d) * 60).toLong()
        val s = ((a - d - m / 60.0) * 3600 * 1000).roundToLong()
        return arrayOf(d to 1L, m to 1L, s to 1000L)
    }

    fun build(info: Info): ByteArray {
        val exif = buildList {
            info.exposureNs?.let { add(rationals(33434, it to 1_000_000_000L)) }
            info.iso?.let { add(short(34855, it)) }
            if (info.dateTime.isNotEmpty()) add(ascii(36867, info.dateTime))
            add(Entry(36864, 7, 4, "0232".toByteArray(Charsets.US_ASCII)))  // ExifVersion
            add(short(40961, if (info.displayP3) 0xFFFF else 1))  // ColorSpace: sRGB or "uncalibrated" (the ICC profile counts)
        }
        val gps = info.location?.let { l ->
            buildList {
                add(bytes(0, byteArrayOf(2, 3, 0, 0)))
                add(ascii(1, if (l.latitude >= 0) "N" else "S"))
                add(rationals(2, *dms(l.latitude)))
                add(ascii(3, if (l.longitude >= 0) "E" else "W"))
                add(rationals(4, *dms(l.longitude)))
                l.altitude?.let { alt ->
                    add(bytes(5, byteArrayOf(if (alt < 0) 1 else 0)))
                    add(rationals(6, (abs(alt) * 100).roundToLong() to 100L))
                }
            }
        }
        // IFD0 with pointers; sizes beforehand so that the offsets are right
        fun ifd0(exifOff: Long, gpsOff: Long) = buildList {
            if (info.description.isNotEmpty()) add(ascii(270, Xmp.ascii(info.description)))
            if (info.make.isNotEmpty()) add(ascii(271, info.make))
            if (info.model.isNotEmpty()) add(ascii(272, info.model))
            add(short(274, 1))  // upright
            add(ascii(305, "NLG"))
            if (info.dateTime.isNotEmpty()) add(ascii(306, info.dateTime))
            add(long(34665, exifOff))
            if (gps != null) add(long(34853, gpsOff))
        }
        val i0 = ifd0(0, 0)
        val exifOff = 8 + size(i0)
        val gpsOff = exifOff + size(exif)
        val tiff = ByteArrayOutputStream()
        tiff.write(TiffWriter.HEADER)
        tiff.write(ifd(ifd0(exifOff.toLong(), gpsOff.toLong()), 8))
        tiff.write(ifd(exif, exifOff))
        gps?.let { tiff.write(ifd(it, gpsOff)) }
        return "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0) + tiff.toByteArray()
    }

    /** Replaces the EXIF block (APP1 "Exif") of a JPEG, e.g. for a shared copy without location (09 §3.5). */
    fun replaceInJpeg(jpeg: ByteArray, exif: ByteArray): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "no JPEG" }
        val out = ByteArrayOutputStream()
        out.write(jpeg, 0, 2)
        var pos = 2
        var written = false
        fun app1() {
            out.write(0xFF)
            out.write(0xE1)
            out.write((exif.size + 2) shr 8)
            out.write((exif.size + 2) and 0xFF)
            out.write(exif)
            written = true
        }
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break  // image data: rest unchanged
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val isExif = marker == 0xE1 && len >= 8 && String(jpeg, pos + 4, 4, Charsets.US_ASCII) == "Exif"
            if (isExif) {
                if (!written) app1()
            } else {
                if (!written && marker != 0xE0) app1()  // after JFIF (APP0), before everything else
                out.write(jpeg, pos, len + 2)
            }
            pos += len + 2
        }
        if (!written) app1()
        out.write(jpeg, pos, jpeg.size - pos)
        return out.toByteArray()
    }
}
