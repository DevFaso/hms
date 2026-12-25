package com.example.hms.service.vitals;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.model.neonatal.NewbornAssessment;
import com.example.hms.model.postpartum.PostpartumObservation;
import com.example.hms.repository.PatientVitalSignRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("QA D2580: maternity readings are charted where the chart reads")
class MaternityVitalChartingTest {

    private PatientVitalSignRepository repository;
    private VitalSignJudgement judgement;
    private MaternityVitalCharting charting;
    private Patient mother;
    private Hospital hospital;
    private final LocalDateTime at = LocalDateTime.of(2026, 11, 20, 0, 30);

    @BeforeEach
    void setUp() {
        repository = mock(PatientVitalSignRepository.class);
        judgement = mock(VitalSignJudgement.class);
        when(repository.save(any(PatientVitalSign.class))).thenAnswer(inv -> inv.getArgument(0));
        charting = new MaternityVitalCharting(repository, judgement);
        mother = new Patient();
        mother.setId(UUID.randomUUID());
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
    }

    @Test
    void partographMaternalVitalsAreChartedOnTheMotherFlaggedByTheirAlert() {
        LaborPartographEntry entry = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at).pulseBpm(118).systolicBpMmHg(162).diastolicBpMmHg(112).temperatureCelsius(38.4)
            .fetalHeartRateBpm(100).build();
        entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.URGENT, "c", "m", "t");

        PatientVitalSign vital = charting.chartLaborPartographEntry(entry);

        assertThat(vital.getPatient()).isSameAs(mother);
        assertThat(vital.getSource()).isEqualTo(MaternityVitalCharting.SOURCE_LABOR);
        assertThat(vital.getRecordedAt()).isEqualTo(at);
        assertThat(vital.getSystolicBpMmHg()).isEqualTo(162);
        assertThat(vital.getDiastolicBpMmHg()).isEqualTo(112);
        assertThat(vital.getHeartRateBpm()).isEqualTo(118);
        assertThat(vital.getTemperatureCelsius()).isEqualTo(38.4);
        assertThat(vital.isClinicallySignificant()).isTrue();
        verify(judgement).judge(vital);
        // NEWS2 escalates as for every vitals write, without the judgement: the maternity service
        // raised its own severe-pressure and newborn alerts, which are not sent twice.
        verify(judgement).escalate(org.mockito.ArgumentMatchers.eq(vital), org.mockito.ArgumentMatchers.isNull(),
            org.mockito.ArgumentMatchers.eq(mother.getId()), org.mockito.ArgumentMatchers.eq(hospital.getId()),
            org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
            // Review of #1237: an URGENT maternity alert already paged for this reading: NEWS2 does not page twice.
            // Review of #1241: it is about the mother's own values, so it covers her maternal page too.
            org.mockito.ArgumentMatchers.eq(new VitalSignJudgement.MaternityCover(true, true)));
    }

    @Test
    void aFetalOnlyEntryChartsNothingOnTheMother() {
        LaborPartographEntry entry = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at).fetalHeartRateBpm(100).cervicalDilationCm(6).build();

        assertThat(charting.chartLaborPartographEntry(entry)).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void postpartumVitalsAreCharted() {
        PostpartumObservation obs = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at).systolicBpMmHg(162).diastolicBpMmHg(104).pulseBpm(96).respirationsPerMin(20)
            .temperatureCelsius(37.2).painScore(3).build();

        PatientVitalSign vital = charting.chartPostpartumObservation(obs);

        ArgumentCaptor<PatientVitalSign> saved = ArgumentCaptor.forClass(PatientVitalSign.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue()).isSameAs(vital);
        assertThat(vital.getSource()).isEqualTo(MaternityVitalCharting.SOURCE_POSTPARTUM);
        assertThat(vital.getSystolicBpMmHg()).isEqualTo(162);
        assertThat(vital.getRespiratoryRateBpm()).isEqualTo(20);
        assertThat(vital.getPainScore()).isEqualTo(3);
    }

    @Test
    void newbornVitalsAreChartedOnTheBabyOnly() {
        Patient baby = new Patient();
        baby.setId(UUID.randomUUID());
        NewbornAssessment assessment = NewbornAssessment.builder().patient(baby).hospital(hospital)
            .assessmentTime(at).temperatureCelsius(35.4).heartRateBpm(182).respirationsPerMin(68)
            .oxygenSaturationPercent(89).build();

        PatientVitalSign vital = charting.chartNewbornAssessment(assessment, true);

        assertThat(vital.getPatient()).isSameAs(baby);
        assertThat(vital.getSource()).isEqualTo(MaternityVitalCharting.SOURCE_NEWBORN);
        assertThat(vital.getSpo2Percent()).isEqualTo(89);
        assertThat(vital.getHeartRateBpm()).isEqualTo(182);
        assertThat(vital.getRespiratoryRateBpm()).isEqualTo(68);
    }

    @Test
    void aNewbornAssessmentLeftOnTheMothersChartIsNotChartedAsHerVitals() {
        NewbornAssessment assessment = NewbornAssessment.builder().patient(mother).hospital(hospital)
            .assessmentTime(at).heartRateBpm(182).build();

        assertThat(charting.chartNewbornAssessment(assessment, false)).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void review1237_onlyCautionOrUrgentAlertsFlagTheRow_andNews2StillPagesWithoutAnUrgentOne() {
        LaborPartographEntry info = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at).systolicBpMmHg(118).build();
        info.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.INFO, "c", "m", "t");
        assertThat(charting.chartLaborPartographEntry(info).isClinicallySignificant()).isFalse();

        LaborPartographEntry caution = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at).systolicBpMmHg(88).pulseBpm(132).build();
        caution.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION, "c", "m", "t");
        PatientVitalSign vital = charting.chartLaborPartographEntry(caution);
        assertThat(vital.isClinicallySignificant()).isTrue();
        // No URGENT alert covered either reading (a low pressure and fast pulse): the NEWS2 page fires (safety net).
        verify(judgement, times(2)).escalate(any(), org.mockito.ArgumentMatchers.isNull(),
            any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(VitalSignJudgement.MaternityCover.NONE));
    }

    @Test
    void review1237_anApgarNoticeNeitherFlagsNorCoversTheNewbornRow() {
        Patient baby = new Patient();
        baby.setId(UUID.randomUUID());
        NewbornAssessment assessment = NewbornAssessment.builder().patient(baby).hospital(hospital)
            .assessmentTime(at).heartRateBpm(140).build();
        assessment.addAlert(com.example.hms.model.neonatal.NewbornAssessmentAlert.builder()
            .type(com.example.hms.enums.NewbornAlertType.APGAR)
            .severity(com.example.hms.enums.NewbornAlertSeverity.URGENT).code("apgar").message("m").build());
        PatientVitalSign vital = charting.chartNewbornAssessment(assessment, true);
        assertThat(vital.isClinicallySignificant()).isFalse();
        verify(judgement).escalate(org.mockito.ArgumentMatchers.eq(vital), org.mockito.ArgumentMatchers.isNull(),
            any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(VitalSignJudgement.MaternityCover.NONE));
    }

    @Test
    void review1237_aCorrectionRetiresTheChartedRowOfTheObservationItSupersedes() {
        PostpartumObservation original = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at.minusMinutes(30)).systolicBpMmHg(190).build();
        PatientVitalSign oldRow = PatientVitalSign.builder().patient(mother).build();
        when(repository.findByPatient_IdAndHospital_IdAndSourceAndRecordedAt(mother.getId(), hospital.getId(),
            MaternityVitalCharting.SOURCE_POSTPARTUM, at.minusMinutes(30))).thenReturn(java.util.List.of(oldRow));
        PostpartumObservation corrected = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at.minusMinutes(30)).systolicBpMmHg(130).supersedesObservation(original).build();

        charting.chartPostpartumObservation(corrected);

        verify(repository).deleteAll(java.util.List.of(oldRow));
    }

    @Test
    void review1237_aCorrectionWithNoChartedRowOrNoTimeDeletesNothing_andAnEmptyRecordChartsNothing() {
        PostpartumObservation untimed = PostpartumObservation.builder().patient(mother).hospital(hospital).build();
        PostpartumObservation corrected = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at).supersedesObservation(untimed).build();
        // The corrected observation records no vital sign: nothing charted, and the untimed original has no row.
        assertThat(charting.chartPostpartumObservation(corrected)).isNull();

        PostpartumObservation original = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at.minusMinutes(10)).build();
        when(repository.findByPatient_IdAndHospital_IdAndSourceAndRecordedAt(mother.getId(), hospital.getId(),
            MaternityVitalCharting.SOURCE_POSTPARTUM, at.minusMinutes(10))).thenReturn(java.util.List.of());
        charting.chartPostpartumObservation(PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at).supersedesObservation(original).build());

        verify(repository, org.mockito.Mockito.never()).deleteAll(any());
        verify(repository, org.mockito.Mockito.never()).save(any());
        assertThat(charting.chartPostpartumObservation(null)).isNull();
        assertThat(charting.chartLaborPartographEntry(null)).isNull();
        assertThat(charting.chartNewbornAssessment(null, true)).isNull();
    }

    @Test
    void review1237_theRecordersAssignmentAtAnotherHospitalIsNotCarried() {
        com.example.hms.model.Hospital other = new com.example.hms.model.Hospital();
        other.setId(UUID.randomUUID());
        com.example.hms.model.UserRoleHospitalAssignment elsewhere = new com.example.hms.model.UserRoleHospitalAssignment();
        elsewhere.setHospital(other);
        com.example.hms.model.Staff staff = new com.example.hms.model.Staff();
        staff.setAssignment(elsewhere);
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setUsername("midwife.a");
        staff.setUser(user);
        LaborPartographEntry entry = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .recordedByStaff(staff).systolicBpMmHg(120).build();

        PatientVitalSign vital = charting.chartLaborPartographEntry(entry);

        assertThat(vital.getRecordedByAssignment()).isNull();
        assertThat(vital.getRecordedAt()).isNotNull();
        verify(judgement).escalate(any(), org.mockito.ArgumentMatchers.isNull(), any(), any(),
            org.mockito.ArgumentMatchers.eq("midwife.a"), any(), org.mockito.ArgumentMatchers.eq(VitalSignJudgement.MaternityCover.NONE));
    }

    @Test
    void policy20261120_theChartedRowCarriesOnlyTheMaternalWarning_andBleedingIsAConcern() {
        MaternalEarlyWarning.Score score = MaternalEarlyWarning.score(new MaternalEarlyWarningRules(),
            PatientVitalSign.builder().heartRateBpm(125).build(), false);
        when(judgement.judge(any())).thenReturn(new VitalSignJudgement.Judgement(false,
            java.util.List.of(), new SevereHypertension.Verdict(SevereHypertension.Scope.POSTPARTUM,
                SevereHypertension.Level.URGENT), score));
        PostpartumObservation obs = PostpartumObservation.builder().patient(mother).hospital(hospital)
            .observationTime(at).systolicBpMmHg(118).pulseBpm(125).excessiveBleeding(true).build();

        PatientVitalSign vital = charting.chartPostpartumObservation(obs);

        // « Saignement excessif » is the score's additional concern "significant vaginal bleeding".
        assertThat(vital.getMaternalConcerns()).isEqualTo("VAGINAL_BLEEDING");
        ArgumentCaptor<VitalSignJudgement.Judgement> passed = ArgumentCaptor.forClass(VitalSignJudgement.Judgement.class);
        verify(judgement).escalate(any(), passed.capture(), any(), any(), any(), any(),
            org.mockito.ArgumentMatchers.eq(VitalSignJudgement.MaternityCover.NONE));
        // The maternal warning is carried; the severe pressure the postpartum screen already alerted on is not.
        assertThat(passed.getValue().maternal()).isSameAs(score);
        assertThat(passed.getValue().bloodPressure().raised()).isFalse();
        assertThat(passed.getValue().newborn()).isFalse();
    }

    @Test
    void review1241_aFetalAlertDoesNotCoverTheMothersMaternalPage() {
        // FHR 100 raises an URGENT fetal alert; the mother's own values (pulse 124, 92/55, 37.6 °C) raise
        // only CAUTIONs. The team was paged about the baby, not about her.
        LaborPartographEntry entry = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at).fetalHeartRateBpm(100).pulseBpm(124).systolicBpMmHg(92).diastolicBpMmHg(55)
            .temperatureCelsius(37.6).build();
        entry.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "m", "t");
        entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION, "labor-maternal-tachycardia", "m", "t");
        entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION, "labor-maternal-shock", "m", "t");

        charting.chartLaborPartographEntry(entry);

        // NEWS2 stays covered by any URGENT alert (#1237); her maternal early-warning page is not.
        verify(judgement).escalate(any(), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any(),
            org.mockito.ArgumentMatchers.eq(new VitalSignJudgement.MaternityCover(true, false)));

        // The action line (labour progress) is not about her values either.
        LaborPartographEntry slow = LaborPartographEntry.builder().patient(mother).hospital(hospital)
            .observationTime(at.plusMinutes(30)).pulseBpm(124).build();
        slow.addAlert(LaborAlertType.LABOR_PROGRESS, LaborAlertSeverity.URGENT, "labor-action-line", "m", "t");
        charting.chartLaborPartographEntry(slow);
        verify(judgement, times(2)).escalate(any(), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any(),
            org.mockito.ArgumentMatchers.eq(new VitalSignJudgement.MaternityCover(true, false)));
    }

    /** QA r117: the reading before a blood unit is started is judged and escalated in full, like a nurse-station set. */
    @Test
    void theVitalSignsBeforeABloodUnitAreChartedJudgedAndEscalated_andAStartWithNoneChartsNothing() {
        com.example.hms.model.TransfusionAdministration start = com.example.hms.model.TransfusionAdministration.builder()
            .patient(mother).hospital(hospital).startedAt(at)
            .baselineTemperatureCelsius(new java.math.BigDecimal("39.4")).baselineHeartRateBpm(128)
            .baselineSystolicBpMmHg(92).baselineDiastolicBpMmHg(58).baselineRespiratoryRateBpm(26)
            .baselineSpo2Percent(91).build();
        VitalSignJudgement.Judgement judged = mock(VitalSignJudgement.Judgement.class);
        when(judgement.judge(any(PatientVitalSign.class))).thenReturn(judged);

        PatientVitalSign vital = charting.chartTransfusionBaseline(start);

        assertThat(vital.getSource()).isEqualTo(MaternityVitalCharting.SOURCE_TRANSFUSION_BASELINE);
        assertThat(vital.getPatient()).isSameAs(mother);
        assertThat(vital.getRecordedAt()).isEqualTo(at);
        assertThat(vital.getTemperatureCelsius()).isEqualTo(39.4);
        assertThat(vital.getHeartRateBpm()).isEqualTo(128);
        assertThat(vital.getSystolicBpMmHg()).isEqualTo(92);
        assertThat(vital.getDiastolicBpMmHg()).isEqualTo(58);
        assertThat(vital.getRespiratoryRateBpm()).isEqualTo(26);
        assertThat(vital.getSpo2Percent()).isEqualTo(91);
        verify(judgement).escalate(vital, judged, mother.getId(), hospital.getId(), null, null);

        assertThat(charting.chartTransfusionBaseline(com.example.hms.model.TransfusionAdministration.builder()
            .patient(mother).hospital(hospital).startedAt(at).build())).isNull();
        verify(repository, times(1)).save(any(PatientVitalSign.class));
    }
}
