package app.nlg.core.lookui

import androidx.annotation.StringRes
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.gen.ModuleCatalog
import kotlin.math.abs
import kotlin.math.roundToInt

/** Sub-heading of the "Spezialeffekte" section (docs/50 §4); the rows of [SpecialEffects.ALL] follow this order. */
enum class EffectGroup(@StringRes val label: Int) {
    OPTICS(R.string.look_special_optics),
    FILM(R.string.look_special_film),
    PRINT(R.string.look_special_print),
    PRESENTATION(R.string.look_special_presentation),
}

/**
 * Special effects of the look card: optical and process modules that a checkbox switches on and off. [on] holds the
 * controls that the switch sets (qualified name → value when switched on, 0 when off); the first entry is the strength
 * that the slider below the checkbox changes. All other controls of the module keep their values. [extras]: further
 * controls of the module (short names) shown as sliders below the strength while the effect is on. [monoOnly]: the
 * effect needs a black-and-white image (the checkbox cannot be switched on for a colour film).
 */
data class SpecialEffect(val id: String, val group: EffectGroup, val on: Map<String, Float>,
                         val extras: List<String> = emptyList(), val monoOnly: Boolean = false) {
    /** The control that the strength slider changes. */
    val main: String get() = on.keys.first()

    /** Qualified names of the extra controls. */
    val extraNames: List<String> get() = extras.map { "$id.$it" }

    /** Qualified names of all controls of the module. */
    val names: List<String> get() = ModuleCatalog.MODULES.firstOrNull { it.id == id }?.params.orEmpty()

    fun isOn(s: Viewfinder.FilmSettings): Boolean = on.keys.any { abs(s[it] ?: 0f) > 1e-6f }

    fun set(s: Viewfinder.FilmSettings, enabled: Boolean): Viewfinder.FilmSettings =
        on.entries.fold(s) { acc, (k, v) -> acc.with(k, if (enabled) v else 0f) }
}

object SpecialEffects {
    private val O = EffectGroup.OPTICS
    private val F = EffectGroup.FILM
    private val P = EffectGroup.PRINT
    private val S = EffectGroup.PRESENTATION

