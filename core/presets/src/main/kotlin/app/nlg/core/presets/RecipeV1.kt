package app.nlg.core.presets

import org.json.JSONArray
import org.json.JSONObject

/**
 * Migration of the formats before 3 (`nlg.recipe/1`, `nlg.userpreset/1`, `nlg.preset-share/1`, without a value) to format 3
 * ([LookFile]). Never change; state at the start of Plan 4.
 *
 * The tables are frozen (scope cut 6 in Plan 4a): if the migration were derived from the current catalog,
 * a later rename would silently change the meaning of old files. A one-off helper script created them from
 * legacy.name/legacy.index of the modules, pack_key and creative.json (not checked in). RecipeV1Test checks that every
 * target exists in the catalog.
 */
object RecipeV1 {
    /** Old name of each control (lists per element with index) → name in format 3; order of the old engine array. */
    val SETTING_NAMES: Map<String, String> = linkedMapOf(
        "ev" to "core.ev",
        "push" to "core.push",
        "contrast" to "core.contrast",
        "grain" to "grain.strength",
        "brightnessEv" to "core.brightness_ev",
        "filtrationCc[0]" to "core.filtration_cc_0",
        "filtrationCc[1]" to "core.filtration_cc_1",
        "filtrationCc[2]" to "core.filtration_cc_2",
        "printerPoints[0]" to "core.printer_points_0",
        "printerPoints[1]" to "core.printer_points_1",
        "printerPoints[2]" to "core.printer_points_2",
        "halation" to "halation.strength",
        "adjacency" to "adjacency.strength",
        "shadows" to "core.shadows",
        "strength" to "core.strength",
        "lateralCa" to "lateral_ca.strength",
        "vignetteEv" to "vignette.ev",
        "vignetteShape" to "vignette.shape",
        "fringe" to "fringe.strength",
        "fringeWidthUm" to "fringe.width_um",
        "fringeThresholdEv" to "fringe.threshold_ev",
        "fringeMode" to "fringe.mode",
        "fringeHue" to "fringe.hue",
        "crossShadowHue" to "crossover.shadow_hue",
        "crossShadow" to "crossover.shadow",
        "crossHighHue" to "crossover.high_hue",
        "crossHigh" to "crossover.high",
        "misregRxUm" to "misregister.r_x_um",
        "misregRyUm" to "misregister.r_y_um",
        "misregBxUm" to "misregister.b_x_um",
        "misregByUm" to "misregister.b_y_um",
        "fade" to "aging.fade",
        "fadeLight" to "aging.fade_light",
        "yellowing" to "aging.yellowing",
        "paperTexture" to "paper_texture.amount",
        "textureUm" to "paper_texture.size_um",
        "dust" to "dust.amount",
        "dustUm" to "dust.size_um",
        "scratches" to "dust.scratches",
        "lateralCaCenter" to "lateral_ca.center",
        "lateralCaColorInner" to "lateral_ca.color_inner",
        "lateralCaColorOuter" to "lateral_ca.color_outer",
        "lateralCaType" to "lateral_ca.type",
        "lateralCaProfile" to "lateral_ca.profile",
        "bloom" to "scene_optics.bloom",
        "highlights" to "highlights.amount",
        "bloomHighlights" to "scene_optics.bloom_highlights",
        "splitShadowHue" to "split_tone.shadow_hue",
        "splitShadow" to "split_tone.shadow",
        "splitHighHue" to "split_tone.high_hue",
        "splitHigh" to "split_tone.high",
        "splitBalance" to "split_tone.balance",
        "matte" to "matte.amount",
        "bloomTint" to "scene_optics.bloom_tint",
        "bloomTintHue" to "scene_optics.bloom_tint_hue",
        "bloomNeutral" to "scene_optics.bloom_neutral",
    )

    /** Base controls before settings.lens: key in the old settings and number of values. */
    val BASE_KEYS: List<Pair<String, Int>> = listOf(
        "ev" to 1, "push" to 1, "contrast" to 1, "grain" to 1, "brightnessEv" to 1, "filtrationCc" to 3,
        "printerPoints" to 3, "halation" to 1, "adjacency" to 1, "shadows" to 1, "strength" to 1,
    )

    /** Old names of the values in settings.lens in their order. */
    val LENS_ORDER: List<String> = listOf(
        "lateralCa",
        "vignetteEv",
        "vignetteShape",
        "fringe",
        "fringeWidthUm",
        "fringeThresholdEv",
        "fringeMode",
        "fringeHue",
        "crossShadowHue",
        "crossShadow",
        "crossHighHue",
        "crossHigh",
        "misregRxUm",
        "misregRyUm",
        "misregBxUm",
        "misregByUm",
        "fade",
        "fadeLight",
        "yellowing",
        "paperTexture",
        "textureUm",
        "dust",
        "dustUm",
        "scratches",
        "lateralCaCenter",
        "lateralCaColorInner",
        "lateralCaColorOuter",
        "lateralCaType",
        "lateralCaProfile",
        "bloom",
        "highlights",
        "bloomHighlights",
        "splitShadowHue",
        "splitShadow",
        "splitHighHue",
        "splitHigh",
        "splitBalance",
        "matte",
        "bloomTint",
        "bloomTintHue",
        "bloomNeutral",
    )

