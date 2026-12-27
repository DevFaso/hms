package com.example.hms.service;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.LabOrderChannel;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabReflexRule;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Patient;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabReflexRuleRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.lab.LabResultEntryGuard;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The lab-order lifecycle as driven by results (B2), the auto-verification
 * switch (B5), the release authority (B10), the release tenancy guard (B11)
 * and reflex-order provenance (B12).
 */
@ExtendWith(MockitoExtension.class)
class LabResultServiceImplLifecycleTest {

    @Mock private com.example.hms.repository.LabSpecimenRepository labSpecimenRepository;

    @Mock private AuditEventLogService auditEventLogService;
    @Mock private LabResultRepository labResultRepository;
    @Mock private LabResultEntryGuard labResultEntryGuard;
    @Mock private LabOrderRepository labOrderRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private LabResultMapper labResultMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private AuthService authService;
    @Mock private UserRepository userRepository;
    @Mock private InstrumentOutboxService instrumentOutboxService;
    @Mock private LabReflexRuleRepository labReflexRuleRepository;
    @Mock private LabTestDefinitionRepository labTestDefinitionRepository;
    @Mock private CriticalValueNotificationService criticalValueNotificationService;
    @Mock private com.example.hms.service.lab.LabOrderRoutingNotifier routingNotifier;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private InBasketService inBasketService;
    @Mock private com.example.hms.service.lab.LabResultReleaseNotifier releaseNotifier;

    @Mock private com.example.hms.service.lab.LabOrderDuplicateCheck labOrderDuplicateCheck;
    /** R116-P2-02: a reflex order no longer indicated is cancelled through the order's cancel. */
    @Mock private LabOrderService labOrderService;

    /** r63 D2304: the QC release gate; a mock answers "not blocked". */
    @Mock private com.example.hms.service.LabQcReleaseGate qcReleaseGate;

    @InjectMocks
    private LabResultServiceImpl service;

    private UUID hospitalId;
    private UUID actorId;
    private Hospital hospital;
    private LabOrder order;
    private LabTestDefinition testDefinition;
    private UserRoleHospitalAssignment assignment;

