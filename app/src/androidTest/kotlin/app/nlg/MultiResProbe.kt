package app.nlg

import android.Manifest
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.MultiResolutionImageReader
import android.hardware.camera2.params.MultiResolutionStreamInfo
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Check on the device (docs/29 §5), only on call (`-e probe multires`): does a raw stream via
 * MultiResolutionImageReader on the logical camera deliver the raw of the module that matches the zoom, and does the viewfinder
 * switch along? Per zoom (0.5 / 1 / 4.3): active module, zoom in the result, module and size of the raw, a viewfinder image as JPEG in
 * files/probe/. Result in the log (nlg.probe).
 */
@RunWith(AndroidJUnit4::class)
class MultiResProbe {
    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private fun log(s: String) = Log.i("nlg.probe", s)

    @Test
    fun probe() {
        assumeTrue("only on call (-e probe multires)", InstrumentationRegistry.getArguments().getString("probe") == "multires")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        val ch = manager.getCameraCharacteristics(id)
        val multi = ch.get(CameraCharacteristics.SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP)
        log("Camera $id, modules ${ch.physicalCameraIds}, Zoom ${ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}")
        if (multi == null) {
            log("no multi-resolution")
            return
        }
        for (f in multi.outputFormats) log("Format $f: " + multi.getOutputInfo(f).joinToString { "${it.physicalCameraId} ${it.width}×${it.height}" })
        assumeTrue("raw not multi-resolution", ImageFormat.RAW_SENSOR in multi.outputFormats)

        val thread = HandlerThread("probe").apply { start() }
        val handler = Handler(thread.looper)
        val executor = Executor { handler.post(it) }
        val dir = File(context.filesDir, "probe").apply { deleteRecursively(); mkdirs() }
        val raws = LinkedBlockingQueue<Pair<String, String>>()
        val rawReader = MultiResolutionImageReader(multi.getOutputInfo(ImageFormat.RAW_SENSOR), ImageFormat.RAW_SENSOR, 4)
        rawReader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            // r is the reader of the module that delivered the image
            val info: MultiResolutionStreamInfo? = runCatching { rawReader.getStreamInfoForImageReader(r) }.getOrNull()
            raws.offer("${info?.physicalCameraId}" to "${img.width}×${img.height}")
            img.close()
        }, executor)
        val yuv = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3)
        val latest = java.util.concurrent.atomic.AtomicReference<Image?>(null)  // keep only the newest viewfinder image
        yuv.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { i -> latest.getAndSet(i)?.close() } }, handler)

        var device: CameraDevice? = null
        val opened = CountDownLatch(1)
        manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) { device = d; opened.countDown() }
            override fun onDisconnected(d: CameraDevice) { d.close(); opened.countDown() }
            override fun onError(d: CameraDevice, e: Int) { log("Error $e"); d.close(); opened.countDown() }
        })
        opened.await(5, TimeUnit.SECONDS)
        val dev = device ?: return
        val outputs = OutputConfiguration.createInstancesForMultiResolutionOutput(rawReader).toMutableList()
        outputs += OutputConfiguration(yuv.surface)
        var session: CameraCaptureSession? = null
        val configured = CountDownLatch(1)
        dev.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { session = s; configured.countDown() }
                override fun onConfigureFailed(s: CameraCaptureSession) { log("Session rejected"); configured.countDown() }
            }))
        configured.await(5, TimeUnit.SECONDS)
        val s = session ?: run { dev.close(); return }
        for (zoom in listOf(1.0f, 0.5f, 1.0f, 4.3f, 0.5f)) {
            val results = LinkedBlockingQueue<TotalCaptureResult>()
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(yuv.surface)
                addTarget(rawReader.surface)
                set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            }.build()
            s.setRepeatingRequest(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, r: CaptureRequest, t: TotalCaptureResult) { results.offer(t) }
            }, handler)
            Thread.sleep(2500)  // settle, module switch
            results.clear(); raws.clear()
            val t = results.poll(2, TimeUnit.SECONDS)
            val raw = raws.poll(2, TimeUnit.SECONDS)
            log("Zoom $zoom: result ${t?.get(CaptureResult.CONTROL_ZOOM_RATIO)}, active ${t?.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)}, " +
                "Raw from ${raw?.first} ${raw?.second}")
            Thread.sleep(200)
            latest.getAndSet(null)?.let { img -> saveJpeg(img, File(dir, "sucher_${zoom}_${System.nanoTime() % 1000}.jpg")); img.close() }
        }
        s.close()
        dev.close()
        rawReader.close()
        yuv.close()
        thread.quitSafely()
    }

    private fun saveJpeg(img: Image, file: File) {
        val w = img.width
        val h = img.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val y = img.planes[0]
        for (row in 0 until h) y.buffer.position(row * y.rowStride).also { y.buffer.get(nv21, row * w, w) }
        val u = img.planes[1]
        val v = img.planes[2]
        var o = w * h
        for (row in 0 until h / 2) for (col in 0 until w / 2) {
            nv21[o++] = v.buffer.get(row * v.rowStride + col * v.pixelStride)
            nv21[o++] = u.buffer.get(row * u.rowStride + col * u.pixelStride)
        }
        file.outputStream().use { YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 85, it) }
    }
}
