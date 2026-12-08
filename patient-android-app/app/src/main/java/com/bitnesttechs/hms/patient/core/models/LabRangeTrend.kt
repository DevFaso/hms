package com.bitnesttechs.hms.patient.core.models

import com.bitnesttechs.hms.patient.core.time.PatientDates
import java.time.LocalDateTime
import kotlin.math.abs

/**
 * The reference-range bar and the trend of a patient's lab result (r95-m
 * item 6). The rule is the web portal's, line for line
 * (`hospital-portal/.../my-lab-results/lab-range-trend.ts`); the iOS app
 * follows the same text. Change one and the other two change with it.
 *
 * Nothing here grades a value. The colour of a marker or a point is the tone
 * the row already has ([LabResultDto.tone], read from the server's `status`),
 * never where the value falls against the limits.
 */
object LabRangeTrend {

    /** The most points one trend shows: the selected result and the nine before it. */
    const val MAX_POINTS = 10

    private const val NUMBER = """[-+]?\d+(?:[.,]\d+)?"""
    private val EXACT_NUMBER = Regex("^$NUMBER$")

    /** `12 - 15.5 g/dL`: the server writes the two limits with a spaced hyphen. */
    private val TWO_SIDED = Regex("""^($NUMBER)\s+[-–]\s+($NUMBER)(?:\s+(\S.*))?$""")

    /** `<= 5 mmol/L`, `>= 4`, and the forms a hospital may have typed: `< 5`, `≥ 4`. */
    private val ONE_SIDED = Regex("""^(<=|>=|<|>|≤|≥)\s*($NUMBER)(?:\s+(\S.*))?$""")

    private fun toNumber(text: String): Double = text.replace(',', '.').toDouble()

    /**
     * One exact number, with a dot or a comma as its decimal mark. A
     * comparator (`<0.5`), a word (`Négatif`), a ratio (`1/64`) or grouped
     * digits are not one: nothing is plotted from a value that had to be
     * interpreted.
     */
    fun exactNumber(value: String?): Double? {
        val raw = value?.trim().orEmpty()
        return if (EXACT_NUMBER.matches(raw)) toNumber(raw) else null
    }

    /** A numeric reference range: both limits, or only one (a half-open range). */
    data class NumericRange(
        val low: Double?,
        val high: Double?,
        /** The unit written after the limits, or "" when the range states none. */
        val unit: String
    )

    /**
     * The limits written in the server's reference text, or null when the
     * text is not a numeric range (an expected answer such as « Négatif », or
     * nothing).
     */
    fun parseReferenceRange(text: String?): NumericRange? {
        val raw = text?.trim().orEmpty()
        TWO_SIDED.matchEntire(raw)?.let { both ->
            val low = toNumber(both.groupValues[1])
            val high = toNumber(both.groupValues[2])
            return if (high > low) NumericRange(low, high, both.groupValues[3].trim()) else null
        }
        val one = ONE_SIDED.matchEntire(raw) ?: return null
        val bound = toNumber(one.groupValues[2])
        val unit = one.groupValues[3].trim()
        val sign = one.groupValues[1]
        return if (sign.startsWith("<") || sign == "≤") NumericRange(null, bound, unit)
        else NumericRange(bound, null, unit)
    }

    /**
     * The numeric range a released result can be drawn against: the one the
     * server sent, unless the server says the value was not compared with it
     * (`unitMismatch`, `gradeUnknown`), or the range and the result each
     * state a unit and the two differ.
     */
    fun comparableRange(lab: LabResultDto): NumericRange? {
        if (lab.isPending || lab.rangeNotComparable) return null
        val range = parseReferenceRange(lab.referenceRange) ?: return null
        val unit = lab.unit?.trim().orEmpty()
        if (range.unit.isNotEmpty() && unit.isNotEmpty() && !range.unit.equals(unit, ignoreCase = true)) return null
        return range
    }

    /**
     * How a marker or a point is coloured: the server's flag, never the
     * position. LOW reads blue and HIGH amber, under either spelling of the
     * status (ABNORMAL_LOW or LOW, ABNORMAL_HIGH or HIGH).
     */
    enum class FlagTone { NORMAL, LOW, HIGH, ABNORMAL, CRITICAL, NONE }

    /** The tone of a status; anything that is not a grade is [FlagTone.NONE]. */
    fun flagTone(status: String?): FlagTone = when (status?.trim()?.uppercase()) {
        "NORMAL" -> FlagTone.NORMAL
        "ABNORMAL_LOW", "LOW" -> FlagTone.LOW
        "ABNORMAL_HIGH", "HIGH" -> FlagTone.HIGH
        "ABNORMAL" -> FlagTone.ABNORMAL
        "CRITICAL" -> FlagTone.CRITICAL
        else -> FlagTone.NONE
    }

    /** A pending row, or a NORMAL nothing graded, is neutral whatever its status says. */
    fun flagTone(lab: LabResultDto): FlagTone =
        if (lab.isPending || (lab.isNormal && !lab.isGradedNormal)) FlagTone.NONE else flagTone(lab.status)

