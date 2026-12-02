package app.nlg.feature.viewfinder

import app.nlg.core.design.NlgShapes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import app.nlg.core.camera.ZoomStops
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Zoom number as on the pill: ",5", "1", "2", "2,6" (decimal separator follows the app language). */
internal fun zoomNumber(r: Float): String {
    val l = Locale.getDefault()
    return when {
        r < 0.95f -> String.format(l, "%.1f", r).removePrefix("0")
        abs(r - r.roundToInt()) < 0.05f -> String.format(l, "%d", r.roundToInt())
        else -> String.format(l, "%.1f", r)
    }
}

/**
 * Gestures on the viewfinder area (docs/14 §4.2): a short tap locks the focus on the spot, a long press locks focus
 * and brightness; tapping again sets the lock anew, the indicator in the header releases it. Two fingers zoom
 * continuously. Hints go to [hints].
 */
@Composable
internal fun Modifier.cameraGestures(c: ViewfinderController, hints: HintState): Modifier {
    val context = LocalContext.current
    val locked = stringResource(R.string.viewfinder_focus_locked)
    val lockedText by rememberUpdatedState(locked)
    val bothLocked = stringResource(R.string.viewfinder_focus_exposure_locked)
    val bothLockedText by rememberUpdatedState(bothLocked)
    return this
        .pointerInput(c, hints) {
            detectTapGestures(
                onTap = { o ->
                    c.focusAt(o.x / size.width, o.y / size.height, lockExposure = false)
                    hints.show(lockedText)
                },
                onLongPress = { o ->
                    c.focusAt(o.x / size.width, o.y / size.height, lockExposure = true)
                    hints.show(bothLockedText)
                },
            )
        }
        .pointerInput(c, hints) {
            detectTransformGestures { _, _, change, _ ->
                if (change != 1f && c.zoomRange != null) {
                    c.setZoom(c.zoom * change)
                    hints.show(zoomHint(context, c, c.zoom))
                }
            }
        }
}

internal fun zoomHint(context: android.content.Context, c: ViewfinderController, ratio: Float): String =
    context.getString(R.string.viewfinder_zoom_value, zoomNumber(ratio))

/** Half edge length of the small X for the eye focus (docs/18 §7), in dp. */
internal const val EYE_MARK_HALF = 4f

/** Opacity of the focus circle at rest (center, continuous autofocus): visible but restrained. */
internal const val FOCUS_RING_IDLE_ALPHA = 0.5f

/**
 * Focus circle (docs/18 §2.1), always visible on cameras with autofocus. At rest thin and semi-transparent in the
 * image center, briefly fully white while focusing. When tapped (docs/14 §2): at the finger, searching = pulses, sharp = steady,
 * not sharp = red, locked with a dot. When the point changes, the circle glides there in ≈ 150 ms. Animations
 * run only during movement, search after tapping or the brief flash, not at rest.
 */
