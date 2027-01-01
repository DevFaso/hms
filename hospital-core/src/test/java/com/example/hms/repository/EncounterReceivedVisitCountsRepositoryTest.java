package com.example.hms.repository;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.EncounterRepository.HospitalVisitCount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The visits-per-hospital chart's two counts on H2: what counts as a visit (the window, the
 * statuses left out, the prescription anchors), and that one hospital's count holds no visit of
 * another's.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Visits received per hospital: definition and tenant isolation")
class EncounterReceivedVisitCountsRepositoryTest {

    private static final Set<EncounterStatus> NOT_A_VISIT = Set.of(
        EncounterStatus.SCHEDULED, EncounterStatus.CANCELLED, EncounterStatus.LEFT_WITHOUT_BEING_SEEN);

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Autowired private EncounterRepository encounterRepository;
    @Autowired private TestEntityManager em;

    private Organization organization;
    private Role doctorRole;
    private Site siteA;
    private Site siteB;
    private int sequence;

    /** One hospital with the people an encounter needs. */
    private record Site(Hospital hospital, Patient patient, Staff doctor, UserRoleHospitalAssignment assignment) { }

    @BeforeEach
    void setUp() {
        organization = em.persist(Organization.builder()
            .name("Visit Network").code("ORG-VN").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        doctorRole = em.persist(Role.builder().name("Doctor").code("ROLE_DOCTOR").description("Doctor role").build());
        siteA = site("A");
        siteB = site("B");

        // Hospital A, November: three visits (completed, in progress, on the month's first instant).
        encounter(siteA, EncounterStatus.COMPLETED, null, FROM.plusDays(3));
        encounter(siteA, EncounterStatus.IN_PROGRESS, "Douleur abdominale", FROM.plusDays(9));
        encounter(siteA, EncounterStatus.COMPLETED, null, FROM);
        // Hospital A, not visits: planned, cancelled, left unseen, a prescription's anchor.
        encounter(siteA, EncounterStatus.SCHEDULED, null, FROM.plusDays(4));
        encounter(siteA, EncounterStatus.CANCELLED, null, FROM.plusDays(5));
        encounter(siteA, EncounterStatus.LEFT_WITHOUT_BEING_SEEN, null, FROM.plusDays(6));
        encounter(siteA, EncounterStatus.COMPLETED, Encounter.PRESCRIPTION_ANCHOR_NOTE, FROM.plusDays(7));
        // Hospital A, outside the window: the last instant of October and the first of December.
        encounter(siteA, EncounterStatus.COMPLETED, null, FROM.minusSeconds(1));
        encounter(siteA, EncounterStatus.COMPLETED, null, TO);
        // Hospital B, November: five visits.
        for (int i = 0; i < 5; i++) {
            encounter(siteB, EncounterStatus.COMPLETED, null, FROM.plusDays(10 + i));
        }
        em.flush();
        em.clear();
    }

    @Test
    @DisplayName("the network read: each hospital's visits, most first, without the excluded rows")
    void perHospital() {
        List<HospitalVisitCount> rows = encounterRepository.countReceivedVisitsByHospital(FROM, TO, NOT_A_VISIT);

        assertThat(rows).extracting(HospitalVisitCount::getHospitalName)
            .containsExactly("Visit Hospital B", "Visit Hospital A");
        assertThat(rows).extracting(HospitalVisitCount::getTotal).containsExactly(5L, 3L);
        assertThat(rows.get(1).getHospitalId()).isEqualTo(siteA.hospital().getId());
    }

    @Test
    @DisplayName("one hospital's count holds none of another hospital's visits, and an unknown hospital counts none")
    void oneHospital() {
        assertThat(encounterRepository.countReceivedVisitsAtHospital(siteA.hospital().getId(), FROM, TO, NOT_A_VISIT))
            .isEqualTo(3);
        assertThat(encounterRepository.countReceivedVisitsAtHospital(siteB.hospital().getId(), FROM, TO, NOT_A_VISIT))
            .isEqualTo(5);
        assertThat(encounterRepository.countReceivedVisitsAtHospital(UUID.randomUUID(), FROM, TO, NOT_A_VISIT))
            .isZero();
    }

    @Test
    @DisplayName("a period with no visit lists no hospital")
    void emptyPeriod() {
        assertThat(encounterRepository.countReceivedVisitsByHospital(FROM.minusYears(2), TO.minusYears(2), NOT_A_VISIT))
            .isEmpty();
    }

    private Site site(String tag) {
        Hospital hospital = em.persist(Hospital.builder()
            .name("Visit Hospital " + tag).code("HV" + tag)
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+2265550" + (tag.equals("A") ? 1 : 2)).email("hv" + tag.toLowerCase() + "@hospital.test")
            .organization(organization).build());
        User doctor = em.persist(user("doctor" + tag));
        UserRoleHospitalAssignment assignment = em.persist(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-HV" + tag).description("Doctor assignment")
            .user(doctor).hospital(hospital).role(doctorRole)
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
        Staff staff = em.persist(Staff.builder()
            .user(doctor).hospital(hospital).assignment(assignment)
            .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-HV" + tag).name("Dr. " + tag).active(true).build());
        User patientUser = em.persist(user("patient" + tag));
        Patient patient = em.persist(Patient.builder()
            .firstName("Test").lastName("Patient " + tag).dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F")
            .address("Patient address").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary("+2267800000" + (tag.equals("A") ? 3 : 4)).email("p" + tag.toLowerCase() + "@patient.test")
            .organizationId(organization.getId()).hospitalId(hospital.getId()).user(patientUser).build());
        return new Site(hospital, patient, staff, assignment);
    }

    private void encounter(Site site, EncounterStatus status, String notes, LocalDateTime at) {
        sequence++;
        em.persist(Encounter.builder()
            .patient(site.patient()).staff(site.doctor()).hospital(site.hospital()).assignment(site.assignment())
            .encounterType(EncounterType.CONSULTATION).encounterDate(at)
            .status(status).notes(notes)
            .code("ENC-HV-" + sequence + "-" + UUID.randomUUID().toString().substring(0, 6)).build());
    }

    private static User user(String prefix) {
        return User.builder()
            .username(prefix + "-hv").passwordHash("hashed-password")
            .email(prefix + "@visits.test").firstName(prefix + "FN").lastName("User")
            .phoneNumber("+22676" + String.format("%06d", Math.abs(prefix.hashCode() % 1000000))).isActive(true).build();
    }
}
