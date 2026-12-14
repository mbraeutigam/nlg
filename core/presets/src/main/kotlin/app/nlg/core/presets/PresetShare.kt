package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Sharing own presets (README "Decisions", docs/15 §6): as a JSON file or as a QR code, only in the
 * paid version. Only look and values are shared, no internal fields (ID, position in the bar, creation time).
 * Content in format 3 ([LookFile]); older files migrate via [RecipeV1]. On import everything is checked: format,
 * film and output, known filters (at most one), scene light as a step, aging and blocks, known controls,
 * block values according to the catalog (kind, choices), baked values according to the schema (numbers each clamped
 * to their range) and groups; names are shortened. Unknown names and modules are preserved (Spec §5.4). The
 * import creates a new preset with a new ID.
 */
object PresetShare {
    const val FORMAT = "nlg.preset-share/3"
    private const val PREFIX = "nlg.preset-share/"

    /** Prefix of the QR content; followed by Base45 (alphanumeric QR mode) of Deflate(JSON). */
    const val QR_PREFIX = "NLGP1:"

    /** Longest name after the import. */
    const val MAX_NAME = 60

    /** What the import must know; in the app from the [FilmLibrary], free in tests. */
    interface Catalog {
        fun hasFilm(id: String): Boolean
        fun outputsOf(film: String): List<String>
        /** Additional outputs of the film that apply only with cross processing (empty if there are none). */
        fun crossOutputsOf(film: String): List<String> = emptyList()
        fun hasFilter(id: String): Boolean
        fun hasAging(id: String): Boolean
        fun hasModule(id: String): Boolean
        /** Baked value according to the schema, only if it can be changed on the device (device "bake"); otherwise null. */
        fun bakeParam(key: String): PluginSchema.Param?
        /** Group that can be adopted from another film (schema.mixable). */
        fun isMixable(group: String): Boolean
    }

    class LibraryCatalog(private val library: FilmLibrary) : Catalog {
        override fun hasFilm(id: String) = library.films.any { it.id == id }
        override fun outputsOf(film: String) = library.films.firstOrNull { it.id == film }?.outputs.orEmpty()
        override fun crossOutputsOf(film: String) = library.films.firstOrNull { it.id == film }?.crossOutputs.orEmpty()
        override fun hasFilter(id: String) = library.filters.any { it.id == id }
        override fun hasAging(id: String) = library.agings.any { it.id == id }
        override fun hasModule(id: String) = library.module(id) != null
        override fun bakeParam(key: String) = library.schema.param(key)?.takeIf { it.device == PluginSchema.Device.Bake }
        override fun isMixable(group: String) = group in library.schema.mixable
    }

    /** Invalid content on import; [message] is for logs, the UI shows a text of its own. */
    class InvalidPreset(message: String) : Exception(message)

    /**
     * Scene light that the UI can represent as a step (SceneLight in core/design: daylight, shade,
     * artificial light; follow along there on changes). Other values would be silently lost when editing.
     */
    private val SCENE_LIGHTS_K = setOf(5503.0, 7500.0, 3200.0)

