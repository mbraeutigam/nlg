package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import app.nlg.core.media.TiffWriter.bytes
import app.nlg.core.media.TiffWriter.longs
import app.nlg.core.media.TiffWriter.rationals
import app.nlg.core.media.TiffWriter.shorts
import app.nlg.core.media.TiffWriter.srationals
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Take a finished photo (JPEG, PNG, HEIC …) as a capture: The image is stored as a lossy LinearRaw DNG
 * (JPEG tiles 8 bit, LinearizationTable = sRGB curve, color matrix XYZ → linear sRGB, white D65), as
 * the engine and lab already read it (lab raw.write_dng_lossy, parity cases lossy_*). After that it is a photo like any
 * other: gallery, development space, recipe. Highlights that are already white in the photo stay white. Metadata (EXIF, GPS)
 * are not taken over; the orientation (rotation) is already applied when decoding.
 */
object ImageImport {

    /** The file is not a readable image. */
    class NotImageException(cause: Throwable? = null) : IllegalArgumentException("not an image", cause)

    /** Largest long side of the import (memory; photos with more pixels are downscaled). */
    const val MAX_LONG_SIDE = 6000
    private const val TILE = 256
    private const val QUALITY = 95

    /** Takes [uri] as a new capture with [recipe] and returns the DNG in the store. */
    fun import(context: Context, uri: Uri, recipe: Recipe): File {
        val bitmap = decode(context, uri)
        val store = DevelopService.get(context).store
        val dng = store.newShot()
        try {
            store.saveImported(dng, recipe) { tmp ->
                tmp.writeBytes(encode(bitmap))
            }
        } finally {
            bitmap.recycle()
        }
        return dng
    }

    /** Decodes to sRGB, 8 bit, upright; images that are too large are downscaled to [maxLongSide]. */
    fun decode(context: Context, uri: Uri, maxLongSide: Int = MAX_LONG_SIDE): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            val long = maxOf(info.size.width, info.size.height)
            if (long > maxLongSide) {
                val f = maxLongSide.toFloat() / long
                // At least 1 px: a very narrow image (20000 × 1) would otherwise get a side of 0
                d.setTargetSize((info.size.width * f).roundToInt().coerceAtLeast(1),
                    (info.size.height * f).roundToInt().coerceAtLeast(1))
            }
        }.let { b ->
            if (b.config == Bitmap.Config.ARGB_8888) b
            // 16-bit images come as RGBA_F16 (8 bytes per pixel): release them right after the copy
            else try { b.copy(Bitmap.Config.ARGB_8888, false) ?: error("copy failed") } finally { b.recycle() }
        }
    } catch (t: Throwable) {
        throw NotImageException(t)
    }

    /** sRGB curve (8 bit → linear, 16 bit), tag LinearizationTable. */
    fun linearization(): IntArray = IntArray(256) { i ->
        val c = i / 255.0
        val lin = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        (lin * 65535.0).roundToInt()
    }

    /** XYZ (D65) → linear sRGB (IEC 61966-2-1), tag ColorMatrix1. */
    private val XYZ_TO_SRGB = doubleArrayOf(
        3.2404542, -1.5371385, -0.4985314,
        -0.9692660, 1.8760108, 0.0415560,
        0.0556434, -0.2040259, 1.0572252,
    )

    /** DNG file (little endian, one IFD) from the image. */
    fun encode(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val tilesX = (w + TILE - 1) / TILE
        val tilesY = (h + TILE - 1) / TILE
        val blocks = ArrayList<ByteArray>(tilesX * tilesY)
        val tile = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        for (ty in 0 until tilesY) for (tx in 0 until tilesX) {
            val x0 = tx * TILE
            val y0 = ty * TILE
            val cw = minOf(TILE, w - x0)
            val ch = minOf(TILE, h - y0)
            // Clear like the fresh first tile, otherwise the previous tile shows through transparent pixels
            tile.eraseColor(Color.TRANSPARENT)
            canvas.drawBitmap(bitmap, Rect(x0, y0, x0 + cw, y0 + ch), Rect(0, 0, cw, ch), null)
            // Fill the edge of the tile with the last column or row (no dark fringe from the JPEG blocks)
            if (cw < TILE) canvas.drawBitmap(tile, Rect(cw - 1, 0, cw, ch), Rect(cw, 0, TILE, ch), null)
            if (ch < TILE) canvas.drawBitmap(tile, Rect(0, ch - 1, TILE, ch), Rect(0, ch, TILE, TILE), null)
            blocks += ByteArrayOutputStream().also { tile.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
        }
        tile.recycle()

        val head = dngHeader(w, h, IntArray(blocks.size) { blocks[it].size })
        val out = ByteArrayOutputStream(head.size + blocks.sumOf { it.size + (it.size and 1) })
        out.write(head)
        for (b in blocks) {
            out.write(b)
            if (b.size and 1 == 1) out.write(0)
        }
        return out.toByteArray()
    }

    /** Header and IFD of the DNG for tiles of sizes [blockSizes]; the tiles follow directly (padded to even length). */
    internal fun dngHeader(w: Int, h: Int, blockSizes: IntArray): ByteArray {
        val lin = linearization()
        fun srat(v: Double) = Pair((v * 10000).roundToInt().toLong(), 10000L)
        val tags = listOf(
            longs(254, 0), longs(256, w.toLong()), longs(257, h.toLong()),
            shorts(258, 8, 8, 8), shorts(259, 34892), shorts(262, 34892), shorts(274, 1),
            shorts(277, 3), shorts(284, 1),
            longs(322, TILE.toLong()), longs(323, TILE.toLong()),
            longs(324, *LongArray(blockSizes.size)), longs(325, *blockSizes.map { it.toLong() }.toLongArray()),
            bytes(50706, byteArrayOf(1, 4, 0, 0)),
            shorts(50712, *lin), longs(50714, 0), longs(50717, 65535),
            srationals(50721, *XYZ_TO_SRGB.map(::srat).toTypedArray()),
            rationals(50728, *Array(3) { Pair(1L, 1L) }),
            shorts(50778, 21),  // D65
        )
        val head = header(tags, IntArray(0))
        var pos = head.size
        val offsets = IntArray(blockSizes.size) { i -> pos.also { pos += blockSizes[i] + (blockSizes[i] and 1) } }
        return header(tags, offsets)
    }

    /** Header, IFD and additional values; [offsets] fills TileOffsets (324). */
    private fun header(tags: List<TiffWriter.Entry>, offsets: IntArray): ByteArray {
        val filled = if (offsets.isEmpty()) tags else tags.map { t ->
            if (t.tag == 324) longs(324, *LongArray(offsets.size) { offsets[it].toLong() }) else t
        }
        return TiffWriter.HEADER + TiffWriter.ifd(filled, 8)
    }
}
