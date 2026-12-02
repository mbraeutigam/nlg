package app.nlg.feature.gallery

import app.nlg.core.settings.GalleryGroup
import app.nlg.core.settings.GallerySort
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Sorting and grouping of the gallery: direction, periods, local time zone. */
class GalleryOrderTest {
    private fun item(name: String, at: String) = GalleryItem(name, name, OffsetDateTime.parse(at))

    private val items = listOf(
        item("b", "2026-11-15T09:00:00+01:00"),  // Sun, week 46
        item("a", "2026-11-16T08:00:00+01:00"),  // Mon, week 47
        item("c", "2026-11-15T20:00:00+01:00"),  // Sun, week 46
        item("d", "2026-10-31T23:30:00+01:00"),  // Sat, October, week 44
    )

    @Test
    fun sortsByDateOrNameInBothDirections() {
        fun names(s: GallerySort, asc: Boolean) = arrange(items, s, asc, GalleryGroup.NONE).single().items
        assertEquals(listOf("a", "c", "b", "d"), names(GallerySort.CAPTURED, false))
        assertEquals(listOf("d", "b", "c", "a"), names(GallerySort.CAPTURED, true))
        assertEquals(listOf("a", "b", "c", "d"), names(GallerySort.NAME, true))
        assertEquals(listOf("d", "c", "b", "a"), names(GallerySort.NAME, false))
    }

    @Test
    fun groupsByDayWeekAndMonth() {
        val days = arrange(items, GallerySort.CAPTURED, false, GalleryGroup.DAY)
        assertEquals(listOf(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 15), LocalDate.of(2026, 10, 31)), days.map { it.start })
        assertEquals(listOf("c", "b"), days[1].items)

        val weeks = arrange(items, GallerySort.CAPTURED, true, GalleryGroup.WEEK)
        assertEquals(listOf(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 16)), weeks.map { it.start })
        assertEquals(LocalDate.of(2026, 11, 15), weeks[1].end)  // Monday to Sunday
        assertEquals(listOf("b", "c"), weeks[1].items)

        val months = arrange(items, GallerySort.NAME, false, GalleryGroup.MONTH)
        assertEquals(listOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 10, 1)), months.map { it.start })
        assertEquals(LocalDate.of(2026, 11, 30), months[0].end)
        assertEquals(listOf("c", "b", "a"), months[0].items)  // within the group by name
    }

    @Test
    fun dayIsTheLocalDayOfTheCapture() {
        // 23:30 in Berlin is already the next day in UTC: the local day counts
        val late = arrange(listOf(item("x", "2026-10-31T23:30:00+01:00")), GallerySort.CAPTURED, false, GalleryGroup.DAY)
        assertEquals(LocalDate.of(2026, 10, 31), late.single().start)
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun capturedTimeFallsBackToTheFileTime() {
        val other = tmp.newFile("import.dng")
        assertEquals(OffsetDateTime.parse("2026-11-15T13:15:57.540+01:00"), capturedTime("2026-11-15T13:15:57.540+01:00", other))
        other.setLastModified(1_794_744_957_000)
        val file = capturedTime("", other, ZoneOffset.ofHours(1))
        assertEquals(LocalDate.of(2026, 11, 15), file.toLocalDate())
        assertEquals(file, capturedTime("kaputt", other, ZoneOffset.ofHours(1)))
    }

    @Test
    fun capturedTimeFallsBackToTheShotName() {
        // DNG written later (e.g. lens correction added): the time from the name counts, not that of writing
        val dng = tmp.newFile("NLG_20261115_131557_540.dng")
        dng.setLastModified(1_800_000_000_000)
        val zone = ZoneId.systemDefault()
        val named = LocalDateTime.of(2026, 11, 15, 13, 15, 57, 540_000_000).atZone(zone).toInstant()
        assertEquals(named, capturedTime(null, dng, zone).toInstant())
    }

    @Test
    fun emptyGalleryHasNoSections() {
        assertEquals(emptyList<GallerySection<String>>(), arrange(emptyList<GalleryItem<String>>(), GallerySort.CAPTURED, false, GalleryGroup.NONE))
    }
}
