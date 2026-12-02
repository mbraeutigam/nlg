package app.nlg.core.presets

import app.nlg.core.presets.FilmLibrary.Film

/**
 * Film families for the preset bar and the simple mode of the factory (docs/21): one entry per film simulation.
 * Family, speed, variant and order come from the pack (`index.json`, written by the lab export);
 * here things are only grouped and sorted accordingly, nothing is guessed from names.
 *
 * - **Family:** films with the same [Film.family] ("Warm": Warm 100 … 800; "Kino Tag" and "Kino Nacht" kept separate).
 *   The representative is the 400, otherwise the middle speed.
 * - **Variant:** film with [Film.variantOf] ("cinemanight400-halo" → "cinemanight400"). It does not appear in the bar and
 *   belongs to no family; in simple mode it corresponds to the base film with the "Leuchten" (light sources) control.
 */
object FilmFamilies {
    /** Base film of a variant, otherwise null. */
    fun baseOf(id: String, films: List<Film>): Film? {
        val base = films.firstOrNull { it.id == id }?.variantOf ?: return null
        return films.firstOrNull { it.id == base }
    }

    /** Members of the family of [id] by speed, without variants; for a variant only itself. */
    fun members(id: String, films: List<Film>): List<Film> {
        val own = films.firstOrNull { it.id == id } ?: return emptyList()
        if (own.variantOf != null) return listOf(own)
        return films.filter { it.family == own.family && it.variantOf == null }.sortedBy { it.speed ?: 0 }
    }

    /**
     * Speed steps for the ISO gesture on the preset pill (docs/17 §3.1): the members of the family of
     * [id] by speed. For a variant the variants of the other steps (the only
     * variant per base film); steps without a variant are missing. Empty for an unknown [id].
     */
    fun speedLadder(id: String, films: List<Film>): List<Film> {
        val own = films.firstOrNull { it.id == id } ?: return emptyList()
        val base = own.variantOf?.let { b -> films.firstOrNull { it.id == b } } ?: return members(id, films)
        return members(base.id, films).mapNotNull { m ->
            if (m.id == base.id) own else films.filter { it.variantOf == m.id }.singleOrNull()
        }
    }

    /** Film [steps] steps away from [id] on [speedLadder], held at the end; null without steps. */
    fun speedStep(id: String, steps: Int, films: List<Film>): Film? {
        val ladder = speedLadder(id, films)
        val i = ladder.indexOfFirst { it.id == id }
        if (i < 0) return null
        return ladder[(i + steps).coerceIn(0, ladder.lastIndex)]
    }

    /** Representative of a family: the 400, otherwise the middle speed (the higher one if there are two). */
    fun representative(members: List<Film>): Film =
        members.firstOrNull { it.speed == 400 } ?: members[members.size / 2]

    /** Member that the entry [entry] shows: the remembered [remembered] if it belongs to the family, otherwise [entry]. */
    fun shownMember(entry: Film, remembered: String?, films: List<Film>): Film =
        members(entry.id, films).firstOrNull { it.id == remembered } ?: entry

    /**
     * Preset bar: one entry per family (its representative), without variants, sorted by [Film.order]. The smallest position
     * among the members is decisive; ties stay in the order of the pack.
     */
    fun carousel(films: List<Film>): List<Film> =
        films.filter { it.variantOf == null }.groupBy { it.family }.values
            .sortedBy { family -> family.minOf { it.order } }
            .map { family -> representative(family.sortedBy { it.speed ?: 0 }) }
}
