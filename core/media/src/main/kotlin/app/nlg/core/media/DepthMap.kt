package app.nlg.core.media

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Depth map of a capture (docs/35 §5.2, user request 2026-11-08): relative depth for the developed image, stored
 * next to the DNG as `<name>.depth`. Later the darkroom uses it to compute bokeh (docs/35 K6).
 *
 * File: "NLGD", version (u16), width (u16), height (u16), kind (u8: 1 = relative inverse depth from the model),
 * then width × height values as float16 (little endian), row by row from the top; 1 = near, 0 = far.
 */
class DepthMap(val width: Int, val height: Int, val values: FloatArray, val kind: Int = KIND_MODEL) {
    init { require(values.size == width * height) }

    fun write(file: File) {
        val buf = ByteBuffer.allocate(11 + values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC).putShort(VERSION.toShort()).putShort(width.toShort()).putShort(height.toShort()).put(kind.toByte())
        for (v in values) buf.putShort(toHalf(v))
        file.writeBytesAtomic(buf.array())
    }

    companion object {
        const val KIND_MODEL = 1
        private const val VERSION = 1
        private val MAGIC = "NLGD".toByteArray()

        /** File of the depth map for a capture. */
        fun fileFor(dng: File) = File(dng.parentFile, dng.nameWithoutExtension + ".depth")

        fun read(file: File): DepthMap? = runCatching {
            val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also(buf::get)
            check(magic.contentEquals(MAGIC)) { "not a depth map" }
            check(buf.short.toInt() == VERSION)
            val w = buf.short.toInt() and 0xFFFF
            val h = buf.short.toInt() and 0xFFFF
            val kind = buf.get().toInt()
            DepthMap(w, h, FloatArray(w * h) { fromHalf(buf.short) }, kind)
        }.getOrNull()

        /** Floating point in IEEE 754 half precision (sufficient for values 0 … 1). */
        internal fun toHalf(f: Float): Short {
            val bits = java.lang.Float.floatToIntBits(f.coerceIn(0f, 1f))
            val sign = (bits ushr 16) and 0x8000
            val exp = ((bits ushr 23) and 0xFF) - 127 + 15
            val mant = bits and 0x7FFFFF
            return when {
                exp <= 0 -> sign.toShort()
                exp >= 31 -> (sign or 0x7C00).toShort()
                else -> (sign or (exp shl 10) or (mant ushr 13)).toShort()
            }
        }

        internal fun fromHalf(h: Short): Float {
            val v = h.toInt() and 0xFFFF
            val exp = (v ushr 10) and 0x1F
            val mant = v and 0x3FF
            if (exp == 0) return 0f
            return java.lang.Float.intBitsToFloat(((v and 0x8000) shl 16) or ((exp - 15 + 127) shl 23) or (mant shl 13))
        }
    }
}
