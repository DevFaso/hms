package com.example.hms.service;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.AntibodyScreenResult;
import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.BloodUnitStatus;
import com.example.hms.enums.RhFactor;
import com.example.hms.enums.TransfusionAdministrationStatus;
import com.example.hms.enums.TransfusionReactionSeverity;
import com.example.hms.enums.TransfusionReactionType;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.enums.TransfusionUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.TransfusionMapper;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientBloodGroup;
import com.example.hms.model.Staff;
import com.example.hms.model.TransfusionAdministration;
import com.example.hms.model.TransfusionCrossmatch;
import com.example.hms.model.TransfusionReaction;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.payload.dto.transfusion.BloodUnitRequestDTO;
import com.example.hms.payload.dto.transfusion.BloodUnitResponseDTO;
import com.example.hms.payload.dto.transfusion.CrossmatchRequestDTO;
import com.example.hms.payload.dto.transfusion.PatientBloodGroupRequestDTO;
import com.example.hms.payload.dto.transfusion.PatientBloodGroupResponseDTO;
import com.example.hms.payload.dto.transfusion.TransfusionAdministrationRequestDTO;
import com.example.hms.payload.dto.transfusion.TransfusionReactionRequestDTO;
import com.example.hms.payload.dto.transfusion.TransfusionRequestRequestDTO;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientBloodGroupRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TransfusionAdministrationRepository;
import com.example.hms.repository.TransfusionCrossmatchRepository;
import com.example.hms.repository.TransfusionReactionRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import com.example.hms.service.impl.TransfusionServiceImpl;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.context.i18n.LocaleContextHolder;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The transfusion loop (Tier 2 item 28).
 *
 * <p>The ABO/Rh matrix itself is pinned exhaustively in {@code AboGroupTest}.
 * What is pinned here is that the SERVICE actually consults it and fails
 * closed — a compatibility table nothing calls is the defect class this whole
 * tier exists to fix.
 */
@ExtendWith({MockitoExtension.class, com.example.hms.i18n.EnglishMessageBundles.class})
@MockitoSettings(strictness = Strictness.LENIENT)
class TransfusionServiceImplTest {

    @Mock private PatientBloodGroupRepository bloodGroupRepository;
    @Mock private com.example.hms.repository.PatientRepository patientRepository;
    @Mock private TransfusionRequestRepository requestRepository;
    @Mock private BloodUnitRepository unitRepository;
    @Mock private TransfusionCrossmatchRepository crossmatchRepository;
    @Mock private TransfusionAdministrationRepository administrationRepository;
    @Mock private TransfusionReactionRepository reactionRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private PatientChartAccess patientChartAccess;
    @Mock private RoleValidator roleValidator;
    @Mock private com.example.hms.service.InBasketService inBasketService;
    @Mock private com.example.hms.service.AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.EmergencyBloodReleaseRepository releaseRepository;
    @Mock private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private com.example.hms.repository.UserRepository userRepository;
    /**
     * A real system clock, not a mock: the fixtures below build their own
     * timestamps from LocalDateTime.now(), so moving the service's clock away
     * from the system one would make expiry assertions lie. The injection point
     * exists so a future test CAN move it.
     */
    @Spy private Clock clock = Clock.systemDefaultZone();
    @Spy private TransfusionMapper mapper = new TransfusionMapper(Clock.systemDefaultZone());
    /** The defaults of the stock alert: at most 2 usable units is low, an expiry within 7 days is near. */
    @Spy private com.example.hms.service.transfusion.BloodStockThresholds stockThresholds =
        new com.example.hms.service.transfusion.BloodStockThresholds(2, 7);

    @InjectMocks private TransfusionServiceImpl service;

