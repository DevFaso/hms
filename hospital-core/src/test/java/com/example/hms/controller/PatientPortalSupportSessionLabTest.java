package com.example.hms.controller;

import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.portal.HealthSummaryDTO;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5020, review of #1481 (Rex): the patient portal's lab reads answer the caller's own record (or one a patient
 * granted them). A patient keeps the values; a support session acting as the patient reads which tests, never the
 * values.
 */
class PatientPortalSupportSessionLabTest {

    @AfterEach
    void endSession() {
        ImpersonationContextHolder.clear();
    }

    private static List<PatientLabResultResponseDTO> oneResult() {
        PatientLabResultResponseDTO row = new PatientLabResultResponseDTO();
        row.setTestName("Glycémie");
        row.setValue("1.4");
        row.setUnit("g/L");
        row.setReferenceRange("0.7-1.1");
        return new ArrayList<>(List.of(row));
    }

    @Test
    void aPatientReadsTheirOwnValues() {
        assertThat(PatientPortalController.forSupportSession(oneResult())).singleElement()
            .satisfies(r -> assertThat(r.getValue()).isEqualTo("1.4"));
        HealthSummaryDTO summary = new HealthSummaryDTO();
        summary.setRecentLabResults(oneResult());
        assertThat(PatientPortalController.forSupportSession(summary).getRecentLabResults()).singleElement()
            .satisfies(r -> assertThat(r.getUnit()).isEqualTo("g/L"));
    }

    @Test
    void aSupportSessionActingAsThePatientReadsNoValue() {
        ImpersonationContextHolder.set(ImpersonationContext.of(UUID.randomUUID(), "support"));

        assertThat(PatientPortalController.forSupportSession(oneResult())).singleElement().satisfies(r -> {
            assertThat(r.getTestName()).isEqualTo("Glycémie");
            assertThat(r.getValue()).isNull();
            assertThat(r.getUnit()).isNull();
            assertThat(r.getReferenceRange()).isNull();
            assertThat(r.isValueWithheld()).isTrue();
        });
        HealthSummaryDTO summary = new HealthSummaryDTO();
        summary.setRecentLabResults(oneResult());
        assertThat(PatientPortalController.forSupportSession(summary).getRecentLabResults()).singleElement()
            .satisfies(r -> assertThat(r.getValue()).isNull());
    }
}
