package app.nlg.feature.darkroom

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.lookui.handOverEffects
import app.nlg.core.lookui.withOutputValues
import kotlin.math.abs

/**
 * Blocks on film change: a control that still sits at the factory setting of the old film gets that of the
 * new film (e.g. split toning and bloom color of Neon); controls the user changed stay.
 */
internal fun carryOverLens(current: Viewfinder.FilmSettings, oldDefaults: Viewfinder.FilmSettings,
                           newDefaults: Viewfinder.FilmSettings): Viewfinder.FilmSettings {
    val old = RecipeSettings.modules(oldDefaults)
    val new = RecipeSettings.modules(newDefaults)
    return RecipeSettings.withModules(current, RecipeSettings.modules(current).mapValues { (k, cur) ->
        val o = old[k]
        val n = new[k]
        if (o != null && n != null && abs(cur - o) <= 1e-4f) n else cur
    })
}

/**
 * Controls after a new look (docs/51 §3.1), from [current] with the film values [old] before and [new] now. Exposure, push,
 * contrast, grain, halation, adjacency, strength and the effects stay (with the same
 * output, untouched values take the new start value); the values of the output (brightness,
 * filtration, printing light) only with the same output; the rest only with the same film or output. On a new film or
 * output the effects that need a black-and-white image go off if it is not one ([mono]). [borrowed]: controls of other
 * layers that belong to the active recipe and stay too.
 */
internal fun carryOver(current: Viewfinder.FilmSettings, old: Viewfinder.FilmSettings?, new: Viewfinder.FilmSettings,
                       sameFilm: Boolean, sameOutput: Boolean, mono: Boolean,
                       borrowed: List<String> = emptyList()): Viewfinder.FilmSettings {
    val base = when {
        sameOutput -> if (old != null) carryOverLens(current, old, new) else current
        sameFilm -> withOutputValues(current, new)
        else -> new.copy(ev = current.ev, push = current.push, contrast = current.contrast, grain = current.grain,
            halation = current.halation, adjacency = current.adjacency, strength = current.strength)
    }
    return handOverEffects(current, base, mono || (sameFilm && sameOutput), borrowed)
}
