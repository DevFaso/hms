package com.bitnesttechs.hms.patient.core.network

import com.bitnesttechs.hms.patient.core.models.*
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

interface ApiService {
    @GET("auth/me/login-preferences")
    suspend fun loginPreferences(): LoginPreferences

    @PUT("auth/me/login-preferences")
    suspend fun saveLoginPreferences(@Body choice: LoginChoicesUpdate): LoginPreferences

    @POST("auth/me/login-preferences/verify-phone")
    suspend fun requestLoginPhoneVerification(@Body empty: Map<String, String>): AccountPhone

    @POST("auth/me/login-preferences/verify-phone/confirm")
    suspend fun confirmLoginPhoneVerification(@Body confirmation: Map<String, String>)

    @POST("auth/me/change-email/verify-current/confirm")
    suspend fun confirmCurrentEmail(@Body fields: Map<String, String>): Response<okhttp3.ResponseBody>

    @POST("auth/me/change-email/verify-current")
    suspend fun verifyCurrentEmail(@Body fields: Map<String, String>): Response<AccountEmailDispatch>

    @GET("auth/credentials/me")
    suspend fun credentialHealth(): CredentialHealth

    @PUT("auth/credentials/recovery")
    suspend fun saveRecoveryContacts(@Body contacts: List<RecoveryContactInput>): List<RecoveryContact>

    @POST("auth/credentials/recovery/{id}/send-code")
    suspend fun sendRecoveryCode(@Path("id") id: String, @Body confirmed: Map<String, String>)

    @POST("auth/credentials/recovery/{id}/verify")
    suspend fun verifyRecoveryCode(@Path("id") id: String, @Body code: Map<String, String>): RecoveryContact

    @GET("me/patient/account-phone")
    suspend fun getOwnAccountPhone(): Response<AccountPhone>

    @PUT("me/patient/account-phone")
    suspend fun updateOwnAccountPhone(@Body phone: AccountPhone): Response<AccountPhone>

    @GET("me/patient/proxy-access/{patientId}/imaging")
    suspend fun proxyImagingStudies(@Path("patientId") patientId: String): Response<ApiResponse<List<PatientImagingStudy>>>

    @Streaming
    @GET("me/patient/proxy-access/{patientId}/imaging/images/{id}/content")
    suspend fun proxyImagingContent(@Path("patientId") patientId: String, @Path("id") id: String): Response<ResponseBody>

    @GET("me/patient/imaging")
    suspend fun imagingStudies(): Response<ApiResponse<List<PatientImagingStudy>>>

    @Streaming
    @GET("me/patient/imaging/images/{id}/content")
    suspend fun imagingContent(@Path("id") id: String): Response<ResponseBody>

    @GET("me/patient/roi-requests/{requestId}/record.pdf")
    suspend fun approvedRecordCopy(@Path("requestId") requestId: String): Response<ResponseBody>

    @GET("me/patient/roi-requests")
    suspend fun recordRequests(): Response<List<RecordRequestDto>>

    @POST("me/patient/roi-requests")
    suspend fun submitRecordRequest(@Body request: NewRecordRequest): Response<RecordRequestDto>

    @GET("me/patient/prescriptions/{id}/printed-copy")
    suspend fun printedPrescription(@Path("id") id: String): Response<ResponseBody>

    @GET("audit-logs/user/{userId}")
    suspend fun ownActivity(
        @Path("userId") userId: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<PageDto<AccountActivityDto>>

    @GET("auth/mfa/status")
    suspend fun authenticatorStatus(): AuthenticatorStatus

    @POST("auth/mfa/enroll")
    suspend fun enrollAuthenticator(@Header("X-Mfa-Token") proof: String?): AuthenticatorEnrollment

    @POST("auth/mfa/verify-enrollment")
    suspend fun confirmAuthenticator(@Body request: Map<String, String>)

    @DELETE("auth/mfa")
    suspend fun removeAuthenticator(@Header("X-Mfa-Token") proof: String)

    @GET("users/{userId}")
    suspend fun getAccountIdentity(@Path("userId") userId: String): Response<AccountIdentityDto>

    @PUT("users/{userId}")
    suspend fun updateAccountNames(
        @Path("userId") userId: String, @Body names: AccountNames
    ): Response<AccountIdentityDto>


    // ── Auth ──────────────────────────────────────────────────────────────────
    /** Login returns flat LoginResponse — NOT wrapped in ApiResponse. */
    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): Response<LoginResponse>

