package app.nlg.core.media

import app.nlg.core.media.ContactSheetLayout.Gauge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSheetLayoutTest {
    private val paper = ContactSheetLayout.Rect(0f, 0f, 4000f, 5000f)

    private fun check(sheet: ContactSheetLayout.Sheet, count: Int) {
        val cells = sheet.strips.flatMap { it.cells }
        assertEquals(count, cells.size)
        assertEquals((1..count).toList(), cells.map { it.number })
        cells.forEach { assertTrue(it.frame.inside(paper)) }
        sheet.strips.forEach { s -> assertTrue(s.bounds.inside(paper)); assertFalse(s.bounds.overlaps(sheet.caption)) }
        for (i in sheet.strips.indices) for (j in i + 1 until sheet.strips.size)
            assertFalse(sheet.strips[i].bounds.overlaps(sheet.strips[j].bounds))
        for (i in cells.indices) for (j in i + 1 until cells.size) assertFalse(cells[i].frame.overlaps(cells[j].frame))
    }

    @Test fun smallFormat36() {
        val s = ContactSheetLayout.compute((1..36).toList(), 1.5)
        assertEquals(Gauge.SMALL, s.gauge)
        assertEquals(6, s.strips.size)
        check(s, 36)
        // Image aspect ratio stays
        val f = s.strips[0].cells[0].frame
        assertEquals(1.5f, f.width / f.height, 0.01f)
    }

    @Test fun shortRollAndMediumFormat() {
        check(ContactSheetLayout.compute((1..7).toList(), 1.5), 7)
        val m = ContactSheetLayout.compute((1..12).toList(), 1.0)
        assertEquals(Gauge.MEDIUM, m.gauge); assertEquals(4, m.strips.size); check(m, 12)
        val l = ContactSheetLayout.compute((1..5).toList(), 1.25)
        assertEquals(Gauge.LARGE, l.gauge); check(l, 5)
        check(ContactSheetLayout.compute((1..36).toList(), 65.0 / 24.0), 36)  // Panorama
    }
}
