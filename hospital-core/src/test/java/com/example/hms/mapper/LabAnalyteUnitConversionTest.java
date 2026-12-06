package com.example.hms.mapper;

import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.LabTestReferenceRange;
import com.example.hms.model.Patient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * QA D6100 (r94, High): a fasting glucose configured in g/L received a value in
 * mmol/L and was shown « Non évalué : unités différentes », so a dangerous
 * glycaemia was never flagged abnormal or critical. The class: any result whose
 * unit differs from its ranges' unit skipped grading when the conversion needed
 * the analyte (a molar mass) or crossed spellings of a count or an activity.
 *
 * <p>The limits below are illustrative (they pin the conversion, not clinical
 * values): glucose 0.70-1.10 g/L, critical 0.40 / 4.0 g/L.
 */
class LabAnalyteUnitConversionTest {

    private final LabResultMapper mapper = new LabResultMapper();

    private static LabResult result(String testName, String testCode, String testUnit,
                                    List<LabTestReferenceRange> ranges, String value, String unit) {
        LabTestDefinition definition = new LabTestDefinition();
        definition.setName(testName);
        definition.setTestCode(testCode);
        definition.setUnit(testUnit);
        definition.setReferenceRanges(new ArrayList<>(ranges));
        Patient patient = new Patient();
        patient.setGender("MALE");
        patient.setDateOfBirth(LocalDate.of(1980, 1, 1));
        LabOrder order = new LabOrder();
        order.setLabTestDefinition(definition);
        order.setPatient(patient);
        LabResult result = new LabResult();
        result.setId(UUID.randomUUID());
        result.setLabOrder(order);
        result.setResultValue(value);
        result.setResultUnit(unit);
        result.setResultDate(LocalDate.of(2026, 12, 6).atTime(9, 0));
        return result;
    }

    private static List<LabTestReferenceRange> range(double min, double max, Double criticalLow, Double criticalHigh,
                                                     String unit) {
        return List.of(LabTestReferenceRange.builder().minValue(min).maxValue(max)
            .criticalLow(criticalLow).criticalHigh(criticalHigh).unit(unit).gender("ALL").build());
    }

    private static LabResult fastingGlucose(String value, String unit) {
        return result("Glycémie à jeun", "GLYJ", "g/L", range(0.70, 1.10, 0.40, 4.0, "g/L"), value, unit);
    }

    /** The defect: 7.0 mmol/L on a g/L range is 1.26 g/L, above 1.10: abnormal, never "units differ". */
    @Test
    void sevenMmolPerLitreOnAGramsPerLitreRangeIsAbnormal() {
        LabResult result = fastingGlucose("7.0", "mmol/L");

        assertThat(mapper.isUngradedForUnitMismatch(result)).isFalse();
        assertThat(mapper.severityFlagOf(result)).isEqualTo("HIGH");
        assertThat(mapper.toResponseDTO(result).isUnitMismatch()).isFalse();
    }

    /** A critical value in another unit takes the critical path (the alert, the page). */
    @ParameterizedTest
    @CsvSource({
        "25, mmol/L, CRITICAL",
        "2.0, mmol/L, CRITICAL",
        "5.0, mmol/L, NORMAL",
        "3.5, mmol/L, LOW",
        "450, mg/dL, CRITICAL",
        "126, mg/dL, HIGH",
        "90, mg/dl, NORMAL",
        "25000, µmol/L, CRITICAL",
        "25, MMOL/L, CRITICAL",
    })
    void glucoseInEveryUnitIsGradedOnTheGramsPerLitreRange(String value, String unit, String expected) {
        LabResult result = fastingGlucose(value, unit);

        assertThat(mapper.severityFlagOf(result)).isEqualTo(expected);
        assertThat(mapper.raisesCriticalAlert(mapper.severityFlagOf(result)))
            .isEqualTo(LabResultMapper.FLAG_CRITICAL.equals(expected));
        assertThat(mapper.isUngradedForUnitMismatch(result)).isFalse();
    }

    @Test
    void theRangeShownBesideAMmolValueIsRestatedInMmolToFourDigits() {
        var graded = mapper.gradedReferenceRange(fastingGlucose("7.0", "mmol/L"));

        assertThat(graded.getUnit()).isEqualTo("mmol/L");
        assertThat(graded.getMinValue()).isEqualTo(3.885);
        assertThat(graded.getMaxValue()).isEqualTo(6.106);
        assertThat(graded.getCriticalLow()).isEqualTo(2.220);
        assertThat(graded.getCriticalHigh()).isEqualTo(22.20);
    }

    /** Creatinine: 1 mg/dL = 88.4 µmol/L (KDIGO); a µmol/L range grades mg/dL and mg/L values. */
    @ParameterizedTest
    @CsvSource({
        "1.5, mg/dL, HIGH",
        "4.5, mg/dL, CRITICAL",
        "9, mg/L, NORMAL",
        "0.5, mg/dL, LOW",
    })
    void creatinineConvertsBetweenMassAndMolar(String value, String unit, String expected) {
        LabResult result = result("Créatinine", "CREAT", "µmol/L", range(62, 106, null, 354.0, "µmol/L"), value, unit);

        assertThat(mapper.severityFlagOf(result)).isEqualTo(expected);
    }

