package com.example.hms.controller;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.security.tenant.HospitalScopeExempt;
import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.pro.ProInstrumentViewDTO;
import com.example.hms.payload.dto.pro.ProResponseCreateDTO;
import com.example.hms.payload.dto.pro.ProSelfReportDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.medication.PatientMedicationResponseDTO;
import com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.payload.dto.portal.DisclosureAccountingDTO;
import com.example.hms.payload.dto.portal.CancelAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.CareTeamDTO;
import com.example.hms.payload.dto.portal.HealthSummaryDTO;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.support.PatientSafeView;
import com.example.hms.service.support.LabValueRedaction;
import com.example.hms.payload.dto.portal.HomeVitalReadingDTO;
import com.example.hms.payload.dto.portal.MedicationRefillRequestDTO;
import com.example.hms.payload.dto.portal.MedicationRefillResponseDTO;
import com.example.hms.payload.dto.portal.PatientProfileDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import com.example.hms.payload.dto.portal.PortalAppointmentDTO;
import com.example.hms.payload.dto.portal.PortalBookAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.RescheduleAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.PatientPaymentRequestDTO;
import com.example.hms.enums.PatientDocumentType;
import com.example.hms.utility.MessageUtil;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Notification;
import com.example.hms.payload.dto.portal.NotificationPreferenceDTO;
import com.example.hms.payload.dto.portal.NotificationPreferenceUpdateDTO;
import com.example.hms.payload.dto.portal.PatientDocumentRequestDTO;
import com.example.hms.payload.dto.portal.PatientDocumentResponseDTO;
import com.example.hms.payload.dto.portal.PreCheckInRequestDTO;
import com.example.hms.payload.dto.portal.PreCheckInResponseDTO;
import com.example.hms.payload.dto.portal.QuestionnaireDTO;
import com.example.hms.payload.dto.portal.PatientEducationItemDTO;
import com.example.hms.payload.dto.portal.PatientEducationProgressUpdateDTO;
import com.example.hms.payload.dto.portal.PatientEducationQuestionSubmitDTO;
import com.example.hms.payload.dto.education.PatientEducationQuestionResponseDTO;
import com.example.hms.payload.dto.portal.ProxyGrantRequestDTO;
import com.example.hms.payload.dto.portal.ProxyResponseDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimResponseDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO;
import com.example.hms.service.NotificationService;
import com.example.hms.service.PatientDocumentService;
import com.example.hms.service.PatientPortalService;
import com.example.hms.service.pharmacy.PharmacyClaimService;
import com.example.hms.service.pharmacy.PharmacyPaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Patient portal ("MyChart") controller — all endpoints resolve the patient
 * from the JWT, so no patient ID appears in URLs (prevents IDOR attacks).
 * <p>
 * Every endpoint requires {@code ROLE_PATIENT} and delegates to
 * {@link PatientPortalService} which reuses existing clinical services.
 */
@RestController
@RequestMapping("/me/patient")
@RequiredArgsConstructor
@Tag(name = "Patient Portal", description = "Self-service endpoints for patients (MyChart equivalent)")
public class PatientPortalController {

    private final PatientPortalService portalService;
    private final PatientDocumentService documentService;
    private final NotificationService notificationService;
    private final PharmacyPaymentService pharmacyPaymentService;
    private final PharmacyClaimService pharmacyClaimService;
    /** QA D966: the printed copy of a prescription the pharmacy printed for the patient. */
    private final com.example.hms.service.pharmacy.PrescriptionCopyPdfService prescriptionCopyPdfService;

    // ── Profile ──────────────────────────────────────────────────────────

    @Operation(summary = "View my profile",
            description = "Returns the patient's demographics, contact info, and medical basics")
    @GetMapping("/profile")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientProfileDTO>> getMyProfile(Authentication auth) {
        PatientProfileDTO profile = portalService.getMyProfile(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(profile));
    }

    @Operation(summary = "Update my contact info",
            description = "Patients can update phone, email, address, emergency contacts, and preferred pharmacy")
    @PutMapping("/profile")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientProfileDTO>> updateMyProfile(
            Authentication auth, @Valid @RequestBody PatientProfileUpdateDTO dto) {
        PatientProfileDTO updated = portalService.updateMyProfile(auth, dto);
        return ResponseEntity.ok(ApiResponseWrapper.success(updated));
    }

    // ── Health Summary ───────────────────────────────────────────────────

    @Operation(summary = "Get health summary dashboard",
            description = "Aggregated view: profile, recent labs, meds, vitals, immunizations, allergies, conditions")
    @GetMapping("/health-summary")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<HealthSummaryDTO>> getHealthSummary(Authentication auth) {
        Locale locale = LocaleContextHolder.getLocale();
        HealthSummaryDTO summary = portalService.getHealthSummary(auth, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(forSupportSession(summary)));
    }

    // ── Lab Results ──────────────────────────────────────────────────────

