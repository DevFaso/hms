package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A request acts at ONE hospital. For a caller who works at several and selected one, what the
 * request reads and manages is that hospital's, exactly as for a colleague who works only there;
 * another hospital's rows are reached through the sharing rule ({@code RecordAccessPolicy}) and
 * nothing else. Held for the whole class, in four places a new service could slip past:
 * <ol>
 *   <li><b>The caller's hospitals as a set.</b> Every hospital a caller holds
 *       ({@code getPermittedHospitalIds()}, {@code workingHospitalIds(}, {@code heldHospitals(},
 *       {@code getStaffHospitalIds()}) is read only by the files recorded here, each with its
 *       reason. Anything else asks {@code ActingScopeResolver} (or
 *       {@code HospitalScopeUtils.resolveScope}), which answer the hospital acted at.</li>
 *   <li><b>A role read at a row's hospital.</b> A file that asks the assignment table whether a
 *       user holds a role AT a given hospital ({@code existsActiveByUserAndHospitalAndAnyRoleCode})
 *       also asks whether the request acts there ({@code actsAtAnotherHospitalThan}, or
 *       {@code requirePinned()} compared with the row), or is recorded here with its reason. A
 *       caller of A and B holds the role at A while acting at B; the role alone is not enough.</li>
 *   <li><b>The caller's assignments.</b> A file that reads every active assignment of a user
 *       ({@code findByUser_IdAndActiveTrue}) to decide what the CALLER may read, administer or grant
 *       keeps the rows of the hospital acted at ({@code actsAtAnotherHospital},
 *       {@code actsAtAnotherHospitalThan}), or is recorded here with its reason.</li>
 *   <li><b>The two resolvers themselves</b> keep the rule: the repository scope and the service
 *       scope both answer the pinned hospital first.</li>
 * </ol>
 * The recorded lists only shrink: an entry that no longer matches fails the test too.
 */
@DisplayName("a request reads and manages the hospital it acts at, whatever else its caller holds")
class ActingHospitalScopeGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static final String RESOLVER = "security/tenant/ActingScopeResolver.java";
    private static final String SCOPE_UTILS = "service/support/HospitalScopeUtils.java";

    /** Who may read every hospital a caller holds, and why. */
    private static final Map<String, Map<String, String>> EVERY_HOSPITAL_HELD = Map.of(
        "getPermittedHospitalIds()", Map.of(
            RESOLVER, "the resolver: decides what may be named, and the scope while none is selected",
            "security/context/HospitalContextRequestOverrides.java", "decides whether X-Hospital-Id may be named",
            "security/tenant/RequestBodyScopeAdvice.java", "decides whether a body's hospital may be named",
            "security/TenantLifecycleGate.java", "the lifecycle gate: a blocked tenant blocks its whole session",
            "fhir/FhirTenantBoundary.java", "checks the pinned hospital is one the caller holds",
            "service/AppointmentServiceImpl.java", "a debug log line; the scope comes from the resolver"),
        "workingHospitalIds(", Map.of(
            RESOLVER, "the resolver: the scope while none is selected",
            "security/tenant/RequestBodyScopeAdvice.java", "the hospitals a body is measured against while none is selected",
            SCOPE_UTILS, "heldHospitals, below",
            "service/StaffSchedulingServiceImpl.java", "one person's planning, only while none is selected (AMBIGUOUS)"),
        "heldHospitals(", Map.of(
            SCOPE_UTILS, "its declaration, and resolveScope while none is selected",
            "service/HospitalServiceImpl.java", "the caller's own workplaces: the hospital records, no patient or staff row"),
        "getStaffHospitalIds()", Map.of(
            "security/ActingHospitalRoles.java", "the roles of the session, read where the request acts",
            "controller/AuditEventLogController.java", "the caller's own audit trail",
            "security/chart/RestrictedChartGate.java", "whether the caller is staff anywhere, not a read scope",
            "security/TenantLifecycleGate.java", "which blocked facility a refusal may name: a workplace, no read scope",
            "security/WebSocketSubscriptionInterceptor.java", "a socket has no acting hospital: its own topic rule"));

    private static final String ROLE_AT_HOSPITAL = "existsActiveByUserAndHospitalAndAnyRoleCode(";

    /** The spellings that hold a role lookup to the hospital the request acts at. */
    private static final List<String> HELD_TO_THE_ACTING_HOSPITAL = List.of(
        "actsAtAnotherHospitalThan(", "callerActsElsewhere(", "requirePinned()");

    /** Role lookups that are not about the caller acting on a row, and why. */
    private static final Map<String, String> ROLE_LOOKUP_NOT_THE_CALLERS = Map.of(
        "repository/UserRoleHospitalAssignmentRepository.java", "the query's declaration",
        "fhir/FhirTenantBoundary.java", "asked about the hospital the FHIR request is bound to (boundHospital)",
        "service/integration/impl/MllpInboundAdtVisitProjectionServiceImpl.java",
        "an inbound interface message: the configured admitting provider's role, no caller",
        "service/platform/impl/AdtIntakeProviderConfigServiceImpl.java",
        "the role of the provider named in the configuration, not the caller's");

    private static final String EVERY_ASSIGNMENT = "findByUser_IdAndActiveTrue(";

    /** The spellings that keep a caller's assignments to the hospital the request acts at. */
    private static final List<String> KEPT_TO_THE_ACTING_HOSPITAL = List.of(
        "actsAtAnotherHospital(", "actsAtAnotherHospitalThan(");

    /** Reads of every assignment that are not the caller's reach over rows, and why. */
    private static final Map<String, String> EVERY_ASSIGNMENT_NOT_A_REACH = Map.of(
        "repository/UserRoleHospitalAssignmentRepository.java", "the query's declaration",
        "security/provider/FacilityAssignmentGuard.java",
        "the facility kinds of the person being assigned, not the caller's reach",
        "service/AuditEventLogServiceImpl.java",
        "where a sign-in row is filed, and the organisation administrator's reach (the organisation, by rule)",
        "service/DashboardConfigurationServiceImpl.java",
        "the caller's own dashboard layout, one per assignment: no row of any hospital",
        "service/LabOrderServiceImpl.java", "the ordering clinician's assignment AT the order's hospital",
        "service/provider/ProviderDirectoryServiceImpl.java", "filtered to the hospital acted at (actingHospitalId)",
        "service/provider/ProviderSeatResolver.java", "the provider seat: it establishes the scope",
        "service/recordaccess/CrossHospitalReachRecorder.java",
        "the assignment an audit row is filed under, at the hospital acted at");

    @Test
    @DisplayName("a caller's assignments decide a reach only at the hospital the request acts at")
    void theCallersAssignmentsAreKeptToTheActingHospital() throws IOException {
        List<String> problems = new ArrayList<>();
        List<String> users = filesContaining(EVERY_ASSIGNMENT);
        for (String file : users) {
            if (EVERY_ASSIGNMENT_NOT_A_REACH.containsKey(file)) {
                continue;
            }
            String source = codeOf(read(MAIN.resolve(file)));
            if (KEPT_TO_THE_ACTING_HOSPITAL.stream().noneMatch(source::contains)) {
                problems.add(file + " reads every active assignment of a user without keeping those of the hospital "
                    + "the request acts at: filter with ActingScopeResolver.actsAtAnotherHospital / "
                    + "TenantOwnership.actsAtAnotherHospitalThan, or record why it is not the caller's reach");
            }
        }
        for (String recorded : EVERY_ASSIGNMENT_NOT_A_REACH.keySet()) {
            if (!users.contains(recorded)) {
                problems.add(recorded + " no longer reads " + EVERY_ASSIGNMENT + ": remove it, the list only shrinks");
            }
        }
        assertThat(problems).as("a caller's assignments used as a reach").isEmpty();
        assertThat(methodBody(read(MAIN.resolve("service/support/UserAccountAccess.java")), "private Caller caller("))
            .as("the account rules read the caller at the hospital acted at")
            .contains("atTheHospitalActedAt(active)");
    }

    @Test
    @DisplayName("every hospital a caller holds is read only where recorded; everything else asks the resolver")
    void theCallersHospitalsAreNotAScope() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> rule : new TreeMap<>(EVERY_HOSPITAL_HELD).entrySet()) {
            List<String> users = filesContaining(rule.getKey());
            for (String file : users) {
                if (!rule.getValue().containsKey(file)) {
                    problems.add(file + " reads " + rule.getKey() + ": every hospital the caller holds is not what a "
                        + "request reads or manages. Ask ActingScopeResolver (current(), requirePinned(), "
                        + "readableHospitalIds) or HospitalScopeUtils.resolveScope");
                }
            }
            for (String recorded : rule.getValue().keySet()) {
                if (!users.contains(recorded)) {
                    problems.add(recorded + " no longer reads " + rule.getKey() + ": remove it, the list only shrinks");
                }
            }
        }
        assertThat(problems).as("the caller's hospitals used as a scope").isEmpty();
    }

    @Test
    @DisplayName("a role read at a row's hospital is held to the hospital the request acts at")
    void aRoleAtTheRowsHospitalNeedsTheRequestToActThere() throws IOException {
        List<String> problems = new ArrayList<>();
        List<String> users = filesContaining(ROLE_AT_HOSPITAL);
        for (String file : users) {
            if (ROLE_LOOKUP_NOT_THE_CALLERS.containsKey(file)) {
                continue;
            }
            String source = read(MAIN.resolve(file));
            if (HELD_TO_THE_ACTING_HOSPITAL.stream().noneMatch(source::contains)) {
                problems.add(file + " asks for a role at a given hospital without asking whether the request acts "
                    + "there: add TenantOwnership.actsAtAnotherHospitalThan(hospitalId) to the check, go through "
                    + "RoleValidator, or record why the lookup is not about the caller");
            }
        }
        for (String recorded : ROLE_LOOKUP_NOT_THE_CALLERS.keySet()) {
            if (!users.contains(recorded)) {
                problems.add(recorded + " no longer reads " + ROLE_AT_HOSPITAL + ": remove it, the list only shrinks");
            }
        }
        assertThat(problems).as("role lookups at a row's hospital").isEmpty();
    }

    @Test
    @DisplayName("both scope answers put the hospital acted at first, and a named hospital cannot replace it")
    void theResolversKeepTheRule() throws IOException {
        String resolver = read(MAIN.resolve(RESOLVER));
        String readable = methodBody(resolver, "public static Set<UUID> readableHospitalIds(");
        assertThat(readable.indexOf("actsAtAnotherHospital(context)"))
            .as("readableHospitalIds answers the pinned hospital before the permitted set")
            .isBetween(0, readable.indexOf("workingHospitalIds(context)"));
        String narrow = methodBody(resolver, "public ActingScope narrowTo(");
        assertThat(narrow.indexOf("actsAtAnotherHospital(context)"))
            .as("narrowTo refuses another hospital before it narrows")
            .isBetween(0, narrow.indexOf("HospitalContextHolder.narrow("));
        assertThat(narrow).contains("ActingScope.Reason.OTHER_HOSPITAL");

        String utils = read(MAIN.resolve(SCOPE_UTILS));
        String scope = methodBody(utils, "public static Set<UUID> resolveScope(");
        assertThat(scope.indexOf("actsAtAnotherHospital(context)"))
            .as("resolveScope answers the pinned hospital before the hospitals held")
            .isBetween(0, scope.indexOf("heldHospitals(context)"));

        String advice = read(MAIN.resolve("security/tenant/RequestBodyScopeAdvice.java"));
        assertThat(methodBody(advice, "private void actAt("))
            .as("a body's hospital is refused once the request acts at another")
            .contains("ActingScopeResolver.actsAtAnotherHospital(context)");
    }

    /* --------------------------------------------------------------------- */

    private static List<String> filesContaining(String token) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : (Iterable<Path>) files.filter(path -> path.toString().endsWith(".java"))::iterator) {
                if (codeOf(read(file)).contains(token)) {
                    found.add(MAIN.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        return found;
    }

    /** The source without its comments, so a mention in a javadoc is not a use. */
    private static String codeOf(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertThat(start).as(signature).isNotNegative();
        int end = source.indexOf("\n    }", start);
        assertThat(end).as(signature + " end").isPositive();
        return source.substring(start, end);
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