    /** Urea: 1 g/L = 16.65 mmol/L. */
    @ParameterizedTest
    @CsvSource({
        "10, mmol/L, HIGH",
        "40, mmol/L, CRITICAL",
        "5, mmol/L, NORMAL",
    })
    void ureaConvertsBetweenMassAndMolar(String value, String unit, String expected) {
        LabResult result = result("Urée", "UREE", "g/L", range(0.15, 0.45, null, 2.0, "g/L"), value, unit);

        assertThat(mapper.severityFlagOf(result)).isEqualTo(expected);
    }

    /** Haemoglobin g/dL and g/L are both masses: a power of ten, no analyte needed. */
    @Test
    void haemoglobinInGramsPerLitreIsGradedOnAGramsPerDecilitreRange() {
        LabResult result = result("Hémoglobine", "HB", "g/dL", range(12, 16, 7.0, 20.0, "g/dL"), "65", "g/L");

        assertThat(mapper.severityFlagOf(result)).isEqualTo(LabResultMapper.FLAG_CRITICAL);
    }

    /** Cell counts: G/L is 10^9/L, /mm3 is 10^6/L; never grams. */
    @ParameterizedTest
    @CsvSource({
        "12000, /mm3, HIGH",
        "5, G/L, NORMAL",
        "5000, /µL, NORMAL",
        "2, x10^9/L, LOW",
        "11, 10^3/µL, HIGH",
    })
    void cellCountSpellingsConvert(String value, String unit, String expected) {
        LabResult result = result("Leucocytes", "GB", "10^9/L", range(4, 10, null, null, "10^9/L"), value, unit);

        assertThat(mapper.severityFlagOf(result)).isEqualTo(expected);
    }

    /** International units: UI/L, U/L and IU/L are one unit; mUI/mL is UI/L. */
    @ParameterizedTest
    @CsvSource({
        "80, UI/L, HIGH",
        "30, IU/L, NORMAL",
        "80, mUI/mL, HIGH",
    })
    void activitySpellingsConvert(String value, String unit, String expected) {
        LabResult result = result("ALAT", "ALT", "U/L", range(0, 40, null, null, "U/L"), value, unit);

        assertThat(mapper.severityFlagOf(result)).isEqualTo(expected);
    }

    /** What still cannot be converted is still flagged for the validator, never guessed. */
    @Test
    void aUnitThatConvertsToNoRangeIsStillUngradedAndFlagged() {
        LabResult equivalents = fastingGlucose("7.0", "mEq/L");
        LabResult bun = result("Azote uréique (BUN)", "BUN", "mg/dL", range(7, 20, null, null, "mg/dL"), "10", "mmol/L");

        assertThat(mapper.isUngradedForUnitMismatch(equivalents)).isTrue();
        assertThat(mapper.isUngradedForUnitMismatch(bun))
            .as("urea nitrogen is not urea: no molar mass is guessed").isTrue();
        assertThat(mapper.gradableUnitsOf(equivalents)).containsExactly("g/L");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", value = {
        "Glycémie à jeun | GLYJ | GLUCOSE",
        "Fasting glucose | - | GLUCOSE",
        "Glucemia | - | GLUCOSE",
        "Anything | GLU | GLUCOSE",
        "Créatininémie | - | CREATININE",
        "Creatinine | CREA | CREATININE",
        "Urée sanguine | - | UREA",
        "Potassium | K | MONOVALENT_ION",
        "Hémoglobine glyquée (HbA1c) | HBA1C | NULL",
        "Glucose-6-phosphate déshydrogénase | G6PD | NULL",
        "Clairance de la créatinine | - | NULL",
        "Rapport albumine/créatinine | - | NULL",
        "Azote uréique | BUN | NULL",
        "Urée / créatinine | - | NULL",
        "Créatine kinase | CK | NULL",
        "Calcium | CA | NULL",
    })
    void theAnalyteIsReadFromTheNameOrCodeAndNeverGuessed(String name, String code, String expected) {
        LabUnitConversion.Analyte analyte = LabUnitConversion.analyteOf(name, code);

        assertThat(analyte == null ? "NULL" : analyte.name()).isEqualTo(expected);
    }

    /** The factors of the SI conversion tables, pinned. */
    @Test
    void factorsMatchThePublishedConversionFactors() {
        assertThat(factor("mmol/L", "mg/dL", LabUnitConversion.Analyte.GLUCOSE)).isCloseTo(18.016, within(1e-9));
        assertThat(factor("g/L", "mmol/L", LabUnitConversion.Analyte.GLUCOSE)).isCloseTo(5.5506, within(1e-4));
        assertThat(factor("mg/dL", "µmol/L", LabUnitConversion.Analyte.CREATININE)).isCloseTo(88.40, within(0.01));
        assertThat(factor("g/L", "mmol/L", LabUnitConversion.Analyte.UREA)).isCloseTo(16.65, within(0.01));
        assertThat(factor("mmol/L", "mg/dL", LabUnitConversion.Analyte.UREA)).isCloseTo(6.006, within(1e-9));
        assertThat(LabUnitConversion.gradingFactor("mg/dL", "mmol/L", (LabUnitConversion.Analyte) null)).isEmpty();
        assertThat(LabUnitConversion.gradingFactor("mEq/L", "mg/dL", LabUnitConversion.Analyte.MONOVALENT_ION))
            .as("valence alone gives no molar mass").isEmpty();
    }

    private static double factor(String from, String to, LabUnitConversion.Analyte analyte) {
        return LabUnitConversion.gradingFactor(from, to, analyte).map(BigDecimal::doubleValue).orElseThrow();
    }
}
