package app.nlg.core.lookui

import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
import android.graphics.Bitmap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import app.nlg.core.design.NlgShapes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.nlg.core.engine.with
import app.nlg.core.engine.get
import app.nlg.core.presets.gen.ModuleCatalog
import app.nlg.core.lookui.gen.ModuleStrings
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.OutputKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import app.nlg.core.design.R as DesignR
import app.nlg.core.media.R as MediaR

/*
 * Design of the look card (docs/34 §4.1, §7): pictorial instead of a list. Film as a row of small film strips, every step
 * as a bead that shows what it does (grays, color temperature, grain, halation); the selected bead jumps with a
 * spring, plus a light haptic tick. One can tap or drag a finger over the string. The colors of the
 * UI come from the system (Material You); only the beads show fixed image colors because they demonstrate the image.
 */

/** Spring for everything that jumps. */
private val Bouncy = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)

/**
 * The look card. [film]: selected film; [s] the values, [d] those of the film (reference for 0 and "Normal"); [kind] kind of the
 * output. [onFilm] selects a film, [onSpeed] another speed of the same family, [onSettings] new values, [onCharacter] a
 * character. [onPro]: hint "… gibt es im Pro-Modus ›" (… is available in pro mode ›) at the end; null = without. [filmPreview]: delivers the photo in the respective
 * film for the tiles; null = without preview. [effects]: the effect recipes (docs/51); null = without the row.
 */
