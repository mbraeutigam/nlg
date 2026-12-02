package app.nlg.feature.viewfinder

import app.nlg.core.design.NlgShapes
import app.nlg.core.design.nlgSliderColors
import app.nlg.core.design.HeaderChip
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.nlg.core.lookui.FilmPicker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.nlg.core.media.ExposurePose
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.nlg.core.media.Roll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Film roll (docs/23) and long exposure (docs/25) in the viewfinder

/**
 * "Rolle" (roll): without a roll a tap opens loading, with a roll it shows the counter and the menu. [inMenu]: as a row in the
 * viewfinder menu instead of a chip in the header (there the chip appears only while a roll is loaded).
 */
@Composable
internal fun RollChip(c: ViewfinderController, inMenu: Boolean = false) {
    val roll = c.roll
    val scope = rememberCoroutineScope()
    var sheet by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<RollAction?>(null) }
    val text = roll?.let { stringResource(R.string.roll_counter, it.exposed, it.length) } ?: stringResource(R.string.roll_chip)
    // TalkBack: "Roll, 12 of 36 exposed" instead of "12/36"
    val described = roll?.let { stringResource(R.string.roll_counter_a11y, it.exposed, it.length) }
    // Lock screen: a locked phone must not rewind or discard the roll
    val locked = app.nlg.core.design.LocalSecureSince.current != null
    Box(if (inMenu) Modifier.fillMaxWidth() else Modifier) {
        val clickLabel = stringResource(if (roll == null) R.string.roll_load else R.string.roll_menu)
        val open = { if (roll == null) sheet = true else menu = true }
        val a11y = described?.let { d -> Modifier.semantics { contentDescription = d } } ?: Modifier
        if (inMenu) MenuValueRow(stringResource(R.string.roll_chip), roll?.let { text } ?: stringResource(R.string.roll_none),
            { drawCanister(it) }, "menu_roll", clickLabel, a11y, open)
        else HeaderChip(text, onClick = open, Modifier.testTag("roll_chip").then(a11y), active = roll != null,
            onClickLabel = clickLabel)
        MenuAnchor(inMenu) {
            SystemDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.roll_rewind)) }, enabled = !locked,
                    onClick = { menu = false; confirm = RollAction.REWIND })
                DropdownMenuItem(text = { Text(stringResource(R.string.roll_discard)) }, enabled = !locked,
                    onClick = { menu = false; confirm = RollAction.DISCARD })
            }
        }
    }
    if (sheet) LoadRollSheet(c, onDismiss = { sheet = false }) { film, output, length, push ->
        sheet = false
        scope.launch { runCatching { c.loadRoll(film, output, length, push) } }
    }
    confirm?.let { action ->
        SystemAlertDialog(onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (action == RollAction.REWIND) R.string.roll_rewind_title else R.string.roll_discard_title)) },
            text = { Text(stringResource(if (action == RollAction.REWIND) R.string.roll_rewind_text else R.string.roll_discard_text,
                roll?.exposed ?: 0)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (action == RollAction.REWIND) scope.launchLogged { c.rewindRoll() } else scope.launchLogged { c.discardRoll() }
                }) { Text(stringResource(if (action == RollAction.REWIND) R.string.roll_rewind_confirm else R.string.roll_discard_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.roll_cancel)) } })
    }
    // Full roll: offer to develop (docs/23 §2.3). Only from the header chip: with the menu open in Pro there are two
    // RollChips, and two dialogs could start the rewind twice.
    if (!inMenu && roll != null && roll.full) {
        SystemAlertDialog(onDismissRequest = {},
            title = { Text(stringResource(R.string.roll_full_title)) },
            text = { Text(stringResource(R.string.roll_full_text, roll.length)) },
            confirmButton = { TextButton(onClick = { scope.launchLogged { c.rewindRoll() } }) { Text(stringResource(R.string.roll_develop)) } })
    }
}

private enum class RollAction { REWIND, DISCARD }

/** Launch from a click: errors (e.g. full storage, engine) are logged instead of ending the app. */
internal fun CoroutineScope.launchLogged(block: suspend () -> Unit) = launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        android.util.Log.w("nlg.viewfinder", "Action failed", t)
    }
}

