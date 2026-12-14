package app.nlg.feature.viewfinder

import app.nlg.core.design.NlgShapes
import app.nlg.core.design.nlgSliderColors
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Slider
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import app.nlg.core.presets.FilmFamilies
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.UserPreset
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import app.nlg.core.design.PRESET_KIND_GAP
import app.nlg.core.design.PRESET_KIND_ICON
import app.nlg.core.design.PresetKindIcon
import kotlin.math.abs

/**
 * Carousel entry: name, chosen?, choice, factory (long press), [look] for pre-baking; [isNew] = "+ Neu" (+ New),
 * never changes the look. [user]: own preset, marked with the person icon; bundled films carry no
 * icon (the former lock was on all of them and said nothing).
 */
internal class CarouselEntry(val name: String, val selected: Boolean, val isNew: Boolean, val look: FilmSelection?,
                             val choose: () -> Unit, val longPress: () -> Unit, val user: Boolean = false)

/** Neighbors of [center] up to [radius], nearest first (+1, −1, +2, −2 …), within 0 until [count]. */
internal fun neighborOrder(center: Int, radius: Int, count: Int): List<Int> =
    (1..radius).flatMap { d -> listOf(center + d, center - d) }.filter { it in 0 until count }

/** Position of a visible entry along the bar in pixels. */
internal data class ItemSpan(val index: Int, val offset: Int, val size: Int)

/** Index of the entry whose center is nearest to [center] (the candidate, docs/17 §3); null without entries. */
internal fun carouselCenter(items: List<ItemSpan>, center: Float): Int? =
    items.minByOrNull { abs(it.offset + it.size / 2f - center) }?.index

/** How long an entry must stay in the center before the viewfinder bakes it while swiping (docs/17 §4.2). */
internal const val CANDIDATE_SETTLE_MS = 80L

/** How long the bar must stand still before it counts as snapped (gap between dragging and fling). */
private const val SETTLE_CHECK_MS = 60L

private val LazyListState.viewportCenter: Float
    get() = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f

/** Bring entry [index] to the center; animated if it is already visible. */
private suspend fun LazyListState.centerOn(index: Int, animate: Boolean) {
    val visible = layoutInfo.visibleItemsInfo.any { it.index == index }
    if (!visible) scrollToItem(index)
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val delta = item.offset + item.size / 2f - viewportCenter
    if (abs(delta) < 1f) return
    if (visible && animate) animateScrollBy(delta) else scrollBy(delta)
}

/** Whether the user is currently moving the bar (dragging and the fling afterwards), not the program. */
private class CarouselGesture {
    var user = false
}

