package app.nlg.core.lookui

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.EffectLayer
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.Layer
import app.nlg.core.presets.gen.ModuleCatalog
import app.nlg.core.presets.moduleId

/*
 * Switching an effect recipe on and off (docs/51 §3.3). Pure functions on look and controls, shared by viewfinder and
 * darkroom. [d] is always the state of the plain film.
 */

/** Blocks without those of the effects layer (dodging and multiple exposure stay). */
private fun Adjustments.withoutEffects(): Adjustments = copy(
    modules = modules.filterNot { EffectLayer.of(it.moduleId) == Layer.EFFECTS },
    moduleValues = moduleValues.filterKeys { k -> ModuleCatalog.byPackKey(k)?.let { EffectLayer.isEffect(it.name) } != true })

/** Look and controls without any effect; the controls that the recipe [label] borrowed return to the film [d]. */
fun withoutEffects(look: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                   label: EffectLabel?): Pair<Look, Viewfinder.FilmSettings> {
    val off = RecipeSettings.modules(d).filterKeys(EffectLayer::isEffect)
    val clean = label?.borrowed.orEmpty().fold(RecipeSettings.withModules(s, off)) { acc, n -> d[n]?.let { acc.with(n, it) } ?: acc }
    return look.copy(filter = null, aging = null, adjustments = look.adjustments.withoutEffects()) to clean
}

/**
 * Look and controls with the recipe [stack] replacing all current effects. [label] is the recipe that was on: its borrowed
 * controls return to the film [d] first. Without a
 * black-and-white image (![mono]) the effects that need one stay off.
 */
fun withEffects(look: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, label: EffectLabel?,
                stack: EffectStack, mono: Boolean): Pair<Look, Viewfinder.FilmSettings> {
    val (l, clean) = withoutEffects(look, s, d, label)
    val on = stack.values.live.entries.fold(clean) { acc, (n, v) -> acc.with(n, v) }
    val a = stack.values.adjustments
    return l.copy(filter = stack.filter, aging = stack.aging, adjustments = l.adjustments.copy(
        modules = l.adjustments.modules + a.modules, moduleValues = l.adjustments.moduleValues + a.moduleValues)) to
        (if (mono) on else withoutMonoEffects(on))
}

/** [label] as long as the look still differs from the plain film in effects or borrowed values; otherwise null. */
fun shownEffects(look: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, label: EffectLabel?): EffectLabel? =
    label?.takeUnless { same(look to s, withoutEffects(look, s, d, it)) }

/** Whether effects or borrowed values of the look differ from the recipe [stack] ("· geändert" (changed)). */
fun effectsDiffer(look: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, stack: EffectStack, mono: Boolean): Boolean =
    !same(look to s, withEffects(look, s, d, stack.label(), stack, mono))

private fun same(a: Pair<Look, Viewfinder.FilmSettings>, b: Pair<Look, Viewfinder.FilmSettings>): Boolean {
    // The order of the blocks has no meaning here
    fun Look.sorted() = copy(adjustments = adjustments.copy(modules = adjustments.modules.sorted()))
    return a.first.sorted() == b.first.sorted() && sameLookSettings(a.second, b.second)
}
