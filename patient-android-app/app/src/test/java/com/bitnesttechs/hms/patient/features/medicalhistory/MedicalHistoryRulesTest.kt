package com.bitnesttechs.hms.patient.features.medicalhistory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
class MedicalHistoryRulesTest {

    private fun jwt(payload: String): String {
        val header = Base64.UrlSafe.encode("""{"alg":"RS256","typ":"JWT"}""".toByteArray()).trimEnd('=')
        val body = Base64.UrlSafe.encode(payload.toByteArray()).trimEnd('=')
        return "$header.$body.signature"
    }

    @Test
    fun jwtSubjectReadsTheSubClaimWithoutPadding() {
        val token = jwt("""{"exp":1790000000,"sub":"6f1c2b6e-1111-4c2a-9d6b-0a0a0a0a0a0a","name":"Awa"}""")
        assertEquals("6f1c2b6e-1111-4c2a-9d6b-0a0a0a0a0a0a", HistoryNotesStore.jwtSubject(token))
    }

    @Test
    fun jwtSubjectIsNullForAnythingThatIsNotAJwtWithASub() {
        assertNull(HistoryNotesStore.jwtSubject(null))
        assertNull(HistoryNotesStore.jwtSubject(""))
        assertNull(HistoryNotesStore.jwtSubject("not-a-jwt"))
        assertNull(HistoryNotesStore.jwtSubject("a.b"))
        assertNull(HistoryNotesStore.jwtSubject(jwt("""{"exp":1790000000,"name":"Awa"}""")))
        assertNull(HistoryNotesStore.jwtSubject(jwt("""{"sub":""}""")))
        assertNull(HistoryNotesStore.jwtSubject("x.%%%not-base64%%%.y"))
    }

    @Test
    fun timestampsAreConvertedToOuagadougouBeforeTheDateIsTaken() {
        // 23:30 UTC on the 21st is still the 21st in Ouagadougou (UTC+0).
        assertEquals("21/09/2026", MedicalHistoryDates.formatDateTime("2026-09-21T23:30:00+00:00"))
        // 00:30 in Paris on the 22nd (UTC+2 in September) is 22:30 on the 21st in Ouagadougou:
        // the naive first-10-characters read would have said the 22nd.
        assertEquals("21/09/2026", MedicalHistoryDates.formatDateTime("2026-09-22T00:30:00+02:00"))
    }

    @Test
    fun dateOnlyFieldsAreNeverShiftedByTheZone() {
        assertEquals("01/06/2019", MedicalHistoryDates.formatDate("2019-06-01"))
    }

    @Test
    fun absentAndUnparsableDatesFallBackAsTheWebDoes() {
        assertEquals("-", MedicalHistoryDates.formatDate(null))
        assertEquals("-", MedicalHistoryDates.formatDateTime(" "))
        assertEquals("soon", MedicalHistoryDates.formatDate("soon"))
        assertEquals("21/09/2026", MedicalHistoryDates.formatDateTime("2026-09-21"))
    }
}
