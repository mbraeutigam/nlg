package app.nlg.feature.viewfinder

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Point in the viewfinder image (0 … 1). */
data class ViewPoint(val u: Float, val v: Float)

/**
 * Face in the viewfinder image: center (u, v), extent as a fraction of width and height, confidence 1 … 100, ID
 * (−1 = none), eyes (only with face detection FULL, otherwise empty).
 */
data class ViewFace(val u: Float, val v: Float, val width: Float, val height: Float, val score: Int = 100, val id: Int = -1,
                    val eyes: List<ViewPoint> = emptyList()) {
    val area: Float get() = width * height
    fun overlaps(o: ViewFace): Boolean =
        abs(u - o.u) < (width + o.width) / 2f && abs(v - o.v) < (height + o.height) / 2f
}

/** Visible crop (format mask) in the viewfinder image, 0 … 1. */
data class ViewArea(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    fun contains(u: Float, v: Float) = u in left..right && v in top..bottom
}

/**
 * Automatic focus point (docs/18 §2.2–2.3): picks one of the camera's faces and stays calm doing so.
 * - Choice: largest face; if two are equally large within [similar], the one closer to the image center.
 * - Precedence: the chosen face stays until another one is [switchFactor] times as large.
 * - Adoption only when a face has been detected [adoptMs] in a row; a lost one still counts for [holdMs].
 * - [point] follows the face every time; [update] reports `true` only when the region for the camera should change
 *   (new face, loss, movement beyond [moveThreshold], different eye), so that the camera does not search anew on every frame.
 * - Eyes (docs/18 §7): if the face is at least [eyeMinHeight] tall and the camera delivers both eyes, [eye] applies:
 *   the nearer eye. When the head turns, both eyes move toward the side the face looks to; the nearer one is the other.
 *   The eye is only switched from [yawThreshold] (fraction of the face width) on, when frontal the previous one stays.
 * Without Android dependencies so that it can be tested in the JVM test.
 */
