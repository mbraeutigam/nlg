package app.nlg

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Visible texts belong in string resources (values/ = English, values-de/ = German), not in the code.
 * The test searches the Kotlin sources of all modules for text literals in typical UI calls.
 */
class HardcodedStringsTest {
    private val patterns = listOf(
        Regex("""\bText\(\s*"[^"]*\p{L}"""),                  // Text("…")
        Regex("""\bText\(\s*if\b[^)]*"[^"]*\p{L}"""),         // Text(if (…) "…" else "…")
        Regex("""contentDescription\s*=\s*"[^"]*\p{L}"""),    // accessibility
        Regex("""\b(title|label|placeholder)\s*=\s*\{\s*Text\(\s*"[^"]*\p{L}"""),
        Regex("""Toast\.makeText\([^,]+,\s*"[^"]*\p{L}"""),
    )

    @Test
    fun noHardcodedUiStrings() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
        val sources = listOf("app", "core", "feature").map { File(root, it) }
            .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" && "${File.separator}main${File.separator}" in it.path }.toList() }
        assertTrue("no sources found under $root", sources.isNotEmpty())
        val hits = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val code = line.substringBefore("//")
                if (patterns.any { it.containsMatchIn(code) }) "${file.relativeTo(root)}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("Hardcoded UI texts, please move them to strings.xml:\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
