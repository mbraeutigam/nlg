package app.nlg.core.lookui

import app.nlg.core.engine.Viewfinder

/**
 * Does the tab have values that differ from the starting point (dot on the tab)? Shared by the Presets Factory and the
 * darkroom. [effectKeys]: values of the selectable standard modules (tab "Effekte" (effects), [catalogEffectKeys]).
 */
fun lookSectionChanged(sec: LookSection, l: Look, s: Viewfinder.FilmSettings, bl: Look, bs: Viewfinder.FilmSettings,
                       effectKeys: Set<String> = catalogEffectKeys): Boolean =
    when (sec) {
        LookSection.FILM -> l.film != bl.film
        LookSection.DEVELOP -> l.output != bl.output || l.cross != bl.cross || kotlin.math.abs(s.push - bs.push) > 1e-3f
        LookSection.LIGHT -> l.light != bl.light || l.filter != bl.filter
        LookSection.EFFECTS -> l.aging != bl.aging || effectsDiffer(l.adjustments, bl.adjustments, effectKeys)
        // without push (development) and without the blocks (own tab)
        LookSection.TUNE -> !sameLookSettings(s.withModulesOf(bs).copy(push = 0f), bs.copy(push = 0f)) ||
            l.adjustments.groups != bl.adjustments.groups || l.adjustments.values != bl.adjustments.values
        LookSection.MODULES -> modulesDiffer(s, bs)
        LookSection.PHOTO -> l.bokeh != bl.bokeh
    }

/**
 * State after "Bereich zurücksetzen" (reset section): the tab's values from the starting point, everything else stays.
 * [d]: values of the film; [effectKeys] as for [lookSectionChanged].
 */
fun resetLookSection(sec: LookSection, l: Look, s: Viewfinder.FilmSettings, bl: Look, bs: Viewfinder.FilmSettings,
                     d: Viewfinder.FilmSettings, effectKeys: Set<String> = catalogEffectKeys): Pair<Look, Viewfinder.FilmSettings> {
    val sameFilm = l.film == bl.film
    return when (sec) {
        // Film: back to the film, output, process and groups from the start; brightness and shadows keep the current values
        LookSection.FILM -> l.copy(film = bl.film, output = bl.output, cross = bl.cross,
            adjustments = l.adjustments.copy(groups = bl.adjustments.groups, values = bl.adjustments.values)) to
            bs.copy(ev = s.ev, shadows = s.shadows)
        LookSection.DEVELOP -> if (!sameFilm) l to s else l.copy(output = bl.output, cross = bl.cross) to s.copy(push = bs.push)
        LookSection.LIGHT -> l.copy(light = bl.light, filter = bl.filter) to s
        LookSection.EFFECTS -> l.copy(aging = bl.aging, adjustments = l.adjustments.withEffectsOf(bl.adjustments, effectKeys)) to s
        // Fine tuning: with the same film back to the starting point, otherwise to the film's values; push and
        // blocks belong to their own tabs and stay
        LookSection.TUNE -> {
            val ref = if (sameFilm) bs else d
            l.copy(adjustments = l.adjustments.copy(groups = if (sameFilm) bl.adjustments.groups else emptyMap(),
                values = if (sameFilm) bl.adjustments.values else emptyMap())) to ref.copy(push = s.push).withModulesOf(s)
        }
        LookSection.MODULES -> l to s.withModulesOf(bs)
        LookSection.PHOTO -> l.copy(bokeh = bl.bokeh) to s
    }
}
