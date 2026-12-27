package com.example.hms.service;

import com.example.hms.enums.StaffShiftType;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffAvailability;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.StaffShift;
import com.example.hms.model.User;
import com.example.hms.payload.dto.StaffShiftRequestDTO;
import com.example.hms.payload.dto.StaffShiftResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StaffSchedulingServiceImplTest {

    @Mock
    private StaffShiftRepository shiftRepository;
    @Mock
    private StaffLeaveRequestRepository leaveRepository;
    @Mock
    private StaffRepository staffRepository;
    @Mock
    private HospitalRepository hospitalRepository;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private StaffAvailabilityRepository staffAvailabilityRepository;
    @Mock
    private RoleValidator roleValidator;
    @Mock
    private MessageSource messageSource;
    @Mock
    private UserRepository userRepository;

    /**
     * Fixed "today", deliberately in the future: a date that is past on the
     * injected clock but not on the system clock proves which one the guard reads.
     */
    private static final LocalDate TODAY = LocalDate.of(2099, 3, 2);
    private static final Clock FIXED =
        Clock.fixed(TODAY.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());

    private StaffSchedulingServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(messageSource.getMessage(anyString(), any(), anyString(), any()))
            .thenAnswer(invocation -> {
                Object defaultMessage = invocation.getArgument(2);
                return defaultMessage != null ? defaultMessage : invocation.getArgument(0);
            });

        service = new StaffSchedulingServiceImpl(
            shiftRepository,
            leaveRepository,
            staffRepository,
            hospitalRepository,
            departmentRepository,
            staffAvailabilityRepository,
            new com.example.hms.mapper.StaffSchedulingMapper(),
            roleValidator,
            messageSource,
            userRepository,
            FIXED
        );
        // Active under the lock unless a test says otherwise (review of #1739).
        lenient().when(staffRepository.isActivePractitionerNow(any())).thenReturn(true);
        lenient().when(staffRepository.belongsToHospitalNow(any(), any())).thenReturn(true);
    }

    @Test
    void findLeaves_withoutDatesReachesAYearAheadAndAMonthBack() {
        // D117: a leave request starting in a month sat outside the 14-day
        // shift window, so the admin never saw it to decide on it.
        UUID hospitalId = UUID.randomUUID();
        when(leaveRepository.findTouchingAtHospital(any(), any(), any()))
            .thenReturn(Collections.emptyList());

        service.findLeaves(hospitalId, null, null, null, null, Locale.ENGLISH);

        verify(leaveRepository).findTouchingAtHospital(
            hospitalId, TODAY.minusDays(31), TODAY.plusDays(366));
    }

    @Test
    void scheduleShift_rejectsYesterdayOnTheInjectedClock() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        StaffShiftRequestDTO yesterday = new StaffShiftRequestDTO(
            staffId, hospitalId, null, TODAY.minusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.scheduleShift(yesterday, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("schedule.shift.pastDate");
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** QA D541: hospital admin A posts a shift for DOCTOR_B at hospital B — a 403 refusal, not a 400. */
    @Test
    void d541_scheduleShiftAtAnotherHospitalIsAnAccessRefusal() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        UUID adminA = UUID.randomUUID();
        Staff staffB = buildStaff(staffId, hospitalB);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staffB));
        when(hospitalRepository.findClinicalById(hospitalB)).thenReturn(Optional.of(staffB.getHospital()));
        when(roleValidator.getCurrentUserId()).thenReturn(adminA);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
        when(roleValidator.isHospitalAdmin(adminA, hospitalB)).thenReturn(false);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(adminA)).thenReturn(Optional.empty());

        StaffShiftRequestDTO tomorrow = new StaffShiftRequestDTO(
            staffId, hospitalB, null, TODAY.plusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.scheduleShift(tomorrow, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
            .hasMessageContaining("schedule.staff.permissionDenied");
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    @Test
    void scheduleShift_refusesAStaffMemberWhoseAccountIsInactive() {
        // QA D166 (partial D117): qa.r2.nurse290579 - staff row active, account
        // never verified - was given shift 03bb53f2.
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        staff.getUser().setActive(false);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));

        StaffShiftRequestDTO tomorrow = new StaffShiftRequestDTO(
            staffId, hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.scheduleShift(tomorrow, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("schedule.staff.inactive");
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    @Test
    void scheduleShift_refusesAStaffMemberWhoseAssignmentIsInactive() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        com.example.hms.model.UserRoleHospitalAssignment pending = new com.example.hms.model.UserRoleHospitalAssignment();
        pending.setActive(false);
        staff.setAssignment(pending);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));

        StaffShiftRequestDTO tomorrow = new StaffShiftRequestDTO(
            staffId, hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.scheduleShift(tomorrow, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("schedule.staff.inactive");
    }

    @Test
    void scheduleShift_autoCreatesAvailabilityWhenMissing() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID actorUserId = UUID.randomUUID();
        LocalDate shiftDate = TODAY.plusDays(1);
        LocalTime startTime = LocalTime.of(8, 0);
        LocalTime endTime = LocalTime.of(16, 0);

        Staff staff = buildStaff(staffId, hospitalId);
        Hospital hospital = staff.getHospital();
        User actor = buildUser(actorUserId, "scheduler@example.com");

        StaffShiftRequestDTO dto = new StaffShiftRequestDTO(
            staffId,
            hospitalId,
            null,
            shiftDate,
            startTime,
            endTime,
            StaffShiftType.MORNING,
            null
        );

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(shiftRepository.existsOverlappingShift(staffId, shiftDate, startTime, endTime, null)).thenReturn(false);
        when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, shiftDate)).thenReturn(Optional.empty());
        when(staffAvailabilityRepository.save(any(StaffAvailability.class))).thenAnswer(invocation -> {
            StaffAvailability availability = invocation.getArgument(0);
            availability.setId(UUID.randomUUID());
            return availability;
        });
        // Every day the shift touches, and the day before (review of #1739).
        when(leaveRepository.findLeavesOverlappingDate(eq(staffId), any(), any()))
            .thenReturn(Collections.emptyList());
        when(roleValidator.getCurrentUserId()).thenReturn(actorUserId);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(userRepository.findById(actorUserId)).thenReturn(Optional.of(actor));
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(invocation -> {
            StaffShift shift = invocation.getArgument(0);
            shift.setId(UUID.randomUUID());
            return shift;
        });

        StaffShiftResponseDTO response = service.scheduleShift(dto, Locale.ENGLISH);

        assertThat(response).isNotNull();
        // QA D282: the overlap check runs under the staff row lock, so a second
        // concurrent submit waits and then sees this shift.
        org.mockito.InOrder lockFirst = org.mockito.Mockito.inOrder(staffRepository, shiftRepository);
        lockFirst.verify(staffRepository).findLockedById(staffId);
        lockFirst.verify(shiftRepository).existsOverlappingShift(staffId, shiftDate, startTime, endTime, null);
        lockFirst.verify(shiftRepository).save(any(StaffShift.class));
        ArgumentCaptor<StaffAvailability> availabilityCaptor = ArgumentCaptor.forClass(StaffAvailability.class);
        verify(staffAvailabilityRepository).save(availabilityCaptor.capture());
        StaffAvailability savedAvailability = availabilityCaptor.getValue();
        assertThat(savedAvailability.getStaff()).isEqualTo(staff);
        assertThat(savedAvailability.getHospital()).isEqualTo(hospital);
        assertThat(savedAvailability.getDate()).isEqualTo(shiftDate);
        assertThat(savedAvailability.getAvailableFrom()).isEqualTo(startTime);
        assertThat(savedAvailability.getAvailableTo()).isEqualTo(endTime);
    }

    @Test
    void scheduleShift_reusesExistingAvailabilityWhenPresent() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID actorUserId = UUID.randomUUID();
        LocalDate shiftDate = TODAY.plusDays(2);
        LocalTime startTime = LocalTime.of(10, 0);
        LocalTime endTime = LocalTime.of(18, 0);

        Staff staff = buildStaff(staffId, hospitalId);
        Hospital hospital = staff.getHospital();
        User actor = buildUser(actorUserId, "manager@example.com");

        StaffAvailability availability = new StaffAvailability();
        availability.setId(UUID.randomUUID());
        availability.setStaff(staff);
        availability.setHospital(hospital);
        availability.setDate(shiftDate);
        availability.setAvailableFrom(LocalTime.of(9, 0));
        availability.setAvailableTo(LocalTime.of(19, 0));
        availability.setDayOff(false);

        StaffShiftRequestDTO dto = new StaffShiftRequestDTO(
            staffId,
            hospitalId,
            null,
            shiftDate,
            startTime,
            endTime,
            StaffShiftType.MORNING,
            null
        );

        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(shiftRepository.existsOverlappingShift(staffId, shiftDate, startTime, endTime, null)).thenReturn(false);
        when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, shiftDate)).thenReturn(Optional.of(availability));
        // Every day the shift touches, and the day before (review of #1739).
        when(leaveRepository.findLeavesOverlappingDate(eq(staffId), any(), any()))
            .thenReturn(Collections.emptyList());
        when(roleValidator.getCurrentUserId()).thenReturn(actorUserId);
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(userRepository.findById(actorUserId)).thenReturn(Optional.of(actor));
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(invocation -> {
            StaffShift shift = invocation.getArgument(0);
            shift.setId(UUID.randomUUID());
            return shift;
        });

        StaffShiftResponseDTO response = service.scheduleShift(dto, Locale.ENGLISH);

        assertThat(response).isNotNull();
        verify(staffAvailabilityRepository, never()).save(any(StaffAvailability.class));
    }

    /**
     * QA D754: with a valid leaveType the end-before-start rule must be the
     * one that answers, in the caller's language (the re-test could never reach it).
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "fr|La date de fin du congé ne peut pas être avant la date de début.",
        "es|La fecha de fin del permiso no puede ser anterior a la fecha de inicio."
    })
    void d754_leaveEndingBeforeItStartsIsRefusedInTheCallersLanguage(String lang, String expected) {
        StaffSchedulingServiceImpl realBundles = new StaffSchedulingServiceImpl(
            shiftRepository, leaveRepository, staffRepository, hospitalRepository, departmentRepository,
            staffAvailabilityRepository, new com.example.hms.mapper.StaffSchedulingMapper(), roleValidator,
            com.example.hms.i18n.TestMessageSources.bundles(), userRepository, FIXED);
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());

        com.example.hms.payload.dto.StaffLeaveRequestDTO backwards = new com.example.hms.payload.dto.StaffLeaveRequestDTO(
            staffId, hospitalId, null, TODAY.plusDays(10), TODAY.plusDays(5), null, null,
            com.example.hms.enums.StaffLeaveType.VACATION, null, "x");

        Locale locale = Locale.forLanguageTag(lang);
        assertThatThrownBy(() -> realBundles.requestLeave(backwards, locale))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessage(expected);
        verify(leaveRepository, never()).save(any());
    }

    private Staff buildStaff(UUID staffId, UUID hospitalId) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");
        hospital.setCode("TEST-HOSP");

        User staffUser = buildUser(UUID.randomUUID(), "staff@example.com");

        Staff staff = new Staff();
        staff.setId(staffId);
        staff.setHospital(hospital);
        staff.setUser(staffUser);
        staff.setActive(true);
        return staff;
    }

    private User buildUser(UUID userId, String email) {
        User user = new User();
        user.setId(userId);
        user.setUsername(email);
        user.setEmail(email);
        user.setPasswordHash("hashed");
        user.setPhoneNumber("+10000000000");
        user.setFirstName("Test");
        user.setLastName("User");
        return user;
    }

    // ── QA D602: a shift is loaded by id AND the acting hospital ────────────

    private void actAt(UUID hospitalId) {
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .activeHospitalId(hospitalId)
                .permittedHospitalIds(java.util.Set.of(hospitalId))
                .hospitalAdmin(true)
                .build());
    }

    @org.junit.jupiter.api.AfterEach
    void clearScope() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    private StaffShift shiftAt(Staff staff) {
        StaffShift shift = StaffShift.builder()
            .staff(staff).hospital(staff.getHospital())
            .shiftDate(TODAY.plusDays(1)).startTime(LocalTime.of(8, 0)).endTime(LocalTime.of(16, 0))
            .shiftType(StaffShiftType.MORNING).build();
        shift.setId(UUID.randomUUID());
        lenient().when(shiftRepository.findDetailedById(shift.getId())).thenReturn(Optional.of(shift));
        // Review of #1739: whose shift it is, read at its own hospital before any staff row is locked.
        lenient().when(shiftRepository.findStaffIdByIdAndHospitalId(shift.getId(), staff.getHospital().getId()))
            .thenReturn(Optional.of(staff.getId()));
        return shift;
    }

    /** QA D602: HOSPITAL_ADMIN_B PUTs hospital A's shift with DOCTOR_B and hospital B in the body: 404, nothing moves. */
    @Test
    void d602_adminOfHospitalB_cannotTakeOverHospitalAsShift() {
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        Staff doctorA = buildStaff(UUID.randomUUID(), hospitalA);
        Staff doctorB = buildStaff(UUID.randomUUID(), hospitalB);
        StaffShift shift = shiftAt(doctorA);
        lenient().when(staffRepository.findById(doctorB.getId())).thenReturn(Optional.of(doctorB));
        lenient().when(hospitalRepository.findClinicalById(hospitalB)).thenReturn(Optional.of(doctorB.getHospital()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isHospitalAdmin(any(), eq(hospitalB))).thenReturn(true);
        actAt(hospitalB);

        StaffShiftRequestDTO takeOver = new StaffShiftRequestDTO(doctorB.getId(), hospitalB, null,
            TODAY.plusDays(1), LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.updateShift(shift.getId(), takeOver, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(shift.getHospital().getId()).isEqualTo(hospitalA);
        assertThat(shift.getStaff()).isSameAs(doctorA);
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** QA D602 sibling: the status PUT on another hospital's shift is a 404 too. */
    @Test
    void d602_statusOfAnotherHospitalsShift_isNotFound() {
        UUID hospitalA = UUID.randomUUID();
        StaffShift shift = shiftAt(buildStaff(UUID.randomUUID(), hospitalA));
        actAt(UUID.randomUUID());

        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
                new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                    com.example.hms.enums.StaffShiftStatus.CANCELLED, "x"), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739: another hospital's shift id, PUT by this hospital's admin, locked that shift's staff row
     * before the scoped read answered 404. Whose shift it is is now read at the acting hospital: nothing is locked.
     */
    @Test
    void reviewOf1739_anotherHospitalsShiftLocksNoStaffRow() {
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        Staff doctorA = buildStaff(UUID.randomUUID(), hospitalA);
        StaffShift shift = shiftAt(doctorA);
        // An unscoped lookup would find it: only the lookup at the acting hospital keeps the row unlocked.
        lenient().when(shiftRepository.findStaffIdById(shift.getId())).thenReturn(Optional.of(doctorA.getId()));
        actAt(hospitalB);
        StaffShiftRequestDTO edit = new StaffShiftRequestDTO(doctorA.getId(), hospitalB, null,
            TODAY.plusDays(1), LocalTime.of(9, 0), LocalTime.of(17, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.updateShift(shift.getId(), edit, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
                new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                    com.example.hms.enums.StaffShiftStatus.CANCELLED, "x"), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(staffRepository, never()).findLockedById(any());
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739: a shift of this hospital handed to another hospital's staff member locked that person's row
     * before the edit was refused. The staff member named is checked at the acting hospital first: 404, no lock.
     */
    @Test
    void reviewOf1739_anotherHospitalsStaffMemberIsRefusedBeforeAnyLock() {
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        Staff doctorA = buildStaff(UUID.randomUUID(), hospitalA);
        Staff doctorB = buildStaff(UUID.randomUUID(), hospitalB);
        StaffShift shift = shiftAt(doctorA);
        when(staffRepository.belongsToHospitalNow(doctorB.getId(), hospitalA)).thenReturn(false);
        actAt(hospitalA);
        StaffShiftRequestDTO handOver = new StaffShiftRequestDTO(doctorB.getId(), hospitalA, null,
            TODAY.plusDays(1), LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        assertThatThrownBy(() -> service.updateShift(shift.getId(), handOver, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(staffRepository, never()).findLockedById(any());
        assertThat(shift.getStaff()).isSameAs(doctorA);
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739 (Rex): a shift edit read the shift, and checked it, before the staff lock a deactivation
     * takes, then saved that copy, putting a shift the deactivation had cancelled meanwhile back on the rota. Both
     * staff rows are now locked first, in the deactivation's order (by id), and only then is the shift read.
     */
    @Test
    void r112_aShiftEditLocksTheStaffRowsBeforeItReadsTheShift() {
        UUID hospital = UUID.randomUUID();
        Staff current = buildStaff(UUID.randomUUID(), hospital);
        Staff next = buildStaff(UUID.randomUUID(), hospital);
        StaffShift shift = shiftAt(current);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(current.getId()));
        actAt(hospital);
        StaffShiftRequestDTO move = new StaffShiftRequestDTO(next.getId(), hospital, null,
            TODAY.plusDays(1), LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        try {
            service.updateShift(shift.getId(), move, Locale.ENGLISH);
        } catch (RuntimeException refusedLater) {
            // What the edit decides after the lock is not this test's question.
        }

        java.util.List<UUID> byId = java.util.stream.Stream.of(current.getId(), next.getId())
            .sorted(java.util.Comparator.comparing(UUID::toString)).toList();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(shiftRepository, staffRepository);
        order.verify(shiftRepository).findStaffIdByIdAndHospitalId(eq(shift.getId()), any());
        order.verify(staffRepository).findLockedById(byId.get(0));
        order.verify(staffRepository).findLockedById(byId.get(1));
        order.verify(shiftRepository).findDetailedById(shift.getId());
    }

    /**
     * Review of #1739 (Rex): creation checked activity on the copy read before the staff lock, so a deactivation
     * that committed while it waited missed the new shift. Every shift write now asks again under the lock.
     */
    @Test
    void r112_noShiftIsCreatedForSomeoneDeactivatedWhileTheWriteWaited() {
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(UUID.randomUUID(), hospitalId);
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        // Active on the copy read first; switched off by the time the lock is held.
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(false);
        StaffShiftRequestDTO one = new StaffShiftRequestDTO(staff.getId(), hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);
        com.example.hms.payload.dto.BulkShiftRequestDTO many = new com.example.hms.payload.dto.BulkShiftRequestDTO(
            staff.getId(), hospitalId, null, TODAY.plusDays(1), TODAY.plusDays(7),
            java.util.EnumSet.allOf(java.time.DayOfWeek.class), LocalTime.of(8, 0), LocalTime.of(16, 0),
            StaffShiftType.MORNING, null, true);

        assertThatThrownBy(() -> service.scheduleShift(one, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        // The bulk run is refused whole, never "skipped" date by date as if each were a conflict.
        assertThatThrownBy(() -> service.bulkScheduleShifts(many, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).isActivePractitionerNow(staff.getId());
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739 (Rex): a move to hospital B that commits while a shift at A waits for the staff lock. The copy
     * read before the lock still says A; the database, asked under the lock, does not. No shift is created at A,
     * single or bulk.
     */
    @Test
    void r112_noShiftIsCreatedAtAHospitalThePersonLeftWhileTheWriteWaited() {
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(UUID.randomUUID(), hospitalId);
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(staffRepository.belongsToHospitalNow(staff.getId(), hospitalId)).thenReturn(false);
        StaffShiftRequestDTO one = new StaffShiftRequestDTO(staff.getId(), hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);
        com.example.hms.payload.dto.BulkShiftRequestDTO many = new com.example.hms.payload.dto.BulkShiftRequestDTO(
            staff.getId(), hospitalId, null, TODAY.plusDays(1), TODAY.plusDays(7),
            java.util.EnumSet.allOf(java.time.DayOfWeek.class), LocalTime.of(8, 0), LocalTime.of(16, 0),
            StaffShiftType.MORNING, null, true);

        assertThatThrownBy(() -> service.scheduleShift(one, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        assertThatThrownBy(() -> service.bulkScheduleShifts(many, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).belongsToHospitalNow(staff.getId(), hospitalId);
        verify(messageSource, org.mockito.Mockito.times(2))
            .getMessage(eq("schedule.staff.hospital.mismatch"), any(), anyString(), any());
        verify(shiftRepository, never()).save(any(StaffShift.class));
        verify(shiftRepository, never()).saveAll(any());
    }

    @Test
    void r112_aCancelledShiftIsNotPutBackForSomeoneWhoIsNoLongerActive() {
        UUID hospital = UUID.randomUUID();
        Staff gone = buildStaff(UUID.randomUUID(), hospital);
        StaffShift shift = shiftAt(gone);
        shift.setStatus(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(gone.getId()));
        when(staffRepository.isActivePractitionerNow(gone.getId())).thenReturn(false);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        actAt(hospital);

        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
            new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                com.example.hms.enums.StaffShiftStatus.SCHEDULED, null), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        assertThat(shift.getStatus()).isEqualTo(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    @Test
    void r112_aCancelledShiftIsNotPutBackAtAHospitalThePersonHasLeft() {
        UUID hospitalA = UUID.randomUUID();
        Staff moved = buildStaff(UUID.randomUUID(), hospitalA);
        StaffShift shift = shiftAt(moved);
        shift.setStatus(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        // Moved to hospital B since: still active, but no longer A's.
        when(staffRepository.belongsToHospitalNow(moved.getId(), hospitalA)).thenReturn(false);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(moved.getId()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        actAt(hospitalA);

        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
            new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                com.example.hms.enums.StaffShiftStatus.SCHEDULED, null), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        assertThat(shift.getStatus()).isEqualTo(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739 (Rex): a shift a deactivation cancelled, replaced since by another on the same hours. Putting the
     * original back is refused as an overlap (the shift itself excluded), never two shifts on the same hours.
     */
    @Test
    void r112_aCancelledShiftIsNotPutBackOverTheShiftThatReplacedIt() {
        UUID hospital = UUID.randomUUID();
        Staff back = buildStaff(UUID.randomUUID(), hospital);
        StaffShift shift = shiftAt(back);
        shift.setStatus(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(back.getId()));
        when(shiftRepository.existsOverlappingShift(back.getId(), shift.getShiftDate(), shift.getStartTime(),
            shift.getEndTime(), shift.getId())).thenReturn(true);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        actAt(hospital);

        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
            new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                com.example.hms.enums.StaffShiftStatus.SCHEDULED, null), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(messageSource).getMessage(eq("schedule.shift.overlap"), any(), anyString(), any());
        assertThat(shift.getStatus()).isEqualTo(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, shiftRepository);
        order.verify(staffRepository).findLockedById(back.getId());
        order.verify(shiftRepository).existsOverlappingShift(back.getId(), shift.getShiftDate(), shift.getStartTime(),
            shift.getEndTime(), shift.getId());
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /**
     * Review of #1739 (Rex): the owner was read as A before the lock; an edit moved the shift to B while this write
     * waited on A. The shift read after the lock belongs to B, whose row this write does not hold: nothing is written.
     */
    @Test
    void r112_aShiftMovedToSomeoneElseWhileTheWriteWaitedIsNotWritten() {
        UUID hospital = UUID.randomUUID();
        Staff a = buildStaff(UUID.randomUUID(), hospital);
        Staff b = buildStaff(UUID.randomUUID(), hospital);
        StaffShift shift = shiftAt(b);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(a.getId()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        actAt(hospital);

        assertThatThrownBy(() -> service.updateShiftStatus(shift.getId(),
            new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                com.example.hms.enums.StaffShiftStatus.CANCELLED, "x"), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        assertThatThrownBy(() -> service.updateShift(shift.getId(), new StaffShiftRequestDTO(a.getId(), hospital, null,
            TODAY.plusDays(2), LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(messageSource, org.mockito.Mockito.times(2))
            .getMessage(eq("schedule.shift.changedMeanwhile"), any(), anyString(), any());
        verify(staffRepository, never()).findLockedById(b.getId());
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** A night shift 22:00-06:00 starting the day after tomorrow, for the overnight window checks below. */
    private StaffShiftRequestDTO nightShiftFor(Staff staff) {
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(staff.getHospital().getId()))
            .thenReturn(Optional.of(staff.getHospital()));
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        lenient().when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        return new StaffShiftRequestDTO(staff.getId(), staff.getHospital().getId(), null, TODAY.plusDays(2),
            LocalTime.of(22, 0), LocalTime.of(6, 0), StaffShiftType.NIGHT, null);
    }

    private StaffAvailability window(Staff staff, LocalDate day, LocalTime from, LocalTime to) {
        StaffAvailability availability = new StaffAvailability();
        availability.setStaff(staff);
        availability.setHospital(staff.getHospital());
        availability.setDate(day);
        availability.setAvailableFrom(from);
        availability.setAvailableTo(to);
        availability.setDayOff(false);
        return availability;
    }

    /** Review of #1739 (Rex): a night shift does not run into a day marked off, even inside an overnight window. */
    @Test
    void r112_aNightShiftDoesNotRunIntoADayOff() {
        Staff staff = buildStaff(UUID.randomUUID(), UUID.randomUUID());
        StaffShiftRequestDTO night = nightShiftFor(staff);
        lenient().when(leaveRepository.findLeavesOverlappingDate(any(), any(), any())).thenReturn(List.of());
        StaffAvailability off = window(staff, night.shiftDate().plusDays(1), null, null);
        off.setDayOff(true);
        when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(eq(staff.getId()), any(), any())).thenAnswer(i ->
            night.shiftDate().equals(i.getArgument(2))
                ? Optional.of(window(staff, night.shiftDate(), LocalTime.of(20, 0), LocalTime.of(8, 0)))
                : Optional.of(off));

        assertThatThrownBy(() -> service.scheduleShift(night, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(messageSource).getMessage(eq("schedule.shift.availability.dayOff"), any(), anyString(), any());
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** Review of #1739 (Rex): a night into a day of full-day leave is refused, whichever day the leave is on. */
    @Test
    void r112_aNightShiftIsRefusedWhenTheNextDayIsOnLeave() {
        Staff staff = buildStaff(UUID.randomUUID(), UUID.randomUUID());
        StaffShiftRequestDTO night = nightShiftFor(staff);
        lenient().when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(any(), any(), any())).thenReturn(Optional.empty());
        lenient().when(staffAvailabilityRepository.save(any(StaffAvailability.class))).thenAnswer(i -> i.getArgument(0));
        StaffLeaveRequest nextDay = new StaffLeaveRequest();
        nextDay.setStartDate(night.shiftDate().plusDays(1));
        nextDay.setEndDate(night.shiftDate().plusDays(1));
        when(leaveRepository.findLeavesOverlappingDate(eq(staff.getId()), any(), any())).thenAnswer(i ->
            night.shiftDate().plusDays(1).equals(i.getArgument(1)) ? List.of(nextDay) : List.of());

        assertThatThrownBy(() -> service.scheduleShift(night, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(messageSource).getMessage(eq("schedule.shift.leaveConflict"), any(), anyString(), any());
        verify(shiftRepository, never()).save(any(StaffShift.class));
        // Review of #1869 (Rex): a refused shift leaves no working hours behind for its day (a bulk date that is
        // skipped commits what was written before the refusal).
        verify(staffAvailabilityRepository, never()).save(any(StaffAvailability.class));
    }

    /** Review of #1739 (Rex): a night shift does not fit a 09:00-17:00 window; it does fit a 20:00-08:00 one. */
    @Test
    void r112_aNightShiftIsCheckedAgainstTheWholeAvailabilityWindow() {
        Staff staff = buildStaff(UUID.randomUUID(), UUID.randomUUID());
        StaffShiftRequestDTO night = nightShiftFor(staff);
        lenient().when(leaveRepository.findLeavesOverlappingDate(any(), any(), any())).thenReturn(List.of());
        when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(staff.getId(), night.hospitalId(), night.shiftDate()))
            .thenReturn(Optional.of(window(staff, night.shiftDate(), LocalTime.of(9, 0), LocalTime.of(17, 0))));

        assertThatThrownBy(() -> service.scheduleShift(night, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(messageSource).getMessage(eq("schedule.shift.availability.end"), any(), anyString(), any());
        verify(shiftRepository, never()).save(any(StaffShift.class));

        when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(staff.getId(), night.hospitalId(), night.shiftDate()))
            .thenReturn(Optional.of(window(staff, night.shiftDate(), LocalTime.of(20, 0), LocalTime.of(8, 0))));
        lenient().when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(staff.getId(), night.hospitalId(), night.shiftDate().plusDays(1)))
            .thenReturn(Optional.empty());
        lenient().when(userRepository.findById(any())).thenReturn(Optional.of(buildUser(UUID.randomUUID(), "m@example.test")));
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(i -> {
            StaffShift saved = i.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });
        assertThat(service.scheduleShift(night, Locale.ENGLISH)).isNotNull();
    }

    @Test
    void r112_aShiftStatusChangeLocksTheStaffRowBeforeItReadsTheShift() {
        UUID hospital = UUID.randomUUID();
        Staff current = buildStaff(UUID.randomUUID(), hospital);
        StaffShift shift = shiftAt(current);
        when(shiftRepository.findStaffIdByIdAndHospitalId(eq(shift.getId()), any())).thenReturn(Optional.of(current.getId()));
        actAt(hospital);

        try {
            service.updateShiftStatus(shift.getId(), new com.example.hms.payload.dto.StaffShiftStatusUpdateDTO(
                com.example.hms.enums.StaffShiftStatus.CANCELLED, "x"), Locale.ENGLISH);
        } catch (RuntimeException refusedLater) {
            // As above.
        }

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(shiftRepository, staffRepository);
        order.verify(staffRepository).findLockedById(current.getId());
        order.verify(shiftRepository).findDetailedById(shift.getId());
    }

    /** QA D602 sibling: a leave of another hospital cannot be decided or cancelled from here. */
    @Test
    void d602_leaveOfAnotherHospital_isNotFound() {
        UUID hospitalA = UUID.randomUUID();
        com.example.hms.model.StaffLeaveRequest leave = com.example.hms.model.StaffLeaveRequest.builder()
            .hospital(buildStaff(UUID.randomUUID(), hospitalA).getHospital())
            .build();
        leave.setId(UUID.randomUUID());
        when(leaveRepository.findDetailedById(leave.getId())).thenReturn(Optional.of(leave));
        actAt(UUID.randomUUID());

        assertThatThrownBy(() -> service.decideLeave(leave.getId(),
                new com.example.hms.payload.dto.StaffLeaveDecisionDTO(
                    com.example.hms.enums.StaffLeaveStatus.APPROVED, null), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.cancelLeave(leave.getId(), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(leaveRepository, never()).save(any());
    }

    /**
     * QA r81 D4179: an approved leave can be withdrawn. One under way ends
     * yesterday (the person is present again today), one not started is
     * cancelled, one already over is refused.
     */
    @Test
    void d4179_approvedLeave_canBeEndedEarlyOrCancelled() {
        UUID hospitalA = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        com.example.hms.model.User requester = new com.example.hms.model.User();
        requester.setId(requesterId);
        actAt(hospitalA);
        when(roleValidator.getCurrentUserId()).thenReturn(requesterId);
        lenient().when(userRepository.findById(requesterId)).thenReturn(Optional.of(requester));
        when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        com.example.hms.model.StaffLeaveRequest underWay = approvedLeave(hospitalA, requester, TODAY.minusDays(3), TODAY.plusDays(4));
        service.cancelLeave(underWay.getId(), Locale.ENGLISH);
        assertThat(underWay.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.APPROVED);
        assertThat(underWay.getEndDate()).isEqualTo(TODAY.minusDays(1));

        com.example.hms.model.StaffLeaveRequest upcoming = approvedLeave(hospitalA, requester, TODAY.plusDays(2), TODAY.plusDays(5));
        service.cancelLeave(upcoming.getId(), Locale.ENGLISH);
        assertThat(upcoming.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.CANCELLED);
        assertThat(upcoming.getEndDate()).isEqualTo(TODAY.plusDays(5));

        com.example.hms.model.StaffLeaveRequest over = approvedLeave(hospitalA, requester, TODAY.minusDays(9), TODAY.minusDays(2));
        assertThatThrownBy(() -> service.cancelLeave(over.getId(), Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        assertThat(over.getEndDate()).isEqualTo(TODAY.minusDays(2));
    }

    /** An approved leave takes the practitioner's free slots off sale at once; a refused one touches none. */
    @Test
    void approvingALeaveClosesTheFreeSlotsInsideIt() {
        UUID here = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        actAt(here);
        when(roleValidator.getCurrentUserId()).thenReturn(actor);
        when(roleValidator.isHospitalAdmin(any(), eq(here))).thenReturn(true);
        when(userRepository.findById(actor)).thenReturn(Optional.of(buildUser(actor, "admin@example.com")));
        when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.service.scheduling.SlotInventoryService slots =
            org.mockito.Mockito.mock(com.example.hms.service.scheduling.SlotInventoryService.class);
        service.setSlotInventoryService(slots);

        com.example.hms.model.StaffLeaveRequest refused = approvedLeave(here, buildUser(UUID.randomUUID(), "a@example.com"),
            TODAY, TODAY.plusDays(2));
        refused.setStatus(com.example.hms.enums.StaffLeaveStatus.PENDING);
        refused.setStaff(buildStaff(UUID.randomUUID(), here));
        service.decideLeave(refused.getId(), new com.example.hms.payload.dto.StaffLeaveDecisionDTO(
            com.example.hms.enums.StaffLeaveStatus.REJECTED, null), Locale.ENGLISH);
        verify(slots, never()).closeForApprovedLeave(any(), any());

        com.example.hms.model.StaffLeaveRequest leave = approvedLeave(here, buildUser(UUID.randomUUID(), "b@example.com"),
            TODAY, TODAY.plusDays(2));
        leave.setStatus(com.example.hms.enums.StaffLeaveStatus.PENDING);
        leave.setStaff(buildStaff(UUID.randomUUID(), here));
        service.decideLeave(leave.getId(), new com.example.hms.payload.dto.StaffLeaveDecisionDTO(
            com.example.hms.enums.StaffLeaveStatus.APPROVED, null), Locale.ENGLISH);

        // After the approval is written (and flushed): the slot query must read it as approved.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(leaveRepository, slots);
        order.verify(leaveRepository).flush();
        // Review of #1864: at the leave's own hospital only.
        order.verify(slots).closeForApprovedLeave(leave.getStaff().getId(), here);
    }

    /** Review of #1820: the record has moved to another hospital since the leave was asked here. */
    @Test
    void approvingTheLeaveOfARecordThatHasMovedTakesThisHospitalsShiftsOnly() {
        UUID here = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        actAt(here);
        when(roleValidator.getCurrentUserId()).thenReturn(actor);
        when(roleValidator.isHospitalAdmin(any(), eq(here))).thenReturn(true);
        when(userRepository.findById(actor)).thenReturn(Optional.of(buildUser(actor, "admin@example.com")));
        when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.model.StaffLeaveRequest leave = approvedLeave(here, buildUser(UUID.randomUUID(), "a@example.com"),
            TODAY, TODAY.plusDays(2));
        leave.setStatus(com.example.hms.enums.StaffLeaveStatus.PENDING);
        leave.setStaff(buildStaff(UUID.randomUUID(), UUID.randomUUID()));

        service.decideLeave(leave.getId(), new com.example.hms.payload.dto.StaffLeaveDecisionDTO(
            com.example.hms.enums.StaffLeaveStatus.APPROVED, null), Locale.ENGLISH);

        assertThat(leave.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.APPROVED);
        // Review of #1870: the request's row is locked before its state is read.
        org.mockito.InOrder rowFirst = org.mockito.Mockito.inOrder(leaveRepository);
        rowFirst.verify(leaveRepository).findLockedById(leave.getId());
        rowFirst.verify(leaveRepository).findDetailedById(leave.getId());
        // Review of #1829: read under the lock a shift being completed holds, never before it.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, shiftRepository);
        order.verify(staffRepository).findLockedById(leave.getStaff().getId());
        // Review of #1870: from the day before, for a night shift that runs into the leave.
        order.verify(shiftRepository).findActiveShiftsBetween(leave.getStaff().getId(), here, TODAY.minusDays(1),
            TODAY.plusDays(2));
    }

    private static com.example.hms.model.StaffShift plannedShift(LocalDate day, int fromHour, int toHour) {
        com.example.hms.model.StaffShift shift = new com.example.hms.model.StaffShift();
        shift.setId(UUID.randomUUID());
        shift.setShiftDate(day);
        shift.setStartTime(java.time.LocalTime.of(fromHour, 0));
        shift.setEndTime(java.time.LocalTime.of(toHour, 0));
        shift.setStatus(com.example.hms.enums.StaffShiftStatus.SCHEDULED);
        return shift;
    }

    /**
     * Review of #1870: approving a leave cancels the shifts whose hours it holds, and no other. A part-day leave
     * keeps the day's shifts it does not touch; a whole-day leave takes the night shift of the eve that runs into it.
     */
    @Test
    void approvingALeaveCancelsOnlyTheShiftsWhoseHoursItHolds() {
        UUID here = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        actAt(here);
        when(roleValidator.getCurrentUserId()).thenReturn(actor);
        when(roleValidator.isHospitalAdmin(any(), eq(here))).thenReturn(true);
        when(userRepository.findById(actor)).thenReturn(Optional.of(buildUser(actor, "admin@example.com")));
        when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.payload.dto.StaffLeaveDecisionDTO approve = new com.example.hms.payload.dto.StaffLeaveDecisionDTO(
            com.example.hms.enums.StaffLeaveStatus.APPROVED, null);
        LocalDate day = TODAY.plusDays(3);

        // 09:00 to 10:00 on one day.
        com.example.hms.model.StaffLeaveRequest partDay = approvedLeave(here, buildUser(UUID.randomUUID(), "a@example.com"),
            day, day);
        partDay.setStatus(com.example.hms.enums.StaffLeaveStatus.PENDING);
        partDay.setStaff(buildStaff(UUID.randomUUID(), here));
        partDay.setStartTime(java.time.LocalTime.of(9, 0));
        partDay.setEndTime(java.time.LocalTime.of(10, 0));
        com.example.hms.model.StaffShift morning = plannedShift(day, 8, 12);
        com.example.hms.model.StaffShift afternoon = plannedShift(day, 14, 18);
        com.example.hms.model.StaffShift nightBefore = plannedShift(day.minusDays(1), 22, 6);
        com.example.hms.model.StaffShift nightAfter = plannedShift(day, 22, 6);
        when(shiftRepository.findActiveShiftsBetween(partDay.getStaff().getId(), here, day.minusDays(1), day))
            .thenReturn(List.of(nightBefore, morning, afternoon, nightAfter));

        service.decideLeave(partDay.getId(), approve, Locale.ENGLISH);

        assertThat(morning.getStatus()).isEqualTo(com.example.hms.enums.StaffShiftStatus.CANCELLED);
        assertThat(List.of(afternoon, nightBefore, nightAfter))
            .allMatch(shift -> shift.getStatus() == com.example.hms.enums.StaffShiftStatus.SCHEDULED);

        // The whole day.
        com.example.hms.model.StaffLeaveRequest wholeDay = approvedLeave(here, buildUser(UUID.randomUUID(), "b@example.com"),
            day, day);
        wholeDay.setStatus(com.example.hms.enums.StaffLeaveStatus.PENDING);
        wholeDay.setStaff(buildStaff(UUID.randomUUID(), here));
        com.example.hms.model.StaffShift eveNight = plannedShift(day.minusDays(1), 22, 6);
        com.example.hms.model.StaffShift eveDay = plannedShift(day.minusDays(1), 8, 16);
        com.example.hms.model.StaffShift onTheDay = plannedShift(day, 14, 18);
        when(shiftRepository.findActiveShiftsBetween(wholeDay.getStaff().getId(), here, day.minusDays(1), day))
            .thenReturn(List.of(eveNight, eveDay, onTheDay));

        service.decideLeave(wholeDay.getId(), approve, Locale.ENGLISH);

        assertThat(List.of(eveNight, onTheDay))
            .allMatch(shift -> shift.getStatus() == com.example.hms.enums.StaffShiftStatus.CANCELLED);
        assertThat(eveDay.getStatus()).isEqualTo(com.example.hms.enums.StaffShiftStatus.SCHEDULED);
    }

    /**
     * Review of #1870: a cancellation confirmed on a pending request does not withdraw the leave approved meanwhile.
     */
    @Test
    void cancellingARequestDecidedSinceItWasShownIsRefused() {
        UUID here = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        com.example.hms.model.User requester = new com.example.hms.model.User();
        requester.setId(requesterId);
        actAt(here);
        when(roleValidator.getCurrentUserId()).thenReturn(requesterId);
        lenient().when(userRepository.findById(requesterId)).thenReturn(Optional.of(requester));
        lenient().when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.model.StaffLeaveRequest leave = approvedLeave(here, requester, TODAY.plusDays(2), TODAY.plusDays(5));

        UUID leaveId = leave.getId();
        assertThatThrownBy(() -> service.cancelLeave(leaveId, com.example.hms.enums.StaffLeaveStatus.PENDING,
                Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        // The row is locked before its state is read: a decision made at the same moment is read, not overwritten.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(leaveRepository);
        order.verify(leaveRepository).findLockedById(leaveId);
        order.verify(leaveRepository).findDetailedById(leaveId);
        assertThat(leave.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.APPROVED);
        verify(leaveRepository, never()).save(any());

        service.cancelLeave(leave.getId(), com.example.hms.enums.StaffLeaveStatus.APPROVED, Locale.ENGLISH);
        assertThat(leave.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.CANCELLED);
    }

    /**
     * Review of #1870: what a cancellation does is said by the server, on its own date, with each leave; and a
     * cancellation confirmed as one act is refused when the server would do the other (the PC's date was wrong, or
     * the day turned). Nothing is written, so an approved leave is not cancelled whole (its cancelled shifts would
     * not come back) by someone who confirmed ending it early, nor ended early by someone who confirmed cancelling.
     */
    @Test
    void cancellingALeaveAsAnotherActThanTheServersIsRefused() {
        UUID here = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        com.example.hms.model.User requester = new com.example.hms.model.User();
        requester.setId(requesterId);
        actAt(here);
        when(roleValidator.getCurrentUserId()).thenReturn(requesterId);
        lenient().when(userRepository.findById(requesterId)).thenReturn(Optional.of(requester));
        lenient().when(leaveRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.enums.StaffLeaveStatus approved = com.example.hms.enums.StaffLeaveStatus.APPROVED;

        // Starts today on the server: still cancelled whole. A PC already on tomorrow offered « end early ».
        com.example.hms.model.StaffLeaveRequest startsToday = approvedLeave(here, requester, TODAY, TODAY.plusDays(4));
        UUID startsTodayId = startsToday.getId();
        assertThatThrownBy(() -> service.cancelLeave(startsTodayId, approved,
                com.example.hms.enums.StaffLeaveCancellationKind.END_EARLY, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        assertThat(startsToday.getStatus()).isEqualTo(approved);
        assertThat(startsToday.getEndDate()).isEqualTo(TODAY.plusDays(4));

        // Started yesterday on the server: ended early. A PC still on yesterday offered « cancel the leave ».
        com.example.hms.model.StaffLeaveRequest underWay =
            approvedLeave(here, requester, TODAY.minusDays(1), TODAY.plusDays(4));
        UUID underWayId = underWay.getId();
        assertThatThrownBy(() -> service.cancelLeave(underWayId, approved,
                com.example.hms.enums.StaffLeaveCancellationKind.CANCEL_APPROVED, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class);
        assertThat(underWay.getStatus()).isEqualTo(approved);
        assertThat(underWay.getEndDate()).isEqualTo(TODAY.plusDays(4));

        verify(messageSource, org.mockito.Mockito.times(2))
            .getMessage(eq("schedule.leave.cancel.kindChanged"), any(), anyString(), any());
        verify(leaveRepository, never()).save(any());
        // The row is locked before the kind is worked out: the kind compared is the kind applied.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(leaveRepository);
        order.verify(leaveRepository).findLockedById(underWayId);
        order.verify(leaveRepository).findDetailedById(underWayId);

        // The act the server names is accepted, and its answer says what is left to do.
        assertThat(service.cancelLeave(underWayId, approved,
                com.example.hms.enums.StaffLeaveCancellationKind.END_EARLY, Locale.ENGLISH).cancellationKind())
            .isNull();
        assertThat(underWay.getStatus()).isEqualTo(approved);
        assertThat(underWay.getEndDate()).isEqualTo(TODAY.minusDays(1));
        service.cancelLeave(startsTodayId, approved,
            com.example.hms.enums.StaffLeaveCancellationKind.CANCEL_APPROVED, Locale.ENGLISH);
        assertThat(startsToday.getStatus()).isEqualTo(com.example.hms.enums.StaffLeaveStatus.CANCELLED);
    }

    /** Review of #1870: each leave read carries the act its cancellation is on the server's date. */
    @Test
    void aLeaveReadSaysWhatItsCancellationDoesOnTheServersDate() {
        UUID here = UUID.randomUUID();
        com.example.hms.model.User requester = new com.example.hms.model.User();
        requester.setId(UUID.randomUUID());
        actAt(here);
        com.example.hms.model.Hospital hospital = buildStaff(UUID.randomUUID(), here).getHospital();
        com.example.hms.enums.StaffLeaveStatus approved = com.example.hms.enums.StaffLeaveStatus.APPROVED;
        when(leaveRepository.findTouchingAtHospital(eq(here), any(), any())).thenReturn(List.of(
            leaveOf(hospital, requester, com.example.hms.enums.StaffLeaveStatus.PENDING, TODAY.minusDays(2), TODAY),
            leaveOf(hospital, requester, approved, TODAY, TODAY.plusDays(2)),
            leaveOf(hospital, requester, approved, TODAY.minusDays(1), TODAY),
            leaveOf(hospital, requester, approved, TODAY.minusDays(5), TODAY.minusDays(1)),
            leaveOf(hospital, requester, com.example.hms.enums.StaffLeaveStatus.REJECTED, TODAY, TODAY)));

        assertThat(service.findLeaves(here, null, null, TODAY.minusDays(7), TODAY.plusDays(7), Locale.ENGLISH))
            .extracting(com.example.hms.payload.dto.StaffLeaveResponseDTO::cancellationKind)
            .containsExactly(
                com.example.hms.enums.StaffLeaveCancellationKind.CANCEL_REQUEST,
                com.example.hms.enums.StaffLeaveCancellationKind.CANCEL_APPROVED,
                com.example.hms.enums.StaffLeaveCancellationKind.END_EARLY,
                null,
                null);
    }

    private static com.example.hms.model.StaffLeaveRequest leaveOf(com.example.hms.model.Hospital hospital,
            com.example.hms.model.User requester, com.example.hms.enums.StaffLeaveStatus status,
            LocalDate start, LocalDate end) {
        com.example.hms.model.StaffLeaveRequest leave = com.example.hms.model.StaffLeaveRequest.builder()
            .hospital(hospital).requestedBy(requester).status(status).startDate(start).endDate(end).build();
        leave.setId(UUID.randomUUID());
        return leave;
    }

    private com.example.hms.model.StaffLeaveRequest approvedLeave(UUID hospitalId, com.example.hms.model.User requester,
            LocalDate start, LocalDate end) {
        com.example.hms.model.StaffLeaveRequest leave = com.example.hms.model.StaffLeaveRequest.builder()
            .hospital(buildStaff(UUID.randomUUID(), hospitalId).getHospital())
            .requestedBy(requester)
            .status(com.example.hms.enums.StaffLeaveStatus.APPROVED)
            .startDate(start).endDate(end)
            .build();
        leave.setId(UUID.randomUUID());
        when(leaveRepository.findDetailedById(leave.getId())).thenReturn(Optional.of(leave));
        return leave;
    }

    /** QA D602: hospital A's own admin cannot move A's shift to hospital B through the body either. */
    @Test
    void d602_ownAdmin_cannotMoveTheShiftToAnotherHospital() {
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        Staff doctorA = buildStaff(UUID.randomUUID(), hospitalA);
        StaffShift shift = shiftAt(doctorA);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        when(roleValidator.isHospitalAdmin(any(), eq(hospitalA))).thenReturn(true);
        actAt(hospitalA);

        StaffShiftRequestDTO move = new StaffShiftRequestDTO(doctorA.getId(), hospitalB, null,
            TODAY.plusDays(1), LocalTime.of(8, 0), LocalTime.of(16, 0), StaffShiftType.MORNING, null);

        UUID shiftId = shift.getId();
        assertThatThrownBy(() -> service.updateShift(shiftId, move, Locale.ENGLISH))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("schedule.shift.hospital.immutable");
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** D602 path re-verified: hospital A's admin still edits A's shift (new time, same staff). */
    @Test
    void d602_ownAdmin_stillEditsTheShift() {
        UUID hospitalA = UUID.randomUUID();
        Staff doctorA = buildStaff(UUID.randomUUID(), hospitalA);
        StaffShift shift = shiftAt(doctorA);
        UUID actor = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(actor);
        when(roleValidator.isHospitalAdmin(any(), eq(hospitalA))).thenReturn(true);
        when(staffRepository.findById(doctorA.getId())).thenReturn(Optional.of(doctorA));
        when(hospitalRepository.findClinicalById(hospitalA)).thenReturn(Optional.of(doctorA.getHospital()));
        lenient().when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(any(), any(), any())).thenReturn(Optional.empty());
        lenient().when(staffAvailabilityRepository.save(any(StaffAvailability.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(leaveRepository.findLeavesOverlappingDate(any(), any(), any())).thenReturn(Collections.emptyList());
        when(userRepository.findById(actor)).thenReturn(Optional.of(buildUser(actor, "admin@example.com")));
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(i -> i.getArgument(0));
        actAt(hospitalA);

        StaffShiftRequestDTO edit = new StaffShiftRequestDTO(doctorA.getId(), hospitalA, null,
            TODAY.plusDays(1), LocalTime.of(9, 0), LocalTime.of(17, 0), StaffShiftType.MORNING, null);

        service.updateShift(shift.getId(), edit, Locale.ENGLISH);

        assertThat(shift.getStartTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(shift.getHospital().getId()).isEqualTo(hospitalA);
    }

    // ── QA D635: only a shift type that runs past midnight may end before it starts ──

    @Test
    void d635_morningShiftFrom16To08_isRefused() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        StaffShiftRequestDTO backwards = new StaffShiftRequestDTO(staffId, hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(16, 0), LocalTime.of(8, 0), StaffShiftType.MORNING, null);

        // QA round 29 (assertion changed): named on endTime.
        assertThatThrownBy(() -> service.scheduleShift(backwards, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("endTime"))
            .hasMessageContaining("schedule.shift.timeRange.invalid");
        verify(shiftRepository, never()).save(any(StaffShift.class));
    }

    /** D635 path re-verified: a NIGHT shift 22:00 to 06:00 is still accepted. */
    @Test
    void d635_nightShiftAcrossMidnight_isStillAccepted() {
        UUID staffId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        Staff staff = buildStaff(staffId, hospitalId);
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(staff.getHospital()));
        when(roleValidator.isSuperAdminFromAuth()).thenReturn(true);
        when(roleValidator.getCurrentUserId()).thenReturn(actorId);
        lenient().when(staffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate(any(), any(), any())).thenReturn(Optional.empty());
        lenient().when(staffAvailabilityRepository.save(any(StaffAvailability.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(leaveRepository.findLeavesOverlappingDate(any(), any(), any())).thenReturn(Collections.emptyList());
        when(userRepository.findById(actorId)).thenReturn(Optional.of(buildUser(actorId, "a@example.com")));
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(i -> i.getArgument(0));

        StaffShiftRequestDTO night = new StaffShiftRequestDTO(staffId, hospitalId, null, TODAY.plusDays(1),
            LocalTime.of(22, 0), LocalTime.of(6, 0), StaffShiftType.NIGHT, null);

        assertThat(service.scheduleShift(night, Locale.ENGLISH)).isNotNull();
    }

    // ── QA D878: the planning page offers bulk planning only to a caller whose writes succeed ──

    @Test
    void canManageSchedules_isFalseForADoctorWhoHeadsNoDepartment() {
        // The QA scenario: DOCTOR_A, pinned to their hospital, no admin role, no department headed.
        UUID doctorUserId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff doctorStaff = buildStaff(UUID.randomUUID(), hospitalId);
        pinTo(hospitalId);
        try {
            when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);
            when(roleValidator.isSuperAdminFromAuth()).thenReturn(false);
            when(roleValidator.isHospitalAdmin(doctorUserId, hospitalId)).thenReturn(false);
            when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(doctorUserId)).thenReturn(Optional.of(doctorStaff));
            when(departmentRepository.existsByHeadOfDepartmentId(doctorStaff.getId())).thenReturn(false);

            assertThat(service.canManageSchedules()).isFalse();
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    void canManageSchedules_isTrueForADepartmentHead() {
        UUID headUserId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Staff head = buildStaff(UUID.randomUUID(), hospitalId);
        pinTo(hospitalId);
        try {
            when(roleValidator.getCurrentUserId()).thenReturn(headUserId);
            when(roleValidator.isHospitalAdmin(headUserId, hospitalId)).thenReturn(false);
            when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(headUserId)).thenReturn(Optional.of(head));
            when(departmentRepository.existsByHeadOfDepartmentId(head.getId())).thenReturn(true);

            assertThat(service.canManageSchedules()).isTrue();
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    void canManageSchedules_isTrueForTheAdministratorOfTheActingHospital() {
        UUID adminUserId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        pinTo(hospitalId);
        try {
            when(roleValidator.getCurrentUserId()).thenReturn(adminUserId);
            when(roleValidator.isHospitalAdmin(adminUserId, hospitalId)).thenReturn(true);

            assertThat(service.canManageSchedules()).isTrue();
            verify(departmentRepository, never()).existsByHeadOfDepartmentId(any());
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    void canManageSchedules_isFalseWithoutAUser() {
        when(roleValidator.getCurrentUserId()).thenReturn(null);
        assertThat(service.canManageSchedules()).isFalse();
    }

    private static void pinTo(UUID hospitalId) {
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .activeHospitalId(hospitalId)
                .permittedHospitalIds(java.util.Set.of(hospitalId))
                .build());
    }
}
