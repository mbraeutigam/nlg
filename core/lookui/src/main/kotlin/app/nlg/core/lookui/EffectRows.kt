package app.nlg.core.lookui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.nlg.core.design.NlgShapes
import app.nlg.core.design.creativeLabel
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.moduleId

/**
 * Section "Effekte" (effects) of the look card (docs/51 §4.1): the recipes, one row per effect that is on, the button
 * for the sheet with all effects and, while effects are on, "Als Rezept speichern" (save as recipe).
 */
@Composable
internal fun EffectsSection(library: FilmLibrary, pick: EffectPick, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                            scope: EffectScope, onSettings: (Viewfinder.FilmSettings) -> Unit) {
    // Effects that the user set to 0: their rows stay until × or until the card closes
    var kept by remember { mutableStateOf(emptySet<String>()) }
    var sheet by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // Overwriting a recipe changes neither the look nor its label, so [saves] makes the tiles read the recipes again
    var saves by remember { mutableIntStateOf(0) }
    val stacks = remember(saves, pick.label) { library.effectStacks }
    val rows = SpecialEffects.rows(pick.look, s, kept, scope)
    fun switch(e: SpecialEffect, on: Boolean) {
        kept -= e.id
        val now = e.isOn(pick.look, s)
        if (now == on) return
        val (l, n) = e.toggle(pick.look, s, scope)
        pick.onChange(l, n)
    }
    val active = rows.any { it.isOn(pick.look, s) } || shownEffects(pick.look, s, d, pick.label) != null
    val view = remember { BringIntoViewRequester() }
    pick.onShown?.let { shown ->
        LaunchedEffect(Unit) {
            withFrameNanos { }  // wait for the layout
            view.bringIntoView(Rect(0f, 0f, 1f, 1e5f))  // taller than any screen: the title goes to the top
            shown()
        }
    }
    Section(stringResource(R.string.look_section_effects), "effects", { drawSparkIcon(it) }, Modifier.bringIntoViewRequester(view),
        changed = active) {
        EffectTiles(library, stacks, pick, s, d, scope.mono) { kept = emptySet() }
        for (e in rows) key(e.id) {
            EffectRow(library, e, pick, s, scope, onSettings = { n ->
                kept += e.id
                onSettings(n)
            }, onOff = { switch(e, false) })
        }
        OutlinedButton(onClick = { sheet = true }, shape = NlgShapes.Full,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).testTag("effect_add")) {
            Text(stringResource(R.string.effect_add))
        }
        if (active && pick.onSaved != null) TextButton(onClick = { saving = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("effect_save")) {
            Text(stringResource(R.string.effect_save))
        }
    }
    if (saving && pick.onSaved != null) SaveEffectsDialog(library, pick, s, d, scope.mono, onSaved = {
        saving = false
        saves++
        pick.onSaved.invoke(it)
    }) { saving = false }
    if (sheet) EffectSheet(pick.look, s, scope, onToggle = { switch(it, !it.isOn(pick.look, s)) }) { sheet = false }
}

/**
 * Row of an effect that is on: strength slider or variants, ×, and behind "Mehr" (more) the extra controls. Test tags
 * `effect_row_<id>`, `special_<id>_amount` (strength), `special_<id>_<variant>`, `special_<id>_more`, `special_<id>_off` and
 * `special_<module>_<control>` (extra controls).
 */
@Composable
private fun EffectRow(library: FilmLibrary, e: SpecialEffect, pick: EffectPick, s: Viewfinder.FilmSettings, scope: EffectScope,
                      onSettings: (Viewfinder.FilmSettings) -> Unit, onOff: () -> Unit) {
    var more by remember { mutableStateOf(false) }
    val title = effectTitle(e)
    Column(Modifier.fillMaxWidth().testTag("effect_row_${e.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (e.isChoice) Variants(library, e, title, pick, s)
                else ModuleSlider(e.main, s, onSettings, reset = e.on.getValue(e.main), title = titleRes(e),
                    tag = "special_${e.id}_amount") { e.withStrength(s, it) }
            }
            GlyphButton(stringResource(R.string.effect_switch_off, title), Modifier.testTag("special_${e.id}_off"), onOff) { drawCross(it) }
        }
        if (e.extras.isNotEmpty()) {
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(NlgShapes.S).clickable(role = Role.Button) { more = !more }
                .testTag("special_${e.id}_more"), contentAlignment = Alignment.CenterStart) {
                Text(stringResource(if (more) R.string.effect_less else R.string.effect_more), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge)
            }
            if (more) Column(Modifier.padding(start = 16.dp, end = 48.dp)) {
                for (n in e.extraNames) ModuleSlider(n, s, onSettings, tag = "special_${n.replace('.', '_')}",
                    limit = e.kinds(scope)?.takeIf { SpecialEffects.isKind(n) }?.let { it.first.toFloat()..it.last.toFloat() })
            }
        }
    }
}

/** Name of the effect, below it all variants as chips; the chosen one is in view when the row appears. */
@Composable
private fun Variants(library: FilmLibrary, e: SpecialEffect, title: String, pick: EffectPick, s: Viewfinder.FilmSettings) {
    val variants = e.variants(library)
    val chosen = e.chosen(pick.look)
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 8.dp))
        LazyRow(state = rememberLazyListState(variants.indexOfFirst { it.first == chosen }.coerceAtLeast(0)),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(variants) { (id, name) ->
                FilterChip(selected = id == chosen, onClick = { if (id != chosen) pick.onChange(e.choose(pick.look, id), s) },
                    label = { Text(creativeLabel(id, name)) }, modifier = Modifier.testTag("special_${e.id}_$id"))
            }
        }
    }
}

/** The variants of a choice as ID and pack name. */
internal fun SpecialEffect.variants(library: FilmLibrary): List<Pair<String, String>> = when (id) {
    SpecialEffects.FILTER -> library.filters.map { it.id to it.name }
    SpecialEffects.EXPIRED -> library.agings.map { it.id to it.name }
    else -> library.modules.filter { it.id.moduleId == module }.map { it.id to it.name }
}

/** Round button without a frame, 48 dp, with a drawn [glyph]; [label] for TalkBack. */
@Composable
private fun GlyphButton(label: String, modifier: Modifier, onClick: () -> Unit, glyph: DrawScope.(Color) -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(18.dp)) { glyph(color) }
    }
}

private fun DrawScope.stroke(color: Color, x0: Float, y0: Float, x1: Float, y1: Float) =
    drawLine(color, Offset(size.width * x0, size.height * y0), Offset(size.width * x1, size.height * y1), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)

fun DrawScope.drawCross(color: Color) {
    stroke(color, 0.15f, 0.15f, 0.85f, 0.85f)
    stroke(color, 0.85f, 0.15f, 0.15f, 0.85f)
}

internal fun DrawScope.drawPlus(color: Color) {
    stroke(color, 0.5f, 0.1f, 0.5f, 0.9f)
    drawDash(color)
}

internal fun DrawScope.drawDash(color: Color) = stroke(color, 0.1f, 0.5f, 0.9f, 0.5f)

internal fun DrawScope.drawTick(color: Color) {
    stroke(color, 0.1f, 0.55f, 0.4f, 0.85f)
    stroke(color, 0.4f, 0.85f, 0.9f, 0.2f)
}
