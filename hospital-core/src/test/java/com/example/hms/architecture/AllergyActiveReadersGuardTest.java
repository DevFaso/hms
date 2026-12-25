package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D1423: the clinician's snapshot listed 61 deactivated allergy rows as
 * allergies, because the shared read returns every row (the history needs them)
 * and that one reader did not filter. Every class that reads allergy rows is
 * listed with what it does with a deactivated one, and the source must still say
 * so, so a new reader is looked at instead of presenting history as current.
 *
 * <p>QA r117 (RT-N): an allergy marked entered in error still showed as severe on
 * the banner and still held a renewal, because every reader asked the active flag
 * alone and that mark lives in the verification status. "Does this row say the
 * patient is allergic" is one question, {@code PatientAllergy#countsAsCurrent}
 * (active, and neither refuted nor entered in error); the active flag alone is
 * read only where listed below, with why.
 */
@DisplayName("D1423: every reader of the allergy rows says what a row that is not current does there")
class AllergyActiveReadersGuardTest {

    private static final Path ROOT = Path.of("src/main/java/com/example/hms");

    private static final Pattern READS_ROWS = Pattern.compile(
        "[aA]llergyRepository\\s*+\\.\\s*+(?:findByPatient_Id|findByPatient_IdIn|findByPatient_IdAndHospital_Id|findVisibleAt)\\("
            + "|rowsVisibleAt\\(");

    /** The token the source must hold, and why that handles a deactivated row. */
    private record Reader(String token, String reason) {
    }

