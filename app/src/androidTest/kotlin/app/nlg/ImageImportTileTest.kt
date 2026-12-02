package app.nlg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.nlg.core.media.ImageImport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ImageImport.encode clears the tile before each pass: transparent pixels of the second tile show the same color
 * as transparent ones of the first, not the remainder of the previous tile.
 */
@RunWith(AndroidJUnit4::class)
class ImageImportTileTest {
    @Test
    fun transparentTileIsUniform() {
        // 512 × 256: left quarter white, rest transparent (first tile half, second entirely)
        val bmp = Bitmap.createBitmap(512, 256, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        for (y in 0 until 256) for (x in 0 until 128) bmp.setPixel(x, y, Color.WHITE)
        val dng = ImageImport.encode(bmp)
        bmp.recycle()

        val first = tile(dng, 0)
        val second = tile(dng, 1)
        val ref = first.getPixel(200, 128)
        for (y in 0 until 256 step 4) for (x in 0 until 256 step 4) {
            val p = second.getPixel(x, y)
            assertTrue("($x, $y) ${Integer.toHexString(p)} instead of ${Integer.toHexString(ref)}", close(p, ref))
        }
    }

    private fun close(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) <= 4 &&
        abs(Color.green(a) - Color.green(b)) <= 4 && abs(Color.blue(a) - Color.blue(b)) <= 4

    /** JPEG tile [index] from the DNG (little endian, one IFD, tags 324/325). */
    private fun tile(dng: ByteArray, index: Int): Bitmap {
        val b = ByteBuffer.wrap(dng).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = b.getInt(4)
        val n = b.getShort(ifd).toInt()
        fun values(tag: Int): IntArray {
            for (i in 0 until n) {
                val e = ifd + 2 + i * 12
                if (b.getShort(e).toInt() and 0xffff != tag) continue
                val count = b.getInt(e + 4)
                val at = if (count == 1) e + 8 else b.getInt(e + 8)
                return IntArray(count) { b.getInt(at + it * 4) }
            }
            error("tag $tag missing")
        }
        val offset = values(324)[index]
        val size = values(325)[index]
        return BitmapFactory.decodeByteArray(dng, offset, size)
    }
}
