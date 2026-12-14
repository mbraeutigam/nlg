package app.nlg.feature.viewfinder

import app.nlg.core.design.NlgShapes
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.nlg.core.design.NlgTheme
import app.nlg.core.lookui.catalogEffectKeys
import app.nlg.core.lookui.FilmPicker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.Saver
import org.json.JSONObject
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.nlg.core.design.CappedFontScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.heightIn
import app.nlg.core.design.OverwritePresetDialog
import app.nlg.core.design.SceneLight
import app.nlg.core.design.creativeLabel
import app.nlg.core.design.outputLabel
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.LookHistory
import app.nlg.core.presets.LookSpec
import app.nlg.core.presets.PresetNames
import app.nlg.core.presets.UserPreset
import app.nlg.core.lookui.DevelopControls
import app.nlg.core.lookui.EffectsControls
import app.nlg.core.lookui.FilmInfo
import app.nlg.core.lookui.LightControls
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.LookSection
import app.nlg.core.lookui.LookSectionTabs
import app.nlg.core.lookui.lookSectionChanged
import app.nlg.core.lookui.resetLookSection
import app.nlg.core.lookui.SettingsEdit
import app.nlg.core.lookui.TuneControls
import app.nlg.core.lookui.pushLabel
import app.nlg.core.lookui.effectName
import app.nlg.core.lookui.sameLookSettings
import app.nlg.core.lookui.shownEffects
import app.nlg.core.lookui.R as LookuiR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import app.nlg.core.design.R as DesignR

/** Height of the viewfinder image while the factory is open (docs/15 §3: ≈ 40 % of the height). */
internal val FACTORY_IMAGE = 300.dp
internal val FACTORY_TOP_BAR = 56.dp

/** Largest font scaling in the factory header so that Cancel, title, dice and Save fit in one line. */
private const val FACTORY_TOP_BAR_MAX_FONT_SCALE = 1.3f


/** How the factory was opened (docs/15 §2). */
enum class FactoryMode { TRY, NEW, EDIT }

/** Tabs of the factory: those of the darkroom without the photo tab. */
internal val FACTORY_SECTIONS = LookSection.entries - LookSection.PHOTO

/** State of an open factory: starting point (for "Vorher" (before), cancel, dots on the tabs), history, chosen section. */
class FactoryState(val mode: FactoryMode, val editing: UserPreset? = null) {
    /** State at open; set only once the baking of the starting point is done. */
    var base by mutableStateOf<FilmState.Snapshot?>(null)
    var section by mutableStateOf(LookSection.FILM)
    /** Viewfinder image in full (with margin left and right) instead of fitted to the width (cropped top and bottom). */
    var imageFull by mutableStateOf(false)
    /** Opened from the chip of the effects: the look card scrolls to them once. */
    var showEffects by mutableStateOf(false)
    var comparing by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
    var asking by mutableStateOf(false)  // "Änderungen verwerfen?" (discard changes?)
    val history = LookHistory<FilmState.Snapshot>()
    internal var beforeCompare: FilmState.Snapshot? = null

    /** Counts edits and undos; a step that finishes after baking (dice) gives up when it changed meanwhile. */
    var generation = 0
        private set

    /** Single change (tap): state before it into the history. */
    fun edit(f: FilmState, change: () -> Unit) {
        generation++
        history.push(f.snapshot())
        canUndo = true
        change()
    }

    /** Control drag: only the state before the first value counts. */
    fun drag(f: FilmState, change: () -> Unit) {
        generation++
        history.begin(f.snapshot())
        canUndo = true
        change()
    }

    fun dragEnd() = history.end()

    fun undo(f: FilmState) {
        generation++
        history.undo()?.let(f::restore)
        canUndo = history.canUndo
    }

    fun changed(f: FilmState): Boolean = base?.let { !same(it, f.snapshot()) } ?: false

    /** After restoring (e.g. different font size, dark mode): the edited look that still has to be baked into the viewfinder. */
    internal var pending: FilmState.Snapshot? = null

    /**
     * Open factory as text for the saved state of the activity: kind, edited preset, tab, open
     * dialogs, starting point and the look currently being edited. The history for "Rückgängig" (undo) is not saved.
     */
    internal fun encode(f: FilmState): String = encode(f.snapshot())

