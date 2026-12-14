package app.nlg.feature.viewfinder

import androidx.compose.material3.ripple
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import app.nlg.core.design.LocalSecureSince
import app.nlg.core.design.NlgSpacing
import androidx.compose.material3.TextButton
import app.nlg.core.design.NlgShapes
import android.graphics.Bitmap
import android.util.Size
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nlg.core.presets.UserPreset
import app.nlg.core.settings.Aspect
import app.nlg.core.settings.HdrMode
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import app.nlg.core.settings.R as SettingsR
import app.nlg.core.camera.HdrMethod
import app.nlg.core.lookui.SpecialEffects
import app.nlg.core.lookui.Warmth
import app.nlg.core.lookui.drawCross
import app.nlg.core.lookui.effectName
import app.nlg.core.lookui.shownEffects
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.graphics.Shadow
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.CappedFontScale
import app.nlg.core.design.HEADER_CHIP_MAX_FONT_SCALE
import app.nlg.core.design.HeaderChip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Minimum height of the simple view's header; the viewfinder image begins below it (docs/14 §2). */
internal val SIMPLE_TOP_BAR = 56.dp


/** Short hints at the top of the image (docs/14 §2), disappear after ≈ 1.5 s. */
class HintState {
    var text by mutableStateOf<String?>(null)
        private set
    var serial by mutableStateOf(0)
        private set

    fun show(t: String) {
        text = t
        serial++
    }

    internal fun clear(s: Int) { if (s == serial) text = null }
}

/** What lies above the viewfinder image in the simple view: hint, brightness and shadows. */
@Composable
internal fun BoxScope.SimpleImageControls(c: ViewfinderController, f: FilmState, hints: HintState, pro: Boolean) {
    hints.text?.let { t ->
        val s = hints.serial
        LaunchedEffect(s) { delay(1_500); hints.clear(s) }
        // liveRegion: TalkBack reads the hint out without moving the focus
        Text(t, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f), NlgShapes.M).padding(horizontal = 20.dp, vertical = 10.dp))
    }
    ZoomPill(c, hints, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
    ViewfinderTips(Modifier.align(Alignment.BottomCenter).padding(start = 64.dp, end = 64.dp, bottom = 64.dp))
    GhostPoseLayer(c)  // position of the ghost image (docs/26), above focus and zoom
    val s = f.settings ?: return
    val brightness = stringResource(R.string.viewfinder_quick_brightness)
    val shadows = stringResource(R.string.viewfinder_quick_shadows)
    Column(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        // Brightness = exposure of the film (09 §4.4), range −3 … +3, the scale shows −2 … +2.
        // The hint shows the value, "EV" only in Pro, in Simple without unit (docs/34 §7).
        VerticalScaleSlider(brightness, s.ev, -5f..5f, -2..2, { drawSun(it) }, Modifier.semantics { contentDescription = brightness },
            onHint = { hints.show(brightness + "  " + brightnessHintValue(it, pro)) }) {
            f.settings?.let { cur -> f.change(cur.copy(ev = it)) }
        }
        VerticalScaleSlider(shadows, s.shadows, -3f..3f, -1..1, { drawHalfCircle(it) }, Modifier.semantics { contentDescription = shadows },
            onHint = { hints.show(shadows + "  " + String.format(Locale.getDefault(), "%+.2f", it)) }) {
            f.settings?.let { cur -> f.change(cur.copy(shadows = it)) }
        }
    }
    // Color temperature on the left, in Simple and Pro (docs/34 §3.1): warmer/cooler in mired via lab filtration or
    // printing light, in addition to the preset's warmth (the preset stays unchanged, 0 = like the preset); immediate, without
    // new baking, also applies to the photo. For scan, print and slide, not for black-and-white paper.
    val kind = c.filmLibrary.outputKind(f.output)
    AnimatedVisibility(Warmth.available(kind), Modifier.align(Alignment.CenterStart),
        enter = fadeIn(tween(200, easing = FastOutSlowInEasing)), exit = fadeOut(tween(200, easing = FastOutSlowInEasing))) {
        val warmth = stringResource(R.string.viewfinder_quick_warmth)
        val words = WarmthWords(stringResource(R.string.viewfinder_warmth_cooler),
            stringResource(R.string.viewfinder_warmth_neutral), stringResource(R.string.viewfinder_warmth_warmer))
        val step = WARMTH_STEP_MIRED
        // Display in Kelvin like the white balance of a camera (higher = warmer), based on the film's tuning
        val balanceK = f.selected?.let { id -> runCatching { c.filmLibrary.film(id).balanceCctK }.getOrNull() } ?: 5500.0
        Column(Modifier.padding(start = 8.dp)) {
            VerticalScaleSlider(warmth, c.temperatureMired / step, -3f..3f, -2..2, { drawThermometer(it) },
                Modifier.semantics { contentDescription = warmth }.testTag("quick_warmth"),
                onHint = {}, valueLabel = { v -> warmthLabel(warmthKelvin(balanceK, v * step), v * step, pro, words) }) { v ->
                c.setTemperatureMired(v * step)
            }
        }
    }
}

