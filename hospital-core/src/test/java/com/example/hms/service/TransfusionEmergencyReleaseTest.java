package com.example.hms.service;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.AntibodyScreenResult;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.BloodUnitStatus;
import com.example.hms.enums.EmergencyReleaseType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.enums.RhFactor;
import com.example.hms.enums.TransfusionAdministrationStatus;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.enums.TransfusionUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.mapper.TransfusionMapper;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.EmergencyBloodRelease;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientBloodGroup;
import com.example.hms.model.Staff;
import com.example.hms.model.TransfusionAdministration;
import com.example.hms.model.TransfusionCrossmatch;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.payload.dto.transfusion.CrossmatchRequestDTO;
import com.example.hms.payload.dto.transfusion.EmergencyReleaseOptionsDTO;
import com.example.hms.payload.dto.transfusion.EmergencyReleaseRequestDTO;
import com.example.hms.payload.dto.transfusion.TransfusionAdministrationRequestDTO;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.EmergencyBloodReleaseRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientBloodGroupRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TransfusionAdministrationRepository;
import com.example.hms.repository.TransfusionCrossmatchRepository;
import com.example.hms.repository.TransfusionReactionRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.impl.TransfusionServiceImpl;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The emergency release rules (user-supplied guidance 2026-11-06), each at the choke point that enforces it. */
@ExtendWith({MockitoExtension.class, com.example.hms.i18n.EnglishMessageBundles.class})
@MockitoSettings(strictness = Strictness.LENIENT)
class TransfusionEmergencyReleaseTest {

    @Mock private PatientBloodGroupRepository bloodGroupRepository;
    @Mock private PatientRepository patientRepository;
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
    @Mock private InBasketService inBasketService;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private EmergencyBloodReleaseRepository releaseRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private UserRepository userRepository;
    @Spy private Clock clock = Clock.systemDefaultZone();
    @Spy private TransfusionMapper mapper = new TransfusionMapper(Clock.systemDefaultZone());

