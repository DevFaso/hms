package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.StaffMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.StaffMinimalDTO;
import com.example.hms.payload.dto.StaffRequestDTO;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.Locale;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("java:S5976") // Individual tests preferred over parameterized for clarity
class StaffServiceImplTest {

    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private StaffMapper staffMapper;
    @Mock private MessageSource messageSource;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private com.example.hms.security.tenant.ActingScopeResolver actingScopeResolver;
    @Mock private UserRoleHospitalAssignmentService assignmentService;

    @InjectMocks
    private StaffServiceImpl staffService;

    private UUID staffId;
    private UUID hospitalId;
    private Staff staff;
    private User user;
    private Hospital hospital;
    private Locale locale;
    private StaffResponseDTO staffDto;

    /**
     * Refusals now carry their key and resolve it through MessageUtil (#1096): route
     * MessageUtil to this test's message source, and give the JVM's back afterwards.
     */
    private Object previousMessageUtilSource;

    private void routeMessageUtilToTheMock() {
        previousMessageUtilSource = org.springframework.test.util.ReflectionTestUtils.getField(
            com.example.hms.utility.MessageUtil.class, "messageSource");
        com.example.hms.utility.MessageUtil.setMessageSource(messageSource);
        // A real source never answers null: an unstubbed key reads as itself.
        org.mockito.Mockito.lenient().when(messageSource.getMessage(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(java.util.Locale.class)))
            .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void restoreMessageUtil() {
        com.example.hms.utility.MessageUtil.setMessageSource(
            (org.springframework.context.MessageSource) previousMessageUtilSource);
    }

    /**
     * Review of #1734 (privacy): the service reads an account's assignments at one hospital, through the query that
     * keeps patient rows out. The stub answers that query from the rows given, as the database would.
     */
    private void stubActiveAssignments(java.util.UUID userId, List<UserRoleHospitalAssignment> rows) {
        org.mockito.Mockito.lenient().when(assignmentRepository.findActiveStaffAssignments(
                org.mockito.ArgumentMatchers.eq(userId), org.mockito.ArgumentMatchers.any()))
            .thenAnswer(inv -> {
                java.util.UUID hospitalId = inv.getArgument(1);
                return rows.stream()
                    .filter(a -> a.getHospital() != null && a.getHospital().getId().equals(hospitalId))
                    .filter(a -> a.getRole() == null || a.getRole().getCode() == null
                        || !a.getRole().getCode().toUpperCase(java.util.Locale.ROOT).endsWith("PATIENT"))
                    .toList();
            });
    }

    @BeforeEach
    void setUp() {
        routeMessageUtilToTheMock();
        staffId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        locale = Locale.ENGLISH;

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");

        user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("doctor@test.com");
        user.setFirstName("John");
        user.setLastName("Doe");

        staff = new Staff();
        staff.setId(staffId);
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setActive(true);
        staff.setLicenseNumber("LIC-001");

        staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());

        // Set up super admin context so hospital scoping does not block
        HospitalContext ctx = HospitalContext.builder().superAdmin(true).build();
        HospitalContextHolder.setContext(ctx);
        org.mockito.Mockito.lenient().when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        restoreMessageUtil();
        HospitalContextHolder.clear();
    }

