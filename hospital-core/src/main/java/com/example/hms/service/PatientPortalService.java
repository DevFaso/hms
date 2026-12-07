package com.example.hms.service;

import com.example.hms.payload.dto.portal.QuestionnaireDTO;
import com.example.hms.payload.dto.portal.PreCheckInRequestDTO;
import com.example.hms.payload.dto.portal.PreCheckInResponseDTO;
import com.example.hms.payload.dto.portal.HealthSummaryDTO;
import com.example.hms.payload.dto.portal.PatientProfileDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import com.example.hms.payload.dto.portal.CancelAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.PortalBookAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.RescheduleAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.HomeVitalReadingDTO;
import com.example.hms.payload.dto.portal.MedicationRefillRequestDTO;
import com.example.hms.payload.dto.portal.MedicationRefillResponseDTO;
import com.example.hms.payload.dto.portal.CareTeamDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.payload.dto.portal.ProxyGrantRequestDTO;
import com.example.hms.payload.dto.portal.ProxyResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.medication.PatientMedicationResponseDTO;
import com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.payload.dto.portal.NotificationPreferenceDTO;
import com.example.hms.payload.dto.portal.NotificationPreferenceUpdateDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Patient-portal ("MyChart") service — resolves patient identity from
 * authentication and delegates to existing clinical services.
 */
public interface PatientPortalService {

    /** Resolve the Patient UUID linked to the authenticated user. */
    UUID resolvePatientId(Authentication auth);

    /**
     * QA D2342: the grantor's patient id, once the caller's active, unexpired
     * proxy grant covers their records (VIEW_RECORDS or ALL); 403 otherwise.
     */
    UUID resolveProxyRecordsPatientId(Authentication auth, UUID patientId);

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 1 — Read-only endpoints
    // ══════════════════════════════════════════════════════════════════════

    // ── Profile ──────────────────────────────────────────────────────────
    PatientProfileDTO getMyProfile(Authentication auth);
    PatientProfileDTO updateMyProfile(Authentication auth, PatientProfileUpdateDTO dto);

    /** File a release-of-information request as the patient (Tier 2 item 39b). */
    /**
     * QA D4025: the message key a patient's own request is refused with on its hospital ({@code null} when the
     * hospital resolves): not registered at the one named, none at all, or several and none named.
     */
    String selfRequestHospitalRefusal(org.springframework.security.core.Authentication auth,
                                      java.util.UUID requestedHospitalId);

    com.example.hms.payload.dto.roi.RoiRequestResponseDTO createRoiRequest(
            Authentication auth, com.example.hms.payload.dto.roi.RoiSelfRequestCreateDTO dto);

    /** QA D4270: the caller's own approved record copy, resolved for the release renderer. */
    com.example.hms.service.roi.RoiRequestService.ApprovedCopy myApprovedRoiCopy(Authentication auth, UUID requestId);

    /** The patient's own ROI requests across hospitals, newest first. */
    java.util.List<com.example.hms.payload.dto.roi.RoiRequestResponseDTO> myRoiRequests(
            Authentication auth);

    // ── Standardized PRO screenings (Tier 2 item 47) ─────────────────────

    /** What the patient may answer now, and what they answered before — never a score. */
    com.example.hms.payload.dto.pro.ProSelfReportDTO myScreenings(Authentication auth);

    /** An instrument rendered in the patient's language, scores withheld. */
    com.example.hms.payload.dto.pro.ProInstrumentViewDTO myScreeningInstrument(
            Authentication auth, String code, String language);

    /** Record the patient's own answers; eligible only while a postpartum plan is open. */
    com.example.hms.payload.dto.pro.ProSelfReportDTO.Entry submitScreening(
            Authentication auth, com.example.hms.payload.dto.pro.ProResponseCreateDTO dto);

    // ── Health summary (aggregated dashboard) ────────────────────────────
    HealthSummaryDTO getHealthSummary(Authentication auth, Locale locale);

    // ── Lab results ──────────────────────────────────────────────────────
    List<PatientLabResultResponseDTO> getMyLabResults(Authentication auth, int limit);

