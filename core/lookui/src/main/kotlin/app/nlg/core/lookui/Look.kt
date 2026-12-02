package app.nlg.core.lookui

import app.nlg.core.design.SceneLight
import app.nlg.core.media.RecipeBokeh
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.LookFields
import app.nlg.core.presets.LookSpec

/**
 * Look of a development: everything that needs new baking (docs/12 §5, M5). Editing view of [LookSpec] for the
 * UI (darkroom, Presets Factory): one front filter instead of a list and the scene light as a step
 * ([SceneLight]) instead of in K, plus the bokeh of the capture.
 */
data class Look(val film: String, val output: String, val light: SceneLight, val filter: String?, val aging: String?,
                val cross: Boolean, val adjustments: Adjustments = Adjustments(), val bokeh: RecipeBokeh? = null) {

    /** Core fields for recipe and own preset: the filter as a list, the light in K (null = from the capture). */
    fun toSpec(): LookSpec = LookSpec(film, output, listOfNotNull(filter), aging, cross, light.cctK, adjustments)

    /**
     * Look with another film, output as in the Presets Factory (FilmState.switchFilm) and the film tiles: with cross
     * the first cross output (cross is dropped if the film has none), otherwise the film's default output. The
     * previous output is not kept, even if the new film has it (cinema films: cinema print instead of scan.neutral).
     * Everything else about the look stays.
     */
    fun withFilm(f: FilmLibrary.Film): Look {
        val keepCross = cross && f.crossOutputs.isNotEmpty()
        return copy(film = f.id, cross = keepCross, output = if (keepCross) f.crossOutputs.first() else f.defaultOutput)
    }

    companion object {
        /**
         * Editing view of [spec]: only the first front filter, the light as a step with exactly this temperature
         * ([SceneLight.of], otherwise automatic).
         */
        fun of(spec: LookFields, bokeh: RecipeBokeh? = null): Look = Look(spec.film, spec.output, SceneLight.of(spec.cctK),
            spec.filters.firstOrNull(), spec.aging, spec.cross, spec.adjustments, bokeh)
    }
}
