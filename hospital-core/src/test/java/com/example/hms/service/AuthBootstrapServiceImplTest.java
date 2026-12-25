package com.example.hms.service;

import com.example.hms.enums.FacilityType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.SessionBootstrapResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthBootstrapServiceImpl")
class AuthBootstrapServiceImplTest {

    @Mock private UserRepository userRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;

    @InjectMocks
    private AuthBootstrapServiceImpl service;

    private static final UUID USER_ID      = UUID.randomUUID();
    private static final UUID HOSPITAL_ID  = UUID.randomUUID();
    private static final UUID STAFF_ID     = UUID.randomUUID();
    private static final UUID DEPT_ID      = UUID.randomUUID();
    private static final UUID PATIENT_ID   = UUID.randomUUID();

    private User staffUser;
    private Hospital hospital;
    private Staff staff;
    private Department department;

    @BeforeEach
    void setUp() {
        StaticMessageSource messageSource = new StaticMessageSource();
        String userNotFoundByUsername = "User not found with username: {0}";
        messageSource.addMessage("user.notFoundByUsername", Locale.ENGLISH, userNotFoundByUsername);
        messageSource.addMessage("user.notFoundByUsername", Locale.getDefault(), userNotFoundByUsername);
        messageSource.addMessage("user.notFoundByUsername", LocaleContextHolder.getLocale(), userNotFoundByUsername);
        MessageUtil.setMessageSource(messageSource);

        hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("General Hospital");

        department = new Department();
        department.setId(DEPT_ID);
        department.setName("Cardiology");

        staffUser = User.builder()
                .username("john.doe")
                .email("john.doe@hms.test")
                .firstName("John")
                .lastName("Doe")
                .profileImageUrl("/api/uploads/john.png")
                .phoneNumber("+1000000001")
                .passwordHash("hashed")
                .authSource("internal")
                .build();
        staffUser.setId(USER_ID);

        staff = Staff.builder()
                .hospital(hospital)
                .department(department)
                .user(staffUser)
                .jobTitle(com.example.hms.enums.JobTitle.NURSE)
                .employmentType(com.example.hms.enums.EmploymentType.FULL_TIME)
                .build();
        staff.setId(STAFF_ID);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private TenantRoleAssignment activeAssignment(UUID hospitalId, String roleCode) {
        return new TenantRoleAssignment(hospitalId, UUID.randomUUID(), roleCode, roleCode, true,
            hospitalId == null ? null : FacilityType.HOSPITAL);
    }

    // ── tests ─────────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("resolveCurrentSession — staff user (internal auth)")
    class StaffInternalAuth {

        @Test
        @DisplayName("review of #1772: names the record of the primary hospital, and each of the session's")
        void namesARecordPerHospital() {
            Hospital second = new Hospital();
            second.setId(UUID.randomUUID());
            Staff elsewhere = Staff.builder().hospital(second).user(staffUser).build();
            elsewhere.setId(UUID.randomUUID());
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                activeAssignment(HOSPITAL_ID, "ROLE_NURSE"), activeAssignment(second.getId(), "ROLE_NURSE")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID)).thenReturn(List.of(elsewhere, staff));
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            assertThat(result.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(result.getStaffRecords()).containsExactlyInAnyOrder(
                new SessionBootstrapResponseDTO.StaffRecordRef(HOSPITAL_ID, STAFF_ID),
                new SessionBootstrapResponseDTO.StaffRecordRef(second.getId(), elsewhere.getId()));
        }

        @Test
        @DisplayName("returns full DTO with staff, hospital and role data")
        void returnsFullDtoForStaffUser() {
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_NURSE")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of(staff));
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            assertThat(result.getUserId()).isEqualTo(USER_ID);
            assertThat(result.getUsername()).isEqualTo("john.doe");
            assertThat(result.getEmail()).isEqualTo("john.doe@hms.test");
            assertThat(result.getFirstName()).isEqualTo("John");
            assertThat(result.getLastName()).isEqualTo("Doe");
            assertThat(result.getAuthSource()).isEqualTo("internal");
            assertThat(result.getRoles()).containsExactly("ROLE_NURSE");
            assertThat(result.isSuperAdmin()).isFalse();
            assertThat(result.isHospitalAdmin()).isFalse();
            assertThat(result.getPrimaryHospitalId()).isEqualTo(HOSPITAL_ID);
            assertThat(result.getPrimaryHospitalName()).isEqualTo("General Hospital");
            assertThat(result.getPermittedHospitalIds()).containsExactly(HOSPITAL_ID);
            assertThat(result.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(result.getStaffRoleCode()).isEqualTo("ROLE_NURSE");
            assertThat(result.getDepartmentId()).isEqualTo(DEPT_ID);
            assertThat(result.getDepartmentName()).isEqualTo("Cardiology");
            assertThat(result.getPatientId()).isNull();
            assertThat(result.getLastOidcLoginAt()).isNull();
        }

        @Test
        @DisplayName("does NOT update lastOidcLoginAt for internal-auth user")
        void doesNotUpdateOidcTimestampForInternalUser() {
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_NURSE")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            service.resolveCurrentSession("john.doe");

            verify(userRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — Keycloak (OIDC) user")
    class KeycloakUser {

        @Test
        @DisplayName("updates lastOidcLoginAt and returns keycloak authSource")
        void updatesLastOidcLoginAt() {
            staffUser.setAuthSource("keycloak");
            staffUser.setKeycloakSubject("kc-sub-abc");

            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_DOCTOR")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(captor.capture());
            assertThat(captor.getValue().getLastOidcLoginAt()).isNotNull();
            assertThat(captor.getValue().getLastOidcLoginAt().getOffset()).isEqualTo(ZoneOffset.UTC);

            assertThat(result.getAuthSource()).isEqualTo("keycloak");
            assertThat(result.getLastOidcLoginAt())
                    .isEqualTo(captor.getValue().getLastOidcLoginAt().toInstant());
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — patient user")
    class PatientUser {

        @Test
        @DisplayName("returns patientId when user has a patient profile")
        void returnsPatientIdWhenProfileExists() {
            Patient patient = Patient.builder()
                    .firstName("Jane")
                    .lastName("Doe")
                    .dateOfBirth(java.time.LocalDate.of(1990, 1, 1))
                    .phoneNumberPrimary("+1000000002")
                    .email("jane.doe@hms.test")
                    .build();
            patient.setId(PATIENT_ID);

            when(userRepository.findByUsername("jane.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_PATIENT")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.of(patient));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("jane.doe");

            assertThat(result.getPatientId()).isEqualTo(PATIENT_ID);
            assertThat(result.getStaffId()).isNull();
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — super admin")
    class SuperAdmin {

        @Test
        @DisplayName("sets superAdmin flag and isHospitalAdmin false")
        void setsSuperAdminFlag() {
            when(userRepository.findByUsername("superadmin")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_SUPER_ADMIN")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("superadmin");

            assertThat(result.isSuperAdmin()).isTrue();
            assertThat(result.isHospitalAdmin()).isFalse();
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — provider user")
    class ProviderUser {

        @Test
        @DisplayName("providerUser is the confinement rule: a pharmacist at a pharmacy is one; a hospital pharmacist, a patient registered at a lab, and a super-admin are not")
        void flagsAProviderUser() {
            UUID pharmacy = UUID.randomUUID();
            when(userRepository.findByUsername("pharm")).thenReturn(Optional.of(staffUser));
            when(staffRepository.findByUserId(USER_ID)).thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                new TenantRoleAssignment(pharmacy, null, "ROLE_PHARMACIST", "PHARMACIST", true, FacilityType.PHARMACY)));
            assertThat(service.resolveCurrentSession("pharm").isProviderUser()).isTrue();

            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                .thenReturn(List.of(activeAssignment(HOSPITAL_ID, "ROLE_PHARMACIST")));
            assertThat(service.resolveCurrentSession("pharm").isProviderUser()).isFalse();

            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                new TenantRoleAssignment(pharmacy, null, "ROLE_PATIENT", "PATIENT", true, FacilityType.LABORATORY)));
            assertThat(service.resolveCurrentSession("pharm").isProviderUser()).isFalse();

            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                activeAssignment(null, "ROLE_SUPER_ADMIN"),
                new TenantRoleAssignment(pharmacy, null, "ROLE_PHARMACIST", "PHARMACIST", true, FacilityType.PHARMACY)));
            assertThat(service.resolveCurrentSession("pharm").isProviderUser()).isFalse();
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — unknown user")
    class UnknownUser {

        @Test
        @DisplayName("throws ResourceNotFoundException when user does not exist")
        void throwsWhenUserNotFound() {
            when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.resolveCurrentSession("ghost"))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessage("User not found with username: ghost");
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — staff who is also a patient elsewhere")
    class StaffWhoIsAlsoAPatient {

        @Test
        @DisplayName("r81: the primary hospital is where they work, even when the patient row comes first")
        void thePrimaryHospitalIsWhereTheyWork() {
            UUID treatedAt = UUID.randomUUID();
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                activeAssignment(treatedAt, "ROLE_PATIENT"), activeAssignment(HOSPITAL_ID, "ROLE_NURSE")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID)).thenReturn(List.of(staff));
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            assertThat(result.getPrimaryHospitalId()).isEqualTo(HOSPITAL_ID);
            assertThat(result.getPermittedHospitalIds())
                .as("the hospital where they are only a patient is the patient portal's, not a staff choice")
                .containsExactly(HOSPITAL_ID);
        }

        @Test
        @DisplayName("r81: a patient-only user keeps every hospital that registered them")
        void aPatientOnlyUserKeepsTheirHospitals() {
            UUID other = UUID.randomUUID();
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(
                activeAssignment(HOSPITAL_ID, "ROLE_PATIENT"), activeAssignment(other, "ROLE_PATIENT")));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(staffRepository.findByUserId(USER_ID)).thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            assertThat(result.getPermittedHospitalIds()).containsExactly(HOSPITAL_ID, other);
            assertThat(result.getPrimaryHospitalId()).isEqualTo(HOSPITAL_ID);
            assertThat(result.getWorkHospitals())
                .as("a patient works nowhere: no hospital to choose")
                .isEmpty();
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — no hospital assignments")
    class NoHospitalAssignments {

        @Test
        @DisplayName("returns null primary hospital when user has no assignments")
        void returnsNullPrimaryHospital() {
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID))
                    .thenReturn(List.of());
            when(staffRepository.findByUserId(USER_ID))
                    .thenReturn(List.of());
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe");

            assertThat(result.getPrimaryHospitalId()).isNull();
            assertThat(result.getPrimaryHospitalName()).isNull();
            assertThat(result.getPermittedHospitalIds()).isEmpty();
        }
    }

    @Nested
    @DisplayName("resolveCurrentSession — the session a multi-role account chose at sign-in")
    class ChosenSession {

        private final UUID adminHospital = UUID.randomUUID();

        private void account(TenantRoleAssignment... rows) {
            when(userRepository.findByUsername("john.doe")).thenReturn(Optional.of(staffUser));
            when(tenantRoleAssignmentAccessor.findAssignmentsForUser(USER_ID)).thenReturn(List.of(rows));
            when(staffRepository.findByUserId(USER_ID)).thenReturn(List.of(staff));
            when(patientRepository.findByUserId(USER_ID)).thenReturn(Optional.empty());
        }

        @Test
        @DisplayName("an admin session at B: its role, its hospital, not the nurse staff record at A")
        void anAdminSessionIsNotTheNurseRecord() {
            account(activeAssignment(HOSPITAL_ID, "ROLE_NURSE"), activeAssignment(adminHospital, "ROLE_HOSPITAL_ADMIN"));
            Hospital b = new Hospital();
            b.setId(adminHospital);
            b.setName("Hospital B");
            when(hospitalRepository.findById(adminHospital)).thenReturn(Optional.of(b));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe",
                java.util.Set.of("ROLE_HOSPITAL_ADMIN"));

            assertThat(result.getRoles()).containsExactly("ROLE_HOSPITAL_ADMIN");
            assertThat(result.isHospitalAdmin()).isTrue();
            assertThat(result.getPrimaryHospitalId()).isEqualTo(adminHospital);
            assertThat(result.getPrimaryHospitalName()).isEqualTo("Hospital B");
            assertThat(result.getPermittedHospitalIds()).containsExactly(adminHospital);
            assertThat(result.getStaffId()).isNull();
            assertThat(result.getStaffRoleCode()).isNull();
            assertThat(result.getDepartmentId()).isNull();
        }

        @Test
        @DisplayName("r118 Y-1: one role at two hospitals: both are offered by name, and no other")
        void oneRoleAtTwoHospitalsOffersBoth() {
            UUID second = UUID.randomUUID();
            UUID treatedAt = UUID.randomUUID();
            account(activeAssignment(HOSPITAL_ID, "ROLE_DOCTOR"), activeAssignment(second, "ROLE_DOCTOR"),
                activeAssignment(adminHospital, "ROLE_HOSPITAL_ADMIN"), activeAssignment(treatedAt, "ROLE_PATIENT"));
            Hospital b = new Hospital();
            b.setId(second);
            b.setName("Hospital B");
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
            when(hospitalRepository.findAllById(List.of(HOSPITAL_ID, second))).thenReturn(List.of(b, hospital));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_DOCTOR"));

            assertThat(result.getPermittedHospitalIds()).containsExactly(HOSPITAL_ID, second);
            assertThat(result.getWorkHospitals())
                .as("the hospitals of the doctor rows, in their order; not the one administered in another "
                    + "role, not the one where they are a patient")
                .containsExactly(
                    new SessionBootstrapResponseDTO.HospitalRef(HOSPITAL_ID, "General Hospital"),
                    new SessionBootstrapResponseDTO.HospitalRef(second, "Hospital B"));
        }

        @Test
        @DisplayName("the same account's nurse session: the nurse role, the staff record, not hospital admin")
        void theNurseSessionIsTheNurseRecord() {
            account(activeAssignment(adminHospital, "ROLE_HOSPITAL_ADMIN"), activeAssignment(HOSPITAL_ID, "ROLE_NURSE"));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_NURSE"));

            assertThat(result.getRoles()).containsExactly("ROLE_NURSE");
            assertThat(result.isHospitalAdmin()).isFalse();
            assertThat(result.getPrimaryHospitalId()).isEqualTo(HOSPITAL_ID);
            assertThat(result.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(result.getStaffRoleCode()).isEqualTo("ROLE_NURSE");
            assertThat(result.getDepartmentId()).isEqualTo(DEPT_ID);
        }

        @Test
        @DisplayName("two roles at the staff record's hospital: the staff role code is the session's, not the first row's")
        void theStaffRoleIsTheSessions() {
            account(activeAssignment(HOSPITAL_ID, "ROLE_DOCTOR"), activeAssignment(HOSPITAL_ID, "ROLE_NURSE"));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_NURSE"));

            assertThat(result.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(result.getStaffRoleCode()).isEqualTo("ROLE_NURSE");
            assertThat(result.getRoles()).containsExactly("ROLE_NURSE");
        }

        @Test
        @DisplayName("a staff member signed in as a patient: a patient session, no staff record")
        void aPatientSessionHasNoStaffRecord() {
            UUID treatedAt = UUID.randomUUID();
            account(activeAssignment(HOSPITAL_ID, "ROLE_NURSE"), activeAssignment(treatedAt, "ROLE_PATIENT"));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_PATIENT"));

            assertThat(result.getRoles()).containsExactly("ROLE_PATIENT");
            assertThat(result.getStaffId()).isNull();
            assertThat(result.getStaffRoleCode()).isNull();
            assertThat(result.getPermittedHospitalIds()).containsExactly(treatedAt);
        }

        @Test
        @DisplayName("a staff session of a staff member who is also a patient lists no patient role")
        void aStaffSessionListsNoPatientRole() {
            UUID treatedAt = UUID.randomUUID();
            account(activeAssignment(treatedAt, "ROLE_PATIENT"), activeAssignment(HOSPITAL_ID, "ROLE_NURSE"));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));

            SessionBootstrapResponseDTO result = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_NURSE"));

            assertThat(result.getRoles()).containsExactly("ROLE_NURSE");
            assertThat(result.getStaffId()).isEqualTo(STAFF_ID);
        }

        @Test
        @DisplayName("single-role staff: the session's answer is the account's, as before")
        void singleRoleStaffUnchanged() {
            account(activeAssignment(HOSPITAL_ID, "ROLE_NURSE"));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));

            SessionBootstrapResponseDTO narrowed = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_NURSE"));
            SessionBootstrapResponseDTO whole = service.resolveCurrentSession("john.doe");

            assertThat(narrowed).usingRecursiveComparison().ignoringFields("lastOidcLoginAt").isEqualTo(whole);
            assertThat(narrowed.getStaffId()).isEqualTo(STAFF_ID);
        }

        @Test
        @DisplayName("a super-admin session keeps its staff record wherever it is; a doctor session of the same account is no super-admin")
        void aSuperAdminSession() {
            account(activeAssignment(null, "ROLE_SUPER_ADMIN"), activeAssignment(adminHospital, "ROLE_DOCTOR"));

            SessionBootstrapResponseDTO admin = service.resolveCurrentSession("john.doe",
                java.util.Set.of("ROLE_SUPER_ADMIN"));
            assertThat(admin.isSuperAdmin()).isTrue();
            assertThat(admin.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(admin.getStaffRoleCode())
                .as("the unbound super-admin row applies at the record's hospital, as describes() counts it")
                .isEqualTo("ROLE_SUPER_ADMIN");

            SessionBootstrapResponseDTO doctor = service.resolveCurrentSession("john.doe", java.util.Set.of("ROLE_DOCTOR"));
            assertThat(doctor.isSuperAdmin()).isFalse();
            assertThat(doctor.getRoles()).containsExactly("ROLE_DOCTOR");
            assertThat(doctor.getStaffId()).as("the record is at another hospital than the doctor session's").isNull();
        }

        @Test
        @DisplayName("a surgeon's session opened as doctor reports DOCTOR (roles and staff role code); opened as surgeon, SURGEON")
        void aDoctorSessionOfASurgeonSaysDoctor() {
            account(activeAssignment(HOSPITAL_ID, "ROLE_SURGEON"));
            when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));

            SessionBootstrapResponseDTO doctor = service.resolveCurrentSession("john.doe",
                java.util.Set.of("ROLE_DOCTOR"));
            assertThat(doctor.getRoles()).containsExactly("ROLE_DOCTOR");
            assertThat(doctor.getStaffId()).isEqualTo(STAFF_ID);
            assertThat(doctor.getStaffRoleCode()).isEqualTo("ROLE_DOCTOR");
            assertThat(doctor.getPrimaryHospitalId()).isEqualTo(HOSPITAL_ID);

            // A surgeon's own token, widened as the filters widen it (SURGEON + DOCTOR).
            SessionBootstrapResponseDTO surgeon = service.resolveCurrentSession("john.doe",
                java.util.Set.of("ROLE_SURGEON", "ROLE_DOCTOR"));
            assertThat(surgeon.getRoles()).containsExactly("ROLE_SURGEON");
            assertThat(surgeon.getStaffRoleCode()).isEqualTo("ROLE_SURGEON");
        }
    }
}
