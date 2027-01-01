package com.example.hms.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two aggregate charts widen no role's access: each endpoint carries exactly the rule of the
 * read beside it. Read off the annotations, so a later edit to one side fails here.
 */
class AggregateChartEndpointRolesTest {

    @Test
    @DisplayName("the monthly deaths chart is read by exactly the roles that read the mortality register")
    void monthlyDeathsFollowsTheRegister() throws NoSuchMethodException {
        String register = MortalityController.class
            .getMethod("getRegister", LocalDate.class, LocalDate.class)
            .getAnnotation(PreAuthorize.class).value();
        String monthly = MortalityController.class
            .getMethod("getMonthlyDeaths", int.class)
            .getAnnotation(PreAuthorize.class).value();

        assertThat(monthly).isEqualTo(register);
        assertThat(register).isEqualTo("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','SURGEON','MIDWIFE',"
            + "'NURSE','QUALITY_MANAGER')");
    }

    @Test
    @DisplayName("the visits-per-hospital chart is read by exactly the roles that read the top diagnoses")
    void visitsFollowTheTopDiagnoses() throws NoSuchMethodException {
        String diagnoses = MorbidityDashboardController.class
            .getMethod("topDiagnoses", String.class, String.class, UUID.class, int.class)
            .getAnnotation(PreAuthorize.class).value();
        String visits = MorbidityDashboardController.class
            .getMethod("visitsByHospital", String.class, String.class, UUID.class)
            .getAnnotation(PreAuthorize.class).value();

        assertThat(visits).isEqualTo(diagnoses);
        assertThat(diagnoses).isEqualTo("hasAnyRole('SUPER_ADMIN', 'HOSPITAL_ADMIN')");
    }
}
