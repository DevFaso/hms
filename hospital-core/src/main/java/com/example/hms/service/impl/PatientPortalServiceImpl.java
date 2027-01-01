package com.example.hms.service.impl;

import com.example.hms.service.support.EducationProgressRows;
import com.example.hms.service.support.LinkedPatientLookup;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EducationComprehensionStatus;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.education.EducationResource;
import com.example.hms.model.education.PatientEducationProgress;
import com.example.hms.model.education.PatientEducationQuestion;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.PatientInsurance;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PatientPrimaryCareResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignRequestDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.medication.PatientMedicationResponseDTO;
import com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.payload.dto.portal.CancelAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.CareTeamDTO;
import com.example.hms.payload.dto.portal.HealthSummaryDTO;
import com.example.hms.payload.dto.portal.HomeVitalReadingDTO;
import com.example.hms.payload.dto.portal.MedicationRefillRequestDTO;
import com.example.hms.payload.dto.portal.MedicationRefillResponseDTO;
import com.example.hms.payload.dto.portal.PatientProfileDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import com.example.hms.payload.dto.portal.PortalBookAppointmentRequestDTO;
import com.example.hms.payload.dto.education.PatientEducationQuestionResponseDTO;
import com.example.hms.payload.dto.portal.PatientEducationItemDTO;
import com.example.hms.payload.dto.portal.PatientEducationProgressUpdateDTO;
import com.example.hms.payload.dto.portal.PatientEducationQuestionSubmitDTO;
import com.example.hms.payload.dto.portal.ProxyGrantRequestDTO;
import com.example.hms.payload.dto.portal.ProxyResponseDTO;
import com.example.hms.payload.dto.portal.RescheduleAppointmentRequestDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.QuestionnaireRepository;
import com.example.hms.repository.QuestionnaireResponseRepository;
import com.example.hms.service.AppointmentService;
import com.example.hms.mapper.QuestionnaireMapper;
import com.example.hms.model.Questionnaire;
import com.example.hms.model.QuestionnaireResponse;
import com.example.hms.payload.dto.portal.QuestionnaireDTO;
import com.example.hms.payload.dto.portal.QuestionnaireSubmissionDTO;
import com.example.hms.payload.dto.portal.PreCheckInRequestDTO;
import com.example.hms.payload.dto.portal.PreCheckInResponseDTO;
import com.example.hms.service.BillingInvoiceService;
import com.example.hms.service.ConsultationService;
import com.example.hms.service.DischargeSummaryService;
import com.example.hms.service.EncounterService;
import com.example.hms.service.GeneralReferralService;
import com.example.hms.service.ImmunizationService;
import com.example.hms.service.PatientConsentService;
import com.example.hms.service.PatientLabResultService;
import com.example.hms.service.PatientMedicationService;
import com.example.hms.service.PatientPortalService;
import com.example.hms.service.PatientPrimaryCareService;
import com.example.hms.service.PatientVitalSignService;
import com.example.hms.service.PrescriptionService;
import com.example.hms.service.StaffAvailabilityService;
import com.example.hms.service.TreatmentPlanService;
import com.example.hms.service.EmailService;
import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.mapper.AppointmentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.RoleNames;