    /** [encode] with the [current] look of the viewfinder. */
    internal fun encode(current: FilmState.Snapshot): String = JSONObject().apply {
        put("mode", mode.name)
        put("editing", editing?.id ?: JSONObject.NULL)
        put("section", section.name)
        put("saving", saving)
        put("asking", asking)
        base?.takeIf { it.selected != null }?.let { put("base", LookMemory.encode(it)) }
        (beforeCompare ?: current).takeIf { it.selected != null }?.let { put("current", LookMemory.encode(it)) }
    }.toString()

    companion object {
        /** Counterpart to [encode]; null for a broken entry. A preset deleted in the meantime becomes "Neu" (new). */
        internal fun decode(text: String, c: ViewfinderController): FactoryState? =
            decode(text) { c.filmLibrary.userPresets.get(it) }

        /** [decode] with [preset] for looking up the edited preset by ID (null = deleted). */
        internal fun decode(text: String, preset: (String) -> UserPreset?): FactoryState? = runCatching {
            val o = JSONObject(text)
            val editing = if (o.isNull("editing")) null else preset(o.getString("editing"))
            val mode = FactoryMode.valueOf(o.getString("mode")).let { if (it == FactoryMode.EDIT && editing == null) FactoryMode.NEW else it }
            FactoryState(mode, editing).apply {
                section = runCatching { LookSection.valueOf(o.getString("section")) }.getOrNull()
                    ?.takeIf { it in FACTORY_SECTIONS } ?: LookSection.FILM
                saving = o.optBoolean("saving")
                asking = o.optBoolean("asking")
                base = o.optString("base").takeIf { it.isNotEmpty() }?.let(LookMemory::decode)
                pending = o.optString("current").takeIf { it.isNotEmpty() }?.let(LookMemory::decode)
            }
        }.getOrNull()

        /** Saver for rememberSaveable: the factory stays open with its changes on a configuration change. */
        internal fun saver(c: ViewfinderController, f: FilmState): Saver<MutableState<FactoryState?>, String> = Saver(
            save = { it.value?.encode(f) },
            restore = { mutableStateOf(decode(it, c)) },
        )
    }
}

/**
 * Preset to save from the factory. [old] is the edited preset (not when saving as new), [keep]
 * the one whose ID, slot and date stay (the edited one or the overwritten one of the same name). Unknowns
 * (names and modules of a newer version, Spec §5.4) and a higher format entry are taken over only by the edited
 * preset: it is the same look, edited further. An overwritten other preset ([keep] ≠ [old]) is replaced
 * entirely, its unknowns belong to the old look.
 */
internal fun savedPreset(old: UserPreset?, keep: UserPreset?, newId: String, name: String, look: LookSpec,
                         settings: Map<String, Float>, order: () -> Int, basedOn: String,
                         now: Long = System.currentTimeMillis(), effects: EffectLabel? = null): UserPreset = UserPreset(
    id = keep?.id ?: newId, name = name, look = look, settings = settings,
    createdAt = keep?.createdAt ?: now,
    order = keep?.order ?: order(),
    basedOn = basedOn,
    unknown = old?.unknown ?: LookFile.Unknown(),
    format = old?.format ?: UserPreset.FORMAT,
    effects = effects,
)

/** Same look (controls with a small tolerance so that rounding while baking does not count as a change). */
internal fun same(a: FilmState.Snapshot, b: FilmState.Snapshot): Boolean =
    a.copy(settings = null, userPreset = null) == b.copy(settings = null, userPreset = null) && sameSettings(a.settings, b.settings)

/** Same values with tolerance; the check now lives in the development space so that both use the same rule. */
private fun sameSettings(a: Viewfinder.FilmSettings?, b: Viewfinder.FilmSettings?): Boolean = sameLookSettings(a, b)

/** Look and values of a snapshot for the shared section logic; null without film, output or values. */
private fun FilmState.Snapshot.lookAndSettings(): Pair<Look, Viewfinder.FilmSettings>? {
    val id = selected ?: return null
    return Look(id, output ?: return null, light, filter, aging, cross, adjustments) to (settings ?: return null)
}

