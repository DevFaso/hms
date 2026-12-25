package com.example.hms.service.maternity;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.enums.LaborStatus;
import com.example.hms.enums.NewbornAlertSeverity;
import com.example.hms.enums.NewbornAlertType;
import com.example.hms.enums.PostpartumAlertSeverity;
import com.example.hms.enums.PostpartumAlertType;
import com.example.hms.model.Patient;
import com.example.hms.model.labor.LaborAlert;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.model.labor.ObstetricAlertEscalation;
import com.example.hms.model.neonatal.NewbornAssessment;
import com.example.hms.model.neonatal.NewbornAssessmentAlert;
import com.example.hms.model.postpartum.PostpartumCarePlan;
import com.example.hms.model.postpartum.PostpartumObservation;
import com.example.hms.model.postpartum.PostpartumObservationAlert;
import com.example.hms.repository.LaborPartographEntryRepository;
import com.example.hms.repository.NewbornAssessmentRepository;
import com.example.hms.repository.PostpartumObservationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** QA D605: when an urgent obstetric alert stops warranting reminders. */
@ExtendWith(MockitoExtension.class)
class ObstetricAlertCurrencyTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 23, 10, 0);

    @Mock private LaborPartographEntryRepository partographRepository;
    @Mock private NewbornAssessmentRepository newbornRepository;
    @Mock private PostpartumObservationRepository postpartumRepository;
    @Mock private com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository;
    @Mock private StillbornNeonatalAlerts stillbornNeonatalAlerts;

    private ObstetricAlertCurrency currency;

    @BeforeEach
    void setUp() {
        currency = new ObstetricAlertCurrency(partographRepository, newbornRepository, postpartumRepository,
            deliveryRecordRepository, stillbornNeonatalAlerts);
    }

    private static ObstetricAlertEscalation row(String sourceType, UUID sourceId, String alertType) {
        return ObstetricAlertEscalation.builder().sourceType(sourceType).sourceId(sourceId).alertType(alertType).build();
    }

    private static LaborPartographEntry entry(LaborEpisode episode, LocalDateTime at, LaborAlertSeverity severity) {
        LaborPartographEntry e = new LaborPartographEntry();
        e.setId(UUID.randomUUID());
        e.setEpisode(episode);
        e.setObservationTime(at);
        e.setFetalHeartRateBpm(severity == LaborAlertSeverity.URGENT ? 95 : 140);
        if (severity != null) {
            e.setAlerts(List.of(LaborAlert.builder().type(LaborAlertType.FETAL_HEART_RATE).severity(severity)
                .message("m").build()));
        }
        return e;
    }

    private static LaborEpisode episode(LaborStatus status) {
        LaborEpisode ep = new LaborEpisode();
        ep.setId(UUID.randomUUID());
        ep.setStatus(status);
        return ep;
    }

    private ObstetricAlertEscalation partographRow(LaborPartographEntry source) {
        when(partographRepository.findById(source.getId())).thenReturn(Optional.of(source));
        return row(ObstetricAlertEscalationService.SOURCE_PARTOGRAPH, source.getId(), "FETAL_HEART_RATE");
    }

    // ---- R118 M-3: the labour transfer notice ----

    @Mock private com.example.hms.repository.LaborEpisodeRepository laborEpisodeRepository;

    private ObstetricAlertEscalation transferRow(String alertType, LaborStatus episodeStatus) {
        UUID episodeId = UUID.randomUUID();
        currency.setLaborEpisodeRepository(laborEpisodeRepository);
        org.mockito.Mockito.lenient().when(laborEpisodeRepository.findStatusById(episodeId))
            .thenReturn(Optional.ofNullable(episodeStatus));
        return row(ObstetricAlertEscalationService.SOURCE_TRANSFER, episodeId, alertType);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = LaborStatus.class, mode =
        org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE, names = "ACTIVE")
    void transferNoticeStopsOnceTheReceivedLabourIsOver(LaborStatus ended) {
        assertThat(currency.noLongerUrgent(transferRow("TRANSFER_IN", ended))).isTrue();
    }

    @Test
    void transferNoticeStandsWhileTheReceivedLabourIsActive() {
        assertThat(currency.noLongerUrgent(transferRow("TRANSFER_IN", LaborStatus.ACTIVE))).isFalse();
    }

    @Test
    void transferNoticeStandsWhenItsEpisodeCannotBeRead() {
        assertThat(currency.noLongerUrgent(transferRow("TRANSFER_IN", null))).isFalse();
    }

    @Test
    void departureWithoutHandoverIsClosedByAPersonOnly() {
        // Raised on an episode that is already closed: its status says nothing about whether anybody learnt it.
        assertThat(currency.noLongerUrgent(transferRow("LEFT_WITHOUT_HANDOVER", LaborStatus.LEFT_WITHOUT_HANDOVER)))
            .isFalse();
    }

    @Test
    void laterNormalPartographEntryResolves() {
        LaborEpisode ep = episode(LaborStatus.ACTIVE);
        ObstetricAlertEscalation r = partographRow(entry(ep, T0, LaborAlertSeverity.URGENT));
        when(partographRepository.findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(ep.getId(), T0))
            .thenReturn(List.of(entry(ep, T0.plusMinutes(15), null)));
        assertThat(currency.noLongerUrgent(r)).isTrue();
    }

    @Test
    void laterStillUrgentPartographEntryKeepsTheAlert() {
        LaborEpisode ep = episode(LaborStatus.ACTIVE);
        ObstetricAlertEscalation r = partographRow(entry(ep, T0, LaborAlertSeverity.URGENT));
        when(partographRepository.findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(ep.getId(), T0))
            .thenReturn(List.of(entry(ep, T0.plusMinutes(15), LaborAlertSeverity.URGENT)));
        assertThat(currency.noLongerUrgent(r)).isFalse();
    }

    @Test
    void noLaterEntryKeepsTheAlert() {
        LaborEpisode ep = episode(LaborStatus.ACTIVE);
        ObstetricAlertEscalation r = partographRow(entry(ep, T0, LaborAlertSeverity.URGENT));
        when(partographRepository.findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(ep.getId(), T0))
            .thenReturn(List.of());
        assertThat(currency.noLongerUrgent(r)).isFalse();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D658: a later partograph entry that did not chart the FHR never closes an FHR alert")
    void laterPartographEntryWithoutTheValueKeepsTheAlert() {
        LaborEpisode ep = episode(LaborStatus.ACTIVE);
        ObstetricAlertEscalation r = partographRow(entry(ep, T0, LaborAlertSeverity.URGENT));
        LaborPartographEntry withoutFhr = entry(ep, T0.plusMinutes(15), null);
        withoutFhr.setFetalHeartRateBpm(null);
        when(partographRepository.findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(ep.getId(), T0))
            .thenReturn(List.of(withoutFhr));
        assertThat(currency.noLongerUrgent(r)).isFalse();
        // The newest entry that re-measured it decides, even behind a blank one.
        when(partographRepository.findByEpisode_IdAndObservationTimeAfterOrderByObservationTimeDesc(ep.getId(), T0))
            .thenReturn(List.of(withoutFhr, entry(ep, T0.plusMinutes(10), null)));
        assertThat(currency.noLongerUrgent(r)).isTrue();
    }

    @Test
    void closedEpisodeResolves() {
        LaborPartographEntry source = entry(episode(LaborStatus.DELIVERED), T0, LaborAlertSeverity.URGENT);
        assertThat(currency.noLongerUrgent(partographRow(source))).isTrue();
    }

    @Test
    void unreadableOrUnsupersedableSourcesKeepTheAlert() {
        UUID id = UUID.randomUUID();
        when(partographRepository.findById(id)).thenReturn(Optional.empty());
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_PARTOGRAPH, id, "X"))).isFalse();
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_DELIVERY, id, "X"))).isFalse();
        assertThat(currency.noLongerUrgent(row(null, id, "X"))).isFalse();
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, null, "X"))).isFalse();
        when(newbornRepository.findById(id)).thenReturn(Optional.empty());
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, id, "X"))).isFalse();
        when(postpartumRepository.findById(id)).thenReturn(Optional.empty());
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_POSTPARTUM, id, "X"))).isFalse();
    }

    private static NewbornAssessment assessment(Patient baby, LocalDateTime at, NewbornAlertSeverity severity) {
        NewbornAssessment a = new NewbornAssessment();
        a.setId(UUID.randomUUID());
        a.setPatient(baby);
        a.setAssessmentTime(at);
        a.setRespirationsPerMin(severity == NewbornAlertSeverity.URGENT ? 90 : 45);
        if (severity != null) {
            a.setAlerts(List.of(NewbornAssessmentAlert.builder().type(NewbornAlertType.RESPIRATORY)
                .severity(severity).message("m").build()));
        }
        return a;
    }

    @Test
    @org.junit.jupiter.api.DisplayName("Review of D1424: a twin's later reading never closes the other twin's alert")
    void aTwinsLaterReadingKeepsTheAlert() {
        Patient mother = new Patient();
        mother.setId(UUID.randomUUID());
        com.example.hms.model.labor.DeliveryRecord twins = new com.example.hms.model.labor.DeliveryRecord();
        twins.setId(UUID.randomUUID());
        twins.setNumberOfInfants(2);
        NewbornAssessment source = assessment(mother, T0, NewbornAlertSeverity.URGENT);
        source.setDeliveryRecord(twins);
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));
        // The other twin's later, normal reading: same chart, same delivery.
        NewbornAssessment otherTwin = assessment(mother, T0.plusHours(1), null);
        otherTwin.setDeliveryRecord(twins);
        org.mockito.Mockito.lenient().when(newbornRepository
                .findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(mother.getId(), T0))
            .thenReturn(List.of(otherTwin));
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(), "RESPIRATORY"))).isFalse();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("CR-05: no later reading closes a danger sign, not even a normal one; only a person does")
    void aDangerSignNeverClosesOnALaterReading() {
        Patient baby = new Patient();
        baby.setId(UUID.randomUUID());
        NewbornAssessment source = assessment(baby, T0, NewbornAlertSeverity.URGENT);
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));
        org.mockito.Mockito.lenient().when(newbornRepository
                .findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(baby.getId(), T0))
            .thenReturn(List.of(assessment(baby, T0.plusHours(1), null)));
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(), "DANGER_SIGN"))).isFalse();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("Review of D1424: a singleton's own later reading closes the alert; another delivery's baby does not")
    void aSingletonIsJudgedOnItsOwnDelivery() {
        Patient mother = new Patient();
        mother.setId(UUID.randomUUID());
        com.example.hms.model.labor.DeliveryRecord delivery = new com.example.hms.model.labor.DeliveryRecord();
        delivery.setId(UUID.randomUUID());
        delivery.setNumberOfInfants(1);
        NewbornAssessment source = assessment(mother, T0, NewbornAlertSeverity.URGENT);
        source.setDeliveryRecord(delivery);
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(), "RESPIRATORY");
        NewbornAssessment same = assessment(mother, T0.plusHours(1), null);
        same.setDeliveryRecord(delivery);
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(mother.getId(), T0))
            .thenReturn(List.of(same));
        assertThat(currency.noLongerUrgent(r)).isTrue();

        com.example.hms.model.labor.DeliveryRecord another = new com.example.hms.model.labor.DeliveryRecord();
        another.setId(UUID.randomUUID());
        NewbornAssessment otherBaby = assessment(mother, T0.plusHours(1), null);
        otherBaby.setDeliveryRecord(another);
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(mother.getId(), T0))
            .thenReturn(List.of(otherBaby));
        assertThat(currency.noLongerUrgent(r)).isFalse();
    }

    @Test
    void newbornLaterAssessmentDecides() {
        Patient baby = new Patient();
        baby.setId(UUID.randomUUID());
        NewbornAssessment source = assessment(baby, T0, NewbornAlertSeverity.URGENT);
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(), "RESPIRATORY");
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(baby.getId(), T0))
            .thenReturn(List.of(assessment(baby, T0.plusHours(1), null)));
        assertThat(currency.noLongerUrgent(r)).isTrue();
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(baby.getId(), T0))
            .thenReturn(List.of(assessment(baby, T0.plusHours(1), NewbornAlertSeverity.URGENT)));
        assertThat(currency.noLongerUrgent(r)).isFalse();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D658: a later newborn assessment that measured SpO2 only never closes the glucose alert")
    void newbornLaterAssessmentWithoutTheValueKeepsTheAlert() {
        Patient baby = new Patient();
        baby.setId(UUID.randomUUID());
        NewbornAssessment source = assessment(baby, T0, null);
        source.setGlucoseMgDl(30);
        source.setAlerts(List.of(NewbornAssessmentAlert.builder().type(NewbornAlertType.GLUCOSE)
            .severity(NewbornAlertSeverity.URGENT).message("m").build()));
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(), "GLUCOSE");
        NewbornAssessment spo2Only = assessment(baby, T0.plusMinutes(5), null);
        spo2Only.setRespirationsPerMin(null);
        spo2Only.setOxygenSaturationPercent(84);
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(baby.getId(), T0))
            .thenReturn(List.of(spo2Only));
        assertThat(currency.noLongerUrgent(r)).isFalse();
        NewbornAssessment normalGlucose = assessment(baby, T0.plusMinutes(30), null);
        normalGlucose.setGlucoseMgDl(60);
        when(newbornRepository.findByPatient_IdAndAssessmentTimeAfterOrderByAssessmentTimeDesc(baby.getId(), T0))
            .thenReturn(List.of(normalGlucose, spo2Only));
        assertThat(currency.noLongerUrgent(r)).isTrue();
    }

    private static PostpartumObservation observation(PostpartumCarePlan plan, LocalDateTime at,
                                                     PostpartumAlertSeverity severity) {
        PostpartumObservation o = new PostpartumObservation();
        o.setId(UUID.randomUUID());
        o.setCarePlan(plan);
        o.setObservationTime(at);
        o.setSystolicBpMmHg(severity == PostpartumAlertSeverity.URGENT ? 80 : 115);
        o.setPulseBpm(severity == PostpartumAlertSeverity.URGENT ? 125 : 80);
        if (severity != null) {
            o.addAlert(PostpartumObservationAlert.builder().type(PostpartumAlertType.HEMORRHAGE)
                .severity(severity).message("m").build());
        }
        return o;
    }

    @Test
    void postpartumPlanAndLaterObservationDecide() {
        PostpartumCarePlan plan = new PostpartumCarePlan();
        plan.setId(UUID.randomUUID());
        plan.setActive(true);
        PostpartumObservation source = observation(plan, T0, PostpartumAlertSeverity.URGENT);
        when(postpartumRepository.findById(source.getId())).thenReturn(Optional.of(source));
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_POSTPARTUM, source.getId(), "HEMORRHAGE");
        when(postpartumRepository.findByCarePlan_IdAndObservationTimeAfterOrderByObservationTimeDesc(plan.getId(), T0))
            .thenReturn(List.of(observation(plan, T0.plusMinutes(30), PostpartumAlertSeverity.URGENT)));
        assertThat(currency.noLongerUrgent(r)).isFalse();
        when(postpartumRepository.findByCarePlan_IdAndObservationTimeAfterOrderByObservationTimeDesc(plan.getId(), T0))
            .thenReturn(List.of(observation(plan, T0.plusMinutes(30), null)));
        assertThat(currency.noLongerUrgent(r)).isTrue();
        plan.setActive(false);
        assertThat(currency.noLongerUrgent(r)).isTrue();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D658: a later postpartum observation without the vitals, or a checkbox trigger, keeps the alert")
    void postpartumLaterObservationWithoutTheValuesKeepsTheAlert() {
        PostpartumCarePlan plan = new PostpartumCarePlan();
        plan.setId(UUID.randomUUID());
        plan.setActive(true);
        PostpartumObservation source = observation(plan, T0, PostpartumAlertSeverity.URGENT);
        when(postpartumRepository.findById(source.getId())).thenReturn(Optional.of(source));
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_POSTPARTUM, source.getId(), "HEMORRHAGE");
        PostpartumObservation painOnly = observation(plan, T0.plusMinutes(30), null);
        painOnly.setSystolicBpMmHg(null);
        painOnly.setPulseBpm(null);
        when(postpartumRepository.findByCarePlan_IdAndObservationTimeAfterOrderByObservationTimeDesc(plan.getId(), T0))
            .thenReturn(List.of(painOnly));
        assertThat(currency.noLongerUrgent(r)).isFalse();
        source.setUterineAtonySuspected(true);
        assertThat(currency.noLongerUrgent(r)).as("a checkbox cannot be re-measured").isFalse();
    }

    // ── Rex on #1144: the stillbirth alert closes when a correction leaves no stillborn baby ──

    private ObstetricAlertEscalation stillbirthRow(UUID deliveryId) {
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_DELIVERY, deliveryId, "GENERAL");
        r.setAlertMessageKey("labor.alert.msg." + ObstetricAlertCurrency.STILLBIRTH_ALERT);
        return r;
    }

    @Test
    void theStillbirthAlertClosesOnceEveryBabyIsCorrectedToLive() {
        com.example.hms.model.labor.DeliveryRecord delivery = com.example.hms.model.labor.DeliveryRecord.builder()
            .numberOfInfants(1).build();
        delivery.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.LIVE);
        UUID id = UUID.randomUUID();
        when(deliveryRecordRepository.findById(id)).thenReturn(Optional.of(delivery));

        assertThat(currency.noLongerUrgent(stillbirthRow(id))).isTrue();
    }

    @Test
    void theStillbirthAlertStandsWhileABabyIsStillborn() {
        com.example.hms.model.labor.DeliveryRecord delivery = com.example.hms.model.labor.DeliveryRecord.builder()
            .numberOfInfants(1).build();
        delivery.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.STILLBORN);
        UUID id = UUID.randomUUID();
        when(deliveryRecordRepository.findById(id)).thenReturn(Optional.of(delivery));

        assertThat(currency.noLongerUrgent(stillbirthRow(id))).isFalse();
    }

    // ── Provisional 2026-11-14: neonatal-care reminders follow each baby's confirmed outcome ──

    private ObstetricAlertEscalation deliveryRow(UUID deliveryId, String code) {
        ObstetricAlertEscalation r = row(ObstetricAlertEscalationService.SOURCE_DELIVERY, deliveryId, "GENERAL");
        r.setAlertMessageKey("labor.alert.msg." + code);
        return r;
    }

    @Test
    void aNeonatalAlertACorrectionTookOffTheDeliveryStopsAndOneStillOnItStands() {
        com.example.hms.model.labor.DeliveryRecord delivery = com.example.hms.model.labor.DeliveryRecord.builder()
            .numberOfInfants(1).build();
        delivery.putBabyOutcome(1, com.example.hms.enums.BabyOutcome.STILLBORN);
        delivery.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.URGENT, "labor-preterm", "Preterm", "ga");
        UUID id = UUID.randomUUID();
        when(deliveryRecordRepository.findById(id)).thenReturn(Optional.of(delivery));

        assertThat(currency.noLongerUrgent(deliveryRow(id, "labor-apgar-critical"))).as("taken off: stops").isTrue();
        assertThat(currency.noLongerUrgent(deliveryRow(id, "labor-preterm"))).as("still on the record").isFalse();
        assertThat(currency.noLongerUrgent(deliveryRow(id, "labor-pph"))).as("maternal: until acknowledged").isFalse();
    }

    @Test
    void aStillbornBabysOwnApgarReminderStopsAndALiveTwinsDoesNot() {
        com.example.hms.model.labor.DeliveryRecord twins = new com.example.hms.model.labor.DeliveryRecord();
        twins.setId(UUID.randomUUID());
        twins.setNumberOfInfants(2);
        Patient stillborn = new Patient();
        stillborn.setId(UUID.randomUUID());
        Patient live = new Patient();
        live.setId(UUID.randomUUID());
        NewbornAssessment ofStillborn = assessment(stillborn, T0, NewbornAlertSeverity.URGENT);
        ofStillborn.setDeliveryRecord(twins);
        NewbornAssessment ofLive = assessment(live, T0, NewbornAlertSeverity.URGENT);
        ofLive.setDeliveryRecord(twins);
        when(newbornRepository.findById(ofStillborn.getId())).thenReturn(Optional.of(ofStillborn));
        when(newbornRepository.findById(ofLive.getId())).thenReturn(Optional.of(ofLive));
        when(stillbornNeonatalAlerts.confirmedStillborn(stillborn.getId())).thenReturn(true);
        when(stillbornNeonatalAlerts.confirmedStillborn(live.getId())).thenReturn(false);

        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, ofStillborn.getId(),
            "APGAR"))).isTrue();
        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, ofLive.getId(),
            "APGAR"))).isFalse();
    }

    @Test
    void aConfirmedStillbirthNeverStopsAnotherKindOfNewbornAlert() {
        Patient stillborn = new Patient();
        stillborn.setId(UUID.randomUUID());
        NewbornAssessment source = assessment(stillborn, T0, NewbornAlertSeverity.URGENT);
        when(newbornRepository.findById(source.getId())).thenReturn(Optional.of(source));

        assertThat(currency.noLongerUrgent(row(ObstetricAlertEscalationService.SOURCE_NEWBORN, source.getId(),
            "RESPIRATORY"))).isFalse();
    }
}