    /** QA D1213: the patient's current lab results from {@code offset}, at most {@code limit}, newest first. */
    List<PatientLabResultResponseDTO> getMyLabResults(Authentication auth, int offset, int limit);

    // ── Medications ──────────────────────────────────────────────────────
    List<PatientMedicationResponseDTO> getMyMedications(Authentication auth, int limit);

    /** QA D1399: one page of every medication of mine, with the server's total. */
    Page<PatientMedicationResponseDTO> getMyMedicationsPage(Authentication auth, Pageable pageable);

    // ── Prescriptions ────────────────────────────────────────────────────
    List<PrescriptionResponseDTO> getMyPrescriptions(Authentication auth, Locale locale);

    // ── Vital signs ──────────────────────────────────────────────────────
    List<PatientVitalSignResponseDTO> getMyVitals(Authentication auth, int limit);

    /** QA D1379: every vital-sign record of mine, one page at a time with the total. */
    org.springframework.data.domain.Page<PatientVitalSignResponseDTO> getMyVitalsPage(Authentication auth, int page, int size);

    // ── Encounters / visit history ───────────────────────────────────────
    List<EncounterResponseDTO> getMyEncounters(Authentication auth, Locale locale);

    // ── Appointments ─────────────────────────────────────────────────────
    List<AppointmentResponseDTO> getMyAppointments(Authentication auth, Locale locale);

    // ── Billing / invoices ───────────────────────────────────────────────
    Page<BillingInvoiceResponseDTO> getMyInvoices(Authentication auth, Pageable pageable, Locale locale);

    /** QA D982: one of my invoices with its lines and payments. */
    com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO getMyInvoiceDetail(Authentication auth, UUID invoiceId);

    /** QA D982: my invoice as a PDF. */
    com.example.hms.payload.dto.InvoicePdfResponseDTO getMyInvoicePdf(Authentication auth, UUID invoiceId, Locale locale);

    /** QA D982: the receipt of one of my confirmed payments. */
    com.example.hms.payload.dto.InvoicePdfResponseDTO getMyReceiptPdf(Authentication auth, UUID invoiceId, UUID paymentId,
                                                                      Locale locale);

    // ── Pay an invoice ───────────────────────────────────────────────────
    BillingInvoiceResponseDTO recordMyPayment(Authentication auth, UUID invoiceId,
            com.example.hms.payload.dto.portal.PatientPaymentRequestDTO payment, Locale locale);

    // ── Consents ─────────────────────────────────────────────────────────
    Page<PatientConsentResponseDTO> getMyConsents(Authentication auth, Pageable pageable);

    // ── Immunizations ────────────────────────────────────────────────────
    List<ImmunizationResponseDTO> getMyImmunizations(Authentication auth);

    // ── Consultations ────────────────────────────────────────────────────
    List<ConsultationResponseDTO> getMyConsultations(Authentication auth);

    // ── Treatment plans ──────────────────────────────────────────────────
    Page<TreatmentPlanResponseDTO> getMyTreatmentPlans(Authentication auth, Pageable pageable);

    // ── Referrals ────────────────────────────────────────────────────────
    List<GeneralReferralResponseDTO> getMyReferrals(Authentication auth);

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 2 — Write / action endpoints ("Close the Functional Gaps")
    // ══════════════════════════════════════════════════════════════════════

    // ── Schedule own appointment ─────────────────────────────────────────
    AppointmentResponseDTO scheduleMyAppointment(Authentication auth, PortalBookAppointmentRequestDTO dto, Locale locale);

    // ── Booking-form lookups (hospitals, departments, providers) ─────────
    /** Return hospitals where the patient has an active registration. */
    List<Map<String, Object>> getMyHospitals(Authentication auth);

    /** Return departments for a given hospital. */
    List<Map<String, Object>> getDepartmentsForHospital(Authentication auth, UUID hospitalId);

    /** Return active providers (doctors/nurses) in a given hospital + department. */
    List<Map<String, Object>> getProvidersForDepartment(Authentication auth, UUID hospitalId, UUID departmentId);

