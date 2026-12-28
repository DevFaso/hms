package com.example.hms.service;

import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import net.javacrumbs.shedlock.core.LockAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.context.MessageSource;
import com.example.hms.i18n.TestMessageSources;

/**
 * The critical-imaging chain (Tier 2 item 27).
 *
 * <p>Several tests here exist because the lab equivalent shipped WITHOUT the
 * behaviour and the 2026-08-21 reassessment found it: escalation that repeats
 * rather than firing once, and that widens past the person who already ignored
 * the first alert. Those are pinned, not assumed.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ImagingCriticalNotificationServiceTest {

    @Spy
    private Clock clock = Clock.systemDefaultZone();
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS)
    private com.example.hms.service.RenderingNotificationService notificationService;
    @Mock
    private SmsService smsService;
    @Mock
    private ImagingReportRepository imagingReportRepository;
    @Mock
    private StaffRepository staffRepository;
    /** Scorecard K4: the one ladder; its steps are computed for real, from the default minutes (15, 30, 60). */
    @Mock
    private com.example.hms.service.escalation.UrgentEscalationSupport ladder;
    @Mock
    private UserRepository userRepository;

    @Spy private MessageSource messageSource = TestMessageSources.bundles();

    @InjectMocks
    private ImagingCriticalNotificationService service;

    private UUID hospitalId;
    private UUID orderingUserId;
    private Hospital hospital;
    private ImagingOrder order;

    @BeforeEach
    void setUp() {
        // The body asserts it runs under the lock; unit tests have no proxy.
        LockAssert.TestHelper.makeAllAssertsPass(true);
        org.mockito.Mockito.lenient().when(ladder.due(org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any()))
            .thenAnswer(call -> com.example.hms.service.lab.CriticalResultEscalationLadder.due(call.getArgument(0),
                call.getArgument(1), call.getArgument(2),
                com.example.hms.service.lab.CriticalResultEscalationLadder.Minutes.DEFAULT, call.getArgument(4)));
        org.mockito.Mockito.lenient().when(ladder.seniors(any(), any(), any())).thenReturn(new java.util.LinkedHashSet<>());
        org.mockito.Mockito.lenient().when(ladder.addedAt(any(), any(), any())).thenReturn(java.util.Set.of());
        org.mockito.Mockito.lenient().when(ladder.openIncidents(any())).thenReturn(List.of());

        hospitalId = UUID.randomUUID();
        orderingUserId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);

        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Aminata");
        patient.setLastName("Diallo");

        order = new ImagingOrder();
        order.setId(UUID.randomUUID());
        order.setHospital(hospital);
        order.setPatient(patient);
        order.setStudyType("CT Head");
        order.setOrderingProviderUserId(orderingUserId);

        User orderingUser = new User();
        orderingUser.setId(orderingUserId);
        orderingUser.setUsername("dr.ordering");
        orderingUser.setPhoneNumber("+22370000000");
        when(userRepository.findById(orderingUserId)).thenReturn(Optional.of(orderingUser));

        when(smsService.deliversRealSms()).thenReturn(false);
        when(imagingReportRepository.save(any(ImagingReport.class))).thenAnswer(i -> i.getArgument(0));
    }

    private ImagingReport report() {
        ImagingReport report = new ImagingReport();
        report.setId(UUID.randomUUID());
        report.setHospital(hospital);
        report.setImagingOrder(order);
        report.setImpression("Large left frontal intracranial haemorrhage with midline shift.");
        return report;
    }

    private ImagingReport flagged() {
        ImagingReport report = report();
        report.setCriticalResultFlaggedAt(LocalDateTime.now());
        return report;
    }

    // ── First alert ──────────────────────────────────────────────────────

    @Test
    void notifiesTheOrderingProviderWhenAFindingIsFlagged() {
        ImagingReport report = flagged();

        service.notifyIfCritical(report);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(
            message.capture(), eq("dr.ordering"), eq("CRITICAL_IMAGING_FINDING"));
        assertThat(message.getValue()).contains("Résultat d’imagerie critique");
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
    }

    @Test
    void theAlertNamesTheReportTitleWhenTheReportHasOne() {
        ImagingReport report = flagged();
        report.setReportTitle("CT Head without contrast");

        service.notifyIfCritical(report);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(message.capture(), anyString(), anyString());
        assertThat(message.getValue()).contains("CT Head without contrast");
    }

    @Test
    void theAlertStillNamesAStudyWhenNeitherTitleNorStudyTypeIsKnown() {
        // An externally ingested study can arrive with neither. The alert still
        // has to say something a clinician can act on rather than read "null".
        ImagingReport report = flagged();
        order.setStudyType(null);

        service.notifyIfCritical(report);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(message.capture(), anyString(), anyString());
        assertThat(message.getValue()).contains("Examen d’imagerie").doesNotContain("null");
    }

    @Test
    void theAlertNeverRendersTheWordNullWhenThePatientHasNoRecordedName() {
        // getFullName() returns null for a patient with no names, which was
        // being concatenated straight into the alert: "…finding: CT Head for
        // null." That text reaches a clinician and goes out over SMS.
        ImagingReport report = flagged();
        order.getPatient().setFirstName(null);
        order.getPatient().setLastName(null);

        service.notifyIfCritical(report);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(message.capture(), anyString(), anyString());
        assertThat(message.getValue()).contains("pour patient.").doesNotContain("null");
    }

    @Test
    void doesNothingForAReportWithNoCriticalFlag() {
        service.notifyIfCritical(report());

        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    void raisesExactlyOneFirstAlertAcrossRepeatedSaves() {
        ImagingReport report = flagged();

        service.notifyIfCritical(report);
        service.notifyIfCritical(report);
        service.notifyIfCritical(report);

        verify(notificationService, times(1))
            .created(anyString(), anyString(), eq("CRITICAL_IMAGING_FINDING"));
    }

    @Test
    void stampsNotifiedEvenWithNoResolvableProviderSoTheSweepDoesNotSpin() {
        ImagingReport report = flagged();
        order.setOrderingProviderUserId(null);

        service.notifyIfCritical(report);

        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
    }

    @Test
    void aNotificationFailureNeverPropagatesIntoTheClinicalWrite() {
        ImagingReport report = flagged();
        when(notificationService.created(anyString(), anyString(), anyString()))
            .thenThrow(new IllegalStateException("notification bus down"));

        assertThatCode(() -> service.notifyIfCritical(report)).doesNotThrowAnyException();

        // Pin that the throwing path was actually exercised. Without this the
        // test would pass just as happily against a method that never notified.
        verify(notificationService).created(anyString(), anyString(), eq("CRITICAL_IMAGING_FINDING"));
    }

    @Test
    void aFailedFirstAlertIsStillStampedSoTheFindingCannotGoSilent() {
        // The sweep selects on criticalNotifiedAt IS NOT NULL. A report left
        // unstamped because the bus was down would drop out of the escalation
        // path entirely and nobody would ever be told — the exact failure this
        // service exists to prevent, arriving through the back door.
        ImagingReport report = flagged();
        when(notificationService.created(anyString(), anyString(), anyString()))
            .thenThrow(new IllegalStateException("notification bus down"));

        service.notifyIfCritical(report);

        assertThat(report.getCriticalNotifiedAt()).isNotNull();
        verify(imagingReportRepository).save(report);
    }

    /**
     * Review of #1926: the alert answers whether it told the ordering clinician. The stamp is written in every
     * case (the sweep owns the finding); only a notice that was really created for the orderer answers true.
     */
    @Test
    void theAlertSaysWhetherTheOrderingClinicianWasTold() {
        assertThat(service.notifyIfCritical(flagged())).as("told").isTrue();

        ImagingReport already = flagged();
        already.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(5));
        assertThat(service.notifyIfCritical(already)).as("announced earlier: nothing sent now").isFalse();

        ImagingReport failing = flagged();
        when(notificationService.created(anyString(), anyString(), anyString()))
            .thenThrow(new IllegalStateException("notification bus down"));
        assertThat(service.notifyIfCritical(failing)).as("the notice failed").isFalse();
        assertThat(failing.getCriticalNotifiedAt()).as("stamped for the sweep all the same").isNotNull();

        ImagingReport nobody = flagged();
        order.setOrderingProviderUserId(null);
        assertThat(service.notifyIfCritical(nobody)).as("no orderer to tell").isFalse();
        assertThat(nobody.getCriticalNotifiedAt()).isNotNull();
        assertThat(service.notifyIfCritical(null)).isFalse();
    }

    @Test
    void neverRoutesClinicalAlertsThroughTheMockSmsTransport() {
        service.notifyIfCritical(flagged());

        verify(smsService, never()).send(anyString(), anyString());
    }

    @Test
    void sendsSmsWhenTheRealTransportIsLive() {
        when(smsService.deliversRealSms()).thenReturn(true);

        service.notifyIfCritical(flagged());

        // K4: the patient's initials and nothing clinical: never the study, the impression or the full name.
        verify(smsService).send("+22370000000",
            "e-Keneya : un résultat d'imagerie critique du patient AD attend votre accusé de réception. Ouvrez e-Keneya.");
    }

    @Test
    void truncatesTheImpressionSoTheAlertFitsAnSmsAndCarriesNoFullFindings() {
        ImagingReport report = flagged();
        report.setImpression("x".repeat(400));

        service.notifyIfCritical(report);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(message.capture(), anyString(), anyString());
        assertThat(message.getValue()).hasSizeLessThan(320).contains("…");
    }

    // ── Escalation ───────────────────────────────────────────────────────

    @Test
    void theFirstStepAddsTheCoveringClinicianToTheOrderingProvider() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(20));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER,
            "dr.ordering")).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover")));

        assertThat(service.escalateOverdue()).isEqualTo(1);

        verify(notificationService).created(
            anyString(), eq("dr.ordering"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        verify(notificationService).created(
            anyString(), eq("dr.cover"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 1);
        assertThat(report.getCriticalEscalatedAt()).isNotNull();
    }

    @Test
    void aFindingWithNoStepDueIsLeftAlone() {
        ImagingReport report = flagged();
        // Notified ten minutes ago: the covering clinician's step comes at fifteen.
        report.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(10));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));

        assertThat(service.escalateOverdue()).isZero();

        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        verify(imagingReportRepository, never()).save(any());
    }

    @Test
    void theSecondStepAddsTheMedecinChefAndNeverAnAdministrator() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(35));
        report.setCriticalEscalationLevel((short) 1);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.MEDICAL_LEAD,
            "dr.ordering")).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover", "dr.chef")));

        service.escalateOverdue();

        // The ordering provider STAYS on the list — they remain the one who knows
        // the patient; widening is not a hand-off.
        for (String clinician : List.of("dr.ordering", "dr.cover", "dr.chef")) {
            verify(notificationService).created(
                anyString(), eq(clinician), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        }
        // Scorecard K4: the study, the patient's name and the impression never reach an administrator. The
        // service does not even read who the administrators are.
        verify(notificationService, times(3)).created(anyString(), anyString(), anyString());
        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(any(), anyString());
        verify(ladder, never()).openIncident(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyInt());
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 2);
    }

    @Test
    void theLastStepSaysUnresolvedAndOpensTheIncident() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(61));
        report.setCriticalEscalationLevel((short) 2);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));
        when(ladder.seniors(any(), any(), any())).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.chef")));

        service.escalateOverdue();

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(message.capture(), eq("dr.chef"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(message.getValue()).contains("NON RÉSOLU").contains("61");
        verify(ladder).openIncident(eq(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT),
            eq(report.getId()), eq(hospitalId), any(), eq(61L), eq(2));
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 3);
    }

    /** QA D4952 (r82): the covering doctor and the médecin-chef read the prescriber's notice word for word. */
    @Test
    void d4952_eachStepTellsItsRecipientWhichStepReachedThem() {
        ImagingReport cover = flagged();
        cover.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(16));
        ImagingReport lead = flagged();
        lead.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(35));
        lead.setCriticalEscalationLevel((short) 1);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(cover, lead));
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER,
            "dr.ordering")).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover")));
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.MEDICAL_LEAD,
            "dr.ordering")).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.chef")));

        service.escalateOverdue();

        ArgumentCaptor<String> toCover = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(toCover.capture(), eq("dr.cover"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(toCover.getValue()).contains("médecin de couverture");
        ArgumentCaptor<String> toChef = ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(toChef.capture(), eq("dr.chef"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(toChef.getValue()).contains("prend ce patient en charge maintenant");
        ArgumentCaptor<String> toPrescriber = ArgumentCaptor.forClass(String.class);
        verify(notificationService, times(2)).created(toPrescriber.capture(), eq("dr.ordering"),
            eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(toPrescriber.getAllValues()).allSatisfy(text -> assertThat(text)
            .startsWith("ESCALADE — résultat d’imagerie critique non acquitté :")
            .doesNotContain("couverture"));
    }

    @Test
    void escalationKeepsFiringWithNoRoundCap() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusDays(30));
        report.setCriticalEscalatedAt(LocalDateTime.now().minusDays(1).minusMinutes(1));
        report.setCriticalEscalationLevel((short) 40);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));
        when(ladder.seniors(any(), any(), any())).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.chef")));
        when(smsService.deliversRealSms()).thenReturn(true);

        service.escalateOverdue();

        // Going silent on an unacknowledged critical finding is the failure this
        // whole loop exists to prevent, so step 41 is taken like step 1; it is a daily reminder by now.
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 41);
        verify(notificationService, times(2))
            .created(anyString(), anyString(), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        // A reminder texts nobody.
        verify(smsService, never()).send(anyString(), anyString());
    }

    /** v1 of the order, critical, notified 20 minutes ago and replaced by {@code newer}. */
    private ImagingReport supersededBy(ImagingReport newer) {
        ImagingReport v1 = flagged();
        v1.setReportVersion(1);
        v1.setLatestVersion(false);
        v1.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(20));
        newer.setReportVersion(2);
        newer.setLatestVersion(true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(order.getId()))
            .thenReturn(List.of(newer, v1));
        return v1;
    }

    @Test
    void aDraftAddendumNeverSilencesTheCriticalFinding() {
        // Review of #1393 (F1): an unsigned addendum opened without the critical flag says nothing about the
        // finding; v1 keeps escalating until a clinician acknowledges it (QA D1930).
        ImagingReport v1 = supersededBy(report());
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(v1));

        assertThat(service.escalateOverdue()).isEqualTo(1);
        assertThat(v1.getCriticalEscalationLevel()).isEqualTo((short) 1);
    }

    @Test
    void aSignedAddendumWithoutTheCriticalFlagNeverSilencesTheFinding() {
        ImagingReport addendum = report();
        addendum.setSignedAt(LocalDateTime.now().minusMinutes(5));
        ImagingReport v1 = supersededBy(addendum);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(v1));

        assertThat(service.escalateOverdue()).isEqualTo(1);
        assertThat(v1.getCriticalEscalationLevel()).isEqualTo((short) 1);
    }

    @Test
    void aSignedCriticalNewerVersionTakesTheFindingOverAndTheOlderLeaves() {
        // QA D4157 (r81): v1 and its correction v3 escalated as two alerts. Once a newer signed version carries the
        // critical finding on its own ladder, v1 leaves; the newer one escalates.
        ImagingReport corrected = flagged();
        corrected.setSignedAt(LocalDateTime.now().minusMinutes(19));
        corrected.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(19));
        ImagingReport v1 = supersededBy(corrected);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(v1, corrected));

        assertThat(service.escalateOverdue()).isEqualTo(1);
        assertThat(v1.getCriticalEscalationLevel()).isNotEqualTo((short) 1);
        assertThat(corrected.getCriticalEscalationLevel()).isEqualTo((short) 1);
    }

    @Test
    void theIncidentOfAnOlderVersionClosesOnlyWhenANewerSignedCriticalVersionCarriesIt() {
        ImagingReport draft = report();
        ImagingReport v1 = supersededBy(draft);
        when(ladder.openIncidents(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT)).thenReturn(List.of(
            com.example.hms.model.UrgentAlertIncident.builder().sourceId(v1.getId()).build()));
        when(imagingReportRepository.findByIdUnscoped(v1.getId())).thenReturn(Optional.of(v1));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of());

        service.escalateOverdue();
        verify(ladder, never()).closeIncident(any(), any(), any(), any(), any());

        draft.setSignedAt(LocalDateTime.now().minusMinutes(1));
        draft.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(1));
        draft.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(1));
        service.escalateOverdue();
        verify(ladder).closeIncident(eq(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT),
            eq(v1.getId()), eq(com.example.hms.model.UrgentAlertIncident.RESOLVED_NO_LONGER_URGENT),
            org.mockito.ArgumentMatchers.isNull(), any());
    }

    @Test
    void anAcknowledgedFindingClosesItsIncident() {
        ImagingReport report = flagged();
        LocalDateTime acknowledgedAt = LocalDateTime.now().minusMinutes(2);
        report.setCriticalResultAcknowledgedAt(acknowledgedAt);
        when(ladder.openIncidents(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT)).thenReturn(List.of(
            com.example.hms.model.UrgentAlertIncident.builder().sourceId(report.getId()).build()));
        when(imagingReportRepository.findByIdUnscoped(report.getId())).thenReturn(Optional.of(report));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of());

        service.escalateOverdue();

        verify(ladder).closeIncident(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT, report.getId(),
            com.example.hms.model.UrgentAlertIncident.RESOLVED_ACKNOWLEDGED, null, acknowledgedAt);
    }

    @Test
    void r117_theIncidentClosesInTheNameOfWhoAcknowledged_andNotBeforeAnybodyDid() {
        ImagingReport report = flagged();
        service.closeAcknowledgedIncident(report);
        verify(ladder, never()).closeIncident(any(), any(), any(), any(), any());

        User clinician = new User();
        clinician.setId(UUID.randomUUID());
        com.example.hms.model.Staff staff = new com.example.hms.model.Staff();
        staff.setUser(clinician);
        LocalDateTime at = LocalDateTime.now();
        report.setCriticalResultAcknowledgedBy(staff);
        report.setCriticalResultAcknowledgedAt(at);
        service.closeAcknowledgedIncident(report);

        verify(ladder).closeIncident(com.example.hms.model.UrgentAlertIncident.SOURCE_IMAGING_REPORT, report.getId(),
            com.example.hms.model.UrgentAlertIncident.RESOLVED_ACKNOWLEDGED, clinician.getId(), at);
    }

    @Test
    void oneBadRowNeverStallsTheSweep() {
        ImagingReport good = flagged();
        good.setCriticalNotifiedAt(LocalDateTime.now().minusHours(1));
        ImagingReport bad = flagged();
        bad.setCriticalNotifiedAt(LocalDateTime.now().minusHours(1));
        bad.setHospital(null);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(bad, good));
        when(imagingReportRepository.save(bad)).thenThrow(new IllegalStateException("row is wedged"));

        assertThat(service.escalateOverdue()).isEqualTo(1);
        assertThat(good.getCriticalEscalationLevel()).isEqualTo((short) 1);
    }

    @Test
    void escalateOverdueReturnsTheBoxedCountTheLockedProxyReliesOn() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusHours(1));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));

        Integer escalated = service.escalateOverdue();

        assertThat(escalated).isEqualTo(1);
        assertThat(report.getCriticalEscalatedAt()).isNotNull();
    }

    @Test
    void escalationStampsEvenWithNobodyToNotifySoTheIntervalAdvances() {
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusHours(1));
        order.setOrderingProviderUserId(null);
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));

        service.escalateOverdue();

        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        assertThat(report.getCriticalEscalatedAt()).isNotNull();
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 1);
    }

    // ── QA R117: the finding in the In-Basket, as a critical laboratory result ──

    private com.example.hms.service.support.StaffNoticeDelivery inBasketWired(boolean clinicianHere) {
        com.example.hms.service.support.StaffNoticeDelivery delivery =
            org.mockito.Mockito.mock(com.example.hms.service.support.StaffNoticeDelivery.class);
        com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments =
            org.mockito.Mockito.mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
        when(assignments.existsActiveWitness(any(), eq(hospitalId),
            eq(ImagingCriticalNotificationService.IN_BASKET_ROLE_CODES))).thenReturn(clinicianHere);
        com.example.hms.service.support.IsolatedReads reads =
            org.mockito.Mockito.mock(com.example.hms.service.support.IsolatedReads.class);
        when(reads.attempt(any(), any())).thenAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return true;
        });
        service.setStaffNotices(delivery, assignments, reads);
        return delivery;
    }

    @SuppressWarnings("unchecked")
    private static List<String> filedTo(com.example.hms.service.support.StaffNoticeDelivery delivery, ImagingReport report) {
        ArgumentCaptor<com.example.hms.service.support.StaffNoticeDelivery.Notice> notice =
            ArgumentCaptor.forClass(com.example.hms.service.support.StaffNoticeDelivery.Notice.class);
        ArgumentCaptor<java.util.Collection<com.example.hms.service.support.StaffNoticeDelivery.Reader>> readers =
            ArgumentCaptor.forClass(java.util.Collection.class);
        // The bell keeps its own notices: none is added here.
        verify(delivery).afterCommit(notice.capture(), readers.capture(), eq(List.of()));
        assertThat(notice.getValue().referenceId()).isEqualTo(report.getId());
        assertThat(notice.getValue().referenceType()).isEqualTo("IMAGING_CRITICAL_RESULT");
        assertThat(notice.getValue().itemType()).isEqualTo(com.example.hms.enums.InBasketItemType.RESULT);
        assertThat(notice.getValue().priority()).isEqualTo(com.example.hms.enums.InBasketPriority.CRITICAL);
        return readers.getValue().stream().map(com.example.hms.service.support.StaffNoticeDelivery.Reader::username).toList();
    }

    @Test
    void r117_theFindingIsFiledInTheOrderingClinicianSInBasket() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport report = flagged();

        service.notifyIfCritical(report);

        assertThat(filedTo(delivery, report)).containsExactly("dr.ordering");
    }

    @Test
    void r117_nothingIsFiledForAClinicianWhoNoLongerWorksThere() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(false);
        ImagingReport report = flagged();

        service.notifyIfCritical(report);

        // Neither the In-Basket, the bell nor a text message for them.
        verify(delivery, never()).afterCommit(any(), any(), any());
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        verify(smsService, never()).send(anyString(), anyString());
        // The finding is stamped all the same, so the escalation sweep owns it.
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
    }

    @Test
    void aFindingWhoseOrdererNoLongerWorksThereReachesTheCoveringClinicianAtOnce() {
        inBasketWired(false);
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER, null))
            .thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover")));
        ImagingReport report = flagged();

        service.notifyIfCritical(report);

        verify(notificationService).created(
            anyString(), eq("dr.cover"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        verify(notificationService, never()).created(anyString(), eq("dr.ordering"), anyString());
        verify(ladder).smsAfterCommit(eq(java.util.Set.of("dr.cover")), any(), eq(report.getId()));
        // The first step is taken: the sweep goes on from the médecin-chef's.
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
        assertThat(report.getCriticalEscalationLevel()).isEqualTo((short) 1);
        assertThat(report.getCriticalEscalatedAt()).isNotNull();
    }

    @Test
    void aCoverThatCannotBeReadLeavesTheStepToTheSweepAndTheFindingStamped() {
        inBasketWired(false);
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER, null))
            .thenThrow(new IllegalStateException("rota unavailable"));
        ImagingReport report = flagged();

        assertThatCode(() -> service.notifyIfCritical(report)).doesNotThrowAnyException();

        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
        // The step is not marked as taken: the sweep takes it at its usual delay.
        assertThat(report.getCriticalEscalationLevel()).isNotEqualTo((short) 1);
        assertThat(report.getCriticalEscalatedAt()).isNull();
    }

    @Test
    void aFindingWithNobodyCoveringKeepsItsFirstStepForTheSweep() {
        inBasketWired(false);
        ImagingReport report = flagged();

        service.notifyIfCritical(report);

        verify(ladder, never()).smsAfterCommit(any(), any(), any());
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
        assertThat(report.getCriticalEscalationLevel()).isNotEqualTo((short) 1);
    }

    @Test
    void aRoleThatCannotBeReadIsNotTakenAsHeldAndTheWriteStands() {
        com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments =
            org.mockito.Mockito.mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
        com.example.hms.service.support.IsolatedReads reads =
            org.mockito.Mockito.mock(com.example.hms.service.support.IsolatedReads.class);
        // The role read fails in its own transaction: nothing of it runs in the caller's. The other reads work.
        when(reads.attempt(any(), any())).thenAnswer(call -> {
            if (call.getArgument(0, String.class).startsWith("orderer")) {
                return false;
            }
            call.getArgument(1, Runnable.class).run();
            return true;
        });
        service.setStaffNotices(
            org.mockito.Mockito.mock(com.example.hms.service.support.StaffNoticeDelivery.class), assignments, reads);
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER, null))
            .thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover")));
        ImagingReport report = flagged();

        assertThatCode(() -> service.notifyIfCritical(report)).doesNotThrowAnyException();

        verify(assignments, never()).existsActiveWitness(any(), any(), any());
        verify(notificationService, never()).created(anyString(), eq("dr.ordering"), anyString());
        verify(notificationService).created(
            anyString(), eq("dr.cover"), eq("CRITICAL_IMAGING_FINDING_ESCALATION"));
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
    }

    @Test
    void aCoverReadThatFailsApartFromTheWriteLeavesTheStepToTheSweep() {
        com.example.hms.service.support.IsolatedReads reads =
            org.mockito.Mockito.mock(com.example.hms.service.support.IsolatedReads.class);
        // Every isolated read fails: neither the role nor the cover is known, and the write is untouched.
        when(reads.attempt(any(), any())).thenReturn(false);
        service.setStaffNotices(
            org.mockito.Mockito.mock(com.example.hms.service.support.StaffNoticeDelivery.class),
            org.mockito.Mockito.mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class), reads);
        ImagingReport report = flagged();

        assertThatCode(() -> service.notifyIfCritical(report)).doesNotThrowAnyException();

        verify(ladder, never()).seniors(any(), any(), any());
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        assertThat(report.getCriticalNotifiedAt()).isNotNull();
        assertThat(report.getCriticalEscalationLevel()).isNotEqualTo((short) 1);
        assertThat(report.getCriticalEscalatedAt()).isNull();
    }

    @Test
    void r117_eachStepOfTheLadderFilesItForThoseItAdds() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport report = flagged();
        report.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(20));
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(report));
        when(ladder.seniors(hospitalId, com.example.hms.service.lab.CriticalResultEscalationLadder.Step.COVER,
            "dr.ordering")).thenReturn(new java.util.LinkedHashSet<>(List.of("dr.cover")));
        User cover = new User();
        cover.setId(UUID.randomUUID());
        cover.setUsername("dr.cover");
        when(userRepository.findByUsernameInIgnoreCase(org.mockito.ArgumentMatchers.argThat(
            names -> names != null && names.contains("dr.cover")))).thenReturn(List.of(cover));

        service.escalateOverdue();

        assertThat(filedTo(delivery, report)).containsExactly("dr.cover");
    }

    @Test
    void r117_anItemHandedOverToANewerVersionIsWithdrawn() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport first = flagged();
        first.setReportVersion(1);
        first.setLatestVersion(false);
        first.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(20));
        ImagingReport second = flagged();
        second.setReportVersion(2);
        second.setLatestVersion(true);
        second.setCriticalNotifiedAt(LocalDateTime.now());
        second.setReportStatus(com.example.hms.enums.ImagingReportStatus.FINAL);
        second.setSignedAt(LocalDateTime.now());
        when(imagingReportRepository.findCriticalAwaitingEscalation(any())).thenReturn(List.of(first));
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(order.getId()))
            .thenReturn(List.of(second, first));

        service.escalateOverdue();

        verify(delivery).withdraw(first.getId(), "IMAGING_CRITICAL_RESULT");
    }

    // ── QA R117-D-14: a signed report with no critical finding reaches the clinician who ordered it ──

    private ImagingReport signed(com.example.hms.enums.ImagingReportStatus status) {
        ImagingReport report = report();
        report.setReportStatus(status);
        report.setSignedAt(LocalDateTime.now());
        return report;
    }

    @SuppressWarnings("unchecked")
    private static com.example.hms.service.support.StaffNoticeDelivery.Notice signedNotice(
            com.example.hms.service.support.StaffNoticeDelivery delivery, String... readers) {
        ArgumentCaptor<com.example.hms.service.support.StaffNoticeDelivery.Notice> notice =
            ArgumentCaptor.forClass(com.example.hms.service.support.StaffNoticeDelivery.Notice.class);
        ArgumentCaptor<java.util.Collection<com.example.hms.service.support.StaffNoticeDelivery.Reader>> told =
            ArgumentCaptor.forClass(java.util.Collection.class);
        // One list: the In-Basket and the bell tell the same person.
        verify(delivery).afterCommit(notice.capture(), told.capture());
        assertThat(told.getValue().stream()
            .map(com.example.hms.service.support.StaffNoticeDelivery.Reader::username).toList())
            .containsExactly(readers);
        return notice.getValue();
    }

    @Test
    void r117d14_aSignedReportIsFiledAndRungForTheOrderingClinicianAtNormalPriority() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport report = signed(com.example.hms.enums.ImagingReportStatus.FINAL);
        order.setEncounterId(UUID.randomUUID());

        service.tellOrdererOfSignedReport(report, UUID.randomUUID(), true);

        com.example.hms.service.support.StaffNoticeDelivery.Notice notice = signedNotice(delivery, "dr.ordering");
        assertThat(notice.hospitalId()).isEqualTo(hospitalId);
        assertThat(notice.referenceType()).isEqualTo("IMAGING_REPORT_SIGNED");
        assertThat(notice.referenceId()).isEqualTo(report.getId());
        assertThat(notice.itemType()).isEqualTo(com.example.hms.enums.InBasketItemType.RESULT);
        assertThat(notice.priority()).isEqualTo(com.example.hms.enums.InBasketPriority.NORMAL);
        assertThat(notice.titleKey()).isEqualTo("imaging.signed.inBasketTitle");
        assertThat(notice.bodyKey()).isEqualTo("imaging.signed.inBasketBody");
        // The study and the patient, as the other notices; never the report's text.
        assertThat(notice.args()).containsExactly("CT Head", "Aminata Diallo");
        assertThat(notice.args().toString()).doesNotContain("haemorrhage");
        assertThat(notice.about().patientId()).isEqualTo(order.getPatient().getId());
        assertThat(notice.about().encounterId()).isEqualTo(order.getEncounterId());
        // In the application only: nothing is texted, and no bell row is written outside the delivery.
        verify(smsService, never()).send(anyString(), anyString());
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
        // The text exists in every language the staff read.
        for (java.util.Locale locale : List.of(java.util.Locale.ENGLISH, java.util.Locale.FRENCH,
                java.util.Locale.forLanguageTag("es"))) {
            for (String key : List.of(notice.titleKey(), notice.bodyKey(),
                    "imaging.signed.addendum.inBasketTitle", "imaging.signed.addendum.inBasketBody")) {
                assertThat(messageSource.getMessage(key, notice.args().toArray(), locale))
                    .contains("CT Head").doesNotContain("{").isNotEqualTo(key);
            }
        }
    }

    @Test
    void r117d14_anAddendumSignedLaterIsToldAgainUnderItsOwnReference() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport original = signed(com.example.hms.enums.ImagingReportStatus.FINAL);
        ImagingReport addendum = signed(com.example.hms.enums.ImagingReportStatus.ADDENDUM);
        UUID radiologist = UUID.randomUUID();

        service.tellOrdererOfSignedReport(original, radiologist, true);
        service.tellOrdererOfSignedReport(addendum, radiologist, true);

        ArgumentCaptor<com.example.hms.service.support.StaffNoticeDelivery.Notice> notices =
            ArgumentCaptor.forClass(com.example.hms.service.support.StaffNoticeDelivery.Notice.class);
        verify(delivery, org.mockito.Mockito.times(2)).afterCommit(notices.capture(), any());
        assertThat(notices.getAllValues()).extracting(com.example.hms.service.support.StaffNoticeDelivery.Notice::referenceId)
            .containsExactly(original.getId(), addendum.getId());
        assertThat(notices.getAllValues().get(1).titleKey()).isEqualTo("imaging.signed.addendum.inBasketTitle");
        assertThat(notices.getAllValues().get(1).bodyKey()).isEqualTo("imaging.signed.addendum.inBasketBody");
    }

    @Test
    void r117d14_theAuthorWhoOrderedTheStudyThemselvesIsNotTold() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);

        service.tellOrdererOfSignedReport(signed(com.example.hms.enums.ImagingReportStatus.FINAL), orderingUserId, true);

        verify(delivery, never()).afterCommit(any(), any());
        verify(delivery, never()).afterCommit(any(), any(), any());
    }

    @Test
    void r117d14_nobodyIsToldAtAHospitalTheOrdererNoLongerWorksAt() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(false);

        service.tellOrdererOfSignedReport(signed(com.example.hms.enums.ImagingReportStatus.FINAL), UUID.randomUUID(), true);

        verify(delivery, never()).afterCommit(any(), any());
    }

    @Test
    void r117d14_theOrdererIsCheckedAtTheHospitalOfTheOrder() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport report = signed(com.example.hms.enums.ImagingReportStatus.FINAL);
        // A report filed under another hospital than its order: the order's hospital is the scope.
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        report.setHospital(other);

        service.tellOrdererOfSignedReport(report, UUID.randomUUID(), true);

        assertThat(signedNotice(delivery, "dr.ordering").hospitalId()).isEqualTo(hospitalId);
    }

    /**
     * QA R125 (R117-D-14 seen again, twice): the finding was announced on the preliminary read and acknowledged;
     * the report was then signed, and the clinician who ordered the study heard nothing of the signature.
     */
    @Test
    void r125_aSignedReportWhoseCriticalFindingWasAnnouncedEarlierIsToldToo() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport critical = flagged();
        critical.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(40));
        critical.setReportStatus(com.example.hms.enums.ImagingReportStatus.FINAL);
        critical.setSignedAt(LocalDateTime.now());

        service.tellOrdererOfSignedReport(critical, UUID.randomUUID(), false);

        com.example.hms.service.support.StaffNoticeDelivery.Notice notice = signedNotice(delivery, "dr.ordering");
        assertThat(notice.referenceType()).isEqualTo("IMAGING_REPORT_SIGNED");
        assertThat(notice.referenceId()).isEqualTo(critical.getId());
        assertThat(notice.bodyKey()).isEqualTo("imaging.signed.inBasketBody");
        // The critical finding keeps its own item and its ladder: the signed notice is no second alarm.
        assertThat(notice.priority()).isEqualTo(com.example.hms.enums.InBasketPriority.NORMAL);
        verify(smsService, never()).send(anyString(), anyString());
    }

    @Test
    void r117d14_aCriticalFindingKeepsItsOwnNoticeAndADraftTellsNobody() {
        com.example.hms.service.support.StaffNoticeDelivery delivery = inBasketWired(true);
        ImagingReport critical = flagged();
        critical.setReportStatus(com.example.hms.enums.ImagingReportStatus.FINAL);
        critical.setSignedAt(LocalDateTime.now());
        ImagingReport draft = report();
        ImagingReport noOrderer = signed(com.example.hms.enums.ImagingReportStatus.FINAL);

        service.tellOrdererOfSignedReport(critical, UUID.randomUUID(), true);
        service.tellOrdererOfSignedReport(draft, UUID.randomUUID(), true);
        order.setOrderingProviderUserId(null);
        service.tellOrdererOfSignedReport(noOrderer, UUID.randomUUID(), true);
        service.tellOrdererOfSignedReport(null, UUID.randomUUID(), true);

        verify(delivery, never()).afterCommit(any(), any());
        verify(delivery, never()).afterCommit(any(), any(), any());
    }
}
