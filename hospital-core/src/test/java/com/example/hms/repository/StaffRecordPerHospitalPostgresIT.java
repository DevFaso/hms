package com.example.hms.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.service.support.StaffRecords;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Review of #1772, on PostgreSQL built by Liquibase (V743): a person has one staff record per hospital, and what reads
 * an account, or a record's account, still answers once.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
class StaffRecordPerHospitalPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_staff_record")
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

    @Autowired private StaffRepository staff;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private UUID hospitalA;
    private UUID hospitalB;
    private UUID person;
    private UUID atA;
    private UUID atB;

    @BeforeEach
    void seed() {
        hospitalA = hospital();
        hospitalB = hospital();
        person = account();
        atA = record(person, hospitalA, "LIC-" + tag(person), 2);
        atB = record(person, hospitalB, "LIC-" + tag(person), 1);
    }

    private static String tag(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** Rows whose foreign keys say nothing here are written with the constraint triggers off. */
    private void seeded(Runnable inserts) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            inserts.run();
        });
    }

    private UUID hospital() {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at)
            VALUES (?, ?, ?, true, now(), now())
            """, id, "REC-" + tag(id), "Hopital " + tag(id)));
        return id;
    }

    private UUID account() {
        User user = User.builder().username("fiche" + tag(UUID.randomUUID())).passwordHash("hash")
            .firstName("Fiche").lastName("Test").isActive(true).build();
        return users.saveAndFlush(user).getId();
    }

    private UUID record(UUID user, UUID hospital, String licence, int daysAgo) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, license_number, active,
                employment_type, job_title, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, true, 'FULL_TIME', 'DOCTOR', now() - make_interval(days => ?), now())
            """, id, user, hospital, UUID.randomUUID(), licence, daysAgo));
        return id;
    }

    @Test
    @DisplayName("one record per hospital: a second hospital is accepted, a second record at the same one is not")
    void oneRecordPerHospital() {
        assertThat(staff.findByUserId(person)).extracting(Staff::getId).containsExactlyInAnyOrder(atA, atB);

        assertThatThrownBy(() -> record(person, hospitalA, null, 0))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_staff_user_hospital");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname = 'hospital' "
            + "AND indexname IN ('uq_staff_user_id', 'uq_staff_user')", Integer.class)).isZero();
    }

    @Test
    @DisplayName("each hospital finds its own record, and the licence, the same on both, names one person")
    void eachHospitalFindsItsOwn() {
        assertThat(StaffRecords.at(staff, person, hospitalA)).map(Staff::getId).contains(atA);
        assertThat(StaffRecords.at(staff, person, hospitalB)).map(Staff::getId).contains(atB);
        assertThat(StaffRecords.at(staff, person, null)).map(Staff::getId).contains(atA);
        String licence = "LIC-" + tag(person);
        assertThat(staff.findUserIdByLicense(licence)).contains(person);
        assertThat(staff.existsByLicenseNumberAndUserIdNot(licence, person)).isFalse();
        assertThat(staff.existsByLicenseNumberAndUserIdNot(licence, UUID.randomUUID())).isTrue();
    }

    @Test
    @DisplayName("the account read alone, in the directory or through one of its records is one account, with both records")
    void theAccountIsStillOne() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            User account = users.findByIdWithRolesAndProfiles(person).orElseThrow();
            assertThat(account.getStaffRecords()).extracting(Staff::getId).containsExactlyInAnyOrder(atA, atB);
        });
        assertThat(users.findAllPaged(false, false, false, UserRepository.DIRECTORY_UNSCOPED, PageRequest.of(0, 200))
            .getContent()).extracting(User::getId).filteredOn(person::equals).hasSize(1);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            assertThat(staff.findById(atB).orElseThrow().getUser().getId()).isEqualTo(person));
    }
}
