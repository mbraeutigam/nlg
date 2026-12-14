package app.nlg.core.lookui

import androidx.annotation.StringRes
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.lookui.gen.ModuleStrings
import app.nlg.core.presets.EffectLayer
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.gen.ModuleCatalog
import app.nlg.core.presets.moduleId
import kotlin.math.abs
import kotlin.math.roundToInt

/** Group of an effect in the sheet "Effekt hinzufügen" (add effect; docs/51 §4.2); the rows of [SpecialEffects.ALL] follow this order. */
enum class EffectGroup(@StringRes val label: Int) {
    OPTICS(R.string.look_special_optics),
    FILM(R.string.look_special_film),
    PRINT(R.string.look_special_print),
    AGEING(R.string.look_special_ageing),
    PRESENTATION(R.string.look_special_presentation),
    SERIES(R.string.look_special_series),
}

/**
 * One row of the effects layer (docs/51 §4). Live effects have a strength: [on] holds the controls that switching on sets
 * (qualified name → value, 0 when off), the first entry is the strength. The other controls of the module keep their
 * values. [extras]: further controls (short names) behind "Mehr" (more). [linked]: controls that always get the value of the strength.
 * Baked effects (front filter, expired film, blocks) are a choice: switching on selects [variant] in the [Look]. [module]: the module if it has several rows, otherwise its ID is [id]. [title]: name if the module has none of its own; [hint]: two or three
 * words on the visible result. [stillKinds]: kinds of a [series][EffectGroup.SERIES] effect that also work on a single frame.
 */
data class SpecialEffect(val id: String, val group: EffectGroup, @StringRes val hint: Int, val on: Map<String, Float> = emptyMap(),
                         val extras: List<String> = emptyList(), val monoOnly: Boolean = false, val paperOnly: Boolean = false,
                         val linked: List<String> = emptyList(), val module: String = id, val variant: String? = null,
                         @StringRes val title: Int? = null, val stillKinds: IntRange? = null) {
    /** Whether the row selects a variant instead of a strength. */
    val isChoice: Boolean get() = variant != null

    /** The control that the strength slider changes; only for effects with a strength. */
    val main: String get() = on.keys.first()

    /** Qualified names of the extra controls. */
    val extraNames: List<String> get() = extras.map { "$module.$it" }

    /** Qualified names of all live controls of the row: those of the module, or only its own if the module has several rows. */
    val names: List<String> get() = when {
        isChoice -> emptyList()
        module != id -> (on.keys + extraNames).toList()
        else -> ModuleCatalog.MODULES.firstOrNull { it.id == id }?.params.orEmpty()
    }

    fun isOn(s: Viewfinder.FilmSettings): Boolean = on.keys.any { abs(s[it] ?: 0f) > 1e-6f }

    fun set(s: Viewfinder.FilmSettings, enabled: Boolean): Viewfinder.FilmSettings =
        on.entries.fold(s) { acc, (k, v) -> acc.with(k, if (enabled) v else 0f) }

    /** [s] with the strength [v]. */
    fun withStrength(s: Viewfinder.FilmSettings, v: Float): Viewfinder.FilmSettings = (linked + main).fold(s) { acc, k -> acc.with(k, v) }

    /** The variant selected in [look]; null = off (always for an effect with a strength). */
    fun chosen(look: Look): String? = when {
        !isChoice -> null
        id == SpecialEffects.FILTER -> look.filter
        id == SpecialEffects.EXPIRED -> look.aging
        else -> look.adjustments.modules.firstOrNull { it.moduleId == module }
    }

    /**
     * [look] with the variant [v]; null switches the effect off. At most one block of a kind is on: a new one replaces the
     * old one. The effect values of the blocks that go are dropped, so the new variant starts with its own.
     */
    fun choose(look: Look, v: String?): Look = when (id) {
        SpecialEffects.FILTER -> look.copy(filter = v)
        SpecialEffects.EXPIRED -> look.copy(aging = v)
        else -> {
            val a = look.adjustments
            val gone = a.modules.map { it.moduleId }.filter { if (v == null) it == module else FilmLibrary.kindOfBlock(it) == FilmLibrary.kindOfBlock(module) } + module
            look.copy(adjustments = a.withModule(v) { it.moduleId in gone }.let { n ->
                n.copy(moduleValues = n.moduleValues.filterKeys { k ->
                    ModuleCatalog.byPackKey(k)?.let { it.module in gone && EffectLayer.isEffect(it.name) } != true
                })
            })
        }
    }

    fun isOn(look: Look, s: Viewfinder.FilmSettings): Boolean = if (isChoice) chosen(look) != null else isOn(s)

    /** Look and controls with the effect switched on (with the values of the row) or off. */
    fun set(look: Look, s: Viewfinder.FilmSettings, enabled: Boolean): Pair<Look, Viewfinder.FilmSettings> =
        if (isChoice) choose(look, variant.takeIf { enabled }) to s else look to set(s, enabled)

    /** Why the effect cannot be switched on in [scope]; null = it can. */
    @StringRes
    fun locked(scope: EffectScope): Int? = when {
        monoOnly && !scope.mono -> R.string.look_special_mono_only
        paperOnly && !scope.paper -> R.string.look_special_paper_only
        group == EffectGroup.SERIES && !scope.series && stillKinds == null -> R.string.look_special_capture_only
        else -> null
    }

    /** Kinds to choose from in [scope]; null = all. */
    fun kinds(scope: EffectScope): IntRange? = stillKinds.takeIf { !scope.series }

    /** Like [set], but without further frames the effect starts with a kind that works on a single one. */
    fun toggle(look: Look, s: Viewfinder.FilmSettings, scope: EffectScope): Pair<Look, Viewfinder.FilmSettings> {
        val on = !isOn(look, s)
        val (l, n) = set(look, s, on)
        val kinds = kinds(scope)?.takeIf { on } ?: return l to n
        return l to n.with("$module.kind", (n["$module.kind"] ?: 0f).coerceIn(kinds.first.toFloat(), kinds.last.toFloat()))
    }
}

