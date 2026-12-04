package com.example.hms.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r81 D4108 class: a clinical override or justification reason holds at least 10
 * non-whitespace characters ({@code ClinicalOverrideReason}, provisional rule
 * CLINICAL_OVERRIDE_REASON_MINIMUM). Every request field that carries such a reason is listed
 * here with where the rule is applied to IT; a new override field fails this test until it is
 * either enforced or listed as not a clinical override, with the reason.
 *
 * <p>QA D4903 (r82): the check is per field, not per file. Before, a field passed when its getter
 * and any {@code isSufficient(} call were in the same file: the MAR early PRN dose reason and the
 * pharmacist's paediatric dose review reason accepted « ok » while their services held the rule
 * for another field. Now each field names the argument the rule is applied to, and that argument
 * must be the field's getter, or a variable of the rule's file read from it (or a parameter the
 * value is handed in as, when the rule lives in another file than the getter).
 */
class ClinicalOverrideReasonGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path DTOS = MAIN.resolve("payload/dto");

    /** A request field named like an override reason, note or rationale, or a dose given out of its rule. */
    private static final Pattern OVERRIDE_FIELD = Pattern.compile(
        "private\\s+String\\s+(\\w*[Oo]verride\\w*(?:Reason|Note)|rationale|incompatibilityReason"
            + "|\\w*(?:EarlyDose|earlyDose|GivenBeforeHold|givenBeforeHold|ontraindication)\\w*Reason)\\s*;");

    private static final String RULE_CALL = "ClinicalOverrideReason.isSufficient(";
    private static final String RULE_ANNOTATION = "@com.example.hms.validation.ClinicalOverrideReasonRequired";

    /**
     * Where the rule is applied to one field: the file that reads the field's getter, the file that calls
     * {@code isSufficient}, and the argument of that call.
     */
    private record Enforcement(String getterFile, String ruleFile, String argument) {
        static Enforcement at(String file, String argument) {
            return new Enforcement(file, file, argument);
        }
    }

    /** DTO file name + "." + field: where the rule is applied to it. */
    private static final Map<String, Enforcement> ENFORCED = new LinkedHashMap<>();
    static {
        String prescriptions = "service/PrescriptionServiceImpl.java";
        String labour = "service/impl/LaborServiceImpl.java";
        String nurse = "service/impl/NurseTaskServiceImpl.java";
        ENFORCED.put("PrescriptionRequestDTO.overrideReason", Enforcement.at(prescriptions, "reason"));
        ENFORCED.put("SignPrescriptionRequestDTO.allergyOverrideReason", Enforcement.at(prescriptions, "reason"));
        ENFORCED.put("AllergyConflictReviewRequestDTO.rationale", Enforcement.at(prescriptions, "rationale"));
        ENFORCED.put("LabResultReleaseRequestDTO.qcOverrideReason",
            Enforcement.at("service/LabResultServiceImpl.java", "reason"));
        ENFORCED.put("DeliveryRecordRequestDTO.recentDeliveryOverrideReason", Enforcement.at(labour, "reason"));
        ENFORCED.put("LaborEpisodeRequestDTO.recentDeliveryOverrideReason", Enforcement.at(labour, "suppliedReason"));
        ENFORCED.put("NurseMedicationAdministrationRequestDTO.overrideReason", Enforcement.at(nurse, "overrideReason"));
        ENFORCED.put("TransferOrderRequestDTO.isolationOverrideReason", Enforcement.at(
            "service/impl/TransferServiceImpl.java", "request.getIsolationOverrideReason()"));
        ENFORCED.put("ImagingOrderRequestDTO.duplicateOverrideNote", Enforcement.at(
            "service/imaging/ImagingDuplicateOverride.java", "request.getDuplicateOverrideNote()"));
        ENFORCED.put("DispenseRequestDTO.cdsOverrideReason", Enforcement.at(
            "service/pharmacy/DispenseServiceImpl.java", "dto.getCdsOverrideReason()"));
        ENFORCED.put("CrossmatchRequestDTO.incompatibilityReason", Enforcement.at(
            "service/impl/TransfusionServiceImpl.java", "request.getIncompatibilityReason()"));
        // QA D4903 (r82): the early PRN dose (checked by the interval rule), a dose given before a review hold,
        // and the paediatric dose review (read by the controller, checked by the service).
        ENFORCED.put("NurseMedicationAdministrationRequestDTO.earlyDoseReason",
            new Enforcement(nurse, "service/impl/MarDoseInterval.java", "why"));
        ENFORCED.put("NurseMedicationAdministrationRequestDTO.givenBeforeHoldReason", Enforcement.at(nurse, "why"));
        ENFORCED.put("PediatricDoseReviewRequestDTO.reason",
            new Enforcement("controller/PrescriptionController.java", prescriptions, "trimmed"));
        // Reasons named plainly « reason » that are clinical overrides all the same.
        ENFORCED.put("CdsAcknowledgementRequestDTO.reason", Enforcement.at(
            "service/impl/CdsAcknowledgementServiceImpl.java", "request.getReason()"));
        ENFORCED.put("BreakGlassDeclareRequestDTO.reason", Enforcement.at(
            "service/BreakGlassServiceImpl.java", "request.getReason()"));
    }

    /** Override fields that are not a clinical override, with why. */
    private static final Map<String, String> NOT_CLINICAL = Map.of(
        "InvoiceItemRequestDTO.overrideReason", "a price override on an invoice line (billing)",
        "DispenseRequestDTO.fefoOverrideReason", "stock rotation order (first-expiry-first-out), not a clinical decision",
        "SaleLineRequestDTO.fefoOverrideReason", "stock rotation order on a counter sale",
        "StockTransactionRequestDTO.fefoOverrideReason", "stock rotation order on a stock movement",
        "ImmunizationRequestDTO.contraindicationReason",
        "why a vaccine was NOT given: it records a contraindication, it overrides no rule");

    @Test
    void everyClinicalOverrideReasonFieldIsListed() throws IOException {
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(DTOS)) {
            for (Path file : files.filter(f -> f.getFileName().toString().matches(".*Request\\w*\\.java")).toList()) {
                Matcher m = OVERRIDE_FIELD.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    found.add(dtoName(file) + "." + m.group(1));
                }
            }
        }
        assertThat(found).as("override fields found in request DTOs").hasSizeGreaterThanOrEqualTo(17);
        List<String> unlisted = found.stream()
            .filter(k -> !ENFORCED.containsKey(k) && !NOT_CLINICAL.containsKey(k)).toList();
        assertThat(unlisted)
            .as("request fields carrying an override reason that neither apply ClinicalOverrideReason nor say why not")
            .isEmpty();
    }

    @Test
    void everyListedFieldAppliesTheMinimum() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, Enforcement> e : ENFORCED.entrySet()) {
            String dto = e.getKey().substring(0, e.getKey().indexOf('.'));
            String field = e.getKey().substring(e.getKey().indexOf('.') + 1);
            Path dtoFile = findDto(dto);
            assertThat(dtoFile).as("DTO of " + e.getKey()).isNotNull();
            String dtoSource = Files.readString(dtoFile, StandardCharsets.UTF_8);
            assertThat(dtoSource).as(e.getKey() + " still declared").containsPattern("private\\s+String\\s+" + field + "\\s*;");
            if (annotated(dtoSource, field)) {
                continue;
            }
            String problem = problem(e.getValue(), "get" + Character.toUpperCase(field.charAt(0)) + field.substring(1) + "()");
            if (problem != null) {
                offenders.add(e.getKey() + ": " + problem);
            }
        }
        assertThat(offenders).as("override reasons accepted without the 10-character minimum (QA r81 D4108, r82 D4903)")
            .isEmpty();
    }

    /** Why the rule does not reach the field through {@code enforcement}, or null when it does. */
    private static String problem(Enforcement enforcement, String getter) throws IOException {
        String getterSource = read(enforcement.getterFile());
        String ruleSource = read(enforcement.ruleFile());
        String argument = enforcement.argument();
        if (!getterSource.contains(getter)) {
            return enforcement.getterFile() + " never reads " + getter;
        }
        if (!ruleSource.contains(RULE_CALL + argument + ")")) {
            return enforcement.ruleFile() + " never calls " + RULE_CALL + argument + ")";
        }
        if (argument.endsWith(getter)) {
            return null;
        }
        String name = Pattern.quote(argument);
        boolean readFromTheGetter = Pattern.compile("\\b" + name + "\\s*=\\s*[^;]*" + Pattern.quote(getter))
            .matcher(ruleSource).find();
        if (enforcement.getterFile().equals(enforcement.ruleFile())) {
            // Read from the getter here, or handed in as a parameter by a call that passes the getter.
            boolean passedOn = Pattern.compile("\\bString\\s+" + name + "\\s*[,)]").matcher(ruleSource).find()
                && Pattern.compile("\\w+\\([^;]*" + Pattern.quote(getter)).matcher(ruleSource).find();
            return readFromTheGetter || passedOn ? null
                : argument + " is not read from " + getter + " in " + enforcement.ruleFile();
        }
        boolean handedIn = Pattern.compile("\\bString\\s+" + name + "\\s*[,)=]").matcher(ruleSource).find();
        return handedIn ? null : argument + " is neither a parameter nor a variable of " + enforcement.ruleFile();
    }

    private static String read(String file) throws IOException {
        Path path = MAIN.resolve(file);
        return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    }

    private static boolean annotated(String source, String field) {
        return Pattern.compile(Pattern.quote(RULE_ANNOTATION) + "\\s+(?:@[\\w.]+(?:\\([^)]*\\))?\\s+)*private\\s+String\\s+" + field + "\\s*;")
            .matcher(source).find();
    }

    private static String dtoName(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - ".java".length());
    }

    private static Path findDto(String name) throws IOException {
        try (Stream<Path> files = Files.walk(DTOS)) {
            return files.filter(f -> f.getFileName().toString().equals(name + ".java")).findFirst().orElse(null);
        }
    }
}
