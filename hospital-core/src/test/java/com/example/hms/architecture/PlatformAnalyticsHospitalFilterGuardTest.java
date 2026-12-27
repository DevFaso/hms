package com.example.hms.architecture;

import com.example.hms.payload.dto.analytics.PlatformAnalyticsDTO;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA analytics-scope: on /super-admin/analytics a hospital chosen above the page changed three cards only. Every
 * other figure stayed the platform's under that hospital's name: 72 patients for a hospital with 7.
 *
 * <p>The rule, for the service behind the page: every repository read of
 * {@code PlatformAnalyticsServiceImpl} is handed the chosen hospital, and the query it runs uses it (or it
 * is the "no hospital" arm of a conditional whose other arm is); a read that is right for the whole
 * platform is listed in {@link #NETWORK_WIDE_READS} with its reason. And
 * every figure the answer carries is declared here as following the hospital or as network-wide
 * ({@link #NETWORK_WIDE_FIGURES}, which the screen labels: the portal's {@code analytics.spec.ts} holds
 * that half). A new figure fails until it is counted for the hospital or declared.
 *
 * <p>The behaviour is in {@code PlatformAnalyticsCountsPostgresIT} (two hospitals on PostgreSQL).
 */
@DisplayName("Analytics: every figure follows the hospital chosen, or is declared network-wide")
class PlatformAnalyticsHospitalFilterGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String SERVICE = "service/impl/PlatformAnalyticsServiceImpl.java";
    private static final String HOSPITAL = "hospitalId";

    private static final Pattern REPOSITORY_FIELD = Pattern.compile("(\\w+Repository)\\s+(\\w+)\\s*;");
    private static final Pattern CALL = Pattern.compile("\\b(\\w+)\\s*\\.\\s*(\\w+)\\s*\\(");
    private static final Pattern NAMES_THE_HOSPITAL = Pattern.compile("\\b" + HOSPITAL + "\\b");
    private static final Pattern CONSTANT = Pattern.compile("\\b[A-Z][A-Z0-9_]{2,}\\b");

    /** Reads that are the platform's whatever the hospital chosen, each with its reason. */
    static final Map<String, String> NETWORK_WIDE_READS = new TreeMap<>(Map.of(
        "HospitalRepository.countActiveHospitals",
        "the number of active hospitals of the network has no per-hospital meaning: the screen labels it",
        "HospitalRepository.findAllHospitals",
        "the hospitals table: the list is narrowed to the chosen hospital in the same statement"));

    /** Figures of the answer that stay the platform's with a hospital chosen. The screen labels each. */
    static final Set<String> NETWORK_WIDE_FIGURES = Set.of("activeHospitals");

    /** Figures of the answer counted for the hospital chosen. */
    static final Set<String> HOSPITAL_FIGURES = Set.of(
        "totalPatients", "totalEncounters", "totalAppointments", "totalInvoices", "totalLabOrders",
        "totalPrescriptions", "totalUsers", "appointmentTrend", "encounterTrend", "patientRegistrationTrend",
        "appointmentsByStatus", "encountersByStatus", "invoicesByStatus", "departmentUtilization",
        "hospitalMetrics");

    private static String read(String relative) {
        try {
            return SourceScan.stripComments(Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The repository reads of a service, as "Repository.method" to the arguments of each call. */
    static Map<String, String> repositoryReads(String service) {
        Map<String, String> fields = new LinkedHashMap<>();
        Matcher field = REPOSITORY_FIELD.matcher(service);
        while (field.find()) {
            fields.put(field.group(2), field.group(1));
        }
        Map<String, String> reads = new TreeMap<>();
        Matcher call = CALL.matcher(service);
        while (call.find()) {
            // The whole network's read in the arm taken with no hospital (hospitalId == null ? all : ofThisOne)
            // is the other half of a scoped figure: HospitalCountScopeGuardTest's rule, applied here too.
            if (!fields.containsKey(call.group(1))
                    || HospitalCountScopeGuardTest.isTheNoHospitalArm(service, call.start())) {
                continue;
            }
            int close = SourceScan.closingParen(service, call.end() - 1);
            String arguments = service.substring(call.end(), close);
            // Two calls of one method: a single one that leaves the hospital out is the one kept.
            reads.merge(fields.get(call.group(1)) + "." + call.group(2), arguments,
                (kept, next) -> NAMES_THE_HOSPITAL.matcher(kept).find() ? next : kept);
        }
        return reads;
    }

    /** The reads that are not handed the hospital. */
    static Set<String> readsWithoutTheHospital(String service) {
        return repositoryReads(service).entrySet().stream()
            .filter(read -> !NAMES_THE_HOSPITAL.matcher(read.getValue()).find())
            .map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * True when the query of {@code method} uses the {@code :hospitalId} it is given: in its own text, or
     * through a constant of the same repository that does.
     */
    static boolean queryUsesTheHospital(String repository, String method) {
        Matcher declared = Pattern.compile("\\b" + method + "\\s*\\(").matcher(repository);
        if (!declared.find()) {
            return false;
        }
        int from = Math.max(repository.lastIndexOf(';', declared.start()),
            repository.lastIndexOf('{', declared.start())) + 1;
        String head = repository.substring(from, declared.start());
        if (head.contains(":" + HOSPITAL)) {
            return true;
        }
        Matcher constant = CONSTANT.matcher(head);
        while (constant.find()) {
            Matcher definition = Pattern.compile("String\\s+" + constant.group() + "\\s*=").matcher(repository);
            if (definition.find()) {
                int end = SourceScan.indexOfOutsideLiterals(repository, ';', definition.end());
                if (end > 0 && repository.substring(definition.end(), end).contains(":" + HOSPITAL)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    @DisplayName("every repository read of the analytics is handed the hospital, and its query uses it")
    void everyReadFollowsTheHospital() {
        String service = read(SERVICE);
        Map<String, String> reads = repositoryReads(service);
        assertThat(reads).as("the scan still finds the reads of the service").hasSizeGreaterThan(15);

        assertThat(readsWithoutTheHospital(service))
            .as("a figure of /super-admin/analytics read for every hospital whatever the one chosen: pass it "
                + "the hospitalId of getAnalytics, or list it in NETWORK_WIDE_READS with the reason and have "
                + "the screen label the figure; an entry that no longer applies is removed" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(NETWORK_WIDE_READS.keySet());

        Set<String> ignored = new TreeSet<>();
        for (String read : reads.keySet()) {
            if (NETWORK_WIDE_READS.containsKey(read)) {
                continue;
            }
            String[] parts = read.split("\\.");
            if (!queryUsesTheHospital(read("repository/" + parts[0] + ".java"), parts[1])) {
                ignored.add(read);
            }
        }
        assertThat(ignored).as("the query is given the hospital and does not filter on it (:hospitalId)"
            + SourceScan.MANDATE).isEmpty();

        // The hospitals table is narrowed where it is read.
        String metrics = SourceScan.methodBody(service, "buildHospitalMetrics");
        assertThat(metrics.substring(metrics.indexOf("findAllHospitals"))).contains(HOSPITAL + ".equals(");
    }

    @Test
    @DisplayName("every figure of the answer is declared: counted for the hospital, or network-wide")
    void everyFigureIsDeclared() {
        Set<String> figures = Arrays.stream(PlatformAnalyticsDTO.class.getDeclaredFields())
            .filter(f -> !Modifier.isStatic(f.getModifiers()) && !f.isSynthetic())
            .map(Field::getName).filter(name -> !HOSPITAL.equals(name))
            .collect(Collectors.toCollection(TreeSet::new));
        Set<String> declared = new TreeSet<>(HOSPITAL_FIGURES);
        declared.addAll(NETWORK_WIDE_FIGURES);

        assertThat(figures).as("a new analytics figure: count it for the chosen hospital and add it to "
            + "HOSPITAL_FIGURES, or add it to NETWORK_WIDE_FIGURES and label it on the screen"
            + SourceScan.MANDATE).containsExactlyInAnyOrderElementsOf(declared);
        assertThat(HOSPITAL_FIGURES).doesNotContainAnyElementsOf(NETWORK_WIDE_FIGURES);
    }

    @Test
    @DisplayName("a planted read that ignores the hospital is found")
    void aPlantedReadIsFound() {
        String fields = "class S { private final ThingRepository things; private final OtherRepository others; ";
        assertThat(readsWithoutTheHospital(fields
            + "Dto get(int days, UUID hospitalId) { return new Dto(things.countAt(hospitalId), others.count()); } }"))
            .containsExactly("OtherRepository.count");
        assertThat(readsWithoutTheHospital(fields
            + "Dto get(UUID hospitalId) { return new Dto(things.perDay(from, to, hospitalId), "
            + "others.perStatus(hospitalId)); } }")).isEmpty();
        // A second call of the same read that drops the hospital is not hidden by the first.
        assertThat(readsWithoutTheHospital(fields
            + "Dto get(UUID hospitalId) { return new Dto(things.countAt(hospitalId), things.countAt(null)); } }"))
            .containsExactly("ThingRepository.countAt");
        // The network's read as the arm taken with no hospital is the other half of a scoped figure...
        assertThat(readsWithoutTheHospital(fields
            + "List<Row> perDay(UUID hospitalId) { return hospitalId == null ? others.perDay(from, to) "
            + ": things.perDay(from, to, hospitalId); } }")).isEmpty();
        // ...and in the arm taken WITH a hospital it is the defect.
        assertThat(readsWithoutTheHospital(fields
            + "List<Row> perDay(UUID hospitalId) { return hospitalId != null ? others.perDay(from, to) "
            + ": things.perDay(from, to, hospitalId); } }")).containsExactly("OtherRepository.perDay");
        // Another variable is not the hospital.
        assertThat(readsWithoutTheHospital(fields
            + "Dto get(UUID hospitalId) { return new Dto(things.countAt(otherHospitalId)); } }"))
            .containsExactly("ThingRepository.countAt");

        String repository = "interface ThingRepository { String AT_HOSPITAL = \"(:hospitalId IS NULL OR t.hospital.id = :hospitalId)\"; "
            + "@Query(\"select count(t) from Thing t where \" + AT_HOSPITAL) long countAt(@Param(\"hospitalId\") UUID hospitalId); "
            + "@Query(\"select count(t) from Thing t where t.hospital.id = :hospitalId\") long here(UUID hospitalId); "
            + "@Query(\"select count(t) from Thing t\") long ignores(@Param(\"hospitalId\") UUID hospitalId); }";
        assertThat(queryUsesTheHospital(repository, "countAt")).isTrue();
        assertThat(queryUsesTheHospital(repository, "here")).isTrue();
        assertThat(queryUsesTheHospital(repository, "ignores")).isFalse();
    }
}
