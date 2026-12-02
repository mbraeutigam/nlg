package app.nlg

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import app.nlg.core.design.LocalProMode
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import app.nlg.core.design.NlgTheme
import app.nlg.core.engine.NlgEngine
import app.nlg.core.media.DevelopService
import app.nlg.core.media.RollService
import app.nlg.core.media.DngImport
import app.nlg.feature.darkroom.DarkroomEmptyScreen
import app.nlg.feature.darkroom.DarkroomScreen
import app.nlg.feature.viewfinder.DevelopForegroundService
import app.nlg.feature.viewfinder.Leftovers
import app.nlg.feature.viewfinder.LookMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.nlg.feature.gallery.GalleryScreen
import app.nlg.core.settings.CrashReports
import app.nlg.feature.settings.CrashReportsScreen
import app.nlg.feature.settings.PrivacyStatementScreen
import app.nlg.feature.settings.SettingsScreen
import app.nlg.feature.viewfinder.AboutDialog
import app.nlg.feature.viewfinder.CameraReportScreen
import app.nlg.feature.viewfinder.MyPresetsScreen
import app.nlg.feature.viewfinder.ViewfinderScreen
import java.io.File

/** Screens. The app starts in the viewfinder; the others are reached through its menu (gear icon). */
enum class Screen { VIEWFINDER, REPORT, GALLERY, DARKROOM, SETTINGS, PRIVACY, CRASHES, PRESETS }

class MainActivity : ComponentActivity() {
    /**
     * Shared images or images opened with NLG that still have to be imported: from the launch (only on the first
     * creation, not after a rotation) and from onNewIntent when NLG is already running.
     */
    private val incoming = mutableStateOf<List<Uri>>(emptyList())

