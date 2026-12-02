package app.nlg.feature.viewfinder

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.camera.HdrMethod
import app.nlg.core.camera.HdrPlan
import app.nlg.core.camera.HdrPolicy
import app.nlg.core.camera.HdrSetting
import app.nlg.core.camera.RawStats
import app.nlg.core.camera.UnderFloor
import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.engine.Viewfinder
import app.nlg.core.settings.HdrMode
import kotlin.math.abs
import kotlin.math.max

/** What [HdrPlanner] needs from the camera; own interface so that planning is testable without Camera2. */
internal interface HdrCamera {
    val ringPaused: Boolean
    val zslActive: Boolean
    val canBracket: Boolean
    val canCaptureRaw: Boolean
    val rawStats: RawStats?
    val noiseProfile: Pair<Double, Double>?
    val hdrStatsFresh: Boolean
    val appliedCompensationEv: Double
    val exposureCompensationEv: Double
    fun setExposureCompensation(ev: Double)
}

/** What [HdrPlanner] needs from the viewfinder (need for brightening, measured value for the log). */
internal interface HdrMeter {
    val liftNeedEv: Double
    val meter: Double?
}

/** [ViewfinderCamera] as [HdrCamera]. */
private class CameraHdr(private val c: ViewfinderCamera) : HdrCamera {
    override val ringPaused get() = c.ringPaused
    override val zslActive get() = c.zslActive
    override val canBracket get() = c.canBracket
    override val canCaptureRaw get() = c.canCaptureRaw
    override val rawStats get() = c.rawStats
    override val noiseProfile get() = c.noiseProfile
    override val hdrStatsFresh get() = c.hdrStatsFresh
    override val appliedCompensationEv get() = c.appliedCompensationEv
    override val exposureCompensationEv get() = c.exposureCompensationEv
    override fun setExposureCompensation(ev: Double) = c.setExposureCompensation(ev)
}

/**
 * HDR planning in the viewfinder (docs/16): every 0.5 s picks the method for the next capture, with the series sets the
 * underexposure on the camera (M1, with smoothing and hysteresis) and estimates the night weight. Runs in the beat of
 * [ViewfinderController] on the main thread; [onEvChanged] reports a new underexposure (set the film controls anew).
 */