@Composable
fun LookCard(library: FilmLibrary, film: String?, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind,
             aging: String?, onFilm: (String) -> Unit, onSpeed: (String) -> Unit, onSettings: (Viewfinder.FilmSettings) -> Unit,
             onCharacter: (Character) -> Unit, onPro: (() -> Unit)?, modifier: Modifier = Modifier,
             filmPreview: (suspend (String) -> Bitmap?)? = null, effects: EffectPick? = null) {
    Column(modifier.fillMaxWidth().testTag("simple_card"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // --- Film ---
        Section(stringResource(R.string.look_section_film), "film", { drawFilmIcon(it) },
            changed = LookSteps.filmChanged(s, d)) {
            val films = library.carouselFilms
            val current = film?.let { library.carouselFilmFor(it) }
            val name = current?.family ?: "–"
            RowHeader(LookRow.FILM, stringResource(R.string.look_film), name)
            // Selected film visible: scroll to the tile on opening and after a change (one tile before it stays visible)
            val filmList = androidx.compose.foundation.lazy.rememberLazyListState()
            val chosen = films.indexOfFirst { it.id == current?.id }
            androidx.compose.runtime.LaunchedEffect(chosen) { if (chosen >= 0) filmList.animateScrollToItem((chosen - 1).coerceAtLeast(0)) }
            androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), state = filmList,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(films.size) { k ->
                    val f = films[k]
                    FilmTile(f.family, f.id, f.type == "bw", f.id == current?.id, "simple_film_${f.id}", filmPreview) { onFilm(f.id) }
                }
            }
            if (film != null) {
                val members = library.familyOf(library.variantBase(film)?.id ?: film)
                if (members.size > 1) {
                    fun speed(m: FilmLibrary.Film) = m.speed?.toString() ?: m.name
                    val i = members.indexOfFirst { it.id == film }
                    RowHeader(LookRow.SPEED, stringResource(R.string.look_speed), members.getOrNull(i)?.let(::speed) ?: "–")
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        members.forEachIndexed { k, m ->
                            SpeedPill(speed(m), k == i, "simple_speed_${m.id}", Modifier.weight(1f)) { onSpeed(m.id) }
                        }
                    }
                }
            }
            val st = LookSteps.STRENGTH
            val disc = MaterialTheme.colorScheme.surfaceContainerHighest
            StepRow(LookRow.STRENGTH, stringResource(R.string.look_strength), st.map(LookSteps::percent),
                LookSteps.nearest(st, s.strength), neutral = 3, swatch = { k, c -> drawStrength(k, st.size, c, disc) }) {
                onSettings(s.copy(strength = st[it]))
            }
            val pu = LookSteps.PUSH
            StepRow(LookRow.PUSH, stringResource(R.string.look_push), pu.map { pushLabel(it) },
                LookSteps.nearest(pu, s.push), neutral = pu.indexOf(0f), swatch = { k, _ -> drawPush(k, pu.size) }) {
                onSettings(s.copy(push = pu[it]))
            }
        }

        // --- Tone ---
        Section(stringResource(R.string.look_section_tone), "tone", { drawSunIcon(it) }, changed = LookSteps.toneChanged(s, d, kind)) {
            val b = LookSteps.BRIGHTNESS
            StepRow(LookRow.BRIGHTNESS, stringResource(R.string.look_brightness), b.indices.map(LookSteps::brightness),
                LookSteps.brightnessIndex(s, d), neutral = b.size / 2, tag = "exposure",
                swatch = { k, _ -> drawGray(k, b.size) }) { onSettings(LookSteps.withBrightness(s, d, it)) }
            // Pre-exposure (docs/50 F2): share of the flash, its exposure only while it is on
            if (SpecialEffects.PREFLASH.size == 2) {
                val (amount, ev) = SpecialEffects.PREFLASH
                ModuleSlider(amount, s, onSettings, title = ModuleStrings.title("preflash"), format = "%.0f %%", display = 100f)
                if ((s[amount] ?: 0f) > 0f) ModuleSlider(ev, s, onSettings)
            }
            val ct = LookSteps.CONTRAST
            StepRow(LookRow.CONTRAST, stringResource(MediaR.string.look_contrast), ct.indices.map { LookSteps.signed(it, ct) },
                LookSteps.contrastIndex(s, d), neutral = ct.size / 2, swatch = { k, _ -> drawContrast(k, ct.size) }) {
                onSettings(LookSteps.withContrast(s, d, it))
            }
            val hl = LookSteps.HIGHLIGHTS
            StepRow(LookRow.HIGHLIGHTS, stringResource(R.string.look_highlights), hl.indices.map { LookSteps.signed(it, hl) },
                LookSteps.highlightsIndex(s, d), neutral = hl.size / 2, swatch = { k, _ -> drawHighlights(k, hl.size) }) {
                onSettings(LookSteps.withHighlights(s, d, it))
            }
            val sh = LookSteps.SHADOWS
            StepRow(LookRow.SHADOWS, stringResource(MediaR.string.look_shadows), sh.indices.map { LookSteps.signed(it, sh) },
                LookSteps.shadowsIndex(s, d), neutral = sh.size / 2, swatch = { k, _ -> drawShadows(k, sh.size) }) {
                onSettings(LookSteps.withShadows(s, d, it))
            }
            if (Warmth.available(kind)) {
                val w = LookSteps.WARMTH
                StepRow(LookRow.WARMTH, stringResource(R.string.look_warmth), w.indices.map { LookSteps.signed(it, w) },
                    LookSteps.nearest(w, Warmth.of(s, d, kind)), neutral = w.size / 2,
                    ends = stringResource(R.string.look_cooler) to stringResource(R.string.look_warmer),
                    swatch = { k, _ -> drawWarmth(k, w.size) }) { onSettings(Warmth.with(s, d, kind, w[it])) }
            }
            // Split toning: color of the shadows and of the highlights, balance between the two
            val toneLo = ToneColor.of(s.splitShadow, s.splitShadowHue)
            val toneHi = ToneColor.of(s.splitHigh, s.splitHighHue)
            ColorRow(LookRow.TONE_SHADOWS, stringResource(R.string.look_tone_shadows), toneLo) {
                onSettings(LookSteps.withToneShadows(s, it))
            }
            ColorRow(LookRow.TONE_HIGHLIGHTS, stringResource(R.string.look_tone_highlights), toneHi) {
                onSettings(LookSteps.withToneHighlights(s, it))
            }
            val tb = LookSteps.TONE_BALANCE
            // Balance only if a toning is chosen (without a color it has no effect), like in pro
            if (toneLo != ToneColor.OFF || toneHi != ToneColor.OFF) StepRow(LookRow.TONE_BALANCE, stringResource(R.string.look_tone_balance),
                tb.map { LookSteps.shadowShare(it).let { lo -> "$lo/${100 - lo}" } },
                LookSteps.nearest(tb, s.splitBalance), neutral = tb.size / 2,
                ends = stringResource(R.string.look_tone_more_shadows) to stringResource(R.string.look_tone_more_highlights),
                swatch = { k, _ -> drawToneBalance(k, tb.size, toneLo, toneHi) }) {
                onSettings(s.copy(splitBalance = tb[it]))
            }
        }

        // --- Effects ---
        Section(stringResource(R.string.look_section_effects), "effects", { drawSparkIcon(it) },
            changed = LookSteps.effectsChanged(s, d, aging) ||
                effects != null && shownEffects(effects.look, s, d, effects.label) != null) {
            effects?.let { EffectTiles(library, it, s, d, library.isMono(film, kind)) }
            val levels = listOf(R.string.darkroom_level_off, R.string.darkroom_level_low, R.string.darkroom_level_normal,
                R.string.darkroom_level_more, R.string.darkroom_level_strong).map { stringResource(it) }
            StepRow(LookRow.GRAIN, stringResource(MediaR.string.look_grain), levels,
                LookSteps.nearest(LookSteps.GRAIN, s.grain), neutral = 2, swatch = { k, _ -> drawGrain(k) }) {
                onSettings(s.copy(grain = LookSteps.GRAIN[it]))
            }
            StepRow(LookRow.GLOW, stringResource(R.string.look_glow), levels,
                LookSteps.nearest(LookSteps.GLOW, s.halation), neutral = 2, swatch = { k, _ -> drawGlow(k) }) {
                onSettings(s.copy(halation = LookSteps.GLOW[it]))
            }
            val bl = LookSteps.BLOOM
            StepRow(LookRow.BLOOM, stringResource(R.string.look_bloom), bl.map(LookSteps::percent),
                LookSteps.nearest(bl, s.bloom), neutral = 0, swatch = { k, _ -> drawBloom(bl[k]) }) {
                onSettings(s.copy(bloom = bl[it]))
            }
            // Color of the light sources, only with bloom switched on (without bloom it has no effect), like in pro
            if (s.bloom > 0f) BloomColorRow(stringResource(R.string.look_bloom_tint), BloomColor.of(s)) {
                onSettings(LookSteps.withBloomColor(s, it))
            }
            val vg = LookSteps.VIGNETTE
            val vgLabels = listOf(R.string.look_vignette_lighter, R.string.darkroom_level_off, R.string.look_vignette_light,
                R.string.look_vignette_medium, R.string.look_vignette_strong).map { stringResource(it) }
            StepRow(LookRow.VIGNETTE, stringResource(R.string.look_vignette), vgLabels,
                LookSteps.nearest(vg, s.vignetteEv), neutral = vg.indexOf(0f), swatch = { k, _ -> drawVignette(vg[k]) }) {
                onSettings(s.copy(vignetteEv = vg[it]))
            }
            StepRow(LookRow.SHARPNESS, stringResource(R.string.look_sharpness), levels,
                LookSteps.nearest(LookSteps.SHARPNESS, s.adjacency), neutral = 2, swatch = { k, _ -> drawSharpness(k) }) {
                onSettings(s.copy(adjacency = LookSteps.SHARPNESS[it]))
            }
            val now = Character.of(aging, s.matte)
            RowHeader(LookRow.CHARACTER, stringResource(R.string.look_character), now?.let { stringResource(it.label) } ?: "–")
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (c in Character.entries) {
                    CharacterTile(c, c == now, Modifier.weight(1f)) { onCharacter(c) }
                }
            }
        }

        // --- Special effects: optical and process modules, each switched on by a checkbox ---
        if (SpecialEffects.ALL.isNotEmpty()) Section(stringResource(R.string.look_section_special), "special",
            { drawSparkIcon(it) }, changed = SpecialEffects.changed(s, d)) {
            val mono = library.isMono(film, kind)
            var group: EffectGroup? = null
            for (e in SpecialEffects.ALL.filter { !it.isChoice }) {
                if (e.group != group) {
                    group = e.group
                    SpecialGroupTitle(stringResource(e.group.label), e.group.name.lowercase())
                }
                SpecialEffectRow(e, s, onSettings, locked = e.monoOnly && !mono && !e.isOn(s))
            }
        }

        if (onPro != null) {
            OutlinedButton(onClick = onPro, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("look_more_in_pro"),
                shape = NlgShapes.Full) {
                Text(stringResource(DesignR.string.mode_more_in_pro), textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * Section as a tinted card with a round icon in the title; tapping the title collapses and expands it. Initially all
 * sections are open ([initiallyOpen]); [tag] keeps the remembered state apart per section. When collapsed
 * the title shows "geändert" (changed) with [changed], also for TalkBack.
 */
@Composable
private fun Section(title: String, tag: String, icon: DrawScope.(Color) -> Unit, initiallyOpen: Boolean = true,
                    changed: Boolean = false, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var open by androidx.compose.runtime.saveable.rememberSaveable(tag) { androidx.compose.runtime.mutableStateOf(initiallyOpen) }
    val turn by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    val changedLabel = stringResource(R.string.look_section_changed)
    val showChanged = changed && !open
    val openState = stringResource(if (open) R.string.look_section_expanded else R.string.look_section_collapsed)
    val state = if (showChanged) "$openState, $changedLabel" else openState
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(cs.surfaceContainerHigh)
        .padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(NlgShapes.L).clickable { open = !open }
            .semantics { heading(); stateDescription = state }.testTag("look_section_$tag").padding(bottom = 4.dp)) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(18.dp)) { icon(cs.onPrimaryContainer) }
            }
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f))
            if (showChanged) Text(changedLabel, style = MaterialTheme.typography.labelMedium, color = cs.primary, maxLines = 1,
                modifier = Modifier.padding(horizontal = 8.dp).clearAndSetSemantics {}.testTag("look_section_changed_$tag"))
            Canvas(Modifier.size(20.dp).rotate(turn)) { drawChevron(cs.onSurfaceVariant) }
        }
        androidx.compose.animation.AnimatedVisibility(open) { Column { content() } }
    }
}

