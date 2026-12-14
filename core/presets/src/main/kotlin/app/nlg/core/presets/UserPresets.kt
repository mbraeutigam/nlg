package app.nlg.core.presets

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Own preset (docs/01 §2): builds on a film preset and stores only values and references – look (output,
 * light, filter, aging, cross), controls (as in the recipe, name → value) and adjustments (groups, baked values). Needs
 * no signature (01 §9). File in format 3 ([LookFile]); older files migrate via [RecipeV1] when read.
 */
data class UserPreset(
    val id: String,
    val name: String,
    /** Film preset it builds on, and the other core fields of the look; scene light null = from the capture. */
    override val look: LookSpec,
    /** Live controls by qualified name (core.ev …); empty = defaults of the film. */
    val settings: Map<String, Float> = emptyMap(),
    val createdAt: Long = 0L,
    /** Position in the preset bar (smaller = further front); equal positions by [createdAt]. */
    val order: Int = 0,
    /** Origin at creation: short name of the film or ID of the own preset (for "aus Warm 400" (from Warm 400)). */
    val basedOn: String? = null,
    /** Names and modules that this version does not know; written back unchanged when saving (Spec §5.4). */
    val unknown: LookFile.Unknown = LookFile.Unknown(),
    /**
     * Format value of a read file with a higher major version; it is kept when saving (like in the recipe,
     * docs/09 §2). Otherwise [FORMAT].
     */
    val format: String = FORMAT,
    /** Effect recipe that the look carries (docs/51 §2.2); null = none. */
    val effects: EffectLabel? = null,
) : LookFields by look {
    /** Preset from individual fields as before [LookSpec] (same order and defaults). */
    constructor(
        id: String,
        name: String,
        film: String,
        output: String,
        filters: List<String> = emptyList(),
        aging: String? = null,
        cross: Boolean = false,
        cctK: Double? = null,
        settings: Map<String, Float> = emptyMap(),
        adjustments: Adjustments = Adjustments(),
        createdAt: Long = 0L,
        order: Int = 0,
        basedOn: String? = null,
        unknown: LookFile.Unknown = LookFile.Unknown(),
    ) : this(id, name, LookSpec(film, output, filters, aging, cross, cctK, adjustments), settings, createdAt, order, basedOn,
        unknown)

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", if (LookFile.major(format) > LookFile.MAJOR) format else FORMAT)
        put("id", id)
        put("name", name)
        look.write(this, settings, unknown)
        put("createdAt", createdAt)
        put("order", order)
        put("basedOn", basedOn ?: JSONObject.NULL)
        putEffects(effects)
    }

    companion object {
        const val FORMAT = "nlg.userpreset/3"
        private const val PREFIX = "nlg.userpreset/"

        /**
         * Reads every format of own presets: before 3 via [RecipeV1], 3 and higher with the known values (docs/09 §2).
         * Throws [IllegalArgumentException] on a foreign format or invalid content.
         */
        fun fromJson(o: JSONObject): UserPreset {
            val format = o.optString("format")
            require(format.startsWith(PREFIX)) { "unknown preset format: $format" }
            val o3 = LookSpec.v3(o)
            // Same range clamp as on import: a name unknown when saving may be a control of this version (R48)
            val v = LookFile.read(o3).let { r ->
                r.copy(live = ModuleValueCheck.clampLive(r.live), adjustments = r.adjustments.copy(
                    moduleValues = r.adjustments.moduleValues.mapValues { (k, x) -> ModuleValueCheck.clampToRange(k, x) }))
            }
            return UserPreset(
                id = o.getString("id"),
                name = o.getString("name"),
                look = LookSpec.of(o3, v),
                settings = v.live,
                createdAt = o.optLong("createdAt", 0L),
                order = o.optInt("order", 0),
                basedOn = if (o.isNull("basedOn")) null else o.optString("basedOn").takeIf { it.isNotEmpty() }?.let(FilmIds::current),
                unknown = v.unknown,
                // Only a higher major version stays; older files are saved as format 3
                format = format.takeIf { LookFile.major(it) > LookFile.MAJOR } ?: FORMAT,
                effects = EffectLabel.of(o3),
            )
        }

        fun newId(): String = "u-" + UUID.randomUUID().toString().take(8)
    }
}

/** Own presets as JSON files in an app folder (one file per preset). */
class UserPresets(private val dir: File) {
    /** Parsed list of [all]; null after every write through this class. Files are written only here. */
    private var cache: List<UserPreset>? = null

    @Synchronized
    fun all(): List<UserPreset> = cache ?: dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { UserPreset.fromJson(JSONObject(it.readText())) }.getOrNull() }
        .sortedWith(compareBy<UserPreset>({ it.order }, { it.createdAt }))
        .also { cache = it }

    @Synchronized
    fun get(id: String): UserPreset? = file(id).takeIf { it.exists() }
        ?.let { runCatching { UserPreset.fromJson(JSONObject(it.readText())) }.getOrNull() }

    @Synchronized
    fun save(preset: UserPreset) {
        cache = null
        writeSynced(file(preset.id), preset.toJson().toString(2))
    }

    @Synchronized
    fun delete(id: String) {
        cache = null
        file(id).delete()
        thumbnail(id).delete()
    }

    /** Preview image of a preset (JPEG next to the JSON file, docs/15 §4); missing for older presets. */
    fun thumbnail(id: String): File = File(dir, "${file(id).nameWithoutExtension}.jpg")

    /** Position at the very front or the very back of the preset bar. */
    @Synchronized
    fun frontOrder(): Int = (all().minOfOrNull { it.order } ?: 1) - 1
    @Synchronized
    fun backOrder(): Int = (all().maxOfOrNull { it.order } ?: -1) + 1

    private fun file(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9_-]+"))) { "invalid preset id: $id" }
        return File(dir, "$id.json")
    }
}

/** Writes [text] to a temp file and secures it with fsync before renaming, so that no half [file] remains after a crash. */
internal fun writeSynced(file: File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.path + ".tmp")
    FileOutputStream(tmp).use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
        out.fd.sync()
    }
    check(tmp.renameTo(file)) { "cannot save ${file.name}" }
}
