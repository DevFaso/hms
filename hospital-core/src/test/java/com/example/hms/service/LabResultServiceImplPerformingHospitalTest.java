package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Audit gap B1 on results: the performing laboratory enters, releases and
 * signs the result of an order sent to it — judged by its roles THERE — and
 * the ordering hospital reads it; a third hospital gets 404 throughout.
 */
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class LabResultServiceImplPerformingHospitalTest {

    @Mock private com.example.hms.repository.LabSpecimenRepository labSpecimenRepository;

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

    @Mock private com.example.hms.service.lab.LabOrderDuplicateCheck labOrderDuplicateCheck;

    /** r63 D2304: the QC release gate; a mock answers "not blocked". */
    @Mock private com.example.hms.service.LabQcReleaseGate qcReleaseGate;

    @InjectMocks
    private LabResultServiceImpl service;

    private Hospital ordering;
    private Hospital performing;
    private Hospital third;
    private LabOrder order;
    private LabResult result;
    private UserRoleHospitalAssignment labAssignment;
    private final UUID labUserId = UUID.randomUUID();
    private final LabResultResponseDTO mapped = LabResultResponseDTO.builder().id("mapped").build();

    @org.junit.jupiter.api.AfterEach
    void clearAuthentication() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @BeforeEach
    void setUp() {
        ordering = hospital("Ordering Hospital");
        performing = hospital("Central Laboratory");
        third = hospital("Unrelated Clinic");

        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        LabTestDefinition definition = new LabTestDefinition();
        definition.setId(UUID.randomUUID());
        definition.setName("CBC");

        order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setHospital(ordering);
        order.setPerformingHospital(performing);
        order.setPatient(patient);
        order.setLabTestDefinition(definition);

        labAssignment = new UserRoleHospitalAssignment();
        labAssignment.setId(UUID.randomUUID());
        labAssignment.setHospital(performing);

        result = LabResult.builder()
            .labOrder(order)
            .resultValue("12.1")
            .resultDate(LocalDateTime.now())
            .assignment(labAssignment)
            .build();
        result.setId(UUID.randomUUID());
    }

    @Test
    void performingLaboratoryEntersAResultJudgedByItsRolesThere() {
        // #721: the order is read unlocked for the permission checks and the
        // write lock is taken only for the status decision, which is written
        // by a compare-and-set statement rather than through the entity.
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
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(roleValidator.hasRole(labUserId, performing.getId(), "ROLE_LAB_SCIENTIST")).thenReturn(true);
        var author = new com.example.hms.model.User();
        author.setId(labUserId);
        labAssignment.setUser(author);
        when(assignmentRepository.findById(labAssignment.getId())).thenReturn(Optional.of(labAssignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenReturn(result);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(any())).thenReturn(List.of());
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        LabResultResponseDTO response = service.createLabResult(request(), Locale.ENGLISH);

        assertThat(response).isSameAs(mapped);
        verify(roleValidator, never()).hasRole(labUserId, ordering.getId(), "ROLE_LAB_SCIENTIST");
    }

    @Test
    void aResultCannotBeAttributedToAnAssignmentAtTheOtherHospital() {
        // The name on a result is the author's: a scientist at the performing
        // laboratory must not be able to sign it over to somebody at the
        // ordering hospital and read their name back out.
        UserRoleHospitalAssignment foreign = new UserRoleHospitalAssignment();
        foreign.setId(UUID.randomUUID());
        foreign.setHospital(ordering);
        // #721: the order is read unlocked for the permission checks and the
        // write lock is taken only for the status decision, which is written
        // by a compare-and-set statement rather than through the entity.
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
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(roleValidator.hasRole(labUserId, performing.getId(), "ROLE_LAB_SCIENTIST")).thenReturn(true);
        when(assignmentRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        LabResultRequestDTO request = LabResultRequestDTO.builder()
            .labOrderId(order.getId())
            .assignmentId(foreign.getId())
            .patientId(order.getPatient().getId())
            .resultValue("12.1")
            .resultDate(LocalDateTime.now())
            .build();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any());
    }

    @Test
    void thirdHospitalCannotEnterAResult() {
        // #721: the order is read unlocked for the permission checks and the
        // write lock is taken only for the status decision, which is written
        // by a compare-and-set statement rather than through the entity.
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
        when(roleValidator.requireActiveHospitalId()).thenReturn(third.getId());

        LabResultRequestDTO request = request();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labResultRepository, never()).save(any());
    }

    @Test
    void orderingHospitalActorDoesNotEnterTheResultOfAnOrderSentOut() {
        // QA D4150 (r81): the ordering hospital's actor used to be judged by its own roles here; the result of
        // an order sent to another laboratory is now entered by that laboratory only, whatever the role.
        UUID doctorId = UUID.randomUUID();
        // #721: the order is read unlocked for the permission checks and the
        // write lock is taken only for the status decision, which is written
        // by a compare-and-set statement rather than through the entity.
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
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        org.mockito.Mockito.lenient().when(authService.getCurrentUserId()).thenReturn(doctorId);
        org.mockito.Mockito.lenient().when(roleValidator.hasRole(doctorId, ordering.getId(), "ROLE_LAB_SCIENTIST")).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isMidwife(doctorId, ordering.getId())).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isSigningPhysician(doctorId, ordering.getId())).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isNurse(doctorId, ordering.getId())).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isLabTechnician(doctorId, ordering.getId())).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isLabManager(doctorId, ordering.getId())).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.hasRole(doctorId, ordering.getId(), "ROLE_LAB_DIRECTOR")).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.hasRole(doctorId, ordering.getId(), "ROLE_QUALITY_MANAGER")).thenReturn(false);

        LabResultRequestDTO request = request();
        assertThatThrownBy(() -> service.createLabResult(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasMessageContaining("only the laboratory that performs it");
        verify(labResultRepository, never()).save(any());
    }

    /** QA D4150 (class): the ordering hospital does not delete the performing laboratory's draft of an order sent out. */
    @Test
    void theOrderingHospitalDoesNotDeleteTheResultOfAnOrderItSentOut() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        UUID id = result.getId();

        assertThatThrownBy(() -> service.deleteLabResult(id, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("lab.result.entryOtherLab");
        verify(labResultRepository, never()).deleteById(any());
    }

    /** ...while the performing laboratory still deletes its own draft. */
    @Test
    void thePerformingLaboratoryDeletesItsOwnDraft() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());

        service.deleteLabResult(result.getId(), Locale.ENGLISH);

        verify(labResultRepository).deleteById(result.getId());
    }

    @Test
    void resultIsReadableByBothHospitalsAndNotByAThird() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);
        org.mockito.Mockito.lenient().when(labResultRepository.findTrendReadableAt(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any()))
            .thenReturn(List.of());

        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        assertThat(service.getLabResultById(result.getId(), Locale.ENGLISH)).isSameAs(mapped);

        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        assertThat(service.getLabResultById(result.getId(), Locale.ENGLISH)).isSameAs(mapped);

        when(roleValidator.requireActiveHospitalId()).thenReturn(third.getId());
        UUID id = result.getId();
        assertThatThrownBy(() -> service.getLabResultById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void performingLaboratoryReleasesTheResultJudgedByItsRolesThere() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);
        when(roleValidator.isLabScientist(labUserId, performing.getId())).thenReturn(true);
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        LabResultResponseDTO response = service.releaseLabResult(result.getId(), Locale.ENGLISH);

        assertThat(response).isSameAs(mapped);
        assertThat(result.isReleased()).isTrue();
        assertThat(result.getReleasedByUserId()).isEqualTo(labUserId);
        verify(roleValidator, never()).isLabScientist(labUserId, ordering.getId());
    }

    @Test
    void theOrderingHospitalDoesNotReleaseWhatAnotherLaboratoryRan() {
        // It reads the result — not a 404 — but the sign-off is the running
        // laboratory's, and its queue is where the result waits.
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);

        UUID id = result.getId();
        assertThatThrownBy(() -> service.releaseLabResult(id, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("performing this order");
        assertThat(result.isReleased()).isFalse();
    }

    @Test
    void theOrderingHospitalsClinicianSignsTheResultIntoTheChart() {
        // Signing is not releasing. /release admits lab roles only; this
        // endpoint admits DOCTOR and MIDWIFE, calls itself a clinician
        // signature and auto-acknowledges — the ordering clinician's act. For
        // an outsourced order that clinician is the one who takes the result
        // into the chart, so they sign it, judged by their roles at their own
        // hospital.
        UUID doctorId = UUID.randomUUID();
        result.setReleased(true);
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        when(authService.getCurrentUserId()).thenReturn(doctorId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);
        when(roleValidator.isSigningPhysician(doctorId, ordering.getId())).thenReturn(true);
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        service.signLabResult(result.getId(), shownVersion(), Locale.ENGLISH);

        assertThat(result.getSignedByUserId()).isEqualTo(doctorId);
        assertThat(result.isAcknowledged()).isTrue();
    }

    @Test
    void aReflexChildRoutedToTheSameLaboratoryIsAnnouncedToIt() {
        // The child inherits the parent's performing laboratory, so it lands
        // on another hospital's worklist — it must arrive announced.
        com.example.hms.model.LabReflexRule rule = new com.example.hms.model.LabReflexRule();
        rule.setId(UUID.randomUUID());
        rule.setCondition("{\"severityFlag\":\"NORMAL\"}");
        LabTestDefinition reflexDef = new LabTestDefinition();
        reflexDef.setId(UUID.randomUUID());
        reflexDef.setTestCode("FT4");
        reflexDef.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE);
        rule.setReflexTestDefinition(reflexDef);

        // #721: the order is read unlocked for the permission checks and the
        // write lock is taken only for the status decision, which is written
        // by a compare-and-set statement rather than through the entity.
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
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(roleValidator.hasRole(labUserId, performing.getId(), "ROLE_LAB_SCIENTIST")).thenReturn(true);
        var author = new com.example.hms.model.User();
        author.setId(labUserId);
        labAssignment.setUser(author);
        when(assignmentRepository.findById(labAssignment.getId())).thenReturn(Optional.of(labAssignment));
        when(labResultMapper.toEntity(any(), any(), any())).thenReturn(result);
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        when(labReflexRuleRepository.findByTriggerTestDefinition_IdAndActiveTrue(any())).thenReturn(List.of(rule));
        when(labTestDefinitionRepository.findById(reflexDef.getId())).thenReturn(Optional.of(reflexDef));
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        // R116-P2-02: a rule fires on a validated result; this one is graded normal and auto-verified.
        when(labResultMapper.toResponseDTO(result))
            .thenReturn(LabResultResponseDTO.builder().id("mapped").severityFlag("NORMAL").build());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "autoVerificationEnabled", true);

        service.createLabResult(request(), Locale.ENGLISH);

        // #716 saves the parent as it advances too; the child is the other one.
        ArgumentCaptor<LabOrder> saved = ArgumentCaptor.forClass(LabOrder.class);
        verify(labOrderRepository, atLeastOnce()).save(saved.capture());
        LabOrder child = saved.getAllValues().stream()
            .filter(candidate -> candidate != order)
            .findFirst()
            .orElseThrow();
        assertThat(child.getPerformingHospital()).isSameAs(performing);
        assertThat(child.getLabTestDefinition().getTestCode()).isEqualTo("FT4");
        verify(routingNotifier).notifyPerformingLab(child);
    }

    private com.example.hms.payload.dto.LabResultSignatureRequestDTO shownVersion() {
        return com.example.hms.payload.dto.LabResultSignatureRequestDTO.builder()
            .workflowVersion(result.getWorkflowVersion()).build();
    }

    @Test
    void thirdHospitalCannotReleaseOrSign() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(third.getId());

        UUID id = result.getId();
        assertThatThrownBy(() -> service.releaseLabResult(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.signLabResult(id, null, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(result.isReleased()).isFalse();
        assertThat(result.getSignedAt()).isNull();
    }

    @Test
    void performingLaboratorySignsTheResultJudgedByItsRolesThere() {
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);
        when(roleValidator.isSigningPhysician(labUserId, performing.getId())).thenReturn(false);
        when(roleValidator.isMidwife(labUserId, performing.getId())).thenReturn(false);
        when(roleValidator.isLabScientist(labUserId, performing.getId())).thenReturn(true);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.TestingAuthenticationToken("lab", "n/a", "ROLE_LAB_SCIENTIST"));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        service.signLabResult(result.getId(), shownVersion(), Locale.ENGLISH);

        assertThat(result.getSignedByUserId()).isEqualTo(labUserId);
    }

    @Test
    void theReleaseWorklistOfThePerformingLaboratoryHoldsItsOutsourcedResults() {
        PageRequest page = PageRequest.of(0, 20);
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findPendingReleaseHandledBy(performing.getId(), page))
            .thenReturn(new PageImpl<>(List.of(result)));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        assertThat(service.getPendingRelease(page, Locale.ENGLISH).getContent()).containsExactly(mapped);
    }

    @Test
    void theReleaseWorklistOfAThirdHospitalHoldsNothingOfThisOrder() {
        // The predicate is the repository's; what this pins is that the queue
        // asks for the acting hospital and shows only what comes back for it.
        PageRequest page = PageRequest.of(0, 20);
        when(roleValidator.requireActiveHospitalId()).thenReturn(third.getId());
        when(labResultRepository.findPendingReleaseHandledBy(third.getId(), page))
            .thenReturn(new PageImpl<>(List.of()));

        assertThat(service.getPendingRelease(page, Locale.ENGLISH).getContent()).isEmpty();
        verify(labResultRepository, never()).findPendingReleaseHandledBy(eq(ordering.getId()), any());
        verify(labResultRepository, never()).findPendingReleaseHandledBy(eq(performing.getId()), any());
    }

    @Test
    void thePerformingLaboratorySeesAndChasesTheCriticalValuesItProduced() {
        result.setResultDate(LocalDateTime.now());
        result.setReleased(true);
        LabResultResponseDTO critical = LabResultResponseDTO.builder()
            .id(result.getId().toString())
            .severityFlag("CRITICAL")
            .resultDate(result.getResultDate())
            .build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitals(List.of(performing.getId())))
            .thenReturn(List.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(critical);
        when(labResultMapper.raisesCriticalAlert("CRITICAL")).thenReturn(true);

        assertThat(service.getCriticalResults(ordering.getId(), LocalDateTime.now().minusDays(1), Locale.ENGLISH))
            .containsExactly(critical);
        assertThat(service.getCriticalResultsRequiringAcknowledgment(ordering.getId(), Locale.ENGLISH))
            .containsExactly(critical);
        verify(labResultRepository, never()).findByLabOrder_Hospital_IdIn(any(java.util.Collection.class));
    }

    /**
     * QA D2951 (r66): both critical lists showed a critical value the laboratory had not released, hospital-wide,
     * while its GET, acknowledge and read-back answered 404. Before release nothing is listed and nothing is
     * mapped (no value leaves the service); the same row is listed once released.
     */
    @Test
    void anUnreleasedCriticalValueIsOnNoCriticalList() {
        result.setResultDate(LocalDateTime.now());
        result.setReleased(false);
        LabResultResponseDTO critical = LabResultResponseDTO.builder()
            .id(result.getId().toString())
            .severityFlag("CRITICAL")
            .resultDate(result.getResultDate())
            .build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitals(List.of(performing.getId())))
            .thenReturn(List.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(critical);
        when(labResultMapper.raisesCriticalAlert("CRITICAL")).thenReturn(true);

        assertThat(service.getCriticalResults(ordering.getId(), LocalDateTime.now().minusDays(1), Locale.ENGLISH))
            .isEmpty();
        assertThat(service.getCriticalResultsRequiringAcknowledgment(ordering.getId(), Locale.ENGLISH))
            .isEmpty();
        verify(labResultMapper, never()).toResponseDTO(result);

        result.setReleased(true);

        assertThat(service.getCriticalResults(ordering.getId(), LocalDateTime.now().minusDays(1), Locale.ENGLISH))
            .containsExactly(critical);
        assertThat(service.getCriticalResultsRequiringAcknowledgment(ordering.getId(), Locale.ENGLISH))
            .containsExactly(critical);
    }

    @Test
    void pagedResultsReadWhatTheHospitalOrdersOrPerforms() {
        PageRequest page = PageRequest.of(0, 10);
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitalForReader(performing.getId(), false, true,
                new UUID(0L, 0L), true, new UUID(0L, 0L), newestFirst(page)))
            .thenReturn(new PageImpl<>(List.of(result)));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        assertThat(service.getLabResultsPage(page, Locale.ENGLISH).getContent()).containsExactly(mapped);
    }

    /** QA D1361: the list query has no ORDER BY, so an unsorted read is newest result first. */
    private static PageRequest newestFirst(PageRequest page) {
        return PageRequest.of(page.getPageNumber(), page.getPageSize(),
            org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "resultDate"));
    }

    /** QA D1361: an unsorted list read pages newest result first; a caller's own sort is kept. */
    @Test
    void anUnsortedListReadIsNewestResultFirstAndACallersSortIsKept() {
        PageRequest unsorted = PageRequest.of(3, 20);
        assertThat(LabResultServiceImpl.newestResultFirst(unsorted)).isEqualTo(newestFirst(unsorted));
        PageRequest sorted = PageRequest.of(1, 20, org.springframework.data.domain.Sort.by("resultValue"));
        assertThat(LabResultServiceImpl.newestResultFirst(sorted)).isSameAs(sorted);
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitalForReader(performing.getId(), false, true,
                new UUID(0L, 0L), true, new UUID(0L, 0L), newestFirst(unsorted)))
            .thenReturn(new PageImpl<>(List.of(result)));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        assertThat(service.getLabResultsPage(unsorted, Locale.ENGLISH).getContent()).containsExactly(mapped);
    }

    /** QA D211: a doctor's list is released-only and honours patientId. */
    @Test
    void nonLaboratoryListIsReleasedOnlyAndFilteredByPatient() {
        PageRequest page = PageRequest.of(0, 10);
        UUID patientId = UUID.randomUUID();
        result.setReleased(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitalForReader(performing.getId(), true, false, patientId, true, new UUID(0L, 0L), newestFirst(page)))
            .thenReturn(new PageImpl<>(List.of(result)));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        assertThat(service.getLabResultsPage(page, Locale.ENGLISH, patientId, false).getContent())
            .containsExactly(mapped);
    }

    /** Self-review of #939 (QA D741): the list judges a legacy duplicate against its order's rows. */
    @Test
    void nonLaboratoryListDropsALegacyDuplicateWhoseNewerSiblingIsOnAnotherPage() {
        PageRequest page = PageRequest.of(0, 10);
        UUID patientId = UUID.randomUUID();
        result.setReleased(true);
        result.setResultDate(LocalDateTime.of(2026, 10, 1, 8, 0));
        LabResult newer = LabResult.builder().labOrder(order).resultValue("2")
            .resultDate(result.getResultDate().plusHours(1)).build();
        newer.setId(UUID.randomUUID());
        newer.setReleased(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(performing.getId());
        when(labResultRepository.findHandledByHospitalForReader(performing.getId(), true, false, patientId, true, new UUID(0L, 0L), newestFirst(page)))
            .thenReturn(new PageImpl<>(List.of(result), page, 2));
        when(labResultRepository.findByLabOrder_IdIn(any())).thenReturn(List.of(result, newer));

        org.springframework.data.domain.Page<?> out = service.getLabResultsPage(page, Locale.ENGLISH, patientId, false);

        assertThat(out.getContent()).isEmpty();
    }

    /** QA D211: the by-id read does not hand an unreleased value to a non-laboratory reader. */
    @Test
    void nonLaboratoryByIdReadOfUnreleasedResultIsNotFound() {
        result.setReleased(false);
        when(labResultRepository.findById(result.getId())).thenReturn(java.util.Optional.of(result));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(
            () -> service.getLabResultById(result.getId(), Locale.ENGLISH, false)))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    /** Self-review of #939 (QA D741): a by-id read of a forward-link-only superseded row is not found. */
    @Test
    void nonLaboratoryByIdReadOfAForwardLinkSupersededResultIsNotFound() {
        result.setReleased(true);
        LabResult correction = LabResult.builder().labOrder(order).resultValue("12.0")
            .resultDate(LocalDateTime.now()).build();
        correction.setId(UUID.randomUUID());
        correction.setReleased(true);
        correction.setSupersedesResultId(result.getId());
        when(labResultRepository.findById(result.getId())).thenReturn(java.util.Optional.of(result));
        when(labResultRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of(result, correction));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(
            () -> service.getLabResultById(result.getId(), Locale.ENGLISH, false)))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    void allResultsReadWhatTheAssignedHospitalsOrderOrPerform() {
        when(authService.getCurrentUserId()).thenReturn(labUserId);
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);
        when(assignmentRepository.findByUser_IdAndActiveTrue(labUserId)).thenReturn(List.of(labAssignment));
        when(labResultRepository.findHandledByHospitals(Set.of(performing.getId()))).thenReturn(List.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(mapped);

        assertThat(service.getAllLabResults(Locale.ENGLISH)).containsExactly(mapped);
    }

    private LabResultRequestDTO request() {
        return LabResultRequestDTO.builder()
            .labOrderId(order.getId())
            .assignmentId(labAssignment.getId())
            .patientId(order.getPatient().getId())
            .resultValue("12.1")
            .resultDate(LocalDateTime.now())
            .build();
    }

    /** r44 result drawer: the detail read carries the collected specimen and the performing laboratory. */
    @Test
    void theDetailReadCarriesTheCollectedSpecimenAndThePerformingLab() {
        LabResultResponseDTO detail = LabResultResponseDTO.builder().id("detail").build();
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(detail);
        org.mockito.Mockito.lenient().when(labResultRepository.findTrendReadableAt(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any()))
            .thenReturn(List.of());
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        LocalDateTime earlier = LocalDateTime.of(2026, 11, 12, 7, 30);
        LocalDateTime later = earlier.plusHours(2);
        com.example.hms.model.LabSpecimen first = specimen("Sérum", earlier, com.example.hms.enums.LabSpecimenStatus.RECEIVED);
        com.example.hms.model.LabSpecimen rejected = specimen("Hémolysé", later.plusHours(1), com.example.hms.enums.LabSpecimenStatus.REJECTED);
        com.example.hms.model.LabSpecimen recollected = specimen("Plasma fluoré", later, com.example.hms.enums.LabSpecimenStatus.COMPLETED);
        com.example.hms.model.LabSpecimen notCollected = specimen("Sang total", null, com.example.hms.enums.LabSpecimenStatus.PENDING);
        when(labSpecimenRepository.findByLabOrder_Id(order.getId()))
            .thenReturn(List.of(first, rejected, recollected, notCollected));

        LabResultResponseDTO response = service.getLabResultById(result.getId(), Locale.ENGLISH);

        assertThat(response.getSpecimenType()).isEqualTo("Plasma fluoré");
        assertThat(response.getSpecimenCollectedAt()).isEqualTo(later);
        assertThat(response.getPerformingLabName()).isEqualTo("Central Laboratory");
    }

    /** r44: nothing recorded is nothing shown; an in-house order names no performing lab. */
    @Test
    void theDetailReadLeavesUnrecordedContextEmpty() {
        order.setPerformingHospital(null);
        LabResultResponseDTO detail = LabResultResponseDTO.builder().id("detail").build();
        when(labResultRepository.findById(result.getId())).thenReturn(Optional.of(result));
        when(labResultMapper.toResponseDTO(result)).thenReturn(detail);
        org.mockito.Mockito.lenient().when(labResultRepository.findTrendReadableAt(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any()))
            .thenReturn(List.of());
        when(roleValidator.requireActiveHospitalId()).thenReturn(ordering.getId());
        when(labSpecimenRepository.findByLabOrder_Id(order.getId())).thenReturn(List.of());

        LabResultResponseDTO response = service.getLabResultById(result.getId(), Locale.ENGLISH);

        assertThat(response.getSpecimenType()).isNull();
        assertThat(response.getSpecimenCollectedAt()).isNull();
        assertThat(response.getPerformingLabName()).isNull();
    }

    private com.example.hms.model.LabSpecimen specimen(String type, LocalDateTime collectedAt,
                                                       com.example.hms.enums.LabSpecimenStatus status) {
        com.example.hms.model.LabSpecimen specimen = new com.example.hms.model.LabSpecimen();
        specimen.setLabOrder(order);
        specimen.setSpecimenType(type);
        specimen.setCollectedAt(collectedAt);
        specimen.setStatus(status);
        return specimen;
    }

    private static Hospital hospital(String name) {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName(name);
        return hospital;
    }
}
