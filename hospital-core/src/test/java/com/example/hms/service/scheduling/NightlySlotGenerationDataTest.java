package com.example.hms.service.scheduling;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationLifecycleState;
import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.SlotStatus;
import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.enums.StaffLeaveType;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.scheduling.SlotGenerationResultDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TenantScopedDataJpaTest;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.scheduled.SlotGenerationScheduler;
import com.example.hms.service.support.ApprovedLeave;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The nightly slot generation against a real database: the job, the generation it shares with the « Générer »
 * button, and the query that lists the hospitals. No signed-in caller anywhere: the hospital is the job's argument.
 */
@TenantScopedDataJpaTest
@DisplayName("nightly slot generation")
class NightlySlotGenerationDataTest {

    /** A Monday, 00:30 UTC. Every hospital here is on UTC. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-03-01T00:30:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2027, 3, 1);
    /** Today and the same weekday a week on: two sessions of two slots. */
    private static final int HORIZON_DAYS = 7;
    private static final int SLOTS_PER_HOSPITAL = 4;

    @Autowired private SessionTemplateRepository templateRepository;
    @Autowired private AppointmentSlotRepository slotRepository;
    @Autowired private AppointmentRepository appointmentRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private StaffLeaveRequestRepository leaveRepository;
    @Autowired private EntityManager entityManager;

