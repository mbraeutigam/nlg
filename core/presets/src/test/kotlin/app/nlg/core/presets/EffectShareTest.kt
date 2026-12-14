package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Shared effect recipes (docs/51 §6): file and QR code, checks on import, kind of a shared content. */
class EffectShareTest {
    private val catalog = object : PresetShare.Catalog {
        override fun hasFilm(id: String) = id == "warm400"
        override fun outputsOf(film: String) = listOf("neutral")
        override fun hasFilter(id: String) = id == "warm112"
        override fun hasAging(id: String) = id == "zimmer10"
        override fun hasModule(id: String) = id == "rueckwand"
        override fun bakeParam(key: String): PluginSchema.Param? = null
        override fun isMixable(group: String) = true
    }

    private fun qrOf(text: String): String {
        val d = java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION, true)
        d.setInput(text.toByteArray())
        d.finish()
        val buf = ByteArray(1024 * 1024)
        val packed = buf.copyOf(d.deflate(buf)).also { d.end() }
        return PresetShare.QR_PREFIX + Base45.encode(packed)
    }

    /**
     * The look reader refuses a recipe with its normal error, as a file and as a QR code. Apps from before the shared recipes
     * have only this reader (unchanged since 8ad93fc, where this test also passed), so they show "import failed".
     */
    @Test
    fun theLookReaderRejectsARecipe() {
        assertThrows(PresetShare.InvalidPreset::class.java) { PresetShare.fromJson(PresetShare.parseJson(RECIPE), catalog) }
        assertThrows(PresetShare.InvalidPreset::class.java) { PresetShare.fromQr(qrOf(RECIPE), catalog) }
        // Also if it claims to have everything that a look needs
        val o = JSONObject(RECIPE).put("film", "warm400").put("output", "neutral")
        assertThrows(PresetShare.InvalidPreset::class.java) { PresetShare.fromJson(o, catalog) }
    }

    private fun import(o: JSONObject) = EffectShare.fromJson(PresetShare.parseJson(o.toString()), catalog, "e-new", 9L)

    /** Own recipe with a filter, ageing, a block with a value, a borrowed control and things from a newer version. */
    private fun recipe() = EffectStack.fromJson(JSONObject("""{"format":"nlg.effects/1","id":"e-old","name":"Opas Dias","createdAt":5,
        "settings":{"dust.amount":0.35,"projector.amount":1,"core.contrast":1.2,"light_leak.size_mm":3,"core.filters":["warm112"],
        "core.film_aging":"zimmer10","future.amount":0.5},"modules":["light_leak","future_block"],
        "variants":{"light_leak":"rueckwand","future_block":"x"}}"""))

    @Test
    fun fileAndQrRoundTrip() {
        val e = recipe()
        val o = EffectShare.toJson(e)
        assertEquals("nlg.effects-share/1", o.getString("format"))
        assertTrue(!o.has("id") && !o.has("createdAt") && !o.has("groups"))
        assertEquals(e.copy(id = "e-new", createdAt = 9L), import(o))
        val qr = EffectShare.toQr(e)
        assertTrue(qr.startsWith("NLGP1:"))
        val back = Shared.read(PresetShare.unpackQr(qr), catalog) as Shared.Effects
        assertEquals(e.copy(id = back.stack.id, createdAt = back.stack.createdAt), back.stack)
        assertTrue(EffectStacks.isOwn(back.stack.id))
        assertEquals("the stored file reads the same", back.stack, EffectStack.fromJson(JSONObject(back.stack.toJson().toString())))
    }

    /** Every starter can be read back from its QR code; the codes are short. */
    @Test
    fun startersFitIntoSmallCodes() {
        val sizes = EffectStack.STARTERS.map { id ->
            val e = EffectStack.fromJson(JSONObject(File("src/main/assets/effects/$id.json").readText()))
            val qr = EffectShare.toQr(e)
            val all = object : PresetShare.Catalog by catalog {
                override fun hasFilter(id: String) = true
                override fun hasAging(id: String) = true
                override fun hasModule(id: String) = true
            }
            assertEquals(e, EffectShare.fromJson(PresetShare.unpackQr(qr), all, e.id, e.createdAt))
            qr.length
        }
        println("QR content of the starter recipes: ${sizes.min()} to ${sizes.max()} characters")
        assertTrue("$sizes", sizes.max() < 700)
    }

    @Test
    fun theFormatDecidesTheKind() {
        assertTrue(Shared.read(JSONObject(RECIPE), catalog) is Shared.Effects)
        val look = UserPreset(id = "u-x", name = "Look", film = "warm400", output = "neutral", settings = mapOf("core.strength" to 1f))
        assertTrue(Shared.read(PresetShare.toJson(look), catalog) is Shared.Look)
        assertTrue(Shared.read(PresetShare.unpackQr(PresetShare.toQr(look)), catalog) is Shared.Look)
        for (format in listOf("nlg.effects/1", "nlg.userpreset/3", "", "x"))
            assertThrows(format, PresetShare.InvalidPreset::class.java) { Shared.read(JSONObject(RECIPE).put("format", format), catalog) }
    }

    private fun settings(o: JSONObject) = o.getJSONObject("settings")

    private fun rejects(why: String, change: (JSONObject) -> Unit) {
        val o = JSONObject(RECIPE).also(change)
        assertThrows(why, PresetShare.InvalidPreset::class.java) { Shared.read(PresetShare.parseJson(o.toString()), catalog) }
        assertThrows("$why as QR", PresetShare.InvalidPreset::class.java) { Shared.read(PresetShare.unpackQr(qrOf(o.toString())), catalog) }
    }

    @Test
    fun onlyEffectsAreAccepted() {
        for (n in listOf("core.ev", "core.shadows", "core.strength", "core.filtration_cc_0", "preflash.amount", "halation.radius_um",
            "grain.size_factor", "multi_exposure.ev_each")) rejects(n) { settings(it).put(n, 0.5) }
        // Known names that the engine does not accept are set aside by LookFile, but they still count as known names
        ModuleCatalog.PARAMS.filter { !EffectLayer.isEffect(it.name) && !EffectLayer.mayBorrow(it.name) && it.art == ParamArt.LAB }
            .forEach { p -> rejects(p.name) { settings(it).put(p.name, 0.5) } }
        rejects("cross") { settings(it).put(LookFile.CROSS_PROCESS, true) }
        rejects("group") { it.put("groups", JSONObject().put("grain", "warm400")) }
        for (m in listOf("dodge", "multi_exposure", "halation", "core")) {
            rejects(m) { it.put("modules", JSONArray(listOf(m))) }
            rejects("variant of $m") { it.put("variants", JSONObject().put(m, "x")) }
        }
        rejects("film") { it.put("film", "warm400") }
        rejects("output") { it.put("output", "neutral") }
        rejects("light") { it.put("cctK", 3200) }
        // Borrowed names are fine
        val borrowed = listOf("core.push", "core.contrast", "core.brightness_ev", "split_tone.shadow", "lateral_ca.strength")
            .filter { ModuleCatalog.param(it) != null }
        val e = import(JSONObject(RECIPE).also { o -> borrowed.forEach { settings(o).put(it, 0.5) } })
        assertEquals(borrowed.toSet(), e.borrowed.toSet())
    }

    @Test
    fun brokenContentIsRejected() {
        rejects("no name") { it.remove("name") }
        rejects("blank name") { it.put("name", " \n ") }
        rejects("filter") { settings(it).put(LookFile.FILTERS, JSONArray(listOf("gibtsnicht"))) }
        rejects("two filters") { settings(it).put(LookFile.FILTERS, JSONArray(listOf("warm112", "warm112"))) }
        rejects("ageing") { settings(it).put(LookFile.FILM_AGING, "gibtsnicht") }
        rejects("variant missing in the pack") { it.put("modules", JSONArray(listOf("toning"))).put("variants",
            JSONObject().put("toning", ModuleCatalog.MODULES.first { m -> m.id == "toning" }.variants.first())) }
        rejects("text as a number") { settings(it).put("dust.amount", "viel") }
        rejects("block value") { settings(it).put("toning.toner", "gold") }
        rejects("empty") { it.put("settings", JSONObject()) }
        for (text in listOf("", "[]", "{", "null", "{\"format\":\"nlg.effects-share/1\",\"a\":" + "[".repeat(100_000),
            RECIPE.replace("0.35", "1e999"), "{\"a\":\"" + "x".repeat(PresetShare.MAX_TEXT) + "\"}"))
            assertThrows(text.take(40), PresetShare.InvalidPreset::class.java) { Shared.read(PresetShare.parseJson(text), catalog) }
        for (qr in listOf("", "https://example.com", "NLGP1:", "NLGP1:ZZZZ", "NLGP1:äöü", PresetShare.QR_PREFIX + Base45.encode(ByteArray(50) { it.toByte() })))
            assertThrows(qr, PresetShare.InvalidPreset::class.java) { Shared.read(PresetShare.unpackQr(qr), catalog) }
    }

    /** Any value type at any place gives a recipe or the normal error, never another exception. */
    @Test
    fun noValueTypeCrashesTheImport() {
        val values = listOf(JSONObject.NULL, true, -1, 1e300, "x", "", JSONArray(), JSONArray(listOf(1, "a", JSONObject.NULL)), JSONObject(),
            JSONObject().put("a", JSONArray().put(JSONObject())))
        val names = ModuleCatalog.PARAMS.map { it.name }.filter { EffectLayer.isEffect(it) || EffectLayer.mayBorrow(it) } +
            LookFile.CORE_NAMES + "future.x"
        var ok = 0
        fun attempt(o: JSONObject) = try {
            val e = (Shared.read(PresetShare.parseJson(o.toString()), catalog) as Shared.Effects).stack
            assertEquals("can be stored", e, EffectStack.fromJson(JSONObject(e.toJson().toString())))
            ok++
        } catch (_: PresetShare.InvalidPreset) {
        }
        for (v in values) {
            for (k in listOf("format", "name", "settings", "modules", "variants", "groups", "createdAt", "id")) attempt(JSONObject(RECIPE).put(k, v))
            for (n in names) attempt(JSONObject(RECIPE).also { settings(it).put(n, v) })
            for (m in ModuleCatalog.MODULES) attempt(JSONObject(RECIPE).put("modules", JSONArray().put(m.id)).put("variants", JSONObject().put(m.id, v)))
        }
        assertTrue("$ok", ok > 100)
    }

    /** Out of range → limit of the range; the name is cleaned and shortened. */
    @Test
    fun valuesAreLimited() {
        val e = import(JSONObject(RECIPE).put("name", "  A\nB" + "x".repeat(100)).also { settings(it).put("dust.amount", 1e9) })
        assertEquals(ModuleCatalog.param("dust.amount")!!.range!!.endInclusive.toFloat(), e.values.live["dust.amount"])
        assertEquals(PresetShare.MAX_NAME, e.name.length)
        assertTrue(e.name.startsWith("A Bx"))
    }

    private companion object {
        const val RECIPE = """{"format":"nlg.effects-share/1","name":"Verregnete Diaschau","settings":{"projector.amount":1,
            "projector.hotspot":0.5,"dust.amount":0.35,"dust.scratches":0.3,"aging.fade":0.35},"modules":[],"variants":{}}"""
    }
}
