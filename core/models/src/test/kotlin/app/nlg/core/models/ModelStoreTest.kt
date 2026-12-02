package app.nlg.core.models

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Download, size and checksum against a local HTTP server (audit 2026-11-26). */
class ModelStoreTest {
    private val body = ByteArray(200_000) { (it * 31).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    private lateinit var server: HttpServer
    private lateinit var dir: File
    private lateinit var url: String
    private val stall = CountDownLatch(1)

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            // Redirect like with GitHub release assets
            createContext("/redirect") { ex -> ex.responseHeaders.add("Location", "/model"); ex.sendResponseHeaders(302, -1); ex.close() }
            createContext("/model") { ex -> ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
            createContext("/missing") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
            // Sends the first part, then one byte every 50 ms until the test ends: a download that is still running.
            // Every read returns soon, so the test does not depend on disconnect() unblocking a read: the JVM
            // HttpURLConnection waits in disconnect() for the running read (on Android the socket closes at once).
            createContext("/stall") { ex ->
                runCatching {
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.write(body, 0, 65_536)
                    ex.responseBody.flush()
                    var i = 65_536
                    while (!stall.await(50, TimeUnit.MILLISECONDS) && i < body.size - 1) {
                        ex.responseBody.write(body, i++, 1)
                        ex.responseBody.flush()
                    }
                }
                ex.close()
            }
            executor = Executors.newCachedThreadPool()
            start()
        }
        url = "http://127.0.0.1:${server.address.port}"
        dir = Files.createTempDirectory("models").toFile()
    }

    @After
    fun stop() {
        stall.countDown()
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun model(bytes: Long = body.size.toLong(), sha256: String = sha) =
        ModelStore.Model("m.bin", "$url/redirect", bytes, sha256)

    @Test
    fun rightFileIsReady() {
        val store = ModelStore(dir)
        val m = model()
        runBlocking { store.download(m) }
        assertEquals(ModelStore.State.Ready, store.state(m).value)
        assertTrue(store.fileOf(m).readBytes().contentEquals(body))
        assertFalse(File(dir, "m.bin.part").exists())
    }

    @Test
    fun wrongHashFailsWithoutFile() {
        val store = ModelStore(dir)
        val m = model(sha256 = "0".repeat(64))
        runBlocking { store.download(m) }
        assertTrue(store.state(m).value is ModelStore.State.Failed)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun tooLargeFailsWithoutFile() {
        val store = ModelStore(dir)
        val m = model(bytes = body.size - 1L)
        runBlocking { store.download(m) }
        assertTrue(store.state(m).value is ModelStore.State.Failed)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun httpErrorFailsWithoutFile() {
        val store = ModelStore(dir)
        val m = ModelStore.Model("m.bin", "$url/missing", body.size.toLong(), sha)
        runBlocking { store.download(m) }
        assertTrue(store.state(m).value is ModelStore.State.Failed)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancelMidDownloadLeavesNothing() {
        val store = ModelStore(dir)
        val m = ModelStore.Model("m.bin", "$url/stall", body.size.toLong(), sha)
        val job = store.start(m)
        waitForProgress(store, m)
        store.cancel(m)
        runBlocking { withTimeout(10_000) { job.join() } }
        assertEquals(ModelStore.State.Missing, store.state(m).value)
        assertFalse(File(dir, "m.bin.part").exists())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun secondStartWhileRunningReturnsAtOnce() {
        val store = ModelStore(dir)
        val m = ModelStore.Model("m.bin", "$url/stall", body.size.toLong(), sha)
        val first = store.start(m)
        waitForProgress(store, m)
        assertSame(first, store.start(m))
        runBlocking { withTimeout(1_000) { store.download(m) } }  // also returns at once
        assertTrue(first.isActive)
        store.cancel(m)
        runBlocking { withTimeout(10_000) { first.join() } }
    }

    @Test
    fun startDownloadsInBackground() {
        val store = ModelStore(dir)
        val m = model()
        runBlocking { withTimeout(10_000) { store.start(m).join() } }
        assertEquals(ModelStore.State.Ready, store.state(m).value)
    }

    private fun waitForProgress(store: ModelStore, m: ModelStore.Model) {
        val end = System.currentTimeMillis() + 10_000
        while ((store.state(m).value as? ModelStore.State.Loading)?.done?.let { it > 0 } != true) {
            check(System.currentTimeMillis() < end) { "download did not start" }
            Thread.sleep(10)
        }
    }
}
