package com.bitnesttechs.hms.patient.features.labresults

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.LabRangeTrend
import com.bitnesttechs.hms.patient.core.models.LabResultDto
import com.bitnesttechs.hms.patient.core.models.StatusTone
import com.bitnesttechs.hms.patient.core.time.PatientDates
import com.bitnesttechs.hms.patient.features.dashboard.StatusBadge
import com.bitnesttechs.hms.patient.ui.theme.StatusLowFill
import com.bitnesttechs.hms.patient.ui.theme.StatusLowOnDark
import com.bitnesttechs.hms.patient.ui.theme.StatusLowOnLight
import com.bitnesttechs.hms.patient.ui.theme.SuccessGreen
import com.bitnesttechs.hms.patient.ui.theme.badgeFill
import com.bitnesttechs.hms.patient.ui.theme.onBadge
import java.math.BigDecimal

/** A limit as the server wrote it: `12`, `15.5`, never `12.0` or `1.2E1`. */
internal fun labNumber(value: Double): String =
    BigDecimal.valueOf(value).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()

/**
 * r95-m item 6: where a released numeric result sits against its reference
 * range. The marker takes the colour of the flag the row already has; the
 * flag is also written beside the value, so the colour is never the only
 * signal. Draws nothing when the result has no exact number or no numeric
 * range ([LabRangeTrend.rangeBar] is null): the text range above stays.
 *
 * A light Compose Canvas, no chart library.
 */
