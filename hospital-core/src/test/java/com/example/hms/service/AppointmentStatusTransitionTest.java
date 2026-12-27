package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.UserRoleId;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AppointmentStatusTransitionTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock private AppointmentRepository appointmentRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AppointmentMapper appointmentMapper;
    @Mock private MessageSource messageSource;
    @Mock private UserRepository userRepository;
    @Mock private StaffAvailabilityService staffAvailabilityService;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private EmailService emailService;
    @Mock private com.example.hms.service.scheduling.SlotInventoryService slotInventoryService;
    @Mock private com.example.hms.service.webhook.WebhookPublisher webhookPublisher;
    @Mock private com.example.hms.config.AppointmentLinkProperties appointmentLinks;
    @Mock private com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;
    @Mock private com.example.hms.repository.EncounterRepository encounterRepository;

    /** QA D1060: the slot rules, stubbed to their 30-minute fallback (SlotPolicyStubs). */
    @org.mockito.Mock
    private com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;

    @InjectMocks
    private AppointmentServiceImpl appointmentService;

    private User user;
    private Hospital hospital;
    private Appointment appointment;
    private UUID appointmentId;

    private MessageSource previousTestMessageSource;
    private org.springframework.context.i18n.LocaleContext previousTestLocale;

    @org.junit.jupiter.api.AfterEach
    void restoreMessageContext() {
        com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        com.example.hms.utility.MessageUtil.setMessageSource(previousTestMessageSource);
        org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previousTestLocale);
    }

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        previousTestMessageSource = (MessageSource) ReflectionTestUtils.getField(com.example.hms.utility.MessageUtil.class, "messageSource");
        previousTestLocale = org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        // These transition tests exercise the documented absent-label fallback.
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        com.example.hms.testsupport.SlotPolicyStubs.defaultLength(slotPolicy);
        // QA r111 P3-01 (review of #1732, round 14): a moved visit's practitioner is read again under the lock;
        // the fixture's practitioner is active.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(any())).thenReturn(true);
        ReflectionTestUtils.setField(appointmentService, "frontendBaseUrl", "http://localhost");

        UUID hospitalId = UUID.randomUUID();
        appointmentId = UUID.randomUUID();

        // Super-admin in global view, so requireHospitalScope() is always satisfied
        UUID roleId = UUID.randomUUID();
        Role superAdminRole = Role.builder().name("ROLE_SUPER_ADMIN").code("ROLE_SUPER_ADMIN").build();
        superAdminRole.setId(roleId);

        user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("doctor_b");

        UserRole userRole = UserRole.builder()
            .id(new UserRoleId(user.getId(), roleId))
            .user(user)
            .role(superAdminRole)
            .build();
        user.setUserRoles(Set.of(userRole));

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Hospital B");
        hospital.setEmail("h@b.com");
        hospital.setPhoneNumber("123");

        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Jane");
        patient.setLastName("Doe");
        patient.setEmail("jane@example.com");

        User staffUser = new User();
        staffUser.setFirstName("Dr.");
        staffUser.setLastName("Smith");

        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        staff.setUser(staffUser);

        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setHospital(hospital);
        assignment.setUser(user);

        appointment = new Appointment();
        appointment.setId(appointmentId);
        appointment.setHospital(hospital);
        appointment.setPatient(patient);
        appointment.setStaff(staff);
        appointment.setAssignment(assignment);

        com.example.hms.security.tenant.ActingScopeTestSupport.globalSuperAdmin(user.getId());
        when(userRepository.findByUsername("doctor_b")).thenReturn(Optional.of(user));
        when(appointmentRepository.findById(appointmentId)).thenReturn(Optional.of(appointment));
    }

    private com.example.hms.payload.dto.AppointmentRequestDTO anEdit() {
        var edit = new com.example.hms.payload.dto.AppointmentRequestDTO();
        edit.setPatientId(UUID.randomUUID());
        edit.setStaffId(UUID.randomUUID());
        edit.setHospitalId(hospital.getId());
        edit.setAppointmentDate(java.time.LocalDate.now().plusDays(1));
        edit.setStartTime(java.time.LocalTime.of(9, 0));
        return edit;
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1759: a super-admin who selected another hospital does not edit, cancel or delete this one's visit")
    void selectedElsewhereNothingIsWritten() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        com.example.hms.security.tenant.ActingScopeTestSupport.superAdminAt(user.getId(), UUID.randomUUID());
        var edit = anEdit();

        assertThatThrownBy(() -> appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> appointmentService.confirmOrCancelAppointment(
                appointmentId, "cancel", "Patient request", java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> appointmentService.deleteAppointment(appointmentId, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
        // Refused before anything the edit names is looked up.
        verify(patientRepository, org.mockito.Mockito.never()).findById(any());
        verify(appointmentRepository, org.mockito.Mockito.never()).delete(any(Appointment.class));
        verify(appointmentRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1759: in global view a super-admin still edits, cancels and deletes a visit")
    void inGlobalViewTheWritesStand() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setAppointmentDate(java.time.LocalDate.now().plusDays(1));
        appointment.setStartTime(java.time.LocalTime.of(9, 0));
        appointment.setEndTime(java.time.LocalTime.of(9, 30));
        org.mockito.Mockito.lenient().when(appointmentRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        var edit = anEdit();

        // The edit is let in: it stops at the patient it names, who does not exist.
        assertThatThrownBy(() -> appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(patientRepository).findById(edit.getPatientId());

        appointmentService.confirmOrCancelAppointment(appointmentId, "cancel", "Patient request", java.util.Locale.ENGLISH, "doctor_b");
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        appointmentService.deleteAppointment(appointmentId, java.util.Locale.ENGLISH, "doctor_b");
        verify(appointmentRepository).delete(appointment);
    }

    @Test
    void d1488_aDeadPatientsVisitIsNotPutBackIntoPlay() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        com.example.hms.model.Patient dead = new com.example.hms.model.Patient();
        dead.setDeceasedAt(java.time.LocalDateTime.now().minusHours(1));
        appointment.setPatient(dead);

        for (String action : java.util.List.of("confirm", "in_progress")) {
            assertThatThrownBy(() ->
                appointmentService.confirmOrCancelAppointment(appointmentId, action, null, "doctor_b"))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        }
    }

    // ── Temporal guard: cannot complete a future appointment ──

    @Test
    void completeBlockedWhenAppointmentIsInTheFuture() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.notStartedYet"));

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void noShowBlockedWhenAppointmentIsInTheFuture() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "no_show", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.notStartedYet"));

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void completeAllowedWhenAppointmentStartTimeHasPassed() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        // Use yesterday's date to avoid midnight-boundary flakiness
        // (when LocalTime.now().minusMinutes(30) wraps past midnight)
        appointment.setAppointmentDate(LocalDate.now().minusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);

        appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b");

        verify(appointmentRepository).save(appointment);
        // Completion is not an outward-facing event - no webhook.
        org.mockito.Mockito.verifyNoInteractions(webhookPublisher);
    }

    // ── Invalid status transitions ──

    @Test
    void cannotCompleteFromScheduledStatus() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setAppointmentDate(LocalDate.now());
        appointment.setStartTime(LocalTime.now().minusHours(1));
        appointment.setEndTime(LocalTime.now().plusHours(1));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.SCHEDULED, AppointmentStatus.COMPLETED));

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void cannotCompleteAnAlreadyCompletedAppointment() {
        appointment.setStatus(AppointmentStatus.COMPLETED);
        appointment.setAppointmentDate(LocalDate.now().minusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.COMPLETED, AppointmentStatus.COMPLETED));

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void cannotConfirmAnAlreadyCompletedAppointment() {
        appointment.setStatus(AppointmentStatus.COMPLETED);
        appointment.setAppointmentDate(LocalDate.now().minusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.COMPLETED, AppointmentStatus.CONFIRMED));
    }

    @Test
    void cannotCancelAnAlreadyCancelledAppointment() {
        appointment.setStatus(AppointmentStatus.CANCELLED);
        appointment.setAppointmentDate(LocalDate.now());
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "cancel", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.CANCELLED, AppointmentStatus.CANCELLED));
    }

    // ── Valid transitions ──

    @Test
    void confirmFromScheduledIsAllowed() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);

        appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", null, "doctor_b");

        verify(appointmentRepository).save(appointment);
        // Confirming keeps the appointment, so its slot must stay booked.
        verify(slotInventoryService, org.mockito.Mockito.never()).releaseForAppointment(any());
    }

    @Test
    void cancelFromConfirmedIsAllowed() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);

        // QA D1126: a cancel carries its reason (the call used to send none).
        appointmentService.confirmOrCancelAppointment(appointmentId, "cancel", "  Patient called to cancel ",
            null, "doctor_b");

        verify(appointmentRepository).save(appointment);
        org.assertj.core.api.Assertions.assertThat(appointment.getStatusReason()).isEqualTo("Patient called to cancel");
        // The appointment owns its slot (P3 #22): cancelling frees the time.
        verify(slotInventoryService).releaseForAppointment(appointmentId);
        // The fulfilment-critical link to item 45's outbox: the cancel is
        // announced to subscribers, keyed by this hospital and appointment.
        verify(webhookPublisher).publish(hospital.getId(),
            com.example.hms.enums.platform.WebhookEventType.APPOINTMENT_CANCELLED,
            "Appointment", appointmentId);
    }

    @Test
    void r111_p3_01_aCancelledHandedOverVisitLeavesTheReassignList() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));
        appointment.setNeedsReassignment(true);
        appointment.setReassignmentFlaggedAt(java.time.LocalDateTime.now().minusDays(1));
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment))
            .thenReturn(AppointmentResponseDTO.builder().id(appointmentId).build());

        appointmentService.confirmOrCancelAppointment(appointmentId, "cancel", "Praticien parti", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.isNeedsReassignment()).isFalse();
        org.assertj.core.api.Assertions.assertThat(appointment.getReassignmentFlaggedAt()).isNull();
    }

    @Test
    void r111_p3_01_aConfirmedHandedOverVisitStaysOnTheReassignList() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));
        appointment.setNeedsReassignment(true);
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment))
            .thenReturn(AppointmentResponseDTO.builder().id(appointmentId).build());

        appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", null, null, "doctor_b");

        // Confirming does not give the visit a new practitioner: it still needs one.
        org.assertj.core.api.Assertions.assertThat(appointment.isNeedsReassignment()).isTrue();
    }

    @Test
    void rescheduleActionEmitsTheRescheduledWebhook() {
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);

        appointmentService.confirmOrCancelAppointment(appointmentId, "reschedule", null, "doctor_b");

        verify(webhookPublisher).publish(hospital.getId(),
            com.example.hms.enums.platform.WebhookEventType.APPOINTMENT_RESCHEDULED,
            "Appointment", appointmentId);
    }

    @Test
    void confirmEmitsNoWebhook() {
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setAppointmentDate(LocalDate.now().plusDays(1));
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));

        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);

        appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", null, "doctor_b");

        // Confirming changes nothing a subscriber tracks - no event.
        org.mockito.Mockito.verifyNoInteractions(webhookPublisher);
    }

    // ── The check-in / reschedule lifecycle holes ──

    /** Stub the save + map pair every happy-path transition needs. */
    private void stubSaveAndMap() {
        AppointmentResponseDTO dto = AppointmentResponseDTO.builder().id(appointmentId).build();
        when(appointmentRepository.save(any())).thenReturn(appointment);
        when(appointmentMapper.toAppointmentResponseDTO(appointment)).thenReturn(dto);
    }

    private void givenAppointment(AppointmentStatus status, LocalDate date) {
        appointment.setStatus(status);
        appointment.setAppointmentDate(date);
        appointment.setStartTime(LocalTime.of(9, 0));
        appointment.setEndTime(LocalTime.of(10, 0));
    }

    @Test
    void checkedInAppointmentCanBeCompleted() {
        // CHECKED_IN had NO entry in the transition map at all.
        // ReceptionServiceImpl.checkInPatient sets the status directly on the
        // entity, bypassing the map, so check-in itself worked — but
        // getOrDefault then returned an empty set and EVERY later action was
        // refused. A checked-in appointment could never be completed. It sat
        // CHECKED_IN forever while the encounter carried the visit on alone.
        givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().minusDays(1));
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b");

        verify(appointmentRepository).save(appointment);
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus())
            .isEqualTo(AppointmentStatus.COMPLETED);
    }

    /** A visit opened for the appointment at check-in, in the given status. */
    private void givenVisit(com.example.hms.enums.EncounterStatus status) {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setStatus(status);
        visit.setAppointment(appointment);
        when(encounterRepository.findByAppointmentIdIn(java.util.List.of(appointmentId)))
            .thenReturn(java.util.List.of(visit));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.EncounterStatus.class,
        names = {"ARRIVED", "TRIAGE", "WAITING_FOR_PHYSICIAN", "IN_PROGRESS", "AWAITING_RESULTS",
            "READY_FOR_DISCHARGE", "CANCELLED"}, mode = org.junit.jupiter.params.provider.EnumSource.Mode.INCLUDE)
    void qaD788_deskCannotCompleteTheAppointmentOfAVisitNotCheckedOut(com.example.hms.enums.EncounterStatus visit) {
        // QA D788: PUT /appointments/{id}/status?action=complete on a CHECKED_IN
        // appointment whose patient was never seen. The visit's check-out
        // completes the appointment; by hand, ahead of it, it is refused.
        givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().minusDays(1));
        givenVisit(visit);

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException refused = (BusinessException) ex;
                org.assertj.core.api.Assertions.assertThat(refused.getMessageKey())
                    .isEqualTo("appointment.complete.visitNotCompleted");
                org.assertj.core.api.Assertions.assertThat(refused.getArgs()).containsExactly(visit.name());
            });

        verify(appointmentRepository, never()).save(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
    }

    @Test
    void qaD788_theEditFormCannotCompleteTheAppointmentOfAnOpenVisitEither() {
        // PUT /appointments/{id} with status COMPLETED: the same refusal.
        givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().minusDays(1));
        givenVisit(com.example.hms.enums.EncounterStatus.WAITING_FOR_PHYSICIAN);
        com.example.hms.payload.dto.AppointmentRequestDTO edit = new com.example.hms.payload.dto.AppointmentRequestDTO();
        edit.setPatientId(UUID.randomUUID());
        edit.setStaffId(UUID.randomUUID());
        edit.setHospitalId(hospital.getId());
        edit.setAppointmentDate(appointment.getAppointmentDate());
        edit.setStartTime(appointment.getStartTime());
        edit.setEndTime(appointment.getEndTime());
        edit.setStatus(AppointmentStatus.COMPLETED);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.complete.visitNotCompleted"));

        verify(appointmentRepository, never()).save(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
    }

    @Test
    void qaD788_aCheckedOutVisitLetsTheAppointmentComplete() {
        givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().minusDays(1));
        givenVisit(com.example.hms.enums.EncounterStatus.COMPLETED);
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "complete", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.COMPLETED);
    }

    /**
     * QA D1126 (round 20), changed assertion: this test used to prove a
     * CHECKED_IN appointment could be marked NO_SHOW ("checked in and then
     * left before being seen"). That patient now leaves through the reception
     * queue's close-without-a-consultation (LEFT_WITHOUT_BEING_SEEN, round 13),
     * which needs a reason and refuses while a paid copay stands. Cancelling
     * or no-showing the appointment alone dropped the patient from triage with
     * the visit open and the copay PAID.
     */
    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"no_show", "cancel"})
    void qaD1126_aCheckedInAppointmentIsClosedFromTheQueueNotCancelledHere(String action) {
        givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().minusDays(1));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, action, "Left the waiting room", null,
                "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.checkedInCloseFromQueue"));

        verify(appointmentRepository, never()).save(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
    }

    /** QA D1126 / D1132: no cancel and no no-show without a reason on the status action. */
    @org.junit.jupiter.params.ParameterizedTest(name = "{0} / [{1}]")
    @org.junit.jupiter.params.provider.CsvSource(value = {"cancel,NULL", "cancel,'   '", "no_show,NULL", "no_show,''"},
        nullValues = "NULL")
    void qaD1126_aCancelOrNoShowWithoutAReasonIsRefused(String action, String reason) {
        givenAppointment(AppointmentStatus.CONFIRMED, LocalDate.now().minusDays(1));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, action, reason, null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.reasonRequired"));

        verify(appointmentRepository, never()).save(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CONFIRMED);
    }

    @Test
    void qaD1126_anOverLongReasonIsRefused() {
        givenAppointment(AppointmentStatus.CONFIRMED, LocalDate.now().minusDays(1));
        String overLong = "x".repeat(501);

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "cancel", overLong, null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.reasonTooLong"));
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void qaD1126_aNoShowKeepsItsReason() {
        givenAppointment(AppointmentStatus.CONFIRMED, LocalDate.now().minusDays(1));
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "no_show", "No answer on three calls", null,
            "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
        org.assertj.core.api.Assertions.assertThat(appointment.getStatusReason()).isEqualTo("No answer on three calls");
    }

    /** QA D1126: the edit form (PUT /appointments/{id}) is held to the same reason and the same checked-in rule. */
    @org.junit.jupiter.params.ParameterizedTest(name = "{0} -> {1}")
    @org.junit.jupiter.params.provider.CsvSource({
        "CONFIRMED,CANCELLED,appointment.status.reasonRequired",
        "CONFIRMED,NO_SHOW,appointment.status.reasonRequired",
        "CHECKED_IN,CANCELLED,appointment.status.checkedInCloseFromQueue",
        "CHECKED_IN,NO_SHOW,appointment.status.checkedInCloseFromQueue"})
    void qaD1126_theEditFormDropsAVisitOnlyWithAReason(AppointmentStatus from, AppointmentStatus to, String key) {
        givenAppointment(from, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(to);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo(key));
        verify(appointmentRepository, never()).save(any());
        verify(appointmentRepository, never()).saveAndFlush(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(from);
    }

    @Test
    void confirmedAppointmentCanReturnToScheduled() {
        // Rescheduling a CONFIRMED appointment has to land somewhere the front
        // desk can act on, and CONFIRMED no longer tells the truth: the
        // patient agreed to a DIFFERENT time. SCHEDULED says "new time, not
        // yet confirmed", which is exactly the situation.
        givenAppointment(AppointmentStatus.CONFIRMED, LocalDate.now().plusDays(1));
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "schedule", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus())
            .isEqualTo(AppointmentStatus.SCHEDULED);
    }

    @Test
    void rescheduledAppointmentCanBePutBackIntoPlay() {
        // The escape hatch for rows written before reschedule started landing
        // on SCHEDULED. The transition map always permitted
        // RESCHEDULED -> SCHEDULED; there was simply no action that performed
        // it, so those appointments had a date, a time, an expected patient,
        // and nothing anyone could do with them.
        givenAppointment(AppointmentStatus.RESCHEDULED, LocalDate.now());
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "schedule", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus())
            .isEqualTo(AppointmentStatus.SCHEDULED);
    }

    @Test
    void completedAppointmentCannotBeReopened() {
        // The widened map must not have opened terminal states. COMPLETED
        // still goes nowhere.
        givenAppointment(AppointmentStatus.COMPLETED, LocalDate.now().minusDays(1));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "schedule", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.COMPLETED, AppointmentStatus.SCHEDULED));

        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void cancelledAppointmentCannotBeRevived() {
        givenAppointment(AppointmentStatus.CANCELLED, LocalDate.now().plusDays(1));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "schedule", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.CANCELLED, AppointmentStatus.SCHEDULED));

        verify(appointmentRepository, never()).save(any());
    }
    // ── QA D825: the refusal names both statuses as people read them ──

    @Test
    void qaD825_aRefusedStatusChangeReadsInTheCallersLanguage() {
        // The desk, in French, tried to confirm a COMPLETED appointment and read
        // « Cannot transition from COMPLETED to CONFIRMED »: English, and codes.
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            givenAppointment(AppointmentStatus.COMPLETED, LocalDate.now().minusDays(1));

            assertThatThrownBy(() ->
                appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", java.util.Locale.FRENCH, "doctor_b"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Impossible de passer ce rendez-vous de « Terminé » à « Confirmé ».");

            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag("es"));
            assertThatThrownBy(() ->
                appointmentService.confirmOrCancelAppointment(appointmentId, "confirm", null, "doctor_b"))
                .hasMessage("No se puede pasar esta cita de «Completada» a «Confirmada».");
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void qaD825_completingBeforeTheStartNamesTheStatusInTheCallersLanguage() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            givenAppointment(AppointmentStatus.CHECKED_IN, LocalDate.now().plusDays(1));

            assertThatThrownBy(() ->
                appointmentService.confirmOrCancelAppointment(appointmentId, "complete", java.util.Locale.FRENCH, "doctor_b"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException refused = (BusinessException) ex;
                    org.assertj.core.api.Assertions.assertThat(refused.getMessageKey())
                        .isEqualTo("appointment.status.notStartedYet");
                    org.assertj.core.api.Assertions.assertThat(refused.getMessage())
                        .startsWith("Ce rendez-vous ne peut pas être marqué « Terminé » avant son heure de début prévue (")
                        .doesNotContain("COMPLETED")
                        .doesNotContainPattern("\\d{4}-\\d{2}-\\d{2}T");
                });
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void qaD825_theEditFormRefusesAStatusChangeWithTheSameKey() {
        // PUT /appointments/{id} with a status the state machine refuses.
        givenAppointment(AppointmentStatus.COMPLETED, LocalDate.now().minusDays(1));
        Patient patient = appointment.getPatient();
        Staff staff = appointment.getStaff();
        when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospital.getId())).thenReturn(Optional.of(hospital));
        // Review of #1732: an edit kept in place keeps its assignment and is not re-checked against the schedule.
        org.mockito.Mockito.lenient().when(assignmentRepository.findActiveStaffAssignment(any(), any()))
            .thenReturn(Optional.of(appointment.getAssignment()));
        org.mockito.Mockito.lenient().when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(true);
        com.example.hms.payload.dto.AppointmentRequestDTO edit = new com.example.hms.payload.dto.AppointmentRequestDTO();
        edit.setPatientId(patient.getId());
        edit.setStaffId(staff.getId());
        edit.setHospitalId(hospital.getId());
        edit.setAppointmentDate(appointment.getAppointmentDate());
        edit.setStartTime(appointment.getStartTime());
        edit.setEndTime(appointment.getEndTime());
        edit.setStatus(AppointmentStatus.CONFIRMED);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> refusedAsTransition(ex, AppointmentStatus.COMPLETED, AppointmentStatus.CONFIRMED));

        verify(appointmentRepository, never()).save(any());
    }

    // ── Review round 8 (QA D937/D946): freed slots and the PUT path ──

    private Appointment rebookedAtTheSameTime() {
        Appointment other = new Appointment();
        other.setId(UUID.randomUUID());
        other.setStaff(appointment.getStaff());
        other.setAppointmentDate(appointment.getAppointmentDate());
        other.setStartTime(LocalTime.of(9, 0));
        other.setEndTime(LocalTime.of(10, 0));
        other.setStatus(AppointmentStatus.SCHEDULED);
        return other;
    }

    @Test
    void round8_aMissedVisitWhoseTimeWasRebookedCannotBeParkedBackInIt() {
        // A no-show frees its slot (D937); B is booked there; parking A in
        // RESCHEDULED (a slot-holding status) would double-book the clinician.
        givenAppointment(AppointmentStatus.NO_SHOW, LocalDate.now().minusDays(1));
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(
                appointment.getStaff().getId(), appointment.getAppointmentDate()))
            .thenReturn(java.util.List.of(appointment, rebookedAtTheSameTime()));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "reschedule", null, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.slotRebooked"));

        verify(appointmentRepository, never()).save(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
    }

    @Test
    void round8_aMissedVisitWhoseTimeIsStillFreeCanBeParked() {
        givenAppointment(AppointmentStatus.NO_SHOW, LocalDate.now().minusDays(1));
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(
                appointment.getStaff().getId(), appointment.getAppointmentDate()))
            .thenReturn(java.util.List.of(appointment));
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "reschedule", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.RESCHEDULED);
    }

    private com.example.hms.payload.dto.AppointmentRequestDTO editOf(AppointmentStatus status) {
        Patient patient = appointment.getPatient();
        Staff staff = appointment.getStaff();
        // Lenient: a test may hand the visit to another patient (review of #1734).
        org.mockito.Mockito.lenient().when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findClinicalById(hospital.getId())).thenReturn(Optional.of(hospital));
        org.mockito.Mockito.lenient().when(assignmentRepository.findActiveStaffAssignment(any(), any()))
            .thenReturn(Optional.of(appointment.getAssignment()));
        org.mockito.Mockito.lenient().when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(true);
        com.example.hms.payload.dto.AppointmentRequestDTO edit = new com.example.hms.payload.dto.AppointmentRequestDTO();
        edit.setPatientId(patient.getId());
        edit.setStaffId(staff.getId());
        edit.setHospitalId(hospital.getId());
        edit.setAppointmentDate(appointment.getAppointmentDate());
        edit.setStartTime(appointment.getStartTime());
        edit.setEndTime(appointment.getEndTime());
        edit.setStatus(status);
        return edit;
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 14: a visit kept with a practitioner who has left is not re-dated")
    void p3_01_aVisitKeptWithAPractitionerWhoLeftCannotBeMoved() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        edit.setAppointmentDate(LocalDate.now().plusDays(14));
        UUID staffId = appointment.getStaff().getId();
        when(staffRepository.isActivePractitionerNow(staffId)).thenReturn(false);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staffId);
        order.verify(staffRepository).isActivePractitionerNow(staffId);
        verify(appointmentRepository, never()).saveAndFlush(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getAppointmentDate()).isEqualTo(LocalDate.now().plusDays(7));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("approved leave: a visit is not moved into it, whatever the overbooking reason")
    void aVisitIsNotMovedIntoAnApprovedLeave() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        edit.setAppointmentDate(LocalDate.now().plusDays(14));
        edit.setOverbookReason("Urgence signalée");
        doThrow(new com.example.hms.exception.FieldBusinessException("staffId",
                com.example.hms.service.scheduling.AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY, "Dr Leave"))
            .when(slotPolicy).requireNotOnApprovedLeave(org.mockito.ArgumentMatchers.eq(appointment.getStaff()),
                org.mockito.ArgumentMatchers.eq(hospital.getId()),
                org.mockito.ArgumentMatchers.eq(edit.getAppointmentDate().atTime(edit.getStartTime())), any(), any());

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .hasFieldOrPropertyWithValue("messageKey",
                com.example.hms.service.scheduling.AppointmentSlotPolicy.ON_APPROVED_LEAVE_KEY);
        verify(slotPolicy, never()).overbookReasonOffSlot(any(), any(), any(), any());
        verify(appointmentRepository, never()).saveAndFlush(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getAppointmentDate()).isEqualTo(LocalDate.now().plusDays(7));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("approved leave: a visit already inside it is still edited in place, and the leave is not asked")
    void aVisitAlreadyInsideALeaveIsEditedInPlace() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        edit.setNotes("Patient prévenu (FICTIF)");
        ReflectionTestUtils.setField(appointmentService, "entityManager",
            mock(jakarta.persistence.EntityManager.class));
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        verify(slotPolicy, never()).requireNotOnApprovedLeave(any(), any(), any(), any(), any());
        verify(appointmentRepository).saveAndFlush(appointment);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 14: the visit of a practitioner who has left can still be edited in place")
    void p3_01_theVisitOfAPractitionerWhoLeftIsStillEditableInPlace() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        edit.setNotes("Patient prévenu (FICTIF)");
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(any())).thenReturn(false);
        // Review of #1732: the deactivation retired their assignment, and a practitioner who left is never available.
        org.mockito.Mockito.lenient().when(assignmentRepository.findActiveStaffAssignment(any(), any()))
            .thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(false);
        ReflectionTestUtils.setField(appointmentService, "entityManager",
            mock(jakarta.persistence.EntityManager.class));
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        verify(staffRepository, never()).isActivePractitionerNow(any());
        verify(appointmentRepository).saveAndFlush(appointment);
        org.assertj.core.api.Assertions.assertThat(appointment.getAssignment()).isNotNull();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1734: a visit kept with a practitioner who left cannot go to another patient")
    void p3_01_aVisitKeptWithAPractitionerWhoLeftCannotChangePatient() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        other.setFirstName("Autre");
        other.setLastName("FICTIF");
        when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        edit.setPatientId(other.getId());
        when(staffRepository.isActivePractitionerNow(any())).thenReturn(false);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(
                ((com.example.hms.exception.FieldBusinessException) ex).getMessageKey())
                .isEqualTo("practitioner.inactive"));
        verify(appointmentRepository, never()).saveAndFlush(any());
    }

    @Test
    void round8_thePutCannotMarkAVisitThatHasNotStartedANoShow() {
        // SCHEDULED -> NO_SHOW is in the map (D946); the PUT used to skip the
        // temporal guard the status action applies.
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(AppointmentStatus.NO_SHOW);

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.notStartedYet"));

        verify(appointmentRepository, never()).saveAndFlush(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
    }

    @Test
    void round8_aPutThatCancelsReleasesTheInventorySlotLikeTheStatusAction() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(AppointmentStatus.CANCELLED);
        edit.setStatusReason("Patient called to cancel"); // QA D1126: a PUT that cancels carries its reason
        ReflectionTestUtils.setField(appointmentService, "entityManager",
            mock(jakarta.persistence.EntityManager.class));
        org.mockito.Mockito.doAnswer(inv -> {
            appointment.setStatus(AppointmentStatus.CANCELLED);
            return null;
        }).when(appointmentMapper).updateAppointmentFromDto(any(), any(), any(), any(), any());
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        verify(slotInventoryService).releaseForAppointment(appointmentId);
    }

    @Test
    void round8_aPutThatOnlyEditsTheNotesKeepsTheInventorySlot() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        ReflectionTestUtils.setField(appointmentService, "entityManager",
            mock(jakarta.persistence.EntityManager.class));
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        verify(slotInventoryService, never()).releaseForAppointment(any());
    }

    @Test
    void round9_aMissedVisitWhoseTimeWasRebookedCanStillBeEdited() {
        // The no-show freed 09:00 and B was booked there. A note on A (status
        // unchanged, NO_SHOW) is not a conflict: A does not hold the slot.
        givenAppointment(AppointmentStatus.NO_SHOW, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        org.mockito.Mockito.lenient().when(appointmentRepository.findByStaff_IdAndAppointmentDate(
                appointment.getStaff().getId(), appointment.getAppointmentDate()))
            .thenReturn(java.util.List.of(appointment, rebookedAtTheSameTime()));
        ReflectionTestUtils.setField(appointmentService, "entityManager",
            mock(jakarta.persistence.EntityManager.class));
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        verify(appointmentRepository).saveAndFlush(appointment);
    }

    @Test
    void round9_anEditThatKeepsTheVisitLiveStillRefusesARebookedTime() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(
                appointment.getStaff().getId(), appointment.getAppointmentDate()))
            .thenReturn(java.util.List.of(appointment, rebookedAtTheSameTime()));
        org.mockito.Mockito.lenient().when(messageSource.getMessage(any(), any(), any(java.util.Locale.class)))
            .thenReturn("busy");

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            // QA D1367 (round 31): the reschedule dialog marks the time the slot is held at.
            .hasFieldOrPropertyWithValue("field", "startTime");
        verify(appointmentRepository, never()).saveAndFlush(any());
    }

    @Test
    void qaD1374_anUnknownStatusActionIsRefusedOnTheActionParameter() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(7));

        assertThatThrownBy(() ->
            appointmentService.confirmOrCancelAppointment(appointmentId, "PARTIR", null, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "action")
            .hasFieldOrPropertyWithValue("messageKey", "appointment.invalidAction");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void round15_onePutCannotMoveAFutureVisitIntoThePastAndMarkItANoShow() {
        givenAppointment(AppointmentStatus.SCHEDULED, LocalDate.now().plusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(AppointmentStatus.NO_SHOW);
        edit.setAppointmentDate(LocalDate.now().minusDays(1));

        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(((BusinessException) ex).getMessageKey())
                .isEqualTo("appointment.status.notStartedYet"));
        verify(appointmentRepository, never()).saveAndFlush(any());
    }

    @Test
    void round15_aFailedVisitReopensTheRecallItAnswered() {
        com.example.hms.service.scheduling.PatientRecallService recalls =
            mock(com.example.hms.service.scheduling.PatientRecallService.class);
        appointmentService.setRecallService(recalls);
        givenAppointment(AppointmentStatus.IN_PROGRESS, LocalDate.now().minusDays(1));
        stubSaveAndMap();

        appointmentService.confirmOrCancelAppointment(appointmentId, "fail", null, "doctor_b");

        verify(recalls).reopenRecallsOf(appointmentId);
        verify(recalls, never()).completeRecallsOf(any());
    }

    @Test
    void round15_aNoteOnACompletedVisitDoesNotReCloseItsRecall() {
        com.example.hms.service.scheduling.PatientRecallService recalls =
            mock(com.example.hms.service.scheduling.PatientRecallService.class);
        appointmentService.setRecallService(recalls);
        givenAppointment(AppointmentStatus.COMPLETED, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = editOf(null);
        ReflectionTestUtils.setField(appointmentService, "entityManager", mock(jakarta.persistence.EntityManager.class));
        when(appointmentRepository.saveAndFlush(any())).thenReturn(appointment);

        appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.ENGLISH, "doctor_b");

        org.mockito.Mockito.verifyNoInteractions(recalls);
    }

    @Test
    void round15_theStartIsJudgedOnTheHospitalsClock() {
        // A hospital 14 hours ahead of UTC: its visit started an hour ago on
        // its own clock, which on any server clock behind it is still "later".
        com.example.hms.model.Organization organization = new com.example.hms.model.Organization();
        organization.setDefaultTimezone("Pacific/Kiritimati");
        hospital.setOrganization(organization);
        java.time.LocalDateTime startedThere =
            java.time.LocalDateTime.now(java.time.ZoneId.of("Pacific/Kiritimati")).minusHours(1);
        appointment.setStatus(AppointmentStatus.CONFIRMED);
        appointment.setAppointmentDate(startedThere.toLocalDate());
        appointment.setStartTime(startedThere.toLocalTime());
        appointment.setEndTime(startedThere.toLocalTime().plusMinutes(1));
        stubSaveAndMap();

        // QA D1126: a no-show carries its reason.
        appointmentService.confirmOrCancelAppointment(appointmentId, "no_show", "Did not come", null, "doctor_b");

        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
    }

    // ── QA D4220 (round 81): a visit that is over is not moved ──

    private com.example.hms.payload.dto.AppointmentRequestDTO unchangedEditOfAClosedVisit() {
        Patient patient = appointment.getPatient();
        Staff staff = appointment.getStaff();
        org.mockito.Mockito.lenient().when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        org.mockito.Mockito.lenient().when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        org.mockito.Mockito.lenient().when(hospitalRepository.findClinicalById(hospital.getId()))
            .thenReturn(Optional.of(hospital));
        org.mockito.Mockito.lenient().when(assignmentRepository.findActiveStaffAssignment(any(), any()))
            .thenReturn(Optional.of(appointment.getAssignment()));
        org.mockito.Mockito.lenient().when(staffAvailabilityService.isStaffAvailable(any(), any())).thenReturn(true);
        com.example.hms.payload.dto.AppointmentRequestDTO edit = new com.example.hms.payload.dto.AppointmentRequestDTO();
        edit.setPatientId(patient.getId());
        edit.setStaffId(staff.getId());
        edit.setHospitalId(hospital.getId());
        edit.setAppointmentDate(appointment.getAppointmentDate());
        edit.setStartTime(appointment.getStartTime());
        return edit;
    }

    private void refusedAsClosed(com.example.hms.payload.dto.AppointmentRequestDTO edit, AppointmentStatus status) {
        LocalDate dateBefore = appointment.getAppointmentDate();
        LocalTime startBefore = appointment.getStartTime();
        assertThatThrownBy(() ->
            appointmentService.updateAppointment(appointmentId, edit, java.util.Locale.FRENCH, "doctor_b"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(ex -> {
                BusinessException refused = (BusinessException) ex;
                org.assertj.core.api.Assertions.assertThat(refused.getMessageKey())
                    .isEqualTo("appointment.edit.closedCannotMove");
                org.assertj.core.api.Assertions.assertThat(refused.getArgs())
                    .containsExactly(AppointmentStatus.labelOf(status));
            });
        verify(appointmentRepository, never()).save(any());
        verify(appointmentRepository, never()).saveAndFlush(any());
        verify(slotInventoryService, never()).releaseForAppointment(any());
        org.assertj.core.api.Assertions.assertThat(appointment.getStatus()).isEqualTo(status);
        org.assertj.core.api.Assertions.assertThat(appointment.getAppointmentDate()).isEqualTo(dateBefore);
        org.assertj.core.api.Assertions.assertThat(appointment.getStartTime()).isEqualTo(startBefore);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AppointmentStatus.class,
        names = {"CANCELLED", "COMPLETED", "NO_SHOW", "FAILED", "UNKNOWN"})
    void qaD4220_aVisitThatIsOverIsNotMovedToAnotherDate(AppointmentStatus closed) {
        // The QA call: PUT with a new date and time and no status. It answered 200
        // and the cancelled (or finished) visit sat at its new time, still cancelled.
        givenAppointment(closed, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = unchangedEditOfAClosedVisit();
        edit.setAppointmentDate(LocalDate.now().plusDays(2));
        edit.setStartTime(LocalTime.of(14, 7));

        refusedAsClosed(edit, closed);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AppointmentStatus.class,
        names = {"CANCELLED", "COMPLETED", "NO_SHOW", "FAILED", "UNKNOWN"})
    void qaD4220_norReTimedWithItsOwnStatusSentBack(AppointmentStatus closed) {
        // A client that sends the status it read: unchanged, so no transition is judged.
        givenAppointment(closed, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = unchangedEditOfAClosedVisit();
        edit.setStatus(closed);
        edit.setStartTime(LocalTime.of(15, 20));

        refusedAsClosed(edit, closed);
    }

    @Test
    void qaD4220_norGivenToAnotherPatient() {
        givenAppointment(AppointmentStatus.COMPLETED, LocalDate.now().minusDays(1));
        com.example.hms.payload.dto.AppointmentRequestDTO edit = unchangedEditOfAClosedVisit();
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        org.mockito.Mockito.lenient().when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        edit.setPatientId(other.getId());

        refusedAsClosed(edit, AppointmentStatus.COMPLETED);
    }

    private static void refusedAsTransition(Throwable ex, AppointmentStatus from, AppointmentStatus to) {
        BusinessException refused = (BusinessException) ex;
        org.assertj.core.api.Assertions.assertThat(refused.getMessageKey())
            .isEqualTo("appointment.status.invalidTransition");
        org.assertj.core.api.Assertions.assertThat(refused.getArgs())
            .containsExactly(AppointmentStatus.labelOf(from), AppointmentStatus.labelOf(to));
    }
}