    private final AtomicInteger sequence = new AtomicInteger();
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);

    private SlotInventoryServiceImpl service;
    private SlotGenerationScheduler scheduler;
    private Role doctor;

    @BeforeEach
    void setUp() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        doctor = roleRepository.findByCode("ROLE_DOCTOR").orElseGet(() -> roleRepository.save(Role.builder()
            .name("Doctor " + nextId()).code("ROLE_DOCTOR").description("nightly").build()));
        service = new SlotInventoryServiceImpl(templateRepository, slotRepository,
            appointmentRepository, patientRepository, assignmentRepository, roleValidator, CLOCK, userRepository);
        service.setStaffRepository(staffRepository);
        service.setHospitalRepository(hospitalRepository);
        service.setLeaveRepository(leaveRepository);
        service.setEntityManager(entityManager);
        scheduler = new SlotGenerationScheduler(templateRepository, service, audit, CLOCK, HORIZON_DAYS);
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("every operating hospital gets its own slots, with no caller's hospital context")
    void everyOperatingHospitalGetsItsOwnSlots() {
        Hospital first = hospital(null);
        Hospital second = hospital(null);
        template(first);
        template(second);
        // No request, no signed-in user: what a scheduled thread has.
        HospitalContextHolder.clear();

        SlotGenerationScheduler.Summary summary = scheduler.pass();

        assertThat(summary).isEqualTo(new SlotGenerationScheduler.Summary(2, 2, 0, 0, 2 * SLOTS_PER_HOSPITAL, 0));
        for (Hospital hospital : List.of(first, second)) {
            List<AppointmentSlot> slots = slotsOf(hospital);
            assertThat(slots).hasSize(SLOTS_PER_HOSPITAL).allSatisfy(slot -> {
                assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
                // Each slot is its own hospital's practitioner's, never the other's.
                assertThat(slot.getStaff().getHospital().getId()).isEqualTo(hospital.getId());
                assertThat(slot.getSessionTemplate().getHospital().getId()).isEqualTo(hospital.getId());
            });
            assertThat(slots).extracting(AppointmentSlot::getSlotDate)
                .containsOnly(TODAY, TODAY.plusDays(7));
        }
        // The hospital came from the job, never from a request's context.
        verifyNoInteractions(roleValidator);
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(2)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).extracting(AuditEventRequestDTO::getHospitalId)
            .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    @DisplayName("a suspended, archived or switched-off hospital, or one of a suspended organisation, gets nothing")
    void aHospitalThatDoesNotOperateIsSkipped() {
        Hospital operating = hospital(null);
        Hospital suspended = hospital(null);
        Hospital archived = hospital(null);
        Hospital switchedOff = hospital(null);
        Organization organization = organizationRepository.save(Organization.builder().name("Network " + nextId())
            .code("ORG" + nextId()).type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        Hospital ofSuspendedOrganisation = hospital(organization);
        List<Hospital> stopped = List.of(suspended, archived, switchedOff, ofSuspendedOrganisation);
        template(operating);
        stopped.forEach(this::template);
        // Stopped once their templates and staff exist (a closed hospital takes no new assignment).
        suspended.setLifecycleState(HospitalLifecycleState.SUSPENDED);
        archived.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        switchedOff.setActive(false);
        organization.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        hospitalRepository.saveAll(stopped);
        organizationRepository.saveAndFlush(organization);

        assertThat(templateRepository.findOperatingHospitalIdsWithTemplatesInUse(TODAY))
            .containsExactly(operating.getId());
        SlotGenerationScheduler.Summary summary = scheduler.pass();

        assertThat(summary.hospitals()).isEqualTo(1);
        assertThat(slotsOf(operating)).hasSize(SLOTS_PER_HOSPITAL);
        assertThat(stopped).allSatisfy(hospital -> assertThat(slotsOf(hospital)).isEmpty());
        // Named directly (as if listed just before it was suspended): the generation reads the hospital again.
        assertThat(stopped).allSatisfy(hospital ->
            assertThat(service.generateRollingHorizon(hospital.getId(), HORIZON_DAYS)).isEmpty());
        assertThat(stopped).allSatisfy(hospital -> assertThat(slotsOf(hospital)).isEmpty());
    }

    @Test
    @DisplayName("a hospital whose templates are all stopped or expired is not listed")
    void aHospitalWithNoTemplateInUseIsNotListed() {
        Hospital stoppedTemplate = hospital(null);
        template(stoppedTemplate).setActive(false);
        Hospital expiredTemplate = hospital(null);
        template(expiredTemplate).setEffectiveTo(TODAY.minusDays(3));
        templateRepository.flush();

        assertThat(scheduler.pass().hospitals()).isZero();
        assertThat(slotRepository.count()).isZero();
    }

    @Test
    @DisplayName("a second night creates nothing new, and a slot closed by hand stays closed")
    void idempotentAndNeverReopensAHandClosedSlot() {
        Hospital hospital = hospital(null);
        template(hospital);
        scheduler.pass();
        AppointmentSlot closed = slotsOf(hospital).get(0);
        closed.setStatus(SlotStatus.BLOCKED);
        closed.setBlockedReason("Congé");
        slotRepository.saveAndFlush(closed);

        SlotGenerationScheduler.Summary second = scheduler.pass();

        assertThat(second).isEqualTo(new SlotGenerationScheduler.Summary(1, 1, 0, 0, 0, 0));
        List<AppointmentSlot> slots = slotsOf(hospital);
        assertThat(slots).hasSize(SLOTS_PER_HOSPITAL);
        assertThat(slots).filteredOn(slot -> slot.getId().equals(closed.getId())).singleElement()
            .satisfies(slot -> {
                assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
                assertThat(slot.getBlockedReason()).isEqualTo("Congé");
            });
        // One journal row for the night that made the slots; none for the night with nothing to do.
        verify(audit, times(1)).logEvent(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("a whole day closed by the admin (a public holiday, a closed day) is never put back on sale")
    void aDayClosedByTheAdminIsNeverRecreated() {
        Hospital hospital = hospital(null);
        template(hospital);
        scheduler.pass();
        LocalDate closedDay = TODAY.plusDays(7);
        List<AppointmentSlot> ofTheDay = slotsOf(hospital).stream()
            .filter(slot -> slot.getSlotDate().equals(closedDay)).toList();
        assertThat(ofTheDay).hasSize(2);
        ofTheDay.forEach(slot -> {
            slot.setStatus(SlotStatus.BLOCKED);
            slot.setBlockedReason("Jour férié");
        });
        slotRepository.saveAllAndFlush(ofTheDay);

        // The next nights, the horizon covers the closed day again each time.
        scheduler.pass();
        SlotGenerationScheduler.Summary third = scheduler.pass();

        assertThat(third.slotsCreated()).isZero();
        assertThat(third.slotsReopened()).isZero();
        assertThat(slotsOf(hospital)).hasSize(SLOTS_PER_HOSPITAL)
            .filteredOn(slot -> slot.getSlotDate().equals(closedDay))
            .hasSize(2)
            .allSatisfy(slot -> {
                assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
                assertThat(slot.getBlockedReason()).isEqualTo("Jour férié");
            });
    }

    @Test
    @DisplayName("approved leave: no slot is generated inside it, by the job or by the button; a pending request closes nothing")
    void noSlotInsideAnApprovedLeave() {
        Hospital hospital = hospital(null);
        SessionTemplate onLeave = template(hospital);
        SessionTemplate pendingOnly = template(hospital);
        // The second Monday of the window, whole days.
        leave(onLeave.getStaff(), TODAY.plusDays(5), TODAY.plusDays(9), null, null, StaffLeaveStatus.APPROVED);
        leave(pendingOnly.getStaff(), TODAY.plusDays(5), TODAY.plusDays(9), null, null, StaffLeaveStatus.PENDING);

        SlotGenerationScheduler.Summary summary = scheduler.pass();

        assertThat(summary.slotsCreated()).isEqualTo(2 + SLOTS_PER_HOSPITAL);
        assertThat(slotsOf(hospital)).filteredOn(slot -> slot.getStaff().getId().equals(onLeave.getStaff().getId()))
            .extracting(AppointmentSlot::getSlotDate).containsOnly(TODAY).hasSize(2);
        assertThat(slotsOf(hospital)).filteredOn(slot -> slot.getStaff().getId().equals(pendingOnly.getStaff().getId()))
            .hasSize(SLOTS_PER_HOSPITAL);

        // The « Générer » button is the same generation.
        org.mockito.Mockito.when(roleValidator.requireActiveHospitalId()).thenReturn(hospital.getId());
        SlotGenerationResultDTO manual = service.generate(TODAY, TODAY.plusDays(7));
        assertThat(manual.getSlotsCreated()).isZero();
        assertThat(manual.getWithheldForLeave()).isEqualTo(2);
    }

    @Test
    @DisplayName("approved leave over part of a day withholds only the slots its hours touch")
    void aPartDayLeaveWithholdsOnlyItsHours() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        leave(template.getStaff(), TODAY.plusDays(7), TODAY.plusDays(7), LocalTime.of(9, 30), LocalTime.of(12, 0),
            StaffLeaveStatus.APPROVED);

        scheduler.pass();

        assertThat(slotsOf(hospital)).filteredOn(slot -> slot.getSlotDate().equals(TODAY.plusDays(7)))
            .extracting(slot -> slot.getStartAt().toLocalTime()).containsExactly(LocalTime.of(9, 0));
    }

    @Test
    @DisplayName("a leave approved after the slots were published closes the free ones; they reopen once it is cancelled")
    void slotsAlreadyPublishedAreClosedThenReopened() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        scheduler.pass();
        LocalDate leaveDay = TODAY.plusDays(7);
        List<AppointmentSlot> ofTheDay = slotsOf(hospital).stream()
            .filter(slot -> slot.getSlotDate().equals(leaveDay)).toList();
        // One of the two is closed by hand before the leave: it must stay so through all of it.
        AppointmentSlot byHand = ofTheDay.get(0);
        byHand.setStatus(SlotStatus.BLOCKED);
        byHand.setBlockedReason("Réunion");
        slotRepository.saveAndFlush(byHand);
        StaffLeaveRequest leave = leave(template.getStaff(), leaveDay, leaveDay, null, null, StaffLeaveStatus.APPROVED);

        // At the approval itself, without waiting for the night.
        assertThat(service.closeForApprovedLeave(template.getStaff().getId(), hospital.getId())).isEqualTo(1);
        AppointmentSlot closed = slotRepository.findById(ofTheDay.get(1).getId()).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(closed.getBlockedReason()).isEqualTo(ApprovedLeave.BLOCKED_REASON);
        assertThat(slotsOf(hospital)).filteredOn(slot -> slot.getSlotDate().equals(TODAY))
            .allSatisfy(slot -> assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN));

        // The night after: nothing reopened while the leave stands.
        assertThat(scheduler.pass().slotsReopened()).isZero();

        leave.setStatus(StaffLeaveStatus.CANCELLED);
        leaveRepository.saveAndFlush(leave);
        assertThat(scheduler.pass().slotsReopened()).isEqualTo(1);
        assertThat(slotRepository.findById(closed.getId()).orElseThrow().getStatus()).isEqualTo(SlotStatus.OPEN);
        AppointmentSlot stillByHand = slotRepository.findById(byHand.getId()).orElseThrow();
        assertThat(stillByHand.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        assertThat(stillByHand.getBlockedReason()).isEqualTo("Réunion");
    }

    @Test
    @DisplayName("a free slot found inside an approved leave is closed by the night's run")
    void theNightClosesAFreeSlotInsideALeave() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        scheduler.pass();
        leave(template.getStaff(), TODAY.plusDays(7), TODAY.plusDays(7), null, null, StaffLeaveStatus.APPROVED);

        scheduler.pass();

        assertThat(slotsOf(hospital)).filteredOn(slot -> slot.getSlotDate().equals(TODAY.plusDays(7))).hasSize(2)
            .allSatisfy(slot -> {
                assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
                assertThat(slot.getBlockedReason()).isEqualTo(ApprovedLeave.BLOCKED_REASON);
            });
    }

    @Test
    @DisplayName("review of #1864: a slot is never added over time the practitioner already has, closed by hand or not")
    void aFinerTemplateNeverCutsIntoAnExistingSlot() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        scheduler.pass();
        AppointmentSlot closed = slotsOf(hospital).get(0);
        closed.setStatus(SlotStatus.BLOCKED);
        closed.setBlockedReason("Réunion");
        slotRepository.saveAndFlush(closed);
        // 30-minute slots become 15-minute ones: 09:15 and 09:45 would start inside the existing half hours.
        template.setSlotMinutes(15);
        templateRepository.saveAndFlush(template);

        SlotGenerationScheduler.Summary second = scheduler.pass();

        assertThat(second.slotsCreated()).isZero();
        assertThat(slotsOf(hospital)).hasSize(SLOTS_PER_HOSPITAL)
            .allSatisfy(slot -> assertThat(slot.getEndAt()).isEqualTo(slot.getStartAt().plusMinutes(30)));
    }

    @Test
    @DisplayName("review of #1864: a session that ends late in the evening ends, and makes no slot past its end")
    @org.junit.jupiter.api.Timeout(120)
    void aLateSessionTerminates() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        template.setStartTime(LocalTime.of(23, 0));
        template.setEndTime(LocalTime.of(23, 30));
        templateRepository.saveAndFlush(template);

        scheduler.pass();

        assertThat(slotsOf(hospital)).hasSize(2)
            .allSatisfy(slot -> assertThat(slot.getStartAt().toLocalTime()).isEqualTo(LocalTime.of(23, 0)));
    }

    @Test
    @DisplayName("a practitioner switched off gets no slot, while a colleague of the same hospital does")
    void aDeactivatedPractitionerGetsNoSlot() {
        Hospital hospital = hospital(null);
        SessionTemplate gone = template(hospital);
        gone.getStaff().setActive(false);
        staffRepository.saveAndFlush(gone.getStaff());
        SessionTemplate serving = template(hospital);

        scheduler.pass();

        assertThat(slotsOf(hospital)).hasSize(SLOTS_PER_HOSPITAL)
            .allSatisfy(slot -> assertThat(slot.getStaff().getId()).isEqualTo(serving.getStaff().getId()));
    }

    @Test
    @DisplayName("a department has something for a patient to book only with a slot of a type booked online, outside approved leave")
    void theDepartmentsAPatientCanBookIn() {
        Hospital hospital = hospital(null);
        SessionTemplate template = template(hospital);
        scheduler.pass();
        AppointmentSlotPolicy policy = new AppointmentSlotPolicy(slotRepository, templateRepository, CLOCK);
        policy.setLeaveRepository(leaveRepository);
        java.util.UUID department = template.getDepartment().getId();
        LocalDateTime now = LocalDateTime.now(CLOCK);
        // Slots of no visit type: bookable, as before.
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).containsExactly(department);

        com.example.hms.model.scheduling.VisitType deskOnly = com.example.hms.model.scheduling.VisitType.builder()
            .hospital(hospital).code("TRI" + nextId()).name("Triage").durationMinutes(30).patientBookable(false).build();
        entityManager.persist(deskOnly);
        List<AppointmentSlot> slots = slotsOf(hospital);
        slots.forEach(slot -> slot.setVisitType(deskOnly));
        slotRepository.saveAllAndFlush(slots);
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).isEmpty();
        assertThat(policy.openOn(hospital.getId(), department, null, TODAY, now)).isEmpty();
        // The search the desk and the waitlist share still finds every one of them.
        assertThat(slotRepository.searchOpen(hospital.getId(), null, null, null, TODAY, TODAY.plusDays(7), now, now,
            org.springframework.data.domain.Pageable.unpaged())).hasSize(SLOTS_PER_HOSPITAL);

        // Switched on, they are the patient's again.
        deskOnly.setPatientBookable(true);
        entityManager.flush();
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).containsExactly(department);
        assertThat(policy.openOn(hospital.getId(), department, null, TODAY, now)).hasSize(2);

        // A request still pending closes nothing; approved over today only, next week's slots remain.
        StaffLeaveRequest leave = leave(template.getStaff(), TODAY, TODAY, null, null, StaffLeaveStatus.PENDING);
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).containsExactly(department);
        leave.setStatus(StaffLeaveStatus.APPROVED);
        leaveRepository.saveAndFlush(leave);
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).containsExactly(department);
        assertThat(policy.openOn(hospital.getId(), department, null, TODAY, now)).isEmpty();
        // Approved over every slot there is: nothing to book in the department.
        leave.setEndDate(TODAY.plusDays(7));
        leaveRepository.saveAndFlush(leave);
        assertThat(policy.departmentsWithOpenSlots(hospital.getId(), now)).isEmpty();
    }

    /**
     * Review of #1870: the lists of leaves read those that touch the window, so a long leave under way (begun
     * before the window) stays listed and can be ended early; the row lock a decision takes reads the same row.
     */
    @Test
    @DisplayName("a leave begun before the listed window and still under way is listed")
    void aLeaveUnderWayIsListedThoughItBeganBeforeTheWindow() {
        Hospital hospital = hospital(null);
        Staff staff = template(hospital).getStaff();
        StaffLeaveRequest underWay = leave(staff, TODAY.minusDays(40), TODAY.plusDays(50), null, null,
            StaffLeaveStatus.APPROVED);
        StaffLeaveRequest over = leave(template(hospital).getStaff(), TODAY.minusDays(60), TODAY.minusDays(32),
            null, null, StaffLeaveStatus.APPROVED);
        StaffLeaveRequest later = leave(template(hospital).getStaff(), TODAY.plusDays(400), TODAY.plusDays(401),
            null, null, StaffLeaveStatus.PENDING);
        LocalDate from = TODAY.minusDays(31);
        LocalDate to = TODAY.plusDays(366);

        assertThat(leaveRepository.findTouchingAtHospital(hospital.getId(), from, to))
            .extracting(StaffLeaveRequest::getId).containsExactly(underWay.getId())
            .doesNotContain(over.getId(), later.getId());
        assertThat(leaveRepository.findTouchingOfStaff(staff.getId(), from, to))
            .extracting(StaffLeaveRequest::getId).containsExactly(underWay.getId());
        assertThat(leaveRepository.findTouchingAnywhere(from, to))
            .extracting(StaffLeaveRequest::getId).contains(underWay.getId())
            .doesNotContain(over.getId(), later.getId());
        assertThat(leaveRepository.findTouchingInDepartment(java.util.UUID.randomUUID(), from, to)).isEmpty();
        assertThat(leaveRepository.findLockedById(underWay.getId())).get()
            .extracting(StaffLeaveRequest::getId).isEqualTo(underWay.getId());
    }

    private List<AppointmentSlot> slotsOf(Hospital hospital) {
        slotRepository.flush();
        return slotRepository.findAll().stream()
            .filter(slot -> slot.getHospital().getId().equals(hospital.getId()))
            .sorted(java.util.Comparator.comparing(AppointmentSlot::getStartAt))
            .toList();
    }

    private Hospital hospital(Organization organization) {
        return hospitalRepository.save(Hospital.builder().name("Clinique " + nextId()).code("NSG" + nextId())
            .timeZone("UTC").organization(organization).build());
    }

    /** A Monday session, 09:00-10:00 in 30-minute slots, of a practitioner of this hospital. */
    private SessionTemplate template(Hospital hospital) {
        User owner = user();
        UserRoleHospitalAssignment ownerAssignment = assignment(owner, hospital);
        Department department = departmentRepository.save(Department.builder().hospital(hospital)
            .assignment(ownerAssignment).name("Consultation " + nextId()).code("D" + nextId()).build());
        User user = user();
        Staff staff = staffRepository.save(Staff.builder().user(user).hospital(hospital).department(department)
            .assignment(assignment(user, hospital)).jobTitle(JobTitle.DOCTOR)
            .employmentType(EmploymentType.FULL_TIME).licenseNumber("LIC-" + nextId())
            .name("Praticien " + nextId()).active(true).build());
        SessionTemplate template = SessionTemplate.builder().hospital(hospital).department(department).staff(staff)
            .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(10, 0)).slotMinutes(30)
            .effectiveFrom(TODAY.minusMonths(1)).active(true).build();
        template.setDayOfWeekEnum(DayOfWeek.MONDAY);
        return templateRepository.save(template);
    }

    private StaffLeaveRequest leave(Staff staff, LocalDate from, LocalDate to, LocalTime startTime, LocalTime endTime,
                                    StaffLeaveStatus status) {
        return leaveRepository.saveAndFlush(StaffLeaveRequest.builder().staff(staff).hospital(staff.getHospital())
            .leaveType(StaffLeaveType.values()[0]).status(status).startDate(from).endDate(to)
            .startTime(startTime).endTime(endTime).requestedBy(staff.getUser()).build());
    }

    private UserRoleHospitalAssignment assignment(User user, Hospital hospital) {
        return assignmentRepository.save(UserRoleHospitalAssignment.builder().assignmentCode("ASSIGN-" + nextId())
            .user(user).hospital(hospital).role(doctor).startDate(TODAY).assignedAt(LocalDateTime.now())
            .active(true).build());
    }

    private User user() {
        String suffix = nextId();
        return userRepository.save(User.builder().username("nsg" + suffix).passwordHash("hashed-password")
            .email("nsg" + suffix + "@nightly.test").firstName("Nightly").lastName("User" + suffix)
            .phoneNumber("+22674" + suffix).isActive(true).build());
    }

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }
}
