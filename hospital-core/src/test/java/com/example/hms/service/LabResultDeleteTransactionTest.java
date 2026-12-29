package com.example.hms.service;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.service.lab.LabOrderDuplicateCheck;
import com.example.hms.service.lab.LabOrderRoutingNotifier;
import com.example.hms.service.lab.LabResultEntryGuard;
import com.example.hms.service.lab.LabResultReleaseNotifier;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TransactionRequiredException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * QA D6900 (r95, regression of D6504): deleting an unreleased lab result answered 500 and deleted nothing.
 *
 * <p>The delete locks the order row ({@code findWithLockById}, {@code PESSIMISTIC_WRITE}) before the result goes,
 * and a locking query needs a transaction; the method had none. The unit tests mock the repositories, so no
 * transaction is ever asked for and they stayed green. Here the service is the Spring bean, called through its
 * proxy on H2 with NO surrounding test transaction ({@code NOT_SUPPORTED}): the only transaction there can be is
 * the one the method's own annotation opens, and the lock and the status step back run in it.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({LabResultServiceImpl.class, EncryptionKeyHolder.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("D6900: deleting an unreleased lab result runs in a transaction, through the service proxy")
class LabResultDeleteTransactionTest {

    @Autowired private LabResultService service;
    @Autowired private LabResultRepository results;
    @Autowired private LabOrderRepository orders;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager entityManager;

    @MockitoBean private LabResultEntryGuard labResultEntryGuard;
    @MockitoBean private LabResultMapper labResultMapper;
    @MockitoBean private RoleValidator roleValidator;
    @MockitoBean private AuthService authService;
    @MockitoBean private InstrumentOutboxService instrumentOutboxService;
    @MockitoBean private CriticalValueNotificationService criticalValueNotificationService;
    @MockitoBean private CrossHospitalReachRecorder reachRecorder;
    @MockitoBean private RecordAccessPolicy recordAccessPolicy;
    @MockitoBean private LabOrderRoutingNotifier routingNotifier;
    @MockitoBean private AuditEventLogService auditEventLogService;
    @MockitoBean private LabOrderDuplicateCheck labOrderDuplicateCheck;
    @MockitoBean private InBasketService inBasketService;
    @MockitoBean private LabResultReleaseNotifier releaseNotifier;
    @MockitoBean private LabQcReleaseGate qcReleaseGate;
    @MockitoBean private com.example.hms.service.notification.UrgentOrderNotices urgentOrderNotices;
    /** R116-P2-02: the reflex cancel collaborator; the delete never reaches it. */
    @MockitoBean private com.example.hms.service.LabOrderService labOrderService;

    private UUID hospitalId;
    private final UUID orderId = UUID.randomUUID();
    private final UUID resultId = UUID.randomUUID();

