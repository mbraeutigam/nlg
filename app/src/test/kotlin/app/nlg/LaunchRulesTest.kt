package app.nlg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Lock screen session start, EXTRA_DNG folder check and accepted shared URIs. */
class LaunchRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun sinceIsRestoredOnlyFromTheSameProcessAndNeverLater() {
        assertEquals(500L, restoreSince(saved = 500L, savedProc = 7L, nowProc = 7L, now = 1_000L))
        assertEquals(1_000L, restoreSince(saved = 1_000L, savedProc = 7L, nowProc = 7L, now = 1_000L))
        assertEquals(1_000L, restoreSince(saved = 500L, savedProc = 6L, nowProc = 7L, now = 1_000L))  // process restart
        assertEquals(1_000L, restoreSince(saved = 2_000L, savedProc = 7L, nowProc = 7L, now = 1_000L))  // in the future
        assertEquals(1_000L, restoreSince(saved = 0L, savedProc = 7L, nowProc = 7L, now = 1_000L))
        assertEquals(1_000L, restoreSince(saved = null, savedProc = null, nowProc = 7L, now = 1_000L))  // first start
    }

    @Test
    fun dngOnlyFromTheCapturesFolder() {
        val shots = tmp.newFolder("shots")
        val inside = File(shots, "a.dng").apply { writeText("x") }
        assertEquals(inside.path, acceptedDng(inside.path, shots))
        assertNull(acceptedDng(null, shots))
        assertNull(acceptedDng(File(tmp.root, "b.dng").path, shots))
        assertNull(acceptedDng(File(shots, "../b.dng").path, shots))  // escapes the folder
        assertNull(acceptedDng(File(tmp.root, "shots2/c.dng").path, shots))  // same prefix, other folder
        assertNull(acceptedDng(shots.path, shots))  // the folder itself
    }

    @Test
    fun sharedUrisOnlyContentOfOtherApps() {
        val own = "de.mb.nlg.files"
        assertTrue(acceptSharedUri("content", "com.example.photos", own))
        assertFalse(acceptSharedUri("file", null, own))
        assertFalse(acceptSharedUri("file", "", own))
        assertFalse(acceptSharedUri("content", own, own))
        assertFalse(acceptSharedUri("CONTENT", "DE.MB.NLG.FILES", own))
        assertFalse(acceptSharedUri(null, null, own))
        assertFalse(acceptSharedUri("http", "example.com", own))
    }
}
