package com.example.hms.mapper;

import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.LabTestReferenceRange;
import com.example.hms.payload.dto.LabResultReferenceRangeDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LabResultMapperProvenanceTest {

    private final LabResultMapper mapper = new LabResultMapper();

    private static LabResult result(String value, String unit, LabTestReferenceRange... ranges) {
        LabTestDefinition definition = new LabTestDefinition();
        definition.setReferenceRanges(new ArrayList<>(List.of(ranges)));
        LabOrder order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setLabTestDefinition(definition);
        LabResult result = new LabResult();
        result.setId(UUID.randomUUID());
        result.setLabOrder(order);
        result.setResultValue(value);
        result.setResultUnit(unit);
        return result;
    }

    /**
     * Critical limits far outside the range: these tests are about which
     * range grades a value, and QA D206 labels an above-range value on a
     * range with NO critical limits CRITICAL (that value is paged).
     */
    private static LabTestReferenceRange range(double min, double max, String unit) {
        double span = max - min;
        return LabTestReferenceRange.builder().minValue(min).maxValue(max).unit(unit)
            .criticalLow(min - 10 * span).criticalHigh(max + 10 * span).build();
    }

    @Test
    void anInstrumentResultCarriesItsControlIdAndItsObservationStatus() {
        LabResult row = result("5.4", "mmol/L");
        row.setSourceMessageControlId("MSG00042");
        row.setObservationResultStatus("P");

        LabResultResponseDTO dto = mapper.toResponseDTO(row);

        assertThat(dto.getSourceMessageControlId()).isEqualTo("MSG00042");
        assertThat(dto.getObservationResultStatus()).isEqualTo("P");
    }

    @Test
    void aHandEnteredResultCarriesNeither() {
        LabResultResponseDTO dto = mapper.toResponseDTO(result("5.4", "mmol/L"));

        assertThat(dto.getSourceMessageControlId()).isNull();
        assertThat(dto.getObservationResultStatus()).isNull();
    }

    @Test
    void theGradedRangeIsTheOneTheSeverityWasComputedAgainst() {
        LabResult row = result("5.4", "mmol/L", range(70, 110, "mg/dL"), range(3.9, 6.1, "mmol/L"));

        LabResultReferenceRangeDTO graded = mapper.gradedReferenceRange(row);

        assertThat(graded.getUnit()).isEqualTo("mmol/L");
        assertThat(graded.getMinValue()).isEqualTo(3.9);
        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("NORMAL");
    }

    @Test
    void aResultWhoseRangesAreAllInAnotherUnitIsNotGraded() {
        // 5.4 mmol/L against 70-110 mg/dL used to grade LOW off the first range.
        LabResult row = result("5.4", "mmol/L", range(70, 110, "mg/dL"));

        LabResultResponseDTO dto = mapper.toResponseDTO(row);

        assertThat(dto.getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_UNSPECIFIED);
        assertThat(dto.isUnitMismatch()).isTrue();
        assertThat(mapper.isUngradedForUnitMismatch(row)).isTrue();
        assertThat(mapper.gradedReferenceRange(row)).isNull();
        assertThat(mapper.toTrendPointDTO(row).getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_UNSPECIFIED);
        // Every range is still listed for staff to read; none graded the value.
        assertThat(dto.getReferenceRanges()).hasSize(1);
    }

    @Test
    void aResultInTheRangesUnitIsGradedAsBefore() {
        LabResult row = result("7.1", "MMOL/L ", range(3.5, 5.0, "mmol/L"));

        LabResultResponseDTO dto = mapper.toResponseDTO(row);

        assertThat(dto.getSeverityFlag()).isEqualTo("HIGH");
        assertThat(dto.isUnitMismatch()).isFalse();
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
    }

    @Test
    void aRangeWithNoUnitOfItsOwnStillGrades() {
        LabResult row = result("7.1", "mmol/L", range(3.5, 5.0, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
    }

    @Test
    void aUnitlessRangeAfterOneInAnotherUnitGrades() {
        LabResult row = result("7.1", "mmol/L", range(70, 110, "mg/dL"), range(3.5, 5.0, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
        assertThat(mapper.gradedReferenceRange(row).getMinValue()).isEqualTo(3.5);
    }

    @Test
    void aUnitlessRangeBeforeOneInAnotherUnitGradesTheSame() {
        LabResult row = result("7.1", "mmol/L", range(3.5, 5.0, null), range(70, 110, "mg/dL"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
        assertThat(mapper.gradedReferenceRange(row).getMinValue()).isEqualTo(3.5);
    }

    @Test
    void rangesAllInOtherUnitsGradeNothing() {
        LabResult row = result("7.1", "mmol/L", range(70, 110, "mg/dL"), range(0.7, 1.1, "g/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_UNSPECIFIED);
        assertThat(mapper.isUngradedForUnitMismatch(row)).isTrue();
        assertThat(mapper.gradedReferenceRange(row)).isNull();
    }

    @Test
    void aRangeInTheResultsUnitWinsOverAUnitlessOne() {
        LabResult row = result("7.1", "mmol/L", range(0, 100, null), range(3.5, 5.0, "mmol/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.gradedReferenceRange(row).getUnit()).isEqualTo("mmol/L");
    }

    /** As {@link #result}, on a test definition stated in {@code testUnit}. */
    private static LabResult resultOnTest(String value, String unit, String testUnit,
                                          LabTestReferenceRange... ranges) {
        LabResult row = result(value, unit, ranges);
        row.getLabOrder().getLabTestDefinition().setUnit(testUnit);
        return row;
    }

    @Test
    void aUnitlessRangeIsInTheTestsUnit_soAnotherUnitIsNotGraded() {
        // Glucose configured in mg/dL with one bare 70-110 range: 5.4 mmol/L
        // used to read LOW (and an in-range value auto-released as normal).
        LabResult row = resultOnTest("5.4", "mmol/L", "mg/dL", range(70, 110, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_UNSPECIFIED);
        assertThat(mapper.isUngradedForUnitMismatch(row)).isTrue();
        assertThat(mapper.gradedReferenceRange(row)).isNull();
    }

    @Test
    void aUnitlessRangeGradesAResultInTheTestsUnit() {
        LabResult row = resultOnTest("60", " MG/DL", "mg/dL ", range(70, 110, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("LOW");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
        assertThat(mapper.gradedReferenceRange(row).getMinValue()).isEqualTo(70.0);
    }

    @Test
    void aUnitlessRangeOnATestWithNoUnitGradesAnyUnit() {
        LabResult row = resultOnTest("7.1", "mmol/L", " ", range(3.5, 5.0, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
    }

    @Test
    void aRangesOwnUnitBeatsTheTestsUnit() {
        LabResult row = resultOnTest("7.1", "mmol/L", "mg/dL", range(70, 110, null), range(3.5, 5.0, "mmol/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.gradedReferenceRange(row).getUnit()).isEqualTo("mmol/L");
    }

    @Test
    void exponentUnitsAreDistinct() {
        // A caret inside a unit is part of it: 10^6/uL is not 10^3/uL. QA D6100: it is
        // a thousand times it, so the range is restated (0.15-0.4 x10^6/uL), never read
        // as if the two were one unit: 250 x10^6/uL is far past it, not "normal".
        LabResult row = result("250", "10^6/uL", range(150, 400, "10^3/uL"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_CRITICAL);
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
        assertThat(mapper.gradedReferenceRange(row).getUnit()).isEqualTo("10^6/uL");
        assertThat(mapper.gradedReferenceRange(row).getMaxValue()).isEqualTo(0.4);
    }

    @Test
    void anExponentUnitGradesAgainstTheSameUnit() {
        LabResult row = result("12.5", "10^9/L", range(4.0, 11.0, "10^9/L"), range(4.0, 11.0, "10^12/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("HIGH");
        assertThat(mapper.gradedReferenceRange(row).getUnit()).isEqualTo("10^9/L");
    }

    @Test
    void aResultWithNoUnitIsInTheTestsUnit() {
        // 95 on a mg/dL glucose test: graded against the bare 70-110 range
        // (effective mg/dL), never against the mmol/L one listed first.
        LabResult row = resultOnTest("95", null, "mg/dL", range(3.9, 6.1, "mmol/L"), range(70, 110, null));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("NORMAL");
        assertThat(mapper.gradedReferenceRange(row).getMinValue()).isEqualTo(70.0);
    }

    @Test
    void aResultWithNoUnitOnATestWhoseRangesAreInAnotherUnitIsNotGraded() {
        LabResult row = resultOnTest("95", " ", "mg/dL", range(3.9, 6.1, "mmol/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo(LabResultMapper.FLAG_UNSPECIFIED);
        assertThat(mapper.isUngradedForUnitMismatch(row)).isTrue();
    }

    @Test
    void aResultStatingNoUnitIsStillGradedAgainstTheFirstRange() {
        LabResult row = result("2.0", null, range(3.5, 5.0, "mmol/L"));

        assertThat(mapper.toResponseDTO(row).getSeverityFlag()).isEqualTo("LOW");
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
    }

    @Test
    void noConfiguredRangeIsNotAUnitMismatch() {
        LabResult row = result("5.4", "mmol/L");

        assertThat(mapper.toResponseDTO(row).isUnitMismatch()).isFalse();
        assertThat(mapper.isUngradedForUnitMismatch(row)).isFalse();
        assertThat(mapper.isUngradedForUnitMismatch(null)).isFalse();
    }

    @Test
    void noConfiguredRangeGradesNothing() {
        assertThat(mapper.gradedReferenceRange(result("5.4", "mmol/L"))).isNull();
        assertThat(mapper.gradedReferenceRange(null)).isNull();
    }
}
