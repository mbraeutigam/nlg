package app.nlg.core.camera

/**
 * Exposure of a camera frame for the viewfinder's own exposure (docs/22 §6). The true exposure and the exposure
 * compensation are reported separately: The viewfinder divides the image by the true exposure, so a
 * change of the compensation (HDR underexposure) stays invisible.
 */
object ExposureReport {
    /** True exposure: time in s × ISO/100 × boost/100, without the exposure compensation. */
    fun exposure(timeNs: Long, iso: Int, boost: Int = 100): Double = timeNs * 1e-9 * iso / 100.0 * boost / 100.0

    /** Exposure compensation of the auto mode in EV (steps × step size); negative = darker. */
    fun compEv(steps: Int?, step: Double): Double = (steps ?: 0) * step
}