@Composable
internal fun BoxScope.FocusRing(c: ViewfinderController, hints: HintState? = null) {
    val cs = MaterialTheme.colorScheme
    if (c.cameraInfo?.hasAutoFocus != true && c.focusPoint == null) return
    val p = c.focusPoint
    // Failure not only in red: additionally as a hint (TalkBack reads it out) and a dashed circle
    val failedText = stringResource(R.string.viewfinder_focus_failed)
    val failed = p != null && c.focusState == ViewfinderController.FocusState.FAILED
    LaunchedEffect(failed) { if (failed) hints?.show(failedText) }
    val face = if (p == null) c.autoPoint else null  // chosen automatically (docs/18 §2.2): circle jumps to the face
    val eye = if (face != null) c.autoEye else null  // large face with eyes (§7): small circle on the nearer eye
    val state = c.focusState
    val target = Offset(p?.u ?: face?.u ?: 0.5f, p?.v ?: face?.v ?: 0.5f)
    val at by animateOffsetAsState(target, tween(150, easing = FastOutSlowInEasing), label = "focusAt")
    val eyeAt by animateOffsetAsState(eye?.let { Offset(it.u, it.v) } ?: target, tween(150, easing = FastOutSlowInEasing),
        label = "eyeAt")
    val tapped = p != null
    // Center: flash briefly while focusing, otherwise calm
    val flash = remember { Animatable(FOCUS_RING_IDLE_ALPHA) }
    LaunchedEffect(state, tapped) {
        if (!tapped && state == ViewfinderController.FocusState.FOCUSED) {
            flash.snapTo(1f)
            flash.animateTo(FOCUS_RING_IDLE_ALPHA, tween(300, delayMillis = 200))
        } else flash.snapTo(FOCUS_RING_IDLE_ALPHA)
    }
    val pulse = if (tapped && state == ViewfinderController.FocusState.SEARCHING) {
        rememberInfiniteTransition(label = "focus").animateFloat(0.35f, 1f,
            infiniteRepeatable(tween(450), RepeatMode.Reverse), label = "pulse").value
    } else 1f
    Canvas(Modifier.matchParentSize().testTag("focus_ring")) {
        val center = Offset(at.x * size.width, at.y * size.height)
        if (face != null) {  // face: white, size by the face; eye focus as a very small circle inside it
            val r = AutoFocusPicker.ringRadius(face, size.width, size.height, 28.dp.toPx(), 90.dp.toPx())
            drawCircle(Color.White, r, center, style = Stroke(1.5.dp.toPx()))
            if (eye != null) {  // very small X on the eye
                val e = Offset(eyeAt.x * size.width, eyeAt.y * size.height)
                val h = EYE_MARK_HALF.dp.toPx()
                val w = 1.5.dp.toPx()
                drawLine(Color.White, Offset(e.x - h, e.y - h), Offset(e.x + h, e.y + h), w, cap = StrokeCap.Round)
                drawLine(Color.White, Offset(e.x - h, e.y + h), Offset(e.x + h, e.y - h), w, cap = StrokeCap.Round)
            }
            return@Canvas
        }
        if (!tapped) {
            drawCircle(Color.White.copy(alpha = flash.value), 34.dp.toPx(), center, style = Stroke(1.dp.toPx()))
            return@Canvas
        }
        val color = if (failed) cs.error else Color.White
        val dash = if (failed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) else null
        drawCircle(color.copy(alpha = pulse), 34.dp.toPx(), center,
            style = Stroke(if (failed) 2.5.dp.toPx() else 1.5.dp.toPx(), pathEffect = dash))
        if (p?.exposureLocked == true) drawCircle(color, 3.dp.toPx(), center)
    }
}

/**
 * Zoom pill (docs/14 §2): the camera's steps, the active one as a light pill with the current value ("2,6×").
 * Only with at least two steps. Tapping sets a step. Swiping horizontally zooms continuously (into the left, the
 * scale runs with the finger): the steps then give way to a logarithmic scale ([ZoomScale]) with a fixed marker in the
 * middle, the value above it; shortly after letting go the steps come back. A light tick at every line,
 * a stronger one at the steps (the value snaps there) and at the ends.
 */
