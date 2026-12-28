package com.example.hms.service.impl;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AdmissionMapper;
import com.example.hms.model.Admission;
import com.example.hms.model.AdmissionOrderSet;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.AdmissionDischargeRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderExecutionRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetResponseDTO;
import com.example.hms.payload.dto.AdmissionRequestDTO;
import com.example.hms.payload.dto.AdmissionResponseDTO;
import com.example.hms.payload.dto.AdmissionUpdateRequestDTO;
import com.example.hms.repository.AdmissionOrderSetRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.AdmissionService;
import com.example.hms.service.BedAssignmentService;
import com.example.hms.service.EncounterAutoCompletionService;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.service.recordaccess.CrossHospitalRows;
import com.example.hms.service.recordaccess.SensitivityClassifier;
import com.example.hms.service.recordaccess.BreakGlassGate;

/**
 * Implementation of AdmissionService
 */
@Service
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.MIDWIFE_LABOUR_ADMISSION)
public class AdmissionServiceImpl implements AdmissionService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AdmissionServiceImpl.class);
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String DEPARTMENT_NOT_FOUND_KEY = "department.notFound";
    private static final String ADMISSION_NOT_FOUND_KEY = "admission.notFound";
    private static final String ORDER_SET_NOT_FOUND_KEY = "orderSet.notFound";
    private static final java.util.Set<com.example.hms.enums.AdmissionStatus> CLOSED_STAY_STATUSES =
        java.util.EnumSet.of(com.example.hms.enums.AdmissionStatus.DISCHARGED,
            com.example.hms.enums.AdmissionStatus.CANCELLED,
            com.example.hms.enums.AdmissionStatus.TRANSFERRED,
            com.example.hms.enums.AdmissionStatus.DECEASED,
            com.example.hms.enums.AdmissionStatus.CLOSED_IN_ERROR);


    /**
     * Self-reference for proxy-routed internal calls
     * ({@link #getAllAdmissions(String, LocalDateTime, LocalDateTime)}
     * → {@link #getAdmissionsByHospital(UUID, String, LocalDateTime, LocalDateTime)}).
     * Sonar S6809 — see PatientServiceImpl.setSelf for the full
     * rationale and pattern docstring.
     */
    private AdmissionService self;

    @Autowired
    public void setSelf(@Lazy AdmissionService self) {
        this.self = self;
    }

    private final AdmissionRepository admissionRepository;
    private final AdmissionOrderSetRepository orderSetRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final DepartmentRepository departmentRepository;
    private final com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    private final EncounterAutoCompletionService encounterAutoCompletion;
    private final com.example.hms.service.AdmissionStayEncounterService stayEncounters;
    private final BedAssignmentService bedAssignmentService;
    private final AdmissionMapper admissionMapper;
    private final RoleValidator roleValidator;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final SensitivityClassifier sensitivityClassifier;
    private final BreakGlassGate breakGlassGate;
    private final com.example.hms.repository.BillingInvoiceRepository billingInvoiceRepository;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** QA D603: the stay statuses that may still be cancelled. */
    private static final java.util.Set<com.example.hms.enums.AdmissionStatus> CANCELLABLE_STATUSES = java.util.EnumSet.of(
        com.example.hms.enums.AdmissionStatus.PENDING, com.example.hms.enums.AdmissionStatus.ACTIVE,
        com.example.hms.enums.AdmissionStatus.ON_LEAVE);

    /**
     * QA D84 (D28 family): the admitting and attending providers must hold a
     * physician role at the admission's hospital — a nurse is not one.
     */
    private void requirePhysician(Staff staff, UUID hospitalId) {
        requirePhysician(staff, hospitalId, "admission.provider.physician.required");
    }

    private void requirePhysician(Staff staff, UUID hospitalId, String refusalKey) {
        UUID userId = staff.getUser() != null ? staff.getUser().getId() : null;
        boolean physician = userId != null
            && (roleValidator.isDoctor(userId, hospitalId)
                || roleValidator.isPhysician(userId, hospitalId)
                || roleValidator.isSurgeon(userId, hospitalId));
        if (!physician) {
            throw new BusinessException(refusalKey);
        }
    }

    /** The caller is a doctor, physician or surgeon with an active assignment at {@code hospitalId}. */
    private boolean isPhysicianAt(UUID callerId, UUID hospitalId) {
        return roleValidator.isDoctor(callerId, hospitalId)
            || roleValidator.isPhysician(callerId, hospitalId)
            || roleValidator.isSurgeon(callerId, hospitalId);
    }

    /**
     * A midwife admits a woman in labour (and, policy rule 2, the newborn of a delivery she
     * attended: {@link #requireMidwifeNewbornAdmission}) and nothing else: the type is LABOR_DELIVERY, the patient
     * is obstetric-eligible (the labour-episode rule: not recorded male, not a child), and she is
     * the admitting provider herself. A named attending physician is still checked as a physician.
     * The model has no maternity ward or department type to require, so the scope is the
     * admission type and the patient.
     */
    private void requireMidwifeLabourAdmission(AdmissionRequestDTO request, Patient patient, Staff admittingProvider, UUID callerId) {
        if (request.getAdmissionType() != AdmissionType.LABOR_DELIVERY) {
            throw new com.example.hms.exception.FieldBusinessException("admissionType", "admission.midwife.laborOnly");
        }
        if (admittingProvider.getUser() == null || !callerId.equals(admittingProvider.getUser().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("admittingProviderId", "admission.midwife.selfProvider");
        }
        com.example.hms.utility.ObstetricEligibility.requireObstetricEligible(patient);
    }

    /**
     * Who admits: a physician at the hospital admits any type; a midwife there, a woman in labour
     * (policy 2) or the newborn of a delivery she attended (policy rule 2); anyone else is refused.
     */
    private void requireCallerMayAdmit(AdmissionRequestDTO request, Patient patient, Staff admittingProvider,
                                       UUID callerId, UUID hospitalId) {
        if (callerId != null && isPhysicianAt(callerId, hospitalId)) {
            requirePhysician(admittingProvider, hospitalId);
            return;
        }
        if (callerId == null || !roleValidator.isMidwife(callerId, hospitalId)) {
            throw new BusinessException("admission.caller.notPermitted");
        }
        if (request.getAdmissionType() == AdmissionType.NEWBORN && midwifeNewbornCare != null) {
            requireMidwifeNewbornAdmission(patient, hospitalId, admittingProvider, callerId);
        } else {
            requireMidwifeLabourAdmission(request, patient, admittingProvider, callerId);
        }
    }

    /**
     * Policy rule 2 (2026-11-20, provisional): a midwife admits the newborn of a delivery she
     * attended at this hospital, as its admitting provider ({@code MidwifeNewbornCare}). Any other
     * newborn, and every newborn for a nurse, stays a physician's admission.
     */
    private void requireMidwifeNewbornAdmission(Patient patient, UUID hospitalId, Staff admittingProvider, UUID callerId) {
        if (admittingProvider.getUser() == null || !callerId.equals(admittingProvider.getUser().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("admittingProviderId", "admission.midwife.selfProvider");
        }
        midwifeNewbornCare.requireNewbornOfHerDelivery(patient, hospitalId, callerId);
    }

    /** Policy rule 2: the midwife's newborn and maternity-ward reach (setter-injected, like the safeguarding screen). */
    private com.example.hms.service.maternity.MidwifeNewbornCare midwifeNewbornCare;

    @Autowired
    void setMidwifeNewbornCare(com.example.hms.service.maternity.MidwifeNewbornCare midwifeNewbornCare) {
        this.midwifeNewbornCare = midwifeNewbornCare;
    }

    @Override
    @Transactional
    public AdmissionResponseDTO admitPatient(AdmissionRequestDTO request) {
        if (request.getCustomOrders() != null && request.getCustomOrders().stream()
                .anyMatch(row -> row != null && (row.containsKey("sourceOrderSetId")
                    || row.containsKey("sourceOrderSetVersion") || row.containsKey("orderingStaffId")))) {
            throw new com.example.hms.exception.FieldBusinessException("customOrders", "admission.customOrders.orderSetOnly");
        }
        Patient patient = patientRepository.findByIdUnscoped(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", request.getPatientId()));
        
        // QA D262: the admitting hospital is the caller's acting scope; the body's id is a claim.
        requireActingAt(request.getHospitalId(), HOSPITAL_NOT_FOUND_KEY, request.getHospitalId());
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, request.getHospitalId()));
        // ...and the patient is one this hospital registered.
        if (!registrationRepository.existsByPatientIdAndHospitalId(patient.getId(), hospital.getId())) {
            throw new ResourceNotFoundException("patient.notFound", request.getPatientId());
        }
        
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA R117 RT-F-02: a stay opens when she is admitted, never ahead of time (there is no planned stay).
        // The request DTO says so to the screen; this holds for a caller that does not come through it.
        com.example.hms.service.support.StayTimeRule.requireNotOpenedInFuture(request.getAdmissionDateTime());
        Staff admittingProvider = staffRepository.findById(request.getAdmittingProviderId())
            .orElseThrow(() -> new ResourceNotFoundException("admission.admittingProvider.notFound", request.getAdmittingProviderId()));

        // The caller's role AT THE TARGET hospital decides the path: a physician admits any type,
        // a midwife (not a physician there) only a woman in labour, anyone else is refused. A role
        // held at another of her hospitals counts for nothing here.
        UUID callerId = roleValidator.getCurrentUserId();
        UUID targetHospitalId = hospital.getId();
        requireCallerMayAdmit(request, patient, admittingProvider, callerId, targetHospitalId);
        com.example.hms.service.support.ActivePractitionerGuard.require(admittingProvider, "admittingProviderId");

        // QA D304: one open stay per patient. The patient row lock serialises two
        // concurrent admissions, so the second one sees the first and is refused.
        // QA R117-I-01: "close it first" is no help to a hospital that has no stay to close, so the refusal
        // says whose stay it is; the stay she left in labour for this hospital refuses nothing.
        com.example.hms.service.support.OpenStayRule
            .refusalUnderPatientLock(patientRepository, admissionRepository, patient.getId(), hospital.getId())
            .ifPresent(refusal -> {
                throw new com.example.hms.exception.ConflictException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                    refusal == com.example.hms.service.support.OpenStayRule.Refusal.OPEN_HERE
                        ? "admission.patient.alreadyAdmitted" : "admission.patient.alreadyAdmittedElsewhere"));
            });

        Admission admission = new Admission();
        admission.setPatient(patient);
        admission.setHospital(hospital);
        admission.setAdmittingProvider(admittingProvider);
        
        if (request.getDepartmentId() != null) {
            admission.setDepartment(loadDepartmentAt(request.getDepartmentId(), hospital.getId()));
        }
        
        if (request.getAttendingPhysicianId() != null) {
            Staff attending = staffRepository.findById(request.getAttendingPhysicianId())
                .orElseThrow(() -> new ResourceNotFoundException("admission.attendingPhysician.notFound", request.getAttendingPhysicianId()));
            requirePhysician(attending, hospital.getId());
            com.example.hms.service.support.ActivePractitionerGuard.require(attending, "attendingPhysicianId");
            admission.setAttendingPhysician(attending);
        }

        admission.setRoomBed(request.getRoomBed());
        admission.setAdmissionType(request.getAdmissionType());
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setAcuityLevel(request.getAcuityLevel());
        admission.setAdmissionDateTime(request.getAdmissionDateTime());
        // QA R117 RT-K: an expected end is never before the admission it is about.
        com.example.hms.service.support.StayTimeRule.requireEndNotBeforeStart("expectedDischargeDateTime",
            request.getExpectedDischargeDateTime(), request.getAdmissionDateTime());
        admission.setExpectedDischargeDateTime(request.getExpectedDischargeDateTime());
        admission.setChiefComplaint(request.getChiefComplaint());
        admission.setPrimaryDiagnosisCode(request.getPrimaryDiagnosisCode());
        admission.setPrimaryDiagnosisDescription(request.getPrimaryDiagnosisDescription());
        admission.setSecondaryDiagnoses(request.getSecondaryDiagnoses());
        admission.setAdmissionSource(request.getAdmissionSource());
        admission.setCustomOrders(request.getCustomOrders());
        admission.setAdmissionNotes(request.getAdmissionNotes());
        admission.setInsuranceAuthNumber(request.getInsuranceAuthNumber());
        admission.setMetadata(request.getMetadata());

        // Apply order sets if specified
        if (request.getOrderSetIds() != null && !request.getOrderSetIds().isEmpty()) {
            admission.setAppliedOrderSets(loadOrderSetsAt(request.getOrderSetIds(), hospital.getId()));
        }

        admission = admissionRepository.save(admission);
        // QA R101-04: a room typed at admission is held from the admission's own time.
        bedAssignmentService.followTypedRoom(admission, admission.getAdmissionDateTime());
        // QA D764: the registration's stay status follows the stay.
        syncRegistrationStayStatus(admission, com.example.hms.enums.PatientStayStatus.ADMITTED);
        // QA D98/D135: the stay opens its own INPATIENT encounter, so notes,
        // the discharge summary and the after-visit summary have a home.
        stayEncounters.openStayEncounter(admission);
        // QA D712: the emergency visit / same-day consultation ends with the admission.
        encounterAutoCompletion.completeVisitsThatLedToAdmission(admission);
        // QA R97-38: her active labour episode here, opened before this admission, now names this stay.
        if (laborService != null && com.example.hms.service.maternity.LabourStayLink.isLabourStay(admission)) {
            laborService.linkActiveEpisodeToStay(patient.getId(), hospital.getId(), admission.getId());
        }
        // r53 (provisional, pending approval): a minor's labour admission opens a safeguarding review after the
        // commit. It never blocks or delays this admission.
        if (admission.getAdmissionType() == AdmissionType.LABOR_DELIVERY && minorLabourSafeguarding != null) {
            minorLabourSafeguarding.onLabourAdmission(patient, hospital.getId(), admission.getAdmissionDateTime(),
                com.example.hms.model.safeguarding.SafeguardingReview.SOURCE_ADMISSION, admission.getId(), callerId);
        }
        return admissionMapper.toResponseDTO(admission);
    }

    /** QA R97-38: the labour service writes the episode's stay (setter-injected, lazily: no cycle at start). */
    private com.example.hms.service.LaborService laborService;

    @Autowired
    void setLaborService(@Lazy com.example.hms.service.LaborService laborService) {
        this.laborService = laborService;
    }

    /** r53: the safeguarding screen of a labour admission (setter-injected, like the audit service below). */
    private com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding;

    @Autowired
    void setMinorLabourSafeguarding(com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding) {
        this.minorLabourSafeguarding = minorLabourSafeguarding;
    }

    @Override
    @Transactional(readOnly = true)
    public AdmissionResponseDTO getAdmission(UUID admissionId) {
        Admission admission = admissionRepository.findById(admissionId)
            .orElseThrow(() -> new ResourceNotFoundException(ADMISSION_NOT_FOUND_KEY, admissionId));
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && admission.getHospital() != null
                && !activeHospitalId.equals(admission.getHospital().getId())) {
            throw new ResourceNotFoundException(ADMISSION_NOT_FOUND_KEY, admissionId);
        }
        return admissionMapper.toResponseDTO(admission);
    }

    @Override
    @Transactional
    public AdmissionResponseDTO updateAdmission(UUID admissionId, AdmissionUpdateRequestDTO request) {
        // QA D262: a write loads under the same tenant guard as the read.
        Admission admission = loadTenantScopedAdmission(admissionId);
        requireWritableBy(admission, request);

        if (request.getDepartmentId() != null) {
            admission.setDepartment(loadDepartmentAt(request.getDepartmentId(), admission.getHospital().getId()));
            // QA D804: the stay's encounter moves with the admission.
            stayEncounters.followStayDepartment(admission);
        }

        if (request.getAttendingPhysicianId() != null) {
            Staff attending = staffRepository.findById(request.getAttendingPhysicianId())
                .orElseThrow(() -> new ResourceNotFoundException("admission.attendingPhysician.notFound", request.getAttendingPhysicianId()));
            requirePhysician(attending, admission.getHospital().getId());
            com.example.hms.service.support.ActivePractitionerGuard.requireIfChanged(admission.getAttendingPhysician(), attending, "attendingPhysicianId");
            admission.setAttendingPhysician(attending);
        }

        applyRoomBed(admission, request.getRoomBed());
        if (request.getAcuityLevel() != null) admission.setAcuityLevel(request.getAcuityLevel());
        // QA R117 RT-K: an expected end is never before the admission it is about.
        com.example.hms.service.support.StayTimeRule.requireEndNotBeforeStart("expectedDischargeDateTime",
            request.getExpectedDischargeDateTime(), admission.getAdmissionDateTime());
        if (request.getExpectedDischargeDateTime() != null) admission.setExpectedDischargeDateTime(request.getExpectedDischargeDateTime());
        if (request.getAdmissionNotes() != null) admission.setAdmissionNotes(request.getAdmissionNotes());
        // QA D1672: the corrected complaint was dropped behind a 200.
        if (request.getChiefComplaint() != null) admission.setChiefComplaint(request.getChiefComplaint().strip());
        if (request.getMetadata() != null) admission.setMetadata(request.getMetadata());

        if (request.getSecondaryDiagnosesToAdd() != null) {
            Admission updatingAdmission = admission;
            request.getSecondaryDiagnosesToAdd().forEach(diagnosis ->
                updatingAdmission.addSecondaryDiagnosis(diagnosis.get("code"), diagnosis.get("description"))
            );
        }

        admission = admissionRepository.save(admission);
        // QA R101-04: a room typed (or cleared) on a stay with no structured bed is held from now.
        bedAssignmentService.followTypedRoom(admission, null);
        return admissionMapper.toResponseDTO(admission);
    }

    /**
     * QA D1428 (round 34): a closed stay's record is protected, as D1393 says a
     * cancelled stay never happened; the PUT answered 200 and rewrote its notes,
     * acuity and room. The one edit kept after discharge is coding: a secondary
     * diagnosis added with nothing else, which rewrites nothing. A cancelled
     * stay has no coding. Late clinical documentation does not come through
     * here: it is a note addendum or the discharge summary.
     */
    private static void requireWritableBy(Admission admission, AdmissionUpdateRequestDTO request) {
        if (admission.getStatus() != AdmissionStatus.CANCELLED && isLateCodingOnly(request)) {
            return;
        }
        admission.requireOpen();
    }

    private static boolean isLateCodingOnly(AdmissionUpdateRequestDTO request) {
        return request.getSecondaryDiagnosesToAdd() != null
            && request.getDepartmentId() == null && request.getRoomBed() == null
            && request.getAcuityLevel() == null && request.getExpectedDischargeDateTime() == null
            && request.getAdmissionNotes() == null && request.getAttendingPhysicianId() == null
            && request.getChiefComplaint() == null && request.getMetadata() == null;
    }

    /**
     * QA D1428: the room of a stay that holds a bed is that bed, on every stay:
     * QA put "MA-09" on a stay lying in MA-01. Moving the patient is the bed
     * assignment or a transfer (BedAssignmentService keeps the two together).
     * The form echoes what it read, so the bed's label and the stored text are
     * not changes. A stay with no structured bed keeps its free text.
     */
    private static void applyRoomBed(Admission admission, String roomBed) {
        if (roomBed == null) {
            return;
        }
        if (admission.getBed() == null) {
            admission.setRoomBed(roomBed);
            return;
        }
        String held = BedAssignmentService.bedLabel(admission.getBed());
        String written = roomBed.strip();
        if (!written.equalsIgnoreCase(held) && !written.equalsIgnoreCase(admission.getRoomBed())) {
            throw new com.example.hms.exception.FieldBusinessException("roomBed", "admission.roomBed.notHeldBed", held);
        }
    }

    @Override
    @Transactional
    public AdmissionResponseDTO applyOrderSets(UUID admissionId, AdmissionOrderExecutionRequestDTO request) {
        // QA D262: a write loads under the same tenant guard as the read.
        Admission admission = loadTenantScopedAdmission(admissionId);
        admission.requireOpen();

        loadOrderSetsAt(request.getOrderSetIds(), admission.getHospital().getId())
            .forEach(admission::applyOrderSet);

        admission = admissionRepository.save(admission);
        return admissionMapper.toResponseDTO(admission);
    }

    /** QA R117: the open urgent alerts of the patient, confirmed at the discharge; null in a hand-built unit test. */
    private com.example.hms.service.support.DischargeOpenAlerts openAlerts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOpenAlerts(com.example.hms.service.support.DischargeOpenAlerts openAlerts) {
        this.openAlerts = openAlerts;
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO> getOpenAlerts(UUID admissionId) {
        Admission admission = loadTenantScopedAdmission(admissionId);
        return openAlerts == null ? List.of()
            : openAlerts.openAt(admission.getPatient().getId(), admission.getHospital().getId());
    }

    @Override
    @Transactional
    public AdmissionResponseDTO dischargePatient(UUID admissionId, AdmissionDischargeRequestDTO request) {
        // QA D262: a write loads under the same tenant guard as the read.
        Admission admission = loadTenantScopedAdmission(admissionId);
        // QA D267: a second discharge answered 200 and overwrote the summary,
        // the instructions and the discharge time the after-visit summary was
        // built from. A closed stay is not discharged again.
        // Under the row lock, on the status committed now: of two discharges sent together the
        // second waits here, then reads the first one's and is refused, so the stay is closed and
        // its discharge audited once (the cost estimate counts that row).
        if (CLOSED_STAY_STATUSES.contains(admission.getStatus()) || closedSinceLoaded(admissionId)) {
            throw new ConflictException("admission.discharge.alreadyClosed");
        }
        // The stay was read before its lock was held: what another writer (an HL7 transfer)
        // committed while this request waited is read again now, so this discharge is applied to
        // the stay as it stands and never writes the earlier copy back over it.
        entityManager.refresh(admission);

        Staff dischargingProvider = staffRepository.findById(request.getDischargingProviderId())
            .orElseThrow(() -> new ResourceNotFoundException("admission.dischargingProvider.notFound", request.getDischargingProviderId()));
        // QA D84/D176: the discharging provider, like the admitting one, is a
        // physician at the admission's hospital - a nurse is not one.
        requirePhysician(dischargingProvider, admission.getHospital().getId(),
            "admission.dischargingProvider.physician.required");
        // QA D503 class: the discharging provider is the caller, not a colleague named in the body.
        com.example.hms.security.CallerIdentity.requireCallerUnlessSuperAdmin(dischargingProvider);
        // QA D1596: a discharge summary already written for the stay is the one
        // source of its diagnosis, and the dialog's instructions go into it.
        String dischargeDiagnosis = stayEncounters.dischargeDiagnosisOfStay(admission,
            request.getDischargeDiagnosis(), request.getDischargeInstructions());
        List<String> alertsLeftOpen = openAlerts == null ? List.of() : openAlerts.requireConfirmed(admission.getPatient().getId(),
            admission.getHospital().getId(), request.getConfirmedOpenAlerts());

        admission.discharge(
            request.getDischargeDisposition(),
            request.getDischargeSummary(),
            request.getDischargeInstructions(),
            dischargingProvider
        );

        if (request.getFollowUpAppointments() != null) {
            admission.setFollowUpAppointments(request.getFollowUpAppointments());
        }
        addDialogFollowUp(admission, request);

        admission = admissionRepository.save(admission);
        // The discharge itself, in the audit trail (the cost estimate counts it).
        com.example.hms.service.CommittedActivityAudit.discharged(auditEventLogService, admission, alertsLeftOpen);

        // The stay's encounter carries the discharge (D151), then it and only
        // it is completed (D134).
        stayEncounters.recordDischarge(admission, dischargeDiagnosis);
        completeActiveEncounters(admission);

        // Free the structured bed (the admission keeps bed/roomBed as history)
        bedAssignmentService.releaseBed(admission);
        syncRegistrationStayStatus(admission, com.example.hms.enums.PatientStayStatus.DISCHARGED);

        return admissionMapper.toResponseDTO(admission);
    }

    /**
     * When an admission is discharged, its own non-terminal encounters
     * transition to COMPLETED automatically.
     * Delegates to the shared auto-completion service so the discharge-approval
     * path behaves identically and tracker boards get WebSocket updates.
     */
    private void completeActiveEncounters(Admission admission) {
        // QA D134: the stay's own encounters only, never the patient's
        // unrelated outpatient visit at the same hospital.
        encounterAutoCompletion.completeAdmissionEncounters(admission.getId());
        // QA D760: and the visit that led to the stay, if the admission
        // missed it (a row from before D712, or one it could not see).
        encounterAutoCompletion.completeVisitsThatLedToAdmission(admission);
    }

    @Override
    @Transactional
    public void cancelAdmission(UUID admissionId, String reason) {
        // QA D1381 (round 32): a stay is cancelled with its reason, as real
        // hospitals record why any stay is voided; it is kept on the row with
        // who and when (the DELETE is audited by the WriteAuditInterceptor).
        String cancelReason = reason == null ? "" : reason.trim();
        if (cancelReason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "admission.cancel.reasonRequired");
        }
        if (cancelReason.length() > MAX_CANCEL_REASON) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "admission.cancel.reasonTooLong",
                MAX_CANCEL_REASON);
        }
        // QA D262: a write loads under the same tenant guard as the read.
        Admission admission = loadTenantScopedAdmission(admissionId);
        // QA D603: a discharged, finalized and PAID stay was cancelled by a DELETE,
        // leaving the summary and the invoice pointing at a cancelled stay. Only a
        // stay still in progress, and never one already billed, may be cancelled.
        if (!CANCELLABLE_STATUSES.contains(admission.getStatus())) {
            throw new ConflictException("admission.cancel.notInProgress");
        }
        if (billingInvoiceRepository.existsByEncounter_AdmissionIdAndStatusNot(admission.getId(),
                com.example.hms.enums.InvoiceStatus.CANCELLED)) {
            throw new ConflictException("admission.cancel.billed");
        }
        java.util.UUID cancelledBy = com.example.hms.security.CallerIdentity.currentUserId();
        admission.cancel(cancelReason, cancelledBy, LocalDateTime.now(java.time.ZoneId.systemDefault()));
        // A cancelled admission must not keep its bed occupied
        bedAssignmentService.releaseBed(admission);
        admissionRepository.save(admission);
        // QA D1393: the stay's orders end, then its encounter, so an order written
        // from now on is an outpatient order (no discharge meaning, no bill).
        stayEncounters.recordCancellation(admission, cancelledBy);
        encounterAutoCompletion.cancelAdmissionEncounters(admission.getId());
        // QA D764: a cancelled stay never happened; the patient is registered only.
        syncRegistrationStayStatus(admission, com.example.hms.enums.PatientStayStatus.REGISTERED);
    }

    /**
     * QA D764: the registration's stay status said ADMITTED from the day the
     * patient was registered, outpatients included, because nothing ever
     * moved it. The admission is the stay, so it moves the status: ADMITTED
     * on admit, DISCHARGED on discharge, REGISTERED when cancelled. The
     * registration stays active (a discharged patient is still this
     * hospital's patient).
     */
    private void syncRegistrationStayStatus(Admission admission, com.example.hms.enums.PatientStayStatus status) {
        if (admission.getPatient() == null || admission.getHospital() == null) {
            return;
        }
        registrationRepository.findByPatientIdAndHospitalId(
                admission.getPatient().getId(), admission.getHospital().getId())
            .ifPresent(registration -> {
                registration.setStayStatus(status);
                registrationRepository.save(registration);
            });
    }

    /** QA D3308: a labouring woman's bed change out of maternity goes through the transfer order. */
    private com.example.hms.service.maternity.LabourBedMove labourBedMove;
    private com.example.hms.repository.BedRepository labourBedRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public void setLabourBedMove(com.example.hms.service.maternity.LabourBedMove labourBedMove,
                                 com.example.hms.repository.BedRepository labourBedRepository) {
        this.labourBedMove = labourBedMove;
        this.labourBedRepository = labourBedRepository;
    }

    @Override
    @Transactional
    public AdmissionResponseDTO assignBed(UUID admissionId, UUID bedId) {
        Admission admission = loadTenantScopedAdmission(admissionId);
        if (labourBedMove != null && admission.getBed() != null && bedId != null && admission.getHospital() != null) {
            UUID hospitalId = admission.getHospital().getId();
            com.example.hms.model.Bed destination =
                labourBedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId).orElse(null);
            labourBedMove.requireTransferOrderForABedChange(admission, destination, hospitalId, "bedId");
        }
        // Policy rule 2 (provisional): a midwife assigns maternity beds and cots; a NICU cot for a
        // newborn is assigned too and a physician is asked to review (a task, never a refusal).
        boolean askPhysician = midwifeNewbornCare != null
            && midwifeNewbornCare.requireBedAMidwifeMayAssign(admission, bedId);
        bedAssignmentService.assignBed(admission, bedId);
        admission = admissionRepository.save(admission);
        if (askPhysician) {
            // A new placement alerts again: the task of an earlier one is withdrawn first.
            midwifeNewbornCare.withdrawPhysicianTask(admission.getId());
            midwifeNewbornCare.askPhysicianAfterCommit(admission);
        }
        return admissionMapper.toResponseDTO(admission);
    }

    @Override
    @Transactional
    public AdmissionResponseDTO unassignBed(UUID admissionId, String reason) {
        // QA D1100 (round 19): "Retirer le lit" freed an inpatient's bed in one
        // click, with no reason recorded. The reason is required and audited.
        String releaseReason = reason == null ? "" : reason.trim();
        if (releaseReason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "admission.bed.unassignReasonRequired");
        }
        if (releaseReason.length() > MAX_BED_RELEASE_REASON) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "admission.bed.unassignReasonTooLong", MAX_BED_RELEASE_REASON);
        }
        Admission admission = loadTenantScopedAdmission(admissionId);
        if (midwifeNewbornCare != null) {
            midwifeNewbornCare.requireBedAMidwifeMayRelease(admission);
        }
        String bedLabel = admission.getBed() == null ? null : BedAssignmentService.bedLabel(admission.getBed());
        bedAssignmentService.unassignBed(admission);
        admission = admissionRepository.save(admission);
        if (bedLabel != null) {
            auditBedReleaseAfterCommit(admission, bedLabel, releaseReason);
        }
        return admissionMapper.toResponseDTO(admission);
    }

    /**
     * QA D1384 (round 32): the {@code status} filter of the admission lists.
     * An unknown value answered "No enum constant ...AdmissionStatus.BOGUS"
     * (raw Java text) in every language; it is now refused on {@code status},
     * in the reader's language ({@code EnumQueryParam}). Case is ignored, as
     * before.
     */
    static AdmissionStatus admissionStatusParam(String status) {
        try {
            return AdmissionStatus.valueOf(status.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw com.example.hms.utility.EnumQueryParam.refusal("status");
        }
    }

    /** QA D1381: the longest cancellation reason kept (admissions.cancellation_reason, V260). */
    private static final int MAX_CANCEL_REASON = 1000;

    /** QA D1100: the audit trail's only record of why the bed was freed (no column holds it). */
    private static final int MAX_BED_RELEASE_REASON = 500;

    private com.example.hms.service.AuditEventLogService auditEventLogService;

    private com.example.hms.service.orderset.OrderSetItemQuantityRules orderSetItemQuantityRules;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOrderSetItemQuantityRules(com.example.hms.service.orderset.OrderSetItemQuantityRules rules) {
        this.orderSetItemQuantityRules = rules;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAuditEventLogService(com.example.hms.service.AuditEventLogService auditEventLogService) {
        this.auditEventLogService = auditEventLogService;
    }

    /**
     * QA D1100: who freed which bed of which stay, and why. Written after the
     * commit, so a refused or rolled-back release leaves no row; a failed audit
     * write never undoes the release. Ids and the bed label in the description;
     * the nurse's reason goes in the details, as the brief requires (no column
     * holds it and this slice adds no migration).
     */
    private void auditBedReleaseAfterCommit(Admission admission, String bedLabel, String reason) {
        if (auditEventLogService == null) {
            return;
        }
        UUID actorId = com.example.hms.security.CallerIdentity.currentUserId();
        UUID hospitalId = admission.getHospital() == null ? null : admission.getHospital().getId();
        UUID patientId = admission.getPatient() == null ? null : admission.getPatient().getId();
        String admissionIdText = String.valueOf(admission.getId());
        java.util.Map<String, String> details = java.util.Map.of("bed", bedLabel, "reason", reason);
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(com.example.hms.enums.AuditEventType.ADMISSION_BED_RELEASED)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(hospitalId)
                    .patientId(patientId)
                    .eventDescription("Bed " + bedLabel + " released from admission " + admissionIdText)
                    .details(details)
                    .entityType("ADMISSION")
                    .resourceId(admissionIdText)
                    .build());
            } catch (RuntimeException ex) {
                log.warn("Bed release audit not written for admission {}: {}", admissionIdText,
                    ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * Takes the stay's row lock and says whether the stay was closed by somebody else since this
     * transaction loaded it ({@code AdmissionRepository#lockStatusById}).
     */
    private boolean closedSinceLoaded(UUID admissionId) {
        return admissionRepository.lockStatusById(admissionId)
            .map(status -> com.example.hms.enums.AdmissionStatus.OPEN.stream()
                .noneMatch(open -> open.name().equals(status)))
            .orElse(false);
    }

    /** Load with the same tenant guard as {@link #getAdmission}. */
    private Admission loadTenantScopedAdmission(UUID admissionId) {
        Admission admission = admissionRepository.findById(admissionId)
            .orElseThrow(() -> new ResourceNotFoundException(ADMISSION_NOT_FOUND_KEY, admissionId));
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && admission.getHospital() != null
                && !activeHospitalId.equals(admission.getHospital().getId())) {
            throw new ResourceNotFoundException(ADMISSION_NOT_FOUND_KEY, admissionId);
        }
        return admission;
    }

    /**
     * QA D262: a hospital named in a request body is a claim. Outside global
     * view it must be the caller's acting hospital, else the caller learns
     * nothing about it: the same 404 as an unknown id.
     */
    private void requireActingAt(UUID hospitalId, String notFoundKey, UUID reportedId) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && !activeHospitalId.equals(hospitalId)) {
            throw new ResourceNotFoundException(notFoundKey, reportedId);
        }
    }

    /** A department of this hospital; another hospital's department answers as unknown. */
    private Department loadDepartmentAt(UUID departmentId, UUID hospitalId) {
        Department department = departmentRepository.findById(departmentId)
            .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, departmentId));
        if (department.getHospital() == null || !department.getHospital().getId().equals(hospitalId)) {
            throw new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, departmentId);
        }
        return department;
    }

    /** Order sets of this hospital only; any other id answers as unknown. */
    private List<AdmissionOrderSet> loadOrderSetsAt(List<UUID> orderSetIds, UUID hospitalId) {
        List<AdmissionOrderSet> orderSets = orderSetRepository.findAllById(orderSetIds);
        for (UUID id : orderSetIds) {
            boolean found = orderSets.stream().anyMatch(set -> id.equals(set.getId())
                && set.getHospital() != null && hospitalId.equals(set.getHospital().getId()));
            if (!found) {
                throw new ResourceNotFoundException(ORDER_SET_NOT_FOUND_KEY, id);
            }
        }
        return orderSets;
    }

    /** An order set of the caller's acting hospital (any, in global view). */
    private AdmissionOrderSet loadTenantScopedOrderSet(UUID orderSetId) {
        AdmissionOrderSet orderSet = orderSetRepository.findById(orderSetId)
            .orElseThrow(() -> new ResourceNotFoundException(ORDER_SET_NOT_FOUND_KEY, orderSetId));
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && (orderSet.getHospital() == null
                || !activeHospitalId.equals(orderSet.getHospital().getId()))) {
            throw new ResourceNotFoundException(ORDER_SET_NOT_FOUND_KEY, orderSetId);
        }
        return orderSet;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdmissionResponseDTO> getAdmissionsByPatient(UUID patientId) {
        // ── Tenant isolation: filter to active hospital ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            return admissionRepository.findByPatientIdOrderByAdmissionDateTimeDesc(patientId).stream()
                .map(admissionMapper::toResponseDTO)
                .toList();
        }
        // E9 #59e — admissions follow the patient across the readable hospitals,
        // read at the database rather than by loading every tenant's rows and
        // keeping the acting hospital's. A foreign admission in a sensitive
        // category (decision D3) is withheld here and opens through
        // break-the-glass (E9 #62); every foreign row surfaced is accounted.
        UUID requesterUserId = roleValidator.getCurrentUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, activeHospitalId);
        boolean unlocked = breakGlassGate.isUnlocked(requesterUserId, patientId, activeHospitalId);
        List<Admission> admissions = admissionRepository
            .findByPatient_IdAndHospital_IdInOrderByAdmissionDateTimeDesc(patientId, readable).stream()
            .filter(a -> CrossHospitalRows.maySurface(a.getHospital(), activeHospitalId, sensitivityClassifier.effectiveCategory(a), unlocked))
            .toList();
        reachRecorder.recordReach(patientId, activeHospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(admissions.stream().map(a -> CrossHospitalReachRecorder.hospitalIdOf(a.getHospital())).toList(), activeHospitalId),
            "Cross-hospital admission read on the treatment relationship");
        return admissions.stream()
            .map(admissionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdmissionResponseDTO> getAdmissionsByHospital(UUID hospitalId, String status, LocalDateTime startDate, LocalDateTime endDate) {
        if (status != null && !status.isEmpty()) {
            AdmissionStatus admissionStatus = admissionStatusParam(status);
            return admissionRepository.findByHospitalIdAndStatusOrderByAdmissionDateTimeDesc(hospitalId, admissionStatus)
                .stream()
                .filter(a -> admittedWithin(a, startDate, endDate))
                .map(admissionMapper::toResponseDTO)
                .toList();
        }
        return admissionRepository.findByHospitalIdOrderByAdmissionDateTimeDesc(hospitalId)
            .stream()
            .filter(a -> admittedWithin(a, startDate, endDate))
            .map(admissionMapper::toResponseDTO)
            .toList();
    }

    /**
     * QA D800 class: the window the caller asked for. startDate and endDate
     * were declared on both list endpoints and read by neither, so a filtered
     * list came back whole. Inclusive at both ends; a stay with no admission
     * time is outside any bounded window.
     */
    static boolean admittedWithin(Admission admission, LocalDateTime startDate, LocalDateTime endDate) {
        LocalDateTime at = admission.getAdmissionDateTime();
        if (startDate != null && (at == null || at.isBefore(startDate))) {
            return false;
        }
        return endDate == null || (at != null && !at.isAfter(endDate));
    }

    /**
     * QA D800: one patient's stays at the acting hospital (at every hospital
     * for a super-admin with none in scope), narrowed like the list. The
     * cross-hospital view stays {@code GET /admissions/patient/{id}}, with its
     * own access policy; this list never widens past the acting hospital.
     */
    private List<AdmissionResponseDTO> admissionsOfPatient(UUID patientId, UUID activeHospitalId, String status,
                                                           LocalDateTime startDate, LocalDateTime endDate) {
        AdmissionStatus wanted = status != null && !status.isEmpty()
            ? admissionStatusParam(status) : null;
        List<Admission> stays = activeHospitalId != null
            ? admissionRepository.findByPatient_IdAndHospital_IdInOrderByAdmissionDateTimeDesc(
                patientId, java.util.Set.of(activeHospitalId))
            : admissionRepository.findByPatientIdOrderByAdmissionDateTimeDesc(patientId);
        return stays.stream()
            .filter(a -> wanted == null || a.getStatus() == wanted)
            .filter(a -> admittedWithin(a, startDate, endDate))
            .map(admissionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdmissionResponseDTO> getAllAdmissions(String status, LocalDateTime startDate, LocalDateTime endDate,
                                                       UUID patientId) {
        // ── Tenant isolation: non-superadmin must be scoped ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (patientId != null) {
            return admissionsOfPatient(patientId, activeHospitalId, status, startDate, endDate);
        }
        if (activeHospitalId != null) {
            // Sonar S6809: route through the proxy so the inner
            // method's @Transactional(readOnly=true) is honored.
            return self.getAdmissionsByHospital(activeHospitalId, status, startDate, endDate);
        }
        if (status != null && !status.isEmpty()) {
            AdmissionStatus admissionStatus = admissionStatusParam(status);
            return admissionRepository.findByStatusOrderByAdmissionDateTimeDesc(admissionStatus)
                .stream()
                .filter(a -> admittedWithin(a, startDate, endDate))
                .map(admissionMapper::toResponseDTO)
                .toList();
        }
        return admissionRepository.findAll()
            .stream()
            .filter(a -> admittedWithin(a, startDate, endDate))
            .sorted((a, b) -> {
                if (b.getAdmissionDateTime() == null) return -1;
                if (a.getAdmissionDateTime() == null) return 1;
                return b.getAdmissionDateTime().compareTo(a.getAdmissionDateTime());
            })
            .map(admissionMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public AdmissionResponseDTO getCurrentAdmissionForPatient(UUID patientId) {
        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        // QA D1065 (round 18): the open stay at THIS hospital, in any open
        // status (awaiting discharge is still a stay). It used to take the
        // patient's latest open admission anywhere and then drop it when it
        // was another hospital's, hiding this hospital's own stay.
        if (activeHospitalId != null) {
            return admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(patientId, activeHospitalId,
                    com.example.hms.enums.AdmissionStatus.OPEN).stream()
                .max(java.util.Comparator.comparing(com.example.hms.model.Admission::getAdmissionDateTime,
                    java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
                .map(admissionMapper::toResponseDTO)
                .orElse(null);
        }
        return admissionRepository.findCurrentAdmissionByPatient(patientId)
            .map(admissionMapper::toResponseDTO)
            .orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.StayLeftInLabourDTO> getOpenStaysLeftInLabour(UUID patientId) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            return List.of();
        }
        // Review of #1800: read on her whole transfer chain, so a woman who came back is not listed.
        return com.example.hms.service.support.OpenStayRule.leftInLabourAt(admissionRepository, activeHospitalId, patientId);
    }

    @Override
    @Transactional
    public AdmissionOrderSetResponseDTO createOrderSet(AdmissionOrderSetRequestDTO request) {
        requireActingAt(request.getHospitalId(), HOSPITAL_NOT_FOUND_KEY, request.getHospitalId());
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, request.getHospitalId()));

        Staff createdBy = staffRepository.findById(request.getCreatedByStaffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", request.getCreatedByStaffId()));
        // QA D1382 / D1378: the second order-set writer is held to the same item rule.
        com.example.hms.service.orderset.OrderSetItemPrnRules.requireValid(request.getOrderItems());
        // QA D1396: and to the quantity rule.
        if (orderSetItemQuantityRules != null) {
            orderSetItemQuantityRules.requireValid(request.getOrderItems(), hospital.getId());
        }

        AdmissionOrderSet orderSet = new AdmissionOrderSet();
        orderSet.setName(request.getName());
        orderSet.setDescription(request.getDescription());
        orderSet.setAdmissionType(request.getAdmissionType());
        orderSet.setHospital(hospital);
        orderSet.setOrderItems(request.getOrderItems());
        orderSet.setClinicalGuidelines(request.getClinicalGuidelines());
        orderSet.setActive(request.getActive());
        orderSet.setCreatedBy(createdBy);

        if (request.getDepartmentId() != null) {
            orderSet.setDepartment(loadDepartmentAt(request.getDepartmentId(), hospital.getId()));
        }

        orderSet = orderSetRepository.save(orderSet);
        return admissionMapper.toOrderSetResponseDTO(orderSet);
    }

    @Override
    @Transactional(readOnly = true)
    public AdmissionOrderSetResponseDTO getOrderSet(UUID orderSetId) {
        AdmissionOrderSet orderSet = loadTenantScopedOrderSet(orderSetId);
        return admissionMapper.toOrderSetResponseDTO(orderSet);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdmissionOrderSetResponseDTO> getOrderSetsByHospital(UUID hospitalId, String admissionType) {
        List<AdmissionOrderSet> orderSets;
        if (admissionType != null && !admissionType.isEmpty()) {
            AdmissionType type;
            try {
                type = AdmissionType.valueOf(admissionType.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                // QA D1384: the refusal names the parameter, never raw Java text.
                throw com.example.hms.utility.EnumQueryParam.refusal("admissionType");
            }
            orderSets = orderSetRepository.findByHospitalIdAndAdmissionTypeAndActiveOrderByNameAsc(hospitalId, type, true);
        } else {
            orderSets = orderSetRepository.findByHospitalIdAndActiveOrderByNameAsc(hospitalId, true);
        }
        return orderSets.stream()
            .map(admissionMapper::toOrderSetResponseDTO)
            .toList();
    }

    @Override
    @Transactional
    public void deactivateOrderSet(UUID orderSetId, String reason, UUID deactivatedByStaffId) {
        AdmissionOrderSet orderSet = loadTenantScopedOrderSet(orderSetId);

        // QA D1226 class (round 24): who deactivated it is the session, never a
        // staff id the client names (any staff of any hospital was accepted).
        // The parameter is kept for old clients and ignored.
        Staff deactivatedBy = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, null,
            com.example.hms.security.CallerIdentity.hospitalIdOf(orderSet.getHospital()));

        orderSet.deactivate(reason, deactivatedBy);
        orderSetRepository.save(orderSet);
    }

    /** QA D2553: the dialog's follow-up date and purpose, as one of the stay's follow-up appointments. */
    private static void addDialogFollowUp(Admission admission, AdmissionDischargeRequestDTO request) {
        String purpose = request.getFollowUpPurpose() == null ? null : request.getFollowUpPurpose().trim();
        boolean hasPurpose = purpose != null && !purpose.isEmpty();
        if (request.getFollowUpDate() == null && !hasPurpose) {
            return;
        }
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("appointmentType", "DISCHARGE_FOLLOW_UP");
        if (request.getFollowUpDate() != null) {
            row.put("appointmentDate", request.getFollowUpDate().toString());
        }
        if (hasPurpose) {
            row.put("purpose", purpose);
        }
        java.util.List<java.util.Map<String, Object>> all = admission.getFollowUpAppointments() == null
            ? new java.util.ArrayList<>() : new java.util.ArrayList<>(admission.getFollowUpAppointments());
        all.add(row);
        admission.setFollowUpAppointments(all);
    }
}
