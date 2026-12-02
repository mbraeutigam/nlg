package app.nlg.feature.viewfinder

import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.LensInfo
import app.nlg.core.camera.MeteringGeometry
import app.nlg.core.camera.PixelSize
import app.nlg.core.camera.SensorInfo
import app.nlg.core.camera.ViewfinderCamera
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SensorMappingTest {
    private fun cam(facing: String, sensorOrientation: Int) = CameraCapabilities(
        id = "0", facing = facing, hardwareLevel = "FULL", capabilities = emptySet(), rawSizes = emptyList(),
        rawMinFrameDurationNs = null, privateSizes = emptyList(), yuvSizes = emptyList(), sensorOrientation = sensorOrientation,
        physicalCameraIds = emptyList(),
        sensor = SensorInfo(PixelSize(4000, 3000), null, "RGGB", 1023, null, null, null, true, true, emptyList()),
        lens = LensInfo(listOf(6.8f), listOf(1.7f), true, true, 10f),
    )

    private val rotations = listOf(0, 90, 180, 270)
    private val facings = listOf("back", "front")

    @Test
    fun ofUsesDisplayRotationAndFrontMirror() {
        for (rot in rotations) for (facing in facings) {
            val info = cam(facing, rot)
            val m = SensorMapping.of(info)
            assertEquals("$facing $rot°", ViewfinderCamera.displayRotation(info, 0), m.rotation)
            assertEquals("$facing $rot°", facing == "front", m.mirror)
        }
    }

    /** Expected sensor points for (0.9 | 0.1) per rotation, without and with mirroring. */
    @Test
    fun pointForAllRotationsBackAndFront() {
        val expected = mapOf(
            (0 to false) to (0.9f to 0.1f), (90 to false) to (0.1f to 0.1f),
            (180 to false) to (0.1f to 0.9f), (270 to false) to (0.9f to 0.9f),
            (0 to true) to (0.1f to 0.1f), (90 to true) to (0.1f to 0.9f),
            (180 to true) to (0.9f to 0.9f), (270 to true) to (0.9f to 0.1f),
        )
        for ((key, want) in expected) {
            val (rot, mirror) = key
            val got = SensorMapping(rot, mirror).point(0.9f, 0.1f)
            assertEquals("$rot° gespiegelt=$mirror x", want.first, got.first, 1e-6f)
            assertEquals("$rot° gespiegelt=$mirror y", want.second, got.second, 1e-6f)
        }
    }

    @Test
    fun pointClampsToView() {
        for (rot in rotations) for (mirror in listOf(false, true)) {
            val m = SensorMapping(rot, mirror)
            assertEquals(MeteringGeometry.viewToSensor(1f, 0f, rot, mirror), m.point(1.4f, -0.3f))
        }
    }

    @Test
    fun boxIsOrderedAndMatchesCorners() {
        for (rot in rotations) for (mirror in listOf(false, true)) {
            val m = SensorMapping(rot, mirror)
            val box = m.box(0.3f, 0.6f, 0.2f, 0.4f)
            val a = MeteringGeometry.viewToSensor(0.2f, 0.4f, rot, mirror)
            val b = MeteringGeometry.viewToSensor(0.4f, 0.8f, rot, mirror)
            val want = floatArrayOf(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
            assertArrayEquals("$rot° gespiegelt=$mirror", want, box, 1e-6f)
            assertEquals(true, box[0] <= box[2] && box[1] <= box[3])
        }
    }

    @Test
    fun boxClampsAtEdges() {
        val box = SensorMapping(0, false).box(0.05f, 0.95f, 0.2f, 0.2f)
        assertArrayEquals(floatArrayOf(0f, 0.85f, 0.15f, 1f), box, 1e-6f)
    }
}
