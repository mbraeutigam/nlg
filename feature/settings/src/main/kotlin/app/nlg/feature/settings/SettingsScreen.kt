package app.nlg.feature.settings

import app.nlg.core.design.rememberModeSwitch
import app.nlg.core.design.asHeading
import android.Manifest
import app.nlg.core.design.NlgSpacing
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.DeviceCapabilities
import app.nlg.core.settings.LocationMode
import app.nlg.core.settings.SettingsCatalog
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import app.nlg.core.design.ModeSwitch
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.NlgPage

/**
 * Settings (docs/09): generated from the catalog, by groups, with search. Unavailable options are
 * grayed out and explained. [onPage] opens subpages (privacy policy, crash reports).
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onPage: (String) -> Unit = {}, version: String = "") {
    val context = LocalContext.current
    val repo = remember { SettingsRepository.get(context) }
    val settings by repo.settings.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // Location (09 §3.5): first explain, then ask for the permission; denied = stays off
    // Saveable: a configuration change while the dialog or the permission request is open keeps the choice
    var pendingLocation by rememberSaveable { mutableStateOf<LocationMode?>(null) }
    var requested by rememberSaveable { mutableStateOf<LocationMode?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val mode = requested
        // Only approximate location granted: save COARSE instead of FINE
        val granted = if (mode == LocationMode.FINE && result[Manifest.permission.ACCESS_FINE_LOCATION] != true)
            LocationMode.COARSE else mode
        if (granted != null && result.values.any { it }) repo.updateAsync { it.copy(location = granted) }
        requested = null
    }
    pendingLocation?.let { mode ->
        AlertDialog(
            onDismissRequest = { pendingLocation = null },
            title = { Text(stringResource(app.nlg.core.settings.R.string.set_location)) },
            text = { Text(stringResource(app.nlg.core.settings.R.string.set_location_explain)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingLocation = null
                    requested = mode
                    permissions.launch(if (mode == LocationMode.FINE)
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text(stringResource(R.string.settings_allow)) }
            },
            dismissButton = { TextButton(onClick = { pendingLocation = null }) { Text(stringResource(DesignR.string.common_cancel)) } },
        )
    }
    val change: ((AppSettings) -> AppSettings) -> Unit = { f ->
        val next = f(settings)
        if (next.location != settings.location && next.location != LocationMode.OFF) pendingLocation = next.location
        else repo.updateAsync(f)
    }
    val pro = settings.activeUiMode == UiMode.PRO
    // Without the switch nobody can reach pro: changed pro values that still apply stay visible (e.g. after an update)
    val changed = settings.takeIf { !UiMode.SWITCH_VISIBLE }
    val visible = SettingsCatalog.visibleRows(pro, changed).filter { UiMode.SWITCH_VISIBLE || it.key != "uiMode" }
    // Search text per row; merged rows are also found via the names of their parts
    val titles = visible.associate { row ->
        val parts = (row as? SettingsCatalog.Combined)?.partsFor(pro, changed).orEmpty()
        row.key to (listOf(row) + parts).joinToString(" ") { context.getString(it.title) + " " + context.getString(it.description) }
    }
    // Search only in Pro: Simple has few settings (docs/34 §6)
    val shown = visible.filter { !pro || query.isBlank() || titles[it.key]!!.contains(query.trim(), ignoreCase = true) }
        .filter { app.nlg.core.engine.EngineFeatures.BOKEH || it.key !in BOKEH_ONLY }
        .filter { app.nlg.core.settings.AppFeatures.LOCATION || it.key !in LOCATION_ONLY }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val switchMode = rememberModeSwitch(snackbar) { p -> repo.updateAsync { it.copy(uiMode = if (p) UiMode.PRO else UiMode.SIMPLE) } }
    val setMode: (Boolean) -> Unit = { toPro -> switchMode(toPro, null) }
    NlgPage(stringResource(R.string.settings_title), onBack, snackbarHost = { SnackbarHost(snackbar) }) { inner ->
    LazyColumn(Modifier.fillMaxSize().padding(inner).padding(horizontal = NlgSpacing.L).testTag("settings_list"),
        verticalArrangement = Arrangement.spacedBy(NlgSpacing.XS)) {
        if (pro) item {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(stringResource(app.nlg.core.settings.R.string.set_search)) },
                modifier = Modifier.fillMaxWidth().padding(vertical = NlgSpacing.S))
        }
        for (group in SettingsCatalog.Group.entries) {
            val inGroup = shown.filter { it.group == group }
            if (inGroup.isEmpty() && group != SettingsCatalog.Group.INFO) continue
            item(key = "g_" + group.name) {
                Text(stringResource(group.title), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = NlgSpacing.M, bottom = NlgSpacing.XS).asHeading())
            }
            items(inGroup, key = { it.key }) { entry ->
                if (entry.key == "uiMode") {
                    ModeSwitch(pro, setMode, Modifier.padding(vertical = NlgSpacing.S).testTag("setting_uiMode"))
                } else if (app.nlg.core.engine.EngineFeatures.BOKEH && entry.key == "depthModel") {
                    ModelRow(app.nlg.core.models.ModelStore.DEPTH, entry.title, entry.description)
                } else {
                    EntryRow(entry, settings, repo.capabilities, pro, changed, open == entry.key,
                        onToggleOpen = { open = if (open == entry.key) null else entry.key },
                        onChange = change, onPage = onPage)
                }
                HorizontalDivider()
            }
            if (group == SettingsCatalog.Group.INFO) item(key = "version") {
                Text(stringResource(app.nlg.core.settings.R.string.set_version) + "  " + version,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = NlgSpacing.S))
            }
        }
    }
    }
}

@Composable
private fun EntryRow(entry: SettingsCatalog.Entry, s: AppSettings, caps: DeviceCapabilities, pro: Boolean, changed: AppSettings?,
                     expanded: Boolean,
                     onToggleOpen: () -> Unit, onChange: ((AppSettings) -> AppSettings) -> Unit, onPage: (String) -> Unit) {
    val reason = entry.unavailable(caps)
    val enabled = reason == null
    val alpha = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
    // Material list (docs/28 §3.6): title, one sentence of explanation, whole text via ⓘ
    when (entry) {
        // Whole row as one switch (one focus stop, role "Schalter" (switch)); the Switch itself has no click of its own
        is SettingsCatalog.Toggle -> Row(Modifier.fillMaxWidth()
            .toggleable(value = entry.get(s), enabled = enabled, role = Role.Switch) { v -> onChange { entry.set(it, v) } }
            .padding(vertical = NlgSpacing.S).testTag("setting_" + entry.key), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(entry.title), color = alpha, style = MaterialTheme.typography.bodyLarge)
                ShortDescription(stringResource(reason ?: entry.description), stringResource(entry.title))
            }
            Switch(checked = entry.get(s), enabled = enabled, onCheckedChange = null)
        }
        is SettingsCatalog.Choice<*> -> ChoiceRow(entry, s, caps, pro, enabled, reason, expanded, onToggleOpen, onChange)
        is SettingsCatalog.Combined -> CombinedRow(entry, s, caps, pro, changed, expanded, onToggleOpen, onChange)
        is SettingsCatalog.Page -> Column(Modifier.fillMaxWidth().clickable { onPage(entry.key) }.padding(vertical = NlgSpacing.S)
            .testTag("setting_" + entry.key)) {
            Text(stringResource(entry.title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(entry.description), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Downloadable model (user decision 2026-11-08): download only on tap, with progress; delete. */
