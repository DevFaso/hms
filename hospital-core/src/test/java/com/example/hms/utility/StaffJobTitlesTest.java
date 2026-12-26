package com.example.hms.utility;

import com.example.hms.enums.JobTitle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class StaffJobTitlesTest {

    @ParameterizedTest(name = "{0} on {1}: {2}")
    @DisplayName("a title fits the roles of its own profession only")
    @CsvSource({
        "DOCTOR, ROLE_SURGEON, true", "SURGEON, ROLE_DOCTOR, true", "NURSE_PRACTITIONER, ROLE_NURSE, true",
        "LABORATORY_SCIENTIST, ROLE_LAB_SCIENTIST, true", "PHARMACIST, ROLE_PHARMACY_VERIFIER, true",
        "LAB_DIRECTOR, ROLE_LAB_MANAGER, true", "ADMINISTRATIVE_STAFF, ROLE_STORE_MANAGER, true",
        "NURSE, ROLE_DOCTOR, false", "NURSE_PRACTITIONER, ROLE_DOCTOR, false", "MIDWIFE, ROLE_NURSE, false",
        "PHARMACIST, ROLE_DOCTOR, false", "NURSE, ROLE_STORE_MANAGER, false", "ADMINISTRATIVE_STAFF, ROLE_DOCTOR, false"
    })
    void fits(JobTitle title, String roleCode, boolean expected) {
        assertThat(StaffJobTitles.fits(title, roleCode)).isEqualTo(expected);
    }
}
