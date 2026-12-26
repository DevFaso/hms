package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.DepartmentMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.DepartmentFilterDTO;
import com.example.hms.payload.dto.DepartmentMinimalDTO;
import com.example.hms.payload.dto.DepartmentRequestDTO;
import com.example.hms.payload.dto.DepartmentResponseDTO;
import com.example.hms.payload.dto.DepartmentStatsDTO;
import com.example.hms.payload.dto.DepartmentWithStaffDTO;
import com.example.hms.payload.dto.StaffMinimalDTO;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.UserRoleRepository;
import com.example.hms.security.provider.ClinicalHospitals;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.Locale;

@ExtendWith(MockitoExtension.class)
class DepartmentServiceImplTest {

    @Mock private DepartmentRepository departmentRepository;
    @Mock private DepartmentMapper departmentMapper;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffService staffService;
    @Mock private MessageSource messageSource;
    @Mock private AuthService authService;
    @Mock private UserRoleHospitalAssignmentRepository roleAssignmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleRepository userRoleRepository;
    @Mock private RoleValidator roleValidator;

    /** Review of #1739: a head is named under the staff row lock. */
    @Mock private com.example.hms.repository.StaffRepository staffRepository;

    @InjectMocks
    private DepartmentServiceImpl departmentService;

    private UUID deptId;
    private UUID hospitalId;
    private UUID staffId;
    private Department department;
    private Hospital hospital;
    private Staff staff;
    private User user;
    private Locale locale;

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

    @AfterEach
    void restoreMessageUtil() {
        com.example.hms.utility.MessageUtil.setMessageSource(
            (org.springframework.context.MessageSource) previousMessageUtilSource);
    }

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        routeMessageUtilToTheMock();
        // findClinicalById answers as the database does: the stubbed row, when it is a hospital.
        lenient().when(hospitalRepository.findClinicalById(any()))
            .thenAnswer(invocation -> hospitalRepository.findById(invocation.getArgument(0))
                .filter(ClinicalHospitals::isClinical));
        deptId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        locale = Locale.ENGLISH;

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");
        hospital.setCode("TH");

        user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("doctor@test.com");
        user.setFirstName("John");
        user.setLastName("Doe");

        staff = new Staff();
        staff.setId(staffId);
        staff.setUser(user);
        staff.setHospital(hospital);

        department = new Department();
        department.setId(deptId);
        department.setName("Cardiology");
        department.setDescription("Heart department");
        department.setEmail("cardio@test.com");
        department.setPhoneNumber("555-1234");
        department.setHospital(hospital);
        department.setHeadOfDepartment(staff);
        department.setStaffMembers(new HashSet<>());
        department.setDepartmentTranslations(new ArrayList<>());

