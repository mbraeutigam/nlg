package app.nlg.core.design

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * Labels of the film blocks for the viewfinder and the development space. Film names are proper names and come from the
 * pack; descriptive names (outputs, filters, aging) are translated (06 §2). Unknown short names show the
 * name from the pack.
 */
object FilmLabels {
    @StringRes
    fun output(id: String): Int? = when (id) {
        "neutral" -> R.string.output_neutral
        "cinema" -> R.string.output_cinema
        "print-glossy" -> R.string.output_print_glossy
        "print-silk" -> R.string.output_print_silk
        "baryta-glossy" -> R.string.output_baryta_glossy
        "baryta-matte" -> R.string.output_baryta_matte
        "baryta-warm" -> R.string.output_baryta_warm
        "rc-glossy-condenser" -> R.string.output_rc_glossy_condenser
        "lighttable" -> R.string.output_lighttable
        else -> null
    }

    @StringRes
    fun creative(id: String): Int? = when (id) {
        "gelb" -> R.string.filter_yellow
        "orange" -> R.string.filter_orange
        "rot" -> R.string.filter_red
        "dunkelrot" -> R.string.filter_deep_red
        "gruen" -> R.string.filter_green
        "blau" -> R.string.filter_blue
        "didym" -> R.string.filter_didymium
        "warm112" -> R.string.filter_warm112
        "kalt131" -> R.string.filter_cool131
        "grau-nd8" -> R.string.filter_nd8
        "zimmer10" -> R.string.aging_room10
        "kuehlschrank10" -> R.string.aging_fridge10
        "dachboden20" -> R.string.aging_attic20
        "handschuhfach3" -> R.string.aging_glovebox3
        "eisenblau" -> R.string.block_iron_blue
        "selen" -> R.string.block_selenium
        "sepia-teil" -> R.string.block_sepia_partial
        "sabattier-film" -> R.string.block_sabattier_film
        "sabattier-papier" -> R.string.block_sabattier_paper
        "verlauf-tabak" -> R.string.block_grad_tobacco
        "verlauf-umgekehrt" -> R.string.block_grad_reverse
        "verlauf2-weich" -> R.string.block_grad_soft
        "verlauf3-hart" -> R.string.block_grad_hard
        "balgen" -> R.string.block_leak_bellows
        "filmanfang" -> R.string.block_leak_leader
        "rueckwand" -> R.string.block_leak_back
        else -> null
    }
}

@Composable
fun outputLabel(id: String, packName: String? = null): String = FilmLabels.output(id)?.let { stringResource(it) } ?: packName ?: id

@Composable
fun creativeLabel(id: String, packName: String? = null): String = FilmLabels.creative(id)?.let { stringResource(it) } ?: packName ?: id

/**
 * Scene light (docs/12 §5). AUTO: the development measures the light of the capture; the viewfinder estimates it continuously from
 * the camera's white balance (neutral color and DNG color matrices, like the raw stage) and rebakes on changes;
 * until the first estimate the film's tuning applies.
 */
enum class SceneLight(val cctK: Double?, @StringRes val label: Int) {
    AUTO(null, R.string.light_auto),
    DAYLIGHT(5503.0, R.string.light_daylight),
    SHADE(7500.0, R.string.light_shade),
    TUNGSTEN(3200.0, R.string.light_tungsten);

    companion object {
        fun of(cctK: Double?): SceneLight = entries.firstOrNull { it.cctK == cctK } ?: AUTO
    }
}
