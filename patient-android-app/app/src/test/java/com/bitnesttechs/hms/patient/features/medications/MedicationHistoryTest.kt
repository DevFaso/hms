package com.bitnesttechs.hms.patient.features.medications

import com.bitnesttechs.hms.patient.core.models.*
import com.bitnesttechs.hms.patient.core.network.*
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

class MedicationHistoryTest {
    @Test fun readsAllMedicationAndRefillPages() = runBlocking {
        val api = mockk<ApiService>()
        for (index in 0..1) {
            val ids = if (index == 0) (1..50) else (51..51)
            coEvery { api.medicationPage(index, 50) } returns Response.success(ApiResponse(data =
                PageDto(content = ids.map { MedicationDto(id = it.toString()) }, totalPages = 2, number = index)))
            coEvery { api.getRefills(index, 50, "createdAt,desc") } returns Response.success(ApiResponse(data =
                PageDto(content = ids.map { RefillDto(id = it.toString()) }, totalPages = 2, number = index)))
        }
        assertEquals((1..51).map(Int::toString), medicationHistory(api).map { it.id })
        assertEquals((1..51).map(Int::toString), refillHistory(api).map { it.id })
    }
}
