package app.nlg.core.presets

import android.content.Context
import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONObject
import java.io.File

/**
 * Preset packs of the app (docs/12 §5; generated with `nlglab pack-export`). The engine bakes from them the
 * preview tables for every combination of film, output and scene light. The engine reads files, so
 * the base and the films and outputs used are copied to filesDir/packs/<state> on first use.
 */
class FilmLibrary(private val context: Context) {

    /** A film. Names are proper names (06) and are not translated. */
    data class Film(
        val id: String,
        val name: String,
        val type: String,
        val outputs: List<String>,
        val defaultOutput: String,
        val balanceCctK: Double,
        /** Outputs after cross processing (empty for black-and-white); the first is the default. */
        val crossOutputs: List<String> = emptyList(),
        /** Family ("Warm", "Kino Tag"), translated; name of the entry in the preset bar. */
        val family: String,
        /** Speed within the family (ISO), null without. */
        val speed: Int?,
        /** Identifier of the base film if this is a variant ("cinemanight400-halo" → "cinemanight400"), otherwise null. */
        val variantOf: String?,
        /** Position in the preset bar (color wheel from warm to cold, then black-and-white). */
        val order: Int,
        /** Black-and-white film. */
        val monochrome: Boolean,
        /** Fixed name from the pack (English), independent of the language: for the photos' metadata. */
        val packName: String = name,
    )

    /** An output (scan, print, paper, light table); [name] is the name in the pack, the app translates via [id]. */
    data class Output(val id: String, val name: String, val kind: String) {
        /** [kind] as [OutputKind] (unknown values: [OutputKind.UNKNOWN]). */
        val outputKind: OutputKind = OutputKind.of(kind)
    }

    /** A creative block that the engine computes when baking (front filter, aging; docs/13). */
    data class Creative(val id: String, val name: String)

    /**
     * Creative block in the viewfinder (docs/13 §7). plugin: graduated, glow, diffusion, veil, light-leak, multi-exposure,
     * dodge-burn, toning, second-exposure, second-exposure-paper. exposures: number of partial exposures.
     */
    data class Module(val id: String, val name: String, val plugin: String, val exposures: Int) {
        /** Kind for the selection (at most one block per kind). */
        val kind: String get() = kindOfPlugin(plugin)

        /** Only with black-and-white paper. */
        val paperOnly: Boolean get() = plugin == "toning" || plugin == "second-exposure-paper"
    }

    private val index: JSONObject by lazy {
        JSONObject(context.assets.open("$ROOT/index.json").bufferedReader().use { it.readText() })
    }

    private val packFilms: List<Film> by lazy { parseFilms(index) }

    /** Films and preset bar in the language [locale]; rebuilt on a language change. */
    private class Named(val locale: String, val films: List<Film>, val carousel: List<Film>)
    @Volatile private var named: Named? = null

    private fun named(): Named {
        val locale = context.resources.configuration.locales[0].toLanguageTag()
        named?.takeIf { it.locale == locale }?.let { return it }
        val list = FilmNames.localize(packFilms, context::getString)
        return Named(locale, list, FilmFamilies.carousel(list)).also { named = it }
    }

    /** All films with names in the app's language. */
    val films: List<Film> get() = named().films

    /**
     * Film without a choice (capture without film, simple view, import, warming up the development), from the pack; today
     * "Standard" without color simulation (docs/45).
     */
    val defaultFilm: String by lazy { parseDefaultFilm(index, films) }

    /** Preset bar: one entry per simulation in the order of the pack (color wheel, then black-and-white). */
    val carouselFilms: List<Film> get() = named().carousel

    /** Entry of the preset bar that [id] belongs to (representative of the family or base film of the variant). */
    fun carouselFilmFor(id: String): Film? {
        val base = FilmFamilies.baseOf(id, films)?.id ?: id
        val members = FilmFamilies.members(base, films)
        return carouselFilms.firstOrNull { c -> members.any { it.id == c.id } }
    }

    /** Films of the same family as [id] by speed (only [id] itself for a variant). */
    fun familyOf(id: String): List<Film> = FilmFamilies.members(id, films)

