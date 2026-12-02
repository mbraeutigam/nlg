package app.nlg.core.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Fixed order of the look over JNI (JniLook in jni.cpp reads exactly this way). */
class NativeLookTest {
    @Test
    fun orderMatchesJni() {
        val l = NativeLook("/pack", "warm400", "neutral", 3200.0, 1.5, listOf("warm112", "pol"), "dachboden20", true,
            """{"groups":{}}""")
        assertArrayEquals(arrayOf("/pack", "warm400", "neutral", "warm112,pol", "dachboden20", """{"groups":{}}"""), l.text)
        assertArrayEquals(doubleArrayOf(3200.0, 1.5, 1.0), l.values, 0.0)
    }

    @Test
    fun emptyValuesLikeBefore() {  // as before: no filters and no aging as an empty string, adjust stays null
        val l = NativeLook("/pack", "warm400", "neutral", 0.0, 0.0, emptyList(), null, false, null)
        assertArrayEquals(arrayOf<String?>("/pack", "warm400", "neutral", "", "", null), l.text)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0), l.values, 0.0)
    }
}
