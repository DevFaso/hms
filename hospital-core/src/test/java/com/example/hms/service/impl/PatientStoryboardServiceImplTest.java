package com.example.hms.service.impl;

import com.example.hms.enums.AdvanceDirectiveStatus;
import com.example.hms.enums.AdvanceDirectiveType;
import com.example.hms.enums.AllergySeverity;
import com.example.hms.enums.AllergyVerificationStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.AdvanceDirective;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import com.example.hms.repository.AdvanceDirectiveRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.service.support.PatientChartAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import java.util.Map;

class PatientStoryboardServiceImplTest {

    private final PatientChartAccess patientChartAccess = mock(PatientChartAccess.class);
    private final PatientAllergyRepository allergyRepo = mock(PatientAllergyRepository.class);
    private final PatientProblemRepository problemRepo = mock(PatientProblemRepository.class);
    private final EncounterRepository encounterRepo = mock(EncounterRepository.class);
    private final AdvanceDirectiveRepository directiveRepo = mock(AdvanceDirectiveRepository.class);
    private final HospitalRepository hospitalRepo = mock(HospitalRepository.class);
    private final com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy =
        mock(com.example.hms.service.recordaccess.RecordAccessPolicy.class);
    private final com.example.hms.service.recordaccess.SensitivityClassifier sensitivityClassifier =
        mock(com.example.hms.service.recordaccess.SensitivityClassifier.class);
    private final com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder =
        mock(com.example.hms.service.recordaccess.CrossHospitalReachRecorder.class);
    private final com.example.hms.service.recordaccess.BreakGlassGate breakGlassGate =
        mock(com.example.hms.service.recordaccess.BreakGlassGate.class);
    private final com.example.hms.repository.PatientVitalSignRepository vitalSignRepo =
        mock(com.example.hms.repository.PatientVitalSignRepository.class);

    private PatientStoryboardServiceImpl service;

    private static final UUID PATIENT_ID = UUID.randomUUID();
    private static final UUID HOSPITAL_ID = UUID.randomUUID();

    private Patient patient;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        service = new PatientStoryboardServiceImpl(
            patientChartAccess, allergyRepo, problemRepo, encounterRepo, directiveRepo, hospitalRepo,
            recordAccessPolicy, sensitivityClassifier, reachRecorder, breakGlassGate, vitalSignRepo);
        // E9 #59 — the readable set is the acting hospital alone unless a test widens it.
        when(recordAccessPolicy.readableHospitalIds(any(), eq(PATIENT_ID), eq(HOSPITAL_ID)))
            .thenReturn(Set.of(HOSPITAL_ID));

        hospital = Hospital.builder().name("Centre Médical Bobo").build();
        hospital.setId(HOSPITAL_ID);

        patient = buildPatient("MRN-1001", "FULL_CODE");

        when(patientChartAccess.require(eq(PATIENT_ID), any())).thenReturn(patient);
        when(hospitalRepo.findClinicalById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
    }

