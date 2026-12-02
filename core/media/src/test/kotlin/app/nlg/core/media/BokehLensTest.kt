package app.nlg.core.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bokeh lenses (docs/42, docs/43): list, groups, values for engine and viewfinder, recipe fields of the half lens. */
class BokehLensTest {
    private val release = BokehLens.entries

    /** The ten fantasy bokehs from docs/43 §4 (group Kreativ, i.e. creative). */
    private val FANTASY = listOf("trichroma", "iris", "helix", "turbina", "tessella", "cyclos", "crux", "flora", "tigris", "fractus")

    @Test
    fun fortyNineLensesInFiveGroups() {
        assertEquals(49, release.size)  // 18 older (without Centra), 21 lenses and 10 fantasy bokehs from docs/43
        assertEquals(release.size, release.map { it.id }.toSet().size)
        val groups = BokehLens.groups
        assertEquals(listOf(BokehGroup.CLASSIC, BokehGroup.SOFT, BokehGroup.SHAPE, BokehGroup.FOCUS, BokehGroup.CREATIVE),
            groups.map { it.first })
        assertEquals(listOf(12, 10, 10, 2, 15), groups.map { it.second.size })
        assertEquals(listOf("bifo", "fascia"), groups[3].second.map { it.id })
        // Kreativ (creative): the five older ones, then the ten fantasy bokehs
        assertEquals(listOf("gemini", "rima", "luna", "chroma", "reticula") + FANTASY, groups.last().second.map { it.id })
        // The order of the list is that of the groups: each group stands in one block
        assertEquals(release.map { it.id }, groups.flatMap { g -> g.second.map { it.id } })
    }

    /**
     * One pupil for the whole image: cat's eye, swirl and field curvature were removed from the repository on 2026-11-29
     * (AGENTS.md). No lens passes such values to the engine.
     */
    @Test
    fun noLensHasAFieldDependentShape() {
        val gone = listOf("catEye", "swirl", "fieldCurvatureUm", "fieldCurvature4Um", "zones")
        for (l in release) {
            val v = l.engineValues(2.0)
            for (key in gone) assertFalse(l.id + " " + key, v.has(key))
            assertTrue(l.id, l.mask in BokehLens.MASKS)
            assertTrue(l.id, l.maxKernelPx == 8 || l.maxKernelPx == 16)
        }
    }

    @Test
    fun engineValuesCarryTheNewParameters() {
        val v = BokehLens.VELUM.engineValues(2.8)
        assertEquals("sieve", v.getString("mask"))
        assertEquals(16.0, v.getDouble("maskA"), 0.0)
        assertEquals(0.45, v.getDouble("maskB"), 0.0)
        assertEquals(16, v.getInt("maxKernelPx"))
        assertEquals(BokehLens.FOCAL_MM, v.getDouble("focalMm"), 0.0)  // focal length in the name is only a character label (docs/42 §6.6)
        assertFalse(v.has("depth"))
        assertEquals(1.5, BokehLens.OVALIS.engineValues(2.0).getDouble("squeeze"), 0.0)
        assertEquals(0.5, BokehLens.SATIN.engineValues(2.0).getDouble("apodization"), 0.0)
        val bifo = BokehLens.BIFO.engineValues(2.0, splitAngleDeg = 90.0, splitPos = -0.25)
        assertEquals(0.35, bifo.getDouble("splitDiopter"), 0.0)
        assertEquals(90.0, bifo.getDouble("splitAngleDeg"), 0.0)
        assertEquals(-0.25, bifo.getDouble("splitPos"), 0.0)
        assertEquals(0.0, BokehLens.CLEAR.engineValues(2.0).getDouble("splitDiopter"), 0.0)
    }

    /** Fully open (f/1.4) the aperture of Quinta (identifier penta) and Stella is round; stopped down the blade shape applies. */
    @Test
    fun wideOpenIsRound() {
        assertEquals(0, BokehLens.PENTA.engineValues(1.4).getInt("blades"))
        assertEquals(5, BokehLens.PENTA.engineValues(2.0).getInt("blades"))
        val open = BokehLens.STELLA.engineValues(1.4)
        assertEquals(0, open.getInt("blades"))
        assertEquals(0.0, open.getDouble("bladeCurvature"), 0.0)
        val stopped = BokehLens.STELLA.engineValues(2.0)
        assertEquals(6, stopped.getInt("blades"))
        assertEquals(-0.45, stopped.getDouble("bladeCurvature"), 0.0)
        assertEquals(9, BokehLens.CLEAR.engineValues(1.4).getInt("blades"))  // without openF the shape always applies
    }

