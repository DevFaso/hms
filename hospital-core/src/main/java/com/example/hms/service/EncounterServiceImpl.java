package com.example.hms.service;

import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.enums.EncounterNoteLinkType;
import com.example.hms.enums.EncounterNoteTemplate;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.DischargeDisposition;
import com.example.hms.enums.MedicationReconciliationAction;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.EncounterMapper;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.EncounterHistory;
import com.example.hms.model.EncounterTreatment;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.discharge.DischargeSummary;
import com.example.hms.model.discharge.MedicationReconciliationEntry;
import com.example.hms.model.referral.ObgynReferral;
import com.example.hms.model.encounter.EncounterNote;
import com.example.hms.model.encounter.EncounterNoteAddendum;
import com.example.hms.model.encounter.EncounterNoteHistory;
import com.example.hms.model.encounter.EncounterNoteLink;
import com.example.hms.payload.dto.EncounterNoteAddendumRequestDTO;
import com.example.hms.payload.dto.EncounterNoteAddendumResponseDTO;
import com.example.hms.payload.dto.EncounterNoteHistoryResponseDTO;
import com.example.hms.payload.dto.EncounterNoteRequestDTO;
import com.example.hms.payload.dto.EncounterNoteResponseDTO;
import com.example.hms.payload.dto.EncounterRequestDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.EncounterTreatmentResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.EncounterHistoryRepository;
import com.example.hms.repository.EncounterNoteAddendumRepository;
import com.example.hms.repository.EncounterNoteHistoryRepository;
import com.example.hms.repository.EncounterNoteRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.ObgynReferralRepository;
import com.example.hms.repository.DischargeSummaryRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.example.hms.mapper.PatientHospitalRegistrationMapper.joinName;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.service.recordaccess.CrossHospitalRows;
import com.example.hms.service.recordaccess.SensitivityClassifier;
import com.example.hms.service.recordaccess.BreakGlassGate;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.i18n.PatientLocaleResolver;
import com.example.hms.security.ClinicalActor;
import com.example.hms.service.support.LabValueRedaction;


@Slf4j
@Service
@RequiredArgsConstructor
public class EncounterServiceImpl implements EncounterService {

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
    private static final String FIELD_SIGNED_AT = "signedAt";

    private static final String NOTE_NOT_FOUND_KEY = "encounter.note.notfound";


    /** QA D788: where a visit closed without a consultation keeps its outcome and reason. */
    static final String UNSEEN_OUTCOME_FIELD = "unseenOutcome";
    static final String UNSEEN_REASON_FIELD = "unseenReason";
    static final String UNSEEN_CLOSED_AT_FIELD = "unseenClosedAt";
    /** QA D1428: a closed visit's record is protected. */
    private static final String ENCOUNTER_CLOSED_READ_ONLY = "encounter.closed.readOnly";

    private static final String CHECKOUT_FOLLOW_UP_TYPE = "FOLLOW_UP";
    private static final String NOTE_HISTORY_CREATED = "NOTE_CREATED";
    private static final String NOTE_HISTORY_UPDATED = "NOTE_UPDATED";
    private static final String NOTE_HISTORY_ADDENDUM = "NOTE_ADDENDUM";
    private static final String NOTE_HISTORY_SIGNED = "NOTE_SIGNED";
    private static final String NOTE_HISTORY_COSIGNED = "NOTE_COSIGNED";
    private static final String NOTE_SIGNATURE_ALGORITHM = "SHA-256";

    private static final String MSG_ENCOUNTER_NOT_FOUND = "encounter.notfound";
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notfound";
    private static final String MSG_STAFF_NOT_FOUND = "staff.notfound";
    private static final String MSG_HOSPITAL_NOT_FOUND = "hospital.notfound";
    private static final String MSG_ASSIGNMENT_NOT_FOUND = "assignment.notfound";
    private static final String MSG_ENCOUNTER_STAFF_INVALID = "encounter.staff.invalid";
    private static final String MSG_ENCOUNTER_STAFF_HOSPITAL_MISMATCH = "encounter.staff.hospital.mismatch";
    private static final String DISCHARGE_NOTIFICATION_TYPE = "DISCHARGE_SUMMARY";

    private static final List<TextFieldMapping> NOTE_TEXT_FIELDS = List.of(
        new TextFieldMapping(EncounterNoteRequestDTO::getChiefComplaint, EncounterNote::setChiefComplaint),
        new TextFieldMapping(EncounterNoteRequestDTO::getHistoryOfPresentIllness, EncounterNote::setHistoryOfPresentIllness),
        new TextFieldMapping(EncounterNoteRequestDTO::getReviewOfSystems, EncounterNote::setReviewOfSystems),
        new TextFieldMapping(EncounterNoteRequestDTO::getPhysicalExam, EncounterNote::setPhysicalExam),
        new TextFieldMapping(EncounterNoteRequestDTO::getDiagnosticResults, EncounterNote::setDiagnosticResults),
        new TextFieldMapping(EncounterNoteRequestDTO::getSubjective, EncounterNote::setSubjective),
        new TextFieldMapping(EncounterNoteRequestDTO::getObjective, EncounterNote::setObjective),
        new TextFieldMapping(EncounterNoteRequestDTO::getAssessment, EncounterNote::setAssessment),
        new TextFieldMapping(EncounterNoteRequestDTO::getPlan, EncounterNote::setPlan),
        new TextFieldMapping(EncounterNoteRequestDTO::getImplementation, EncounterNote::setImplementation),
        new TextFieldMapping(EncounterNoteRequestDTO::getEvaluation, EncounterNote::setEvaluation),
        new TextFieldMapping(EncounterNoteRequestDTO::getPatientInstructions, EncounterNote::setPatientInstructions),
        new TextFieldMapping(EncounterNoteRequestDTO::getSummary, EncounterNote::setSummary)
    );

    // Helper to validate staff role
    private void validateStaffRole(UUID userId, UUID hospitalId, Locale locale) {
        // QA D1164: the one provider list (the midwife, physician and surgeon were missing).
        if (!roleValidator.isEncounterProvider(userId, hospitalId)) {
            String msg = messageSource.getMessage(MSG_ENCOUNTER_STAFF_INVALID, null, locale);
            throw new BusinessException(msg);
        }
    }