    @Test
    void missingPatientThrowsNotFound() {
        UUID missingId = UUID.randomUUID();
        when(patientChartAccess.require(eq(missingId), any()))
            .thenThrow(new ResourceNotFoundException("patient.notFound", missingId));
        assertThatThrownBy(() -> service.getStoryboard(missingId, HOSPITAL_ID))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    /** QA r70 D3220: the safety header carries the blood group and the latest weight, dated. */
    @Test
    void headerCarriesBloodGroupAndLatestWeight() {
        LocalDateTime weighedAt = LocalDateTime.now().minusDays(2);
        com.example.hms.model.PatientVitalSign weighing = new com.example.hms.model.PatientVitalSign();
        weighing.setWeightKg(12.0);
        weighing.setRecordedAt(weighedAt);
        weighing.setHospital(hospital);
        // QA R116-P5-07: the weight is read across the hospitals the vitals tab reads.
        when(vitalSignRepo.findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            eq(PATIENT_ID), eq(Set.of(HOSPITAL_ID)), any())).thenReturn(List.of(weighing));

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getPatient().getBloodType()).isEqualTo("O+");
        assertThat(dto.getPatient().getLatestWeightKg()).isEqualTo(12.0);
        assertThat(dto.getPatient().getLatestWeightRecordedAt()).isEqualTo(weighedAt);
    }

    /** R116-RT1-M1: the dispense form's strip, under the summary's own access and sharing rules. */
    @Test
    void dispenseStripCarriesWeightAndActiveAllergiesOnly() {
        LocalDateTime weighedAt = LocalDateTime.now().minusDays(2);
        com.example.hms.model.PatientVitalSign weighing = new com.example.hms.model.PatientVitalSign();
        weighing.setWeightKg(12.0);
        weighing.setRecordedAt(weighedAt);
        weighing.setHospital(hospital);
        // QA R116-P5-07: the weight is read across the hospitals the vitals tab reads.
        when(vitalSignRepo.findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            eq(PATIENT_ID), eq(Set.of(HOSPITAL_ID)), any())).thenReturn(List.of(weighing));
        UUID elsewhere = UUID.randomUUID();
        PatientAllergy foreign = allergy("Penicillin", AllergySeverity.LIFE_THREATENING, true);
        Hospital other = Hospital.builder().name("Autre").build();
        other.setId(elsewhere);
        foreign.setHospital(other);
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of(
            allergy("Sulfa", AllergySeverity.MILD, true), foreign, allergy("Latex", AllergySeverity.SEVERE, false)));

        com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO strip =
            service.getDispenseStrip(PATIENT_ID, HOSPITAL_ID);

        verify(patientChartAccess).require(PATIENT_ID, HOSPITAL_ID);
        assertThat(strip.ageYears()).isPositive();
        assertThat(strip.gender()).isEqualTo(patient.getGender());
        assertThat(strip.latestWeightKg()).isEqualTo(12.0);
        assertThat(strip.latestWeightRecordedAt()).isEqualTo(weighedAt);
        assertThat(strip.latestWeightHospitalName()).as("a weight taken here names no hospital").isNull();
        assertThat(strip.allergies())
            .extracting(com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO.Allergy::allergenDisplay)
            .containsExactly("Penicillin", "Sulfa");
        assertThat(strip.allergies().get(0).severity()).isEqualTo("LIFE_THREATENING");
        // The allergy recorded elsewhere is accounted, as the summary accounts it.
        verify(reachRecorder).recordReach(eq(PATIENT_ID), eq(HOSPITAL_ID), any(), any(),
            eq(Map.of(elsewhere.toString(), 1L)), anyString());
        org.mockito.Mockito.verifyNoInteractions(problemRepo, encounterRepo, directiveRepo);
    }

    @Test
    void dispenseStripIsRefusedWithTheChart() {
        when(patientChartAccess.require(PATIENT_ID, HOSPITAL_ID))
            .thenThrow(new ResourceNotFoundException("patient.notFound", PATIENT_ID));
        assertThatThrownBy(() -> service.getDispenseStrip(PATIENT_ID, HOSPITAL_ID))
            .isInstanceOf(ResourceNotFoundException.class);
        org.mockito.Mockito.verifyNoInteractions(allergyRepo, vitalSignRepo);
    }

    /**
     * QA R116-P5-07: the visit and dispensing panels said « Aucun poids enregistré » while the vitals tab showed
     * the weight taken at another hospital. The header and the strip read the same set, name the hospital that
     * weighed, account the read, and leave out a weighing on a withheld visit's day.
     */
    @Test
    void theWeightTakenAtAnotherHospitalFollowsThePatientAndNamesIt() {
        UUID elsewhere = UUID.randomUUID();
        Hospital other = Hospital.builder().name("Clinique Test Nongr-Maasem").build();
        other.setId(elsewhere);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(PATIENT_ID), eq(HOSPITAL_ID)))
            .thenReturn(Set.of(HOSPITAL_ID, elsewhere));
        com.example.hms.model.PatientVitalSign weighing = new com.example.hms.model.PatientVitalSign();
        weighing.setWeightKg(62.0);
        weighing.setRecordedAt(LocalDateTime.now().minusDays(6));
        weighing.setHospital(other);
        when(vitalSignRepo.findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            eq(PATIENT_ID), eq(Set.of(HOSPITAL_ID, elsewhere)), any())).thenReturn(List.of(weighing));

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);
        com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO strip =
            service.getDispenseStrip(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getPatient().getLatestWeightKg()).isEqualTo(62.0);
        assertThat(dto.getPatient().getLatestWeightHospitalName()).isEqualTo("Clinique Test Nongr-Maasem");
        assertThat(strip.latestWeightKg()).isEqualTo(62.0);
        // Rex review of #1778: the dispense strip names the hospital the weight comes from, as the header does.
        assertThat(strip.latestWeightHospitalName()).isEqualTo("Clinique Test Nongr-Maasem");
        org.mockito.Mockito.verify(reachRecorder, org.mockito.Mockito.atLeastOnce()).recordReach(eq(PATIENT_ID),
            eq(HOSPITAL_ID), any(), org.mockito.ArgumentMatchers.isNull(),
            eq(java.util.Map.of(elsewhere.toString(), 1L)), org.mockito.ArgumentMatchers.contains("weight"));
    }

    @Test
    void headerWithoutAWeighingHasNoWeight() {
        when(vitalSignRepo.findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            eq(PATIENT_ID), any(), any())).thenReturn(List.of());

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getPatient().getLatestWeightKg()).isNull();
        assertThat(dto.getPatient().getLatestWeightRecordedAt()).isNull();
    }

    @Test
    void aggregatesActiveDataAndFlagsHighSeverityAllergy() {
        PatientAllergy mild = allergy("Sulfa", AllergySeverity.MILD, true);
        PatientAllergy lifeThreat = allergy("Penicillin", AllergySeverity.LIFE_THREATENING, true);
        PatientAllergy inactive = allergy("Latex", AllergySeverity.SEVERE, false);
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any()))
            .thenReturn(List.of(mild, lifeThreat, inactive));

        PatientProblem chronic = problem("Sickle cell disease", ProblemStatus.ACTIVE, true);
        PatientProblem acute = problem("Malaria — uncomplicated", ProblemStatus.ACTIVE, false);
        PatientProblem resolved = problem("Otitis media", ProblemStatus.RESOLVED, false);
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID)))
            .thenReturn(List.of(acute, chronic, resolved));

        Encounter enc = encounter(EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusHours(2));
        Encounter completed = encounter(EncounterStatus.COMPLETED, LocalDateTime.now().minusDays(3));
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any()))
            .thenReturn(List.of(enc, completed));

        AdvanceDirective dnr = directive(AdvanceDirectiveType.DO_NOT_RESUSCITATE, AdvanceDirectiveStatus.ACTIVE);
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID)))
            .thenReturn(List.of(dnr));

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getPatient().getMrn()).isEqualTo("MRN-1001");
        assertThat(dto.getPatient().getFullName()).isEqualTo("Aïssata Diallo");
        assertThat(dto.getPatient().getAgeYears()).isNotNull().isPositive();

        assertThat(dto.getAllergies()).hasSize(2);
        // High-severity allergy ranked first
        assertThat(dto.getAllergies().get(0).getAllergenDisplay()).isEqualTo("Penicillin");
        assertThat(dto.isHasHighSeverityAllergy()).isTrue();

        assertThat(dto.getProblems()).hasSize(2);
        // Chronic problem ranked first
        assertThat(dto.getProblems().get(0).getProblemDisplay()).isEqualTo("Sickle cell disease");
        assertThat(dto.isHasChronicProblem()).isTrue();

        assertThat(dto.getActiveEncounter()).isNotNull();
        assertThat(dto.getActiveEncounter().getStatus()).isEqualTo("IN_PROGRESS");

        assertThat(dto.getCodeStatus()).isNotNull();
        assertThat(dto.getCodeStatus().getStatus()).isEqualTo("FULL_CODE");
        assertThat(dto.getCodeStatus().getDirectives()).hasSize(1);
        assertThat(dto.getCodeStatus().getDirectives().get(0).getDirectiveType())
            .isEqualTo("DO_NOT_RESUSCITATE");

        assertThat(dto.getHospitalId()).isEqualTo(HOSPITAL_ID);
        assertThat(dto.getHospitalName()).isEqualTo("Centre Médical Bobo");
    }

    @Test
    void precautionsAreLocalToTheClinicalChart() {
        var repository = org.mockito.Mockito.mock(com.example.hms.repository.IsolationPrecautionRepository.class);
        service.setPrecautions(repository);
        var patient = buildPatient("MRN-9999", null);
        when(patientChartAccess.require(PATIENT_ID, HOSPITAL_ID)).thenReturn(patient);
        when(patientChartAccess.requireForRelease(PATIENT_ID, HOSPITAL_ID)).thenReturn(patient);
        var hospital = new com.example.hms.model.Hospital();
        hospital.setId(HOSPITAL_ID);
        var local = new com.example.hms.model.IsolationPrecaution();
        local.setHospital(hospital);
        local.setPrecautionType(com.example.hms.enums.IsolationPrecautionType.CONTACT);
        var other = new com.example.hms.model.IsolationPrecaution();
        other.setHospital(new com.example.hms.model.Hospital());
        other.setPrecautionType(com.example.hms.enums.IsolationPrecautionType.DROPLET);
        when(repository.findActiveForPatient(PATIENT_ID)).thenReturn(List.of(local, other, local));
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var prior = context.getAuthentication();
        try {
            context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "clinician", null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_DOCTOR"))));
            assertThat(service.getStoryboard(PATIENT_ID, HOSPITAL_ID).getIsolationPrecautions())
                .containsExactly(com.example.hms.enums.IsolationPrecautionType.CONTACT);
            assertThat(service.getHospitalReleaseStoryboard(PATIENT_ID, HOSPITAL_ID).getIsolationPrecautions()).isEmpty();
            context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "viewer", null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_RECEPTIONIST"))));
            assertThat(service.getStoryboard(PATIENT_ID, HOSPITAL_ID).getIsolationPrecautions()).isEmpty();
            org.mockito.Mockito.verify(repository).findActiveForPatient(PATIENT_ID);
        } finally {
            context.setAuthentication(prior);
        }
    }

    @Test
    void emptyChartRendersWithoutCrashing() {
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of());
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());
        // Patient with no code status either
        Patient bare = buildPatient("MRN-9999", null);
        when(patientChartAccess.require(eq(PATIENT_ID), any())).thenReturn(bare);

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getAllergies()).isEmpty();
        assertThat(dto.getProblems()).isEmpty();
        assertThat(dto.getActiveEncounter()).isNull();
        assertThat(dto.getCodeStatus()).isNull();
        assertThat(dto.isHasHighSeverityAllergy()).isFalse();
        assertThat(dto.isHasChronicProblem()).isFalse();
    }

    @Test
    void withNoOpenVisitTheLastFinishedOneIsNamed_D252() {
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of());
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());
        when(patientChartAccess.require(eq(PATIENT_ID), any())).thenReturn(buildPatient("MRN-1", null));
        Encounter done = new Encounter();
        done.setId(java.util.UUID.randomUUID());
        done.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        done.setEncounterDate(java.time.LocalDateTime.now().minusDays(2));
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(eq(PATIENT_ID), eq(HOSPITAL_ID),
            org.mockito.ArgumentMatchers.argThat(c -> c != null && c.contains(com.example.hms.enums.EncounterStatus.COMPLETED))))
            .thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(eq(PATIENT_ID), eq(HOSPITAL_ID),
            org.mockito.ArgumentMatchers.argThat(c -> c != null && !c.contains(com.example.hms.enums.EncounterStatus.COMPLETED))))
            .thenReturn(List.of(done));

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getActiveEncounter()).isNull();
        assertThat(dto.getLastEncounter()).isNotNull();
        assertThat(dto.getLastEncounter().getId()).isEqualTo(done.getId());
    }

    @Test
    void everyAllergyAndProblemReachesTheBanner_aCutListReadsAsComplete() {
        java.util.List<PatientAllergy> many = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(allergy("Allergen " + i, AllergySeverity.MILD, true));
        }
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(many);

        java.util.List<PatientProblem> manyProblems = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            manyProblems.add(problem("Problem " + i, ProblemStatus.ACTIVE, false));
        }
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(manyProblems);

        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getAllergies()).hasSize(40);
        assertThat(dto.getProblems()).hasSize(40);
    }

    @Test
    void hospitalIdNullFallsBackToUnscopedQueries() {
        when(allergyRepo.findByPatient_Id(PATIENT_ID))
            .thenReturn(List.of(allergy("Aspirin", AllergySeverity.MODERATE, true)));
        when(problemRepo.findByPatient_Id(PATIENT_ID)).thenReturn(List.of());
        when(encounterRepo.findByPatient_Id(PATIENT_ID))
            .thenReturn(List.of(encounter(EncounterStatus.IN_PROGRESS, LocalDateTime.now())));
        when(directiveRepo.findByPatient_Id(PATIENT_ID)).thenReturn(List.of());

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, null);

        assertThat(dto.getAllergies()).hasSize(1);
        assertThat(dto.getActiveEncounter()).isNotNull();
        assertThat(dto.getHospitalId()).isNull();
        assertThat(dto.getHospitalName()).isNull();
    }

    /* ---- helpers ---------------------------------------------------- */

    private Patient buildPatient(String mrn, String codeStatus) {
        Patient p = Patient.builder()
            .firstName("Aïssata")
            .lastName("Diallo")
            .dateOfBirth(LocalDate.now().minusYears(28))
            .gender("F")
            .bloodType("O+")
            .codeStatus(codeStatus)
            .build();
        p.setId(PATIENT_ID);

        PatientHospitalRegistration reg = new PatientHospitalRegistration(p, hospital);
        reg.setMrn(mrn);
        reg.setActive(true);
        Set<PatientHospitalRegistration> regs = new HashSet<>();
        regs.add(reg);
        p.setHospitalRegistrations(regs);
        return p;
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(value = AllergyVerificationStatus.class, names = {"REFUTED", "ENTERED_IN_ERROR"})
    @org.junit.jupiter.api.DisplayName("QA r117 RT-N: a refuted or entered-in-error allergy is not on the banner and raises no severe flag")
    void anAllergyThatIsNotCurrentIsOffTheBanner(AllergyVerificationStatus status) {
        PatientAllergy mild = allergy("Sulfa", AllergySeverity.MILD, true);
        PatientAllergy notCurrent = allergy("Penicillin", AllergySeverity.LIFE_THREATENING, true);
        notCurrent.setVerificationStatus(status);
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of(mild, notCurrent));

        PatientStoryboardDTO dto = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(dto.getAllergies()).extracting(a -> a.getAllergenDisplay()).containsExactly("Sulfa");

        notCurrent.setVerificationStatus(AllergyVerificationStatus.CONFIRMED);
        assertThat(service.getStoryboard(PATIENT_ID, HOSPITAL_ID).getAllergies())
            .extracting(a -> a.getAllergenDisplay()).containsExactly("Penicillin", "Sulfa");
    }

    private PatientAllergy allergy(String display, AllergySeverity severity, boolean active) {
        PatientAllergy a = new PatientAllergy();
        a.setId(UUID.randomUUID());
        a.setAllergenDisplay(display);
        a.setSeverity(severity);
        a.setVerificationStatus(AllergyVerificationStatus.CONFIRMED);
        a.setReaction("hives");
        a.setActive(active);
        a.setRecordedDate(LocalDate.now().minusDays(10));
        return a;
    }

    private PatientProblem problem(String display, ProblemStatus status, boolean chronic) {
        PatientProblem p = new PatientProblem();
        p.setId(UUID.randomUUID());
        p.setProblemDisplay(display);
        p.setStatus(status);
        p.setChronic(chronic);
        p.setOnsetDate(LocalDate.now().minusYears(1));
        return p;
    }

    private Encounter encounter(EncounterStatus status, LocalDateTime when) {
        Encounter e = Encounter.builder()
            .encounterType(EncounterType.OUTPATIENT)
            .status(status)
            .encounterDate(when)
            .code("ENC-TEST-" + UUID.randomUUID().toString().substring(0, 6))
            .build();
        e.setId(UUID.randomUUID());

        Department department = new Department();
        department.setName("Internal Medicine");
        e.setDepartment(department);

        Staff staff = Staff.builder().build();
        User user = new User();
        user.setFirstName("Marie");
        user.setLastName("Compaoré");
        staff.setUser(user);
        e.setStaff(staff);

        return e;
    }

    private AdvanceDirective directive(AdvanceDirectiveType type, AdvanceDirectiveStatus status) {
        AdvanceDirective d = AdvanceDirective.builder()
            .directiveType(type)
            .status(status)
            .effectiveDate(LocalDate.now().minusDays(20))
            .description("Family-discussed; reviewed with patient.")
            .build();
        d.setId(UUID.randomUUID());
        return d;
    }

    @Test
    void listsAllergiesRecordedAtOtherHospitalsWithTheirHospitalName() {
        // E9 #56 — allergies follow the patient. A penicillin allergy recorded
        // at another hospital is exactly the row this hospital's ED must see,
        // and the chip names where it was recorded.
        Hospital other = Hospital.builder().name("CHU Yalgado").build();
        other.setId(UUID.randomUUID());
        PatientAllergy away = allergy("Penicillin", AllergySeverity.SEVERE, true);
        away.setHospital(other);
        PatientAllergy here = allergy("Sulfa", AllergySeverity.MILD, true);
        here.setHospital(hospital);
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of(here, away));
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID))).thenReturn(List.of());

        PatientStoryboardDTO sb = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(sb.getAllergies())
            .extracting(PatientStoryboardDTO.AllergySummaryDTO::getAllergenDisplay)
            .containsExactly("Penicillin", "Sulfa");
        assertThat(sb.getAllergies().get(0).getHospitalId()).isEqualTo(other.getId());
        assertThat(sb.getAllergies().get(0).getHospitalName()).isEqualTo("CHU Yalgado");
        assertThat(sb.getAllergies().get(1).getHospitalId()).isEqualTo(HOSPITAL_ID);
        assertThat(sb.isHasHighSeverityAllergy()).isTrue();
    }

    @Test
    void d504WithoutBreakGlassTheStoryboardSaysItsAllergyListIsNarrowed() {
        PatientAllergy local = allergy("Sulfa", AllergySeverity.MILD, true);
        when(allergyRepo.hasActiveSharingOptOut(PATIENT_ID)).thenReturn(true);
        when(allergyRepo.findVisibleAt(PATIENT_ID, HOSPITAL_ID)).thenReturn(List.of(local));
        when(problemRepo.findByPatient_IdAndHospital_IdIn(eq(PATIENT_ID), any())).thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(eq(PATIENT_ID), any())).thenReturn(List.of());

        when(recordAccessPolicy.foreignRowsWithheld(any(), eq(PATIENT_ID), eq(HOSPITAL_ID))).thenReturn(true);

        PatientStoryboardDTO sb = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(sb.getAllergies())
            .extracting(PatientStoryboardDTO.AllergySummaryDTO::getAllergenDisplay)
            .containsExactly("Sulfa");
        assertThat(sb.isAllergiesWithheld()).isTrue();
        // QA D504 (round 3): problems and encounters are narrowed too.
        assertThat(sb.isRecordsWithheld()).isTrue();
    }

    @Test
    void d504BreakGlassShowsTheOtherHospitalsAllergyDespiteTheOptOut() {
        UUID doctorB = UUID.randomUUID();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder().principalUserId(doctorB).build());
        try {
            Hospital other = Hospital.builder().name("CHU Yalgado").build();
            other.setId(UUID.randomUUID());
            PatientAllergy away = allergy("Penicillin", AllergySeverity.SEVERE, true);
            away.setHospital(other);
            when(allergyRepo.hasActiveSharingOptOut(PATIENT_ID)).thenReturn(true);
            when(recordAccessPolicy.decide(doctorB, PATIENT_ID, HOSPITAL_ID)).thenReturn(
                com.example.hms.service.recordaccess.RecordAccessDecision.permitted(PATIENT_ID, HOSPITAL_ID, doctorB,
                    new com.example.hms.service.recordaccess.TreatmentRelationship(
                        com.example.hms.enums.TreatmentRelationshipKind.BREAK_GLASS, UUID.randomUUID(), HOSPITAL_ID,
                        PATIENT_ID, null, null, true),
                    com.example.hms.enums.RecordAccessPosture.TREATMENT_PRESUMED));
            when(allergyRepo.findByPatient_Id(PATIENT_ID)).thenReturn(List.of(away));
            when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of());
            when(problemRepo.findByPatient_IdAndHospital_IdIn(eq(PATIENT_ID), any())).thenReturn(List.of());
            when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
                eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());
            when(directiveRepo.findByPatient_IdAndHospital_IdIn(eq(PATIENT_ID), any())).thenReturn(List.of());

            PatientStoryboardDTO sb = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

            assertThat(sb.getAllergies())
                .extracting(PatientStoryboardDTO.AllergySummaryDTO::getAllergenDisplay)
                .containsExactly("Penicillin");
            assertThat(sb.isAllergiesWithheld()).isFalse();
            assertThat(sb.isRecordsWithheld()).isFalse();
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    void listsProblemsAndDirectivesFromOtherHospitalsAndWithholdsForeignSensitiveOnes() {
        // E9 #59 (D1 + D3): the chart follows the patient. A problem recorded
        // elsewhere shows with its hospital; one carrying a sensitivity category
        // stays behind break-the-glass; a directive made elsewhere binds here.
        Hospital other = Hospital.builder().name("CHU Yalgado").build();
        other.setId(UUID.randomUUID());
        when(recordAccessPolicy.readableHospitalIds(any(), eq(PATIENT_ID), eq(HOSPITAL_ID)))
            .thenReturn(Set.of(HOSPITAL_ID, other.getId()));

        PatientProblem local = problem("Sickle cell disease", ProblemStatus.ACTIVE, true);
        local.setHospital(hospital);
        PatientProblem away = problem("Asthme", ProblemStatus.ACTIVE, false);
        away.setHospital(other);
        PatientProblem awaySensitive = problem("Infection VIH", ProblemStatus.ACTIVE, true);
        awaySensitive.setHospital(other);
        when(sensitivityClassifier.effectiveCategory(awaySensitive))
            .thenReturn(com.example.hms.enums.SensitivityCategory.HIV);
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of(local, away, awaySensitive));

        AdvanceDirective dnr = new AdvanceDirective();
        dnr.setId(UUID.randomUUID());
        dnr.setHospital(other);
        dnr.setStatus(com.example.hms.enums.AdvanceDirectiveStatus.ACTIVE);
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of(dnr));
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());

        PatientStoryboardDTO sb = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(sb.getProblems())
            .extracting(PatientStoryboardDTO.ProblemSummaryDTO::getProblemDisplay)
            .containsExactlyInAnyOrder("Sickle cell disease", "Asthme");
        // E9 #64 — the withheld problem is not a silent gap: the banner is
        // told where it is and how many, and nothing else about it.
        assertThat(sb.getRestrictedRows()).singleElement().satisfies(r -> {
            assertThat(r.getHospitalId()).isEqualTo(other.getId());
            assertThat(r.getHospitalName()).isEqualTo("CHU Yalgado");
            assertThat(r.getDepartmentName()).isNull();
            assertThat(r.getCount()).isEqualTo(1L);
        });
        assertThat(sb.getProblems()).filteredOn(p -> "Asthme".equals(p.getProblemDisplay()))
            .singleElement()
            .satisfies(p -> {
                assertThat(p.getHospitalId()).isEqualTo(other.getId());
                assertThat(p.getHospitalName()).isEqualTo("CHU Yalgado");
            });
        assertThat(sb.getCodeStatus()).isNotNull();
        assertThat(sb.getCodeStatus().getDirectives())
            .singleElement()
            .satisfies(d -> assertThat(d.getHospitalName()).isEqualTo("CHU Yalgado"));
    }


    @Test
    void accountsTheReachOfForeignRowsOnceForTheWholeBanner() {
        // E9 #60 — #56 and #59a left the storyboard's ledger row out because
        // the call carries no requester; the context has one. One RECORD_SHARE
        // per source hospital covering allergies, problems and directives.
        Hospital other = Hospital.builder().name("CHU Yalgado").build();
        other.setId(UUID.randomUUID());
        when(recordAccessPolicy.readableHospitalIds(any(), eq(PATIENT_ID), eq(HOSPITAL_ID)))
            .thenReturn(Set.of(HOSPITAL_ID, other.getId()));
        PatientAllergy awayAllergy = allergy("Penicillin", AllergySeverity.SEVERE, true);
        awayAllergy.setHospital(other);
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of(awayAllergy));
        PatientProblem away = problem("Asthme", ProblemStatus.ACTIVE, false);
        away.setHospital(other);
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of(away));
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());

        service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        verify(reachRecorder).recordReach(eq(PATIENT_ID), eq(HOSPITAL_ID), any(), isNull(),
            eq(Map.of(other.getId().toString(), 2L)), anyString());
    }

    @Test
    void aLiveBreakGlassSessionSurfacesTheForeignSensitiveProblem() {
        // E9 #62 — the HIV problem recorded elsewhere is withheld by D3 until the
        // clinician declares a session; then it shows, and the ledger names it.
        Hospital other = Hospital.builder().name("CHU Yalgado").build();
        other.setId(UUID.randomUUID());
        when(recordAccessPolicy.readableHospitalIds(any(), eq(PATIENT_ID), eq(HOSPITAL_ID)))
            .thenReturn(Set.of(HOSPITAL_ID, other.getId()));
        when(breakGlassGate.isUnlocked(any(), eq(PATIENT_ID), eq(HOSPITAL_ID))).thenReturn(true);
        PatientProblem awaySensitive = problem("Infection VIH", ProblemStatus.ACTIVE, true);
        awaySensitive.setHospital(other);
        when(sensitivityClassifier.effectiveCategory(awaySensitive))
            .thenReturn(com.example.hms.enums.SensitivityCategory.HIV);
        when(problemRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of(awaySensitive));
        when(allergyRepo.findVisibleAt(eq(PATIENT_ID), any())).thenReturn(List.of());
        when(directiveRepo.findByPatient_IdAndHospital_IdIn(PATIENT_ID, Set.of(HOSPITAL_ID, other.getId())))
            .thenReturn(List.of());
        when(encounterRepo.findByPatient_IdAndHospital_IdAndStatusNotIn(
            eq(PATIENT_ID), eq(HOSPITAL_ID), any())).thenReturn(List.of());

        PatientStoryboardDTO sb = service.getStoryboard(PATIENT_ID, HOSPITAL_ID);

        assertThat(sb.getProblems()).extracting(PatientStoryboardDTO.ProblemSummaryDTO::getProblemDisplay)
            .containsExactly("Infection VIH");
    }
}