    @POST("auth/token/refresh")
    suspend fun refreshToken(@Body request: RefreshTokenRequest): Response<LoginResponse>

    /** Second step of a sign-in that answered `mfaRequired`; success is a normal login body. */
    @POST("auth/mfa/verify")
    suspend fun verifyMfa(@Body request: MfaVerifyRequest): Response<LoginResponse>

    /** 204 whether or not the address exists: the backend does not disclose it. */
    @POST("auth/username/reminder")
    suspend fun remindUsername(@Body request: Map<String, String>): Response<Unit>

    @POST("auth/password/request")
    suspend fun requestPasswordReset(@Body request: PasswordResetRequest): Response<Unit>

    /** 204 whatever the token's validity (not disclosed either). */
    @POST("auth/password/confirm")
    suspend fun confirmPasswordReset(@Body request: PasswordResetConfirm): Response<Unit>

    /** 200 with the same neutral message whatever the address. */
    @POST("auth/resend-verification")
    suspend fun resendVerification(@Body request: Map<String, String>): Response<Unit>

    /** 200 activates the account; 400 when the link is invalid or expired. */
    @POST("assignments/public/activate-by-phone")
    suspend fun activateByPhone(@Body request: Map<String, String>): Response<Unit>

    @POST("auth/verify-email")
    suspend fun verifyEmail(@Body request: Map<String, String>): Response<Unit>

    /** 200; 401 when the current password is wrong; 400 with a message for a refused new one. */
    @POST("auth/me/change-email")
    suspend fun requestAccountEmail(@Body fields: Map<String, String>): Response<AccountEmailDispatch>

    @POST("auth/me/change-email/confirm")
    suspend fun confirmAccountEmail(@Body fields: Map<String, String>): Response<Unit>

    @GET("auth/credentials/me")
    suspend fun getSetupRequirements(): Response<SetupRequirements>

    @POST("auth/me/complete-setup")
    suspend fun completeSetup(@Body fields: Map<String, String>): Response<Unit>

    @POST("auth/me/change-password")
    suspend fun changePassword(@Body request: ChangePasswordRequest): Response<Unit>

    /** The HMS identity of the current token, for either sign-in path. */
    @GET("auth/session/bootstrap")
    suspend fun getSessionBootstrap(): Response<SessionBootstrapDto>

    /**
     * Sent with the bearer captured BEFORE the session was cleared: an
     * explicit Authorization header makes AuthInterceptor pass the request
     * through untouched and skip its refresh-on-401 path.
     */
    @POST("auth/logout")
    suspend fun logout(
        @Header("Authorization") bearer: String,
        @Body request: LogoutRequest,
        /** The ended session's XSRF pair, captured with the tokens (the jar skips this path). */
        @Header("X-XSRF-TOKEN") xsrfHeader: String? = null,
        @Header("Cookie") xsrfCookie: String? = null
    ): Response<Unit>

    // Bind the installation using the session that requested registration.
    @PUT("me/push-devices/{installationId}")
    suspend fun registerPushDevice(
        @Header("Authorization") bearer: String,
        @Path("installationId") installationId: String,
        @Body request: PushDeviceRequest
    ): Response<Unit>

    /** Sent at sign-out with the captured bearer, before /auth/logout. */
    @DELETE("me/push-devices/{installationId}")
    suspend fun unregisterPushDevice(
        @Header("Authorization") bearer: String,
        @Path("installationId") installationId: String
    ): Response<Unit>

    // ── Patient Profile ───────────────────────────────────────────────────────
    @GET("me/patient/profile")
    suspend fun getProfile(): Response<ApiResponse<PatientProfileDto>>

    @GET("me/patient/profile")
    suspend fun getSharingProfile(): Response<ApiResponse<SharingProfile>>

    @PUT("me/patient/profile")
    suspend fun updateProfile(@Body update: PatientProfileUpdateDto): Response<ApiResponse<PatientProfileDto>>

    @DELETE("files/profile-image")
    suspend fun removeProfileImage(): Response<Unit>

    @Multipart
    @POST("files/profile-image")
    suspend fun uploadProfileImage(
        @Part file: MultipartBody.Part
    ): Response<ProfileImageResponse>

    @GET("me/patient/health-summary")
    suspend fun getHealthSummary(): Response<ApiResponse<HealthSummaryDto>>

