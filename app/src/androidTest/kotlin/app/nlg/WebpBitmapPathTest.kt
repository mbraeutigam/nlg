package app.nlg

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.engine.Developer
import app.nlg.core.media.DevelopService
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * KT-08: the WebP export lets the engine write RGBA straight into a bitmap ([Developer.developBitmap]). Pixels and WebP
 * bytes must equal the old path (direct buffer, then copyPixelsFromBuffer). Logs the heap after each path (nlg.kt08).
 * `-e dng <name>`: a larger DNG from the app's external files folder (e.g. lab/out/raw_ref/large_12mp/input.dng pushed to
 * /sdcard/Android/data/de.mb.nlg.dev/files/), default the small test capture. `-e mp <n>`: output size in MP.
 */
@RunWith(AndroidJUnit4::class)
class WebpBitmapPathTest {

    @Test
    fun bitmapPathEqualsBufferPath() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        val dng = InstrumentationRegistry.getArguments().getString("dng")?.let { File(context.getExternalFilesDir(null), it) }
            ?: File(context.cacheDir, "kt08.dng").also { f ->
                instr.context.assets.open("pixel_raw.dng").use { input -> f.outputStream().use { input.copyTo(it) } }
            }
        val pack = DevelopService.get(context).library.prepare("warm400", "neutral")
        val mp = InstrumentationRegistry.getArguments().getString("mp")?.toDouble() ?: 0.0
        val req = Developer.Request(dngPath = dng.absolutePath, packDirectory = pack.absolutePath, film = "warm400",
            output = "neutral", file = Developer.Output(format = Developer.Output.Format.RGBA8, megapixels = mp))
        Developer.create().use { dev ->
            dev.warmUp(pack.absolutePath, "warm400", "neutral")
            // Old path: direct buffer (Java heap), then a bitmap beside it
            val base = heap()
            val old = dev.developEncoded(req)
            val oldBmp = Bitmap.createBitmap(old.result.width, old.result.height, Bitmap.Config.ARGB_8888, false)
            oldBmp.copyPixelsFromBuffer(old.encoded)
            val oldPeak = heap() - base
            val oldPixels = pixels(oldBmp)
            val oldWebp = webp(oldBmp)
            oldBmp.recycle()
            // New path: only the bitmap
            val base2 = heap()
            val new = dev.developBitmap(req)
            val newPeak = heap() - base2
            assertEquals(old.result.width, new.bitmap.width)
            assertEquals(old.result.height, new.bitmap.height)
            assertArrayEquals("pixels", oldPixels, pixels(new.bitmap))
            assertArrayEquals("WebP bytes", oldWebp, webp(new.bitmap))
            new.bitmap.recycle()
            Log.i("nlg.kt08", "${old.result.width}×${old.result.height}: old Java ${oldPeak.first / MB} MB + native " +
                "${oldPeak.second / MB} MB, new Java ${newPeak.first / MB} MB + native ${newPeak.second / MB} MB")
        }
    }

    private fun pixels(b: Bitmap): ByteArray =
        ByteBuffer.allocate(b.byteCount).also { b.copyPixelsToBuffer(it) }.array()

    private fun webp(b: Bitmap): ByteArray =
        ByteArrayOutputStream().also { check(b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 95, it)) }.toByteArray()

    /** Java heap in use and native heap allocated (bitmap pixels live there), after a GC. */
    private fun heap(): Pair<Long, Long> {
        Runtime.getRuntime().gc()
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) to Debug.getNativeHeapAllocatedSize()
    }

    private operator fun Pair<Long, Long>.minus(o: Pair<Long, Long>) = (first - o.first) to (second - o.second)

    private companion object { const val MB = 1 shl 20 }
}
