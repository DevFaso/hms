package com.example.hms.repository;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.Patient;
import com.example.hms.model.UrgentAlertIncident;
import com.example.hms.model.User;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.CriticalValueNotificationService;
import com.example.hms.service.ImagingCriticalNotificationService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.SmsService;
import com.example.hms.service.escalation.UrgentEscalationSupport;
import com.example.hms.service.lab.CriticalResultRecipients;
import net.javacrumbs.shedlock.core.LockAssert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.StaticMessageSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * R117-D-09: the incident of a critical imaging finding stayed open after the finding was acknowledged. The sweep runs
 * with no hospital context, and the tenant filter then answers nothing to {@code findById} of a report.
 *
 * <p>Runs the real {@code TenantAwareJpaRepository}: a mocked repository answered, and hid it.
 */
@TenantScopedDataJpaTest
@Import(PatientRepositoryRegistrationScopeTest.JpaConfig.class)
@DisplayName("R117-D-09: the imaging sweep, with no hospital context, closes the incident of an acknowledged finding")
class ImagingCriticalIncidentSweepTest {

    @Autowired private HospitalRepository hospitals;
    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private ImagingOrderRepository orders;
    @Autowired private ImagingReportRepository reports;
    @Autowired private UrgentAlertIncidentRepository incidents;

    private ImagingCriticalNotificationService service;
    private ImagingOrder order;

    @BeforeEach
    void seed() {
        LockAssert.TestHelper.makeAllAssertsPass(true);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital hospital = hospitals.save(Hospital.builder().name("Clinique Test").code("SWP").build());
        User account = users.save(User.builder().username("sweep.patient").passwordHash("hashed-secret")
            .email("sweep@example.com").phoneNumber("+22670000071").firstName("Test").lastName("Patient").build());
        Patient patient = patients.save(Patient.builder().firstName("Test").lastName("Patient")
            .dateOfBirth(LocalDate.of(1990, 3, 15)).phoneNumberPrimary("+22670000071")
            .user(account).hospitalId(hospital.getId()).build());
        order = orders.save(ImagingOrder.builder().patient(patient).hospital(hospital).modality(ImagingModality.XRAY)
            .studyType("Chest").orderedAt(LocalDateTime.now().minusHours(3)).build());

        NotificationService notifications = mock(NotificationService.class);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        UrgentEscalationSupport ladder = new UrgentEscalationSupport(mock(CriticalResultRecipients.class), hospitals,
            incidents, notifications, users, messages, mock(CriticalValueNotificationService.class));
        service = new ImagingCriticalNotificationService(Clock.systemDefaultZone(), notifications,
            mock(SmsService.class), reports, users, messages, ladder);
    }

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
        LockAssert.TestHelper.makeAllAssertsPass(false);
    }

    private ImagingReport critical(int version, boolean latest) {
        ImagingReport report = ImagingReport.builder().imagingOrder(order).hospital(order.getHospital())
            .reportStatus(ImagingReportStatus.FINAL).reportVersion(version).latestVersion(latest).build();
        report.setSignedAt(LocalDateTime.now().minusHours(2));
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusHours(2));
        report.setCriticalNotifiedAt(LocalDateTime.now().minusHours(2));
        report.setCriticalEscalatedAt(LocalDateTime.now());
        return report;
    }

    private UrgentAlertIncident incidentOf(ImagingReport report) {
        return incidents.saveAndFlush(UrgentAlertIncident.builder()
            .sourceType(UrgentAlertIncident.SOURCE_IMAGING_REPORT).sourceId(report.getId())
            .hospitalId(order.getHospital().getId()).openedAt(LocalDateTime.now().minusHours(1))
            .minutesUnacknowledged(60).recipientsTold(1).build());
    }

    @Test
    void theSweepClosesIt_evenWhenAnAddendumWithoutTheFlagFollowed() {
        ImagingReport report = critical(1, false);
        report.setCriticalResultAcknowledgedAt(LocalDateTime.now().minusMinutes(10));
        report = reports.saveAndFlush(report);
        ImagingReport addendum = critical(2, true);
        addendum.setReportStatus(ImagingReportStatus.ADDENDUM);
        addendum.setCriticalResultFlaggedAt(null);
        addendum.setCriticalNotifiedAt(null);
        reports.saveAndFlush(addendum);
        UrgentAlertIncident incident = incidentOf(report);
        HospitalContextHolder.clear();

        service.escalateOverdue();

        assertThat(incidents.findById(incident.getId()).orElseThrow().getResolution())
            .isEqualTo(UrgentAlertIncident.RESOLVED_ACKNOWLEDGED);
    }

    @Test
    void anUnansweredFindingKeepsItsIncidentOpen() {
        ImagingReport report = reports.saveAndFlush(critical(1, true));
        UrgentAlertIncident incident = incidentOf(report);
        HospitalContextHolder.clear();

        service.escalateOverdue();

        assertThat(incidents.findById(incident.getId()).orElseThrow().getResolvedAt()).isNull();
    }
}
