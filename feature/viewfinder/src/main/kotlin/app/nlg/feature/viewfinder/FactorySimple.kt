package app.nlg.feature.viewfinder

import app.nlg.core.media.Roll
import app.nlg.core.design.LocalSecureSince
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import app.nlg.core.media.DevelopService
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.nlg.core.design.SceneLight
import app.nlg.core.design.creativeLabel
import app.nlg.core.design.outputLabel
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.settings.UiMode
import app.nlg.core.lookui.SpecialEffects
import app.nlg.core.lookui.Character
import app.nlg.core.lookui.EffectPick
import app.nlg.core.lookui.LookCard
import app.nlg.core.lookui.LookSteps
import app.nlg.core.lookui.Warmth
import app.nlg.core.lookui.handOverEffects
import app.nlg.core.lookui.isMono
import app.nlg.core.lookui.withEffects
import app.nlg.core.lookui.withoutEffects
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.OutputKind
import app.nlg.core.lookui.R as LookuiR
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.random.Random

/*
 * Simple mode of the Presets Factory (docs/34 §4.1): the look card instead of the tabs. What only Pro shows stays active in the
 * preset; "Pro-Werte aktiv" (Pro values active) in the viewfinder and the sheet behind it name it.
 */

/** What in the look only Pro shows (docs/34 §3.2), in the order of the tabs. */
internal sealed interface ProValue {
    data class Output(val id: String, val name: String) : ProValue
    data object Cross : ProValue
    data class Light(val light: SceneLight) : ProValue
    data class Filter(val id: String, val name: String) : ProValue
    data class Aging(val id: String, val name: String) : ProValue
    data class Modules(val names: List<Pair<String, String>>) : ProValue
    /** Groups from other films or individual values of the schema. */
    data object Groups : ProValue
    /** Fine tuning outside the card (edges, lens, filtration in red and green …). */
    data object Tune : ProValue
}

/**
 * Values of the look that the look card does not show; empty = everything can be set in the card. The values of the active
 * effect recipe do not count: its tile shows them.
 */
internal fun proValues(c: ViewfinderController, f: FilmState): List<ProValue> {
    val id = f.selected ?: return emptyList()
    val lib = c.filmLibrary
    // Unknown film (e.g. orphaned own preset): nothing to show instead of an exception during composition
    val film = runCatching { lib.film(id) }.getOrNull() ?: return emptyList()
    val d = c.filmDefaults
    val recipe = f.effects?.let { lib.effectStack(it.id) }
    val s = f.settings?.let { s -> if (recipe == null || d == null) s else withoutRecipeValues(s, d, recipe) }
    val out = mutableListOf<ProValue>()
    if (f.output != null && f.output != film.defaultOutput && !f.cross)
        out += ProValue.Output(f.output!!, lib.outputs.firstOrNull { it.id == f.output }?.name ?: f.output!!)
    if (f.cross) out += ProValue.Cross
    if (f.light != SceneLight.AUTO) out += ProValue.Light(f.light)
    f.filter?.takeIf { it != recipe?.filter }?.let { fl -> out += ProValue.Filter(fl, lib.filters.firstOrNull { it.id == fl }?.name ?: fl) }
    val character = Character.of(f.aging, s?.matte ?: 0f)
    if (character == null) f.aging?.takeIf { it != recipe?.aging }?.let { a -> out += ProValue.Aging(a, lib.agings.firstOrNull { it.id == a }?.name ?: a) }
    val modules = f.adjustments.modules - recipe?.values?.adjustments?.modules.orEmpty().toSet()
    if (modules.isNotEmpty()) out += ProValue.Modules(modules.map { m -> m to (lib.module(m)?.name ?: m) })
    if (f.adjustments.groups.isNotEmpty() || f.adjustments.values.isNotEmpty()) out += ProValue.Groups
    if (s != null && d != null && tunedBeyondCard(s, d, lib.outputKind(f.output))) out += ProValue.Tune
    return out
}

/** [s] with the film's values [d] for every control that still has the value of the recipe [stack] (within 0.001). */
internal fun withoutRecipeValues(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, stack: EffectStack): Viewfinder.FilmSettings =
    stack.values.live.entries.fold(s) { acc, (n, v) ->
        val film = d[n]
        if (film != null && abs((s[n] ?: v) - v) < 1e-3f) acc.with(n, film) else acc
    }

/** Hint "Pro-Werte aktiv" (Pro values active) (docs/34 §3.2): the look has values that simple mode does not show. */
internal fun hiddenInSimple(c: ViewfinderController, f: FilmState): Boolean = proValues(c, f).isNotEmpty()

