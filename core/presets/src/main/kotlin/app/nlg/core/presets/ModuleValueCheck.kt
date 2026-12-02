package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import java.util.Locale

/**
 * Check of block values (moduleValues) from foreign sources, same rules and messages as
 * check_module_content in the engine (engine/src/film/module_bake.h) and in the lab (lab/nlglab/module_bake.py); the
 * shared cases are in lab/tests/data/module_values_cases.json.
 */
object ModuleValueCheck {
    /** Longest excerpt of a foreign text in the message "choice … not allowed" (code points). */
    const val MAX_ECHO = 40

    /** [text] for messages: at most [MAX_ECHO] code points, otherwise shortened with "…" (like engine and lab). */
    fun echo(text: String): String =
        if (text.codePointCount(0, text.length) <= MAX_ECHO) text
        else text.substring(0, text.offsetByCodePoints(0, MAX_ECHO)) + "…"

    /**
     * Content of a block value (kind Double, Boolean, String or List): text only from the choices of its parameter
     * (without an enum parameter of a selectable module no text), list only with a schema in
     * [ModuleCatalog.LIST_SCHEMAS] ([checkList]). Numbers must be finite. Throws [IllegalArgumentException] with the
     * message of engine and lab.
     */
    fun checkContent(key: String, value: Any?) {
        when (value) {
            is Double -> require(value.isFinite()) { "Value $key: number expected" }
            is String -> {
                val p = ModuleCatalog.byPackKey(key)?.takeIf { it.kind == ParamKind.ENUM && isSelectable(it.module) }
                require(p != null && value in p.choices) { "$key: choice ${echo(value)} not allowed" }
            }
            is List<*> -> {
                val schema = ModuleCatalog.LIST_SCHEMAS[key]
                require(schema != null) { "$key: list not allowed" }
                checkList(key, value, schema)
            }
        }
    }

    /**
     * Block value of a shared preset: for a catalog parameter the kind must match (number, switch or
     * number, text from choices, list), numbers are clamped to its range (R48), a number for a switch becomes
     * the switch (≠ 0 = on, like engine and lab). Messages like the engine ("<key>: type mismatch (expected …)").
     * A pack key without a parameter of a selectable module is rejected ("<key>: unknown value" like the
     * engine); [LookFile.read] yields none, there unknown names stay unknown. Throws
     * [IllegalArgumentException].
     */
    fun forImport(key: String, value: Any): Any {
        val p = ModuleCatalog.byPackKey(key)?.takeIf { isSelectable(it.module) }
            ?: throw IllegalArgumentException("$key: unknown value")
        val (ok, want) = when (p.kind) {
            ParamKind.NUMBER -> (value is Double) to "number"
            ParamKind.BOOL -> (value is Boolean || value is Double) to "switch"
            ParamKind.ENUM -> (value is String) to "text"
            ParamKind.LIST -> (value is List<*>) to "list"
            ParamKind.VEC3, ParamKind.COLOR -> false to p.kind.name.lowercase()
        }
        require(ok) { "$key: type mismatch (expected $want)" }
        checkContent(key, value)
        if (p.kind == ParamKind.BOOL && value is Double) return value != 0.0
        return clampToRange(key, value)
    }

    /**
     * Largest magnitude of a live control without a range in the catalog: the engine computes exp2/pow unclamped, extreme
     * values would yield inf/NaN.
     */
    const val MAX_LIVE = 1e5f

    /**
     * Live control [name] = [x] clamped to its range in the catalog (R48), without a range to ±[MAX_LIVE]; null if
     * [x] is not finite. Values in range stay unchanged. Used on import and when stored presets are read.
     */
    fun clampLive(name: String, x: Float): Float? {
        if (!x.isFinite()) return null
        val r = ModuleCatalog.param(name)?.range ?: return x.coerceIn(-MAX_LIVE, MAX_LIVE)
        return x.toDouble().coerceIn(r).toFloat()
    }

    /** [clampLive] for every control; controls with a value that is not finite are dropped (default applies). */
    fun clampLive(live: Map<String, Float>): Map<String, Float> =
        buildMap { live.forEach { (k, x) -> clampLive(k, x)?.let { put(k, it) } } }

    /** Block value under the pack [key]: a number clamped to the range of its catalog parameter, anything else unchanged. */
    fun clampToRange(key: String, value: Any): Any {
        val r = ModuleCatalog.byPackKey(key)?.range
        return if (value is Double && r != null) value.coerceIn(r) else value
    }

    private fun isSelectable(module: String) = ModuleCatalog.MODULES.any { it.id == module && it.selectable }

    /**
     * List of a block value against its [schema] (from `items` in module.yaml, Plan 5b), like check_list in the engine
     * and in the lab: at most [ListSchema.maxItems] elements, each an object, the fields in schema order. An
     * optional field may be missing (default of the module), further fields in the element are ignored. Throws
     * [IllegalArgumentException] with the first message.
     */
    fun checkList(key: String, value: List<*>, schema: ListSchema) {
        require(value.size <= schema.maxItems) { "$key: at most ${schema.maxItems} ${schema.nounPlural}" }
        value.forEachIndexed { i, item ->
            val where = "$key[$i]"
            require(item is Map<*, *>) { "$where: ${schema.noun} must be an object" }
            schema.fields.forEach { checkField(item, it, where) }
        }
    }

    /** Bound in messages: at most three decimal places, without trailing zeros (like bound_text in engine and lab). */
    fun boundText(x: Double): String = String.format(Locale.ROOT, "%.3f", x).trimEnd('0').trimEnd('.')

    private fun rangeText(r: ClosedFloatingPointRange<Double>) = "${boundText(r.start)} to ${boundText(r.endInclusive)}"

    private fun choicesText(c: List<String>) =
        if (c.size == 1) c[0] else c.dropLast(1).joinToString(", ") + " or " + c.last()

    private fun checkField(item: Map<*, *>, f: ListField, where: String) {
        if (!item.containsKey(f.name) && f.optional) return  // default of the module
        val v = item[f.name]  // if a required field is missing, the check of its kind reports it
        val at = "$where.${f.name}"
        when (f.kind) {
            ListFieldKind.NUMBER -> {
                val r = f.range!!
                require(v is Double && v.isFinite() && v in r) { "$at: number in ${rangeText(r)} expected" }
            }
            ListFieldKind.ENUM -> require(v is String && v in f.choices) { "$at: ${choicesText(f.choices)} expected" }
            ListFieldKind.POINTS -> {
                require(v is List<*> && v.size in f.minCount..f.maxCount) {
                    "$at: ${f.minCount} to ${f.maxCount} points expected"
                }
                val r = f.range!!
                val unit = if (f.unit.isEmpty()) "" else " ${f.unit}"
                v.forEachIndexed { j, p ->
                    require(p is List<*> && p.size == 2 && p.all { it is Double && it.isFinite() && it in r }) {
                        "$at[$j]: point [x, y] in ${rangeText(r)}$unit expected"
                    }
                }
            }
        }
    }
}
