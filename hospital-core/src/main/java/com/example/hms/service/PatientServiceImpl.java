package com.example.hms.service;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.service.recordaccess.NeverSentRule;
import com.example.hms.service.support.PrescriptionIssuance;
import com.example.hms.service.recordaccess.CrossHospitalRows;
import com.example.hms.service.recordaccess.WithheldRows;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.enums.AllergySeverity;
import com.example.hms.enums.AllergyVerificationStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.ProblemChangeType;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.exception.ConflictException;
import org.springframework.dao.DataIntegrityViolationException;
import com.example.hms.mapper.AdvanceDirectiveMapper;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.mapper.NursingNoteMapper;
import com.example.hms.mapper.PatientAllergyMapper;
import com.example.hms.mapper.PatientMapper;
import com.example.hms.mapper.PatientProblemMapper;
import com.example.hms.mapper.PatientSurgicalHistoryMapper;
import com.example.hms.mapper.PrescriptionMapper;
import com.example.hms.mapper.UltrasoundMapper;
import com.example.hms.model.AdvanceDirective;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientProblemHistory;
import com.example.hms.model.PatientSurgicalHistory;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.UltrasoundOrder;
import com.example.hms.model.UltrasoundReport;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.NursingNote;
import com.example.hms.payload.dto.AdvanceDirectiveResponseDTO;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.DoctorPatientRecordDTO;
import com.example.hms.payload.dto.DoctorPatientRecordRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.PatientAllergyRequestDTO;
import com.example.hms.payload.dto.PatientDiagnosisRequestDTO;
import com.example.hms.payload.dto.PatientDiagnosisUpdateRequestDTO;
import com.example.hms.payload.dto.PatientInsuranceRequestDTO;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.ChartRestrictionRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.PatientSearchCriteria;
import com.example.hms.payload.dto.PatientTimelineAccessRequestDTO;
import com.example.hms.payload.dto.PatientTimelineEntryDTO;
import com.example.hms.payload.dto.PatientTimelineResponseDTO;
import com.example.hms.payload.dto.PatientAllergyResponseDTO;
import com.example.hms.payload.dto.PatientProblemResponseDTO;
import com.example.hms.payload.dto.PatientSurgicalHistoryResponseDTO;
import com.example.hms.payload.dto.RegistrationMatchDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.nurse.NursingNoteResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundOrderResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundReportResponseDTO;
import com.example.hms.repository.AdvanceDirectiveRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.service.lab.ClinicalLabResultView;
import com.example.hms.repository.NursingNoteRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.service.allergy.LegacyAllergyTextImporter;
import com.example.hms.service.allergy.PatientAllergySummarySync;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProblemHistoryRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PatientSurgicalHistoryRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UltrasoundOrderRepository;
import com.example.hms.repository.UltrasoundReportRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.SecurityUtils;
import com.example.hms.utility.DiagnosisCodeValidator;
import com.example.hms.utility.PatientIdentityRules;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.PatientMatchKeys;
import com.example.hms.service.allergy.ActiveAllergyDuplicates;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.RoleValidator;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.example.hms.service.recordaccess.BreakGlassGate;

