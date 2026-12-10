package app.nlg.core.media

import java.util.Locale

/**
 * Look of the photo in the JPEG's metadata (docs/09 §3.6): a readable short form (EXIF ImageDescription and
 * XMP dc:description) and all settings as XMP fields in the namespace `nlg:`, plus the complete recipe
 * as JSON. Without location and without storage locations on the device: The recipe in the JPEG may be shared with the photo.
 */
object Xmp {
    const val NS = "https://nlg.app/ns/1.0/"
    internal const val HEADER = "http://ns.adobe.com/xap/1.0/"
    /** Largest payload of an APP1 segment (65,535 − length − header). */
    private const val MAX_PACKET = 65_000

    /** Display names for the recipe (from the film library); null = only the short names. */
    data class Names(
        val film: String? = null,
        val output: String? = null,
        val preset: String? = null,
        val filters: List<String> = emptyList(),
        val aging: String? = null,
        val modules: List<String> = emptyList(),
    )

    /** Labels of the short form (translated from the app's resources). */
    data class Labels(
        val exposure: String = "Exposure",
        val contrast: String = "Contrast",
        val grain: String = "Grain",
        val shadows: String = "Shadows",
        val cross: String = "Cross",
        val light: String = "Light",
    )

    /** Short form, e.g. "Warm 400 · Neutral-Scan · Push +1 · Belichtung +0,7 EV". */
    fun summary(recipe: Recipe, names: Names, labels: Labels = Labels(), locale: Locale = Locale.getDefault()): String {
        fun one(k: String) = recipe.settings[k]
        fun f(v: Float, digits: Int, sign: Boolean) = String.format(locale, if (sign) "%+.${digits}f" else "%.${digits}f", v)
        val parts = buildList {
            names.preset?.let { add("„$it“") }
            add(names.film ?: recipe.film)
            // Strength of the preset (docs/27 §5): "Warm 400 · 70 %" or "· 150 %"
            one("core.strength")?.takeIf { kotlin.math.abs(it - 1f) >= 0.005f }?.let { add("${kotlin.math.round(it * 100f).toInt()} %") }
            add(names.output ?: recipe.output)
            if (recipe.cross) add(labels.cross)
            addAll(names.filters.ifEmpty { recipe.filters })
            (names.aging ?: recipe.aging)?.let { add(it) }
            addAll(names.modules.ifEmpty { recipe.adjustments.modules })
            recipe.cctK?.let { add("${labels.light} ${it.toInt()} K") }
            one("core.push")?.takeIf { it != 0f }?.let { add("Push ${f(it, 1, true).trimZero()}") }
            one("core.ev")?.takeIf { it != 0f }?.let { add("${labels.exposure} ${f(it, 1, true)} EV") }
            one("core.contrast")?.takeIf { it != 1f }?.let { add("${labels.contrast} ${f(it, 2, false)}") }
            one("grain.strength")?.takeIf { it != 1f }?.let { add("${labels.grain} ${f(it, 2, false)}") }
            one("core.shadows")?.takeIf { it != 0f }?.let { add("${labels.shadows} ${f(it, 2, true)}") }
        }
        return parts.joinToString(" · ")
    }

    private fun String.trimZero() = replace(Regex("[.,]0$"), "")

    /** Only 7-bit ASCII for EXIF (ImageDescription is ASCII); umlauts transliterated, the rest omitted. */
    fun ascii(s: String): String = buildString {
        for (ch in s) when (ch) {
            'ä' -> append("ae"); 'ö' -> append("oe"); 'ü' -> append("ue"); 'Ä' -> append("Ae"); 'Ö' -> append("Oe")
            'Ü' -> append("Ue"); 'ß' -> append("ss"); '·' -> append("|"); '„', '“', '”' -> append('"'); '−' -> append('-')
            else -> if (ch.code in 32..126) append(ch)
        }
    }

    /** Recipe for embedding: without location, device paths and result of the development. */
    fun shareableRecipe(recipe: Recipe): String =
        recipe.copy(location = null, developed = emptyMap(), exposures = emptyList()).toJson().toString()