/** Does the section have values that differ from the starting point (dot on the tab)? Same rule as in the darkroom. */
internal fun sectionChanged(s: LookSection, cur: FilmState.Snapshot, base: FilmState.Snapshot,
                            effectKeys: Set<String> = catalogEffectKeys): Boolean {
    val (l, ls) = cur.lookAndSettings() ?: return false
    val (bl, bs) = base.lookAndSettings() ?: return false
    return lookSectionChanged(s, l, ls, bl, bs, effectKeys)
}

/** Control above the viewfinder image: hint during comparison, image full/fitted, "Vorher" (before) (press and hold, as in the darkroom) and undo. */
@Composable
internal fun BoxScope.FactoryImageControls(f: FilmState, state: FactoryState) {
    val context = LocalContext.current
    Text(stringResource(if (state.imageFull) R.string.factory_image_fill else R.string.factory_image_full),
        color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(NlgShapes.M)
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .clickable(role = Role.Button) {
                state.imageFull = !state.imageFull
                FactoryModePref.setImageFull(context, state.imageFull)
            }.testTag("factory_image_mode").padding(horizontal = 14.dp, vertical = 8.dp))
    if (state.comparing) {
        Text(stringResource(R.string.factory_compare_base), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f), NlgShapes.S).padding(horizontal = 12.dp, vertical = 6.dp))
    }
    Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val compare = stringResource(R.string.factory_compare)
        Text(compare, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.clip(NlgShapes.M).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                // Press and hold shows the starting point; for accessibility also a switch with a click action
                .semantics {
                    contentDescription = compare
                    role = Role.Switch
                    toggleableState = ToggleableState(state.comparing)
                    onClick { toggleCompare(f, state); true }
                }
                .pointerInput(f, state) {
                    detectTapGestures(onPress = {
                        if (state.comparing) return@detectTapGestures  // switched on via TalkBack
                        val base = state.base ?: return@detectTapGestures
                        state.beforeCompare = f.snapshot()
                        state.comparing = true
                        f.restore(base)
                        tryAwaitRelease()
                        state.beforeCompare?.let(f::restore)
                        state.beforeCompare = null
                        state.comparing = false
                    })
                }.padding(horizontal = 14.dp, vertical = 8.dp))
        if (state.canUndo) {
            Text(stringResource(R.string.factory_undo), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(NlgShapes.M).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                    .clickable(role = Role.Button) { state.undo(f) }.padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

/** "Vorher" (before) as a switch (TalkBack): show the starting point, or back to the edited look. */
private fun toggleCompare(f: FilmState, state: FactoryState) {
    if (state.comparing) {
        state.beforeCompare?.let(f::restore)
        state.beforeCompare = null
        state.comparing = false
    } else {
        val base = state.base ?: return
        state.beforeCompare = f.snapshot()
        state.comparing = true
        f.restore(base)
    }
}

/**
 * Presets Factory (docs/15): sheet above the viewfinder with five sections; every choice takes effect immediately in the viewfinder image above.
 * [onClose] closes the factory (the look stays as it then is).
 */
@Composable
internal fun BoxScope.PresetFactory(c: ViewfinderController, f: FilmState, state: FactoryState, pro: Boolean,
                                    onClose: () -> Unit, onPro: () -> Unit, onTopBarHeight: (Dp) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Factory does not remember strength per film: default stays 100 % (dice would otherwise leave values behind)
    DisposableEffect(f) {
        f.rememberStrength = false
        onDispose { f.rememberStrength = true }
    }
    LaunchedEffect(state) {
        state.imageFull = FactoryModePref.imageFull(context)
    }
    // Hold on to the starting point as soon as it is baked
    LaunchedEffect(state) {
        snapshotFlow { f.baking }.first { !it }
        if (state.base == null) state.base = f.snapshot()
    }
    NlgTheme {
        Column(Modifier.fillMaxSize()) {
            // Header: font limited, title single line with ellipsis; minimum height instead of a fixed height, the actual
            // height goes to the image area above (ViewfinderScreen) so that image and header do not overlap
            val density = LocalDensity.current
            CappedFontScale(FACTORY_TOP_BAR_MAX_FONT_SCALE) {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.statusBars)
                    .heightIn(min = FACTORY_TOP_BAR).onSizeChanged { onTopBarHeight(with(density) { it.height.toDp() }) }
                    .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (state.changed(f)) state.asking = true else { state.base?.let(f::restore); onClose() } },
                        modifier = Modifier.testTag("factory_cancel")) {
                        Text(stringResource(R.string.factory_cancel), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
                    }
                    Text(stringResource(when (state.mode) {
                        FactoryMode.TRY -> R.string.factory_title_try
                        FactoryMode.NEW -> R.string.factory_title_new
                        FactoryMode.EDIT -> R.string.factory_title_edit
                    }), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Roll everything (docs/15 §11): film, development, light, effects, fine tuning, blocks
                    val diceLabel = stringResource(R.string.factory_dice_all)
                    val diceColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (f.selected != null) 1f else 0.38f)
                    Box(Modifier.size(48.dp).clip(NlgShapes.Full)
                        .clickable(enabled = f.selected != null) {
                            if (pro) dice(c, f, state, null, scope) else diceCard(c, f, state, scope)  // Simple: only the card
                        }
                        .semantics { contentDescription = diceLabel }.testTag("factory_dice_all"), contentAlignment = Alignment.Center) {
                        androidx.compose.foundation.Canvas(Modifier.size(24.dp)) { drawDice(diceColor) }
                    }
                    Button(onClick = { state.saving = true }, enabled = f.selected != null,
                        modifier = Modifier.testTag("factory_save")) { Text(stringResource(R.string.factory_save), maxLines = 1, softWrap = false) }
                }
            }
            Spacer(Modifier.height(FACTORY_IMAGE))
            Column(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.navigationBars)) {
                if (f.baking) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                else Spacer(Modifier.height(2.dp))
                // Simple: the look card; Pro: right away all tabs (docs/34 §4)
                if (pro) SectionTabs(f, state)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!pro) {
                        FactoryLookCard(c, f, state, onPro = onPro)
                    } else when (state.section) {
                        LookSection.FILM -> FilmSection(c, f, state)
                        LookSection.DEVELOP -> DevelopSection(c, f, state)
                        LookSection.LIGHT -> LightSection(c, f, state)
                        LookSection.EFFECTS -> EffectsSection(c, f, state)
                        LookSection.TUNE -> TuneSection(c, f, state)
                        LookSection.MODULES -> ModulesSection(c, f, state)
                        LookSection.PHOTO -> Unit  // not in the factory
                    }
                    val base = state.base
                    if (pro) Row {
                        // Dice per tab (docs/15 §11); with a loaded roll the film stays fixed
                        if (f.selected != null && !(state.section == LookSection.FILM && c.roll != null))
                            TextButton(onClick = { dice(c, f, state, state.section, scope) }, modifier = Modifier.testTag("factory_dice_section")) {
                                Text(stringResource(R.string.factory_dice_section))
                            }
                        if (base != null && sectionChanged(state.section, f.snapshot(), base))
                            TextButton(onClick = { state.edit(f) { f.restore(resetSection(state.section, f.snapshot(), base, c.filmDefaults)) } }) {
                                Text(stringResource(LookuiR.string.factory_reset_section))
                            }
                    }
                }
            }
        }
        if (state.asking) AlertDialog(onDismissRequest = { state.asking = false },
            title = { Text(stringResource(R.string.factory_discard_title)) },
            confirmButton = { TextButton(onClick = { state.asking = false; state.base?.let(f::restore); onClose() }) {
                Text(stringResource(R.string.factory_discard)) } },
            dismissButton = { TextButton(onClick = { state.asking = false }) { Text(stringResource(R.string.factory_keep_editing)) } })
        if (state.saving) SavePresetDialog(c, f, state, onClose)
    }
}

