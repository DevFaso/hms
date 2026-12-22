package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.mapper.AdmissionMapper;
import com.example.hms.mapper.LabOrderMapper;
import com.example.hms.mapper.PrescriptionMapper;
import com.example.hms.mapper.StaffAvailabilityMapper;
import com.example.hms.model.Admission;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.LabOrder;
import com.example.hms.model.StaffAvailability;
import com.example.hms.payload.dto.AdmissionResponseDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.LabOrderResponseDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.LabTestDefinitionResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.StaffAvailabilityResponseDTO;
import com.example.hms.payload.dto.SuperAdminSummaryDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.model.Appointment;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.GeneralReferralRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.TreatmentPlanRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import java.util.Locale;

@ExtendWith(MockitoExtension.class)
class SuperAdminDashboardServiceImplTest {

    @Mock private UserRepository userRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AuditEventLogRepository auditEventLogRepository;
    @Mock private OrganizationRepository organizationRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private AppointmentRepository appointmentRepository;
    @Mock private EncounterService encounterService;
    @Mock private StaffAvailabilityRepository staffAvailabilityRepository;
    @Mock private StaffAvailabilityMapper staffAvailabilityMapper;
    @Mock private PatientConsentService patientConsentService;
    @Mock private EncounterRepository encounterRepository;
    @Mock private ConsultationRepository consultationRepository;
    @Mock private LabOrderRepository labOrderRepository;
    @Mock private LabResultRepository labResultRepository;
    @Mock private LabTestDefinitionRepository labTestDefinitionRepository;
    @Mock private AdmissionRepository admissionRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private TreatmentPlanRepository treatmentPlanRepository;
    @Mock private GeneralReferralRepository generalReferralRepository;
    @Mock private ConsultationService consultationService;
    @Mock private LabResultService labResultService;
    @Mock private LabTestDefinitionService labTestDefinitionService;
    @Mock private PrescriptionService prescriptionService;
    @Mock private TreatmentPlanService treatmentPlanService;
    @Mock private GeneralReferralService generalReferralService;
    @Mock private LabOrderMapper labOrderMapper;
    @Mock private AdmissionMapper admissionMapper;
    @Mock private PrescriptionMapper prescriptionMapper;

    /** Real, over empty repositories: the rows of these tests refer to nobody, and the text is read through it. */
    @org.mockito.Spy
    private com.example.hms.security.audit.AuditSubjectNames auditSubjectNames =
        new com.example.hms.security.audit.AuditSubjectNames(
            org.mockito.Mockito.mock(com.example.hms.repository.PatientRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.UserRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.PatientProxyRepository.class));

    @InjectMocks private SuperAdminDashboardServiceImpl service;

    /**
     * In production Spring's container injects a proxy of the bean into
     * {@code self} via {@code setSelf(@Lazy ...)} so
     * {@link SuperAdminDashboardServiceImpl#getRecentActivity} can call
     * the per-feed {@code getRecent*} methods through the AOP proxy
     * (Sonar S6809). In Mockito-only unit tests there is no container
     * and {@code @InjectMocks} doesn't call public setters, so we wire
     * {@code self} to the same instance manually. Calling the real
     * methods (rather than mocking them on a separate
     * {@code SuperAdminDashboardService} mock) keeps the F5 composition
     * test honest: it must verify each stubbed feed actually flows
     * through the real {@code getRecent*} bodies.
     */
    @org.junit.jupiter.api.BeforeEach
    void wireSelf() {
        service.setSelf(service);
    }

