package app.nlg.core.presets

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Sharing own presets: JSON and QR code (PresetShare, format 3), checks on import, old format 1, Base45. */
class PresetShareTest {
    private val catalog = object : PresetShare.Catalog {
        override fun hasFilm(id: String) = id in setOf("warm400", "cinemaday200")
        override fun outputsOf(film: String) = if (film == "cinemaday200") listOf("cinema") else listOf("neutral", "print")
        override fun crossOutputsOf(film: String) = if (film == "warm400") listOf("lighttable") else emptyList()
        override fun hasFilter(id: String) = id == "warm112"
        override fun hasAging(id: String) = id == "dachboden20"
        override fun hasModule(id: String) = id == "verlauf2-weich"
        override fun bakeParam(key: String) = BAKE[key]
        override fun isMixable(group: String) = group in setOf("halation", "sharpness", "grain", "reciprocity")
    }

    /** Baked values as in the schema (device "bake"). */
    private val BAKE = listOf(
        PluginSchema.Param("halation", "radiusUm", "number", "basic", PluginSchema.Device.Bake, range = 10f..1000f),
        PluginSchema.Param("adjacency", "amount.red", "number", "basic", PluginSchema.Device.Bake, range = 0f..2f),
        PluginSchema.Param("grain", "sizeFactor", "number", "basic", PluginSchema.Device.Bake, range = 0.25f..4f),
        PluginSchema.Param("grain", "animatePreview", "bool", "basic", PluginSchema.Device.Bake),
    ).associateBy { it.key }