/** What the look and the photo allow: a black-and-white image, black-and-white paper, several frames (always in the viewfinder). */
data class EffectScope(val mono: Boolean, val paper: Boolean, val series: Boolean = true)

object SpecialEffects {
    /** Row of the front filter ([Look.filter]). */
    const val FILTER = "front_filter"

    /** Row of the expired film ([Look.aging]). */
    const val EXPIRED = "expired_film"

    private val O = EffectGroup.OPTICS
    private val F = EffectGroup.FILM
    private val P = EffectGroup.PRINT
    private val A = EffectGroup.AGEING
    private val S = EffectGroup.PRESENTATION
    private val B = EffectGroup.SERIES

    /** Rows grouped by [EffectGroup]: lens and filters, film and plate, print and press, ageing, presentation, series. */
    val ALL: List<SpecialEffect> = listOf(
        SpecialEffect("haze", O, R.string.effect_hint_haze, mapOf("haze.density" to 0.1f), listOf("horizon")),
        SpecialEffect("ground_fog", O, R.string.effect_hint_ground_fog, mapOf("ground_fog.density" to 0.6f), listOf("thickness", "horizon")),
        SpecialEffect("light_rays", O, R.string.effect_hint_light_rays, mapOf("light_rays.amount" to 1f), listOf("length", "sun_x", "sun_y")),
        SpecialEffect("prism", O, R.string.effect_hint_prism, mapOf("prism.amount" to 0.7f), listOf("offset", "angle")),
        SpecialEffect("edge_smear", O, R.string.effect_hint_edge_smear, mapOf("edge_smear.amount" to 1f), listOf("clear", "length_mm", "angle")),
        SpecialEffect("lens_ghosts", O, R.string.effect_hint_lens_ghosts, mapOf("lens_ghosts.amount" to 1f, "lens_ghosts.coating" to 0.5f), listOf("coating")),
        SpecialEffect("anamorphic", O, R.string.effect_hint_anamorphic, mapOf("anamorphic.amount" to 0.5f), listOf("length")),
        // The shift also acts without distortion, so it counts as "on" and the switch clears it; 0 when switched on
        SpecialEffect("distortion", O, R.string.effect_hint_distortion, mapOf("distortion.amount" to -0.3f, "distortion.shift_v" to 0f, "distortion.shift_h" to 0f),
            listOf("kind", "shift_v", "shift_h")),
        SpecialEffect("coma", O, R.string.effect_hint_coma, mapOf("coma.amount" to 0.5f), listOf("length")),
        SpecialEffect("motion_blur", O, R.string.effect_hint_motion_blur, mapOf("motion_blur.length" to 0.02f), listOf("angle", "parallax")),
        SpecialEffect("zoom_burst", O, R.string.effect_hint_zoom_burst, mapOf("zoom_burst.amount" to 0.15f), listOf("protect", "dolly")),
        SpecialEffect("vignette", O, R.string.effect_hint_vignette, mapOf("vignette.ev" to 1f), listOf("shape"), title = R.string.modules_vignette),
        SpecialEffect("fringe", O, R.string.effect_hint_fringe, mapOf("fringe.strength" to 1f), listOf("mode", "width_um", "hue"),
            title = R.string.modules_fringe),
        SpecialEffect(FILTER, O, R.string.effect_hint_front_filter, variant = "gelb", title = R.string.factory_filter),
        SpecialEffect("graduated", O, R.string.effect_hint_graduated, variant = "verlauf2-weich", title = R.string.factory_group_graduated),
        SpecialEffect("diffusion", O, R.string.effect_hint_diffusion, variant = "flou1-2", title = R.string.effect_title_diffusion),
        SpecialEffect("glow", O, R.string.effect_hint_glow, variant = "aura135", title = R.string.effect_title_glow),
        SpecialEffect("veil", O, R.string.effect_hint_veil, variant = "patina35", title = R.string.effect_title_veil),
        SpecialEffect("light_leak", O, R.string.effect_hint_light_leak, variant = "rueckwand", title = R.string.factory_group_leak),
        SpecialEffect("collodion", F, R.string.effect_hint_collodion, mapOf("collodion.amount" to 1f, "collodion.auto_exposure" to 1f),
            listOf("ortho", "edge", "auto_exposure")),
        SpecialEffect("daguerreotype", F, R.string.effect_hint_daguerreotype, mapOf("daguerreotype.amount" to 1f), listOf("tarnish")),
        SpecialEffect("infrared", F, R.string.effect_hint_infrared, mapOf("infrared.amount" to 1f), listOf("kind", "foliage", "glow")),
        SpecialEffect("redscale", F, R.string.effect_hint_redscale, mapOf("redscale.amount" to 1f), listOf("ev")),
        SpecialEffect("solarization", F, R.string.effect_hint_solarization, mapOf("solarization.amount" to 1f), listOf("threshold")),
        SpecialEffect("autochrome", F, R.string.effect_hint_autochrome, mapOf("autochrome.amount" to 1f), listOf("kind", "grain_um")),
        SpecialEffect("two_color", F, R.string.effect_hint_two_color, mapOf("two_color.amount" to 1f), listOf("balance")),
        SpecialEffect("reticulation", F, R.string.effect_hint_reticulation, mapOf("reticulation.amount" to 0.5f), listOf("cell_um")),
        SpecialEffect("uneven_dev", F, R.string.effect_hint_uneven_dev, mapOf("uneven_dev.mottle" to 0.5f, "uneven_dev.surge" to 0.5f), listOf("surge")),
        SpecialEffect("crossover", F, R.string.effect_hint_crossover, mapOf("crossover.shadow" to 0.4f, "crossover.high" to 0.4f),
            listOf("high", "shadow_hue", "high_hue"), title = R.string.modules_crossover),
        // Red to the right and blue downward by the same amount, as in the Pro tab; the other two directions only switch off
        SpecialEffect("misregister", F, R.string.effect_hint_misregister, mapOf("misregister.r_x_um" to 20f, "misregister.b_y_um" to 20f,
            "misregister.r_y_um" to 0f, "misregister.b_x_um" to 0f), linked = listOf("misregister.b_y_um"), title = R.string.modules_misregister),
        SpecialEffect("sabattier_film", F, R.string.effect_hint_sabattier_film, variant = "sabattier-film",
            title = R.string.effect_title_sabattier_film),
        SpecialEffect("lith", P, R.string.effect_hint_lith, mapOf("lith.amount" to 1f), listOf("contrast", "warmth")),
        SpecialEffect("metal_toning", P, R.string.effect_hint_metal_toning, mapOf("metal_toning.amount" to 1f), listOf("kind"), monoOnly = true),
        SpecialEffect("posterize", P, R.string.effect_hint_posterize, mapOf("posterize.amount" to 1f), listOf("tones", "soft")),
        SpecialEffect("bas_relief", P, R.string.effect_hint_bas_relief, mapOf("bas_relief.amount" to 0.8f), listOf("shift_mm", "angle")),
        SpecialEffect("tone_line", P, R.string.effect_hint_tone_line, mapOf("tone_line.amount" to 1f), listOf("width_mm", "threshold")),
        SpecialEffect("mordancage", P, R.string.effect_hint_mordancage, mapOf("mordancage.amount" to 1f), listOf("lift", "shift_mm", "veil_mm")),
        SpecialEffect("alt_print", P, R.string.effect_hint_alt_print, mapOf("alt_print.amount" to 1f), listOf("kind", "contrast")),
        SpecialEffect("anthotype", P, R.string.effect_hint_anthotype, mapOf("anthotype.amount" to 1f), listOf("kind", "sun")),
        SpecialEffect("gum_print", P, R.string.effect_hint_gum_print, mapOf("gum_print.amount" to 1f), listOf("kind", "coats", "pigment")),
        SpecialEffect("gravure", P, R.string.effect_hint_gravure, mapOf("gravure.amount" to 1f), listOf("kind", "warmth", "plate_mark")),
        SpecialEffect("dye_transfer", P, R.string.effect_hint_dye_transfer, mapOf("dye_transfer.amount" to 1f), listOf("contrast", "saturation")),
        SpecialEffect("chromo_litho", P, R.string.effect_hint_chromo_litho, mapOf("chromo_litho.amount" to 1f), listOf("tones", "saturation")),
        SpecialEffect("cyanotype", P, R.string.effect_hint_cyanotype, mapOf("cyanotype.amount" to 1f), listOf("contrast", "tea")),
        SpecialEffect("opalotype", P, R.string.effect_hint_opalotype, mapOf("opalotype.amount" to 1f), listOf("soft", "spread_mm")),
        SpecialEffect("hand_color", P, R.string.effect_hint_hand_color, mapOf("hand_color.amount" to 0.7f), listOf("saturation"), monoOnly = true),
        SpecialEffect("texture_screen", P, R.string.effect_hint_texture_screen, mapOf("texture_screen.amount" to 0.7f), listOf("kind", "pitch_mm")),
        SpecialEffect("halftone", P, R.string.effect_hint_halftone, mapOf("halftone.amount" to 1f), listOf("kind", "lpi")),
        SpecialEffect("screen_print", P, R.string.effect_hint_screen_print, mapOf("screen_print.amount" to 1f), listOf("inks", "hue_first", "hue_second")),
        SpecialEffect("photocopy", P, R.string.effect_hint_photocopy, mapOf("photocopy.amount" to 1f), listOf("contrast", "streaks")),
        SpecialEffect("spirit_copy", P, R.string.effect_hint_spirit_copy, mapOf("spirit_copy.amount" to 1f), listOf("run", "fade")),
        SpecialEffect("instant_chem", P, R.string.effect_hint_instant_chem, mapOf("instant_chem.amount" to 0.5f), listOf("cast")),
        SpecialEffect("image_transfer", P, R.string.effect_hint_image_transfer, mapOf("image_transfer.amount" to 1f), listOf("bleed", "dropout")),
        SpecialEffect("carrier_border", P, R.string.effect_hint_carrier_border, mapOf("carrier_border.amount" to 1f), listOf("width_mm", "rough")),
        SpecialEffect("toning", P, R.string.effect_hint_toning, paperOnly = true, variant = "sepia", title = R.string.effect_title_toning),
        SpecialEffect("sabattier_paper", P, R.string.effect_hint_sabattier_paper, paperOnly = true, variant = "sabattier-papier",
            title = R.string.effect_title_sabattier_paper),
        SpecialEffect("dust", A, R.string.effect_hint_dust, mapOf("dust.amount" to 0.4f), listOf("size_um"), title = R.string.modules_dust),
        SpecialEffect("scratches", A, R.string.effect_hint_scratches, mapOf("dust.scratches" to 0.4f), module = "dust", title = R.string.modules_scratches),
        SpecialEffect("fading", A, R.string.effect_hint_fading, mapOf("aging.fade" to 0.4f), listOf("fade_light"), module = "aging",
            title = R.string.modules_fade),
        SpecialEffect("yellowing", A, R.string.effect_hint_yellowing, mapOf("aging.yellowing" to 0.5f), module = "aging", title = R.string.modules_yellowing),
        SpecialEffect("silvering", A, R.string.effect_hint_silvering, mapOf("aging.silvering" to 0.5f), module = "aging", title = R.string.modules_silvering),
        SpecialEffect(EXPIRED, A, R.string.effect_hint_expired_film, variant = "zimmer10", title = R.string.effect_title_expired_film),
        SpecialEffect("paper_texture", S, R.string.effect_hint_paper_texture, mapOf("paper_texture.amount" to 0.5f), listOf("kind", "size_um"),
            title = R.string.modules_paper_texture),
        SpecialEffect("lantern_slide", S, R.string.effect_hint_lantern_slide, mapOf("lantern_slide.amount" to 1f), listOf("mask_mm", "corner", "tape_mm")),
        SpecialEffect("scanner", S, R.string.effect_hint_scanner, mapOf("scanner.amount" to 1f), listOf("streaks", "shadow_noise")),
        SpecialEffect("projector", S, R.string.effect_hint_projector, mapOf("projector.amount" to 1f), listOf("hotspot", "warmth")),
        // Cameras with several frames in one picture (docs/50 #41 to #45): on = the shutter takes a burst, strength = interval
        SpecialEffect("sequence", B, R.string.effect_hint_sequence, mapOf("sequence.interval_s" to 0.2f, "sequence.auto_exposure" to 1f),
            listOf("kind", "slit", "reverse"), stillKinds = 3..4),
        // Three-colour separation (docs/50 C1): on = the shutter takes a burst of three frames
        SpecialEffect("trichrome", B, R.string.effect_hint_trichrome, mapOf("trichrome.amount" to 1f), listOf("interval_s")),
    )

