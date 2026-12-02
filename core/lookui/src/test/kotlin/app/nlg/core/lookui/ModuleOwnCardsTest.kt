package app.nlg.core.lookui

import app.nlg.core.lookui.gen.ModuleOwnCards
import app.nlg.core.presets.gen.ModuleCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dispatcher of the own cards in modules/<id>/ui/ (Plan 5b, task 7). */
class ModuleOwnCardsTest {
    /**
     * The dispatcher names exactly the modules with a ui/ folder in the repo, in catalog order. Derived from the
     * file system so that a new module with ui/ needs no change to this test.
     */
    @Test
    fun idsMatchModulesWithUiDir() {
        val withUi = repoRoot().resolve("modules").listFiles().orEmpty()
            .filter { it.resolve("ui").isDirectory }.map { it.name }.toSet()
        val expected = ModuleCatalog.MODULES.map { it.id }.filter { it in withUi }
        assertEquals(withUi, expected.toSet())
        assertEquals(expected, ModuleOwnCards.ids)
    }

    /** Every ID in the dispatcher belongs to a module of the catalog with ui: own. */
    @Test
    fun idsAreOwnModulesOfCatalog() {
        val own = ModuleCatalog.MODULES.filter { it.ui == "own" }.map { it.id }.toSet()
        assertTrue(ModuleOwnCards.ids.toString(), own.containsAll(ModuleOwnCards.ids))
    }

    /** Root of the repo: the first folder above the test's working directory with settings.gradle.kts and modules/. */
    private fun repoRoot(): File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .first { it.resolve("settings.gradle.kts").isFile && it.resolve("modules").isDirectory }
}