    /** Screen (and capture) requested while NLG is already running: lock screen camera after unlocking, adb. */
    private class Request(val screen: Screen, val dng: String?)
    private val requested = mutableStateOf<Request?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val shared = sharedUris(intent)
        if (shared.isNotEmpty()) incoming.value = shared
        else screenOf(intent)?.let { requested.value = Request(it, dngOf(intent)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsRepository.preload(this)  // read the settings file in parallel to the rest of the start
        NlgEngine.setCacheDir(cacheDir.absolutePath)  // pipeline cache on disk: compile shaders only on the first launch
        CrashReports.install(this) { dir -> NlgEngine.crashReports(dir) }  // local, only on request (M6)
        val develop = DevelopService.get(this)
        // Continue developing rolls in the lab (docs/23); reading the rolls does not run on the main thread
        val rollService = RollService.get(this)
        // A roll in the lab develops under the foreground service, like a capture (it stops itself at 0)
        lifecycleScope.launch(Dispatchers.IO) {
            if (rollService.resumeLab()) DevelopForegroundService.start(applicationContext)
        }
        // Leftovers of a terminated process: delete aborted series and intermediate files, never re-queue fully developed
        // captures (once per process)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { Leftovers.cleanUp(develop, applicationContext) } }
        develop.warmUpLater()  // precompile the development shaders (docs/41 §7)
        // Images shared from outside or opened with NLG (raw or photo, also several): import them and open the first in the
        // development space; "Back" leaves the app
        val sharedAll = sharedUris(intent)
        val shared = sharedAll.firstOrNull()
        if (savedInstanceState == null) incoming.value = sharedAll
        val initial = if (shared != null) Screen.DARKROOM else screenOf(intent) ?: Screen.VIEWFINDER
        val startDng = dngOf(intent)
        setContent {
            val settingsRepo = remember { SettingsRepository.get(this) }
            val appSettings by settingsRepo.settings.collectAsState()
            val pro = appSettings.activeUiMode == UiMode.PRO
            NlgTheme { CompositionLocalProvider(LocalProMode provides pro) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var screen by rememberSaveable { mutableStateOf(initial) }
                    var editPreset by rememberSaveable { mutableStateOf<String?>(null) }  // from "Meine Presets" (my presets)
                    var about by rememberSaveable { mutableStateOf(false) }  // "Über NLG" (About NLG) from the settings
                    if (about) AboutDialog(onDismiss = { about = false })
                    var shot by rememberSaveable { mutableStateOf(startDng) }
                    // Where the development space came from: gallery, viewfinder or from outside (null: leave the app)
                    var darkroomFrom by rememberSaveable { mutableStateOf<Screen?>(if (shared != null) null else Screen.GALLERY) }
                    // Photo opened in the gallery: survives the development space and configuration changes
                    var galleryOpen by rememberSaveable { mutableStateOf<String?>(null) }
                    // not saved: the import runs only in this activity. After a rebuild (e.g. theme change)
                    // no import starts anymore; with true the darkroom would otherwise show the progress endlessly
                    var importing by remember { mutableStateOf(shared != null && savedInstanceState == null) }
                    val scope = rememberCoroutineScope()
                    // Import a DNG (copy with the viewfinder look) and open it in the development space
                    val importDng: (Uri) -> Unit = { uri ->
                        importing = true
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { importShot(uri) } }
                                .onSuccess { shot = it.absolutePath; screen = Screen.DARKROOM }
                                .onFailure {
                                    Toast.makeText(this@MainActivity, app.nlg.feature.darkroom.R.string.darkroom_import_failed,
                                        Toast.LENGTH_SHORT).show()
                                }
                            importing = false
                        }
                    }
                    // Import shared images (DNG, or photo as linear DNG), open the first in the development space
                    val pendingAll = incoming.value
                    LaunchedEffect(pendingAll) {
                        if (pendingAll.isEmpty()) return@LaunchedEffect
                        incoming.value = emptyList()
                        val pending = pendingAll.take(MAX_SHARED)  // each file can be up to 1 GiB
                        if (pendingAll.size > pending.size) Toast.makeText(this@MainActivity,
                            getString(R.string.import_too_many, MAX_SHARED), Toast.LENGTH_LONG).show()
                        screen = Screen.DARKROOM
                        if (shot != null) darkroomFrom = Screen.VIEWFINDER  // was already running: "Back" stays in the app
                        shot = null
                        importing = true
                        // Own scope: clearing incoming restarts this effect, the import keeps running
                        scope.launch {
                            val files = pending.mapNotNull { u ->
                                runCatching { withContext(Dispatchers.IO) { importShot(u) } }
                                    // No file names in the log: only where it came from and the kind of error
                                    .onFailure { android.util.Log.w("nlg.import",
                                        "Import failed: ${u.scheme}://${u.authority} (${it.javaClass.name})") }.getOrNull()
                            }
                            if (files.size < pending.size) Toast.makeText(this@MainActivity,
                                app.nlg.feature.darkroom.R.string.darkroom_import_failed, Toast.LENGTH_SHORT).show()
                            shot = files.firstOrNull()?.absolutePath
                            importing = false
                        }
                    }
                    // Screen requested while running (lock screen camera after unlocking): as on a new start
                    val request = requested.value
                    LaunchedEffect(request) {
                        val r = request ?: return@LaunchedEffect
                        requested.value = null
                        if (r.screen == Screen.DARKROOM) {
                            shot = r.dng
                            darkroomFrom = Screen.GALLERY
                        }
                        galleryOpen = null
                        screen = r.screen
                    }
                    val back = {
                        if (screen == Screen.DARKROOM && darkroomFrom == null) finish()
                        else screen = when (screen) {
                            Screen.DARKROOM -> darkroomFrom ?: Screen.VIEWFINDER
                            Screen.PRIVACY, Screen.CRASHES, Screen.REPORT -> Screen.SETTINGS
                            else -> Screen.VIEWFINDER
                        }
                    }
                    BackHandler(enabled = screen != Screen.VIEWFINDER) { back() }  // in the viewfinder: leave the app
                    when (screen) {
                        Screen.VIEWFINDER -> ViewfinderScreen(onBack = { finish() },
                            onGallery = { galleryOpen = null; screen = Screen.GALLERY }, onSettings = { screen = Screen.SETTINGS },
                            onPresets = { screen = Screen.PRESETS },
                            onDarkroom = {
                                // Finding the last capture reads files: on IO, then switch as before
                                scope.launch {
                                    shot = withContext(Dispatchers.IO) {
                                        RollService.get(this@MainActivity).latestShot()?.absolutePath
                                    }
                                    darkroomFrom = Screen.VIEWFINDER
                                    screen = Screen.DARKROOM
                                }
                            },
                            editPreset = editPreset, onEditStarted = { editPreset = null })
                        Screen.PRESETS -> MyPresetsScreen(onBack = { back() },
                            onEdit = { id -> editPreset = id; screen = Screen.VIEWFINDER })
                        Screen.REPORT -> CameraReportScreen(onBack = { back() })
                        Screen.GALLERY -> GalleryScreen(onBack = { galleryOpen = null; back() },
                            onDarkroom = { shot = it.absolutePath; darkroomFrom = Screen.GALLERY; screen = Screen.DARKROOM },
                            openShot = galleryOpen, onOpenShot = { galleryOpen = it })
                        Screen.DARKROOM -> {
                            val s = shot
                            // one session per photo (the development space state is tied to the DNG)
                            if (s != null && !importing) key(s) {
                                DarkroomScreen(File(s), onBack = { back() }, pro = pro,
                                    writeMode = if (UiMode.SWITCH_VISIBLE) { { p -> settingsRepo.updateAsync { st ->
                                        st.copy(uiMode = if (p) UiMode.PRO else UiMode.SIMPLE) } } } else null, onImport = importDng)
                            } else DarkroomEmptyScreen(onBack = { back() }, importing = importing, onImport = importDng)
                        }
                        Screen.SETTINGS -> SettingsScreen(onBack = { back() }, version = versionName(), onPage = { page ->
                            if (page == "privacyStatement") screen = Screen.PRIVACY
                            if (page == "crashReportList") screen = Screen.CRASHES
                            if (page == "cameraReport") screen = Screen.REPORT
                            if (page == "about") about = true
                        })
                        Screen.PRIVACY -> PrivacyStatementScreen(onBack = { back() })
                        Screen.CRASHES -> CrashReportsScreen(onBack = { back() })
                    }
                }
            } }
        }
    }

    /**
     * Imports a DNG or a finished photo as a new capture; look as last used in the viewfinder, otherwise the default film.
     * Photos are saved as linear DNG (ImageImport).
     */
    private fun importShot(uri: Uri): File {
        val library = DevelopService.get(this).library
        val recipe = LookMemory(this).importRecipe(library.defaultFilm) { film -> library.film(film).defaultOutput }
        return if (isRaw(uri)) DngImport.import(this, uri, recipe) else app.nlg.core.media.ImageImport.import(this, uri, recipe)
    }

    /** Raw (DNG): by file type, otherwise by file header (apps also pass raws on as a generic image type). */
    private fun isRaw(uri: Uri): Boolean {
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()?.lowercase()
        if (type != null && type in app.nlg.feature.darkroom.DNG_MIME_TYPES) return true
        if (type != null && (type == "image/jpeg" || type == "image/png" || type == "image/webp" || type == "image/heic" ||
                type == "image/heif" || type == "image/avif")) return false
        val tmp = File.createTempFile("probe", ".dng", cacheDir)
        return try {
            // Copy only the beginning: the header with the first IFD is almost always in it; if the IFD lies beyond,
            // the TIFF header decides, and the import checks the whole file
            val copied = contentResolver.openInputStream(uri)?.use { src ->
                tmp.outputStream().use { out -> copyHead(src, out, PROBE_BYTES) }
            } ?: return false
            DngImport.isDng(tmp, prefix = copied >= PROBE_BYTES)
        } catch (_: Throwable) {
            false
        } finally {
            tmp.delete()
        }
    }

    /** Copies at most [max] bytes from [src] to [dst]; returns the number of bytes copied. */
    private fun copyHead(src: java.io.InputStream, dst: java.io.OutputStream, max: Int): Int {
        val buf = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (total < max) {
            val n = src.read(buf, 0, minOf(buf.size, max - total))
            if (n < 0) break
            dst.write(buf, 0, n)
            total += n
        }
        return total
    }

    /** First screen from [EXTRA_SCREEN]; null if missing or unknown. */
    private fun screenOf(i: Intent): Screen? =
        stringExtra(i, EXTRA_SCREEN)?.let { runCatching { Screen.valueOf(it) }.getOrNull() }

    /** The activity is exported: accept EXTRA_DNG only if the file is in the captures folder (PhotoStore.shotsDir). */
    private fun dngOf(i: Intent): String? = acceptedDng(stringExtra(i, EXTRA_DNG), DevelopService.get(this).store.shotsDir)

    /** The activity is exported: crafted extras (unknown Parcelable) throw while unparcelling; read them as missing. */
    private fun stringExtra(i: Intent, key: String): String? = runCatching { i.getStringExtra(key) }.getOrNull()

    /**
     * Images from "Share" (ACTION_SEND, ACTION_SEND_MULTIPLE) or "Open with" (ACTION_VIEW); otherwise empty. Only content
     * URIs of other apps ([acceptSharedUri]).
     */
    private fun sharedUris(i: Intent): List<Uri> {
        // Exported activity: crafted extras must not crash it (unknown Parcelable, non-Uri elements before API 33)
        val all: List<Uri> = runCatching {
            when (i.action) {
                Intent.ACTION_SEND -> listOfNotNull(if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri)
                Intent.ACTION_SEND_MULTIPLE -> (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM))
                    .orEmpty().filterIsInstance<Uri>()
                Intent.ACTION_VIEW -> listOfNotNull(i.data)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
        return all.filter { acceptSharedUri(it.scheme, it.authority, "$packageName.files") }
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

    companion object {
        /** Choose the first screen via intent (tests, adb): REPORT, GALLERY, SETTINGS or DARKROOM (with EXTRA_DNG); otherwise viewfinder. */
        const val EXTRA_SCREEN = "app.nlg.SCREEN"
        const val EXTRA_DNG = "app.nlg.DNG"
        /** This much of a foreign file is copied for the DNG check (1 MB). */
        private const val PROBE_BYTES = 1 shl 20
        /** At most this many images from one "Share". */
        private const val MAX_SHARED = 50
    }
}
