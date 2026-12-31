package com.example.hms.service.support;

import com.example.hms.exception.BusinessException;
import com.example.hms.model.Patient;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA D1077 (round 18): measures that do not apply to the patient are refused by the server too. */
class PatientMeasureRulesTest {

    private static Patient patient(String gender, LocalDate dob) {
        Patient p = new Patient();
        p.setGender(gender);
        p.setDateOfBirth(dob);
        return p;
    }

    @Test
    void aFundalHeightIsRefusedForAMan() {
        for (String male : new String[] {"MALE", "M", "male", "Homme", "masculin", "H"}) {
            var man = patient(male, null);
            assertThatThrownBy(() -> PatientMeasureRules.requireFundalHeightApplicable(man, 28))
                .isInstanceOf(BusinessException.class).hasMessage("vitals.fundalHeight.notApplicable");
        }
    }

    @Test
    void aFundalHeightIsKeptForAWomanAnUnknownSexOrNoValue() {
        assertThatCode(() -> PatientMeasureRules.requireFundalHeightApplicable(patient("FEMALE", null), 28)).doesNotThrowAnyException();
        assertThatCode(() -> PatientMeasureRules.requireFundalHeightApplicable(patient(null, null), 28)).doesNotThrowAnyException();
        assertThatCode(() -> PatientMeasureRules.requireFundalHeightApplicable(patient("MALE", null), null)).doesNotThrowAnyException();
    }

    @Test
    void aHeadCircumferenceIsAChildsMeasure() {
        LocalDate today = LocalDate.of(2026, 10, 30);
        var adult = patient("MALE", today.minusYears(65));
        assertThatThrownBy(() -> PatientMeasureRules.requireHeadCircumferenceApplicable(adult, 56.0, today))
            .isInstanceOf(BusinessException.class).hasMessage("vitals.headCircumference.notApplicable");
        var twenty = patient("F", today.minusYears(20));
        assertThatThrownBy(() -> PatientMeasureRules.requireHeadCircumferenceApplicable(twenty, 54.0, today))
            .isInstanceOf(BusinessException.class);
        assertThatCode(() -> PatientMeasureRules.requireHeadCircumferenceApplicable(
                patient("F", today.minusYears(19).minusDays(364)), 54.0, today)).doesNotThrowAnyException();
        assertThatCode(() -> PatientMeasureRules.requireHeadCircumferenceApplicable(
                patient("F", null), 54.0, today)).doesNotThrowAnyException();
    }

    /** QA D1077 (round 19): the one check every vitals write runs before the save. */
    @Test
    void theVitalSignRuleChecksBothMeasuresAgainstTheRowsPatient() {
        LocalDate today = LocalDate.of(2026, 10, 31);
        com.example.hms.model.PatientVitalSign adultRow = com.example.hms.model.PatientVitalSign.builder()
            .patient(patient("MALE", today.minusYears(67))).headCircumferenceCm(56.0).build();
        assertThatThrownBy(() -> PatientMeasureRules.requireVitalSignApplicable(adultRow, null, today))
            .isInstanceOf(BusinessException.class).hasMessage("vitals.headCircumference.notApplicable");
        com.example.hms.model.PatientVitalSign manRow = com.example.hms.model.PatientVitalSign.builder()
            .patient(patient("MALE", today.minusYears(30))).build();
        assertThatThrownBy(() -> PatientMeasureRules.requireVitalSignApplicable(manRow, 28, today))
            .isInstanceOf(BusinessException.class).hasMessage("vitals.fundalHeight.notApplicable");
        com.example.hms.model.PatientVitalSign childRow = com.example.hms.model.PatientVitalSign.builder()
            .patient(patient("FEMALE", today.minusYears(2))).headCircumferenceCm(47.0).build();
        assertThatCode(() -> PatientMeasureRules.requireVitalSignApplicable(childRow, 20, today)).doesNotThrowAnyException();
    }

    /**
     * QA r128: a maternal warning sign ticked before the form read the patient as male stayed behind the hidden
     * block and was stored. Every vitals write drops it for a recorded male (and saves the set), and keeps it
     * for anyone else.
     */
    @Test
    void maternalConcernsAreDroppedForARecordedMaleAndKeptOtherwise() {
        LocalDate today = LocalDate.of(2026, 12, 31);
        for (String male : new String[] {"MALE", "M", "Homme", "masculin", "H"}) {
            com.example.hms.model.PatientVitalSign row = com.example.hms.model.PatientVitalSign.builder()
                .patient(patient(male, today.minusYears(30))).maternalConcerns("HEADACHE,BLEEDING").build();
            assertThatCode(() -> PatientMeasureRules.requireVitalSignApplicable(row, null, today))
                .as("the set is saved, not refused").doesNotThrowAnyException();
            org.assertj.core.api.Assertions.assertThat(row.getMaternalConcerns()).as(male).isNull();
        }
        for (String other : new String[] {"FEMALE", "F", "Femme", null, ""}) {
            com.example.hms.model.PatientVitalSign row = com.example.hms.model.PatientVitalSign.builder()
                .patient(patient(other, today.minusYears(30))).maternalConcerns("HEADACHE").build();
            PatientMeasureRules.requireVitalSignApplicable(row, null, today);
            org.assertj.core.api.Assertions.assertThat(row.getMaternalConcerns()).as(String.valueOf(other))
                .isEqualTo("HEADACHE");
        }
        org.assertj.core.api.Assertions.assertThat(PatientMeasureRules.dropMaternalConcernsNotApplicable(null)).isFalse();
    }

    /** QA r128: the nurse station builds its own row; it drops them too, before its save. */
    @Test
    void theNurseStationDropsThemBeforeItSaves() throws java.io.IOException {
        String source = com.example.hms.testsupport.SourceScan.stripComments(java.nio.file.Files.readString(
            java.nio.file.Path.of("src/main/java/com/example/hms/service/impl/NurseTaskServiceImpl.java"),
            java.nio.charset.StandardCharsets.UTF_8));
        int built = source.indexOf(".maternalConcerns(com.example.hms.enums.MaternalConcern.join(");
        int dropped = source.indexOf("PatientMeasureRules.dropMaternalConcernsNotApplicable(vital)", built);
        org.assertj.core.api.Assertions.assertThat(built).isPositive();
        org.assertj.core.api.Assertions.assertThat(dropped).isPositive()
            .isLessThan(source.indexOf("vitalSignRepository.save(vital)", built));
    }
}
