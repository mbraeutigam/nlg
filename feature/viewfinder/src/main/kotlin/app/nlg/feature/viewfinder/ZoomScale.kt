package app.nlg.feature.viewfinder

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Scale of the zoom pill for swiping (docs/14 §2): logarithmic between [min] and [max] so that every doubling is equally
 * far. The whole width of the pill corresponds to [WINDOW_OCTAVES] doublings. Ticks every 0.1 up to 2×, above that every
 * 0.5; long ticks at the camera's [stops]. Near a step (±[SNAP] relative) the value snaps to it.
 */
internal class ZoomScale(val min: Float, val max: Float, val stops: List<Float>) {
    data class Tick(val value: Float, val major: Boolean)

    val ticks: List<Tick> = buildList {
        val values = sortedSetOf<Float>()
        var i = (min * 10f).roundToInt()
        while (i / 10f <= minOf(max, 2f) + 1e-4f) {
            if (i / 10f >= min - 1e-4f) values += i / 10f
            i++
        }
        var h = 5  // 2.5 · 2 …
        while (h / 2f <= max + 1e-4f) {
            if (h / 2f > 2f) values += h / 2f
            h++
        }
        values += stops.filter { it in min - 1e-4f..max + 1e-4f }
        for (v in values) add(Tick(v, stops.any { same(it, v) }))
    }

    /** Value after swiping by [dxFraction] of the pill width (positive = to the right = in), without snapping. */
    fun drag(value: Float, dxFraction: Float): Float =
        (value * 2f.pow(dxFraction * WINDOW_OCTAVES)).coerceIn(min, max)

    /** Snap to a step if [value] is at most [SNAP] relative off. */
    fun snap(value: Float): Float = stops.firstOrNull { abs(value / it - 1f) <= SNAP } ?: value

    /** Position of [value] on the scale in doublings relative to [center] (for drawing). */
    fun octaves(value: Float, center: Float): Float = (ln(value / center) / LN2).toFloat()

    /** Number of ticks up to and including [value]: if it changes while swiping, a light tick comes. */
    fun tickIndex(value: Float): Int = ticks.count { it.value <= value + 1e-4f }

    /** Distinct tick: a step crossed or hit, or an end of the range reached. */
    fun strong(before: Float, after: Float): Boolean {
        if (before == after) return false
        if (after == min || after == max) return true
        val lo = minOf(before, after)
        val hi = maxOf(before, after)
        return stops.any { (it > lo + 1e-4f && it < hi - 1e-4f) || (same(it, after) && !same(it, before)) }
    }

    companion object {
        const val WINDOW_OCTAVES = 2f
        const val SNAP = 0.03f
        private const val LN2 = 0.6931471805599453

        fun same(a: Float, b: Float) = abs(a - b) < 0.01f
    }
}
