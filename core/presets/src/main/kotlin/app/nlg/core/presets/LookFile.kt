package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Look in format 3 (recipe, own and shared preset; without a pack): `settings` is a flat map name → value
 * (number, bool, text, list), `modules` the module IDs in recipe order, `variants` module → variant, `groups` as
 * before (group → film). The names come from the module catalog ([ModuleCatalog]); internally pack keys and
 * variant IDs stay ([Adjustments], scope cut 2 in Plan 4a). Unknown names and modules are preserved (Spec §5.4).
 */
object LookFile {
    const val MAJOR = 3

    /** Core fields of the look (scope cut 13): filter IDs, film aging, cross processing. */
    const val FILTERS = "core.filters"
    const val FILM_AGING = "core.film_aging"
    const val CROSS_PROCESS = "core.cross_process"
    val CORE_NAMES: List<String> = listOf(FILTERS, FILM_AGING, CROSS_PROCESS)

    private const val STRENGTH = "core.strength"

    /**
     * Content of a look: [live] the live controls by name (only those in the file; missing = default), [adjustments]
     * groups, baked values, blocks and block values as in the app, [core] the core fields, [unknown] everything this
     * version does not know.
     */
    data class Values(val live: Map<String, Float>, val adjustments: Adjustments, val core: CoreFields, val unknown: Unknown)

    data class CoreFields(val filters: List<String> = emptyList(), val filmAging: String? = null, val crossProcess: Boolean = false)

    /**
     * Unknown things from the file, written back unchanged: names in settings (values like JSON: Double, Boolean,
     * String, List, Map, null), entries in modules and entries in variants that belong to no known module (values
     * raw as in settings, even if they are not text; likewise entries in modules that are not text).
     * [modulesAt] counts for each entry of [modules] the known modules before it (its position); if the value is missing, the
     * entry comes after all known ones.
     */
    data class Unknown(
        val settings: Map<String, Any?> = emptyMap(),
        val modules: List<Any?> = emptyList(),
        val variants: Map<String, Any?> = emptyMap(),
        val modulesAt: List<Int> = emptyList(),
    )

    /**
     * Major version from "nlg.recipe/N" (also "N.M", any prefix) or a value without a slash ("3", "3.1");
     * if it is missing or not a number, 1 applies.
     */
    fun major(format: String?): Int =
        format?.substringAfterLast('/')?.substringBefore('.')?.trim()?.toIntOrNull() ?: 1

    /** Major version of the field format of [o]: text like [major], number (e.g. `"format": 3`) as an integer; if missing, 1 applies. */
    fun majorOf(o: JSONObject): Int = when (val f = if (o.isNull("format")) null else o.get("format")) {
        null -> 1
        is Number -> f.toDouble().takeIf { it.isFinite() }?.toInt() ?: 1
        else -> major(f.toString())
    }

    /**
     * Splits [o] (format 3) according to the catalog: live controls → [Values.live] (bool as 0/1), baked values and lab values of non-
     * selectable modules → [Adjustments.values], parameters of selectable modules → [Adjustments.moduleValues] (each under
     * the pack key), core fields → [Values.core], modules with variants → [Adjustments.modules] (variant IDs),
     * a selectable module without an entry in variants → [Adjustments.modules] (module ID, the engine fills in the
     * default values). A module with an unknown variant or a non-selectable module stays unknown, likewise
     * lab parameters of non-selectable modules (the engine does not accept them). Block values are checked by
     * [ModuleValueCheck.checkContent]. Only core.strength is limited (0 … 2), nothing else. Every error (also a
     * wrong JSON type) is an [IllegalArgumentException].
     */
    fun read(o: JSONObject): Values = try {
        readChecked(o)
    } catch (e: JSONException) {
        throw IllegalArgumentException(e.message, e)
    }

