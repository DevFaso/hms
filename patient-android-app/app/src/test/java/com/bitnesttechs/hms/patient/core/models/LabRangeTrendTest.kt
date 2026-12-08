package com.bitnesttechs.hms.patient.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r95-m item 6: the reference-range bar and the trend. The rule is the web
 * portal's (`lab-range-trend.ts`); these cases are the same ones its spec
 * holds, so the three clients cannot drift apart unnoticed.
 */
class LabRangeTrendTest {

    private fun lab(
        id: String = "r",
        value: String? = "5.2",
        unit: String? = "mmol/L",
        range: String? = "3.5 - 5.5 mmol/L",
        status: String = "NORMAL",
        released: Boolean = true,
        code: String? = "K",
        collectedAt: String? = "2026-11-25T08:00:00",
        resultedAt: String? = null,
        unitMismatch: Boolean = false,
        gradeUnknown: Boolean = false
    ) = LabResultDto(
        id = id, testName = "Potassium", testCode = code, value = value, unit = unit, referenceRange = range,
        status = status, released = released, collectedAt = collectedAt, resultedAt = resultedAt,
        unitMismatch = unitMismatch, gradeUnknown = gradeUnknown
    )

    // ── What counts as a number, and as a numeric range ──────────────────────

    @Test
    fun `one exact number is a number, with a dot or a comma`() {
        assertEquals(5.2, LabRangeTrend.exactNumber("5.2")!!, 0.0)
        assertEquals(5.2, LabRangeTrend.exactNumber(" 5,2 ")!!, 0.0)
        assertEquals(-3.0, LabRangeTrend.exactNumber("-3")!!, 0.0)
    }

    @Test
    fun `a value that had to be interpreted is not a number`() {
        for (text in listOf("<0.5", "> 10", "Négatif", "1/64", "1 200", "1,200.5", "5.2 mmol/L", "", null, "5.", "NaN")) {
            assertNull(text, LabRangeTrend.exactNumber(text))
        }
    }

    @Test
    fun `the server's two-sided range is read with its unit`() {
        assertEquals(LabRangeTrend.NumericRange(12.0, 15.5, "g/dL"), LabRangeTrend.parseReferenceRange("12 - 15.5 g/dL"))
        assertEquals(LabRangeTrend.NumericRange(3.5, 5.5, ""), LabRangeTrend.parseReferenceRange("3.5 - 5.5"))
        assertEquals(LabRangeTrend.NumericRange(-2.0, 2.0, "mmol/L"), LabRangeTrend.parseReferenceRange("-2 - 2 mmol/L"))
    }

    @Test
    fun `a one-sided range is half open`() {
        assertEquals(LabRangeTrend.NumericRange(null, 5.0, "mmol/L"), LabRangeTrend.parseReferenceRange("<= 5 mmol/L"))
        assertEquals(LabRangeTrend.NumericRange(null, 5.0, ""), LabRangeTrend.parseReferenceRange("< 5"))
        assertEquals(LabRangeTrend.NumericRange(4.0, null, ""), LabRangeTrend.parseReferenceRange(">= 4"))
        assertEquals(LabRangeTrend.NumericRange(4.0, null, "g/L"), LabRangeTrend.parseReferenceRange("≥ 4 g/L"))
    }

    @Test
    fun `an expected answer or a backwards range is not a numeric range`() {
        for (text in listOf("Négatif", "Negative", "", null, "5 - 3", "4 - 4", "12-15", "about 5")) {
            assertNull(text, LabRangeTrend.parseReferenceRange(text))
        }
    }

    // ── The bar ──────────────────────────────────────────────────────────────

    @Test
    fun `a value inside a two-sided range sits in the middle third`() {
        val bar = LabRangeTrend.rangeBar(lab(value = "4.5"))!!
        assertEquals(0.5, bar.position, 1e-9)
        assertEquals(1.0 / 3, bar.bandStart, 1e-9)
        assertEquals(2.0 / 3, bar.bandEnd, 1e-9)
        assertFalse(bar.clipped)
        assertEquals(3.5, bar.low!!, 0.0)
        assertEquals(5.5, bar.high!!, 0.0)
    }

    @Test
    fun `the limits themselves sit on the edges of the band`() {
        assertEquals(1.0 / 3, LabRangeTrend.rangeBar(lab(value = "3.5"))!!.position, 1e-9)
        assertEquals(2.0 / 3, LabRangeTrend.rangeBar(lab(value = "5.5"))!!.position, 1e-9)
    }

