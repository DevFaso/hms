package com.example.hms.service;

import com.example.hms.enums.LabQcEventLevel;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabQcEventMapper;
import com.example.hms.model.LabQcEvent;
import com.example.hms.model.LabQcTarget;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.LabQcEventRequestDTO;
import com.example.hms.payload.dto.LabQcEventResponseDTO;
import com.example.hms.payload.dto.LabQcSummaryDTO;
import com.example.hms.repository.LabQcEventRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class LabQcEventServiceImpl implements LabQcEventService {

    private final LabQcEventRepository qcEventRepository;
    private final LabTestDefinitionRepository labTestDefinitionRepository;
    private final LabQcEventMapper qcEventMapper;
    private final RoleValidator roleValidator;
    private final com.example.hms.repository.LabQcTargetRepository qcTargetRepository;
    private final com.example.hms.repository.UserRepository userRepository;

    @Override
    @Transactional
    public LabQcEventResponseDTO recordQcEvent(LabQcEventRequestDTO request, Locale locale) {
        // QA round 29 sweep (D1318 class): every missing value named in one answer.
        com.example.hms.exception.RequiredFields.check()
            .requireValue(request.getHospitalId(), "hospitalId", "lab.qc.hospital.required")
            .requireValue(request.getQcLevel(), "qcLevel", "lab.qc.levelRequired")
            .requireValue(request.getMeasuredValue(), "measuredValue", "lab.qc.measuredRequired")
            .orThrow();

        LabQcEventLevel level;
        // QA r5 tenancy sweep: a QC event is recorded at the caller's acting hospital; the body's id is a claim.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(request.getHospitalId(), "hospital.notFound", request.getHospitalId());
        try {
            level = LabQcEventLevel.valueOf(request.getQcLevel().trim().toUpperCase(Locale.ROOT));
        } catch (Exception ex) {
            throw new FieldBusinessException("qcLevel", "lab.qc.unknownLevel", String.valueOf(request.getQcLevel()));
        }

        LabTestDefinition testDef = null;
        LabQcTarget target = null;
        if (request.getTestDefinitionId() != null) {
            testDef = labTestDefinitionRepository.findById(request.getTestDefinitionId())
                .orElseThrow(() -> new ResourceNotFoundException("labtestdef.notfound"));
            // r63: the test must be one this hospital can see (its own or a global
            // definition); another hospital's definition is not found.
            requireDefinitionVisibleAt(testDef, request.getHospitalId());
            // QA r81 D4173: a QC run is a measured value against a numeric target, so a
            // culture or a qualitative test (one that states an expected answer) cannot carry one.
            if (!testDef.takesNumericQc()) {
                throw new FieldBusinessException("testDefinitionId", "lab.qc.quantitativeOnly");
            }
            target = qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(
                request.getHospitalId(), testDef.getId(), level).orElse(null);
        }

        // r63 D2304: a run is "latest" by its time, and the latest run per level decides
        // whether results are held, so a run is never dated in the future.
        if (request.getRecordedAt() != null
            && request.getRecordedAt().isAfter(LocalDateTime.now().plusMinutes(5))) {
            throw new FieldBusinessException("recordedAt", "lab.qc.recordedAtFuture");
        }

        // r63 D2304: the expected value is the director's target mean when one is set.
        java.math.BigDecimal expectedValue = request.getExpectedValue();
        if (expectedValue == null && target != null) {
            expectedValue = target.getTargetMean();
        }
        com.example.hms.exception.RequiredFields.check()
            .requireValue(expectedValue, "expectedValue", "lab.qc.expectedRequired")
            .orThrow();

        java.math.BigDecimal targetMean = target != null ? target.getTargetMean() : null;
        java.math.BigDecimal targetSd = target != null ? target.getTargetSd() : null;
        String sdFlag = LabQcStatistics.sdFlag(request.getMeasuredValue(), targetMean, targetSd);

        // r63 D2304: the operator accepts or rejects the run. Without a decision
        // (an API caller predating it) the legacy +/-10% computation stands.
        // QA D4147 (r81, rule set LAB_QC_REJECTION): a control beyond 3 SD of the director's target is out by rule
        // (LabQcAcceptanceRule). It is never stored as accepted, whoever decides and whatever the
        // legacy computation says; the run is recorded as rejected and holds the test's results.
        com.example.hms.service.lab.LabQcAcceptanceRule.requireAcceptable(request.getAccepted(), sdFlag);
        // Westgard multirules (2-2s, R-4s, 4-1s): the control is read with the ones before it and with the other
        // level of its run. A run a rule rejects is never stored as accepted either; the refusal names the rule.
        LocalDateTime recordedAt = request.getRecordedAt() != null ? request.getRecordedAt() : LocalDateTime.now();
        String analyzerId = trimToNull(request.getAnalyzerId());
        String westgardRule = westgardRule(request.getHospitalId(), testDef, level, analyzerId, recordedAt,
            LabQcStatistics.zScore(request.getMeasuredValue(), targetMean, targetSd));
        com.example.hms.service.lab.LabQcAcceptanceRule.requireAcceptableByMultirule(request.getAccepted(), westgardRule);
        // QA r117: with no target for the test and level there is nothing to judge the control against: 90 was
        // accepted against an expected 40 with no warning. A control that would count as conforming (the
        // operator's acceptance, or a value the legacy computation finds within 10 %) is then recorded as NOT
        // EVALUABLE: neither passed nor failed, and not a conforming control for the release gate. A rejection
        // needs no target: the operator's own, or a value the legacy computation finds more than 10 % off the
        // expected one, is cautious; it stands and holds results as before. A non-evaluable rerun never lifts
        // such a hold: the target is set first (the refusal at release says so), then the control is rerun.
        boolean verdict;
        if (request.getAccepted() != null) {
            verdict = request.getAccepted();
        } else {
            double measured = request.getMeasuredValue().doubleValue();
            double expected = expectedValue.doubleValue();
            verdict = expected != 0 && Math.abs((measured - expected) / expected) <= 0.10
                && !com.example.hms.service.lab.LabQcWestgardRules.rejects(westgardRule);
        }
        boolean evaluable = target != null || !verdict;
        boolean passed = evaluable && verdict;

        UUID operatorId = roleValidator.getCurrentUserId();
        LabQcEvent event = LabQcEvent.builder()
            .hospitalId(request.getHospitalId())
            .analyzerId(analyzerId)
            .testDefinition(testDef)
            .qcLevel(level)
            .measuredValue(request.getMeasuredValue())
            .expectedValue(expectedValue)
            .passed(passed)
            .recordedAt(recordedAt)
            .recordedById(operatorId)
            .recordedByDisplay(operatorDisplay(operatorId))
            .notes(request.getNotes())
            .lotNumber(trimToNull(request.getLotNumber()))
            .targetMean(targetMean)
            .targetSd(targetSd)
            .sdFlag(sdFlag)
            .westgardRule(westgardRule)
            .evaluable(evaluable)
            .targetLotNumber(target != null ? trimToNull(target.getLotNumber()) : null)
            .build();

        return qcEventMapper.toResponseDTO(qcEventRepository.save(event));
    }

    /**
     * The Westgard rule the control being recorded breaks, or null. The sequence is the test's earlier controls
     * of the same level on the same analyzer (two analyzers do not share a bias); the run is the other levels'
     * latest controls on that analyzer recorded within {@code SAME_RUN_WINDOW} before this one.
     *
     * <p>The test's targets are locked first and held until the control is inserted: two controls of the same
     * test recorded at the same moment are read one after the other, so the second sees the first. A control
     * that reaches here has a target at its level, so there is always a row to hold.
     */
    private String westgardRule(UUID hospitalId, LabTestDefinition testDef, LabQcEventLevel level, String analyzerId,
                                LocalDateTime recordedAt, Double z) {
        if (z == null || testDef == null) {
            return com.example.hms.service.lab.LabQcWestgardRules.evaluate(z, List.of(), List.of());
        }
        qcTargetRepository.lockTargetsOfTest(hospitalId, testDef.getId());
        List<Double> earlier = new java.util.ArrayList<>();
        for (LabQcEvent event : sequence(hospitalId, testDef.getId(), level, analyzerId, recordedAt,
            com.example.hms.service.lab.LabQcWestgardRules.HISTORY_NEEDED)) {
            earlier.add(LabQcStatistics.zScore(event.getMeasuredValue(), event.getTargetMean(), event.getTargetSd()));
        }
        LocalDateTime runStart = recordedAt.minus(com.example.hms.service.lab.LabQcWestgardRules.SAME_RUN_WINDOW);
        List<Double> sameRun = new java.util.ArrayList<>();
        for (LabQcEventLevel other : LabQcEventLevel.values()) {
            if (other == level) {
                continue;
            }
            // The newest control of that level on this analyzer: in the run only if recent enough.
            for (LabQcEvent event : sequence(hospitalId, testDef.getId(), other, analyzerId, recordedAt, 1)) {
                if (!event.getRecordedAt().isBefore(runStart)) {
                    sameRun.add(LabQcStatistics.zScore(event.getMeasuredValue(), event.getTargetMean(),
                        event.getTargetSd()));
                }
            }
        }
        return com.example.hms.service.lab.LabQcWestgardRules.evaluate(z, earlier, sameRun);
    }

    /** The newest controls of a test and level on an analyzer (or with none named) up to a moment. */
    private List<LabQcEvent> sequence(UUID hospitalId, UUID testDefinitionId, LabQcEventLevel level,
                                      String analyzerId, LocalDateTime upTo, int howMany) {
        Pageable newest = org.springframework.data.domain.PageRequest.of(0, howMany);
        return analyzerId == null
            ? qcEventRepository.findSequenceWithoutAnalyzerUpTo(hospitalId, testDefinitionId, level, upTo, newest)
            : qcEventRepository.findSequenceOnAnalyzerUpTo(hospitalId, testDefinitionId, level, analyzerId, upTo,
                newest);
    }

    /** r63: a definition is visible at a hospital when it is that hospital's or global. */
    static void requireDefinitionVisibleAt(LabTestDefinition definition, UUID hospitalId) {
        UUID owner = definition.getHospital() != null ? definition.getHospital().getId() : null;
        if (owner != null && hospitalId != null && !owner.equals(hospitalId)) {
            throw new ResourceNotFoundException("labtestdef.notfound");
        }
    }

    private String operatorDisplay(UUID userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId)
            .map(u -> {
                String full = ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                    + (u.getLastName() == null ? "" : u.getLastName())).trim();
                return full.isEmpty() ? u.getUsername() : full;
            })
            .orElse(null);
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    @Transactional(readOnly = true)
    public LabQcEventResponseDTO getQcEventById(UUID id, Locale locale) {
        // r63: a QC event is read at its own hospital only (a super-admin in global view reads any).
        UUID scopedHospitalId = roleValidator.requireActiveHospitalId();
        LabQcEvent event = (scopedHospitalId == null
                ? qcEventRepository.findById(id)
                : qcEventRepository.findByIdAndHospitalId(id, scopedHospitalId))
            .orElseThrow(() -> new ResourceNotFoundException("labqcevent.notfound"));
        return qcEventMapper.toResponseDTO(event);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabQcEventResponseDTO> getQcEventsByHospital(UUID hospitalId, Pageable pageable, Locale locale) {
        // r63: the hospital filter is a claim; a pinned caller lists its own hospital only.
        UUID scopedHospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId != null) {
            com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(
                hospitalId, "hospital.notFound", hospitalId);
            scopedHospitalId = hospitalId;
        }
        if (scopedHospitalId == null) {
            // Super-admin: return all
            return qcEventRepository.findAll(pageable).map(qcEventMapper::toResponseDTO);
        }
        return qcEventRepository.findByHospitalId(scopedHospitalId, pageable)
            .map(qcEventMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabQcEventResponseDTO> getQcEventsByDefinition(UUID testDefinitionId, Pageable pageable, Locale locale) {
        UUID scopedHospitalId = roleValidator.requireActiveHospitalId();
        if (scopedHospitalId == null) {
            // SUPER_ADMIN: no hospital scoping — return across all hospitals
            return qcEventRepository.findByTestDefinitionId(testDefinitionId, pageable)
                .map(qcEventMapper::toResponseDTO);
        }
        return qcEventRepository.findByTestDefinitionIdAndHospitalId(testDefinitionId, scopedHospitalId, pageable)
            .map(qcEventMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabQcSummaryDTO> getQcSummary(Locale locale) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        List<Object[]> rows = (hospitalId != null)
            ? qcEventRepository.findQcSummaryByHospitalId(hospitalId)
            : qcEventRepository.findQcSummaryAll();

        return rows.stream().map(row -> {
            UUID testDefId   = (UUID) row[0];
            String testName  = (String) row[1];
            long total       = ((Number) row[2]).longValue();
            long passed      = ((Number) row[3]).longValue();
            long failed      = ((Number) row[4]).longValue();
            LocalDateTime lastDate = (LocalDateTime) row[5];
            long notEvaluable = row.length > 6 && row[6] != null ? ((Number) row[6]).longValue() : 0L;
            // The rate is over the controls that could be judged.
            long judged = total - notEvaluable;
            double passRate  = judged > 0 ? (double) passed / judged * 100.0 : 0.0;

            return LabQcSummaryDTO.builder()
                .testDefinitionId(testDefId)
                .testName(testName)
                .totalEvents(total)
                .passedEvents(passed)
                .failedEvents(failed)
                .notEvaluableEvents(notEvaluable)
                .passRate(Math.round(passRate * 100.0) / 100.0)
                .lastEventDate(lastDate)
                .build();
        }).toList();
    }
}
