package app.nlg.core.camera

import kotlin.math.abs
import kotlin.math.roundToInt

/** Zoom levels of a camera (docs/14 §4.1): optical levels from the modules, otherwise 1× and 2×. */
object ZoomStops {
    /** Focal length and sensor width of a module; the image field depends on both. */
    data class Optic(val focalMm: Float, val sensorWidthMm: Float)

    /** Image field of [module] relative to the main camera [main] (tele > 1, wide angle < 1). */
    fun ratio(main: Optic, module: Optic): Float =
        (module.focalMm / module.sensorWidthMm) / (main.focalMm / main.sensorWidthMm)

    /**
     * Levels for the zoom pill: the smallest ratio of the range (wide angle), 1×, the optical levels above it
     * and 2× if no level lies between 1.5× and 3×. All within [range], rounded to one decimal place.
     */
    fun stops(optical: Collection<Float>, range: Pair<Float, Float>?): List<Float> {
        val lo = range?.first ?: 1f
        val hi = range?.second ?: 1f
        fun round1(v: Float) = (v * 10f).roundToInt() / 10f
        val out = sortedSetOf(1f)
        if (lo < 0.95f) out += round1(lo)
        for (o in optical) if (o > 1.05f && o <= hi + 0.01f) out += round1(o)
        if (hi >= 2f && out.none { it in 1.5f..3f }) out += 2f
        return out.filter { it >= round1(lo) - 0.01f && it <= hi + 0.01f }
    }

    /** Level of the module that delivers an image at [ratio]: the largest optical level ≤ [ratio] (at least the smallest). */
    fun moduleFor(ratio: Float, optical: Collection<Float>): Float {
        val all = (optical + 1f).distinct().sorted()
        return all.lastOrNull { it <= ratio + 0.01f } ?: all.first()
    }

    /** Crop that development applies to the raw of [module] so that it shows [ratio] (≥ 1). */
    fun crop(ratio: Float, module: Float): Float = maxOf(1f, ratio / module)

    /** Same level (for displaying the active level). */
    fun same(a: Float, b: Float): Boolean = abs(a - b) < 0.05f
}

/**
 * Focus and metering region (docs/14 §4.1): tapped point in the upright viewfinder image → rectangle on the sensor
 * (coordinates of the active area). The viewfinder shows the whole sensor image, rotated by [rotation] clockwise and,
 * for the front camera, then mirrored horizontally (like the engine, transform.h).
 */
object MeteringGeometry {
    /** Point (u, v) in the upright image (0 … 1) → point (x, y) on the sensor (0 … 1). */
    fun viewToSensor(u: Float, v: Float, rotation: Int, mirror: Boolean): Pair<Float, Float> {
        val uu = if (mirror) 1f - u else u
        return when (((rotation % 360) + 360) % 360) {
            90 -> v to 1f - uu
            180 -> 1f - uu to 1f - v
            270 -> 1f - v to uu
            else -> uu to v
        }
    }

    /**
     * Rectangle [left, top, right, bottom] in pixels of the active area [width] × [height] around the sensor point (x, y),
     * edge length [share] of the shorter side. [cropZoom] > 1 if the zoom runs as a crop (SCALER_CROP_REGION):
     * then the point lies in the centered crop. With CONTROL_ZOOM_RATIO the coordinates already apply in the zoomed
     * image field (cropZoom = 1).
     */
    fun region(x: Float, y: Float, width: Int, height: Int, cropZoom: Float = 1f, share: Float = 0.12f): IntArray {
        val z = maxOf(1f, cropZoom)
        val cx = (0.5f + (x - 0.5f) / z) * width
        val cy = (0.5f + (y - 0.5f) / z) * height
        val half = minOf(width, height) * share / z / 2f
        val l = (cx - half).coerceIn(0f, width - 2 * half)
        val t = (cy - half).coerceIn(0f, height - 2 * half)
        return intArrayOf(l.roundToInt(), t.roundToInt(), (l + 2 * half).roundToInt(), (t + 2 * half).roundToInt())
    }

    /** Inverse of [viewToSensor]: sensor point (x, y) (0 … 1) → point (u, v) in the upright viewfinder image. */
    fun sensorToView(x: Float, y: Float, rotation: Int, mirror: Boolean): Pair<Float, Float> {
        val (uu, v) = when (((rotation % 360) + 360) % 360) {
            90 -> 1f - y to x
            180 -> 1f - x to 1f - y
            270 -> y to 1f - x
            else -> x to y
        }
        return (if (mirror) 1f - uu else uu) to v
    }

    /** Rectangle in the viewfinder image: center (u, v) and extent as a fraction of width and height (all 0 … 1). */
    data class ViewBox(val u: Float, val v: Float, val width: Float, val height: Float)

    /**
     * Rectangle [left, top, right, bottom] on the sensor (pixels of the active area [width] × [height], like faces
     * from STATISTICS_FACES) → position in the viewfinder (docs/18 §3.1). Inverse of [region]: [cropZoom] > 1 if the zoom
     * runs as a crop; then the viewfinder shows only the center of the sensor.
     */
    fun sensorRectToView(rect: IntArray, width: Int, height: Int, rotation: Int, mirror: Boolean, cropZoom: Float = 1f): ViewBox {
        val z = maxOf(1f, cropZoom)
        fun inX(px: Float) = 0.5f + (px / width - 0.5f) * z
        fun inY(py: Float) = 0.5f + (py / height - 0.5f) * z
        val cx = inX((rect[0] + rect[2]) / 2f)
        val cy = inY((rect[1] + rect[3]) / 2f)
        val w = (rect[2] - rect[0]).toFloat() / width * z
        val h = (rect[3] - rect[1]).toFloat() / height * z
        val (u, v) = sensorToView(cx, cy, rotation, mirror)
        val quarter = ((rotation % 180) + 180) % 180 == 90
        return if (quarter) ViewBox(u, v, h, w) else ViewBox(u, v, w, h)
    }

    /** Point on the sensor (pixels of the active area, e.g. eye from STATISTICS_FACES) → position in the viewfinder, like [sensorRectToView]. */
    fun sensorPointToView(px: Int, py: Int, width: Int, height: Int, rotation: Int, mirror: Boolean, cropZoom: Float = 1f): Pair<Float, Float> {
        val z = maxOf(1f, cropZoom)
        return sensorToView(0.5f + (px.toFloat() / width - 0.5f) * z, 0.5f + (py.toFloat() / height - 0.5f) * z, rotation, mirror)
    }

    /** Centered crop for zoom via SCALER_CROP_REGION (devices without CONTROL_ZOOM_RATIO). */
    fun cropRegion(width: Int, height: Int, zoom: Float): IntArray {
        val z = maxOf(1f, zoom)
        val w = (width / z).roundToInt()
        val h = (height / z).roundToInt()
        return intArrayOf((width - w) / 2, (height - h) / 2, (width - w) / 2 + w, (height - h) / 2 + h)
    }
}