    // ── Medical & family history (read-only for the patient, like the web) ──
    @GET("me/patient/medical-history")
    suspend fun getMyMedicalHistory(): Response<ApiResponse<List<PatientDiagnosisSummary>>>

    @GET("me/patient/surgical-history")
    suspend fun getMySurgicalHistory(): Response<ApiResponse<List<SurgicalHistoryEntry>>>

    @GET("me/patient/family-history")
    suspend fun getMyFamilyHistory(): Response<ApiResponse<List<FamilyHistoryEntry>>>

    /** `data` is null when no active social history is on record. */
    @GET("me/patient/social-history")
    suspend fun getMySocialHistory(): Response<ApiResponse<SocialHistory>>

    // ── Patient education, the web's My Education ────────────────────────────
    @GET("me/patient/education")
    suspend fun getMyEducation(): Response<ApiResponse<List<EducationItemDto>>>

    @PUT("me/patient/education/{resourceId}/progress")
    suspend fun updateEducationProgress(
        @Path("resourceId") resourceId: String,
        @Body update: EducationProgressUpdate
    ): Response<ApiResponse<EducationItemDto>>

    @GET("me/patient/education/questions")
    suspend fun getEducationQuestions(): Response<ApiResponse<List<EducationQuestionDto>>>

    @POST("me/patient/education/questions")
    suspend fun submitEducationQuestion(@Body request: EducationQuestionSubmit): Response<ApiResponse<EducationQuestionDto>>

    // ── PRO self-screenings (unwrapped DTOs, like the web's ProScreeningService) ──
    @GET("me/patient/pro-screenings")
    suspend fun getMyScreenings(): Response<ProSelfReport>

    @GET("me/patient/pro-instruments/{code}")
    suspend fun getScreeningInstrument(
        @Path("code") code: String,
        @Query("language") language: String?
    ): Response<ProInstrumentView>

    @POST("me/patient/pro-screenings")
    suspend fun submitScreening(@Body request: ProResponseCreate): Response<ProScreeningEntry>

    // ── Appointments ──────────────────────────────────────────────────────────
    /** Patient appointments — API returns list, not paginated */
    @GET("me/patient/appointments")
    suspend fun getAppointments(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50
    ): Response<ApiResponse<List<AppointmentDto>>>

    /**
     * Self-scheduling goes through the patient portal endpoint, which verifies
     * the registration and the hospital/department pairing; the staff endpoint
     * (POST /appointments) skips both.
     */
    @GET("me/patient/booking/hospitals/{hospital}/departments/{department}/slots")
    suspend fun bookingSlots(@Path("hospital") hospital: String, @Path("department") department: String,
        @Query("date") date: String, @Query("staffId") staffId: String?): Response<ApiResponse<List<PublishedSlot>>>

    @GET("me/patient/appointments/{id}/reschedule-slots")
    suspend fun rescheduleSlots(@Path("id") id: String, @Query("date") date: String): Response<ApiResponse<List<PublishedSlot>>>

    @POST("me/patient/appointments")
    suspend fun bookAppointment(@Body request: BookAppointmentRequest): Response<ApiResponse<AppointmentDto>>

    // The booking wizard's three lists, same as the web's.
    @GET("me/patient/booking/hospitals")
    suspend fun getBookingHospitals(): Response<ApiResponse<List<BookingHospitalDto>>>

    @GET("me/patient/booking/hospitals/{hospitalId}/departments")
    suspend fun getBookingDepartments(
        @Path("hospitalId") hospitalId: String
    ): Response<ApiResponse<List<BookingDepartmentDto>>>

    @GET("me/patient/booking/hospitals/{hospitalId}/departments/{departmentId}/providers")
    suspend fun getBookingProviders(
        @Path("hospitalId") hospitalId: String,
        @Path("departmentId") departmentId: String
    ): Response<ApiResponse<List<BookingProviderDto>>>

    // Pre-check-in, same two calls as the web's form.
    @GET("me/patient/appointments/{appointmentId}/questionnaires")
    suspend fun getAppointmentQuestionnaires(
        @Path("appointmentId") appointmentId: String
    ): Response<ApiResponse<List<QuestionnaireDto>>>

