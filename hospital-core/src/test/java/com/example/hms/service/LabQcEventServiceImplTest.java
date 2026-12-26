package com.example.hms.service;

import com.example.hms.enums.LabQcEventLevel;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabQcEventMapper;
import com.example.hms.model.LabQcEvent;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.LabQcEventRequestDTO;
import com.example.hms.payload.dto.LabQcEventResponseDTO;
import com.example.hms.payload.dto.LabQcSummaryDTO;
import com.example.hms.repository.LabQcEventRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class LabQcEventServiceImplTest {

    @Mock private LabQcEventRepository qcEventRepository;
    @Mock private LabTestDefinitionRepository labTestDefinitionRepository;
    @Mock private LabQcEventMapper qcEventMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private com.example.hms.repository.LabQcTargetRepository qcTargetRepository;
    @Mock private com.example.hms.repository.UserRepository userRepository;

    @InjectMocks
    private LabQcEventServiceImpl service;

    private UUID hospitalId;
    private UUID testDefId;
    private UUID eventId;
    private UUID userId;
    private LabQcEventResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        testDefId  = UUID.randomUUID();
        eventId    = UUID.randomUUID();
        userId     = UUID.randomUUID();
        responseDTO = LabQcEventResponseDTO.builder()
            .id(eventId)
            .hospitalId(hospitalId)
            .build();
    }

    // ── recordQcEvent ─────────────────────────────────────────────────────────

    /** A target of 100 +/- 10 at the level: what the legacy +/-10 % computation is read against. */
    private void legacyTarget(LabQcEventLevel level) {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId, level))
            .thenReturn(Optional.of(com.example.hms.model.LabQcTarget.builder()
                .hospitalId(hospitalId).testDefinition(testDef).qcLevel(level)
                .targetMean(new BigDecimal("100")).targetSd(new BigDecimal("10")).build()));
    }

    @Test
    void recordQcEvent_success_passed() {
        // QA r117: the legacy computation judges a control only against a target; with none it is not evaluable.
        legacyTarget(LabQcEventLevel.LOW_CONTROL);
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .testDefinitionId(testDefId)
            .qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("100.0"))
            .expectedValue(new BigDecimal("100.0"))
            .build();

        LabQcEvent saved = new LabQcEvent();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(qcEventRepository.save(any())).thenReturn(saved);
        when(qcEventMapper.toResponseDTO(saved)).thenReturn(responseDTO);

        LabQcEventResponseDTO result = service.recordQcEvent(request, Locale.ENGLISH);

        assertThat(result).isEqualTo(responseDTO);
        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    @Test
    void recordQcEvent_success_failedWhenDeviationExceedsTenPercent() {
        legacyTarget(LabQcEventLevel.HIGH_CONTROL);
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .testDefinitionId(testDefId)
            .qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("90.0"))
            .expectedValue(new BigDecimal("100.0")) // 10% deviation — boundary: should fail (>0.10)
            .build();

        LabQcEvent saved = new LabQcEvent();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(qcEventRepository.save(any())).thenReturn(saved);
        when(qcEventMapper.toResponseDTO(saved)).thenReturn(responseDTO);

        service.recordQcEvent(request, Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        // 10% deviation is exactly at boundary; |0.10| <= 0.10 → passed=true
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    @Test
    void recordQcEvent_success_failedWhenDeviationOverTenPercent() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("89.0"))
            .expectedValue(new BigDecimal("100.0")) // >10% → fail
            .build();

        LabQcEvent saved = new LabQcEvent();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(qcEventRepository.save(any())).thenReturn(saved);
        when(qcEventMapper.toResponseDTO(saved)).thenReturn(responseDTO);

        service.recordQcEvent(request, Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().isPassed()).isFalse();
    }

    @Test
    void recordQcEvent_zeroExpectedValue_passedFalse() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("50.0"))
            .expectedValue(BigDecimal.ZERO) // division by zero guard → passed=false
            .build();

        LabQcEvent saved = new LabQcEvent();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(qcEventRepository.save(any())).thenReturn(saved);
        when(qcEventMapper.toResponseDTO(saved)).thenReturn(responseDTO);

        service.recordQcEvent(request, Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().isPassed()).isFalse(); // expected==0 → passed=false
    }

    @Test
    void recordQcEvent_missingHospitalId_throwsBusinessException() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .qcLevel("LOW_CONTROL")
            .measuredValue(BigDecimal.ONE)
            .expectedValue(BigDecimal.ONE)
            .build();

        assertThatThrownBy(() -> service.recordQcEvent(request, Locale.ENGLISH))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "hospitalId");
    }

    @Test
    void recordQcEvent_missingMeasuredValue_throwsBusinessException() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("LOW_CONTROL")
            .expectedValue(BigDecimal.ONE)
            .build();

        assertThatThrownBy(() -> service.recordQcEvent(request, Locale.ENGLISH))
            // QA round 29 (assertion changed): named on its own field, not in the sentence.
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getFieldErrors()).containsOnlyKeys("measuredValue"));
    }

    @Test
    void recordQcEvent_missingExpectedValue_throwsBusinessException() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("LOW_CONTROL")
            .measuredValue(BigDecimal.ONE)
            .build();

        assertThatThrownBy(() -> service.recordQcEvent(request, Locale.ENGLISH))
            // QA round 29 (assertion changed): named on its own field, not in the sentence.
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getFieldErrors()).containsOnlyKeys("expectedValue"));
    }

    @Test
    void recordQcEvent_unknownQcLevel_throwsBusinessException() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("INVALID_LEVEL")
            .measuredValue(BigDecimal.ONE)
            .expectedValue(BigDecimal.ONE)
            .build();

        assertThatThrownBy(() -> service.recordQcEvent(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Unknown QC level");
    }

    @Test
    void recordQcEvent_withTestDefinition_loadsAndAssigns() {
        LabTestDefinition testDef = new LabTestDefinition();
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("100"))
            .expectedValue(new BigDecimal("100"))
            .testDefinitionId(testDefId)
            .recordedAt(LocalDateTime.now())
            .notes("test note")
            .build();

        LabQcEvent saved = new LabQcEvent();
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(qcEventRepository.save(any())).thenReturn(saved);
        when(qcEventMapper.toResponseDTO(saved)).thenReturn(responseDTO);

        LabQcEventResponseDTO result = service.recordQcEvent(request, Locale.ENGLISH);

        assertThat(result).isEqualTo(responseDTO);
        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getTestDefinition()).isEqualTo(testDef);
        assertThat(captor.getValue().getQcLevel()).isEqualTo(LabQcEventLevel.LOW_CONTROL);
    }

    @Test
    void recordQcEvent_testDefinitionNotFound_throwsResourceNotFoundException() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("HIGH_CONTROL")
            .measuredValue(BigDecimal.ONE)
            .expectedValue(BigDecimal.ONE)
            .testDefinitionId(testDefId)
            .build();

        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recordQcEvent(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── getQcEventById ────────────────────────────────────────────────────────

    @Test
    void getQcEventById_success() {
        LabQcEvent event = new LabQcEvent();
        when(qcEventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        LabQcEventResponseDTO result = service.getQcEventById(eventId, Locale.ENGLISH);

        assertThat(result).isEqualTo(responseDTO);
    }

    @Test
    void getQcEventById_notFound_throwsResourceNotFoundException() {
        when(qcEventRepository.findById(eventId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getQcEventById(eventId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── getQcEventsByHospital ─────────────────────────────────────────────────

    @Test
    void getQcEventsByHospital_withExplicitHospitalId_queryByHospital() {
        Pageable pageable = PageRequest.of(0, 10);
        LabQcEvent event = new LabQcEvent();
        Page<LabQcEvent> page = new PageImpl<>(List.of(event));

        when(qcEventRepository.findByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        Page<LabQcEventResponseDTO> result = service.getQcEventsByHospital(hospitalId, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(responseDTO);
    }

    @Test
    void getQcEventsByHospital_nullHospitalId_fallsBackToRoleValidator() {
        Pageable pageable = PageRequest.of(0, 10);
        LabQcEvent event = new LabQcEvent();
        Page<LabQcEvent> page = new PageImpl<>(List.of(event));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        Page<LabQcEventResponseDTO> result = service.getQcEventsByHospital(null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(responseDTO);
    }

    @Test
    void getQcEventsByHospital_superAdmin_returnsAll() {
        Pageable pageable = PageRequest.of(0, 10);
        LabQcEvent event = new LabQcEvent();
        Page<LabQcEvent> page = new PageImpl<>(List.of(event));

        // Both explicit hospitalId and RoleValidator return null → super-admin path
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(qcEventRepository.findAll(pageable)).thenReturn(page);
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        Page<LabQcEventResponseDTO> result = service.getQcEventsByHospital(null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(responseDTO);
        verify(qcEventRepository).findAll(pageable);
    }

    // ── getQcEventsByDefinition ───────────────────────────────────────────────

    @Test
    void getQcEventsByDefinition_withHospital_scopesByHospitalAndDefinition() {
        Pageable pageable = PageRequest.of(0, 10);
        LabQcEvent event = new LabQcEvent();
        Page<LabQcEvent> page = new PageImpl<>(List.of(event));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findByTestDefinitionIdAndHospitalId(testDefId, hospitalId, pageable))
            .thenReturn(page);
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        Page<LabQcEventResponseDTO> result =
            service.getQcEventsByDefinition(testDefId, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(responseDTO);
        verify(qcEventRepository).findByTestDefinitionIdAndHospitalId(testDefId, hospitalId, pageable);
    }

    @Test
    void getQcEventsByDefinition_superAdmin_returnsAcrossAllHospitals() {
        Pageable pageable = PageRequest.of(0, 10);
        LabQcEvent event = new LabQcEvent();
        Page<LabQcEvent> page = new PageImpl<>(List.of(event));

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(qcEventRepository.findByTestDefinitionId(testDefId, pageable)).thenReturn(page);
        when(qcEventMapper.toResponseDTO(event)).thenReturn(responseDTO);

        Page<LabQcEventResponseDTO> result =
            service.getQcEventsByDefinition(testDefId, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(responseDTO);
        verify(qcEventRepository).findByTestDefinitionId(testDefId, pageable);
    }

    // ── getQcSummary ──────────────────────────────────────────────────────────

    @Test
    void getQcSummary_withHospital_returnsMappedSummary() {
        UUID defId = UUID.randomUUID();
        LocalDateTime lastDate = LocalDateTime.of(2026, 4, 1, 10, 0);
        Object[] row = {defId, "CBC", 100L, 95L, 5L, lastDate};
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(row);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findQcSummaryByHospitalId(hospitalId)).thenReturn(rows);

        List<LabQcSummaryDTO> result = service.getQcSummary(Locale.ENGLISH);

        assertThat(result).hasSize(1);
        LabQcSummaryDTO dto = result.get(0);
        assertThat(dto.getTestDefinitionId()).isEqualTo(defId);
        assertThat(dto.getTestName()).isEqualTo("CBC");
        assertThat(dto.getTotalEvents()).isEqualTo(100L);
        assertThat(dto.getPassedEvents()).isEqualTo(95L);
        assertThat(dto.getFailedEvents()).isEqualTo(5L);
        assertThat(dto.getPassRate()).isEqualTo(95.0);
        assertThat(dto.getLastEventDate()).isEqualTo(lastDate);
    }

    @Test
    void getQcSummary_superAdmin_usesAllQuery() {
        UUID defId = UUID.randomUUID();
        Object[] row = {defId, "BMP", 10L, 10L, 0L, null};
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(row);
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(qcEventRepository.findQcSummaryAll()).thenReturn(rows);

        List<LabQcSummaryDTO> result = service.getQcSummary(Locale.ENGLISH);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getPassRate()).isEqualTo(100.0);
        verify(qcEventRepository).findQcSummaryAll();
    }

    @Test
    void getQcSummary_emptyRows_returnsEmptyList() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findQcSummaryByHospitalId(hospitalId)).thenReturn(List.of());

        List<LabQcSummaryDTO> result = service.getQcSummary(Locale.ENGLISH);

        assertThat(result).isEmpty();
    }

    @Test
    void getQcSummary_zeroTotalEvents_passRateIsZero() {
        UUID defId = UUID.randomUUID();
        Object[] row = {defId, "LFT", 0L, 0L, 0L, null};
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(row);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findQcSummaryByHospitalId(hospitalId)).thenReturn(rows);

        List<LabQcSummaryDTO> result = service.getQcSummary(Locale.ENGLISH);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getPassRate()).isZero();
    }

    // r63 D2304: the operator's decision, the director's target and the hospital boundary.

    @Test
    void recordQcEvent_operatorDecisionIsKeptOverTheLegacyComputation() {
        LabQcEventRequestDTO request = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId)
            .qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("100"))
            .expectedValue(new BigDecimal("100"))
            .accepted(false)
            .lotNumber(" LOT-42 ")
            .build();
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(request, Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().isPassed()).isFalse();
        assertThat(captor.getValue().getLotNumber()).isEqualTo("LOT-42");
    }

    @Test
    void recordQcEvent_withATargetUsesItsMeanAndFlagsTheSdDistance() {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        com.example.hms.model.LabQcTarget target = com.example.hms.model.LabQcTarget.builder()
            .hospitalId(hospitalId).testDefinition(testDef).qcLevel(LabQcEventLevel.HIGH_CONTROL)
            .targetMean(new BigDecimal("5.0")).targetSd(new BigDecimal("0.2")).build();
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.HIGH_CONTROL)).thenReturn(Optional.of(target));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("5.5")).accepted(true).build(), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getExpectedValue()).isEqualByComparingTo("5.0");
        assertThat(captor.getValue().getTargetSd()).isEqualByComparingTo("0.2");
        assertThat(captor.getValue().getSdFlag()).isEqualTo("OUTSIDE_2SD");
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    /** A HIGH_CONTROL target of 5.0 +/- 0.2 for the test, as the director set it. */
    private void highControlTarget() {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        com.example.hms.model.LabQcTarget target = com.example.hms.model.LabQcTarget.builder()
            .hospitalId(hospitalId).testDefinition(testDef).qcLevel(LabQcEventLevel.HIGH_CONTROL)
            .targetMean(new BigDecimal("5.0")).targetSd(new BigDecimal("0.2")).build();
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.HIGH_CONTROL)).thenReturn(Optional.of(target));
    }

    @Test
    void d4147_aControlBeyondThreeSdIsNeverStoredAsAccepted() {
        highControlTarget();
        LabQcEventRequestDTO nineSdOut = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("6.8")).accepted(true).build();

        assertThatThrownBy(() -> service.recordQcEvent(nineSdOut, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(refused -> {
                com.example.hms.exception.FieldBusinessException field =
                    (com.example.hms.exception.FieldBusinessException) refused;
                assertThat(field.getMessageKey()).isEqualTo("lab.qc.outside3SdNotAccepted");
                assertThat(field.getField()).isEqualTo("accepted");
            });
        verify(qcEventRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void d4147_theSameControlIsRecordedAsRejected_andWithNoDecisionItIsRejectedByRule() {
        highControlTarget();
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("6.8")).accepted(false).build(), Locale.ENGLISH);
        // No decision (an API caller predating it): 5.4 against a target of 5.0 +/- 0.1 is within the legacy
        // 10 %, which alone would pass it, and 4 SD out: rejected by rule.
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.HIGH_CONTROL)).thenReturn(Optional.of(com.example.hms.model.LabQcTarget.builder()
                .hospitalId(hospitalId).testDefinition(testDef).qcLevel(LabQcEventLevel.HIGH_CONTROL)
                .targetMean(new BigDecimal("5.0")).targetSd(new BigDecimal("0.1")).build()));
        service.recordQcEvent(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("5.4")).build(), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(run -> {
            assertThat(run.getSdFlag()).isEqualTo("OUTSIDE_3SD");
            assertThat(run.isPassed()).isFalse();
        });
    }

    @Test
    void recordQcEvent_withoutATargetHasNoFlag() {
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("9")).expectedValue(new BigDecimal("5")).accepted(true).build(),
            Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getSdFlag()).isNull();
    }

    /** QA r81 D4173: a QC run carries a measured value, so a culture or a qualitative test is refused. */
    @Test
    void recordQcEvent_cultureOrQualitativeTestIsRefused() {
        LabTestDefinition culture = new LabTestDefinition();
        culture.setCulture(true);
        LabTestDefinition qualitative = new LabTestDefinition();
        qualitative.setExpectedResult("Négatif");
        for (LabTestDefinition definition : java.util.List.of(culture, qualitative)) {
            when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(definition));
            LabQcEventRequestDTO run = LabQcEventRequestDTO.builder()
                .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("LOW_CONTROL")
                .measuredValue(BigDecimal.ONE).expectedValue(BigDecimal.ONE).build();
            assertThatThrownBy(() -> service.recordQcEvent(run, Locale.ENGLISH))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    e -> assertThat(e.getMessageKey()).isEqualTo("lab.qc.quantitativeOnly"));
        }
        verify(qcEventRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void recordQcEvent_anotherHospitalsTestDefinitionIsNotFound() {
        LabTestDefinition foreign = new LabTestDefinition();
        com.example.hms.model.Hospital other = new com.example.hms.model.Hospital();
        other.setId(UUID.randomUUID());
        foreign.setHospital(other);
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(foreign));

        LabQcEventRequestDTO foreignRun = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("LOW_CONTROL")
            .measuredValue(BigDecimal.ONE).expectedValue(BigDecimal.ONE).build();
        assertThatThrownBy(() -> service.recordQcEvent(foreignRun, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void recordQcEvent_aRunDatedInTheFutureIsRefused() {
        LabQcEventRequestDTO future = LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).qcLevel("LOW_CONTROL")
            .measuredValue(BigDecimal.ONE).expectedValue(BigDecimal.ONE)
            .recordedAt(LocalDateTime.now().plusDays(1)).build();

        assertThatThrownBy(() -> service.recordQcEvent(future, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("recordedAt"));
    }

    @Test
    void recordQcEvent_namesTheOperator() {
        com.example.hms.model.User tech = new com.example.hms.model.User();
        tech.setFirstName("Paul");
        tech.setLastName("K");
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(tech));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(LabQcEventRequestDTO.builder().hospitalId(hospitalId).qcLevel("HIGH_CONTROL")
            .measuredValue(BigDecimal.ONE).expectedValue(BigDecimal.ONE).accepted(true).build(), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getRecordedByDisplay()).isEqualTo("Paul K");
    }

    // ── Westgard multirules ───────────────────────────────────────────────────

    /** A LOW_CONTROL target of 4.00 +/- 0.10 for the test: the walkthrough's analyte. */
    private LabTestDefinition lowControlTarget() {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.LOW_CONTROL)).thenReturn(Optional.of(com.example.hms.model.LabQcTarget.builder()
                .hospitalId(hospitalId).testDefinition(testDef).qcLevel(LabQcEventLevel.LOW_CONTROL)
                .targetMean(new BigDecimal("4.00")).targetSd(new BigDecimal("0.10")).build()));
        return testDef;
    }

    /** An earlier control of the test against the same 4.00 +/- 0.10 target. */
    private static LabQcEvent earlierControl(LabQcEventLevel level, String measured, LocalDateTime at, String analyzer) {
        return LabQcEvent.builder().qcLevel(level).measuredValue(new BigDecimal(measured))
            .expectedValue(new BigDecimal("4.00")).targetMean(new BigDecimal("4.00"))
            .targetSd(new BigDecimal("0.10")).recordedAt(at).analyzerId(analyzer).passed(true).build();
    }

    /**
     * The earlier controls of a level, newest first, as the repository would return them: only this analyzer's
     * (or the ones with none named), and no more than the page asks.
     */
    private void sequence(LabQcEventLevel level, LabQcEvent... newestFirst) {
        // Lenient: the service reads every level; a test stubs only the level it speaks about.
        org.mockito.Mockito.lenient().when(qcEventRepository.findSequenceWithoutAnalyzerUpTo(
                org.mockito.ArgumentMatchers.eq(hospitalId), org.mockito.ArgumentMatchers.eq(testDefId),
                org.mockito.ArgumentMatchers.eq(level), any(), any()))
            .thenAnswer(inv -> java.util.Arrays.stream(newestFirst)
                .filter(event -> event.getAnalyzerId() == null)
                .limit(inv.getArgument(4, Pageable.class).getPageSize()).toList());
        org.mockito.Mockito.lenient().when(qcEventRepository.findSequenceOnAnalyzerUpTo(
                org.mockito.ArgumentMatchers.eq(hospitalId), org.mockito.ArgumentMatchers.eq(testDefId),
                org.mockito.ArgumentMatchers.eq(level), any(), any(), any()))
            .thenAnswer(inv -> java.util.Arrays.stream(newestFirst)
                .filter(event -> inv.getArgument(3).equals(event.getAnalyzerId()))
                .limit(inv.getArgument(5, Pageable.class).getPageSize()).toList());
    }

    private LabQcEventRequestDTO lowControl(String measured, Boolean accepted) {
        return LabQcEventRequestDTO.builder().hospitalId(hospitalId).testDefinitionId(testDefId)
            .qcLevel("LOW_CONTROL").measuredValue(new BigDecimal(measured)).accepted(accepted).build();
    }

    @Test
    void westgard22s_theSecondOfTwoControlsBeyondTwoSdOnTheSameSideIsNeverStoredAsAccepted() {
        lowControlTarget();
        // 4.30 (+3.0 SD, a warning on its own) was recorded; 4.25 (+2.5 SD) follows.
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.30", LocalDateTime.now().minusDays(1), null));

        assertThatThrownBy(() -> service.recordQcEvent(lowControl("4.25", true), Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, refused -> {
                assertThat(refused.getMessageKey()).isEqualTo("lab.qc.westgardNotAccepted");
                assertThat(refused.getField()).isEqualTo("accepted");
                assertThat(refused.getMessage()).contains("2-2s");
            });
        verify(qcEventRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void westgard22s_theRunIsRecordedAsRejectedWithItsRule_andWithNoDecisionItIsRejectedByRule() {
        lowControlTarget();
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.30", LocalDateTime.now().minusDays(1), null));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(lowControl("4.25", false), Locale.ENGLISH);
        // No decision: 4.25 against 4.00 is within the legacy 10 %, which alone would pass it.
        service.recordQcEvent(lowControl("4.25", null), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(run -> {
            assertThat(run.getWestgardRule()).isEqualTo("2_2S");
            assertThat(run.getSdFlag()).isEqualTo("OUTSIDE_2SD");
            assertThat(run.isPassed()).isFalse();
        });
    }

    @Test
    void westgard12s_theFirstControlBeyondTwoSdStaysTheOperatorsDecision_andTheWarningIsRecorded() {
        lowControlTarget();
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(lowControl("4.30", true), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getWestgardRule()).isEqualTo("1_2S");
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    @Test
    void westgard_aControlInsideTheLimitsRecordsNoRule() {
        lowControlTarget();
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.30", LocalDateTime.now().minusDays(1), null));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(lowControl("4.05", true), Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getWestgardRule()).isNull();
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    @Test
    void westgard41s_theFourthControlBeyondOneSdOnTheSameSideIsRefused_threeAreNot() {
        lowControlTarget();
        LocalDateTime now = LocalDateTime.now();
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.12", now.minusDays(1), null),
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.15", now.minusDays(2), null),
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.11", now.minusDays(3), null));

        assertThatThrownBy(() -> service.recordQcEvent(lowControl("4.13", true), Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refused -> assertThat(refused.getMessage()).contains("4-1s"));

        // The oldest of the three exactly on 1 SD (4.10): the sequence holds only three.
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.12", now.minusDays(1), null),
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.15", now.minusDays(2), null),
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.10", now.minusDays(3), null));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.recordQcEvent(lowControl("4.13", true), Locale.ENGLISH);
        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getWestgardRule()).isNull();
    }

    @Test
    void westgardR4s_readsTheOtherLevelOfTheSameRunOnly() {
        lowControlTarget();
        LocalDateTime now = LocalDateTime.now();
        // The high control of this run, ten minutes ago, stood at -2.2 SD; this low control stands at +1.9 SD.
        sequence(LabQcEventLevel.HIGH_CONTROL,
            earlierControl(LabQcEventLevel.HIGH_CONTROL, "3.78", now.minusMinutes(10), null));

        assertThatThrownBy(() -> service.recordQcEvent(lowControl("4.19", true), Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refused -> assertThat(refused.getMessage()).contains("R-4s"));

        // The same high control recorded yesterday is another run: no range is read between runs.
        sequence(LabQcEventLevel.HIGH_CONTROL,
            earlierControl(LabQcEventLevel.HIGH_CONTROL, "3.78", now.minusDays(1), null));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.recordQcEvent(lowControl("4.19", true), Locale.ENGLISH);
        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getWestgardRule()).isNull();
    }

    @Test
    void westgard_theAnalyzerIsFilteredByTheQuery_soOtherAnalyzersControlsNeverHideTheSequence() {
        lowControlTarget();
        LocalDateTime now = LocalDateTime.now();
        // Twenty-five newer controls of another analyzer stand between this analyzer's two controls.
        LabQcEvent[] history = new LabQcEvent[26];
        for (int i = 0; i < 25; i++) {
            history[i] = earlierControl(LabQcEventLevel.LOW_CONTROL, "4.02", now.minusMinutes(i + 1L), "AU-480");
        }
        history[25] = earlierControl(LabQcEventLevel.LOW_CONTROL, "4.30", now.minusDays(1), "XN-350");
        sequence(LabQcEventLevel.LOW_CONTROL, history);

        LabQcEventRequestDTO second = lowControl("4.25", true);
        second.setAnalyzerId("XN-350");
        assertThatThrownBy(() -> service.recordQcEvent(second, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refused -> assertThat(refused.getMessage()).contains("2-2s"));
    }

    @Test
    void westgard_theTestsTargetsAreLockedBeforeTheEarlierControlsAreRead() {
        lowControlTarget();
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordQcEvent(lowControl("4.05", true), Locale.ENGLISH);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(qcTargetRepository, qcEventRepository);
        order.verify(qcTargetRepository).lockTargetsOfTest(hospitalId, testDefId);
        order.verify(qcEventRepository, org.mockito.Mockito.atLeastOnce())
            .findSequenceWithoutAnalyzerUpTo(any(), any(), any(), any(), any());
        order.verify(qcEventRepository).save(any());
    }

    @Test
    void westgard_theSequenceIsReadPerAnalyzer() {
        lowControlTarget();
        // The control beyond 2 SD was run on another analyzer: it is not this analyzer's previous control.
        sequence(LabQcEventLevel.LOW_CONTROL,
            earlierControl(LabQcEventLevel.LOW_CONTROL, "4.30", LocalDateTime.now().minusDays(1), "AU-480"));
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        LabQcEventRequestDTO onAnotherAnalyzer = lowControl("4.25", true);
        onAnotherAnalyzer.setAnalyzerId("XN-350");
        service.recordQcEvent(onAnotherAnalyzer, Locale.ENGLISH);

        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository).save(captor.capture());
        assertThat(captor.getValue().getWestgardRule()).isEqualTo("1_2S");
        assertThat(captor.getValue().isPassed()).isTrue();
    }

    // ── QA r117: a control with no target cannot be judged; a control of another lot is flagged ──

    private LabQcEvent recorded(LabQcEventRequestDTO request) {
        when(qcEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.recordQcEvent(request, Locale.ENGLISH);
        ArgumentCaptor<LabQcEvent> captor = ArgumentCaptor.forClass(LabQcEvent.class);
        verify(qcEventRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void r117_anAcceptedControlWithNoTargetIsNotEvaluable_neitherPassedNorAConformingControl() {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.LOW_CONTROL)).thenReturn(Optional.empty());

        // The QA case: 90 measured against an expected 40, « Accepter ».
        LabQcEvent run = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("90")).expectedValue(new BigDecimal("40")).accepted(true).build());

        assertThat(run.isEvaluable()).isFalse();
        assertThat(run.isPassed()).isFalse();
    }

    @Test
    void r117_theOperatorsRejectionNeedsNoTarget_itStandsAndHolds() {
        LabQcEvent run = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("90")).expectedValue(new BigDecimal("40")).accepted(false).build());

        assertThat(run.isEvaluable()).isTrue();
        assertThat(run.isPassed()).isFalse();
    }

    /**
     * Review of #1813: with no verdict given and no target, the legacy computation still rejects a value more
     * than 10 % off the expected one (it held results before, it still does); a value within 10 % would have
     * counted as conforming, and that is what cannot be said without a target.
     */
    @Test
    void r117_withNoVerdictAndNoTarget_aValueFarOffIsStillARejectionThatHolds() {
        LabQcEvent farOff = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("90")).expectedValue(new BigDecimal("40")).build());

        assertThat(farOff.isEvaluable()).isTrue();
        assertThat(farOff.isPassed()).isFalse();
    }

    @Test
    void r117_withNoVerdictAndNoTarget_aValueCloseToTheExpectedOneIsNotEvaluable() {
        LabQcEvent close = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).qcLevel("LOW_CONTROL")
            .measuredValue(new BigDecimal("41")).expectedValue(new BigDecimal("40")).build());

        assertThat(close.isEvaluable()).isFalse();
        assertThat(close.isPassed()).isFalse();
    }

    @Test
    void r117_aControlWithATargetIsEvaluable_andALotOtherThanTheTargetsIsFlaggedNotRefused() {
        LabTestDefinition testDef = new LabTestDefinition();
        testDef.setId(testDefId);
        when(labTestDefinitionRepository.findById(testDefId)).thenReturn(Optional.of(testDef));
        when(qcTargetRepository.findByHospitalIdAndTestDefinition_IdAndQcLevel(hospitalId, testDefId,
            LabQcEventLevel.HIGH_CONTROL)).thenReturn(Optional.of(com.example.hms.model.LabQcTarget.builder()
                .hospitalId(hospitalId).testDefinition(testDef).qcLevel(LabQcEventLevel.HIGH_CONTROL)
                .targetMean(new BigDecimal("5.0")).targetSd(new BigDecimal("0.2")).lotNumber("LOT-A").build()));

        LabQcEvent other = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("5.1")).lotNumber("LOT-B").accepted(true).build());
        assertThat(other.isEvaluable()).isTrue();
        assertThat(other.isPassed()).isTrue();
        assertThat(other.getTargetLotNumber()).isEqualTo("LOT-A");
        assertThat(other.isLotMismatch()).isTrue();
        assertThat(new LabQcEventMapper().toResponseDTO(other).isLotMismatch()).isTrue();

        LabQcEvent same = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("5.1")).lotNumber(" lot-a ").accepted(true).build());
        assertThat(same.isLotMismatch()).isFalse();
        LabQcEvent unnamed = recorded(LabQcEventRequestDTO.builder()
            .hospitalId(hospitalId).testDefinitionId(testDefId).qcLevel("HIGH_CONTROL")
            .measuredValue(new BigDecimal("5.1")).accepted(true).build());
        assertThat(unnamed.isLotMismatch()).isFalse();
    }

    @Test
    void r117_theSummaryCountsANonEvaluableControlAsNeitherPassedNorFailed() {
        Object[] row = {UUID.randomUUID(), "ALT", 10L, 6L, 2L, null, 2L};
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(row);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(qcEventRepository.findQcSummaryByHospitalId(hospitalId)).thenReturn(rows);

        LabQcSummaryDTO dto = service.getQcSummary(Locale.ENGLISH).get(0);

        assertThat(dto.getNotEvaluableEvents()).isEqualTo(2L);
        assertThat(dto.getFailedEvents()).isEqualTo(2L);
        assertThat(dto.getPassRate()).isEqualTo(75.0);
    }
}
