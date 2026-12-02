package app.nlg

import android.Manifest
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Check on the device (docs/21), only on call (`-e probe maxres`): does the camera let a third-party app capture raw at full
 * sensor resolution (SENSOR_PIXEL_MODE = MAXIMUM_RESOLUTION)? Writes the result to the log (nlg.probe).
 */
@RunWith(AndroidJUnit4::class)
class MaxResProbe {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun probe() {
        assumeTrue("only on call (-e probe maxres)", InstrumentationRegistry.getArguments().getString("probe") == "maxres")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_BACK }
        val ch = manager.getCameraCharacteristics(id)
        val maxMap = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        for (pid in ch.physicalCameraIds) {
            val pc = manager.getCameraCharacteristics(pid)
            val pm = pc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            Log.i("nlg.probe", "Module $pid: full resolution ${pm?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList()}, " +
                "Area ${pc.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)}, " +
                "Capabilities ${pc.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()}")
        }
        val size = maxMap?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
            ?: android.util.Size(8160, 6128)  // from dumpsys; attempt despite missing list
        Log.i("nlg.probe", "Camera $id: raw full resolution ${maxMap != null}, attempt with $size, capabilities ${ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()}")
        val thread = HandlerThread("probe").apply { start() }
        val handler = Handler(thread.looper)
        val exec = Executor { handler.post(it) }
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2)
        var got: String? = null
        val done = CountDownLatch(1)
        reader.setOnImageAvailableListener({ r ->
            r.acquireNextImage()?.use { got = "${it.width}×${it.height}" }
            done.countDown()
        }, handler)
        val opened = CountDownLatch(1)
        var device: CameraDevice? = null
        manager.openCamera(id, exec, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) { device = d; opened.countDown() }
            override fun onDisconnected(d: CameraDevice) { opened.countDown() }
            override fun onError(d: CameraDevice, e: Int) { Log.w("nlg.probe", "Error on open $e"); opened.countDown() }
        })
        opened.await(5, TimeUnit.SECONDS)
        val dev = device ?: return
        try {
            val out = OutputConfiguration(reader.surface).apply {
                addSensorPixelModeUsed(CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }
            val configured = CountDownLatch(1)
            var session: CameraCaptureSession? = null
            val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(out), exec,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) { session = s; configured.countDown() }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        Log.w("nlg.probe", "Session rejected"); configured.countDown()
                    }
                })
            try {
                dev.createCaptureSession(cfg)
            } catch (t: Throwable) {
                Log.w("nlg.probe", "Session not possible: $t")
                return
            }
            configured.await(5, TimeUnit.SECONDS)
            val s = session ?: return
            val t0 = System.nanoTime()
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }.build()
            try {
                s.capture(req, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(cs: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                        Log.i("nlg.probe", "Result: pixelMode=${res.get(android.hardware.camera2.CaptureResult.SENSOR_PIXEL_MODE)}, " +
                            "Exposure ${res.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME)} ns, " +
                            "ISO ${res.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY)}")
                    }
                }, handler)
            } catch (t: Throwable) {
                Log.w("nlg.probe", "Capture rejected: $t")
                return
            }
            done.await(10, TimeUnit.SECONDS)
            Log.i("nlg.probe", "Image: ${got ?: "none"} after ${(System.nanoTime() - t0) / 1_000_000} ms")
        } finally {
            dev.close()
            reader.close()
            thread.quitSafely()
        }
    }
}