    /** End of each group in settings.lens (number of values); a partial group does not count. */
    val LENS_GROUP_ENDS: IntArray = intArrayOf(12, 24, 25, 27, 29, 30, 31, 32, 37, 38, 40, 41)

    /** Pack key from adjust.values (baked values) and adjust.moduleValues (block values) → name in format 3. */
    val PACK_KEYS: Map<String, String> = linkedMapOf(
        "graduated.stops" to "graduated.stops",
        "graduated.hardness" to "graduated.hardness",
        "graduated.angleDeg" to "graduated.angle_deg",
        "graduated.position" to "graduated.position",
        "graduated.color" to "graduated.color",
        "graduated.reverse" to "graduated.reverse",
        "graduated.edgeBlurMm" to "graduated.edge_blur_mm",
        "graduated.fNumberRef" to "graduated.f_number_ref",
        "graduated.focalLengthMm" to "graduated.focal_length_mm",
        "multi-exposure.evEach" to "multi_exposure.ev_each",
        "multi-exposure.shutterS" to "multi_exposure.shutter_s",
        "multi-exposure.intermittency" to "multi_exposure.intermittency",
        "light-leak.kind" to "light_leak.kind",
        "light-leak.strengthEv" to "light_leak.strength_ev",
        "light-leak.edge" to "light_leak.edge",
        "light-leak.sizeMm" to "light_leak.size_mm",
        "light-leak.seed" to "light_leak.seed",
        "light-leak.lightCctK" to "light_leak.light_cct_k",
        "light-leak.attenuation.green" to "light_leak.attenuation_green",
        "light-leak.attenuation.blue" to "light_leak.attenuation_blue",
        "halation.radiusUm" to "halation.radius_um",
        "halation.strength.red" to "halation.strength_red",
        "halation.strength.green" to "halation.strength_green",
        "halation.strength.blue" to "halation.strength_blue",
        "second-exposure.tau" to "sabattier_film.tau",
        "second-exposure.strengthEv" to "sabattier_film.strength_ev",
        "second-exposure.mackie" to "sabattier_film.mackie",
        "second-exposure.mackieUm" to "sabattier_film.mackie_um",
        "second-exposure.lightCctK" to "sabattier_film.light_cct_k",
        "adjacency.amount.red" to "adjacency.amount_red",
        "adjacency.amount.green" to "adjacency.amount_green",
        "adjacency.amount.blue" to "adjacency.amount_blue",
        "adjacency.radiusUm.red" to "adjacency.radius_um_red",
        "adjacency.radiusUm.green" to "adjacency.radius_um_green",
        "adjacency.radiusUm.blue" to "adjacency.radius_um_blue",
        "grain.sizeFactor" to "grain.size_factor",
        "grain.animatePreview" to "grain.animate_preview",
        "dodge-burn.edgeEv" to "dodge.edge_ev",
        "dodge-burn.edgeWidthMm" to "dodge.edge_width_mm",
        "dodge-burn.edges" to "dodge.edges",
        "dodge-burn.strokes" to "dodge.strokes",
        "second-exposure-paper.tau" to "sabattier_paper.tau",
        "second-exposure-paper.strengthEv" to "sabattier_paper.strength_ev",
        "second-exposure-paper.mackie" to "sabattier_paper.mackie",
        "second-exposure-paper.mackieUm" to "sabattier_paper.mackie_um",
        "reciprocity.amount" to "core.reciprocity_amount",
        "diffusion.strength" to "diffusion.strength",
        "diffusion.radiusUm" to "diffusion.radius_um",
        "diffusion.tail" to "diffusion.tail",
        "diffusion.levels" to "diffusion.levels",
        "diffusion.focalLengthMm" to "diffusion.focal_length_mm",
        "glow.amount" to "glow.amount",
        "glow.radiusUm" to "glow.radius_um",
        "glow.fNumberRef" to "glow.f_number_ref",
        "toning.toner" to "toning.toner",
        "toning.strength" to "toning.strength",
        "toning.bleach" to "toning.bleach",
        "veil.amount" to "veil.amount",
        "veil.radiusUm" to "veil.radius_um",
    )

