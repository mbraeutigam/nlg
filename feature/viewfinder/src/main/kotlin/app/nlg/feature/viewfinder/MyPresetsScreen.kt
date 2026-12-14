package app.nlg.feature.viewfinder

import androidx.annotation.StringRes
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Button
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.Canvas
import app.nlg.core.design.NlgUndoBar
import app.nlg.core.design.NlgShapes
import app.nlg.core.design.PRESET_KIND_GAP
import app.nlg.core.design.PresetKindIcon
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.lookui.OwnRecipeImage
import app.nlg.core.lookui.effectSummary
import app.nlg.core.lookui.saveOwnEffects
import app.nlg.core.lookui.starterNames
import app.nlg.core.lookui.R as LookuiR
import app.nlg.core.presets.EffectShare
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.PresetNames
import app.nlg.core.presets.PresetShare
import app.nlg.core.presets.Shared
import app.nlg.core.presets.UserPreset
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.NlgPage
import org.json.JSONObject
import java.io.IOException

/**
 * My presets (docs/15 §6): in the tab "Effekte" (effects) the own effect recipes (docs/51 §9.4) with rename, share and delete, in
 * the tab "Looks" a list with preview image and origin; edit (opens the factory in the viewfinder),
 * rename, duplicate, delete with undo, order of the preset bar. In the paid version ([Pro]):
 * share as a file or QR code and import from a file or via QR scanner ([PresetSharing]).
 */