@Service
@RequiredArgsConstructor
@Slf4j
public class PatientServiceImpl implements PatientService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_HOSPITAL_ID = "hospitalId";
    private static final String FIELD_FIRST_NAME = "firstName";
    private static final String FIELD_LAST_NAME = "lastName";
    private static final String FIELD_MIDDLE_NAME = "middleName";


    private static final String FIELD_PHONE_PRIMARY = "phoneNumberPrimary";
    private static final String FIELD_PHONE_SECONDARY = "phoneNumberSecondary";
    private static final String FIELD_EMERGENCY_PHONE = "emergencyContactPhone";
    /** QA D1079: "label: value" in the reader's typography (a space before the colon in French). */
    static final String LAB_SUMMARY_LABEL_VALUE_KEY = "timeline.labResult.labelValue";
    private static final String USER_NOT_FOUND_KEY = "user.notFound";
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";


    /**
     * Self-reference injected as a proxy so internal calls
     * ({@link #backfillMissingPatients()} → {@link #createPatient(PatientRequestDTO, Locale)})
     * route through the Spring transaction proxy instead of being
     * direct in-class invocations that bypass it.
     *
     * <p>Sonar S6809 ("Call transactional methods via an injected
     * dependency instead of directly via 'this'"). The outer method
     * is also {@code @Transactional} so today the inner method's
     * REQUIRED propagation joins the outer tx anyway and behaviour
     * is correct — but the inner annotation would become silently
     * load-bearing the day someone weakens or removes the outer
     * one. Keep the annotations honest.</p>
     *
     * <p>{@code @Lazy} breaks the otherwise-circular constructor
     * dependency Spring would detect (this bean depending on
     * itself). Setter injection (rather than adding to the Lombok-
     * generated {@code @RequiredArgsConstructor}) keeps the existing
     * constructor untouched.</p>
     */
    private PatientService self;

    @Autowired
    public void setSelf(@Lazy PatientService self) {
        this.self = self;
    }

    /**
     * QA D3901: the chart read carries the allo-immunisation flag beside the confirmed group. Setter injection,
     * optional for the hand-built test contexts (they keep what the mapper gave); in the application it exists.
     */
    private com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus;

    @Autowired(required = false)
    public void setBloodGroupStatus(com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus) {
        this.bloodGroupStatus = bloodGroupStatus;
    }

    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";
    /** The one reason a record of another organisation is proposed for (see otherOrganisationsOnlyOnTheirIdentity). */
    private static final String CROSS_ORGANISATION_MATCH = "IDENTITY";
    private static final String DEFAULT_UNKNOWN = "Unknown";
    private static final int DEFAULT_TIMELINE_LIMIT = 50;
    /** QA D1274: the shortest word also looked up as the start of an e-mail address. */
    private static final int EMAIL_FRAGMENT_MIN_LENGTH = 3;
    /** QA D1274: the most patients a birth date typed into the exact-identifier lookup returns (a typeahead). */
    private static final int LOOKUP_BIRTH_DATE_LIMIT = 50;
    private static final int MAX_TIMELINE_LIMIT = 200;
    private static final String CATEGORY_ENCOUNTER = "ENCOUNTER";
    private static final String CATEGORY_PRESCRIPTION = "PRESCRIPTION";
    private static final String CATEGORY_LAB_RESULT = "LAB_RESULT";
    private static final String CATEGORY_ALLERGY = "ALLERGY";
    private static final String CATEGORY_IMAGING = "IMAGING";
    private static final String CATEGORY_PROCEDURE = "PROCEDURE";
    private static final String SECTION_ENCOUNTERS = "ENCOUNTERS";
    private static final String SECTION_ALLERGIES = "ALLERGIES";
    private static final String SECTION_MEDICATIONS = "MEDICATIONS";
    private static final String SECTION_LABS = "LABS";
    private static final String SECTION_IMAGING = "IMAGING";
    private static final String SECTION_NOTES = "NOTES";
    private static final String SECTION_MEDICAL_HISTORY = "MEDICAL_HISTORY";
    private static final int DEFAULT_RECENT_ENCOUNTER_LIMIT = 10;
    private static final String META_STATUS = "status";
    /** E8 #50 — "who treated the patient", required on every row the chart
     *  renders so provenance reads as hospital + clinician + date + what. */
    private static final String META_CLINICIAN = "clinician";
    /** E8 #49/#50 — provenance key, written by stampProvenance and read back by
     *  the disclosure accounting. Three uses is Sonar's S1192 threshold. */
    private static final String META_SOURCE_HOSPITAL_ID = "sourceHospitalId";
    /** Audit entityType for a patient-scoped event. AuditEventLogServiceImpl
     *  matches this literal case-insensitively to resolve the patient, so the
     *  spelling is load-bearing — "Patient" would silently disable it. */
    private static final String AUDIT_ENTITY_PATIENT = "PATIENT";
    private static final String LOG_UNKNOWN = "UNKNOWN";

    private final PatientRepository patientRepository;

    /**
     * Whose patient a record is: a hospital of another organisation reads the contact details masked, so it
     * does not write them either. Required in the application; a service built without it (the unit tests) treats
     * every record as another organisation's.
     */
    private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;

    private jakarta.validation.Validator validator;

    /** Checks a full replace's contact fields, once the writer is known (the edge checks the others). */
    @org.springframework.beans.factory.annotation.Autowired
    public void setValidator(jakarta.validation.Validator validator) {
        this.validator = validator;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setOrganisationBoundary(com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary) {
        this.organisationBoundary = organisationBoundary;
    }

    /**
     * The desk's duplicate-check budget (its own, apart from the link step's). Required in the application; a service
     * built without it (the unit tests) proposes no record of another organisation.
     */
    private com.example.hms.service.support.DeskAccountLookupThrottle lookupThrottle;

    @org.springframework.beans.factory.annotation.Autowired
    public void setLookupThrottle(com.example.hms.service.support.DeskAccountLookupThrottle lookupThrottle) {
        this.lookupThrottle = lookupThrottle;
    }

    /** Who closed cross-hospital sharing. Required in the application; without it, no record of another organisation is proposed. */
    private com.example.hms.repository.PatientRecordSharingOptOutRepository sharingOptOuts;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSharingOptOuts(com.example.hms.repository.PatientRecordSharingOptOutRepository sharingOptOuts) {
        this.sharingOptOuts = sharingOptOuts;
    }
    private final org.springframework.beans.factory.ObjectProvider<PatientNationalUniqueIdService> nationalUniqueIds;

    private PatientNationalUniqueIdService.Change prepareNationalUniqueId(Patient patient, String input,
                                                                         boolean allowDuplicate, String reason) {
        if (input == null) return new PatientNationalUniqueIdService.Change(false, "", null);
        return nationalUniqueIds.getObject().prepare(patient, input, allowDuplicate, reason);
    }

    private void completeNationalUniqueId(Patient patient, PatientNationalUniqueIdService.Change change, UUID hospitalId) {
        if (change.changed()) nationalUniqueIds.getObject().complete(patient, change, hospitalId);
    }

    /** V810: the national health code (optional). Set by the container; a write that carries a code needs it. */
    private PatientNationalHealthCodeService nationalHealthCodes;

    @org.springframework.beans.factory.annotation.Autowired
    public void setNationalHealthCodes(PatientNationalHealthCodeService nationalHealthCodes) {
        this.nationalHealthCodes = nationalHealthCodes;
    }

    private PatientNationalHealthCodeService.Change prepareNationalHealthCode(Patient patient, String input,
                                                                           boolean allowDuplicate, String reason) {
        if (input == null) return PatientNationalHealthCodeService.Change.unchanged();
        java.util.Objects.requireNonNull(nationalHealthCodes, "nationalHealthCodes");
        return nationalHealthCodes.prepare(patient, input, allowDuplicate, reason);
    }

    private void completeNationalHealthCode(Patient patient, PatientNationalHealthCodeService.Change change, UUID hospitalId) {
        if (change.changed()) nationalHealthCodes.complete(patient, change, hospitalId);
    }
    private final com.example.hms.repository.PatientAddressHistoryRepository addressHistoryRepository;
    private final PatientAddressHistoryRecorder addressHistoryRecorder;
    private final PhoneVerificationService phoneVerificationService;
    private final PatientMapper patientMapper;
    private final PatientPrimaryPhoneService primaryPhone;
    private final MessageSource messageSource;
    private final UserRepository userRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final HospitalRepository hospitalRepository;
    private final PatientInsuranceService patientInsuranceService;
    private final PatientVitalSignService patientVitalSignService;
    private final EncounterRepository encounterRepository;
    private final PatientAllergyRepository patientAllergyRepository;
    private final LegacyAllergyTextImporter legacyAllergyTextImporter;
    private final PatientAllergySummarySync allergySummarySync;
    private final LabResultRepository labResultRepository;
    private final PrescriptionRepository prescriptionRepository;
    private final AuditEventLogService auditEventLogService;
    private final PatientDuplicateReview duplicateReview;
    /** E8 #49 — which hospitals this caller may read for this patient. */
    private final com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    /** E8 #51 — resolves a row's effective sensitive category before it travels. */
    private final com.example.hms.service.recordaccess.SensitivityClassifier sensitivityClassifier;
    private final PatientAllergyMapper patientAllergyMapper;
    private final PrescriptionMapper prescriptionMapper;
    private final LabResultMapper labResultMapper;
    private final PatientProblemRepository patientProblemRepository;
    private final PatientProblemHistoryRepository patientProblemHistoryRepository;
    /** The history rows that set a problem's status (QA D1186 class, round 22). */
    private static final java.util.Set<ProblemChangeType> STATUS_CHANGE_TYPES = java.util.EnumSet.of(
        ProblemChangeType.CREATED, ProblemChangeType.STATUS_CHANGED, ProblemChangeType.DELETED);
    private final PatientProblemMapper patientProblemMapper;
    private final PatientSurgicalHistoryRepository patientSurgicalHistoryRepository;
    private final PatientSurgicalHistoryMapper patientSurgicalHistoryMapper;
    private final AdvanceDirectiveRepository advanceDirectiveRepository;
    private final AdvanceDirectiveMapper advanceDirectiveMapper;
    private final UltrasoundOrderRepository ultrasoundOrderRepository;
    private final UltrasoundReportRepository ultrasoundReportRepository;
    /** QA D959: diagnoses, pending orders, signed notes and referrals on the chronology. */
    private final com.example.hms.service.timeline.VisitTimelineRows visitTimelineRows;
    private final UltrasoundMapper ultrasoundMapper;
    private final NursingNoteRepository nursingNoteRepository;
    private final CrossHospitalReachRecorder reachRecorder;
    private final BreakGlassGate breakGlassGate;
    private final NursingNoteMapper nursingNoteMapper;
    private final StaffRepository staffRepository;
    private final PatientProxyRepository patientProxyRepository;
    private final ObjectMapper objectMapper;
    private final PatientMrnGenerator mrnGenerator;
    private final RoleValidator roleValidator;
    /** QA D819: the linked account is a patient-only account, linked to no other record. */
    private final PatientAccountLinkGuard accountLinkGuard;

    @Override
    @Transactional(readOnly = true)
    public List<PatientResponseDTO> getAllPatients(UUID hospitalId, Locale locale) {
        // SECURITY: Never return unscoped patient data. Only super-admin can list all patients
        // (caller must have already verified role). Sonar S1066 — merged nested if.
        if (hospitalId == null && !roleValidator.isSuperAdminFromAuth()) {
            throw new com.example.hms.exception.BusinessException(
                "patient.r7.listNeedsHospital");
        }

        List<Patient> patients = (hospitalId != null)
            ? patientRepository.findByHospitalId(hospitalId)
            : patientRepository.findAll();

        return buildPatientDtos(patients, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientResponseDTO getPatientById(UUID id, UUID hospitalId, Locale locale) {
        log.info("[getPatientById] Looking up patient id={}, hospitalId={}", id, hospitalId);

        // Use unscoped query: multi-hospital patients have Patient.hospitalId set to
        // their FIRST hospital, so the tenant-scoped findById misses them when accessed
        // from a different hospital. Security is enforced via existsByPatientIdAndHospitalId below.
        Patient patient = patientRepository.findByIdUnscoped(id)
            .or(() -> {
                log.info("[getPatientById] findByIdUnscoped returned empty, trying findByUserId for id={}", id);
                return patientRepository.findByUserId(id);
            })
            .orElseThrow(() -> {
                log.warn("[getPatientById] Patient NOT FOUND by id or userId: {}", id);
                return new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id);
            });

        UUID patientId = patient.getId();
        log.info("[getPatientById] Found patient entity pk={}, user={}", patientId, patient.getUser() != null ? patient.getUser().getId() : "null");

        // SECURITY: Enforce hospital scope — non-superadmin must have hospitalId and patient must be registered there.
        boolean isSuperAdmin = roleValidator.isSuperAdminFromAuth();
        if (hospitalId != null && !isSuperAdmin) {
            boolean registered = registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId);
            log.info("[getPatientById] Hospital scope check: patientId={}, hospitalId={}, registered={}", patientId, hospitalId, registered);
            if (!registered) {
                throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
            }
        } else if (hospitalId == null && !isSuperAdmin) {
            throw new com.example.hms.exception.BusinessException(
                "patient.r7.detailsNeedHospital");
        }

        // Super-admin with a non-matching hospitalId: fall back to unscoped view.
        UUID effectiveHospitalId = hospitalId;
        if (isSuperAdmin && hospitalId != null) {
            boolean registered = registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId);
            if (!registered) {
                effectiveHospitalId = null;
            }
        }

        return chartDto(patient, effectiveHospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientResponseDTO getPatientByIdUnscoped(UUID id, Locale locale) {
        log.info("[getPatientByIdUnscoped] Looking up patient id={}", id);

        Patient patient = patientRepository.findByIdUnscoped(id)
            .or(() -> {
                log.info("[getPatientByIdUnscoped] findByIdUnscoped returned empty, trying findByUserId for id={}", id);
                return patientRepository.findByUserId(id);
            })
            .orElseThrow(() -> {
                log.warn("[getPatientByIdUnscoped] Patient NOT FOUND by id or userId: {}", id);
                return new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id);
            });

        return chartDto(patient, null);
    }

    @Override
    @Transactional
    public PatientResponseDTO createPatient(PatientRequestDTO dto, Locale locale) {
        User user = userRepository.findById(dto.getUserId())
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, dto.getUserId()));

        Hospital hospital = hospitalRepository.findClinicalById(dto.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, dto.getHospitalId()));

        // QA D819: a staff account, or one that already logs in to another
        // record, is refused (409) instead of becoming this patient's login.
        // r81: and the account holds a role at the record's hospital.
        accountLinkGuard.requireLinkable(user, null, hospital.getId());
        Patient mapped = patientMapper.toPatient(dto, user);
        normalizePhones(mapped, hospital);
        var identityChange = prepareNationalUniqueId(mapped, dto.getNationalUniqueId(),
            dto.isAllowNationalUniqueIdDuplicate(), dto.getNationalUniqueIdDuplicateReason());
        var healthCodeChange = prepareNationalHealthCode(mapped, dto.getNationalHealthCode(),
            dto.isAllowNationalHealthCodeDuplicate(), dto.getNationalHealthCodeDuplicateReason());
        Patient patient = patientRepository.save(mapped);

        // The record's active flag is its administrative soft-delete, not the
        // portal account's state: a patient whose account still waits for
        // activation (or who has no e-mail or phone to activate with) is a
        // live record the clinical pickers must find (QA D27, V188).

        ensurePatientRegistration(patient, hospital);

        completeNationalUniqueId(patient, identityChange, hospital.getId());
        completeNationalHealthCode(patient, healthCodeChange, hospital.getId());

        // E9 #56 — the registration form's free-text allergies become structured
        // rows at the registering hospital; the column is a derived summary now.
        if (dto.getAllergies() != null && !dto.getAllergies().isBlank()) {
            legacyAllergyTextImporter.importFreeText(patient, hospital, null, dto.getAllergies(),
                LegacyAllergyTextImporter.SOURCE_REGISTRATION);
        }

        if (dto.getInsurance() != null) {
            PatientInsuranceRequestDTO insuranceDTO = dto.getInsurance();
            if (insuranceDTO.getPatientId() == null) {
                insuranceDTO.setPatientId(patient.getId());
            }
            patientInsuranceService.addInsuranceToPatient(insuranceDTO, locale);
        }

        return chartDto(patient, hospital.getId());
    }

    @Override
    @Transactional
    public PatientResponseDTO setChartRestriction(UUID id, ChartRestrictionRequestDTO request, UUID actorUserId, UUID hospitalId) {
        Patient patient = patientRepository.findByIdUnscoped(id)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id));
        // QA r5 tenancy sweep: only a hospital the patient is registered at restricts their chart.
        if (hospitalId != null) {
            ensurePatientRegistered(id, hospitalId);
        }
        // The restriction holds for every hospital: only the record's home organisation sets or lifts it.
        if (actsFromAnotherOrganisation(patient)) {
            throw new org.springframework.security.access.AccessDeniedException("access.denied");
        }
        if (request.isRestricted()) {
            String reason = trimToNull(request.getReason());
            if (reason == null) {
                // QA round 29 sweep: named, so the form marks the reason.
                throw new com.example.hms.exception.FieldBusinessException("reason", "patient.r7.restrictReasonRequired");
            }
            patient.setChartRestricted(true);
            patient.setChartRestrictionReason(reason);
            patient.setChartRestrictedAt(LocalDateTime.now(ZoneId.systemDefault()));
            patient.setChartRestrictedByUserId(actorUserId);
        } else {
            patient.setChartRestricted(false);
            patient.setChartRestrictionReason(null);
            patient.setChartRestrictedAt(null);
            patient.setChartRestrictedByUserId(null);
        }
        log.warn("[CHART_RESTRICTION] patient={} restricted={} by user={}", id, request.isRestricted(), actorUserId);
        return chartDto(patientRepository.save(patient), hospitalId);
    }

    @Override
    @Transactional
    public PatientResponseDTO updatePatient(UUID id, PatientRequestDTO sent, Locale locale) {
        Patient patient = patientRepository.findByIdUnscoped(id)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id));
        // A hospital of another organisation changes only the shared clinical data (ForeignPatientWrite): a request
        // changing any other field is refused, naming each; every other field is then replaced by the stored value
        // before anything is checked or set, so no setter sees what it sent (the masked contacts it read back).
        boolean foreignWriter = actsFromAnotherOrganisation(patient);
        if (foreignWriter) {
            // QA R109-04: the organisation the answer at the acting hospital named, sent back as read, passes.
            com.example.hms.service.support.ForeignPatientWrite.refuseProtectedChanges(sent, patient,
                com.example.hms.mapper.PatientMapper.organizationIdShownAt(patient,
                    com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull()));
        }
        PatientRequestDTO dto = foreignWriter
            ? com.example.hms.service.support.ForeignPatientWrite.keepAllBut(sent, patient) : sent;
        if (!foreignWriter) {
            requireValidContacts(dto);
        }
        requirePossibleIdentity(dto, patient);

        var identityChange = prepareNationalUniqueId(patient, dto.getNationalUniqueId(),
            dto.isAllowNationalUniqueIdDuplicate(), dto.getNationalUniqueIdDuplicateReason());
        var healthCodeChange = prepareNationalHealthCode(patient, dto.getNationalHealthCode(),
            dto.isAllowNationalHealthCodeDuplicate(), dto.getNationalHealthCodeDuplicateReason());

        if (dto.getHospitalId() != null) {
            ensurePatientRegistered(id, dto.getHospitalId());
        }

        // Another organisation's writer keeps the record's account: no account is looked up, the mapper keeps it.
        User user = foreignWriter ? null : userRepository.findById(dto.getUserId())
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, dto.getUserId()));
        // QA D819: relinking the record to another account is a link like the
        // create's; keeping the account it already has is not re-checked.
        UUID currentUserId = patient.getUser() != null ? patient.getUser().getId() : null;
        if (user != null && !Objects.equals(currentUserId, user.getId())) {
            // r81: the new account holds a role at the hospital the edit is made at.
            accountLinkGuard.requireLinkable(user, patient.getId(), dto.getHospitalId());
        }

        PatientAddressHistoryRecorder.AddressSnapshot before = addressHistoryRecorder.snapshot(patient);
        // RCPT-CLIN: this replaces the whole record, and the desk cannot read these fields:
        // a body that left them out emptied what a clinician wrote. QA D2120 review: and only a
        // clinician of the acting hospital writes them (a super-admin, an admin or the desk keeps
        // what is stored), whatever the body says.
        String storedHistory = patient.getMedicalHistorySummary();
        String storedCareTeamNotes = patient.getCareTeamNotes();
        String storedConditions = patient.getChronicConditions();
        String storedBloodType = patient.getBloodType();
        String storedAllergies = patient.getAllergies();
        // The mapper leaves the primary phone alone: it is written below, with the account (D-SMS-1).
        patientMapper.updatePatientFromDto(dto, patient, user);
        if (!writesClinicalFields()) {
            patient.setMedicalHistorySummary(storedHistory);
            patient.setCareTeamNotes(storedCareTeamNotes);
            patient.setChronicConditions(storedConditions);
            patient.setBloodType(storedBloodType);
            patient.setAllergies(storedAllergies);
        }
        UUID phoneHospitalId = dto.getHospitalId() != null ? dto.getHospitalId() : patient.getHospitalId();
        Hospital phoneHospital = phoneHospitalId == null ? null
            : hospitalRepository.findById(phoneHospitalId).orElse(null);
        String phoneCountry = phoneHospital == null ? null : phoneHospital.getCountry();
        if (!foreignWriter) {
            // Another organisation's writer leaves every contact field as stored: not even reformatted for its
            // own country.
            normalizeOtherPhones(patient, phoneCountry);
        }
        PatientPrimaryPhoneService.AccountSync accountSync = foreignWriter
            ? PatientPrimaryPhoneService.AccountSync.NOT_ATTEMPTED
            : primaryPhone.writeByStaff(patient,
                normalizePhone(dto.getPhoneNumberPrimary(), phoneCountry, FIELD_PHONE_PRIMARY));
        addressHistoryRecorder.recordIfMoved(patient, before);
        Patient updatedPatient = patientRepository.save(patient);
        completeNationalUniqueId(updatedPatient, identityChange, phoneHospitalId);
        completeNationalHealthCode(updatedPatient, healthCodeChange, phoneHospitalId);
        // QA D926: the full replace is audited like the PATCH (the controller
        // opts out of the generic write audit on the strength of this row).
        auditPatientUpdate(updatedPatient, phoneHospitalId, "Patient demographics replaced");

        return withAccountPhoneSync(chartDto(updatedPatient, dto.getHospitalId()), accountSync);
    }

    @Override
    @Transactional
    public PatientResponseDTO patchPatient(UUID id, PatientProfileUpdateRequestDTO request, UUID hospitalId, Locale locale) {
        if (request == null) {
            throw new BusinessException("patient.r7.updatePayloadRequired");
        }
        Patient patient = patientRepository.findByIdUnscoped(id)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id));

        if (hospitalId != null) {
            ensurePatientRegistered(id, hospitalId);
        }

        if (actsFromAnotherOrganisation(patient)) {
            // As the full replace: another organisation changes only the shared clinical data (ForeignPatientWrite);
            // a change to any other field is refused, and what is left of them is the stored value sent back.
            com.example.hms.service.support.ForeignPatientWrite.refuseProtectedChanges(request, patient);
            com.example.hms.service.support.ForeignPatientWrite.keepAllBut(request);
        } else {
            requireValidContacts(request);
        }

        PatientAddressHistoryRecorder.AddressSnapshot before = addressHistoryRecorder.snapshot(patient);
        String country = countryFor(hospitalId != null ? hospitalId : patient.getHospitalId());
        Map<String, Object> stored = demographicsOf(patient);

        var identityChange = prepareNationalUniqueId(patient, request.getNationalUniqueId(),
            request.isAllowNationalUniqueIdDuplicate(), request.getNationalUniqueIdDuplicateReason());
        var healthCodeChange = prepareNationalHealthCode(patient, request.getNationalHealthCode(),
            request.isAllowNationalHealthCodeDuplicate(), request.getNationalHealthCodeDuplicateReason());

        patchIdentity(patient, request);
        PatientPrimaryPhoneService.AccountSync accountSync = patchContacts(patient, request, country);
        patchAddress(patient, request, before);
        patchCareFields(patient, request, country);

        // Every change is named in the audit (the controller opts out of the
        // generic write audit on the strength of this row), and only a change:
        // a field sent with the value it already had is not one (a client that
        // resends the whole profile changed nothing).
        Map<String, Object> now = demographicsOf(patient);
        List<String> changedFields = stored.keySet().stream()
            .filter(field -> !Objects.equals(stored.get(field), now.get(field)))
            .toList();
        if (!changedFields.isEmpty() || identityChange.changed() || healthCodeChange.changed()) {
            patientRepository.save(patient);
            completeNationalUniqueId(patient, identityChange, hospitalId != null ? hospitalId : patient.getHospitalId());
            completeNationalHealthCode(patient, healthCodeChange, hospitalId != null ? hospitalId : patient.getHospitalId());
        }
        if (!changedFields.isEmpty()) {
            auditPatientUpdate(patient, hospitalId != null ? hospitalId : patient.getHospitalId(),
                "Patient demographics updated: " + String.join(", ", changedFields));
        }

        // The caller's hospital's view (its MRN, its sharing opt-out), not the
        // patient's first hospital: the chart merges this answer.
        return withAccountPhoneSync(chartDto(patient, hospitalId != null ? hospitalId : patient.getHospitalId()),
            accountSync);
    }

    /** QA D926: the identity the desk corrects. A required field sent blank is refused rather than cleared. */
    private void patchIdentity(Patient patient, PatientProfileUpdateRequestDTO request) {
        PatientIdentityRules.requireNameWithLetters(FIELD_FIRST_NAME, request.getFirstName(), patient.getFirstName());
        PatientIdentityRules.requireNameWithLetters(FIELD_LAST_NAME, request.getLastName(), patient.getLastName());
        PatientIdentityRules.requireNameWithLetters(FIELD_MIDDLE_NAME, request.getMiddleName(), patient.getMiddleName());
        // QA D1471: the contact and the city the staff path writes, as on the portal.
        PatientIdentityRules.requireNameWithLetters("emergencyContactName", request.getEmergencyContactName(),
            patient.getEmergencyContactName());
        PatientIdentityRules.requirePlaceWithLetters("city", request.getCity(), patient.getCity());
        PatientIdentityRules.requirePossibleBirthDate(request.getDateOfBirth(), patient.getDateOfBirth());
        applyRequired(request.getFirstName(), patient::setFirstName, "patient.r16.firstNameRequired", FIELD_FIRST_NAME);
        applyRequired(request.getLastName(), patient::setLastName, "patient.r16.lastNameRequired", FIELD_LAST_NAME);
        applyNullable(request.getMiddleName(), patient::setMiddleName);
        if (request.getDateOfBirth() != null) {
            patient.setDateOfBirth(request.getDateOfBirth());
        }
        applyRequired(com.example.hms.enums.PatientGender.normalize(request.getGender()), patient::setGender,
            "patient.r16.genderRequired", "gender");
        applyNullable(request.getEthnicity(), patient::setEthnicity);
        // QA D1036: the blood group is corrected here too (the entity upper-cases it). QA D2120
        // review: by a clinician of the acting hospital only.
        if (writesClinicalFields()) {
            applyNullable(request.getBloodType(), patient::setBloodType);
            // QA r70 D3223: the personal history the Synthèse reads, written where the blood group is.
            applyNullable(request.getMedicalHistorySummary(), patient::setMedicalHistorySummary);
        }
    }

    /** Phones (stored by the facility rule, QA D942) and the e-mail (unique to one record, D113). */
    private PatientPrimaryPhoneService.AccountSync patchContacts(Patient patient,
                                                                 PatientProfileUpdateRequestDTO request, String country) {
        PatientPrimaryPhoneService.AccountSync accountSync = PatientPrimaryPhoneService.AccountSync.NOT_ATTEMPTED;
        if (request.getPhoneNumberPrimary() != null) {
            String phone = normalizePhone(request.getPhoneNumberPrimary(), country, FIELD_PHONE_PRIMARY);
            if (phone == null) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_PHONE_PRIMARY, "patient.r16.phoneRequired");
            }
            // A number is not unique to one record: a child is registered with
            // the mother's phone (the database has no unique constraint on it).
            // D-SMS-1: the linked sign-in account follows, or the desk is told why it did not.
            accountSync = primaryPhone.writeByStaff(patient, phone);
        }
        if (request.getPhoneNumberSecondary() != null) {
            patient.setPhoneNumberSecondary(normalizePhone(request.getPhoneNumberSecondary(), country, FIELD_PHONE_SECONDARY));
        }
        if (request.getEmail() != null) {
            String email = trimToNull(request.getEmail());
            // Only a new address is checked: resending one's own is never a conflict.
            if (email != null && !email.equals(patient.getEmail())
                    && patientRepository.existsEmailOnOtherPatient(email, patient.getId())) {
                // QA D1301 (round 29): still a 409, now marked on the e-mail field.
                throw new ConflictException("email:" + MessageUtil.resolve("patient.r16.emailTaken"));
            }
            patient.setEmail(email);
        }
        return accountSync;
    }

    /** The caller acts at a hospital outside the patient's home organisation. */
    private boolean actsFromAnotherOrganisation(Patient patient) {
        UUID acting = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull();
        if (acting == null) {
            // Global view: a super-admin writes as before; any other caller with no hospital cannot be confirmed.
            return !(com.example.hms.security.tenant.ActingScopeResolver.currentScope()
                instanceof com.example.hms.security.tenant.ActingScope.Global);
        }
        // Fail closed: only a writer the boundary confirms is of the record's organisation is its home's.
        return organisationBoundary == null || patient == null || patient.getId() == null
            || organisationBoundary.foreignAmong(java.util.Set.of(patient.getId()), acting).contains(patient.getId());
    }

    /**
     * The contact checks of a full replace ({@link PatientRequestDTO.HomeContacts}), for a writer of the patient's
     * home organisation; every other field is checked at the edge. Another organisation reads the contacts masked,
     * sends the mask back, and they are kept as stored ({@code ForeignPatientWrite}).
     */
    private void requireValidContacts(Object dto) {
        if (validator == null) {
            return;
        }
        Set<jakarta.validation.ConstraintViolation<Object>> violations =
            validator.validate(dto, PatientRequestDTO.HomeContacts.class);
        if (!violations.isEmpty()) {
            throw new jakarta.validation.ConstraintViolationException(violations);
        }
    }

    /** D-SMS-1: says on the answer whether the sign-in account took the number the desk just wrote. */
    private static PatientResponseDTO withAccountPhoneSync(PatientResponseDTO answer,
                                                           PatientPrimaryPhoneService.AccountSync accountSync) {
        if (answer != null && accountSync != PatientPrimaryPhoneService.AccountSync.NOT_ATTEMPTED) {
            answer.setAccountPhoneSynced(accountSync.consistent());
            answer.setAccountPhoneSyncIssue(accountSync.consistent() ? null : accountSync.name());
        }
        return answer;
    }

    /** The address parts; any one sent rebuilds the mailing address and records a move. */
    private void patchAddress(Patient patient, PatientProfileUpdateRequestDTO request,
                              PatientAddressHistoryRecorder.AddressSnapshot before) {
        boolean addressTouched = false;
        addressTouched |= applyNullable(request.getAddressLine1(), patient::setAddressLine1);
        addressTouched |= applyNullable(request.getAddressLine2(), patient::setAddressLine2);
        addressTouched |= applyNullable(request.getCity(), patient::setCity);
        addressTouched |= applyNullable(request.getState(), patient::setState);
        addressTouched |= applyNullable(request.getPostalCode(), patient::setZipCode);
        addressTouched |= applyNullable(request.getCountry(), patient::setCountry);
        if (addressTouched) {
            // QA D1074: "Adresse" is the street address. The city, region,
            // postal code and country keep their own fields; they were joined
            // into it with pipes, so the screen showed them twice.
            String street = com.example.hms.utility.PatientAddressText.streetLine(
                patient.getAddressLine1(), patient.getAddressLine2());
            patient.setAddress(street != null ? street
                : com.example.hms.utility.PatientAddressText.display(patient.getAddress(), null, null));
            addressHistoryRecorder.recordIfMoved(patient, before);
        }
    }

    /** The guardian, the pharmacy, the care-team notes and the chronic conditions. */
    private void patchCareFields(Patient patient, PatientProfileUpdateRequestDTO request, String country) {
        applyNullable(request.getEmergencyContactName(), patient::setEmergencyContactName);
        if (request.getEmergencyContactPhone() != null) {
            patient.setEmergencyContactPhone(normalizePhone(request.getEmergencyContactPhone(), country, FIELD_EMERGENCY_PHONE));
        }
        applyNullable(request.getEmergencyContactRelationship(), patient::setEmergencyContactRelationship);
        applyNullable(request.getPreferredPharmacy(), patient::setPreferredPharmacy);
        // QA D2120 review: the care-team notes and the chronic conditions are clinical: a
        // clinician of the acting hospital writes them, nobody else.
        if (!writesClinicalFields()) {
            return;
        }
        applyNullable(request.getCareTeamNotes(), patient::setCareTeamNotes);
        if (request.getChronicConditions() != null) {
            patient.setChronicConditions(joinChronicConditions(request.getChronicConditions()));
        }
    }

    /**
     * QA D2120 review: the patient's clinical fields (blood group, allergies, history summary,
     * care-team notes, chronic conditions) are written by a doctor, nurse or midwife the caller is
     * at the acting hospital, never by the desk, an administrator or a super-admin alone, on the
     * create, the full update and the PATCH alike (SuperAdminClinicalWriteGuardTest pins it).
     */
    static boolean writesClinicalFields() {
        return com.example.hms.security.ClinicalActor.holdsOwnRoleQuietly(
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
            "DOCTOR", "NURSE", "MIDWIFE");
    }

    /** A record created by someone who may not write the clinical fields starts without them. */
    static void dropClinicalFields(Patient patient) {
        patient.setBloodType(null);
        patient.setAllergies(null);
        patient.setMedicalHistorySummary(null);
        patient.setCareTeamNotes(null);
        patient.setChronicConditions(null);
    }

    /**
     * The demographics a PATCH may change, keyed by the field name its audit
     * uses ("address" is the whole mailing address). Compared before and after
     * the PATCH so the audit names real changes only.
     */
    private static Map<String, Object> demographicsOf(Patient p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(FIELD_FIRST_NAME, p.getFirstName());
        m.put(FIELD_LAST_NAME, p.getLastName());
        m.put(FIELD_MIDDLE_NAME, p.getMiddleName());
        m.put("dateOfBirth", p.getDateOfBirth());
        m.put("gender", p.getGender());
        m.put(FIELD_PHONE_PRIMARY, p.getPhoneNumberPrimary());
        m.put(FIELD_PHONE_SECONDARY, p.getPhoneNumberSecondary());
        m.put("email", p.getEmail());
        m.put("ethnicity", p.getEthnicity());
        m.put("address", Arrays.asList(p.getAddressLine1(), p.getAddressLine2(), p.getCity(), p.getState(),
            p.getZipCode(), p.getCountry(), p.getAddress()));
        m.put("emergencyContactName", p.getEmergencyContactName());
        m.put(FIELD_EMERGENCY_PHONE, p.getEmergencyContactPhone());
        m.put("emergencyContactRelationship", p.getEmergencyContactRelationship());
        m.put("preferredPharmacy", p.getPreferredPharmacy());
        m.put("careTeamNotes", p.getCareTeamNotes());
        m.put("chronicConditions", p.getChronicConditions());
        // QA r70 review: the clinician-only fields are on the trail too (D3223, D3224). The audit names the
        // field, never its value: the row says « bloodType » or « medicalHistorySummary » changed, nothing more.
        m.put("bloodType", p.getBloodType());
        m.put("medicalHistorySummary", p.getMedicalHistorySummary());
        return m;
    }

    /** Sets a required text field when one was sent; a blank one is refused (QA D926). */
    private boolean applyRequired(String value, Consumer<String> setter, String blankKey, String field) {
        if (value == null) {
            return false;
        }
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            // QA D1299: the blank field is named, so the form marks it.
            throw new com.example.hms.exception.FieldBusinessException(field, blankKey);
        }
        setter.accept(trimmed);
        return true;
    }

    /**
     * QA D942: a number as it is stored, by the facility rule
     * (PhoneNumbers.normalizeFacilityPhone): E.164 for a country PhoneNumbers
     * knows, or written with an international prefix ("70 00 10 02" at a
     * Burkina hospital becomes "+22670001002"); a national number for a
     * country it does not know keeps its digits (never a guessed +226).
     * {@code null} for a blank value.
     *
     * <p>QA D1211 (round 23): a value that is not a phone number at all
     * ("12ab", "appeler le voisin") is refused on its field with the shared
     * phone message ({@code @PhoneNumber}), instead of being kept as typed. A
     * valid national number for a country the facility rule cannot place is
     * still kept as its digits ({@link com.example.hms.validation.PhoneNumberValidator}).
     */
    private static String normalizePhone(String raw, String country, String field) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        String normalized = PhoneNumbers.normalizeFacilityPhone(trimmed, country);
        if (normalized != null) {
            return normalized;
        }
        if (!com.example.hms.validation.PhoneNumberValidator.isPhoneNumber(trimmed)) {
            throw new com.example.hms.exception.FieldBusinessException(field,
                com.example.hms.validation.PhoneNumber.MESSAGE_KEY);
        }
        return trimmed;
    }

    /** The calling code a national number typed at this hospital takes (Burkina Faso when unknown). */
    private String callingCodeAt(UUID hospitalId) {
        return PhoneNumbers.callingCodeForCountry(countryFor(hospitalId));
    }

    /** The organisation a hospital belongs to, or null. */
    private UUID organizationOf(UUID hospitalId) {
        if (hospitalId == null) {
            return null;
        }
        return hospitalRepository.findById(hospitalId)
            .map(h -> h.getOrganization() != null ? h.getOrganization().getId() : null)
            .orElse(null);
    }

    /** The country of a hospital, or null when unknown (Burkina Faso is then assumed). */
    private String countryFor(UUID hospitalId) {
        return hospitalId == null ? null
            : hospitalRepository.findById(hospitalId).map(Hospital::getCountry).orElse(null);
    }

    /** Stores every number of a new or edited record in its canonical form (QA D942). */
    private static void normalizePhones(Patient patient, Hospital hospital) {
        String country = hospital == null ? null : hospital.getCountry();
        // Only records being created come here: the account is created beside them by the registration.
        PatientPrimaryPhoneService.onNewRecord(patient,
            normalizePhone(patient.getPhoneNumberPrimary(), country, FIELD_PHONE_PRIMARY));
        normalizeOtherPhones(patient, country);
    }

    /** The secondary and the emergency-contact numbers, which no sign-in account carries. */
    private static void normalizeOtherPhones(Patient patient, String country) {
        patient.setPhoneNumberSecondary(normalizePhone(patient.getPhoneNumberSecondary(), country, FIELD_PHONE_SECONDARY));
        patient.setEmergencyContactPhone(
            normalizePhone(patient.getEmergencyContactPhone(), country, FIELD_EMERGENCY_PHONE));
    }

    /**
     * QA D926: a demographics correction is audited like every other patient
     * write. The description names the fields changed, never their values.
     */
    private void auditPatientUpdate(Patient patient, UUID hospitalId, String description) {
        // After the commit: a write that fails at commit (a unique number,
        // an e-mail) must not leave a SUCCESS row for a change that never
        // happened. The audit runs in its own transaction.
        // Best-effort, like every audit here: resolving the actor must never
        // fail the write it records.
        try {
            final UUID actorId = roleValidator.getCurrentUserId();
            final String actorName = SecurityUtils.getCurrentUsername();
            com.example.hms.utility.TransactionCallbacks.afterCommit(() -> emitPatientUpdate(patient, hospitalId,
                description, actorId, actorName));
        } catch (RuntimeException ex) {
            log.warn("Failed to schedule demographics audit for patient {}: {}", patient.getId(), ex.getMessage());
        }
    }

    private void emitPatientUpdate(Patient patient, UUID hospitalId, String description, UUID actorId,
                                   String actorName) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.PATIENT_UPDATE)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_PATIENT)
                .resourceId(patient.getId().toString())
                .patientId(patient.getId())
                // The hospital the edit was made at anchors the row in that
                // hospital's audit log, as the generic write audit did (review round 12).
                .hospitalId(hospitalId)
                .userId(actorId)
                .userName(actorName)
                .eventDescription(description)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Failed to emit demographics audit for patient {}: {}", patient.getId(), ex.getMessage());
        }
    }

    @Override
    @Transactional
    public void deletePatient(UUID id, Locale locale) {
        if (!patientRepository.existsById(id)) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, id);
        }
        // Remove non-cascaded child records before deleting the patient
        patientProxyRepository.deleteByGrantorPatient_Id(id);
        patientRepository.deleteById(id);
        try {
            // The flush is what makes this method honest. deleteById only
            // queues the removal, so without it the DELETE reaches the
            // database at commit — long after this method returned — and the
            // foreign keys added in V156 would surface as an unhandled
            // integrity error on the way out instead of the 409 below.
            patientRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            // V156 constrains the core clinical tables with RESTRICT, so this
            // is the chart refusing to be orphaned. Before those keys existed
            // the delete succeeded and left consultations, admissions and the
            // rest holding PHI with no patient attached — unattributable in an
            // audit and unreachable by an ROI or erasure request.
            //
            // Deliberately NOT recovered from: the rollback also restores the
            // patient_proxies rows deleted just above, which is the outcome we
            // want when the patient survives.
            log.warn("[deletePatient] Refused — patient {} still has clinical records", id);
            throw new ConflictException(messageSource.getMessage(
                "patient.delete.hasclinicalrecords", new Object[]{id}, locale));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientResponseDTO> searchPatients(PatientSearchCriteria criteria, int page, int size, Locale locale) {
        Pageable pageable = PageRequest.of(page, size);
        String mrn = trimToNull(criteria.getMrn());
        String typedName = trimToNull(criteria.getName());
        String typedDob = trimToNull(criteria.getDateOfBirth());
        String typedPhone = trimToNull(criteria.getPhone());
        String typedEmail = trimToNull(criteria.getEmail());
        // QA D1274 (round 27): every picker types into ONE box, sent as the
        // name (/patients/search?name=, /patients?search=). A birth date in any
        // accepted format is a date search, an address with its @ an e-mail
        // search, a number a phone search (QA D1019) - each only when that
        // filter was not given on its own. They all used to be matched against
        // names (a date was even read as a phone number), so nobody was found.
        if (typedName != null && typedDob == null && PatientMatchKeys.birthDate(typedName) != null) {
            typedDob = typedName;
            typedName = null;
        } else if (typedName != null && typedEmail == null && PatientMatchKeys.looksLikeEmail(typedName)) {
            typedEmail = typedName;
            typedName = null;
        } else if (typedName != null && typedPhone == null && PatientMatchKeys.looksLikePhone(typedName)) {
            typedPhone = typedName;
            typedName = null;
        }
        // QA D942/D943: accents and phone formatting are folded on both sides.
        String namePattern = PatientMatchKeys.nameContainsPattern(typedName);
        String dob = PatientMatchKeys.birthDateKey(typedDob);
        String phonePattern = PatientMatchKeys.phoneContainsPattern(typedPhone);
        String emailPattern = buildLowercaseContainsPattern(typedEmail);
        UUID hospitalId = criteria.getHospitalId();
        Boolean activeFilter;
        if (criteria.isIncludeInactive()) {
            activeFilter = null;
        } else {
            activeFilter = criteria.getActive() == null ? Boolean.TRUE : criteria.getActive();
        }

        Page<Patient> searched = patientRepository.searchPatientsExtended(
            mrn,
            namePattern,
            dob,
            phonePattern,
            emailPattern,
            hospitalId,
            activeFilter,
            pageable
        );
        // Read through the name index, the search says so, and says when it matched more than it read.
        com.example.hms.utility.PatientSearchNotice.record(searched);
        List<Patient> found = new ArrayList<>(searched.getContent());
        // Exact identifier matches come first in the whole result, not on its first page only: they are
        // merged with the ordinary matches before the page is cut, so no patient is pushed off a page
        // boundary and every page keeps its place.
        List<Patient> exact = new ArrayList<>();
        if (mrn == null && typedName == null && dob == null && emailPattern == null
                && trimToNull(criteria.getPhone()) == null) {
            // QA D2521 (r65): twelve digits typed into the one search box may be the patient's IU
            // (stored encrypted, found by its keyed fingerprint), read above as a phone number and
            // found nobody. The exact IU match comes first, in the same scope and filters.
            exact.addAll(nationalUniqueIdMatches(typedPhone));
        }
        if (mrn == null) {
            // V810: what is typed into the one search box may be the patient's national health code (stored
            // encrypted, found by its keyed lookup entry). The exact match comes first, in the same scope
            // and filters; whoever is found is confirmed on the other identity details shown, never linked.
            exact.addAll(nationalHealthCodeMatches(singleTypedTerm(criteria)));
        }
        exact = withinSearchFilters(exact, hospitalId, activeFilter);
        if (!exact.isEmpty()) {
            List<Patient> ordinary = found;
            if (page > 0) {
                // Every ordinary match up to the end of this page: the page is cut from the merged list.
                long upTo = Math.min(((long) page + 1) * size, MAX_MERGED_SEARCH_ROWS);
                ordinary = patientRepository.searchPatientsExtended(mrn, namePattern, dob, phonePattern,
                    emailPattern, hospitalId, activeFilter, PageRequest.of(0, (int) upTo)).getContent();
            }
            found = pageOfMerged(exact, ordinary, page, size);
        }
        boolean nameOnly = mrn == null && dob == null && phonePattern == null && emailPattern == null;
        if (nameOnly && page == 0 && found.size() < size && isEmailFragmentCandidate(typedName)) {
            // QA D1274: the start of an address with no @ yet ("awa.kabore")
            // is also looked up in the e-mail, after the name matches, on the
            // same page; it used to be matched against names only and found nobody.
            Set<UUID> seen = new HashSet<>();
            found.forEach(p -> seen.add(p.getId()));
            patientRepository.searchPatientsExtended(null, null, null, null,
                    buildLowercaseContainsPattern(typedName), hospitalId, activeFilter, pageable)
                .getContent().stream()
                .filter(p -> seen.add(p.getId()))
                .limit((long) size - found.size())
                .forEach(found::add);
        }
        return buildPatientDtos(found, hospitalId);
    }

    /**
     * The one term of a search made from one box, whichever filter the client sent it as (a code of
     * digits is sent as a phone number or a birth date); null when several filters were given.
     */
    private static String singleTypedTerm(PatientSearchCriteria criteria) {
        List<String> given = java.util.stream.Stream.of(criteria.getName(), criteria.getPhone(),
                criteria.getDateOfBirth(), criteria.getEmail())
            .map(PatientServiceImpl::trimToNull).filter(Objects::nonNull).toList();
        return given.size() == 1 ? given.get(0) : null;
    }

    /** How far into a search the exact identifier matches are still merged in; past it a page is the ordinary one. */
    private static final int MAX_MERGED_SEARCH_ROWS = 5000;

    /** V810: the patients whose national health code is {@code term}. */
    private List<Patient> nationalHealthCodeMatches(String term) {
        if (term == null || nationalHealthCodes == null) {
            return List.of();
        }
        return nationalHealthCodes.matchesForSearch(term);
    }

    /** QA D2521: the patients whose IU is {@code term}. */
    private List<Patient> nationalUniqueIdMatches(String term) {
        if (term == null || nationalUniqueIds == null) {
            return List.of();
        }
        PatientNationalUniqueIdService identities = nationalUniqueIds.getIfAvailable();
        return identities == null ? List.of() : identities.matchesForSearch(term);
    }

    /** The exact identifier matches the search itself would keep: its hospital and status filters, each patient once. */
    private static List<Patient> withinSearchFilters(List<Patient> exact, UUID hospitalId, Boolean activeFilter) {
        Set<UUID> seen = new HashSet<>();
        return exact.stream()
            .filter(p -> activeFilter == null || activeFilter.equals(p.isActive()))
            .filter(p -> hospitalId == null || p.getHospitalRegistrations().stream()
                .anyMatch(r -> r.isActive() && r.getHospital() != null && hospitalId.equals(r.getHospital().getId())))
            .filter(p -> seen.add(p.getId()))
            .toList();
    }

    /**
     * One page of the merged result: the exact matches, then the ordinary matches that are not among
     * them. {@code ordinary} holds the ordinary matches from the first up to the end of this page.
     */
    private static List<Patient> pageOfMerged(List<Patient> exact, List<Patient> ordinary, int page, int size) {
        Set<UUID> seen = new HashSet<>();
        exact.forEach(p -> seen.add(p.getId()));
        List<Patient> merged = new ArrayList<>(exact);
        ordinary.stream().filter(p -> seen.add(p.getId())).forEach(merged::add);
        long from = (long) page * size;
        if (from >= merged.size()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(merged.subList((int) from, (int) Math.min(from + size, merged.size())));
    }

    /**
     * QA D1274: a single word typed into a picker on its first page, with room
     * left after the name matches, may be the start of an e-mail address.
     */
    private static boolean isEmailFragmentCandidate(String typedName) {
        return typedName != null
            && typedName.length() >= EMAIL_FRAGMENT_MIN_LENGTH
            && typedName.chars().noneMatch(Character::isWhitespace);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isRegisteredInHospital(UUID patientId, UUID hospitalId) {
        return registrationRepository.isPatientRegisteredInHospitalFixed(patientId, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> getMrnForHospital(UUID patientId, UUID hospitalId) {
        return patientRepository.findMrnForHospital(patientId, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientResponseDTO> getPatientsByHospital(UUID hospitalId, Locale locale) {
        List<Patient> patients = patientRepository.findByHospitalId(hospitalId);
        return buildPatientDtos(patients, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PatientResponseDTO> getPatientPageByHospital(UUID hospitalId, Boolean activeOnly, Pageable pageable) {
        Page<Patient> patientPage = patientRepository.findPageByHospitalIdAndActive(hospitalId, activeOnly, pageable);
        List<PatientResponseDTO> mapped = buildPatientDtos(patientPage.getContent(), hospitalId);
        return new org.springframework.data.domain.PageImpl<>(mapped, patientPage.getPageable(), patientPage.getTotalElements());
    }

    /**
     * Backfills missing Patient entities for users with the "patient" role who do not have a Patient record.
     * This method ensures that every user with the patient role has a corresponding Patient entry,
     * using default values for missing information.
     * Useful for data consistency and migration scenarios.
     */
    @Override
    @Transactional
    public void backfillMissingPatients() {
        List<User> users = userRepository.findUsersWithRolePatientButNoPatientEntry();
        for (User user : users) {
            // QA D819: a staff account that also holds PATIENT is never given a
            // patient record here; createPatient would refuse it with a 409.
            if (accountLinkGuard.isStaffAccount(user)) {
                log.warn("[backfillMissingPatients] skipped staff account {}", user.getId());
                continue;
            }
            PatientRequestDTO dto = PatientRequestDTO.builder()
                .userId(user.getId())
                .firstName(Optional.ofNullable(user.getFirstName()).orElse(DEFAULT_UNKNOWN))
                .lastName(Optional.ofNullable(user.getLastName()).orElse(DEFAULT_UNKNOWN))
                .email(user.getEmail())
                .phoneNumberPrimary(Optional.ofNullable(user.getPhoneNumber()).orElse("0000000000"))
                .middleName("-")
                .gender(LOG_UNKNOWN)
                .dateOfBirth(LocalDate.of(1900, 1, 1))
                .address("N/A")
                .emergencyContactName("N/A")
                .emergencyContactPhone("0000000000")
                .emergencyContactRelationship(DEFAULT_UNKNOWN)
                .isActive(true)
                .build();
            // Sonar S6809: route through the proxy so createPatient's
            // own @Transactional is honored. See setSelf docstring.
            self.createPatient(dto, Locale.ENGLISH);
        }
    }

    /**
     * QA D1592: no role check here - the clinician who recorded the birth may
     * not be a registrar; the delivery path (LaborServiceImpl.recordDelivery,
     * at the acting hospital) is the authorization. The identity rules apply.
     */
    @Override
    @Transactional
    public PatientResponseDTO createNewbornPatient(PatientRequestDTO dto, Locale locale) {
        requirePossibleNamesAndPlace(dto, null);
        // The birth date is the delivery's, already refused in the future
        // (NotInClinicalFuture); a baby born today is born today, so the
        // desk rule "before today" (PatientIdentityRules) does not apply.
        if (dto.getDateOfBirth() == null || dto.getDateOfBirth().isAfter(LocalDate.now())) {
            throw new FieldBusinessException("dateOfBirth", "patient.dateOfBirth.notPast");
        }
        return createPatient(dto, locale);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('RECEPTIONIST','HOSPITAL_ADMIN')")
    public PatientResponseDTO createPatientByStaff(PatientRequestDTO dto, Locale locale) {
        // The clinical fields are written by a clinician only.
        return createByStaff(dto, locale, false, writesClinicalFields());
    }

    /**
     * QA D4806 (r82): the desk's registration of a person whose existing account holds staff roles at another
     * hospital. Called by {@code ExistingAccountPatientRegistrationService} only, once the person was identified at
     * the desk and read back the code sent to the account's phone (ExistingAccountLinkGuardTest).
     */
    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('RECEPTIONIST','HOSPITAL_ADMIN')")
    public PatientResponseDTO createPatientOnConfirmedStaffAccount(PatientRequestDTO dto, Locale locale) {
        return createByStaff(dto, locale, true, writesClinicalFields());
    }

    private PatientResponseDTO createByStaff(PatientRequestDTO dto, Locale locale, boolean confirmedStaffAccount,
                                             boolean clinicianWrites) {
        requirePossibleIdentity(dto, null);
        UUID hospitalId = dto.getHospitalId();
        if (hospitalId == null) {
            // QA D1282 (sweep): named, so the form marks the field.
            throw new FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.staffCreateNeedsHospital");
        }
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));

        User user = userRepository.findById(dto.getUserId())
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, dto.getUserId()));

        // QA D819: POST /patients took any userId, so a receptionist's own staff
        // account became a patient's login. A staff account, or one already
        // linked to another record (which used to be re-used silently, the
        // typed fields thrown away: QA D725), is a 409. A second hospital links
        // the existing record through POST /registrations. r81: the account holds a
        // role at this hospital (the registration gave it its PATIENT role here).
        if (confirmedStaffAccount) {
            accountLinkGuard.requireLinkableExistingStaffAccount(user, hospitalId);
        } else {
            accountLinkGuard.requireLinkable(user, null, hospitalId);
        }
        var duplicateDecision = duplicateReview.prepare(dto, hospitalId);
        Patient mapped = patientMapper.toPatient(dto, user);
        if (!clinicianWrites) {
            dropClinicalFields(mapped);
        }
        // The SMS challenge was normalised from the number as typed; compare
        // it with that, not with the hospital's E.164 form stored below, which
        // differs outside Burkina Faso (trunk zero dropped; review round 16).
        String typedPrimaryPhone = mapped.getPhoneNumberPrimary();
        normalizePhones(mapped, hospital);
        var identityChange = prepareNationalUniqueId(mapped, dto.getNationalUniqueId(),
            dto.isAllowNationalUniqueIdDuplicate(), dto.getNationalUniqueIdDuplicateReason());
        var healthCodeChange = prepareNationalHealthCode(mapped, dto.getNationalHealthCode(),
            dto.isAllowNationalHealthCodeDuplicate(), dto.getNationalHealthCodeDuplicateReason());
        Patient patient = patientRepository.save(mapped);
        duplicateReview.record(duplicateDecision, patient);

        // Phone-first: stamp the patient when the desk confirmed an SMS OTP for
        // this exact number. Single-use server-side check — a forged/mismatched
        // challenge id simply leaves the phone unverified.
        if (dto.getPhoneVerificationId() != null
            && patient.getPhoneVerifiedAt() == null
            && phoneVerificationService.consumeVerifiedChallenge(
                dto.getPhoneVerificationId(), typedPrimaryPhone)) {
            patient.setPhoneVerifiedAt(LocalDateTime.now());
            patientRepository.save(patient);
        }

        // The record's active flag is its administrative soft-delete, not the
        // portal account's state: a patient whose account still waits for
        // activation (or who has no e-mail or phone to activate with) is a
        // live record the clinical pickers must find (QA D27, V188).

        ensurePatientRegistration(patient, hospital);

        completeNationalUniqueId(patient, identityChange, hospital.getId());
        completeNationalHealthCode(patient, healthCodeChange, hospital.getId());

        // E9 #56 — see createPatient: free-text allergies become structured rows.
        if (dto.getAllergies() != null && !dto.getAllergies().isBlank()) {
            legacyAllergyTextImporter.importFreeText(patient, hospital, null, dto.getAllergies(),
                LegacyAllergyTextImporter.SOURCE_REGISTRATION);
        }

        if (dto.getInsurance() != null) {
            PatientInsuranceRequestDTO insuranceDTO = dto.getInsurance();
            if (insuranceDTO.getPatientId() == null) {
                insuranceDTO.setPatientId(patient.getId());
            }
            patientInsuranceService.addInsuranceToPatient(insuranceDTO, locale);
        }

        return chartDto(patient, hospital.getId());
    }

    /** QA D1403 + D1414: judged before anything is written; a stored value sent back is not a change. */
    private static void requirePossibleIdentity(PatientRequestDTO dto, Patient stored) {
        requirePossibleNamesAndPlace(dto, stored);
        PatientIdentityRules.requirePossibleBirthDate(dto.getDateOfBirth(), stored == null ? null : stored.getDateOfBirth());
    }

    /** The name, contact and city half of {@link #requirePossibleIdentity}. */
    private static void requirePossibleNamesAndPlace(PatientRequestDTO dto, Patient stored) {
        boolean create = stored == null;
        PatientIdentityRules.requireNameWithLetters(FIELD_FIRST_NAME, dto.getFirstName(), create ? null : stored.getFirstName());
        PatientIdentityRules.requireNameWithLetters(FIELD_LAST_NAME, dto.getLastName(), create ? null : stored.getLastName());
        PatientIdentityRules.requireNameWithLetters(FIELD_MIDDLE_NAME, dto.getMiddleName(), create ? null : stored.getMiddleName());
        // QA D1471: the contact and the city, as on the portal.
        PatientIdentityRules.requireNameWithLetters("emergencyContactName", dto.getEmergencyContactName(),
            create ? null : stored.getEmergencyContactName());
        PatientIdentityRules.requirePlaceWithLetters("city", dto.getCity(), create ? null : stored.getCity());
    }

    private void ensurePatientRegistration(Patient patient, Hospital hospital) {
        // The record's lock before its home is claimed, as on every path that claims one (PatientHome).
        patientRepository.lockByIdUnscoped(patient.getId());
        PatientHospitalRegistration registration = registrationRepository
            .findByPatientIdAndHospitalIdAndActiveTrue(patient.getId(), hospital.getId())
            .orElseGet(() -> {
                String generatedMrn = mrnGenerator.generate(hospital);
                PatientHospitalRegistration reg = new PatientHospitalRegistration();
                reg.setPatient(patient);
                reg.setHospital(hospital);
                reg.setMrn(generatedMrn);
                reg.setActive(true);
                reg.setRegistrationDate(LocalDate.now());
                return registrationRepository.save(reg);
            });

        if (patient.getHospitalRegistrations() != null && !patient.getHospitalRegistrations().contains(registration)) {
            patient.getHospitalRegistrations().add(registration);
        }
        if (hospital.getPatientRegistrations() != null && !hospital.getPatientRegistrations().contains(registration)) {
            hospital.getPatientRegistrations().add(registration);
        }

        if (!com.example.hms.service.support.PatientHome.claimIfNone(patient, hospital)
            && hospital.getId() != null && hospital.getId().equals(patient.getHospitalId())
            && patient.getOrganizationId() == null && hospital.getOrganization() != null) {
            // The record's own home hospital stamps its organisation, as before; another hospital never does.
            patient.setOrganizationId(hospital.getOrganization().getId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    @SuppressWarnings("java:S3776")
    public List<PatientResponseDTO> lookupPatients(String identifier, String email, String phone, String username, String mrn,
                                                   UUID hospitalId, Locale locale) {
        final String normEmail = email != null ? email.trim().toLowerCase() : null;
        final String normIdentifier = identifier != null ? identifier.trim() : null;
        final String normPhone = phone != null ? phone.trim() : null;
        final String normUsername = username != null ? username.trim() : null;
        final String normMrn = mrn != null ? mrn.trim() : null;

        List<Patient> results;
        // Found by a phone number or an e-mail address: kept for the caller's own organisation only, below.
        boolean byContact = false;
        if (normEmail != null && !normEmail.isBlank()) {
            // Exact match only: candidates are searched across hospitals (then filtered to the caller's), so a
            // substring email match would let any staff role enumerate other
            // hospitals' patients two characters at a time.
            results = patientRepository.findAllByEmailIgnoreCase(normEmail);
            byContact = true;
        } else if (normUsername != null && !normUsername.isBlank()) {
            results = patientRepository.findByUserUsername(normUsername).map(List::of).orElse(List.of());
        } else if (normPhone != null && !normPhone.isBlank()) {
            results = findByPhone(normPhone, callingCodeAt(hospitalId));
            byContact = true;
        } else if (normMrn != null && !normMrn.isBlank()) {
            results = patientRepository.findByMrn(normMrn);
        } else if (normIdentifier != null && PatientMatchKeys.birthDate(normIdentifier) != null) {
            // QA D1274 (round 27): the pickers send a typed birth date here too;
            // it was read as a phone number and found nobody. A date is not an
            // identifier, so it is looked up in the caller's scope only (the
            // tenant clause of the search), never across hospitals.
            results = patientRepository.searchPatientsExtended(null, null,
                PatientMatchKeys.birthDateKey(normIdentifier), null, null, hospitalId, null,
                PageRequest.of(0, LOOKUP_BIRTH_DATE_LIMIT)).getContent();
        } else if (normIdentifier != null && !normIdentifier.isBlank()) {
            // QA D942: only an identifier written like a phone number is
            // looked up as one; an e-mail or an MRN with digits never is.
            List<Patient> phoneHits = PatientMatchKeys.looksLikePhone(normIdentifier)
                ? findByPhone(normIdentifier, callingCodeAt(hospitalId)) : List.of();
            if (!phoneHits.isEmpty()) {
                results = phoneHits;
                byContact = true;
            } else {
                // Exact email match — see the email branch above for why no substring.
                // Every holder, as the email branch: relatives share an address, and the
                // first one may be registered only at another hospital, which the scope
                // filter below drops, hiding this hospital's patient (residual #13 class).
                List<Patient> emailHits = patientRepository.findAllByEmailIgnoreCase(normIdentifier);
                if (!emailHits.isEmpty()) {
                    results = emailHits;
                    byContact = true;
                } else {
                    results = patientRepository.findByUserUsername(normIdentifier).map(List::of).orElse(List.of());
                }

                if (results.isEmpty()) {
                    results = patientRepository.findByMrn(normIdentifier);
                }
            }
        } else {
            results = List.of();
        }

        // SECURITY (QA D69): the lookup finds candidates across every hospital, but only a
        // patient registered at the caller's hospital may be returned — the full record
        // (contact, allergies, emergency contact) is never shown to another tenant. The
        // privacy-minimal cross-hospital match lives at /patients/registration-match.
        // A null hospital is the super-admin's global view only: the resolver refuses
        // (requireActiveHospitalId throws) for a caller with no hospital at all.
        UUID scopeHospitalId = hospitalId != null ? hospitalId : roleValidator.requireActiveHospitalId();
        if (scopeHospitalId == null) {
            return buildPatientDtos(results, null);
        }
        List<Patient> scopedResults = results.stream()
            .filter(p -> registrationRepository.existsByPatientIdAndHospitalId(p.getId(), scopeHospitalId))
            // QA D903: map at the hospital the filter used, so the MRN is THIS hospital's (the
            // mapper falls back to any hospital's MRN when given no scope) and the D504
            // sharing opt-out is applied — never the unscoped view of a scoped read.
            .toList();
        if (byContact) {
            scopedResults = ofTheCallersOrganisation(scopedResults, scopeHospitalId);
        }
        return buildPatientDtos(scopedResults, scopeHospitalId);
    }

    /**
     * The records of the organisation of {@code hospitalId} among {@code found}: what a lookup by phone number or
     * e-mail address answers. A hospital of another organisation reads those masked, so a record found by one of
     * them would confirm a value its caller is not shown ({@code PatientContactMatch}, the same rule for every
     * search). Fails closed: a record the boundary does not confirm is left out.
     */
    private List<Patient> ofTheCallersOrganisation(List<Patient> found, UUID hospitalId) {
        if (found.isEmpty()) {
            return found;
        }
        if (organisationBoundary == null) {
            return List.of();
        }
        Set<UUID> foreign = organisationBoundary.foreignAmong(found.stream().map(Patient::getId).toList(), hospitalId);
        return found.stream().filter(patient -> !foreign.contains(patient.getId())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, UUID hospitalId) {
        return registrationMatches(email, phone, null, null, null, null, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, String firstName,
                                                              String lastName, java.time.LocalDate dateOfBirth,
                                                              UUID hospitalId) {
        return registrationMatches(email, phone, firstName, lastName, dateOfBirth, null, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, String firstName,
                                                              String lastName, java.time.LocalDate dateOfBirth,
                                                              String nationalUniqueId, UUID hospitalId) {
        return registrationMatches(email, phone, firstName, lastName, dateOfBirth, nationalUniqueId, hospitalId);
    }

    /** Every registration-match entry point, inside the caller's read-only transaction. */
    private List<RegistrationMatchDTO> registrationMatches(String email, String phone, String firstName,
                                                           String lastName, java.time.LocalDate dateOfBirth,
                                                           String nationalUniqueId, UUID hospitalId) {
        // Asked for a hospital, or not at all: the rules below (whose record, its identity, the patient's sharing,
        // the desk's budget) are a registering hospital's, so a view with none (a super-admin's global view)
        // proposes nobody and looks nobody up.
        if (hospitalId == null) {
            return List.of();
        }
        final String normEmail = email != null ? email.trim().toLowerCase(Locale.ROOT) : null;
        final String normPhone = phone != null ? phone.trim() : null;

        // LinkedHashMap keeps phone hits (the primary identifier in practice) ahead of email hits.
        Map<UUID, RegistrationMatchDTO> matches = new LinkedHashMap<>();
        Map<UUID, Patient> matched = new LinkedHashMap<>();
        if (normPhone != null && !normPhone.isBlank()) {
            findByPhone(normPhone, callingCodeAt(hospitalId)).forEach(p -> {
                matched.putIfAbsent(p.getId(), p);
                matches.putIfAbsent(p.getId(), toRegistrationMatch(p, hospitalId, "PHONE"));
            });
        }
        if (normEmail != null && !normEmail.isBlank()) {
            patientRepository.findAllByEmailIgnoreCase(normEmail).forEach(p -> {
                matched.putIfAbsent(p.getId(), p);
                matches.putIfAbsent(p.getId(), toRegistrationMatch(p, hospitalId, "EMAIL"));
            });
        }
        boolean identityGiven = PatientMatchKeys.foldName(firstName) != null
            && PatientMatchKeys.foldName(lastName) != null && dateOfBirth != null;
        if (!identityGiven) {
            return otherOrganisationsOnlyOnTheirIdentity(matches, matched, firstName, lastName, dateOfBirth,
                normPhone, nationalUniqueId, hospitalId);
        }
        // QA D1061: a phone or e-mail match says whether it is the same person.
        matched.forEach((id, p) -> matches.get(id).setSameIdentity(
            PatientMatchKeys.sameIdentity(p, firstName, lastName, dateOfBirth)));
        // QA D1064: the same name and date of birth at another hospital of the
        // organisation is proposed even with another phone, so a second
        // identity is not created in the same organisation. Kept inside the
        // organisation: a name and a date of birth are not a key across tenants.
        UUID organizationId = organizationOf(hospitalId);
        if (organizationId != null) {
            patientRepository.findByDateOfBirthInOrganization(dateOfBirth, organizationId).stream()
                .filter(p -> PatientMatchKeys.sameIdentity(p, firstName, lastName, dateOfBirth))
                .forEach(p -> matches.computeIfAbsent(p.getId(), id -> {
                    RegistrationMatchDTO match = toRegistrationMatch(p, hospitalId, "IDENTITY");
                    match.setSameIdentity(true);
                    return match;
                }));
        }
        // With the names and date of birth, the national ID typed names its holder wherever they are registered;
        // proposed only when it is the same person (and, for another organisation, on the rule below).
        nationalUniqueIdHolders(nationalUniqueId).stream()
            .filter(p -> PatientMatchKeys.sameIdentity(p, firstName, lastName, dateOfBirth))
            .forEach(p -> {
                matched.putIfAbsent(p.getId(), p);
                matches.computeIfAbsent(p.getId(), id -> {
                    RegistrationMatchDTO match = toRegistrationMatch(p, hospitalId, "IDENTITY");
                    match.setSameIdentity(true);
                    return match;
                });
            });
        return otherOrganisationsOnlyOnTheirIdentity(matches, matched, firstName, lastName, dateOfBirth,
            normPhone, nationalUniqueId, hospitalId);
    }

    /** The records holding the national ID typed, by its keyed hash (unscoped: the caller decides what it shows). */
    private List<Patient> nationalUniqueIdHolders(String typed) {
        if (typed == null || typed.isBlank()) {
            return List.of();
        }
        String canonical;
        List<String> hashes;
        try {
            canonical = com.example.hms.security.PatientNationalUniqueId.normalize(typed);
            hashes = com.example.hms.security.PatientNationalUniqueId.candidates(canonical);
        } catch (FieldBusinessException notAnIdentifierOrNoIndex) {
            return List.of();
        }
        Map<UUID, Patient> holders = new LinkedHashMap<>();
        for (String hash : hashes) {
            patientRepository.findAllByNationalUniqueIdHash(hash).stream()
                .filter(p -> com.example.hms.security.PatientNationalUniqueId.matches(canonical, p.getNationalUniqueId()))
                .forEach(p -> holders.putIfAbsent(p.getId(), p));
        }
        return List.copyOf(holders.values());
    }

    /**
     * A record whose home is another organisation than the registering hospital's is proposed only on the identity
     * a link would need ({@link com.example.hms.service.support.CrossOrganisationIdentity}: the names and date of
     * birth, and a phone or national ID, every one typed matching it) and while the patient shares their record
     * across hospitals. Otherwise it is left out, so the answer is the one for no match at all.
     *
     * <p>Every check asked with a complete identity takes one place in the desk's duplicate-check budget
     * ({@code DeskAccountLookupThrottle#reserveMatchCheck}, its own budget, apart from the links'), before any
     * candidate is looked at, whether it proposes such a record or not and whether or not anyone holds what was
     * typed; past that budget no such record is proposed, and the answer is again the one for no match. A form still
     * being filled in is not counted. A record proposed this way always gives the same reason, {@value #CROSS_ORGANISATION_MATCH}.</p>
     */
    private List<RegistrationMatchDTO> otherOrganisationsOnlyOnTheirIdentity(
            Map<UUID, RegistrationMatchDTO> matches, Map<UUID, Patient> matched, String firstName, String lastName,
            java.time.LocalDate dateOfBirth, String phone, String nationalUniqueId, UUID hospitalId) {
        boolean identityComplete = PatientMatchKeys.foldName(firstName) != null
            && PatientMatchKeys.foldName(lastName) != null && dateOfBirth != null
            && ((phone != null && !phone.isBlank()) || (nationalUniqueId != null && !nationalUniqueId.isBlank()));
        UUID deskUserId = currentPrincipalUserId();
        // The check takes its place in the desk's budget before any candidate is looked at, in one step with the
        // budget's own check, so checks running at once cannot pass it together. No budget, no desk user: no place.
        boolean reserved = identityComplete && lookupThrottle != null && lookupThrottle.reserveMatchCheck(deskUserId);
        if (identityComplete && !reserved && lookupThrottle != null) {
            lookupThrottle.auditMatchLimited(deskUserId, hospitalId);
        }
        // Whose record each candidate is, confirmed by the boundary; any it does not confirm is another's.
        Set<UUID> foreign = matches.isEmpty() ? Set.of()
            : organisationBoundary == null ? Set.copyOf(matches.keySet())
            : organisationBoundary.foreignAmong(matches.keySet(), hospitalId);
        String callingCode = foreign.isEmpty() ? null : callingCodeAt(hospitalId);
        List<RegistrationMatchDTO> kept = new ArrayList<>();
        // Another organisation's records come after this organisation's, in patient-id order: the order in which
        // they were found (by phone, by e-mail, by identity) would tell which typed contact is theirs.
        List<RegistrationMatchDTO> keptForeign = new ArrayList<>();
        for (Map.Entry<UUID, RegistrationMatchDTO> entry : matches.entrySet()) {
            if (!foreign.contains(entry.getKey())) {
                kept.add(entry.getValue());
                continue;
            }
            Patient patient = matched.get(entry.getKey());
            boolean shown = reserved && patient != null
                && !com.example.hms.service.support.CrossOrganisationIdentity.matchedOn(patient, firstName, lastName,
                    dateOfBirth, phone, nationalUniqueId, null, callingCode, null).isEmpty()
                && sharingOptOuts != null && !sharingOptOuts.existsByPatient_IdAndRevokedAtIsNull(patient.getId());
            if (shown) {
                // One reason, whatever else was typed: which contact found the record is not told across
                // organisations.
                entry.getValue().setSameIdentity(true);
                entry.getValue().setMatchedOn(CROSS_ORGANISATION_MATCH);
                keptForeign.add(entry.getValue());
            }
        }
        keptForeign.sort(java.util.Comparator.comparing(RegistrationMatchDTO::getPatientId,
            java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        kept.addAll(keptForeign);
        return List.copyOf(kept);
    }

    /**
     * QA D942: the patients a typed number names, however either side was
     * written ("+22670001002", "70 00 10 02", "70001002"). A number with all
     * eight national digits matches on them; anything shorter is not specific
     * enough to name a subscriber and only matches a number stored exactly so.
     */
    private List<Patient> findByPhone(String typed, String callingCode) {
        String key = PatientMatchKeys.phoneKey(typed);
        if (PatientMatchKeys.isSubscriberKey(key)) {
            // The eight digits narrow the candidates; the full number decides.
            return patientRepository.findAllByPhoneSubscriber("%" + key,
                    PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream()
                .filter(p -> PatientMatchKeys.samePhone(p.getPhoneNumberPrimary(), typed, callingCode)
                    || PatientMatchKeys.samePhone(p.getPhoneNumberSecondary(), typed, callingCode))
                .toList();
        }
        String exact = typed == null ? null : typed.trim();
        if (exact == null || exact.isEmpty()) {
            return List.of();
        }
        // Every holder, as the subscriber branch returns: a number may be
        // shared, and the match used to list them all (review round 10).
        Map<UUID, Patient> holders = new LinkedHashMap<>();
        Stream.concat(patientRepository.findAllByPhoneNumberPrimary(exact).stream(),
                patientRepository.findAllByPhoneNumberSecondary(exact).stream())
            .forEach(p -> holders.putIfAbsent(p.getId(), p));
        return List.copyOf(holders.values());
    }

    private RegistrationMatchDTO toRegistrationMatch(Patient patient, UUID hospitalId, String matchedOn) {
        int hospitalCount = patient.getHospitalRegistrations() == null ? 0
            : (int) patient.getHospitalRegistrations().stream()
                .filter(reg -> reg != null && reg.isActive())
                .count();
        // ANY registration row (active or not) counts as "already here": the
        // POST /registrations duplicate guard rejects on any row, so offering a
        // Link button for a deactivated registration would dead-end in a 409.
        boolean alreadyRegisteredHere = hospitalId != null
            && patient.getHospitalRegistrations() != null
            && patient.getHospitalRegistrations().stream()
                .anyMatch(reg -> reg != null && reg.getHospital() != null
                    && hospitalId.equals(reg.getHospital().getId()));
        return RegistrationMatchDTO.builder()
            .patientId(patient.getId())
            .fullName(patient.getFullName())
            .birthYear(patient.getDateOfBirth() != null ? patient.getDateOfBirth().getYear() : null)
            .gender(patient.getGender())
            .maskedPhone(maskPhone(patient.getPhoneNumberPrimary()))
            .maskedEmail(maskEmail(patient.getEmail()))
            .hospitalCount(hospitalCount)
            .alreadyRegisteredHere(alreadyRegisteredHere)
            .matchedOn(matchedOn)
            .build();
    }

    /** Display-safe phone: keep a leading '+' and the last two digits, mask the rest. */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) return null;
        String trimmed = phone.trim();
        if (trimmed.length() <= 4) return "••••";
        boolean plus = trimmed.startsWith("+");
        String last = trimmed.substring(trimmed.length() - 2);
        int maskedCount = trimmed.length() - 2 - (plus ? 1 : 0);
        return (plus ? "+" : "") + "•".repeat(Math.max(0, maskedCount)) + last;
    }

    /** Display-safe email: first character + mask + full domain ({@code j•••@example.com}). */
    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) return null;
        String trimmed = email.trim();
        int at = trimmed.indexOf('@');
        if (at <= 0) return "•••";
        return trimmed.charAt(0) + "•••" + trimmed.substring(at);
    }

    @Override
    @Transactional(readOnly = true)
    @SuppressWarnings("java:S3776")
    public PatientTimelineResponseDTO getDoctorTimeline(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        PatientTimelineAccessRequestDTO request
    ) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.timelinePatientRequired");
        }
        if (hospitalId == null) {
            throw new BusinessException("patient.r7.timelineHospitalRequired");
        }
        if (assignment == null || assignment.getId() == null) {
            throw new BusinessException("patient.r7.assignmentRequired");
        }
        if (assignment.getHospital() == null || !Objects.equals(assignment.getHospital().getId(), hospitalId)) {
            throw new BusinessException("patient.r7.assignmentHospitalMismatch");
        }
        if (request == null) {
            throw new BusinessException("patient.r7.timelinePayloadRequired");
        }

        String reason = normalizeAccessReason(request.getAccessReason());
        if (reason == null) {
            throw new com.example.hms.exception.FieldBusinessException("accessReason", "patient.r7.accessReasonRequired");
        }

        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));

        if (!registrationRepository.isPatientRegisteredInHospitalFixed(patientId, hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }

        boolean includeSensitive = Boolean.TRUE.equals(request.getIncludeSensitiveData());
        int limit = resolveTimelineLimit(request.getMaxEvents());
        Set<String> categoryFilters = normalizeCategoryFilters(request.getCategories());

        // E8 #49 — the acting hospital plus, when the flag is on and a
        // treatment relationship exists, the other hospitals that permit
        // disclosure. Flag off => a one-element set => today's behaviour.
        Set<UUID> readableHospitalIds =
            recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        // E9 #62 — a live break-the-glass session unlocks the foreign sensitive
        // rows the D3 rule withholds; the ledger rows name the session.
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, hospitalId);
        // E9 #64 — what D3 withholds is counted per hospital and department,
        // so the chart can say "Dossier restreint" and offer the declaration.
        WithheldRows withheld = new WithheldRows();

        List<PatientTimelineEntryDTO> aggregatedEntries = new ArrayList<>();
        aggregatedEntries.addAll(collectEncounterEntries(patientId, readableHospitalIds, hospitalId, categoryFilters, unlocked, withheld));
        aggregatedEntries.addAll(collectPrescriptionEntries(patientId, readableHospitalIds, hospitalId, categoryFilters, unlocked, withheld));
        // #751 - the lab rows that surface only because this hospital's own
        // laboratory performed them are a disclosure of their own, accounted
        // apart from the treatment relationship's and never in both.
        Set<String> performedHereLabEntryIds = new LinkedHashSet<>();
        aggregatedEntries.addAll(collectLabResultEntries(patientId, readableHospitalIds, hospitalId, categoryFilters,
            unlocked, withheld, performedHereLabEntryIds));
        // Not widened: allergies attach to patient + hospital with no encounter
        // link, so #51's category cannot be resolved for them. A row whose
        // category nobody can determine must not travel. Tracked as standing
        // platform debt. Imaging and surgical history read the readable set
        // (E9 #59d, #59a); a foreign row the heuristic marks sensitive is withheld.
        aggregatedEntries.addAll(collectAllergyEntries(patientId, hospitalId, categoryFilters));
        aggregatedEntries.addAll(collectImagingEntries(patientId, readableHospitalIds, hospitalId, categoryFilters, unlocked));
        aggregatedEntries.addAll(collectProcedureEntries(patientId, readableHospitalIds, hospitalId, categoryFilters));
        // QA D959: the rest of the visit (acting hospital's rows; see VisitTimelineRows).
        aggregatedEntries.addAll(visitTimelineRows.collect(patientId, hospitalId, categoryFilters));

        recordCrossHospitalDisclosure(patientId, hospitalId, requesterUserId, assignment, aggregatedEntries,
            performedHereLabEntryIds);

        // QA D1380 (D1347 class): every entry is counted and paged on a total
        // order (time, then category, then entry id), so a page neither
        // repeats nor skips one; the newest 50 used to be the "total".
        List<PatientTimelineEntryDTO> matching = aggregatedEntries.stream()
            .filter(entry -> includeSensitive || !entry.isSensitive())
            .sorted(Comparator.comparing(
                    PatientTimelineEntryDTO::getOccurredAt,
                    Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PatientTimelineEntryDTO::getCategory, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(PatientTimelineEntryDTO::getEntryId, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
        int page = request.getPage() == null ? 0 : Math.max(0, request.getPage());
        List<PatientTimelineEntryDTO> entries = matching.stream()
            .skip((long) page * limit)
            .limit(limit)
            .toList();

        List<String> sensitiveCategories = entries.stream()
            .filter(PatientTimelineEntryDTO::isSensitive)
            .map(PatientTimelineEntryDTO::getCategory)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        PatientTimelineResponseDTO response = PatientTimelineResponseDTO.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .patientName(resolvePatientName(patient))
            .dateOfBirth(patient.getDateOfBirth())
            .accessReason(reason)
            .entries(entries)
            .sensitiveCategories(sensitiveCategories)
            .containsSensitiveData(!sensitiveCategories.isEmpty())
            // QA D504 (round 2): the allergy entries above omit other hospitals' rows; say so.
            .allergiesWithheld(shouldIncludeCategory(categoryFilters, CATEGORY_ALLERGY)
                && com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
                    patientAllergyRepository, recordAccessPolicy, currentPrincipalUserId(), patientId, hospitalId))
            // QA D504: every other category is narrowed the same way; say so too.
            .recordsWithheld(recordAccessPolicy.foreignRowsWithheld(currentPrincipalUserId(), patientId, hospitalId))
            .totalEntries(matching.size())
            .page(page)
            .pageSize(limit)
            .restrictedRows(withheld.summaries())
            .generatedAt(LocalDateTime.now())
            .build();

        // The audit counts the entries this read SHOWED (the page), as before.
        logTimelineAudit(patient, requesterUserId, assignment, reason, includeSensitive, entries.size());
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    @SuppressWarnings("java:S3776")
    public DoctorPatientRecordDTO getDoctorRecord(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        DoctorPatientRecordRequestDTO request
    ) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.doctorRecordPatientRequired");
        }
        if (request == null) {
            throw new BusinessException("patient.r7.doctorRecordPayloadRequired");
        }

        UUID resolvedHospitalId = hospitalId != null ? hospitalId : request.getHospitalId();
        if (resolvedHospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.doctorRecordHospitalRequired");
        }
        if (request.getHospitalId() != null && !Objects.equals(request.getHospitalId(), resolvedHospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.requestHospitalMismatch");
        }
        if (assignment == null || assignment.getId() == null) {
            throw new BusinessException("patient.r7.assignmentRequired");
        }
        if (assignment.getHospital() == null || !Objects.equals(assignment.getHospital().getId(), resolvedHospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.assignmentHospitalMismatch");
        }

        String reason = normalizeAccessReason(request.getAccessReason());
        if (reason == null) {
            throw new com.example.hms.exception.FieldBusinessException("accessReason", "patient.r7.accessReasonRequired");
        }

        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));

        if (!registrationRepository.isPatientRegisteredInHospitalFixed(patientId, resolvedHospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }

        boolean includeSensitive = Boolean.TRUE.equals(request.getIncludeSensitiveData());
        int maxItems = resolveTimelineLimit(request.getMaxItems());
        int notesLimit = resolveNotesLimit(request.getNotesLimit(), maxItems);

        PatientResponseDTO patientDto = chartDto(patient, resolvedHospitalId);
        String hospitalMrn = patientRepository.findMrnForHospital(patientId, resolvedHospitalId)
            .orElseGet(() -> patient.getMrnForHospital(resolvedHospitalId));

        Set<String> sensitiveSections = new LinkedHashSet<>();

        List<PatientAllergyResponseDTO> allergies = collectDoctorRecordAllergies(
            patientId,
            resolvedHospitalId,
            includeSensitive,
            maxItems,
            sensitiveSections
        );
        // E9 #59 — the doctor record follows the patient: one readable set for
        // the whole record, every collector reads across it, and the reach of
        // the whole record is accounted once at the end.
        Set<UUID> readableHospitalIds =
            recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, resolvedHospitalId);
        // E9 #62 — a live break-the-glass session unlocks the foreign sensitive
        // rows every collector below withholds (D3); the ledger names the session.
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, resolvedHospitalId);
        // What a visit produced follows the visit: withheld with it, unlocked with it.
        RestrictedVisitScope restricted = RestrictedVisitScope.of(
            recordAccessPolicy.withheldVisits(requesterUserId, patientId, resolvedHospitalId));
        List<PrescriptionResponseDTO> medications = collectDoctorRecordMedications(
            patientId,
            resolvedHospitalId,
            readableHospitalIds,
            unlocked,
            includeSensitive,
            maxItems,
            sensitiveSections,
            restricted
        );
        // #751 - the lab section's only foreign rows are the ones this
        // hospital's laboratory performed; they are accounted on their own.
        Map<String, Long> performedHereLabReach = new HashMap<>();
        List<LabResultResponseDTO> labResults = collectDoctorRecordLabResults(
            patientId,
            resolvedHospitalId,
            includeSensitive,
            maxItems,
            sensitiveSections,
            performedHereLabReach,
            restricted
        );
        ImagingBundle imagingBundle = collectDoctorRecordImaging(
            patientId,
            resolvedHospitalId,
            readableHospitalIds,
            unlocked,
            includeSensitive,
            maxItems,
            sensitiveSections
        );
        List<NursingNoteResponseDTO> notes = collectDoctorRecordNursingNotes(
            patientId,
            resolvedHospitalId,
            readableHospitalIds,
            unlocked,
            includeSensitive,
            notesLimit,
            sensitiveSections
        );
        MedicalHistoryBundle medicalHistory = collectDoctorRecordMedicalHistory(
            patientId,
            resolvedHospitalId,
            readableHospitalIds,
            unlocked,
            includeSensitive,
            maxItems
        );
        if (medicalHistory.sensitive()) {
            sensitiveSections.add(SECTION_MEDICAL_HISTORY);
        }

        List<PatientTimelineEntryDTO> recentEncounters = collectRecentEncounterSummaries(
            patientId,
            resolvedHospitalId,
            includeSensitive,
            maxItems
        );
        if (recentEncounters.stream().anyMatch(PatientTimelineEntryDTO::isSensitive)) {
            sensitiveSections.add(SECTION_ENCOUNTERS);
        }

        DoctorPatientRecordDTO response = DoctorPatientRecordDTO.builder()
            .patientId(patientId)
            .hospitalId(resolvedHospitalId)
            .patientName(resolvePatientName(patient))
            .hospitalMrn(hospitalMrn)
            .dateOfBirth(patient.getDateOfBirth())
            .accessReason(reason)
            .generatedAt(LocalDateTime.now())
            .patient(patientDto)
            .allergies(allergies)
            .medications(medications)
            .labResults(labResults)
            .imagingOrders(imagingBundle.orders())
            .imagingReports(imagingBundle.reports())
            .notes(notes)
            .recentEncounters(recentEncounters)
            .problems(medicalHistory.problems())
            .surgicalHistory(medicalHistory.surgicalHistory())
            .advanceDirectives(medicalHistory.advanceDirectives())
            .containsSensitiveData(!sensitiveSections.isEmpty())
            .sensitiveSections(List.copyOf(sensitiveSections))
            .build();

        logDoctorRecordAudit(patient, requesterUserId, assignment, reason, includeSensitive, response, sensitiveSections);
        Map<String, Long> reach = new HashMap<>();
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            allergies.stream().map(PatientAllergyResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            medications.stream().map(PrescriptionResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            medicalHistory.problems().stream().map(PatientProblemResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            medicalHistory.surgicalHistory().stream().map(PatientSurgicalHistoryResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            medicalHistory.advanceDirectives().stream().map(AdvanceDirectiveResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            notes.stream().map(NursingNoteResponseDTO::getHospitalId).toList(), resolvedHospitalId));
        CrossHospitalReachRecorder.merge(reach, imagingBundle.reach());
        recordCrossHospitalReach(patientId, resolvedHospitalId, requesterUserId, assignment, reach,
            "Cross-hospital doctor record read on the treatment relationship");
        recordCrossHospitalReach(patientId, resolvedHospitalId, requesterUserId, assignment, performedHereLabReach,
            CrossHospitalReachRecorder.LAB_RESULT_PERFORMED_HERE_DESCRIPTION);
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientAllergyResponseDTO> getPatientAllergies(UUID patientId, UUID hospitalId, UUID requesterUserId) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.allergyListPatientRequired");
        }
        if (hospitalId == null) {
            throw new BusinessException("patient.r7.allergyListHospitalRequired");
        }
        if (requesterUserId == null) {
            throw new BusinessException("patient.r7.allergyListRequesterRequired");
        }
        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));

        if (!registrationRepository.isPatientRegisteredInHospitalFixed(patientId, hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }

        LinkedHashSet<String> sensitiveSections = new LinkedHashSet<>();
        List<PatientAllergyResponseDTO> allergies = collectDoctorRecordAllergies(
            patient.getId(),
            hospitalId,
            true,
            Integer.MAX_VALUE,
            sensitiveSections
        );
        // E9 #53/#56 — every cross-hospital read is accounted: one RECORD_SHARE
        // per source hospital whose rows were surfaced here.
        Map<String, Long> reach = allergies.stream()
            .filter(a -> a.getHospitalId() != null && !hospitalId.equals(a.getHospitalId()))
            .collect(Collectors.groupingBy(a -> a.getHospitalId().toString(), Collectors.counting()));
        recordCrossHospitalReach(patientId, hospitalId, requesterUserId, null, reach,
            "Cross-hospital allergy read on the treatment relationship");
        return allergies;
    }

    @Override
    @Transactional
    public PatientAllergyResponseDTO createPatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        PatientAllergyRequestDTO request
    ) {
        if (request == null) {
            throw new BusinessException("patient.r7.allergyPayloadRequired");
        }
        UUID effectiveHospitalId = request.getHospitalId() != null ? request.getHospitalId() : hospitalId;
        if (effectiveHospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.allergyAddHospitalRequired");
        }

        Patient patient = fetchPatient(patientId);
        Hospital hospitalEntity = fetchHospital(effectiveHospitalId);
        ensurePatientRegistered(patient.getId(), hospitalEntity.getId());
        Staff staff = resolveStaffContext(requesterUserId, hospitalEntity.getId());

        PatientAllergy allergy = new PatientAllergy();
        allergy.setPatient(patient);
        allergy.setHospital(hospitalEntity);
        allergy.setRecordedBy(staff);
        allergy.setActive(true);
        patientAllergyMapper.updateEntityFromRequest(request, allergy);
        enforceAllergyDisplay(allergy.getAllergenDisplay());
        refuseActiveDuplicate(allergy, hospitalEntity.getId());
        if (allergy.getRecordedDate() == null) {
            allergy.setRecordedDate(LocalDate.now());
        }
        if (allergy.getVerificationStatus() == null) {
            allergy.setVerificationStatus(AllergyVerificationStatus.UNCONFIRMED);
        }
        patientAllergyRepository.save(allergy);
        allergySummarySync.refresh(allergy.getPatient());
        logAllergyMutation("CREATED", patientId, hospitalEntity.getId(), allergy.getId(), requesterUserId, allergy, null);
        return patientAllergyMapper.toResponseDto(allergy);
    }

    @Override
    @Transactional
    public PatientAllergyResponseDTO updatePatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID allergyId,
        UUID requesterUserId,
        PatientAllergyRequestDTO request
    ) {
        if (request == null) {
            throw new BusinessException("patient.r7.allergyPayloadRequired");
        }
        UUID effectiveHospitalId = request.getHospitalId() != null ? request.getHospitalId() : hospitalId;
        if (effectiveHospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.allergyUpdateHospitalRequired");
        }
        PatientAllergy allergy = loadPatientAllergy(patientId, effectiveHospitalId, allergyId);
        Staff staff = resolveStaffContext(requesterUserId, effectiveHospitalId);
        if (allergy.getRecordedBy() == null) {
            allergy.setRecordedBy(staff);
        }
        // QA D1242 (round 25): an edit is not a way around the deactivation's
        // reason and trace; set active again, the entry drops the old stamp.
        if (Boolean.FALSE.equals(request.getActive()) && allergy.isActive()) {
            throw new FieldBusinessException("active", "patient.r25.allergyDeactivateNeedsReason");
        }
        boolean reactivated = Boolean.TRUE.equals(request.getActive()) && !allergy.isActive();
        // Review of #1833: active:true on an inactive row is also what a dialog opened before
        // someone else deactivated the allergy sends with an unrelated edit. Applying it would
        // undo that deactivation and erase its reason, author and time. Reactivation is stated
        // (reactivate:true); without it the whole edit is refused and nothing is saved, so the
        // user sees the row as it is now.
        if (reactivated && !Boolean.TRUE.equals(request.getReactivate())) {
            throw new FieldBusinessException("active", "patient.r117.allergyDeactivatedMeanwhile");
        }
        if (reactivated) {
            allergy.setDeactivationReason(null);
            allergy.setDeactivatedAt(null);
            allergy.setDeactivatedByUserId(null);
        }
        boolean countedBefore = allergy.countsAsCurrent();
        AllergyVerificationStatus statusBefore = allergy.getVerificationStatus();
        patientAllergyMapper.updateEntityFromRequest(request, allergy);
        String stoppedCountingFor = stopCountingWithItsReason(allergy, request, countedBefore, reactivated, requesterUserId);
        enforceAllergyDisplay(allergy.getAllergenDisplay());
        refuseActiveDuplicate(allergy, effectiveHospitalId);
        if (allergy.getRecordedDate() == null) {
            allergy.setRecordedDate(LocalDate.now());
        }
        patientAllergyRepository.save(allergy);
        allergySummarySync.refresh(allergy.getPatient());
        describeAllergyStatusChange(patientId, allergy, statusBefore, countedBefore, reactivated);
        logAllergyMutation(stoppedCountingFor != null ? "DEACTIVATED" : "UPDATED", patientId, effectiveHospitalId,
            allergy.getId(), requesterUserId, allergy, stoppedCountingFor);
        return patientAllergyMapper.toResponseDto(allergy);
    }

    /**
     * QA r117 (RT-N), the D1242 class: a refuted or entered-in-error allergy counts for no check
     * ({@code PatientAllergy#countsAsCurrent}), so an edit that puts one of those two statuses on a
     * current allergy ends every prescribing, dispensing, administration and renewal stop for it.
     * That is a deactivation and is kept as one: it needs the written reason, and the row is
     * deactivated with the reason, its author and the time. An edit cannot reactivate a row and
     * leave it under one of those statuses either: it would be active and count for nothing, with
     * no reason kept. A row already in that state (recorded before this rule) is edited as it is.
     *
     * @return the reason the row stopped counting for, or null when this edit did not stop it
     */
    private String stopCountingWithItsReason(PatientAllergy allergy, PatientAllergyRequestDTO request,
                                             boolean countedBefore, boolean reactivated, UUID requesterUserId) {
        AllergyVerificationStatus status = allergy.getVerificationStatus();
        boolean notThePatients = status == AllergyVerificationStatus.REFUTED
            || status == AllergyVerificationStatus.ENTERED_IN_ERROR;
        if (!notThePatients) {
            return null;
        }
        if (reactivated) {
            throw new FieldBusinessException("verificationStatus", "patient.r117.allergyReactivateNeedsStatus");
        }
        if (!countedBefore) {
            return null;
        }
        String reason = normalizeChangeReason(request.getReason());
        if (reason == null) {
            throw new FieldBusinessException("reason", "patient.r117.allergyNotCurrentNeedsReason");
        }
        allergy.setActive(false);
        stampDeactivation(allergy, reason, requesterUserId);
        return reason;
    }

    /** Why, when and by whom a row was deactivated: the trace of « Deactivate », and of an edit that stops it counting. */
    private static void stampDeactivation(PatientAllergy allergy, String reason, UUID requesterUserId) {
        allergy.setDeactivationReason(reason.length() > 500 ? reason.substring(0, 500) : reason);
        allergy.setDeactivatedAt(LocalDateTime.now(java.time.ZoneId.systemDefault()));
        allergy.setDeactivatedByUserId(requesterUserId);
    }

    /**
     * QA r117 (RT-N): the audit row of an allergy edit keeps the verification status before and
     * after, and whether the row was deactivated or reactivated by it: codes only, never the
     * allergen, the reaction or the reason's text (the reason is on the row itself).
     */
    private static void describeAllergyStatusChange(UUID patientId, PatientAllergy allergy,
                                                    AllergyVerificationStatus statusBefore, boolean countedBefore,
                                                    boolean reactivated) {
        List<Map<String, String>> changes = com.example.hms.security.audit.AdminAuditDetail.changes();
        com.example.hms.security.audit.AdminAuditDetail.change(changes, "verificationStatus", statusBefore,
            allergy.getVerificationStatus());
        boolean countsNow = allergy.countsAsCurrent();
        if (reactivated || (countedBefore && !countsNow)) {
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "active", !reactivated, reactivated);
        }
        if (!changes.isEmpty()) {
            com.example.hms.security.audit.WriteAuditDetail.describe(null, allergy.getId(), patientId,
                com.example.hms.security.audit.AdminAuditDetail.of(null, changes));
        }
    }

    /**
     * QA D1287 (round 27): an allergy that would be active while the same
     * allergen (code or name, see {@link ActiveAllergyDuplicates}) is already
     * active for the patient - among the rows this hospital may see - is
     * refused with the field named. A deactivated one may be recorded again.
     */
    private void refuseActiveDuplicate(PatientAllergy allergy, UUID hospitalId) {
        if (!allergy.countsAsCurrent() || allergy.getPatient() == null) {
            return;
        }
        ActiveAllergyDuplicates.find(patientAllergyRepository.findVisibleAt(allergy.getPatient().getId(), hospitalId),
                allergy.getAllergenCode(), allergy.getAllergenDisplay(), allergy.getId())
            .ifPresent(existing -> {
                throw new FieldBusinessException("allergenDisplay", "patient.r27.allergyAlreadyActive",
                    existing.getAllergenDisplay());
            });
    }

    @Override
    @Transactional
    public void deactivatePatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID allergyId,
        UUID requesterUserId,
        String reason
    ) {
        UUID effectiveHospitalId = hospitalId;
        if (effectiveHospitalId == null) {
            throw new BusinessException("patient.r7.allergyDeactivateHospitalRequired");
        }
        String normalizedReason = normalizeChangeReason(reason);
        if (normalizedReason == null) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "patient.r7.allergyDeactivateReasonRequired");
        }
        PatientAllergy allergy = loadPatientAllergy(patientId, effectiveHospitalId, allergyId);
        // QA D1242 (round 25), the D1186 class: an entry already deactivated
        // stays as it was; a second call wrote another DEACTIVATED trace with a
        // new reason. Refused like a removed diagnosis; the first reason is kept.
        if (!allergy.isActive()) {
            throw new BusinessException("patient.r25.allergyAlreadyDeactivated");
        }
        resolveStaffContext(requesterUserId, effectiveHospitalId);
        allergy.setActive(false);
        stampDeactivation(allergy, normalizedReason, requesterUserId);
        patientAllergyRepository.save(allergy);
        allergySummarySync.refresh(allergy.getPatient());
        logAllergyMutation("DEACTIVATED", patientId, effectiveHospitalId, allergy.getId(), requesterUserId, allergy, normalizedReason);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientProblemResponseDTO> listPatientDiagnoses(UUID patientId, UUID hospitalId, boolean includeHistorical) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.diagnosisListPatientRequired");
        }
        if (hospitalId == null) {
            throw new BusinessException("patient.r7.diagnosisListHospitalRequired");
        }

        Patient patient = fetchPatient(patientId);
        Hospital hospital = fetchHospital(hospitalId);
        ensurePatientRegistered(patient.getId(), hospital.getId());

        Comparator<PatientProblem> problemComparator = Comparator
            .comparing(PatientProblem::getOnsetDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PatientProblem::getLastReviewedAt, Comparator.nullsLast(Comparator.reverseOrder()));

        // E9 #59 — diagnoses follow the patient. Every hospital the policy lets
        // this caller read contributes its rows; a foreign row with a
        // sensitivity category is withheld (D3) and opens via break-the-glass.
        UUID requesterUserId = roleValidator.getCurrentUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, hospitalId);
        List<PatientProblemResponseDTO> diagnoses = patientProblemRepository
            .findByPatient_IdAndHospital_IdIn(patientId, readable).stream()
            .filter(problem -> includeHistorical || isActiveDiagnosis(problem))
            .filter(problem -> maySurface(problem.getHospital(), hospitalId,
                sensitivityClassifier.effectiveCategory(problem), unlocked))
            .sorted(problemComparator)
            .map(patientProblemMapper::toResponseDto)
            .toList();
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(diagnoses.stream().map(PatientProblemResponseDTO::getHospitalId).toList(), hospitalId),
            "Cross-hospital diagnosis read on the treatment relationship");
        return diagnoses;
    }

    @Override
    @Transactional
    public PatientProblemResponseDTO createPatientDiagnosis(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        PatientDiagnosisRequestDTO request
    ) {
        if (requesterUserId == null) {
            throw new BusinessException("patient.r7.diagnosisAddRequesterRequired");
        }
        if (request == null) {
            throw new BusinessException("patient.r7.diagnosisPayloadRequired");
        }
        UUID targetHospitalId = request.getHospitalId() != null ? request.getHospitalId() : hospitalId;
        if (targetHospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.diagnosisAddHospitalRequired");
        }

        Patient patient = fetchPatient(patientId);
        Hospital hospital = fetchHospital(targetHospitalId);
        ensurePatientRegistered(patient.getId(), hospital.getId());
        Staff staff = resolveStaffContext(requesterUserId, hospital.getId());

        PatientProblem problem = new PatientProblem();
        problem.setPatient(patient);
        problem.setHospital(hospital);
        problem.setRecordedBy(staff);
        updateProblemCoreFields(problem, requireDiagnosisDisplay(request.getProblemDisplay()), request.getProblemCode(), request.getIcdVersion());
        problem.setSeverity(request.getSeverity());
        problem.setOnsetDate(request.getOnsetDate());
        ProblemStatus status = request.getStatus() != null ? request.getStatus() : ProblemStatus.ACTIVE;
        problem.setStatus(status);
        if (status == ProblemStatus.RESOLVED) {
            problem.setResolvedDate(LocalDate.now());
        }
        problem.setSupportingEvidence(trimToNull(request.getSupportingEvidence()));
        problem.setNotes(trimToNull(request.getNotes()));
        problem.setSourceSystem(trimToNull(request.getSourceSystem()));
        problem.setChronic(Boolean.TRUE.equals(request.getChronic()));
        problem.setDiagnosisCodes(new ArrayList<>(DiagnosisCodeValidator.normalizeList(request.getDiagnosisCodes())));
        problem.setLastReviewedAt(LocalDateTime.now());
        // QA D2730 (r65, High): the problem names the visit it is recorded in,
        // and carries that visit's category from the start. A diagnosis added
        // during an HIV-tagged visit was saved untagged, and a caregiver with
        // family access read it.
        Encounter sourceVisit = sourceVisitOf(request.getEncounterId(), patient, hospital, staff);
        problem.setSourceEncounter(sourceVisit);
        problem.setSensitivityCategory(request.getSensitivityCategory() != null
            ? request.getSensitivityCategory()
            : sensitivityClassifier.effectiveCategory(sourceVisit));

        patientProblemRepository.save(problem);
        recordProblemHistory(
            problem,
            ProblemChangeType.CREATED,
            null,
            null,
            serializeProblemSnapshot(problem),
            requesterUserId,
            staff
        );
        logDiagnosisMutation(
            "CREATED",
            patientId,
            hospital.getId(),
            problem.getId(),
            requesterUserId,
            problem,
            false
        );
        return patientProblemMapper.toResponseDto(problem);
    }

    /**
     * QA D2730: the visit a new problem is recorded in. The one the request
     * names, when it is this patient's at this hospital; otherwise the
     * patient's open visit there. With several open, the recording clinician's
     * own come first, then a visit with a sensitive category (so the problem
     * is withheld rather than shown when the choice is not certain), then the
     * latest. Null when the patient has no open visit: the problem then has
     * its own tag or none.
     */
    private Encounter sourceVisitOf(UUID requestedEncounterId, Patient patient, Hospital hospital, Staff staff) {
        if (requestedEncounterId != null) {
            return encounterRepository.findByIdAndHospital_Id(requestedEncounterId, hospital.getId())
                .filter(visit -> visit.getPatient() != null && patient.getId().equals(visit.getPatient().getId()))
                .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(
                    "encounterId", "patient.r65.diagnosisVisitNotPatients"));
        }
        List<Encounter> open = encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(
                patient.getId(), hospital.getId(), EncounterStatus.CLOSED).stream()
            .filter(visit -> visit.getStatus() != EncounterStatus.SCHEDULED && !visit.isPrescriptionAnchor())
            .toList();
        List<Encounter> own = open.stream()
            .filter(visit -> staff != null && visit.getStaff() != null
                && ((staff.getId() != null && staff.getId().equals(visit.getStaff().getId()))
                    || com.example.hms.security.CallerIdentity.sameUser(staff, visit.getStaff())))
            .toList();
        return (own.isEmpty() ? open : own).stream()
            .max(Comparator
                .comparing((Encounter visit) -> sensitivityClassifier.effectiveCategory(visit) != null)
                .thenComparing(Encounter::getEncounterDate, Comparator.nullsFirst(Comparator.naturalOrder())))
            .orElse(null);
    }

    @Override
    @Transactional
    public PatientProblemResponseDTO updatePatientDiagnosis(
        UUID patientId,
        UUID hospitalId,
        UUID diagnosisId,
        UUID requesterUserId,
        PatientDiagnosisUpdateRequestDTO request
    ) {
        if (requesterUserId == null) {
            throw new BusinessException("patient.r7.diagnosisUpdateRequesterRequired");
        }
        if (request == null) {
            throw new BusinessException("patient.r7.diagnosisUpdatePayloadRequired");
        }
        UUID targetHospitalId = request.getHospitalId() != null ? request.getHospitalId() : hospitalId;
        if (targetHospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.diagnosisUpdateHospitalRequired");
        }

        PatientProblem problem = loadPatientProblem(patientId, targetHospitalId, diagnosisId);
        Staff staff = resolveStaffContext(requesterUserId, problem.getHospital().getId());
        String beforeSnapshot = serializeProblemSnapshot(problem);
        String normalizedReason = normalizeChangeReason(request.getChangeReason());

        boolean fieldChanges = applyProblemFieldUpdates(problem, request);
        boolean statusChanged = handleDiagnosisStatusChange(problem, request, normalizedReason);
        boolean chronicChanged = handleDiagnosisChronicityChange(problem, request, normalizedReason);

        if (!statusChanged && !chronicChanged && !fieldChanges) {
            return patientProblemMapper.toResponseDto(problem);
        }

        problem.setLastReviewedAt(LocalDateTime.now());
        patientProblemRepository.save(problem);

        ProblemChangeType changeType = resolveProblemChangeType(statusChanged, chronicChanged);

        recordProblemHistory(
            problem,
            changeType,
            normalizedReason,
            beforeSnapshot,
            serializeProblemSnapshot(problem),
            requesterUserId,
            staff
        );
        logDiagnosisMutation(
            changeType.name(),
            patientId,
            problem.getHospital().getId(),
            problem.getId(),
            requesterUserId,
            problem,
            normalizedReason != null
        );
        return patientProblemMapper.toResponseDto(problem);
    }

    @Override
    @Transactional
    public void deletePatientDiagnosis(
        UUID patientId,
        UUID hospitalId,
        UUID diagnosisId,
        UUID requesterUserId,
        String reason
    ) {
        if (requesterUserId == null) {
            throw new BusinessException("patient.r7.diagnosisRemoveRequesterRequired");
        }
        if (hospitalId == null) {
            throw new BusinessException("patient.r7.diagnosisRemoveHospitalRequired");
        }
        String normalizedReason = normalizeChangeReason(reason);
        if (normalizedReason == null) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "patient.r7.diagnosisRemoveReasonRequired");
        }

        PatientProblem problem = loadPatientProblem(patientId, hospitalId, diagnosisId);
        // QA D1186 class (round 22): a removed diagnosis stays removed; a second
        // removal overwrote the recorded reason and wrote another DELETED row.
        // INACTIVE alone is not "removed": it is also a status the chart sets,
        // so the removal history decides (review round 1): removed means the
        // latest STATUS change is the removal - a diagnosis set active again
        // after a removal and later marked INACTIVE can be removed (review
        // round 2), and a note edit after a removal does not reopen it (round 3).
        if (problem.isEnteredInError() || problem.getStatus() == ProblemStatus.INACTIVE
                && patientProblemHistoryRepository.findFirstByProblem_IdAndChangeTypeInOrderByChangedAtDesc(
                        problem.getId(), STATUS_CHANGE_TYPES)
                    .map(h -> h.getChangeType() == ProblemChangeType.DELETED).orElse(false)) {
            throw new BusinessException("patient.r22.diagnosisAlreadyRemoved");
        }
        Staff staff = resolveStaffContext(requesterUserId, problem.getHospital().getId());
        String beforeSnapshot = serializeProblemSnapshot(problem);

        problem.setStatus(ProblemStatus.INACTIVE);
        problem.setStatusChangeReason(normalizedReason);
        // QA D1240 (round 25): removed as entered in error, so no patient-facing,
        // proxy or FHIR reader lists it as part of the patient's history.
        problem.setEnteredInError(true);
        if (problem.getResolvedDate() == null) {
            problem.setResolvedDate(LocalDate.now());
        }
        problem.setLastReviewedAt(LocalDateTime.now());
        patientProblemRepository.save(problem);

        recordProblemHistory(
            problem,
            ProblemChangeType.DELETED,
            normalizedReason,
            beforeSnapshot,
            serializeProblemSnapshot(problem),
            requesterUserId,
            staff
        );
        logDiagnosisMutation(
            "DELETED",
            patientId,
            hospitalId,
            problem.getId(),
            requesterUserId,
            problem,
            true
        );
    }

    private boolean applyProblemFieldUpdates(PatientProblem problem, PatientDiagnosisUpdateRequestDTO request) {
        boolean updated = false;
        if (request.getProblemDisplay() != null) {
            problem.setProblemDisplay(requireDiagnosisDisplay(request.getProblemDisplay()));
            updated = true;
        }
        if (request.getProblemCode() != null) {
            String targetVersion = request.getIcdVersion() != null
                ? request.getIcdVersion()
                : problem.getIcdVersion();
            problem.setProblemCode(normalizeDiagnosisCode(request.getProblemCode(), targetVersion));
            updated = true;
        }
        if (request.getIcdVersion() != null) {
            problem.setIcdVersion(trimToNull(request.getIcdVersion()));
            updated = true;
        }
        if (request.getSeverity() != null) {
            problem.setSeverity(request.getSeverity());
            updated = true;
        }
        if (request.getOnsetDate() != null) {
            problem.setOnsetDate(request.getOnsetDate());
            updated = true;
        }
        if (request.getDiagnosisCodes() != null) {
            problem.setDiagnosisCodes(new ArrayList<>(DiagnosisCodeValidator.normalizeList(request.getDiagnosisCodes())));
            updated = true;
        }
        if (request.getSupportingEvidence() != null) {
            problem.setSupportingEvidence(trimToNull(request.getSupportingEvidence()));
            updated = true;
        }
        if (request.getNotes() != null) {
            problem.setNotes(trimToNull(request.getNotes()));
            updated = true;
        }
        if (request.getResolvedDate() != null && request.getStatus() == null) {
            problem.setResolvedDate(request.getResolvedDate());
            updated = true;
        }
        return updated;
    }

    private boolean handleDiagnosisStatusChange(
        PatientProblem problem,
        PatientDiagnosisUpdateRequestDTO request,
        String normalizedReason
    ) {
        ProblemStatus requestedStatus = request.getStatus();
        if (requestedStatus == null || requestedStatus == problem.getStatus()) {
            return false;
        }
        if (normalizedReason == null) {
            throw new com.example.hms.exception.FieldBusinessException("changeReason", "patient.r7.diagnosisStatusReasonRequired");
        }
        problem.setStatus(requestedStatus);
        problem.setStatusChangeReason(normalizedReason);
        // QA D1240: a status set by a clinician after a removal reopens the entry.
        problem.setEnteredInError(false);
        if (requestedStatus == ProblemStatus.RESOLVED) {
            problem.setResolvedDate(request.getResolvedDate() != null ? request.getResolvedDate() : LocalDate.now());
        } else if (request.getResolvedDate() != null) {
            problem.setResolvedDate(request.getResolvedDate());
        } else if (requestedStatus == ProblemStatus.ACTIVE) {
            problem.setResolvedDate(null);
        }
        return true;
    }

    private boolean handleDiagnosisChronicityChange(
        PatientProblem problem,
        PatientDiagnosisUpdateRequestDTO request,
        String normalizedReason
    ) {
        if (request.getChronic() == null || request.getChronic() == problem.isChronic()) {
            return false;
        }
        if (normalizedReason == null) {
            throw new com.example.hms.exception.FieldBusinessException("changeReason", "patient.r7.diagnosisChronicReasonRequired");
        }
        problem.setChronic(request.getChronic());
        problem.setStatusChangeReason(normalizedReason);
        return true;
    }

    private ProblemChangeType resolveProblemChangeType(boolean statusChanged, boolean chronicChanged) {
        if (statusChanged) {
            return ProblemChangeType.STATUS_CHANGED;
        }
        if (chronicChanged) {
            return ProblemChangeType.CHRONICITY_CHANGED;
        }
        return ProblemChangeType.UPDATED;
    }

    private Patient fetchPatient(UUID patientId) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.patientRequired");
        }
        return patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));
    }

    private Hospital fetchHospital(UUID hospitalId) {
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.hospitalRequired");
        }
        return hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
    }

    private void ensurePatientRegistered(UUID patientId, UUID hospitalId) {
        if (!registrationRepository.isPatientRegisteredInHospitalFixed(patientId, hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
    }

    private PatientProblem loadPatientProblem(UUID patientId, UUID hospitalId, UUID diagnosisId) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.diagnosisPatientRequired");
        }
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.diagnosisHospitalRequired");
        }
        if (diagnosisId == null) {
            throw new BusinessException("patient.r7.diagnosisIdRequired");
        }
        PatientProblem problem = patientProblemRepository.findById(diagnosisId)
            .orElseThrow(() -> new ResourceNotFoundException("diagnosis.notFound", diagnosisId));
        if (problem.getPatient() == null || problem.getPatient().getId() == null
            || !problem.getPatient().getId().equals(patientId)
            || problem.getHospital() == null || problem.getHospital().getId() == null
            || !problem.getHospital().getId().equals(hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.diagnosisNotInScope");
        }
        ensurePatientRegistered(patientId, hospitalId);
        return problem;
    }

    private PatientAllergy loadPatientAllergy(UUID patientId, UUID hospitalId, UUID allergyId) {
        if (patientId == null) {
            throw new BusinessException("patient.r7.allergyPatientRequired");
        }
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "patient.r7.allergyHospitalRequired");
        }
        if (allergyId == null) {
            throw new BusinessException("patient.r7.allergyIdRequired");
        }
        // Review of #1833: read under a write lock, before any check of the row's state (an edit and
        // a deactivation both come through here), so an overlapping request waits for this one.
        PatientAllergy allergy = patientAllergyRepository
            .findByIdAndPatientAndHospitalForUpdate(allergyId, patientId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("allergy.notFound", allergyId));
        ensurePatientRegistered(patientId, hospitalId);
        return allergy;
    }

    private Staff resolveStaffContext(UUID requesterUserId, UUID hospitalId) {
        if (requesterUserId == null) {
            throw new BusinessException("patient.r7.requesterRequired");
        }
        return staffRepository.findByUserIdAndHospitalId(requesterUserId, hospitalId)
            .orElseThrow(() -> new BusinessException("patient.r7.requesterNotInHospital"));
    }

    private void updateProblemCoreFields(PatientProblem problem, String display, String code, String icdVersion) {
        problem.setProblemDisplay(display);
        problem.setProblemCode(normalizeDiagnosisCode(code, icdVersion));
        problem.setIcdVersion(trimToNull(icdVersion));
    }

    private String requireDiagnosisDisplay(String display) {
        String normalized = trimToNull(display);
        if (normalized == null) {
            throw new com.example.hms.exception.FieldBusinessException("problemDisplay", "patient.r7.diagnosisDisplayRequired");
        }
        return normalized;
    }

    private String normalizeDiagnosisCode(String code, String icdVersion) {
        String normalized = DiagnosisCodeValidator.normalize(code);
        if (normalized == null) {
            return null;
        }
        IcdValidation validation = pickIcdValidation(icdVersion);
        if (validation == IcdValidation.ICD10 && !DiagnosisCodeValidator.isValidIcd10(normalized)) {
            throw new com.example.hms.exception.FieldBusinessException("problemCode", "patient.r7.diagnosisIcd10Invalid");
        }
        if (validation == IcdValidation.ICD11 && !DiagnosisCodeValidator.isValidIcd11(normalized)) {
            throw new com.example.hms.exception.FieldBusinessException("problemCode", "patient.r7.diagnosisIcd11Invalid");
        }
        return normalized;
    }

    /**
     * Selects which ICD format to enforce. Accepts the same flexible
     * inputs the UI emits (e.g. {@code "ICD-10"}, {@code "icd10"},
     * {@code "CIM-10"}, {@code "ICD-11"}, {@code "MMS"}).
     */
    private IcdValidation pickIcdValidation(String icdVersion) {
        if (icdVersion == null) {
            return IcdValidation.NONE;
        }
        String normalized = icdVersion.replaceAll("[^A-Za-z0-9]", "")
            .toUpperCase(Locale.ROOT);
        if (normalized.contains("11") || normalized.contains("MMS")) {
            return IcdValidation.ICD11;
        }
        if (normalized.startsWith("ICD") || normalized.startsWith("CIM")) {
            return IcdValidation.ICD10;
        }
        return IcdValidation.NONE;
    }

    private enum IcdValidation { NONE, ICD10, ICD11 }

    private boolean isActiveDiagnosis(PatientProblem problem) {
        if (problem == null) {
            return false;
        }
        ProblemStatus status = problem.getStatus();
        return status == null || status == ProblemStatus.ACTIVE || status == ProblemStatus.RECURRENCE;
    }

    private String serializeProblemSnapshot(PatientProblem problem) {
        if (problem == null) {
            return null;
        }
        try {
            PatientProblemResponseDTO dto = patientProblemMapper.toResponseDto(problem);
            return objectMapper.writeValueAsString(dto);
        } catch (JacksonException ex) {
            log.warn("Unable to serialize patient problem {} snapshot", problem.getId(), ex);
            return null;
        }
    }

    private void logDiagnosisMutation(
        String action,
        UUID patientId,
        UUID hospitalId,
        UUID diagnosisId,
        UUID requesterUserId,
        PatientProblem problem,
        boolean changeReasonProvided
    ) {
        if (!log.isInfoEnabled() || problem == null) {
            return;
        }
        log.info(
            "Diagnosis {} [patientId={}, hospitalId={}, diagnosisId={}, requesterId={}, status={}, icdVersion={}, codeProvided={}, additionalCodes={}, chronic={}, changeReasonProvided={}]",
            action,
            patientId,
            hospitalId,
            diagnosisId,
            requesterUserId,
            problem.getStatus() != null ? problem.getStatus() : LOG_UNKNOWN,
            sanitizeLogValue(problem.getIcdVersion()),
            problem.getProblemCode() != null,
            problem.getDiagnosisCodes() != null ? problem.getDiagnosisCodes().size() : 0,
            problem.isChronic(),
            changeReasonProvided
        );
    }

    private String sanitizeLogValue(String source) {
        if (source == null) {
            return "N/A";
        }
        String trimmed = source.trim();
        if (trimmed.isEmpty()) {
            return "N/A";
        }
        return trimmed.length() > 24 ? trimmed.substring(0, 24) + "…" : trimmed;
    }

    private void recordProblemHistory(
        PatientProblem problem,
        ProblemChangeType changeType,
        String reason,
        String snapshotBefore,
        String snapshotAfter,
        UUID requesterUserId,
        Staff staff
    ) {
        if (problem == null || changeType == null) {
            return;
        }
        PatientProblemHistory history = PatientProblemHistory.builder()
            .problem(problem)
            .patientId(Optional.ofNullable(problem.getPatient()).map(Patient::getId).orElse(null))
            .hospitalId(Optional.ofNullable(problem.getHospital()).map(Hospital::getId).orElse(null))
            .changeType(changeType)
            .reason(normalizeChangeReason(reason))
            .snapshotBefore(snapshotBefore)
            .snapshotAfter(snapshotAfter)
            .changedByUserId(requesterUserId)
            .changedByName(resolveStaffDisplayName(staff))
            .build();
        patientProblemHistoryRepository.save(history);
    }

    private void logAllergyMutation(
        String action,
        UUID patientId,
        UUID hospitalId,
        UUID allergyId,
        UUID requesterUserId,
        PatientAllergy allergy,
        String reason
    ) {
        if (!log.isInfoEnabled()) {
            return;
        }
        log.info(
            "Allergy {} [patientId={}, hospitalId={}, allergyId={}, requesterId={}, allergen={}, severity={}, verification={}, active={}, reasonProvided={}]",
            action,
            patientId,
            hospitalId,
            allergyId,
            requesterUserId,
            allergy != null ? sanitizeLogValue(allergy.getAllergenDisplay()) : LOG_UNKNOWN,
            allergy != null && allergy.getSeverity() != null ? allergy.getSeverity().name() : LOG_UNKNOWN,
            allergy != null && allergy.getVerificationStatus() != null ? allergy.getVerificationStatus().name() : LOG_UNKNOWN,
            allergy != null && allergy.isActive(),
            reason != null
        );
    }

    private void enforceAllergyDisplay(String display) {
        if (display == null || display.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("allergenDisplay", "patient.r7.allergenRequired");
        }
    }

    private String normalizeChangeReason(String reason) {
        if (reason == null) {
            return null;
        }
        String trimmed = reason.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 2000 ? trimmed.substring(0, 2000) : trimmed;
    }

    /** E8 #49 — is this row's hospital one the caller may read for this patient? */
    private static boolean isReadableHospital(Set<UUID> readableHospitalIds, Hospital hospital) {
        return hospital != null && hospital.getId() != null && readableHospitalIds.contains(hospital.getId());
    }

    /**
     * E8 #51 — a row from ANOTHER hospital may surface only when it carries no
     * sensitive category. Rows from the acting hospital are unaffected: this
     * is about what crosses a hospital boundary, not about what a clinician
     * sees in their own chart, which the existing includeSensitive toggle
     * already governs.
     */
    private static boolean maySurface(Hospital rowHospital, UUID actingHospitalId,
                                      com.example.hms.enums.SensitivityCategory category, boolean unlocked) {
        return CrossHospitalRows.maySurface(rowHospital, actingHospitalId, category, unlocked);
    }

    /** The department a prescription or lab order belongs to: its encounter's, when it has one. */
    private static Department departmentOf(Encounter encounter) {
        return encounter != null ? encounter.getDepartment() : null;
    }

    /**
     * Provenance for the merged chart (E8 #50's data half). The portal badge is
     * that item; without the source on the wire it would have nothing to render,
     * and a clinician cannot tell a foreign result from a local one.
     */
    private Map<String, Object> stampProvenance(Map<String, Object> metadata, Hospital rowHospital,
                                                UUID actingHospitalId) {
        if (rowHospital == null || rowHospital.getId() == null) {
            return metadata;
        }
        boolean foreign = !rowHospital.getId().equals(actingHospitalId);
        metadata.put(META_SOURCE_HOSPITAL_ID, rowHospital.getId().toString());
        putIfNotNull(metadata, "sourceHospitalName", rowHospital.getName());
        metadata.put("foreign", foreign);
        return metadata;
    }

    /**
     * E8 #53 — account for the reach, not just the access. One row per foreign
     * source hospital naming the actor, the hospital they acted in, the
     * hospital whose records they reached and how many rows surfaced, so the
     * patient's own disclosure report can answer "who outside my hospital
     * opened my chart".
     *
     * <p>Best-effort and after the read: the read already happened, and a
     * failed audit must not fail it. That is a deliberate asymmetry from the
     * write path.
     */
    private void recordCrossHospitalDisclosure(UUID patientId, UUID actingHospitalId, UUID requesterUserId,
                                               UserRoleHospitalAssignment assignment,
                                               List<PatientTimelineEntryDTO> entries,
                                               Set<String> performedHereLabEntryIds) {
        Map<String, Long> perSource = new HashMap<>();
        Map<String, Long> performedHere = new HashMap<>();
        for (PatientTimelineEntryDTO entry : entries) {
            Map<String, Object> metadata = entry.getMetadata();
            if (metadata == null || !Boolean.TRUE.equals(metadata.get("foreign"))) {
                continue;
            }
            Object source = metadata.get(META_SOURCE_HOSPITAL_ID);
            if (source != null) {
                boolean performedHereRow = CATEGORY_LAB_RESULT.equals(entry.getCategory())
                    && performedHereLabEntryIds.contains(entry.getEntryId());
                (performedHereRow ? performedHere : perSource).merge(source.toString(), 1L, Long::sum);
            }
        }
        recordCrossHospitalReach(patientId, actingHospitalId, requesterUserId, assignment, perSource,
            "Cross-hospital chart read on the treatment relationship");
        recordCrossHospitalReach(patientId, actingHospitalId, requesterUserId, assignment, performedHere,
            CrossHospitalReachRecorder.LAB_RESULT_PERFORMED_HERE_DESCRIPTION);
    }

    /** One RECORD_SHARE per source hospital in {@code perSource} (source hospital id -> rows surfaced). */
    private void recordCrossHospitalReach(UUID patientId, UUID actingHospitalId, UUID requesterUserId,
                                          UserRoleHospitalAssignment assignment, Map<String, Long> perSource,
                                          String description) {
        reachRecorder.recordReach(patientId, actingHospitalId, requesterUserId,
            assignment == null ? null : assignment.getId(), perSource, description);
    }

    private List<PatientTimelineEntryDTO> collectEncounterEntries(UUID patientId, Set<UUID> readableHospitalIds,
                                                                  UUID actingHospitalId, Set<String> categoryFilters,
                                                                  boolean unlocked, WithheldRows withheld) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_ENCOUNTER)) {
            return List.of();
        }
        // QA D791: a prescription's anchor is not a visit on the timeline (the prescription itself is).
        return encounterRepository.findByPatient_Id(patientId).stream()
            .filter(encounter -> !encounter.isPrescriptionAnchor())
            .filter(encounter -> isReadableHospital(readableHospitalIds, encounter.getHospital()))
            .filter(encounter -> withheld.admit(encounter.getHospital(), encounter.getDepartment(), actingHospitalId,
                sensitivityClassifier.effectiveCategory(encounter), unlocked))
            .map(encounter -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, META_STATUS, encounter.getStatus() != null ? encounter.getStatus().name() : null);
                putIfNotNull(metadata, "encounterType", encounter.getEncounterType() != null ? encounter.getEncounterType().name() : null);
                putIfNotNull(metadata, "department", encounter.getDepartment() != null ? encounter.getDepartment().getName() : null);
                putIfNotNull(metadata, META_CLINICIAN, resolveStaffName(encounter));
                return PatientTimelineEntryDTO.builder()
                    .entryId(encounter.getId() != null ? encounter.getId().toString() : null)
                    .category(CATEGORY_ENCOUNTER)
                    .occurredAt(encounter.getEncounterDate())
                    // QA D1027: a visit that never happened says so.
                    .summary(com.example.hms.enums.EncounterStatus.ENDED_UNSEEN.contains(encounter.getStatus())
                        ? com.example.hms.service.timeline.TimelineStatus.withStatus(
                            formatEncounterSummary(encounter), encounter.getStatus())
                        : formatEncounterSummary(encounter))
                    .sensitive(isSensitiveEncounter(encounter))
                    .metadata(stampProvenance(metadata, encounter.getHospital(), actingHospitalId))
                    .build();
            })
            .toList();
    }

    private List<PatientTimelineEntryDTO> collectPrescriptionEntries(UUID patientId, Set<UUID> readableHospitalIds,
                                                                     UUID actingHospitalId, Set<String> categoryFilters,
                                                                     boolean unlocked, WithheldRows withheld) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_PRESCRIPTION)) {
            return List.of();
        }
        // QA D652: less another hospital's never-sent prescriptions (NeverSentRule).
        // QA D1537 review: a live draft stays (its status says so); a draft withdrawn before anyone
        // signed it was no order, and is not listed as CANCELLED.
        return PrescriptionIssuance.withoutDiscardedProposals(NeverSentRule.prescriptionsReadableHere(
                prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds), actingHospitalId))
            .stream()
            // A prescription carries no tag of its own; its category comes
            // from the encounter that wrote it (E8 #51).
            .filter(prescription -> withheld.admit(prescription.getHospital(), departmentOf(prescription.getEncounter()),
                actingHospitalId, sensitivityClassifier.effectiveCategory(prescription.getEncounter()), unlocked))
            .map(prescription -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, META_STATUS, prescription.getStatus() != null ? prescription.getStatus().name() : null);
                putIfNotNull(metadata, "dosage", prescription.getDosage());
                putIfNotNull(metadata, "frequency", prescription.getFrequency());
                putIfNotNull(metadata, "duration", prescription.getDuration());
                // E8 #50: the prescriber. Without it a foreign prescription
                // renders with a hospital but nobody attached to it.
                putIfNotNull(metadata, META_CLINICIAN, resolveStaffDisplayName(prescription.getStaff()));
                return PatientTimelineEntryDTO.builder()
                    .entryId(prescription.getId() != null ? prescription.getId().toString() : null)
                    .category(CATEGORY_PRESCRIPTION)
                    .occurredAt(coalesce(prescription.getUpdatedAt(), prescription.getCreatedAt()))
                    // QA D1027: a cancelled order (morphine included) never reads as an active one.
                    .summary(com.example.hms.service.timeline.TimelineStatus.withStatus(
                        formatPrescriptionSummary(prescription), prescription.getStatus()))
                    .sensitive(isSensitiveMedication(prescription))
                    .metadata(stampProvenance(metadata, prescription.getHospital(), actingHospitalId))
                    .build();
            })
            .toList();
    }

    private List<PatientTimelineEntryDTO> collectLabResultEntries(UUID patientId, Set<UUID> readableHospitalIds,
                                                                   UUID actingHospitalId, Set<String> categoryFilters,
                                                                   boolean unlocked, WithheldRows withheld,
                                                                   Set<String> performedHereEntryIds) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_LAB_RESULT)) {
            return List.of();
        }
        // Readable where the order is handled (#751), read at the database:
        // ordered in the readable set, or performed by the acting hospital's
        // own laboratory for another hospital. A performed-here row is still
        // the ordering hospital's record, so it carries that provenance and
        // passes the same D3 filter as any other foreign row.
        // QA D741: superseded results and legacy duplicates are not current.
        List<LabResult> admitted = ClinicalLabResultView.current(labResultRepository.findPatientResultsReadableAt(patientId,
                readableHospitalIds, actingHospitalId, false, Pageable.unpaged())).stream()
            // Same as prescriptions: the category rides on the lab order's encounter.
            .filter(result -> withheld.admit(result.getLabOrder().getHospital(),
                departmentOf(result.getLabOrder().getEncounter()), actingHospitalId,
                sensitivityClassifier.effectiveCategory(result.getLabOrder().getEncounter()), unlocked))
            .toList();
        admitted.stream()
            .filter(result -> result.getId() != null
                && CrossHospitalReachRecorder.isPerformedHere(result, actingHospitalId))
            .forEach(result -> performedHereEntryIds.add(result.getId().toString()));
        return admitted.stream()
            .map(result -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, "unit", com.example.hms.mapper.LabResultMapper.unitOf(result));
                putIfNotNull(metadata, "acknowledged", result.isAcknowledged());
                putIfNotNull(metadata, "released", result.isReleased());
                // E8 #50: the ordering clinician, NOT releasedByDisplay. The
                // releaser is often not a person at all — LabResultServiceImpl
                // writes the literal "Autoverification" for auto-verified
                // normals, falls back to "Unknown clinician", and can end up
                // with a bare email address. Rendering any of those under the
                // chart's "who treated the patient" label is wrong, and #582
                // now shares that row across hospitals. orderingStaff is
                // NOT NULL and the finder's @EntityGraph already fetches
                // labOrder.orderingStaff.user, so this costs no extra query.
                putIfNotNull(metadata, META_CLINICIAN,
                    resolveStaffDisplayName(result.getLabOrder().getOrderingStaff()));
                // The releaser is deliberately NOT re-added under another key.
                // Nothing renders it, and releasedByDisplay is the value this
                // change exists to get off the chart: it can be a bare email
                // address, and #582 ships this row to other hospitals. Adding
                // it back as unread payload would relabel the disclosure, not
                // remove it. If the releaser is wanted on the chart it needs a
                // typed field, a label in three bundles, and a decision about
                // whether it crosses a tenant boundary.
                String summary = formatLabResultSummary(result);
                return PatientTimelineEntryDTO.builder()
                    .entryId(result.getId() != null ? result.getId().toString() : null)
                    .category(CATEGORY_LAB_RESULT)
                    .occurredAt(result.getResultDate())
                    .summary(summary)
                    .sensitive(isSensitiveLabResult(result))
                    .metadata(stampProvenance(metadata, result.getLabOrder().getHospital(), actingHospitalId))
                    .build();
            })
            .toList();
    }

    /** QA D110 — allergy rows a reader at this hospital may see; every row for a global (null) scope. */
    private List<PatientAllergy> allergiesVisibleAt(UUID patientId, UUID hospitalId) {
        // QA D504: the opt-out and its break-the-glass override are one decision.
        return com.example.hms.service.allergy.AllergySharingVisibility.rowsVisibleAt(
            patientAllergyRepository, recordAccessPolicy, currentPrincipalUserId(), patientId, hospitalId);
    }

    private static UUID currentPrincipalUserId() {
        return com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean foreignRecordsWithheld(UUID patientId, UUID hospitalId, UUID requesterUserId) {
        return recordAccessPolicy.foreignRowsWithheld(requesterUserId, patientId, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean foreignAllergiesWithheld(UUID patientId, UUID hospitalId, UUID requesterUserId) {
        return com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
            patientAllergyRepository, recordAccessPolicy, requesterUserId, patientId, hospitalId);
    }

    private List<PatientTimelineEntryDTO> collectAllergyEntries(UUID patientId, UUID hospitalId, Set<String> categoryFilters) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_ALLERGY)) {
            return List.of();
        }
        return allergiesVisibleAt(patientId, hospitalId).stream()
            .map(allergy -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, "severity", allergy.getSeverity());
                putIfNotNull(metadata, "reaction", allergy.getReaction());
                putIfNotNull(metadata, "verificationStatus", allergy.getVerificationStatus());
                // QA D1423: the timeline is history, so a deactivated allergy stays, marked.
                metadata.put("active", allergy.isActive());
                // QA r117 (RT-N): and so does a refuted or entered-in-error one.
                metadata.put("countsAsCurrent", allergy.countsAsCurrent());
                LocalDateTime occurredAt = toDateTime(Optional.ofNullable(allergy.getLastOccurrenceDate())
                    .orElse(Optional.ofNullable(allergy.getRecordedDate()).orElse(allergy.getOnsetDate())));
                return PatientTimelineEntryDTO.builder()
                    .entryId(allergy.getId() != null ? allergy.getId().toString() : null)
                    .category(CATEGORY_ALLERGY)
                    .occurredAt(occurredAt)
                    .summary(formatAllergySummary(allergy))
                    .sensitive(isSensitiveAllergy(allergy))
                    .metadata(stampProvenance(metadata, allergy.getHospital(), hospitalId))
                    .build();
            })
            .toList();
    }

    private List<PatientTimelineEntryDTO> collectImagingEntries(UUID patientId, Set<UUID> readableHospitalIds,
                                                                UUID hospitalId, Set<String> categoryFilters,
                                                                boolean unlocked) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_IMAGING)) {
            return List.of();
        }
        // E9 #59d — read the readable set at the database (this used to load
        // every tenant's rows and keep the acting hospital's in memory). A
        // foreign row the heuristic marks sensitive is withheld (decision D3).
        List<UltrasoundOrder> orders = Optional
            .ofNullable(ultrasoundOrderRepository.findByPatient_IdAndHospital_IdInOrderByOrderedDateDesc(patientId, readableHospitalIds))
            .orElse(List.of());
        List<UltrasoundReport> reports = Optional
            .ofNullable(ultrasoundReportRepository.findByUltrasoundOrder_Patient_IdAndHospital_IdInOrderByScanDateDesc(patientId, readableHospitalIds))
            .orElse(List.of());

        Stream<PatientTimelineEntryDTO> orderEntries = orders.stream()
            .filter(order -> unlocked || isLocalRow(order.getHospital(), hospitalId) || !isSensitiveUltrasoundOrder(order))
            .map(order -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, "orderedBy", order.getOrderedBy());
                putIfNotNull(metadata, "priority", order.getPriority());
                putIfNotNull(metadata, "scanType", order.getScanType());
                putIfNotNull(metadata, "scheduledDate", order.getScheduledDate());
                putIfNotNull(metadata, META_STATUS, order.getStatus());
                return PatientTimelineEntryDTO.builder()
                    .entryId(order.getId() != null ? order.getId().toString() : null)
                    .category(CATEGORY_IMAGING)
                    .occurredAt(order.getOrderedDate())
                    // QA D1027 class: a cancelled ultrasound order reads as cancelled.
                    .summary(com.example.hms.service.timeline.TimelineStatus.withStatus(
                        formatImagingOrderSummary(order), order.getStatus()))
                    .sensitive(isSensitiveUltrasoundOrder(order))
                    .metadata(stampProvenance(metadata, order.getHospital(), hospitalId))
                    .build();
            });

        Stream<PatientTimelineEntryDTO> reportEntries = reports.stream()
            .filter(report -> unlocked || isLocalRow(report.getHospital(), hospitalId) || !isSensitiveUltrasoundReport(report))
            .map(report -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, "scanPerformedBy", report.getScanPerformedBy());
                putIfNotNull(metadata, "reportFinalizedBy", report.getReportFinalizedBy());
                putIfNotNull(metadata, "anomaliesDetected", report.getAnomaliesDetected());
                putIfNotNull(metadata, "followUpRecommendations", truncate(report.getFollowUpRecommendations()));
                return PatientTimelineEntryDTO.builder()
                    .entryId(report.getId() != null ? report.getId().toString() : null)
                    .category(CATEGORY_IMAGING)
                    .occurredAt(toDateTime(report.getScanDate()))
                    .summary(formatImagingReportSummary(report))
                    .sensitive(isSensitiveUltrasoundReport(report))
                    .metadata(stampProvenance(metadata, report.getHospital(), hospitalId))
                    .build();
            });

        return Stream.concat(orderEntries, reportEntries).toList();
    }

    private List<PatientTimelineEntryDTO> collectProcedureEntries(UUID patientId, Set<UUID> readableHospitalIds,
                                                                  UUID actingHospitalId, Set<String> categoryFilters) {
        if (!shouldIncludeCategory(categoryFilters, CATEGORY_PROCEDURE)) {
            return List.of();
        }
        List<PatientSurgicalHistory> procedures = Optional
            .ofNullable(patientSurgicalHistoryRepository.findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds))
            .orElse(List.of());
        return procedures.stream()
            .map(history -> {
                Map<String, Object> metadata = new HashMap<>();
                putIfNotNull(metadata, "performedBy", resolveStaffDisplayName(history.getPerformedBy()));
                putIfNotNull(metadata, "location", history.getLocation());
                putIfNotNull(metadata, "notes", truncate(history.getNotes()));
                return PatientTimelineEntryDTO.builder()
                    .entryId(history.getId() != null ? history.getId().toString() : null)
                    .category(CATEGORY_PROCEDURE)
                    .occurredAt(toDateTime(history.getProcedureDate()))
                    .summary(formatProcedureSummary(history))
                    .sensitive(false)
                    .metadata(stampProvenance(metadata, history.getHospital(), actingHospitalId))
                    .build();
            })
            .toList();
    }

    private List<PatientTimelineEntryDTO> collectRecentEncounterSummaries(
        UUID patientId,
        UUID hospitalId,
        boolean includeSensitive,
        int requestedLimit
    ) {
        int safeLimit = requestedLimit > 0 ? Math.min(requestedLimit, DEFAULT_RECENT_ENCOUNTER_LIMIT) : DEFAULT_RECENT_ENCOUNTER_LIMIT;
        // Deliberately NOT widened: this is the chart's "recent encounters"
        // strip, not the timeline. A single-hospital readable set keeps it
        // exactly as it was before E8 — no foreign rows, so the category
        // filter below can never drop anything.
        List<PatientTimelineEntryDTO> encounterEntries = collectEncounterEntries(
            patientId,
            Set.of(hospitalId),
            hospitalId,
            Collections.emptySet(),
            false,
            new WithheldRows()
        );
        return encounterEntries.stream()
            .filter(entry -> includeSensitive || !entry.isSensitive())
            .sorted(Comparator.comparing(
                PatientTimelineEntryDTO::getOccurredAt,
                Comparator.nullsLast(Comparator.reverseOrder())
            ))
            .limit(safeLimit)
            .toList();
    }

    /**
     * E9 #56 — allergies are a property of the patient, not of the hospital
     * that happened to record them: every active row travels, and the
     * response carries {@code hospitalId} / {@code hospitalName} so the
     * reader sees where each one was recorded.
     */
    private List<PatientAllergyResponseDTO> collectDoctorRecordAllergies(
        UUID patientId,
        UUID hospitalId,
        boolean includeSensitive,
        int limit,
        Set<String> sensitiveSections
    ) {
        List<PatientAllergy> allergies = allergiesVisibleAt(patientId, hospitalId);
        // QA D1448: the active allergies first, whatever the severity of a deactivated row.
        Comparator<PatientAllergy> comparator = Comparator
            .comparing((PatientAllergy allergy) -> !allergy.countsAsCurrent())
            .thenComparing(allergy -> severityOrder(allergy.getSeverity()))
            .thenComparing(PatientAllergy::getOnsetDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PatientAllergy::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()));
        boolean sectionSensitive = allergies.stream().anyMatch(this::isSensitiveAllergy);
        List<PatientAllergyResponseDTO> responses = allergies.stream()
            .sorted(comparator)
            .filter(allergy -> includeSensitive || !isSensitiveAllergy(allergy))
            .map(patientAllergyMapper::toResponseDto)
            .limit(limit)
            .toList();
        if (sectionSensitive) {
            sensitiveSections.add(SECTION_ALLERGIES);
        }
        return responses;
    }

    private List<PrescriptionResponseDTO> collectDoctorRecordMedications(
        UUID patientId,
        UUID hospitalId,
        Set<UUID> readableHospitalIds,
        boolean unlocked,
        boolean includeSensitive,
        int limit,
        Set<String> sensitiveSections,
        RestrictedVisitScope restricted
    ) {
        // E9 #59c — medications follow the patient. A FOREIGN prescription the
        // keyword heuristic marks sensitive is withheld whatever the caller
        // asked for: decision D3, and it opens through break-the-glass in E9
        // #62. It does not flag the section either, which would reveal that it
        // exists. A local one keeps the includeSensitive behaviour.
        // QA D652: less another hospital's never-sent prescriptions (NeverSentRule).
        // QA D1537 review: and less a draft withdrawn before anyone signed it, never an order.
        // And a prescription written in a withheld visit follows the visit.
        List<Prescription> prescriptions = PrescriptionIssuance.withoutDiscardedProposals(NeverSentRule.prescriptionsReadableHere(
            prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds), hospitalId))
            .stream().filter(restricted::admits).toList();
        Comparator<Prescription> comparator = Comparator
            .comparing((Prescription p) -> coalesce(p.getUpdatedAt(), p.getCreatedAt()),
                Comparator.nullsLast(Comparator.reverseOrder()));
        boolean sectionSensitive = prescriptions.stream()
            .anyMatch(p -> isLocalRow(p.getHospital(), hospitalId) && isSensitiveMedication(p));
        List<PrescriptionResponseDTO> responses = prescriptions.stream()
            .sorted(comparator)
            .filter(prescription -> !isSensitiveMedication(prescription) || unlocked
                || (includeSensitive && isLocalRow(prescription.getHospital(), hospitalId)))
            .map(prescriptionMapper::toResponseDTO)
            .limit(limit)
            .toList();
        if (sectionSensitive) {
            sensitiveSections.add(SECTION_MEDICATIONS);
        }
        return responses;
    }

    private List<LabResultResponseDTO> collectDoctorRecordLabResults(
        UUID patientId,
        UUID hospitalId,
        boolean includeSensitive,
        int limit,
        Set<String> sensitiveSections,
        Map<String, Long> performedHereReach,
        RestrictedVisitScope restricted
    ) {
        // Handled by the acting hospital (#751), read at the database: ordered
        // here, or performed by this hospital's own laboratory for another
        // hospital. This section has always been acting-hospital only, unlike
        // the medications and imaging beside it, which read the readable set;
        // the treatment relationship still does not widen it.
        // QA D740/D741: the record carries values, so released, current results only.
        List<LabResult> results = ClinicalLabResultView.releasedAndCurrent(labResultRepository.findPatientResultsReadableAt(
                patientId, Set.of(hospitalId), hospitalId, false, Pageable.unpaged())).stream()
            // A result this laboratory performed for another hospital follows its order's visit.
            .filter(restricted::admits)
            .sorted(Comparator.comparing(LabResult::getResultDate, Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();
        boolean sectionSensitive = results.stream().anyMatch(this::isSensitiveLabResult);
        List<LabResult> shown = results.stream()
            .filter(result -> includeSensitive || !isSensitiveLabResult(result))
            .limit(limit)
            .toList();
        // Accounted on the rows the record shows, as every other section is.
        CrossHospitalReachRecorder.merge(performedHereReach, CrossHospitalReachRecorder.reachOf(shown.stream()
            .filter(result -> CrossHospitalReachRecorder.isPerformedHere(result, hospitalId))
            .map(result -> CrossHospitalReachRecorder.hospitalIdOf(result.getLabOrder().getHospital()))
            .toList(), hospitalId));
        List<LabResultResponseDTO> responses = shown.stream()
            .map(labResultMapper::toResponseDTO)
            .toList();
        if (sectionSensitive) {
            sensitiveSections.add(SECTION_LABS);
        }
        return responses;
    }

    private ImagingBundle collectDoctorRecordImaging(
        UUID patientId,
        UUID hospitalId,
        Set<UUID> readableHospitalIds,
        boolean unlocked,
        boolean includeSensitive,
        int limit,
        Set<String> sensitiveSections
    ) {
        // E9 #59d — imaging follows the patient on the record's readable set,
        // read at the database. A FOREIGN row the heuristic marks sensitive is
        // withheld whatever the caller asked for and does not flag the section
        // (decision D3); a local one keeps the includeSensitive behaviour.
        List<UltrasoundOrder> orders = ultrasoundOrderRepository
            .findByPatient_IdAndHospital_IdInOrderByOrderedDateDesc(patientId, readableHospitalIds).stream()
            .sorted(Comparator.comparing(UltrasoundOrder::getOrderedDate, Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();
        boolean ordersSensitive = orders.stream()
            .anyMatch(order -> isLocalRow(order.getHospital(), hospitalId) && isSensitiveUltrasoundOrder(order));
        List<UltrasoundOrderResponseDTO> orderDtos = orders.stream()
            .filter(order -> !isSensitiveUltrasoundOrder(order) || unlocked
                || (includeSensitive && isLocalRow(order.getHospital(), hospitalId)))
            .map(ultrasoundMapper::toOrderResponseDTO)
            .limit(limit)
            .toList();

        List<UltrasoundReport> reports = ultrasoundReportRepository
            .findByUltrasoundOrder_Patient_IdAndHospital_IdInOrderByScanDateDesc(patientId, readableHospitalIds).stream()
            .sorted(Comparator.comparing(UltrasoundReport::getScanDate, Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();
        boolean reportsSensitive = reports.stream()
            .anyMatch(report -> isLocalRow(report.getHospital(), hospitalId) && isSensitiveUltrasoundReport(report));
        List<UltrasoundReportResponseDTO> reportDtos = reports.stream()
            .filter(report -> !isSensitiveUltrasoundReport(report) || unlocked
                || (includeSensitive && isLocalRow(report.getHospital(), hospitalId)))
            .map(ultrasoundMapper::toReportResponseDTO)
            .limit(limit)
            .toList();

        boolean sectionSensitive = ordersSensitive || reportsSensitive;
        if (sectionSensitive) {
            sensitiveSections.add(SECTION_IMAGING);
        }
        // The reach is counted on the rows that surfaced, from the entities —
        // the report DTO carries no hospital id.
        Map<String, Long> reach = CrossHospitalReachRecorder.reachOf(
            orders.stream().map(o -> CrossHospitalReachRecorder.hospitalIdOf(o.getHospital())).toList(), hospitalId);
        CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
            reports.stream().map(r -> CrossHospitalReachRecorder.hospitalIdOf(r.getHospital())).toList(), hospitalId));
        return new ImagingBundle(orderDtos, reportDtos, sectionSensitive, reach);
    }

    private List<NursingNoteResponseDTO> collectDoctorRecordNursingNotes(
        UUID patientId,
        UUID hospitalId,
        Set<UUID> readableHospitalIds,
        boolean unlocked,
        boolean includeSensitive,
        int limit,
        Set<String> sensitiveSections
    ) {
        List<NursingNote> notes = nursingNoteRepository
            .findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, readableHospitalIds).stream()
            .filter(note -> maySurface(note.getHospital(), hospitalId, sensitivityClassifier.effectiveCategory(note), unlocked))
            .toList();
        boolean sectionSensitive = notes.stream().anyMatch(this::isSensitiveNursingNote);
        List<NursingNoteResponseDTO> responses = notes.stream()
            .filter(note -> includeSensitive || !isSensitiveNursingNote(note))
            .map(nursingNoteMapper::toResponse)
            .limit(limit)
            .toList();
        if (sectionSensitive) {
            sensitiveSections.add(SECTION_NOTES);
        }
        return responses;
    }

    private MedicalHistoryBundle collectDoctorRecordMedicalHistory(
        UUID patientId,
        UUID hospitalId,
        Set<UUID> readableHospitalIds,
        boolean unlocked,
        boolean includeSensitive,
        int limit
    ) {
        List<PatientProblem> problems = patientProblemRepository
            .findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds).stream()
            // QA D1240 (round 25): the record summary (and its exports) leaves out a
            // diagnosis removed as entered in error.
            .filter(problem -> !problem.isEnteredInError())
            .filter(problem -> maySurface(problem.getHospital(), hospitalId,
                sensitivityClassifier.effectiveCategory(problem), unlocked))
            .toList();
        Comparator<PatientProblem> problemComparator = Comparator
            .comparing(PatientProblem::getOnsetDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PatientProblem::getLastReviewedAt, Comparator.nullsLast(Comparator.reverseOrder()));
        boolean problemSensitive = problems.stream().anyMatch(this::isSensitiveProblem);
        List<PatientProblemResponseDTO> problemDtos = problems.stream()
            .sorted(problemComparator)
            .filter(problem -> includeSensitive || !isSensitiveProblem(problem))
            .map(patientProblemMapper::toResponseDto)
            .limit(limit)
            .toList();

        List<PatientSurgicalHistory> surgicalHistory = patientSurgicalHistoryRepository
            .findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds);
        Comparator<PatientSurgicalHistory> surgicalComparator = Comparator
            .comparing(PatientSurgicalHistory::getProcedureDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PatientSurgicalHistory::getLastUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()));
        List<PatientSurgicalHistoryResponseDTO> surgicalDtos = surgicalHistory.stream()
            .sorted(surgicalComparator)
            .map(patientSurgicalHistoryMapper::toResponseDto)
            .limit(limit)
            .toList();

        List<AdvanceDirective> directives = advanceDirectiveRepository
            .findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds);
        Comparator<AdvanceDirective> directiveComparator = Comparator
            .comparing(AdvanceDirective::getEffectiveDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(AdvanceDirective::getLastReviewedAt, Comparator.nullsLast(Comparator.reverseOrder()));
        List<AdvanceDirectiveResponseDTO> directiveDtos = directives.stream()
            .sorted(directiveComparator)
            .map(advanceDirectiveMapper::toResponseDto)
            .limit(limit)
            .toList();

        // Surgical history and directives carry no tag (E9 #63): only the problems can flag the section.
        boolean sectionSensitive = problemSensitive;
        return new MedicalHistoryBundle(problemDtos, surgicalDtos, directiveDtos, sectionSensitive);
    }

    private int resolveNotesLimit(Integer requestedLimit, int fallback) {
        if (requestedLimit == null) {
            return fallback;
        }
        return resolveTimelineLimit(requestedLimit);
    }

    /*
     * E9 #63 — what "sensitive" means on this chart. A row is sensitive when the
     * classifier says so: its own tag, or its encounter's tag, or that
     * encounter's department default (E8 #51). The English keyword lists that
     * used to sit here matched substrings against French clinical text; they
     * never fired, and "trauma" would have made an orthopaedic note sensitive.
     * Two structured flags stay because they are clinical alerts the
     * includeSensitive toggle has always gated, not privacy categories: a
     * life-threatening allergy, and a high-risk or anomalous ultrasound.
     */
    private boolean isSensitiveProblem(PatientProblem problem) {
        return problem != null && sensitivityClassifier.effectiveCategory(problem) != null;
    }

    private boolean isSensitiveNursingNote(NursingNote note) {
        return note != null && sensitivityClassifier.effectiveCategory(note) != null;
    }

    private boolean isSensitiveUltrasoundOrder(UltrasoundOrder order) {
        return order != null && Boolean.TRUE.equals(order.getIsHighRiskPregnancy());
    }

    private boolean isSensitiveUltrasoundReport(UltrasoundReport report) {
        return report != null
            && (Boolean.TRUE.equals(report.getAnomaliesDetected())
                || Boolean.TRUE.equals(report.getSpecialistReferralNeeded()));
    }

    private void logDoctorRecordAudit(
        Patient patient,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        String reason,
        boolean includeSensitive,
        DoctorPatientRecordDTO response,
        Set<String> sensitiveSections
    ) {
        try {
            UUID effectiveUserId = requesterUserId != null
                ? requesterUserId
                : Optional.ofNullable(assignment.getUser()).map(User::getId).orElse(null);
            if (effectiveUserId == null) {
                log.warn("Unable to resolve user id for doctor record audit log.");
                return;
            }
            Map<String, Object> details = new HashMap<>();
            putIfNotNull(details, "reason", reason);
            details.put("includeSensitive", includeSensitive);
            details.put("sensitiveSections", new ArrayList<>(sensitiveSections));
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("allergies", sizeOf(response.getAllergies()));
            counts.put("medications", sizeOf(response.getMedications()));
            counts.put("labResults", sizeOf(response.getLabResults()));
            counts.put("imagingOrders", sizeOf(response.getImagingOrders()));
            counts.put("imagingReports", sizeOf(response.getImagingReports()));
            counts.put("notes", sizeOf(response.getNotes()));
            counts.put("recentEncounters", sizeOf(response.getRecentEncounters()));
            counts.put("problems", sizeOf(response.getProblems()));
            counts.put("surgicalHistory", sizeOf(response.getSurgicalHistory()));
            counts.put("advanceDirectives", sizeOf(response.getAdvanceDirectives()));
            details.put("sectionCounts", counts);

            AuditEventRequestDTO auditEvent = AuditEventRequestDTO.builder()
                .userId(effectiveUserId)
                .assignmentId(assignment.getId())
                .userName(resolveUserDisplayName(assignment))
                .roleName(assignment.getRole() != null ? assignment.getRole().getName() : null)
                .hospitalName(assignment.getHospital() != null ? assignment.getHospital().getName() : null)
                .resourceId(patient.getId() != null ? patient.getId().toString() : null)
                .entityType(AUDIT_ENTITY_PATIENT)
                .eventType(AuditEventType.PATIENT_ACCESS)
                .status(AuditStatus.SUCCESS)
                .eventDescription("Doctor record view")
                .details(details)
                .build();
            auditEventLogService.logEvent(auditEvent);
        } catch (RuntimeException ex) {
            log.warn("Failed to log doctor record access", ex);
        }
    }

    private int severityOrder(AllergySeverity severity) {
        if (severity == null) {
            return 3;
        }
        return switch (severity) {
            case LIFE_THREATENING -> 0;
            case SEVERE -> 1;
            case MODERATE -> 2;
            default -> 3;
        };
    }

    private int sizeOf(List<?> list) {
        return list == null ? 0 : list.size();
    }

    private record MedicalHistoryBundle(
        List<PatientProblemResponseDTO> problems,
        List<PatientSurgicalHistoryResponseDTO> surgicalHistory,
        List<AdvanceDirectiveResponseDTO> advanceDirectives,
        boolean sensitive
    ) {}

    private record ImagingBundle(
        List<UltrasoundOrderResponseDTO> orders,
        List<UltrasoundReportResponseDTO> reports,
        boolean sensitive,
        Map<String, Long> reach
    ) {}

    private boolean shouldIncludeCategory(Set<String> filters, String category) {
        if (category == null || filters == null || filters.isEmpty()) {
            return true;
        }
        return filters.contains(category);
    }

    private String formatEncounterSummary(Encounter encounter) {
        // QA D996: the visit type in the reader's language ("Hospitalisation"), not "INPATIENT".
        String type = encounter.getEncounterType() != null
            ? com.example.hms.service.timeline.VisitTimelineRows.label(encounter.getEncounterType())
            : com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.ENCOUNTER");
        StringBuilder summary = new StringBuilder(type);
        if (encounter.getDepartment() != null && encounter.getDepartment().getName() != null) {
            summary.append(" · ").append(encounter.getDepartment().getName());
        }
        if (encounter.getNotes() != null && !encounter.getNotes().isBlank()) {
            summary.append(" — ").append(truncate(encounter.getNotes()));
        }
        return summary.toString();
    }

    private String formatPrescriptionSummary(Prescription prescription) {
        String medication = Optional.ofNullable(prescription.getMedicationDisplayName())
            .orElse(prescription.getMedicationName());
        StringBuilder summary = new StringBuilder(medication != null ? medication
            : com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.PRESCRIPTION"));
        if (prescription.getDosage() != null) {
            summary.append(" · ").append(prescription.getDosage());
        }
        if (prescription.getFrequency() != null) {
            summary.append(" · ").append(prescription.getFrequency());
        }
        return summary.toString();
    }

    private String formatLabResultSummary(LabResult result) {
        // QA D958: the test's name ("Glycémie à jeun"), never the clinical
        // indication ("Fièvre 39,2 °C … suspicion de paludisme").
        com.example.hms.model.LabTestDefinition test = Optional.ofNullable(result.getLabOrder())
            .map(LabOrder::getLabTestDefinition)
            .orElse(null);
        String testName = test == null ? null
            : Optional.ofNullable(test.getName()).filter(s -> !s.isBlank()).orElse(test.getTestCode());
        String label = testName != null && !testName.isBlank() ? testName
            : com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.LAB_RESULT");
        // QA D740: an unreleased value stays in the laboratory.
        // QA D1079: the label and its value are joined by the reader's
        // typography ("Glycémie à jeun : 5,6 g/L" in French), not a glued colon.
        if (!ClinicalLabResultView.showsValue(result)) {
            return labelValue(label, com.example.hms.utility.MessageUtil.resolveOrRaw("lab.result.pendingRelease"));
        }
        // QA D1106: the value in the reader's notation ("0,92" in French).
        StringBuilder summary = new StringBuilder(
            labelValue(label, com.example.hms.utility.DisplayNumbers.labValue(result.getResultValue())));
        // QA D1016: the timeline says the value corrects a released one.
        if (com.example.hms.service.lab.LabResultCorrections.isCorrection(result)) {
            summary.append(" (").append(com.example.hms.utility.MessageUtil.resolveOrRaw("lab.result.correctedLabel")).append(")");
        }
        // QA D958 / D1095: the unit of the result, else the test's own unit.
        String unit = com.example.hms.mapper.LabResultMapper.unitOf(result);
        if (unit != null) {
            summary.append(" ").append(unit);
        }
        return summary.toString();
    }

    /** QA D1079: "label: value" from the bundle (FR "label : value"); plain "label: value" with no bundle. */
    static String labelValue(String label, String value) {
        String joined = com.example.hms.utility.MessageUtil.resolveOrRaw(LAB_SUMMARY_LABEL_VALUE_KEY, label, value);
        return LAB_SUMMARY_LABEL_VALUE_KEY.equals(joined) ? label + ": " + value : joined;
    }

    private String formatAllergySummary(PatientAllergy allergy) {
        String allergen = Optional.ofNullable(allergy.getAllergenDisplay())
            .orElseGet(() -> com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.ALLERGY"));
        // QA D333: the severity in the reader's language, not the enum constant.
        // QA D1134: "gravité : légère", agreeing with its feminine noun (was a bare masculine "léger").
        String severity = com.example.hms.utility.MessageUtil.resolveOrRaw("cds.severity."
            + (allergy.getSeverity() != null ? allergy.getSeverity().name() : LOG_UNKNOWN));
        return allergen + " (" + com.example.hms.utility.MessageUtil.resolveOrRaw("cds.patientView.severity", severity)
            + ")";
    }

    private String formatImagingOrderSummary(UltrasoundOrder order) {
        String modality = Optional.ofNullable(order.getScanType())
            .map(com.example.hms.service.timeline.VisitTimelineRows::label)
            .orElseGet(() -> com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.IMAGING"));
        StringBuilder summary = new StringBuilder(modality);
        if (order.getClinicalIndication() != null && !order.getClinicalIndication().isBlank()) {
            summary.append(" · ").append(truncate(order.getClinicalIndication()));
        }
        return summary.toString();
    }

    private String formatImagingReportSummary(UltrasoundReport report) {
        String scan = Optional.ofNullable(report.getUltrasoundOrder())
            .map(UltrasoundOrder::getScanType)
            .map(com.example.hms.service.timeline.VisitTimelineRows::label)
            .orElseGet(() -> com.example.hms.utility.MessageUtil.resolveOrRaw("timeline.category.IMAGING"));
        StringBuilder summary = new StringBuilder(scan);
        if (report.getFindingsSummary() != null && !report.getFindingsSummary().isBlank()) {
            summary.append(" — ").append(truncate(report.getFindingsSummary()));
        }
        return summary.toString();
    }

    private String formatProcedureSummary(PatientSurgicalHistory history) {
        String procedure = Optional.ofNullable(history.getProcedureDisplay()).orElse("Procedure");
        StringBuilder summary = new StringBuilder(procedure);
        if (history.getProcedureDate() != null) {
            summary.append(" · ").append(history.getProcedureDate());
        }
        return summary.toString();
    }

    private boolean isSensitiveEncounter(Encounter encounter) {
        return encounter != null && sensitivityClassifier.effectiveCategory(encounter) != null;
    }

    /** A row with no hospital, or the acting hospital's own, is local (mirrors {@code CrossHospitalRows}). */
    private static boolean isLocalRow(Hospital rowHospital, UUID actingHospitalId) {
        return rowHospital == null || rowHospital.getId() == null || rowHospital.getId().equals(actingHospitalId);
    }

    /** A prescription carries no tag of its own; its category rides on the encounter that wrote it. */
    private boolean isSensitiveMedication(Prescription prescription) {
        return prescription != null && prescription.getEncounter() != null
            && sensitivityClassifier.effectiveCategory(prescription.getEncounter()) != null;
    }

    /** Same as prescriptions: the category rides on the lab order's encounter. */
    private boolean isSensitiveLabResult(LabResult result) {
        return result != null && result.getLabOrder() != null && result.getLabOrder().getEncounter() != null
            && sensitivityClassifier.effectiveCategory(result.getLabOrder().getEncounter()) != null;
    }

    private boolean isSensitiveAllergy(PatientAllergy allergy) {
        return allergy != null && allergy.getSeverity() == AllergySeverity.LIFE_THREATENING;
    }

    private String resolveStaffName(Encounter encounter) {
        return resolveStaffDisplayName(encounter.getStaff());
    }

    private String resolveStaffDisplayName(Staff staff) {
        if (staff == null) {
            return null;
        }
        String staffName = staff.getFullName();
        if (staffName != null && !staffName.isBlank()) {
            return staffName;
        }
        return staff.getName();
    }

    private String resolvePatientName(Patient patient) {
        if (patient == null) {
            return null;
        }
        String full = patient.getFullName();
        return full == null ? patient.getEmail() : full;
    }

    private String normalizeAccessReason(String reason) {
        if (reason == null) {
            return null;
        }
        String trimmed = reason.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed;
    }

    private int resolveTimelineLimit(Integer requestedLimit) {
        if (requestedLimit == null || requestedLimit < 1) {
            return DEFAULT_TIMELINE_LIMIT;
        }
        return Math.min(MAX_TIMELINE_LIMIT, requestedLimit);
    }

    private Set<String> normalizeCategoryFilters(List<String> categories) {
        if (categories == null || categories.isEmpty()) {
            return Collections.emptySet();
        }
        return categories.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(String::toUpperCase)
            .collect(Collectors.toSet());
    }

    private void logTimelineAudit(Patient patient, UUID requesterUserId, UserRoleHospitalAssignment assignment,
                                  String reason, boolean includeSensitive, int entryCount) {
        try {
            UUID effectiveUserId = requesterUserId != null
                ? requesterUserId
                : Optional.ofNullable(assignment.getUser()).map(User::getId).orElse(null);
            if (effectiveUserId == null) {
                log.warn("Unable to resolve user id for patient timeline audit log.");
                return;
            }
            Map<String, Object> details = new HashMap<>();
            putIfNotNull(details, "reason", reason);
            details.put("includeSensitive", includeSensitive);
            details.put("entries", entryCount);

            AuditEventRequestDTO auditEvent = AuditEventRequestDTO.builder()
                .userId(effectiveUserId)
                .assignmentId(assignment.getId())
                .userName(resolveUserDisplayName(assignment))
                .roleName(assignment.getRole() != null ? assignment.getRole().getName() : null)
                .hospitalName(assignment.getHospital() != null ? assignment.getHospital().getName() : null)
                .resourceId(patient.getId() != null ? patient.getId().toString() : null)
                .entityType(AUDIT_ENTITY_PATIENT)
                .eventType(AuditEventType.PATIENT_ACCESS)
                .status(AuditStatus.SUCCESS)
                .eventDescription("Doctor timeline view")
                .details(details)
                .build();
            auditEventLogService.logEvent(auditEvent);
        } catch (RuntimeException ex) {
            log.warn("Failed to log doctor timeline access", ex);
        }
    }

    private String resolveUserDisplayName(UserRoleHospitalAssignment assignment) {
        if (assignment == null || assignment.getUser() == null) {
            return null;
        }
        User user = assignment.getUser();
        String first = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String last = user.getLastName() != null ? user.getLastName().trim() : "";
        String full = (first + " " + last).trim();
        if (!full.isEmpty()) {
            return full;
        }
        return user.getUsername();
    }

    private LocalDateTime coalesce(LocalDateTime primary, LocalDateTime fallback) {
        return primary != null ? primary : fallback;
    }

    private LocalDateTime toDateTime(LocalDate date) {
        return date != null ? date.atStartOfDay() : null;
    }

    private void putIfNotNull(Map<String, Object> metadata, String key, Object value) {
        if (metadata != null && key != null && value != null) {
            metadata.put(key, value);
        }
    }

    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 157) + "…" : trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String buildLowercaseContainsPattern(String input) {
        String normalized = trimToNull(input);
        if (normalized == null) {
            return null;
        }
        String escaped = escapeLike(normalized.toLowerCase(Locale.ROOT));
        return "%" + escaped + "%";
    }


    private static String escapeLike(String value) {
        return value
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
    }

    /**
     * QA D3901: the answer about ONE chart, read or just written, carries its complete safety facts: the
     * laboratory's confirmed group and the allo-immunisation flag, which follows the patient from every hospital.
     * A screen replaces the patient it shows with a write's answer (the demographics edit, the chart restriction),
     * so a write that answered without the flag took the alert off the header until a reload. Lists keep
     * {@link #buildPatientDto}: the flag is read, and accounted, per chart shown, never per row of a list. Not for
     * the front desk, whose answer has the group removed (RCPT-CLIN): a flag it never sees is not read for it.
     */
    private PatientResponseDTO chartDto(Patient patient, UUID hospitalId) {
        PatientResponseDTO dto = buildPatientDto(patient, hospitalId);
        if (dto != null && patient != null && bloodGroupStatus != null
                && !com.example.hms.controller.support.ReceptionistResponseShaping.isReceptionistOnly()) {
            dto.setBloodGroup(bloodGroupStatus.withAntibodies(patient, hospitalId));
        }
        return dto;
    }

    private List<PatientResponseDTO> buildPatientDtos(List<Patient> patients, UUID hospitalId) {
        List<PatientResponseDTO> mapped = patientMapper.toPatientDTOs(patients, hospitalId);
        for (int index = 0; index < patients.size(); index++) {
            shapePatientDto(patients.get(index), hospitalId, mapped.get(index));
        }
        return mapped;
    }

    private PatientResponseDTO buildPatientDto(Patient patient, UUID hospitalId) {
        return shapePatientDto(patient, hospitalId, patientMapper.toPatientDTO(patient, hospitalId));
    }

    private PatientResponseDTO shapePatientDto(Patient patient, UUID hospitalId, PatientResponseDTO dto) {
        if (patient == null || dto == null || patient.getId() == null) {
            return dto;
        }

        // QA D110: the allergy summary column covers every hospital's rows. For a patient
        // who opted out of record sharing, a reader elsewhere sees only this hospital's.
        // QA D504: unless a break-the-glass session overrides the opt-out.
        // QA D504 (round 2): and the row says so, so the column never looks complete.
        if (hospitalId != null
                && com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
                    patientAllergyRepository, recordAccessPolicy, currentPrincipalUserId(), patient.getId(), hospitalId)) {
            dto.setAllergiesWithheld(true);
            // Same condition (opt-out, not overridden): every other list is narrowed too.
            dto.setRecordsWithheld(true);
        }
        if (dto.isAllergiesWithheld() && dto.getAllergies() != null) {
            dto.setAllergies(com.example.hms.service.allergy.PatientAllergySummarySync.summarize(
                patientAllergyRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId)));
        }

        patientVitalSignService.getLatestSnapshot(patient.getId(), hospitalId)
            .ifPresent(snapshot -> {
                dto.setLastVitals(snapshot);
                if (snapshot.getHeartRate() != null) {
                    dto.setHr(snapshot.getHeartRate());
                }
                if (snapshot.getBloodPressure() != null) {
                    dto.setBp(snapshot.getBloodPressure());
                }
                if (snapshot.getSpo2() != null) {
                    dto.setSpo2(snapshot.getSpo2());
                }
            });

        return dto;
    }

    private boolean applyNullable(String value, Consumer<String> setter) {
        if (setter == null || value == null) {
            return false;
        }
        String normalized = trimToNull(value);
        setter.accept(normalized);
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<com.example.hms.payload.dto.PatientAddressHistoryDTO> getAddressHistory(
            UUID patientId, UUID hospitalId) {
        // Cross-tenant collapse: a foreign patient and a nonexistent one get
        // the IDENTICAL not-found — distinct errors would let a caller probe
        // which UUIDs exist at other hospitals (same stance as $everything's
        // loadAndVerifyTenantOwnedPatient).
        boolean visible = patientRepository.findByIdUnscoped(patientId)
            .map(p -> p.isRegisteredInHospital(hospitalId))
            .orElse(false);
        if (!visible) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }
        return addressHistoryRepository.findByPatient_IdOrderByCreatedAtDesc(patientId).stream()
            .map(h -> com.example.hms.payload.dto.PatientAddressHistoryDTO.builder()
                .id(h.getId())
                .patientId(patientId)
                .address(h.getAddress())
                .city(h.getCity())
                .country(h.getCountry())
                .replacedAt(h.getCreatedAt())
                .build())
            .toList();
    }

    private String joinChronicConditions(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(token -> !token.isEmpty())
            .collect(Collectors.joining(","));
    }
}