    data class RangeBar(
        val low: Double?,
        val high: Double?,
        /** Where the value sits on the track, 0 (left edge) to 1 (right edge). */
        val position: Double,
        /** The shaded in-range part of the track, as fractions of its width. */
        val bandStart: Double,
        val bandEnd: Double,
        /** The value is beyond the track: the marker sits at the edge. */
        val clipped: Boolean,
        val tone: FlagTone
    )

    /**
     * The bar of a released result with one exact number and a numeric range,
     * else null (the text range stays, no bar).
     *
     * Two limits: the track is three equal thirds, one range-width below the
     * low limit, the range, one range-width above the high limit; the range is
     * the middle third. One limit: the limit is the centre of the track and
     * half the track is the size of the limit (1 when the limit is 0); the
     * in-range half is shaded and stays open at its outer end.
     */
    fun rangeBar(lab: LabResultDto): RangeBar? {
        val value = exactNumber(lab.value) ?: return null
        val range = comparableRange(lab) ?: return null
        val low = range.low
        val high = range.high
        val raw: Double
        val bandStart: Double
        val bandEnd: Double
        if (low != null && high != null) {
            raw = ((value - low) / (high - low) + 1) / 3
            bandStart = 1.0 / 3
            bandEnd = 2.0 / 3
        } else {
            val bound = low ?: high ?: return null
            val half = abs(bound).takeIf { it != 0.0 } ?: 1.0
            raw = 0.5 + (value - bound) / (2 * half)
            bandStart = if (high == null) 0.5 else 0.0
            bandEnd = if (high == null) 1.0 else 0.5
        }
        if (raw.isNaN() || raw.isInfinite()) return null
        return RangeBar(
            low = low, high = high,
            position = raw.coerceIn(0.0, 1.0),
            bandStart = bandStart, bandEnd = bandEnd,
            clipped = raw < 0 || raw > 1,
            tone = flagTone(lab)
        )
    }

    data class TrendPoint(
        val id: String,
        val value: Double,
        /** The value as the laboratory recorded it, for display. */
        val result: String,
        /** The date the point is placed and labelled with, as the server sent it. */
        val date: String,
        val time: LocalDateTime,
        /** The row the point came from: its label and tone are the list's own. */
        val lab: LabResultDto
    ) {
        val tone: FlagTone get() = flagTone(lab)
    }

    data class Trend(
        /** Oldest first; the selected result is the last one. */
        val points: List<TrendPoint>,
        val unit: String,
        /** The selected result's own range, shaded behind the points; null when it has none. */
        val band: NumericRange?
    )

    /** The date a result is placed with: when it was collected, else when it was resulted. */
    private fun trendDate(lab: LabResultDto): String =
        lab.collectedAt?.takeIf { it.isNotBlank() } ?: lab.resultedAt?.takeIf { it.isNotBlank() } ?: ""

    private fun trendPoint(lab: LabResultDto): TrendPoint? {
        if (lab.isPending) return null
        val value = exactNumber(lab.value) ?: return null
        val date = trendDate(lab)
        val time = PatientDates.parse(date) ?: return null
        return TrendPoint(lab.id, value, lab.value?.trim().orEmpty(), date, time, lab)
    }

    /**
     * The trend that ends at [selected]: the patient's released results with
     * the same test code and the same unit, each one exact number with a
     * date, dated at or before the selected one; oldest first, the last ten.
     * Null when the selected result cannot be a point itself, has no test
     * code, or fewer than two points remain.
     *
     * [visible] is every result the patient can see (all pages). A result in
     * another unit is left out: two units are never drawn on one chart.
     */
    fun trend(selected: LabResultDto, visible: List<LabResultDto>): Trend? {
        val code = selected.testCode?.trim().orEmpty()
        val last = trendPoint(selected) ?: return null
        if (code.isEmpty()) return null
        val unit = selected.unit?.trim().orEmpty()
        val seen = hashSetOf(selected.id)
        val earlier = mutableListOf<TrendPoint>()
        for (row in visible) {
            if (row.id in seen || row.testCode?.trim().orEmpty() != code || row.unit?.trim().orEmpty() != unit) continue
            seen += row.id
            val point = trendPoint(row) ?: continue
            if (!point.time.isAfter(last.time)) earlier += point
        }
        earlier.sortWith(compareBy<TrendPoint> { it.time }.thenBy { it.id })
        val points = (earlier + last).takeLast(MAX_POINTS)
        if (points.size < 2) return null
        return Trend(points, unit, comparableRange(selected))
    }

    /**
     * The value axis of a trend: it holds every point and the limits of the
     * shaded range. When that leaves no span (every value equal and no range
     * to compare with) the axis is centred on the value, a tenth of it either
     * side (1 when the value is 0), so the points stay on the chart.
     */
    fun trendAxis(trend: Trend): Pair<Double, Double> {
        val values = trend.points.map { it.value } + listOfNotNull(trend.band?.low, trend.band?.high)
        var min = values.min()
        var max = values.max()
        if (!(max > min)) {
            val pad = abs(min) * 0.1
            val margin = if (pad > 0.0) pad else 1.0
            max = min + margin
            min -= margin
        }
        return min to max
    }
}
