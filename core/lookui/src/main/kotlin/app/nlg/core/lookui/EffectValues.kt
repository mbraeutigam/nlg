package app.nlg.core.lookui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLayer
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.Layer
import app.nlg.core.presets.OutputKind
import app.nlg.core.presets.moduleId
import app.nlg.core.lookui.gen.ModuleStrings
import app.nlg.core.presets.gen.ModuleCatalog

/*
 * Effects layer in the controls (docs/51 §3): effects stay when the film, its speed, the output or the light changes.
 * Pure functions, shared by viewfinder and darkroom.
 */

/** Whether [film] with an output of [kind] gives a black-and-white image: such a film or black-and-white paper; unknown film = yes. */
fun FilmLibrary.isMono(film: String?, kind: OutputKind): Boolean =
    kind.isPaper || films.firstOrNull { it.id == film }?.type.let { it == null || it == "bw" }

/**
 * The effects of [from] (exact values) over the controls [onto] of another film; everything else is that of [onto].
 * [borrowed] are the controls of other layers that the active recipe set ([EffectLabel][app.nlg.core.presets.EffectLabel]);
 * they stay too. On an image that is not black-and-white (![mono]) the effects that need one ([SpecialEffect.monoOnly]) switch off.
 */
fun handOverEffects(from: Viewfinder.FilmSettings, onto: Viewfinder.FilmSettings, mono: Boolean,
                    borrowed: List<String> = emptyList()): Viewfinder.FilmSettings {
    val all = borrowed.fold(RecipeSettings.withModules(onto, RecipeSettings.modules(from).filterKeys(EffectLayer::isEffect))) { acc, n ->
        from[n]?.let { acc.with(n, it) } ?: acc
    }
    return if (mono) all else withoutMonoEffects(all)
}

/** [s] without the effects that need a black-and-white image. */
internal fun withoutMonoEffects(s: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
    SpecialEffects.ALL.filter { it.monoOnly }.fold(s) { acc, e -> e.set(acc, false) }

/** Effects of [s] that [handOverEffects] switches off without a black-and-white image (for [MonoOffHint]). */
fun monoEffectsOn(s: Viewfinder.FilmSettings): List<SpecialEffect> = SpecialEffects.ALL.filter { it.monoOnly && it.isOn(s) }

/**
 * Controls after a new output of the same film: the values of the output (brightness, filtration, printing light) from
 * [new], everything else stays as in [s].
 */
fun withOutputValues(s: Viewfinder.FilmSettings, new: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
    s.copy(brightnessEv = new.brightnessEv, filtrationCc = new.filtrationCc, printerPoints = new.printerPoints)

/**
 * Adjustments after a film change: the film's own ones (groups, baked values) go, the creative blocks stay, those of the
 * effects layer with their values.
 */
fun Adjustments.forOtherFilm(): Adjustments = Adjustments(modules = modules,
    moduleValues = moduleValues.filterKeys { k -> ModuleCatalog.byPackKey(k)?.let { EffectLayer.isEffect(it.name) } == true })

/** Only the blocks of the effects layer with their values (preset bar), without dodging, multiple exposure and the film's own ones. */
fun Adjustments.onlyEffects(): Adjustments = forOtherFilm().let { a ->
    a.copy(modules = a.modules.filter { EffectLayer.of(it.moduleId) == Layer.EFFECTS })
}

/** Hint that the effects [off] were switched off because the new film gives a color image; [onShown] clears them. */
@Composable
fun MonoOffHint(snackbar: SnackbarHostState, off: List<SpecialEffect>, onShown: () -> Unit) {
    if (off.isEmpty()) return
    val names = off.map { e -> ModuleStrings.title(e.id)?.let { stringResource(it) } ?: e.id }.joinToString()
    val text = stringResource(R.string.look_effect_mono_off, names)
    LaunchedEffect(text) {
        try { snackbar.showSnackbar(text) } finally { onShown() }
    }
}