    @Test
    fun `a value far outside is drawn at the edge and says so`() {
        val high = LabRangeTrend.rangeBar(lab(value = "40", status = "CRITICAL"))!!
        assertEquals(1.0, high.position, 0.0)
        assertTrue(high.clipped)
        val low = LabRangeTrend.rangeBar(lab(value = "0.1", status = "ABNORMAL_LOW"))!!
        assertEquals(0.0, low.position, 0.0)
        assertTrue(low.clipped)
    }

    @Test
    fun `a one-sided range draws a half-open bar around its limit`() {
        val upper = LabRangeTrend.rangeBar(lab(value = "2.5", range = "<= 5 mmol/L"))!!
        assertNull(upper.low)
        assertEquals(5.0, upper.high!!, 0.0)
        assertEquals(0.0, upper.bandStart, 0.0)
        assertEquals(0.5, upper.bandEnd, 0.0)
        assertEquals(0.25, upper.position, 1e-9)

        val lower = LabRangeTrend.rangeBar(lab(value = "6", range = ">= 4"))!!
        assertNull(lower.high)
        assertEquals(0.5, lower.bandStart, 0.0)
        assertEquals(1.0, lower.bandEnd, 0.0)
        assertEquals(0.75, lower.position, 1e-9)
    }

    @Test
    fun `a limit of zero still gives a scale`() {
        val bar = LabRangeTrend.rangeBar(lab(value = "0.5", range = "<= 0"))!!
        assertEquals(0.75, bar.position, 1e-9)
    }

    @Test
    fun `a word answer keeps its text range and gets no bar`() {
        assertNull(LabRangeTrend.rangeBar(lab(value = "Négatif", unit = null, range = "Négatif")))
        assertNull(LabRangeTrend.rangeBar(lab(value = "Positif", unit = null, range = "3.5 - 5.5")))
        assertNull(LabRangeTrend.rangeBar(lab(value = "<0.5")))
        assertNull(LabRangeTrend.rangeBar(lab(range = null)))
    }

    @Test
    fun `an unreleased result gets no bar`() {
        assertNull(LabRangeTrend.rangeBar(lab(released = false)))
        assertNull(LabRangeTrend.rangeBar(lab(status = "PENDING")))
    }

    @Test
    fun `a range the server did not compare the value with is text, never a scale`() {
        assertNull(LabRangeTrend.rangeBar(lab(unitMismatch = true)))
        assertNull(LabRangeTrend.rangeBar(lab(gradeUnknown = true)))
        // The range and the result each state a unit and the two differ.
        assertNull(LabRangeTrend.rangeBar(lab(unit = "mg/dL", range = "3.5 - 5.5 mmol/L")))
        // A range that states no unit is drawn against the result's.
        assertNotNull(LabRangeTrend.rangeBar(lab(range = "3.5 - 5.5")))
        assertNotNull(LabRangeTrend.rangeBar(lab(unit = "MMOL/L")))
    }

    @Test
    fun `the marker takes the server's flag and is never re-graded from its position`() {
        // 9.9 is far above the range, but the server said NORMAL (a corrected
        // range, an analyser flag): the app does not know better.
        assertEquals(LabRangeTrend.FlagTone.NORMAL, LabRangeTrend.rangeBar(lab(value = "9.9", status = "NORMAL"))!!.tone)
        // 4.5 is inside the range, and the server said CRITICAL.
        assertEquals(LabRangeTrend.FlagTone.CRITICAL, LabRangeTrend.rangeBar(lab(value = "4.5", status = "CRITICAL"))!!.tone)
        assertEquals(LabRangeTrend.FlagTone.ABNORMAL, LabRangeTrend.rangeBar(lab(value = "4.5", status = "ABNORMAL"))!!.tone)
        // A status this build cannot name is neutral, not green.
        assertEquals(LabRangeTrend.FlagTone.NONE, LabRangeTrend.rangeBar(lab(value = "4.5", status = "SOMETHING_NEW"))!!.tone)
    }

    @Test
    fun `low is blue and high is amber under either spelling of the status`() {
        fun tone(status: String) = LabRangeTrend.rangeBar(lab(value = "4.5", status = status))!!.tone
        assertEquals(LabRangeTrend.FlagTone.LOW, tone("ABNORMAL_LOW"))
        assertEquals(LabRangeTrend.FlagTone.LOW, tone("LOW"))
        assertEquals(LabRangeTrend.FlagTone.LOW, tone(" low "))
        assertEquals(LabRangeTrend.FlagTone.HIGH, tone("ABNORMAL_HIGH"))
        assertEquals(LabRangeTrend.FlagTone.HIGH, tone("HIGH"))
        // The points of a trend take the same mapping.
        val open = lab(id = "b", value = "4.0", status = "HIGH")
        val trend = LabRangeTrend.trend(open, listOf(
            open, lab(id = "a", value = "3.0", status = "LOW", collectedAt = "2026-09-15T08:00:00")
        ))!!
        assertEquals(listOf(LabRangeTrend.FlagTone.LOW, LabRangeTrend.FlagTone.HIGH), trend.points.map { it.tone })
    }

