package app.nlg.feature.viewfinder

import android.os.SystemClock
import android.util.Log
import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.engine.NlgEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scene light from the camera's white balance and tracking of the film preview (docs/12 §9). Holds the estimate,
 * the last baked color temperature and the tracking (coroutine in [scope], main thread). The baking itself
 * belongs to the [ViewfinderController]: [rebake] rebakes the selection under its lock (false = the selection has changed
 * in the meantime), [afterRebake] then pre-bakes the neighbors in the carousel.
 */
internal class LightFollower(
    private val scope: CoroutineScope,
    private val selection: () -> FilmSelection?,
    private val lastPanMs: () -> Long,
    private val rebake: suspend (FilmSelection?) -> Boolean,
    private val afterRebake: () -> Unit,
) {
    // Estimate of the scene light; set in update, read by the first film choice and the tracking
    private val light = MutableStateFlow(LightFollow.Estimate())
    /** Estimated scene light in K (smoothed), null until the first estimate or without color matrices. */
    val sceneCct: Double? get() = light.value.mired?.let { 1e6 / it }
    /** Color temperature with which the current film preview is baked. */
    @Volatile var bakedCct: Double? = null
        private set
    // Time of the last baking (elapsedRealtime); as a flow so that the tracking decides again afterwards
    private val lastBakeMs = MutableStateFlow(0L)
    // First baking ran without a light measurement (camera estimate did not arrive within 800 ms)
    @Volatile var bakedWithoutLight = false
        private set
    private var job: Job? = null

    /** New estimate from the camera (camera thread): [neutral] is its white point, [settled] its AWB has settled. */
    fun update(cam: ViewfinderCamera, neutral: DoubleArray, settled: Boolean) {
        val t = cam.colorTags ?: return
        val cct = NlgEngine.sceneCct(t.cm1, t.cm2, t.cc1, t.cc2, t.illuminant1, t.illuminant2, neutral) ?: return
        light.update { it.next(1e6 / cct, settled) }
    }

    /** Different camera, different color matrices: the estimate starts anew. */
    fun forget() {
        light.update { it.copy(mired = null) }
    }

    /**
     * New camera session: the camera settles anew; an already baked film carries the light of the last session
     * and is tracked immediately with the first settled value.
     */
    fun newSession() {
        if (bakedCct != null) bakedWithoutLight = true
        light.update { it.newSession() }
    }

    /**
     * Before baking without a fixed light ([fixedCct] = false): first choice at start waits for the first light measurement
     * instead of baking with the default temperature and visibly jumping seconds later (the viewfinder stays black for
     * that long). Not settled: rather the camera's initial value than no measurement at all.
     */
    suspend fun awaitFirstLight(fixedCct: Boolean, cameraRunning: Boolean) {
        if (!fixedCct && !light.value.settled && cameraRunning) withTimeoutOrNull(FIRST_LIGHT_WAIT_MS) {
            light.first { it.settled }
        }
        // Not settled: rather the camera's initial value than no measurement at all; corrected right afterwards
        light.update { it.withFallback() }
    }

    /** The preview is baked with [cct]; [fixedCct] = light chosen as fixed instead of estimated. */
    fun baked(cct: Double, fixedCct: Boolean) {
        bakedCct = cct
        bakedWithoutLight = !fixedCct && !light.value.settled
        lastBakeMs.value = SystemClock.elapsedRealtime()
    }

    /**
     * In "Automatisch" (automatic) mode the preview follows the light: rebake when the estimate deviates more than 10 mired from the
     * baked color temperature, at most every 2 s (baking ≈ 0.1–0.3 s, with crossfade). It is decided
     * at every new estimate and after every baking ([LightFollow.step]); if the tracking must wait (minimum interval,
     * pan), it waits exactly that long and then decides anew.
     */
    fun start() {
        job?.cancel()
        job = scope.launch {
            // conflate: after a wait or a baking only the newest state counts
            combine(light, lastBakeMs) { _, _ -> }.conflate().collect { follow() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** One decision of the light tracking including waiting; reads the current state at every step. */
    private suspend fun follow() {
        while (true) {
            val sel = selection()
            val step = LightFollow.step(auto = sel != null && sel.cctK == null, bakedWithoutLight = bakedWithoutLight,
                light = light.value, bakedCct = bakedCct, now = SystemClock.elapsedRealtime(),
                lastBakeMs = lastBakeMs.value, lastPanMs = lastPanMs())
            when (step) {
                LightFollow.Step.None -> return
                LightFollow.Step.Matches -> { bakedWithoutLight = false; return }
                is LightFollow.Step.Wait -> delay(step.ms)
                LightFollow.Step.Rebake -> {
                    try {
                        // Pre-baked looks depend on the color temperature: after tracking, pre-bake the neighbors again for the new
                        // light, otherwise the next swipe has to bake first (docs/17 §4.3).
                        if (rebake(sel)) afterRebake()
                    } catch (e: CancellationException) {
                        // stop() on camera change or end of the viewfinder cancels a running baking; not an error
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "light follow failed", e)
                    }
                    return
                }
            }
        }
    }

    private companion object {
        const val TAG = "nlg.viewfinder"
        /** Start: wait at most this long for the first measurement of the scene light (docs/07). */
        const val FIRST_LIGHT_WAIT_MS = 800L
    }
}

/**
 * Decisions of the light tracking in the viewfinder (docs/12 §9) without Android and coroutines, so that they can be tested.
 * The viewfinder holds the state in a StateFlow ([Estimate]) and asks [step] at every change.
 */
internal object LightFollow {
    /** Deviation in mired from which to rebake. */
    const val STEP_MIRED = 10.0
    /** Minimum interval between two trackings. */
    const val MIN_INTERVAL_MS = 2_000L
    /** Rest after a pan before the light is tracked. */
    const val PAN_SETTLE_MS = 1_200L

    /**
     * Estimate of the scene light. [mired]: smoothed estimate, null until the first one or without color matrices; may come from
     * an earlier session. [settled]: [mired] comes from a settled white balance of the running
     * camera session. [unsettledMired]: last estimate before settling (only as a fallback for the first baking).
     */
    data class Estimate(val mired: Double? = null, val settled: Boolean = false, val unsettledMired: Double? = null) {
        /** State after a new estimate [m] from the camera. */
        fun next(m: Double, cameraSettled: Boolean): Estimate = when {
            // Before settling the camera reports its initial value; it must shape neither the baking nor the smoothing.
            // After that only settled values count (when panning the camera briefly searches anew).
            !cameraSettled -> if (settled) this else copy(unsettledMired = m)
            // The first settled value replaces the estimate (also that of an earlier session), afterwards smooth in mired
            settled -> copy(mired = mired?.let { 0.7 * it + 0.3 * m } ?: m)
            else -> copy(mired = m, settled = true)
        }

        /** New camera session: the camera settles anew; [mired] stays until the first settled value. */
        fun newSession() = copy(settled = false, unsettledMired = null)

        /** Without an estimate rather the camera's initial value than no measurement at all. */
        fun withFallback() = if (mired == null && unsettledMired != null) copy(mired = unsettledMired) else this
    }

    sealed interface Step {
        /** Nothing to do (fixed white balance, no film, no measurement yet or not settled yet). */
        data object None : Step
        /** Baked light matches the estimate; a baking without light measurement thus counts as done. */
        data object Matches : Step
        /** Rebake. */
        data object Rebake : Step
        /** Wait that long, then decide anew. */
        data class Wait(val ms: Long) : Step
    }

    /**
     * Next step. [auto]: a film is chosen and its light follows the scene (no fixed value).
     * [bakedWithoutLight]: last baked without a settled measurement (or new camera session).
     */
    fun step(auto: Boolean, bakedWithoutLight: Boolean, light: Estimate, bakedCct: Double?, now: Long, lastBakeMs: Long,
             lastPanMs: Long): Step {
        if (!auto) return Step.None
        if (bakedWithoutLight && !light.settled) return Step.None
        val mired = light.mired ?: return Step.None
        val baked = bakedCct ?: return Step.None
        if (kotlin.math.abs(mired - 1e6 / baked) < STEP_MIRED) return Step.Matches
        // Baked without a light measurement: rebake immediately with the first measurement, without the 2 s minimum interval and without
        // pan rest, so that the viewfinder does not stay on the default color temperature.
        if (bakedWithoutLight) return Step.Rebake
        // During a pan the light estimate jumps with the image content, and every new baking stops the
        // viewfinder briefly (film change in the engine). Track only after PAN_SETTLE_MS of rest.
        val wait = maxOf(lastBakeMs + MIN_INTERVAL_MS - now, lastPanMs + PAN_SETTLE_MS - now)
        return if (wait > 0) Step.Wait(wait) else Step.Rebake
    }
}