    // EncounterServiceImpl.java

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<EncounterResponseDTO> getEncountersByDoctorIdentifier(String identifier, Locale locale) {
        // SECURITY: Determine caller's active hospital once to avoid repeated lookups
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null) {
            // QA D4282: for a hospital's clinician, an identifier that names nobody,
            // somebody at another hospital, somebody no longer active here or no
            // care provider here all get the same empty list: the search tells
            // nothing about other hospitals' staff. The row searched is the
            // person's row at this hospital, never the first one found.
            Staff here = staffAtHospital(identifier, activeHospitalId);
            if (here == null || here.getUser() == null
                    || !roleValidator.isEncounterProvider(here.getUser().getId(), activeHospitalId)) {
                return List.of();
            }
            UUID hereId = here.getId();
            return encounterRepository.findByStaff_IdAndHospital_Id(hereId, activeHospitalId).stream()
                .filter(e -> !e.isPrescriptionAnchor())
                .map(encounterMapper::toEncounterResponseDTO)
                .toList();
        }
        UUID staffId = resolveStaffIdByIdentifier(identifier);
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_STAFF_NOT_FOUND, staffId));

        // Optional: validate role in hospital context
        UUID hospitalId = staff.getHospital() != null ? staff.getHospital().getId() : null;
        if (staff.getUser() == null || !roleValidator.isEncounterProvider(staff.getUser().getId(), hospitalId)) {
            throw new BusinessException(MSG_ENCOUNTER_STAFF_INVALID);
        }

        return encounterRepository.findByStaff_Id(staffId).stream()
            .filter(e ->
                activeHospitalId == null // super-admin
                    || (e.getHospital() != null && activeHospitalId.equals(e.getHospital().getId()))
            )
            .filter(e -> !e.isPrescriptionAnchor())
            .map(encounterMapper::toEncounterResponseDTO)
            .toList();
    }

    /**
     * The active staff row at {@code hospitalId} that an identifier (UUID | email
     * | username | license/roleCode) names, or null; never throws. A person with
     * rows at several hospitals is searched through their row at this one.
     */
    private Staff staffAtHospital(String identifier, UUID hospitalId) {
        if (identifier == null || identifier.isBlank()) {
            return null;
        }
        String typed = identifier.trim();
        if (typed.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            return staffRepository.findByIdAndHospital_IdAndActiveTrue(UUID.fromString(typed), hospitalId).orElse(null);
        }
        Staff named = null;
        if (typed.contains("@")) {
            java.util.List<Staff> matches = staffRepository.findByUserEmail(typed);
            for (Staff match : matches) {
                if (isActiveAt(match, hospitalId)) {
                    return match;
                }
            }
            named = matches.isEmpty() ? null : matches.get(0);
        }
        if (named == null) {
            named = staffRepository.findByUsernameOrLicenseOrRoleCode(typed, hospitalId).orElse(null);
        }
        if (named == null) {
            return null;
        }
        if (isActiveAt(named, hospitalId)) {
            return named;
        }
        // The same person's row here, when the one found is another hospital's.
        return named.getUser() == null || named.getUser().getId() == null ? null
            : staffRepository.findByUserIdAndHospitalId(named.getUser().getId(), hospitalId)
                .filter(row -> isActiveAt(row, hospitalId))
                .orElse(null);
    }

    private static boolean isActiveAt(Staff staff, UUID hospitalId) {
        return staff.isActive() && staff.getHospital() != null && hospitalId.equals(staff.getHospital().getId());
    }

    /** Accepts UUID | email | username | license/roleCode and returns Staff ID. */
    private UUID resolveStaffIdByIdentifier(String identifier) {
        // UUID?
        try {
            return UUID.fromString(identifier);
        } catch (IllegalArgumentException ignored) {
            // Identifier is not a UUID; fall through to other resolution strategies.
        }

        // Email?
        if (identifier.contains("@")) {
            java.util.List<Staff> matches = staffRepository.findByUserEmail(identifier);
            if (!matches.isEmpty()) return com.example.hms.service.support.StaffRecords.pick(matches, null).orElseThrow().getId();
        }

        // Username / license / role code
        return staffRepository.findByUsernameOrLicenseOrRoleCode(identifier, null)
            .map(Staff::getId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFoundByIdentifier", identifier));
    }


    // Helper to validate appointment-patient/hospital match
    private void validateAppointment(Appointment appointment, Patient patient, UUID hospitalId, Locale locale) {
        if (appointment != null) {
            if (appointment.getPatient() == null || !appointment.getPatient().getId().equals(patient.getId())) {
                String msg = messageSource.getMessage("encounter.appointment.patient.mismatch", null, locale);
                throw new BusinessException(msg);
            }
            if (appointment.getHospital() == null || !appointment.getHospital().getId().equals(hospitalId)) {
                String msg = messageSource.getMessage("encounter.appointment.hospital.mismatch", null, locale);
                throw new BusinessException(msg);
            }
        }
    }
    // Helper methods to resolve identifiers
    private UUID resolvePatientId(EncounterRequestDTO dto, Locale locale) {
        if (dto.getPatientId() != null) return dto.getPatientId();
        if (dto.getPatientIdentifier() != null) {
            Patient patient = patientRepository.findByUsernameOrEmail(dto.getPatientIdentifier())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notFoundByIdentifier", dto.getPatientIdentifier()));
            return patient.getId();
        }
        throw new IllegalArgumentException(messageSource.getMessage("patient.identifier.required", null, locale));
    }

    private UUID resolveStaffId(EncounterRequestDTO dto, Locale locale) {
        if (dto.getStaffId() != null) return dto.getStaffId();
        // Named by a person's name or address: their record at the hospital of the visit, which is the acting one.
        UUID here = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull();
        UUID hospitalId = here != null ? here : dto.getHospitalId();
        // Try staffIdentifier first
        if (dto.getStaffIdentifier() != null) {
            Staff staff = staffRepository.findByUsernameOrLicenseOrRoleCode(dto.getStaffIdentifier(), hospitalId)
                .orElse(null);
            if (staff != null) return staff.getId();
        }
        // Try staffEmail if present
        if (dto.getStaffEmail() != null) {
            List<Staff> staffList = staffRepository.findByUserEmail(dto.getStaffEmail());
            if (!staffList.isEmpty()) return com.example.hms.service.support.StaffRecords.pick(staffList, hospitalId).orElseThrow().getId();
        }
        throw new IllegalArgumentException(messageSource.getMessage("staff.identifier.required", null, locale));
    }

    private UUID resolveHospitalId(EncounterRequestDTO dto, Locale locale) {
        if (dto.getHospitalId() != null) return dto.getHospitalId();
        if (dto.getHospitalIdentifier() != null) {
            Hospital hospital = hospitalRepository.findClinicalByNameOrCodeOrEmail(dto.getHospitalIdentifier())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", dto.getHospitalIdentifier()));
            return hospital.getId();
        }
        throw new IllegalArgumentException(messageSource.getMessage("hospital.identifier.required", null, locale));
    }

    private UUID resolveDepartmentId(EncounterRequestDTO dto, Hospital hospital, Locale locale) {
        if (dto.getDepartmentId() != null) return dto.getDepartmentId();
        if (dto.getDepartmentIdentifier() != null && hospital != null) {
            Department department = hospital.getDepartments().stream()
                .filter(dep -> dep.getName().equalsIgnoreCase(dto.getDepartmentIdentifier()) ||
                               (dep.getCode() != null && dep.getCode().equalsIgnoreCase(dto.getDepartmentIdentifier())))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("department.notFoundByIdentifier", dto.getDepartmentIdentifier()));
            return department.getId();
        }
        throw new IllegalArgumentException(messageSource.getMessage("department.identifier.required", null, locale));
    }

    private final EncounterRepository encounterRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.allergy.PatientAllergySummarySync allergySummarySync;
    private final PatientHospitalRegistrationRepository patientHospitalRegistrationRepository;
    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final AppointmentRepository appointmentRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;

    private final EncounterMapper encounterMapper;
    private final MessageSource messageSource;
    private final RoleValidator roleValidator;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final SensitivityClassifier sensitivityClassifier;
    private final BreakGlassGate breakGlassGate;
    private final EncounterHistoryRepository encounterHistoryRepository;
    private final EncounterNoteRepository encounterNoteRepository;
    private final EncounterNoteAddendumRepository encounterNoteAddendumRepository;
    private final EncounterNoteHistoryRepository encounterNoteHistoryRepository;
    private final LabOrderRepository labOrderRepository;
    /** QA D761: the statuses a new encounter may be created in. */
    private static final Set<EncounterStatus> INITIAL_STATUSES =
        java.util.EnumSet.of(EncounterStatus.ARRIVED, EncounterStatus.IN_PROGRESS);

    private final PrescriptionRepository prescriptionRepository;
    private final ObgynReferralRepository obgynReferralRepository;
    private final PatientLocaleResolver patientLocaleResolver;
    /**
     * Who is a patient on a read, and whether the encounter is theirs: the one
     * ownership check every patient-subject read shares; see
     * {@link #resolveEncounterReadScope}.
     */
    private final PatientSubjectReadGuard subjectReadGuard;
    private final UserRepository userRepository;
    /** QA D1060 / D1063: the follow-up placeholder takes the slot length and skips a slot held for an offer. */
    private final com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;
    private final DischargeSummaryRepository dischargeSummaryRepository;
    private final NotificationService notificationService;
    /** QA D2201: the visit-summary bell and e-mail honour the patient's DISCHARGE_SUMMARY choice. */
    private final com.example.hms.service.notification.PatientMessageGate patientMessageGate;
    private final tools.jackson.databind.ObjectMapper objectMapper;
    private final com.example.hms.repository.PatientVitalSignRepository patientVitalSignRepository;
    private final com.example.hms.mapper.PatientVitalSignMapper patientVitalSignMapper;
    private final com.example.hms.mapper.CheckOutMapper checkOutMapper;
    private final com.example.hms.repository.PatientAllergyRepository patientAllergyRepository;
    private final com.example.hms.repository.ProcedureOrderRepository procedureOrderRepository;
    private final PatientTrackerEventPublisher trackerEventPublisher;
    /** QA D1564: the one judgement of a vital set, newborns included. */
    private final com.example.hms.service.vitals.VitalSignJudgement vitalSignJudgement;
    private final com.example.hms.repository.scheduling.PatientRecallRepository patientRecallRepository;

    /**
     * QA D985 (branch C1): check-out closes the recall its visit answered.
     * Setter-injected so the unit tests that build this service by
     * constructor keep compiling; null there, and then nothing is closed.
     */
    private com.example.hms.service.scheduling.PatientRecallService recallService;

    /**
     * Provisional platform rule (unsigned-note workflow): a closed visit's notes still waiting for a signature go
     * to their authors' in-basket. Every close path calls it (UnsignedNoteHookGuardTest). Setter-injected like
     * {@link #recallService}; null in constructor-built unit tests.
     */
    private UnsignedNoteFollowUp unsignedNotes;

    @org.springframework.beans.factory.annotation.Autowired
    void setUnsignedNotes(UnsignedNoteFollowUp unsignedNotes) {
        this.unsignedNotes = unsignedNotes;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setRecallService(com.example.hms.service.scheduling.PatientRecallService recallService) {
        this.recallService = recallService;
    }

    /**
     * User decision 2026-11-12: the after-visit summary's content sections.
     * Setter-injected like {@link #recallService}; null in constructor-built
     * unit tests, where the summary keeps its original sections.
     */
    private AfterVisitSummarySections afterVisitSummarySections;

    @org.springframework.beans.factory.annotation.Autowired
    void setAfterVisitSummarySections(AfterVisitSummarySections afterVisitSummarySections) {
        this.afterVisitSummarySections = afterVisitSummarySections;
    }

    /**
     * The summary's content sections. A receptionist reads none of the
     * clinical ones (RCPT-CLIN), so they are not even read, but keeps the
     * contact numbers (QA D1741).
     */
    private void fillSummarySections(Encounter encounter,
                                     com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO avs) {
        fillSummarySections(encounter, avs, false);
    }

    /** @param closingNow the check-out itself: the "to sign" tasks are filed right after it commits */
    private void fillSummarySections(Encounter encounter,
                                     com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO avs,
                                     boolean closingNow) {
        boolean desk = com.example.hms.controller.support.ReceptionistResponseShaping.isReceptionistOnly();
        if (afterVisitSummarySections != null) {
            afterVisitSummarySections.fill(encounter, avs, desk);
        }
        // QA r129 A-01: a visit closed with an order nobody signed says so to the clinician who closes or reads it.
        if (unsignedPrescriptions != null && !desk && encounter != null) {
            UnsignedPrescriptionFollowUp.Waiting waiting =
                unsignedPrescriptions.waitingOf(encounter.getId(), closingNow);
            avs.setUnsignedPrescriptions(waiting.total());
            avs.setUnsignedPrescriptionsNobodyAsked(waiting.nobodyAsked());
        }
    }

    /** QA r129 A-01. Setter-injected like {@link #unsignedNotes}; null in constructor-built unit tests. */
    private UnsignedPrescriptionFollowUp unsignedPrescriptions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUnsignedPrescriptions(UnsignedPrescriptionFollowUp unsignedPrescriptions) {
        this.unsignedPrescriptions = unsignedPrescriptions;
    }

    /**
     * QA D1126 (round 20): the visit's paid check-in copays, which a close
     * without a consultation must not leave standing. Setter-injected like
     * {@link #recallService}; null in constructor-built unit tests, where no
     * copay is checked.
     */
    private com.example.hms.repository.BillingInvoiceRepository billingInvoiceRepository;

    /** The payments of those copays; null in constructor-built unit tests. */
    private com.example.hms.repository.PaymentTransactionRepository paymentTransactionRepository;

    @org.springframework.beans.factory.annotation.Autowired
    void setPaymentTransactionRepository(
            com.example.hms.repository.PaymentTransactionRepository paymentTransactionRepository) {
        this.paymentTransactionRepository = paymentTransactionRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setBillingInvoiceRepository(com.example.hms.repository.BillingInvoiceRepository billingInvoiceRepository) {
        this.billingInvoiceRepository = billingInvoiceRepository;
    }

    /**
     * QA D1126 (round 20, user decision "as it works in real hospitals"): a
     * checked-in patient whose copay was paid is not closed out with the money
     * silently kept. The desk reverses the copay payment in billing first (a
     * reason is required there, QA D142), then closes the visit.
     *
     * <p>The visit, then its copays, are locked, the order billing takes them in: a payment taken at the same moment is
     * waited for and refuses the close, and is never written over by the cancellation of the copay it paid.
     *
     * @return the visit's copays, locked, none of them paid
     */
    private java.util.List<com.example.hms.model.BillingInvoice> requireNoStandingPaidCopay(UUID encounterId) {
        if (billingInvoiceRepository == null) {
            return java.util.List.of();
        }
        encounterRepository.lockById(encounterId);
        java.util.List<com.example.hms.model.BillingInvoice> copays =
            billingInvoiceRepository.findLockedStandingCopaysOf(encounterId);
        // QA D1165 (round 21): a partly paid copay holds money too, and is
        // reversed in billing first, as a paid one is.
        copays.stream()
            .filter(copay -> copay.getStatus() == com.example.hms.enums.InvoiceStatus.PAID
                || copay.getStatus() == com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID)
            .findFirst()
            .ifPresent(copay -> {
                throw new BusinessException("encounter.closeUnseen.paidCopay", copay.getInvoiceNumber());
            });
        // Review of #1826: a payment the patient declared from the portal is money they may have sent. With its copay
        // cancelled the cashier could only reject it.
        if (paymentTransactionRepository != null) {
            copays.stream()
                .filter(copay -> paymentTransactionRepository.existsByInvoice_IdAndStatusIn(copay.getId(),
                    java.util.List.of(com.example.hms.enums.PaymentStatus.PENDING)))
                .findFirst()
                .ifPresent(copay -> {
                    throw new BusinessException("encounter.closeUnseen.declaredCopay", copay.getInvoiceNumber());
                });
        }
        return copays;
    }

    /**
     * QA D1165 (round 21): a visit closed unseen owes no copay. Once billing
     * had reversed the payment (the close refuses a standing one), the copay
     * invoice was left SENT with its full amount due, counted as outstanding
     * and shown on the portal as a balance. It is cancelled with the reason
     * the visit was closed for, and stamped as every cancellation is.
     */
    private void voidUnpaidCopays(java.util.List<com.example.hms.model.BillingInvoice> lockedCopays, String reason,
                                  LocalDateTime closedAt) {
        UUID actor = com.example.hms.security.CallerIdentity.currentUserId();
        for (com.example.hms.model.BillingInvoice copay : lockedCopays) {
            if ((copay.getStatus() != com.example.hms.enums.InvoiceStatus.DRAFT
                    && copay.getStatus() != com.example.hms.enums.InvoiceStatus.SENT)
                    || (copay.getAmountPaid() != null && copay.getAmountPaid().signum() > 0)) {
                continue;
            }
            copay.setStatus(com.example.hms.enums.InvoiceStatus.CANCELLED);
            copay.setCancelReason(reason);
            copay.setCancelledAt(closedAt);
            copay.setCancelledBy(actor);
            billingInvoiceRepository.save(copay);
        }
    }
    /** QA D795: the stay's own department, which a transfer moves (BedAssignmentService, QA D237). */
    private final com.example.hms.repository.AdmissionRepository admissionRepository;
    /** QA D972 hand-off: publishes {@link com.example.hms.event.EncounterCheckedOutEvent} at checkout. */
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

        private void recordHistory(Encounter encounter, String changeType, String changedBy, String previousValuesJson) {
            EncounterHistory history = EncounterHistory.builder()
                .encounterId(encounter.getId())
                .changedAt(java.time.LocalDateTime.now())
                .changedBy(changedBy)
                .encounterType(encounter.getEncounterType())
                .status(encounter.getStatus())
                .encounterDate(encounter.getEncounterDate())
                .notes(encounter.getNotes())
                .extraFieldsJson(encounter.getExtraFields() != null ? serializeMap(encounter.getExtraFields()) : null)
                .changeType(changeType)
                .previousValuesJson(previousValuesJson)
                .build();
            encounterHistoryRepository.save(history);
        }

        private String serializeMap(java.util.Map<String, Object> map) {
            try {
                return objectMapper.writeValueAsString(map);
            } catch (RuntimeException e) {
                return null;
            }
        }

        private String serializeEncounter(Encounter encounter) {
            try {
                return objectMapper.writeValueAsString(encounter);
            } catch (RuntimeException e) {
                return null;
            }
        }


    @Override
    @jakarta.transaction.Transactional
    public EncounterResponseDTO createEncounter(EncounterRequestDTO request, Locale locale) {
        // ---- 0) Service-side “one-of” validation (works even if you didn’t add the DTO-level validator) ----
        requireAtLeastOne("patientId or patientIdentifier", request.getPatientId(), request.getPatientIdentifier());
        requireAtLeastOne("staffId / staffIdentifier / staffEmail", request.getStaffId(), request.getStaffIdentifier(), request.getStaffEmail());
        requireAtLeastOne("hospitalId or hospitalIdentifier", request.getHospitalId(), request.getHospitalIdentifier());
        requireAtLeastOne("departmentId or departmentIdentifier", request.getDepartmentId(), request.getDepartmentIdentifier());

        if (request.getEncounterType() == null) {
            throw new com.example.hms.exception.FieldBusinessException("encounterType", "encounter.type.required");
        }

        EncounterResolution ctx = resolveEncounterResolution(request, locale);
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(ctx.patient());
        // QA r111 P3-01: a visit is not opened for a practitioner who has left.
        com.example.hms.service.support.ActivePractitionerGuard.require(ctx.staff(), "staffId");
        // QA D1476: a walk-in is not opened on a deactivated registration. Emergency care is
        // never refused at the desk: the registration is settled after the patient is treated.
        if (request.getEncounterType() != com.example.hms.enums.EncounterType.EMERGENCY) {
            com.example.hms.service.support.PatientRegistrationGuard.refuseDeactivatedRegistration(
                patientHospitalRegistrationRepository, ctx.patient().getId(), ctx.hospital().getId());
        }

        LocalDateTime encounterDate = Optional.ofNullable(request.getEncounterDate()).orElse(LocalDateTime.now());
        // QA D761: a new encounter is asked for as ARRIVED (a walk-in at the
        // desk, who goes to triage next) or IN_PROGRESS (a clinician's own
        // visit); with no status, defaultInitialStatus decides (QA D990).
        // Anything later is reached through its workflow step.
        if (request.getStatus() != null && !INITIAL_STATUSES.contains(request.getStatus())) {
            throw new com.example.hms.exception.FieldBusinessException("status", "encounter.status.initialInvalid",
                request.getStatus().localizedLabel(org.springframework.context.i18n.LocaleContextHolder.getLocale()));
        }

        assertNoDuplicateEncounter(ctx, encounterDate);
        assertNoOpenSameDayVisit(ctx, request.getEncounterType(), encounterDate);

        var openVisit = ctx.appointment() == null
            ? encounterRepository.findFirstByPatient_IdAndHospital_IdAndStatusInOrderByEncounterDateDesc(
                ctx.patient().getId(), ctx.hospitalId(), ReceptionServiceImpl.OPEN_VISIT_STATUSES)
            : java.util.Optional.<Encounter>empty();

        Encounter encounter = encounterMapper.mergeEncounter(
            request,
            null,
            ctx.patient(),
            ctx.staff(),
            ctx.hospital(),
            ctx.appointment(),
            ctx.assignment());

        applyEncounterDefaults(encounter, ctx.department(), encounterDate, null);
        // QA D761: the entity defaults to IN_PROGRESS, so applyEncounterDefaults
        // never applies a status: the reception's ARRIVED walk-in was stored
        // IN_PROGRESS and triage refused it. The request wins, else the default.
        if (request.getStatus() != null) {
            encounter.setStatus(request.getStatus());
        } else {
            encounter.setStatus(defaultInitialStatus(request.getEncounterType(), encounterDate));
        }
        // QA D990: an arrived patient waits from now, not from the visit day's midnight.
        if (encounter.getStatus() == EncounterStatus.ARRIVED && encounter.getArrivalTimestamp() == null) {
            encounter.setArrivalTimestamp(LocalDateTime.now(java.time.ZoneId.systemDefault()));
        }
        ensureEncounterCode(encounter);

        Encounter saved = encounterRepository.save(encounter);

        if (request.getNote() != null) {
            // D406: a note nested in the encounter body is authored by the session too.
            EncounterNoteRequestDTO nested = request.getNote();
            upsertEncounterNoteInternal(saved, resolveSessionNoteAuthor(saved, nested.getAuthorStaffId(),
                nested.getAuthorUserId(), nested.getAuthorName(), locale), nested, locale, request.getCreatedBy(), null, false);
        }

        recordHistory(saved, "CREATED", resolveHistoryActor(request.getCreatedBy(), ctx.staff()), null);

        EncounterResponseDTO response = encounterMapper.toEncounterResponseDTO(saved);
        openVisit.ifPresent(visit -> response.setExistingOpenVisit(new com.example.hms.payload.dto.ReceptionOpenVisitDTO(
            visit.getEncounterDate(), visit.getDepartment() == null ? null : visit.getDepartment().getName(),
            visit.getDepartment() == null ? null : visit.getDepartment().getId(),
            visit.getEncounterType() == null ? null : visit.getEncounterType().name(),
            visit.getStatus() == null ? null : visit.getStatus().name())));
        return response;
    }

    /**
     * QA D788: a status written through the edit obeys the closing rules of the
     * check-out. QA D1099: a status write that ends an examination in progress
     * is the examining clinician's ({@code examinerBefore}, the examiner as the
     * visit stood before the edit), as on the workflow endpoints.
     */
    private static void requireStatusWriteAllowed(EncounterStatus previousStatus, EncounterStatus newStatus,
                                                  UUID examinerBefore) {
        EncounterClosureRules.requireDirectTransition(previousStatus, newStatus,
            EncounterClosureRules.callerIsClinician());
        if (previousStatus == EncounterStatus.IN_PROGRESS
                && EncounterClosureRules.EXAMINATION_ENDED.contains(newStatus)) {
            EncounterClosureRules.requireExaminingClinicianUser(examinerBefore);
        }
    }

    @Override
    @jakarta.transaction.Transactional(rollbackOn = Exception.class)
    public EncounterResponseDTO updateEncounter(UUID id, EncounterRequestDTO request, Locale locale,
                                                boolean isSuperAdmin, UUID callerHospitalId) {
        // Scoped like every other write, and for a sharper reason: mergeEncounter
        // sets `hospital` unconditionally, so an unscoped update could RE-HOME a
        // foreign encounter into the caller's tenant — after which all the
        // guards below would accept it.
        Encounter existing = requireEncounterInScope(id, isSuperAdmin, callerHospitalId);
        if (isClosedStatus(existing.getStatus())) {
            return lateDocumentationOnClosedVisit(existing, request, locale);
        }

        EncounterResolution ctx = resolveEncounterResolution(request, locale, existing);
        // QA r111 P3-01: handing the visit to a practitioner who has left is refused; one already theirs stays editable.
        com.example.hms.service.support.ActivePractitionerGuard.requireIfChanged(existing.getStaff(), ctx.staff(), "staffId");
        // Keep a snapshot before merge for audit
        String previousValues = serializeEncounter(existing);
        // Snapshot the pre-merge status so we can detect a transition into COMPLETED below.
        EncounterStatus previousStatus = existing.getStatus();
        // QA D1099: the examiner as the visit stood, before the edit can reassign it.
        UUID examinerBefore = EncounterClosureRules.assignedClinicianUserId(existing);
        UUID departmentBefore = existing.getDepartment() == null ? null : existing.getDepartment().getId();

        Encounter merged = encounterMapper.mergeEncounter(
            request,
            existing,
            ctx.patient(),
            ctx.staff(),
            ctx.hospital(),
            ctx.appointment(),
            ctx.assignment());

        LocalDateTime fallbackDate = existing.getEncounterDate() != null ? existing.getEncounterDate() : LocalDateTime.now();
        EncounterStatus fallbackStatus = existing.getStatus() != null ? existing.getStatus() : EncounterStatus.ARRIVED;
        applyEncounterDefaults(merged, ctx.department(), fallbackDate, fallbackStatus);
        // QA R127-A-01: a department changed by hand on the visit is a correction of where it was held, not a
        // transfer: the consultation is priced there. A transfer keeps the origin (Encounter#transferredTo).
        if (ctx.department() != null && !java.util.Objects.equals(departmentBefore, ctx.department().getId())) {
            merged.setOriginDepartment(null);
        }
        ensureEncounterCode(merged);
        stampArrivalWhenMarkedArrived(merged, previousStatus);

        requireStatusWriteAllowed(previousStatus, merged.getStatus(), examinerBefore);

        // If this update is the one transitioning the encounter into COMPLETED and the
        // dedicated /checkout endpoint was bypassed, ensure a checkout timestamp is set.
        // Without it the After-Visit-Summary downstream of this row would have no
        // discharge date.
        boolean transitioningToCompleted = merged.getStatus() == EncounterStatus.COMPLETED
                && previousStatus != EncounterStatus.COMPLETED;
        if (transitioningToCompleted) {
            // QA D1246 (round 25): the generic update that ends a visit feeds the
            // same after-visit summary as the checkout, so the same rule applies.
            AfterVisitSummaryContent.require(merged.getFollowUpInstructions(),
                checkOutMapper.parseDiagnoses(merged.getDischargeDiagnoses()));
        }
        if (transitioningToCompleted && merged.getCheckoutTimestamp() == null) {
            merged.setCheckoutTimestamp(LocalDateTime.now());
        }

        Encounter saved = encounterRepository.save(merged);

        if (request.getNote() != null) {
            // D406: a note nested in the encounter body is authored by the session too.
            EncounterNoteRequestDTO nested = request.getNote();
            upsertEncounterNoteInternal(saved, resolveSessionNoteAuthor(saved, nested.getAuthorStaffId(),
                nested.getAuthorUserId(), nested.getAuthorName(), locale), nested, locale, request.getUpdatedBy(), previousStatus, false);
        }

        // Mirror the dedicated checkout flow: whenever an update transitions the
        // encounter into COMPLETED, persist the matching DischargeSummary so the
        // patient's After-Visit Summary is populated regardless of which write path
        // the caller used (PUT /encounters/{id} vs POST /encounters/{id}/checkout).
        if (transitioningToCompleted) {
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO syntheticCheckout =
                buildSyntheticCheckoutFromEncounter(saved);
            try {
                upsertDischargeSummaryForCheckout(saved, syntheticCheckout, saved.getCheckoutTimestamp());
                notifyPatientAfterVisitSummary(saved);
            } catch (RuntimeException ex) {
                // Persistence of the summary must not abort the encounter update — log
                // and fall back on the patient-portal backfill which will retry on
                // first AVS query. Pass the throwable so the full cause/stack is captured;
                // include patient/hospital IDs to make constraint-violation diagnosis
                // tractable without grepping by encounter ID.
                logSummaryFailure(saved, ex);
            }
            // QA D972: billing hears of the completed visit even if the summary
            // or the notification above failed (they are best effort).
            publishCheckedOutOnCompletion(saved);
        }
        if (unsignedNotes != null) {
            unsignedNotes.visitClosed(saved);
        }

        recordHistory(saved, "UPDATED", resolveHistoryActor(request.getUpdatedBy(), ctx.staff()), previousValues);

        return encounterMapper.toEncounterResponseDTO(saved);
    }

    /**
     * QA D1428 class (round 34): a PUT that kept the status of a closed visit
     * rewrote its patient, clinician, date and notes under its summary and
     * invoice; only a status change was refused. A closed visit takes one thing
     * from this endpoint: the note it never had (late documentation; a note
     * already there takes an addendum, D513). Nothing else in the body is read.
     */
    private EncounterResponseDTO lateDocumentationOnClosedVisit(Encounter closed, EncounterRequestDTO request, Locale locale) {
        String label = closed.getStatus().localizedLabel();
        if (request.getStatus() != null && request.getStatus() != closed.getStatus()) {
            throw new com.example.hms.exception.FieldBusinessException("status", "encounter.status.closed", label);
        }
        EncounterNoteRequestDTO note = request.getNote();
        if (note == null) {
            throw new com.example.hms.exception.FieldBusinessException("note", ENCOUNTER_CLOSED_READ_ONLY, label);
        }
        // QA D1151 class: an empty note here would lock the real one out for good (D513).
        requireNoteContent(upsertEncounterNoteInternal(closed, resolveSessionNoteAuthor(closed, note.getAuthorStaffId(),
            note.getAuthorUserId(), note.getAuthorName(), locale), note, locale, request.getUpdatedBy(), closed.getStatus(), false));
        // A note written after the close waits for its signature like one written before it.
        if (unsignedNotes != null) {
            unsignedNotes.visitClosed(closed);
        }
        return encounterMapper.toEncounterResponseDTO(closed);
    }

    private static void logSummaryFailure(Encounter saved, RuntimeException ex) {
        log.warn(
            "Failed to persist DischargeSummary on COMPLETED transition for encounter {}, patient {}, hospital {}",
            saved.getId(),
            saved.getPatient() != null ? saved.getPatient().getId() : null,
            saved.getHospital() != null ? saved.getHospital().getId() : null,
            ex);
    }

    /**
     * Reconstruct a CheckOutRequestDTO from fields already persisted on the encounter
     * (follow-up instructions, serialized discharge diagnoses) so a generic
     * updateEncounter call that flips status to COMPLETED feeds the same AVS
     * persistence logic as the dedicated checkOut() flow.
     */
    private com.example.hms.payload.dto.clinical.CheckOutRequestDTO buildSyntheticCheckoutFromEncounter(Encounter encounter) {
        com.example.hms.payload.dto.clinical.CheckOutRequestDTO dto =
            new com.example.hms.payload.dto.clinical.CheckOutRequestDTO();
        dto.setFollowUpInstructions(encounter.getFollowUpInstructions());
        dto.setDischargeDiagnoses(checkOutMapper.parseDiagnoses(encounter.getDischargeDiagnoses()));
        return dto;
    }

    @Override
    @Transactional
    public void deleteEncounter(UUID id, Locale locale) {
        if (!encounterRepository.existsById(id)) {
            throw new ResourceNotFoundException(MSG_ENCOUNTER_NOT_FOUND, id);
        }
        Encounter existing = encounterRepository.findById(id).orElse(null);
        // QA r5 tenancy sweep: a delete loads under the read's tenant guard.
        if (existing != null) {
            com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(existing.getHospital(), MSG_ENCOUNTER_NOT_FOUND, id);
        }
        // QA D1428 class: a closed visit is the record of what happened (its
        // summary, invoice and history hang on it); it is not deleted.
        if (existing != null && isClosedStatus(existing.getStatus())) {
            throw new BusinessException(ENCOUNTER_CLOSED_READ_ONLY, existing.getStatus().localizedLabel());
        }
        encounterRepository.deleteById(id);
        if (existing != null) {
            // Record history for deletion
            recordHistory(existing, "DELETED", null, serializeEncounter(existing));
        }
    }

    @Override
    @Transactional
    public EncounterNoteResponseDTO upsertEncounterNote(UUID encounterId,
                                                        EncounterNoteRequestDTO request,
                                                        Locale locale,
                                                        boolean isSuperAdmin,
                                                        UUID callerHospitalId) {
        if (request == null) {
            throw new BusinessException("encounter.note.payload.required");
        }

        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        // D406: the author is the session user, never the encounter's attending
        // nor a staff id the body names, and a note is its author's alone: a
        // second clinician appends an addendum instead of overwriting it.
        // QA D513: once the visit is checked out (or cancelled) its note is
        // part of the closed record. Rewriting it in place left it unsigned
        // with no trace; a late correction is an addendum, which is attributed
        // and dated.
        NoteAuthor sessionAuthor = resolveSessionNoteAuthor(encounter, request.getAuthorStaffId(),
            request.getAuthorUserId(), request.getAuthorName(), locale);
        EncounterNote note = upsertEncounterNoteInternal(encounter, sessionAuthor, request, locale, null,
            encounter.getStatus(), true);
        // QA D1151 class (round 21): a note says something. A note with every
        // section empty was saved and offered for signature. Checked on the
        // note as saved (an edit sends only the sections it changes); thrown
        // inside the transaction, so nothing is written.
        requireNoteContent(note);
        // A note written on a closed visit (late documentation) goes to its author's in-basket too.
        if (unsignedNotes != null) {
            unsignedNotes.visitClosed(encounter);
        }
        // QA D513: updatedAt is stamped at flush; the response was mapped
        // before it and reported the previous edit's time.
        encounterNoteRepository.flush();
        return encounterMapper.toEncounterNoteResponseDTO(note);
    }

    @Override
    @Transactional
    public EncounterNoteAddendumResponseDTO addEncounterNoteAddendum(UUID encounterId,
                                                                     EncounterNoteAddendumRequestDTO request,
                                                                     Locale locale,
                                                                     boolean isSuperAdmin,
                                                                     UUID callerHospitalId) {
        return addEncounterNoteAddendum(encounterId, null, request, locale, isSuperAdmin, callerHospitalId);
    }

    /**
     * QA D831 (#965 review): {@code noteId} names the entry the addendum
     * corrects. On a stay an earlier entry is its own signed, locked row, and
     * an addendum is its only correction route: attaching every addendum to
     * the latest entry filed DOCTOR_A's correction of J0 under DOCTOR2_A's J1.
     * Without an id, the current entry (the one the encounter panel shows).
     */
    @Override
    @Transactional
    public EncounterNoteAddendumResponseDTO addEncounterNoteAddendum(UUID encounterId,
                                                                     UUID noteId,
                                                                     EncounterNoteAddendumRequestDTO request,
                                                                     Locale locale,
                                                                     boolean isSuperAdmin,
                                                                     UUID callerHospitalId) {
        if (request == null) {
            throw new BusinessException("encounter.note.payload.required");
        }

        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        EncounterNote note = resolveAddendumEntry(encounter, noteId, isSuperAdmin, callerHospitalId);

        NoteAuthor author = resolveSessionNoteAuthor(encounter, request.getAuthorStaffId(),
            request.getAuthorUserId(), request.getAuthorName(), locale);
        validateAuthorScope(encounter, author.staff());

        EncounterNoteAddendum addendum = EncounterNoteAddendum.builder()
            .note(note)
            .author(author.user())
            .authorStaff(author.staff())
            .authorName(author.sessionResolved() ? author.displayName() : resolveAuthorName(request.getAuthorName(), author))
            .authorCredentials(trimToNull(request.getAuthorCredentials()))
            .content(request.getContent())
            .eventOccurredAt(request.getEventOccurredAt())
            .documentedAt(request.getDocumentedAt() != null ? request.getDocumentedAt() : LocalDateTime.now())
            // Server-stamped, never client-asserted (P3 #20): an attested
            // addendum is signed at the moment it is documented.
            .signedAt(Boolean.TRUE.equals(request.getAttestAccuracy()) ? LocalDateTime.now() : null)
            .attestAccuracy(Boolean.TRUE.equals(request.getAttestAccuracy()))
            .attestNoAbbreviations(Boolean.TRUE.equals(request.getAttestNoAbbreviations()))
            .build();

        EncounterNoteAddendum savedAddendum = encounterNoteAddendumRepository.save(addendum);
        note.addAddendum(savedAddendum);
        encounterNoteRepository.save(note);
        recordNoteHistory(encounter, note, NOTE_HISTORY_ADDENDUM, author.actorIdentifier());

        return toAddendumResponse(savedAddendum);
    }

    @Override
    @Transactional
    public List<EncounterNoteHistoryResponseDTO> getEncounterNoteHistory(UUID encounterId, Locale locale) {
        // existsById was the whole of the check here: the note audit trail --
        // every version of the chief complaint, assessment and plan -- was
        // readable platform-wide by any clinician holding an encounter id.
        //
        // Through the same gate as the other two reads, with its own role set.
        // The endpoint admits no patient today, so the subject branch is
        // unreachable -- but routing it here means the day ROLE_PATIENT is
        // added to the annotation, the ownership test comes with it instead of
        // every patient reading every note trail at their hospital.
        EncounterReadScope scope =
            resolveEncounterReadScope(EncounterReaderRoles.NOTE_HISTORY);
        Encounter encounter = encounterRepository.findById(encounterId)
            .orElseThrow(() -> encounterNotFound(encounterId));
        requireEncounterReadable(encounter, scope);
        return encounterNoteHistoryRepository.findByEncounterIdOrderByChangedAtDesc(encounterId).stream()
            .map(encounterMapper::toEncounterNoteHistoryResponseDTO)
            .toList();
    }

    /**
     * The note signing ceremony (P3 #20), mirroring
     * {@code PrescriptionServiceImpl.signPrescription}: 404-not-403 tenant
     * guard, re-sign refused (a second signature over altered content would
     * silently replace the only record of what was attested), author-only
     * (the controller's {@code @PreAuthorize} cannot express "and this is
     * your note"), SHA-256 digest over a canonical payload as
     * tamper-evidence. Signing locks the note — content changes go through
     * addenda.
     */
    @Override
    @Transactional
    public EncounterNoteResponseDTO signEncounterNote(UUID encounterId, Locale locale) {
        return signEncounterNote(encounterId, null, locale);
    }

    /**
     * QA D831: {@code noteId} names the entry to sign; the portal always sends
     * it (the entry on screen).
     *
     * <p>QA D895: without it (API and mobile clients) the entry is the
     * caller's own unsigned entry, and only when there is exactly one. The
     * current entry used to be taken instead, so DOCTOR_A was refused 403
     * while DOCTOR2_A's later entry was the current one, and told "already
     * signed" once it was. The #965 concern stands: nothing is guessed. Two
     * unsigned entries of the caller's is a 400 asking for the id, none is a
     * 400 saying so, and nobody else's entry is ever a candidate.
     */
    @Override
    @Transactional
    public EncounterNoteResponseDTO signEncounterNote(UUID encounterId, UUID noteId, Locale locale) {
        EncounterNote note = noteId != null
            ? loadNoteScoped(encounterId, noteId)
            : loadEntryToSign(encounterId);

        if (note.isSigned() || note.getSignatureValue() != null) {
            throw new BusinessException("encounter.note.alreadySigned");
        }

        UUID currentUserId = roleValidator.getCurrentUserId();
        UUID authorUserId = note.getAuthor() != null ? note.getAuthor().getId() : null;
        if (currentUserId == null || authorUserId == null || !authorUserId.equals(currentUserId)) {
            // 403, not 400: an authorization failure, not a workflow one.
            throw new org.springframework.security.access.AccessDeniedException(
                "Only the note's author can sign it.");
        }
        // QA D1151: an empty note is not signed (an older blank row may exist).
        requireNoteContent(note);

        LocalDateTime signedAt = LocalDateTime.now();
        note.setSignedAt(signedAt);
        note.setSignedByUserId(currentUserId);
        // Server-resolved display identity — never the request body's.
        note.setSignedByName(resolveUserDisplayName(note.getAuthor()));
        note.setSignedByCredentials(trimToNull(note.getAuthorCredentials()));
        note.setSignatureAlgorithm(NOTE_SIGNATURE_ALGORITHM);
        note.setSignatureValue(computeNoteSignatureDigest(canonicalNoteSignaturePayload(note, signedAt)));

        EncounterNote saved = encounterNoteRepository.save(note);
        // QA D751: the same actor format as every other history row, never a raw id.
        recordNoteHistory(saved.getEncounter(), saved, NOTE_HISTORY_SIGNED, userActor(note.getAuthor()));
        // The "note to sign" item has done its work.
        if (unsignedNotes != null) {
            // Acquire the note's database write lock before task cleanup. A concurrent close callback
            // holds the same lock while filing; cleanup must see its committed task, or filing our signature.
            encounterNoteRepository.flush();
            unsignedNotes.noteSigned(saved.getId());
        }
        return encounterMapper.toEncounterNoteResponseDTO(saved);
    }

    /**
     * The attending co-signature (P3 #20): the author signs first, a second
     * clinician attests the signed note. Unlike the prescription cosign
     * shape, the co-signer's staff profile is resolved AT THE NOTE'S
     * HOSPITAL — resolving "first staff row anywhere" would let a
     * hospital-B doctor attest hospital-A documentation.
     *
     * <p>Who may co-sign is role-based (any attending-privileged DOCTOR at
     * the hospital): no staff-to-staff supervision relation exists in the
     * model, and inventing one silently is a data-model decision this PR
     * deliberately does not make.
     */
    @Override
    @Transactional
    public EncounterNoteResponseDTO cosignEncounterNote(UUID encounterId, Locale locale) {
        return cosignEncounterNote(encounterId, null, locale);
    }

    /**
     * QA D831: {@code noteId} names the entry to co-sign. Without it, the
     * current entry only (#965 review: never an entry the co-signer was not shown).
     */
    @Override
    @Transactional
    public EncounterNoteResponseDTO cosignEncounterNote(UUID encounterId, UUID noteId, Locale locale) {
        EncounterNote note = loadNoteScoped(encounterId, noteId);

        if (!note.isRequiresCosign()) {
            throw new BusinessException("encounter.note.noCosignRequirement");
        }
        if (note.getCosignedAt() != null || note.getCosignedBy() != null) {
            throw new BusinessException("encounter.note.alreadyCosigned");
        }
        if (!note.isSigned()) {
            throw new BusinessException("encounter.note.authorSignFirst");
        }

        UUID currentUserId = roleValidator.getCurrentUserId();
        if (currentUserId == null) {
            throw new org.springframework.security.access.AccessDeniedException(
                "Unable to determine the co-signing clinician.");
        }
        UUID noteHospitalId = note.getHospital() != null ? note.getHospital().getId() : null;
        Staff cosigner = staffRepository.findByUserIdAndHospitalId(currentUserId, noteHospitalId)
            .orElseThrow(() -> new org.springframework.security.access.AccessDeniedException(
                "Only a clinician with a staff profile at this hospital can co-sign the note."));

        UUID authorUserId = note.getAuthor() != null ? note.getAuthor().getId() : null;
        if (authorUserId != null && authorUserId.equals(currentUserId)) {
            throw new BusinessException("encounter.note.selfCosign");
        }

        note.setCosignedBy(cosigner);
        note.setCosignedAt(LocalDateTime.now());

        EncounterNote saved = encounterNoteRepository.save(note);
        recordNoteHistory(saved.getEncounter(), saved, NOTE_HISTORY_COSIGNED, userActor(cosigner.getUser()));
        return encounterMapper.toEncounterNoteResponseDTO(saved);
    }

    /** 404-not-403: a note at another hospital is indistinguishable from a missing one. */
    private EncounterNote loadNoteScoped(UUID encounterId, UUID noteId) {
        if (!encounterRepository.existsById(encounterId)) {
            throw new ResourceNotFoundException(MSG_ENCOUNTER_NOT_FOUND, encounterId);
        }
        List<EncounterNote> entries = encounterNoteRepository.findByEncounter_IdOrderByCreatedAtAscIdAsc(encounterId);
        EncounterNote note = pickNoteEntry(entries, noteId)
            .orElseThrow(() -> new ResourceNotFoundException(NOTE_NOT_FOUND_KEY));
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId != null
            && note.getHospital() != null
            && !hospitalId.equals(note.getHospital().getId())) {
            throw new ResourceNotFoundException(MSG_ENCOUNTER_NOT_FOUND, encounterId);
        }
        return note;
    }

    /**
     * QA D895: the caller's single unsigned entry on the encounter, for a sign
     * that names none. Scoped first (404-not-403 for an encounter at another
     * hospital, as {@link #loadNoteScoped}), so the 400s below never tell a
     * foreign caller anything about the encounter.
     */
    private EncounterNote loadEntryToSign(UUID encounterId) {
        // The current entry carries the scope check exactly as before.
        EncounterNote current = loadNoteScoped(encounterId, null);
        List<EncounterNote> entries = encounterNoteRepository.findByEncounter_IdOrderByCreatedAtAscIdAsc(encounterId);
        UUID currentUserId = roleValidator.getCurrentUserId();
        UUID hospitalId = current.getHospital() != null ? current.getHospital().getId() : null;
        List<EncounterNote> own = entries.stream()
            .filter(entry -> currentUserId != null
                && entry.getAuthor() != null
                && currentUserId.equals(entry.getAuthor().getId()))
            .filter(entry -> !entry.isSigned() && entry.getSignatureValue() == null)
            // Every entry of an encounter is at its hospital; a stray one is
            // never signed through a scope check made on another row.
            .filter(entry -> entry.getHospital() == null || hospitalId == null
                || hospitalId.equals(entry.getHospital().getId()))
            .toList();
        if (own.isEmpty()) {
            throw new BusinessException("encounter.note.sign.noOwnUnsigned");
        }
        if (own.size() > 1) {
            throw new BusinessException("encounter.note.sign.ambiguous");
        }
        return own.get(0);
    }

    /**
     * QA D831: the entry a sign or co-sign acts on. A named entry must belong to
     * the encounter. Without a name, the current entry (the last one created),
     * which is the one the encounter panel shows: #965 review — picking "the
     * caller's own unsigned entry" or "the latest awaiting co-signature" acted
     * on an entry whose text was not on the clinician's screen.
     */
    private Optional<EncounterNote> pickNoteEntry(List<EncounterNote> entries, UUID noteId) {
        if (entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        if (noteId != null) {
            return entries.stream().filter(entry -> noteId.equals(entry.getId())).findFirst();
        }
        return Optional.of(entries.get(entries.size() - 1));
    }

    /**
     * QA D831: the entry an addendum is filed under. A named entry must be one
     * of this encounter's, and at the caller's hospital (404-not-403, as in
     * {@link #loadNoteScoped}); no name means the current entry.
     */
    private EncounterNote resolveAddendumEntry(Encounter encounter, UUID noteId, boolean isSuperAdmin,
                                               UUID callerHospitalId) {
        if (noteId == null) {
            return currentNoteEntry(encounter)
                .orElseThrow(() -> new BusinessException(NOTE_NOT_FOUND_KEY));
        }
        EncounterNote note = pickNoteEntry(
                encounterNoteRepository.findByEncounter_IdOrderByCreatedAtAscIdAsc(encounter.getId()), noteId)
            .orElseThrow(() -> new ResourceNotFoundException(NOTE_NOT_FOUND_KEY));
        UUID noteHospitalId = note.getHospital() != null ? note.getHospital().getId() : null;
        if (!isSuperAdmin && noteHospitalId != null && !isAtCallerHospital(noteHospitalId, callerHospitalId)) {
            throw encounterNotFound(encounter.getId());
        }
        return note;
    }

    /** QA D751: a history actor for a session-resolved user, in the format the other note rows use. */
    private String userActor(User user) {
        return determineActorIdentifier(resolveUserDisplayName(user), user, null, null);
    }

    private String resolveUserDisplayName(User user) {
        if (user == null) {
            return null;
        }
        String combined = ((user.getFirstName() != null ? user.getFirstName().trim() : "")
            + " " + (user.getLastName() != null ? user.getLastName().trim() : "")).trim();
        return combined.isEmpty() ? user.getUsername() : combined;
    }

    /**
     * The content the signature attests to. Field order and separator are
     * part of the contract; nulls are rendered explicitly so a missing and
     * an empty section cannot collide into the same digest.
     */
    private String canonicalNoteSignaturePayload(EncounterNote note, LocalDateTime signedAt) {
        return String.join("|",
            String.valueOf(note.getId()),
            String.valueOf(note.getEncounter() != null ? note.getEncounter().getId() : null),
            String.valueOf(note.getPatient() != null ? note.getPatient().getId() : null),
            String.valueOf(note.getTemplate()),
            String.valueOf(note.getChiefComplaint()),
            String.valueOf(note.getAssessment()),
            String.valueOf(note.getPlan()),
            String.valueOf(note.getSummary()),
            String.valueOf(note.getSignedByUserId()),
            String.valueOf(signedAt));
    }

    private String computeNoteSignatureDigest(String payload) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance(NOTE_SIGNATURE_ALGORITHM);
            return java.util.HexFormat.of().formatHex(
                digest.digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static boolean isClosedStatus(EncounterStatus status) {
        return status != null && status.isClosed();
    }

    private boolean hasExistingNote(Encounter encounter) {
        return encounter.getEncounterNote() != null
            || encounterNoteRepository.existsByEncounter_Id(encounter.getId());
    }

    /** QA D831: the encounter's current note entry (the one created last), if any. */
    private Optional<EncounterNote> currentNoteEntry(Encounter encounter) {
        EncounterNote loaded = encounter.getEncounterNote();
        if (loaded != null) {
            return Optional.of(loaded);
        }
        return encounterNoteRepository.findFirstByEncounter_IdOrderByCreatedAtDescIdDesc(encounter.getId());
    }

    private EncounterNote upsertEncounterNoteInternal(Encounter encounter,
                                                      NoteAuthor author,
                                                      EncounterNoteRequestDTO request,
                                                      Locale locale,
                                                      String actorOverride,
                                                      EncounterStatus statusBefore,
                                                      boolean progressEntryPost) {
        // QA D513 (#922 review): the lock lives HERE, on every write path —
        // PUT /encounters/{id} with a nested note reached this method without
        // the guard. Keyed on the status before this request, so the update
        // that checks the visit out may still carry its note.
        if (isClosedStatus(statusBefore) && hasExistingNote(encounter)) {
            throw new BusinessException("encounter.note.closedLocked");
        }
        validateAuthorScope(encounter, author.staff());

        EncounterNote current = currentNoteEntry(encounter).orElse(null);
        // QA D711: on an inpatient stay each POST is the day's progress entry,
        // not an edit of yesterday's: a section the new entry leaves out is
        // empty, never yesterday's text under today's assessment.
        // QA D831: and it is a NEW ROW. D711 recycled the encounter's single
        // note row for each entry, keeping the earlier one only as a history
        // snapshot, so a second doctor's entry replaced the first doctor's
        // unsigned draft: the draft left the record unsigned and could never
        // be signed. Each entry now keeps its own author, text, signature and
        // addenda; the earlier ones are left exactly as they are. A new entry
        // edits nothing, so a signed day-1 note or another clinician's earlier
        // entry does not block it.
        boolean newStayEntry = progressEntryPost && current != null && encounter.getAdmissionId() != null;
        EncounterNote note = current == null || newStayEntry ? new EncounterNote() : current;
        boolean isNew = note.getId() == null;
        // The lock the sign ceremony creates (P3 #20). Includes pre-V125
        // client-asserted signatures: the note form always promised signing
        // "closes the note for further edits", and until now the upsert
        // silently rewrote signed notes anyway.
        if (!isNew) {
            assertNoteEditable(note, author);
        }
        if (isNew) {
            note.setEncounter(encounter);
            note.setPatient(encounter.getPatient());
            note.setHospital(encounter.getHospital());
            note.setDocumentedAt(request.getDocumentedAt() != null ? request.getDocumentedAt() : LocalDateTime.now());
        }

        applyNoteFields(note, request, author);

        if (shouldRebuildLinks(request)) {
            rebuildNoteLinks(note, request, encounter, locale);
        }

        EncounterNote saved = encounterNoteRepository.save(note);
        encounter.setEncounterNote(saved);

        // A session author is the history's actor; a body-supplied name is not.
        recordNoteHistory(encounter, saved, isNew ? NOTE_HISTORY_CREATED : NOTE_HISTORY_UPDATED,
            historyActor(author, actorOverride));
        return saved;
    }

    /** The edit locks on an existing note entry (P3 #20 signature lock, D406 author lock). */
    private void assertNoteEditable(EncounterNote note, NoteAuthor author) {
        if (note.isSigned()) {
            throw new BusinessException("encounter.note.signedLocked");
        }
        // D406: a session author may only revise their own note. Another
        // clinician's text is never overwritten nor re-attributed; they add an addendum.
        if (author.sessionResolved() && !isSameUser(note.getAuthor(), author.user())) {
            throw new BusinessException("encounter.note.otherAuthor");
        }
    }

    /** A session author is the history's actor; a body-supplied name only stands in without a session. */
    private String historyActor(NoteAuthor author, String actorOverride) {
        String override = trimToNull(actorOverride);
        return !author.sessionResolved() && override != null ? override : author.actorIdentifier();
    }

    private EncounterResolution resolveEncounterResolution(EncounterRequestDTO request, Locale locale) {
        return resolveEncounterResolution(request, locale, null);
    }

    /**
     * Resolves the graph an encounter write needs. {@code existing} is the encounter being
     * updated, null on create. An update that names the attending already recorded is not
     * choosing them, so it neither re-checks their role nor looks their assignment up again:
     * the encounter keeps the assignment it carries. Assignments are hard-deleted and
     * {@code clinical.encounters.assignment_id} has no foreign key, so a clinician whose
     * role was later revoked stays the attending of record on the encounters they own, and
     * those encounters stay editable. Dev, 2026-09-13: a nurse's edit on a doctor's encounter
     * was refused with "not authorized to be attending" because that doctor's assignment was
     * gone, and no one could edit the four encounters that doctor had attended.
     */
    private EncounterResolution resolveEncounterResolution(EncounterRequestDTO request, Locale locale,
                                                           Encounter existing) {
        UUID patientId = resolvePatientId(request, locale);
        // Use unscoped query: multi-hospital patients have Patient.hospitalId set to
        // their FIRST hospital, so the tenant-scoped findById misses them when accessed
        // from a different hospital. Security is enforced via registration check below.
        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));

        UUID staffId = resolveStaffId(request, locale);
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_STAFF_NOT_FOUND, staffId));

        UUID hospitalId = resolveHospitalId(request, locale);
        // An encounter happens at a hospital: a provider facility answers as an
        // unknown one (provider plan AC-11).
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_HOSPITAL_NOT_FOUND, hospitalId));
        // A visit is written at the caller's acting hospital, however the request named
        // it (an id, a name, a code): any other hospital answers as an unknown one.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(
            hospital, MSG_HOSPITAL_NOT_FOUND, hospitalId);

        // SECURITY: Verify the patient is registered at this hospital
        if (!patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }

        ensureStaffHospitalAlignment(staff, hospitalId);

        Appointment appointment = findAppointment(request.getAppointmentId());
        UUID departmentId = resolveDepartmentId(request, hospital, locale);
        Department department = findDepartmentInHospital(hospital, departmentId);

        UUID userId = Optional.ofNullable(staff.getUser())
            .map(User::getId)
            .orElseThrow(() -> new BusinessException(MSG_ENCOUNTER_STAFF_INVALID));

        validateAppointment(appointment, patient, hospitalId, locale);

        UserRoleHospitalAssignment assignment;
        if (keepsRecordedAttending(existing, staffId)) {
            assignment = existing.getAssignment();
        } else {
            validateStaffRole(userId, hospitalId, locale);
            assignment = assignmentRepository
            .findActiveStaffAssignment(userId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(MSG_ASSIGNMENT_NOT_FOUND));
        }

        return new EncounterResolution(patient, staff, hospital, appointment, department, assignment, hospitalId, userId);
    }

    /**
     * True when an update names the attending the encounter already records. The id is read
     * off the lazy proxy without a query; the hospital cannot differ, since
     * {@link #ensureStaffHospitalAlignment} has already pinned the staff to the request's hospital.
     */
    private static boolean keepsRecordedAttending(Encounter existing, UUID staffId) {
        return existing != null
            && existing.getStaff() != null
            && staffId.equals(existing.getStaff().getId())
            && existing.getAssignment() != null;
    }

    private Appointment findAppointment(UUID appointmentId) {
        if (appointmentId == null) {
            return null;
        }
        Appointment appointment = appointmentRepository.findById(appointmentId)
            .orElseThrow(() -> new ResourceNotFoundException("appointment.notFound", appointmentId));
        // QA r5 tenancy sweep: another hospital's row answers as unknown.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(appointment.getHospital(), "appointment.notFound", appointmentId);
        return appointment;
    }

    private Department findDepartmentInHospital(Hospital hospital, UUID departmentId) {
        if (hospital == null || departmentId == null || hospital.getDepartments() == null) {
            return null;
        }
        return hospital.getDepartments().stream()
            .filter(dep -> dep.getId().equals(departmentId))
            .findFirst()
            .orElse(null);
    }

    private void ensureStaffHospitalAlignment(Staff staff, UUID hospitalId) {
        if (staff.getHospital() == null || !hospitalId.equals(staff.getHospital().getId())) {
            throw new BusinessException(MSG_ENCOUNTER_STAFF_HOSPITAL_MISMATCH);
        }
    }

    private void assertNoDuplicateEncounter(EncounterResolution ctx, LocalDateTime encounterDate) {
        boolean exists = ctx.appointment() != null
            ? encounterRepository.existsByHospital_IdAndPatient_IdAndAppointment_IdAndEncounterDate(
                ctx.hospitalId(), ctx.patient().getId(), ctx.appointment().getId(), encounterDate)
            : encounterRepository.existsByHospital_IdAndPatient_IdAndEncounterDate(
                ctx.hospitalId(), ctx.patient().getId(), encounterDate);
        if (exists) {
            // QA D1367 class (round 31): the date already holding a visit is named.
            throw new com.example.hms.exception.FieldBusinessException("encounterDate", "encounter.duplicate");
        }
    }

    /**
     * QA r81 D4115: the statuses of a visit still in the queue, before any physician has seen the patient. A visit
     * a physician has started (IN_PROGRESS, AWAITING_RESULTS, READY_FOR_DISCHARGE) never blocks a new one.
     */
    private static final java.util.Set<EncounterStatus> QUEUED_VISIT_STATUSES = java.util.EnumSet.of(
        EncounterStatus.ARRIVED, EncounterStatus.TRIAGE, EncounterStatus.WAITING_FOR_PHYSICIAN);

    /**
     * QA r81 D4115: a second walk-in of the same type, for the same patient, in the same department and on the
     * same day, while the first is still open, was created with no word and the triage queue listed the patient
     * twice. It is refused while the first is still in the queue (not yet seen by a physician), and the department
     * is named; once a physician has started it, or it is closed, a new one is accepted. An EMERGENCY walk-in is
     * never refused (QA D1476). A booked appointment keeps its own check above.
     */
    private void assertNoOpenSameDayVisit(EncounterResolution ctx, com.example.hms.enums.EncounterType type,
                                          LocalDateTime encounterDate) {
        // QA D1476: emergency care is never refused at the desk; an EMERGENCY walk-in is always accepted.
        if (ctx.appointment() != null || ctx.department() == null || type == null
                || type == com.example.hms.enums.EncounterType.EMERGENCY) {
            return;
        }
        LocalDateTime dayStart = encounterDate.toLocalDate().atStartOfDay();
        boolean open = encounterRepository
            .existsByHospital_IdAndPatient_IdAndDepartment_IdAndEncounterTypeAndStatusInAndEncounterDateBetween(
                ctx.hospitalId(), ctx.patient().getId(), ctx.department().getId(), type, QUEUED_VISIT_STATUSES,
                dayStart, dayStart.plusDays(1).minusNanos(1));
        if (open) {
            throw new com.example.hms.exception.FieldBusinessException("encounterType", "encounter.duplicateOpenVisit",
                ctx.department().getName());
        }
    }

    /**
     * QA D990: with no status asked for, an emergency (urgences) visit dated
     * today starts ARRIVED and goes through triage; it used to start
     * IN_PROGRESS and never reached the triage queue. Every other visit keeps
     * the IN_PROGRESS default (review of #971): a nurse- or midwife-led
     * consultation must stay one she can check out herself, and a visit
     * entered for another day is not an arrival now.
     */
    static EncounterStatus defaultInitialStatus(com.example.hms.enums.EncounterType type, LocalDateTime encounterDate) {
        boolean today = encounterDate == null || encounterDate.toLocalDate().equals(java.time.LocalDate.now(java.time.ZoneId.systemDefault()));
        if (today && type == com.example.hms.enums.EncounterType.EMERGENCY) {
            return EncounterStatus.ARRIVED;
        }
        return EncounterStatus.IN_PROGRESS;
    }

    /** True when the signed-in user holds a physician role. */
    private static boolean callerIsDoctor() {
        org.springframework.security.core.Authentication auth =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return false;
        }
        return auth.getAuthorities().stream()
            .map(org.springframework.security.core.GrantedAuthority::getAuthority)
            .anyMatch(a -> "ROLE_DOCTOR".equals(a) || "ROLE_SURGEON".equals(a) || "ROLE_PHYSICIAN".equals(a));
    }

    private void applyEncounterDefaults(Encounter encounter,
                                        Department department,
                                        LocalDateTime fallbackDate,
                                        EncounterStatus fallbackStatus) {
        if (department != null) {
            encounter.setDepartment(department);
        }
        if (encounter.getEncounterDate() == null) {
            encounter.setEncounterDate(fallbackDate != null ? fallbackDate : LocalDateTime.now());
        }
        if (encounter.getStatus() == null) {
            encounter.setStatus(fallbackStatus != null ? fallbackStatus : EncounterStatus.ARRIVED);
        }
    }

    private void ensureEncounterCode(Encounter encounter) {
        if (encounter.getCode() == null || encounter.getCode().isBlank()) {
            encounter.setCode(encounter.generateEncounterCode());
        }
    }

    private String resolveHistoryActor(String override, Staff staff) {
        String fromOverride = trimToNull(override);
        if (fromOverride != null) {
            return fromOverride;
        }
        if (staff != null && staff.getUser() != null) {
            return staff.getUser().getEmail();
        }
        return null;
    }

    private void applyNoteFields(EncounterNote note, EncounterNoteRequestDTO request, NoteAuthor author) {
        applyAuthorMetadata(note, author, request);
        applyTemplateSelection(note, request);
        applyTextSections(note, request);
        applyTimingMetadata(note, request);
        applyAttestations(note, request);
        applySignature(note, request);
    }

    private void applyAuthorMetadata(EncounterNote note, NoteAuthor author, EncounterNoteRequestDTO request) {
        note.setAuthor(author.user());
        note.setAuthorStaff(author.staff());
        if (author.sessionResolved() || author.displayName() != null) {
            // A session author's display name is the server's, never the body's.
            note.setAuthorName(author.displayName());
        }
        setStringIfPresent(request.getAuthorCredentials(), value -> note.setAuthorCredentials(trimToNull(value)));
    }

    private void applyTemplateSelection(EncounterNote note, EncounterNoteRequestDTO request) {
        if (request.getTemplate() != null) {
            note.setTemplate(request.getTemplate());
        } else if (note.getTemplate() == null) {
            note.setTemplate(EncounterNoteTemplate.SOAP);
        }
    }

    /** QA D1151: at least one section of the note carries text. */
    static void requireNoteContent(EncounterNote note) {
        com.example.hms.service.support.ClinicalContent.requireAny("subjective", "encounter.note.contentRequired",
            note.getChiefComplaint(), note.getHistoryOfPresentIllness(), note.getReviewOfSystems(),
            note.getPhysicalExam(), note.getDiagnosticResults(), note.getSubjective(), note.getObjective(),
            note.getAssessment(), note.getPlan(), note.getImplementation(), note.getEvaluation(),
            note.getPatientInstructions(), note.getSummary());
    }

    private void applyTextSections(EncounterNote note, EncounterNoteRequestDTO request) {
        NOTE_TEXT_FIELDS.forEach(mapping -> {
            String value = trimToNull(mapping.requestExtractor().apply(request));
            if (value != null) {
                mapping.noteSetter().accept(note, value);
            }
        });
    }

    private void applyTimingMetadata(EncounterNote note, EncounterNoteRequestDTO request) {
        if (request.getLateEntry() != null) {
            note.setLateEntry(Boolean.TRUE.equals(request.getLateEntry()));
        } else if (note.getId() == null) {
            note.setLateEntry(false);
        }
        if (request.getEventOccurredAt() != null || Boolean.FALSE.equals(request.getLateEntry())) {
            note.setEventOccurredAt(request.getEventOccurredAt());
        }
        if (request.getDocumentedAt() != null) {
            note.setDocumentedAt(request.getDocumentedAt());
        } else if (note.getDocumentedAt() == null) {
            note.setDocumentedAt(LocalDateTime.now());
        }
    }

    private void applyAttestations(EncounterNote note, EncounterNoteRequestDTO request) {
        if (request.getAttestAccuracy() != null) {
            note.setAttestAccuracy(Boolean.TRUE.equals(request.getAttestAccuracy()));
        }
        if (request.getAttestNoAbbreviations() != null) {
            note.setAttestNoAbbreviations(Boolean.TRUE.equals(request.getAttestNoAbbreviations()));
        }
        if (request.getAttestSpellCheck() != null) {
            note.setAttestSpellCheck(Boolean.TRUE.equals(request.getAttestSpellCheck()));
        }
    }

    /**
     * A signature cannot be asserted in the note body (P3 #20). Until V125
     * this method copied signedAt/signedByName/signedByCredentials straight
     * from the request — two free-text inputs and a browser timestamp — which
     * is the pre-V118 anti-pattern the prescription ceremony was built to
     * kill. Refused loudly rather than silently dropped, so an old client
     * learns where the ceremony lives instead of believing it signed.
     */
    private void applySignature(EncounterNote note, EncounterNoteRequestDTO request) {
        if (request.getSignedAt() != null
            || trimToNull(request.getSignedByName()) != null
            || trimToNull(request.getSignedByCredentials()) != null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_SIGNED_AT, "encounter.note.signatureViaEndpoint");
        }
        // Set-only, the prescription idiom: declaring the co-sign requirement
        // is documentation; withdrawing it would be an attestation decision no
        // upsert should make silently.
        if (Boolean.TRUE.equals(request.getRequiresCosign())) {
            note.setRequiresCosign(true);
        }
    }

    private boolean shouldRebuildLinks(EncounterNoteRequestDTO request) {
        return request.getCustomLinks() != null
            || request.getLinkedLabOrderIds() != null
            || request.getLinkedPrescriptionIds() != null
            || request.getLinkedReferralIds() != null;
    }

    private void rebuildNoteLinks(EncounterNote note,
                                  EncounterNoteRequestDTO request,
                                  Encounter encounter,
                                  Locale locale) {
        resetNoteLinks(note);
        addCustomLinks(note, request);
        addLabOrderLinks(note, request, encounter, locale);
        addPrescriptionLinks(note, request, encounter, locale);
        addReferralLinks(note, request, encounter, locale);
    }

    private void resetNoteLinks(EncounterNote note) {
        note.clearLinks();
    }

    private void addCustomLinks(EncounterNote note, EncounterNoteRequestDTO request) {
        if (request.getCustomLinks() == null) {
            return;
        }
        request.getCustomLinks().stream()
            .filter(Objects::nonNull)
            .forEach(linkRequest -> note.addLink(EncounterNoteLink.builder()
                .artifactType(linkRequest.getArtifactType())
                .artifactId(linkRequest.getArtifactId())
                .artifactCode(trimToNull(linkRequest.getArtifactCode()))
                .artifactDisplay(trimToNull(linkRequest.getArtifactDisplay()))
                .artifactStatus(trimToNull(linkRequest.getArtifactStatus()))
                .linkedAt(LocalDateTime.now())
                .build()));
    }

    private void addLabOrderLinks(EncounterNote note,
                                  EncounterNoteRequestDTO request,
                                  Encounter encounter,
                                  Locale locale) {
        if (request.getLinkedLabOrderIds() == null) {
            return;
        }
        for (UUID id : request.getLinkedLabOrderIds()) {
            if (id == null) {
                continue;
            }
            LabOrder order = labOrderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("laborder.notfound"));
            validateArtifactScope(encounter, order.getPatient().getId(), order.getHospital().getId());
            note.addLink(EncounterNoteLink.builder()
                .artifactType(EncounterNoteLinkType.LAB_ORDER)
                .artifactId(order.getId())
                .artifactCode(order.getLabTestDefinition() != null ? order.getLabTestDefinition().getTestCode() : null)
                .artifactDisplay(order.getLabTestDefinition() != null
                    ? order.getLabTestDefinition().getName()
                    // QA D648: the clinical indication is not a test name.
                    : com.example.hms.utility.MessageUtil.resolveOrRaw(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL))
                .artifactStatus(order.getStatus() != null ? order.getStatus().name() : null)
                .linkedAt(LocalDateTime.now())
                .build());
        }
    }

    private void addPrescriptionLinks(EncounterNote note,
                                      EncounterNoteRequestDTO request,
                                      Encounter encounter,
                                      Locale locale) {
        if (request.getLinkedPrescriptionIds() == null) {
            return;
        }
        for (UUID id : request.getLinkedPrescriptionIds()) {
            if (id == null) {
                continue;
            }
            Prescription prescription = prescriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("prescription.notfound"));
            validateArtifactScope(encounter, prescription.getPatient().getId(), prescription.getHospital().getId());
            note.addLink(EncounterNoteLink.builder()
                .artifactType(EncounterNoteLinkType.PRESCRIPTION)
                .artifactId(prescription.getId())
                .artifactCode(trimToNull(prescription.getMedicationCode()))
                .artifactDisplay(trimToNull(prescription.getMedicationName()))
                .artifactStatus(prescription.getStatus() != null ? prescription.getStatus().name() : null)
                .linkedAt(LocalDateTime.now())
                .build());
        }
    }

    private void addReferralLinks(EncounterNote note,
                                  EncounterNoteRequestDTO request,
                                  Encounter encounter,
                                  Locale locale) {
        if (request.getLinkedReferralIds() == null) {
            return;
        }
        for (UUID id : request.getLinkedReferralIds()) {
            if (id == null) {
                continue;
            }
            ObgynReferral referral = obgynReferralRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("obgyn.referral.notfound"));
            validateArtifactScope(encounter, referral.getPatient().getId(), referral.getHospital().getId());
            note.addLink(EncounterNoteLink.builder()
                .artifactType(EncounterNoteLinkType.REFERRAL)
                .artifactId(referral.getId())
                .artifactCode(referral.getCareContext() != null ? referral.getCareContext().name() : null)
                .artifactDisplay(trimToNull(referral.getReferralReason()))
                .artifactStatus(referral.getStatus() != null ? referral.getStatus().name() : null)
                .linkedAt(LocalDateTime.now())
                .build());
        }
    }

    private void recordNoteHistory(Encounter encounter,
                                   EncounterNote note,
                                   String changeType,
                                   String changedBy) {
        if (note == null) {
            return;
        }
        EncounterNoteHistory history = EncounterNoteHistory.builder()
            .encounterId(encounter.getId())
            .noteId(note.getId())
            .template(note.getTemplate())
            .changedAt(LocalDateTime.now())
            .changedBy(changedBy)
            .changeType(changeType)
            .contentSnapshot(buildNoteContentSnapshot(note))
            .metadataSnapshot(buildNoteMetadataSnapshot(note))
            .build();
        encounterNoteHistoryRepository.save(history);
    }

    private String buildNoteContentSnapshot(EncounterNote note) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("template", note.getTemplate());
        snapshot.put("chiefComplaint", note.getChiefComplaint());
        snapshot.put("historyOfPresentIllness", note.getHistoryOfPresentIllness());
        snapshot.put("reviewOfSystems", note.getReviewOfSystems());
        snapshot.put("physicalExam", note.getPhysicalExam());
        snapshot.put("diagnosticResults", note.getDiagnosticResults());
        snapshot.put("subjective", note.getSubjective());
        snapshot.put("objective", note.getObjective());
        snapshot.put("assessment", note.getAssessment());
        snapshot.put("plan", note.getPlan());
        snapshot.put("implementation", note.getImplementation());
        snapshot.put("evaluation", note.getEvaluation());
        snapshot.put("patientInstructions", note.getPatientInstructions());
        snapshot.put("summary", note.getSummary());
        snapshot.put("addenda", note.getAddenda() != null ? note.getAddenda().size() : 0);
        List<Map<String, Object>> addendaEntries = new ArrayList<>();
        if (note.getAddenda() != null) {
            for (EncounterNoteAddendum addendum : note.getAddenda()) {
                addendaEntries.add(addendumSnapshot(addendum));
            }
        }
        snapshot.put("addendaEntries", addendaEntries);
        List<Map<String, Object>> linkEntries = new ArrayList<>();
        for (EncounterNoteLink link : note.getLinks()) {
            linkEntries.add(linkSnapshot(link));
        }
        snapshot.put("links", linkEntries);
        return toJson(snapshot);
    }

    private static Map<String, Object> addendumSnapshot(EncounterNoteAddendum addendum) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("authorUserId", addendum.getAuthor() != null ? addendum.getAuthor().getId() : null);
        entry.put("authorName", addendum.getAuthorName());
        entry.put("authorCredentials", addendum.getAuthorCredentials());
        entry.put("content", addendum.getContent());
        entry.put("eventOccurredAt", addendum.getEventOccurredAt() != null ? addendum.getEventOccurredAt().toString() : null);
        entry.put("documentedAt", addendum.getDocumentedAt() != null ? addendum.getDocumentedAt().toString() : null);
        entry.put(FIELD_SIGNED_AT, addendum.getSignedAt() != null ? addendum.getSignedAt().toString() : null);
        return entry;
    }

    private static Map<String, Object> linkSnapshot(EncounterNoteLink link) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("artifactType", link.getArtifactType() != null ? link.getArtifactType().name() : null);
        entry.put("artifactId", link.getArtifactId());
        entry.put("artifactCode", link.getArtifactCode());
        entry.put("artifactDisplay", link.getArtifactDisplay());
        entry.put("artifactStatus", link.getArtifactStatus());
        return entry;
    }

    private String buildNoteMetadataSnapshot(EncounterNote note) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("authorUserId", note.getAuthor() != null ? note.getAuthor().getId() : null);
        snapshot.put("authorStaffId", note.getAuthorStaff() != null ? note.getAuthorStaff().getId() : null);
        snapshot.put("authorName", note.getAuthorName());
        snapshot.put("authorCredentials", note.getAuthorCredentials());
        snapshot.put("lateEntry", note.isLateEntry());
        snapshot.put("eventOccurredAt", note.getEventOccurredAt());
        snapshot.put("documentedAt", note.getDocumentedAt());
        snapshot.put("attestAccuracy", note.isAttestAccuracy());
        snapshot.put("attestNoAbbreviations", note.isAttestNoAbbreviations());
        snapshot.put("attestSpellCheck", note.isAttestSpellCheck());
        snapshot.put(FIELD_SIGNED_AT, note.getSignedAt());
        snapshot.put("signedByName", note.getSignedByName());
        snapshot.put("signedByCredentials", note.getSignedByCredentials());
        snapshot.put("signatureValue", note.getSignatureValue());
        snapshot.put("requiresCosign", note.isRequiresCosign());
        snapshot.put("cosignedAt", note.getCosignedAt());
        snapshot.put("linkedArtifacts", note.getLinks() != null
            ? note.getLinks().stream().map(EncounterNoteLink::getArtifactId).toList()
            : Collections.emptyList());
        return toJson(snapshot);
    }

    private NoteAuthor resolveNoteAuthor(UUID requestedStaffId,
                                         UUID requestedUserId,
                                         String requestedDisplayName,
                                         Staff defaultStaff,
                                         Locale locale) {
        Staff staff = resolveAuthorStaff(requestedStaffId, defaultStaff);
        User user = resolveAuthorUser(requestedUserId, staff);
        String displayName = trimToNull(requestedDisplayName);
        if (displayName == null && user != null) {
            displayName = joinName(user.getFirstName(), user.getLastName());
        }
        if (displayName == null && staff != null && staff.getUser() != null) {
            displayName = joinName(staff.getUser().getFirstName(), staff.getUser().getLastName());
        }
        String actorIdentifier = determineActorIdentifier(displayName, user, staff, defaultStaff);
        return new NoteAuthor(user, staff, displayName, actorIdentifier, false);
    }

    /**
     * D406: the author of a note written through the API is the signed-in user.
     * A staff or user id in the body is accepted only when it names that user;
     * anything else is a write in someone else's name and is refused. Without a
     * session (internal callers) the legacy resolution applies.
     */
    private NoteAuthor resolveSessionNoteAuthor(Encounter encounter,
                                                UUID requestedStaffId,
                                                UUID requestedUserId,
                                                String requestedDisplayName,
                                                Locale locale) {
        UUID currentUserId = roleValidator.getCurrentUserId();
        if (currentUserId == null) {
            return resolveNoteAuthor(requestedStaffId, requestedUserId, requestedDisplayName,
                encounter.getStaff(), locale);
        }
        UUID encounterHospitalId = encounter.getHospital() != null ? encounter.getHospital().getId() : null;
        Staff staff = encounterHospitalId == null ? null
            : staffRepository.findByUserIdAndHospitalId(currentUserId, encounterHospitalId).orElse(null);
        if (requestedStaffId != null && (staff == null || !requestedStaffId.equals(staff.getId()))) {
            throw new org.springframework.security.access.AccessDeniedException(
                "A note can only be written in the signed-in clinician's own name.");
        }
        if (requestedUserId != null && !requestedUserId.equals(currentUserId)) {
            throw new org.springframework.security.access.AccessDeniedException(
                "A note can only be written in the signed-in clinician's own name.");
        }
        User user = staff != null && staff.getUser() != null
            ? staff.getUser()
            : userRepository.findById(currentUserId)
                .orElseThrow(() -> new ResourceNotFoundException("user.notfound", currentUserId));
        String displayName = joinName(user.getFirstName(), user.getLastName());
        if (displayName == null) {
            displayName = user.getUsername();
        }
        String actorIdentifier = determineActorIdentifier(displayName, user, staff, null);
        return new NoteAuthor(user, staff, displayName, actorIdentifier, true);
    }

    private static boolean isSameUser(User a, User b) {
        return a != null && b != null && a.getId() != null && a.getId().equals(b.getId());
    }

    private Staff resolveAuthorStaff(UUID requestedStaffId, Staff defaultStaff) {
        if (requestedStaffId == null) {
            return defaultStaff;
        }
        return staffRepository.findById(requestedStaffId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_STAFF_NOT_FOUND, requestedStaffId));
    }

    private User resolveAuthorUser(UUID requestedUserId, Staff authorStaff) {
        if (requestedUserId != null) {
            return userRepository.findById(requestedUserId)
                .orElseThrow(() -> new ResourceNotFoundException("user.notfound", requestedUserId));
        }
        if (authorStaff != null && authorStaff.getUser() != null) {
            return authorStaff.getUser();
        }
        throw new BusinessException("encounter.note.author.required");
    }

    private String determineActorIdentifier(String displayName,
                                            User authorUser,
                                            Staff authorStaff,
                                            Staff fallbackStaff) {
        if (authorUser != null && authorUser.getEmail() != null) {
            return authorUser.getEmail();
        }
        if (displayName != null) {
            return displayName;
        }
        if (authorStaff != null && authorStaff.getUser() != null && authorStaff.getUser().getEmail() != null) {
            return authorStaff.getUser().getEmail();
        }
        if (fallbackStaff != null && fallbackStaff.getUser() != null && fallbackStaff.getUser().getEmail() != null) {
            return fallbackStaff.getUser().getEmail();
        }
        return null;
    }

    private void validateAuthorScope(Encounter encounter, Staff authorStaff) {
        if (authorStaff == null) {
            return;
        }
        if (authorStaff.getHospital() == null || encounter.getHospital() == null
            || !Objects.equals(authorStaff.getHospital().getId(), encounter.getHospital().getId())) {
            throw new BusinessException(MSG_ENCOUNTER_STAFF_HOSPITAL_MISMATCH);
        }
    }

    private void validateArtifactScope(Encounter encounter,
                                       UUID artifactPatientId,
                                       UUID artifactHospitalId) {
        if (!Objects.equals(encounter.getPatient().getId(), artifactPatientId)
            || !Objects.equals(encounter.getHospital().getId(), artifactHospitalId)) {
            throw new BusinessException("encounter.note.link.scope");
        }
    }

    private EncounterNoteAddendumResponseDTO toAddendumResponse(EncounterNoteAddendum addendum) {
        return EncounterNoteAddendumResponseDTO.builder()
            .id(addendum.getId())
            .content(addendum.getContent())
            .eventOccurredAt(addendum.getEventOccurredAt())
            .documentedAt(addendum.getDocumentedAt())
            .signedAt(addendum.getSignedAt())
            .authorName(addendum.getAuthorName())
            .authorCredentials(addendum.getAuthorCredentials())
            .attestAccuracy(addendum.isAttestAccuracy())
            .attestNoAbbreviations(addendum.isAttestNoAbbreviations())
            .build();
    }

    private String resolveAuthorName(String requestedName, NoteAuthor author) {
        String name = trimToNull(requestedName);
        if (name != null) {
            return name;
        }
        if (author.displayName() != null) {
            return author.displayName();
        }
        return null;
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void setStringIfPresent(String value, Consumer<String> setter) {
        if (value != null) {
            setter.accept(value);
        }
    }

    private record NoteAuthor(User user,
                              Staff staff,
                              String displayName,
                              String actorIdentifier,
                              boolean sessionResolved) {}

    private record EncounterResolution(Patient patient,
                                       Staff staff,
                                       Hospital hospital,
                                       Appointment appointment,
                                       Department department,
                                       UserRoleHospitalAssignment assignment,
                                       UUID hospitalId,
                                       UUID userId) {}

    private record TextFieldMapping(Function<EncounterNoteRequestDTO, String> requestExtractor,
                                    BiConsumer<EncounterNote, String> noteSetter) {}

    @Override
    @Transactional
    public EncounterResponseDTO getEncounterById(UUID id, Locale locale) {
        EncounterReadScope scope = resolveEncounterReadScope(EncounterReaderRoles.DETAIL);
        Encounter e = encounterRepository.findById(id)
            .orElseThrow(() -> encounterNotFound(id));

        requireEncounterReadable(e, scope);

        // QA D1960 (the D1910 class on the by-id read): a patient, or staff reading their own visit
        // outside their hospital, read the patient's copy: the signed note only, never a draft entry.
        return readsAsItsPatient(e, scope) ? encounterMapper.toPatientPortalEncounterResponseDTO(e)
            : encounterMapper.toEncounterResponseDTO(e);
    }

    /** After {@link #requireEncounterReadable}: was the encounter readable only because the caller is its patient? */
    private static boolean readsAsItsPatient(Encounter encounter, EncounterReadScope scope) {
        if (scope.subject()) {
            return true;
        }
        UUID encounterHospitalId = encounter.getHospital() != null ? encounter.getHospital().getId() : null;
        return !scope.crossTenant() && !isAtCallerHospital(encounterHospitalId, scope.hospitalId());
    }

    /**
     * What a caller may reach, resolved from the authentication alone and
     * <b>before</b> any encounter is read.
     *
     * @param subject        true when the caller is a patient principal and
     *                       nothing else, so ownership is the whole boundary
     * @param hospitalId     the hospital bounding a non-subject caller
     * @param crossTenant    true only for a verified super-admin in global
     *                       view. An explicit decision, never inferred from a
     *                       {@code null} hospital: a null that meant "open"
     *                       is how the earlier draft failed open.
     * @param ownerFallback  whether owning the encounter is by itself a
     *                       reason for a non-subject caller to read it: only
     *                       when the endpoint admits {@code ROLE_PATIENT} AND
     *                       the caller holds it
     */
    private record EncounterReadScope(boolean subject, UUID hospitalId,
                                      boolean crossTenant, boolean ownerFallback) {}

    /**
     * Resolve the boundary for an encounter READ. Who the caller is decides
     * which boundary applies, and nothing here touches the requested id — so
     * a caller who cannot be placed at all is told so plainly, before the
     * lookup, where the answer cannot reveal whether the id is real.
     *
     * <p><b>A patient principal is bounded by ownership, not by a hospital.</b>
     * Their own records follow them across tenants — {@code readEncountersForPatient}
     * says so outright ("a patient reading their own, who has no acting
     * hospital, keeps the unscoped read", E9 #59e), and a patient seen at a
     * second hospital is an expected shape. Scoping them to the one hospital
     * their JWT pins as primary would refuse them their own after-visit
     * summary from the other one, on an endpoint whose own description
     * promises "patients may access their own encounter's AVS".
     *
     * <p><b>Everyone else is bounded by the hospital</b>
     * {@code requireActiveHospitalId()} resolves: the {@code X-Hospital-Id}
     * override, else the context, else a single active assignment. A
     * super-admin who has pinned one hospital with the scope chip is bounded
     * by it, exactly as {@code list} and {@code readEncountersForPatient}
     * already are.
     *
     * <p><b>Reading across tenants needs the verified flag, not a null.</b>
     * {@code requireActiveHospitalId()} returns {@code null} on two roads.
     * Step 1 is {@code HospitalContext.isSuperAdmin()} — what
     * {@code isSuperAdminFromJwtClaim()} reads. Step 4 is a safety net that
     * fires only when that flag is FALSE yet {@code isSuperAdminFromAuth()}
     * matches: it reads the authorities collection, accepts a bare
     * {@code SUPER_ADMIN} string as well as the prefixed one, and is the road
     * {@code RoleValidator}'s own javadoc warns an impersonation context could
     * take. Failing open on {@code null} let step 4 hand out every tenant's
     * after-visit summary and note trail — the defect this method exists to
     * close. So a {@code null} scope reads across tenants only when
     * {@code isSuperAdminFromJwtClaim()} agrees, and is otherwise refused.
     *
     * <p>What that flag is, traced rather than assumed: on the password path
     * it is the signed {@code isSuperAdmin} claim OR the authentication's
     * authorities holding {@code ROLE_SUPER_ADMIN} — and those authorities are
     * the signed {@code roles} claim plus {@code RoleExpansion}, which widens a
     * super-admin but never grants {@code ROLE_SUPER_ADMIN} to anyone else.
     * On the Keycloak path it is {@code hasAuthority(ROLE_SUPER_ADMIN)} over
     * the Keycloak-signed token, and no class under {@code security.oidc}
     * references impersonation. On both paths it therefore reduces to
     * signed-token content today. It stops being safe the day anything writes
     * a {@code ROLE_SUPER_ADMIN} authority that did not come from the token —
     * a design fragility of the flag, not of this guard.
     *
     * <p>Which roles count as "not the subject" differs per endpoint — see
     * {@link EncounterReaderRoles}, and never pass a union of its sets.
     *
     * @param endpoint the endpoint being served: its non-subject roles and
     *        whether it admits {@code ROLE_PATIENT}, both pinned against its
     *        compiled annotation by {@code EncounterReaderRolesMirrorTest}
     * @throws BusinessException when a non-subject caller has no resolvable
     *         hospital and is not a verified super-admin — an actionable
     *         "select an active hospital", raised before any row is read so
     *         it cannot serve as an existence oracle
     */
    private EncounterReadScope resolveEncounterReadScope(EncounterReaderRoles.ReadEndpoint endpoint) {
        // Who is a patient here, and whose record it is, are asked of the one
        // PatientSubjectReadGuard every patient-subject read uses: the caller
        // is resolved through ControllerAuthUtils (the appUserId claim on a
        // Keycloak token), never roleValidator.getCurrentUserId(), which is
        // null on a JwtAuthenticationToken and would refuse the owner.
        // Both halves, or no fallback: the endpoint must admit patients, and
        // the caller must hold the patient grant (the guard's ownsAsItsPatient).
        boolean ownerFallback = endpoint.admitsPatient();
        if (subjectReadGuard.isPatientOnly(endpoint.nonSubjectRoles())) {
            return new EncounterReadScope(true, null, false, ownerFallback);
        }
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId != null) {
            return new EncounterReadScope(false, hospitalId, false, ownerFallback);
        }
        if (roleValidator.isSuperAdminFromJwtClaim()) {
            return new EncounterReadScope(false, null, true, ownerFallback);
        }
        // requireActiveHospitalId()'s step-4 null: the authorities say
        // super-admin and the verified flag does not. Refused, before the
        // lookup, with the same answer as any caller who has no hospital.
        throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
    }

    /**
     * Apply the boundary {@link #resolveEncounterReadScope} worked out.
     *
     * <p>404, and the same answer a missing id gets — same key, same single
     * argument — so a refusal cannot be told apart from an absence. That
     * holds for a stranger's encounter, for an encounter at another hospital,
     * and for a principal that resolves to no patient row at all.
     *
     * <p>This is the read-side twin of {@link #requireEncounterInScope},
     * which does the same job for every mutating path. Refusing a NULL
     * hospital on the encounter rather than waving it through is that twin's
     * rule, for the same reason: an encounter we cannot place is exactly the
     * one not to hand out. {@code Encounter.hospital} is
     * {@code nullable = false}, so no stored row reaches that branch; it is
     * there so a future nullable column, or an unsaved entity arriving from
     * some other path, cannot silently become platform-readable.
     */
    private void requireEncounterReadable(Encounter encounter, EncounterReadScope scope) {
        if (scope.subject()) {
            if (!subjectReadGuard.callerOwns(encounter.getPatient())) {
                throw encounterNotFound(encounter.getId());
            }
            return;
        }
        if (scope.crossTenant()) {
            // A verified super-admin in global view. A null hospitalId WITHOUT
            // this bit falls through and is refused by the comparison below.
            return;
        }
        UUID encounterHospitalId = encounter.getHospital() != null ? encounter.getHospital().getId() : null;
        if (isAtCallerHospital(encounterHospitalId, scope.hospitalId())) {
            return;
        }
        // Staff who are also patients. A nurse at hospital A who was a patient
        // at hospital B is classed non-subject by her clinical role and so
        // held to A — which refused her her OWN after-visit summary from B, on
        // an endpoint that promises patients may read their own. Owning the
        // encounter is a reason to read it wherever the caller works, but only
        // on an endpoint whose annotation admits ROLE_PATIENT: note history
        // does not, and ownership must not widen it. And only for a caller who
        // holds ROLE_PATIENT: the link alone is not the grant.
        if (scope.ownerFallback() && subjectReadGuard.ownsAsItsPatient(encounter.getPatient())) {
            return;
        }
        throw encounterNotFound(encounter.getId());
    }

    /**
     * The one hospital-boundary predicate, shared by every encounter read
     * ({@link #requireEncounterReadable}) and every scoped encounter write
     * ({@link #requireEncounterInScope}) so the two cannot drift. Every
     * mutating path but {@code deleteEncounter} goes through
     * {@code requireEncounterInScope}; delete is {@code ROLE_SUPER_ADMIN}-only
     * and global by design. A NULL on
     * either side is outside: an encounter we cannot place is exactly the one
     * not to hand out or write to, and a caller with no hospital has none to
     * be inside. {@code Encounter.hospital} is {@code nullable = false}, so no
     * stored row reaches the first case.
     */
    private static boolean isAtCallerHospital(UUID encounterHospitalId, UUID callerHospitalId) {
        return encounterHospitalId != null && encounterHospitalId.equals(callerHospitalId);
    }

    @Override
    @Transactional
    public List<EncounterResponseDTO> getEncountersByDoctorId(UUID staffId, Locale locale) {
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_STAFF_NOT_FOUND, staffId));

        if (staff.getUser() == null || !roleValidator.isEncounterProvider(staff.getUser().getId(), null)) {
            throw new BusinessException(MSG_ENCOUNTER_STAFF_INVALID);
        }

        // SECURITY: Scope results to caller's active hospital
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        // QA D759: a prescription's anchor is not a visit.
        List<Encounter> encounters = (activeHospitalId == null ? encounterRepository.findByStaff_Id(staffId)
                : encounterRepository.findByStaff_IdAndHospital_Id(staffId, activeHospitalId)).stream()
            .filter(e -> !e.isPrescriptionAnchor())
            .toList();

        return encounters.stream()
            .map(encounterMapper::toEncounterResponseDTO)
            .toList();
    }

    @Override
    @Transactional
    public Page<EncounterResponseDTO> list(UUID patientId,
                                           UUID staffId,
                                           UUID hospitalId,
                                           LocalDateTime from,
                                           LocalDateTime to,
                                           EncounterStatus status,
                                           Pageable pageable,
                                           Locale locale) {
        // ── Tenant isolation ──────────────────────────────────────────
        // Match the ConsultationServiceImpl.getAllConsultations pattern
        // (docs/super-admin-cross-tenant-design.md): when no hospitalId
        // is supplied, fall back to the X-Hospital-Id header. If that
        // resolution returns null we are guaranteed to be a super-admin
        // in cross-tenant ("global view") mode — RoleValidator throws
        // for non-super-admins with no scope — so we leave hospitalId
        // null and the spec below issues an unscoped findAll.
        if (hospitalId == null) {
            hospitalId = roleValidator.requireActiveHospitalId();
        }

        // QA D759: a prescription's anchor is not a visit; filtered in the
        // query so the page counts stay right.
        Specification<Encounter> spec = alwaysTrue().and(notPrescriptionAnchor());

        if (patientId != null)  spec = spec.and(eqUuid("patient.id", patientId));
        if (staffId != null)    spec = spec.and(eqUuid("staff.id", staffId));
        if (hospitalId != null) spec = spec.and(eqUuid("hospital.id", hospitalId));
        if (from != null)       spec = spec.and(ge("encounterDate", from));
        if (to != null)         spec = spec.and(le("encounterDate", to));
        if (status != null)     spec = spec.and(eqEnum("status", status));

        return encounterRepository.findAll(spec, pageable)
            .map(encounterMapper::toEncounterResponseDTO);
    }

    private static Specification<Encounter> notPrescriptionAnchor() {
        return (root, q, cb) -> cb.or(
            cb.isNull(root.get("notes")),
            cb.notEqual(root.get("notes"), Encounter.PRESCRIPTION_ANCHOR_NOTE));
    }

    /** Always-true base spec to keep chaining safe & typed. */
    private static Specification<Encounter> alwaysTrue() {
        return (root, q, cb) -> cb.conjunction();
    }

    private static Specification<Encounter> eqUuid(String path, UUID value) {
        return (root, q, cb) -> cb.equal(getPath(root, path), value);
    }

    private static <E extends Enum<E>> Specification<Encounter> eqEnum(String path, E value) {
        return (root, q, cb) -> cb.equal(getPath(root, path), value);
    }

    private static Specification<Encounter> ge(String path, LocalDateTime value) {
        return (root, q, cb) -> cb.greaterThanOrEqualTo(getPath(root, path), value);
    }
    private static Specification<Encounter> le(String path, LocalDateTime value) {
        return (root, q, cb) -> cb.lessThanOrEqualTo(getPath(root, path), value);
    }

    @SuppressWarnings("unchecked")
    private static <X> Path<X> getPath(From<?, ?> root, String dotPath) {
        Path<?> p = root;
        for (String part : dotPath.split("\\.")) {
            p = p.get(part);
        }
        return (Path<X>) p;
    }

    public EncounterTreatmentResponseDTO toDto(EncounterTreatment entity) {
        if (entity == null) return null;

        String staffFullName = null;
        if (entity.getStaff() != null && entity.getStaff().getUser() != null) {
            staffFullName = joinName(entity.getStaff().getUser().getFirstName(),
                entity.getStaff().getUser().getLastName());
        } else if (entity.getStaff() != null) {
            staffFullName = entity.getStaff().getName();
        }

        return EncounterTreatmentResponseDTO.builder()
            .id(entity.getId())
            .encounterId(entity.getEncounter() != null ? entity.getEncounter().getId() : null)
            .encounterType(entity.getEncounter() != null ? entity.getEncounter().getEncounterType() : null)
            .patientId(entity.getEncounter() != null && entity.getEncounter().getPatient() != null
                ? entity.getEncounter().getPatient().getId() : null)
            .patientFullName(entity.getEncounter() != null && entity.getEncounter().getPatient() != null
                ? entity.getEncounter().getPatient().getFullName()
                : null)
            .patientPhoneNumber(entity.getEncounter() != null && entity.getEncounter().getPatient() != null
                ? entity.getEncounter().getPatient().getPhoneNumberPrimary() : null)
            .treatmentId(entity.getTreatment() != null ? entity.getTreatment().getId() : null)
            .treatmentName(entity.getTreatment() != null ? entity.getTreatment().getName() : null)
            .staffId(entity.getStaff() != null ? entity.getStaff().getId() : null)
            .staffFullName(staffFullName)
            .performedAt(entity.getPerformedAt())
            .outcome(entity.getOutcome())
            .notes(entity.getNotes())
            .build();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<EncounterResponseDTO> getEncountersByPatientIdentifier(String identifier, Locale locale) {
        Patient patient = patientRepository.findByUsernameOrEmail(identifier)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFoundByIdentifier", identifier));

        return readEncountersForPatient(patient.getId());
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<EncounterResponseDTO> getEncountersByPatientId(UUID patientId, Locale locale) {
        if (!patientRepository.existsById(patientId)) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        return readEncountersForPatient(patientId);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<EncounterResponseDTO> getEncountersForPortalPatient(UUID patientId) {
        return encounterRepository.findByPatient_Id(patientId).stream()
            // QA D759: a prescription's anchor is not a visit; five of them
            // read as five consultations for one real visit.
            .filter(e -> !e.isPrescriptionAnchor())
            // #965 review: never the staff list of a stay's entries (other
            // clinicians' unsigned drafts) nor clinician user ids.
            .map(encounterMapper::toPatientPortalEncounterResponseDTO)
            .toList();
    }

    /**
     * E9 #59e — encounters follow the patient across the readable hospitals
     * when the caller acts in one, read at the database rather than every
     * tenant's rows. A foreign encounter in a sensitive category (decision D3)
     * is withheld here and opens through break-the-glass (E9 #62); every
     * foreign row surfaced is accounted. A super-admin in global view — and a
     * patient reading their own, who has no acting hospital — keeps the
     * unscoped read.
     */
    private List<EncounterResponseDTO> readEncountersForPatient(UUID patientId) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            return encounterRepository.findByPatient_Id(patientId).stream()
                .filter(e -> !e.isPrescriptionAnchor())
                .map(encounterMapper::toEncounterResponseDTO)
                .toList();
        }
        UUID requesterUserId = roleValidator.getCurrentUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, activeHospitalId);
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, activeHospitalId);
        // QA D759: a prescription's anchor is not a visit, for staff either.
        List<Encounter> encounters = encounterRepository
            .findByPatient_IdAndHospital_IdInOrderByEncounterDateDesc(patientId, readable).stream()
            .filter(e -> !e.isPrescriptionAnchor())
            .filter(e -> CrossHospitalRows.maySurface(e.getHospital(), activeHospitalId, sensitivityClassifier.effectiveCategory(e), unlocked))
            .toList();
        reachRecorder.recordReach(patientId, activeHospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(encounters.stream().map(e -> CrossHospitalReachRecorder.hospitalIdOf(e.getHospital())).toList(), activeHospitalId),
            "Cross-hospital encounter read on the treatment relationship");
        return encounters.stream()
            .map(encounterMapper::toEncounterResponseDTO)
            .toList();
    }

    private void requireAtLeastOne(String label, Object... values) {
        for (Object v : values) {
            if (v == null) continue;
            if (v instanceof CharSequence s) {
                if (!s.toString().trim().isEmpty()) return;
            } else {
                return;
            }
        }
        throw new BusinessException("encounter.provideOneOf", label);
    }

    // ──────────────────────────────────────────────────────────────
    // MVP 2 — Atomic triage submission
    // ──────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public com.example.hms.payload.dto.TriageSubmissionResponseDTO submitTriage(
            UUID encounterId,
            com.example.hms.payload.dto.TriageSubmissionRequestDTO request,
            String actorUsername,
            boolean isSuperAdmin,
            UUID callerHospitalId) {

        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(encounter.getPatient());
        // Guard: only ARRIVED or TRIAGE encounters may receive triage
        EncounterStatus current = encounter.getStatus();
        if (current != EncounterStatus.ARRIVED && current != EncounterStatus.TRIAGE) {
            throw new BusinessException("encounter.triage.submitWrongStatus", EncounterStatus.labelOf(current));
        }
        // QA D511: no acuity, no triage — the patient would reach the doctor's
        // queue unranked. The DTO refuses it at the edge; this keeps any other
        // caller of the service honest.
        if (request == null || request.getEsiScore() == null) {
            throw new com.example.hms.exception.FieldBusinessException("esiScore", "triage.esi.required");
        }
        requireTriageFindings(request);
        // (a) Record vital signs as PatientVitalSign
        com.example.hms.model.PatientVitalSign vital = buildVitalSign(encounter, request, actorUsername);
        // QA D1077: no fundal height for a man, no head circumference for an
        // adult: the one rule every vitals write goes through before it is saved.
        com.example.hms.service.support.PatientMeasureRules.requireVitalSignApplicable(
            vital, request.getFundalHeightCm(), java.time.LocalDate.now(java.time.ZoneId.systemDefault()));
        // QA D1564: triage judged nothing; the shared judgement now flags the set, a
        // newborn's against the newborn bands. It warns and escalates, never refuses.
        com.example.hms.service.vitals.VitalSignJudgement.Judgement judgement = vitalSignJudgement.judge(vital);
        com.example.hms.model.PatientVitalSign savedVital = patientVitalSignRepository.save(vital);
        // QA D265 (D207 on the triage path): a triage set scoring MEDIUM/HIGH
        // alerts the triage nurse and the visit's clinician, through the same
        // escalation every other vitals path uses.
        com.example.hms.service.vitals.MaternalEarlyWarningService.PageStatus maternalPage =
            vitalSignJudgement.escalate(vital, judgement,
                encounter.getPatient() != null ? encounter.getPatient().getId() : null,
                encounter.getHospital() != null ? encounter.getHospital().getId() : null,
                actorUsername, visitPhysicianUsername(encounter));

        // (b) Update chief complaint on encounter (override with triage value if provided)
        if (request.getChiefComplaint() != null && !request.getChiefComplaint().isBlank()) {
            encounter.setChiefComplaint(request.getChiefComplaint().trim());
        }

        // (c) Set ESI score and map to EncounterUrgency
        if (request.getEsiScore() != null) {
            encounter.setEsiScore(request.getEsiScore());
            encounter.setUrgency(mapEsiToUrgency(request.getEsiScore()));
        }

        // (d) Room assignment
        if (request.getRoomAssignment() != null && !request.getRoomAssignment().isBlank()) {
            encounter.setRoomAssignment(request.getRoomAssignment().trim());
            encounter.setRoomedTimestamp(LocalDateTime.now());
        }

        // (e) Transition ARRIVED → TRIAGE → WAITING_FOR_PHYSICIAN
        LocalDateTime now = LocalDateTime.now();
        EncounterStatus previousStatus = encounter.getStatus();
        encounter.setTriageTimestamp(now);
        encounter.setStatus(EncounterStatus.WAITING_FOR_PHYSICIAN);

        Encounter saved = encounterRepository.save(encounter);
        com.example.hms.config.PlanModuleInterceptor.noteTriage(saved);
        trackerEventPublisher.publishStatusTransition(saved,
                previousStatus != null ? previousStatus.name() : null,
                EncounterStatus.WAITING_FOR_PHYSICIAN.name());

        return com.example.hms.payload.dto.TriageSubmissionResponseDTO.builder()
                .encounterId(saved.getId())
                .encounterStatus(saved.getStatus().name())
                .esiScore(saved.getEsiScore())
                .urgency(saved.getUrgency() != null ? saved.getUrgency().name() : null)
                .roomAssignment(saved.getRoomAssignment())
                .triageTimestamp(saved.getTriageTimestamp())
                .roomedTimestamp(saved.getRoomedTimestamp())
                .chiefComplaint(saved.getChiefComplaint())
                .vitalSignId(savedVital.getId())
                .newbornAlerts(vitalSignJudgement.alerts(judgement))
                .postpartumAlerts(vitalSignJudgement.postpartumAlerts(judgement))
                .hypertensionAlerts(vitalSignJudgement.hypertensionAlerts(judgement))
                .maternalAlerts(vitalSignJudgement.maternalAlerts(judgement, maternalPage))
                .build();
    }

    private static String visitPhysicianUsername(Encounter encounter) {
        Staff provider = encounter.getStaff();
        // The visit's clinician is told of its vital signs while they still work here.
        return com.example.hms.service.support.ActivePractitionerGuard.stillAt(provider, encounter.getHospital())
            && provider.getUser() != null ? provider.getUser().getUsername() : null;
    }

    /**
     * Maps ESI 1-5 to EncounterUrgency.
     */
    private com.example.hms.enums.EncounterUrgency mapEsiToUrgency(int esiScore) {
        return switch (esiScore) {
            case 1 -> com.example.hms.enums.EncounterUrgency.EMERGENT;
            case 2 -> com.example.hms.enums.EncounterUrgency.URGENT;
            case 3 -> com.example.hms.enums.EncounterUrgency.ROUTINE;
            default -> com.example.hms.enums.EncounterUrgency.LOW; // ESI 4-5
        };
    }

    /**
     * Build a PatientVitalSign entity from the triage request.
     */
    private com.example.hms.model.PatientVitalSign buildVitalSign(
            Encounter encounter,
            com.example.hms.payload.dto.TriageSubmissionRequestDTO req,
            String actorUsername) {

        // Resolve recorder staff from username
        Staff staff = null;
        UserRoleHospitalAssignment assignment = null;
        if (actorUsername != null) {
            User user = userRepository.findByUsername(actorUsername).orElse(null);
            if (user != null && encounter.getHospital() != null) {
                staff = staffRepository.findByUserIdAndHospitalId(user.getId(), encounter.getHospital().getId())
                        .orElse(null);
                if (staff != null) {
                    assignment = assignmentRepository
                            .findFirstByUser_IdAndHospital_IdAndActiveTrue(user.getId(), encounter.getHospital().getId())
                            .orElse(null);
                }
            }
        }

        return com.example.hms.model.PatientVitalSign.builder()
                .patient(encounter.getPatient())
                .hospital(encounter.getHospital())
                .recordedByStaff(staff)
                .recordedByAssignment(assignment)
                .recordedAt(LocalDateTime.now())
                .source("TRIAGE")
                .temperatureCelsius(req.getTemperatureCelsius())
                .heartRateBpm(req.getHeartRateBpm())
                .respiratoryRateBpm(req.getRespiratoryRateBpm())
                .systolicBpMmHg(req.getSystolicBpMmHg())
                .diastolicBpMmHg(req.getDiastolicBpMmHg())
                .spo2Percent(req.getSpo2Percent())
                .weightKg(req.getWeightKg())
                // heightCm was accepted from the triage form and silently dropped
                // until V122 gave it a column — the field's first reader.
                .heightCm(req.getHeightCm())
                .onOxygen(req.getOnOxygen())
                .consciousnessLevel(req.getConsciousnessLevel())
                // QA D989: stored chart text is written in the clinician's
                // language, never an English label ("Pain scale: 8").
                // QA D1031: the antenatal fundal height is charted beside it.
                // QA D1169: the pain score and the fundal height are numbers,
                // rendered in the reader's language when read (VitalSignNotes).
                .painScore(req.getPainScale())
                .fundalHeightCm(req.getFundalHeightCm())
                // r54: the organ-damage signs the shared severe-blood-pressure rule reads.
                .organDamageSymptoms(com.example.hms.enums.OrganDamageSymptom.join(req.getOrganDamageSymptoms()))
                // Policy 2026-11-20: the additional concerns the maternal early warning reads.
                .maternalConcerns(com.example.hms.enums.MaternalConcern.join(req.getMaternalConcerns()))
                .build();
    }

    // ──────────────────────────────────────────────────────────────
    // MVP 3 — Nursing Intake Flowsheet
    /**
     * QA D1158 (round 21): a triage records at least one vital sign; an empty
     * form stored an all-null vitals row and sent the patient to the doctor
     * ranked, with no assessment behind the rank.
     *
     * <p>QA D1188 (round 22): the vital signs are the six the triage form asks
     * for - temperature, heart rate, respiratory rate, systolic and diastolic
     * pressure, SpO2 - exactly the portal's rule ("Saisissez au moins un
     * signe vital"). A weight, a height, a pain score, the consciousness level
     * or the oxygen box alone was accepted and ranked the patient: they are
     * recorded WITH a vital sign, never instead of one.
     */
    static void requireTriageFindings(com.example.hms.payload.dto.TriageSubmissionRequestDTO request) {
        com.example.hms.service.support.ClinicalContent.requireAny("vitals", "triage.vitals.required",
            request.getTemperatureCelsius(), request.getHeartRateBpm(), request.getRespiratoryRateBpm(),
            request.getSystolicBpMmHg(), request.getDiastolicBpMmHg(), request.getSpo2Percent());
    }

    /**
     * QA D1188 (round 22): the medication rows of an intake that name a
     * medication. A row with no name (`{}`, `{"medicationName": ""}`, or a
     * dose with no drug) recorded nothing but was counted and written into
     * the doctor's notes as "Médicament sans nom" - and counted as the
     * intake's content. The portal drops such rows before sending; the
     * server drops them too, before the content check.
     */
    static java.util.List<com.example.hms.payload.dto.NursingIntakeRequestDTO.MedicationReconciliationEntry> namedMedications(
            com.example.hms.payload.dto.NursingIntakeRequestDTO request) {
        if (request == null || request.getMedications() == null) {
            return java.util.List.of();
        }
        return request.getMedications().stream()
            .filter(m -> m != null && m.getMedicationName() != null && !m.getMedicationName().isBlank())
            .toList();
    }

    // ──────────────────────────────────────────────────────────────

    @Override
    @org.springframework.transaction.annotation.Transactional
    public com.example.hms.payload.dto.NursingIntakeResponseDTO submitNursingIntake(
            UUID encounterId,
            com.example.hms.payload.dto.NursingIntakeRequestDTO request,
            String actorUsername,
            boolean isSuperAdmin,
            UUID callerHospitalId) {

        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(encounter.getPatient());
        // Guard: intake is allowed for encounters that have been triaged or are waiting
        EncounterStatus current = encounter.getStatus();
        if (current != EncounterStatus.WAITING_FOR_PHYSICIAN
                && current != EncounterStatus.TRIAGE
                && current != EncounterStatus.IN_PROGRESS) {
            throw new BusinessException("encounter.intake.wrongStatus", EncounterStatus.labelOf(current));
        }

        // QA D1158 (round 21): an intake records an assessment. The prefilled
        // complaint alone is not one: an empty form was stored as a completed
        // intake (and a repeat of it too).
        // QA D1188 (round 22): a medication row with no name is not content.
        java.util.List<com.example.hms.payload.dto.NursingIntakeRequestDTO.MedicationReconciliationEntry> medications =
            namedMedications(request);
        if (request != null) {
            request.setMedications(medications);
            // An allergy row names its allergen (@NotBlank at the edge); a null row is dropped too.
            if (request.getAllergies() != null) {
                request.setAllergies(request.getAllergies().stream()
                    .filter(a -> a != null && a.getAllergenDisplay() != null && !a.getAllergenDisplay().isBlank())
                    .toList());
            }
        }
        com.example.hms.service.support.ClinicalContent.requireAny("nursingAssessmentNotes",
            "encounter.intake.contentRequired", request == null ? null : request.getAllergies(),
            medications,
            request == null ? null : request.getNursingAssessmentNotes(),
            request == null ? null : request.getPainAssessment(),
            request == null ? null : request.getFallRiskDetail());

        // Resolve recorder staff
        Staff recorderStaff = resolveStaffFromUsername(actorUsername, encounter.getHospital());

        // (a) Bulk-add/update patient allergies
        int allergyCount = processAllergies(request, encounter, recorderStaff);

        // (b) Record medication reconciliation entries as a nursing note on the encounter
        int medicationCount = 0;
        if (request.getMedications() != null) {
            medicationCount = request.getMedications().size();
        }

        // (c) Build a combined nursing assessment note text
        boolean nursingNoteRecorded = recordNursingNote(request, encounter, medicationCount);

        // (d) Update chief complaint if provided
        if (request.getChiefComplaint() != null && !request.getChiefComplaint().isBlank()) {
            encounter.setChiefComplaint(request.getChiefComplaint().trim());
        }

        // (e) Timestamp intake completion
        LocalDateTime now = LocalDateTime.now();
        encounter.setNursingIntakeTimestamp(now);

        encounterRepository.save(encounter);

        return com.example.hms.payload.dto.NursingIntakeResponseDTO.builder()
                .encounterId(encounter.getId())
                .encounterStatus(encounter.getStatus().name())
                .intakeTimestamp(now)
                .allergyCount(allergyCount)
                .medicationCount(medicationCount)
                .nursingNoteRecorded(nursingNoteRecorded)
                .build();
    }

    /**
     * Process allergy entries from the nursing intake request.
     * Creates new PatientAllergy records for each entry provided.
     */
    private int processAllergies(
            com.example.hms.payload.dto.NursingIntakeRequestDTO request,
            Encounter encounter,
            Staff recorderStaff) {

        if (request.getAllergies() == null || request.getAllergies().isEmpty()) {
            return 0;
        }

        int count = 0;
        // QA D1287 (round 27): an intake that lists an allergy the patient
        // already has active is merged into it (not recorded a second time),
        // and so is the same allergen listed twice in one intake.
        List<com.example.hms.model.PatientAllergy> known = new ArrayList<>();
        if (encounter.getPatient() != null && encounter.getHospital() != null) {
            known.addAll(patientAllergyRepository.findVisibleAt(
                    encounter.getPatient().getId(), encounter.getHospital().getId()));
        }
        for (com.example.hms.payload.dto.PatientAllergyRequestDTO allergyReq : request.getAllergies()) {
            boolean active = allergyReq.getActive() == null || allergyReq.getActive();
            if (active && com.example.hms.service.allergy.ActiveAllergyDuplicates.find(known,
                    allergyReq.getAllergenCode(), allergyReq.getAllergenDisplay(), null).isPresent()) {
                continue;
            }
            com.example.hms.model.PatientAllergy allergy = com.example.hms.model.PatientAllergy.builder()
                    .patient(encounter.getPatient())
                    .hospital(encounter.getHospital())
                    .recordedBy(recorderStaff)
                    .allergenDisplay(allergyReq.getAllergenDisplay())
                    .allergenCode(allergyReq.getAllergenCode())
                    .category(allergyReq.getCategory())
                    .severity(allergyReq.getSeverity())
                    .verificationStatus(allergyReq.getVerificationStatus())
                    .reaction(allergyReq.getReaction())
                    .reactionNotes(allergyReq.getReactionNotes())
                    .onsetDate(allergyReq.getOnsetDate())
                    .lastOccurrenceDate(allergyReq.getLastOccurrenceDate())
                    .recordedDate(allergyReq.getRecordedDate() != null
                            ? allergyReq.getRecordedDate()
                            : java.time.LocalDate.now())
                    .sourceSystem("NURSING_INTAKE")
                    .active(active)
                    .build();
            patientAllergyRepository.save(allergy);
            known.add(allergy);
            count++;
        }
        if (count > 0) {
            // E9 #56 — patients.allergies is the derived summary of the structured rows.
            allergySummarySync.refresh(encounter.getPatient());
        }
        return count;
    }

    /**
     * Build and persist a nursing assessment note on the encounter.
     * Combines nursingAssessmentNotes, painAssessment, fallRiskDetail, and medication
     * reconciliation into the encounter's notes field.
     */
    private boolean recordNursingNote(
            com.example.hms.payload.dto.NursingIntakeRequestDTO request,
            Encounter encounter,
            int medicationCount) {

        StringBuilder noteBuilder = new StringBuilder();

        // QA D952: the section headers are written into the encounter notes,
        // which the doctor reads, so they come from the bundle in the
        // clinician's language rather than English literals.
        appendSectionIfPresent(noteBuilder, storedText("encounter.intake.note.nursingAssessment"),
                request.getNursingAssessmentNotes());
        appendSectionIfPresent(noteBuilder, storedText("encounter.intake.note.painAssessment"),
                request.getPainAssessment());
        appendSectionIfPresent(noteBuilder, storedText("encounter.intake.note.fallRisk"),
                request.getFallRiskDetail());
        appendMedicationReconciliation(noteBuilder, request.getMedications(), medicationCount);

        if (noteBuilder.isEmpty()) {
            return false;
        }

        appendToEncounterNotes(encounter, noteBuilder);
        return true;
    }

    /** Appends a labelled section to the note builder if the content is non-blank. */
    private void appendSectionIfPresent(StringBuilder noteBuilder, String header, String content) {
        if (content != null && !content.isBlank()) {
            noteBuilder.append(header).append("\n").append(content.trim()).append("\n\n");
        }
    }

    /** Appends a medication reconciliation block listing each medication entry. */
    private void appendMedicationReconciliation(
            StringBuilder noteBuilder,
            java.util.List<com.example.hms.payload.dto.NursingIntakeRequestDTO.MedicationReconciliationEntry> medications,
            int medicationCount) {

        if (medications == null || medications.isEmpty()) {
            return;
        }
        noteBuilder.append(storedText("encounter.intake.note.medications", medicationCount)).append("\n");
        for (com.example.hms.payload.dto.NursingIntakeRequestDTO.MedicationReconciliationEntry med : medications) {
            appendMedicationLine(noteBuilder, med);
        }
        noteBuilder.append("\n");
    }

    /** Formats a single medication entry as a dash-prefixed line. */
    private void appendMedicationLine(
            StringBuilder noteBuilder,
            com.example.hms.payload.dto.NursingIntakeRequestDTO.MedicationReconciliationEntry med) {

        noteBuilder.append("- ").append(med.getMedicationName() != null
                ? med.getMedicationName() : storedText("encounter.intake.note.medicationUnknown"));
        if (med.getDosage() != null) noteBuilder.append(" ").append(med.getDosage());
        if (med.getFrequency() != null) noteBuilder.append(" ").append(med.getFrequency());
        if (!med.isStillTaking()) noteBuilder.append(" ").append(storedText("encounter.intake.note.medicationStopped"));
        if (med.getNotes() != null) noteBuilder.append(" — ").append(med.getNotes());
        noteBuilder.append("\n");
    }

    /** Appends the built note to the encounter's existing notes, truncating to 2048 chars. */
    private void appendToEncounterNotes(Encounter encounter, StringBuilder noteBuilder) {
        String existingNotes = encounter.getNotes() != null ? encounter.getNotes() : "";
        String combined = existingNotes.isBlank()
                ? noteBuilder.toString().trim()
                : existingNotes + "\n\n" + storedText("encounter.intake.note.separator") + "\n"
                    + noteBuilder.toString().trim();

        if (combined.length() > 2048) {
            combined = combined.substring(0, 2048);
        }
        encounter.setNotes(combined);
    }

    /** The follow-up and the discharge diagnoses the check-out sent, onto the encounter. */
    private void storeDischargeData(Encounter encounter, com.example.hms.payload.dto.clinical.CheckOutRequestDTO request) {
        if (request == null) {
            return;
        }
        encounter.setFollowUpInstructions(request.getFollowUpInstructions());
        if (request.getDischargeDiagnoses() != null && !request.getDischargeDiagnoses().isEmpty()) {
            encounter.setDischargeDiagnoses(checkOutMapper.serializeDiagnoses(request.getDischargeDiagnoses()));
        }
    }

    /**
     * MVP 6 — Check-Out & After-Visit Summary.
     * Atomically: (a) transitions encounter → COMPLETED, (b) transitions linked appointment → COMPLETED,
     * (c) records checkout timestamp + discharge data, (d) returns AVS.
     */
    @Override
    @Transactional
    public com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO checkOut(
            UUID encounterId,
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO request,
            String actorUsername,
            boolean isSuperAdmin,
            UUID callerHospitalId) {

        // QA D1246 (round 25): an after-visit summary says something.
        // QA round 29: the body is read before the lookup, so an empty one is
        // named whatever the visit's state.
        AfterVisitSummaryContent.require(
            request != null ? request.getFollowUpInstructions() : null,
            request != null ? request.getDischargeDiagnoses() : null);

        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        // Guard: only non-terminal encounters may be checked out
        EncounterStatus current = encounter.getStatus();
        if (current != null && current.isClosed()) {
            throw new BusinessException("encounter.checkout.alreadyClosed", EncounterStatus.labelOf(current));
        }
        // QA D788: and only once the clinician has completed the examination. A
        // visit nobody saw is closed through closeUnseen, never as a consultation.
        EncounterClosureRules.requireCheckoutable(current, EncounterClosureRules.callerIsClinician());
        // QA D1099: the check-out of a visit still IN_PROGRESS ends the
        // examination ("Sortie" on the tracker): the examining clinician's.
        if (current == EncounterStatus.IN_PROGRESS) {
            EncounterClosureRules.requireExaminingClinician(encounter);
        }

        LocalDateTime now = LocalDateTime.now();

        // (a) Transition encounter → COMPLETED
        EncounterStatus previousStatus = encounter.getStatus();
        encounter.setStatus(EncounterStatus.COMPLETED);
        encounter.setCheckoutTimestamp(now);

        // (b) Store discharge data
        storeDischargeData(encounter, request);

        encounterRepository.save(encounter);
        trackerEventPublisher.publishStatusTransition(encounter,
                previousStatus != null ? previousStatus.name() : null,
                EncounterStatus.COMPLETED.name());
        // The desk never waits for the doctor: an unsigned note goes to its author's in-basket.
        if (unsignedNotes != null) {
            unsignedNotes.visitClosed(encounter);
        }
        upsertDischargeSummaryForCheckout(encounter, request, now);
        notifyPatientAfterVisitSummary(encounter);

        // (c) Transition linked appointment → COMPLETED
        Appointment appointment = encounter.getAppointment();
        if (appointment != null
                && appointment.getStatus() != com.example.hms.enums.AppointmentStatus.COMPLETED
                && appointment.getStatus() != com.example.hms.enums.AppointmentStatus.CANCELLED) {
            appointment.setStatus(com.example.hms.enums.AppointmentStatus.COMPLETED);
            appointmentRepository.save(appointment);
            // QA D985 (branch C1): the recall this visit answered is fulfilled,
            // by the one rule the status action uses.
            if (recallService != null) {
                recallService.completeRecallsOf(appointment.getId());
            }
        }

        // (c2) Feed the follow-up request into the recall worklist (P3 #22).
        // Captured since MVP 6 and silently dropped until V128 — this is where
        // the desk finally sees "Dr Ouédraogo wants this patient back in two
        // weeks" without the patient having to remember it.
        java.time.LocalDate recallDue = createRecallFromCheckout(encounter, request, actorUsername);
        // QA D526: a follow-up asked for a date is also booked as a tentative
        // (PENDING) appointment, so it shows on the patient's appointment list.
        UUID followUpAppointmentId = createFollowUpAppointmentFromCheckout(encounter, request);

        // (d) Build and return AVS
        com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO avs =
            checkOutMapper.toAfterVisitSummary(encounter, request, followUpAppointmentId);
        showDischargingDepartment(encounter, avs);
        // QA D321: the AVS shows the follow-up date the recall was filed with
        // (the defaulted one too, when no date was given).
        if (recallDue != null) {
            avs.setFollowUpAppointmentDate(recallDue.toString());
        }
        // QA D426 (D322): the checkout's own AVS listed no medicines unless the
        // clinician retyped them; the summary just written carries the visit's orders.
        dischargeSummaryRepository.findByEncounter_Id(encounter.getId()).ifPresent(summary -> {
            if (isBlankText(avs.getPrescriptionSummary())) {
                avs.setPrescriptionSummary(medicationsAtDischarge(summary, Set.of(), withdrawnOrdersOf(summary)));
            }
        });
        fillSummarySections(encounter, avs, true);
        publishCheckedOut(encounter, now);
        return avs;
    }

    /** QA D990: a visit marked ARRIVED through PUT (a scheduled patient shows up) waits from now. */
    private static void stampArrivalWhenMarkedArrived(Encounter merged, EncounterStatus previousStatus) {
        if (merged.getStatus() == EncounterStatus.ARRIVED && previousStatus != EncounterStatus.ARRIVED
                && merged.getArrivalTimestamp() == null) {
            merged.setArrivalTimestamp(LocalDateTime.now(java.time.ZoneId.systemDefault()));
        }
    }

    /** QA D972: a visit completed through PUT /encounters/{id} is handed to billing like a checkout. */
    private void publishCheckedOutOnCompletion(Encounter encounter) {
        publishCheckedOut(encounter, encounter.getCheckoutTimestamp() != null
            ? encounter.getCheckoutTimestamp() : LocalDateTime.now(java.time.ZoneId.systemDefault()));
    }

    /**
     * QA D972 hand-off (prepared in round 16): the clinic tells billing that a
     * visit is complete through an event billing consumes after commit.
     * Nothing here knows about invoices or about what is billable.
     */
    private void publishCheckedOut(Encounter encounter, LocalDateTime checkedOutAt) {
        if (eventPublisher == null) {
            return;
        }
        // QA D972 (round 18): billing reads every billable item of the visit
        // itself, through its registry of billable order types; the clinic no
        // longer picks the order types (imaging was left out of its lists).
        eventPublisher.publishEvent(com.example.hms.event.EncounterCheckedOutEvent.of(encounter, checkedOutAt));
    }

    @Override
    @Transactional
    public EncounterResponseDTO closeUnseen(UUID encounterId,
                                            com.example.hms.payload.dto.clinical.CloseUnseenVisitRequestDTO request,
                                            String actorUsername,
                                            boolean isSuperAdmin,
                                            UUID callerHospitalId) {
        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);
        EncounterStatus previous = encounter.getStatus();
        if (!EncounterClosureRules.isNeverSeen(previous)) {
            throw new BusinessException("encounter.closeUnseen.wrongStatus", EncounterStatus.labelOf(previous));
        }
        // QA D1126: a paid copay is reversed in billing before the visit is closed.
        java.util.List<com.example.hms.model.BillingInvoice> copays = requireNoStandingPaidCopay(encounter.getId());
        String previousValues = serializeEncounter(encounter);
        LocalDateTime now = LocalDateTime.now();

        // Product decision (round 13): a visit the patient walked out of is its
        // own status, never the staff's "Cancelled", so the reports can count
        // it apart. Neither is a consultation. The outcome is kept in the
        // extra fields as well, as before (and as V236 reads it).
        EncounterStatus closedAs = request.getOutcome() == com.example.hms.enums.UnseenVisitOutcome.LEFT_WITHOUT_BEING_SEEN
            ? EncounterStatus.LEFT_WITHOUT_BEING_SEEN
            : EncounterStatus.CANCELLED;
        encounter.setStatus(closedAs);
        java.util.Map<String, Object> extra = encounter.getExtraFields() != null
            ? new java.util.LinkedHashMap<>(encounter.getExtraFields())
            : new java.util.LinkedHashMap<>();
        extra.put(UNSEEN_OUTCOME_FIELD, request.getOutcome().name());
        extra.put(UNSEEN_REASON_FIELD, request.getReason().trim());
        extra.put(UNSEEN_CLOSED_AT_FIELD, now.toString());
        encounter.setExtraFields(extra);
        Encounter saved = encounterRepository.save(encounter);
        voidUnpaidCopays(copays, request.getReason().trim(), now);
        if (unsignedNotes != null) {
            unsignedNotes.visitClosed(saved);
        }
        trackerEventPublisher.publishStatusTransition(saved,
            previous != null ? previous.name() : null, closedAs.name());

        // The appointment was not honoured as a consultation either. QA D788: an
        // appointment the desk had already marked COMPLETED by hand (before the
        // appointment service refused that ahead of the check-out) is cancelled
        // too: a never-seen visit cannot leave a completed consultation behind.
        Appointment appointment = saved.getAppointment();
        if (appointment != null
                && appointment.getStatus() != com.example.hms.enums.AppointmentStatus.CANCELLED) {
            appointment.setStatus(com.example.hms.enums.AppointmentStatus.CANCELLED);
            // QA D1126: the appointment keeps the reason the visit was closed with.
            appointment.setStatusReason(request.getReason().trim());
            appointmentRepository.save(appointment);
            // QA D985 (branch C1): the recall this visit answered is open again.
            if (recallService != null) {
                recallService.reopenRecallsOf(appointment.getId());
            }
        }

        recordHistory(saved, "CLOSED_UNSEEN", actorUsername, previousValues);
        log.info("Encounter {} closed without a consultation ({})", saved.getId(), request.getOutcome());
        return encounterMapper.toEncounterResponseDTO(saved);
    }

    /**
     * The checkout half of the recall feed (P3 #22). Never propagates — the
     * checkout is the clinical record, the recall is the worklist built on it
     * (the referral-appointment precedent). Reason falls back to a generic
     * label because pre-V128 clients may omit it; the due date falls back to
     * two weeks out when no preference was given or it fails to parse.
     */
    private java.time.LocalDate createRecallFromCheckout(
            Encounter encounter,
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO request,
            String actorUsername) {
        if (request == null || request.getFollowUpAppointment() == null) {
            return null;
        }
        var followUp = request.getFollowUpAppointment();
        try {
            java.time.LocalDate dueDate = checkoutFollowUpDueDate(encounter, followUp);
            String reason = checkoutFollowUpReason(followUp);
            patientRecallRepository.save(
                    com.example.hms.model.scheduling.PatientRecall.builder()
                            .patient(encounter.getPatient())
                            .hospital(encounter.getHospital())
                            .department(encounter.getDepartment())
                            // New work: only somebody still working here is preferred for the next visit.
                            .preferredProvider(com.example.hms.service.support.ActivePractitionerGuard.isActive(encounter.getStaff())
                                ? encounter.getStaff() : null)
                            .encounter(encounter)
                            .source(com.example.hms.enums.RecallSource.CHECKOUT)
                            .dueDate(dueDate)
                            // QA D1670: the request holds both to this column's 500; never cut.
                            .reason(reason)
                            .notes(followUp.getNotes())
                            .createdBy(actorUsername)
                            .build());
            return dueDate;
        } catch (RuntimeException ex) {
            log.warn("Could not create a recall for encounter {}: {}", encounter.getId(), ex.getMessage());
            return null;
        }
    }

    /** The follow-up's preferred day, or null when it is blank or not an ISO date. */
    private static java.time.LocalDate parseFollowUpDate(String preferredDate) {
        if (preferredDate == null || preferredDate.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(preferredDate.trim());
        } catch (java.time.format.DateTimeParseException ex) {
            return null;
        }
    }

    /**
     * QA D526: the tentative appointment behind a dated checkout follow-up.
     * Every precondition of {@code Appointment#validate} is checked first, so
     * the save never throws inside the checkout transaction (a repository
     * exception would mark it rollback-only); when one is missing the recall
     * alone carries the follow-up. Time is a placeholder the desk confirms.
     */
    private UUID createFollowUpAppointmentFromCheckout(
            Encounter encounter,
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO request) {
        if (request == null || request.getFollowUpAppointment() == null) {
            return null;
        }
        var followUp = request.getFollowUpAppointment();
        java.time.LocalDate date = parseFollowUpDate(followUp.getPreferredDate());
        if (date == null) {
            return null;
        }
        com.example.hms.model.Hospital hospital = encounter.getHospital();
        com.example.hms.model.Staff staff = encounter.getStaff();
        com.example.hms.model.UserRoleHospitalAssignment assignment = encounter.getAssignment();
        com.example.hms.model.Department department = encounter.getDepartment();
        if (department == null && staff != null) {
            department = staff.getDepartment();
        }
        if (encounter.getPatient() == null || hospital == null || hospital.getId() == null
                || staff == null || staff.getHospital() == null
                || !hospital.getId().equals(staff.getHospital().getId())
                // New work: nothing is booked with somebody whose record, account or role was switched off.
                || !com.example.hms.service.support.ActivePractitionerGuard.isActive(staff)
                || assignment == null || assignment.getHospital() == null
                || !hospital.getId().equals(assignment.getHospital().getId())
                || department == null) {
            log.debug("Follow-up for encounter {} kept as a recall only (incomplete booking context)",
                    encounter.getId());
            return null;
        }
        FollowUpSlot slot = freeFollowUpSlot(staff.getId(), hospital.getId(), date);
        if (slot == null) {
            return null;
        }
        java.time.LocalTime start = slot.start();
        String reason = checkoutFollowUpReason(followUp);
        String notes = followUp.getNotes();
        Appointment saved = appointmentRepository.save(Appointment.builder()
                .patient(encounter.getPatient())
                .staff(staff)
                .assignment(assignment)
                .hospital(hospital)
                .department(department)
                .appointmentDate(date)
                .startTime(start)
                .endTime(slot.end())
                .status(com.example.hms.enums.AppointmentStatus.PENDING)
                // QA D1073: the clinician who checked the patient out booked the follow-up.
                .createdBy(followUpCreator())
                .reason(reason)
                .notes(notes)
                .build());
        // QA D1139: the published slot is BOOKED by this follow-up, so the
        // patient portal and the desk no longer offer it.
        if (saved != null && slot.published() != null) {
            slotPolicy.takeSlot(slot.published(), saved);
        }
        com.example.hms.service.CommittedActivityAudit.booked(bookingAudit, saved);
        // V312: a follow-up is booked PENDING, which the ledger does not confirm
        // (nor remind); it is called anyway so a follow-up booked live one day is.
        if (notificationLedger != null) {
            notificationLedger.confirmBooking(saved);
        }
        return saved != null ? saved.getId() : null;
    }

    /** A follow-up's time, and the published slot it takes (null on an ad-hoc day). */
    private record FollowUpSlot(java.time.LocalTime start, java.time.LocalTime end,
                                com.example.hms.model.scheduling.AppointmentSlot published) {
    }

    private boolean notHeld(UUID staffId, java.time.LocalDateTime start, java.time.LocalDateTime end) {
        try {
            slotPolicy.requireNoLiveHold(staffId, start, end);
            return true;
        } catch (BusinessException held) {
            return false;
        }
    }

    private User followUpCreator() {
        UUID userId = roleValidator.getCurrentUserId();
        return userId != null ? userRepository.findById(userId).orElse(null) : null;
    }

    private static final java.time.LocalTime FOLLOW_UP_PLACEHOLDER_START = java.time.LocalTime.of(8, 0);
    private static final java.time.LocalTime FOLLOW_UP_PLACEHOLDER_LAST = java.time.LocalTime.of(17, 30);
    private static final int FOLLOW_UP_SLOT_MINUTES = 30;

    /**
     * The follow-up's time, or null when the day is full.
     *
     * <p>QA D1139 (round 20): when the clinician publishes slots that day, the
     * follow-up takes exactly one of them: the earliest offerable slot with no
     * booking on its time, on the slot grid. The half-hour placeholder grid
     * from 08:00 booked 08:30 to 08:50, off a 20-minute grid, straddling two
     * published patient slots, while the portal offered nothing before 09:00.
     * A day with published slots and none free is full (the follow-up stays a
     * recall).
     *
     * <p>A day with no published slot (an ad-hoc clinic) keeps the placeholder:
     * the first half-hour from 08:00 the clinician has nothing booked at, so it
     * never collides at flush (QA D1060: the end is the slot rules'; QA D1063:
     * a slot held for a waitlist offer is skipped).
     */
    private FollowUpSlot freeFollowUpSlot(UUID staffId, UUID hospitalId, java.time.LocalDate date) {
        // QA D937 class (branch C1): the same overlap rule as every booking
        // path. A cancelled or missed booking frees its time, and a held one
        // blocks any half-hour it overlaps, not only one starting at its minute.
        java.util.List<Appointment> sameDay = staffId == null ? java.util.List.of()
            : com.example.hms.service.support.ClinicianBookings.toBook(staffRepository, appointmentRepository, staffId, date, null);
        com.example.hms.service.scheduling.AppointmentSlotPolicy.PublishedPick pick = slotPolicy.firstFreePublished(
            staffId, hospitalId, date,
            s -> !AppointmentSlotRules.overlapsHeldSlot(sameDay, null, s.getStartAt(), s.getEndAt()));
        if (pick != null && pick.published()) {
            return pick.slot() == null ? null : new FollowUpSlot(pick.slot().getStartAt().toLocalTime(),
                pick.slot().getEndAt().toLocalTime(), pick.slot());
        }
        for (java.time.LocalTime t = FOLLOW_UP_PLACEHOLDER_START; !t.isAfter(FOLLOW_UP_PLACEHOLDER_LAST);
                t = t.plusMinutes(FOLLOW_UP_SLOT_MINUTES)) {
            java.time.LocalDateTime start = java.time.LocalDateTime.of(date, t);
            java.time.LocalTime endTime = slotPolicy.endFor(staffId, date, t);
            java.time.LocalDateTime end = java.time.LocalDateTime.of(date, endTime);
            // Review of #1864: never a time inside the clinician's approved leave; a day wholly inside it is
            // full, and the follow-up stays a recall.
            if (!AppointmentSlotRules.overlapsHeldSlot(sameDay, null, start, end) && notHeld(staffId, start, end)
                    && !slotPolicy.onApprovedLeave(staffId, hospitalId, start, end)) {
                return new FollowUpSlot(t, endTime, null);
            }
        }
        return null;
    }

    /** The follow-up date asked at checkout, or two weeks out when absent or unparseable. */
    private static java.time.LocalDate checkoutFollowUpDueDate(
            Encounter encounter,
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO.FollowUpAppointmentRequest followUp) {
        java.time.LocalDate dueDate = java.time.LocalDate.now().plusWeeks(2);
        if (followUp.getPreferredDate() != null && !followUp.getPreferredDate().isBlank()) {
            try {
                dueDate = java.time.LocalDate.parse(followUp.getPreferredDate().trim());
            } catch (java.time.format.DateTimeParseException ex) {
                log.warn("Unparseable follow-up date on encounter {} — defaulting to two weeks", encounter.getId());
            }
        }
        return dueDate;
    }

    private String checkoutFollowUpReason(
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO.FollowUpAppointmentRequest followUp) {
        return followUp.getReason() != null && !followUp.getReason().isBlank()
                ? followUp.getReason().trim() : storedText("encounter.checkout.followUp.defaultReason");
    }

    /**
     * Text the server writes into a stored clinical record (encounter notes,
     * vitals notes, recall reasons). It is read by the hospital's clinicians,
     * so it is rendered in the writing clinician's language from the bundle,
     * never from an English literal (QA D952/D989 class).
     * {@code StoredClinicalTextLiteralGuardTest} keeps literals out.
     *
     * <p>Here: the pain score and the fundal height of a triage, in the
     * clinician's language (QA D989, D1031).
     */
    private String storedText(String key, Object... args) {
        return messageSource.getMessage(key, args, org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /**
     * QA D526 (D321/D426): the follow-up asked at checkout reached only the
     * recall worklist; the visit's discharge summary — what the chart's
     * discharge view and the patient portal read — carried no follow-up, so
     * the request looked dropped. It is now written there too, once.
     */
    private void addCheckoutFollowUp(
            DischargeSummary summary,
            Encounter encounter,
            com.example.hms.payload.dto.clinical.CheckOutRequestDTO request) {
        if (request == null || request.getFollowUpAppointment() == null) {
            return;
        }
        var followUp = request.getFollowUpAppointment();
        java.time.LocalDate due = checkoutFollowUpDueDate(encounter, followUp);
        String reason = checkoutFollowUpReason(followUp);
        boolean already = summary.getFollowUpAppointments() != null && summary.getFollowUpAppointments().stream()
            .anyMatch(f -> CHECKOUT_FOLLOW_UP_TYPE.equals(f.getAppointmentType()) && due.equals(f.getAppointmentDate()));
        if (already) {
            return;
        }
        String notes = followUp.getNotes();
        summary.addFollowUpAppointment(com.example.hms.model.discharge.FollowUpAppointmentEntry.builder()
            .appointmentType(CHECKOUT_FOLLOW_UP_TYPE)
            .appointmentDate(due)
            .providerName(encounter.getStaff() != null ? encounter.getStaff().getName() : null)
            // QA D1670: the purpose was cut to 1000 without a word; the request is held to 500.
            .purpose(reason)
            .specialInstructions(notes)
            .isConfirmed(false)
            .build());
    }

    /** Whether a staff record belongs to a physician at the visit's hospital (a covering doctor never takes another doctor's summary). */
    private boolean isPhysicianAt(Staff staff, Encounter encounter) {
        if (staff == null || staff.getUser() == null || encounter.getHospital() == null) {
            return false;
        }
        UUID userId = staff.getUser().getId();
        UUID hospitalId = encounter.getHospital().getId();
        return roleValidator.isDoctor(userId, hospitalId) || roleValidator.isPhysician(userId, hospitalId)
            || roleValidator.isSurgeon(userId, hospitalId);
    }

    /** The signed-in doctor's staff record at the visit's hospital, when the caller is a doctor who is not the clinician of record. */
    private Staff closingDoctorAt(Encounter encounter) {
        if (encounter.getHospital() == null || !callerIsDoctor()
                || com.example.hms.security.CallerIdentity.isCaller(encounter.getStaff())) {
            return null;
        }
        UUID caller = com.example.hms.security.CallerIdentity.currentUserId();
        if (caller == null) {
            return null;
        }
        // Review of #971: a physician AT this hospital; a doctor elsewhere who
        // is a nurse here does not take the summary with her nurse record.
        return staffRepository.findByUserIdAndHospitalId(caller, encounter.getHospital().getId())
            .filter(s -> isPhysicianAt(s, encounter))
            .orElse(null);
    }

    /**
     * Review of #971 (D930): the summary belongs to the doctor who closes the visit when that is
     * not its clinician of record (a nurse may have opened it); otherwise to the clinician of
     * record, as before.
     */
    private void applyDischargingProvider(DischargeSummary summary, Encounter encounter) {
        Staff closingDoctor = closingDoctorAt(encounter);
        Staff current = summary.getDischargingProvider() != null ? summary.getDischargingProvider() : encounter.getStaff();
        if (closingDoctor != null && !isPhysicianAt(current, encounter)) {
            summary.setDischargingProvider(closingDoctor);
            // Review of #971: the doctor's own assignment (her staff record's), never a nurse one she also holds.
            // With none on her staff record, the visit's own (any active one she holds could be a nurse one).
            summary.setAssignment(closingDoctor.getAssignment() != null ? closingDoctor.getAssignment()
                : encounter.getAssignment());
        } else if (summary.getDischargingProvider() == null) {
            summary.setDischargingProvider(encounter.getStaff());
            summary.setAssignment(encounter.getAssignment());
        }
    }

    private void upsertDischargeSummaryForCheckout(
        Encounter encounter,
        com.example.hms.payload.dto.clinical.CheckOutRequestDTO request,
        LocalDateTime checkoutTime
    ) {
        DischargeSummary summary = dischargeSummaryRepository.findByEncounter_Id(encounter.getId())
            .orElseGet(DischargeSummary::new);
        // QA D1428 class: a finalized summary is signed; the checkout that comes
        // after it (it may be finalized on an open visit) does not rewrite it.
        if (Boolean.TRUE.equals(summary.getIsFinalized())) {
            return;
        }

        summary.setEncounter(encounter);
        summary.setPatient(encounter.getPatient());
        summary.setHospital(encounter.getHospital());
        applyDischargingProvider(summary, encounter);
        summary.setDischargeDate(checkoutTime.toLocalDate());
        summary.setDischargeTime(checkoutTime);
        summary.setDisposition(DischargeDisposition.HOME);
        summary.setDischargeDiagnosis(buildDischargeDiagnosisText(encounter, request));
        // QA D744: the patient reads this row, so it carries the signed note's
        // instructions and plan exactly as the staff AVS does.
        summary.setFollowUpInstructions(com.example.hms.mapper.CheckOutMapper.followUpWithSignedNote(
            encounter.getFollowUpInstructions(), encounter.getLatestSignedEncounterNote()));
        // QA D224: the AVS texts the clinician wrote at checkout outlive the request.
        // A synthetic checkout (PUT to COMPLETED) carries none and keeps what is there.
        if (request != null) {
            keepIfGiven(request.getPrescriptionSummary(), summary::setPrescriptionSummary);
            keepIfGiven(request.getReferralSummary(), summary::setReferralSummary);
            keepIfGiven(request.getPatientEducationMaterials(), summary::setPatientEducationProvided);
            addCheckoutFollowUp(summary, encounter, request);
        }

        // Encounter notes → hospitalCourse (visit summary)
        if (encounter.getNotes() != null && !encounter.getNotes().isBlank()) {
            summary.setHospitalCourse(encounter.getNotes());
        }

        // Pull prescriptions for this encounter → medication reconciliation
        try {
            var prescriptions = prescriptionRepository
                    .findByEncounter_Id(encounter.getId(), com.example.hms.repository.PrescriptionRepository.EVERY_ORDER_OF_THE_VISIT)
                    .getContent();
            for (Prescription rx : prescriptions) {
                // QA D152: a DRAFT or unsigned order was never given to the
                // patient, and a withdrawn one is not continued at discharge.
                if (rx.getStatus() == com.example.hms.enums.PrescriptionStatus.DRAFT
                        || rx.getStatus() == com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE
                        || (rx.getStatus() != null && rx.getStatus().isWithdrawn())) {
                    continue;
                }
                MedicationReconciliationEntry entry = MedicationReconciliationEntry.builder()
                        .medicationName(rx.getMedicationName())
                        .dosage(rx.getDosage())
                        .route(rx.getRoute())
                        .frequency(rx.getFrequency())
                        .reconciliationAction(MedicationReconciliationAction.CONTINUED)
                        .continueAtDischarge(true)
                        .build();
                summary.addMedicationReconciliation(entry);
            }
        } catch (Exception ex) {
            // silently skip – medications are non-critical for checkout discharge summary
        }

        dischargeSummaryRepository.save(summary);
    }

    private String buildDischargeDiagnosisText(Encounter encounter,
                                               com.example.hms.payload.dto.clinical.CheckOutRequestDTO request) {
        String joined = request == null || request.getDischargeDiagnoses() == null ? ""
            : request.getDischargeDiagnoses().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .collect(Collectors.joining("; "));
        if (!joined.isBlank()) {
            return joined;
        }
        // QA D151: read by the patient, so in the patient's language rather
        // than a hard-coded English sentence (a list of blanks is no diagnosis).
        Locale locale = patientLocaleResolver.resolve(encounter.getPatient(), NotificationLocales.PATIENT_FALLBACK);
        return messageSource.getMessage("dischargeSummary.diagnosis.notSpecified", null,
            "Discharge diagnosis not specified at checkout.", locale);
    }

    private void notifyPatientAfterVisitSummary(Encounter encounter) {
        Patient patient = encounter.getPatient();
        if (patient == null || patient.getUser() == null || patient.getUser().getUsername() == null) {
            return;
        }

        String recipientUsername = patient.getUser().getUsername();
        // Read by the patient, so rendered in the language they read it in —
        // never in the discharging clinician's request locale (QA D665).
        Object hospitalName = encounter.getHospital() != null && encounter.getHospital().getName() != null
            ? encounter.getHospital().getName()
            : NotificationLocalizer.key("encounter.visitSummary.hospitalFallback");
        try {
            // QA D2201: the bell too follows the patient's in-app choice for visit summaries.
            if (patientMessageGate.allowsInApp(patient, com.example.hms.enums.NotificationType.DISCHARGE_SUMMARY)) {
                notificationService.createNotification("encounter.visitSummary.notification",
                    new Object[]{hospitalName}, recipientUsername, DISCHARGE_NOTIFICATION_TYPE);
            }
        } catch (Exception ignored) {
            // Do not fail checkout if in-app notification delivery is unavailable.
        }

        String patientEmail = patient.getEmail();
        if ((patientEmail == null || patientEmail.isBlank()) && patient.getUser() != null) {
            patientEmail = patient.getUser().getEmail();
        }
        if (patientEmail == null || patientEmail.isBlank()) {
            return;
        }

        // Read by the patient: their language, never English literals.
        Locale patientLocale = patientLocaleResolver.resolve(patient, NotificationLocales.PATIENT_FALLBACK);
        String subject = messageSource.getMessage("encounter.visitSummary.email.subject", null, patientLocale);
        String body = visitSummaryEmailBody(encounter, patient, patientLocale);

        try {
            // QA D2201: not sent, and traced for staff, when the patient turned these e-mails off.
            patientMessageGate.htmlEmail(patient,
                new com.example.hms.service.notification.PatientMessageGate.Notice(
                    com.example.hms.enums.PatientNotificationEvent.VISIT_SUMMARY,
                    encounter.getHospital() != null ? encounter.getHospital().getId() : null, encounter.getId()),
                patientEmail, subject, body);
        } catch (Exception ignored) {
            // AVS persistence must not be rolled back due to email transport failures.
        }
    }

    /** The after-visit summary e-mail body, in the patient's language, every interpolated name escaped. */
    private String visitSummaryEmailBody(Encounter encounter, Patient patient, Locale patientLocale) {
        String patientName = java.util.Objects.toString(patient.getFullName(), "");
        String providerName = encounter.getStaff() != null && encounter.getStaff().getName() != null
            ? encounter.getStaff().getName()
            : messageSource.getMessage("encounter.visitSummary.email.careTeamFallback", null, patientLocale);
        String hospitalLabel = encounter.getHospital() != null && encounter.getHospital().getName() != null
            ? encounter.getHospital().getName()
            : messageSource.getMessage("encounter.visitSummary.hospitalFallback", null, patientLocale);
        String greetingName = patientName.isBlank()
            ? messageSource.getMessage("encounter.visitSummary.email.patientFallback", null, patientLocale)
            : patientName;
        return "<h2>" + messageSource.getMessage("encounter.visitSummary.email.title", null, patientLocale)
            + "</h2><p>" + org.springframework.web.util.HtmlUtils.htmlEscape(messageSource.getMessage("encounter.visitSummary.email.greeting",
                new Object[]{greetingName}, patientLocale))
            + "</p><p>" + messageSource.getMessage("encounter.visitSummary.email.body",
                new Object[]{org.springframework.web.util.HtmlUtils.htmlEscape(hospitalLabel)}, patientLocale)
            + "</p><p><strong>" + messageSource.getMessage("encounter.visitSummary.email.provider", null, patientLocale)
            + "</strong> " + org.springframework.web.util.HtmlUtils.htmlEscape(providerName) + "</p><p>"
            + messageSource.getMessage("encounter.visitSummary.email.closing", null, patientLocale) + "</p>";
    }

    private static boolean isBlankText(String value) {
        return value == null || value.isBlank();
    }

    /**
     * Review of #1276 (QA D2553): the orders named on the summary's lines that were withdrawn since
     * (stopped, cancelled). A finalized summary keeps its text, but the after-visit summary never tells
     * the patient to take a medicine the prescriber stopped. Read by the ids the summary itself holds.
     */
    private Set<UUID> withdrawnOrdersOf(DischargeSummary summary) {
        Set<UUID> named = summary.getMedicationReconciliation() == null ? Set.of()
            : summary.getMedicationReconciliation().stream()
                .map(MedicationReconciliationEntry::getPrescriptionId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        if (named.isEmpty()) {
            return Set.of();
        }
        return prescriptionRepository.findAllById(named).stream()
            .filter(rx -> rx.getStatus() != null && rx.getStatus().isWithdrawn())
            .map(com.example.hms.model.Prescription::getId)
            .collect(Collectors.toSet());
    }

    /**
     * QA D757: the names of a stay's ward orders, which end with the stay. A
     * summary written before that rule listed every order of the stay as
     * CONTINUED with no prescription id; such a line naming a ward order is
     * not a medicine to take home. A name that is also on a take-home order
     * of the stay is kept. Empty for a visit that is not a stay.
     */
    private Set<String> wardOrderNames(Encounter encounter) {
        if (encounter.getAdmissionId() == null || encounter.getId() == null) {
            return Set.of();
        }
        List<com.example.hms.model.Prescription> orders = prescriptionRepository
            .findByEncounter_Id(encounter.getId(), com.example.hms.repository.PrescriptionRepository.EVERY_ORDER_OF_THE_VISIT)
            .getContent();
        Set<String> takeHome = orders.stream().filter(com.example.hms.model.Prescription::isTakeHome)
            .map(rx -> normalizedName(rx.getMedicationName())).collect(Collectors.toSet());
        return orders.stream().filter(rx -> !rx.isTakeHome())
            .map(rx -> normalizedName(rx.getMedicationName()))
            .filter(name -> !name.isEmpty() && !takeHome.contains(name))
            .collect(Collectors.toSet());
    }

    /**
     * A line the D426 discharge wrote for a ward order: no prescription id,
     * CONTINUED with nothing else said, and naming a ward order of the stay.
     * A line a physician entered on the discharge screen says more (or names
     * its prescription) and is kept.
     */
    private static boolean isLegacyWardOrderLine(MedicationReconciliationEntry m, Set<String> wardOrders) {
        return !wardOrders.isEmpty() && m.getPrescriptionId() == null
            && m.getReconciliationAction() == MedicationReconciliationAction.CONTINUED
            && m.getWasOnAdmission() == null && m.getGivenDuringHospitalization() == null
            && isBlankText(m.getPrescriberNotes()) && isBlankText(m.getReasonForChange())
            && wardOrders.contains(normalizedName(m.getMedicationName()));
    }

    private static String normalizedName(String name) {
        return name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * QA D322: the medicines the patient goes home with, one line each, from
     * the discharge summary's reconciliation (stopped ones left out, and a line
     * whose order was withdrawn since).
     */
    private static String medicationsAtDischarge(DischargeSummary summary, Set<String> wardOrders,
                                                 Set<UUID> withdrawnOrders) {
        String text = summary.getMedicationReconciliation().stream()
            .filter(m -> !isLegacyWardOrderLine(m, wardOrders))
            .filter(m -> m.getPrescriptionId() == null || !withdrawnOrders.contains(m.getPrescriptionId()))
            .filter(m -> !Boolean.FALSE.equals(m.getContinueAtDischarge()))
            .filter(m -> m.getReconciliationAction() != MedicationReconciliationAction.DISCONTINUED)
            .filter(m -> !isBlankText(m.getMedicationName()))
            // QA D1025 class: the route in the reader's language.
            .map(m -> java.util.stream.Stream.of(m.getMedicationName(), m.getDosage(),
                    com.example.hms.service.emar.MedicationRoutes.label(m.getRoute()),
                    m.getFrequency(), m.getPatientInstructions())
                .filter(part -> !isBlankText(part))
                .map(String::trim)
                .collect(Collectors.joining(" ")))
            .collect(Collectors.joining("\n"));
        return text.isBlank() ? null : text;
    }

    /** QA D322: the earliest dated follow-up on the discharge summary, or null. */
    private static String firstFollowUpDate(DischargeSummary summary) {
        java.time.LocalDate first = null;
        for (com.example.hms.model.discharge.FollowUpAppointmentEntry f : summary.getFollowUpAppointments()) {
            java.time.LocalDate d = f.getAppointmentDate();
            if (d == null && f.getAppointmentTime() != null) {
                d = f.getAppointmentTime().toLocalDate();
            }
            if (d != null && (first == null || d.isBefore(first))) {
                first = d;
            }
        }
        return first != null ? first.toString() : null;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO getAfterVisitSummary(UUID encounterId) {
        EncounterReadScope scope = resolveEncounterReadScope(EncounterReaderRoles.AVS);
        Encounter encounter = encounterRepository.findById(encounterId)
            .orElseThrow(() -> encounterNotFound(encounterId));

        // The guard runs BEFORE the checked-out test on purpose: "Encounter
        // has not been checked out yet" is itself a statement that the id is
        // real, and the caller it would be told to had no right to the row.
        requireEncounterReadable(encounter, scope);

        if (encounter.getCheckoutTimestamp() == null) {
            throw new BusinessException("encounter.checkout.notYet");
        }

        com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO avs =
            checkOutMapper.toAfterVisitSummary(encounter, null, null);
        showDischargingDepartment(encounter, avs);
        // QA D224: a later read used to lose the prescription summary and the
        // education text, which lived only on the checkout request.
        dischargeSummaryRepository.findByEncounter_Id(encounter.getId()).ifPresent(summary -> {
            avs.setPrescriptionSummary(summary.getPrescriptionSummary());
            avs.setReferralSummary(summary.getReferralSummary());
            avs.setPatientEducationMaterials(summary.getPatientEducationProvided());
            // QA D322: an inpatient discharge summary carries its medicines and
            // follow-ups as lists, not as the checkout's free text, so the
            // stay's AVS showed neither.
            if (isBlankText(avs.getPrescriptionSummary())) {
                avs.setPrescriptionSummary(medicationsAtDischarge(summary, wardOrderNames(encounter),
                    withdrawnOrdersOf(summary)));
            }
            if (isBlankText(avs.getFollowUpInstructions())) {
                avs.setFollowUpInstructions(summary.getFollowUpInstructions());
            }
            if (isBlankText(avs.getFollowUpAppointmentDate())) {
                avs.setFollowUpAppointmentDate(firstFollowUpDate(summary));
            }
        });
        // QA D321: a follow-up requested at checkout is filed as a recall.
        if (isBlankText(avs.getFollowUpAppointmentDate())) {
            patientRecallRepository.findFirstByEncounter_IdAndSourceOrderByDueDateAsc(
                    encounter.getId(), com.example.hms.enums.RecallSource.CHECKOUT)
                .filter(r -> r.getDueDate() != null)
                .ifPresent(r -> avs.setFollowUpAppointmentDate(r.getDueDate().toString()));
        }
        fillSummarySections(encounter, avs);
        // QA D5020 (class of D4152): an administrator's copy names the tests ordered, not their values. Review of
        // #1481 (F5): the encounter's own patient keeps them, whatever other role their account holds; but not in a
        // support session, where "own" resolves to the patient a super-admin is acting as.
        if (ClinicalActor.isAdministrativeLabReader()
                && (ImpersonationContextHolder.isImpersonating()
                    || !subjectReadGuard.callerOwns(encounter.getPatient()))) {
            LabValueRedaction.afterVisitSummary(avs);
        }
        return avs;
    }

    /**
     * QA D795: a stay's encounter keeps the department it was opened in, while
     * a transfer moves the admission to the new ward's department (QA D237).
     * The after-visit summary of a stay names the department that discharged
     * the patient, so it reads the admission's current department. A visit
     * that is not a stay, an admission with no department, or a stay that
     * never moved keeps the encounter's own department. The admission id is
     * the encounter's own, read after the encounter's scope check.
     */
    private void showDischargingDepartment(Encounter encounter,
                                           com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO avs) {
        if (encounter.getAdmissionId() == null || admissionRepository == null) {
            return;
        }
        admissionRepository.findById(encounter.getAdmissionId())
            .filter(stay -> sameHospital(stay, encounter))
            .map(com.example.hms.model.Admission::getDepartment)
            .map(com.example.hms.model.Department::getName)
            .filter(name -> !name.isBlank())
            .ifPresent(avs::setDepartmentName);
    }

    /** The stay is the encounter's hospital's; never another tenant's department. */
    private static boolean sameHospital(com.example.hms.model.Admission stay, Encounter encounter) {
        return stay.getHospital() != null && encounter.getHospital() != null
            && java.util.Objects.equals(stay.getHospital().getId(), encounter.getHospital().getId());
    }

    /** QA D1670 class: the request DTO holds each text to its column, so nothing is cut here. */
    private static void keepIfGiven(String value, java.util.function.Consumer<String> setter) {
        if (value != null && !value.isBlank()) {
            setter.accept(value.trim());
        }
    }

    /**
     * Resolve Staff entity from a username and hospital context.
     */
    private Staff resolveStaffFromUsername(String username, Hospital hospital) {
        if (username == null || hospital == null) {
            return null;
        }
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            return null;
        }
        return staffRepository.findByUserIdAndHospitalId(user.getId(), hospital.getId())
                .orElse(null);
    }

    /**
     * Resolves an encounter for a WRITE, refusing one that belongs to another
     * hospital.
     *
     * <p>Every mutating path that resolves an encounter by id goes through
     * here — with two exceptions still outstanding, {@code updateEncounter} and
     * {@code deleteEncounter}, which are unscoped and tracked in tasklist.md.
     * Six paths
     * used a bare {@code findById} with only a status check, so a clinician
     * holding an encounter id from another hospital could advance the
     * encounter, or write vitals, a note, an addendum, a nursing intake or a
     * checkout onto that patient's chart — a cross-tenant write needing no
     * read access at all.
     *
     * <p>A NULL hospital on the encounter is refused, not waved through. The
     * three paths that already guarded wrote the test as
     * {@code encounterHospitalId != null && !equals(caller)}, which passes an
     * unattributed encounter to any caller; an encounter we cannot place is
     * exactly the one not to write to.
     *
     * <p>Refusal is {@code ResourceNotFoundException}, matching the guards
     * that existed: a caller outside the hospital learns nothing about whether
     * the id is real.
     */
    private Encounter requireEncounterInScope(UUID encounterId, boolean isSuperAdmin, UUID callerHospitalId) {
        Encounter encounter = encounterRepository.findById(encounterId)
                .orElseThrow(() -> encounterNotFound(encounterId));
        if (isSuperAdmin) {
            return encounter;
        }
        UUID encounterHospitalId = encounter.getHospital() != null
                ? encounter.getHospital().getId() : null;
        if (!isAtCallerHospital(encounterHospitalId, callerHospitalId)) {
            throw encounterNotFound(encounterId);
        }
        return encounter;
    }

    /** The single not-found used by every scoped lookup, so the message never drifts. */
    private ResourceNotFoundException encounterNotFound(UUID encounterId) {
        // KEY + args, never resolved prose: the constructor calls
        // MessageUtil.resolve on its first argument, so handing it an
        // already-translated sentence produces "[Missing translation] …" in the
        // response body. The bundle string carries {0}, hence the id.
        return new ResourceNotFoundException(MSG_ENCOUNTER_NOT_FOUND, encounterId);
    }

    @Override
    @Transactional
    public EncounterResponseDTO startEncounter(UUID encounterId, String actorUsername,
                                                boolean isSuperAdmin, UUID callerHospitalId,
                                                boolean mustBeAssignedClinician) {
        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(encounter.getPatient());
        if (!isSuperAdmin) {

            // Verify the caller is the assigned staff
            User user = userRepository.findByUsername(actorUsername).orElse(null);
            Staff encounterStaff = encounter.getStaff();
            if (user != null && encounterStaff != null
                    && encounterStaff.getUser() != null
                    && !encounterStaff.getUser().getId().equals(user.getId())) {
                throw new BusinessException("encounter.start.notAssignedClinician");
            }
            // QA D1015: a midwife-led visit (antenatal care booked with the
            // midwife) is started by that midwife; an unassigned visit stays
            // with the physicians.
            if (mustBeAssignedClinician && (user == null || encounterStaff == null
                    || encounterStaff.getUser() == null)) {
                throw new BusinessException("encounter.start.notAssignedClinician");
            }
        }

        EncounterStatus current = encounter.getStatus();
        // Idempotent: if already IN_PROGRESS, return as-is instead of failing
        if (current == EncounterStatus.IN_PROGRESS) {
            return encounterMapper.toEncounterResponseDTO(encounter);
        }
        // QA r118 (M-4), provisional: a patient who is here and not yet seen (arrived, in triage, or
        // triaged and waiting) can be taken by the clinician who may start the visit. A walk-in nobody
        // had triaged could be examined, given a signed note and a prescription, yet never started,
        // so never ended and never billed. Starting without a triage records none: the triage time
        // stays empty, and the tracker event says which status the visit was started from.
        if (current == null || !current.isWaitingForCare()) {
            throw new BusinessException("encounter.start.wrongStatus", EncounterStatus.labelOf(current));
        }

        encounter.setStatus(EncounterStatus.IN_PROGRESS);
        Encounter saved = encounterRepository.save(encounter);
        trackerEventPublisher.publishStatusTransition(saved, current.name(),
                EncounterStatus.IN_PROGRESS.name());

        return encounterMapper.toEncounterResponseDTO(saved);
    }

    // ------------------------------------------------------------------
    // Complete-triage shortcut: TRIAGE → WAITING_FOR_PHYSICIAN
    // ------------------------------------------------------------------

    @Override
    @Transactional
    public EncounterResponseDTO completeTriage(UUID encounterId, boolean isSuperAdmin, UUID callerHospitalId) {
        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(encounter.getPatient());
        EncounterStatus current = encounter.getStatus();
        if (current != EncounterStatus.TRIAGE && current != EncounterStatus.ARRIVED) {
            throw new BusinessException("encounter.triage.completeWrongStatus", EncounterStatus.labelOf(current));
        }

        requireTriageRecorded(encounter);

        encounter.setTriageTimestamp(LocalDateTime.now());
        encounter.setStatus(EncounterStatus.WAITING_FOR_PHYSICIAN);
        Encounter saved = encounterRepository.save(encounter);
        com.example.hms.config.PlanModuleInterceptor.noteTriage(saved);

        trackerEventPublisher.publishStatusTransition(saved, current.name(),
                EncounterStatus.WAITING_FOR_PHYSICIAN.name());
        return encounterMapper.toEncounterResponseDTO(saved);
    }

    /**
     * QA D155: "Terminer le triage" moved a patient to the physician queue in
     * one click with no vital signs and no ESI. Triage is done when it has
     * been recorded: an ESI on the encounter and a set of vitals taken at this
     * hospital since the patient arrived. The atomic triage submission
     * records both; this shortcut only closes a triage already recorded.
     */
    private void requireTriageRecorded(Encounter encounter) {
        LocalDateTime since = encounter.getArrivalTimestamp() != null
            ? encounter.getArrivalTimestamp() : encounter.getEncounterDate();
        boolean vitalsTaken = encounter.getPatient() != null && encounter.getHospital() != null
            // QA D1188 (round 22): an observation set, not a weight or a pain score alone.
            && patientVitalSignRepository
                .findLatestObservationSet(encounter.getPatient().getId(), encounter.getHospital().getId())
                .map(v -> since == null || (v.getRecordedAt() != null && !v.getRecordedAt().isBefore(since)))
                .orElse(false);
        if (encounter.getEsiScore() == null || !vitalsTaken) {
            throw new BusinessException("encounter.triage.incomplete");
        }
    }

    // ------------------------------------------------------------------
    // Complete-examination: IN_PROGRESS → AWAITING_RESULTS / READY_FOR_DISCHARGE
    // ------------------------------------------------------------------

    /** Terminal statuses for lab orders — orders in these states are considered done. */
    private static final java.util.Set<com.example.hms.enums.LabOrderStatus> LAB_TERMINAL =
            java.util.EnumSet.of(
                    com.example.hms.enums.LabOrderStatus.COMPLETED,
                    com.example.hms.enums.LabOrderStatus.VERIFIED,
                    com.example.hms.enums.LabOrderStatus.CANCELLED,
                    // QA D820: a voided order holds nothing open.
                    com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);

    /** Terminal statuses for procedure orders. */
    private static final java.util.Set<com.example.hms.enums.ProcedureOrderStatus> PROC_TERMINAL =
            java.util.EnumSet.of(
                    com.example.hms.enums.ProcedureOrderStatus.COMPLETED,
                    com.example.hms.enums.ProcedureOrderStatus.CANCELLED);

    @Override
    @Transactional
    public EncounterResponseDTO completeExamination(UUID encounterId,
                                                     boolean isSuperAdmin, UUID callerHospitalId) {
        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        EncounterStatus current = encounter.getStatus();
        // Idempotent: already past examination
        if (current == EncounterStatus.AWAITING_RESULTS || current == EncounterStatus.READY_FOR_DISCHARGE) {
            return encounterMapper.toEncounterResponseDTO(encounter);
        }
        if (current != EncounterStatus.IN_PROGRESS) {
            throw new BusinessException("encounter.exam.wrongStatus", EncounterStatus.labelOf(current));
        }
        // QA D1099 (round 19): the examining clinician ends the examination,
        // the mirror of who starts it (D1085); a midwife ended a doctor's.
        EncounterClosureRules.requireExaminingClinician(encounter);

        boolean hasPendingOrders = hasPendingOrdersForEncounter(encounterId);
        EncounterStatus next = hasPendingOrders
                ? EncounterStatus.AWAITING_RESULTS
                : EncounterStatus.READY_FOR_DISCHARGE;

        encounter.setStatus(next);
        Encounter saved = encounterRepository.save(encounter);
        trackerEventPublisher.publishStatusTransition(saved, current.name(), next.name());
        return encounterMapper.toEncounterResponseDTO(saved);
    }

    // ------------------------------------------------------------------
    // Ready-for-discharge: AWAITING_RESULTS (or, for the clinician, IN_PROGRESS) → READY_FOR_DISCHARGE
    // ------------------------------------------------------------------

    @Override
    @Transactional
    public EncounterResponseDTO markReadyForDischarge(UUID encounterId,
                                                       boolean isSuperAdmin, UUID callerHospitalId) {
        Encounter encounter = requireEncounterInScope(encounterId, isSuperAdmin, callerHospitalId);

        EncounterStatus current = encounter.getStatus();
        // Idempotent
        if (current == EncounterStatus.READY_FOR_DISCHARGE) {
            return encounterMapper.toEncounterResponseDTO(encounter);
        }
        if (current != EncounterStatus.AWAITING_RESULTS && current != EncounterStatus.IN_PROGRESS) {
            throw new BusinessException("encounter.readyForDischarge.wrongStatus", EncounterStatus.labelOf(current));
        }
        // QA D788: from IN_PROGRESS this step ends the consultation, so it is the
        // clinician's own (as the check-out of a visit IN_PROGRESS is). The desk
        // reached READY_FOR_DISCHARGE here and then checked the visit out with an
        // AVS, skipping the examination. The desk keeps AWAITING_RESULTS.
        if (current == EncounterStatus.IN_PROGRESS && !EncounterClosureRules.callerIsClinician()) {
            throw new BusinessException("encounter.readyForDischarge.examinationNotCompleted", EncounterStatus.labelOf(current));
        }
        // QA D1099: and from IN_PROGRESS it is the examining clinician's own step.
        if (current == EncounterStatus.IN_PROGRESS) {
            EncounterClosureRules.requireExaminingClinician(encounter);
        }

        encounter.setStatus(EncounterStatus.READY_FOR_DISCHARGE);
        Encounter saved = encounterRepository.save(encounter);
        trackerEventPublisher.publishStatusTransition(saved, current.name(),
                EncounterStatus.READY_FOR_DISCHARGE.name());
        return encounterMapper.toEncounterResponseDTO(saved);
    }

    /** Returns true if the encounter has any non-terminal lab or procedure orders. */
    private boolean hasPendingOrdersForEncounter(UUID encounterId) {
        boolean pendingLabs = labOrderRepository.existsByEncounter_IdAndStatusNotIn(
                encounterId, LAB_TERMINAL);
        if (pendingLabs) return true;
        return procedureOrderRepository.existsByEncounter_IdAndStatusNotIn(
                encounterId, PROC_TERMINAL);
    }

}