/** Fine-tuning values that the card does not have; the card's own values (warmth included) do not count. */
internal fun tunedBeyondCard(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind): Boolean {
    fun ne(a: Float, b: Float) = abs(a - b) > 1e-3f
    // Card values back to the film; a matte from Pro (not a step of the character) still counts
    val cardMatte = Character.entries.any { abs(it.matte - s.matte) < 1e-3f }
    val t = withCardValues(s, d, d, kind).let { if (cardMatte) it else it.copy(matte = s.matte) }
    return ne(t.brightnessEv, d.brightnessEv) || RecipeSettings.modules(t) != RecipeSettings.modules(d) ||
        ne(t.filtrationCc[0], d.filtrationCc[0]) || ne(t.filtrationCc[1], d.filtrationCc[1]) ||
        ne(t.printerPoints[0], d.printerPoints[0]) || ne(t.printerPoints[1], d.printerPoints[1])
}

/**
 * [s] with the values that the look card sets taken from [card] (both relative to the film [d]); strength and
 * everything outside the card stay. The warmth moves along the color temperature, other filtration stays.
 */
internal fun withCardValues(s: Viewfinder.FilmSettings, card: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                            kind: OutputKind): Viewfinder.FilmSettings =
    Warmth.with(s.copy(push = card.push, ev = card.ev, contrast = card.contrast, highlights = card.highlights,
        shadows = card.shadows, splitShadow = card.splitShadow, splitShadowHue = card.splitShadowHue,
        splitHigh = card.splitHigh, splitHighHue = card.splitHighHue, splitBalance = card.splitBalance,
        grain = card.grain, halation = card.halation, bloom = card.bloom, bloomTint = card.bloomTint,
        bloomTintHue = card.bloomTintHue, bloomNeutral = card.bloomNeutral, vignetteEv = card.vignetteEv,
        adjacency = card.adjacency, matte = card.matte).let { SpecialEffects.copyFrom(it, card) }, d, kind,
        Warmth.of(card, d, kind))

/** [s] moved from film [from] onto film [to]: every value keeps its offset from the film. */
internal fun carried(s: Viewfinder.FilmSettings, from: Viewfinder.FilmSettings, to: Viewfinder.FilmSettings): Viewfinder.FilmSettings {
    if (from == to) return s
    val a = RecipeSettings.toNamed(s)
    val o = RecipeSettings.toNamed(from)
    val n = RecipeSettings.toNamed(to)
    val moved = a.mapValues { (k, v) -> val x = n[k]; val y = o[k]; if (x != null && y != null) x + v - y else v }
    return RecipeSettings.fromNamed(moved + n.filterKeys { it !in a })
}

/**
 * Values after a dice of the card: card values at random on the film [d], character matte from [ch]; strength and
 * everything else from [old] (values on the film [from]). The effects stay as they are, except those that need a
 * black-and-white image ([mono]).
 */
internal fun diceCardValues(old: Viewfinder.FilmSettings, from: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                            kind: OutputKind, ch: Character, rnd: Random, mono: Boolean): Viewfinder.FilmSettings =
    carried(old, from, d).copy(strength = old.strength).let { base ->
        withCardValues(base, SpecialEffects.copyFrom(LookSteps.random(d, d, kind, rnd).copy(matte = ch.matte), base), d, kind)
    }.let { handOverEffects(old, it, mono) }

/** Label of a Pro value for the sheet "Pro-Werte aktiv" (Pro values active), e.g. "Ausgabe: Baryt warm" (output: warm baryta). */
@Composable
internal fun proValueLabel(v: ProValue): String = when (v) {
    is ProValue.Output -> stringResource(LookuiR.string.factory_output) + ": " + outputLabel(v.id, v.name)
    ProValue.Cross -> stringResource(R.string.pro_value_cross)
    is ProValue.Light -> stringResource(LookuiR.string.factory_scene_light) + ": " + stringResource(v.light.label)
    is ProValue.Filter -> stringResource(LookuiR.string.factory_filter) + ": " + creativeLabel(v.id, v.name)
    is ProValue.Aging -> stringResource(LookuiR.string.factory_aging) + ": " + creativeLabel(v.id, v.name)
    is ProValue.Modules -> stringResource(LookuiR.string.factory_section_modules) + ": " +
        v.names.map { (id, name) -> creativeLabel(id, name) }.joinToString()
    ProValue.Groups -> stringResource(R.string.pro_value_groups)
    ProValue.Tune -> stringResource(LookuiR.string.factory_section_tune)
}

