package com.example.hms.service;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

import com.example.hms.enums.AuditEventType;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.payload.dto.AppointmentRequestDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.scheduling.AppointmentSlotPolicy;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;

/**
 * QA D1429 on the booking itself: staff pass the overbooking rule and the reason is kept and audited; a
 * patient on POST /appointments takes a published free slot, whatever they send. The rule's own cases are
 * in {@code AppointmentSlotPolicyOverbookTest}, the real endpoint in {@code FrontDeskRoundTripIT}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AppointmentBookingSlotRuleTest {

    private static final LocalDate DAY = LocalDate.now().plusDays(30);
    private static final LocalTime TIME = LocalTime.of(9, 0);
    private static final LocalDateTime START = LocalDateTime.of(DAY, TIME);

    @Mock private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    @Mock private AppointmentRepository appointmentRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private StaffAvailabilityService staffAvailabilityService;
    @Mock private MessageSource messageSource;
    @Mock private AppointmentSlotPolicy slotPolicy;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.service.webhook.WebhookPublisher webhookPublisher;
    @Mock private com.example.hms.config.AppointmentLinkProperties appointmentLinks;

    @InjectMocks private AppointmentServiceImpl service;

    private final Hospital hospital = new Hospital();
    private final Department department = new Department();
    private final Patient patient = new Patient();
    private final Staff staff = new Staff();
    private User desk;
    private User patientUser;

    private static User user(String username, String roleCode) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setFirstName("A");
        user.setLastName("B");
        Role role = new Role();
        role.setCode(roleCode);
        UserRole link = new UserRole();
        link.setRole(role);
        user.setUserRoles(Set.of(link));
        return user;
    }

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // Review of #1732: the practitioner is read again under the staff lock; these fixtures are active.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        hospital.setId(UUID.randomUUID());
        department.setId(UUID.randomUUID());
        department.setHospital(hospital);
        patient.setId(UUID.randomUUID());
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        staff.setUser(user("dr", "ROLE_DOCTOR"));
        desk = user("desk", "ROLE_RECEPTIONIST");
        patientUser = user("self", "ROLE_PATIENT");
        patient.setUser(patientUser);

        when(userRepository.findByUsername("desk")).thenReturn(Optional.of(desk));
        when(userRepository.findByUsername("self")).thenReturn(Optional.of(patientUser));
        UserRoleHospitalAssignment deskAssignment = new UserRoleHospitalAssignment();
        Role deskRole = new Role();
        deskRole.setCode("ROLE_RECEPTIONIST");
        deskAssignment.setUser(desk);
        deskAssignment.setRole(deskRole);
        deskAssignment.setHospital(hospital);
        deskAssignment.setActive(true);
        when(assignmentRepository.findAllByUserId(desk.getId())).thenReturn(List.of(deskAssignment));
        UserRoleHospitalAssignment patientAssignment = new UserRoleHospitalAssignment();
        Role patientRole = new Role();
        patientRole.setCode("ROLE_PATIENT");
        patientAssignment.setUser(patientUser);
        patientAssignment.setRole(patientRole);
        patientAssignment.setHospital(hospital);
        patientAssignment.setActive(true);
        when(assignmentRepository.findAllByUserId(patientUser.getId())).thenReturn(List.of(patientAssignment));
        when(assignmentRepository.findActiveStaffAssignment(any(), any()))
            .thenReturn(Optional.of(new UserRoleHospitalAssignment()));
        when(patientRepository.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        when(patientRepository.existsByIdAndUserId(patient.getId(), patientUser.getId())).thenReturn(true);
        when(hospitalRepository.findClinicalById(hospital.getId())).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(department.getId())).thenReturn(Optional.of(department));
        when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(true);
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(any(), any())).thenReturn(List.of());
        when(slotPolicy.endFor(any(), any(), any())).thenReturn(TIME.plusMinutes(30));
        lenient().when(appointmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        // Every request acts somewhere; the tests about another scope say so themselves.
        actingAs(false, hospital.getId());
    }

    private AppointmentRequestDTO request(String overbookReason) {
        AppointmentRequestDTO request = new AppointmentRequestDTO();
        request.setPatientId(patient.getId());
        request.setStaffId(staff.getId());
        request.setHospitalId(hospital.getId());
        request.setDepartmentId(department.getId());
        request.setAppointmentDate(DAY);
        request.setStartTime(TIME);
        request.setOverbookReason(overbookReason);
        return request;
    }

    @Test
    void retryReturnsTheOriginalSummaryWithoutBookingOrNotifyingAgain() {
        AppointmentRequestDTO request = request(null);
        request.setBookingRequestId(UUID.randomUUID());
        var identity = com.example.hms.service.support.AppointmentBookingIdentity.staff(
            desk.getId(), patient.getId(), hospital.getId(), request);
        Appointment existing = new Appointment();
        existing.setId(UUID.randomUUID());
        existing.setPatient(patient);
        existing.setStaff(staff);
        existing.setHospital(hospital);
        existing.setDepartment(department);
        existing.setStatus(com.example.hms.enums.AppointmentStatus.SCHEDULED);
        identity.stamp(existing);
        when(appointmentRepository.findAllByBookingRequestKey(identity.key())).thenReturn(List.of(existing));

        var result = service.createAppointment(request, Locale.FRENCH, "desk");

        assertThat(result.getId()).isEqualTo(existing.getId());
        verify(appointmentRepository, never()).save(any());
        verify(webhookPublisher, never()).publish(any(), any(), any(), any());
        verify(slotPolicy, never()).requireNoLiveHold(any(), any(), any());
        verify(patientRegistrationGuard).requireRegisteredAt(patient.getId(), hospital.getId());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void changedPayloadOrTransferredPatientIsRefusedBeforeLocksAndSideEffects(boolean transferred) {
        AppointmentRequestDTO request = request(null);
        request.setBookingRequestId(UUID.randomUUID());
        var identity = com.example.hms.service.support.AppointmentBookingIdentity.staff(
            desk.getId(), patient.getId(), hospital.getId(), request);
        Appointment existing = new Appointment();
        existing.setPatient(patient);
        existing.setHospital(hospital);
        existing.setStatus(com.example.hms.enums.AppointmentStatus.SCHEDULED);
        identity.stamp(existing);
        when(appointmentRepository.findAllByBookingRequestKey(identity.key())).thenReturn(List.of(existing));
        if (transferred) {
            Patient other = new Patient();
            other.setId(UUID.randomUUID());
            existing.setPatient(other);
        } else {
            request.setNotes("A changed booking payload");
        }
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class);
        verify(staffRepository, never()).findLockedById(any());
        verify(appointmentRepository, never()).save(any());
        verify(webhookPublisher, never()).publish(any(), any(), any(), any());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void registrationAuthorizationRunsBeforeAnyReplayLookup() {
        AppointmentRequestDTO request = request(null);
        doThrow(new com.example.hms.exception.ResourceNotFoundException("patient.notFound", patient.getId()))
            .when(patientRegistrationGuard).requireRegisteredAt(patient.getId(), hospital.getId());
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "desk"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(appointmentRepository, never()).findAllByBookingRequestKey(any());
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void inactiveDepartmentDoesNotTakeNewBookings() {
        department.setActive(false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                service.createAppointment(request("Test"), Locale.FRENCH, "desk"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("appointment.department.inactive");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("staff off the slots: the reason the rule returns is kept on the visit, and audited without its text")
    void theDesksReasonIsKeptAndAudited() {
        when(slotPolicy.overbookReasonOffSlot(staff.getId(), START, hospital.getId(), "Urgence signalée"))
            .thenReturn("Urgence signalée");

        service.createAppointment(request("Urgence signalée"), Locale.FRENCH, "desk");

        verify(appointmentRepository).save(argThat(a -> "Urgence signalée".equals(a.getOverbookReason())));
        verify(auditEventLogService).logEvent(argThat(event -> event.getEventType() == AuditEventType.APPOINTMENT_CREATED
            && !event.getEventDescription().contains("Urgence")));
        verify(slotPolicy, never()).requirePublishedFreeSlot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("review of #1759: a super-admin books at the hospital selected, or in global view; never at another")
    void aSuperAdminBooksWhereTheyAct() {
        User root = user("root", "ROLE_SUPER_ADMIN");
        when(userRepository.findByUsername("root")).thenReturn(Optional.of(root));
        AppointmentRequestDTO request = request(null);

        actingAs(true, UUID.randomUUID());
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "root"))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(appointmentRepository, never()).save(any());

        com.example.hms.security.context.HospitalContextHolder.clear();
        com.example.hms.security.tenant.ActingScopeTestSupport.globalSuperAdmin(root.getId());
        service.createAppointment(request, Locale.FRENCH, "root");
        actingAs(true, hospital.getId());
        service.createAppointment(request, Locale.FRENCH, "root");
        verify(appointmentRepository, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    @DisplayName("staff with no reason off the slots: the rule's refusal stands and nothing is booked")
    void theRefusalBooksNothing() {
        when(slotPolicy.overbookReasonOffSlot(staff.getId(), START, hospital.getId(), null))
            .thenThrow(new FieldBusinessException(AppointmentSlotPolicy.OVERBOOK_REASON_FIELD, "appointment.overbook.reasonRequired"));

        AppointmentRequestDTO request = request(null);
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class);

        verify(appointmentRepository, never()).save(any());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("staff on a free slot: no reason kept, no overbooking on the audit trail")
    void aSlotIsNoOverbooking() {
        when(slotPolicy.overbookReasonOffSlot(any(), any(), any(), any())).thenReturn(null);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.createAppointment(request(null), Locale.FRENCH, "desk");
            verify(auditEventLogService, never()).logEvent(any());
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(appointmentRepository).save(argThat(a -> a.getOverbookReason() == null));
        verify(auditEventLogService).logEvent(argThat(event -> event.getEventType() == AuditEventType.APPOINTMENT_CREATED
            && hospital.getId().equals(event.getHospitalId())
            && event.getStatus() == com.example.hms.enums.AuditStatus.SUCCESS
            && !event.getEventDescription().contains("overbooked")));
    }

    @Test
    @DisplayName("review of #1739: a practitioner moved to another hospital while the booking waited for the lock is refused")
    void aPractitionerMovedUnderTheLockIsNotBooked() {
        org.mockito.Mockito.lenient().when(slotPolicy.overbookReasonOffSlot(any(), any(), any(), any())).thenReturn(null);
        when(staffRepository.belongsToHospitalNow(staff.getId(), hospital.getId())).thenReturn(false);

        assertThatThrownBy(() -> service.createAppointment(request(null), Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).belongsToHospitalNow(staff.getId(), hospital.getId());
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("a patient on POST /appointments is refused off the slots, and sending a reason changes nothing")
    void aPatientIsRefusedOffTheSlots() {
        when(slotPolicy.requirePublishedFreeSlot(staff.getId(), START, hospital.getId(), null))
            .thenThrow(new FieldBusinessException("startTime", "portal.booking.notAPublishedSlot"));

        AppointmentRequestDTO request = request("Je veux ce créneau");
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "self"))
            .isInstanceOf(FieldBusinessException.class);

        verify(appointmentRepository, never()).save(any());
        verify(slotPolicy, never()).overbookReasonOffSlot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("review of #1868: a patient on POST /appointments is never told of a clinician's leave")
    void aPatientIsNotToldOfALeave() {
        // What a time inside a leave answers: the clinician does not work then, as for a day off.
        when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(false);

        AppointmentRequestDTO request = request(null);
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "self"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "appointment.staff.unavailable.schedule");

        verify(slotPolicy, never()).requireNotOnApprovedLeave(any(), any(), any(), any(), any());
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("a patient cannot take a slot with a dead visit: whatever status is sent, the visit is live")
    void aPatientsVisitIsLive() {
        when(slotPolicy.requirePublishedFreeSlot(staff.getId(), START, hospital.getId(), null))
            .thenReturn(new AppointmentSlot());
        AppointmentRequestDTO request = request(null);
        request.setStatus(com.example.hms.enums.AppointmentStatus.CANCELLED);
        request.setStatusReason("x");

        service.createAppointment(request, Locale.FRENCH, "self");

        verify(appointmentRepository).save(argThat(
            a -> a.getStatus() == com.example.hms.enums.AppointmentStatus.SCHEDULED));
    }

    @Test
    @DisplayName("a patient cannot take a slot already past, as on the portal")
    void aPatientCannotBookThePast() {
        LocalDate past = LocalDate.now().minusDays(2);
        when(slotPolicy.requirePublishedFreeSlot(any(), any(), any(), any())).thenReturn(new AppointmentSlot());
        AppointmentRequestDTO request = request(null);
        request.setAppointmentDate(past);

        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "self"))
            .isInstanceOf(FieldBusinessException.class);

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("a patient on POST /appointments takes the published slot, and no reason is kept")
    void aPatientTakesTheSlot() {
        AppointmentSlot slot = new AppointmentSlot();
        when(slotPolicy.requirePublishedFreeSlot(staff.getId(), START, hospital.getId(), null)).thenReturn(slot);

        service.createAppointment(request("Je veux ce créneau"), Locale.FRENCH, "self");

        verify(slotPolicy).takeSlot(eq(slot), any(Appointment.class));
        verify(appointmentRepository).save(argThat(a -> a.getOverbookReason() == null));
    }

    @Test
    @DisplayName("QA D1473: an overbook reason does not book a time already gone")
    void aTimeAlreadyGoneIsRefusedOnStartTime() {
        AppointmentRequestDTO gone = request("Urgence");
        gone.setAppointmentDate(LocalDate.now(java.time.ZoneId.systemDefault()).minusDays(1));

        assertThatThrownBy(() -> service.createAppointment(gone, Locale.FRENCH, "desk"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("startTime");
                assertThat(refused.getMessageKey()).isEqualTo("portal.booking.pastTime");
            });
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D1476: a deactivated registration is not booked")
    void aDeactivatedRegistrationIsNotBooked() {
        doThrow(new FieldBusinessException("patientId", "patient.registration.inactive"))
            .when(patientRegistrationGuard).refuseDeactivatedRegistration(patient.getId(), hospital.getId());

        AppointmentRequestDTO request = request(null);
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class);
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D1474: the booking's own reason for a taken or past time, asked while typing; a free time has none")
    void theDeskIsToldAtOnce() {
        when(messageSource.getMessage(eq("appointment.staff.unavailable"), any(), any()))
            .thenReturn("TAKEN");
        when(messageSource.getMessage(eq("portal.booking.pastTime"), any(), any()))
            .thenReturn("PAST");

        assertThat(
            service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "desk")).isNull();

        LocalDate yesterday = LocalDate.now(java.time.ZoneId.systemDefault()).minusDays(1);
        assertThat(
            service.bookingTimeRefusal(staff.getId(), yesterday, TIME, null, Locale.FRENCH, "desk")).isEqualTo("PAST");

        com.example.hms.model.Appointment held = new com.example.hms.model.Appointment();
        held.setId(UUID.randomUUID());
        held.setStatus(com.example.hms.enums.AppointmentStatus.SCHEDULED);
        held.setAppointmentDate(DAY);
        held.setStartTime(TIME);
        held.setEndTime(TIME.plusMinutes(30));
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(staff.getId(), DAY)).thenReturn(List.of(held));
        assertThat(
            service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "desk")).isEqualTo("TAKEN");
        // The visit being moved never conflicts with itself.
        assertThat(
            service.bookingTimeRefusal(staff.getId(), DAY, TIME, held.getId(), Locale.FRENCH, "desk")).isNull();
    }

    @Test
    @DisplayName("QA D1474 review: a clinician of another hospital answers as unknown, not as refused")
    void anotherHospitalsClinicianIsUnknown() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        staff.setHospital(other);

        assertThatThrownBy(() -> service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "desk"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("QA D1473 review: a visit under way given to another clinician keeps its time, and is not told it is past")
    void aReassignmentKeepingTheTimeIsNotPast() {
        LocalDate yesterday = LocalDate.now(java.time.ZoneId.systemDefault()).minusDays(1);
        com.example.hms.model.Appointment kept = new com.example.hms.model.Appointment();
        kept.setId(UUID.randomUUID());
        kept.setAppointmentDate(yesterday);
        kept.setStartTime(TIME);
        when(appointmentRepository.findById(kept.getId())).thenReturn(Optional.of(kept));

        assertThat(service.bookingTimeRefusal(staff.getId(), yesterday, TIME, kept.getId(), Locale.FRENCH, "desk")).isNull();
    }

    @Test
    @DisplayName("R115-P3-06: the time check tells the desk a slot was closed by hand, and why")
    void theDeskIsToldASlotWasClosed() {
        when(slotPolicy.closedSlotNotice(staff.getId(), START, hospital.getId())).thenReturn(Optional.of(
            new AppointmentSlotPolicy.ClosedSlotNotice("appointment.overbook.slotClosed", "Department meeting")));
        when(messageSource.getMessage(eq("appointment.overbook.slotClosed"),
            org.mockito.AdditionalMatchers.aryEq(new Object[] {"Department meeting"}), eq(Locale.FRENCH)))
            .thenReturn("CLOSED: Department meeting");
        actingAs(false, hospital.getId());

        assertThat(service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "desk"))
            .isEqualTo("CLOSED: Department meeting");
    }

    @org.junit.jupiter.api.AfterEach
    void clearTheScope() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    /** The scope of a request: a super-admin who selected {@code selected}, or staff acting at it. */
    private static void actingAs(boolean superAdmin, UUID selected) {
        com.example.hms.security.context.HospitalContextHolder.clear();
        com.example.hms.security.context.HospitalContextHolder.setContext(com.example.hms.security.context
            .HospitalContext.builder().principalUserId(UUID.randomUUID()).superAdmin(superAdmin).build()
            .actingAt(selected));
    }

    @Test
    @DisplayName("review of #1752: a super-admin who selected another hospital is not told a slot was closed, nor why")
    void aSuperAdminPinnedElsewhereIsNotToldWhy() {
        User root = user("root", "ROLE_SUPER_ADMIN");
        when(userRepository.findByUsername("root")).thenReturn(Optional.of(root));
        when(slotPolicy.closedSlotNotice(staff.getId(), START, hospital.getId())).thenReturn(Optional.of(
            new AppointmentSlotPolicy.ClosedSlotNotice("appointment.overbook.slotClosed", "Department meeting")));
        when(messageSource.getMessage(eq("appointment.overbook.slotClosed"),
            org.mockito.AdditionalMatchers.aryEq(new Object[] {"Department meeting"}), eq(Locale.FRENCH)))
            .thenReturn("CLOSED: Department meeting");

        actingAs(true, UUID.randomUUID());
        // Follow-up to #1752: the time check as a whole, so its clinician answers as an unknown one.
        assertThatThrownBy(() -> service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "root"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(slotPolicy, never()).closedSlotNotice(any(), any(), any());

        // Having selected the clinician's hospital, the same super-admin reads what its desk reads.
        actingAs(true, hospital.getId());
        assertThat(service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "root"))
            .isEqualTo("CLOSED: Department meeting");
    }

    /** A time the clinician is not scheduled at, so the check has a reason to give; {@code root} signed up. */
    private void aRefusedTime() {
        User root = user("root", "ROLE_SUPER_ADMIN");
        when(userRepository.findByUsername("root")).thenReturn(Optional.of(root));
        when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(false);
        when(messageSource.getMessage(eq("appointment.staff.unavailable.schedule"), any(), any()))
            .thenReturn("OFF DUTY");
    }

    private void assertClinicianUnknownTo(String username) {
        assertThatThrownBy(() ->
            service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, username))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, username))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("follow-up to #1752: a super-admin who selected another hospital is not told why a time is refused")
    void theTimeCheckFollowsTheHospitalASuperAdminSelected() {
        aRefusedTime();

        actingAs(true, UUID.randomUUID());
        assertClinicianUnknownTo("root");

        actingAs(true, hospital.getId());
        assertThat(service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "root"))
            .isEqualTo("OFF DUTY");
    }

    @Test
    @DisplayName("follow-up to #1752: a super-admin in global view acts at no hospital, so has no time check")
    void theTimeCheckHasNoGlobalView() {
        aRefusedTime();

        com.example.hms.security.context.HospitalContextHolder.clear();
        com.example.hms.security.tenant.ActingScopeTestSupport.globalSuperAdmin(UUID.randomUUID());
        assertClinicianUnknownTo("root");
    }

    @Test
    @DisplayName("follow-up to #1752: a desk of two hospitals is told of the one it acts at only")
    void theTimeCheckFollowsTheHospitalADeskOfTwoActsAt() {
        aRefusedTime();
        Hospital second = new Hospital();
        second.setId(UUID.randomUUID());
        UserRoleHospitalAssignment here = assignmentRepository.findAllByUserId(desk.getId()).get(0);
        UserRoleHospitalAssignment there = new UserRoleHospitalAssignment();
        there.setUser(desk);
        there.setRole(here.getRole());
        there.setHospital(second);
        there.setActive(true);
        when(assignmentRepository.findAllByUserId(desk.getId())).thenReturn(List.of(here, there));

        actingAs(false, second.getId());
        assertClinicianUnknownTo("desk");

        actingAs(false, hospital.getId());
        assertThat(service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "desk"))
            .isEqualTo("OFF DUTY");
    }

    @Test
    @DisplayName("R115-P3-06: a time whose slot is not closed has no notice")
    void noNoticeForAnOrdinaryTime() {
        when(slotPolicy.closedSlotNotice(staff.getId(), START, hospital.getId())).thenReturn(Optional.empty());
        actingAs(false, hospital.getId());

        assertThat(service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "desk")).isNull();
    }

    @Test
    @DisplayName("R115-P3-06: a caller of another hospital is not told a slot was closed, nor why")
    void anotherHospitalsCallerIsNotToldWhy() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        staff.setHospital(other);

        assertThatThrownBy(() -> service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "desk"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(slotPolicy, never()).closedSlotNotice(any(), any(), any());
    }

    @Test
    @DisplayName("R115-P3-06: a deactivated practitioner stays refused, with or without an overbooking reason")
    void aDeactivatedPractitionerStaysRefused() {
        staff.setActive(false);

        assertThatThrownBy(() -> service.createAppointment(request("Urgence signalée"), Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        verify(slotPolicy, never()).overbookReasonOffSlot(any(), any(), any(), any());
        verify(appointmentRepository, never()).save(any());
        // Nothing to overbook: the time check refuses outright and gives no closed-slot notice.
        assertThat(service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "desk")).isNull();
        verify(slotPolicy, never()).closedSlotNotice(any(), any(), any());
    }

    @Test
    @DisplayName("approved leave: the desk is refused inside it, and an overbooking reason changes nothing")
    void theDeskDoesNotOverbookIntoAnApprovedLeave() {
        doThrow(new FieldBusinessException("appointmentDate",
                AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY, "Dr Leave"))
            .when(slotPolicy).requireNotOnApprovedLeave(eq(staff), eq(hospital.getId()), eq(START),
                eq(START.plusMinutes(30)), any());

        AppointmentRequestDTO request = request("Urgence signalée");
        assertThatThrownBy(() -> service.createAppointment(request, Locale.FRENCH, "desk"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY);

        verify(slotPolicy, never()).overbookReasonOffSlot(any(), any(), any(), any());
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    @DisplayName("approved leave: the time check says so while the desk types, and offers nothing to overbook")
    void theTimeCheckNamesTheLeave() {
        when(slotPolicy.onApprovedLeave(staff.getId(), hospital.getId(), START, START.plusMinutes(30)))
            .thenReturn(true);
        when(messageSource.getMessage(eq(AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY), any(), eq(Locale.FRENCH)))
            .thenReturn("ON LEAVE");

        assertThat(service.bookingTimeRefusal(staff.getId(), DAY, TIME, null, Locale.FRENCH, "desk"))
            .isEqualTo("ON LEAVE");
        assertThat(service.closedSlotNotice(staff.getId(), DAY, TIME, Locale.FRENCH, "desk")).isNull();
        verify(slotPolicy, never()).closedSlotNotice(any(), any(), any());
    }

    @Test
    @DisplayName("approved leave: a visit already booked inside it, left where it is, is not flagged by the time check")
    void aVisitAlreadyInsideTheLeaveIsNotFlagged() {
        com.example.hms.model.Appointment kept = new com.example.hms.model.Appointment();
        kept.setId(UUID.randomUUID());
        kept.setHospital(hospital);
        kept.setStaff(staff);
        kept.setAppointmentDate(DAY);
        kept.setStartTime(TIME);
        when(appointmentRepository.findById(kept.getId())).thenReturn(Optional.of(kept));
        lenient().when(slotPolicy.onApprovedLeave(any(), any(), any(), any())).thenReturn(true);
        lenient().when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(false);

        assertThat(service.bookingTimeRefusal(staff.getId(), DAY, TIME, kept.getId(), Locale.FRENCH, "desk"))
            .isNull();
    }
}