/** Arrow down (open); rotated to the right (closed). */
private fun DrawScope.drawChevron(color: Color) {
    val s = size.minDimension
    drawLine(color, Offset(s * 0.25f, s * 0.4f), Offset(s * 0.5f, s * 0.65f), strokeWidth = s * 0.1f, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.5f, s * 0.65f), Offset(s * 0.75f, s * 0.4f), strokeWidth = s * 0.1f, cap = StrokeCap.Round)
}

/** Label on the left, value on the right; the value rolls up or down on a change. */
@Composable
private fun RowHeader(r: LookRow, label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    val described = stringResource(R.string.look_row_description, label, value)
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(top = 8.dp)
        .semantics(mergeDescendants = true) { contentDescription = described }.testTag("simple_row_${r.key}"),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
        AnimatedContent(value, transitionSpec = {
            (slideInVertically(tween(200)) { it / 2 } + fadeIn(tween(200))) togetherWith
                (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(200)))
        }, label = "value") { v ->
            Text(v, style = MaterialTheme.typography.titleMedium, color = cs.primary, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * Steps as a string of beads: every bead shows its effect ([swatch]), the path from the neutral step to the selected one is
 * colored. Tapping or dragging selects. Test tags `simple_<tag>_<i>`.
 */
@Composable
private fun StepRow(r: LookRow, label: String, values: List<String>, selected: Int, neutral: Int, tag: String = r.key,
                    ends: Pair<String, String>? = null, swatch: DrawScope.(Int, Color) -> Unit, onPick: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(selected)
    val pick by rememberUpdatedState { i: Int ->
        if (i != current) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onPick(i)
        }
    }
    RowHeader(r, label, values.getOrElse(selected) { "–" })
    val n = values.size
    val descriptions = values.map { stringResource(R.string.look_row_description, label, it) }
    // Beads shrink with many steps so that they do not overlap (36 dp at most, a small gap between them)
    fun beadFor(width: Dp): Dp = minOf(36.dp, width / n - 2.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).pointerInput(n) {
        detectHorizontalDragGestures { change, _ ->
            val bead = beadFor(size.width.toDp()).toPx()
            val step = (size.width - bead) / (n - 1)
            val i = ((change.position.x - bead / 2) / step).roundToInt().coerceIn(0, n - 1)
            pick(i)
        }
    }) {
        val bead = beadFor(maxWidth)
        val gap = (maxWidth - bead) / (n - 1)
        val pos by animateDpAsState(gap * selected, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow), label = "pos")
        // String and colored path from "0" to the choice
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height / 2
            val r0 = bead.toPx() / 2
            drawLine(cs.outlineVariant, Offset(r0, y), Offset(size.width - r0, y), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
            val from = r0 + gap.toPx() * neutral
            val to = r0 + pos.toPx()
            drawLine(cs.primary, Offset(from, y), Offset(to, y), strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
        }
        // Glowing halo behind the selected bead, follows with the spring
        Box(Modifier.offset(x = pos - 6.dp).align(Alignment.CenterStart).size(bead + 12.dp).clip(CircleShape)
            .background(cs.primary.copy(alpha = 0.22f)))
        for (i in 0 until n) {
            val on = i == selected
            val scale by animateFloatAsState(if (on) 1.18f else 1f, Bouncy, label = "bead")
            val description = descriptions[i]
            Box(Modifier.offset(x = gap * i).align(Alignment.CenterStart).size(bead).scale(scale).clip(CircleShape)
                .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outline.copy(alpha = 0.5f), CircleShape)
                .clickable { pick(i) }
                .semantics { contentDescription = description; this.selected = on; role = Role.RadioButton }
                .testTag("simple_${tag}_$i")) {
                Canvas(Modifier.fillMaxSize()) { swatch(i, cs.primary) }
            }
        }
    }
    ends?.let { (lo, hi) ->
        Row(Modifier.fillMaxWidth()) {
            Text(lo, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(hi, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
        }
    }
}

/** Color choice as a row of round fields (Aus (off) and the colors from [ToneColor]). Test tags `simple_<key>_<farbe>`. */
@Composable
private fun ColorRow(r: LookRow, label: String, selected: ToneColor, onPick: (ToneColor) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    RowHeader(r, label, stringResource(selected.label))
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        for (c in ToneColor.entries) {
            val on = c == selected
            val scale by animateFloatAsState(if (on) 1.18f else 1f, Bouncy, label = "tone")
            val description = stringResource(R.string.look_row_description, label, stringResource(c.label))
            // Touch target: one eighth of the row, 48 dp tall; visible a circle of 32 dp
            Box(Modifier.weight(1f).height(48.dp).clip(NlgShapes.M)
                .clickable {
                    if (!on) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onPick(c)
                    }
                }
                .semantics { contentDescription = description; this.selected = on; role = Role.RadioButton }
                .testTag("simple_${r.key}_${c.name.lowercase()}"), contentAlignment = Alignment.Center) {
                Box(Modifier.size(32.dp).scale(scale).clip(CircleShape)
                    .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outline.copy(alpha = 0.5f), CircleShape)) {
                    Canvas(Modifier.fillMaxSize()) { drawTone(c, cs.surfaceContainerHighest, cs.onSurfaceVariant) }
                }
            }
        }
    }
}