    @Test
    fun viewfinderValuesMatchTheEngineOrder() {
        val v = BokehLens.RETICULA.viewfinderValues(2.0, screenOrientation = 6)
        assertEquals(32, v.size)  // Viewfinder.BOKEH_VALUES
        assertEquals(2.0f, v[0], 0f)
        assertEquals(BokehLens.FOCAL_MM.toFloat(), v[1], 0f)
        assertEquals(7f, v[14], 0f)  // mask "mesh"
        assertEquals(5f, v[15], 0f)
        assertEquals(0.28f, v[16], 0f)
        assertEquals(6f, v[22], 0f)
        val bifo = BokehLens.BIFO.viewfinderValues(2.0)
        assertEquals(40f, bifo[8], 0f)  // longitudinal chromatic aberration; the blade curvature follows right after
        assertEquals(0.35f, bifo[18], 0f)
        assertEquals(180f, bifo[19], 0f)
        assertEquals(1f, bifo[22], 0f)
        assertEquals(0f, BokehLens.STELLA.viewfinderValues(1.4)[3], 0f)  // open: round
        assertEquals(6f, BokehLens.STELLA.viewfinderValues(4.0)[3], 0f)
        assertEquals(-0.45f, BokehLens.STELLA.viewfinderValues(4.0)[9], 0f)
    }

    @Test
    fun simplifiedInViewfinderOnlyForFineMasks() {
        assertEquals(setOf("velum", "asphera", "reticula", "mobilis", "orbis", "aranea", "zonula", "helix", "turbina",
            "tessella", "cyclos", "flora", "tigris", "fractus"),
            release.filter { it.simplifiedInViewfinder }.map { it.id }.toSet())
        assertEquals(listOf("bifo", "fascia"), release.filter { it.hasSplit }.map { it.id })
    }

    @Test
    fun recipeRoundTripKeepsTheSplit() {
        val plain = RecipeBokeh("klar", 2.8, 0.4, 0.6)
        assertFalse(plain.toJson().has("splitAngleDeg"))  // older recipes stay unchanged
        assertEquals(plain, RecipeBokeh.fromJson(plain.toJson()))
        val split = RecipeBokeh("bifo", 2.0, 0.5, 0.5, splitAngleDeg = 45.0, splitPos = 0.3)
        assertEquals(split, RecipeBokeh.fromJson(JSONObject(split.toJson().toString())))
        assertNotNull(RecipeBokeh.fromJson(JSONObject().put("lens", "reticula")))
        assertNull(RecipeBokeh.fromJson(JSONObject().put("lens", "unbekannt")))
    }

