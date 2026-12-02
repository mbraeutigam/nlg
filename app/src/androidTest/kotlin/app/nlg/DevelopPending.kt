package app.nlg

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.media.DevelopService
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tool on the device, only on explicit call:
 * `am instrument -w -e class app.nlg.DevelopPending -e run 1 …`
 * Develops every photo whose recipe has no JPEG yet (e.g. after transferring DNG and recipe from another
 * installation) according to its recipe; the JPEG ends up in Pictures/NLG as with a capture.
 */
@RunWith(AndroidJUnit4::class)
class DevelopPending {
    @Test
    fun developAll() {
        assumeTrue("only on call (-e run 1)", InstrumentationRegistry.getArguments().getString("run") != null)
        val service = DevelopService.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val open = service.store.shots().filter { service.store.readRecipe(it)?.let { r -> r.developed["jpeg"] == null } == true }
        Log.i("nlg.pending", "${open.size} photos to develop")
        var failed = 0
        open.forEachIndexed { i, dng ->
            runCatching { runBlocking { service.develop(dng) } }
                .onSuccess { Log.i("nlg.pending", "${i + 1}/${open.size} ${dng.name}") }
                .onFailure { failed++; Log.w("nlg.pending", "${dng.name}", it) }
        }
        Log.i("nlg.pending", "done, $failed errors")
        check(failed == 0) { "$failed of ${open.size} photos not developed" }
    }
}
