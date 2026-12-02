package app.nlg.core.settings

import androidx.annotation.StringRes

/**
 * Catalog of the settings (docs/09 §2): key, group, texts, options, default (from [AppSettings]) and
 * device requirement in one place. The settings page is generated from it.
 */
object SettingsCatalog {

    enum class Group(@StringRes val title: Int) {
        MODE(R.string.set_group_mode),  // Simple / Pro (docs/34 §6)
        SAVE(R.string.set_group_save),
        COLOR(R.string.set_group_color),
        VIEW(R.string.set_group_view),
        PRIVACY(R.string.set_group_privacy),
        DEVELOPER(R.string.set_group_developer),  // Technical items for developers and error reports (docs/28 Ü5)
        INFO(R.string.set_group_info),
    }

    /** Where a setting appears (docs/34 §6): in simple mode, pro only, pro only under "Für Entwickler" (for developers). */
    enum class Level { SIMPLE, PRO, DEVELOPER }

    sealed interface Entry {
        val key: String
        val group: Group
        val level: Level
        @get:StringRes val title: Int
        @get:StringRes val description: Int
        /** Not available on this device: reason (09 §1: grayed out instead of hidden), otherwise null. */
        fun unavailable(caps: DeviceCapabilities): Int? = null
    }

    class Choice<E : Enum<E>>(
        override val key: String,
        override val group: Group,
        override val title: Int,
        override val description: Int,
        override val level: Level,
        val options: List<E>,
        val label: (E) -> Int,
        val get: (AppSettings) -> E,
        val set: (AppSettings, E) -> AppSettings,
        private val reason: (DeviceCapabilities) -> Int? = { null },
        /** Individual options that the device cannot do (stay selectable, but with a hint). */
        val optionNote: (E, DeviceCapabilities) -> Int? = { _, _ -> null },
        /** Options in simple mode; null = all. A stored value outside stays valid. */
        val simpleOptions: List<E>? = null,
        /** Short label for summaries (e.g. "95" instead of "Korn-treu (Qualität 95)"); null = [label]. */
        val shortLabel: ((E) -> Int)? = null,
        /** Value that applies in simple mode, if it differs from the stored one; null = [get]. */
        val simpleGet: ((AppSettings) -> E)? = null,
        /** Change in simple mode; null = [set]. */
        val simpleSet: ((AppSettings, E) -> AppSettings)? = null,
    ) : Entry {
        fun optionsFor(pro: Boolean): List<E> = if (pro) options else simpleOptions ?: options
        /** Value to show and preselect in the mode. */
        fun valueFor(pro: Boolean, s: AppSettings): E = if (pro) get(s) else (simpleGet ?: get)(s)
        /** Change made in the mode. */
        fun setFor(pro: Boolean, s: AppSettings, v: E): AppSettings = if (pro) set(s, v) else (simpleSet ?: set)(s, v)
        override fun unavailable(caps: DeviceCapabilities) = reason(caps)
    }

    class Toggle(
        override val key: String,
        override val group: Group,
        override val title: Int,
        override val description: Int,
        override val level: Level,
        val get: (AppSettings) -> Boolean,
        val set: (AppSettings, Boolean) -> AppSettings,
    ) : Entry

    /**
     * Several entries as one row with a shared dialog (presentation only, docs/09 §1): each part is still stored
     * under its own key. The row appears from level [level]; the dialog contains the
     * parts that are visible in the mode ([partsFor]).
     */
    class Combined(override val key: String, override val group: Group, override val title: Int, override val description: Int,
                   override val level: Level, val parts: List<Entry>) : Entry {
        /** Parts in the mode; with [changed] set, simple also shows pro parts whose value differs from the default. */
        fun partsFor(pro: Boolean, changed: AppSettings? = null): List<Entry> =
            if (pro) parts else parts.filter { it.level == Level.SIMPLE || changed != null && differs(it, changed) }
    }

