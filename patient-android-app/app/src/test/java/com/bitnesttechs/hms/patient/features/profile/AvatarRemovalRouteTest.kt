package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.network.ApiService
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.DELETE

class AvatarRemovalRouteTest {
    @Test fun profilePhotoCanBeRemovedWithTheAuthenticatedAccountRoute() {
        assertTrue("The account avatar requires DELETE files/profile-image",
            ApiService::class.java.methods.any { it.getAnnotation(DELETE::class.java)?.value == "files/profile-image" })
    }
}
