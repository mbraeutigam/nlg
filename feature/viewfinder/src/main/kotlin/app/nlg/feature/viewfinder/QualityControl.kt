package app.nlg.feature.viewfinder

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.util.Log
import app.nlg.core.engine.Viewfinder
import app.nlg.core.settings.PreviewMode

/**
 * Quality, frame rate and thermals of the viewfinder (docs/07 §9, 08 §6): quality tier by late frames and
 * heat, frame rate by user interaction, ADPF hints. The beat (every 0.5 s) is set by [ViewfinderController]; this class
 * only decides and reports what has changed.
 */
internal class QualityControl(private val context: Context) {
    private val governor = QualityGovernor()
    private val idle = IdleRate()
    private val window = FrameWindow()
    var fps = 30
        private set
    @Volatile var thermal = QualityGovernor.Thermal.NONE
        private set
    private val power = context.getSystemService(PowerManager::class.java)
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        thermal = when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> QualityGovernor.Thermal.SEVERE
            status >= PowerManager.THERMAL_STATUS_MODERATE -> QualityGovernor.Thermal.MODERATE
            else -> QualityGovernor.Thermal.NONE
        }
    }
    // PerformanceHintManager.Session (API 31+): set and closed on the main thread, used per frame on the preview thread
    private val hints = LockedSlot<Any> { if (Build.VERSION.SDK_INT >= 31) (it as? PerformanceHintManager.Session)?.close() }
    /** Thread for which the hint session is or will be created (preview thread of the running camera). */
    val hintThreads = HintThreads()

    /** Live preview (09 §4.1): quality tier or off (neutral viewfinder image, film only in the photo). */
    @Volatile var previewMode: PreviewMode = PreviewMode.BALANCED

    /** Current quality tier by the setting "Live-Vorschau" (live preview) (09 §4.1). */
    val tier: QualityTier get() = previewTier(previewMode, governor.tier, thermal)

    /** HQ preview in the viewfinder (09 §4.1); off takes precedence over the tier, see [PreviewEffects]. */
    @Volatile var hqPreview: Boolean = app.nlg.core.settings.AppSettings().hqPreview

    /** What the viewfinder computes: tier by "Live-Vorschau" (live preview) and regulation, shortened by [hqPreview]. */
    val effects: PreviewEffects get() = PreviewEffects.of(tier, hqPreview)

    /** User interaction (touch, controls, motion): full frame rate again. */
    fun activity(nowMs: Long) = idle.activity(nowMs)

    /** Subscribe to thermal reports of the system (as long as the viewfinder regulates). */
    fun listenThermal() {
        if (thermalListening) return
        power?.addThermalStatusListener(thermalListener)
        thermalListening = power != null
    }

    // Unregistering without registration throws (IllegalArgumentException); this made closing the viewfinder crash (2026-11-24)
    private var thermalListening = false

    /** New frame rate after interaction; null = unchanged. Afterwards [updateHintTarget]. */
    fun nextFps(nowMs: Long): Int? {
        val wanted = idle.fps(nowMs)
        if (wanted == fps) return null
        fps = wanted
        return wanted
    }

    /** New statistics of the viewfinder; true = the quality tier has changed (set film and surface anew). */
    fun evaluate(nowMs: Long, stats: Viewfinder.Stats): Boolean {
        if (!stats.filmActive || stats.frames < 5) return false
        val headroom = if (Build.VERSION.SDK_INT >= 30) power?.getThermalHeadroom(10)?.takeIf { !it.isNaN() } else null
        val (lateShare, busy) = window.next(stats.frames, stats.lateFrames, stats.developActive, stats.developStarted)
        val t = governor.update(nowMs, lateShare, headroom, thermal, busy, hqPreview) ?: return false
        Log.i(TAG, "Quality tier $t (frame ${"%.1f".format(stats.meanMs)} ms, late ${"%.0f".format(lateShare * 100)} %, " +
            "headroom $headroom, $thermal)")
        return true
    }

    // --- ADPF: report target time per frame, the system chooses the beat (08 §6, measure 5) ------------------------
    // Every ViewfinderCamera has its own threads; after a camera change or new surface the old session belongs to a
    // terminated thread. Hence a new session per camera (setThreads exists only from API 34, minSdk is 29).
    /** Create a hint session for [threadId]; a session for another thread is closed beforehand. */
    fun startHints(threadId: Int) {
        if (Build.VERSION.SDK_INT < 31 || threadId == 0) return
        closeHints()
        val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return
        hints.set(runCatching { manager.createHintSession(intArrayOf(threadId), targetNs()) }.getOrNull())
    }

    /** Camera ends: close the session, the next camera creates a new one with its thread. */
    fun stopHints() {
        closeHints()
        hintThreads.reset()
    }

    private fun closeHints() = hints.set(null)

    // Target below the frame interval: the reported work waits for the GPU, and a target equal to the interval lets
    // the system clock down until a small delay misses the next camera frame
    private fun targetNs(): Long = 1_000_000_000L * HINT_TARGET_SHARE / 100 / fps

    fun updateHintTarget() {
        if (Build.VERSION.SDK_INT >= 31)
            hints.use { (it as? PerformanceHintManager.Session)?.updateTargetWorkDuration(targetNs()) }
    }

    fun reportWork(durationNs: Long) {
        if (Build.VERSION.SDK_INT >= 31) hints.use { (it as? PerformanceHintManager.Session)?.reportActualWorkDuration(durationNs) }
    }

    /** Unsubscribe from thermal reports and close the hint session (viewfinder ends). */
    fun release() {
        if (thermalListening) power?.removeThermalStatusListener(thermalListener)
        thermalListening = false
        stopHints()
    }

    private companion object {
        const val TAG = "nlg.viewfinder"
        const val HINT_TARGET_SHARE = 80  // % of the frame interval as ADPF target
    }
}

