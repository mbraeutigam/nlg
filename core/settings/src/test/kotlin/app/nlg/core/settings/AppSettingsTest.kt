package app.nlg.core.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings as versioned JSON (docs/09 §2): round trip, defaults, unknown values. */
class AppSettingsTest {
    @Test
    fun roundTripKeepsEveryValue() {
        val s = AppSettings(uiMode = UiMode.PRO, compression = Compression.SMALL, resolution = Resolution.MP4, aspect = Aspect.R7_6,
            location = LocationMode.COARSE, colorSpace = OutputColorSpace.DISPLAY_P3, preview = PreviewMode.OFF, rawViewfinder = true,
            hqPreview = true,
            grid = Grid.FIBONACCI, gridDiagonals = true, horizon = Horizon.TILTED_ONLY, hdr = HdrMode.BRACKET,
            hdrSimpleOff = true,
            autoFocus = AutoFocusMode.CENTER,
            stripLocationOnShare = false, crashReports = true, colorSpaceChosen = true,
            gallerySort = GallerySort.NAME, galleryAscending = true, galleryGroup = GalleryGroup.WEEK)
        assertEquals(s, AppSettings.fromJson(JSONObject(s.toJson().toString())))
        assertEquals(AppSettings.VERSION, s.toJson().getInt("version"))
    }

    @Test
    fun missingOrUnknownValuesFallBackToDefaults() {
        val d = AppSettings()
        assertEquals(d.copy(uiMode = UiMode.PRO), AppSettings.fromJson(JSONObject("{}")))  // file without a key: pro
        val odd = AppSettings.fromJson(JSONObject("""{"version": 99, "aspect": "R9_9", "grid": "THIRDS", "extra": 1}"""))
        assertEquals(d.aspect, odd.aspect)
        assertEquals(Grid.THIRDS, odd.grid)
    }

    @Test
    fun defaultsFollowTheDocs() {
        val d = AppSettings()
        assertEquals(Compression.GRAIN, d.compression)  // grain-faithful
        assertTrue(d.compression.quality == 95 && !d.compression.subsampling420)
        assertEquals(Aspect.R3_2, d.aspect)
        assertEquals(LocationMode.OFF, d.location)
        assertEquals(AutoFocusMode.FRONT_FACES, d.autoFocus)  // docs/18 §2.4: faces only on the front
        assertTrue(d.stripLocationOnShare && !d.crashReports)
        assertEquals(1.5, Aspect.R3_2.ratio, 1e-9)
        assertEquals(56.0, Aspect.R1_1.formatLongMm, 0.0)
    }

    @Test
    fun uiModeIsSimpleWithoutFileAndProForAnOldFile() {
        assertEquals(UiMode.SIMPLE, AppSettings().uiMode)  // new installation: no file, default (docs/34 §2.2)
        val old = AppSettings.fromJson(JSONObject("""{"version": 1, "aspect": "R1_1"}"""))  // update: file without a key
        assertEquals(UiMode.PRO, old.uiMode)
        assertEquals(UiMode.SIMPLE, AppSettings.fromJson(AppSettings(uiMode = UiMode.SIMPLE).toJson()).uiMode)
    }

    @Test
    fun hqPreviewIsOffByDefaultAndForOldFiles() {
        assertTrue(!AppSettings().hqPreview)
        assertTrue(!AppSettings.fromJson(JSONObject("""{"version": 1, "preview": "SAVER"}""")).hqPreview)  // file without a key
        assertTrue(!AppSettings.fromJson(JSONObject("""{"hqPreview": "kaputt"}""")).hqPreview)  // wrong type: default
        assertTrue(AppSettings.fromJson(JSONObject("""{"hqPreview": true}""")).hqPreview)  // explicitly on stays on
        val on = AppSettings.fromJson(AppSettings(hqPreview = true, preview = PreviewMode.SAVER).toJson())
        assertTrue(on.hqPreview && on.preview == PreviewMode.SAVER)  // stored independently of "Live-Vorschau" (live preview)
    }

    @Test
    fun simpleHdrIsStoredApartFromProHdr() {
        assertTrue(!AppSettings().hdrSimpleOff)
        val s = AppSettings.fromJson(AppSettings(hdr = HdrMode.SERIES, hdrSimpleOff = true).toJson())
        assertEquals(HdrMode.SERIES, s.hdr)  // the Simple toggle keeps the Pro choice
        assertTrue(s.hdrSimpleOff)
        // Older files without a key: Simple follows the shared value as before
        assertTrue(AppSettings.fromJson(JSONObject("""{"hdr": "OFF"}""")).hdrSimpleOff)
        assertTrue(!AppSettings.fromJson(JSONObject("""{"hdr": "BRACKET"}""")).hdrSimpleOff)
        assertTrue(!AppSettings.fromJson(JSONObject("""{"hdr": "OFF", "hdrSimpleOff": false}""")).hdrSimpleOff)
    }

    @Test
    fun faceFocusOnlyOnFrontCameraByDefault() {
        assertTrue(AutoFocusMode.FRONT_FACES.facesOn("front"))
        assertTrue(!AutoFocusMode.FRONT_FACES.facesOn("back"))
        assertTrue(AutoFocusMode.ALWAYS_FACES.facesOn("back") && AutoFocusMode.ALWAYS_FACES.facesOn("front"))
        assertTrue(!AutoFocusMode.CENTER.facesOn("front"))
        // a previously stored "FACES" (both cameras was the old default) falls back to the new default
        assertEquals(AutoFocusMode.FRONT_FACES, AppSettings.fromJson(JSONObject("""{"autoFocus": "FACES"}""")).autoFocus)
    }

    @Test
    fun catalogCoversEverySetting() {
        val keys = SettingsCatalog.entries.map { it.key }.toSet()
        for (k in AppSettings().toJson().keys()) {
            // not on the settings page: internal marker and gallery view (menu there); hdrSimpleOff is the Simple side of "hdr"
            if (k in setOf("version", "colorSpaceChosen", "tipsSeen", "gallerySort", "galleryAscending", "galleryGroup",
                    "hdrSimpleOff")) continue
            assertTrue("$k is missing in the catalog", k in keys)
        }
    }
}
