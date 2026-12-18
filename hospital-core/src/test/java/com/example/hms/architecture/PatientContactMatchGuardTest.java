package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.repository.PatientContactMatch;
import com.example.hms.repository.PatientRepository;
import com.example.hms.testsupport.SourceScan;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

/**
 * A hospital of another organisation than the patient's reads the patient's phone numbers and e-mail address
 * masked, so no search may find the record by one of them: a hit would confirm a value its caller is not shown.
 * <ul>
 *   <li>Every repository query that compares a patient's contact with a value carries
 *       {@link PatientContactMatch#OF_OWN_ORGANISATION}, or is named below with the reason its answer never reaches
 *       another organisation's staff as a record found.</li>
 *   <li>Every query put together by hand (Criteria, a JPQL string) that names a contact column of the patient goes
 *       through {@link PatientContactMatch} too.</li>
 *   <li>The lookups that find records across organisations on purpose (the registration form's match, the
 *       duplicate check) are called only from the files named below, each of which keeps another organisation's
 *       record out of what a contact found.</li>
 * </ul>
 * A new search by phone number or e-mail address fails here until it does one of the three.
 */
@DisplayName("No search finds another organisation's record by its phone number or its e-mail address")
class PatientContactMatchGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static final String CONTACT_FIELDS = "(email|phoneNumberPrimary|phoneNumberSecondary|emailBidx"
        + "|phonePrimaryE164Bidx|phonePrimarySub8Bidx|phoneSecondaryE164Bidx|phoneSecondarySub8Bidx)";

    /** A contact column of a patient, through an alias of the patient or through {@code x.patient}. */
    private static final Pattern PATIENT_CONTACT = Pattern.compile(
        "(?<![\\w.])(p|pt|patient)\\." + CONTACT_FIELDS + "\\b|\\.patient\\." + CONTACT_FIELDS + "\\b");

    private static final Pattern ABOUT_PATIENTS = Pattern.compile(
        "(FROM|JOIN) Patient (p|pt|patient)\\b|\\.patient (p|pt|patient)\\b|\\.patient\\.", Pattern.CASE_INSENSITIVE);

    /** Queries that compare a patient's contact without the own-organisation condition, and why. */
    private static final Map<String, String> NOT_A_SEARCH_ANSWER = Map.ofEntries(
        Map.entry("PatientRepository#plainPhoneOnOtherRecord",
            "a yes/no for the patient's own profile: is the number the caller typed for themselves on another record"),
        Map.entry("PatientRepository#indexedPhoneOnOtherRecord", "as plainPhoneOnOtherRecord, through the index"),
        Map.entry("PatientRepository#plainExistsEmailOnOtherPatient",
            "the uniqueness check of an address being written by the record's home organisation or its own patient"),
        Map.entry("PatientRepository#plainFindAllByPhoneSubscriber",
            "the cross-organisation matcher: callers are held to CROSS_ORGANISATION_MATCHER_CALLERS"),
        Map.entry("PatientRepository#indexedFindAllByPhoneSubscriber", "as plainFindAllByPhoneSubscriber"),
        Map.entry("PatientRepository#plainFindAllByPhoneSubscriberAtHospital",
            "the duplicate check's candidates: callers are held to CROSS_ORGANISATION_MATCHER_CALLERS"),
        Map.entry("PatientRepository#indexedFindAllByPhoneSubscriberAtHospital",
            "as plainFindAllByPhoneSubscriberAtHospital"));

    /** Derived finders of {@link PatientRepository} by a contact, and why each is not a search answer. */
    private static final Map<String, String> DERIVED_CONTACT_FINDERS = Map.ofEntries(
        Map.entry("findFirstPlaintextByPhoneNumberPrimary", "exact matcher behind findFirstByPhoneNumberPrimary"),
        Map.entry("findAllPlaintextByPhoneNumberPrimary", "exact matcher behind findAllByPhoneNumberPrimary"),
        Map.entry("findAllByPhonePrimaryE164BidxInOrderByCreatedAtDescIdAsc", "as above, through the index"),
        Map.entry("findAllPlaintextByPhoneNumberSecondary", "exact matcher behind findAllByPhoneNumberSecondary"),
        Map.entry("findAllByPhoneSecondaryE164BidxInOrderByCreatedAtDescIdAsc", "as above, through the index"),
        Map.entry("existsPlaintextByPhoneNumberPrimaryAndIdNot", "a uniqueness yes/no on a number being written"),
        Map.entry("existsByPhonePrimaryE164BidxInAndIdNot", "as above, through the index"),
        Map.entry("existsByEmailBidxInAndIdNot", "a uniqueness yes/no on an address being written"),
        Map.entry("findPlaintextByEmailContainingIgnoreCase", "matcher behind findByEmailContainingIgnoreCase"),
        Map.entry("findAllPlaintextByEmailIgnoreCase", "exact matcher behind findAllByEmailIgnoreCase"),
        Map.entry("findAllByEmailBidxInOrderByCreatedAtDescIdAsc", "as above, through the index"));

    /** The lookups that find records of every organisation by a contact. */
    private static final Pattern CROSS_ORGANISATION_MATCHER = Pattern.compile(
        "\\.(findAllByEmailIgnoreCase|findByEmailContainingIgnoreCase|findAllByPhoneSubscriber"
            + "|findAllByPhoneSubscriberAtHospital|findFirstByPhoneNumberPrimary|findAllByPhoneNumberPrimary"
            + "|findAllByPhoneNumberSecondary)\\(");

    /** Who may call them, and what keeps another organisation's record out of the answer. */
    private static final Map<String, String> CROSS_ORGANISATION_MATCHER_CALLERS = Map.of(
        "service/PatientServiceImpl.java",
            "lookupPatients keeps a contact's hits to the caller's organisation (ofTheCallersOrganisation); the "
                + "registration match proposes another organisation's record only on its full identity",
        "service/ReceptionServiceImpl.java",
            "the duplicate check drops another organisation's record a number alone found, and scores none by it",
        "service/AppointmentServiceImpl.java",
            "a patient booking for themselves: only the caller's own record is kept",
        "service/AuditEventLogServiceImpl.java",
            "names the patient of an audit row being written; answers nobody",
        "service/UserRoleHospitalAssignmentServiceImpl.java",
            "activation by a code sent to the account's own phone; no record is answered",
        "bootstrap/DevSyntheticDataSeeder.java",
            "made-up data for a development database");

    /** Files that name a contact column of the patient in a string and build no search with it, and why. */
    private static final Map<String, String> NAMES_A_COLUMN_WITHOUT_SEARCHING = Map.ofEntries(
        Map.entry("model/Patient.java", "the entity"),
        Map.entry("controller/AuthController.java", "reads a field of a request body, no query"),
        Map.entry("model/User.java", "the account's own index column, of the same name"),
        Map.entry("security/index/UserSearchIndex.java", "the accounts' index, not the patients'"),
        Map.entry("security/index/PatientSearchIndex.java", "writes the index entries"),
        Map.entry("security/rotation/IdentifierIndexRebuildService.java", "rebuilds the index entries"),
        Map.entry("security/rotation/PatientIndexRows.java", "rebuilds the index entries"));
    private static final String OWN_ORGANISATION = flat(PatientContactMatch.OF_OWN_ORGANISATION);

    @Test
    @DisplayName("every repository query comparing a patient's phone or e-mail is kept to the caller's organisation")
    void everyContactComparisonIsKeptToTheOwnOrganisation() throws Exception {
        List<String> open = new ArrayList<>();
        Set<String> exempted = new TreeSet<>();
        int guarded = 0;
        for (Class<?> repository : repositories()) {
            for (Method method : repository.getDeclaredMethods()) {
                Query query = method.getAnnotation(Query.class);
                if (query == null) {
                    continue;
                }
                String key = repository.getSimpleName() + "#" + method.getName();
                for (String jpql : List.of(query.value(), query.countQuery())) {
                    String text = flat(jpql);
                    if (!comparesAPatientContact(text)) {
                        continue;
                    }
                    if (NOT_A_SEARCH_ANSWER.containsKey(key)) {
                        exempted.add(key);
                    } else if (text.contains(OWN_ORGANISATION)) {
                        guarded++;
                    } else {
                        open.add(key);
                    }
                }
            }
        }
        assertThat(open).as("a query that matches a patient's phone number or e-mail address for every organisation: "
            + "put PatientContactMatch.OF_OWN_ORGANISATION next to the comparison").isEmpty();
        assertThat(guarded).as("contact comparisons kept to the own organisation").isGreaterThanOrEqualTo(16);
        assertThat(exempted).as("an exemption for a query that no longer compares a contact: remove it")
            .containsExactlyInAnyOrderElementsOf(NOT_A_SEARCH_ANSWER.keySet());
    }

    @Test
    @DisplayName("every derived finder of a patient by phone or e-mail is named with its reason")
    void everyDerivedContactFinderIsNamed() {
        Set<String> found = new TreeSet<>();
        for (Method method : PatientRepository.class.getDeclaredMethods()) {
            boolean derived = method.getAnnotation(Query.class) == null && !method.isDefault()
                && !java.lang.reflect.Modifier.isStatic(method.getModifiers());
            if (derived && method.getName().matches(".*(Email|Phone).*")) {
                found.add(method.getName());
            }
        }
        assertThat(found).as("a derived finder by a patient's phone number or e-mail address finds every "
                + "organisation's records: write a @Query with PatientContactMatch.OF_OWN_ORGANISATION, or name it in "
                + "DERIVED_CONTACT_FINDERS and hold its callers to CROSS_ORGANISATION_MATCHER_CALLERS")
            .containsExactlyInAnyOrderElementsOf(DERIVED_CONTACT_FINDERS.keySet());
    }

    @Test
    @DisplayName("the hand-built searches go through PatientContactMatch: the indexed candidates and the Criteria "
        + "predicates")
    void handBuiltQueriesAreKeptToTheOwnOrganisation() throws IOException {
        List<String> open = new ArrayList<>();
        Set<String> scanned = new TreeSet<>();
        // An index column of the patient, a Criteria path to a contact, or a contact of a patient alias in a string.
        Pattern named = Pattern.compile("\\b(emailBidx|phonePrimaryE164Bidx|phonePrimarySub8Bidx"
            + "|phoneSecondaryE164Bidx|phoneSecondarySub8Bidx)\\b"
            + "|get\\(\"(email|phoneNumberPrimary|phoneNumberSecondary)\"\\)"
            + "|\"[^\"\\n]*(?<![\\w.])(p|pt)\\." + CONTACT_FIELDS + "\\b[^\"\\n]*\"");
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (relative.startsWith("repository/") && !relative.endsWith("Impl.java")
                    && !relative.endsWith("PatientIndexSearch.java")) {
                    // The @Query annotations: read above, as the persistence layer reads them.
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file));
                if (!source.contains("Patient") || !named.matcher(source).find()) {
                    continue;
                }
                scanned.add(relative);
                if (NAMES_A_COLUMN_WITHOUT_SEARCHING.containsKey(relative)) {
                    continue;
                }
                if (!source.contains("PatientContactMatch.")) {
                    open.add(relative);
                }
            }
        }
        assertThat(scanned).as("an exemption for a file that no longer names a contact column: remove it")
            .containsAll(NAMES_A_COLUMN_WITHOUT_SEARCHING.keySet());
        assertThat(open).as("a file that names a patient's contact column in a query it builds itself: keep the match "
            + "to the caller's organisation with PatientContactMatch (ofOwnOrganisation for Criteria, "
            + "OF_OWN_ORGANISATION_NAMED for a JPQL string)").isEmpty();

        String candidates = SourceScan.stripComments(Files.readString(
            MAIN.resolve("repository/PatientIndexCandidatesImpl.java")));
        assertThat(candidates).contains("lookup.phones() != null || lookup.emails() != null",
            "PatientContactMatch.OF_OWN_ORGANISATION_NAMED");
        String predicates = SourceScan.stripComments(Files.readString(
            MAIN.resolve("specification/PatientIdentifierPredicates.java")));
        assertThat(Pattern.compile("PatientContactMatch\\.ofOwnOrganisation\\(").matcher(predicates).results().count())
            .as("the e-mail, the phone and the account e-mail predicate each ask it").isGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("the matchers that cross organisations on purpose are called only where the answer is kept apart")
    void crossOrganisationMatchersHaveNamedCallers() throws IOException {
        Set<String> callers = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (relative.startsWith("repository/")) {
                    continue;
                }
                if (CROSS_ORGANISATION_MATCHER.matcher(SourceScan.stripComments(Files.readString(file))).find()) {
                    callers.add(relative);
                }
            }
        }
        assertThat(callers).as("a new caller of a lookup that finds every organisation's records by a contact: keep "
                + "another organisation's record out of its answer, then name the file here with how")
            .containsExactlyInAnyOrderElementsOf(CROSS_ORGANISATION_MATCHER_CALLERS.keySet());

        String patientService = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/PatientServiceImpl.java")));
        assertThat(patientService).contains("scopedResults = ofTheCallersOrganisation(scopedResults, scopeHospitalId)",
            "otherOrganisationsOnlyOnTheirIdentity(");
        String reception = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/ReceptionServiceImpl.java")));
        assertThat(reception).contains("foreign.contains(id) && foundByPhoneOnly.contains(id)");
    }

    /** The query compares a contact of a patient with something: named after its first WHERE. */
    private static boolean comparesAPatientContact(String flatJpql) {
        int where = flatJpql.toUpperCase(java.util.Locale.ROOT).indexOf(" WHERE ");
        if (where < 0 || !ABOUT_PATIENTS.matcher(flatJpql).find()) {
            return false;
        }
        // The own-organisation condition names no contact; what is left after it is what the query compares.
        String conditions = flatJpql.substring(where).replace(OWN_ORGANISATION, "");
        return PATIENT_CONTACT.matcher(conditions).find();
    }

    private static List<Class<?>> repositories() throws Exception {
        List<Class<?>> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("repository"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = MAIN.relativize(file).toString().replace('\\', '/').replace(".java", "");
                out.add(Class.forName("com.example.hms." + name.replace('/', '.')));
            }
        }
        return out;
    }

    private static String flat(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }
}
