package app.nlg.feature.viewfinder

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import app.nlg.core.settings.Aspect
import app.nlg.core.settings.Grid
import app.nlg.core.settings.Horizon
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min

/** Rectangle of the film format in a surface (portrait: short side horizontal), centered and as large as possible. */
fun formatRect(size: Size, aspect: Aspect, portrait: Boolean = true): Rect {
    val ratio = if (portrait) aspect.short.toFloat() / aspect.long else aspect.ratio.toFloat()  // width : height
    val w = min(size.width, size.height * ratio)
    val h = w / ratio
    return Rect(Offset((size.width - w) / 2f, (size.height - h) / 2f), Size(w, h))
}

/**
 * Format mask, grid and horizon above the viewfinder (docs/09 §3.4, §4.2, §4.3). Drawn with Compose, not in the
 * image graph, never ends up in the photo. [sensor] null = no horizon; the values are only read while drawing,
 * so that the horizon only redraws instead of recomposing.
 */
@Composable
fun ViewfinderOverlay(aspect: Aspect, grid: Grid, diagonals: Boolean, horizon: Horizon, sensor: HorizonSensor?) {
    Canvas(Modifier.fillMaxSize().testTag("viewfinder_overlay")) {
        val r = formatRect(size, aspect)
        // Mask outside the format: opaque black like the background, the viewfinder thus appears as large as the format
        // (a semi-transparent mask read as a dark bar)
        val shade = Color.Black
        drawRect(shade, Offset.Zero, Size(size.width, r.top))
        drawRect(shade, Offset(0f, r.bottom), Size(size.width, size.height - r.bottom))
        drawRect(shade, Offset(0f, r.top), Size(r.left, r.height))
        drawRect(shade, Offset(r.right, r.top), Size(size.width - r.right, r.height))
        drawGrid(r, grid, diagonals)
        val roll = sensor?.takeIf { !it.flat }?.roll
        val level = sensor?.level == true
        if (roll != null && horizon != Horizon.OFF && !(horizon == Horizon.TILTED_ONLY && level)) drawHorizon(r, roll, level, sensor?.quarter ?: 0)
    }
}

private val lineColor = Color(0x66FFFFFF)
private val shadowColor = Color(0x40000000)

private fun DrawScope.line(a: Offset, b: Offset, color: Color = lineColor, width: Float = 1.5f) {
    drawLine(shadowColor, a + Offset(1f, 1f), b + Offset(1f, 1f), strokeWidth = width)  // shadow for bright subjects
    drawLine(color, a, b, strokeWidth = width)
}

private fun DrawScope.drawGrid(r: Rect, grid: Grid, diagonals: Boolean) {
    fun vertical(f: Float) = line(Offset(r.left + f * r.width, r.top), Offset(r.left + f * r.width, r.bottom))
    fun horizontal(f: Float) = line(Offset(r.left, r.top + f * r.height), Offset(r.right, r.top + f * r.height))
    when (grid) {
        Grid.OFF -> {}
        Grid.THIRDS -> listOf(1f / 3, 2f / 3).forEach { vertical(it); horizontal(it) }
        Grid.QUARTERS -> listOf(0.25f, 0.5f, 0.75f).forEach { vertical(it); horizontal(it) }
        Grid.GOLDEN -> listOf(0.382f, 0.618f).forEach { vertical(it); horizontal(it) }
        Grid.FIBONACCI -> drawSpiral(r)
    }
    if (diagonals) {
        line(r.topLeft, r.bottomRight)
        line(Offset(r.right, r.top), Offset(r.left, r.bottom))
    }
}

/**
 * Golden spiral (09 §4.2): the format is repeatedly divided into a square and the rest, a quarter circle in each square.
 * For formats ≠ φ the spiral is fitted into the format and slightly stretched in the process.
 */
