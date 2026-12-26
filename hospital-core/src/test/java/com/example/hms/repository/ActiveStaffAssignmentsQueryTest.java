package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1734 and #1746: an account's working (staff) assignments at one hospital are read by the query, never
 * every hospital's filtered in memory; a patient role, stored as ROLE_PATIENT or as PATIENT, is never one of them.
 * Every name is fictional.
 */
@TenantScopedDataJpaTest
class ActiveStaffAssignmentsQueryTest {

    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private EntityManager entityManager;

    private final AtomicInteger sequence = new AtomicInteger();

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("only active, non-patient assignments at that hospital: ROLE_PATIENT and PATIENT are both left out")
    void patientRolesAndOtherHospitalsAreLeftOut() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital here = hospitalRepository.save(Hospital.builder().name("Hopital FICTIF A").code("ASA" + nextId()).build());
        Hospital elsewhere = hospitalRepository.save(Hospital.builder().name("Hopital FICTIF B").code("ASB" + nextId()).build());
        User user = user();
        UserRoleHospitalAssignment nurse = assignment(user, role("ROLE_NURSE"), here, true);
        assignment(user, role("ROLE_PATIENT"), here, true);
        assignment(user, role("PATIENT"), here, true);
        assignment(user, role("ROLE_DOCTOR"), here, false);
        assignment(user, role("ROLE_DOCTOR"), elsewhere, true);
        entityManager.flush();
        entityManager.clear();
        HospitalContextHolder.clear();

        assertThat(assignmentRepository.findActiveStaffAssignments(user.getId(), here.getId()))
            .extracting(UserRoleHospitalAssignment::getId)
            .containsExactly(nurse.getId());
    }

    @Test
    @DisplayName("the staff picker lists no account whose only roles here are ROLE_PATIENT or PATIENT")
    void thePickerListsNoPatientOnlyAccount() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital here = hospitalRepository.save(Hospital.builder().name("Hopital FICTIF C").code("ASC" + nextId()).build());
        User staffMember = user();
        User prefixedPatient = user();
        User barePatient = user();
        assignment(staffMember, role("ROLE_NURSE"), here, true);
        assignment(staffMember, role("PATIENT"), here, true);
        assignment(prefixedPatient, role("ROLE_PATIENT"), here, true);
        assignment(barePatient, role("PATIENT"), here, true);
        entityManager.flush();
        entityManager.clear();
        HospitalContextHolder.clear();

        assertThat(assignmentRepository.findStaffEligibleUsers(here.getId()))
            .extracting(User::getId)
            .containsExactly(staffMember.getId());
    }

    private Role role(String code) {
        return roleRepository.findByCode(code).orElseGet(() -> roleRepository.save(Role.builder()
            .name(code + " " + nextId()).code(code).description("fictif").build()));
    }

    private UserRoleHospitalAssignment assignment(User user, Role role, Hospital at, boolean active) {
        return assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId()).user(user).hospital(at).role(role)
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(active).build());
    }

    private User user() {
        String suffix = nextId();
        return userRepository.save(User.builder()
            .username("fictif" + suffix)
            .passwordHash("not-a-real-hash")
            .email("fictif" + suffix + "@example.test")
            .firstName("Essai")
            .lastName("FICTIF" + suffix)
            .phoneNumber("+226000" + suffix)
            .isActive(true)
            .build());
    }

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }
}
