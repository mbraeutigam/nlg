package app.nlg.core.camera

import kotlin.math.pow

/** Points (x0, y0, x1, y1, …) of the sRGB encoding as a camera contrast curve (TONEMAP_CURVE). */
internal object SrgbCurve {
    /**
     * [n] points at equal steps of the encoded value, not of the linear value: the camera interpolates linearly between
     * points, and sRGB is steep near black. With 64 points the decoded error stays below 1 % from 0.001 to 1.
     */
    fun points(n: Int): FloatArray {
        val pts = FloatArray(n * 2)
        for (i in 0 until n) {
            val y = i / (n - 1.0)
            pts[2 * i] = decode(y).toFloat()
            pts[2 * i + 1] = y.toFloat()
        }
        return pts
    }

    fun encode(x: Double): Double = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055

    fun decode(y: Double): Double = if (y <= 0.04045) y / 12.92 else ((y + 0.055) / 1.055).pow(2.4)
}
