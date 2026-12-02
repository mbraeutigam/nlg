package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Characterization of the file formats of own and shared presets: file in filesDir, JSON for sharing and QR content
 * stay character-exact (format 3), fixed example files are read field-exact, also those of format 1 (migration via
 * RecipeV1). Key order in the comparison texts as in the JSON library of the unit tests (HashMap), not
 * as on Android.
 */
class PresetFormatGoldenTest {
    private val catalog = object : PresetShare.Catalog {
        override fun hasFilm(id: String) = id in setOf("warm400", "cinemaday200")
        override fun outputsOf(film: String) = if (film == "cinemaday200") listOf("cinema") else listOf("neutral", "print")
        override fun hasFilter(id: String) = id in setOf("warm112", "pol")
        override fun hasAging(id: String) = id == "dachboden20"
        override fun hasModule(id: String) = id == "verlauf2-weich"
        override fun bakeParam(key: String) = when (key) {
            "halation.radiusUm" -> PluginSchema.Param("halation", "radiusUm", "number", "basic", PluginSchema.Device.Bake,
                range = 10f..1000f)
            "grain.animatePreview" -> PluginSchema.Param("grain", "animatePreview", "bool", "basic", PluginSchema.Device.Bake)
            else -> null
        }
        override fun isMixable(group: String) = group == "halation"
    }

    /** settings.lens with 12 values (0, 0.25 … 2.75) from format 1 under the names of format 3. */
    private val lens12 = RecipeV1.LENS_ORDER.take(12).withIndex()
        .associate { (i, n) -> RecipeV1.SETTING_NAMES.getValue(n) to i * 0.25f }