    /** Content for sharing (without ID, position, creation time), format 3; unknown things are included. */
    fun toJson(p: UserPreset): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("name", p.name)
        put("film", p.film)
        put("output", p.output)
        p.cctK?.let { put("cctK", it) }
        LookFile.write(this, LookFile.Values(p.settings, p.adjustments, p.look.coreFields, p.unknown))
        putEffects(p.effects)
    }

    /**
     * Check shared content and create it as a new preset ([id], [order], [createdAt] new). Throws [InvalidPreset] on any
     * invalid content, also on a wrong value type (e.g. text instead of a number).
     */
    fun fromJson(o: JSONObject, catalog: Catalog, id: String = UserPreset.newId(), order: Int = 0,
                 createdAt: Long = System.currentTimeMillis()): UserPreset = try {
        parse(o, catalog, id, order, createdAt)
    } catch (e: JSONException) {
        throw InvalidPreset("Value type: ${e.message}")
    }

    private fun parse(o: JSONObject, catalog: Catalog, id: String, order: Int, createdAt: Long): UserPreset {
        val format = o.optString("format")
        if (!format.startsWith(PREFIX)) throw InvalidPreset("Format $format")
        val o3 = LookSpec.v3(o)
        val v = try {
            LookFile.read(o3)
        } catch (e: IllegalArgumentException) {
            throw InvalidPreset("Content: ${e.message}")
        }
        val name = cleanName(o3.optString("name"))
        if (name.isEmpty()) throw InvalidPreset("Name is missing")
        val film = FilmIds.current(o3.optString("film"))
        if (!catalog.hasFilm(film)) throw InvalidPreset("Film $film unknown")
        val output = FilmIds.output(o3.optString("output"))
        val cross = v.core.crossProcess
        // With cross processing the film's pure cross outputs are also valid.
        val outputs = catalog.outputsOf(film) + if (cross) catalog.crossOutputsOf(film) else emptyList()
        if (output !in outputs) throw InvalidPreset("Output $output does not match $film")
        val filters = v.core.filters
        filters.firstOrNull { !catalog.hasFilter(it) }?.let { throw InvalidPreset("Filter $it unknown") }
        // The UI knows only one front filter; further ones would be silently lost when editing
        if (filters.size > 1) throw InvalidPreset("${filters.size} filters")
        val aging = v.core.filmAging
        if (aging != null && !catalog.hasAging(aging)) throw InvalidPreset("Aging $aging unknown")
        val cctK = if (o3.has("cctK") && !o3.isNull("cctK")) o3.getDouble("cctK") else null
        if (cctK != null && cctK !in SCENE_LIGHTS_K) throw InvalidPreset("Light $cctK K")
        val look = LookSpec(film, output, filters, aging, cross, cctK, checkAdjust(v.adjustments, catalog))
        return UserPreset(id = id, name = name, look = look, settings = checkLive(v.live), createdAt = createdAt,
            order = order, basedOn = film, unknown = v.unknown, effects = EffectLabel.of(o3))
    }

    /**
     * Name for the UI and XMP: without control characters (line breaks and tabs become a space) and unpaired
     * surrogates, runs of whitespace as one space, at most [MAX_NAME] code points (a surrogate pair is never split).
     */
    fun cleanName(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c.isHighSurrogate() && i + 1 < raw.length && raw[i + 1].isLowSurrogate() -> sb.append(c).append(raw[++i])
                c.isSurrogate() -> Unit
                c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r' -> sb.append(' ')
                c < ' ' || c == '\u007F' || c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> sb.append(c)
            }
            i++
        }
        val s = sb.toString().trim().replace(Regex("\\s+"), " ")
        if (s.codePointCount(0, s.length) <= MAX_NAME) return s
        return s.substring(0, s.offsetByCodePoints(0, MAX_NAME))
    }

    /**
     * Live controls: finite, clamped to the range if the catalog has one (R48), without a range at most
     * [ModuleValueCheck.MAX_LIVE] in magnitude. [LookFile.read] has already limited core.strength to 0 … 2.
     */
    internal fun checkLive(live: Map<String, Float>): Map<String, Float> = live.mapValues { (k, x) ->
        if (ModuleCatalog.param(k)?.range == null && abs(x) > ModuleValueCheck.MAX_LIVE) throw InvalidPreset("Control $k: value")
        ModuleValueCheck.clampLive(k, x) ?: throw InvalidPreset("Control $k: value")
    }

    internal fun checkAdjust(a: Adjustments, catalog: Catalog): Adjustments {
        // Only what the engine accepts when baking (engine/src/film/pack.cpp: groups from schema.mixable, keys with
        // device "bake"). LookFile.read has already set unknown names aside; they do not go to the engine.
        a.groups.forEach { (g, f) ->
            if (!catalog.isMixable(g) || !catalog.hasFilm(f)) throw InvalidPreset("Group $g from $f")
        }
        val values = a.values.mapValues { (k, v) ->
            val p = catalog.bakeParam(k) ?: throw InvalidPreset("Baked value $k")
            when {
                p.kind == "bool" && v is Boolean -> v
                // numbers clamped to the range of the schema (R48)
                p.kind == "number" && v is Double && v.isFinite() ->
                    p.range?.let { r -> v.coerceIn(r.start.toDouble(), r.endInclusive.toDouble()) } ?: v
                else -> throw InvalidPreset("Baked value $k")
            }
        }
        // Blocks: variant from the pack or the ID of a selectable module (default values, Plan 4b). A non-selectable
        // module is already filed under unknown by LookFile.read; here only for safety, like in the engine.
        a.modules.forEach { id ->
            if (catalog.hasModule(id)) return@forEach
            val m = ModuleCatalog.MODULES.firstOrNull { it.id == id }
            when {
                m == null -> throw InvalidPreset("Block $id unknown")
                !m.selectable -> throw InvalidPreset("Module $id is not selectable")
            }
        }
        // Kind and choices according to the catalog, numbers clamped to their range (R48)
        val moduleValues = a.moduleValues.mapValues { (k, v) ->
            try {
                ModuleValueCheck.forImport(k, v)
            } catch (e: IllegalArgumentException) {
                throw InvalidPreset("Block value ${e.message}")
            }
        }
        return a.copy(values = values, moduleValues = moduleValues)
    }

    private const val STRENGTH = "core.strength"

    /** General defaults of all live controls, as [app.nlg.core.engine.RecipeSettings] fills them in for missing names. */
    private val LIVE_DEFAULTS: Map<String, Float> by lazy {
        ModuleCatalog.PARAMS.filter { it.art == ParamArt.LIVE }.associate { p ->
            p.name to when (val d = p.default) {
                is Number -> d.toFloat()
                is Boolean -> if (d) 1f else 0f
                else -> error("${p.name}: default $d")
            }
        }
    }

    /**
     * QR content of a look. To keep the code small it leaves out every control at its general default ([LIVE_DEFAULTS]);
     * a value that merely equals the start value of the film is still written. Every reader, also an older one, fills in the
     * same defaults. [STRENGTH] is always written: without any control the look would have the start values of its film. A
     * list without it (a partial one from tests or old files) is written unchanged.
     */
    fun toQr(p: UserPreset): String {
        val full = STRENGTH !in p.settings
        return pack(toJson(p.copy(settings = p.settings.filter { (k, v) -> full || k == STRENGTH || v != LIVE_DEFAULTS[k] })))
    }

    /**
     * Counterpart to [toQr]: writes the omitted defaults into the JSON, so the imported preset keeps the full list and a
     * later change of a default does not alter it.
     */
    private fun fillDefaults(o: JSONObject) {
        if (!o.optString("format").startsWith(PREFIX) || RecipeV1.isOld(o)) return
        val s = o.optJSONObject("settings")?.takeIf { it.has(STRENGTH) } ?: return
        LIVE_DEFAULTS.forEach { (k, v) -> if (!s.has(k)) s.put(k, v.toDouble()) }
    }

    /** QR content: prefix + Base45(Deflate(JSON)). */
    internal fun pack(o: JSONObject): String {
        val bytes = o.toString().toByteArray(Charsets.UTF_8)
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        d.setInput(bytes)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return QR_PREFIX + Base45.encode(out.toByteArray())
    }

    /** Read QR content; [InvalidPreset] if it is not an NLG preset. */
    fun fromQr(text: String, catalog: Catalog, id: String = UserPreset.newId(), order: Int = 0): UserPreset =
        fromJson(unpackQr(text), catalog, id, order)

    /** JSON in the QR content [text], not yet checked for its kind ([Shared.read]); [InvalidPreset] if there is none. */
    fun unpackQr(text: String): JSONObject {
        if (!text.startsWith(QR_PREFIX)) throw InvalidPreset("not an NLG preset")
        val packed = try {
            Base45.decode(text.substring(QR_PREFIX.length))
        } catch (e: IllegalArgumentException) {
            throw InvalidPreset("Base45: ${e.message}")
        }
        val inf = Inflater(true)
        inf.setInput(packed)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > MAX_TEXT) throw InvalidPreset("too large")
            }
        } catch (e: DataFormatException) {
            throw InvalidPreset("Deflate: ${e.message}")
        } finally {
            inf.end()
        }
        return parseJson(out.toString(Charsets.UTF_8.name())).also(::fillDefaults)
    }

    /** Largest content of a shared preset (characters), as a file like unpacked from the QR code. */
    const val MAX_TEXT = 256 * 1024

    /** Deepest nesting of objects and lists, like the engine's JSON reader (engine/src/util/json.cpp). */
    const val MAX_DEPTH = 64

    /**
     * Read foreign text as a JSON object: at most [MAX_TEXT] characters and [MAX_DEPTH] levels, otherwise [InvalidPreset].
     * The JSON reader works recursively; deeply nested JSON (tiny via Deflate in the QR code) would otherwise cause a
     * StackOverflowError and crash the app. [scanDepth] checks the depth on the text before reading and
     * [checkTree] on the result afterwards, before LookFile.read or saving recurse over it. Android's reader accepts
     * NaN, Infinity and 1e999 as numbers; [checkTree] rejects them, because saving would fail on them.
     */
    fun parseJson(text: String): JSONObject {
        if (text.length > MAX_TEXT) throw InvalidPreset("too large")
        scanDepth(text)
        val o = try {
            JSONObject(text)
        } catch (e: StackOverflowError) {
            throw InvalidPreset("nested too deeply")
        } catch (e: Exception) {
            throw InvalidPreset("JSON: ${e.message}")
        }
        checkTree(o)
        return o
    }

    /** Characters at which a literal without quotes ends (org.json JSONTokener.readLiteral, with \r and \n). */
    private const val LITERAL_END = "{}[]/\\:,=;# \t\u000c\r\n"

    /**
     * Depth of objects and lists on the text, counted the way the generous reader of org.json (JSONTokener) understands the
     * characters: strings in "…" or '…' only at the start of a value, literals without quotes (also with " or
     * ' in them) up to a separator or line end, block comments, comments with // or # up to the line end
     * and the separator "=>". This way none of these forms hides brackets. Where the reader aborts with an error anyway,
     * the count may deviate: it does not recurse further there.
     */
    internal fun scanDepth(text: String) {
        var depth = 0
        var i = 0
        val n = text.length
        fun skipLine() {
            while (i < n && text[i] != '\r' && text[i] != '\n') i++
        }
        while (i < n) {
            val c = text[i]
            when {
                c == '{' || c == '[' -> if (++depth > MAX_DEPTH) throw InvalidPreset("nested too deeply")
                c == '}' || c == ']' -> depth--
                c == '"' || c == '\'' -> {  // string up to the same character without a \ before it
                    i++
                    while (i < n && text[i] != c) i += if (text[i] == '\\') 2 else 1
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val close = text.indexOf("*/", i + 2)
                    if (close < 0) return  // block comment without an end: error when reading
                    i = close + 1
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> skipLine()
                c == '#' -> skipLine()
                c == '=' && i + 1 < n && text[i + 1] == '>' -> i++
                c in LITERAL_END -> Unit  // whitespace and separators
                else -> while (i + 1 < n && text[i + 1] !in LITERAL_END) i++  // literal without quotes
            }
            i++
        }
    }

    /**
     * Parsed result without recursion: more than [MAX_DEPTH] levels or a number that is not finite (in objects and
     * lists) yields an [InvalidPreset].
     */
    internal fun checkTree(root: JSONObject) {
        val stack = ArrayDeque<Pair<Any, Int>>()
        stack.addLast(root to 1)
        while (stack.isNotEmpty()) {
            val (v, d) = stack.removeLast()
            if (d > MAX_DEPTH) throw InvalidPreset("nested too deeply")
            val children = when (v) {
                is JSONObject -> v.keys().asSequence().map { v.opt(it) }
                is JSONArray -> (0 until v.length()).asSequence().map { v.opt(it) }
                else -> emptySequence()
            }
            children.forEach {
                when {
                    it is JSONObject || it is JSONArray -> stack.addLast(it to d + 1)
                    it is Number && !it.toDouble().isFinite() -> throw InvalidPreset("number not finite")
                }
            }
        }
    }
}

