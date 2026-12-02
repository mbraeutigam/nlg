package app.nlg.core.lookui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.design.NlgShapes
import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.lookui.gen.ModuleStrings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.ModuleInfo
import app.nlg.core.presets.ParamArt
import app.nlg.core.presets.ParamInfo
import app.nlg.core.presets.ParamKind
import app.nlg.core.presets.gen.ModuleCatalog

/**
 * Controls of a standard module (`ui: standard`, Plan 4b, scope cut 3) as pure logic, testable without Compose. [params]
 * finds a control for its name; the default is the catalog, tests pass a toy catalog.
 */
internal object ModuleCardModel {
    /**
     * Controls that the card of [m] shows, in catalog order: for non-selectable modules the live controls (number),
     * for selectable ones the baked values with pack of the kinds number, choice and switch. Expert controls only with [expert].
     */
    fun visibleParams(m: ModuleInfo, expert: Boolean, params: (String) -> ParamInfo? = ModuleCatalog::param): List<ParamInfo> =
        m.params.mapNotNull(params).filter { p ->
            val shown = if (m.selectable) p.art == ParamArt.BAKED && p.packKey != null &&
                p.kind in setOf(ParamKind.NUMBER, ParamKind.ENUM, ParamKind.BOOL)
            else p.art == ParamArt.LIVE && p.kind == ParamKind.NUMBER
            shown && (expert || !p.expert)
        }

    /** Whether the card of [m] needs an "Experte" (expert) switch (at least one expert control shown). */
    fun hasExpert(m: ModuleInfo, params: (String) -> ParamInfo? = ModuleCatalog::param): Boolean =
        visibleParams(m, true, params).any { it.expert }

    /**
     * Sections of the card: controls without an object in a row form a section without a heading (null), controls of an
     * object ([ParamInfo.group]) stand together at the place of the first.
     */
    fun sections(ps: List<ParamInfo>): List<Pair<String?, List<ParamInfo>>> {
        val out = ArrayList<Pair<String?, MutableList<ParamInfo>>>()
        for (p in ps) {
            val g = p.group
            val target = if (g == null) out.lastOrNull()?.takeIf { it.first == null }
            else out.firstOrNull { it.first == g }
            if (target != null) target.second += p else out += g to mutableListOf(p)
        }
        return out
    }

    /**
     * Range of the slider from range. The generator requires range for every number shown (_check_standard_ui in
     * lab/nlglab/modules_schema.py); if it is missing anyway (only a faulty toy catalog), the card aborts.
     */
    fun range(p: ParamInfo): ClosedFloatingPointRange<Float> {
        val r = checkNotNull(p.range) { "Control ${p.name} of the standard card without range" }
        return r.start.toFloat()..r.endInclusive.toFloat()
    }

    /** Display format: decimal places according to the span, followed by the unit. */
    fun format(p: ParamInfo): String {
        val r = range(p)
        val span = r.endInclusive - r.start
        val f = when {
            span >= 100f -> "%.0f"
            span >= 10f -> "%.1f"
            else -> "%.2f"
        }
        return if (p.unit.isNullOrEmpty()) f else "$f ${p.unit!!.replace("%", "%%")}"
    }

    private fun defaultFloat(p: ParamInfo): Float = (p.default as? Number)?.toFloat() ?: 0f

    /**
     * Value of the live control in [s]; without an entry the default. The branch via extra is only for toy catalogs of the tests
     * (names outside the control table, `s[name]` returns null). A real control without legacy is in the
     * control table and goes via the generated get/with to extra; RecipeSettingsExtraTest covers that.
     */
    fun liveValue(p: ParamInfo, s: Viewfinder.FilmSettings): Float = s[p.name] ?: s.extra[p.name] ?: defaultFloat(p)

    /**
     * Change of the live control to [v] via [Viewfinder.FilmSettings.with]. The branch "name not in the table →
     * extra" serves only toy catalogs of the tests; the engine does not get such names. Real controls without legacy go
     * via the generated with to extra (covered by RecipeSettingsExtraTest).
     */
    fun withLive(p: ParamInfo, v: Float): (Viewfinder.FilmSettings) -> Viewfinder.FilmSettings = { s ->
        if (FilmSettingFields.indexOf(p.name) >= 0) s.with(p.name, v) else s.copy(extra = s.extra + (p.name to v))
    }

    /** Value of the baked value in [a] (key [ParamInfo.packKey]); without an entry the default. */
    fun moduleValue(p: ParamInfo, a: Adjustments): Any =
        p.packKey?.let { a.moduleValues[it] } ?: p.default ?: 0.0

