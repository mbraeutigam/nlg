package app.nlg.core.media

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pose of an earlier exposure (docs/26 §6): offset in fractions of the long image side, rotation clockwise
 * (y down), mirroring about the vertical axis; about the image center. Mapping p = M (q − center) + center + offset
 * with M = rotation · mirroring.
 */
data class ExposurePose(val dx: Double = 0.0, val dy: Double = 0.0, val rotDeg: Double = 0.0, val mirror: Boolean = false) {

    val isIdentity: Boolean get() = dx == 0.0 && dy == 0.0 && rotDeg == 0.0 && !mirror

    /** M row by row (a, b, c, d). */
    fun matrix(): DoubleArray {
        val r = Math.toRadians(rotDeg)
        val m = if (mirror) -1.0 else 1.0
        return doubleArrayOf(cos(r) * m, -sin(r), sin(r) * m, cos(r))
    }

    /**
     * From the viewfinder image (portrait of the screen) to the pose of the sensor (raw): The viewfinder shows the camera image rotated by
     * [displayRotation] degrees and, for the front camera, mirrored ([frontMirror]); it shows the centered
     * crop 1/[crop] of the raw (zoom). The offset thereby becomes smaller, rotation and mirroring adapt.
     */
    fun toRaw(displayRotation: Int, frontMirror: Boolean, crop: Double): ExposurePose {
        if (isIdentity) return this
        val rr = rot(displayRotation.toDouble()).let { if (frontMirror) mul(doubleArrayOf(-1.0, 0.0, 0.0, 1.0), it) else it }
        val inv = invert(rr)
        val m = mul(inv, mul(matrix(), rr))
        val t = apply(inv, dx, dy)
        return fromMatrix(m, t[0] / crop, t[1] / crop)
    }

    fun toRecipe(file: String, ev: Double?, shutterS: Double? = null, source: String = RecipeExposure.CAMERA) =
        RecipeExposure(file, ev, dx, dy, rotDeg, mirror, shutterS, source)

    companion object {
        fun of(e: RecipeExposure) = ExposurePose(e.dx, e.dy, e.rotDeg, e.mirror)

        private fun rot(deg: Double): DoubleArray {
            val r = Math.toRadians(deg)
            return doubleArrayOf(cos(r), -sin(r), sin(r), cos(r))
        }

        private fun mul(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
            a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
            a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3])

        private fun invert(a: DoubleArray): DoubleArray {
            val det = a[0] * a[3] - a[1] * a[2]
            return doubleArrayOf(a[3] / det, -a[1] / det, -a[2] / det, a[0] / det)
        }

        private fun apply(a: DoubleArray, x: Double, y: Double) = doubleArrayOf(a[0] * x + a[1] * y, a[2] * x + a[3] * y)

        /** The parameters from a matrix of rotation (and mirroring). */
        internal fun fromMatrix(m: DoubleArray, dx: Double, dy: Double): ExposurePose {
            val mirror = m[0] * m[3] - m[1] * m[2] < 0
            // without mirroring [[c, −s], [s, c]]; with mirroring [[−c, −s], [−s, c]]
            val deg = if (mirror) Math.toDegrees(atan2(-m[2], -m[0])) else Math.toDegrees(atan2(m[2], m[0]))
            fun clean(v: Double) = if (kotlin.math.abs(v) < 1e-9) 0.0 else v
            return ExposurePose(clean(dx), clean(dy), clean(((deg % 360) + 540) % 360 - 180), mirror)
        }

        /** Length of the offset (for tests and display). */
        fun shift(p: ExposurePose) = hypot(p.dx, p.dy)
    }
}
