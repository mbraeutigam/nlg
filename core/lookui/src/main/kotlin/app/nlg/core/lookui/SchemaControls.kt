package app.nlg.core.lookui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.nlg.core.design.groupLabel
import app.nlg.core.design.paramLabel
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.LookValues
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.PluginSchema
import app.nlg.core.presets.UserPreset

/**
 * Controls from the parameter schema (01 §2) according to the plugin schema (docs/12 M5), grouped, with origin and
 * "group from another film": per group the values that film or output have; basic values always, expert values
 * by switch. Live values change only the controls, baked values rebake, lab values are only visible.
 *
 * Development space and Presets Factory (docs/15 §3.1) both show the controls in the Fine tuning tab under
 * "Mehr Regler" (more controls); the expert switch is there too. [d]: values of the film without changes. [edit]: if
 * set, live values go through its drag/dragEnd (one history step per drag) instead of [onChange]. Baked values are
 * applied only at the end of the drag (every change rebakes).
 */
@Composable
internal fun SchemaControls(library: FilmLibrary, l: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                            userPreset: UserPreset?, expert: Boolean, onChange: (Look, Viewfinder.FilmSettings) -> Unit,
                            edit: SettingsEdit? = null) {
    val onSettings: (Viewfinder.FilmSettings) -> Unit = { onChange(l, it) }
    val onLook: (Look) -> Unit = { onChange(it, s) }
    val schema = library.schema
    val filmValues = LookValues.effectiveFilmValues(library.filmValues(l.film), l.adjustments, schema, library::filmValues)
    val values = filmValues + library.outputValues(l.output)
    val userSettings = userPreset?.let { LookValues.settingsOf(it) }
    val ownMono = library.filmValues(l.film)["grain.monochrome"] == true
    for (group in schema.groups) {
        val params = schema.params(group).filter { it.key in values && (expert || it.basic) }
        val mixable = group in schema.mixable
        if (params.isEmpty() && !(mixable && expert)) continue
        val groupPlugins = schema.plugins.values.filter { it.group == group }.map { it.short }.toSet()
        val changed = l.adjustments.groups.containsKey(group) ||
            l.adjustments.values.keys.any { it.substringBefore('.') in groupPlugins } ||
            params.any { p -> (p.device as? PluginSchema.Device.Live)?.let { lv ->
                !LookValues.equal(LookValues.live(s, lv, 1f), LookValues.live(d, lv, 1f)) } == true }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(groupLabel(group), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (mixable) GroupSource(library, l, group) { donor ->
                onLook(l.copy(adjustments = l.adjustments.withGroup(group, donor, schema)))
            }
            if (changed) TextButton(onClick = {
                var ns = s
                for (p in params) (p.device as? PluginSchema.Device.Live)?.let { lv ->
                    ns = LookValues.withLive(ns, lv, LookValues.live(d, lv, 1f), 1f)
                }
                val adj = l.adjustments.copy(groups = l.adjustments.groups - group,
                    values = l.adjustments.values.filterKeys { it.substringBefore('.') !in groupPlugins })
                onChange(l.copy(adjustments = adj), ns)
            }) { Text(stringResource(R.string.darkroom_reset_group)) }
        }
        l.adjustments.groups[group]?.let { donor ->
            val donorName = library.films.firstOrNull { it.id == donor }?.name ?: donor
            Text(stringResource(R.string.darkroom_group_from, donorName), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
            if (group == "grain") {  // compatibility (02 §7): layer count of grain and film
                val donorMono = library.filmValues(donor)["grain.monochrome"] == true
                if (donorMono != ownMono) Text(
                    stringResource(if (donorMono) R.string.darkroom_hint_bw_grain else R.string.darkroom_hint_color_grain),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }
        for (p in params) ParamRow(p, values[p.key], s, d, l, userSettings, userPreset, onSettings, onLook, edit)
    }
}

/** Choice of which film a group comes from (01 §2: "Korn von S/W neutral 400" (grain from b&w neutral 400)). */
@Composable
private fun GroupSource(library: FilmLibrary, l: Look, group: String, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val donor = l.adjustments.groups[group]
    val candidates = library.films.filter { f ->
        f.id != l.film && library.filmValues(f.id).keys.any { library.schema.groupOf(it.substringBefore('.')) == group }
    }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("group_from_$group")) {
            Text(stringResource(R.string.darkroom_take_from))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.darkroom_group_own)) }, enabled = donor != null,
                onClick = { open = false; onPick(null) })
            for (f in candidates) DropdownMenuItem(text = { Text(f.name) }, onClick = { open = false; onPick(f.id) },
                modifier = Modifier.testTag("group_from_${group}_${f.id}"))
        }
    }
}

