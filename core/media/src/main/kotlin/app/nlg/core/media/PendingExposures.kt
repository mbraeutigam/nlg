package app.nlg.core.media

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Started multiple exposure (docs/26 §5): earlier partial exposures (`*.exp`, DNG) next to the captures, with the film
 * and output of the first exposure and the number of exposures. Is kept in pending.json and thus survives a new
 * viewfinder and a restart of the app.
 */
class PendingExposures(private val shotsDir: File) {

    data class Part(val file: File, val source: String = RecipeExposure.CAMERA)
    data class State(val film: String, val output: String, val total: Int, val parts: List<Part>)

    private val file get() = File(shotsDir, "pending.json")

    /** Saved state; parts whose file is missing drop out; null = none. */
    fun load(): State? = runCatching {
        if (!file.exists()) return null
        val o = JSONObject(file.readText())
        val a = o.optJSONArray("parts") ?: JSONArray()
        val parts = (0 until a.length()).mapNotNull { i ->
            val v = a.get(i)
            val (name, source) = if (v is JSONObject) v.getString("file") to v.optString("source", RecipeExposure.CAMERA)
                else v.toString() to RecipeExposure.CAMERA
            File(shotsDir, name).takeIf { it.exists() }?.let { Part(it, source) }
        }
        if (parts.isEmpty()) { file.delete(); null }
        else State(app.nlg.core.presets.FilmIds.current(o.getString("film")), app.nlg.core.presets.FilmIds.output(o.getString("output")), o.optInt("total", 2), parts)
    }.getOrNull()

    fun save(state: State?) {
        if (state == null || state.parts.isEmpty()) { file.delete(); return }
        shotsDir.mkdirs()
        file.writeTextAtomic(JSONObject().put("film", state.film).put("output", state.output).put("total", state.total)
            .put("parts", JSONArray(state.parts.map { JSONObject().put("file", it.file.name).put("source", it.source) }))
            .toString())
    }

    /** Delete the parts and discard the state. */
    fun discard() {
        load()?.parts?.forEach { it.file.delete() }
        file.delete()
    }
}
