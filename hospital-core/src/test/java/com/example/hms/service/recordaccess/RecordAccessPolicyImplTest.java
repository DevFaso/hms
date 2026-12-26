package com.example.hms.service.recordaccess;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.RecordAccessDenialReason;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.enums.RecordAccessPosture;
import com.example.hms.enums.TenantIsolationMode;
import com.example.hms.enums.TreatmentRelationshipKind;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.example.hms.model.BreakGlassSession;

/**
 * The gates, in the order they close. Each test opens every earlier gate and
 * shuts one, so the reason names exactly the rule under test.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RecordAccessPolicyImpl")
class RecordAccessPolicyImplTest {

    @Mock private HospitalRepository hospitalRepository;
    @Mock private PatientRecordSharingOptOutRepository optOutRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private TreatmentRelationshipResolver resolver;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    @Mock private BreakGlassGate breakGlassGate;
    @Mock private com.example.hms.repository.PatientRepository patientRepository;

    @InjectMocks private RecordAccessPolicyImpl policy;

    private final UUID actor = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private Hospital hospital;

    @BeforeEach
    void openEveryGate() {
        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setIsolationMode(TenantIsolationMode.ROW_LEVEL);
        hospital.setRecordAccessPosture(RecordAccessPosture.TREATMENT_PRESUMED);
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(false);
        Staff staff = new Staff();
        staff.setActive(true);
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.of(staff));
        when(resolver.resolve(patient, hospitalId, actor)).thenReturn(Optional.of(new TreatmentRelationship(
            TreatmentRelationshipKind.OPEN_ENCOUNTER, UUID.randomUUID(), hospitalId, patient, null, null, true)));
    }

    @AfterEach
    void noRequestBound() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** A second hospital that registers the patient too, and lets its records be read on the presumption. */
    private Hospital otherHospital() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        other.setIsolationMode(TenantIsolationMode.ROW_LEVEL);
        other.setRecordAccessPosture(RecordAccessPosture.TREATMENT_PRESUMED);
        return other;
    }

    @Test
    @DisplayName("many patients at once: the plain ones are answered without a query each, as one at a time")
    void manyPatientsAtOnce() {
        Hospital other = otherHospital();
        Hospital consentOnly = otherHospital();
        consentOnly.setRecordAccessPosture(RecordAccessPosture.EXPLICIT_CONSENT);
        UUID second = UUID.randomUUID();
        when(registrationRepository.findHospitalsOfPatientsRegisteredAt(hospitalId))
            .thenReturn(java.util.List.of(hospital, other, consentOnly));

        java.util.Map<UUID, Set<UUID>> readable = policy.registrationHospitalIdsByPatient(actor, java.util.Map.of(
            patient, Set.of(hospitalId, other.getId()),
            second, Set.of(hospitalId, consentOnly.getId())), hospitalId);

        assertThat(readable.get(patient)).containsExactlyInAnyOrder(hospitalId, other.getId());
        assertThat(readable.get(second)).containsExactly(hospitalId);
        // Asked once for the list, never once per patient; the reader's staff record is not asked for.
        verify(staffRepository, never()).findByUserIdAndHospitalId(any(), any());
        verify(optOutRepository, never()).existsByPatient_IdAndRevokedAtIsNull(any());
        verify(registrationRepository, never()).findByPatientId(any());
        verify(registrationRepository, never()).findByPatientIdAndHospitalId(any(), any());
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("many patients at once: an opt-out, a restricted chart and a patient not registered here are decided alone")
    void manyPatientsAtOnce_theSpecialOnesGoThroughEveryGate() {
        Hospital other = otherHospital();
        UUID optedOut = UUID.randomUUID();
        UUID restricted = UUID.randomUUID();
        UUID notRegisteredHere = UUID.randomUUID();
        when(registrationRepository.findHospitalsOfPatientsRegisteredAt(hospitalId))
            .thenReturn(java.util.List.of(hospital, other));
        when(optOutRepository.findOptedOutPatientIdsRegisteredAt(hospitalId)).thenReturn(java.util.List.of(optedOut));
        when(registrationRepository.findChartRestrictedPatientIdsRegisteredAt(hospitalId))
            .thenReturn(java.util.List.of(restricted));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(optedOut)).thenReturn(true);
        PatientHospitalRegistration here = new PatientHospitalRegistration();
        here.setId(UUID.randomUUID());
        when(registrationRepository.findByPatientIdAndHospitalId(restricted, hospitalId)).thenReturn(Optional.of(here));
        com.example.hms.model.Patient restrictedPatient = new com.example.hms.model.Patient();
        restrictedPatient.setChartRestricted(true);
        when(patientRepository.findByIdUnscoped(restricted)).thenReturn(Optional.of(restrictedPatient));
        when(breakGlassGate.liveSession(any(), any(), any())).thenReturn(Optional.empty());
        when(resolver.resolve(notRegisteredHere, hospitalId, actor)).thenReturn(Optional.empty());

        java.util.Map<UUID, Set<UUID>> readable = policy.registrationHospitalIdsByPatient(actor, java.util.Map.of(
            optedOut, Set.of(hospitalId, other.getId()),
            restricted, Set.of(hospitalId, other.getId()),
            notRegisteredHere, Set.of(other.getId())), hospitalId);

        assertThat(readable.get(optedOut)).containsExactly(hospitalId);
        assertThat(readable.get(restricted)).containsExactly(hospitalId);
        assertThat(readable.get(notRegisteredHere)).containsExactly(hospitalId);
        for (UUID alone : java.util.List.of(optedOut, restricted, notRegisteredHere)) {
            assertThat(readable.get(alone)).as("the same answer as one patient at a time")
                .isEqualTo(policy.readableHospitalIds(actor, alone, hospitalId));
        }
    }

    @Test
    @DisplayName("many patients at once: a reader with no staff record here (an administrator, a super-admin) is answered the same")
    void manyPatientsAtOnce_noStaffRecordIsAskedFor() {
        Hospital other = otherHospital();
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.empty());
        when(registrationRepository.findHospitalsOfPatientsRegisteredAt(hospitalId))
            .thenReturn(java.util.List.of(hospital, other));

        assertThat(policy.registrationHospitalIdsByPatient(actor,
            java.util.Map.of(patient, Set.of(hospitalId, other.getId())), hospitalId).get(patient))
            .containsExactlyInAnyOrder(hospitalId, other.getId());
        // The one-patient rule, which opens a chart, still asks for it.
        assertThat(policy.readableHospitalIds(actor, patient, hospitalId)).containsExactly(hospitalId);
    }

    @Test
    @DisplayName("many patients at once: a gate shut for the hospital gives every patient the one-patient answer")
    void manyPatientsAtOnce_aSharedGateShut() {
        UUID elsewhere = UUID.randomUUID();
        java.util.Map<UUID, Set<UUID>> registeredAt = java.util.Map.of(patient, Set.of(hospitalId, elsewhere));

        hospital.setRecordAccessPosture(RecordAccessPosture.EXPLICIT_CONSENT);
        assertThat(policy.registrationHospitalIdsByPatient(actor, registeredAt, hospitalId).get(patient))
            .containsExactly(hospitalId);

        hospital.setFacilityType(FacilityType.PHARMACY);
        assertThat(policy.registrationHospitalIdsByPatient(actor, registeredAt, hospitalId).get(patient)).isEmpty();
        assertThat(policy.registrationHospitalIdsByPatient(actor, registeredAt, null).get(patient)).isEmpty();
        assertThat(policy.registrationHospitalIdsByPatient(actor, java.util.Map.of(), hospitalId)).isEmpty();
        verify(registrationRepository, never()).findHospitalsOfPatientsRegisteredAt(any());
    }

    @Test
    @DisplayName("every gate open → PERMITTED with the carrier attached")
    void permitted() {
        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isTrue();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PERMITTED);
        assertThat(d.relationship().kind()).isEqualTo(TreatmentRelationshipKind.OPEN_ENCOUNTER);
        assertThat(d.posture()).isEqualTo(RecordAccessPosture.TREATMENT_PRESUMED);
    }

    @Test
    @DisplayName("a provider facility → PROVIDER_FACILITY first: with a staff row, a planted registration and a live break-glass session")
    void providerFacilityIsRefusedFirst() {
        hospital.setFacilityType(FacilityType.PHARMACY);
        PatientHospitalRegistration planted = new PatientHospitalRegistration();
        planted.setId(UUID.randomUUID());
        when(registrationRepository.findByPatientIdAndHospitalId(patient, hospitalId)).thenReturn(Optional.of(planted));
        BreakGlassSession session = new BreakGlassSession();
        session.setId(UUID.randomUUID());
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isFalse();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PROVIDER_FACILITY);
        verify(optOutRepository, never()).existsByPatient_IdAndRevokedAtIsNull(any());
        verify(staffRepository, never()).findByUserIdAndHospitalId(any(), any());
        verify(registrationRepository, never()).findByPatientIdAndHospitalId(any(), any());
        verify(resolver, never()).resolve(any(), any(), any());
        verify(breakGlassGate, never()).liveSession(any(), any(), any());
    }

    @Test
    @DisplayName("a laboratory is refused the same way, and its readable set is empty, its own id included")
    void laboratoryReadsNothing() {
        hospital.setFacilityType(FacilityType.LABORATORY);

        assertThat(policy.decide(actor, patient, hospitalId).reason())
            .isEqualTo(RecordAccessDenialReason.PROVIDER_FACILITY);
        assertThat(policy.readableHospitalIds(actor, patient, hospitalId)).isEmpty();
        assertThat(policy.readableHospitalIds(actor, null, hospitalId)).isEmpty();
        verify(registrationRepository, never()).findByPatientId(any());
    }

    @Test
    @DisplayName("with the actor's own context, the readable set reads the acting facility's type from it: no hospital query")
    void readableSetReadsTheContext() {
        UUID laboratoryId = UUID.randomUUID();
        try {
            HospitalContextHolder.setContext(
                HospitalContext.builder()
                    .principalUserId(actor)
                    .providerFacilityTypes(Set.of(FacilityType.LABORATORY))
                    .hospitalFacilityTypes(Map.of(laboratoryId, FacilityType.LABORATORY))
                    .build());
            assertThat(policy.readableHospitalIds(actor, null, laboratoryId)).isEmpty();

            HospitalContextHolder.setContext(
                HospitalContext.builder()
                    .principalUserId(actor)
                    .assignedRoles(Set.of("ROLE_DOCTOR"))
                    .permittedHospitalIds(Set.of(hospitalId))
                    .hospitalFacilityTypes(Map.of(hospitalId, FacilityType.HOSPITAL))
                    .build());
            assertThat(policy.readableHospitalIds(actor, null, hospitalId)).containsExactly(hospitalId);

            verify(hospitalRepository, never()).findById(any());
        } finally {
            HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("a confined caller (a lab worker who is also a patient) acting at a CLINICAL hospital is not acting at a provider")
    void confinementDoesNotDecideTheActingFacility() {
        UUID laboratoryId = UUID.randomUUID();
        try {
            HospitalContextHolder.setContext(HospitalContext.builder()
                .principalUserId(actor)
                .assignedRoles(Set.of("ROLE_LAB_SCIENTIST", "ROLE_PATIENT"))
                .providerFacilityTypes(Set.of(FacilityType.LABORATORY))
                .permittedHospitalIds(Set.of(laboratoryId, hospitalId))
                .hospitalFacilityTypes(Map.of(laboratoryId, FacilityType.LABORATORY, hospitalId, FacilityType.HOSPITAL))
                .build());

            assertThat(policy.readableHospitalIds(actor, null, hospitalId)).containsExactly(hospitalId);
            assertThat(policy.readableHospitalIds(actor, patient, laboratoryId)).isEmpty();
            verify(hospitalRepository, never()).findById(any());
        } finally {
            HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("another actor's context vouches for nothing: the acting facility is looked up")
    void anotherActorsContextIsNotTrusted() {
        UUID pharmacyId = UUID.randomUUID();
        Hospital pharmacy = new Hospital();
        pharmacy.setId(pharmacyId);
        pharmacy.setFacilityType(FacilityType.PHARMACY);
        when(hospitalRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        try {
            // The ambient context says HOSPITAL for that id, but it is someone else's.
            HospitalContextHolder.setContext(HospitalContext.builder()
                .principalUserId(UUID.randomUUID())
                .hospitalFacilityTypes(Map.of(pharmacyId, FacilityType.HOSPITAL))
                .build());
            assertThat(policy.readableHospitalIds(actor, patient, pharmacyId)).isEmpty();
            verify(hospitalRepository).findById(pharmacyId);
        } finally {
            HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("an unconfined context does not vouch for a facility it does not carry: the acting facility itself decides")
    void theActingFacilityItselfDecides() {
        UUID pharmacyId = UUID.randomUUID();
        Hospital pharmacy = new Hospital();
        pharmacy.setId(pharmacyId);
        pharmacy.setFacilityType(FacilityType.PHARMACY);
        when(hospitalRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        try {
            // A context built by a worker, acting at a pharmacy: no provider
            // types, no facility types of its own.
            HospitalContextHolder.setContext(HospitalContext.builder()
                .activeHospitalId(pharmacyId)
                .assignedRoles(Set.of("ROLE_DOCTOR"))
                .build());
            assertThat(policy.readableHospitalIds(actor, patient, pharmacyId)).isEmpty();

            // A hospital doctor (unconfined) passing a provider's id.
            HospitalContextHolder.setContext(HospitalContext.builder()
                .principalUserId(actor)
                .assignedRoles(Set.of("ROLE_DOCTOR"))
                .permittedHospitalIds(Set.of(hospitalId))
                .hospitalFacilityTypes(Map.of(hospitalId, FacilityType.HOSPITAL))
                .build());
            assertThat(policy.readableHospitalIds(actor, patient, pharmacyId)).isEmpty();
            verify(hospitalRepository, times(2)).findById(pharmacyId);
            verify(registrationRepository, never()).findByPatientId(any());
        } finally {
            HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("a hospital keeps its own id in the readable set, with or without a patient")
    void hospitalReadsItself() {
        assertThat(policy.readableHospitalIds(actor, null, hospitalId)).containsExactly(hospitalId);
    }

    @Test
    @DisplayName("unknown hospital → HOSPITAL_UNKNOWN, and nothing else is consulted")
    void hospitalUnknown() {
        UUID other = UUID.randomUUID();
        when(hospitalRepository.findById(other)).thenReturn(Optional.empty());

        RecordAccessDecision d = policy.decide(actor, patient, other);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.HOSPITAL_UNKNOWN);
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("a SCHEMA-isolated tenant can never be read across, whatever its posture says")
    void schemaIsolated() {
        hospital.setIsolationMode(TenantIsolationMode.SCHEMA);

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isFalse();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.SCHEMA_ISOLATED_TENANT);
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("EXPLICIT_CONSENT posture refuses the treatment presumption — the legal escape hatch")
    void explicitConsentPosture() {
        hospital.setRecordAccessPosture(RecordAccessPosture.EXPLICIT_CONSENT);

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.HOSPITAL_REQUIRES_CONSENT);
        assertThat(d.posture()).isEqualTo(RecordAccessPosture.EXPLICIT_CONSENT);
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("an opted-out patient is refused BEFORE the relationship is looked up, so the refusal discloses nothing")
    void optedOutBeforeRelationship() {
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PATIENT_OPTED_OUT);
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("D410: a live break-the-glass session overrides the opt-out, as the patient portal promises")
    void breakGlassOverridesOptOut() {
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);
        BreakGlassSession session = new BreakGlassSession();
        session.setId(UUID.randomUUID());
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isTrue();
        assertThat(d.relationship().kind()).isEqualTo(TreatmentRelationshipKind.BREAK_GLASS);
        assertThat(d.relationship().carrierId()).isEqualTo(session.getId());
    }

    @Test
    @DisplayName("D410: without a session the opt-out still refuses, even with a treatment relationship")
    void optOutWithoutSessionStillRefuses() {
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.empty());

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PATIENT_OPTED_OUT);
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("D410: a non-staff actor with a session is still refused on the opt-out")
    void optOutNonStaffIgnoresSession() {
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.empty());
        BreakGlassSession session = new BreakGlassSession();
        session.setId(UUID.randomUUID());
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PATIENT_OPTED_OUT);
    }

    @Test
    @DisplayName("no active staff record at the acting hospital → NOT_STAFF_AT_HOSPITAL")
    void notStaffHere() {
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.empty());

        assertThat(policy.decide(actor, patient, hospitalId).reason())
            .isEqualTo(RecordAccessDenialReason.NOT_STAFF_AT_HOSPITAL);
    }

    @Test
    @DisplayName("an INACTIVE staff record does not count as being staff here")
    void inactiveStaff() {
        Staff inactive = new Staff();
        inactive.setActive(false);
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.of(inactive));

        assertThat(policy.decide(actor, patient, hospitalId).reason())
            .isEqualTo(RecordAccessDenialReason.NOT_STAFF_AT_HOSPITAL);
    }

    @Test
    @DisplayName("E9 #58 — registration at the acting hospital is the relationship, no carrier needed")
    void registrationAloneIsTheRelationship() {
        when(resolver.resolve(patient, hospitalId, actor)).thenReturn(Optional.empty());
        com.example.hms.model.PatientHospitalRegistration registration =
            new com.example.hms.model.PatientHospitalRegistration();
        registration.setId(UUID.randomUUID());
        registration.setRegistrationDate(java.time.LocalDate.of(2026, 9, 1));
        when(registrationRepository.findByPatientIdAndHospitalId(patient, hospitalId))
            .thenReturn(Optional.of(registration));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isTrue();
        assertThat(d.relationship().kind()).isEqualTo(TreatmentRelationshipKind.REGISTRATION);
        assertThat(d.relationship().carrierId()).isEqualTo(registration.getId());
        assertThat(d.relationship().expiresAt()).isNull();
        verify(resolver, never()).resolve(any(), any(), any());
    }

    @Test
    @DisplayName("no registration and no carrier → NO_TREATMENT_RELATIONSHIP")
    void noRelationship() {
        when(resolver.resolve(patient, hospitalId, actor)).thenReturn(Optional.empty());

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isFalse();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.NO_TREATMENT_RELATIONSHIP);
        assertThat(d.relationship()).isNull();
    }

    @Test
    @DisplayName("within one HTTP request the decision is computed once per (actor, patient, hospital)")
    void cachedPerRequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));

        policy.decide(actor, patient, hospitalId);
        policy.decide(actor, patient, hospitalId);
        policy.decide(actor, patient, hospitalId);

        verify(resolver, times(1)).resolve(patient, hospitalId, actor);
    }

    @Test
    @DisplayName("a different patient in the same request is a different decision")
    void cacheIsKeyed() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        UUID other = UUID.randomUUID();
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(other)).thenReturn(false);
        when(resolver.resolve(other, hospitalId, actor)).thenReturn(Optional.empty());

        assertThat(policy.decide(actor, patient, hospitalId).permitted()).isTrue();
        assertThat(policy.decide(actor, other, hospitalId).permitted()).isFalse();
    }

    @Test
    @DisplayName("E9 #62 (Tier B): no registration and no carrier, but a live break-the-glass session here — permitted, kind BREAK_GLASS")
    void breakGlassStandsInForTheRelationship() {
        when(resolver.resolve(patient, hospitalId, actor)).thenReturn(Optional.empty());
        when(registrationRepository.findByPatientIdAndHospitalId(patient, hospitalId)).thenReturn(Optional.empty());
        BreakGlassSession session = new BreakGlassSession();
        session.setId(UUID.randomUUID());
        session.setStartedAt(java.time.LocalDateTime.now().minusMinutes(5));
        session.setExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isTrue();
        assertThat(d.relationship().kind()).isEqualTo(TreatmentRelationshipKind.BREAK_GLASS);
        assertThat(d.relationship().carrierId()).isEqualTo(session.getId());
        assertThat(d.relationship().expiresAt()).isEqualTo(session.getExpiresAt());
        assertThat(d.relationship().actorDirectlyAttached()).isTrue();
    }

    @Test
    @DisplayName("a break-the-glass session does not bypass the staff gate (D410: it does override the opt-out for staff)")
    void breakGlassDoesNotBypassEarlierGates() {
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.empty());
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(new BreakGlassSession()));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isFalse();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.PATIENT_OPTED_OUT);
        verify(breakGlassGate, never()).liveSession(any(), any(), any());
    }

    // ------------------------------------------------------------------ E8 #54: restricted charts

    private com.example.hms.model.Patient restrictedPatient() {
        com.example.hms.model.Patient p = new com.example.hms.model.Patient();
        p.setId(patient);
        p.setChartRestricted(true);
        when(patientRepository.findByIdUnscoped(patient)).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    @DisplayName("a restricted chart refuses a registered clinician without a live session — CHART_RESTRICTED")
    void restrictedChartRefusesRegistrationAlone() {
        restrictedPatient();
        PatientHospitalRegistration reg = new PatientHospitalRegistration();
        reg.setId(UUID.randomUUID());
        when(registrationRepository.findByPatientIdAndHospitalId(patient, hospitalId)).thenReturn(Optional.of(reg));
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.empty());

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isFalse();
        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.CHART_RESTRICTED);
    }

    @Test
    @DisplayName("a restricted chart opens under a live session, and the relationship becomes BREAK_GLASS")
    void restrictedChartOpensUnderASession() {
        restrictedPatient();
        com.example.hms.model.BreakGlassSession session = new com.example.hms.model.BreakGlassSession();
        session.setId(UUID.randomUUID());
        session.setStartedAt(java.time.LocalDateTime.now().minusMinutes(5));
        session.setExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.permitted()).isTrue();
        assertThat(d.relationship().kind()).isEqualTo(TreatmentRelationshipKind.BREAK_GLASS);
        assertThat(d.relationship().actorDirectlyAttached()).isTrue();
    }

    @Test
    @DisplayName("the flag is read only after a relationship exists: a stranger still gets NOT_STAFF_AT_HOSPITAL")
    void restrictionDisclosesNothingToAStranger() {
        restrictedPatient();
        when(staffRepository.findByUserIdAndHospitalId(actor, hospitalId)).thenReturn(Optional.empty());

        RecordAccessDecision d = policy.decide(actor, patient, hospitalId);

        assertThat(d.reason()).isEqualTo(RecordAccessDenialReason.NOT_STAFF_AT_HOSPITAL);
        verify(patientRepository, never()).findByIdUnscoped(patient);
    }

    private UUID registeredElsewhere() {
        UUID hospitalA = UUID.randomUUID();
        Hospital a = new Hospital();
        a.setId(hospitalA);
        a.setIsolationMode(TenantIsolationMode.ROW_LEVEL);
        a.setRecordAccessPosture(RecordAccessPosture.TREATMENT_PRESUMED);
        PatientHospitalRegistration atA = new PatientHospitalRegistration();
        atA.setId(UUID.randomUUID());
        atA.setHospital(a);
        when(registrationRepository.findByPatientIdAndHospitalId(patient, hospitalId)).thenReturn(Optional.empty());
        when(registrationRepository.findByPatientId(patient)).thenReturn(java.util.List.of(atA));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient)).thenReturn(true);
        return hospitalA;
    }

    @Test
    @DisplayName("D504: opt-out + a live session at B → the readable set holds A and B, so every non-allergy read sees A's rows")
    void optOutBreakGlassReadsTheOtherHospital() {
        UUID hospitalA = registeredElsewhere();
        BreakGlassSession session = new BreakGlassSession();
        session.setId(UUID.randomUUID());
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.of(session));

        assertThat(policy.readableHospitalIds(actor, patient, hospitalId)).containsExactlyInAnyOrder(hospitalId, hospitalA);
        assertThat(policy.foreignRowsWithheld(actor, patient, hospitalId)).isFalse();
    }

    @Test
    @DisplayName("D504: opt-out without a session → exactly {B}, and the withheld signal is raised")
    void optOutWithoutSessionReadsOnlyHere() {
        registeredElsewhere();
        when(breakGlassGate.liveSession(actor, patient, hospitalId)).thenReturn(Optional.empty());

        assertThat(policy.readableHospitalIds(actor, patient, hospitalId)).containsExactly(hospitalId);
        assertThat(policy.foreignRowsWithheld(actor, patient, hospitalId)).isTrue();
    }

    @Test
    @DisplayName("D504: no opt-out → nothing is withheld by it, whatever the decision")
    void noOptOutWithholdsNothing() {
        assertThat(policy.foreignRowsWithheld(actor, patient, hospitalId)).isFalse();
        assertThat(policy.foreignRowsWithheld(actor, null, hospitalId)).isFalse();
    }
}