@Composable
fun MyPresetsScreen(onBack: () -> Unit, onEdit: (String) -> Unit) {
    val context = LocalContext.current
    val library = remember { app.nlg.core.media.DevelopService.get(context).library }  // one instance for the app
    val store = library.userPresets
    var version by remember { mutableStateOf(0) }
    val presets = remember(version) { store.all() }
    var renaming by remember { mutableStateOf<UserPreset?>(null) }
    val recipes = remember(version) { library.ownEffects.all() }
    var tab by rememberSaveable { mutableStateOf(PresetsTab.LOOKS) }
    var renamingRecipe by remember { mutableStateOf<EffectStack?>(null) }
    var deleted by remember { mutableStateOf<Deleted?>(null) }
    fun changed() { version++ }
    var qrFor by remember { mutableStateOf<Pair<String, String>?>(null) }  // name and QR content
    var scanning by remember { mutableStateOf(false) }
    var importMenu by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val catalog = remember { PresetShare.LibraryCatalog(library) }
    val importedText = stringResource(R.string.presets_imported)
    val recipeImportedText = stringResource(R.string.presets_effects_imported)
    val failedText = stringResource(R.string.presets_import_failed)
    val saveFailedText = stringResource(R.string.presets_save_failed)
    val recipeFailedText = stringResource(LookuiR.string.effect_save_failed)
    val starters = starterNames()
    val scope = rememberCoroutineScope()

    /** Saves an imported look (at the front of the bar) or recipe under a unique name; null if saving fails. */
    fun keep(x: Shared): Shared? = when (x) {
        is Shared.Look -> {
            val p = x.preset.copy(name = PresetNames.unique(x.preset.name, store.all().map { it.name }), order = store.frontOrder())
            Shared.Look(p).takeIf { presetWritten { store.save(p) } }
        }
        is Shared.Effects -> {
            val e = x.stack.copy(name = PresetNames.unique(x.stack.name, library.ownEffects.all().map { it.name } + starters))
            Shared.Effects(e).takeIf { library.saveOwnEffects(e) }
        }
    }

    // Take in shared content, a look or a recipe; [read] gives its JSON
    // Reading and saving in the background, message afterwards on the main thread
    fun import(read: () -> JSONObject) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    keep(Shared.read(read(), catalog))
                } catch (e: PresetShare.InvalidPreset) {
                    android.util.Log.w("nlg.presets", "Import rejected: ${e.message}")
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Anything else from foreign content (e.g. a value that cannot be saved) must not crash the app
                    android.util.Log.w("nlg.presets", "Import failed", e)
                    null
                }
            }
            if (saved != null) changed()
            message = when (saved) {
                null -> failedText
                is Shared.Look -> importedText.format(saved.preset.name).also { tab = PresetsTab.LOOKS }
                is Shared.Effects -> recipeImportedText.format(saved.stack.name).also { tab = PresetsTab.EFFECTS }
            }
        }
    }
    val openFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import { PresetSharing.readFile(context, uri) }
    }
    if (scanning) {
        PresetQrScanner(onResult = { text -> scanning = false; import { PresetShare.unpackQr(text) } },
            onCancel = { scanning = false })
        return
    }

    // Renumber the order and swap two places
    fun move(from: Int, to: Int) {
        if (to !in presets.indices) return
        val list = presets.toMutableList()
        val p = list.removeAt(from)
        list.add(to, p)
        if (!presetWritten { list.forEachIndexed { i, x -> if (x.order != i) store.save(x.copy(order = i)) } })
            message = saveFailedText
        changed()
    }

    NlgPage(stringResource(R.string.presets_title), onBack, actions = {
        Box {
            TextButton(onClick = { importMenu = true }, modifier = Modifier.testTag("presets_import")) {
                Text(stringResource(R.string.presets_import))
            }
            DropdownMenu(expanded = importMenu, onDismissRequest = { importMenu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_import_file)) },
                    onClick = { importMenu = false; openFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) })
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_import_qr)) },
                    onClick = { importMenu = false; scanning = true }, modifier = Modifier.testTag("presets_scan"))
            }
        }
    }) { inner ->
    Column(Modifier.fillMaxSize().padding(inner).padding(horizontal = 16.dp)) {
        PrimaryTabRow(tab.ordinal, containerColor = Color.Transparent) {
            for (t in PresetsTab.entries) Tab(selected = t == tab, onClick = { tab = t }, modifier = Modifier.testTag("presets_tab_${t.name.lowercase()}"),
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(stringResource(t.label), maxLines = 1) })
        }
        if (tab == PresetsTab.EFFECTS) RecipeList(recipes, Modifier.weight(1f), onRename = { renamingRecipe = it },
            onShareFile = { if (!PresetSharing.shareFile(context, it)) message = recipeFailedText },
            onShowQr = { qrFor = it.name to EffectShare.toQr(it) },
            onDelete = { e ->
                library.ownEffects.delete(e.id)
                deleted = Deleted(e.id, e.name) { if (!library.saveOwnEffects(e)) message = recipeFailedText }
                changed()
            })
        if (tab == PresetsTab.LOOKS && presets.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.presets_empty), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = onBack, modifier = Modifier.testTag("presets_to_viewfinder")) {
                    Text(stringResource(R.string.presets_to_viewfinder), maxLines = 1)
                }
            }
        }
        if (tab == PresetsTab.LOOKS) LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(presets, key = { _, p -> p.id }) { i, p ->
                PresetRow(library, p, first = i == 0, last = i == presets.lastIndex,
                    onEdit = { onEdit(p.id) }, onRename = { renaming = p },
                    onDuplicate = {
                        val copy = p.copy(id = UserPreset.newId(), name = PresetNames.unique(p.name, presets.map { it.name }),
                            createdAt = System.currentTimeMillis(), order = p.order, basedOn = p.id)
                        if (!presetWritten {
                                store.save(copy)
                                store.thumbnail(p.id).takeIf { it.exists() }?.copyTo(store.thumbnail(copy.id), overwrite = true)
                            }) message = saveFailedText
                        changed()
                    },
                    onDelete = {
                        val thumb = store.thumbnail(p.id).takeIf { it.exists() }?.readBytes()
                        store.delete(p.id)
                        deleted = Deleted(p.id, p.name) {
                            if (!presetWritten {
                                    store.save(p)
                                    thumb?.let { store.thumbnail(p.id).writeBytes(it) }
                                }) message = saveFailedText
                        }
                        changed()
                    },
                    onUp = { move(i, i - 1) }, onDown = { move(i, i + 1) },
                    onShareFile = { if (!PresetSharing.shareFile(context, p)) message = saveFailedText },
                    onShowQr = { qrFor = p.name to PresetShare.toQr(p) })
                HorizontalDivider()
            }
        }
        // Deleted: undoable for 5 s
        deleted?.let { d ->
            LaunchedEffect(d.id) { delay(5_000); if (deleted?.id == d.id) deleted = null }
            NlgUndoBar(stringResource(R.string.presets_deleted, d.name), onUndo = {
                d.restore()
                deleted = null
                changed()
            })
        }
    }
    }
    qrFor?.let { (name, content) -> PresetQrDialog(name, content) { qrFor = null } }
    message?.let { m ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(m) },
            confirmButton = { TextButton(onClick = { message = null }) { Text(stringResource(R.string.presets_close)) } })
    }
    renaming?.let { p ->
        RenameDialog(p.name, onDismiss = { renaming = null }) { name ->
            if (!presetWritten {
                    store.save(p.copy(name = PresetNames.unique(name, presets.filter { it.id != p.id }.map { it.name })))
                }) message = saveFailedText
            renaming = null
            changed()
        }
    }
    renamingRecipe?.let { e ->
        RenameDialog(e.name, onDismiss = { renamingRecipe = null }) { name ->
            val clean = PresetShare.cleanName(name).ifEmpty { e.name }
            val others = recipes.filter { it.id != e.id }.map { it.name } + starters
            if (!library.saveOwnEffects(e.copy(name = PresetNames.unique(clean, others)))) message = recipeFailedText
            renamingRecipe = null
            changed()
        }
    }
}

