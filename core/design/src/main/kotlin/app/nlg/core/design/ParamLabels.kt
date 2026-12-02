package app.nlg.core.design

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * Labels of the groups and values of the parameter schema (docs/12 M5). Values per layer ("halation.strength.red")
 * are composed of value and layer. Unknown keys show their path.
 */
object ParamLabels {
    @StringRes
    fun group(id: String): Int? = when (id) {
        "color" -> R.string.group_color
        "reciprocity" -> R.string.group_reciprocity
        "halation" -> R.string.group_halation
        "sharpness" -> R.string.group_sharpness
        "grain" -> R.string.group_grain
        "output" -> R.string.group_output
        "print" -> R.string.group_print
        "paper" -> R.string.group_paper
        "viewing" -> R.string.group_viewing
        else -> null
    }

    @StringRes
    fun layer(id: String): Int? = when (id) {
        "red" -> R.string.layer_red
        "green" -> R.string.layer_green
        "blue" -> R.string.layer_blue
        "c" -> R.string.layer_c
        "m" -> R.string.layer_m
        "y" -> R.string.layer_y
        else -> null
    }

    @StringRes
    fun param(key: String): Int? = when (key) {
        "film-exposure.isoSpeed" -> R.string.param_film_exposure_isoSpeed
        "film-exposure.logHRef" -> R.string.param_film_exposure_logHRef
        "film-exposure.balance.type" -> R.string.param_film_exposure_balance_type
        "film-exposure.balance.cctK" -> R.string.param_film_exposure_balance_cctK
        "film-exposure.sensitivities" -> R.string.param_film_exposure_sensitivities
        "halation.amount" -> R.string.param_halation_amount
        "halation.radiusUm" -> R.string.param_halation_radiusUm
        "halation.strength" -> R.string.param_halation_strength
        "halation.antiHalation" -> R.string.param_halation_antiHalation
        "halation.estimate" -> R.string.param_halation_estimate
        "develop.pushPull" -> R.string.param_develop_pushPull
        "develop.contrast" -> R.string.param_develop_contrast
        "develop.pushTable" -> R.string.param_develop_pushTable
        "develop.curves" -> R.string.param_develop_curves
        "adjacency.amount" -> R.string.param_adjacency_amount
        "adjacency.radiusUm" -> R.string.param_adjacency_radiusUm
        "adjacency.scale" -> R.string.param_adjacency_scale
        "dyes.cyan" -> R.string.param_dyes_cyan
        "dyes.magenta" -> R.string.param_dyes_magenta
        "dyes.yellow" -> R.string.param_dyes_yellow
        "dyes.base" -> R.string.param_dyes_base
        "dyes.normalize" -> R.string.param_dyes_normalize
        "grain.strength" -> R.string.param_grain_strength
        "grain.sizeFactor" -> R.string.param_grain_sizeFactor
        "grain.rmsGranularity" -> R.string.param_grain_rmsGranularity
        "grain.process" -> R.string.param_grain_process
        "grain.monochrome" -> R.string.param_grain_monochrome
        "grain.layerFactors" -> R.string.param_grain_layerFactors
        "grain.coarseShareLow" -> R.string.param_grain_coarseShareLow
        "grain.coarseShareHigh" -> R.string.param_grain_coarseShareHigh
        "grain.coarseDensityScale" -> R.string.param_grain_coarseDensityScale
        "grain.coarseMassRatio" -> R.string.param_grain_coarseMassRatio
        "grain.clumpUm" -> R.string.param_grain_clumpUm
        "grain.clumpSize" -> R.string.param_grain_clumpSize
        "grain.cloudUm" -> R.string.param_grain_cloudUm
        "grain.animatePreview" -> R.string.param_grain_animatePreview
        "reciprocity.amount" -> R.string.param_reciprocity_amount
        "reciprocity.exposureTimeS" -> R.string.param_reciprocity_exposureTimeS
        "reciprocity.referenceTimeS" -> R.string.param_reciprocity_referenceTimeS
        "reciprocity.table" -> R.string.param_reciprocity_table
        "reciprocity.extrapolate" -> R.string.param_reciprocity_extrapolate
        "scan.channels" -> R.string.param_scan_channels
        "scan.grayBalance" -> R.string.param_scan_grayBalance
        "scan.contrast" -> R.string.param_scan_contrast
        "scan.blackDensity" -> R.string.param_scan_blackDensity
        "scan.brightnessEv" -> R.string.param_scan_brightnessEv
        "scan.filtration" -> R.string.param_scan_filtration
        "scan.outputSpace" -> R.string.param_scan_outputSpace
        "scan.opticsUm" -> R.string.param_scan_opticsUm
        "scan.dynamics.algorithm" -> R.string.param_scan_dynamics_algorithm
        "scan.dynamics.strength" -> R.string.param_scan_dynamics_strength
        "scan.dynamics.dehalo" -> R.string.param_scan_dynamics_dehalo
        "scan.sharpen.algorithm" -> R.string.param_scan_sharpen_algorithm
        "scan.sharpen.amount" -> R.string.param_scan_sharpen_amount
        "scan.sharpen.radiusUm" -> R.string.param_scan_sharpen_radiusUm
        "print.printerLight" -> R.string.param_print_printerLight
        "print.timing" -> R.string.param_print_timing
        "print.ladDensity" -> R.string.param_print_ladDensity
        "print.viewingLight" -> R.string.param_print_viewingLight
        "print.fixedLogH" -> R.string.param_print_fixedLogH
        "print.printerPoints" -> R.string.param_print_printerPoints
        "print.sensitivities" -> R.string.param_print_sensitivities
        "print.curves" -> R.string.param_print_curves
        "projection.viewingLight" -> R.string.param_projection_viewingLight
        "projection.flare" -> R.string.param_projection_flare
        "projection.brightnessEv" -> R.string.param_projection_brightnessEv
        "projection.outputSpace" -> R.string.param_projection_outputSpace
        "paper-bw.grade" -> R.string.param_paper_bw_grade
        "paper-bw.split" -> R.string.param_paper_bw_split
        "paper-bw.softEv" -> R.string.param_paper_bw_softEv
        "paper-bw.hardEv" -> R.string.param_paper_bw_hardEv
        "paper-bw.exposureEv" -> R.string.param_paper_bw_exposureEv
        "paper-bw.enlarger" -> R.string.param_paper_bw_enlarger
        "paper-bw.callierQ" -> R.string.param_paper_bw_callierQ
        "paper-bw.lampCctK" -> R.string.param_paper_bw_lampCctK
        "paper-bw.dmax" -> R.string.param_paper_bw_dmax
        "paper-bw.tone" -> R.string.param_paper_bw_tone
        "reflection.viewingLight" -> R.string.param_reflection_viewingLight
        "reflection.surface" -> R.string.param_reflection_surface
        "reflection.brightnessEv" -> R.string.param_reflection_brightnessEv
        // Keys from the schema that previously showed their path
        "film-exposure.lightCorrection" -> R.string.param_film_exposure_lightCorrection
        "film-exposure.sensitivityModel" -> R.string.param_film_exposure_sensitivityModel
        "grain.sharedPattern" -> R.string.param_grain_sharedPattern
        "scan.look.saturation" -> R.string.param_scan_look_saturation
        "scan.look.contrast" -> R.string.param_scan_look_contrast
        "scan.look.tint" -> R.string.param_scan_look_tint
        "scan.hueKeep" -> R.string.param_hueKeep
        "print.lookPoints" -> R.string.param_lookPoints
        "print.dyes.cyan" -> R.string.param_print_dyes_cyan
        "print.dyes.magenta" -> R.string.param_print_dyes_magenta
        "print.dyes.yellow" -> R.string.param_print_dyes_yellow
        "print.dyes.base" -> R.string.param_print_dyes_base
        "paper-color.printerLight" -> R.string.param_paper_color_printerLight
        "paper-color.timing" -> R.string.param_print_timing
        "paper-color.ladDensity" -> R.string.param_print_ladDensity
        "paper-color.viewingLight" -> R.string.param_print_viewingLight
        "paper-color.fixedLogH" -> R.string.param_print_fixedLogH
        "paper-color.printerPoints" -> R.string.param_print_printerPoints
        "paper-color.lookPoints" -> R.string.param_lookPoints
        "paper-color.sensitivities" -> R.string.param_paper_color_sensitivities
        "paper-color.curves" -> R.string.param_paper_color_curves
        "paper-color.dyes.cyan" -> R.string.param_paper_color_dyes_cyan
        "paper-color.dyes.magenta" -> R.string.param_paper_color_dyes_magenta
        "paper-color.dyes.yellow" -> R.string.param_paper_color_dyes_yellow
        "paper-color.dyes.base" -> R.string.param_paper_color_dyes_base
        "neutral-view.brightnessEv" -> R.string.param_scan_brightnessEv
        "neutral-view.midGrey" -> R.string.param_neutral_view_midGrey
        "neutral-view.outputSpace" -> R.string.param_projection_outputSpace
        "neutral-view.toneContrast" -> R.string.param_neutral_view_toneContrast
        "neutral-view.hueKeep" -> R.string.param_hueKeep
        else -> null
    }
}

@Composable
fun groupLabel(id: String): String = ParamLabels.group(id)?.let { stringResource(it) } ?: id

/** Label of a value "plugin.path"; values per layer with the layer appended. */
@Composable
fun paramLabel(key: String): String {
    ParamLabels.param(key)?.let { return stringResource(it) }
    val base = key.substringBeforeLast('.')
    val layer = ParamLabels.layer(key.substringAfterLast('.'))
    val b = ParamLabels.param(base)
    if (b != null && layer != null) return stringResource(b) + " " + stringResource(layer)
    return key.substringAfter('.')
}
