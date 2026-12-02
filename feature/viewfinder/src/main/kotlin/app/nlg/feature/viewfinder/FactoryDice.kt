package app.nlg.feature.viewfinder

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.OutputKind
import kotlin.random.Random

/**
 * Dice in the Presets Factory (docs/15 §11): per tab or everything at once. Deliberately tame: only in ranges in
 * which a preset still looks good. The exposure (ev) always stays as it is. Pure functions without Compose,
 * so that the tests run with fixed randomness.
 */
internal object FactoryDice {
    /** What the library offers (from [FilmLibrary], by hand for tests). */
    data class Choices(
        val films: List<String>,
        val outputs: (String) -> List<String>,
        val crossOutputs: (String) -> List<String>,
        val outputKind: (String?) -> OutputKind,
        val filters: List<String>,
        val agings: List<String>,
        /** Creative blocks: ID → kind (optics, graduated, leak, darkroom; without multiple exposure). */
        val modules: List<Pair<String, String>>,
        val paperOnly: Set<String> = emptySet(),
    ) {
        companion object {
            fun of(lib: FilmLibrary) = Choices(
                films = lib.carouselFilms.map { it.id },
                outputs = { lib.film(it).outputs },
                crossOutputs = { lib.film(it).crossOutputs },
                outputKind = lib::outputKind,
                filters = lib.filters.map { it.id },
                agings = lib.agings.map { it.id },
                // Multiple exposure needs several captures: do not roll the dice
                modules = lib.modules.filter { it.kind != "multi" }.map { it.id to it.kind },
                paperOnly = lib.modules.filter { it.paperOnly }.map { it.id }.toSet(),
            )
        }
    }

    // Tame ranges
    // Push brightens here (exposure stays): only a little, Normal most often
    val PUSH_STEPS = listOf(-0.5f, 0f, 0f, 0f, 0.5f, 1f)
    const val CROSS_CHANCE = 0.1
    const val FILTER_CHANCE = 0.3
    /** Roll everything: change the scene light only rarely (wrong light gives strong tints). */
    const val LIGHT_CHANCE_ALL = 0.3
    const val AGING_CHANCE = 0.25
    const val MAX_EFFECTS = 1  // two strong ones together (e.g. Flou 1 and light leak) wash out the image
    val CONTRAST = 0.8f..1.3f
    val STRENGTH = 0.7f..1.5f
    val SHADOWS = -0.3f..0.3f
    val GRAIN = 0.6f..1.6f
    const val CC = 15f        // CC filtration ± (scan)
    const val POINTS = 5f     // printing light points ± (print)
    const val MODULE_CHANCE = 0.3
    const val STEP_OFF_CHANCE = 0.3  // halation, adjacency effects: flip the film's setting (grain not)

    /** Different film (never the same), output of the film; light, filter, aging and blocks stay. */
    fun film(current: String?, ch: Choices, rnd: Random): String? =
        ch.films.filter { it != current }.randomOrNull(rnd)

    /** Output, cross processing, push. */
    fun develop(s: FilmState.Snapshot, ch: Choices, rnd: Random): FilmState.Snapshot {
        val id = s.selected ?: return s
        val crossOuts = ch.crossOutputs(id)
        val cross = crossOuts.isNotEmpty() && rnd.nextDouble() < CROSS_CHANCE
        val output = (if (cross) crossOuts else ch.outputs(id)).randomOrNull(rnd) ?: s.output
        return s.copy(cross = cross, output = output, settings = s.settings?.copy(push = PUSH_STEPS.random(rnd)))
    }

    /** Scene light and attachment filter. */
    fun light(s: FilmState.Snapshot, ch: Choices, rnd: Random): FilmState.Snapshot =
        s.copy(light = SceneLight.entries.random(rnd),
            filter = if (ch.filters.isNotEmpty() && rnd.nextDouble() < FILTER_CHANCE) ch.filters.random(rnd) else null)

