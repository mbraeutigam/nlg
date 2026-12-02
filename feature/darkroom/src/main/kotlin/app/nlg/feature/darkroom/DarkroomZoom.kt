package app.nlg.feature.darkroom

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import app.nlg.core.engine.DarkroomSession
import app.nlg.core.media.PhotoStore
import kotlin.math.max

/**
 * Zoom of the image area in the development space: factor (1 = fitted) and offset in pixels. The unscaled
 * area is drawn, scaled about the center and then offset.
 */
internal class ImageZoom {
    var zoom by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set

    fun reset() {
        zoom = 1f
        pan = Offset.Zero
    }

    /** Pinch and pan: the point under [centroid] stays put while zooming; the image does not leave the area. */
    fun gesture(centroid: Offset, panChange: Offset, zoomChange: Float, box: IntSize, fit: Rect) {
        val c = Offset(box.width / 2f, box.height / 2f)
        val nz = (zoom * zoomChange).coerceIn(1f, MAX_ZOOM)
        val zc = nz / zoom
        zoom = nz
        pan = clamp((centroid - c) * (1f - zc) + pan * zc + panChange, box, fit)
    }

    /** Double tap: fitted → [target] with [at] in place; otherwise back to fitted. */
    fun toggle(at: Offset, target: Float, box: IntSize, fit: Rect) {
        if (zoom > 1.01f) reset() else gesture(at, Offset.Zero, target.coerceAtLeast(2f) / zoom, box, fit)
    }

    private fun clamp(p: Offset, box: IntSize, fit: Rect): Offset {
        val mx = max(0f, (fit.width * zoom - box.width) / 2f)
        val my = max(0f, (fit.height * zoom - box.height) / 2f)
        return Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
    }

    /** Point on the screen → point of the unscaled area. */
    fun toContent(screen: Offset, box: IntSize): Offset {
        val c = Offset(box.width / 2f, box.height / 2f)
        return c + (screen - c - pan) / zoom
    }

    companion object {
        const val MAX_ZOOM = 8f
    }
}

/** Position of an image [w] × [h] with ContentScale.Fit, centered in the area [box]. */
internal fun fitRect(box: IntSize, w: Int, h: Int): Rect {
    if (box.width <= 0 || box.height <= 0 || w <= 0 || h <= 0) return Rect.Zero
    val s = minOf(box.width.toFloat() / w, box.height.toFloat() / h)
    val left = (box.width - w * s) / 2f
    val top = (box.height - h * s) / 2f
    return Rect(left, top, left + w * s, top + h * s)
}

/**
 * Image [w] × [h] before rotating and its upright position after the EXIF orientation (like PhotoStore.orientationMatrix
 * with Bitmap.createBitmap): conversion of points and rectangles between the two.
 */
internal class OrientedFrame(w: Int, h: Int, orientation: Int) {
    private val m = PhotoStore.orientationMatrix(orientation) ?: Matrix()
    private val bounds = RectF(0f, 0f, w.toFloat(), h.toFloat()).also { m.mapRect(it) }
    val width: Float get() = bounds.width()
    val height: Float get() = bounds.height()

    fun toUpright(r: RectF): RectF = RectF(r).also { m.mapRect(it); it.offset(-bounds.left, -bounds.top) }

    fun toSensor(x: Float, y: Float): Pair<Float, Float> {
        val inv = Matrix().also { m.invert(it) }
        val p = floatArrayOf(x + bounds.left, y + bounds.top)
        inv.mapPoints(p)
        return p[0] to p[1]
    }

    /** Bitmap before rotating → upright. */
    fun upright(raw: Bitmap): Bitmap =
        if (m.isIdentity) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, false)
}

/** Sharp crop: image and position in the unscaled area. */
internal class DetailTile(val bitmap: Bitmap, val rect: Rect, val look: Any?, val settings: Any?)

/**
 * Fractions [fx], [fy] in the cropped, upright preview image → fractions in the whole upright image (like the
 * bokeh focus point, docs/35 K6). The crop is centered (output_crop of the engine); [info] gives the sizes before
 * rotating, orientation 5–8 swaps the axes.
 */
internal fun uncroppedFraction(fx: Double, fy: Double, info: DarkroomSession.Info): Pair<Double, Double> {
    if (info.sceneWidth <= 0 || info.sceneHeight <= 0) return fx to fy
    val sw = info.width.toDouble() / info.sceneWidth
    val sh = info.height.toDouble() / info.sceneHeight
    val swap = info.orientation in 5..8
    return (0.5 + (fx - 0.5) * (if (swap) sh else sw)) to (0.5 + (fy - 0.5) * (if (swap) sw else sh))
}
