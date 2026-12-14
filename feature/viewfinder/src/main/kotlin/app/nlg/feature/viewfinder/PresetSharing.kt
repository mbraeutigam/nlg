package app.nlg.feature.viewfinder

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.nlg.core.presets.EffectShare
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.PresetShare
import app.nlg.core.presets.UserPreset
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException

/**
 * Share own presets and effect recipes (docs/15 §6, docs/51 §6): as a JSON file via Android's share menu or as a
 * QR code to scan; import from a file or with the QR scanner (CameraX, ZXing). Content and validation:
 * [PresetShare], [app.nlg.core.presets.EffectShare].
 */
object PresetSharing {
    fun shareFile(context: Context, p: UserPreset): Boolean = shareFile(context, p.name, "nlgpreset", PresetShare.toJson(p))

    fun shareFile(context: Context, e: EffectStack): Boolean = shareFile(context, e.name, "nlgeffects", EffectShare.toJson(e))

    /**
     * Open a file `<name>.<kind>.json` in cache/share (FileProvider) and the share menu; false if the file cannot be written
     * (full storage).
     */
    private fun shareFile(context: Context, name: String, kind: String, content: JSONObject): Boolean {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9ÄÖÜäöüß _-]"), "").trim().ifEmpty { "Preset" }
        val f = File(dir, "$safe.$kind.json")
        try {
            f.writeText(content.toString(2))
        } catch (e: IOException) {
            android.util.Log.w("nlg.presets", "Share file not written", e)
            return false
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Without ClipData createChooser does not pass FLAG_GRANT_READ_URI_PERMISSION on to the chooser;
        // it then cannot read the URI and shows no preview image (permission denial in the log).
        send.clipData = android.content.ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null))
        return true
    }

    /** Largest preset file on import. */
    internal const val MAX_FILE = 256 * 1024

    /** Read a file (at most [MAX_FILE]) as JSON, not yet checked for its kind; throws [PresetShare.InvalidPreset]. */
    fun readFile(context: Context, uri: Uri): JSONObject {
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { s -> String(readLimited(s), Charsets.UTF_8) }
        } catch (e: PresetShare.InvalidPreset) {
            throw e
        } catch (e: SecurityException) {
            throw PresetShare.InvalidPreset("no access: ${e.message}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // IOException and anything else a foreign provider throws (e.g. IllegalArgumentException, NullPointerException)
            throw PresetShare.InvalidPreset("File not readable: ${e.message}")
        } ?: throw PresetShare.InvalidPreset("File not readable")
        return PresetShare.parseJson(text)
    }

    /**
     * Read at most [limit] bytes, otherwise [PresetShare.InvalidPreset]. Own loop instead of
     * InputStream.readNBytes, which exists on Android only from API 33 (minSdk 29).
     */
    internal fun readLimited(s: InputStream, limit: Int = MAX_FILE): ByteArray {
        val buf = ByteArray(limit + 1)
        var n = 0
        while (n < buf.size) {
            val r = s.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        if (n > limit) throw PresetShare.InvalidPreset("File too large")
        return buf.copyOf(n)
    }

    /** QR code as an image (error correction M, black on white); null if the content does not fit into a QR code. */
    fun qrBitmap(text: String, size: Int = 900): Bitmap? {
        val m = try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
                mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        } catch (_: WriterException) {
            return null
        }
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xff000000.toInt() else -1 }
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }
}

/** QR code with the [content] of the preset or recipe [name] to scan on another phone. */
@Composable
fun PresetQrDialog(name: String, content: String, onDismiss: () -> Unit) {
    val bitmap = remember(content) { PresetSharing.qrBitmap(content) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column {
                // Preset too large (e.g. long lens array): hint instead of crash
                if (bitmap == null) Text(stringResource(R.string.presets_qr_too_large))
                else Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White)) {
                    Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize().testTag("preset_qr"),
                        filterQuality = FilterQuality.None)
                }
                if (bitmap != null) Text(stringResource(R.string.presets_qr_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.presets_close)) } })
}

/** Full-screen scanner: returns the first QR text with the NLG prefix; asks for the camera if needed. */
@Composable
fun PresetQrScanner(onResult: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) onCancel()
    }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("preset_scanner")) {
        if (granted) QrCamera(onResult, onCancel)
        Column(Modifier.align(Alignment.BottomCenter).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.presets_scan_hint), color = Color.White, style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.factory_cancel), color = Color.White) }
        }
    }
}

@Composable
private fun QrCamera(onResult: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var done by remember { mutableStateOf(false) }
    val preview = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            // Already closed before the provider was ready: do not bind anymore
            if (disposed) return@addListener
            // CameraX init failure or no back camera: close the scanner instead of crashing
            runCatching {
                val p = future.get()
                provider = p
                val pv = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val reader = QRCodeReader()
                val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { image ->
                    image.use { img ->
                        if (done) return@use
                        // Brightness (Y plane) suffices for the QR code
                        val plane = img.planes[0]
                        val w = img.width
                        val h = img.height
                        val stride = plane.rowStride
                        val buf = plane.buffer
                        val y = ByteArray(w * h)
                        for (r in 0 until h) {
                            buf.position(r * stride)
                            buf.get(y, r * w, w)
                        }
                        val text = try {
                            reader.decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false))), hints).text
                        } catch (_: Exception) {
                            null
                        } finally {
                            reader.reset()
                        }
                        if (text != null && text.startsWith(PresetShare.QR_PREFIX) && !done) {
                            done = true
                            ContextCompat.getMainExecutor(context).execute { onResult(text) }
                        }
                    }
                }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, pv, analysis)
            }.onFailure {
                android.util.Log.w("nlg.presets", "QR camera not available", it)
                if (!disposed) onCancel()
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            provider?.unbindAll()
            executor.shutdown()
        }
    }
    AndroidView({ preview }, Modifier.fillMaxSize())
}
