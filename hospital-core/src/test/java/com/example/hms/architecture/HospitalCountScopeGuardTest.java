package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
 * A count or a statistic a hospital reads is that hospital's own.
 *
 * <p>QA r120 D-1: a status summary counted with a repository method that names no hospital, so each hospital
 * read the platform's totals as its own. {@code RecordReadHospitalScopeGuardTest} watches the reads that return
 * rows; this guard watches the ones that return a number.
 *
 * <p>What is watched: a repository aggregate (a {@code count…}/{@code sum…} method, or a {@code @Query} with
 * {@code COUNT(}, {@code SUM(}, {@code AVG(} or {@code GROUP BY}) that takes nothing that bounds it: no
 * hospital, organisation or tenant in its name, its query or its parameters, and no parameter that names a
 * row the caller already resolved (an id, a patient, a user, an order…). The built-in {@code count()} of a
 * repository whose entity carries a hospital, and is not under the repository tenant filter, is one too.
 *
 * <p>The rule: the call is the "no hospital" arm of a conditional on the hospital the caller acts at (the
 * {@code actingHospitalId == null ? all : ofThisHospital} shape every scoped summary uses, so the total of
 * all hospitals is the verified super-admin's global view only), or its method is listed in
 * {@link #PLATFORM_TOTALS} with the reason the platform's total is right there. A null check elsewhere in the
 * method does not count: {@code if (hospitalId == null) throw …; return repository.countByStatus(x);} gives
 * every hospital the platform's total. The list is exact: an entry that is fixed, renamed or removed fails
 * until the list follows.
 *
 * <p>The behaviour is in {@code RecordReadScopePostgresIT} (two hospitals over HTTP) and in the services' own
 * tests.
 */
@DisplayName("A count a hospital reads is counted for that hospital")
class HospitalCountScopeGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static final Pattern HOSPITAL_FIELD = Pattern.compile("\\b(?:Hospital\\s+hospital|UUID\\s+hospitalId)\\s*;");
    private static final Pattern REPOSITORY = Pattern.compile("interface (\\w+)\\s+extends [^{]*Repository<\\s*(\\w+)\\s*,[^{]*\\{");
    private static final Pattern SIGNATURE = Pattern.compile("(\\w+)\\s*\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)\\s*$");
    private static final Pattern AGGREGATE_NAME = Pattern.compile("^(?:count|sum).*");
    private static final Pattern AGGREGATE_QUERY = Pattern.compile("(?i)\\b(?:count|sum|avg)\\s*\\(|group\\s+by");
    private static final Pattern NAMES_A_TENANT = Pattern.compile("(?i)hospital|tenant|organi[sz]ation");
    private static final Pattern PARAM_ANNOTATION = Pattern.compile("@[\\w.]+(?:\\(\"[^\"]*\"\\))?");
    private static final Pattern ROW_KEY_PARAMETER = Pattern.compile(
        "\\w*(?:Id|Ids)|ids?|(?i:\\w*(?:patient|user|staff|episode|order|invoice|encounter|plan|session|hash|key"
            + "|code|recipient)\\w*)");
    private static final Pattern REPOSITORY_FIELD = Pattern.compile("(\\w+Repository)\\s+(\\w+)\\s*;");
    private static final Pattern METHOD = Pattern.compile(
        "\\b(?:public|private|protected)\\s+(?:static\\s+|final\\s+)*[\\w<>\\[\\], .?]+\\s+(\\w+)\\s*\\(([^)]*)\\)[^{;=]*\\{");
    private static final Pattern CALL = Pattern.compile("\\b(\\w+)\\s*\\.\\s*(\\w+)\\(");

    /** A conditional on a hospital or a scope: group 1 is its operator, and what follows is its first arm. */
    static final Pattern HOSPITAL_CONDITIONAL =
        Pattern.compile("\\b\\w*(?:[hH]ospital|[sS]cope)\\w*\\s*([!=])=\\s*null\\s*\\)?\\s*\\?");
    /** An {@code if} on a hospital or a scope being absent, read up to the brace that opens its block. */
    private static final Pattern IF_NO_HOSPITAL =
        Pattern.compile("\\bif\\s*\\(\\s*\\w*(?:[hH]ospital|[sS]cope)\\w*\\s*==\\s*null\\s*\\)\\s*$");
    /** The colon between the two arms of a conditional; a method reference ({@code ::}) is not one. */
    private static final Pattern ARM_SEPARATOR = Pattern.compile("(?<!:):(?!:)");

    private static final String SUPER_ADMIN = "platform figures: the controller admits the super-admin only";
    private static final String WATCH = "a scheduled platform watch job: no caller, and no figure is returned to one";

    /** Methods where the total of every hospital is the right answer, each with its reason. */
    static final Map<String, String> PLATFORM_TOTALS = new TreeMap<>();

    static {
        for (String platform : List.of("PlatformAnalyticsServiceImpl.getAnalytics",
                "PlatformAnalyticsServiceImpl.buildDepartmentUtilization",
                "SuperAdminDashboardServiceImpl.getSummary",
                "SuperAdminPlatformRegistryServiceImpl.getRegistrySummary",
                "SuperAdminIntegrationMessageServiceImpl.search",
                "SuperAdminAuditAggregationServiceImpl.fetchFrontendRows",
                "SuperAdminAuditAggregationServiceImpl.fetchPermissionMatrixRows")) {
            PLATFORM_TOTALS.put(platform, SUPER_ADMIN);
        }
        PLATFORM_TOTALS.put("MainWatchAgent.saveFailures", WATCH);
        PLATFORM_TOTALS.put("WatchAgent.checkErrorAgain", WATCH);
        PLATFORM_TOTALS.put("FhirBulkExportService.activeJobCount",
            "the number of export jobs still open on the server, for operators: no controller serves it");
        PLATFORM_TOTALS.put("RestrictedChartGate.anyRestricted",
            "a yes/no that lets a request skip the restricted-chart lookup when no chart is restricted anywhere: "
                + "it is never returned to the caller");
    }

    private record Source(String name, String text) { }

    private static List<Source> sources() {
        List<Source> sources = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                sources.add(new Source(file.getFileName().toString().replace(".java", ""),
                    SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sources;
    }

    /** Entities that carry a hospital and are not under the repository tenant filter. */
    private static Set<String> hospitalEntities(List<Source> sources) {
        Set<String> entities = new HashSet<>();
        for (Source source : sources) {
            if (source.text().contains("@Entity") && HOSPITAL_FIELD.matcher(source.text()).find()
                    && !source.text().matches("(?s).*class " + source.name() + "[^{]*TenantScoped\\b.*")) {
                entities.add(source.name());
            }
        }
        return entities;
    }

    /** The unbounded aggregates one repository source declares, as "Repository.method". */
    static Set<String> unboundedAggregates(String repositorySource, Set<String> hospitalEntities) {
        Set<String> unbounded = new TreeSet<>();
        Matcher repository = REPOSITORY.matcher(repositorySource);
        if (!repository.find()) {
            return unbounded;
        }
        String name = repository.group(1);
        if (hospitalEntities.contains(repository.group(2))) {
            unbounded.add(name + ".count");
        }
        int from = repository.end();
        while (true) {
            int end = SourceScan.indexOfOutsideLiterals(repositorySource, ';', from);
            if (end < 0) {
                break;
            }
            String declaration = repositorySource.substring(from, end);
            from = end + 1;
            // A default method's body ends in '}': what follows it is the next declaration.
            declaration = declaration.substring(declaration.lastIndexOf('}') + 1);
            Matcher signature = SIGNATURE.matcher(declaration);
            if (!signature.find()) {
                continue;
            }
            String method = signature.group(1);
            String annotations = declaration.substring(0, signature.start());
            String parameters = PARAM_ANNOTATION.matcher(signature.group(2)).replaceAll("");
            boolean aggregate = AGGREGATE_NAME.matcher(method).matches() || AGGREGATE_QUERY.matcher(annotations).find();
            if (aggregate && !NAMES_A_TENANT.matcher(method + parameters + annotations).find()
                    && !namesARow(parameters)) {
                unbounded.add(name + "." + method);
            }
        }
        return unbounded;
    }

    private static boolean namesARow(String parameters) {
        for (String parameter : parameters.split(",")) {
            String[] words = parameter.trim().split("\\s+");
            if (ROW_KEY_PARAMETER.matcher(words[words.length - 1]).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the call at {@code call} is the arm a conditional takes when there is no hospital: in the same
     * statement, after {@code hospital == null ?} and before its colon, or after the colon of
     * {@code hospital != null ? … :}; or directly in the block of {@code if (hospital == null) { … }}.
     */
    static boolean isTheNoHospitalArm(String body, int call) {
        int depth = 0;
        for (int i = call - 1; i >= 0; i--) {
            char ch = body.charAt(i);
            if (ch == '}') {
                depth++;
            } else if (ch == '{' && depth-- == 0) {
                if (IF_NO_HOSPITAL.matcher(body.substring(0, i)).find()) {
                    return true;
                }
                break;
            }
        }
        int statement = Math.max(body.lastIndexOf(';', call), Math.max(body.lastIndexOf('{', call),
            body.lastIndexOf('}', call))) + 1;
        String before = body.substring(statement, call);
        Matcher conditional = HOSPITAL_CONDITIONAL.matcher(before);
        boolean noHospitalArm = false;
        while (conditional.find()) {
            boolean pastTheColon = ARM_SEPARATOR.matcher(before.substring(conditional.end())).find();
            noHospitalArm = "=".equals(conditional.group(1)) != pastTheColon;
        }
        return noHospitalArm;
    }

    /** The methods of one class that read an unbounded aggregate outside the "no hospital" arm of a conditional. */
    static Map<String, String> platformTotals(String code, Set<String> unbounded) {
        Map<String, String> fields = new HashMap<>();
        Matcher field = REPOSITORY_FIELD.matcher(code);
        while (field.find()) {
            fields.put(field.group(2), field.group(1));
        }
        Map<String, String> found = new TreeMap<>();
        Matcher declared = METHOD.matcher(code);
        while (declared.find()) {
            int end = SourceScan.closingBrace(code, declared.end() - 1);
            if (end <= 0) {
                continue;
            }
            String body = code.substring(declared.end(), end);
            Matcher call = CALL.matcher(body);
            while (call.find()) {
                String aggregate = fields.get(call.group(1)) + "." + call.group(2);
                if (fields.containsKey(call.group(1)) && unbounded.contains(aggregate)
                        && !isTheNoHospitalArm(body, call.start())) {
                    found.put(declared.group(1), aggregate);
                }
            }
        }
        return found;
    }

    @Test
    void everyCountAHospitalReadsNamesTheHospital() {
        List<Source> sources = sources();
        Set<String> entities = hospitalEntities(sources);
        Set<String> unbounded = new TreeSet<>();
        for (Source source : sources) {
            unbounded.addAll(unboundedAggregates(source.text(), entities));
        }
        assertThat(unbounded).as("the scan still finds the aggregates that name no hospital")
            .contains("ObgynReferralRepository.countByStatus", "ObgynReferralRepository.countByStatusAndSlaDueAtBefore",
                "RefillRequestRepository.countByStatus", "BedRepository.countAllGroupByWardIdAndStatus",
                "AppointmentRepository.countByAppointmentDateBetween", "ObgynReferralRepository.count")
            .doesNotContain("ObgynReferralRepository.countByStatusAndHospital_Id")
            .hasSizeGreaterThan(100);

        Set<String> found = new TreeSet<>();
        for (Source source : sources) {
            if (REPOSITORY.matcher(source.text()).find()) {
                continue;
            }
            platformTotals(source.text(), unbounded)
                .forEach((method, aggregate) -> found.add(source.name() + "." + method));
        }
        assertThat(found).as("a count over every hospital's rows: count for the acting hospital, and keep the total "
            + "as the other arm of the same conditional (actingHospitalId == null ? all : ofThisHospital), or list "
            + "the method in "
            + "PLATFORM_TOTALS with the reason; an entry of that list that no longer applies is removed"
            + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(PLATFORM_TOTALS.keySet());
    }

    @Test
    void aPlantedPlatformTotalIsFoundAndAScopedOneIsNot() {
        Set<String> entities = Set.of("Thing");
        String repository = "public interface ThingRepository extends JpaRepository<Thing, UUID> { "
            + "long countByStatus(Status status); "
            + "long countByStatusAndHospital_Id(Status status, UUID hospitalId); "
            + "long countByPatient_Id(UUID patientId); "
            + "@Query(\"select t.status, count(t) from Thing t group by t.status\") List<Object[]> perStatus(); "
            + "@Query(\"select t.status, count(t) from Thing t where t.hospital.id = :h group by t.status\") "
            + "List<Object[]> perStatusAt(@Param(\"h\") UUID h); "
            + "List<Thing> findByStatus(Status status); }";
        Set<String> unbounded = unboundedAggregates(repository, entities);
        assertThat(unbounded).containsExactlyInAnyOrder("ThingRepository.count", "ThingRepository.countByStatus",
            "ThingRepository.perStatus");
        // An entity with no hospital: its own count() is not a hospital's figure.
        assertThat(unboundedAggregates(repository, Set.of())).doesNotContain("ThingRepository.count");

        String fields = "class S { private final ThingRepository things; ";
        assertThat(platformTotals(fields + "public Dto getSummary() { return new Dto(things.countByStatus(OPEN)); } }",
            unbounded)).containsOnlyKeys("getSummary");
        assertThat(platformTotals(fields + "public long total() { return things.count(); } }", unbounded))
            .containsOnlyKeys("total");
        assertThat(platformTotals(fields + "public List<Object[]> breakdown() { return things\n    .perStatus(); } }",
            unbounded)).containsOnlyKeys("breakdown");
        // The total is the global branch of a method that counts for the acting hospital.
        assertThat(platformTotals(fields + "public Dto getSummary() { UUID actingHospitalId = acting(); "
            + "return new Dto(actingHospitalId == null ? things.countByStatus(OPEN) "
            + ": things.countByStatusAndHospital_Id(OPEN, actingHospitalId)); } }", unbounded)).isEmpty();
        assertThat(platformTotals(fields + "public Dto getSummary() { UUID hospitalId = acting(); "
            + "return new Dto((hospitalId != null)\n ? things.countByStatusAndHospital_Id(OPEN, hospitalId)\n"
            + " : things.countByStatus(OPEN)); } }", unbounded)).isEmpty();
        assertThat(platformTotals(fields + "public List<Object[]> breakdown() { Set<UUID> scope = scope(); "
            + "List<Object[]> rows; if (scope == null) { rows = things.perStatus(); } else { rows = things.perStatusAt(scope); } "
            + "return rows; } }", unbounded)).isEmpty();
        // A null check elsewhere in the method bounds nothing: every hospital would read the total.
        assertThat(platformTotals(fields + "public long open() { UUID hospitalId = acting(); "
            + "if (hospitalId == null) { throw refused(); } return things.countByStatus(OPEN); } }", unbounded))
            .containsOnlyKeys("open");
        assertThat(platformTotals(fields + "public Dto getSummary() { UUID scope = acting(); "
            + "long here = scope != null ? things.countByStatusAndHospital_Id(OPEN, scope) : 0; "
            + "return new Dto(here, things.count()); } }", unbounded)).containsOnlyKeys("getSummary");
        assertThat(platformTotals(fields + "public List<Object[]> breakdown() { Set<UUID> scope = scope(); "
            + "if (scope == null) { log(); } else { return things.perStatus(); } return List.of(); } }", unbounded))
            .containsOnlyKeys("breakdown");
        // The total in the arm taken WITH a hospital is the defect itself.
        assertThat(platformTotals(fields + "public long open() { UUID hospitalId = acting(); "
            + "return hospitalId != null ? things.countByStatus(OPEN) : 0; } }", unbounded)).containsOnlyKeys("open");
        assertThat(platformTotals(fields + "public long open() { UUID hospitalId = acting(); "
            + "return hospitalId == null ? 0 : things.countByStatus(OPEN); } }", unbounded)).containsOnlyKeys("open");
        // A count that names the hospital, or a row the caller resolved, is not a platform total.
        assertThat(platformTotals(fields + "public long here(UUID h) { return things.countByStatusAndHospital_Id(OPEN, h); } "
            + "public long ofPatient(UUID p) { return things.countByPatient_Id(p); } }", unbounded)).isEmpty();
    }
}