    /**
     * QA D1093: the published, free slots a patient may book on {@code date}
     * at a hospital they are registered at (narrowed to a clinician when
     * {@code staffId} is given). A self-booking takes exactly one of these.
     */
    List<Map<String, Object>> getOpenSlots(Authentication auth, UUID hospitalId, UUID departmentId,
                                           UUID staffId, java.time.LocalDate date);

    /** QA D1093: the published, free slots of the clinician of the patient's own appointment on {@code date}. */
    List<Map<String, Object>> getRescheduleSlots(Authentication auth, UUID appointmentId, java.time.LocalDate date);

    // ── Cancel own appointment ───────────────────────────────────────────
    AppointmentResponseDTO cancelMyAppointment(Authentication auth, CancelAppointmentRequestDTO dto, Locale locale);

    // ── Reschedule own appointment ───────────────────────────────────────
    AppointmentResponseDTO rescheduleMyAppointment(Authentication auth, RescheduleAppointmentRequestDTO dto, Locale locale);

    // ── Record home vital sign ───────────────────────────────────────────
    PatientVitalSignResponseDTO recordHomeVital(Authentication auth, HomeVitalReadingDTO dto);

    // ── Request medication refill ────────────────────────────────────────
    MedicationRefillResponseDTO requestMedicationRefill(Authentication auth, MedicationRefillRequestDTO dto);

    // ── View my refill requests ──────────────────────────────────────────
    Page<MedicationRefillResponseDTO> getMyRefills(Authentication auth, Pageable pageable);

    // ── Cancel a pending refill request ──────────────────────────────────
    MedicationRefillResponseDTO cancelMyRefill(Authentication auth, UUID refillId);

    // ── After-visit summaries (discharge summaries) ──────────────────────
    List<DischargeSummaryResponseDTO> getMyAfterVisitSummaries(Authentication auth, Locale locale);

    // ── Care team ────────────────────────────────────────────────────────
    CareTeamDTO getMyCareTeam(Authentication auth);

    // ── Access log (who viewed my records) ───────────────────────────────
    Page<AccessLogEntryDTO> getMyAccessLog(Authentication auth, Pageable pageable);

    /**
     * Accounting of disclosures over a window — the same events as
     * {@link #getMyAccessLog}, plus per-category counts across the whole
     * window so the surface can lead with the handful that went outside the
     * treating team rather than burying them under routine chart opens.
     * Tier 2 item 39.
     */
    com.example.hms.payload.dto.portal.DisclosureAccountingDTO getMyDisclosureAccounting(
        Authentication auth,
        java.time.LocalDateTime from,
        java.time.LocalDateTime to,
        Pageable pageable);

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 3 — Proxy / Family Access
    // ══════════════════════════════════════════════════════════════════════

    /** List proxies I have granted (people who can view my data). */
    List<ProxyResponseDTO> getMyProxies(Authentication auth);

    /** QA D6405: the grants I gave that were withdrawn or ended, the most recent first. */
    List<ProxyResponseDTO> getMyEndedProxies(Authentication auth);

    /** Grant proxy access to another user. */
    ProxyResponseDTO grantProxy(Authentication auth, ProxyGrantRequestDTO dto);

    /** Revoke a previously granted proxy. */
    void revokeProxy(Authentication auth, UUID proxyId);

    /** List patients whose data I can view as proxy. */
    List<ProxyResponseDTO> getMyProxyAccess(Authentication auth);

    // ── Proxy data-viewing ───────────────────────────────────────────────

    /** View grantor's appointments as proxy. */
    List<AppointmentResponseDTO> getProxyAppointments(Authentication auth, UUID patientId, java.util.Locale locale);

    /** View grantor's medications as proxy. */
    List<PatientMedicationResponseDTO> getProxyMedications(Authentication auth, UUID patientId, int limit);

    /** QA D1399: one page of every medication of the grantor, with the server's total. */
    Page<PatientMedicationResponseDTO> getProxyMedicationsPage(Authentication auth, UUID patientId, Pageable pageable);

