package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class TierClassifierTest {
    private fun cam(
        caps: Set<String>,
        raw: List<PixelSize> = listOf(PixelSize(4000, 3000)),
        rawDurationNs: Long? = 33_333_333,
        facing: String = "back",
        private: List<PixelSize> = emptyList(),
        active: PixelSize? = PixelSize(4000, 3000),
    ) = CameraCapabilities(
        id = "0", facing = facing, hardwareLevel = "FULL", capabilities = caps, rawSizes = raw,
        rawMinFrameDurationNs = rawDurationNs, privateSizes = private, yuvSizes = emptyList(), sensorOrientation = 90,
        physicalCameraIds = emptyList(),
        sensor = SensorInfo(active, null, "RGGB", 1023, null, null, null, true, true, emptyList()),
        lens = LensInfo(listOf(6.8f), listOf(1.7f), true, true, 10f),
    )

    @Test
    fun rawManualBurstFastEnoughIsTierA() {
        assertEquals(Tier.A, TierClassifier.classify(cam(setOf("RAW", "MANUAL_SENSOR", "BURST_CAPTURE"))))
    }

    @Test
    fun slowRawBurstIsTierB() {
        val c = cam(setOf("RAW", "MANUAL_SENSOR", "BURST_CAPTURE"), rawDurationNs = 200_000_000)  // 5 fps
        assertEquals(Tier.B, TierClassifier.classify(c))
    }

    @Test
    fun rawWithoutManualIsTierB() {
        assertEquals(Tier.B, TierClassifier.classify(cam(setOf("RAW"))))
    }

    @Test
    fun noRawIsTierC() {
        assertEquals(Tier.C, TierClassifier.classify(cam(setOf("MANUAL_SENSOR"), raw = emptyList())))
        assertEquals(Tier.C, TierClassifier.classify(cam(setOf("RAW"), raw = emptyList())))
    }

    @Test
    fun deviceTierUsesBestBackCamera() {
        val back = cam(setOf("RAW", "MANUAL_SENSOR", "BURST_CAPTURE"))
        val front = cam(emptySet(), raw = emptyList(), facing = "front")
        assertEquals(Tier.A, TierClassifier.deviceTier(listOf(front, back)))
        assertEquals(Tier.C, TierClassifier.deviceTier(listOf(front)))
    }

    @Test
    fun previewSizePrefersSensorAspectWithinLimit() {
        val sizes = listOf(PixelSize(4000, 3000), PixelSize(1920, 1080), PixelSize(1440, 1080), PixelSize(640, 480))
        assertEquals(PixelSize(1440, 1080), TierClassifier.previewSize(cam(emptySet(), private = sizes)))
    }

    @Test
    fun displayRotationForBackAndFront() {
        val back = cam(emptySet())
        assertEquals(90, ViewfinderCamera.displayRotation(back, 0))
        assertEquals(0, ViewfinderCamera.displayRotation(back, 90))
        val front = cam(emptySet(), facing = "front").copy(sensorOrientation = 270)
        assertEquals(270, ViewfinderCamera.displayRotation(front, 0))
    }
}