/**
 * Dice (docs/15 §11): [section] null = everything. One step in the history (undo takes back the whole throw).
 * Everything: first bake film, output, light and effects, then push, fine tuning and blocks onto the values of the new film.
 */
internal fun dice(c: ViewfinderController, f: FilmState, state: FactoryState, section: LookSection?, scope: CoroutineScope,
                  rnd: Random = Random.Default) {
    val ch = FactoryDice.Choices.of(c.filmLibrary)
    fun kind() = c.filmLibrary.outputKind(f.output)
    state.edit(f) {
        val cur = f.snapshot()
        when (section) {
            LookSection.FILM -> FactoryDice.film(f.selected, ch, rnd)?.let(f::switchFilm)
            LookSection.DEVELOP -> f.restore(FactoryDice.develop(cur, ch, rnd))
            LookSection.LIGHT -> f.restore(FactoryDice.light(cur, ch, rnd))
            LookSection.EFFECTS -> f.restore(FactoryDice.effects(cur, ch, rnd))
            LookSection.TUNE -> f.settings?.let { s -> f.change(FactoryDice.tune(s, c.filmDefaults ?: s, kind(), rnd)) }
            LookSection.MODULES -> f.settings?.let { s -> f.change(FactoryDice.modules(s, c.filmDefaults ?: s, kind(), rnd)) }
            LookSection.PHOTO -> Unit
            null -> {
                val id = (if (c.roll != null) null else FactoryDice.film(f.selected, ch, rnd)) ?: f.selected ?: return@edit
                val fresh = cur.copy(selected = id, output = c.filmLibrary.film(id).defaultOutput, cross = false, userPreset = null, effects = null,
                    adjustments = Adjustments(modules = cur.adjustments.modules))
                val next = FactoryDice.allButSettings(fresh, ch, rnd)
                val push = next.settings?.push ?: 0f
                val gen = state.generation
                f.restore(next.copy(settings = null))  // default values of the new film after baking
                scope.launch {
                    snapshotFlow { f.baking }.first { !it }
                    if (state.generation != gen) return@launch  // undone or changed meanwhile
                    val s = f.settings ?: return@launch
                    val d = c.filmDefaults ?: s
                    f.change(FactoryDice.modules(FactoryDice.tune(s.copy(push = push), d, kind(), rnd), d, kind(), rnd))
                }
            }
        }
    }
}

