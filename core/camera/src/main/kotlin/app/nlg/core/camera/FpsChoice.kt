package app.nlg.core.camera

/** Choice of the camera's frame rate range (without Android types, so that it is testable). */
object FpsChoice {
    /**
     * Range with upper bound ≤ fps, of those the highest upper bound and then the highest lower bound
     * (fixed range preferred, e.g. 15–15 before 7–15). If there is none, the smallest available one.
     * [dark]: for the same upper bound the lowest lower bound (e.g. 15–30 instead of 30–30), so that the exposure time
     * of the auto mode may become longer than one frame at [fps].
     */
    fun choose(ranges: List<Pair<Int, Int>>, fps: Int, dark: Boolean = false): Pair<Int, Int>? {
        if (ranges.isEmpty()) return null
        val fitting = ranges.filter { it.second <= fps }
        if (fitting.isEmpty()) return ranges.minWith(compareBy({ it.second }, { it.first }))
        if (dark) {
            val top = fitting.maxOf { it.second }
            return fitting.filter { it.second == top }.minBy { it.first }
        }
        return fitting.maxWith(compareBy({ it.second }, { it.first }))
    }

    /**
     * Dark with hysteresis: on if the auto mode exposes for a full frame duration at [fps] and sits at the analog
     * ISO maximum [maxAnalogIso] (more light would only be possible via time); off only once it falls below half the
     * frame duration or half the analog maximum. Without values the previous state [wasDark] stays.
     */
    fun dark(wasDark: Boolean, exposureNs: Long, iso: Int, maxAnalogIso: Int, fps: Int): Boolean {
        if (exposureNs <= 0 || iso <= 0 || maxAnalogIso <= 0 || fps <= 0) return wasDark
        val frameNs = 1e9 / fps
        return if (!wasDark) exposureNs >= DARK_ON * frameNs && iso >= ISO_ON * maxAnalogIso
        else exposureNs >= DARK_OFF * frameNs && iso >= ISO_OFF * maxAnalogIso
    }

    private const val DARK_ON = 0.9
    private const val ISO_ON = 0.95
    private const val DARK_OFF = 0.5
    private const val ISO_OFF = 0.5
}
