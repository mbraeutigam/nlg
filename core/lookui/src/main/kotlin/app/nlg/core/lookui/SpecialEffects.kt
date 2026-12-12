package app.nlg.core.lookui

import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.gen.ModuleCatalog
import kotlin.math.abs

/**
 * Special effects of the look card: optical and process modules that a checkbox switches on and off. [on] holds the
 * controls that the switch sets (qualified name → value when switched on, 0 when off); the first entry is the strength
 * that the slider below the checkbox changes. All other controls of the module keep their values.
 */
data class SpecialEffect(val id: String, val on: Map<String, Float>) {
    /** The control that the strength slider changes. */
    val main: String get() = on.keys.first()

    /** Qualified names of all controls of the module. */
    val names: List<String> get() = ModuleCatalog.MODULES.firstOrNull { it.id == id }?.params.orEmpty()

    fun isOn(s: Viewfinder.FilmSettings): Boolean = on.keys.any { abs(s[it] ?: 0f) > 1e-6f }

    fun set(s: Viewfinder.FilmSettings, enabled: Boolean): Viewfinder.FilmSettings =
        on.entries.fold(s) { acc, (k, v) -> acc.with(k, if (enabled) v else 0f) }
}

object SpecialEffects {
    /** Order of the rows: lens and filters, then capture, process, darkroom and lab. */
    val ALL: List<SpecialEffect> = listOf(
        SpecialEffect("haze", mapOf("haze.density" to 0.1f)),
        SpecialEffect("ground_fog", mapOf("ground_fog.density" to 0.6f)),
        SpecialEffect("prism", mapOf("prism.amount" to 0.7f)),
        SpecialEffect("lens_ghosts", mapOf("lens_ghosts.amount" to 1f, "lens_ghosts.coating" to 0.5f)),
        SpecialEffect("anamorphic", mapOf("anamorphic.amount" to 0.5f)),
        SpecialEffect("distortion", mapOf("distortion.amount" to -0.3f)),
        SpecialEffect("coma", mapOf("coma.amount" to 0.5f)),
        SpecialEffect("motion_blur", mapOf("motion_blur.length" to 0.02f)),
        SpecialEffect("zoom_burst", mapOf("zoom_burst.amount" to 0.15f)),
        SpecialEffect("collodion", mapOf("collodion.amount" to 1f)),
        SpecialEffect("daguerreotype", mapOf("daguerreotype.amount" to 1f)),
        SpecialEffect("infrared", mapOf("infrared.amount" to 1f)),
        SpecialEffect("redscale", mapOf("redscale.amount" to 1f)),
        SpecialEffect("solarization", mapOf("solarization.amount" to 1f)),
        SpecialEffect("autochrome", mapOf("autochrome.amount" to 1f)),
        SpecialEffect("two_color", mapOf("two_color.amount" to 1f)),
        SpecialEffect("lith", mapOf("lith.amount" to 1f)),
        SpecialEffect("alt_print", mapOf("alt_print.amount" to 1f)),
        SpecialEffect("gum_print", mapOf("gum_print.amount" to 1f)),
        SpecialEffect("gravure", mapOf("gravure.amount" to 1f)),
        SpecialEffect("cyanotype", mapOf("cyanotype.amount" to 1f)),
        SpecialEffect("hand_color", mapOf("hand_color.amount" to 0.7f)),
        SpecialEffect("halftone", mapOf("halftone.amount" to 1f)),
        SpecialEffect("screen_print", mapOf("screen_print.amount" to 1f)),
        SpecialEffect("reticulation", mapOf("reticulation.amount" to 0.5f)),
        SpecialEffect("uneven_dev", mapOf("uneven_dev.mottle" to 0.5f, "uneven_dev.surge" to 0.5f)),
        SpecialEffect("instant_chem", mapOf("instant_chem.amount" to 0.5f)),
        SpecialEffect("scanner", mapOf("scanner.amount" to 1f)),
        SpecialEffect("projector", mapOf("projector.amount" to 1f)),
    ).filter { e -> ModuleCatalog.MODULES.any { it.id == e.id } }

    /** All controls of the special effects (the look card owns them like its other values). */
    val NAMES: List<String> get() = ALL.flatMap { it.names }

    /** Whether a special effect differs from the film [d] (title "geändert" (changed) of the collapsed section). */
    fun changed(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings): Boolean =
        NAMES.any { abs((s[it] ?: 0f) - (d[it] ?: 0f)) > 1e-3f }

    /** [s] with all special-effect controls taken from [card]. */
    fun copyFrom(s: Viewfinder.FilmSettings, card: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
        NAMES.fold(s) { acc, n -> card[n]?.let { acc.with(n, it) } ?: acc }
}