@Composable
private fun ModelRow(model: app.nlg.core.models.ModelStore.Model, title: Int, description: Int) {
    val context = LocalContext.current
    val store = remember { app.nlg.core.models.ModelStore.get(context) }
    val state by store.state(model).collectAsState()
    Column(Modifier.fillMaxWidth().padding(vertical = NlgSpacing.S).testTag("setting_depthModel")) {
        val status = when (val s = state) {
            app.nlg.core.models.ModelStore.State.Ready -> stringResource(R.string.model_ready)
            app.nlg.core.models.ModelStore.State.Missing -> stringResource(R.string.model_missing)
            is app.nlg.core.models.ModelStore.State.Loading -> stringResource(R.string.model_loading, (100 * s.done / s.total).toInt())
            is app.nlg.core.models.ModelStore.State.Failed -> stringResource(R.string.model_failed)
        }
        TitleValue(stringResource(title), status, MaterialTheme.colorScheme.onSurface)
        Text(stringResource(description), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        (state as? app.nlg.core.models.ModelStore.State.Loading)?.let { s ->
            androidx.compose.material3.LinearProgressIndicator(progress = { s.done.toFloat() / s.total },
                modifier = Modifier.fillMaxWidth().padding(top = NlgSpacing.S),
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))  // Theme: secondaryContainer = primary
        }
        (state as? app.nlg.core.models.ModelStore.State.Failed)?.let { s ->
            Text(s.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Row(Modifier.padding(top = NlgSpacing.XS)) {
            when (state) {
                app.nlg.core.models.ModelStore.State.Ready -> TextButton(onClick = { store.delete(model) },
                    modifier = Modifier.testTag("model_delete")) { Text(stringResource(R.string.model_delete)) }
                is app.nlg.core.models.ModelStore.State.Loading -> TextButton(onClick = { store.cancel(model) }) {
                    Text(stringResource(DesignR.string.common_cancel))
                }
                else -> OutlinedButton(onClick = { store.start(model) },
                    modifier = Modifier.testTag("model_download")) { Text(stringResource(R.string.model_download)) }
            }
        }
    }
}

/**
 * Label and value of a row. If both fit side by side, the value is on the right; otherwise it slides below the
 * label (at most 2 lines, then ellipsis). The label has priority and never breaks in the middle of a word, because
 * it is never left with just the remainder next to a long value.
 */
@Composable
internal fun TitleValue(title: String, value: String, titleColor: Color) {
    Layout(content = {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }) { (titleM, valueM), c ->
        val gap = NlgSpacing.M.roundToPx()
        val titleW = titleM.maxIntrinsicWidth(Constraints.Infinity)
        val valueW = valueM.maxIntrinsicWidth(Constraints.Infinity)
        val free = c.copy(minWidth = 0, minHeight = 0)
        if (titleW + gap + valueW <= c.maxWidth) {  // side by side, value right-aligned
            val t = titleM.measure(free.copy(maxWidth = titleW))
            val v = valueM.measure(free.copy(maxWidth = valueW))
            val h = maxOf(t.height, v.height)
            layout(c.maxWidth, h) {
                t.placeRelative(0, (h - t.height) / 2)
                v.placeRelative(c.maxWidth - v.width, (h - v.height) / 2)
            }
        } else {  // stacked
            val t = titleM.measure(free)
            val v = valueM.measure(free)
            layout(c.maxWidth, t.height + v.height) {
                t.placeRelative(0, 0)
                v.placeRelative(0, t.height)
            }
        }
    }
}

/** First sentence of the explanation; if it is longer, ⓘ opens the whole text. */
@Composable
private fun ShortDescription(full: String, title: String) {
    val short = firstSentence(full)
    var show by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(short, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false))
        if (short != full) {
            // Real icon with description; IconButton has the 48 dp tap target
            IconButton(onClick = { show = true }, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(painterResource(DesignR.drawable.ic_symbol_info), stringResource(R.string.settings_info_more, title),
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
        }
    }
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text(title) }, text = { Text(full) },
        confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(DesignR.string.common_ok)) } })
}