    /** A full preset: all controls (also block controls), groups, baked values and a block with a value. */
    private fun full() = UserPreset(
        id = "u-alt", name = "Kino Abend Marc", film = "cinemaday200", output = "cinema", filters = listOf("warm112"),
        aging = "dachboden20", cross = false, cctK = 3200.0,
        settings = RecipeSettings.toNamed(FilmSettings(ev = 0.33f, push = 1f, contrast = 1.2f, grain = 1.5f,
            brightnessEv = -0.3f, filtrationCc = listOf(2f, -1f, 10.5f), printerPoints = listOf(0f, 1f, -2f),
            shadows = 0.1f, lateralCa = 1.37f, vignetteEv = -1f, bloom = 1.5f)),
        adjustments = Adjustments(
            groups = mapOf("halation" to "warm400"),
            values = mapOf("adjacency.amount.red" to 1.25, "grain.sizeFactor" to 0.8, "grain.animatePreview" to true),
            modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5),
        ),
        createdAt = 123L, order = 7, basedOn = "cinemaday200",
    )

    private fun share() = PresetShare.toJson(full())

    private fun rejects(o: JSONObject) {
        try {
            PresetShare.fromJson(JSONObject(o.toString()), catalog)
            fail("accepted: $o")
        } catch (_: PresetShare.InvalidPreset) {
        }
    }

    private fun qrOf(text: String): String {
        val d = java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION, true)
        d.setInput(text.toByteArray())
        d.finish()
        val buf = ByteArray(1024 * 1024)
        val packed = buf.copyOf(d.deflate(buf)).also { d.end() }
        return PresetShare.QR_PREFIX + Base45.encode(packed)
    }

    @Test
    fun jsonRoundTripKeepsLookButNotInternalFields() {
        val p = full()
        val o = PresetShare.toJson(p)
        assertEquals("nlg.preset-share/3", o.getString("format"))
        assertTrue(!o.has("id") && !o.has("order") && !o.has("createdAt") && !o.has("adjust"))
        val back = PresetShare.fromJson(JSONObject(o.toString()), catalog, id = "u-neu", order = -3, createdAt = 9L)
        assertEquals(p.copy(id = "u-neu", order = -3, createdAt = 9L), back)
    }

    @Test
    fun qrRoundTripAndSize() {
        val p = full()
        val qr = PresetShare.toQr(p)
        println("QR content of a full preset: ${qr.length} characters (alphanumeric, limit at error correction M: 3391)")
        assertTrue(qr.startsWith(PresetShare.QR_PREFIX))
        assertTrue(qr.all { it in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:" })
        assertTrue(qr.length < 3391)
        val back = PresetShare.fromQr(qr, catalog, id = "u-neu", order = 0)
        assertEquals(p.name, back.name)
        assertEquals(p.settings, back.settings)
        assertEquals(p.adjustments, back.adjustments)
    }

    /** Text inside a QR code as an app from before the small codes sees it: no defaults are filled in. */
    private fun textOf(qr: String): String {
        val inf = java.util.zip.Inflater(true)
        inf.setInput(Base45.decode(qr.removePrefix(PresetShare.QR_PREFIX)))
        val buf = ByteArray(PresetShare.MAX_TEXT)
        return String(buf, 0, inf.inflate(buf), Charsets.UTF_8).also { inf.end() }
    }

    /**
     * The small QR code of every film, without and with effects, gives the same preset as the full text, in this version and
     * in an older one; also for values at the general default where the film has another start value.
     */
    @Test
    fun smallQrGivesTheSamePresetForEveryFilm() {
        val all = object : PresetShare.Catalog by catalog {
            override fun hasFilm(id: String) = true
            override fun outputsOf(film: String) = listOf("neutral")
        }
        val recipes = listOf(null, "newsprint", "rainy_slides", "day_for_night").map { id ->
            id?.let { EffectStack.fromJson(JSONObject(java.io.File("src/main/assets/effects/$it.json").readText())) }
        }
        val before = ArrayList<Int>()
        val after = ArrayList<Int>()
        var atDefault = 0
        val films = java.io.File("src/main/assets/packs/films").listFiles()!!.filter { java.io.File(it, "film.json").exists() }
        assertTrue(films.size > 40)
        for (dir in films) {
            val start = JSONObject(java.io.File(dir, "film.json").readText()).optJSONObject("defaults") ?: JSONObject()
            val film = start.keys().asSequence().associateWith { start.getDouble(it).toFloat() }
            for (e in recipes) for (reset in listOf(false, true)) {
                var values = film + e?.values?.live.orEmpty()
                if (reset) {  // the user set everything that the film changes back to the general default
                    values = values - film.keys
                    atDefault += film.size
                }
                val p = full().copy(look = full().look.copy(film = dir.name, output = "neutral", adjustments = Adjustments()), id = "u-x", order = 0,
                    basedOn = dir.name, createdAt = 1L, settings = RecipeSettings.toNamed(RecipeSettings.fromNamed(values)), effects = e?.label())
                val text = PresetShare.toJson(p).toString()
                val small = PresetShare.toQr(p)
                val where = "${dir.name} ${e?.id} $reset"
                assertEquals(where, p, PresetShare.fromQr(small, all, "u-x").copy(createdAt = 1L))
                assertEquals("full code of an older app, $where", p, PresetShare.fromQr(qrOf(text), all, "u-x").copy(createdAt = 1L))
                val older = PresetShare.fromJson(JSONObject(textOf(small)), all, "u-x", createdAt = 1L)
                assertTrue(where, "core.strength" in older.settings)
                assertEquals("read by an older app, $where", RecipeSettings.fromNamed(p.settings), RecipeSettings.fromNamed(older.settings))
                assertEquals(where, p, older.copy(settings = p.settings))
                before += qrOf(text).length
                after += small.length
            }
        }
        assertTrue(atDefault > 0)
        println("QR characters over ${before.size} looks: full ${before.min()} to ${before.max()}, small ${after.min()} to ${after.max()}")
        assertTrue(after.max() < before.min() / 2)
    }

    /** The defaults that the QR code leaves out are those that the app fills in; the shared file keeps the full list. */
    @Test
    fun onlyTheQrLeavesOutDefaults() {
        val defaults = RecipeSettings.toNamed(FilmSettings())
        val p = full().copy(settings = defaults)
        assertEquals(setOf("core.strength"), PresetShare.fromJson(JSONObject(textOf(PresetShare.toQr(p))), catalog).settings.keys)
        assertEquals(defaults, PresetShare.fromQr(PresetShare.toQr(p), catalog).settings)
        assertEquals(defaults, PresetShare.fromJson(PresetShare.toJson(p), catalog).settings)
        // Without any control the look has the start values of its film; that must not become a list of defaults
        val plain = full().copy(settings = emptyMap())
        assertEquals(emptyMap<String, Float>(), PresetShare.fromQr(PresetShare.toQr(plain), catalog).settings)
        for (v in listOf(0f, 0.5f, 1f)) {
            val q = full().copy(settings = defaults + ("core.strength" to v))
            assertEquals(q.settings, PresetShare.fromQr(PresetShare.toQr(q), catalog).settings)
        }
    }

    @Test
    fun importAcceptsCrossOutput() {
        val p = full().copy(look = full().look.copy(film = "warm400", output = "lighttable", cross = true))
        val back = PresetShare.fromJson(JSONObject(PresetShare.toJson(p).toString()), catalog, id = p.id, order = p.order,
            createdAt = p.createdAt)
        assertEquals(p.copy(basedOn = "warm400"), back)
        // Without cross the cross output is not allowed
        rejects(PresetShare.toJson(p).apply { getJSONObject("settings").remove(LookFile.CROSS_PROCESS) })
    }

    @Test
    fun importRejectsUnknownOrBrokenContent() {
        fun rejects(change: (JSONObject) -> Unit) = rejects(share().also(change))
        rejects { it.put("format", "nlg.userpreset/3") }
        rejects { it.put("format", 3) }
        rejects { it.put("film", "fremd400") }
        rejects { it.put("output", "neutral") }  // exists only for warm400
        rejects { it.getJSONObject("settings").put(LookFile.FILTERS, JSONArray(listOf("unbekannt"))) }
        rejects { it.getJSONObject("settings").put(LookFile.FILM_AGING, "fremd") }
        rejects { it.put("name", "   ") }
        rejects { it.getJSONObject("groups").put("halation", "fremd400") }
        rejects { it.getJSONObject("groups").put("color", "warm400") }  // cannot be adopted
        // The UI knows one filter and the light only as a step
        rejects { it.getJSONObject("settings").put(LookFile.FILTERS, JSONArray(listOf("warm112", "warm112"))) }
        rejects { it.put("cctK", 4000.0) }
        // A known block that the pack does not have
        rejects {
            it.put("modules", JSONArray(listOf("graduated"))).put("variants", JSONObject().put("graduated", "verlauf3-hart"))
        }
        try {
            PresetShare.fromQr("NLGP1:ZZZZ", catalog)
            fail("broken QR content accepted")
        } catch (_: PresetShare.InvalidPreset) {
        }
        try {
            PresetShare.fromQr("https://example.com", catalog)
            fail("foreign QR content accepted")
        } catch (_: PresetShare.InvalidPreset) {
        }
    }

    /** Selectable module without a variant (Plan 4b): the module ID goes to the engine, which fills in its default values. */
    @Test
    fun importAcceptsModuleWithoutVariant() {
        val o = share()
        o.put("modules", JSONArray(listOf("graduated", "toning"))).put("variants", JSONObject())
        val p = PresetShare.fromJson(o, catalog)
        assertEquals(listOf("graduated", "toning"), p.adjustments.modules)
        assertEquals(mapOf("graduated.angleDeg" to 12.5), p.adjustments.moduleValues)
        assertTrue(p.unknown.modules.isEmpty())
        val again = PresetShare.toJson(p)
        assertEquals(0, again.getJSONObject("variants").length())
        assertEquals(p.copy(id = "x"), PresetShare.fromJson(again, catalog, id = "x", order = p.order, createdAt = p.createdAt))
    }

    /**
     * Non-selectable module: [LookFile.read] files it under unknown (preserved, no effect); if it still reaches the
     * check, checkAdjust rejects it with a message of its own, unknown IDs as before.
     */
    @Test
    fun importRejectsNonSelectableModule() {
        val o = share()
        o.put("modules", JSONArray(listOf("halation"))).put("variants", JSONObject())
        val p = PresetShare.fromJson(o, catalog)
        assertTrue(p.adjustments.modules.isEmpty())
        assertEquals(listOf("halation"), p.unknown.modules)
        fun message(modules: List<String>) = try {
            PresetShare.checkAdjust(Adjustments(modules = modules), catalog)
            null
        } catch (e: PresetShare.InvalidPreset) {
            e.message
        }
        assertEquals("Module halation is not selectable", message(listOf("halation")))
        assertEquals("Block gibtsnicht unknown", message(listOf("gibtsnicht")))
        assertEquals(null, message(listOf("verlauf2-weich", "graduated")))
    }

    /** Known name with a wrong kind: text for a number parameter, unknown choice for enum, list instead of text. */
    @Test
    fun importRejectsWrongKind() {
        fun rejects(name: String, value: Any) = rejects(share().also { it.getJSONObject("settings").put(name, value) })
        rejects("core.ev", "x")  // live control
        rejects("core.ev", JSONArray(listOf(0.5)))
        rejects("graduated.angle_deg", "30")  // block value
        rejects("toning.toner", "gold")  // unknown choice
        rejects("toning.toner", JSONArray(listOf("sepia")))
        rejects("graduated.reverse", "ja")
        rejects("dodge.strokes", JSONArray(List(17) { JSONObject().put("points", JSONArray().put(JSONArray(listOf(0, 0)))) }))
        rejects("grain.size_factor", "groß")  // baked value
        rejects("grain.size_factor", true)
        rejects("grain.animate_preview", 1.0)
        rejects(LookFile.CROSS_PROCESS, "ja")
    }

    /** Foreign preset with a wrong value type: InvalidPreset instead of JSONException, as a file and as a QR code. */
    @Test
    fun importRejectsWrongValueTypes() {
        val broken = listOf<(JSONObject) -> Unit>(
            { it.put("cctK", "warm") },
            { it.put("settings", JSONObject().put("core.ev", "x")) },
            { it.getJSONObject("settings").put(LookFile.FILTERS, JSONArray().put(JSONObject.NULL)) },
        )
        for (change in broken) {
            val o = share().also(change)
            rejects(o)
            try {
                PresetShare.fromQr(qrOf(o.toString()), catalog)
                fail("accepted as QR: $o")
            } catch (_: PresetShare.InvalidPreset) {
            }
        }
    }

    /** Values within the limits stay unchanged, also the values of the bundled blocks. */
    @Test
    fun importAcceptsValuesInRange() {
        val o = share()
        o.getJSONObject("settings").put("halation.radius_um", 1000.0).put("diffusion.levels", 5.0)
            .put("veil.radius_um", 6000.0).put("light_leak.light_cct_k", 5500.0).put("multi_exposure.ev_each", -1.585)
        val p = PresetShare.fromJson(o, catalog)
        assertEquals(1000.0, p.adjustments.values["halation.radiusUm"])
        assertEquals(5.0, p.adjustments.moduleValues["diffusion.levels"])
        assertEquals(6000.0, p.adjustments.moduleValues["veil.radiusUm"])
        assertEquals(5500.0, p.adjustments.moduleValues["light-leak.lightCctK"])
        assertEquals(-1.585, p.adjustments.moduleValues["multi-exposure.evEach"])
        assertEquals(0.33f, p.settings["core.ev"])
    }

    /** Known numbers outside their range are clamped to the range (R48), not rejected. */
    @Test
    fun importClampsOutOfRangeKnownValue() {
        val o = share()
        o.getJSONObject("settings").put("core.ev", 3.5).put("core.brightness_ev", -1e5)
            .put("core.filtration_cc_2", 1000.0).put("core.printer_points_0", -60.0)
            .put("halation.radius_um", 1e6).put("grain.size_factor", 0.01)
            .put("multi_exposure.ev_each", 200.0).put("light_leak.strength_ev", 1e300)
        val p = PresetShare.fromJson(o, catalog)
        fun range(name: String) = ModuleCatalog.param(name)!!.range!!
        assertEquals(3f, p.settings["core.ev"])
        assertEquals(-6f, p.settings["core.brightness_ev"])
        assertEquals(100f, p.settings["core.filtration_cc_2"])
        assertEquals(-50f, p.settings["core.printer_points_0"])
        assertEquals(1000.0, p.adjustments.values["halation.radiusUm"])  // range of the schema
        assertEquals(0.25, p.adjustments.values["grain.sizeFactor"])
        assertEquals(range("multi_exposure.ev_each").endInclusive, p.adjustments.moduleValues["multi-exposure.evEach"])
        // Number at the top level of a block (previously unchecked)
        assertEquals(range("light_leak.strength_ev").endInclusive, p.adjustments.moduleValues["light-leak.strengthEv"])
        // Switch from number like engine and lab (≠ 0 = on)
        val q = PresetShare.fromJson(share().apply { getJSONObject("settings").put("graduated.reverse", 1.0) }, catalog)
        assertEquals(true, q.adjustments.moduleValues["graduated.reverse"])
    }

    /** Unknown names and modules are preserved and go along again when sharing (Spec §5.4, scope cut 11). */
    @Test
    fun importKeepsUnknownNames() {
        val o = share()
        o.getJSONObject("settings").put("foo.bar", 1.0).put("film_exposure.gamma", 0.75).put("graduated.unbekannt", 2.0)
            .put("zukunft.regler", JSONArray(listOf(1, 2)))
        o.getJSONArray("modules").put("zukunft_modul")
        o.getJSONObject("variants").put("zukunft_modul", "neu")
        val p = PresetShare.fromJson(o, catalog)
        assertEquals(setOf("foo.bar", "film_exposure.gamma", "graduated.unbekannt", "zukunft.regler"), p.unknown.settings.keys)
        assertEquals(listOf("zukunft_modul"), p.unknown.modules)
        assertEquals(full().settings, p.settings)
        assertEquals(full().adjustments, p.adjustments)
        val again = PresetShare.toJson(p)
        assertEquals(1.0, again.getJSONObject("settings").getDouble("foo.bar"), 0.0)
        assertEquals("neu", again.getJSONObject("variants").getString("zukunft_modul"))
        assertEquals(listOf("graduated", "zukunft_modul"),
            again.getJSONArray("modules").let { a -> List(a.length()) { a.getString(it) } })
    }

    /** Newer major version (docs/09 §2): read with the known values. */
    @Test
    fun importAcceptsNewerFormat() {
        val o = share().put("format", "nlg.preset-share/4.1").put("zukunftFeld", true)
        o.getJSONObject("settings").put("neu.regler", 0.5)
        val p = PresetShare.fromJson(o, catalog)
        assertEquals(full().settings, p.settings)
        assertEquals(0.5, p.unknown.settings["neu.regler"])
    }

    /** Format 1 (before Plan 4a) migrates via RecipeV1: controls under the new names, adjustments as before. */
    @Test
    fun importsVersionOne() {
        val p = PresetShare.fromJson(JSONObject(V1), catalog, id = "u-v1", createdAt = 0L)
        assertEquals(0.33f, p.settings["core.ev"])
        assertEquals(1f, p.settings["core.push"])
        assertEquals(10.5f, p.settings["core.filtration_cc_2"])
        assertEquals(-2f, p.settings["core.printer_points_2"])
        assertEquals(1.25f, p.settings["vignette.ev"])  // lens[1]
        assertEquals(12, p.settings.keys.count { it in RecipeSettings.MODULE_NAMES })  // one group (12 values)
        assertEquals(listOf("warm112"), p.filters)
        assertEquals("dachboden20", p.aging)
        assertEquals(Adjustments(groups = mapOf("halation" to "warm400"),
            values = mapOf("grain.sizeFactor" to 0.8, "grain.animatePreview" to true),
            modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5)), p.adjustments)
        // an unknown control of that time stays as an unknown name
        assertEquals(listOf(0.5), p.unknown.settings["neuerRegler"])
        // Format 1 had no check by kind: a foreign text as a block value is now rejected
        rejects(JSONObject(V1).apply { getJSONObject("adjust").getJSONObject("moduleValues").put("toning.toner", "gold") })
    }

    /** A QR code from format 1 reads like its file. */
    @Test
    fun qrVersionOneStillImports() {
        val file = PresetShare.fromJson(JSONObject(V1), catalog, id = "u-q", order = 0, createdAt = 5L)
        assertEquals(file, PresetShare.fromQr(qrOf(V1), catalog, id = "u-q", order = 0).copy(createdAt = 5L))
    }

    /** Deeply nested or too large JSON (tiny in the QR code via Deflate) is rejected by the import, without a crash. */
    @Test
    fun importRejectsDeepOrHugeJson() {
        val deep = "{\"a\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}"
        val huge = "{\"a\":\"" + "x".repeat(PresetShare.MAX_TEXT) + "\"}"
        for (text in listOf(deep, huge)) {
            try {
                PresetShare.parseJson(text)
                fail("accepted")
            } catch (_: PresetShare.InvalidPreset) {
            }
            try {
                PresetShare.fromQr(qrOf(text), catalog)
                fail("accepted as QR")
            } catch (_: PresetShare.InvalidPreset) {
            }
        }
        // Text in single quotes (accepted by org.json) hides no brackets: deep stays deep
        val single = "{\"a\":'\"',\"b\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}"
        try {
            PresetShare.parseJson(single)
            fail("accepted")
        } catch (_: PresetShare.InvalidPreset) {
        }
        val singleOk = "{\"a\":'[[[\"',\"b\":" + "[".repeat(63) + "]".repeat(63) + "}"
        assertEquals(setOf("a", "b"), PresetShare.parseJson(singleOk).keys().asSequence().toSet())
        // Brackets in texts do not count; 64 levels are allowed
        val ok = "{\"a\":\"" + "[".repeat(1000) + "\\\"\",\"b\":" + "[".repeat(63) + "]".repeat(63) + "}"
        assertEquals(setOf("a", "b"), PresetShare.parseJson(ok).keys().asSequence().toSet())
    }

    /**
     * org.json reads generously: literals without quotes (also with " in them), comments and "=>". None of these
     * forms hides brackets from the depth check; brackets in real texts and comments do not count.
     */
    @Test
    fun depthCheckFollowsLenientJson() {
        val nest = "[".repeat(100) + "]".repeat(100)
        val tricks = listOf(
            "{\"a\":x\",b:$nest}",  // literal x" (no string start)
            "{\"a\":x\",\"s\":\"" + "]".repeat(100) + "\",b:$nest}",  // plus closing brackets in a text
            "{/* \" */\"a\":$nest}",  // quote in the comment
            "{# \"\n\"a\":$nest}",
            "{// '\n\"a\":$nest}",
            "{\"a\"=>\"" + "]".repeat(100) + "\",\"b\":$nest}",  // Trenner =>
            "{\"a\":x\n\"" + "]".repeat(100) + "\",\"b\":$nest}",  // line end ends the literal
        )
        for (text in tricks) {
            try {
                PresetShare.parseJson(text)
                fail("accepted: ${text.take(40)}")
            } catch (e: PresetShare.InvalidPreset) {
                assertTrue(e.message, e.message!!.contains("too deeply") || e.message!!.startsWith("JSON"))
            }
        }
        // valid generous forms with brackets in comments and texts and 64 levels pass
        val deep63 = "[".repeat(63) + "]".repeat(63)
        val ok = "{/* [[[[ \" */\"a\"=>'" + "[".repeat(100) + "',# [[[ '\n\"b\":x\", c:$deep63}"
        assertEquals(setOf("a", "b", "c"), PresetShare.parseJson(ok).keys().asSequence().toSet())
        try {
            PresetShare.parseJson("{\"a\":x\", c:[$deep63]}")
            fail("65 levels accepted")
        } catch (e: PresetShare.InvalidPreset) {
            assertTrue(e.message, e.message!!.contains("too deeply"))
        }
    }

    /**
     * The text check alone (without the reader, which would also catch an overly deep recursion): 200000 levels
     * behind every generous form are already detected on the text; valid forms with 64 levels pass.
     */
    @Test
    fun scanDepthCatchesVeryDeepNestingBehindLiterals() {
        val nest = "[".repeat(200_000) + "]".repeat(200_000)
        val closers = "]".repeat(200_000)
        val tricks = listOf(
            "{\"a\":x\",b:$nest}",  // literal x" (no string start)
            "{\"a\":x\",\"s\":\"$closers\",b:$nest}",  // plus closing brackets in a text
            "{/* \" */\"a\":$nest}",  // quote in the comment
            "{# \"\n\"a\":$nest}",
            "{// '\n\"a\":$nest}",
            "{\"a\"=>\"$closers\",\"b\":$nest}",  // Trenner =>
            "{\"a\":x\n\"$closers\",\"b\":$nest}",  // line end ends the literal
            "{\"a\":'\"',\"b\":$nest}",  // text in single quotes
        )
        for (text in tricks) {
            try {
                PresetShare.scanDepth(text)
                fail("text accepted: ${text.take(40)}")
            } catch (e: PresetShare.InvalidPreset) {
                assertTrue(e.message, e.message!!.contains("too deeply"))
            }
        }
        val deep63 = "[".repeat(63) + "]".repeat(63)
        PresetShare.scanDepth("{/* [[[[ \" */\"a\"=>'" + "[".repeat(100) + "',# [[[ '\n\"b\":x\", c:$deep63}")
        try {
            PresetShare.scanDepth("{\"a\":x\", c:[$deep63]}")
            fail("65 levels accepted")
        } catch (e: PresetShare.InvalidPreset) {
            assertTrue(e.message, e.message!!.contains("too deeply"))
        }
    }

    @Test
    fun nameIsTrimmedAndShortened() {
        val o = PresetShare.toJson(full()).put("name", "  Sehr   langer Name ".repeat(10))
        val p = PresetShare.fromJson(o, catalog)
        assertEquals(PresetShare.MAX_NAME, p.name.length)
        assertNotEquals(' ', p.name.first())
    }

    /** Control characters and unpaired surrogates go, the cut never splits a surrogate pair. */
    @Test
    fun nameDropsControlCharactersAndKeepsSurrogatePairs() {
        assertEquals("AB", PresetShare.cleanName("\u0001A\u007FB\uFFFF\uFFFE\u0000"))
        assertEquals("a b c", PresetShare.cleanName("a\tb\r\n c"))
        assertEquals("x", PresetShare.cleanName("\uD83D x \uDE00"))
        val emoji = "😀"
        val cut = PresetShare.cleanName("a" + emoji.repeat(100))
        assertEquals(PresetShare.MAX_NAME, cut.codePointCount(0, cut.length))
        assertEquals("a" + emoji.repeat(PresetShare.MAX_NAME - 1), cut)
        val p = PresetShare.fromJson(share().put("name", "Nacht\u0007\nblau"), catalog)
        assertEquals("Nacht blau", p.name)
    }

    /**
     * Android's org.json reads NaN, Infinity and 1e999 as non-finite numbers and keeps them in lists unchecked; the
     * check after reading rejects them (built here directly, independent of the JSON reader of the tests).
     */
    @Test
    fun treeCheckRejectsNonFiniteNumbers() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val flat = share().put("modules", JSONArray().put(bad as Any))
            val nested = share().put("x", JSONArray().put(JSONObject().put("y", JSONArray().put(bad as Any))))
            for (o in listOf(flat, nested)) {
                try {
                    PresetShare.checkTree(o)
                    fail("accepted $bad")
                } catch (_: PresetShare.InvalidPreset) {
                }
            }
        }
        PresetShare.checkTree(share())  // finite numbers pass
    }

    /** A very large value for a control with a range in the catalog is clamped to the range, not rejected. */
    @Test
    fun importClampsVeryLargeValueOfControlWithRange() {
        val o = share()
        o.getJSONObject("settings").put("core.ev", 1e300)
        assertEquals(ModuleCatalog.param("core.ev")!!.range!!.endInclusive.toFloat(), PresetShare.fromJson(o, catalog).settings["core.ev"])
    }

    @Test
    fun base45MatchesRfc9285() {
        assertEquals("BB8", Base45.encode("AB".toByteArray()))
        assertEquals("%69 VD92EX0", Base45.encode("Hello!!".toByteArray()))
        assertEquals("UJCLQE7W581", Base45.encode("base-45".toByteArray()))
        assertArrayEquals("ietf!".toByteArray(), Base45.decode("QED8WEX0"))
        val all = ByteArray(256) { it.toByte() }
        assertArrayEquals(all, Base45.decode(Base45.encode(all)))
    }

    private companion object {
        /** Shared preset in format 1 (before Plan 4a). */
        const val V1 = """{"format":"nlg.preset-share/1","name":"Kino Abend","film":"cinemaday200","output":"cinema",
            "filters":["warm112"],"aging":"dachboden20","cctK":3200,
            "settings":{"ev":[0.33],"push":[1],"filtrationCc":[2,-1,10.5],"printerPoints":[0,1,-2],"neuerRegler":[0.5],
            "lens":[0,1.25,0.5,0,20,2.5,0,285,120,0,300,0,7]},
            "adjust":{"groups":{"halation":"warm400"},"values":{"grain.sizeFactor":0.8,"grain.animatePreview":true},
            "modules":["verlauf2-weich"],"moduleValues":{"graduated.angleDeg":12.5}}}"""
    }
}