    /** XMP packet (UTF-8, without APP1 header). */
    fun packet(recipe: Recipe, names: Names, summary: String, withRecipe: Boolean = true): String {
        val fields = linkedMapOf<String, String>()
        fields["Film"] = recipe.film
        names.film?.let { fields["FilmName"] = it }
        fields["Output"] = recipe.output
        names.output?.let { fields["OutputName"] = it }
        recipe.userPreset?.let { fields["Preset"] = it }
        names.preset?.let { fields["PresetName"] = it }
        if (recipe.filters.isNotEmpty()) fields["Filters"] = recipe.filters.joinToString(",")
        recipe.aging?.let { fields["Aging"] = it }
        fields["Cross"] = recipe.cross.toString()
        recipe.cctK?.let { fields["SceneLightK"] = String.format(Locale.ROOT, "%.0f", it) }
        if (recipe.adjustments.modules.isNotEmpty()) fields["Modules"] = recipe.adjustments.modules.joinToString(",")
        // One field per live control under its qualified name, e.g. nlg:Setting.core.ev
        recipe.settings.toSortedMap().forEach { (k, v) -> fields["Setting." + k] = String.format(Locale.ROOT, "%.4g", v) }
        recipe.hdr?.let { fields["HdrMethod"] = it.method; fields["HdrFrames"] = it.frames.toString() }
        recipe.zoom?.let { fields["Zoom"] = String.format(Locale.ROOT, "%.2f", it.ratio) }
        if (withRecipe) fields["Recipe"] = shareableRecipe(recipe)
        val attrs = fields.entries.joinToString("\n    ") { (k, v) -> "nlg:$k=\"${esc(v)}\"" }
        return """<?xpacket begin="${'﻿'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:dc="http://purl.org/dc/elements/1.1/"
    xmlns:xmp="http://ns.adobe.com/xap/1.0/"
    xmlns:nlg="$NS"
    xmp:CreatorTool="NLG"
    $attrs>
   <dc:description><rdf:Alt><rdf:li xml:lang="x-default">${esc(summary)}</rdf:li></rdf:Alt></dc:description>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
    }

    /** Content of the APP1 segment; the recipe is dropped if the package otherwise does not fit into a segment. */
    fun app1(recipe: Recipe, names: Names, summary: String): ByteArray {
        var xml = packet(recipe, names, summary).toByteArray(Charsets.UTF_8)
        if (xml.size > MAX_PACKET) xml = packet(recipe, names, summary, withRecipe = false).toByteArray(Charsets.UTF_8)
        return HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + xml
    }

    /**
     * Put an XMP segment into a JPEG: replaces an existing one, otherwise directly after EXIF (or JFIF). The result is
     * one presized array; the parts are copied once (docs/49 KT-08).
     */
    fun insertIntoJpeg(jpeg: ByteArray, app1: ByteArray): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "no JPEG" }
        // Plan: ranges of jpeg to copy, -1 marks the place of the XMP segment
        val starts = ArrayList<Int>()
        val lengths = ArrayList<Int>()
        fun keep(from: Int, len: Int) { starts += from; lengths += len }
        keep(0, 2)
        var pos = 2
        var written = false
        fun segment() { keep(-1, app1.size + 4); written = true }
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val isXmp = marker == 0xE1 && len >= HEADER.length + 2 &&
                String(jpeg, pos + 4, HEADER.length, Charsets.US_ASCII) == HEADER
            val isExifOrJfif = marker == 0xE0 || (marker == 0xE1 && String(jpeg, pos + 4, 4, Charsets.US_ASCII) == "Exif")
            when {
                isXmp -> if (!written) segment()
                isExifOrJfif -> keep(pos, len + 2)
                else -> {
                    if (!written) segment()
                    keep(pos, len + 2)
                }
            }
            pos += len + 2
        }
        if (!written) segment()
        keep(pos, jpeg.size - pos)
        val out = ByteArray(lengths.sum())
        var at = 0
        for (i in starts.indices) {
            val from = starts[i]
            if (from < 0) {
                out[at] = 0xFF.toByte()
                out[at + 1] = 0xE1.toByte()
                out[at + 2] = ((app1.size + 2) shr 8).toByte()
                out[at + 3] = ((app1.size + 2) and 0xFF).toByte()
                app1.copyInto(out, at + 4)
            } else {
                jpeg.copyInto(out, at, from, from + lengths[i])
            }
            at += lengths[i]
        }
        return out
    }

    private fun esc(s: String) = xmlChars(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace("\n", "&#10;")

    /**
     * Drops the characters XML 1.0 does not allow (control characters, lone surrogates, U+FFFE/U+FFFF): One of them,
     * e.g. in a preset name, made the whole packet invalid, and other programs rejected it.
     */
    internal fun xmlChars(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                append(c).append(s[i + 1])
                i += 2
                continue
            }
            if (c == '\t' || c == '\n' || c == '\r' || c in '\u0020'..'\uD7FF' || c in '\uE000'..'\uFFFD') append(c)
            i++
        }
    }
}
