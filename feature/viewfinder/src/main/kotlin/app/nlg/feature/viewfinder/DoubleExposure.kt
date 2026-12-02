package app.nlg.feature.viewfinder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.ZoomStops
import app.nlg.core.engine.ModuleInputs
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.ExposurePose

/**
 * Double exposure in the viewfinder (docs/26): chosen mode, weighting, partial exposures already captured and position of the
 * ghost image. Whether the mode currently applies (never in simple mode) is given by [count]; capture and film choice are controlled by
 * [ViewfinderController].
 */
internal class DoubleExposure(private val viewfinder: Viewfinder, private val count: () -> Int?) {
    /** Chosen number of exposures (2 or 3); null = off. Stays saved for Pro in simple mode. */
    var stored by mutableStateOf<Int?>(null)

    /** Weighting in EV: difference last − earlier exposure (−2 … +2); 0 = equally strong. */
    var balance by mutableStateOf(0f)
        private set

    /** Partial exposures of the current image already captured. */
    var done by mutableIntStateOf(0)

    /** Position of the ghost image in the viewfinder (screen, portrait; docs/26 §6); only with 2× and one earlier exposure. */
    var ghostPose by mutableStateOf(ExposurePose())
        private set

    /** Gestures currently move and rotate the ghost image instead of focus and zoom. */
    var poseEditing by mutableStateOf(false)

    /** Block of the mode for the selection; null = off. */
    fun module(): String? = when (count()) { 2 -> "doppel"; 3 -> "dreifach"; else -> null }

    /** Changing the position is possible: 2× and the first exposure is available. */
    val poseAvailable: Boolean get() = count() == 2 && done == 1

    fun changeGhostPose(p: ExposurePose) {
        ghostPose = p.copy(dx = p.dx.coerceIn(-0.5, 0.5), dy = p.dy.coerceIn(-0.5, 0.5))
        applyGhostPose()
    }

    /** Position back to the initial position (without passing it to the engine). */
    fun resetPose() {
        ghostPose = ExposurePose()
    }

    fun applyGhostPose() {
        val p = ghostPose.takeIf { poseAvailable } ?: ExposurePose()
        viewfinder.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_MATRIX,
            p.matrix().map { it.toFloat() }.toFloatArray())
        viewfinder.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_SHIFT,
            floatArrayOf(p.dx.toFloat(), p.dy.toFloat()))
    }

    /**
     * Position into the sensor's position for the recipe (rotation of the viewfinder, front camera, zoom); [cameraRunning] = false
     * computes without the zoom crop.
     */
    fun poseForRecipe(info: CameraCapabilities?, zoom: Float, cameraRunning: Boolean): ExposurePose? {
        if (!poseAvailable || ghostPose.isIdentity) return null
        info ?: return null
        val crop = if (cameraRunning) ZoomStops.crop(zoom, ZoomStops.moduleFor(zoom, info.moduleZoom.values)) else 1f
        val m = SensorMapping.of(info)
        return ghostPose.toRaw(m.rotation, m.mirror, crop.toDouble())
    }

    /** EV of the last and the earlier exposures ([evs]). */
    fun evs(): Pair<Double, Double>? = evs(count(), balance)

    fun applyBalance() {
        val e = evs()
        // null = evEach of the block (NaN in the engine)
        viewfinder.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_EV_LAST,
            floatArrayOf(e?.first?.toFloat() ?: Float.NaN))
        viewfinder.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_EV_OTHERS,
            floatArrayOf(e?.second?.toFloat() ?: Float.NaN))
    }

    fun changeBalance(ev: Float) {
        balance = ev.coerceIn(-2f, 2f)
        applyBalance()
    }

    /** Choose the mode (null = off, the weighting then goes to 0). */
    fun choose(n: Int?) {
        stored = n
        if (n == null) balance = 0f
        applyBalance()
    }

    /** Clear the ghost image, counter and position back (the caller discards the capture's partial exposures beforehand). */
    fun clear() {
        viewfinder.clearExposures()
        done = 0
        ghostPose = ExposurePose()
        applyGhostPose()
    }

    companion object {
        /** EV of the last and the earlier exposures with [n] exposures; on average −log2 n per exposure. */
        fun evs(n: Int?, balance: Float): Pair<Double, Double>? {
            n ?: return null
            val base = -kotlin.math.ln(n.toDouble()) / kotlin.math.ln(2.0)
            return (base + balance / 2.0) to (base - balance / 2.0)
        }
    }
}
