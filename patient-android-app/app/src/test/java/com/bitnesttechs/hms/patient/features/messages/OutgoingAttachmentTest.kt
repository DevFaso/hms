package com.bitnesttechs.hms.patient.features.messages

import com.bitnesttechs.hms.patient.core.models.SendChatMessageRequest
import com.squareup.moshi.Moshi
import com.bitnesttechs.hms.patient.core.auth.TokenStorage
import com.bitnesttechs.hms.patient.core.models.UploadedChatAttachment
import com.bitnesttechs.hms.patient.core.network.ApiService
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OutgoingAttachmentTest {
    @org.junit.Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @org.junit.After fun tearDown() = Dispatchers.resetMain()

    @Test fun refusedUploadCannotProduceAnAttachmentOnlyMessage() = runTest {
        val api = mockk<ApiService>()
        val tokens = mockk<TokenStorage> { every { userId } returns "patient" }
        coEvery { api.getChatHistory(any(), any(), any(), any()) } returns Response.success(emptyList())
        coEvery { api.markChatRead(any(), any()) } returns Response.success(204, Unit)
        coEvery { api.uploadChatAttachment(any(), any(), null) } returns Response.error(403, "{}".toResponseBody())
        val vm = MessageThreadViewModel(api, tokens, mockk(relaxed = true))
        vm.loadThread("clinician")
        vm.attach("PHOTO", null, UnconfinedTestDispatcher(testScheduler)) {
            MultipartBody.Part.createFormData("file", "fixture.jpg", "fixture".toRequestBody())
        }
        vm.sendMessage("")
        assertEquals(true, vm.sendFailed.value)
        assertEquals(emptyList<UploadedChatAttachment>(), vm.pending.value)
        coVerify(exactly = 0) { api.sendChatMessage(any()) }
    }

    @Test fun requestCarriesTheUploadedDescriptorWithItsRecipient() {
        val adapter = Moshi.Builder().build().adapter(SendChatMessageRequest::class.java)
        val fields = mapOf("recipientId" to "clinician", "content" to "",
            "attachments" to listOf(mapOf("storageKey" to "/uploads/chat-attachments/fixture.jpg", "kind" to "PHOTO")))
        assertEquals(fields, adapter.toJsonValue(adapter.fromJsonValue(fields)))
    }
}
