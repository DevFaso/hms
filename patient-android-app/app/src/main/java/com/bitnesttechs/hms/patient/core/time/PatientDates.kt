package com.bitnesttechs.hms.patient.core.time

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Every date and time a patient reads in the app (r95-m item 2): `dd/MM/yyyy`
 * and `HH:mm` on a 24-hour clock, in Africa/Ouagadougou, whatever the phone's
 * language, region or time zone. The screens used to print the wire string
 * cut at ten characters ("2026-11-25") or a device-locale style that changed
 * from one screen to the next.
 *
 * The backend writes its timestamps as a wall time with no offset, in UTC, and
 * Ouagadougou is UTC all year, so such a value is printed as it is. A value
 * that carries an offset is moved into [ZONE] first. A date with no time
 * ("2026-11-25") is a calendar day and is never shifted.
 *
 * Screens call this and nothing else to print a date:
 * `PatientDateFormatGuardTest` refuses a new `take(10)` or locale date style.
 */
object PatientDates {

    val ZONE: ZoneId = ZoneId.of("Africa/Ouagadougou")

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /** The moment the text names, as a wall time in [ZONE]; null when it names none. */
    fun parse(raw: String?): LocalDateTime? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { LocalDateTime.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).atZoneSameInstant(ZONE).toLocalDateTime() }.getOrNull()
            ?: runCatching { LocalDate.parse(value).atStartOfDay() }.getOrNull()
    }

    /** True for a calendar day with no time of day ("2026-11-25"). */
    private fun isDateOnly(raw: String?): Boolean =
        raw?.trim()?.let { runCatching { LocalDate.parse(it) }.isSuccess } == true

    fun dateOf(value: LocalDate): String = DATE.format(value)

    fun dateOf(value: LocalDateTime): String = DATE.format(value)

    fun timeOf(value: LocalDateTime): String = TIME.format(value)

    fun timeOf(value: LocalTime): String = TIME.format(value)

    fun dateTimeOf(value: LocalDateTime): String = "${DATE.format(value)} ${TIME.format(value)}"

    /** `25/11/2026`; null when there is no usable date, so a caller can leave the line out. */
    fun dateOrNull(raw: String?): String? = parse(raw)?.let { dateOf(it) }

    /** `25/11/2026 14:05`, or the date alone for a value that has no time of day. */
    fun dateTimeOrNull(raw: String?): String? {
        val moment = parse(raw) ?: return null
        return if (isDateOnly(raw)) dateOf(moment) else dateTimeOf(moment)
    }

    /**
     * `25/11/2026`. An absent value is the empty string; a value that is not a
     * date is shown as written rather than dropped (a free-text date on an
     * old record still says something).
     */
    fun date(raw: String?): String = dateOrNull(raw) ?: raw?.trim().orEmpty()

    /** `25/11/2026 14:05`, with the same fallbacks as [date]. */
    fun dateTime(raw: String?): String = dateTimeOrNull(raw) ?: raw?.trim().orEmpty()

    /** `14:05` from a time of day ("14:05:00") or a full timestamp; the text as written otherwise. */
    fun time(raw: String?): String {
        val value = raw?.trim().orEmpty()
        runCatching { LocalTime.parse(value) }.getOrNull()?.let { return timeOf(it) }
        return parse(value)?.let { timeOf(it) } ?: value
    }

    /** Now, in [ZONE]: "today" is the day in Ouagadougou, not the phone's. */
    fun now(): LocalDateTime = LocalDateTime.now(ZONE)
}
