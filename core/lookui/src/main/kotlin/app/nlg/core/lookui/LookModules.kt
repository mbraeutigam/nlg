package app.nlg.core.lookui

import app.nlg.core.design.asHeading
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.lookui.gen.ModuleOwnCards
import app.nlg.core.lookui.gen.ModuleStrings
import app.nlg.core.presets.gen.ModuleCatalog
import kotlin.math.roundToInt

/**
 * Start values when switching on the lateral CA, if the film has none of its own: span in ‰ of the corner radius,
 * share of the decentered element, achromat, gradient half 1st/3rd order (like the color films from the factory, docs/33 §3.1).
 */
private const val LATERAL_CA_START = 12f
private const val LATERAL_CA_CENTER_START = 0.03f
private const val LATERAL_CA_TYPE_START = 1f
private const val LATERAL_CA_PROFILE_START = 0.5f

/**
 * Tab "Bausteine" (blocks) (docs/33 §4.2, for everyone): switch off steps of the chain and the blocks from lens and
 * color crossover (N1). A switched-off step runs neither in the viewfinder nor in the photo (the engine does not record the pass
 * at all); the own preset remembers the state. [d]: values of the film.
 */
@Composable
fun ModuleControls(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, edit: SettingsEdit) {
    SectionTitle(stringResource(R.string.modules_chain))
    Text(stringResource(R.string.modules_chain_hint), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
    StepSwitch(stringResource(R.string.modules_halation), "halation", s.halation > 0f) { on ->
        edit.tap { it.copy(halation = if (on) d.halation.takeIf { v -> v > 0f } ?: 1f else 0f) }
    }
    // Bloom: scatter of the whole scene light, 100 % as on the look card
    LookSlider(stringResource(R.string.modules_bloom), s.bloom * 100f, d.bloom * 100f, 0f..200f, "%.0f %%", edit) { v ->
        { it.copy(bloom = v / 100f) }
    }
    // scatter only light above the threshold (0 % all light as above, 100 % only the highlights, but stronger)
    if (s.bloom > 0f) LookSlider(stringResource(R.string.modules_bloom_highlights), s.bloomHighlights * 100f,
        d.bloomHighlights * 100f, 0f..100f, "%.0f %%", edit) { v -> { it.copy(bloomHighlights = v / 100f) } }
    // Neutral bloom: light sources in the white of the scene instead of the color of the light (default: 100 %)
    if (s.bloom > 0f) LookSlider(stringResource(R.string.modules_bloom_neutral), s.bloomNeutral, d.bloomNeutral, 0f..1f,
        "%.0f %%", edit, display = 100f) { v -> { it.copy(bloomNeutral = v) } }
    // Tint of the light sources (docs/39 §21): strength, then hue; the brightness of the light sources stays
    if (s.bloom > 0f) LookSlider(stringResource(R.string.modules_bloom_tint), s.bloomTint, d.bloomTint, 0f..1f, "%.0f %%",
        edit, display = 100f) { v -> { it.copy(bloomTint = v) } }
    if (s.bloom > 0f && s.bloomTint > 0f) LookSlider(stringResource(R.string.modules_hue), s.bloomTintHue, d.bloomTintHue,
        0f..360f, "%.0f°", edit) { v -> { it.copy(bloomTintHue = v) } }
    StepSwitch(stringResource(R.string.modules_adjacency), "adjacency", s.adjacency > 0f) { on ->
        edit.tap { it.copy(adjacency = if (on) d.adjacency.takeIf { v -> v > 0f } ?: 1f else 0f) }
    }
    StepSwitch(stringResource(R.string.modules_grain), "grain", s.grain > 0f) { on ->
        edit.tap { it.copy(grain = if (on) d.grain.takeIf { v -> v > 0f } ?: 1f else 0f) }
    }

    SectionTitle(stringResource(R.string.modules_lens))
    // Lateral CA: switch as for the steps above; switched on with the value of the film or the start values
    StepSwitch(stringResource(R.string.modules_lateral_ca), "lateral_ca", s.lateralCa > 0f) { on ->
        edit.tap {
            if (on) it.copy(lateralCa = d.lateralCa.takeIf { v -> v > 0f } ?: LATERAL_CA_START,
                lateralCaCenter = if (d.lateralCa > 0f) d.lateralCaCenter else LATERAL_CA_CENTER_START,
                lateralCaType = if (d.lateralCa > 0f) d.lateralCaType else LATERAL_CA_TYPE_START,
                lateralCaProfile = if (d.lateralCa > 0f) d.lateralCaProfile else LATERAL_CA_PROFILE_START)
            else it.copy(lateralCa = 0f)
        }
    }
    if (s.lateralCa > 0f) LookSlider(stringResource(R.string.modules_lateral_ca_strength), s.lateralCa,
        d.lateralCa.takeIf { it > 0f } ?: LATERAL_CA_START, 0.5f..45f, "%.1f ‰", edit) { v -> { it.copy(lateralCa = v) } }
    if (s.lateralCa != 0f) {
        // Lens type: determines the color sequence of the fringes (singlet red/cyan and blue/yellow, achromat green/magenta,
        // apochromat only violet)
        val types = listOf(R.string.modules_lateral_ca_single, R.string.modules_lateral_ca_achromat,
            R.string.modules_lateral_ca_apochromat)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            types.forEachIndexed { i, label ->
                FilterChip(selected = s.lateralCaType.roundToInt() == i, onClick = { edit.tap { it.copy(lateralCaType = i.toFloat()) } },
                    label = { Text(stringResource(label)) }, modifier = Modifier.testTag("lateral_ca_type_$i"))
            }
        }
        // Gradient to the edge: at 0 % the offset grows with the image height (1st order), at 100 % with its third power
        LookSlider(stringResource(R.string.modules_lateral_ca_profile), s.lateralCaProfile * 100f,
            (if (d.lateralCa > 0f) d.lateralCaProfile else LATERAL_CA_PROFILE_START) * 100f, 0f..100f,
            "%.0f %%", edit) { v -> { it.copy(lateralCaProfile = v / 100f) } }
        // Decentered element: fixed offset across the whole image, as a share of the edge offset (0 % = centered lens)
        LookSlider(stringResource(R.string.modules_lateral_ca_center), s.lateralCaCenter * 100f,
            (if (d.lateralCa > 0f) d.lateralCaCenter else LATERAL_CA_CENTER_START) * 100f, 0f..100f,
            "%.0f %%", edit) { v -> { it.copy(lateralCaCenter = v / 100f) } }
    }
    LookSlider(stringResource(R.string.modules_vignette), s.vignetteEv, 0f, -1f..2f, "%+.1f EV", edit, centered = true) { v -> { it.copy(vignetteEv = v) } }
    if (s.vignetteEv != 0f) LookSlider(stringResource(R.string.modules_vignette_shape), s.vignetteShape, 0.5f, 0f..1f, "%.2f",
        edit) { v -> { it.copy(vignetteShape = v) } }
    LookSlider(stringResource(R.string.modules_fringe), s.fringe, 0f, 0f..3f, "%.0f %%", edit, display = 100f) { v -> { it.copy(fringe = v) } }
    if (s.fringe > 0f) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = s.fringeMode < 0.5f, onClick = { edit.tap { it.copy(fringeMode = 0f) } },
                label = { Text(stringResource(R.string.modules_fringe_highlights)) }, modifier = Modifier.testTag("fringe_highlights"))
            FilterChip(selected = s.fringeMode >= 0.5f, onClick = { edit.tap { it.copy(fringeMode = 1f) } },
                label = { Text(stringResource(R.string.modules_fringe_edges)) }, modifier = Modifier.testTag("fringe_edges"))
        }
        LookSlider(stringResource(R.string.modules_fringe_width), s.fringeWidthUm, 20f, 5f..80f, "%.0f µm", edit) { v ->
            { it.copy(fringeWidthUm = v) }
        }
        LookSlider(stringResource(R.string.modules_hue), s.fringeHue, 285f, 0f..360f, "%.0f°", edit) { v -> { it.copy(fringeHue = v) } }
        if (s.fringeMode < 0.5f) LookSlider(stringResource(R.string.modules_fringe_threshold), s.fringeThresholdEv, 2.5f, 0f..5f,
            "%+.1f EV", edit) { v -> { it.copy(fringeThresholdEv = v) } }
    }

    SectionTitle(stringResource(R.string.modules_crossover))
    SectionHint(stringResource(R.string.modules_crossover_hint))
    LookSlider(stringResource(R.string.modules_cross_shadows), s.crossShadow, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(crossShadow = v) } }
    if (s.crossShadow > 0f) LookSlider(stringResource(R.string.modules_hue), s.crossShadowHue, 120f, 0f..360f, "%.0f°", edit) { v ->
        { it.copy(crossShadowHue = v) }
    }
    LookSlider(stringResource(R.string.modules_cross_highlights), s.crossHigh, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(crossHigh = v) } }
    if (s.crossHigh > 0f) LookSlider(stringResource(R.string.modules_hue), s.crossHighHue, 300f, 0f..360f, "%.0f°", edit) { v ->
        { it.copy(crossHighHue = v) }
    }

    // Split toning: toning of the finished image, shadows and highlights separate, balance moves the boundary
    SectionTitle(stringResource(R.string.modules_split_toning))
    SectionHint(stringResource(R.string.modules_split_toning_hint))
    LookSlider(stringResource(R.string.modules_split_shadows), s.splitShadow, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(splitShadow = v) } }
    if (s.splitShadow > 0f) LookSlider(stringResource(R.string.modules_hue), s.splitShadowHue, 220f, 0f..360f, "%.0f°", edit) { v ->
        { it.copy(splitShadowHue = v) }
    }
    LookSlider(stringResource(R.string.modules_split_highlights), s.splitHigh, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(splitHigh = v) } }
    if (s.splitHigh > 0f) LookSlider(stringResource(R.string.modules_hue), s.splitHighHue, 45f, 0f..360f, "%.0f°", edit) { v ->
        { it.copy(splitHighHue = v) }
    }
    // Balance as a share of the shadows: 100 % (−2.5) … 50 % (0) … 0 % (+2.5)
    if (s.splitShadow > 0f || s.splitHigh > 0f) LookSlider(stringResource(R.string.modules_split_balance),
        LookSteps.shadowShare(s.splitBalance).toFloat(), 50f, 0f..100f, "%.0f %%", edit, centered = true) { v ->
        { it.copy(splitBalance = (50f - v) / 20f) }
    }

    // Wave N2: lab, print, aging
    SectionTitle(stringResource(R.string.modules_lab))
    // Registration offset: red to the right, blue downward by the same amount (docs/33 F2)
    LookSlider(stringResource(R.string.modules_misregister), s.misregRxUm, 0f, 0f..60f, "%.0f µm", edit) { v ->
        { it.copy(misregRxUm = v, misregRyUm = 0f, misregBxUm = 0f, misregByUm = v) }
    }
    LookSlider(stringResource(R.string.modules_fade), s.fade, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(fade = v) } }
    if (s.fade > 0f) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = s.fadeLight < 0.5f, onClick = { edit.tap { it.copy(fadeLight = 0f) } },
            label = { Text(stringResource(R.string.modules_fade_dark)) })
        FilterChip(selected = s.fadeLight >= 0.5f, onClick = { edit.tap { it.copy(fadeLight = 1f) } },
            label = { Text(stringResource(R.string.modules_fade_light)) })
    }
    LookSlider(stringResource(R.string.modules_yellowing), s.yellowing, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(yellowing = v) } }
    LookSlider(stringResource(R.string.modules_matte), s.matte, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(matte = v) } }
    LookSlider(stringResource(R.string.modules_paper_texture), s.paperTexture, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(paperTexture = v) } }
    if (s.paperTexture > 0f) {
        // Kind of paper (docs/50 §11 #48 to #50); the names come from the help text in module.yaml
        val papers = ModuleStrings.help("paper_texture.kind")?.let { SpecialEffects.kindNames(stringResource(it)) }.orEmpty()
        ChipLine {
            papers.forEachIndexed { i, label ->
                FilterChip(selected = (s["paper_texture.kind"] ?: 0f).roundToInt() == i,
                    onClick = { edit.tap { it.with("paper_texture.kind", i.toFloat()) } },
                    label = { Text(label) }, modifier = Modifier.testTag("paper_texture_kind_$i"))
            }
        }
        LookSlider(stringResource(R.string.modules_texture_size), s.textureUm, 80f, 20f..300f, "%.0f µm", edit) { v ->
            { it.copy(textureUm = v) }
        }
    }
    LookSlider(stringResource(R.string.modules_dust), s.dust, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(dust = v) } }
    if (s.dust > 0f) LookSlider(stringResource(R.string.modules_dust_size), s.dustUm, 40f, 10f..200f, "%.0f µm", edit) { v ->
        { it.copy(dustUm = v) }
    }
    LookSlider(stringResource(R.string.modules_scratches), s.scratches, 0f, 0f..1f, "%.0f %%", edit, display = 100f) { v -> { it.copy(scratches = v) } }
    // Silver mirroring of aged prints (docs/50 F4): control of aging without its own field in the settings
    LookSlider(stringResource(R.string.modules_silvering), s["aging.silvering"] ?: 0f, d["aging.silvering"] ?: 0f, 0f..1f, "%.0f %%",
        edit, display = 100f) { v -> { it.with("aging.silvering", v) } }
    // Standard cards of the non-selectable modules with ui: standard (Plan 4b, scope cut 4); none today
    ModuleCards(ModuleCatalog.MODULES.filter { it.ui == "standard" && !it.selectable }, s, d, edit)
    // Own cards of the non-selectable modules with a ui/ folder (Plan 5b, task 7); none today
    ModuleOwnCards.Tune(s, d, edit)
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 8.dp).asHeading())
}

