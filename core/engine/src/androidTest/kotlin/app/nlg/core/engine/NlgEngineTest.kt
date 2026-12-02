package app.nlg.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NlgEngineTest {
    @Test
    fun vulkanComputeRunsOnDevice() {
        val status = NlgEngine.selfTest()
        assertTrue("Self-test failed: ${status.message}", status.ok)
        assertTrue("Compute shader returned wrong values: ${status.message}", status.computeOk)
        assertTrue(status.deviceName.isNotBlank())
    }

    @Test
    fun filmSettingNamesMatchNative() {
        // Control table of the engine (nlg_film_setting_name) = table of the app, same order
        assertEquals(FilmSettingFields.QUALIFIED, NlgEngine.filmSettingNames())
        FilmSettingFields.verifyNative(NlgEngine.filmSettingNames().toTypedArray())
    }
}
