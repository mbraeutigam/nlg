package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Effect recipe (docs/51 §2.2): a named set of effect values without film, output and light; it fits any film. [values]
 * is sparse: only what the recipe sets, always laid over the values of the current film. [createdAt] only for own recipes
 * ([EffectStacks]), 0 = not in the file.
 */
data class EffectStack(val id: String, val name: String, val values: LookFile.Values, val createdAt: Long = 0L) {
    val filter: String? get() = values.core.filters.firstOrNull()
    val aging: String? get() = values.core.filmAging

    /** Controls of other layers that the recipe sets; switching it off returns them to the value of the film. */
    val borrowed: List<String> get() = values.live.keys.filterNot(EffectLayer::isEffect)

    /** Label for the look that carries these values; [shown] is the name in the app's language. */
    fun label(shown: String = name): EffectLabel = EffectLabel(id, shown, borrowed)

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("id", id)
        put("name", name)
        LookFile.write(this, values)
        remove("groups")  // belong to the film
        if (createdAt > 0) put("createdAt", createdAt)
    }

    companion object {
        const val FORMAT = "nlg.effects/1"
        private const val PREFIX = "nlg.effects/"

        /**
         * Reads a recipe. Only controls and modules of the effects layer and the borrowed ones ([EffectLayer.mayBorrow])
         * are allowed; names that this version does not know are kept. Every error is an [IllegalArgumentException].
         */
        fun fromJson(o: JSONObject): EffectStack = try {
            val format = o.optString("format")
            require(format.startsWith(PREFIX)) { "unknown recipe format: $format" }
            val v = read(o)
            EffectStack(o.getString("id"), o.getString("name"), v.copy(live = ModuleValueCheck.clampLive(v.live)),
                o.optLong("createdAt", 0L))
        } catch (e: JSONException) {
            throw IllegalArgumentException(e.message, e)
        }

        /** Reads the values of a recipe, all names must be allowed in it; not clamped yet. Used by [EffectShare] too. */
        internal fun read(o: JSONObject): LookFile.Values {
            val v = LookFile.read(o)
            // Also check the names that LookFile knows but sets aside because the engine does not accept them
            (v.live.keys + v.unknown.settings.keys.filter { ModuleCatalog.param(it) != null }).forEach {
                require(EffectLayer.isEffect(it) || EffectLayer.mayBorrow(it)) { "$it is not an effect" }
            }
            require(v.core.filters.size <= 1) { "${v.core.filters.size} filters" }
            require(!v.core.crossProcess) { "${LookFile.CROSS_PROCESS} is not an effect" }
            val a = v.adjustments
            require(a.groups.isEmpty() && a.values.isEmpty()) { "groups and baked values belong to the film" }
            val setAside = v.unknown.modules.filterIsInstance<String>() + v.unknown.variants.keys
            (a.modules.map { it.moduleId } + a.moduleValues.keys.map { ModuleCatalog.byPackKey(it)?.module ?: it } +
                setAside.filter { id -> ModuleCatalog.MODULES.any { it.id == id } }).forEach {
                require(EffectLayer.of(it) == Layer.EFFECTS) { "module $it is not an effect" }
            }
            return v
        }

        /** Starter recipes in the order of the row of tiles; assets `effects/<id>.json` (docs/51 §5). */
        val STARTERS: List<String> = listOf("toy_camera", "day_for_night", "newsprint", "rainy_slides", "stand_development",
            "home_movie", "magic_lantern", "wet_plate", "flea_market", "school_paper", "attic_film", "daydream",
            "art_portfolio", "photo_booth")
    }
}

/** Module ID of an entry in [Adjustments.modules]; such an entry is a variant ID or the module ID itself. */
val String.moduleId: String get() = ModuleCatalog.moduleOfVariant(this) ?: this

/**
 * Label of the recipe in a look (docs/51 §2.2), only for display and for switching off: the look holds the values
 * themselves. [borrowed]: controls of other layers that the recipe set.
 */
data class EffectLabel(val id: String, val name: String, val borrowed: List<String> = emptyList()) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("borrowed", JSONArray(borrowed))

    companion object {
        /** Optional field in recipe, own and shared preset and remembered look; without a label it is not written. */
        const val KEY = "effects"

        private const val MAX_ID = 64

        /** Label of the look [o]; null if it is missing or unusable (it never makes a look invalid). */
        fun of(o: JSONObject): EffectLabel? {
            val e = o.optJSONObject(KEY) ?: return null
            val id = (e.opt("id") as? String)?.takeIf { it.isNotEmpty() && it.length <= MAX_ID } ?: return null
            val name = PresetShare.cleanName((e.opt("name") as? String).orEmpty()).ifEmpty { return null }
            val names = e.optJSONArray("borrowed")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }
            return EffectLabel(id, name, names.orEmpty().filter(EffectLayer::mayBorrow).distinct())
        }
    }
}

/** Writes the label [l] into the look; nothing without one, so looks without a recipe keep their exact text. */
fun JSONObject.putEffects(l: EffectLabel?) {
    l?.let { put(EffectLabel.KEY, it.toJson()) }
}