    /** [a] with [v] for the baked value [p]: number as Double, choice as text, switch as Boolean. */
    fun withModuleValue(p: ParamInfo, v: Any, a: Adjustments): Adjustments {
        val key = p.packKey ?: return a
        val value: Any = when (p.kind) {
            ParamKind.NUMBER -> (v as Number).toDouble()
            ParamKind.ENUM -> v.toString()
            ParamKind.BOOL -> v as Boolean
            else -> v
        }
        return a.copy(moduleValues = a.moduleValues + (key to value))
    }

    /** Position of the choice [v] in [ParamInfo.choices]; unknown: the position of the default (otherwise 0). */
    fun choiceIndex(p: ParamInfo, v: Any): Int =
        p.choices.indexOf(v.toString()).takeIf { it >= 0 } ?: p.choices.indexOf(p.default?.toString()).coerceAtLeast(0)

    /** Choice at position [i]. */
    fun choiceAt(p: ParamInfo, i: Int): String = p.choices[i]
}

/** Pack keys of the values of selectable standard modules in the real catalog ("Effekte" (effects) tab). */
val catalogEffectKeys: Set<String> by lazy { standardEffectKeys(ModuleCatalog.MODULES, ModuleCatalog::param) }

/**
 * Pack keys of the values of selectable modules with `ui: standard` from [modules]: they belong to the "Effekte" (effects) tab (dot
 * on the tab, "Bereich zurücksetzen" (reset section)). Other keys in moduleValues (e.g. `dodge-burn.strokes` in the Photo tab)
 * do not belong to it.
 */
fun standardEffectKeys(modules: List<ModuleInfo>, params: (String) -> ParamInfo?): Set<String> =
    modules.filter { it.ui == "standard" && it.selectable }
        .flatMap { m -> m.params.mapNotNull { params(it)?.packKey } }.toSet()

/**
 * Do the blocks of the "Effekte" (effects) tab differ: selection ([Adjustments.modules]) or a value of the selectable
 * standard modules ([keys])? The caller compares aging itself. Shared by darkroom and factory.
 */
fun effectsDiffer(a: Adjustments, b: Adjustments, keys: Set<String> = catalogEffectKeys): Boolean =
    a.modules != b.modules || keys.any { a.moduleValues[it] != b.moduleValues[it] }

/**
 * Adjustments with the blocks of the "Effekte" (effects) tab from [base]: selection and the values of the selectable standard modules
 * ([keys]); all other values stay.
 */
fun Adjustments.withEffectsOf(base: Adjustments, keys: Set<String> = catalogEffectKeys): Adjustments =
    copy(modules = base.modules,
        moduleValues = moduleValues.filterKeys { it !in keys } + base.moduleValues.filterKeys { it in keys })

/** Short name of the control in the module (part after `<module>.`), for test tags. */
private fun ParamInfo.short(): String = name.removePrefix("$module.")

@Composable
private fun title(m: ModuleInfo): String = ModuleStrings.title(m.id)?.let { stringResource(it) } ?: m.id

@Composable
private fun label(p: ParamInfo): String = ModuleStrings.label(p.name)?.let { stringResource(it) } ?: p.name

/**
 * Standard cards of the non-selectable modules (`ui: standard`, tab "Bausteine" (blocks), Plan 4b, scope cut 4): one
 * card per module with its live controls; expert controls behind a switch of their own. [d]: values of the film (mark on the control).
 * Without modules it draws nothing.
 */
@Composable
fun ModuleCards(modules: List<ModuleInfo>, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit,
                params: (String) -> ParamInfo? = ModuleCatalog::param) {
    for (m in modules) key(m.id) {
        var expert by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(NlgShapes.M)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("modcard_${m.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardHeader(m, ModuleCardModel.hasExpert(m, params), expert) { expert = it }
            for ((group, ps) in ModuleCardModel.sections(ModuleCardModel.visibleParams(m, expert, params))) {
                group?.let { GroupHeading(m, it) }
                for (p in ps) {
                    val film = ModuleCardModel.liveValue(p, d)
                    ValueSlider(label(p), ModuleCardModel.liveValue(p, s), film, ModuleCardModel.range(p),
                        ModuleCardModel.format(p), onValue = { v -> edit.drag(ModuleCardModel.withLive(p, v)) },
                        onDone = edit.dragEnd, onReset = { edit.tap(ModuleCardModel.withLive(p, film)) },
                        modifier = Modifier.testTag("modcard_${m.id}_${p.short()}"))
                    Help(p)
                }
            }
        }
    }
}

/**
 * Selectable modules with a standard card (`ui: standard`, tab "Effekte" (effects), Plan 4b, scope cut 4): one
 * expandable group per module with on/off; when switched on it shows the module's baked values (Adjustments.moduleValues). The
 * module then appears with its ID without a variant in Adjustments.modules. Without modules it draws nothing.
 */