/**
 * Three hints at the first start (scales, film, focus). Deliberately not modal: the viewfinder stays usable so that one can
 * photograph right away; the card sits only above the bottom edge.
 */
@Composable
private fun ViewfinderTips(modifier: Modifier) {
    val context = LocalContext.current
    val repo = remember { SettingsRepository.get(context) }
    val settings by repo.settings.collectAsState()
    if (settings.tipsSeen) return
    var step by rememberSaveable { mutableIntStateOf(0) }
    val tips = listOf(
        R.string.viewfinder_tip_controls_title to R.string.viewfinder_tip_controls_text,
        R.string.viewfinder_tip_film_title to R.string.viewfinder_tip_film_text,
        R.string.viewfinder_tip_focus_title to R.string.viewfinder_tip_focus_text,
    )
    val (title, text) = tips[step]
    val cs = MaterialTheme.colorScheme
    val finish = { repo.updateAsync { it.copy(tipsSeen = true) } }
    Column(modifier.fillMaxWidth().clip(NlgShapes.L).background(cs.surfaceContainer.copy(alpha = 0.95f))
        .padding(NlgSpacing.L).semantics { liveRegion = LiveRegionMode.Polite }.testTag("viewfinder_tips")) {
        Text(stringResource(title), color = cs.onSurface, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(text), color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = NlgSpacing.XS))
        Row(Modifier.fillMaxWidth().padding(top = NlgSpacing.S), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.viewfinder_tip_progress, step + 1, tips.size), color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f))
            if (step < tips.lastIndex) {
                TextButton(onClick = { finish() }, modifier = Modifier.testTag("viewfinder_tips_skip")) {
                    Text(stringResource(R.string.viewfinder_tip_skip), maxLines = 1)
                }
                Button(onClick = { step++ }, modifier = Modifier.testTag("viewfinder_tips_next")) {
                    Text(stringResource(R.string.viewfinder_tip_next), maxLines = 1)
                }
            } else Button(onClick = { finish() }, modifier = Modifier.testTag("viewfinder_tips_done")) {
                Text(stringResource(R.string.viewfinder_tip_done), maxLines = 1)
            }
        }
    }
}

/** A tick of the color temperature scale in mired (−2 … +2 ticks = ±100 mired, range ±150). */
private const val WARMTH_STEP_MIRED = 50f

/**
 * Color temperature in Kelvin for display: [mired] warmer (+) or cooler (−) relative to the film's tuning
 * [balanceK], like a white balance (warmer = higher value), rounded to 50 K.
 */
internal fun warmthKelvin(balanceK: Double, mired: Float): Int {
    val m = (1e6 / balanceK - mired).coerceAtLeast(20.0)
    return ((1e6 / m) / 50.0).roundToInt() * 50
}

/** Value for the brightness hint: "+0.7 EV" in Pro, "+0.7" in Simple (docs/34 §7). */
internal fun brightnessHintValue(ev: Float, pro: Boolean): String =
    String.format(Locale.getDefault(), if (pro) "%+.1f EV" else "%+.1f", ev)

/** Words for the color temperature in simple mode (string resources). */
internal class WarmthWords(val cooler: String, val neutral: String, val warmer: String)

/**
 * Label of the color temperature control in the viewfinder. Pro shows Kelvin with unit ("5500 K").
 * Simple shows instead of a number the direction relative to the preset: "kühler" (cooler), "neutral" or
 * "wärmer" (warmer) (docs/34 §7, §9). Neutral applies within half a quarter tick around 0 mired.
 */
internal fun warmthLabel(kelvin: Int, mired: Float, pro: Boolean, words: WarmthWords): String = when {
    pro -> String.format(Locale.getDefault(), "%d K", kelvin)
    abs(mired) < WARMTH_STEP_MIRED / 8f -> words.neutral
    mired > 0f -> words.warmer
    else -> words.cooler
}

/** Thermometer (color temperature). */
private fun DrawScope.drawThermometer(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawLine(color, Offset(s * 0.5f, s * 0.12f), Offset(s * 0.5f, s * 0.62f), strokeWidth = s * 0.2f, cap = StrokeCap.Round)
    drawCircle(color, s * 0.18f, Offset(s * 0.5f, s * 0.74f))
    drawLine(color, Offset(s * 0.72f, s * 0.22f), Offset(s * 0.86f, s * 0.22f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.72f, s * 0.38f), Offset(s * 0.86f, s * 0.38f), strokeWidth = w, cap = StrokeCap.Round)
}

