package app.nlg.feature.darkroom

import app.nlg.core.engine.Viewfinder
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.sameLookSettings
import app.nlg.core.media.LookValues
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.PluginSchema

/**
 * Unsaved changes: look, controls or multiple exposure differ from the state at open ([base], [baseMulti]).
 * Before the first finished image ([base] still empty) there is nothing to discard.
 */
internal fun hasUnsavedChanges(base: Pair<Look, Viewfinder.FilmSettings>?, look: Look?, settings: Viewfinder.FilmSettings?,
                               multi: MultiState?, baseMulti: MultiState?): Boolean =
    base != null && (look != base.first || !sameLookSettings(settings, base.second) || multi != baseMulti)

/**
 * After a film change: groups of the new film itself are dropped, baked values only for plugins that the film (or the
 * adopted group) has. Blocks and their values stay. [filmValues]: preset values of a film.
 */
internal fun fitAdjustments(l: Look, schema: PluginSchema, filmValues: (String) -> Map<String, Any?>): Look {
    val a = l.adjustments
    if (a.isEmpty) return l
    val groups = a.groups.filterValues { it != l.film }
    val values = LookValues.effectiveFilmValues(filmValues(l.film), Adjustments(groups), schema, filmValues)
    return l.copy(adjustments = a.copy(groups = groups, values = a.values.filterKeys { it in values }))
}
