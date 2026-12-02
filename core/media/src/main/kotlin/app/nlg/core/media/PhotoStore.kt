package app.nlg.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Store of the captures (docs/12 M3, 04 §5): DNG and recipe stay in the app (for later developments in the
 * development space), the developed image goes as JPEG into the MediaStore (Pictures/NLG).
 */
class PhotoStore(private val context: Context) {

    /** Folder of the DNGs and recipes. */
    val shotsDir: File get() = File(context.filesDir, SHOTS).apply { mkdirs() }

    /** New file name for a capture (timestamp, unique). */
    fun newShot(now: Date = Date()): File {
        val base = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(now)
        var f = File(shotsDir, "NLG_$base.dng")
        var i = 1
        while (f.exists()) f = File(shotsDir, "NLG_${base}_${i++}.dng")
        return f
    }

    /** Recipe as a sidecar next to the DNG (same name, .json). */
    fun writeRecipe(dng: File, recipe: Recipe): File = synchronized(recipeLock) {
        RecipeCache.write(File(dng.parentFile, dng.nameWithoutExtension + ".json")) { it.writeTextAtomic(recipe.toJson().toString(2)) }
    }

    /**
     * Reads, changes and writes the recipe in one go under the lock of all recipe writers: Whoever only
     * sets a part (development state, look) thus does not overwrite a change that someone else has saved in the meantime.
     * [change] gets the state on disk, null without or with an unreadable recipe.
     */
    fun updateRecipe(dng: File, change: (Recipe?) -> Recipe): Recipe = synchronized(recipeLock) {
        change(runCatching { readRecipe(dng) }.getOrNull()).also { writeRecipe(dng, it) }
    }

    /**
     * Import (DngImport, ImageImport): [write] writes first into the temporary file "<name>.dng.tmp" in the folder of the
     * captures, then the recipe follows, and only at the end it is renamed to [dng]. If the process dies in the middle, there is never
     * a half DNG under the final name; Leftovers clears the .tmp file at the next start (only `.tmp` and
     * `.burst`). At most a recipe without DNG remains, which the gallery does not show. On an error the temporary file
     * and recipe are deleted and the error is rethrown. Camera, development state and capture time of [recipe] are
     * dropped: They belong to the template, not to the imported image.
     */
    internal fun saveImported(dng: File, recipe: Recipe, write: (File) -> Unit) {
        val tmp = File(dng.parentFile, dng.name + ".tmp")
        try {
            write(tmp)
            tmp.fsync()
            writeRecipe(dng, recipe.copy(camera = emptyMap(), developed = emptyMap(), capturedAt = ""))
            check(tmp.renameTo(dng)) { "cannot move ${dng.name}" }
        } catch (t: Throwable) {
            tmp.delete()
            File(dng.parentFile, dng.nameWithoutExtension + ".json").delete()
            throw t
        }
    }

    /** Recipe for the DNG or null; files that stayed unchanged come from [RecipeCache]. */
    fun readRecipe(dng: File): Recipe? =
        RecipeCache.read(File(dng.parentFile, dng.nameWithoutExtension + ".json")) { Recipe.fromJson(JSONObject(it.readText())) }

    /** Captures of the app, newest first (by capture time, see [captureMillis]). */
    fun shots(): List<File> = newestFirst(shotsDir.listFiles { f -> f.extension == "dng" }.orEmpty().asList()) {
        runCatching { readRecipe(it)?.capturedAt }.getOrNull()
    }

