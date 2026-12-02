package app.nlg.feature.viewfinder

import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.MeteringGeometry
import app.nlg.core.camera.ViewfinderCamera

/**
 * Position of the upright viewfinder image relative to the sensor: clockwise rotation at device rotation 0 (the app is fixed in
 * portrait) and mirroring of the front camera, as the engine shows it ([MeteringGeometry]).
 */
internal data class SensorMapping(val rotation: Int, val mirror: Boolean) {
    /** Point (u, v) in the viewfinder image, limited to 0 … 1 → point (x, y) on the sensor (0 … 1). */
    fun point(u: Float, v: Float): Pair<Float, Float> =
        MeteringGeometry.viewToSensor(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f), rotation, mirror)

    /** Rectangle in the viewfinder image (center, extent) → [x0, y0, x1, y1] in the sensor's orientation (camera buffer). */
    fun box(u: Float, v: Float, w: Float, h: Float): FloatArray {
        val a = point(u - w / 2, v - h / 2)
        val b = point(u + w / 2, v + h / 2)
        return floatArrayOf(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
    }

    companion object {
        fun of(info: CameraCapabilities) = SensorMapping(ViewfinderCamera.displayRotation(info, 0), info.facing == "front")
    }
}