/** Quality tier by the setting "Live-Vorschau" (live preview) (09 §4.1), the regulation's tier and the heat. Pure logic. */
internal fun previewTier(mode: PreviewMode, governed: QualityTier, thermal: QualityGovernor.Thermal): QualityTier = when (mode) {
    PreviewMode.MAX -> if (thermal == QualityGovernor.Thermal.SEVERE) QualityTier.L3 else QualityTier.L0
    PreviewMode.SAVER -> maxOf(governed, QualityTier.L2)
    else -> governed
}

/**
 * For which thread the ADPF session applies. [request] comes per frame from the camera's preview thread and is only
 * true if no session has yet been created or requested for this thread; [reset] at the end of the camera. Pure
 * logic without Android.
 */
internal class HintThreads {
    private var wanted = 0

    @Synchronized fun request(threadId: Int): Boolean {
        if (threadId == 0 || threadId == wanted) return false
        wanted = threadId
        return true
    }

    @Synchronized fun reset() {
        wanted = 0
    }
}

/**
 * One object that one thread replaces and closes while another thread uses it: [set] closes the old object and [use]
 * runs under the same lock, so no thread uses a closed object. Pure logic without Android.
 */
internal class LockedSlot<T : Any>(private val close: (T) -> Unit) {
    private var value: T? = null

    @Synchronized fun set(new: T?) {
        value?.let(close)
        value = new
    }

    @Synchronized fun use(block: (T) -> Unit) {
        value?.let(block)
    }
}

/**
 * Counters between two looks at the viewfinder's statistics: share of late frames since the last look and whether
 * a photo development is running or has run since. Pure logic without Android.
 */
internal class FrameWindow {
    private var lastFrames = 0L
    private var lastLate = 0L
    private var lastDevelopStarted = -1L

    /**
     * [frames], [lateFrames], [developStarted]: counters since start; [developActive]: running developments. Returns the
     * share of late frames (late: more than 1.5 camera intervals since the previous frame, docs/38 §13) and
     * "busy" (then do not change tier).
     */
    fun next(frames: Long, lateFrames: Long, developActive: Int, developStarted: Long): Pair<Double, Boolean> {
        val newFrames = frames - lastFrames
        val lateShare = if (newFrames > 0) (lateFrames - lastLate).toDouble() / newFrames else 0.0
        lastFrames = frames
        lastLate = lateFrames
        val busy = developActive > 0 || (lastDevelopStarted >= 0 && developStarted != lastDevelopStarted)
        lastDevelopStarted = developStarted
        return lateShare to busy
    }
}
