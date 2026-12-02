package app.nlg.core.camera

/**
 * Posture of the phone for the orientation of the photo. The app itself stays in portrait, but the photo has to
 * follow the posture: held sideways → landscape. Degrees like `OrientationEventListener`: 0 upright, 90 left side up,
 * 180 upside down, 270 right side up.
 */
object DeviceOrientation {
    /**
     * Round the raw angle [degrees] (0 … 359) to 0/90/180/270. Against flutter around the diagonal: the current level
     * [current] stays as long as the angle is less than 45° + [hysteresis] away from it.
     */
    fun snap(degrees: Int, current: Int, hysteresis: Int = 15): Int {
        val d = ((degrees % 360) + 360) % 360
        val fromCurrent = minOf(abs(d - current), 360 - abs(d - current))
        if (fromCurrent < 45 + hysteresis) return current
        return ((d + 45) / 90 % 4) * 90
    }

    /**
     * EXIF orientation of the photo (1, 6, 3, 8) from the mounting position of the sensor and posture [orientation] (as above).
     * Rear camera: sensor + posture, front camera: sensor − posture (Camera2 guide for JPEG rotation).
     */
    fun exif(camera: CameraCapabilities, orientation: Int): Int {
        val rotation = if (camera.facing == "front") (camera.sensorOrientation - orientation + 360) % 360
        else (camera.sensorOrientation + orientation) % 360
        return when (rotation) {
            90 -> 6   // ORIENTATION_ROTATE_90
            180 -> 3  // ORIENTATION_ROTATE_180
            270 -> 8  // ORIENTATION_ROTATE_270
            else -> 1
        }
    }

    private fun abs(x: Int) = if (x < 0) -x else x
}