internal class HdrPlanner(
    private val viewfinder: HdrMeter,
    private val onEvChanged: () -> Unit,
    /** Whether debug messages are written (default: Log.isLoggable). JVM tests switch it off, there android.util.Log is missing. */
    private val debugLog: () -> Boolean = { Log.isLoggable(TAG, Log.DEBUG) },
) {
    constructor(viewfinder: Viewfinder, onEvChanged: () -> Unit) : this(object : HdrMeter {
        override val liftNeedEv get() = viewfinder.liftNeedEv
        override val meter get() = viewfinder.meter
    }, onEvChanged)

    /** Chosen HDR method for the next capture, renewed every 0.5 s (display in the header). */
    var plan by mutableStateOf(HdrPlan(HdrMethod.SINGLE))
        private set
    /** Night weight 0 … 1 of the scene (in tenths), for the hint with HDR switched off. */
    var night by mutableStateOf(0.0)
        private set
    /** M1: underexposure currently set on the camera (the viewfinder compensates for it). */
    @Volatile var evApplied = 0.0
        private set
    /** Brightening of dark scenes currently set on the camera (HdrPolicy.brightEv, only without underexposure). */
    @Volatile var brightApplied = 0.0
        private set
    private var changedMs = 0L
    private var shaking = false  // device moving (with hysteresis, docs/16 §4.2)
    // Change of the HDR method with smoothing (docs/16 §4.2): desired method and since when
    private var wanted: HdrMethod? = null
    private var wantedSince = 0L
    private var lowerSince = 0L  // since when less underexposure is desired (0 = not)
    private var raisedMs = Long.MIN_VALUE / 2  // last increase of the underexposure (HdrPolicy.limitDown)
    private val underFloor = UnderFloor()  // lower limit after a decrease that wore off again
    private var brightLoweredMs = Long.MIN_VALUE / 2  // last decrease of the brightening (HdrPolicy.settleBright)
    private var underMs = Long.MIN_VALUE / 2  // last time with HDR underexposure
    private var nightLowSince = 0L  // since when the running night series should end (0 = not)
    private var meterLogMs = 0L

    /** New camera session: the camera starts without correction. */
    fun resetEv() {
        evApplied = 0.0
        underFloor.reset()
        brightApplied = 0.0
    }

    /**
     * HDR modes that camera [cam] really executes (selection in the header, docs/16 §4.1): series needs the
     * raw ring buffer, highlight frames and exposure bracket fixed times per request. Without raw only "Aus" (off).
     */
    fun modes(cam: ViewfinderCamera?): List<HdrMode> {
        cam ?: return listOf(HdrMode.AUTO, HdrMode.OFF)
        if (!cam.canCaptureRaw) return listOf(HdrMode.OFF)
        return listOfNotNull(HdrMode.AUTO, HdrMode.SERIES.takeIf { cam.zslActive },
            HdrMode.SERIES_HIGHLIGHTS.takeIf { cam.zslActive && cam.canBracket }, HdrMode.BRACKET.takeIf { cam.canBracket },
            HdrMode.OFF)
    }

    /** One step in the beat: [hdr] applies to the next capture, [motion] is the mean rotation rate in rad/s. */
    fun update(now: Long, cam: ViewfinderCamera, hdr: HdrMode, motion: Double, nightOverride: Double?) =
        update(now, CameraHdr(cam), hdr, motion, nightOverride)

    /** As above, with the camera behind [HdrCamera] (tests). */
    fun update(now: Long, cam: HdrCamera, hdr: HdrMode, motion: Double, nightOverride: Double?) {
        val setting = runCatching { HdrSetting.valueOf(hdr.name) }.getOrDefault(HdrSetting.AUTO)
        if (cam.ringPaused) return  // capture running: method and correction stay
        shaking = HdrPolicy.shaking(motion, shaking)
        // Convert statistics back to the measured effect of the correction, not to the requested one (AppliedComp):
        // if the AE does not follow 1:1, the automatic would otherwise misjudge the need and oscillate
        val effective = -cam.appliedCompensationEv
        var chosen = HdrPolicy.choose(setting, ring = cam.zslActive, manual = cam.canBracket, raw = cam.canCaptureRaw,
            stats = cam.rawStats, motion = motion, shaken = shaking, appliedEv = effective, current = plan.method,
            noise = cam.noiseProfile)
        // Switch automatically between series, highlight series and exposure bracket only when the new method
        // has been desired for SWITCH_MS; until then the previous one stays (the series with its underexposure)
        val auto = setOf(HdrMethod.SERIES, HdrMethod.SERIES_HIGHLIGHTS, HdrMethod.BRACKET)
        if (setting == HdrSetting.AUTO && chosen.method != plan.method && chosen.method in auto && plan.method in auto) {
            if (wanted != chosen.method) {
                wanted = chosen.method
                wantedSince = now
            }
            if (now - wantedSince < HdrPolicy.SWITCH_MS) {
                chosen = if (plan.method == HdrMethod.SERIES) {
                    val k = HdrPolicy.underEv(cam.rawStats, effective, cam.noiseProfile)
                    HdrPlan(HdrMethod.SERIES, k, HdrPolicy.framesFor(k))
                } else plan
            }
        } else wanted = null
        // Underexposure with hysteresis (docs/16 §4.2) and changed at most every second: no pumping of the viewfinder
        var k = if (chosen.method == HdrMethod.SERIES) HdrPolicy.settle(chosen.underEv, evApplied) else 0.0
        // After an increase do not decrease for a while, then in small steps (against oscillation)
        if (chosen.method == HdrMethod.SERIES) k = HdrPolicy.limitDown(k, evApplied, now - raisedMs, shaking)
        // not below a level whose undershoot just wore off again (against oscillation with a still device)
        if (chosen.method == HdrMethod.SERIES) k = underFloor.apply(k, now, shaking)
        // Less underexposure only when it has been desired for SWITCH_MS (single frames, brief shaking);
        // more immediately, so that the highlights are protected
        if (chosen.method == HdrMethod.SERIES && k < evApplied) {
            if (lowerSince == 0L) lowerSince = now
            if (now - lowerSince < HdrPolicy.SWITCH_MS) k = evApplied
        } else lowerSince = 0L
        // After a change of the correction decide again only when the AE has settled and a statistic
        // with the new correction is available (docs/16 §4.2); otherwise k oscillates
        if (chosen.method == HdrMethod.SERIES && !cam.hdrStatsFresh) k = evApplied
        // Night (night weight as in the denoising): series with trailing frames
        val nightNow = nightOverride ?: HdrPolicy.nightWeight(cam.rawStats, cam.noiseProfile)
        val nightRounded = Math.round(nightNow * 10.0) / 10.0  // in tenths: the display does not jump on every frame
        if (nightRounded != night) night = nightRounded
        val nightWas = setting == HdrSetting.OFF && plan.method == HdrMethod.SERIES
        var nightPlan = HdrPolicy.nightSeries(setting, cam.zslActive, cam.canCaptureRaw, nightNow, was = nightWas)
        // A running night series ends only when the night weight has been too small for SWITCH_MS: when panning over
        // a lamp the median briefly jumped by a factor of three, and the display switched for half a second
        if (nightWas && nightPlan == null && cam.zslActive && cam.canCaptureRaw) {
            if (nightLowSince == 0L) nightLowSince = now
            if (now - nightLowSince < HdrPolicy.SWITCH_MS) nightPlan = plan.copy(trailing = HdrPolicy.trailingFor(nightNow))
        } else nightLowSince = 0L
        val next = nightPlan
            ?: if (chosen.method == HdrMethod.SERIES)
                chosen.copy(underEv = k, frames = HdrPolicy.framesFor(k), trailing = HdrPolicy.trailingFor(nightNow, k)) else chosen
        // Brightening of dark scenes via the camera instead of only in the viewfinder (docs/22 §6): only without underexposure and only
        // with single image and series (highlight series and exposure bracket compute with fixed distances to the reference exposure)
        // and only REBOUND_MS after the last underexposure (otherwise the just protected highlights burn out again)
        if (evApplied > 0.0) underMs = now
        val brightAllowed = k == 0.0 && next.method in setOf(HdrMethod.SINGLE, HdrMethod.SERIES) &&
            now - underMs >= HdrPolicy.REBOUND_MS
        val stats = cam.rawStats
        var b = 0.0
        if (brightAllowed && stats == null) b = brightApplied  // briefly no statistics: brightening stays
        if (brightAllowed && stats != null) {
            val applied = cam.appliedCompensationEv
            b = HdrPolicy.settleBright(HdrPolicy.brightEv(viewfinder.liftNeedEv, stats, applied), brightApplied,
                HdrPolicy.brightRoomEv(stats, applied), now - brightLoweredMs)
            // more only with a statistic after the last change (as with the underexposure)
            if (b > brightApplied && !cam.hdrStatsFresh) b = brightApplied
        }
        val evChanged = abs(k - evApplied) > 1e-6
        if ((evChanged || abs(b - brightApplied) > 1e-6) && now - changedMs >= HOLD_MS) {
            cam.setExposureCompensation(if (k > 0.0) -k else b)
            val set = cam.exposureCompensationEv
            if (-set > evApplied) raisedMs = now
            underFloor.changed(evApplied, max(-set, 0.0), now)
            evApplied = max(-set, 0.0) + 0.0  // + 0.0: no −0.0
            if (max(set, 0.0) < brightApplied) brightLoweredMs = now
            brightApplied = max(set, 0.0) + 0.0
            changedMs = now
            if (evChanged) onEvChanged()
        }
        if (now - meterLogMs >= 1_000L && debugLog()) {
            meterLogMs = now
            Log.d(TAG, "Messwert ${viewfinder.meter}, Korrektur ${cam.exposureCompensationEv}, " +
                "Wirkung ${"%.2f".format(cam.appliedCompensationEv)}, Bedarf ${"%.2f".format(viewfinder.liftNeedEv)}")
        }
        if (next != plan) {
            if (debugLog()) Log.d(TAG, "HDR $next, Stats ${cam.rawStats}, Drehrate ${"%.2f".format(motion)}, " +
                "Korrektur ${cam.exposureCompensationEv}")
            plan = next
        }
    }

    private companion object {
        const val TAG = "nlg.viewfinder"
        /** Minimum interval between two changes of the HDR underexposure in the viewfinder, so that it does not jump with every measurement. */
        const val HOLD_MS = 1_000L
    }
}
