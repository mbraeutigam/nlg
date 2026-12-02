package app.nlg.core.media

import org.json.JSONObject
import java.io.File

/**
 * Bokeh from the depth map in the photo (docs/35 K6, docs/03 §4): lens character, aperture and focus point. The
 * focus point lies in fractions of the whole upright image, as in the darkroom preview.
 */
data class RecipeBokeh(val lens: String, val fNumber: Double, val focusX: Double, val focusY: Double,
                       /** Half lens (only lenses with [BokehLens.splitDiopter]): direction to the near half of the image in degrees (0 right, 90 down, 180 left). */
                       val splitAngleDeg: Double = SPLIT_ANGLE_DEG,
                       /** Half lens: position of the dividing line, 0 = image center, ±1 = image edge. */
                       val splitPos: Double = 0.0) {
    fun toJson(): JSONObject = JSONObject().put("lens", lens).put("fNumber", fNumber).put("focusX", focusX)
        .put("focusY", focusY).apply {
            if (splitAngleDeg != SPLIT_ANGLE_DEG || splitPos != 0.0) put("splitAngleDeg", splitAngleDeg).put("splitPos", splitPos)
        }

    companion object {
        /** Default of the half lens: the left half of the image is in focus nearer. */
        const val SPLIT_ANGLE_DEG = 180.0

        fun fromJson(o: JSONObject): RecipeBokeh? {
            val lens = o.optString("lens").takeIf { BokehLens.of(it) != null } ?: return null
            return RecipeBokeh(lens, o.optDouble("fNumber", 2.0), o.optDouble("focusX", 0.5), o.optDouble("focusY", 0.5),
                o.optDouble("splitAngleDeg", SPLIT_ANGLE_DEG), o.optDouble("splitPos", 0.0).coerceIn(-1.0, 1.0))
        }
    }
}

/** Groups of the lens selection (docs/42 §6.5, docs/43 §7), in display order. */
enum class BokehGroup { CLASSIC, SOFT, SHAPE, FOCUS, CREATIVE }

/**
 * Lens characters: The shape is the same everywhere in the image. Values estimated, not from the measurement of a specific lens (docs/39 §14).
 */
