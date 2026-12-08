package com.bitnesttechs.hms.patient.features.medicalhistory

import com.bitnesttechs.hms.patient.core.time.PatientDates

/**
 * Date rendering for the history screen, kept free of Compose so it can be
 * tested. A timestamp is moved to Ouagadougou before its date is printed, so
 * a diagnosis stamped late at night in another zone does not shift a day.
 * The format itself is the app's one patient format ([PatientDates]).
 */
object MedicalHistoryDates {
    private const val ABSENT = "-"

    /** A date-only field ("2026-09-21") as `21/09/2026`; "-" when absent, the raw text when it does not parse. */
    fun formatDate(iso: String?): String {
        if (iso.isNullOrBlank()) return ABSENT
        return PatientDates.date(iso)
    }

    /**
     * A timestamp, with or without an offset, as the date it falls on in
     * Ouagadougou; "-" when absent, the raw text when it does not parse.
     */
    fun formatDateTime(iso: String?): String = formatDate(iso)
}
