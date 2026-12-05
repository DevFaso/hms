package com.example.hms.service.support;

import com.example.hms.enums.MicroCultureStatus;
import com.example.hms.enums.MicroGrowthResult;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.MicroCultureResponseDTO;
import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.security.ClinicalActor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5020 (class of D4152, coordinator's decision 2026-11-28): an administrator reads which test, for whom and
 * when, never the value; a clinician or the laboratory still reads it.
 */
class LabValueRedactionTest {

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signedInAs(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("caller", "n/a", roles));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN", "ROLE_ADMIN"})
    void anAdministratorWithNoClinicalRoleReadsAsAnAdministrator(String role) {
        signedInAs(role);
        assertThat(ClinicalActor.isAdministrativeLabReader()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_LAB_SCIENTIST", "ROLE_LAB_TECHNICIAN",
        "ROLE_LAB_MANAGER", "ROLE_LAB_DIRECTOR", "ROLE_QUALITY_MANAGER", "ROLE_PHARMACIST"})
    void anAdministratorWhoIsAlsoAClinicianReadsTheValue(String role) {
        signedInAs("ROLE_HOSPITAL_ADMIN", role);
        assertThat(ClinicalActor.isAdministrativeLabReader()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_DOCTOR", "ROLE_PATIENT", "ROLE_RECEPTIONIST"})
    void aCallerWithNoAdministrativeRoleIsNeverRedactedByThisRule(String role) {
        signedInAs(role);
        assertThat(ClinicalActor.isAdministrativeLabReader()).isFalse();
    }

    @Test
    void aPatientLabRowKeepsTheTestAndLosesTheValue() {
        PatientLabResultResponseDTO row = PatientLabResultResponseDTO.builder()
            .id(UUID.randomUUID()).testName("Kaliémie").testCode("K")
            .value("6.9").unit("mmol/L").referenceRange("3.5-5.0").status("CRITICAL").notes("hémolysé")
            .released(true).unitMismatch(true).gradeUnknown(true)
            .resultedAt(LocalDateTime.of(2026, 12, 4, 19, 56)).orderedBy("Dr Test").build();

        PatientLabResultResponseDTO out = LabValueRedaction.patientLabResults(new ArrayList<>(List.of(row))).get(0);

        assertThat(out.getValue()).isNull();
        assertThat(out.getUnit()).isNull();
        assertThat(out.getReferenceRange()).isNull();
        assertThat(out.getStatus()).isNull();
        assertThat(out.getNotes()).isNull();
        assertThat(out.isUnitMismatch()).isFalse();
        assertThat(out.isGradeUnknown()).isFalse();
        assertThat(out.getTestName()).isEqualTo("Kaliémie");
        assertThat(out.isReleased()).isTrue();
        assertThat(out.getOrderedBy()).isEqualTo("Dr Test");
    }

    @Test
    void anUnreleasedRowStillSaysPending() {
        PatientLabResultResponseDTO row = PatientLabResultResponseDTO.builder().status("PENDING").build();
        assertThat(LabValueRedaction.patientLabResults(List.of(row)).get(0).getStatus()).isEqualTo("PENDING");
    }

    @Test
    void aChartResultRowLosesTheValueAndItsFlag() {
        ChartReviewDTO.ResultEntryDTO row = ChartReviewDTO.ResultEntryDTO.builder()
            .testName("Kaliémie").resultValue("6.9").resultUnit("mmol/L").abnormalFlag("CRITICAL")
            .abnormalDirection(com.example.hms.enums.AbnormalDirection.HIGH).released(true).build();

        LabValueRedaction.chartResults(List.of(row));

        assertThat(row.getResultValue()).isNull();
        assertThat(row.getResultUnit()).isNull();
        assertThat(row.getAbnormalFlag()).isNull();
        assertThat(row.getAbnormalDirection()).isNull();
        assertThat(row.getTestName()).isEqualTo("Kaliémie");
    }

    @Test
    void anAfterVisitSummaryNamesTheTestsWithoutTheirValues() {
        AfterVisitSummaryDTO.TestResult result = AfterVisitSummaryDTO.TestResult.builder()
            .value("6.9").unit("mmol/L").referenceRange("3.5-5.0").abnormalFlag("CRITICAL").corrected(true).build();
        AfterVisitSummaryDTO summary = AfterVisitSummaryDTO.builder()
            .orderedTests(List.of(AfterVisitSummaryDTO.OrderedTest.builder()
                .kind("LAB").name("Kaliémie").status("COMPLETED").results(List.of(result)).build()))
            .build();

        LabValueRedaction.afterVisitSummary(summary);

        assertThat(result.getValue()).isNull();
        assertThat(result.getUnit()).isNull();
        assertThat(result.getReferenceRange()).isNull();
        assertThat(result.getAbnormalFlag()).isNull();
        assertThat(result.isCorrected()).isTrue();
        assertThat(summary.getOrderedTests().get(0).getName()).isEqualTo("Kaliémie");
    }

    @Test
    void aCultureReportKeepsItsRoutingFactsOnly() {
        MicroCultureResponseDTO clinical = MicroCultureResponseDTO.builder()
            .id(UUID.randomUUID()).labOrderCode("LAB-000066").labTestName("ECBU").patientName("Awa Test")
            .specimenAccessionNumber("ACC-1").status(MicroCultureStatus.values()[0])
            .growthResult(MicroGrowthResult.values()[0]).gramStain("BGN").notes("note").correctionReason("why")
            .isolates(List.of(MicroCultureResponseDTO.Isolate.builder().organismName("E. coli").build()))
            .corrections(List.of(MicroCultureResponseDTO.Correction.builder().reason("r").build()))
            .otherReportsOnOrder(List.of(MicroCultureResponseDTO.OtherReport.builder()
                .id(UUID.randomUUID()).growthResult(MicroGrowthResult.values()[0]).specimenAccessionNumber("ACC-0")
                .build()))
            .latestOnOrder(true)
            .build();

        MicroCultureResponseDTO admin = LabValueRedaction.microCulture(clinical);

        assertThat(admin.getGrowthResult()).isNull();
        assertThat(admin.getGramStain()).isNull();
        assertThat(admin.getNotes()).isNull();
        assertThat(admin.getCorrectionReason()).isNull();
        assertThat(admin.getIsolates()).isNull();
        assertThat(admin.getCorrections()).isNull();
        assertThat(admin.getOtherReportsOnOrder()).singleElement().satisfies(other -> {
            assertThat(other.getGrowthResult()).isNull();
            assertThat(other.getSpecimenAccessionNumber()).isEqualTo("ACC-0");
        });
        assertThat(admin.getLabOrderCode()).isEqualTo("LAB-000066");
        assertThat(admin.getPatientName()).isEqualTo("Awa Test");
        assertThat(admin.getStatus()).isEqualTo(clinical.getStatus());
        assertThat(admin.getLatestOnOrder()).isTrue();
    }

    @Test
    void theGeneralResultListUsesTheCriticalListsAllowlist() {
        LabResultResponseDTO clinical = LabResultResponseDTO.builder()
            .labTestName("Kaliémie").resultValue("6.9").resultUnit("mmol/L").severityFlag("CRITICAL").build();

        assertThat(LabResultAdministrativeView.results(List.of(clinical))).singleElement().satisfies(r -> {
            assertThat(r.getResultValue()).isNull();
            assertThat(r.getResultUnit()).isNull();
            assertThat(r.getSeverityFlag()).isNull();
            assertThat(r.getLabTestName()).isEqualTo("Kaliémie");
        });
    }
}