private val ABBREVIATIONS = setOf("bzw", "ca", "vgl", "z. B", "d. h", "u. a", "Nr", "e.g", "i.e", "approx")

/** Text up to the first sentence end (". " before a capital letter), abbreviations like "bzw." do not count. */
internal fun firstSentence(text: String): String {
    var i = text.indexOf(". ")
    while (i >= 0) {
        val next = text.getOrNull(i + 2)
        val before = text.substring(0, i)
        val abbreviation = ABBREVIATIONS.any { before.endsWith(" $it") || before == it }
        if (next != null && next.isUpperCase() && !abbreviation) return text.substring(0, i + 1)
        i = text.indexOf(". ", i + 2)
    }
    return text
}

@Composable
private fun <E : Enum<E>> ChoiceRow(entry: SettingsCatalog.Choice<E>, s: AppSettings, caps: DeviceCapabilities, pro: Boolean,
                                    enabled: Boolean, reason: Int?, expanded: Boolean, onToggleOpen: () -> Unit,
                                    onChange: ((AppSettings) -> AppSettings) -> Unit) {
    val current = entry.valueFor(pro, s)
    val title = stringResource(entry.title)
    // Title and value on one line (docs/28 §3.6), below one sentence of explanation
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { onToggleOpen() }.padding(vertical = NlgSpacing.S)
        .testTag("setting_" + entry.key)) {
        TitleValue(title, stringResource(entry.label(current)),
            if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        if (reason != null) Text(stringResource(reason), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else ShortDescription(stringResource(entry.description), title)
    }
    // Selection in the dialog (Material): explanation on top, one row per option; tapping selects and closes
    if (expanded && enabled) AlertDialog(onDismissRequest = onToggleOpen, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(entry.description), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = NlgSpacing.S))
                ChoiceOptions(entry, s, caps, pro) { set -> onChange(set); onToggleOpen() }
            }
        },
        confirmButton = { TextButton(onClick = onToggleOpen) { Text(stringResource(DesignR.string.common_cancel)) } })
}

