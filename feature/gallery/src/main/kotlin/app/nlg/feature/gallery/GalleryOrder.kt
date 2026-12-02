package app.nlg.feature.gallery

import app.nlg.core.media.shotMillis
import app.nlg.core.settings.GalleryGroup
import app.nlg.core.settings.GallerySort
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Entry for sorting and grouping: value, file name and capture time (with the local time zone). */
internal data class GalleryItem<T>(val value: T, val name: String, val captured: OffsetDateTime)

/** Group with period [start] to [end] (both null without grouping) and its entries. */
internal data class GallerySection<T>(val start: LocalDate?, val end: LocalDate?, val items: List<T>)

/**
 * Capture time from the recipe ([capturedAt], ISO with time zone); if it is missing or unreadable, the time from the
 * file name of [dng] ([shotMillis], at most the modification time) in the device's time zone.
 */
internal fun capturedTime(capturedAt: String?, dng: File, zone: ZoneId = ZoneId.systemDefault()): OffsetDateTime =
    capturedAt?.takeIf { it.isNotBlank() }?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
        ?: OffsetDateTime.ofInstant(Instant.ofEpochMilli(shotMillis(dng)), zone)

/**
 * Sorts by [sort] and [ascending] and splits by [group] into periods (day, ISO week starting Monday, month) by the
 * local calendar day. Groups and entries follow the same direction; on a tie the respective other
 * attribute decides (name or time).
 */
internal fun <T> arrange(items: List<GalleryItem<T>>, sort: GallerySort, ascending: Boolean,
                         group: GalleryGroup): List<GallerySection<T>> {
    val byTime = compareBy<GalleryItem<T>> { it.captured.toInstant() }.thenBy { it.name }
    val byName = compareBy<GalleryItem<T>> { it.name }.thenBy { it.captured.toInstant() }
    val order = (if (sort == GallerySort.NAME) byName else byTime).let { if (ascending) it else it.reversed() }
    if (group == GalleryGroup.NONE) {
        return if (items.isEmpty()) emptyList() else listOf(GallerySection(null, null, items.sortedWith(order).map { it.value }))
    }
    val periods = items.groupBy { period(it.captured.toLocalDate(), group) }
    val keys = periods.keys.sortedBy { it.first }.let { if (ascending) it else it.reversed() }
    return keys.map { k -> GallerySection(k.first, k.second, periods.getValue(k).sortedWith(order).map { it.value }) }
}

/** First and last day of the period of [day]. */
internal fun period(day: LocalDate, group: GalleryGroup): Pair<LocalDate, LocalDate> = when (group) {
    GalleryGroup.NONE, GalleryGroup.DAY -> day to day
    GalleryGroup.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let { it to it.plusDays(6) }
    GalleryGroup.MONTH -> day.withDayOfMonth(1) to day.with(TemporalAdjusters.lastDayOfMonth())
}

/** Lock screen camera: with [secureSince] only captures from that moment on ([millis] from the file name). */
internal fun inSecureSession(millis: Long, secureSince: Long?) = secureSince == null || millis >= secureSince
