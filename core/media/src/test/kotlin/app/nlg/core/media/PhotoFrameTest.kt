package app.nlg.core.media

import app.nlg.core.settings.Aspect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Format of the photo (docs/50 #45): the chosen aspect ratio, or the strip of the photo booth. */
class PhotoFrameTest {
    private fun frame(aspect: Aspect, interval: Float?, kind: Float?, multi: Boolean = false) = PhotoFrame.of(aspect, multi) {
        when (it) { "sequence.interval_s" -> interval; "sequence.kind" -> kind; else -> null }
    }

    @Test
    fun chosenFormatWithoutThePhotoBooth() {
        for (a in Aspect.entries) {
            val chosen = PhotoFrame(a.ratio, a.formatLongMm)
            assertEquals(chosen, frame(a, null, null))
            assertEquals(chosen, frame(a, 0f, 4f))  // kind chosen, module off
            for (k in 0..3) assertEquals(chosen, frame(a, 1f, k.toFloat()))
            assertEquals(chosen, frame(a, 1f, 4f, multi = true))  // the engine switches the sequence off
            assertFalse(chosen.isStrip)
        }
    }

    @Test
    fun stripForEveryChosenFormat() {
        for (a in Aspect.entries) assertTrue(frame(a, 1f, 4f).isStrip)
    }

    /** The ratio comes from the geometry of the shader; another value leaves an unexposed area beside the frames. */
    @Test
    fun ratioFitsTheGeometryOfTheModule() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val glsl = File(root, "modules/sequence/stage.glsl").readText()
        fun const(name: String) = Regex("""const float $name = ([0-9.]+);""").find(glsl)!!.groupValues[1].toDouble()
        val cell = const("SEQUENCE_CELL_ASPECT")
        assertEquals(4 / cell + 3 * const("SEQUENCE_GAP"), PhotoFrame.STRIP.ratio, 1e-9)
        assertEquals(1 / cell, PhotoFrame.STRIP_CELL, 1e-9)
    }
}
