package com.example.hms.service.roi;

import com.example.hms.enums.RoiRequestStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.RoiRequest;
import com.example.hms.repository.RoiRequestRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("RoiDueReminderService: one in-app reminder per request per threshold")
class RoiDueReminderServiceTest {

    private static final LocalDate DUE = LocalDate.of(2026, 12, 30);

    @Mock private RoiRequestRepository roiRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private NotificationService notificationService;

    private RoiDueReminderService service;
    private UUID hospitalA;
    private UUID hospitalB;

    @BeforeEach
    void setUp() {
        service = new RoiDueReminderService(roiRepository, assignmentRepository, notificationService,
            Clock.fixed(DUE.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        hospitalA = UUID.randomUUID();
        hospitalB = UUID.randomUUID();
    }

    private RoiRequest request(UUID hospitalId, LocalDate dueOn) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        RoiRequest r = RoiRequest.builder().hospital(hospital).dueOn(dueOn).status(RoiRequestStatus.PENDING).build();
        r.setId(UUID.randomUUID());
        return r;
    }

    private void awaiting(LocalDate today, RoiRequest... rows) {
        when(roiRepository.findAwaitingDueReminder(today, today.plusDays(7))).thenReturn(List.of(rows));
    }

    @Test
    @DisplayName("J-7: one 'due soon' notice per hospital admin, then the request is marked")
    void soonReminderOnceThenMarked() {
        LocalDate today = DUE.minusDays(7);
        RoiRequest r = request(hospitalA, DUE);
        awaiting(today, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("admin1", "admin2"));

        assertThat(service.process(today)).isEqualTo(2);

        verify(notificationService).createNotification(eq(RoiDueReminderService.SOON_KEY), any(), eq("admin1"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        verify(notificationService).createNotification(eq(RoiDueReminderService.SOON_KEY), any(), eq("admin2"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        assertThat(r.getDueSoonRemindedOn()).isEqualTo(today);
        assertThat(r.getDueRemindedOn()).isNull();

        // The next day's sweep finds nothing owed for this request: the repository query excludes it, and
        // even if it were handed back, a request already reminded for J-7 and not yet due sends nothing.
        service.process(today.plusDays(1));
        verify(notificationService, times(2)).createNotification(anyString(), any(), anyString(), anyString(), any(UUID.class));
    }

    @Test
    @DisplayName("an already-reminded request handed back before its due day sends nothing")
    void alreadyRemindedSendsNothing() {
        LocalDate today = DUE.minusDays(3);
        RoiRequest r = request(hospitalA, DUE);
        r.setDueSoonRemindedOn(DUE.minusDays(7));
        awaiting(today, r);

        assertThat(service.process(today)).isZero();

        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any(UUID.class));
    }

    @Test
    @DisplayName("due day: the 'reached' notice goes once, and marks both thresholds")
    void dueDayReminder() {
        RoiRequest r = request(hospitalA, DUE);
        r.setDueSoonRemindedOn(DUE.minusDays(7));
        awaiting(DUE, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("admin1"));

        assertThat(service.process(DUE)).isEqualTo(1);

        verify(notificationService).createNotification(eq(RoiDueReminderService.DUE_KEY), any(), eq("admin1"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        assertThat(r.getDueRemindedOn()).isEqualTo(DUE);

        // Handed back again the day after (a stale read): nothing more is owed.
        awaiting(DUE.plusDays(1), r);
        assertThat(service.process(DUE.plusDays(1))).isZero();
    }

    @Test
    @DisplayName("a request first seen past its target gets the 'reached' notice only, never the stale J-7 one")
    void firstSeenOverdue() {
        RoiRequest r = request(hospitalA, DUE.minusDays(10));
        awaiting(DUE, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("admin1"));

        service.process(DUE);

        verify(notificationService).createNotification(eq(RoiDueReminderService.DUE_KEY), any(), eq("admin1"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        verify(notificationService, never()).createNotification(eq(RoiDueReminderService.SOON_KEY), any(),
            anyString(), anyString(), any(UUID.class));
        assertThat(r.getDueSoonRemindedOn()).isEqualTo(DUE);
        assertThat(r.getDueRemindedOn()).isEqualTo(DUE);
    }

    @Test
    @DisplayName("tenancy: each request notifies only the administrators of its own hospital")
    void tenancy() {
        RoiRequest a = request(hospitalA, DUE);
        RoiRequest b = request(hospitalB, DUE);
        awaiting(DUE, a, b);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("adminA"));
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalB)).thenReturn(List.of("adminB"));

        service.process(DUE);

        verify(notificationService).createNotification(anyString(), any(), eq("adminA"), anyString(), eq(a.getId()));
        verify(notificationService).createNotification(anyString(), any(), eq("adminB"), anyString(), eq(b.getId()));
        verify(notificationService, never()).createNotification(anyString(), any(), eq("adminA"), anyString(), eq(b.getId()));
        verify(notificationService, never()).createNotification(anyString(), any(), eq("adminB"), anyString(), eq(a.getId()));
    }

    @Test
    @DisplayName("one failing request does not stall the sweep, and stays unmarked for tomorrow")
    void failureIsIsolated() {
        RoiRequest bad = request(hospitalA, DUE);
        RoiRequest good = request(hospitalB, DUE);
        awaiting(DUE, bad, good);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenThrow(new IllegalStateException("db"));
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalB)).thenReturn(List.of("adminB"));

        assertThat(service.process(DUE)).isEqualTo(1);

        assertThat(bad.getDueRemindedOn()).isNull();
        assertThat(good.getDueRemindedOn()).isEqualTo(DUE);
    }
}
