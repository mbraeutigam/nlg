package app.nlg.core.media

import kotlinx.coroutines.Job
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import app.nlg.core.engine.DarkroomSession
import app.nlg.core.engine.Developer
import app.nlg.core.engine.DeviceLostException
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.models.ModelStore
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.ModuleDepth
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.FileFormat
import app.nlg.core.settings.OutputColorSpace
import app.nlg.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

/** State of the development for the display. */
sealed interface DevelopState {
    data object Idle : DevelopState
    data class Developing(val dng: File) : DevelopState
    data class Saved(val uri: Uri, val dng: File, val millis: Long) : DevelopState
    data class Failed(val dng: File?, val message: String) : DevelopState
}

/**
 * Development for the whole app (docs/12 M3/M5): one developer (Vulkan without display), jobs one after another,
 * development-space sessions on the same context. DNG and recipe live in the [PhotoStore], the result goes as
 * JPEG into the MediaStore. Output (film border, contact sheet, export) lives in [PhotoExport], film rolls and lab
 * in [RollService].
 */
class DevelopService private constructor(context: Context) {
    private val context = context.applicationContext
    val store = PhotoStore(context)
    val library = FilmLibrary(context)
    val settings = SettingsRepository.get(context)
    private val resolver = context.contentResolver
    private val lock = Mutex()
    private val developers = DeveloperHolder({ Developer.create() }, { it.isLost }) {
        Log.w(TAG, "Vulkan device lost, new developer", it)
    }
    private val _state = MutableStateFlow<DevelopState>(DevelopState.Idle)
    val state: StateFlow<DevelopState> = _state

    /** Runs [block] with the developer; after a device loss once more with a new developer ([DeveloperHolder]). */
    private fun <R> withDev(block: (Developer) -> R): R = developers.use(block)

