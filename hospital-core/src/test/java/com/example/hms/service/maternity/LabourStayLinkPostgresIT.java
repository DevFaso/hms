package com.example.hms.service.maternity;

import com.example.hms.HmsApplication;
import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.LaborStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LaborEpisodeRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.LaborService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-38 on a real PostgreSQL, with the migrations applied: the link between a labour episode and its stay
 * as it is persisted, in both orders (the admission first, or the episode first), and the stay's visit as the
 * query finds it.
 */
@Testcontainers
@SpringBootTest(classes = HmsApplication.class)
@ActiveProfiles("test")
@DisplayName("R97-38: the labour episode names its stay, and the stay's visit is found in scope")
class LabourStayLinkPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_labour")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private final AtomicInteger sequence = new AtomicInteger();

    @Autowired private LabourStayLink link;
    @Autowired private LaborService labour;
    @Autowired private OrganizationRepository organizations;
    @Autowired private HospitalRepository hospitals;
    @Autowired private RoleRepository roles;
    @Autowired private UserRepository users;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private StaffRepository staffRows;
    @Autowired private PatientRepository patients;
    @Autowired private AdmissionRepository admissions;
    @Autowired private LaborEpisodeRepository episodes;
    @Autowired private EncounterRepository encounters;

    private Organization organization;
    private Hospital hospital;
    private Staff staff;
    private Patient mother;

    private String unique() {
        return UUID.randomUUID().toString().substring(0, 8) + sequence.incrementAndGet();
    }

    private User user(String tag) {
        String id = unique();
        return users.save(User.builder().username(tag + id).passwordHash("x").email(tag + id + "@test.local")
            .firstName("Labour").lastName(tag).phoneNumber("+22670" + id).isActive(true).build());
    }

    private Hospital hospital(String name) {
        return hospitals.save(Hospital.builder().name(name).code("HLB" + unique())
            .city("Ville").country("Pays").address("1 Main St")
            .phoneNumber("+226558" + unique()).email("lab" + unique() + "@hospital.test")
            .organization(organization).build());
    }

    private Staff staffAt(Hospital at) {
        Role midwife = roles.findByCode("ROLE_MIDWIFE").orElseGet(() -> roles.save(
            Role.builder().name("Midwife").code("ROLE_MIDWIFE").description("Midwife role").build()));
        User midwifeUser = user("midwife");
        UserRoleHospitalAssignment held = assignments.save(UserRoleHospitalAssignment.builder().user(midwifeUser)
            .hospital(at).role(midwife).active(true).assignmentCode("A" + unique()).description("Ward assignment")
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).build());
        return staffRows.save(Staff.builder().user(midwifeUser).hospital(at).assignment(held)
            .employmentType(EmploymentType.FULL_TIME).jobTitle(com.example.hms.enums.JobTitle.NURSE)
            .licenseNumber("LIC-" + unique()).name("Labour Midwife").active(true).build());
    }

    @BeforeEach
    void setUp() {
        organization = organizations.save(Organization.builder().name("Labour Network")
            .code("ORG-LAB-" + unique()).type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = hospital("Labour Hospital");
        staff = staffAt(hospital);
        mother = patients.save(Patient.builder().firstName("Awa").lastName("Labour")
            .dateOfBirth(LocalDate.now().minusYears(28)).gender("F").address("Patient address")
            .city("Ville").country("Pays").phoneNumberPrimary("+22678" + unique())
            .email("al" + unique() + "@patient.test").organizationId(organization.getId())
            .hospitalId(hospital.getId()).user(user("patient")).build());
    }

    private Admission labourStay() {
        Admission stay = new Admission();
        stay.setPatient(mother);
        stay.setHospital(hospital);
        stay.setAdmittingProvider(staff);
        stay.setAdmissionType(AdmissionType.LABOR_DELIVERY);
        stay.setStatus(AdmissionStatus.ACTIVE);
        stay.setAcuityLevel(AcuityLevel.values()[0]);
        stay.setAdmissionDateTime(LocalDateTime.now());
        stay.setChiefComplaint("Labour");
        return admissions.save(stay);
    }

    private LaborEpisode activeEpisode(UUID stayId) {
        LaborEpisode episode = new LaborEpisode();
        episode.setPatient(mother);
        episode.setHospital(hospital);
        episode.setAdmittedAt(LocalDateTime.now());
        episode.setStatus(LaborStatus.ACTIVE);
        episode.setAdmissionId(stayId);
        return episodes.save(episode);
    }

    private Encounter visitOf(Admission stay, Hospital at, Staff by, EncounterType type, LocalDateTime when) {
        Encounter visit = Encounter.builder().patient(mother).staff(by).hospital(at).assignment(by.getAssignment())
            .encounterType(type).encounterDate(when).code("ENC-" + unique()).build();
        visit.setAdmissionId(stay.getId());
        return encounters.save(visit);
    }

    /** Admission then episode: what an episode opened now names is her one open labour stay, as stored. */
    @Test
    void theEpisodeOpenedAfterTheAdmissionNamesThatStay() {
        Admission stay = labourStay();

        UUID named = link.openLabourStayOf(mother.getId(), hospital.getId()).orElseThrow();
        LaborEpisode episode = activeEpisode(named);

        assertThat(named).isEqualTo(stay.getId());
        assertThat(episodes.findById(episode.getId()).orElseThrow().getAdmissionId()).isEqualTo(stay.getId());
    }

    /** Episode then admission: the admission writes itself on her active episode, once; a later one never replaces it. */
    @Test
    void theAdmissionAfterTheEpisodeIsWrittenOnItAndNeverReplaced() {
        LaborEpisode episode = activeEpisode(null);
        Admission stay = labourStay();

        labour.linkActiveEpisodeToStay(mother.getId(), hospital.getId(), stay.getId());

        assertThat(episodes.findById(episode.getId()).orElseThrow().getAdmissionId()).isEqualTo(stay.getId());

        labour.linkActiveEpisodeToStay(mother.getId(), hospital.getId(), UUID.randomUUID());
        assertThat(episodes.findById(episode.getId()).orElseThrow().getAdmissionId()).isEqualTo(stay.getId());
    }

    /** The stay's visit is the inpatient one, even when a newer visit of another type carries the same stay. */
    @Test
    void aNewerVisitOfAnotherTypeIsNeverTakenForTheStayVisit() {
        Admission stay = labourStay();
        Encounter inpatient = visitOf(stay, hospital, staff, EncounterType.INPATIENT, LocalDateTime.now().minusHours(3));
        visitOf(stay, hospital, staff, EncounterType.CONSULTATION, LocalDateTime.now().minusHours(1));
        DeliveryRecord delivery = DeliveryRecord.builder().patient(mother).hospital(hospital).build();

        assertThat(link.stayEncounterOf(delivery, stay.getId())).map(Encounter::getId).contains(inpatient.getId());
    }

    /** The hospital is part of the question: an inpatient visit stored at another hospital is not the answer. */
    @Test
    void aVisitOfAnotherHospitalIsNeverTheStayVisit() {
        Admission stay = labourStay();
        Hospital other = hospital("Other Hospital");
        visitOf(stay, other, staffAt(other), EncounterType.INPATIENT, LocalDateTime.now().minusHours(1));
        DeliveryRecord delivery = DeliveryRecord.builder().patient(mother).hospital(hospital).build();

        assertThat(link.stayEncounterOf(delivery, stay.getId())).isEmpty();
    }
}
