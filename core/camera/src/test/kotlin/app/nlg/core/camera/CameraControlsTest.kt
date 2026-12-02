package app.nlg.core.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Zoom levels and focus region (docs/14 §5). */
class CameraControlsTest {
    @Test
    fun ratioUsesFieldOfViewNotFocalLengthAlone() {
        val main = ZoomStops.Optic(6.9f, 9.8f)
        // Wide angle with smaller sensor: focal length alone would give 0.29×
        assertEquals(0.5f, ZoomStops.ratio(main, ZoomStops.Optic(2.0f, 5.68f)), 0.01f)
        assertEquals(5f, ZoomStops.ratio(main, ZoomStops.Optic(18f, 5.12f)), 0.05f)
    }

    @Test
    fun stopsFromModulesAndRange() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f), ZoomStops.stops(listOf(0.5f, 1f, 4.98f), 0.5f to 30f))
        // without values: only 1× and 2×
        assertEquals(listOf(1f, 2f), ZoomStops.stops(emptyList(), 1f to 8f))
        // Tele at 2.5×: no additional 2×
        assertEquals(listOf(1f, 2.5f), ZoomStops.stops(listOf(2.5f), 1f to 10f))
        // without zoom: only 1×
        assertEquals(listOf(1f), ZoomStops.stops(emptyList(), null))
    }

    @Test
    fun cropFollowsTheActiveModule() {
        val optical = listOf(0.5f, 5f)
        assertEquals(1f, ZoomStops.moduleFor(2.6f, optical))
        assertEquals(2.6f, ZoomStops.crop(2.6f, ZoomStops.moduleFor(2.6f, optical)), 1e-6f)
        assertEquals(5f, ZoomStops.moduleFor(7f, optical))
        assertEquals(1.4f, ZoomStops.crop(7f, 5f), 1e-6f)
        assertEquals(1f, ZoomStops.crop(0.5f, ZoomStops.moduleFor(0.5f, optical)), 1e-6f)
    }

    @Test
    fun viewPointToSensorForAllRotations() {
        // Point top right in the upright image
        assertEquals(0.9f to 0.1f, MeteringGeometry.viewToSensor(0.9f, 0.1f, 0, false))
        // Rear camera, sensor rotated 90°: top right in the image = bottom right on the sensor
        assertEquals(0.1f to 0.1f, round(MeteringGeometry.viewToSensor(0.9f, 0.1f, 90, false)))
        assertEquals(0.1f to 0.9f, round(MeteringGeometry.viewToSensor(0.9f, 0.1f, 180, false)))
        assertEquals(0.9f to 0.9f, round(MeteringGeometry.viewToSensor(0.9f, 0.1f, 270, false)))
        // Front camera (270°, mirrored): first mirror, then rotate back
        assertEquals(0.9f to 0.1f, round(MeteringGeometry.viewToSensor(0.9f, 0.1f, 270, true)))
        // There and back: rotation of the engine (x, y) → (1 − y, x) at 90°
        val (x, y) = MeteringGeometry.viewToSensor(0.3f, 0.8f, 90, false)
        assertEquals(0.3f to 0.8f, round(1f - y to x))
    }

    @Test
    fun sensorToViewIsTheInverse() {
        for (rot in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val (x, y) = MeteringGeometry.viewToSensor(0.3f, 0.8f, rot, mirror)
            assertEquals("$rot° mirrored=$mirror", 0.3f to 0.8f, round(MeteringGeometry.sensorToView(x, y, rot, mirror)))
        }
    }

    @Test
    fun faceRectangleToViewfinder() {
        // Face bottom right on a 4000 × 3000 sensor, 400 × 600 pixels
        val rect = intArrayOf(3000, 2000, 3400, 2600)
        val flat = MeteringGeometry.sensorRectToView(rect, 4000, 3000, 0, false)
        assertEquals(0.8f, flat.u, 1e-4f)
        assertEquals(0.7667f, flat.v, 1e-4f)
        assertEquals(0.1f, flat.width, 1e-4f)
        assertEquals(0.2f, flat.height, 1e-4f)
        // rotated 90°: width and height swap, point as sensorToView
        val turned = MeteringGeometry.sensorRectToView(rect, 4000, 3000, 90, false)
        assertEquals(round(MeteringGeometry.sensorToView(0.8f, 0.7667f, 90, false)), round(turned.u to turned.v))
        assertEquals(0.2f, turned.width, 1e-4f)
        assertEquals(0.1f, turned.height, 1e-4f)
        // Zoom as a crop 2×: center stays, distance to the center and size double
        val zoomed = MeteringGeometry.sensorRectToView(rect, 4000, 3000, 0, false, cropZoom = 2f)
        assertEquals(1.1f, zoomed.u, 1e-4f)  // outside the image
        assertEquals(0.2f, zoomed.width, 1e-4f)
        // There and back with region(): center of the region lands at the tapped point
        val r = MeteringGeometry.region(0.25f, 0.4f, 4000, 3000, cropZoom = 2f)
        val back = MeteringGeometry.sensorRectToView(r, 4000, 3000, 0, false, cropZoom = 2f)
        assertEquals(0.25f, back.u, 2e-3f)
        assertEquals(0.4f, back.v, 2e-3f)
    }

    @Test
    fun eyePointLikeTheFaceCenter() {
        // A point lands where a rectangle of size zero lands at this position (rotation, mirroring, zoom)
        for ((rot, mirror) in listOf(0 to false, 90 to false, 270 to true)) {
            for (zoom in listOf(1f, 2f)) {
                val p = MeteringGeometry.sensorPointToView(3000, 2000, 4000, 3000, rot, mirror, zoom)
                val box = MeteringGeometry.sensorRectToView(intArrayOf(3000, 2000, 3000, 2000), 4000, 3000, rot, mirror, zoom)
                assertEquals(round(box.u to box.v), round(p))
            }
        }
    }

    @Test
    fun regionAroundPointInsideActiveArray() {
        assertArrayEquals(intArrayOf(1820, 1320, 2180, 1680), MeteringGeometry.region(0.5f, 0.5f, 4000, 3000))
        // at the edge: rectangle stays entirely on the sensor
        assertArrayEquals(intArrayOf(0, 0, 360, 360), MeteringGeometry.region(0f, 0f, 4000, 3000))
        // Zoom as a crop: a point at the edge of the crop lies only half as far out at 2×
        assertArrayEquals(intArrayOf(2910, 1410, 3090, 1590), MeteringGeometry.region(1f, 0.5f, 4000, 3000, cropZoom = 2f))
        assertArrayEquals(intArrayOf(1000, 750, 3000, 2250), MeteringGeometry.cropRegion(4000, 3000, 2f))
    }

    private fun round(p: Pair<Float, Float>) =
        (Math.round(p.first * 1000) / 1000f) to (Math.round(p.second * 1000) / 1000f)
}