        // Default: all existing tests run as SUPER_ADMIN (permissive path).
        // Tenant-isolation-specific tests override this per test.
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
    }

    @Test
    void getAllDepartments_returnsDepartments() {
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        dto.setId(deptId.toString());
        dto.setName("Cardiology");

        when(departmentRepository.findAllWithHospitalAndHead()).thenReturn(List.of(department));
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        List<DepartmentResponseDTO> result = departmentService.getAllDepartments(null, null, null, null, locale);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getName()).isEqualTo("Cardiology");
    }

    @Test
    void getAllDepartments_withPageable_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        dto.setName("Cardiology");

        when(departmentRepository.findAll(pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.getAllDepartments(pageable, locale);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getDepartmentById_returnsDepartment() {
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        dto.setId(deptId.toString());
        dto.setName("Cardiology");

        when(departmentRepository.findByIdWithHeadOfDepartment(deptId)).thenReturn(Optional.of(department));
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        DepartmentResponseDTO result = departmentService.getDepartmentById(deptId, locale);

        assertThat(result.getName()).isEqualTo("Cardiology");
    }

    @Test
    void getDepartmentById_throwsWhenNotFound() {
        when(departmentRepository.findByIdWithHeadOfDepartment(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.getDepartmentById(deptId, locale))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateDepartmentHead_updatesHead() {
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        dto.setId(deptId.toString());

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        DepartmentResponseDTO result = departmentService.updateDepartmentHead(deptId, staffId, locale);

        assertThat(result).isNotNull();
        verify(staffService).updateStaffDepartment("doctor@test.com", "Cardiology", "Test Hospital", locale);
    }

    /** Review of #1739: a head moved to another hospital while the naming waited for the staff row's lock. */
    @Test
    void reviewOf1739_aHeadMovedToAnotherHospitalUnderTheLockIsRefused() {
        department.setHeadOfDepartment(null);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(staffRepository.belongsToHospitalNow(staffId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> departmentService.updateDepartmentHead(deptId, staffId, locale))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staffId);
        order.verify(staffRepository).belongsToHospitalNow(staffId, hospitalId);
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void updateDepartmentHead_throwsWhenStaffFromDifferentHospital() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        staff.setHospital(otherHospital);

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);

        assertThatThrownBy(() -> departmentService.updateDepartmentHead(deptId, staffId, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("department.head.wrongHospital"));
    }

    @Test
    void getActiveDepartmentsMinimal_returnsMinimalList() {
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);
        when(departmentRepository.findByHospitalId(hospitalId)).thenReturn(List.of(department));

        List<DepartmentMinimalDTO> result = departmentService.getActiveDepartmentsMinimal(hospitalId, locale);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getName()).isEqualTo("Cardiology");
    }

    @Test
    void getActiveDepartmentsMinimal_ownHospital_includesContacts() {
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);
        when(departmentRepository.findByHospitalId(hospitalId)).thenReturn(List.of(department));

        List<DepartmentMinimalDTO> result = departmentService.getActiveDepartmentsMinimal(hospitalId, locale);

        assertThat(result.get(0).getEmail()).isEqualTo("cardio@test.com");
        assertThat(result.get(0).getPhoneNumber()).isEqualTo("555-1234");
    }

    @Test
    void getActiveDepartmentsMinimal_otherHospital_omitsContacts() {
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(roleValidator.getCurrentHospitalId()).thenReturn(UUID.randomUUID());
        when(departmentRepository.findByHospitalId(hospitalId)).thenReturn(List.of(department));

        List<DepartmentMinimalDTO> result = departmentService.getActiveDepartmentsMinimal(hospitalId, locale);

        assertThat(result.get(0).getEmail()).isNull();
        assertThat(result.get(0).getPhoneNumber()).isNull();
    }

    @Test
    void isHeadOfDepartment_returnsTrue() {
        when(departmentRepository.existsByHeadOfDepartment_Id(staffId)).thenReturn(true);
        assertThat(departmentService.isHeadOfDepartment(staffId, locale)).isTrue();
    }

    @Test
    void isHeadOfDepartment_returnsFalse() {
        when(departmentRepository.existsByHeadOfDepartment_Id(staffId)).thenReturn(false);
        assertThat(departmentService.isHeadOfDepartment(staffId, locale)).isFalse();
    }

    @Test
    void getDepartmentsByHospital_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.getDepartmentsByHospital(hospitalId, pageable, locale);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void searchDepartments_withNullQuery_returnsAll() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findAll(pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.searchDepartments(null, pageable, locale);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void searchDepartments_withBlankQuery_returnsAll() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findAll(pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.searchDepartments("   ", pageable, locale);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void searchDepartments_withQuery_usesSpecification() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.searchDepartments("card", pageable, locale);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void deleteDepartment_deletesSuccessfully() {
        when(departmentRepository.hasStaffMembers(deptId)).thenReturn(false);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));

        departmentService.deleteDepartment(deptId, locale);

        verify(departmentRepository).delete(department);
    }

    @Test
    void deleteDepartment_referencedWithoutForeignKey_isRefusedBeforeDelete_D601() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(departmentRepository.hasStaffMembers(deptId)).thenReturn(false);
        when(departmentRepository.existsByClinicalReference(deptId)).thenReturn(true);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("department.r7.deleteInUse"), any(), any(Locale.class)))
                .thenReturn("still used");

        assertThatThrownBy(() -> departmentService.deleteDepartment(deptId, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("department.r7.deleteInUse"))
                .hasMessage("still used");
        verify(departmentRepository, never()).delete(any(Department.class));
    }

    @Test
    void deleteDepartment_stillReferenced_saysWhy_D435() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(departmentRepository.hasStaffMembers(deptId)).thenReturn(false);
        doThrow(new org.springframework.dao.DataIntegrityViolationException("fk"))
                .when(departmentRepository).flush();
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("department.r7.deleteInUse"), any(), any(Locale.class)))
                .thenReturn("still used");

        assertThatThrownBy(() -> departmentService.deleteDepartment(deptId, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("department.r7.deleteInUse"))
                .hasMessage("still used");
    }

    @Test
    void deleteDepartment_throwsWhenHasStaff() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(departmentRepository.hasStaffMembers(deptId)).thenReturn(true);

        assertThatThrownBy(() -> departmentService.deleteDepartment(deptId, locale))
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("department.delete.withStaff"));
    }

    @Test
    void getDepartmentWithStaff_returnsFullDto() {
        department.setStaffMembers(Set.of(staff));
        StaffMinimalDTO staffMinimal = new StaffMinimalDTO(staffId, "John Doe", null);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.toMinimalDTO(staff)).thenReturn(staffMinimal);

        DepartmentWithStaffDTO result = departmentService.getDepartmentWithStaff(deptId, locale);

        assertThat(result.getDepartmentName()).isEqualTo("Cardiology");
        assertThat(result.getStaffMembers()).hasSize(1);
    }

    @Test
    void getDepartmentWithStaff_withNullStaffMembers_returnsEmptyList() {
        department.setStaffMembers(null);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));

        DepartmentWithStaffDTO result = departmentService.getDepartmentWithStaff(deptId, locale);

        assertThat(result.getStaffMembers()).isEmpty();
    }

    @Test
    void getDepartmentWithStaff_withNoHead_returnsNullHead() {
        department.setHeadOfDepartment(null);
        department.setStaffMembers(new HashSet<>());
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));

        DepartmentWithStaffDTO result = departmentService.getDepartmentWithStaff(deptId, locale);

        assertThat(result.getHeadOfDepartment()).isNull();
    }

    @Test
    void getDepartmentStatistics_returnsCounts() {
        Role doctorRole = new Role();
        doctorRole.setName("ROLE_DOCTOR");
        Role nurseRole = new Role();
        nurseRole.setName("ROLE_NURSE");

        UserRoleHospitalAssignment doctorAssignment = UserRoleHospitalAssignment.builder().role(doctorRole).build();
        UserRoleHospitalAssignment nurseAssignment = UserRoleHospitalAssignment.builder().role(nurseRole).build();

        Staff doctor = new Staff();
        doctor.setId(UUID.randomUUID());
        doctor.setAssignment(doctorAssignment);
        Staff nurse = new Staff();
        nurse.setId(UUID.randomUUID());
        nurse.setAssignment(nurseAssignment);

        Set<Staff> staffSet = new HashSet<>();
        staffSet.add(doctor);
        staffSet.add(nurse);
        department.setStaffMembers(staffSet);

        when(departmentRepository.findByIdWithTranslations(deptId)).thenReturn(Optional.of(department));

        DepartmentStatsDTO result = departmentService.getDepartmentStatistics(deptId, locale);

        assertThat(result.getTotalStaff()).isEqualTo(2);
        assertThat(result.getTotalDoctors()).isEqualTo(1);
        assertThat(result.getTotalNurses()).isEqualTo(1);
    }

    @Test
    void updateDepartment_updatesSuccessfully() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated Cardiology");
        dto.setHospitalId(hospitalId);
        dto.setCode("UC");

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("Updated Cardiology");

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        DepartmentResponseDTO result = departmentService.updateDepartment(deptId, dto, locale);

        assertThat(result.getName()).isEqualTo("Updated Cardiology");
    }

    @Test
    void filterDepartments_returnsFilteredPage() {
        DepartmentFilterDTO filter = DepartmentFilterDTO.builder()
                .hospitalId(hospitalId)
                .build();
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.filterDepartments(filter, pageable, locale);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getAllDepartments_withOrgFilterCriteria_usesSpecification() {
        UUID orgId = UUID.randomUUID();
        when(departmentRepository.findAll(any(Specification.class))).thenReturn(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        List<DepartmentResponseDTO> result = departmentService.getAllDepartments(orgId, null, "New York", null, locale);

        assertThat(result).hasSize(1);
        verify(departmentRepository).findAll(any(Specification.class));
    }

    @Test
    void getAllDepartments_withUnassignedOnly_usesSpecification() {
        when(departmentRepository.findAll(any(Specification.class))).thenReturn(List.of());

        List<DepartmentResponseDTO> result = departmentService.getAllDepartments(null, true, null, null, locale);

        assertThat(result).isEmpty();
        verify(departmentRepository).findAll(any(Specification.class));
    }

    @Test
    void getAllDepartments_emptyList_returnsEmpty() {
        when(departmentRepository.findAllWithHospitalAndHead()).thenReturn(List.of());

        List<DepartmentResponseDTO> result = departmentService.getAllDepartments(null, null, null, null, locale);

        assertThat(result).isEmpty();
    }

    // ========== createDepartment tests ==========

    @Test
    void createDepartment_success_minimal() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Neurology");
        dto.setCode("neuro");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("Neurology");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Neurology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        DepartmentResponseDTO result = departmentService.createDepartment(dto, locale);

        assertThat(result.getName()).isEqualTo("Neurology");
        verify(departmentRepository).save(department);
    }

    @Test
    void createDepartment_prefersActiveHospitalAdminAssignment() {
        // D26: an admin who also holds another role at the same hospital must not
        // hit "query did not return a unique result" — the admin assignment wins.
        UUID userId = UUID.randomUUID();
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Neurology");
        dto.setHospitalId(hospitalId);
        UserRoleHospitalAssignment adminAssignment = UserRoleHospitalAssignment.builder()
            .hospital(hospital).active(true).build();
        Department createdDepartment = new Department();
        createdDepartment.setName("Neurology");
        createdDepartment.setHospital(hospital);

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Neurology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            userId, hospitalId, "ROLE_HOSPITAL_ADMIN")).thenReturn(Optional.of(adminAssignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(adminAssignment))).thenReturn(createdDepartment);
        when(departmentRepository.save(createdDepartment)).thenReturn(createdDepartment);
        when(departmentMapper.toDepartmentResponseDTO(eq(createdDepartment), any(Locale.class)))
            .thenReturn(new DepartmentResponseDTO());

        departmentService.createDepartment(dto, locale);

        verify(departmentMapper).toDepartment(any(), eq(hospital), isNull(), eq(adminAssignment));
        verify(roleAssignmentRepository, never()).findFirstByUser_IdAndHospital_IdAndActiveTrue(any(), any());
    }

    @Test
    void createDepartment_nullDto_throwsIllegalArgument() {
        assertThatThrownBy(() -> departmentService.createDepartment(null, locale))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createDepartment_noHospitalIdOrName_throwsIllegalArgument() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Test");

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createDepartment_noName_throwsIllegalArgument() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void createDepartment_duplicateName_throwsConflict() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Cardiology");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Cardiology", hospitalId)).thenReturn(true);
        when(messageSource.getMessage(anyString(), any(), any(Locale.class))).thenReturn("Duplicate");

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void createDepartment_hospitalNotFoundById_throws() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Test");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createDepartment_atAProviderFacility_answersAsAnUnknownHospital() {
        // Provider plan AC-11: departments are clinical, so a pharmacy is not a
        // department destination; the same call at a hospital succeeds
        // (createDepartment_success_minimal). The super-admin's HOSPITAL_ADMIN
        // auto-provisioning therefore never targets a provider either.
        hospital.setFacilityType(com.example.hms.enums.FacilityType.PHARMACY);
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Neurology");
        dto.setCode("neuro");
        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        lenient().when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Neurology", hospitalId))
            .thenReturn(false);
        lenient().when(authService.getCurrentUserId()).thenReturn(userId);
        lenient().when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        lenient().when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment)))
            .thenReturn(department);
        lenient().when(departmentRepository.save(department)).thenReturn(department);

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class)
            .satisfies(ex -> assertThat(((ResourceNotFoundException) ex).getMessageKey()).isEqualTo("hospital.notfound"));
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void createDepartment_resolveHospitalByName() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalName("Test Hospital");
        dto.setName("ICU");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("ICU");

        when(hospitalRepository.findClinicalByNameIgnoreCase("Test Hospital")).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("ICU", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        DepartmentResponseDTO result = departmentService.createDepartment(dto, locale);
        assertThat(result.getName()).isEqualTo("ICU");
    }

    @Test
    void createDepartment_hospitalByNameNotFound_throws() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalName("NonexistentHospital");
        dto.setName("Test");

        when(hospitalRepository.findClinicalByNameIgnoreCase("NonexistentHospital")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createDepartment_withHeadOfDepartment() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Surgery");
        dto.setHeadOfDepartmentEmail("doctor@test.com");

        UUID userId = UUID.randomUUID();
        StaffResponseDTO staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());
        staffDto.setHospitalId(hospitalId.toString());
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("Surgery");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Surgery", hospitalId)).thenReturn(false);
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(staffDto));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), eq(staff), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        verify(staffService).getStaffEntityById(staffId, locale);
    }

    @Test
    void createDepartment_headEmailBlank_skipsHead() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Radiology");
        dto.setHeadOfDepartmentEmail("  ");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Radiology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        verify(staffService, never()).getStaffByUserEmail(anyString(), any());
    }

    @Test
    void createDepartment_superAdmin_noHospitalAdminYet_isRefusedAndNothingIsGranted() {
        // Review of #1246 (rule 1c): the super-admin used to be handed a HOSPITAL_ADMIN
        // assignment on its own account here. Nobody grants themselves a role.
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Lab");

        UUID superAdminId = UUID.randomUUID();
        Role hospitalAdminRole = new Role();
        hospitalAdminRole.setId(UUID.randomUUID());
        hospitalAdminRole.setName("ROLE_HOSPITAL_ADMIN");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Lab", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(superAdminId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(superAdminId, hospitalId)).thenReturn(Optional.empty());
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(true);
        when(roleRepository.findByCode("ROLE_HOSPITAL_ADMIN")).thenReturn(Optional.of(hospitalAdminRole));
        when(roleAssignmentRepository.findFirstByHospitalIdAndRole_Name(hospitalId, "ROLE_HOSPITAL_ADMIN"))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        verify(roleAssignmentRepository, never()).save(any(UserRoleHospitalAssignment.class));
        verify(userRoleRepository, never()).save(any(UserRole.class));
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void createDepartment_nonSuperAdmin_noAssignment_throws() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Lab");

        UUID userId = UUID.randomUUID();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Lab", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId)).thenReturn(Optional.empty());
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(false);

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createDepartment_nullLocale_usesDefault() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Oncology");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Oncology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, null);

        verify(departmentRepository).save(department);
    }

    // ========== updateDepartment tests ==========

    @Test
    void updateDepartment_withNewHead_updatesStaffDepartment() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated");
        dto.setHospitalId(hospitalId);
        dto.setCode("UPD");
        dto.setHeadOfDepartmentEmail("doctor@test.com");

        StaffResponseDTO staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());
        staffDto.setHospitalId(hospitalId.toString());

        // Current head is different from new head
        Staff currentHead = new Staff();
        currentHead.setId(UUID.randomUUID());
        department.setHeadOfDepartment(currentHead);

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(staffDto));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.updateDepartment(deptId, dto, locale);

        verify(staffService).updateStaffDepartment(eq("doctor@test.com"), anyString(), anyString(), eq(locale));
    }

    @Test
    void updateDepartment_sameHead_noStaffDepartmentUpdate() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated");
        dto.setHospitalId(hospitalId);
        dto.setCode("UPD");
        dto.setHeadOfDepartmentEmail("doctor@test.com");

        StaffResponseDTO staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());
        staffDto.setHospitalId(hospitalId.toString());

        // Same head
        department.setHeadOfDepartment(staff);

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(staffDto));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.updateDepartment(deptId, dto, locale);

        verify(staffService, never()).updateStaffDepartment(anyString(), anyString(), anyString(), any());
    }

    @Test
    void updateDepartment_noHead_noStaffLookup() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated");
        dto.setHospitalId(hospitalId);
        dto.setCode("UPD");
        // no headOfDepartmentEmail

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.updateDepartment(deptId, dto, locale);

        verify(staffService, never()).getStaffByUserEmail(anyString(), any());
    }

    @Test
    void updateDepartment_notFound_throws() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Test");
        when(departmentRepository.findById(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ========== deleteDepartment tests ==========

    @Test
    void deleteDepartment_notFound_throwsEntityNotFound() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.deleteDepartment(deptId, locale))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    // ========== getDepartmentStatistics edge case ==========

    @Test
    void getDepartmentStatistics_notFound_throws() {
        when(departmentRepository.findByIdWithTranslations(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.getDepartmentStatistics(deptId, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ========== updateDepartmentHead edge cases ==========

    @Test
    void updateDepartmentHead_departmentNotFound_throws() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.updateDepartmentHead(deptId, staffId, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ========== getDepartmentWithStaff edge case ==========

    @Test
    void getDepartmentWithStaff_notFound_throws() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> departmentService.getDepartmentWithStaff(deptId, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ========== filter with multiple criteria ==========

    @Test
    void filterDepartments_withMultipleFilters() {
        DepartmentFilterDTO filter = DepartmentFilterDTO.builder()
            .hospitalId(hospitalId)
            .name("Cardiology")
            .email("cardio@test.com")
            .active(true)
            .city("New York")
            .state("NY")
            .build();
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();

        when(departmentRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.filterDepartments(filter, pageable, locale);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getAllDepartments_withHospitalIdFilter() {
        when(departmentRepository.findAll(any(Specification.class))).thenReturn(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        List<DepartmentResponseDTO> result = departmentService.getAllDepartments(null, null, null, "CA", locale);
        assertThat(result).hasSize(1);
    }

    @Test
    void createDepartment_superAdmin_existingHospitalAssignment_reuses() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Pharmacy");

        UUID superAdminId = UUID.randomUUID();
        Role hospitalAdminRole = new Role();
        hospitalAdminRole.setId(UUID.randomUUID());
        hospitalAdminRole.setName("ROLE_HOSPITAL_ADMIN");

        UserRoleHospitalAssignment existingAssignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).role(hospitalAdminRole).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Pharmacy", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(superAdminId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(superAdminId, hospitalId))
            .thenReturn(Optional.empty());
        when(authService.hasRole("ROLE_SUPER_ADMIN")).thenReturn(true);
        when(roleRepository.findByCode("ROLE_HOSPITAL_ADMIN")).thenReturn(Optional.of(hospitalAdminRole));
        when(roleAssignmentRepository.findFirstByHospitalIdAndRole_Name(hospitalId, "ROLE_HOSPITAL_ADMIN"))
            .thenReturn(Optional.of(existingAssignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(existingAssignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        verify(userRepository, never()).findById(any());
    }

    /**
     * QA r112 R112-01 (behaviour change): an address that matches nobody at this hospital used to be dropped
     * silently on create, so the department was saved without the head the form asked for. It is refused on the
     * field, as an edit already did (R48).
     */
    @Test
    void createDepartment_headStaffNotFoundByEmail_isRefusedOnTheField() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Test");
        dto.setHeadOfDepartmentEmail("unknown@example.test");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Test", hospitalId)).thenReturn(false);
        when(staffService.getStaffByUserEmail("unknown@example.test", locale)).thenReturn(List.of());

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("department.head.emailUnknown");
        verify(staffService, never()).getStaffEntityById(any(), any());
        verify(departmentRepository, never()).save(any());
    }

    /** QA r112 R112-01: on create the head was the first staff row anywhere, another hospital's included. */
    @Test
    void createDepartment_anotherHospitalsStaffMemberIsNeverMadeHead() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Test");
        dto.setHeadOfDepartmentEmail("doctor@test.com");
        StaffResponseDTO elsewhere = new StaffResponseDTO();
        elsewhere.setId(UUID.randomUUID().toString());
        elsewhere.setHospitalId(UUID.randomUUID().toString());

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Test", hospitalId)).thenReturn(false);
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(elsewhere));

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("department.head.emailUnknown");
        verify(staffService, never()).getStaffEntityById(any(), any());
        verify(departmentRepository, never()).save(any());
    }

    /** QA r112 R112-01: a staff member who has left is never named head of a new department. */
    @Test
    void createDepartment_refusesAHeadWhoHasLeft() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Test");
        dto.setHeadOfDepartmentEmail("doctor@test.com");
        StaffResponseDTO staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());
        staffDto.setHospitalId(hospitalId.toString());
        staff.setActive(false);

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Test", hospitalId)).thenReturn(false);
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(staffDto));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        verify(departmentRepository, never()).save(any());
    }

    /** QA r112 R112-01: PUT /departments/{id}/update-head/{staffId} named anyone of the hospital, left or not. */
    @Test
    void updateDepartmentHead_refusesAStaffMemberWhoHasLeft() {
        department.setHeadOfDepartment(null);
        staff.setActive(false);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);

        assertThatThrownBy(() -> departmentService.updateDepartmentHead(deptId, staffId, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        verify(departmentRepository, never()).save(any());
        verify(staffService, never()).updateStaffDepartment(any(), any(), any(), any());
    }

    /** QA r112 R112-01: re-assigning the department's own head is no new work; it stays editable after they left. */
    @Test
    void updateDepartmentHead_keepsTheCurrentHeadWhoHasLeft() {
        department.setHeadOfDepartment(staff);
        staff.setActive(false);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(new DepartmentResponseDTO());

        assertThat(departmentService.updateDepartmentHead(deptId, staffId, locale)).isNotNull();
    }

    /** QA r112 R112-01: naming a new head on an edit refuses one who has left. */
    @Test
    void updateDepartment_refusesANewHeadWhoHasLeft() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated");
        dto.setHospitalId(hospitalId);
        dto.setCode("UPD");
        dto.setHeadOfDepartmentEmail("doctor@test.com");
        StaffResponseDTO staffDto = new StaffResponseDTO();
        staffDto.setId(staffId.toString());
        staffDto.setHospitalId(hospitalId.toString());
        staff.setActive(false);
        Staff currentHead = new Staff();
        currentHead.setId(UUID.randomUUID());
        department.setHeadOfDepartment(currentHead);

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffService.getStaffByUserEmail("doctor@test.com", locale)).thenReturn(List.of(staffDto));
        when(staffService.getStaffEntityById(staffId, locale)).thenReturn(staff);

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, locale))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void updateDepartment_headEmailEmpty_skipsLookup() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Updated");
        dto.setHospitalId(hospitalId);
        dto.setCode("UPD");
        dto.setHeadOfDepartmentEmail("");

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.updateDepartment(deptId, dto, locale);

        verify(staffService, never()).getStaffByUserEmail(anyString(), any());
    }

    @Test
    void createDepartment_codeNormalization() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Pediatrics");
        dto.setCode("  peds  ");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Pediatrics", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        assertThat(dto.getCode()).isEqualTo("PEDS");
    }

    @Test
    void createDepartment_nullCode_remainsNull() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Dermatology");
        dto.setCode(null);

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Dermatology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        assertThat(dto.getCode()).isNull();
    }

    // ========== Tenant Isolation Tests ==========

    @Test
    void createDepartment_hospitalAdmin_forcesActiveHospitalId() {
        // HOSPITAL_ADMIN → enforceHospitalScopeOnDto should override dto.hospitalId
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Neurology");
        // dto.hospitalId intentionally NOT set — enforcement should fill it

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("Neurology");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Neurology", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        DepartmentResponseDTO result = departmentService.createDepartment(dto, locale);

        assertThat(result.getName()).isEqualTo("Neurology");
        // The dto's hospitalId should have been forced to the active hospital
        assertThat(dto.getHospitalId()).isEqualTo(hospitalId);
    }

    @Test
    void createDepartment_hospitalAdmin_matchingHospitalId_succeeds() {
        // HOSPITAL_ADMIN sends DTO with their own hospital — should pass
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);  // matches active hospital
        dto.setName("Orthopedics");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Orthopedics", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        verify(departmentRepository).save(department);
    }

    @Test
    void createDepartment_hospitalAdmin_crossHospitalId_throwsAccessDenied() {
        // HOSPITAL_ADMIN sends DTO with a DIFFERENT hospital → must be rejected.
        // Surface as AccessDeniedException so GlobalExceptionHandler returns 403,
        // not the 500 that BusinessRuleException would produce (it is unmapped).
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(otherHospitalId); // cross-hospital attempt!
        dto.setName("Evil Dept");

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
            .hasMessageContaining("assigned hospital");
    }

    @Test
    void createDepartment_superAdmin_anyHospitalId_succeeds() {
        // SUPER_ADMIN can target any hospital (default setUp already sets isSuperAdminFromAuth=true)
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("SuperAdminDept");

        UUID userId = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .user(user).hospital(hospital).active(true).build();
        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("SuperAdminDept", hospitalId)).thenReturn(false);
        when(authService.getCurrentUserId()).thenReturn(userId);
        when(roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
            .thenReturn(Optional.of(assignment));
        when(departmentMapper.toDepartment(any(), eq(hospital), isNull(), eq(assignment))).thenReturn(department);
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        departmentService.createDepartment(dto, locale);

        verify(departmentRepository).save(department);
        // roleValidator.requireActiveHospitalId should never be called for super-admin
        verify(roleValidator, never()).requireActiveHospitalId();
    }

    @Test
    void updateDepartment_hospitalAdmin_crossHospitalEntity_throwsNotFound() {
        // HOSPITAL_ADMIN scoped to hospitalId tries to update a department in a different hospital
        UUID otherHospitalId = UUID.randomUUID();
        Hospital otherHospital = new Hospital();
        otherHospital.setId(otherHospitalId);
        otherHospital.setName("Other Hospital");
        department.setHospital(otherHospital);

        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(otherHospitalId);
        dto.setName("Cross Update");

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateDepartment_hospitalAdmin_ownHospital_succeeds() {
        // HOSPITAL_ADMIN updates a department in their own hospital
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Updated Cardiology");
        dto.setCode("UC");

        DepartmentResponseDTO responseDto = new DepartmentResponseDTO();
        responseDto.setName("Updated Cardiology");

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(responseDto);

        DepartmentResponseDTO result = departmentService.updateDepartment(deptId, dto, locale);

        assertThat(result.getName()).isEqualTo("Updated Cardiology");
    }

    @Test
    void deleteDepartment_hospitalAdmin_crossHospital_throwsNotFound() {
        // HOSPITAL_ADMIN scoped to hospitalId tries to delete a department in another hospital
        UUID otherHospitalId = UUID.randomUUID();
        Hospital otherHospital = new Hospital();
        otherHospital.setId(otherHospitalId);
        otherHospital.setName("Other Hospital");
        department.setHospital(otherHospital);

        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));

        assertThatThrownBy(() -> departmentService.deleteDepartment(deptId, locale))
            .isInstanceOf(ResourceNotFoundException.class);

        // delete should never be called
        verify(departmentRepository, never()).delete(any(Department.class));
    }

    @Test
    void deleteDepartment_hospitalAdmin_ownHospital_succeeds() {
        // HOSPITAL_ADMIN deletes a department in their own hospital
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(departmentRepository.hasStaffMembers(deptId)).thenReturn(false);

        departmentService.deleteDepartment(deptId, locale);

        verify(departmentRepository).delete(department);
    }

    // ========== Tenant-scoping on READ paths ==========
    // These cover the gap Copilot flagged: prior to this guard, non-super-admins could
    // list / read / search / filter departments belonging to other hospitals.

    @Test
    void getAllDepartments_nonSuperAdmin_pinsFilterToActiveHospital() {
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findAll(any(Specification.class))).thenReturn(List.of(department));
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        // No caller-supplied filters — guard should still scope by active hospital.
        List<DepartmentResponseDTO> result =
            departmentService.getAllDepartments(null, null, null, null, locale);

        assertThat(result).hasSize(1);
        // findAllWithHospitalAndHead() (the unfiltered path) must NOT be hit.
        verify(departmentRepository, never()).findAllWithHospitalAndHead();
        verify(departmentRepository).findAll(any(Specification.class));
    }

    @Test
    void getAllDepartments_pageable_nonSuperAdmin_usesFindByHospitalId() {
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.getAllDepartments(pageable, locale);

        assertThat(result.getContent()).hasSize(1);
        verify(departmentRepository).findByHospitalId(hospitalId, pageable);
        verify(departmentRepository, never()).findAll(pageable);
    }

    @Test
    void getDepartmentById_nonSuperAdmin_otherHospital_throwsNotFound() {
        // Returning ResourceNotFound (not 403) so cross-hospital existence is not leaked.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital otherHospital = new Hospital();
        otherHospital.setId(otherHospitalId);
        department.setHospital(otherHospital);

        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        when(departmentRepository.findByIdWithHeadOfDepartment(deptId)).thenReturn(Optional.of(department));

        assertThatThrownBy(() -> departmentService.getDepartmentById(deptId, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getDepartmentById_nonSuperAdmin_ownHospital_succeeds() {
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findByIdWithHeadOfDepartment(deptId)).thenReturn(Optional.of(department));
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        DepartmentResponseDTO result = departmentService.getDepartmentById(deptId, locale);

        assertThat(result).isNotNull();
    }

    @Test
    void getDepartmentsByHospital_nonSuperAdmin_crossHospital_throwsAccessDenied() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        Pageable pageable = PageRequest.of(0, 10);

        assertThatThrownBy(() -> departmentService.getDepartmentsByHospital(otherHospitalId, pageable, locale))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
            .hasMessageContaining("assigned hospital");

        verify(departmentRepository, never()).findByHospitalId(any(UUID.class), any(Pageable.class));
    }

    @Test
    void getDepartmentsByHospital_nonSuperAdmin_ownHospital_succeeds() {
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result =
            departmentService.getDepartmentsByHospital(hospitalId, pageable, locale);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void getActiveDepartmentsMinimal_crossHospital_isANameOnlyDirectoryOfActiveDepartments() {
        // QA D118: a referral picks the RECEIVING hospital's department. This
        // used to throw AccessDenied (a silent 403 in the referral form).
        UUID otherHospitalId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorId);
        when(roleValidator.isDoctor(doctorId, hospitalId)).thenReturn(true);
        Department open = Department.builder().name("Pediatrie").email("ped@example.test")
            .phoneNumber("+22600000000").build();
        open.setId(UUID.randomUUID());
        open.setActive(true);
        Department closed = Department.builder().name("Ferme").build();
        closed.setId(UUID.randomUUID());
        closed.setActive(false);
        when(departmentRepository.findByHospitalId(otherHospitalId)).thenReturn(List.of(open, closed));

        List<DepartmentMinimalDTO> result = departmentService.getActiveDepartmentsMinimal(otherHospitalId, locale);

        assertThat(result).extracting(DepartmentMinimalDTO::getName).containsExactly("Pediatrie");
        assertThat(result.get(0).getEmail()).isNull();
        assertThat(result.get(0).getPhoneNumber()).isNull();
    }

    @Test
    void getActiveDepartmentsMinimal_crossHospital_refusedToAHospitalAdmin() {
        // QA D145: admin A listed hospital B's departments through this endpoint.
        UUID otherHospitalId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(adminId);

        assertThatThrownBy(() -> departmentService.getActiveDepartmentsMinimal(otherHospitalId, locale))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(departmentRepository, never()).findByHospitalId(otherHospitalId);
    }

    @Test
    void searchDepartments_nonSuperAdmin_addsHospitalPredicate() {
        // Even with no query text, non-super-admin must search through a Specification
        // (so the hospital predicate is applied) instead of an unfiltered findAll.
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        Page<DepartmentResponseDTO> result = departmentService.searchDepartments(null, pageable, locale);

        assertThat(result.getContent()).hasSize(1);
        verify(departmentRepository).findAll(any(Specification.class), eq(pageable));
        verify(departmentRepository, never()).findAll(pageable);
    }

    @Test
    void filterDepartments_nonSuperAdmin_forcesActiveHospitalIdOnFilter() {
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        DepartmentFilterDTO filter = DepartmentFilterDTO.builder().build();
        Pageable pageable = PageRequest.of(0, 10);
        Page<Department> page = new PageImpl<>(List.of(department));
        DepartmentResponseDTO dto = new DepartmentResponseDTO();
        when(departmentRepository.findAll(any(Specification.class), eq(pageable))).thenReturn(page);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class))).thenReturn(dto);

        departmentService.filterDepartments(filter, pageable, locale);

        // Guard mutates the input filter with the caller's active hospital.
        assertThat(filter.getHospitalId()).isEqualTo(hospitalId);
    }

    @Test
    void filterDepartments_nonSuperAdmin_crossHospitalFilter_throwsAccessDenied() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        DepartmentFilterDTO filter = DepartmentFilterDTO.builder().hospitalId(otherHospitalId).build();
        Pageable pageable = PageRequest.of(0, 10);

        assertThatThrownBy(() -> departmentService.filterDepartments(filter, pageable, locale))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
            .hasMessageContaining("assigned hospital");

        verify(departmentRepository, never()).findAll(any(Specification.class), any(Pageable.class));
    }

    // ── QA D281: department names and codes are unique per hospital, on create AND update ──

    @Test
    void createDepartment_duplicateCode_throwsConflict_D281() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setHospitalId(hospitalId);
        dto.setName("Cardiologie 2");
        dto.setCode("card");

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalId("Cardiologie 2", hospitalId)).thenReturn(false);
        // Codes are normalised to upper case before the check.
        when(departmentRepository.existsByCodeIgnoreCaseAndHospitalId("CARD", hospitalId)).thenReturn(true);
        when(messageSource.getMessage(eq("department.code.duplicate"), any(), any(Locale.class))).thenReturn("Duplicate code");

        assertThatThrownBy(() -> departmentService.createDepartment(dto, locale))
            .isInstanceOf(ConflictException.class);
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void updateDepartment_renameOntoAnotherDepartmentsName_throwsConflict_D281() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Pediatrie");
        dto.setHospitalId(hospitalId);
        dto.setCode("CARD");

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByNameIgnoreCaseAndHospitalIdAndIdNot("Pediatrie", hospitalId, deptId)).thenReturn(true);
        when(messageSource.getMessage(eq("department.duplicate"), any(), any(Locale.class))).thenReturn("Duplicate");

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, locale))
            .isInstanceOf(ConflictException.class);
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void updateDepartment_codeOfAnotherDepartment_throwsConflict_D281() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Cardiology");
        dto.setHospitalId(hospitalId);
        dto.setCode("ped");

        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.existsByCodeIgnoreCaseAndHospitalIdAndIdNot("PED", hospitalId, deptId)).thenReturn(true);
        when(messageSource.getMessage(eq("department.code.duplicate"), any(), any(Locale.class))).thenReturn("Duplicate code");

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, locale))
            .isInstanceOf(ConflictException.class);
        verify(departmentRepository, never()).save(any());
    }

    @Test
    void updateDepartmentHead_ofAnotherHospitalsDepartment_isNotFound() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> departmentService.updateDepartmentHead(deptId, staffId, locale))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(departmentRepository, never()).save(any());
    }

    // ========== R48: an edit never drops what it does not touch ==========

    private com.example.hms.model.DepartmentTranslation translation(String language, String name) {
        com.example.hms.model.DepartmentTranslation t = new com.example.hms.model.DepartmentTranslation();
        t.setLanguageCode(language);
        t.setLanguage(language);
        t.setName(name);
        t.setDepartment(department);
        return t;
    }

    /** The portal's edit form: name, code, phone, active; no head, no translations, no bed capacity. */
    private DepartmentRequestDTO portalPhoneEdit() {
        DepartmentRequestDTO dto = new DepartmentRequestDTO();
        dto.setName("Médecine générale");
        dto.setHospitalId(hospitalId);
        dto.setCode("MG");
        dto.setPhoneNumber("+22625361240");
        return dto;
    }

    private void stubEditWithTheRealMapper() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(departmentRepository.save(department)).thenReturn(department);
        when(departmentMapper.toDepartmentResponseDTO(eq(department), any(Locale.class)))
            .thenReturn(new DepartmentResponseDTO());
        org.mockito.Mockito.doAnswer(invocation -> {
            new DepartmentMapper().updateDepartmentFromDto(invocation.getArgument(0), invocation.getArgument(1),
                invocation.getArgument(2), invocation.getArgument(3));
            return null;
        }).when(departmentMapper).updateDepartmentFromDto(any(), any(), any(), any());
    }

    @Test
    void updateDepartment_phoneEdit_keepsTranslationsHeadAndBeds_R48() {
        department.setName("Médecine générale");
        department.setBedCapacity(24);
        department.getDepartmentTranslations().add(translation("fr", "Médecine générale"));
        department.getDepartmentTranslations().add(translation("en", "General medicine"));
        stubEditWithTheRealMapper();

        departmentService.updateDepartment(deptId, portalPhoneEdit(), Locale.FRENCH);

        assertThat(department.getPhoneNumber()).isEqualTo("+22625361240");
        assertThat(department.getDepartmentTranslations())
            .extracting(com.example.hms.model.DepartmentTranslation::getLanguageCode,
                com.example.hms.model.DepartmentTranslation::getName)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("fr", "Médecine générale"),
                org.assertj.core.groups.Tuple.tuple("en", "General medicine"));
        assertThat(department.getHeadOfDepartment()).isSameAs(staff);
        assertThat(department.getBedCapacity()).isEqualTo(24);
    }

    @Test
    void updateDepartment_unchangedFrenchSave_keepsBaseNameAndOtherTranslations_D1790() {
        department.setName("Cardiology base");
        department.setDescription("Base description");
        department.getDepartmentTranslations().add(translation("fr", "Cardiologie"));
        department.getDepartmentTranslations().add(translation("en", "Cardiology"));
        department.getDepartmentTranslations().add(translation("es", "Cardiologia"));
        stubEditWithTheRealMapper();
        DepartmentRequestDTO dto = portalPhoneEdit();
        dto.setName("Cardiologie");

        departmentService.updateDepartment(deptId, dto, Locale.FRENCH);

        assertThat(department.getName()).isEqualTo("Cardiology base");
        assertThat(department.getDescription()).isEqualTo("Base description");
        assertThat(department.getDepartmentTranslations())
            .extracting(com.example.hms.model.DepartmentTranslation::getLanguageCode,
                com.example.hms.model.DepartmentTranslation::getName)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("fr", "Cardiologie"),
                org.assertj.core.groups.Tuple.tuple("en", "Cardiology"),
                org.assertj.core.groups.Tuple.tuple("es", "Cardiologia"));
    }

    @Test
    void updateDepartment_rename_rewritesOnlyTheCallersLanguage_R48() {
        department.getDepartmentTranslations().add(translation("fr", "Cardiologie"));
        department.getDepartmentTranslations().add(translation("en", "Cardiology"));
        stubEditWithTheRealMapper();
        DepartmentRequestDTO dto = portalPhoneEdit();
        dto.setName("Cardiologie adulte");

        departmentService.updateDepartment(deptId, dto, Locale.FRENCH);

        assertThat(department.getDepartmentTranslations())
            .extracting(com.example.hms.model.DepartmentTranslation::getLanguageCode,
                com.example.hms.model.DepartmentTranslation::getName)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("fr", "Cardiologie adulte"),
                org.assertj.core.groups.Tuple.tuple("en", "Cardiology"));
    }

    @Test
    void updateDepartment_sentTranslationsReplaceThem_andABlankHeadClearsIt_R48() {
        department.getDepartmentTranslations().add(translation("fr", "Cardiologie"));
        stubEditWithTheRealMapper();
        DepartmentRequestDTO dto = portalPhoneEdit();
        dto.setHeadOfDepartmentEmail("");
        com.example.hms.payload.dto.DepartmentTranslationRequestDTO es =
            new com.example.hms.payload.dto.DepartmentTranslationRequestDTO();
        es.setLanguageCode("es");
        es.setName("Cardiología");
        dto.setTranslations(List.of(es));

        departmentService.updateDepartment(deptId, dto, Locale.FRENCH);

        assertThat(department.getDepartmentTranslations())
            .extracting(com.example.hms.model.DepartmentTranslation::getLanguageCode)
            .containsExactly("es");
        assertThat(department.getHeadOfDepartment()).isNull();
    }

    @Test
    void updateDepartment_movedToAnotherHospital_isRefusedOnTheHospitalField_D1790() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        other.setName("Other");
        other.setCode("OT");
        department.setHospital(other);
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, portalPhoneEdit(), Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("hospitalId");
                assertThat(e.getMessage()).contains("department.hospital.immutable");
            });
        assertThat(department.getHospital()).isSameAs(other);
        assertThat(department.getHeadOfDepartment()).isSameAs(staff);
    }

    @Test
    void updateDepartment_translationsSent_stillKeepBaseNameOfTheCallersLanguage_D1790() {
        department.setName("Cardiology base");
        department.getDepartmentTranslations().add(translation("fr", "Cardiologie"));
        stubEditWithTheRealMapper();
        DepartmentRequestDTO dto = portalPhoneEdit();
        dto.setName("Cardiologie adulte");
        com.example.hms.payload.dto.DepartmentTranslationRequestDTO fr =
            new com.example.hms.payload.dto.DepartmentTranslationRequestDTO();
        fr.setLanguageCode("fr");
        fr.setName("Cardiologie adulte");
        dto.setTranslations(List.of(fr));

        departmentService.updateDepartment(deptId, dto, Locale.FRENCH);

        assertThat(department.getName()).isEqualTo("Cardiology base");
        assertThat(department.getDepartmentTranslations())
            .extracting(com.example.hms.model.DepartmentTranslation::getName)
            .containsExactly("Cardiologie adulte");
    }

    @Test
    void updateDepartment_headEmailMatchingNoStaffHere_isRefusedOnTheField_R48() {
        when(departmentRepository.findById(deptId)).thenReturn(Optional.of(department));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        StaffResponseDTO elsewhere = new StaffResponseDTO();
        elsewhere.setId(UUID.randomUUID().toString());
        elsewhere.setHospitalId(UUID.randomUUID().toString());
        when(staffService.getStaffByUserEmail("typo@test.com", Locale.FRENCH)).thenReturn(List.of(elsewhere));
        DepartmentRequestDTO dto = portalPhoneEdit();
        dto.setHeadOfDepartmentEmail("typo@test.com");

        assertThatThrownBy(() -> departmentService.updateDepartment(deptId, dto, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(ex -> assertThat(((com.example.hms.exception.FieldBusinessException) ex).getField())
                .isEqualTo("headOfDepartmentEmail"));
        assertThat(department.getHeadOfDepartment()).isSameAs(staff);
        verify(departmentRepository, never()).save(any());
    }
}