/** Die with five pips, drawn like the other icons (no icon pack). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDice(c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    drawRoundRect(c, topLeft = androidx.compose.ui.geometry.Offset(w / 2 + s * 0.06f, w / 2 + s * 0.06f),
        size = androidx.compose.ui.geometry.Size(s * 0.88f - w, s * 0.88f - w),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(s * 0.2f), style = androidx.compose.ui.graphics.drawscope.Stroke(w))
    for ((x, y) in listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.5f to 0.5f, 0.3f to 0.7f, 0.7f to 0.7f))
        drawCircle(c, s * 0.075f, androidx.compose.ui.geometry.Offset(s * x, s * y))
}

/**
 * State after "Bereich zurücksetzen" (reset section): the section's values from the starting point, everything else stays.
 * [d]: values of the film.
 */
internal fun resetSection(s: LookSection, cur: FilmState.Snapshot, base: FilmState.Snapshot, d: Viewfinder.FilmSettings?,
                          effectKeys: Set<String> = catalogEffectKeys): FilmState.Snapshot {
    val (l, ls) = cur.lookAndSettings() ?: return cur
    val (bl, bs) = base.lookAndSettings() ?: return cur
    val (nl, ns) = resetLookSection(s, l, ls, bl, bs, d ?: bs, effectKeys)
    return cur.copy(selected = nl.film, output = nl.output, light = nl.light, filter = nl.filter, aging = nl.aging,
        cross = nl.cross, adjustments = nl.adjustments, settings = ns,
        effects = if (s == LookSection.EFFECTS || s == LookSection.MODULES) base.effects else cur.effects)
}

/** Tab of the factory; presentation and dot come from the development space, the deviation from the starting point from [sectionChanged]. */
@Composable
private fun SectionTabs(f: FilmState, state: FactoryState) {
    val cur = f.snapshot()
    LookSectionTabs(FACTORY_SECTIONS, state.section, changed = { s -> state.base?.let { sectionChanged(s, cur, it) } == true },
        tagPrefix = "factory_tab_") { state.section = it }
}

// --- Sections: the same blocks as in the development space -------------------------------------------------------

/** Control of the factory: tapping is a step in the history, a control drag too (only the state before counts). */
internal fun factoryEdit(f: FilmState, state: FactoryState) = SettingsEdit(
    tap = { t -> f.settings?.let { state.edit(f) { f.change(t(f.settings ?: it)) } } },
    drag = { t -> f.settings?.let { state.drag(f) { f.change(t(f.settings ?: it)) } } },
    dragEnd = { state.dragEnd() },
)