/**
 * Merged row (docs/09 §1): summary of the parts as value, a dialog with all parts. Choices
 * do not close the dialog because several parts are in it.
 */
@Composable
private fun CombinedRow(entry: SettingsCatalog.Combined, s: AppSettings, caps: DeviceCapabilities, pro: Boolean,
                        changed: AppSettings?, expanded: Boolean, onToggleOpen: () -> Unit,
                        onChange: ((AppSettings) -> AppSettings) -> Unit) {
    val title = stringResource(entry.title)
    val parts = entry.partsFor(pro, changed)
    val summary = parts.mapNotNull { part ->
        when (part) {
            is SettingsCatalog.Choice<*> -> stringResource(shortLabelOf(part, s, pro))
            is SettingsCatalog.Toggle -> if (part.get(s)) stringResource(part.title) else null  // only when on
            else -> null
        }
    }.joinToString(" · ")
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onToggleOpen() }.padding(vertical = NlgSpacing.S)
        .testTag("setting_" + entry.key)) {
        TitleValue(title, summary, MaterialTheme.colorScheme.onSurface)
        ShortDescription(stringResource(entry.description), title)
    }
    if (expanded) AlertDialog(onDismissRequest = onToggleOpen, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(entry.description), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = NlgSpacing.S))
                for (part in parts) {
                    val reason = part.unavailable(caps)
                    when (part) {
                        is SettingsCatalog.Choice<*> -> {
                            // Heading only if the part is named differently from the row (e.g. not "Raster" (grid) in the "Raster" dialog)
                            if (part.title != entry.title) {
                                Text(stringResource(part.title), style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = NlgSpacing.S).asHeading())
                                Text(stringResource(reason ?: part.description), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (reason == null) ChoiceOptions(part, s, caps, pro) { set -> onChange(set) }
                        }
                        is SettingsCatalog.Toggle -> Row(Modifier.fillMaxWidth().padding(top = NlgSpacing.S)
                            .toggleable(value = part.get(s), enabled = reason == null, role = Role.Switch) { v ->
                                onChange { part.set(it, v) }
                            }.testTag("option_" + part.key), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(part.title))
                                Text(stringResource(reason ?: part.description), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = part.get(s), enabled = reason == null, onCheckedChange = null)
                        }
                        else -> Unit
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onToggleOpen) { Text(stringResource(DesignR.string.common_ok)) } })
}

