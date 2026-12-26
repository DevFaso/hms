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
 * A service read of a hospital's row names the hospital it is read at.
 *
 * <p>The rows this guard watches are those of an entity that carries a hospital and is not covered by the
 * repository tenant filter ({@code TenantScoped}): nothing bounds a finder of theirs unless the service does.
 * A public read method of a {@code @Service} that loads such a row by id ({@code findById}), or lists such rows
 * for a {@code patientId} it was handed, must hold the read to the caller's hospital: in its own body, or in a
 * private method of the class it calls. What counts is listed in {@link #CHECK}: the acting hospital
 * ({@code TenantOwnership}, {@code RecordReadScope}, {@code RoleValidator.requireActiveHospitalId}), the chart
 * gate ({@code PatientChartAccess}), the sharing rule ({@code readableHospitalIds}), the tenant-scoped patient
 * finder, or a comparison with the row's hospital.
 *
 * <p>Not flagged: a method that takes a {@code hospitalId} (its caller names the hospital; the controller's
 * scope and {@code HospitalIdNarrowingInterceptor} bound it, and {@code CrossHospitalIsolationPostgresIT}
 * drives it), and the FHIR providers ({@code FhirTenantBoundaryInterceptor} bounds every FHIR read at once).
 * A read that is rightly not held to a hospital is listed in {@link #NOT_HOSPITAL_BOUND} with its reason; the
 * list is exact, so an entry that is fixed, renamed or removed fails until the list follows.
 *
 * <p>The behaviour is in {@code RecordReadScopePostgresIT} (the real filter chain, two hospitals, and a
 * clinician who works at both) and in the services' own tests.
 */
@DisplayName("A service read of a hospital's row is held to the hospital it is read at")
class RecordReadHospitalScopeGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static final Pattern HOSPITAL_FIELD = Pattern.compile("\\b(?:Hospital\\s+hospital|UUID\\s+hospitalId)\\s*;");
    private static final Pattern REPOSITORY_ENTITY =
        Pattern.compile("interface (\\w+) extends [^{]*Repository<\\s*(\\w+)\\s*,");
    private static final Pattern REPOSITORY_FIELD = Pattern.compile("(\\w+Repository)\\s+(\\w+)\\s*;");
    private static final Pattern METHOD = Pattern.compile(
        "\\b(public|private|protected)\\s+(?:static\\s+|final\\s+)*[\\w<>\\[\\], .?]+\\s+(\\w+)\\s*\\(([^)]*)\\)[^{;=]*\\{");
    private static final Pattern READ_NAME =
        Pattern.compile("^(?:get|find|list|search|load|read|count|fetch|has|is|exists|calculate|summar).*");
    private static final Pattern BY_ID = Pattern.compile("\\b(\\w+)\\.findById\\(");
    private static final Pattern BY_PATIENT = Pattern.compile("\\b(\\w+)\\.(\\w+)\\(\\s*patientId\\b");

    /** What holds a read to a hospital. */
    static final Pattern CHECK = Pattern.compile(
        "TenantOwnership\\.|recordReadScope\\.|[cC]hartAccess\\.|readableHospitalIds|requireActiveHospitalId"
            + "|pinnedHospitalId|[aA]ctingHospital|[aA]ctiveHospital|Scope\\b|scope\\(|[rR]eadHospital\\(|AtHospital\\("
            + "|\\.equals\\([^;]*[hH]ospital|[hH]ospital[^;]*\\.equals\\(");

    private static final String PORTAL = "the patient's own record: PatientPortalServiceImpl resolves the patient "
        + "from the signed-in account before it calls, and no staff endpoint reaches this method";

    /** Reads that are rightly not held to a hospital, each with its reason. */
    static final Map<String, String> NOT_HOSPITAL_BOUND = new TreeMap<>();

    static {
        for (String own : List.of("BillingInvoiceServiceImpl.getInvoicesForPortalPatient",
                "ConsultationServiceImpl.getConsultationsForPortalPatient",
                "GeneralReferralServiceImpl.getReferralsForPortalPatient",
                "PrescriptionServiceImpl.getPrescriptionsForPortalPatient",
                "TreatmentPlanServiceImpl.listForPortalPatient",
                "PharmacyClaimServiceImpl.listByPatientForSelf",
                "PharmacyPaymentServiceImpl.listByPatientForSelf")) {
            NOT_HOSPITAL_BOUND.put(own, PORTAL);
        }
        NOT_HOSPITAL_BOUND.put("PatientPrimaryCareServiceImpl.getOwnPrimaryCareLinks",
            "the patient's own care team: requireCallerIsThePatient, then the hospitals that register them");
        NOT_HOSPITAL_BOUND.put("MllpAllowedSenderServiceImpl.getById",
            "platform operations: MllpAllowedSenderController admits the super-admin only");
        NOT_HOSPITAL_BOUND.put("PatientEducationServiceImpl.getResourceById",
            "education material, not a patient's record: the same page the patient portal serves by id");
        NOT_HOSPITAL_BOUND.put("TreatmentSecurityService.isTreatmentCreator",
            "an authorisation predicate (did the caller write this treatment): it returns no row");
    }

    /**
     * Reads that are held to a hospital in a change of their own (#1839), which owns that file. Unlike
     * {@link #NOT_HOSPITAL_BOUND} an entry here may already be fixed: the two changes land in either order.
     * Delete the list once #1839 is on the base branch; nothing else is ever added to it.
     */
    static final Set<String> HELD_IN_ITS_OWN_CHANGE = Set.of(
        "FamilyHistoryServiceImpl.getFamilyHistoriesByConditionCategory",
        "FamilyHistoryServiceImpl.getFamilyHistoriesByPatientId",
        "FamilyHistoryServiceImpl.getGeneticConditions",
        "FamilyHistoryServiceImpl.getScreeningRecommendations");

    private record Method(String visibility, String name, String parameters, String body) { }

    /** A source file: its class name and its text. Two packages may hold a class of the same name. */
    private record Source(String name, String text) { }

    private static List<Source> sources() {
        List<Source> sources = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                sources.add(new Source(file.getFileName().toString().replace(".java", ""),
                    Files.readString(file, StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sources;
    }

    /** Repositories of an entity that carries a hospital and is not under the repository tenant filter. */
    private static Set<String> unfilteredHospitalRepositories(List<Source> sources) {
        Set<String> entities = new HashSet<>();
        for (Source source : sources) {
            if (source.text().contains("@Entity") && HOSPITAL_FIELD.matcher(source.text()).find()
                    && !source.text().matches("(?s).*class " + source.name() + "[^{]*TenantScoped\\b.*")) {
                entities.add(source.name());
            }
        }
        Set<String> repositories = new HashSet<>();
        for (Source source : sources) {
            Matcher declared = REPOSITORY_ENTITY.matcher(source.text());
            while (declared.find()) {
                if (entities.contains(declared.group(2))) {
                    repositories.add(declared.group(1));
                }
            }
        }
        return repositories;
    }

    private static List<Method> methods(String code) {
        List<Method> methods = new ArrayList<>();
        Matcher declared = METHOD.matcher(code);
        while (declared.find()) {
            int end = SourceScan.closingBrace(code, declared.end() - 1);
            if (end > 0) {
                methods.add(new Method(declared.group(1), declared.group(2), declared.group(3),
                    code.substring(declared.end(), end)));
            }
        }
        return methods;
    }

    /** The unbounded reads of one class: "method -> the finder that reads the row". */
    static Map<String, String> unboundedReads(String source, Set<String> repositories) {
        String code = SourceScan.stripComments(source);
        Map<String, String> fields = new HashMap<>();
        Matcher field = REPOSITORY_FIELD.matcher(code);
        while (field.find()) {
            if (repositories.contains(field.group(1))) {
                fields.put(field.group(2), field.group(1));
            }
        }
        List<Method> methods = methods(code);
        Set<String> checks = new HashSet<>();
        for (Method method : methods) {
            if (!"public".equals(method.visibility()) && CHECK.matcher(method.body()).find()) {
                checks.add(method.name());
            }
        }
        Map<String, String> unbounded = new TreeMap<>();
        for (Method method : methods) {
            if (!"public".equals(method.visibility()) || !READ_NAME.matcher(method.name()).matches()
                    || method.parameters().contains("hospitalId") || CHECK.matcher(method.body()).find()
                    || callsOneOf(method.body(), checks)) {
                continue;
            }
            Matcher byId = BY_ID.matcher(method.body());
            while (byId.find()) {
                if (fields.containsKey(byId.group(1))) {
                    unbounded.put(method.name(), byId.group(1) + ".findById");
                }
            }
            if (method.parameters().matches("(?s).*\\bUUID\\s+patientId\\b.*")) {
                Matcher byPatient = BY_PATIENT.matcher(method.body());
                while (byPatient.find()) {
                    // A finder that names the hospital in its own name is bounded by its argument.
                    if (fields.containsKey(byPatient.group(1)) && !byPatient.group(2).contains("Hospital")) {
                        unbounded.put(method.name(), byPatient.group(1) + "." + byPatient.group(2));
                    }
                }
            }
        }
        return unbounded;
    }

    private static boolean callsOneOf(String body, Set<String> names) {
        for (String name : names) {
            if (body.contains(name + "(") || body.contains("::" + name)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void everyReadOfAHospitalsRowIsHeldToAHospital() {
        List<Source> sources = sources();
        Set<String> repositories = unfilteredHospitalRepositories(sources);
        assertThat(repositories).as("the scan still finds the hospital-owned repositories")
            .contains("MaternalHistoryRepository", "PharmacyFillRepository", "ImmunizationRepository",
                "SocialHistoryRepository", "EligibilityCheckRepository", "PatientEducationProgressRepository")
            .hasSizeGreaterThan(100);

        Set<String> found = new TreeSet<>();
        int services = 0;
        for (Source source : sources) {
            if (!source.text().contains("@Service")) {
                continue;
            }
            services++;
            unboundedReads(source.text(), repositories)
                .forEach((method, finder) -> found.add(source.name() + "." + method));
        }
        assertThat(services).as("the scan still finds the services").isGreaterThan(300);
        found.removeAll(HELD_IN_ITS_OWN_CHANGE);
        assertThat(found).as("a read of a hospital's row that names no hospital: hold it to the acting hospital "
            + "(RecordReadScope, TenantOwnership), or list it in NOT_HOSPITAL_BOUND with the reason; an entry of "
            + "that list that no longer applies is removed" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(NOT_HOSPITAL_BOUND.keySet());
    }

    @Test
    void aPlantedUnboundedReadIsFoundAndABoundedOneIsNot() {
        Set<String> repositories = Set.of("ThingRepository");
        String fields = "class S { private final ThingRepository things; private final OtherRepository others; ";
        assertThat(unboundedReads(fields + "public Dto getThing(UUID id) { return map(things.findById(id)); } }",
            repositories)).containsOnlyKeys("getThing");
        assertThat(unboundedReads(fields
            + "public List<Dto> listForPatient(UUID patientId) { return things.findByPatientId(patientId); } }",
            repositories)).containsOnlyKeys("listForPatient");
        // Bounded in the body, through a private method of the class, or by the hospital the caller names.
        assertThat(unboundedReads(fields + "public Dto getThing(UUID id) { Thing t = things.findById(id); "
            + "TenantOwnership.requireOwnedByActingHospital(t.getHospital(), KEY, id); return map(t); } }",
            repositories)).isEmpty();
        assertThat(unboundedReads(fields + "public Dto getThing(UUID id) { return map(visible(things.findById(id))); } "
            + "private Thing visible(Thing t) { if (!recordReadScope.admitsOwn(t.getHospitalId())) { throw gone(); } "
            + "return t; } }", repositories)).isEmpty();
        assertThat(unboundedReads(fields + "public List<Dto> listForPatient(UUID patientId, UUID hospitalId) { "
            + "return things.findByPatientId(patientId); } }", repositories)).isEmpty();
        // Not a read, and not a hospital's row.
        assertThat(unboundedReads(fields + "public Dto updateThing(UUID id) { return map(things.findById(id)); } "
            + "public Dto getOther(UUID id) { return map(others.findById(id)); } }", repositories)).isEmpty();
        // That the patient exists says nothing of the hospital a row belongs to.
        assertThat(unboundedReads(fields + "public List<Dto> listForPatient(UUID patientId) { "
            + "if (!patientRepository.existsById(patientId)) { throw gone(); } "
            + "return things.findByPatientId(patientId); } }", repositories)).containsOnlyKeys("listForPatient");
        // A private method that only maps the row is not a check.
        assertThat(unboundedReads(fields + "public Dto getThing(UUID id) { return map(things.findById(id)); } "
            + "private Dto map(Thing t) { return new Dto(t.getHospital().getName()); } }", repositories))
            .containsOnlyKeys("getThing");
    }
}
