package app.nlg.core.media

import app.nlg.core.settings.Aspect

/**
 * Format of a photo: [ratio] = long : short side, [longMm] = film format on the long side (scale of grain and halation).
 * Normally the chosen [Aspect]. The photo booth (module `sequence`, kind 4) gives the strip of its four frames instead: the
 * chosen format has no effect while it is on and applies again afterwards.
 */
data class PhotoFrame(val ratio: Double, val longMm: Double) {
    val isStrip: Boolean get() = this == STRIP

    companion object {
        /**
         * Strip of the photo booth: 4 cells of 5:4 with 3 gaps of 0.012 of the short side, as SEQUENCE_CELL_ASPECT and
         * SEQUENCE_GAP in modules/sequence/stage.glsl. With another ratio an unexposed area stays beside the cells.
         */
        val STRIP = PhotoFrame(4 / 1.25 + 3 * 0.012, 36.0)

        /** One frame of the strip (5:4 across the whole short side) as height : width; the format of one picture. */
        const val STRIP_CELL = 1 / 1.25

        /**
         * Format for the controls of a look ([control] by qualified name, null = default value): the strip if the sequence is on
         * (interval > 0) with kind 4. [multi]: a multiple exposure is selected; the engine then switches the sequence off.
         */
        fun of(aspect: Aspect, multi: Boolean, control: (String) -> Float?): PhotoFrame =
            if (!multi && (control("sequence.interval_s") ?: 0f) > 0f && (control("sequence.kind") ?: 0f) >= 3.5f) STRIP
            else PhotoFrame(aspect.ratio, aspect.formatLongMm)
    }
}
