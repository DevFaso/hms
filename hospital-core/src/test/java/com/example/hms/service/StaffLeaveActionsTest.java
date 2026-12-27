package com.example.hms.service;

import com.example.hms.controller.StaffSchedulingController;
import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.enums.StaffLeaveType;
import com.example.hms.mapper.StaffSchedulingMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.User;
import com.example.hms.payload.dto.StaffLeaveDecisionDTO;
import com.example.hms.payload.dto.StaffLeaveResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The portal offers « Approve », « Refuse » and « Cancel » on a leave request only when the answer says so
 * ({@code canDecide}, {@code canCancel}), and « Request leave » only when the capabilities say so.
 *
 * <p>The class this guards: an action offered that the server then refuses (QA D878), or one the server accepts
 * that the portal never offers. Each flag is checked against the write it stands for: where the flag is true the
 * write is accepted, where it is false the write is refused; and the role lists the flags read are the ones of the
 * endpoints' own gates.
 */
@DisplayName("Leave actions: what the portal is told it may offer is what the server accepts")
class StaffLeaveActionsTest {

    private final StaffLeaveRequestRepository leaves = mock(StaffLeaveRequestRepository.class);
    private final StaffRepository staffRepository = mock(StaffRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final UserRepository users = mock(UserRepository.class);

    private final UUID hospitalId = UUID.randomUUID();
    private final User nurseOnLeave = user();
    private final User filer = user();
    private final User colleague = user();
    private final User administrator = user();
    private final User head = user();
    private final Staff headStaff = staff(head);
    private StaffSchedulingServiceImpl service;
    private StaffLeaveRequest leave;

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
        service = new StaffSchedulingServiceImpl(mock(StaffShiftRepository.class), leaves, staffRepository,
            mock(HospitalRepository.class), mock(DepartmentRepository.class), mock(StaffAvailabilityRepository.class),
            new StaffSchedulingMapper(), roles, mock(MessageSource.class), users, Clock.systemDefaultZone());
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Department ward = new Department();
        ward.setId(UUID.randomUUID());
        ward.setHeadOfDepartment(headStaff);
        Staff onLeave = staff(nurseOnLeave);
        onLeave.setDepartment(ward);
        leave = StaffLeaveRequest.builder().staff(onLeave).hospital(hospital).department(ward)
            .leaveType(StaffLeaveType.VACATION).status(StaffLeaveStatus.PENDING)
            .startDate(LocalDate.now().plusDays(7)).endDate(LocalDate.now().plusDays(9))
            .requestedBy(filer).build();
        leave.setId(UUID.randomUUID());
        when(leaves.findByHospital_IdAndStartDateBetweenOrderByStartDateAsc(any(), any(), any()))
            .thenReturn(List.of(leave));
        when(leaves.findDetailedById(leave.getId())).thenReturn(Optional.of(leave));
        when(leaves.save(any(StaffLeaveRequest.class))).thenAnswer(call -> call.getArgument(0));
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(any())).thenReturn(Optional.empty());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(head.getId())).thenReturn(Optional.of(headStaff));
        when(roles.isHospitalAdmin(administrator.getId(), hospitalId)).thenReturn(true);
        when(users.findById(any())).thenAnswer(call -> {
            User found = new User();
            found.setId(call.getArgument(0));
            return Optional.of(found);
        });
    }

    @AfterEach
    void clear() {
        ActingScopeTestSupport.clear();
        SecurityContextHolder.clearContext();
    }

    /** The caller, holding {@code role} themselves, acting at the leave's hospital. */
    private void actAs(User caller, String role) {
        actAs(caller, role, hospitalId);
    }

    private void actAs(User caller, String role, UUID actingHospital) {
        when(roles.getCurrentUserId()).thenReturn(caller.getId());
        ActingScopeTestSupport.actingAt(caller.getId(), actingHospital);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "caller", "n/a", List.of(new SimpleGrantedAuthority(role))));
    }

    private StaffLeaveResponseDTO read() {
        return service.findLeaves(hospitalId, null, null, null, null, Locale.ENGLISH).get(0);
    }

    /** Whether the decision is accepted, on a copy of the request so the next question starts from the same state. */
    private boolean decisionAccepted() {
        StaffLeaveStatus before = leave.getStatus();
        try {
            service.decideLeave(leave.getId(), new StaffLeaveDecisionDTO(StaffLeaveStatus.REJECTED, null), Locale.ENGLISH);
            return true;
        } catch (RuntimeException refused) {
            return false;
        } finally {
            leave.setStatus(before);
            leave.setReviewedBy(null);
            leave.setReviewedAt(null);
        }
    }

    private boolean cancellationAccepted() {
        StaffLeaveStatus before = leave.getStatus();
        LocalDate end = leave.getEndDate();
        try {
            service.cancelLeave(leave.getId(), Locale.ENGLISH);
            return true;
        } catch (RuntimeException refused) {
            return false;
        } finally {
            leave.setStatus(before);
            leave.setEndDate(end);
            leave.setReviewedBy(null);
            leave.setReviewedAt(null);
        }
    }

    /** The flags of the answer, and that the service accepts or refuses the writes they stand for. */
    private void assertOffered(boolean decide, boolean cancel) {
        StaffLeaveResponseDTO answer = read();
        assertThat(answer.canDecide()).as("canDecide").isEqualTo(decide);
        assertThat(answer.canCancel()).as("canCancel").isEqualTo(cancel);
        if (decide) {
            assertThat(decisionAccepted()).as("a decision offered is accepted").isTrue();
        }
        if (cancel) {
            assertThat(cancellationAccepted()).as("a cancellation offered is accepted").isTrue();
        }
    }

    @Test
    @DisplayName("the hospital's administrator and the head of the department decide and cancel a pending request")
    void thoseWhoPlanDecideAndCancel() {
        actAs(administrator, "ROLE_HOSPITAL_ADMIN");
        assertOffered(true, true);

        actAs(head, "ROLE_NURSE");
        assertOffered(true, true);
    }

    @Test
    @DisplayName("whoever filed the request cancels it and does not decide it")
    void theFilerCancelsOnly() {
        actAs(filer, "ROLE_RECEPTIONIST");
        assertOffered(false, true);
        assertThat(decisionAccepted()).as("the service refuses the decision it did not offer").isFalse();
    }

    @Test
    @DisplayName("a colleague, and the person on leave when someone else filed it, are offered nothing")
    void othersAreOfferedNothing() {
        actAs(colleague, "ROLE_NURSE");
        assertOffered(false, false);
        assertThat(decisionAccepted()).isFalse();
        assertThat(cancellationAccepted()).isFalse();

        actAs(nurseOnLeave, "ROLE_NURSE");
        assertOffered(false, false);
        assertThat(cancellationAccepted()).as("the server lets only the filer or a planner cancel").isFalse();
    }

    @Test
    @DisplayName("a platform administrator holding no role at the hospital is offered nothing, though they read why")
    void aPlatformAdministratorReadsOnly() {
        User superAdmin = user();
        actAs(superAdmin, "ROLE_SUPER_ADMIN");
        ActingScopeTestSupport.superAdminAt(superAdmin.getId(), hospitalId);
        when(roles.isSuperAdminFromAuth()).thenReturn(true);

        StaffLeaveResponseDTO answer = read();

        assertThat(answer.leaveType()).isEqualTo("VACATION");
        assertThat(answer.canDecide()).isFalse();
        assertThat(answer.canCancel()).isFalse();
        assertThat(service.canRequestLeave()).isFalse();
    }

    @Test
    @DisplayName("a head of department whose own role does not decide leave is offered the cancellation only")
    void aHeadWithoutADecisionRoleCancelsOnly() {
        actAs(head, "ROLE_LAB_SCIENTIST");
        assertOffered(false, true);
    }

    @Test
    @DisplayName("an approved leave is no longer decided; it is cancelled until it is over")
    void anApprovedLeaveIsCancelledUntilItEnds() {
        actAs(administrator, "ROLE_HOSPITAL_ADMIN");
        leave.setStatus(StaffLeaveStatus.APPROVED);
        assertOffered(false, true);
        assertThat(decisionAccepted()).isFalse();

        // Under way: the cancellation ends it yesterday, and is still offered.
        leave.setStartDate(LocalDate.now().minusDays(2));
        leave.setEndDate(LocalDate.now());
        assertOffered(false, true);

        leave.setEndDate(LocalDate.now().minusDays(1));
        assertOffered(false, false);
        assertThat(cancellationAccepted()).isFalse();
    }

    @Test
    @DisplayName("a refused or cancelled request is offered nothing")
    void aClosedRequestIsOfferedNothing() {
        actAs(administrator, "ROLE_HOSPITAL_ADMIN");
        for (StaffLeaveStatus closed : List.of(StaffLeaveStatus.REJECTED, StaffLeaveStatus.CANCELLED)) {
            leave.setStatus(closed);
            assertOffered(false, false);
            assertThat(decisionAccepted()).isFalse();
            assertThat(cancellationAccepted()).isFalse();
        }
    }

    @Test
    @DisplayName("a request of another hospital than the one acted at is offered nothing")
    void anotherHospitalsRequestIsOfferedNothing() {
        UUID elsewhere = UUID.randomUUID();
        when(roles.isHospitalAdmin(administrator.getId(), elsewhere)).thenReturn(true);
        actAs(administrator, "ROLE_HOSPITAL_ADMIN", elsewhere);

        assertOffered(false, false);
        assertThat(decisionAccepted()).isFalse();
        assertThat(cancellationAccepted()).isFalse();
    }

    @Test
    @DisplayName("the answer of a decision carries the flags of the new state")
    void theAnswerOfADecisionIsUpToDate() {
        actAs(administrator, "ROLE_HOSPITAL_ADMIN");

        StaffLeaveResponseDTO approved = service.decideLeave(leave.getId(),
            new StaffLeaveDecisionDTO(StaffLeaveStatus.APPROVED, "Enjoy"), Locale.ENGLISH);

        assertThat(approved.status()).isEqualTo(StaffLeaveStatus.APPROVED);
        assertThat(approved.canDecide()).isFalse();
        assertThat(approved.canCancel()).isTrue();
    }

    @Test
    @DisplayName("« Request leave » is offered to the roles the endpoint accepts, held where the request acts")
    void requestingIsOfferedToTheRolesOfTheGate() {
        for (String role : StaffSchedulingService.LEAVE_REQUEST_ROLES) {
            actAs(colleague, "ROLE_" + role);
            assertThat(service.canRequestLeave()).as(role).isTrue();
        }
        // Readers of the planning whom the endpoint refuses.
        for (String role : List.of("ROLE_LAB_MANAGER", "ROLE_LAB_DIRECTOR", "ROLE_QUALITY_MANAGER", "ROLE_LAB_TECHNICIAN")) {
            actAs(colleague, role);
            assertThat(service.canRequestLeave()).as(role).isFalse();
        }
        SecurityContextHolder.clearContext();
        assertThatCode(() -> assertThat(service.canRequestLeave()).isFalse()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the role lists the flags read are those of the endpoints' own gates")
    void theRoleListsAreTheGates() throws NoSuchMethodException {
        assertThat(gateRoles("requestLeave"))
            .containsExactlyInAnyOrderElementsOf(StaffSchedulingService.LEAVE_REQUEST_ROLES);
        assertThat(gateRoles("decideLeave"))
            .containsExactlyInAnyOrderElementsOf(StaffSchedulingService.LEAVE_DECISION_ROLES);
        assertThat(gateRoles("cancelLeave"))
            .containsExactlyInAnyOrderElementsOf(StaffSchedulingService.LEAVE_CANCELLATION_ROLES);
    }

    /** The roles named by the endpoint's {@code actsWithOwnRole(authentication, …)} gate. */
    private static List<String> gateRoles(String endpoint) throws NoSuchMethodException {
        Method method = Arrays.stream(StaffSchedulingController.class.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(endpoint)).findFirst()
            .orElseThrow(() -> new NoSuchMethodException(endpoint));
        String gate = method.getAnnotation(PreAuthorize.class).value();
        assertThat(gate).as(endpoint).contains("actsWithOwnRole(authentication,");
        Matcher quoted = Pattern.compile("'([A-Z_]+)'").matcher(gate);
        List<String> found = new java.util.ArrayList<>();
        while (quoted.find()) {
            found.add(quoted.group(1));
        }
        return found;
    }
}
