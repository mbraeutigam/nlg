package app.nlg.feature.darkroom

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import app.nlg.core.engine.DarkroomSession
import app.nlg.core.engine.ModuleInputs
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.SpecialEffect
import app.nlg.core.lookui.isMono
import app.nlg.core.lookui.shownEffects
import app.nlg.core.lookui.withEffects
import app.nlg.core.lookui.withoutEffects
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.EffectStack
import app.nlg.core.lookui.monoEffectsOn
import app.nlg.core.media.DepthMap
import app.nlg.core.media.DevelopService
import app.nlg.core.media.LookValues
import app.nlg.core.media.PhotoFrame
import app.nlg.core.media.PhotoStore
import app.nlg.core.media.Recipe
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.UserPreset
import app.nlg.core.presets.moduleId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Whether the further frames of [r] come from a burst and not from a multiple exposure. */
internal fun isSeries(r: Recipe): Boolean = r.exposures.isNotEmpty() && r.adjustments.modules.none { it.moduleId == "multi_exposure" }

/** Second look for the A/B comparison (04 §7). */
internal data class Compare(val name: String, val look: Look, val settings: Viewfinder.FilmSettings?)

/**
 * Job for the session. [exact]: adopt controls exactly as given (own preset, return after the comparison);
 * otherwise exposure, push, contrast, grain keep their values with the new look. [compare]: render image B.
 */
private data class Job(val look: Look, val settings: Viewfinder.FilmSettings?, val exact: Boolean = false,
                       val compare: Boolean = false)

