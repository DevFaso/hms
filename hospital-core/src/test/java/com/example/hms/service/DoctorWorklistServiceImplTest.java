package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterUrgency;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.Appointment;
import com.example.hms.model.Consultation;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Encounter;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.CriticalStripDTO;
import com.example.hms.payload.dto.clinical.DoctorWorklistItemDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("java:S100")
class DoctorWorklistServiceImplTest {

    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private AppointmentRepository appointmentRepository;
    @Mock private ConsultationRepository consultationRepository;
    @Mock private LabOrderRepository labOrderRepository;
    @Mock private LabResultRepository labResultRepository;
    @Mock private com.example.hms.repository.EncounterNoteRepository encounterNoteRepository;
    @Mock private PatientVitalSignRepository patientVitalSignRepository;
    @Mock private AdmissionRepository admissionRepository;
    @Mock private ResultReviewService resultReviewService;

    @InjectMocks
    private DoctorWorklistServiceImpl service;

    // ========== Helpers ==========

    private Staff stubStaff(UUID staffId) {
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        return staff;
    }

    private void givenStaffFor(UUID userId, Staff staff) {
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.of(staff));
    }

    private void givenNoStaffFor(UUID userId) {
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.empty());
    }

    private Patient stubPatient(UUID patientId, String firstName, String lastName) {
        Patient p = mock(Patient.class);
        lenient().when(p.getId()).thenReturn(patientId);
        lenient().when(p.getFullName()).thenReturn((firstName + " " + lastName).trim()); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn(firstName);
        lenient().when(p.getLastName()).thenReturn(lastName);
        lenient().when(p.getDateOfBirth()).thenReturn(LocalDate.of(1985, 6, 15));
        lenient().when(p.getGender()).thenReturn("M");
        return p;
    }

    private Encounter stubEncounter(UUID encId, Patient patient, EncounterStatus status, LocalDateTime encounterDate) {
        Encounter enc = mock(Encounter.class);
        lenient().when(enc.getId()).thenReturn(encId);
        lenient().when(enc.getPatient()).thenReturn(patient);
        lenient().when(enc.getEncounterDate()).thenReturn(encounterDate);
        lenient().when(enc.getNotes()).thenReturn("Chief complaint");
        return enc;
    }

    // ========== getCriticalStrip() ==========

    @Test
    void getCriticalStrip_noStaff_shouldReturnEmptyDTO() {
        UUID userId = UUID.randomUUID();
        givenNoStaffFor(userId);

        CriticalStripDTO result = service.getCriticalStrip(userId);

        assertNotNull(result);
        assertEquals(0, result.getCriticalLabsCount());
        assertEquals(0, result.getWaitingLongCount());
        assertEquals(0, result.getPendingConsultsCount());
        assertEquals(0, result.getUnsignedNotesCount());
        assertEquals(0, result.getPendingOrderReviewCount());
        assertEquals(0, result.getActiveSafetyAlertsCount());
    }

    @Test
    void getCriticalStrip_withStaff_shouldAggregateCounts() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        // Critical labs (B15): CRITICAL, unacknowledged, filed inside the
        // window — the all-time count is gone from the repository, so the stub
        // IS the proof.
        when(labResultRepository.countUnacknowledgedCriticalForOrderingStaff(eq(staffId), any(), any(LocalDateTime.class))).thenReturn(5L);

        // Waiting long: 2 encounters, 1 > 30 min
        Encounter longWait = mock(Encounter.class);
        when(longWait.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(45));
        Encounter shortWait = mock(Encounter.class);
        when(shortWait.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(10));
        when(encounterRepository.findByStaff_IdAndStatusIn(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_CARE)))
                .thenReturn(List.of(longWait, shortWait));

        // Pending consults
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(mock(com.example.hms.model.Consultation.class), mock(com.example.hms.model.Consultation.class)));

        // QA D2261: unsigned notes are the doctor's own visit notes awaiting signature; a blank
        // shell is not one.
        com.example.hms.model.encounter.EncounterNote written = new com.example.hms.model.encounter.EncounterNote();
        written.setAssessment("Pneumonie");
        com.example.hms.model.encounter.EncounterNote written2 = new com.example.hms.model.encounter.EncounterNote();
        written2.setPlan("Amoxicilline");
        com.example.hms.model.encounter.EncounterNote written3 = new com.example.hms.model.encounter.EncounterNote();
        written3.setSubjective("Toux");
        com.example.hms.model.encounter.EncounterNote blank = new com.example.hms.model.encounter.EncounterNote();
        when(encounterNoteRepository.findUnsignedByAuthor(userId))
                .thenReturn(List.of(written, written2, written3, blank));

        // Orders still with the lab: one count over every state the lifecycle
        // produces, not PENDING + IN_PROGRESS (which it barely sets any more).
        when(labOrderRepository.countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), any())).thenReturn(3L);

        CriticalStripDTO result = service.getCriticalStrip(userId);

        assertEquals(5, result.getCriticalLabsCount());
        assertEquals(1, result.getWaitingLongCount());
        assertEquals(2, result.getPendingConsultsCount());
        assertEquals(3, result.getUnsignedNotesCount());
        assertEquals(3, result.getPendingOrderReviewCount());
        assertEquals(5, result.getActiveSafetyAlertsCount()); // mirrors criticalLabs
    }

    /**
     * QA D6001 (r94): at the acting hospital the critical tile counts what the review panel lists under
     * « Critique » and still waits on the physician, by the panel's rule (ResultReviewServiceImpl, where the
     * rule, the paged-but-ABNORMAL case and the bulk read are pinned); the tile's old repository count is not consulted.
     */
    @Test
    void getCriticalStrip_criticalTileCountsTheReviewPanelsCriticalRows_D6001() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(UUID.randomUUID()));
        when(resultReviewService.countCriticalAwaitingReview(userId, hospitalId)).thenReturn(2L);

        CriticalStripDTO strip = service.getCriticalStrip(userId, hospitalId);

        assertEquals(2, strip.getCriticalLabsCount());
        assertEquals(2, strip.getActiveSafetyAlertsCount());
        verify(labResultRepository, never()).countUnacknowledgedCriticalForOrderingStaff(any(), any(), any());
    }

    /** Review of #1807: a note is written by account; with no staff record anywhere it still waits for its author. */
    @Test
    void getCriticalStrip_withNoRecordAnywhere_stillCountsTheirUnsignedNotes() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenNoStaffFor(userId);
        com.example.hms.model.encounter.EncounterNote written = new com.example.hms.model.encounter.EncounterNote();
        written.setAssessment("Paludisme");
        when(encounterNoteRepository.findUnsignedByAuthorAtHospital(userId, hospitalId)).thenReturn(List.of(written));

        assertEquals(1, service.getCriticalStrip(userId, hospitalId).getUnsignedNotesCount());
    }

    /** Review of #1788: their record moved to another hospital; what they ordered and wrote here still waits on them. */
    @Test
    void getCriticalStrip_withNoRecordHere_stillCountsTheirCriticalResultsAndNotes() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        com.example.hms.model.encounter.EncounterNote written = new com.example.hms.model.encounter.EncounterNote();
        written.setAssessment("Paludisme");
        UUID recordElsewhere = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(recordElsewhere));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.empty());
        when(resultReviewService.countCriticalAwaitingReview(userId, hospitalId)).thenReturn(2L);
        when(encounterNoteRepository.findUnsignedByAuthorAtHospital(userId, hospitalId)).thenReturn(List.of(written));
        com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(userId, hospitalId);
        try {
            CriticalStripDTO strip = service.getCriticalStrip(userId, hospitalId);

            assertEquals(2, strip.getCriticalLabsCount());
            assertEquals(2, strip.getActiveSafetyAlertsCount());
            assertEquals(1, strip.getUnsignedNotesCount());
            verify(encounterRepository).findByStaff_IdAndStatusIn(recordElsewhere, hospitalId, EncounterStatus.WAITING_FOR_CARE);
        } finally {
            com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        }
    }

    @Test
    void getCriticalStrip_unsignedNotesAreCountedAtTheActingHospital_D2261() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(UUID.randomUUID()));
        com.example.hms.model.encounter.EncounterNote written = new com.example.hms.model.encounter.EncounterNote();
        written.setAssessment("Paludisme");
        when(encounterNoteRepository.findUnsignedByAuthorAtHospital(userId, hospitalId)).thenReturn(List.of(written));

        assertEquals(1, service.getCriticalStrip(userId, hospitalId).getUnsignedNotesCount());
        verify(encounterNoteRepository, never()).findUnsignedByAuthor(any());
    }

    @Test
    void getCriticalStrip_safetyAlertsUseTheThirtyDayFloor() {
        // B15: the floor handed to the finder is "now minus the window", not
        // epoch — an acknowledged or months-old critical is a chart fact, not
        // a live alert.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        org.mockito.ArgumentCaptor<LocalDateTime> floor = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        when(labResultRepository.countUnacknowledgedCriticalForOrderingStaff(eq(staffId), any(), floor.capture())).thenReturn(2L);
        when(labOrderRepository.countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), any())).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        // Bracket the call rather than measuring a duration between two
        // LocalDateTimes (Sonar java:S6877 — a duration across zone-less
        // values is not well defined): the floor must land inside the window
        // the clock could have produced during the call, which is also a
        // tighter assertion than "within a minute".
        LocalDateTime beforeCall = LocalDateTime.now();
        CriticalStripDTO result = service.getCriticalStrip(userId);
        LocalDateTime afterCall = LocalDateTime.now();

        assertEquals(2, result.getCriticalLabsCount());
        assertEquals(2, result.getActiveSafetyAlertsCount());
        int window = DoctorWorklistServiceImpl.SAFETY_ALERT_WINDOW_DAYS;
        LocalDateTime captured = floor.getValue();
        assertFalse(captured.isBefore(beforeCall.minusDays(window)),
                "floor must not predate the safety-alert window");
        assertFalse(captured.isAfter(afterCall.minusDays(window)),
                "floor must not be later than the safety-alert window");
    }

    @Test
    void getCriticalStrip_pendingOrderReviewCountsEveryStateStillWithTheLab() {
        // The tile counted PENDING + IN_PROGRESS. The lifecycle sets neither
        // for long (ORDERED → COLLECTED → RECEIVED → RESULTED) and V163 drains
        // the old rows, so on deploy the tile would have read a permanent 0.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<LabOrderStatus>> statuses =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        when(labResultRepository.countUnacknowledgedCriticalForOrderingStaff(eq(staffId), any(), any(LocalDateTime.class))).thenReturn(0L);
        when(labOrderRepository.countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), statuses.capture())).thenReturn(4L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        CriticalStripDTO result = service.getCriticalStrip(userId);

        assertEquals(4, result.getPendingOrderReviewCount());
        assertTrue(statuses.getValue().containsAll(List.of(
                LabOrderStatus.ORDERED, LabOrderStatus.PENDING, LabOrderStatus.COLLECTED,
                LabOrderStatus.RECEIVED, LabOrderStatus.IN_PROGRESS)),
                "every state still with the lab must be counted");
        assertFalse(statuses.getValue().contains(LabOrderStatus.COMPLETED), "completed orders are not pending");
        assertFalse(statuses.getValue().contains(LabOrderStatus.CANCELLED), "cancelled orders are not pending");
        // No recency floor here, unlike the critical-labs tile: an order the
        // laboratory never collected is outstanding work however old, and the
        // oldest are the ones most needing a look. The finder the service
        // calls takes statuses only — there is no date argument to pass.
        verify(labOrderRepository).countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), any());
    }

    @Test
    void getCriticalStrip_consultationQueryFails_shouldDefaultToZero() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        when(labResultRepository.countUnacknowledgedCriticalForOrderingStaff(eq(staffId), any(), any(LocalDateTime.class))).thenReturn(0L);
        when(labOrderRepository.countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), any())).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenThrow(new RuntimeException("DB error"));

        CriticalStripDTO result = service.getCriticalStrip(userId);

        assertEquals(0, result.getPendingConsultsCount());
    }

    private static Encounter waitingSince(LocalDateTime arrival) {
        Encounter visit = mock(Encounter.class);
        lenient().when(visit.getArrivalTimestamp()).thenReturn(arrival);
        return visit;
    }

    @Test
    void getCriticalStrip_longWaitCountsThePatientsStillWaiting_notTheOnesBeingSeen_r117() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        LocalDateTime now = LocalDateTime.now();
        // The doctor's waiting visits (arrived, in triage, waiting for the doctor), in one read: 6 h, 45 min and a
        // visit left open 7 days ago are long waits; 10 and 29 minutes are under the threshold.
        // (Built before the stubbing: a mock stubbed inside another stubbing's arguments is an unfinished one.)
        List<Encounter> waiting = List.of(waitingSince(now.minusHours(6)), waitingSince(now.minusMinutes(10)),
                waitingSince(now.minusMinutes(45)), waitingSince(now.minusMinutes(29)), waitingSince(now.minusDays(7)));
        List<Encounter> beingSeen = List.of(waitingSince(now.minusHours(3)));
        when(encounterRepository.findByStaff_IdAndStatusIn(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_CARE)))
                .thenReturn(waiting);
        // Being seen: nobody is waiting for the doctor any more.
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(beingSeen);

        CriticalStripDTO strip = service.getCriticalStrip(userId);

        assertEquals(3, strip.getWaitingLongCount());
        verify(encounterRepository, never()).findByStaff_IdAndStatus(any(), any(), any());
    }

    @Test
    void getCriticalStrip_longWaitIsOneReadOfTheWaitingStatuses_soAVisitChangingStatusCountsOnce_r117() {
        // Read status by status, a visit moved from ARRIVED to TRIAGE between two reads was met twice. One read of
        // the three statuses meets each visit once; the per-status read is never used for this count.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        Encounter movedMeanwhile = waitingSince(LocalDateTime.now().minusHours(2));
        List<Encounter> once = List.of(movedMeanwhile);
        when(encounterRepository.findByStaff_IdAndStatusIn(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_CARE)))
                .thenReturn(once);
        // What the old shape read: the same visit under two statuses.
        for (EncounterStatus status : EncounterStatus.WAITING_FOR_CARE) {
            lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(status))).thenReturn(once);
        }

        assertEquals(1, service.getCriticalStrip(userId).getWaitingLongCount());
        verify(encounterRepository, org.mockito.Mockito.times(1)).findByStaff_IdAndStatusIn(any(), any(), any());
        verify(encounterRepository, never()).findByStaff_IdAndStatus(any(), any(), any());
    }

    @Test
    void getCriticalStrip_longWaitIsReadAtTheWorkHospital_likeTheWorklistRows_r117() {
        // Tenancy: the read names the person's record AND the hospital they work at (StaffRecords.work), the pair
        // the worklist rows are read with; StaffRecordPerHospitalPostgresIT proves the query keeps to that hospital.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        UUID workHospital = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        com.example.hms.model.Hospital hospital = mock(com.example.hms.model.Hospital.class);
        when(hospital.getId()).thenReturn(workHospital);
        when(staff.getHospital()).thenReturn(hospital);
        givenStaffFor(userId, staff);
        List<Encounter> here = List.of(waitingSince(LocalDateTime.now().minusHours(2)));
        when(encounterRepository.findByStaff_IdAndStatusIn(staffId, workHospital, EncounterStatus.WAITING_FOR_CARE))
                .thenReturn(here);

        assertEquals(1, service.getCriticalStrip(userId).getWaitingLongCount());
        verify(encounterRepository).findByStaff_IdAndStatusIn(staffId, workHospital, EncounterStatus.WAITING_FOR_CARE);
        verify(encounterRepository, org.mockito.Mockito.times(1)).findByStaff_IdAndStatusIn(any(), any(), any());
    }

    // ========== getWorklist() ==========

    @Test
    void getWorklist_noStaff_shouldReturnEmptyList() {
        UUID userId = UUID.randomUUID();
        givenNoStaffFor(userId);

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void getWorklist_withActiveEncounters_shouldReturnItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID patientId = UUID.randomUUID();
        Patient patient = stubPatient(patientId, "Alice", "Wong");
        Encounter enc = stubEncounter(UUID.randomUUID(), patient, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusMinutes(20));

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        DoctorWorklistItemDTO item = result.get(0);
        assertEquals("Alice Wong", item.getPatientName());
        assertEquals(patientId, item.getPatientId());
        assertEquals("IN_PROGRESS", item.getEncounterStatus());
        assertNotNull(item.getWaitMinutes());
        assertTrue(item.getWaitMinutes() >= 0);
    }

    @Test
    void getWorklist_carriesTheTriageRoomOfAnOutpatient_D292() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient patient = stubPatient(UUID.randomUUID(), "Awa", "Traore");
        Encounter enc = stubEncounter(UUID.randomUUID(), patient, EncounterStatus.WAITING_FOR_PHYSICIAN,
                LocalDateTime.now().minusMinutes(5));
        when(enc.getRoomAssignment()).thenReturn(" Box 3 ");
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenAnswer(inv -> inv.getArgument(2) == EncounterStatus.WAITING_FOR_PHYSICIAN
                        ? List.of(enc) : Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("Box 3", result.get(0).getRoom());
    }

    @Test
    void getWorklist_anOlderOpenEncounterDoesNotHideTodaysVisit_D306() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID patientId = UUID.randomUUID();
        Patient patient = stubPatient(patientId, "Bob", "Smith");

        // QA D306: an encounter left IN_PROGRESS days ago hid the visit of today.
        Encounter enc1 = stubEncounter(UUID.randomUUID(), patient, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusDays(3));
        UUID todayId = UUID.randomUUID();
        Encounter enc2 = stubEncounter(todayId, patient, EncounterStatus.ARRIVED, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc1));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc2));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(2, result.size(), "One row per open encounter");
        assertTrue(result.stream().anyMatch(i -> todayId.equals(i.getEncounterId())), "Today's visit is listed");
    }

    @Test
    void getWorklist_todaysAppointmentIsNotHiddenByAnOlderEncounter_D306() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);
        Patient patient = stubPatient(UUID.randomUUID(), "Bob", "Smith");
        Encounter old = stubEncounter(UUID.randomUUID(), patient, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusDays(3));
        Appointment appt = mock(Appointment.class);
        when(appt.getId()).thenReturn(UUID.randomUUID());
        when(appt.getPatient()).thenReturn(patient);
        when(appt.getReason()).thenReturn("Visit today");

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any())).thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS))).thenReturn(List.of(old));
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(2, result.size());
        assertTrue(result.stream().anyMatch(i -> "Visit today".equals(i.getChiefComplaint())));
    }

    @Test
    void getWorklist_filtersbyStatus() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p1 = stubPatient(UUID.randomUUID(), "Alice", "A");
        Patient p2 = stubPatient(UUID.randomUUID(), "Bob", "B");

        Encounter inProgress = stubEncounter(UUID.randomUUID(), p1, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        Encounter arrived = stubEncounter(UUID.randomUUID(), p2, EncounterStatus.ARRIVED, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(inProgress));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(arrived));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, "IN_PROGRESS", null, null);

        assertEquals(1, result.size());
        assertEquals("IN_PROGRESS", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_filterByUrgency() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p1 = stubPatient(UUID.randomUUID(), "Urgent", "Patient");
        Encounter enc = stubEncounter(UUID.randomUUID(), p1, EncounterStatus.IN_PROGRESS, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        // buildWorklistItem() assigns "ROUTINE" urgency â€” filter for EMERGENT should exclude it
        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, "EMERGENT", null);

        assertTrue(result.isEmpty(), "ROUTINE items should not appear when filtering by EMERGENT");
    }

    @Test
    void getWorklist_withAppointments_shouldIncludeScheduledPatients() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient patient = stubPatient(UUID.randomUUID(), "Carol", "Lee");
        Appointment appt = mock(Appointment.class);
        when(appt.getPatient()).thenReturn(patient);
        when(appt.getReason()).thenReturn("Annual checkup");
        when(appt.getStatus()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("Annual checkup", result.get(0).getChiefComplaint());
    }

    @Test
    void getWorklist_skipsNullPatientEncounters() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Encounter enc = mock(Encounter.class);
        when(enc.getPatient()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void getWorklist_sortsByUrgencyDescThenWaitDesc() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        // Two encounters with same ROUTINE urgency but different wait times
        Patient p1 = stubPatient(UUID.randomUUID(), "Short", "Wait");
        Patient p2 = stubPatient(UUID.randomUUID(), "Long", "Wait");

        Encounter e1 = stubEncounter(UUID.randomUUID(), p1, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusMinutes(5));
        Encounter e2 = stubEncounter(UUID.randomUUID(), p2, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusMinutes(60));

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(e1, e2));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(2, result.size());
        assertTrue(result.get(0).getWaitMinutes() >= result.get(1).getWaitMinutes(),
                "Longer wait should appear first");
    }

    @Test
    void getWorklist_statusFilterALL_shouldIncludeAllItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p1 = stubPatient(UUID.randomUUID(), "Alice", "A");
        Encounter enc = stubEncounter(UUID.randomUUID(), p1, EncounterStatus.IN_PROGRESS, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, "ALL", null, null);

        assertEquals(1, result.size());
    }

    // ========== mapEncounterStatus / mapAppointmentStatus / urgencyRank branches ==========

    @Test
    void getWorklist_arrivedEncounter_shouldMapToCheckedIn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Arrived", "Patient");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.ARRIVED, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("CHECKED_IN", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_scheduledEncounter_shouldMapToScheduled() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Sched", "Patient");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.SCHEDULED, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(List.of(enc));
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("SCHEDULED", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_appointmentWithConfirmedStatus_shouldMapToCheckedIn() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Confirmed", "Appt");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Follow-up");
        when(appt.getStatus()).thenReturn(AppointmentStatus.CONFIRMED);
        lenient().when(appt.getUpdatedAt()).thenReturn(null);
        lenient().when(appt.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("CHECKED_IN", result.get(0).getEncounterStatus());
        assertEquals("Follow-up", result.get(0).getChiefComplaint());
    }

    @Test
    void getWorklist_appointmentWithInProgressStatus_shouldMapToInProgress() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "InProg", "Appt");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Checkup");
        when(appt.getStatus()).thenReturn(AppointmentStatus.IN_PROGRESS);
        lenient().when(appt.getUpdatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("IN_PROGRESS", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_appointmentWithCompletedStatus_shouldMapToCompleted() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Done", "Appt");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Finished");
        when(appt.getStatus()).thenReturn(AppointmentStatus.COMPLETED);
        lenient().when(appt.getUpdatedAt()).thenReturn(null);
        lenient().when(appt.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("COMPLETED", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_appointmentWithDefaultStatus_shouldMapToScheduled() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Unknown", "Appt");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Misc");
        when(appt.getStatus()).thenReturn(AppointmentStatus.NO_SHOW);
        lenient().when(appt.getUpdatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("SCHEDULED", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_appointmentNullPatient_shouldSkip() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Appointment appt = mock(Appointment.class);
        when(appt.getPatient()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void getWorklist_appointmentStatusFilter_shouldFilterByMappedStatus() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Filter", "Me");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Test");
        when(appt.getStatus()).thenReturn(AppointmentStatus.CONFIRMED);
        lenient().when(appt.getUpdatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        // CHECKED_IN should match CONFIRMED appointment
        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, "CHECKED_IN", null, null);
        assertEquals(1, result.size());

        // IN_PROGRESS should NOT match CONFIRMED appointment
        List<DoctorWorklistItemDTO> filtered = service.getWorklist(userId, "IN_PROGRESS", null, null);
        assertTrue(filtered.isEmpty());
    }

    @Test
    void getWorklist_appointmentWithNullDateOfBirth_shouldSetAgeZero() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "NoDob", "Patient");
        lenient().when(p.getDateOfBirth()).thenReturn(null);
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getReason()).thenReturn("Visit");
        when(appt.getStatus()).thenReturn(AppointmentStatus.SCHEDULED);
        lenient().when(appt.getUpdatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(List.of(appt));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals(0, result.get(0).getAge());
    }

    // ========== Consults in worklist ==========

    @Test
    void getWorklist_withPendingConsults_shouldAddConsultItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Consult", "Patient");
        Consultation consult = mock(Consultation.class);
        lenient().when(consult.getPatient()).thenReturn(p);
        lenient().when(consult.getReasonForConsult()).thenReturn("Cardiac eval");
        lenient().when(consult.getUrgency()).thenReturn(ConsultationUrgency.URGENT);
        lenient().when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("CONSULTATION", result.get(0).getEncounterStatus());
        assertEquals("Cardiac eval", result.get(0).getChiefComplaint());
        assertEquals("URGENT", result.get(0).getUrgency());
    }

    @Test
    void getWorklist_consultWithNullUrgency_shouldDefaultToRoutine() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "NoUrg", "Patient");
        Consultation consult = mock(Consultation.class);
        lenient().when(consult.getPatient()).thenReturn(p);
        lenient().when(consult.getReasonForConsult()).thenReturn("Routine");
        lenient().when(consult.getUrgency()).thenReturn(null);
        lenient().when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("ROUTINE", result.get(0).getUrgency());
    }

    @Test
    void getWorklist_consultWithNullPatient_shouldSkip() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Consultation consult = mock(Consultation.class);
        when(consult.getPatient()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertTrue(result.isEmpty());
    }

    @Test
    void getWorklist_consultQueryException_shouldReturnOtherItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Alice", "Enc");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenThrow(new RuntimeException("DB error"));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("Alice Enc", result.get(0).getPatientName());
    }

    @Test
    void getWorklist_statusFilterCONSULTS_shouldOnlyIncludeConsults() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient encPatient = stubPatient(UUID.randomUUID(), "Enc", "Pat");
        Encounter enc = stubEncounter(UUID.randomUUID(), encPatient, EncounterStatus.IN_PROGRESS, LocalDateTime.now());

        Patient consultPatient = stubPatient(UUID.randomUUID(), "Consult", "Pat");
        Consultation consult = mock(Consultation.class);
        lenient().when(consult.getPatient()).thenReturn(consultPatient);
        lenient().when(consult.getReasonForConsult()).thenReturn("Eval");
        lenient().when(consult.getUrgency()).thenReturn(ConsultationUrgency.ROUTINE);
        lenient().when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));

        // Filter for CONSULTS only — encounter should be excluded, consult included
        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, "CONSULTS", null, null);

        assertEquals(1, result.size());
        assertEquals("CONSULTATION", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_triageEncounter_shouldMapToTriage() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Triage", "Patient");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.TRIAGE, LocalDateTime.now());

        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.TRIAGE)))
                .thenReturn(List.of(enc));
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("TRIAGE", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_waitingForPhysicianEncounter_shouldMapToWaiting() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Waiting", "Patient");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.WAITING_FOR_PHYSICIAN, LocalDateTime.now());

        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any(EncounterStatus.class)))
                .thenAnswer(inv -> inv.getArgument(2) == EncounterStatus.WAITING_FOR_PHYSICIAN
                        ? List.of(enc) : Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("WAITING", result.get(0).getEncounterStatus());
    }

    @Test
    void getWorklist_encounterWithNullDateOfBirth_shouldSetAgeZero() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "NoDob", "Enc");
        lenient().when(p.getDateOfBirth()).thenReturn(null);
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(0, result.get(0).getAge());
    }

    @Test
    void getWorklist_encounterWithNullEncounterDate_shouldSetWaitZero() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "NoDate", "Enc");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, null);
        lenient().when(enc.getEncounterDate()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(0, result.get(0).getWaitMinutes());
    }

    @Test
    void getWorklist_encounterWithUpdatedAtNull_shouldFallbackToCreatedAt() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Updated", "Enc");
        LocalDateTime createdAt = LocalDateTime.of(2026, 3, 14, 8, 0);
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        lenient().when(enc.getUpdatedAt()).thenReturn(null);
        lenient().when(enc.getCreatedAt()).thenReturn(createdAt);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals(createdAt, result.get(0).getUpdatedAt());
    }

    @Test
    void getCriticalStrip_encounterWithNullDate_shouldNotCountAsLongWait() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        when(labOrderRepository.countByOrderingStaff_IdAndStatusIn(eq(staffId), any(), any())).thenReturn(0L);

        Encounter nullDateEnc = mock(Encounter.class);
        when(nullDateEnc.getEncounterDate()).thenReturn(null);
        when(encounterRepository.findByStaff_IdAndStatusIn(eq(staffId), any(), eq(EncounterStatus.WAITING_FOR_CARE)))
                .thenReturn(List.of(nullDateEnc));

        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        CriticalStripDTO result = service.getCriticalStrip(userId);

        assertEquals(0, result.getWaitingLongCount());
    }

    @Test
    void getWorklist_consultWithNullDob_shouldSetAgeZero() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "NoDob", "Consult");
        lenient().when(p.getDateOfBirth()).thenReturn(null);
        Consultation consult = mock(Consultation.class);
        lenient().when(consult.getPatient()).thenReturn(p);
        lenient().when(consult.getReasonForConsult()).thenReturn("Eval");
        lenient().when(consult.getUrgency()).thenReturn(ConsultationUrgency.EMERGENCY);
        lenient().when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(0, result.get(0).getAge());
        assertEquals("EMERGENCY", result.get(0).getUrgency());
    }

    // ========== Branch coverage: admission room/bed, department, vitals, date ==========

    @Test
    void getWorklist_withActiveAdmission_shouldPopulateRoomAndBedFromSlash() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID patientId = UUID.randomUUID();
        Patient p = stubPatient(patientId, "Room", "Patient");

        Admission adm = mock(Admission.class);
        when(adm.getStatus()).thenReturn(AdmissionStatus.ACTIVE);
        when(adm.getPatient()).thenReturn(p);
        when(adm.getRoomBed()).thenReturn("Room3/BedA");
        when(admissionRepository.findByAdmittingProviderIdOrderByAdmissionDateTimeDesc(eq(staffId), any()))
                .thenReturn(List.of(adm));

        Department dept = mock(Department.class);
        when(dept.getName()).thenReturn("Emergency");

        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusMinutes(10));
        lenient().when(enc.getDepartment()).thenReturn(dept);
        lenient().when(enc.getUrgency()).thenReturn(null);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("Room3", result.get(0).getRoom());
        assertEquals("BedA", result.get(0).getBed());
        assertEquals("Emergency", result.get(0).getLocation());
    }

    @Test
    void getWorklist_admissionRoomWithoutSlash_shouldSetRoomOnly() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID patientId = UUID.randomUUID();
        Patient p = stubPatient(patientId, "Single", "Room");

        Admission adm = mock(Admission.class);
        when(adm.getStatus()).thenReturn(AdmissionStatus.ACTIVE);
        when(adm.getPatient()).thenReturn(p);
        when(adm.getRoomBed()).thenReturn("Room7");
        when(admissionRepository.findByAdmittingProviderIdOrderByAdmissionDateTimeDesc(eq(staffId), any()))
                .thenReturn(List.of(adm));

        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals("Room7", result.get(0).getRoom());
        assertTrue(result.get(0).getBed() == null || result.get(0).getBed().isEmpty());
    }

    @Test
    void getWorklist_encounterWithVitals_shouldBuildSummary() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID patientId = UUID.randomUUID();
        Patient p = stubPatient(patientId, "Vital", "Pat");

        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now().minusMinutes(5));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        PatientVitalSign vital = mock(PatientVitalSign.class);
        when(vital.getHeartRateBpm()).thenReturn(78);
        when(vital.getSystolicBpMmHg()).thenReturn(120);
        when(vital.getDiastolicBpMmHg()).thenReturn(80);
        when(vital.getSpo2Percent()).thenReturn(98);
        // QA D628: the febrile reading must reach the worklist.
        when(vital.getTemperatureCelsius()).thenReturn(38.9);
        // The summary reads the vitals taken at the hospital of the visit.
        com.example.hms.model.Hospital visitHospital = new com.example.hms.model.Hospital();
        visitHospital.setId(UUID.randomUUID());
        when(enc.getHospital()).thenReturn(visitHospital);
        when(patientVitalSignRepository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(patientId, visitHospital.getId()))
                .thenReturn(Optional.of(vital));

        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
            List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);
            assertEquals("Temp 38.9 °C · HR 78 · BP 120/80 · SpO2 98%",
                result.get(0).getLatestVitalsSummary());

            // QA D628: the exact QA screen was French — no English abbreviations.
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            String fr = service.getWorklist(userId, null, null, null).get(0).getLatestVitalsSummary();
            assertEquals("T° 38,9 °C · FC 78 · TA 120/80 · SpO2 98 %", fr);
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void getWorklist_vitalsQueryFails_shouldContinueNormally() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "VErr", "Pat");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        com.example.hms.model.Hospital errorVisitHospital = new com.example.hms.model.Hospital();
        errorVisitHospital.setId(UUID.randomUUID());
        when(enc.getHospital()).thenReturn(errorVisitHospital);
        when(patientVitalSignRepository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(any(), any()))
                .thenThrow(new RuntimeException("DB error"));

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertNull(result.get(0).getLatestVitalsSummary());
    }

    @Test
    void getWorklist_withExplicitDate_shouldUseProvidedDate() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        LocalDate targetDate = LocalDate.of(2026, 3, 20);
        Patient p = stubPatient(UUID.randomUUID(), "Date", "Pat");
        Appointment appt = mock(Appointment.class);
        lenient().when(appt.getPatient()).thenReturn(p);
        lenient().when(appt.getStatus()).thenReturn(AppointmentStatus.SCHEDULED);
        lenient().when(appt.getReason()).thenReturn("Follow-up");
        lenient().when(appt.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), eq(targetDate)))
                .thenReturn(List.of(appt));
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, targetDate);

        assertEquals(1, result.size());
        assertEquals("Date Pat", result.get(0).getPatientName());
    }

    @Test
    void getWorklist_encounterWithExplicitUrgency_shouldUseIt() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        Patient p = stubPatient(UUID.randomUUID(), "Urgent", "Pat");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        lenient().when(enc.getUrgency()).thenReturn(EncounterUrgency.EMERGENT);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals("EMERGENT", result.get(0).getUrgency());
    }

    @Test
    void getWorklist_admissionQueryFails_shouldContinueNormally() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        when(admissionRepository.findByAdmittingProviderIdOrderByAdmissionDateTimeDesc(eq(staffId), any()))
                .thenThrow(new RuntimeException("admission error"));

        Patient p = stubPatient(UUID.randomUUID(), "Adm", "Err");
        Encounter enc = stubEncounter(UUID.randomUUID(), p, EncounterStatus.IN_PROGRESS, LocalDateTime.now());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        lenient().when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        lenient().when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
    }

    // ========== MRN tests ==========

    @Test
    void getWorklist_mrnIsResolvedFromHospitalRegistration_notPatientId() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        givenStaffFor(userId, staff);

        UUID hospitalId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();

        // Real Patient so getMrnForHospital() works
        Hospital hospital = mock(Hospital.class);
        when(hospital.getId()).thenReturn(hospitalId);

        PatientHospitalRegistration reg = mock(PatientHospitalRegistration.class);
        when(reg.getHospital()).thenReturn(hospital);
        when(reg.getMrn()).thenReturn("MRN-TEST-001");

        Patient patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Alice");
        patient.setLastName("Wong");
        patient.setDateOfBirth(LocalDate.of(1985, 6, 15));
        patient.setGender("F");
        patient.setHospitalRegistrations(new HashSet<>(Set.of(reg)));

        Encounter enc = mock(Encounter.class);
        lenient().when(enc.getId()).thenReturn(UUID.randomUUID());
        lenient().when(enc.getPatient()).thenReturn(patient);
        lenient().when(enc.getEncounterDate()).thenReturn(LocalDateTime.now().minusMinutes(10));
        lenient().when(enc.getNotes()).thenReturn("headache");
        // Provide hospital so encHospitalId is resolved
        when(enc.getHospital()).thenReturn(hospital);

        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.ARRIVED)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.SCHEDULED)))
                .thenReturn(Collections.emptyList());
        when(appointmentRepository.findOfPersonAtHospitalOn(eq(staffId), any(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<DoctorWorklistItemDTO> result = service.getWorklist(userId, null, null, null);

        assertEquals(1, result.size());
        assertEquals("MRN-TEST-001", result.get(0).getMrn(),
                "MRN should come from hospital registration, not patient ID");
        assertNotNull(result.get(0).getMrn());
        // Ensure it's NOT the patient UUID string
        assertNotEquals(patientId.toString(), result.get(0).getMrn(),
                "MRN must not equal patient ID string");
    }
}