    /** Rows grouped by [EffectGroup]: lens and filters, film and plate, print and press, presentation. */
    val ALL: List<SpecialEffect> = listOf(
        SpecialEffect("haze", O, mapOf("haze.density" to 0.1f), listOf("horizon")),
        SpecialEffect("ground_fog", O, mapOf("ground_fog.density" to 0.6f), listOf("thickness", "horizon")),
        SpecialEffect("light_rays", O, mapOf("light_rays.amount" to 1f), listOf("length", "sun_x", "sun_y")),
        SpecialEffect("prism", O, mapOf("prism.amount" to 0.7f), listOf("offset", "angle")),
        SpecialEffect("edge_smear", O, mapOf("edge_smear.amount" to 1f), listOf("clear", "length_mm", "angle")),
        SpecialEffect("lens_ghosts", O, mapOf("lens_ghosts.amount" to 1f, "lens_ghosts.coating" to 0.5f), listOf("coating")),
        SpecialEffect("anamorphic", O, mapOf("anamorphic.amount" to 0.5f), listOf("length")),
        // The shift also acts without distortion, so it counts as "on" and the switch clears it; 0 when switched on
        SpecialEffect("distortion", O, mapOf("distortion.amount" to -0.3f, "distortion.shift_v" to 0f, "distortion.shift_h" to 0f),
            listOf("kind", "shift_v", "shift_h")),
        SpecialEffect("coma", O, mapOf("coma.amount" to 0.5f), listOf("length")),
        SpecialEffect("motion_blur", O, mapOf("motion_blur.length" to 0.02f), listOf("angle", "parallax")),
        SpecialEffect("zoom_burst", O, mapOf("zoom_burst.amount" to 0.15f), listOf("protect", "dolly")),
        // Cameras with several frames in one picture (docs/50 #41 to #45): on = the shutter takes a burst, strength = interval
        SpecialEffect("sequence", O, mapOf("sequence.interval_s" to 0.2f, "sequence.auto_exposure" to 1f),
            listOf("kind", "slit", "reverse")),
        SpecialEffect("collodion", F, mapOf("collodion.amount" to 1f, "collodion.auto_exposure" to 1f),
            listOf("ortho", "edge", "auto_exposure")),
        SpecialEffect("daguerreotype", F, mapOf("daguerreotype.amount" to 1f), listOf("tarnish")),
        SpecialEffect("infrared", F, mapOf("infrared.amount" to 1f), listOf("kind", "foliage", "glow")),
        SpecialEffect("redscale", F, mapOf("redscale.amount" to 1f), listOf("ev")),
        SpecialEffect("solarization", F, mapOf("solarization.amount" to 1f), listOf("threshold")),
        SpecialEffect("autochrome", F, mapOf("autochrome.amount" to 1f), listOf("kind", "grain_um")),
        SpecialEffect("two_color", F, mapOf("two_color.amount" to 1f), listOf("balance")),
        // Three-colour separation (docs/50 C1): on = the shutter takes a burst of three frames
        SpecialEffect("trichrome", F, mapOf("trichrome.amount" to 1f), listOf("interval_s")),
        SpecialEffect("reticulation", F, mapOf("reticulation.amount" to 0.5f), listOf("cell_um")),
        SpecialEffect("uneven_dev", F, mapOf("uneven_dev.mottle" to 0.5f, "uneven_dev.surge" to 0.5f), listOf("surge")),
        SpecialEffect("lith", P, mapOf("lith.amount" to 1f), listOf("contrast", "warmth")),
        SpecialEffect("metal_toning", P, mapOf("metal_toning.amount" to 1f), listOf("kind"), monoOnly = true),
        SpecialEffect("posterize", P, mapOf("posterize.amount" to 1f), listOf("tones", "soft")),
        SpecialEffect("bas_relief", P, mapOf("bas_relief.amount" to 0.8f), listOf("shift_mm", "angle")),
        SpecialEffect("tone_line", P, mapOf("tone_line.amount" to 1f), listOf("width_mm", "threshold")),
        SpecialEffect("mordancage", P, mapOf("mordancage.amount" to 1f), listOf("lift", "shift_mm", "veil_mm")),
        SpecialEffect("alt_print", P, mapOf("alt_print.amount" to 1f), listOf("kind", "contrast")),
        SpecialEffect("anthotype", P, mapOf("anthotype.amount" to 1f), listOf("kind", "sun")),
        SpecialEffect("gum_print", P, mapOf("gum_print.amount" to 1f), listOf("kind", "coats", "pigment")),
        SpecialEffect("gravure", P, mapOf("gravure.amount" to 1f), listOf("kind", "warmth", "plate_mark")),
        SpecialEffect("dye_transfer", P, mapOf("dye_transfer.amount" to 1f), listOf("contrast", "saturation")),
        SpecialEffect("chromo_litho", P, mapOf("chromo_litho.amount" to 1f), listOf("tones", "saturation")),
        SpecialEffect("cyanotype", P, mapOf("cyanotype.amount" to 1f), listOf("contrast", "tea")),
        SpecialEffect("opalotype", P, mapOf("opalotype.amount" to 1f), listOf("soft", "spread_mm")),
        SpecialEffect("hand_color", P, mapOf("hand_color.amount" to 0.7f), listOf("saturation"), monoOnly = true),
        SpecialEffect("texture_screen", P, mapOf("texture_screen.amount" to 0.7f), listOf("kind", "pitch_mm")),
        SpecialEffect("halftone", P, mapOf("halftone.amount" to 1f), listOf("kind", "lpi")),
        SpecialEffect("screen_print", P, mapOf("screen_print.amount" to 1f), listOf("inks", "hue_first", "hue_second")),
        SpecialEffect("photocopy", P, mapOf("photocopy.amount" to 1f), listOf("contrast", "streaks")),
        SpecialEffect("spirit_copy", P, mapOf("spirit_copy.amount" to 1f), listOf("run", "fade")),
        SpecialEffect("instant_chem", P, mapOf("instant_chem.amount" to 0.5f), listOf("cast")),
        SpecialEffect("image_transfer", P, mapOf("image_transfer.amount" to 1f), listOf("bleed", "dropout")),
        SpecialEffect("carrier_border", P, mapOf("carrier_border.amount" to 1f), listOf("width_mm", "rough")),
        SpecialEffect("lantern_slide", S, mapOf("lantern_slide.amount" to 1f), listOf("mask_mm", "corner", "tape_mm")),
        SpecialEffect("scanner", S, mapOf("scanner.amount" to 1f), listOf("streaks", "shadow_noise")),
        SpecialEffect("projector", S, mapOf("projector.amount" to 1f), listOf("hotspot", "warmth")),
    ).filter { e -> ModuleCatalog.MODULES.any { it.id == e.id } }

