package app.nlg

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.media.PendingExposures
import app.nlg.core.media.PhotoStore
import app.nlg.feature.viewfinder.Capture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Lock screen (capture with secureSince): a multi-exposure image begun earlier stays untouched, even if the
 * session discards its partial exposures. Without camera; an existing pending.json is backed up and restored.
 */
@RunWith(AndroidJUnit4::class)
class SecurePendingTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun discardKeepsForeignPending() {
        val dir = PhotoStore(context).shotsDir
        val json = File(dir, "pending.json")
        val backup = json.takeIf { it.exists() }?.readBytes()
        val part = File(dir, "secure_pending_test_m1.exp")
        try {
            dir.mkdirs()
            part.writeBytes(ByteArray(16) { it.toByte() })
            check(part.setLastModified(System.currentTimeMillis() - 3_600_000L))  // before the lock screen session
            PendingExposures(dir).save(PendingExposures.State("film", "output", 2, listOf(PendingExposures.Part(part))))
            val before = json.readText()
            val partBefore = part.readBytes()

            val capture = Capture(context, secureSince = System.currentTimeMillis())
            capture.discardExposures()

            assertEquals("Session does not see foreign partial exposures", 0, capture.pendingExposures)
            assertTrue("pending.json deleted", json.exists())
            assertEquals("pending.json changed", before, json.readText())
            assertTrue(".exp deleted", part.exists())
            assertTrue(".exp changed", partBefore.contentEquals(part.readBytes()))
        } finally {
            part.delete()
            if (backup != null) json.writeBytes(backup) else json.delete()
        }
    }
}
