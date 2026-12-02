package app.nlg.core.engine

import app.nlg.core.engine.Viewfinder.FilmSettings

/**
 * Controls in the recipe, in the own and shared preset and in the remembered look (format 3: settings, qualified name →
 * value) ↔ [FilmSettings]. The names come from the engine's field table ([FilmSettingFields.QUALIFIED]); formats before
 * 3 are moved to these names by RecipeV1 (core/presets).
 */
object RecipeSettings {
    private val STRENGTH = FilmSettingFields.indexOf("core.strength")

    /**
     * Base controls: module core and the strengths of grain, halation and adjacency effects. Until Plan 4a exactly these
     * came before core.strength in the table; since the order comes from the modules, the set is fixed here.
     */
    private val BASE_NAMES: Set<String> = FilmSettingFields.QUALIFIED.filter { it.startsWith("core.") }.toSet() +
        setOf("grain.strength", "halation.strength", "adjacency.strength")

    /**
     * Names of the block controls (lens, color crossover, lab, aging … docs/33): all live controls except the
     * base controls, in the order of the engine.
     */
    val MODULE_NAMES: List<String> = FilmSettingFields.QUALIFIED.filter { it !in BASE_NAMES }
    private val MODULE_INDICES: List<Int> = MODULE_NAMES.map { FilmSettingFields.indexOf(it) }

    /**
     * All live controls by qualified name (recipe format 3): first [FilmSettingFields.QUALIFIED] in the
     * engine's order, then [FilmSettings.extra].
     */
    fun toNamed(s: FilmSettings): Map<String, Float> {
        val v = s.toEngineArray()
        val m = LinkedHashMap<String, Float>()
        FilmSettingFields.QUALIFIED.forEachIndexed { i, q -> m[q] = v[i] }
        s.extra.forEach { (k, x) -> if (k !in m) m[k] = x }
        return m
    }

    /**
     * Counterpart to [toNamed]: missing names take the default, names without a field in the table end up in
     * [FilmSettings.extra]. Strength limited to 0 … 2 (if missing, 1 applies); nothing else is clamped.
     */
    fun fromNamed(m: Map<String, Float>): FilmSettings = fromNamed(m, Codec.ENGINE)

    internal fun fromNamed(m: Map<String, Float>, codec: Codec): FilmSettings {
        val v = FilmSettingFields.DEFAULTS.toFloatArray()
        val extra = LinkedHashMap<String, Float>()
        for ((k, x) in m) {
            val i = FilmSettingFields.indexOf(k)
            if (i >= 0) v[i] = x else extra[k] = x
        }
        v[STRENGTH] = v[STRENGTH].coerceIn(0f, 2f)
        // Controls without a property are already put into extra by unpack; the names without a field are added
        val s = codec.unpack(v)
        return if (extra.isEmpty()) s else s.copy(extra = s.extra + extra)
    }

    /** Values of the block controls ([MODULE_NAMES], then [FilmSettings.extra]) by name. */
    fun modules(s: FilmSettings): Map<String, Float> {
        val v = s.toEngineArray()
        val m = LinkedHashMap<String, Float>()
        for (i in MODULE_INDICES) m[FilmSettingFields.QUALIFIED[i]] = v[i]
        s.extra.forEach { (k, x) -> if (k !in m) m[k] = x }
        return m
    }

    /**
     * [s] with the block controls from [m] (as from [modules]); base controls remain, names in [m]
     * without a field in the table go to [FilmSettings.extra], missing block controls stay as in [s].
     */
    fun withModules(s: FilmSettings, m: Map<String, Float>): FilmSettings = withModules(s, m, Codec.ENGINE)

    internal fun withModules(s: FilmSettings, m: Map<String, Float>, codec: Codec): FilmSettings {
        val v = codec.pack(s)
        // Only names without a field remain from s.extra; unpack puts controls without a property into extra itself
        val extra = LinkedHashMap(s.extra.filterKeys { FilmSettingFields.indexOf(it) < 0 })
        for ((k, x) in m) {
            val i = FilmSettingFields.indexOf(k)
            if (i < 0) extra[k] = x else if (FilmSettingFields.QUALIFIED[i] !in BASE_NAMES) v[i] = x
        }
        val out = codec.unpack(v)
        return if (extra.isEmpty()) out else out.copy(extra = out.extra + extra)
    }

    /**
     * Conversion engine array ↔ [FilmSettings]. Tests replace it to simulate controls without legacy.name (these
     * end up in [FilmSettings.extra] after [FilmSettings.fromEngineArray]); today every control has a property.
     */
    internal class Codec(val pack: (FilmSettings) -> FloatArray, val unpack: (FloatArray) -> FilmSettings) {
        companion object {
            val ENGINE = Codec({ it.toEngineArray() }, FilmSettings::fromEngineArray)
        }
    }
}