/** Tabs of "Meine Presets" (my presets): complete looks and own effect recipes (docs/51 §4.3). */
private enum class PresetsTab(@StringRes val label: Int) { LOOKS(R.string.presets_tab_looks), EFFECTS(R.string.presets_tab_effects) }

/** The entry deleted last; [restore] writes it again. */
private class Deleted(val id: String, val name: String, val restore: () -> Unit)

/** Dialog with the name of a preset or recipe, starting with [current]. */
@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.presets_rename)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
            label = { Text(stringResource(R.string.factory_name)) }, modifier = Modifier.testTag("presets_rename_name")) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name) },
            modifier = Modifier.testTag("presets_rename_confirm")) { Text(stringResource(R.string.factory_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.factory_cancel)) } })
}

/**
 * Own effect recipes, newest first. Test tags: `recipe_<id>` for the row and in its menu `recipe_more_<id>`, `recipe_rename_<id>`,
 * `recipe_file_<id>`, `recipe_qr_<id>`, `recipe_delete_<id>`.
 */
@Composable
private fun RecipeList(recipes: List<EffectStack>, modifier: Modifier, onRename: (EffectStack) -> Unit, onShareFile: (EffectStack) -> Unit,
                       onShowQr: (EffectStack) -> Unit, onDelete: (EffectStack) -> Unit) {
    if (recipes.isEmpty()) Box(modifier.fillMaxWidth().padding(top = 48.dp)) {
        Text(stringResource(R.string.presets_effects_empty), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag("recipes_empty"))
    } else LazyColumn(modifier) {
        items(recipes, key = { it.id }) { e ->
            RecipeRow(e, onRename = { onRename(e) }, onShareFile = { onShareFile(e) }, onShowQr = { onShowQr(e) }, onDelete = { onDelete(e) })
            HorizontalDivider()
        }
    }
}

@Composable
private fun RecipeRow(e: EffectStack, onRename: () -> Unit, onShareFile: () -> Unit, onShowQr: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("recipe_${e.id}"), verticalAlignment = Alignment.CenterVertically) {
        OwnRecipeImage(Modifier.size(64.dp).clip(NlgShapes.S))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.titleMedium)
            val effects = effectSummary(e)
            if (effects.isNotEmpty()) Text(effects, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box {
            val more = stringResource(R.string.presets_more)
            TextButton(onClick = { menu = true }, modifier = Modifier.testTag("recipe_more_${e.id}")
                .semantics { contentDescription = more }) { Text("⋮", Modifier.clearAndSetSemantics {}) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_rename)) }, onClick = { menu = false; onRename() },
                    modifier = Modifier.testTag("recipe_rename_${e.id}"))
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_share_file)) }, onClick = { menu = false; onShareFile() },
                    modifier = Modifier.testTag("recipe_file_${e.id}"))
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_show_qr)) }, onClick = { menu = false; onShowQr() },
                    modifier = Modifier.testTag("recipe_qr_${e.id}"))
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_delete), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onDelete() }, modifier = Modifier.testTag("recipe_delete_${e.id}"))
            }
        }
    }
}

