package app.nlg.core.models

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloadable models (user decision 2026-11-08): large models are not in the APK but are available as a
 * release asset in the public model repo. The app downloads them only on a tap in the settings, checks size and
 * SHA-256 and stores them under files/models. The app opens no other connections.
 * The internal constructor with a folder is for the tests.
 */
class ModelStore internal constructor(private val dir: File) {
    private constructor(context: Context) : this(File(context.filesDir, "models"))

    init { dir.mkdirs() }

    /** A model with a fixed location and a fixed checksum. */
    data class Model(val file: String, val url: String, val bytes: Long, val sha256: String)

    sealed interface State {
        data object Missing : State
        data class Loading(val done: Long, val total: Long) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val states = mutableMapOf<String, MutableStateFlow<State>>()
    /** App-wide downloads: they keep running when the settings row scrolls away or the settings close. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    fun fileOf(m: Model) = File(dir, m.file)
    fun isReady(m: Model) = fileOf(m).let { it.isFile && it.length() == m.bytes }

    fun state(m: Model): StateFlow<State> = synchronized(states) {
        states.getOrPut(m.file) { MutableStateFlow(if (isReady(m)) State.Ready else State.Missing) }
    }

    private fun set(m: Model, s: State) { (state(m) as MutableStateFlow).value = s }

    /**
     * Downloads [m]; aborts with the caller. A wrong checksum discards the file. If a download of [m] is already
     * running (double tap), the call returns immediately.
     */
    suspend fun download(m: Model) {
        val s = state(m) as MutableStateFlow
        // Set the state before the thread switch, otherwise two quick calls download into the same .part file
        synchronized(s) {
            if (s.value is State.Loading) return
            s.value = State.Loading(0, m.bytes)
        }
        try {
            load(m)
        } finally {
            if (s.value is State.Loading) s.value = State.Missing  // aborted before load began
        }
    }

    /** Starts downloading [m] in the app-wide scope; while a download of [m] runs, returns that one. */
    fun start(m: Model): Job = synchronized(jobs) {
        jobs[m.file]?.takeIf { it.isActive } ?: scope.launch { download(m) }.also { j ->
            jobs[m.file] = j
            j.invokeOnCompletion { synchronized(jobs) { if (jobs[m.file] === j) jobs.remove(m.file) } }
        }
    }

    /** Cancels a download started with [start]; the state goes back to Missing and the .part file is deleted. */
    fun cancel(m: Model) {
        synchronized(jobs) { jobs[m.file] }?.cancel()
        connections[m.file]?.disconnect()  // a blocked read only returns when the socket closes
    }

    private suspend fun load(m: Model) = withContext(Dispatchers.IO) {
        if (isReady(m)) { set(m, State.Ready); return@withContext }
        val part = File(dir, m.file + ".part")
        try {
            var url = URL(m.url)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {  // GitHub redirects release assets
                conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
                connections[m.file] = conn
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 5) {
                    url = URL(url, conn.getHeaderField("Location"))
                    conn.disconnect()
                    continue
                }
                check(code == 200) { "HTTP $code" }
                break
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        check(done <= m.bytes) { "Datei größer als erwartet" }  // UI text (settings), stays German
                        set(m, State.Loading(done, m.bytes))
                    }
                }
            }
            conn.disconnect()
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            check(done == m.bytes && sha == m.sha256) { "Prüfsumme stimmt nicht" }  // UI text, stays German
            check(part.renameTo(fileOf(m))) { "Speichern fehlgeschlagen" }  // UI text, stays German
            set(m, State.Ready)
        } catch (t: Throwable) {
            part.delete()
            // Cancelled: also an IOException from the socket that cancel() closed
            val cancelled = t is CancellationException || !isActive
            set(m, if (cancelled) State.Missing else State.Failed(t.message ?: t.javaClass.simpleName))
            if (t is CancellationException) throw t
            ensureActive()
        } finally {
            connections.remove(m.file)
        }
    }

    fun delete(m: Model) {
        fileOf(m).delete()
        File(dir, m.file + ".part").delete()
        set(m, State.Missing)
    }

    companion object {
        /** Public model repo, separate from the app repo (models are not part of the APK). */
        private const val RELEASES = "https://github.com/mbraeutigam/nlg-models/releases/download"

        /** Depth Anything V2 Small (Apache-2.0), converted with lab/tools/convert_depth.py, input 518 × 518. */
        val DEPTH = Model(
            file = "depth_anything_v2_small.tflite",
            url = "$RELEASES/depth-v1/depth_anything_v2_small.tflite",
            bytes = 27_260_176L,
            sha256 = "5a09181c34aa9327d6634c3629753a686021e84f4e9b3f7cdc874a955358a289",
        )

        @Volatile private var instance: ModelStore? = null

        fun get(context: Context): ModelStore =
            instance ?: synchronized(this) { instance ?: ModelStore(context.applicationContext).also { instance = it } }
    }
}
