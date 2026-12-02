package app.nlg

import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.engine.Developer
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measurement (docs/32, HDR speed), only on call (`-e probe merge`): burst merge over 5 frames at full size in the
 * process of the app, with the app in the foreground (unlike from the adb shell it gets all cores). Expects
 * files/merge_test.dng (e.g. lab/out/raw_ref/large_12mp/input.dng copied via run-as). Result in the log (nlg.probe).
 */
@RunWith(AndroidJUnit4::class)
class MergeSpeedProbe {
    @Test
    fun probe() {
        assumeTrue("only on call (-e probe merge)", InstrumentationRegistry.getArguments().getString("probe") == "merge")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val src = File(context.filesDir, "merge_test.dng")
        assumeTrue("files/merge_test.dng missing", src.exists())
        ActivityScenario.launch(MainActivity::class.java).use {
            Thread.sleep(2_000)
            val out = File(context.cacheDir, "merge_out.dng")
            repeat(3) { k ->
                val t0 = System.nanoTime()
                val r = Developer.merge(List(5) { src.absolutePath }, 0, out.absolutePath)
                Log.i("nlg.probe", "Merge ${k + 1}: ${r.frames} frames in ${(System.nanoTime() - t0) / 1_000_000} ms, cores ${Runtime.getRuntime().availableProcessors()}")
            }
            out.delete()
        }
    }
}