/**
 * Bloom color as a row of round fields ([BloomColor]): natural as a color wheel, white, then the colors of the tint.
 * Test tags `simple_bloom_tint_<farbe>`.
 */
@Composable
private fun BloomColorRow(label: String, selected: BloomColor, onPick: (BloomColor) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val r = LookRow.BLOOM_TINT
    RowHeader(r, label, stringResource(selected.label))
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        for (c in BloomColor.entries) {
            val on = c == selected
            val scale by animateFloatAsState(if (on) 1.18f else 1f, Bouncy, label = "bloom")
            val description = stringResource(R.string.look_row_description, label, stringResource(c.label))
            // Touch target: one ninth of the row, 48 dp tall; visible a circle of 28 dp
            Box(Modifier.weight(1f).height(48.dp).clip(NlgShapes.M)
                .clickable {
                    if (!on) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onPick(c)
                    }
                }
                .semantics { contentDescription = description; this.selected = on; role = Role.RadioButton }
                .testTag("simple_${r.key}_${c.name.lowercase()}"), contentAlignment = Alignment.Center) {
                Box(Modifier.size(28.dp).scale(scale).clip(CircleShape)
                    .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outline.copy(alpha = 0.5f), CircleShape)) {
                    Canvas(Modifier.fillMaxSize()) {
                        when (c) {
                            BloomColor.NATURAL -> drawCircle(Brush.sweepGradient(Motif.BLOOM_NATURAL))
                            BloomColor.WHITE -> drawCircle(Motif.BLOOM_WHITE)
                            else -> drawCircle(Color.hsv(c.hue!!, 0.5f, 0.92f))
                        }
                    }
                }
            }
        }
    }
}

/** Color of a toning field as in the engine: half-saturated hue; Aus (off) as a gray field with a slash. */
private fun toneSwatch(c: ToneColor): Color? = c.hue?.let { Color.hsv(it, 0.5f, 0.92f) }