/** Look card of the factory: the same as in the darkroom, tied to the viewfinder's look. */
@Composable
internal fun FactoryLookCard(c: ViewfinderController, f: FilmState, state: FactoryState, onPro: () -> Unit,
                             modifier: Modifier = Modifier) {
    val lib = c.filmLibrary
    val s = f.settings ?: return
    val d = c.filmDefaults ?: s
    val kind = lib.outputKind(f.output)
    val context = LocalContext.current
    val service = remember { DevelopService.get(context) }
    val secure = LocalSecureSince.current != null
    // Preview from the newest photo; not from the lock screen and not from undeveloped rolls
    val latest by produceState<java.io.File?>(null, secure) {
        value = if (secure) null else withContext(Dispatchers.IO) {
            runCatching {
                val hidden = c.capture.rollService.rolls.all().filter { it.state != Roll.State.DEVELOPED }.flatMap { it.shots }.toSet()
                service.store.shots().firstOrNull { it.name !in hidden }
            }.getOrNull()
        }
    }
    DisposableEffect(service) { onDispose { service.filmPreviews.release() } }
    val preview: (suspend (String) -> android.graphics.Bitmap?)? = latest?.let { dng ->
        remember(dng) { { film: String -> service.filmPreviews.load(dng, film) } }
    }
    LookCard(lib, f.selected, s, d, kind, f.aging,
        onFilm = { id -> state.edit(f) { f.switchFilm(id) } },
        // Speed of the same family: contrast, grain and the rest stay (as the ISO gesture); own presets switch the film
        onSpeed = { id -> if (id != f.selected) state.edit(f) { if (f.userPreset != null) f.switchFilm(id) else f.chooseSpeed(id) } },
        onSettings = { n -> state.edit(f) { f.change(n) } },
        onCharacter = { ch -> state.edit(f) { f.apply(then = setCharacter(c, f, ch)) } },
        onPro = onPro.takeIf { UiMode.SWITCH_VISIBLE }, modifier = modifier, filmPreview = preview,
        effects = factoryLook(c, f)?.let { look -> EffectPick(look, f.effects) { pickEffects(c, f, state, it) } })
}

/** Effect recipe on ([stack]) or off (null) as one step in the history; bakes only if filter, aging or a block changes. */
internal fun pickEffects(c: ViewfinderController, f: FilmState, state: FactoryState, stack: EffectStack?) {
    val look = factoryLook(c, f) ?: return
    val s = f.settings ?: return
    val d = c.filmDefaults ?: s
    val (nl, ns) = if (stack == null) withoutEffects(look, s, d, f.effects)
        else withEffects(look, s, d, f.effects, stack, c.filmLibrary.isMono(f.selected, c.filmLibrary.outputKind(f.output)))
    state.edit(f) {
        f.effects = stack?.label()
        if (nl == look) {
            f.change(ns)
        } else {
            f.filter = nl.filter
            f.aging = nl.aging
            f.adjustments = nl.adjustments
            f.apply(then = ns)
        }
    }
}

/**
 * Set character: aging and matte. Returns the controls including the character's matte, which apply after the new baking
 * (otherwise they would fall back to the film's values).
 */
private fun setCharacter(c: ViewfinderController, f: FilmState, ch: Character): Viewfinder.FilmSettings? {
    val lib = c.filmLibrary
    f.aging = ch.aging?.takeIf { a -> lib.agings.any { it.id == a } }
    return f.settings?.copy(matte = ch.matte)
}

/**
 * Dice in simple mode (docs/34 §4.1): only the card's values (film, tone, effects, character); Pro values and the
 * strength stay. With a loaded roll the film stays. An undo or edit made during baking wins over the dice.
 */
internal fun diceCard(c: ViewfinderController, f: FilmState, state: FactoryState, scope: CoroutineScope,
                      rnd: Random = Random.Default) {
    val lib = c.filmLibrary
    state.edit(f) {
        val old = f.settings
        val from = c.filmDefaults
        val gen = state.generation
        val film = if (c.roll != null) null else lib.carouselFilms.filter { it.id != f.selected }.randomOrNull(rnd)?.id
        val ch = Character.entries.random(rnd)
        setCharacter(c, f, ch)
        if (film != null) f.switchFilmKeeping(film) else f.apply()
        scope.launch {
            snapshotFlow { f.baking }.first { !it }
            if (state.generation != gen) return@launch  // undone or changed meanwhile
            val s = f.settings ?: return@launch
            val d = c.filmDefaults ?: s
            val kind = lib.outputKind(f.output)
            f.change(diceCardValues(old ?: s, from ?: d, d, kind, ch, rnd, lib.isMono(f.selected, kind)))
        }
    }
}

/** Remembered: show the viewfinder image fully in the factory (true) or fitted to the width (false, default; docs/15 §3). */
internal object FactoryModePref {
    private const val FILE = "nlg_ui"
    private const val IMAGE_FULL = "factory_image_full"
    fun imageFull(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(IMAGE_FULL, false)
    fun setImageFull(context: Context, full: Boolean) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(IMAGE_FULL, full).apply()
}
