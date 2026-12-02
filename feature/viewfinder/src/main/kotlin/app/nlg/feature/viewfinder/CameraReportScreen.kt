package app.nlg.feature.viewfinder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.nlg.core.engine.NlgEngine
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nlg.core.camera.CameraProbe
import app.nlg.core.camera.Tier
import app.nlg.core.camera.TierClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.NlgPage

/** Capabilities report (docs/12 M1): tier of the device and all camera data; saved as JSON. */
@Composable
fun CameraReportScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    // Without camera permission, color matrices and focus distance are missing in the report: ask first, then read
    var asked by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true }
    LaunchedEffect(Unit) { if (!asked) launcher.launch(Manifest.permission.CAMERA) }
    // CameraAccessException, missing external files folder …: show the error instead of crashing
    val result by produceState<Result<Pair<String, String>>?>(null, asked) {
        if (asked) value = withContext(Dispatchers.IO) {
            try {
                Result.success(CameraReport.create(context))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("nlg.report", "Camera report failed", e)
                Result.failure<Pair<String, String>>(e)
            }
        }
    }
    NlgPage(stringResource(R.string.viewfinder_menu_report), onBack) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            // State of the engine (formerly in the viewfinder menu, docs/28 Ü5)
            val status by produceState<NlgEngine.Status?>(null) {
                value = withContext(Dispatchers.Default) { runCatching { NlgEngine.selfTest() }.getOrNull() }
            }
            val st = status
            Text(when {
                st == null -> stringResource(R.string.viewfinder_engine_starting)
                !st.computeOk || !st.ok -> stringResource(R.string.viewfinder_engine_failed, st.message)
                else -> stringResource(R.string.viewfinder_engine_status, st.engineVersion, st.vulkanVersion, st.deviceName)
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val r = result
            val report = r?.getOrNull()
            when {
                r == null -> Text(stringResource(R.string.report_reading))
                report == null -> Text(stringResource(R.string.report_failed, r.exceptionOrNull()?.message ?: "–"),
                    color = MaterialTheme.colorScheme.error)
                else -> {
                    Text(report.first, style = MaterialTheme.typography.titleMedium)
                    Text(report.second, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

object CameraReport {
    /** Creates the report, saves it under Android/data/<app>/files/reports/ and returns (summary, JSON). */
    fun create(context: Context): Pair<String, String> {
        val probe = CameraProbe(context)
        val cameras = probe.cameras()
        val json = probe.reportJson(cameras)
        val tier = TierClassifier.deviceTier(cameras)
        val dir = File(context.getExternalFilesDir(null), "reports").apply { mkdirs() }
        val name = "camera-${Build.MANUFACTURER}-${Build.MODEL}".lowercase().replace(Regex("[^a-z0-9]+"), "-") + ".json"
        val file = File(dir, name).apply { writeText(json) }
        val res = context.resources
        val summary = res.getString(R.string.report_tier, tier.name, res.getString(tier.descriptionRes())) + "\n" +
            res.getQuantityString(R.plurals.report_cameras_saved, cameras.size, cameras.size, file.absolutePath)
        return summary to json
    }
}

/** Description of a tier (docs/04 §2) as a string resource. */
fun Tier.descriptionRes(): Int = when (this) {
    Tier.A -> R.string.report_tier_a
    Tier.B -> R.string.report_tier_b
    Tier.C -> R.string.report_tier_c
}
