package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.file.Files

/** Writing via a temporary file (recipe, roll, partial exposures; audit 2026-11-24). */
class WriteAtomicTest {
    @Test
    fun replacesTheFileAndLeavesNoTemporary() {
        val dir = Files.createTempDirectory("atomic").toFile()
        val f = java.io.File(dir, "a.json")
        f.writeTextAtomic("eins")
        f.writeTextAtomic("zwei")
        assertEquals("zwei", f.readText())
        assertFalse(java.io.File(dir, "a.json.tmp").exists())
        dir.deleteRecursively()
    }
}
