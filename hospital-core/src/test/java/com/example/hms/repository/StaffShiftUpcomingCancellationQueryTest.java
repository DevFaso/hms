package com.example.hms.repository;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.StaffShiftStatus;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffShift;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r112 R112-03: deactivating a staff member left their shifts still to come on the rota. The deactivation
 * cancels them; pinned here against a real database: only the shifts still to come, only scheduled ones, and a second run changes nothing. Every name is fictional.
 */
@TenantScopedDataJpaTest
class StaffShiftUpcomingCancellationQueryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final LocalTime NOON = LocalTime.NOON;
    private static final LocalDateTime NOW = TODAY.atTime(NOON);

    @Autowired private StaffShiftRepository shiftRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private EntityManager entityManager;
    @Autowired private StaffAvailabilityRepository dayRepository;

    private final AtomicInteger sequence = new AtomicInteger();

    private Hospital hospital;
    private Staff staff;
    private StaffShift yesterday;
    private StaffShift thisMorning;
    private StaffShift thisAfternoon;
    private StaffShift tomorrow;
    private StaffShift completedTomorrow;

    @BeforeEach
    void seed() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        hospital = hospitalRepository.save(Hospital.builder().name("Hopital FICTIF A").code("SHA" + nextId()).build());
        Role nurseRole = roleRepository.findByCode("ROLE_NURSE").orElseGet(() -> roleRepository.save(Role.builder()
            .name("ROLE_NURSE " + nextId()).code("ROLE_NURSE").description("shift").build()));
        User user = user();
        UserRoleHospitalAssignment assignment = assignment(user, nurseRole, hospital);
        Department ward = departmentRepository.save(Department.builder()
            .hospital(hospital).assignment(assignment).name("Salle FICTIF").code("D" + nextId()).build());
        staff = staffRepository.save(Staff.builder()
            .user(user).hospital(hospital).department(ward).assignment(assignment)
            .jobTitle(JobTitle.NURSE).employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId()).name("Essai FICTIF").active(true).build());

        yesterday = shift(hospital, ward, TODAY.minusDays(1), LocalTime.of(14, 0), StaffShiftStatus.SCHEDULED);
        thisMorning = shift(hospital, ward, TODAY, LocalTime.of(8, 0), StaffShiftStatus.SCHEDULED);
        thisAfternoon = shift(hospital, ward, TODAY, LocalTime.of(14, 0), StaffShiftStatus.SCHEDULED);
        tomorrow = shift(hospital, ward, TODAY.plusDays(1), LocalTime.of(7, 0), StaffShiftStatus.SCHEDULED);
        completedTomorrow = shift(hospital, ward, TODAY.plusDays(1), LocalTime.of(19, 0), StaffShiftStatus.COMPLETED);
        entityManager.flush();
        HospitalContextHolder.clear();
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("lists and cancels the scheduled shifts still to come at the staff member's hospital, once")
    void cancelsOnlyTheShiftsStillToComeHere() {
        assertThat(shiftRepository.findUpcomingScheduled(staff.getId(), hospital.getId(), TODAY, NOON))
            .extracting(StaffShift::getId)
            .containsExactly(thisAfternoon.getId(), tomorrow.getId());

        int cancelled = shiftRepository.cancelUpcomingScheduled(staff.getId(), hospital.getId(), TODAY, NOON,
            "Practitioner deactivated", NOW);
        entityManager.clear();

        assertThat(cancelled).isEqualTo(2);
        assertThat(status(thisAfternoon)).isEqualTo(StaffShiftStatus.CANCELLED);
        assertThat(status(tomorrow)).isEqualTo(StaffShiftStatus.CANCELLED);
        assertThat(shiftRepository.findById(tomorrow.getId()).orElseThrow().getCancellationReason())
            .isEqualTo("Practitioner deactivated");
        assertThat(status(yesterday)).as("past").isEqualTo(StaffShiftStatus.SCHEDULED);
        assertThat(status(thisMorning)).as("already started").isEqualTo(StaffShiftStatus.SCHEDULED);
        assertThat(status(completedTomorrow)).as("not scheduled").isEqualTo(StaffShiftStatus.COMPLETED);
        // Another hospital's shifts: the queries are held to s.hospital.id (StaffDeactivationEffectsTest), and a
        // shift's hospital must equal its staff record's, so none can be seeded here.
        assertThat(shiftRepository.findUpcomingScheduled(staff.getId(), java.util.UUID.randomUUID(), TODAY, NOON))
            .isEmpty();

        assertThat(shiftRepository.cancelUpcomingScheduled(staff.getId(), hospital.getId(), TODAY, NOON,
            "Practitioner deactivated", NOW)).as("a second run changes nothing").isZero();
    }

    /**
     * QA r112 R112-02: a staff row switched off before #1732 with shifts still to come is found by the catch-up; once
     * handed over it is never found again, and an active colleague is never found.
     */
    @Test
    @DisplayName("the catch-up finds a staff row switched off with work left, and not again once handed over")
    void theCatchUpFindsNoLongerActiveStaffWithWorkLeft() {
        java.util.List<com.example.hms.enums.SlotStatus> free =
            java.util.List.of(com.example.hms.enums.SlotStatus.OPEN, com.example.hms.enums.SlotStatus.HELD);
        java.util.Set<com.example.hms.enums.AppointmentStatus> open = com.example.hms.model.Appointment.REASSIGNABLE;
        LocalDateTime since = NOW.minusDays(1);
        assertThat(staffRepository.findNoLongerActiveWithWorkLeft(since, since.toLocalDate(), free, open))
            .as("still active: none of its work is handed over").doesNotContain(staff.getId());

        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        staff.setActive(false);
        staffRepository.saveAndFlush(staff);
        HospitalContextHolder.clear();
        assertThat(staffRepository.findNoLongerActiveWithWorkLeft(since, since.toLocalDate(), free, open))
            .containsExactly(staff.getId());

        shiftRepository.cancelUpcomingScheduled(staff.getId(), hospital.getId(), TODAY, NOON, "Practitioner deactivated",
            NOW);
        // The two shifts left (yesterday, this morning) are past at the hospital's clock: the reach-back still lists
        // the row (harmless: the hand-over finds nothing to do), so cancel those too to show a row with nothing left.
        shiftRepository.cancelUpcomingScheduled(staff.getId(), hospital.getId(), TODAY.minusDays(2), NOON,
            "Practitioner deactivated", NOW);
        entityManager.clear();
        assertThat(staffRepository.findNoLongerActiveWithWorkLeft(since, since.toLocalDate(), free, open))
            .as("handed over: nothing left to find").isEmpty();
    }

    /**
     * Review of #1739 (Rex): the hospital a shift write rechecks under the staff lock is read from the database, not
     * from the copy already loaded: a move to another hospital written behind that copy's back is seen.
     */
    @Test
    @DisplayName("the hospital check under the lock reads the database, not the copy already loaded")
    void theHospitalCheckReadsTheDatabaseNotTheLoadedCopy() {
        assertThat(staffRepository.belongsToHospitalNow(staff.getId(), hospital.getId())).isTrue();

        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital other = hospitalRepository.save(Hospital.builder().name("Hopital FICTIF B").code("SHB" + nextId()).build());
        Staff loaded = staffRepository.findById(staff.getId()).orElseThrow();
        // The move, as another transaction would commit it: the copy in this context keeps the old hospital.
        entityManager.createQuery("UPDATE Staff s SET s.hospital = :to WHERE s.id = :id")
            .setParameter("to", other).setParameter("id", staff.getId()).executeUpdate();
        HospitalContextHolder.clear();

        assertThat(loaded.getHospital().getId()).as("the copy read before the move").isEqualTo(hospital.getId());
        assertThat(staffRepository.belongsToHospitalNow(staff.getId(), hospital.getId())).isFalse();
        assertThat(staffRepository.belongsToHospitalNow(staff.getId(), other.getId())).isTrue();
    }

    /**
     * Review of #1739 (Rex): overlap is on full date-time intervals, across midnight. Seeded: tomorrow 07:00-11:00.
     */
    @Test
    @DisplayName("an overnight shift overlaps the next morning's shift; touching ends and cancelled shifts do not")
    void overlapReadsFullIntervalsAcrossMidnight() {
        java.util.UUID id = staff.getId();
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY, LocalTime.of(22, 0), LocalTime.of(8, 0), null))
            .as("tonight 22:00 to tomorrow 08:00 runs into tomorrow 07:00-11:00").isTrue();
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY, LocalTime.of(22, 0), LocalTime.of(7, 0), null))
            .as("ends as the morning shift starts").isFalse();
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY.plusDays(2), LocalTime.of(1, 0),
            LocalTime.of(3, 0), null)).as("the day after: nothing there").isFalse();
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY.plusDays(1), LocalTime.of(10, 0),
            LocalTime.of(12, 0), tomorrow.getId())).as("the shift itself is left out").isFalse();
        // A night that started yesterday and runs into this morning's shift (08:00-12:00).
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY.minusDays(1), LocalTime.of(23, 0),
            LocalTime.of(9, 0), null)).isTrue();

        shiftRepository.cancelUpcomingScheduled(id, hospital.getId(), TODAY.minusDays(2), NOON, "x", NOW);
        entityManager.clear();
        assertThat(shiftRepository.existsOverlappingShift(id, TODAY, LocalTime.of(22, 0), LocalTime.of(8, 0), null))
            .as("a cancelled shift holds no hours").isFalse();
    }

    /**
     * QA on dev: the hours the rota wrote for a day follow the shifts left on it, read from the database: the
     * shifts a deactivation cancels in one statement are no longer among them, though the copies loaded before it
     * still read "scheduled". Seeded: today 08:00-12:00 (started) and 14:00-18:00, tomorrow 07:00-11:00 and a
     * completed 19:00-23:00, yesterday 14:00-18:00.
     */
    @Test
    @DisplayName("the day record written for shifts follows the ones left after a cancellation in one statement")
    void theDayRecordFollowsTheShiftsLeftInTheDatabase() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        com.example.hms.model.StaffAvailability today = day(TODAY, 8, 18, true);
        com.example.hms.model.StaffAvailability next = day(TODAY.plusDays(1), 7, 23, true);
        com.example.hms.model.StaffAvailability own = day(TODAY.plusDays(2), 9, 17, false);
        StaffShift later = shift(hospital, thisMorning.getDepartment(), TODAY.plusDays(3), LocalTime.of(8, 0),
            StaffShiftStatus.SCHEDULED);
        com.example.hms.model.StaffAvailability last = day(TODAY.plusDays(3), 8, 12, true);
        entityManager.flush();

        assertThat(shiftRepository.findLiveShiftsOfDay(staff.getId(), hospital.getId(), TODAY))
            .extracting(StaffShift::getId).containsExactlyInAnyOrder(thisMorning.getId(), thisAfternoon.getId());

        // No clear: the copies of the shifts in this context still say SCHEDULED.
        shiftRepository.cancelUpcomingScheduled(staff.getId(), hospital.getId(), TODAY, NOON, "x", NOW);
        for (int offset = 0; offset <= 3; offset++) {
            com.example.hms.service.support.ShiftDayRecord.reconcile(shiftRepository, dayRepository, staff.getId(),
                hospital.getId(), TODAY.plusDays(offset));
        }
        entityManager.flush();
        entityManager.clear();

        assertThat(hours(today)).as("this morning's shift is left").isEqualTo("08:00-12:00");
        assertThat(hours(next)).as("the completed evening is left").isEqualTo("19:00-23:00");
        assertThat(hours(own)).as("entered by the hospital: untouched").isEqualTo("09:00-17:00");
        assertThat(dayRepository.findById(last.getId())).as("its only shift is cancelled").isEmpty();
        assertThat(status(later)).isEqualTo(StaffShiftStatus.CANCELLED);
        HospitalContextHolder.clear();
    }

    private com.example.hms.model.StaffAvailability day(LocalDate date, int fromHour, int toHour, boolean byTheRota) {
        return dayRepository.save(com.example.hms.model.StaffAvailability.builder()
            .staff(staff).hospital(hospital).date(date).availableFrom(LocalTime.of(fromHour, 0))
            .availableTo(LocalTime.of(toHour, 0)).writtenForShift(byTheRota).build());
    }

    private String hours(com.example.hms.model.StaffAvailability day) {
        com.example.hms.model.StaffAvailability stored = dayRepository.findById(day.getId()).orElseThrow();
        return stored.getAvailableFrom() + "-" + stored.getAvailableTo();
    }

    private StaffShiftStatus status(StaffShift shift) {
        return shiftRepository.findById(shift.getId()).orElseThrow().getStatus();
    }

    private StaffShift shift(Hospital at, Department department, LocalDate date, LocalTime start,
                             StaffShiftStatus status) {
        return shiftRepository.save(StaffShift.builder()
            .staff(staff).hospital(at).department(department)
            .shiftDate(date).startTime(start).endTime(start.plusHours(4))
            .status(status).scheduledBy(staff.getUser()).build());
    }

    private UserRoleHospitalAssignment assignment(User user, Role role, Hospital at) {
        return assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId()).user(user).hospital(at).role(role)
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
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
