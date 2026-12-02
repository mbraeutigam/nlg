package app.nlg.core.camera

import android.Manifest
import android.hardware.HardwareBuffer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CameraOnDeviceTest {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun probeFindsCamerasAndWritesReport() {
        val probe = CameraProbe(context)
        val cameras = probe.cameras()
        assertTrue("no camera found", cameras.isNotEmpty())
        val report = JSONObject(probe.reportJson(cameras))
        assertEquals(cameras.size, report.getJSONArray("cameras").length())
        assertTrue(report.getString("tier") in setOf("A", "B", "C"))
    }

    @Test
    fun viewfinderStreamDeliversGpuBuffers() = runBlocking {
        val back = CameraProbe(context).cameras().first()
        val frames = AtomicInteger()
        val usageOk = AtomicInteger()
        val cam = ViewfinderCamera(context, back, onFrame = { buffer, _ ->
            frames.incrementAndGet()
            if (buffer.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE != 0L) usageOk.incrementAndGet()
        })
        try {
            cam.start()
            var waited = 0
            while (frames.get() < 20 && waited < 10_000) {
                delay(100)
                waited += 100
            }
        } finally {
            cam.close()
        }
        assertTrue("only ${frames.get()} frames in 10 s", frames.get() >= 20)
        assertEquals("buffer without GPU usage", frames.get(), usageOk.get())
    }
}