    @Test
    fun `equal values with no range get an axis centred on the value`() {
        fun flat(value: String): LabRangeTrend.Trend {
            val open = lab(id = "b", value = value, range = null)
            return LabRangeTrend.trend(open, listOf(
                open, lab(id = "a", value = value, range = null, collectedAt = "2026-09-15T08:00:00")
            ))!!
        }
        // A tenth of the value either side.
        val (min, max) = LabRangeTrend.trendAxis(flat("5.0"))
        assertEquals(4.5, min, 1e-9); assertEquals(5.5, max, 1e-9)
        // Of its size, for a negative value.
        val (negMin, negMax) = LabRangeTrend.trendAxis(flat("-20"))
        assertEquals(-22.0, negMin, 1e-9); assertEquals(-18.0, negMax, 1e-9)
        // One either side of zero.
        val (zeroMin, zeroMax) = LabRangeTrend.trendAxis(flat("0"))
        assertEquals(-1.0, zeroMin, 1e-9); assertEquals(1.0, zeroMax, 1e-9)
        // The points are strictly inside it.
        assertTrue(min < 5.0 && 5.0 < max)
    }

    @Test
    fun `the axis holds the points and the range when there is a span`() {
        val open = lab(id = "b", value = "9.0", status = "HIGH")
        val trend = LabRangeTrend.trend(open, listOf(
            open, lab(id = "a", value = "4.0", collectedAt = "2026-09-15T08:00:00")
        ))!!
        // Range 3.5 - 5.5, points 4.0 and 9.0.
        assertEquals(3.5 to 9.0, LabRangeTrend.trendAxis(trend))
    }

    // ── The trend ────────────────────────────────────────────────────────────

    private fun series(vararg rows: LabResultDto) = rows.toList()

    @Test
    fun `earlier released results of the same test and unit, oldest first, ending at the open one`() {
        val open = lab(id = "c", value = "5.0", collectedAt = "2026-11-25T08:00:00")
        val trend = LabRangeTrend.trend(open, series(
            open,
            lab(id = "b", value = "4.6", collectedAt = "2026-10-20T08:00:00"),
            lab(id = "a", value = "4.1", collectedAt = "2026-09-15T08:00:00")
        ))!!
        assertEquals(listOf("a", "b", "c"), trend.points.map { it.id })
        assertEquals(listOf(4.1, 4.6, 5.0), trend.points.map { it.value })
        assertEquals("mmol/L", trend.unit)
        assertEquals(LabRangeTrend.NumericRange(3.5, 5.5, "mmol/L"), trend.band)
    }

    @Test
    fun `fewer than two points is no trend`() {
        val open = lab(id = "only")
        assertNull(LabRangeTrend.trend(open, series(open)))
        assertNull(LabRangeTrend.trend(open, emptyList()))
        // The only other row is unreleased: still one point.
        assertNull(LabRangeTrend.trend(open, series(open, lab(id = "p", released = false, collectedAt = "2026-10-01T08:00:00"))))
    }

    @Test
    fun `another unit is never mixed onto the chart`() {
        val open = lab(id = "c", unit = "mmol/L")
        val trend = LabRangeTrend.trend(open, series(
            open,
            lab(id = "mg", unit = "mg/dL", value = "18", collectedAt = "2026-10-20T08:00:00"),
            lab(id = "none", unit = null, value = "4.4", collectedAt = "2026-10-10T08:00:00"),
            lab(id = "same", unit = " mmol/L ", value = "4.2", collectedAt = "2026-09-15T08:00:00")
        ))!!
        assertEquals(listOf("same", "c"), trend.points.map { it.id })
        // With only the other-unit rows there is no trend at all.
        assertNull(LabRangeTrend.trend(open, series(open, lab(id = "mg", unit = "mg/dL", collectedAt = "2026-10-20T08:00:00"))))
    }

