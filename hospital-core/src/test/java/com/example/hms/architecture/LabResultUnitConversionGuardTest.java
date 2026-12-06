package com.example.hms.architecture;

import com.example.hms.enums.GlucoseUnit;
import com.example.hms.mapper.LabUnitConversion;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * QA D6100 (r94, High): a glucose typed in mmol/L on a test whose ranges are in
 * g/L was stored "not graded: units differ", so no abnormal flag and no
 * critical alert. Two halves of the fix must not drift apart:
 *
 * <ol>
 *   <li>every service that stores a hand-typed lab unit (it normalises it with
 *       {@code LabResultMapper.unitOrTestUnit}) refuses a unit no range can grade
 *       ({@code requireGradableUnit}) - a new entry path cannot skip the rule;</li>
 *   <li>the analyte constants live in ONE server table
 *       ({@link LabUnitConversion.Analyte}) and agree with the other places a
 *       glucose is converted: the newborn form's {@link GlucoseUnit}, and the
 *       portal's vitals and result-chart conversions.</li>
 * </ol>
 */
class LabResultUnitConversionGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path PORTAL_GLUCOSE = Path.of("..", "hospital-portal/src/app/shared/glucose-units.ts");
    private static final Path PORTAL_LAB_CONVERSION =
        Path.of("..", "hospital-portal/src/app/lab/shared/lab-unit-conversion.ts");

    @Test
    void everyPathThatStoresATypedLabUnitRefusesAnUngradableOne() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("service"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String src = SourceScan.stripComments(Files.readString(f, StandardCharsets.UTF_8));
                if (src.contains("unitOrTestUnit(") && !src.contains("requireGradableUnit(")) {
                    offenders.add(MAIN.relativize(f).toString());
                }
            }
        }
        assertThat(offenders)
            .as("QA D6100: a service that stores a typed lab unit must refuse one no reference range can grade "
                + "(requireGradableUnit), or a value is kept with no abnormal flag and no critical alert")
            .isEmpty();
    }

    @Test
    void theNewbornGlucoseFactorIsTheGradingTables() {
        BigDecimal grading = LabUnitConversion.gradingFactor("mmol/L", "mg/dL", LabUnitConversion.Analyte.GLUCOSE)
            .orElseThrow();

        assertThat(GlucoseUnit.MMOL_L.toExactMgDl(1.0)).isCloseTo(grading.doubleValue(), within(1e-9));
    }

    @Test
    void thePortalsGlucoseConstantsAreTheGradingTables() throws IOException {
        String vitals = Files.readString(PORTAL_GLUCOSE, StandardCharsets.UTF_8);
        Matcher mgDlPerMmol = Pattern.compile("GLUCOSE_MG_DL_PER_MMOL_L\\s*=\\s*([0-9.]+)").matcher(vitals);
        assertThat(mgDlPerMmol.find()).as("glucose-units.ts declares GLUCOSE_MG_DL_PER_MMOL_L").isTrue();
        assertThat(new BigDecimal(mgDlPerMmol.group(1)).movePointRight(1))
            .isEqualByComparingTo(LabUnitConversion.Analyte.GLUCOSE.molarMass());

        String chart = Files.readString(PORTAL_LAB_CONVERSION, StandardCharsets.UTF_8);
        for (LabUnitConversion.Analyte analyte : LabUnitConversion.Analyte.values()) {
            if (analyte.molarMass() == null || analyte == LabUnitConversion.Analyte.GLUCOSE) {
                continue;
            }
            Matcher mass = Pattern.compile("\\b" + analyte.name() + ":\\s*([0-9.]+)").matcher(chart);
            assertThat(mass.find()).as("lab-unit-conversion.ts lists " + analyte).isTrue();
            assertThat(new BigDecimal(mass.group(1))).as(analyte + " molar mass")
                .isEqualByComparingTo(analyte.molarMass());
        }
    }
}