@Composable
internal fun LabRangeBar(lab: LabResultDto) {
    val bar = LabRangeTrend.rangeBar(lab) ?: return
    val toneFill = bar.tone.fill()
    val toneContent = bar.tone.content()
    val track = MaterialTheme.colorScheme.outlineVariant
    val band = SuccessGreen.copy(alpha = 0.35f)
    val boundStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val statusText = stringResource(lab.statusLabelRes)
    val description = listOfNotNull(
        stringResource(R.string.lab_value) + " " + lab.valueWithUnit.orEmpty(),
        statusText,
        lab.displayReferenceRange?.let { stringResource(R.string.reference_range) + " " + it }
    ).joinToString(", ")

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(lab.valueWithUnit.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            StatusBadge(text = statusText, color = toneFill, contentColor = toneContent)
        }
        Canvas(
            Modifier.fillMaxWidth().height(40.dp).clearAndSetSemantics { contentDescription = description }
        ) {
            val trackHeight = 8.dp.toPx()
            val top = 6.dp.toPx()
            val radius = CornerRadius(trackHeight / 2)
            drawRoundRect(track, Offset(0f, top), Size(size.width, trackHeight), radius)
            // The in-range part. A half-open range runs to the edge of the
            // track and keeps a square end there: it has no limit on that side.
            val bandLeft = (bar.bandStart * size.width).toFloat()
            val bandRight = (bar.bandEnd * size.width).toFloat()
            drawRect(band, Offset(bandLeft, top), Size(bandRight - bandLeft, trackHeight))
            // The limits, ticked and written under the track.
            listOfNotNull(bar.low?.let { it to bandLeft }, bar.high?.let { it to bandRight }).forEach { (limit, x) ->
                drawLine(boundStyle.color, Offset(x, top - 2.dp.toPx()), Offset(x, top + trackHeight + 2.dp.toPx()), 1.dp.toPx())
                val label = measurer.measure(labNumber(limit), boundStyle)
                val left = (x - label.size.width / 2f).coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
                drawText(label, topLeft = Offset(left, top + trackHeight + 4.dp.toPx()))
            }
            // The value: a filled dot ringed in the surface colour so it reads on the band.
            val x = (bar.position * size.width).toFloat().coerceIn(7.dp.toPx(), size.width - 7.dp.toPx())
            val centre = Offset(x, top + trackHeight / 2)
            drawCircle(Color.White, 7.dp.toPx(), centre)
            drawCircle(toneContent, 5.5.dp.toPx(), centre)
        }
        if (bar.clipped) {
            Text(stringResource(R.string.lab_range_outside_scale), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * r95-m item 6: the patient's earlier results of the same test, in the same
 * unit, up to the open one (the series comes from [LabRangeTrend.trend]).
 * Points are spaced evenly, oldest on the left, each with its value and its
 * date; the open result's reference range is shaded behind them. The same
 * values are listed as text under the chart, for TalkBack and a small screen:
 * the chart itself is one described image.
 */
@Composable
internal fun LabTrendChart(trend: LabRangeTrend.Trend) {
    val count = trend.points.size
    val lineColor = MaterialTheme.colorScheme.onSurfaceVariant
    val band = SuccessGreen.copy(alpha = 0.22f)
    val surface = MaterialTheme.colorScheme.surface
    val valueStyle = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    val dateStyle = TextStyle(fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val pointColors = trend.points.map { it.tone.content() }
    val measurer = rememberTextMeasurer()
    val chartLabel = stringResource(R.string.lab_trend_chart_label, count)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.lab_trend_title), style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        Text(
            listOfNotNull(stringResource(R.string.lab_trend_caption, count), trend.unit.takeIf { it.isNotEmpty() })
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Canvas(Modifier.fillMaxWidth().height(150.dp).clearAndSetSemantics { contentDescription = chartLabel }) {
            val left = 14.dp.toPx()
            val right = size.width - 14.dp.toPx()
            val top = 20.dp.toPx()
            val bottom = size.height - 30.dp.toPx()
            // The scale holds every point and, when there is one, the range.
            var (min, max) = LabRangeTrend.trendAxis(trend)
            val pad = (max - min) * 0.12
            min -= pad; max += pad
            fun y(value: Double): Float = (bottom - (value - min) / (max - min) * (bottom - top)).toFloat()
            fun x(index: Int): Float = if (count == 1) (left + right) / 2 else left + (right - left) * index / (count - 1)

            trend.band?.let { range ->
                // A missing limit leaves the band open to that edge of the plot.
                val bandTop = range.high?.let { y(it) } ?: top
                val bandBottom = range.low?.let { y(it) } ?: bottom
                drawRect(band, Offset(left - 8.dp.toPx(), bandTop), Size(right - left + 16.dp.toPx(), bandBottom - bandTop))
            }
            val path = Path()
            trend.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(i), y(p.value)) else path.lineTo(x(i), y(p.value)) }
            drawPath(path, lineColor, style = Stroke(1.5.dp.toPx()))
            trend.points.forEachIndexed { i, p ->
                val centre = Offset(x(i), y(p.value))
                drawCircle(surface, 5.5.dp.toPx(), centre)
                drawCircle(pointColors[i], 4.dp.toPx(), centre)
                val value = measurer.measure(p.result, valueStyle)
                drawText(value, topLeft = Offset(
                    (centre.x - value.size.width / 2f).coerceIn(0f, (size.width - value.size.width).coerceAtLeast(0f)),
                    (centre.y - 8.dp.toPx() - value.size.height).coerceAtLeast(0f)))
                // Day and month under each point, on two rows so ten of them
                // do not run into each other; the list below has the year.
                val date = measurer.measure(PatientDates.parse(p.date)?.let { shortDay(it) }.orEmpty(), dateStyle)
                drawText(date, topLeft = Offset(
                    (centre.x - date.size.width / 2f).coerceIn(0f, (size.width - date.size.width).coerceAtLeast(0f)),
                    bottom + 6.dp.toPx() + if (i % 2 == 1) date.size.height.toFloat() else 0f))
            }
        }
        if (trend.band != null) {
            Text(stringResource(R.string.lab_trend_band_note), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(stringResource(R.string.lab_trend_values), style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        trend.points.forEach { p ->
            // One line a point, read as one phrase: date, value with unit, flag.
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(PatientDates.dateTime(p.date), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(listOf(p.result, trend.unit).filter { it.isNotEmpty() }.joinToString(" "),
                    style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                if (p.lab.isCorrection) LabCorrectedMark()
                Box { StatusBadge(text = stringResource(p.lab.statusLabelRes), color = p.tone.fill(), contentColor = p.tone.content()) }
            }
        }
    }
}

/** The laboratory corrected this result after releasing it: said in a word wherever the value is shown. */
@Composable
internal fun LabCorrectedMark() {
    Text(stringResource(R.string.lab_corrected), style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** `25/11`: the day and the month of the app's one date format. */
private fun shortDay(moment: java.time.LocalDateTime): String = PatientDates.dateOf(moment).take(5)

/** The status-tone a flag shares its colours with; LOW has its own blue. */
private fun LabRangeTrend.FlagTone.statusTone(): StatusTone = when (this) {
    LabRangeTrend.FlagTone.NORMAL -> StatusTone.POSITIVE
    LabRangeTrend.FlagTone.LOW, LabRangeTrend.FlagTone.HIGH, LabRangeTrend.FlagTone.ABNORMAL -> StatusTone.ATTENTION
    LabRangeTrend.FlagTone.CRITICAL -> StatusTone.NEGATIVE
    LabRangeTrend.FlagTone.NONE -> StatusTone.NEUTRAL
}

/** Low is blue, high and abnormal amber, critical red, normal green, ungraded grey. */
@Composable
private fun LabRangeTrend.FlagTone.fill(): Color =
    if (this == LabRangeTrend.FlagTone.LOW) StatusLowFill else statusTone().badgeFill()

@Composable
private fun LabRangeTrend.FlagTone.content(): Color = when {
    this != LabRangeTrend.FlagTone.LOW -> statusTone().onBadge()
    isSystemInDarkTheme() -> StatusLowOnDark
    else -> StatusLowOnLight
}
