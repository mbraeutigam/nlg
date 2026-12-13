package app.nlg

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * No brand or product names in the project (docs/06, docs/36 C2). The denylist exists only as SHA-256 of the
 * denied words (`config/brand-denylist.sha256`), so that it does not itself contain any names. All text files and
 * all file names are checked, except third-party code and build outputs. Words are compared in lowercase and
 * without hyphens ("Ab-C" → "abc", "X-12" → "x12").
 */
class BrandNamesTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    /** Folders that are not part of the project itself or are generated. */
    private val skipDirs = setOf(".git", "build", ".cxx", ".gradle", ".kotlin", ".idea", ".venv", "venv", "cache", "out",
        "third_party", "private", "captures", "__pycache__", ".pytest_cache", "nlglab.egg-info")

    private val textExtensions = setOf("kt", "kts", "java", "cpp", "cc", "c", "h", "hpp", "glsl", "comp", "frag", "vert",
        "py", "md", "yaml", "yml", "json", "xml", "txt", "csv", "toml", "cmake", "properties", "pro", "sh", "gitignore")

    /**
     * Technically necessary identifiers from standards (APP14 marker in JPEG, XMP namespace, MIME type of the DNG), allowed
     * only in these files. Key: checksum of the word.
     */
    private val allowed = mapOf(
        "ee9021c8" to setOf("Xmp.kt", "jpegdec.cpp",
            "jpeg_baseline.py", "CaptureEndToEndTest.kt", "XmpTest.kt", "PhotoStore.kt", "ImageContainers.kt",
            "ImageContainersTest.kt", "PhotoExport.kt", "DarkroomImport.kt", "ExifJpegTest.kt", "test_raw.cpp",
            "GDepth.kt", "37-model-download.md"),
    )

    /**
     * Patent review (docs/39) and the plans that summarize it: companies appear there as patent holders, not as
     * models for a product. Only these words (checksums) are allowed, and only in these files.
     */
    private val patentDocs = setOf("39-patent-review.md", "42-lenses-wave-3.md", "43-lenses-wave-4.md")
    private val patentHolders = setOf("059e8127", "7a535665", "8035d8fc", "86178211", "9f1e3965", "bf895aab", "e794f4fb",
        "ee9021c8")

    private fun sha(word: String): String =
        MessageDigest.getInstance("SHA-256").digest(word.toByteArray()).joinToString("") { "%02x".format(it) }

    private val tokenRx = Regex("""(?<![a-z0-9])[a-z][a-z0-9]*""")
    private val joinRx = Regex("""(?<![a-z0-9])([a-z][a-z0-9]*)-([a-z0-9]+)(?![a-z0-9])""")

    /** Words of a line, plus the contracted hyphenated pairs. */
    internal fun words(line: String): Set<String> {
        val s = line.lowercase().replace('ä', 'a').replace('ö', 'o').replace('ü', 'u')
        return tokenRx.findAll(s).map { it.value }.toSet() + joinRx.findAll(s).map { it.groupValues[1] + it.groupValues[2] }
    }

    @Test
    fun noBrandNames() {
        val denied = File(root, "config/brand-denylist.sha256").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.trim() }.toSet()
        assertTrue("Denylist empty", denied.size > 20)
        val files = root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile }.toList()
        val hits = mutableListOf<String>()
        for (f in files) {
            val rel = f.relativeTo(root).path
            if (rel == "config/brand-denylist.sha256") continue
            fun check(where: String, text: String) {
                for (w in words(text)) {
                    val h = sha(w)
                    val ok = allowed[h.take(8)]?.contains(f.name) == true || (f.name in patentDocs && h.take(8) in patentHolders)
                    if (h in denied && !ok) hits += "$where  (word checksum ${h.take(8)})"
                }
            }
            check("$rel (file name)", f.name)
            if (f.extension in textExtensions || f.name == ".gitignore") {
                runCatching { f.readLines() }.getOrNull()?.forEachIndexed { i, line -> check("$rel:${i + 1}", line) }
            }
        }
        assertTrue("Brand or product names found (docs/36):\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun wordsJoinHyphens() {
        assertTrue("x12" in words("X-12"))
        assertTrue("abc" in words("Ab-C"))
        assertTrue("e7" !in words("x = 1e7"))
    }
}
