package app.nlg.core.lookui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.nlg.core.engine.Viewfinder

/**
 * Sheet "Effekt hinzufügen" (add effect; docs/51 §4.2): all effects with a search and groups. A tap switches an effect on or
 * off ([onToggle]) and the sheet stays open; without dimming, so the image above shows the result. Test tags `effect_sheet`,
 * `effect_search`, `effect_group_<group>` and `add_<id>`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EffectSheet(look: Look, s: Viewfinder.FilmSettings, scope: EffectScope, onToggle: (SpecialEffect) -> Unit,
                         onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf<EffectGroup?>(null) }
    // Names and short texts in the app's language for the search
    val all = SpecialEffects.ALL.map { Triple(it, effectTitle(it), stringResource(it.hint)) }
    val found = all.filter { (e, title, hint) -> (group == null || e.group == group) && matchesSearch(query, listOf(title, hint)) }
    // Fixed height: the sheet must not jump while the search shortens the list
    val height = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.6f).toDp() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent) {
        Column(Modifier.height(height).testTag("effect_sheet")) {
            Text(stringResource(R.string.effect_add), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp).semantics { heading() })
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(stringResource(R.string.effect_search)) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("effect_search"))
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                ChipLine {
                    for (g in listOf<EffectGroup?>(null) + EffectGroup.entries) FilterChip(selected = group == g, onClick = { group = g },
                        label = { Text(stringResource(g?.label ?: R.string.effect_group_all)) },
                        modifier = Modifier.testTag("effect_group_${g?.name?.lowercase() ?: "all"}"))
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("effect_list")) {
                if (found.isEmpty()) item {
                    Text(stringResource(R.string.effect_none_found), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp).testTag("effect_none_found"))
                }
                for ((g, part) in found.groupBy { it.first.group }) {
                    if (group == null) item(g) { GroupTitle(stringResource(g.label)) }
                    items(part, key = { it.first.id }) { (e, title, hint) -> AddRow(e, title, hint, e.isOn(look, s), scope) { onToggle(e) } }
                }
            }
        }
    }
}

/** One effect of the sheet: name, short text or the reason why it is locked, and plus, tick or dash. */
@Composable
private fun AddRow(e: SpecialEffect, title: String, hint: String, on: Boolean, scope: EffectScope, onToggle: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val reason = e.locked(scope)?.takeIf { !on }
    val below = when {
        reason != null -> stringResource(reason)
        e.group == EffectGroup.SERIES && scope.series -> "$hint · ${stringResource(R.string.look_special_burst)}"
        else -> hint
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(value = on, enabled = reason == null, role = Role.Checkbox) { onToggle() }.testTag("add_${e.id}")
        .padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (reason != null) cs.onSurface.copy(alpha = 0.38f) else cs.onSurface)
            Text(below, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        val color = if (on) cs.primary else cs.onSurfaceVariant
        Canvas(Modifier.padding(start = 12.dp).size(18.dp)) {
            if (on) drawTick(color) else if (reason != null) drawDash(color) else drawPlus(color)
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp).semantics { heading() })
}