    @InjectMocks private TransfusionServiceImpl service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID issuer = UUID.randomUUID();
    private final UUID doctor = UUID.randomUUID();
    private final UUID director = UUID.randomUUID();
    private Hospital hospital;
    private Patient patient;
    private final List<EmergencyBloodRelease> rows = new ArrayList<>();
    private UUID negativeShownId;
    private com.example.hms.service.transfusion.OPositiveAuthorityFixture positive;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(hospitalId);
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setGender("FEMALE");
        patient.setDateOfBirth(LocalDate.now().minusYears(30));
        // V380: the O positive decision service, real, with the hospital protocol active (the defaults).
        positive = new com.example.hms.service.transfusion.OPositiveAuthorityFixture(
            assignmentRepository, userRepository, roleValidator, clock, bloodGroupRepository, crossmatchRepository,
            administrationRepository).activeProtocol();
        service.setPositiveAuthority(positive.service);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(issuer);
        when(unitRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(requestRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(crossmatchRepository.save(any())).thenAnswer(call -> {
            TransfusionCrossmatch saved = call.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        when(releaseRepository.save(any())).thenAnswer(call -> {
            EmergencyBloodRelease row = call.getArgument(0);
            row.setId(UUID.randomUUID());
            rows.add(row);
            return row;
        });
        when(userRepository.getReferenceById(any())).thenAnswer(call -> user(call.getArgument(0)));
        when(assignmentRepository.existsActiveWitness(any(), eq(hospitalId), anySet())).thenReturn(true);
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(eq(hospitalId), anySet())).thenReturn(List.of(user(director)));
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdOrderByPerformedAtDesc(any(), any())).thenReturn(List.of());
    }

    private static User user(UUID id) {
        User user = new User();
        user.setId(id);
        user.setUsername("u-" + id);
        return user;
    }

    private void adultMale() {
        patient.setGender("MALE");
        patient.setDateOfBirth(LocalDate.now().minusYears(40));
    }

    private PatientBloodGroup typed(AboGroup abo, RhFactor rh, AntibodyScreenResult screen) {
        PatientBloodGroup group = PatientBloodGroup.builder().patient(patient).hospital(hospital).aboGroup(abo).rhFactor(rh)
            .antibodyScreen(screen).performedAt(LocalDateTime.now().minusHours(1))
            .expiresAt(LocalDateTime.now().plusHours(48)).superseded(Boolean.FALSE).build();
        group.setId(UUID.randomUUID());
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patient.getId(), hospitalId))
            .thenReturn(Optional.of(group));
        return group;
    }

    private TransfusionRequest emergency() {
        return request(TransfusionUrgency.EMERGENCY, BloodProductType.PACKED_RED_CELLS);
    }

    private TransfusionRequest request(TransfusionUrgency urgency, BloodProductType product) {
        TransfusionRequest request = TransfusionRequest.builder().patient(patient).hospital(hospital).productType(product)
            .unitsRequested(1).indication("Haemorrhage").urgency(urgency).status(TransfusionRequestStatus.REQUESTED)
            .requestedAt(LocalDateTime.now()).build();
        request.setId(UUID.randomUUID());
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));
        return request;
    }

    private BloodUnit bag(AboGroup abo, RhFactor rh, BloodUnitStatus status) {
        return bag(abo, rh, status, BloodProductType.PACKED_RED_CELLS);
    }

    private BloodUnit bag(AboGroup abo, RhFactor rh, BloodUnitStatus status, BloodProductType product) {
        BloodUnit unit = BloodUnit.builder().hospital(hospital).unitNumber("U-" + abo + rh).productType(product)
            .aboGroup(abo).rhFactor(rh).expiresOn(LocalDate.now().plusDays(20)).status(status).build();
        unit.setId(UUID.randomUUID());
        when(unitRepository.findById(unit.getId())).thenReturn(Optional.of(unit));
        return unit;
    }

    private void noONegativeInStock() {
        when(unitRepository.findStockForPatient(hospitalId, patient.getId(), BloodProductType.PACKED_RED_CELLS, AboGroup.O, RhFactor.NEGATIVE,
            LocalDate.now())).thenReturn(List.of());
    }

    private void oNegativeInStock() {
        BloodUnit shown = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.RETURNED);
        shown.setUnitNumber("ONEG-SHOWN");
        when(unitRepository.findStockForPatient(hospitalId, patient.getId(), BloodProductType.PACKED_RED_CELLS, AboGroup.O, RhFactor.NEGATIVE,
            LocalDate.now())).thenReturn(List.of(shown));
        negativeShownId = shown.getId();
    }

    private TransfusionCrossmatch resultOnFile(TransfusionRequest request, BloodUnit unit, boolean compatible) {
        TransfusionCrossmatch result = TransfusionCrossmatch.builder().request(request).bloodUnit(unit).hospital(hospital)
            .compatible(compatible).incompatibilityReason(compatible ? null : "Anti-K")
            .performedAt(LocalDateTime.now().minusMinutes(10)).expiresAt(LocalDateTime.now().plusHours(72)).build();
        result.setId(UUID.randomUUID());
        when(crossmatchRepository.findByRequest_IdAndBloodUnit_Id(request.getId(), unit.getId())).thenReturn(Optional.of(result));
        return result;
    }

    private EmergencyReleaseRequestDTO decision(BloodUnit unit) {
        return documented(unit, EmergencyReleaseType.O_POSITIVE_DECISION);
    }

    private EmergencyReleaseRequestDTO stated(EmergencyReleaseRequestDTO release) {
        release.setNegativeUnobtainable(Boolean.TRUE);
        return release;
    }

    private EmergencyReleaseRequestDTO incompatibleRelease(BloodUnit unit) {
        EmergencyReleaseRequestDTO release = documented(unit, EmergencyReleaseType.SEROLOGICALLY_INCOMPATIBLE);
        // V381: every incompatible release says why this bag, and whether the patient was told.
        release.setUnitChoiceReason("No compatible unit in stock; the only unit crossmatched");
        release.setPatientInformation(com.example.hms.enums.PatientInformedStatus.NOT_POSSIBLE);
        return release;
    }

    private EmergencyReleaseRequestDTO documented(BloodUnit unit, EmergencyReleaseType type) {
        return EmergencyReleaseRequestDTO.builder().bloodUnitId(unit.getId()).releaseType(type)
            .reason("  Massive haemorrhage  ").authoriserUserId(doctor).build();
    }

    private void refused(TransfusionRequest request, BloodUnit unit, String message) {
        UUID requestId = request.getId();
        UUID unitId = unit.getId();
        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(BusinessException.class).hasMessageContaining(message);
        assertThat(unit.getStatus()).isNotEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).isEmpty();
    }

    // ── An incompatible result follows the patient (independent review, High) ─────────

    @Test
    @DisplayName("a bag found incompatible for this patient on another request does not go out uncrossmatched, O negative or O positive")
    void foundIncompatibleOnAnotherRequest() {
        adultMale();
        for (RhFactor rh : RhFactor.values()) {
            TransfusionRequest request = emergency();
            UUID requestId = request.getId();
            BloodUnit unit = bag(AboGroup.O, rh, BloodUnitStatus.RETURNED);
            when(crossmatchRepository.findIncompatibleUnitIdsForPatient(patient.getId())).thenReturn(List.of(unit.getId()));
            refused(request, unit, "on another request");
            EmergencyReleaseRequestDTO silent = incompatibleRelease(unit);
            assertThatThrownBy(() -> service.emergencyRelease(requestId, silent)).hasMessageContaining("on another request");
        }
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit positive = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        when(crossmatchRepository.findIncompatibleUnitIdsForPatient(patient.getId())).thenReturn(List.of(positive.getId()));
        EmergencyReleaseRequestDTO release = decision(positive);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, release)).hasMessageContaining("on another request");
        assertThat(rows).isEmpty();
    }

    @Test
    @DisplayName("nor does it hang, and the options hide it; once recorded here the action can release it, and a repeat here that finds it compatible goes out normally")
    void foundIncompatibleElsewhereAtTheBedsideAndAfter() {
        adultMale();
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.ISSUED);
        unit.setRequest(request);
        when(crossmatchRepository.findIncompatibleUnitIdsForPatient(patient.getId())).thenReturn(List.of(unit.getId()));
        assertThatThrownBy(() -> hang(request, unit)).hasMessageContaining("came back incompatible");

        BloodUnit stock = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.RETURNED);
        when(crossmatchRepository.findIncompatibleUnitIdsForPatient(patient.getId())).thenReturn(List.of(unit.getId(), stock.getId()));
        when(unitRepository.findAssignable(eq(hospitalId), any())).thenReturn(List.of(stock));
        assertThat(service.emergencyReleaseOptions(request.getId()).getUnits()).isEmpty();

        unit.setStatus(BloodUnitStatus.RETURNED);
        TransfusionCrossmatch here = resultOnFile(request, unit, false);
        service.emergencyRelease(request.getId(), incompatibleRelease(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);

        here.setCompatible(true);
        TransfusionRequest second = emergency();
        BloodUnit repeated = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.CROSSMATCHED);
        resultOnFile(second, repeated, true);
        when(crossmatchRepository.findIncompatibleUnitIdsForPatient(patient.getId())).thenReturn(List.of(repeated.getId()));
        service.issueUnit(second.getId(), repeated.getId());
        assertThat(repeated.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    @DisplayName("an O negative plasma, platelet or cryoprecipitate bag does not go out uncrossmatched to an untyped patient")
    void oNegativeIsRedCellsOnly() {
        for (BloodProductType product : List.of(BloodProductType.FRESH_FROZEN_PLASMA, BloodProductType.PLATELETS, BloodProductType.CRYOPRECIPITATE)) {
            refused(request(TransfusionUrgency.EMERGENCY, product), bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE, product),
                "Only group O red cells");
        }
    }

    @Test
    @DisplayName("each result gets its own item: a second incompatible result on one row is not lost to the one-per-reference rule")
    void aSecondResultIsASecondItem() {
        UUID requester = UUID.randomUUID();
        TransfusionRequest request = request(TransfusionUrgency.ROUTINE, BloodProductType.PACKED_RED_CELLS);
        request.setRequestedBy(staff(requester));
        typed(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.ISSUED);
        unit.setRequest(request);
        TransfusionCrossmatch row = resultOnFile(request, unit, true);
        service.recordCrossmatch(request.getId(), result(unit, false));
        row.setCompatible(true);
        row.setPerformedAt(LocalDateTime.now().minusDays(1));
        unit.setStatus(BloodUnitStatus.ISSUED);
        service.recordCrossmatch(request.getId(), result(unit, false));

        ArgumentCaptor<CreateInBasketItemRequest> items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasketService, org.mockito.Mockito.atLeast(2)).createItemInNewTransaction(items.capture());
        // QA D4178 review: the « bag to recover » tasks ride beside the result notices; the notices are two.
        List<CreateInBasketItemRequest> notices = items.getAllValues().stream()
            .filter(item -> !TransfusionServiceImpl.UNIT_REFERENCE_TYPE.equals(item.getReferenceType())).toList();
        assertThat(notices).hasSize(2);
        assertThat(notices.get(0).getReferenceId()).isNotEqualTo(notices.get(1).getReferenceId());
    }

    @Test
    @DisplayName("a bag out on a recorded release is not released twice, and no release writes a second director item")
    void noSecondRelease() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        lastRowIs(request, unit);
        service.emergencyRelease(requestId, incompatibleRelease(unit));
        EmergencyReleaseRequestDTO again = incompatibleRelease(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, again)).hasMessageContaining("already out");
        assertThat(rows).hasSize(1);
        verify(inBasketService, times(1)).createItemInNewTransaction(any());

        adultMale();
        TransfusionRequest plain = emergency();
        UUID plainId = plain.getId();
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        lastRowIs(plain, negative);
        rows.clear();
        service.issueUnit(plainId, negative.getId());
        UUID negativeId = negative.getId();
        assertThatThrownBy(() -> service.issueUnit(plainId, negativeId)).hasMessageContaining("already out");
        assertThat(rows).hasSize(1);
    }

    @Test
    @DisplayName("an O positive bag out with no decision can take one when the patient is typed Rh negative since")
    void aDecisionAfterTheBagIsOut() {
        adultMale();
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        lastRowIs(request, unit);
        service.issueUnit(request.getId(), unit.getId());
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of(unit));

        assertThat(service.emergencyReleaseOptions(request.getId()).getUnits())
            .singleElement().satisfies(option -> assertThat(option.isDecisionRequired()).isTrue());

        service.emergencyRelease(request.getId(), decision(unit));
        assertThat(rows).extracting(EmergencyBloodRelease::getReleaseType)
            .containsExactly(EmergencyReleaseType.UNCROSSMATCHED, EmergencyReleaseType.O_POSITIVE_DECISION);
        hang(request, unit);
        verify(administrationRepository).save(any());
    }

    @Test
    @DisplayName("a held O positive bag whose crossmatch no longer stands reaches the form that asks for the decision")
    void aHeldBagReachesTheDecision() {
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.CROSSMATCHED);
        unit.setRequest(request);
        when(unitRepository.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of(unit));

        assertThat(service.emergencyReleaseOptions(request.getId()).getUnits()).singleElement()
            .satisfies(option -> assertThat(option.isDecisionRequired()).isTrue());
    }

    @Test
    @DisplayName("a global-view caller cannot send another hospital's bag out on this request")
    void noBagFromAnotherHospital() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        unit.setHospital(other);
        UUID unitId = unit.getId();
        assertThatThrownBy(() -> service.issueUnit(requestId, unitId))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("nor crossmatch it, nor hang it, in global view")
    void noOtherHospitalsBagOnCrossmatchOrHang() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.ISSUED);
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        unit.setHospital(other);
        CrossmatchRequestDTO crossmatch = result(unit, false);
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, crossmatch))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> hang(request, unit)).isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("a bag left issued on a cancelled request is not hung")
    void noHangOnACancelledRequest() {
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.ISSUED);
        unit.setRequest(request);
        request.setStatus(TransfusionRequestStatus.CANCELLED);
        assertThatThrownBy(() -> hang(request, unit)).hasMessageContaining("closed");
    }

    @Test
    @DisplayName("a caller nobody can name cannot make a documented release")
    void anUnnamedCaller() {
        when(roleValidator.getCurrentUserId()).thenReturn(null);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        EmergencyReleaseRequestDTO release = decision(bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE));
        assertThatThrownBy(() -> service.emergencyRelease(requestId, release))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    @DisplayName("with no lab director here, the review item goes to the authoriser")
    void noDirectorTellsTheAuthoriser() {
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(eq(hospitalId), anySet())).thenReturn(List.of());
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        service.emergencyRelease(request.getId(), incompatibleRelease(unit));
        ArgumentCaptor<CreateInBasketItemRequest> item = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasketService).createItemInNewTransaction(item.capture());
        assertThat(item.getValue().getRecipientUserId()).isEqualTo(doctor);
    }

    // ── A. O positive ───────────────────────────────────────────────────

    @Test
    @DisplayName("an adult male takes O negative or O positive with no extra step, and the row says uncrossmatched")
    void adultMaleTakesEitherWithNoStep() {
        adultMale();
        for (RhFactor rh : RhFactor.values()) {
            TransfusionRequest request = emergency();
            BloodUnit unit = bag(AboGroup.O, rh, BloodUnitStatus.AVAILABLE);
            service.issueUnit(request.getId(), unit.getId());
            assertThat(unit.getStatus()).as(rh.name()).isEqualTo(BloodUnitStatus.ISSUED);
        }
        assertThat(rows).hasSize(2).allSatisfy(row -> {
            assertThat(row.getReleaseType()).isEqualTo(EmergencyReleaseType.UNCROSSMATCHED);
            assertThat(row.getReason()).isNull();
            assertThat(row.getAuthoriser()).isNull();
            assertThat(row.getIssuedBy().getId()).isEqualTo(issuer);
        });
    }

    @Test
    @DisplayName("O positive never goes out uncrossmatched on a request that is not an emergency")
    void notOnAnOrdinaryRequest() {
        adultMale();
        refused(request(TransfusionUrgency.URGENT, BloodProductType.PACKED_RED_CELLS),
            bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "Only group O red cells");
    }

    @Test
    @DisplayName("plasma and platelets are not widened: an O positive bag of them is refused, decision or not")
    void notPlasmaOrPlatelets() {
        adultMale();
        for (BloodProductType product : List.of(BloodProductType.FRESH_FROZEN_PLASMA, BloodProductType.PLATELETS, BloodProductType.CRYOPRECIPITATE)) {
            TransfusionRequest request = request(TransfusionUrgency.EMERGENCY, product);
            BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE, product);
            refused(request, unit, "Only group O red cells");
            UUID requestId = request.getId();
            EmergencyReleaseRequestDTO release = decision(unit);
            assertThatThrownBy(() -> service.emergencyRelease(requestId, release)).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    @DisplayName("a woman with O negative showing in stock: refused on its field without the statement, out with it, never an outright refusal")
    void oNegativeShowingAsksForTheStatement() {
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");
        UUID requestId = request.getId();
        EmergencyReleaseRequestDTO silent = decision(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, silent))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getMessage()).contains("ONEG-SHOWN").contains("cannot be obtained in time"));
        EmergencyReleaseRequestDTO no = decision(unit);
        no.setNegativeUnobtainable(Boolean.FALSE);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, no)).isInstanceOf(FieldBusinessException.class);
        assertThat(rows).isEmpty();
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);

        service.emergencyRelease(requestId, stated(decision(unit)));

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getNegativeUnobtainableStated()).isTrue();
            assertThat(row.getNegativeUnitsShown()).isEqualTo("ONEG-SHOWN");
            assertThat(row.getReason()).isEqualTo("Massive haemorrhage");
            assertThat(row.getAuthoriser().getId()).isEqualTo(doctor);
        });
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription()).contains("stated not obtainable in time")
            .contains(negativeShownId.toString()).doesNotContain("ONEG-SHOWN");
    }

    @Test
    @DisplayName("a woman known Rh positive keeps this path: every female patient")
    void aWomanKnownRhPositive() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        oNegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO silent = decision(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, silent)).isInstanceOf(FieldBusinessException.class);
        service.emergencyRelease(requestId, stated(decision(unit)));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    @DisplayName("no O negative showing: no statement asked, and one sent records nothing")
    void noStockNoStatement() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.emergencyRelease(request.getId(), stated(decision(unit)));
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getNegativeUnobtainableStated()).isFalse();
            assertThat(row.getNegativeUnitsShown()).isNull();
        });
    }

    @Test
    @DisplayName("an adult male with a positive screen and O negative in stock takes the decision and no statement")
    void anAdultMaleTakesNoStatement() {
        adultMale();
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.emergencyRelease(request.getId(), decision(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getNegativeUnobtainableStated()).isFalse());
        // V380: no statement was asked, and the stock holds O negative: never recorded as « out of stock ».
        assertThat(positive.last().getNegativeStatus()).isEqualTo(com.example.hms.enums.ONegativeStatus.PROTOCOL_FIRST_LINE);
    }

    @Test
    @DisplayName("the wire names are the ones the portal reads")
    void wireNames() {
        String json = new tools.jackson.databind.json.JsonMapper().writeValueAsString(EmergencyReleaseOptionsDTO.builder()
            .negativeStock(List.of()).units(List.of(EmergencyReleaseOptionsDTO.Unit.builder().build())).build());
        assertThat(json).contains("\"negativeStock\"").contains("\"statementRequired\"").contains("\"decisionRequired\"");
        tools.jackson.databind.json.JsonMapper mapper = new tools.jackson.databind.json.JsonMapper();
        assertThat(mapper.writeValueAsString(com.example.hms.payload.dto.transfusion.EmergencyBloodReleaseResponseDTO.builder().build()))
            .contains("\"negativeUnobtainableStated\"").contains("\"negativeUnitsShown\"");
        assertThat(mapper.readValue("{\"negativeUnobtainable\":true}", EmergencyReleaseRequestDTO.class).getNegativeUnobtainable()).isTrue();
    }

    @Test
    @DisplayName("a long stock list does not lose the audit row: the sentence fits its column, the release row keeps every bag")
    void aLongStockListFitsTheAudit() {
        List<BloodUnit> many = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            BloodUnit shown = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
            shown.setUnitNumber("ONEG-" + i);
            many.add(shown);
        }
        when(unitRepository.findStockForPatient(hospitalId, patient.getId(), BloodProductType.PACKED_RED_CELLS, AboGroup.O, RhFactor.NEGATIVE,
            LocalDate.now())).thenReturn(many);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);

        service.emergencyRelease(request.getId(), stated(decision(unit)));

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription()).hasSizeLessThanOrEqualTo(2048).endsWith(",+40")
            .matches(".* stock shown \\S+$");
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getNegativeUnitsShown()).contains("ONEG-0").contains("ONEG-59"));
    }

    @Test
    @DisplayName("the adult male who needs no step goes out on plain issue with O negative in stock, no statement")
    void aPlainAdultMaleIgnoresTheStock() {
        adultMale();
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(request.getId(), unit.getId());
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getReleaseType()).isEqualTo(EmergencyReleaseType.UNCROSSMATCHED);
            assertThat(row.getNegativeUnobtainableStated()).isFalse();
        });
    }

    @Test
    @DisplayName("an adult male typed Rh negative takes the statement too while O negative shows")
    void aTypedRhNegativeMaleTakesTheStatement() {
        adultMale();
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        oNegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO silent = decision(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, silent)).hasMessageContaining("cannot be obtained in time");
        service.emergencyRelease(requestId, stated(decision(unit)));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    @DisplayName("the options tell the incompatible form which bag needs the statement, so the server's refusal can always be answered")
    void incompatibleOptionsAskForTheStatement() {
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit positive = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.RETURNED);
        List<TransfusionCrossmatch> results = List.of(resultOnFile(request, positive, false), resultOnFile(request, negative, false));
        when(crossmatchRepository.findByRequest_IdOrderByPerformedAtDesc(request.getId())).thenReturn(results);

        assertThat(service.emergencyReleaseOptions(request.getId()).getIncompatibleUnits())
            .extracting(EmergencyReleaseOptionsDTO.IncompatibleUnit::isStatementRequired, EmergencyReleaseOptionsDTO.IncompatibleUnit::isReleasable)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(true, true), org.assertj.core.groups.Tuple.tuple(false, true));
    }

    @Test
    @DisplayName("a woman with no O negative left: plain issue asks for the decision, the documented release goes out")
    void noONegativeTakesTheDecision() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");

        service.emergencyRelease(request.getId(), decision(unit));

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getReleaseType()).isEqualTo(EmergencyReleaseType.O_POSITIVE_DECISION);
            assertThat(row.getReason()).isEqualTo("Massive haemorrhage");
            assertThat(row.getAuthoriser().getId()).isEqualTo(doctor);
            assertThat(row.getIssuedBy().getId()).isEqualTo(issuer);
            assertThat(row.getIssuedAt()).isNotNull();
            assertThat(row.getBloodUnit()).isSameAs(unit);
        });
    }

    @Test
    @DisplayName("V380: a woman at the hospital's cut-off takes that path, an unknown sex and a boy too; above the cut-off she does not")
    void theAgeCutoff() {
        noONegativeInStock();
        patient.setDateOfBirth(LocalDate.now().minusYears(70));
        TransfusionRequest above = emergency();
        BloodUnit forHer = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(above.getId(), forHer.getId());
        assertThat(forHer.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        rows.clear();
        patient.setDateOfBirth(LocalDate.now().minusYears(50));
        refused(emergency(), bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "documented emergency decision");
        patient.setGender(null);
        refused(emergency(), bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "documented emergency decision");
        patient.setGender("MALE");
        patient.setDateOfBirth(LocalDate.now().minusYears(10));
        refused(emergency(), bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "documented emergency decision");
    }

    @Test
    @DisplayName("an adult male typed Rh negative takes the same path, and an A negative bag stays refused")
    void typedRhNegative() {
        adultMale();
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        oNegativeInStock();
        refused(emergency(), bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "documented emergency decision");
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");
        service.emergencyRelease(request.getId(), decision(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    @DisplayName("a positive screen on an adult male makes the decision mandatory and does not block, and the row keeps the warning")
    void positiveScreenAsksForTheDecision() {
        adultMale();
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");
        service.emergencyRelease(request.getId(), decision(unit));
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getAntibodyWarning()).isTrue());
    }

    @Test
    @DisplayName("an antibody found on an earlier, superseded screen is still known")
    void aSupersededPositiveScreenStillCounts() {
        adultMale();
        PatientBloodGroup current = typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        PatientBloodGroup earlier = PatientBloodGroup.builder().patient(patient).hospital(hospital).aboGroup(AboGroup.A)
            .rhFactor(RhFactor.POSITIVE).antibodyScreen(AntibodyScreenResult.POSITIVE).antibodyDetail("Anti-D")
            .performedAt(LocalDateTime.now().minusYears(2)).superseded(Boolean.TRUE).build();
        when(bloodGroupRepository.findByPatient_IdAndHospital_IdOrderByPerformedAtDesc(patient.getId(), hospitalId))
            .thenReturn(List.of(current, earlier));
        refused(emergency(), bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE), "documented emergency decision");
    }

    @Test
    @DisplayName("a decision needs a reason and a named, live person: each missing piece is refused on its field")
    void aDecisionIsDocumented() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO noReason = decision(unit);
        noReason.setReason("   ");
        EmergencyReleaseRequestDTO longReason = decision(unit);
        longReason.setReason("x".repeat(501));
        EmergencyReleaseRequestDTO noName = decision(unit);
        noName.setAuthoriserUserId(null);
        EmergencyReleaseRequestDTO uncrossmatched = documented(unit, EmergencyReleaseType.UNCROSSMATCHED);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, noReason)).isInstanceOf(FieldBusinessException.class).hasMessageContaining("reason");
        assertThatThrownBy(() -> service.emergencyRelease(requestId, longReason)).isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, noName)).isInstanceOf(FieldBusinessException.class).hasMessageContaining("Name the physician");
        assertThatThrownBy(() -> service.emergencyRelease(requestId, uncrossmatched)).isInstanceOf(FieldBusinessException.class);
        when(assignmentRepository.existsActiveWitness(any(), eq(hospitalId), anySet())).thenReturn(false);
        EmergencyReleaseRequestDTO stranger = decision(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, stranger)).isInstanceOf(FieldBusinessException.class).hasMessageContaining("active role");
        assertThat(rows).isEmpty();
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.AVAILABLE);
    }

    @Test
    @DisplayName("the decision is for an O positive bag on an emergency request, nothing else")
    void aDecisionOnlyCoversOPositive() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit aPositive = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO other = decision(aPositive);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, other)).hasMessageContaining("not O positive");
        TransfusionRequest urgent = request(TransfusionUrgency.URGENT, BloodProductType.PACKED_RED_CELLS);
        UUID urgentId = urgent.getId();
        EmergencyReleaseRequestDTO notEmergency = decision(bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE));
        assertThatThrownBy(() -> service.emergencyRelease(urgentId, notEmergency)).hasMessageContaining("emergency request");
    }

    // ── Hang agrees with issue ──────────────────────────────────────────

    private Staff staff(UUID userId) {
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        staff.setActive(true);
        staff.setUser(user(userId));
        return staff;
    }

    private void hang(TransfusionRequest request, BloodUnit unit) {
        Staff nurse = staff(UUID.randomUUID());
        Staff second = staff(UUID.randomUUID());
        // QA D4141: the second checker is of the bedside team and confirms themselves (BedsideVerifierConfirmationTest).
        com.example.hms.model.Role nurseRole = new com.example.hms.model.Role();
        nurseRole.setCode("ROLE_NURSE");
        com.example.hms.model.UserRoleHospitalAssignment secondAssignment = new com.example.hms.model.UserRoleHospitalAssignment();
        secondAssignment.setRole(nurseRole);
        second.setAssignment(secondAssignment);
        service.setBedsideVerifier(org.mockito.Mockito.mock(com.example.hms.service.transfusion.BedsideVerifierConfirmation.class));
        service.setMaternityVitalCharting(org.mockito.Mockito.mock(com.example.hms.service.vitals.MaternityVitalCharting.class));
        when(staffRepository.findByUserIdAndHospitalId(issuer, hospitalId)).thenReturn(Optional.of(nurse));
        when(staffRepository.findById(second.getId())).thenReturn(Optional.of(second));
        when(administrationRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        service.startAdministration(TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(unit.getId()).verifiedByStaffId(second.getId()).build());
    }

    private void lastRowIs(TransfusionRequest request, BloodUnit unit) {
        when(releaseRepository.findFirstByRequest_IdAndBloodUnit_IdOrderByIssuedAtDesc(request.getId(), unit.getId()))
            .thenAnswer(call -> rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(rows.size() - 1)));
    }

    @Test
    @DisplayName("a documented O positive for a patient typed Rh negative is not refused at the bedside")
    void theBedsideHonoursTheDecision() {
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        lastRowIs(request, unit);
        service.emergencyRelease(request.getId(), decision(unit));

        hang(request, unit);

        verify(administrationRepository).save(any());
    }

    @Test
    @DisplayName("with no documented release the group re-check still stops that bag at the bedside")
    void theGroupRecheckStillStopsEverythingElse() {
        adultMale();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        lastRowIs(request, unit);
        service.issueUnit(request.getId(), unit.getId());
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);

        assertThatThrownBy(() -> hang(request, unit)).hasMessageContaining("blood group excludes");
    }

    @Test
    @DisplayName("the bedside still takes two people on a documented release")
    void theTwoPersonCheckStays() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        lastRowIs(request, unit);
        service.emergencyRelease(request.getId(), decision(unit));
        TransfusionAdministrationRequestDTO noSecond = TransfusionAdministrationRequestDTO.builder().verificationMethod("WRISTBAND_SCAN").identityConfirmed(true)
            .requestId(request.getId()).bloodUnitId(unit.getId()).build();

        assertThatThrownBy(() -> service.startAdministration(noSecond)).isInstanceOf(FieldBusinessException.class);
    }

    // ── B. Serologically incompatible ───────────────────────────────────

    @Test
    @DisplayName("ordinary issue never releases a bag with an incompatible result; the action does, and the result still reads incompatible")
    void theActionIsTheOnlyWayOutAndTheResultStays() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        TransfusionCrossmatch result = resultOnFile(request, unit, false);
        lastRowIs(request, unit);
        refused(request, unit, "came back incompatible");

        service.emergencyRelease(request.getId(), incompatibleRelease(unit));

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(unit.getRequest()).isSameAs(request);
        assertThat(result.getCompatible()).isFalse();
        assertThat(result.getIncompatibilityReason()).isEqualTo("Anti-K");
        verify(crossmatchRepository, never()).save(any());
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getReleaseType()).isEqualTo(EmergencyReleaseType.SEROLOGICALLY_INCOMPATIBLE);
            assertThat(row.getReason()).isEqualTo("Massive haemorrhage");
            assertThat(row.getAuthoriser().getId()).isEqualTo(doctor);
            assertThat(row.getIssuedBy().getId()).isEqualTo(issuer);
            assertThat(row.getIssuedAt()).isNotNull();
            assertThat(row.getBloodUnit()).isSameAs(unit);
        });

        hang(request, unit);
        verify(administrationRepository).save(any());
    }

    @Test
    @DisplayName("ordinary issue refuses a group O bag with an incompatible result too, for the adult male who needs no step")
    void ordinaryIssueRefusesGroupOFoundIncompatible() {
        adultMale();
        for (RhFactor rh : RhFactor.values()) {
            TransfusionRequest request = emergency();
            BloodUnit unit = bag(AboGroup.O, rh, BloodUnitStatus.RETURNED);
            resultOnFile(request, unit, false);
            refused(request, unit, "came back incompatible");
        }
    }

    @Test
    @DisplayName("two bags on one request are two records, each tied to its unit")
    void eachBagIsItsOwnRecord() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        TransfusionRequest request = emergency();
        BloodUnit first = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        BloodUnit second = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, first, false);
        resultOnFile(request, second, false);

        service.emergencyRelease(request.getId(), incompatibleRelease(first));
        service.emergencyRelease(request.getId(), incompatibleRelease(second));

        assertThat(rows).extracting(EmergencyBloodRelease::getBloodUnit).containsExactly(first, second);
        verify(inBasketService, times(2)).createItemInNewTransaction(any());
    }

    @Test
    @DisplayName("an ABO exclusion stays refused by this action; so does a non-O bag for an untyped patient")
    void aboExclusionStaysRefused() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit bGroup = bag(AboGroup.B, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, bGroup, false);
        EmergencyReleaseRequestDTO excluded = incompatibleRelease(bGroup);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, excluded)).hasMessageContaining("group excludes");
        assertThat(bGroup.getStatus()).isEqualTo(BloodUnitStatus.RETURNED);

        when(bloodGroupRepository.findByPatient_IdAndHospital_IdAndSupersededFalse(patient.getId(), hospitalId)).thenReturn(Optional.empty());
        TransfusionRequest untyped = emergency();
        UUID untypedId = untyped.getId();
        BloodUnit aGroup = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(untyped, aGroup, false);
        EmergencyReleaseRequestDTO unknown = incompatibleRelease(aGroup);
        assertThatThrownBy(() -> service.emergencyRelease(untypedId, unknown)).hasMessageContaining("group excludes");
        assertThat(rows).isEmpty();
    }

    @Test
    @DisplayName("Rh is not widened: an A positive bag for a patient typed A negative stays refused by this action")
    void rhIsNotWidenedBeyondO() {
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit bag = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, bag, false);
        EmergencyReleaseRequestDTO release = incompatibleRelease(bag);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, release)).hasMessageContaining("group excludes");
    }

    @Test
    @DisplayName("an O positive bag under this action takes the same statement while O negative shows in stock")
    void oNegativeShowingUnderTheAction() {
        oNegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit bag = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, bag, false);
        EmergencyReleaseRequestDTO release = incompatibleRelease(bag);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, release)).hasMessageContaining("cannot be obtained in time");
        service.emergencyRelease(requestId, stated(incompatibleRelease(bag)));
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getNegativeUnobtainableStated()).isTrue());
    }

    @Test
    @DisplayName("the action needs an incompatible result on file, an emergency request, and red cells")
    void theActionIsNarrow() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit none = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO noResult = incompatibleRelease(none);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, noResult)).hasMessageContaining("no incompatible crossmatch");
        BloodUnit compatible = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.CROSSMATCHED);
        resultOnFile(request, compatible, true);
        EmergencyReleaseRequestDTO fine = incompatibleRelease(compatible);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, fine)).hasMessageContaining("no incompatible crossmatch");
    }

    @Test
    @DisplayName("the authoriser is a doctor or lab director here, never the issuer")
    void theAuthoriser() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        EmergencyReleaseRequestDTO self = incompatibleRelease(unit);
        self.setAuthoriserUserId(issuer);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, self)).hasMessageContaining("other than the person issuing");

        when(assignmentRepository.existsActiveWitness(eq(doctor), eq(hospitalId),
            eq(com.example.hms.service.support.EmergencyReleasePolicy.INCOMPATIBLE_AUTHORISER_ROLE_CODES))).thenReturn(false);
        EmergencyReleaseRequestDTO notEntitled = incompatibleRelease(unit);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, notEntitled)).hasMessageContaining("no active role");
        assertThat(rows).isEmpty();
        assertThat(com.example.hms.service.support.EmergencyReleasePolicy.INCOMPATIBLE_AUTHORISER_ROLE_CODES)
            .contains("ROLE_DOCTOR", "ROLE_LAB_DIRECTOR").doesNotContain("ROLE_LAB_TECHNICIAN", "ROLE_NURSE", "ROLE_SUPER_ADMIN");
    }

    @Test
    @DisplayName("every use sends each lab director an URGENT item, and a failed notification undoes nothing")
    void theDirectorIsTold() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        when(inBasketService.createItemInNewTransaction(any())).thenThrow(new IllegalStateException("down"));

        service.emergencyRelease(request.getId(), incompatibleRelease(unit));

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        ArgumentCaptor<CreateInBasketItemRequest> item = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasketService).createItemInNewTransaction(item.capture());
        assertThat(item.getValue().getRecipientUserId()).isEqualTo(director);
        assertThat(item.getValue().getPriority()).isEqualTo(InBasketPriority.URGENT);
        assertThat(item.getValue().getBodyKey()).isEqualTo(TransfusionServiceImpl.RELEASE_REVIEW_BODY_KEY);
        assertThat(item.getValue().getBody()).doesNotContain("Massive");
    }

    @Test
    @DisplayName("a decision for O positive sends no director item")
    void aDecisionSendsNoReview() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        service.emergencyRelease(request.getId(), decision(bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE)));
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    // ── C. Audit ────────────────────────────────────────────────────────

    @Test
    @DisplayName("the audit row names the release type by ids only, and never the reason")
    void theAuditCarriesTheType() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);

        service.emergencyRelease(request.getId(), incompatibleRelease(unit));

        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(AuditEventType.EMERGENCY_BLOOD_RELEASED);
        assertThat(row.getValue().getEventDescription()).contains("serologically incompatible")
            .contains(unit.getId().toString()).contains(request.getId().toString()).doesNotContain("Massive");
    }

    // ── D. The three gaps ───────────────────────────────────────────────

    private TransfusionAdministration ended(TransfusionRequest request, BloodUnit unit, TransfusionAdministrationStatus status, UUID nurse) {
        TransfusionAdministration administration = TransfusionAdministration.builder().request(request).bloodUnit(unit)
            .patient(patient).hospital(hospital).status(status).startedAt(LocalDateTime.now().minusHours(3))
            .administeredBy(staff(nurse)).build();
        administration.setId(UUID.randomUUID());
        when(administrationRepository.findByBloodUnit_Id(unit.getId())).thenReturn(Optional.of(administration));
        return administration;
    }

    private CrossmatchRequestDTO result(BloodUnit unit, boolean compatible) {
        return CrossmatchRequestDTO.builder().bloodUnitId(unit.getId()).compatible(compatible)
            .incompatibilityReason(compatible ? null : "Anti-K").build();
    }

    @Test
    @DisplayName("gap 1: a late incompatible result on a finished or stopped bag is recorded, tells the requester and the nurse, and moves no status")
    void lateResultOnAnEndedBag() {
        for (TransfusionAdministrationStatus status : List.of(TransfusionAdministrationStatus.COMPLETED, TransfusionAdministrationStatus.STOPPED)) {
            org.mockito.Mockito.clearInvocations(inBasketService);
            UUID requester = UUID.randomUUID();
            UUID nurse = UUID.randomUUID();
            TransfusionRequest request = emergency();
            request.setStatus(TransfusionRequestStatus.COMPLETED);
            request.setRequestedBy(staff(requester));
            BloodUnitStatus terminal = status == TransfusionAdministrationStatus.COMPLETED
                ? BloodUnitStatus.TRANSFUSED : BloodUnitStatus.DISCARDED;
            BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, terminal);
            unit.setExpiresOn(LocalDate.now().minusDays(1));
            ended(request, unit, status, nurse);

            assertThat(service.recordCrossmatch(request.getId(), result(unit, false)).getCompatible()).isFalse();

            assertThat(unit.getStatus()).as(status.name()).isEqualTo(terminal);
            assertThat(request.getStatus()).isEqualTo(TransfusionRequestStatus.COMPLETED);
            ArgumentCaptor<CreateInBasketItemRequest> items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
            verify(inBasketService, times(2)).createItemInNewTransaction(items.capture());
            assertThat(items.getAllValues()).extracting(CreateInBasketItemRequest::getRecipientUserId)
                .containsExactlyInAnyOrder(requester, nurse);
            assertThat(items.getAllValues()).allSatisfy(item -> {
                assertThat(item.getPriority()).isEqualTo(InBasketPriority.URGENT);
                assertThat(item.getBodyKey()).isEqualTo(TransfusionServiceImpl.INCOMPATIBLE_FINISHED_BODY_KEY);
            });
        }
    }

    @Test
    @DisplayName("gap 1 goes no further: a compatible result on an ended bag stays refused, a closed request with no bag stays closed")
    void lateResultOpensNothingElse() {
        TransfusionRequest request = emergency();
        request.setStatus(TransfusionRequestStatus.COMPLETED);
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.TRANSFUSED);
        ended(request, unit, TransfusionAdministrationStatus.COMPLETED, UUID.randomUUID());
        CrossmatchRequestDTO compatible = result(unit, true);
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, compatible)).isInstanceOf(BusinessException.class);

        BloodUnit notHung = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        CrossmatchRequestDTO elsewhere = result(notHung, false);
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, elsewhere)).hasMessageContaining("closed");
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    @DisplayName("a late result leaves a closed request on the screen it was decided on")
    void aClosedRequestKeepsItsScreen() {
        PatientBloodGroup repeat = typed(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        request.setStatus(TransfusionRequestStatus.COMPLETED);
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.TRANSFUSED);
        ended(request, unit, TransfusionAdministrationStatus.COMPLETED, UUID.randomUUID());

        service.recordCrossmatch(request.getId(), result(unit, false));

        assertThat(request.getBloodGroup()).isNotSameAs(repeat).isNull();
    }

    @Test
    @DisplayName("gap 2: a compatible result cannot replace an incompatible one on a running or finished bag")
    void aCompatibleResultCannotEraseIt() {
        for (TransfusionAdministrationStatus status : List.of(TransfusionAdministrationStatus.IN_PROGRESS, TransfusionAdministrationStatus.COMPLETED)) {
            typed(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
            TransfusionRequest request = emergency();
            UUID requestId = request.getId();
            BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE,
                status == TransfusionAdministrationStatus.COMPLETED ? BloodUnitStatus.TRANSFUSED : BloodUnitStatus.ISSUED);
            ended(request, unit, status, UUID.randomUUID());
            TransfusionCrossmatch earlier = resultOnFile(request, unit, false);
            CrossmatchRequestDTO overwrite = result(unit, true);

            assertThatThrownBy(() -> service.recordCrossmatch(requestId, overwrite))
                .isInstanceOf(FieldBusinessException.class).hasMessageContaining("result stands");

            assertThat(earlier.getCompatible()).isFalse();
            assertThat(earlier.getIncompatibilityReason()).isEqualTo("Anti-K");
        }
        verify(crossmatchRepository, never()).save(any());
    }

    @Test
    @DisplayName("gap 2: the same goes for a bag out on an incompatible release, and a repeat incompatible rewrites nothing")
    void theResultIsFixedOnceReleasedKnowingIt() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.ISSUED);
        unit.setRequest(request);
        TransfusionCrossmatch earlier = resultOnFile(request, unit, false);
        when(releaseRepository.existsByRequest_IdAndBloodUnit_IdAndReleaseType(requestId, unit.getId(),
            EmergencyReleaseType.SEROLOGICALLY_INCOMPATIBLE)).thenReturn(true);
        CrossmatchRequestDTO overwrite = result(unit, true);
        assertThatThrownBy(() -> service.recordCrossmatch(requestId, overwrite)).hasMessageContaining("result stands");

        CrossmatchRequestDTO repeat = CrossmatchRequestDTO.builder().bloodUnitId(unit.getId()).compatible(false)
            .incompatibilityReason("Another reason").build();
        assertThat(service.recordCrossmatch(requestId, repeat).getIncompatibilityReason()).isEqualTo("Anti-K");

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(earlier.getIncompatibilityReason()).isEqualTo("Anti-K");
        verify(crossmatchRepository, never()).save(any());
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    @Test
    @DisplayName("the laboratory may still repeat a test on a bag that was neither hung nor released knowing the result")
    void aRepeatBeforeTheBagLeavesStillWorks() {
        typed(AboGroup.O, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest request = request(TransfusionUrgency.ROUTINE, BloodProductType.PACKED_RED_CELLS);
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        TransfusionCrossmatch earlier = resultOnFile(request, unit, false);

        service.recordCrossmatch(request.getId(), result(unit, true));

        assertThat(earlier.getCompatible()).isTrue();
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.CROSSMATCHED);
    }

    @Test
    @DisplayName("gap 3: a request with no requester tells the lab directors, whether or not the bag is hanging")
    void noRequesterTellsTheDirector() {
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.ISSUED);
        unit.setRequest(request);

        service.recordCrossmatch(request.getId(), result(unit, false));

        ArgumentCaptor<CreateInBasketItemRequest> item = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasketService, times(2)).createItemInNewTransaction(item.capture());
        // The result notice, and (QA D4178 review) the task to bring the bag back.
        assertThat(item.getAllValues()).allSatisfy(filed -> assertThat(filed.getRecipientUserId()).isEqualTo(director));
        assertThat(item.getAllValues()).extracting(CreateInBasketItemRequest::getBodyKey).containsExactlyInAnyOrder(
            TransfusionServiceImpl.INCOMPATIBLE_ISSUED_BODY_KEY, TransfusionServiceImpl.RECOVER_INCOMPATIBLE_BODY_KEY);
        // QA D4178 review: out until the laboratory records its return.
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    // ── What the form is told ───────────────────────────────────────────

    @Test
    @DisplayName("the options keep O positive offered, list the O negative showing, and say which bags need what")
    void optionsAgreeWithTheRules() {
        TransfusionRequest request = emergency();
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        BloodUnit positive = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        BloodUnit aGroup = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        BloodUnit plasma = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE, BloodProductType.FRESH_FROZEN_PLASMA);
        when(unitRepository.findAssignable(eq(hospitalId), any())).thenReturn(List.of(negative, positive, aGroup, plasma));

        oNegativeInStock();
        EmergencyReleaseOptionsDTO first = service.emergencyReleaseOptions(request.getId());
        assertThat(first.getNegativeStock()).extracting(EmergencyReleaseOptionsDTO.Unit::getUnitNumber).containsExactly("ONEG-SHOWN");
        assertThat(first.getUnits()).extracting(EmergencyReleaseOptionsDTO.Unit::getId).containsExactly(negative.getId(), positive.getId());
        assertThat(first.getUnits()).extracting(EmergencyReleaseOptionsDTO.Unit::isStatementRequired).containsExactly(false, true);

        noONegativeInStock();
        EmergencyReleaseOptionsDTO none = service.emergencyReleaseOptions(request.getId());
        assertThat(none.getNegativeStock()).isEmpty();
        assertThat(none.getUnits()).extracting(EmergencyReleaseOptionsDTO.Unit::isStatementRequired).containsExactly(false, false);
        assertThat(none.getUnits()).extracting(EmergencyReleaseOptionsDTO.Unit::isDecisionRequired).containsExactly(false, true);
    }

    @Test
    @DisplayName("the options list the incompatible bags and mark the one the group excludes, and never offer the issuer as authoriser")
    void optionsForTheIncompatibleAction() {
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        TransfusionRequest request = emergency();
        BloodUnit same = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        BloodUnit excluded = bag(AboGroup.B, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        List<TransfusionCrossmatch> results = List.of(resultOnFile(request, same, false), resultOnFile(request, excluded, false));
        when(crossmatchRepository.findByRequest_IdOrderByPerformedAtDesc(request.getId())).thenReturn(results);
        when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(eq(hospitalId), anySet()))
            .thenReturn(List.of(user(doctor), user(issuer), user(doctor)));

        EmergencyReleaseOptionsDTO options = service.emergencyReleaseOptions(request.getId());

        assertThat(options.isAntibodyWarning()).isTrue();
        assertThat(options.getIncompatibleUnits()).extracting(EmergencyReleaseOptionsDTO.IncompatibleUnit::isReleasable).containsExactly(true, false);
        assertThat(options.getAuthorisers()).extracting(com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO::userId).containsExactly(doctor);
        assertThat(options.getDeciders()).extracting(com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO::userId)
            .containsExactlyInAnyOrder(doctor, issuer);
    }

    // ── V380: the O positive authority rule at the release paths ────────

    @Test
    @DisplayName("V380 row 1: the plain issue of O positive to an adult man writes his decision row, and why O negative stayed")
    void thePlainIssueKeepsItsDecision() {
        adultMale();
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(request.getId(), unit.getId());
        assertThat(positive.decisions).singleElement().satisfies(decision -> {
            assertThat(decision.getRelease()).isSameAs(rows.get(0));
            assertThat(decision.getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.LOW_RISK);
            assertThat(decision.getDecisionBasis()).isEqualTo(com.example.hms.enums.OPositiveDecisionBasis.PROTOCOL);
            assertThat(decision.getDecidedByUserId()).isEqualTo(issuer);
            assertThat(decision.getNegativeStatus()).isEqualTo(com.example.hms.enums.ONegativeStatus.OUT_OF_STOCK);
        });

        oNegativeInStock();
        TransfusionRequest second = emergency();
        BloodUnit other = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(second.getId(), other.getId());
        assertThat(positive.last().getNegativeStatus()).isEqualTo(com.example.hms.enums.ONegativeStatus.PROTOCOL_FIRST_LINE);

        // O negative is not this rule's: its release writes no decision row.
        TransfusionRequest third = emergency();
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(third.getId(), negative.getId());
        assertThat(negative.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(positive.decisions).hasSize(2);
    }

    @Test
    @DisplayName("V380 row 2 (the QA finding): the issuing scientist cannot take the O positive decision for a woman of 30")
    void theIssuerDoesNotDecideForAWomanOfChildbearingAge() {
        noONegativeInStock();
        TransfusionRequest request = emergency();
        UUID requestId = request.getId();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO byTheIssuer = decision(unit);
        byTheIssuer.setAuthoriserUserId(issuer);
        assertThatThrownBy(() -> service.emergencyRelease(requestId, byTheIssuer))
            .isInstanceOf(FieldBusinessException.class).hasMessageContaining("not the person issuing");
        assertThat(rows).isEmpty();
        assertThat(positive.decisions).isEmpty();

        service.emergencyRelease(requestId, decision(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(positive.decisions).singleElement().satisfies(decision -> {
            assertThat(decision.getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.HIGH_RISK);
            assertThat(decision.getDecisionBasis()).isEqualTo(com.example.hms.enums.OPositiveDecisionBasis.PHYSICIAN_ORDER);
            assertThat(decision.getDecidedByUserId()).isEqualTo(doctor);
            assertThat(decision.isVerbalOrder()).isTrue();
            assertThat(decision.getCountersignDueAt()).isNotNull();
            assertThat(decision.isRhdExposure()).isTrue();
            assertThat(decision.getNegativeStatus()).isEqualTo(com.example.hms.enums.ONegativeStatus.OUT_OF_STOCK);
        });
    }

    @Test
    @DisplayName("V380 NEVER BLOCKS: with no physician reachable the issuer alone releases the bag in one submit, and the row says so")
    void noPhysicianReachableStillReleases() {
        oNegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        EmergencyReleaseRequestDTO alone = stated(EmergencyReleaseRequestDTO.builder().bloodUnitId(unit.getId())
            .releaseType(EmergencyReleaseType.O_POSITIVE_DECISION).reason("O negative unobtainable, haemorrhage")
            .physicianUnreachable(Boolean.TRUE).build());

        service.emergencyRelease(request.getId(), alone);

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getReleaseType()).isEqualTo(EmergencyReleaseType.O_POSITIVE_DECISION);
            // Nobody authorised it yet: the technician is its issuer, never its authoriser.
            assertThat(row.getAuthoriser()).isNull();
            assertThat(row.getIssuedBy().getId()).isEqualTo(issuer);
        });
        assertThat(positive.decisions).singleElement().satisfies(decision -> {
            assertThat(decision.getDecisionBasis()).isEqualTo(com.example.hms.enums.OPositiveDecisionBasis.AUTHORITY_PENDING);
            assertThat(decision.getDecidedByUserId()).isNull();
            assertThat(decision.getCountersignDueAt()).isNotNull();
            assertThat(decision.getNegativeStatus()).isEqualTo(com.example.hms.enums.ONegativeStatus.STATED_UNOBTAINABLE);
        });
        ArgumentCaptor<CreateInBasketItemRequest> items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(positive.inBasket, org.mockito.Mockito.atLeastOnce()).createItem(items.capture());
        assertThat(items.getAllValues()).anySatisfy(item -> {
            assertThat(item.getRecipientUserId()).isEqualTo(director);
            assertThat(item.getPriority()).isEqualTo(InBasketPriority.URGENT);
        });
    }

    @Test
    @DisplayName("V380 row 3: a known antibody is never the plain issue, whoever the patient")
    void aKnownAntibodyIsNeverThePlainIssue() {
        adultMale();
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.POSITIVE);
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");
        EmergencyReleaseRequestDTO byTheIssuer = decision(unit);
        byTheIssuer.setAuthoriserUserId(issuer);
        UUID requestId = request.getId();
        assertThatThrownBy(() -> service.emergencyRelease(requestId, byTheIssuer)).hasMessageContaining("not the person issuing");

        service.emergencyRelease(requestId, decision(unit));
        assertThat(positive.last().getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.KNOWN_ANTIBODY);
        assertThat(positive.last().getReviewPriority()).isEqualTo(com.example.hms.enums.OPositiveReviewPriority.IMMEDIATE);
    }

    @Test
    @DisplayName("V380 row 4: with no protocol at the hospital an adult man is handled as high risk, and still gets his blood")
    void noProtocolIsTheHighRiskRow() {
        positive.noProtocol();
        adultMale();
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        refused(request, unit, "documented emergency decision");
        assertThat(service.emergencyReleaseOptions(request.getId()).getPositiveRule()).satisfies(rule -> {
            assertThat(rule.isProtocolActive()).isFalse();
            assertThat(rule.getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.HIGH_RISK);
            assertThat(rule.getTierReason()).isEqualTo(com.example.hms.enums.OPositiveTierReason.NO_ACTIVE_PROTOCOL);
            assertThat(rule.isIssuerMayDecide()).isFalse();
        });

        service.emergencyRelease(request.getId(), decision(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(positive.last().getTierReason()).isEqualTo(com.example.hms.enums.OPositiveTierReason.NO_ACTIVE_PROTOCOL);

        // O negative never needed the protocol.
        TransfusionRequest other = emergency();
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(other.getId(), negative.getId());
        assertThat(negative.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
    }

    @Test
    @DisplayName("V380: an O positive bag released despite an incompatible crossmatch is an O positive release too")
    void theIncompatibleReleaseOfOPositiveIsDecidedToo() {
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        service.emergencyRelease(request.getId(), incompatibleRelease(unit));
        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(positive.decisions).singleElement().satisfies(decision -> {
            assertThat(decision.getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.HIGH_RISK);
            assertThat(decision.getDecidedByUserId()).isEqualTo(doctor);
            assertThat(decision.getPatientRh()).isEqualTo("NEGATIVE");
        });

        // A bag of another group released on the same action is no O positive release.
        typed(AboGroup.A, RhFactor.POSITIVE, AntibodyScreenResult.NEGATIVE);
        TransfusionRequest second = emergency();
        BloodUnit aPositive = bag(AboGroup.A, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(second, aPositive, false);
        service.emergencyRelease(second.getId(), incompatibleRelease(aPositive));
        assertThat(positive.decisions).hasSize(1);
    }

    @Test
    @DisplayName("V380: the protocol is set for the acting hospital and read back")
    void theProtocolIsSetAndReadBack() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        positive.noProtocol();
        com.example.hms.payload.dto.transfusion.OPositiveProtocolDTO saved = service.setPositiveProtocol(
            new com.example.hms.payload.dto.transfusion.OPositiveProtocolDTO(null, true, 45, true, 12));
        assertThat(saved).isEqualTo(new com.example.hms.payload.dto.transfusion.OPositiveProtocolDTO(hospitalId, true, 45, true, 12));
        ArgumentCaptor<com.example.hms.model.OPositiveReleaseProtocol> row =
            ArgumentCaptor.forClass(com.example.hms.model.OPositiveReleaseProtocol.class);
        verify(positive.protocolRepository).save(row.capture());
        assertThat(row.getValue().getHospital()).isSameAs(hospital);
        assertThat(row.getValue().getFemaleAgeCutoff()).isEqualTo(45);

        positive.protocol(true, 45, true, 12);
        assertThat(service.getPositiveProtocol())
            .isEqualTo(new com.example.hms.payload.dto.transfusion.OPositiveProtocolDTO(hospitalId, true, 45, true, 12));
    }

    @Test
    @DisplayName("V380 row 3: an incompatible O positive release authorised by the laboratory director keeps the director on the release row, and no physician on the decision")
    void theIncompatibleReleaseKeepsItsOwnAuthoriser() {
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.POSITIVE);
        noONegativeInStock();
        when(assignmentRepository.existsActiveWitness(eq(director), eq(hospitalId),
            eq(com.example.hms.service.support.OPositiveReleaseAuthority.PHYSICIAN_ROLE_CODES))).thenReturn(false);
        when(assignmentRepository.existsActiveWitness(eq(issuer), eq(hospitalId),
            eq(com.example.hms.service.support.OPositiveReleaseAuthority.BIOLOGIST_ROLE_CODES))).thenReturn(false);
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        EmergencyReleaseRequestDTO byTheDirector = incompatibleRelease(unit);
        byTheDirector.setAuthoriserUserId(director);

        service.emergencyRelease(request.getId(), byTheDirector);

        assertThat(unit.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getAuthoriser().getId()).isEqualTo(director));
        assertThat(positive.decisions).singleElement().satisfies(decision -> {
            assertThat(decision.getRiskTier()).isEqualTo(com.example.hms.enums.OPositiveRiskTier.KNOWN_ANTIBODY);
            assertThat(decision.getDecisionBasis()).isEqualTo(com.example.hms.enums.OPositiveDecisionBasis.AUTHORITY_PENDING);
            assertThat(decision.getDecidedByUserId()).isNull();
            assertThat(decision.getBiologistUserId()).isEqualTo(director);
        });
    }

    @Test
    @DisplayName("V380: an O negative release reads nothing of the O positive rule: neither the protocol nor a decision row")
    void anONegativeReleaseReadsNothingOfTheRule() {
        TransfusionRequest request = emergency();
        BloodUnit negative = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        org.mockito.Mockito.clearInvocations(positive.protocolRepository);

        service.issueUnit(request.getId(), negative.getId());

        assertThat(negative.getStatus()).isEqualTo(BloodUnitStatus.ISSUED);
        verify(positive.protocolRepository, never()).findByHospital_Id(any());
        verify(positive.decisionRepository, never()).save(any());
        assertThat(positive.decisions).isEmpty();
    }

    @Test
    @DisplayName("pr1346: an incompatible O positive release keeps its authoriser on the release row and the ordering physician on the decision")
    void theIncompatibleFormNamesBothPeople() {
        typed(AboGroup.A, RhFactor.NEGATIVE, AntibodyScreenResult.NEGATIVE);
        noONegativeInStock();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.RETURNED);
        resultOnFile(request, unit, false);
        EmergencyReleaseRequestDTO release = incompatibleRelease(unit);
        release.setAuthoriserUserId(director);
        release.setOrderingPhysicianUserId(doctor);

        service.emergencyRelease(request.getId(), release);

        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getAuthoriser().getId()).isEqualTo(director));
        assertThat(positive.decisions).singleElement()
            .satisfies(decision -> assertThat(decision.getDecidedByUserId()).isEqualTo(doctor));
    }

    @Test
    @DisplayName("QA D4178 review: an incompatible result on an issued O positive bag never hung leaves it out, its release open")
    void d4178_anIncompatibleResultDoesNotBringAnIssuedBagBack() {
        adultMale();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(request.getId(), unit.getId());
        when(positive.decisionRepository.findOpenIdsForUnit(unit.getId())).thenReturn(List.of(positive.last().getId()));

        service.recordCrossmatch(request.getId(), com.example.hms.payload.dto.transfusion.CrossmatchRequestDTO.builder()
            .bloodUnitId(unit.getId()).compatible(Boolean.FALSE).incompatibilityReason("Anti-K").build());

        assertThat(unit.getStatus()).as("still on the ward").isEqualTo(BloodUnitStatus.ISSUED);
        assertThat(unit.isAssignable()).isFalse();
        verify(positive.decisionRepository, org.mockito.Mockito.never()).markNotGiven(any(), any(), any());
    }

    @Test
    @DisplayName("pr1346: hanging the bag writes « given » on its release; a bag the laboratory records as back and destroyed closes it")
    void whatBecomesOfTheBagIsWrittenOnItsRelease() {
        adultMale();
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        service.issueUnit(request.getId(), unit.getId());
        hang(request, unit);
        verify(positive.decisionRepository).markAdministered(eq(unit.getId()), eq(request.getId()), any());

        BloodUnit unused = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);
        TransfusionRequest second = emergency();
        service.issueUnit(second.getId(), unused.getId());
        when(positive.decisionRepository.findOpenIdsForUnit(unused.getId())).thenReturn(List.of(positive.last().getId()));
        // QA D4178: a bag that is out is not written off from the stock list; the laboratory records that it
        // came back and was destroyed, and that is what closes its release.
        UUID unusedId = unused.getId();
        when(unitRepository.findRequestIdForReturn(unusedId)).thenReturn(Optional.of(second.getId()));
        assertThatThrownBy(() -> service.discardUnit(unusedId, "Broken seal"))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(positive.decisionRepository, org.mockito.Mockito.never()).markNotGiven(any(), any(), any());
        service.recordUnitReturn(unusedId, com.example.hms.payload.dto.transfusion.BloodUnitReturnRequestDTO.builder()
            .outcome(com.example.hms.enums.BloodUnitReturnOutcome.UNFIT_DESTROYED).note("Broken seal").build());
        verify(positive.decisionRepository).markNotGiven(eq(List.of(positive.last().getId())),
            eq(com.example.hms.enums.OPositiveBagDisposition.RETURNED_UNUSED), any());
        verify(positive.inBasket).removeOpenItemsForReference(positive.last().getId(), "TRANSFUSION_RHD_EXPOSURE_FOLLOW_UP");
    }

    @Test
    @DisplayName("pr1346: the O negative stock is read once per submit; what is recorded is what that one read said")
    void theStockIsReadOncePerSubmit() {
        adultMale();
        BloodUnit arrived = bag(AboGroup.O, RhFactor.NEGATIVE, BloodUnitStatus.AVAILABLE);
        // A bag received a moment later answers any second read: there must be none.
        when(unitRepository.findStockForPatient(hospitalId, patient.getId(), BloodProductType.PACKED_RED_CELLS, AboGroup.O, RhFactor.NEGATIVE,
            LocalDate.now())).thenReturn(List.of()).thenReturn(List.of(arrived));
        TransfusionRequest request = emergency();
        BloodUnit unit = bag(AboGroup.O, RhFactor.POSITIVE, BloodUnitStatus.AVAILABLE);

        service.emergencyRelease(request.getId(), EmergencyReleaseRequestDTO.builder().bloodUnitId(unit.getId())
            .releaseType(EmergencyReleaseType.O_POSITIVE_DECISION).reason("Haemorrhage, nothing else in time").build());

        verify(unitRepository, org.mockito.Mockito.times(1)).findStockForPatient(any(), any(), any(), any(), any(), any());
        assertThat(positive.last().getNegativeStatus()).as("not « kept by the protocol » on a later read")
            .isEqualTo(com.example.hms.enums.ONegativeStatus.OUT_OF_STOCK);
    }
}
