package app.nlg.core.presets

import org.json.JSONObject

/**
 * Core fields of a look, as recipe, own preset and the choice in the viewfinder share them: film preset, output,
 * front filters, aging, cross processing, scene light and adjustments. Everything that determines the baking of the
 * film tables (docs/12 §5, M5); the controls (settings) are not part of it.
 */
interface LookFields {
    /** Film preset (short name). */
    val film: String
    val output: String
    /** Front filters in the order before the lens. */
    val filters: List<String>
    val aging: String?
    val cross: Boolean
    /** Scene light in K; null = measured from the capture. */
    val cctK: Double?
    /** Groups from other films, baked values and blocks (docs/12 M5). */
    val adjustments: Adjustments

    /** The core fields as a value of their own. */
    val look: LookSpec
}

/** Core fields of a look as a value; recipe, own preset and the choice in the viewfinder embed it. */
data class LookSpec(
    override val film: String,
    override val output: String,
    override val filters: List<String> = emptyList(),
    override val aging: String? = null,
    override val cross: Boolean = false,
    override val cctK: Double? = null,
    override val adjustments: Adjustments = Adjustments(),
) : LookFields {
    override val look: LookSpec get() = this

    /** Filter, aging and cross as core fields in format 3 (core.filters, core.film_aging, core.cross_process). */
    val coreFields: LookFile.CoreFields get() = LookFile.CoreFields(filters, aging, cross)

    /**
     * Writes the look in format 3 into [o]: film, output and cctK (missing as null) at the top level, then settings
     * with the live controls [live] (name → value), the adjustments and the core fields, modules, variants and groups
     * ([LookFile.write]); [unknown] comes back unchanged. format is set by each format itself.
     */
    fun write(o: JSONObject, live: Map<String, Float>, unknown: LookFile.Unknown) {
        o.put("film", film)
        o.put("output", output)
        o.put("cctK", cctK ?: JSONObject.NULL)
        LookFile.write(o, LookFile.Values(live, adjustments, coreFields, unknown))
    }

    companion object {
        /** [o] in format 3: formats before 3 (also without a value) migrate via [RecipeV1], otherwise [o] itself. */
        fun v3(o: JSONObject): JSONObject = if (RecipeV1.isOld(o)) RecipeV1.toV3(o) else o

        /**
         * Look from [o] in format 3 ([v3]) with the values read [v] ([LookFile.read]); old film names are changed to
         * the new ones. [adjustments] carries one variant per module (the UI shows exactly that one); a second
         * variant of the same module from an old file stays in [LookFile.Unknown.modules], is not shown and
         * does not go to the engine (R51; before, only the first one took effect anyway).
         */
        fun of(o: JSONObject, v: LookFile.Values): LookSpec = LookSpec(
            film = FilmIds.current(o.getString("film")),
            output = FilmIds.output(o.getString("output")),
            filters = v.core.filters,
            aging = v.core.filmAging,
            cross = v.core.crossProcess,
            cctK = if (o.isNull("cctK")) null else o.optDouble("cctK"),
            adjustments = v.adjustments,
        )

        /** Look from a file in any format (before 3 via [RecipeV1]); errors as [IllegalArgumentException]. */
        fun fromJson(o: JSONObject): LookSpec {
            val o3 = v3(o)
            return of(o3, LookFile.read(o3))
        }
    }
}
