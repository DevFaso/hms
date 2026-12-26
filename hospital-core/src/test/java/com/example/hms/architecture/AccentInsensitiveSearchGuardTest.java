package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * QA R101-01 guard: a typed search over names finds a word whatever its accents. "artem" found no
 * Artéméther: the catalogue query compared {@code LOWER(column) LIKE}, which folds case and nothing else.
 *
 * <p>Every repository query that compares a text column with LIKE folds it through
 * {@code PatientRepository.FOLD_OPEN} / {@code FOLD_CLOSE} (lower case, accents removed), as the patient
 * search does. A bare {@code LOWER(x) LIKE} in a repository fails here unless the file is listed below with
 * the number of such comparisons it holds and why: a new one is a decision, not an accident.
 */
class AccentInsensitiveSearchGuardTest {

    private static final Path REPOSITORIES = Paths.get("src/main/java/com/example/hms/repository");

    /**
     * A lower-cased column compared with LIKE, in any letter case, that is not inside the fold: the operator
     * written out, or held in a constant whose name says LIKE ({@code LOWER(r.mrn)" + SEARCH_LIKE}).
     */
    private static final Pattern BARE_LOWER_LIKE = Pattern.compile(
        "(?i)(?<!TRANSLATE\\()\\bLOWER\\((?:[^()]|\\([^()]*\\))*\\)\\s*(?:LIKE\\b|\"\\s*\\+\\s*(?:\\w+\\.)?\\w*LIKE\\w*)");

    /**
     * The comparisons left on a bare {@code LOWER}, by file: identifiers, codes and addresses carry no
     * accent to fold; every name search is folded (the R101-01 siblings were folded after #1671).
     */
    private static final Map<String, Allowed> ALLOWED = Map.ofEntries(
        Map.entry("BillingInvoiceRepository.java", new Allowed(7,
            "invoice numbers, visit codes, record numbers and e-mail carry no accent; names go through the fold")),
        Map.entry("LabResultRepository.java", new Allowed(2,
            "a fixed pattern over test names and codes ('%atinin%', 'crea%'), not a typed search")),
        Map.entry("PatientIndexCandidatesImpl.java", new Allowed(1,
            "record numbers carry no accent; names go through the blind index")),
        Map.entry("PatientRepository.java", new Allowed(2,
            "record numbers and e-mail addresses carry no accent; names go through the fold")),
        Map.entry("PrescriptionRepository.java", new Allowed(2,
            "record numbers carry no accent; names go through the fold")),
        Map.entry("PrescriptionRoutingDecisionRepository.java", new Allowed(1,
            "the prefix of an identifier (a UUID), no accent")),
        Map.entry("UserRepository.java", new Allowed(4,
            "usernames and e-mail carry no accent; staff names go through the fold")));

    private record Allowed(int comparisons, String why) {
    }

    @Test
    void everyTextSearchOfARepositoryFoldsAccents() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(REPOSITORIES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = com.example.hms.testsupport.SourceScan.stripComments(
                    Files.readString(file, StandardCharsets.UTF_8)).replaceAll("\\s+", " ");
                Matcher matcher = BARE_LOWER_LIKE.matcher(source);
                int count = 0;
                while (matcher.find()) {
                    count++;
                }
                if (count > 0) {
                    found.put(file.getFileName().toString(), count);
                }
            }
        }
        List<String> problems = new ArrayList<>();
        found.forEach((file, count) -> {
            Allowed allowed = ALLOWED.get(file);
            if (allowed == null) {
                problems.add(file + ": " + count + " comparison(s) on a bare LOWER(x) LIKE; fold both sides with "
                    + "PatientRepository.FOLD_OPEN / FOLD_CLOSE (QA R101-01)");
            } else if (count != allowed.comparisons()) {
                problems.add(file + ": " + count + " bare LOWER(x) LIKE comparison(s), " + allowed.comparisons()
                    + " listed (" + allowed.why() + "); fold the new one, or update the entry when one was folded");
            }
        });
        ALLOWED.keySet().stream().filter(file -> !found.containsKey(file))
            .forEach(file -> problems.add(file + ": listed, and no longer holds a bare LOWER(x) LIKE: remove the entry"));
        assertThat(problems).isEmpty();
    }

    /** The searches this defect and its siblings were fixed in stay folded. */
    @Test
    void theCatalogueSearchesAreFolded() throws IOException {
        for (String name : List.of("MedicationCatalogItemRepository.java", "LabTestDefinitionRepository.java",
            "LabInventoryItemRepository.java", "pharmacy/PharmacyRepository.java", "DepartmentRepository.java",
            "AdmissionOrderSetRepository.java", "EducationResourceRepository.java", "UserRepository.java",
            "HospitalRepository.java", "provider/ProviderVerificationRepository.java")) {
            String source = Files.readString(REPOSITORIES.resolve(name), StandardCharsets.UTF_8);
            assertThat(source).as(name).contains("FOLD_OPEN").contains("FOLD_CLOSE");
        }
        // The invoice search matches a patient's name as the patient search does, through its folded name match.
        assertThat(Files.readString(REPOSITORIES.resolve("BillingInvoiceRepository.java"), StandardCharsets.UTF_8))
            .as("BillingInvoiceRepository.java").contains("PatientRepository.NAME_MATCH_ESCAPED");
    }
}