    @Test
    void getStaffById_returnsStaff() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.getStaffById(staffId, locale);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(staffId.toString());
    }

    @Test
    void getStaffById_throwsWhenNotFound() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.getStaffById(staffId, locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getAllStaff_superAdmin_returnsAll() {
        when(staffRepository.findAllExcludingDeletedUsers()).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getAllStaff(locale);

        assertThat(result).hasSize(1);
    }

    @Test
    void getStaffByUserEmail_returnsMatchingStaff() {
        when(staffRepository.findByUserEmail("doctor@test.com")).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getStaffByUserEmail("doctor@test.com", locale);

        assertThat(result).hasSize(1);
    }

    @Test
    void getStaffByUserPhoneNumber_returnsMatchingStaff() {
        when(staffRepository.findByUserPhoneNumber("555-1234")).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getStaffByUserPhoneNumber("555-1234", locale);

        assertThat(result).hasSize(1);
    }

    @Test
    void getAnyLicenseByUserId_returnsLicense() {
        when(staffRepository.findByUserId(user.getId())).thenReturn(List.of(staff));

        Optional<String> result = staffService.getAnyLicenseByUserId(user.getId());

        assertThat(result).isPresent().contains("LIC-001");
    }

    @Test
    void getStaffByIdAndActiveTrue_returnsActiveStaff() {
        when(staffRepository.findByIdAndActiveTrue(staffId)).thenReturn(Optional.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        Optional<StaffResponseDTO> result = staffService.getStaffByIdAndActiveTrue(staffId, locale);

        assertThat(result).isPresent();
    }

    @Test
    void getActiveStaffByUserId_returnsActiveOnly() {
        when(staffRepository.findByUserId(user.getId())).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getActiveStaffByUserId(user.getId(), locale);

        assertThat(result).hasSize(1);
    }

    @Test
    void existsByIdAndHospitalIdAndActiveTrue_returnsTrue() {
        when(staffRepository.existsByIdAndHospital_IdAndActiveTrue(staffId, hospitalId)).thenReturn(true);

        assertThat(staffService.existsByIdAndHospitalIdAndActiveTrue(staffId, hospitalId)).isTrue();
    }

    @Test
    void existsByLicenseNumberAndUserId_returnsTrue() {
        when(staffRepository.existsByLicenseNumberAndUserId("LIC-001", user.getId())).thenReturn(true);

        assertThat(staffService.existsByLicenseNumberAndUserId("LIC-001", user.getId())).isTrue();
    }

    @Test
    void getStaffByHospitalId_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Staff> page = new PageImpl<>(List.of(staff));
        when(staffRepository.findByHospitalIdExcludingDeletedUsers(hospitalId, pageable)).thenReturn(page);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        Page<StaffResponseDTO> result = staffService.getStaffByHospitalId(hospitalId, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getStaffByHospitalIdAndActiveTrue_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Staff> page = new PageImpl<>(List.of(staff));
        when(staffRepository.findByHospitalIdAndActiveTrueExcludingDeletedUsers(hospitalId, pageable)).thenReturn(page);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        Page<StaffResponseDTO> result = staffService.getStaffByHospitalIdAndActiveTrue(hospitalId, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getFirstStaffByUserIdOrderByCreatedAtAsc_returnsFirst() {
        when(staffRepository.findByUserId(user.getId())).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        Optional<StaffResponseDTO> result = staffService.getFirstStaffByUserIdOrderByCreatedAtAsc(user.getId(), locale);

        assertThat(result).isPresent();
    }

    /** QA D506: hospital admin A asks GET /staff/users/{doctorB}/first and must not get B's row. */
    @Test
    void d506_firstStaffAndLicenceSkipAnotherHospitalsRow() {
        Hospital hospitalA = new Hospital();
        hospitalA.setId(UUID.randomUUID());
        HospitalContextHolder.setContext(HospitalContext.builder()
            .permittedHospitalIds(java.util.Set.of(hospitalA.getId())).build());
        when(staffRepository.findByUserId(user.getId())).thenReturn(List.of(staff)); // staff is at hospitalId (B)

        assertThat(staffService.getFirstStaffByUserIdOrderByCreatedAtAsc(user.getId(), locale)).isEmpty();
        assertThat(staffService.getAnyLicenseByUserId(user.getId())).isEmpty();
    }

    /** D506 path re-verified: the admin's own hospital's row is still returned, the oldest visible first. */
    @Test
    void d506_firstStaffReturnsTheOldestVisibleRow() {
        Staff atA = new Staff();
        atA.setId(UUID.randomUUID());
        atA.setUser(user);
        Hospital hospitalA = new Hospital();
        hospitalA.setId(UUID.randomUUID());
        atA.setHospital(hospitalA);
        atA.setCreatedAt(java.time.LocalDateTime.now().minusDays(1));
        staff.setCreatedAt(java.time.LocalDateTime.now().minusDays(30)); // older, but at B
        HospitalContextHolder.setContext(HospitalContext.builder()
            .permittedHospitalIds(java.util.Set.of(hospitalA.getId())).build());
        when(staffRepository.findByUserId(user.getId())).thenReturn(List.of(staff, atA));
        StaffResponseDTO dtoA = new StaffResponseDTO();
        dtoA.setId(atA.getId().toString());
        when(staffMapper.toStaffDTO(atA)).thenReturn(dtoA);

        assertThat(staffService.getFirstStaffByUserIdOrderByCreatedAtAsc(user.getId(), locale))
            .map(StaffResponseDTO::getId).contains(atA.getId().toString());
    }

    @Test
    void deleteStaff_deactivatesStaff() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(false);

        staffService.deleteStaff(staffId, locale);

        assertThat(staff.isActive()).isFalse();
        verify(staffRepository).save(staff);
    }

    @Test
    void deleteStaff_throwsWhenIsHead() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(true);

        assertThatThrownBy(() -> staffService.deleteStaff(staffId, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.delete.isHead"));
    }

    @Test
    void deleteStaff_skipsIfAlreadyInactive() {
        staff.setActive(false);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(false);

        staffService.deleteStaff(staffId, locale);

        verify(staffRepository, never()).save(any());
    }

    @Test
    void toMinimalDTO_returnsDto() {
        staff.setJobTitle(null);
        StaffMinimalDTO result = staffService.toMinimalDTO(staff);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(staffId);
    }

    @Test
    void toMinimalDTO_returnsNullForNullInput() {
        StaffMinimalDTO result = staffService.toMinimalDTO(null);

        assertThat(result).isNull();
    }

    @Test
    void createStaff_throwsWhenEmailBlank() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail("");
        dto.setHospitalName("H");
        dto.setJobTitle("DOCTOR");
        // QA round 29 (stub removed): the required fields go through RequiredFields, not the service's messageSource.

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createStaff_throwsWhenHospitalNameBlank() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail("user@test.com");
        dto.setHospitalName("");
        dto.setJobTitle("DOCTOR");
        // QA round 29 (stub removed): the required fields go through RequiredFields, not the service's messageSource.

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createStaff_throwsWhenJobTitleBlank() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail("user@test.com");
        dto.setHospitalName("Hospital");
        dto.setJobTitle("");
        // QA round 29 (stub removed): the required fields go through RequiredFields, not the service's messageSource.

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void getStaffEntityById_returnsEntity() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        Staff result = staffService.getStaffEntityById(staffId, locale);

        assertThat(result).isEqualTo(staff);
    }

    @Test
    void aPhoneOnlyAccountIsResolvedByItsUsername() {
        // QA D122: an account registered by phone has no e-mail; the staff form
        // now sends its username, which must resolve to the account.
        when(userRepository.findByEmail("phone.user")).thenReturn(Optional.empty());
        when(userRepository.findByUsername("phone.user")).thenReturn(Optional.of(user));

        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail(" phone.user ");
        Object resolved = org.springframework.test.util.ReflectionTestUtils
            .invokeMethod(staffService, "resolveStaffUser", dto);

        assertThat(resolved).isSameAs(user);
    }

    /** r81: an edit keeps the record's account; naming another account is refused on its field. */
    @Test
    void updateStaff_refusesAnotherAccount() {
        User someoneElse = new User();
        someoneElse.setId(UUID.randomUUID());
        someoneElse.setEmail("other@test.com");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital)); // review of #1734: authorised first
        when(userRepository.findByEmail("other@test.com")).thenReturn(Optional.of(someoneElse));
        // A colleague of this hospital: told apart, since the admin already sees them (review of #1734).
        Role nurse = new Role();
        nurse.setId(UUID.randomUUID());
        nurse.setCode("ROLE_NURSE");
        stubActiveAssignments(someoneElse.getId(), List.of(
            UserRoleHospitalAssignment.builder().user(someoneElse).hospital(hospital).role(nurse).build()));
        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail("other@test.com");
        dto.setHospitalName("Test Hospital");
        dto.setJobTitle("DOCTOR");

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, locale))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("userEmail");
                assertThat(refused.getMessageKey()).isEqualTo("staff.user.unchangeable");
            });
        org.mockito.Mockito.verify(staffRepository, org.mockito.Mockito.never()).save(any());
        assertThat(staff.getUser()).isSameAs(user);
    }

    /** Review of #1734 (privacy): another hospital's account, swapped in on an edit, is refused like an unknown one. */
    @Test
    void updateStaff_refusesAnOutsideAccountLikeAnUnknownOne() {
        User outsider = new User();
        outsider.setId(UUID.randomUUID());
        outsider.setEmail("outside@test.com");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital)); // review of #1734: authorised first
        when(userRepository.findByEmail("outside@test.com")).thenReturn(Optional.of(outsider));
        stubActiveAssignments(outsider.getId(), List.of());
        StaffRequestDTO dto = new StaffRequestDTO();
        dto.setUserEmail("outside@test.com");
        dto.setHospitalName("Test Hospital");
        dto.setJobTitle("DOCTOR");

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, locale))
            .isInstanceOfSatisfying(ResourceNotFoundException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("staff.user.unavailable"));
        org.mockito.Mockito.verify(staffRepository, org.mockito.Mockito.never()).save(any());
    }

    /** Review of #1734: a named role must be an active, non-patient assignment at the hospital. */
    @Test
    void createStaff_refusesARetiredOrPatientAssignmentForTheNamedRole() {
        Role doctor = new Role();
        doctor.setId(UUID.randomUUID());
        doctor.setCode("ROLE_DOCTOR");
        Role patientRole = new Role();
        patientRole.setId(UUID.randomUUID());
        patientRole.setCode("ROLE_PATIENT");
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(doctor));
        when(roleRepository.findByCode("ROLE_PATIENT")).thenReturn(Optional.of(patientRole));
        // The account's only active row here is a patient one; its doctor row was retired (not returned).
        stubActiveAssignments(user.getId(), List.of(
            UserRoleHospitalAssignment.builder().user(user).hospital(hospital).role(patientRole).build()));

        for (String roleName : List.of("ROLE_DOCTOR", "ROLE_PATIENT")) {
            StaffRequestDTO dto = StaffRequestDTO.builder().userEmail("doctor@test.com").hospitalName("Test Hospital")
                .jobTitle("DOCTOR").roleName(roleName).build();
            assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .as(roleName)
                .isInstanceOfSatisfying(ResourceNotFoundException.class,
                    refused -> assertThat(refused.getMessageKey()).isEqualTo("staff.user.unavailable"));
        }
        org.mockito.Mockito.verify(staffRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void updateStaffDepartment_updatesSuccessfully() {
        Department dept = new Department();
        dept.setId(UUID.randomUUID());
        dept.setHospital(hospital);

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(user.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospitalId, "Cardiology")).thenReturn(Optional.of(dept));

        staffService.updateStaffDepartment("doctor@test.com", "Cardiology", "Test Hospital", locale);

        assertThat(staff.getDepartment()).isEqualTo(dept);
        verify(staffRepository).save(staff);
    }

    @Test
    void updateStaffDepartment_staffNotFound_throws() {
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(userRepository.findByEmail("unknown@test.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.updateStaffDepartment("unknown@test.com", "Cardiology", "Test Hospital", locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStaffDepartment_hospitalNotFound_throws() {
        when(hospitalRepository.findByName("Unknown Hospital")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.updateStaffDepartment("doctor@test.com", "Cardiology", "Unknown Hospital", locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStaffDepartment_departmentNotFound_throws() {
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(user.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospitalId, "Unknown")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.updateStaffDepartment("doctor@test.com", "Unknown", "Test Hospital", locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStaffDepartment_wrongHospital_throws() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        staff.setHospital(otherHospital);

        Department dept = new Department();
        dept.setId(UUID.randomUUID());
        dept.setHospital(hospital);

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(user.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospitalId, "Cardiology")).thenReturn(Optional.of(dept));

        assertThatThrownBy(() -> staffService.updateStaffDepartment("doctor@test.com", "Cardiology", "Test Hospital", locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.department.wrongHospital"));
    }

    @Test
    void getAllStaff_nonSuperAdmin_withHospitalScope_returnsFiltered() {
        HospitalContextHolder.clear();
        HospitalContext ctx = HospitalContext.builder()
            .superAdmin(false)
            .permittedHospitalIds(Set.of(hospitalId))
            .build();
        HospitalContextHolder.setContext(ctx);

        when(staffRepository.findByHospitalIdInExcludingDeletedUsers(any())).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getAllStaff(locale);

        assertThat(result).hasSize(1);
        verify(staffRepository).findByHospitalIdInExcludingDeletedUsers(any());
    }

    @Test
    void getAllStaff_nonSuperAdmin_noHospitalScope_returnsEmpty() {
        HospitalContextHolder.clear();
        HospitalContext ctx = HospitalContext.builder()
            .superAdmin(false)
            .permittedHospitalIds(Set.of())
            .build();
        HospitalContextHolder.setContext(ctx);

        List<StaffResponseDTO> result = staffService.getAllStaff(locale);

        assertThat(result).isEmpty();
    }

    @Test
    void createStaff_success_minimalWithRole() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .licenseNumber("NEW-LIC-001")
            .roleName("ROLE_DOCTOR")
            .specialization(com.example.hms.enums.Specialization.CARDIOLOGY)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_DOCTOR");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("NEW-LIC-001"), any())).thenReturn(false);
        when(staffMapper.toStaff(eq(dto), eq(user), eq(hospital), any(), eq(assignment))).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.createStaff(dto, locale);

        assertThat(result).isNotNull();
        verify(staffRepository).save(staff);
    }

    @Test
    void createStaff_aSecondRecordAtTheSameHospitalIsRefusedOnThePerson() {
        StaffRequestDTO dto = StaffRequestDTO.builder().userEmail("doctor@test.com").hospitalName("Test Hospital")
            .jobTitle("DOCTOR").specialization(com.example.hms.enums.Specialization.CARDIOLOGY).build();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder().user(user).hospital(hospital)
            .active(true).build();
        assignment.setId(UUID.randomUUID());
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.findByUserIdAndHospitalId(user.getId(), hospitalId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("staff.record.alreadyHere");
        verify(staffRepository, never()).save(any());
    }

    @Test
    void createStaff_withDepartment() {
        Department dept = new Department();
        dept.setId(UUID.randomUUID());
        dept.setHospital(hospital);

        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .departmentName("Cardiology")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_DOCTOR")
            .specialization(com.example.hms.enums.Specialization.CARDIOLOGY)
            .build();

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), "Cardiology")).thenReturn(Optional.of(dept));

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_DOCTOR");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);
        when(staffMapper.toStaff(dto, user, hospital, dept, assignment)).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.createStaff(dto, locale);
        assertThat(result).isNotNull();
    }

    @Test
    void createStaff_userNotFound_throws() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("unknown@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .build();

        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital)); // review of #1734: authorised first
        when(userRepository.findByEmail("unknown@test.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStaff_unknownAccount_triesUsernameThenThrows() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail(" phone-user ")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .build();

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital)); // review of #1734: authorised first
        when(userRepository.findByEmail("phone-user")).thenReturn(Optional.empty());
        when(userRepository.findByUsername("phone-user")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, locale))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(userRepository).findByUsername("phone-user");
    }

    @Test
    void createStaff_hospitalNotFound_throws() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Unknown")
            .jobTitle("DOCTOR")
            .build();

        // Review of #1734: the hospital is resolved first, so the account is never looked up here.
        when(hospitalRepository.findByName("Unknown")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createStaff_duplicateLicense_throws() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .licenseNumber("LIC-EXISTING")
            .roleName("ROLE_DOCTOR")
            .specialization(com.example.hms.enums.Specialization.CARDIOLOGY)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_DOCTOR");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-EXISTING"), any())).thenReturn(true);
        // QA round 29 (stub removed, assertion changed): a field refusal on licenseNumber.

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    ex -> assertThat(ex.getField()).isEqualTo("licenseNumber"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"NURSE,", "DOCTOR,", "RADIOLOGIST,", "NURSE,' '", "DOCTOR,''"})
    void createStaff_noLicence_isAccepted_forEveryClinicalRole(String title, String licence) {
        StaffRequestDTO dto = validFor("ROLE_" + title, title).licenseNumber(licence).build();
        UserRoleHospitalAssignment assignment = stubRoleAssignment("ROLE_" + title);
        when(staffMapper.toStaff(eq(dto), eq(user), eq(hospital), any(), eq(assignment))).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.createStaff(dto, locale)).isNotNull();
        verify(staffRepository, never()).existsByLicenseNumberAndUserIdNot(any(), any());
    }

    @Test
    void createStaff_departmentNotInHospital_throws() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        Department dept = new Department();
        dept.setId(UUID.randomUUID());
        dept.setHospital(otherHospital);

        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .departmentName("Cardiology")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_DOCTOR")
            .specialization(com.example.hms.enums.Specialization.CARDIOLOGY)
            .build();

        // Review of #1734: the department is checked before the account, which is never looked up here.
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), "Cardiology")).thenReturn(Optional.of(dept));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.department.wrongHospital"));
    }

    @Test
    void createStaff_nurseRole_validatesEmploymentType() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("NURSE")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_NURSE")
            .employmentType(null)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_NURSE");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_NURSE")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createStaff_doctorRole_validatesSpecialization() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_DOCTOR")
            .specialization(null)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_DOCTOR");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createStaff_radiologistRole_validatesFields() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("RADIOLOGIST")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_RADIOLOGIST")
            .startDate(null)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_RADIOLOGIST");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_RADIOLOGIST")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createStaff_nurseRole_endDateBeforeStart_throws() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("NURSE")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_NURSE")
            .employmentType(com.example.hms.enums.EmploymentType.FULL_TIME)
            .startDate(java.time.LocalDate.now())
            .endDate(java.time.LocalDate.now().minusDays(1))
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_NURSE");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_NURSE")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                // QA D1536: refused on the end date, by its key (no message source lookup).
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("endDate");
                    assertThat(ex.getMessageKey()).isEqualTo("staff.endDate.beforeStart");
                });
    }

    @Test
    void createStaff_withHeadOfDepartment_updatesDepartment() {
        Department dept = new Department();
        dept.setId(UUID.randomUUID());
        dept.setHospital(hospital);

        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .departmentName("Cardiology")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_DOCTOR")
            .specialization(com.example.hms.enums.Specialization.CARDIOLOGY)
            .headOfDepartment(true)
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_DOCTOR");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), "Cardiology")).thenReturn(Optional.of(dept));
        when(roleRepository.findByCode("ROLE_DOCTOR")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);
        when(staffMapper.toStaff(dto, user, hospital, dept, assignment)).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        staffService.createStaff(dto, locale);

        verify(departmentRepository).updateHeadOfDepartment(dept.getId(), staff.getId());
    }

    @Test
    void createStaff_noRoleName_succeedsWithoutNPE() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("DOCTOR")
            .licenseNumber("LIC-NEW")
            .roleName(null)
            .build();

        UserRoleHospitalAssignment activeAssignment = new UserRoleHospitalAssignment();
        activeAssignment.setId(UUID.randomUUID());
        activeAssignment.setHospital(hospital);
        activeAssignment.setActive(true);

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        stubActiveAssignments(user.getId(), List.of(activeAssignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);
        when(staffMapper.toStaff(dto, user, hospital, null, activeAssignment)).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.createStaff(dto, locale);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(staffId.toString());
        verify(staffRepository).save(staff);
    }

    @Test
    void getStaffById_notVisible_throws() {
        HospitalContextHolder.clear();
        HospitalContext ctx = HospitalContext.builder()
            .superAdmin(false)
            .permittedHospitalIds(Set.of(UUID.randomUUID())) // different hospital
            .build();
        HospitalContextHolder.setContext(ctx);

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(messageSource.getMessage(anyString(), any(), anyString(), any(Locale.class))).thenReturn("Access denied");

        assertThatThrownBy(() -> staffService.getStaffById(staffId, locale))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void getStaffByUserEmail_nonSuperAdmin_filtersHospital() {
        HospitalContextHolder.clear();
        HospitalContext ctx = HospitalContext.builder()
            .superAdmin(false)
            .permittedHospitalIds(Set.of(hospitalId))
            .build();
        HospitalContextHolder.setContext(ctx);

        when(staffRepository.findByUserEmail("doctor@test.com")).thenReturn(List.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getStaffByUserEmail("doctor@test.com", locale);
        assertThat(result).hasSize(1);
    }

    @Test
    void existsByIdAndHospitalIdAndActiveTrue_nonSuperAdmin_noAccess_throws() {
        HospitalContextHolder.clear();
        UUID otherHospitalId = UUID.randomUUID();
        HospitalContext ctx = HospitalContext.builder()
            .superAdmin(false)
            .permittedHospitalIds(Set.of(UUID.randomUUID()))
            .build();
        HospitalContextHolder.setContext(ctx);
        when(messageSource.getMessage(anyString(), any(), anyString(), any(Locale.class))).thenReturn("Access denied");

        assertThatThrownBy(() -> staffService.existsByIdAndHospitalIdAndActiveTrue(staffId, otherHospitalId))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void isStaffVisible_nullStaff_returnsTrue() {
        // toMinimalDTO(null) returns null, but isStaffVisible is also called
        // Staff with null hospital → hospitalId is null → hasHospitalAccess returns true
        Staff nullHospitalStaff = new Staff();
        nullHospitalStaff.setId(UUID.randomUUID());

        when(staffRepository.findByUserEmail("x@test.com")).thenReturn(List.of(nullHospitalStaff));
        when(staffMapper.toStaffDTO(nullHospitalStaff)).thenReturn(staffDto);

        List<StaffResponseDTO> result = staffService.getStaffByUserEmail("x@test.com", locale);
        assertThat(result).hasSize(1);
    }

    @Test
    void radiologist_endDateBeforeStart_throws() {
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("RADIOLOGIST")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_RADIOLOGIST")
            .specialization(com.example.hms.enums.Specialization.RADIOLOGY)
            .startDate(java.time.LocalDate.now())
            .endDate(java.time.LocalDate.now().minusDays(1))
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_RADIOLOGIST");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_RADIOLOGIST")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                // QA D1536: refused on the end date, by its key (no message source lookup).
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("endDate");
                    assertThat(ex.getMessageKey()).isEqualTo("staff.endDate.beforeStart");
                });
    }

    @Test
    void radiologist_noSpecialization_throws() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("RADIOLOGIST")
            .licenseNumber("LIC-NEW")
            .roleName("ROLE_RADIOLOGIST")
            .specialization(null)
            .startDate(java.time.LocalDate.now())
            .build();

        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode("ROLE_RADIOLOGIST");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());

        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode("ROLE_RADIOLOGIST")).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));

        assertThatThrownBy(() -> staffService.createStaff(dto, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    // ── QA D1536 (round 40): a valid role-specific save never looks a message up ──

    private UserRoleHospitalAssignment stubRoleAssignment(String roleCode) {
        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode(roleCode);
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(role).build();
        assignment.setId(UUID.randomUUID());
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        when(roleRepository.findByCode(roleCode)).thenReturn(Optional.of(role));
        // Review of #1734: the named role is looked up among the account's active assignments.
        stubActiveAssignments(user.getId(), List.of(assignment));
        return assignment;
    }

    private static StaffRequestDTO.StaffRequestDTOBuilder validFor(String roleCode, String jobTitle) {
        return StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle(jobTitle)
            .licenseNumber("LIC-001")
            .roleName(roleCode)
            .employmentType(com.example.hms.enums.EmploymentType.FULL_TIME)
            .startDate(java.time.LocalDate.now())
            .specialization(com.example.hms.enums.Specialization.RADIOLOGY);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"ROLE_NURSE,NURSE", "ROLE_RADIOLOGIST,RADIOLOGIST", "ROLE_DOCTOR,DOCTOR"})
    void updateStaff_validRoleFields_neverResolvesAMessage(String roleCode, String jobTitle) {
        // The round-30 refactor resolved the refusal text before checking the value, and the
        // nurse and radiologist keys were in no bundle: NoSuchMessageException, a 500, on
        // every valid save. No interaction with the message source proves no lookup is made.
        StaffRequestDTO dto = validFor(roleCode, jobTitle).build();
        UserRoleHospitalAssignment assignment = stubRoleAssignment(roleCode);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.updateStaff(staffId, dto, Locale.FRENCH);

        assertThat(result).isNotNull();
        verify(staffMapper).updateStaffFromDto(dto, staff, user, hospital, null, assignment);
        org.mockito.Mockito.verifyNoInteractions(messageSource);
    }

    @Test
    @DisplayName("review of #1788: a record is not moved to a hospital where the person has one already")
    void updateStaff_refusesAMoveToAHospitalWithTheirRecord() {
        // QA r117: the move itself is confirmed; what is refused here is the second record.
        StaffRequestDTO dto = validFor("ROLE_DOCTOR", "DOCTOR").confirmHospitalMove(true).build();
        stubRoleAssignment("ROLE_DOCTOR");
        Hospital former = new Hospital();
        former.setId(UUID.randomUUID());
        staff.setHospital(former);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.findByUserIdAndHospitalId(user.getId(), hospital.getId())).thenReturn(Optional.of(new Staff()));

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("staff.record.alreadyHere");
        verify(staffRepository, never()).save(any());
    }

    /** Review of #1734: a deactivated member's record stays editable with its own (retired) assignment's role. */
    @Test
    void updateStaff_keepsTheRecordsOwnRetiredAssignmentForItsRole() {
        StaffRequestDTO dto = validFor("ROLE_NURSE", "NURSE").build();
        UserRoleHospitalAssignment own = stubRoleAssignment("ROLE_NURSE");
        own.setActive(false);
        staff.setAssignment(own);
        // Retired: the account's active rows no longer hold it.
        stubActiveAssignments(user.getId(), List.of());
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.updateStaff(staffId, dto, Locale.FRENCH)).isNotNull();
        verify(staffMapper).updateStaffFromDto(dto, staff, user, hospital, null, own);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"ROLE_NURSE,NURSE", "ROLE_RADIOLOGIST,RADIOLOGIST", "ROLE_DOCTOR,DOCTOR"})
    void createStaff_validRoleFields_neverResolvesAMessage(String roleCode, String jobTitle) {
        StaffRequestDTO dto = validFor(roleCode, jobTitle).licenseNumber("LIC-NEW").build();
        UserRoleHospitalAssignment assignment = stubRoleAssignment(roleCode);
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-NEW"), any())).thenReturn(false);
        when(staffMapper.toStaff(dto, user, hospital, null, assignment)).thenReturn(staff);
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.createStaff(dto, Locale.FRENCH)).isNotNull();
        org.mockito.Mockito.verifyNoInteractions(messageSource);
    }

    @Test
    void nurse_missingEmploymentTypeAndStartDate_namesBothFieldsByKey() {
        StaffRequestDTO dto = validFor("ROLE_NURSE", "NURSE").employmentType(null).startDate(null).build();
        stubRoleAssignment("ROLE_NURSE");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex ->
                assertThat(ex.getFieldErrors())
                    .containsEntry("employmentType", "staff.nurse.employmentTypeRequired")
                    .containsEntry("startDate", "staff.nurse.startDateRequired")
                    .hasSize(2));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DOCTOR", "RADIOLOGIST", "NURSE"})
    void updateStaff_aRecordThatAlreadyHadTheTitleIsEditedWithoutALicence_QAr41(String title) {
        // admin-register makes clinicians without a licence or specialization; an edit that keeps the
        // title must not demand them.
        staff.setLicenseNumber(null);
        staff.setJobTitle(com.example.hms.enums.JobTitle.valueOf(title));
        StaffRequestDTO dto = validFor("ROLE_" + title, title).licenseNumber(null).specialization(null).build();
        stubRoleAssignment("ROLE_" + title);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.updateStaff(staffId, dto, locale)).isNotNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {" "})
    void updateStaff_legacyMissingLicenceDoesNotRunABlankDuplicateQuery(String licence) {
        staff.setLicenseNumber(null);
        staff.setJobTitle(com.example.hms.enums.JobTitle.NURSE);
        StaffRequestDTO dto = validFor("ROLE_NURSE", "NURSE").licenseNumber(licence).build();
        stubRoleAssignment("ROLE_NURSE");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.updateStaff(staffId, dto, locale)).isNotNull();
        verify(staffRepository, never()).existsByLicenseNumberAndUserIdNot(any(), any());
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> clearedLicensedTitles() {
        return StaffServiceImpl.CLINICAL_JOB_TITLES.stream().flatMap(title ->
            java.util.Arrays.asList(null, "", " ").stream().map(licence ->
                org.junit.jupiter.params.provider.Arguments.of(title, licence)));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("clearedLicensedTitles")
    void updateStaff_existingLicenceMayBeClearedForAnyLicensedTitle(String title, String licence) {
        staff.setJobTitle(com.example.hms.enums.JobTitle.valueOf(title));
        staff.setLicenseNumber("LIC-001");
        StaffRequestDTO dto = validFor("ROLE_NURSE", title).licenseNumber(licence).build();
        stubRoleAssignment("ROLE_NURSE");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        assertThat(staffService.updateStaff(staffId, dto, locale)).isNotNull();
        verify(staffRepository, never()).existsByLicenseNumberAndUserIdNot(any(), any());
    }

    @Test
    void updateStaff_aDuplicateNonBlankLicenceIsStillRefused() {
        staff.setLicenseNumber("LIC-001");
        StaffRequestDTO dto = validFor("ROLE_NURSE", "NURSE").licenseNumber("LIC-TAKEN").build();
        stubRoleAssignment("ROLE_NURSE");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.existsByLicenseNumberAndUserIdNot(eq("LIC-TAKEN"), any())).thenReturn(true);

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, locale))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("licenseNumber"));
        verify(staffRepository, never()).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "NURSE,false", "NURSE,true", "RADIOLOGIST,false", "RADIOLOGIST,true", "DOCTOR,false", "DOCTOR,true"
    })
    void resolvedAssignmentRequiresFieldsWhenRoleIsOmitted(String title, boolean update) {
        StaffRequestDTO dto = validFor(null, title).employmentType(null).startDate(null).specialization(null).build();
        UserRoleHospitalAssignment assignment = stubRoleAssignment("ROLE_" + title);
        // This path resolves the assignment directly rather than looking up a role claim.
        org.mockito.Mockito.reset(roleRepository, assignmentRepository);
        stubActiveAssignments(user.getId(), List.of(assignment));
        if (update) {
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        }

        assertThatThrownBy(() -> {
            if (update) {
                staffService.updateStaff(staffId, dto, locale);
            } else {
                staffService.createStaff(dto, locale);
            }
        }).isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
            String[] fields = switch (title) {
                case "NURSE" -> new String[] {"employmentType", "startDate"};
                case "RADIOLOGIST" -> new String[] {"specialization", "startDate"};
                default -> new String[] {"specialization"};
            };
            assertThat(ex.getFieldErrors()).containsOnlyKeys(fields);
        });
        verify(staffRepository, never()).save(any());
    }

    @Test
    void radiologist_everyMissingValueIsNamedInOneRefusal_D1355() {
        // #1096 review: one press names every missing value (the licence is never one of them).
        StaffRequestDTO dto = validFor("ROLE_RADIOLOGIST", "RADIOLOGIST").licenseNumber(null).startDate(null)
            .specialization(null).build();
        stubRoleAssignment("ROLE_RADIOLOGIST");

        assertThatThrownBy(() -> staffService.createStaff(dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex ->
                assertThat(ex.getFieldErrors()).containsOnlyKeys("startDate", "specialization"));
    }

    @Test
    void doctor_blankLicenceIsIgnoredAndOnlySpecializationIsNamed() {
        StaffRequestDTO dto = validFor("ROLE_DOCTOR", "DOCTOR").licenseNumber(" ").specialization(null).build();
        stubRoleAssignment("ROLE_DOCTOR");

        assertThatThrownBy(() -> staffService.createStaff(dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex ->
                assertThat(ex.getFieldErrors()).containsOnlyKeys("specialization"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Brain surgeon", "NURSE PRACTITIONER", "chief"})
    void aJobTitleTheFormDoesNotOfferIsRefusedOnItsField(String jobTitle) {
        // #1096 review: JobTitle.valueOf in the mapper answered with Java's own English text and no field.
        StaffRequestDTO dto = validFor("ROLE_NURSE", jobTitle).build();

        assertThatThrownBy(() -> staffService.createStaff(dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("jobTitle");
                assertThat(ex.getMessageKey()).isEqualTo("staff.jobTitle.invalid");
            });
    }

    @Test
    void aJobTitleInAnyCaseIsTheTitle() {
        assertThat(com.example.hms.mapper.StaffMapper.jobTitle(" nurse "))
            .isEqualTo(com.example.hms.enums.JobTitle.NURSE);
        assertThat(com.example.hms.mapper.StaffMapper.jobTitle("Radiologist"))
            .isEqualTo(com.example.hms.enums.JobTitle.RADIOLOGIST);
        assertThat(com.example.hms.mapper.StaffMapper.jobTitle("unknown")).isNull();
    }

    @Test
    void radiologist_missingStartDate_isRefusedWithItsKey() {
        StaffRequestDTO dto = validFor("ROLE_RADIOLOGIST", "RADIOLOGIST").startDate(null).build();
        stubRoleAssignment("ROLE_RADIOLOGIST");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> staffService.updateStaff(staffId, dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("startDate");
                assertThat(ex.getMessageKey()).isEqualTo("staff.radiologist.startDateRequired");
            });
    }

    // ── MVP 3: Lab Staff Management Tests ──────────────────────

    @Test
    void getLabStaffByHospitalId_returnsPagedLabStaff() {
        Pageable pageable = PageRequest.of(0, 20);
        Page<Staff> staffPage = new PageImpl<>(List.of(staff), pageable, 1);

        when(staffRepository.findLabStaffByHospitalId(eq(hospitalId), anyCollection(), eq(pageable)))
            .thenReturn(staffPage);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        Page<StaffResponseDTO> result = staffService.getLabStaffByHospitalId(hospitalId, pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getId()).isEqualTo(staffId.toString());
        verify(staffRepository).findLabStaffByHospitalId(eq(hospitalId), anyCollection(), eq(pageable));
    }

    @Test
    void getLabStaffByHospitalId_emptyPage() {
        Pageable pageable = PageRequest.of(0, 20);
        Page<Staff> emptyPage = new PageImpl<>(List.of(), pageable, 0);

        when(staffRepository.findLabStaffByHospitalId(eq(hospitalId), anyCollection(), eq(pageable)))
            .thenReturn(emptyPage);

        Page<StaffResponseDTO> result = staffService.getLabStaffByHospitalId(hospitalId, pageable);

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isZero();
    }

    @Test
    void updateStaffLabRole_happyPath_changesRole() {
        // Current role is LAB_TECHNICIAN, changing to LAB_SCIENTIST
        Role currentRole = new Role();
        currentRole.setId(UUID.randomUUID());
        currentRole.setCode("ROLE_LAB_TECHNICIAN");
        currentRole.setName("Lab Technician");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(currentRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);

        Role newRole = new Role();
        newRole.setId(UUID.randomUUID());
        newRole.setCode("ROLE_LAB_SCIENTIST");
        newRole.setName("Lab Scientist");

        StaffResponseDTO updatedDto = new StaffResponseDTO();
        updatedDto.setId(staffId.toString());
        updatedDto.setRoleCode("ROLE_LAB_SCIENTIST");

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(roleRepository.findByCode("ROLE_LAB_SCIENTIST")).thenReturn(Optional.of(newRole));
        when(assignmentRepository.save(any(UserRoleHospitalAssignment.class))).thenReturn(assignment);
        when(staffMapper.toStaffDTO(staff)).thenReturn(updatedDto);

        StaffResponseDTO result = staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale);

        assertThat(result.getRoleCode()).isEqualTo("ROLE_LAB_SCIENTIST");
        verify(assignmentRepository).save(assignment);
    }

    @Test
    void updateStaffLabRole_sameRole_noOp() {
        Role currentRole = new Role();
        currentRole.setId(UUID.randomUUID());
        currentRole.setCode("ROLE_LAB_TECHNICIAN");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(currentRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        StaffResponseDTO result = staffService.updateStaffLabRole(staffId, "ROLE_LAB_TECHNICIAN", locale);

        assertThat(result).isNotNull();
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void updateStaffLabRole_invalidRoleCode_throws() {
        when(messageSource.getMessage(eq("staff.lab.role.invalid"), any(), any(Locale.class)))
                .thenReturn("roleCode must be one of: ROLE_LAB_TECHNICIAN, ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER");

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_DOCTOR", locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.lab.role.invalid"))
                .hasMessageContaining("roleCode must be one of");
    }

    @Test
    void updateStaffLabRole_directorRole_throws() {
        when(messageSource.getMessage(eq("staff.lab.role.invalid"), any(), any(Locale.class)))
                .thenReturn("roleCode must be one of: ROLE_LAB_TECHNICIAN, ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER");

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_DIRECTOR", locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.lab.role.invalid"))
                .hasMessageContaining("roleCode must be one of");
    }

    @Test
    void updateStaffLabRole_staffNotFound_throws() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStaffLabRole_nonLabStaff_throws() {
        Role doctorRole = new Role();
        doctorRole.setId(UUID.randomUUID());
        doctorRole.setCode("ROLE_DOCTOR");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(doctorRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(messageSource.getMessage(eq("staff.lab.role.nonLabStaff"), any(), any(Locale.class)))
                .thenReturn("Cannot change role of non-lab staff member. Current role: ROLE_DOCTOR");

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.lab.role.nonLabStaff"))
                .hasMessageContaining("non-lab staff");
    }

    @Test
    void updateStaffLabRole_labDirectorStaff_throws() {
        Role directorRole = new Role();
        directorRole.setId(UUID.randomUUID());
        directorRole.setCode("ROLE_LAB_DIRECTOR");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(directorRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(messageSource.getMessage(eq("staff.lab.role.directorProtected"), any(), any(Locale.class)))
                .thenReturn("Cannot change Lab Director role through this endpoint. Contact a Hospital Admin.");

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.lab.role.directorProtected"))
                .hasMessageContaining("Lab Director");
    }

    @Test
    void updateStaffLabRole_roleNotFoundInDb_throws() {
        Role currentRole = new Role();
        currentRole.setId(UUID.randomUUID());
        currentRole.setCode("ROLE_LAB_TECHNICIAN");

        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(currentRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(roleRepository.findByCode("ROLE_LAB_SCIENTIST")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "staff.lab.role.notFound");
    }

    /** A lab technician at {@code hospital}, the staff member whose lab role is changed. */
    private UserRoleHospitalAssignment labTechnicianAssignment() {
        Role currentRole = new Role();
        currentRole.setId(UUID.randomUUID());
        currentRole.setCode("ROLE_LAB_TECHNICIAN");
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(currentRole).build();
        assignment.setId(UUID.randomUUID());
        staff.setAssignment(assignment);
        return assignment;
    }

    @Test
    void updateStaffLabRole_labDirectorElsewhere_withAnyAssignmentHere_isRefused() {
        // QA D846: lab director at A, doctor at B. B is in the caller's scope
        // (any assignment there counts) and ROLE_LAB_DIRECTOR is a global
        // authority, but neither makes them a lab director AT B.
        UUID callerId = UUID.randomUUID();
        HospitalContextHolder.clear();
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(false)
            .principalUserId(callerId)
            .permittedHospitalIds(Set.of(hospitalId))
            .build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(false);
        labTechnicianAssignment();
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), eq(hospitalId), any()))
            .thenReturn(false);

        assertThatThrownBy(() -> staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void updateStaffLabRole_labDirectorAtTheStaffHospital_changesRole() {
        UUID callerId = UUID.randomUUID();
        HospitalContextHolder.clear();
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(false)
            .principalUserId(callerId)
            .permittedHospitalIds(Set.of(hospitalId))
            .build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(false);
        UserRoleHospitalAssignment assignment = labTechnicianAssignment();
        Role newRole = new Role();
        newRole.setId(UUID.randomUUID());
        newRole.setCode("ROLE_LAB_SCIENTIST");
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), eq(hospitalId), any()))
            .thenReturn(true);
        when(roleRepository.findByCode("ROLE_LAB_SCIENTIST")).thenReturn(Optional.of(newRole));
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        staffService.updateStaffLabRole(staffId, "ROLE_LAB_SCIENTIST", locale);

        verify(assignmentRepository).save(assignment);
        verify(assignmentRepository).existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(codes -> codes.contains("ROLE_LAB_DIRECTOR")
                && codes.contains("ROLE_HOSPITAL_ADMIN") && !codes.contains("ROLE_DOCTOR")));
    }

    // QA D907: the dialog promises the person loses access; the staff row
    // alone used to change and their role at the hospital stayed on.

    @Test
    void deleteStaff_switchesOffTheAccessItStoodForAtItsHospital() {
        UserRoleHospitalAssignment linked = new UserRoleHospitalAssignment();
        linked.setId(UUID.randomUUID());
        staff.setAssignment(linked);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(false);

        staffService.deleteStaff(staffId, locale);

        verify(assignmentService).retireStaffAccessAtHospital(user.getId(), hospitalId, linked.getId());
        assertThat(staff.isActive()).isFalse();
        verify(staffRepository).save(staff);
    }

    @Test
    void deleteStaff_aRecordSwitchedOffBeforeTheFixStillHasItsAccessCut() {
        staff.setActive(false);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(false);

        staffService.deleteStaff(staffId, locale);

        verify(assignmentService).retireStaffAccessAtHospital(user.getId(), hospitalId, null);
    }

    @Test
    void deleteStaff_aRefusedAccessCutLeavesTheRecordAsItWas() {
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.existsByHeadOfDepartmentId(staffId)).thenReturn(false);
        when(assignmentService.retireStaffAccessAtHospital(any(), any(), any()))
            .thenThrow(new com.example.hms.exception.ConflictException("own"));

        assertThatThrownBy(() -> staffService.deleteStaff(staffId, locale))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        assertThat(staff.isActive()).isTrue();
        verify(staffRepository, never()).save(any());
    }

    @Test
    void updateStaff_anEditNeverSwitchesTheRecordBackOnWhileItsAccessIsOff() {
        UserRoleHospitalAssignment retired = new UserRoleHospitalAssignment();
        retired.setId(UUID.randomUUID());
        retired.setHospital(hospital);
        retired.setActive(false);
        staff.setActive(false);
        staff.setAssignment(retired);
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("NURSE")
            .licenseNumber("LIC-001")
            .build();
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        // Only a patient row is on here: it is no staff access.
        UserRoleHospitalAssignment patientRow = new UserRoleHospitalAssignment();
        patientRow.setHospital(hospital);
        patientRow.setActive(true);
        Role patient = new Role();
        patient.setCode("ROLE_PATIENT");
        patientRow.setRole(patient);
        stubActiveAssignments(user.getId(), List.of(patientRow));
        // What the lookup this replaced answered: the patient row.
        org.mockito.Mockito.lenient()
            .when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(user.getId(), hospitalId))
            .thenReturn(Optional.of(patientRow));
        // The mapper applies the request's default active=true, as the real one does.
        org.mockito.Mockito.doAnswer(inv -> {
            Staff target = inv.getArgument(1);
            target.setAssignment(inv.getArgument(5));
            target.setActive(true);
            return null;
        }).when(staffMapper).updateStaffFromDto(any(), any(), any(), any(), any(), any());
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        staffService.updateStaff(staffId, dto, locale);

        assertThat(staff.getAssignment()).as("never relinked to the patient row").isSameAs(retired);
        assertThat(staff.isActive()).isFalse();
    }

    @Test
    void updateStaff_switchingTheRecordOffCutsItsAccessToo() {
        // #968 review: PUT {active:false} reached the D907 state DELETE no longer does.
        UserRoleHospitalAssignment linked = new UserRoleHospitalAssignment();
        linked.setId(UUID.randomUUID());
        linked.setHospital(hospital);
        linked.setActive(true);
        staff.setAssignment(linked);
        StaffRequestDTO dto = StaffRequestDTO.builder()
            .userEmail("doctor@test.com")
            .hospitalName("Test Hospital")
            .jobTitle("NURSE")
            .licenseNumber("LIC-001")
            .active(false)
            .build();
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(userRepository.findByEmail("doctor@test.com")).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName("Test Hospital")).thenReturn(Optional.of(hospital));
        stubActiveAssignments(user.getId(), List.of(linked));
        org.mockito.Mockito.doAnswer(inv -> {
            Staff target = inv.getArgument(1);
            target.setAssignment(inv.getArgument(5));
            target.setActive(((StaffRequestDTO) inv.getArgument(0)).isActive());
            return null;
        }).when(staffMapper).updateStaffFromDto(any(), any(), any(), any(), any(), any());
        when(staffRepository.save(staff)).thenReturn(staff);
        when(staffMapper.toStaffDTO(staff)).thenReturn(staffDto);

        staffService.updateStaff(staffId, dto, locale);

        verify(assignmentService).retireStaffAccessAtHospital(user.getId(), hospitalId, linked.getId());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA R107-07: a head moved to another department still heads the old one: no « Désactiver », as deleteStaff refuses")
    void withAvailableActions_aTransferredHeadIsNotOfferedDeactivation() {
        UUID movedHeadId = UUID.randomUUID();
        com.example.hms.payload.dto.StaffResponseDTO moved = staffRow(movedHeadId, true, null);
        moved.setHeadOfDepartment(false); // not the head of the department it now works in
        when(assignmentService.staffAccessRetirable(org.mockito.ArgumentMatchers.anyCollection()))
            .thenReturn(java.util.Set.of(movedHeadId));
        when(departmentRepository.findHeadOfDepartmentIdsIn(org.mockito.ArgumentMatchers.anyCollection()))
            .thenReturn(java.util.Set.of(movedHeadId));
        when(departmentRepository.existsByHeadOfDepartmentId(movedHeadId)).thenReturn(true);

        staffService.withAvailableActions(List.of(moved));

        assertThat(moved.getAvailableActions()).isEmpty();
        // ...and the endpoint the button would call refuses it for the same reason.
        when(staffRepository.findById(movedHeadId)).thenReturn(Optional.of(staff));
        assertThatThrownBy(() -> staffService.deleteStaff(movedHeadId, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((BusinessRuleException) e).getMessageKey()).isEqualTo("staff.delete.isHead"));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA R107-07: the staff list offers « Désactiver » and « Réactiver » only as the server takes them")
    void withAvailableActions_followsTheEndpointsRules() {
        UUID retirableId = UUID.randomUUID();
        UUID refusedId = UUID.randomUUID();
        UUID headId = UUID.randomUUID();
        UUID reinvitable = UUID.randomUUID();
        UUID outOfReach = UUID.randomUUID();
        com.example.hms.payload.dto.StaffResponseDTO active = staffRow(retirableId, true, null);
        com.example.hms.payload.dto.StaffResponseDTO refused = staffRow(refusedId, true, null);
        com.example.hms.payload.dto.StaffResponseDTO head = staffRow(headId, true, null);
        head.setHeadOfDepartment(true);
        com.example.hms.payload.dto.StaffResponseDTO comesBack = staffRow(UUID.randomUUID(), false, reinvitable);
        com.example.hms.payload.dto.StaffResponseDTO staysOff = staffRow(UUID.randomUUID(), false, outOfReach);
        when(assignmentService.staffAccessRetirable(org.mockito.ArgumentMatchers.anyCollection()))
            .thenReturn(java.util.Set.of(retirableId, headId));
        when(assignmentRepository.findAllById(org.mockito.ArgumentMatchers.anyIterable())).thenReturn(List.of());
        when(assignmentService.availableActionsFor(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(java.util.Map.of(
            reinvitable, java.util.Set.of(com.example.hms.payload.dto.AssignmentAction.REGENERATE_CODE),
            outOfReach, java.util.Set.of(com.example.hms.payload.dto.AssignmentAction.DELETE)));

        staffService.withAvailableActions(List.of(active, refused, head, comesBack, staysOff));

        assertThat(active.getAvailableActions()).containsExactly(com.example.hms.payload.dto.AssignmentAction.DEACTIVATE);
        assertThat(refused.getAvailableActions()).isEmpty();
        // DELETE /staff/{id} refuses a head of department (409 staff.delete.isHead).
        assertThat(head.getAvailableActions()).isEmpty();
        // QA r111 P3-04: a new activation code is its own action, not « Réactiver ».
        assertThat(comesBack.getAvailableActions()).containsExactly(com.example.hms.payload.dto.AssignmentAction.REGENERATE_CODE);
        assertThat(staysOff.getAvailableActions()).isEmpty();
    }

    private static com.example.hms.payload.dto.StaffResponseDTO staffRow(UUID id, boolean active, UUID assignmentId) {
        com.example.hms.payload.dto.StaffResponseDTO row = new com.example.hms.payload.dto.StaffResponseDTO();
        row.setId(id.toString());
        row.setUserId(UUID.randomUUID().toString());
        row.setHospitalId(UUID.randomUUID().toString());
        row.setActive(active);
        row.setAssignmentId(assignmentId == null ? null : assignmentId.toString());
        return row;
    }
}