/** Frame of the simple view: header, shutter row, preset bar, footer (docs/14 §2). */
@Composable
internal fun BoxScope.SimpleViewfinder(c: ViewfinderController, f: FilmState, hints: HintState, pro: Boolean,
                                       onFactory: (FactoryMode, UserPreset?, String?) -> Unit,
                                       onGallery: () -> Unit, onSettings: () -> Unit, onBottomHeight: (Int) -> Unit = {},
                                       onOpenInPro: () -> Unit = {}, onEffects: () -> Unit = {},
                                       onLookReset: (FilmState.Snapshot, String) -> Unit = { _, _ -> }) {
    val onFull = { onFactory(FactoryMode.TRY, null, null) }
    LaunchedEffect(f) {
        f.ensureFilm()
        runCatching { c.refreshRoll(); c.refreshDouble(f.adjustments.modules) }  // viewfinder may already be closed again
    }  // the simple view always has a film; roll (docs/23)
    val context = LocalContext.current
    val repo = remember { SettingsRepository.get(context) }
    val appSettings by repo.settings.collectAsState()

    // Header: format (tap switches), hint about hidden adjustments
    // The header lies without background over the viewfinder image. Against large fonts: the chips run in a horizontally
    // scrollable row, the height is only a minimum, and every chip limits its font itself (HeaderChip).
    // The effects and "Pro-Werte aktiv" (Pro values active) stand outside the row and always stay visible.
    var sheet by rememberSaveable { mutableStateOf(false) }
    val lookReset = stringResource(R.string.viewfinder_look_reset)
    val effectsOff = stringResource(R.string.viewfinder_effects_off)
    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
        .windowInsetsPadding(WindowInsets.statusBars).heightIn(min = SIMPLE_TOP_BAR).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            HeaderChips(c, hints, pro, appSettings.aspect, appSettings.hdr, appSettings.hdrSimpleOff, repo)
        }
        EffectChip(c, f, onOpen = onEffects) {
            val before = f.snapshot()
            clearEffects(c, f)
            onLookReset(before, effectsOff)
        }
        if (!pro && hiddenInSimple(c, f)) {  // in Pro the control button at the bottom right opens the factory
            HeaderChip(stringResource(R.string.viewfinder_more_adjustments), onClick = { sheet = true },
                Modifier.padding(start = 4.dp).testTag("more_adjustments"))
        }
    }
    // "Im Pro-Modus öffnen" (open in Pro mode) only while the switch is visible; with a hidden Pro mode the app would stay simple
    if (sheet) ProValuesSheet(c, f, onDismiss = { sheet = false },
        onOpenInPro = if (UiMode.SWITCH_VISIBLE) { { sheet = false; onOpenInPro() } } else null,
        onReset = {
            sheet = false
            val before = f.snapshot()  // state before resetting, for undo
            f.selected?.let(f::choosePlain)
            onLookReset(before, lookReset)
        })

    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { onBottomHeight(it.height) }.background(Color.Black)
        .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // Shutter row: last photo · shutter · switch camera
        val scope = rememberCoroutineScope()
        val shot by c.capture.state.collectAsState()
        val stateText = captureText(shot)
        LaunchedEffect(stateText) { stateText?.let { hints.show(it) } }
        val hold = stringResource(R.string.long_hold)
        LaunchedEffect(shot is CaptureState.Capturing && c.longPlan != null) {  // long exposure running (docs/25 §2)
            if (shot is CaptureState.Capturing && c.longPlan != null) hints.show(hold)
        }
        val roll = c.roll
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            if (roll != null) RollCanister(roll, onGallery) else LastPhoto(c, shot, onGallery)
            val waiting by c.capture.waiting.collectAsState()
            val inWork by c.capture.inWork.collectAsState()
            // Own state instead of [shot]: the development of an earlier photo overwrites [shot] in the middle of the capture
            val capturing by c.capture.cameraBusy.collectAsState()
            // Queue only for single photos (canQueueShots) and at most MAX_WAITING, otherwise only after the capture
            ShutterButton(capturing = capturing, busy = !capturing && inWork > 0,
                enabled = !c.inFlight && (!capturing && waiting == 0 || c.canQueueShots && waiting < Capture.MAX_WAITING),
                inWork = inWork) {
                scope.launch {
                    runCatching { c.takePhoto() }.onFailure {
                        if (it !is kotlinx.coroutines.CancellationException) android.util.Log.w("nlg.capture", "Shutter release", it)
                    }
                }
            }
            if (c.otherCamera != null) {
                RoundIconButton(stringResource(R.string.viewfinder_switch_camera), {
                    if (!capturing && waiting == 0) c.switchCamera()
                }) { drawSwitch(it) }
            } else {
                Spacer(Modifier.size(56.dp))  // only one side with raw: no switching
            }
        }
        when {
            c.doubleCount != null && c.doubleDone > 0 -> DoubleBar(c)  // film of the first exposure applies (docs/26 §3)
            roll != null -> RollBar(c, roll)
            else -> PresetCarousel(c, f, hints, onFactory)
        }
        Spacer(Modifier.height(12.dp))
        val knob = MaterialTheme.colorScheme.surfaceContainerHighest
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(stringResource(R.string.viewfinder_menu_title), onSettings, Modifier.testTag("viewfinder_menu_button")) { drawMenu(it) }
            Spacer(Modifier.weight(1f))
            RoundIconButton(stringResource(R.string.viewfinder_open_factory), onFull) { drawSliders(it, knob) }
        }
    }
}