/** Load a roll (docs/23 §2.1): film, length, push/pull. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoadRollSheet(c: ViewfinderController, onDismiss: () -> Unit, onLoad: (String, String, Int, Double) -> Unit) {
    val films = remember { c.filmLibrary.films.filter { it.type.isNotEmpty() } }
    var film by remember { mutableStateOf(c.selectedFilm?.let { id -> films.firstOrNull { it.id == id } } ?: films.first()) }
    var length by remember { mutableStateOf(36) }
    var push by remember { mutableStateOf(0.0) }
    SystemBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.roll_load_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.roll_load_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Label(stringResource(R.string.roll_film))
            // Like preset bar and factory: family by color, then sensitivity (docs/28 §3.2); without variants
            FilmPicker(c.filmLibrary, film.id, onSelect = { id -> films.firstOrNull { it.id == id }?.let { film = it } },
                tagPrefix = "roll_film_", include = { it.type.isNotEmpty() })
            Label(stringResource(R.string.roll_length))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Roll.LENGTHS.forEach { n -> FilterChip(selected = n == length, onClick = { length = n }, label = { Text(n.toString()) }) }
            }
            Label(stringResource(R.string.roll_push))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Roll.PUSHES.forEach { p ->
                    FilterChip(selected = p == push, onClick = { push = p }, label = { Text(pushLabel(p)) })
                }
            }
            Spacer(Modifier.height(4.dp))
            Button(onClick = { onLoad(film.id, film.defaultOutput, length, push) }, modifier = Modifier.fillMaxWidth()
                .testTag("roll_load")) { Text(stringResource(R.string.roll_load_confirm)) }
        }
    }
}

@Composable
private fun Label(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun pushLabel(p: Double): String = when {
    p > 0 -> stringResource(R.string.roll_push_plus, p.toInt())
    p < 0 -> stringResource(R.string.roll_pull, p.toInt())
    else -> stringResource(R.string.roll_push_normal)
}

/** Bar instead of the preset carousel: the roll's film is fixed (docs/23 §6). */
@Composable
internal fun RollBar(c: ViewfinderController, roll: Roll) {
    val name = runCatching { c.filmLibrary.film(roll.film).name }.getOrDefault(roll.film)
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Canvas(Modifier.size(width = 28.dp, height = 22.dp)) { drawCanister(cs.onSurface, cs.surfaceContainerHighest) }
        Spacer(Modifier.width(12.dp))
        Text(name, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.roll_frame_of, roll.nextFrame.coerceAtMost(roll.length), roll.length),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (roll.push != 0.0) {
            Spacer(Modifier.width(12.dp))
            Text(pushLabel(roll.push), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.background(MaterialTheme.colorScheme.primary, NlgShapes.S).padding(horizontal = 6.dp, vertical = 2.dp))
        }
    }
}