@Composable
fun SelectableModuleGroups(modules: List<ModuleInfo>, look: Look, onLook: (Look) -> Unit,
                           params: (String) -> ParamInfo? = ModuleCatalog::param) {
    if (modules.isEmpty()) return
    val open = remember { mutableStateMapOf<String, Boolean>() }
    for (m in modules) key(m.id) {
        val on = m.id in look.adjustments.modules
        var expert by remember { mutableStateOf(false) }
        EffectGroup(title(m), stringResource(if (on) R.string.module_card_on else R.string.module_card_off),
            open[m.id] == true, { open[m.id] = it }, modifier = Modifier.testTag("modcard_${m.id}")) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.module_card_on), color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = on, onCheckedChange = { v ->
                        val a = look.adjustments.withModule(if (v) m.id else null) { it == m.id }
                        onLook(look.copy(adjustments = a))
                    }, modifier = Modifier.testTag("modcard_${m.id}_on"))
                }
                if (on) {
                    if (ModuleCardModel.hasExpert(m, params)) ExpertSwitch(m, expert) { expert = it }
                    for ((group, ps) in ModuleCardModel.sections(ModuleCardModel.visibleParams(m, expert, params))) {
                        group?.let { GroupHeading(m, it) }
                        for (p in ps) key(p.name) { ModuleValueControl(m, p, look, onLook) }
                    }
                }
            }
        }
    }
}

/** Header of the card: title, with expert controls the switch "Experte" (expert). */
@Composable
private fun CardHeader(m: ModuleInfo, hasExpert: Boolean, expert: Boolean, onExpert: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title(m), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f))
        if (hasExpert) {
            Text(stringResource(R.string.factory_expert), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(8.dp))
            Switch(checked = expert, onCheckedChange = onExpert, modifier = Modifier.testTag("modcard_${m.id}_expert"))
        }
    }
}

/** Switch "Experte" (expert) alone (in the group of a selectable module). */
@Composable
private fun ExpertSwitch(m: ModuleInfo, expert: Boolean, onExpert: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.factory_expert), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Switch(checked = expert, onCheckedChange = onExpert, modifier = Modifier.testTag("modcard_${m.id}_expert"))
    }
}

/** Subheading of an object ([ParamInfo.group]); without a text the start of the path. */
@Composable
private fun GroupHeading(m: ModuleInfo, group: String) {
    Text(ModuleStrings.group(m.id, group)?.let { stringResource(it) } ?: group,
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 6.dp))
}

/** Help text below the control, if module.yaml has one. */
@Composable
private fun Help(p: ParamInfo) {
    ModuleStrings.help(p.name)?.let {
        Text(stringResource(it), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Control element of a baked value: number as a slider (applied only at the end of the drag, because every change rebakes),
 * choice as chips, switch as a Switch.
 */
@Composable
private fun ModuleValueControl(m: ModuleInfo, p: ParamInfo, look: Look, onLook: (Look) -> Unit) {
    val tag = "modcard_${m.id}_${p.short()}"
    val value = ModuleCardModel.moduleValue(p, look.adjustments)
    fun set(v: Any) = onLook(look.copy(adjustments = ModuleCardModel.withModuleValue(p, v, look.adjustments)))
    when (p.kind) {
        ParamKind.NUMBER -> {
            var dragging by remember { mutableStateOf<Float?>(null) }
            val film = (p.default as? Number)?.toFloat() ?: 0f
            ValueSlider(label(p), dragging ?: (value as? Number)?.toFloat() ?: film, film, ModuleCardModel.range(p),
                ModuleCardModel.format(p), onValue = { dragging = it },
                onDone = { dragging?.let { set(it) }; dragging = null }, onReset = { set(film) },
                modifier = Modifier.testTag(tag))
        }
        ParamKind.ENUM -> {
            Text(label(p), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            val current = ModuleCardModel.choiceIndex(p, value)
            Box(Modifier.testTag(tag)) {
                ChipLine {
                    p.choices.forEachIndexed { i, c ->
                        FilterChip(selected = i == current, onClick = { if (i != current) set(ModuleCardModel.choiceAt(p, i)) },
                            label = { Text(ModuleStrings.choice(p.name, c)?.let { stringResource(it) } ?: c) },
                            modifier = Modifier.testTag("${tag}_$c"))
                    }
                }
            }
        }
        ParamKind.BOOL -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label(p), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f))
            Switch(checked = value == true, onCheckedChange = { set(it) }, modifier = Modifier.testTag(tag))
        }
        else -> return
    }
    Help(p)
}