    @BeforeEach
    void seed() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        int digits = Math.abs(tag.hashCode() % 1000000);
        tx().executeWithoutResult(status -> {
            Organization organization = Organization.builder()
                .name("D6900 Network " + tag).code("ORG-" + tag).type(OrganizationType.HOSPITAL_CHAIN).active(true)
                .build();
            entityManager.persist(organization);
            Hospital hospital = Hospital.builder()
                .name("D6900 Hospital " + tag).code("H-" + tag).city("Ouagadougou").country("Burkina Faso")
                .address("1 Main St").phoneNumber("+226555" + digits).email(tag + "@hospital.test")
                .organization(organization).build();
            entityManager.persist(hospital);
            Role role = Role.builder().name("Lab " + tag).code("ROLE_LAB_" + tag).description("Lab").build();
            entityManager.persist(role);
            User labUser = User.builder()
                .username("lab-" + tag).passwordHash("hashed-password").email("lab-" + tag + "@d6900.test")
                .firstName("Lab").lastName("User").phoneNumber("+22677" + digits).isActive(true).build();
            entityManager.persist(labUser);
            UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
                .assignmentCode("ASSIGN-" + tag).description("Lab assignment").user(labUser).hospital(hospital)
                .role(role).startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build();
            entityManager.persist(assignment);
            Staff staff = Staff.builder()
                .user(labUser).hospital(hospital).assignment(assignment).jobTitle(JobTitle.PHYSICIAN)
                .employmentType(EmploymentType.FULL_TIME).licenseNumber("LIC-" + tag).name("Dr. Lab").active(true)
                .build();
            entityManager.persist(staff);
            User patientUser = User.builder()
                .username("patient-" + tag).passwordHash("hashed-password").email("pu-" + tag + "@d6900.test")
                .firstName("Awa").lastName("Kabore").phoneNumber("+22676" + digits).isActive(true).build();
            entityManager.persist(patientUser);
            Patient patient = Patient.builder()
                .firstName("Awa").lastName("Kabore").dateOfBirth(LocalDate.of(1990, 6, 15)).gender("F")
                .address("Patient address").city("Ouagadougou").country("Burkina Faso")
                .phoneNumberPrimary("+22678" + digits).email("p-" + tag + "@d6900.test")
                .organizationId(organization.getId()).hospitalId(hospital.getId()).user(patientUser).build();
            entityManager.persist(patient);
            LabTestDefinition definition = LabTestDefinition.builder()
                .testCode("D69" + tag).name("Glucose " + tag).active(true).build();
            definition.setHospital(hospital);
            entityManager.persist(definition);
            entityManager.flush();
            hospitalId = hospital.getId();
            // The order and its result as the laboratory left them: one unreleased result, the order at RESULTED,
            // no specimen recorded. Native rows: the entities' own write-time checks are not what is under test.
            entityManager.createNativeQuery("""
                INSERT INTO lab.lab_orders (id, hospital_id, patient_id, lab_test_definition_id, ordering_staff_id,
                    assignment_id, status, order_datetime, priority, clinical_indication, order_channel,
                    documentation_shared_with_lab, standing_order, created_at, updated_at)
                VALUES (:id, :h, :p, :t, :s, :a, 'RESULTED', CURRENT_TIMESTAMP, 'ROUTINE', 'D6900', 'PORTAL',
                    false, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """).setParameter("id", orderId).setParameter("h", hospital.getId())
                .setParameter("p", patient.getId()).setParameter("t", definition.getId())
                .setParameter("s", staff.getId()).setParameter("a", assignment.getId()).executeUpdate();
            entityManager.createNativeQuery("""
                INSERT INTO lab.lab_results (id, lab_order_id, result_value, result_date, actor_type, acknowledged,
                    critical_escalation_level, critical_backlog, released, created_at, updated_at)
                VALUES (:id, :o, '5.2', CURRENT_TIMESTAMP, 'SYSTEM', false, 0, false, false,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """).setParameter("id", resultId).setParameter("o", orderId).executeUpdate();
        });
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
    }

    @AfterEach
    void cleanUp() {
        tx().executeWithoutResult(status -> {
            entityManager.createNativeQuery("DELETE FROM lab.lab_results WHERE lab_order_id = :o")
                .setParameter("o", orderId).executeUpdate();
            entityManager.createNativeQuery("DELETE FROM lab.lab_orders WHERE id = :o")
                .setParameter("o", orderId).executeUpdate();
        });
    }

    @Test
    @DisplayName("the delete succeeds and the order steps back to ORDERED (no result, no specimen left)")
    void deletingAnUnreleasedResultSucceedsAndMovesTheOrderBack() {
        assertThat(AopUtils.isAopProxy(service)).as("the call goes through the Spring proxy").isTrue();

        service.deleteLabResult(resultId, Locale.FRENCH);

        assertThat(results.findById(resultId)).as("the result is gone").isEmpty();
        assertThat(orders.findStatusById(orderId)).as("the order follows what is left on it")
            .isEqualTo(LabOrderStatus.ORDERED);
    }

    @Test
    @DisplayName("the environment is honest: the lock finder outside a transaction is refused")
    void theLockFinderNeedsATransactionHere() {
        assertThatThrownBy(() -> orders.findWithLockById(orderId))
            .hasRootCauseInstanceOf(TransactionRequiredException.class);
    }

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }
}