private fun DrawScope.drawTone(c: ToneColor, offDisc: Color, offStroke: Color) {
    val col = toneSwatch(c)
    if (col != null) {
        drawCircle(col)
    } else {  // "Aus" (off) is a state of the UI, not an image color: colors from the color scheme
        drawCircle(offDisc)
        drawLine(offStroke, Offset(size.width * 0.25f, size.height * 0.75f), Offset(size.width * 0.75f, size.height * 0.25f),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

/** Balance: shadow color on the left, highlight color on the right; the boundary moves with the share of the shadows. */
private fun DrawScope.drawToneBalance(k: Int, n: Int, lo: ToneColor, hi: ToneColor) {
    val dark = toneSwatch(lo) ?: Motif.SHADOW
    val light = toneSwatch(hi) ?: Motif.NEUTRAL
    val share = LookSteps.shadowShare(LookSteps.TONE_BALANCE[k]) / 100f
    drawRect(light)
    drawRect(dark, size = Size(size.width * share, size.height))
}

/** Tile of a film: a piece of film strip with perforation, colored or gray, the name below. With [preview] the tile shows the photo in the film, without an image the icon remains. */
@Composable
private fun FilmTile(label: String, id: String, bw: Boolean, selected: Boolean, tag: String,
                     preview: (suspend (String) -> Bitmap?)?, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val image by produceState<ImageBitmap?>(null, id, preview) { value = preview?.invoke(id)?.asImageBitmap() }
    val imageAlpha by animateFloatAsState(if (image != null) 1f else 0f, label = "filmPreview")
    val scale by animateFloatAsState(if (selected) 1.08f else 1f, Bouncy, label = "film")
    val lift by animateDpAsState(if (selected) (-4).dp else 0.dp, label = "lift")
    // Width grows with the name (large font): no wrap in the middle of a word
    Column(Modifier.widthIn(min = 80.dp).offset(y = lift).scale(scale).clip(NlgShapes.L)
        .clickable(onClick = onClick).semantics { this.selected = selected; role = Role.RadioButton }.testTag(tag)
        .padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp, 84.dp).clip(NlgShapes.M)
            .border(if (selected) 3.dp else 0.dp, if (selected) cs.primary else Color.Transparent, NlgShapes.M)) {
            Canvas(Modifier.fillMaxSize()) { drawFilmStrip(id, bw) }
            image?.let {
                Image(it, null, Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 13.dp).clip(NlgShapes.S)
                    .testTag("film_preview_$id"), contentScale = ContentScale.Crop, alpha = imageAlpha)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
            textAlign = TextAlign.Center, color = if (selected) cs.primary else cs.onSurface,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
    }
}

/** Speed as a large number in a pill. */
@Composable
private fun SpeedPill(text: String, selected: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (selected) 1.06f else 1f, Bouncy, label = "speed")
    Box(modifier.heightIn(min = 48.dp).scale(scale).clip(NlgShapes.Full)
        .background(if (selected) cs.primary else cs.surfaceContainerHighest).clickable(onClick = onClick)
        .semantics { this.selected = selected; role = Role.RadioButton }.testTag(tag),
        contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
            color = if (selected) cs.onPrimary else cs.onSurface)
    }
}

/** Character as a small image: fresh landscape, faded with scratches, or with a light leak at the edge. */
@Composable
private fun CharacterTile(c: Character, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (selected) 1.06f else 1f, Bouncy, label = "character")
    Column(modifier.scale(scale).clip(NlgShapes.L).clickable(onClick = onClick)
        .semantics { this.selected = selected; role = Role.RadioButton }
        .testTag("simple_character_${c.name.lowercase()}"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(76.dp).clip(NlgShapes.L)
            .border(if (selected) 3.dp else 0.dp, if (selected) cs.primary else Color.Transparent, NlgShapes.L)) {
            Canvas(Modifier.fillMaxSize()) { drawCharacter(c) }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(c.label), style = MaterialTheme.typography.labelLarge,
            color = if (selected) cs.primary else cs.onSurface, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
    }
}

// --- Images of the beads and tiles ---------------------------------------------------------------------------------

/**
 * Fixed colors of the little images: they show image content and film (grays, light, grain, halation, sky, hills,
 * film strip) and therefore stay the same in dark mode. Surfaces, outlines and text of the UI come from
 * `MaterialTheme.colorScheme`.
 */
private object Motif {
    val NEUTRAL = Color(0xFFEDEAE4)
    val LIGHT = Color(0xFFF4F1EA)
    val SHADOW = Color(0xFF3A3835)
    val PALE_GRAY = Color(0xFFD9D6D0)
    val DARK_GRAY = Color(0xFF55524D)
    val WARMTH_COOL = Color(0xFF6FA8DC)
    val WARMTH_WARM = Color(0xFFF2994A)
    val GRAIN_BASE = Color(0xFF9E9A93)
    val GLOW_NIGHT = Color(0xFF26201C)
    val GLOW_HALO = Color(0xFFFF5A36)
    val GLOW_LIGHT = Color(0xFFFFF4E0)
    val PUSH_GRAIN_DARK = Color(0xFF6E6A64)
    val PUSH_GRAIN_LIGHT = Color(0xFFE8E4DC)
    val VIGNETTE_MID = Color(0xFFC4BFB7)
    val VIGNETTE_EDGE = Color(0xFF141519)
    val BLOOM_NIGHT = Color(0xFF1E1F24)
    val BLOOM_WHITE = Color(0xFFF7F5F0)
    val BLOOM_NATURAL = listOf(Color(0xFFE8A0A0), Color(0xFFE8DFA0), Color(0xFFA0E8B0), Color(0xFFA0C8E8), Color(0xFFD0A0E8),
        Color(0xFFE8A0A0))
    val FILM_BASE = Color(0xFF2B2622)
    val FILM_PERFORATION = Color(0xFFF4EFE6)
    val SKY_FRESH = listOf(Color(0xFF7EC8F2), Color(0xFFE6F4FB))
    val SKY_AGED = listOf(Color(0xFFC9B48E), Color(0xFFEDE0C4))
    val SKY_MATTE = listOf(Color(0xFF9FC3D6), Color(0xFFE3ECF0))
    val SUN = Color(0xFFFFE07A)
    val SUN_AGED = Color(0xFFF5E6C2)
    val HILL = Color(0xFF5FA36A)
    val HILL_AGED = Color(0xFF8F8566)
    val HILL_MATTE = Color(0xFF7FA085)
    val DUST = Color(0xFF3A3020)
    val MATTE_VEIL = Color(0xFF8C8C8C)
}

