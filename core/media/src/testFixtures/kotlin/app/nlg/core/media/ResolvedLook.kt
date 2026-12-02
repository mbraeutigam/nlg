package app.nlg.core.media

import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.LookFields
import org.json.JSONArray
import org.json.JSONObject

/**
 * Snapshot of the resolved engine inputs of a look: core fields, all controls by name
 * ([FilmSettingFields.NAMES]), adjustments as to the engine ([app.nlg.core.presets.Adjustments.engineJson]) and
 * fields that are preserved on writing. Shared source (testFixtures) for LookV1GoldenTest (core/media)
 * and LookMemoryTest (feature/viewfinder).
 */
object ResolvedLook {
    fun of(look: LookFields, settings: FilmSettings?, unknown: Map<String, Any?>): String =
        of(look.film, look.output, look.filters, look.aging, look.cross, look.cctK, look.adjustments, settings, unknown)

    fun of(film: String, output: String?, filters: List<String>, aging: String?, cross: Boolean, cctK: Double?,
           adjustments: Adjustments, settings: FilmSettings?, unknown: Map<String, Any?>): String {
        val lines = mutableListOf<String>()
        lines += "\"film\": ${value(film)}"
        lines += "\"output\": ${value(output)}"
        lines += "\"filters\": ${value(filters)}"
        lines += "\"aging\": ${value(aging)}"
        lines += "\"cross\": ${value(cross)}"
        lines += "\"cctK\": ${value(cctK)}"
        lines += "\"settings\": " + (settings?.toEngineArray()?.let { v ->
            FilmSettingFields.NAMES.indices.joinToString(",\n", "{\n", "\n  }") { i ->
                "    ${JSONObject.quote(FilmSettingFields.NAMES[i])}: ${v[i].toDouble()}"
            }
        } ?: "null")
        lines += "\"engineAdjust\": ${adjustments.engineJson()?.let { value(JSONObject(it)) } ?: "null"}"
        lines += "\"unknown\": ${value(unknown)}"
        return lines.joinToString(",\n", "{\n", "\n}\n") { "  $it" }
    }

    /** JSON of a value; objects with sorted keys, so that the text does not depend on the JSON library. */
    private fun value(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is String -> JSONObject.quote(v)
        is Boolean -> v.toString()
        is Float -> v.toDouble().toString()
        is Number -> JSONObject.numberToString(v)
        is JSONObject -> value(v.keys().asSequence().associateWith { v.get(it) })
        is JSONArray -> value((0 until v.length()).map { v.get(it) })
        is Map<*, *> -> v.entries.sortedBy { it.key.toString() }
            .joinToString(", ", "{", "}") { "${JSONObject.quote(it.key.toString())}: ${value(it.value)}" }
        is List<*> -> v.joinToString(", ", "[", "]") { value(it) }
        else -> error("Value type ${v::class}")
    }

    /** [name] (column Name of the field table) is at its default ([FilmSettingFields.DEFAULTS]). */
    private fun isDefault(name: String, v: Any?): Boolean {
        val i = FilmSettingFields.NAMES.indexOf(name)
        return i >= 0 && v is Number && v.toDouble() == FilmSettingFields.DEFAULTS[i].toDouble()
    }

    /** Differences between two snapshots; numbers must be bit-identical as Double. */
    fun diff(expected: Any?, actual: Any?, path: String): List<String> = when {
        expected is JSONObject && actual is JSONObject ->
            (expected.keys().asSequence() + actual.keys().asSequence()).toSortedSet().flatMap { k ->
                // A control without legacy (name with a dot) that did not exist at recording time is no difference
                // at its default; a missing old name (without a dot) stays one
                val newKnob = '.' in k && path.endsWith(".settings")
                if (!expected.has(k) && newKnob && isDefault(k, actual.get(k))) emptyList()
                else if (!expected.has(k) || !actual.has(k)) listOf("$path.$k: missing on one side")
                else diff(expected.get(k), actual.get(k), "$path.$k")
            }
        expected is JSONArray && actual is JSONArray ->
            if (expected.length() != actual.length()) listOf("$path: length ${expected.length()} instead of ${actual.length()}")
            else (0 until expected.length()).flatMap { diff(expected.get(it), actual.get(it), "$path[$it]") }
        expected is Number && actual is Number ->
            if (expected.toDouble().toRawBits() == actual.toDouble().toRawBits()) emptyList()
            else listOf("$path: expected $expected, read $actual")
        else -> if (expected == actual) emptyList() else listOf("$path: expected $expected, read $actual")
    }
}