    /** Entry without a value that opens a view of its own (privacy policy, crash reports). */
    class Page(override val key: String, override val group: Group, override val title: Int, override val description: Int,
               override val level: Level) : Entry

    val entries: List<Entry> = listOf(
        Choice("uiMode", Group.MODE, R.string.set_ui_mode, R.string.set_ui_mode_desc, Level.SIMPLE, UiMode.entries,
            { when (it) {
                UiMode.SIMPLE -> R.string.set_ui_mode_simple
                UiMode.PRO -> R.string.set_ui_mode_pro
            } }, { it.uiMode }, { s, v -> s.copy(uiMode = v) }),
        Choice("fileFormat", Group.SAVE, R.string.set_file_format, R.string.set_file_format_desc, Level.PRO, FileFormat.entries,
            { when (it) {
                FileFormat.JPEG -> R.string.set_file_format_jpeg
                FileFormat.JXL -> R.string.set_file_format_jxl
                FileFormat.WEBP -> R.string.set_file_format_webp
            } }, { it.fileFormat }, { s, v -> s.copy(fileFormat = v) }),
        Choice("compression", Group.SAVE, R.string.set_compression, R.string.set_compression_desc, Level.PRO, Compression.entries,
            { when (it) {
                Compression.GRAIN -> R.string.set_compression_grain
                Compression.BALANCED -> R.string.set_compression_balanced
                Compression.SMALL -> R.string.set_compression_small
            } }, { it.compression }, { s, v -> s.copy(compression = v) },
            shortLabel = { when (it) {
                Compression.GRAIN -> R.string.set_compression_grain_short
                Compression.BALANCED -> R.string.set_compression_balanced_short
                Compression.SMALL -> R.string.set_compression_small_short
            } }),
        Choice("resolution", Group.SAVE, R.string.set_resolution, R.string.set_resolution_desc, Level.PRO, Resolution.entries,
            { when (it) {
                Resolution.STANDARD -> R.string.set_resolution_standard
                Resolution.MP8 -> R.string.set_resolution_mp8
                Resolution.MP4 -> R.string.set_resolution_mp4
                Resolution.MP2 -> R.string.set_resolution_mp2
            } }, { it.resolution }, { s, v -> s.copy(resolution = v) },
            shortLabel = { when (it) {
                Resolution.STANDARD -> R.string.set_resolution_standard
                Resolution.MP8 -> R.string.set_resolution_mp8
                Resolution.MP4 -> R.string.set_resolution_mp4_short
                Resolution.MP2 -> R.string.set_resolution_mp2_short
            } }),
        Choice("aspect", Group.SAVE, R.string.set_aspect, R.string.set_aspect_desc, Level.SIMPLE, Aspect.entries,
            { when (it) {
                Aspect.R3_2 -> R.string.set_aspect_r3_2
                Aspect.R4_3 -> R.string.set_aspect_r4_3
                Aspect.R1_1 -> R.string.set_aspect_r1_1
                Aspect.R5_4 -> R.string.set_aspect_r5_4
                Aspect.R7_6 -> R.string.set_aspect_r7_6
                Aspect.R16_9 -> R.string.set_aspect_r16_9
                Aspect.R65_24 -> R.string.set_aspect_r65_24
            } }, { it.aspect }, { s, v -> s.copy(aspect = v) }, simpleOptions = Aspect.SIMPLE),
        Choice("location", Group.SAVE, R.string.set_location, R.string.set_location_desc, Level.SIMPLE, LocationMode.entries,
            { when (it) {
                LocationMode.OFF -> R.string.set_location_off
                LocationMode.COARSE -> R.string.set_location_coarse
                LocationMode.FINE -> R.string.set_location_fine
            } }, { it.location }, { s, v -> s.copy(location = v) },
            reason = { if (it.location) null else R.string.set_location_unavailable }),
        // directly under "Standort speichern" (save location) (docs/09 §3.5), no longer under privacy
        Toggle("stripLocationOnShare", Group.SAVE, R.string.set_strip_location, R.string.set_strip_location_desc, Level.SIMPLE,
            { it.stripLocationOnShare }, { s, v -> s.copy(stripLocationOnShare = v) }),
        Choice("hdr", Group.SAVE, R.string.set_hdr, R.string.set_hdr_desc, Level.SIMPLE, HdrMode.entries,
            { when (it) {
                HdrMode.AUTO -> R.string.set_hdr_auto
                HdrMode.SERIES -> R.string.set_hdr_series
                HdrMode.SERIES_HIGHLIGHTS -> R.string.set_hdr_series_highlights
                HdrMode.BRACKET -> R.string.set_hdr_bracket
                HdrMode.OFF -> R.string.set_hdr_off
            } }, { it.hdr }, { s, v -> s.copy(hdr = v) }, simpleOptions = listOf(HdrMode.AUTO, HdrMode.OFF),
            // Simple has its own on/off (hdrSimpleOff), so the Pro choice in hdr stays untouched
            simpleGet = { if (it.hdrSimpleOff) HdrMode.OFF else HdrMode.AUTO },
            simpleSet = { s, v -> s.copy(hdrSimpleOff = v == HdrMode.OFF) }),
        Toggle("saveDepth", Group.SAVE, R.string.set_save_depth, R.string.set_save_depth_desc, Level.PRO,
            { it.saveDepth }, { s, v -> s.copy(saveDepth = v) }),
        Page("depthModel", Group.SAVE, R.string.set_depth_model, R.string.set_depth_model_desc, Level.PRO),
        Choice("colorSpace", Group.COLOR, R.string.set_color_space, R.string.set_color_space_desc, Level.PRO, OutputColorSpace.entries,
            { when (it) {
                OutputColorSpace.SRGB -> R.string.set_color_space_srgb
                OutputColorSpace.DISPLAY_P3 -> R.string.set_color_space_p3
            } }, { it.colorSpace }, { s, v -> s.copy(colorSpace = v) },
            optionNote = { v, caps ->
                if (v == OutputColorSpace.DISPLAY_P3 && !caps.wideColorDisplay) R.string.set_color_space_p3_unavailable else null
            }),
        Choice("preview", Group.VIEW, R.string.set_preview, R.string.set_preview_desc, Level.PRO, PreviewMode.entries,
            { when (it) {
                PreviewMode.SAVER -> R.string.set_preview_saver
                PreviewMode.BALANCED -> R.string.set_preview_balanced
                PreviewMode.MAX -> R.string.set_preview_max
                PreviewMode.OFF -> R.string.set_preview_off
            } }, { it.preview }, { s, v -> s.copy(preview = v) }),
        Toggle("rawViewfinder", Group.VIEW, R.string.set_raw_viewfinder, R.string.set_raw_viewfinder_desc, Level.SIMPLE,
            { it.rawViewfinder }, { s, v -> s.copy(rawViewfinder = v) }),
        Toggle("hqPreview", Group.VIEW, R.string.set_hq_preview, R.string.set_hq_preview_desc, Level.SIMPLE,
            { it.hqPreview }, { s, v -> s.copy(hqPreview = v) }),
        Choice("grid", Group.VIEW, R.string.set_grid, R.string.set_grid_desc, Level.SIMPLE, Grid.entries,
            { when (it) {
                Grid.OFF -> R.string.set_grid_off
                Grid.THIRDS -> R.string.set_grid_thirds
                Grid.QUARTERS -> R.string.set_grid_quarters
                Grid.GOLDEN -> R.string.set_grid_golden
                Grid.FIBONACCI -> R.string.set_grid_fibonacci
            } }, { it.grid }, { s, v -> s.copy(grid = v) }),
        Toggle("gridDiagonals", Group.VIEW, R.string.set_grid_diagonals, R.string.set_grid_diagonals_desc, Level.PRO,
            { it.gridDiagonals }, { s, v -> s.copy(gridDiagonals = v) }),
        Choice("horizon", Group.VIEW, R.string.set_horizon, R.string.set_horizon_desc, Level.SIMPLE, Horizon.entries,
            { when (it) {
                Horizon.OFF -> R.string.set_horizon_off
                Horizon.ON -> R.string.set_horizon_on
                Horizon.TILTED_ONLY -> R.string.set_horizon_tilted
            } }, { it.horizon }, { s, v -> s.copy(horizon = v) },
            reason = { if (it.rotationSensor) null else R.string.set_horizon_unavailable }),
        Choice("autoFocus", Group.VIEW, R.string.set_autofocus, R.string.set_autofocus_desc, Level.PRO, AutoFocusMode.entries,
            { when (it) {
                AutoFocusMode.FRONT_FACES -> R.string.set_autofocus_front_faces
                AutoFocusMode.ALWAYS_FACES -> R.string.set_autofocus_faces
                AutoFocusMode.CENTER -> R.string.set_autofocus_center
            } }, { it.autoFocus }, { s, v -> s.copy(autoFocus = v) },
            reason = { if (it.faceDetection) null else R.string.set_autofocus_unavailable }),
        // Crash reports: group "Für Entwickler" (for developers), but visible without the pro switch (decision 2026-11-26)
        Toggle("crashReports", Group.DEVELOPER, R.string.set_crash_reports, R.string.set_crash_reports_desc, Level.SIMPLE,
            { it.crashReports }, { s, v -> s.copy(crashReports = v) }),
        Page("privacyStatement", Group.PRIVACY, R.string.set_privacy_statement, R.string.set_privacy_statement_desc, Level.SIMPLE),
        Page("about", Group.INFO, R.string.set_about, R.string.set_about_desc, Level.SIMPLE),
        Page("cameraReport", Group.DEVELOPER, R.string.set_camera_report, R.string.set_camera_report_desc, Level.DEVELOPER),
        Page("crashReportList", Group.DEVELOPER, R.string.set_crash_list, R.string.set_crash_list_desc, Level.SIMPLE),
    )

