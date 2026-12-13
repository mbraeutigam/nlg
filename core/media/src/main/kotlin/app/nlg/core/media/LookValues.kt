package app.nlg.core.media

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLayer
import app.nlg.core.presets.PluginSchema
import app.nlg.core.presets.UserPreset

/**
 * Values of a look per the schema (docs/12 M5): live values are in the engine's controls
 * ([Viewfinder.FilmSettings]), baked values in the [Adjustments], lab values only in the pack.
 */
object LookValues {

    /** Live value for display; relative values as preset value × factor. */
    fun live(s: Viewfinder.FilmSettings, d: PluginSchema.Device.Live, preset: Float): Float {
        val raw = when (d.field) {
            "push" -> s.push
            "contrast" -> s.contrast
            "grain" -> s.grain
            "halation" -> s.halation
            "adjacency" -> s.adjacency
            "brightnessEv" -> s.brightnessEv
            "filtrationCc" -> s.filtrationCc[d.index]
            "printerPoints" -> s.printerPoints[d.index]
            else -> 0f
        }
        return if (d.relative) raw * preset else raw
    }

    /** Set a live value; relative values become the factor on the preset value. */
    fun withLive(s: Viewfinder.FilmSettings, d: PluginSchema.Device.Live, value: Float, preset: Float): Viewfinder.FilmSettings {
        val v = if (d.relative) (if (preset > 0f) value / preset else 1f) else value
        fun List<Float>.with(i: Int) = toMutableList().also { it[i] = v }
        return when (d.field) {
            "push" -> s.copy(push = v)
            "contrast" -> s.copy(contrast = v)
            "grain" -> s.copy(grain = v)
            "halation" -> s.copy(halation = v)
            "adjacency" -> s.copy(adjacency = v)
            "brightnessEv" -> s.copy(brightnessEv = v)
            "filtrationCc" -> s.copy(filtrationCc = s.filtrationCc.with(d.index))
            "printerPoints" -> s.copy(printerPoints = s.printerPoints.with(d.index))
            else -> s
        }
    }

    /**
     * "Original" only for an unchanged film preset (01 §2, 09 §4.4) without effects (docs/51 §9): exposure and the values
     * of scan or print (brightness, filtration, printing light) are lab work and do not change the status. [filter] and
     * [aging]: front filter and ageing of the look; either one ends "Original".
     */
    fun isOriginal(s: Viewfinder.FilmSettings, defaults: Viewfinder.FilmSettings, adjustments: Adjustments,
                   filter: String? = null, aging: String? = null): Boolean {
        fun same(a: Float, b: Float) = kotlin.math.abs(a - b) <= 1e-4f
        val film = RecipeSettings.modules(defaults)
        val noEffects = filter == null && aging == null &&
            RecipeSettings.modules(s).all { (k, v) -> !EffectLayer.isEffect(k) || same(v, film[k] ?: 0f) }
        return noEffects && adjustments.isEmpty && same(s.push, defaults.push) && same(s.contrast, defaults.contrast) &&
            same(s.grain, defaults.grain) && same(s.halation, defaults.halation) && same(s.adjacency, defaults.adjacency)
    }

    /** Origin of a value (04 §7): preset, own preset or changed. */
    enum class Origin { PRESET, USER_PRESET, CHANGED }

    fun origin(value: Any?, preset: Any?, userPreset: Any?): Origin = when {
        equal(value, preset) -> Origin.PRESET
        userPreset != null && equal(value, userPreset) -> Origin.USER_PRESET
        else -> Origin.CHANGED
    }

    fun equal(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> kotlin.math.abs(a.toDouble() - b.toDouble()) <= 1e-4 * maxOf(1.0, kotlin.math.abs(b.toDouble()))
        else -> a == b
    }

    /**
     * Preset values of the film taking adopted groups into account: The values of an adopted group come
     * from the other film.
     */
    fun effectiveFilmValues(film: Map<String, Any?>, adjustments: Adjustments, schema: PluginSchema,
                            valuesOf: (String) -> Map<String, Any?>): Map<String, Any?> {
        if (adjustments.groups.isEmpty()) return film
        val out = film.toMutableMap()
        for ((group, donor) in adjustments.groups) {
            out.keys.removeAll { schema.groupOf(it.substringBefore('.')) == group }
            out.putAll(valuesOf(donor).filterKeys { schema.groupOf(it.substringBefore('.')) == group })
        }
        return out
    }

    /** Own preset as a recipe look: controls and adjustments. */
    fun settingsOf(preset: UserPreset): Viewfinder.FilmSettings? =
        preset.settings.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed)
}
