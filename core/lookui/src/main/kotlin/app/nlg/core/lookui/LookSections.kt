package app.nlg.core.lookui

import app.nlg.core.design.NlgShapes
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.nlg.core.design.SceneLight
import app.nlg.core.design.creativeLabel
import app.nlg.core.design.outputLabel
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.OutputKind
import app.nlg.core.presets.UserPreset
import app.nlg.core.lookui.gen.ModuleOwnCards
import app.nlg.core.presets.gen.ModuleCatalog
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import app.nlg.core.design.R as DesignR
import app.nlg.core.media.R as MediaR

/** Tabs of look editing; [PHOTO] exists only in the development space. */
enum class LookSection(val label: Int) {
    FILM(R.string.factory_section_film),
    DEVELOP(R.string.factory_section_develop),
    LIGHT(R.string.factory_section_light),
    EFFECTS(R.string.factory_section_effects),
    TUNE(R.string.factory_section_tune),
    MODULES(R.string.factory_section_modules),
    PHOTO(R.string.look_section_photo),
}

/**
 * Change of the controls: [tap] is a single step (switch, chip, back), [drag] a running drag on the control,
 * [dragEnd] its end. What is passed each time is how the new values result from the current ones.
 */
class SettingsEdit(
    val tap: ((Viewfinder.FilmSettings) -> Viewfinder.FilmSettings) -> Unit,
    val drag: ((Viewfinder.FilmSettings) -> Viewfinder.FilmSettings) -> Unit = tap,
    val dragEnd: () -> Unit = {},
)

/** Tab bar with a dot on tabs whose values differ from the starting point. Test tags `<tagPrefix><tab>`. */
@Composable
fun LookSectionTabs(sections: List<LookSection>, selected: LookSection, changed: (LookSection) -> Boolean, tagPrefix: String,
                    onSelect: (LookSection) -> Unit) {
    val scroll = rememberScrollState()
    val bg = MaterialTheme.colorScheme.surface
    // Soft edge as long as there are further tabs at the side (hint to swipe)
    Box(Modifier.fillMaxWidth().drawWithContent {
        drawContent()
        val w = 32.dp.toPx()
        if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, bg), startX = size.width - w,
            endX = size.width), topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
        if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(bg, Color.Transparent), startX = 0f, endX = w),
            size = Size(w, size.height))
    }) {
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (s in sections) {
            val on = selected == s
            val dot = changed(s)
            Column(Modifier.clip(NlgShapes.S).clickable { onSelect(s) }
                .semantics { this.selected = on; role = Role.Tab }
                .padding(horizontal = 10.dp, vertical = 8.dp).testTag("$tagPrefix${s.name.lowercase()}"),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(s.label), color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.titleSmall, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                    if (dot) Box(Modifier.padding(start = 4.dp).size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(28.dp).height(2.dp).background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent))
            }
        }
    }
    }
}

// --- Film ------------------------------------------------------------------------------------------------------------

/** Known film kinds; everything else counts as "other" so that the display always has a label. */
private val FILM_TYPES = listOf("all", "color-negative", "reversal", "bw", "other")

/** Label of the film kind. */
@Composable
private fun typeLabel(type: String): String = stringResource(when (type) {
    "all" -> R.string.factory_type_all
    "color-negative" -> R.string.factory_type_negative
    "reversal" -> R.string.factory_type_reversal
    "bw" -> R.string.factory_type_bw
    else -> R.string.factory_type_other
})