    @Test
    fun `another test is left out, and a result with no test code has no trend`() {
        val open = lab(id = "c")
        assertNull(LabRangeTrend.trend(open, series(open, lab(id = "na", code = "NA", collectedAt = "2026-10-20T08:00:00"))))
        val uncoded = lab(id = "u", code = null)
        assertNull(LabRangeTrend.trend(uncoded, series(uncoded, lab(id = "v", code = null, collectedAt = "2026-10-20T08:00:00"))))
    }

    @Test
    fun `only released results with one exact number and a date are points`() {
        val open = lab(id = "c")
        val trend = LabRangeTrend.trend(open, series(
            open,
            lab(id = "pending", released = false, collectedAt = "2026-10-01T08:00:00"),
            lab(id = "censored", value = "<0.5", collectedAt = "2026-10-02T08:00:00"),
            lab(id = "word", value = "Hémolysé", collectedAt = "2026-10-03T08:00:00"),
            lab(id = "undated", collectedAt = null, resultedAt = null),
            lab(id = "ok", value = "4,4", collectedAt = "2026-10-04T08:00:00")
        ))!!
        assertEquals(listOf("ok", "c"), trend.points.map { it.id })
        assertEquals(4.4, trend.points.first().value, 0.0)
        // Shown as the laboratory recorded it.
        assertEquals("4,4", trend.points.first().result)
    }

    @Test
    fun `a result after the open one is not part of its trend`() {
        val open = lab(id = "b", collectedAt = "2026-10-20T08:00:00")
        val trend = LabRangeTrend.trend(open, series(
            lab(id = "later", collectedAt = "2026-11-25T08:00:00"),
            open,
            lab(id = "a", collectedAt = "2026-09-15T08:00:00")
        ))!!
        assertEquals(listOf("a", "b"), trend.points.map { it.id })
    }

    @Test
    fun `at most the last ten, and the open result is always the last`() {
        val open = lab(id = "open", collectedAt = "2026-12-01T08:00:00")
        val earlier = (1..14).map { lab(id = "e%02d".format(it), value = "$it", collectedAt = "2026-%02d-01T08:00:00".format(((it - 1) % 11) + 1).let { d -> if (it > 11) d.replace("2026", "2025") else d }) }
        val trend = LabRangeTrend.trend(open, earlier + open)!!
        assertEquals(LabRangeTrend.MAX_POINTS, trend.points.size)
        assertEquals("open", trend.points.last().id)
        assertEquals(trend.points.map { it.time }.sorted(), trend.points.map { it.time })
        // The nine kept are the nine latest: e03..e11 of 2026.
        assertEquals((3..11).map { "e%02d".format(it) }, trend.points.dropLast(1).map { it.id })
    }

    @Test
    fun `a row listed twice is one point`() {
        val open = lab(id = "c")
        val earlier = lab(id = "a", collectedAt = "2026-09-15T08:00:00")
        assertEquals(2, LabRangeTrend.trend(open, series(open, earlier, earlier, open))!!.points.size)
    }

    @Test
    fun `the collection date places a point, else the result date`() {
        val open = lab(id = "c", collectedAt = null, resultedAt = "2026-11-25T10:00:00")
        val trend = LabRangeTrend.trend(open, series(open, lab(id = "a", collectedAt = "2026-11-24T08:00:00", resultedAt = "2026-11-26T08:00:00")))!!
        assertEquals(listOf("a", "c"), trend.points.map { it.id })
        assertEquals("2026-11-25T10:00:00", trend.points.last().date)
    }

    @Test
    fun `a point keeps its own flag, and the band is the open result's range`() {
        val open = lab(id = "c", value = "5.0", status = "NORMAL")
        val trend = LabRangeTrend.trend(open, series(
            open, lab(id = "a", value = "6.9", status = "CRITICAL", range = "3.0 - 5.0 mmol/L", collectedAt = "2026-09-15T08:00:00")
        ))!!
        assertEquals(listOf(LabRangeTrend.FlagTone.CRITICAL, LabRangeTrend.FlagTone.NORMAL), trend.points.map { it.tone })
        assertEquals(3.5, trend.band!!.low!!, 0.0)
        // No band when the open result has no numeric range; the points stay.
        val unranged = lab(id = "c", range = "Négatif")
        assertNull(LabRangeTrend.trend(unranged, series(unranged, lab(id = "a", collectedAt = "2026-09-15T08:00:00")))!!.band)
    }

    @Test
    fun `a correction is marked on a released result only`() {
        assertTrue(lab().copy(corrected = true).isCorrection)
        assertFalse(lab(released = false).copy(corrected = true).isCorrection)
        assertFalse(lab().isCorrection)
    }
}