/** Strength: disc in the surface color [disc] (follows light/dark), on it a growing circle in [primary]. */
private fun DrawScope.drawStrength(k: Int, n: Int, primary: Color, disc: Color) {
    drawCircle(disc)
    drawCircle(primary, size.minDimension / 2 * (0.25f + 0.75f * (k + 1) / n))
}

private fun DrawScope.drawGray(k: Int, n: Int) {
    val v = 0.15f + 0.8f * k / (n - 1)
    drawCircle(Color(v, v, v))
}

private fun DrawScope.drawContrast(k: Int, n: Int) {
    val amount = 0.15f + 0.85f * k / (n - 1)
    val dark = 0.5f - 0.45f * amount
    val light = 0.5f + 0.45f * amount
    drawCircle(Color(light, light, light))
    drawArc(Color(dark, dark, dark), 90f, 180f, true)
}

private fun DrawScope.drawHighlights(k: Int, n: Int) {
    // at the top the highlights: from muted light gray (more detail) to pure white
    val light = 0.7f + 0.3f * k / (n - 1)
    drawCircle(Color(0.25f, 0.25f, 0.25f))
    drawArc(Color(light, light, light), 180f, 180f, true)
}

private fun DrawScope.drawShadows(k: Int, n: Int) {
    // at the bottom the black point: from deep black to a lifted, milky gray
    val black = 0.0f + 0.6f * k / (n - 1)
    drawCircle(Color(0.92f, 0.92f, 0.92f))
    drawArc(Color(black, black, black), 0f, 180f, true)
}

private fun DrawScope.drawWarmth(k: Int, n: Int) {
    val t = k / (n - 1f)
    val cool = Motif.WARMTH_COOL
    val neutral = Motif.NEUTRAL
    val warm = Motif.WARMTH_WARM
    drawCircle(if (t < 0.5f) lerp(cool, neutral, t * 2) else lerp(neutral, warm, (t - 0.5f) * 2))
}

private fun DrawScope.drawGrain(k: Int) {
    drawCircle(Motif.GRAIN_BASE)
    val rnd = Random(7)
    val r = size.minDimension / 2
    repeat(k * 14) {
        val a = rnd.nextFloat() * 2 * PI.toFloat()
        val d = kotlin.math.sqrt(rnd.nextFloat()) * r * 0.9f
        val p = center + Offset(cos(a) * d, sin(a) * d)
        drawCircle(if (rnd.nextBoolean()) Motif.SHADOW else Motif.LIGHT, r * 0.06f, p)
    }
}

private fun DrawScope.drawGlow(k: Int) {
    drawCircle(Motif.GLOW_NIGHT)
    val r = size.minDimension / 2
    if (k > 0) drawCircle(Brush.radialGradient(listOf(Motif.GLOW_HALO.copy(alpha = 0.25f + 0.18f * k), Color.Transparent),
        center, r * (0.45f + 0.14f * k)))
    drawCircle(Motif.GLOW_LIGHT, r * 0.22f)
}

/**
 * Push/pull: split diagonally (unlike contrast, which is split vertically); push more contrast and coarser grain,
 * pull softer and smooth.
 */
private fun DrawScope.drawPush(k: Int, n: Int) {
    val amount = 0.1f + 0.9f * k / (n - 1)
    val dark = 0.5f - 0.42f * amount
    val light = 0.5f + 0.42f * amount
    drawCircle(Color(light, light, light))
    drawArc(Color(dark, dark, dark), 135f, 180f, true)
    val grains = (k - n / 2).coerceAtLeast(0) * 10
    if (grains > 0) {
        val rnd = Random(11)
        val r = size.minDimension / 2
        repeat(grains) {
            val a = rnd.nextFloat() * 2 * PI.toFloat()
            val d = kotlin.math.sqrt(rnd.nextFloat()) * r * 0.85f
            drawCircle(if (rnd.nextBoolean()) Motif.PUSH_GRAIN_DARK else Motif.PUSH_GRAIN_LIGHT, r * 0.07f, center + Offset(cos(a) * d, sin(a) * d))
        }
    }
}

/** Vignette: bright center, edge darker (EV > 0) or brighter (EV < 0). */
private fun DrawScope.drawVignette(ev: Float) {
    val r = size.minDimension / 2
    val mid = Motif.VIGNETTE_MID
    val t = (ev / 1.5f).coerceIn(-1f, 1f)
    val edge = if (t >= 0f) lerp(mid, Motif.VIGNETTE_EDGE, 0.15f + 0.85f * t) else lerp(mid, Color.White, 0.9f)
    if (t == 0f) return drawCircle(mid)
    // The stronger, the further the dark edge reaches inward
    val inner = if (t > 0f) 0.7f - 0.35f * t else 0.55f
    drawCircle(Brush.radialGradient(0f to mid, inner to mid, 1f to edge, center = center, radius = r))
}

