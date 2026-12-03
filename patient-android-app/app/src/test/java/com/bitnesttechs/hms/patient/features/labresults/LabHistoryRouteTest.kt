package com.bitnesttechs.hms.patient.features.labresults

import com.bitnesttechs.hms.patient.core.network.ApiService
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.Query

class LabHistoryRouteTest {
    private fun pageParameters(path: String): Set<String> {
        val route = ApiService::class.java.methods.single { it.getAnnotation(GET::class.java)?.value == path }
        return route.parameterAnnotations.flatten().filterIsInstance<Query>().map { it.value }.toSet()
    }

    @Test fun ownHistoryCanRequestOlderReleasedResults() {
        assertEquals(setOf("limit", "offset"), pageParameters("me/patient/lab-results"))
    }

    @Test fun proxyHistoryCanRequestOlderResultsOnItsOwnScopedRoute() {
        assertEquals(setOf("limit", "offset"), pageParameters("me/patient/proxy-access/{patientId}/lab-results"))
    }
}
