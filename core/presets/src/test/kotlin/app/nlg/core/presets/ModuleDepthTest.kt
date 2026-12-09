package app.nlg.core.presets

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which settings need the depth of the scene (ModuleDepth, module.yaml depth_when). */
class ModuleDepthTest {
    @Test
    fun hazeNamesItsDensity() {
        assertTrue("haze.density" in ModuleDepth.CONTROLS)
    }

    @Test
    fun onlyAnActiveModuleNeedsTheDepth() {
        assertFalse(ModuleDepth.needed(emptyMap()))  // default: haze off
        assertFalse(ModuleDepth.needed(mapOf("haze.density" to 0f, "haze.horizon" to 0.3f)))
        assertTrue(ModuleDepth.needed(mapOf("haze.density" to 0.1f)))
        assertFalse(ModuleDepth.needed(mapOf("grain.strength" to 1f)))
    }
}
