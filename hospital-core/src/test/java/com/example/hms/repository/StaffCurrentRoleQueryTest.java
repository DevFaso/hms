package com.example.hms.repository;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The staff of a hospital who are told of its events, offered for new work or counted as active hold a current
 * role there. A role that was switched off leaves the staff record and the account as they were, so each of these
 * queries has to look at the role itself. Pinned against a real database.
 */
@TenantScopedDataJpaTest
class StaffCurrentRoleQueryTest {

    private static final String NURSE = "ROLE_NURSE";
    private static final String DOCTOR = "ROLE_DOCTOR";

    @Autowired private StaffRepository staffRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;

    private final AtomicInteger sequence = new AtomicInteger();

    private Hospital hospital;
    private Hospital elsewhere;
    private Department ward;
    private Role nurseRole;
    private Role doctorRole;
    /** A nurse whose role is current. */
    private Staff current;
    /** A nurse whose role here was ended: the staff record and the account are still switched on. */
    private Staff ended;
    /** Registered as a nurse, a role since ended, and holding a current doctor's role at the same hospital. */
    private Staff nowDoctor;
    /** A doctor whose role is current. */
    private Staff doctor;
    /** A doctor whose role here was ended. */
    private Staff endedDoctor;

    @BeforeEach
    void seed() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        hospital = hospitalRepository.save(Hospital.builder().name("Hopital R").code("CUR" + nextId()).build());
        elsewhere = hospitalRepository.save(Hospital.builder().name("Hopital S").code("CUR" + nextId()).build());
        nurseRole = role(NURSE);
        doctorRole = role(DOCTOR);
        UserRoleHospitalAssignment owner = assignment(user("own"), hospital, nurseRole, true);
        ward = departmentRepository.save(Department.builder()
            .hospital(hospital).assignment(owner).name("Salle").code("D" + nextId()).build());

        current = staff(nurseRole, true);
        ended = staff(nurseRole, false);
        nowDoctor = staff(nurseRole, false);
        assignment(nowDoctor.getUser(), hospital, doctorRole, true);
        doctor = staff(doctorRole, true);
        endedDoctor = staff(doctorRole, false);
        // A current role of the same name at another hospital gives nothing here.
        assignment(ended.getUser(), elsewhere, nurseRole, true);
        HospitalContextHolder.clear();
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("the holders of a role at a hospital are the people whose role there is current")
    void recipientsNeedACurrentRoleAtTheHospital() {
        assertThat(staffRepository.findActiveUsernamesByHospitalAndRole(hospital.getId(), NURSE))
            .containsExactly(username(current));
        assertThat(staffRepository.findActiveUsernamesByHospitalAndRole(hospital.getId(), DOCTOR))
            .containsExactlyInAnyOrder(username(doctor), username(nowDoctor));
    }

    @Test
    @DisplayName("the holders of a role in a department are the people whose role is current")
    void departmentRecipientsNeedACurrentRole() {
        assertThat(staffRepository.findActiveUsernamesByHospitalDepartmentAndRole(hospital.getId(), ward.getId(), NURSE))
            .containsExactly(username(current));
        assertThat(staffRepository.findActiveUsernamesByHospitalDepartmentAndRole(hospital.getId(), ward.getId(), DOCTOR))
            .containsExactlyInAnyOrder(username(doctor), username(nowDoctor));
    }

    @Test
    @DisplayName("a role switched back on is a current role again")
    void aRestoredRoleCountsAgain() {
        UserRoleHospitalAssignment restored = ended.getAssignment();
        restored.setActive(true);
        assignmentRepository.saveAndFlush(restored);

        assertThat(staffRepository.findActiveUsernamesByHospitalAndRole(hospital.getId(), NURSE))
            .containsExactlyInAnyOrder(username(current), username(ended));
    }

    @Test
    @DisplayName("the active staff list and its counts leave out a staff record whose role was ended")
    void activeStaffHaveACurrentRole() {
        assertThat(staffRepository.findByHospitalIdAndActiveTrueExcludingDeletedUsers(
                hospital.getId(), PageRequest.of(0, 20)).getContent())
            .extracting(Staff::getId)
            .containsExactlyInAnyOrder(current.getId(), doctor.getId());
        assertThat(staffRepository.countActiveByHospitalId(hospital.getId())).isEqualTo(2);
        assertThat(staffRepository.countActiveNonAdministratorsByHospitalId(hospital.getId())).isEqualTo(2);
    }

    @Test
    @DisplayName("the providers offered for new work have a current role")
    void providersOfferedHaveACurrentRole() {
        assertThat(staffRepository.findActiveProvidersByHospitalAndDepartment(hospital.getId(), ward.getId()))
            .extracting(Staff::getId)
            .containsExactlyInAnyOrder(current.getId(), doctor.getId());
        assertThat(staffRepository.findLabStaffByHospitalId(hospital.getId(), List.of(NURSE, DOCTOR),
                PageRequest.of(0, 20)).getContent())
            .extracting(Staff::getId)
            .containsExactlyInAnyOrder(current.getId(), doctor.getId());
    }

    @Test
    @DisplayName("a department whose only providers had their role ended has nobody to book")
    void aDepartmentOfEndedRolesHasNoProvider() {
        Department left = departmentRepository.save(Department.builder()
            .hospital(hospital).assignment(current.getAssignment()).name("Annexe").code("D" + nextId()).build());
        endedDoctor.setDepartment(left);
        staffRepository.saveAndFlush(endedDoctor);

        assertThat(staffRepository.findDepartmentIdsWithActiveProviders(hospital.getId()))
            .containsExactly(ward.getId());
    }

    @Test
    @DisplayName("a staff member looked up by name for new work has a current role")
    void lookupByNameNeedsACurrentRole() {
        assertThat(staffRepository.findActiveByHospitalAndRoleAndIdentifier(
                hospital.getId(), DOCTOR, username(doctor)))
            .extracting(Staff::getId).containsExactly(doctor.getId());
        assertThat(staffRepository.findActiveByHospitalAndRoleAndIdentifier(
                hospital.getId(), DOCTOR, username(endedDoctor))).isEmpty();
        assertThat(staffRepository.findActiveByHospitalAndRoleAndIdentifier(
                hospital.getId(), null, username(ended))).isEmpty();
    }

    private static String username(Staff staff) {
        return staff.getUser().getUsername();
    }

    private Role role(String code) {
        return roleRepository.findByCode(code).orElseGet(() -> roleRepository.save(Role.builder()
            .name(code + " " + nextId()).code(code).description("current role").build()));
    }

    private UserRoleHospitalAssignment assignment(User user, Hospital at, Role role, boolean active) {
        return assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId())
            .user(user)
            .hospital(at)
            .role(role)
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(active)
            .build());
    }

    private Staff staff(Role role, boolean roleCurrent) {
        User user = user("st");
        return staffRepository.save(Staff.builder()
            .user(user)
            .hospital(hospital)
            .department(ward)
            .assignment(assignment(user, hospital, role, roleCurrent))
            .jobTitle(JobTitle.NURSE)
            .employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId())
            .name("Staff " + user.getLastName())
            .active(true)
            .build());
    }

    private User user(String prefix) {
        String suffix = nextId();
        return userRepository.save(User.builder()
            .username(prefix + suffix)
            .passwordHash("hashed-password")
            .email(prefix + suffix + "@current.test")
            .firstName(prefix)
            .lastName("User" + suffix)
            .phoneNumber("+22675" + suffix)
            .isActive(true)
            .build());
    }

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }
}