@Composable
private fun ParamRow(p: PluginSchema.Param, preset: Any?, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, l: Look,
                     userSettings: Viewfinder.FilmSettings?, userPreset: UserPreset?,
                     onSettings: (Viewfinder.FilmSettings) -> Unit, onLook: (Look) -> Unit, edit: SettingsEdit?) {
    val label = paramLabel(p.key)
    val range = p.range ?: (0f..1f)
    when (val dev = p.device) {
        is PluginSchema.Device.Live -> {
            if (p.kind != "number") return
            val base = (preset as? Number)?.toFloat() ?: 1f
            val value = LookValues.live(s, dev, base)
            val presetValue = LookValues.live(d, dev, base)
            val origin = LookValues.origin(value, presetValue, userSettings?.let { LookValues.live(it, dev, base) })
            if (edit == null) Value(label, value, presetValue, range, format(range, p.unit), origin) {
                onSettings(LookValues.withLive(s, dev, it, base))
            } else Value(label, value, presetValue, range, format(range, p.unit), origin,
                onDone = edit.dragEnd, onReset = { v -> edit.tap { cur -> LookValues.withLive(cur, dev, v, base) } }) { v ->
                edit.drag { cur -> LookValues.withLive(cur, dev, v, base) }
            }
        }
        PluginSchema.Device.Bake -> {
            val own = l.adjustments.values[p.key]
            val origin = if (own == null) LookValues.Origin.PRESET
                else LookValues.origin(own, preset, userPreset?.adjustments?.values?.get(p.key))
            if (p.kind == "bool") {
                val on = (own ?: preset) as? Boolean ?: false
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodySmall)
                        OriginLabel(origin)
                    }
                    Switch(checked = on, onCheckedChange = { v ->
                        onLook(l.copy(adjustments = l.adjustments.withValue(p.key, v.takeIf { it != preset })))
                    })
                }
            } else {
                val presetValue = (preset as? Number)?.toFloat() ?: return
                val value = (own as? Number)?.toFloat() ?: presetValue
                // Every change rebakes and is a step in the history: apply only at the end of the drag
                var dragging by remember(p.key) { mutableStateOf<Float?>(null) }
                val commit: (Float) -> Unit = { v ->
                    val keep = !LookValues.equal(v, presetValue)
                    onLook(l.copy(adjustments = l.adjustments.withValue(p.key, if (keep) v.toDouble() else null)))
                }
                Value(label, dragging ?: value, presetValue, range, format(range, p.unit), origin,
                    onDone = { dragging?.let(commit); dragging = null }, onReset = commit) { v -> dragging = v }
            }
        }
        PluginSchema.Device.Lab -> {
            val text = when (preset) {
                is Number -> String.format(format(range, p.unit), preset.toFloat())
                is String -> if (preset.startsWith("asset:")) stringResource(R.string.darkroom_data_file, preset.substringAfterLast('/'))
                    else preset
                is Boolean -> stringResource(if (preset) R.string.darkroom_on else R.string.darkroom_off)
                else -> "–"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.darkroom_value, label, text), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.darkroom_lab_only), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

/** Display format by range and unit. */
private fun format(range: ClosedFloatingPointRange<Float>, unit: String): String {
    val span = range.endInclusive - range.start
    val digits = when {
        span >= 100f -> "%.0f"
        span >= 10f -> "%.1f"
        else -> "%.2f"
    }
    return if (unit.isEmpty()) digits else "$digits ${unit.replace("%", "%%")}"
}

/**
 * Control with origin: preset, own preset or changed, then with reset. [onChange] on every drag event, [onDone] at
 * the end of the drag, [onReset] for "Zurück" (back; null = [onChange]).
 */
@Composable
private fun Value(label: String, value: Float, preset: Float, range: ClosedFloatingPointRange<Float>, format: String,
                  origin: LookValues.Origin, onDone: () -> Unit = {}, onReset: ((Float) -> Unit)? = null,
                  onChange: (Float) -> Unit) {
    val shown = String.format(format, value)
    val originText = originText(origin)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // TalkBack reads label, value and origin on the control (one stop)
        Column(Modifier.fillMaxWidth(0.38f).clearAndSetSemantics {}) {
            Text(label + "  " + shown, style = MaterialTheme.typography.bodySmall)
            OriginLabel(origin)
        }
        // Ranges around 0 (e.g. −1 … +1): track from 0 to the thumb
        NeutralSlider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range,
            neutral = 0f.takeIf { range.start < 0f && range.endInclusive > 0f }, modifier = Modifier.weight(1f).sliderSemantics(label, stringResource(R.string.darkroom_slider_state, shown, originText)),
            onValueChangeFinished = onDone)
        if (origin != LookValues.Origin.PRESET) TextButton(onClick = { (onReset ?: onChange)(preset) }) { Text(stringResource(R.string.darkroom_reset)) }
    }
}

@Composable
private fun originText(origin: LookValues.Origin): String = stringResource(when (origin) {
    LookValues.Origin.PRESET -> R.string.darkroom_origin_preset
    LookValues.Origin.USER_PRESET -> R.string.darkroom_origin_user
    LookValues.Origin.CHANGED -> R.string.darkroom_origin_changed
})

@Composable
private fun OriginLabel(origin: LookValues.Origin) {
    Text(
        originText(origin),
        style = MaterialTheme.typography.labelSmall,
        color = if (origin == LookValues.Origin.PRESET) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
    )
}