/** Header chips in one row: format, lock, HDR and in Pro the capture techniques (docs/34 §3.1). */
@Composable
private fun HeaderChips(c: ViewfinderController, hints: HintState, pro: Boolean, a: Aspect, hdr: HdrMode,
                        hdrSimpleOff: Boolean, repo: SettingsRepository) {
    val stripHint = stringResource(R.string.viewfinder_strip_hint)
    if (c.strip) HeaderChip(stringResource(R.string.viewfinder_strip), onClick = { hints.show(stripHint) },
        Modifier.testTag("aspect_chip"))
    else HeaderChip(stringResource(R.string.viewfinder_aspect, a.long, a.short),
        onClick = { repo.updateAsync { s -> s.copy(aspect = nextAspect(s.aspect, pro)) } },
        Modifier.testTag("aspect_chip"), onClickLabel = stringResource(R.string.viewfinder_aspect_next))
    c.focusPoint?.let { fp ->  // lock: focus (tap) or focus and exposure (long press), docs/14 §2
        HeaderChip(stringResource(if (fp.exposureLocked) R.string.viewfinder_af_ae_locked else R.string.viewfinder_af_locked),
            onClick = { c.clearFocus() }, active = true, onClickLabel = stringResource(R.string.viewfinder_unlock))
    }
    // Simple: HDR only auto or off, a tap switches (docs/34 §3.1); stored apart, the Pro choice stays
    AnimatedVisibility(!pro, enter = fadeIn(tween(200, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(200, easing = FastOutSlowInEasing))) {
        HdrToggle(!hdrSimpleOff) { on -> repo.updateAsync { s -> s.copy(hdrSimpleOff = !on) } }
    }
    // Capture techniques only in Pro (docs/34 §3.1); they fade in slightly offset on switching
    ProChip(pro, 0) { if (c.longPlan == null) HdrChip(c, hdr) { m -> repo.updateAsync { s -> s.copy(hdr = m) } } }
    ProChip(pro, 1) { LongChip(c) }
    if (app.nlg.core.engine.EngineFeatures.BOKEH) ProChip(pro, 2) { BokehChip(c) }
    // Double exposure and roll are chosen in the menu; here they appear only while they run (counter, cancel)
    ProChip(pro && c.doubleCount != null, 3) { DoubleChip(c) }
    ProChip(pro && c.roll != null, 4) { RollChip(c) }
}

/**
 * Chip while effects are on (docs/51 §4.3): name of the recipe, otherwise the number of effects. A tap opens them in the
 * look card ([onOpen]), × switches all off ([onOff]). Both targets are at least 48 dp; a long name is shortened.
 */
@Composable
private fun EffectChip(c: ViewfinderController, f: FilmState, onOpen: () -> Unit, onOff: () -> Unit) {
    val look = factoryLook(c, f) ?: return
    val s = f.settings ?: return
    val recipe = shownEffects(look, s, c.filmDefaults ?: s, f.effects)
    val count = SpecialEffects.ALL.count { it.isOn(look, s) }
    if (recipe == null && count == 0) return
    val text = recipe?.let { effectName(c.filmLibrary, it.id, it.name) } ?: pluralStringResource(R.plurals.viewfinder_effects, count, count)
    val described = stringResource(R.string.viewfinder_effects_active, text)
    val off = stringResource(R.string.viewfinder_effects_switch_off)
    val cs = MaterialTheme.colorScheme
    Box(Modifier.padding(start = 4.dp)) {
        Box(Modifier.matchParentSize().padding(vertical = 8.dp).background(cs.primary, NlgShapes.S))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp, max = 160.dp)
                .clickable(onClickLabel = stringResource(R.string.viewfinder_effects_open), role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = described }.testTag("effect_chip")
                .padding(start = 10.dp, top = 12.dp, bottom = 12.dp), contentAlignment = Alignment.CenterStart) {
                CappedFontScale(HEADER_CHIP_MAX_FONT_SCALE) {
                    Text(text, color = cs.onPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
                }
            }
            Box(Modifier.size(48.dp).clickable(role = Role.Button, onClick = onOff).semantics { contentDescription = off }
                .testTag("effect_chip_off"), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(12.dp)) { drawCross(cs.onPrimary) }
            }
        }
    }
}

/**
 * Next format on tapping the chip. Simple (docs/34 §3.1): only 3:2, 4:3, 1:1, 16:9; a Pro format jumps
 * to 3:2.
 */
internal fun nextAspect(a: Aspect, pro: Boolean): Aspect {
    val list = if (pro) Aspect.entries else Aspect.SIMPLE
    val i = list.indexOf(a)
    return if (i < 0) list.first() else list[(i + 1) % list.size]
}

