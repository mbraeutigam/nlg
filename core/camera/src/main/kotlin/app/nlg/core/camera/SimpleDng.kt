package app.nlg.core.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.media.Image
import android.os.Build
import android.util.Rational
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal DNG (1.4, uncompressed, one IFD with strips) for when DngCreator fails on missing capture data.
 * Contains exactly what the raw stage needs (lab/nlglab/sources/raw.py): raw image, color pattern, black and
 * white level, color matrices with reference illuminant, neutral color, orientation. Layout as raw.write_dng in the lab.
 */
object SimpleDng {

    fun write(file: File, image: Image, ch: CameraCharacteristics, result: CaptureResult, orientation: Int) {
        val w = image.width
        val h = image.height
        val plane = image.planes[0]
        val tags = mutableListOf<Tag>()
        tags += Tag.longs(254, 0)
        tags += Tag.longs(256, w.toLong())
        tags += Tag.longs(257, h.toLong())
        tags += Tag.shorts(258, 16)
        tags += Tag.shorts(259, 1)
        tags += Tag.shorts(262, 32803)
        tags += Tag.longs(273, 0)  // strip offset, set while writing
        tags += Tag.ascii(271, Build.MANUFACTURER)
        tags += Tag.ascii(272, Build.MODEL)
        tags += Tag.shorts(274, orientation)
        tags += Tag.shorts(277, 1)
        tags += Tag.longs(278, h.toLong())
        tags += Tag.longs(279, (w * h * 2).toLong())
        tags += Tag.shorts(284, 1)
        tags += Tag.shorts(33421, 2, 2)
        tags += Tag.bytes(33422, cfaPattern(ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: 0))
        tags += Tag.bytes(50706, byteArrayOf(1, 4, 0, 0))
        tags += Tag.shorts(50713, 2, 2)
        tags += Tag.rationals(50714, blackLevels(ch, result).map { Rational((it * 100).toInt(), 100) })
        val white = result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
        tags += Tag.longs(50717, white.toLong())
        ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.let { tags += Tag.srationals(50721, matrix(it)) }
        ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.let { tags += Tag.srationals(50722, matrix(it)) }
        ch.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)?.let { tags += Tag.srationals(50723, matrix(it)) }
        ch.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)?.let { tags += Tag.srationals(50724, matrix(it)) }
        result.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.let { tags += Tag.rationals(50728, it.toList()) }
        ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.let { tags += Tag.shorts(50778, it) }
        ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()?.let { tags += Tag.shorts(50779, it) }
        ch.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)?.let { tags += Tag.srationals(50964, matrix(it)) }
        ch.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)?.let { tags += Tag.srationals(50965, matrix(it)) }
        file.parentFile?.mkdirs()
        // Stream the pixels row by row: the whole image on the heap (several times) ran out of memory on large sensors
        val src = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val row = ByteArray(w * 2)
        val rowOut = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN)
        java.io.BufferedOutputStream(java.io.FileOutputStream(file), 1 shl 16).use { out ->
            out.write(header(tags.sortedBy { it.code }))
            for (y in 0 until h) {
                val base = y * plane.rowStride
                if (plane.pixelStride == 2) {
                    src.position(base)
                    src.get(row, 0, row.size)
                } else {
                    for (x in 0 until w) rowOut.putShort(2 * x, src.getShort(base + x * plane.pixelStride))
                }
                out.write(row)
            }
        }
    }

    /** Camera2 arrangement → DNG CFAPattern (0 R, 1 G, 2 B). */
    fun cfaPattern(arrangement: Int): ByteArray = when (arrangement) {
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> byteArrayOf(1, 0, 2, 1)
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> byteArrayOf(1, 2, 0, 1)
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> byteArrayOf(2, 1, 1, 0)
        else -> byteArrayOf(0, 1, 1, 2)  // RGGB
    }

    private fun blackLevels(ch: CameraCharacteristics, result: CaptureResult): List<Float> {
        result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.takeIf { it.size == 4 }?.let { return it.toList() }
        val p = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN) ?: return listOf(0f, 0f, 0f, 0f)
        // Order row by row like BlackLevelRepeatDim 2×2
        return listOf(p.getOffsetForIndex(0, 0), p.getOffsetForIndex(1, 0), p.getOffsetForIndex(0, 1), p.getOffsetForIndex(1, 1))
            .map { it.toFloat() }
    }

    private fun matrix(t: ColorSpaceTransform): List<Rational> =
        (0 until 9).map { t.getElement(it % 3, it / 3) }

    // --- Write TIFF ----------------------------------------------------------------------------------------------

    class Tag(val code: Int, val type: Int, val count: Int, val payload: ByteArray) {
        companion object {
            private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
            fun shorts(code: Int, vararg v: Int) = Tag(code, 3, v.size, le(2 * v.size).apply { v.forEach { putShort(it.toShort()) } }.array())
            fun longs(code: Int, vararg v: Long) = Tag(code, 4, v.size, le(4 * v.size).apply { v.forEach { putInt(it.toInt()) } }.array())
            fun bytes(code: Int, v: ByteArray) = Tag(code, 1, v.size, v)
            fun ascii(code: Int, s: String) = (s.toByteArray(Charsets.US_ASCII) + 0).let { Tag(code, 2, it.size, it) }
            fun rationals(code: Int, v: List<Rational>) =
                Tag(code, 5, v.size, le(8 * v.size).apply { v.forEach { putInt(it.numerator); putInt(it.denominator) } }.array())
            fun srationals(code: Int, v: List<Rational>) =
                Tag(code, 10, v.size, le(8 * v.size).apply { v.forEach { putInt(it.numerator); putInt(it.denominator) } }.array())
        }
    }

    /** Complete DNG: [header] followed by [pixels] (16 bit little endian, row by row). */
    fun encode(tags: List<Tag>, pixels: ByteArray): ByteArray = header(tags) + pixels

    /** TIFF header, IFD and tag data up to the pixels; the strip offset (tag 273) points directly behind it. */
    fun header(tags: List<Tag>): ByteArray {
        val header = 8
        val ifdSize = 2 + 12 * tags.size + 4
        val extra = ByteArrayOutputStream()
        val extraBase = header + ifdSize
        val ifd = ByteBuffer.allocate(ifdSize).order(ByteOrder.LITTLE_ENDIAN)
        ifd.putShort(tags.size.toShort())
        var stripPos = -1
        for (t in tags) {
            ifd.putShort(t.code.toShort()).putShort(t.type.toShort()).putInt(t.count)
            if (t.payload.size <= 4) {
                if (t.code == 273) stripPos = ifd.position()
                ifd.put(t.payload.copyOf(4))
            } else {
                ifd.putInt(extraBase + extra.size())
                extra.write(t.payload)
                if (t.payload.size % 2 == 1) extra.write(0)
            }
        }
        ifd.putInt(0)
        val pixelOffset = extraBase + extra.size()
        if (stripPos >= 0) ifd.putInt(stripPos, pixelOffset)
        val out = ByteArrayOutputStream(pixelOffset)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put('I'.code.toByte()).put('I'.code.toByte())
            .putShort(42).putInt(header).array())
        out.write(ifd.array())
        out.write(extra.toByteArray())
        return out.toByteArray()
    }
}
