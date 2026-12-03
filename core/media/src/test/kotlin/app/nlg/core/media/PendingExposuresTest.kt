package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingExposuresTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun saveLoadDiscard() {
        val dir = tmp.newFolder("shots")
        val store = PendingExposures(dir)
        assertNull(store.load())
        val a = File(dir, "A_m1.exp").apply { writeText("x") }
        val g = File(dir, "B_g1.exp").apply { writeText("y") }
        store.save(PendingExposures.State("orange400", "neutral", 3,
            listOf(PendingExposures.Part(a), PendingExposures.Part(g, RecipeExposure.GALLERY))))
        val back = PendingExposures(dir).load()!!
        assertEquals("orange400", back.film); assertEquals("neutral", back.output); assertEquals(3, back.total)
        assertEquals(listOf(a to RecipeExposure.CAMERA, g to RecipeExposure.GALLERY), back.parts.map { it.file to it.source })
        store.discard()
        assertNull(store.load()); assertFalse(a.exists()); assertFalse(g.exists())
    }

    @Test fun missingPartsAreDroppedAndOldFormatIsRead() {
        val dir = tmp.newFolder("shots")
        val a = File(dir, "A_m1.exp").apply { writeText("x") }
        File(dir, "pending.json").writeText("""{"film":"bwwarm400","output":"baryta-matte","parts":["A_m1.exp","gone.exp"]}""")
        val st = PendingExposures(dir).load()!!
        assertEquals(listOf(a), st.parts.map { it.file }); assertEquals(2, st.total)
        a.delete()
        assertNull(PendingExposures(dir).load())
        assertFalse(File(dir, "pending.json").exists())
    }
}