/** Header chip only in Pro; fades in over 200 ms, [index] offsets by 40 ms (docs/34 §2.3). */
@Composable
private fun ProChip(pro: Boolean, index: Int, content: @Composable () -> Unit) {
    AnimatedVisibility(pro, enter = fadeIn(tween(200, delayMillis = index * 40, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(200, easing = FastOutSlowInEasing))) { content() }
}

/**
 * Sheet behind "Pro-Werte aktiv" (Pro values active) in simple mode (docs/34 §3.2): which Pro values the look uses; they continue to apply.
 * "Im Pro-Modus öffnen" (open in Pro mode) opens the factory with this look (missing if [onOpenInPro] is null), "Auf den Film
 * zurücksetzen" (reset to the film) takes the film pure.
 */
@Composable
private fun ProValuesSheet(c: ViewfinderController, f: FilmState, onDismiss: () -> Unit, onOpenInPro: (() -> Unit)?,
                           onReset: () -> Unit) {
    SystemBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).testTag("pro_values_sheet")) {
            Text(stringResource(DesignR.string.mode_pro_values_title), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(DesignR.string.mode_pro_values_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
            for (v in proValues(c, f)) {
                Text("•  " + proValueLabel(v), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(vertical = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            if (onOpenInPro != null) {
                Button(onClick = onOpenInPro, modifier = Modifier.fillMaxWidth().testTag("open_in_pro")) {
                    Text(stringResource(DesignR.string.mode_open_in_pro))
                }
            }
            OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("reset_to_film")) {
                Text(stringResource(DesignR.string.mode_reset_to_film))
            }
        }
    }
}

/**
 * Large shutter button with ring; during development an arc runs on the ring. From two photos in progress a
 * number at the edge shows their count (also in the accessibility description).
 */
@Composable
private fun ShutterButton(capturing: Boolean, busy: Boolean, enabled: Boolean, inWork: Int, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val label = stringResource(R.string.viewfinder_shutter)
    val count = if (inWork >= 2) pluralStringResource(R.plurals.viewfinder_shots_in_work, inWork, inWork) else null
    val view = LocalView.current
    // Haptics already when the finger lands, so that they fade as far as possible before the exposure and do not
    // blur the photo; it follows the system setting for touch feedback.
    val interactions = remember { MutableInteractionSource() }
    LaunchedEffect(interactions, view) {
        interactions.interactions.collect {
            if (it is PressInteraction.Press) view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }
    Box(Modifier.size(84.dp)) {
        Box(Modifier.matchParentSize().clip(CircleShape)
            .clickable(interactionSource = interactions, indication = ripple(), enabled = enabled, onClick = onClick)
            .semantics { contentDescription = if (count != null) "$label, $count" else label }) {
            Canvas(Modifier.fillMaxSize()) {
                val ring = 5.dp.toPx()
                drawCircle(cs.outlineVariant, radius = size.minDimension / 2 - ring / 2, style = Stroke(ring))
                drawCircle(if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.38f), radius = size.minDimension / 2 - ring - 6.dp.toPx())
            }
            // On release the ring fills (docs/34 §7), afterwards an arc runs during development
            if (capturing) FillingRing() else if (busy) SpinningArc()  // otherwise no animation (constant redrawing)
        }
        if (count != null) {
            Text(inWork.toString(), Modifier.align(Alignment.TopEnd).clip(CircleShape).background(cs.primary)
                .padding(horizontal = 7.dp, vertical = 1.dp).clearAndSetSemantics {},
                color = cs.onPrimary, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun FillingRing() {
    val cs = MaterialTheme.colorScheme
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) { sweep.animateTo(360f, tween(600, easing = FastOutSlowInEasing)) }
    Canvas(Modifier.fillMaxSize()) {
        val ring = 5.dp.toPx()
        drawArc(cs.primary, -90f, sweep.value, false, Offset(ring / 2, ring / 2), GSize(size.width - ring, size.height - ring),
            style = Stroke(ring, cap = StrokeCap.Round))
    }
}

@Composable
private fun SpinningArc() {
    val cs = MaterialTheme.colorScheme
    val spin by rememberInfiniteTransition(label = "shutter").animateFloat(0f, 360f,
        infiniteRepeatable(tween(1_000, easing = LinearEasing), RepeatMode.Restart), label = "spin")
    Canvas(Modifier.fillMaxSize()) {
        val ring = 5.dp.toPx()
        drawArc(cs.onSurface, spin, 90f, false, Offset(ring / 2, ring / 2), GSize(size.width - ring, size.height - ring),
            style = Stroke(ring, cap = StrokeCap.Round))
    }
}

/**
 * Thumbnail of the newest photo in the gallery (like the gallery: without images of undeveloped rolls); opens the
 * gallery. Updates after every capture and every finished development. If an image cannot be loaded
 * (e.g. deleted), the next older one comes.
 */
@Composable
private fun LastPhoto(c: ViewfinderController, shot: CaptureState, onClick: () -> Unit) {
    val context = LocalContext.current
    val service = c.capture.service
    val developing by service.state.collectAsState()
    val secureSince = LocalSecureSince.current
    val thumb by produceState<Bitmap?>(null, shot, developing) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val hidden = c.capture.rollService.rolls.all().filter { it.state != app.nlg.core.media.Roll.State.DEVELOPED }
                    .flatMap { it.shots }.toSet()
                val fresh = (shot as? CaptureState.Saved)?.uri
                val stored = service.store.shots().asSequence().filter { it.name !in hidden }
                    // From the lock screen only photos of this session, by the time in the file name (old DNGs change later).
                    .filter { secureSince == null || app.nlg.core.media.shotMillis(it) >= secureSince }
                    .mapNotNull { (runCatching { service.store.readRecipe(it) }.getOrNull()?.developed?.get("jpeg") as? String)?.let(android.net.Uri::parse) }
                (sequenceOf(fresh).filterNotNull() + stored).take(6).firstNotNullOfOrNull { uri ->
                    runCatching { context.contentResolver.loadThumbnail(uri, Size(192, 192), null) }.getOrNull()
                }
            }.getOrNull()
        } ?: value  // nothing found: keep the old image instead of gray
    }
    // Photo fully developed: thumbnail pops briefly, plus a light tick (docs/34 §7)
    val bounce = remember { Animatable(1f) }
    val view = LocalView.current
    LaunchedEffect(shot) {
        if (shot is CaptureState.Saved) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            bounce.animateTo(1.08f, tween(125, easing = FastOutSlowInEasing))
            bounce.animateTo(1f, tween(125, easing = FastOutSlowInEasing))
        }
    }
    val label = stringResource(R.string.viewfinder_last_photo)
    Box(Modifier.graphicsLayer { scaleX = bounce.value; scaleY = bounce.value }.size(56.dp).clip(NlgShapes.M).border(2.dp, MaterialTheme.colorScheme.outlineVariant, NlgShapes.M)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick).semantics { contentDescription = label }
        .testTag("last_photo")) {
        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun RoundIconButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: DrawScope.(Color) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(26.dp)) { icon(cs.onSurface) }
    }
}