class AutoFocusPicker(
    private val minScore: Int = 50,
    private val adoptMs: Long = 300,
    private val holdMs: Long = 1_000,
    private val switchFactor: Float = 1.5f,
    private val similar: Float = 0.2f,
    private val moveThreshold: Float = 0.05f,
    private val eyeMinHeight: Float = 0.15f,
    private val yawThreshold: Float = 0.04f,
    private val deadband: Float = 0.08f,
    private val follow: Float = 0.35f,
    private val sizeDeadband: Float = 0.08f,
) {
    /** Face currently being focused on; null = image center. */
    var point: ViewFace? = null
        private set

    /** Position last reported to the camera as a region. */
    var region: ViewFace? = null
        private set

    /** Eye being focused on (in face [point]); null = face center or image center. */
    var eye: ViewPoint? = null
        private set

    /** Distance of the two eyes in image widths (for circle and camera region), 0 without eye. */
    var eyeSpan: Float = 0f
        private set

    /** Eye last reported to the camera (together with [region]). */
    var regionEye: ViewPoint? = null
        private set

    private var lastSeen = 0L
    private var pending: ViewFace? = null
    private var pendingSince = 0L
    /** Chosen side in the image: −1 left eye, +1 right, 0 none yet. */
    private var eyeSide = 0
    private var regionEyeSide = 0

    fun reset() {
        point = null
        region = null
        pending = null
        eye = null
        eyeSpan = 0f
        regionEye = null
        eyeSide = 0
        regionEyeSide = 0
        moving = false
        eyesMoving = false
    }

    /** New faces (time [nowMs]); `true` if the camera region should be set anew ([region], null = center). */
    fun update(faces: List<ViewFace>, nowMs: Long, area: ViewArea = ViewArea()): Boolean {
        val faceChanged = updateFace(faces, nowMs, area)
        updateEye(point)
        // Different eye or eye appears/disappears: the camera region must be
        val eyeChanged = (eye == null) != (regionEye == null) || (eye != null && eyeSide != regionEyeSide)
        if (!faceChanged && !eyeChanged) return false
        if (region == null && point != null) region = point
        regionEye = eye
        regionEyeSide = eyeSide
        return true
    }

    private fun updateEye(face: ViewFace?) {
        if (face == null || face.eyes.size < 2 || face.height < eyeMinHeight) {
            eye = null
            eyeSpan = 0f
            eyeSide = 0
            return
        }
        val (left, right) = face.eyes.sortedBy { it.u }.let { it[0] to it[1] }
        val shift = ((left.u + right.u) / 2f - face.u) / face.width  // > 0: eyes moved to the right, head looks to the right
        eyeSide = when {
            shift > yawThreshold -> -1  // nearer side left
            shift < -yawThreshold -> 1
            eyeSide != 0 -> eyeSide     // frontal: stay with the previous one
            else -> if (abs(left.u - 0.5f) <= abs(right.u - 0.5f)) -1 else 1
        }
        eye = if (eyeSide < 0) left else right
        eyeSpan = hypot(right.u - left.u, right.v - left.v)
    }

    private fun updateFace(faces: List<ViewFace>, nowMs: Long, area: ViewArea): Boolean {
        val valid = faces.filter { it.score >= minScore && area.contains(it.u, it.v) }
        val current = point
        if (current != null) {
            val match = valid.firstOrNull { it.id >= 0 && it.id == current.id } ?: valid.filter { it.overlaps(current) }
                .minByOrNull { hypot(it.u - current.u, it.v - current.v) }
            if (match == null) {
                if (nowMs - lastSeen <= holdMs) return false
                point = null
                pending = null
                return setRegion(null)
            }
            lastSeen = nowMs
            point = smooth(current, match)
            // A clearly larger face takes over, but only after the adoption time
            val bigger = valid.filter { it !== match && it.area >= match.area * switchFactor }.maxByOrNull { it.area }
            if (bigger != null && stable(bigger, nowMs)) {
                point = bigger
                pending = null
                return setRegion(bigger)
            }
            if (bigger == null) pending = null
            val r = region
            val now = point!!  // smoothed: the camera follows the calm circle, not the jitter
            return if (r == null || hypot(now.u - r.u, now.v - r.v) > moveThreshold) setRegion(now) else false
        }
        val best = choose(valid) ?: run { pending = null; return false }
        if (!stable(best, nowMs)) return false
        point = best
        lastSeen = nowMs
        pending = null
        return setRegion(best)
    }

    /** Whether [face] has been detected in a row since [adoptMs] (the same face as in the last call). */
    private fun stable(face: ViewFace, nowMs: Long): Boolean {
        val p = pending
        val same = p != null && ((face.id >= 0 && face.id == p.id) || face.overlaps(p))
        if (!same) {
            pending = face
            pendingSince = nowMs
            return adoptMs <= 0
        }
        pending = face
        return nowMs - pendingSince >= adoptMs
    }

    /** Whether the circle is currently following a real movement (hysteresis of the smoothing), for face and eyes. */
    private var moving = false
    private var eyesMoving = false

    /**
     * Calm circle (seen at the pixel: the camera's rectangles jitter by a few pixels, even with a still head):
     * At rest, deviations below [deadband] × face size are ignored. If it is exceeded, the circle follows at
     * [follow] per report until it sits almost on the face again (a fifth of the threshold), then calm again – so
     * no offset remains after a movement. The size changes only from [sizeDeadband] (relative). Eyes likewise.
     */
    private fun smooth(prev: ViewFace, now: ViewFace): ViewFace {
        val dead = deadband * max(prev.width, prev.height)
        fun track(d: Float, wasMoving: Boolean) = if (wasMoving) d > dead * 0.2f else d > dead
        fun step(a: Float, b: Float, go: Boolean) = if (go) a + follow * (b - a) else a
        val d = hypot(now.u - prev.u, now.v - prev.v)
        moving = track(d, moving)
        val w = if (abs(now.width - prev.width) > sizeDeadband * prev.width) prev.width + follow * (now.width - prev.width) else prev.width
        val h = if (abs(now.height - prev.height) > sizeDeadband * prev.height) prev.height + follow * (now.height - prev.height) else prev.height
        val eyes = if (prev.eyes.size == 2 && now.eyes.size == 2) {
            val a = prev.eyes.sortedBy { it.u }
            val b = now.eyes.sortedBy { it.u }
            val de = a.zip(b) { p, n -> hypot(n.u - p.u, n.v - p.v) }.max()
            eyesMoving = track(de, eyesMoving)
            a.zip(b) { p, n -> ViewPoint(step(p.u, n.u, eyesMoving), step(p.v, n.v, eyesMoving)) }
        } else now.eyes
        return now.copy(u = step(prev.u, now.u, moving), v = step(prev.v, now.v, moving), width = w, height = h, eyes = eyes)
    }

    private fun setRegion(face: ViewFace?): Boolean {
        region = face
        return true
    }

    private fun choose(faces: List<ViewFace>): ViewFace? {
        val bySize = faces.sortedByDescending { it.area }
        val first = bySize.firstOrNull() ?: return null
        val second = bySize.getOrNull(1) ?: return first
        if (second.area < first.area * (1f - similar)) return first
        fun toCenter(f: ViewFace) = hypot(f.u - 0.5f, f.v - 0.5f)
        return if (toCenter(second) < toCenter(first)) second else first
    }

    companion object {
        /** Radius of the focus circle around a face in pixels: half the diagonal, limited to [minPx] … [maxPx]. */
        fun ringRadius(face: ViewFace, viewWidth: Float, viewHeight: Float, minPx: Float, maxPx: Float): Float =
            min(maxPx, max(minPx, hypot(face.width * viewWidth, face.height * viewHeight) / 2f))
    }
}
