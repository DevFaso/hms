package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.models.PatientProfileDto
import com.bitnesttechs.hms.patient.core.models.PatientProfileUpdateDto
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Test

class PatientProfileFieldsTest {
    private val moshi = Moshi.Builder().build()

    @Test fun optionalEthnicitySurvivesReadingAndEditing() {
        val fixture = """{"ethnicity":"Exemple"}"""
        fun <T> verify(type: Class<T>) {
            val adapter = moshi.adapter(type)
            val encoded = adapter.toJsonValue(adapter.fromJson(fixture)) as Map<*, *>
            assertEquals("Exemple", encoded["ethnicity"])
        }
        verify(PatientProfileDto::class.java)
        verify(PatientProfileUpdateDto::class.java)
    }
}
