package app.nlg.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Levels of the settings (docs/34 §6): what simple shows, what only pro, and what only for developers. */
class SettingsCatalogTest {
    // "Standort beim Teilen entfernen" (remove location when sharing) is directly under "Standort speichern" (save location) (docs/09 §1)
    private val simpleKeys = listOf("uiMode", "aspect", "location", "stripLocationOnShare", "hdr", "rawViewfinder", "hqPreview", "grid",
        "horizon", "crashReports",
        "privacyStatement", "about", "crashReportList")

    @Test
    fun simpleRowsAreTheTenEntriesFromThePlan() {
        assertEquals(simpleKeys, SettingsCatalog.visibleRows(pro = false).map { it.key })
    }

    @Test
    fun proShowsEverything() {
        assertEquals(SettingsCatalog.rows, SettingsCatalog.visibleRows(pro = true))
    }

    @Test
    fun everySettingAppearsExactlyOnceInTheRows() {
        val inRows = SettingsCatalog.rows.flatMap { r -> (r as? SettingsCatalog.Combined)?.parts ?: listOf(r) }.map { it.key }
        assertEquals(SettingsCatalog.entries.map { it.key }.sorted(), inRows.sorted())
    }

    @Test
    fun fileQualityCombinesFormatCompressionAndSize() {
        val q = SettingsCatalog.rows.first { it.key == "fileQuality" } as SettingsCatalog.Combined
        assertEquals(listOf("fileFormat", "compression", "resolution"), q.parts.map { it.key })
        assertEquals(SettingsCatalog.Level.PRO, q.level)
        assertTrue(SettingsCatalog.rows.none { it.key in setOf("fileFormat", "compression", "resolution", "gridDiagonals") })
    }

    @Test
    fun diagonalsSitInTheGridDialogOnlyInPro() {
        val grid = SettingsCatalog.rows.first { it.key == "grid" } as SettingsCatalog.Combined
        assertEquals(listOf("grid", "gridDiagonals"), grid.partsFor(pro = true).map { it.key })
        assertEquals(listOf("grid"), grid.partsFor(pro = false).map { it.key })
    }

    @Test
    fun developerEntriesSitInTheirGroup() {
        val dev = SettingsCatalog.entries.filter { it.level == SettingsCatalog.Level.DEVELOPER }.map { it.key }
        assertEquals(listOf("cameraReport"), dev)
        // Crash reports are in the group "Für Entwickler" (for developers), but are also visible in simple mode
        val crash = listOf("crashReports", "crashReportList")
        assertTrue(SettingsCatalog.entries.filter { it.key in dev + crash }.all { it.group == SettingsCatalog.Group.DEVELOPER })
    }

    @Test
    fun simpleOffersFourFormats() {
        val aspect = SettingsCatalog.entries.first { it.key == "aspect" } as SettingsCatalog.Choice<*>
        assertEquals(listOf(Aspect.R3_2, Aspect.R4_3, Aspect.R1_1, Aspect.R16_9), aspect.optionsFor(pro = false))
        assertEquals(Aspect.entries, aspect.optionsFor(pro = true))
    }

    @Test
    fun simpleOffersHdrAutoOrOff() {
        val hdr = SettingsCatalog.entries.first { it.key == "hdr" } as SettingsCatalog.Choice<*>
        assertEquals(listOf(HdrMode.AUTO, HdrMode.OFF), hdr.optionsFor(pro = false))
        assertEquals(HdrMode.entries, hdr.optionsFor(pro = true))
    }

    @Test
    fun simpleWithDefaultSettingsShowsTheSameRows() {
        assertEquals(simpleKeys, SettingsCatalog.visibleRows(pro = false, changed = AppSettings()).map { it.key })
        val grid = SettingsCatalog.rows.first { it.key == "grid" } as SettingsCatalog.Combined
        assertEquals(listOf("grid"), grid.partsFor(pro = false, changed = AppSettings()).map { it.key })
    }

    @Test
    fun simpleShowsChangedProValuesThatStillApply() {
        val s = AppSettings(fileFormat = FileFormat.JXL, gridDiagonals = true, preview = PreviewMode.MAX)
        val keys = SettingsCatalog.visibleRows(pro = false, changed = s).map { it.key }
        assertTrue("fileQuality" in keys && "preview" in keys)
        assertTrue("colorSpace" !in keys && "depthModel" !in keys)
        val quality = SettingsCatalog.rows.first { it.key == "fileQuality" } as SettingsCatalog.Combined
        assertEquals(listOf("fileFormat"), quality.partsFor(pro = false, changed = s).map { it.key })
        val grid = SettingsCatalog.rows.first { it.key == "grid" } as SettingsCatalog.Combined
        assertEquals(listOf("grid", "gridDiagonals"), grid.partsFor(pro = false, changed = s).map { it.key })
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun simpleHdrShowsAndKeepsTheEffectiveValue() {
        val hdr = SettingsCatalog.entries.first { it.key == "hdr" } as SettingsCatalog.Choice<HdrMode>
        val series = AppSettings(hdr = HdrMode.SERIES)
        assertEquals(HdrMode.AUTO, hdr.valueFor(pro = false, series))
        assertEquals(HdrMode.SERIES, hdr.valueFor(pro = true, series))
        assertEquals(HdrMode.OFF, hdr.valueFor(pro = false, series.copy(hdrSimpleOff = true)))
        // Simple writes only its own on/off, the pro choice stays
        assertEquals(series.copy(hdrSimpleOff = true), hdr.setFor(pro = false, series, HdrMode.OFF))
        assertEquals(series, hdr.setFor(pro = false, series.copy(hdrSimpleOff = true), HdrMode.AUTO))
    }

    @Test
    fun hqPreviewIsASimpleViewToggleThatDefaultsToOff() {
        val e = SettingsCatalog.entries.first { it.key == "hqPreview" } as SettingsCatalog.Toggle
        assertEquals(SettingsCatalog.Group.VIEW, e.group)
        assertEquals(SettingsCatalog.Level.SIMPLE, e.level)
        assertTrue(!e.get(AppSettings()))
        // only this value changes, "Live-Vorschau" (live preview) stays
        assertEquals(AppSettings().copy(hqPreview = true), e.set(AppSettings(), true))
    }

    @Test
    fun modeComesFirst() {
        assertEquals("uiMode", SettingsCatalog.entries.first().key)
        assertEquals(SettingsCatalog.Group.MODE, SettingsCatalog.Group.entries.first())
    }
}
