package com.bitnesttechs.hms.patient.core.locale

import com.bitnesttechs.hms.patient.StringsXml
import com.bitnesttechs.hms.patient.core.models.VitalSignDto
import com.bitnesttechs.hms.patient.core.network.AppText
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.Assert.assertEquals
import org.junit.Test

class VitalReadingLanguageTest {
    @Test
    fun `respiratory reading uses the selected resource and preserves the count`() {
        val vital = VitalSignDto(respiratoryRateBpm = 18)
        mockkObject(AppText)
        try {
            for ((folder, expected) in mapOf(
                "values" to "18 breaths/min",
                "values-fr" to "18 respirations/min",
                "values-es" to "18 respiraciones/min"
            )) {
                val strings = StringsXml.read(folder)
                every { AppText.get(any(), 18) } answers {
                    val resource = com.bitnesttechs.hms.patient.R.string::class.java
                        .fields.first { it.getInt(null) == firstArg<Int>() }.name
                    strings.getValue(resource).format(18)
                }
                assertEquals(expected, vital.respiratoryRateDisplay)
            }
        } finally {
            unmockkObject(AppText)
        }
    }
}