/**
 * Write error when saving a preset (full storage: IOException from writing, IllegalStateException from
 * UserPresets.save) is logged instead of crashing; true if [write] ran through.
 */
internal fun presetWritten(write: () -> Unit): Boolean = try {
    write()
    true
} catch (e: IOException) {
    android.util.Log.w("nlg.presets", "Speichern fehlgeschlagen", e)
    false
} catch (e: IllegalStateException) {
    android.util.Log.w("nlg.presets", "Speichern fehlgeschlagen", e)
    false
}

@Composable
private fun PresetRow(library: FilmLibrary, p: UserPreset, first: Boolean, last: Boolean, onEdit: () -> Unit, onRename: () -> Unit,
                      onDuplicate: () -> Unit, onDelete: () -> Unit, onUp: () -> Unit, onDown: () -> Unit,
                      onShareFile: (() -> Unit)? = null, onShowQr: (() -> Unit)? = null) {
    // Decoded off the main thread; key as before (a rename or new save shows the current image)
    val thumb by produceState<android.graphics.Bitmap?>(null, p.id, p.name) {
        value = withContext(Dispatchers.IO) {
            library.userPresets.thumbnail(p.id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }
        }
    }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("preset_${p.id}"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.dp).clip(NlgShapes.S).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            val t = thumb
            if (t != null) Image(t.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Canvas(Modifier.align(Alignment.Center).size(28.dp)) { drawPhotoPlaceholder(color) }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PresetKindIcon(user = true, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(PRESET_KIND_GAP))
                Text(p.name, style = MaterialTheme.typography.titleMedium)
            }
            val own = library.userPresets.all()  // cached list, a new one after every write
            val origin = remember(p.basedOn, p.film, own) {
                p.basedOn?.let { b -> library.films.firstOrNull { it.id == b }?.name ?: own.firstOrNull { it.id == b }?.name }
                    ?: library.films.firstOrNull { it.id == p.film }?.name ?: p.film
            }
            Text(stringResource(R.string.presets_from, origin), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onEdit) { Text(stringResource(R.string.presets_edit)) }
        Box {
            val more = stringResource(R.string.presets_more)
            TextButton(onClick = { menu = true }, modifier = Modifier.testTag("preset_more_${p.id}")
                .semantics { contentDescription = more }) { Text("⋮", Modifier.clearAndSetSemantics {}) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_rename)) }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_duplicate)) }, onClick = { menu = false; onDuplicate() })
                onShareFile?.let { f -> DropdownMenuItem(text = { Text(stringResource(R.string.presets_share_file)) }, onClick = { menu = false; f() }) }
                onShowQr?.let { f -> DropdownMenuItem(text = { Text(stringResource(R.string.presets_show_qr)) }, onClick = { menu = false; f() },
                    modifier = Modifier.testTag("preset_qr_${p.id}")) }
                if (!first) DropdownMenuItem(text = { Text(stringResource(R.string.presets_up)) }, onClick = { menu = false; onUp() })
                if (!last) DropdownMenuItem(text = { Text(stringResource(R.string.presets_down)) }, onClick = { menu = false; onDown() })
                DropdownMenuItem(text = { Text(stringResource(R.string.presets_delete), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onDelete() }, modifier = Modifier.testTag("preset_delete_${p.id}"))
            }
        }
    }
}

/** Drawn photo icon (frame, sun, hill) as a placeholder while there is no preview image. */
private fun DrawScope.drawPhotoPlaceholder(color: Color) {
    val s = size.minDimension
    val w = s * 0.07f
    drawRoundRect(color, Offset(s * 0.08f, s * 0.16f), Size(s * 0.84f, s * 0.68f), CornerRadius(s * 0.1f), style = Stroke(w))
    drawCircle(color, s * 0.07f, Offset(s * 0.68f, s * 0.36f))
    val hill = Path().apply {
        moveTo(s * 0.18f, s * 0.72f)
        lineTo(s * 0.4f, s * 0.46f)
        lineTo(s * 0.56f, s * 0.62f)
        lineTo(s * 0.66f, s * 0.54f)
        lineTo(s * 0.82f, s * 0.72f)
    }
    drawPath(hill, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
