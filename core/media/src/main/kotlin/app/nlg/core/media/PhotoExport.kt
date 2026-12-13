package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.nlg.core.settings.FileFormat
import app.nlg.core.settings.OutputColorSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Output of finished photos (docs/12): film border for sharing (docs/31), contact sheet from a gallery selection
 * and per roll (docs/24), DNG export and copy for sharing without location (09 §3.5). Develops nothing itself;
 * the developed photo comes from the [PhotoStore].
 */
class PhotoExport private constructor(context: Context, private val develop: DevelopService) {
    private val context = context.applicationContext
    private val store = develop.store
    private val library = develop.library
    private val settings = develop.settings
    private val resolver = context.contentResolver

    /** Film of a photo for the border (docs/31): name, film type in the pack, frame number. */
    data class BorderInfo(val filmName: String, val filmType: String?, val number: Int) {
        val suggested: FilmBorderLayout.Style get() = FilmBorderLayout.defaultFor(filmType)
    }

    fun borderInfo(dng: File): BorderInfo? {
        val recipe = store.readRecipe(dng) ?: return null
        val film = runCatching { library.film(recipe.film) }.getOrNull()
        return BorderInfo(film?.name ?: recipe.film, film?.type, recipe.frame ?: 1)
    }

    /** Like [borderInfo], but reads the recipe and the film off the main thread. */
    suspend fun loadBorderInfo(dng: File): BorderInfo? = withContext(Dispatchers.IO) { borderInfo(dng) }

