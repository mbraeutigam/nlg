package app.nlg.core.camera

/**
 * Grid for the viewfinder's camera calibration (docs/22 §6.1): mean linear RGB per cell from a raw frame, in
 * the same size and for the same image crop as the viewfinder's metering grid. Per cell only quads (2 × 2
 * sensor pixels) in steps of [STRIDE] are read; black level, white level and edge shading are already subtracted.
 * Pure computation without camera access.
 */
object RawCalibGrid {
    /** Half the spacing of the quads read, in sensor pixels (2·STRIDE per direction, so about every 16th quad). */
    const val STRIDE = 4
    /** From this fraction of the white level on, a quad counts as clipped. */
    const val CLIP = 0.95
    /** Cell discarded (NaN) if more than this fraction of the quads is clipped. */
    const val MAX_CLIPPED = 0.01

    /** Size of the metering grid from the size of the viewfinder buffer: at most 64 cells wide, same aspect ratio. */
    fun gridSize(bufferW: Int, bufferH: Int): Pair<Int, Int> {
        val gw = minOf(64, bufferW)
        val gh = Math.round(gw.toDouble() * bufferH / bufferW).toInt().coerceIn(1, bufferH)
        return gw to gh
    }

    /** Centered crop (x0, y0, x1, y1) of the raw in the aspect ratio of the viewfinder buffer, set to even values. */
    fun region(rawW: Int, rawH: Int, bufferW: Int, bufferH: Int): IntArray {
        val target = bufferW.toDouble() / bufferH
        var w = rawW
        var h = rawH
        if (rawW.toDouble() / rawH > target) w = (rawH * target).toInt() else h = (rawW / target).toInt()
        val x0 = ((rawW - w) / 2) and 1.inv()
        val y0 = ((rawH - h) / 2) and 1.inv()
        return intArrayOf(x0, y0, x0 + (w and 1.inv()), y0 + (h and 1.inv()))
    }

    /** Quad rows (even sensor row) that [compute] needs; only these are copied by the caller under the ring lock. */
    fun quadRows(region: IntArray, gh: Int): IntArray {
        val rows = ArrayList<Int>()
        val ch = (region[3] - region[1]) / gh
        for (cy in 0 until gh) {
            val top = region[1] + cy * ch
            var y = top + STRIDE
            while (y + 1 < top + ch) {
                rows.add(y and 1.inv())
                y += 2 * STRIDE
            }
        }
        return rows.distinct().toIntArray()
    }

    /**
     * Grid (gw × gh cells, each R, G, B linear, 0 … 1 at white level); NaN for discarded cells. [rows] contains for each
     * quad row y the sensor rows y and y + 1; [cfa] is SENSOR_INFO_COLOR_FILTER_ARRANGEMENT; [black] per
     * CFA position (order of the quad pixels); [shading] returns the gain of the lens shading map (channel,
     * u, v in the crop 0 … 1) or null.
     */
    fun compute(region: IntArray, gw: Int, gh: Int, rows: Map<Int, Pair<ShortArray, ShortArray>>, cfa: Int,
                black: FloatArray, white: Float, shading: ((Int, Double, Double) -> Float)?): FloatArray {
        val out = FloatArray(gw * gh * 3) { Float.NaN }
        // Color (0 R, 1 G, 2 B) per position in the quad (top left, top right, bottom left, bottom right)
        val colorAt = when (cfa) {
            0 -> intArrayOf(0, 1, 1, 2)
            1 -> intArrayOf(1, 0, 2, 1)
            2 -> intArrayOf(1, 2, 0, 1)
            3 -> intArrayOf(2, 1, 1, 0)
            else -> return out
        }
        // Channel of the lens shading map (R, Gr, Gb, B) per position in the quad
        val chanAt = when (cfa) {
            0 -> intArrayOf(0, 1, 2, 3)
            1 -> intArrayOf(1, 0, 3, 2)
            2 -> intArrayOf(1, 3, 0, 2)
            3 -> intArrayOf(3, 1, 2, 0)
            else -> return out
        }
        val cw = (region[2] - region[0]) / gw
        val ch = (region[3] - region[1]) / gh
        val regionW = (region[2] - region[0]).toDouble()
        val regionH = (region[3] - region[1]).toDouble()
        val gain = FloatArray(4)
        val sum = DoubleArray(3)  // scratch sums, reused for every quad (about 200,000 per grid at 12 MP)
        for (cy in 0 until gh) for (cx in 0 until gw) {
            val left = region[0] + cx * cw
            val top = region[1] + cy * ch
            val u = (left + cw / 2.0 - region[0]) / regionW
            val v = (top + ch / 2.0 - region[1]) / regionH
            for (p in 0 until 4) gain[p] = shading?.invoke(chanAt[p], u, v) ?: 1f
            var r = 0.0
            var g = 0.0
            var b = 0.0
            var n = 0
            var clipped = 0
            var y = top + STRIDE
            while (y + 1 < top + ch) {
                val pair = rows[y and 1.inv()]
                if (pair != null) {
                    var x = (left + STRIDE) and 1.inv()
                    while (x + 1 < left + cw) {
                        var clip = false
                        sum.fill(0.0)
                        for (p in 0 until 4) {
                            val row = if (p < 2) pair.first else pair.second
                            val raw = row[x + (p and 1)].toInt() and 0xFFFF
                            val value = (raw - black[p]) / (white - black[p])
                            if (value >= CLIP) clip = true
                            sum[colorAt[p]] += value * gain[p]
                        }
                        if (clip) clipped++
                        r += sum[0]
                        g += sum[1] * 0.5  // two green pixels per quad: mean
                        b += sum[2]
                        n++
                        x += 2 * STRIDE
                    }
                }
                y += 2 * STRIDE
            }
            if (n == 0 || clipped > MAX_CLIPPED * n) continue
            val i = (cy * gw + cx) * 3
            out[i] = (r / n).toFloat()
            out[i + 1] = (g / n).toFloat()
            out[i + 2] = (b / n).toFloat()
        }
        return out
    }
}
