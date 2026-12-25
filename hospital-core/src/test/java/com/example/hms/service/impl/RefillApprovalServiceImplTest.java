package com.example.hms.service.impl;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.portal.MedicationRefillResponseDTO;
import com.example.hms.payload.dto.portal.RefillDecisionRequestDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.Spy;
import org.springframework.context.MessageSource;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.service.i18n.PatientLocaleResolver;
import java.util.Locale;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
@DisplayName("RefillApprovalServiceImpl")
class RefillApprovalServiceImplTest {

    @Mock private RefillRequestRepository refillRequestRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private StaffRepository staffRepository;
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS) private com.example.hms.service.RenderingNotificationService notificationService;
    @Mock private ControllerAuthUtils authUtils;
    @Mock private RoleValidator roleValidator;
    @Mock private Authentication auth;
    @Mock private PatientLocaleResolver patientLocaleResolver;
    @Spy private MessageSource messageSource = TestMessageSources.bundles();

    @Mock private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;

    /** QA D792: real, over a mocked stay history, so the guard applies the rule itself. */
    private final com.example.hms.repository.AdmissionRepository admissionRepository;
    @Spy private com.example.hms.service.EndedStayOrderGuard endedStayOrders;

    /** The guard needs its repository before Mockito spies and injects the fields, so both arrive here. */
    RefillApprovalServiceImplTest(@Mock com.example.hms.repository.AdmissionRepository admissionRepository) {
        this.admissionRepository = admissionRepository;
        this.endedStayOrders = new com.example.hms.service.EndedStayOrderGuard(admissionRepository);
    }

    @Spy private java.time.Clock clock = java.time.Clock.systemDefaultZone();

    /** QA R117 RT-K: the checks of an approval, and the order shown to the prescriber. */
    @Mock private com.example.hms.service.pharmacy.RenewalSafetyChecks renewalChecks;

    @InjectMocks private RefillApprovalServiceImpl service;

    private UUID userId;
    private UUID staffId;
    private UUID refillId;
    private UUID prescriptionId;
    private Patient patient;
    private Staff prescriber;
    private Prescription prescription;

    @BeforeEach
    void setUp() {
        // The decision body is rendered in the PATIENT's language; these
        // fixtures read it in English so the wording assertions stay literal.
        lenient().when(patientLocaleResolver.resolve(any(), any())).thenReturn(Locale.ENGLISH);
        userId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        refillId = UUID.randomUUID();
        prescriptionId = UUID.randomUUID();

        User patientUser = new User();
        patientUser.setUsername("alice.patient");
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setUser(patientUser);
        patient.setFirstName("Alice");
        patient.setLastName("Patient");

        prescriber = new Staff();
        prescriber.setId(staffId);

        prescription = new Prescription();
        prescription.setId(prescriptionId);
        prescription.setMedicationName("Metformin 500mg");
        prescription.setStaff(prescriber);
        prescription.setPatient(patient);
        // The realistic starting point for a refill request: the original fill
        // has been collected, so the prescription sits in a terminal state that
        // the pharmacist work queue no longer shows.
        prescription.setStatus(PrescriptionStatus.DISPENSED);
        prescription.setRefillsAllowed(3);
        prescription.setRefillsRemaining(2);
        prescription.setRefillsUsed(0);
        // Policy rule 1: the prescription has a hospital, and the caller of the prescriber tests is an authorised
        // prescriber there (a physician: every list).
        prescribingHospitalId = UUID.randomUUID();
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(prescribingHospitalId);
        prescription.setHospital(hospital);
        lenient().when(roleValidator.canApproveRenewal(eq(userId), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(true);
        // The prescriber decides acting at the prescription's own hospital.
        lenient().when(roleValidator.getCurrentHospitalId()).thenReturn(prescribingHospitalId);
    }

    private UUID prescribingHospitalId;

    private RefillRequest pendingRefill() {
        RefillRequest r = new RefillRequest();
        r.setId(refillId);
        r.setPatient(patient);
        r.setPrescription(prescription);
        r.setStatus(RefillStatus.REQUESTED);
        r.setPreferredPharmacy("CVS");
        r.setPatientNotes("running low");
        r.setCreatedAt(LocalDateTime.now());
        r.setUpdatedAt(LocalDateTime.now());
        return r;
    }

    private void stubStaffResolution() {
        com.example.hms.model.Hospital here = new com.example.hms.model.Hospital();
        here.setId(prescribingHospitalId);
        prescriber.setHospital(here);
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(prescriber));
    }

    @Test
    @DisplayName("review of #1788: a prescriber answers what they prescribed here under a record since moved; nobody else does")
    void thePersonWhoPrescribedAnswersWhicheverRecordDid() {
        com.example.hms.model.User account = new com.example.hms.model.User();
        account.setId(userId);
        Staff moved = new Staff();
        moved.setId(UUID.randomUUID());
        moved.setUser(account);
        prescription.setStaff(moved);
        stubStaffResolution();
        RefillRequest refill = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(refill));
        lenient().when(refillRequestRepository.save(any())).thenAnswer(saved -> saved.getArgument(0));
        RefillDecisionRequestDTO decision = new RefillDecisionRequestDTO();
        decision.setProviderNotes("Vu en consultation");

        service.reject(auth, refillId, decision);
        assertThat(refill.getStatus()).isEqualTo(RefillStatus.DENIED);

        refill.setStatus(RefillStatus.REQUESTED);
        com.example.hms.model.User colleague = new com.example.hms.model.User();
        colleague.setId(UUID.randomUUID());
        moved.setUser(colleague);
        assertThatThrownBy(() -> service.reject(auth, refillId, decision))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @Test
    @DisplayName("review of #1807: with no staff record at the hospital acted at, the list, the count and the decision are of that hospital")
    void withoutARecordHereTheirRequestsHereAreStillTheirs() {
        com.example.hms.model.User account = new com.example.hms.model.User();
        account.setId(userId);
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        prescriber.setUser(account);
        prescriber.setHospital(elsewhere);
        stubStaffResolution();
        when(staffRepository.findByUserIdAndHospitalId(userId, prescribingHospitalId)).thenReturn(Optional.empty());
        Pageable pageable = PageRequest.of(0, 10);
        RefillRequest refill = pendingRefill();
        when(refillRequestRepository.findByPrescription_Staff_Id(staffId, prescribingHospitalId, pageable))
            .thenReturn(new PageImpl<>(List.of(refill)));
        when(refillRequestRepository.countByPrescription_Staff_IdAndStatus(staffId, prescribingHospitalId, RefillStatus.REQUESTED))
            .thenReturn(1L);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(refill));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(saved -> saved.getArgument(0));
        com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(userId, prescribingHospitalId);
        try {
            assertThat(service.listForProvider(auth, null, pageable).getContent()).hasSize(1);
            assertThat(service.countPendingForProvider(auth)).isEqualTo(1L);
            service.approve(auth, refillId, null);
            assertThat(refill.getStatus()).isEqualTo(RefillStatus.APPROVED);

            refill.setStatus(RefillStatus.REQUESTED);
            when(roleValidator.canApproveRenewal(eq(userId), eq(prescribingHospitalId), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(false);
            assertThatThrownBy(() -> service.approve(auth, refillId, null)).as("no prescribing role here")
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        } finally {
            com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        }
    }

    @Test
    @DisplayName("approve — flips REQUESTED to APPROVED, persists notes, notifies patient")
    void approve_happyPath() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        RefillDecisionRequestDTO decision = RefillDecisionRequestDTO.builder()
                .providerNotes("Approved — pick up by Friday")
                .build();

        MedicationRefillResponseDTO result = service.approve(auth, refillId, decision);

        assertThat(result.getStatus()).isEqualTo("APPROVED");
        assertThat(result.getProviderNotes()).isEqualTo("Approved — pick up by Friday");
        verify(notificationService).created(anyString(), eq("alice.patient"), eq("MEDICATION_REFILL"));
    }

    @Test
    @DisplayName("QA R117 RT-K: an approval runs the prescribing checks, with what the prescriber sent back, before any fill is released")
    void anApprovalRunsThePrescribingChecksFirst() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        RefillDecisionRequestDTO decision = RefillDecisionRequestDTO.builder()
                .checksToken("renewal:abc").checksReason("Bénéfice supérieur au risque, surveillance prévue").build();

        service.approve(auth, refillId, decision);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(renewalChecks, prescriptionRepository);
        order.verify(renewalChecks).requirePassed(refillId, prescription, userId, "renewal:abc",
                "Bénéfice supérieur au risque, surveillance prévue");
        order.verify(prescriptionRepository).save(prescription);
    }

    @Test
    @DisplayName("QA R117 RT-K: findings not acknowledged refuse the approval: the request stays open and no fill is released")
    void findingsNotAcknowledgedLeaveTheRequestOpen() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        org.mockito.Mockito.doThrow(new com.example.hms.cdshooks.CdsCriticalBlockException("read these first", List.of(),
                com.example.hms.service.pharmacy.RenewalSafetyChecks.FIELD))
            .when(renewalChecks).requirePassed(eq(refillId), eq(prescription), eq(userId), any(), any());

        assertThatThrownBy(() -> service.approve(auth, refillId, new RefillDecisionRequestDTO()))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);

        assertThat(pending.getStatus()).isEqualTo(RefillStatus.REQUESTED);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        assertThat(prescription.getRefillsUsed()).isZero();
        verify(prescriptionRepository, never()).save(any());
        verify(refillRequestRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA R117 RT-K: a refusal or a hold runs no prescribing check")
    void aRefusalOrAHoldRunsNoCheck() {
        stubStaffResolution();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        RefillDecisionRequestDTO decision = RefillDecisionRequestDTO.builder().providerNotes("À revoir en consultation").build();

        service.pause(auth, refillId, decision);
        service.reject(auth, refillId, decision);

        verify(renewalChecks, never()).requirePassed(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("QA R117 RT-K: the prescriber's open request carries the original order; a decided one and the pharmacy's view do not")
    void theOriginalOrderIsShownToThePrescriberOfAnOpenRequestOnly() {
        stubStaffResolution();
        com.example.hms.payload.dto.prescription.RenewalOrderContextDTO context =
            com.example.hms.payload.dto.prescription.RenewalOrderContextDTO.builder()
                .dosage("500 mg").frequency("2 fois par jour").otherActiveOrders(1).build();
        when(renewalChecks.contextOf(eq(prescription), any())).thenReturn(context);
        RefillRequest open = pendingRefill();
        RefillRequest decided = pendingRefill();
        decided.setStatus(RefillStatus.DENIED);
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findByPrescription_Staff_Id(eq(staffId), any(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(open, decided)));

        List<MedicationRefillResponseDTO> rows = service.listForProvider(auth, null, pageable).getContent();
        assertThat(rows.get(0).getOrder()).isSameAs(context);
        assertThat(rows.get(1).getOrder()).as("a decided request").isNull();

        when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
        when(roleValidator.hasAnyAuthority("DOCTOR", "NURSE", "MIDWIFE")).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(prescribingHospitalId);
        when(refillRequestRepository.findByPrescription_Hospital_Id(prescribingHospitalId, pageable))
                .thenReturn(new PageImpl<>(List.of(open)));
        assertThat(service.listForProvider(auth, null, pageable).getContent().get(0).getOrder())
                .as("the pharmacy's view of the queue").isNull();
        verify(renewalChecks, org.mockito.Mockito.times(1)).contextOf(any(), any());
    }

    @Test
    @DisplayName("QA D1276: each refill names its patient, with the MRN of the prescribing hospital only")
    void theQueueNamesThePatientWithTheMrnOfThePrescribingHospital() {
        com.example.hms.model.Hospital here = new com.example.hms.model.Hospital();
        here.setId(UUID.randomUUID());
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        prescription.setHospital(here);
        com.example.hms.model.PatientHospitalRegistration other = new com.example.hms.model.PatientHospitalRegistration();
        other.setHospital(elsewhere);
        other.setId(UUID.randomUUID());
        other.setMrn("OTH0001");
        other.setActive(true);
        com.example.hms.model.PatientHospitalRegistration local = new com.example.hms.model.PatientHospitalRegistration();
        local.setHospital(here);
        local.setId(UUID.randomUUID());
        local.setMrn("CHW0042");
        local.setActive(true);
        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(other, local)));
        when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(here.getId());
        when(refillRequestRepository.findByPrescription_Hospital_IdAndStatus(eq(here.getId()), eq(RefillStatus.REQUESTED),
            any())).thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(pendingRefill())));

        MedicationRefillResponseDTO card = service.listForProvider(auth, RefillStatus.REQUESTED,
            org.springframework.data.domain.PageRequest.of(0, 20)).getContent().get(0);

        assertThat(card.getPatientName()).isEqualTo("Alice Patient");
        assertThat(card.getPatientMrn()).isEqualTo("CHW0042");
        assertThat(card.isPharmacyView()).as("policy rule 1: a pharmacist reads the pharmacy's steps, never a decision")
            .isTrue();
        prescription.setHospital(null);
        assertThat(RefillApprovalServiceImpl.mrnAtPrescribingHospital(pendingRefill()))
            .as("no hospital, no MRN: never another hospital's").isNull();
    }

    @Test
    @DisplayName("reject — flips REQUESTED to DENIED")
    void reject_happyPath() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        MedicationRefillResponseDTO result = service.reject(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Discontinued — see clinic").build());

        assertThat(result.getStatus()).isEqualTo("DENIED");
        verify(notificationService).created(anyString(), eq("alice.patient"), eq("MEDICATION_REFILL"));
    }

    @Test
    @DisplayName("approve — rejects when refill is not REQUESTED")
    void approve_rejectsAlreadyDecided() {
        stubStaffResolution();
        RefillRequest decided = pendingRefill();
        decided.setStatus(RefillStatus.APPROVED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(decided));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.notPending");
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("approve — rejects another doctor's prescription")
    void approve_rejectsForeignPrescription() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        Staff someoneElse = new Staff();
        someoneElse.setId(UUID.randomUUID());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(someoneElse));
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));

        // QA D4904 (r82): the second doctor reads who may decide, never a bare « Accès refusé ».
        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                .hasMessage("patient.refill.decision.notOwnPrescription");
    }

    // ── QA D3301 (r70): the designated cover of a prescriber who is no longer active ─────────

    /** The caller heads the prescriber's department at the prescribing hospital; the prescriber has an account. */
    private Staff theCallerHeadsThePrescribersDepartment() {
        User prescriberUser = new User();
        prescriberUser.setId(UUID.randomUUID());
        prescriberUser.setUsername("dr.prescriber");
        prescriber.setUser(prescriberUser);
        User coverUser = new User();
        coverUser.setId(userId);
        coverUser.setUsername("dr.head");
        Staff cover = new Staff();
        cover.setId(UUID.randomUUID());
        cover.setUser(coverUser);
        cover.setHospital(prescription.getHospital());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());
        department.setHeadOfDepartment(cover);
        prescriber.setDepartment(department);
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(cover));
        // The caller acts at the prescribing hospital, where this staff record is theirs.
        lenient().when(roleValidator.getCurrentHospitalId()).thenReturn(prescribingHospitalId);
        lenient().when(staffRepository.findByUserIdAndHospitalId(userId, prescribingHospitalId))
                .thenReturn(Optional.of(cover));
        // The prescriber still answers unless a test says otherwise.
        lenient().when(roleValidator.canApproveRenewal(prescriberUser.getId(), prescribingHospitalId, false))
                .thenReturn(true);
        return cover;
    }

    @Test
    @DisplayName("D3301: the head of the department answers the request of a prescriber who is no longer active")
    void theDesignatedCoverDecides() {
        theCallerHeadsThePrescribersDepartment();
        prescriber.setActive(false);
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        MedicationRefillResponseDTO result = service.reject(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Revoir en consultation").build());

        assertThat(result.getStatus()).isEqualTo("DENIED");
        assertThat(pending.getDecidedBy()).isEqualTo(userId);
    }

    @Test
    @DisplayName("D3301: while the prescriber is active, the head of the department is refused like anybody else")
    void theHeadIsNoCoverOfAnActivePrescriber() {
        theCallerHeadsThePrescribersDepartment();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        RefillDecisionRequestDTO refusal = RefillDecisionRequestDTO.builder().providerNotes("non").build();

        assertThatThrownBy(() -> service.reject(auth, refillId, refusal))
                .isInstanceOf(AccessDeniedException.class);
        verify(refillRequestRepository, never()).save(any());
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("D3301: a cover who may not approve a renewal at that hospital is no cover")
    void aCoverWhoMayNotRenewIsRefused() {
        theCallerHeadsThePrescribersDepartment();
        prescriber.setActive(false);
        when(roleValidator.canApproveRenewal(eq(userId), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(false);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        RefillDecisionRequestDTO refusal = RefillDecisionRequestDTO.builder().providerNotes("non").build();

        assertThatThrownBy(() -> service.reject(auth, refillId, refusal))
                .isInstanceOf(AccessDeniedException.class);
        verify(refillRequestRepository, never()).save(any());
    }

    @Test
    @DisplayName("D3301: a cover lists what they answer: their own requests and those of the prescribers they cover, by the routing rule")
    void theCoverListsWhatTheyAnswer() {
        Staff cover = theCallerHeadsThePrescribersDepartment();
        prescriber.setActive(false);
        when(staffRepository.findInDepartmentsHeadedBy(cover.getId(), prescribingHospitalId))
                .thenReturn(List.of(prescriber));
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findAnsweredBy(any(), any(), any(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(pendingRefill())));

        assertThat(service.listForProvider(auth, RefillStatus.REQUESTED, pageable).getContent()).hasSize(1);

        org.mockito.ArgumentCaptor<java.util.Collection<UUID>> prescribers =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        org.mockito.ArgumentCaptor<java.util.Collection<RefillStatus>> statuses =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(refillRequestRepository).findAnsweredBy(prescribers.capture(), eq(prescribingHospitalId), statuses.capture(), eq(pageable));
        assertThat(prescribers.getValue()).containsExactlyInAnyOrder(cover.getId(), prescriber.getId());
        assertThat(statuses.getValue()).containsExactly(RefillStatus.REQUESTED);
        verify(refillRequestRepository, never()).findByPrescription_Staff_IdAndStatus(any(), any(), any(), any());
    }

    @Test
    @DisplayName("D3301: while every prescriber of the department answers, the head lists their own requests only")
    void aHeadWithNobodyToCoverListsTheirOwn() {
        Staff cover = theCallerHeadsThePrescribersDepartment();
        when(staffRepository.findInDepartmentsHeadedBy(cover.getId(), prescribingHospitalId))
                .thenReturn(List.of(prescriber));
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findByPrescription_Staff_IdAndStatus(eq(cover.getId()), eq(prescribingHospitalId), eq(RefillStatus.REQUESTED), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of()));

        service.listForProvider(auth, RefillStatus.REQUESTED, pageable);

        verify(refillRequestRepository, never()).findAnsweredBy(any(), any(), any(), any());
    }

    @Test
    @DisplayName("review of #1290: a prescriber whose assignment was deactivated may no longer renew there: the head decides in their place")
    void aPrescriberWhoMayNoLongerRenewIsCovered() {
        theCallerHeadsThePrescribersDepartment();
        when(roleValidator.canApproveRenewal(prescriber.getUser().getId(), prescribingHospitalId, false))
                .thenReturn(false);
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        MedicationRefillResponseDTO result = service.reject(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Revoir en consultation").build());

        assertThat(result.getStatus()).isEqualTo("DENIED");
    }

    @Test
    @DisplayName("review of #1290: the cover's staff record is the one at the hospital they act at, not the account's first")
    void theCoversRecordIsTheOneAtTheActingHospital() {
        Staff cover = theCallerHeadsThePrescribersDepartment();
        prescriber.setActive(false);
        // The account's first staff row is at another hospital; the head's row is the second.
        Staff elsewhere = new Staff();
        elsewhere.setId(UUID.randomUUID());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(elsewhere));
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.reject(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Revoir").build()).getStatus()).isEqualTo("DENIED");

        // Acting at another hospital, the request is not there to decide: it answers as an unknown one.
        when(roleValidator.getCurrentHospitalId()).thenReturn(UUID.randomUUID());
        pending.setStatus(RefillStatus.REQUESTED);
        RefillDecisionRequestDTO refusal = RefillDecisionRequestDTO.builder().providerNotes("non").build();
        assertThatThrownBy(() -> service.reject(auth, refillId, refusal))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("a request of another hospital answers exactly as an unknown id, for every decision")
    void aRequestOfAnotherHospitalAnswersAsAnUnknownOne() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        Staff someoneElse = new Staff();
        someoneElse.setId(UUID.randomUUID());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(someoneElse));
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        UUID unknown = UUID.randomUUID();
        when(refillRequestRepository.findById(unknown)).thenReturn(Optional.empty());
        when(roleValidator.getCurrentHospitalId()).thenReturn(UUID.randomUUID());

        Throwable foreign = org.assertj.core.api.Assertions.catchThrowable(() -> service.approve(auth, refillId, null));
        Throwable missing = org.assertj.core.api.Assertions.catchThrowable(() -> service.approve(auth, unknown, null));
        assertThat(foreign).isInstanceOf(ResourceNotFoundException.class);
        assertThat(missing).isInstanceOf(ResourceNotFoundException.class);
        assertThat(((ResourceNotFoundException) foreign).getMessageKey())
                .isEqualTo(((ResourceNotFoundException) missing).getMessageKey());
        RefillDecisionRequestDTO notes = RefillDecisionRequestDTO.builder().providerNotes("Revoir").build();
        assertThatThrownBy(() -> service.pause(auth, refillId, notes)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.reject(auth, refillId, notes)).isInstanceOf(ResourceNotFoundException.class);
        verify(refillRequestRepository, never()).save(any());
    }

    @Test
    @DisplayName("approve — 404 when refill not found")
    void approve_notFound() {
        stubStaffResolution();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("listForProvider — delegates to status-filtered query when status given")
    void listForProvider_filtered() {
        stubStaffResolution();
        Pageable pageable = PageRequest.of(0, 10);
        Page<RefillRequest> page = new PageImpl<>(List.of(pendingRefill()));
        when(refillRequestRepository.findByPrescription_Staff_IdAndStatus(eq(staffId), eq(prescribingHospitalId), eq(RefillStatus.REQUESTED), eq(pageable)))
                .thenReturn(page);

        Page<MedicationRefillResponseDTO> result =
                service.listForProvider(auth, RefillStatus.REQUESTED, pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getStatus()).isEqualTo("REQUESTED");
    }

    @Test
    @DisplayName("listForProvider — without status, returns all the prescriber's refills")
    void listForProvider_all() {
        stubStaffResolution();
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findByPrescription_Staff_Id(eq(staffId), eq(prescribingHospitalId), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(pendingRefill())));

        Page<MedicationRefillResponseDTO> result = service.listForProvider(auth, null, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    @DisplayName("countPendingForProvider — sums REQUESTED count")
    void count_pending() {
        stubStaffResolution();
        when(refillRequestRepository.countByPrescription_Staff_IdAndStatus(eq(staffId), eq(prescribingHospitalId), eq(RefillStatus.REQUESTED)))
                .thenReturn(7L);

        assertThat(service.countPendingForProvider(auth)).isEqualTo(7L);
    }

    @Test
    @DisplayName("pause — defers a REQUESTED refill and relays the reason to the patient")
    void pause_happyPath() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        MedicationRefillResponseDTO result = service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Need an A1c before renewing").build());

        assertThat(result.getStatus()).isEqualTo("PAUSED");
        assertThat(result.getProviderNotes()).isEqualTo("Need an A1c before renewing");

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService)
                .created(message.capture(), eq("alice.patient"), eq("MEDICATION_REFILL"));
        assertThat(message.getValue())
                .contains("en attente")
                .contains("Need an A1c before renewing");
    }

    @Test
    @DisplayName("pause — refuses without a reason, since the patient is told about the hold")
    void pause_requiresReason() {
        assertThatThrownBy(() -> service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("   ").build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.reasonRequired");
        verify(refillRequestRepository, never()).findById(any());
    }

    @Test
    @DisplayName("QA D1315: reject — refuses without a reason, before any lookup, keyed providerNotes")
    void aDenialWithoutAReasonIsRefused_D1315() {
        for (RefillDecisionRequestDTO decision : java.util.Arrays.asList(null, new RefillDecisionRequestDTO(),
                RefillDecisionRequestDTO.builder().providerNotes("  ").build())) {
            assertThatThrownBy(() -> service.reject(auth, refillId, decision))
                    .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                        ex -> assertThat(ex.getFieldErrors()).containsKey("providerNotes"));
        }
        verify(refillRequestRepository, never()).findById(any());
    }

    @Test
    @DisplayName("pause — refuses a null decision body")
    void pause_requiresBody() {
        assertThatThrownBy(() -> service.pause(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.reasonRequired");
    }

    @Test
    @DisplayName("approve — a paused refill can still be approved")
    void approve_fromPaused() {
        stubStaffResolution();
        RefillRequest paused = pendingRefill();
        paused.setStatus(RefillStatus.PAUSED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(paused));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.approve(auth, refillId, null).getStatus()).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("reject — a paused refill can still be denied")
    void reject_fromPaused() {
        stubStaffResolution();
        RefillRequest paused = pendingRefill();
        paused.setStatus(RefillStatus.PAUSED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(paused));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // QA D1315 (assertion changed): a denial now needs its reason.
        assertThat(service.reject(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Arrêté").build()).getStatus()).isEqualTo("DENIED");
    }

    @Test
    @DisplayName("QA D753: approving a CANCELLED refill answers a translated key, not English prose")
    void d753_approveNonPendingUsesTranslatedKey() {
        stubStaffResolution();
        RefillRequest cancelled = pendingRefill();
        cancelled.setStatus(RefillStatus.CANCELLED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(cancelled));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getMessageKey()).isEqualTo("patient.refill.decision.notPending");
                    assertThat(ex.getArgs()).containsExactly("CANCELLED");
                });
    }

    @Test
    @DisplayName("QA D753 guard: every refusal in RefillApprovalServiceImpl is a bundle key present in EN/FR/ES")
    void d753_guard_noProseRefusals() throws Exception {
        String src = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/example/hms/service/impl/RefillApprovalServiceImpl.java"));
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:BusinessException|AccessDeniedException|ResourceNotFoundException)\\(\\s*\"([^\"]*)\"")
                .matcher(src);
        java.util.List<String> keys = new java.util.ArrayList<>();
        while (m.find()) {
            keys.add(m.group(1));
        }
        assertThat(keys).isNotEmpty().allSatisfy(k -> assertThat(k).doesNotContain(" "));
        for (String locale : new String[] {"en", "fr", "es"}) {
            java.util.Properties props = new java.util.Properties();
            try (java.io.Reader r = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of(
                    "src/main/resources/i18n/messages-patient_" + locale + ".properties"))) {
                props.load(r);
            }
            keys.stream().filter(k -> k.startsWith("patient.refill."))
                    .forEach(k -> assertThat(props.getProperty(k)).as(locale + " " + k).isNotBlank());
        }
    }

    @Test
    @DisplayName("pause — refuses to re-pause, which would only re-notify the patient")
    void pause_rejectsAlreadyPaused() {
        stubStaffResolution();
        RefillRequest paused = pendingRefill();
        paused.setStatus(RefillStatus.PAUSED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(paused));

        assertThatThrownBy(() -> service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("still waiting").build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.notPending");
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("pause — refuses a refill already decided")
    void pause_rejectsDecided() {
        stubStaffResolution();
        RefillRequest denied = pendingRefill();
        denied.setStatus(RefillStatus.DENIED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(denied));

        assertThatThrownBy(() -> service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("reconsidering").build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.notPending");
    }

    @Test
    @DisplayName("pause — cannot act on another doctor's prescription")
    void pause_rejectsForeignPrescription() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        Staff someoneElse = new Staff();
        someoneElse.setId(UUID.randomUUID());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(someoneElse));
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));

        assertThatThrownBy(() -> service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("hold").build()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("countPendingForProvider — a paused refill is no longer pending")
    void count_pendingExcludesPaused() {
        stubStaffResolution();
        when(refillRequestRepository.countByPrescription_Staff_IdAndStatus(eq(staffId), eq(prescribingHospitalId), eq(RefillStatus.REQUESTED)))
                .thenReturn(2L);

        assertThat(service.countPendingForProvider(auth)).isEqualTo(2L);
        verify(refillRequestRepository, never())
                .countByPrescription_Staff_IdAndStatus(eq(staffId), eq(prescribingHospitalId), eq(RefillStatus.PAUSED));
    }

    // ── Approval must produce something the pharmacy can dispense ──────
    // Before this, approve() wrote APPROVED and stopped. The prescription
    // stayed DISPENSED — a state the pharmacist work queue excludes — so the
    // patient was told their refill was approved and could not collect it.

    @Test
    @DisplayName("approve — releases the prescription back into the pharmacy work queue")
    void approve_releasesFillToPharmacy() {
        stubStaffResolution();
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approve(auth, refillId, null);

        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        assertThat(prescription.getRefillsRemaining()).isEqualTo(1);
        assertThat(prescription.getRefillsUsed()).isEqualTo(1);
        verify(prescriptionRepository).save(prescription);
    }

    @Test
    @DisplayName("approve — tells the patient the fill went to the pharmacy, never that it is ready (G15)")
    void approve_notifiesPatientToCollect() {
        stubStaffResolution();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approve(auth, refillId, null);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService)
                .created(message.capture(), eq("alice.patient"), eq("MEDICATION_REFILL"));
        // Approval puts the fill back in the pharmacy's queue (SIGNED): nothing
        // has been prepared yet, so "ready to collect" was a false promise that
        // sent patients to a counter with nothing waiting for them.
        assertThat(message.getValue())
                .contains("transmise à la pharmacie pour préparation")
                .doesNotContainIgnoringCase("prête");
    }

    @Test
    @DisplayName("approve — a prescriber may grant a fill past the original allowance")
    void approve_grantsBeyondAllowance() {
        stubStaffResolution();
        // The counter set at prescribing time is spent, but the prescriber
        // deciding this request is the one person entitled to authorize more.
        prescription.setRefillsRemaining(0);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approve(auth, refillId, null);

        assertThat(prescription.getRefillsRemaining()).isZero();
        assertThat(prescription.getRefillsUsed()).isEqualTo(1);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
    }

    @Test
    @DisplayName("approve — refuses a cancelled prescription and leaves the request undecided")
    void approve_refusesCancelledPrescription() {
        stubStaffResolution();
        prescription.setStatus(PrescriptionStatus.CANCELLED);
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .matches(e -> "patient.refill.approveNotRefillable".equals(((com.example.hms.exception.BusinessException) e).getMessageKey()));

        // Review of #1814: no alert is shown, and no reason asked, for an order refused whatever the answer.
        verify(renewalChecks, never()).requirePassed(any(), any(), any(), any(), any());
        // The whole point: never leave a request APPROVED with nothing behind it.
        assertThat(pending.getStatus()).isEqualTo(RefillStatus.REQUESTED);
        verify(refillRequestRepository, never()).save(any(RefillRequest.class));
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("approve — refuses a discontinued prescription")
    void approve_refusesDiscontinuedPrescription() {
        stubStaffResolution();
        prescription.setStatus(PrescriptionStatus.DISCONTINUED);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .matches(e -> "patient.refill.approveNotRefillable".equals(((com.example.hms.exception.BusinessException) e).getMessageKey()));
    }

    @Test
    @DisplayName("QA D719: approve — refuses a refill of a completed controlled substance")
    void approve_refusesControlledSubstance() {
        stubStaffResolution();
        prescription.setStatus(PrescriptionStatus.DISPENSED);
        prescription.setControlledSubstance(true);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .matches(e -> "patient.refill.approveNotRefillable".equals(((com.example.hms.exception.BusinessException) e).getMessageKey()));
    }

    @Test
    @DisplayName("QA D719 re-test: approve — refuses catalog-controlled morphine whose tick is false")
    void approve_refusesCatalogControlledSubstance() {
        stubStaffResolution();
        prescription.setStatus(PrescriptionStatus.DISPENSED);
        prescription.setControlledSubstance(false);
        when(controlledResolver.isControlled(prescription)).thenReturn(true);
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .matches(e -> "patient.refill.approveNotRefillable".equals(((BusinessException) e).getMessageKey()));
    }

    /**
     * QA D792 (#953 review, round 3): approving a refill of a ward order of a
     * discharged stay put it back to SIGNED in the pharmacy work queue, where
     * every action on it is refused (stayEnded) and nothing ends it.
     */
    @Test
    @DisplayName("QA D792: approve — refuses a refill of a ward order of a discharged stay")
    void approve_refusesAWardOrderOfAnEndedStay() {
        stubStaffResolution();
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(UUID.randomUUID());
        prescription.setHospital(hospital);
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospital.getId());
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setId(UUID.randomUUID());
        stay.setHospital(hospital);
        stay.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
        com.example.hms.model.Encounter stayEncounter = new com.example.hms.model.Encounter();
        stayEncounter.setAdmissionId(stay.getId());
        stayEncounter.setEncounterType(com.example.hms.enums.EncounterType.INPATIENT);
        stayEncounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        prescription.setEncounter(stayEncounter);
        when(admissionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospital.getId()))
                .thenReturn(List.of(stay));
        RefillRequest pending = pendingRefill();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.approve(auth, refillId, null))
                .isInstanceOf(BusinessException.class)
                .matches(e -> "patient.refill.approveEndedStayOrder".equals(((BusinessException) e).getMessageKey()));

        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        assertThat(pending.getStatus()).isEqualTo(RefillStatus.REQUESTED);
        verify(prescriptionRepository, never()).save(any(Prescription.class));
        verify(refillRequestRepository, never()).save(any(RefillRequest.class));

        // A take-home order of the same stay goes home, and is refilled as asked.
        prescription.setTakeHome(true);
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        service.approve(auth, refillId, null);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
    }

    @Test
    @DisplayName("reject — leaves the prescription untouched")
    void reject_doesNotReleaseAFill() {
        stubStaffResolution();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        // QA D1315 (assertion changed): a denial now needs its reason.
        service.reject(auth, refillId, RefillDecisionRequestDTO.builder().providerNotes("Arrêté").build());

        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        assertThat(prescription.getRefillsUsed()).isZero();
        verify(prescriptionRepository, never()).save(any(Prescription.class));
    }

    @Test
    @DisplayName("pause — leaves the prescription untouched")
    void pause_doesNotReleaseAFill() {
        stubStaffResolution();
        when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pendingRefill()));
        when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        service.pause(auth, refillId,
                RefillDecisionRequestDTO.builder().providerNotes("Need an A1c first").build());

        assertThat(prescription.getRefillsUsed()).isZero();
        verify(prescriptionRepository, never()).save(any(Prescription.class));
    }

    // ── Pharmacists read their hospital, not their own prescriptions ───

    @Test
    @DisplayName("listForProvider — a pharmacist sees the hospital's refill traffic")
    void listForProvider_pharmacistIsHospitalScoped() {
        UUID hospitalId = UUID.randomUUID();
        when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
        when(roleValidator.hasAnyAuthority("DOCTOR", "NURSE", "MIDWIFE")).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findByPrescription_Hospital_IdAndStatus(
                hospitalId, RefillStatus.APPROVED, pageable))
                .thenReturn(new PageImpl<>(List.of(pendingRefill())));

        Page<MedicationRefillResponseDTO> result =
                service.listForProvider(auth, RefillStatus.APPROVED, pageable);

        assertThat(result.getContent()).hasSize(1);
        // The staff-scoped query would have returned nothing — a pharmacist is
        // never the prescriber, which is why this endpoint was empty for them.
        verify(refillRequestRepository, never())
                .findByPrescription_Staff_IdAndStatus(any(), any(), any(), any());
    }

    @Test
    @DisplayName("listForProvider — a prescribing pharmacist still sees their own queue")
    void listForProvider_clinicalRoleWins() {
        when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
        when(roleValidator.hasAnyAuthority("DOCTOR", "NURSE", "MIDWIFE")).thenReturn(true);
        stubStaffResolution();
        Pageable pageable = PageRequest.of(0, 10);
        when(refillRequestRepository.findByPrescription_Staff_Id(eq(staffId), eq(prescribingHospitalId), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(pendingRefill())));

        assertThat(service.listForProvider(auth, null, pageable).getContent()).hasSize(1);
    }

    @Test
    @DisplayName("countPendingForProvider — a pharmacist counts their hospital's pending requests")
    void count_pendingForPharmacy() {
        UUID hospitalId = UUID.randomUUID();
        when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
        when(roleValidator.hasAnyAuthority("DOCTOR", "NURSE", "MIDWIFE")).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(refillRequestRepository.countByPrescription_Hospital_IdAndStatus(
                hospitalId, RefillStatus.REQUESTED)).thenReturn(4L);

        assertThat(service.countPendingForProvider(auth)).isEqualTo(4L);
    }

    @Test
    @DisplayName("resolveStaffId — fails when user has no staff record")
    void resolveStaffId_missing() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.countPendingForProvider(auth))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient.refill.decision.noStaffRecord");
    }

    // ── Policy rule 1 (provisional, QA D2308): a renewal is a prescriber's decision ──────────────

    @org.junit.jupiter.api.Nested
    @DisplayName("policy rule 1: only an authorised prescriber approves a renewal; the pharmacist reviews, flags, refuses, dispenses")
    class PolicyRuleOne {

        private final UUID pharmacistId = UUID.randomUUID();

        private void actingAsPharmacist() {
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(pharmacistId));
            lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(prescribingHospitalId);
            lenient().when(roleValidator.canReviewRenewalAtPharmacy(pharmacistId, prescribingHospitalId)).thenReturn(true);
        }

        private RefillRequest stored() {
            RefillRequest pending = pendingRefill();
            when(refillRequestRepository.findById(refillId)).thenReturn(Optional.of(pending));
            lenient().when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));
            return pending;
        }

        private void thePrescriberReadsTheBell() {
            User doctor = new User();
            doctor.setId(UUID.randomUUID());
            doctor.setUsername("dr.bob");
            prescriber.setUser(doctor);
            // Review of #1290: the prescriber answers while they may still approve a renewal at that hospital.
            lenient().when(roleValidator.canApproveRenewal(doctor.getId(), prescribingHospitalId, false))
                    .thenReturn(true);
        }

        @Test
        @DisplayName("no pharmacist-approved renewal: a caller who is only a pharmacist is refused before any lookup")
        void aPharmacistNeverDecides() {
            when(roleValidator.hasAnyAuthority("PHARMACIST")).thenReturn(true);
            when(roleValidator.hasAnyAuthority("DOCTOR", "NURSE", "MIDWIFE")).thenReturn(false);
            RefillDecisionRequestDTO notes = RefillDecisionRequestDTO.builder().providerNotes("ok").build();

            assertThatThrownBy(() -> service.approve(auth, refillId, notes))
                    .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                    .hasMessage("patient.refill.decision.prescriberOnly");
            assertThatThrownBy(() -> service.pause(auth, refillId, notes))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> service.reject(auth, refillId, notes))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            verify(refillRequestRepository, never()).findById(any());
            verify(refillRequestRepository, never()).save(any());
        }

        @Test
        @DisplayName("the prescription's own author without a prescriber's assignment at its hospital is refused; nothing is released")
        void anUnauthorisedAuthorIsRefused() {
            stubStaffResolution();
            RefillRequest pending = stored();
            when(roleValidator.canApproveRenewal(eq(userId), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                    .thenReturn(false);

            assertThatThrownBy(() -> service.approve(auth, refillId, null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
                    .hasMessage("patient.refill.decision.prescriberOnly");
            assertThat(pending.getStatus()).isEqualTo(RefillStatus.REQUESTED);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(prescriptionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a nurse or a midwife is asked about the drug's list: a controlled drug is checked as controlled")
        void theListOfTheDrugIsChecked() {
            stubStaffResolution();
            stored();
            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            when(roleValidator.canApproveRenewal(userId, prescribingHospitalId, true)).thenReturn(false);

            assertThatThrownBy(() -> service.approve(auth, refillId, null))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            verify(roleValidator).canApproveRenewal(userId, prescribingHospitalId, true);
        }

        @Test
        @DisplayName("a prescriber's approval records who decided and on what basis")
        void aPrescriberApprovalIsStamped() {
            stubStaffResolution();
            RefillRequest pending = stored();

            MedicationRefillResponseDTO result = service.approve(auth, refillId, null);

            assertThat(result.getStatus()).isEqualTo("APPROVED");
            assertThat(result.getDecisionBasis()).isEqualTo("PRESCRIBER_DECISION");
            assertThat(pending.getDecidedBy()).isEqualTo(userId);
            assertThat(pending.getDecidedAt()).isNotNull();
        }

        @Test
        @DisplayName("the pharmacist forwards with flags: the request stays open, the prescriber is told, nothing is released")
        void thePharmacistForwardsWithFlags() {
            actingAsPharmacist();
            thePrescriberReadsTheBell();
            RefillRequest pending = stored();

            MedicationRefillResponseDTO result = service.pharmacistReview(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("  Requested 12 days early ").build());

            assertThat(result.getStatus()).isEqualTo("REQUESTED");
            assertThat(result.getPharmacistNote()).isEqualTo("Requested 12 days early");
            assertThat(result.isWrittenRefillLeft()).as("two written refills are left").isTrue();
            assertThat(pending.getPharmacistReviewedBy()).isEqualTo(pharmacistId);
            assertThat(pending.getDecisionBasis()).isNull();
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(notificationService).created(org.mockito.ArgumentMatchers.contains("Requested 12 days early"),
                    eq("dr.bob"), eq("MEDICATION_REFILL"));
            verify(notificationService, never()).created(anyString(), eq("alice.patient"), anyString());
        }

        @Test
        @DisplayName("D3301: the prescriber is told the medicine by the pharmacy's flag; the designated cover of a prescriber who left is not")
        void thePharmacysFlagNamesTheMedicineToThePrescriberOnly() {
            actingAsPharmacist();
            thePrescriberReadsTheBell();
            stored();
            RefillDecisionRequestDTO flag = RefillDecisionRequestDTO.builder().pharmacistNote("Demande précoce").build();

            service.pharmacistReview(auth, refillId, flag);
            verify(notificationService).created(org.mockito.ArgumentMatchers.contains("Metformin 500mg"),
                    eq("dr.bob"), eq("MEDICATION_REFILL"));

            // The prescriber leaves; the head of their department, who may renew here, is the cover.
            prescriber.setActive(false);
            User headUser = new User();
            headUser.setId(UUID.randomUUID());
            headUser.setUsername("dr.head");
            Staff head = new Staff();
            head.setId(UUID.randomUUID());
            head.setUser(headUser);
            head.setHospital(prescription.getHospital());
            com.example.hms.model.Department department = new com.example.hms.model.Department();
            department.setHeadOfDepartment(head);
            prescriber.setDepartment(department);
            when(roleValidator.canApproveRenewal(headUser.getId(), prescribingHospitalId, false)).thenReturn(true);

            service.pharmacistReview(auth, refillId, flag);

            org.mockito.ArgumentCaptor<String> bell = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(notificationService).created(bell.capture(), eq("dr.head"), eq("MEDICATION_REFILL"));
            assertThat(bell.getValue()).contains("Demande précoce").doesNotContain("Metformin");
            // The prescriber who left is not rung again: one bell, from before.
            verify(notificationService, times(1)).created(anyString(), eq("dr.bob"), anyString());
        }

        @Test
        @DisplayName("the pharmacist refuses to dispense, with a reason: denied as a pharmacist's refusal, patient and prescriber told")
        void thePharmacistRefusesWithAReason() {
            actingAsPharmacist();
            thePrescriberReadsTheBell();
            RefillRequest pending = stored();

            assertThatThrownBy(() -> service.pharmacistRefuse(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("  ").build()))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field").isEqualTo("pharmacistNote");

            MedicationRefillResponseDTO result = service.pharmacistRefuse(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("Interaction with warfarin").build());

            assertThat(result.getStatus()).isEqualTo("DENIED");
            assertThat(result.getDecisionBasis()).isEqualTo("PHARMACIST_REFUSAL");
            assertThat(pending.getDecidedBy()).isEqualTo(pharmacistId);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(notificationService).created(anyString(), eq("alice.patient"), eq("MEDICATION_REFILL"));
            verify(notificationService).created(org.mockito.ArgumentMatchers.contains("Interaction with warfarin"),
                    eq("dr.bob"), eq("MEDICATION_REFILL"));
        }

        @Test
        @DisplayName("QA D2926 (r66): the release of a written refill is offered on the request, never for a controlled drug")
        void theReleaseIsOfferedForAWrittenRefillOnly() {
            actingAsPharmacist();
            stored();
            assertThat(service.pharmacistReview(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("Check the dose").build()).isWrittenRefillLeft())
                    .as("the prescription still counts a written refill").isTrue();

            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            assertThat(service.pharmacistReview(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("Check the dose").build()).isWrittenRefillLeft())
                    .as("a controlled drug needs a new prescription").isFalse();
        }

        @Test
        @DisplayName("a refill already written on the prescription is ordinary dispensing: the pharmacy releases it")
        void aWrittenRefillIsReleasedByThePharmacy() {
            actingAsPharmacist();
            RefillRequest pending = stored();

            MedicationRefillResponseDTO result = service.releaseAsPrescribed(auth, refillId);

            assertThat(result.getStatus()).isEqualTo("APPROVED");
            assertThat(result.getDecisionBasis()).isEqualTo("ORIGINAL_PRESCRIPTION");
            assertThat(pending.getDecidedBy()).isEqualTo(pharmacistId);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
            assertThat(prescription.getRefillsRemaining()).isEqualTo(1);
            assertThat(prescription.getRefillsUsed()).isEqualTo(1);
        }

        @Test
        @DisplayName("no pharmacist-approved renewal: with no written refill left the pharmacy cannot release, only a prescriber approves")
        void aRenewalBeyondTheWrittenRefillsIsNotThePharmacists() {
            actingAsPharmacist();
            RefillRequest pending = stored();
            prescription.setRefillsRemaining(0);

            assertThatThrownBy(() -> service.releaseAsPrescribed(auth, refillId))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("patient.refill.release.noneLeft");
            assertThat(pending.getStatus()).isEqualTo(RefillStatus.REQUESTED);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(prescriptionRepository, never()).save(any());
        }

        @Test
        @DisplayName("review of #1244: a request its prescriber put on hold is never released by the pharmacy, written refills or not")
        void aPrescriberHoldIsNotOverriddenByThePharmacy() {
            actingAsPharmacist();
            RefillRequest held = stored();
            held.setStatus(RefillStatus.PAUSED);

            assertThatThrownBy(() -> service.releaseAsPrescribed(auth, refillId))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("patient.refill.release.onHold");
            assertThat(held.getStatus()).isEqualTo(RefillStatus.PAUSED);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            assertThat(prescription.getRefillsRemaining()).isEqualTo(2);
            verify(prescriptionRepository, never()).save(any());
            // The card offers no release on a held request either.
            when(refillRequestRepository.save(any(RefillRequest.class))).thenAnswer(inv -> inv.getArgument(0));
            assertThat(service.pharmacistReview(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("vu").build()).isWrittenRefillLeft()).isFalse();
        }

        @Test
        @DisplayName("narcotics and controlled drugs always need a new prescription: a written refill is not released either")
        void aControlledDrugIsNeverReleased() {
            actingAsPharmacist();
            stored();
            when(controlledResolver.isControlled(prescription)).thenReturn(true);

            assertThatThrownBy(() -> service.releaseAsPrescribed(auth, refillId))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("patient.refill.approveNotRefillable");
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("a request of another hospital answers the pharmacist as a missing one; a non-pharmacist is refused")
        void thePharmacyStepsAreScoped() {
            actingAsPharmacist();
            stored();
            when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
            when(roleValidator.canReviewRenewalAtPharmacy(eq(pharmacistId), any())).thenReturn(true);

            assertThatThrownBy(() -> service.releaseAsPrescribed(auth, refillId))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);

            when(roleValidator.canReviewRenewalAtPharmacy(eq(pharmacistId), any())).thenReturn(false);
            assertThatThrownBy(() -> service.pharmacistRefuse(auth, refillId,
                    RefillDecisionRequestDTO.builder().pharmacistNote("no").build()))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
    }
}