    private fun readChecked(o: JSONObject): Values {
        val live = LinkedHashMap<String, Float>()
        val values = LinkedHashMap<String, Any>()
        val moduleValues = LinkedHashMap<String, Any>()
        val unknownSettings = LinkedHashMap<String, Any?>()
        var core = CoreFields()
        val selectable = ModuleCatalog.MODULES.filter { it.selectable }.map { it.id }.toSet()

        val s = o.optJSONObject("settings") ?: JSONObject()
        for (k in s.keys()) {
            val x = s.get(k)
            val p = ModuleCatalog.param(k)
            when {
                k == FILTERS -> core = core.copy(filters = when (x) {
                    JSONObject.NULL -> emptyList()
                    is JSONArray -> List(x.length()) { x.getString(it) }
                    else -> throw IllegalArgumentException("settings.$k: list expected")
                })
                k == FILM_AGING -> core = core.copy(filmAging = when (x) {
                    JSONObject.NULL -> null
                    is String -> x.takeIf { it.isNotEmpty() }
                    else -> throw IllegalArgumentException("settings.$k: text expected")
                })
                k == CROSS_PROCESS -> core = core.copy(crossProcess = when (x) {
                    JSONObject.NULL -> false
                    is Boolean -> x
                    else -> throw IllegalArgumentException("settings.$k: switch expected")
                })
                p == null -> unknownSettings[k] = Adjustments.fromJsonValue(x)
                p.art == ParamArt.LIVE -> live[k] = when (x) {
                    // A finite value beyond Float stays finite (±Float.MAX_VALUE), so the range clamp can catch it
                    is Number -> x.toDouble().let { d ->
                        if (d.isFinite()) d.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat() else d.toFloat()
                    }
                    is Boolean -> if (x) 1f else 0f
                    else -> throw IllegalArgumentException("settings.$k: number expected")
                }
                // The engine does not accept parameters without a pack key: keep as unknown
                p.packKey == null -> unknownSettings[k] = Adjustments.fromJsonValue(x)
                p.module in selectable -> moduleValues[p.packKey] = when (x) {
                    is Boolean, is String, is JSONArray -> Adjustments.fromJsonValue(x)!!
                    is Number -> x.toDouble().also { require(it.isFinite()) { "settings.$k: number expected" } }
                    else -> throw IllegalArgumentException("settings.$k: type not allowed")  // null, object
                }.also { ModuleValueCheck.checkContent(p.packKey, it) }
                // The engine does not accept lab values of non-selectable modules (only baked values): keep as unknown
                p.art == ParamArt.LAB -> unknownSettings[k] = Adjustments.fromJsonValue(x)
                else -> values[p.packKey] = when (x) {  // like Adjustments.fromJson
                    is Boolean -> x
                    is Number -> x.toDouble()
                    else -> x.toString()
                }
            }
        }
        live[STRENGTH]?.let { live[STRENGTH] = it.coerceIn(0f, 2f) }

        val vars = o.optJSONObject("variants")
        val known = ArrayList<String>()
        val knownModules = HashSet<String>()
        val unknownModules = ArrayList<Any?>()
        val modulesAt = ArrayList<Int>()
        o.optJSONArray("modules")?.let { a ->
            for (i in 0 until a.length()) {
                // not text (object, number …): keep raw like unknown variants
                val id = a.opt(i) as? String
                val variant = id?.let { vars?.opt(it) as? String }
                val info = id?.let { m -> ModuleCatalog.MODULES.firstOrNull { it.id == m } }
                if (id != null && info != null && variant != null && variant in info.variants && knownModules.add(id)) {
                    known += variant
                } else if (id != null && id in selectable && vars?.has(id) != true && knownModules.add(id)) {
                    // Selectable module without a variant: the engine fills in its default values (Plan 4b, scope cut 5)
                    known += id
                } else {
                    unknownModules += id ?: Adjustments.fromJsonValue(a.opt(i))
                    modulesAt += known.size
                }
            }
        }
        val unknownVariants = LinkedHashMap<String, Any?>()
        vars?.keys()?.forEach { m -> if (m !in knownModules) unknownVariants[m] = Adjustments.fromJsonValue(vars.get(m)) }

        val g = o.optJSONObject("groups")
        val adjustments = Adjustments(
            groups = g?.keys()?.asSequence()?.associateWith { FilmIds.current(g.getString(it)) }.orEmpty(),
            values = values,
            modules = known,
            moduleValues = moduleValues,
        )
        return Values(live, adjustments, core, Unknown(unknownSettings, unknownModules, unknownVariants, modulesAt))
    }

    /**
     * Counterpart to [read]: writes settings ([settingsEntries]), modules, variants and groups into [o]. Unknown
     * modules are back in their place, the order of the known ones follows [Adjustments.modules].
     */
    fun write(o: JSONObject, v: Values) {
        o.put("settings", JSONObject().apply { settingsEntries(v).forEach { (k, x) -> put(k, Adjustments.toJsonValue(x)) } })

        val known = v.adjustments.modules.map { (ModuleCatalog.moduleOfVariant(it) ?: it) to it }
        val knownIds = known.map { it.first }.toSet()
        val modules = JSONArray()
        var next = 0
        v.unknown.modules.forEachIndexed { i, id ->
            // A known module with an unknown variant, for which a known variant has meanwhile been chosen,
            // appears only once (with the new choice)
            if (id is String && id in knownIds) return@forEachIndexed
            val at = v.unknown.modulesAt.getOrElse(i) { known.size }
            while (next < at && next < known.size) modules.put(known[next++].first)
            modules.put(Adjustments.toJsonValue(id))
        }
        while (next < known.size) modules.put(known[next++].first)
        o.put("modules", modules)

        o.put("variants", JSONObject().apply {
            v.unknown.variants.forEach { (m, variant) -> if (m !in knownIds) put(m, Adjustments.toJsonValue(variant)) }
            known.forEach { (m, variant) -> if (m != variant) put(m, variant) }
        })
        o.put("groups", JSONObject(v.adjustments.groups))
    }

    /**
     * settings in the order in which [write] writes them: all known names in catalog order (live controls
     * complete as passed, baked values and block values as in [Adjustments]), then the set core fields, then
     * the unknown names in their order. Pack keys and live names without a catalog entry stay unchanged
     * behind the known ones.
     */
    internal fun settingsEntries(v: Values): List<Pair<String, Any?>> {
        val named = LinkedHashMap<String, Any?>()
        v.live.forEach { (k, x) -> named[k] = x.toDouble() }
        (v.adjustments.values + v.adjustments.moduleValues).forEach { (key, x) ->
            named[ModuleCatalog.byPackKey(key)?.name ?: key] = x
        }
        val order = ModuleCatalog.PARAMS.withIndex().associate { (i, p) -> p.name to i }
        val out = named.entries.sortedBy { order[it.key] ?: Int.MAX_VALUE }.map { it.key to it.value }.toMutableList()
        if (v.core.filters.isNotEmpty()) out += FILTERS to v.core.filters
        v.core.filmAging?.let { out += FILM_AGING to it }
        if (v.core.crossProcess) out += CROSS_PROCESS to true
        val written = out.mapTo(HashSet()) { it.first }
        v.unknown.settings.forEach { (k, x) -> if (written.add(k)) out += k to x }
        return out
    }
}
