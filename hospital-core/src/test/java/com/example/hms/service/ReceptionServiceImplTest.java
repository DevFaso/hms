package com.example.hms.service;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Role;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.Appointment;
import com.example.hms.model.AppointmentWaitlist;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientInsurance;
import com.example.hms.model.Staff;
import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.payload.dto.scheduling.AppointmentSlotDTO;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.service.scheduling.PatientOutreachNotifier;
import com.example.hms.service.scheduling.SlotInventoryService;
import com.example.hms.payload.dto.CheckInRequestDTO;
import com.example.hms.payload.dto.CheckInResponseDTO;
import com.example.hms.payload.dto.DuplicateCandidateDTO;
import com.example.hms.payload.dto.EligibilityAttestationRequestDTO;
import com.example.hms.payload.dto.FlowBoardDTO;
import com.example.hms.payload.dto.FrontDeskPatientSnapshotDTO;
import com.example.hms.payload.dto.InsuranceIssueDTO;
import com.example.hms.payload.dto.ReceptionDashboardSummaryDTO;
import com.example.hms.payload.dto.ReceptionQueueItemDTO;
import com.example.hms.payload.dto.WaitlistEntryRequestDTO;
import com.example.hms.payload.dto.WaitlistEntryResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.AppointmentWaitlistRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.security.access.AccessDeniedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class ReceptionServiceImplTest {

    @Test
    void openVisitIsScopedToTheRegisteredHospitalAndReturnsDateAndDepartment() {
        assertThat(ReceptionServiceImpl.OPEN_VISIT_STATUSES)
            .contains(EncounterStatus.ARRIVED, EncounterStatus.TRIAGE, EncounterStatus.IN_PROGRESS);
        LocalDateTime earlier = LocalDateTime.now().minusDays(2);
        Encounter visit = new Encounter();
        visit.setEncounterDate(earlier);
        visit.setDepartment(department);
        when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        when(encounterRepo.findFirstByPatient_IdAndHospital_IdAndStatusInOrderByEncounterDateDesc(
            patientId, hospitalId, ReceptionServiceImpl.OPEN_VISIT_STATUSES)).thenReturn(Optional.of(visit));

        var result = service.getOpenVisit(patientId, hospitalId);
        assertThat(result).isPresent();
        assertThat(result.orElseThrow().encounterDate()).isEqualTo(earlier);
        assertThat(result.orElseThrow().departmentName()).isEqualTo(department.getName());
        UUID otherHospital = UUID.randomUUID();
        assertThatThrownBy(() -> service.getOpenVisit(patientId, otherHospital))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(encounterRepo, never()).findFirstByPatient_IdAndHospital_IdAndStatusInOrderByEncounterDateDesc(
            eq(patientId), eq(otherHospital), any());
    }

    @Mock private AppointmentRepository appointmentRepo;
    @Mock private EncounterRepository encounterRepo;
    @Mock private PatientInsuranceRepository insuranceRepo;
    @Mock private BillingInvoiceRepository invoiceRepo;
    @Mock private PatientRepository patientRepo;
    @Mock private AppointmentWaitlistRepository waitlistRepo;
    @Mock private HospitalRepository hospitalRepo;
    @Mock private DepartmentRepository departmentRepo;
    @Mock private StaffRepository staffRepo;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.UserRepository userRepo;
    @Mock private com.example.hms.service.TreatmentConsentService treatmentConsentService;
    @Mock private com.example.hms.repository.PatientTreatmentConsentRepository consentRepo;
    @Mock private AppointmentSlotRepository slotRepo;
    @Mock private SlotInventoryService slotInventoryService;
    @Mock private PatientOutreachNotifier outreachNotifier;
    @Mock private com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;
    @Mock private org.springframework.context.MessageSource messageSource;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepo;
    @Mock private com.example.hms.service.BillingInvoiceService billingInvoiceService;
    /** Every candidate is of the hospital's own organisation unless a test says otherwise. */
    @Mock private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;
    @Mock private org.springframework.beans.factory.ObjectProvider<EncounterService> encounterServiceProvider;

    @InjectMocks
    private ReceptionServiceImpl service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID departmentId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now();

    private Patient patient;
    private Department department;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        // QA D936: check-in reads the appointment under a row lock; the lock answers what the plain read would.
        lenient().when(appointmentRepo.lockById(any())).thenAnswer(inv -> appointmentRepo.findById(inv.getArgument(0)));
        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("John");
        patient.setLastName("Doe");
        patient.setDateOfBirth(LocalDate.of(1985, 3, 15));
        patient.setPhoneNumberPrimary("555-1234");
        patient.setAddress("123 Main St");

        department = mock(Department.class);
        lenient().when(department.getId()).thenReturn(departmentId);
        lenient().when(department.getName()).thenReturn("Cardiology");

        hospital = mock(Hospital.class);
        lenient().when(hospital.getId()).thenReturn(hospitalId);
        lenient().when(hospital.getName()).thenReturn("Central Hospital");
        // QA D4225: the fixture department is one of the fixture hospital's.
        lenient().when(department.getHospital()).thenReturn(hospital);

        // @Value field — never injected by Mockito, and a null language tag NPEs.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "outreachLocale", "en");
        // These tests are about the desk workflow, not the language. Hand back
        // the caller's own fallback so they behave exactly as before the
        // resolver existed; the language decision is asserted in
        // PatientLocaleResolverTest and AppointmentReminderServiceTest.
        org.mockito.Mockito.lenient()
            .when(patientLocaleResolver.resolve(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
            .thenAnswer(invocation -> invocation.getArgument(1));
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Appointment makeAppointment(AppointmentStatus status) {
        Appointment a = mock(Appointment.class);
        lenient().when(a.getId()).thenReturn(UUID.randomUUID());
        lenient().when(a.getStatus()).thenReturn(status);
        lenient().when(a.getPatient()).thenReturn(patient);
        lenient().when(a.getDepartment()).thenReturn(department);
        lenient().when(a.getStartTime()).thenReturn(LocalTime.of(9, 0));
        lenient().when(a.getStaff()).thenReturn(null);
        return a;
    }

    private Encounter makeEncounter(EncounterStatus status, Appointment appt) {
        Encounter e = mock(Encounter.class);
        lenient().when(e.getId()).thenReturn(UUID.randomUUID());
        lenient().when(e.getStatus()).thenReturn(status);
        lenient().when(e.getAppointment()).thenReturn(appt);
        lenient().when(e.getPatient()).thenReturn(patient);
        lenient().when(e.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(30));
        lenient().when(e.getDepartment()).thenReturn(department);
        return e;
    }

    private Encounter makeWalkInEncounter(EncounterStatus status) {
        Encounter e = mock(Encounter.class);
        lenient().when(e.getId()).thenReturn(UUID.randomUUID());
        lenient().when(e.getStatus()).thenReturn(status);
        lenient().when(e.getAppointment()).thenReturn(null);
        lenient().when(e.getPatient()).thenReturn(patient);
        lenient().when(e.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(15));
        lenient().when(e.getDepartment()).thenReturn(department);
        lenient().when(e.getStaff()).thenReturn(null);
        return e;
    }

    private void stubEmptyInsuranceAndInvoices() {
        lenient().when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(any(), eq(hospitalId)))
                .thenReturn(Collections.emptyList());
        lenient().when(invoiceRepo.findByPatient_IdAndHospital_Id(any(), eq(hospitalId), any(Pageable.class)))
                .thenReturn(new PageImpl<>(Collections.emptyList()));
        lenient().when(invoiceRepo.existsOutstandingBalance(any(), any())).thenReturn(false);
    }

    // ── D1400 + D1401: a card's number is the rows it opens ──────────────────

    @Nested
    @DisplayName("QA D1400 + D1401: every card counts exactly the rows it opens")
    class CardsCountWhatTheyOpen {

        private List<ReceptionQueueItemDTO> queue;
        private ReceptionDashboardSummaryDTO summary;

        /** A day at hospital A with one visit in every state the desk can meet. */
        @BeforeEach
        void aMixedDay() {
            Appointment scheduled = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment confirmed = makeAppointment(AppointmentStatus.CONFIRMED);
            Appointment pending = makeAppointment(AppointmentStatus.PENDING);
            Appointment rescheduled = makeAppointment(AppointmentStatus.RESCHEDULED);
            Appointment noShow = makeAppointment(AppointmentStatus.NO_SHOW);
            Appointment cancelled = makeAppointment(AppointmentStatus.CANCELLED);
            Appointment completedNoVisit = makeAppointment(AppointmentStatus.COMPLETED);
            Appointment arrived = makeAppointment(AppointmentStatus.CHECKED_IN);
            Appointment triage = makeAppointment(AppointmentStatus.CHECKED_IN);
            Appointment waiting = makeAppointment(AppointmentStatus.CHECKED_IN);
            Appointment inProgress = makeAppointment(AppointmentStatus.IN_PROGRESS);
            Appointment awaitingResults = makeAppointment(AppointmentStatus.IN_PROGRESS);
            Appointment ready = makeAppointment(AppointmentStatus.IN_PROGRESS);
            Appointment done = makeAppointment(AppointmentStatus.COMPLETED);
            Appointment walkedOut = makeAppointment(AppointmentStatus.CANCELLED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today)).thenReturn(List.of(
                scheduled, confirmed, pending, rescheduled, noShow, cancelled, completedNoVisit,
                arrived, triage, waiting, inProgress, awaitingResults, ready, done, walkedOut));
            List<Encounter> visits = List.of(
                makeEncounter(EncounterStatus.ARRIVED, arrived),
                makeEncounter(EncounterStatus.TRIAGE, triage),
                makeEncounter(EncounterStatus.WAITING_FOR_PHYSICIAN, waiting),
                makeEncounter(EncounterStatus.IN_PROGRESS, inProgress),
                makeEncounter(EncounterStatus.AWAITING_RESULTS, awaitingResults),
                makeEncounter(EncounterStatus.READY_FOR_DISCHARGE, ready),
                makeEncounter(EncounterStatus.COMPLETED, done),
                makeEncounter(EncounterStatus.LEFT_WITHOUT_BEING_SEEN, walkedOut));
            List<Encounter> walkIns = List.of(
                makeWalkInEncounter(EncounterStatus.ARRIVED),
                makeWalkInEncounter(EncounterStatus.TRIAGE),
                makeWalkInEncounter(EncounterStatus.IN_PROGRESS),
                makeWalkInEncounter(EncounterStatus.COMPLETED),
                makeWalkInEncounter(EncounterStatus.CANCELLED));
            walkIns.forEach(walkIn -> lenient().when(walkIn.getHospital()).thenReturn(hospital));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(visits);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any())).thenReturn(walkIns);
            stubEmptyInsuranceAndInvoices();
            queue = service.getQueue(today, hospitalId, "ALL", null, null);
            summary = service.getDashboardSummary(today, hospitalId);
        }

        private long opened(String filter) {
            assertThat(service.getQueue(today, hospitalId, filter, null, null))
                .as("the server filter and the row's own list agree on " + filter)
                .hasSize((int) queue.stream().filter(i -> i.getQueueFilters().contains(filter)).count());
            return service.getQueue(today, hospitalId, filter, null, null).size();
        }

        @Test
        void everyStatusCardEqualsItsFilter() {
            assertThat(summary.getScheduledToday()).isEqualTo(opened("SCHEDULED")).isEqualTo(4);
            assertThat(summary.getArrivedCount()).isEqualTo(opened("ARRIVED")).isEqualTo(5);
            assertThat(summary.getInProgressCount()).isEqualTo(opened("IN_PROGRESS")).isEqualTo(4);
            assertThat(summary.getCompletedCount()).isEqualTo(opened("COMPLETED")).isEqualTo(3);
            assertThat(summary.getNoShowCount()).isEqualTo(opened("NO_SHOW")).isEqualTo(1);
            assertThat(summary.getWaitingCount()).isEqualTo(summary.getArrivedCount());
        }

        @Test
        void walkInsOpenByHavingNoAppointmentNotByAStatusTheyNeverHave() {
            assertThat(summary.getWalkInCount()).isEqualTo(opened("WALK_IN")).isEqualTo(5);
            assertThat(service.getQueue(today, hospitalId, "WALK_IN", null, null))
                .allSatisfy(item -> assertThat(item.getAppointmentId()).isNull());
            assertThat(queue.stream().filter(i -> i.getAppointmentId() == null))
                .allSatisfy(item -> assertThat(item.getStatus()).isNotEqualTo("WALK_IN"));
        }

        @Test
        void aConfirmedVisitOpensUnderItsOwnFilterToo() {
            assertThat(opened("CONFIRMED")).isEqualTo(1);
            assertThat(service.getFlowBoard(today, hospitalId, null).getScheduled())
                .as("the board's columns stay exact").hasSize(1);
        }

        @Test
        void theInsuranceCardIsTheRowsTheQueueFlags() {
            // No policy for anyone in this fixture: every visit that took place is flagged, walk-ins too.
            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);
            assertThat(issues).hasSameSizeAs(queue.stream().filter(ReceptionQueueItemDTO::isHasInsuranceIssue).toList());
            assertThat(issues).hasSize(queue.size() - 4);
            assertThat(issues).anySatisfy(issue -> {
                assertThat(issue.getAppointmentId()).isNull();
                assertThat(issue.getEncounterId()).isNotNull();
            });
            // A visit that did not take place is not the desk's to chase.
            assertThat(queue).filteredOn(i -> Set.of("CANCELLED", "NO_SHOW", "LEFT_WITHOUT_BEING_SEEN").contains(i.getStatus()))
                .isNotEmpty().allSatisfy(i -> assertThat(i.isHasInsuranceIssue()).isFalse());
        }

        @Test
        void thePaymentCardIsTheRowsTheQueueFlags() {
            when(invoiceRepo.existsOutstandingBalance(any(), any())).thenReturn(true);
            assertThat(service.getPaymentsPending(today, hospitalId))
                .hasSameSizeAs(service.getQueue(today, hospitalId, "ALL", null, null).stream()
                    .filter(ReceptionQueueItemDTO::isHasOutstandingBalance).toList());
        }

        @Test
        void anEmptyDayCountsNothing() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today)).thenReturn(List.of());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any())).thenReturn(List.of());
            ReceptionDashboardSummaryDTO empty = service.getDashboardSummary(today, hospitalId);
            assertThat(empty.getScheduledToday() + empty.getArrivedCount() + empty.getWalkInCount()).isZero();
            assertThat(service.getInsuranceIssues(today, hospitalId)).isEmpty();
        }
    }

    // ── getDashboardSummary ──────────────────────────────────────────────────

    @Nested
    @DisplayName("getDashboardSummary()")
    class GetDashboardSummary {

        @Test
        @DisplayName("QA D1401: waitingCount is the ARRIVED rows of the queue")
        void waitingCountIsTheArrivedRows() {
            Appointment appt1 = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment appt2 = makeAppointment(AppointmentStatus.SCHEDULED);
            Encounter arrived1 = makeEncounter(EncounterStatus.ARRIVED, appt1);
            Encounter arrived2 = makeEncounter(EncounterStatus.ARRIVED, appt2);
            Encounter inProgress = makeEncounter(EncounterStatus.IN_PROGRESS, appt1);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt1, appt2));
            when(encounterRepo.findByAppointmentIdIn(any()))
                    .thenReturn(List.of(arrived1, arrived2, inProgress));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            // One row per appointment: both read ARRIVED on the queue, so both wait.
            assertThat(result.getWaitingCount()).isEqualTo(result.getArrivedCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("waitingCount is 0 when inProgressCount exceeds arrivedCount")
        void waitingCountIsNonNegative() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            Encounter inProgress = makeEncounter(EncounterStatus.IN_PROGRESS, appt);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(inProgress));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            assertThat(result.getWaitingCount()).isGreaterThanOrEqualTo(0);
        }

        @Test
        @DisplayName("completedCount counts linked encounters and walk-ins but not appointments")
        void completedCountExcludesRawAppointments() {
            Appointment completed = makeAppointment(AppointmentStatus.COMPLETED);
            Encounter linkedCompleted = makeEncounter(EncounterStatus.COMPLETED, completed);
            Encounter walkInCompleted = makeWalkInEncounter(EncounterStatus.COMPLETED);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(completed));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(linkedCompleted));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkInCompleted));

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            // 1 linked encounter + 1 walk-in = 2 (appointment status COMPLETED not counted separately)
            assertThat(result.getCompletedCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("returns counts for scheduled, arrived, in-progress, no-show, completed, walk-ins")
        void returnsCounts() {
            Appointment scheduled = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment noShow = makeAppointment(AppointmentStatus.NO_SHOW);
            Appointment completed = makeAppointment(AppointmentStatus.COMPLETED);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(scheduled, noShow, completed));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());

            Encounter walkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            assertThat(result.getDate()).isEqualTo(today);
            assertThat(result.getHospitalId()).isEqualTo(hospitalId);
            assertThat(result.getNoShowCount()).isEqualTo(1);
            assertThat(result.getCompletedCount()).isEqualTo(1); // QA D1401: the queue shows this appointment as COMPLETED
            assertThat(result.getWalkInCount()).isEqualTo(1);
            assertThat(result.getScheduledToday()).isEqualTo(1); // only 'scheduled' qualifies
        }

        @Test
        @DisplayName("handles empty appointment list")
        void handlesEmptyAppointments() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            assertThat(result.getScheduledToday()).isZero();
            assertThat(result.getArrivedCount()).isZero();
            assertThat(result.getNoShowCount()).isZero();
        }

        @Test
        @DisplayName("counts arrived encounters from linked and walk-in")
        void countsArrivedFromBothSources() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            Encounter linked = makeEncounter(EncounterStatus.ARRIVED, appt);
            Encounter walkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(linked));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));

            ReceptionDashboardSummaryDTO result = service.getDashboardSummary(today, hospitalId);

            assertThat(result.getArrivedCount()).isEqualTo(2);
        }
    }

    // ── getQueue ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("getQueue()")
    class GetQueue {

        @Test
        @DisplayName("QA D239: the queue carries the MRN at this hospital and the booked reason")
        void queueCarriesMrnAndReason_D239() {
            com.example.hms.model.PatientHospitalRegistration reg = new com.example.hms.model.PatientHospitalRegistration();
            reg.setHospital(hospital);
            reg.setMrn("MRN-A-0042");
            patient.setHospitalRegistrations(new java.util.HashSet<>(java.util.Set.of(reg)));
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appt.getReason()).thenReturn("Contrôle");
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            ReceptionQueueItemDTO item = service.getQueue(today, hospitalId, "ALL", null, null).get(0);

            assertThat(item.getMrn()).isEqualTo("MRN-A-0042");
            assertThat(item.getAppointmentReason()).isEqualTo("Contrôle");
        }

        @Test
        @DisplayName("QA D1021: an open walk-in and an open booked visit from before midnight stay on today's queue")
        void openVisitsFromAnEarlierDayStayOnTodaysQueue_D1021() {
            Encounter lateWalkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            when(lateWalkIn.getEncounterDate()).thenReturn(today.minusDays(1).atTime(23, 57));
            Appointment lateAppt = makeAppointment(AppointmentStatus.SCHEDULED);
            Encounter lateCheckIn = makeEncounter(EncounterStatus.ARRIVED, lateAppt);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today)).thenReturn(List.of());
            when(encounterRepo.findOpenStartedBefore(eq(hospitalId), eq(today.atStartOfDay()), any()))
                    .thenReturn(List.of(lateWalkIn, lateCheckIn));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(lateCheckIn));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> queue = service.getQueue(today, hospitalId, "ALL", null, null);

            assertThat(queue).extracting(ReceptionQueueItemDTO::getEncounterId)
                    .containsExactlyInAnyOrder(lateWalkIn.getId(), lateCheckIn.getId());
            assertThat(service.getDashboardSummary(today, hospitalId).getArrivedCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("QA D6201: a visit carried from an earlier day says its day, and the summary counts it by the same rule")
        void carriedOverVisitsAreFlaggedWithTheirDay_D6201() {
            Encounter lateWalkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            when(lateWalkIn.getEncounterDate()).thenReturn(today.minusDays(8).atTime(3, 29));
            Appointment oldAppt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(oldAppt.getAppointmentDate()).thenReturn(today.minusDays(2));
            Encounter oldCheckIn = makeEncounter(EncounterStatus.ARRIVED, oldAppt);
            Appointment todays = makeAppointment(AppointmentStatus.SCHEDULED);
            when(todays.getAppointmentDate()).thenReturn(today);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today)).thenReturn(List.of(todays));
            when(encounterRepo.findOpenStartedBefore(eq(hospitalId), eq(today.atStartOfDay()), any()))
                    .thenReturn(List.of(lateWalkIn, oldCheckIn));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(oldCheckIn));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> queue = service.getQueue(today, hospitalId, "ALL", null, null);

            assertThat(queue).filteredOn(ReceptionQueueItemDTO::isCarriedOver)
                    .extracting(ReceptionQueueItemDTO::getVisitDate)
                    .containsExactlyInAnyOrder(today.minusDays(8), today.minusDays(2));
            assertThat(queue).filteredOn(i -> !i.isCarriedOver())
                    .extracting(ReceptionQueueItemDTO::getVisitDate).containsExactly(today);
            assertThat(service.getDashboardSummary(today, hospitalId).getCarriedOverCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("QA D1021: a past day shows only what happened on it (no carry-over query)")
        void aPastDayCarriesNothingOver_D1021() {
            LocalDate yesterday = today.minusDays(1);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, yesterday)).thenReturn(List.of());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());

            assertThat(service.getQueue(yesterday, hospitalId, "ALL", null, null)).isEmpty();
            verify(encounterRepo, never()).findOpenStartedBefore(any(), any(), any());
        }

        @Test
        @DisplayName("QA D1021: 'today' for the carry-over is the hospital's calendar day, not the server's")
        void theCarryOverDayIsTheHospitalsToday_D1021() {
            // Kiritimati (UTC+14) and Pago Pago (UTC-11) are 25 hours apart:
            // their calendar days always differ, whatever the server's zone.
            com.example.hms.model.Organization org = mock(com.example.hms.model.Organization.class);
            when(org.getDefaultTimezone()).thenReturn("Pacific/Kiritimati");
            Hospital zoned = mock(Hospital.class);
            when(zoned.getOrganization()).thenReturn(org);
            when(hospitalRepo.findById(hospitalId)).thenReturn(Optional.of(zoned));
            LocalDate hospitalToday = LocalDate.now(java.time.ZoneId.of("Pacific/Kiritimati"));
            LocalDate otherDay = LocalDate.now(java.time.ZoneId.of("Pacific/Pago_Pago"));
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(eq(hospitalId), any())).thenReturn(List.of());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            when(encounterRepo.findOpenStartedBefore(any(), any(), any())).thenReturn(List.of());

            service.getQueue(otherDay, hospitalId, "ALL", null, null);
            verify(encounterRepo, never()).findOpenStartedBefore(any(), any(), any());

            service.getQueue(hospitalToday, hospitalId, "ALL", null, null);
            verify(encounterRepo).findOpenStartedBefore(eq(hospitalId), eq(hospitalToday.atStartOfDay()), any());
        }

        @Test
        @DisplayName("QA D1591: the queue row says the patient pre-checked in, when, and that they consented")
        void queueCarriesThePreCheckIn_D1591() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment other = makeAppointment(AppointmentStatus.SCHEDULED);
            LocalDateTime when = LocalDateTime.of(2026, 11, 12, 8, 15);
            when(appt.getPreCheckedIn()).thenReturn(true);
            when(appt.getPreCheckinTimestamp()).thenReturn(when);
            UUID apptId = appt.getId();
            when(consentRepo.existsByAppointment_IdAndSourceAndStatus(apptId,
                    com.example.hms.enums.TreatmentConsentSource.PRE_CHECK_IN,
                    com.example.hms.enums.TreatmentConsentStatus.ACTIVE)).thenReturn(true);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt, other));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> rows = service.getQueue(today, hospitalId, "ALL", null, null);
            ReceptionQueueItemDTO pre = rows.stream().filter(r -> apptId.equals(r.getAppointmentId())).findFirst().orElseThrow();
            ReceptionQueueItemDTO plain = rows.stream().filter(r -> !apptId.equals(r.getAppointmentId())).findFirst().orElseThrow();

            assertThat(pre.isPreCheckedIn()).isTrue();
            assertThat(pre.getPreCheckinTimestamp()).isEqualTo(when);
            assertThat(pre.isPreCheckInConsent()).isTrue();
            assertThat(plain.isPreCheckedIn()).isFalse();
            assertThat(plain.isPreCheckInConsent()).isFalse();
        }

        @Test
        @DisplayName("returns queue items for all appointments")
        void returnsQueueItems() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "ALL", null, null);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getPatientName()).isEqualTo("John Doe");
            assertThat(result.get(0).getStatus()).isEqualTo("SCHEDULED");
        }

        @Test
        @DisplayName("filters by status")
        void filtersByStatus() {
            Appointment scheduled = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment noShow = makeAppointment(AppointmentStatus.NO_SHOW);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(scheduled, noShow));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "NO_SHOW", null, null);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getStatus()).isEqualTo("NO_SHOW");
        }

        @Test
        @DisplayName("filters by department")
        void filtersByDepartment() {
            UUID otherId = UUID.randomUUID();
            Department otherDept = mock(Department.class);
            when(otherDept.getId()).thenReturn(otherId);

            Appointment myDept = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment otherAppt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(otherAppt.getDepartment()).thenReturn(otherDept);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(myDept, otherAppt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "ALL", departmentId, null);

            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("includes walk-in encounters")
        void includesWalkIns() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            Encounter walkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            lenient().when(walkIn.getHospital()).thenReturn(hospital);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, null, null, null);

            assertThat(result).hasSize(1);
            // QA D944: no English "Walk-in" placeholder; the queue renders its own.
            assertThat(result.get(0).getAppointmentReason()).isNull();
        }

        @Test
        @DisplayName("QA D944: a walk-in's reason is its chief complaint, else the notes the desk typed")
        void walkInReasonIsTheComplaintTyped() {
            Encounter withComplaint = new Encounter();
            withComplaint.setChiefComplaint("Fièvre depuis 2 jours, toux");
            withComplaint.setNotes("autre");
            assertThat(ReceptionServiceImpl.walkInReason(withComplaint)).isEqualTo("Fièvre depuis 2 jours, toux");

            // The clinician's notes are never the desk's reason (review round 6).
            Encounter clinicalNotesOnly = new Encounter();
            clinicalNotesOnly.setNotes("VIH+, discuter observance ARV");
            assertThat(ReceptionServiceImpl.walkInReason(clinicalNotesOnly)).isNull();

            assertThat(ReceptionServiceImpl.walkInReason(new Encounter())).isNull();
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
        @org.junit.jupiter.params.provider.EnumSource(value = EncounterStatus.class,
            names = {"CANCELLED", "LEFT_WITHOUT_BEING_SEEN"})
        @DisplayName("round 13: a walk-in closed unseen shows as closed, never back in the walk-in column")
        void aWalkInClosedUnseenIsNotWaiting(EncounterStatus closedAs) {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            Encounter walkIn = makeWalkInEncounter(closedAs);
            lenient().when(walkIn.getHospital()).thenReturn(hospital);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> all = service.getQueue(today, hospitalId, "ALL", null, null);
            com.example.hms.payload.dto.FlowBoardDTO board = service.getFlowBoard(today, hospitalId, null);

            assertThat(all).extracting(ReceptionQueueItemDTO::getStatus).containsExactly(closedAs.name());
            assertThat(board.getWalkIn()).isEmpty();
            assertThat(board.getArrived()).isEmpty();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = EncounterStatus.class,
            names = {"ARRIVED", "TRIAGE", "WAITING_FOR_PHYSICIAN"})
        @DisplayName("QA r117: a booked visit shown « Arrivé » carries its wait in each waiting status, like a walk-in")
        void aBookedVisitWaitsInEveryWaitingStatus(EncounterStatus waiting) {
            Appointment appt = makeAppointment(AppointmentStatus.CONFIRMED);
            Encounter visit = makeEncounter(waiting, appt);
            lenient().when(visit.getArrivalTimestamp()).thenReturn(LocalDateTime.now().minusMinutes(50));
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(visit));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            ReceptionQueueItemDTO row = service.getQueue(today, hospitalId, "ALL", null, null).get(0);

            assertThat(row.getStatus()).isEqualTo("ARRIVED");
            assertThat(row.getWaitMinutes()).isBetween(50, 51);
        }

        @Test
        @DisplayName("QA r117: a booked visit being seen is not waiting")
        void aBookedVisitBeingSeenDoesNotWait() {
            Appointment appt = makeAppointment(AppointmentStatus.CONFIRMED);
            Encounter visit = makeEncounter(EncounterStatus.IN_PROGRESS, appt);
            lenient().when(visit.getArrivalTimestamp()).thenReturn(LocalDateTime.now().minusMinutes(50));
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(visit));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            assertThat(service.getQueue(today, hospitalId, "ALL", null, null).get(0).getWaitMinutes()).isZero();
        }

        @Test
        @DisplayName("round 13: an appointment whose visit was left without being seen reads LEFT_WITHOUT_BEING_SEEN, not the appointment's CANCELLED")
        void anAppointmentLeftWithoutBeingSeen() {
            Appointment appt = makeAppointment(AppointmentStatus.CANCELLED);
            Encounter visit = makeEncounter(EncounterStatus.LEFT_WITHOUT_BEING_SEEN, appt);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(List.of(visit));
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "ALL", null, null);

            assertThat(result).extracting(ReceptionQueueItemDTO::getStatus)
                .containsExactly("LEFT_WITHOUT_BEING_SEEN");
        }

        @Test
        @DisplayName("walk-in hasInsuranceIssue is true when patient has no insurance")
        void walkInInsuranceFlagSet() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            Encounter walkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            lenient().when(walkIn.getHospital()).thenReturn(hospital);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));
            // No insurance → detectInsuranceIssue returns true
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.existsOutstandingBalance(patientId, hospitalId)).thenReturn(false);

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, null, null, null);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).isHasInsuranceIssue()).isTrue();
            assertThat(result.get(0).getInsuranceIssueType()).as("R116-P1-09").isEqualTo("MISSING_INSURANCE");
            assertThat(result.get(0).isHasOutstandingBalance()).isFalse();
        }

        @Test
        @DisplayName("walk-in hasOutstandingBalance is true when existsOutstandingBalance returns true")
        void walkInOutstandingBalanceFlagSet() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            Encounter walkIn = makeWalkInEncounter(EncounterStatus.ARRIVED);
            lenient().when(walkIn.getHospital()).thenReturn(hospital);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));
            PatientInsurance activeIns = mock(PatientInsurance.class);
            lenient().when(activeIns.isPrimary()).thenReturn(true);
            lenient().when(activeIns.getExpirationDate()).thenReturn(null);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(activeIns));
            when(invoiceRepo.existsOutstandingBalance(patientId, hospitalId)).thenReturn(true);

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, null, null, null);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).isHasInsuranceIssue()).isFalse();
            assertThat(result.get(0).getInsuranceIssueType()).isNull();
            assertThat(result.get(0).isHasOutstandingBalance()).isTrue();
        }

        @Test
        @DisplayName("QA D4236 (r81): each row says what the patient owes and on which invoice")
        void eachRowNamesTheAmountAndTheInvoice() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(any(), eq(hospitalId)))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.existsOutstandingBalance(any(), eq(hospitalId))).thenReturn(true);
            BillingInvoice newer = mock(BillingInvoice.class);
            when(newer.getStatus()).thenReturn(InvoiceStatus.SENT);
            when(newer.getTotalAmount()).thenReturn(new BigDecimal("2500.00"));
            when(newer.getAmountPaid()).thenReturn(BigDecimal.ZERO);
            when(newer.getInvoiceNumber()).thenReturn("TWP-2026-000060");
            BillingInvoice older = mock(BillingInvoice.class);
            when(older.getStatus()).thenReturn(InvoiceStatus.PARTIALLY_PAID);
            when(older.getTotalAmount()).thenReturn(new BigDecimal("3000.00"));
            when(older.getAmountPaid()).thenReturn(new BigDecimal("1800.00"));
            when(older.getInvoiceNumber()).thenReturn("TWP-2026-000057");
            BillingInvoice paid = mock(BillingInvoice.class);
            when(paid.getStatus()).thenReturn(InvoiceStatus.PAID);
            when(invoiceRepo.findByPatient_IdAndHospital_Id(any(), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(List.of(newer, paid, older)));

            ReceptionQueueItemDTO row = service.getPaymentsPending(today, hospitalId).get(0);

            assertThat(row.getBalanceDue()).isEqualByComparingTo("3700");
            assertThat(row.getOpenInvoiceCount()).isEqualTo(2);
            assertThat(row.getOldestOpenInvoiceNumber()).isEqualTo("TWP-2026-000057");
        }

        @Test
        @DisplayName("walk-in IN_PROGRESS computed as IN_PROGRESS")
        void walkInInProgressStatus() {
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(Collections.emptyList());
            Encounter walkIn = makeWalkInEncounter(EncounterStatus.IN_PROGRESS);
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(List.of(walkIn));
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "ALL", null, null);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getStatus()).isEqualTo("IN_PROGRESS");
        }

        @Test
        @DisplayName("filters by provider")
        void filtersByProvider() {
            UUID providerId = UUID.randomUUID();
            Staff staff = mock(Staff.class);
            when(staff.getId()).thenReturn(providerId);

            Appointment withProvider = makeAppointment(AppointmentStatus.SCHEDULED);
            when(withProvider.getStaff()).thenReturn(staff);
            Appointment noProvider = makeAppointment(AppointmentStatus.SCHEDULED);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(withProvider, noProvider));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            List<ReceptionQueueItemDTO> result = service.getQueue(today, hospitalId, "ALL", null, providerId);

            assertThat(result).hasSize(1);
        }
    }

    // ── getPatientSnapshot ───────────────────────────────────────────────────

    @Nested
    @DisplayName("getPatientSnapshot()")
    class GetPatientSnapshot {

        @Test
        @DisplayName("QA D4284: in global view (no hospital) the snapshot is refused with « select a hospital », not a 500")
        void globalViewIsRefusedNotA500() {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getPatientSnapshot(patientId, null))
                .isInstanceOf(com.example.hms.exception.HospitalScopeRefusedException.class)
                .extracting("reason").isEqualTo(com.example.hms.exception.HospitalScopeRefusedException.GLOBAL_VIEW);
            org.mockito.Mockito.verifyNoInteractions(patientRepo, insuranceRepo, invoiceRepo);
        }

        @Test
        @DisplayName("returns snapshot with billing and insurance info")
        void returnsSnapshot() {
            patient.setHospitalRegistrations(Collections.emptySet());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getFullName()).isEqualTo("John Doe");
            assertThat(result.getPatientId()).isEqualTo(patientId);
            assertThat(result.getAlerts().isMissingInsurance()).isTrue();
        }

        @Test
        @DisplayName("QA D4221: an emergency checked in at night is suggested the emergency night tariff the invoice bills")
        void theDeskSuggestsTheTariffTheInvoiceBills_D4221() {
            patient.setHospitalRegistrations(Collections.emptySet());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));
            com.example.hms.model.Department emergency = new com.example.hms.model.Department();
            emergency.setName("Urgences");
            Hospital here = new Hospital();
            here.setId(hospitalId);
            Appointment appointment = new Appointment();
            appointment.setId(UUID.randomUUID());
            appointment.setHospital(here);
            appointment.setPatient(patient);
            appointment.setDepartment(emergency);
            when(appointmentRepo.findById(appointment.getId())).thenReturn(Optional.of(appointment));

            com.example.hms.service.billing.TariffResolver tariffs =
                    mock(com.example.hms.service.billing.TariffResolver.class);
            when(tariffs.businessTimeOf(any())).thenReturn(java.time.LocalDateTime.of(2026, 11, 26, 23, 30));
            when(tariffs.peek(eq(hospitalId), any(), any(), any())).thenReturn(Optional.empty());
            when(tariffs.peek(eq(hospitalId), any(), eq("CONSULTATION_DEFAULT"), any())).thenReturn(Optional.of(
                    new com.example.hms.service.billing.TariffResolver.Tariff(UUID.randomUUID(), UUID.randomUUID(),
                            "Consultation", new java.math.BigDecimal("2000"))));
            when(tariffs.peek(eq(hospitalId), any(), eq("CONSULTATION_EMERGENCY_NIGHT"), any())).thenReturn(Optional.of(
                    new com.example.hms.service.billing.TariffResolver.Tariff(UUID.randomUUID(), UUID.randomUUID(),
                            "Urgence de nuit", new java.math.BigDecimal("7500"))));
            com.example.hms.service.billing.InvoiceCoverageService coverage =
                    mock(com.example.hms.service.billing.InvoiceCoverageService.class);
            when(coverage.quote(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
            service.setTariffResolver(tariffs);
            service.setInvoiceCoverage(coverage);

            FrontDeskPatientSnapshotDTO atNight = service.getPatientSnapshot(patientId, hospitalId, appointment.getId());

            assertThat(atNight.getInsurance().getConsultationFee()).isEqualByComparingTo("7500");
            assertThat(atNight.getInsurance().getConsultationLabel()).isEqualTo("Urgence de nuit");
            assertThat(atNight.getInsurance().getSuggestedCopay()).isEqualByComparingTo("7500");
            // Without the appointment (or one of another hospital) the general consultation is suggested.
            assertThat(service.getPatientSnapshot(patientId, hospitalId).getInsurance().getConsultationFee())
                    .isEqualByComparingTo("2000");
            here.setId(UUID.randomUUID());
            assertThat(service.getPatientSnapshot(patientId, hospitalId, appointment.getId()).getInsurance()
                    .getConsultationFee()).isEqualByComparingTo("2000");
        }

        @Test
        @DisplayName("throws when patient not found")
        void throwsWhenNotFound() {
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getPatientSnapshot(patientId, hospitalId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("QA D3150: the verification names the verifier, never their login")
        void theVerificationNamesTheVerifier() {
            patient.setHospitalRegistrations(Collections.emptySet());
            PatientInsurance verified = mock(PatientInsurance.class);
            when(verified.isPrimary()).thenReturn(true);
            when(verified.getId()).thenReturn(UUID.randomUUID());
            when(verified.getVerifiedAt()).thenReturn(java.time.LocalDateTime.of(2026, 11, 22, 2, 52));
            when(verified.getVerifiedBy()).thenReturn("Test.Receptionist.T2.r67");
            com.example.hms.model.User verifier = new com.example.hms.model.User();
            verifier.setUsername("test.receptionist.t2.r67");
            verifier.setFirstName("Awa");
            verifier.setLastName("Ouedraogo");
            when(userRepo.findByUsernameInIgnoreCase(List.of("test.receptionist.t2.r67")))
                    .thenReturn(List.of(verifier));
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(verified));
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getInsurance().getVerifiedByName()).isEqualTo("Awa Ouedraogo");
        }

        @Test
        @DisplayName("detects expired insurance")
        void detectsExpiredInsurance() {
            patient.setHospitalRegistrations(Collections.emptySet());
            PatientInsurance expired = mock(PatientInsurance.class);
            when(expired.getExpirationDate()).thenReturn(LocalDate.now().minusDays(30));
            when(expired.isPrimary()).thenReturn(true);
            when(expired.getId()).thenReturn(UUID.randomUUID());

            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(expired));
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getAlerts().isExpiredInsurance()).isTrue();
            assertThat(result.getInsurance().isExpired()).isTrue();
        }

        @Test
        @DisplayName("detects outstanding balance")
        void detectsOutstandingBalance() {
            patient.setHospitalRegistrations(Collections.emptySet());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());

            BillingInvoice inv = mock(BillingInvoice.class);
            when(inv.getStatus()).thenReturn(InvoiceStatus.SENT);
            when(inv.getTotalAmount()).thenReturn(new BigDecimal("100.00"));
            when(inv.getAmountPaid()).thenReturn(BigDecimal.ZERO);

            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(List.of(inv)));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getAlerts().isOutstandingBalance()).isTrue();
            assertThat(result.getBilling().getTotalBalanceDue()).isEqualByComparingTo("100.00");
        }

        @Test
        @DisplayName("QA D3985 (r77): an unpaid pharmacy credit « à facturer » is in the desk balance and raises the alert")
        void aPharmacyCreditStillDueIsInTheDeskBalance() {
            patient.setHospitalRegistrations(Collections.emptySet());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));
            com.example.hms.service.pharmacy.PatientPharmacyCredit credit =
                    mock(com.example.hms.service.pharmacy.PatientPharmacyCredit.class);
            when(credit.of(patientId, hospitalId)).thenReturn(
                    new com.example.hms.service.pharmacy.PatientPharmacyCredit.Due(1, new BigDecimal("1500")));
            service.setPharmacyCredit(credit);

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            // No open invoice, 1 500 F of pharmacy credit still due: the desk sees 1 500, not 0.
            assertThat(result.getBilling().getOpenInvoiceCount()).isZero();
            assertThat(result.getBilling().getInvoiceBalanceDue()).isEqualByComparingTo("0");
            assertThat(result.getBilling().getPharmacyCreditCount()).isEqualTo(1);
            assertThat(result.getBilling().getPharmacyCreditDue()).isEqualByComparingTo("1500");
            assertThat(result.getBilling().getTotalBalanceDue()).isEqualByComparingTo("1500");
            assertThat(result.getAlerts().isOutstandingBalance()).isTrue();
            assertThat(result.getAlerts().isPharmacyCreditDue()).isTrue();
        }

        @Test
        @DisplayName("resolves MRN from hospital registration")
        void resolvesMrn() {
            PatientHospitalRegistration reg = mock(PatientHospitalRegistration.class);
            Hospital regHosp = mock(Hospital.class);
            when(regHosp.getId()).thenReturn(hospitalId);
            when(reg.getHospital()).thenReturn(regHosp);
            when(reg.getMrn()).thenReturn("MRN-001");
            patient.setHospitalRegistrations(Set.of(reg));

            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getMrn()).isEqualTo("MRN-001");
        }

        @Test
        @DisplayName("incomplete demographics when phone or address missing")
        void detectsIncompleteDemographics() {
            patient.setPhoneNumberPrimary(null);
            patient.setHospitalRegistrations(Collections.emptySet());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                    .thenReturn(new PageImpl<>(Collections.emptyList()));

            FrontDeskPatientSnapshotDTO result = service.getPatientSnapshot(patientId, hospitalId);

            assertThat(result.getAlerts().isIncompleteDemographics()).isTrue();
        }
    }

    // ── getInsuranceIssues ───────────────────────────────────────────────────

    @Nested
    @DisplayName("getInsuranceIssues()")
    class GetInsuranceIssues {

        @Test
        @DisplayName("reports MISSING_INSURANCE for patient with no insurance")
        void reportsMissingInsurance() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());

            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);

            assertThat(issues).hasSize(1);
            assertThat(issues.get(0).getIssueType()).isEqualTo("MISSING_INSURANCE");
        }

        @Test
        @DisplayName("QA R97-01: a patient who declared they pay for their own care leaves the worklist and the queue flag")
        void aSelfPayPatientIsNoInsuranceProblem() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(Collections.emptyList());
            com.example.hms.model.PatientHospitalRegistration registration =
                    new com.example.hms.model.PatientHospitalRegistration();
            when(registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId))
                    .thenReturn(Optional.of(registration));

            // Not declared: counted, as before.
            assertThat(service.getInsuranceIssues(today, hospitalId)).hasSize(1);

            service.declareSelfPay(patientId, hospitalId, "desk1");

            assertThat(registration.getSelfPayDeclaredAt()).isNotNull();
            assertThat(service.getInsuranceIssues(today, hospitalId)).isEmpty();
            assertThat(service.getQueue(today, hospitalId, "ALL", null, null))
                    .isNotEmpty().allSatisfy(row -> assertThat(row.isHasInsuranceIssue()).isFalse());
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEntityType()).isEqualTo("PATIENT");
            assertThat(audit.getValue().getResourceId()).isEqualTo(patientId.toString());
            assertThat(audit.getValue().getUserName()).isEqualTo("desk1");

            // Reversible: withdrawn, the patient is listed again, and the withdrawal is audited too.
            service.withdrawSelfPay(patientId, hospitalId, "desk1");

            assertThat(registration.getSelfPayDeclaredAt()).isNull();
            assertThat(service.getInsuranceIssues(today, hospitalId)).hasSize(1);
            verify(auditEventLogService, org.mockito.Mockito.times(2)).logEvent(any());
        }

        @Test
        @DisplayName("QA R97-01: self-pay is refused next to a coverage in force, which is billed")
        void selfPayIsRefusedNextToACoverageInForce() {
            PatientInsurance inForce = new PatientInsurance();
            inForce.setEffectiveDate(LocalDate.now().minusDays(10));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(inForce));
            when(registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId))
                    .thenReturn(Optional.of(new com.example.hms.model.PatientHospitalRegistration()));

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.declareSelfPay(patientId, hospitalId, "desk1"))
                    .extracting("messageKey").isEqualTo("reception.selfPay.coverageInForce");
            verify(auditEventLogService, never()).logEvent(any());
        }

        @Test
        @DisplayName("QA R97-01: a declaration a later coverage replaced is written anew when the desk declares again")
        void aReplacedDeclarationIsDeclaredAgain() {
            LocalDateTime first = LocalDateTime.now().minusMonths(11);
            com.example.hms.model.PatientHospitalRegistration registration =
                    new com.example.hms.model.PatientHospitalRegistration();
            registration.setSelfPayDeclaredAt(first);
            PatientInsurance lapsed = new PatientInsurance();
            lapsed.setEffectiveDate(LocalDate.now().minusMonths(9));
            lapsed.setExpirationDate(LocalDate.now().minusDays(1));
            lapsed.setCreatedAt(first.plusMonths(2));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(lapsed));
            when(registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId))
                    .thenReturn(Optional.of(registration));

            service.declareSelfPay(patientId, hospitalId, "desk1");

            assertThat(registration.getSelfPayDeclaredAt()).isAfter(first.plusMonths(2));
            verify(registrationRepo).save(registration);
            verify(auditEventLogService).logEvent(any());
        }

        @Test
        @DisplayName("reports EXPIRED_INSURANCE when all insurances expired")
        void reportsExpiredInsurance() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));

            PatientInsurance expired = mock(PatientInsurance.class);
            when(expired.getExpirationDate()).thenReturn(LocalDate.now().minusDays(10));
            when(expired.isPrimary()).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(expired));

            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);

            assertThat(issues).hasSize(1);
            assertThat(issues.get(0).getIssueType()).isEqualTo("EXPIRED_INSURANCE");
        }

        @Test
        @DisplayName("QA D3250: reports NO_PRIMARY when SEVERAL coverages are in force and none is primary")
        void reportsNoPrimary() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));

            PatientInsurance one = new PatientInsurance();
            one.setId(UUID.randomUUID());
            PatientInsurance two = new PatientInsurance();
            two.setId(UUID.randomUUID());
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(one, two));

            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);

            assertThat(issues).hasSize(1);
            assertThat(issues.get(0).getIssueType()).isEqualTo("NO_PRIMARY");
        }

        @Test
        @DisplayName("QA D3250 (r70): a patient's ONLY coverage in force, never ticked primary, is no insurance issue")
        void d3250_theOnlyCoverageInForceIsNoIssue() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));

            PatientInsurance only = new PatientInsurance();
            only.setId(UUID.randomUUID());
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(only));

            assertThat(service.getInsuranceIssues(today, hospitalId)).isEmpty();
        }

        @Test
        @DisplayName("skips cancelled and no-show appointments")
        void skipsCancelledAndNoShow() {
            Appointment cancelled = makeAppointment(AppointmentStatus.CANCELLED);
            Appointment noShow = makeAppointment(AppointmentStatus.NO_SHOW);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(cancelled, noShow));

            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);

            assertThat(issues).isEmpty();
        }

        @Test
        @DisplayName("no issues when patient has active primary insurance")
        void noIssuesWhenHealthy() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));

            PatientInsurance good = mock(PatientInsurance.class);
            when(good.getExpirationDate()).thenReturn(null);
            when(good.isPrimary()).thenReturn(true);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                    .thenReturn(List.of(good));

            List<InsuranceIssueDTO> issues = service.getInsuranceIssues(today, hospitalId);

            assertThat(issues).isEmpty();
        }
    }

    // ── getPaymentsPending ───────────────────────────────────────────────────

    @Nested
    @DisplayName("getPaymentsPending()")
    class GetPaymentsPending {

        @Test
        @DisplayName("returns only items with outstanding balance")
        void returnsItemsWithBalance() {
            Appointment appt = makeAppointment(AppointmentStatus.SCHEDULED);
            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(appt));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(any(), eq(hospitalId)))
                    .thenReturn(Collections.emptyList());

            when(invoiceRepo.existsOutstandingBalance(any(), eq(hospitalId))).thenReturn(true);

            List<ReceptionQueueItemDTO> result = service.getPaymentsPending(today, hospitalId);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).isHasOutstandingBalance()).isTrue();
        }
    }

    // ── getFlowBoard ─────────────────────────────────────────────────────────

    @Nested
    @DisplayName("getFlowBoard()")
    class GetFlowBoard {

        @Test
        @DisplayName("groups items by status into flow board lanes")
        void groupsByStatus() {
            Appointment scheduled = makeAppointment(AppointmentStatus.SCHEDULED);
            Appointment noShow = makeAppointment(AppointmentStatus.NO_SHOW);

            when(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, today))
                    .thenReturn(List.of(scheduled, noShow));
            when(encounterRepo.findByAppointmentIdIn(any())).thenReturn(Collections.emptyList());
            when(encounterRepo.findWalkInsForHospitalAndPeriod(eq(hospitalId), any(), any()))
                    .thenReturn(Collections.emptyList());
            stubEmptyInsuranceAndInvoices();

            FlowBoardDTO result = service.getFlowBoard(today, hospitalId, null);

            assertThat(result.getScheduled()).hasSize(1);
            assertThat(result.getNoShow()).hasSize(1);
        }
    }

    // ── getDuplicateCandidates ───────────────────────────────────────────────

    @Nested
    @DisplayName("getDuplicateCandidates()")
    class GetDuplicateCandidates {

        @Test
        @DisplayName("returns candidates with confidence score >= 40")
        void returnsHighConfidenceCandidates() {
            Patient p = new Patient();
            p.setId(UUID.randomUUID());
            p.setFirstName("John");
            p.setLastName("Doe");
            p.setDateOfBirth(LocalDate.of(1985, 3, 15));
            p.setPhoneNumberPrimary("555-1234");
            p.setHospitalRegistrations(Collections.emptySet());

            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(p)));

            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "John Doe", "1985-03-15", "555-1234", hospitalId);

            assertThat(result).isNotEmpty();
            assertThat(result.get(0).getConfidenceScore()).isGreaterThanOrEqualTo(40);
        }

        @Test
        @DisplayName("filters out candidates below score 40")
        void filtersLowScore() {
            Patient p = new Patient();
            p.setId(UUID.randomUUID());
            p.setFirstName("Alice");
            p.setLastName("Wonder");
            p.setHospitalRegistrations(Collections.emptySet());

            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(p)));

            // Search with completely different criteria: score = 0
            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "XYZ NOMATCH", null, null, hospitalId);

            assertThat(result).isEmpty();
        }

        private Patient registered(String first, String last, LocalDate dob, String phone, boolean here) {
            Patient p = new Patient();
            p.setId(UUID.randomUUID());
            p.setFirstName(first);
            p.setLastName(last);
            p.setDateOfBirth(dob);
            p.setPhoneNumberPrimary(phone);
            p.setActive(true);
            com.example.hms.model.PatientHospitalRegistration r = new com.example.hms.model.PatientHospitalRegistration();
            com.example.hms.model.Hospital h = new com.example.hms.model.Hospital();
            h.setId(here ? hospitalId : UUID.randomUUID());
            r.setHospital(h);
            r.setActive(true);
            r.setMrn("CHW1444");
            p.setHospitalRegistrations(new java.util.HashSet<>(Set.of(r)));
            return p;
        }

        @Test
        @DisplayName("QA D924: the phone does not filter; name and DOB find the record whatever phone is typed")
        void aDifferentPhoneStillFindsTheRecord() {
            Patient fatimata = registered("Fatimata", "Zongo", LocalDate.of(1991, 7, 22), "+22670161000", true);
            when(patientRepo.searchPatientsExtended(any(), eq("%zongo fatimata%"), isNull(), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(fatimata)));
            // Round 8: the same-name-and-DOB source finds her too (counted once).
            when(patientRepo.searchPatientsExtended(any(), eq("%zongo fatimata%"), eq("1991-07-22"), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(fatimata)));
            when(patientRepo.findAllByPhoneSubscriberAtHospital(eq("%70161099"), any(), any())).thenReturn(List.of());

            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "Zongo Fatimata", "1991-07-22", "+22670161099", hospitalId);

            assertThat(result).singleElement().satisfies(c -> {
                assertThat(c.getPatientId()).isEqualTo(fatimata.getId());
                assertThat(c.getConfidenceScore()).isEqualTo(80);
                assertThat(c.getMrn()).isEqualTo("CHW1444");
            });
        }

        @Test
        @DisplayName("QA D924/D942: the same subscriber, however written, scores; a shared number alone is not a duplicate")
        void theSameSubscriberScores() {
            Patient same = registered("Aïcha", "Kaboré", LocalDate.of(1991, 7, 22), "70 16 10 99", true);
            Patient sharedPhoneOnly = registered("Issa", "Kaboré", LocalDate.of(2015, 1, 1), "70161099", true);
            // A patient registered elsewhere is excluded by the hospital-scoped query itself.
            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of()));
            when(patientRepo.findAllByPhoneSubscriberAtHospital(eq("%70161099"), eq(hospitalId), any()))
                    .thenReturn(List.of(same, sharedPhoneOnly));

            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "Aicha Kabore", "1991-07-22", "+22670161099", hospitalId);

            assertThat(result).singleElement().satisfies(c -> {
                assertThat(c.getPatientId()).isEqualTo(same.getId());
                assertThat(c.getConfidenceScore()).isEqualTo(100);
            });
        }

        @Test
        @DisplayName("a record of another organisation: the phone typed neither finds nor ranks it, right or wrong")
        void thePhoneSaysNothingOfAnotherOrganisationsRecord() {
            LocalDate born = LocalDate.of(1991, 7, 22);
            Patient named = registered("Aïcha", "Kaboré", born, "70161099", true);
            Patient found = registered("Aicha", "Kabre", born, "70161099", true);
            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(named)));
            when(patientRepo.findAllByPhoneSubscriberAtHospital(any(), eq(hospitalId), any())).thenReturn(List.of());
            when(patientRepo.findAllByPhoneSubscriberAtHospital(eq("%70161099"), eq(hospitalId), any()))
                    .thenReturn(List.of(named, found));
            when(organisationBoundary.foreignAmong(any(), eq(hospitalId)))
                    .thenReturn(Set.of(named.getId(), found.getId()));

            List<DuplicateCandidateDTO> right =
                service.getDuplicateCandidates("Aicha Kabore", "1991-07-22", "+22670161099", hospitalId);
            List<DuplicateCandidateDTO> wrong =
                service.getDuplicateCandidates("Aicha Kabore", "1991-07-22", "+22670161000", hospitalId);

            assertThat(right).usingRecursiveComparison().isEqualTo(wrong);
            assertThat(right).singleElement().satisfies(c -> {
                assertThat(c.getPatientId()).isEqualTo(named.getId());
                assertThat(c.getConfidenceScore()).isEqualTo(80);
            });
        }

        @Test
        @DisplayName("review: a transposed date of birth does not hide a same-name record (the name is its own source)")
        void aTransposedDobStillFindsTheName() {
            Patient aicha = registered("Aïcha", "Kaboré", LocalDate.of(2019, 3, 4), "76000001", true);
            when(patientRepo.searchPatientsExtended(any(), eq("%aicha kabore%"), isNull(), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(aicha)));
            // The transposed date matches no one.
            when(patientRepo.searchPatientsExtended(any(), eq("%aicha kabore%"), eq("2019-04-03"), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of()));

            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "Aicha Kabore", "2019-04-03", "76999999", hospitalId);

            assertThat(result).singleElement().satisfies(c -> {
                assertThat(c.getPatientId()).isEqualTo(aicha.getId());
                assertThat(c.getConfidenceScore()).isEqualTo(50);
            });
        }

        @Test
        @DisplayName("QA D2520 (r65): one space or one letter off, born that day, is offered as a possible duplicate")
        void aNearSpellingBornThatDayIsOffered_D2520() {
            Patient awa = registered("Awa", "TestDiallo", LocalDate.of(1991, 5, 3), "70000001", true);
            Patient other = registered("Issa", "Ouedraogo", LocalDate.of(1991, 5, 3), "70000002", true);
            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of()));
            when(patientRepo.findActiveBornBetweenAtHospital(eq(LocalDate.of(1991, 5, 2)), eq(LocalDate.of(1991, 5, 4)),
                    eq(hospitalId), any()))
                    .thenReturn(List.of(awa, other));

            for (String typed : new String[] {"Awa Test Diallo", "Awa TestDyallo", "Awa TestDialo"}) {
                List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(typed, "1991-05-03", "76999999",
                        hospitalId);
                assertThat(result).as(typed).singleElement().satisfies(c -> {
                    assertThat(c.getPatientId()).isEqualTo(awa.getId());
                    assertThat(c.getConfidenceScore()).isEqualTo(65);
                });
            }
        }

        @Test
        @DisplayName("C-P1: same family and DOB is offered even outside the general birth-date candidate page")
        void sameFamilyAndBirthDateAreTargetedWithoutSilentMerge() {
            Patient awa = registered("Awa", "Kaboré-Sawadogo", LocalDate.of(1991, 5, 3), "70000001", true);
            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of()));
            when(patientRepo.findActiveFamilyBornAtHospital(any(), eq(LocalDate.of(1991, 5, 3)), eq(hospitalId), any()))
                    .thenReturn(List.of(awa));
            for (String typed : new String[] {"Ibrahim Kabore Sawadogo", "Kabore-Sawadogo Ibrahim"}) {
                assertThat(service.getDuplicateCandidates(typed, "1991-05-03", null, hospitalId))
                    .singleElement().satisfies(candidate -> {
                        assertThat(candidate.getPatientId()).isEqualTo(awa.getId());
                        assertThat(candidate.getConfidenceScore()).isEqualTo(45);
                    });
            }
            verify(patientRepo, never()).save(any());
        }

        @Test
        @DisplayName("QA D2520: a near spelling born a day off is offered; one born a week off, or with no date typed, is not")
        void aNearSpellingADayOffIsOffered_D2520() {
            Patient awa = registered("Awa", "TestDiallo", LocalDate.of(1991, 5, 3), "70000001", true);
            when(patientRepo.searchPatientsExtended(any(), any(), any(), any(), any(), eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of()));
            when(patientRepo.findActiveBornBetweenAtHospital(eq(LocalDate.of(1991, 5, 3)), eq(LocalDate.of(1991, 5, 5)),
                    eq(hospitalId), any()))
                    .thenReturn(List.of(awa));

            assertThat(service.getDuplicateCandidates("Aoua TestDiallo", "04/05/1991", null, hospitalId))
                    .singleElement().satisfies(c -> assertThat(c.getConfidenceScore()).isEqualTo(50));
            // No date typed: no near-spelling source at all (a near name alone is never a duplicate).
            assertThat(service.getDuplicateCandidates("Aoua TestDiallo", null, null, hospitalId)).isEmpty();
            verify(patientRepo, times(1)).findActiveBornBetweenAtHospital(any(), any(), any(), any());
        }

        @Test
        @DisplayName("review round 8: a common name does not push the same-name-and-DOB record out of the capped page")
        void aCommonNameDoesNotHideTheSameBirthDate() {
            Patient target = registered("Adama", "Ouedraogo", LocalDate.of(1990, 5, 1), "70000001", true);
            List<Patient> namesakes = new java.util.ArrayList<>();
            for (int i = 0; i < 20; i++) {
                namesakes.add(registered("Adama", "Ouedraogo", LocalDate.of(1980, 1, 1).plusDays(i), "7100000" + (i % 10), true));
            }
            // The name-only page is full of namesakes born on other days.
            when(patientRepo.searchPatientsExtended(any(), eq("%ouedraogo adama%"), isNull(), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(namesakes));
            when(patientRepo.searchPatientsExtended(any(), eq("%ouedraogo adama%"), eq("1990-05-01"), isNull(), any(),
                    eq(hospitalId), eq(true), any()))
                    .thenReturn(new PageImpl<>(List.of(target)));

            List<DuplicateCandidateDTO> result = service.getDuplicateCandidates(
                    "Ouedraogo Adama", "1990-05-01", "76999999", hospitalId);

            assertThat(result).first().satisfies(c -> {
                assertThat(c.getPatientId()).isEqualTo(target.getId());
                assertThat(c.getConfidenceScore()).isEqualTo(80);
            });
        }

        @Test
        @DisplayName("review: no hospital, no scope: the duplicate check asks nothing")
        void noHospitalNoCheck() {
            assertThat(service.getDuplicateCandidates("Aicha", "1991-07-22", "+22670161099", null)).isEmpty();
            verify(patientRepo, never()).findAllByPhoneSubscriberAtHospital(any(), any(), any());
        }

        @Test
        @DisplayName("no name, no DOB and a short phone ask nothing")
        void nothingToAsk() {
            assertThat(service.getDuplicateCandidates(null, " ", "12", hospitalId)).isEmpty();
            verify(patientRepo, never()).findAllByPhoneSubscriberAtHospital(any(), any(), any());
        }
    }

    // ── addToWaitlist ────────────────────────────────────────────────────────

    @Nested
    @DisplayName("addToWaitlist()")
    class AddToWaitlist {

        @Test
        @DisplayName("creates a waitlist entry and returns response")
        void createsEntry() {
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            req.setPreferredProviderId(null);
            req.setRequestedDateFrom(today);
            req.setRequestedDateTo(today.plusDays(7));
            req.setReason("Follow-up needed");

            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.of(department));
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);

            AppointmentWaitlist saved = mock(AppointmentWaitlist.class);
            when(saved.getId()).thenReturn(UUID.randomUUID());
            when(saved.getHospital()).thenReturn(hospital);
            when(saved.getDepartment()).thenReturn(department);
            when(saved.getPatient()).thenReturn(patient);
            when(saved.getPreferredProvider()).thenReturn(null);
            when(saved.getStatus()).thenReturn("WAITING");
            when(saved.getPriority()).thenReturn("ROUTINE");
            when(saved.getReason()).thenReturn("Follow-up needed");
            when(saved.getRequestedDateFrom()).thenReturn(today);
            when(saved.getRequestedDateTo()).thenReturn(today.plusDays(7));
            patient.setHospitalRegistrations(Collections.emptySet());

            when(waitlistRepo.save(any())).thenReturn(saved);

            WaitlistEntryResponseDTO result = service.addToWaitlist(req, hospitalId, "receptionist1");

            assertThat(result.getStatus()).isEqualTo("WAITING");
            assertThat(result.getPatientName()).isEqualTo("John Doe");
            verify(waitlistRepo).save(any(AppointmentWaitlist.class));
        }

        @Test
        @DisplayName("throws when hospital not found")
        void throwsWhenHospitalNotFound() {
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "user"))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("waitlists a patient whose first hospital is elsewhere")
        void waitlistsACrossRegisteredPatient() {
            // Same trap as the snapshot: the scoped findById filters on
            // Patient.hospital_id — the hospital the patient was FIRST
            // registered at — so this patient was previously unwaitlistable.
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.of(department));
            when(patientRepo.findById(patientId)).thenReturn(Optional.empty());
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId))
                    .thenReturn(true);
            when(waitlistRepo.save(any(AppointmentWaitlist.class)))
                    .thenAnswer(i -> i.getArgument(0));

            assertThatCode(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .doesNotThrowAnyException();
        }

        /** r81: a preferred clinician, or a department, of another hospital answers as an unknown id. */
        @Test
        @DisplayName("refuses a preferred clinician or a department of another hospital as unknown")
        void refusesAnotherHospitalsClinicianOrDepartment() {
            Hospital other = mock(Hospital.class);
            when(other.getId()).thenReturn(UUID.randomUUID());
            Staff foreignClinician = mock(Staff.class);
            when(foreignClinician.getHospital()).thenReturn(other);
            UUID clinicianId = UUID.randomUUID();
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            req.setPreferredProviderId(clinicianId);
            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.of(department));
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepo.findById(clinicianId)).thenReturn(Optional.of(foreignClinician));

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "user"))
                    .isInstanceOf(ResourceNotFoundException.class);

            Department foreignDepartment = mock(Department.class);
            when(foreignDepartment.getHospital()).thenReturn(other);
            UUID foreignDepartmentId = UUID.randomUUID();
            when(departmentRepo.findById(foreignDepartmentId)).thenReturn(Optional.of(foreignDepartment));
            WaitlistEntryRequestDTO elsewhere = new WaitlistEntryRequestDTO();
            elsewhere.setDepartmentId(foreignDepartmentId);
            elsewhere.setPatientId(patientId);
            assertThatThrownBy(() -> service.addToWaitlist(elsewhere, hospitalId, "user"))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(waitlistRepo, never()).save(any(AppointmentWaitlist.class));
        }

        @Test
        @DisplayName("refuses a patient not registered at this hospital")
        void refusesAnUnregisteredPatient() {
            // Dropping the scope filter moves access control into this
            // method. Without this check the unscoped lookup would let any
            // hospital waitlist any patient by id.
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.of(department));
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId))
                    .thenReturn(false);

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "user"))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(waitlistRepo, never()).save(any(AppointmentWaitlist.class));
        }

        private WaitlistEntryRequestDTO aRequest() {
            WaitlistEntryRequestDTO req = new WaitlistEntryRequestDTO();
            req.setDepartmentId(departmentId);
            req.setPatientId(patientId);
            when(hospitalRepo.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.of(department));
            when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(waitlistRepo.save(any(AppointmentWaitlist.class))).thenAnswer(i -> i.getArgument(0));
            return req;
        }

        @Test
        @DisplayName("QA D4225: a department that is not one of this hospital's is « not found », and nothing is saved")
        void qaD4225_refusesADepartmentOfAnotherHospital() {
            WaitlistEntryRequestDTO req = aRequest();
            Hospital elsewhere = mock(Hospital.class);
            when(elsewhere.getId()).thenReturn(UUID.randomUUID());
            when(department.getHospital()).thenReturn(elsewhere);

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .extracting("messageKey").isEqualTo("department.notFound");
            verify(waitlistRepo, never()).save(any(AppointmentWaitlist.class));
        }

        @Test
        @DisplayName("QA D4225: the refusal is the same for an id that exists nowhere")
        void qaD4225_anUnknownDepartmentReadsTheSame() {
            WaitlistEntryRequestDTO req = aRequest();
            when(departmentRepo.findById(departmentId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .extracting("messageKey").isEqualTo("department.notFound");
        }

        @Test
        @DisplayName("QA D4225: a preferred clinician who is unknown, inactive or of another hospital is refused")
        void qaD4225_refusesAClinicianWhoIsNotOnThisHospitalsStaff() {
            WaitlistEntryRequestDTO req = aRequest();
            UUID unknown = UUID.randomUUID();
            req.setPreferredProviderId(unknown);
            when(staffRepo.findByIdAndActiveTrue(unknown)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .extracting("messageKey").isEqualTo("provider.notFound");

            UUID foreign = UUID.randomUUID();
            req.setPreferredProviderId(foreign);
            Staff outsider = mock(Staff.class);
            Hospital elsewhere = mock(Hospital.class);
            when(elsewhere.getId()).thenReturn(UUID.randomUUID());
            when(outsider.getHospital()).thenReturn(elsewhere);
            when(staffRepo.findByIdAndActiveTrue(foreign)).thenReturn(Optional.of(outsider));

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .extracting("messageKey").isEqualTo("provider.notFound");
            verify(waitlistRepo, never()).save(any(AppointmentWaitlist.class));
        }

        @Test
        @DisplayName("QA D4225: a clinician of this hospital's staff is kept on the entry")
        void qaD4225_keepsAClinicianOfThisHospital() {
            WaitlistEntryRequestDTO req = aRequest();
            UUID staffId = UUID.randomUUID();
            req.setPreferredProviderId(staffId);
            Staff clinician = mock(Staff.class);
            when(clinician.getHospital()).thenReturn(hospital);
            when(clinician.isActive()).thenReturn(true);
            when(staffRepo.findByIdAndActiveTrue(staffId)).thenReturn(Optional.of(clinician));
            org.mockito.ArgumentCaptor<AppointmentWaitlist> saved =
                org.mockito.ArgumentCaptor.forClass(AppointmentWaitlist.class);

            assertThatCode(() -> service.addToWaitlist(req, hospitalId, "receptionist1")).doesNotThrowAnyException();

            verify(waitlistRepo).save(saved.capture());
            assertThat(saved.getValue().getPreferredProvider()).isSameAs(clinician);
        }

        @Test
        @DisplayName("QA D4229: a patient already waiting for a department is not added to it twice")
        void qaD4229_refusesASecondOpenRequestForTheSameDepartment() {
            WaitlistEntryRequestDTO req = aRequest();
            when(waitlistRepo.existsByHospital_IdAndPatient_IdAndDepartment_IdAndStatusIn(
                    hospitalId, patientId, departmentId, List.of("WAITING", "OFFERED"))).thenReturn(true);

            assertThatThrownBy(() -> service.addToWaitlist(req, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("waitlist.entry.alreadyOpen");
            verify(waitlistRepo, never()).save(any(AppointmentWaitlist.class));
        }
    }

    // ── getWaitlist ──────────────────────────────────────────────────────────

    @Nested
    @DisplayName("getWaitlist()")
    class GetWaitlist {

        @Test
        @DisplayName("returns filtered waitlist entries")
        void returnsEntries() {
            AppointmentWaitlist entry = mock(AppointmentWaitlist.class);
            when(entry.getId()).thenReturn(UUID.randomUUID());
            when(entry.getHospital()).thenReturn(hospital);
            when(entry.getDepartment()).thenReturn(department);
            when(entry.getPatient()).thenReturn(patient);
            when(entry.getPreferredProvider()).thenReturn(null);
            when(entry.getStatus()).thenReturn("WAITING");
            patient.setHospitalRegistrations(Collections.emptySet());

            when(waitlistRepo.findByHospitalFiltered(hospitalId, null, null))
                    .thenReturn(List.of(entry));

            List<WaitlistEntryResponseDTO> result = service.getWaitlist(hospitalId, null, null);

            assertThat(result).hasSize(1);
        }
    }

    // ── waitlist offer lifecycle (P3 #22) ────────────────────────────────────

    private AppointmentSlot offerSlot(LocalDateTime startAt) {
        // Review of #1734: the slot's practitioner works at the slot's hospital (an offer of it lapsing reopens it).
        com.example.hms.model.Staff practitioner = new com.example.hms.model.Staff();
        practitioner.setId(UUID.randomUUID());
        practitioner.setHospital(hospital);
        AppointmentSlot slot = AppointmentSlot.builder()
                .hospital(hospital)
                .staff(practitioner)
                .slotDate(startAt.toLocalDate())
                .startAt(startAt)
                .endAt(startAt.plusMinutes(30))
                .status(SlotStatus.OPEN)
                .build();
        slot.setId(UUID.randomUUID());
        lenient().when(slotRepo.findById(slot.getId())).thenReturn(Optional.of(slot));
        return slot;
    }

    private AppointmentWaitlist waitingEntry(UUID waitlistId) {
        AppointmentWaitlist entry = mock(AppointmentWaitlist.class);
        lenient().when(entry.getId()).thenReturn(waitlistId);
        lenient().when(entry.getHospital()).thenReturn(hospital);
        lenient().when(entry.getDepartment()).thenReturn(department);
        lenient().when(entry.getPatient()).thenReturn(patient);
        lenient().when(entry.getStatus()).thenReturn("WAITING");
        patient.setHospitalRegistrations(Collections.emptySet());
        lenient().when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                .thenReturn(Optional.of(entry));
        lenient().when(waitlistRepo.save(entry)).thenReturn(entry);
        return entry;
    }

    @Nested
    @DisplayName("offerWaitlistSlot()")
    class OfferWaitlistSlot {

        @Test
        @DisplayName("holds the slot, stamps the entry OFFERED and notifies the patient")
        void offersASlot() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(7));

            WaitlistEntryResponseDTO result =
                    service.offerWaitlistSlot(waitlistId, hospitalId, slot.getId(), 48);

            verify(slotInventoryService).hold(eq(slot.getId()), anyInt());
            verify(entry).setOfferedSlot(slot);
            verify(entry).setStatus("OFFERED");
            verify(entry).setOfferExpiresAt(any(LocalDateTime.class));
            verify(outreachNotifier).notifyPatient(eq(patient),
                    org.mockito.ArgumentMatchers.argThat(text -> "sms.waitlist.offer".equals(text.key())),
                    any(Locale.class), any());
            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("caps the offer expiry at the slot's start time")
        void capsExpiryAtSlotStart() {
            // A 48-hour offer on a slot six hours away must lapse when the slot
            // starts, or accepting a stale offer could book the past.
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusHours(6));

            service.offerWaitlistSlot(waitlistId, hospitalId, slot.getId(), 48);

            verify(entry).setOfferExpiresAt(slot.getStartAt());
        }

        @Test
        @DisplayName("refuses an entry that is not waiting")
        void refusesNonWaitingEntry() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            when(entry.getStatus()).thenReturn("CLOSED");
            UUID slotId = UUID.randomUUID();

            assertThatThrownBy(() -> service.offerWaitlistSlot(waitlistId, hospitalId, slotId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("waiting entry");
            verify(slotInventoryService, never()).hold(any(), anyInt());
        }

        @Test
        @DisplayName("a slot from another hospital reads as not found")
        void otherHospitalSlotIs404() {
            UUID waitlistId = UUID.randomUUID();
            waitingEntry(waitlistId);
            Hospital other = mock(Hospital.class);
            lenient().when(other.getId()).thenReturn(UUID.randomUUID());
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(7));
            slot.setHospital(other);

            UUID slotId = slot.getId();
            assertThatThrownBy(() -> service.offerWaitlistSlot(waitlistId, hospitalId, slotId, null))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("throws when waitlist entry not found")
        void throwsWhenNotFound() {
            UUID waitlistId = UUID.randomUUID();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)).thenReturn(Optional.empty());
            UUID slotId = UUID.randomUUID();

            assertThatThrownBy(() -> service.offerWaitlistSlot(waitlistId, hospitalId, slotId, null))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("acceptWaitlistOffer()")
    class AcceptWaitlistOffer {

        @Test
        @DisplayName("books the offered slot and closes the entry")
        void booksAndCloses() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(3));
            slot.setStatus(SlotStatus.HELD);
            when(entry.getStatus()).thenReturn("OFFERED");
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(entry.getOfferExpiresAt()).thenReturn(LocalDateTime.now().plusHours(12));
            when(entry.getReason()).thenReturn("Back pain");

            UUID appointmentId = UUID.randomUUID();
            when(slotInventoryService.book(slot.getId(), patientId, "Back pain"))
                    .thenReturn(AppointmentSlotDTO.builder().appointmentId(appointmentId).build());
            Appointment appointment = mock(Appointment.class);
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));

            service.acceptWaitlistOffer(waitlistId, hospitalId);

            // The offer-hold is freed first so booking can claim the slot.
            verify(slotInventoryService).release(slot.getId());
            verify(slotInventoryService).book(slot.getId(), patientId, "Back pain");
            verify(entry).setOfferedAppointment(appointment);
            verify(entry).setStatus("CLOSED");
        }

        @Test
        @DisplayName("refuses an expired offer")
        void refusesExpiredOffer() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(3));
            when(entry.getStatus()).thenReturn("OFFERED");
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(entry.getOfferExpiresAt()).thenReturn(LocalDateTime.now().minusMinutes(5));

            assertThatThrownBy(() -> service.acceptWaitlistOffer(waitlistId, hospitalId))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("expired");
            verify(slotInventoryService, never()).book(any(), any(), any());
        }

        @Test
        @DisplayName("refuses an entry with no open offer")
        void refusesWithoutOffer() {
            UUID waitlistId = UUID.randomUUID();
            waitingEntry(waitlistId);

            assertThatThrownBy(() -> service.acceptWaitlistOffer(waitlistId, hospitalId))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("no open offer");
        }
    }

    @Nested
    @DisplayName("declineWaitlistOffer()")
    class DeclineWaitlistOffer {

        @Test
        @DisplayName("frees the held slot and returns the entry to WAITING")
        void freesSlotAndRewaits() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(3));
            slot.setStatus(SlotStatus.HELD);
            slot.setHeldUntil(LocalDateTime.now().plusHours(10));
            when(entry.getStatus()).thenReturn("OFFERED");
            when(entry.getOfferedSlot()).thenReturn(slot);

            service.declineWaitlistOffer(waitlistId, hospitalId);

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
            assertThat(slot.getHeldUntil()).isNull();
            verify(entry).setStatus("WAITING");
            verify(entry).setOfferedSlot(null);
            verify(entry).setOfferExpiresAt(null);
        }

        @Test
        @DisplayName("review of #1864: declining an offer held before a leave was approved closes the slot, never reopens it")
        void aDeclinedOfferInsideAnApprovedLeaveClosesTheSlot() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = waitingEntry(waitlistId);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(3));
            slot.setStatus(SlotStatus.HELD);
            slot.setHeldUntil(LocalDateTime.now().plusHours(10));
            when(entry.getStatus()).thenReturn("OFFERED");
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(slotInventoryService.coveredByApprovedLeave(slot)).thenReturn(true);

            service.declineWaitlistOffer(waitlistId, hospitalId);

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
            assertThat(slot.getBlockedReason())
                .isEqualTo(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
            assertThat(slot.getHeldUntil()).isNull();
        }
    }

    @Nested
    @DisplayName("reconcileExpiredWaitlistOffers()")
    class ReconcileExpiredWaitlistOffers {

        @Test
        @DisplayName("returns lapsed offers to WAITING and frees their slots")
        void reconcilesLapsedOffers() {
            AppointmentWaitlist entry = waitingEntry(UUID.randomUUID());
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            slot.setStatus(SlotStatus.HELD);
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(waitlistRepo.findByStatusAndOfferExpiresAtBefore(eq("OFFERED"), any(LocalDateTime.class)))
                    .thenReturn(List.of(entry));

            assertThat(service.reconcileExpiredWaitlistOffers()).isEqualTo(1);

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
            verify(entry).setStatus("WAITING");
            verify(entry).setOfferedSlot(null);
        }

        @Test
        @DisplayName("review of #1734: a lapsed offer of a practitioner who moved to another hospital keeps the slot blocked")
        void aLapsedOfferOfAMovedPractitionerStaysBlocked() {
            AppointmentWaitlist entry = waitingEntry(UUID.randomUUID());
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            Hospital elsewhere = mock(Hospital.class);
            lenient().when(elsewhere.getId()).thenReturn(UUID.randomUUID());
            slot.getStaff().setHospital(elsewhere);
            slot.setStatus(SlotStatus.HELD);
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(waitlistRepo.findByStatusAndOfferExpiresAtBefore(eq("OFFERED"), any(LocalDateTime.class)))
                    .thenReturn(List.of(entry));

            assertThat(service.reconcileExpiredWaitlistOffers()).isEqualTo(1);

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
            assertThat(slot.getBlockedReason()).isEqualTo(StaffDeactivationEffects.BLOCKED_REASON);
            verify(entry).setStatus("WAITING");
        }

        @Test
        @DisplayName("review of #1734: a lapsed offer of a practitioner who has left keeps the slot blocked")
        void aLapsedOfferOfADeactivatedPractitionerStaysBlocked() {
            AppointmentWaitlist entry = waitingEntry(UUID.randomUUID());
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            slot.getStaff().setActive(false);
            slot.setStatus(SlotStatus.HELD);
            when(entry.getOfferedSlot()).thenReturn(slot);
            when(waitlistRepo.findByStatusAndOfferExpiresAtBefore(eq("OFFERED"), any(LocalDateTime.class)))
                    .thenReturn(List.of(entry));

            service.reconcileExpiredWaitlistOffers();

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.BLOCKED);
        }
    }

    // ── closeWaitlistEntry ───────────────────────────────────────────────────

    @Nested
    @DisplayName("closeWaitlistEntry()")
    class CloseWaitlistEntry {

        @Test
        @DisplayName("sets status to CLOSED")
        void closesEntry() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = mock(AppointmentWaitlist.class);
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            service.closeWaitlistEntry(waitlistId, hospitalId, "  Patient seen elsewhere ");

            verify(entry).setCloseReason("Patient seen elsewhere");
            verify(entry).setStatus("CLOSED");
            verify(waitlistRepo).save(entry);
        }

        @Test
        @DisplayName("QA D1157: a close without a reason is refused and nothing is written")
        void aCloseWithoutAReasonIsRefused_D1157() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = mock(AppointmentWaitlist.class);
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            for (String blank : new String[] {null, "", "   "}) {
                assertThatThrownBy(() -> service.closeWaitlistEntry(waitlistId, hospitalId, blank))
                        .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                        .extracting("messageKey").isEqualTo("waitlist.close.reasonRequired"); // QA D1267
            }
            verify(entry, never()).setStatus(org.mockito.ArgumentMatchers.anyString());
            verify(waitlistRepo, never()).save(entry);
        }

        @Test
        @DisplayName("QA D1186: a closed entry is not closed again and its reason is kept")
        void aClosedEntryIsNotClosedAgain_D1186() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentWaitlist entry = AppointmentWaitlist.builder()
                    .status("CLOSED").closeReason("Premier motif").build();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.closeWaitlistEntry(waitlistId, hospitalId, "Second motif"))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .extracting("messageKey").isEqualTo("waitlist.close.alreadyClosed");
            assertThat(entry.getCloseReason()).isEqualTo("Premier motif");
            verify(waitlistRepo, never()).save(entry);
        }

        @Test
        @DisplayName("QA D1185: closing an OFFERED entry frees the held slot and withdraws the offer")
        void closingAnOfferedEntryReleasesTheSlot_D1185() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            slot.setStatus(SlotStatus.HELD);
            slot.setHeldUntil(LocalDateTime.now().plusHours(48));
            AppointmentWaitlist entry = AppointmentWaitlist.builder()
                    .status("OFFERED").offeredSlot(slot).offerExpiresAt(LocalDateTime.now().plusHours(48)).build();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            service.closeWaitlistEntry(waitlistId, hospitalId, "Patient a trouvé un autre créneau");

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.OPEN);
            assertThat(slot.getHeldUntil()).isNull();
            verify(slotRepo).save(slot);
            assertThat(entry.getOfferedSlot()).isNull();
            assertThat(entry.getOfferExpiresAt()).isNull();
            assertThat(entry.getStatus()).isEqualTo("CLOSED");
            assertThat(entry.getCloseReason()).isEqualTo("Patient a trouvé un autre créneau");
        }

        @Test
        @DisplayName("QA D1185: a slot re-held by someone else after the offer lapsed is not freed by the close")
        void aHoldThatIsNotThisOffersIsLeftAlone_D1185() {
            UUID waitlistId = UUID.randomUUID();
            LocalDateTime lapsed = LocalDateTime.now().minusHours(1);
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            slot.setStatus(SlotStatus.HELD);
            slot.setHeldUntil(LocalDateTime.now().plusHours(47));
            AppointmentWaitlist entry = AppointmentWaitlist.builder()
                    .status("OFFERED").offeredSlot(slot).offerExpiresAt(lapsed).build();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            service.closeWaitlistEntry(waitlistId, hospitalId, "Plus besoin");

            assertThat(slot.getStatus()).isEqualTo(SlotStatus.HELD);
            verify(slotRepo, never()).save(slot);
            assertThat(entry.getOfferedSlot()).isNull();
            assertThat(entry.getStatus()).isEqualTo("CLOSED");
        }

        @Test
        @DisplayName("QA D1185: a refused close of an OFFERED entry leaves the slot held")
        void aRefusedCloseLeavesTheOfferAlone_D1185() {
            UUID waitlistId = UUID.randomUUID();
            AppointmentSlot slot = offerSlot(LocalDateTime.now().plusDays(1));
            slot.setStatus(SlotStatus.HELD);
            AppointmentWaitlist entry = AppointmentWaitlist.builder().status("OFFERED").offeredSlot(slot).build();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId))
                    .thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.closeWaitlistEntry(waitlistId, hospitalId, " "))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            assertThat(slot.getStatus()).isEqualTo(SlotStatus.HELD);
            verify(slotRepo, never()).save(slot);
        }

        @Test
        @DisplayName("throws when entry not found")
        void throwsWhenNotFound() {
            UUID waitlistId = UUID.randomUUID();
            when(waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.closeWaitlistEntry(waitlistId, hospitalId, "reason"))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // ── attestEligibility ────────────────────────────────────────────────────

    @Nested
    @DisplayName("attestEligibility()")
    class AttestEligibility {

        @Test
        @DisplayName("updates insurance verification fields")
        void updatesInsurance() {
            UUID insuranceId = UUID.randomUUID();
            PatientInsurance insurance = mock(PatientInsurance.class);
            when(insuranceRepo.findByIdAndAssignment_Hospital_Id(insuranceId, hospitalId))
                    .thenReturn(Optional.of(insurance));

            EligibilityAttestationRequestDTO req = new EligibilityAttestationRequestDTO();
            req.setEligibilityNotes("Verified via phone");

            service.attestEligibility(insuranceId, hospitalId, "staff1", req);

            verify(insurance).setVerifiedBy("staff1");
            verify(insurance).setEligibilityNotes("Verified via phone");
            verify(insuranceRepo).save(insurance);
        }

        @Test
        @DisplayName("throws when insurance not found")
        void throwsWhenNotFound() {
            UUID insuranceId = UUID.randomUUID();
            when(insuranceRepo.findByIdAndAssignment_Hospital_Id(insuranceId, hospitalId))
                    .thenReturn(Optional.empty());

            EligibilityAttestationRequestDTO req = new EligibilityAttestationRequestDTO();

            assertThatThrownBy(() -> service.attestEligibility(insuranceId, hospitalId, "staff1", req))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // ── updateEncounterStatus ────────────────────────────────────────────────

    @Nested
    @DisplayName("updateEncounterStatus()")
    class UpdateEncounterStatus {

        @Test
        @DisplayName("admin can move any encounter through the desk statuses")
        void adminUpdatesStatus() {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = mock(Encounter.class);
            lenient().when(encounter.getStatus()).thenReturn(EncounterStatus.TRIAGE);
            when(encounterRepo.findByIdAndHospital_Id(encounterId, hospitalId))
                    .thenReturn(Optional.of(encounter));

            Role receptionistRole = mock(Role.class);
            when(receptionistRole.getCode()).thenReturn("ROLE_RECEPTIONIST");
            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            when(assignment.getRole()).thenReturn(receptionistRole);
            Staff adminStaff = mock(Staff.class);
            when(adminStaff.getAssignment()).thenReturn(assignment);
            when(staffRepo.findByUsernameOrLicenseOrRoleCode(org.mockito.ArgumentMatchers.eq("receptionist1"), any()))
                    .thenReturn(Optional.of(adminStaff));

            service.updateEncounterStatus(encounterId, EncounterStatus.ARRIVED, hospitalId, "receptionist1");

            verify(encounter).setStatus(EncounterStatus.ARRIVED);
            verify(encounterRepo).save(encounter);
        }

        private void callerIsReceptionist(String username) {
            Role receptionistRole = mock(Role.class);
            when(receptionistRole.getCode()).thenReturn("ROLE_RECEPTIONIST");
            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            when(assignment.getRole()).thenReturn(receptionistRole);
            Staff adminStaff = mock(Staff.class);
            when(adminStaff.getAssignment()).thenReturn(assignment);
            when(staffRepo.findByUsernameOrLicenseOrRoleCode(org.mockito.ArgumentMatchers.eq(username), any())).thenReturn(Optional.of(adminStaff));
        }

        /** Review of #1788: a record of another hospital says who they are, never what they may do here. */
        @org.junit.jupiter.params.ParameterizedTest(name = "record elsewhere: {0}, role here: {1}, moves any visit: {2}")
        @org.junit.jupiter.params.provider.CsvSource({
            "ROLE_RECEPTIONIST, ROLE_DOCTOR, false", "ROLE_DOCTOR, ROLE_RECEPTIONIST, true"})
        @DisplayName("without a record at the hospital, the role held there decides")
        void theRoleHeldHereDecides(String elsewhere, String here, boolean allowed) {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = encounterIn(encounterId, EncounterStatus.TRIAGE);
            com.example.hms.model.Hospital other = new com.example.hms.model.Hospital();
            other.setId(UUID.randomUUID());
            com.example.hms.model.User person = new com.example.hms.model.User();
            person.setId(UUID.randomUUID());
            Staff record = new Staff();
            record.setId(UUID.randomUUID());
            record.setUser(person);
            record.setHospital(other);
            record.setAssignment(holding(elsewhere));
            when(staffRepo.findByUsernameOrLicenseOrRoleCode("both", hospitalId)).thenReturn(Optional.of(record));
            com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments =
                mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
            when(assignments.findAllByUser_IdAndHospital_IdAndActiveTrue(person.getId(), hospitalId))
                .thenReturn(java.util.List.of(holding(here)));
            service.setAssignmentRepo(assignments);

            if (allowed) {
                service.updateEncounterStatus(encounterId, EncounterStatus.ARRIVED, hospitalId, "both");
                verify(encounter).setStatus(EncounterStatus.ARRIVED);
            } else {
                assertThatThrownBy(() -> service.updateEncounterStatus(encounterId, EncounterStatus.ARRIVED, hospitalId, "both"))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
                verify(encounter, never()).setStatus(any());
            }
        }

        /** Review of #1807: at the desk and a clinician here, with no record here: their own visit is theirs to move on. */
        @org.junit.jupiter.params.ParameterizedTest(name = "desk and {0}")
        @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON", "ROLE_NURSE", "ROLE_MIDWIFE"})
        @DisplayName("both roles here, no record here: a clinical status on their own visit, not on a colleague's")
        void bothRolesHere(String clinical) {
            com.example.hms.model.Hospital other = new com.example.hms.model.Hospital();
            other.setId(UUID.randomUUID());
            com.example.hms.model.User person = new com.example.hms.model.User();
            person.setId(UUID.randomUUID());
            Staff record = new Staff();
            record.setId(UUID.randomUUID());
            record.setUser(person);
            record.setHospital(other);
            when(staffRepo.findByUsernameOrLicenseOrRoleCode("both", hospitalId)).thenReturn(Optional.of(record));
            com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments =
                mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
            when(assignments.findAllByUser_IdAndHospital_IdAndActiveTrue(person.getId(), hospitalId))
                .thenReturn(java.util.List.of(holding("ROLE_RECEPTIONIST"), holding(clinical)));
            service.setAssignmentRepo(assignments);
            UUID own = UUID.randomUUID();
            Encounter ownVisit = encounterIn(own, EncounterStatus.IN_PROGRESS);
            when(ownVisit.getStaff()).thenReturn(record);
            UUID theirs = UUID.randomUUID();
            Encounter colleaguesVisit = encounterIn(theirs, EncounterStatus.IN_PROGRESS);
            Staff colleague = new Staff();
            colleague.setId(UUID.randomUUID());
            colleague.setUser(new com.example.hms.model.User());
            colleague.getUser().setId(UUID.randomUUID());
            org.mockito.Mockito.lenient().when(colleaguesVisit.getStaff()).thenReturn(colleague);

            service.updateEncounterStatus(own, EncounterStatus.AWAITING_RESULTS, hospitalId, "both");
            verify(ownVisit).setStatus(EncounterStatus.AWAITING_RESULTS);
            assertThatThrownBy(() -> service.updateEncounterStatus(theirs, EncounterStatus.AWAITING_RESULTS, hospitalId, "both"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(colleaguesVisit, never()).setStatus(any());
        }

        private UserRoleHospitalAssignment holding(String code) {
            Role role = new Role();
            role.setCode(code);
            UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
            assignment.setRole(role);
            return assignment;
        }

        private Encounter encounterIn(UUID encounterId, EncounterStatus status) {
            Encounter encounter = mock(Encounter.class);
            lenient().when(encounter.getStatus()).thenReturn(status);
            when(encounterRepo.findByIdAndHospital_Id(encounterId, hospitalId)).thenReturn(Optional.of(encounter));
            return encounter;
        }

        @Test
        @DisplayName("QA D788: the desk dropping a never-seen ARRIVED card on 'completed' is refused, nothing written")
        void deskCannotCompleteANeverSeenVisit() {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = encounterIn(encounterId, EncounterStatus.ARRIVED);
            callerIsReceptionist("receptionist1");

            assertThatThrownBy(() -> service.updateEncounterStatus(
                    encounterId, EncounterStatus.COMPLETED, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .satisfies(ex -> assertThat(((com.example.hms.exception.BusinessException) ex).getMessageKey())
                    .isEqualTo("encounter.status.notCompletable"));
            verify(encounter, never()).setStatus(any());
            verify(encounterRepo, never()).save(any());
            verify(encounterServiceProvider, never()).getObject();
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
        @org.junit.jupiter.params.provider.EnumSource(value = EncounterStatus.class,
            names = {"IN_PROGRESS", "AWAITING_RESULTS", "READY_FOR_DISCHARGE"})
        @DisplayName("QA D788: the desk never sets a clinical status by hand (the bypass of the start and the examination)")
        void deskCannotSetAClinicalStatus(EncounterStatus target) {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = encounterIn(encounterId, EncounterStatus.ARRIVED);
            callerIsReceptionist("receptionist1");

            assertThatThrownBy(() -> service.updateEncounterStatus(encounterId, target, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(encounter, never()).setStatus(any());
        }

        @Test
        @DisplayName("QA D825, the re-test call: reopening a visit left without being seen names the status in French, not its code")
        void d825_reopeningALeftWithoutBeingSeenVisitNamesTheStatusInFrench() {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = encounterIn(encounterId, EncounterStatus.LEFT_WITHOUT_BEING_SEEN);
            callerIsReceptionist("receptionist1");
            Object previousSource = org.springframework.test.util.ReflectionTestUtils.getField(
                com.example.hms.utility.MessageUtil.class, "messageSource");
            com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            try {
                assertThatThrownBy(() -> service.updateEncounterStatus(
                        encounterId, EncounterStatus.ARRIVED, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessage("Cette visite est déjà au statut Parti(e) sans être vu(e) ; elle ne se rouvre pas d’ici.");
                org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag("es"));
                assertThatThrownBy(() -> service.updateEncounterStatus(
                        encounterId, EncounterStatus.ARRIVED, hospitalId, "receptionist1"))
                    .hasMessageContaining("Se fue sin ser atendido")
                    .hasMessageNotContaining("LEFT_WITHOUT_BEING_SEEN");
            } finally {
                com.example.hms.utility.MessageUtil.setMessageSource(
                    (org.springframework.context.MessageSource) previousSource);
                org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
            }
            verify(encounter, never()).setStatus(any());
            verify(encounterRepo, never()).save(any());
        }

        @Test
        @DisplayName("QA D788: the desk cannot cancel on the board either; close-unseen records the reason")
        void deskCannotCancelOnTheBoard() {
            UUID encounterId = UUID.randomUUID();
            encounterIn(encounterId, EncounterStatus.ARRIVED);
            callerIsReceptionist("receptionist1");

            assertThatThrownBy(() -> service.updateEncounterStatus(
                    encounterId, EncounterStatus.CANCELLED, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        }

        @Test
        @DisplayName("QA D788: a READY_FOR_DISCHARGE card dropped on 'completed' is checked out, not just relabelled")
        void completingAnExaminedVisitIsACheckout() {
            UUID encounterId = UUID.randomUUID();
            Encounter encounter = encounterIn(encounterId, EncounterStatus.READY_FOR_DISCHARGE);
            callerIsReceptionist("receptionist1");
            EncounterService encounterService = mock(EncounterService.class);
            when(encounterServiceProvider.getObject()).thenReturn(encounterService);

            service.updateEncounterStatus(encounterId, EncounterStatus.COMPLETED, hospitalId, "receptionist1");

            verify(encounterService).checkOut(eq(encounterId), any(), eq("receptionist1"), eq(false), eq(hospitalId));
            verify(encounter, never()).setStatus(any());
        }

        @Test
        @DisplayName("throws when encounter not found")
        void throwsWhenNotFound() {
            UUID encounterId = UUID.randomUUID();
            when(encounterRepo.findByIdAndHospital_Id(encounterId, hospitalId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.updateEncounterStatus(encounterId, EncounterStatus.COMPLETED, hospitalId, "any"))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("throws AccessDeniedException when caller is not assigned to encounter")
        void throwsWhenCallerNotOwner() {
            UUID encounterId = UUID.randomUUID();
            UUID ownerStaffId = UUID.randomUUID();
            UUID callerStaffId = UUID.randomUUID();

            Staff ownerStaff = mock(Staff.class);
            when(ownerStaff.getId()).thenReturn(ownerStaffId);

            Encounter encounter = mock(Encounter.class);
            lenient().when(encounter.getStatus()).thenReturn(EncounterStatus.ARRIVED);
            when(encounter.getStaff()).thenReturn(ownerStaff);
            when(encounterRepo.findByIdAndHospital_Id(encounterId, hospitalId))
                    .thenReturn(Optional.of(encounter));

            // caller is a doctor (not admin/receptionist) — role not privileged
            Role doctorRole = mock(Role.class);
            when(doctorRole.getCode()).thenReturn("ROLE_DOCTOR");
            UserRoleHospitalAssignment callerAssignment = mock(UserRoleHospitalAssignment.class);
            when(callerAssignment.getRole()).thenReturn(doctorRole);
            Staff callerStaff = mock(Staff.class);
            when(callerStaff.getId()).thenReturn(callerStaffId);
            when(callerStaff.getAssignment()).thenReturn(callerAssignment);
            when(staffRepo.findByUsernameOrLicenseOrRoleCode(org.mockito.ArgumentMatchers.eq("doctor1"), any()))
                    .thenReturn(Optional.of(callerStaff));

            assertThatThrownBy(() ->
                    service.updateEncounterStatus(encounterId, EncounterStatus.COMPLETED, hospitalId, "doctor1")
            ).isInstanceOf(AccessDeniedException.class);
        }
    }

    // ── MVP 1: Patient Check-In Tests ─────────────────────────────────────────

    @Nested
    @DisplayName("MVP 1 — checkInPatient")
    class CheckInPatientTests {

        private Appointment scheduledAppointment() {
            Staff staff = mock(Staff.class);
            lenient().when(staff.getHospital()).thenReturn(hospital);
            Appointment appointment = new Appointment();
            appointment.setId(UUID.randomUUID());
            appointment.setStatus(AppointmentStatus.SCHEDULED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(9, 0));
            appointment.setEndTime(LocalTime.of(9, 30));
            when(appointmentRepo.findById(appointment.getId())).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));
            return appointment;
        }

        @Test
        @DisplayName("QA D1489: a deactivated registration is refused on the patient, consent ticked or not, and nothing is written")
        void aDeactivatedRegistrationIsRefused_D1489() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            when(registrationRepo.existsByPatientIdAndHospitalIdAndActiveFalse(patient.getId(), hospitalId)).thenReturn(true);

            for (Boolean consent : new Boolean[] {Boolean.TRUE, Boolean.FALSE, null}) {
                CheckInRequestDTO request = CheckInRequestDTO.builder().appointmentId(appointment.getId())
                        .identityConfirmed(true).consentObtained(consent).build();
                assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                        .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                                e -> org.assertj.core.api.Assertions.assertThat(e.getField()).isEqualTo("patientId"));
            }
            org.mockito.Mockito.verifyNoInteractions(treatmentConsentService);
            verify(encounterRepo, org.mockito.Mockito.never()).save(any());
        }

        @Test
        @DisplayName("QA D1488: a recorded death refuses the check-in")
        void aDeadPatientIsRefused_D1488() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            patient.setDeceasedAt(java.time.LocalDateTime.now().minusHours(1));
            CheckInRequestDTO request = CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            verify(encounterRepo, org.mockito.Mockito.never()).save(any());
        }

        private com.example.hms.model.PatientInsurance coverage(boolean primary, LocalDate expires) {
            com.example.hms.model.PatientInsurance ins = new com.example.hms.model.PatientInsurance();
            ins.setId(UUID.randomUUID());
            ins.setPrimary(primary);
            ins.setExpirationDate(expires);
            return ins;
        }

        @Test
        @DisplayName("QA D2522 (r65): « Assurance vérifiée » at check-in stamps the coverage the desk reads (who, when)")
        void insuranceVerifiedStampsTheCoverage_D2522() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance secondary = coverage(false, null);
            com.example.hms.model.PatientInsurance primary = coverage(true, today.plusYears(1));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(secondary, primary));
            CheckInRequestDTO request = CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build();

            service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(primary.getVerifiedBy()).isEqualTo("receptionist1");
            assertThat(primary.getVerifiedAt()).isNotNull();
            assertThat(secondary.getVerifiedAt()).isNull();
            verify(insuranceRepo).save(primary);
        }

        @Test
        @DisplayName("QA D2522: unticked, or an expired policy, stamps nothing")
        void noTickOrExpiredCoverageStampsNothing_D2522() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance expired = coverage(true, today.minusDays(1));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(expired));

            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build(), hospitalId, "receptionist1");
            assertThat(expired.getVerifiedAt()).isNull();

            appointment.setStatus(AppointmentStatus.SCHEDULED);
            com.example.hms.model.PatientInsurance current = coverage(true, null);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(current));
            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(false).build(), hospitalId, "receptionist1");
            assertThat(current.getVerifiedAt()).isNull();
            verify(insuranceRepo, never()).save(any());
        }

        @Test
        @DisplayName("review of #1276: with no primary coverage nothing is stamped, and the audit does not say verified")
        void noPrimaryCoverageStampsNothingAndTheAuditSaysSo_D2522() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance first = coverage(false, null);
            com.example.hms.model.PatientInsurance second = coverage(false, today.plusYears(1));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(first, second));

            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build(), hospitalId, "receptionist1");

            assertThat(first.getVerifiedAt()).isNull();
            assertThat(second.getVerifiedAt()).isNull();
            verify(insuranceRepo, never()).save(any());
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(audit.capture());
            assertThat(audit.getAllValues()).noneSatisfy(a -> assertThat(a.getEventDescription()).contains("Insurance verified"));
        }

        @Test
        @DisplayName("QA D3250 (r70): the patient ONLY policy, never ticked primary, is the one stamped verified")
        void theOnlyPolicyIsStampedThoughNotPrimary_D3250() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance only = coverage(false, today.plusYears(1));
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(only));

            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build(), hospitalId, "receptionist1");

            assertThat(only.getVerifiedBy()).isEqualTo("receptionist1");
            assertThat(only.getVerifiedAt()).isNotNull();
            verify(insuranceRepo).save(only);
        }

        @Test
        @DisplayName("QA D3250 (r70): with several policies and none primary, the one the invoice bills is stamped")
        void theBilledPolicyIsStamped_D3250() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance first = coverage(false, null);
            com.example.hms.model.PatientInsurance billed = coverage(false, null);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(first, billed));
            com.example.hms.service.billing.InvoiceCoverageService coverage =
                    mock(com.example.hms.service.billing.InvoiceCoverageService.class);
            when(coverage.billedCoverage(eq(patient.getId()), eq(hospitalId), any()))
                    .thenReturn(Optional.of(billed));
            service.setInvoiceCoverage(coverage);

            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build(), hospitalId, "receptionist1");

            assertThat(billed.getVerifiedAt()).isNotNull();
            assertThat(first.getVerifiedAt()).isNull();
        }

        @Test
        @DisplayName("review of #1276: a stamped primary coverage is what the audit's « Insurance verified » says")
        void aStampedCoverageIsAudited_D2522() {
            Appointment appointment = scheduledAppointment();
            when(appointmentRepo.lockById(appointment.getId())).thenReturn(Optional.of(appointment));
            com.example.hms.model.PatientInsurance primary = coverage(true, null);
            when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patient.getId(), hospitalId))
                    .thenReturn(List.of(primary));

            service.checkInPatient(CheckInRequestDTO.builder().appointmentId(appointment.getId())
                    .identityConfirmed(true).insuranceVerified(true).build(), hospitalId, "receptionist1");

            assertThat(primary.getVerifiedAt()).isNotNull();
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(audit.capture());
            assertThat(audit.getAllValues()).anySatisfy(a -> assertThat(a.getEventDescription()).contains("Insurance verified"));
        }

        @Test
        @DisplayName("QA D149: the copay entered at check-in is recorded on the encounter, not dropped")
        void copayIsRecordedOnTheEncounter_D149() {
            Appointment appointment = scheduledAppointment();
            // QA D1293: the desk sends the method it chose (the dialog's default is cash).
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .copayAmount(new java.math.BigDecimal("2000"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .identityConfirmed(true)
                    .build();

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            org.mockito.ArgumentCaptor<Encounter> encounter = org.mockito.ArgumentCaptor.forClass(Encounter.class);
            verify(billingInvoiceService).recordCheckInCopay(encounter.capture(),
                eq(new java.math.BigDecimal("2000")), any(), any(), any(), any(), any());
            assertThat(encounter.getValue().getId()).isEqualTo(response.getEncounterId());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.CsvSource({"-200, reception.checkin.copayNegative",
            "1500.5, billing.payment.wholeAmountOnly"})
        @DisplayName("QA D1320: a negative or fractional copay is refused on copayAmount, before anything is written")
        void aWrongCopayAmountIsRefusedOnItsField_D1320(String amount, String key) {
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(UUID.randomUUID())
                    .copayAmount(new java.math.BigDecimal(amount))
                    .copayMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .identityConfirmed(true)
                    .build();

            com.example.hms.exception.FieldBusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.hms.exception.FieldBusinessException.class,
                () -> service.checkInPatient(request, hospitalId, "receptionist1"));

            assertThat(refused.getField()).isEqualTo("copayAmount");
            assertThat(refused.getMessageKey()).isEqualTo(key);
            verify(appointmentRepo, never()).lockById(any());
        }

        @Test
        @DisplayName("QA D1293: a copay with no method is refused with the field named, before anything is written")
        void aCopayWithNoMethodIsRefused_D1293() {
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(UUID.randomUUID())
                    .copayAmount(new java.math.BigDecimal("2000"))
                    .identityConfirmed(true)
                    .build();

            com.example.hms.exception.FieldBusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.hms.exception.FieldBusinessException.class,
                () -> service.checkInPatient(request, hospitalId, "receptionist1"));

            assertThat(refused.getField()).isEqualTo("copayMethod");
            assertThat(refused.getMessageKey()).isEqualTo("billing.payment.methodRequired");
            verify(appointmentRepo, never()).lockById(any());
            org.mockito.Mockito.verifyNoInteractions(billingInvoiceService);
        }

        @Test
        @DisplayName("QA D1611: a copay by insurance is refused on copayMethod, before anything is written")
        void aCopayByInsuranceIsRefused_D1611() {
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(UUID.randomUUID())
                    .copayAmount(new java.math.BigDecimal("2000"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.INSURANCE)
                    .copayReference("MUT-R44-001")
                    .identityConfirmed(true)
                    .build();

            com.example.hms.exception.FieldBusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.hms.exception.FieldBusinessException.class,
                () -> service.checkInPatient(request, hospitalId, "receptionist1"));

            assertThat(refused.getField()).isEqualTo("copayMethod");
            assertThat(refused.getMessageKey()).isEqualTo("billing.payment.insuranceNotAPayment");
            verify(appointmentRepo, never()).lockById(any());
            org.mockito.Mockito.verifyNoInteractions(billingInvoiceService);
        }

        @Test
        @DisplayName("Billing plan PR 9: a Mobile Money copay with no operator is refused on copayMobileMoneyOperator, before anything is written")
        void aMobileMoneyCopayWithoutOperatorIsRefused() {
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(UUID.randomUUID())
                    .copayAmount(new java.math.BigDecimal("2000"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.MOBILE_MONEY)
                    .copayReference("OM-R44-001")
                    .identityConfirmed(true)
                    .build();

            com.example.hms.exception.FieldBusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.hms.exception.FieldBusinessException.class,
                () -> service.checkInPatient(request, hospitalId, "receptionist1"));

            assertThat(refused.getField()).isEqualTo("copayMobileMoneyOperator");
            assertThat(refused.getMessageKey()).isEqualTo("billing.payment.operatorRequired");
            verify(appointmentRepo, never()).lockById(any());
            org.mockito.Mockito.verifyNoInteractions(billingInvoiceService);
        }

        @Test
        @DisplayName("QA D975: the copay is recorded in the method and with the reference the desk chose, and the receipt ids come back")
        void copayKeepsItsMethodAndReference_D975() {
            Appointment appointment = scheduledAppointment();
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .copayAmount(new java.math.BigDecimal("1500"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.MOBILE_MONEY)
                    .copayReference("OM-778812")
                    .copayMobileMoneyOperator(com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY)
                    .identityConfirmed(true)
                    .build();
            com.example.hms.model.BillingInvoice invoice = new com.example.hms.model.BillingInvoice();
            invoice.setId(UUID.randomUUID());
            com.example.hms.model.PaymentTransaction row = new com.example.hms.model.PaymentTransaction();
            row.setId(UUID.randomUUID());
            row.setInvoice(invoice);
            when(billingInvoiceService.recordCheckInCopay(any(), any(),
                eq(com.example.hms.enums.PaymentMethod.MOBILE_MONEY), eq("OM-778812"),
                eq(com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY), any(), any())).thenReturn(row);

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(response.getCopayPaymentId()).isEqualTo(row.getId());
            assertThat(response.getCopayInvoiceId()).isEqualTo(invoice.getId());
        }

        @Test
        @DisplayName("PR 11 (QA D2430): a check-in retried with its copay key answers with the first, and records nothing again")
        void checkInRetriedWithItsCopayKeyIsAnsweredAgain_D2430() {
            Appointment appointment = scheduledAppointment();
            appointment.setStatus(AppointmentStatus.CHECKED_IN);
            UUID key = UUID.randomUUID();
            Encounter encounter = new Encounter();
            encounter.setId(UUID.randomUUID());
            encounter.setCode("ENC-1");
            encounter.setAppointment(appointment);
            encounter.setPatient(appointment.getPatient());
            com.example.hms.model.BillingInvoice invoice = new com.example.hms.model.BillingInvoice();
            invoice.setId(UUID.randomUUID());
            invoice.setEncounter(encounter);
            com.example.hms.model.PaymentTransaction row = new com.example.hms.model.PaymentTransaction();
            row.setId(UUID.randomUUID());
            row.setInvoice(invoice);
            row.setAmount(new java.math.BigDecimal("1500"));
            row.setPaymentMethod(com.example.hms.enums.PaymentMethod.CASH);
            when(billingInvoiceService.findPaymentByClientRequest(appointment.getHospital().getId(), key))
                .thenReturn(java.util.Optional.of(row));
            CheckInRequestDTO retry = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .copayAmount(new java.math.BigDecimal("1500"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .copayClientRequestId(key)
                    .identityConfirmed(true)
                    .build();

            CheckInResponseDTO response = service.checkInPatient(retry, hospitalId, "receptionist1");

            assertThat(response.getEncounterId()).isEqualTo(encounter.getId());
            assertThat(response.getCopayPaymentId()).isEqualTo(row.getId());
            assertThat(response.getCopayInvoiceId()).isEqualTo(invoice.getId());
            verify(encounterRepo, never()).save(any(Encounter.class));
            verify(billingInvoiceService, never()).recordCheckInCopay(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("PR 11 (QA D2430): a copay key already used for another amount is refused, never answered")
        void copayKeyOfAnotherCheckInIsRefused_D2430() {
            Appointment appointment = scheduledAppointment();
            UUID key = UUID.randomUUID();
            Encounter encounter = new Encounter();
            encounter.setAppointment(appointment);
            com.example.hms.model.BillingInvoice invoice = new com.example.hms.model.BillingInvoice();
            invoice.setEncounter(encounter);
            com.example.hms.model.PaymentTransaction row = new com.example.hms.model.PaymentTransaction();
            row.setInvoice(invoice);
            row.setAmount(new java.math.BigDecimal("1000"));
            row.setPaymentMethod(com.example.hms.enums.PaymentMethod.CASH);
            when(billingInvoiceService.findPaymentByClientRequest(appointment.getHospital().getId(), key))
                .thenReturn(java.util.Optional.of(row));
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .copayAmount(new java.math.BigDecimal("1500"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .copayClientRequestId(key)
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
            verify(encounterRepo, never()).save(any(Encounter.class));
        }

        @Test
        @DisplayName("PR 11: a first check-in passes its copay key to the copay it records")
        void firstCheckInPassesItsCopayKey_D2430() {
            Appointment appointment = scheduledAppointment();
            UUID key = UUID.randomUUID();
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .copayAmount(new java.math.BigDecimal("1500"))
                    .copayMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .copayClientRequestId(key)
                    .identityConfirmed(true)
                    .build();

            service.checkInPatient(request, hospitalId, "receptionist1");

            verify(billingInvoiceService).recordCheckInCopay(any(), eq(new java.math.BigDecimal("1500")),
                eq(com.example.hms.enums.PaymentMethod.CASH), any(), any(), any(), eq(key));
        }

        @Test
        @DisplayName("QA D630: an appointment for tomorrow is not checked in today, and no encounter is opened")
        void checkInTheDayBeforeIsRefused_D630() {
            Appointment appointment = scheduledAppointment();
            appointment.setAppointmentDate(java.time.LocalDate.now().plusDays(1));
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId())
                    .chiefComplaint("toux")
                    .identityConfirmed(true)
                    .consentObtained(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.BusinessException) e).getMessageKey())
                    .isEqualTo("reception.checkin.notToday"));
            assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
            verify(encounterRepo, never()).save(any(Encounter.class));
        }

        @Test
        @DisplayName("QA D149: no copay, no invoice")
        void noCopayNoInvoice_D149() {
            Appointment appointment = scheduledAppointment();
            CheckInRequestDTO request = CheckInRequestDTO.builder().appointmentId(appointment.getId()).build();

            service.checkInPatient(request, hospitalId, "receptionist1");

            verify(billingInvoiceService, never()).recordCheckInCopay(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("QA D149/D184: a negative or fractional copay is refused before anything is written")
        void invalidCopayIsRefusedBeforeTheCheckIn_D149() {
            Appointment appointment = scheduledAppointment();
            CheckInRequestDTO fractional = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId()).copayAmount(new java.math.BigDecimal("0.50")).build();
            CheckInRequestDTO negative = CheckInRequestDTO.builder()
                    .appointmentId(appointment.getId()).copayAmount(new java.math.BigDecimal("-100")).build();

            assertThatThrownBy(() -> service.checkInPatient(fractional, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            assertThatThrownBy(() -> service.checkInPatient(negative, hospitalId, "receptionist1"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(appointmentRepo, never()).save(any(Appointment.class));
            verify(encounterRepo, never()).save(any(Encounter.class));
        }

        @Test
        @DisplayName("successfully checks in a SCHEDULED appointment → creates ARRIVED encounter")
        void checkInScheduledAppointment() {
            UUID appointmentId = UUID.randomUUID();
            UUID staffId = UUID.randomUUID();

            Staff staff = mock(Staff.class);
            lenient().when(staff.getId()).thenReturn(staffId);
            lenient().when(staff.getHospital()).thenReturn(hospital);

            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            lenient().when(assignment.getHospital()).thenReturn(hospital);

            Appointment appointment = new Appointment();
            appointment.setId(appointmentId);
            appointment.setStatus(AppointmentStatus.SCHEDULED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAssignment(assignment);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(9, 0));
            appointment.setEndTime(LocalTime.of(9, 30));

            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .chiefComplaint("Headache for 3 days")
                    .identityConfirmed(true)
                    .insuranceVerified(true)
                    .build();

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(response).isNotNull();
            assertThat(response.getAppointmentId()).isEqualTo(appointmentId);
            assertThat(response.getAppointmentStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
            assertThat(response.getEncounterStatus()).isEqualTo(EncounterStatus.ARRIVED);
            assertThat(response.getPatientName()).isEqualTo("John Doe");
            assertThat(response.getArrivalTimestamp()).isNotNull();
            assertThat(response.getChiefComplaint()).isEqualTo("Headache for 3 days");

            verify(appointmentRepo).save(any(Appointment.class));
            verify(encounterRepo).save(any(Encounter.class));
            verify(auditEventLogService).logEvent(any());
            // QA D936: the appointment is read under a row lock.
            verify(appointmentRepo).lockById(appointmentId);
            // No consent fields on the request — nothing recorded (P3 #21).
            verify(treatmentConsentService, never())
                .record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("consentObtained=true records a consent-to-treat row (P3 #21)")
        void checkInRecordsConsentWhenObtained() {
            UUID appointmentId = UUID.randomUUID();
            Staff staff = mock(Staff.class);
            lenient().when(staff.getHospital()).thenReturn(hospital);
            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            lenient().when(assignment.getHospital()).thenReturn(hospital);

            Appointment appointment = new Appointment();
            appointment.setId(appointmentId);
            appointment.setStatus(AppointmentStatus.SCHEDULED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAssignment(assignment);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(9, 0));
            appointment.setEndTime(LocalTime.of(9, 30));

            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));
            when(userRepo.findByUsername("receptionist1")).thenReturn(Optional.empty());

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .consentObtained(true)
                    .consentSignedName("John Doe")
                    .build();

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(response.getAppointmentStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
            // Hoisted: patient/hospital are mocks, and calling their getters
            // between eq() registrations corrupts the matcher stack.
            UUID expectedPatientId = patient.getId();
            UUID expectedHospitalId = hospital.getId();
            verify(treatmentConsentService).record(
                org.mockito.ArgumentMatchers.eq(expectedPatientId),
                org.mockito.ArgumentMatchers.eq(expectedHospitalId),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(com.example.hms.enums.TreatmentConsentSource.CHECK_IN),
                org.mockito.ArgumentMatchers.argThat(req ->
                    "John Doe".equals(req.getSignedName())
                        && req.getAppointmentId().equals(appointmentId)));
        }

        @Test
        @DisplayName("QA D1591: the consent given at pre-check-in carries onto the visit, never recorded twice")
        void checkInCarriesThePreCheckInConsent() {
            UUID appointmentId = UUID.randomUUID();
            Staff staff = mock(Staff.class);
            lenient().when(staff.getHospital()).thenReturn(hospital);
            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            lenient().when(assignment.getHospital()).thenReturn(hospital);

            Appointment appointment = new Appointment();
            appointment.setId(appointmentId);
            appointment.setStatus(AppointmentStatus.SCHEDULED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAssignment(assignment);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(9, 0));
            appointment.setEndTime(LocalTime.of(9, 30));

            com.example.hms.model.PatientTreatmentConsent given = new com.example.hms.model.PatientTreatmentConsent();
            given.setSource(com.example.hms.enums.TreatmentConsentSource.PRE_CHECK_IN);
            when(consentRepo.findByAppointment_IdAndStatus(appointmentId,
                    com.example.hms.enums.TreatmentConsentStatus.ACTIVE)).thenReturn(List.of(given));
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));
            when(userRepo.findByUsername("receptionist1")).thenReturn(Optional.empty());

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .consentObtained(true)
                    .build();

            service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(given.getEncounter()).isNotNull();
            verify(consentRepo).save(given);
            verify(treatmentConsentService, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("a consent-recording failure never rolls back the check-in (P3 #21)")
        void consentFailureDoesNotBlockCheckIn() {
            UUID appointmentId = UUID.randomUUID();
            Staff staff = mock(Staff.class);
            lenient().when(staff.getHospital()).thenReturn(hospital);
            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            lenient().when(assignment.getHospital()).thenReturn(hospital);

            Appointment appointment = new Appointment();
            appointment.setId(appointmentId);
            appointment.setStatus(AppointmentStatus.SCHEDULED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAssignment(assignment);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(9, 0));
            appointment.setEndTime(LocalTime.of(9, 30));

            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));
            when(userRepo.findByUsername(any())).thenReturn(Optional.empty());
            when(treatmentConsentService.record(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("consent table unavailable"));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .consentObtained(true)
                    .build();

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(response.getAppointmentStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
        }

        @Test
        @DisplayName("successfully checks in a CONFIRMED appointment")
        void checkInConfirmedAppointment() {
            UUID appointmentId = UUID.randomUUID();
            UUID staffId = UUID.randomUUID();

            Staff staff = mock(Staff.class);
            lenient().when(staff.getId()).thenReturn(staffId);
            lenient().when(staff.getHospital()).thenReturn(hospital);

            UserRoleHospitalAssignment assignment = mock(UserRoleHospitalAssignment.class);
            lenient().when(assignment.getHospital()).thenReturn(hospital);

            Appointment appointment = new Appointment();
            appointment.setId(appointmentId);
            appointment.setStatus(AppointmentStatus.CONFIRMED);
            appointment.setPatient(patient);
            appointment.setStaff(staff);
            appointment.setHospital(hospital);
            appointment.setDepartment(department);
            appointment.setAssignment(assignment);
            appointment.setAppointmentDate(today);
            appointment.setStartTime(LocalTime.of(10, 0));
            appointment.setEndTime(LocalTime.of(10, 30));

            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));
            when(encounterRepo.save(any(Encounter.class))).thenAnswer(inv -> {
                Encounter e = inv.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });
            when(appointmentRepo.save(any(Appointment.class))).thenAnswer(inv -> inv.getArgument(0));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .build();

            CheckInResponseDTO response = service.checkInPatient(request, hospitalId, "receptionist1");

            assertThat(response.getAppointmentStatus()).isEqualTo(AppointmentStatus.CHECKED_IN);
            assertThat(response.getEncounterStatus()).isEqualTo(EncounterStatus.ARRIVED);
        }

        @Test
        @DisplayName("throws when appointment not found")
        void throwsWhenAppointmentNotFound() {
            UUID appointmentId = UUID.randomUUID();
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.empty());

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("throws when appointment is already COMPLETED")
        void throwsWhenAppointmentAlreadyCompleted() {
            UUID appointmentId = UUID.randomUUID();

            Appointment appointment = mock(Appointment.class);
            when(appointment.getId()).thenReturn(appointmentId);
            when(appointment.getStatus()).thenReturn(AppointmentStatus.COMPLETED);
            when(appointment.getHospital()).thenReturn(hospital);
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessageContaining("status is Completed");
        }

        @Test
        @DisplayName("throws when appointment is already CHECKED_IN")
        void throwsWhenAppointmentAlreadyCheckedIn() {
            UUID appointmentId = UUID.randomUUID();

            Appointment appointment = mock(Appointment.class);
            when(appointment.getId()).thenReturn(appointmentId);
            when(appointment.getStatus()).thenReturn(AppointmentStatus.CHECKED_IN);
            when(appointment.getHospital()).thenReturn(hospital);
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessageContaining("status is Checked in");
        }

        @Test
        @DisplayName("throws when appointmentId is null")
        void throwsWhenAppointmentIdNull() {
            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessage("An appointment is required for check-in.");
        }

        @Test
        @DisplayName("throws AccessDeniedException when appointment belongs to different hospital")
        void throwsWhenAppointmentBelongsToDifferentHospital() {
            UUID appointmentId = UUID.randomUUID();
            UUID otherHospitalId = UUID.randomUUID();
            Hospital otherHospital = mock(Hospital.class);
            when(otherHospital.getId()).thenReturn(otherHospitalId);

            Appointment appointment = mock(Appointment.class);
            when(appointment.getId()).thenReturn(appointmentId);
            when(appointment.getStatus()).thenReturn(AppointmentStatus.SCHEDULED);
            when(appointment.getHospital()).thenReturn(otherHospital);
            when(appointmentRepo.findById(appointmentId)).thenReturn(Optional.of(appointment));

            CheckInRequestDTO request = CheckInRequestDTO.builder()
                    .appointmentId(appointmentId)
                    .identityConfirmed(true)
                    .build();

            assertThatThrownBy(() -> service.checkInPatient(request, hospitalId, "receptionist1"))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ── Front-desk snapshot and the tenant-scope trap ────────────────────
    //
    // Reported from dev 2026-08-26: the snapshot 404'd with "Patient not
    // found" for a patient standing at the desk. The scoped findById filters
    // on Patient.hospital_id — the hospital the patient was FIRST registered
    // at — so anybody registered here but originally seen elsewhere
    // disappeared. Cross-hospital registration is a shipped feature (#429),
    // so this was the normal case, not an edge one.

    @Test
    void theSnapshotFindsAPatientWhoseFirstHospitalIsElsewhere() {
        // The SCOPED findById returns empty for exactly this patient — that
        // is the bug — while the unscoped one finds them.
        when(patientRepo.findById(patientId)).thenReturn(Optional.empty());
        when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        patient.setHospitalRegistrations(Collections.emptySet());
        when(insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId))
                .thenReturn(Collections.emptyList());
        when(invoiceRepo.findByPatient_IdAndHospital_Id(eq(patientId), eq(hospitalId), any()))
                .thenReturn(new PageImpl<>(Collections.emptyList()));

        FrontDeskPatientSnapshotDTO snapshot = service.getPatientSnapshot(patientId, hospitalId);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.getPatientId()).isEqualTo(patientId);
    }

    @Test
    void theSnapshotStillRefusesAPatientNotRegisteredHere() {
        // Dropping the scope filter means access control becomes this
        // method's job. 404-not-403: another hospital's patient reads the
        // same as one that does not exist.
        when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.getPatientSnapshot(patientId, hospitalId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void theSnapshot404CarriesAMessageKeyNotProse() {
        // "[Missing translation] Patient not found" is what the front desk
        // actually saw. ResourceNotFoundException takes a KEY.
        when(patientRepo.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

        // Was asserting the RESOLVED English text must not appear, which pinned
        // the "[Missing translation]" fallback as a requirement: the day
        // MessageUtil resolves properly this test failed on correct behaviour.
        // The key is the contract; the rendering is not.
        assertThatExceptionOfType(ResourceNotFoundException.class)
            .isThrownBy(() -> service.getPatientSnapshot(patientId, hospitalId))
            .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("patient.notfound"));
    }
}