    /**
     * Delete a capture: DNG, recipe and the JPEG in the MediaStore. Under the recipe lock the recipe is read, then
     * the JPEG and afterwards the recipe is deleted, so the deletion does not have to wait behind the developments: If a
     * running development has already registered its JPEG, it is deleted along here; otherwise it finds in [updateRecipe]
     * no recipe anymore and takes back its JPEG itself. Waiting developments find no recipe and do not develop.
     */
    suspend fun delete(dng: File) = withContext(Dispatchers.IO) {
        val json = File(dng.parentFile, dng.nameWithoutExtension + ".json")
        synchronized(recipeLock) {
            // An unreadable recipe must not block the deletion
            val recipe = runCatching { readRecipe(dng) }.getOrNull()
            // The recipe is the only reference to the JPEG and the partial exposures, so first delete those, then the
            // recipe: If the process dies in between, a repeated deletion still finds them. If the recipe is
            // unreadable, the references come directly from the JSON
            val raw = if (recipe == null) runCatching { JSONObject(json.readText()) }.getOrNull() else null
            val jpeg = if (recipe != null) recipe.developed["jpeg"] as? String
                else raw?.optJSONObject("developed")?.opt("jpeg") as? String
            jpeg?.let { u -> runCatching { context.contentResolver.delete(Uri.parse(u), null, null) } }
            val parts = recipe?.exposures?.map { it.file } ?: rawExposureFiles(raw)
            // Only plain file names next to the DNG
            parts.filter { it.isNotEmpty() && File(it).name == it }.forEach { File(dng.parentFile, it).delete() }
            json.delete()
        }
        // DNG before the depth map: A depth estimate that still writes afterwards sees the missing DNG and cleans up
        dng.delete()
        DepthMap.fileFor(dng).delete()
    }

    /** Developed photo as a bitmap, long side at most about [maxSide] (0 = full size). */
    internal fun decodeDeveloped(dng: File, maxSide: Int): Bitmap {
        val recipe = readRecipe(dng) ?: throw IllegalStateException("recipe missing for ${dng.name}")
        val uri = (recipe.developed["jpeg"] as? String)?.let(Uri::parse) ?: throw IllegalStateException("not developed")
        return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (maxSide in 1 until long) d.setTargetSampleSize(maxOf(1, long / maxSide))
        }
    }

    /** File into the MediaStore: Pictures/NLG (JPEG, TIFF) or Download/NLG (DNG). */
    fun publish(displayName: String, extension: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
        val uri = publishPending(displayName, extension, mime, write)
        try {
            finishPublish(uri)
        } catch (t: Throwable) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw t
        }
        return uri
    }

    /**
     * Like [publish], but the entry stays pending (invisible to other apps) until [finishPublish]: The caller first
     * stores the URI (recipe, roll), so a process death in between leaves no image without a reference. On a failure
     * the caller deletes the entry.
     */
    fun publishPending(displayName: String, extension: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val images = mime.startsWith("image/") && mime != "image/x-adobe-dng"
        val collection = if (images) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$displayName.$extension")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (images) "Pictures/NLG" else "Download/NLG")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IllegalStateException("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: throw IllegalStateException("MediaStore stream failed")
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return uri
    }

    /**
     * IDs of this app's image entries that are still pending (one MediaStore query). A recipe that points at one of
     * them lost its [finishPublish] to a process death; MediaStore deletes such entries after a few days.
     */
    fun pendingImageIds(): Set<Long> {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val cursor = if (android.os.Build.VERSION.SDK_INT >= 30) {
            context.contentResolver.query(base, projection,
                android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY) }, null)
        } else {
            @Suppress("DEPRECATION")
            context.contentResolver.query(MediaStore.setIncludePending(base), projection,
                "${MediaStore.MediaColumns.IS_PENDING} = 1", null, null)
        }
        return cursor?.use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }.orEmpty()
    }

    /** Makes an entry from [publishPending] visible; harmless on an entry that is already visible. */
    fun finishPublish(uri: Uri) {
        check(context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null, null) == 1) { "MediaStore publish failed" }
    }

    companion object {
        private const val SHOTS = "shots"

        /** Process-wide, because several [PhotoStore] instances write the same recipe files. */
        private val recipeLock = Any()

        /** Matrix for an EXIF orientation (1 = none). */
        fun orientationMatrix(orientation: Int): Matrix? = when (orientation) {
            2 -> Matrix().apply { setScale(-1f, 1f) }
            3 -> Matrix().apply { setRotate(180f) }
            4 -> Matrix().apply { setScale(1f, -1f) }
            5 -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
            6 -> Matrix().apply { setRotate(90f) }
            7 -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
            8 -> Matrix().apply { setRotate(-90f) }
            else -> null
        }
    }
}

