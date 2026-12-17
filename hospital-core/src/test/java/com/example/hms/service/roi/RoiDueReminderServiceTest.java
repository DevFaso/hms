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
            Clock.fixed(DUE.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
            org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class));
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
        for (RoiRequest row : rows) {
            org.mockito.Mockito.lenient().when(roiRepository.findById(row.getId())).thenReturn(java.util.Optional.of(row));
        }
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
    @DisplayName("#1664: no active admin: nothing marked, so the admin activated later is still reminded")
    void noAdminLeavesTheReminderOwed() {
        LocalDate today = DUE.minusDays(7);
        RoiRequest r = request(hospitalA, DUE);
        awaiting(today, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of());

        assertThat(service.process(today)).isZero();

        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any(UUID.class));
        assertThat(r.getDueSoonRemindedOn()).as("not marked: nobody was told").isNull();
        assertThat(r.getDueRemindedOn()).isNull();
        verify(roiRepository, never()).saveAndFlush(any(RoiRequest.class));

        // The next daily sweep lists it again; an admin is active by then and is reminded, and only then is it marked.
        LocalDate tomorrow = today.plusDays(1);
        awaiting(tomorrow, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("admin1"));

        assertThat(service.process(tomorrow)).isEqualTo(1);

        verify(notificationService).createNotification(eq(RoiDueReminderService.SOON_KEY), any(), eq("admin1"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        assertThat(r.getDueSoonRemindedOn()).isEqualTo(tomorrow);
        assertThat(r.getDueRemindedOn()).isNull();
    }

    @Test
    @DisplayName("#1664: past its target with no admin, the 'reached' notice is still owed, then sent once an admin is active")
    void noAdminOnTheDueDayLeavesBothOwed() {
        RoiRequest r = request(hospitalA, DUE);
        awaiting(DUE, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of());

        assertThat(service.process(DUE)).isZero();
        assertThat(r.getDueSoonRemindedOn()).isNull();
        assertThat(r.getDueRemindedOn()).isNull();

        LocalDate later = DUE.plusDays(3);
        awaiting(later, r);
        when(assignmentRepository.findHospitalAdminUsernamesAt(hospitalA)).thenReturn(List.of("admin1"));

        assertThat(service.process(later)).isEqualTo(1);

        verify(notificationService).createNotification(eq(RoiDueReminderService.DUE_KEY), any(), eq("admin1"),
            eq(RoiDueReminderService.TYPE), eq(r.getId()));
        verify(notificationService, never()).createNotification(eq(RoiDueReminderService.SOON_KEY), any(),
            anyString(), anyString(), any(UUID.class));
        assertThat(r.getDueSoonRemindedOn()).isEqualTo(later);
        assertThat(r.getDueRemindedOn()).isEqualTo(later);
    }

    @Test
    @DisplayName("#1664: the sweep that retries an unremindered request runs once a day")
    void theSweepIsDaily() throws Exception {
        org.springframework.scheduling.annotation.Scheduled scheduled = RoiDueReminderService.class
            .getMethod("sendDueReminders").getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
        assertThat(scheduled.cron()).isEqualTo("${hms.roi.reminder-cron:0 30 6 * * *}");
        assertThat(RoiDueReminderService.class.getMethod("sendDueReminders")
            .getAnnotation(net.javacrumbs.shedlock.spring.annotation.SchedulerLock.class)).isNotNull();
    }
}
