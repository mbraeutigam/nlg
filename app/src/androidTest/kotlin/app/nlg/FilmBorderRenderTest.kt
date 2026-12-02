package app.nlg

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.nlg.core.media.DevelopService
import app.nlg.core.media.PhotoExport
import app.nlg.core.media.FilmBorderLayout
import app.nlg.core.media.FilmBorders
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Film borders (docs/31) for viewing: every border type, classic and in the image, from the newest developed photo. The
 * images are in files/borders afterwards (adb shell run-as … ls files/borders). Only checks that everything is produced.
 */
@RunWith(AndroidJUnit4::class)
class FilmBorderRenderTest {
    @Test
    fun renderAllStyles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = DevelopService.get(context)
        val dng = service.store.shotsDir.listFiles { f -> f.extension == "dng" }.orEmpty()
            .filter { service.store.readRecipe(it)?.developed?.get("jpeg") != null }
            .maxByOrNull { it.lastModified() }
        // Without a developed photo: an image in files/border_test.jpg (adb exec-in run-as … cat > files/border_test.jpg)
        val sample = File(context.filesDir, "border_test.jpg").takeIf { dng == null && it.exists() }
        assumeTrue("no developed photo and no files/border_test.jpg", dng != null || sample != null)
        val dir = File(context.filesDir, "borders").apply { deleteRecursively(); mkdirs() }
        for (style in FilmBorderLayout.Style.entries) for (inImage in listOf(false, true)) {
            val bmp = if (dng != null) PhotoExport.get(context).borderPreview(dng, style, inImage, maxSide = 1400) else {
                val photo = android.graphics.BitmapFactory.decodeFile(sample!!.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })
                FilmBorders.render(photo, style, inImage, "Warm 400", "color-negative", 7, 1400).also { photo.recycle() }
            }
            File(dir, "${style.name.lowercase()}_${if (inImage) "bild" else "rand"}.jpg").outputStream().use {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it)
            }
            bmp.recycle()
        }
    }
}
