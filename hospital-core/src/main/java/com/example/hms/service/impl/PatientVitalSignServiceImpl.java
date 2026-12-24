package com.example.hms.service.impl;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientVitalSignMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignRequestDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.PatientVitalSignService;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.service.support.PatientChartAccess;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
@Slf4j
public class PatientVitalSignServiceImpl implements PatientVitalSignService {

    /** The key PatientChartAccess throws: a refused staff read reads as "no such patient". */
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";

    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final PatientVitalSignRepository vitalSignRepository;
    private final PatientVitalSignMapper vitalSignMapper;
    /** QA D401: a vital lands only at a hospital the patient is registered at. */
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final PatientChartAccess patientChartAccess;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    /** QA D1564: the one judgement of a vital set, newborns included. */
    private final com.example.hms.service.vitals.VitalSignJudgement vitalSignJudgement;
    private final com.example.hms.service.support.DischargedPatientGuard dischargedPatientGuard;
    /** QA D2730: the grantor's visits, to place a vital in a sensitive one. */
    private final com.example.hms.repository.EncounterRepository encounterRepository;
    /** QA D2730: what a proxy may read of the grantor's vitals. */
    private final com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;

    @Override
    public PatientVitalSignResponseDTO recordVital(UUID patientId,
                                                   PatientVitalSignRequestDTO request,
                                                   UUID recorderUserId) {
        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));

        PatientHospitalRegistration registration = resolveRegistration(patient, request.getRegistrationId(), request.getHospitalId());
        Hospital hospital = resolveHospital(request.getHospitalId(), registration, patient);
        // A hospital named in the body (no registration found) is a claim: the
        // patient must be registered there, as for every other chart write.
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital == null ? null : hospital.getId());
        com.example.hms.service.support.DeceasedPatientGuard.refuseCareAfterDeath(patient, request.getRecordedAt(), "recordedAt");
        // QA D525: the chart's vitals endpoint skipped the nurse station's
        // discharged-patient check; both now go through the same guard. A
        // patient reporting their own home reading (the portal path) is not
        // being charted on a ward, so it is not refused.
        boolean selfReported = recorderUserId != null && patient.getUser() != null
            && recorderUserId.equals(patient.getUser().getId());
        if (hospital != null && !selfReported) {
            dischargedPatientGuard.requireNotDischargedWithoutVisit(
                patient.getId(), hospital.getId(), "nurse.vitals.patientDischarged");
        }
        Staff staff = resolveRecorderStaff(request.getRecordedByStaffId(), recorderUserId, hospital);
        UserRoleHospitalAssignment assignment = resolveAssignment(request.getRecordedByAssignmentId(), staff);

        if (assignment != null && assignment.getHospital() != null && hospital != null
            && !assignment.getHospital().getId().equals(hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "vitals.recorderAssignmentOtherHospital");
        }
        if (staff != null && hospital != null && staff.getHospital() != null
            && !staff.getHospital().getId().equals(hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "vitals.recorderStaffOtherHospital");
        }

        PatientVitalSign entity = PatientVitalSign.builder()
            .patient(patient)
            .registration(registration)
            .hospital(hospital)
            .recordedByStaff(staff)
            .recordedByAssignment(assignment)
            .build();

        vitalSignMapper.applyRequestToEntity(request, entity);
        // QA D1077 (round 19): this endpoint stored a head circumference for a
        // 67-year-old; the nurse station's rule now holds on every vitals write.
        com.example.hms.service.support.PatientMeasureRules.requireVitalSignApplicable(
            entity, null, java.time.LocalDate.now(java.time.ZoneId.systemDefault()));

        // QA D1564: the shared judgement. A caller's flag is kept; the per-vital limits
        // and NEWS2 MEDIUM+ (P3 #25b) flag the bundle too, and a newborn's set is judged
        // against the newborn bands instead of the adult limits.
        com.example.hms.service.vitals.VitalSignJudgement.Judgement judgement = vitalSignJudgement.judge(entity);

        PatientVitalSign saved = vitalSignRepository.save(entity);
        // QA D207: the same NEWS2 escalation as the nurse station's capture (and D1564's newborn notices).
        String recorderUsername = staff != null && staff.getUser() != null ? staff.getUser().getUsername() : null;
        com.example.hms.service.vitals.MaternalEarlyWarningService.PageStatus maternalPage =
            vitalSignJudgement.escalate(saved, judgement, patientId, hospital != null ? hospital.getId() : null,
                recorderUsername, null);
        PatientVitalSignResponseDTO response = responder(hospital != null ? hospital.getId() : null).apply(saved);
        if (response != null) {
            response.setNewbornAlerts(vitalSignJudgement.alerts(judgement));
            response.setPostpartumAlerts(vitalSignJudgement.postpartumAlerts(judgement));
            response.setHypertensionAlerts(vitalSignJudgement.hypertensionAlerts(judgement));
            response.setMaternalAlerts(vitalSignJudgement.maternalAlerts(judgement, maternalPage));
        }
        return response;
    }

    /**
     * Staff read. This used to be {@code hospitalId != null ? scoped :
     * patient-wide} with no chart gate and no reach recording at all: a
     * super-admin in global view got every hospital's vitals for any patient
     * id, undisclosed; and a scoped caller got the vitals of a patient their
     * hospital had no registration or treatment relationship for. Now the
     * chart gate, the readable hospitals the rest of the chart uses (E9 #60 —
     * the snapshot drawer already reads vitals this way), and every foreign
     * row accounted.
     */
    @Override
    @Transactional(readOnly = true)
    public List<PatientVitalSignResponseDTO> getRecentVitals(UUID patientId, UUID hospitalId, int limit) {
        Patient patient = requireScopedChart(patientId, hospitalId);
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patient.getId(), hospitalId);
        // A vital sign names no visit: one taken at the hospital of a withheld
        // visit, on a day that visit covers, is withheld with it. Judged row
        // by row, so the latest ones are cut after it.
        RestrictedVisitScope restricted =
            RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patient.getId(), hospitalId));
        int shown = Math.max(1, limit);
        List<PatientVitalSign> vitals = restricted.isEmpty()
            ? vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(
            patient.getId(), readable, PageRequest.of(0, shown))
            : vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(
                patient.getId(), readable, org.springframework.data.domain.Pageable.unpaged())
                .stream().filter(restricted::admits).limit(shown).toList();
        reachRecorder.recordReach(patient.getId(), hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(
                vitals.stream().map(v -> CrossHospitalReachRecorder.hospitalIdOf(v.getHospital())).toList(), hospitalId),
            "Cross-hospital vital signs read on the treatment relationship");
        return vitals.stream()
            .map(responder(hospitalId, true))
            .toList();
    }

    /**
     * The patient's own vitals. The portal has derived the patient from the
     * principal (or verified the proxy) already; the staff gate is the wrong
     * question here — see {@link PatientChartAccess#requireOwnRecord}.
     */
    @Override
    @Transactional(readOnly = true)
    public List<PatientVitalSignResponseDTO> getRecentVitalsForPatientPortal(UUID patientId, int limit) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        return vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(patient.getId(), PageRequest.of(0, Math.max(1, limit)))
            .stream()
            .map(responder(null))
            // QA 2026-12-16 Lows: the patient's copy names the recorder, without the staff and assignment ids.
            .map(com.example.hms.service.support.PatientSafeView::vitalSign)
            .toList();
    }

    /**
     * QA D2730 (r65): the proxy's « Dossier de santé » read. A vital names no
     * visit, so it is placed by its hospital and day against the grantor's
     * sensitive visits; the rows are read a window at a time until
     * {@code limit} readable ones are found or the history ends.
     */
    @Override
    @Transactional(readOnly = true)
    public List<PatientVitalSignResponseDTO> getRecentVitalsForProxy(UUID patientId, int limit) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        int wanted = Math.max(1, limit);
        List<com.example.hms.model.Encounter> sensitiveVisits = proxyRecordFilter.sensitiveAmong(
            encounterRepository.findVisitsByPatientId(patient.getId(),
                org.springframework.data.domain.Pageable.unpaged()).getContent());
        List<PatientVitalSignResponseDTO> shown = new java.util.ArrayList<>();
        int window = Math.max(wanted, PROXY_VITALS_WINDOW);
        for (int page = 0; shown.size() < wanted; page++) {
            List<PatientVitalSign> rows = vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(
                patient.getId(), PageRequest.of(page, window));
            rows.stream()
                .filter(vital -> proxyRecordFilter.admits(vital, sensitiveVisits))
                .limit((long) wanted - shown.size())
                .map(vitalSignMapper::toResponse)
                .map(com.example.hms.service.support.PatientSafeView::vitalSign)
                .forEach(shown::add);
            if (rows.size() < window) {
                break;
            }
        }
        return shown;
    }

    /** How many vitals one proxy read fetches at a time. */
    private static final int PROXY_VITALS_WINDOW = 50;

    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<PatientVitalSignResponseDTO> getVitalsPageForPatientPortal(UUID patientId,
                                                                                                          int page,
                                                                                                          int size) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        int pageSize = Math.clamp(size, 1, PORTAL_PAGE_MAX);
        return vitalSignRepository.findPageByPatient_IdOrderByRecordedAtDesc(patient.getId(),
                PageRequest.of(Math.max(page, 0), pageSize))
            .map(responder(null))
            .map(com.example.hms.service.support.PatientSafeView::vitalSign);
    }

    /**
     * Staff history read, behind the same controller as {@link #getRecentVitals}
     * and with the same hole: {@code findWithinRange} drops the hospital
     * predicate on a null id. Closing only the recent read would leave this
     * door open on the same rows. It stays at the caller's hospital, as it was.
     */
    @Override
    @Transactional(readOnly = true)
    public List<PatientVitalSignResponseDTO> getVitals(UUID patientId,
                                                       UUID hospitalId,
                                                       LocalDateTime from,
                                                       LocalDateTime to,
                                                       int page,
                                                       int size) {
        Patient patient = requireScopedChart(patientId, hospitalId);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.max(size, 1));
        return vitalSignRepository.findWithinRange(patient.getId(), hospitalId, from, to, pageable).stream()
            .map(responder(hospitalId, true))
            .toList();
    }

    /** Review of #1237: the one NEWS2 applicability rule (setter-injected; absent, every score is shown as before). */
    private com.example.hms.service.vitals.News2Applicability news2Applicability;

    @org.springframework.beans.factory.annotation.Autowired
    void setNews2Applicability(com.example.hms.service.vitals.News2Applicability news2Applicability) {
        this.news2Applicability = news2Applicability;
    }

    /** Policy 2026-11-20: the maternal early warning (setter-injected; absent, the chart says « NEWS2 non validé »). */
    private com.example.hms.service.vitals.MaternalEarlyWarningService maternalEarlyWarning;

    @org.springframework.beans.factory.annotation.Autowired
    void setMaternalEarlyWarning(com.example.hms.service.vitals.MaternalEarlyWarningService maternalEarlyWarning) {
        this.maternalEarlyWarning = maternalEarlyWarning;
    }

    /**
     * Review of #1237 (High): the response of one reading, with no reassuring NEWS2 score for a pregnant or
     * postpartum woman or a newborn (News2Applicability). The status is read once per reading day of one read.
     * Policy 2026-11-20 (provisional): for the pregnant or postpartum woman the reading carries the maternal
     * early warning instead, scored from the row itself (no further query).
     */
    private java.util.function.Function<PatientVitalSign, PatientVitalSignResponseDTO> responder(UUID scopeHospitalId) {
        return responder(scopeHospitalId, false);
    }

    /**
     * {@link #responder(UUID)} for a staff read of the chart. Review of #1241: a maternal score that rests on
     * another hospital's obstetric record discloses that record to the reader, so it is accounted in the
     * reach ledger (RECORD_SHARE), once per read and per source hospital, never once per row. Not on the
     * patient's own portal (she reads her own record) nor on the response of a write (the write accounted it).
     */
    private java.util.function.Function<PatientVitalSign, PatientVitalSignResponseDTO> responder(
            UUID scopeHospitalId, boolean accountForeignRecord) {
        java.util.Map<java.time.LocalDate, com.example.hms.service.vitals.News2Applicability.Applicability> byDay =
            new java.util.HashMap<>();
        java.util.Set<UUID> accounted = new java.util.HashSet<>();
        return vital -> {
            PatientVitalSignResponseDTO dto = vitalSignMapper.toResponse(vital);
            if (dto == null) {
                return null;
            }
            readBackMaternalConcerns(vital, dto);
            if (news2Applicability == null || vital.getPatient() == null) {
                return dto;
            }
            LocalDateTime at = vital.getRecordedAt() != null ? vital.getRecordedAt()
                : LocalDateTime.now(java.time.ZoneId.systemDefault());
            UUID readAt = scopeHospitalId != null ? scopeHospitalId
                : CrossHospitalReachRecorder.hospitalIdOf(vital.getHospital());
            com.example.hms.service.vitals.News2Applicability.Applicability known = byDay.computeIfAbsent(
                at.toLocalDate(), day -> news2Applicability.applicabilityOf(vital.getPatient(), readAt, at));
            if (known != null && known.status().notValidated() && withoutNews2(vital, dto, known)
                    && accountForeignRecord && known.sourceHospitalId() != null
                    && accounted.add(known.sourceHospitalId())) {
                news2Applicability.accountForeignRecord(vital.getPatient().getId(), readAt, known);
            }
            return dto;
        };
    }

    /**
     * Policy 2026-11-20: the ticked maternal concerns are read back on the staff chart and the patient's own
     * portal only. A family proxy's read does not pass here (policy: a proxy is not shown what reveals a
     * pregnancy), so the mapper itself never carries them.
     */
    private static void readBackMaternalConcerns(PatientVitalSign vital, PatientVitalSignResponseDTO dto) {
        java.util.Set<com.example.hms.enums.MaternalConcern> ticked =
            com.example.hms.enums.MaternalConcern.parse(vital.getMaternalConcerns());
        dto.setMaternalConcerns(ticked.isEmpty() ? null : ticked.stream().map(Enum::name).toList());
    }

    /**
     * No NEWS2 number for a patient it is not validated for; the pregnant or postpartum woman's reading
     * carries her maternal early warning instead (policy 2026-11-20, provisional). True when it does.
     */
    private boolean withoutNews2(PatientVitalSign vital, PatientVitalSignResponseDTO dto,
                                 com.example.hms.service.vitals.News2Applicability.Applicability known) {
        dto.setNewsScore(null);
        dto.setNewsRiskBand(null);
        dto.setNewsComplete(null);
        dto.setNewsMissing(null);
        dto.setNewsNotValidated(known.status().name());
        return maternalEarlyWarning != null
            && maternalEarlyWarning.describe(maternalEarlyWarning.scoreFor(known, vital), dto);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PatientResponseDTO.VitalSnapshot> getLatestSnapshot(UUID patientId, UUID hospitalId) {
        Optional<PatientVitalSign> latest = (hospitalId != null)
            ? vitalSignRepository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(patientId, hospitalId)
            : vitalSignRepository.findFirstByPatient_IdOrderByRecordedAtDesc(patientId);
        return latest.map(vitalSignMapper::toSnapshot);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<UUID, PatientResponseDTO.VitalSnapshot> getLatestSnapshots(java.util.Collection<UUID> patientIds,
                                                                                   UUID hospitalId) {
        java.util.Map<UUID, PatientResponseDTO.VitalSnapshot> latest = new java.util.HashMap<>();
        if (hospitalId == null) {
            // No hospital: the single read's own unscoped rule, patient by patient (no list reads this way).
            for (UUID patientId : patientIds) {
                getLatestSnapshot(patientId, null).ifPresent(snapshot -> latest.put(patientId, snapshot));
            }
            return latest;
        }
        List<UUID> distinct = patientIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        for (int from = 0; from < distinct.size(); from += LATEST_SNAPSHOT_CHUNK) {
            List<UUID> chunk = distinct.subList(from, Math.min(from + LATEST_SNAPSHOT_CHUNK, distinct.size()));
            // Rows at the latest instant; two at the same instant are the single read's tie, either one.
            for (PatientVitalSign row : vitalSignRepository.findLatestAtHospital(hospitalId, chunk)) {
                latest.putIfAbsent(row.getPatient().getId(), vitalSignMapper.toSnapshot(row));
            }
        }
        return latest;
    }

    /** Patients per statement of {@link #getLatestSnapshots}. */
    static final int LATEST_SNAPSHOT_CHUNK = 500;

    /**
     * The chart gate, then refuse a missing scope. {@code require} already
     * refuses a null scope for anyone but a super-admin; a super-admin in
     * global view has no acting hospital to read at or to account a
     * disclosure against, so the read is refused as the lab and medication
     * reads are (#735) — with the key {@code require} throws, so it reads as
     * "no such patient". Refused before any vitals are read.
     */
    private Patient requireScopedChart(UUID patientId, UUID hospitalId) {
        Patient patient = patientChartAccess.require(patientId, hospitalId);
        if (hospitalId == null) {
            log.warn("Staff vital-sign read refused: no hospital scope resolved for patient {}", patient.getId());
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patient.getId());
        }
        return patient;
    }

    private PatientHospitalRegistration resolveRegistration(Patient patient, UUID registrationId, UUID hospitalId) {
        if (registrationId == null) {
            if (hospitalId != null) {
                return registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patient.getId(), hospitalId)
                    .orElse(null);
            }
            return registrationRepository.findByPatientId(patient.getId()).stream()
                .filter(PatientHospitalRegistration::isActive)
                .findFirst()
                .orElse(null);
        }
        PatientHospitalRegistration registration = registrationRepository.findById(registrationId)
            .orElseThrow(() -> new ResourceNotFoundException("registration.notFound", registrationId));
        if (!registration.getPatient().getId().equals(patient.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("registrationId", "vitals.registrationOtherPatient");
        }
        return registration;
    }

    private Hospital resolveHospital(UUID requestedHospitalId,
                                     PatientHospitalRegistration registration,
                                     Patient patient) {
        if (registration != null && registration.getHospital() != null) {
            return registration.getHospital();
        }
        if (requestedHospitalId != null) {
            return hospitalRepository.findClinicalById(requestedHospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", requestedHospitalId));
        }
        if (patient.getHospitalId() != null) {
            return hospitalRepository.findClinicalById(patient.getHospitalId()).orElse(null);
        }
        throw new BusinessException("vitals.hospitalUnresolved");
    }

    private Staff resolveRecorderStaff(UUID staffId, UUID recorderUserId, Hospital hospital) {
        if (staffId != null) {
            Staff staff = staffRepository.findByIdAndActiveTrue(staffId)
                .orElseThrow(() -> new ResourceNotFoundException("staff.not.found.or.inactive", staffId));
            // QA D503 class: the recorder is the caller, not a colleague named in the body.
            // (the hospital check on the recorder follows, with its own message)
            com.example.hms.security.CallerIdentity.requireCallerUnlessSuperAdmin(staff);
            return staff;
        }
        if (recorderUserId == null) {
            return null;
        }
        if (hospital != null) {
            return staffRepository.findByUserIdAndHospitalId(recorderUserId, hospital.getId()).orElse(null);
        }
        return com.example.hms.service.support.StaffRecords.acting(staffRepository, recorderUserId).orElse(null);
    }

    private UserRoleHospitalAssignment resolveAssignment(UUID assignmentId, Staff staff) {
        if (assignmentId != null) {
            UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("roleAssignment.notFound", assignmentId));
            if (!Boolean.TRUE.equals(assignment.getActive())) {
                throw new com.example.hms.exception.FieldBusinessException("recordedByAssignmentId", "vitals.assignmentInactive");
            }
            return assignment;
        }
        if (staff != null) {
            return staff.getAssignment();
        }
        return null;
    }
}
