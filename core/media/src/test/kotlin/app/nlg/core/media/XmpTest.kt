package app.nlg.core.media

import app.nlg.core.presets.Adjustments
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Look in the metadata of the JPEG (docs/09 §3.6). */
class XmpTest {
    private val recipe = Recipe(
        film = "warm400", output = "neutral", filters = listOf("gelb"), cross = false, cctK = 4300.0,
        settings = mapOf("core.ev" to 0.7f, "core.push" to 1f, "core.contrast" to 1f, "grain.strength" to 1.5f,
            "core.shadows" to 0f, "core.filtration_cc_0" to 0f, "core.filtration_cc_1" to 5f, "core.filtration_cc_2" to 10f),
        adjustments = Adjustments(modules = listOf("rand-nachbelichten")),
        userPreset = "p1",
        location = Exif.Location(53.5, 10.0),
        developed = mapOf("jpeg" to "content://media/1"),
    )
    private val names = Xmp.Names(film = "Warm 400", output = "Neutral-Scan", preset = "Herbst & Nebel",
        filters = listOf("Gelb"), modules = listOf("Rand nachbelichten"))

    @Test
    fun summaryNamesTheLookAndChangedSliders() {
        val s = Xmp.summary(recipe, names, Xmp.Labels(exposure = "Belichtung", grain = "Korn", light = "Licht"), Locale.GERMANY)
        assertEquals("„Herbst & Nebel“ · Warm 400 · Neutral-Scan · Gelb · Rand nachbelichten · Licht 4300 K · Push +1 · " +
            "Belichtung +0,7 EV · Korn 1,50", s)
        assertEquals("\"Herbst & Nebel\" | Warm 400", Xmp.ascii("„Herbst & Nebel“ · Warm 400"))
    }

    @Test
    fun packetHoldsAllSettingsAndTheRecipeWithoutLocation() {
        val xml = Xmp.packet(recipe, names, "kurz")
        assertTrue(xml.contains("nlg:Film=\"warm400\""))
        assertTrue(xml.contains("nlg:PresetName=\"Herbst &amp; Nebel\""))
        assertTrue(xml.contains("nlg:Setting.core.filtration_cc_1=\"5.000\""))
        assertTrue(xml.contains("nlg:Setting.core.filtration_cc_2=\"10.00\""))
        assertTrue(xml.contains("nlg:Setting.core.ev=\"0.7000\""))
        assertFalse(xml.contains("nlg:Setting.ev="))
        val json = JSONObject(Xmp.shareableRecipe(recipe))
        assertFalse("location in the recipe", json.has("location"))
        assertEquals(0, json.getJSONObject("developed").length())
        assertEquals("warm400", json.getString("film"))
    }

    @Test
    fun insertsBehindExifAndReplacesAnOldPacket() {
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 8) + "Exif".toByteArray() + byteArrayOf(0, 0)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 9, 9)
        val app1 = Xmp.app1(recipe, names, "kurz")
        val once = Xmp.insertIntoJpeg(jpeg, app1)
        assertEquals(jpeg.size + app1.size + 4, once.size)
        assertEquals(0xE1, once[2 + exif.size + 1].toInt() and 0xFF)  // directly after EXIF
        val twice = Xmp.insertIntoJpeg(once, app1)
        assertEquals(once.size, twice.size)  // replaced, not doubled
    }

    /** Exact layout: XMP after JFIF, before the other segments; the rest is copied unchanged (docs/49 KT-08). */
    @Test
    fun insertIntoJpegKeepsTheOtherBytes() {
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        val soi = b(0xFF, 0xD8)
        val app0 = b(0xFF, 0xE0, 0, 4, 1, 2)
        val app2 = b(0xFF, 0xE2, 0, 4, 3, 4)
        val rest = b(0xFF, 0xDA, 0, 2, 9, 9, 0xFF, 0xD9)
        val app1 = b(5, 6, 7)
        val expected = soi + app0 + b(0xFF, 0xE1, 0, 5) + app1 + app2 + rest
        assertArrayEquals(expected, Xmp.insertIntoJpeg(soi + app0 + app2 + rest, app1))
    }

    /** A control character in a name made the packet invalid XML (audit 2026-12-01). */
    @Test
    fun charactersXmlForbidsAreDropped() {
        assertEquals("a\tb\nc\rd", Xmp.xmlChars("a\tb\nc\rd"))
        assertEquals("ab", Xmp.xmlChars("a\u0001\u0000\u001Fb"))
        assertEquals("x\uD83C\uDF9Ey", Xmp.xmlChars("x\uD83C\uDF9Ey"))  // valid pair stays
        assertEquals("xy", Xmp.xmlChars("x\uD83Cy\uDF9E"))  // lone surrogates go
        assertEquals("\uE000\uFFFD", Xmp.xmlChars("\uE000\uFFFD\uFFFE\uFFFF"))

        val xml = Xmp.packet(recipe, names.copy(preset = "Herbst\u0001 & Nebel\u0008 \uD83C\uDF42"), "kurz\u0002")
        assertFalse(xml.contains('\u0001') || xml.contains('\u0002') || xml.contains('\u0008'))
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml)))
        val d = doc.getElementsByTagNameNS("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "Description").item(0)
            as org.w3c.dom.Element
        assertEquals("Herbst & Nebel \uD83C\uDF42", d.getAttributeNS(Xmp.NS, "PresetName"))
    }
}
