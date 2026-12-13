package app.nlg.feature.viewfinder

import android.content.Context
import app.nlg.core.design.SceneLight
import app.nlg.core.media.Recipe
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.FilmIds
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.LookSpec
import app.nlg.core.presets.putEffects
import org.json.JSONObject

/**
 * Last look in the viewfinder beyond leaving viewfinder and app (docs/22 §2): film, output, light, filter,
 * aging, cross, adjustments, own preset and controls. Saved on leaving, loaded at the next start.
 */
class LookMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    init {
        migrateIds()
    }

    /** Rewrite remembered strength and family members under earlier film IDs to today's (FilmIds). */
    private fun migrateIds() {
        val moves = prefs.all.mapNotNull { (k, v) ->
            val prefix = listOf(STRENGTH, FAMILY).firstOrNull { k.startsWith(it) } ?: return@mapNotNull null
            val key = prefix + FilmIds.current(k.removePrefix(prefix))
            val value = (v as? String)?.let(FilmIds::current) ?: v
            if (key == k && value == v) null else Triple(k, key, value)
        }
        if (moves.isEmpty()) return
        prefs.edit().apply {
            for ((k, key, value) in moves) {
                remove(k)
                when (value) {
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                }
            }
        }.apply()
    }

    fun save(s: FilmState.Snapshot) {
        if (s.selected == null) return
        prefs.edit().putString(KEY, encode(s)).apply()
    }

    fun load(): FilmState.Snapshot? = prefs.getString(KEY, null)?.let(::decode)

    /**
     * Recipe for an imported DNG: the look currently chosen in the viewfinder (film, output, light, filter,
     * controls …); without a saved look the film [fallbackFilm]. [defaultOutput] supplies a film's default output.
     */
    fun importRecipe(fallbackFilm: String, defaultOutput: (String) -> String): Recipe {
        val s = load()
        val film = s?.selected ?: fallbackFilm
        return Recipe(
            film = film,
            output = s?.output ?: defaultOutput(film),
            filters = listOfNotNull(s?.filter),
            aging = s?.aging,
            cross = s?.cross ?: false,
            cctK = s?.light?.cctK,
            settings = s?.settings?.let(RecipeSettings::toNamed).orEmpty(),
            adjustments = s?.adjustments ?: Adjustments(),
            userPreset = s?.userPreset,
        ).copy(effects = s?.effects)
    }

    /** Strength of the preset per film (docs/27 §5): last chosen value, otherwise 1 (full preset). */
    fun strength(film: String): Float = prefs.getFloat(STRENGTH + film, 1f)

    fun setStrength(film: String, value: Float) {
        prefs.edit().apply { if (kotlin.math.abs(value - 1f) < 0.001f) remove(STRENGTH + film) else putFloat(STRENGTH + film, value) }.apply()
    }

    /** Last chosen member of the family whose representative is [entry]; null if none is remembered. */
    fun familyMember(entry: String): String? = prefs.getString(FAMILY + entry, null)

    fun setFamilyMember(entry: String, member: String?) {
        prefs.edit().apply { if (member == null) remove(FAMILY + entry) else putString(FAMILY + entry, member) }.apply()
    }

    companion object {
        private const val FILE = "nlg_ui"
        private const val KEY = "last_look"
        private const val STRENGTH = "strength_"
        private const val FAMILY = "family_"

        /** Format of the saved entry; older entries have no entry (RecipeV1). */
        private const val FORMAT = 3

        /**
         * Entry in format 3: film, output, light and own preset at the top level, controls, filter, aging,
         * cross and adjustments in settings, modules, variants and groups ([LookFile]). Unknowns (names and modules
         * of a newer version) are not remembered: the snapshot has no field for them, the entry is only the
         * last chosen look.
         */
        fun encode(s: FilmState.Snapshot): String = JSONObject().apply {
            put("format", FORMAT)
            put("film", s.selected)
            put("output", s.output ?: JSONObject.NULL)
            put("light", s.light.name)
            put("userPreset", s.userPreset ?: JSONObject.NULL)
            val core = LookFile.CoreFields(listOfNotNull(s.filter), s.aging, s.cross)
            LookFile.write(this, LookFile.Values(s.settings?.let(RecipeSettings::toNamed).orEmpty(), s.adjustments, core,
                LookFile.Unknown()))
            putEffects(s.effects)
        }.toString()

        /**
         * null for a broken or incomplete entry (then the default film applies). Old entries (without format, filter
         * under "filter") migrate via RecipeV1.
         */
        fun decode(text: String): FilmState.Snapshot? = runCatching {
            val json = JSONObject(text)
            val o = LookSpec.v3(json)
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
            val v = LookFile.read(o)
            FilmState.Snapshot(
                selected = str("film")?.let(FilmIds::current) ?: return null,
                output = str("output")?.let(FilmIds::output),
                light = runCatching { SceneLight.valueOf(o.getString("light")) }.getOrDefault(SceneLight.AUTO),
                filter = v.core.filters.firstOrNull() ?: str("filter"),
                aging = v.core.filmAging,
                cross = v.core.crossProcess,
                adjustments = v.adjustments,
                userPreset = str("userPreset"),
                settings = v.live.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed),
                effects = EffectLabel.of(o),
            )
        }.getOrNull()
    }
}
