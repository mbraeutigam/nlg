package app.nlg.feature.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lock screen camera: the gallery shows only captures from the start of the session on. */
class SecureSessionTest {
    @Test
    fun normalGalleryShowsEverything() {
        assertTrue(inSecureSession(0L, null))
        assertTrue(inSecureSession(1_000L, null))
    }

    @Test
    fun secureGalleryHidesOlderCaptures() {
        assertFalse(inSecureSession(999L, 1_000L))
        assertTrue(inSecureSession(1_000L, 1_000L))
        assertTrue(inSecureSession(1_001L, 1_000L))
    }
}
