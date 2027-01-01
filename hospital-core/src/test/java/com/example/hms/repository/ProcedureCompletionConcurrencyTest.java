package com.example.hms.repository;

import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.enums.ProcedureUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.payload.dto.procedure.ProcedureOrderUpdateDTO;
import com.example.hms.service.impl.ProcedureOrderServiceImpl;
import com.example.hms.utility.RoleValidator;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.mock;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
@Import(com.example.hms.security.EncryptionKeyHolder.class)
// The rows are committed: the database goes with this class, so a class sharing the slice starts empty.
@org.springframework.test.annotation.DirtiesContext(
    classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ProcedureCompletionConcurrencyTest {
    @Autowired private TestEntityManager em;
    @Autowired private ProcedureOrderRepository orders;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    void overlappingCompletionsPreserveTheWinningNote() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        UUID id = tx.execute(status -> createOrder());
        var service = new ProcedureOrderServiceImpl(orders, null, null, null, mock(EncounterRepository.class),
            mock(RoleValidator.class), null, null, null, null);
        CyclicBarrier started = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> complete(tx, started, service, id, "First note"));
            var second = pool.submit(() -> complete(tx, started, service, id, "Second note"));
            String left = first.get(20, TimeUnit.SECONDS);
            String right = second.get(20, TimeUnit.SECONDS);
            assertThat(left == null).isNotEqualTo(right == null);
            ProcedureOrder saved = orders.findById(id).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(ProcedureOrderStatus.COMPLETED);
            assertThat(saved.getOperativeNote()).isEqualTo(left == null ? right : left);
        }
    }

    private static String complete(TransactionTemplate tx, CyclicBarrier started,
                                   ProcedureOrderServiceImpl service, UUID id, String note) {
        try {
            return tx.execute(status -> {
                try {
                    started.await(10, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
                return service.updateProcedureOrder(id, ProcedureOrderUpdateDTO.builder()
                    .status(ProcedureOrderStatus.COMPLETED).procedureConfirmed(true)
                    .operativeNote(note).build()).getOperativeNote();
            });
        } catch (BusinessException locked) {
            assertThat(locked.getMessageKey()).isEqualTo("procedureOrder.completed.locked");
            return null;
        }
    }

    private static String mailbox() {
        return UUID.randomUUID() + "@example.test";
    }

    private static String contact() {
        return String.format(java.util.Locale.ROOT, "+22600%06d",
            java.util.concurrent.ThreadLocalRandom.current().nextInt(1000000));
    }

    private static User user(String prefix) {
        return User.builder().username(prefix + "-procedure").passwordHash("fixture")
            .email(mailbox()).firstName(prefix).lastName("Fixture")
            .phoneNumber(contact()).isActive(true).build();
    }

    private UUID createOrder() {
        Organization organization = em.persist(Organization.builder()
                .name("Procedure Network").code("ORG-PROC").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        Hospital hospital = em.persist(Hospital.builder()
                .name("Procedure Hospital").code("PROC1")
                .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
                .phoneNumber(contact()).email(mailbox())
                .organization(organization).build());
        Role doctorRole = em.persist(Role.builder().name("Doctor").code("ROLE_DOCTOR").description("Doctor role").build());
        User doctor = em.persist(user("doctor"));
        UserRoleHospitalAssignment doctorAssignment = em.persist(UserRoleHospitalAssignment.builder()
                .assignmentCode("ASSIGN-PROC").description("Doctor assignment")
                .user(doctor).hospital(hospital).role(doctorRole)
                .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
        Staff doctorStaff = em.persist(Staff.builder()
                .user(doctor).hospital(hospital).assignment(doctorAssignment)
                .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME)
                .licenseNumber("LIC-PROC").name("Dr. Procedure").active(true).build());
        User patientUser = em.persist(user("patient"));
        Patient patient = em.persist(Patient.builder()
                .firstName("Test").lastName("Fixture").dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F")
                .address("Patient address").city("Ouagadougou").country("Burkina Faso")
                .phoneNumberPrimary(contact()).email(mailbox())
                .organizationId(organization.getId()).hospitalId(hospital.getId()).user(patientUser).build());
        return em.persistAndFlush(ProcedureOrder.builder().patient(patient).hospital(hospital)
            .orderingProvider(doctorStaff).procedureName("Procedure").indication("Test")
            .urgency(ProcedureUrgency.ROUTINE).status(ProcedureOrderStatus.IN_PROGRESS).build()).getId();
    }
}