    /** Develops a DNG per its recipe in full quality; replaces an earlier JPEG of this capture. */
    suspend fun develop(dng: File): Uri = lock.withLock {
        // From here on the development reads the recipe anew: A development requested now waits again (new look)
        waiting.remove(dng)
        _state.value = DevelopState.Developing(dng)
        try {
            val t0 = System.nanoTime()
            val uri = withContext(Dispatchers.Default) {
                val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
                if (recipe.isNewerFormat) Log.w(TAG, "${dng.name}: recipe ${recipe.format} from a newer NLG version, " +
                    "developed with the known values")
                shading(dng, recipe)
                // Bokeh or a module that reads the depth (haze) without a depth map: estimate the depth from a small rendering
                // first, so the photo is developed only once at full size (before: develop, estimate from the JPEG, develop
                // again with bokeh)
                if (depthFirst(dng, recipe)) runCatching { estimateDepth(dng) { depthImage(dng, recipe) } }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "Depth for ${dng.name}", it) }
                val pack = library.prepare(recipe.film, recipe.output, recipe.adjustments.groups.values)
                val st = recipe.file?.settings(settings.current) ?: settings.current
                val file = fileOutput(recipe, st)
                // Look in the metadata (docs/09 §3.6): all settings and the recipe as XMP
                val names = lookNames(recipe)
                val xmp = Xmp.app1(recipe, names, Xmp.summary(recipe, names, labels()))
                val req = request(dng, recipe, pack, file)
                // WebP: the engine writes the raw pixels straight into the bitmap (no buffer of up to 50 MB beside it, KT-08).
                // JPEG and JXL stay on ByteArray: XMP and the container are inserted on arrays.
                val (result, bytes) = if (st.fileFormat == FileFormat.WEBP) {
                    withDev { it.developBitmap(req, webpColorSpace(file)) }.let { it.result to webp(it.result, it.bitmap, file, xmp) }
                } else {
                    withDev { it.develop(req) }.let { it to finish(it, st, file, xmp, dng) }
                }
                // Pending until the recipe holds the URI: a process death in between leaves no orphaned visible image
                val published = store.publishPending(dng.nameWithoutExtension, st.fileFormat.extension, st.fileFormat.mime) {
                    it.write(bytes)
                }
                val developed = mapOf(
                    "jpeg" to published.toString(), "cctK" to result.cctK, "status" to result.status,
                    "clippedShare" to result.clippedShare, "rawMs" to result.rawMs, "bakeMs" to result.bakeMs,
                    "renderMs" to result.renderMs, "width" to result.width, "height" to result.height,
                )
                // Set only the development state, on the current recipe: The development space may have saved a new look
                // during development that the recipe read at the start would overwrite
                var old: String? = null
                var before: Map<String, Any?> = emptyMap()
                try {
                    store.updateRecipe(dng) { cur ->
                        val now = cur ?: throw IllegalStateException("recipe missing for ${dng.name}")
                        old = now.developed["jpeg"] as? String
                        before = now.developed
                        now.copy(developed = developed)
                    }
                } catch (t: Throwable) {
                    // Without a reference in the recipe the new image would stay orphaned; the earlier one stays valid
                    runCatching { resolver.delete(published, null, null) }
                    throw t
                }
                try {
                    store.finishPublish(published)
                } catch (t: Throwable) {
                    // Not visible: back to the earlier development state, which stays valid
                    runCatching {
                        store.updateRecipe(dng) { cur ->
                            val now = cur ?: throw IllegalStateException("recipe missing for ${dng.name}")
                            if (now.developed["jpeg"] == published.toString()) now.copy(developed = before) else now
                        }
                    }
                    runCatching { resolver.delete(published, null, null) }
                    throw t
                }
                // Remove the earlier JPEG of this capture only now (own entry of the app)
                old?.takeIf { it != published.toString() }?.let { runCatching { resolver.delete(Uri.parse(it), null, null) } }
                Log.i(TAG, "${dng.name}: ${result.width}×${result.height}, ${"%.0f".format(result.cctK)} K, RAW " +
                    "${"%.0f".format(result.rawMs)} ms, bake ${"%.0f".format(result.bakeMs)} ms, film ${"%.0f".format(result.renderMs)} ms")
                published
            }
            _state.value = DevelopState.Saved(uri, dng, (System.nanoTime() - t0) / 1_000_000)
            saveDepth(dng)
            uri
        } catch (t: Throwable) {
            _state.value = DevelopState.Failed(dng, t.message ?: t.javaClass.simpleName)
            throw t
        }
    }

    /**
     * Depth map for the capture (setting "Tiefe speichern" (save depth)): once per capture from the developed image, in the
     * background after developing. Nothing happens without a loaded model. If the recipe has a "bokeh" entry
     * (viewfinder, docs/35 K6) or a module that reads the depth of the scene is on (ModuleDepth, e.g. haze), the depth
     * is also computed when the setting is off and the photo is then developed once more with it; the first JPEG is
     * replaced in the process. The second development triggers nothing new, because the depth map is then already
     * there (hasDepth).
     */
    private fun saveDepth(dng: File) {
        if (!app.nlg.core.engine.EngineFeatures.BOKEH || hasDepth(dng)) return
        // Bokeh from the viewfinder (docs/35 K6) and the modules need the depth, even if "Tiefe speichern" is off
        val bokeh = store.readRecipe(dng)?.let(::needsDepth) == true
        if (!settings.current.saveDepth && !bokeh) return
        _depthInWork.update { it + 1 }
        background.launch {
            try {
                val ok = runCatching { estimateDepth(dng) }.onFailure { Log.w(TAG, "Depth for ${dng.name}", it) }.getOrDefault(false)
                // Failed: note it in the recipe so that Leftovers does not redevelop the photo on every start; a
                // new development replaces the development state and with it the note
                if (!ok && bokeh) runCatching {
                    store.updateRecipe(dng) { cur ->
                        val now = cur ?: throw IllegalStateException("recipe missing for ${dng.name}")
                        now.copy(developed = now.developed + (DEPTH_FAILED to true))
                    }
                }
                // Only with the depth map do bokeh and modules take effect: develop once more (replaces the first JPEG);
                // otherwise the depth only goes into the JPEG that is already there
                if (ok && bokeh) runCatching { develop(dng) }.onFailure { Log.w(TAG, "Bokeh for ${dng.name}", it) }
                else if (ok) embedDepthInPublished(dng)
            } finally {
                _depthInWork.update { it - 1 }
            }
        }
    }

    private val _depthInWork = MutableStateFlow(0)

    /** Depth estimates including bokeh development that are still running after the first JPEG (for the foreground service). */
    val depthInWork: StateFlow<Int> = _depthInWork

    private val _backgroundInWork = MutableStateFlow(0)

    /**
     * Developments without a screen waiting for them that are queued or running: [developInBackground] (e.g. recovery
     * after a crash) and the lab of a roll ([RollService.finishRoll]); for the foreground service.
     */
    val backgroundInWork: StateFlow<Int> = _backgroundInWork

    /** Runs [block] and counts it in [backgroundInWork] meanwhile, also on failure and cancellation. */
    internal suspend fun <T> countedInBackground(block: suspend () -> T): T {
        _backgroundInWork.update { it + 1 }
        try {
            return block()
        } finally {
            _backgroundInWork.update { it - 1 }
        }
    }

    /** Returns true if a depth map is already stored for the capture. */
    fun hasDepth(dng: File) = DepthMap.fileFor(dng).exists()

    /** Returns true if the depth model is loaded and depth can be recomputed. */
    fun depthModelReady() = ModelStore.get(context).isReady(ModelStore.DEPTH)

    /**
     * Recomputes the depth for an older capture (docs/37 §7, button in the darkroom). This happens
     * regardless of the setting "Tiefe speichern", because the user explicitly requests it. Needs the
     * developed image. Returns false if the model is missing or the photo is not yet developed.
     */
    suspend fun computeDepth(dng: File): Boolean = withContext(Dispatchers.Default) {
        if (hasDepth(dng)) return@withContext true
        if (store.readRecipe(dng)?.developed?.get("jpeg") !is String) return@withContext false
        runCatching { estimateDepth(dng) }.onFailure { Log.w(TAG, "Depth for ${dng.name}", it) }.getOrDefault(false)
            .also { if (it) embedDepthInPublished(dng) }
    }

    /**
     * JPEG [jpeg] with the depth map of [dng] as GDepth XMP (docs/37), if one is stored; only where the engine estimates
     * depth (debug build). A failure leaves the JPEG without depth.
     */
    private fun withDepth(jpeg: ByteArray, dng: File): ByteArray {
        if (!app.nlg.core.engine.EngineFeatures.BOKEH) return jpeg
        val map = DepthMap.fileFor(dng).takeIf { it.isFile }?.let(DepthMap::read) ?: return jpeg
        return runCatching { GDepth.embed(jpeg, map) }.onFailure { Log.w(TAG, "GDepth for ${dng.name}", it) }.getOrDefault(jpeg)
    }

    /**
     * Puts the depth map into the published JPEG of [dng] when the depth was estimated after developing (setting
     * "Tiefe speichern", darkroom button). Under the development lock, so no development replaces the file meanwhile.
     */
    private suspend fun embedDepthInPublished(dng: File) = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = (store.readRecipe(dng)?.developed?.get("jpeg") as? String)?.let(Uri::parse) ?: return@runCatching
                if (resolver.getType(uri) != "image/jpeg") return@runCatching
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching
                val out = withDepth(bytes, dng)
                if (out !== bytes) resolver.openOutputStream(uri, "wt")?.use { it.write(out) }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "GDepth for ${dng.name}", it) }
        }
    }

    /**
     * Bokeh from the viewfinder (docs/35 K6) or a module that reads the depth, and no depth map yet: [develop] estimates
     * the depth before developing. Not after a failed estimate (note in the recipe), so a missing depth does not cost a
     * rendering on every development.
     */
    private fun depthFirst(dng: File, recipe: Recipe): Boolean =
        app.nlg.core.engine.EngineFeatures.BOKEH && needsDepth(recipe) && recipe.developed[DEPTH_FAILED] != true &&
            !hasDepth(dng) && depthModelReady()

    /**
     * Estimates the depth from the image of [source] (default: [developedSmall]) and stores it;
     * false without a model. The estimate runs with background priority, so the viewfinder keeps its cores.
     */
    private suspend fun estimateDepth(dng: File, source: suspend () -> Bitmap = { developedSmall(dng) }): Boolean {
        if (!app.nlg.core.engine.EngineFeatures.BOKEH) return false
        val estimator = DepthEstimator.shared(context) ?: return false
        val bmp = source()
        val t0 = System.nanoTime()
        val map = try { inBackgroundPriority { estimator.estimate(bmp) } } finally { bmp.recycle() }
        // Deleted in the meantime: do not write an orphaned depth map
        if (!dng.exists()) return false
        map.write(DepthMap.fileFor(dng))
        // Deleted while writing (PhotoStore.delete deletes the DNG before the depth map): remove again
        if (!dng.exists()) {
            DepthMap.fileFor(dng).delete()
            return false
        }
        Log.i(TAG, "${dng.name}: depth ${map.width}×${map.height} in ${(System.nanoTime() - t0) / 1_000_000} ms")
        return true
    }

    /**
     * Developed photo as a bitmap, long side at most about [maxSide] (0 = full size). If the published file cannot be
     * decoded (JPEG XL has no platform decoder, or the file is gone), the photo is rendered from the DNG per the recipe.
     */
    internal suspend fun developedBitmap(dng: File, maxSide: Int): Bitmap {
        val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
        if (recipe.developed["jpeg"] !is String) throw IllegalStateException("not developed")
        return try {
            withContext(Dispatchers.IO) { store.decodeDeveloped(dng, maxSide) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "${dng.name}: developed file not decodable (${e.message}), rendering from the DNG")
            renderDeveloped(dng, maxSide)
        }
    }

    /**
     * Developed photo for the depth estimate, long side at most [DEPTH_SIDE]. If the published file cannot be decoded
     * (JPEG XL), the darkroom proxy ([depthImage]) is used instead of a full-size rendering ([renderDeveloped]).
     */
    private suspend fun developedSmall(dng: File): Bitmap {
        val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
        if (recipe.developed["jpeg"] !is String) throw IllegalStateException("not developed")
        return try {
            withContext(Dispatchers.IO) { store.decodeDeveloped(dng, DEPTH_SIDE) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "${dng.name}: developed file not decodable (${e.message}), depth from the darkroom proxy")
            lock.withLock { withContext(Dispatchers.Default) { depthImage(dng, recipe) } }
        }
    }

    /**
     * Renders the photo from the DNG like [develop] (recipe, format, crop), but as sRGB pixels without a file; long side
     * about [maxSide] (0 = size of the photo). Waits for the engine.
     */
    internal suspend fun renderDeveloped(dng: File, maxSide: Int): Bitmap = lock.withLock {
        withContext(Dispatchers.Default) {
            val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
            shading(dng, recipe)
            val pack = library.prepare(recipe.film, recipe.output, recipe.adjustments.groups.values)
            val st = recipe.file?.settings(settings.current) ?: settings.current
            var file = fileOutput(recipe, st, location = false)
                .copy(format = Developer.Output.Format.RGBA8, displayP3 = false, exif = null)
            if (maxSide > 0) {
                // Long : short of the output; without a fixed format the sensor's 4:3
                val ratio = file.aspect.takeIf { it >= 1.0 } ?: (4.0 / 3.0)
                file = file.copy(megapixels = maxSide.toDouble() * maxSide / ratio / 1e6, frameLong = 0, frameShort = 0)
            }
            val developed = withDev { it.developEncoded(request(dng, recipe, pack, file)) }
            val result = developed.result
            Bitmap.createBitmap(result.width, result.height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(developed.encoded)
            }
        }
    }

    /**
     * Small image of the photo for the depth estimate before developing: the darkroom proxy (long side [DEPTH_SIDE]) with
     * the look of the recipe, cropped like the output and upright like the developed image. The film pass runs at the small
     * size, not at full size as in [renderDeveloped]. Without bokeh and further exposures; the depth does not need them.
     */
    private fun depthImage(dng: File, recipe: Recipe): Bitmap = openDarkroom(dng, DEPTH_SIDE).use { s ->
        photoFrame(recipe).let { s.setFormat(it.ratio, it.longMm) }
        val pack = library.prepare(recipe.film, recipe.output, recipe.adjustments.groups.values)
        s.setLook(pack.absolutePath, recipe.film, recipe.output, recipe.cctK ?: 0.0, recipe.filters, recipe.aging,
            recipe.cross, adjust = recipe.adjustments.engineJson())
        val settings = recipe.settings.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed)
        val pixels = s.render(settings)
        val i = s.info()
        val raw = Bitmap.createBitmap(i.width, i.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
        val m = PhotoStore.orientationMatrix(i.orientation) ?: return@use raw
        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
    }

    /**
     * Format of the photo of [recipe] with the look [adjustments] and [control] (value by qualified name): [PhotoFrame].
     */
    fun photoFrame(recipe: Recipe, adjustments: Adjustments = recipe.adjustments,
                   control: (String) -> Float? = { recipe.settings[it] },
                   st: AppSettings = recipe.file?.settings(settings.current) ?: settings.current): PhotoFrame =
        PhotoFrame.of(st.aspect, adjustments.modules.any { library.module(it)?.plugin == "multi-exposure" }, control)

    /** File output per the settings (09 §3, §5) with EXIF from the recipe. */
    fun fileOutput(recipe: Recipe, st: AppSettings, location: Boolean = true): Developer.Output {
        val p3 = st.colorSpace == OutputColorSpace.DISPLAY_P3
        val frame = photoFrame(recipe, st = st)
        return Developer.Output(
            format = when (st.fileFormat) {
                FileFormat.JPEG -> Developer.Output.Format.JPEG
                FileFormat.JXL -> Developer.Output.Format.JXL
                FileFormat.WEBP -> Developer.Output.Format.RGBA8
            },
            displayP3 = p3, aspect = frame.ratio,
            formatLongMm = frame.longMm, megapixels = st.resolution.megapixels,
            quality = st.compression.quality, subsampling420 = st.compression.subsampling420,
            exif = Exif.build(exifInfo(recipe, p3, location)),
            zoom = recipe.zoom?.crop ?: 1.0,
            frameLong = st.resolution.frameLong, frameShort = st.resolution.frameShort,
        )
    }

    /** Encoded file with EXIF and XMP in the format of the settings (09 §3.1). */
    private fun finish(result: Developer.Result, st: AppSettings, file: Developer.Output, xmp: ByteArray, dng: File): ByteArray {
        val encoded = result.encoded ?: throw IllegalStateException("develop: no file")
        return when (st.fileFormat) {
            FileFormat.JPEG -> withDepth(Xmp.insertIntoJpeg(encoded, xmp), dng)
            FileFormat.JXL -> ImageContainers.jxl(encoded, file.exif, xmp)
            FileFormat.WEBP -> webp(result, Bitmap.createBitmap(result.width, result.height, Bitmap.Config.ARGB_8888, false,
                webpColorSpace(file)).apply { copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(encoded)) }, file, xmp)
        }
    }

    private fun webpColorSpace(file: Developer.Output): android.graphics.ColorSpace =
        android.graphics.ColorSpace.get(if (file.displayP3) android.graphics.ColorSpace.Named.DISPLAY_P3
        else android.graphics.ColorSpace.Named.SRGB)

    /** WebP with EXIF and XMP from the RGBA pixels in [bmp] of [result]; recycles [bmp]. */
    private fun webp(result: Developer.Result, bmp: Bitmap, file: Developer.Output, xmp: ByteArray): ByteArray {
        val encoded = try {
            val out = java.io.ByteArrayOutputStream(bmp.byteCount / 8)
            @Suppress("DEPRECATION")
            val format = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
                else Bitmap.CompressFormat.WEBP
            check(bmp.compress(format, file.quality, out)) { "WebP encoding failed" }
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
        return ImageContainers.webp(encoded, result.width, result.height, Developer.iccProfile(file.displayP3), file.exif, xmp)
    }

    /** EXIF data from the recipe; [location] = false omits the location (sharing, 09 §3.5). */
    fun exifInfo(recipe: Recipe, displayP3: Boolean, location: Boolean = true): Exif.Info {
        val date = recipe.capturedAt.takeIf { it.length >= 19 }?.let { it.substring(0, 19).replace('-', ':').replace('T', ' ') }
        return Exif.Info(
            make = android.os.Build.MANUFACTURER, model = android.os.Build.MODEL, dateTime = date.orEmpty(),
            exposureNs = (recipe.camera["exposureNs"] as? Number)?.toLong(), iso = (recipe.camera["iso"] as? Number)?.toInt(),
            displayP3 = displayP3, location = recipe.location.takeIf { location },
            description = Xmp.summary(recipe, lookNames(recipe), labels()),
        )
    }

    /** Display names of the look from the film library; unknown ones stay at the short name. */
    fun lookNames(recipe: Recipe): Xmp.Names = runCatching {
        Xmp.Names(
            film = runCatching { library.film(recipe.film).packName }.getOrNull(),
            output = library.outputs.firstOrNull { it.id == recipe.output }?.name,
            preset = recipe.userPreset?.let { id -> library.userPresets.get(id)?.name },
            filters = recipe.filters.map { f -> library.filters.firstOrNull { it.id == f }?.name ?: f },
            aging = recipe.aging?.let { a -> library.agings.firstOrNull { it.id == a }?.name ?: a },
            modules = recipe.adjustments.modules.map { m -> library.module(m)?.name ?: m },
        )
    }.getOrDefault(Xmp.Names())

    private fun labels() = Xmp.Labels(
        exposure = context.getString(R.string.look_exposure), contrast = context.getString(R.string.look_contrast),
        grain = context.getString(R.string.look_grain), shadows = context.getString(R.string.look_shadows),
        cross = context.getString(R.string.look_cross), light = context.getString(R.string.look_light),
    )

    /** Background scope of the development; [RollService] develops rolls on the same one. */
    internal val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Previews of the film tiles; cached and with the engine only alternating with the development. */
    val filmPreviews by lazy { FilmPreviews(context, this) }

    /** Runs [block] with the engine; only one at a time, so that development and previews do not overlap. */
    internal suspend fun <T> withEngine(block: suspend () -> T): T = lock.withLock { block() }

    /** Deletes the photos in the background scope, so that it also finishes after leaving the gallery. */
    fun deleteShots(dngs: List<File>): Job = background.launch {
        // Without the development lock, otherwise the deletion would wait behind all queued developments: PhotoStore.delete
        // reads and deletes the recipe under the recipe lock. A running development then takes back its JPEG itself
        // (updateRecipe finds no recipe), a waiting one finds no recipe and does not develop.
        for (d in dngs) runCatching { store.delete(d) }
    }

    /**
     * Lens correction (docs/04 §3): remember the camera's GainMap or add it to an older DNG without one. If none is
     * remembered yet, it learns from the other photos of the same camera.
     */
    internal fun shading(dng: File, recipe: Recipe?) {
        val id = recipe?.camera?.get("id") as? String ?: return
        val cache = File(context.filesDir, "shading")
        runCatching {
            val own = DngShading.learnOrRepair(dng, cache, id)
            if (own == DngShading.Outcome.LEARNED) shadingSearchFailed.clear()
            if (own != DngShading.Outcome.NONE) return
            // The search reads all photos of the same camera; without a find, do not repeat on every development
            if (id in shadingSearchFailed) return
            val repaired = store.shots().asSequence().filter { it != dng && store.readRecipe(it)?.camera?.get("id") == id }
                .any {
                    val learned = DngShading.learnOrRepair(it, cache, id) == DngShading.Outcome.LEARNED
                    if (learned) shadingSearchFailed.clear()
                    learned && DngShading.learnOrRepair(dng, cache, id) == DngShading.Outcome.REPAIRED
                }
            if (repaired) Log.i("nlg.develop", "Lens correction added: ${dng.name}")
            else shadingSearchFailed.add(id)
        }.onFailure { Log.w("nlg.develop", "Lens correction: ${it.message}") }
    }

    /**
     * Have the development shaders compiled in the background shortly after app start (docs/41 §7): Otherwise the
     * first photo waits ≈ 0.8 s for the driver. Once per process, with a delay after the start, so that the viewfinder comes first.
     */
    // One film shader for all films: warming up with the default film suffices (null = default film of the pack)
    fun warmUpLater(film: String? = null) {
        if (warmUpStarted) return
        warmUpStarted = true
        background.launch {
            delay(WARM_UP_DELAY_MS)
            runCatching {
                lock.withLock {
                    val f = library.film(film ?: library.defaultFilm)
                    val pack = library.prepare(f.id, f.defaultOutput, emptyList())
                    val t0 = System.nanoTime()
                    withDev { it.warmUp(pack.absolutePath, f.id, f.defaultOutput) }
                    Log.i(TAG, "Warm-up in ${(System.nanoTime() - t0) / 1_000_000} ms")
                }
            }.onFailure { Log.w(TAG, "Warm-up failed", it) }
        }
    }
    @Volatile private var warmUpStarted = false

    /** Develop without waiting for the result (keeps running when the screen changes). */
    fun developInBackground(dng: File) {
        // If a job for this photo is already waiting, it reads the newest recipe at its start anyway
        val token = Any()
        if (waiting.putIfAbsent(dng, token) != null) return
        // develop() removes the marker at the start. The finally removes only its own marker, in case the job
        // ends earlier (abort while waiting for the lock), and never that of a second job that is waiting in the meantime
        _backgroundInWork.update { it + 1 }
        // invokeOnCompletion also runs if the job is cancelled before it starts
        background.launch { try { runCatching { develop(dng) } } finally { waiting.remove(dng, token) } }
            .invokeOnCompletion { _backgroundInWork.update { it - 1 } }
    }

    /** Jobs from [developInBackground] that are still waiting for the lock, with their marker. */
    private val waiting = java.util.concurrent.ConcurrentHashMap<File, Any>()

    // --- Double exposure (docs/26 §4) ---------------------------------------------------------------------------

    /**
     * Photo of the app as the first exposure: The DNG is copied as a partial exposure, film and output come from the
     * recipe. An already started image is discarded in the process. Returns film and output.
     */
    suspend fun useAsFirstExposure(dng: File): Pair<String, String> = withContext(Dispatchers.IO) {
        val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
        // Own name per use: With the fixed name "<photo>_g1.exp" two double exposures from
        // the same photo shared one file, and deleting one took the other's first exposure
        val part = File(store.shotsDir, store.newShot().nameWithoutExtension + "_g1.exp")
        startFirstExposure(PendingExposures(store.shotsDir), dng, part, recipe.film, recipe.output)
        recipe.film to recipe.output
    }

    /**
     * Preview of a partial exposure for the ghost image in the viewfinder (docs/26 §4): developed small with film and output,
     * without grain, in the position of the sensor (like the camera image). Returns RGBA, width, height; blocking.
     */
    fun ghostPreview(part: File, film: String, output: String, maxSize: Int = 1280): Triple<java.nio.ByteBuffer, Int, Int> {
        val pack = library.prepare(film, output)
        return withDev { d ->
            d.openDarkroom(part.absolutePath, maxSize).use { s ->
                s.setLook(pack.absolutePath, film, output)
                val i = s.info()
                val pixels = s.render(s.defaults().copy(grain = 0f))
                val copy = java.nio.ByteBuffer.allocateDirect(pixels.remaining()).order(java.nio.ByteOrder.nativeOrder())
                copy.put(pixels).rewind()
                Triple(copy, i.width, i.height)
            }
        }
    }

    /** Development space for a DNG (preview image); blocking, call in the background. */
    /**
     * Adjustments JSON for the darkroom: groups and blocks, plus the bokeh with the crop of the output
     * that the depth map spans (docs/35 K6).
     */
    fun darkroomAdjust(recipe: Recipe, dng: File, adjustments: Adjustments, bokeh: RecipeBokeh?): String? {
        val st = recipe.file?.settings(settings.current) ?: settings.current
        val out = fileOutput(recipe, st, location = false)
        val b = bokehEngineJson(bokeh, dng, out.aspect, out.zoom)
        // Depth of the scene for the modules: always when it exists, the controls change live without a new look
        val depth = sceneDepthPath(dng)
        if (b == null && depth == null) return adjustments.engineJson()
        val json = adjustments.engineJson()?.let(::JSONObject) ?: JSONObject()
        b?.let { json.put("bokeh", it) }
        depth?.let { json.put("depth", it) }
        return json.toString()
    }

    /** Path of the depth map for the modules that read the depth of the scene; null without one (or without depth support). */
    private fun sceneDepthPath(dng: File): String? =
        if (!app.nlg.core.engine.EngineFeatures.BOKEH) null
        else DepthMap.fileFor(dng).takeIf { it.isFile }?.absolutePath

    /** In the chosen format; a look with a format of its own ([photoFrame]) needs [DarkroomSession.setFormat]. */
    fun openDarkroom(dng: File, maxSize: Int = DarkroomSession.DEFAULT_SIZE): DarkroomSession {
        val recipe = store.readRecipe(dng)  // viewfinder measurement as in the development (docs/22 §4)
        shading(dng, recipe)
        val st = recipe?.file?.settings(settings.current) ?: settings.current  // format as in fileOutput
        return withDev {
            it.openDarkroom(dng.absolutePath, maxSize, viewMeter = recipe?.viewMeter,
                zoom = (recipe?.zoom?.crop ?: 1.0).coerceAtLeast(1.0), aspect = st.aspect.ratio,
                viewMeterLimit = recipe?.let(::viewMeterLimit) ?: false, formatLongMm = st.aspect.formatLongMm)
        }
    }

    // --- Export and sharing (M6) -------------------------------------------------------------------------------

    /** TIFF 16 bit with ICC profile, redeveloped per the recipe (film format, size, color space like the photo). */
    suspend fun exportTiff(dng: File): Uri = lock.withLock {
        withContext(Dispatchers.Default) {
            val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
            shading(dng, recipe)
            val pack = library.prepare(recipe.film, recipe.output, recipe.adjustments.groups.values)
            val st = recipe.file?.settings(settings.current) ?: settings.current
            val file = fileOutput(recipe, st).copy(format = Developer.Output.Format.TIFF16, exif = null)
            val encoded = withDev { it.developEncoded(request(dng, recipe, pack, file)) }.encoded
            store.publish(dng.nameWithoutExtension, "tif", "image/tiff") { out ->
                val channel = java.nio.channels.Channels.newChannel(out)
                while (encoded.hasRemaining()) channel.write(encoded)
            }
        }
    }

    /** Job to the engine per the recipe, shared by develop and exportTiff; only the output [file] differs. */
    private fun request(dng: File, recipe: Recipe, pack: File, file: Developer.Output) = Developer.Request(
        dngPath = dng.absolutePath, packDirectory = pack.absolutePath, film = recipe.film,
        output = recipe.output, filters = recipe.filters, aging = recipe.aging, cross = recipe.cross,
        cctK = recipe.cctK ?: 0.0, settings = recipe.settings.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed),
        adjust = engineAdjust(recipe, dng),
        meterRegion = meterRegion(recipe),
        viewMeter = recipe.viewMeter,
        viewMeterLimit = viewMeterLimit(recipe),
        file = file,
    )

    /** The recipe needs the depth map: bokeh, or a module that reads the depth of the scene is on (e.g. haze). */
    private fun needsDepth(recipe: Recipe): Boolean = recipe.bokeh != null || ModuleDepth.needed(recipe.settings)

    /** Adjustments and creative blocks for the engine, plus the further exposures (absolute paths). */
    private fun engineAdjust(recipe: Recipe, dng: File): String? {
        val long = recipe.long?.durationS?.takeIf { it > 0.0 }
        // Bokeh (docs/35 K6); the engine sets the crop from the file output
        val bokeh = bokehEngineJson(recipe.bokeh, dng, 0.0, 1.0)
        // Depth of the scene for the modules (haze), only while one of them is on
        val depth = sceneDepthPath(dng).takeIf { ModuleDepth.needed(recipe.settings) }
        if (recipe.exposures.isEmpty() && long == null && bokeh == null && depth == null) return recipe.adjustments.engineJson()
        val json = recipe.adjustments.engineJson()?.let(::JSONObject) ?: JSONObject()
        bokeh?.let { json.put("bokeh", it) }
        depth?.let { json.put("depth", it) }
        if (recipe.exposures.isNotEmpty())
            json.put("exposures", org.json.JSONArray(recipe.exposures.map { File(dng.parentFile, it.file).absolutePath }))
        // Weighting of the double exposure (docs/26): [EV of the last, EV of the earlier ones]
        val others = recipe.exposures.mapNotNull { it.ev }.firstOrNull()
        if (recipe.exposureEv != null && others != null) json.put("multiEv", org.json.JSONArray(listOf(recipe.exposureEv, others)))
        // Position of the earlier exposure (docs/26 §6), only with exactly one
        recipe.exposures.singleOrNull()?.let(ExposurePose::of)?.takeIf { !it.isIdentity }?.let { p ->
            json.put("multiTransform", org.json.JSONArray(p.matrix().toList() + listOf(p.dx, p.dy)))
        }
        long?.let { json.put("shutterS", it) }  // reciprocity with the total duration (docs/25 §4)
        return json.toString()
    }

    companion object {
        private const val TAG = "nlg.develop"

        /** Entry in the development state: depth estimation for the bokeh failed (see saveDepth). */
        const val DEPTH_FAILED = "depthFailed"
        private const val WARM_UP_DELAY_MS = 3_000L

        /** Long side of the image for the depth estimate (the model scales it down further). */
        private const val DEPTH_SIDE = 1024

        /**
         * Camera IDs for which the search for a GainMap in the other photos found nothing; applies process-wide and is cleared
         * as soon as a GainMap is learned.
         */
        private val shadingSearchFailed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        @Volatile private var instance: DevelopService? = null

        fun get(context: Context): DevelopService =
            instance ?: synchronized(this) { instance ?: DevelopService(context.applicationContext).also { instance = it } }
    }
}

