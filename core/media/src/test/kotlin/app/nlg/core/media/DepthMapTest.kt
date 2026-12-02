package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** File format of the depth map (NLGD, float16). */
class DepthMapTest {
    @Test
    fun writesAndReadsBack() {
        val values = FloatArray(6 * 4) { it / 23f }
        val f = File.createTempFile("shot", ".depth")
        DepthMap(6, 4, values).write(f)
        val back = DepthMap.read(f)!!
        assertEquals(6, back.width)
        assertEquals(4, back.height)
        assertEquals(DepthMap.KIND_MODEL, back.kind)
        for (i in values.indices) assertEquals(values[i], back.values[i], 1e-3f)
        assertEquals(11 + 6 * 4 * 2, f.length().toInt())
        f.delete()
    }

    @Test
    fun halfFloatCoversTheRange() {
        for (v in listOf(0f, 0.001f, 0.25f, 0.5f, 0.999f, 1f)) assertEquals(v, DepthMap.fromHalf(DepthMap.toHalf(v)), 1e-3f)
        assertEquals(1f, DepthMap.fromHalf(DepthMap.toHalf(5f)), 0f)  // clamped to 0 … 1
    }

    @Test
    fun rejectsOtherFiles() {
        val f = File.createTempFile("other", ".depth").apply { writeText("nicht") }
        assertNull(DepthMap.read(f))
        f.delete()
    }

    @Test
    fun fileSitsNextToTheDng() {
        assertEquals(File("/x/shots/IMG_1.depth"), DepthMap.fileFor(File("/x/shots/IMG_1.dng")))
    }
}
