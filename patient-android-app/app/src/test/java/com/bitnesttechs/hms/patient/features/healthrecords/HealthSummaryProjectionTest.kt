package com.bitnesttechs.hms.patient.features.healthrecords

import com.bitnesttechs.hms.patient.core.models.HealthSummaryDto
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class HealthSummaryProjectionTest {
    @Test fun totalsAreIndependentOfThePreviewRows() {
        val adapter = Moshi.Builder().build().adapter(HealthSummaryDto::class.java)
        val summary = requireNotNull(adapter.fromJson("""{"recentLabResults":[],"currentMedications":[],"labResultTotal":121,"medicationTotal":31}"""))
        assertEquals(121L, summary.labResultCount.toLong())
        assertEquals(31L, summary.medicationCount.toLong())
    }
}
