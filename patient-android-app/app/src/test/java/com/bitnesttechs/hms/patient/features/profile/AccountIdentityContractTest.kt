package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.network.ApiService
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.PUT

class AccountIdentityContractTest {
    @Test fun profilesCanReadAndWriteTheSignedInUserAccount() {
        val methods = ApiService::class.java.methods
        assertTrue("Missing account GET", methods.any { it.getAnnotation(GET::class.java)?.value == "users/{userId}" })
        assertTrue("Missing account PUT", methods.any { it.getAnnotation(PUT::class.java)?.value == "users/{userId}" })
    }
}