/** Instead of the last photo: film canister with counter (no view until developing). */
@Composable
internal fun RollCanister(roll: Roll, onClick: () -> Unit) {
    val label = stringResource(R.string.roll_counter_a11y, roll.exposed, roll.length)
    val clickLabel = stringResource(R.string.roll_open_gallery)
    val cs = MaterialTheme.colorScheme
    Box(Modifier.size(56.dp).clip(NlgShapes.M).background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .clickable(onClickLabel = clickLabel, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size(width = 24.dp, height = 18.dp)) { drawCanister(cs.onSurface, cs.surfaceContainerHighest) }
            Text(roll.exposed.toString(), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Film canister: body with caps and pulled-out tongue. */
internal fun DrawScope.drawCanister(color: Color, fill: Color) {
    val w = size.width
    val h = size.height
    val body = w * 0.55f
    drawRoundRect(color, Offset(0f, h * 0.08f), Size(body, h * 0.84f), CornerRadius(w * 0.06f))
    drawRect(fill, Offset(w * 0.06f, h * 0.22f), Size(body - w * 0.12f, h * 0.56f))
    drawRect(color, Offset(body, h * 0.30f), Size(w - body, h * 0.40f))
}

/**
 * Chip "Lang" (long) (docs/25 §2): duration and kind of the long exposure. 15 s and 30 s only on a tripod (phone calm).
 */
@Composable
internal fun LongChip(c: ViewfinderController) {
    if (!c.longAvailable) return
    val plan = c.longPlan
    var open by remember { mutableStateOf(false) }
    val text = plan?.let { stringResource(R.string.long_chip_on, durationLabel(it.durationS)) + if (it.trails) " ✦" else "" }
        ?: stringResource(R.string.long_chip)
    Box {
        HeaderChip(text, onClick = { open = true }, Modifier.testTag("long_chip"), active = plan != null,
            onClickLabel = stringResource(R.string.long_choose))
        SystemDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.long_off), fontWeight = if (plan == null) FontWeight.Medium else null) },
                trailingIcon = { if (plan == null) Text("✓") },
                onClick = { open = false; c.longPlan = null })
            val durations = LONG_DURATIONS + if (c.steady) LONG_TRIPOD else emptyList()
            durations.forEach { d ->
                DropdownMenuItem(text = { Text(durationLabel(d), fontWeight = if (plan?.durationS == d) FontWeight.Medium else null) },
                    trailingIcon = { if (plan?.durationS == d) Text("✓") },
                    onClick = { open = false; c.longPlan = LongPlan(d, trails = plan?.trails ?: false) })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.long_smooth), fontWeight = if (plan?.trails == false) FontWeight.Medium else null) },
                trailingIcon = { if (plan?.trails == false) Text("✓") },
                onClick = { open = false; c.longPlan = (plan ?: LongPlan(2.0)).copy(trails = false) })
            DropdownMenuItem(text = { Text(stringResource(R.string.long_trails), fontWeight = if (plan?.trails == true) FontWeight.Medium else null) },
                trailingIcon = { if (plan?.trails == true) Text("✓") },
                onClick = { open = false; c.longPlan = (plan ?: LongPlan(2.0)).copy(trails = true) })
        }
    }
    // A tripod value without a tripod falls back to 8 s
    LaunchedEffect(c.steady) {
        val p = c.longPlan
        if (!c.steady && p != null && p.durationS > LONG_DURATIONS.last()) c.longPlan = p.copy(durationS = LONG_DURATIONS.last())
    }
}

private val LONG_DURATIONS = listOf(0.5, 1.0, 2.0, 4.0, 8.0)
private val LONG_TRIPOD = listOf(15.0, 30.0)

private fun durationLabel(s: Double): String = if (s < 1.0) "½ s" else "${s.toInt()} s"

/**
 * In the viewfinder menu the selection opens at the bottom right of the row (below the value) so that it does not pop up across the whole
 * width; as a header chip the anchor stays unchanged.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.MenuAnchor(inMenu: Boolean, content: @Composable () -> Unit) {
    if (inMenu) Box(Modifier.align(Alignment.BottomEnd).padding(end = 24.dp)) { content() } else content()
}

// --- Double exposure (docs/26) ------------------------------------------------------------------------------

/**
 * "2×": choose mode (off, 2×, 3×); after the first exposure "2× · 2/2" (next exposure). [inMenu]: as a row in the
 * viewfinder menu instead of a chip in the header (there the chip appears only while the mode is on).
 */
@Composable
internal fun DoubleChip(c: ViewfinderController, inMenu: Boolean = false) {
    val n = c.doubleCount
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    val text = when {
        n == null -> stringResource(R.string.double_chip)
        c.doubleDone > 0 -> stringResource(R.string.double_chip_progress, n, c.doubleDone + 1, n)
        else -> stringResource(R.string.double_chip_on, n)
    }
    Box(if (inMenu) Modifier.fillMaxWidth() else Modifier) {
        val clickLabel = stringResource(R.string.double_choose)
        if (inMenu) MenuValueRow(stringResource(R.string.double_title), if (n == null) stringResource(R.string.double_off) else text,
            { drawDouble(it) }, "menu_double", clickLabel) { open = true }
        else HeaderChip(text, onClick = { open = true }, Modifier.testTag("double_chip"), active = n != null, onClickLabel = clickLabel)
        MenuAnchor(inMenu) {
            SystemDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.double_off), fontWeight = if (n == null) FontWeight.Medium else null) },
                    trailingIcon = { if (n == null) Text("✓") },
                    onClick = {
                        open = false
                        if (c.doubleDone > 0) confirmOff = true else scope.launchLogged { c.setDoubleMode(null) }
                    })
                listOf(2, 3).forEach { k ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.double_chip_on, k), fontWeight = if (n == k) FontWeight.Medium else null) },
                        trailingIcon = { if (n == k) Text("✓") },
                        enabled = c.doubleDone == 0 || n == k,  // started image: number stays
                        onClick = { open = false; scope.launchLogged { c.setDoubleMode(k) } })
                }
            }
        }
    }
    if (confirmOff) DiscardDialog(c.doubleDone, onDismiss = { confirmOff = false }) {
        confirmOff = false
        scope.launchLogged { c.setDoubleMode(null) }
    }
}

