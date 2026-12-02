package app.nlg.core.settings

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash reports (docs/12 M6): local and only if "Absturzberichte auf dem Gerät sammeln" (collect crash reports on the device) is on (default off).
 * The handler writes Kotlin exceptions here, the engine writes native crashes (signal handler, [nativeSwitch]). Reports
 * contain only technical details (version, device, call stack), no images, locations or recipes. Nothing is
 * sent; the settings page shows, shares and deletes them.
 */
object CrashReports {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var installed = false

    fun dir(context: Context): File = File(context.filesDir, "crashes")

    /** Once at app start. [nativeSwitch] switches the engine's signal handler (folder or null). */
    fun install(context: Context, nativeSwitch: (String?) -> Unit) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        // The opt-in is read only at crash time and the switch on IO: no settings read on the main thread at start
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { if (SettingsRepository.get(app).current.crashReports) write(app, thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
        scope.launch {
            SettingsRepository.get(app).settings.map { it.crashReports }.distinctUntilChanged().collect { on ->
                val d = dir(app)
                if (on) d.mkdirs()
                runCatching { nativeSwitch(if (on) d.absolutePath else null) }
            }
        }
    }

    /** Report for an exception; returns the file. */
    fun write(context: Context, thread: String, error: Throwable): File {
        val d = dir(context).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date())
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val text = buildString {
            appendLine("NLG – Crash")
            appendLine("Time: $stamp")
            appendLine("Version: $version")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: $thread")
            appendLine()
            append(trace)
        }
        return File(d, "crash_$stamp.txt").apply { writeText(text) }
    }

    fun list(context: Context): List<File> =
        dir(context).listFiles { f -> f.extension == "txt" }.orEmpty().sortedByDescending { it.lastModified() }

    fun deleteAll(context: Context) {
        list(context).forEach { it.delete() }
    }
}