    @org.junit.jupiter.api.AfterEach
    void clearHospitalContext() {
        // The new chip-aware getSummary path reads HospitalContextHolder.
        // Clear after each test so a sibling test that expects an empty
        // (global) context doesn't see leaked super-admin/chip state.
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    @Test
    void getSummary_success() {
        when(userRepository.countByIsDeletedFalse()).thenReturn(100L);
        when(userRepository.countByIsActiveTrueAndIsDeletedFalse()).thenReturn(80L);
        when(hospitalRepository.countHospitals()).thenReturn(10L);
        when(hospitalRepository.countActiveHospitals()).thenReturn(8L);
        when(patientRepository.count()).thenReturn(500L);
        when(roleRepository.count()).thenReturn(5L);
        when(assignmentRepository.count()).thenReturn(200L);
        when(assignmentRepository.countByActiveTrue()).thenReturn(150L);
        when(assignmentRepository.countByHospitalIsNull()).thenReturn(10L);
        when(assignmentRepository.countByHospitalIsNullAndActiveTrue()).thenReturn(8L);
        when(organizationRepository.count()).thenReturn(3L);
        when(organizationRepository.countByActiveTrue()).thenReturn(2L);
        when(departmentRepository.count()).thenReturn(12L);
        when(appointmentRepository.countByAppointmentDateBetween(any(LocalDate.class), any(LocalDate.class)))
            .thenReturn(5L);

        AuditEventLog auditLog = AuditEventLog.builder()
            .eventType(AuditEventType.USER_CREATE)
            .status(AuditStatus.SUCCESS)
            .entityType("USER")
            .eventTimestamp(LocalDateTime.now())
            .build();
        auditLog.setId(UUID.randomUUID());
        Page<AuditEventLog> auditPage = new PageImpl<>(List.of(auditLog));
        when(auditEventLogRepository.findAllByOrderByEventTimestampDesc(any(Pageable.class))).thenReturn(auditPage);

        SuperAdminSummaryDTO result = service.getSummary(10);

        assertThat(result).isNotNull();
        assertThat(result.getTotalUsers()).isEqualTo(100L);
        assertThat(result.getActiveUsers()).isEqualTo(80L);
        assertThat(result.getInactiveUsers()).isEqualTo(20L);
        assertThat(result.getTotalHospitals()).isEqualTo(10L);
        assertThat(result.getTotalPatients()).isEqualTo(500L);
        assertThat(result.getRecentAuditEvents()).hasSize(1);
    }

    @Test
    void getSummary_zeroValues() {
        // All count() calls return 0L by default — only stub non-primitive return types
        when(auditEventLogRepository.findAllByOrderByEventTimestampDesc(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        SuperAdminSummaryDTO result = service.getSummary(-1);
        assertThat(result).isNotNull();
    }

    @Test
    void getRecentEncounters_success() {
        Page<EncounterResponseDTO> page = new PageImpl<>(List.of(new EncounterResponseDTO()));
        when(encounterService.list(any(), any(), any(), any(), any(), any(), any(Pageable.class), any(Locale.class)))
            .thenReturn(page);

        List<EncounterResponseDTO> result = service.getRecentEncounters(5, Locale.ENGLISH);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentStaffAvailability_success() {
        com.example.hms.security.tenant.ActingScopeTestSupport.globalSuperAdmin(UUID.randomUUID());
        StaffAvailability sa = new StaffAvailability();
        Page<StaffAvailability> page = new PageImpl<>(List.of(sa));
        when(staffAvailabilityRepository.findAllByOrderByDateDesc(any(Pageable.class))).thenReturn(page);
        StaffAvailabilityResponseDTO dto = new StaffAvailabilityResponseDTO(
            UUID.randomUUID(), UUID.randomUUID(), "name", "lic",
            UUID.randomUUID(), "hosp", UUID.randomUUID(), "dept", "deptTr",
            null, null, null, false, null);
        when(staffAvailabilityMapper.toDto(sa)).thenReturn(dto);

        List<StaffAvailabilityResponseDTO> result = service.getRecentStaffAvailability(5);
        assertThat(result).hasSize(1);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("follow-up to #1752: a super-admin who selected a hospital reads its availability notes only")
    void getRecentStaffAvailability_followsTheSelectedHospital() {
        UUID selected = UUID.randomUUID();
        when(staffAvailabilityRepository.findAllOfHospitalByOrderByDateDesc(any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));
        com.example.hms.security.tenant.ActingScopeTestSupport.superAdminAt(UUID.randomUUID(), selected);
        try {
            assertThat(service.getRecentStaffAvailability(5)).isEmpty();
        } finally {
            com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        }
        verify(staffAvailabilityRepository)
            .findAllOfHospitalByOrderByDateDesc(eq(selected), any(Pageable.class));
        verify(staffAvailabilityRepository, never())
            .findAllByOrderByDateDesc(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1759: a refused scope reads no availability, it is not global view")
    void getRecentStaffAvailability_aRefusedScopeReadsNothing() {
        assertThat(service.getRecentStaffAvailability(5)).isEmpty();
        verifyNoInteractions(staffAvailabilityRepository);
    }

    @Test
    void getRecentPatientConsents_success() {
        Page<PatientConsentResponseDTO> page = new PageImpl<>(List.of(PatientConsentResponseDTO.builder().build()));
        when(patientConsentService.getAllConsents(any(Pageable.class))).thenReturn(page);

        List<PatientConsentResponseDTO> result = service.getRecentPatientConsents(5);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentEncounters_emptyPage() {
        Page<EncounterResponseDTO> page = new PageImpl<>(List.of());
        when(encounterService.list(any(), any(), any(), any(), any(), any(), any(Pageable.class), any(Locale.class)))
            .thenReturn(page);

        List<EncounterResponseDTO> result = service.getRecentEncounters(-1, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    @Test
    void getSummary_populatesClinicalCounters() {
        when(encounterRepository.countVisits()).thenReturn(11L);
        when(consultationRepository.count()).thenReturn(22L);
        when(labOrderRepository.count()).thenReturn(33L);
        when(labResultRepository.count()).thenReturn(44L);
        when(labTestDefinitionRepository.count()).thenReturn(55L);
        when(admissionRepository.count()).thenReturn(66L);
        when(prescriptionRepository.count()).thenReturn(77L);
        when(treatmentPlanRepository.count()).thenReturn(88L);
        when(generalReferralRepository.count()).thenReturn(99L);
        when(auditEventLogRepository.findAllByOrderByEventTimestampDesc(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        SuperAdminSummaryDTO result = service.getSummary(10);

        assertThat(result.getTotalEncounters()).isEqualTo(11L);
        assertThat(result.getTotalConsultations()).isEqualTo(22L);
        assertThat(result.getTotalLabOrders()).isEqualTo(33L);
        assertThat(result.getTotalLabResults()).isEqualTo(44L);
        assertThat(result.getTotalLabTestDefinitions()).isEqualTo(55L);
        assertThat(result.getTotalAdmissions()).isEqualTo(66L);
        assertThat(result.getTotalPrescriptions()).isEqualTo(77L);
        assertThat(result.getTotalTreatmentPlans()).isEqualTo(88L);
        assertThat(result.getTotalReferrals()).isEqualTo(99L);
    }

    /**
     * Chip-aware tile counts (super-admin pinned to a single hospital
     * via X-Hospital-Id header) MUST use the hospital-scoped count
     * methods so the dashboard tile matches the corresponding list
     * page (e.g. /consultations). Without this carve-out, the dashboard
     * tile shows the system-wide count while the chip-scoped list
     * shows only the chip's hospital — the "tile=3 / list=0" UX trap
     * the develop-deployment review surfaced.
     */
    @Test
    void getSummary_superAdminChipScoped_usesHospitalScopedCounts() {
        java.util.UUID chip = java.util.UUID.randomUUID();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .superAdmin(true)
                .headerOverridden(true)
                .activeHospitalId(chip)
                .build());

        when(encounterRepository.countVisitsByHospitalId(chip)).thenReturn(1L);
        when(consultationRepository.countByHospital_Id(chip)).thenReturn(2L);
        when(labOrderRepository.countByHospital_Id(chip)).thenReturn(3L);
        when(labResultRepository.countHandledByHospital(chip)).thenReturn(4L);
        when(labTestDefinitionRepository.count()).thenReturn(55L); // catalog stays system-wide
        when(admissionRepository.countByHospital_Id(chip)).thenReturn(6L);
        when(prescriptionRepository.countByHospital_Id(chip)).thenReturn(7L);
        when(treatmentPlanRepository.countByHospital_Id(chip)).thenReturn(8L);
        when(generalReferralRepository.countByHospital_Id(chip)).thenReturn(9L);
        when(auditEventLogRepository.findAllByOrderByEventTimestampDesc(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        SuperAdminSummaryDTO result = service.getSummary(10);

        // Scoped counts (chip-aware path)
        assertThat(result.getTotalEncounters()).isEqualTo(1L);
        assertThat(result.getTotalConsultations()).isEqualTo(2L);
        assertThat(result.getTotalLabOrders()).isEqualTo(3L);
        assertThat(result.getTotalLabResults()).isEqualTo(4L);
        assertThat(result.getTotalAdmissions()).isEqualTo(6L);
        assertThat(result.getTotalPrescriptions()).isEqualTo(7L);
        assertThat(result.getTotalTreatmentPlans()).isEqualTo(8L);
        assertThat(result.getTotalReferrals()).isEqualTo(9L);
        // Reference-data catalog stays system-wide
        assertThat(result.getTotalLabTestDefinitions()).isEqualTo(55L);

        // Crucially, the unscoped count() methods on the clinical
        // repos are NEVER called on the chip path — that would defeat
        // the carve-out and surface the system-wide total in the tile.
        org.mockito.Mockito.verify(encounterRepository, org.mockito.Mockito.never()).count();
        org.mockito.Mockito.verify(consultationRepository, org.mockito.Mockito.never()).count();
        org.mockito.Mockito.verify(prescriptionRepository, org.mockito.Mockito.never()).count();
    }

    /**
     * Super-admin global view (no X-Hospital-Id header → headerOverridden
     * false) AND non-superadmin (empty context) BOTH take the
     * system-wide {@code count()} path. The chip-aware short-circuit
     * fires only on the {@code (isSuperAdmin && isHeaderOverridden)}
     * conjunction.
     */
    @Test
    void getSummary_superAdminGlobalView_usesSystemWideCount() {
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .superAdmin(true)
                .headerOverridden(false) // global view — no chip
                .build());

        when(consultationRepository.count()).thenReturn(99L);
        when(encounterRepository.countVisits()).thenReturn(11L);
        when(admissionRepository.count()).thenReturn(66L);
        when(labOrderRepository.count()).thenReturn(33L);
        when(labResultRepository.count()).thenReturn(44L);
        when(labTestDefinitionRepository.count()).thenReturn(55L);
        when(prescriptionRepository.count()).thenReturn(77L);
        when(treatmentPlanRepository.count()).thenReturn(88L);
        when(generalReferralRepository.count()).thenReturn(99L);
        when(auditEventLogRepository.findAllByOrderByEventTimestampDesc(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        SuperAdminSummaryDTO result = service.getSummary(10);

        assertThat(result.getTotalConsultations()).isEqualTo(99L);
        // The chip-scoped count methods MUST NOT be invoked on the
        // global path.
        org.mockito.Mockito.verify(consultationRepository, org.mockito.Mockito.never())
            .countByHospital_Id(any());
        org.mockito.Mockito.verify(encounterRepository, org.mockito.Mockito.never())
            .countVisitsByHospitalId(any());
        org.mockito.Mockito.verify(labResultRepository, org.mockito.Mockito.never())
            .countHandledByHospital(any());
    }

    @Test
    void getRecentConsultations_delegatesToPagedSuperAdminQuery() {
        when(consultationService.getRecentForSuperAdmin(any(Pageable.class)))
            .thenReturn(List.of(new ConsultationResponseDTO(), new ConsultationResponseDTO()));

        List<ConsultationResponseDTO> result = service.getRecentConsultations(2);
        assertThat(result).hasSize(2);
    }

    @Test
    void getRecentPrescriptions_queriesRepositoryDirectly() {
        // PR review fix: getRecentPrescriptions now hits the repository
        // directly (PrescriptionMapper) rather than going through
        // PrescriptionService.list — the service enforces the active
        // hospital scope, which produced a count-vs-content mismatch on
        // the super-admin dashboard (summary count was system-wide via
        // prescriptionRepository.count(); the list was filtered).
        com.example.hms.model.Prescription pres = new com.example.hms.model.Prescription();
        when(prescriptionRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(pres)));
        when(prescriptionMapper.toResponseDTO(pres)).thenReturn(new PrescriptionResponseDTO());

        List<PrescriptionResponseDTO> result = service.getRecentPrescriptions(5, Locale.ENGLISH);
        assertThat(result).hasSize(1);
        org.mockito.Mockito.verify(prescriptionService, org.mockito.Mockito.never())
            .list(any(), any(), any(), any(), any(Pageable.class), any());
    }

    @Test
    void getRecentReferrals_delegatesToPagedSuperAdminQuery() {
        when(generalReferralService.getRecentForSuperAdmin(any(Pageable.class)))
            .thenReturn(List.of(new GeneralReferralResponseDTO()));

        List<GeneralReferralResponseDTO> result = service.getRecentReferrals(1);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentLabResults_delegatesToPaged() {
        Page<LabResultResponseDTO> page = new PageImpl<>(List.of(LabResultResponseDTO.builder().build()));
        when(labResultService.getLabResultsPage(any(Pageable.class), any(Locale.class))).thenReturn(page);

        List<LabResultResponseDTO> result = service.getRecentLabResults(5, Locale.ENGLISH);
        assertThat(result).hasSize(1);
    }

    /** QA D5020 (class of D4152): the platform dashboard is an administrator's screen: no result value. */
    @Test
    void d5020_recentLabResultsCarryNoValue() {
        LabResultResponseDTO clinical = LabResultResponseDTO.builder().labTestName("Kaliémie")
            .resultValue("6.9").resultUnit("mmol/L").severityFlag("CRITICAL").notes("n").build();
        when(labResultService.getLabResultsPage(any(Pageable.class), any(Locale.class)))
            .thenReturn(new PageImpl<>(List.of(clinical)));

        assertThat(service.getRecentLabResults(5, Locale.ENGLISH)).singleElement().satisfies(r -> {
            assertThat(r.getResultValue()).isNull();
            assertThat(r.getResultUnit()).isNull();
            assertThat(r.getSeverityFlag()).isNull();
            assertThat(r.getNotes()).isNull();
            assertThat(r.getLabTestName()).isEqualTo("Kaliémie");
        });
    }

    @Test
    void getRecentLabOrders_queriesRepositoryDirectlySorted() {
        LabOrder lo = new LabOrder();
        when(labOrderRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(lo)));
        when(labOrderMapper.toLabOrderResponseDTO(lo)).thenReturn(new LabOrderResponseDTO());

        List<LabOrderResponseDTO> result = service.getRecentLabOrders(2, Locale.ENGLISH);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentLabTestDefinitions_delegatesToSearch() {
        Page<LabTestDefinitionResponseDTO> page = new PageImpl<>(List.of(new LabTestDefinitionResponseDTO()));
        when(labTestDefinitionService.search(any(), any(), any(), any(), any(), any(Pageable.class)))
            .thenReturn(page);

        List<LabTestDefinitionResponseDTO> result = service.getRecentLabTestDefinitions(5);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentAdmissions_queriesRepositoryDirectlySorted() {
        Admission ad = new Admission();
        when(admissionRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(ad)));
        when(admissionMapper.toResponseDTO(ad)).thenReturn(new AdmissionResponseDTO());

        List<AdmissionResponseDTO> result = service.getRecentAdmissions(1);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRecentTreatmentPlans_delegatesToListAll() {
        Page<TreatmentPlanResponseDTO> page = new PageImpl<>(List.of(new TreatmentPlanResponseDTO()));
        when(treatmentPlanService.listAll(any(), any(Pageable.class))).thenReturn(page);

        List<TreatmentPlanResponseDTO> result = service.getRecentTreatmentPlans(5);
        assertThat(result).hasSize(1);
    }

    @Test
    void sanitizeLimit_clampsAtMax() {
        // The max-cap branch in sanitizeLimit(requested, default=20, max=100)
        // must return 100 for any value above that. Prove it by capturing the
        // Pageable that flows into treatmentPlanService and asserting its
        // page size — Sonar S2701 / S2699 (literal-as-assertion / no
        // assertion) guard against the previous `assertThat(true).isTrue()`
        // shape.
        when(treatmentPlanService.listAll(any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        service.getRecentTreatmentPlans(10_000);

        org.mockito.ArgumentCaptor<Pageable> captor =
            org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(treatmentPlanService).listAll(any(), captor.capture());
        assertThat(captor.getValue().getPageSize())
            .as("requested limit 10_000 must be clamped to the max cap (100)")
            .isEqualTo(100);
    }

    /* ────────────────────────────────────────────────────────────────────
     * Sort-field regression suite (Copilot review on commit 2678681f).
     *
     * Every getRecent* method must sort by a CLINICAL timestamp (when
     * the event happened to the patient), not the row's `createdAt`
     * (when the database row was inserted). Backfilled / migrated /
     * late-edited rows would otherwise masquerade as the newest
     * activity. `createdAt` is retained as the secondary tiebreaker so
     * rows missing the primary timestamp still land in a stable order.
     *
     * These tests capture the `Pageable` argument the service hands to
     * its downstream collaborator and assert the sort orders by name.
     * If a future refactor silently flips the sort back to `createdAt`
     * the assertion fails loudly.
     * ──────────────────────────────────────────────────────────────────── */

    private static void assertSortOrdersStartWith(
        org.springframework.data.domain.Pageable pageable,
        String... expectedFieldsInOrder
    ) {
        org.springframework.data.domain.Sort sort = pageable.getSort();
        assertThat(sort.isSorted()).as("Pageable.sort").isTrue();
        java.util.List<String> actual = sort.stream()
            .map(o -> o.getProperty() + ":" + o.getDirection())
            .toList();
        java.util.List<String> expected = java.util.Arrays.stream(expectedFieldsInOrder)
            .map(f -> f + ":DESC")
            .toList();
        assertThat(actual).as("sort orders").containsExactly(expected.toArray(new String[0]));
    }

    @Test
    void getRecentEncounters_sortsByEncounterDateThenCreatedAt() {
        when(encounterService.list(any(), any(), any(), any(), any(), any(), any(Pageable.class), any()))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentEncounters(5, Locale.ENGLISH);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(encounterService)
            .list(any(), any(), any(), any(), any(), any(), captor.capture(), any());
        assertSortOrdersStartWith(captor.getValue(), "encounterDate", "createdAt");
    }

    @Test
    void getRecentLabOrders_sortsByOrderDatetimeThenCreatedAt() {
        when(labOrderRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentLabOrders(5, Locale.ENGLISH);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(labOrderRepository).findAll(captor.capture());
        assertSortOrdersStartWith(captor.getValue(), "orderDatetime", "createdAt");
    }

    @Test
    void getRecentLabResults_sortsByResultDateThenCreatedAt() {
        when(labResultService.getLabResultsPage(any(Pageable.class), any()))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentLabResults(5, Locale.ENGLISH);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(labResultService).getLabResultsPage(captor.capture(), any());
        assertSortOrdersStartWith(captor.getValue(), "resultDate", "createdAt");
    }

    @Test
    void getRecentAdmissions_sortsByAdmissionDateTimeThenCreatedAt() {
        when(admissionRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentAdmissions(5);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(admissionRepository).findAll(captor.capture());
        assertSortOrdersStartWith(captor.getValue(), "admissionDateTime", "createdAt");
    }

    @Test
    void getRecentTreatmentPlans_sortsByTimelineStartDateThenCreatedAt() {
        when(treatmentPlanService.listAll(any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentTreatmentPlans(5);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(treatmentPlanService).listAll(any(), captor.capture());
        assertSortOrdersStartWith(captor.getValue(), "timelineStartDate", "createdAt");
    }

    @Test
    void getRecentReferrals_sortsBySubmittedAtThenCreatedAt() {
        when(generalReferralService.getRecentForSuperAdmin(any(Pageable.class)))
            .thenReturn(java.util.List.of());

        service.getRecentReferrals(5);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(generalReferralService).getRecentForSuperAdmin(captor.capture());
        assertSortOrdersStartWith(captor.getValue(), "submittedAt", "createdAt");
    }

    @Test
    void getRecentPrescriptions_sortsByCreatedAtIntentionally() {
        // Prescriptions stay on `createdAt` because that IS the clinical
        // write event for this entity (no separate clinical-time field
        // is universally populated). Lock the choice with a test so a
        // future "consistency" refactor doesn't silently change it.
        when(prescriptionRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of()));

        service.getRecentPrescriptions(5, Locale.ENGLISH);

        org.mockito.ArgumentCaptor<Pageable> captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(prescriptionRepository).findAll(captor.capture());
        assertSortOrdersStartWith(captor.getValue(), "createdAt");
    }

    /**
     * F5 — getRecentActivity must compose all 9 per-feed methods and
     * return a {@link com.example.hms.payload.dto.RecentActivityDTO}
     * whose lists are exactly the per-feed results (no reordering, no
     * silent dedup, no cross-talk between feeds). We use distinct
     * single-row stubs so a wrong assignment shows up immediately.
     */
    @Test
    void getRecentActivity_composesAllNineFeedsIntoOneBundle() {
        // Encounters
        EncounterResponseDTO enc = new EncounterResponseDTO();
        when(encounterService.list(any(), any(), any(), any(), any(), any(), any(Pageable.class), any()))
            .thenReturn(new PageImpl<>(java.util.List.of(enc)));
        // Consultations
        ConsultationResponseDTO con = new ConsultationResponseDTO();
        when(consultationService.getRecentForSuperAdmin(any(Pageable.class)))
            .thenReturn(java.util.List.of(con));
        // Lab orders
        LabOrder labOrder = new LabOrder();
        when(labOrderRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of(labOrder)));
        LabOrderResponseDTO labOrderDto = new LabOrderResponseDTO();
        when(labOrderMapper.toLabOrderResponseDTO(labOrder)).thenReturn(labOrderDto);
        // Lab results
        LabResultResponseDTO labResult = LabResultResponseDTO.builder().id("r-1").labTestName("Kaliémie").build();
        when(labResultService.getLabResultsPage(any(Pageable.class), any()))
            .thenReturn(new PageImpl<>(java.util.List.of(labResult)));
        // Lab test definitions
        LabTestDefinitionResponseDTO testDef = new LabTestDefinitionResponseDTO();
        when(labTestDefinitionService.search(any(), any(), any(), any(), any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of(testDef)));
        // Admissions
        Admission adm = new Admission();
        when(admissionRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of(adm)));
        AdmissionResponseDTO admDto = new AdmissionResponseDTO();
        when(admissionMapper.toResponseDTO(adm)).thenReturn(admDto);
        // Prescriptions — repository + mapper (post-PR-review fix, see
        // getRecentPrescriptions_queriesRepositoryDirectly above).
        com.example.hms.model.Prescription pres = new com.example.hms.model.Prescription();
        when(prescriptionRepository.findAll(any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of(pres)));
        PrescriptionResponseDTO presDto = new PrescriptionResponseDTO();
        when(prescriptionMapper.toResponseDTO(pres)).thenReturn(presDto);
        // Treatment plans
        TreatmentPlanResponseDTO planDto = new TreatmentPlanResponseDTO();
        when(treatmentPlanService.listAll(any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(java.util.List.of(planDto)));
        // Referrals
        GeneralReferralResponseDTO refDto = new GeneralReferralResponseDTO();
        when(generalReferralService.getRecentForSuperAdmin(any(Pageable.class)))
            .thenReturn(java.util.List.of(refDto));

        var bundle = service.getRecentActivity(20, Locale.ENGLISH);

        // Each feed contributes exactly its stubbed row; no cross-talk.
        assertThat(bundle.getEncounters()).containsExactly(enc);
        assertThat(bundle.getConsultations()).containsExactly(con);
        assertThat(bundle.getLabOrders()).containsExactly(labOrderDto);
        // QA D5020: the platform dashboard carries the administrator's copy of each result (no value).
        assertThat(bundle.getLabResults()).singleElement().satisfies(r -> {
            assertThat(r.getId()).isEqualTo("r-1");
            assertThat(r.getLabTestName()).isEqualTo("Kaliémie");
        });
        assertThat(bundle.getLabTestDefinitions()).containsExactly(testDef);
        assertThat(bundle.getAdmissions()).containsExactly(admDto);
        assertThat(bundle.getPrescriptions()).containsExactly(presDto);
        assertThat(bundle.getTreatmentPlans()).containsExactly(planDto);
        assertThat(bundle.getReferrals()).containsExactly(refDto);
    }
    @Test
    void recentFeeds_applyVerifiedPinBeforeLimiting_withoutRequiringStaffMembership() {
        var hospitalId = java.util.UUID.randomUUID();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .superAdmin(true).headerOverridden(true).activeHospitalId(hospitalId).build());
        try {
            when(admissionRepository.findByHospital_Id(eq(hospitalId), any(Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());
            when(labOrderRepository.findByHospital_Id(eq(hospitalId), any(Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());
            when(prescriptionRepository.findByHospital_Id(eq(hospitalId), any(Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());
            when(treatmentPlanService.listByHospital(eq(hospitalId), isNull(), any(Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());
            when(encounterService.list(isNull(), isNull(), eq(hospitalId), isNull(), isNull(), isNull(), any(Pageable.class), eq(Locale.ENGLISH)))
                .thenReturn(org.springframework.data.domain.Page.empty());
            service.getRecentAdmissions(3);
            service.getRecentLabOrders(3, Locale.ENGLISH);
            service.getRecentPrescriptions(3, Locale.ENGLISH);
            service.getRecentTreatmentPlans(3);
            service.getRecentEncounters(3, Locale.ENGLISH);
            verify(admissionRepository, never()).findAll(any(Pageable.class));
            verify(labOrderRepository, never()).findAll(any(Pageable.class));
            verify(prescriptionRepository, never()).findAll(any(Pageable.class));
            verify(treatmentPlanService, never()).listAll(any(), any(Pageable.class));
            verify(admissionRepository).findByHospital_Id(eq(hospitalId), argThat(page -> page.getPageSize() == 3));
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

}
