package com.example.hms.service;

import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.enums.StaffLeaveType;
import com.example.hms.mapper.StaffSchedulingMapper;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.StaffShift;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.model.User;
import com.example.hms.payload.dto.StaffLeaveResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Finding SCH1 (owner's provisional policy, 2026-12-10): the planning showed everyone with scheduling access that a
 * colleague was on sick leave.
 *
 * <p>The class this guards: a leave request mapped for a reader without asking whether that reader may know why.
 * The person on leave, whoever filed the request, the hospital's administrator, the super-admin and the head of the
 * department who decides it read the real type; anyone else reads « Absence », with no reason and no manager's
 * note. The mapper cannot be called without that answer, and nothing else builds the response.
 */
@DisplayName("SCH1: why a colleague is away is read only by those it concerns")
class StaffLeavePrivacyTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private final StaffShiftRepository shifts = mock(StaffShiftRepository.class);
    private final StaffLeaveRequestRepository leaves = mock(StaffLeaveRequestRepository.class);
    private final StaffRepository staffRepository = mock(StaffRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);

    private final UUID hospitalId = UUID.randomUUID();
    private final User nurseOnLeave = user();
    private final User filer = user();
    private final User colleague = user();
    private final User administrator = user();
    private final User head = user();
    private final Staff headStaff = staff(head);
    private StaffSchedulingServiceImpl service;
    private StaffLeaveRequest sickLeave;

    private static User user() {
        User user = new User();
        user.setId(UUID.randomUUID());
        return user;
    }

    private static Staff staff(User user) {
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        return staff;
    }

    @BeforeEach
    void setUp() {
        service = new StaffSchedulingServiceImpl(shifts, leaves, staffRepository,
            mock(HospitalRepository.class), mock(DepartmentRepository.class), mock(StaffAvailabilityRepository.class),
            new StaffSchedulingMapper(), roles, mock(MessageSource.class), mock(UserRepository.class),
            Clock.systemDefaultZone());
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Department ward = new Department();
        ward.setId(UUID.randomUUID());
        ward.setHeadOfDepartment(headStaff);
        Staff onLeave = staff(nurseOnLeave);
        onLeave.setDepartment(ward);
        sickLeave = StaffLeaveRequest.builder().staff(onLeave).hospital(hospital).department(ward)
            .leaveType(StaffLeaveType.SICK).status(StaffLeaveStatus.APPROVED)
            .startDate(LocalDate.now()).endDate(LocalDate.now().plusDays(3))
            .requiresCoverage(true).reason("Hospitalised").managerNote("Medical certificate received")
            .requestedBy(filer).build();
        sickLeave.setId(UUID.randomUUID());
        when(leaves.findByHospital_IdAndStartDateBetweenOrderByStartDateAsc(any(), any(), any()))
            .thenReturn(List.of(sickLeave));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(any())).thenReturn(Optional.empty());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(head.getId())).thenReturn(Optional.of(headStaff));
        when(roles.isHospitalAdmin(administrator.getId(), hospitalId)).thenReturn(true);
        // The list's hospitalId is the acting one: HospitalIdNarrowingInterceptor pins it.
        ActingScopeTestSupport.actingAt(administrator.getId(), hospitalId);
    }

    @AfterEach
    void clearTheScope() {
        ActingScopeTestSupport.clear();
    }

    /** The planning of the person on leave, and of their department, asked with no hospital named. */
    private List<Integer> rowsByPersonAndDepartment() {
        UUID person = sickLeave.getStaff().getId();
        UUID ward = sickLeave.getDepartment().getId();
        return List.of(
            service.findLeaves(null, null, person, null, null, Locale.ENGLISH).size(),
            service.findLeaves(null, ward, null, null, null, Locale.ENGLISH).size(),
            service.findShifts(null, null, person, null, null, Locale.ENGLISH).size(),
            service.findShifts(null, ward, null, null, null, Locale.ENGLISH).size());
    }

    @Test
    @DisplayName("review of #1759: with no filter, a refused scope is asked for a hospital, never read as global view")
    void aRefusedScopeIsNotGlobalView() {
        when(roles.isSuperAdminFromAuth()).thenReturn(true);
        worksAtNoneSelected(administrator.getId(), hospitalId, UUID.randomUUID());

        assertThatThrownBy(() -> service.findLeaves(null, null, null, null, null, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> service.findShifts(null, null, null, null, null, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        verify(leaves, never()).findByStartDateBetweenOrderByStartDateAsc(any(), any());
        verify(shifts, never()).findByShiftDateBetweenOrderByShiftDateAscStartTimeAsc(any(), any());
    }

    /** The leave, and a shift of the same person, found by person and by department. */
    private void aPlannedShiftAndLeave() {
        StaffShift shift = StaffShift.builder().staff(sickLeave.getStaff()).hospital(sickLeave.getHospital())
            .department(sickLeave.getDepartment()).shiftDate(LocalDate.now())
            .startTime(java.time.LocalTime.of(8, 0)).endTime(java.time.LocalTime.of(16, 0))
            .notes("Covers the night desk").build();
        when(leaves.findByStaff_IdAndStartDateBetweenOrderByStartDateAsc(any(), any(), any()))
            .thenReturn(List.of(sickLeave));
        when(leaves.findByDepartment_IdAndStartDateBetweenOrderByStartDateAsc(any(), any(), any()))
            .thenReturn(List.of(sickLeave));
        when(shifts.findByStaff_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(any(), any(), any()))
            .thenReturn(List.of(shift));
        when(shifts.findByDepartment_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(any(), any(), any()))
            .thenReturn(List.of(shift));
    }

    /** A caller who works at these hospitals and has selected none. */
    private static void worksAtNoneSelected(UUID caller, UUID... hospitals) {
        ActingScopeTestSupport.clear();
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(caller)
            .permittedHospitalIds(java.util.Set.of(hospitals)).staffHospitalIds(java.util.Set.of(hospitals))
            .scopeRefusal(ActingScope.Reason.AMBIGUOUS).build());
    }

    @Test
    @DisplayName("review of #1759: everyone reads their own shifts and leaves, whichever hospital they act at")
    void onesOwnPlanningIsReadEverywhere() {
        aPlannedShiftAndLeave();
        UUID self = nurseOnLeave.getId();
        when(roles.getCurrentUserId()).thenReturn(self);

        // By person: their own rows. By department: the acting hospital only.
        ActingScopeTestSupport.actingAt(self, UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 0, 1, 0);
        worksAtNoneSelected(self, UUID.randomUUID(), UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 0, 1, 0);
    }

    @Test
    @DisplayName("review of #1759: with none selected, a colleague's planning is read at the hospitals the caller works at")
    void aCallerOfSeveralHospitalsReadsWhereTheyWork() {
        aPlannedShiftAndLeave();
        UUID caller = colleague.getId();
        when(roles.getCurrentUserId()).thenReturn(caller);

        worksAtNoneSelected(caller, hospitalId, UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 0, 1, 0);
        worksAtNoneSelected(caller, UUID.randomUUID(), UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(0, 0, 0, 0);
        // A colleague still reads « Absence », not why.
        worksAtNoneSelected(caller, hospitalId, UUID.randomUUID());
        assertThat(service.findLeaves(null, null, sickLeave.getStaff().getId(), null, null, Locale.ENGLISH).get(0)
            .reason()).isNull();
    }

    @Test
    @DisplayName("follow-up to #1752: leaves and shifts asked by person or department stay in the acting hospital")
    void aPersonOrDepartmentIsReadAtTheActingHospital() {
        aPlannedShiftAndLeave();
        UUID caller = UUID.randomUUID();

        ActingScopeTestSupport.actingAt(caller, hospitalId);
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 1, 1, 1);
        ActingScopeTestSupport.actingAt(caller, UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(0, 0, 0, 0);

        when(roles.isSuperAdminFromAuth()).thenReturn(true);
        ActingScopeTestSupport.superAdminAt(caller, UUID.randomUUID());
        assertThat(rowsByPersonAndDepartment()).containsExactly(0, 0, 0, 0);
        ActingScopeTestSupport.superAdminAt(caller, hospitalId);
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 1, 1, 1);
        ActingScopeTestSupport.clear();
        ActingScopeTestSupport.globalSuperAdmin(caller);
        assertThat(rowsByPersonAndDepartment()).containsExactly(1, 1, 1, 1);
    }

    @Test
    @DisplayName("follow-up to #1752: with no filter, a super-admin who selected a hospital reads that one's planning")
    void theUnfilteredPlanningFollowsTheSelectedHospital() {
        when(roles.isSuperAdminFromAuth()).thenReturn(true);
        when(roles.getCurrentHospitalId()).thenReturn(hospitalId);
        ActingScopeTestSupport.superAdminAt(UUID.randomUUID(), hospitalId);

        assertThat(service.findLeaves(null, null, null, null, null, Locale.ENGLISH)).hasSize(1);
        service.findShifts(null, null, null, null, null, Locale.ENGLISH);

        verify(leaves, never()).findByStartDateBetweenOrderByStartDateAsc(any(), any());
        verify(shifts, never()).findByShiftDateBetweenOrderByShiftDateAscStartTimeAsc(any(), any());
    }

    private StaffLeaveResponseDTO readBy(User reader) {
        when(roles.getCurrentUserId()).thenReturn(reader.getId());
        return service.findLeaves(hospitalId, null, null, null, null, Locale.ENGLISH).get(0);
    }

    private static void assertReadsWhy(StaffLeaveResponseDTO leave) {
        assertThat(leave.leaveType()).isEqualTo("SICK");
        assertThat(leave.reason()).isEqualTo("Hospitalised");
        assertThat(leave.managerNote()).isEqualTo("Medical certificate received");
    }

    @Test
    @DisplayName("a colleague with planning access reads « Absence »: no type, no reason, no manager's note")
    void aColleagueReadsAnAbsence() {
        StaffLeaveResponseDTO leave = readBy(colleague);

        assertThat(leave.leaveType()).isEqualTo(StaffLeaveResponseDTO.NEUTRAL_LEAVE_TYPE).isEqualTo("ABSENCE");
        assertThat(leave.reason()).isNull();
        assertThat(leave.managerNote()).isNull();
        // What a planning is for stays: who is away, when, and whether cover is needed.
        assertThat(leave.staffId()).isEqualTo(sickLeave.getStaff().getId());
        assertThat(leave.startDate()).isEqualTo(sickLeave.getStartDate());
        assertThat(leave.endDate()).isEqualTo(sickLeave.getEndDate());
        assertThat(leave.status()).isEqualTo(StaffLeaveStatus.APPROVED);
        assertThat(leave.requiresCoverage()).isTrue();
    }

    @Test
    @DisplayName("an administrator of another hospital, or with no session user, reads « Absence » too")
    void anOutsiderReadsAnAbsence() {
        User elsewhere = user();
        when(roles.isHospitalAdmin(elsewhere.getId(), UUID.randomUUID())).thenReturn(true);
        assertThat(readBy(elsewhere).leaveType()).isEqualTo("ABSENCE");

        when(roles.getCurrentUserId()).thenReturn(null);
        assertThat(service.findLeaves(hospitalId, null, null, null, null, Locale.ENGLISH).get(0).leaveType())
            .isEqualTo("ABSENCE");
    }

    @Test
    @DisplayName("the person on leave and whoever filed the request read the real type")
    void thePersonConcernedReadsWhy() {
        assertReadsWhy(readBy(nurseOnLeave));
        assertReadsWhy(readBy(filer));
    }

    @Test
    @DisplayName("the hospital's administrator, the super-admin and the deciding head of department read the real type")
    void thoseWhoDecideOrAdministerReadWhy() {
        assertReadsWhy(readBy(administrator));
        assertReadsWhy(readBy(head));

        User superAdmin = user();
        when(roles.getCurrentUserId()).thenReturn(superAdmin.getId());
        when(roles.isSuperAdminFromAuth()).thenReturn(true);
        assertReadsWhy(service.findLeaves(hospitalId, null, null, null, null, Locale.ENGLISH).get(0));
    }

    @Test
    @DisplayName("the mapper cannot map a leave without the reader's answer, and nothing else builds the response")
    void noUnmaskedMapping() throws IOException {
        List<Method> mappers = Arrays.stream(StaffSchedulingMapper.class.getDeclaredMethods())
            .filter(method -> method.getReturnType() == StaffLeaveResponseDTO.class)
            .toList();
        assertThat(mappers).isNotEmpty().allSatisfy(method ->
            assertThat(method.getParameterTypes()).as(method.toString()).contains(boolean.class));

        List<String> builders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (source.contains("new StaffLeaveResponseDTO(") || source.contains("getLeaveType()")) {
                    builders.add(file.getFileName().toString());
                }
            }
        }
        assertThat(builders).as("only the mapper reads a leave's type or builds its response")
            .containsExactly("StaffSchedulingMapper.java");
    }
}