/** Look of the factory for the shared blocks; null without film. */
internal fun factoryLook(c: ViewfinderController, f: FilmState): Look? {
    val id = f.selected ?: return null
    return Look(id, f.output ?: c.filmLibrary.film(id).defaultOutput, f.light, f.filter, f.aging, f.cross, f.adjustments)
}

/** New look of the same film from the shared blocks: one step in the history, then rebake; the controls stay. */
private fun factoryOnLook(f: FilmState, state: FactoryState): (Look) -> Unit = { nl ->
    state.edit(f) {
        f.output = nl.output
        f.cross = nl.cross
        f.light = nl.light
        f.filter = nl.filter
        f.aging = nl.aging
        f.adjustments = nl.adjustments
        f.apply(keep = FilmState.Keep.ALL)
    }
}

@Composable
private fun FilmSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    // Same film picker as preset bar, darkroom and roll (docs/28 §3.2)
    FilmPicker(c.filmLibrary, f.selected, onSelect = { id -> state.edit(f) { f.switchFilm(id) } }, tagPrefix = "factory_film_")
    f.selected?.let { FilmInfo(c.filmLibrary, it) }
}

@Composable
private fun DevelopSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    val look = factoryLook(c, f) ?: return
    DevelopControls(c.filmLibrary, look, f.settings, "factory_", factoryOnLook(f, state), factoryEdit(f, state))
}

@Composable
private fun LightSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    val look = factoryLook(c, f) ?: return
    val measured by produceState<Double?>(null, c) {
        while (true) {
            value = c.sceneCct
            kotlinx.coroutines.delay(1_000)
        }
    }
    val info = measured?.takeIf { f.light == SceneLight.AUTO }?.let { stringResource(LookuiR.string.viewfinder_light_measured, it) }
    LightControls(c.filmLibrary, look, info, factoryOnLook(f, state))
}

@Composable
private fun EffectsSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    val look = factoryLook(c, f) ?: return
    EffectsControls(c.filmLibrary, look, factoryOnLook(f, state))
}

@Composable
private fun TuneSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    val s = f.settings ?: return
    val look = factoryLook(c, f) ?: return
    TuneControls(c.filmLibrary, look, s, c.filmDefaults ?: s, null, "factory_", factoryEdit(f, state)) { nl, ns ->
        state.edit(f) {
            if (nl.adjustments != f.adjustments) {
                f.adjustments = nl.adjustments
                f.apply(then = ns)
            } else {
                f.change(ns)
            }
        }
    }
}

// --- Saving -------------------------------------------------------------------------------------------------

