package com.example.hms.service.impl;

import com.example.hms.service.recordaccess.SensitivityClassifier;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.service.recordaccess.WithheldRows;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.enums.AdvanceDirectiveStatus;
import com.example.hms.enums.AllergySeverity;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.model.AdvanceDirective;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.PatientProblem;
import com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.ActiveEncounterDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.AllergySummaryDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.CodeStatusDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.DirectiveSummaryDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.PatientHeaderDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO.ProblemSummaryDTO;
import com.example.hms.repository.AdvanceDirectiveRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.service.PatientStoryboardService;
import com.example.hms.service.support.PatientChartAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import java.util.Map;
import com.example.hms.service.recordaccess.BreakGlassGate;

/**
 * Aggregates allergies, active problems, the most recent non-terminal encounter,
 * and the resuscitation/advance-directive state for the persistent Storyboard
 * banner. All reads are issued against the existing clinical tables; no
 * schema changes are introduced.
 */
@Service
@RequiredArgsConstructor
public class PatientStoryboardServiceImpl implements PatientStoryboardService {

    private static final Set<EncounterStatus> TERMINAL_ENCOUNTER_STATUSES = EncounterStatus.CLOSED;

    private static final Set<AllergySeverity> HIGH_SEVERITY =
        Set.of(AllergySeverity.SEVERE, AllergySeverity.LIFE_THREATENING);

    private final PatientChartAccess patientChartAccess;
    private com.example.hms.repository.IsolationPrecautionRepository precautions;

    @org.springframework.beans.factory.annotation.Autowired
    void setPrecautions(com.example.hms.repository.IsolationPrecautionRepository repository) {
        this.precautions = repository;
    }