class BokehLens(val id: String, val blades: Int, val roundness: Double, val ring: Double, val soft: Double,
                val spherical: Double, val lcaUm: Double, val group: BokehGroup = BokehGroup.CLASSIC,
                // Lenses of wave 3 (docs/42): one pupil for the whole image; meaning as BokehOptions of the engine
                /** < 0: blade edges curved inward (star). */ val bladeCurvature: Double = 0.0,
                /** Squeeze of the pupil: vertically oval discs. */ val squeeze: Double = 1.0,
                /** Apodization: width of the bell in pupil radii, 0 = off. */ val apodization: Double = 0.0,
                val onionAmount: Double = 0.0, val onionRings: Double = 8.0,
                /** Fixed pupil mask, one of the names in [MASKS]. */ val mask: String = "disc",
                val maskA: Double = 0.0, val maskB: Double = 0.0, val maskAngleDeg: Double = 0.0,
                /** Half lens: The focus lies in one half of the image by this number of diopters nearer; 0 = none. */
                val splitDiopter: Double = 0.0, val splitWidth: Double = 0.15,
                /** Largest kernel radius; fine masks need 16 (about four times the computing time of the convolution). */
                val maxKernelPx: Int = 8,
                /** Up to this f-number the aperture is fully open and therefore round; 0 = the blade shape always applies. */
                val openF: Double = 0.0,
                // Lenses of wave 4 (docs/43): still one pupil for the whole image
                /** Rotation of the blades in degrees (rhombus, triangle with the tip pointing up). */ val rotationDeg: Double = 0.0,
                /** Sawtooth of the blades (circular saw blade): step per blade. */ val bladeSkew: Double = 0.0,
                /** Width of the bright rim: large = thin ring; 6 = the profile of the older lenses. */ val ringPower: Double = 6.0,
                /** Bright core of the disc (soft-focus lens with halo). */ val coreAmount: Double = 0.0,
                /** Disc brighter on one side (decentered element) and the direction to the brighter side. */
                val skew: Double = 0.0, val skewAngleDeg: Double = 0.0,
                /** Spherochromatism: surcharge on the spherical aberration for red, blue the opposite. */ val sphericalChroma: Double = 0.0,
                /** Stripe diopter: half width of the near band around the dividing line; 0 = one half of the image. */ val splitBand: Double = 0.0,
                /** Third number of the mask. */ val maskC: Double = 0.0) {

    /** Does the lens have the half-lens controls (direction, position)? */
    val hasSplit: Boolean get() = splitDiopter != 0.0

    /** Does the viewfinder show the lens in simplified form (fine masks and onion rings: its small kernel does not resolve them)? */
    val simplifiedInViewfinder: Boolean get() = mask in FINE_MASKS || onionAmount > 0.0

    /** Blades at f-number [fNumber]: fully open (up to [openF]) the aperture is round. */
    private fun bladesAt(fNumber: Double): Int = if (openF > 0.0 && fNumber <= openF + 0.01) 0 else blades

    /**
     * Values of the lens for the engine (names as in the "bokeh" entry of the adjustments, engine/src/develop/bokeh.cpp),
     * without depth map, focus and crop. Also for the kernel image of the selection (NlgEngine.bokehKernel).
     */
    fun engineValues(fNumber: Double, splitAngleDeg: Double = RecipeBokeh.SPLIT_ANGLE_DEG, splitPos: Double = 0.0): JSONObject {
        val n = bladesAt(fNumber)
        return JSONObject().put("fNumber", fNumber).put("focalMm", FOCAL_MM).put("nearM", NEAR_M)
            .put("blades", n).put("roundness", roundness).put("ring", ring).put("soft", soft)
            .put("spherical", spherical).put("lcaUm", lcaUm)
            .put("bladeCurvature", if (n == 0) 0.0 else bladeCurvature).put("squeeze", squeeze).put("apodization", apodization)
            .put("onionAmount", onionAmount).put("onionRings", onionRings)
            .put("mask", mask).put("maskA", maskA).put("maskB", maskB).put("maskAngleDeg", maskAngleDeg)
            .put("splitDiopter", splitDiopter).put("splitAngleDeg", splitAngleDeg).put("splitPos", splitPos)
            .put("splitWidth", splitWidth).put("maxKernelPx", maxKernelPx)
            .put("rotationDeg", rotationDeg).put("bladeSkew", if (n == 0) 0.0 else bladeSkew).put("ringPower", ringPower)
            .put("coreAmount", coreAmount).put("skew", skew).put("skewAngleDeg", skewAngleDeg)
            .put("sphericalChroma", sphericalChroma).put("splitBand", splitBand).put("maskC", maskC)
    }

    /**
     * The values for the bokeh in the viewfinder in the order of Viewfinder.setBokeh (nlg_viewfinder_set_bokeh).
     * [screenOrientation]: EXIF orientation of the screen relative to the upright photo (1 held upright, 6, 3, 8 sideways
     * or upside down), so that shapes and dividing line in the viewfinder lie as later in the photo.
     */
    fun viewfinderValues(fNumber: Double, screenOrientation: Int = 1,
                         splitAngleDeg: Double = RecipeBokeh.SPLIT_ANGLE_DEG, splitPos: Double = 0.0): FloatArray {
        val n = bladesAt(fNumber)
        return doubleArrayOf(fNumber, FOCAL_MM, NEAR_M, n.toDouble(), roundness, ring, soft, spherical, lcaUm,
            if (n == 0) 0.0 else bladeCurvature, squeeze, apodization, onionAmount, onionRings,
            MASKS.indexOf(mask).coerceAtLeast(0).toDouble(), maskA, maskB, maskAngleDeg, splitDiopter, splitAngleDeg,
            splitPos, splitWidth, screenOrientation.toDouble(),
            // Wave 4 (docs/43), appended
            rotationDeg, if (n == 0) 0.0 else bladeSkew, ringPower, coreAmount, skew, skewAngleDeg, sphericalChroma,
            splitBand, maskC).map { it.toFloat() }.toFloatArray()
    }

    companion object {
        /** Names of the pupil masks, order as BokehMask of the engine and MASKS in the lab. */
        val MASKS = listOf("disc", "annulus", "sieve", "twin", "slit", "crescent", "chroma", "mesh",
            "spider", "trichroma", "chromarings", "spiral", "checker", "rings", "spokes", "phyllo", "stripes", "carpet")

        /** Masks with fine structure: The viewfinder shows them simplified. */
        val FINE_MASKS = setOf("sieve", "mesh", "spider", "spiral", "checker", "rings", "phyllo", "stripes", "carpet")

        /** Klar: 9 blades, almost round, slightly softer background, little longitudinal chromatic aberration, flat image field. */
        val CLEAR = BokehLens("klar", 9, 0.85, 0.0, 0.0, -0.25, 40.0)
        /** Seifenblase: bright rim in the background (overcorrected spherical aberration). */
        val SOAP_BUBBLE = BokehLens("seifenblase", 0, 0.0, 0.0, 0.0, 0.8, 30.0, group = BokehGroup.SOFT)
        /** Weich: soft background, clear longitudinal chromatic aberration (undercorrected). */
        val SOFT = BokehLens("weich", 0, 0.0, 0.0, 0.2, -0.6, 120.0, group = BokehGroup.SOFT)

        // Lenses of wave 3 (docs/42 §3, §4), values like the lab presets in lab/presets/lens (estimated). The
        // focal length in the name is only a character label; the calculation uses FOCAL_MM (docs/42 §6.6). Quinta and Stella
        // are fully open and round only at f/1.4: at the default f/2 the blade shape should already be visible.
        // Quinta and Lenis had different names until 2026-11-11 (docs/06 §3); their identifiers penta and sonor stay, so that
        // saved recipes remain valid.
        /** Quinta 50/1.8: five straight blades, stopped down pentagons with a slightly bright rim. */
        val PENTA = BokehLens("penta", 5, 0.0, 0.15, 0.0, 0.0, 60.0, openF = 1.4)
        /** Lenis 50/1.5: soft background, harder foreground. */
        val SONOR = BokehLens("sonor", 11, 0.9, 0.0, 0.1, -0.45, 80.0)
        /** Satin 100/2.8: apodization, creamy discs without a rim. */
        val SATIN = BokehLens("satin", 0, 0.0, 0.0, 0.0, 0.0, 20.0, group = BokehGroup.SOFT, apodization = 0.5)
        /** Velum 120/4.5: sieve aperture, discs with a center point and a wreath of dots. */
        val VELUM = BokehLens("velum", 0, 0.0, 0.0, 0.15, 0.0, 30.0, group = BokehGroup.SOFT, mask = "sieve",
            maskA = 16.0, maskB = 0.45, maxKernelPx = 16)
        /** Monokel 80/4: single-element meniscus, very soft, strong color fringing. */
        val MONOKEL = BokehLens("monokel", 0, 0.0, 0.0, 0.5, -0.9, 300.0, group = BokehGroup.SOFT)
        /** Anulus 300/5.6: mirror lens, rings instead of discs, no longitudinal chromatic aberration. */
        val ANULUS = BokehLens("anulus", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.SHAPE, mask = "annulus", maskA = 0.4)
        /** Ovalis 40 A: anamorphic, vertically oval discs. */
        val OVALIS = BokehLens("ovalis", 0, 0.0, 0.0, 0.0, -0.15, 40.0, group = BokehGroup.SHAPE, squeeze = 1.5)
        /** Stella 50/2: concave-ground blades, stopped down star-shaped discs. */
        val STELLA = BokehLens("stella", 6, 0.0, 0.0, 0.0, -0.2, 50.0, group = BokehGroup.SHAPE, bladeCurvature = -0.45,
            openF = 1.4)
        /** Asphera 35/1.4: hard, bright discs with onion rings. */
        val ASPHERA = BokehLens("asphera", 0, 0.0, 0.25, 0.0, 0.0, 10.0, group = BokehGroup.SHAPE, onionAmount = 0.25,
            onionRings = 8.0, maxKernelPx = 16)
        /** Bifo 50/2: half lens, two zones of sharpness in the image. */
        val BIFO = BokehLens("bifo", 9, 0.85, 0.0, 0.0, -0.25, 40.0, group = BokehGroup.FOCUS, splitDiopter = 0.35)
        /** Gemini 50/2: two-hole aperture, out-of-focus areas appear doubled. */
        val GEMINI = BokehLens("gemini", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = "twin",
            maskA = 0.32, maskB = 0.62, maxKernelPx = 16)
        /** Rima 85/2: slit aperture, blur as horizontal strokes. */
        val RIMA = BokehLens("rima", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = "slit", maskA = 0.14,
            maxKernelPx = 16)
        /** Luna 85/2: crescent aperture, half moons, mirrored in front relative to behind. */
        val LUNA = BokehLens("luna", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = "crescent",
            maskA = 0.45, maskB = 0.85)
        /** Chroma 50/2: color-split aperture, colored double rims in the blur. */
        val CHROMA = BokehLens("chroma", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = "chroma")
        /** Reticula 50/1.4: grid in front of the lens, discs with a grid structure. */
        val RETICULA = BokehLens("reticula", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = "mesh",
            maskA = 5.0, maskB = 0.28, maxKernelPx = 16)

        // Lenses of wave 4 (docs/43 §3): 21 lenses, values like the lab presets in lab/presets/lens (estimated).
        /** Favus 50/1.8: six straight blades, stopped down hexagons with a slightly bright rim. */
        val FAVUS = BokehLens("favus", 6, 0.0, 0.12, 0.0, -0.1, 50.0, openF = 1.4)
        /** Septima 85/1.8: seven rounded blades, soft background, little color fringing. */
        val SEPTIMA = BokehLens("septima", 7, 0.5, 0.0, 0.05, -0.3, 25.0, openF = 1.4)
        /** Trigon 45/2.8: three blades, triangles with the tip pointing up. */
        val TRIGON = BokehLens("trigon", 3, 0.15, 0.1, 0.0, 0.0, 70.0, openF = 1.4, rotationDeg = -30.0)
        /** Rhombus 38/2.8: two-blade aperture of simple viewfinder cameras, rhombuses at every aperture. */
        val RHOMBUS = BokehLens("rhombus", 4, 0.1, 0.2, 0.05, 0.2, 90.0, rotationDeg = 45.0)
        /** Serra 55/1.2: stepwise overlapping blades, stopped down circular saw blades. */
        val SERRA = BokehLens("serra", 6, 0.3, 0.1, 0.0, -0.2, 60.0, openF = 1.4, bladeSkew = 0.28)
        /** Purpura 200/4: long tele without special glass, strong color fringing in front of and behind the focus. */
        val PURPURA = BokehLens("purpura", 8, 0.6, 0.05, 0.0, -0.1, 220.0)
        /** Vesper 50/1: ultra fast, soft with bright rims in the background and color fringing. */
        val VESPER = BokehLens("vesper", 0, 0.0, 0.0, 0.2, 0.35, 150.0)
        /** Mobilis 35–70/3.5: zoom, restless discs with a rim and fine rings. */
        val MOBILIS = BokehLens("mobilis", 7, 0.4, 0.3, 0.0, 0.15, 50.0, onionAmount = 0.12, onionRings = 6.0,
            maxKernelPx = 16)
        /** Tinctura 85/1.4: spherochromatism, colored rims of the discs (warm behind, cool in front). */
        val TINCTURA = BokehLens("tinctura", 0, 0.0, 0.15, 0.0, -0.15, 30.0, sphericalChroma = 0.4)
        /** Nimbus 90/2.8: soft-focus lens, bright core with a wide halo. */
        val NIMBUS = BokehLens("nimbus", 0, 0.0, 0.0, 0.35, -0.3, 60.0, group = BokehGroup.SOFT, coreAmount = 3.0)
        /** Bulla 100/2.8: thin, sharp soap-bubble ring. */
        val BULLA = BokehLens("bulla", 0, 0.0, 0.75, 0.0, 0.2, 20.0, group = BokehGroup.SOFT, ringPower = 14.0)
        /** Duplex 28/2.8: double lines, bright rim in front of and behind the focus. */
        val DUPLEX = BokehLens("duplex", 6, 0.6, 0.55, 0.0, 0.0, 40.0, group = BokehGroup.SOFT)
        /**
         * Pupilla 135/2: bright point in the center and bright rim (zonal spherical aberration). Was named
         * Ocellus until 2026-11-12 (docs/06 §3); identifier stays.
         */
        val OCELLUS = BokehLens("ocellus", 0, 0.0, 0.45, 0.0, 0.0, 30.0, group = BokehGroup.SOFT, coreAmount = 2.5)
        /** Orbis 85/2: soft-focus attachment with rings, soft discs with a few wide rings. */
        val ORBIS = BokehLens("orbis", 0, 0.0, 0.0, 0.3, 0.0, 20.0, group = BokehGroup.SOFT, onionAmount = 0.45,
            onionRings = 3.0)
        /** Aranea 200/5: mirror with secondary-mirror spider vanes, rings with four dark spokes. */
        val ARANEA = BokehLens("aranea", 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.SHAPE, mask = "spider",
            maskA = 0.35, maskB = 4.0, maskC = 0.1, maxKernelPx = 16)
        /** Oblonga 50 A: anamorphic 2x, narrow, tall ovals. */
        val OBLONGA = BokehLens("oblonga", 0, 0.0, 0.0, 0.05, -0.2, 60.0, group = BokehGroup.SHAPE, squeeze = 2.0)
        /** Zonula 400/4: diffractive optics, discs with many fine rings. */
        val ZONULA = BokehLens("zonula", 0, 0.0, 0.2, 0.0, 0.0, 5.0, group = BokehGroup.SHAPE, onionAmount = 0.45,
            onionRings = 10.0, maxKernelPx = 16)
        /** Devia 50/2: decentered element, discs brighter on one side, mirrored in front. */
        val DEVIA = BokehLens("devia", 0, 0.0, 0.1, 0.0, -0.1, 40.0, group = BokehGroup.SHAPE, skew = 0.85,
            skewAngleDeg = 35.0)
        /** Tricorn 45/3.5: leaf shutter as aperture, stopped down three-pointed stars. */
        val TRICORN = BokehLens("tricorn", 3, 0.0, 0.0, 0.0, -0.1, 40.0, group = BokehGroup.SHAPE, bladeCurvature = -0.6,
            openF = 1.4, rotationDeg = -30.0)
        /** Rotula 58/1.4: curved, stepwise overlapping blades, stopped down twisted stars. */
        val ROTULA = BokehLens("rotula", 5, 0.0, 0.05, 0.0, -0.15, 50.0, group = BokehGroup.SHAPE, bladeCurvature = -0.35,
            openF = 1.4, bladeSkew = 0.3)
        /** Fascia 50/2: stripe diopter, a band in the image is in focus nearer. */
        val FASCIA = BokehLens("fascia", 9, 0.85, 0.0, 0.0, -0.25, 40.0, group = BokehGroup.FOCUS, splitDiopter = 0.35,
            splitWidth = 0.12, splitBand = 0.3)

        // Fantasy bokehs (docs/43 §4): ten fixed masks without a lens as a model, the same everywhere in the image; in the
        // selection they are in the "Kreativ" (creative) group
        private fun fantasy(id: String, mask: String, a: Double, b: Double = 0.0, c: Double = 0.0, maxKernelPx: Int = 16) =
            BokehLens(id, 0, 0.0, 0.0, 0.0, 0.0, 0.0, group = BokehGroup.CREATIVE, mask = mask, maskA = a, maskB = b,
                maskC = c, maxKernelPx = maxKernelPx)
        /** Trichroma: three holes, one per color channel; out-of-focus areas break up into red, green and blue. */
        val TRICHROMA = fantasy("trichroma", "trichroma", 0.45, 0.5, maxKernelPx = 8)
        /** Iris: color zones of the pupil, rainbow discs (blue inside, red outside). */
        val IRIS = fantasy("iris", "chromarings", 0.58, 0.82, 0.1, maxKernelPx = 8)
        /** Cochlea: one spiral arm as the pupil. Was named Helix until 2026-11-12 (docs/06 §3); identifier stays. */
        val HELIX = fantasy("helix", "spiral", 2.5, 0.45, 1.0)
        /** Turbina: pinwheel with six curved blades. */
        val TURBINA = fantasy("turbina", "spiral", 0.5, 0.5, 6.0)
        /** Tessella: checkerboard. */
        val TESSELLA = fantasy("tessella", "checker", 6.0)
        /** Cyclos: target made of concentric rings. */
        val CYCLOS = fantasy("cyclos", "rings", 4.0, 0.5)
        /** Crux: cross made of two slits. */
        val CRUX = fantasy("crux", "spokes", 0.13, 2.0)
        /** Flora: dots in a sunflower arrangement. */
        val FLORA = fantasy("flora", "phyllo", 21.0, 0.1)
        /** Tigris: wavy stripes. */
        val TIGRIS = fantasy("tigris", "stripes", 5.0, 0.5, 0.12)
        /** Fractus: Sierpinski carpet, a square with ever smaller squares around it. */
        val FRACTUS = fantasy("fractus", "carpet", 3.0, 0.9)

        /** All lenses, within the groups in display order (docs/42 §6.5, docs/43 §7). */
        val entries: List<BokehLens> = listOf(
            CLEAR, PENTA, SONOR, FAVUS, SEPTIMA, TRIGON, RHOMBUS, SERRA, PURPURA, VESPER, MOBILIS, TINCTURA,
            SOFT, SOAP_BUBBLE, SATIN, VELUM, MONOKEL, NIMBUS, BULLA, DUPLEX, OCELLUS, ORBIS,
            ANULUS, OVALIS, STELLA, ASPHERA, ARANEA, OBLONGA, ZONULA, DEVIA, TRICORN, ROTULA,
            BIFO, FASCIA,
            GEMINI, RIMA, LUNA, CHROMA, RETICULA,
            TRICHROMA, IRIS, HELIX, TURBINA, TESSELLA, CYCLOS, CRUX, FLORA, TIGRIS, FRACTUS)

        /** Groups with their lenses, empty groups left out. */
        val groups: List<Pair<BokehGroup, List<BokehLens>>> =
            BokehGroup.entries.map { g -> g to entries.filter { it.group == g } }.filter { it.second.isNotEmpty() }

        fun of(id: String?): BokehLens? = entries.firstOrNull { it.id == id }
        const val FOCAL_MM = 50.0
        const val NEAR_M = 1.5  // distance that depth 1 corresponds to (scale of the relative depth, docs/41 §4)
        val F_NUMBERS = listOf(1.4, 2.0, 2.8, 4.0, 5.6, 8.0, 11.0)
    }
}

/**
 * "bokeh" entry for the adjustments JSON of the engine (engine/src/develop/bokeh.h); null if no bokeh is selected
 * or the depth map is missing. [aspect] and [zoom] describe the crop that the depth map spans.
 */
fun bokehEngineJson(bokeh: RecipeBokeh?, dng: File, aspect: Double, zoom: Double): JSONObject? {
    if (!app.nlg.core.engine.EngineFeatures.BOKEH) return null
    val b = bokeh ?: return null
    val lens = BokehLens.of(b.lens) ?: return null
    val depth = DepthMap.fileFor(dng).takeIf { it.isFile } ?: return null
    return lens.engineValues(b.fNumber, b.splitAngleDeg, b.splitPos).put("depth", depth.absolutePath)
        .put("focusX", b.focusX).put("focusY", b.focusY).put("aspect", aspect).put("zoom", zoom)
}