/**
 * Patient-portal service — resolves the authenticated user's Patient record
 * and delegates to existing clinical services using patient-scoped queries.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PatientPortalServiceImpl implements PatientPortalService {

    /**
     * V312: the booking confirmation SMS, queued in the patient notification
     * ledger once the booking commits. Setter-injected so unit tests that
     * build this service by constructor keep compiling; null there.
     */
    private com.example.hms.service.notification.PatientNotificationLedger notificationLedger;

    @org.springframework.beans.factory.annotation.Autowired
    void setNotificationLedger(com.example.hms.service.notification.PatientNotificationLedger notificationLedger) {
        this.notificationLedger = notificationLedger;
    }

    private com.example.hms.service.AuditEventLogService bookingAudit;

    @org.springframework.beans.factory.annotation.Autowired
    void setBookingAudit(com.example.hms.service.AuditEventLogService bookingAudit) {
        this.bookingAudit = bookingAudit;
    }

    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_APPOINTMENT_ID = "appointmentId";
    private static final String FIELD_DATE = "date";
    private static final String FIELD_HOSPITAL_ID = "hospitalId";
    private static final String FIELD_PRESCRIPTION_ID = "prescriptionId";


    /** The status of a running course, and of a live legacy diagnosis row. */
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String PROXY_VIEW_LAB_RESULTS = "VIEW_LAB_RESULTS";
    private static final String PROXY_VIEW_MEDICATIONS = "VIEW_MEDICATIONS";
    private static final String PROXY_VIEW_APPOINTMENTS = "VIEW_APPOINTMENTS";
    private static final String PROXY_VIEW_BILLING = "VIEW_BILLING";
    private static final String PROXY_VIEW_RECORDS = "VIEW_RECORDS";
    private static final String APPOINTMENT_NOT_FOUND_KEY = "appointment.notFound";
    private static final String PROVIDER_UNAVAILABLE_KEY = "portal.booking.providerUnavailable";
    /** QA D717: the only states a patient may still cancel or reschedule from the portal. */
    private static final Set<AppointmentStatus> PATIENT_CHANGEABLE_STATUSES = java.util.EnumSet.of(
            AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED,
            AppointmentStatus.PENDING, AppointmentStatus.RESCHEDULED);


    private static final String MSG_UNABLE_RESOLVE_USER = "patient.refill.decision.userUnresolved";
    private static final String MEDICATION_REFILL_NOTIFICATION_TYPE = "MEDICATION_REFILL";

    /**
     * Refill states that still count as "the patient is waiting on an answer".
     * PAUSED belongs here: a held request has not been decided, so letting the
     * patient file another would put two live requests on one prescription.
     */
    private static final List<RefillStatus> OPEN_REFILL_STATUSES =
            List.of(RefillStatus.REQUESTED, RefillStatus.PAUSED);

    /**
     * QA D3901: the laboratory's confirmed group beside the typed one. Optional for the hand-built services of the
     * unit tests (they get the declared group alone); in the application the bean always exists.
     */
    private com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBloodGroupStatus(com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus) {
        this.bloodGroupStatus = bloodGroupStatus;
    }

    private final PatientRepository patientRepository;
    private final com.example.hms.service.PatientAddressHistoryRecorder addressHistoryRecorder;
    private final com.example.hms.service.roi.RoiRequestService roiRequestService;
    private final com.example.hms.service.pro.ProResponseService proResponseService;
    private final com.example.hms.service.pro.ProInstrumentService proInstrumentService;
    private final PatientProxyRepository patientProxyRepository;
    private final ControllerAuthUtils authUtils;

    // Existing clinical services — we delegate, not duplicate
    private final PatientLabResultService labResultService;
    private final PatientMedicationService medicationService;
    private final PatientVitalSignService vitalSignService;
    private final PatientConsentService consentService;
    private final ImmunizationService immunizationService;
    private final BillingInvoiceService billingInvoiceService;
    private final EncounterService encounterService;
    private final PrescriptionService prescriptionService;
    private final AppointmentService appointmentService;
    private final ConsultationService consultationService;
    private final TreatmentPlanService treatmentPlanService;
    private final GeneralReferralService referralService;

    // Phase 2 additions
    private final AppointmentRepository appointmentRepository;
    private final AppointmentMapper appointmentMapper;
    private final com.example.hms.repository.PatientTreatmentConsentRepository treatmentConsentRepository;
    private final com.example.hms.service.TreatmentConsentService treatmentConsentService;
    private final PrescriptionRepository prescriptionRepository;
    /** QA D719 re-test: catalog-controlled morphine (tick false) was refillable. */
    private final com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;
    private final RefillRequestRepository refillRequestRepository;
    private final DischargeSummaryService dischargeSummaryService;
    private final PatientPrimaryCareService primaryCareService;
    private final com.example.hms.service.disclosure.DisclosureAccountingService disclosureAccountingService;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final HospitalRepository hospitalRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffRepository staffRepository;
    private final com.example.hms.repository.EncounterRepository encounterRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    /** QA D1590: the coverage the patient enters at pre-check-in, where the desk reads it. */
    private final com.example.hms.repository.PatientInsuranceRepository patientInsuranceRepository;
    private final StaffAvailabilityService staffAvailabilityService;
    private final com.example.hms.repository.UserRepository userRepository;
    private final com.example.hms.service.NotificationService notificationService;
    /** Staff mail only (the refill request to the care team); patient mail goes through the gate. */
    private final EmailService emailService;
    /** QA D2201: the patient's own cancel / reschedule e-mail honours their channel choice. */
    private final com.example.hms.service.notification.PatientMessageGate patientMessageGate;
    private final com.example.hms.service.scheduling.SlotInventoryService slotInventoryService;
    /** QA D1060 / D1063: the slot rules set the visit length and refuse a slot held for an offer. */
    private final com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;
    private final com.example.hms.service.webhook.WebhookPublisher webhookPublisher;
    /** The patient's stated language for the mails the portal sends them. */
    private final com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;

    // MVP 4 additions
    private final QuestionnaireRepository questionnaireRepository;
    private final QuestionnaireResponseRepository questionnaireResponseRepository;
    private final QuestionnaireMapper questionnaireMapper;

    // Medical & Family History
    private final com.example.hms.repository.PatientProblemRepository patientProblemRepository;
    private final com.example.hms.repository.PatientDiagnosisRepository patientDiagnosisRepository;
    private final com.example.hms.repository.PatientSurgicalHistoryRepository surgicalHistoryRepository;
    private final com.example.hms.repository.FamilyHistoryRepository familyHistoryRepository;
    private final com.example.hms.repository.SocialHistoryRepository socialHistoryRepository;
    private final com.example.hms.mapper.PatientSurgicalHistoryMapper surgicalHistoryMapper;
    private final com.example.hms.mapper.FamilyHistoryMapper familyHistoryMapper;
    private final com.example.hms.mapper.SocialHistoryMapper socialHistoryMapper;
    private final com.example.hms.config.AppointmentLinkProperties appointmentLinks;

    // Patient education (self-service delivery)
    private final com.example.hms.repository.PatientEducationProgressRepository educationProgressRepository;
    private final com.example.hms.repository.PatientEducationQuestionRepository educationQuestionRepository;
    private final com.example.hms.repository.EducationResourceRepository educationResourceRepository;
    private final com.example.hms.mapper.PatientEducationQuestionMapper educationQuestionMapper;

    /**
     * Owner decision 2026-12-26: a patient's education question is refused for now. A saved
     * question reaches nobody (no notification, no in-basket item, urgent or not), so accepting
     * one would tell the patient the care team was asked when it was not. Off by default;
     * switch on only once a question really reaches staff. Refused on the server because the
     * installed mobile apps keep posting; the questions already saved stay readable.
     */
    @org.springframework.beans.factory.annotation.Value("${hms.patient-education.questions-enabled:false}")
    private boolean educationQuestionsEnabled;
    private final MessageSource messageSource;
    /**
     * QA D1212 (round 24): the health summary's best-effort cards each read in
     * their own transaction, so a failed card never rolls back the page.
     */
    private final com.example.hms.service.support.IsolatedReads isolatedReads;
    /** QA D2730 (r65): what a proxy may read of the grantor's record. */
    private final com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;
    /** Policy 2026-11-20: carries the verified grant of a proxy read to the filter. */
    private final com.example.hms.service.recordaccess.ProxyReadScope proxyReadScope;

    /** QA D3451 (proxy-read part): the audit row of a read through family access; null in a hand-built test. */
    private com.example.hms.service.recordaccess.ProxyReadAudit proxyReadAudit;

    /** QA D4269: what a minor may do alone on their own account; null only in a hand-built test. */
    private com.example.hms.service.recordaccess.MinorPortalRightsGuard minorPortalRights;

    @org.springframework.beans.factory.annotation.Autowired
    public void setMinorPortalRights(com.example.hms.service.recordaccess.MinorPortalRightsGuard minorPortalRights) {
        this.minorPortalRights = minorPortalRights;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProxyReadAudit(com.example.hms.service.recordaccess.ProxyReadAudit proxyReadAudit) {
        this.proxyReadAudit = proxyReadAudit;
    }

    /**
     * QA D985: booking or cancelling the visit a recall asks for moves the
     * recall. Setter-injected (null in constructor-built unit tests).
     */
    private com.example.hms.service.scheduling.PatientRecallService recallService;

    @org.springframework.beans.factory.annotation.Autowired
    void setRecallService(com.example.hms.service.scheduling.PatientRecallService recallService) {
        this.recallService = recallService;
    }

    /** QA D4198 (r82): which orders had their first fill. Setter-injected; null in hand-built unit tests. */
    private com.example.hms.service.pharmacy.PrescriptionFirstFill firstFill;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFirstFill(com.example.hms.service.pharmacy.PrescriptionFirstFill firstFill) {
        this.firstFill = firstFill;
    }

    @org.springframework.beans.factory.annotation.Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    // ── Identity resolution ──────────────────────────────────────────────

    @Override
    public UUID resolvePatientId(Authentication auth) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        return LinkedPatientLookup.linkedPatient(patientRepository, userId)
                .map(Patient::getId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.portal.noRecord"));
    }

    @Override
    @Transactional(readOnly = true)
    public UUID resolveProxyRecordsPatientId(Authentication auth, UUID patientId) {
        return verifyProxyAccess(auth, patientId, PROXY_VIEW_RECORDS).getId();
    }

    // ── Profile ──────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public PatientProfileDTO getMyProfile(Authentication auth) {
        Patient patient = findPatient(auth);
        return withPortalRights(toProfileDTO(patient), patient);
    }

    /** QA D4269: what this account may do alone, so the screens hide or explain the rest. Own profile only. */
    private PatientProfileDTO withPortalRights(PatientProfileDTO profile, Patient patient) {
        if (minorPortalRights != null && profile != null) {
            profile.setPortalRights(minorPortalRights.rightsOf(patient));
        }
        return profile;
    }

    @Override
    @Transactional
    public PatientProfileDTO updateMyProfile(Authentication auth, PatientProfileUpdateDTO dto) {
        Patient patient = findPatient(auth);
        // The self-service path is a real address-write surface: it records
        // moves exactly like the staff paths (PR #550 review — the hook
        // originally lived only in PatientServiceImpl and this path
        // silently bypassed it).
        var before = addressHistoryRecorder.snapshot(patient);

        // Only update fields the patient is allowed to change. Phones and the
        // e-mail are identifiers: normalised, checked and refused with a
        // message, never stored as typed (QA D113: free text, another
        // patient's address, a blank phone failing as a 500).
        applySelfServiceIdentifiers(patient, dto);
        // QA D1471: the same rule as the patient's names; only a CHANGE is judged.
        com.example.hms.utility.PatientIdentityRules.requireNameWithLetters(
                "emergencyContactName", dto.getEmergencyContactName(), patient.getEmergencyContactName());
        com.example.hms.utility.PatientIdentityRules.requirePlaceWithLetters("city", dto.getCity(), patient.getCity());
        if (dto.getAddressLine1() != null)             patient.setAddressLine1(dto.getAddressLine1());
        if (dto.getAddressLine2() != null)             patient.setAddressLine2(dto.getAddressLine2());
        if (dto.getCity() != null)                     patient.setCity(dto.getCity());
        if (dto.getState() != null)                    patient.setState(dto.getState());
        if (dto.getZipCode() != null)                  patient.setZipCode(dto.getZipCode());
        if (dto.getCountry() != null)                  patient.setCountry(dto.getCountry());
        if (dto.getEmergencyContactName() != null)     patient.setEmergencyContactName(dto.getEmergencyContactName());
        if (dto.getEmergencyContactPhone() != null) {
            patient.setEmergencyContactPhone(selfServicePhone(patient, dto.getEmergencyContactPhone(), "emergencyContactPhone"));
        }
        if (dto.getEmergencyContactRelationship() != null)
            patient.setEmergencyContactRelationship(dto.getEmergencyContactRelationship());
        if (dto.getPreferredPharmacy() != null)        patient.setPreferredPharmacy(dto.getPreferredPharmacy());
        if (dto.getEthnicity() != null)                patient.setEthnicity(dto.getEthnicity());

        addressHistoryRecorder.recordIfMoved(patient, before);
        patient = patientRepository.save(patient);
        log.info("Patient {} updated their profile", patient.getId());
        return withPortalRights(toProfileDTO(patient), patient);
    }

    /** The phones and e-mail of a self-service edit: normalised, checked, never stored as typed. */
    private void applySelfServiceIdentifiers(Patient patient, PatientProfileUpdateDTO dto) {
        if (dto.getPhoneNumberPrimary() != null) {
            String primary = selfServicePhone(patient, dto.getPhoneNumberPrimary(), "phoneNumberPrimary");
            if (primary == null) {
                throw new com.example.hms.exception.FieldBusinessException("phoneNumberPrimary", "patient.phoneNumberPrimary.required");
            }
            UUID selfId = patient.getId();
            // Never single-result: two records may already share the number,
            // and keeping one's own (unchanged) number is never a conflict.
            if (!primary.equals(patient.getPhoneNumberPrimary())
                    && (patientRepository.existsByPhoneNumberPrimaryAndIdNot(primary, selfId)
                        || (patient.getUser() != null && userRepository.existsByPhoneNumberInAndIdNot(
                                com.example.hms.utility.PhoneNumbers.accountLookupForms(primary), patient.getUser().getId())))) {
                throw new com.example.hms.exception.FieldBusinessException("phoneNumberPrimary", "patient.profile.phone.taken");
            }
            // D-SMS-1: the record only. The sign-in phone moves through OwnAccountPhoneService, which
            // proves the new number with a code first and then writes this same value here.
            com.example.hms.service.PatientPrimaryPhoneService.writeRecordOnly(patient, primary);
        }
        if (dto.getPhoneNumberSecondary() != null) {
            patient.setPhoneNumberSecondary(selfServicePhone(patient, dto.getPhoneNumberSecondary(), "phoneNumberSecondary"));
        }
        if (dto.getEmail() != null) {
            patient.setEmail(selfServiceEmail(patient, dto.getEmail()));
        }
    }

    /**
     * A phone typed on the profile in E.164; blank is null; anything else is
     * refused. QA D1299: a number refused names the field it was typed in.
     */
    private static String selfServicePhone(Patient patient, String raw, String field) {
        if (raw.isBlank()) {
            return null;
        }
        String e164 = com.example.hms.utility.PhoneNumbers.toE164(
                raw, com.example.hms.utility.PhoneNumbers.callingCodeForCountry(patient.getCountry()));
        if (e164 == null) {
            throw new com.example.hms.exception.FieldBusinessException(field, "adminSignup.phoneNumber.invalid");
        }
        return e164;
    }

    /** Blank clears the address; one held by another patient or account is refused. */
    private String selfServiceEmail(Patient patient, String raw) {
        String email = raw.trim();
        if (email.isEmpty()) {
            return null;
        }
        // QA D1471: a@b was saved. An address stored before this rule stays, while other fields change.
        if (!email.equalsIgnoreCase(patient.getEmail()) && !com.example.hms.utility.EmailAddresses.isDeliverable(email)) {
            throw new com.example.hms.exception.FieldBusinessException("email", "patient.email.undeliverable");
        }
        // The signed-in patient always has an account (findPatient resolves it).
        boolean takenByAccount = patient.getUser() != null
                && userRepository.existsEmailOnOtherAccount(email, patient.getUser().getId());
        if (patientRepository.existsEmailOnOtherPatient(email, patient.getId()) || takenByAccount) {
            throw new com.example.hms.exception.FieldBusinessException("email", "user.update.email.taken");
        }
        return email;
    }

    // ── Release of information (Tier 2 item 39b) ────────────────────────

    @Override
    @Transactional
    public com.example.hms.payload.dto.roi.RoiRequestResponseDTO createRoiRequest(
            Authentication auth, com.example.hms.payload.dto.roi.RoiSelfRequestCreateDTO dto) {
        Patient patient = findPatient(auth);
        // Filed at the hospital the request names (checked against the
        // patient's registrations), else at the patient's own hospital: the
        // request lands on that facility's triage worklist. Never a guess.
        UUID hospitalId = writeHospitalFor(patient, dto.getHospitalId());
        return roiRequestService.createForSelf(patient, hospitalId, dto);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<com.example.hms.payload.dto.roi.RoiRequestResponseDTO> myRoiRequests(
            Authentication auth) {
        return roiRequestService.requestsForSelf(findPatient(auth));
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.service.roi.RoiRequestService.ApprovedCopy myApprovedRoiCopy(
            Authentication auth, UUID requestId) {
        return roiRequestService.copyForSelf(findPatient(auth), requestId);
    }

    // ── Standardized PRO screenings (Tier 2 item 47) ─────────────────────

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.pro.ProSelfReportDTO myScreenings(Authentication auth) {
        // The open postpartum plan picks the hospital, not the primary
        // registration: the plan may live at a hospital the patient joined later.
        return proResponseService.overviewForSelf(findPatient(auth));
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.pro.ProInstrumentViewDTO myScreeningInstrument(
            Authentication auth, String code, String language) {
        findPatient(auth);
        return proInstrumentService.render(code, language);
    }

    @Override
    @Transactional
    public com.example.hms.payload.dto.pro.ProSelfReportDTO.Entry submitScreening(
            Authentication auth, com.example.hms.payload.dto.pro.ProResponseCreateDTO dto) {
        // The /me surface takes neither a hospital nor an administration time
        // from the body; recordForSelf pins both (open plan, server clock).
        return proResponseService.recordForSelf(findPatient(auth), dto);
    }

    // ── Health summary (aggregated) ──────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public HealthSummaryDTO getHealthSummary(Authentication auth, Locale locale) {
        Patient patient = findPatient(auth);
        UUID patientId = patient.getId();
        // The patient's own chart, at every hospital that holds it (design
        // Q1): no hospital scope, ownership is the bound.
        UUID hospitalId = null;

        return HealthSummaryDTO.builder()
                .profile(toProfileDTO(patient))
                .recentLabResults(safeLabResults(patientId, hospitalId))
                .currentMedications(safeMedications(patientId, hospitalId))
                .recentVitals(safeVitals(patientId))
                .immunizations(safeImmunizations(patientId))
                .activeDiagnoses(activeDiagnosesOf(patientId))
                .allergies(splitToList(patient.getAllergies()))
                .chronicConditions(splitToList(patient.getChronicConditions()))
                .labResultTotal(safeCount("health summary lab result total",
                    () -> labResultService.countLabResultsForPatientPortal(patientId)))
                .medicationTotal(safeCount("health summary medication total",
                    () -> medicationService.countMedicationsForPatientPortal(patientId)))
                .build();
    }

    /**
     * QA D1214 (round 23): the patient's active diagnoses for "Pathologies
     * actives". The health summary never set the field, so the card was empty
     * for every patient. The doctor's diagnoses land in
     * {@code clinical.patient_problems} (ACTIVE); V14-era rows in
     * {@code patient_diagnoses} are read as the medical history reads them.
     * The patient's own record at every hospital (design Q1): no hospital
     * scope. The display text, the code when there is none; each once.
     */
    private List<String> activeDiagnosesOf(UUID patientId) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        // Partial availability, as the other cards of the summary: a failed
        // read is logged, never a broken page — and, QA D1212 (round 24),
        // never a rolled-back summary: the read has its own transaction.
        isolatedReads.attempt("health summary active diagnoses", () -> {
            if (patientProblemRepository != null) {
                patientProblemRepository.findByPatient_IdAndStatusOrderByCreatedAtDesc(
                        patientId, com.example.hms.enums.ProblemStatus.ACTIVE)
                    .forEach(p -> addDiagnosisLabel(out, p.getProblemDisplay(), p.getProblemCode()));
            }
            if (patientDiagnosisRepository != null) {
                patientDiagnosisRepository.findByPatient_IdOrderByDiagnosedAtDesc(patientId).stream()
                    .filter(d -> STATUS_ACTIVE.equalsIgnoreCase(d.getStatus()))
                    .forEach(d -> addDiagnosisLabel(out, d.getDescription(), d.getIcdCode()));
            }
        });
        return List.copyOf(out);
    }

    /**
     * QA D2730 (r65, High): « Pathologies actives » as a proxy reads it. Only
     * the problem list, and of it only the entries the proxy filter admits (a
     * problem's own tag, else the visit it was recorded in). The V14-era
     * {@code patient_diagnoses} rows name a diagnosis with no tag and no visit,
     * so nothing can say one is ordinary: a proxy gets none of them.
     */
    private List<String> activeDiagnosesForProxy(UUID grantorId) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        isolatedReads.attempt("proxy records active diagnoses", () -> {
            if (patientProblemRepository != null) {
                patientProblemRepository.findByPatient_IdAndStatusOrderByCreatedAtDesc(
                        grantorId, com.example.hms.enums.ProblemStatus.ACTIVE).stream()
                    .filter(proxyRecordFilter::admits)
                    .forEach(p -> addDiagnosisLabel(out, p.getProblemDisplay(), p.getProblemCode()));
            }
        });
        return List.copyOf(out);
    }

    /**
     * QA D2730: the grantor's profile as a proxy reads it - who the patient is
     * and how to reach them. The chronic conditions are free text that names
     * diagnoses (« VIH », « dépression ») with no tag, so they are left out.
     * QA D3901 (Rex P2): the blood group keeps its value (declared, the laboratory's, and whether they differ), never
     * the laboratory's provenance (which hospital grouped the patient, and when) nor any antibody.
     */
    private PatientProfileDTO proxyProfileOf(Patient grantor) {
        PatientProfileDTO profile = toProfileDTO(grantor);
        profile.setChronicConditions(null);
        profile.setBloodGroup(com.example.hms.service.transfusion.PatientBloodGroupStatusService.forProxy(
            profile.getBloodGroup()));
        return profile;
    }

    private static void addDiagnosisLabel(java.util.Set<String> out, String display, String code) {
        String label = display != null && !display.isBlank() ? display.trim() : code;
        if (label != null && !label.isBlank()) {
            out.add(label.trim());
        }
    }

    // ── Lab results ──────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getMyLabResults(Authentication auth, int limit) {
        Patient patient = findPatient(auth);
        // Own results at every hospital (design Q1); PatientChartAccess admits
        // the owner with no hospital.
        return labResultService.getLabResultsForPatientPortal(patient.getId(), null, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getMyLabResults(Authentication auth, int offset, int limit) {
        Patient patient = findPatient(auth);
        // QA D1213: every current result reachable, window by window.
        return labResultService.getLabResultsForPatientPortal(patient.getId(), offset, limit);
    }

    // ── Medications ──────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<PatientMedicationResponseDTO> getMyMedications(Authentication auth, int limit) {
        Patient patient = findPatient(auth);
        // Own medications at every hospital (design Q1): the portal variant
        // resolves the patient by ownership, so no hospital scope is needed.
        return medicationService.getMedicationsForPatientPortal(patient.getId(), null, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PatientMedicationResponseDTO> getMyMedicationsPage(Authentication auth, Pageable pageable) {
        return medicationService.getMedicationsPageForPatientPortal(findPatient(auth).getId(), pageable);
    }

    // ── Prescriptions ────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<PrescriptionResponseDTO> getMyPrescriptions(Authentication auth, Locale locale) {
        UUID patientId = resolvePatientId(auth);
        // Same DTO type as the clinician surface, rebuilt from the patient's fields: the
        // pharmacist-to-prescriber clarification exchange (gap G7), the verification workflow
        // and staff record ids are not on the patient's copy.
        return prescriptionService.getPrescriptionsForPortalPatient(patientId, locale).stream()
                .map(com.example.hms.service.support.PatientSafeView::prescription)
                .toList();
    }

    // ── Vital signs ──────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<PatientVitalSignResponseDTO> getMyVitals(Authentication auth, int limit) {
        UUID patientId = resolvePatientId(auth);
        return vitalSignService.getRecentVitalsForPatientPortal(patientId, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<PatientVitalSignResponseDTO> getMyVitalsPage(Authentication auth,
                                                                                            int page, int size) {
        UUID patientId = resolvePatientId(auth);
        return vitalSignService.getVitalsPageForPatientPortal(patientId, page, size);
    }

    // ── Encounters / visit history ───────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<EncounterResponseDTO> getMyEncounters(Authentication auth, Locale locale) {
        UUID patientId = resolvePatientId(auth);
        return encounterService.getEncountersForPortalPatient(patientId);
    }

    // ── Appointments ─────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getMyAppointments(Authentication auth, Locale locale) {
        UUID patientId = resolvePatientId(auth);
        String username = auth.getName();
        // QA D642: the patient reads these as a schedule — soonest first, by
        // date then start time (the web portal and the apps both list them as sent).
        List<AppointmentResponseDTO> appointments =
            new java.util.ArrayList<>(appointmentService.getAppointmentsByPatientId(patientId, locale, username));
        var hospitalIds = appointments.stream().map(AppointmentResponseDTO::getHospitalId)
            .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        var hospitals = new java.util.HashMap<UUID, Hospital>();
        hospitalRepository.findAllById(hospitalIds).forEach(h -> hospitals.put(h.getId(), h));
        var clock = java.time.Clock.systemDefaultZone();
        appointments.forEach(a -> a.setUpcoming(com.example.hms.service.PortalAppointmentTiming.isUpcoming(
            a, hospitals.get(a.getHospitalId()), clock)));
        appointments.sort(java.util.Comparator
            .comparing(AppointmentResponseDTO::getAppointmentDate,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
            .thenComparing(AppointmentResponseDTO::getStartTime,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        return appointments;
    }

    // ── Billing / invoices ───────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getMyInvoices(Authentication auth, Pageable pageable, Locale locale) {
        UUID patientId = resolvePatientId(auth);
        return billingInvoiceService.getInvoicesForPortalPatient(patientId, pageable, locale);
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO getMyInvoiceDetail(Authentication auth, UUID invoiceId) {
        return billingInvoiceService.getPortalInvoiceDetail(invoiceId, resolvePatientId(auth));
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.InvoicePdfResponseDTO getMyInvoicePdf(Authentication auth, UUID invoiceId, Locale locale) {
        return billingInvoiceService.getPortalInvoicePdf(invoiceId, resolvePatientId(auth), locale);
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.InvoicePdfResponseDTO getMyReceiptPdf(Authentication auth, UUID invoiceId,
                                                                             UUID paymentId, Locale locale) {
        return billingInvoiceService.getPortalReceiptPdf(invoiceId, paymentId, resolvePatientId(auth), locale);
    }

    // ── Pay an invoice ───────────────────────────────────────────────────

    @Override
    @Transactional
    public BillingInvoiceResponseDTO recordMyPayment(Authentication auth, UUID invoiceId,
            com.example.hms.payload.dto.portal.PatientPaymentRequestDTO payment, Locale locale) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        UUID patientId = resolvePatientId(auth);
        return billingInvoiceService.recordPatientPayment(invoiceId, patientId, userId, payment, locale);
    }

    // ── Consents ─────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<PatientConsentResponseDTO> getMyConsents(Authentication auth, Pageable pageable) {
        UUID patientId = resolvePatientId(auth);
        // QA D1960: the embedded chart without the care team's notes or why it is restricted.
        // QA D4281: the patient's own consents, at no hospital (a patient has no hospital scope).
        return consentService.getOwnConsents(patientId, pageable)
                .map(com.example.hms.service.support.PatientSafeView::consent);
    }

    // ── Immunizations ────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<ImmunizationResponseDTO> getMyImmunizations(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        // QA D1212 (round 24): the patient's own record at every hospital
        // (design Q1), as labs, medications and vitals already read it.
        return immunizationService.getImmunizationsForPatientPortal(patientId);
    }

    // ── Consultations ────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<ConsultationResponseDTO> getMyConsultations(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        return consultationService.getConsultationsForPortalPatient(patientId);
    }

    // ── Treatment plans ──────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<TreatmentPlanResponseDTO> getMyTreatmentPlans(Authentication auth, Pageable pageable) {
        UUID patientId = resolvePatientId(auth);
        return treatmentPlanService.listForPortalPatient(patientId, pageable);
    }

    // ── Referrals ────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<GeneralReferralResponseDTO> getMyReferrals(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        return referralService.getReferralsForPortalPatient(patientId);
    }

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 2 — Write / action endpoints ("Close the Functional Gaps")
    // ══════════════════════════════════════════════════════════════════════

    // ── Schedule own appointment ─────────────────────────────────────────

    @Override
    @Transactional
    public AppointmentResponseDTO scheduleMyAppointment(Authentication auth,
                                                        PortalBookAppointmentRequestDTO dto,
                                                        Locale locale) {
        UUID patientId = resolvePatientId(auth);
        Patient patientEntity = patientRepository.findById(patientId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));

        // Verify patient is registered at this hospital
        requireBookingRegistration(patientId, dto.getHospitalId());

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patientEntity);
        Hospital hospital = hospitalRepository.findClinicalById(dto.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", dto.getHospitalId()));

        Department department = departmentRepository.findById(dto.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("department.notFound", dto.getDepartmentId()));
        if (!department.getHospital().getId().equals(dto.getHospitalId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, MessageUtil.resolve("portal.booking.departmentOtherHospital"));
        }

        // Resolve staff — explicit pick or first available in department
        var bookingIdentity = com.example.hms.service.support.AppointmentBookingIdentity.portal(
            authUtils.resolveUserId(auth).orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER)), patientId, dto);
        var replay = bookingIdentity.replay(appointmentRepository);
        if (replay.isPresent()) {
            return appointmentMapper.toAppointmentResponseDTO(replay.get());
        }

        Staff staff;
        if (dto.getStaffId() != null) {
            staff = staffRepository.findByIdAndActiveTrue(dto.getStaffId())
                    .orElseThrow(() -> new ResourceNotFoundException("provider.notFound", dto.getStaffId()));
            if (!staff.getHospital().getId().equals(dto.getHospitalId())) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, MessageUtil.resolve("portal.booking.providerOtherHospital"));
            }
        } else {
            List<Staff> available = staffRepository.findActiveProvidersByHospitalAndDepartment(
                    dto.getHospitalId(), dto.getDepartmentId()).stream()
                    .filter(com.example.hms.service.support.ActivePractitionerGuard::isActive)
                    .toList();
            if (available.isEmpty()) {
                throw new BusinessException(MessageUtil.resolve("portal.booking.noProvider"));
            }
            // QA D1093: "any clinician" is a clinician whose published slot
            // starts then, never the first provider of the list whatever their rota.
            staff = clinicianWithPublishedSlot(available, dto);
        }

        // QA r111 P3-01: a practitioner whose hospital access was withdrawn is not booked.
        // Under the staff row's lock, checked again as the database has them now (review of #1732).
        com.example.hms.service.support.ActivePractitionerGuard.requireUnderLock(staffRepository, staff,
                dto.getHospitalId(), "staffId");
        java.time.LocalDateTime requestedStart = java.time.LocalDateTime.of(dto.getDate(), dto.getStartTime());
        // QA D1093: a patient's own booking takes exactly one published, free
        // slot of the clinician, at this hospital and department. The time
        // input took any minute, so a 10:10 booking straddled two slots and a
        // weekend or an afternoon with no session was booked.
        com.example.hms.model.scheduling.AppointmentSlot slot = slotPolicy.requirePublishedFreeSlot(
                staff.getId(), requestedStart, dto.getHospitalId(), dto.getDepartmentId());
        // QA D1060: the slot decides how long the visit lasts, never the
        // patient: any end time the client sends is ignored.
        java.time.LocalTime endTime = slot.getEndAt().toLocalTime();
        java.time.LocalDateTime requestedEnd = slot.getEndAt();

        // QA D978: a patient books a future time within the patient booking day.
        com.example.hms.service.AppointmentSlotRules.requirePatientBookable(
                requestedStart, requestedEnd, nowAt(department.getHospital()));

        // Staff availability check
        if (!staffAvailabilityService.isStaffAvailable(staff.getId(), requestedStart)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_DATE, MessageUtil.resolve(PROVIDER_UNAVAILABLE_KEY));
        }

        // QA D1063: a slot held for a waitlist offer is not given to anyone else.
        slotPolicy.requireNoLiveHold(staff.getId(), requestedStart, requestedEnd);

        // Overlap check. QA D937: a cancelled booking or a no-show frees its slot.
        boolean hasConflict = com.example.hms.service.AppointmentSlotRules.overlapsHeldSlot(
                com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, staff.getId(), dto.getDate(), null),
                null, requestedStart, requestedEnd);
        if (hasConflict) {
            throw new BusinessException(MessageUtil.resolve("portal.booking.providerBusy"));
        }

        // Resolve the staff's role assignment for this hospital
        UserRoleHospitalAssignment assignment = assignmentRepository
                .findActiveStaffAssignment(staff.getUser().getId(), hospital.getId())
                .orElseThrow(() -> new BusinessException(MessageUtil.resolve(PROVIDER_UNAVAILABLE_KEY)));

        // Create the appointment
        Appointment appointment = new Appointment();
        appointment.setPatient(patientEntity);
        appointment.setStaff(staff);
        appointment.setHospital(hospital);
        appointment.setDepartment(department);
        appointment.setAppointmentDate(dto.getDate());
        appointment.setStartTime(dto.getStartTime());
        appointment.setEndTime(endTime);
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setReason(dto.getReason());
        appointment.setNotes(dto.getNotes());
        appointment.setCreatedBy(patientEntity.getUser());
        appointment.setAssignment(assignment);

        bookingIdentity.stamp(appointment);
        Appointment saved = appointmentRepository.save(appointment);
        appointmentRepository.flush();
        // QA D1093: the slot is taken, so nobody else is offered it.
        slotPolicy.takeSlot(slot, saved);
        com.example.hms.service.CommittedActivityAudit.booked(bookingAudit, saved);
        // V312: the booking confirmation SMS (sent by the ledger, after commit).
        if (notificationLedger != null) {
            notificationLedger.confirmBooking(saved);
        }
        // QA D985: a recall the patient answers by booking is scheduled.
        if (recallService != null) {
            recallService.scheduleOpenRecallFor(saved, null);
        }
        log.info("Patient {} self-scheduled appointment {} at hospital {} department {}",
                patientId, saved.getId(), hospital.getName(), department.getName());

        return appointmentMapper.toAppointmentResponseDTO(saved);
    }

    /**
     * QA D1093: the bookable clinician of the department whose published,
     * free slot starts at the requested time, in rota order. No such slot is
     * the same refusal as a picked clinician with none.
     */
    private Staff clinicianWithPublishedSlot(List<Staff> available, PortalBookAppointmentRequestDTO dto) {
        java.time.LocalDateTime start = java.time.LocalDateTime.of(dto.getDate(), dto.getStartTime());
        java.util.Map<UUID, com.example.hms.model.scheduling.AppointmentSlot> slotted = new java.util.HashMap<>();
        for (com.example.hms.model.scheduling.AppointmentSlot s : slotPolicy.offerableAt(dto.getDepartmentId(), start)) {
            slotted.putIfAbsent(s.getStaff().getId(), s);
        }
        return available.stream()
                .filter(st -> slotted.containsKey(st.getId()))
                .filter(st -> !com.example.hms.service.AppointmentSlotRules.overlapsHeldSlot(
                        com.example.hms.service.support.ClinicianBookings.onDay(appointmentRepository, st.getId(), dto.getDate(), null),
                        null, start, slotted.get(st.getId()).getEndAt()))
                .findFirst()
                .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException("startTime", "portal.booking.notAPublishedSlot"));
    }

    /**
     * QA D1093: the published slots a patient may take on {@code date}:
     * generated, free now, in the future at the hospital's clock, within the
     * patient booking day, and with no other booking of the clinician over
     * them ({@code movingAppointmentId}, when set, is the visit being moved,
     * which never blocks itself). The portal offers exactly these; the
     * booking and the reschedule refuse anything else.
     */
    private List<Map<String, Object>> openSlotsFor(UUID hospitalId, UUID departmentId, UUID staffId,
                                                   java.time.LocalDate date, UUID movingAppointmentId,
                                                   java.time.LocalDateTime hospitalNow) {
        if (date == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_DATE, "portal.booking.dateRequired");
        }
        java.util.Set<UUID> bookable = staffId != null ? null
                : staffRepository.findActiveProvidersByHospitalAndDepartment(hospitalId, departmentId).stream()
                        .map(Staff::getId).collect(java.util.stream.Collectors.toSet());
        Map<UUID, List<Appointment>> booked = new java.util.HashMap<>();
        return slotPolicy.openOn(hospitalId, departmentId, staffId, date, hospitalNow)
                .stream()
                .filter(s -> s.getStaff() != null && (bookable == null || bookable.contains(s.getStaff().getId())))
                .filter(s -> com.example.hms.service.AppointmentSlotRules.isPatientBookable(
                        s.getStartAt(), s.getEndAt(), hospitalNow))
                .filter(s -> !com.example.hms.service.AppointmentSlotRules.overlapsHeldSlot(
                        booked.computeIfAbsent(s.getStaff().getId(),
                                id -> com.example.hms.service.support.ClinicianBookings.onDay(appointmentRepository, id, date, null)),
                        movingAppointmentId, s.getStartAt(), s.getEndAt()))
                .map(s -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("slotId", s.getId());
                    m.put("staffId", s.getStaff().getId());
                    m.put("staffName", s.getStaff().getName());
                    m.put(FIELD_DATE, s.getSlotDate());
                    m.put("startTime", s.getStartAt().toLocalTime());
                    m.put("endTime", s.getEndAt().toLocalTime());
                    return m;
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getOpenSlots(Authentication auth, UUID hospitalId, UUID departmentId,
                                                  UUID staffId, java.time.LocalDate date) {
        requireActiveRegistration(auth, hospitalId);
        Department department = departmentRepository.findById(departmentId)
                .orElseThrow(() -> new ResourceNotFoundException("department.notFound", departmentId));
        if (department.getHospital() == null || !hospitalId.equals(department.getHospital().getId())) {
            throw new ResourceNotFoundException("department.notFound", departmentId);
        }
        return openSlotsFor(hospitalId, departmentId, staffId, date, null, nowAt(department.getHospital()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getRescheduleSlots(Authentication auth, UUID appointmentId,
                                                        java.time.LocalDate date) {
        UUID patientId = resolvePatientId(auth);
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointmentId));
        requirePatientOwnership(appointment, patientId);
        if (appointment.getStaff() == null || appointment.getHospital() == null) {
            return List.of();
        }
        return openSlotsFor(appointment.getHospital().getId(), null, appointment.getStaff().getId(), date,
                appointment.getId(), nowAt(appointment.getHospital()));
    }

    // ── Booking-form lookups ─────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getMyHospitals(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        List<PatientHospitalRegistration> registrations =
                registrationRepository.findByPatientId(patientId).stream()
                        .filter(PatientHospitalRegistration::isActive)
                        .toList();
        return registrations.stream()
                .map(r -> {
                    Hospital h = r.getHospital();
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("id", h.getId());
                    m.put("name", h.getName());
                    m.put("address", h.getAddress());
                    // QA r65 D2731: whom to call when the hospital offers nothing to book online.
                    m.put("phoneNumber", h.getPhoneNumber());
                    return m;
                })
                .toList();
    }

    /**
     * QA D128: the booking lookups answer only for a hospital the patient is actively
     * registered at — the same list {@link #getMyHospitals} offers. Anything else is 404,
     * so another hospital's departments and staff are not listed to a stranger.
     */
    private void requireActiveRegistration(Authentication auth, UUID hospitalId) {
        UUID patientId = resolvePatientId(auth);
        if (hospitalId == null
                || registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId).isEmpty()) {
            throw new ResourceNotFoundException("hospital.notFound", hospitalId);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getDepartmentsForHospital(Authentication auth, UUID hospitalId) {
        requireActiveRegistration(auth, hospitalId);
        // QA D169: only departments where someone can actually be booked.
        java.util.Set<UUID> bookable = staffRepository.findDepartmentIdsWithActiveProviders(hospitalId);
        List<Department> departments = departmentRepository.findByHospitalId(hospitalId).stream()
                .filter(d -> bookable.contains(d.getId()))
                .toList();
        if (departments.isEmpty()) {
            return List.of();
        }
        // QA r65 D2731: whether each one has a published slot still to come, on the
        // hospital's own clock, so the form can say so before the patient tries date after date.
        java.util.Set<UUID> withSlots = slotPolicy.departmentsWithOpenSlots(
                hospitalId, nowAt(departments.get(0).getHospital()));
        return departments.stream()
                .map(d -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("id", d.getId());
                    m.put("name", d.getName());
                    m.put("hasOpenSlots", withSlots.contains(d.getId()));
                    return m;
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getProvidersForDepartment(Authentication auth, UUID hospitalId, UUID departmentId) {
        requireActiveRegistration(auth, hospitalId);
        return staffRepository.findActiveProvidersByHospitalAndDepartment(hospitalId, departmentId).stream()
                .map(s -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("id", s.getId());
                    m.put("name", s.getName());
                    if (s.getUser() != null) {
                        String fullName = (s.getUser().getFirstName() != null ? s.getUser().getFirstName() : "")
                                + " " + (s.getUser().getLastName() != null ? s.getUser().getLastName() : "");
                        m.put("fullName", fullName.trim());
                    }
                    if (s.getAssignment() != null && s.getAssignment().getRole() != null) {
                        // Bare token (DOCTOR, not ROLE_DOCTOR) or null, as every read path sends it.
                        m.put("role", RoleNames.bareRole(s.getAssignment().getRole().getName()));
                    }
                    return m;
                })
                .toList();
    }

    // ── Cancel own appointment ───────────────────────────────────────────

    @Override
    @Transactional
    public AppointmentResponseDTO cancelMyAppointment(Authentication auth,
                                                      CancelAppointmentRequestDTO dto,
                                                      Locale locale) {
        UUID patientId = resolvePatientId(auth);
        Appointment appointment = appointmentRepository.findById(dto.getAppointmentId())
                .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, dto.getAppointmentId()));

        requirePatientOwnership(appointment, patientId);

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.alreadyCancelled");
        }
        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.cancel.completed");
        }
        // QA D717: once the patient has arrived (CHECKED_IN / IN_PROGRESS) or
        // the visit is closed out (NO_SHOW, FAILED), the portal must not cancel:
        // the encounter is already open at the desk. Only a not-yet-started
        // booking is the patient's to cancel.
        if (!PATIENT_CHANGEABLE_STATUSES.contains(appointment.getStatus())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.patient.notChangeable");
        }

        appointment.setStatus(AppointmentStatus.CANCELLED);
        // QA D1126: the patient's own reason, when given, is kept like the desk's.
        // Optional here on purpose: the shipped iOS app labels it "Reason
        // (optional)", and the patient is the author of the cancellation.
        // QA D1196 (round 22): the reason is data, in its own column, and every
        // reader labels it in their own language. It was also appended to the
        // notes as "Patient cancelled: ...", in English for good.
        appointment.setStatusReason(patientReason(dto.getReason()));
        appointmentRepository.save(appointment);
        // The appointment owns its slot (P3 #22): a patient cancelling from the
        // portal frees the time for the next patient just like a desk cancel.
        slotInventoryService.releaseForAppointment(appointment.getId());
        // QA D985: the recall this visit answered is open again.
        if (recallService != null) {
            recallService.reopenRecallsOf(appointment.getId());
        }
        // Outbound webhooks (Tier 2 item 45): the portal cancel is its own
        // write path - a subscriber must see it like a desk cancel.
        if (appointment.getHospital() != null) {
            webhookPublisher.publish(appointment.getHospital().getId(),
                com.example.hms.enums.platform.WebhookEventType.APPOINTMENT_CANCELLED,
                "Appointment", appointment.getId());
        }
        log.info("Patient {} cancelled appointment {}", patientId, appointment.getId());

        // ── Send cancellation email to patient ──
        sendCancellationEmail(appointment);

        return appointmentMapper.toAppointmentResponseDTO(appointment);
    }

    /** The status a visit the patient moves lands on: SCHEDULED, a tentative PENDING one staying PENDING. */
    private static AppointmentStatus movedStatus(AppointmentStatus current) {
        return current == AppointmentStatus.PENDING ? AppointmentStatus.PENDING : AppointmentStatus.SCHEDULED;
    }

    /**
     * QA D1196 (round 22): the patient's own reason for a cancel or a move, as
     * data: trimmed, null when blank. The request DTOs cap it at 500, the
     * status_reason column's length.
     */
    static String patientReason(String reason) {
        return reason == null || reason.isBlank() ? null : reason.trim();
    }

    /**
     * The wall-clock time at the hospital (its organisation's zone, else the
     * server's): a patient's "past" slot is judged on the hospital's clock,
     * not the server's (QA D978, review round 8).
     */
    private static java.time.LocalDateTime nowAt(com.example.hms.model.Hospital hospital) {
        return com.example.hms.utility.HospitalCalendar.now(hospital);
    }

    // ── Reschedule own appointment ───────────────────────────────────────

    /** A completed, cancelled or already-arrived visit is not moved by the patient (QA D717 sibling). */
    private static void requirePatientReschedulable(Appointment appointment) {
        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.reschedule.completed");
        }
        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.reschedule.cancelled");
        }
        if (!PATIENT_CHANGEABLE_STATUSES.contains(appointment.getStatus())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "appointment.patient.notChangeable");
        }
    }

    /** QA D978 / D937: the clinician works at the new time and has no other booking over it. */
    private void requireProviderFreeForMove(Appointment appointment, java.time.LocalDateTime newStart,
                                            java.time.LocalDateTime newEnd) {
        UUID staffId = appointment.getStaff().getId();
        if (!staffAvailabilityService.isStaffAvailable(staffId, newStart)) {
            throw new com.example.hms.exception.FieldBusinessException("newDate", MessageUtil.resolve(PROVIDER_UNAVAILABLE_KEY));
        }
        if (com.example.hms.service.AppointmentSlotRules.overlapsHeldSlot(
                com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, staffId, newStart.toLocalDate(),
                    appointment.getId()),
                appointment.getId(), newStart, newEnd)) {
            throw new com.example.hms.exception.FieldBusinessException("newDate", MessageUtil.resolve("portal.booking.providerBusy"));
        }
    }

    @Override
    @Transactional
    public AppointmentResponseDTO rescheduleMyAppointment(Authentication auth,
                                                          RescheduleAppointmentRequestDTO dto,
                                                          Locale locale) {
        UUID patientId = resolvePatientId(auth);
        Appointment appointment = appointmentRepository.findById(dto.getAppointmentId())
                .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, dto.getAppointmentId()));

        requirePatientOwnership(appointment, patientId);
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(appointment.getPatient());
        requirePatientReschedulable(appointment);
        // QA D1495: refused as the patient's own booking is, once the desk has deactivated the registration.
        refuseDeactivatedRegistration(patientId, appointment);
        java.time.LocalDateTime newStart = java.time.LocalDateTime.of(dto.getNewDate(), dto.getNewStartTime());
        // QA D1093: the new time is a published, free slot of the same
        // clinician at the same hospital, as a new booking must be.
        com.example.hms.model.scheduling.AppointmentSlot newSlot = slotPolicy.requirePublishedFreeSlot(
                appointment.getStaff() != null ? appointment.getStaff().getId() : null, newStart,
                appointment.getHospital() != null ? appointment.getHospital().getId() : null, null);
        // QA D1060: the slot sets the length at the new time; the patient
        // never chooses it (the dialog's free end field saved 08:20-09:20).
        java.time.LocalTime newEndTime = newSlot.getEndAt().toLocalTime();
        // QA D978 / D937: the new slot obeys the same rules as a new booking:
        // in the future, within the patient booking day, and free.
        java.time.LocalDateTime newEnd = newSlot.getEndAt();
        com.example.hms.service.AppointmentSlotRules.requirePatientBookable(
                newStart, newEnd, nowAt(appointment.getHospital()));
        if (appointment.getStaff() != null) {
            // QA r111 P3-01 (review of #1732, round 14): the visit is not moved to a new time with a practitioner
            // who has left; checked under their lock, read fresh, as a new booking is.
            com.example.hms.service.support.ActivePractitionerGuard.requireUnderLock(
                staffRepository, appointment.getStaff(),
                appointment.getHospital() != null ? appointment.getHospital().getId() : null, "newDate");
            requireProviderFreeForMove(appointment, newStart, newEnd);
            // QA D1063: nor onto a slot held for a waitlist offer.
            slotPolicy.requireNoLiveHold(appointment.getStaff().getId(), newStart, newEnd);
        }

        appointment.setAppointmentDate(dto.getNewDate());
        appointment.setStartTime(dto.getNewStartTime());
        appointment.setEndTime(newEndTime);
        // QA D977: a moved appointment is booked at its new time, exactly as the
        // desk reschedule lands it (SCHEDULED). RESCHEDULED marks a superseded
        // booking; parking the moved one there hid its pre-check-in and its
        // reminders' status checks treated it as a different state. A tentative
        // booking (PENDING, the check-out follow-up of QA D526) stays tentative:
        // moving it is not the clinic confirming it (review round 13).
        appointment.setStatus(movedStatus(appointment.getStatus()));
        // QA D1196 (round 22): the patient's reason for the move is stored as
        // data (the status reason the appointment screens label in the reader's
        // language), never glued into the notes as "Patient rescheduled: ...".
        // No reason given: the previous status reason does not describe this move.
        appointment.setStatusReason(patientReason(dto.getReason()));
        // QA D1429: the visit now sits on a published slot: it is no longer overbooked.
        appointment.setOverbookReason(null);
        appointmentRepository.save(appointment);
        // QA D1093: the old slot goes back on offer and the new one is taken.
        slotInventoryService.releaseForAppointment(appointment.getId());
        slotPolicy.takeSlot(newSlot, appointment);
        // Outbound webhooks (Tier 2 item 45): same rule as the desk path.
        if (appointment.getHospital() != null) {
            webhookPublisher.publish(appointment.getHospital().getId(),
                com.example.hms.enums.platform.WebhookEventType.APPOINTMENT_RESCHEDULED,
                "Appointment", appointment.getId());
        }
        log.info("Patient {} rescheduled appointment {} to {}", patientId, appointment.getId(), dto.getNewDate());

        // ── Send reschedule confirmation email to patient ──
        sendRescheduleEmail(appointment);

        return appointmentMapper.toAppointmentResponseDTO(appointment);
    }

    // ── Record home vital sign ───────────────────────────────────────────

    @Override
    @Transactional
    public PatientVitalSignResponseDTO recordHomeVital(Authentication auth, HomeVitalReadingDTO dto) {
        Patient patient = findPatient(auth);
        UUID userId = patient.getUser().getId();

        PatientVitalSignRequestDTO vitalRequest = PatientVitalSignRequestDTO.builder()
                .source("PATIENT_REPORTED")
                .temperatureCelsius(dto.getTemperatureCelsius())
                .heartRateBpm(dto.getHeartRateBpm())
                .respiratoryRateBpm(dto.getRespiratoryRateBpm())
                .systolicBpMmHg(dto.getSystolicBpMmHg())
                .diastolicBpMmHg(dto.getDiastolicBpMmHg())
                .spo2Percent(dto.getSpo2Percent())
                .bloodGlucoseMgDl(dto.getBloodGlucoseMgDl())
                .weightKg(dto.getWeightKg())
                .heightCm(dto.getHeightCm())
                .bodyPosition(dto.getBodyPosition())
                .notes(dto.getNotes())
                .recordedAt(dto.getRecordedAt() != null ? dto.getRecordedAt() : java.time.LocalDateTime.now())
                .build();

        log.info("Patient {} recording home vital", patient.getId());
        PatientVitalSignResponseDTO recorded = vitalSignService.recordVital(patient.getId(), vitalRequest, userId);
        // QA D1564: the newborn warnings are written for clinicians (and reach them as notices);
        // a parent's home reading does not get the clinical wording back.
        if (recorded != null) {
            recorded.setNewbornAlerts(null);
        }
        return recorded;
    }

    // ── Request medication refill ────────────────────────────────────────

    @Override
    @Transactional
    public MedicationRefillResponseDTO requestMedicationRefill(Authentication auth,
                                                               MedicationRefillRequestDTO dto) {
        Patient patient = findPatient(auth);

        Prescription prescription = prescriptionRepository.findById(dto.getPrescriptionId())
                .orElseThrow(() -> new ResourceNotFoundException("prescription.notFound", dto.getPrescriptionId()));

        // Verify the prescription belongs to this patient. Another patient's
        // answers exactly as a missing one: a 403 here told a patient which
        // prescription ids exist.
        if (!prescription.getPatient().getId().equals(patient.getId())) {
            throw new ResourceNotFoundException("prescription.notFound", dto.getPrescriptionId());
        }

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // Refuse up front what approval would refuse anyway. Without this the
        // patient's request is accepted, the whole care team is emailed, and the
        // prescriber only discovers the prescription is dead when they try to
        // approve it.
        // QA D813: a controlled medicine says so. It used to share the "no renewals left"
        // message, which told a patient with renewals on paper the wrong reason.
        if (controlledResolver.isControlled(prescription)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_PRESCRIPTION_ID, "patient.refill.controlled");
        }
        if (!prescription.allowsRefill()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_PRESCRIPTION_ID, "patient.refill.notRefillable");
        }
        // QA D4198 (r82): a renewal renews a fill; an order with no fill yet is filled, not renewed.
        if (firstFill != null && !firstFill.filled(prescription)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_PRESCRIPTION_ID, "patient.refill.notFilledYet");
        }

        // One open request per prescription. There was no guard at all, so a
        // patient tapping twice fired a second care-team email and a second row
        // in every prescriber's clinical inbox for the same medication.
        refillRequestRepository
                .findFirstByPrescription_IdAndPatient_IdAndStatusInOrderByCreatedAtDesc(
                        prescription.getId(), patient.getId(), OPEN_REFILL_STATUSES)
                .ifPresent(open -> {
                    // QA D743: localised (the French portal showed English).
                    throw new com.example.hms.exception.FieldBusinessException(FIELD_PRESCRIPTION_ID, 
                            open.getStatus() == RefillStatus.PAUSED
                                    ? "patient.refill.onHold"
                                    : "patient.refill.alreadyPending");
                });

        RefillRequest refill = RefillRequest.builder()
                .patient(patient)
                .prescription(prescription)
                .status(RefillStatus.REQUESTED)
                .preferredPharmacy(dto.getPreferredPharmacy())
                .patientNotes(dto.getNotes())
                .build();

        refill = refillRequestRepository.save(refill);
    notifyCareTeamForRefillRequest(refill);
        log.info("Patient {} requested refill {} for prescription {}",
                patient.getId(), refill.getId(), prescription.getId());
        return toRefillResponseDTO(refill);
    }

    // ── View my refill requests ──────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Page<MedicationRefillResponseDTO> getMyRefills(Authentication auth, Pageable pageable) {
        UUID patientId = resolvePatientId(auth);
        return refillRequestRepository.findByPatientId(patientId, pageable)
                .map(this::toRefillResponseDTO);
    }

    // ── Cancel a pending refill request ──────────────────────────────────

    @Override
    @Transactional
    public MedicationRefillResponseDTO cancelMyRefill(Authentication auth, UUID refillId) {
        UUID patientId = resolvePatientId(auth);

        RefillRequest refill = refillRequestRepository.findById(refillId)
                .orElseThrow(() -> new ResourceNotFoundException("refillRequest.notFound", refillId));

        if (!refill.getPatient().getId().equals(patientId)) {
            // Another patient's request answers exactly as a missing one.
            throw new ResourceNotFoundException("refillRequest.notFound", refillId);
        }
        // A request the provider has put on hold has not been decided yet, so the
        // patient can still withdraw it.
        if (refill.getStatus() != RefillStatus.REQUESTED && refill.getStatus() != RefillStatus.PAUSED) {
            // QA D1187 class (round 22): a key, in the reader's language.
            throw new BusinessException("patient.refill.cancel.notPending");
        }

        refill.setStatus(RefillStatus.CANCELLED);
        refillRequestRepository.save(refill);
        log.info("Patient {} cancelled refill request {}", patientId, refillId);
        return toRefillResponseDTO(refill);
    }

    // ── After-visit summaries (discharge summaries) ──────────────────────

    @Override
    @Transactional
    public List<DischargeSummaryResponseDTO> getMyAfterVisitSummaries(Authentication auth, Locale locale) {
        UUID patientId = resolvePatientId(auth);
        return dischargeSummaryService.getDischargeSummariesForPortalPatient(patientId);
    }

    // ── Care team ────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public CareTeamDTO getMyCareTeam(Authentication auth) {
        UUID patientId = resolvePatientId(auth);

        // QA D1850: every link at every hospital that registers the patient, whatever hospital
        // the request names; one current link per hospital since #1096.
        List<PatientPrimaryCareResponseDTO> links = primaryCareService.getOwnPrimaryCareLinks(patientId);

        // The entries carry a hospital id only; one lookup names them all, so
        // the patient reads where their doctor practises, not a blank line.
        Set<UUID> hospitalIds = new java.util.HashSet<>();
        links.stream().map(PatientPrimaryCareResponseDTO::getHospitalId)
                .filter(java.util.Objects::nonNull).forEach(hospitalIds::add);
        Map<UUID, String> hospitalNames = hospitalIds.isEmpty() ? Map.of()
                : hospitalRepository.findAllById(hospitalIds).stream()
                        .collect(java.util.stream.Collectors.toMap(Hospital::getId, Hospital::getName, (a, b) -> a));

        List<CareTeamDTO.PrimaryCareEntry> history = links.stream()
                .map(pcp -> toCareTeamEntry(pcp, hospitalNames))
                .toList();
        List<CareTeamDTO.PrimaryCareEntry> currentPcps = history.stream()
                .filter(CareTeamDTO.PrimaryCareEntry::isCurrent)
                .toList();

        return CareTeamDTO.builder()
                // Kept for the native apps, which read one doctor: the newest current link.
                .primaryCare(currentPcps.isEmpty() ? null : currentPcps.get(0))
                .primaryCares(currentPcps)
                .primaryCareHistory(history)
                .visitClinicians(visitClinicians(patientId))
                .build();
    }

    // ── Access log (who viewed my records) ───────────────────────────────

    /**
     * Who viewed my records.
     *
     * <p>Used to call {@code getAuditLogsByTarget("PATIENT", patientId)},
     * which matches on the convention {@code entityType='PATIENT'} +
     * {@code resourceId=patientId}. Three of the six emitters that write
     * patient-related audit rows do not follow it — break-the-glass keys on
     * the session id, eligibility on the check id — so the page a patient
     * opens to see who read their chart omitted every emergency override and
     * every disclosure to an insurer, and said nothing about it.
     * {@link DisclosureAccountingService} reads the {@code patient_id} key
     * V141 added instead. Tier 2 item 39.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<AccessLogEntryDTO> getMyAccessLog(Authentication auth, Pageable pageable) {
        UUID patientId = resolvePatientId(auth);
        return disclosureAccountingService.getEntriesAsPatientSees(patientId, null, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.portal.DisclosureAccountingDTO getMyDisclosureAccounting(
                                                             Authentication auth,
                                                             java.time.LocalDateTime from,
                                                             java.time.LocalDateTime to,
                                                             Pageable pageable) {
        UUID patientId = resolvePatientId(auth);
        return disclosureAccountingService.getAccountingAsPatientSees(patientId, from, to, pageable);
    }

    // ── Private helpers ──────────────────────────────────────────────────

    private Patient findPatient(Authentication auth) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        return LinkedPatientLookup.linkedPatient(patientRepository, userId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.portal.noRecord"));
    }

    @Override
    @Transactional(readOnly = true)
    public String selfRequestHospitalRefusal(Authentication auth, UUID requestedHospitalId) {
        UUID userId = authUtils.resolveUserId(auth).orElse(null);
        Patient patient = userId == null ? null
                : LinkedPatientLookup.linkedPatient(patientRepository, userId).orElse(null);
        // No patient: the request is refused for that reason by the service, not here.
        return patient == null ? null : writeHospitalRefusal(patient, requestedHospitalId);
    }

    /**
     * QA D4025: the message key {@link #writeHospitalFor} would refuse with, or {@code null} when it resolves a
     * hospital, so the body's validation can name the hospital with its other refusals.
     */
    private String writeHospitalRefusal(Patient patient, UUID requestedHospitalId) {
        if (requestedHospitalId != null) {
            return isRegisteredAt(patient.getId(), requestedHospitalId)
                    ? null : "patientPortal.request.hospitalNotRegistered";
        }
        List<UUID> active = activeRegistrationHospitals(patient);
        if (active.size() == 1 || (patient.getHospitalId() != null && active.contains(patient.getHospitalId()))) {
            return null;
        }
        return active.isEmpty() ? "patientPortal.request.noHospitalRegistration" : "patientPortal.request.chooseHospital";
    }

    private List<UUID> activeRegistrationHospitals(Patient patient) {
        return registrationRepository.findByPatientId(patient.getId()).stream()
                .filter(reg -> reg.isActive() && reg.getHospital() != null)
                .map(reg -> reg.getHospital().getId())
                .distinct()
                .toList();
    }

    /**
     * The hospital a patient-initiated write is filed at, when the record it
     * acts on does not carry one: the hospital the request names, checked
     * against the patient's active registrations; else their only active
     * registration; else the patient record's own hospital when it is still
     * an active registration. A patient registered at several hospitals who
     * names none, and whose record's hospital is no longer one of them, is
     * asked to choose. Never the newest assignment.
     */
    private UUID writeHospitalFor(Patient patient, UUID requestedHospitalId) {
        if (requestedHospitalId != null) {
            if (!isRegisteredAt(patient.getId(), requestedHospitalId)) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, portalMessage("patientPortal.request.hospitalNotRegistered"));
            }
            return requestedHospitalId;
        }
        List<UUID> active = activeRegistrationHospitals(patient);
        if (active.size() == 1) {
            return active.get(0);
        }
        if (patient.getHospitalId() != null && active.contains(patient.getHospitalId())) {
            return patient.getHospitalId();
        }
        throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, portalMessage(active.isEmpty()
                ? "patientPortal.request.noHospitalRegistration"
                : "patientPortal.request.chooseHospital"));
    }

    /** Whether the patient has an active registration at that hospital. */
    private boolean isRegisteredAt(UUID patientId, UUID hospitalId) {
        return registrationRepository
                .findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId)
                .isPresent();
    }

    /** A patient-facing refusal in the request's language. */
    private String portalMessage(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    /**
     * Resolve the patient's primary hospital ID.
     * Tries {@code patient.getHospitalId()} first, then falls back to the first
     * active hospital registration. Returns {@code null} if no hospital context is
     * available (sub-services must tolerate null in that case).
     */
    private UUID resolvePatientHospitalId(Patient patient) {
        if (patient.getHospitalId() != null) {
            return patient.getHospitalId();
        }
        return registrationRepository.findByPatientId(patient.getId()).stream()
                .filter(reg -> reg.isActive() && reg.getHospital() != null)
                .map(reg -> reg.getHospital().getId())
                .findFirst()
                .orElse(null);
    }

    private PatientProfileDTO toProfileDTO(Patient p) {
        UUID hospId = resolvePatientHospitalId(p);
        // QA D244: the MRN was never mapped, so every profile read null. It lives on
        // the per-hospital registration: the current hospital's, plus the full list.
        List<PatientProfileDTO.HospitalRecord> records = registrationRepository.findByPatientId(p.getId()).stream()
                .filter(reg -> reg.isActive() && reg.getHospital() != null)
                .map(reg -> PatientProfileDTO.HospitalRecord.builder()
                        .hospitalId(reg.getHospital().getId())
                        .hospitalName(reg.getHospital().getName())
                        .mrn(reg.getMrn())
                        .build())
                .toList();
        // QA D1212 (round 24): the name comes from the patient's own
        // registration first. The tenant-scoped hospital read answered nothing
        // for a proxy viewing a grantor registered at another hospital.
        String hospName = records.stream()
                .filter(r -> r.getHospitalId().equals(hospId))
                .map(PatientProfileDTO.HospitalRecord::getHospitalName)
                .findFirst()
                .orElseGet(() -> hospId == null ? null
                        : hospitalRepository.findById(hospId).map(Hospital::getName).orElse(null));
        String mrn = records.stream()
                .filter(r -> r.getHospitalId().equals(hospId))
                .map(PatientProfileDTO.HospitalRecord::getMrn)
                .findFirst()
                .orElse(records.size() == 1 ? records.get(0).getMrn() : null);

        return PatientProfileDTO.builder()
                .id(p.getId())
                .nationalUniqueIdMasked(com.example.hms.security.PatientNationalUniqueId.masked(p.getNationalUniqueId()))
                .firstName(p.getFirstName())
                .lastName(p.getLastName())
                .middleName(p.getMiddleName())
                .dateOfBirth(p.getDateOfBirth())
                .gender(p.getGender())
                .phoneNumberPrimary(p.getPhoneNumberPrimary())
                .phoneNumberSecondary(p.getPhoneNumberSecondary())
                .email(p.getEmail())
                .addressLine1(p.getAddressLine1())
                .addressLine2(p.getAddressLine2())
                .city(p.getCity())
                .state(p.getState())
                .zipCode(p.getZipCode())
                .country(p.getCountry())
                .ethnicity(p.getEthnicity())
                .emergencyContactName(p.getEmergencyContactName())
                .emergencyContactPhone(p.getEmergencyContactPhone())
                .emergencyContactRelationship(p.getEmergencyContactRelationship())
                .bloodType(p.getBloodType())
                // QA D3901: the patient's own laboratory grouping (the newest of any hospital) beside the typed one.
                .bloodGroup(bloodGroupStatus != null ? bloodGroupStatus.ofOwnRecord(p)
                        : com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(p.getBloodType()))
                .allergies(p.getAllergies())
                .chronicConditions(p.getChronicConditions())
                .preferredPharmacy(p.getPreferredPharmacy())
                .username(p.getUser() != null ? p.getUser().getUsername() : null)
                .profileImageUrl(p.getUser() != null ? p.getUser().getProfileImageUrl() : null)
                .hospitalId(hospId)
                .hospitalName(hospName)
                .mrn(mrn)
                .hospitalRecords(records)
                .build();
    }

    /**
     * Best-effort delegates: a card that cannot be read is empty, never a
     * broken page (partial availability). QA D1212 (round 24): each read runs
     * through {@link com.example.hms.service.support.IsolatedReads}, in its own
     * transaction. A plain try/catch here let the nested read mark the
     * summary's own transaction rollback-only, and the summary's commit then
     * answered 500 (UnexpectedRollbackException) for a grantor registered at
     * another hospital.
     */
    private List<PatientLabResultResponseDTO> safeLabResults(UUID patientId, UUID hospitalId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientLabResultResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("health summary lab results",
            () -> out.set(labResultService.getLabResultsForPatientPortal(patientId, hospitalId, 5)));
        return out.get();
    }

    private List<PatientMedicationResponseDTO> safeMedications(UUID patientId, UUID hospitalId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientMedicationResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        // QA D720: the summary's "current medications" (health summary and
        // the proxy view) are the courses still running, never a completed
        // or discontinued one. QA D1346 (round 30): and every one of them -
        // the list returns every active course first whatever its limit
        // (the limit bounds only the history), and the summary no longer cuts
        // the running courses at ten.
        isolatedReads.attempt("health summary medications",
            () -> out.set(medicationService.getMedicationsForPatientPortal(patientId, hospitalId, 100).stream()
                .filter(m -> STATUS_ACTIVE.equals(m.getStatus()))
                .toList()));
        return out.get();
    }

    /**
     * QA D1362: a total for a card, read like the cards themselves (its own
     * transaction, partial availability); null when it cannot be read, so the
     * page falls back to what it holds rather than showing a wrong number.
     */
    private Long safeCount(String what, java.util.function.LongSupplier count) {
        java.util.concurrent.atomic.AtomicReference<Long> out = new java.util.concurrent.atomic.AtomicReference<>();
        isolatedReads.attempt(what, () -> out.set(count.getAsLong()));
        return out.get();
    }

    /** QA D2730: the proxy view's results card, filtered by ProxyRecordFilter in the service. */
    private List<PatientLabResultResponseDTO> safeProxyLabResults(UUID grantorId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientLabResultResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("proxy records lab results",
            () -> out.set(labResultService.getLabResultsForProxy(grantorId, 5)));
        return out.get();
    }

    /** QA D2730: the proxy view's running courses (QA D720), filtered by ProxyRecordFilter in the service. */
    private List<PatientMedicationResponseDTO> safeProxyMedications(UUID grantorId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientMedicationResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("proxy records medications",
            () -> out.set(medicationService.getMedicationsForProxy(grantorId, 100).stream()
                .filter(m -> STATUS_ACTIVE.equals(m.getStatus()))
                .toList()));
        return out.get();
    }

    /** QA D2730: the proxy view's immunizations, filtered by ProxyRecordFilter in the service. */
    private List<ImmunizationResponseDTO> safeProxyImmunizations(UUID grantorId) {
        java.util.concurrent.atomic.AtomicReference<List<ImmunizationResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("proxy records immunizations",
            () -> out.set(immunizationService.getImmunizationsForProxy(grantorId)));
        return out.get();
    }

    /** QA D2730: the proxy view's vitals, filtered by ProxyRecordFilter in the service. */
    private List<PatientVitalSignResponseDTO> safeProxyVitals(UUID grantorId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientVitalSignResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("proxy records vitals",
            () -> out.set(vitalSignService.getRecentVitalsForProxy(grantorId, 5)));
        return out.get();
    }

    private List<PatientVitalSignResponseDTO> safeVitals(UUID patientId) {
        java.util.concurrent.atomic.AtomicReference<List<PatientVitalSignResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("health summary vitals",
            () -> out.set(vitalSignService.getRecentVitalsForPatientPortal(patientId, 5)));
        return out.get();
    }

    private List<ImmunizationResponseDTO> safeImmunizations(UUID patientId) {
        java.util.concurrent.atomic.AtomicReference<List<ImmunizationResponseDTO>> out =
            new java.util.concurrent.atomic.AtomicReference<>(Collections.emptyList());
        isolatedReads.attempt("health summary immunizations",
            () -> out.set(immunizationService.getImmunizationsForPatientPortal(patientId)));
        return out.get();
    }

    private List<String> splitToList(String csv) {
        if (csv == null || csv.isBlank()) return Collections.emptyList();
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /**
     * Verify that the appointment belongs to the given patient. Another
     * patient's appointment answers exactly as a missing one (the callers'
     * "Appointment not found"), not 403: the 403 told a patient which
     * appointment ids exist.
     */
    private void requirePatientOwnership(Appointment appointment, UUID patientId) {
        if (!appointment.getPatient().getId().equals(patientId)) {
            throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointment.getId());
        }
    }

    /** QA D128: the booking's own refusal, in the patient's language (it used the consent text). */
    /**
     * QA D1495: a visit already booked is not moved on, in the words a new booking is refused in, once the desk has
     * deactivated the registration. A row with no registration at all is not this: it keeps working as it did.
     */
    private void refuseDeactivatedRegistration(UUID patientId, Appointment appointment) {
        if (appointment.getHospital() != null && registrationRepository.existsByPatientIdAndHospitalIdAndActiveFalse(
                patientId, appointment.getHospital().getId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, MessageUtil.resolve("portal.booking.notRegistered"));
        }
    }

    private void requireBookingRegistration(UUID patientId, UUID hospitalId) {
        if (!isRegisteredAt(patientId, hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, MessageUtil.resolve("portal.booking.notRegistered"));
        }
    }

    /**
     * Sonar S3776 + Brain Method — the previous monolith sat at cognitive
     * complexity 40 and combined four concerns (input validation, display-name
     * derivation, recipient collection, dispatch). Split into focused helpers.
     */
    private void notifyCareTeamForRefillRequest(RefillRequest refill) {
        Prescription prescription = refill.getPrescription();
        Patient patient = refill.getPatient();
        if (prescription == null || patient == null) {
            return;
        }
        // Every recipient is a clinician reading it later, so the body is
        // rendered in the staff locale — never in the patient's request locale.
        Locale locale = NotificationLocales.STAFF;
        String patientName = formatPatientName(patient, locale);

        // QA D3301 (r70): one reader, the prescriber (or the designated cover of a prescriber who left), and the
        // announcement never names the medicine: the reader opens the request to see what is asked.
        Recipients recipients = collectRefillRecipients(prescription);
        // The bell renders it in each reader's language when read (QA D665).
        dispatchRefillInAppNotifications(recipients.usernames(), new Object[]{patientName}, refill);
        dispatchRefillEmailNotifications(recipients.emails(), patientName, refill, locale);
    }

    private record Recipients(Set<String> usernames, Set<String> emails) {}

    /** QA D3301: who answers a renewal request; null in a hand-built unit test (then nobody is told). */
    private com.example.hms.service.pharmacy.RenewalAlertRouting renewalAlertRouting;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRenewalAlertRouting(com.example.hms.service.pharmacy.RenewalAlertRouting renewalAlertRouting) {
        this.renewalAlertRouting = renewalAlertRouting;
    }

    private String formatPatientName(Patient patient, Locale locale) {
        String combined = java.util.Objects.toString(patient.getFullName(), "");
        return combined.isBlank()
            ? messageSource.getMessage("patient.fallback.indefinite", null, locale)
            : combined;
    }

    private Recipients collectRefillRecipients(Prescription prescription) {
        Set<String> usernames = new LinkedHashSet<>();
        Set<String> emails = new LinkedHashSet<>();

        // QA D3301: never the department's doctors and nurses. A renewal is the prescriber's to answer.
        java.util.Optional<Staff> answerer = renewalAlertRouting != null
            ? renewalAlertRouting.answererOf(prescription)
            : java.util.Optional.empty();
        answerer.ifPresent(staff -> addStaffContact(usernames, emails, staff));
        return new Recipients(usernames, emails);
    }

    private void addStaffContact(Set<String> usernames, Set<String> emails, Staff staff) {
        if (staff == null || staff.getUser() == null) {
            return;
        }
        String username = staff.getUser().getUsername();
        if (username != null && !username.isBlank()) {
            usernames.add(username);
        }
        String email = staff.getUser().getEmail();
        if (email != null && !email.isBlank()) {
            emails.add(email);
        }
    }

    private void dispatchRefillInAppNotifications(Set<String> usernames, Object[] args, RefillRequest refill) {
        for (String username : usernames) {
            try {
                notificationService.createNotification("refill.request.notification", args, username,
                    MEDICATION_REFILL_NOTIFICATION_TYPE);
            } catch (Exception e) {
                log.warn("Failed to deliver refill notification to {} for refill {}", username, refill.getId());
            }
        }
    }

    private void dispatchRefillEmailNotifications(Set<String> emails, String patientName,
                                                  RefillRequest refill, Locale locale) {
        if (emails.isEmpty()) {
            return;
        }
        String subject = messageSource.getMessage("refill.request.email.subject", null, locale);
        // QA D3301: a mailbox is read on a phone and forwarded; the medicine is not written in it.
        String body = messageSource.getMessage("refill.request.email.body", new Object[]{patientName}, locale);
        for (String email : emails) {
            try {
                emailService.sendHtml(List.of(email), List.of(), List.of(), subject, body);
            } catch (Exception e) {
                log.warn("Failed to send refill email to {} for refill {}",
                    com.example.hms.utility.ActivationDeliveryTracker.maskEmail(email), refill.getId());
            }
        }
    }

    /** Map a RefillRequest entity to its response DTO. */
    private MedicationRefillResponseDTO toRefillResponseDTO(RefillRequest r) {
        String medName = null;
        if (r.getPrescription() != null && r.getPrescription().getMedicationName() != null) {
            medName = r.getPrescription().getMedicationName();
        }
        return MedicationRefillResponseDTO.builder()
                .id(r.getId())
                .prescriptionId(r.getPrescription().getId())
                .medicationName(medName)
                .patientId(r.getPatient().getId())
                .patientName(r.getPatient().getFullName())
                .patientMrn(RefillApprovalServiceImpl.mrnAtPrescribingHospital(r))
                .status(r.getStatus().name())
                .preferredPharmacy(r.getPreferredPharmacy())
                .notes(r.getPatientNotes())
                .providerNotes(reasonThePatientReads(r))
                .requestedAt(r.getCreatedAt())
                .updatedAt(r.getUpdatedAt())
                .build();
    }

    /**
     * Policy rule 1 (QA D2308): what the patient reads under a decided request. A pharmacist's refusal to dispense
     * shows the pharmacist's reason (QA D1315: a refusal the patient cannot read is no answer); the pharmacist's
     * flags to the prescriber on a request still open are never shown to the patient.
     */
    private static String reasonThePatientReads(RefillRequest r) {
        if (r.getDecisionBasis() == com.example.hms.enums.RefillDecisionBasis.PHARMACIST_REFUSAL
                && (r.getProviderNotes() == null || r.getProviderNotes().isBlank())) {
            return r.getPharmacistNote();
        }
        return r.getProviderNotes();
    }

    /** QA D6408: how far back a completed visit puts its clinician on the care team. */
    private static final java.time.Period RECENT_VISIT_WINDOW = java.time.Period.ofYears(1);

    /**
     * The clinicians holding the patient's open visits, newest visit first,
     * one entry each. Without them a patient seen on a walk-in had an empty
     * care team and nobody to write to (QA D115).
     */
    private List<CareTeamDTO.VisitClinicianEntry> visitClinicians(UUID patientId) {
        List<com.example.hms.model.Encounter> visits = new java.util.ArrayList<>(
                encounterRepository.findOpenWithClinicianByPatientId(
                        patientId, com.example.hms.enums.EncounterStatus.CLOSED));
        // QA D6408 (r94): a patient seen and checked out had nobody on the care team. The clinicians of the
        // visits completed in the last year follow the open ones (a cancelled visit, or one left unseen, is no
        // consultation). The send still applies its own checks (role, shared hospital).
        visits.addAll(encounterRepository.findCompletedWithClinicianByPatientIdSince(patientId,
                com.example.hms.enums.EncounterStatus.COMPLETED,
                java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()).minus(RECENT_VISIT_WINDOW)));
        Map<UUID, CareTeamDTO.VisitClinicianEntry> byUser = new java.util.LinkedHashMap<>();
        for (com.example.hms.model.Encounter encounter : visits) {
            com.example.hms.model.User clinician = encounter.getStaff().getUser();
            // Only someone the patient can actually write to: a live account
            // holding a clinical-care role, the same test the send applies.
            if (clinician == null || clinician.isDeleted() || !clinician.isActive()
                    || !encounter.getStaff().isActive()
                    || !com.example.hms.service.ChatMessageServiceImpl.holdsClinicalCareRole(clinician)
                    || byUser.containsKey(clinician.getId())) {
                continue;
            }
            Hospital hospital = encounter.getHospital();
            byUser.put(clinician.getId(), CareTeamDTO.VisitClinicianEntry.builder()
                    .userId(clinician.getId())
                    .displayName(encounter.getStaff().getFullName())
                    .hospitalId(hospital == null ? null : hospital.getId())
                    .hospitalName(hospital == null ? null : hospital.getName())
                    .visitDate(encounter.getEncounterDate())
                    .build());
        }
        return List.copyOf(byUser.values());
    }

    /** Map a PrimaryCareResponseDTO to a CareTeam entry. */
    private static CareTeamDTO.PrimaryCareEntry toCareTeamEntry(PatientPrimaryCareResponseDTO pcp,
                                                                Map<UUID, String> hospitalNames) {
        return CareTeamDTO.PrimaryCareEntry.builder()
                .id(pcp.getId())
                .hospitalId(pcp.getHospitalId())
                .hospitalName(pcp.getHospitalId() == null ? null : hospitalNames.get(pcp.getHospitalId()))
                .doctorUserId(pcp.getDoctorUserId())
                .doctorDisplay(pcp.getDoctorDisplay())
                .startDate(pcp.getStartDate())
                .endDate(pcp.getEndDate())
                .current(pcp.isCurrent())
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════
    // PHASE 3 — Proxy / Family Access
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<ProxyResponseDTO> getMyProxies(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        return patientProxyRepository.findByGrantorPatient_IdAndStatus(patientId, ProxyStatus.ACTIVE)
                .stream().map(proxy -> toProxyResponseDTO(proxy, true)).toList();
        // Expired-but-ACTIVE rows still list for the grantor (with EXPIRED shown
        // as the effective status in the DTO) so they can see and clean them up.
    }

    /**
     * QA D6405 (r94): the accesses the patient gave that were withdrawn or ended, the most recent first. The access
     * history names reads made under them; without this list the patient could not tell on which basis.
     */
    @Override
    @Transactional(readOnly = true)
    public List<ProxyResponseDTO> getMyEndedProxies(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        return patientProxyRepository.findByGrantorPatient_IdAndStatusIn(patientId,
                java.util.EnumSet.of(ProxyStatus.REVOKED, ProxyStatus.EXPIRED))
                .stream()
                .map(proxy -> toProxyResponseDTO(proxy, true))
                // Newest end first; an end not recorded last.
                .sorted(java.util.Comparator.comparing(ProxyResponseDTO::getEndedAt,
                    java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .toList();
    }

    /**
     * When a grant ended: withdrawn, past its end date, or given during minority to a patient now 18 (the 18th
     * birthday). Null for a grant still open, and for an ended one whose end was not recorded.
     */
    private static java.time.LocalDateTime endedOn(PatientProxy proxy) {
        if (proxy.getStatus() == ProxyStatus.REVOKED && proxy.getRevokedAt() != null) {
            return proxy.getRevokedAt();
        }
        if (proxy.getExpiresAt() != null && proxy.getExpiresAt().isBefore(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()))) {
            return proxy.getExpiresAt();
        }
        if (lapsedAtMajority(proxy)) {
            return proxy.getGrantorPatient().getDateOfBirth()
                .plusYears(com.example.hms.service.recordaccess.MinorPortalRights.AGE_OF_MAJORITY).atStartOfDay();
        }
        return proxy.getStatus() == ProxyStatus.ACTIVE ? null : proxy.getExpiresAt();
    }

    @Override
    @Transactional
    public ProxyResponseDTO grantProxy(Authentication auth, ProxyGrantRequestDTO dto) {
        Patient patient = findPatient(auth);
        // QA D4269: before anything about the other account is looked up or said.
        requireMinorMay(patient, com.example.hms.service.recordaccess.MinorPortalRights.Action.GRANT_FAMILY_ACCESS);

        // One answer for an identifier that names nobody and for one that
        // names an account that cannot use family access (it holds no patient
        // or caregiver role, is not active, or was removed): the grantor
        // learns only that this identifier cannot receive the access. The
        // refusals are counted per grantor, and too many in an hour stop the
        // form for the rest of it.
        UUID grantorKey = patient.getId();
        if (grantThrottle.blocked(grantorKey)) {
            throw new BusinessException("portal.proxy.tooManyAttempts");
        }
        String proxyUsername = dto.getProxyUsername() == null ? null : dto.getProxyUsername().trim();
        User proxyUser = proxyUsername == null || proxyUsername.isEmpty() ? null
                : userRepository.findByUsername(proxyUsername).filter(this::canUseFamilyAccess).orElse(null);
        if (proxyUser == null) {
            grantThrottle.refused(grantorKey);
            throw new ResourceNotFoundException("portal.proxy.notGrantable");
        }

        // Prevent granting proxy to yourself
        if (patient.getUser() != null && patient.getUser().getId().equals(proxyUser.getId())) {
            throw new BusinessException("portal.proxy.self");
        }

        // Prevent duplicate active proxy. QA D4269 review: a grant that has ended (its date passed, or given during
        // minority and lapsed at 18) opens nothing and does not block a new one: it is closed as expired here.
        patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                patient.getId(), proxyUser.getId(), ProxyStatus.ACTIVE
        ).ifPresent(existing -> {
            if (!isProxyExpired(existing)) {
                throw new com.example.hms.exception.FieldBusinessException("proxyUsername", "portal.proxy.duplicate");
            }
            existing.setStatus(ProxyStatus.EXPIRED);
            // Flushed now: V483's one-active-grant index sees it released before the new grant is inserted.
            patientProxyRepository.saveAndFlush(existing);
        });

        // QA D1464: told "access granted" while the row was born EXPIRED and the grantee had nothing.
        com.example.hms.utility.ExpiryRules.requireFuture("expiresAt", dto.getExpiresAt(), "portal.proxy.expiryInPast");
        requireKnownPermissions(dto.getPermissions());

        PatientProxy proxy = PatientProxy.builder()
                .grantorPatient(patient)
                .proxyUser(proxyUser)
                .relationship(dto.getRelationship())
                .status(ProxyStatus.ACTIVE)
                .permissions(canonicalPermissionsCsv(dto.getPermissions()))
                .expiresAt(dto.getExpiresAt())
                .notes(dto.getNotes())
                .build();

        return toProxyResponseDTO(patientProxyRepository.save(proxy), true);
    }

    /** Refused family-access grants, per grantor (this instance's memory). */
    private final com.example.hms.service.recordaccess.FamilyGrantThrottle grantThrottle =
            new com.example.hms.service.recordaccess.FamilyGrantThrottle();

    /**
     * Whether the account can open « Accès reçus »: active, not removed, and
     * holding the patient role (a caregiver's account is a patient account).
     */
    private boolean canUseFamilyAccess(User account) {
        if (!account.isActive() || account.isDeleted()) {
            return false;
        }
        return com.example.hms.security.EffectiveRoles
                .codes(account, assignmentRepository.findByUser(account))
                .contains(com.example.hms.security.EffectiveRoles.ROLE_PATIENT);
    }

    @Override
    @Transactional
    public void revokeProxy(Authentication auth, UUID proxyId) {
        UUID patientId = resolvePatientId(auth);
        PatientProxy proxy = patientProxyRepository.findById(proxyId)
                .orElseThrow(() -> new ResourceNotFoundException("proxyGrant.notFound", proxyId));

        if (!proxy.getGrantorPatient().getId().equals(patientId)) {
            // Somebody else's grant answers exactly as a missing one.
            throw new ResourceNotFoundException("proxyGrant.notFound", proxyId);
        }
        // QA D1186 class (round 22): a revoked grant stays revoked; a second
        // revoke re-stamped revokedAt, so the record no longer said when.
        if (proxy.getStatus() == ProxyStatus.REVOKED) {
            throw new BusinessException("proxyGrant.alreadyRevoked");
        }
        // QA D4269: a minor's own grant, once it is known to be theirs and still open.
        requireMinorMay(proxy.getGrantorPatient(), com.example.hms.service.recordaccess.MinorPortalRights.revokeAction(proxy.isVerifiedParentOrGuardian()));

        proxy.setStatus(ProxyStatus.REVOKED);
        proxy.setRevokedAt(java.time.LocalDateTime.now());
        patientProxyRepository.save(proxy);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProxyResponseDTO> getMyProxyAccess(Authentication auth) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        // An expired grant is unusable — don't offer it to the proxy holder.
        return patientProxyRepository.findByProxyUser_IdAndStatus(userId, ProxyStatus.ACTIVE)
                .stream()
                .filter(p -> !isProxyExpired(p))
                .map(proxy -> toProxyResponseDTO(proxy, false)).toList();
    }

    private ProxyResponseDTO toProxyResponseDTO(PatientProxy p, boolean asGrantor) {
        Patient grantor = p.getGrantorPatient();
        User proxy = p.getProxyUser();
        return ProxyResponseDTO.builder()
                .id(p.getId())
                .grantorPatientId(grantor.getId())
                .grantorName(grantor.getFullName())
                .proxyUserId(asGrantor ? null : proxy.getId())
                .proxyUsername(proxy.getUsername())
                .proxyDisplayName(asGrantor ? proxy.getUsername() : proxy.getFirstName() + " " + proxy.getLastName())
                .relationship(p.getRelationship())
                .status(isProxyExpired(p) && p.getStatus() == ProxyStatus.ACTIVE ? ProxyStatus.EXPIRED : p.getStatus())
                .permissions(p.getPermissions())
                .expiresAt(p.getExpiresAt())
                .revokedAt(p.getRevokedAt())
                .notes(p.getNotes())
                .createdAt(p.getCreatedAt())
                .verifiedParentOrGuardian(p.isVerifiedParentOrGuardian())
                .revocableByMe(asGrantor && p.getStatus() == ProxyStatus.ACTIVE && minorPortalRights != null
                    && minorPortalRights.revocable(grantor, p.isVerifiedParentOrGuardian()))
                // QA D6503 (r94): who gave the access and whether the parent was verified, on every list.
                .grantedAtDesk(p.getGrantedByStaffUserId() != null)
                .relationshipVerifiedAt(p.getRelationshipVerifiedAt())
                .endedAt(endedOn(p))
                .build();
    }

    // ── Proxy data-viewing implementations ───────────────────────────────

    /**
     * Validate that the authenticated user has an active, unexpired proxy grant
     * for the given patient with the required permission scope.
     */
    private Patient verifyProxyAccess(Authentication auth, UUID patientId, String requiredPermission) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));

        PatientProxy proxy = patientProxyRepository
                .findByGrantorPatient_IdAndProxyUser_IdAndStatus(patientId, userId, ProxyStatus.ACTIVE)
                .orElseThrow(() -> new AccessDeniedException("You do not have proxy access to this patient's data"));

        if (isProxyExpired(proxy)) {
            throw new AccessDeniedException("Your proxy access has expired");
        }

        Set<String> perms = normalizedPermissions(proxy.getPermissions());
        if (!perms.contains("ALL") && !perms.contains(requiredPermission.toUpperCase(Locale.ROOT))) {
            throw new AccessDeniedException("Your proxy access does not include " + requiredPermission);
        }

        // Policy 2026-11-20: who is reading, for the exceptions ProxyRecordFilter may apply (a
        // tuberculosis scope, a verified parent of a minor, a released result). Entered here only.
        proxyReadScope.enter(new com.example.hms.service.recordaccess.ProxyReadContext(proxy.getId(), patientId,
            proxy.getRelationship(), proxy.getRelationshipVerifiedAt() != null, perms));

        // QA D3451 (proxy-read part): every read a grant allows is on the patient's « Qui a consulté mon
        // dossier ». Here, the one gate of every proxy read, so no proxy endpoint can read unrecorded.
        if (proxyReadAudit != null) {
            proxyReadAudit.record(proxy.getId(), proxy.getRelationship(), patientId, userId, requiredPermission);
        }

        // QA D1212 (round 23): the grant is the patient's, not a hospital's. A
        // grantor registered only at another hospital than the proxy's was
        // looked up under the PROXY's hospital scope and answered 404. The
        // active, unexpired, in-scope grant checked above is the authority, so
        // the grantor is read without tenant scope.
        return patientRepository.findByIdUnscoped(patientId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
    }

    private static boolean isProxyExpired(PatientProxy proxy) {
        return (proxy.getExpiresAt() != null && proxy.getExpiresAt().isBefore(java.time.LocalDateTime.now()))
            || lapsedAtMajority(proxy);
    }

    /** QA D4269: an access given while the patient was a minor no longer opens the record once they are 18. */
    private static boolean lapsedAtMajority(PatientProxy proxy) {
        Patient grantor = proxy.getGrantorPatient();
        return grantor != null && com.example.hms.service.recordaccess.MinorPortalRights.lapsedAtMajority(
            grantor.getDateOfBirth(), proxy.getCreatedAt(), java.time.LocalDate.now());
    }

    private void requireMinorMay(Patient patient, com.example.hms.service.recordaccess.MinorPortalRights.Action action) {
        if (minorPortalRights != null) {
            minorPortalRights.require(patient, action);
        }
    }

    /**
     * Older clients (and the web grant form prior to this change) stored the
     * scope vocabulary without the VIEW_ prefix; the check vocabulary is the
     * VIEW_* form. Normalize so legacy grants keep working.
     */
    private static final Map<String, String> LEGACY_PERMISSION_ALIASES = Map.of(
            "APPOINTMENTS", PROXY_VIEW_APPOINTMENTS,
            "MEDICATIONS", PROXY_VIEW_MEDICATIONS,
            "LAB_RESULTS", PROXY_VIEW_LAB_RESULTS,
            "BILLING", PROXY_VIEW_BILLING,
            "RECORDS", PROXY_VIEW_RECORDS);

    private static Set<String> normalizedPermissions(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptySet();
        }
        return Arrays.stream(raw.toUpperCase(Locale.ROOT).split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .map(token -> LEGACY_PERMISSION_ALIASES.getOrDefault(token, token))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    /** What a grant may name: the scopes {@code verifyProxyAccess} checks, and ALL. */
    private static final Set<String> KNOWN_PROXY_PERMISSIONS = Set.of("ALL", PROXY_VIEW_APPOINTMENTS, PROXY_VIEW_MEDICATIONS,
            PROXY_VIEW_LAB_RESULTS, PROXY_VIEW_BILLING, PROXY_VIEW_RECORDS,
            // Policy 2026-11-20: the explicit scope that opens tuberculosis (RESTRICTED) records. It opens
            // no read by itself, and ALL never implies it.
            com.example.hms.service.recordaccess.ProxyReadContext.SCOPE_TUBERCULOSIS);

    /**
     * QA D1468: BANANA was saved, and listed as a grant that opened nothing. Only a new grant is
     * judged: {@link #normalizedPermissions} still reads whatever an older row holds.
     */
    private static void requireKnownPermissions(String raw) {
        for (String token : normalizedPermissions(raw)) {
            if (!KNOWN_PROXY_PERMISSIONS.contains(token)) {
                throw new com.example.hms.exception.FieldBusinessException("permissions", "portal.proxy.permissionUnknown", token);
            }
        }
    }

    /** Store grants in the canonical VIEW_* vocabulary regardless of client. */
    private static String canonicalPermissionsCsv(String raw) {
        Set<String> normalized = normalizedPermissions(raw);
        return normalized.isEmpty() ? raw : String.join(",", normalized);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentResponseDTO> getProxyAppointments(Authentication auth, UUID patientId, Locale locale) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_APPOINTMENTS);
        // The verified-patient variant, NOT the username-scoped one: passing
        // null for username threw inside getUserOrThrow before any query ran,
        // so this tab returned 500 for every proxy while its unit test stubbed
        // the (…, isNull()) call and asserted the broken contract worked.
        return appointmentService.getAppointmentsForProxy(patient.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientMedicationResponseDTO> getProxyMedications(Authentication auth, UUID patientId, int limit) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_MEDICATIONS);
        return medicationService.getMedicationsForProxy(patient.getId(), limit);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PatientMedicationResponseDTO> getProxyMedicationsPage(Authentication auth, UUID patientId, Pageable pageable) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_MEDICATIONS);
        return medicationService.getMedicationsPageForProxy(patient.getId(), pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public long countProxyLabResults(Authentication auth, UUID patientId) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_LAB_RESULTS);
        return labResultService.countLabResultsForProxy(patient.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public long countMyLabResults(Authentication auth) {
        return labResultService.countLabResultsForPatientPortal(findPatient(auth).getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getProxyLabResults(Authentication auth, UUID patientId,
                                                                int offset, int limit) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_LAB_RESULTS);
        // QA D1213: the proxy view pages like the patient's own (the id the grant check resolved).
        return labResultService.getLabResultsForProxy(patient.getId(), offset, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientLabResultResponseDTO> getProxyLabResults(Authentication auth, UUID patientId, int limit) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_LAB_RESULTS);
        return labResultService.getLabResultsForProxy(patient.getId(), limit);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getProxyBilling(Authentication auth, UUID patientId, Pageable pageable, Locale locale) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_BILLING);
        return billingInvoiceService.getInvoicesForProxy(patient.getId(), pageable, locale);
    }

    /**
     * QA D2730 (r65, High): the caregiver's « Dossier de santé » view. Every
     * section reads through the proxy variant of its service, so a row from a
     * sensitive visit, test or problem never reaches the proxy
     * ({@code ProxyRecordFilter}). A vital names no visit: it is withheld when
     * taken during a sensitive one. The chronic conditions and the legacy
     * diagnosis rows are free text that names diagnoses with no tag in the
     * data model: a proxy gets none. Every field is either filtered or listed
     * with why it is not, in {@code ProxyReadSensitivityGuardTest}.
     */
    @Override
    @Transactional(readOnly = true)
    public HealthSummaryDTO getProxyRecords(Authentication auth, UUID patientId, Locale locale) {
        Patient patient = verifyProxyAccess(auth, patientId, PROXY_VIEW_RECORDS);
        UUID grantorId = patient.getId();
        return HealthSummaryDTO.builder()
                .profile(proxyProfileOf(patient))
                .recentLabResults(safeProxyLabResults(grantorId))
                .currentMedications(safeProxyMedications(grantorId))
                .activeDiagnoses(activeDiagnosesForProxy(grantorId))
                .recentVitals(safeProxyVitals(grantorId))
                .immunizations(safeProxyImmunizations(grantorId))
                .allergies(splitToList(patient.getAllergies()))
                .chronicConditions(Collections.emptyList())
                .labResultTotal(safeCount("proxy records lab result total",
                    () -> labResultService.countLabResultsForProxy(grantorId)))
                .medicationTotal(safeCount("proxy records medication total",
                    () -> medicationService.countMedicationsForProxy(grantorId)))
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════
    // Patient Education — self-service delivery
    // ══════════════════════════════════════════════════════════════════════
    // IDOR-safe: the patient id always comes from the JWT via resolvePatientId.
    // A PatientEducationProgress row IS the assignment record (staff create one
    // via POST /patient-education/progress), so "assigned to me" == "a progress
    // row exists for (me, resource)". Anything without such a row is a 404 here,
    // which also keeps the resource library itself unreadable by patients.

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationItemDTO> getMyEducation(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        // One row per resource, chosen on the server exactly as the write
        // chooses it; the clients used to dedupe, each its own way (#708).
        List<PatientEducationProgress> progressRows = EducationProgressRows.onePerResource(
                educationProgressRepository.findByPatientIdOrderByLastAccessedAtDesc(patientId));
        if (progressRows.isEmpty()) {
            return List.of();
        }

        // One batch fetch instead of N+1 round-trips per assigned resource.
        Set<UUID> resourceIds = progressRows.stream()
                .map(PatientEducationProgress::getResourceId)
                .collect(java.util.stream.Collectors.toSet());
        Map<UUID, EducationResource> resources = educationResourceRepository.findAllById(resourceIds)
                .stream()
                .collect(java.util.stream.Collectors.toMap(EducationResource::getId, r -> r));

        return progressRows.stream()
                .map(p -> {
                    EducationResource resource = resources.get(p.getResourceId());
                    // Skip rows whose resource was deleted or retired — a patient
                    // should not see a card for material that no longer exists.
                    if (resource == null || Boolean.FALSE.equals(resource.getIsActive())) {
                        return null;
                    }
                    return toEducationItemDTO(p, resource);
                })
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PatientEducationItemDTO getMyEducationItem(Authentication auth, UUID resourceId) {
        UUID patientId = resolvePatientId(auth);
        PatientEducationProgress progress = requireAssignedEducation(patientId, resourceId);
        EducationResource resource = requireActiveEducationResource(resourceId);
        return toEducationItemDTO(progress, resource);
    }

    @Override
    @Transactional
    public PatientEducationItemDTO updateMyEducationProgress(Authentication auth,
                                                             UUID resourceId,
                                                             PatientEducationProgressUpdateDTO dto) {
        UUID patientId = resolvePatientId(auth);
        PatientEducationProgress progress = requireAssignedEducation(patientId, resourceId);
        EducationResource resource = requireActiveEducationResource(resourceId);

        if (dto.getProgressPercentage() != null) {
            progress.setProgressPercentage(dto.getProgressPercentage());
        }
        if (dto.getRating() != null) {
            progress.setRating(dto.getRating());
        }
        if (dto.getFeedback() != null) {
            progress.setFeedback(dto.getFeedback());
        }
        if (dto.getConfirmedUnderstanding() != null) {
            progress.setConfirmedUnderstanding(dto.getConfirmedUnderstanding());
        }
        if (dto.getNeedsClarification() != null) {
            progress.setNeedsClarification(dto.getNeedsClarification());
        }
        if (dto.getClarificationRequest() != null) {
            progress.setClarificationRequest(dto.getClarificationRequest());
        }

        boolean newlyCompleted = progress.getCompletedAt() == null
                && progress.getProgressPercentage() != null
                && progress.getProgressPercentage() >= 100;
        if (newlyCompleted) {
            progress.setCompletedAt(java.time.LocalDateTime.now());
        }

        progress.setComprehensionStatus(deriveComprehensionStatus(progress));
        progress.setLastAccessedAt(java.time.LocalDateTime.now());
        progress.setAccessCount((progress.getAccessCount() == null ? 0 : progress.getAccessCount()) + 1);
        progress.setUpdatedAt(java.time.LocalDateTime.now());
        PatientEducationProgress saved = educationProgressRepository.save(progress);

        // Keep the library's roll-up counters honest. Before patients could
        // complete or rate anything, completionCount and ratingCount were
        // declared but never written and sat permanently at 0.
        if (newlyCompleted) {
            resource.setCompletionCount(
                    (resource.getCompletionCount() == null ? 0 : resource.getCompletionCount()) + 1);
        }
        if (dto.getRating() != null) {
            Double average = educationProgressRepository.calculateAverageRating(resourceId);
            if (average != null) {
                resource.setAverageRating(average);
            }
            resource.setRatingCount(educationProgressRepository.countRatings(resourceId));
        }
        if (newlyCompleted || dto.getRating() != null) {
            resource.setUpdatedAt(java.time.LocalDateTime.now());
            educationResourceRepository.save(resource);
        }

        return toEducationItemDTO(saved, resource);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientEducationQuestionResponseDTO> getMyEducationQuestions(Authentication auth) {
        UUID patientId = resolvePatientId(auth);
        return educationQuestionRepository.findByPatientIdOrderByCreatedAtDesc(patientId)
                .stream()
                .map(educationQuestionMapper::toResponseDTO)
                .toList();
    }

    @Override
    @Transactional
    public PatientEducationQuestionResponseDTO submitMyEducationQuestion(
            Authentication auth, PatientEducationQuestionSubmitDTO dto) {
        // Refused before anything is read or saved. An urgent question gets the urgent wording:
        // nobody was alerted, so the patient is told to go to the clinic or call for help.
        if (!educationQuestionsEnabled) {
            throw new BusinessException(Boolean.TRUE.equals(dto.getIsUrgent())
                    ? "patient.education.questionsUnavailableUrgent"
                    : "patient.education.questionsUnavailable");
        }
        Patient patient = findPatient(auth);

        // A question about a specific resource is only allowed for material the
        // patient was actually assigned; a general question needs no resource.
        UUID hospitalId;
        if (dto.getResourceId() != null) {
            PatientEducationProgress progress = requireAssignedEducation(patient.getId(), dto.getResourceId());
            hospitalId = progress.getHospitalId();
        } else {
            hospitalId = writeHospitalFor(patient, dto.getHospitalId());
        }

        PatientEducationQuestion question = PatientEducationQuestion.builder()
                .patientId(patient.getId())
                .resourceId(dto.getResourceId())
                .hospitalId(hospitalId)
                .question(dto.getQuestionText())
                .isUrgent(Boolean.TRUE.equals(dto.getIsUrgent()))
                .isAnswered(false)
                .requiresInPersonDiscussion(Boolean.TRUE.equals(dto.getRequiresInPersonDiscussion()))
                .appointmentScheduled(false)
                .build();

        PatientEducationQuestion saved = educationQuestionRepository.save(question);
        log.info("Patient {} submitted education question {}", patient.getId(), saved.getId());
        return educationQuestionMapper.toResponseDTO(saved);
    }

    /** The assignment check: no progress row for (patient, resource) means not assigned. */
    private PatientEducationProgress requireAssignedEducation(UUID patientId, UUID resourceId) {
        // The row the list shows for this resource, not merely the newest one:
        // with duplicates the two used to differ (#708).
        return EducationProgressRows.canonical(
                        educationProgressRepository.findByPatientIdAndResourceId(patientId, resourceId))
                .orElseThrow(() -> new ResourceNotFoundException("educationResource.notAssigned", resourceId));
    }

    private EducationResource requireActiveEducationResource(UUID resourceId) {
        EducationResource resource = educationResourceRepository.findById(resourceId)
                .orElseThrow(() -> new ResourceNotFoundException("educationResource.notFound", resourceId));
        if (Boolean.FALSE.equals(resource.getIsActive())) {
            throw new ResourceNotFoundException("educationResource.notFound", resourceId);
        }
        return resource;
    }

    /**
     * Status is derived, never client-supplied — a patient cannot stamp
     * themselves CONFIRMED_UNDERSTANDING without confirming.
     */
    private static EducationComprehensionStatus deriveComprehensionStatus(PatientEducationProgress p) {
        if (Boolean.TRUE.equals(p.getNeedsClarification())) {
            return EducationComprehensionStatus.NEEDS_CLARIFICATION;
        }
        if (Boolean.TRUE.equals(p.getConfirmedUnderstanding())) {
            return EducationComprehensionStatus.CONFIRMED_UNDERSTANDING;
        }
        if (p.getCompletedAt() != null) {
            return EducationComprehensionStatus.COMPLETED;
        }
        int percent = p.getProgressPercentage() == null ? 0 : p.getProgressPercentage();
        return percent > 0
                ? EducationComprehensionStatus.IN_PROGRESS
                : EducationComprehensionStatus.NOT_STARTED;
    }

    private static PatientEducationItemDTO toEducationItemDTO(PatientEducationProgress p,
                                                              EducationResource r) {
        return PatientEducationItemDTO.builder()
                .progressId(p.getId())
                .comprehensionStatus(p.getComprehensionStatus())
                .progressPercentage(p.getProgressPercentage())
                .startedAt(p.getStartedAt())
                .completedAt(p.getCompletedAt())
                .lastAccessedAt(p.getLastAccessedAt())
                .rating(p.getRating())
                .feedback(p.getFeedback())
                .needsClarification(p.getNeedsClarification())
                .clarificationRequest(p.getClarificationRequest())
                .confirmedUnderstanding(p.getConfirmedUnderstanding())
                .resourceId(r.getId())
                .title(r.getTitle())
                .description(r.getDescription())
                .resourceType(r.getResourceType())
                .category(r.getCategory())
                .contentUrl(r.getContentUrl())
                .textContent(r.getTextContent())
                .thumbnailUrl(r.getThumbnailUrl())
                .videoUrl(r.getVideoUrl())
                .estimatedDuration(r.getEstimatedDuration())
                .tags(r.getTags() == null ? List.of() : List.copyOf(r.getTags()))
                .primaryLanguage(r.getPrimaryLanguage())
                .isWarningSignContent(r.getIsWarningSignContent())
                .build();
    }

    // ── Email notification helpers ───────────────────────────────────────

    private void sendCancellationEmail(Appointment appointment) {
        emailPatientAboutAppointment(appointment,
            com.example.hms.enums.PatientNotificationEvent.APPOINTMENT_CANCELLED, "Cancellation");
    }

    private void sendRescheduleEmail(Appointment appointment) {
        emailPatientAboutAppointment(appointment,
            com.example.hms.enums.PatientNotificationEvent.APPOINTMENT_RESCHEDULED, "Reschedule");
    }

    /**
     * QA D2201: through {@link com.example.hms.service.notification.PatientMessageGate}, so a
     * patient who turned appointment e-mails off gets none (and staff see why). Never throws.
     */
    private void emailPatientAboutAppointment(Appointment appointment,
                                              com.example.hms.enums.PatientNotificationEvent event, String what) {
        try {
            Patient patient = appointment.getPatient();
            Staff staff = appointment.getStaff();
            Hospital hospital = appointment.getHospital();
            Locale mailLocale = patientLocaleResolver.resolve(patient, EmailService.DEFAULT_RECIPIENT_LOCALE);
            // QA D1710 class: the day in the patient's own way of writing it, never the ISO text.
            var mail = new com.example.hms.service.notification.PatientMessageGate.AppointmentMail(
                patient.getFullName(), hospital.getName(),
                staff.getUser().getFirstName() + " " + staff.getUser().getLastName(),
                com.example.hms.utility.DisplayDates.date(appointment.getAppointmentDate(), mailLocale),
                appointment.getStartTime() + " - " + appointment.getEndTime(),
                hospital.getEmail(), hospital.getPhoneNumber(),
                frontendBaseUrl + appointmentLinks.getReschedulePath() + appointment.getId(),
                frontendBaseUrl + appointmentLinks.getCancelPath() + appointment.getId(),
                mailLocale);
            boolean queued = patientMessageGate.appointmentEmail(patient,
                new com.example.hms.service.notification.PatientMessageGate.Notice(event, hospital.getId(),
                    appointment.getId()),
                mail);
            if (queued) {
                log.info("{} email queued for {} for appointment {}", what,
                    com.example.hms.utility.ActivationDeliveryTracker.maskEmail(patient.getEmail()), appointment.getId());
            }
        } catch (Exception e) {
            log.warn("Failed to send {} email for appointment {}: {}", what, appointment.getId(), e.getMessage());
        }
    }

    // ── Phase 3: Notification preferences ───────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.portal.NotificationPreferenceDTO> getMyNotificationPreferences(Authentication auth) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        return notificationService.getPreferences(userId);
    }

    @Override
    @Transactional
    public List<com.example.hms.payload.dto.portal.NotificationPreferenceDTO> updateMyNotificationPreferences(
            Authentication auth, List<com.example.hms.payload.dto.portal.NotificationPreferenceUpdateDTO> updates) {
        UUID userId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(MSG_UNABLE_RESOLVE_USER));
        return notificationService.updatePreferences(userId, updates);
    }

    // ══════════════════════════════════════════════════════════════════════
    // MVP 4 — Pre-Visit Questionnaires & Pre-Check-In
    // ══════════════════════════════════════════════════════════════════════

    @Override
    @Transactional(readOnly = true)
    public List<QuestionnaireDTO> getQuestionnairesForAppointment(Authentication auth, UUID appointmentId) {
        UUID patientId = resolvePatientId(auth);
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointmentId));

        // Ownership check — patient can only see their own appointment's
        // questionnaires; another's answers exactly as a missing appointment.
        if (!appointment.getPatient().getId().equals(patientId)) {
            throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, appointmentId);
        }

        // Find active questionnaires for the appointment's hospital + department
        List<Questionnaire> questionnaires;
        if (appointment.getDepartment() != null) {
            questionnaires = questionnaireRepository
                    .findByHospital_IdAndDepartment_IdAndActiveTrue(
                            appointment.getHospital().getId(),
                            appointment.getDepartment().getId());
        } else {
            questionnaires = questionnaireRepository
                    .findByHospital_IdAndActiveTrue(appointment.getHospital().getId());
        }

        // Also include hospital-wide questionnaires (department_id IS NULL)
        if (appointment.getDepartment() != null) {
            List<Questionnaire> hospitalWide = questionnaireRepository
                    .findByHospital_IdAndActiveTrue(appointment.getHospital().getId())
                    .stream()
                    .filter(q -> q.getDepartment() == null)
                    .toList();
            // Merge, avoiding duplicates
            java.util.Set<UUID> ids = questionnaires.stream()
                    .map(Questionnaire::getId)
                    .collect(java.util.stream.Collectors.toSet());
            List<Questionnaire> combined = new java.util.ArrayList<>(questionnaires);
            for (Questionnaire q : hospitalWide) {
                if (!ids.contains(q.getId())) {
                    combined.add(q);
                }
            }
            questionnaires = combined;
        }

        return questionnaires.stream()
                .map(questionnaireMapper::toDto)
                .toList();
    }

    @Override
    @Transactional
    public PreCheckInResponseDTO submitPreCheckIn(Authentication auth, PreCheckInRequestDTO dto) {
        UUID patientId = resolvePatientId(auth);
        Patient patient = patientRepository.findById(patientId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", patientId));

        Appointment appointment = appointmentRepository.findById(dto.getAppointmentId())
                .orElseThrow(() -> new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, dto.getAppointmentId()));

        // Ownership check: another patient's appointment answers exactly as a
        // missing one.
        if (!appointment.getPatient().getId().equals(patientId)) {
            throw new ResourceNotFoundException(APPOINTMENT_NOT_FOUND_KEY, dto.getAppointmentId());
        }

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D1494: the desk read a pre-checked-in visit that carried no consent; the form always required it.
        if (!Boolean.TRUE.equals(dto.getConsentAcknowledged())) {
            throw new com.example.hms.exception.FieldBusinessException("consentAcknowledged", "portal.precheckin.consentRequired");
        }
        // QA D1489 class: the consent below fails on a deactivated registration, so it is refused first.
        refuseDeactivatedRegistration(patientId, appointment);

        // Only allow pre-check-in for upcoming SCHEDULED/CONFIRMED appointments
        if (appointment.getStatus() != com.example.hms.enums.AppointmentStatus.SCHEDULED
                && appointment.getStatus() != com.example.hms.enums.AppointmentStatus.CONFIRMED) {
            // QA D940: in the patient's language, not a hard-coded English string.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_APPOINTMENT_ID, "portal.precheckin.status");
        }

        // Validate timing: from 7 days before the appointment to the day itself
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate apptDate = appointment.getAppointmentDate();
        long daysUntil = java.time.temporal.ChronoUnit.DAYS.between(today, apptDate);
        if (daysUntil < 0 || daysUntil > 7) {
            throw new BusinessException("portal.precheckin.window");
        }

        // 1) Update demographics if provided
        boolean demographicsUpdated = updatePatientDemographics(patient, dto);
        // 1b) QA D1590: the coverage typed here was discarded and the desk still
        // read "insurance problem"; it is recorded where the desk reads it.
        recordPreCheckInInsurance(patient, appointment, dto);

        // 2) Process questionnaire responses
        int qrCount = 0;
        if (dto.getQuestionnaireResponses() != null) {
            for (QuestionnaireSubmissionDTO sub : dto.getQuestionnaireResponses()) {
                Questionnaire questionnaire = questionnaireRepository.findById(sub.getQuestionnaireId())
                        .filter(q -> Boolean.TRUE.equals(q.getActive()) && q.getHospital() != null
                                && q.getHospital().getId().equals(appointment.getHospital().getId())
                                && (q.getDepartment() == null || (appointment.getDepartment() != null
                                    && q.getDepartment().getId().equals(appointment.getDepartment().getId()))))
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "questionnaire.notfound", sub.getQuestionnaireId()));

                // Idempotency: skip if already submitted
                if (!questionnaireResponseRepository.existsByQuestionnaire_IdAndAppointment_Id(
                        questionnaire.getId(), appointment.getId())) {
                    QuestionnaireResponse qr = QuestionnaireResponse.builder()
                            .questionnaire(questionnaire)
                            .patient(patient)
                            .appointment(appointment)
                            .responses(sub.getResponses())
                            .submittedAt(java.time.LocalDateTime.now())
                            .build();
                    questionnaireResponseRepository.save(qr);
                    qrCount++;
                }
            }
        }

        // 2b) Persist the consent the form has always collected (P3 #21).
        // The portal REQUIRES the patient to tick consentAcknowledged before
        // submit, and until V126 the backend silently discarded the value —
        // patients attested consent that was recorded nowhere. Idempotent
        // per appointment; best effort so a consent hiccup never blocks the
        // pre-check-in itself.
        if (Boolean.TRUE.equals(dto.getConsentAcknowledged()) && appointment.getHospital() != null) {
            try {
                if (!treatmentConsentRepository.existsByAppointment_IdAndStatus(
                        appointment.getId(), com.example.hms.enums.TreatmentConsentStatus.ACTIVE)) {
                    UUID patientUserId = patient.getUser() != null ? patient.getUser().getId() : null;
                    treatmentConsentService.record(patientId, appointment.getHospital().getId(),
                        patientUserId,
                        com.example.hms.enums.TreatmentConsentSource.PRE_CHECK_IN,
                        com.example.hms.payload.dto.TreatmentConsentRequestDTO.builder()
                            .method(com.example.hms.enums.TreatmentConsentMethod.ELECTRONIC)
                            .signedName(patient.getFullName())
                            .appointmentId(appointment.getId())
                            .build());
                }
            } catch (RuntimeException ex) {
                log.warn("Consent-to-treat recording failed during pre-check-in of appointment {}: {}",
                    appointment.getId(), ex.getMessage());
            }
        }

        // 3) Mark appointment as pre-checked-in
        appointment.setPreCheckedIn(true);
        appointment.setPreCheckinTimestamp(java.time.LocalDateTime.now());
        appointmentRepository.save(appointment);

        log.info("Patient {} completed pre-check-in for appointment {}", patientId, appointment.getId());

        return PreCheckInResponseDTO.builder()
                .appointmentId(appointment.getId())
                .appointmentStatus(appointment.getStatus().name())
                .preCheckedIn(true)
                .preCheckinTimestamp(appointment.getPreCheckinTimestamp())
                .questionnaireResponsesSubmitted(qrCount)
                .demographicsUpdated(demographicsUpdated)
                .build();
    }

    /**
     * QA D1590: the coverage the patient types at pre-check-in becomes a
     * {@code patient_insurances} row tagged with the patient's own assignment
     * at the appointment's hospital: the rows the front desk reads there
     * ({@code findByPatient_IdAndAssignment_Hospital_Id}). The payer and the
     * member number go together (a policy row needs both); the plan is kept
     * as the policy's group. The same payer and number update THIS hospital's
     * row instead of duplicating it (review of #1131: never another
     * hospital's row, which stays where it is, untouched); a row tagged to no
     * hospital yet is adopted. It becomes the primary policy only when it is
     * this hospital's row and the hospital holds no primary for the patient
     * yet, so a policy the desk already chose stays primary.
     */
    private void recordPreCheckInInsurance(Patient patient, Appointment appointment, PreCheckInRequestDTO dto) {
        String provider = trimToNull(dto.getInsuranceProvider());
        String memberId = trimToNull(dto.getInsuranceMemberId());
        String plan = trimToNull(dto.getInsurancePlan());
        if (provider == null && memberId == null && plan == null) {
            return;
        }
        com.example.hms.exception.RequiredFields.check()
            .requireValue(provider, "insuranceProvider", "portal.precheckin.insuranceProviderRequired")
            .requireValue(memberId, "insuranceMemberId", "portal.precheckin.insuranceMemberIdRequired")
            .orThrow();

        UUID hospitalId = appointment.getHospital() != null ? appointment.getHospital().getId() : null;
        UserRoleHospitalAssignment assignment = patientAssignmentAt(patient, hospitalId);

        java.util.Optional<PatientInsurance> here = hospitalId == null || assignment == null
            ? java.util.Optional.empty()
            : patientInsuranceRepository
                .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                    patient.getId(), hospitalId, provider, memberId);
        PatientInsurance insurance = here
            .or(() -> patientInsuranceRepository
                .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                    patient.getId(), provider, memberId))
            .orElseGet(() -> {
                PatientInsurance created = new PatientInsurance();
                created.setPatient(patient);
                created.setProviderName(provider);
                created.setPolicyNumber(memberId);
                created.setLinkedAs("PATIENT");
                created.setLinkedByUserId(patient.getUser() != null ? patient.getUser().getId() : null);
                return created;
            });
        if (insurance.getAssignment() == null && assignment != null) {
            if (insurance.getId() != null) {
                // Review of #1202 (the re-tag class): a shared row, visible to every hospital, is never taken away
                // from the others; this hospital gets its own copy, found again by the lookup above next time.
                insurance = sharedRowCopy(insurance);
            }
            insurance.setAssignment(assignment);
        }
        if (plan != null) {
            insurance.setGroupNumber(plan);
        }
        boolean thisHospitals = insurance.getAssignment() != null && insurance.getAssignment().getHospital() != null
            && hospitalId != null && hospitalId.equals(insurance.getAssignment().getHospital().getId());
        // Review of #1284: read as a list, so a second primary left behind never throws as an Optional finder would.
        if (thisHospitals && !insurance.isPrimary() && !com.example.hms.service.billing.CoverageOrder.hasPrimary(
                patientInsuranceRepository.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))) {
            insurance.setPrimary(true);
        }
        patientInsuranceRepository.save(insurance);
    }

    /** A new, untagged row with a shared row's coverage details (review of #1202). */
    private static PatientInsurance sharedRowCopy(PatientInsurance shared) {
        PatientInsurance copy = new PatientInsurance();
        copy.setPatient(shared.getPatient());
        copy.setPayerCode(shared.getPayerCode());
        copy.setProviderName(shared.getProviderName());
        copy.setPolicyNumber(shared.getPolicyNumber());
        copy.setGroupNumber(shared.getGroupNumber());
        copy.setSubscriberName(shared.getSubscriberName());
        copy.setSubscriberRelationship(shared.getSubscriberRelationship());
        copy.setEffectiveDate(shared.getEffectiveDate());
        copy.setExpirationDate(shared.getExpirationDate());
        copy.setLinkedAs(shared.getLinkedAs());
        copy.setLinkedByUserId(shared.getLinkedByUserId());
        return copy;
    }

    /** The patient's own role at the hospital (ROLE_PATIENT first), which tags the coverage for its desk. */
    private UserRoleHospitalAssignment patientAssignmentAt(Patient patient, UUID hospitalId) {
        UUID userId = patient.getUser() != null ? patient.getUser().getId() : null;
        if (userId == null || hospitalId == null) {
            return null;
        }
        return assignmentRepository
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, hospitalId, "ROLE_PATIENT")
            .or(() -> assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .orElse(null);
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * Apply optional demographics updates from the pre-check-in form to the patient record.
     */
    private boolean updatePatientDemographics(Patient patient, PreCheckInRequestDTO dto) {
        boolean changed = false;

        if (dto.getPhoneNumber() != null && !dto.getPhoneNumber().isBlank()) {
            // D-SMS-1: the record only, as on the profile (no proof of the number here).
            com.example.hms.service.PatientPrimaryPhoneService.writeRecordOnly(patient, dto.getPhoneNumber());
            changed = true;
        }
        if (dto.getEmail() != null && !dto.getEmail().isBlank()) {
            patient.setEmail(dto.getEmail());
            changed = true;
        }
        if (dto.getAddressLine1() != null) { patient.setAddressLine1(dto.getAddressLine1()); changed = true; }
        if (dto.getAddressLine2() != null) { patient.setAddressLine2(dto.getAddressLine2()); changed = true; }
        // QA D1471: pre-check-in writes the same fields as the profile, under the same rule.
        com.example.hms.utility.PatientIdentityRules.requirePlaceWithLetters("city", dto.getCity(), patient.getCity());
        com.example.hms.utility.PatientIdentityRules.requireNameWithLetters(
                "emergencyContactName", dto.getEmergencyContactName(), patient.getEmergencyContactName());
        if (dto.getCity() != null) { patient.setCity(dto.getCity()); changed = true; }
        if (dto.getState() != null) { patient.setState(dto.getState()); changed = true; }
        if (dto.getZipCode() != null) { patient.setZipCode(dto.getZipCode()); changed = true; }
        if (dto.getCountry() != null) { patient.setCountry(dto.getCountry()); changed = true; }

        if (dto.getEmergencyContactName() != null) { patient.setEmergencyContactName(dto.getEmergencyContactName()); changed = true; }
        if (dto.getEmergencyContactPhone() != null) { patient.setEmergencyContactPhone(dto.getEmergencyContactPhone()); changed = true; }
        if (dto.getEmergencyContactRelationship() != null) { patient.setEmergencyContactRelationship(dto.getEmergencyContactRelationship()); changed = true; }

        if (changed) {
            patientRepository.save(patient);
        }
        return changed;
    }

    // ══════════════════════════════════════════════════════════════════════
    // Medical & Family History
    // ══════════════════════════════════════════════════════════════════════

    /**
     * The patient's own diagnosis history.
     *
     * <p>Reads BOTH stores on purpose. {@code clinical.patient_problems} is
     * where every current write path lands — the {@code /patients/{id}/diagnoses}
     * endpoints write a {@code PatientProblem} despite their name — so a
     * history built from {@code patient_diagnoses} alone showed a patient
     * NOTHING recorded since that table was superseded. {@code patient_diagnoses}
     * is still read because V14-era rows may exist in a deployment, and a
     * patient's medical history must not silently lose records; it is
     * read-only legacy and this branch can be deleted once every deployment
     * is confirmed empty.
     *
     * <p>Not hospital-scoped: the caller is the data subject reading their
     * own record, so a diagnosis made at one hospital must not disappear
     * because they are viewing from another.
     */
    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO> getMyMedicalHistory(Authentication auth) {
        Patient patient = findPatient(auth);

        java.util.List<com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO> merged =
                new java.util.ArrayList<>();
        // QA D1240 (round 25): a diagnosis removed as entered in error is not
        // part of the patient's history (it stays in the clinicians' audit).
        patientProblemRepository.findByPatient_IdOrderByCreatedAtDesc(patient.getId())
                .stream()
                .filter(problem -> !problem.isEnteredInError())
                .map(PatientPortalServiceImpl::toDiagnosisSummary)
                .forEach(merged::add);
        patientDiagnosisRepository.findByPatient_IdOrderByDiagnosedAtDesc(patient.getId())
                .stream()
                .map(PatientPortalServiceImpl::toDiagnosisSummary)
                .forEach(merged::add);

        // Re-sort across both sources, newest first. Nulls last so a row with
        // no usable timestamp sinks rather than heading the list.
        merged.sort(java.util.Comparator.comparing(
                com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO::getDiagnosedAt,
                java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
        return java.util.List.copyOf(merged);
    }

    /** Current store: a problem-list entry. */
    private static com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO toDiagnosisSummary(
            com.example.hms.model.PatientProblem problem) {
        return com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO.builder()
                .id(problem.getId())
                .description(problem.getProblemDisplay())
                .icdCode(problem.getProblemCode())
                .status(problem.getStatus() != null ? problem.getStatus().name() : null)
                // When it was RECORDED, not onsetDate — onset is patient-reported,
                // nullable, and can predate the diagnosis by years.
                .diagnosedAt(toOffset(problem.getCreatedAt()))
                .diagnosedByName(problem.getRecordedBy() != null
                        ? problem.getRecordedBy().getFullName() : null)
                .build();
    }

    /** Legacy store: a V14-era row, already OffsetDateTime. */
    private static com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO toDiagnosisSummary(
            com.example.hms.model.PatientDiagnosis diagnosis) {
        return com.example.hms.payload.dto.portal.PatientDiagnosisSummaryDTO.builder()
                .id(diagnosis.getId())
                .description(diagnosis.getDescription())
                .icdCode(diagnosis.getIcdCode())
                .status(diagnosis.getStatus())
                .diagnosedAt(diagnosis.getDiagnosedAt())
                .diagnosedByName(diagnosis.getDiagnosedBy() != null
                        ? diagnosis.getDiagnosedBy().getFullName() : null)
                .build();
    }

    /**
     * BaseEntity stores timestamps as LocalDateTime while this DTO exposes
     * OffsetDateTime. {@code OffsetDateTime.from(LocalDateTime)} does NOT
     * convert — it throws DateTimeException — which is exactly how
     * PatientPrimaryCareMapper was broken in production (PR #494). Attach
     * the system zone, matching that fix and the FHIR mappers' idiom.
     */
    private static java.time.OffsetDateTime toOffset(java.time.LocalDateTime value) {
        return value == null
                ? null
                : value.atZone(java.time.ZoneId.systemDefault()).toOffsetDateTime();
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.PatientSurgicalHistoryResponseDTO> getMySurgicalHistory(Authentication auth) {
        Patient patient = findPatient(auth);
        return surgicalHistoryRepository.findByPatient_Id(patient.getId())
                .stream()
                .map(surgicalHistoryMapper::toResponseDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO> getMyFamilyHistory(Authentication auth) {
        Patient patient = findPatient(auth);
        return familyHistoryRepository.findByPatient_IdOrderByRecordedDateDesc(patient.getId())
                .stream()
                .map(familyHistoryMapper::toResponseDTO)
                .map(com.example.hms.service.support.PatientSafeView::familyHistory)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO getMySocialHistory(Authentication auth) {
        Patient patient = findPatient(auth);
        return socialHistoryRepository
                .findFirstByPatient_IdAndActiveTrueOrderByRecordedDateDesc(patient.getId())
                .map(socialHistoryMapper::toResponseDTO)
                .map(com.example.hms.service.support.PatientSafeView::socialHistory)
                .orElse(null);
    }
}