/**
 * The one developer of the app. A Vulkan device loss is permanent for a developer ([DeviceLostException]): [use] then
 * closes it, creates a new one and runs the job once more. A second failure goes to the caller; the next job again
 * starts with a new developer. A loss seen elsewhere (darkroom session) is noticed by [isLost] at the next [get].
 * Generic for the unit test (no native code).
 */
internal class DeveloperHolder<T : AutoCloseable>(
    private val create: () -> T,
    private val isLost: (T) -> Boolean,
    private val onLost: (DeviceLostException) -> Unit = {},
) {
    private var current: T? = null

    /** The current developer; a new one if there is none or it is lost. */
    @Synchronized
    fun get(): T {
        current?.let { if (!isLost(it)) return it }
        drop()
        return create().also { current = it }
    }

    @Synchronized
    private fun drop(lost: T? = current) {
        if (lost == null || lost !== current) return
        current = null
        // Open darkroom sessions keep the native developer until they are closed (Developer.close)
        runCatching { lost.close() }
    }

    fun <R> use(block: (T) -> R): R {
        val d = get()
        return try {
            block(d)
        } catch (e: DeviceLostException) {
            onLost(e)
            drop(d)
            block(get())
        }
    }
}

/**
 * Limiting the viewfinder measurement (docs/22 §4.1): only without a tapped point and without a face. Then the camera
 * chose the exposure freely, and at night the viewfinder measurement would make the raw aperture too bright.
 */
