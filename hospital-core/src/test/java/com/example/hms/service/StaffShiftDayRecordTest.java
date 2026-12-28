package com.example.hms.service;

import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.enums.StaffShiftStatus;
import com.example.hms.enums.StaffShiftType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffAvailability;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.StaffShift;
import com.example.hms.model.User;
import com.example.hms.payload.dto.StaffLeaveDecisionDTO;
import com.example.hms.payload.dto.StaffShiftRequestDTO;
import com.example.hms.payload.dto.StaffShiftStatusUpdateDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * QA on dev: planning a shift on a day its hospital had not entered writes that day's working hours, and cancelling
 * the shift left them: a cancelled 22:00-06:00 night still refused daytime bookings, and nothing could undo it.
 * The record the rota wrote now follows the shifts left on its day through every shift write (cancel, put back,
 * edit, move, a leave's approval); a day the hospital entered itself is never touched. The shifts and the day
 * records are kept in memory here, read and written as the repositories would. Every name is fictional.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("A shift cancelled or changed leaves the day as the remaining shifts make it")
class StaffShiftDayRecordTest {

    private static final LocalDate TODAY = LocalDate.of(2099, 3, 2);
    private static final LocalDate DAY = TODAY.plusDays(2);
    private static final Clock FIXED =
        Clock.fixed(TODAY.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());

    @Mock private StaffShiftRepository shiftRepository;
    @Mock private StaffLeaveRequestRepository leaveRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private StaffAvailabilityRepository dayRepository;
    @Mock private RoleValidator roleValidator;
    @Mock private MessageSource messageSource;
    @Mock private UserRepository userRepository;

    private final List<StaffShift> rota = new ArrayList<>();
    private final Map<LocalDate, StaffAvailability> days = new HashMap<>();

    private StaffSchedulingServiceImpl service;
    private Hospital hospital;
    private Staff staff;

    @BeforeEach
    void setUp() {
        when(messageSource.getMessage(anyString(), any(), anyString(), any())).thenAnswer(i -> i.getArgument(0));
        service = new StaffSchedulingServiceImpl(shiftRepository, leaveRepository, staffRepository,
            hospitalRepository, departmentRepository, dayRepository, new com.example.hms.mapper.StaffSchedulingMapper(),
            roleValidator, messageSource, userRepository, FIXED);

        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Hopital FICTIF");
        staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        staff.setActive(true);
        User account = new User();
        account.setId(UUID.randomUUID());
        account.setActive(true);
        staff.setUser(account);
        User actor = new User();
        actor.setId(UUID.randomUUID());
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(hospital.getId())
            .permittedHospitalIds(Set.of(hospital.getId())).hospitalAdmin(true).build());

        when(roleValidator.getCurrentUserId()).thenReturn(actor.getId());
        when(roleValidator.isHospitalAdmin(any(), eq(hospital.getId()))).thenReturn(true);
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(staffRepository.isActivePractitionerNow(any())).thenReturn(true);
        when(staffRepository.belongsToHospitalNow(any(), any())).thenReturn(true);
        when(hospitalRepository.findClinicalById(hospital.getId())).thenReturn(Optional.of(hospital));
        when(leaveRepository.findLeavesOverlappingDate(any(), any(), any())).thenReturn(List.of());

        // The rota, as the repository reads it.
        when(shiftRepository.save(any(StaffShift.class))).thenAnswer(i -> {
            StaffShift shift = i.getArgument(0);
            if (shift.getId() == null) {
                shift.setId(UUID.randomUUID());
                rota.add(shift);
            }
            return shift;
        });
        when(shiftRepository.findDetailedById(any())).thenAnswer(i ->
            rota.stream().filter(s -> s.getId().equals(i.getArgument(0))).findFirst());
        when(shiftRepository.findStaffIdByIdAndHospitalId(any(), eq(hospital.getId()))).thenAnswer(i ->
            rota.stream().filter(s -> s.getId().equals(i.getArgument(0))).map(s -> s.getStaff().getId()).findFirst());
        when(shiftRepository.findLiveShiftsOfDay(eq(staff.getId()), eq(hospital.getId()), any())).thenAnswer(i ->
            rota.stream().filter(s -> s.getShiftDate().equals(i.getArgument(2))
                && s.getStatus() != StaffShiftStatus.CANCELLED).toList());
        when(shiftRepository.findActiveShiftsBetween(eq(staff.getId()), eq(hospital.getId()), any(), any()))
            .thenAnswer(i -> rota.stream().filter(s -> s.getStatus() == StaffShiftStatus.SCHEDULED
                && !s.getShiftDate().isBefore(i.getArgument(2)) && !s.getShiftDate().isAfter(i.getArgument(3)))
                .toList());
        // The day records of this hospital and staff record, one per date.
        when(dayRepository.findByStaff_IdAndHospital_IdAndDate(eq(staff.getId()), eq(hospital.getId()), any()))
            .thenAnswer(i -> Optional.ofNullable(days.get(i.<LocalDate>getArgument(2))));
        when(dayRepository.existsByStaff_IdAndHospital_IdAndDate(eq(staff.getId()), eq(hospital.getId()), any()))
            .thenAnswer(i -> days.containsKey(i.<LocalDate>getArgument(2)));
        when(dayRepository.save(any(StaffAvailability.class))).thenAnswer(i -> {
            StaffAvailability day = i.getArgument(0);
            days.put(day.getDate(), day);
            return day;
        });
        doAnswer(i -> days.remove(i.<StaffAvailability>getArgument(0).getDate()))
            .when(dayRepository).delete(any(StaffAvailability.class));
    }

    @AfterEach
    void clearScope() {
        HospitalContextHolder.clear();
    }

    private StaffShift plan(LocalDate date, int fromHour, int toHour) {
        service.scheduleShift(request(date, fromHour, toHour), Locale.ENGLISH);
        return rota.get(rota.size() - 1);
    }

    private StaffShiftRequestDTO request(LocalDate date, int fromHour, int toHour) {
        return new StaffShiftRequestDTO(staff.getId(), hospital.getId(), null, date, LocalTime.of(fromHour, 0),
            LocalTime.of(toHour, 0), toHour < fromHour ? StaffShiftType.NIGHT : StaffShiftType.FLEX, null);
    }

    private void cancel(StaffShift shift) {
        service.updateShiftStatus(shift.getId(), new StaffShiftStatusUpdateDTO(StaffShiftStatus.CANCELLED, "x"),
            Locale.ENGLISH);
    }

    private void assertHours(LocalDate date, int fromHour, int toHour) {
        assertThat(days.get(date)).isNotNull();
        assertThat(days.get(date).getAvailableFrom()).isEqualTo(LocalTime.of(fromHour, 0));
        assertThat(days.get(date).getAvailableTo()).isEqualTo(LocalTime.of(toHour, 0));
    }

    private StaffAvailability theHospitalEntered(LocalDate date, LocalTime from, LocalTime to) {
        StaffAvailability day = StaffAvailability.builder().staff(staff).hospital(hospital).date(date)
            .availableFrom(from).availableTo(to).dayOff(from == null).build();
        days.put(date, day);
        return day;
    }

    @Test
    @DisplayName("the defect: a cancelled night shift no longer holds its day; put back, it holds it again")
    void aCancelledNightNoLongerHoldsTheDay() {
        StaffShift night = plan(DAY, 22, 6);
        assertHours(DAY, 22, 6);
        assertThat(days.get(DAY).isWrittenForShift()).isTrue();

        cancel(night);

        assertThat(days).as("no record: the day is open again").doesNotContainKey(DAY);

        service.updateShiftStatus(night.getId(), new StaffShiftStatusUpdateDTO(StaffShiftStatus.SCHEDULED, null),
            Locale.ENGLISH);
        assertHours(DAY, 22, 6);
    }

    @Test
    @DisplayName("review of #1872: a cancelled shift recorded as worked holds its day again, never over the hospital's own")
    void aCancelledShiftRecordedAsWorkedHoldsItsDayAgain() {
        StaffShift morning = plan(DAY, 8, 12);
        cancel(morning);
        assertThat(days).doesNotContainKey(DAY);

        service.updateShiftStatus(morning.getId(), new StaffShiftStatusUpdateDTO(StaffShiftStatus.COMPLETED, null),
            Locale.ENGLISH);

        assertHours(DAY, 8, 12);
        assertThat(days.get(DAY).isWrittenForShift()).isTrue();

        // The hospital entered the day after the cancellation: its record is the day's.
        StaffShift other = plan(DAY.plusDays(1), 8, 12);
        cancel(other);
        StaffAvailability own = theHospitalEntered(DAY.plusDays(1), null, null);
        service.updateShiftStatus(other.getId(), new StaffShiftStatusUpdateDTO(StaffShiftStatus.COMPLETED, null),
            Locale.ENGLISH);
        assertThat(days.get(DAY.plusDays(1))).isSameAs(own);
        assertThat(own.isDayOff()).isTrue();
    }

    @Test
    @DisplayName("a completed shift stays on the day; only a cancellation takes it off")
    void aCompletedShiftKeepsTheDay() {
        StaffShift morning = plan(DAY, 8, 12);

        service.updateShiftStatus(morning.getId(), new StaffShiftStatusUpdateDTO(StaffShiftStatus.COMPLETED, null),
            Locale.ENGLISH);

        assertHours(DAY, 8, 12);
    }

    @Test
    @DisplayName("hours the hospital entered stay as they are when a shift inside them is cancelled, edited or moved")
    void hoursTheHospitalEnteredAreNeverTouched() {
        StaffAvailability own = theHospitalEntered(DAY, LocalTime.of(7, 0), LocalTime.of(19, 0));
        StaffShift morning = plan(DAY, 8, 12);
        assertThat(own.isWrittenForShift()).isFalse();

        service.updateShift(morning.getId(), request(DAY, 9, 13), Locale.ENGLISH);
        assertHours(DAY, 7, 19);
        // Still held to them: a shift outside the hospital's own hours is refused.
        assertThatThrownBy(() -> service.updateShift(morning.getId(), request(DAY, 6, 10), Locale.ENGLISH))
            // The message source of this test answers the key itself.
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class)
            .hasMessage("schedule.shift.availability.start");

        service.updateShift(morning.getId(), request(DAY.plusDays(1), 9, 13), Locale.ENGLISH);
        assertHours(DAY, 7, 19);
        service.updateShift(morning.getId(), request(DAY, 9, 13), Locale.ENGLISH);
        cancel(morning);

        assertThat(days.get(DAY)).isSameAs(own);
        assertHours(DAY, 7, 19);
    }

    @Test
    @DisplayName("several shifts on one day: the hours span them, and narrow to the ones left")
    void theHoursFollowTheShiftsOfTheDay() {
        StaffShift morning = plan(DAY, 8, 12);
        // Not held to the first shift's hours: they were written for it, not entered by the hospital.
        StaffShift afternoon = plan(DAY, 14, 18);
        assertHours(DAY, 8, 18);
        StaffShift night = plan(DAY, 22, 6);
        assertHours(DAY, 8, 6);

        cancel(morning);
        assertHours(DAY, 14, 6);
        cancel(night);
        assertHours(DAY, 14, 18);
        cancel(afternoon);
        assertThat(days).doesNotContainKey(DAY);
    }

    @Test
    @DisplayName("an edit is not refused by the hours written for the shift itself, and the day follows it")
    void anEditMovesTheHoursWithTheShift() {
        StaffShift morning = plan(DAY, 8, 12);

        service.updateShift(morning.getId(), request(DAY, 13, 17), Locale.ENGLISH);

        assertHours(DAY, 13, 17);
    }

    @Test
    @DisplayName("a shift moved to another date leaves its day open and holds the new one")
    void aMoveLeavesTheOldDayAndHoldsTheNewOne() {
        StaffShift morning = plan(DAY, 8, 12);
        StaffShift other = plan(DAY.plusDays(3), 8, 12);

        service.updateShift(morning.getId(), request(DAY.plusDays(1), 8, 12), Locale.ENGLISH);

        assertThat(days).doesNotContainKey(DAY);
        assertHours(DAY.plusDays(1), 8, 12);

        // Onto a day that keeps another shift: both days follow.
        service.updateShift(morning.getId(), request(DAY.plusDays(3), 14, 18), Locale.ENGLISH);
        assertThat(days).doesNotContainKey(DAY.plusDays(1));
        assertHours(DAY.plusDays(3), 8, 18);
        assertThat(other.getStatus()).isEqualTo(StaffShiftStatus.SCHEDULED);
    }

    @Test
    @DisplayName("a leave approved cancels the shifts it holds, and their days follow")
    void aLeaveApprovalReconcilesTheDaysOfTheShiftsItCancels() {
        plan(DAY, 8, 12);
        plan(DAY, 14, 18);
        plan(DAY.plusDays(1), 8, 12);
        StaffAvailability dayOff = theHospitalEntered(DAY.plusDays(2), null, null);

        StaffLeaveRequest leave = new StaffLeaveRequest();
        leave.setId(UUID.randomUUID());
        leave.setStaff(staff);
        leave.setHospital(hospital);
        leave.setStatus(StaffLeaveStatus.PENDING);
        // The morning of the first day only.
        leave.setStartDate(DAY);
        leave.setEndDate(DAY);
        leave.setStartTime(LocalTime.of(7, 0));
        leave.setEndTime(LocalTime.of(13, 0));
        when(leaveRepository.findDetailedById(leave.getId())).thenReturn(Optional.of(leave));
        when(leaveRepository.findLockedById(leave.getId())).thenReturn(Optional.of(leave));
        when(leaveRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.decideLeave(leave.getId(), new StaffLeaveDecisionDTO(StaffLeaveStatus.APPROVED, null), Locale.ENGLISH);

        assertHours(DAY, 14, 18);
        assertHours(DAY.plusDays(1), 8, 12);
        assertThat(days.get(DAY.plusDays(2))).isSameAs(dayOff);
    }
}