    @POST("me/patient/appointments/{appointmentId}/pre-checkin")
    suspend fun submitPreCheckIn(
        @Path("appointmentId") appointmentId: String,
        @Body request: PreCheckInRequest
    ): Response<ApiResponse<PreCheckInResponse>>

    @PUT("me/patient/appointments/cancel")
    suspend fun cancelAppointment(
        @Body request: CancelAppointmentRequest
    ): Response<ApiResponse<AppointmentDto>>

    @PUT("me/patient/appointments/reschedule")
    suspend fun rescheduleAppointment(
        @Body request: RescheduleAppointmentRequest
    ): Response<ApiResponse<AppointmentDto>>

    // ── Lab Results ───────────────────────────────────────────────────────────
    // PatientPortalController.getMyLabResults takes `limit`, not Spring
    // pageable params: `page`/`size` were silently dropped, so every caller
    // got the server default of 20 rows whatever it asked for.
    @GET("me/patient/lab-results/count")
    suspend fun labResultTotal(): Response<ApiResponse<Long>>

    @GET("me/patient/lab-results")
    suspend fun getLabResults(
        @Query("limit") limit: Int = 20, @Query("offset") offset: Int? = null
    ): Response<ApiResponse<List<LabResultDto>>>

    // ── Medications ───────────────────────────────────────────────────────────
    // The endpoint defaults to 20 and the tab lists everything it is given, so
    // a patient with more medications than that was silently shown a slice.
    // The prescriptions tab also joins on these rows for `refillRequestOpen`,
    // which only helps for the prescriptions the window covers.
    @GET("me/patient/medications/page")
    suspend fun medicationPage(@Query("page") page: Int, @Query("size") size: Int = 50): Response<ApiResponse<PageDto<MedicationDto>>>

    @GET("me/patient/medications")
    suspend fun getMedications(
        @Query("limit") limit: Int = 100
    ): Response<ApiResponse<List<MedicationDto>>>

    // getMyPrescriptions takes no paging parameters: it returns the
    // patient's prescriptions in full.
    @GET("me/patient/prescriptions")
    suspend fun getPrescriptions(): Response<ApiResponse<List<PrescriptionDto>>>

    @POST("me/patient/refills")
    suspend fun requestRefill(
        @Body request: RefillRequest
    ): Response<ApiResponse<RefillDto>>

    // Newest first: the prescriptions tab decides whether to offer a refill
    // from the rows on THIS page. Sorting makes a miss unlikely rather than
    // impossible — an old never-actioned PAUSED row on a patient with more
    // than `size` lifetime refills still falls off it — so the on-page check
    // is a courtesy and the server refusal remains the gate.
    @GET("me/patient/refills")
    suspend fun getRefills(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50,
        @Query("sort") sort: String = "createdAt,desc"
    ): Response<ApiResponse<PageDto<RefillDto>>>

    @PUT("me/patient/refills/{refillId}/cancel")
    suspend fun cancelRefill(@Path("refillId") refillId: String): Response<ApiResponse<RefillDto>>

    // ── Billing ───────────────────────────────────────────────────────────────
    @GET("me/patient/billing/invoices/{invoiceId}")
    suspend fun invoiceDocuments(@Path("invoiceId") invoiceId: String): Response<ApiResponse<InvoiceDocumentDetail>>

    @GET("me/patient/billing/invoices/{invoiceId}/pdf")
    suspend fun invoicePdf(@Path("invoiceId") invoiceId: String): Response<ResponseBody>

    @GET("me/patient/billing/invoices/{invoiceId}/payments/{paymentId}/receipt")
    suspend fun receiptPdf(@Path("invoiceId") invoiceId: String, @Path("paymentId") paymentId: String): Response<ResponseBody>

