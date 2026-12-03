package com.bitnesttechs.hms.patient.features.documents

import com.bitnesttechs.hms.patient.core.models.DocumentDto
import com.bitnesttechs.hms.patient.core.network.ApiResponse
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.network.PageDto
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentHistoryTest {
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun filterRequestsIssuedCertificatesAcrossPages() = runTest {
        val api = mockk<ApiService>()
        fun page(id: String, n: Int) = Response.success(ApiResponse(success = true, data = PageDto(
            content = listOf(DocumentDto(id = id)), number = n, totalPages = 2, last = n == 1)))
        coEvery { api.getDocuments(page = 0) } returns Response.success(ApiResponse(success = true, data = PageDto()))
        coEvery { api.getDocuments(page = 0, documentType = "MEDICAL_CERTIFICATE") } returns page("first", 0)
        coEvery { api.getDocuments(page = 1, documentType = "MEDICAL_CERTIFICATE") } returns page("older", 1)
        val vm = DocumentsViewModel(api, mockk(), this, DocumentRequestTracker())
        vm.selectFilter("MEDICAL_CERTIFICATE")
        assertEquals(listOf("first", "older"), vm.documents.value.map { it.id })
        assertFalse("MEDICAL_CERTIFICATE" in DocumentsViewModel.DOCUMENT_TYPES)
        vm.selectFilter(null)
        assertTrue(vm.documents.value.isEmpty())
        assertNull(vm.loadError.value)
    }

    @Test fun olderDocumentIsAccessibleAndFailedSecondPageIsRetryable() = runTest {
        val api = mockk<ApiService>()
        val first = (0 until 50).map { DocumentDto(id = "fixture-$it") }
        fun result(rows: List<DocumentDto>, n: Int) = Response.success(ApiResponse(success = true,
            data = PageDto(content = rows, number = n, size = 50, totalElements = 51, totalPages = 2, last = n == 1)))
        coEvery { api.getDocuments(page = 0) } returns result(first, 0)
        coEvery { api.getDocuments(page = 1) } returns result(listOf(DocumentDto(id = "older")), 1)
        val vm = DocumentsViewModel(api, mockk(), this, DocumentRequestTracker())
        assertEquals(51, vm.documents.value.size)
        assertEquals("older", vm.documents.value.last().id)
        coEvery { api.getDocuments(page = 1) } throws java.io.IOException("fixture")
        vm.load()
        assertNotNull(vm.loadError.value)
        assertTrue(vm.documents.value.isEmpty())
        coEvery { api.getDocuments(page = 1) } returns result(listOf(DocumentDto(id = "older")), 1)
        vm.load()
        assertNull(vm.loadError.value)
        assertEquals(51, vm.documents.value.size)
    }
}
