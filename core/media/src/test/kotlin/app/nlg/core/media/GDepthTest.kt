package app.nlg.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO

/** Depth map in the JPEG as GDepth XMP (docs/37). */
class GDepthTest {
    private val recipe = Recipe(film = "warm400", output = "neutral", filters = emptyList(), cross = false, cctK = null)
    private val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 8) + "Exif".toByteArray() + byteArrayOf(0, 0)
    private val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 9, 9, 0xFF.toByte(), 0xD9.toByte())
    private val jpeg = Xmp.insertIntoJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + scan,
        Xmp.app1(recipe, Xmp.Names(), "kurz"))

    /** 300 × 200 ramp, near (1) on the left, far (0) on the right. */
    private val map = DepthMap(300, 200, FloatArray(300 * 200) { i -> 1f - (i % 300) / 299f })

    private class Seg(val marker: Int, val payload: ByteArray)

    private fun segments(b: ByteArray): List<Seg> = buildList {
        var pos = 2
        while (pos + 4 <= b.size && b[pos] == 0xFF.toByte()) {
            val marker = b[pos + 1].toInt() and 0xFF
            if (marker == 0xDA) break
            val len = ((b[pos + 2].toInt() and 0xFF) shl 8) or (b[pos + 3].toInt() and 0xFF)
            add(Seg(marker, b.copyOfRange(pos + 4, pos + 2 + len)))
            pos += len + 2
        }
    }

    private fun Seg.startsWith(h: String) = payload.size > h.length && String(payload, 0, h.length, Charsets.US_ASCII) == h &&
        payload[h.length] == 0.toByte()

    private fun mainPacket(b: ByteArray) = segments(b).single { it.startsWith(Xmp.HEADER) }.payload.let {
        String(it, Xmp.HEADER.length + 1, it.size - Xmp.HEADER.length - 1, Charsets.UTF_8)
    }

    /** Extended packet joined from its chunks, with the GUID of the segments. */
    private fun extended(b: ByteArray): Pair<String, ByteArray> {
        val ext = segments(b).filter { it.startsWith(GDepth.EXT_HEADER) }
        assertTrue(ext.isNotEmpty())
        val head = GDepth.EXT_HEADER.length + 1
        val guid = String(ext[0].payload, head, 32, Charsets.US_ASCII)
        fun int32(p: ByteArray, at: Int) = ((p[at].toInt() and 0xFF) shl 24) or ((p[at + 1].toInt() and 0xFF) shl 16) or
            ((p[at + 2].toInt() and 0xFF) shl 8) or (p[at + 3].toInt() and 0xFF)
        val total = int32(ext[0].payload, head + 32)
        val out = ByteArray(total)
        for (s in ext) {
            assertEquals(guid, String(s.payload, head, 32, Charsets.US_ASCII))
            val off = int32(s.payload, head + 36)
            s.payload.copyInto(out, off, head + 40)
        }
        return guid to out
    }

    @Test
    fun mainPacketNamesTheDepthAndTheExtendedPacket() {
        val out = GDepth.embed(jpeg, map)
        val main = mainPacket(out)
        assertTrue(main.contains("GDepth:Format=\"RangeInverse\""))
        assertTrue(main.contains("GDepth:Near=\"1\"") && main.contains("GDepth:Far=\"100\""))
        assertTrue(main.contains("GDepth:Mime=\"image/png\""))
        assertTrue(main.contains("nlg:Film=\"warm400\""))  // the look stays
        assertFalse("no original image (US 12,052,409)", main.contains("GImage"))
        val (guid, ext) = extended(out)
        val md5 = MessageDigest.getInstance("MD5").digest(ext).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        assertEquals(md5, guid)
        assertTrue(main.contains("xmpNote:HasExtendedXMP=\"$guid\""))
        // EXIF stays first, the image data stays the same
        assertTrue(String(segments(out)[0].payload, 0, 4, Charsets.US_ASCII) == "Exif")
        assertArrayEquals(scan, out.copyOfRange(out.size - scan.size, out.size))
    }

    @Test
    fun depthIsA16BitGreyPngWithNearAtZero() {
        val (_, ext) = extended(GDepth.embed(jpeg, map))
        val data = Regex("GDepth:Data=\"([^\"]+)\"").find(String(ext, Charsets.UTF_8))!!.groupValues[1]
        val img = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(data)))
        assertEquals(300, img.width)
        assertEquals(200, img.height)
        assertEquals(16, img.colorModel.getComponentSize(0))
        assertEquals(1, img.raster.numBands)
        assertEquals(0, img.raster.getSample(0, 100, 0))  // near
        assertEquals(65_535, img.raster.getSample(299, 100, 0))  // far
        assertEquals(GDepth.encodedValue(map.values[150]), img.raster.getSample(150, 0, 0))
    }

    @Test
    fun embeddingAgainReplacesTheDepth() {
        val once = GDepth.embed(jpeg, map)
        val twice = GDepth.embed(once, DepthMap(300, 200, FloatArray(300 * 200) { 0.5f }))
        val main = mainPacket(twice)
        assertEquals(1, Regex("GDepth:Format=").findAll(main).count())
        val (guid, ext) = extended(twice)
        assertTrue(main.contains("xmpNote:HasExtendedXMP=\"$guid\""))
        assertTrue(ext.size < extended(once).second.size)  // the flat map compresses better: only the new one is there
    }

    @Test
    fun largeDepthIsSplitIntoSeveralSegments() {
        val rnd = java.util.Random(7)
        val noisy = DepthMap(400, 300, FloatArray(400 * 300) { rnd.nextFloat() })
        val out = GDepth.embed(jpeg, noisy)
        assertTrue(segments(out).count { it.startsWith(GDepth.EXT_HEADER) } > 1)
        val (guid, ext) = extended(out)
        assertTrue(mainPacket(out).contains("xmpNote:HasExtendedXMP=\"$guid\""))
        assertTrue(String(ext, Charsets.UTF_8).endsWith("</x:xmpmeta>"))
    }

    @Test
    fun depthTakesTheAspectRatioOfThePhoto() {
        // SOF0 of a 3000 × 2000 photo, square map of 100 × 100 like the depth model gives
        val sof = byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0, 11, 8, (2000 shr 8).toByte(), (2000 and 0xFF).toByte(),
            (3000 shr 8).toByte(), (3000 and 0xFF).toByte(), 1, 1, 0x11, 0)
        val photo = Xmp.insertIntoJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + sof + scan,
            Xmp.app1(recipe, Xmp.Names(), "kurz"))
        val square = DepthMap(100, 100, FloatArray(100 * 100) { i -> 1f - (i % 100) / 99f })
        val (_, ext) = extended(GDepth.embed(photo, square))
        val data = Regex("GDepth:Data=\"([^\"]+)\"").find(String(ext, Charsets.UTF_8))!!.groupValues[1]
        val img = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(data)))
        assertEquals(100, img.width)
        assertEquals(66, img.height)
        assertEquals(0, img.raster.getSample(0, 30, 0))  // the ramp stays: near on the left, far on the right
        assertEquals(65_535, img.raster.getSample(99, 30, 0))
        // portrait photo: long side vertical
        val tall = GDepth.toAspect(square, 2000, 3000)
        assertEquals(66, tall.width)
        assertEquals(100, tall.height)
        assertTrue(GDepth.toAspect(square, 500, 500) === square)
    }

    /**
     * Exact layout: XMP and extended segments right after JFIF and EXIF, an earlier extended segment dropped, all other
     * bytes copied unchanged (docs/49 KT-08).
     */
    @Test
    fun embedKeepsTheOtherBytes() {
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        val app0 = b(0xFF, 0xE0, 0, 4, 1, 2)
        val app2 = b(0xFF, 0xE2, 0, 4, 3, 4)
        val oldExt = (GDepth.EXT_HEADER.toByteArray() + b(0, 7)).let { b(0xFF, 0xE1, 0, it.size + 2) + it }
        val input = b(0xFF, 0xD8) + app0 + exif + oldExt + app2 + scan
        val out = GDepth.embed(input, map)
        val head = b(0xFF, 0xD8) + app0 + exif
        val tail = app2 + scan
        assertArrayEquals(head, out.copyOfRange(0, head.size))
        assertArrayEquals(tail, out.copyOfRange(out.size - tail.size, out.size))
        val ours = segments(out).drop(2).dropLast(1)  // between EXIF and APP2
        assertTrue(ours[0].startsWith(Xmp.HEADER))
        assertTrue(ours.drop(1).isNotEmpty() && ours.drop(1).all { it.startsWith(GDepth.EXT_HEADER) })
        assertEquals(out.size, head.size + tail.size + ours.sumOf { it.payload.size + 4 })
    }

    @Test
    fun jpegWithoutXmpGetsAMinimalPacket() {
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + scan
        val main = mainPacket(GDepth.embed(plain, map))
        assertTrue(main.contains("GDepth:Format=\"RangeInverse\""))
    }
}