    private UUID hospitalId;
    private UUID patientId;
    private UUID callerUserId;
    private Hospital hospital;
    private Patient patient;
    private Staff caller;
    private Staff second;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        callerUserId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);

        patient = new Patient();
        patient.setId(patientId);

        caller = new Staff();
        caller.setId(UUID.randomUUID());
        caller.setHospital(hospital);

        second = new Staff();
        second.setId(UUID.randomUUID());
        second.setHospital(hospital);
        // QA D4141: the second checker is a nurse of this hospital, with an account of their own.
        bedside(second, "ROLE_NURSE");
        // ...and confirms the check themselves; the confirmation itself is BedsideVerifierConfirmationTest's.
        when(bedsideVerifier.confirm(any(), any(), any(), any())).thenReturn("PASSWORD");
        service.setBedsideVerifier(bedsideVerifier);
        service.setMaternityVitalCharting(maternityVitalCharting);

        // V380: the O positive decision service, real, with the hospital protocol active (the defaults).
        service.setPositiveAuthority(new com.example.hms.service.transfusion.OPositiveAuthorityFixture(
            assignmentRepository, userRepository, roleValidator, clock).activeProtocol().service);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(callerUserId);
        when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId)).thenReturn(Optional.of(caller));
        when(staffRepository.findById(second.getId())).thenReturn(Optional.of(second));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(patientChartAccess.require(any(), any())).thenReturn(patient);
        when(bloodGroupRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(unitRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(crossmatchRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(administrationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(reactionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(any())).thenReturn(List.of());
        when(crossmatchRepository.findByRequest_IdOrderByPerformedAtDesc(any())).thenReturn(List.of());
        when(reactionRepository.findByAdministration_IdOrderByOnsetAtDesc(any())).thenReturn(List.of());
    }

    private final com.example.hms.service.vitals.MaternityVitalCharting maternityVitalCharting =
        org.mockito.Mockito.mock(com.example.hms.service.vitals.MaternityVitalCharting.class);
    private final com.example.hms.service.transfusion.BedsideVerifierConfirmation bedsideVerifier =
        mock(com.example.hms.service.transfusion.BedsideVerifierConfirmation.class);

    /** A staff record with an account and the role of its assignment at the hospital. */
    private static Staff bedside(Staff staff, String roleCode) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(UUID.randomUUID());
        staff.setUser(user);
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode(roleCode);
        com.example.hms.model.UserRoleHospitalAssignment assignment = new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setRole(role);
        staff.setAssignment(assignment);
        return staff;
    }

    private PatientBloodGroup group(AboGroup abo, RhFactor rh, AntibodyScreenResult screen) {
        return PatientBloodGroup.builder()
            .patient(patient)
            .hospital(hospital)
            .aboGroup(abo)
            .rhFactor(rh)
            .antibodyScreen(screen)
            .performedAt(LocalDateTime.now().minusHours(1))
            .expiresAt(LocalDateTime.now().plusHours(48))
            .superseded(Boolean.FALSE)
            .build();
    }

    private BloodUnit unit(AboGroup abo, RhFactor rh, BloodProductType product, BloodUnitStatus status) {
        BloodUnit u = BloodUnit.builder()
            .hospital(hospital)
            .unitNumber("U-" + abo + rh)
            .productType(product)
            .aboGroup(abo)
            .rhFactor(rh)
            .expiresOn(LocalDate.now().plusDays(20))
            .status(status)
            .build();
        u.setId(UUID.randomUUID());
        when(unitRepository.findById(u.getId())).thenReturn(Optional.of(u));
        return u;
    }

    /**
     * Argument builders for the assertion lambdas below.
     *
     * <p>These exist so that {@code assertThatThrownBy(() -> ...)} holds exactly
     * ONE call that can throw — the service call under test (java:S5778). With
     * the builder chain and the {@code getId()} calls inline, a failure inside
     * the fixture would be caught by the assertion and read as the service
     * refusing, which is the opposite of what the test claims to prove.
     */
    private CrossmatchRequestDTO compatibleCrossmatch(BloodUnit unit) {
        return CrossmatchRequestDTO.builder()
            .bloodUnitId(unit.getId())
            .compatible(Boolean.TRUE)
            .build();
    }

    private TransfusionAdministrationRequestDTO hangRequest(TransfusionRequest req,
                                                            BloodUnit unit,
                                                            Staff verifier) {
        return TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(req.getId())
            .bloodUnitId(unit.getId())
            .verifiedByStaffId(verifier.getId())
            .build();
    }

    private BloodUnitRequestDTO incomingUnit(String unitNumber, LocalDate expiresOn) {
        return BloodUnitRequestDTO.builder()
            .unitNumber(unitNumber)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .aboGroup(AboGroup.O)
            .rhFactor(RhFactor.NEGATIVE)
            .expiresOn(expiresOn)
            .build();
    }

    private TransfusionRequest request(PatientBloodGroup grp, TransfusionUrgency urgency) {
        TransfusionRequest r = TransfusionRequest.builder()
            .patient(patient)
            .hospital(hospital)
            .bloodGroup(grp)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(2)
            .indication("Postpartum haemorrhage")
            .urgency(urgency)
            .status(TransfusionRequestStatus.REQUESTED)
            .requestedAt(LocalDateTime.now())
            .build();
        r.setId(UUID.randomUUID());
        when(requestRepository.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    // ── Type and screen ─────────────────────────────────────────────────

    @Test
    void recordingATypeAndScreenSupersedesThePreviousOne() {
        PatientBloodGroup existing = group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(existing));

        service.recordBloodGroup(PatientBloodGroupRequestDTO.builder()
            .patientId(patientId)
            .aboGroup(AboGroup.A)
            .rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE)
            .build());

        assertThat(existing.getSuperseded()).isTrue();
    }

    @Test
    void aChangedBloodGroupIsRefusedWithoutACorrectionReason() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));

        PatientBloodGroupRequestDTO changed = PatientBloodGroupRequestDTO.builder()
            .patientId(patientId)
            .aboGroup(AboGroup.B)
            .rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE)
            .build();

        assertThatThrownBy(() -> service.recordBloodGroup(changed))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("A blood group does not change");
    }

    @Test
    void aChangedBloodGroupIsAcceptedWhenDeclaredACorrection() {
        PatientBloodGroup existing = group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(existing));

        service.recordBloodGroup(PatientBloodGroupRequestDTO.builder()
            .patientId(patientId)
            .aboGroup(AboGroup.B)
            .rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE)
            .correctionReason("Original specimen was mislabelled")
            .build());

        assertThat(existing.getSuperseded()).isTrue();
    }

    // ── Requests ────────────────────────────────────────────────────────

    @Test
    void aRoutineRequestNeedsATypeAndScreenOnFile() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());

        TransfusionRequestRequestDTO routine = TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(2)
            .indication("Anaemia")
            .build();

        assertThatThrownBy(() -> service.createRequest(routine))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no type and screen on record");
    }

    @Test
    void anEmergencyRequestProceedsWithNoTypeOnFile() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());

        // Refusing this would block a resuscitation, which is the whole reason
        // emergency release exists.
        service.createRequest(TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(2)
            .indication("Massive postpartum haemorrhage")
            .urgency(TransfusionUrgency.EMERGENCY)
            .build());

        verify(requestRepository).save(any(TransfusionRequest.class));
    }

    @Test
    void cancellingAReleasesHeldUnits() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit held = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.CROSSMATCHED);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(req.getId())).thenReturn(List.of(held));
        com.example.hms.service.billing.CancelledOrderBilling billing = mock(com.example.hms.service.billing.CancelledOrderBilling.class);
        service.setCancelledOrderBilling(billing);

        service.cancelRequest(req.getId(), "Patient stabilised");

        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.CANCELLED);
        assertThat(held.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);
        // QA R116-P2-01: the cancelled request leaves its draft invoice in the same transaction.
        verify(billing).orderWithdrawn(com.example.hms.service.billing.BillableOrderType.TRANSFUSION, req.getId(), hospitalId);
    }

    @Test
    void cancellingRequiresAReason() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);

        UUID requestId = req.getId();

        assertThatThrownBy(() -> service.cancelRequest(requestId, "  "))
            .isInstanceOf(BusinessException.class);
    }

    // ── Crossmatch: the rule that matters ───────────────────────────────

    @Test
    void anIncompatiblePairCannotBeRecordedAsCompatible() {
        // Group O recipient, group A donor red cells: acute haemolysis.
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("ABO/Rh incompatible");
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    void anRhPositiveUnitCannotBeMarkedCompatibleForAnRhNegativeRecipient() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("incompatible");
    }

    @Test
    void aCompatiblePairReservesTheUnitAndAdvancesTheRequest() {
        TransfusionRequest req = request(group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), donor.getId()))
            .thenReturn(Optional.empty());

        service.recordCrossmatch(req.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(donor.getId())
            .compatible(Boolean.TRUE)
            .method("Immediate spin")
            .build());

        assertThat(donor.getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);
        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.CROSSMATCHED);
    }

    @Test
    void anIncompatibleVerdictWithNoReasonIsRefusedOnTheReason_D1507() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO blank = CrossmatchRequestDTO.builder()
            .bloodUnitId(donor.getId()).compatible(Boolean.FALSE).incompatibilityReason("  ").build();

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, blank))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("incompatibilityReason"));
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    void anIncompatibleVerdictIsRecordedAndDoesNotReserveTheUnit() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), donor.getId()))
            .thenReturn(Optional.empty());

        service.recordCrossmatch(req.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(donor.getId())
            .compatible(Boolean.FALSE)
            .incompatibilityReason("Agglutination at immediate spin")
            .build());

        verify(crossmatchRepository).save(any(TransfusionCrossmatch.class));
        assertThat(donor.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);
    }

    @Test
    void aLapsedAntibodyScreenBlocksCrossmatching() {
        PatientBloodGroup stale = group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        stale.setExpiresAt(LocalDateTime.now().minusHours(1));
        TransfusionRequest req = request(stale, TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("antibody screen");
    }

    @Test
    void aNeverPerformedScreenIsNotTreatedAsANegativeOne() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NOT_DONE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("antibody screen");
    }

    @Test
    void anExpiredUnitCannotBeCrossmatched() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        donor.setExpiresOn(LocalDate.now().minusDays(1));

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("expired");
    }

    @Test
    void theWrongComponentCannotBeCrossmatchedAgainstARequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit plasma = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.FRESH_FROZEN_PLASMA,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(plasma);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("but the request is for");
    }

    // ── Issue ───────────────────────────────────────────────────────────

    @Test
    void anUncrossmatchedUnitCannotBeIssuedOnARoutineRequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), donor.getId()))
            .thenReturn(Optional.empty());

        UUID requestId = req.getId();
        UUID unitId = donor.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("has not been crossmatched");
    }

    @Test
    void oNegativeMayBeReleasedUncrossmatchedOnAnEmergencyRequest() {
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), oNeg.getId()))
            .thenReturn(Optional.empty());

        service.issueUnit(req.getId(), oNeg.getId());

        assertThat(oNeg.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.ISSUED);
    }

    @Test
    void emergencyReleaseIsLimitedToONegative() {
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit aPos = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), aPos.getId()))
            .thenReturn(Optional.empty());

        UUID requestId = req.getId();
        UUID unitId = aPos.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Only group O red cells");
    }

    @Test
    void anExpiredCrossmatchBlocksIssue() {
        TransfusionRequest req = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.CROSSMATCHED);
        TransfusionCrossmatch lapsed = TransfusionCrossmatch.builder()
            .request(req).bloodUnit(donor).hospital(hospital)
            .compatible(Boolean.TRUE)
            .performedAt(LocalDateTime.now().minusDays(5))
            .expiresAt(LocalDateTime.now().minusDays(2))
            .build();
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), donor.getId()))
            .thenReturn(Optional.of(lapsed));

        UUID requestId = req.getId();
        UUID unitId = donor.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("expired");
    }

    // ── Bedside ─────────────────────────────────────────────────────────

    private TransfusionAdministration hang(BloodUnitStatus unitStatus, UUID verifierId) {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, unitStatus);
        when(administrationRepository.findByBloodUnit_Id(donor.getId())).thenReturn(Optional.empty());
        service.startAdministration(TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(req.getId())
            .bloodUnitId(donor.getId())
            .verifiedByStaffId(verifierId)
            .build());
        return null;
    }

    @Test
    void onlyAnIssuedUnitCanBeHung() {
        UUID verifierId = second.getId();

        assertThatThrownBy(() -> hang(BloodUnitStatus.AVAILABLE, verifierId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Only an issued unit can be hung");
    }

    @Test
    void theBedsideCheckRequiresTwoDifferentPeople() {
        // The one administration where a single signature is not accepted
        // practice anywhere.
        when(staffRepository.findById(caller.getId())).thenReturn(Optional.of(caller));

        UUID verifierId = caller.getId();

        assertThatThrownBy(() -> hang(BloodUnitStatus.ISSUED, verifierId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("requires two people");
    }

    @Test
    void theSecondCheckerCannotBeTheCallerUnderAnotherStaffRecord_D503() {
        com.example.hms.model.User same = new com.example.hms.model.User();
        same.setId(callerUserId);
        caller.setUser(same);
        second.setUser(same);
        UUID verifierId = second.getId();

        assertThatThrownBy(() -> hang(BloodUnitStatus.ISSUED, verifierId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("requires two people");
    }

    @Test
    void theSecondCheckerMustBeStaffAtThisHospital_D503() {
        second.setHospital(null);
        UUID verifierId = second.getId();

        assertThatThrownBy(() -> hang(BloodUnitStatus.ISSUED, verifierId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void anInactiveSecondCheckerIsRefused_D503() {
        second.setActive(false);
        UUID verifierId = second.getId();

        assertThatThrownBy(() -> hang(BloodUnitStatus.ISSUED, verifierId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void hangingAnIssuedUnitWithASecondVerifierSucceeds() {
        hang(BloodUnitStatus.ISSUED, second.getId());
        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void aUnitCannotBeHungTwice() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.ISSUED);
        when(administrationRepository.findByBloodUnit_Id(donor.getId()))
            .thenReturn(Optional.of(new TransfusionAdministration()));

        TransfusionAdministrationRequestDTO hang = hangRequest(req, donor, second);

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already been hung");
    }

    // ── Reaction ────────────────────────────────────────────────────────

    private TransfusionAdministration inProgress() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.ISSUED);
        TransfusionAdministration admin = TransfusionAdministration.builder()
            .request(req).bloodUnit(donor).patient(patient).hospital(hospital)
            .status(TransfusionAdministrationStatus.IN_PROGRESS)
            .startedAt(LocalDateTime.now().minusMinutes(10))
            .administeredBy(caller).verifiedBy(second)
            .build();
        admin.setId(UUID.randomUUID());
        when(administrationRepository.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(administrationRepository.existsByRequest_Id(req.getId())).thenReturn(true);
        return admin;
    }

    /** QA r81 D4159: the stored stop and discard reasons name the reaction in French, never the enum constant. */
    @Test
    void aReactionsStoredReasonsAreStaffReadableFrench() {
        Object previous = org.springframework.test.util.ReflectionTestUtils.getField(
            com.example.hms.utility.MessageUtil.class, "messageSource");
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        try {
            TransfusionAdministration admin = inProgress();
            service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
                .reactionType(TransfusionReactionType.ACUTE_HEMOLYTIC)
                .severity(TransfusionReactionSeverity.LIFE_THREATENING)
                .onsetAt(LocalDateTime.now())
                .signsSymptoms("Fièvre")
                .build());
            assertThat(admin.getStopReason()).isEqualTo("Réaction transfusionnelle : Hémolytique aiguë");
            assertThat(admin.getBloodUnit().getDiscardReason()).isEqualTo("Réaction transfusionnelle (Hémolytique aiguë)");
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource((org.springframework.context.MessageSource) previous);
        }
    }

    @Test
    void recordingAReactionStopsTheTransfusionAndQuarantinesTheUnit() {
        TransfusionAdministration admin = inProgress();

        service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.ACUTE_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.LIFE_THREATENING)
            .onsetAt(LocalDateTime.now())
            .signsSymptoms("Fever, loin pain, dark urine")
            .build());

        // Stopping the infusion is the first step of every reaction protocol —
        // the record must not show it still running.
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.STOPPED);
        assertThat(admin.getStopReason()).isNotBlank().doesNotContain("Transfusion reaction: ACUTE");
        // The implicated bag is evidence for the workup, not stock (QA D4160: quarantined, not destroyed).
        assertThat(admin.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.QUARANTINED);
        verify(reactionRepository).save(any(TransfusionReaction.class));
    }

    @Test
    void aSevereReactionIsFiledAsAnUrgentAlertWithTheReactionAndAMildOneIsNot() {
        com.example.hms.service.maternity.ObstetricAlertEscalationService urgentAlerts = org.mockito.Mockito.mock(com.example.hms.service.maternity.ObstetricAlertEscalationService.class);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "setUrgentAlerts", urgentAlerts);
        when(reactionRepository.save(any())).thenAnswer(i -> {
            TransfusionReaction reaction = i.getArgument(0);
            reaction.setId(UUID.randomUUID());
            return reaction;
        });
        TransfusionAdministration admin = inProgress();

        service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.ACUTE_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.LIFE_THREATENING)
            .onsetAt(LocalDateTime.now())
            .build());

        // Scorecard K4: a row on the escalation ladder, written with the reaction.
        org.mockito.ArgumentCaptor<com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert> filed =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert.class);
        verify(urgentAlerts).raiseAfterCommit(filed.capture());
        com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert alert = filed.getValue();
        assertThat(alert.sourceType()).isEqualTo(com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_TRANSFUSION_REACTION);
        assertThat(alert.alertType())
            .isEqualTo(com.example.hms.service.escalation.UrgentAlerts.TYPE_SEVERE_TRANSFUSION_REACTION);
        assertThat(alert.sourceId()).isNotNull();
        assertThat(alert.patientId()).isEqualTo(admin.getPatient().getId());
        assertThat(alert.hospitalId()).isEqualTo(admin.getHospital().getId());
        assertThat(alert.alertMessageKey()).isEqualTo("urgentAlert.msg.SEVERE_TRANSFUSION_REACTION");
        // The clinician who asked for the blood is named when the request has one.
        com.example.hms.model.Staff requester = admin.getRequest().getRequestedBy();
        if (requester != null && requester.getUser() != null && requester.getUser().getUsername() != null) {
            assertThat(alert.namedRecipients()).containsExactly(requester.getUser().getUsername());
        } else {
            assertThat(alert.namedRecipients()).isEmpty();
        }

        org.mockito.Mockito.clearInvocations(urgentAlerts);
        TransfusionAdministration second = inProgress();
        service.recordReaction(second.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.FEBRILE_NON_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(LocalDateTime.now())
            .build());
        verify(urgentAlerts, org.mockito.Mockito.never()).raiseAfterCommit(any());
    }

    @Test
    void completingATransfusionMarksTheUnitTransfused() {
        TransfusionAdministration admin = inProgress();

        service.completeAdministration(admin.getId(), 280);

        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.COMPLETED);
        assertThat(admin.getVolumeTransfusedMl()).isEqualTo(280);
        assertThat(admin.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.TRANSFUSED);
    }

    @Test
    void stoppingRequiresAReason() {
        TransfusionAdministration admin = inProgress();

        UUID administrationId = admin.getId();

        assertThatThrownBy(() -> service.stopAdministration(administrationId, " "))
            .isInstanceOf(BusinessException.class);
    }

    // ── QA round 14: D858, D883, D884, D885 ─────────────────────────────

    /** QA D858: NURSE_A, POST /transfusions/administrations/{id}/reaction, onsetAt = now + 24h. */
    @Test
    void aReactionWithAnOnsetTomorrowIsRefused_D858() {
        TransfusionAdministration admin = inProgress();
        UUID administrationId = admin.getId();
        TransfusionReactionRequestDTO tomorrow = TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.FEBRILE_NON_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(LocalDateTime.now().plusHours(24))
            .signsSymptoms("Fièvre 38,6 °C")
            .build();

        assertThatThrownBy(() -> service.recordReaction(administrationId, tomorrow))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("onset time cannot be in the future");
        verify(reactionRepository, never()).save(any());
        // Nothing was stopped or quarantined on the strength of a refused report.
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
        assertThat(admin.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    /** D858 must not refuse the ordinary case: an onset a moment ago, or a minute of clock skew. */
    @Test
    void aReactionNowOrWithinTheClockSkewIsAccepted_D858() {
        TransfusionAdministration admin = inProgress();

        service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.FEBRILE_NON_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(LocalDateTime.now().plusMinutes(1))
            .signsSymptoms("Frissons")
            .build());

        verify(reactionRepository).save(any(TransfusionReaction.class));
    }

    /**
     * QA D901: administration 36dc2b02 was started at 16:18; a reaction posted
     * with onsetAt ten days earlier was saved (7b374e6a). It is a 400 on onsetAt.
     */
    @Test
    void aReactionBeforeTheTransfusionStartedIsRefusedOnItsField_D901() {
        TransfusionAdministration admin = inProgress();
        UUID administrationId = admin.getId();
        TransfusionReactionRequestDTO tenDaysEarlier = TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.FEBRILE_NON_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(admin.getStartedAt().minusDays(10))
            .signsSymptoms("Fièvre 38,6 °C")
            .build();

        assertThatThrownBy(() -> service.recordReaction(administrationId, tenDaysEarlier))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "onsetAt")
            .hasMessage("The reaction onset cannot be before the transfusion started.");
        verify(reactionRepository, never()).save(any());
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
        assertThat(admin.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    /** D901 must not refuse an onset at the start, or a ward clock a minute behind the server's. */
    @Test
    void aReactionAtTheStartOrWithinTheClockSkewIsAccepted_D901() {
        TransfusionAdministration admin = inProgress();

        service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.ALLERGIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(admin.getStartedAt().minusMinutes(1))
            .signsSymptoms("Urticaire")
            .build());

        verify(reactionRepository).save(any(TransfusionReaction.class));
    }

    /** D901: a delayed reaction, days after a completed transfusion, is still recorded. */
    @Test
    void aDelayedReactionAfterTheTransfusionEndedIsAccepted_D901() {
        TransfusionAdministration admin = inProgress();
        admin.setStartedAt(LocalDateTime.now().minusDays(6));
        admin.setStatus(TransfusionAdministrationStatus.COMPLETED);
        admin.setCompletedAt(LocalDateTime.now().minusDays(6).plusHours(2));

        service.recordReaction(admin.getId(), TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.DELAYED_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MODERATE)
            .onsetAt(LocalDateTime.now().minusHours(3))
            .signsSymptoms("Ictère, chute de l'hémoglobine")
            .build());

        verify(reactionRepository).save(any(TransfusionReaction.class));
    }

    /** D901: the future-onset refusal (D858) names its field too. */
    @Test
    void aFutureOnsetIsRefusedOnOnsetAt_D901() {
        TransfusionAdministration admin = inProgress();
        UUID administrationId = admin.getId();
        TransfusionReactionRequestDTO tomorrow = TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.FEBRILE_NON_HEMOLYTIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(LocalDateTime.now().plusDays(1))
            .signsSymptoms("Fièvre")
            .build();

        assertThatThrownBy(() -> service.recordReaction(administrationId, tomorrow))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "onsetAt");
    }

    /** D901 sibling ordering: blood cannot be required by a time already past when it is asked for. */
    @Test
    void aRequestRequiredByAPastTimeIsRefused_D901() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());
        TransfusionRequestRequestDTO yesterday = TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(1)
            .indication("Anémie sévère")
            .urgency(TransfusionUrgency.EMERGENCY)
            .requiredBy(LocalDateTime.now().minusDays(1))
            .build();

        assertThatThrownBy(() -> service.createRequest(yesterday))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "requiredBy")
            .hasMessage("The time the blood is required by cannot be in the past.");
        verify(requestRepository, never()).save(any());
    }

    @Test
    void aRequestRequiredWithinTheHourIsAccepted_D901() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());

        service.createRequest(TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(1)
            .indication("Hémorragie")
            .urgency(TransfusionUrgency.EMERGENCY)
            .requiredBy(LocalDateTime.now().plusMinutes(30))
            .build());

        verify(requestRepository).save(any(TransfusionRequest.class));
    }

    @Test
    void theNewRefusalsAreTranslated_D901() throws java.io.IOException {
        for (String lang : List.of("fr", "es")) {
            java.util.Properties bundle = new java.util.Properties();
            try (var in = new java.io.InputStreamReader(
                    getClass().getResourceAsStream("/i18n/messages-clinical_" + lang + ".properties"),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                bundle.load(in);
            }
            assertThat(bundle.getProperty("transfusion.reaction.onsetBeforeStart")).as(lang).isNotBlank()
                .doesNotContain("cannot");
            assertThat(bundle.getProperty("transfusion.request.requiredByInPast")).as(lang).isNotBlank()
                .doesNotContain("cannot");
        }
    }

    /** D858 sibling: a type-and-screen specimen cannot have been collected tomorrow. */
    @Test
    void aBloodGroupSpecimenCollectedInTheFutureIsRefused_D858() {
        PatientBloodGroupRequestDTO future = PatientBloodGroupRequestDTO.builder()
            .patientId(patientId).aboGroup(AboGroup.O).rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE)
            .specimenCollectedAt(LocalDateTime.now().plusDays(1))
            .build();

        assertThatThrownBy(() -> service.recordBloodGroup(future))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("collection time cannot be in the future");
        verify(bloodGroupRepository, never()).save(any());
    }

    /** QA D883: LAB_TECH_A received a unit with collectedOn 2027-01-01. */
    @Test
    void aUnitCollectedInTheFutureIsRefused_D883() {
        BloodUnitRequestDTO future = incomingUnit("CNTS-FUT-1", LocalDate.now().plusDays(20));
        future.setCollectedOn(LocalDate.now().plusYears(1));

        assertThatThrownBy(() -> service.receiveUnit(future))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("collection date cannot be in the future");
        verify(unitRepository, never()).save(any());
    }

    @Test
    void aUnitCollectedAfterItsOwnExpiryIsRefused_D883() {
        BloodUnitRequestDTO backwards = incomingUnit("CNTS-REV-1", LocalDate.now().plusDays(5));
        backwards.setCollectedOn(LocalDate.now().plusDays(6));

        assertThatThrownBy(() -> service.receiveUnit(backwards))
            .isInstanceOf(BusinessException.class);
        verify(unitRepository, never()).save(any());
    }

    /** The QA's own good unit (collected today, 300 mL) is still received. */
    @Test
    void aUnitCollectedTodayIsReceived_D883() {
        BloodUnitRequestDTO today = incomingUnit("CNTS-OUA-1", LocalDate.now().plusDays(20));
        today.setCollectedOn(LocalDate.now());
        today.setVolumeMl(300);
        when(unitRepository.save(any(BloodUnit.class))).thenAnswer(inv -> inv.getArgument(0));

        service.receiveUnit(today);

        verify(unitRepository).save(any(BloodUnit.class));
    }

    /** D883 sibling: the volume recorded at completion cannot exceed a bag. */
    @Test
    void completingWithAnAbsurdVolumeIsRefused_D883() {
        TransfusionAdministration admin = inProgress();
        UUID administrationId = admin.getId();

        assertThatThrownBy(() -> service.completeAdministration(administrationId, 999_999))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("more than 0 and at most 1000 mL");
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
    }

    /** QA D883 (volume 999999 mL) and D884 (unitsRequested 500): refused at the request boundary. */
    @Test
    void theRequestBoundaryRefusesAbsurdVolumesAndUnitCounts_D883_D884() {
        jakarta.validation.Validator validator = frenchValidator();
        BloodUnitRequestDTO bag = incomingUnit("CNTS-VOL-1", LocalDate.now().plusDays(20));
        bag.setVolumeMl(999_999);
        TransfusionRequestRequestDTO fiveHundred = TransfusionRequestRequestDTO.builder()
            .patientId(patientId).productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(500).indication("x").build();
        TransfusionRequestRequestDTO two = TransfusionRequestRequestDTO.builder()
            .patientId(patientId).productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(2).indication("Anémie sévère").build();
        BloodUnitRequestDTO normal = incomingUnit("CNTS-OUA-2", LocalDate.now().plusDays(20));
        normal.setVolumeMl(300);

        assertThat(validator.validate(bag)).singleElement()
            .satisfies(v -> {
                assertThat(v.getPropertyPath()).hasToString("volumeMl");
                assertThat(v.getMessage()).isEqualTo("Une poche de sang contient au plus 1000 mL.");
            });
        assertThat(validator.validate(fiveHundred)).singleElement()
            .satisfies(v -> {
                assertThat(v.getPropertyPath()).hasToString("unitsRequested");
                assertThat(v.getMessage()).isEqualTo("Une demande ne peut porter que sur 20 poches au plus.");
            });
        assertThat(validator.validate(two)).isEmpty();
        assertThat(validator.validate(normal)).isEmpty();
    }

    /**
     * QA D885: the duplicate-unit, expired-unit and two-person-check refusals
     * reached a French user in English. Asserted on the exact paths the QA hit.
     */
    @Test
    void bloodBankRefusalsSpeakTheCallersLanguage_D885() {
        BloodUnit existing = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(unitRepository.findByHospital_IdAndUnitNumber(hospitalId, "CNTS-OUA-7"))
            .thenReturn(Optional.of(existing));
        BloodUnitRequestDTO duplicate = incomingUnit("CNTS-OUA-7", LocalDate.now().plusDays(20));
        BloodUnitRequestDTO expired = incomingUnit("CNTS-EXP-7", LocalDate.of(2025, 1, 1));
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit issued = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.ISSUED);
        TransfusionAdministrationRequestDTO selfVerified = hangRequest(req, issued, caller);
        when(staffRepository.findById(caller.getId())).thenReturn(Optional.of(caller));

        LocaleContextHolder.setLocale(Locale.FRENCH);

        assertThatThrownBy(() -> service.receiveUnit(duplicate))
            .hasMessage("La poche CNTS-OUA-7 est déjà enregistrée ici. Deux poches portant le même "
                + "numéro exposent à une erreur de poche.");
        assertThatThrownBy(() -> service.receiveUnit(expired))
            .hasMessage("La poche CNTS-EXP-7 est déjà périmée et ne peut pas entrer en stock.");
        assertThatThrownBy(() -> service.startAdministration(selfVerified))
            .hasMessageStartingWith("Le contrôle au lit du patient exige deux personnes.");
    }

    /** D885: the product names inside a mismatch are the caller's words, not enum codes. */
    @Test
    void aProductMismatchNamesTheProductsInTheCallersLanguage_D885() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit platelets = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(platelets);

        LocaleContextHolder.setLocale(Locale.forLanguageTag("es"));

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .hasMessageContaining("«plaquetas»")
            .hasMessageContaining("«concentrado de hematíes»")
            .hasMessageNotContaining("PLATELETS");
    }

    private static jakarta.validation.Validator frenchValidator() {
        org.springframework.validation.beanvalidation.LocalValidatorFactoryBean factory =
            new org.springframework.validation.beanvalidation.LocalValidatorFactoryBean();
        factory.setValidationMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        factory.afterPropertiesSet();
        LocaleContextHolder.setLocale(Locale.FRENCH);
        return factory.getValidator();
    }

    // ── Units and tenancy ───────────────────────────────────────────────

    @Test
    void anAlreadyExpiredUnitCannotBeReceived() {
        BloodUnitRequestDTO expired = incomingUnit("U-1", LocalDate.now().minusDays(1));

        assertThatThrownBy(() -> service.receiveUnit(expired))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already expired");
    }

    @Test
    void aDuplicateUnitNumberIsRefused() {
        BloodUnit existing = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(unitRepository.findByHospital_IdAndUnitNumber(hospitalId, "U-1"))
            .thenReturn(Optional.of(existing));

        BloodUnitRequestDTO duplicate = incomingUnit("U-1", LocalDate.now().plusDays(10));

        assertThatThrownBy(() -> service.receiveUnit(duplicate))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already on record");
    }

    @Test
    void aRequestAtAnotherHospitalIsNotFoundRatherThanForbidden() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        TransfusionRequest foreign = TransfusionRequest.builder().hospital(other).build();
        UUID id = UUID.randomUUID();
        foreign.setId(id);
        when(requestRepository.findById(id)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.getRequest(id))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aSuperAdminWithNoActiveHospitalCannotWriteBloodRecords() {
        // Blood is physical stock in a building; an unscoped write has no
        // facility to belong to.
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);

        assertThatThrownBy(() -> service.listAssignableUnits())
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("active hospital is required");
    }

    // ── Reads and the rest of the plumbing ──────────────────────────────

    @Test
    void readsTheCurrentTypeAndScreenAndItsHistory() {
        PatientBloodGroup current = group(AboGroup.B, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(current));
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdOrderByPerformedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(current));

        assertThat(service.getCurrentBloodGroup(patientId).getAboGroup()).isEqualTo(AboGroup.B);
        assertThat(service.getBloodGroupHistory(patientId)).hasSize(1);
    }

    @Test
    void anUntypedPatientHasNoCurrentGroupToRead() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getCurrentBloodGroup(patientId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void receivingAUnitStoresItAsAvailable() {
        when(unitRepository.findByHospital_IdAndUnitNumber(hospitalId, "BU-77")).thenReturn(Optional.empty());

        BloodUnitResponseDTO saved = service.receiveUnit(BloodUnitRequestDTO.builder()
            .unitNumber("BU-77")
            .productType(BloodProductType.PACKED_RED_CELLS)
            .aboGroup(AboGroup.O)
            .rhFactor(RhFactor.NEGATIVE)
            .volumeMl(280)
            .collectedOn(LocalDate.now().minusDays(3))
            .expiresOn(LocalDate.now().plusDays(30))
            .source("Regional blood bank")
            .build());

        assertThat(saved.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);
        assertThat(saved.getUnitNumber()).isEqualTo("BU-77");
        assertThat(saved.getExpired()).isFalse();
    }

    @Test
    void aUnitCanBeReceivedAgainstASpecificRequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        when(unitRepository.findByHospital_IdAndUnitNumber(hospitalId, "BU-88")).thenReturn(Optional.empty());

        BloodUnitResponseDTO saved = service.receiveUnit(BloodUnitRequestDTO.builder()
            .unitNumber("BU-88")
            .productType(BloodProductType.PACKED_RED_CELLS)
            .aboGroup(AboGroup.O)
            .rhFactor(RhFactor.NEGATIVE)
            .expiresOn(LocalDate.now().plusDays(30))
            .requestId(req.getId())
            .build());

        assertThat(saved.getRequestId()).isEqualTo(req.getId());
    }

    @Test
    void unitsListWithAndWithoutAStatusFilter() {
        BloodUnit u = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(unitRepository.findByHospital_IdOrderByExpiresOnAsc(hospitalId)).thenReturn(List.of(u));
        when(unitRepository.findByHospital_IdAndStatusOrderByExpiresOnAsc(hospitalId, BloodUnitStatus.AVAILABLE))
            .thenReturn(List.of(u));
        when(unitRepository.findAssignable(eq(hospitalId), any())).thenReturn(List.of(u));

        when(unitRepository.findHospitalStockLevels(eq(hospitalId), any(), any())).thenReturn(List.of());
        assertThat(service.stockLevels()).isEmpty();
        assertThat(service.listUnits(null)).hasSize(1);
        assertThat(service.listUnits("available")).hasSize(1);
        assertThat(service.listAssignableUnits()).hasSize(1);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("Blood stock: each product and group with its count and the low and near-expiry state of the stock alert")
    void stockLevelsCarryTheStateOfTheStockAlert() {
        var depleted = stockLevel("PACKED_RED_CELLS", "O", "NEGATIVE", 0, 0);
        var atMinimum = stockLevel("PACKED_RED_CELLS", "A", "POSITIVE", 2, 0);
        var expiring = stockLevel("FRESH_FROZEN_PLASMA", "AB", "POSITIVE", 6, 1);
        var enough = stockLevel("PLATELETS", "B", "NEGATIVE", 3, 0);
        java.time.LocalDate today = java.time.LocalDate.now(clock);
        when(unitRepository.findHospitalStockLevels(hospitalId, today, today.plusDays(7)))
            .thenReturn(List.of(depleted, atMinimum, expiring, enough));

        var levels = service.stockLevels();

        assertThat(levels).extracting(l -> l.getProduct() + "/" + l.getAbo() + "/" + l.getRh() + "/"
                + l.getAvailable() + "/" + l.getExpiring() + "/" + l.isLowStock() + "/" + l.isNearExpiry())
            .containsExactly(
                "PACKED_RED_CELLS/O/NEGATIVE/0/0/true/false",
                "PACKED_RED_CELLS/A/POSITIVE/2/0/true/false",
                "FRESH_FROZEN_PLASMA/AB/POSITIVE/6/1/false/true",
                "PLATELETS/B/NEGATIVE/3/0/false/false");
        assertThat(levels).allSatisfy(l -> {
            assertThat(l.getMinimumUnits()).isEqualTo(2);
            assertThat(l.getExpiryWarningDays()).isEqualTo(7);
        });
    }

    private static BloodUnitRepository.StockLevel stockLevel(String product, String abo, String rh,
                                                             long available, long expiring) {
        var level = org.mockito.Mockito.mock(BloodUnitRepository.StockLevel.class);
        org.mockito.Mockito.lenient().when(level.getProduct()).thenReturn(product);
        org.mockito.Mockito.lenient().when(level.getAbo()).thenReturn(abo);
        org.mockito.Mockito.lenient().when(level.getRh()).thenReturn(rh);
        org.mockito.Mockito.lenient().when(level.getAvailable()).thenReturn(available);
        org.mockito.Mockito.lenient().when(level.getExpiring()).thenReturn(expiring);
        return level;
    }

    /** QA D4955 (r82): for a plasma request of an A+ man the picker listed red cells, platelets, cryo and O plasma. */
    @Test
    void d4955_theUnitsForARequestAreItsProductAndCompatibleWithThePatient() {
        TransfusionRequest plasma = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        plasma.setProductType(BloodProductType.FRESH_FROZEN_PLASMA);
        BloodUnit redCells = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        BloodUnit platelets = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS, BloodUnitStatus.AVAILABLE);
        BloodUnit oPlasma = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.FRESH_FROZEN_PLASMA, BloodUnitStatus.AVAILABLE);
        BloodUnit aPlasma = unit(AboGroup.A, RhFactor.NEGATIVE, BloodProductType.FRESH_FROZEN_PLASMA, BloodUnitStatus.AVAILABLE);
        BloodUnit abPlasma = unit(AboGroup.AB, RhFactor.POSITIVE, BloodProductType.FRESH_FROZEN_PLASMA, BloodUnitStatus.AVAILABLE);
        when(unitRepository.findAssignable(eq(hospitalId), any()))
            .thenReturn(List.of(redCells, platelets, oPlasma, aPlasma, abPlasma));

        assertThat(service.listAssignableUnits(plasma.getId())).extracting(BloodUnitResponseDTO::getId)
            .containsExactly(aPlasma.getId(), abPlasma.getId());
        assertThat(service.listAssignableUnits()).hasSize(5);
        assertThat(service.listAssignableUnits((UUID) null)).hasSize(5);
        // A patient with no group on file: the request's product only.
        plasma.setBloodGroup(null);
        assertThat(service.listAssignableUnits(plasma.getId())).hasSize(3);
    }

    @Test
    void anUnknownStatusFilterIsRefusedRatherThanSilentlyIgnored() {
        assertThatThrownBy(() -> service.listUnits("NOT_A_STATUS"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Unknown blood unit status");
        assertThatThrownBy(() -> service.listRequests("NOT_A_STATUS"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Unknown transfusion request status");
    }

    @Test
    void discardingAUnitRecordsTheReason() {
        BloodUnit u = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);

        BloodUnitResponseDTO discarded = service.discardUnit(u.getId(), "Cold chain breach");

        assertThat(discarded.getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);
        assertThat(discarded.getDiscardReason()).isEqualTo("Cold chain breach");
    }

    @Test
    void discardingRequiresAReasonAndRefusesAnAlreadyTransfusedUnit() {
        BloodUnit fresh = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID freshId = fresh.getId();

        assertThatThrownBy(() -> service.discardUnit(freshId, " "))
            .isInstanceOf(BusinessException.class);

        BloodUnit given = unit(AboGroup.B, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.TRANSFUSED);
        UUID givenId = given.getId();

        assertThatThrownBy(() -> service.discardUnit(givenId, "Changed my mind"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already been transfused");
    }

    @Test
    void aDiscardedUnitIsNotDiscardedAgainAndKeepsItsReason_D1186() {
        BloodUnit gone = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.DISCARDED);
        gone.setDiscardReason("Cold chain breach");
        UUID goneId = gone.getId();

        assertThatThrownBy(() -> service.discardUnit(goneId, "Second reason"))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("transfusion.unit.alreadyDiscarded");
        assertThat(gone.getDiscardReason()).isEqualTo("Cold chain breach");
    }

    @Test
    void aRequestMayBeTiedToAnEncounterAtTheSameHospital() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        UUID encounterId = UUID.randomUUID();
        Encounter encounter = new Encounter();
        encounter.setId(encounterId);
        encounter.setHospital(hospital);
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        service.createRequest(TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .encounterId(encounterId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(1)
            .indication("Symptomatic anaemia")
            .build());

        verify(requestRepository).save(any(TransfusionRequest.class));
    }

    @Test
    void anEncounterAtAnotherHospitalCannotBeAttachedToARequest() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        UUID encounterId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        Encounter foreign = new Encounter();
        foreign.setId(encounterId);
        foreign.setHospital(other);
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(foreign));

        TransfusionRequestRequestDTO withEncounter = TransfusionRequestRequestDTO.builder()
            .patientId(patientId)
            .encounterId(encounterId)
            .productType(BloodProductType.PACKED_RED_CELLS)
            .unitsRequested(1)
            .indication("Symptomatic anaemia")
            .build();

        assertThatThrownBy(() -> service.createRequest(withEncounter))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void requestsReadIndividuallyByHospitalAndByPatient() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        when(requestRepository.findByHospital_IdOrderByRequestedAtDesc(hospitalId)).thenReturn(List.of(req));
        when(requestRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(
            hospitalId, TransfusionRequestStatus.REQUESTED)).thenReturn(List.of(req));
        when(requestRepository.findByPatient_IdAndHospital_IdOrderByRequestedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(req));

        assertThat(service.getRequest(req.getId())).isNotNull();
        assertThat(service.listRequests(null)).hasSize(1);
        assertThat(service.listRequests("REQUESTED")).hasSize(1);
        assertThat(service.listRequestsForPatient(patientId)).hasSize(1);
    }

    @Test
    void aTerminalRequestCannotBeCancelledOrCrossmatchedAgainst() {
        TransfusionRequest done = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        done.setStatus(TransfusionRequestStatus.COMPLETED);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = done.getId();
        UUID unitId = donor.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.cancelRequest(requestId, "Too late"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("request is closed");
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("request is closed");
        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void aTerminalUnitCannotBeCrossmatched() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit discarded = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.DISCARDED);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(discarded);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no longer usable");
    }

    @Test
    void anUntypedPatientCannotBeCrossmatchedAgainstAtAll() {
        // Emergency release issues O negative uncrossmatched instead — there is
        // nothing to match against.
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);

        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no type and screen on record");
    }

    @Test
    void crossmatchesAreListedForARequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.CROSSMATCHED);
        when(crossmatchRepository.findByRequest_IdOrderByPerformedAtDesc(req.getId()))
            .thenReturn(List.of(TransfusionCrossmatch.builder()
                .request(req).bloodUnit(donor).hospital(hospital)
                .compatible(Boolean.TRUE)
                .performedAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusHours(48))
                .build()));

        assertThat(service.listCrossmatches(req.getId())).singleElement()
            .satisfies(c -> assertThat(c.getUsable()).isTrue());
    }

    @Test
    void anExpiredUnitIsRefusedAtIssueAndAtTheBedside() {
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit stale = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.ISSUED);
        stale.setExpiresOn(LocalDate.now().minusDays(1));
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), stale.getId()))
            .thenReturn(Optional.empty());
        when(administrationRepository.findByBloodUnit_Id(stale.getId())).thenReturn(Optional.empty());

        UUID requestId = req.getId();
        UUID staleId = stale.getId();
        TransfusionAdministrationRequestDTO hangStale = hangRequest(req, stale, second);

        assertThatThrownBy(() -> service.issueUnit(requestId, staleId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("must not be used");
        assertThatThrownBy(() -> service.startAdministration(hangStale))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("must not be used");
    }

    @Test
    void aCallerWithNoStaffProfileHereCannotTransfuse() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.ISSUED);
        when(administrationRepository.findByBloodUnit_Id(donor.getId())).thenReturn(Optional.empty());
        when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId)).thenReturn(Optional.empty());

        TransfusionAdministrationRequestDTO hang = hangRequest(req, donor, second);

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void anUnauthenticatedActorResolvesToNoStaffRatherThanThrowing() {
        // currentStaff() is best-effort on the recording paths: a null actor
        // leaves the attribution blank rather than losing the clinical write.
        when(roleValidator.getCurrentUserId()).thenReturn(null);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());

        PatientBloodGroupResponseDTO saved = service.recordBloodGroup(PatientBloodGroupRequestDTO.builder()
            .patientId(patientId)
            .aboGroup(AboGroup.O)
            .rhFactor(RhFactor.NEGATIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE)
            .build());

        assertThat(saved.getPerformedByName()).isNull();
    }

    @Test
    void aFinishedTransfusionCannotBeCompletedOrStoppedAgain() {
        TransfusionAdministration admin = inProgress();
        admin.setStatus(TransfusionAdministrationStatus.COMPLETED);

        UUID administrationId = admin.getId();

        assertThatThrownBy(() -> service.completeAdministration(administrationId, 200))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already finished");
        assertThatThrownBy(() -> service.stopAdministration(administrationId, "Too late"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already finished");
    }

    @Test
    void stoppingAnInProgressTransfusionRecordsTheReason() {
        TransfusionAdministration admin = inProgress();

        service.stopAdministration(admin.getId(), "Line infiltrated");

        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.STOPPED);
        assertThat(admin.getStopReason()).isEqualTo("Line infiltrated");
        assertThat(admin.getCompletedAt()).isNotNull();
    }

    @Test
    void completingTheLastOutstandingUnitCompletesTheRequest() {
        TransfusionAdministration admin = inProgress();
        admin.getRequest().setUnitsRequested(1);
        BloodUnit unitOnRequest = admin.getBloodUnit();
        // After completion the unit is TRANSFUSED, so nothing is outstanding.
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(admin.getRequest().getId()))
            .thenReturn(List.of(unitOnRequest));

        var events = org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);
        service.setEventPublisher(events);

        service.completeAdministration(admin.getId(), 300);

        assertThat(admin.getRequest().getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
        // QA r115: a finished transfusion is handed to billing, for a request no visit bills.
        verify(events).publishEvent(new com.example.hms.event.BillableOrderServedEvent(
            com.example.hms.service.billing.BillableOrderType.TRANSFUSION, admin.getRequest().getId(), hospitalId));
    }

    @Test
    void completingOneOfTwoUnitsWithNothingOutstandingCompletesAndBills() {
        TransfusionAdministration admin = inProgress();
        admin.getRequest().setUnitsRequested(2);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(admin.getRequest().getId()))
            .thenReturn(List.of(admin.getBloodUnit()));
        var events = org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);
        service.setEventPublisher(events);
        service.completeAdministration(admin.getId(), 300);
        assertThat(admin.getRequest().getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
        verify(events).publishEvent(new com.example.hms.event.BillableOrderServedEvent(
            com.example.hms.service.billing.BillableOrderType.TRANSFUSION, admin.getRequest().getId(), hospitalId));
    }

    @Test
    void aReassignedBagIsNotReturnedUnderThePreviousRequestLock() {
        BloodUnit bag = issuedBagOfACancelledRequest();
        UUID original = UUID.randomUUID();
        when(unitRepository.findRequestIdForReturn(bag.getId())).thenReturn(Optional.of(original));
        var fit = returned(com.example.hms.enums.BloodUnitReturnOutcome.FIT_FOR_STOCK, true, true, null);
        assertThatThrownBy(() -> service.recordUnitReturn(bag.getId(), fit)).isInstanceOf(BusinessException.class);
        var order = org.mockito.Mockito.inOrder(unitRepository, requestRepository);
        order.verify(unitRepository).findRequestIdForReturn(bag.getId());
        order.verify(requestRepository).lockById(original);
        order.verify(unitRepository).lockById(bag.getId());
        order.verify(unitRepository).findById(bag.getId());
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void unrecoveredAndUnusedStayIssuedInEitherOrder(boolean missingFirst) {
        BloodUnit missing = issuedBagOfACancelledRequest();
        var parent = missing.getRequest();
        parent.setStatus(TransfusionRequestStatus.ISSUED);
        BloodUnit unused = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        unused.setRequest(parent);
        when(unitRepository.findRequestIdForReturn(unused.getId())).thenReturn(Optional.of(parent.getId()));
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(parent.getId())).thenReturn(List.of(missing, unused));
        var events = org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);
        service.setEventPublisher(events);
        var lost = returned(com.example.hms.enums.BloodUnitReturnOutcome.NOT_RECOVERED, null, null, "unknown");
        if (missingFirst) service.recordUnitReturn(missing.getId(), lost);
        service.recordUnitReturn(unused.getId(), returned(com.example.hms.enums.BloodUnitReturnOutcome.FIT_FOR_STOCK,
            true, true, null));
        if (!missingFirst) service.recordUnitReturn(missing.getId(), lost);
        assertThat(parent.getStatus()).isEqualTo(TransfusionRequestStatus.ISSUED);
        org.mockito.Mockito.verifyNoInteractions(events);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void administeredAndUnrecoveredCompleteOnceInEitherOrder(boolean missingFirst) {
        var administration = inProgress();
        var parent = administration.getRequest();
        parent.setStatus(TransfusionRequestStatus.ISSUED);
        BloodUnit missing = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        missing.setRequest(parent);
        when(unitRepository.findRequestIdForReturn(missing.getId())).thenReturn(Optional.of(parent.getId()));
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(parent.getId()))
            .thenReturn(List.of(administration.getBloodUnit(), missing));
        var events = org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);
        service.setEventPublisher(events);
        var lost = returned(com.example.hms.enums.BloodUnitReturnOutcome.NOT_RECOVERED, null, null, "unknown");
        if (missingFirst) service.recordUnitReturn(missing.getId(), lost);
        service.completeAdministration(administration.getId(), 300);
        if (!missingFirst) service.recordUnitReturn(missing.getId(), lost);
        assertThat(parent.getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
        verify(events).publishEvent(new com.example.hms.event.BillableOrderServedEvent(
            com.example.hms.service.billing.BillableOrderType.TRANSFUSION, parent.getId(), hospitalId));
    }

    @Test
    void returningTheOnlyIssuedBagRestoresTheOpenRequest() {
        BloodUnit bag = issuedBagOfACancelledRequest();
        TransfusionRequest parent = bag.getRequest();
        parent.setStatus(TransfusionRequestStatus.ISSUED);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(parent.getId())).thenReturn(List.of(bag));
        service.recordUnitReturn(bag.getId(), returned(com.example.hms.enums.BloodUnitReturnOutcome.FIT_FOR_STOCK,
            true, true, null));
        assertThat(parent.getStatus()).isEqualTo(TransfusionRequestStatus.REQUESTED);
    }

    @Test
    void aRequestStaysOpenWhileAnyUnitIsStillOutstanding() {
        TransfusionAdministration admin = inProgress();
        BloodUnit stillHeld = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.CROSSMATCHED);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(admin.getRequest().getId()))
            .thenReturn(List.of(admin.getBloodUnit(), stillHeld));

        service.completeAdministration(admin.getId(), 300);

        assertThat(admin.getRequest().getStatus()).isNotEqualTo(TransfusionRequestStatus.COMPLETED);
    }

    @Test
    void administrationsAndReactionsAreReadableForAPatient() {
        TransfusionAdministration admin = inProgress();
        when(administrationRepository.findByPatient_IdAndHospital_IdOrderByStartedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(admin));
        when(reactionRepository.findByPatient_IdAndHospital_IdOrderByOnsetAtDesc(patientId, hospitalId))
            .thenReturn(List.of(TransfusionReaction.builder()
                .administration(admin).patient(patient).hospital(hospital)
                .reactionType(TransfusionReactionType.ALLERGIC)
                .severity(TransfusionReactionSeverity.MILD)
                .onsetAt(LocalDateTime.now())
                .signsSymptoms("Urticaria")
                .reportedAt(LocalDateTime.now())
                .build()));

        assertThat(service.listAdministrationsForPatient(patientId)).hasSize(1);
        assertThat(service.listReactionsForPatient(patientId)).singleElement()
            .satisfies(r -> assertThat(r.getSevere()).isFalse());
    }

    @Test
    void aUnitAtAnotherHospitalIsNotFoundRatherThanForbidden() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        BloodUnit foreign = BloodUnit.builder().hospital(other).build();
        UUID id = UUID.randomUUID();
        foreign.setId(id);
        when(unitRepository.findById(id)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.discardUnit(id, "Not mine"))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── Platelets: this facility's protocol, signed off 2026-08-25 ───────
    //
    // Exercised through the service, not just against AboGroup, because the
    // Rh half depends on patient demographics the enum deliberately does not
    // see, and the override path lives here.

    private TransfusionRequest plateletRequest(PatientBloodGroup grp) {
        TransfusionRequest r = TransfusionRequest.builder()
            .patient(patient)
            .hospital(hospital)
            .bloodGroup(grp)
            .productType(BloodProductType.PLATELETS)
            .unitsRequested(1)
            .indication("Thrombocytopenia")
            .urgency(TransfusionUrgency.ROUTINE)
            .status(TransfusionRequestStatus.REQUESTED)
            .requestedAt(LocalDateTime.now())
            .build();
        r.setId(UUID.randomUUID());
        when(requestRepository.findById(r.getId())).thenReturn(Optional.of(r));
        return r;
    }

    private CrossmatchRequestDTO crossmatchWithReason(BloodUnit unit, String reason) {
        return CrossmatchRequestDTO.builder()
            .bloodUnitId(unit.getId())
            .compatible(Boolean.TRUE)
            .incompatibilityReason(reason)
            .build();
    }

    @Test
    void oPlateletsCannotBeRecordedCompatibleForAnARecipient() {
        // The one ABO exclusion the protocol keeps.
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("incompatible");
    }

    @Test
    void aReasonDoesNotOverrideThePlateletAboExclusion() {
        // An override reason is not a substitute for the one ABO rule.
        TransfusionRequest req = plateletRequest(
            group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = crossmatchWithReason(donor, "No other units held");

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void aboIncompatiblePlateletsAreAcceptedWhereTheProtocolAllowsThem() {
        // B receiving O platelets: permitted, and the asymmetry with A is
        // the protocol as signed off.
        patient.setGender("M");
        patient.setDateOfBirth(java.time.LocalDate.of(1990, 1, 1));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.B, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);

        assertThatCode(() -> service.recordCrossmatch(req.getId(), compatibleCrossmatch(donor)))
            .doesNotThrowAnyException();
    }

    @Test
    void aManMayReceiveRhPositivePlateletsWithNoOverrideNeeded() {
        patient.setGender("M");
        patient.setDateOfBirth(java.time.LocalDate.of(1985, 4, 2));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);

        assertThatCode(() -> service.recordCrossmatch(req.getId(), compatibleCrossmatch(donor)))
            .doesNotThrowAnyException();
    }

    @Test
    void aWomanUnderFiftyFiveIsRefusedRhPositivePlateletsWithoutAReason() {
        patient.setGender("F");
        patient.setDateOfBirth(java.time.LocalDate.of(1995, 6, 1));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class)
            // The refusal must say how to proceed, not just that it refused.
            .hasMessageContaining("reason to override");
    }

    @Test
    void aRecordedReasonCarriesThePlateletRhRestriction() {
        patient.setGender("F");
        patient.setDateOfBirth(java.time.LocalDate.of(1995, 6, 1));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);

        assertThatCode(() -> service.recordCrossmatch(req.getId(),
            crossmatchWithReason(donor, "Only units held; haematologist consulted")))
            .doesNotThrowAnyException();
    }

    @Test
    void aShortReasonDoesNotCarryThePlateletRhRestriction() {
        // QA r81 D4108 class: « ok » is not an override reason.
        patient.setGender("F");
        patient.setDateOfBirth(java.time.LocalDate.of(1995, 6, 1));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = crossmatchWithReason(donor, "ok");

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("clinical.override.reasonMin"));
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    void anUnrecordedGenderIsProtectedRatherThanPermitted() {
        // gender is free text with no canonical vocabulary, so this is the
        // common case, not the exotic one.
        patient.setGender(null);
        patient.setDateOfBirth(java.time.LocalDate.of(1995, 6, 1));
        TransfusionRequest req = plateletRequest(
            group(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE));
        BloodUnit donor = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PLATELETS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = compatibleCrossmatch(donor);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void theRhOverrideDoesNotLeakIntoRedCells() {
        // Red cells keep the unconditional rule: a reason must not buy an
        // Rh-positive red cell unit for an Rh-negative recipient.
        patient.setGender("M");
        patient.setDateOfBirth(java.time.LocalDate.of(1985, 4, 2));
        TransfusionRequest req = request(
            group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit donor = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        UUID requestId = req.getId();
        CrossmatchRequestDTO verdict = crossmatchWithReason(donor, "Nothing else available");

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, verdict))
            .isInstanceOf(BusinessException.class);
    }

    // ── QA D930 class (round 16 siblings): the requester cancels ────────

    private static Staff requester(UUID userId) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(userId);
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        return staff;
    }

    private static void signInAs(UUID userId) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(userId);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    @Test
    void d930_aColleagueCannotCancelAnotherCliniciansRequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        req.setRequestedBy(requester(UUID.randomUUID()));
        UUID requestId = req.getId();
        signInAs(UUID.randomUUID());
        try {
            // Review of #976: the refusal states the requester-only rule (its
            // own key), not the generic identity.notCaller message.
            assertThatThrownBy(() -> service.cancelRequest(requestId, "Not mine"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                .extracting(Throwable::getMessage)
                .isIn("transfusion.request.cancel.requesterOnly",
                    "Only the clinician who requested this transfusion can cancel it.");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.REQUESTED);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void d930_theRequesterCancelsHerRequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        UUID me = UUID.randomUUID();
        req.setRequestedBy(requester(me));
        signInAs(me);
        try {
            service.cancelRequest(req.getId(), "Patient stabilised");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.CANCELLED);
    }

    // ── QA round 33: CX-011 consumers, CX-008 lifecycle ─────────────────

    /** r33ScreenAndBedside: a request whose bag was crossmatched and issued, with a running administration. */
    private TransfusionAdministration runningOn(TransfusionRequest request, BloodUnit bag) {
        bag.setRequest(request);
        request.setStatus(TransfusionRequestStatus.ISSUED);
        TransfusionAdministration running = TransfusionAdministration.builder()
            .request(request).bloodUnit(bag).patient(patient).hospital(hospital)
            .status(TransfusionAdministrationStatus.IN_PROGRESS)
            .startedAt(LocalDateTime.now().minusMinutes(10))
            .build();
        running.setId(UUID.randomUUID());
        when(administrationRepository.findById(running.getId())).thenReturn(Optional.of(running));
        when(administrationRepository.save(any(TransfusionAdministration.class))).thenAnswer(call -> call.getArgument(0));
        when(administrationRepository.existsByRequest_Id(request.getId())).thenReturn(true);
        when(unitRepository.findRequestIdForReturn(bag.getId())).thenReturn(Optional.of(request.getId()));
        when(administrationRepository.findByBloodUnit_Id(bag.getId())).thenReturn(Optional.of(running));
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of(bag));
        return running;
    }

    private TransfusionAdministration running() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        return runningOn(request, unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED));
    }

    private TransfusionReactionRequestDTO reactionNow() {
        return TransfusionReactionRequestDTO.builder()
            .reactionType(TransfusionReactionType.ALLERGIC)
            .severity(TransfusionReactionSeverity.MILD)
            .onsetAt(LocalDateTime.now())
            .signsSymptoms("Urticaire")
            .build();
    }

    @Test
    void stoppingDiscardsTheOpenedBagAndClosesARequestWithNothingLeft_CX008() {
        TransfusionAdministration running = running();
        running.getRequest().setUnitsRequested(2);

        service.stopAdministration(running.getId(), "  Voie veineuse perdue  ");

        assertThat(running.getStatus()).isEqualTo(TransfusionAdministrationStatus.STOPPED);
        assertThat(running.getStopReason()).isEqualTo("Voie veineuse perdue");
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);
        assertThat(running.getBloodUnit().getDiscardReason()).isEqualTo("Voie veineuse perdue");
        assertThat(running.getRequest().getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
    }

    @Test
    void aStopReasonLongerThanItsColumnIsRefusedOnItsField_CX008() {
        TransfusionAdministration running = running();
        UUID id = running.getId();
        String tooLong = "x".repeat(501);

        assertThatThrownBy(() -> service.stopAdministration(id, tooLong))
            .isInstanceOf(FieldBusinessException.class);
        assertThat(running.isInProgress()).isTrue();
    }

    @Test
    void aSecondBagStillOutKeepsTheRequestOpenAfterAStop_CX008() {
        TransfusionAdministration running = running();
        BloodUnit other = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(running.getRequest().getId()))
            .thenReturn(List.of(running.getBloodUnit(), other));

        service.stopAdministration(running.getId(), "Voie veineuse perdue");

        assertThat(running.getRequest().getStatus()).isEqualTo(TransfusionRequestStatus.ISSUED);
    }

    @Test
    void aReactionStopsQuarantinesAndClosesTheRequest_CX008() {
        TransfusionAdministration running = running();
        running.getRequest().setUnitsRequested(2);
        when(reactionRepository.save(any(TransfusionReaction.class))).thenAnswer(call -> call.getArgument(0));

        service.recordReaction(running.getId(), reactionNow());

        assertThat(running.getStatus()).isEqualTo(TransfusionAdministrationStatus.STOPPED);
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.QUARANTINED);
        assertThat(running.getRequest().getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
    }

    /** QA D4160 (r81, r82): the nurse stops the bag first, then writes the reaction: the bag is quarantined. */
    @Test
    void d4160_aBagStoppedAtTheBedsideThenReportedForAReactionIsQuarantined() {
        TransfusionAdministration running = running();
        when(reactionRepository.save(any(TransfusionReaction.class))).thenAnswer(call -> call.getArgument(0));
        service.stopAdministration(running.getId(), "Frissons, arrêt de la poche");
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);

        service.recordReaction(running.getId(), reactionNow());

        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.QUARANTINED);
        assertThat(running.getBloodUnit().isAssignable()).isFalse();
        assertThat(running.getBloodUnit().isTerminal()).isTrue();
    }

    @Test
    void d4160_aBagTheLaboratoryAlreadyDestroyedStaysDestroyed() {
        TransfusionAdministration running = running();
        when(reactionRepository.save(any(TransfusionReaction.class))).thenAnswer(call -> call.getArgument(0));
        service.stopAdministration(running.getId(), "Voie veineuse perdue");
        running.getBloodUnit().setDiscardReason("Détruite après enquête");

        service.recordReaction(running.getId(), reactionNow());

        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);
        assertThat(running.getBloodUnit().getDiscardReason()).isEqualTo("Détruite après enquête");
    }

    @Test
    void aDelayedReactionLeavesATransfusedBagTransfused_CX008() {
        TransfusionAdministration done = running();
        done.setStatus(TransfusionAdministrationStatus.COMPLETED);
        done.getBloodUnit().setStatus(BloodUnitStatus.TRANSFUSED);
        when(reactionRepository.save(any(TransfusionReaction.class))).thenAnswer(call -> call.getArgument(0));

        service.recordReaction(done.getId(), reactionNow());

        assertThat(done.getStatus()).isEqualTo(TransfusionAdministrationStatus.COMPLETED);
        assertThat(done.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.TRANSFUSED);
        assertThat(done.getBloodUnit().getDiscardReason()).isNull();
    }

    @Test
    void aRunningBagCannotBeDiscardedFromStock_CX008() {
        TransfusionAdministration running = running();
        UUID unitId = running.getBloodUnit().getId();

        assertThatThrownBy(() -> service.discardUnit(unitId, "Rupture de chaine du froid"))
            .isInstanceOf(BusinessException.class);
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void aRequestWithBloodRunningCannotBeCancelled_CX008() {
        TransfusionAdministration running = running();
        UUID requestId = running.getRequest().getId();
        when(administrationRepository.existsByRequest_IdAndStatus(requestId, TransfusionAdministrationStatus.IN_PROGRESS))
            .thenReturn(Boolean.TRUE);

        assertThatThrownBy(() -> service.cancelRequest(requestId, "Plus indiquee"))
            .isInstanceOf(BusinessException.class);
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void cancellingNeverPutsAHungBagBackInStock_CX008() {
        TransfusionAdministration stopped = running();
        stopped.setStatus(TransfusionAdministrationStatus.STOPPED);
        BloodUnit heldOnly = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        UUID requestId = stopped.getRequest().getId();
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(requestId))
            .thenReturn(List.of(stopped.getBloodUnit(), heldOnly));

        service.cancelRequest(requestId, "Plus indiquee");

        assertThat(stopped.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(heldOnly.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);
    }

    @Test
    void aBagIssuedForAnotherRequestCannotBeHungOnThisOne() {
        TransfusionRequest here = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        TransfusionRequest elsewhere = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(elsewhere);
        TransfusionAdministrationRequestDTO hang = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(here.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build();

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessageContaining("not issued for this request");
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void aGroupCorrectedAfterIssueStopsTheBagAtTheBedside_CX011() {
        TransfusionRequest request = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        usableCrossmatch(request, bag);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        TransfusionAdministrationRequestDTO hang = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build();

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessageContaining("changed after its crossmatch");
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void theSecondCheckerCanBeNamedByUser_CX008() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        UUID secondUserId = UUID.randomUUID();
        when(staffRepository.findByUserIdAndHospitalId(secondUserId, hospitalId)).thenReturn(Optional.of(second));
        when(administrationRepository.save(any(TransfusionAdministration.class))).thenAnswer(call -> call.getArgument(0));

        service.startAdministration(TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByUserId(secondUserId).build());

        org.mockito.ArgumentCaptor<TransfusionAdministration> saved =
            org.mockito.ArgumentCaptor.forClass(TransfusionAdministration.class);
        verify(administrationRepository).save(saved.capture());
        assertThat(saved.getValue().getVerifiedBy()).isSameAs(second);
    }

    @Test
    void theCallerCannotBeTheSecondCheckerByUserEither_CX008() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        TransfusionAdministrationRequestDTO self = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByUserId(callerUserId).build();
        caller.setActive(true);

        assertThatThrownBy(() -> service.startAdministration(self))
            .isInstanceOf(BusinessException.class).hasMessageContaining("requires two people");
    }

    @Test
    void noSecondCheckerAtAllIsRefusedOnItsField_CX008() {
        TransfusionAdministrationRequestDTO none = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(UUID.randomUUID()).bloodUnitId(UUID.randomUUID()).build();

        assertThatThrownBy(() -> service.startAdministration(none))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("verifiedByStaffId"));
    }

    private TransfusionCrossmatch usableCrossmatch(TransfusionRequest request, BloodUnit bag) {
        TransfusionCrossmatch crossmatch = TransfusionCrossmatch.builder()
            .request(request).bloodUnit(bag).hospital(hospital).compatible(Boolean.TRUE)
            .performedAt(LocalDateTime.now().minusHours(2))
            .expiresAt(LocalDateTime.now().plusHours(24))
            .build();
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(request.getId(), bag.getId()))
            .thenReturn(Optional.of(crossmatch));
        when(unitRepository.save(any(BloodUnit.class))).thenAnswer(call -> call.getArgument(0));
        return crossmatch;
    }

    @Test
    void aDiscardedBagCannotBeIssuedOnAnOldCrossmatch() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.DISCARDED);
        usableCrossmatch(request, bag);
        UUID requestId = request.getId();
        UUID unitId = bag.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no longer usable");
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);
    }

    @Test
    void aCrossmatchDoneBeforeANewPositiveScreenMustBeRepeated_CX011() {
        PatientBloodGroup repeat = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        repeat.setPerformedAt(LocalDateTime.now().minusMinutes(5));
        TransfusionRequest request = request(repeat, TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        usableCrossmatch(request, bag);
        UUID requestId = request.getId();
        UUID unitId = bag.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Repeat the crossmatch");
    }

    @Test
    void aRoutineRepeatWithTheSameResultKeepsTheCrossmatchGood_CX011() {
        PatientBloodGroup repeat = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        repeat.setPerformedAt(LocalDateTime.now().minusMinutes(5));
        TransfusionRequest request = request(repeat, TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        usableCrossmatch(request, bag);

        service.issueUnit(request.getId(), bag.getId());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void emergencyReleaseStillGoesOutWhateverTheScreenSays_CX011() {
        PatientBloodGroup lapsed = group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        lapsed.setExpiresAt(LocalDateTime.now().minusHours(1));
        TransfusionRequest request = request(lapsed, TransfusionUrgency.EMERGENCY);
        BloodUnit onegative = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        usableCrossmatch(request, onegative);

        service.issueUnit(request.getId(), onegative.getId());

        assertThat(onegative.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void anIncompatibleVerdictReleasesTheBagItHadReserved() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(request);
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> call.getArgument(0));

        service.recordCrossmatch(request.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(bag.getId()).compatible(Boolean.FALSE).incompatibilityReason("Agglutination").build());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);
    }

    @Test
    void aBagHeldForAnotherRequestCannotBeCrossmatchedHere() {
        TransfusionRequest here = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        TransfusionRequest elsewhere = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit reserved = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        reserved.setRequest(elsewhere);
        BloodUnit issued = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        issued.setRequest(elsewhere);
        UUID hereId = here.getId();
        CrossmatchRequestDTO onReserved = compatibleCrossmatch(reserved);
        CrossmatchRequestDTO onIssued = compatibleCrossmatch(issued);

        assertThatThrownBy(() -> service.recordCrossmatch(hereId, onReserved)).isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> service.recordCrossmatch(hereId, onIssued)).isInstanceOf(FieldBusinessException.class);
    }

    @Test
    void aBagIssuedHereFoundIncompatibleGoesBackAndCannotBeHung_CX011() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> {
            TransfusionCrossmatch saved = call.getArgument(0);
            when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(request.getId(), bag.getId()))
                .thenReturn(Optional.of(saved));
            return saved;
        });

        service.recordCrossmatch(request.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(bag.getId()).compatible(Boolean.FALSE).incompatibilityReason("Anti-K").build());

        assertThat(bag.getStatus()).as("out until the laboratory records its return (QA D4178)").isEqualTo(BloodUnitStatus.ISSUED);
        TransfusionAdministrationRequestDTO hang = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build();
        assertThatThrownBy(() -> service.startAdministration(hang)).isInstanceOf(FieldBusinessException.class);
        verify(administrationRepository, never()).save(any());
    }

    // ---- A result on a bag out of the lab (coordinator finding, round 34).

    private CrossmatchRequestDTO incompatible(BloodUnit bag) {
        return CrossmatchRequestDTO.builder().bloodUnitId(bag.getId()).compatible(Boolean.FALSE)
            .incompatibilityReason("Anti-K").build();
    }

    private List<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> filedItems(int count) {
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.clinical.CreateInBasketItemRequest> items =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest.class);
        verify(inBasketService, org.mockito.Mockito.times(count)).createItemInNewTransaction(items.capture());
        return items.getAllValues();
    }

    /** Behaviour change: this used to be refused ("a hung bag takes no new crossmatch"), which hid the result. */
    @Test
    void aRunningBagTakesAResultAndStaysWhatItIs() {
        TransfusionAdministration running = running();
        TransfusionRequest request = running.getRequest();
        BloodUnit bag = running.getBloodUnit();
        UUID doctor = UUID.randomUUID();
        UUID nurse = UUID.randomUUID();
        request.setRequestedBy(requester(doctor));
        running.setAdministeredBy(requester(nurse));
        patient.setFirstName("Awa");
        patient.setLastName("Kabore");

        service.recordCrossmatch(request.getId(), incompatible(bag));

        assertThat(bag.getStatus()).as("not back at the lab").isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(running.getStatus()).as("not stopped: the clinician decides").isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
        assertThat(request.getStatus()).isEqualTo(TransfusionRequestStatus.ISSUED);
        var items = filedItems(2);
        assertThat(items).extracting(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest::getRecipientUserId)
            .containsExactlyInAnyOrder(doctor, nurse);
        assertThat(items).allSatisfy(item -> {
            assertThat(item.getPriority()).isEqualTo(com.example.hms.enums.InBasketPriority.URGENT);
            assertThat(item.getBodyKey()).isEqualTo(TransfusionServiceImpl.INCOMPATIBLE_RUNNING_BODY_KEY);
            assertThat(item.getTitleKey()).isEqualTo(TransfusionServiceImpl.INCOMPATIBLE_TITLE_KEY);
            assertThat(item.getBodyArgs()).containsExactly(bag.getUnitNumber(), "Awa Kabore");
            assertThat(item.getTitleArgs()).containsExactly(bag.getUnitNumber());
            assertThat(item.getPatientId()).isEqualTo(patientId);
        });
    }

    @Test
    void aRunningBagShowsTheResultOnThePanel() {
        TransfusionAdministration running = running();
        TransfusionCrossmatch result = TransfusionCrossmatch.builder().request(running.getRequest())
            .bloodUnit(running.getBloodUnit()).hospital(hospital).compatible(Boolean.FALSE)
            .incompatibilityReason("Anti-K").performedAt(LocalDateTime.now()).expiresAt(LocalDateTime.now().plusHours(1)).build();
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(running.getRequest().getId(), running.getBloodUnit().getId()))
            .thenReturn(Optional.of(result));
        when(administrationRepository.findByPatient_IdAndHospital_IdOrderByStartedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(running));

        var panel = service.listAdministrationsForPatient(patientId);

        assertThat(panel).singleElement().satisfies(row -> {
            assertThat(row.getCrossmatch().getCompatible()).isFalse();
            assertThat(row.getCrossmatch().getIncompatibilityReason()).isEqualTo("Anti-K");
        });
    }

    @Test
    void anAdministrationWithNoCrossmatchReadsNone() {
        TransfusionAdministration running = running();
        when(administrationRepository.findByPatient_IdAndHospital_IdOrderByStartedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(running));
        assertThat(service.listAdministrationsForPatient(patientId).get(0).getCrossmatch()).isNull();
    }

    @Test
    void theRequesterWhoHangsItIsToldOnce() {
        TransfusionAdministration running = running();
        UUID sameUser = UUID.randomUUID();
        running.getRequest().setRequestedBy(requester(sameUser));
        running.setAdministeredBy(requester(sameUser));

        service.recordCrossmatch(running.getRequest().getId(), incompatible(running.getBloodUnit()));

        assertThat(filedItems(1).get(0).getRecipientUserId()).isEqualTo(sameUser);
    }

    @Test
    void aBagOutAndNotHungStaysOutAndTheRequesterIsTold() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        UUID doctor = UUID.randomUUID();
        request.setRequestedBy(requester(doctor));
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);

        service.recordCrossmatch(request.getId(), incompatible(bag));

        // QA D4178 review: the bag is out; it comes back only through the laboratory's recorded return.
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        var items = filedItems(1);
        assertThat(items.get(0).getRecipientUserId()).isEqualTo(doctor);
        assertThat(items.get(0).getBodyKey()).isEqualTo(TransfusionServiceImpl.INCOMPATIBLE_ISSUED_BODY_KEY);
    }

    @Test
    void aBagStillAtTheLabTellsNobody() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        request.setRequestedBy(requester(UUID.randomUUID()));
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(request);

        service.recordCrossmatch(request.getId(), incompatible(bag));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    @Test
    void theSameResultRecordedAgainIsNotASecondAlert() {
        TransfusionAdministration running = running();
        running.getRequest().setRequestedBy(requester(UUID.randomUUID()));
        TransfusionCrossmatch earlier = TransfusionCrossmatch.builder().request(running.getRequest())
            .bloodUnit(running.getBloodUnit()).hospital(hospital).compatible(Boolean.FALSE).build();
        earlier.setId(UUID.randomUUID());
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(running.getRequest().getId(), running.getBloodUnit().getId()))
            .thenReturn(Optional.of(earlier));

        service.recordCrossmatch(running.getRequest().getId(), incompatible(running.getBloodUnit()));

        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    @Test
    void aFailedNotificationNeverUndoesTheResult() {
        TransfusionAdministration running = running();
        running.getRequest().setRequestedBy(requester(UUID.randomUUID()));
        running.setAdministeredBy(requester(UUID.randomUUID()));
        when(inBasketService.createItemInNewTransaction(any())).thenThrow(new IllegalStateException("down"));

        assertThat(service.recordCrossmatch(running.getRequest().getId(), incompatible(running.getBloodUnit())).getCompatible()).isFalse();

        // One failing does not cost the other its item.
        filedItems(2);
    }

    @Test
    void aRequestWithNoRequesterStillTellsTheNurse() {
        TransfusionAdministration running = running();
        UUID nurse = UUID.randomUUID();
        running.setAdministeredBy(requester(nurse));

        service.recordCrossmatch(running.getRequest().getId(), incompatible(running.getBloodUnit()));

        assertThat(filedItems(1).get(0).getRecipientUserId()).isEqualTo(nurse);
    }

    // ---- QA CX-012: a result on a bag issued to this request stands.

    private final java.util.Map<String, TransfusionCrossmatch> keptRows = new java.util.HashMap<>();

    /** The one row per (request, unit), kept as the database keeps it. */
    private void keepCrossmatchRows() {
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(any(), any())).thenAnswer(call ->
            Optional.ofNullable(keptRows.get(call.getArgument(0) + "/" + call.getArgument(1))));
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> {
            TransfusionCrossmatch row = call.getArgument(0);
            keptRows.put(row.getRequest().getId() + "/" + row.getBloodUnit().getId(), row);
            return row;
        });
    }

    private void assertTheResultStands(TransfusionRequest req, BloodUnit bag) {
        UUID requestId = req.getId();
        CrossmatchRequestDTO later = compatibleCrossmatch(bag);
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, later))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> assertThat(e.getField()).isEqualTo("compatible"));
        TransfusionCrossmatch row = keptRows.get(requestId + "/" + bag.getId());
        assertThat(row.getCompatible()).isFalse();
        assertThat(row.getIncompatibilityReason()).isEqualTo("Anti-K");
    }

    @Test
    void cx012_anIncompatibleResultOnAnIssuedBagIsNotOverwritten() {
        keepCrossmatchRows();
        TransfusionRequest req = request(group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        service.recordCrossmatch(req.getId(), compatibleCrossmatch(bag));
        service.issueUnit(req.getId(), bag.getId());
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);

        service.recordCrossmatch(req.getId(), incompatible(bag));

        // QA D4178 review: the bag is out; it comes back only through the laboratory's recorded return.
        assertThat(bag.getStatus()).as("the fact outlives the bag's status").isEqualTo(BloodUnitStatus.ISSUED);
        assertTheResultStands(req, bag);
    }

    @Test
    void cx012_aBagReleasedWithNoCrossmatchThenFoundIncompatibleStandsToo() {
        keepCrossmatchRows();
        TransfusionRequest req = request(group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(req);

        service.recordCrossmatch(req.getId(), incompatible(bag));

        assertTheResultStands(req, bag);
    }

    @Test
    void cx012_aBagNeverIssuedKeepsTheLabsCorrection() {
        keepCrossmatchRows();
        TransfusionRequest req = request(group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        service.recordCrossmatch(req.getId(), compatibleCrossmatch(bag));
        service.recordCrossmatch(req.getId(), incompatible(bag));
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);

        service.recordCrossmatch(req.getId(), compatibleCrossmatch(bag));

        TransfusionCrossmatch row = keptRows.get(req.getId() + "/" + bag.getId());
        assertThat(row.getCompatible()).isTrue();
        assertThat(row.getIncompatibilityReason()).isNull();
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);
    }

    @Test
    void cx012_aNewRequestOfTheSamePatientDoesNotGetRoundIt() {
        TransfusionRequest req = request(group(AboGroup.AB, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.RETURNED);
        when(crossmatchRepository.existsStandingIncompatibleForPatient(bag.getId(), patientId, req.getId())).thenReturn(true);
        UUID requestId = req.getId();
        CrossmatchRequestDTO later = compatibleCrossmatch(bag);

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, later))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> assertThat(e.getField()).isEqualTo("compatible"));
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    void aBagThatRanOutOfDateWhileRunningStillTakesTheResult() {
        TransfusionAdministration running = running();
        running.getBloodUnit().setExpiresOn(LocalDate.now().minusDays(1));

        assertThat(service.recordCrossmatch(running.getRequest().getId(), incompatible(running.getBloodUnit())).getCompatible()).isFalse();
    }

    @Test
    void aBagHungForAnotherRequestStaysClosed() {
        TransfusionAdministration running = running();
        TransfusionRequest other = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        UUID otherId = other.getId();
        CrossmatchRequestDTO result = incompatible(running.getBloodUnit());

        assertThatThrownBy(() -> service.recordCrossmatch(otherId, result)).isInstanceOf(FieldBusinessException.class);
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    /** Behaviour change: an INCOMPATIBLE result on it is now recorded and told (TransfusionEmergencyReleaseTest). */
    @Test
    void aFinishedBagStillTakesNoCompatibleResult() {
        TransfusionAdministration running = running();
        running.setStatus(TransfusionAdministrationStatus.COMPLETED);
        running.getBloodUnit().setStatus(BloodUnitStatus.TRANSFUSED);
        UUID requestId = running.getRequest().getId();
        CrossmatchRequestDTO result = compatibleCrossmatch(running.getBloodUnit());

        assertThatThrownBy(() -> service.recordCrossmatch(requestId, result)).isInstanceOf(FieldBusinessException.class);
    }

    @Test
    void anEmergencyReleaseIsAuditedByIdsOnly() {
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);

        service.issueUnit(req.getId(), oNeg.getId());

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.EMERGENCY_BLOOD_RELEASED);
        assertThat(row.getValue().getUserId()).isEqualTo(callerUserId);
        assertThat(row.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(row.getValue().getResourceId()).isEqualTo(req.getId().toString());
        assertThat(row.getValue().getEventDescription()).contains(oNeg.getId().toString()).contains(req.getId().toString());
    }

    @Test
    void aCrossmatchedIssueWritesNoEmergencyRow() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(req);
        usableCrossmatch(req, bag);

        service.issueUnit(req.getId(), bag.getId());

        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void aFailedEmergencyAuditDoesNotStopTheBlood() {
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        when(auditEventLogService.logEvent(any())).thenThrow(new IllegalStateException("down"));

        service.issueUnit(req.getId(), oNeg.getId());

        assertThat(oNeg.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void aCrossmatchOlderThanANewPositiveScreenStopsTheBagAtTheBedside_CX011() {
        PatientBloodGroup repeat = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        repeat.setPerformedAt(LocalDateTime.now().minusMinutes(5));
        TransfusionRequest request = request(repeat, TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        usableCrossmatch(request, bag);
        TransfusionAdministrationRequestDTO hang = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build();

        assertThatThrownBy(() -> service.startAdministration(hang)).isInstanceOf(FieldBusinessException.class);
    }

    @Test
    void aCompatibleResultOnABagIssuedHereLeavesItOut_CX011() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> call.getArgument(0));

        service.recordCrossmatch(request.getId(), compatibleCrossmatch(bag));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void emergencyReleaseDoesNotSendOPlasmaOrPlateletsToAGroupTheRulesExclude_CX008() {
        TransfusionRequest platelets = plateletRequest(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE));
        platelets.setUrgency(TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PLATELETS, BloodUnitStatus.AVAILABLE);
        UUID requestId = platelets.getId();
        UUID unitId = bag.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId)).isInstanceOf(BusinessException.class);
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);
    }

    @Test
    void emergencyRedCellsGoOutToATypedPatientOfAnyGroup_CX008() {
        for (AboGroup recipient : AboGroup.values()) {
            TransfusionRequest request = request(group(recipient, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.EMERGENCY);
            BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
            when(unitRepository.save(any(BloodUnit.class))).thenAnswer(call -> call.getArgument(0));

            service.issueUnit(request.getId(), bag.getId());

            assertThat(bag.getStatus()).as(recipient.name()).isEqualTo(BloodUnitStatus.ISSUED);
        }
    }

    @Test
    void urgencyDoesNotOverruleAnIncompatibleResultOrAnOutdatedCrossmatch_CX008() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.RETURNED);
        usableCrossmatch(request, bag).setCompatible(Boolean.FALSE);
        UUID requestId = request.getId();
        UUID unitId = bag.getId();
        assertThatThrownBy(() -> service.issueUnit(requestId, unitId)).isInstanceOf(BusinessException.class);

        PatientBloodGroup positive = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        positive.setPerformedAt(LocalDateTime.now().minusMinutes(5));
        TransfusionRequest outdated = request(positive, TransfusionUrgency.EMERGENCY);
        BloodUnit older = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        usableCrossmatch(outdated, older);
        UUID outdatedId = outdated.getId();
        UUID olderId = older.getId();
        assertThatThrownBy(() -> service.issueUnit(outdatedId, olderId)).isInstanceOf(BusinessException.class);
    }

    @Test
    void emergencyRedCellsWithNoCrossmatchAreNeverStoppedAtTheBedside_CX011() {
        TransfusionRequest request = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        when(administrationRepository.save(any(TransfusionAdministration.class))).thenAnswer(call -> call.getArgument(0));

        service.startAdministration(TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build());

        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void aBagIssuedUntypedIsCheckedOnceThePatientIsTyped_CX011() {
        TransfusionRequest request = plateletRequest(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE));
        request.setUrgency(TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PLATELETS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        TransfusionAdministrationRequestDTO hang = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByStaffId(second.getId()).build();

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessageContaining("excludes it");
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void anIncompatibleResultNeedsNoCurrentScreen_CX011() {
        PatientBloodGroup lapsed = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        lapsed.setExpiresAt(LocalDateTime.now().minusHours(1));
        TransfusionRequest typed = request(lapsed, TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(typed);
        TransfusionRequest untyped = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit other = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        other.setRequest(untyped);
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> call.getArgument(0));

        service.recordCrossmatch(typed.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(bag.getId()).compatible(Boolean.FALSE).incompatibilityReason("Agglutination").build());
        service.recordCrossmatch(untyped.getId(), CrossmatchRequestDTO.builder()
            .bloodUnitId(other.getId()).compatible(Boolean.FALSE).incompatibilityReason("Agglutination").build());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(other.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void aCompatibleResultStillNeedsACurrentScreen_CX011() {
        PatientBloodGroup lapsed = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        lapsed.setExpiresAt(LocalDateTime.now().minusHours(1));
        TransfusionRequest typed = request(lapsed, TransfusionUrgency.ROUTINE);
        TransfusionRequest untyped = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        UUID typedId = typed.getId();
        UUID untypedId = untyped.getId();
        CrossmatchRequestDTO compatible = compatibleCrossmatch(bag);

        assertThatThrownBy(() -> service.recordCrossmatch(typedId, compatible)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.recordCrossmatch(untypedId, compatible)).isInstanceOf(BusinessException.class);
    }

    @Test
    void emergencyReleaseCannotTakeABagHeldForAnotherPatientOrAlreadyRunningOrOfAnotherProduct_CX008() {
        TransfusionRequest emergency = request(null, TransfusionUrgency.EMERGENCY);
        UUID emergencyId = emergency.getId();
        TransfusionRequest other = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit held = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        held.setRequest(other);
        BloodUnit plasma = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.FRESH_FROZEN_PLASMA, BloodUnitStatus.AVAILABLE);
        BloodUnit stopped = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.RETURNED);
        when(administrationRepository.findByBloodUnit_Id(stopped.getId()))
            .thenReturn(Optional.of(new TransfusionAdministration()));
        UUID heldId = held.getId();
        UUID plasmaId = plasma.getId();
        UUID stoppedId = stopped.getId();

        assertThatThrownBy(() -> service.issueUnit(emergencyId, heldId)).isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> service.issueUnit(emergencyId, plasmaId)).isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> service.issueUnit(emergencyId, stoppedId)).isInstanceOf(FieldBusinessException.class);
        assertThat(held.getRequest()).isSameAs(other);
    }

    @Test
    void emergencyReleaseStillIssuesAFreeONegativeBagOfTheRightProduct_CX008() {
        TransfusionRequest emergency = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        when(unitRepository.save(any(BloodUnit.class))).thenAnswer(call -> call.getArgument(0));

        service.issueUnit(emergency.getId(), bag.getId());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(bag.getRequest()).isSameAs(emergency);
    }

    @Test
    void theReasonForAChangedGroupIsKept_CX011() {
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        when(bloodGroupRepository.save(any(PatientBloodGroup.class))).thenAnswer(call -> call.getArgument(0));

        PatientBloodGroupResponseDTO saved = service.recordBloodGroup(PatientBloodGroupRequestDTO.builder()
            .patientId(patientId).aboGroup(AboGroup.O).rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE).correctionReason("  Tube mal etiquete  ").build());

        assertThat(saved.getCorrectionReason()).isEqualTo("Tube mal etiquete");
    }

    @Test
    void theVerifierListIsActiveClinicalStaffHereWithoutTheCaller_CX008() {
        Staff nurse = verifierStaff("ROLE_NURSE", true);
        Staff inactive = verifierStaff("ROLE_NURSE", false);
        Staff cashier = verifierStaff("ROLE_CASHIER", true);
        Staff self = verifierStaff("ROLE_NURSE", true);
        self.getUser().setId(callerUserId);
        when(staffRepository.findByHospital_IdIn(List.of(hospitalId)))
            .thenReturn(List.of(nurse, inactive, cashier, self));

        assertThat(service.listVerifierCandidates())
            .extracting(com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO::userId)
            .containsExactly(nurse.getUser().getId());
    }

    private Staff verifierStaff(String roleCode, boolean active) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(UUID.randomUUID());
        user.setUsername("u" + user.getId());
        user.setActive(true);
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode(roleCode);
        com.example.hms.model.UserRoleHospitalAssignment assignment = new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setRole(role);
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setAssignment(assignment);
        staff.setActive(active);
        return staff;
    }

    @Test
    void aCrossmatchedBagCanBeCrossmatchedAgainOnItsOwnRequest() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(request);
        when(crossmatchRepository.save(any(TransfusionCrossmatch.class))).thenAnswer(call -> call.getArgument(0));

        service.recordCrossmatch(request.getId(), compatibleCrossmatch(bag));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);
    }

    @Test
    void aRepeatScreenFlushesTheOldRowFirstAndMovesOnlyOpenRequests_CX011() {
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        PatientBloodGroup old = group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(old));
        when(bloodGroupRepository.save(any(PatientBloodGroup.class))).thenAnswer(call -> call.getArgument(0));
        TransfusionRequest open = request(old, TransfusionUrgency.ROUTINE);
        TransfusionRequest closed = request(old, TransfusionUrgency.ROUTINE);
        closed.setStatus(TransfusionRequestStatus.COMPLETED);
        when(requestRepository.findByPatient_IdAndHospital_IdOrderByRequestedAtDesc(patientId, hospitalId))
            .thenReturn(List.of(open, closed));

        service.recordBloodGroup(PatientBloodGroupRequestDTO.builder()
            .patientId(patientId).aboGroup(AboGroup.O).rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(AntibodyScreenResult.NEGATIVE).build());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(patientRepository, bloodGroupRepository);
        order.verify(patientRepository).lockByIdUnscoped(patientId);
        order.verify(bloodGroupRepository).saveAndFlush(old);
        order.verify(bloodGroupRepository).save(any(PatientBloodGroup.class));
        assertThat(old.getSuperseded()).isTrue();
        assertThat(open.getBloodGroup()).isNotSameAs(old);
        assertThat(closed.getBloodGroup()).isSameAs(old);
    }

    // ---- QA D3351 (r70): the positive antibody screen rule is asked wherever a unit leaves the laboratory ----

    private com.example.hms.service.transfusion.PositiveAntibodyScreenService antibodyRule() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule =
            mock(com.example.hms.service.transfusion.PositiveAntibodyScreenService.class);
        service.setAntibodyScreen(rule);
        return rule;
    }

    @Test
    void d3351_anEmergencyReleaseTheRuleRefusesLeavesTheUnitInTheLaboratory() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule = antibodyRule();
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), oNeg.getId()))
            .thenReturn(Optional.empty());
        when(rule.requireEmergencyReleaseAllowed(req))
            .thenThrow(new BusinessException("transfusion.antibody.workupRequired"));
        UUID requestId = req.getId();
        UUID unitId = oNeg.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, unitId)).isInstanceOf(BusinessException.class);

        assertThat(oNeg.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);
        assertThat(req.getStatus()).isNotEqualTo(TransfusionRequestStatus.ISSUED);
        verify(rule, never()).askRetrospectiveCrossmatch(any(), any());
    }

    @Test
    void d3351_aDeclaredVitalEmergencyGoesOutAndTheBiologistIsAskedForTheCrossmatchAfterwards() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule = antibodyRule();
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), oNeg.getId()))
            .thenReturn(Optional.empty());
        when(rule.requireEmergencyReleaseAllowed(req)).thenReturn(true);

        service.issueUnit(req.getId(), oNeg.getId());

        assertThat(oNeg.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        verify(rule).askRetrospectiveCrossmatch(req, oNeg);
        // The emergency path was taken: the routine check is not the one that let it out.
        verify(rule, never()).requireRoutineIssueAllowed(any(), any());
    }

    @Test
    void d3351_aPatientTheRuleDoesNotHoldIsReleasedAsBefore() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule = antibodyRule();
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        BloodUnit oNeg = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS,
            BloodUnitStatus.AVAILABLE);
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(req.getId(), oNeg.getId()))
            .thenReturn(Optional.empty());
        when(rule.requireEmergencyReleaseAllowed(req)).thenReturn(false);

        service.issueUnit(req.getId(), oNeg.getId());

        assertThat(oNeg.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        verify(rule, never()).askRetrospectiveCrossmatch(any(), any());
    }

    @Test
    void reviewM3_anEmergencyIssuedOnAStandingPlainCrossmatchAsksForTheCrossmatchAfterwards() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule = antibodyRule();
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(req);
        TransfusionCrossmatch standing = usableCrossmatch(req, bag);
        // The rule holds the request and its standing « compatible » result is not « compatibilisé ».
        when(rule.requireRoutineIssueAllowed(req, standing)).thenReturn(true);

        service.issueUnit(req.getId(), bag.getId());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        verify(rule).askRetrospectiveCrossmatch(req, bag);
        // It left on its crossmatch: no emergency release row, and the emergency path was not the one asked.
        verify(rule, never()).requireEmergencyReleaseAllowed(any());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void reviewM3_anIssueOnACompatibilisedCrossmatchAsksNothingAfterwards() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService rule = antibodyRule();
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(req);
        TransfusionCrossmatch standing = usableCrossmatch(req, bag);
        when(rule.requireRoutineIssueAllowed(req, standing)).thenReturn(false);

        service.issueUnit(req.getId(), bag.getId());

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        verify(rule, never()).askRetrospectiveCrossmatch(any(), any());
    }

    /** QA D4151 review: a severe reaction recorded at another hospital warns this hospital's blood request. */
    @Test
    @SuppressWarnings("unchecked")
    void d4151_aSevereReactionRecordedElsewhereWarnsTheBloodRequestHere() {
        com.example.hms.service.transfusion.PositiveAntibodyScreenService screens =
            org.mockito.Mockito.mock(com.example.hms.service.transfusion.PositiveAntibodyScreenService.class);
        when(screens.status(any(), any(), any()))
            .thenReturn(com.example.hms.payload.dto.transfusion.AntibodyStatusResponseDTO.builder().build());
        service.setAntibodyScreen(screens);
        com.example.hms.repository.TransfusionReactionRepository reactions =
            org.mockito.Mockito.mock(com.example.hms.repository.TransfusionReactionRepository.class);
        com.example.hms.service.recordaccess.CrossHospitalReachRecorder recorder =
            org.mockito.Mockito.mock(com.example.hms.service.recordaccess.CrossHospitalReachRecorder.class);
        org.springframework.beans.factory.ObjectProvider<com.example.hms.service.recordaccess.CrossHospitalReachRecorder> recorders =
            org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(recorders.getIfAvailable()).thenReturn(recorder);
        service.setSevereReactions(new com.example.hms.service.transfusion.SevereTransfusionReactionLookup(reactions,
            recorders, org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class)));
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        elsewhere.setName("Centre Test A");
        com.example.hms.model.TransfusionReaction reaction = new com.example.hms.model.TransfusionReaction();
        reaction.setHospital(elsewhere);
        reaction.setReactionType(com.example.hms.enums.TransfusionReactionType.ACUTE_HEMOLYTIC);
        reaction.setSeverity(com.example.hms.enums.TransfusionReactionSeverity.LIFE_THREATENING);
        reaction.setOnsetAt(java.time.LocalDateTime.of(2026, 11, 27, 5, 37));
        when(reactions.findFirstByPatient_IdAndSeverityInOrderByOnsetAtDesc(eq(patient.getId()), any()))
            .thenReturn(Optional.of(reaction));

        var status = service.getAntibodyStatus(patient.getId());

        assertThat(status.isSevereTransfusionReaction()).isTrue();
        assertThat(status.getSevereTransfusionReactionType())
            .isEqualTo(com.example.hms.enums.TransfusionReactionType.ACUTE_HEMOLYTIC);
        assertThat(status.getSevereTransfusionReactionHospitalName()).isEqualTo("Centre Test A");
        verify(recorder).recordReach(eq(patient.getId()), eq(hospitalId), any(), any(), any(), any());
    }

    /**
     * QA r125 I-01: the group another hospital typed is on the request the blood bank reads, and no rule of an
     * emergency release reads it: the patient stays untyped here, whatever the other hospital typed.
     */
    @Test
    void r125_theGroupTypedElsewhereIsShownOnTheRequestAndDecidesNothing() {
        com.example.hms.service.transfusion.PatientBloodGroupStatusService elsewhere =
            mock(com.example.hms.service.transfusion.PatientBloodGroupStatusService.class);
        var known = new com.example.hms.payload.dto.transfusion.GroupKnownElsewhereDTO("O+", false,
            LocalDateTime.now().minusDays(2), "Centre Test A");
        when(elsewhere.knownElsewhere(patientId, hospitalId)).thenReturn(Optional.of(known));
        TransfusionRequest req = request(null, TransfusionUrgency.EMERGENCY);
        var optionsWithNothingKnown = service.emergencyReleaseOptions(req.getId());

        service.setGroupStatus(elsewhere);
        var detail = service.getRequest(req.getId());

        assertThat(detail.getGroupKnownElsewhere()).isEqualTo(known);
        assertThat(detail.getPatientAboGroup()).as("still not typed here").isNull();
        assertThat(detail.getBloodGroupId()).isNull();
        org.mockito.Mockito.clearInvocations(elsewhere);
        assertThat(service.emergencyReleaseOptions(req.getId())).isEqualTo(optionsWithNothingKnown);
        org.mockito.Mockito.verifyNoInteractions(elsewhere);
    }

    /**
     * Review of #1924: the follow-up list reads the group typed elsewhere once per patient and only for a release
     * that still owes something, and the answer of an action keeps it on the card it replaces.
     */
    @Test
    void r125_theFollowUpReadsItForReleasesThatOweSomethingAndKeepsItAfterAnAction() {
        com.example.hms.service.transfusion.PatientBloodGroupStatusService elsewhere =
            mock(com.example.hms.service.transfusion.PatientBloodGroupStatusService.class);
        var known = new com.example.hms.payload.dto.transfusion.GroupKnownElsewhereDTO("O-", true,
            LocalDateTime.now().minusDays(2), "Centre Test A");
        when(elsewhere.knownElsewhere(any(), eq(hospitalId))).thenReturn(Optional.of(known));
        service.setGroupStatus(elsewhere);
        com.example.hms.service.transfusion.OPositiveReleaseAuthorityService authority =
            mock(com.example.hms.service.transfusion.OPositiveReleaseAuthorityService.class);
        service.setPositiveAuthority(authority);
        UUID settledPatient = UUID.randomUUID();
        var owing = com.example.hms.payload.dto.transfusion.OPositiveReleaseDecisionDTO.builder()
            .id(UUID.randomUUID()).patientId(patientId).build();
        var owingAgain = com.example.hms.payload.dto.transfusion.OPositiveReleaseDecisionDTO.builder()
            .id(UUID.randomUUID()).patientId(patientId).build();
        var settled = com.example.hms.payload.dto.transfusion.OPositiveReleaseDecisionDTO.builder()
            .id(UUID.randomUUID()).patientId(settledPatient).reviewedAt(LocalDateTime.now()).build();
        when(authority.list(hospitalId, false)).thenReturn(List.of(owing, owingAgain, settled));

        var rows = service.listPositiveReleases(false);

        assertThat(rows.get(0).getGroupKnownElsewhere()).isEqualTo(known);
        assertThat(rows.get(1).getGroupKnownElsewhere()).isEqualTo(known);
        assertThat(rows.get(2).getGroupKnownElsewhere()).as("nothing owed: not looked up").isNull();
        verify(elsewhere, org.mockito.Mockito.times(1)).knownElsewhere(patientId, hospitalId);
        verify(elsewhere, never()).knownElsewhere(settledPatient, hospitalId);

        var afterAction = com.example.hms.payload.dto.transfusion.OPositiveReleaseDecisionDTO.builder()
            .id(owing.getId()).patientId(patientId).build();
        when(authority.countersign(owing.getId(), hospitalId, false)).thenReturn(afterAction);

        assertThat(service.countersignPositiveRelease(owing.getId(), false).getGroupKnownElsewhere()).isEqualTo(known);
    }

    /** QA r125 I-01: a patient typed here is shown this hospital's group; nothing is asked of another hospital. */
    @Test
    void r125_aRequestOfAPatientTypedHereAsksNothingElsewhere() {
        com.example.hms.service.transfusion.PatientBloodGroupStatusService elsewhere =
            mock(com.example.hms.service.transfusion.PatientBloodGroupStatusService.class);
        service.setGroupStatus(elsewhere);
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);

        assertThat(service.getRequest(req.getId()).getGroupKnownElsewhere()).isNull();
        org.mockito.Mockito.verifyNoInteractions(elsewhere);
    }

    // ═══ QA D4141 (r81): the second bedside check is a clinician's, and they confirm it themselves ═══

    private TransfusionAdministrationRequestDTO hangOfAnIssuedBag(Staff verifier, String secret) {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        when(staffRepository.findById(verifier.getId())).thenReturn(Optional.of(verifier));
        return TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true).requestId(request.getId()).bloodUnitId(bag.getId())
            .verifiedByStaffId(verifier.getId()).verifierSecret(secret).build();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_RECEPTIONIST", "ROLE_BILLING_SPECIALIST",
        "ROLE_LAB_SCIENTIST", "ROLE_PHARMACIST", "ROLE_HOSPITAL_ADMIN"})
    void d4141_theSecondCheckerIsOfTheBedsideTeam_whateverTheClientSends(String roleCode) {
        Staff notAClinician = new Staff();
        notAClinician.setId(UUID.randomUUID());
        notAClinician.setHospital(hospital);
        bedside(notAClinician, roleCode);
        TransfusionAdministrationRequestDTO hang = hangOfAnIssuedBag(notAClinician, "whatever");

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(refused -> assertThat(((FieldBusinessException) refused).getField()).isEqualTo("verifiedByStaffId"))
            .extracting("messageKey").isEqualTo("transfusion.administration.verifierNotBedside");
        verify(administrationRepository, never()).save(any());
        // Nobody's password or code is tried for a person who could not be the checker.
        verify(bedsideVerifier, never()).confirm(any(), any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_DOCTOR"})
    void d4141_aNurseAMidwifeOrADoctorOfTheHospitalIsTheSecondChecker(String roleCode) {
        Staff clinician = new Staff();
        clinician.setId(UUID.randomUUID());
        clinician.setHospital(hospital);
        bedside(clinician, roleCode);

        service.startAdministration(hangOfAnIssuedBag(clinician, "their-own-factor"));

        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void d4141_aStaffRecordWithNoAccountCannotBeTheSecondChecker() {
        Staff noAccount = new Staff();
        noAccount.setId(UUID.randomUUID());
        noAccount.setHospital(hospital);
        bedside(noAccount, "ROLE_NURSE");
        noAccount.setUser(null);
        TransfusionAdministrationRequestDTO hang = hangOfAnIssuedBag(noAccount, "whatever");

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("transfusion.administration.verifierNotBedside");
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void d4141_theCheckersOwnFactorIsAskedForThisHang_andWhatConfirmedIsKept() {
        caller.setUser(new com.example.hms.model.User());
        caller.getUser().setId(callerUserId);
        when(bedsideVerifier.confirm(second.getUser(), callerUserId, hospitalId, "123456")).thenReturn("TOTP");

        service.startAdministration(hangOfAnIssuedBag(second, "123456"));

        org.mockito.ArgumentCaptor<TransfusionAdministration> saved =
            org.mockito.ArgumentCaptor.forClass(TransfusionAdministration.class);
        verify(administrationRepository).save(saved.capture());
        assertThat(saved.getValue().getVerifiedBy()).isSameAs(second);
        assertThat(saved.getValue().getVerifierConfirmationMethod()).isEqualTo("TOTP");
        assertThat(saved.getValue().getVerifierConfirmedAt()).isNotNull();
    }

    @Test
    void d4141_withoutTheCheckersConfirmationNothingIsHung() {
        TransfusionAdministrationRequestDTO hang = hangOfAnIssuedBag(second, null);
        when(bedsideVerifier.confirm(any(), any(), any(), any())).thenThrow(new FieldBusinessException(
            com.example.hms.service.transfusion.BedsideVerifierConfirmation.FIELD_SECRET, "transfusion.verifier.required"));

        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(refused -> assertThat(((FieldBusinessException) refused).getField()).isEqualTo("verifierSecret"));
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void d4141_theRequestNeverPrintsTheCheckersFactor() {
        assertThat(TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true).verifierSecret("s3cret-factor").build().toString())
            .doesNotContain("s3cret-factor");
    }

    @Test
    void d4141_thePickerListsExactlyThePeopleTheHangAccepts() {
        Staff receptionist = new Staff();
        receptionist.setId(UUID.randomUUID());
        receptionist.setHospital(hospital);
        bedside(receptionist, "ROLE_RECEPTIONIST");
        receptionist.getUser().setActive(true);
        second.getUser().setActive(true);
        second.getUser().setFirstName("Awa");
        when(staffRepository.findByHospital_IdIn(List.of(hospitalId))).thenReturn(List.of(second, receptionist));
        when(bedsideVerifier.methodFor(second.getUser())).thenReturn("TOTP");

        assertThat(service.listVerifierCandidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.userId()).isEqualTo(second.getUser().getId());
            assertThat(candidate.confirmationMethod()).isEqualTo("TOTP");
        });
    }

    // ═══ QA D4178 (r81): an issued bag comes back through the laboratory, never through a cancellation ═══

    @Test
    void d4178_cancellingARequestLeavesItsIssuedBagOutOfStock_andFreesTheReservedOne() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit issued = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        issued.setRequest(req);
        BloodUnit reserved = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        reserved.setRequest(req);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(req.getId())).thenReturn(List.of(issued, reserved));

        com.example.hms.payload.dto.transfusion.TransfusionRequestResponseDTO cancelled = service.cancelRequest(req.getId(), "Saignement maîtrisé");

        assertThat(req.getStatus()).isEqualTo(TransfusionRequestStatus.CANCELLED);
        assertThat(issued.getStatus()).as("still out of the laboratory").isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(issued.isAssignable()).isFalse();
        assertThat(reserved.getStatus()).as("never left the fridge").isEqualTo(BloodUnitStatus.RETURNED);
        assertThat(cancelled.getUnits()).filteredOn(BloodUnitResponseDTO::isAwaitingReturn)
            .extracting(BloodUnitResponseDTO::getId).containsExactly(issued.getId());
    }

    private BloodUnit issuedBagOfACancelledRequest() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        req.setStatus(TransfusionRequestStatus.CANCELLED);
        BloodUnit bag = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(req);
        when(unitRepository.findRequestIdForReturn(bag.getId())).thenReturn(Optional.of(req.getId()));
        when(administrationRepository.findByBloodUnit_Id(bag.getId())).thenReturn(Optional.empty());
        return bag;
    }

    private static com.example.hms.payload.dto.transfusion.BloodUnitReturnRequestDTO returned(
            com.example.hms.enums.BloodUnitReturnOutcome outcome, Boolean coldChain, Boolean intact, String note) {
        return com.example.hms.payload.dto.transfusion.BloodUnitReturnRequestDTO.builder()
            .outcome(outcome).coldChainKept(coldChain).bagIntact(intact).note(note).build();
    }

    @Test
    void d4178_aBagReEntersStockOnlyOnTheLaboratorysTwoStatements() {
        BloodUnit bag = issuedBagOfACancelledRequest();
        UUID bagId = bag.getId();
        var fit = com.example.hms.enums.BloodUnitReturnOutcome.FIT_FOR_STOCK;

        assertThatThrownBy(() -> service.recordUnitReturn(bagId, returned(fit, null, true, null)))
            .isInstanceOf(FieldBusinessException.class).extracting("messageKey").isEqualTo("transfusion.unit.return.coldChainRequired");
        assertThatThrownBy(() -> service.recordUnitReturn(bagId, returned(fit, true, false, null)))
            .isInstanceOf(FieldBusinessException.class).extracting("messageKey").isEqualTo("transfusion.unit.return.intactRequired");
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);

        BloodUnitResponseDTO back = service.recordUnitReturn(bagId, returned(fit, true, true, " 20 min hors du laboratoire "));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);
        assertThat(bag.isAssignable()).isTrue();
        assertThat(back.getReturnOutcome()).isEqualTo(fit);
        assertThat(back.getReturnNote()).isEqualTo("20 min hors du laboratoire");
        assertThat(back.getReturnRecordedAt()).isNotNull();
        assertThat(back.isAwaitingReturn()).isFalse();
        assertThat(bag.getReturnRecordedByUserId()).isEqualTo(callerUserId);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.BloodUnitReturnOutcome.class,
        names = {"UNFIT_DESTROYED", "NOT_RECOVERED"})
    void d4178_aBagThatIsNotFitOrNeverCameBackLeavesStockForGood_withWhatWasFound(
            com.example.hms.enums.BloodUnitReturnOutcome outcome) {
        BloodUnit bag = issuedBagOfACancelledRequest();
        UUID bagId = bag.getId();

        assertThatThrownBy(() -> service.recordUnitReturn(bagId, returned(outcome, null, null, "  ")))
            .isInstanceOf(FieldBusinessException.class).extracting("messageKey").isEqualTo("transfusion.unit.return.noteRequired");

        service.recordUnitReturn(bagId, returned(outcome, null, null, "Poche restée 3 h sur la paillasse"));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.DISCARDED);
        assertThat(bag.getDiscardReason()).isEqualTo("Poche restée 3 h sur la paillasse");
        assertThat(bag.getReturnOutcome()).isEqualTo(outcome);
        assertThat(bag.isAssignable()).isFalse();
    }

    @Test
    void d4178_onlyABagThatIsOutAndWasNeverHungIsReturned() {
        BloodUnit inStock = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.AVAILABLE);
        UUID inStockId = inStock.getId();
        var fit = returned(com.example.hms.enums.BloodUnitReturnOutcome.FIT_FOR_STOCK, true, true, null);
        assertThatThrownBy(() -> service.recordUnitReturn(inStockId, fit))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("transfusion.unit.return.notIssued");

        TransfusionAdministration running = running();
        UUID hungId = running.getBloodUnit().getId();
        assertThatThrownBy(() -> service.recordUnitReturn(hungId, fit)).isInstanceOf(BusinessException.class);
        assertThat(running.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void d4178_anIssuedBagIsNotWrittenOffFromTheStockList() {
        BloodUnit bag = issuedBagOfACancelledRequest();
        UUID bagId = bag.getId();

        assertThatThrownBy(() -> service.discardUnit(bagId, "Sceau rompu"))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("transfusion.unit.discardIssued");
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    void d4178_recordingTheReturnClosesTheTaskToRecoverTheBag() {
        BloodUnit bag = issuedBagOfACancelledRequest();

        service.recordUnitReturn(bag.getId(), returned(com.example.hms.enums.BloodUnitReturnOutcome.UNFIT_DESTROYED,
            null, null, "Poche percée"));

        verify(inBasketService).removeOpenItemsForReference(bag.getId(), TransfusionServiceImpl.UNIT_REFERENCE_TYPE);
    }

    @Test
    void d4178_withNoLabDirectorTheLabManagersAreAskedToRecoverTheBag() {
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        BloodUnit issued = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        issued.setRequest(req);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(req.getId())).thenReturn(List.of(issued));
        com.example.hms.model.User manager = new com.example.hms.model.User();
        manager.setId(UUID.randomUUID());
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, java.util.Set.of("ROLE_LAB_DIRECTOR")))
            .thenReturn(List.of());
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, java.util.Set.of("ROLE_LAB_MANAGER")))
            .thenReturn(List.of(manager));

        service.cancelRequest(req.getId(), "Saignement maîtrisé");

        assertThat(filedItems(1).get(0).getRecipientUserId()).isEqualTo(manager.getId());
    }

    /** Review round 2 of QA D4178: an issued bag found incompatible gets an owner who brings it back. */
    @Test
    void d4178_anIncompatibleIssuedBagIsALabTaskToRecover() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        request.setRequestedBy(requester(UUID.randomUUID()));
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        com.example.hms.model.User director = new com.example.hms.model.User();
        director.setId(UUID.randomUUID());
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, java.util.Set.of("ROLE_LAB_DIRECTOR")))
            .thenReturn(List.of(director));

        service.recordCrossmatch(request.getId(), incompatible(bag));

        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(filedItems(2)).filteredOn(item -> TransfusionServiceImpl.UNIT_REFERENCE_TYPE.equals(item.getReferenceType()))
            .singleElement().satisfies(item -> {
                assertThat(item.getRecipientUserId()).isEqualTo(director.getId());
                assertThat(item.getReferenceId()).isEqualTo(bag.getId());
                assertThat(item.getBodyKey()).isEqualTo(TransfusionServiceImpl.RECOVER_INCOMPATIBLE_BODY_KEY);
            });
    }

    // ── QA r115: the visit of a request, and the hand-off to billing ────

    private com.example.hms.model.Encounter visitOf(Patient whose) {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setHospital(hospital);
        visit.setPatient(whose);
        visit.setEncounterDate(LocalDateTime.now());
        return visit;
    }

    private TransfusionRequestRequestDTO.TransfusionRequestRequestDTOBuilder anEmergencyRequest() {
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.empty());
        when(requestRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        return TransfusionRequestRequestDTO.builder().patientId(patientId)
            .productType(BloodProductType.PACKED_RED_CELLS).unitsRequested(1).indication("Haemorrhage")
            .urgency(TransfusionUrgency.EMERGENCY);
    }

    @Test
    void aRequestThatNamesNoVisitIsFiledOnThePatientsOpenOne() {
        com.example.hms.model.Encounter visit = visitOf(patient);
        when(encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(patientId, hospitalId,
            com.example.hms.enums.EncounterStatus.CLOSED)).thenReturn(java.util.List.of(visit));

        service.createRequest(anEmergencyRequest().build());

        verify(requestRepository).save(org.mockito.ArgumentMatchers.argThat(saved -> saved.getEncounter() == visit));
    }

    @Test
    void aRequestIsFiledOnlyOnThePatientsOwnVisit() {
        Patient someoneElse = new Patient();
        someoneElse.setId(UUID.randomUUID());
        com.example.hms.model.Encounter visit = visitOf(someoneElse);
        when(encounterRepository.findById(visit.getId())).thenReturn(Optional.of(visit));
        TransfusionRequestRequestDTO request = anEmergencyRequest().encounterId(visit.getId()).build();

        assertThatThrownBy(() -> service.createRequest(request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(requestRepository, never()).save(any());
    }

    // ── QA R117: who is told, and the earlier reactions ─────────────────

    private com.example.hms.service.transfusion.BloodBankNotices bloodBankNotices() {
        com.example.hms.service.transfusion.BloodBankNotices notices =
            mock(com.example.hms.service.transfusion.BloodBankNotices.class);
        service.setBloodBankNotices(notices);
        return notices;
    }

    @Test
    void r117_anEmergencyRequestTellsTheBloodBank_aRoutineOneDoesNot() {
        com.example.hms.service.transfusion.BloodBankNotices notices = bloodBankNotices();

        service.createRequest(anEmergencyRequest().build());

        verify(notices).emergencyRequested(any(TransfusionRequest.class));

        TransfusionRequestRequestDTO routine = anEmergencyRequest().urgency(TransfusionUrgency.ROUTINE).build();
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        service.createRequest(routine);
        verify(notices).emergencyRequested(any(TransfusionRequest.class));

        var urgent = anEmergencyRequest().urgency(TransfusionUrgency.URGENT).build();
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        service.createRequest(urgent);
        verify(notices, times(2)).emergencyRequested(any(TransfusionRequest.class));
    }

    @Test
    void r117_aBagOutOrACancellationAnswersTheEmergencyNotice() {
        com.example.hms.service.transfusion.BloodBankNotices notices = bloodBankNotices();
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.EMERGENCY);
        req.setId(UUID.randomUUID());
        when(requestRepository.findById(req.getId())).thenReturn(Optional.of(req));

        service.cancelRequest(req.getId(), "Patient stabilised");

        verify(notices).emergencyAnswered(req.getId());
    }

    @Test
    void r117_aReactionTellsTheBloodBankAndTheDoctors_andItsFailureKeepsTheReaction() {
        com.example.hms.service.transfusion.BloodBankNotices notices = bloodBankNotices();
        org.mockito.Mockito.doThrow(new IllegalStateException("down")).when(notices).reactionRecorded(any());
        TransfusionAdministration running = running();

        assertThat(service.recordReaction(running.getId(), reactionNow())).isNotNull();

        verify(notices).reactionRecorded(any(TransfusionReaction.class));
    }

    @Test
    void r117_theEarlierReactionsAreOnTheRequestTheBagIsIssuedFrom() {
        com.example.hms.service.transfusion.SevereTransfusionReactionLookup lookup =
            mock(com.example.hms.service.transfusion.SevereTransfusionReactionLookup.class);
        var earlier = List.of(new com.example.hms.payload.dto.transfusion.PreviousReactionDTO(
            com.example.hms.enums.TransfusionReactionType.ALLERGIC,
            com.example.hms.enums.TransfusionReactionSeverity.MILD, LocalDateTime.now().minusDays(1), null));
        when(lookup.previousAt(patientId, hospitalId)).thenReturn(earlier);
        service.setSevereReactions(lookup);
        TransfusionRequest req = request(group(AboGroup.O, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE),
            TransfusionUrgency.ROUTINE);
        req.setId(UUID.randomUUID());
        when(requestRepository.findById(req.getId())).thenReturn(Optional.of(req));

        assertThat(service.getRequest(req.getId()).getPreviousReactions()).isEqualTo(earlier);
    }

    // ── QA r117: a crossmatch stands only on the group it was read against ──

    private TransfusionCrossmatch standingCrossmatchOfThePatient(BloodUnitStatus bagStatus) {
        TransfusionRequest request = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, bagStatus);
        bag.setRequest(request);
        TransfusionCrossmatch crossmatch = usableCrossmatch(request, bag);
        when(crossmatchRepository.findStandingForPatient(patientId, hospitalId)).thenReturn(List.of(crossmatch));
        return crossmatch;
    }

    private PatientBloodGroupRequestDTO screenOf(AboGroup abo, AntibodyScreenResult screen, String correctionReason) {
        return PatientBloodGroupRequestDTO.builder().patientId(patientId).aboGroup(abo).rhFactor(RhFactor.POSITIVE)
            .antibodyScreen(screen).correctionReason(correctionReason).build();
    }

    @Test
    void r117_aCorrectedGroupInvalidatesEveryStandingCrossmatchOfThePatient() {
        TransfusionCrossmatch crossmatch = standingCrossmatchOfThePatient(BloodUnitStatus.CROSSMATCHED);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));

        service.recordBloodGroup(screenOf(AboGroup.O, AntibodyScreenResult.NEGATIVE, "Wrong sample grouped the first time"));

        assertThat(crossmatch.isInvalidated()).isTrue();
        assertThat(crossmatch.getInvalidationReason()).isEqualTo(TransfusionCrossmatch.INVALIDATED_GROUP_CHANGED);
        assertThat(crossmatch.isUsableAt(LocalDateTime.now())).isFalse();
        // The verdict itself is history and the bag keeps its reservation: the laboratory repeats the test on it.
        assertThat(crossmatch.getCompatible()).isTrue();
        assertThat(crossmatch.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);
        verify(crossmatchRepository).saveAll(List.of(crossmatch));
    }

    /**
     * Review of #1813: the mark is timed once the open requests are locked. A release that held a request's lock
     * while the correction waited is stamped before the mark, so it never counts as made since the correction.
     * Here the wait for the lock moves the clock: the mark carries the time after it, not the one before.
     */
    @Test
    void r117_theMarkIsTimedAfterTheOpenRequestsAreLocked() {
        TransfusionCrossmatch crossmatch = standingCrossmatchOfThePatient(BloodUnitStatus.CROSSMATCHED);
        UUID openRequestId = crossmatch.getRequest().getId();
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        java.time.Instant beforeTheWait = java.time.Instant.parse("2026-12-24T10:00:00Z");
        java.time.Instant afterTheWait = beforeTheWait.plusSeconds(90);
        org.mockito.Mockito.doReturn(beforeTheWait).when(clock).instant();
        when(requestRepository.findOpenIds(patientId, hospitalId)).thenReturn(List.of(openRequestId));
        when(requestRepository.lockById(openRequestId)).thenAnswer(call -> {
            org.mockito.Mockito.doReturn(afterTheWait).when(clock).instant();
            return Optional.of(crossmatch.getRequest());
        });

        service.recordBloodGroup(screenOf(AboGroup.O, AntibodyScreenResult.NEGATIVE, "Wrong sample grouped the first time"));

        assertThat(crossmatch.getInvalidatedAt())
            .isEqualTo(LocalDateTime.ofInstant(afterTheWait, clock.getZone()));
    }

    @Test
    void r117_antibodiesFoundOnARepeatScreenInvalidateThemToo_andASameGroupRepeatDoesNot() {
        TransfusionCrossmatch crossmatch = standingCrossmatchOfThePatient(BloodUnitStatus.ISSUED);
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));

        service.recordBloodGroup(screenOf(AboGroup.A, AntibodyScreenResult.NEGATIVE, null));
        assertThat(crossmatch.isInvalidated()).isFalse();

        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        service.recordBloodGroup(screenOf(AboGroup.A, AntibodyScreenResult.POSITIVE, null));
        assertThat(crossmatch.getInvalidationReason()).isEqualTo(TransfusionCrossmatch.INVALIDATED_ANTIBODY_FOUND);
    }

    /** The mark is the decision: a group corrected back to one the bag suits does not bring the old result back. */
    @Test
    void r117_anInvalidatedCrossmatchIsRefusedAtIssueAndAtTheBedside_evenWhenTheGroupSuitsTheBagAgain() {
        TransfusionRequest request = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(request);
        TransfusionCrossmatch crossmatch = usableCrossmatch(request, bag);
        crossmatch.setInvalidatedAt(LocalDateTime.now().minusMinutes(5));
        crossmatch.setInvalidationReason(TransfusionCrossmatch.INVALIDATED_GROUP_CHANGED);
        UUID requestId = request.getId();
        UUID bagId = bag.getId();

        assertThatThrownBy(() -> service.issueUnit(requestId, bagId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("its crossmatch is no longer valid");
        assertThat(bag.getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);

        bag.setStatus(BloodUnitStatus.ISSUED);
        TransfusionAdministrationRequestDTO hang = hangRequest(request, bag, second);
        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("transfusion.administration.crossmatchInvalidated"));
        verify(administrationRepository, never()).save(any());
    }

    // ── QA r117 (review of #1813): an emergency release made since the mark still reaches the bedside ──

    /** A marked crossmatch on an EMERGENCY request of a patient now typed O+, its bag out, released at the given time. */
    private TransfusionAdministrationRequestDTO hangOfAMarkedBagReleased(RhFactor bagRh,
            com.example.hms.enums.EmergencyReleaseType type, LocalDateTime markedAt, LocalDateTime releasedAt) {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.EMERGENCY);
        BloodUnit bag = unit(AboGroup.O, bagRh, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        TransfusionCrossmatch crossmatch = usableCrossmatch(request, bag);
        crossmatch.setInvalidatedAt(markedAt);
        crossmatch.setInvalidationReason(TransfusionCrossmatch.INVALIDATED_GROUP_CHANGED);
        when(releaseRepository.findFirstByRequest_IdAndBloodUnit_IdOrderByIssuedAtDesc(request.getId(), bag.getId()))
            .thenReturn(Optional.of(com.example.hms.model.EmergencyBloodRelease.builder()
                .request(request).bloodUnit(bag).releaseType(type).issuedAt(releasedAt).build()));
        UUID secondUserId = UUID.randomUUID();
        when(staffRepository.findByUserIdAndHospitalId(secondUserId, hospitalId)).thenReturn(Optional.of(second));
        when(administrationRepository.save(any(TransfusionAdministration.class))).thenAnswer(call -> call.getArgument(0));
        return TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByUserId(secondUserId).build();
    }

    @Test
    void r117_aBagReleasedUncrossmatchedSinceTheMarkIsHung() {
        LocalDateTime marked = LocalDateTime.now().minusMinutes(30);
        TransfusionAdministrationRequestDTO hang = hangOfAMarkedBagReleased(RhFactor.NEGATIVE,
            com.example.hms.enums.EmergencyReleaseType.UNCROSSMATCHED, marked, marked.plusMinutes(10));

        assertThat(service.startAdministration(hang)).isNotNull();
        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void r117_anOPositiveBagReleasedOnADocumentedDecisionSinceTheMarkIsHung() {
        LocalDateTime marked = LocalDateTime.now().minusMinutes(30);
        TransfusionAdministrationRequestDTO hang = hangOfAMarkedBagReleased(RhFactor.POSITIVE,
            com.example.hms.enums.EmergencyReleaseType.O_POSITIVE_DECISION, marked, marked.plusMinutes(10));

        assertThat(service.startAdministration(hang)).isNotNull();
        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void r117_aReleaseMadeBeforeTheMarkDoesNotCount_theMarkWins() {
        LocalDateTime marked = LocalDateTime.now().minusMinutes(30);
        TransfusionAdministrationRequestDTO uncrossmatched = hangOfAMarkedBagReleased(RhFactor.NEGATIVE,
            com.example.hms.enums.EmergencyReleaseType.UNCROSSMATCHED, marked, marked.minusMinutes(10));
        TransfusionAdministrationRequestDTO documented = hangOfAMarkedBagReleased(RhFactor.POSITIVE,
            com.example.hms.enums.EmergencyReleaseType.O_POSITIVE_DECISION, marked, marked.minusMinutes(10));

        assertThatThrownBy(() -> service.startAdministration(uncrossmatched))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("transfusion.administration.crossmatchInvalidated"));
        assertThatThrownBy(() -> service.startAdministration(documented))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("transfusion.administration.crossmatchInvalidated"));
        verify(administrationRepository, never()).save(any());
    }

    /** Review of #1813: a second correction moves the mark past a release made after the first one. */
    @Test
    void r117_aSecondCorrectionAfterTheReleaseMovesTheMark_andTheStartIsRefused() {
        LocalDateTime firstMark = LocalDateTime.now().minusMinutes(30);
        TransfusionAdministrationRequestDTO hang = hangOfAMarkedBagReleased(RhFactor.POSITIVE,
            com.example.hms.enums.EmergencyReleaseType.O_POSITIVE_DECISION, firstMark, firstMark.plusMinutes(10));
        TransfusionCrossmatch crossmatch = crossmatchRepository
            .findByRequest_IdAndBloodUnit_Id(hang.getRequestId(), hang.getBloodUnitId()).orElseThrow();
        when(crossmatchRepository.findStandingForPatient(patientId, hospitalId)).thenReturn(List.of(crossmatch));
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patientId, hospitalId))
            .thenReturn(Optional.of(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE)));
        when(bloodGroupRepository.save(any(PatientBloodGroup.class))).thenAnswer(call -> call.getArgument(0));

        service.recordBloodGroup(screenOf(AboGroup.A, AntibodyScreenResult.NEGATIVE, "Second sample disagrees again"));

        assertThat(crossmatch.getInvalidatedAt()).isAfter(firstMark.plusMinutes(10));
        assertThatThrownBy(() -> service.startAdministration(hang))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("transfusion.administration.crossmatchInvalidated"));
        verify(administrationRepository, never()).save(any());
    }

    /** The way out of a release made before the mark: the crossmatch is repeated on the bag that is out. */
    @Test
    void r117_repeatingTheCrossmatchOnABagThatIsOutLetsItBeHung() {
        LocalDateTime marked = LocalDateTime.now().minusMinutes(30);
        TransfusionAdministrationRequestDTO hang = hangOfAMarkedBagReleased(RhFactor.NEGATIVE,
            com.example.hms.enums.EmergencyReleaseType.UNCROSSMATCHED, marked, marked.minusMinutes(10));
        TransfusionCrossmatch crossmatch = crossmatchRepository
            .findByRequest_IdAndBloodUnit_Id(hang.getRequestId(), hang.getBloodUnitId()).orElseThrow();
        crossmatch.setId(UUID.randomUUID());
        assertThatThrownBy(() -> service.startAdministration(hang)).isInstanceOf(FieldBusinessException.class);

        service.recordCrossmatch(hang.getRequestId(),
            CrossmatchRequestDTO.builder().bloodUnitId(hang.getBloodUnitId()).compatible(Boolean.TRUE).build());

        assertThat(crossmatch.isInvalidated()).isFalse();
        assertThat(service.startAdministration(hang)).isNotNull();
        verify(administrationRepository).save(any(TransfusionAdministration.class));
    }

    @Test
    void r117_theRequestSaysWhichMarkedBagWasReleasedSince_soTheScreenOffersTheStartAgain() {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.EMERGENCY);
        BloodUnit released = unit(AboGroup.O, RhFactor.NEGATIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        BloodUnit held = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        LocalDateTime marked = LocalDateTime.now().minusMinutes(30);
        TransfusionCrossmatch ofReleased = TransfusionCrossmatch.builder().request(request).bloodUnit(released)
            .hospital(hospital).compatible(Boolean.TRUE).performedAt(marked.minusHours(1)).invalidatedAt(marked).build();
        TransfusionCrossmatch ofHeld = TransfusionCrossmatch.builder().request(request).bloodUnit(held)
            .hospital(hospital).compatible(Boolean.TRUE).performedAt(marked.minusHours(1)).invalidatedAt(marked).build();
        com.example.hms.model.EmergencyBloodRelease release = com.example.hms.model.EmergencyBloodRelease.builder()
            .request(request).bloodUnit(released).releaseType(com.example.hms.enums.EmergencyReleaseType.UNCROSSMATCHED)
            .issuedAt(marked.plusMinutes(5)).build();
        com.example.hms.mapper.TransfusionMapper plain = new com.example.hms.mapper.TransfusionMapper(java.time.Clock.systemDefaultZone());

        assertThat(plain.toDto(ofReleased, List.of(release)).isReleasedSinceInvalidation()).isTrue();
        assertThat(plain.toDto(ofHeld, List.of(release)).isReleasedSinceInvalidation()).isFalse();
        release.setIssuedAt(marked.minusMinutes(5));
        assertThat(plain.toDto(ofReleased, List.of(release)).isReleasedSinceInvalidation()).isFalse();
    }

    @Test
    void r117_repeatingTheCrossmatchClearsTheMark() {
        TransfusionRequest request = request(group(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.A, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.CROSSMATCHED);
        bag.setRequest(request);
        TransfusionCrossmatch crossmatch = usableCrossmatch(request, bag);
        crossmatch.setId(UUID.randomUUID());
        crossmatch.setInvalidatedAt(LocalDateTime.now().minusMinutes(5));
        crossmatch.setInvalidationReason(TransfusionCrossmatch.INVALIDATED_GROUP_CHANGED);

        service.recordCrossmatch(request.getId(), compatibleCrossmatch(bag));

        assertThat(crossmatch.isInvalidated()).isFalse();
        assertThat(crossmatch.getInvalidationReason()).isNull();
        assertThat(crossmatch.isUsableAt(LocalDateTime.now())).isTrue();
    }

    // ── QA r117: the volume given is held to the bag ──

    @Test
    void r117_aVolumeAboveTheUnitsOwnVolumeIsRefusedOnItsField_andNothingIsEnded() {
        TransfusionAdministration admin = inProgress();
        admin.getBloodUnit().setVolumeMl(280);
        UUID administrationId = admin.getId();

        assertThatThrownBy(() -> service.completeAdministration(administrationId, 999))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("volumeMl");
                assertThat(refused.getMessageKey()).isEqualTo("transfusion.administration.volumeAboveUnit");
            });
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
        assertThat(admin.getBloodUnit().getStatus()).isEqualTo(BloodUnitStatus.ISSUED);

        service.completeAdministration(administrationId, 280);
        assertThat(admin.getVolumeTransfusedMl()).isEqualTo(280);
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.COMPLETED);
    }

    @Test
    void r117_aVolumeOfZeroIsRefused() {
        TransfusionAdministration admin = inProgress();
        UUID administrationId = admin.getId();

        assertThatThrownBy(() -> service.completeAdministration(administrationId, 0))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("volumeMl"));
        assertThat(admin.getStatus()).isEqualTo(TransfusionAdministrationStatus.IN_PROGRESS);
    }

    // ── QA r117: the bedside identity check is chosen and stated, and the vital signs before the start ──

    private TransfusionAdministrationRequestDTO.TransfusionAdministrationRequestDTOBuilder hangOfAnIssuedBagBy(UUID secondUserId) {
        TransfusionRequest request = request(group(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE), TransfusionUrgency.ROUTINE);
        BloodUnit bag = unit(AboGroup.O, RhFactor.POSITIVE, BloodProductType.PACKED_RED_CELLS, BloodUnitStatus.ISSUED);
        bag.setRequest(request);
        when(staffRepository.findByUserIdAndHospitalId(secondUserId, hospitalId)).thenReturn(Optional.of(second));
        when(administrationRepository.save(any(TransfusionAdministration.class))).thenAnswer(call -> call.getArgument(0));
        return TransfusionAdministrationRequestDTO.builder()
            .requestId(request.getId()).bloodUnitId(bag.getId()).verifiedByUserId(secondUserId);
    }

    @Test
    void r117_aHangWithNoIdentityCheckChosenOrStatedIsRefused_beforeTheSecondCheckersFactorIsUsed() {
        UUID secondUserId = UUID.randomUUID();
        TransfusionAdministrationRequestDTO noMethod = hangOfAnIssuedBagBy(secondUserId).identityConfirmed(true).build();
        TransfusionAdministrationRequestDTO freeText = hangOfAnIssuedBagBy(secondUserId)
            .verificationMethod("Scan du bracelet").identityConfirmed(true).build();
        TransfusionAdministrationRequestDTO notStated = hangOfAnIssuedBagBy(secondUserId)
            .verificationMethod("WRISTBAND_READ").build();

        assertThatThrownBy(() -> service.startAdministration(noMethod))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("verificationMethod"));
        assertThatThrownBy(() -> service.startAdministration(freeText))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("verificationMethod"));
        assertThatThrownBy(() -> service.startAdministration(notStated))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("identityConfirmed"));
        verify(bedsideVerifier, never()).confirm(any(), any(), any(), any());
        verify(administrationRepository, never()).save(any());
    }

    @Test
    void r117_theVitalSignsBeforeTheStartAreKept_andAStartWithNoneIsAllowedAndSaysSo() {
        UUID secondUserId = UUID.randomUUID();
        service.startAdministration(hangOfAnIssuedBagBy(secondUserId)
            .verificationMethod("STATED_IDENTITY").identityConfirmed(true)
            .baselineTemperatureCelsius(new java.math.BigDecimal("37.2")).baselineHeartRateBpm(88)
            .baselineSystolicBpMmHg(118).baselineDiastolicBpMmHg(74).build());
        com.example.hms.payload.dto.transfusion.TransfusionAdministrationResponseDTO none = service.startAdministration(hangOfAnIssuedBagBy(secondUserId)
            .verificationMethod("WRISTBAND_READ").identityConfirmed(true).build());

        org.mockito.ArgumentCaptor<TransfusionAdministration> saved =
            org.mockito.ArgumentCaptor.forClass(TransfusionAdministration.class);
        verify(administrationRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        TransfusionAdministration withVitals = saved.getAllValues().get(0);
        assertThat(withVitals.getBaselineTemperatureCelsius()).isEqualByComparingTo("37.2");
        assertThat(withVitals.getBaselineHeartRateBpm()).isEqualTo(88);
        assertThat(withVitals.getVerificationMethod()).isEqualTo("STATED_IDENTITY");
        assertThat(withVitals.hasNoBaselineVitals()).isFalse();
        assertThat(saved.getAllValues().get(1).hasNoBaselineVitals()).isTrue();
        assertThat(none).isNotNull();
        // the reading goes to the patient's chart, where it is judged and escalated like any other set
        org.mockito.ArgumentCaptor<TransfusionAdministration> charted =
            org.mockito.ArgumentCaptor.forClass(TransfusionAdministration.class);
        verify(maternityVitalCharting, org.mockito.Mockito.times(2)).chartTransfusionBaseline(charted.capture());
        assertThat(charted.getAllValues().get(0)).isSameAs(withVitals);
    }

    /** The bounds every vitals form uses: a typing slip is refused by name, an absent value is not. */
    @Test
    void r117_aVitalSignTypedBeforeTheStartIsHeldToThePlausibilityBounds() {
        try (jakarta.validation.ValidatorFactory factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            jakarta.validation.Validator validator = factory.getValidator();
            TransfusionAdministrationRequestDTO slips = TransfusionAdministrationRequestDTO.builder()
                .requestId(UUID.randomUUID()).bloodUnitId(UUID.randomUUID()).verifiedByUserId(UUID.randomUUID())
                .verificationMethod("WRISTBAND_READ").identityConfirmed(true)
                .baselineTemperatureCelsius(new java.math.BigDecimal("45.0")).baselineHeartRateBpm(400)
                .baselineSystolicBpMmHg(60).baselineDiastolicBpMmHg(150).baselineSpo2Percent(150).build();
            TransfusionAdministrationRequestDTO none = TransfusionAdministrationRequestDTO.builder()
                .requestId(UUID.randomUUID()).bloodUnitId(UUID.randomUUID()).verifiedByUserId(UUID.randomUUID())
                .verificationMethod("WRISTBAND_READ").identityConfirmed(true).build();
            TransfusionAdministrationRequestDTO unchosen = TransfusionAdministrationRequestDTO.builder()
                .requestId(UUID.randomUUID()).bloodUnitId(UUID.randomUUID()).verifiedByUserId(UUID.randomUUID()).build();

            // an identity check left unchosen is named with the form's other refusals, in one press
            assertThat(validator.validate(unchosen)).extracting(violation -> violation.getPropertyPath().toString())
                .containsExactly("verificationMethod");
            assertThat(validator.validate(slips)).extracting(violation -> violation.getPropertyPath().toString())
                .containsExactlyInAnyOrder("baselineTemperatureCelsius", "baselineHeartRateBpm", "baselineSpo2Percent",
                    "bloodPressureOrdered");
            none.setBaselineTemperatureCelsius(new java.math.BigDecimal("37.25"));
            assertThat(validator.validate(none)).extracting(v -> v.getPropertyPath().toString())
                .containsExactly("baselineTemperatureCelsius");
            none.setBaselineTemperatureCelsius(null);
            assertThat(validator.validate(none)).isEmpty();
        }
    }
}