/**
 * State of the development space (docs/12 M5) beside the UI, like the ViewfinderController for the viewfinder: native
 * session, loading the raw, jobs for the session, preview images including the before, crop and A/B comparison, look and
 * controls, own presets, state at open ("unsaved changes") and "Entwickeln" (develop).
 *
 * The screen creates it with `remember`; the screen's effects call [open], [closeSession], [renderJobs],
 * [captureBase] and [renderDetails] and so bind them to its lifetime. The native session itself belongs to the
 * [SessionOwner]: it closes it even if the screen is left while opening or its scope has already ended.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DarkroomController(private val context: Context) {
    val service: DevelopService = DevelopService.get(context)
    val library: FilmLibrary get() = service.library
    private val worker = darkroomWorker
    private val owner = SessionOwner<DarkroomSession>(worker) { it.close() }

    /** The session is open and set up; from then on [renderJobs] and [renderDetails] run. */
    var ready by mutableStateOf(false)
        private set
    /** Opening failed (undecodable DNG, missing recipe): the screen shows an error instead of "loading". */
    var error by mutableStateOf<String?>(null)
        private set
    var recipe by mutableStateOf<Recipe?>(null)
        private set
    var multi by mutableStateOf<MultiState?>(null)  // multiple exposure (docs/26 §6)
        private set
    /** The photo has the further frames of a burst, which the effects of the group "Serie" (series) need. */
    val hasSeries: Boolean get() = recipe?.let(::isSeries) == true
    var look by mutableStateOf<Look?>(null)
        private set
    var settings by mutableStateOf<Viewfinder.FilmSettings?>(null)
        private set
    var defaults by mutableStateOf<Viewfinder.FilmSettings?>(null)
        private set
    /** Active effect recipe of the look (docs/51 §2.2). */
    var effects by mutableStateOf<EffectLabel?>(null)
        private set
    var image by mutableStateOf<Bitmap?>(null)
        private set
    var before by mutableStateOf<Bitmap?>(null)
        private set
    var showBefore by mutableStateOf(false)
    /** Effects that the last film change switched off because they need a black-and-white image (for the hint). */
    var monoOff by mutableStateOf(emptyList<SpecialEffect>())
    var info by mutableStateOf<DarkroomSession.Info?>(null)
        private set
    var userPreset by mutableStateOf<UserPreset?>(null)
        private set
    var userPresets by mutableStateOf(emptyList<UserPreset>())
        private set
    var compare by mutableStateOf<Compare?>(null)
        private set
    var compareImage by mutableStateOf<Bitmap?>(null)
        private set
    var showB by mutableStateOf(false)
    private val jobs = MutableStateFlow<Job?>(null)
    /** Look last baked into the native session, also image B in the A/B comparison; renderJobs sets it, renderDetails checks it. */
    @Volatile private var baked: Look? = null

    // Source for the dots on the tabs and "Bereich zurücksetzen" (reset section): the state at open
    var base by mutableStateOf<Pair<Look, Viewfinder.FilmSettings>?>(null)
        private set
    private var baseMulti by mutableStateOf<MultiState?>(null)

    /** Look, controls or multiple exposure differ from the state at open. */
    val unsaved: Boolean get() = hasUnsavedChanges(base, look, settings, multi, baseMulti)

    // Zoom of the image area and sharp crop (full resolution) for the visible part
    val zoomState = ImageZoom()
    var detail by mutableStateOf<DetailTile?>(null)
        private set
    var detailInfo by mutableStateOf<DarkroomSession.Detail?>(null)
        private set
    private var detailOffFor by mutableStateOf<Look?>(null)  // look for which there is no crop (bokeh ...)
    private var box by mutableStateOf(IntSize.Zero)
    /** Size of the image area; a new size (fold, window resize) drops the crop placed for the old size. */
    var detailBox: IntSize
        get() = box
        set(v) {
            if (v == box) return
            box = v
            detail = null
        }

    // Errors only as a toast; cancellations by newer jobs (collectLatest) are not errors
    private fun fail(t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        android.widget.Toast.makeText(context, t.message ?: t.javaClass.simpleName, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Open: raw stage, look and controls from the recipe, own presets. */
    suspend fun open(dng: File) {
        runCatching {
            val r = withContext(worker) { service.store.readRecipe(dng) } ?: throw IllegalStateException("recipe missing")
            owner.open { service.openDarkroom(dng) } ?: return  // already left
            owner.withSession { s ->
                MultiState.of(r)?.let { m ->  // account for earlier partial exposures
                    s.addExposures(r.exposures.map { java.io.File(dng.parentFile, it.file).absolutePath })
                    applyMulti(s, m)
                    multi = m
                }
                recipe = r
                ready = true
                userPresets = library.userPresets.all()
                userPreset = r.userPreset?.let { library.userPresets.get(it) }
                effects = r.effects
                Look.of(r, r.bokeh)
            } ?: return
        }.onSuccess { l ->
            look = l
            jobs.value = Job(l, recipe?.settings?.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed), exact = true)
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            error = it.message ?: it.javaClass.simpleName
            fail(it)
        }
    }

    /**
     * When leaving the screen: cancel running jobs, close the session on the engine thread (even if
     * it is only just opening).
     */
    fun closeSession() {
        owner.release()
    }

    /** Jobs for the session: bake on a new look, otherwise just render; the newest wins. */
    suspend fun renderJobs(dng: File) {
        if (!ready) return
        var lastA: Look? = null
        // Bitmaps are reused across renders (docs/49 KT-05): a drag no longer allocates 5-8 MB per render
        val pool = ReusePool<Bitmap>()
        var scratch: Bitmap? = null  // engine pixels before rotating, never shown
        val paint = android.graphics.Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC) }
        fun bitmap(buf: java.nio.ByteBuffer, i: DarkroomSession.Info): Bitmap {
            val m = PhotoStore.orientationMatrix(i.orientation)
            val frame = OrientedFrame(i.width, i.height, i.orientation)
            val w = frame.width.roundToInt()
            val h = frame.height.roundToInt()
            // Never overwrite a bitmap that a state still shows (before keeps the first one)
            val out = pool.next(listOf(image, before, compareImage), { it.width == w && it.height == h }) {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            }
            if (m == null) {
                out.copyPixelsFromBuffer(buf)
                return out
            }
            val raw = scratch?.takeIf { it.width == i.width && it.height == i.height }
                ?: Bitmap.createBitmap(i.width, i.height, Bitmap.Config.ARGB_8888).also { scratch = it }
            raw.copyPixelsFromBuffer(buf)
            // Same mapping as Bitmap.createBitmap(raw, 0, 0, w, h, m, false): rotate, then move the bounds to the origin
            val bounds = android.graphics.RectF(0f, 0f, i.width.toFloat(), i.height.toFloat()).also { m.mapRect(it) }
            android.graphics.Canvas(out).apply {
                translate(-bounds.left, -bounds.top)
                concat(m)
                drawBitmap(raw, 0f, 0f, paint)
            }
            return out
        }
        jobs.collectLatest { job ->
            job ?: return@collectLatest
            runCatching {
                owner.withSession { s ->
                    fun bake() {
                        val l = job.look
                        val pack = library.prepare(l.film, l.output, l.adjustments.groups.values)
                        val adjust = recipe?.let { service.darkroomAdjust(it, dng, l.adjustments, l.bokeh) }
                            ?: l.adjustments.engineJson()
                        s.setLook(pack.absolutePath, l.film, l.output, l.light.cctK ?: 0.0, listOfNotNull(l.filter), l.aging,
                            l.cross, adjust = adjust)
                        baked = l
                    }
                    // A look with a format of its own (photo booth) changes the crop of the session
                    fun format(v: Viewfinder.FilmSettings?) {
                        val f = frame(job.look, v) ?: return
                        if (!s.setFormat(f.ratio, f.longMm)) return
                        detailInfo = null
                        detail = null
                        bake()
                    }
                    if (job.look != baked) bake()
                    if (job.compare) {  // image B: own controls, state of A stays
                        format(job.settings)
                        compareImage = bitmap(s.render(job.settings), s.info())
                        return@withSession
                    }
                    // A stale job still runs to the end because collectLatest only cancels after the native call. It must no longer
                    // write defaults, lastA and settings: otherwise the controls would show the new state, the image the
                    // old one, and "Entwickeln" (develop) would save a mix. `==` instead of `===`: the StateFlow does not emit a new job
                    // with identical content, so with `===` the values would stay unwritten. The check happens right before every
                    // write, because a new job can also arrive during defaults() or render().
                    fun latest() = jobs.value == job
                    var current = job.settings
                    if (job.look != lastA || defaults == null) {
                        val d = s.defaults()
                        val sameOutput = lastA?.output == job.look.output && lastA?.cross == job.look.cross
                        val old = defaults
                        if (latest()) defaults = d
                        current = if (job.exact || current == null) current ?: d
                            else carryOver(current, old, d, sameFilm = lastA?.film == job.look.film, sameOutput,
                                mono = library.isMono(job.look.film, library.outputKind(job.look.output)),
                                borrowed = effects?.borrowed.orEmpty()).also { n ->
                                if (latest()) monoOff = monoEffectsOn(job.settings!!) - monoEffectsOn(n).toSet()
                            }
                        if (latest()) lastA = job.look
                    }
                    format(current)
                    val i = s.info()
                    info = i
                    val shown = bitmap(s.render(current), i)
                    if (before == null) before = shown
                    image = shown
                    if (latest() && (settings == null || current != job.settings)) settings = current
                }
            }.onFailure(::fail)
        }
    }

    /** Format of the photo with look [l] and controls [v]; null before the recipe is read. */
    private fun frame(l: Look, v: Viewfinder.FilmSettings?): PhotoFrame? =
        recipe?.let { service.photoFrame(it, l.adjustments, { name -> v?.get(name) }) }

    /** Record the state at open as soon as look and controls are there for the first time. */
    fun captureBase() {
        val l = look
        val s = settings
        if (base == null && l != null && s != null) {
            base = l to s
            baseMulti = multi
        }
    }

    /** Sharp crop in full resolution for the visible part once zoomed (only after the gesture). */
    suspend fun renderDetails() {
        if (!ready) return
        snapshotFlow { listOf(zoomState.zoom, zoomState.pan, image, detailBox, look, settings) }.collectLatest { k ->
            kotlinx.coroutines.delay(DETAIL_DELAY_MS)  // only after the gesture
            val img = image ?: return@collectLatest
            val box = detailBox
            val l = look
            if (!detailWanted(zoomState.zoom, box, img) || l == null || detailOffFor == l) return@collectLatest
            // Photo booth: the frames show the whole scene, the region image holds only the strip
            if (frame(l, settings)?.isStrip == true) return@collectLatest
            val fit = fitRect(box, img.width, img.height)
            val zoom = zoomState.zoom
            val center = zoomState.toContent(Offset(box.width / 2f, box.height / 2f), box)
            val current = settings
            runCatching {
                owner.withSession { s ->
                    // In the A/B comparison B is baked: no crop, it would be rendered with B but labeled with A
                    if (baked != l) return@withSession null
                    val orientation = s.info().orientation
                    val upright = orientation in 5..8  // axes swapped
                    // The first openDetail develops the full image and returns its size; the region size is set below
                    // (open_detail only fixes the size, the region pass is built at the first renderDetail)
                    val known = detailInfo ?: s.openDetail(1, 1)
                    val full = OrientedFrame(known.fullWidth, known.fullHeight, orientation)
                    val want = detailSize(box, zoom, fit, full.width.roundToInt(), full.height.roundToInt())
                    val open = detailInfo?.let { if (upright) IntSize(it.height, it.width) else IntSize(it.width, it.height) }
                    val d = if (open != null && detailKeep(open, want)) detailInfo!!
                        else s.openDetail(if (upright) want.height else want.width, if (upright) want.width else want.height)
                    detailInfo = d
                    val frame = OrientedFrame(d.fullWidth, d.fullHeight, orientation)
                    val (sx, sy) = frame.toSensor((center.x - fit.left) / fit.width * frame.width,
                        (center.y - fit.top) / fit.height * frame.height)
                    val (buf, o) = s.renderDetail(current, (sx - d.width / 2f).roundToInt(), (sy - d.height / 2f).roundToInt())
                    val raw = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buf) }
                    val r = frame.toUpright(android.graphics.RectF(o[0].toFloat(), o[1].toFloat(), (o[0] + d.width).toFloat(),
                        (o[1] + d.height).toFloat()))
                    val tile = frame.upright(raw).also { if (it !== raw) raw.recycle() }
                    DetailTile(tile, androidx.compose.ui.geometry.Rect(
                        fit.left + r.left / frame.width * fit.width, fit.top + r.top / frame.height * fit.height,
                        fit.left + r.right / frame.width * fit.width, fit.top + r.bottom / frame.height * fit.height),
                        l, current)
                }
            }.onSuccess { d -> d?.let { detail = it } }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                detailOffFor = l  // e.g. bokeh or multiple exposure: with this look it stays at the preview zoom
            }
        }
    }

    fun change(l: Look = look!!, s: Viewfinder.FilmSettings? = settings, exact: Boolean = false, recipe: EffectLabel? = effects) {
        look = l
        effects = recipe
        settings = s
        jobs.value = Job(l, s, exact)
    }

    fun applyUserPreset(p: UserPreset) {
        userPreset = p
        change(Look.of(p), LookValues.settingsOf(p), exact = true, recipe = p.effects)
    }

    /** Effect recipe on ([stack]) or off (null). */
    fun pickEffects(stack: EffectStack?) {
        val l = look ?: return
        val s = settings ?: return
        val d = defaults ?: return
        val (nl, ns) = if (stack == null) withoutEffects(l, s, d, effects)
            else withEffects(l, s, d, effects, stack, library.isMono(l.film, library.outputKind(l.output)))
        change(nl, ns, exact = true, recipe = stack?.label())
    }

    /** Own preset detached (another film chosen). */
    fun clearUserPreset() {
        userPreset = null
    }

    fun deleteUserPreset(p: UserPreset) {
        library.userPresets.delete(p.id)
        userPresets = library.userPresets.all()
        userPreset = null
    }

    /** [p] is saved and counts from now on as the own preset of this look. */
    fun userPresetSaved(p: UserPreset) {
        userPresets = library.userPresets.all()
        userPreset = p
    }

    fun startCompare(c: Compare) {
        compare = c
        compareImage = null
        showB = true
        jobs.value = Job(c.look, c.settings, compare = true)
    }

    /** End the comparison and show A again with [l] and [s] exactly as before. */
    fun endCompare(l: Look, s: Viewfinder.FilmSettings) {
        compare = null
        compareImage = null
        showB = false
        change(l, s, exact = true)
    }

    /** New weighting or position of the multiple exposure: to the session, then only redraw with [l] and [s]. */
    fun changeMulti(m: MultiState, l: Look, s: Viewfinder.FilmSettings) {
        multi = m
        owner.post { applyMulti(it, m) }
        jobs.value = Job(l, s, exact = true)  // only redraw
    }

    /** Write the recipe and develop in the background; false while recipe or look are missing. */
    suspend fun developNow(dng: File): Boolean {
        val r = recipe ?: return false
        val lk = look ?: return false
        val shown = settings?.let { s -> shownEffects(lk, s, defaults ?: s, effects) }
        val updated = r.copy(look = lk.toSpec(), settings = settings?.let(RecipeSettings::toNamed).orEmpty(),
            userPreset = userPreset?.id, bokeh = lk.bokeh, effects = shown).let { u -> multi?.apply(u) ?: u }
        // Development state fresh from disk, under the same lock as writing: if a development was running or had
        // just finished while opening, the reference to its JPEG would be missing, and the new development would leave it
        // as a duplicate in Pictures/NLG
        recipe = withContext(Dispatchers.IO) {
            // The depth map lies over the crop of the photo: estimate it anew for another format
            if (service.photoFrame(updated) != service.photoFrame(r)) DepthMap.fileFor(dng).delete()
            service.store.updateRecipe(dng) { cur -> updated.copy(developed = cur?.developed ?: r.developed) }
        }
        service.developInBackground(dng)
        return true
    }
}