/**
 * Vertical bar with icon and scale (docs/14 §2): the marker stands fixed in the middle, the scale moves with the
 * finger (pulling up lowers the value). Ticks exist over the whole range [range]; [scale] only sets the
 * visible window and with it the sensitivity. Tick at every quarter tick, stronger at 0 and at the ends.
 * Double tap sets the value to 0. With [valueLabel] the value stands right next to the marker while changing
 * and fades out shortly after the last change.
 */
@Composable
private fun VerticalScaleSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, scale: IntRange,
                                icon: DrawScope.(Color) -> Unit, modifier: Modifier, onHint: (Float) -> Unit,
                                valueLabel: ((Float) -> String)? = null, onChange: (Float) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val current by rememberUpdatedState(value)
    val hint by rememberUpdatedState(onHint)
    // Value display at the control: every change counts up, the display fades out VALUE_LABEL_MS after the last one
    var touches by remember { mutableIntStateOf(0) }
    var labelShown by remember { mutableStateOf(false) }
    LaunchedEffect(touches) {
        if (touches > 0) { labelShown = true; delay(VALUE_LABEL_MS); labelShown = false }
    }
    val changeOuter by rememberUpdatedState(onChange)
    val change: (Float) -> Unit = { v -> changeOuter(v); if (valueLabel != null) touches++ }
    val trackHeight = 132.dp
    val measurer = rememberTextMeasurer()
    // Scale numbers: font at most SCALE_LABEL_MAX_FONT_SCALE times, otherwise they do not fit into the pill with a large font
    val fontScale = LocalDensity.current.fontScale
    val scaleLabelSize = (12f * minOf(fontScale, SCALE_LABEL_MAX_FONT_SCALE) / fontScale).sp
    // TalkBack announces label and value ("Helligkeit, +1,0") (brightness) and can change the value in steps (docs/34 §7);
    // resetting by double tap exists there as its own action
    val stateText = valueLabel?.invoke(value) ?: String.format(Locale.getDefault(), "%+.1f", value)
    val resetLabel = stringResource(R.string.viewfinder_reset)
    Row {
    Column(modifier.semantics(mergeDescendants = true) {
        stateDescription = stateText
        progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(range.start, range.endInclusive), range)
        setProgress { v -> change(v.coerceIn(range.start, range.endInclusive)); hint(v); true }
        customActions = listOf(CustomAccessibilityAction(resetLabel) { change(0f); hint(0f); true })
    }.width(48.dp).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f), NlgShapes.Full).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(22.dp)) { icon(cs.onSurface) }
        Spacer(Modifier.height(8.dp))
        val view = LocalView.current
        Canvas(Modifier.width(48.dp).height(trackHeight).clipToBounds()
            .pointerInputDrag(range, scale, { current }, { v -> change(v); hint(v) }, view)
            .pointerInputDoubleTap { change(0f); hint(0f); view.performHapticFeedback(strongTick) }) {
            // Marker fixed in the middle, the scale runs with the finger (like a wheel)
            val unit = size.height / (scale.last - scale.first)
            fun y(v: Float) = size.height / 2f - (v - current) * unit
            val x = size.width * 0.42f
            val first = kotlin.math.ceil(range.start * 4f).toInt()
            val last = kotlin.math.floor(range.endInclusive * 4f).toInt()
            for (i in first..last) {  // quarter ticks over the whole range
                val v = i / 4f
                val yy = y(v)
                if (yy < -8f || yy > size.height + 8f) continue
                val major = i % 4 == 0
                val w = if (major) 14.dp.toPx() else 8.dp.toPx()
                drawLine(cs.onSurfaceVariant, Offset(x - w / 2, yy), Offset(x + w / 2, yy), strokeWidth = 1.5f)
                if (major && i != 0) {  // numbers as on a scale, with shadow against a bright subject
                    val text = measurer.measure(String.format(Locale.getDefault(), "%d", i / 4),
                        TextStyle(color = cs.onSurface, fontSize = scaleLabelSize,
                            shadow = Shadow(Color.Black, Offset(0f, 1f), blurRadius = 3f)))
                    // Centered on the mark; at the ends of the track pushed inward so that the number is not cut off
                    val top = (yy - text.size.height / 2f).coerceIn(0f, (size.height - text.size.height).coerceAtLeast(0f))
                    drawText(text, topLeft = Offset(x + 9.dp.toPx(), top))
                }
            }
            val mid = size.height / 2f
            drawLine(cs.primary, Offset(x - 11.dp.toPx(), mid), Offset(x + 11.dp.toPx(), mid),
                strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        }
    }
    if (valueLabel != null) {
        // Height of the marker: inner padding 10 + icon 22 + gap 8 + half track, minus half the height of the display
        AnimatedVisibility(labelShown, Modifier.padding(start = 6.dp, top = 10.dp + 22.dp + 8.dp + trackHeight / 2 - 14.dp),
            enter = fadeIn(tween(120)), exit = fadeOut(tween(250))) {
            Box(Modifier.height(28.dp).background(cs.scrim.copy(alpha = 0.45f), NlgShapes.Full)
                .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(valueLabel(value), color = cs.onSurface, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
    }
}

/** Largest font scaling of the scale numbers on the vertical controls. */
private const val SCALE_LABEL_MAX_FONT_SCALE = 1.3f

/** How long the value display at the control stays after the last change. */
private const val VALUE_LABEL_MS = 1200L

private val strongTick = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
    else android.view.HapticFeedbackConstants.VIRTUAL_KEY

/**
 * Dragging on the scale, natural direction: the scale follows the finger, pulling up brings smaller values under
 * the marker. A light tick at every quarter tick, a distinct one at 0 and at the ends of the range.
 */
private fun Modifier.pointerInputDrag(range: ClosedFloatingPointRange<Float>, scale: IntRange, value: () -> Float,
                                      onChange: (Float) -> Unit, view: android.view.View): Modifier =
    this.then(Modifier.pointerInput(range, scale) {
        var v = 0f
        var quarter = 0
        detectVerticalDragGestures(onDragStart = { v = value(); quarter = kotlin.math.floor(v * 4f + 1e-4f).toInt() }) { change, dy ->
            change.consume()
            val before = v
            v = (v + dy / size.height * (scale.last - scale.first)).coerceIn(range.start, range.endInclusive)
            val q = kotlin.math.floor(v * 4f + 1e-4f).toInt()
            val atEnd = v != before && (v == range.start || v == range.endInclusive)
            val crossedZero = (before < 0f && v >= 0f) || (before > 0f && v <= 0f)
            when {
                atEnd || crossedZero -> view.performHapticFeedback(strongTick)
                q != quarter -> view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            quarter = q
            onChange((v * 20f).let { kotlin.math.round(it) } / 20f)  // steps of 0.05
        }
    })

private fun Modifier.pointerInputDoubleTap(onDoubleTap: () -> Unit): Modifier =
    this.then(Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap() }) })

