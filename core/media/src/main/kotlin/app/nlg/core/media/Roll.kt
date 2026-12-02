package app.nlg.core.media

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Film roll (docs/23): one film, a fixed length, push/pull for all images. Until development the images
 * cannot be seen. [shots] are the DNG file names in capture order (frame 1 first).
 */
data class Roll(
    val id: String,
    val film: String,
    val output: String,
    val length: Int,
    val push: Double = 0.0,
    val loadedAt: String = "",
    val state: State = State.LOADED,
    val shots: List<String> = emptyList(),
    val rewoundAt: String? = null,
    val developedAt: String? = null,
    /** Published contact sheet (docs/24); null = none yet. */
    val contactSheet: String? = null,
    /** Lab passes that ended with a failure (frame or contact sheet); see [labFinishes]. */
    val labAttempts: Int = 0,
) {
    enum class State { LOADED, IN_LAB, DEVELOPED }

    val exposed: Int get() = shots.size
    val full: Boolean get() = shots.size >= length
    /** Still accepts images: loaded and not full. Otherwise a photo is developed as a normal photo. */
    val open: Boolean get() = state == State.LOADED && !full
    /** Number of the next frame (from 1). */
    val nextFrame: Int get() = shots.size + 1

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("id", id); put("film", film); put("output", output); put("length", length); put("push", push)
        put("loadedAt", loadedAt); put("state", state.name); put("shots", JSONArray(shots))
        put("rewoundAt", rewoundAt ?: JSONObject.NULL); put("developedAt", developedAt ?: JSONObject.NULL)
        put("contactSheet", contactSheet ?: JSONObject.NULL)
        if (labAttempts > 0) put("labAttempts", labAttempts)
    }

    companion object {
        const val FORMAT = "nlg.roll/1"
        val LENGTHS = listOf(12, 24, 36)
        val PUSHES = listOf(-1.0, 0.0, 1.0, 2.0)

        fun fromJson(o: JSONObject): Roll {
            val a = o.optJSONArray("shots") ?: JSONArray()
            fun opt(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
            return Roll(
                id = o.getString("id"), film = app.nlg.core.presets.FilmIds.current(o.getString("film")), output = app.nlg.core.presets.FilmIds.output(o.optString("output")),
                length = o.optInt("length", 36), push = o.optDouble("push", 0.0), loadedAt = o.optString("loadedAt"),
                state = State.entries.firstOrNull { it.name == o.optString("state") } ?: State.LOADED,
                shots = (0 until a.length()).map { a.getString(it) },
                rewoundAt = opt("rewoundAt"), developedAt = opt("developedAt"), contactSheet = opt("contactSheet"),
                labAttempts = o.optInt("labAttempts", 0),
            )
        }
    }
}

/**
 * Rolls as JSON under [dir] (filesDir/rolls). At most one roll is loaded ([Roll.State.LOADED]). The
 * modifying calls run one after another (one instance per process via [RollService]): An image thus cannot land between
 * checking and saving on a roll that has meanwhile become full or been rewound.
 */
class RollStore(private val dir: File) {

    private fun file(id: String) = File(dir, "$id.json")

    fun all(): List<Roll> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f -> runCatching { Roll.fromJson(JSONObject(f.readText())) }.getOrNull() }
        .sortedByDescending { it.id }

    fun get(id: String): Roll? = file(id).takeIf { it.exists() }?.let { Roll.fromJson(JSONObject(it.readText())) }

    /** The loaded roll; null = none. */
    fun loaded(): Roll? = all().firstOrNull { it.state == Roll.State.LOADED }

    @Synchronized
    fun save(roll: Roll): Roll {
        dir.mkdirs()
        file(roll.id).writeTextAtomic(roll.toJson().toString(2))
        return roll
    }

    /** Load a new roll; an already loaded one stays loaded (rewind or discard first). */
    @Synchronized
    fun load(film: String, output: String, length: Int, push: Double, now: LocalDateTime = LocalDateTime.now()): Roll {
        check(loaded() == null) { "a roll is already loaded" }
        require(length in 1..72) { "length $length" }
        var id = "ROLL_" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        var i = 1
        while (file(id).exists()) id = "ROLL_" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + "_" + i++
        return save(Roll(id, film, output, length, push, now.toString()))
    }

    /**
     * Image for the roll, in one go with the recipe: [write] gets the roll including the new image (frame number =
     * [Roll.exposed]) and writes the recipe, only afterwards is the roll saved. If [write] fails, the
     * roll stays unchanged. null, without calling [write], if the roll is missing or no longer open ([Roll.open]);
     * the photo is then a normal photo. Rewinding ([toLab]) waits until the recipe is in place.
     */
    @Synchronized
    fun exposeWith(id: String, dngName: String, write: (Roll) -> Unit): Roll? {
        val r = get(id)?.takeIf { it.open } ?: return null
        val next = r.copy(shots = r.shots + dngName)
        write(next)
        return save(next)
    }

    /** Rewind or full: to the lab (development follows). */
    @Synchronized
    fun toLab(id: String, now: LocalDateTime = LocalDateTime.now()): Roll {
        val r = get(id) ?: error("roll $id missing")
        return save(r.copy(state = Roll.State.IN_LAB, rewoundAt = r.rewoundAt ?: now.toString()))
    }

    @Synchronized
    fun developed(id: String, contactSheet: String?, now: LocalDateTime = LocalDateTime.now()): Roll {
        val r = get(id) ?: error("roll $id missing")
        return save(r.copy(state = Roll.State.DEVELOPED, developedAt = now.toString(), contactSheet = contactSheet, labAttempts = 0))
    }

    /**
     * A lab pass starts: count it before the first frame. A native crash or a kill by the system ends the process
     * without a return, and the pass must count anyway; [developed] resets the count.
     */
    @Synchronized
    fun labStarted(id: String): Roll {
        val r = get(id) ?: error("roll $id missing")
        return save(r.copy(labAttempts = r.labAttempts + 1))
    }

    @Synchronized
    fun delete(id: String) { file(id).delete() }
}

/** Lab passes of a roll at most: a frame or contact sheet that keeps failing must not hide the roll forever. */
internal const val MAX_LAB_ATTEMPTS = 3

/**
 * True if a lab pass that ended with [failed] finishes the roll anyway (DEVELOPED, contact sheet of the developed
 * frames): after [MAX_LAB_ATTEMPTS] passes in all; [attempts] = passes before this one.
 */
internal fun labFinishes(failed: Boolean, attempts: Int): Boolean = !failed || attempts + 1 >= MAX_LAB_ATTEMPTS

/**
 * True if the lab develops no more frames: [attempts] passes before this one ended without finishing the roll. A pass
 * that returns finishes the roll after [MAX_LAB_ATTEMPTS] passes ([labFinishes]), so only passes that ended with the
 * process (native crash, kill by the system) get here. The roll is then finished with the frames that are developed;
 * the others stay open for a manual development.
 */
internal fun labGivesUp(attempts: Int): Boolean = attempts >= MAX_LAB_ATTEMPTS
