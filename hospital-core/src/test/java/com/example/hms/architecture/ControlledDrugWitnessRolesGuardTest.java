package com.example.hms.architecture;

import com.example.hms.security.ClinicalActor;
import com.example.hms.security.ControlledDrugWitnessRoles;
import com.example.hms.service.emar.ControlledAdministrationWitness;
import com.example.hms.service.pharmacy.ControlledStockWitness;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Finding CR5 (owner's provisional policy, 2026-12-10): movements of the controlled register were witnessed by a
 * hospital administrator, who does not handle the drug.
 *
 * <p>The class this guards: a witness check of a controlled drug that carries its own list of roles, so one list
 * admits somebody another refuses. {@link ControlledDrugWitnessRoles} is the one definition; the stock rule and
 * the dose rule read theirs from it, no administrative role is in it, and no production code that checks or lists
 * a controlled-drug witness spells a role list of its own.
 */
@DisplayName("CR5: one definition of who witnesses a controlled drug, and never an administrator")
class ControlledDrugWitnessRolesGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** Where a controlled-drug witness is checked, listed or confirmed. */
    private static final List<String> WITNESS_CODE = List.of(
        "service/pharmacy", "service/emar", "validation/StockWitnessEligibleValidator.java",
        "validation/AdministrationWitnessEligibleValidator.java");

    /** A witness check: the repository question, with the roles it asks about. */
    private static final Pattern WITNESS_QUESTION = Pattern.compile("existsActiveWitness\\(([^;]*?)\\)\\s*[;)&|]");

    @Test
    @DisplayName("no administrative role witnesses a controlled drug")
    void noAdministratorWitnesses() {
        assertThat(ControlledDrugWitnessRoles.ALL_ROLE_CODES)
            .isNotEmpty()
            .doesNotContainAnyElementsOf(ClinicalActor.ADMIN_ROLES)
            .contains("ROLE_PHARMACIST", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_DOCTOR");
    }

    @Test
    @DisplayName("the stock rule and the dose rule read their roles from the one definition")
    void bothRulesUseTheSharedRoles() {
        assertThat(ControlledStockWitness.WITNESS_ROLE_CODES).isSameAs(ControlledDrugWitnessRoles.ALL_ROLE_CODES);
        assertThat(ControlledStockWitness.PHARMACY_WITNESS_ROLE_CODES)
            .isSameAs(ControlledDrugWitnessRoles.PHARMACY_ROLE_CODES);
        assertThat(ControlledAdministrationWitness.WITNESS_ROLE_CODES)
            .isSameAs(ControlledDrugWitnessRoles.CLINICIAN_ROLE_CODES);

        Set<String> parts = new HashSet<>(ControlledDrugWitnessRoles.PHARMACY_ROLE_CODES);
        parts.addAll(ControlledDrugWitnessRoles.CLINICIAN_ROLE_CODES);
        assertThat(ControlledDrugWitnessRoles.ALL_ROLE_CODES).as("the two parts and nobody else").isEqualTo(parts);
    }

    @Test
    @DisplayName("every controlled-drug witness check asks about the shared roles")
    void everyWitnessCheckAsksTheSharedRoles() throws IOException {
        List<String> offenders = new ArrayList<>();
        int checks = 0;
        for (Path file : witnessSources()) {
            String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            Matcher question = WITNESS_QUESTION.matcher(source);
            while (question.find()) {
                checks++;
                if (!question.group(1).contains("WITNESS_ROLE_CODES")) {
                    offenders.add(file.getFileName() + ": existsActiveWitness(" + question.group(1).strip() + ")");
                }
            }
        }
        assertThat(checks).as("the scan finds the witness checks it is about").isGreaterThanOrEqualTo(4);
        assertThat(offenders).as("a controlled-drug witness check with a role list of its own").isEmpty();
    }

    @Test
    @DisplayName("the witness rules spell no role of their own")
    void theWitnessRulesSpellNoRole() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String name : List.of("service/pharmacy/ControlledStockWitness.java",
                "service/emar/ControlledAdministrationWitness.java",
                "validation/StockWitnessEligibleValidator.java",
                "validation/AdministrationWitnessEligibleValidator.java")) {
            String source = SourceScan.stripComments(Files.readString(MAIN.resolve(name), StandardCharsets.UTF_8));
            if (source.contains("\"ROLE_") || source.contains("SecurityConstants.ROLE_")) {
                offenders.add(name);
            }
        }
        assertThat(offenders).as("a witness rule that names a role instead of ControlledDrugWitnessRoles").isEmpty();
    }

    private static List<Path> witnessSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        for (String where : WITNESS_CODE) {
            try (Stream<Path> files = Files.walk(MAIN.resolve(where))) {
                sources.addAll(files.filter(file -> file.toString().endsWith(".java")).toList());
            }
        }
        return sources;
    }
}