    /** All controls of the special effects (the look card owns them like its other values). */
    val NAMES: List<String> get() = ALL.flatMap { it.names }.distinct()

    /** Controls of the pre-exposure slider in the tone section (docs/50 F2); the card owns them too. */
    val PREFLASH: List<String> = listOf("preflash.amount", "preflash.ev").filter { ModuleCatalog.param(it) != null }

    /**
     * Rows of the section "Effekte" (effects): the effects that are on, and those in [kept] that the user set to 0 a moment
     * ago. A kept row goes when its effect is locked in [scope].
     */
    fun rows(look: Look, s: Viewfinder.FilmSettings, kept: Collection<String>, scope: EffectScope): List<SpecialEffect> =
        ALL.filter { it.isOn(look, s) || it.id in kept && it.locked(scope) == null }

    /** [s] with all special-effect controls and the pre-exposure taken from [card]. */
    fun copyFrom(s: Viewfinder.FilmSettings, card: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
        (NAMES + PREFLASH).fold(s) { acc, n -> card[n]?.let { acc.with(n, it) } ?: acc }

    /** Short names of controls that take whole numbers only (process kinds, number of coats, inks or tones, direction). */
    private val STEPPED = setOf("kind", "mode", "fade_light", "coats", "inks", "tones", "reverse")

    /** Whether the slider for [name] snaps to whole numbers. */
    fun isWhole(name: String): Boolean = name.substringAfter('.') in STEPPED

    /** Useful part of wide catalog ranges for the sliders, as in the Pro tab. */
    private val RANGES = mapOf("vignette.ev" to -1.0..2.0, "fringe.width_um" to 5.0..80.0, "misregister.r_x_um" to 0.0..60.0,
        "dust.size_um" to 10.0..200.0, "paper_texture.size_um" to 20.0..300.0)

    /** Range of the slider for [name]; null for an unknown control. */
    fun range(name: String): ClosedFloatingPointRange<Double>? = RANGES[name] ?: ModuleCatalog.param(name)?.range

    /** Intermediate steps (tick marks) of the slider for [name]; 0 = none (also for a range of one step, e.g. 2…3). */
    fun steps(name: String): Int {
        val r = range(name) ?: return 0
        if (!isWhole(name)) return 0
        return ((r.endInclusive - r.start).roundToInt() - 1).coerceAtLeast(0)
    }

    /** Labels of controls whose module has no generated texts (`ui: own`), as in the Pro tab. */
    private val LABELS = mapOf("vignette.ev" to R.string.factory_strength, "vignette.shape" to R.string.modules_vignette_shape,
        "fringe.strength" to R.string.factory_strength, "fringe.mode" to R.string.effect_label_fringe_mode,
        "fringe.width_um" to R.string.modules_fringe_width, "fringe.hue" to R.string.modules_hue,
        "crossover.shadow" to R.string.modules_cross_shadows, "crossover.high" to R.string.modules_cross_highlights,
        "crossover.shadow_hue" to R.string.effect_label_hue_shadows, "crossover.high_hue" to R.string.effect_label_hue_highlights,
        "misregister.r_x_um" to R.string.factory_strength, "dust.amount" to R.string.factory_strength,
        "dust.size_um" to R.string.modules_dust_size, "dust.scratches" to R.string.factory_strength, "aging.fade" to R.string.factory_strength,
        "aging.fade_light" to R.string.effect_label_fade_cause, "aging.yellowing" to R.string.factory_strength,
        "aging.silvering" to R.string.factory_strength, "paper_texture.amount" to R.string.factory_strength,
        "paper_texture.size_um" to R.string.modules_texture_size)

    /** Label of the slider for [name]; null if it has none. */
    @StringRes
    fun label(name: String): Int? = ModuleStrings.label(name) ?: LABELS[name]

    /** Names of the kinds of controls without a help text ([kindNames]). */
    val KINDS = mapOf("fringe.mode" to listOf(R.string.modules_fringe_highlights, R.string.modules_fringe_edges),
        "aging.fade_light" to listOf(R.string.modules_fade_dark, R.string.modules_fade_light))

    /** Whether [name] is a process kind whose names come from its help text ([kindNames]). */
    fun isKind(name: String): Boolean = name.substringAfter('.') == "kind"

    /** Units that the slider shows after the value; other units of the catalog are words, not symbols. */
    private val UNITS = setOf("°", "µm", "mm", "EV", "lpi", "K", "s")

    /** Value text of a slider for [name]: whole numbers for steps and wide ranges, two decimals otherwise. */
    fun format(name: String): String {
        val p = ModuleCatalog.param(name)
        val span = range(name)?.let { it.endInclusive - it.start } ?: 1.0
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