@Composable
internal fun ZoomPill(c: ViewfinderController, hints: HintState, modifier: Modifier = Modifier) {
    val stops = c.zoomStops
    if (stops.size < 2) return
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val zoom = c.zoom
    val range = c.zoomRange ?: (stops.first() to stops.last())
    val scale = remember(range, stops) { ZoomScale(range.first, range.second, stops) }
    val current by rememberUpdatedState(zoom)
    // Scale visible while swiping, and SCALE_SHOWN_MS afterwards
    var dragging by remember { mutableStateOf(false) }
    var lastDrag by remember { mutableIntStateOf(0) }
    var scaleShown by remember { mutableStateOf(false) }
    LaunchedEffect(dragging, lastDrag) {
        if (dragging) scaleShown = true
        else if (scaleShown) { delay(SCALE_SHOWN_MS); scaleShown = false }
    }
    val fade by animateFloatAsState(if (scaleShown) 1f else 0f, tween(150), label = "zoomScale")
    val active = stops.lastOrNull { it <= zoom + 0.01f } ?: stops.first()
    val label = stringResource(R.string.viewfinder_zoom)
    val measurer = rememberTextMeasurer()
    Box(modifier) {
        Row(Modifier.background(cs.scrim.copy(alpha = 0.45f), NlgShapes.Full).padding(4.dp)
            .semantics { contentDescription = label }
            .pointerInput(scale) {
                var raw = 1f
                var shown = 1f
                var tick = 0
                detectHorizontalDragGestures(
                    onDragStart = { raw = current; shown = current; tick = scale.tickIndex(current); dragging = true },
                    onDragEnd = { dragging = false; lastDrag++ },
                    onDragCancel = { dragging = false; lastDrag++ },
                ) { change, dx ->
                    change.consume()
                    raw = scale.drag(raw, -dx / size.width)
                    val next = scale.snap(raw)
                    if (next == shown) return@detectHorizontalDragGestures
                    val t = scale.tickIndex(next)
                    when {
                        scale.strong(shown, next) -> view.performHapticFeedback(strongZoomTick)
                        t != tick -> view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    tick = t
                    shown = next
                    c.setZoom(next)
                }
            },
            verticalAlignment = Alignment.CenterVertically) {
            for (s in stops) {
                val on = ZoomStops.same(s, active)
                val text = if (on) stringResource(R.string.viewfinder_zoom_value, zoomNumber(zoom)) else zoomNumber(s)
                // Tap area 48 dp (minimum size), visible circle smaller as before
                Box(Modifier.size(48.dp).clip(CircleShape).semantics { selected = on }.clickable {
                    c.setZoom(s)
                    hints.show(zoomHint(context, c, s))
                }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(if (on) 44.dp else 38.dp).graphicsLayer { alpha = 1f - fade }.clip(CircleShape)
                        .background(if (on) cs.primary else Color.Transparent), contentAlignment = Alignment.Center) {
                        Text(text, color = if (on) cs.onPrimary else cs.onSurface,
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        if (fade > 0f) {
            // Scale above the steps: marker fixed in the middle, the scale runs against the finger
            Canvas(Modifier.matchParentSize().padding(horizontal = 16.dp).clipToBounds().graphicsLayer { alpha = fade }) {
                val unit = size.width / ZoomScale.WINDOW_OCTAVES
                val cx = size.width / 2f
                val cy = size.height / 2f
                for (tk in scale.ticks) {
                    val x = cx + scale.octaves(tk.value, zoom) * unit
                    if (x < -8f || x > size.width + 8f) continue
                    val h = if (tk.major) 14.dp.toPx() else 7.dp.toPx()
                    val top = cy + 2.dp.toPx() - h
                    drawLine(cs.onSurfaceVariant, Offset(x, top), Offset(x, top + h), strokeWidth = 1.5f)
                    if (tk.major) {
                        val text = measurer.measure(zoomNumber(tk.value), TextStyle(color = cs.onSurfaceVariant, fontSize = 10.sp))
                        drawText(text, topLeft = Offset(x - text.size.width / 2f, cy + 5.dp.toPx()))
                    }
                }
                drawLine(cs.primary, Offset(cx, cy - 16.dp.toPx()), Offset(cx, cy + 4.dp.toPx()), strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round)
            }
            // Value above the marker
            Box(Modifier.align(Alignment.TopCenter).offset(y = (-36).dp).graphicsLayer { alpha = fade }
                .height(28.dp).background(cs.scrim.copy(alpha = 0.45f), NlgShapes.Full).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.viewfinder_zoom_value, zoomNumber(zoom)), color = cs.onSurface, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1)
            }
        }
    }
}

/** How long the zoom pill's scale stays after letting go. */
private const val SCALE_SHOWN_MS = 1200L

private val strongZoomTick = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
    else android.view.HapticFeedbackConstants.VIRTUAL_KEY