/**
 * Preset carousel (docs/17): own presets, then all films, at the end "+ Neu" (+ New). The pill stands fixed in the center,
 * the entry there is the choice; the viewfinder follows it already while swiping. Tapping brings an entry to the center,
 * a long press opens the Presets Factory (docs/15 §2).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PresetCarousel(c: ViewfinderController, f: FilmState, hints: HintState,
                            onFactory: (FactoryMode, UserPreset?, String?) -> Unit) {
    val userPresets = remember(f.presetsVersion) { c.filmLibrary.userPresets.all() }
    // One entry per film simulation (docs/21): families combined, variants not. If another member is
    // chosen (e.g. Warm 800 in the factory), the entry carries its name and is not rechosen when swiping.
    // The other entries show the last chosen member of their family (LookMemory), otherwise the representative.
    val films = remember { c.filmLibrary.carouselFilms }
    val newLabel = stringResource(R.string.factory_new_entry)
    // Strength below 100 % small behind the name of the choice (docs/27 §3.1)
    val strength = f.settings?.strength ?: 1f
    fun named(name: String, chosen: Boolean) =
        if (chosen && abs(strength - 1f) >= 0.005f) "$name · ${kotlin.math.round(strength * 100f).toInt()} %" else name
    val cur = f.selected
    val userPreset = f.userPreset
    // Bar entry for the chosen film: once per choice instead of once per film in the loop
    val curCarousel = remember(c, cur) { cur?.let { c.filmLibrary.carouselFilmFor(it) } }
    // Key: everything that flows into the entries (also the callbacks they hold on to)
    val entries = remember(c, f, userPresets, films, cur, userPreset, curCarousel, strength, newLabel, onFactory,
        f.filter, f.aging, f.adjustments) {
        userPresets.map { p ->
            CarouselEntry(named(p.name, userPreset == p.id), userPreset == p.id, false, c.presetLook(p), { f.chooseUser(p) },
                { onFactory(FactoryMode.EDIT, p, null) }, user = true)
        } + films.map { film ->
            val here = userPreset == null && cur != null && curCarousel?.id == film.id
            val shown = if (here) c.filmLibrary.film(cur!!) else f.carouselMember(film)
            CarouselEntry(named(shown.name, here), here, false, f.barLook(shown.id),
                { if (!(f.userPreset == null && f.selected == shown.id)) f.chooseFilm(shown.id) },
                { onFactory(FactoryMode.NEW, null, shown.id) })
        } + CarouselEntry(newLabel, false, true, null, { onFactory(FactoryMode.NEW, null, null) },
            { onFactory(FactoryMode.NEW, null, null) })
    }
    // Read only in effects and callbacks: read in the composition, writing triggers an endless loop on every pass
    val current by rememberUpdatedState(entries)
    val selectedIndex = entries.indexOfFirst { it.selected }

    val list = rememberLazyListState()
    val gesture = remember { CarouselGesture() }
    var strengthOpen by remember { mutableStateOf(false) }
    var strengthTouch by remember { mutableStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = LocalHapticFeedback.current
    val candidate by remember {
        derivedStateOf { carouselCenter(list.layoutInfo.visibleItemsInfo.map { ItemSpan(it.index, it.offset, it.size) }, list.viewportCenter) }
    }
    /** Pre-bake neighbors of [center] (docs/17 §4.3); "+ Neu" (+ New) has no look. */
    fun prebakeAround(center: Int, radius: Int) {
        if (center < 0) return
        c.prebake(neighborOrder(center, radius, current.size).mapNotNull { current[it].look })
    }
    val candidateSize by remember {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == candidate }?.size ?: 0 }
    }

    // ISO gesture (docs/17 §3.1): pressing on the pill and dragging vertically changes the sensitivity of the family
    // (upward higher, user's wish on the Pixel). While dragging, the scale of the steps stands above the pill,
    // the highest on top: the marker follows the finger.
    // Steps and position of the marker (index, continuous with the finger)
    var isoDrag by remember { mutableStateOf<Pair<List<FilmLibrary.Film>, Float>?>(null) }
    val view = LocalView.current
    val allFilms = c.filmLibrary.films
    val speedUpLabel = stringResource(R.string.carousel_speed_up)
    val speedDownLabel = stringResource(R.string.carousel_speed_down)
    val speedOnlyFilms = stringResource(R.string.carousel_speed_films_only)
    /** Sensitivity steps for the choice; empty for own presets and films without a family. */
    fun ladder(): List<FilmLibrary.Film> {
        val id = f.selected ?: return emptyList()
        if (f.userPreset != null) return emptyList()
        return FilmFamilies.speedLadder(id, allFilms).takeIf { it.size > 1 }.orEmpty()
    }
    /** Choose step [steps] from [from]; returns whether the film changed. */
    fun chooseSpeed(from: String, steps: Int): Boolean {
        val target = FilmFamilies.speedStep(from, steps, allFilms) ?: return false
        if (target.id == f.selected) return false
        f.chooseSpeed(target.id)
        return true
    }

    // Dragging begins: from now on the viewfinder follows the center; the direct neighbors are pre-baked
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) {
                gesture.user = true
                prebakeAround(current.indexOfFirst { e -> e.selected }, 1)
            }
        }
    }
    // While swiping: tick per entry. Pre-baked looks immediately, others only when they stay briefly in the center
    LaunchedEffect(list) {
        snapshotFlow { candidate }.filterNotNull().distinctUntilChanged().collectLatest { i ->
            if (!gesture.user || !list.isScrollInProgress) return@collectLatest
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            val e = current.getOrNull(i)?.takeIf { !it.isNew && !it.selected } ?: return@collectLatest
            if (e.look?.let(c::isPrebaked) != true) delay(CANDIDATE_SETTLE_MS)
            if (gesture.user && list.isScrollInProgress && candidate == i) current.getOrNull(i)?.takeIf { !it.selected }?.choose()
        }
    }
    // Snapped: the center is the choice, its name appears once as a hint. Between letting go and snapping
    // the list briefly reports "stands" (idle); only when it has stood for a while does it count as snapped.
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.distinctUntilChanged().collectLatest { scrolling ->
            if (scrolling || !gesture.user) return@collectLatest
            delay(SETTLE_CHECK_MS)
            if (list.isScrollInProgress) return@collectLatest
            gesture.user = false
            val i = candidate ?: return@collectLatest
            val e = current.getOrNull(i) ?: return@collectLatest
            if (e.isNew) return@collectLatest
            if (!e.selected) e.choose()
            hints.show(e.name)
            prebakeAround(i, 2)
        }
    }
    // Choice from outside (start, full view, factory, tapping): bar there, without baking intermediate states
    var synced by remember { mutableStateOf(false) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex < 0 || gesture.user) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.viewportSize.width }.first { it > 0 }
        list.centerOn(selectedIndex, animate = synced)
        synced = true
    }

    val position = candidate?.let { i -> entries.getOrNull(i) }?.let { e ->
        stringResource(R.string.carousel_position, e.name, (candidate ?: 0) + 1, entries.size)
    }.orEmpty()
    val nextLabel = stringResource(R.string.carousel_next)
    val previousLabel = stringResource(R.string.carousel_previous)
    fun step(delta: Int): Boolean {
        val from = if (selectedIndex >= 0) selectedIndex else 0
        val e = current.getOrNull((from + delta).coerceIn(0, current.lastIndex - 1)) ?: return false
        if (!e.selected) e.choose()
        hints.show(e.name)
        return true
    }

    // Strength control above the bar: closes after STRENGTH_IDLE_MS without touch, when swiping and when releasing the shutter
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (it && gesture.user) strengthOpen = false } }
    val shot by c.capture.state.collectAsState()
    LaunchedEffect(shot) { if (shot is CaptureState.Capturing) strengthOpen = false }
    // With TalkBack (touch exploration) the control stays open: in 3 s one does not find it there
    val a11y = remember { context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) }
    LaunchedEffect(strengthOpen, strengthTouch) {
        if (strengthOpen && a11y?.isTouchExplorationEnabled != true) { delay(STRENGTH_IDLE_MS); strengthOpen = false }
    }
    Column(Modifier.fillMaxWidth()) {
    if (strengthOpen && f.settings != null) {
        val label = stringResource(R.string.viewfinder_strength)
        StrengthSlider(strength, label, onTouch = { strengthTouch++ }, onHint = { v ->
            hints.show(context.getString(R.string.viewfinder_strength_hint, kotlin.math.round(v * 100f).toInt()))
        }) { v -> f.settings?.let { f.change(it.copy(strength = v)) } }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp).testTag("preset_carousel")
        .semantics {
            stateDescription = position
            customActions = listOf(CustomAccessibilityAction(nextLabel) { step(1) },
                CustomAccessibilityAction(previousLabel) { step(-1) }) +
                if (ladder().isEmpty()) emptyList() else listOf(
                    CustomAccessibilityAction(speedUpLabel) {
                        f.selected?.let { id -> chooseSpeed(id, 1).also { if (it) f.selected?.let { s -> hints.show(c.filmLibrary.film(s).name) } } } ?: false
                    },
                    CustomAccessibilityAction(speedDownLabel) {
                        f.selected?.let { id -> chooseSpeed(id, -1).also { if (it) f.selected?.let { s -> hints.show(c.filmLibrary.film(s).name) } } } ?: false
                    })
        }
        .pointerInput(c, f) {
            val stepPx = ISO_STEP.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Only on the pill (center of the bar, width of the entry there)
                if (kotlin.math.abs(down.position.x - size.width / 2f) > maxOf(candidateSize / 2f, 24.dp.toPx())) return@awaitEachGesture
                var total = Offset.Zero
                var vertical = false
                val start = f.selected
                val steps0 = ladder()
                var last = 0
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) {
                        if (vertical) ch.consume()  // no tap after dragging
                        break
                    }
                    if (!vertical) {
                        total += ch.positionChange()
                        if (total.getDistance() < viewConfiguration.touchSlop) continue
                        if (kotlin.math.abs(total.y) <= kotlin.math.abs(total.x)) return@awaitEachGesture  // swiping the bar
                        vertical = true
                        if (steps0.isEmpty() || start == null) {
                            if (f.userPreset != null) hints.show(speedOnlyFilms)
                        } else {
                            isoDrag = steps0 to steps0.indexOfFirst { it.id == start }.toFloat()
                            // Pre-bake neighboring steps so that the viewfinder follows immediately (docs/17 §4.3)
                            c.prebake(steps0.filter { it.id != start }.mapNotNull { f.lookWith(it.id) })
                        }
                    }
                    ch.consume()
                    if (start == null || steps0.isEmpty()) continue
                    // Marker follows the finger continuously (upward higher); the step changes as soon as it is
                    // half above the next number. One row of the scale is exactly ISO_STEP high.
                    val startIndex = steps0.indexOfFirst { it.id == start }
                    val pos = (startIndex - (ch.position.y - down.position.y) / stepPx).coerceIn(0f, steps0.lastIndex.toFloat())
                    isoDrag = steps0 to pos
                    val steps = kotlin.math.round(pos).toInt() - startIndex
                    if (steps == last) continue
                    last = steps
                    if (chooseSpeed(start, steps)) {
                        val i = startIndex + steps
                        if (i == 0 || i == steps0.lastIndex) view.performHapticFeedback(isoEndTick)
                        else haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                }
                if (isoDrag != null) {
                    isoDrag = null
                    f.selected?.let { hints.show(c.filmLibrary.film(it).name) }
                }
            }
        }, contentAlignment = Alignment.Center) {
        // Sensitivity scale above the pill while the ISO gesture runs
        isoDrag?.let { (steps, pos) ->
            val above = with(LocalDensity.current) { (48.dp + 8.dp).roundToPx() }
            Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -above)) { IsoScale(steps, pos) }
        }
        // Fixed pill in the center; width follows the name there. "+ Neu" (+ New) only outlined (does not change the look).
        val density = LocalDensity.current
        val pillWidth by animateDpAsState(with(density) { candidateSize.toDp() }, label = "pill")
        val newInCenter = candidate?.let { entries.getOrNull(it)?.isNew } == true
        val pillShape = NlgShapes.Full
        Box(Modifier.width(pillWidth).height(40.dp).then(
            if (newInCenter) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface, pillShape) else Modifier.background(MaterialTheme.colorScheme.primary, pillShape)))
        val scope = rememberCoroutineScope()
        // Margin such that also the first and the last entry can get their center under the pill (half the width
        // of the bar minus half the width of the entry). The widths come from the text, not from the display: when
        // coming back the first entry is not visible, a margin corrected afterwards shifted the whole
        // list against the pill (seen on the Pixel).
        val textStyle = MaterialTheme.typography.titleMedium
        val measurer = rememberTextMeasurer()
        // The icon of own presets is part of the width; films and "+ Neu" (+ New) have none
        fun itemWidth(e: CarouselEntry?) = e?.let {
            with(density) { measurer.measure(it.name, textStyle).size.width.toDp() } + ITEM_PADDING * 2 +
                if (it.user) PRESET_KIND_ICON + PRESET_KIND_GAP else 0.dp
        } ?: 0.dp
        // Only fully visible entries are there for TalkBack: cut-off ones at the edge it reported as an empty "Button"
        val fullyVisible by remember {
            derivedStateOf {
                val info = list.layoutInfo
                info.visibleItemsInfo.filter { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
                    .map { it.index }.toSet()
            }
        }
        val ownLabel = stringResource(R.string.carousel_kind_user)
        val strengthLabel = stringResource(R.string.carousel_open_strength)
        val factoryLabel = stringResource(R.string.viewfinder_open_factory)
        val filmLabel = stringResource(R.string.carousel_kind_film)
        val first = entries.firstOrNull()
        val last = entries.lastOrNull()
        val start = remember(first?.name, first?.isNew, textStyle, maxWidth) { (maxWidth / 2 - itemWidth(first) / 2).coerceAtLeast(0.dp) }
        val end = remember(last?.name, last?.isNew, textStyle, maxWidth) { (maxWidth / 2 - itemWidth(last) / 2).coerceAtLeast(0.dp) }
        LazyRow(Modifier.fillMaxSize().fadingEdges(), state = list,
            contentPadding = PaddingValues(start = start, end = end),
            flingBehavior = rememberSnapFlingBehavior(list, ViewportCenter),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(entries) { i, e ->
                val dark = i == candidate && !e.isNew
                val color = if (dark) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier
                        .then(if (i in fullyVisible) Modifier.semantics {
                            if (!e.isNew) stateDescription = if (e.user) ownLabel else filmLabel
                            selected = e.selected
                        } else Modifier.clearAndSetSemantics {})
                        .clip(NlgShapes.Full)
                        .combinedClickable(onClickLabel = if (e.selected) strengthLabel else null,
                            onLongClickLabel = if (e.isNew) null else factoryLabel, onLongClick = e.longPress) {
                            when {
                                e.isNew -> e.choose()
                                e.selected -> {  // tap on the choice: control for the strength (docs/27 §3.1)
                                    scope.launch { list.centerOn(i, animate = true) }
                                    strengthOpen = !strengthOpen
                                }
                                else -> { e.choose(); hints.show(e.name); prebakeAround(i, 2) }
                            }
                        }
                        .padding(horizontal = ITEM_PADDING, vertical = 8.dp)) {
                    if (e.user) {
                        PresetKindIcon(true, color.copy(alpha = 0.8f))
                        Spacer(Modifier.width(PRESET_KIND_GAP))
                    }
                    Text(e.name, color = color, style = textStyle)
                }
            }
        }
    }
    }
}