    /**
     * A full preset in format 3. The engine does not accept the lab values film-exposure.*; they are preserved as unknown
     * names.
     */
    private val full = UserPreset(
        id = "u-alt", name = "Kino Abend", film = "cinemaday200", output = "cinema", filters = listOf("warm112", "pol"),
        aging = "dachboden20", cross = true, cctK = 3200.0,
        settings = mapOf("core.ev" to 0.5f, "core.filtration_cc_0" to 2f, "core.filtration_cc_1" to -1f,
            "core.filtration_cc_2" to 10.5f) + lens12,
        adjustments = Adjustments(
            groups = mapOf("color" to "warm400"),
            modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5),
        ),
        createdAt = 123L, order = 7, basedOn = "warm400",
        unknown = LookFile.Unknown(settings = mapOf("film-exposure.name" to "x", "film-exposure.gamma" to 0.75)),
    )

    /** [full] as read back: stored presets are clamped to the catalog ranges (crossover.shadow 0 … 1). */
    private val fullRead = full.copy(settings = full.settings.mapValues { (k, v) -> ModuleValueCheck.clampLive(k, v) ?: v })

    private val minimal = UserPreset(id = "u-min", name = "Schlicht", film = "warm400", output = "neutral")

    @Test
    fun userPresetFile() {
        assertEquals(FULL_FILE, full.toJson().toString())
        assertEquals(MINIMAL_FILE, minimal.toJson().toString())
        assertEquals(fullRead, UserPreset.fromJson(JSONObject(FULL_FILE)))
        assertEquals(minimal, UserPreset.fromJson(JSONObject(MINIMAL_FILE)))
    }

    @Test
    fun oldUserPresetFilesMigrate() {
        assertEquals(fullRead, UserPreset.fromJson(JSONObject(OLD_FULL_FILE)))
        assertEquals(minimal, UserPreset.fromJson(JSONObject(OLD_MINIMAL_FILE)))
        // Format 3 is what gets saved
        assertEquals(fullRead.toJson().toString(), UserPreset.fromJson(JSONObject(OLD_FULL_FILE)).toJson().toString())
    }

    /** A higher major version stays when saving, older ones become format 3 (like in the recipe). */
    @Test
    fun newerFormatIsKept() {
        val newer = UserPreset.fromJson(JSONObject(FULL_FILE).put("format", "nlg.userpreset/4.2"))
        assertEquals("nlg.userpreset/4.2", newer.toJson().getString("format"))
        assertEquals(UserPreset.FORMAT, UserPreset.fromJson(JSONObject(OLD_FULL_FILE)).format)
        assertEquals(UserPreset.FORMAT, UserPreset.fromJson(JSONObject(FULL_FILE)).toJson().getString("format"))
    }

    @Test
    fun sharedPreset() {
        assertEquals(FULL_SHARE, PresetShare.toJson(full).toString())
        assertEquals(MINIMAL_SHARE, PresetShare.toJson(minimal).toString())
        // FULL_SHARE has two filters and a group that cannot be adopted: the import rejects that
        for (text in listOf(FULL_SHARE, OLD_FULL_SHARE)) try {
            PresetShare.fromJson(JSONObject(text), catalog)
            org.junit.Assert.fail("FULL_SHARE accepted")
        } catch (_: PresetShare.InvalidPreset) {
        }
        // The values from lens (0 … 2.75) are partly above the range of their control (crossover.shadow 0 … 1): the import clamps
        val clamped = full.settings.mapValues { (k, v) ->
            ModuleCatalog.param(k)?.range?.let { v.toDouble().coerceIn(it).toFloat() } ?: v
        }
        val shareable = full.copy(id = "u-x", order = 0, createdAt = 1L, basedOn = "cinemaday200", unknown = LookFile.Unknown(),
            settings = clamped,
            look = full.look.copy(filters = listOf("warm112"), adjustments = full.adjustments.copy(
                groups = mapOf("halation" to "warm400"),
                values = mapOf("halation.radiusUm" to 120.0, "grain.animatePreview" to true))))
        for (text in listOf(IMPORT_SHARE, OLD_IMPORT_SHARE))
            assertEquals(shareable, PresetShare.fromJson(JSONObject(text), catalog, id = "u-x", order = 0, createdAt = 1L))
        for (text in listOf(MINIMAL_SHARE, OLD_MINIMAL_SHARE))
            assertEquals(minimal.copy(id = "u-y", createdAt = 2L, basedOn = "warm400"),
                PresetShare.fromJson(JSONObject(text), catalog, id = "u-y", order = 0, createdAt = 2L))
        assertEquals(FULL_QR, PresetShare.toQr(full))
        // The QR code from format 1 contains FULL_SHARE of that time: rejected like the file
        try {
            PresetShare.fromQr(OLD_FULL_QR, catalog)
            org.junit.Assert.fail("OLD_FULL_QR accepted")
        } catch (e: PresetShare.InvalidPreset) {
            assertEquals("2 filters", e.message)
        }
    }

    private companion object {
        // Format 1 (before Plan 4a): old cases that migrate to format 3
        const val OLD_FULL_FILE =
            """{"settings":{"ev":[0.5],"lens":[0,0.25,0.5,0.75,1,1.25,1.5,1.75,2,2.25,2.5,2.75],"filtrationCc":[2,-1,10.5]},"format":"nlg.userpreset\/1","cross":true,"film":"cinemaday200","filters":["warm112","pol"],"output":"cinema","createdAt":123,"adjust":{"values":{"film-exposure.name":"x","film-exposure.gamma":0.75},"groups":{"color":"warm400"},"moduleValues":{"graduated.angleDeg":12.5},"modules":["verlauf2-weich"]},"name":"Kino Abend","cctK":3200,"id":"u-alt","aging":"dachboden20","basedOn":"warm400","order":7}"""
        const val OLD_MINIMAL_FILE =
            """{"settings":{},"format":"nlg.userpreset\/1","cross":false,"film":"warm400","filters":[],"output":"neutral","createdAt":0,"adjust":{"values":{},"groups":{}},"name":"Schlicht","cctK":null,"id":"u-min","aging":null,"basedOn":null,"order":0}"""
        const val OLD_FULL_SHARE =
            """{"output":"cinema","settings":{"ev":[0.5],"lens":[0,0.25,0.5,0.75,1,1.25,1.5,1.75,2,2.25,2.5,2.75],"filtrationCc":[2,-1,10.5]},"adjust":{"values":{"film-exposure.name":"x","film-exposure.gamma":0.75},"groups":{"color":"warm400"},"moduleValues":{"graduated.angleDeg":12.5},"modules":["verlauf2-weich"]},"format":"nlg.preset-share\/1","name":"Kino Abend","cross":true,"cctK":3200,"film":"cinemaday200","filters":["warm112","pol"],"aging":"dachboden20"}"""
        const val OLD_MINIMAL_SHARE =
            """{"output":"neutral","format":"nlg.preset-share\/1","name":"Schlicht","film":"warm400"}"""
        const val OLD_IMPORT_SHARE =
            """{"output":"cinema","settings":{"ev":[0.5],"lens":[0,0.25,0.5,0.75,1,1.25,1.5,1.75,2,2.25,2.5,2.75],"filtrationCc":[2,-1,10.5]},"adjust":{"values":{"halation.radiusUm":120,"grain.animatePreview":true},"groups":{"halation":"warm400"},"moduleValues":{"graduated.angleDeg":12.5},"modules":["verlauf2-weich"]},"format":"nlg.preset-share\/1","name":"Kino Abend","cross":true,"cctK":3200,"film":"cinemaday200","filters":["warm112"],"aging":"dachboden20"}"""
        const val OLD_FULL_QR =
            """NLGP1:*ZBQVP7I0*S1OY2JPEKTDA${'$'}A.+N9HN12QU77${'$'}HH4:D18PP7IYFL6BSWLBAH0M:83XR%8QK.29+LM/L1P0C/H512PR2Y%E64M.TECJ78*U+SP14JG3ASUE:-8O5B2+UM8M8G21OC PF+3R 5FY${'$'}CL EA6UQ1CV3RT.OITOOYMIEJR6D.112RF6:KSY9A-U81M%IN%P1Q-BXFDBXC-78A4U RS5KOBACVMA*KO5UB9*DHQQSRU8P69WGNT7RL4P969WR70O:17MZHTCCWK5WG7O6E/7C0*LZ7SK-H%II6BPVYQTGHEVMF*5P6J3FOT%L9+J J6IJL2RM+U9Q6I4Y0BHDS P9 7EUDQLB*IJ3F1-VLZ62INAJ461NTS%N:KNC2SY/662EWO5O${'$'}T9.D C5DJPFIFYO8%XS+ECN 8L9SLN9LWM52"""
    
        // Format 3
        const val FULL_FILE =
            """{"settings":{"crossover.shadow":2.25,"core.ev":0.5,"graduated.angle_deg":12.5,"vignette.ev":0.25,"crossover.high_hue":2.5,"crossover.shadow_hue":2,"fringe.width_um":1,"crossover.high":2.75,"fringe.strength":0.75,"fringe.hue":1.75,"film-exposure.name":"x","core.filtration_cc_1":-1,"fringe.threshold_ev":1.25,"core.filtration_cc_2":10.5,"vignette.shape":0.5,"core.film_aging":"dachboden20","core.filters":["warm112","pol"],"core.cross_process":true,"lateral_ca.strength":0,"film-exposure.gamma":0.75,"core.filtration_cc_0":2,"fringe.mode":1.5},"format":"nlg.userpreset\/3","groups":{"color":"warm400"},"film":"cinemaday200","variants":{"graduated":"verlauf2-weich"},"modules":["graduated"],"output":"cinema","createdAt":123,"name":"Kino Abend","cctK":3200,"id":"u-alt","basedOn":"warm400","order":7}"""
        const val MINIMAL_FILE =
            """{"settings":{},"format":"nlg.userpreset\/3","groups":{},"film":"warm400","variants":{},"modules":[],"output":"neutral","createdAt":0,"name":"Schlicht","cctK":null,"id":"u-min","basedOn":null,"order":0}"""
        const val FULL_SHARE =
            """{"output":"cinema","settings":{"crossover.shadow":2.25,"core.ev":0.5,"graduated.angle_deg":12.5,"vignette.ev":0.25,"crossover.high_hue":2.5,"crossover.shadow_hue":2,"fringe.width_um":1,"crossover.high":2.75,"fringe.strength":0.75,"fringe.hue":1.75,"film-exposure.name":"x","core.filtration_cc_1":-1,"fringe.threshold_ev":1.25,"core.filtration_cc_2":10.5,"vignette.shape":0.5,"core.film_aging":"dachboden20","core.filters":["warm112","pol"],"core.cross_process":true,"lateral_ca.strength":0,"film-exposure.gamma":0.75,"core.filtration_cc_0":2,"fringe.mode":1.5},"format":"nlg.preset-share\/3","name":"Kino Abend","cctK":3200,"groups":{"color":"warm400"},"film":"cinemaday200","variants":{"graduated":"verlauf2-weich"},"modules":["graduated"]}"""
        const val MINIMAL_SHARE =
            """{"output":"neutral","settings":{},"format":"nlg.preset-share\/3","name":"Schlicht","groups":{},"film":"warm400","variants":{},"modules":[]}"""
        const val IMPORT_SHARE =
            """{"output":"cinema","settings":{"crossover.shadow":2.25,"core.ev":0.5,"graduated.angle_deg":12.5,"vignette.ev":0.25,"crossover.high_hue":2.5,"crossover.shadow_hue":2,"fringe.width_um":1,"halation.radius_um":120,"crossover.high":2.75,"fringe.strength":0.75,"fringe.hue":1.75,"core.filtration_cc_1":-1,"fringe.threshold_ev":1.25,"core.filtration_cc_2":10.5,"vignette.shape":0.5,"core.film_aging":"dachboden20","grain.animate_preview":true,"core.filters":["warm112"],"core.cross_process":true,"lateral_ca.strength":0,"core.filtration_cc_0":2,"fringe.mode":1.5},"format":"nlg.preset-share\/3","name":"Kino Abend","cctK":3200,"groups":{"halation":"warm400"},"film":"cinemaday200","variants":{"graduated":"verlauf2-weich"},"modules":["graduated"]}"""
        const val FULL_QR =
            """NLGP1:- DDWPKWS*S1O+IMDT*RD8T1RKVSPE+FC:22VHH-R0:GC+II.75EDU3T35 94Z7KR3B/CO-V6ABSSB3S9 ZDJ7I.QGL/KGBK+U9+34  PQ 3J+EDDKB05%3PQV7M88MR86W3NRT:1GWYGBIC+/QKGQVVGTX157637RLUTHZFPGSF1FXR6YK35F5*5RM6PFWMR.MJANZMFSM7U ABELCKNLTMX1HEWOG PJFAW:OC16IOP5BSHILSETL*U69P5LRV88TW3X7H*93:P9WJC%224KH:4LLEM2R20655IT:9D%0H167P4HI9U4/60FM7KJB*O0:0T884*LO7NJED+UKO8629R-75E-3%NO/QIO0H9N7BZEUMMR/IM%OBPKK*PNLIO2UZLUVD24D4.H7ZBSAY6A0CNH3P7G.EVVKO77R7YL/3QOOHGRC09J6VEUOEFXAP%TANQ+38ZR5J%9LMR7DFX*U/A84O6UU7EVEB7V/N7YAB8WP2X8QJ2 UJA7HI8HP${'$'}8F:EDD1PAFCAPVAJC1HVP1J8J086O:NJSVW5UPWCXHDL${'$'}L/G7/G0-90W J00"""
    }
}