private fun DrawScope.drawSpiral(r: Rect) {
    val phi = 1.618034f
    // Spiral in the rectangle with ratio φ, afterwards stretched to the format
    val baseW = 1f
    val baseH = 1f / phi
    var x = 0f
    var y = 0f
    var w = baseW
    var h = baseH
    val path = Path()
    val sx = r.width / baseH  // portrait: short side horizontal
    val sy = r.height / baseW
    fun map(px: Float, py: Float) = Offset(r.left + py * sx, r.top + px * sy)  // rotated into portrait
    for (i in 0 until 10) {
        when (i % 4) {
            0 -> { // square left, rest right
                val s = h
                drawArc(path, ::map, x + s, y + s, s, 180f, 90f)
                line(map(x + s, y), map(x + s, y + h))
                x += s; w -= s
            }
            1 -> { // square top, rest bottom
                val s = w
                drawArc(path, ::map, x, y + s, s, 270f, 90f)
                line(map(x, y + s), map(x + w, y + s))
                y += s; h -= s
            }
            2 -> { // square right, rest left
                val s = h
                drawArc(path, ::map, x + w - s, y, s, 0f, 90f)
                line(map(x + w - s, y), map(x + w - s, y + h))
                w -= s
            }
            else -> { // square bottom, rest top
                val s = w
                drawArc(path, ::map, x + s, y + h - s, s, 90f, 90f)
                line(map(x, y + h - s), map(x + w, y + h - s))
                h -= s
            }
        }
    }
    drawPath(path, shadowColor, style = Stroke(width = 2.5f))
    drawPath(path, lineColor, style = Stroke(width = 1.5f))
}