    /** Base film if [id] is a variant ("cinemanight400-halo" → "cinemanight400"), otherwise null. */
    fun variantBase(id: String): Film? = FilmFamilies.baseOf(id, films)

    val outputs: List<Output> by lazy {
        val list = index.getJSONArray("outputs")
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            Output(o.getString("id"), o.getString("name"), o.getString("kind"))
        }
    }

    /** Kind of the output [id]; unknown output or null yields [OutputKind.UNKNOWN]. */
    fun outputKind(id: String?): OutputKind = outputs.firstOrNull { it.id == id }?.outputKind ?: OutputKind.UNKNOWN

    private val creative: JSONObject? by lazy {
        runCatching { context.assets.open("$ROOT/creative.json").bufferedReader().use { JSONObject(it.readText()) } }.getOrNull()
    }

    /** Front filter (color, gray, conversion). */
    val filters: List<Creative> by lazy { creativeList("filters") }

    /** Aging (expired film). */
    val agings: List<Creative> by lazy { creativeList("aging") }

    /** Creative blocks in the viewfinder (graduated filter, light sources, light leak, multiple exposure, darkroom). */
    val modules: List<Module> by lazy {
        val list = creative?.optJSONArray("modules") ?: return@lazy emptyList()
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val ev = o.optJSONObject("values")?.optDouble("evEach", -1.0) ?: -1.0
            Module(o.getString("id"), o.getString("name"), o.getString("plugin"),
                exposures = if (o.getString("plugin") == "multi-exposure") Math.round(Math.pow(2.0, -ev)).toInt().coerceIn(2, 9) else 1)
        }
    }

    /** Starter recipes for effects in the order of the tiles (docs/51 §5); a broken file is left out. */
    private val starterStacks: List<EffectStack> by lazy {
        EffectStack.STARTERS.mapNotNull { id ->
            runCatching {
                EffectStack.fromJson(JSONObject(context.assets.open("effects/$id.json").bufferedReader().use { it.readText() }))
            }.getOrNull()
        }
    }

    /** Own effect recipes, stored in filesDir/effects. */
    val ownEffects: EffectStacks by lazy { EffectStacks(File(context.filesDir, "effects")) }

    /** Recipes in the order of the tiles: the own ones (newest first), then the starters. */
    val effectStacks: List<EffectStack> get() = ownEffects.all() + starterStacks

    fun effectStack(id: String): EffectStack? = effectStacks.firstOrNull { it.id == id }

    fun module(id: String): Module? = modules.firstOrNull { it.id == id }

    private fun creativeList(key: String): List<Creative> {
        val list = creative?.optJSONArray(key) ?: return emptyList()
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            Creative(o.getString("id"), o.getString("name"))
        }
    }

    fun film(id: String): Film = films.firstOrNull { it.id == id } ?: throw IllegalArgumentException("unknown film: $id")

    /** Parameter schema of all plugins (docs/12 M5). */
    val schema: PluginSchema by lazy { PluginSchema.parse(asset("schema.json")) }

    private val valueCache = HashMap<String, Map<String, Any?>>()

    /** Preset values of a film ("plugin.path" → number, switch, choice or data reference). */
    fun filmValues(id: String): Map<String, Any?> = values("films/$id/film.json")

    /** Preset values of an output. */
    fun outputValues(id: String): Map<String, Any?> = values("outputs/$id/output.json")

    /** Own presets (docs/01 §2), stored in filesDir/presets. */
    val userPresets: UserPresets by lazy { UserPresets(java.io.File(context.filesDir, "presets")) }

    private fun values(path: String): Map<String, Any?> = synchronized(valueCache) {
        valueCache.getOrPut(path) {
            val v = asset(path).optJSONObject("values") ?: JSONObject()
            v.keys().asSequence().associateWith { k -> if (v.isNull(k)) null else v.get(k) }
        }
    }

    private fun asset(path: String): JSONObject =
        JSONObject(context.assets.open("$ROOT/$path").bufferedReader().use { it.readText() })

    /**
     * Pack folder with base, this film and this output (unpacked on demand). Runs blocking (IO).
     * The state depends on the installation, so that an app update brings new packs.
     */
    @Synchronized  // viewfinder and pre-baking (docs/17 §4.3) would otherwise copy the same files at the same time
    fun prepare(filmId: String, outputId: String, extraFilms: Collection<String> = emptyList()): File {
        val film = film(filmId)
        require(outputId in film.outputs || outputId in film.crossOutputs) { "output $outputId not available for $filmId" }
        val stamp = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.filesDir, "$ROOT/$stamp")
        if (!dir.exists()) context.filesDir.resolve(ROOT).deleteRecursively()  // remove old states
        copyOnce("", dir, listOf("index.json", "pairs.json", "schema.json", "signature.json") +
            listOfNotNull("creative.json".takeIf { creative != null }))
        copyTree("basis", dir)
        copyTree("films/$filmId", dir)
        for (extra in extraFilms) copyTree("films/${film(extra).id}", dir)  // donor of adopted groups
        copyTree("outputs/$outputId", dir)
        return dir
    }

    private fun copyTree(path: String, dir: File) {
        copyOnce(path, dir, context.assets.list("$ROOT/$path").orEmpty().toList())
    }

    private fun copyOnce(path: String, dir: File, names: List<String>) {
        val target = if (path.isEmpty()) dir else File(dir, path)
        val done = File(target, ".complete")
        if (done.exists()) return
        target.mkdirs()
        for (name in names) {
            val asset = if (path.isEmpty()) "$ROOT/$name" else "$ROOT/$path/$name"
            context.assets.open(asset).use { input -> File(target, name).outputStream().use { input.copyTo(it) } }
        }
        done.writeText("ok")
    }

    companion object {
        private const val ROOT = "packs"
        const val DAYLIGHT_K = 5500.0

        private fun kindOfPlugin(plugin: String): String = when (plugin) {
            "glow", "veil", "diffusion" -> "optics"
            "graduated" -> "graduated"
            "light-leak" -> "leak"
            "multi-exposure" -> "multi"
            else -> "darkroom"
        }

        /** [Module.kind] of the blocks of the catalog module [id]; null if the module has no blocks. */
        fun kindOfBlock(id: String): String? = ModuleCatalog.MODULES.firstOrNull { it.id == id && it.selectable }?.plugin?.let(::kindOfPlugin)

        private fun shortId(ref: String) = ref.substringAfterLast('.')

        /**
         * Films from `index.json`. Family, speed, variant, position and black-and-white are written by the lab export;
         * if one of them is missing, the pack is too old or broken and reading fails with a hint to that effect.
         */
        internal fun parseFilms(index: JSONObject): List<Film> {
            val list = index.getJSONArray("films")
            return (0 until list.length()).map { i ->
                val o = list.getJSONObject(i)
                val id = o.getString("id")
                fun need(key: String) = check(o.has(key)) { "index.json: film $id lacks \"$key\" (pack export too old?)" }
                listOf("family", "speed", "variantOf", "order", "monochrome").forEach(::need)
                val outs = o.getJSONArray("outputs")
                val cross = o.optJSONArray("crossOutputs")
                Film(
                    id = id, name = o.getString("name"), type = o.optString("type", ""),
                    outputs = (0 until outs.length()).map { shortId(outs.getString(it)) },
                    defaultOutput = shortId(o.getString("defaultOutput")),
                    balanceCctK = o.optJSONObject("balance")?.optDouble("cctK", DAYLIGHT_K) ?: DAYLIGHT_K,
                    crossOutputs = cross?.let { c -> (0 until c.length()).map { shortId(c.getString(it)) } }.orEmpty(),
                    family = o.getString("family"),
                    speed = if (o.isNull("speed")) null else o.getInt("speed"),
                    variantOf = if (o.isNull("variantOf")) null else o.getString("variantOf"),
                    order = o.getInt("order"),
                    monochrome = o.getBoolean("monochrome"),
                )
            }
        }

        /** Default film from `index.json`; must be one of the films. */
        internal fun parseDefaultFilm(index: JSONObject, films: List<Film>): String {
            check(index.has("defaultFilm")) { "index.json lacks \"defaultFilm\" (pack export too old?)" }
            val id = index.getString("defaultFilm")
            check(films.any { it.id == id }) { "index.json: defaultFilm $id is not a film of the pack" }
            return id
        }
    }
}