/**
 * Scale of the ISO gesture (docs/17 §3.1): steps from the top (highest) to the bottom, each row exactly [ISO_STEP] high. The
 * marker stands at [pos] (index, continuous) and so follows the finger; the nearest step is highlighted.
 */
@Composable
private fun IsoScale(steps: List<FilmLibrary.Film>, pos: Float) {
    val chosen = kotlin.math.round(pos).toInt()
    val top = steps.lastIndex
    Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, NlgShapes.Full)
        .padding(vertical = 6.dp, horizontal = 4.dp).width(ISO_SCALE_WIDTH).height(ISO_STEP * steps.size)
        .testTag("preset_iso_scale")) {
        Box(Modifier.offset(y = ISO_STEP * (top - pos)).fillMaxWidth().height(ISO_STEP)
            .background(MaterialTheme.colorScheme.primary, NlgShapes.Full))
        for (i in steps.indices) {
            Box(Modifier.offset(y = ISO_STEP * (top - i)).fillMaxWidth().height(ISO_STEP), contentAlignment = Alignment.Center) {
                Text(steps[i].speed?.toString() ?: steps[i].name, style = MaterialTheme.typography.labelLarge,
                    color = if (i == chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

private val ISO_SCALE_WIDTH = 64.dp

/** Travel per step of the ISO gesture. */
private val ISO_STEP = 28.dp

/** Distinct tick at the highest and lowest step of the ISO gesture. */
private val isoEndTick = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
    else android.view.HapticFeedbackConstants.VIRTUAL_KEY

/**
 * Strength of the preset (docs/27 §3.1): 0 … 200 %, detents in 25 % steps with a light tick, double tap sets
 * to 100 %. TalkBack reads "Stärke des Presets, 70 Prozent" (preset strength, 70 percent) (progress of the control).
 */
@Composable
private fun StrengthSlider(value: Float, label: String, onTouch: () -> Unit, onHint: (Float) -> Unit, onChange: (Float) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(value)
    val reset = stringResource(R.string.viewfinder_strength_reset)
    Slider(value = value, colors = nlgSliderColors(), valueRange = 0f..2f,
        onValueChange = { raw ->
            onTouch()
            val snapped = STRENGTH_DETENTS.firstOrNull { abs(it - raw) < 0.025f } ?: raw
            if (snapped in STRENGTH_DETENTS && snapped != current) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onChange(snapped)
            onHint(snapped)
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(40.dp).testTag("preset_strength")
            .semantics {
                contentDescription = label
                // Double tap sets to 100 %; for TalkBack as its own action
                customActions = listOf(CustomAccessibilityAction(reset) { onTouch(); onChange(1f); onHint(1f); true })
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onTouch(); onChange(1f); onHint(1f) }) })
}

private val STRENGTH_DETENTS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val STRENGTH_IDLE_MS = 3_000L

/**
 * Snapping centered under the pill. SnapPosition.Center aims at the middle between the margins; these are here
 * unequal (margin depending on first and last name, e.g. long own preset at the front, "+ Neu" (+ New) at the back), then the
 * entry snapped in next to the pill by half the difference (seen on the Pixel, 2026-11-07). The offset counts from the end of the
 * front margin, so the middle of the bar lies at layoutSize / 2 − beforeContentPadding.
 */
internal object ViewportCenter : SnapPosition {
    override fun position(layoutSize: Int, itemSize: Int, beforeContentPadding: Int, afterContentPadding: Int,
                          itemIndex: Int, itemCount: Int): Int = layoutSize / 2 - beforeContentPadding - itemSize / 2
}

/** Inner padding of an entry left and right (part of the width that is centered under the pill). */
private val ITEM_PADDING = 16.dp

/** Names paler toward the edge (≈ 15 % per side). */
private fun Modifier.fadingEdges(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.15f to Color.Black, 0.85f to Color.Black,
            1f to Color.Transparent), blendMode = BlendMode.DstIn)
    }
