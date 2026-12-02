package app.nlg.core.settings

import androidx.datastore.core.CorruptionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Corrupt settings file: defaults instead of a crash at start (DataStore, serializer, read errors). */
class SettingsStoreTest {
    private fun read(text: String) = runBlocking { SettingsRepository.JsonSerializer.readFrom(text.byteInputStream()) }

    @Test
    fun unreadableContentIsCorruption() {
        for (text in listOf("kein json", "[]", "null", "42", "{\"uiMode\":", "\"text\"")) {
            try {
                read(text)
                fail("no CorruptionException for '$text'")
            } catch (_: CorruptionException) {
            }
        }
        // Invalid UTF-8 becomes replacement characters and is then not JSON
        try {
            runBlocking { SettingsRepository.JsonSerializer.readFrom(byteArrayOf(-1, -2, 0x7b).inputStream()) }
            fail("no CorruptionException for binary data")
        } catch (_: CorruptionException) {
        }
    }

    @Test
    fun emptyFileAndWrongTypesGiveDefaults() {
        assertEquals(AppSettings(), read(""))
        assertEquals(AppSettings(), read("  \n"))
        val odd = read("""{"uiMode": 3, "saveDepth": "vielleicht", "aspect": [1], "grid": {"a": 1}, "tipsSeen": null}""")
        val d = AppSettings()
        assertEquals(UiMode.PRO, odd.uiMode)  // file without a valid mode: like an update (AppSettings.fromJson)
        assertEquals(d.saveDepth, odd.saveDepth)
        assertEquals(d.aspect, odd.aspect)
        assertEquals(d.grid, odd.grid)
        assertEquals(d.tipsSeen, odd.tipsSeen)
    }

    @Test
    fun corruptFileIsReplacedByDefaults() {
        val dir = Files.createTempDirectory("settings").toFile()
        val file = File(dir, "app.json").apply { writeText("[kaputt") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = SettingsRepository.open(scope) { file }
            assertEquals(AppSettings(), runBlocking { store.data.first() })
            assertTrue(file.readText().trimStart().startsWith("{"))  // file replaced by the defaults
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun readErrorGivesDefaults() {
        val failing = flow<AppSettings> { throw IOException("disk") }
        assertEquals(AppSettings(), runBlocking { SettingsRepository.readable(failing).first() })
        // Other errors remain errors
        try {
            runBlocking { SettingsRepository.readable(flow { throw IllegalStateException("x") }).first() }
            fail("IllegalStateException swallowed")
        } catch (_: IllegalStateException) {
        }
    }

    /** After a read error collection restarts: later values arrive again, the flow does not end. */
    @Test
    fun laterValuesArriveAfterReadError() {
        val changed = AppSettings().let { it.copy(uiMode = if (it.uiMode == UiMode.PRO) UiMode.SIMPLE else UiMode.PRO) }
        var attempts = 0
        val flaky = flow {
            if (attempts++ == 0) throw IOException("disk")
            emit(changed)
        }
        val seen = runBlocking { SettingsRepository.readable(flaky, retryMs = 1).take(2).toList() }
        assertEquals(listOf(AppSettings(), changed), seen)
    }

    @Test
    fun unreadableFileGivesDefaults() {
        // A directory in place of the file: FileInputStream throws an IOException, no CorruptionException
        val dir = Files.createTempDirectory("settings").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = SettingsRepository.open(scope) { dir }
            assertEquals(AppSettings(), runBlocking { SettingsRepository.readable(store.data).first() })
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
