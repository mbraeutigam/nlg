package app.nlg.core.presets

import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Own effect recipes as JSON files in an app folder (one file `<id>.json` per recipe, docs/51 §2.2). Own IDs start with
 * [PREFIX], so they never collide with a starter recipe.
 */
class EffectStacks(private val dir: File) {
    /** Parsed list of [all]; null after every write through this class. Files are written only here. */
    private var cache: List<EffectStack>? = null

    /** All own recipes, newest first; a broken file, or one whose content has another ID than its name, is skipped. */
    @Synchronized
    fun all(): List<EffectStack> = cache ?: dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f ->
            runCatching { EffectStack.fromJson(JSONObject(f.readText())) }.getOrNull()
                ?.takeIf { isOwn(it.id) && it.id == f.nameWithoutExtension }
        }
        .sortedWith(compareByDescending<EffectStack> { it.createdAt }.thenBy { it.id })
        .also { cache = it }

    fun get(id: String): EffectStack? = all().firstOrNull { it.id == id }

    @Synchronized
    fun save(stack: EffectStack) {
        cache = null
        writeSynced(file(stack.id), stack.toJson().toString(2))
    }

    @Synchronized
    fun delete(id: String) {
        cache = null
        file(id).delete()
    }

    private fun file(id: String): File {
        require(isOwn(id)) { "invalid id of an own recipe: $id" }
        return File(dir, "$id.json")
    }

    companion object {
        private const val PREFIX = "e-"
        private val ID = Regex("$PREFIX[A-Za-z0-9_-]+")

        fun isOwn(id: String): Boolean = ID.matches(id)

        fun newId(): String = PREFIX + UUID.randomUUID().toString().take(8)
    }
}
