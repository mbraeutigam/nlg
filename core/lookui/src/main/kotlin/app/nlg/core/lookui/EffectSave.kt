package app.nlg.core.lookui

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.EffectStacks
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.PresetNames
import app.nlg.core.presets.PresetShare
import app.nlg.core.design.R as DesignR

/** Saves [stack]; false if the file cannot be written (full storage). */
fun FilmLibrary.saveOwnEffects(stack: EffectStack): Boolean =
    runCatching { ownEffects.save(stack) }.onFailure { Log.w("nlg.effects", "Recipe not saved", it) }.isSuccess

/**
 * Dialog "Als Rezept speichern" (save as recipe; docs/51 §3.3): saves the current effects without the film under a name. If
 * an own recipe is active and changed, it can be overwritten instead. [onSaved] gets the label of the saved recipe. Test tags
 * `effect_save_name`, `effect_save_new`, `effect_save_overwrite`, `effect_save_confirm`.
 */
@Composable
internal fun SaveEffectsDialog(library: FilmLibrary, pick: EffectPick, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings,
                               mono: Boolean, onSaved: (EffectLabel) -> Unit, onDismiss: () -> Unit) {
    val label = shownEffects(pick.look, s, d, pick.label)
    val own = label?.let { library.ownEffects.get(it.id) }?.takeIf { effectsDiffer(pick.look, s, d, it, mono) }
    val taken = library.ownEffects.all().map { it.name } + starterNames()
    // Name of the recipe, or of the effect if only one is on
    val single = SpecialEffects.ALL.filter { it.isOn(pick.look, s) }.singleOrNull()
    val basis = label?.let { effectName(library, it.id, it.name) } ?: single?.let { effectTitle(it) }
    var name by remember { mutableStateOf(basis?.let { PresetNames.unique(it, taken) }.orEmpty()) }
    var overwrite by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val newId = remember { EffectStacks.newId() }  // once per dialog: a double tap writes the same file
    val clean = PresetShare.cleanName(name)

    fun save() {
        val stack = if (overwrite && own != null) savedEffects(pick.look, s, label, own.id, own.name, own.createdAt, own.values.unknown)
            else savedEffects(pick.look, s, label, newId, PresetNames.unique(clean, taken), System.currentTimeMillis())
        if (library.saveOwnEffects(stack)) onSaved(stack.label()) else failed = true
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.effect_save)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.effect_save_hint))
                if (own != null) {
                    val target = Modifier.heightIn(min = 48.dp)
                    SaveChoice(stringResource(R.string.effect_save_as_new), !overwrite, "effect_save_new", target) { overwrite = false }
                    SaveChoice(stringResource(R.string.effect_save_overwrite, own.name), overwrite, "effect_save_overwrite", target) { overwrite = true }
                }
                if (!overwrite) OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.effect_save_name)) }, modifier = Modifier.fillMaxWidth().testTag("effect_save_name"))
                if (failed) Text(stringResource(R.string.effect_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { save() }, enabled = overwrite || clean.isNotEmpty(), modifier = Modifier.testTag("effect_save_confirm")) {
                Text(stringResource(R.string.effect_save_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(DesignR.string.common_cancel)) } })
}

/** Choice in a save dialog: circle with text, the whole row tappable. */
@Composable
fun SaveChoice(text: String, selected: Boolean, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().testTag(tag).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(text, Modifier.padding(start = 8.dp))
    }
}