// Icons as simple drawings (no icon library in the app)

private fun DrawScope.drawSun(color: Color) {
    val c = center
    val r = size.minDimension * 0.22f
    drawCircle(color, r, c, style = Stroke(size.minDimension * 0.09f))
    for (i in 0 until 8) {
        val a = Math.toRadians(i * 45.0)
        val d = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat())
        drawLine(color, c + d * (r * 1.55f), c + d * (size.minDimension * 0.48f), strokeWidth = size.minDimension * 0.09f,
            cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawHalfCircle(color: Color) {
    val r = size.minDimension * 0.42f
    drawCircle(color, r, center, style = Stroke(size.minDimension * 0.08f))
    drawArc(color, 90f, 180f, true, Offset(center.x - r, center.y - r), GSize(2 * r, 2 * r))
}

/** Three lines (menu). */
private fun DrawScope.drawMenu(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    for (i in 0 until 3) {
        val y = s * (0.25f + i * 0.25f)
        drawLine(color, Offset(s * 0.14f, y), Offset(s * 0.86f, y), strokeWidth = w, cap = StrokeCap.Round)
    }
}

internal fun DrawScope.drawGear(color: Color) {
    val s = size.minDimension
    for (i in 0 until 8) {
        val a = Math.toRadians(i * 45.0)
        val d = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat())
        drawLine(color, center + d * (s * 0.30f), center + d * (s * 0.48f), strokeWidth = s * 0.14f)
    }
    drawCircle(color, s * 0.32f, center, style = Stroke(s * 0.12f))
    drawCircle(color, s * 0.09f, center)
}

/** Two arrows in a circle (switch camera). */
private fun DrawScope.drawSwitch(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    val r = s * 0.36f
    val box = GSize(2 * r, 2 * r)
    val tl = Offset(center.x - r, center.y - r)
    drawArc(color, 200f, 140f, false, tl, box, style = Stroke(w, cap = StrokeCap.Round))
    drawArc(color, 20f, 140f, false, tl, box, style = Stroke(w, cap = StrokeCap.Round))
    // Arrow tips at the ends (at 340° and 160°)
    for (deg in listOf(340.0, 160.0)) {
        val a = Math.toRadians(deg)
        val tip = Offset(center.x + r * kotlin.math.cos(a).toFloat(), center.y + r * kotlin.math.sin(a).toFloat())
        val dir = Offset(-kotlin.math.sin(a).toFloat(), kotlin.math.cos(a).toFloat())  // direction of travel (clockwise)
        val side = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat())
        val len = s * 0.16f
        drawLine(color, tip, tip - dir * len + side * (len * 0.7f), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(color, tip, tip - dir * len - side * (len * 0.7f), strokeWidth = w, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawSliders(color: Color, fill: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    for ((i, k) in listOf(0.3f, 0.7f, 0.45f).withIndex()) {
        val y = s * (0.2f + i * 0.3f)
        drawLine(color, Offset(s * 0.08f, y), Offset(s * 0.92f, y), strokeWidth = w, cap = StrokeCap.Round)
        drawCircle(fill, s * 0.11f, Offset(s * k, y))
        drawCircle(color, s * 0.11f, Offset(s * k, y), style = Stroke(w))
    }
}

/**
 * HDR in the header (docs/16 §4.1): shows what the next capture does; tapping opens the choice of the mode.
 * Automatic: only a hint at more than the usual series, otherwise "HDR Auto". Chosen by hand: light background.
 */
/** From this night weight on "HDR aus" (HDR off) points out that a series at night saves a lot of noise. */
private const val NIGHT_HINT = 0.5

@Composable
private fun HdrChip(c: ViewfinderController, mode: HdrMode, onMode: (HdrMode) -> Unit) {
    val plan = c.hdrPlan
    val frames = minOf(plan.frames, ViewfinderController.BURST_FRAMES) + plan.trailing
    val text = when {
        plan.method == HdrMethod.SERIES_HIGHLIGHTS -> stringResource(R.string.viewfinder_hdr_highlights)
        plan.method == HdrMethod.BRACKET -> stringResource(R.string.viewfinder_hdr_bracket)
        // HDR off, but at night a series against noise (HdrPolicy.nightSeries): "Nacht ×N" (night ×N) instead of "HDR …"
        mode == HdrMode.OFF && plan.method == HdrMethod.SERIES -> stringResource(R.string.viewfinder_night_series, frames)
        plan.method == HdrMethod.SERIES && (plan.underEv > 0.0 || plan.trailing > 0 || mode != HdrMode.AUTO) ->
            stringResource(R.string.viewfinder_hdr_series, frames)
        mode == HdrMode.AUTO -> stringResource(R.string.viewfinder_hdr_auto)
        c.night >= NIGHT_HINT -> stringResource(R.string.viewfinder_hdr_off_night)  // night: HDR would bring a lot
        else -> stringResource(R.string.viewfinder_hdr_off)
    }
    // Highlighted only when HDR is switched on by hand; "HDR aus" (HDR off) does not look active (docs/28 §2.1)
    val manual = mode != HdrMode.AUTO && mode != HdrMode.OFF
    var open by remember { mutableStateOf(false) }
    var modes by remember { mutableStateOf(emptyList<HdrMode>()) }
    val describe = stringResource(R.string.viewfinder_hdr_choose)
    Box {
        HeaderChip(text, onClick = { modes = c.hdrModes(); open = true }, Modifier.testTag("hdr_chip"), active = manual,
            onClickLabel = describe)
        SystemDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            modes.forEach { m ->
                DropdownMenuItem(
                    text = { Text(stringResource(hdrLabel(m)), fontWeight = if (m == mode) FontWeight.Medium else null) },
                    trailingIcon = { if (m == mode) Text("✓") },
                    onClick = { open = false; if (m != mode) onMode(m) })
            }
        }
    }
}

/**
 * HDR in simple mode: "HDR Auto" or "HDR aus" (HDR off), a tap switches. Own setting (AppSettings.hdrSimpleOff): the
 * HDR choice from Pro (series, bracket) stays.
 */
@Composable
private fun HdrToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    val describe = stringResource(R.string.viewfinder_hdr_toggle)
    val text = stringResource(if (on) R.string.viewfinder_hdr_auto else R.string.viewfinder_hdr_off)
    HeaderChip(text, onClick = { onChange(!on) }, Modifier.testTag("hdr_toggle"),
        onClickLabel = describe)
}

private fun hdrLabel(m: HdrMode): Int = when (m) {
    HdrMode.AUTO -> SettingsR.string.set_hdr_auto
    HdrMode.SERIES -> SettingsR.string.set_hdr_series
    HdrMode.SERIES_HIGHLIGHTS -> SettingsR.string.set_hdr_series_highlights
    HdrMode.BRACKET -> SettingsR.string.set_hdr_bracket
    HdrMode.OFF -> SettingsR.string.set_hdr_off
}