@Composable
private fun SavePresetDialog(c: ViewfinderController, f: FilmState, state: FactoryState, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = c.filmLibrary.userPresets
    val existing = remember { store.all() }
    val id = f.selected ?: return
    val film = c.filmLibrary.film(id)
    val detail = mainChange(c, f)
    val editing = state.editing
    val suggestion = editing?.name ?: PresetNames.suggest(film.name, detail, existing.map { it.name })
    var name by remember { mutableStateOf(suggestion) }
    var front by remember { mutableStateOf(true) }
    // When editing (docs/15 §4): overwrite or as a new preset; a different name chooses "new"
    var asNew by remember { mutableStateOf(false) }
    // Own preset with the same name: overwrite after confirmation (factory presets stay, a copy is saved)
    var overwrite by remember { mutableStateOf<UserPreset?>(null) }
    // Double tap: locked while preview image and file are being written; new ID once per dialog
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val newId = remember { UserPreset.newId() }
    fun save(confirmed: Boolean = false) {
        if (busy) return
        val s = f.settings ?: return
        val old = editing.takeIf { !asNew }
        val finalName = name.trim().ifBlank { suggestion }
        val clash = PresetNames.clash(finalName, existing, except = old?.id)
        if (clash != null && !confirmed) {
            overwrite = clash
            return
        }
        val keep = clash ?: old  // overwritten preset keeps ID, slot and date
        val look = factoryLook(c, f) ?: return
        val p = savedPreset(
            old = old, keep = keep, newId = newId, name = finalName, look = look.toSpec(),
            settings = RecipeSettings.toNamed(s),
            order = { if (front) store.frontOrder() else store.backOrder() },
            // Origin: the edited or starting preset as long as the film stayed the same; otherwise the film itself
            basedOn = old?.basedOn ?: (editing?.id ?: state.base?.userPreset)?.takeIf { state.base?.selected == id } ?: id,
            effects = shownEffects(look, s, c.filmDefaults ?: s, f.effects),
        )
        busy = true
        failed = false
        scope.launch {
            val thumb = c.snapshotBitmap()
            val ok = withContext(Dispatchers.IO) {
                presetWritten {
                    store.save(p)
                    thumb?.let { b -> FileOutputStream(store.thumbnail(p.id)).use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
                }
            }
            if (!ok) {  // dialog stays open, saving again writes the same ID
                failed = true
                busy = false
                return@launch
            }
            f.userPreset = p.id
            f.presetsChanged()
            state.saving = false
            onClose()
        }
    }
    // While busy the save coroutine runs in this dialog's scope: closing it would leave the UI state stale
    AlertDialog(onDismissRequest = { if (!busy) state.saving = false },
        title = { Text(stringResource(R.string.factory_save_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (editing != null) {
                    SaveChoice(stringResource(R.string.factory_save_overwrite, editing.name), !asNew, "factory_save_overwrite") {
                        asNew = false
                        name = editing.name
                    }
                    SaveChoice(stringResource(R.string.factory_save_as_new), asNew, "factory_save_as_new") {
                        if (!asNew) {
                            asNew = true
                            if (name == editing.name) name = PresetNames.unique(editing.name, existing.map { it.name })
                        }
                    }
                }
                OutlinedTextField(value = name, onValueChange = {
                        name = it
                        if (editing != null && it.trim() != editing.name) asNew = true
                    }, singleLine = true,
                    label = { Text(stringResource(R.string.factory_name)) }, modifier = Modifier.testTag("factory_name"))
                if (editing == null || asNew) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = front, onCheckedChange = { front = it })
                    Text(stringResource(R.string.factory_front))
                }
                if (editing == null) TextButton(onClick = { state.saving = false; f.userPreset = null; onClose() }, enabled = !busy,
                    modifier = Modifier.testTag("factory_try_only")) {
                    Text(stringResource(R.string.factory_try_only))
                }
                if (failed) Text(stringResource(R.string.presets_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { save() }, enabled = !busy, modifier = Modifier.testTag("factory_save_confirm")) {
                Text(stringResource(if (asNew) R.string.factory_save_new else R.string.factory_save))
            }
        },
        dismissButton = {
            TextButton(onClick = { state.saving = false }, enabled = !busy) { Text(stringResource(R.string.factory_cancel)) }
        })
    overwrite?.let { o -> OverwritePresetDialog(o.name, onConfirm = { overwrite = null; save(confirmed = true) }, onDismiss = { overwrite = null }) }
}

/** Choice in the save dialog: circle with text, the whole row tappable. */
@Composable
private fun SaveChoice(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(text, Modifier.padding(start = 8.dp))
    }
}

/** Most noticeable change compared to the film for the name suggestion: the effect recipe, "Push 1", "Cross", "Gelb" … */
@Composable
private fun mainChange(c: ViewfinderController, f: FilmState): String? {
    val s = f.settings
    val film = f.selected?.let { c.filmLibrary.film(it) }
    val look = factoryLook(c, f)
    val recipe = if (s != null && look != null) shownEffects(look, s, c.filmDefaults ?: s, f.effects) else null
    return when {
        recipe != null -> effectName(recipe.id, recipe.name)
        s != null && abs(s.push) >= 0.5f -> pushLabel(s.push)
        f.cross -> stringResource(DesignR.string.process_cross)
        f.filter != null -> c.filmLibrary.filters.firstOrNull { it.id == f.filter }?.let { creativeLabel(it.id, it.name) }
        f.aging != null -> c.filmLibrary.agings.firstOrNull { it.id == f.aging }?.let { creativeLabel(it.id, it.name) }
        f.adjustments.modules.isNotEmpty() -> c.filmLibrary.modules.firstOrNull { it.id == f.adjustments.modules.first() }
            ?.let { creativeLabel(it.id, it.name) }
        f.light != SceneLight.AUTO -> stringResource(f.light.label)
        film != null && f.output != null && f.output != film.defaultOutput ->
            outputLabel(f.output!!, c.filmLibrary.outputs.firstOrNull { it.id == f.output }?.name)
        else -> null
    }
}
