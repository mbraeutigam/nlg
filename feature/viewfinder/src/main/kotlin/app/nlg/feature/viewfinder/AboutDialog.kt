package app.nlg.feature.viewfinder

import app.nlg.core.design.NlgShapes
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/** A library in the app, as the build writes it to assets/licenses/libraries.json (app/build.gradle.kts). */
/** A library or a model; [file]: own license text under assets/licenses/, [note]: addition (patents, training data). */
internal data class Library(val group: String, val name: String, val version: String, val license: String,
                            val file: String? = null, val note: String? = null)

/** Libraries from the assets; empty if the file is missing. */
internal fun loadLibraries(context: Context): List<Library> = runCatching {
    val a = JSONArray(context.assets.open("licenses/libraries.json").bufferedReader().use { it.readText() })
    (0 until a.length()).map { i ->
        a.getJSONObject(i).let {
            Library(it.getString("group"), it.getString("name"), it.getString("version"), it.getString("license"),
                it.optString("file").takeIf { f -> f.isNotEmpty() }, it.optString("note").takeIf { n -> n.isNotEmpty() })
        }
    }
}.getOrDefault(emptyList())

/** Text of a license (SPDX identifier → assets/licenses/<identifier lowercase>.txt). */
internal fun licenseText(context: Context, spdx: String): String? = assetText(context, "licenses/${spdx.lowercase()}.txt")

/** Text of a file under assets/, null if it is missing or empty. */
internal fun assetText(context: Context, path: String): String? =
    runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()?.takeIf { it.isNotBlank() }

/** Readable name of a license. */
private fun licenseName(spdx: String) = when (spdx) {
    "Apache-2.0" -> "Apache License 2.0"
    "Android-SDK" -> "Android Software Development Kit License"
    else -> spdx
}

/**
 * Shares the installed app as an APK (copy to cache/share, via the FileProvider). Returns false if the app consists of
 * several split APKs – then the base alone would not be installable.
 */
internal suspend fun shareApk(context: Context, chooserTitle: String): Boolean {
    val info = context.applicationInfo
    if (!info.splitSourceDirs.isNullOrEmpty()) return false
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "app"
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "share").apply { mkdirs() }.resolve("NLG-$version.apk").also {
            File(info.sourceDir).copyTo(it, overwrite = true)
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/vnd.android.package-archive")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Without ClipData createChooser does not pass FLAG_GRANT_READ_URI_PERMISSION on to the chooser;
    // it then cannot read the URI and shows no preview image (permission denial in the log).
    send.clipData = android.content.ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

/**
 * "Über NLG" (about NLG): version, share app (APK) and all libraries of the app with their licenses. The build generates the
 * list from the libraries actually built in; the license text can be expanded.
 */
@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val libraries by produceState(emptyList<Library>()) { value = withContext(Dispatchers.IO) { loadLibraries(context) } }
    val notices by produceState<String?>(null) { value = withContext(Dispatchers.IO) { assetText(context, "licenses/notices.txt") } }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    var openLicense by remember { mutableStateOf<String?>(null) }
    var shareFailed by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }  // APK is being copied (≈ 100 MB, a few seconds)
    val chooserTitle = stringResource(R.string.about_share_title)
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
    val grey = MaterialTheme.colorScheme.onSurfaceVariant

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(max = maxHeight).clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).verticalScroll(rememberScrollState()).padding(24.dp).testTag("about"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.about_title), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.about_version, version), color = grey, style = MaterialTheme.typography.bodyMedium)
            // "App teilen" (share app) only with SHARE_APK: Play delivers split APKs, where sharing is not possible.
            if (BuildConfig.SHARE_APK) FilledTonalButton(enabled = !preparing, onClick = {
                preparing = true
                scope.launch {
                    shareFailed = !runCatching { shareApk(context, chooserTitle) }.getOrDefault(false)
                    preparing = false
                }
            }) { Text(stringResource(if (preparing) R.string.about_share_preparing else R.string.about_share)) }
            if (shareFailed) Text(stringResource(R.string.about_share_failed), color = grey, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.about_own_code), color = grey, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.about_libraries, libraries.size), color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium)
            // By license, within it by group: "androidx.compose.ui – ui 1.10.0, ui-graphics 1.10.0, …"
            for ((license, inLicense) in libraries.groupBy { it.license }) {
                Text(licenseName(license), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp))
                for ((group, libs) in inLicense.groupBy { it.group }) {
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text(group, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(libs.joinToString { lib -> "${lib.name} ${lib.version}" + (lib.note?.let { n -> " · $n" } ?: "") },
                            color = grey, style = MaterialTheme.typography.bodySmall)
                    }
                }
                val open = openLicense == license
                Text(stringResource(if (open) R.string.about_license_hide else R.string.about_license_show),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(NlgShapes.S).clickable { openLicense = if (open) null else license }
                        .padding(vertical = 8.dp))
                if (open) {
                    // Own texts (copyright lines per project, patents) take precedence, otherwise the general license text
                    val text = remember(license, inLicense) {
                        val own = inLicense.mapNotNull { it.file }.distinct().mapNotNull { f -> assetText(context, "licenses/$f") }
                        own.ifEmpty { listOfNotNull(licenseText(context, license)) }.joinToString("\n\n")
                    }
                    Text(text, color = grey, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                }
            }
            // NOTICE files of the libraries (Apache-2.0 §4d), collected by the build; if the section is missing, there are no
            notices?.let { n ->
                Text(stringResource(R.string.about_notices), color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Text(n, color = grey, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