/**
 * Reused objects for the preview bitmaps (docs/49 KT-05). [next] returns the least recently used object that [fits]
 * and that no state in [inUse] holds (compared by identity). It makes a new one with [create] while fewer than two
 * are free, so the image shown just before is not overwritten while the screen may still draw it.
 */
internal class ReusePool<T : Any> {
    private val items = ArrayList<T>()  // least recently returned first

    fun next(inUse: List<T?>, fits: (T) -> Boolean, create: () -> T): T {
        items.removeAll { !fits(it) }
        val free = items.filter { f -> inUse.none { it === f } }
        val t = if (free.size >= 2) free.first().also { items.remove(it) } else create()
        items.add(t)
        return t
    }
}

/** From here the sharp crop is worthwhile: one pixel of the preview would be larger than a screen pixel. */
internal fun detailWanted(zoom: Float, box: IntSize, img: Bitmap?): Boolean {
    img ?: return false
    val fit = fitRect(box, img.width, img.height)
    // Only with real zoom: without zoom the integer-downscaled preview is sometimes narrower than the area
    return zoom > 1.01f && fit.width > 0f && zoom * fit.width / img.width > 1.05f
}

/**
 * Upright size of the sharp crop in full-resolution pixels (docs/49 KT-04): the visible part of the image plus 25 % per
 * side, at most [DETAIL_COVER] times the image area [box] per side and at most the image [fullW] × [fullH]. [fit] is
 * the fitted preview in the area at zoom 1.
 */