/**
 * Bar during a started image (docs/26 §2.3): weighting of the exposures and discard. Replaces the
 * preset carousel, because the film of the first exposure applies to all.
 */
@Composable
internal fun DoubleBar(c: ViewfinderController) {
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val b = c.doubleBalance
    val state = when {
        b > 0.05f -> stringResource(R.string.double_balance_last, b)
        b < -0.05f -> stringResource(R.string.double_balance_first, -b)
        else -> stringResource(R.string.double_balance_equal)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.double_first), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Slider(value = b, onValueChange = { c.changeDoubleBalance(kotlin.math.round(it * 4f) / 4f) }, colors = nlgSliderColors(), valueRange = -2f..2f,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("double_balance")
                    .semantics { stateDescription = state })
            Text(stringResource(R.string.double_last), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (c.poseAvailable) {  // position (docs/26 §2.3): only with 2×
                TextButton(onClick = { c.poseEditing = !c.poseEditing }, modifier = Modifier.testTag("double_pose")) {
                    Text(stringResource(if (c.poseEditing) R.string.double_pose_done else R.string.double_pose),
                        color = if (c.poseEditing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = if (c.poseEditing) FontWeight.Medium else null)
                }
                TextButton(onClick = { c.changeGhostPose(c.ghostPose.copy(mirror = !c.ghostPose.mirror)) }) {
                    Text(stringResource(R.string.double_mirror), color = MaterialTheme.colorScheme.onSurface)
                }
            }
            TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.double_discard), color = MaterialTheme.colorScheme.onSurface) }
        }
    }
    if (confirm) DiscardDialog(c.doubleDone, onDismiss = { confirm = false }) {
        confirm = false
        scope.launchLogged { c.discardDouble() }
    }
}

@Composable
private fun DiscardDialog(done: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    SystemAlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.double_discard_title)) },
        text = { Text(stringResource(R.string.double_discard_text, done)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.double_discard)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.roll_cancel)) } })
}

/**
 * Gestures for the position of the ghost image (docs/26 §2.3) above the viewfinder image: dragging moves, two fingers rotate,
 * double tap resets. Lies above the camera's gestures as long as "Lage" (position) is on.
 */
@Composable
internal fun BoxScope.GhostPoseLayer(c: ViewfinderController) {
    if (!c.poseEditing || !c.poseAvailable) return
    var size by remember { mutableStateOf(IntSize.Zero) }
    val step = 0.02
    val left = stringResource(R.string.double_move_left)
    val right = stringResource(R.string.double_move_right)
    val up = stringResource(R.string.double_move_up)
    val down = stringResource(R.string.double_move_down)
    val reset = stringResource(R.string.double_pose_reset)
    fun move(dx: Double, dy: Double) { val p = c.ghostPose; c.changeGhostPose(p.copy(dx = p.dx + dx, dy = p.dy + dy)) }
    Box(Modifier.matchParentSize().onSizeChanged { size = it }.testTag("ghost_pose_layer")
        .semantics {
            contentDescription = reset
            customActions = listOf(
                CustomAccessibilityAction(left) { move(-step, 0.0); true },
                CustomAccessibilityAction(right) { move(step, 0.0); true },
                CustomAccessibilityAction(up) { move(0.0, -step); true },
                CustomAccessibilityAction(down) { move(0.0, step); true },
                CustomAccessibilityAction(reset) { c.changeGhostPose(ExposurePose()); true })
        }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { c.changeGhostPose(ExposurePose()) }) }
        .pointerInput(Unit) {
            detectTransformGestures { _, pan, _, rotation ->
                val long = maxOf(size.width, size.height).coerceAtLeast(1).toDouble()
                val p = c.ghostPose
                c.changeGhostPose(p.copy(dx = p.dx + pan.x / long, dy = p.dy + pan.y / long, rotDeg = p.rotDeg + rotation))
            }
        })
    Text(stringResource(R.string.double_pose_hint), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f), NlgShapes.M).padding(horizontal = 16.dp, vertical = 8.dp))
}