    /** Small preview of the photo with border [style] (selection in the gallery, docs/31 §4). */
    suspend fun borderPreview(dng: File, style: FilmBorderLayout.Style, inImage: Boolean, maxSide: Int = 900): Bitmap =
        withContext(Dispatchers.IO) {
            val info = borderInfo(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
            val photo = develop.developedBitmap(dng, maxSide)
            FilmBorders.render(photo, style, inImage, info.filmName, info.filmType, info.number, maxSide).also { photo.recycle() }
        }

    /**
     * Create a folder for copies for sharing and remove copies older than [SHARE_KEEP_MS]: Every share creates
     * a full-size copy, after a few hundred photos over 1 GB lay in the cache (audit 2026-11-24).
     * One day suffices for the target app to have read the file safely.
     */
    private fun prepareShareDir(dir: File) {
        dir.mkdirs()
        val old = System.currentTimeMillis() - SHARE_KEEP_MS
        dir.listFiles()?.filter { it.isFile && it.lastModified() < old }?.forEach { it.delete() }
    }

    /** Copy of the photo with border [style] as JPEG in [dir] for sharing (docs/31); the photo itself stays. */
    suspend fun shareWithBorder(dng: File, dir: File, style: FilmBorderLayout.Style, inImage: Boolean): File =
        withContext(Dispatchers.IO) {
            val info = borderInfo(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
            val photo = develop.developedBitmap(dng, 0)
            val framed = FilmBorders.render(photo, style, inImage, info.filmName, info.filmType, info.number)
            photo.recycle()
            prepareShareDir(dir)
            val jpeg = java.io.ByteArrayOutputStream().use { framed.compress(Bitmap.CompressFormat.JPEG, 92, it); it.toByteArray() }
            framed.recycle()
            File(dir, dng.nameWithoutExtension + "_rand.jpg").apply { writeBytesAtomic(jpeg) }
        }

    /**
     * Contact sheet from a gallery selection (docs/24 §3): in capture order, numbers 1 … n. Film and
     * format of the first image determine border and strips.
     */
    suspend fun contactSheetOf(dngs: List<File>): Uri? = withContext(Dispatchers.IO) {
        // By capture time like the gallery, oldest first
        val shots = newestFirst(dngs) { store.readRecipe(it)?.capturedAt }.asReversed()
            .mapNotNull { d -> store.readRecipe(d)?.let { d to it } }
            .filter { (_, r) -> r.developed["jpeg"] != null }
        if (shots.isEmpty()) return@withContext null
        val first = shots.first().second
        val film = runCatching { library.film(first.film) }.getOrNull()
        val frames = shots.mapIndexed { i, (d, r) -> ContactSheet.Frame(Uri.parse(r.developed["jpeg"] as String), i + 1, d,
            develop.photoFrame(r).isStrip) }
        val name = film?.name ?: first.film
        val sheet = ContactSheet(context).render(frames, ContactSheet.Info(name, FilmEdge.kindOf(film?.type),
            (first.file?.settings(settings.current) ?: settings.current).aspect.ratio,
            ContactSheet.caption(null, name, java.time.LocalDateTime.now().toString(), 0.0)),
            fallback = { f, side -> renderFrame(f, side) })
        val title = "SHEET_" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        store.publish(title, "jpg", "image/jpeg") { it.write(sheet) }
    }

    /**
     * Contact sheet of a roll (docs/24) into the gallery; null without developed images. [pending]: the entry stays
     * invisible until [PhotoStore.finishPublish] (the caller first stores the URI in the roll).
     */
    suspend fun contactSheet(roll: Roll, pending: Boolean = false): Uri? = withContext(Dispatchers.IO) {
        val frames = roll.shots.mapIndexedNotNull { i, name ->
            val dng = File(store.shotsDir, name)
            val recipe = store.readRecipe(dng) ?: return@mapIndexedNotNull null
            val uri = (recipe.developed["jpeg"] as? String)?.let(Uri::parse) ?: return@mapIndexedNotNull null
            ContactSheet.Frame(uri, recipe.frame ?: (i + 1), dng, develop.photoFrame(recipe).isStrip)
        }
        if (frames.isEmpty()) return@withContext null
        val film = runCatching { library.film(roll.film) }.getOrNull()
        val sheet = ContactSheet(context).render(frames, ContactSheet.Info(
            filmName = film?.name ?: roll.film, edge = FilmEdge.kindOf(film?.type),
            aspect = (store.readRecipe(File(store.shotsDir, roll.shots.first()))?.file?.settings(settings.current)
                ?: settings.current).aspect.ratio,
            caption = ContactSheet.caption(roll.id, film?.name ?: roll.film, roll.loadedAt, roll.push)),
            fallback = { f, side -> renderFrame(f, side) })
        if (pending) store.publishPending(roll.id, "jpg", "image/jpeg") { it.write(sheet) }
        else store.publish(roll.id, "jpg", "image/jpeg") { it.write(sheet) }
    }

    /** Frame of a contact sheet whose file is not decodable (JPEG XL): rendered from the DNG. */
    private suspend fun renderFrame(frame: ContactSheet.Frame, longSide: Int): Bitmap? =
        frame.dng?.let { develop.renderDeveloped(it, longSide) }

    /** DNG to Download/NLG (for other programs); returns the URI. */
    suspend fun exportDng(dng: File): Uri = withContext(Dispatchers.IO) {
        develop.shading(dng, store.readRecipe(dng))
        store.publish(dng.nameWithoutExtension, "dng", "image/x-adobe-dng") { out -> dng.inputStream().use { it.copyTo(out) } }
    }

    /**
     * Copy of the JPEG for sharing in [dir]. With "Standort beim Teilen entfernen" (remove location when sharing; default, 09 §3.5) the EXIF block
     * is rewritten without GPS; the original in the gallery keeps it.
     */
    suspend fun shareCopy(dng: File, dir: File): File = withContext(Dispatchers.IO) {
        prepareShareDir(dir)
        val recipe = store.readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
        val uri = (recipe.developed["jpeg"] as? String)?.let(Uri::parse) ?: throw IllegalStateException("not developed")
        var bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("photo missing")
        val st = recipe.file?.settings(settings.current) ?: settings.current
        val format = formatOf(bytes)
        if (settings.current.stripLocationOnShare && recipe.location != null) {
            val exif = Exif.build(develop.exifInfo(recipe, st.colorSpace == OutputColorSpace.DISPLAY_P3, location = false))
            bytes = when (format) {
                FileFormat.JPEG -> Exif.replaceInJpeg(bytes, exif)
                FileFormat.JXL -> ImageContainers.replaceExifInJxl(bytes, exif)
                FileFormat.WEBP -> ImageContainers.replaceExifInWebp(bytes, exif)
            }
        }
        dir.mkdirs()
        File(dir, dng.nameWithoutExtension + "." + format.extension).apply { writeBytesAtomic(bytes) }
    }

    companion object {
        /** For this long copies for sharing stay in the cache. */
        private const val SHARE_KEEP_MS = 24L * 60 * 60 * 1000

        /** Format of a developed file from its first bytes (older photos are JPEG). */
        internal fun formatOf(b: ByteArray): FileFormat = when {
            b.size >= 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> FileFormat.WEBP
            b.size >= 12 && String(b, 4, 4, Charsets.US_ASCII) == "JXL " -> FileFormat.JXL
            else -> FileFormat.JPEG
        }

        @Volatile private var instance: PhotoExport? = null

        fun get(context: Context): PhotoExport = instance ?: synchronized(this) {
            instance ?: PhotoExport(context.applicationContext, DevelopService.get(context)).also { instance = it }
        }
    }
}
