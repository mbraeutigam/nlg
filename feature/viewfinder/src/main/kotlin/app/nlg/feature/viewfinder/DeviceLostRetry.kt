package app.nlg.feature.viewfinder

/**
 * Rebuilds of the viewfinder after a lost Vulkan device (docs/49 VF-02): at most one per [INTERVAL_MS], so a driver
 * that loses every new device does not rebuild on every frame. Pure logic; the time comes from outside.
 */
internal class DeviceLostRetry(private val intervalMs: Long = INTERVAL_MS) {
    private var last = Long.MIN_VALUE

    /** Reserves the next rebuild and returns how long to wait for it (0 = now). */
    fun reserve(nowMs: Long): Long {
        val at = if (last == Long.MIN_VALUE) nowMs else maxOf(nowMs, last + intervalMs)
        last = at
        return at - nowMs
    }

    companion object {
        const val INTERVAL_MS = 5_000L
    }
}
