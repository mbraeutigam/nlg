package app.nlg.feature.darkroom

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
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
