package app.nlg.core.engine

/**
 * Look for the JNI bridge (nlg_look in nlg.h): everything that determines the baking of the film tables. Every `external fun`
 * with a look takes exactly [text] and [values] in this order; jni.cpp (JniLook) reads them in one place.
 *
 * - [text]: pack folder, film, output, filters (comma-separated), aging (empty = none), adjustments (JSON or null)
 * - [values]: scene light in K, exposure index, cross (1 or 0)
 */
internal class NativeLook(
    packDirectory: String,
    film: String,
    output: String,
    cctK: Double,
    exposureIndex: Double,
    filters: List<String>,
    aging: String?,
    cross: Boolean,
    adjust: String?,
) {
    val text: Array<String?> = arrayOf(packDirectory, film, output, filters.joinToString(","), aging.orEmpty(), adjust)
    val values: DoubleArray = doubleArrayOf(cctK, exposureIndex, if (cross) 1.0 else 0.0)
}
