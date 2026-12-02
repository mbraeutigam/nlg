package app.nlg.feature.viewfinder

import app.nlg.core.media.Roll
import app.nlg.core.settings.HdrMode
import app.nlg.core.settings.UiMode

/** Capture techniques, as chosen or as they currently apply (docs/34 §1 point 4). */
internal data class CaptureChoices(
    val hdr: HdrMode,
    val long: LongPlan?,
    /** Exposures per image (2 or 3); null = double exposure off. */
    val double: Int?,
    /** Loaded roll; null = none or paused. */
    val roll: Roll?,
    /** HDR off in simple mode (AppSettings.hdrSimpleOff); [hdr] is the Pro choice. */
    val hdrSimpleOff: Boolean = false,
)

/**
 * What applies to the next capture (docs/34 §1 point 4): in Pro the chosen values. In simple mode HDR is automatic
 * or off by its own choice [CaptureChoices.hdrSimpleOff] (the Pro choice stays), long exposure and double exposure
 * are off and the roll is paused. The chosen values stay saved and apply again as soon as Pro is on; a hidden chip
 * thus changes no photo.
 */
internal fun effectiveCapture(chosen: CaptureChoices, mode: UiMode): CaptureChoices = when (mode) {
    UiMode.PRO -> chosen
    UiMode.SIMPLE -> CaptureChoices(if (chosen.hdrSimpleOff) HdrMode.OFF else HdrMode.AUTO, long = null, double = null,
        roll = null, hdrSimpleOff = chosen.hdrSimpleOff)
}