/** Sharpness: edge light/dark; per step a light and a dark fringe at the edge (adjacency effect). */
private fun DrawScope.drawSharpness(k: Int) {
    drawCircle(Motif.SHADOW)
    drawArc(Motif.PALE_GRAY, -90f, 180f, true)
    if (k > 0) {
        val w = size.width * 0.05f * k
        val cx = size.width / 2
        drawRect(Color.White, Offset(cx, 0f), Size(w, size.height))
        drawRect(Color.Black, Offset(cx - w, 0f), Size(w, size.height))
    }
}

/** Bloom: white glow around a light, grows with the step (light sources are the red halo of the halation). */
private fun DrawScope.drawBloom(v: Float) {
    drawCircle(Motif.BLOOM_NIGHT)
    val r = size.minDimension / 2
    if (v > 0f) drawCircle(Brush.radialGradient(listOf(Motif.LIGHT.copy(alpha = 0.2f + 0.6f * v), Color.Transparent),
        center, r * (0.4f + 0.6f * v)))
    drawCircle(Color.White, r * 0.2f)
}

/** Film strip: color from the identifier (same for the same film), perforation at the top and bottom. */
private fun DrawScope.drawFilmStrip(id: String, bw: Boolean) {
    val (top, bottom) = filmStripColors(id, bw)
    drawRect(Motif.FILM_BASE)
    val inset = size.height * 0.16f
    drawRoundRect(Brush.verticalGradient(listOf(top, bottom), startY = inset, endY = size.height - inset),
        Offset(size.width * 0.08f, inset), Size(size.width * 0.84f, size.height - 2 * inset), CornerRadius(6.dp.toPx()))
    // small sun and hills: a picture on the strip
    drawCircle(Color.White.copy(alpha = 0.75f), size.width * 0.09f, Offset(size.width * 0.66f, size.height * 0.36f))
    drawArc(Color.Black.copy(alpha = 0.22f), 180f, 180f, true, Offset(size.width * 0.02f, size.height * 0.52f),
        Size(size.width * 0.75f, size.height * 0.5f))
    val holeW = size.width / 9
    for (row in listOf(inset * 0.28f, size.height - inset * 0.72f)) {
        var x = holeW * 0.5f
        while (x < size.width) {
            drawRoundRect(Motif.FILM_PERFORATION.copy(alpha = 0.85f), Offset(x, row), Size(holeW * 0.6f, inset * 0.44f),
                CornerRadius(2.dp.toPx()))
            x += holeW * 1.5f
        }
    }
}

/** Gradient of the film tile per family (identifier without speed), matching the color character of the film. */
private val FILM_STRIP_COLORS = mapOf(
    "standard" to (Color(0xFFE6E3DC) to Color(0xFF9C988F)),
    "warm" to (Color(0xFFE0A07E) to Color(0xFF9A4F35)),
    "orange" to (Color(0xFFF5A94F) to Color(0xFFC4611C)),
    "saturated" to (Color(0xFFF0523D) to Color(0xFFA81E22)),
    "cinemaday" to (Color(0xFFEBD7A0) to Color(0xFFB8965A)),
    "bright" to (Color(0xFFFBF5E6) to Color(0xFFDCCFB4)),
    "pale" to (Color(0xFFC5D5C3) to Color(0xFF8FA592)),
    "green" to (Color(0xFF7FBF9B) to Color(0xFF3C7F62)),
    "teal" to (Color(0xFF3FA7A0) to Color(0xFF12595E)),
    "blue" to (Color(0xFF5C8FE0) to Color(0xFF1F3F96)),
    "neon" to (Color(0xFFFF5FB4) to Color(0xFF6A32C8)),
    "cinemanight" to (Color(0xFF24305E) to Color(0xFF8A2F3C)),
    "bwcool" to (Color(0xFFD5DCE3) to Color(0xFF5F6B78)),
    "bwneutral" to (Color(0xFFD9D9D9) to Color(0xFF555555)),
    "bwwarm" to (Color(0xFFDCD2C6) to Color(0xFF4E4238)),
)

private fun filmStripColors(id: String, bw: Boolean): Pair<Color, Color> {
    val family = id.takeWhile { it.isLetter() }
    return FILM_STRIP_COLORS[family] ?: if (bw) Motif.PALE_GRAY to Motif.DARK_GRAY else FILM_STRIP_COLORS.getValue("standard")
}

private fun DrawScope.drawCharacter(c: Character) {
    val sky = when (c) {
        Character.FRESH -> Motif.SKY_FRESH
        Character.AGED -> Motif.SKY_AGED
        Character.MATTE -> Motif.SKY_MATTE
    }
    drawRect(Brush.verticalGradient(sky))
    val sun = if (c == Character.AGED) Motif.SUN_AGED else Motif.SUN
    drawCircle(sun, size.minDimension * 0.14f, Offset(size.width * 0.72f, size.height * 0.32f))
    val hill = when (c) {
        Character.AGED -> Motif.HILL_AGED
        Character.MATTE -> Motif.HILL_MATTE
        else -> Motif.HILL
    }
    drawArc(hill, 180f, 180f, true, Offset(-size.width * 0.2f, size.height * 0.55f), Size(size.width * 0.95f, size.height * 0.9f))
    drawArc(hill.copy(alpha = 0.8f), 180f, 180f, true, Offset(size.width * 0.35f, size.height * 0.62f), Size(size.width, size.height * 0.8f))
    when (c) {
        Character.AGED -> {  // scratches and dust
            val rnd = Random(3)
            repeat(5) {
                val x = rnd.nextFloat() * size.width
                drawLine(Color.White.copy(alpha = 0.55f), Offset(x, 0f), Offset(x + rnd.nextFloat() * 6f, size.height),
                    strokeWidth = 1.2f)
            }
            repeat(14) { drawCircle(Motif.DUST.copy(alpha = 0.5f), 1.6f, Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)) }
        }
        Character.MATTE -> drawRect(Motif.MATTE_VEIL.copy(alpha = 0.35f))  // black lifted: milky veil
        Character.FRESH -> Unit
    }
}

