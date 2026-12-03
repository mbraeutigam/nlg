package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Photo as the first exposure: The started image is discarded only after a successful copy. */
class FirstExposureTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun started(dir: File): Pair<PendingExposures, File> {
        val pending = PendingExposures(dir)
        val old = File(dir, "A_m1.exp").apply { writeText("alt") }
        pending.save(PendingExposures.State("orange400", "neutral", 3, listOf(PendingExposures.Part(old))))
        return pending to old
    }

    @Test fun replacesTheStartedImageAfterCopying() {
        val dir = tmp.newFolder("shots")
        val (pending, old) = started(dir)
        val dng = File(dir, "NLG_1.dng").apply { writeText("dng") }
        val part = File(dir, "NLG_2_g1.exp")
        startFirstExposure(pending, dng, part, "bwwarm400", "baryta-matte")
        assertFalse(old.exists())
        assertEquals("dng", part.readText())
        assertFalse(File(dir, part.name + ".tmp").exists())
        val st = PendingExposures(dir).load()!!
        assertEquals("bwwarm400", st.film); assertEquals(2, st.total)
        assertEquals(listOf(part to RecipeExposure.GALLERY), st.parts.map { it.file to it.source })
    }

    @Test fun failedCopyKeepsTheStartedImage() {
        val dir = tmp.newFolder("shots")
        val (pending, old) = started(dir)
        val part = File(dir, "NLG_2_g1.exp")
        try {
            startFirstExposure(pending, File(dir, "fehlt.dng"), part, "bwwarm400", "baryta-matte")
            fail("copy should fail")
        } catch (_: Exception) {
        }
        assertTrue(old.exists())
        assertFalse(part.exists())
        assertFalse(File(dir, part.name + ".tmp").exists())
        assertEquals(listOf(old), PendingExposures(dir).load()!!.parts.map { it.file })
    }
}