/** Short info on the film: name, kind and tuning (daylight or artificial light). */
@Composable
fun FilmInfo(library: FilmLibrary, film: String) {
    val f = runCatching { library.film(film) }.getOrNull() ?: return
    val type = if (f.type in FILM_TYPES) f.type else "other"
    val balance = stringResource(if (f.balanceCctK < 4500) R.string.factory_balance_tungsten else R.string.factory_balance_daylight)
    Text(stringResource(R.string.factory_film_info, f.name, typeLabel(type), balance, f.balanceCctK),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

// --- Development ---------------------------------------------------------------------------------------------------

/** Process (normal or cross), output as cards and push/pull. [tags]: prefix of the test tags (`<tags>push`). */
@Composable
fun DevelopControls(library: FilmLibrary, look: Look, s: Viewfinder.FilmSettings?, tags: String, onLook: (Look) -> Unit,
                    edit: SettingsEdit) {
    val film = runCatching { library.film(look.film) }.getOrNull() ?: return
    if (film.crossOutputs.isNotEmpty()) {
        SectionHeading(stringResource(R.string.factory_process), R.string.factory_info_cross)
        ChipLine {
            FilterChip(selected = !look.cross, onClick = { if (look.cross) onLook(look.copy(cross = false, output = film.defaultOutput)) },
                label = { Text(stringResource(DesignR.string.process_normal)) })
            FilterChip(selected = look.cross, onClick = { if (!look.cross) onLook(look.copy(cross = true, output = film.crossOutputs.first())) },
                label = { Text(stringResource(DesignR.string.process_cross)) })
        }
    }
    SectionHeading(stringResource(R.string.factory_output), null)
    for (o in if (look.cross) film.crossOutputs else film.outputs) {
        val info = library.outputs.firstOrNull { it.id == o }
        val on = look.output == o
        Row(Modifier.fillMaxWidth().clip(NlgShapes.M).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(2.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, NlgShapes.M)
            .clickable { if (!on) onLook(look.copy(output = o)) }
            .semantics { this.selected = on; role = Role.RadioButton }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(outputLabel(o, info?.name), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f))
            Text(kindLabel(info?.outputKind), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
    }
    s ?: return
    // Push/pull as a step control in half steps (fits entirely on the screen, unlike six chips)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionHeading(stringResource(R.string.factory_push), R.string.factory_info_push) }
        Text(pushLabel(s.push), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
    }
    // Neutral position "Normal" (0) lies within the track
    NeutralSlider(value = s.push.coerceIn(-2f, 3f), valueRange = -2f..3f, neutral = 0f, steps = 9,
        onValueChange = { v -> edit.drag { it.copy(push = (v * 2f).roundToInt() / 2f) } },
        onValueChangeFinished = edit.dragEnd, modifier = Modifier.testTag("${tags}push"))
}

/** "Normal", "Push 1", "Push 1,5", "Pull 2" … (decimal separator according to the app language). */
@Composable
fun pushLabel(push: Float): String {
    val v = (push * 2f).roundToInt() / 2f
    if (v == 0f) return stringResource(R.string.factory_push_normal)
    val n = abs(v)
    val number = if (n % 1f == 0f) String.format(Locale.getDefault(), "%d", n.toInt()) else String.format(Locale.getDefault(), "%.1f", n)
    return stringResource(if (v > 0) R.string.factory_push_n else R.string.factory_pull_n, number)
}

/** Label of the output kind (scan, print, paper, neutral, otherwise projection). */
@Composable
private fun kindLabel(kind: OutputKind?): String = stringResource(kindLabelRes(kind))

/** Text resource for the output kind; projection as well as unknown or missing kind show "Projektion" (projection). */
internal fun kindLabelRes(kind: OutputKind?): Int = when (kind) {
    OutputKind.SCAN -> R.string.factory_kind_scan
    OutputKind.PRINT -> R.string.factory_kind_print
    OutputKind.PAPER -> R.string.factory_kind_paper
    OutputKind.NEUTRAL -> R.string.factory_kind_neutral
    OutputKind.PROJECTION, OutputKind.UNKNOWN, null -> R.string.factory_kind_projection
}

// --- Light ---------------------------------------------------------------------------------------------------------

/** Scene light and front filters. [lightInfo]: row below the scene light (measured light), null = none. */
@Composable
fun LightControls(library: FilmLibrary, look: Look, lightInfo: String?, onLook: (Look) -> Unit) {
    SectionHeading(stringResource(R.string.factory_scene_light), null)
    ChipLine {
        for (l in SceneLight.entries) {
            FilterChip(selected = look.light == l, onClick = { if (look.light != l) onLook(look.copy(light = l)) },
                label = { Text(stringResource(l.label)) })
        }
    }
    lightInfo?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
    SectionHeading(stringResource(R.string.factory_filter), null)
    ChipLine {
        FilterChip(selected = look.filter == null, onClick = { if (look.filter != null) onLook(look.copy(filter = null)) },
            label = { Text(stringResource(DesignR.string.filter_none)) })
        for (x in library.filters) {
            FilterChip(selected = look.filter == x.id, onClick = { if (look.filter != x.id) onLook(look.copy(filter = x.id)) },
                label = { Text(creativeLabel(x.id, x.name)) })
        }
    }
}

// --- Effects -------------------------------------------------------------------------------------------------------

/** Kinds of the creative blocks with heading and label of "ohne" (without) (docs/13 §7). */
private val EFFECT_KINDS = listOf(
    Triple("optics", R.string.factory_group_optics, R.string.module_optics_none),
    Triple("graduated", R.string.factory_group_graduated, R.string.module_graduated_none),
    Triple("leak", R.string.factory_group_leak, R.string.module_leak_none),
    Triple("multi", R.string.factory_group_multi, R.string.module_multi_none),
    Triple("darkroom", R.string.factory_group_darkroom, R.string.module_darkroom_none),
)

/** Aging and the creative blocks, one expandable group per kind with the current choice. */
@Composable
fun EffectsControls(library: FilmLibrary, look: Look, onLook: (Look) -> Unit) {
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val agingName = look.aging?.let { a -> library.agings.firstOrNull { it.id == a }?.let { creativeLabel(it.id, it.name) } }
    EffectGroup(stringResource(R.string.factory_aging), agingName ?: stringResource(DesignR.string.aging_none),
        open["aging"] == true, { open["aging"] = it }) {
        ChipLine {
            FilterChip(selected = look.aging == null, onClick = { if (look.aging != null) onLook(look.copy(aging = null)) },
                label = { Text(stringResource(DesignR.string.aging_none)) })
            for (a in library.agings) {
                FilterChip(selected = look.aging == a.id, onClick = { if (look.aging != a.id) onLook(look.copy(aging = a.id)) },
                    label = { Text(creativeLabel(a.id, a.name)) })
            }
        }
    }
    val paper = library.outputKind(look.output).isPaper
    for ((kind, title, none) in EFFECT_KINDS) {
        val choices = library.modules.filter { it.kind == kind && (paper || !it.paperOnly) }
        if (choices.isEmpty()) continue
        val current = look.adjustments.modules.firstOrNull { id -> library.module(id)?.kind == kind }
        val currentName = current?.let { id -> choices.firstOrNull { it.id == id }?.let { creativeLabel(it.id, it.name) } }
        fun pick(id: String?) {
            if (current != id) onLook(look.copy(adjustments = look.adjustments.withModule(id) { library.module(it)?.kind == kind }))
        }
        EffectGroup(stringResource(title), currentName ?: stringResource(none), open[kind] == true, { open[kind] = it }) {
            ChipLine {
                FilterChip(selected = current == null, onClick = { pick(null) }, label = { Text(stringResource(none)) })
                for (m in choices) {
                    FilterChip(selected = current == m.id, onClick = { pick(m.id) }, label = { Text(creativeLabel(m.id, m.name)) })
                }
            }
        }
    }
    SelectableModuleGroups(ModuleCatalog.MODULES.filter { it.ui == "standard" && it.selectable }, look, onLook)
    // Own cards of the selectable modules with a ui/ folder (Plan 5b, task 7); none today
    ModuleOwnCards.Effect(look, onLook)
}

/** Expandable group: title with the current choice in the header, the selection only in the expanded state. */
@Composable
internal fun EffectGroup(title: String, value: String, open: Boolean, onOpen: (Boolean) -> Unit, modifier: Modifier = Modifier,
                         content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().clip(NlgShapes.M).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().clickable { onOpen(!open) }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            Text(if (open) " ▴" else " ▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Box(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) { content() }
    }
}

// --- Fine tuning ---------------------------------------------------------------------------------------------------

/**
 * Strength, brightness, shadows, contrast and grain; below, expandable, all controls of the parameter schema (with
 * expert switch). [d]: values of the film; [userPreset] for the origin of the schema values (null = no display).
 * [onSchema]: change from the schema controls (look and values together). [tags]: prefix of the test tags (`<tags>more`).
 */
@Composable
fun TuneControls(library: FilmLibrary, look: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, userPreset: UserPreset?,
                 tags: String, edit: SettingsEdit, onSchema: (Look, Viewfinder.FilmSettings) -> Unit) {
    // Strength of the preset (docs/27 §3.3) in percent, default 100 %
    // Strength, brightness, highlights, shadows and contrast have their neutral position (value of the film) within the track
    LookSlider(stringResource(R.string.factory_strength), s.strength * 100f, 100f, 0f..200f, "%.0f %%", edit, centered = true) { v -> { it.copy(strength = v / 100f) } }
    LookSlider(stringResource(R.string.look_brightness), s.ev, d.ev, -3f..3f, "%+.1f EV", edit, centered = true) { v -> { it.copy(ev = v) } }
    LookSlider(stringResource(R.string.look_highlights), s.highlights, d.highlights, -3f..3f, "%+.2f", edit, centered = true) { v -> { it.copy(highlights = v) } }
    LookSlider(stringResource(MediaR.string.look_shadows), s.shadows, d.shadows, -3f..3f, "%+.2f", edit, centered = true) { v -> { it.copy(shadows = v) } }
    LookSlider(stringResource(MediaR.string.look_contrast), s.contrast, d.contrast, 0.5f..2f, "%.2f", edit, centered = true) { v -> { it.copy(contrast = v) } }
    LookSlider(stringResource(MediaR.string.look_grain), s.grain, d.grain, 0f..2f, "%.1f×", edit) { v -> { it.copy(grain = v) } }
    var more by remember { mutableStateOf(false) }
    var expert by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { more = !more }, modifier = Modifier.weight(1f).testTag("${tags}more")) {
            Text(stringResource(R.string.factory_more_controls) + if (more) " ▴" else " ▾")
        }
        if (more) {
            Text(stringResource(R.string.factory_expert), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(8.dp))
            Switch(checked = expert, onCheckedChange = { expert = it }, modifier = Modifier.testTag("${tags}expert"))
        }
    }
    if (more) {
        SectionHeading(stringResource(R.string.factory_more_controls), R.string.factory_info_groups)
        SchemaControls(library, look, s, d, userPreset, expert, onSchema, edit)
    }
}

/**
 * Control with a value, mark at the value of the film and "Zurück" (back) if it differs. [set] turns a control value into the
 * change of the values. [centered]: the value of the film is the neutral position (e.g. brightness), the track fills
 * from there to the thumb ([NeutralSlider]).
 */
@Composable
internal fun LookSlider(label: String, value: Float, film: Float, range: ClosedFloatingPointRange<Float>, format: String, edit: SettingsEdit,
                        display: Float = 1f, centered: Boolean = false, set: (Float) -> (Viewfinder.FilmSettings) -> Viewfinder.FilmSettings) =
    ValueSlider(label, value, film, range, format, display, centered, onValue = { v -> edit.drag(set(v)) },
        onDone = edit.dragEnd, onReset = { edit.tap(set(film)) })

/**
 * Control like [LookSlider], but without [SettingsEdit]: [onValue] during the drag, [onDone] at its end, [onReset]
 * on "Zurück" (back) (to [film]). [modifier] goes to the slider (e.g. a test tag). [steps]: tick marks between the ends;
 * [text]: value text instead of [format] (e.g. the name of a process kind).
 */
@Composable
internal fun ValueSlider(label: String, value: Float, film: Float, range: ClosedFloatingPointRange<Float>, format: String,
                         display: Float = 1f, centered: Boolean = false, onValue: (Float) -> Unit, onDone: () -> Unit,
                         onReset: () -> Unit, modifier: Modifier = Modifier, steps: Int = 0, text: String? = null) {
    val shown = text ?: String.format(Locale.getDefault(), format, value * display)
    Column {
        // Large font: the label gets a line of its own, beside value and "Zurück" (back) long words would break
        val large = LocalDensity.current.fontScale > 1.5f
        @Composable
        fun Label(modifier: Modifier) =
            Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge, modifier = modifier)
        if (large) Label(Modifier.clearAndSetSemantics {})
        Row(verticalAlignment = Alignment.CenterVertically) {
            // TalkBack reads label and value on the control (one stop), not once more here
            Row(Modifier.weight(1f).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
                if (large) Spacer(Modifier.weight(1f)) else Label(Modifier.weight(1f))
                Text(shown, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            }
            if (abs(value - film) > 1e-3f) TextButton(onClick = onReset) {
                Text(stringResource(R.string.factory_reset_value))
            }
        }
        Box {
            // Mark at the value of the film; with a neutral position the track draws it itself
            if (!centered) {
                val frac = ((film - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).align(Alignment.Center)) {
                    Spacer(Modifier.fillMaxWidth(frac).height(1.dp))
                    Box(Modifier.width(2.dp).height(18.dp).background(MaterialTheme.colorScheme.outlineVariant))
                }
            }
            NeutralSlider(value = value.coerceIn(range), valueRange = range, neutral = film.takeIf { centered },
                onValueChange = onValue, onValueChangeFinished = onDone, steps = steps,
                modifier = modifier.sliderSemantics(label, shown))
        }
    }
}

// --- Small parts ---------------------------------------------------------------------------------------------------

/** Control for TalkBack: [label] as the name, [value] (displayed value including unit) as the state instead of just "Schieberegler" (slider). */
internal fun Modifier.sliderSemantics(label: String, value: String): Modifier = semantics {
    contentDescription = label
    stateDescription = value
}

/** Chips in a row, scrollable sideways (also fits many entries on narrow screens). */
@Composable
fun ChipLine(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** Heading of a section, with "ⓘ" for a short explanation. */
@Composable
fun SectionHeading(text: String, info: Int?) {
    var show by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        if (info != null) {
            // Touch target at least 48 dp; TalkBack says what the explanation belongs to
            val more = stringResource(R.string.factory_info_about, text)
            Box(Modifier.padding(start = 2.dp).minimumInteractiveComponentSize().clip(CircleShape)
                .clickable(role = Role.Button) { show = true }.semantics { contentDescription = more },
                contentAlignment = Alignment.Center) {
                Text("ⓘ", color = MaterialTheme.colorScheme.primary, modifier = Modifier.clearAndSetSemantics {})
            }
        }
    }
    if (show && info != null) AlertDialog(onDismissRequest = { show = false }, text = { Text(stringResource(info)) },
        title = { Text(text) }, confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.factory_info_ok)) } })
}