    /** Wave 4 (docs/43): The new values arrive at engine and viewfinder; older lenses keep their defaults. */
    @Test
    fun wave4ValuesReachEngineAndViewfinder() {
        val serra = BokehLens.SERRA.engineValues(2.8)
        assertEquals(0.28, serra.getDouble("bladeSkew"), 0.0)
        assertEquals(0.0, BokehLens.SERRA.engineValues(1.4).getDouble("bladeSkew"), 0.0)  // fully open: round
        assertEquals(45.0, BokehLens.RHOMBUS.engineValues(1.4).getDouble("rotationDeg"), 0.0)
        assertEquals(4, BokehLens.RHOMBUS.engineValues(1.4).getInt("blades"))  // rhombus at every aperture
        assertEquals(14.0, BokehLens.BULLA.engineValues(2.0).getDouble("ringPower"), 0.0)
        assertEquals(3.0, BokehLens.NIMBUS.engineValues(2.0).getDouble("coreAmount"), 0.0)
        val devia = BokehLens.DEVIA.engineValues(2.0)
        assertEquals(0.85, devia.getDouble("skew"), 0.0)
        assertEquals(35.0, devia.getDouble("skewAngleDeg"), 0.0)
        assertEquals(0.4, BokehLens.TINCTURA.engineValues(2.0).getDouble("sphericalChroma"), 0.0)
        assertEquals(2.5, BokehLens.OCELLUS.engineValues(2.0).getDouble("coreAmount"), 0.0)
        val rotula = BokehLens.ROTULA.engineValues(2.8)
        assertEquals(-0.35, rotula.getDouble("bladeCurvature"), 0.0)
        assertEquals(0.3, rotula.getDouble("bladeSkew"), 0.0)
        val fascia = BokehLens.FASCIA.engineValues(2.0, splitAngleDeg = 90.0)
        assertEquals(0.3, fascia.getDouble("splitBand"), 0.0)
        assertEquals(90.0, fascia.getDouble("splitAngleDeg"), 0.0)
        val aranea = BokehLens.ARANEA.engineValues(2.0)
        assertEquals("spider", aranea.getString("mask"))
        assertEquals(0.1, aranea.getDouble("maskC"), 0.0)
        // older lenses: defaults with which the engine calculates as before wave 4
        val clear = BokehLens.CLEAR.engineValues(2.0)
        assertEquals(6.0, clear.getDouble("ringPower"), 0.0)
        assertEquals(0.0, clear.getDouble("splitBand"), 0.0)

        val v = BokehLens.ARANEA.viewfinderValues(2.0, screenOrientation = 8)
        assertEquals(8f, v[14], 0f)  // mask "spider"
        assertEquals(8f, v[22], 0f)  // orientation of the screen
        assertEquals(0.1f, v[31], 0f)  // maskC, last position
        assertEquals(17f, BokehLens.FRACTUS.viewfinderValues(2.0)[14], 0f)  // last mask "carpet"
        val t = BokehLens.TRICORN.viewfinderValues(4.0)
        assertEquals(-30f, t[23], 0f)
        assertEquals(6f, t[25], 0f)  // ringPower
        assertEquals(0.28f, BokehLens.SERRA.viewfinderValues(4.0)[24], 0f)
        assertEquals(3f, BokehLens.NIMBUS.viewfinderValues(2.0)[26], 0f)
        assertEquals(0.85f, BokehLens.DEVIA.viewfinderValues(2.0)[27], 0f)
        assertEquals(35f, BokehLens.DEVIA.viewfinderValues(2.0)[28], 0f)
        assertEquals(0.4f, BokehLens.TINCTURA.viewfinderValues(2.0)[29], 0f)
        assertEquals(0.3f, BokehLens.FASCIA.viewfinderValues(2.0)[30], 0f)
    }

    /** The fantasy bokehs are fixed masks without blades and lens aberrations; no subject templates. */
    @Test
    fun fantasyLensesAreFixedMasks() {
        val fantasy = release.filter { it.id in FANTASY }
        assertEquals(10, fantasy.size)
        assertTrue(fantasy.all { it.group == BokehGroup.CREATIVE })
        for (l in fantasy) {
            assertTrue(l.id, l.mask != "disc" && l.mask in BokehLens.MASKS)
            assertEquals(l.id, 0, l.blades)
            assertFalse(l.id, l.hasSplit)
        }
        assertEquals(18, BokehLens.MASKS.size)  // kBokehMaskCount of the engine
        assertFalse(BokehLens.MASKS.any { it in setOf("heart", "herz", "snowflake", "star") })
        for (l in release) assertNotNull(l.id, RecipeBokeh.fromJson(JSONObject().put("lens", l.id)))
    }

    /**
     * The earlier debug lenses (cat's eye, swirl, field curvature as the main feature) no longer exist (AGENTS.md);
     * a recipe with one of these identifiers loses its bokeh.
     */
    @Test
    fun formerDebugLensesAreGone() {
        for (id in listOf("norma", "spira", "centra", "concava", "unda")) {
            assertNull(id, BokehLens.of(id))
            assertNull(id, RecipeBokeh.fromJson(JSONObject().put("lens", id)))
        }
        val older = setOf("klar", "seifenblase", "weich", "penta", "sonor", "satin", "velum", "monokel", "anulus", "ovalis",
            "stella", "asphera", "bifo", "gemini", "rima", "luna", "chroma", "reticula")
        assertEquals(31, release.count { it.id !in older })
        assertTrue(BokehGroup.entries.none { it.name == "DEBUG" })
    }
}
