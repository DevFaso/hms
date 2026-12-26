package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.repository.support.TenantAwareJpaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * E9 #57 — the tenant filter scopes a patient by their REGISTRATIONS, not by
 * the hospital they were first seen at.
 *
 * <p>Runs the real {@code TenantAwareJpaRepository} + {@code TenantScopeSpecification}
 * against H2: a patient registered at A and later linked at B must be found by
 * the scoped {@code findById} / {@code existsById} / {@code findAll} from B,
 * and must not be found from C. Before #57 the filter keyed on
 * {@code Patient.hospitalId} (= A) and B saw nothing.
 */
@TenantScopedDataJpaTest
@Import(PatientRepositoryRegistrationScopeTest.JpaConfig.class)
class PatientRepositoryRegistrationScopeTest {

    @Autowired
    private PatientRepository patientRepository;

    @Autowired
    private HospitalRepository hospitalRepository;

    @Autowired
    private PatientHospitalRegistrationRepository registrationRepository;

    @Autowired
    private UserRepository userRepository;

    private Hospital first;
    private Hospital second;
    private Hospital elsewhere;
    private UUID patientId;

    @BeforeEach
    void seed() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        first = hospitalRepository.save(hospital("Hôpital A", "HA"));
        second = hospitalRepository.save(hospital("Hôpital B", "HB"));
        elsewhere = hospitalRepository.save(hospital("Hôpital C", "HC"));

        User user = userRepository.save(User.builder()
            .username("awa.ouedraogo")
            .passwordHash("hashed-secret")
            .email("awa@example.com")
            .phoneNumber("+22670000001")
            .firstName("Awa")
            .lastName("Ouédraogo")
            .build());
        Patient patient = patientRepository.save(Patient.builder()
            .firstName("Awa")
            .lastName("Ouédraogo")
            .dateOfBirth(LocalDate.of(1990, 3, 15))
            .phoneNumberPrimary("+22670000001")
            .user(user)
            .hospitalId(first.getId()) // the FIRST hospital — the old scope key
            .build());
        patientId = patient.getId();