    /** QA D1399: how many lab results the grantor's list holds, the total its pages read. */
    long countProxyLabResults(Authentication auth, UUID patientId);

    /** QA D1399: how many lab results my list holds, the total its pages read. */
    long countMyLabResults(Authentication auth);

    /** View grantor's lab results as proxy. */
    List<PatientLabResultResponseDTO> getProxyLabResults(Authentication auth, UUID patientId, int limit);

    /** QA D1213: the grantor's current lab results from {@code offset}, at most {@code limit}. */
    List<PatientLabResultResponseDTO> getProxyLabResults(Authentication auth, UUID patientId, int offset, int limit);

    /** View grantor's billing invoices as proxy. */
    Page<BillingInvoiceResponseDTO> getProxyBilling(Authentication auth, UUID patientId, Pageable pageable, java.util.Locale locale);

    /** View grantor's health records/summary as proxy. */
    HealthSummaryDTO getProxyRecords(Authentication auth, UUID patientId, java.util.Locale locale);

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 3 — Notifications
    // ══════════════════════════════════════════════════════════════════════

    /** Get notification preferences for the authenticated patient. */
    List<NotificationPreferenceDTO> getMyNotificationPreferences(Authentication auth);

    /** Update notification preferences for the authenticated patient. */
    List<NotificationPreferenceDTO> updateMyNotificationPreferences(
            Authentication auth, List<NotificationPreferenceUpdateDTO> updates);

    // ══════════════════════════════════════════════════════════════════════
    // MVP 4 — Pre-Visit Questionnaires & Pre-Check-In
    // ══════════════════════════════════════════════════════════════════════

    /** Get active questionnaires assigned to an upcoming appointment's department/hospital. */
    List<QuestionnaireDTO> getQuestionnairesForAppointment(Authentication auth, UUID appointmentId);

    /** Submit pre-check-in: demographics, insurance, questionnaire responses. */
    PreCheckInResponseDTO submitPreCheckIn(Authentication auth, PreCheckInRequestDTO dto);

    // ══════════════════════════════════════════════════════════════════════
    // Medical & Family History (read-only portal access)
    // ══════════════════════════════════════════════════════════════════════

    /** All diagnoses for the authenticated patient. */
    List<com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO> getMyMedicalHistory(Authentication auth);

    /** All surgical procedures for the authenticated patient. */
    List<com.example.hms.payload.dto.PatientSurgicalHistoryResponseDTO> getMySurgicalHistory(Authentication auth);

    /** All family history records for the authenticated patient. */
    List<com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO> getMyFamilyHistory(Authentication auth);

    /** Current active social history for the authenticated patient. */
    com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO getMySocialHistory(Authentication auth);

    // ══════════════════════════════════════════════════════════════════════
    // Patient Education (self-service delivery)
    // ══════════════════════════════════════════════════════════════════════

    /** Education resources assigned to the authenticated patient, with their progress. */
    List<com.example.hms.payload.dto.portal.PatientEducationItemDTO> getMyEducation(Authentication auth);

    /** One assigned education resource — 404 unless it is assigned to this patient. */
    com.example.hms.payload.dto.portal.PatientEducationItemDTO getMyEducationItem(
            Authentication auth, UUID resourceId);

    /** Record the patient's own progress / rating / understanding on an assigned resource. */
    com.example.hms.payload.dto.portal.PatientEducationItemDTO updateMyEducationProgress(
            Authentication auth, UUID resourceId,
            com.example.hms.payload.dto.portal.PatientEducationProgressUpdateDTO dto);

    /** Questions the authenticated patient has asked about their education material. */
    List<com.example.hms.payload.dto.education.PatientEducationQuestionResponseDTO> getMyEducationQuestions(
            Authentication auth);

    /** Submit a question about education material as the authenticated patient. */
    com.example.hms.payload.dto.education.PatientEducationQuestionResponseDTO submitMyEducationQuestion(
            Authentication auth, com.example.hms.payload.dto.portal.PatientEducationQuestionSubmitDTO dto);
}
