package com.example.hms.service.maternity;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** QA D4902 (r82): which departments' on-call shifts take an obstetric or newborn first notice. */
class ObstetricDepartmentsTest {

    @ParameterizedTest
    @CsvSource(delimiter = ';', nullValues = "-", value = {
        "Maternité;MAT;true",
        "Gynécologie-obstétrique;GO;true",
        "Obstetrics and Gynaecology;-;true",
        "Salle d'accouchement;SA;true",
        "Labour ward;LW;true",
        "Service 3;OBS;true",
        "Médecine générale;MG;false",
        "Urgences;URG;false",
        "Pédiatrie;PED;false",
        "Chirurgie;CHIR;false",
        "-;-;false"
    })
    void aShiftTakesObstetricNoticesOnlyInAMaternityOrObstetricDepartment(String name, String code, boolean expected) {
        assertThat(ObstetricDepartments.isObstetric(code, name)).as(name + " / " + code).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void aShiftWithNoDepartmentIsNoDepartments() {
        assertThat(ObstetricDepartments.isObstetric(null)).isFalse();
    }
}
