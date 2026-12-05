package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PatientProfileInsuranceTest {
    @Test
    fun profileDiscardsRetiredInsuranceFields() {
        val moshi = Moshi.Builder().build()
        val adapter = moshi.adapter(PatientProfileDto::class.java)
        val profile = requireNotNull(adapter.fromJson(
            """{"firstName":"Camille","insuranceProvider":"Fictif","insurancePolicyNumber":"TEST"}"""
        ))
        val fields = requireNotNull(moshi.adapter(Map::class.java).fromJson(adapter.toJson(profile)))
        assertEquals("Camille", fields["firstName"])
        assertFalse(fields.containsKey("insuranceProvider"))
        assertFalse(fields.containsKey("insurancePolicyNumber"))
    }
}
