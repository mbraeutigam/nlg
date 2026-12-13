package app.nlg.core.presets

/**
 * Layer of a module in the look (docs/51 §2). Film: emulsion, development and output. Settings ("Ton"): exposure,
 * gradation, color, and everything for which a film has a start value. Effects: style; off for every film, so the same
 * values fit any film and stay at a film change. Capture: how the picture was taken.
 */
enum class Layer { FILM, SETTINGS, EFFECTS, CAPTURE }

/** Table module → layer (docs/51 §2.3). A module belongs to exactly one layer; the tests check this against the catalog. */
object EffectLayer {
    private val FILM = setOf("core", "grain", "halation", "adjacency", "irradiation", "cross_process", "silver_retention",
        "silver_retention_print")
    private val SETTINGS = setOf("highlights", "split_tone", "matte", "preflash", "scene_optics", "lateral_ca", "dodge")
    private val CAPTURE = setOf("multi_exposure", "sandwich", "stack")
    private val EFFECTS = setOf(
        // Optics
        "haze", "ground_fog", "light_rays", "prism", "edge_smear", "lens_ghosts", "anamorphic", "distortion", "coma",
        "motion_blur", "zoom_burst", "vignette", "fringe", "light_leak", "glow", "veil", "diffusion", "graduated",
        "filter", "pinhole", "starburst", "defocus",
        // Film and plate
        "collodion", "daguerreotype", "infrared", "redscale", "solarization", "autochrome", "two_color", "reticulation",
        "uneven_dev", "crossover", "misregister", "sabattier_film",
        // Print and press
        "lith", "metal_toning", "toning", "sabattier_paper", "posterize", "bas_relief", "tone_line", "mordancage",
        "alt_print", "anthotype", "gum_print", "gravure", "dye_transfer", "chromo_litho", "cyanotype", "opalotype",
        "hand_color", "texture_screen", "halftone", "screen_print", "photocopy", "spirit_copy", "instant_chem",
        "image_transfer", "carrier_border",
        // Ageing
        "aging", "dust", "film_aging",
        // Presentation
        "paper_texture", "lantern_slide", "scanner", "projector",
        // Series (change the shot)
        "trichrome", "sequence",
    )

    internal val TABLE: Map<Layer, Set<String>> = mapOf(Layer.FILM to FILM, Layer.SETTINGS to SETTINGS, Layer.EFFECTS to EFFECTS,
        Layer.CAPTURE to CAPTURE)

    /** Layer of the module [module]; null for an unknown one. */
    fun of(module: String): Layer? = TABLE.entries.firstOrNull { module in it.value }?.key

    /** Borrowing (docs/51 §2.2): a recipe may set every control of [BORROW_MODULES] and the single controls in [BORROW]. */
    private val BORROW_MODULES = setOf("split_tone", "scene_optics", "lateral_ca")
    private val BORROW = setOf("core.push", "core.contrast", "core.brightness_ev", "grain.strength", "halation.strength",
        "adjacency.strength", "highlights.amount", "matte.amount")

    /** Whether a recipe may set the control [name] although it belongs to another layer. */
    fun mayBorrow(name: String): Boolean = name in BORROW || name.substringBefore('.') in BORROW_MODULES

    /** Whether the control [name] (`<module>.<control>`) belongs to a module of the effects layer. */
    fun isEffect(name: String): Boolean = name.substringBefore('.') in EFFECTS
}