    private static final Map<String, Reader> KNOWN = Map.ofEntries(
        Map.entry("service/PatientSnapshotServiceImpl.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the drawer's list reads as current: active rows only")),
        Map.entry("service/impl/PatientStoryboardServiceImpl.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the banner reads as current: active rows only")),
        Map.entry("cdshooks/service/PatientViewCdsService.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the chart-open card: active rows only")),
        Map.entry("cdshooks/service/MedicationAllergyCdsService.java",
            new Reader("identity.matchingAllergies", "AllergyDrugIdentity and the class matchers skip rows that do not count")),
        Map.entry("service/PrescriptionServiceImpl.java",
            new Reader("identity.matchingAllergies", "AllergyDrugIdentity and the class matchers skip rows that do not count")),
        Map.entry("service/allergy/CurrentAllergyRecheck.java",
            new Reader("identity.matchingAllergies", "QA D1563/D1555: AllergyDrugIdentity, the class matchers and BetaLactamCrossReactivity skip rows that do not count")),
        Map.entry("service/emar/MarWardReader.java",
            new Reader("findByPatient_IdIn", "hands every row to CurrentAllergyRecheck.cards, listed above, which skips rows that do not count")),
        Map.entry("service/impl/NurseDashboardServiceImpl.java",
            new Reader("PatientAllergySummarySync.summarize", "the summary is built from active rows only")),
        Map.entry("service/allergy/PatientAllergySummarySync.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the summary is built from active rows only")),
        Map.entry("service/PatientServiceImpl.java",
            new Reader("metadata.put(\"active\", allergy.isActive())",
                "the chart table and the timeline are the history: every row, each carrying its active flag")),
        Map.entry("service/EncounterServiceImpl.java",
            new Reader("ActiveAllergyDuplicates.find", "a duplicate check, which counts active rows only")),
        Map.entry("service/allergy/LegacyAllergyTextImporter.java",
            new Reader("alreadyCharted(known", "QA D2220: an import's dedupe over EVERY row on purpose, so a deactivated or entered-in-error allergy is never re-created from old text; shows nothing to a reader")),
        Map.entry("service/AfterVisitSummarySections.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the after-visit summary's known allergies: active rows only")),
        // QA D3865: the known allergies printed on a prescription (ordonnance, printed copy, partner offer).
        Map.entry("service/pharmacy/PrescriptionAllergyNotice.java",
            new Reader("filter(PatientAllergy::countsAsCurrent)", "the known allergies printed on a prescription: active rows only")),
        Map.entry("service/PatientRecordPdfService.java",
            new Reader("PatientAllergySummarySync.isDerivedFrom(registrationText, rows)", "asks whether any row exists and whether the"
                + " text is the summary PatientAllergySummarySync (listed above) derives from them: the derived summary is not"
                + " printed and the storyboard's rows (listed above) decide")),
        Map.entry("service/allergy/AllergySummaryReconcileWorker.java",
            new Reader("findByPatient_Id(patientId).isEmpty()", "the one-off summary repair asks only whether any row exists,"
                + " then rewrites the summary through PatientAllergySummarySync, listed above")),
        Map.entry("service/allergy/AllergySharingVisibility.java",
            new Reader("repository.findVisibleAt", "the shared read itself: every row, for the callers above")));

    @Test
    @DisplayName("a reader of the allergy rows is listed, and still handles a deactivated row as listed")
    void everyReaderIsListed() throws IOException {
        TreeSet<String> found = new TreeSet<>();
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = ROOT.relativize(file).toString().replace('\\', '/');
                if (rel.startsWith("repository/")) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (!READS_ROWS.matcher(code).find()) {
                    continue;
                }
                found.add(rel);
                Reader known = KNOWN.get(rel);
                if (known == null) {
                    problems.add(rel + " reads allergy rows and is not listed: active only, or history with a mark?");
                } else if (!code.contains(known.token())) {
                    problems.add(rel + " no longer holds `" + known.token() + "`: " + known.reason());
                }
            }
        }
        assertThat(problems).as(SourceScan.MANDATE).isEmpty();
        assertThat(found).as("a listed reader that no longer reads the rows comes off the list")
            .containsExactlyInAnyOrderElementsOf(KNOWN.keySet());
    }

    /** A read of an allergy row's active flag: the method reference, or the getter on a variable named for one. */
    private static final Pattern ACTIVE_FLAG_ALONE = Pattern.compile(
        "PatientAllergy::isActive|\\b(?:\\w*[aA]llerg\\w*|a|row|existing|current)\\.isActive\\(\\)");

    /** Where the active flag alone is the right question, how many times, and why. */
    private record FlagUse(int count, String reason) {
    }

    private static final Map<String, FlagUse> ACTIVE_FLAG_USES = Map.of(
        "mapper/PatientAllergyMapper.java",
            new FlagUse(1, "the history row carries its own active flag, beside countsAsCurrent"),
        "service/PatientServiceImpl.java",
            new FlagUse(5, "the write paths (deactivate, reactivate, the deactivation's refusals), the mutation log"
                + " and the timeline's active flag: they act on the flag itself, not on whether the patient is allergic"),
        "service/allergy/CurrentAllergyRecheck.java",
            new FlagUse(1, "a field of the review token's digest, so a change of the flag voids a review"),
        "service/PrescriptionServiceImpl.java",
            new FlagUse(1, "a field of the acknowledgement's digest, so a change of the flag voids it"));

    @Test
    @DisplayName("r117 RT-N: nothing decides on the active flag alone; the shared predicate does")
    void noReaderAsksTheActiveFlagAlone() throws IOException {
        List<String> problems = new ArrayList<>();
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = ROOT.relativize(file).toString().replace('\\', '/');
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (!code.contains("PatientAllergy")) {
                    continue;
                }
                long uses = ACTIVE_FLAG_ALONE.matcher(code).results().count();
                if (uses == 0) {
                    continue;
                }
                found.add(rel);
                FlagUse known = ACTIVE_FLAG_USES.get(rel);
                if (known == null) {
                    problems.add(rel + " reads an allergy's active flag alone: a refuted or entered-in-error row"
                        + " is active too, ask PatientAllergy.countsAsCurrent()");
                } else if (uses != known.count()) {
                    problems.add(rel + " reads the active flag " + uses + " times, listed " + known.count()
                        + " (" + known.reason() + "): a new read asks countsAsCurrent(), or is listed with why");
                }
            }
        }
        assertThat(problems).as(SourceScan.MANDATE).isEmpty();
        assertThat(found).as("a listed file that no longer reads the flag comes off the list")
            .containsExactlyInAnyOrderElementsOf(ACTIVE_FLAG_USES.keySet());
        String entity = SourceScan.stripComments(Files.readString(ROOT.resolve("model/PatientAllergy.java"),
            StandardCharsets.UTF_8));
        assertThat(entity).as("the predicate still excludes both statuses")
            .contains("boolean countsAsCurrent()")
            .contains("verificationStatus != AllergyVerificationStatus.REFUTED")
            .contains("verificationStatus != AllergyVerificationStatus.ENTERED_IN_ERROR");
    }

    /**
     * The scans above skip the repository and know an allergy by its variable's name. The other way
     * to decide on the flag alone is a query, so the repository hands back whole rows and never
     * filters on the active flag or on the verification status: neither a JPQL condition nor a
     * derived method name. A reader then meets the predicate, or the lists above.
     */
    @Test
    @DisplayName("r117 RT-N: no allergy query filters on the active flag or the verification status")
    void theRepositoryNeverFiltersOnTheFlagOrTheStatus() throws IOException {
        String repository = SourceScan.stripComments(Files.readString(
            ROOT.resolve("repository/PatientAllergyRepository.java"), StandardCharsets.UTF_8));
        assertThat(Pattern.compile("\\ba\\.(?:active|verificationStatus)\\b").matcher(repository).results()
                .map(m -> m.group()).toList())
            .as("a JPQL condition on an allergy's active flag or status" + SourceScan.MANDATE).isEmpty();
        assertThat(Pattern.compile("\\b(?:find|exists|count|delete)\\w*By\\w*(?:Active|VerificationStatus)\\w*\\(")
                .matcher(repository).results().map(m -> m.group()).toList())
            .as("a derived query on an allergy's active flag or status" + SourceScan.MANDATE).isEmpty();
        assertThat(repository).as("the scan reads the allergy queries").contains("SELECT a FROM PatientAllergy a");
        // Review of #1833: the one by-id read is the locking one, and the write paths load through it, so an
        // edit and a deactivation that overlap are serialised and the second meets the committed state.
        assertThat(repository).as("no unlocked by-id finder for a write to use")
            .contains("@Lock(LockModeType.PESSIMISTIC_WRITE)").doesNotContain("findByIdAndPatient_IdAndHospital_Id");
        assertThat(SourceScan.stripComments(Files.readString(ROOT.resolve("service/PatientServiceImpl.java"),
            StandardCharsets.UTF_8))).as("the allergy write paths load the row under its lock")
            .contains("findByIdAndPatientAndHospitalForUpdate(allergyId, patientId, hospitalId)");
        // Elsewhere, a query that selects allergy rows is written in this repository, where the test above reads it.
        List<String> elsewhere = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = ROOT.relativize(file).toString().replace('\\', '/');
                // The one-off summary repair lists the PATIENTS whose stored summary may name a row that no
                // longer counts (its own test reads it); it never answers "the patient's allergies".
                if (rel.equals("repository/PatientAllergyRepository.java")
                    || rel.equals("service/allergy/AllergySummaryReconcile.java")) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (Pattern.compile("(?i)\\bFROM\\s+PatientAllergy\\b|clinical\\.patient_allergies").matcher(code).find()
                    && !rel.equals("model/PatientAllergy.java")) {
                    elsewhere.add(rel);
                }
            }
        }
        assertThat(elsewhere).as("allergy rows are queried through PatientAllergyRepository only" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("the snapshot's other deactivatable lists keep their active filter")
    void theSnapshotKeepsItsOtherActiveFilters() throws IOException {
        String snapshot = SourceScan.stripComments(Files.readString(ROOT.resolve("service/PatientSnapshotServiceImpl.java"),
            StandardCharsets.UTF_8));
        assertThat(snapshot)
            .as("problems").contains("p.getStatus() == ProblemStatus.ACTIVE")
            .as("legacy diagnoses").contains("DIAGNOSIS_STATUS_ACTIVE")
            .as("medications").contains("MedicationCourseStatus.isActive");
        String storyboard = SourceScan.stripComments(Files.readString(ROOT.resolve("service/impl/PatientStoryboardServiceImpl.java"),
            StandardCharsets.UTF_8));
        assertThat(storyboard).as("directives").contains("AdvanceDirectiveStatus.ACTIVE");
    }
}
