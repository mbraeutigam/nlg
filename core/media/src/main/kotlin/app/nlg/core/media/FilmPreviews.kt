package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.nlg.core.engine.DarkroomSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Small preview of a photo in every film, without grain, so that the film tiles show how the photo looks in the film.
 * The images live in memory and as JPEG in the cache folder. One film after another is computed and never
 * at the same time as the development, because both share the engine.
 */
class FilmPreviews internal constructor(context: Context, private val service: DevelopService) {
    private val dir = File(context.cacheDir, "film_previews")
    private val stamp = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var session: Pair<File, DarkroomSession>? = null

    /** Preview of [dng] in the film [film]: from memory or cache, otherwise computed; null on failure (the tile keeps its symbol). */
    suspend fun load(dng: File, film: String): Bitmap? {
        val key = key(dng, film)
        memory.get(key)?.let { return it }
        return withContext(worker) {
            memory.get(key)?.let { return@withContext it }
            try {
                val file = File(dir, "$key.jpg")
                val image = BitmapFactory.decodeFile(file.absolutePath) ?: render(dng, film)?.also { save(it, file) }
                image?.also { memory.put(key, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("nlg.previews", "Film preview failed: $film", e)
                null
            }
        }
    }

    /** Releases the open session when the tiles are no longer visible, so that the engine belongs to the development again. */
    fun release() {
        service.background.launch(worker) {
            service.withEngine {
                session?.second?.close()
                session = null
            }
        }
    }

    private suspend fun render(dng: File, film: String): Bitmap? = service.withEngine {
        val current = session?.takeIf { it.first == dng } ?: run {
            session?.second?.close()
            session = null
            (dng to service.openDarkroom(dng, PREVIEW_SIZE)).also { session = it }
        }
        val s = current.second
        val output = service.library.film(film).defaultOutput
        s.setLook(service.library.prepare(film, output).absolutePath, film, output)
        val pixels = s.render(s.defaults().copy(grain = 0f))
        val i = s.info()
        val raw = Bitmap.createBitmap(i.width, i.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
        PhotoStore.orientationMatrix(i.orientation)?.let { Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, it, true) } ?: raw
    }

    /** Writes the cache file; a failure only costs the cache entry, the image is still shown. */
    private fun save(image: Bitmap, file: File) {
        dir.mkdirs()
        val part = File(dir, file.name + ".part")
        try {
            part.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "encoding failed" } }
            check(part.renameTo(file)) { "cannot write ${file.name}" }
        } catch (e: Exception) {
            part.delete()
            android.util.Log.w("nlg.previews", "Film preview not cached", e)
        }
        // Only one save runs at a time (worker), so every other .part is left over from an abort
        dir.listFiles { f -> f.extension == "part" && f != part }.orEmpty().forEach { it.delete() }
        val files = dir.listFiles { f -> f.extension == "jpg" }.orEmpty()
        if (files.size > MAX_FILES) files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
    }

    // Photo, modification time, film and app version belong in the key, so that nothing outdated appears after an update.
    private fun key(dng: File, film: String): String =
        MessageDigest.getInstance("SHA-256").digest("${dng.absolutePath}|${dng.lastModified()}|$film|$stamp".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }

    private companion object {
        const val PREVIEW_SIZE = 256
        const val JPEG_QUALITY = 85
        const val MAX_FILES = 300
        const val MEMORY_BYTES = 16 * 1024 * 1024
    }
}
