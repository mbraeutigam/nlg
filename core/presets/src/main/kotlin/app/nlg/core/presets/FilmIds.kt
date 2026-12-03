package app.nlg.core.presets

/**
 * Earlier identifiers of films and outputs mapped to today's. Applies when reading stored recipes, presets,
 * film rolls and settings.
 *
 * - 2026-11-14: only 100, 200, 400 and 800 per family; dropped steps point to the next one.
 * - 2026-11-24: descriptive identifiers instead of fantasy names (docs/06), e.g. "sienna400" → "warm400",
 *   "kinema400t" → "cinemanight400", output "kinema" → "cinema".
 * - 2026-12-03: English output identifiers, e.g. "abzug-glanz" → "print-glossy", "baryt-glanz" → "baryta-glossy".
 */
object FilmIds {
    private val FAMILIES = mapOf(
        "sienna" to "warm", "karneol" to "orange", "cadmia" to "saturated", "kaolin" to "bright",
        "celadon" to "pale", "jade" to "green", "viridian" to "teal", "lapis" to "blue", "synthwave" to "neon",
        "argent" to "bwcool", "graphit" to "bwneutral", "onyx" to "bwwarm",
    )

    private val SPEEDS = listOf(100, 200, 400, 800)

    private val RENAMED: Map<String, String> = buildMap {
        for ((old, new) in FAMILIES) for (s in SPEEDS) put("$old$s", "$new$s")
        for (s in SPEEDS) {
            put("kinema${s}d", "cinemaday$s")
            put("kinema${s}t", "cinemanight$s")
            put("kinema${s}t-halo", "cinemanight$s-halo")
        }
        put("sienna160", "warm200")
        put("amber200", "orange200")
        put("amber400", "orange400")
        put("kinema250d", "cinemaday200")
        put("kinema500t", "cinemanight400")
        put("kinema500t-halo", "cinemanight400-halo")
        put("viridian50", "teal100")
    }

    private val OUTPUTS = mapOf(
        "kinema" to "cinema",
        "abzug-glanz" to "print-glossy", "abzug-seidenmatt" to "print-silk",
        "baryt-glanz" to "baryta-glossy", "baryt-matt" to "baryta-matte", "baryt-warm" to "baryta-warm",
        "pe-glanz-kondensor" to "rc-glossy-condenser",
    )

    /** Current identifier for [id]; unknown and current identifiers stay as they are. */
    fun current(id: String): String = RENAMED[id] ?: id

    /** Current identifier of the output [id]; unknown and current identifiers stay as they are. */
    fun output(id: String): String = OUTPUTS[id] ?: id
}