    /** Variant ID (block from creative.json) → module. */
    val VARIANT_MODULE: Map<String, String> = linkedMapOf(
        "doppel" to "multi_exposure",
        "dreifach" to "multi_exposure",
        "eisenblau" to "toning",
        "himmel-nachbelichten" to "dodge",
        "pinsel" to "dodge",
        "rand-nachbelichten" to "dodge",
        "sabattier-film" to "sabattier_film",
        "sabattier-papier" to "sabattier_paper",
        "selen" to "toning",
        "sepia" to "toning",
        "sepia-teil" to "toning",
        "flou-noir1-4" to "diffusion",
        "flou1" to "diffusion",
        "flou1-2" to "diffusion",
        "flou1-4" to "diffusion",
        "flou1-8" to "diffusion",
        "verlauf-tabak" to "graduated",
        "verlauf-umgekehrt" to "graduated",
        "verlauf2-weich" to "graduated",
        "verlauf3-hart" to "graduated",
        "balgen" to "light_leak",
        "filmanfang" to "light_leak",
        "rueckwand" to "light_leak",
        "aura135" to "glow",
        "patina35" to "veil",
    )

    /** Core fields of the look at the top level → name in format 3 (scope cut 13). */
    val CORE_FIELDS: Map<String, String> = linkedMapOf(
        "filters" to "core.filters",
        "aging" to "core.film_aging",
        "cross" to "core.cross_process",
    )

    /**
     * Fields of the top level that migrate to format 3 or are newly written there. If modules, variants
     * or groups are already at the top level in an old file (no format before 3 knows them), they are dropped.
     */
    private val MOVED = setOf("settings", "adjust", "lensNamed", "filters", "aging", "cross", "modules", "variants", "groups")

    /** First major version with names (format 3); frozen, independent of [LookFile.MAJOR]. */
    private const val FIRST_NAMED_MAJOR = 3

    /**
     * true if [o] has a major version below 3 or no format value. The major version counts independently of the
     * prefix ([LookFile.majorOf]); the caller checks which format is expected.
     */
    fun isOld(o: JSONObject): Boolean = LookFile.majorOf(o) < FIRST_NAMED_MAJOR

    /**
     * [o] in format 3: settings, adjust, lensNamed, filters, aging and cross become settings, modules, variants and
     * groups. Reading works as before (RecipeSettings.from): a base control takes the first value, a list only with
     * exactly the matching length, lens from 12 values up to the end of the last complete group; surplus values
     * are dropped. Unknown keys in settings, adjust.values and adjust.moduleValues stay under their old
     * name, an unknown variant as an entry in modules; likewise a second variant of the same module (as before only the
     * first one takes effect). All other fields, also format, stay unchanged.
     */
    fun toV3(o: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) if (k !in MOVED) out.put(k, o.get(k))

        val settings = JSONObject()
        o.optJSONObject("settings")?.let { s ->
            for ((key, n) in BASE_KEYS) {
                if (!s.has(key)) continue
                val a = s.getJSONArray(key)
                if (n == 1) {
                    if (a.length() >= 1) settings.put(SETTING_NAMES.getValue(key), a.getDouble(0))
                } else if (a.length() == n) {
                    for (i in 0 until n) settings.put(SETTING_NAMES.getValue("$key[$i]"), a.getDouble(i))
                }
            }
            if (s.has("lens")) {
                val a = s.getJSONArray("lens")
                val n = LENS_GROUP_ENDS.lastOrNull { it <= a.length() } ?: 0
                for (i in 0 until n) settings.put(SETTING_NAMES.getValue(LENS_ORDER[i]), a.getDouble(i))
            }
            val known = BASE_KEYS.map { it.first }.toSet() + "lens"
            for (k in s.keys()) if (k !in known) settings.put(k, s.get(k))
        }

        val adjust = o.optJSONObject("adjust")
        for (block in listOf("values", "moduleValues")) {
            val m = adjust?.optJSONObject(block) ?: continue
            for (k in m.keys()) settings.put(PACK_KEYS[k] ?: k, m.get(k))
        }

        o.optJSONArray("filters")?.takeIf { it.length() > 0 }?.let { f ->
            settings.put(CORE_FIELDS.getValue("filters"), JSONArray().apply { for (i in 0 until f.length()) put(f.getString(i)) })
        }
        if (!o.isNull("aging")) o.optString("aging").takeIf { it.isNotEmpty() }?.let {
            settings.put(CORE_FIELDS.getValue("aging"), it)
        }
        if (o.optBoolean("cross", false)) settings.put(CORE_FIELDS.getValue("cross"), true)

        val modules = JSONArray()
        val variants = JSONObject()
        adjust?.optJSONArray("modules")?.let { a ->
            for (i in 0 until a.length()) {
                val id = a.getString(i)
                val module = VARIANT_MODULE[id]
                if (module != null && !variants.has(module)) {
                    modules.put(module)
                    variants.put(module, id)
                } else modules.put(id)
            }
        }

        out.put("settings", settings)
        out.put("modules", modules)
        out.put("variants", variants)
        out.put("groups", adjust?.optJSONObject("groups") ?: JSONObject())
        return out
    }
}