    /** All controls of the special effects (the look card owns them like its other values). */
    val NAMES: List<String> get() = ALL.flatMap { it.names }

    /** Controls of the pre-exposure slider in the tone section (docs/50 F2); the card owns them too. */
    val PREFLASH: List<String> = listOf("preflash.amount", "preflash.ev").filter { ModuleCatalog.param(it) != null }

    /** Whether a special effect differs from the film [d] (title "geändert" (changed) of the collapsed section). */
    fun changed(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings): Boolean =
        NAMES.any { abs((s[it] ?: 0f) - (d[it] ?: 0f)) > 1e-3f }

    /** [s] with all special-effect controls and the pre-exposure taken from [card]. */
    fun copyFrom(s: Viewfinder.FilmSettings, card: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
        (NAMES + PREFLASH).fold(s) { acc, n -> card[n]?.let { acc.with(n, it) } ?: acc }

    /** Short names of controls that take whole numbers only (process kinds, number of coats, inks or tones, direction). */
    private val STEPPED = setOf("kind", "coats", "inks", "tones", "reverse")

    /** Whether the slider for [name] snaps to whole numbers. */
    fun isWhole(name: String): Boolean = name.substringAfter('.') in STEPPED

    /** Intermediate steps (tick marks) of the slider for [name]; 0 = none (also for a range of one step, e.g. 2…3). */
    fun steps(name: String): Int {
        val r = ModuleCatalog.param(name)?.range ?: return 0
        if (!isWhole(name)) return 0
        return ((r.endInclusive - r.start).roundToInt() - 1).coerceAtLeast(0)
    }

    /** Whether [name] is a process kind whose names come from its help text ([kindNames]). */
    fun isKind(name: String): Boolean = name.substringAfter('.') == "kind"

    /** Units that the slider shows after the value; other units of the catalog are words, not symbols. */
    private val UNITS = setOf("°", "µm", "mm", "EV", "lpi", "K", "s")

    /** Value text of a slider for [name]: whole numbers for steps and wide ranges, two decimals otherwise. */
    fun format(name: String): String {
        val p = ModuleCatalog.param(name)
        val span = p?.range?.let { it.endInclusive - it.start } ?: 1.0
        val number = if (isWhole(name) || span >= 20.0) "%.0f" else if (p?.unit == "EV") "%.1f" else "%.2f"
        return when (val u = p?.unit?.takeIf { it in UNITS }) {
            null -> number
            "°" -> "$number°"
            else -> "$number $u"
        }
    }

    /**
     * Names of the kinds from the help text of a `kind` control, e.g. "0 Platin (neutral kühl), 1 Palladium (…); …"
     * → ["Platin", "Palladium"]. Text in brackets and after the first ";" is dropped. Empty if the text does not follow
     * this pattern.
     */
    fun kindNames(help: String): List<String> {
        val plain = help.replace(Regex("\\([^)]*\\)"), "").substringBefore(';').trim().trimEnd('.')
        val parts = plain.split(',').map { it.trim() }
        val names = parts.mapIndexedNotNull { i, part ->
            Regex("^$i (.+)$").find(part)?.groupValues?.get(1)?.trim()?.replaceFirstChar { it.uppercase() }
        }
        return if (names.size == parts.size) names else emptyList()
    }
}
