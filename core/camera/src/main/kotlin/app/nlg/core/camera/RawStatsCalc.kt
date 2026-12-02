package app.nlg.core.camera

import kotlin.math.pow

/**
 * Statistics of a raw frame (docs/16 §4) on every 4th quad per direction (≈ 1/16 of the quads). Separate from the image: The
 * camera thread only copies the necessary rows ([sampledRows]), computation happens on a background thread
 * (docs/38 §13, on the Pixel 20–70 ms per statistics pass on the camera thread).
 */
object RawStatsCalc {
    const val BINS = 128  // ⅛ EV over 16 stops
    const val STOPS = 16.0

    /**
     * Upper bound of the lowest histogram bin (2^(1/8 − 16)). A `low` below it is not measured:
     * the darkest point is at or below the black level.
     */
    val LOW_FLOOR: Double = 2.0.pow(1.0 / 8.0 - STOPS)

    /** First row of each row pair that [compute] reads (every 4th quad vertically). */
    fun sampledRows(height: Int): List<Int> = (0 until height / 2 step 4).map { 2 * it }

    /**
     * [pairs]: for each quad row pair read, the two raw rows (width [width]). All at the actual exposure
     * of the frame, with the applied compensation (as [HdrPolicy] expects it: appliedEv backs out there): fraction
     * with the brightest channel above 90 % of the white level, 0.1 % and 99.9 % quantile and median of the quad mean
     * (histogram in log2, ⅛ EV) and 99.9 % quantile of the brightest channel (peak).
     */
    fun compute(pairs: List<Pair<ShortArray, ShortArray>>, width: Int, blackLevel: Int, whiteLevel: Int): RawStats {
        val range = (whiteLevel - blackLevel).toDouble().coerceAtLeast(1.0)
        val bins = IntArray(BINS)
        val peakBins = IntArray(BINS)  // brightest channel per quad
        var clipped = 0
        var count = 0
        for ((row0, row1) in pairs) {
            for (qx in 0 until width / 2 step 4) {
                val x = 2 * qx
                val a = ((row0[x].toInt() and 0xFFFF) - blackLevel) / range
                val b = ((row0[x + 1].toInt() and 0xFFFF) - blackLevel) / range
                val c = ((row1[x].toInt() and 0xFFFF) - blackLevel) / range
                val d = ((row1[x + 1].toInt() and 0xFFFF) - blackLevel) / range
                val top = maxOf(maxOf(a, b), maxOf(c, d))
                if (top > 0.9) clipped++
                peakBins[if (top <= 0.0) 0 else ((kotlin.math.log2(top) + STOPS) * 8.0).toInt().coerceIn(0, BINS - 1)]++
                val m = (a + b + c + d) / 4.0
                val bin = if (m <= 0.0) 0 else ((kotlin.math.log2(m) + STOPS) * 8.0).toInt().coerceIn(0, BINS - 1)
                bins[bin]++
                count++
            }
        }
        fun quantile(q: Double, h: IntArray = bins): Double {
            val target = q * count
            var acc = 0
            for (i in h.indices) {
                acc += h[i]
                if (acc >= target) return 2.0.pow((i + 0.5) / 8.0 - STOPS)
            }
            return 1.0
        }
        return RawStats(if (count > 0) clipped.toDouble() / count else 0.0, quantile(0.001), quantile(0.999),
            quantile(0.5), quantile(0.999, peakBins))
    }
}