/** Short explanatory sentence under a section heading. */
@Composable
private fun SectionHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** Step of the chain with a switch; off = "spart Rechenzeit" (saves computing time). */
@Composable
private fun StepSwitch(label: String, key: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            if (!on) Text(stringResource(R.string.modules_saves_time), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = on, onCheckedChange = onChange, modifier = Modifier.testTag("module_$key"))
    }
}

/** Same controls (with a small tolerance so that rounding when baking does not count as a change). */
fun sameLookSettings(a: Viewfinder.FilmSettings?, b: Viewfinder.FilmSettings?): Boolean {
    if (a == null || b == null) return a == b
    fun eq(x: Float, y: Float) = kotlin.math.abs(x - y) < 1e-3f
    return eq(a.ev, b.ev) && eq(a.push, b.push) && eq(a.contrast, b.contrast) && eq(a.grain, b.grain) &&
        eq(a.shadows, b.shadows) && eq(a.halation, b.halation) && eq(a.adjacency, b.adjacency) &&
        eq(a.brightnessEv, b.brightnessEv) && eq(a.strength, b.strength) && RecipeSettings.modules(a) == RecipeSettings.modules(b) &&
        a.filtrationCc.zip(b.filtrationCc).all { (x, y) -> eq(x, y) } && a.printerPoints.zip(b.printerPoints).all { (x, y) -> eq(x, y) }
}

/** Do the blocks (lens, color crossover, lab, steps of the chain) differ from each other? Highlights belong to the fine tuning. */
fun modulesDiffer(a: Viewfinder.FilmSettings, b: Viewfinder.FilmSettings): Boolean =
    RecipeSettings.modules(a.copy(highlights = b.highlights)) != RecipeSettings.modules(b) || a.halation != b.halation || a.adjacency != b.adjacency || a.grain != b.grain

/** Values of the blocks to the state of [base] (for "Bereich zurücksetzen" (reset section) and the comparison of the tabs). */
fun Viewfinder.FilmSettings.withModulesOf(base: Viewfinder.FilmSettings): Viewfinder.FilmSettings =
    RecipeSettings.withModules(this, RecipeSettings.modules(base)).copy(halation = base.halation, adjacency = base.adjacency, grain = base.grain,
        highlights = highlights)  // highlights are in the fine tuning next to shadows
