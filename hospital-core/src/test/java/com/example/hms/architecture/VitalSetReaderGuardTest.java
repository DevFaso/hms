package com.example.hms.architecture;

import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Offline capture (V821): a set of vital signs whose time of measure is uncertain is part of the record
 * and is never read as the patient's current state. The rule was first applied reader by reader, and
 * each review found one more reader (the round's clock, the alert that closes, the latest weight a dose
 * is checked against). It is held here in one place instead: every read of
 * {@link PatientVitalSignRepository} is of one of three kinds, and a new read that is none of them fails.
 *
 * <ul>
 *   <li>{@code TIME_KNOWN}: a current value or the sets a rule decides on. The query itself leaves the
 *       uncertain sets out; whoever calls it cannot forget to.</li>
 *   <li>{@code DELEGATES}: a default method that only calls a {@code TIME_KNOWN} read.</li>
 *   <li>{@code EVERY_SET}: the record. Read only by the files named with it, each with what it does
 *       about an uncertain set. A new caller is a new reader to decide on: it fails here.</li>
 * </ul>
 */
class VitalSetReaderGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String REPOSITORY = "repository/PatientVitalSignRepository.java";
    private static final String PREDICATE = "timeUncertain = false";

    /** A read whose query leaves the uncertain sets out. */
    private static final Set<String> TIME_KNOWN = Set.of(
        "findFirstByPatient_IdAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findFirstByPatient_IdAndHospital_IdAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findLatestAtHospital",
        "findObservationSets",
        "findLatestObservationSets",
        "findObservationSetsWithinRange",
        "findTimeKnownWithinRange",
        "findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findFirstByPatient_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc");

    /** A default method and the {@code TIME_KNOWN} read it calls. */
    private static final Map<String, String> DELEGATES = Map.of(
        "findFirstByPatient_IdOrderByRecordedAtDesc",
            "findFirstByPatient_IdAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc",
            "findFirstByPatient_IdAndHospital_IdAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findLatestObservationSet", "findObservationSets",
        "findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc",
            "findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc",
            "findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc",
        "findFirstByPatient_IdAndWeightKgIsNotNullOrderByRecordedAtDesc",
            "findFirstByPatient_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc");

    /** A read of the record, uncertain sets included: who calls it, and what each does about them. */
    private static final Map<String, Map<String, String>> EVERY_SET = everySet();

    private static Map<String, Map<String, String>> everySet() {
        Map<String, Map<String, String>> r = new LinkedHashMap<>();
        r.put("findByClientRequestId", Map.of(
            "service/impl/NurseTaskServiceImpl.java", "one set by its device identifier: the answer to a repeat"));
        r.put("findByPatient_IdOrderByRecordedAtDesc", Map.of(
            "service/impl/PatientVitalSignServiceImpl.java", "history list; the displayed notes carry the mark"));
        r.put("findPageByPatient_IdOrderByRecordedAtDesc", Map.of(
            "service/impl/PatientVitalSignServiceImpl.java", "history page; the displayed notes carry the mark"));
        r.put("findByPatient_IdAndHospital_IdOrderByRecordedAtDesc", Map.of());
        r.put("findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc", Map.of(
            "service/impl/PatientVitalSignServiceImpl.java", "history list; the displayed notes carry the mark",
            "service/PatientSnapshotServiceImpl.java", "recent-vitals list; each summary line carries the mark"));
        r.put("findPageByPatient_IdAndHospital_IdOrderByRecordedAtDesc", Map.of(
            "fhir/provider/ObservationFhirResourceProvider.java", "export of the record; the Observation carries a note",
            "fhir/bulk/FhirBulkExportRunner.java", "export of the record; the Observation carries a note"));
        r.put("findPageByPatient_IdAndHospital_IdInOrderByRecordedAtDesc", Map.of(
            "fhir/everything/PatientEverythingService.java", "export of the record; the Observation carries a note"));
        r.put("findWithinRange", Map.of(
            "service/impl/PatientVitalSignServiceImpl.java", "history by dates; the displayed notes carry the mark",
            "service/maternity/ObstetricAlertCurrency.java",
                "an uncertain set never closes an alert and still counts when urgent (News2AlertCurrencyTest)",
            "service/vitals/VitalSetAlertCurrency.java",
                "an uncertain set never closes an alert and still counts when urgent (VitalSetAlertCurrencyTest)"));
        r.put("findGrowthSeries", Map.of(
            "service/impl/GrowthChartServiceImpl.java",
                "the growth curve keeps every weighing: an error of days at most does not move a point on it"));
        r.put("findByPatient_IdAndHospital_IdAndSourceAndRecordedAt", Map.of(
            "service/vitals/MaternityVitalCharting.java", "the row a maternity record charted, to retire it; no reading"));
        r.put("existsByPatient_IdAndHospital_IdAndMewsPagedTierInAndMewsPagedAtGreaterThanEqual", Map.of(
            "service/vitals/MaternalEarlyWarningService.java",
                "the page cool-down reads when the team was paged, not the measure: a page sent is a page sent"));
        return r;
    }

    @Test
    void everyReadOfTheRepositoryIsClassified() {
        Set<String> declared = new TreeSet<>();
        for (Method method : PatientVitalSignRepository.class.getDeclaredMethods()) {
            if (!method.isSynthetic()) {
                declared.add(method.getName());
            }
        }
        Set<String> classified = new TreeSet<>(TIME_KNOWN);
        classified.addAll(DELEGATES.keySet());
        classified.addAll(EVERY_SET.keySet());

        assertThat(declared)
            .as("a read of vital sets is TIME_KNOWN (its query leaves the uncertain sets out), a default method that "
                + "DELEGATES to one, or EVERY_SET with the callers that handle an uncertain set")
            .containsExactlyInAnyOrderElementsOf(classified);
        assertThat(TIME_KNOWN).doesNotContainAnyElementsOf(EVERY_SET.keySet());
    }

    @Test
    void aTimeKnownReadLeavesTheUncertainSetsOutInItsQuery() {
        List<String> offenders = new ArrayList<>();
        for (Method method : PatientVitalSignRepository.class.getDeclaredMethods()) {
            if (!TIME_KNOWN.contains(method.getName())) {
                continue;
            }
            Query query = method.getAnnotation(Query.class);
            if (query == null) {
                if (!method.getName().contains("TimeUncertainFalse")) {
                    offenders.add(method.getName() + ": a derived query without TimeUncertainFalse");
                }
                continue;
            }
            String jpql = query.value().replaceAll("\\s+", " ");
            int reads = count(jpql, "FROM PatientVitalSign ");
            int filtered = count(jpql, PREDICATE);
            if (reads == 0 || filtered != reads) {
                // A sub-query that picks "the latest" must leave them out as well.
                offenders.add(method.getName() + ": " + reads + " read(s) of the table, " + filtered + " filtered");
            }
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void aDelegateIsADefaultMethodThatCallsATimeKnownRead() throws IOException {
        String source = Files.readString(MAIN.resolve(REPOSITORY), StandardCharsets.UTF_8);
        List<String> offenders = new ArrayList<>();
        for (Map.Entry<String, String> delegate : DELEGATES.entrySet()) {
            boolean isDefault = false;
            for (Method method : PatientVitalSignRepository.class.getDeclaredMethods()) {
                if (method.getName().equals(delegate.getKey())) {
                    isDefault = method.isDefault();
                }
            }
            Matcher body = Pattern.compile("default [^;{]*\\b" + Pattern.quote(delegate.getKey()) + "\\s*\\([^{]*\\{(.*?)\\n    }",
                Pattern.DOTALL).matcher(source);
            if (!isDefault || !TIME_KNOWN.contains(delegate.getValue()) || !body.find()
                    || !body.group(1).contains(delegate.getValue() + "(")) {
                offenders.add(delegate.getKey());
            }
        }
        assertThat(offenders).as("each delegate calls its TIME_KNOWN read").isEmpty();
    }

    @Test
    void theRecordIsReadOnlyByTheCallersNamedHere() throws IOException {
        Map<String, Set<String>> found = new TreeMap<>();
        List<String> bulkReads = new ArrayList<>();
        List<String> ownQueries = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(file).toString().replace('\\', '/');
                if (rel.equals(REPOSITORY)) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (source.replaceAll("\\s+", " ").contains("FROM PatientVitalSign ")
                        || source.contains("patient_vital_signs")) {
                    ownQueries.add(rel);
                }
                Matcher holder = Pattern.compile("PatientVitalSignRepository\\s+(\\w+)\\s*[;,)=]").matcher(source);
                Set<String> fields = new TreeSet<>();
                while (holder.find()) {
                    fields.add(holder.group(1));
                }
                if (fields.isEmpty()) {
                    continue;
                }
                for (String name : EVERY_SET.keySet()) {
                    if (Pattern.compile("\\.\\s*" + Pattern.quote(name) + "\\s*\\(").matcher(source).find()) {
                        found.computeIfAbsent(name, k -> new TreeSet<>()).add(rel);
                    }
                }
                // The inherited reads of every row (findAll, a query by example) have no place for the rule.
                for (String field : fields) {
                    if (Pattern.compile("\\b" + field + "\\s*\\.\\s*(findAll\\w*|findBy|findOne|count|getAll\\w*)\\s*\\(")
                            .matcher(source).find()) {
                        bulkReads.add(rel + " (" + field + ")");
                    }
                }
            }
        }
        Map<String, Set<String>> expected = new TreeMap<>();
        EVERY_SET.forEach((name, callers) -> {
            if (!callers.isEmpty()) {
                expected.put(name, new TreeSet<>(callers.keySet()));
            }
        });

        assertThat(found)
            .as("a new reader of every set (uncertain ones included) is decided here first: use a TIME_KNOWN read "
                + "for a current value or a decision, or name the file with what it does about an uncertain set")
            .isEqualTo(expected);
        assertThat(bulkReads).as("no inherited read of every vital set").isEmpty();
        assertThat(ownQueries)
            .as("a query on vital sets outside the repository escapes the rule")
            .containsExactlyInAnyOrder(
                // The tenancy check of FHIR ids: identifiers only, no reading.
                "fhir/FhirTenantBoundary.java",
                // The table's own name on the entity.
                "model/PatientVitalSign.java");
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            n++;
        }
        return n;
    }
}