    @Operation(summary = "View my lab results")
    @GetMapping("/lab-results")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PatientLabResultResponseDTO>>> getMyLabResults(
            Authentication auth,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) Integer offset) {
        // QA D1213 (round 23): offset skips CURRENT results (superseded rows
        // are removed first); without it the read is unchanged for the
        // dashboard and the mobile apps. A plain list, no total: the portal
        // asks for limit + 1 to know whether there is more.
        List<PatientLabResultResponseDTO> results = offset == null
            ? portalService.getMyLabResults(auth, limit)
            : portalService.getMyLabResults(auth, offset, limit);
        return ResponseEntity.ok(ApiResponseWrapper.success(forSupportSession(results)));
    }

    /** QA D1399: the total `/my-lab-results` pages read; the list above has no room for one. */
    @Operation(summary = "How many lab results of mine the list holds (QA D1399)")
    @GetMapping("/lab-results/count")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Long>> countMyLabResults(Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.countMyLabResults(auth)));
    }

    // ── Medications ──────────────────────────────────────────────────────

    @Operation(summary = "View my current medications")
    @GetMapping("/medications")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PatientMedicationResponseDTO>>> getMyMedications(
            Authentication auth,
            @RequestParam(defaultValue = "20") int limit) {
        List<PatientMedicationResponseDTO> meds = portalService.getMyMedications(auth, limit);
        return ResponseEntity.ok(ApiResponseWrapper.success(meds));
    }

    /**
     * QA D1399 (D1347 class): "Médicaments passés" read the list above with its
     * default limit, so 20 of 249 past medicines showed with nothing to say so.
     * This pages every medication, active first, with the total; the list stays
     * as it is for the dashboard and the mobile apps.
     */
    @Operation(summary = "Every medication of mine, one page at a time with the total (QA D1399)")
    @GetMapping("/medications/page")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PatientMedicationResponseDTO>>> getMyMedicationsPage(
            Authentication auth, @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyMedicationsPage(auth, pageable)));
    }

    // ── Prescriptions ────────────────────────────────────────────────────

    @Operation(summary = "View my prescriptions")
    @GetMapping("/prescriptions")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PrescriptionResponseDTO>>> getMyPrescriptions(
            Authentication auth) {
        Locale locale = LocaleContextHolder.getLocale();
        List<PrescriptionResponseDTO> prescriptions = portalService.getMyPrescriptions(auth, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(prescriptions));
    }

    /**
     * QA D966: the copy of a prescription the pharmacy printed for me, to take
     * to an outside pharmacy. My own prescriptions only, and only once printed.
     */
    @Operation(summary = "Download the printed copy of my prescription")
    @GetMapping(value = "/prescriptions/{prescriptionId}/printed-copy",
            produces = org.springframework.http.MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<byte[]> getMyPrintedPrescription(Authentication auth,
                                                           @PathVariable UUID prescriptionId) {
        UUID patientId = portalService.resolvePatientId(auth);
        return com.example.hms.controller.pharmacy.StockOutRoutingController.printedCopyResponse(
                prescriptionCopyPdfService.copyForPatient(prescriptionId, patientId));
    }

    // ── Vital Signs ──────────────────────────────────────────────────────

    @Operation(summary = "View my vital signs")
    @GetMapping("/vitals")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PatientVitalSignResponseDTO>>> getMyVitals(
            Authentication auth,
            @RequestParam(defaultValue = "10") int limit) {
        List<PatientVitalSignResponseDTO> vitals = portalService.getMyVitals(auth, limit);
        return ResponseEntity.ok(ApiResponseWrapper.success(vitals));
    }

    /**
     * QA D1379 (D1347 class): {@code /my-vitals} read {@code /vitals?limit=10}
     * and showed those 10 of 45 records with no way to the rest. This read
     * pages the whole history newest first and answers the total; the list
     * read above stays as it is for the dashboard and the mobile apps.
     */
    @Operation(summary = "My vital-sign history, one page at a time with the total (QA D1379)")
    @GetMapping("/vitals/history")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PatientVitalSignResponseDTO>>> getMyVitalsHistory(
            Authentication auth,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyVitalsPage(auth, page, size)));
    }

    // ── Encounters (visit history) ───────────────────────────────────────

    @Operation(summary = "View my visit history")
    @GetMapping("/encounters")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<EncounterResponseDTO>>> getMyEncounters(
            Authentication auth) {
        Locale locale = LocaleContextHolder.getLocale();
        List<EncounterResponseDTO> encounters = portalService.getMyEncounters(auth, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(encounters));
    }

    // ── Appointments ─────────────────────────────────────────────────────

    @Operation(summary = "View my appointments")
    @GetMapping("/appointments")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PortalAppointmentDTO>>> getMyAppointments(
            Authentication auth) {
        Locale locale = LocaleContextHolder.getLocale();
        // The patient's own view carries only what the patient screens show.
        List<PortalAppointmentDTO> appointments = portalService.getMyAppointments(auth, locale).stream()
            .map(PatientSafeView::appointment).toList();
        return ResponseEntity.ok(ApiResponseWrapper.success(appointments));
    }

    // ── Billing / Invoices ───────────────────────────────────────────────

    @Operation(summary = "View my billing statements")
    @GetMapping("/billing/invoices")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<BillingInvoiceResponseDTO>>> getMyInvoices(
            Authentication auth,
            @PageableDefault(size = 10) Pageable pageable) {
        Locale locale = LocaleContextHolder.getLocale();
        Page<BillingInvoiceResponseDTO> invoices = portalService.getMyInvoices(auth, pageable, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(invoices));
    }

    @Operation(summary = "One of my invoices with its lines and payments (QA D982)")
    @GetMapping("/billing/invoices/{invoiceId}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO>> getMyInvoiceDetail(
            Authentication auth, @PathVariable UUID invoiceId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyInvoiceDetail(auth, invoiceId)));
    }

    @Operation(summary = "Download my invoice as PDF (QA D982)")
    @GetMapping("/billing/invoices/{invoiceId}/pdf")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<byte[]> downloadMyInvoicePdf(Authentication auth, @PathVariable UUID invoiceId) {
        var pdf = portalService.getMyInvoicePdf(auth, invoiceId, LocaleContextHolder.getLocale());
        return pdfAttachment(pdf.content(), "invoice-" + pdf.suggestedFilename() + ".pdf");
    }

    @Operation(summary = "Download the receipt of one of my payments (QA D982)")
    @GetMapping("/billing/invoices/{invoiceId}/payments/{paymentId}/receipt")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<byte[]> downloadMyReceiptPdf(Authentication auth, @PathVariable UUID invoiceId,
                                                       @PathVariable UUID paymentId) {
        var pdf = portalService.getMyReceiptPdf(auth, invoiceId, paymentId, LocaleContextHolder.getLocale());
        return pdfAttachment(pdf.content(), pdf.suggestedFilename() + ".pdf");
    }

    private static ResponseEntity<byte[]> pdfAttachment(byte[] content, String filename) {
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                org.springframework.http.ContentDisposition.attachment().filename(filename).build().toString())
            .contentLength(content.length)
            .body(content);
    }

    @Operation(summary = "Pay an invoice",
            description = "Make a payment towards an outstanding invoice. The invoice must be in SENT or PARTIALLY_PAID status.")
    @PostMapping("/billing/invoices/{invoiceId}/pay")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<BillingInvoiceResponseDTO>> payMyInvoice(
            Authentication auth,
            @PathVariable UUID invoiceId,
            @Valid @RequestBody PatientPaymentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        BillingInvoiceResponseDTO result = portalService.recordMyPayment(auth, invoiceId, dto, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    // ── Consents ─────────────────────────────────────────────────────────

    @Operation(summary = "View my data-sharing consents")
    @GetMapping("/consents")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PatientConsentResponseDTO>>> getMyConsents(
            Authentication auth,
            @PageableDefault(size = 10) Pageable pageable) {
        Page<PatientConsentResponseDTO> consents = portalService.getMyConsents(auth, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(consents));
    }

    // ── Immunizations ────────────────────────────────────────────────────

    @Operation(summary = "View my immunization records")
    @GetMapping("/immunizations")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<ImmunizationResponseDTO>>> getMyImmunizations(
            Authentication auth) {
        List<ImmunizationResponseDTO> immunizations = portalService.getMyImmunizations(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(immunizations));
    }

    // ── Consultations ────────────────────────────────────────────────────

    @Operation(summary = "View my consultations")
    @GetMapping("/consultations")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<ConsultationResponseDTO>>> getMyConsultations(
            Authentication auth) {
        List<ConsultationResponseDTO> consultations = portalService.getMyConsultations(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(consultations));
    }

    // ── Treatment Plans ──────────────────────────────────────────────────

    @Operation(summary = "View my treatment plans")
    @GetMapping("/treatment-plans")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<TreatmentPlanResponseDTO>>> getMyTreatmentPlans(
            Authentication auth,
            @PageableDefault(size = 10) Pageable pageable) {
        Page<TreatmentPlanResponseDTO> plans = portalService.getMyTreatmentPlans(auth, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(plans));
    }

    // ── Referrals ────────────────────────────────────────────────────────

    @Operation(summary = "View my referrals")
    @GetMapping("/referrals")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<GeneralReferralResponseDTO>>> getMyReferrals(
            Authentication auth) {
        List<GeneralReferralResponseDTO> referrals = portalService.getMyReferrals(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(referrals));
    }

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 2 — Write / action endpoints ("Close the Functional Gaps")
    // ══════════════════════════════════════════════════════════════════════

    // ── Schedule own appointment ─────────────────────────────────────────

    @Operation(summary = "Schedule a new appointment",
            description = "Patients can self-schedule an appointment at a hospital they are registered with")
    @PostMapping("/appointments")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PortalAppointmentDTO>> scheduleMyAppointment(
            Authentication auth, @Valid @RequestBody PortalBookAppointmentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        PortalAppointmentDTO result = PatientSafeView.appointment(portalService.scheduleMyAppointment(auth, dto, locale));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    // ── Booking-form lookups ─────────────────────────────────────────────

    @Operation(summary = "List my hospitals",
            description = "Returns hospitals where the patient has an active registration (for booking form)")
    @GetMapping("/booking/hospitals")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> getMyHospitals(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyHospitals(auth)));
    }

    @Operation(summary = "List departments for a hospital",
            description = "Returns departments at the specified hospital (for booking form)")
    @GetMapping("/booking/hospitals/{hospitalId}/departments")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @HospitalScopeExempt(reason = "A patient choosing where to book: the hospital is the booking target, and a patient's own scope holds no hospital")
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> getDepartments(
            Authentication auth, @PathVariable UUID hospitalId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getDepartmentsForHospital(auth, hospitalId)));
    }

    @Operation(summary = "List providers for a department",
            description = "Returns active providers (doctors/nurses) in a specific hospital department (for booking form)")
    @GetMapping("/booking/hospitals/{hospitalId}/departments/{departmentId}/providers")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @HospitalScopeExempt(reason = "A patient choosing where to book: the hospital is the booking target, and a patient's own scope holds no hospital")
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> getProviders(
            Authentication auth, @PathVariable UUID hospitalId, @PathVariable UUID departmentId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getProvidersForDepartment(auth, hospitalId, departmentId)));
    }

    @Operation(summary = "List the published, free slots of a day",
            description = "QA D1093: the slots a patient may book on a date at a hospital they are registered at; "
                    + "a self-booking takes exactly one of them")
    @GetMapping("/booking/hospitals/{hospitalId}/departments/{departmentId}/slots")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @HospitalScopeExempt(reason = "A patient choosing where to book: the hospital is the booking target, and a patient's own scope holds no hospital")
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> getOpenSlots(
            Authentication auth, @PathVariable UUID hospitalId, @PathVariable UUID departmentId,
            @RequestParam(required = false) UUID staffId,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate date) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getOpenSlots(auth, hospitalId, departmentId, staffId, date)));
    }

    @Operation(summary = "List the slots my appointment can move to",
            description = "QA D1093: the published, free slots of the same clinician on a date")
    @GetMapping("/appointments/{appointmentId}/reschedule-slots")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> getRescheduleSlots(
            Authentication auth, @PathVariable UUID appointmentId,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate date) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getRescheduleSlots(auth, appointmentId, date)));
    }

    // ── Cancel own appointment ───────────────────────────────────────────

    @Operation(summary = "Cancel my appointment",
            description = "Patients can cancel their own upcoming appointments")
    @PutMapping("/appointments/cancel")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PortalAppointmentDTO>> cancelMyAppointment(
            Authentication auth, @Valid @RequestBody CancelAppointmentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        PortalAppointmentDTO result = PatientSafeView.appointment(portalService.cancelMyAppointment(auth, dto, locale));
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    // ── Reschedule own appointment ───────────────────────────────────────

    @Operation(summary = "Reschedule my appointment",
            description = "Patients can request rescheduling of their own appointments")
    @PutMapping("/appointments/reschedule")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PortalAppointmentDTO>> rescheduleMyAppointment(
            Authentication auth, @Valid @RequestBody RescheduleAppointmentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        PortalAppointmentDTO result = PatientSafeView.appointment(portalService.rescheduleMyAppointment(auth, dto, locale));
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    // ── Record home vital sign ───────────────────────────────────────────

    @Operation(summary = "Record a home vital reading",
            description = "Submit self-measured vitals (blood pressure, glucose, weight, etc.)")
    @PostMapping("/vitals")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientVitalSignResponseDTO>> recordHomeVital(
            Authentication auth, @Valid @RequestBody HomeVitalReadingDTO dto) {
        PatientVitalSignResponseDTO result = portalService.recordHomeVital(auth, dto);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    // ── Request medication refill ────────────────────────────────────────

    @Operation(summary = "Request a medication refill",
            description = "Submit a refill request for an existing prescription")
    @PostMapping("/refills")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<MedicationRefillResponseDTO>> requestRefill(
            Authentication auth, @Valid @RequestBody MedicationRefillRequestDTO dto) {
        MedicationRefillResponseDTO result = portalService.requestMedicationRefill(auth, dto);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    // ── View my refill requests ──────────────────────────────────────────

    @Operation(summary = "View my refill requests",
            description = "List all medication refill requests and their statuses")
    @GetMapping("/refills")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<MedicationRefillResponseDTO>>> getMyRefills(
            Authentication auth, @PageableDefault(size = 10) Pageable pageable) {
        Page<MedicationRefillResponseDTO> refills = portalService.getMyRefills(auth, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(refills));
    }

    // ── Cancel a pending refill request ──────────────────────────────────

    @Operation(summary = "Cancel a pending refill request",
            description = "Cancel a refill request that is still in REQUESTED status")
    @PutMapping("/refills/{refillId}/cancel")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<MedicationRefillResponseDTO>> cancelMyRefill(
            Authentication auth, @PathVariable UUID refillId) {
        MedicationRefillResponseDTO result = portalService.cancelMyRefill(auth, refillId);
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    // ── After-visit summaries ────────────────────────────────────────────

    @Operation(summary = "View my after-visit summaries",
            description = "Discharge summaries / after-visit instructions for completed encounters")
    @GetMapping("/after-visit-summaries")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<DischargeSummaryResponseDTO>>> getMyAfterVisitSummaries(
            Authentication auth) {
        Locale locale = LocaleContextHolder.getLocale();
        List<DischargeSummaryResponseDTO> summaries = portalService.getMyAfterVisitSummaries(auth, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(summaries));
    }

    // ── Care team ────────────────────────────────────────────────────────

    @Operation(summary = "View my care team",
            description = "Current and historical primary care providers")
    @GetMapping("/care-team")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<CareTeamDTO>> getMyCareTeam(Authentication auth) {
        CareTeamDTO careTeam = portalService.getMyCareTeam(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(careTeam));
    }

    // ── Release of information (Tier 2 item 39b) ────────────────────────

    @PostMapping("/roi-requests")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @Operation(summary = "File a release-of-information request",
        description = "Filed as the patient (Tier 2 item 39b); lands on the registered "
            + "hospital's records-desk worklist. Purpose and scope are required; the "
            + "requester identity is always the patient's own.")
    public ResponseEntity<com.example.hms.payload.dto.roi.RoiRequestResponseDTO> createRoiRequest(
            Authentication auth,
            @jakarta.validation.Valid @RequestBody com.example.hms.payload.dto.roi.RoiSelfRequestCreateDTO dto) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(portalService.createRoiRequest(auth, dto));
    }

    @GetMapping("/roi-requests")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @Operation(summary = "My release-of-information requests and their outcomes")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.roi.RoiRequestResponseDTO>> myRoiRequests(
            Authentication auth) {
        return ResponseEntity.ok(portalService.myRoiRequests(auth));
    }

    // ── Standardized PRO screenings (Tier 2 item 47) ────────────────────

    @GetMapping("/pro-screenings")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @Operation(summary = "My screenings",
        description = "Instruments open to me right now (while a postpartum plan is active) and what I "
            + "answered before. Carries no score by design - the care team follows up in person.")
    public ResponseEntity<ProSelfReportDTO> myScreenings(Authentication auth) {
        return ResponseEntity.ok(portalService.myScreenings(auth));
    }

    @GetMapping("/pro-instruments/{code}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @Operation(summary = "A screening instrument in my language",
        description = "Items and answer options, no scores. Falls back to English when the "
            + "requested language is not loaded and says which language was served.")
    public ResponseEntity<ProInstrumentViewDTO> myScreeningInstrument(
            Authentication auth,
            @PathVariable String code,
            @RequestParam(required = false) String language) {
        return ResponseEntity.ok(portalService.myScreeningInstrument(auth, code, language));
    }

    @PostMapping("/pro-screenings")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @Operation(summary = "Answer a screening",
        description = "Recorded as PATIENT_REPORTED against the hospital whose postpartum plan is open "
            + "for me. A safety-item answer alerts the care team immediately.")
    public ResponseEntity<ProSelfReportDTO.Entry> submitScreening(
            Authentication auth,
            @Valid @RequestBody ProResponseCreateDTO dto) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(portalService.submitScreening(auth, dto));
    }

    // ── Access log ───────────────────────────────────────────────────────

    @Operation(summary = "View who accessed my records",
            description = "Audit log of access events on your patient data")
    @GetMapping("/access-log")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<AccessLogEntryDTO>>> getMyAccessLog(
            Authentication auth, @PageableDefault(size = 20) Pageable pageable) {
        Page<AccessLogEntryDTO> logs = portalService.getMyAccessLog(auth, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(logs));
    }

    @Operation(summary = "Accounting of disclosures",
            description = "Who has seen, received or exported my record over a date window, "
                + "classified and counted by category. Includes emergency break-the-glass "
                + "access and disclosures to insurers, which the plain access log did not "
                + "surface before Tier 2 item 39.")
    @GetMapping("/disclosures")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<DisclosureAccountingDTO>> getMyDisclosures(
            Authentication auth,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @PageableDefault(size = 20) Pageable pageable) {
        DisclosureAccountingDTO accounting =
            portalService.getMyDisclosureAccounting(auth, from, to, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(accounting));
    }

    // ── Proxy / Family Access ─────────────────────────────────────────────

    @Operation(summary = "List my proxy grants",
            description = "People I have granted access to view my health data")
    @GetMapping("/proxies")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<ProxyResponseDTO>>> getMyProxies(Authentication auth) {
        List<ProxyResponseDTO> proxies = portalService.getMyProxies(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(proxies));
    }

    @Operation(summary = "List my ended proxy grants",
            description = "Accesses I gave that were withdrawn or ended, the most recent first")
    @GetMapping("/proxies/ended")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<ProxyResponseDTO>>> getMyEndedProxies(Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyEndedProxies(auth)));
    }

    @Operation(summary = "Grant proxy access",
            description = "Allow another user (family member/caregiver) to view your portal data")
    @PostMapping("/proxies")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<ProxyResponseDTO>> grantProxy(
            Authentication auth, @Valid @RequestBody ProxyGrantRequestDTO dto) {
        ProxyResponseDTO result = portalService.grantProxy(auth, dto);
        // QA D4283: the row says who received the access and to what, not only the route.
        java.util.Map<String, Object> grant = new java.util.LinkedHashMap<>();
        // The row refers to the account that received the access; the reader's screen shows its sign-in name.
        grant.put("beneficiary", result.getProxyUserId() == null
            ? null : com.example.hms.security.audit.AuditSubjectRef.USERNAME);
        grant.put("relationship", result.getRelationship() == null ? null : result.getRelationship().name());
        grant.put("sections", result.getPermissions());
        grant.put("expiresAt", result.getExpiresAt() == null ? null : result.getExpiresAt().toString());
        com.example.hms.security.audit.WriteAuditDetail.describe(
            com.example.hms.enums.AuditEventType.CONSENT_GRANTED, result.getId(), result.getGrantorPatientId(), grant,
            result.getProxyUserId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    @Operation(summary = "Revoke proxy access",
            description = "Remove a previously granted proxy/family access")
    @DeleteMapping("/proxies/{proxyId}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Void>> revokeProxy(
            Authentication auth, @PathVariable UUID proxyId) {
        portalService.revokeProxy(auth, proxyId);
        // QA D4283: the revoked grant (its row names the beneficiary and the sections).
        com.example.hms.security.audit.WriteAuditDetail.describe(
            com.example.hms.enums.AuditEventType.CONSENT_REVOKED, proxyId, null);
        return ResponseEntity.ok(ApiResponseWrapper.success(null));
    }

    @Operation(summary = "List patients I can access as proxy",
            description = "Patients who have granted me proxy/family access to their data")
    @GetMapping("/proxy-access")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<List<ProxyResponseDTO>>> getMyProxyAccess(Authentication auth) {
        List<ProxyResponseDTO> access = portalService.getMyProxyAccess(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(access));
    }

    // ── Proxy data-viewing endpoints ──────────────────────────────────────

    @Operation(summary = "View grantor's appointments as proxy")
    @GetMapping("/proxy-access/{patientId}/appointments")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<List<PortalAppointmentDTO>>> getProxyAppointments(
            Authentication auth, @PathVariable UUID patientId) {
        Locale locale = LocaleContextHolder.getLocale();
        // A proxy reads the same patient view, and only under a grant that covers appointments.
        List<PortalAppointmentDTO> data = portalService.getProxyAppointments(auth, patientId, locale).stream()
            .map(PatientSafeView::appointment).toList();
        return ResponseEntity.ok(ApiResponseWrapper.success(data));
    }

    @Operation(summary = "View grantor's medications as proxy")
    @GetMapping("/proxy-access/{patientId}/medications")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<List<PatientMedicationResponseDTO>>> getProxyMedications(
            Authentication auth, @PathVariable UUID patientId,
            @RequestParam(defaultValue = "50") int limit) {
        List<PatientMedicationResponseDTO> data = portalService.getProxyMedications(auth, patientId, limit);
        return ResponseEntity.ok(ApiResponseWrapper.success(data));
    }

    /** QA D1399 (D1347 class): the proxy tab showed active + 50 of 340, with nothing to say so. */
    @Operation(summary = "Every medication of the grantor, one page at a time with the total (QA D1399)")
    @GetMapping("/proxy-access/{patientId}/medications/page")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<Page<PatientMedicationResponseDTO>>> getProxyMedicationsPage(
            Authentication auth, @PathVariable UUID patientId, @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
            portalService.getProxyMedicationsPage(auth, patientId, pageable)));
    }

    /** QA D1399: the total the Labs tab's pages read; its list has no room for one. */
    @Operation(summary = "How many lab results of the grantor the list holds (QA D1399)")
    @GetMapping("/proxy-access/{patientId}/lab-results/count")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<Long>> countProxyLabResults(
            Authentication auth, @PathVariable UUID patientId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.countProxyLabResults(auth, patientId)));
    }

    @Operation(summary = "View grantor's lab results as proxy")
    @GetMapping("/proxy-access/{patientId}/lab-results")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<List<PatientLabResultResponseDTO>>> getProxyLabResults(
            Authentication auth, @PathVariable UUID patientId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) Integer offset) {
        // QA D1213: the same offset contract as the patient's own list.
        List<PatientLabResultResponseDTO> data = offset == null
            ? portalService.getProxyLabResults(auth, patientId, limit)
            : portalService.getProxyLabResults(auth, patientId, offset, limit);
        return ResponseEntity.ok(ApiResponseWrapper.success(forSupportSession(data)));
    }

    @Operation(summary = "View grantor's billing invoices as proxy")
    @GetMapping("/proxy-access/{patientId}/billing")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<Page<BillingInvoiceResponseDTO>>> getProxyBilling(
            Authentication auth, @PathVariable UUID patientId,
            @PageableDefault(size = 20) Pageable pageable) {
        Locale locale = LocaleContextHolder.getLocale();
        Page<BillingInvoiceResponseDTO> data = portalService.getProxyBilling(auth, patientId, pageable, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(data));
    }

    @Operation(summary = "View grantor's health records as proxy")
    @GetMapping("/proxy-access/{patientId}/records")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponseWrapper<HealthSummaryDTO>> getProxyRecords(
            Authentication auth, @PathVariable UUID patientId) {
        Locale locale = LocaleContextHolder.getLocale();
        HealthSummaryDTO data = portalService.getProxyRecords(auth, patientId, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(forSupportSession(data)));
    }

    // ── Documents (Phase 3) ───────────────────────────────────────────────

    @Operation(summary = "Upload a personal document",
            description = "Accepts PDF, JPG, PNG, TIFF, DOC, DOCX — max 10 MB; notes up to 2048 characters")
    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @com.example.hms.upload.UploadPolicy(com.example.hms.upload.UploadKind.PATIENT_DOCUMENT)
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientDocumentResponseDTO>> uploadDocument(
            Authentication auth,
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "documentType", required = false) String documentTypeStr,
            @RequestParam(required = false) String collectionDate,
            @RequestParam(required = false) String notes) throws IOException {
        PatientDocumentRequestDTO request = PatientDocumentRequestDTO.builder()
                .documentType(parseDocumentType(documentTypeStr))
                .collectionDate(parseCollectionDate(collectionDate))
                .notes(notes)
                .build();
        PatientDocumentResponseDTO result = documentService.uploadDocument(auth, file, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    /**
     * QA D128: a bad document type or date is the caller's mistake: 400 in their language,
     * never a 500 and never the Java enum's class name.
     */
    private static PatientDocumentType parseDocumentType(String raw) {
        // QA D1470: a missing type was a bare 400, with no field the reader could be told about.
        if (raw == null || raw.isBlank()) {
            throw new FieldBusinessException("documentType", "portal.document.typeRequired");
        }
        for (PatientDocumentType candidate : PatientDocumentType.values()) {
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw new FieldBusinessException("documentType", "portal.document.invalidType");
    }

    private static java.time.LocalDate parseCollectionDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(raw.trim());
        } catch (java.time.format.DateTimeParseException ex) {
            throw new BusinessException(MessageUtil.resolve("portal.document.invalidDate"));
        }
    }

    @Operation(summary = "List my uploaded documents")
    @GetMapping("/documents")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PatientDocumentResponseDTO>>> listDocuments(
            Authentication auth,
            @RequestParam(required = false) PatientDocumentType documentType,
            @PageableDefault(size = 20, sort = "createdAt", direction = org.springframework.data.domain.Sort.Direction.DESC) Pageable pageable) {
        Page<PatientDocumentResponseDTO> page = documentService.listDocuments(auth, documentType, pageable);
        return ResponseEntity.ok(ApiResponseWrapper.success(page));
    }

    @Operation(summary = "Get a single uploaded document")
    @GetMapping("/documents/{documentId}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientDocumentResponseDTO>> getDocument(
            Authentication auth, @PathVariable UUID documentId) {
        PatientDocumentResponseDTO doc = documentService.getDocument(auth, documentId);
        return ResponseEntity.ok(ApiResponseWrapper.success(doc));
    }

    @Operation(summary = "Delete an uploaded document")
    @DeleteMapping("/documents/{documentId}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Void>> deleteDocument(
            Authentication auth, @PathVariable UUID documentId) {
        documentService.deleteDocument(auth, documentId);
        return ResponseEntity.ok(ApiResponseWrapper.success(null));
    }

    @Operation(summary = "Download an uploaded document",
            description = "Authenticated, ownership-checked streaming — document bytes have "
                + "no public static mapping.")
    @GetMapping("/documents/{documentId}/download")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<org.springframework.core.io.Resource> downloadDocument(
            Authentication auth, @PathVariable UUID documentId) {
        PatientDocumentService.DocumentPayload payload = documentService.downloadDocument(auth, documentId);
        return com.example.hms.upload.UploadResponses.attachment(payload.contentType(), payload.displayName())
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(payload.resource());
    }

    // ── Notifications (Phase 3) ───────────────────────────────────────────

    @Operation(summary = "List my notifications",
            description = "Returns paginated notifications for the authenticated patient. Filter by read status.")
    @GetMapping("/notifications")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<Notification>>> getMyNotifications(
            Authentication auth,
            @RequestParam(required = false) Boolean read,
            @PageableDefault(size = 20) Pageable pageable) {
        return myNotificationPage(auth, read, null, pageable);
    }

    @Operation(summary = "Search my notifications",
            description = "The patient's notifications narrowed to the body's term; the read filter and the paging"
                + " stay in the query. The term never travels in the URL.")
    @com.example.hms.security.ReadsOnly("a search of the patient's own notifications, under POST so the typed term"
        + " stays out of the URL")
    @PostMapping("/notifications/term-search")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<Notification>>> termSearchMyNotifications(
            Authentication auth,
            @jakarta.validation.Valid @RequestBody
            com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO body,
            @RequestParam(required = false) Boolean read,
            @PageableDefault(size = 20) Pageable pageable) {
        return myNotificationPage(auth, read, body.term(), pageable);
    }

    private ResponseEntity<ApiResponseWrapper<Page<Notification>>> myNotificationPage(
            Authentication auth, Boolean read, String search, Pageable pageable) {
        String username = auth.getName();
        Page<Notification> page = notificationService.getNotificationsForUser(username, read, search, pageable);
        // In the reader's language, from Accept-Language (QA D665).
        java.util.Locale locale = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        return ResponseEntity.ok(ApiResponseWrapper.success(page.map(n -> notificationService.localize(n, locale))));
    }

    @Operation(summary = "Get unread notification count")
    @GetMapping("/notifications/unread-count")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Map<String, Long>>> getUnreadCount(Authentication auth) {
        String username = auth.getName();
        long count = notificationService.countUnreadForUser(username);
        return ResponseEntity.ok(ApiResponseWrapper.success(Map.of("unreadCount", count)));
    }

    @Operation(summary = "Mark a notification as read")
    @PutMapping("/notifications/{notificationId}/read")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Void>> markNotificationRead(
            Authentication auth, @PathVariable UUID notificationId) {
        // The caller's OWN notification only; someone else's answers exactly as
        // an unknown id, the same 404 as PUT /notifications/{id}/read. A
        // broadcast is never marked here (its one read flag is everyone's): it
        // answers 200 and is left as it is, as this endpoint always did.
        if (notificationService.markAsRead(notificationId, auth, false) == NotificationService.ReadOutcome.NOT_FOUND) {
            throw new ResourceNotFoundException("notification.notFound", notificationId);
        }
        return ResponseEntity.ok(ApiResponseWrapper.success(null));
    }

    @Operation(summary = "Mark all notifications as read")
    @PutMapping("/notifications/read-all")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Map<String, Integer>>> markAllNotificationsRead(Authentication auth) {
        int updated = notificationService.markAllReadForUser(auth.getName());
        return ResponseEntity.ok(ApiResponseWrapper.success(Map.of("updated", updated)));
    }

    @Operation(summary = "Get my notification preferences")
    @GetMapping("/notification-preferences")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<NotificationPreferenceDTO>>> getNotificationPreferences(
            Authentication auth) {
        // Resolve userId to fetch preferences
        List<NotificationPreferenceDTO> prefs = portalService.getMyNotificationPreferences(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(prefs));
    }

    @Operation(summary = "Update my notification preferences")
    @PutMapping("/notification-preferences")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<NotificationPreferenceDTO>>> updateNotificationPreferences(
            Authentication auth,
            @Valid @RequestBody List<NotificationPreferenceUpdateDTO> updates) {
        List<NotificationPreferenceDTO> prefs = portalService.updateMyNotificationPreferences(auth, updates);
        return ResponseEntity.ok(ApiResponseWrapper.success(prefs));
    }

    // ══════════════════════════════════════════════════════════════════════
    // MVP 4 — Pre-Visit Questionnaires & Pre-Check-In
    // ══════════════════════════════════════════════════════════════════════

    @Operation(summary = "Get questionnaires for an upcoming appointment",
            description = "Returns active questionnaires assigned to the appointment's hospital and department")
    @GetMapping("/appointments/{appointmentId}/questionnaires")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<QuestionnaireDTO>>> getQuestionnaires(
            Authentication auth, @PathVariable UUID appointmentId) {
        List<QuestionnaireDTO> questionnaires = portalService.getQuestionnairesForAppointment(auth, appointmentId);
        return ResponseEntity.ok(ApiResponseWrapper.success(questionnaires));
    }

    @Operation(summary = "Submit pre-check-in",
            description = "Patient submits demographics updates, questionnaire responses, and consent before their visit")
    @PostMapping("/appointments/{appointmentId}/pre-checkin")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PreCheckInResponseDTO>> submitPreCheckIn(
            Authentication auth,
            @PathVariable UUID appointmentId,
            @Valid @RequestBody PreCheckInRequestDTO dto) {
        // Ensure the path variable and body match
        dto.setAppointmentId(appointmentId);
        PreCheckInResponseDTO result = portalService.submitPreCheckIn(auth, dto);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(result));
    }

    // ══════════════════════════════════════════════════════════════════════
    // Medical & Family History
    // ══════════════════════════════════════════════════════════════════════

    @Operation(summary = "Get my medical history (diagnoses)")
    @GetMapping("/medical-history")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO>>> getMyMedicalHistory(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyMedicalHistory(auth)));
    }

    @Operation(summary = "Get my surgical history")
    @GetMapping("/surgical-history")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<com.example.hms.payload.dto.PatientSurgicalHistoryResponseDTO>>> getMySurgicalHistory(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMySurgicalHistory(auth)));
    }

    @Operation(summary = "Get my family history")
    @GetMapping("/family-history")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO>>> getMyFamilyHistory(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyFamilyHistory(auth)));
    }

    @Operation(summary = "Get my social history")
    @GetMapping("/social-history")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO>> getMySocialHistory(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMySocialHistory(auth)));
    }

    // ── Pharmacy payments / claims (patient self-service) ────────────────
    // IDOR-safe: patient ID is resolved from the JWT via portalService.resolvePatientId(auth).
    // The staff-facing endpoints in PharmacyPaymentController / PharmacyClaimController
    // explicitly exclude ROLE_PATIENT; patients must use these /me/patient routes instead.

    @Operation(summary = "List my pharmacy payments (self-service)")
    @GetMapping("/pharmacy/payments")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PharmacyPaymentResponseDTO>>> getMyPharmacyPayments(
            Authentication auth,
            @PageableDefault(size = 20) Pageable pageable) {
        UUID patientId = portalService.resolvePatientId(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(
                pharmacyPaymentService.listByPatientForSelf(patientId, pageable)));
    }

    @Operation(summary = "List my pharmacy insurance claims (self-service)")
    @GetMapping("/pharmacy/claims")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<Page<PharmacyClaimResponseDTO>>> getMyPharmacyClaims(
            Authentication auth,
            @PageableDefault(size = 20) Pageable pageable) {
        UUID patientId = portalService.resolvePatientId(auth);
        return ResponseEntity.ok(ApiResponseWrapper.success(
                pharmacyClaimService.listByPatientForSelf(patientId, pageable)));
    }

    // ── Patient education (self-service delivery) ────────────────────────
    // IDOR-safe: patient ID resolved from the JWT. The staff-facing
    // /patient-education endpoints exclude ROLE_PATIENT and take patientId as a
    // path variable; patients read their assigned material only through here,
    // and only material that has actually been assigned to them.
    // (That exclusion was a claim, not a fact, until 2026-08-21: the library
    // reads were isAuthenticated(), so any patient token could browse the
    // whole resource catalogue. They now carry explicit staff role lists.)

    @Operation(summary = "List the education resources assigned to me, with my progress")
    @GetMapping("/education")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PatientEducationItemDTO>>> getMyEducation(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(portalService.getMyEducation(auth)));
    }

    @Operation(summary = "Read one education resource assigned to me")
    @GetMapping("/education/{resourceId}")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientEducationItemDTO>> getMyEducationItem(
            Authentication auth, @PathVariable UUID resourceId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getMyEducationItem(auth, resourceId)));
    }

    @Operation(summary = "Record my progress, rating or understanding on assigned material")
    @PutMapping("/education/{resourceId}/progress")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientEducationItemDTO>> updateMyEducationProgress(
            Authentication auth,
            @PathVariable UUID resourceId,
            @Valid @RequestBody PatientEducationProgressUpdateDTO dto) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.updateMyEducationProgress(auth, resourceId, dto)));
    }

    @Operation(summary = "List the education questions I have asked")
    @GetMapping("/education/questions")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<List<PatientEducationQuestionResponseDTO>>> getMyEducationQuestions(
            Authentication auth) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                portalService.getMyEducationQuestions(auth)));
    }

    @Operation(summary = "Ask a question about my education material")
    @PostMapping("/education/questions")
    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    public ResponseEntity<ApiResponseWrapper<PatientEducationQuestionResponseDTO>> submitMyEducationQuestion(
            Authentication auth,
            @Valid @RequestBody PatientEducationQuestionSubmitDTO dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponseWrapper.success(
                portalService.submitMyEducationQuestion(auth, dto)));
    }

    /**
     * QA D5020 review of #1481: these lab reads answer the caller's own record (or one a patient granted them). In a
     * support session the caller is a super-admin acting as that patient, and the record is not theirs: they read
     * which tests and when, never the values. A patient's own read is unchanged.
     */
    static List<PatientLabResultResponseDTO> forSupportSession(List<PatientLabResultResponseDTO> results) {
        return ImpersonationContextHolder.isImpersonating() ? LabValueRedaction.patientLabResults(results) : results;
    }

    static HealthSummaryDTO forSupportSession(HealthSummaryDTO summary) {
        if (summary != null && ImpersonationContextHolder.isImpersonating()) {
            summary.setRecentLabResults(LabValueRedaction.patientLabResults(summary.getRecentLabResults()));
        }
        return summary;
    }
}
