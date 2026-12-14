package app.nlg.core.presets

import org.json.JSONException
import org.json.JSONObject

/**
 * Sharing effect recipes (docs/51 §6): as a JSON file or as a QR code with the same prefix as a look, so that an older app
 * recognises it and reports that it cannot import it. Only name and values are shared. On import the same checks and limits
 * apply as for a look ([PresetShare]), and only names of the effects layer and the borrowed ones are allowed ([EffectStack]).
 */
object EffectShare {
    const val FORMAT = "nlg.effects-share/1"
    internal const val PREFIX = "nlg.effects-share/"

    /** Content for sharing (without ID and creation time); unknown entries of a newer version are kept. */
    fun toJson(e: EffectStack): JSONObject = e.toJson().apply {
        put("format", FORMAT)
        remove("id")
        remove("createdAt")
    }

    fun toQr(e: EffectStack): String = PresetShare.pack(toJson(e))

    /** Check shared content and create it as a new own recipe; throws [PresetShare.InvalidPreset] on any invalid content. */
    fun fromJson(o: JSONObject, catalog: PresetShare.Catalog, id: String = EffectStacks.newId(),
                 createdAt: Long = System.currentTimeMillis()): EffectStack = try {
        val format = o.optString("format")
        if (!format.startsWith(PREFIX)) throw PresetShare.InvalidPreset("Format $format")
        listOf("film", "output", "cctK").firstOrNull(o::has)?.let { throw PresetShare.InvalidPreset("$it in a recipe") }
        val v = EffectStack.read(o)
        val name = PresetShare.cleanName(o.optString("name"))
        if (name.isEmpty()) throw PresetShare.InvalidPreset("Name is missing")
        v.core.filters.firstOrNull { !catalog.hasFilter(it) }?.let { throw PresetShare.InvalidPreset("Filter $it unknown") }
        v.core.filmAging?.let { if (!catalog.hasAging(it)) throw PresetShare.InvalidPreset("Aging $it unknown") }
        val e = EffectStack(id, name, v.copy(live = PresetShare.checkLive(v.live),
            adjustments = PresetShare.checkAdjust(v.adjustments, catalog)), createdAt)
        if (e.values == LookFile.read(JSONObject())) throw PresetShare.InvalidPreset("empty recipe")
        e
    } catch (e: JSONException) {
        throw PresetShare.InvalidPreset("Value type: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw PresetShare.InvalidPreset("Content: ${e.message}")
    }
}

/** Shared content from a file or a QR code: a complete look or an effect recipe. */
sealed interface Shared {
    data class Look(val preset: UserPreset) : Shared
    data class Effects(val stack: EffectStack) : Shared

    companion object {
        /** The field `format` of [o] decides; throws [PresetShare.InvalidPreset] on any invalid content. */
        fun read(o: JSONObject, catalog: PresetShare.Catalog): Shared =
            if (o.optString("format").startsWith(EffectShare.PREFIX)) Effects(EffectShare.fromJson(o, catalog))
            else Look(PresetShare.fromJson(o, catalog))
    }
}