/** Runs [block] on the calling thread with background priority, then restores the previous priority. */
private inline fun <T> inBackgroundPriority(block: () -> T): T {
    val tid = android.os.Process.myTid()
    val old = android.os.Process.getThreadPriority(tid)
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
    try {
        return block()
    } finally {
        runCatching { android.os.Process.setThreadPriority(old) }
    }
}

internal fun viewMeterLimit(recipe: Recipe): Boolean =
    recipe.face == null && (recipe.focus == null || recipe.focus.source == RecipeFocus.CENTER)

/**
 * Face of the recipe as a metering region in the raw (docs/22): The recipe keeps it in the viewfinder image, that is the centered
 * crop [RecipeZoom.crop] of the raw; in the raw the face therefore lies closer to the center.
 */
internal fun meterRegion(recipe: Recipe): List<Double>? {
    val f = recipe.face?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] } ?: return null
    val crop = (recipe.zoom?.crop ?: 1.0).coerceAtLeast(1.0)
    return f.map { (0.5 + (it - 0.5) / crop).coerceIn(0.0, 1.0) }
}

/**
 * Copies [dng] as the first exposure to [part] and only afterwards discards an already started image: If
 * the copy fails (storage full), the started image is kept, and no half partial file stays behind.
 */
internal fun startFirstExposure(pending: PendingExposures, dng: File, part: File, film: String, output: String) {
    val tmp = File(part.parentFile, part.name + ".tmp")
    try {
        dng.copyTo(tmp, overwrite = true)
        tmp.fsync()
        check(tmp.renameTo(part)) { "cannot write ${part.name}" }
    } catch (t: Throwable) {
        tmp.delete()
        throw t
    }
    pending.discard()
    pending.save(PendingExposures.State(film, output, 2, listOf(PendingExposures.Part(part, RecipeExposure.GALLERY))))
}