internal fun detailSize(box: IntSize, zoom: Float, fit: Rect, fullW: Int, fullH: Int): IntSize {
    fun side(b: Int, f: Float, full: Int): Int {
        val visible = if (f > 0f && zoom > 0f) b / (zoom * f) * full else full.toFloat()
        return minOf(visible * DETAIL_MARGIN, b * DETAIL_COVER, full.toFloat()).roundToInt().coerceAtLeast(1)
    }
    return IntSize(side(box.width, fit.width, fullW), side(box.height, fit.height, fullH))
}

/**
 * Keep the open crop of size [open] for the wanted size [want] (both upright): it still covers the visible part and is
 * at most twice the wanted area. A new size rebuilds the region pass (about 225 ms on the Pixel).
 */
internal fun detailKeep(open: IntSize, want: IntSize): Boolean =
    open.width * DETAIL_MARGIN >= want.width && open.height * DETAIL_MARGIN >= want.height &&
        open.width.toLong() * open.height <= 2L * want.width * want.height

private const val DETAIL_DELAY_MS = 200L
private const val DETAIL_COVER = 2.5f  // at most 2.5 times the image area per side
private const val DETAIL_MARGIN = 1.25f  // visible part plus 25 % per side

/**
 * Engine calls of the darkroom one after another, shared by all controllers: after a rotation the new
 * screen only opens its session once the old one has closed its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private val darkroomWorker = Dispatchers.Default.limitedParallelism(1)

/** Weighting and position to the session (uniforms only, no new baking). */
private fun applyMulti(s: DarkroomSession, m: MultiState) {
    val (last, others) = m.evs()
    val p = m.pose.takeIf { m.count == 2 } ?: app.nlg.core.media.ExposurePose()
    s.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_EV_LAST, floatArrayOf(last.toFloat()))
    s.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_EV_OTHERS,
        floatArrayOf(others.toFloat()))
    s.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_MATRIX,
        p.matrix().map { it.toFloat() }.toFloatArray())
    s.setModuleInputs(ModuleInputs.MULTI_EXPOSURE, ModuleInputs.MULTI_EXPOSURE_SHIFT,
        floatArrayOf(p.dx.toFloat(), p.dy.toFloat()))
}
