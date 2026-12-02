package app.nlg.core.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Take a foreign DNG into the store (docs/04 §7): copy as a new capture with a recipe next to it. After that it is a
 * photo like any other: in the gallery, in the development space, redevelopable any number of times. The original stays
 * unchanged. The recipe carries no camera identifier, so that the edge shading supplement (DngShading) does not transfer own
 * measurements to foreign sensors.
 */
object DngImport {

    /** The file is not a readable DNG (not a TIFF or without DNGVersion). */
    class NotDngException : IllegalArgumentException("not a DNG")

    /** Copies [uri] as a new capture, puts [recipe] next to it and returns the DNG in the store. */
    fun import(context: Context, uri: Uri, recipe: Recipe): File {
        val store = DevelopService.get(context).store
        val dng = store.newShot()
        // Size known: refuse early instead of filling the storage (the MIME type of a DNG alone proves nothing)
        contentLength(context, uri)?.let { size ->
            if (size > MAX_BYTES) throw NotDngException()
            if (size + FREE_RESERVE > store.shotsDir.usableSpace) throw IOException("not enough free storage")
        }
        store.saveImported(dng, recipe) { tmp ->
            val input = context.contentResolver.openInputStream(uri) ?: throw NotDngException()
            input.use { src -> tmp.outputStream().use { copyChecked(src, it, tmp) } }
            if (!isDng(tmp)) throw NotDngException()
        }
        return dng
    }

    /**
     * Copies [src] to [dst] (the stream of [file]) in one pass, but checks the TIFF/DNG header on the first [HEAD_BYTES]
     * before the rest follows: A file that is not a DNG costs no copy of up to [MAX_BYTES].
     */
    internal fun copyChecked(src: InputStream, dst: OutputStream, file: File): Long {
        val head = ByteArray(HEAD_BYTES)
        var n = 0
        while (n < head.size) {
            val r = src.read(head, n, head.size - n)
            if (r < 0) break
            n += r
        }
        dst.write(head, 0, n)
        dst.flush()
        if (!isDng(file, prefix = n == head.size)) throw NotDngException()
        return n + copyLimited(src, dst, MAX_BYTES - n)
    }

    /** Size of [uri] in bytes; null if the provider does not say. */
    private fun contentLength(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0 } else null
        }
    }.getOrNull()

    /** Head that is checked before the copy (like the probe in the app); the first IFD almost always lies in it. */
    private const val HEAD_BYTES = 64 * 1024

    /** Free storage that stays after an import (recipe, developments, the system). */
    private const val FREE_RESERVE = 64L shl 20

    /** Largest accepted file: Foreign files without a limit could fill the app's storage. */
    const val MAX_BYTES = 1L shl 30

    /** Copies [src] to [dst]; aborts with [NotDngException] above [limit] bytes (the caller deletes the partial file). */
    internal fun copyLimited(src: InputStream, dst: OutputStream, limit: Long): Long {
        val buf = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val n = src.read(buf)
            if (n < 0) return total
            total += n
            if (total > limit) throw NotDngException()
            dst.write(buf, 0, n)
        }
    }

    /**
     * TIFF header (II*\0 or MM\0*) and, in the first IFD, the entry DNGVersion (tag 50706). [prefix]: [file] is only the
     * start of the file (check before the import); if the first IFD lies beyond it, the TIFF header suffices, the full check
     * follows on import.
     */
    fun isDng(file: File, prefix: Boolean = false): Boolean = runCatching {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < 8) return false
            val b0 = f.read()
            val b1 = f.read()
            val little = when {
                b0 == 'I'.code && b1 == 'I'.code -> true
                b0 == 'M'.code && b1 == 'M'.code -> false
                else -> return false
            }
            fun u16(): Int {
                val a = f.read()
                val b = f.read()
                return if (little) a or (b shl 8) else (a shl 8) or b
            }
            fun u32(): Long {
                val lo = u16().toLong()
                val hi = u16().toLong()
                return if (little) lo or (hi shl 16) else (lo shl 16) or hi
            }
            if (u16() != 42) return false
            val ifd = u32()
            if (ifd + 2 > f.length()) return prefix
            f.seek(ifd)
            val count = u16()
            if (count <= 0) return false
            if (ifd + 2 + count * 12L > f.length()) return prefix
            for (i in 0 until count) {
                f.seek(ifd + 2 + i * 12L)
                if (u16() == DNG_VERSION) return true
            }
            false
        }
    }.getOrDefault(false)

    private const val DNG_VERSION = 50706
}

/**
 * Capture time from the store's file name (scheme from PhotoStore.newShot: "NLG_yyyyMMdd_HHmmss_SSS…", also for
 * partial exposures "…_m1.exp"), in milliseconds. Unlike the modification time, it stays the same when an old DNG is
 * written later. If the name does not match, the modification time.
 *
 * The name carries local time without zone and is read in the current zone. After a move westward, an
 * old photo would thus appear to lie in the future (and e.g. in the locked gallery). Therefore at most the modification time: A
 * photo cannot have been taken after its last write.
 */
fun shotMillis(file: File): Long {
    val modified = file.lastModified()
    val stamp = SHOT_NAME.find(file.name)?.groupValues?.get(1) ?: return modified
    val named = try {
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).apply { isLenient = false }.parse(stamp)?.time
    } catch (_: ParseException) {
        null
    } ?: return modified
    return minOf(named, modified)
}

private val SHOT_NAME = Regex("^NLG_(\\d{8}_\\d{6}_\\d{3})")
