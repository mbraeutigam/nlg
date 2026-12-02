package app.nlg.core.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calibration grid from the raw ([RawCalibGrid]). */
class RawCalibGridTest {
    /** Color (0 R, 1 G, 2 B) per quad position for SENSOR_INFO_COLOR_FILTER_ARRANGEMENT 0 … 3. */
    private val colorAt = mapOf(
        0 to intArrayOf(0, 1, 1, 2),  // RGGB
        1 to intArrayOf(1, 0, 2, 1),  // GRBG
        2 to intArrayOf(1, 2, 0, 1),  // GBRG
        3 to intArrayOf(2, 1, 1, 0),  // BGGR
    )

    /** Rows for [region] (width [w]) with a uniform scene: raw value [rgb] per color at its CFA position. */
    private fun uniformRows(region: IntArray, gh: Int, w: Int, cfa: Int, rgb: IntArray): Map<Int, Pair<ShortArray, ShortArray>> {
        val c = colorAt.getValue(cfa)
        return RawCalibGrid.quadRows(region, gh).associateWith {
            ShortArray(w) { x -> rgb[c[x and 1]].toShort() } to ShortArray(w) { x -> rgb[c[2 + (x and 1)]].toShort() }
        }
    }

    @Test
    fun gridSizeKeepsAspectAtMost64Wide() {
        assertEquals(64 to 48, RawCalibGrid.gridSize(1280, 960))
        assertEquals(64 to 36, RawCalibGrid.gridSize(1920, 1080))
        assertEquals(32 to 24, RawCalibGrid.gridSize(32, 24))
    }

    @Test
    fun regionIsCenteredEvenCropInBufferAspect() {
        assertArrayEquals(intArrayOf(0, 500, 4000, 2500), RawCalibGrid.region(4000, 3000, 200, 100))  // raw taller
        assertArrayEquals(intArrayOf(1000, 0, 3000, 1000), RawCalibGrid.region(4000, 1000, 200, 100))  // raw wider
        assertArrayEquals(intArrayOf(500, 0, 3500, 3000), RawCalibGrid.region(4002, 3001, 100, 100))  // odd sizes
    }

    @Test
    fun quadRowsAreEvenAndInsideCells() {
        assertArrayEquals(intArrayOf(4, 12, 20, 28), RawCalibGrid.quadRows(intArrayOf(0, 0, 64, 32), 2))
        RawCalibGrid.quadRows(intArrayOf(0, 100, 640, 580), 48).forEach { y ->
            assertEquals(0, y and 1)
            assertTrue(y >= 100 && y + 1 < 580)
        }
    }

    @Test
    fun knownRgbForEveryCfa() {
        val region = intArrayOf(0, 0, 32, 16)
        for (cfa in 0..3) {
            val rows = uniformRows(region, 1, 32, cfa, intArrayOf(200, 400, 600))
            val grid = RawCalibGrid.compute(region, 2, 1, rows, cfa, FloatArray(4), 1000f, null)
            assertEquals(6, grid.size)
            for (cell in 0 until 2) {
                assertEquals("cfa $cfa R", 0.2f, grid[cell * 3], 1e-6f)
                assertEquals("cfa $cfa G", 0.4f, grid[cell * 3 + 1], 1e-6f)
                assertEquals("cfa $cfa B", 0.6f, grid[cell * 3 + 2], 1e-6f)
            }
        }
    }

    @Test
    fun blackLevelAndShadingApplied() {
        val region = intArrayOf(0, 0, 16, 16)
        val rows = uniformRows(region, 1, 16, 0, intArrayOf(200, 400, 600))
        val grid = RawCalibGrid.compute(region, 1, 1, rows, 0, FloatArray(4) { 100f }, 1100f) { _, _, _ -> 2f }
        assertEquals(0.2f, grid[0], 1e-6f)  // (200 − 100) / 1000 × 2
        assertEquals(0.6f, grid[1], 1e-6f)
        assertEquals(1.0f, grid[2], 1e-6f)
    }

    @Test
    fun clippedCellAndUnknownCfaAreNaN() {
        val region = intArrayOf(0, 0, 16, 16)
        val clipped = RawCalibGrid.compute(region, 1, 1, uniformRows(region, 1, 16, 0, intArrayOf(990, 400, 600)), 0,
            FloatArray(4), 1000f, null)
        assertTrue(clipped.all { it.isNaN() })
        val rgb = RawCalibGrid.compute(region, 1, 1, uniformRows(region, 1, 16, 0, intArrayOf(200, 400, 600)), 4,
            FloatArray(4), 1000f, null)
        assertTrue(rgb.all { it.isNaN() })
    }
}