        registrationRepository.save(registration(patient, first, "HA-0001"));
        registrationRepository.save(registration(patient, second, "HB-0001"));
        HospitalContextHolder.clear();
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    void sameFamilyAndBirthDateQueryFoldsMixedSeparatorsAndKeepsHospitalScope() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Patient target = patientRepository.findById(patientId).orElseThrow();
        target.setLastName("Ouédraogo-N’Guessan");
        patientRepository.saveAndFlush(target);
        LocalDate dob = target.getDateOfBirth();
        Set<String> keys = com.example.hms.utility.PatientMatchKeys.familyNameKeys("Ibrahim Ouedraogo N'Guessan");
        scopedTo(first);
        assertThat(patientRepository.findActiveFamilyBornAtHospital(keys, dob, first.getId(),
                org.springframework.data.domain.PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)))
            .extracting(Patient::getId).containsExactly(patientId);
        scopedTo(second);
        assertThat(patientRepository.findActiveFamilyBornAtHospital(keys, dob, second.getId(),
                org.springframework.data.domain.PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)))
            .extracting(Patient::getId).containsExactly(patientId);
        scopedTo(elsewhere);
        assertThat(patientRepository.findActiveFamilyBornAtHospital(keys, dob, elsewhere.getId(),
                org.springframework.data.domain.PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)))
            .isEmpty();
    }

    @Test
    void familyCandidateQueryRequiresTheExactBirthDateAndAnActiveRegistration() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Patient target = patientRepository.findById(patientId).orElseThrow();
        Set<String> keys = com.example.hms.utility.PatientMatchKeys.familyNameKeys("Ibrahim Ouedraogo");
        assertThat(patientRepository.findActiveFamilyBornAtHospital(keys, target.getDateOfBirth().plusDays(1),
                first.getId(), org.springframework.data.domain.PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)))
            .isEmpty();
        PatientHospitalRegistration registration = registrationRepository.findAll().stream()
            .filter(row -> row.getHospital().getId().equals(first.getId())).findFirst().orElseThrow();
        registration.setActive(false);
        registrationRepository.saveAndFlush(registration);
        assertThat(patientRepository.findActiveFamilyBornAtHospital(keys, target.getDateOfBirth(), first.getId(),
                org.springframework.data.domain.PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)))
            .isEmpty();
    }

    @Test
    @DisplayName("a patient linked to a second hospital is found there by the scoped finders")
    void foundAtTheSecondHospital() {
        scopedTo(second);

        assertThat(patientRepository.findById(patientId)).isPresent();
        assertThat(patientRepository.existsById(patientId)).isTrue();
        assertThat(patientRepository.findAll()).extracting(Patient::getId).containsExactly(patientId);
    }

    @Test
    @DisplayName("and still at the first hospital")
    void stillFoundAtTheFirstHospital() {
        scopedTo(first);

        assertThat(patientRepository.findById(patientId)).isPresent();
    }

    @Test
    @DisplayName("but not from a hospital with no registration for them")
    void notFoundWhereNotRegistered() {
        scopedTo(elsewhere);

        assertThat(patientRepository.findById(patientId)).isEmpty();
        assertThat(patientRepository.existsById(patientId)).isFalse();
        assertThat(patientRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("no scope at all denies, as before")
    void noScopeDenies() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID()).build());

        assertThat(patientRepository.findById(patientId)).isEmpty();
    }

    @Test
    @DisplayName("a super-admin sees the patient regardless")
    void superAdminSeesEverything() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());

        assertThat(patientRepository.findById(patientId)).isPresent();
    }

    @Test
    @DisplayName("QA D624: break-the-glass reach is exactly what the caller's patient search finds")
    void findableByPatientSearch() {
        // Caller who works at C and at A and selected neither: the search finds the
        // patient (registered at A), and the reach is the same (D409 kept).
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(UUID.randomUUID())
            .permittedHospitalIds(Set.of(elsewhere.getId(), first.getId()))
            .scopeRefusal(com.example.hms.security.tenant.ActingScope.Reason.AMBIGUOUS)
            .build());
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isTrue();
        assertThat(searchFinds()).isTrue();

        // The same caller acting at C: what a caller of C alone finds, in the search and in the reach.
        scopedToHospitals(elsewhere, Set.of(elsewhere.getId(), first.getId()));
        assertThat(searchFinds()).isFalse();
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isFalse();
        // And acting at A, where the patient is registered: found.
        scopedToHospitals(first, Set.of(elsewhere.getId(), first.getId()));
        assertThat(searchFinds()).isTrue();
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isTrue();

        // Caller at C alone: search finds nothing, and neither id is reachable.
        scopedTo(elsewhere);
        assertThat(searchFinds()).isFalse();
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isFalse();
        assertThat(patientRepository.isFindableByPatientSearch(UUID.randomUUID())).isFalse();

        // No scope at all: nothing.
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID()).build());
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isFalse();

        // Unpinned super-admin: global view, as in search.
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        assertThat(patientRepository.isFindableByPatientSearch(patientId)).isTrue();
        assertThat(patientRepository.isFindableByPatientSearch(UUID.randomUUID())).isFalse();
    }

    private boolean searchFinds() {
        return patientRepository.searchPatientsExtended(null, null, null, null, null, null, null,
                org.springframework.data.domain.PageRequest.of(0, 10))
            .stream().anyMatch(p -> p.getId().equals(patientId));
    }

    private static void scopedToHospitals(Hospital acting, Set<UUID> permitted) {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(UUID.randomUUID())
            .activeHospitalId(acting.getId())
            .permittedHospitalIds(permitted)
            .build());
    }

    private static void scopedTo(Hospital hospital) {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(UUID.randomUUID())
            .activeHospitalId(hospital.getId())
            .permittedHospitalIds(Set.of(hospital.getId()))
            .build());
    }

    private static Hospital hospital(String name, String code) {
        return Hospital.builder().name(name).code(code).build();
    }

    private static PatientHospitalRegistration registration(Patient patient, Hospital hospital, String mrn) {
        return PatientHospitalRegistration.builder()
            .patient(patient)
            .hospital(hospital)
            .mrn(mrn)
            .registrationDate(LocalDate.of(2026, 9, 1))
            .active(true)
            .build();
    }

    @Configuration
    @EnableJpaRepositories(basePackages = "com.example.hms.repository",
        repositoryBaseClass = TenantAwareJpaRepository.class)
    @EntityScan(basePackageClasses = Patient.class)
    static class JpaConfig {
    }
}
