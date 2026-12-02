package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** Posture of the phone → orientation of the photo (held sideways = landscape). */
class DeviceOrientationTest {
    private fun cam(facing: String, sensor: Int) = CameraCapabilities(
        id = "0", facing = facing, hardwareLevel = "FULL", capabilities = emptySet(), rawSizes = emptyList(),
        rawMinFrameDurationNs = null, privateSizes = emptyList(), yuvSizes = emptyList(), sensorOrientation = sensor,
        physicalCameraIds = emptyList(),
        sensor = SensorInfo(PixelSize(4000, 3000), null, "RGGB", 1023, null, null, null, true, true, emptyList()),
        lens = LensInfo(listOf(6.8f), listOf(1.7f), true, true, 10f),
    )

    @Test
    fun snapsToQuartersWithHysteresis() {
        assertEquals(0, DeviceOrientation.snap(10, 0))
        assertEquals(90, DeviceOrientation.snap(95, 0))
        // just above the diagonal: stays at the previous level
        assertEquals(0, DeviceOrientation.snap(50, 0))
        assertEquals(90, DeviceOrientation.snap(40, 90))
        assertEquals(270, DeviceOrientation.snap(280, 0))
        assertEquals(0, DeviceOrientation.snap(350, 0))
        assertEquals(180, DeviceOrientation.snap(185, 270))
    }

    @Test
    fun backCameraFollowsTheHolding() {
        val back = cam("back", 90)  // typical rear camera
        assertEquals(6, DeviceOrientation.exif(back, 0))    // upright: as before
        assertEquals(3, DeviceOrientation.exif(back, 90))   // left side up: 180°
        assertEquals(1, DeviceOrientation.exif(back, 270))  // right side up: sensor is already correct
        assertEquals(8, DeviceOrientation.exif(back, 180))
    }

    @Test
    fun frontCameraTurnsTheOtherWay() {
        val front = cam("front", 270)  // typical front camera
        assertEquals(8, DeviceOrientation.exif(front, 0))
        assertEquals(3, DeviceOrientation.exif(front, 90))
        assertEquals(1, DeviceOrientation.exif(front, 270))
    }

    @Test
    fun portraitIsUnchanged() {
        // Upright gives the same as the previous calculation via displayRotation
        for (c in listOf(cam("back", 90), cam("back", 270), cam("front", 270), cam("front", 90))) {
            val old = when (ViewfinderCamera.displayRotation(c, 0)) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
            assertEquals(old, DeviceOrientation.exif(c, 0))
        }
    }
}