/**
 * Capture time in ms since 1970: [capturedAt] from the recipe (ISO with time zone), with a missing or invalid value
 * [shotMillis]. The file name alone is not suitable for sorting: It is in local time and jumps after a
 * time zone change.
 */
internal fun captureMillis(dng: File, capturedAt: String?): Long =
    capturedAt?.takeIf { it.isNotBlank() }?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        ?: shotMillis(dng)

/** [dngs] sorted by [captureMillis], newest first; for equal time by name. */
internal fun newestFirst(dngs: List<File>, capturedAt: (File) -> String?): List<File> =
    dngs.map { it to captureMillis(it, capturedAt(it)) }
        .sortedWith(compareByDescending<Pair<File, Long>> { it.second }.thenByDescending { it.first.name })
        .map { it.first }

/**
 * Writes via a temporary file and then renames: On full storage or an abort while writing, the old file
 * stays whole instead of an empty one (an empty recipe file made the gallery crash on every opening).
 */
internal fun File.writeTextAtomic(text: String) = writeBytesAtomic(text.toByteArray())

/** Like [writeTextAtomic], for binary data (depth map, copies for sharing). */
internal fun File.writeBytesAtomic(bytes: ByteArray) {
    // Own temporary file per write: With a fixed one, concurrent writers shared the same one, and the
    // second then deleted the target file
    val tmp = File.createTempFile("$name.", ".tmp", parentFile)
    try {
        // Force to disk before renaming: Otherwise after a power failure the renamed but empty file can
        // remain
        java.io.FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        // rename replaces the target file on Android (POSIX) in one step; if it fails, the old file stays whole
        check(tmp.renameTo(this)) { "cannot write $name" }
    } catch (t: Throwable) {
        tmp.delete()
        throw t
    }
}

/**
 * Forces the content of the file to disk (before a rename, like [writeBytesAtomic]): Otherwise after a power failure
 * the renamed but empty file can remain. fsync applies to the file, so a new descriptor suffices.
 */
internal fun File.fsync() {
    check(isFile) { "missing $name" }  // "rw" would otherwise create an empty file
    java.io.RandomAccessFile(this, "rw").use { it.fd.sync() }
}

/** File names of the partial exposures from the raw recipe JSON (`exposures[].file` or plain strings); for unreadable recipes. */
internal fun rawExposureFiles(raw: JSONObject?): List<String> {
    val a = raw?.optJSONArray("exposures") ?: return emptyList()
    return (0 until a.length()).mapNotNull { i ->
        when (val v = a.opt(i)) {
            is JSONObject -> v.optString("file").takeIf { it.isNotEmpty() }
            is String -> v
            else -> null
        }
    }
}

/**
 * Recipes read per file, valid as long as modification time and length stay the same (the gallery and viewfinder otherwise read
 * all recipes anew on every status change). Process-wide, so that all [PhotoStore] instances see the same entries;
 * thread-safe. An entry is accepted only if the file did not change during reading.
 */
internal object RecipeCache {
    private data class Entry(val modified: Long, val length: Long, val recipe: Recipe)

    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    /** Recipe from [file] or null if the file does not exist; read errors go to the caller as before. */
    fun read(file: File, parse: (File) -> Recipe): Recipe? {
        val key = file.absolutePath
        if (!file.exists()) {
            entries.remove(key)
            return null
        }
        val modified = file.lastModified()
        val length = file.length()
        entries[key]?.let { if (it.modified == modified && it.length == length) return it.recipe }
        val recipe = parse(file)
        if (file.lastModified() == modified && file.length() == length) entries[key] = Entry(modified, length, recipe)
        else entries.remove(key)
        return recipe
    }

    /** Writes [file] via [write] and discards the entry so that the next read parses the new state. */
    fun write(file: File, write: (File) -> Unit): File {
        val key = file.absolutePath
        entries.remove(key)
        try {
            write(file)
        } finally {
            entries.remove(key)
        }
        return file
    }

    /** For tests: forget all entries. */
    fun clear() = entries.clear()
}
