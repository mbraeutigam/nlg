package app.nlg.core.presets

/** Translates the descriptive film names of the pack (English); identifiers and [FilmLibrary.Film.packName] stay. */
internal object FilmNames {
    private const val PACK_VARIANT = " Glow"

    private val FAMILIES = mapOf(
        "Warm" to R.string.film_family_warm,
        "Orange" to R.string.film_family_orange,
        "Saturated" to R.string.film_family_saturated,
        "Cinema Day" to R.string.film_family_cinema_day,
        "Bright" to R.string.film_family_bright,
        "Pale" to R.string.film_family_pale,
        "Green" to R.string.film_family_green,
        "Teal" to R.string.film_family_teal,
        "Blue" to R.string.film_family_blue,
        "Neon" to R.string.film_family_neon,
        "Cinema Night" to R.string.film_family_cinema_night,
        "B&W Cool" to R.string.film_family_bw_cool,
        "B&W Neutral" to R.string.film_family_bw_neutral,
        "B&W Warm" to R.string.film_family_bw_warm,
    )

    /** Family and name per film via [text]; unknown families stay as in the pack. */
    fun localize(films: List<FilmLibrary.Film>, text: (Int) -> String): List<FilmLibrary.Film> {
        val glow = text(R.string.film_variant_glow)
        return films.map { f ->
            val family = FAMILIES[f.family]?.let(text) ?: return@map f
            val rest = f.name.removePrefix(f.family)
            f.copy(family = family, name = family + rest.removeSuffix(PACK_VARIANT) + if (rest.endsWith(PACK_VARIANT)) " $glow" else "")
        }
    }
}