    @org.junit.jupiter.api.AfterEach
    void clearHospitalContext() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    /**
     * Bind the tenancy context the filter chain would have built.
     *
     * <p>hasResolvableHospitalScope reads HospitalContextHolder first, so a
     * test that binds nothing proves nothing about it: it passes because the
     * holder is empty, not because the principal has no scope.
     */
    private void bindHospitalContext(java.util.UUID activeHospitalId) {
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .principalUserId(actorId)
                .activeHospitalId(activeHospitalId)
                .build());
    }

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        actorId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);

        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());

        testDefinition = new LabTestDefinition();
        testDefinition.setId(UUID.randomUUID());
        testDefinition.setName("Potassium");
        testDefinition.setTestCode("K");

        order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setHospital(hospital);
        order.setPatient(patient);
        order.setLabTestDefinition(testDefinition);
        // D107: a hand-entered result needs a specimen; the default order has one.
        order.setStatus(LabOrderStatus.RECEIVED);

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setHospital(hospital);
        // the caller's own: the ingest path refuses an assignment that is not
        com.example.hms.model.User actor = new com.example.hms.model.User();
        actor.setId(actorId);
        assignment.setUser(actor);
    }

    private LabResultRequestDTO entryRequest() {
        return LabResultRequestDTO.builder()
            .workflowVersion(0L)
            .labOrderId(order.getId())
            .assignmentId(assignment.getId())
            .patientId(order.getPatient().getId())
            .resultValue("4.1")
            .resultUnit("mmol/L")
            .resultDate(LocalDateTime.now())
            .build();
    }

    private LabResult resultOn(LabOrder labOrder, boolean released) {
        LabResult result = new LabResult();
        result.setId(UUID.randomUUID());
        result.setLabOrder(labOrder);
        // Lifecycle releases are performed by a colleague of the original author.
        UserRoleHospitalAssignment original = new UserRoleHospitalAssignment();
        original.setHospital(hospital);
        com.example.hms.model.User author = new com.example.hms.model.User();
        author.setId(UUID.randomUUID());
        original.setUser(author);
        result.setAssignment(original);
        result.setResultValue("4.1");
        result.setResultDate(LocalDateTime.now());
        result.setReleased(released);
        return result;
    }

    /**
     * The live role lookup the author check makes on an unscoped ingest call.
     *
     * <p>It asks the DATABASE for an active assignment rather than reading the
     * token, which is the whole point of running it on this path: a revoked
     * technician's token still carries the role, their assignment does not.
     */
    private void stubIngestAuthorAt(UUID authorityHospitalId) {
        when(roleValidator.hasRole(actorId, authorityHospitalId, "ROLE_LAB_SCIENTIST")).thenReturn(true);
    }

    /** Everything createLabResult needs from its collaborators, for a lab scientist at the order's hospital. */
    @Test
    void returnedResultMustBeCorrectedByItsAuthorBeforeASecondPersonReleasesIt() {
        stubEntryPath();
        allowCorrection();
        UUID reviewer = UUID.randomUUID();
        LabResult result = resultOn(order, false);
        result.setAssignment(assignment);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.isLabScientist(reviewer, hospitalId)).thenReturn(true);
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("4.8");
        assertThatThrownBy(() -> service.updateLabResult(result.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        assertThatThrownBy(() -> service.returnForCorrection(result.getId(), "Verify units", 0L))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        when(authService.getCurrentUserId()).thenReturn(reviewer);
        for (String reason : new String[] {null, "   ", "x".repeat(501)}) {
            assertThatThrownBy(() -> service.returnForCorrection(result.getId(), reason, 0L))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        }
        service.returnForCorrection(result.getId(), "  Verify units  ", 0L);
        verify(routingNotifier).notifyReturnedResult(hospitalId,
            com.example.hms.mapper.LabResultMapper.enteredByUserIdOf(result));
        assertThat(result.getReturnReason()).isEqualTo("Verify units");
        assertThatThrownBy(() -> service.deleteLabResult(result.getId(), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("lab.result.correctionPending");
        verify(labResultRepository, never()).deleteById(any());
        assertThatThrownBy(() -> service.releaseLabResult(result.getId(), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        assertThatThrownBy(() -> service.updateLabResult(result.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        service.updateLabResult(result.getId(), request, Locale.ENGLISH);
        assertThat(result.getResultValue()).isEqualTo("4.8");
        assertThat(result.getReturnReason()).isNull();
        assertThat(result.isReleased()).isFalse();
        when(authService.getCurrentUserId()).thenReturn(reviewer);
        // The two committed writes advance Hibernate's optimistic version twice.
        result.setWorkflowVersion(2L);
        var review = com.example.hms.payload.dto.LabResultReleaseRequestDTO.builder().workflowVersion(0L).build();
        assertThatThrownBy(() -> service.releaseLabResult(result.getId(), false, false, review, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        assertThat(result.isReleased()).isFalse();
        review.setWorkflowVersion(2L);
        service.releaseLabResult(result.getId(), false, false, review, Locale.ENGLISH);
        assertThat(result.isReleased()).isTrue();
        var events = org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService, times(2)).logEvent(events.capture());
        assertThat(events.getAllValues()).extracting(e -> e.getEventType().name())
            .containsExactly("LAB_RETURN_REASON", "LAB_RESULT_CORRECTED");
        assertThat(events.getAllValues().get(0).getDetails().toString()).contains("Verify units");
        assertThat(events.getValue().getDetails().toString()).contains("changedFields", "resultValue")
            .doesNotContain("oldValue", "newValue", "4.1", "4.8");
    }

    @Test
    void anotherHospitalCannotReturnAResult() {
        LabResult result = resultOn(order, false);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.returnForCorrection(result.getId(), "Verify units", 0L))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(result.getReturnReason()).isNull();
    }

    private void stubEntryPath() {
        // Entry reads the order unlocked and takes the write lock only for the
        // status decision (follow-up 2), so both finders are exercised.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        // the committed status the locked row is decided on
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        // the status is written by a compare-and-set statement, never through
        // the entity: the stub applies it so assertions still read the order
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.hasRole(actorId, hospitalId, "ROLE_LAB_SCIENTIST")).thenReturn(true);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        // lenient: an amendment (updateLabResult) builds no new entity
        org.mockito.Mockito.lenient().when(labResultMapper.toEntity(any(), any(), any()))
            .thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        // lenient: the out-of-range test overrides this with HIGH
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient()
            .when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());
    }

    // ── D49: a hand-entered result time must be possible ──────────────────

    @Test
    @DisplayName("QA D820 — an order voided as entered in error takes no new result, nothing saved")
    void aVoidedOrderTakesNoResult() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        bindHospitalContext(hospitalId);
        order.setStatus(com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);
        LabResultRequestDTO request = entryRequest();

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((BusinessException) e).getMessageKey())
                .isEqualTo("lab.order.enteredInError"));
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("D49 — a result timed before its order is refused, nothing saved")
    void aResultTimedBeforeItsOrderIsRefused() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        order.setOrderDatetime(LocalDateTime.now().minusMinutes(30));
        // The QA run: a browser four hours behind UTC sent its local wall clock.
        LabResultRequestDTO request = entryRequest();
        request.setResultDate(order.getOrderDatetime().minusHours(4));

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("D339 — a result timed one minute before its order is stored at the order time")
    void aResultInsideTheSkewIsMovedUpToTheOrderTime() {
        // QA D339: the QA script sent a result time one minute before the order;
        // the 5-minute skew tolerance stored it BEFORE the order.
        stubEntryPath();
        order.setOrderDatetime(LocalDateTime.now().minusSeconds(5));
        LabResultRequestDTO request = entryRequest();
        request.setResultDate(order.getOrderDatetime().minusSeconds(60));

        service.createLabResult(request, Locale.ENGLISH);

        org.assertj.core.api.Assertions.assertThat(request.getResultDate()).isEqualTo(order.getOrderDatetime());
    }

    @Test
    @DisplayName("D339 — a result timed well before its specimen was collected is refused")
    void aResultBeforeTheCollectionIsRefused() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        order.setOrderDatetime(LocalDateTime.now().minusHours(3));
        com.example.hms.model.LabSpecimen specimen = new com.example.hms.model.LabSpecimen();
        specimen.setCollectedAt(LocalDateTime.now().minusHours(1));
        when(labSpecimenRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(specimen));
        LabResultRequestDTO request = entryRequest();
        request.setResultDate(LocalDateTime.now().minusHours(2));

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("D49 — a result timed in the future is refused, nothing saved")
    void aResultTimedInTheFutureIsRefused() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        LabResultRequestDTO request = entryRequest();
        request.setResultDate(LocalDateTime.now().plusHours(4));

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    // ── D81: a correction is linked to the released result it replaces ────

    @Test
    @DisplayName("D81 — an entered correction names its target but does not withdraw it until released")
    void aCorrectionLinksToTheReleasedResult() {
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();
        LabResult released = resultOn(order, true);
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        LabResultRequestDTO request = entryRequest();
        request.setSupersedesResultId(released.getId());
        request.setCorrectionReason("Recontrôle sur un second automate");

        service.createLabResult(request, Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, atLeastOnce()).save(saved.capture());
        LabResult correction = saved.getAllValues().stream()
            .filter(r -> r != released).findFirst().orElseThrow();
        assertThat(correction.getSupersedesResultId()).isEqualTo(released.getId());
        assertThat(released.getSupersededByResultId()).isNull();
        // the released row keeps its value and its release
        assertThat(released.getResultValue()).isEqualTo("4.1");
        assertThat(released.isReleased()).isTrue();
    }

    @Test
    @DisplayName("QA D4143 — a correction says why: no reason, nothing saved; the reason is kept on the correction")
    void aCorrectionStatesItsReason() {
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();
        LabResult released = resultOn(order, true);
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        for (String blank : new String[] {null, "", "   "}) {
            LabResultRequestDTO silent = entryRequest();
            silent.setSupersedesResultId(released.getId());
            silent.setCorrectionReason(blank);
            assertThatThrownBy(() -> service.createLabResult(silent, Locale.ENGLISH))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(refused -> assertThat(((com.example.hms.exception.FieldBusinessException) refused).getField())
                    .isEqualTo("correctionReason"))
                .extracting("messageKey").isEqualTo("labresult.correction.reasonRequired");
        }
        verify(labResultRepository, never()).save(any(LabResult.class));

        LabResultRequestDTO request = entryRequest();
        request.setSupersedesResultId(released.getId());
        request.setCorrectionReason("  Erreur de dilution  ");
        service.createLabResult(request, Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues().stream().filter(r -> r != released).findFirst().orElseThrow()
            .getCorrectionReason()).isEqualTo("Erreur de dilution");
    }

    @Test
    @DisplayName("QA D4143 — a result that corrects nothing keeps no reason, whatever the client sent")
    void aPlainResultCarriesNoCorrectionReason() {
        stubEntryPath();
        LabResultRequestDTO request = entryRequest();
        request.setCorrectionReason("not a correction");

        service.createLabResult(request, Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(result -> assertThat(result.getCorrectionReason()).isNull());
    }

    @Test
    @DisplayName("D81 — an unreleased, already-superseded or other-order target is refused, nothing saved")
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void aCorrectionOfAnInvalidTargetIsRefused() {
        stubEntryPath();
        LabResult unreleased = resultOn(order, false);
        LabResult alreadyReplaced = resultOn(order, true);
        alreadyReplaced.setSupersededByResultId(UUID.randomUUID());
        when(labResultRepository.existsById(alreadyReplaced.getSupersededByResultId())).thenReturn(true);
        LabOrder otherOrder = new LabOrder();
        otherOrder.setId(UUID.randomUUID());
        LabResult elsewhere = resultOn(otherOrder, true);
        for (LabResult target : List.of(unreleased, alreadyReplaced, elsewhere)) {
            when(labResultRepository.findById(target.getId())).thenReturn(Optional.of(target));
            LabResultRequestDTO request = entryRequest();
            request.setSupersedesResultId(target.getId());
            assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
                .isInstanceOf(BusinessException.class);
        }
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    /** A pending correction of {@code target}, with the release path stubbed. */
    private LabResult stubReleasableCorrectionOf(LabResult target) {
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult correction = resultOn(order, false);
        correction.setSupersedesResultId(target.getId());
        when(labResultRepository.findById(correction.getId())).thenReturn(Optional.of(correction));
        when(labResultRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(target, correction));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(correction)).thenReturn(LabResultResponseDTO.builder().build());
        return correction;
    }

    @Test
    @DisplayName("D81 — releasing the correction is what marks the original superseded")
    void releasingTheCorrectionSupersedesTheOriginal() {
        LabResult released = resultOn(order, true);
        LabResult correction = stubReleasableCorrectionOf(released);

        service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

        assertThat(released.getSupersededByResultId()).isEqualTo(correction.getId());
        assertThat(released.getResultValue()).isEqualTo("4.1");
        var event = org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.LAB_AMENDMENT_APPLIED);
        assertThat(event.getValue().getResourceId()).isEqualTo(released.getId().toString());
        assertThat(event.getValue().getDetails()).isEqualTo(java.util.Map.of("resultId", correction.getId()));
        verify(labOrderRepository, atLeastOnce()).findWithLockById(order.getId());
    }

    @Test
    @DisplayName("QA D931 — releasing a correction closes the superseded result's open in-basket items")
    void releasingACorrectionClosesTheSupersededItems() {
        LabResult released = resultOn(order, true);
        LabResult correction = stubReleasableCorrectionOf(released);

        service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

        verify(inBasketService).removeOpenItemsForReference(released.getId(), "LAB_RESULT");
    }

    @Test
    @DisplayName("QA D931 — a released correction is filed as a correction, at least URGENT, naming old and new")
    void aReleasedCorrectionIsFiledAsACorrection() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        try {
            com.example.hms.model.User doctor = new com.example.hms.model.User();
            doctor.setId(UUID.randomUUID());
            com.example.hms.model.Staff orderingStaff = new com.example.hms.model.Staff();
            orderingStaff.setUser(doctor);
            order.setOrderingStaff(orderingStaff);
            LabResult released = resultOn(order, true);
            released.setResultValue("Positif");
            LabResult correction = stubReleasableCorrectionOf(released);
            correction.setResultValue("Négatif");
            when(labResultMapper.severityFlagOf(correction)).thenReturn("NORMAL");
            ArgumentCaptor<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> filed =
                ArgumentCaptor.forClass(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest.class);

            service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

            verify(inBasketService).createItemInNewTransaction(filed.capture());
            assertThat(filed.getValue().getPriority()).isEqualTo(com.example.hms.enums.InBasketPriority.URGENT);
            assertThat(filed.getValue().getTitle()).isEqualTo("Correction : Potassium");
            assertThat(filed.getValue().getBody()).isEqualTo("Ancienne valeur Positif, nouvelle valeur Négatif");
            verify(releaseNotifier).correctionReleased(correction, released);
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
        }
    }

    @Test
    @DisplayName("QA D931 — a correction that paged as critical is not announced a second time")
    void aCriticalCorrectionIsNotAnnouncedTwice() {
        LabResult released = resultOn(order, true);
        LabResult correction = stubReleasableCorrectionOf(released);
        org.mockito.Mockito.doAnswer(inv -> {
            correction.setCriticalNotifiedAt(LocalDateTime.now());
            return null;
        }).when(criticalValueNotificationService).notifyIfCritical(org.mockito.ArgumentMatchers.same(correction), any());

        service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

        verify(releaseNotifier, never()).correctionReleased(any(), any());
        verify(releaseNotifier).patientResultReleased(correction);
    }

    @Test
    @DisplayName("QA D938 — every release tells the patient")
    void aReleaseTellsThePatient() {
        LabResult released = resultOn(order, true);
        LabResult correction = stubReleasableCorrectionOf(released);

        service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

        verify(releaseNotifier).patientResultReleased(correction);
    }

    @Test
    @DisplayName("D81 — a second correction cannot be released over one already released")
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void aSecondCorrectionIsRefusedAtRelease() {
        LabResult released = resultOn(order, true);
        UUID firstCorrection = UUID.randomUUID();
        released.setSupersededByResultId(firstCorrection);
        when(labResultRepository.existsById(firstCorrection)).thenReturn(true);
        LabResult second = stubReleasableCorrectionOf(released);
        UUID secondId = second.getId();

        assertThatThrownBy(() -> service.releaseLabResult(secondId, true, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        assertThat(second.isReleased()).isFalse();
        assertThat(released.getSupersededByResultId()).isEqualTo(firstCorrection);
    }

    @Test
    @DisplayName("D81 — deleting a correction clears its link, and the original can be corrected again")
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void deletingACorrectionFreesTheOriginal() {
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();
        LabResult released = resultOn(order, true);
        LabResult stale = resultOn(order, false);
        stale.setSupersedesResultId(released.getId());
        released.setSupersededByResultId(stale.getId()); // a link written before this fix
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        when(labResultRepository.findById(stale.getId())).thenReturn(Optional.of(stale));

        service.deleteLabResult(stale.getId(), Locale.ENGLISH);

        assertThat(released.getSupersededByResultId()).isNull();
        verify(labResultRepository).deleteById(stale.getId());

        LabResultRequestDTO request = entryRequest();
        request.setSupersedesResultId(released.getId());
        request.setCorrectionReason("Recontrôle sur un second automate");
        service.createLabResult(request, Locale.ENGLISH);
    }

    @Test
    @DisplayName("D81 — a back-link to a correction that no longer exists does not block a new one")
    void aDanglingBackLinkIsFree() {
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();
        LabResult released = resultOn(order, true);
        released.setSupersededByResultId(UUID.randomUUID()); // deleted before this fix
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        LabResultRequestDTO request = entryRequest();
        request.setSupersedesResultId(released.getId());
        request.setCorrectionReason("Recontrôle sur un second automate");

        service.createLabResult(request, Locale.ENGLISH);

        verify(labResultRepository, atLeastOnce()).save(any(LabResult.class));
    }

    // ── QA D708: one result per single-test order ─────────────────────────

    @Test
    @DisplayName("D708 — a second plain result on an order that has one is refused, nothing saved")
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void aSecondResultOnTheSameOrderIsRefused() {
        order.setStatus(LabOrderStatus.RESULTED);
        stubEntryPath();
        LabResult first = resultOn(order, false);
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(first));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("D708 — a released first result is corrected, not doubled")
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void aSecondResultOverAReleasedOneIsRefusedWithoutACorrectionLink() {
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();
        LabResult released = resultOn(order, true);
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(released));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("D708 — a patient id that is not the order's patient is refused, not ignored")
    void aMismatchedPatientIdIsRefused() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        LabResultRequestDTO request = entryRequest();
        request.setPatientId(UUID.randomUUID());

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    // ── QA D709: the critical page goes out on release ────────────────────

    @Test
    @DisplayName("D709 — releasing a result runs the critical-value notification")
    void releaseRunsTheCriticalNotification() {
        LabResult released = resultOn(order, true);
        LabResult correction = stubReleasableCorrectionOf(released);

        service.releaseLabResult(correction.getId(), true, Locale.ENGLISH);

        assertThat(correction.isReleased()).isTrue();
        verify(criticalValueNotificationService).notifyIfCritical(org.mockito.ArgumentMatchers.same(correction), any());
    }

    // ── B2: results drive the order ────────────────────────────────────────

    @Test
    @DisplayName("B2 — entering a result moves the order to RESULTED")
    void enteringAResultMovesTheOrderToResulted() {
        stubEntryPath();

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        // written as a statement, never through the entity
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.RECEIVED, LabOrderStatus.RESULTED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        // the order is read unlocked; the write lock is taken only for the
        // status decision, so it is never held across the permission checks
        verify(labOrderRepository).findById(order.getId());
        verify(labOrderRepository).findWithLockById(order.getId());
    }

    @Test
    @DisplayName("B2 — a result entered on a COMPLETED order re-opens it to RESULTED")
    void enteringAResultReopensACompletedOrder() {
        // A correction or a late analyte after completion: the doctor must
        // see the order as having something new to review, and the release
        // path must run again for the new result.
        order.setStatus(LabOrderStatus.COMPLETED);
        stubEntryPath();

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.COMPLETED, LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B2 — a result entered on a VERIFIED order re-opens it to RESULTED")
    void enteringAResultReopensAVerifiedOrder() {
        // VERIFIED counts as terminal for encounter closure, and advance()
        // cannot move it forward to RESULTED, so without the re-open the new
        // result sat unreleased on an order treated as done.
        order.setStatus(LabOrderStatus.VERIFIED);
        stubEntryPath();

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.VERIFIED, LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B2 — completion locks the order row before counting released results")
    void completionLocksTheOrderRow() {
        // Under READ COMMITTED two concurrent releases of the last two results
        // each saw the other as unreleased; the write lock serialises them.
        // (The H2 IT cannot exercise the race; this pins that the lock is
        // requested on the release path.)
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult last = resultOn(order, false);
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(last));
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(labOrderRepository, labResultRepository);
        inOrder.verify(labOrderRepository).findWithLockById(order.getId());
        inOrder.verify(labResultRepository).findByLabOrder_Id(order.getId());
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.RESULTED, LabOrderStatus.COMPLETED);
    }

    @Test
    @DisplayName("B2 — releasing the last unreleased result completes the order")
    void releasingTheLastResultCompletesTheOrder() {
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult first = resultOn(order, true);
        LabResult last = resultOn(order, false);
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(first, last));
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        assertThat(last.isReleased()).isTrue();
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.COMPLETED);
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.RESULTED, LabOrderStatus.COMPLETED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
    }

    @Test
    @DisplayName("A pending culture keeps a released ordinary result on the worklist")
    void ordinaryReleaseWaitsForTheCultureReport() {
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult first = resultOn(order, true);
        LabResult last = resultOn(order, false);
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(first, last));
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());

        when(labResultRepository.countPendingCulturesForOrder(order.getId())).thenReturn(1L);
        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        assertThat(last.isReleased()).isTrue();
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        verify(labOrderRepository, never()).updateStatusFrom(
            order.getId(), LabOrderStatus.RESULTED, LabOrderStatus.COMPLETED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
    }

    @Test
    @DisplayName("QA D178 — a release files a RESULT item in the ordering clinician's in-basket, after commit")
    void releaseFilesTheResultInTheOrderingClinicianInBasket() {
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        com.example.hms.model.Staff orderingStaff = new com.example.hms.model.Staff();
        orderingStaff.setUser(doctor);
        order.setOrderingStaff(orderingStaff);
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult last = resultOn(order, false);
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any())).thenReturn(1);
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(last));
        when(labResultMapper.severityFlagOf(last)).thenReturn(LabResultMapper.FLAG_CRITICAL);
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> filed =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest.class);

        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        verify(inBasketService).createItemInNewTransaction(filed.capture());
        assertThat(filed.getValue().getRecipientUserId()).isEqualTo(doctor.getId());
        assertThat(filed.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(filed.getValue().getItemType()).isEqualTo(com.example.hms.enums.InBasketItemType.RESULT);
        assertThat(filed.getValue().getPriority()).isEqualTo(com.example.hms.enums.InBasketPriority.CRITICAL);
        assertThat(filed.getValue().getReferenceId()).isEqualTo(last.getId());
        assertThat(filed.getValue().getTitle()).isEqualTo("Potassium");
    }

    @Test
    @DisplayName("QA D286 — a released positive answer is filed URGENT, not NORMAL")
    void aReleasedPositiveAnswerIsFiledUrgent() {
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        com.example.hms.model.Staff orderingStaff = new com.example.hms.model.Staff();
        orderingStaff.setUser(doctor);
        order.setOrderingStaff(orderingStaff);
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult last = resultOn(order, false);
        last.setResultValue("Positif");
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any())).thenReturn(1);
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(last));
        when(labResultMapper.severityFlagOf(last)).thenReturn(LabResultMapper.FLAG_ABNORMAL);
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> filed =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest.class);

        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        verify(inBasketService).createItemInNewTransaction(filed.capture());
        assertThat(filed.getValue().getPriority()).isEqualTo(com.example.hms.enums.InBasketPriority.URGENT);
    }

    @Test
    @DisplayName("a preliminary the final has superseded no longer holds the order open")
    void aSupersededPreliminaryDoesNotBlockCompletion() {
        // What an analyzer leaves behind: two rows for one analyte, the
        // preliminary unreleased for ever because nobody releases a value the
        // bench has already replaced. Counted as outstanding work it would
        // hold the order open for ever.
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult preliminary = resultOn(order, false);
        // One draw reported twice: the pair shares its observation time, and
        // the write order — stated here rather than left to the clock — says
        // which message arrived second.
        LocalDateTime drawnAt = LocalDateTime.now().minusMinutes(10);
        preliminary.setTestCode("K");
        preliminary.setSourceSendingApplication("SYSMEX");
        preliminary.setObservationResultStatus("P");
        preliminary.setResultDate(drawnAt);
        preliminary.setCreatedAt(drawnAt);
        LabResult finalResult = resultOn(order, false);
        finalResult.setTestCode("K");
        finalResult.setSourceSendingApplication("SYSMEX");
        finalResult.setObservationResultStatus("F");
        finalResult.setResultDate(drawnAt);
        finalResult.setCreatedAt(drawnAt.plusMinutes(5));
        when(labResultRepository.findById(finalResult.getId())).thenReturn(Optional.of(finalResult));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId()))
            .thenReturn(List.of(preliminary, finalResult));
        when(labResultMapper.toResponseDTO(finalResult)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(finalResult.getId(), true, Locale.ENGLISH);

        assertThat(finalResult.isReleased()).isTrue();
        assertThat(preliminary.isReleased()).as("the record is untouched — only the reading changes").isFalse();
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.COMPLETED);
    }

    @Test
    @DisplayName("a pending result for a DIFFERENT analyte still holds the order open")
    void aPendingSiblingAnalyteStillBlocksCompletion() {
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult pendingOtherAnalyte = resultOn(order, false);
        pendingOtherAnalyte.setTestCode("NA");
        pendingOtherAnalyte.setSourceSendingApplication("SYSMEX");
        pendingOtherAnalyte.setObservationResultStatus("P");
        pendingOtherAnalyte.setActorType(com.example.hms.enums.ActorType.SYSTEM);
        LabResult finalResult = resultOn(order, false);
        finalResult.setTestCode("K");
        finalResult.setSourceSendingApplication("SYSMEX");
        finalResult.setObservationResultStatus("F");
        when(labResultRepository.findById(finalResult.getId())).thenReturn(Optional.of(finalResult));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labResultRepository.findByLabOrder_Id(order.getId()))
            .thenReturn(List.of(pendingOtherAnalyte, finalResult));
        when(labResultMapper.toResponseDTO(finalResult)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(finalResult.getId(), true, Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B2 — one unreleased result of a panel keeps the order open")
    void anUnreleasedSiblingKeepsTheOrderOpen() {
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult released = resultOn(order, false);
        LabResult pending = resultOn(order, false);
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(released, pending));
        when(labResultMapper.toResponseDTO(released)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(released.getId(), true, Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
    }

    // ── B5: auto-verification is opt-in ────────────────────────────────────

    // ── Review of #903: the D286 / D288 rules are wired on every write path ──

    @Test
    @DisplayName("QA D286 — a hand-entered positive answer is stored ABNORMAL")
    void aPositiveAnswerIsStoredAbnormalOnEntry() {
        stubEntryPath();
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> {
            LabResult entered = resultOn(inv.getArgument(1), false);
            entered.setResultValue(((LabResultRequestDTO) inv.getArgument(0)).getResultValue());
            return entered;
        });
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("Positif");

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        service.createLabResult(request, Locale.ENGLISH);

        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getAbnormalFlag()).isEqualTo(com.example.hms.enums.AbnormalFlag.ABNORMAL);
    }

    @Test
    @DisplayName("QA D288 — a numeric test refuses text on entry and on amendment")
    void aNumericTestRefusesTextOnEntryAndAmendment() {
        when(authService.getCurrentUserId()).thenReturn(actorId);
        // the refusal comes before the author, assignment and save steps
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        testDefinition.setReferenceRanges(new java.util.ArrayList<>(List.of(
            com.example.hms.model.LabTestReferenceRange.builder().minValue(3.5).maxValue(5.0).build())));
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("abc");

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "lab.result.value.notNumeric");

        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        existing.setReturnReason("Check the value");
        allowCorrection();
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        assertThatThrownBy(() -> service.updateLabResult(existing.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "lab.result.value.notNumeric");
        verify(labResultRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D286 — amending a value to a positive answer flags it ABNORMAL")
    void amendingToAPositiveAnswerFlagsItAbnormal() {
        stubEntryPath();
        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        existing.setReturnReason("Check the value");
        allowCorrection();
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("Positif");

        service.updateLabResult(existing.getId(), request, Locale.ENGLISH);

        assertThat(existing.getAbnormalFlag()).isEqualTo(com.example.hms.enums.AbnormalFlag.ABNORMAL);
    }

    @Test
    @DisplayName("QA D640 — a decimal comma typed on entry is saved with a decimal point")
    void aDecimalCommaIsSavedAsAPointOnEntry() {
        stubEntryPath();
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> {
            LabResult entered = resultOn(inv.getArgument(1), false);
            entered.setResultValue(((LabResultRequestDTO) inv.getArgument(0)).getResultValue());
            return entered;
        });
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("7,9");

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        service.createLabResult(request, Locale.ENGLISH);

        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getResultValue()).isEqualTo("7.9");
    }

    @Test
    @DisplayName("QA D640 — a decimal comma typed on amendment is saved with a decimal point")
    void aDecimalCommaIsSavedAsAPointOnAmendment() {
        stubEntryPath();
        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        existing.setReturnReason("Check the value");
        allowCorrection();
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("7,9");

        service.updateLabResult(existing.getId(), request, Locale.ENGLISH);

        assertThat(existing.getResultValue()).isEqualTo("7.9");
    }

    @Test
    @DisplayName("B5 — a normal result is NOT released on entry unless auto-verification is switched on")
    void normalResultStaysUnreleasedByDefault() {
        stubEntryPath();

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        service.createLabResult(entryRequest(), Locale.ENGLISH);

        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).isFalse();
        assertThat(saved.getValue().getReleasedByDisplay()).isNull();
        // and the order therefore stays RESULTED, not COMPLETED
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B5 — with the switch on, a normal result is auto-released and a single-result order completes")
    void autoVerificationReleasesNormalResultsWhenEnabled() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        // QA D708: the first read (before the insert) finds no result yet;
        // the completion check afterwards sees the auto-released one.
        when(labResultRepository.findByLabOrder_Id(order.getId()))
            .thenReturn(List.of())
            .thenAnswer(inv -> List.of(resultOn(order, true)));

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).anyMatch(r -> r.isReleased() && "Autoverification".equals(r.getReleasedByDisplay()));
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.COMPLETED);
        // QA D938: an auto-verified release tells the patient like any other.
        verify(releaseNotifier).patientResultReleased(any(LabResult.class));
        // S1753-6: and leaves one release row, at the laboratory's hospital, naming no releaser and no value.
        ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.LAB_RESULT_RELEASED);
        assertThat(event.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(event.getValue().getUserId()).isNull();
        assertThat(event.getValue().getUserName()).as("a name would be looked up among the accounts").isNull();
        assertThat(event.getValue().getPatientId()).isEqualTo(order.getPatient().getId());
        assertThat(event.getValue().getEventDescription()).doesNotContain("4.1");
    }

    @Test
    @DisplayName("S1753-6: the auto-verified release row waits for the commit; rolled back, it is never written")
    void autoVerifiedReleaseIsAuditedAfterCommitOnly() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.createLabResult(entryRequest(), Locale.ENGLISH);
            verify(auditEventLogService, never()).logEvent(any());

            List.copyOf(org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations())
                .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(
                e -> e.getEventType() == com.example.hms.enums.AuditEventType.LAB_RESULT_RELEASED));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("B5 — even switched on, a manual result outside the reference range is not auto-released, and the critical notification still fires")
    void autoVerificationSkipsAnOutOfRangeManualResult() {
        // The REST path never sets abnormalFlag, so the flag alone said
        // "normal" for a potassium of 50: the mapper's reference-range
        // severity is the only signal a manually entered result carries.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("HIGH").build());

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).isFalse();
        assertThat(saved.getValue().getAbnormalFlag()).isNull();
        // the alert is raised in this transaction, with the severity computed once
        verify(criticalValueNotificationService).notifyIfCritical(saved.getValue(), "HIGH");
        // not released, so no completion pass: the only locked load is the entry one
        verify(labOrderRepository, times(1)).findWithLockById(order.getId());
    }

    @Test
    @DisplayName("B5 — even switched on, an abnormal result is never auto-released")
    void autoVerificationSkipsAbnormalResults() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> {
            LabResult r = resultOn(inv.getArgument(1), false);
            r.setAbnormalFlag(AbnormalFlag.CRITICAL);
            return r;
        });

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).isFalse();
    }

    /**
     * QA D6100 (r94): a hand-entered value no configured range can grade (its
     * unit matches none and converts to none) used to be stored ungraded and
     * held; it is now refused at entry, naming the unit to type, so it can
     * never sit on the bench with no abnormal flag and no critical alert. (A
     * value that arrives by HL7 is still recorded, held and flagged.)
     */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    @DisplayName("D6100 - a hand-entered value no range can grade is refused, naming the unit to type")
    void aHandEnteredValueNoRangeCanGradeIsRefused() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.isUngradedForUnitMismatch(any(LabResult.class))).thenReturn(true);
        when(labResultMapper.gradableUnitsOf(any(LabResult.class))).thenReturn(List.of("g/L"));

        assertThatThrownBy(() -> service.createLabResult(entryRequest(), Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("resultUnit");
                assertThat(e.getMessageKey()).isEqualTo(LabResultServiceImpl.UNIT_NOT_GRADABLE_KEY);
            });
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    /** QA D1394: the analyser's or anyone's NORMAL aside, a value no bound settled is not auto-released. */
    @Test
    @DisplayName("D1394 - auto-verification skips a value whose comparator settles no grade")
    void autoVerificationSkipsAValueThatSettlesNoGrade() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder()
                .severityFlag(LabResultMapper.FLAG_UNSPECIFIED).gradeUnknown(true).build());
        when(labResultMapper.isGradeUnknown(any(LabResult.class))).thenReturn(true);

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).isFalse();
    }

    @Test
    @DisplayName("D31 - even switched on, a result nothing graded (no range, no flag) is not auto-released")
    void autoVerificationSkipsAnUngradedResult() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag(LabResultMapper.FLAG_UNSPECIFIED).build());

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).isFalse();
    }

    // ── B10: release belongs to the laboratory ─────────────────────────────

    @Test
    @DisplayName("B8 — a super-admin may enter a result, as the edge matcher promises")
    void superAdminMayEnterAResult() {
        // SecurityConfig admits ROLE_SUPER_ADMIN to POST /lab-results, but
        // validateLabResultAuthor had no bypass, so a super-admin with no
        // per-hospital assignment got a 400 from their own endpoint.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        // A null scope is unscoped only for the verified super-admin flag.
        org.mockito.Mockito.lenient().when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(true);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        verify(labResultRepository).save(any(LabResult.class));
        // the per-hospital role checks are never consulted for a super-admin
        verify(roleValidator, never()).isSigningPhysician(any(), any());
    }

    @Test
    @DisplayName("re-releasing an already-released result completes an order a previous path left behind")
    void reReleasingRepairsAStrandedOrder() {
        // MLLP inbound releases results without touching the order, and
        // results released before this lifecycle existed left theirs at
        // RESULTED. The early return meant nothing could ever repair them.
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult alreadyReleased = resultOn(order, true);
        when(labResultRepository.findById(alreadyReleased.getId())).thenReturn(Optional.of(alreadyReleased));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(alreadyReleased));
        when(labResultMapper.toResponseDTO(alreadyReleased)).thenReturn(LabResultResponseDTO.builder().build());

        // Review of #1758: the audit writer failing after the commit is not the reader's error.
        when(auditEventLogService.logEvent(any())).thenThrow(new IllegalStateException("audit down"));

        service.releaseLabResult(alreadyReleased.getId(), true, Locale.ENGLISH);

        // S1753-6: the repair is recorded as the order's completion, never as a second release.
        ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.LAB_ORDER_UPDATED);
        assertThat(event.getValue().getEntityType()).isEqualTo("LAB_ORDER");
        assertThat(event.getValue().getResourceId()).isEqualTo(order.getId().toString());
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.COMPLETED);
        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.RESULTED, LabOrderStatus.COMPLETED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        // the result itself is untouched: its original release stands
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("a cancellation committed during the release wins over completion")
    void aConcurrentCancellationIsNotOverwritten() {
        // The locking finder returns the instance this persistence context
        // already holds, so its status can predate the lock. The committed
        // status is read under the lock: completing over somebody's
        // cancellation would erase their decision.
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult last = resultOn(order, false);
        when(labResultRepository.findById(last.getId())).thenReturn(Optional.of(last));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.CANCELLED);
        when(labResultMapper.toResponseDTO(last)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(last.getId(), true, Locale.ENGLISH);

        assertThat(last.isReleased()).isTrue();
        // the instance is never mutated — the committed CANCELLED is what
        // decided, and nothing was written over it
        verify(labOrderRepository, never()).updateStatusFrom(any(), any(), any());
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        verify(labResultRepository, never()).findByLabOrder_Id(order.getId());
    }

    @Test
    @DisplayName("B10 — a doctor assigned at the hospital cannot release")
    void doctorCannotRelease() {
        LabResult result = resultOn(order, false);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(false);
        when(roleValidator.isLabManager(actorId, hospitalId)).thenReturn(false);
        when(roleValidator.hasRole(actorId, hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(false);
        // The old gate consulted these; they must no longer be enough.
        org.mockito.Mockito.lenient().when(roleValidator.isSigningPhysician(actorId, hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.isNurse(actorId, hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.isHospitalAdmin(actorId, hospitalId)).thenReturn(true);

        UUID resultId = result.getId();
        assertThatThrownBy(() -> service.releaseLabResult(resultId, true, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        assertThat(result.isReleased()).isFalse();
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("B10 — a lab director at the hospital releases")
    void labDirectorReleases() {
        LabResult result = resultOn(order, false);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.isLabScientist(actorId, hospitalId)).thenReturn(false);
        when(roleValidator.isLabManager(actorId, hospitalId)).thenReturn(false);
        when(roleValidator.hasRole(actorId, hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(true);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(LabResultResponseDTO.builder().build());

        service.releaseLabResult(result.getId(), true, Locale.ENGLISH);

        assertThat(result.isReleased()).isTrue();
        assertThat(result.getReleasedByUserId()).isEqualTo(actorId);
    }

    // ── B11: release and entry are tenant-scoped like every other path ─────

    @Test
    @DisplayName("B11 — releasing another hospital's result reads as 404, before any role check")
    void releaseFromAnotherHospitalReadsAsNotFound() {
        LabResult result = resultOn(order, false);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        UUID resultId = result.getId();
        assertThatThrownBy(() -> service.releaseLabResult(resultId, true, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(result.isReleased()).isFalse();
        verify(authService, never()).hasRole(any());
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("B11 — a super-admin pinned to another hospital is scoped too")
    void pinnedSuperAdminIsScopedOnRelease() {
        LabResult result = resultOn(order, false);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        // requireActiveHospitalId honours an explicit X-Hospital-Id for a
        // super-admin: that pin is a foreign hospital here.
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        org.mockito.Mockito.lenient().when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(true);

        UUID resultId = result.getId();
        assertThatThrownBy(() -> service.releaseLabResult(resultId, true, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("the HL7 ingest entry point skips the hospital comparison; the ordinary one never does")
    void onlyTheIngestEntryPointIsExemptFromTheHospitalCheck() {
        // Hl7InboundController posts ORU results with no X-Hospital-Id under
        // an interface account, and requireActiveHospitalId() THROWS when
        // nothing resolves — so ingestion needs the exemption. It is named
        // (createIngestedLabResult), not inferred from "no scope resolves",
        // which also covered any staff user with two assignments and no
        // header.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        // an interface principal: a context IS bound (the filter chain always
        // binds one) but it carries no hospital, and there is no assignment
        // and no super-admin claim behind it — AND the operator has turned the
        // exemption on, which it is not by default
        bindHospitalContext(null);
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());

        stubIngestAuthorAt(hospitalId);
        service.createIngestedLabResult(entryRequest(), hospitalId, Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
        // the throwing resolver is never reached on the ingest path
        verify(roleValidator, never()).requireActiveHospitalId();
        // but the author check IS made, at the hospital the allowlist named.
        // It was skipped here once, on the premise that an interface account
        // holds no role anywhere; so does a technician offboarded this morning
        // whose token has not expired.
        verify(roleValidator, atLeastOnce()).hasRole(actorId, hospitalId, "ROLE_LAB_SCIENTIST");
    }

    @Test
    @DisplayName("a lab user WITH a hospital scope is checked even on the ingest endpoint")
    void aScopedHumanIsCheckedOnTheIngestPathToo() {
        // /lab/hl7/adapter/inbound is open to LAB_TECHNICIAN, LAB_SCIENTIST,
        // LAB_MANAGER and HOSPITAL_ADMIN humans. Exempting the endpoint let a
        // multi-hospital lab user write into another tenant's order through
        // it; the exemption is for a principal with no scope at all.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        // JwtTokenProvider.buildHospitalContext fills activeHospitalId from the
        // primary/permitted-hospital claims even with no X-Hospital-Id, so a
        // human on this endpoint resolves a scope and must be checked. That is
        // also why the exemption is nearly dead code and why the real fix is
        // fix/hl7-inbound-tenancy.
        bindHospitalContext(UUID.randomUUID());
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        // past the gate on the caller (their own live assignment), so this
        // still fails on the acting-hospital check
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("an ordinary caller whose hospital scope does not resolve is refused, not exempted")
    void anUnscopedInteractiveCallerIsStillChecked() {
        // The hole the "no resolvable scope" exemption left: a staff user with
        // two active assignments and no X-Hospital-Id took the same branch the
        // HL7 interface account did, and skipped the tenancy comparison.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId())
            .thenThrow(new BusinessException("Hospital context required."));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("the re-open is written as a statement, so a stale snapshot cannot swallow it")
    void theReopenIsWrittenEvenWhenItMatchesTheSnapshot() {
        // The race this closes: the order is loaded UNLOCKED (snapshot
        // RESULTED, from before a concurrent release), the release commits
        // COMPLETED, we take the lock and read COMPLETED, and the target is
        // RESULTED again. Writing that through the entity is a no-op — the
        // dirty check compares against the snapshot, sees RESULTED == RESULTED
        // and flushes nothing — so the re-open vanished and the amendment
        // never reached the doctor's queue. The compare-and-set statement
        // cannot be swallowed that way.
        order.setStatus(LabOrderStatus.RESULTED);          // the stale snapshot
        stubEntryPath();
        when(labOrderRepository.findStatusById(order.getId()))
            .thenReturn(LabOrderStatus.COMPLETED);          // what is actually committed

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        verify(labOrderRepository).updateStatusFrom(
            order.getId(), LabOrderStatus.COMPLETED, LabOrderStatus.RESULTED);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
    }

    @Test
    @DisplayName("a status another transaction moved under us is left alone")
    void aLostCompareAndSetLeavesTheStatusAlone() {
        // The compare-and-set is guarded by the status read under the lock: if
        // it matches nothing, somebody else moved the row and this insert does
        // not overwrite their decision.
        stubEntryPath();
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RECEIVED);
        when(labOrderRepository.updateStatusFrom(
            order.getId(), LabOrderStatus.RECEIVED, LabOrderStatus.RESULTED)).thenReturn(0);
        // set last: stubbing the compare-and-set above invokes the mock, and
        // the shared answer would otherwise move the order while arranging it
        order.setStatus(LabOrderStatus.RECEIVED);

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RECEIVED);
    }

    @Test
    @DisplayName("the order row is locked before the result is recorded")
    void theOrderIsLockedBeforeTheResultIsRecorded() {
        // The lock serialises two entries on one order, so it has to be held
        // before anything is written — the status decision below reads the
        // committed value under it.
        stubEntryPath();

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(labOrderRepository, labResultRepository);
        inOrder.verify(labOrderRepository).findWithLockById(order.getId());
        inOrder.verify(labResultRepository).save(any(LabResult.class));
        inOrder.verify(labOrderRepository).updateStatusFrom(order.getId(), LabOrderStatus.RECEIVED,
            LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("an ingest caller whose sender resolved to nobody is refused as a missing order")
    void anIngestCallerWithNoResolvedSenderIsRefused() {
        // What replaced the exemption flag. The adapter resolves the message's
        // sending pair against the MLLP allowlist and passes the hospital that
        // entry points at; a null one means the sender identified itself as
        // nobody we know. It must be refused, and refused as a missing order —
        // a distinguishable "unknown sender" would let a caller walk order ids
        // with a pair it knows is unlisted and learn which ids exist.
        bindHospitalContext(null);

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createIngestedLabResult(request, null, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
        // and it never got as far as asking who the caller is, or the order
        verify(authService, never()).getCurrentUserId();
        verify(labOrderRepository, never()).findById(any());
    }

    @Test
    @DisplayName("an allowlisted sender cannot post against an order its hospital does not handle")
    void anAllowlistedSenderCannotReachAnotherHospitalsOrder() {
        // THE hole this change closes. The order id arrives in a request
        // header the caller chooses, and the roles on the endpoint say only
        // that the caller may ingest results somewhere. Without this, an
        // analyzer allowlisted at one hospital — or a lab user posting under
        // its credentials — could attach a result to any order id it could
        // name, at any tenant.
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        bindHospitalContext(null);
        UUID someOtherHospital = UUID.randomUUID();
        // a caller in good standing at the sender's hospital, on their own
        // assignment there - so the refusal is the order's, not the caller's
        Hospital other = new Hospital();
        other.setId(someOtherHospital);
        assignment.setHospital(other);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        stubIngestAuthorAt(someOtherHospital);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createIngestedLabResult(request, someOtherHospital, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("the performing laboratory's own sender reaches the order it performs")
    void thePerformingLaboratorysSenderReachesTheOrder() {
        // B1 gave a lab order two hospitals that handle it: the one that
        // ordered it and the laboratory performing it. The ingest boundary has
        // to use that same predicate, or the analyzer at the performing
        // laboratory — the machine this endpoint exists for — is refused the
        // order it is running.
        UUID performingHospitalId = UUID.randomUUID();
        Hospital performing = new Hospital();
        performing.setId(performingHospitalId);
        order.setPerformingHospital(performing);
        assignment.setHospital(performing);

        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        bindHospitalContext(null);
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());

        stubIngestAuthorAt(performingHospitalId);
        service.createIngestedLabResult(entryRequest(), performingHospitalId, Locale.ENGLISH);

        verify(labResultRepository).save(any(LabResult.class));
    }

    @Test
    @DisplayName("a lab role in an unexpired token is not enough: the author check asks the database")
    void anOffboardedTechniciansTokenCannotIngest() {
        // The hole the first round of this PR opened and this one closes.
        // Roles are baked into the token at login, so a technician offboarded
        // this morning still presents ROLE_LAB_TECHNICIAN and still passes the
        // endpoint's @PreAuthorize; their assignments are revoked, so no
        // hospital scope resolves and they look exactly like an interface
        // account. The sending pair is plaintext they type into the body, so
        // the allowlist cannot tell them apart either. What can is this check,
        // which asks the database for an ACTIVE assignment - and it is now run
        // on this path rather than skipped.
        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        // every live-role lookup answers false: no active assignment anywhere

        LabResultRequestDTO request = entryRequest();
        // refused as a missing order, before the order is read: a 400 here
        // told an order id the sender's hospital handles from one it does not
        assertThatThrownBy(() -> service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(t -> ((ResourceNotFoundException) t).getMessageKey())
            .isEqualTo("laborder.notfound");
        verify(labResultRepository, never()).save(any(LabResult.class));
        verify(labOrderRepository, never()).findById(any());
    }

    @Test
    @DisplayName("a revoked assignment cannot be named as the author of an ingested result")
    void aDeactivatedAssignmentCannotBeBorrowedOnTheIngestPath() {
        // The assignment lookup on this path is a bare findById, so without
        // this a caller could name a deactivated staff member and have them
        // recorded as the author of the result, in the chart and in the
        // response.
        assignment.setActive(false);
        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        stubIngestAuthorAt(hospitalId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("an ingest caller cannot attribute a result to another tenant's assignment")
    void ingestCannotBorrowAnotherTenantsAssignment() {
        // The exemption leaves no acting hospital, so the acting-hospital
        // comparison waves anything through; the order is the anchor instead,
        // or a staff member of another tenant ends up named as the author of
        // this result and returned in the response.
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        UserRoleHospitalAssignment foreign = new UserRoleHospitalAssignment();
        foreign.setId(UUID.randomUUID());
        foreign.setHospital(elsewhere);
        foreign.setUser(assignment.getUser());

        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        // past the author check, so this test still fails on the assignment
        stubIngestAuthorAt(hospitalId);

        LabResultRequestDTO request = entryRequest();
        request.setAssignmentId(foreign.getId());
        assertThatThrownBy(() -> service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    // ── The ingest gate on the caller: no existence oracle ───────────────

    /** What the ingest call refused with; it must be the missing-order 404. */
    private ResourceNotFoundException ingestRefusal(LabResultRequestDTO request, UUID senderHospitalId) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.createIngestedLabResult(request, senderHospitalId, Locale.ENGLISH));
        assertThat(thrown).isInstanceOf(ResourceNotFoundException.class);
        return (ResourceNotFoundException) thrown;
    }

    @Test
    @DisplayName("an unscoped caller quoting another hospital's sender cannot tell an existing order from a missing one")
    void anUnscopedCallerCannotProbeOrderIds() {
        // The residual oracle: a lab-role token with no active assignment,
        // quoting the allowlisted MSH pair of a hospital it does not work at.
        // The author check ran after the order was read and only for orders
        // that hospital handles, so an existing id answered 400 ("no lab or
        // clinical role") and any other id 404. Now both are the same 404,
        // decided before the order is read.
        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(order.getId()))
            .thenReturn(Optional.of(order));
        UUID missingOrderId = UUID.randomUUID();
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(missingOrderId))
            .thenReturn(Optional.empty());

        LabResultRequestDTO existing = entryRequest();
        LabResultRequestDTO missing = entryRequest();
        missing.setLabOrderId(missingOrderId);
        ResourceNotFoundException forExisting = ingestRefusal(existing, hospitalId);
        ResourceNotFoundException forMissing = ingestRefusal(missing, hospitalId);

        assertThat(forExisting.getMessageKey()).isEqualTo("laborder.notfound");
        assertThat(forMissing.getMessageKey()).isEqualTo(forExisting.getMessageKey());
        assertThat(forMissing.getMessage()).isEqualTo(forExisting.getMessage());
        verify(labOrderRepository, never()).findById(any());
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("an X-Assignment-Id that is not the caller's own is the same missing-order 404")
    void aColleaguesAssignmentIsRefusedAsAMissingOrder() {
        // The assignment check on this path asked only that the assignment's
        // hospital handle the order, so an author at the sender could put a
        // colleague's name on the result. It must be the caller's own, and
        // refusing it must reveal nothing the missing order would not.
        UserRoleHospitalAssignment colleagues = colleaguesAssignmentAt(hospital);

        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        stubIngestAuthorAt(hospitalId);
        when(assignmentRepository.findById(colleagues.getId())).thenReturn(Optional.of(colleagues));
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(order.getId()))
            .thenReturn(Optional.of(order));

        LabResultRequestDTO request = entryRequest();
        request.setAssignmentId(colleagues.getId());

        assertThat(ingestRefusal(request, hospitalId).getMessageKey()).isEqualTo("laborder.notfound");
        verify(labOrderRepository, never()).findById(any());
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("a scoped caller's X-Assignment-Id must be their own too")
    void aScopedCallerCannotNameAColleaguesAssignment() {
        UserRoleHospitalAssignment colleagues = colleaguesAssignmentAt(hospital);

        bindHospitalContext(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(colleagues.getId())).thenReturn(Optional.of(colleagues));
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        LabResultRequestDTO request = entryRequest();
        request.setAssignmentId(colleagues.getId());

        assertThat(ingestRefusal(request, hospitalId).getMessageKey()).isEqualTo("laborder.notfound");
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("the caller's own assignment at another hospital is the same missing-order 404")
    void anOwnAssignmentAtAnotherHospitalIsRefusedAsAMissingOrder() {
        // The assignment must be at the hospital the message names, not merely
        // at one that handles the order (B1 gives an order two).
        UUID performingHospitalId = UUID.randomUUID();
        Hospital performing = new Hospital();
        performing.setId(performingHospitalId);
        order.setPerformingHospital(performing);

        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        stubIngestAuthorAt(performingHospitalId);
        // the caller's own, live, but at the ordering hospital
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(order.getId()))
            .thenReturn(Optional.of(order));

        assertThat(ingestRefusal(entryRequest(), performingHospitalId).getMessageKey())
            .isEqualTo("laborder.notfound");
        verify(labOrderRepository, never()).findById(any());
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("the caller's own live assignment is not enough without a lab or clinical role there")
    void anAssignmentWithoutAnAuthorRoleIsRefusedAsAMissingOrder() {
        // A receptionist's assignment at the sender's hospital is live and
        // their own, but it is not a role that may record a result; the
        // refusal is the missing-order 404, before the order is read.
        bindHospitalContext(null);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(labOrderRepository.findById(order.getId()))
            .thenReturn(Optional.of(order));
        // every live-role lookup answers false

        assertThat(ingestRefusal(entryRequest(), hospitalId).getMessageKey()).isEqualTo("laborder.notfound");
        verify(labOrderRepository, never()).findById(any());
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("a scoped lab user at the sender's hospital, on their own assignment, still records the result")
    void aScopedLabUserAtTheSenderStillIngests() {
        stubEntryPath();
        bindHospitalContext(hospitalId);

        service.createIngestedLabResult(entryRequest(), hospitalId, Locale.ENGLISH);

        verify(labResultRepository).save(any(LabResult.class));
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
    }

    /**
     * QA D6100 review: the hand-entry refusal must never reach a machine message.
     * An analyser result in a unit no range grades is stored (it cannot be sent
     * back, and losing it could lose a critical value), never auto-released, and
     * waits for the validator with the unit-mismatch flag.
     */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    @DisplayName("D6100 - an ingested value no range can grade is stored and held, never refused")
    void anIngestedValueNoRangeCanGradeIsStoredAndHeld() {
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        stubEntryPath();
        bindHospitalContext(hospitalId);
        when(labResultMapper.isUngradedForUnitMismatch(any(LabResult.class))).thenReturn(true);
        when(labResultMapper.gradableUnitsOf(any(LabResult.class))).thenReturn(List.of("g/L"));

        service.createIngestedLabResult(entryRequest(), hospitalId, Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().isReleased()).as("held for the validator").isFalse();
        verify(labResultMapper, never()).gradableUnitsOf(any(LabResult.class));
    }

    @Test
    @DisplayName("a scoped user at the ordering hospital still posts the performing laboratory's message")
    void aScopedCallerAtTheOrderingHospitalStillPostsThePerformingLabsMessage() {
        // B1: the order is handled by A (ordering) and B (performing). A user
        // acting at A, on their own assignment at A, posting B's analyzer
        // pair, reaches it through the acting-hospital rule as before; the
        // sender-hospital standing is asked only of an unscoped caller.
        UUID performingHospitalId = UUID.randomUUID();
        Hospital performing = new Hospital();
        performing.setId(performingHospitalId);
        order.setPerformingHospital(performing);
        stubEntryPath();
        bindHospitalContext(hospitalId);

        service.createIngestedLabResult(entryRequest(), performingHospitalId, Locale.ENGLISH);

        verify(labResultRepository).save(any(LabResult.class));
    }

    /** A live assignment at {@code at} held by somebody other than the caller. */
    private UserRoleHospitalAssignment colleaguesAssignmentAt(Hospital at) {
        UserRoleHospitalAssignment colleagues = new UserRoleHospitalAssignment();
        colleagues.setId(UUID.randomUUID());
        colleagues.setHospital(at);
        com.example.hms.model.User colleague = new com.example.hms.model.User();
        colleague.setId(UUID.randomUUID());
        colleagues.setUser(colleague);
        return colleagues;
    }

    @Test
    @DisplayName("a replay can only match a message recorded against the SAME order")
    void theReplayLookupIsScopedToTheOrder() {
        // The three message values come off the request body on this path, so
        // an unscoped lookup let a caller write an MSH copying another
        // hospital's analyzer, facility and control id, match that hospital's
        // row, and be handed it back in full — patient name and result value
        // included. The order id is what makes that impossible.
        LabResultRequestDTO request = entryRequest();
        request.setSourceSendingApplication("SOMEONE-ELSES-ANALYZER");
        request.setSourceSendingFacility("HOSPITAL-B");
        request.setSourceMessageControlId("MSG-B-1");

        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        bindHospitalContext(null);
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());

        stubIngestAuthorAt(hospitalId);
        service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH);

        // the lookup asked about THIS order, and the unscoped finder is never
        // reached from here at all
        verify(labResultRepository)
            .findFirstByLabOrder_IdAndSourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                order.getId(), "SOMEONE-ELSES-ANALYZER", "HOSPITAL-B", "MSG-B-1");
        verify(labResultRepository, never())
            .findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                any(), any(), any());
    }

    @Test
    @DisplayName("a retransmitted ORU is recognised by its control id and not recorded twice")
    void aRetransmittedOruIsNotRecordedTwice() {
        // The HL7 adapter is the one caller that genuinely retries, and a
        // retransmission reuses MSH-3, MSH-4 and MSH-10. Without this guard it
        // doubled the result, the critical alert, the SMS and the outbound
        // message — the interactive path stays dedup-free, which is a
        // different problem with a different answer.
        LabResultRequestDTO request = entryRequest();
        request.setSourceSendingApplication("ANALYZER");
        request.setSourceSendingFacility("LAB-A");
        request.setSourceMessageControlId("MSG-42");
        LabResult alreadyRecorded = resultOn(order, false);
        LabResultResponseDTO recordedDto = LabResultResponseDTO.builder()
            .id(alreadyRecorded.getId().toString()).build();

        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        bindHospitalContext(null);
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(labResultRepository
                .findFirstByLabOrder_IdAndSourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                    order.getId(), "ANALYZER", "LAB-A", "MSG-42"))
            .thenReturn(Optional.of(alreadyRecorded));
        when(labResultMapper.toResponseDTO(alreadyRecorded)).thenReturn(recordedDto);

        stubIngestAuthorAt(hospitalId);
        LabResultResponseDTO response = service.createIngestedLabResult(request, hospitalId, Locale.ENGLISH);

        assertThat(response).isSameAs(recordedDto);
        verify(labResultRepository, never()).save(any(LabResult.class));
        verify(criticalValueNotificationService, never()).notifyIfCritical(any(), any());
        verify(instrumentOutboxService, never()).enqueueResultObservation(any(LabResult.class));
    }

    @Test
    @DisplayName("ingest-only fields a client sends on the interactive path are discarded")
    void ingestOnlyFieldsAreDiscardedOnTheInteractivePath() {
        // testCode is what the superseded-preliminary rule keys on: a client
        // that could set it could mark its own result superseded and let the
        // order complete carrying an unreleased, unreviewed value.
        stubEntryPath();
        LabResultRequestDTO request = entryRequest();
        request.setTestCode("K");
        request.setSourceMessageControlId("MSG-1");
        request.setSourceSendingApplication("SPOOF");

        service.createLabResult(request, Locale.ENGLISH);

        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getTestCode()).isNull();
        assertThat(saved.getValue().getSourceMessageControlId()).isNull();
        assertThat(saved.getValue().getSourceSendingApplication()).isNull();
    }

    @Test
    @DisplayName("two results that look alike are both recorded — nothing is deduped away")
    void twoAnalytesOfOnePanelAreBothRecorded() {
        // Nothing on this path drops a result for looking like another one.
        // Detecting a retry meant comparing the fields a request carries, and
        // the portal form carries too few to tell two analytes apart: no
        // analyte code, a minute-precision date, usually blank notes. Two
        // results of one order entered in the same minute with the same value
        // collapsed, and the caller was answered 201 with somebody else's row.
        // A duplicate row is visible and correctable; a lost result is not.
        order.setStatus(LabOrderStatus.RESULTED);
        LabResultRequestDTO chloride = entryRequest();
        chloride.setTestCode("CL");
        LabResult sodium = resultOn(order, true);
        sodium.setResultValue(chloride.getResultValue());
        sodium.setResultUnit(chloride.getResultUnit());
        sodium.setResultDate(chloride.getResultDate());
        sodium.setNotes(chloride.getNotes());
        sodium.setTestCode("NA");

        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(order.getId()))
            .thenAnswer(inv -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(order.getId()), any(), any()))
            .thenAnswer(inv -> {
                order.setStatus(inv.getArgument(2));
                return 1;
            });
        bindHospitalContext(null);
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(labResultRepository.findByLabOrder_Id(order.getId()))
            .thenReturn(List.of(sodium));
        when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> resultOn(inv.getArgument(1), false));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labResultMapper.toResponseDTO(any(LabResult.class)))
            .thenReturn(LabResultResponseDTO.builder().severityFlag("NORMAL").build());
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of());

        stubIngestAuthorAt(hospitalId);
        service.createIngestedLabResult(chloride, hospitalId, Locale.ENGLISH);

        verify(labResultRepository).save(any(LabResult.class));
    }

    @Test
    @DisplayName("the alert and the outbound message both commit with the result")
    void theAlertAndTheOutboundMessageCommitWithTheResult() {
        // Both are local writes. Deferring the alert meant a restart between
        // commit and callback lost it; deferring the outbound message meant
        // the same crash lost an ORU the dispatcher can never re-derive, since
        // it only sends rows that exist. Inside the transaction, each commits
        // with the result or not at all. The SMS is the one thing that still
        // waits for the commit, and the notification service owns that.
        stubEntryPath();

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        verify(criticalValueNotificationService).notifyIfCritical(any(LabResult.class), eq("NORMAL"));
        verify(instrumentOutboxService).enqueueResultObservation(any(LabResult.class));
    }

    @Test
    @DisplayName("B11 — entering a result on another hospital's order reads as 404")
    void entryOnAnotherHospitalsOrderReadsAsNotFound() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
        assertThat(order.getStatus()).isEqualTo(LabOrderStatus.RECEIVED);
    }

    @Test
    @DisplayName("D107 - a hand-entered result on an order with no specimen collected is refused")
    void aResultWithNoSpecimenIsRefused() {
        stubEntryPath();
        order.setStatus(LabOrderStatus.ORDERED);

        LabResultRequestDTO request = entryRequest();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(labResultRepository, never()).save(any(LabResult.class));
        // the refusal comes before the entry path's later stubs are reached
        org.mockito.Mockito.reset(labResultMapper, labResultRepository, labReflexRuleRepository);
    }

    @Test
    @DisplayName("D107 - a point-of-care test needs no specimen workflow")
    void aPointOfCareResultNeedsNoSpecimen() {
        stubEntryPath();
        order.setStatus(LabOrderStatus.ORDERED);
        order.getLabTestDefinition().setPointOfCare(true);

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        verify(labResultRepository).save(any(LabResult.class));
    }

    @Test
    void aReflexRuleCannotBindAnUnapprovedCultureDefinitionToANewOrder() {
        LabTestDefinition draft = new LabTestDefinition();
        draft.setId(UUID.randomUUID()); draft.setTestCode("CULTURE-DRAFT"); draft.setCulture(true);
        LabReflexRule rule = new LabReflexRule(); rule.setId(UUID.randomUUID()); rule.setReflexTestDefinition(draft);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        service.createLabResult(entryRequest(), Locale.ENGLISH);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        verify(labResultRepository, atLeastOnce()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("a reflex rule never orders a test defined at a hospital other than its trigger test's")
    void aReflexRuleNeverOrdersAnotherHospitalsTest() {
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        LabTestDefinition elsewhereTest = new LabTestDefinition();
        elsewhereTest.setId(UUID.randomUUID()); elsewhereTest.setTestCode("MG");
        elsewhereTest.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        elsewhereTest.setHospital(elsewhere);
        // A row written before the ordered test was checked: the trigger is shared (no hospital).
        LabTestDefinition sharedTrigger = new LabTestDefinition();
        sharedTrigger.setId(testDefinition.getId());
        LabReflexRule rule = new LabReflexRule(); rule.setId(UUID.randomUUID());
        rule.setTriggerTestDefinition(sharedTrigger); rule.setReflexTestDefinition(elsewhereTest);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(elsewhereTest.getId())).thenReturn(Optional.of(elsewhereTest));
        service.createLabResult(entryRequest(), Locale.ENGLISH);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        verify(labResultRepository, atLeastOnce()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("an order whose test is another hospital's trigger never orders that hospital's test here")
    void aLegacyOrderOnAnotherHospitalsTriggerNeverOrdersItsTest() {
        // The order is at this hospital; its test (placed before ownership was checked) is B's,
        // and B's rule on it orders B's own test: consistent with each other, foreign to the order.
        com.example.hms.model.Hospital hospitalB = new com.example.hms.model.Hospital();
        hospitalB.setId(UUID.randomUUID());
        testDefinition.setHospital(hospitalB);
        LabTestDefinition bTest = new LabTestDefinition();
        bTest.setId(UUID.randomUUID()); bTest.setTestCode("MG");
        bTest.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        bTest.setHospital(hospitalB);
        LabReflexRule rule = new LabReflexRule(); rule.setId(UUID.randomUUID());
        rule.setTriggerTestDefinition(testDefinition); rule.setReflexTestDefinition(bTest);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(bTest.getId())).thenReturn(Optional.of(bTest));
        service.createLabResult(entryRequest(), Locale.ENGLISH);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
        verify(labResultRepository, atLeastOnce()).save(any(LabResult.class));
    }

    @Test
    @DisplayName("an order whose test is another hospital's trigger never orders even a shared test from that hospital's rule")
    void aLegacyOrderOnAnotherHospitalsTriggerRunsNoneOfItsRules() {
        com.example.hms.model.Hospital hospitalB = new com.example.hms.model.Hospital();
        hospitalB.setId(UUID.randomUUID());
        testDefinition.setHospital(hospitalB);
        LabTestDefinition sharedTest = new LabTestDefinition();
        sharedTest.setId(UUID.randomUUID()); sharedTest.setTestCode("MG");
        sharedTest.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        LabReflexRule rule = new LabReflexRule(); rule.setId(UUID.randomUUID());
        rule.setTriggerTestDefinition(testDefinition); rule.setReflexTestDefinition(sharedTest);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(sharedTest.getId())).thenReturn(Optional.of(sharedTest));
        service.createLabResult(entryRequest(), Locale.ENGLISH);
        verify(labOrderRepository, never()).save(any(LabOrder.class));
    }

    @Test
    @DisplayName("an order on this hospital's own trigger still orders this hospital's test")
    void anOrderOnItsOwnHospitalsTriggerOrdersItsOwnTest() {
        testDefinition.setHospital(hospital);
        LabTestDefinition ownTest = new LabTestDefinition();
        ownTest.setId(UUID.randomUUID()); ownTest.setTestCode("MG");
        ownTest.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        ownTest.setHospital(hospital);
        LabReflexRule rule = new LabReflexRule(); rule.setId(UUID.randomUUID());
        rule.setTriggerTestDefinition(testDefinition); rule.setReflexTestDefinition(ownTest);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(ownTest.getId())).thenReturn(Optional.of(ownTest));
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        service.createLabResult(entryRequest(), Locale.ENGLISH);
        ArgumentCaptor<LabOrder> saved = ArgumentCaptor.forClass(LabOrder.class);
        verify(labOrderRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).anyMatch(o -> o != order && o.getLabTestDefinition() == ownTest);
    }

    // ── B12: reflex children carry the parent's provenance ─────────────────

    @Test
    @DisplayName("B12 — a reflex child order carries the parent's diagnosis, NPI and documentation flag, never its signature")
    void reflexChildCopiesTheParentsMandatoryFields() {
        order.setPrimaryDiagnosisCode("E87.5");
        order.setAdditionalDiagnosisCodes(new java.util.ArrayList<>(List.of("N18.9")));
        order.setOrderingProviderNpi("1234567893");
        order.setProviderSignatureDigest("digest-of-the-attestation");
        order.setSignedAt(LocalDateTime.now().minusHours(1));
        order.setSignedByUserId(actorId);
        order.setDocumentationSharedWithLab(true);
        order.setDocumentationReference("DOC-42");
        order.setOrderChannel(LabOrderChannel.ELECTRONIC);

        LabTestDefinition reflexDef = new LabTestDefinition();
        reflexDef.setId(UUID.randomUUID());
        reflexDef.setTestCode("MG");
        reflexDef.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        LabReflexRule rule = new LabReflexRule();
        rule.setId(UUID.randomUUID());
        rule.setReflexTestDefinition(reflexDef);
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");

        stubEntryPath();
        // R116-P2-02: a rule fires on a validated result; this one is auto-verified on entry.
        ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(reflexDef.getId())).thenReturn(Optional.of(reflexDef));
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createLabResult(entryRequest(), Locale.ENGLISH);

        ArgumentCaptor<LabOrder> saved = ArgumentCaptor.forClass(LabOrder.class);
        verify(labOrderRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        LabOrder child = saved.getAllValues().stream()
            .filter(o -> o != order)
            .findFirst()
            .orElseThrow();
        assertThat(child.getLabTestDefinition()).isSameAs(reflexDef);
        assertThat(child.getStatus()).isEqualTo(LabOrderStatus.ORDERED);
        assertThat(child.getPrimaryDiagnosisCode()).isEqualTo("E87.5");
        assertThat(child.getAdditionalDiagnosisCodes()).containsExactly("N18.9");
        assertThat(child.getOrderingProviderNpi()).isEqualTo("1234567893");
        // The provider attested to the parent test, not to the one the rule
        // ordered: no e-signature is fabricated onto the child.
        assertThat(child.getProviderSignatureDigest()).isNull();
        assertThat(child.getSignedAt()).isNull();
        assertThat(child.getSignedByUserId()).isNull();
        assertThat(child.isDocumentationSharedWithLab()).isTrue();
        assertThat(child.getDocumentationReference()).isEqualTo("DOC-42");
        assertThat(child.getOrderChannel()).isEqualTo(LabOrderChannel.ELECTRONIC);
    }

    // ── R116-P2-02: reflex tests follow a validated result ────────────────

    private static final String ABOVE_1_2 = "{\"thresholdValue\":1.2,\"thresholdOperator\":\"GT\"}";
    private static final java.util.regex.Pattern UUID_TEXT =
        java.util.regex.Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private LabTestDefinition nfs;
    private LabReflexRule nfsRule;

    /** A creatinine-style rule: a validated value above 1,2 adds an NFS. */
    private void stubNfsRule() {
        nfs = new LabTestDefinition();
        nfs.setId(UUID.randomUUID());
        nfs.setName("NFS");
        nfs.setTestCode("NFS");
        nfs.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        nfsRule = new LabReflexRule();
        nfsRule.setId(UUID.randomUUID());
        nfsRule.setTriggerTestDefinition(testDefinition);
        nfsRule.setReflexTestDefinition(nfs);
        nfsRule.setCondition(ABOVE_1_2);
        org.mockito.Mockito.lenient()
            .when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(testDefinition.getId()))
            .thenReturn(List.of(nfsRule));
        org.mockito.Mockito.lenient().when(labTestDefinitionRepository.findById(nfs.getId())).thenReturn(Optional.of(nfs));
        org.mockito.Mockito.lenient().when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    /** The author enters {@code value}; nothing auto-verifies it. Returns the saved row. */
    private LabResult enterValue(String value) {
        org.mockito.Mockito.lenient().when(labResultMapper.toEntity(any(), any(), any())).thenAnswer(inv -> {
            LabResult entered = resultOn(inv.getArgument(1), false);
            entered.setAssignment(assignment);
            entered.setResultValue(value);
            return entered;
        });
        LabResultRequestDTO request = entryRequest();
        request.setResultValue(value);
        service.createLabResult(request, Locale.ENGLISH);
        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, atLeastOnce()).save(saved.capture());
        LabResult row = saved.getValue();
        when(labResultRepository.findById(row.getId())).thenReturn(Optional.of(row));
        return row;
    }

    /** A colleague of the author validates (releases) the row. */
    private void validateAs(UUID reviewer, LabResult row) {
        when(authService.getCurrentUserId()).thenReturn(reviewer);
        org.mockito.Mockito.lenient().when(roleValidator.isLabScientist(reviewer, hospitalId)).thenReturn(true);
        service.releaseLabResult(row.getId(), Locale.ENGLISH);
        assertThat(row.isReleased()).isTrue();
    }

    private List<LabOrder> reflexOrdersSaved() {
        ArgumentCaptor<LabOrder> saved = ArgumentCaptor.forClass(LabOrder.class);
        verify(labOrderRepository, org.mockito.Mockito.atLeast(0)).save(saved.capture());
        return saved.getAllValues().stream().filter(o -> o != order).toList();
    }

    private LabOrder standingReflexOrder(LabOrderStatus status, UUID ruleId) {
        LabOrder child = new LabOrder();
        child.setId(UUID.randomUUID());
        child.setHospital(hospital);
        child.setPatient(order.getPatient());
        child.setLabTestDefinition(nfs);
        child.setStatus(status);
        child.setReflexParentOrderId(order.getId());
        child.setReflexParentOrderNumber("LAB-000037");
        child.setReflexRuleId(ruleId);
        when(labOrderRepository.findByReflexParentOrderId(order.getId())).thenReturn(List.of(child));
        return child;
    }

    @Test
    @DisplayName("R116-P2-02 — a reflex rule fires on the validated result, never on the value as entered")
    void aReflexRuleFiresOnValidationNotOnEntry() {
        stubEntryPath();
        stubNfsRule();
        order.setOrderNumber("LAB-000037");
        order.setClinicalIndication("Insuffisance rénale suivie");
        order.setMedicalNecessityNote("Suivi de la fonction rénale");

        LabResult row = enterValue("1.42");
        assertThat(reflexOrdersSaved()).as("nothing is added on entry").isEmpty();

        validateAs(UUID.randomUUID(), row);

        List<LabOrder> added = reflexOrdersSaved();
        assertThat(added).hasSize(1);
        LabOrder reflex = added.get(0);
        assertThat(reflex.getLabTestDefinition()).isSameAs(nfs);
        // Labelled automatic as data: the parent, its number and the rule; the clinician stays responsible.
        assertThat(reflex.getReflexParentOrderId()).isEqualTo(order.getId());
        assertThat(reflex.getReflexParentOrderNumber()).isEqualTo("LAB-000037");
        assertThat(reflex.getReflexRuleId()).isEqualTo(nfsRule.getId());
        // QA R116 RT2-L1: the order says it followed a validated result (V725's legacy rows do not).
        assertThat(reflex.getReflexAfterValidation()).isTrue();
        assertThat(reflex.getOrderingStaff()).isSameAs(order.getOrderingStaff());
        // The clinician's own words, no English sentence and no raw id.
        assertThat(reflex.getClinicalIndication()).isEqualTo("Insuffisance rénale suivie");
        assertThat(reflex.getMedicalNecessityNote()).isEqualTo("Suivi de la fonction rénale");
        assertThat(UUID_TEXT.matcher(reflex.getClinicalIndication()).find()).isFalse();
        // The prescriber is told a test was added in their name.
        verify(releaseNotifier).prescriberReflexOrderAdded(reflex);
        // QA R116 RT2-L4: and its laboratory is told the test was added.
        verify(routingNotifier).notifyReflexOrderAdded(reflex);
    }

    @Test
    @DisplayName("a reflex order is announced with the number the database gave it, never its id")
    void aReflexOrderIsAnnouncedWithItsNumber() {
        stubEntryPath();
        stubNfsRule();
        // The number is the database's, on insert: nobody has it before the flush.
        List<LabOrder> inserted = new java.util.ArrayList<>();
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> {
            inserted.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        org.mockito.Mockito.doAnswer(inv -> {
            inserted.forEach(saved -> saved.setOrderNumber("LAB-000099"));
            return null;
        }).when(labOrderRepository).flush();
        List<String> announced = new java.util.ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> announced.add(inv.getArgument(0, LabOrder.class).getOrderNumber()))
            .when(routingNotifier).notifyReflexOrderAdded(any());
        org.mockito.Mockito.doAnswer(inv -> announced.add(inv.getArgument(0, LabOrder.class).getOrderNumber()))
            .when(releaseNotifier).prescriberReflexOrderAdded(any());

        validateAs(UUID.randomUUID(), enterValue("1.42"));

        assertThat(announced).containsExactly("LAB-000099", "LAB-000099");
    }

    @Test
    @DisplayName("R116-P2-02 — entered 1,42, returned, corrected to 0,58 and validated: no reflex order")
    void aReturnedValueCorrectedBelowTheThresholdAddsNothing() {
        stubEntryPath();
        allowCorrection();
        stubNfsRule();
        UUID reviewer = UUID.randomUUID();
        LabResult row = enterValue("1.42");
        when(authService.getCurrentUserId()).thenReturn(reviewer);
        when(roleValidator.isLabScientist(reviewer, hospitalId)).thenReturn(true);
        service.returnForCorrection(row.getId(), "Vérifier la valeur", 0L);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        LabResultRequestDTO correction = entryRequest();
        correction.setResultValue("0.58");
        service.updateLabResult(row.getId(), correction, Locale.ENGLISH);

        validateAs(reviewer, row);

        assertThat(row.getResultValue()).isEqualTo("0.58");
        assertThat(reflexOrdersSaved()).isEmpty();
        verify(releaseNotifier, never()).prescriberReflexOrderAdded(any());
    }

    @Test
    @DisplayName("R116-P2-02 — a reflex order added before validation is cancelled when the validated value no longer meets its rule")
    void aLegacyReflexOrderIsCancelledWhenTheValidatedValueNoLongerMeetsItsRule() {
        stubEntryPath();
        stubNfsRule();
        // Added on entry before this fix, and V725 could not name its rule: matched by the test it orders.
        LabOrder legacy = standingReflexOrder(LabOrderStatus.ORDERED, null);
        when(labOrderService.cancelReflexOrderNoLongerIndicated(eq(legacy.getId()), any())).thenReturn(true);
        LabResult row = enterValue("0.58");

        validateAs(UUID.randomUUID(), row);

        verify(labOrderService).cancelReflexOrderNoLongerIndicated(eq(legacy.getId()), any());
        assertThat(reflexOrdersSaved()).isEmpty();
        verify(routingNotifier, never()).notifyReflexNoLongerIndicated(any());
        // The cancellation is audited on the reflex order, with no detail outside the reviewed allow-list.
        ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> events =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService, atLeastOnce()).logEvent(events.capture());
        assertThat(events.getAllValues())
            .filteredOn(e -> e.getEventType() == com.example.hms.enums.AuditEventType.LAB_ORDER_CANCELLED)
            .singleElement()
            .satisfies(e -> {
                assertThat(e.getResourceId()).isEqualTo(legacy.getId().toString());
                assertThat(e.getHospitalId()).isEqualTo(hospitalId);
                assertThat(e.getDetails()).isNull();
            });
    }

    @Test
    @DisplayName("R116-P2-02 — once a specimen was collected the reflex order is not cancelled; its laboratory is told")
    void aReflexOrderWithASpecimenIsFlaggedForTheLaboratory() {
        stubEntryPath();
        stubNfsRule();
        LabOrder collected = standingReflexOrder(LabOrderStatus.COLLECTED, nfsRule.getId());
        when(labOrderService.cancelReflexOrderNoLongerIndicated(eq(collected.getId()), any())).thenReturn(false);
        when(labOrderRepository.findStatusById(collected.getId())).thenReturn(LabOrderStatus.COLLECTED);
        LabResult row = enterValue("0.58");

        validateAs(UUID.randomUUID(), row);

        verify(routingNotifier).notifyReflexNoLongerIndicated(collected);
        assertThat(reflexOrdersSaved()).isEmpty();
    }

    @Test
    @DisplayName("R116-P2-02 — a reflex order already reported is neither cancelled nor flagged")
    void aReportedReflexOrderIsLeftAlone() {
        stubEntryPath();
        stubNfsRule();
        LabOrder reported = standingReflexOrder(LabOrderStatus.RESULTED, nfsRule.getId());
        when(labOrderService.cancelReflexOrderNoLongerIndicated(eq(reported.getId()), any())).thenReturn(false);
        when(labOrderRepository.findStatusById(reported.getId())).thenReturn(LabOrderStatus.RESULTED);
        LabResult row = enterValue("0.58");

        validateAs(UUID.randomUUID(), row);

        verify(routingNotifier, never()).notifyReflexNoLongerIndicated(any());
        assertThat(reflexOrdersSaved()).isEmpty();
    }

    @Test
    @DisplayName("R116-P2-02 — a value a released correction replaced no longer keeps its reflex order")
    void aSupersededValueNoLongerKeepsItsReflexOrder() {
        stubEntryPath();
        stubNfsRule();
        LabOrder added = standingReflexOrder(LabOrderStatus.ORDERED, nfsRule.getId());
        when(labOrderService.cancelReflexOrderNoLongerIndicated(eq(added.getId()), any())).thenReturn(true);
        LabResult row = enterValue("0.58");
        LabResult replaced = resultOn(order, true);
        replaced.setResultValue("1.42");
        replaced.setSupersededByResultId(row.getId());
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(replaced, row));

        validateAs(UUID.randomUUID(), row);

        verify(labOrderService).cancelReflexOrderNoLongerIndicated(eq(added.getId()), any());
    }

    @Test
    @DisplayName("R116-P2-02 — another current validated value on the order still meeting the rule keeps the reflex order")
    void anotherCurrentValueStillMeetingTheRuleKeepsTheReflexOrder() {
        stubEntryPath();
        stubNfsRule();
        standingReflexOrder(LabOrderStatus.ORDERED, nfsRule.getId());
        LabResult row = enterValue("0.58");
        LabResult stillCurrent = resultOn(order, true);
        stillCurrent.setResultValue("1.42");
        LabResult unreleased = resultOn(order, false);
        unreleased.setResultValue("9.9");
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(stillCurrent, unreleased, row));

        validateAs(UUID.randomUUID(), row);

        verify(labOrderService, never()).cancelReflexOrderNoLongerIndicated(any(), any());
        assertThat(reflexOrdersSaved()).isEmpty();
    }

    @Test
    @DisplayName("R116-P2-02 — a legacy reflex order of another test is not the rule's, and is left alone")
    void aLegacyReflexOrderOfAnotherTestIsNotTheRules() {
        stubEntryPath();
        stubNfsRule();
        LabOrder other = standingReflexOrder(LabOrderStatus.ORDERED, null);
        LabTestDefinition otherTest = new LabTestDefinition();
        otherTest.setId(UUID.randomUUID());
        other.setLabTestDefinition(otherTest);
        LabResult row = enterValue("0.58");

        validateAs(UUID.randomUUID(), row);

        verify(labOrderService, never()).cancelReflexOrderNoLongerIndicated(any(), any());
    }

    @Test
    @DisplayName("R116-P2-02 — cancelled or voided reflex orders do not count as standing: a rule met adds a new one")
    void aWithdrawnReflexOrderDoesNotStand() {
        stubEntryPath();
        stubNfsRule();
        standingReflexOrder(LabOrderStatus.CANCELLED, nfsRule.getId());
        LabResult row = enterValue("1.42");

        validateAs(UUID.randomUUID(), row);

        assertThat(reflexOrdersSaved()).hasSize(1);
        verify(labOrderService, never()).cancelReflexOrderNoLongerIndicated(any(), any());
    }

    @Test
    @DisplayName("R116-P2-02 — a rule still met keeps the reflex order it added and never adds a second")
    void aRuleStillMetAddsNoSecondReflexOrder() {
        stubEntryPath();
        stubNfsRule();
        LabOrder standing = standingReflexOrder(LabOrderStatus.ORDERED, nfsRule.getId());
        LabResult row = enterValue("1.42");

        validateAs(UUID.randomUUID(), row);

        assertThat(reflexOrdersSaved()).isEmpty();
        verify(labOrderService, never()).cancelReflexOrderNoLongerIndicated(any(), any());
        assertThat(standing.getStatus()).isEqualTo(LabOrderStatus.ORDERED);
    }

    @Test
    @DisplayName("QA D1392 class — a result is not typed onto a cancelled order, nothing saved")
    void aCancelledOrderTakesNoTypedResult() {
        when(labOrderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(Optional.of(order));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(com.example.hms.enums.LabOrderStatus.CANCELLED);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        when(roleValidator.hasRole(actorId, hospitalId, "ROLE_LAB_SCIENTIST")).thenReturn(true);
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        LabResultRequestDTO request = entryRequest();

        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(((BusinessException) e).getMessageKey())
                .isEqualTo("lab.order.cancelledNoResult"));
        verify(labResultRepository, never()).save(any(LabResult.class));
    }

    /** QA D1428 class: a signature covers the value it was given to: the amend withdraws it. */
    @Test
    void qaD1428_anAmendOfASignedResultWithdrawsTheSignature() {
        org.mockito.Mockito.lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        stubEntryPath();
        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        existing.setReturnReason("Check the value");
        allowCorrection();
        existing.setSignedAt(java.time.LocalDateTime.now());
        existing.setSignedByDisplay("Dr A");
        existing.setAcknowledged(true);
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        LabResultRequestDTO request = entryRequest();
        request.setResultValue("9.9");

        service.updateLabResult(existing.getId(), request, Locale.ENGLISH);

        assertThat(existing.getSignedAt()).isNull();
        assertThat(existing.getSignedByDisplay()).isNull();
        assertThat(existing.isAcknowledged()).isFalse();
    }

    @Test
    void qaD1428_aSignedResultIsNotDeleted() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        existing.setSignedAt(java.time.LocalDateTime.now());
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.deleteLabResult(existing.getId(), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "labresult.signed.noDelete");
        verify(labResultRepository, never()).deleteById(any());
    }

    /** QA D6504 (r94): the last result deleted on an order whose specimen the lab received: back to analysis. */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void qaD6504_deletingTheLastResultOfAReceivedSpecimenStepsBackToAnalysis() {
        deleteTheLastResult(java.util.List.of(com.example.hms.enums.LabSpecimenStatus.RECEIVED));
        verify(labOrderRepository).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.IN_PROGRESS);
    }

    /** QA D6504 (r94): a specimen collected and not received: back to COLLECTED, never « in analysis ». */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void qaD6504_deletingTheLastResultOfACollectedSpecimenStepsBackToCollected() {
        deleteTheLastResult(java.util.List.of(com.example.hms.enums.LabSpecimenStatus.COLLECTED));
        verify(labOrderRepository).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.COLLECTED);
    }

    /** QA D6504 (r94): no specimen (a bedside test, a result that came with none logged): back to ORDERED. */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void qaD6504_deletingTheLastResultOfAnOrderWithoutSpecimenStepsBackToOrdered() {
        deleteTheLastResult(java.util.List.of());
        verify(labOrderRepository).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.ORDERED);
        verify(labOrderRepository, never()).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.IN_PROGRESS);
    }

    private void deleteTheLastResult(java.util.List<com.example.hms.enums.LabSpecimenStatus> specimenStatuses) {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult existing = resultOn(order, false);
        existing.setAssignment(assignment);
        when(labResultRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(java.util.List.of());
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(any(), any(), any())).thenReturn(1);
        java.util.List<com.example.hms.model.LabSpecimen> specimens = new java.util.ArrayList<>();
        for (com.example.hms.enums.LabSpecimenStatus status : specimenStatuses) {
            com.example.hms.model.LabSpecimen specimen = new com.example.hms.model.LabSpecimen();
            specimen.setStatus(status);
            specimens.add(specimen);
        }
        when(labSpecimenRepository.findByLabOrder_Id(order.getId())).thenReturn(specimens);

        service.deleteLabResult(existing.getId(), Locale.ENGLISH);

        verify(labResultRepository).deleteById(existing.getId());
        verify(labOrderRepository).findWithLockById(order.getId());
    }

    /** QA D6504 (r94): an unreleased correction deleted over a released original: the order is completed again. */
    @Test
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    void qaD6504_deletingAnUnreleasedCorrectionCompletesTheOrderAgain() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        order.setStatus(LabOrderStatus.RESULTED);
        LabResult released = resultOn(order, true);
        LabResult correction = resultOn(order, false);
        correction.setSupersedesResultId(released.getId());
        when(labResultRepository.findById(correction.getId())).thenReturn(Optional.of(correction));
        when(labResultRepository.findById(released.getId())).thenReturn(Optional.of(released));
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(java.util.List.of(released));
        when(labOrderRepository.findStatusById(order.getId())).thenReturn(LabOrderStatus.RESULTED);
        when(labOrderRepository.updateStatusFrom(any(), any(), any())).thenReturn(1);

        service.deleteLabResult(correction.getId(), Locale.ENGLISH);

        verify(labOrderRepository).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.COMPLETED);
        verify(labOrderRepository, never()).updateStatusFrom(order.getId(), LabOrderStatus.RESULTED,
            LabOrderStatus.IN_PROGRESS);
    }

    @Test
    void bedsideAuthorSeesOnlyOwnCorrectionsInScopeWhileChartAccessContinues() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        LabResult own = resultOn(order, false);
        own.setAssignment(assignment);
        own.setReturnReason("Check");
        LabResult other = resultOn(order, false);
        other.setAssignment(null);
        other.setReturnReason("Check");
        LabOrder foreign = new LabOrder();
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        foreign.setHospital(elsewhere);
        LabResult away = resultOn(foreign, false);
        away.setAssignment(assignment);
        away.setReturnReason("Check");
        when(labResultRepository.findMyCorrections(actorId, hospitalId)).thenReturn(java.util.List.of(own, other, away));
        UUID patient = order.getPatient().getId();
        when(recordAccessPolicy.decide(actorId, patient, hospitalId)).thenReturn(
            com.example.hms.service.recordaccess.RecordAccessDecision.permitted(patient, hospitalId, actorId, null, null))
            .thenReturn(null);
        var dto = com.example.hms.payload.dto.LabResultResponseDTO.builder().returnReason("Check").build();
        when(labResultMapper.toResponseDTO(own)).thenReturn(dto);
        assertThat(service.myCorrections()).containsExactly(dto);
        assertThat(service.myCorrections()).isEmpty();
    }


    private void allowCorrection() {
        UUID patient = order.getPatient().getId();
        when(recordAccessPolicy.decide(actorId, patient, hospitalId)).thenReturn(
            com.example.hms.service.recordaccess.RecordAccessDecision.permitted(patient, hospitalId, actorId, null, null));
    }

    @Test
    void losingChartAccessPreventsResubmissionBeforeAnyChange() {
        LabResult row = returnedDraft();
        var request = entryRequest();
        request.setWorkflowVersion(row.getWorkflowVersion());
        request.setResultValue("8");
        UUID patient = order.getPatient().getId();
        when(recordAccessPolicy.decide(actorId, patient, hospitalId)).thenReturn(
            com.example.hms.service.recordaccess.RecordAccessDecision.refused(patient, hospitalId, actorId,
                com.example.hms.enums.RecordAccessDenialReason.NOT_STAFF_AT_HOSPITAL, null));
        String before = row.getResultValue();
        assertThatThrownBy(() -> service.updateLabResult(row.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(row.getResultValue()).isEqualTo(before);
        assertThat(row.getReturnReason()).isEqualTo("Review");
        assertThat(row.getSignedAt()).isNotNull();
        verify(labResultRepository, never()).save(any());
    }

    @Test
    void anOldAuthorTabCannotReplaceTheNewerReturnedDraft() {
        LabResult row = returnedDraft();
        allowCorrection();
        var request = entryRequest();
        request.setWorkflowVersion(1L);
        assertThatThrownBy(() -> service.updateLabResult(row.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        request.setWorkflowVersion(null);
        assertThatThrownBy(() -> service.updateLabResult(row.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        assertThat(row.getReturnReason()).isEqualTo("Review");
        assertThat(row.getSignedAt()).isNotNull();
        verify(labResultRepository, never()).save(any());
    }

    private LabResult returnedDraft() {
        LabResult row = resultOn(order, false);
        row.setAssignment(assignment);
        row.setReturnReason("Review");
        row.setSignedAt(LocalDateTime.now());
        row.setWorkflowVersion(3L);
        when(labResultRepository.findById(row.getId())).thenReturn(Optional.of(row));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(authService.getCurrentUserId()).thenReturn(actorId);
        return row;
    }

    @Test
    void aVisitRestrictedSinceTheAuthorOpenedTheDraftCannotBeResubmitted() {
        LabResult row = returnedDraft();
        allowCorrection();
        var visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        order.setEncounter(visit);
        when(recordAccessPolicy.withheldVisits(actorId, order.getPatient().getId(), hospitalId))
            .thenReturn(java.util.List.of(visit));
        var request = entryRequest();
        request.setWorkflowVersion(row.getWorkflowVersion());
        assertThatThrownBy(() -> service.updateLabResult(row.getId(), request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(row.getReturnReason()).isEqualTo("Review");
        assertThat(row.getSignedAt()).isNotNull();
        verify(labResultRepository, never()).save(any());
    }
}