    @GET("me/patient/billing/invoices")
    suspend fun getInvoices(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<PageDto<InvoiceDto>>>

    @GET("me/patient/billing/invoices/{id}")
    suspend fun getInvoice(@Path("id") id: String): Response<ApiResponse<HospitalInvoiceDetail>>

    @POST("me/patient/billing/invoices/{invoiceId}/pay")
    suspend fun payInvoice(
        @Path("invoiceId") invoiceId: String,
        @Body request: PatientPaymentRequest
    ): Response<ApiResponse<InvoiceDto>>

    @GET("me/patient/pharmacy/payments")
    suspend fun getPharmacyPayments(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50
    ): Response<ApiResponse<PageDto<PharmacyPaymentDto>>>

    @GET("me/patient/pharmacy/claims")
    suspend fun getPharmacyClaims(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50
    ): Response<ApiResponse<PageDto<PharmacyClaimDto>>>

    // ── Vitals ────────────────────────────────────────────────────────────────
    @GET("me/patient/vitals/history")
    suspend fun vitalHistory(@Query("page") page: Int, @Query("size") size: Int = 10): Response<ApiResponse<PageDto<VitalSignDto>>>

    @GET("me/patient/vitals")
    suspend fun getVitals(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<List<VitalSignDto>>>

    // ── Care Team ─────────────────────────────────────────────────────────────
    @GET("me/patient/care-team")
    suspend fun getCareTeam(): Response<ApiResponse<CareTeamDto>>

    // ── Encounters / Visits ───────────────────────────────────────────────────
    @GET("me/patient/encounters")
    suspend fun getEncounters(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<List<EncounterDto>>>

    @GET("encounters/{encounterId}/avs")
    suspend fun getVisitDocument(@Path("encounterId") encounterId: String): Response<VisitDocumentDto>

    @GET("me/patient/after-visit-summaries")
    suspend fun getAfterVisitSummaries(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<List<DischargeSummaryDto>>>

    // ── Documents ─────────────────────────────────────────────────────────────
    /** The backend returns a Spring Page (an object with `content`), never a bare list. */
    @GET("me/patient/documents")
    suspend fun getDocuments(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50,
        @Query("sort") sort: String = "createdAt,desc",
        @Query("documentType") documentType: String? = null
    ): Response<ApiResponse<PageDto<DocumentDto>>>

    /**
     * Multipart like the web's FormData: `file` + `documentType` are required
     * parts, `collectionDate` (ISO date) and `notes` are sent only when set.
     */
    @Multipart
    @POST("me/patient/documents")
    suspend fun uploadDocument(
        @Part file: MultipartBody.Part,
        @Part("documentType") documentType: RequestBody,
        @Part("collectionDate") collectionDate: RequestBody?,
        @Part("notes") notes: RequestBody?
    ): Response<ApiResponse<DocumentDto>>

    /** Soft delete; the backend only checks that the document belongs to the caller. */
    @DELETE("me/patient/documents/{documentId}")
    suspend fun deleteDocument(@Path("documentId") documentId: String): Response<ApiResponse<Unit>>

    /**
     * Document bytes have no public URL: the backend streams them only to
     * their owner, so the download goes through the authenticated client
     * and is handed to a viewer from the app's cache.
     */
    @Streaming
    @GET("me/patient/documents/{documentId}/download")
    suspend fun downloadDocument(@Path("documentId") documentId: String): Response<ResponseBody>

    // ── Health Records ────────────────────────────────────────────────────────
    @GET("me/patient/immunizations")
    suspend fun getImmunizations(): Response<ApiResponse<List<ImmunizationDto>>>

    @GET("me/patient/referrals")
    suspend fun getReferrals(): Response<ApiResponse<List<ReferralDto>>>

    @GET("me/patient/treatment-plans")
    suspend fun getTreatmentPlans(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<PageDto<TreatmentPlanDto>>>

    // ── Notifications ─────────────────────────────────────────────────────────
    @GET("me/patient/notifications")
    suspend fun getNotifications(
        @Query("read") read: Boolean? = null,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<ApiResponse<PageDto<NotificationDto>>>

    @GET("me/patient/notifications/unread-count")
    suspend fun getUnreadNotificationCount(): Response<ApiResponse<Map<String, Long>>>

    @PUT("me/patient/notifications/{id}/read")
    suspend fun markNotificationRead(@Path("id") id: String): Response<ApiResponse<Unit>>

    @PUT("me/patient/notifications/read-all")
    suspend fun markAllNotificationsRead(): Response<ApiResponse<Map<String, Int>>>

    // ── Chat / Messages ───────────────────────────────────────────────────────
    @GET("chat/conversations/{userId}")
    suspend fun getChatConversations(
        @Path("userId") userId: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 20
    ): Response<List<ChatConversationDto>>

    @GET("chat/history/{user1Id}/{user2Id}")
    suspend fun getChatHistory(
        @Path("user1Id") user1Id: String,
        @Path("user2Id") user2Id: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50
    ): Response<List<ChatMessageDto>>

    /**
     * Marks every message from [senderId] to [recipientId] read; 204 No Content
     * (Retrofit's Unit converter takes the empty body). Feeds
     * `ChatConversationSummaryDTO.unreadCount` and the portal's unread badge.
     */
    @PUT("chat/mark-read/{senderId}/{recipientId}")
    suspend fun markChatRead(
        @Path("senderId") senderId: String,
        @Path("recipientId") recipientId: String
    ): Response<Unit>

    /** Participant-checked stream of a chat attachment's bytes (no public URL). */
    @Streaming
    @GET("chat/attachments/{attachmentId}/download")
    suspend fun downloadChatAttachment(@Path("attachmentId") attachmentId: String): Response<ResponseBody>

    @Multipart
    @POST("files/chat-attachments")
    suspend fun uploadChatAttachment(
        @Part file: MultipartBody.Part,
        @Part("kind") kind: RequestBody,
        @Part("durationSeconds") durationSeconds: RequestBody? = null
    ): Response<UploadedChatAttachment>

    @POST("chat/send")
    suspend fun sendChatMessage(
        @Body request: SendChatMessageRequest
    ): Response<ChatMessageDto>

    // ── Sharing & privacy (web: my-sharing) ──────────────────────────────────
    /** Accounting of disclosures: per-category counts over the whole window plus one page of events, newest first. */
    @GET("me/patient/disclosures")
    suspend fun getMyDisclosures(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50
    ): Response<ApiResponse<DisclosureAccountingDto>>

    /** Bare DTO, not wrapped. A patient may only read their own (403 otherwise). */
    @GET("patients/{patientId}/record-sharing/opt-out")
    suspend fun getRecordSharingOptOut(@Path("patientId") patientId: String): Response<RecordSharingOptOutDto>

    /** Idempotent by refusal: a second opt-out is 409 with the server's message. */
    @POST("patients/{patientId}/record-sharing/opt-out")
    suspend fun optOutOfRecordSharing(
        @Path("patientId") patientId: String,
        @Body request: OptOutRequest
    ): Response<RecordSharingOptOutDto>

    @DELETE("patients/{patientId}/record-sharing/opt-out")
    suspend fun revokeRecordSharingOptOut(@Path("patientId") patientId: String): Response<RecordSharingOptOutDto>

    // ── Proxy / Family Access ─────────────────────────────────────────────────
    @GET("me/patient/proxies")
    suspend fun getProxiesGrantedByMe(): Response<ApiResponse<List<ProxyResponse>>>

    @GET("me/patient/proxy-access")
    suspend fun getProxyAccessIHave(): Response<ApiResponse<List<ProxyResponse>>>

    @POST("me/patient/proxies")
    suspend fun grantProxy(@Body request: GrantProxyRequest): Response<ApiResponse<ProxyResponse>>

    @DELETE("me/patient/proxies/{id}")
    suspend fun revokeProxy(@Path("id") id: String): Response<ApiResponse<Unit>>

    // ── Proxy data-viewing ────────────────────────────────────────────────────
    @GET("me/patient/proxy-access/{patientId}/appointments")
    suspend fun getProxyAppointments(@Path("patientId") patientId: String): Response<ApiResponse<List<AppointmentDto>>>

    @GET("me/patient/proxy-access/{patientId}/medications/page")
    suspend fun getProxyMedications(@Path("patientId") patientId: String, @Query("page") page: Int,
                                    @Query("size") size: Int = 50): Response<ApiResponse<PageDto<MedicationDto>>>

    @GET("me/patient/proxy-access/{patientId}/lab-results/count")
    suspend fun proxyLabResultTotal(@Path("patientId") patientId: String): Response<ApiResponse<Long>>

    @GET("me/patient/proxy-access/{patientId}/lab-results")
    suspend fun getProxyLabResults(@Path("patientId") patientId: String, @Query("limit") limit: Int = 50, @Query("offset") offset: Int? = null): Response<ApiResponse<List<LabResultDto>>>

    @GET("me/patient/proxy-access/{patientId}/billing")
    suspend fun getProxyBilling(@Path("patientId") patientId: String, @Query("page") page: Int, @Query("size") size: Int = 50): Response<ApiResponse<PageDto<InvoiceDto>>>

    @GET("me/patient/proxy-access/{patientId}/records")
    suspend fun getProxyRecords(@Path("patientId") patientId: String): Response<ApiResponse<HealthSummaryDto>>
}