/** Short label of the current value of a choice (for summaries). */
private fun <E : Enum<E>> shortLabelOf(entry: SettingsCatalog.Choice<E>, s: AppSettings, pro: Boolean): Int =
    (entry.shortLabel ?: entry.label)(entry.valueFor(pro, s))

/** Options of a choice as rows with a radio button; [onPick] receives the change of the chosen option. */
@Composable
private fun <E : Enum<E>> ChoiceOptions(entry: SettingsCatalog.Choice<E>, s: AppSettings, caps: DeviceCapabilities, pro: Boolean,
                                        onPick: ((AppSettings) -> AppSettings) -> Unit) {
    val current = entry.valueFor(pro, s)
    for (option in entry.optionsFor(pro)) {
        // Row as one option (role "Optionsfeld" (radio button), selected yes/no); the RadioButton only displays
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
            .selectable(selected = option == current, role = Role.RadioButton) { onPick { entry.setFor(pro, it, option) } }
            .testTag("option_${entry.key}_${option.name}")) {
            RadioButton(selected = option == current, onClick = null, modifier = Modifier.minimumInteractiveComponentSize())
            Column {
                Text(stringResource(entry.label(option)))
                entry.optionNote(option, caps)?.let {
                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Privacy policy (M6): what the app stores, what never leaves the device. */
@Composable
fun PrivacyStatementScreen(onBack: () -> Unit) {
    NlgPage(stringResource(app.nlg.core.settings.R.string.set_privacy_statement), onBack) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(NlgSpacing.L),
            verticalArrangement = Arrangement.spacedBy(NlgSpacing.M)) {
            for (p in listOf(R.string.privacy_p1, R.string.privacy_p2, R.string.privacy_p3, R.string.privacy_p4,
                R.string.privacy_p5, R.string.privacy_p6)) Text(stringResource(p))
        }
    }
}

/** Crash reports (M6): read, share, delete; nothing is sent automatically. */
@Composable
fun CrashReportsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var files by remember { mutableStateOf(app.nlg.core.settings.CrashReports.list(context)) }
    var shown by remember { mutableStateOf<java.io.File?>(null) }
    NlgPage(stringResource(app.nlg.core.settings.R.string.set_crash_list), onBack) { inner ->
    Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(NlgSpacing.L),
        verticalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
        if (files.isEmpty()) Text(stringResource(R.string.crash_none))
        for (f in files) {
            Text(f.name, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().clickable { shown = if (shown == f) null else f }.padding(vertical = NlgSpacing.XS))
            if (shown == f) {
                Text(f.readText(), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    // Without ClipData createChooser does not pass FLAG_GRANT_READ_URI_PERMISSION on to the chooser;
                    // it then cannot read the URI and shows no preview image (permission denial in the log).
                    send.clipData = android.content.ClipData.newRawUri(null, uri)
                    context.startActivity(android.content.Intent.createChooser(send, null)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text(stringResource(R.string.crash_share)) }
            }
        }
        OutlinedButton(enabled = files.isNotEmpty(), onClick = {
            app.nlg.core.settings.CrashReports.deleteAll(context)
            files = emptyList()
        }) { Text(stringResource(R.string.crash_delete_all)) }
    }
    }
}

/** Settings that only make sense with bokeh (the depth map serves only it). */
private val BOKEH_ONLY = setOf("saveDepth", "depthModel")
private val LOCATION_ONLY = setOf("location", "stripLocationOnShare")
