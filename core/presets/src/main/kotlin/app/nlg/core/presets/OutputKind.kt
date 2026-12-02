package app.nlg.core.presets

/**
 * Kind of an output (field `kind` in the pack). Bundles what an output can do so that the UI no longer compares
 * strings. Unknown or missing values become [UNKNOWN] (no color control, no paper).
 */
enum class OutputKind(val key: String?, val colorControl: ColorControl) {
    SCAN("scan", ColorControl.FILTRATION),
    PRINT("print", ColorControl.PRINTER_POINTS),
    PAPER("paper", ColorControl.NONE),
    PROJECTION("projection", ColorControl.FILTRATION),
    /** Neutral output: light filter as with slides (docs/45). */
    NEUTRAL("neutral", ColorControl.FILTRATION),
    UNKNOWN(null, ColorControl.NONE);

    /** What the color (warmth) can be controlled with. */
    enum class ColorControl {
        /** CC filtration (scan) or color filters in the light (slide, neutral). */
        FILTRATION,
        /** Printing light points (print). */
        PRINTER_POINTS,
        /** No color control (black-and-white paper). */
        NONE,
    }

    /** Black-and-white paper: only here are there paper blocks (toning, second exposure) and paper texture. */
    val isPaper: Boolean get() = this == PAPER

    companion object {
        /** Kind for the value `kind` from the pack; null or unknown yields [UNKNOWN]. */
        fun of(kind: String?): OutputKind = entries.firstOrNull { it.key != null && it.key == kind } ?: UNKNOWN
    }
}