    /** Aging and 0 … 1 creative block (at most one per kind, paper blocks only on paper). */
    fun effects(s: FilmState.Snapshot, ch: Choices, rnd: Random): FilmState.Snapshot {
        val paper = ch.outputKind(s.output).isPaper
        val usable = ch.modules.filter { (id, _) -> paper || id !in ch.paperOnly }
        val kinds = usable.map { it.second }.distinct().shuffled(rnd).take(rnd.nextInt(MAX_EFFECTS + 1))
        val modules = kinds.map { k -> usable.filter { it.second == k }.random(rnd).first }
        // Multiple exposure, if already chosen, stays (belongs to the capture)
        val kept = s.adjustments.modules.filter { id -> ch.modules.none { it.first == id } }
        return s.copy(aging = if (ch.agings.isNotEmpty() && rnd.nextDouble() < AGING_CHANCE) ch.agings.random(rnd) else null,
            adjustments = s.adjustments.copy(modules = kept + modules))
    }

    /** Fine tuning around the film's values [d]: strength, contrast, shadows, grain, color (scan: CC, print: light points). */
    fun tune(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind, rnd: Random): Viewfinder.FilmSettings {
        fun r(range: ClosedFloatingPointRange<Float>) = range.start + rnd.nextFloat() * (range.endInclusive - range.start)
        fun around(v: Float, plus: Float) = v + (rnd.nextFloat() * 2f - 1f) * plus
        return s.copy(
            strength = r(STRENGTH),
            contrast = d.contrast * r(CONTRAST),
            shadows = r(SHADOWS),
            grain = if (s.grain > 0f) d.grain.takeIf { it > 0f }?.let { it * r(GRAIN) } ?: r(GRAIN) else 0f,
            // Deliberately only for scan, not for slide and neutral, although CC filtration applies there too (decided so)
            filtrationCc = if (kind == OutputKind.SCAN) d.filtrationCc.map { around(it, CC) } else s.filtrationCc,
            printerPoints = if (kind.colorControl == OutputKind.ColorControl.PRINTER_POINTS) d.printerPoints.map { around(it, POINTS) } else s.printerPoints,
        )
    }

    /** Tab "Bausteine" (blocks): steps of the chain and the blocks from lens, color crossover, lab, age. */
    fun modules(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind, rnd: Random): Viewfinder.FilmSettings {
        fun r(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)
        fun on() = rnd.nextDouble() < MODULE_CHANCE
        fun step(film: Float): Float {
            val filmOn = film > 0f
            val wantOn = if (rnd.nextDouble() < STEP_OFF_CHANCE) !filmOn else filmOn
            return if (wantOn) film.takeIf { it > 0f } ?: 1f else 0f
        }
        val misreg = if (on()) r(5f, 25f) else 0f
        val fade = if (on()) r(0.1f, 0.4f) else 0f
        return s.copy(
            halation = step(d.halation), adjacency = step(d.adjacency),  // grain stays as it is (never roll the dice)
            lateralCa = if (on()) r(2f, 8f) else 0f,
            vignetteEv = if (on()) r(0.3f, 1f) else 0f, vignetteShape = r(0.3f, 0.7f),
            fringe = if (on()) r(0.2f, 0.6f) else 0f, fringeMode = if (rnd.nextBoolean()) 0f else 1f,
            crossShadow = if (on()) r(0.1f, 0.4f) else 0f, crossShadowHue = r(0f, 360f),
            crossHigh = if (on()) r(0.1f, 0.4f) else 0f, crossHighHue = r(0f, 360f),
            misregRxUm = misreg, misregRyUm = 0f, misregBxUm = 0f, misregByUm = misreg,
            fade = fade, fadeLight = if (rnd.nextBoolean()) 0f else 1f,
            yellowing = if (on()) r(0.1f, 0.4f) else 0f,
            paperTexture = if (kind.isPaper && on()) r(0.2f, 0.6f) else 0f,
            dust = if (on()) r(0.1f, 0.4f) else 0f,
            scratches = if (on()) r(0.1f, 0.3f) else 0f,
        )
    }

    /** Everything except film and fine tuning in one state (film is chosen before, controls after baking). */
    fun allButSettings(s: FilmState.Snapshot, ch: Choices, rnd: Random): FilmState.Snapshot {
        val d = develop(s, ch, rnd)
        val l = light(d, ch, rnd).let { if (rnd.nextDouble() < LIGHT_CHANCE_ALL) it else it.copy(light = s.light) }
        return effects(l, ch, rnd)
    }
}