/** Quarter circle around (cx, cy) with radius s from angle start (degrees, 0 = +x) as a polygon into the path. */
private fun drawArc(path: Path, map: (Float, Float) -> Offset, cx: Float, cy: Float, s: Float, start: Float, sweep: Float) {
    val steps = 16
    for (k in 0..steps) {
        val a = Math.toRadians((start + sweep * k / steps).toDouble())
        val p = map(cx + s * kotlin.math.cos(a).toFloat(), cy + s * kotlin.math.sin(a).toFloat())
        if (k == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
}

private fun DrawScope.drawHorizon(r: Rect, roll: Float, level: Boolean, quarter: Int) {
    val c = r.center
    val half = r.width * 0.3f
    val a = Math.toRadians(roll.toDouble())
    val dx = (half * kotlin.math.cos(a)).toFloat()
    val dy = (half * kotlin.math.sin(a)).toFloat()
    val color = if (level) Color(0xFF4CD964) else Color(0xCCFFFFFF)
    // Horizontal not recognizable only by the color: the line gets thicker and connects to the fixed marks
    val reach = if (level) (half + 24f) / half else 1f
    line(Offset(c.x - dx * reach, c.y - dy * reach), Offset(c.x + dx * reach, c.y + dy * reach), color, if (level) 5f else 3f)
    // fixed marks as a reference, in the direction of the orientation (portrait left and right, landscape top and bottom)
    val q = Math.toRadians(quarter * 90.0)
    val ux = kotlin.math.cos(q).toFloat()
    val uy = kotlin.math.sin(q).toFloat()
    fun at(d: Float) = Offset(c.x + ux * d, c.y + uy * d)
    line(at(-half - 24f), at(-half - 8f), lineColor, 3f)
    line(at(half + 8f), at(half + 24f), lineColor, 3f)
}

/**
 * Roll angle from gravity in the device system (09 §4.3), with low-pass (≈ 100 ms) and snap hysteresis
 * (level from ±0.5°, released from ±1°). Pure computation, without Android, so that it is testable.
 *
 * - The app is fixed in portrait; but the phone is also held in landscape or upside down. [quarter] is the orientation in
 *   quarter turns (0 up, 1 and −1 landscape, 2 upside down), [tilt] the deviation from it; it snaps at every
 *   orientation. The orientation changes only 55° away from the old one (instead of at 45°) so that it does not jump at the boundary.
 *
 * - Gravity comes anew from the sensor every time; there is no reference from the start that could stay skewed. Formerly
 *   the horizon ran via TYPE_GAME_ROTATION_VECTOR, whose reference stayed shifted after a start while lying down.
 * - If the phone lies flat (gravity almost perpendicular to the screen), the roll angle is undetermined: [flat], the
 *   line is not shown, the last value stays.
 * - The low-pass computes along the shorter way around the circle (179° → −179° is 2°, not 358°).
 */
class HorizonFilter {
    var roll = 0f
        private set
    var level = false
        private set
    /** Phone lies flat: no horizon. Hysteresis so that the line does not flicker at the boundary. */
    var flat = false
        private set
    /** Orientation in quarter turns: 0 portrait, 1 or −1 landscape, 2 upside down. */
    var quarter = 0
        private set
    /** Deviation of the roll angle from the orientation [quarter], in degrees. */
    val tilt: Float get() = wrap(roll - quarter * 90f)
    private var started = false

    /** Gravity [gx], [gy], [gz] in the device system, [dt] in seconds. Returns true if the horizon is snapping right now. */
    fun update(gx: Float, gy: Float, gz: Float, dt: Float): Boolean {
        val inPlane = kotlin.math.sqrt(gx * gx + gy * gy)
        val total = kotlin.math.sqrt(inPlane * inPlane + gz * gz)
        if (total <= 0f) return false
        flat = inPlane < (if (flat) UPRIGHT else FLAT) * total
        if (flat) {  // roll angle undetermined
            level = false
            return false
        }
        val angle = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        if (!started) {
            roll = angle
            quarter = nearestQuarter(roll)
            started = true
        } else {
            val k = dt.coerceIn(0f, 1f).let { it / (0.1f + it) }  // time constant 100 ms
            roll = wrap(roll + k * wrap(angle - roll))
            if (abs(tilt) > SWITCH_DEG) quarter = nearestQuarter(roll)
        }
        val now = if (level) abs(tilt) < 1.0f else abs(tilt) < 0.5f
        val snapped = now && !level
        level = now
        return snapped
    }

    companion object {
        /** Below this share of gravity in the screen plane the phone counts as flat (≈ 11° tilt). */
        const val FLAT = 0.2f
        /** From this share (≈ 17° tilt) a flat phone counts as upright again. */
        const val UPRIGHT = 0.3f
        /** Change of orientation only this far from the old orientation (degrees); 45 would be the middle. */
        const val SWITCH_DEG = 55f

        /** Nearest quarter turn to [roll]: 0, 1, −1 or 2 (180° instead of −180°). */
        fun nearestQuarter(roll: Float): Int = Math.round(roll / 90f).let { if (it == -2) 2 else it }

        fun wrap(a: Float): Float {
            var x = a % 360f
            if (x > 180f) x -= 360f
            if (x <= -180f) x += 360f
            return x
        }
    }
}

/** Horizon at the sensor: gravity (TYPE_GRAVITY), otherwise acceleration. Runs only between [start] and [stop]. */
class HorizonSensor(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val available: Boolean get() = sensor != null
    var roll by mutableFloatStateOf(0f)
        private set
    var level by mutableStateOf(false)
        private set
    var flat by mutableStateOf(false)
        private set
    /** Orientation in quarter turns like [HorizonFilter.quarter]. */
    var quarter by mutableIntStateOf(0)
        private set
    var onLevel: (() -> Unit)? = null
    private var lastNs = 0L
    private var filter = HorizonFilter()

    fun start() {
        filter = HorizonFilter()  // every start measures anew
        lastNs = 0L
        sensor?.let { manager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        manager?.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val dt = if (lastNs == 0L) 1f else (e.timestamp - lastNs) / 1e9f
        lastNs = e.timestamp
        // Acceleration alone jitters more; the low-pass smooths that
        val snapped = filter.update(e.values[0], e.values[1], e.values[2], dt)
        roll = filter.roll
        level = filter.level
        flat = filter.flat
        quarter = filter.quarter
        if (snapped) onLevel?.invoke()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

/** Horizon sensor for the duration of the composition, with haptics on snapping. */
@Composable
fun rememberHorizon(enabled: Boolean): HorizonSensor? {
    val context = LocalContext.current
    val view = LocalView.current
    val sensor = remember { HorizonSensor(context.applicationContext) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(enabled, lifecycle) {
        if (enabled && sensor.available) {
            sensor.onLevel = { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
            // Only in the foreground: otherwise the sensor kept running in the background and vibrated on snapping
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> sensor.start()
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> sensor.stop()
                    else -> {}
                }
            }
            lifecycle.addObserver(observer)  // if the view is already RESUMED, ON_RESUME comes immediately
            onDispose {
                lifecycle.removeObserver(observer)
                sensor.stop()
            }
        } else onDispose { sensor.stop() }
    }
    return sensor.takeIf { enabled && it.available }
}