// --- Icons of the sections ------------------------------------------------------------------------------------------

private fun DrawScope.drawFilmIcon(color: Color) {
    val s = size.minDimension
    drawRoundRect(color, Offset(s * 0.1f, s * 0.2f), Size(s * 0.8f, s * 0.6f), CornerRadius(s * 0.1f), style = Stroke(s * 0.12f))
    for (i in 0 until 3) drawRect(color, Offset(s * (0.24f + i * 0.2f), s * 0.05f), Size(s * 0.1f, s * 0.12f))
}

private fun DrawScope.drawSunIcon(color: Color) {
    val s = size.minDimension
    drawCircle(color, s * 0.2f)
    for (i in 0 until 8) {
        val a = i * PI.toFloat() / 4
        val d = Offset(cos(a), sin(a))
        drawLine(color, center + d * (s * 0.32f), center + d * (s * 0.46f), strokeWidth = s * 0.1f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawSparkIcon(color: Color) {
    val s = size.minDimension
    fun star(cx: Float, cy: Float, r: Float) {
        drawLine(color, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = s * 0.11f, cap = StrokeCap.Round)
        drawLine(color, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = s * 0.11f, cap = StrokeCap.Round)
    }
    star(s * 0.42f, s * 0.55f, s * 0.32f)
    star(s * 0.8f, s * 0.2f, s * 0.14f)
}

/**
 * Row of a special effect: checkbox, and while it is on the strength slider and the extra controls of the effect
 * ([SpecialEffect.extras]). [locked]: the checkbox cannot be switched on (effect for black-and-white only on a colour film);
 * a hint says why. Test tags `special_<id>` (checkbox), `special_<id>_amount` (strength) and `special_<module>_<control>`
 * (extra controls).
 */
@Composable
private fun SpecialEffectRow(e: SpecialEffect, s: Viewfinder.FilmSettings, onSettings: (Viewfinder.FilmSettings) -> Unit,
                             locked: Boolean = false) {
    val title = effectTitle(e)
    val on = e.isOn(s)
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(NlgShapes.M)
        .toggleable(value = on, enabled = !locked, role = Role.Checkbox) { onSettings(e.set(s, it)) }.testTag("special_${e.id}"),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = on, onCheckedChange = null, enabled = !locked)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (locked) cs.onSurface.copy(alpha = 0.38f) else cs.onSurface)
            if (locked) Text(stringResource(R.string.look_special_mono_only), style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant, modifier = Modifier.testTag("special_${e.id}_hint"))
        }
    }
    if (on) Column(Modifier.padding(start = 40.dp)) {
        ModuleSlider(e.main, s, onSettings, reset = e.on.getValue(e.main), tag = "special_${e.id}_amount")
        for (n in e.extraNames) ModuleSlider(n, s, onSettings, tag = "special_${n.replace('.', '_')}")
    }
}

/** Sub-heading inside the special-effects section (docs/50 §4). */
@Composable
private fun SpecialGroupTitle(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() }.testTag("special_group_$tag"))
}

/**
 * Slider for the module control [name] with range, label and value text from the generated catalog and strings: whole
 * numbers snap ([SpecialEffects.isWhole]), a process kind shows its name. "Zurück" (back) returns to [reset] (default:
 * the module default). [title] replaces the label of the control.
 */
@Composable
private fun ModuleSlider(name: String, s: Viewfinder.FilmSettings, onSettings: (Viewfinder.FilmSettings) -> Unit,
                         reset: Float? = null, title: Int? = null, format: String = SpecialEffects.format(name),
                         display: Float = 1f, tag: String = "module_slider_$name") {
    val info = ModuleCatalog.param(name)
    val range = SpecialEffects.range(name)?.let { it.start.toFloat()..it.endInclusive.toFloat() } ?: 0f..1f
    val back = reset ?: (info?.default as? Number)?.toFloat() ?: range.start
    val label = (title ?: SpecialEffects.label(name))?.let { stringResource(it) } ?: name
    val whole = SpecialEffects.isWhole(name)
    val kinds = SpecialEffects.KINDS[name]?.map { stringResource(it) } ?: if (SpecialEffects.isKind(name)) ModuleStrings.help(name)?.let { SpecialEffects.kindNames(stringResource(it)) }
        .orEmpty() else emptyList()
    var value by androidx.compose.runtime.remember(name) { androidx.compose.runtime.mutableFloatStateOf(s[name] ?: back) }
    androidx.compose.runtime.LaunchedEffect(s[name]) { value = s[name] ?: back }
    ValueSlider(label, value, back, range, format, display, onValue = { value = if (whole) it.roundToInt().toFloat() else it },
        onDone = { onSettings(s.with(name, value)) }, onReset = { onSettings(s.with(name, back)) },
        modifier = Modifier.testTag(tag), steps = SpecialEffects.steps(name),
        text = kinds.getOrNull(value.roundToInt() - range.start.roundToInt()))
}