    private List<com.example.hms.enums.IsolationPrecautionType> activePrecautions(UUID patientId, UUID hospitalId) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (hospitalId == null || auth == null || !com.example.hms.security.ClinicalActor.holdsOwnRoleWhereTheRequestActs(
                auth, Set.of("ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE"))) return List.of();
        return precautions.findActiveForPatient(patientId).stream()
            .filter(row -> row.getHospital() != null && hospitalId.equals(row.getHospital().getId()))
            .map(com.example.hms.model.IsolationPrecaution::getPrecautionType)
            .distinct().sorted().toList();
    }
    private final PatientAllergyRepository allergyRepository;
    private final PatientProblemRepository problemRepository;
    private final EncounterRepository encounterRepository;
    private final AdvanceDirectiveRepository advanceDirectiveRepository;
    private final HospitalRepository hospitalRepository;
    private final RecordAccessPolicy recordAccessPolicy;
    private final SensitivityClassifier sensitivityClassifier;
    private final CrossHospitalReachRecorder reachRecorder;
    private final BreakGlassGate breakGlassGate;
    /** QA r70 D3220: the latest recorded weight, for the patient-safety header. */
    private final com.example.hms.repository.PatientVitalSignRepository vitalSignRepository;

    /**
     * QA D3901: the safety strip shows the laboratory's confirmed group and the allo-immunisation flag. Setter
     * injection, optional for the hand-built test contexts (they get the declared group alone).
     */
    private com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBloodGroupStatus(com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus) {
        this.bloodGroupStatus = bloodGroupStatus;
    }

    @Override
    @Transactional(readOnly = true)
    public PatientStoryboardDTO getStoryboard(UUID patientId, UUID hospitalId) {
        return assemble(patientId, hospitalId, false);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientStoryboardDTO getHospitalReleaseStoryboard(UUID patientId, UUID hospitalId) {
        java.util.Objects.requireNonNull(hospitalId, "release hospital");
        return assemble(patientId, hospitalId, true);
    }

    @Override
    @Transactional(readOnly = true)
    public DispensePatientStripDTO getDispenseStrip(UUID patientId, UUID hospitalId) {
        java.util.Objects.requireNonNull(hospitalId, "dispensing hospital");
        Patient patient = patientChartAccess.require(patientId, hospitalId);
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        List<AllergySummaryDTO> allergies = loadAllergies(patientId, hospitalId, false);
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(
                allergies.stream().map(AllergySummaryDTO::getHospitalId).toList(), hospitalId),
            "Cross-hospital allergies read while dispensing");
        // QA R116-P5-07: the weight the vitals tab shows, wherever it was taken (sharing rules, accounted).
        Optional<com.example.hms.model.PatientVitalSign> weighing = sharedLatestWeighing(patientId, hospitalId,
            requesterUserId, "Cross-hospital weight read while dispensing");
        return new DispensePatientStripDTO(
            patient.getId(),
            patient.getDateOfBirth(),
            ageYearsOf(patient),
            patient.getGender(),
            weighing.map(com.example.hms.model.PatientVitalSign::getWeightKg).orElse(null),
            weighing.map(com.example.hms.model.PatientVitalSign::getRecordedAt).orElse(null),
            weighedElsewhereName(weighing, hospitalId),
            allergies.stream()
                .map(a -> new DispensePatientStripDTO.Allergy(a.getId(), a.getAllergenDisplay(), a.getSeverity()))
                .toList(),
            com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
                allergyRepository, recordAccessPolicy, requesterUserId, patientId, hospitalId));
    }

    private static Integer ageYearsOf(Patient patient) {
        LocalDate dob = patient.getDateOfBirth();
        return dob != null ? Period.between(dob, LocalDate.now()).getYears() : null;
    }

    private PatientStoryboardDTO assemble(UUID patientId, UUID hospitalId, boolean release) {
        // See PatientChartAccess: the tenant-scoped findById 404'd the whole
        // storyboard for cross-hospital patients ("Impossible de charger le
        // résumé patient" on a chart that had otherwise rendered).
        Patient patient = release
            ? patientChartAccess.requireForRelease(patientId, hospitalId)
            : patientChartAccess.require(patientId, hospitalId);

        // E9 #59 — the hospitals this caller may read for this patient; the
        // acting hospital alone when the policy says so, more when the patient
        // is registered here. Null scope (super-admin global view) reads all.
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = hospitalId == null ? null
            : release ? Set.of(hospitalId)
            : recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        // E9 #62 — a live break-the-glass session unlocks the foreign sensitive
        // problems the D3 rule withholds; the ledger row names the session.
        boolean unlocked = !release && readable != null && breakGlassGate.isUnlocked(requesterUserId, patientId, hospitalId);
        List<AllergySummaryDTO> allergies = loadAllergies(patientId, hospitalId, release);
        // E9 #64 — what D3 withholds is counted, so the banner can say so.
        WithheldRows withheld = new WithheldRows();
        List<ProblemSummaryDTO> problems = loadProblems(patientId, hospitalId, readable, unlocked, withheld);
        ActiveEncounterDTO activeEncounter = loadActiveEncounter(patientId, hospitalId);
        // QA D252: with no open visit the banner said "no visit" although the
        // patient had finished ones; it now names the last one.
        ActiveEncounterDTO lastEncounter = activeEncounter == null ? loadLastEncounter(patientId, hospitalId) : null;
        CodeStatusDTO codeStatus = loadCodeStatus(patient, readable, release);
        // E9 #60 — the storyboard surfaces foreign allergies (#56), problems and
        // directives (#59a); every one of them is accounted, once per source
        // hospital for the whole banner. #56 and #59a left this ledger row out
        // because the call carries no requester; the context has one.
        if (!release && readable != null) {
            Map<String, Long> reach = CrossHospitalReachRecorder.reachOf(
                allergies.stream().map(AllergySummaryDTO::getHospitalId).toList(), hospitalId);
            CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
                problems.stream().map(ProblemSummaryDTO::getHospitalId).toList(), hospitalId));
            if (codeStatus != null && codeStatus.getDirectives() != null) {
                CrossHospitalReachRecorder.merge(reach, CrossHospitalReachRecorder.reachOf(
                    codeStatus.getDirectives().stream().map(DirectiveSummaryDTO::getHospitalId).toList(), hospitalId));
            }
            reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null, reach,
                "Cross-hospital storyboard read on the treatment relationship");
        }

        boolean highSeverityAllergy = allergies.stream()
            .anyMatch(a -> a.getSeverity() != null
                && HIGH_SEVERITY.contains(safeAllergySeverity(a.getSeverity())));
        boolean chronicProblem = problems.stream().anyMatch(ProblemSummaryDTO::isChronic);

        return PatientStoryboardDTO.builder()
            .patient(buildHeader(patient, hospitalId, release, requesterUserId))
            .allergies(allergies)
            .isolationPrecautions(release ? List.of() : activePrecautions(patientId, hospitalId))
            // QA D504 (round 2): the list above is narrowed by the patient's opt-out; say so.
            .allergiesWithheld(!release && com.example.hms.service.allergy.AllergySharingVisibility.foreignRowsWithheld(
                allergyRepository, recordAccessPolicy, requesterUserId, patientId, hospitalId))
            // QA D504: the problems and encounters below are narrowed the same way.
            .recordsWithheld(!release && recordAccessPolicy.foreignRowsWithheld(requesterUserId, patientId, hospitalId))
            .problems(problems)
            .activeEncounter(activeEncounter)
            .lastEncounter(lastEncounter)
            .codeStatus(codeStatus)
            .hasHighSeverityAllergy(highSeverityAllergy)
            .hasChronicProblem(chronicProblem)
            .restrictedRows(withheld.summaries())
            .hospitalId(hospitalId)
            .hospitalName(resolveHospitalName(hospitalId))
            .generatedAt(LocalDateTime.now())
            .build();
    }

    private com.example.hms.payload.dto.BloodGroupStatusDTO bloodGroupOf(Patient patient, UUID hospitalId,
                                                                        boolean release) {
        if (bloodGroupStatus == null) {
            return com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(patient.getBloodType());
        }
        return release ? bloodGroupStatus.of(patient, hospitalId) : bloodGroupStatus.withAntibodies(patient, hospitalId);
    }

    private PatientHeaderDTO buildHeader(Patient patient, UUID hospitalId, boolean release, UUID requesterUserId) {
        String mrn = hospitalId != null ? patient.getMrnForHospital(hospitalId) : null;
        UUID mrnHospitalId = mrn != null ? hospitalId : null;
        if (mrn == null) {
            // Fall back to the primary registration MRN so the banner still has an identifier
            // even if no explicit hospital scope was supplied.
            Hospital primary = patient.getPrimaryHospital();
            if (primary != null && primary.getId() != null) {
                mrn = patient.getMrnForHospital(primary.getId());
                mrnHospitalId = mrn != null ? primary.getId() : null;
            }
        }
        // QA R116-P5-07: a chart read shows the weight the vitals tab shows, wherever it was taken; a release
        // copy keeps this hospital's own.
        Optional<com.example.hms.model.PatientVitalSign> weighing = release
            ? latestWeighing(patient.getId(), hospitalId)
            : sharedLatestWeighing(patient.getId(), hospitalId, requesterUserId,
                "Cross-hospital weight read on the treatment relationship");
        return PatientHeaderDTO.builder()
            .id(patient.getId())
            .firstName(patient.getFirstName())
            .lastName(patient.getLastName())
            .fullName(patient.getFullName())
            .mrn(mrn)
            .mrnHospitalId(mrnHospitalId)
            .dateOfBirth(patient.getDateOfBirth())
            .ageYears(ageYearsOf(patient))
            .gender(patient.getGender())
            .bloodType(patient.getBloodType())
            // QA D3901: a release copy carries this hospital's groups only; a chart read adds the antibody flag,
            // which follows the patient from every hospital.
            .bloodGroup(bloodGroupOf(patient, hospitalId, release))
            .latestWeightKg(weighing.map(com.example.hms.model.PatientVitalSign::getWeightKg).orElse(null))
            .latestWeightRecordedAt(weighing.map(com.example.hms.model.PatientVitalSign::getRecordedAt)
                .orElse(null))
            .latestWeightHospitalName(weighedElsewhereName(weighing, hospitalId))
            .build();
    }

    /**
     * QA R116-P5-07: the hospital a weight was taken at when it is not the reading one (null for a weight taken
     * here, or none). Every surface that shows the shared weight (chart header, dispense strip) names it with this.
     */
    static String weighedElsewhereName(Optional<com.example.hms.model.PatientVitalSign> weighing, UUID hospitalId) {
        UUID weighedAt = weighing.map(v -> CrossHospitalReachRecorder.hospitalIdOf(v.getHospital())).orElse(null);
        return weighedAt != null && hospitalId != null && !hospitalId.equals(weighedAt)
            ? weighing.map(v -> v.getHospital().getName()).orElse(null) : null;
    }

    /**
     * QA r70 D3220: the latest row that records a weight, at the acting hospital when there is one (the dose
     * checks read the same row, {@code CdsRuleEngine#loadLatestWeighing}); dated, so an old weight shows as old.
     */
    /**
     * QA R116-P5-07: the visit and dispensing panels said « Aucun poids enregistré » while the vitals tab showed
     * the 62 kg weighed at another hospital. The newest weighing across the hospitals the vitals tab reads
     * ({@code PatientVitalSignServiceImpl#getRecentVitals}: the readable set, less a withheld visit's day), a
     * foreign one accounted on the patient's disclosure ledger.
     */
    private Optional<com.example.hms.model.PatientVitalSign> sharedLatestWeighing(UUID patientId, UUID hospitalId,
                                                                                  UUID requesterUserId,
                                                                                  String description) {
        if (vitalSignRepository == null || patientId == null || hospitalId == null) {
            return latestWeighing(patientId, hospitalId);
        }
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        if (readable == null || readable.isEmpty()) {
            return latestWeighing(patientId, hospitalId);
        }
        com.example.hms.service.recordaccess.RestrictedVisitScope restricted =
            com.example.hms.service.recordaccess.RestrictedVisitScope.of(
                recordAccessPolicy.withheldVisits(requesterUserId, patientId, hospitalId));
        Optional<com.example.hms.model.PatientVitalSign> weighing = vitalSignRepository
            .findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(patientId, readable,
                restricted.isEmpty() ? org.springframework.data.domain.PageRequest.of(0, 1)
                    : org.springframework.data.domain.Pageable.unpaged())
            .stream().filter(restricted::admits).findFirst();
        weighing.ifPresent(v -> reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(java.util.Collections.singletonList(CrossHospitalReachRecorder.hospitalIdOf(v.getHospital())),
                hospitalId),
            description));
        return weighing;
    }

    private Optional<com.example.hms.model.PatientVitalSign> latestWeighing(UUID patientId, UUID hospitalId) {
        if (vitalSignRepository == null || patientId == null) {
            return Optional.empty();
        }
        return hospitalId != null
            ? vitalSignRepository.findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(
                patientId, hospitalId)
            : vitalSignRepository.findFirstByPatient_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(patientId);
    }

    /**
     * E9 #56 — allergies follow the patient: every active row, whichever
     * hospital recorded it, with that hospital named on the chip. A
     * penicillin allergy recorded at Hôpital A is exactly the row the ED at
     * Hôpital B must see.
     */
    private List<AllergySummaryDTO> loadAllergies(UUID patientId, UUID hospitalId, boolean release) {
        // Round 33 (CX-003 class): every active allergy, problem and directive. The banner
        // stopped at 8, 8 and 5 with no word, and a clinician read a cut list as complete.
        // QA D110: an opted-out patient's other-hospital rows stay there.
        // QA D504: unless a break-the-glass session overrides the opt-out.
        List<PatientAllergy> source = release ? allergyRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId)
            : com.example.hms.service.allergy.AllergySharingVisibility.rowsVisibleAt(
            allergyRepository, recordAccessPolicy,
            HospitalContextHolder.getContextOrEmpty().getPrincipalUserId(), patientId, hospitalId);
        return source.stream()
            .filter(PatientAllergy::countsAsCurrent)
            .sorted(Comparator
                .comparing(PatientStoryboardServiceImpl::severityRank).reversed()
                .thenComparing(a -> Optional.ofNullable(a.getRecordedDate()).orElse(LocalDate.MIN),
                    Comparator.reverseOrder()))
            .map(this::toAllergyDto)
            .toList();
    }

    /**
     * E9 #59 — problems follow the patient across the readable hospitals,
     * with the recording hospital on the chip. A foreign problem carrying a
     * sensitivity category is withheld (D3) and counted (#64); it opens via
     * break-the-glass.
     */
    private List<ProblemSummaryDTO> loadProblems(UUID patientId, UUID hospitalId, Set<UUID> readable,
                                                 boolean unlocked, WithheldRows withheld) {
        List<PatientProblem> source = readable != null
            ? problemRepository.findByPatient_IdAndHospital_IdIn(patientId, readable)
            : problemRepository.findByPatient_Id(patientId);
        return source.stream()
            .filter(p -> withheld.admit(p.getHospital(), null, hospitalId,
                sensitivityClassifier.effectiveCategory(p), unlocked))
            .filter(p -> p.getStatus() == null
                || p.getStatus() == ProblemStatus.ACTIVE
                || p.getStatus() == ProblemStatus.RECURRENCE)
            .sorted(Comparator
                .comparing(PatientProblem::isChronic).reversed()
                .thenComparing(p -> Optional.ofNullable(p.getOnsetDate()).orElse(LocalDate.MIN),
                    Comparator.reverseOrder()))
            .map(this::toProblemDto)
            .toList();
    }

    private ActiveEncounterDTO loadActiveEncounter(UUID patientId, UUID hospitalId) {
        if (hospitalId == null) {
            // Without a hospital scope we cannot use the existing repository helper, so fall
            // back to scanning the patient's encounter list and picking the most recent
            // non-terminal one.
            return encounterRepository.findByPatient_Id(patientId).stream()
                .filter(e -> !TERMINAL_ENCOUNTER_STATUSES.contains(e.getStatus()))
                .max(Comparator.comparing(Encounter::getEncounterDate,
                    Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(this::toEncounterDto)
                .orElse(null);
        }
        List<Encounter> active = encounterRepository
            .findByPatient_IdAndHospital_IdAndStatusNotIn(patientId, hospitalId, TERMINAL_ENCOUNTER_STATUSES);
        return active.stream()
            .max(Comparator.comparing(Encounter::getEncounterDate,
                Comparator.nullsFirst(Comparator.naturalOrder())))
            .map(this::toEncounterDto)
            .orElse(null);
    }

    /** QA D252: the latest COMPLETED visit at this hospital (any hospital in global view). */
    private ActiveEncounterDTO loadLastEncounter(UUID patientId, UUID hospitalId) {
        // QA D791: the last visit, not the last prescription written outside one.
        java.util.stream.Stream<Encounter> completed = hospitalId == null
            ? encounterRepository.findByPatient_Id(patientId).stream()
                .filter(e -> e.getStatus() == EncounterStatus.COMPLETED && !e.isPrescriptionAnchor())
            : encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(patientId, hospitalId,
                java.util.EnumSet.complementOf(java.util.EnumSet.of(EncounterStatus.COMPLETED))).stream()
                .filter(e -> !e.isPrescriptionAnchor());
        return completed
            .max(Comparator.comparing(Encounter::getEncounterDate,
                Comparator.nullsFirst(Comparator.naturalOrder())))
            .map(this::toEncounterDto)
            .orElse(null);
    }

    /** E9 #59 — a code status is a property of the patient; directives travel with them. */
    private CodeStatusDTO loadCodeStatus(Patient patient, Set<UUID> readable, boolean release) {
        List<AdvanceDirective> directives = readable != null
            ? advanceDirectiveRepository.findByPatient_IdAndHospital_IdIn(patient.getId(), readable)
            : advanceDirectiveRepository.findByPatient_Id(patient.getId());
        List<DirectiveSummaryDTO> activeDirectives = directives.stream()
            .filter(d -> d.getStatus() == null || d.getStatus() == AdvanceDirectiveStatus.ACTIVE)
            .sorted(Comparator
                .comparing((AdvanceDirective d) -> Optional.ofNullable(d.getEffectiveDate()).orElse(LocalDate.MIN))
                .reversed())
            .map(this::toDirectiveDto)
            .toList();
        if ((patient.getCodeStatus() == null || patient.getCodeStatus().isBlank())
            && activeDirectives.isEmpty()) {
            return null;
        }
        return CodeStatusDTO.builder()
            .status(release ? null : patient.getCodeStatus())
            .directives(activeDirectives)
            .build();
    }

    private AllergySummaryDTO toAllergyDto(PatientAllergy a) {
        return AllergySummaryDTO.builder()
            .id(a.getId())
            .hospitalId(a.getHospital() != null ? a.getHospital().getId() : null)
            .hospitalName(a.getHospital() != null ? a.getHospital().getName() : null)
            .allergenDisplay(a.getAllergenDisplay())
            .allergenCode(a.getAllergenCode())
            .severity(a.getSeverity() != null ? a.getSeverity().name() : null)
            .verificationStatus(a.getVerificationStatus() != null ? a.getVerificationStatus().name() : null)
            .reaction(a.getReaction())
            .build();
    }

    private ProblemSummaryDTO toProblemDto(PatientProblem p) {
        return ProblemSummaryDTO.builder()
            .id(p.getId())
            .hospitalId(p.getHospital() != null ? p.getHospital().getId() : null)
            .hospitalName(p.getHospital() != null ? p.getHospital().getName() : null)
            .problemDisplay(p.getProblemDisplay())
            .problemCode(p.getProblemCode())
            .icdVersion(p.getIcdVersion())
            .status(p.getStatus() != null ? p.getStatus().name() : null)
            .severity(p.getSeverity() != null ? p.getSeverity().name() : null)
            .chronic(p.isChronic())
            .onsetDate(p.getOnsetDate())
            .build();
    }

    private ActiveEncounterDTO toEncounterDto(Encounter e) {
        return ActiveEncounterDTO.builder()
            .id(e.getId())
            .code(e.getCode())
            .encounterType(e.getEncounterType() != null ? e.getEncounterType().name() : null)
            .status(e.getStatus() != null ? e.getStatus().name() : null)
            .encounterDate(e.getEncounterDate())
            .departmentName(e.getDepartment() != null ? e.getDepartment().getName() : null)
            .staffFullName(e.getStaff() != null ? e.getStaff().getFullName() : null)
            .roomAssignment(e.getRoomAssignment())
            .chiefComplaint(e.getChiefComplaint())
            .build();
    }

    private DirectiveSummaryDTO toDirectiveDto(AdvanceDirective d) {
        return DirectiveSummaryDTO.builder()
            .id(d.getId())
            .hospitalId(d.getHospital() != null ? d.getHospital().getId() : null)
            .hospitalName(d.getHospital() != null ? d.getHospital().getName() : null)
            .directiveType(d.getDirectiveType() != null ? d.getDirectiveType().name() : null)
            .status(d.getStatus() != null ? d.getStatus().name() : null)
            .effectiveDate(d.getEffectiveDate())
            .expirationDate(d.getExpirationDate())
            .description(d.getDescription())
            .build();
    }

    private String resolveHospitalName(UUID hospitalId) {
        if (hospitalId == null) {
            return null;
        }
        return hospitalRepository.findClinicalById(hospitalId)
            .map(Hospital::getName)
            .orElse(null);
    }

    private static int severityRank(PatientAllergy a) {
        AllergySeverity sev = a.getSeverity();
        if (sev == null) return 0;
        return switch (sev) {
            case LIFE_THREATENING -> 4;
            case SEVERE -> 3;
            case MODERATE -> 2;
            case MILD -> 1;
            case UNKNOWN -> 0;
        };
    }

    private static AllergySeverity safeAllergySeverity(String name) {
        try {
            return AllergySeverity.valueOf(name);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