    private fun entry(key: String) = entries.first { it.key == key }

    /**
     * Rows of the settings page in their order: like [entries], but file format, compression and photo size
     * as one row "Dateiqualität" (file quality) and "Diagonalen" (diagonals) in the dialog of "Raster" (grid) (docs/09 §1). Each setting appears
     * exactly once, directly or as a part.
     */
    val rows: List<Entry> = run {
        val quality = Combined("fileQuality", Group.SAVE, R.string.set_file_quality, R.string.set_file_quality_desc, Level.PRO,
            listOf(entry("fileFormat"), entry("compression"), entry("resolution")))
        val grid = Combined("grid", Group.VIEW, R.string.set_grid, R.string.set_grid_desc, Level.SIMPLE,
            listOf(entry("grid"), entry("gridDiagonals")))
        val merged = (quality.parts + grid.parts).map { it.key }.toSet()
        entries.mapNotNull { e ->
            when (e.key) {
                "fileFormat" -> quality
                "grid" -> grid
                in merged -> null
                else -> e
            }
        }
    }

    /**
     * Rows visible in the mode (docs/34 §6): simple only [Level.SIMPLE], pro all. With [changed] set, simple also
     * shows pro rows whose value differs from the default, so that values that still apply can be reset.
     */
    fun visibleRows(pro: Boolean, changed: AppSettings? = null): List<Entry> =
        if (pro) rows else rows.filter { it.level == Level.SIMPLE || changed != null && differs(it, changed) }

    private val DEFAULTS = AppSettings()

    /** True if the value of [e] in [s] differs from the default; a merged row if any part does, a page never. */
    fun differs(e: Entry, s: AppSettings): Boolean = when (e) {
        is Choice<*> -> e.get(s) != e.get(DEFAULTS)
        is Toggle -> e.get(s) != e.get(DEFAULTS)
        is Combined -> e.parts.any { differs(it, s) }
        is Page -> false
    }
}