/** Base45 (RFC 9285): bytes as characters of the alphanumeric QR mode. */
object Base45 {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 1) / 2 * 3)
        var i = 0
        while (i + 1 < data.size) {
            val n = (data[i].toInt() and 0xff) * 256 + (data[i + 1].toInt() and 0xff)
            sb.append(ALPHABET[n % 45]).append(ALPHABET[n / 45 % 45]).append(ALPHABET[n / 2025])
            i += 2
        }
        if (i < data.size) {
            val n = data[i].toInt() and 0xff
            sb.append(ALPHABET[n % 45]).append(ALPHABET[n / 45])
        }
        return sb.toString()
    }

    fun decode(text: String): ByteArray {
        val v = text.map { c -> ALPHABET.indexOf(c).also { require(it >= 0) { "Character '$c'" } } }
        require(v.size % 3 != 1) { "Length ${v.size}" }
        val out = ByteArrayOutputStream()
        var i = 0
        while (i + 2 < v.size) {
            val n = v[i] + v[i + 1] * 45 + v[i + 2] * 2025
            require(n <= 0xffff) { "Value $n" }
            out.write(n shr 8)
            out.write(n and 0xff)
            i += 3
        }
        if (i < v.size) {
            val n = v[i] + v[i + 1] * 45
            require(n <= 0xff) { "Value $n" }
            out.write(n)
        }
        return out.toByteArray()
    }
}
