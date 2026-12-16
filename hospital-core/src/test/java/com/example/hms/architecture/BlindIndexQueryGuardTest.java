package com.example.hms.architecture;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.testsupport.SourceScan;
import jakarta.persistence.Entity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A patient's name, phone numbers and e-mail address are looked up through their blind indexes and the
 * name search tokens ({@code BlindIndex}, {@code PatientSearchIndex}), never by comparing the columns:
 * once the columns are stored encrypted, {@code =}, {@code LIKE}, {@code LOWER()}, a concatenation and
 * {@code ORDER BY} on them mean nothing.
 *
 * <p>This guard reads every repository query (JPQL, native and derived), every Criteria path and
 * {@code Sort} in the main sources, and every statement that writes the patients table, and fails on:
 * <ul>
 *   <li>a query that compares, folds, joins or orders by one of those columns, outside the two lists
 *       below;</li>
 *   <li>a column comparison kept for a deployment with no index key, in {@code PatientRepository}
 *       ({@link #PLAIN_FALLBACKS}), in a repository that finds its rows by their patient
 *       ({@link #CROSS_ENTITY_PLAIN_FALLBACKS}) or in a Criteria search ({@link #PLAIN_CRITERIA}), that is
 *       reachable from anywhere but the {@code default} method (or the branch) that chooses between it
 *       and the index;</li>
 *   <li>a bulk update of one of those columns, which would change the value without its index entry
 *       and its tokens (they are written by the entity listeners only).</li>
 * </ul>
 * Every list is exact: a new comparison fails, and so does an entry that no longer matches anything,
 * so the lists can only shrink.
 */
class BlindIndexQueryGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path MIGRATIONS = Paths.get("src/main/resources/db/migration");

    /**
     * The patient attributes stored through {@code EncryptedIdentifierConverter}, and their columns: the
     * name, phone and e-mail attributes (indexed) and the place attributes (encrypted, never looked up).
     * Exactly the attributes {@code Patient} maps through that converter
     * ({@link #theScanCoversEveryEncryptedPatientAttribute}).
     */
    private static final Map<String, String> IDENTIFIERS = Map.of(
        "firstName", "first_name",
        "middleName", "middle_name",
        "lastName", "last_name",
        "email", "email",
        "phoneNumberPrimary", "phone_number_primary",
        "phoneNumberSecondary", "phone_number_secondary",
        "city", "city",
        "state", "state",
        "zipCode", "zip_code");

    private static final String ATTRIBUTE = "(" + String.join("|", IDENTIFIERS.keySet()) + ")";
    private static final String COLUMN = "(" + String.join("|", IDENTIFIERS.values()) + ")";

    /** The same attributes as a derived query names them; {@code EmailBidx} is the index, not the value. */
    private static final String DERIVED_ATTRIBUTE =
        "(FirstName|MiddleName|LastName|Email(?!Bidx)|PhoneNumberPrimary|PhoneNumberSecondary|City|State|ZipCode)";

    /**
     * The column comparisons {@code PatientRepository} keeps for a deployment with no index key. Each is
     * the query its {@code default} twin ran before the indexes existed. They go when the columns are
     * encrypted everywhere and the comparison has nothing left to read.
     */
    private static final Set<String> PLAIN_FALLBACKS = Set.of(
        "plainSearchPatientsExtended",
        "findFirstPlaintextByPhoneNumberPrimary",
        "findAllPlaintextByPhoneNumberPrimary",
        "findAllPlaintextByPhoneNumberSecondary",
        "plainPhoneOnOtherRecord",
        "existsPlaintextByPhoneNumberPrimaryAndIdNot",
        "plainExistsEmailOnOtherPatient",
        "plainFindByFirstNameContainingOrLastNameContaining",
        "findPlaintextByEmailContainingIgnoreCase",
        "findAllPlaintextByEmailIgnoreCase",
        "plainFindAllByPhoneSubscriber",
        "plainFindAllByPhoneSubscriberAtHospital",
        "plainFindActiveFamilyBornAtHospital",
        "plainFindByUsernameOrEmail");

    /**
     * The column comparisons the appointment, invoice and prescription repositories keep for a deployment
     * with no index key, by repository. Each is the query its {@code default} twin (the same name
     * without « plain ») ran before it read the patient through the indexes, and is called by that twin
     * alone, when {@code PatientIndexReads.on()} says no. They go with {@link #PLAIN_FALLBACKS}.
     */
    private static final Map<String, Set<String>> CROSS_ENTITY_PLAIN_FALLBACKS = Map.of(
        "AppointmentRepository", Set.of(
            "plainFindByPatientEmail",
            "plainFindByPatientEmailAndHospitalId",
            "plainFindByPatientPhoneNumber",
            "plainFindByPatientPhoneNumberAndHospitalId"),
        "BillingInvoiceRepository", Set.of(
            "plainFindAllWithFilters",
            "plainFindByPatientEmail"),
        "PatientHospitalRegistrationRepository", Set.of(
            "plainFindActiveByHospitalIdAndIdentifier"),
        "PrescriptionRepository", Set.of(
            "plainSearchAtHospital",
            "plainSearchAtHospitalInStatuses",
            "plainSearchEveryHospital",
            "plainSearchEveryHospitalInStatuses",
            "plainSearchWorkQueue",
            "plainSearchWorkQueueClaimedBy",
            "plainSearchWorkQueueUnclaimed"));

    /**
     * Criteria paths and sorts on one of those attribute names, by file and count. The names are shared
     * with the staff account ({@code User}), which the scan cannot tell apart, so the count covers
     * both: the account arms move with the account identifiers. The patient arms are in
     * {@link #PLAIN_CRITERIA}.
     */
    private static final Map<String, Integer> PENDING_CRITERIA = pendingCriteria();

    /**
     * The Criteria paths on a patient's name, e-mail address and phone numbers kept for a deployment
     * with no index key, by file and count: each in a branch taken only when
     * {@code PatientIndexReads.on()} says no.
     */
    private static final Map<String, Integer> PLAIN_CRITERIA = Map.of(
        // 2026-12-16 Lows: the plain name arm reads the middle name too (a full name with it, as
        // PatientRepository.NAME_MATCH_ESCAPED does): first, middle and last name, e-mail, two phones.
        "specification/PatientIdentifierPredicates.java", 6);

    /** The only classes that write a patient's index columns with SQL, and why. */
    private static final Map<String, String> INDEX_WRITERS = Map.of(
        "security/index/PatientSearchTokenWriter.java",
            "the entity listener's commit-time rewrite of the name entries, from the committed row",
        "security/rotation/IdentifierIndexRebuildService.java",
            "the rebuild run, compare-and-swap on the values the entries were made from");

    private static Map<String, Integer> pendingCriteria() {
        Map<String, Integer> pending = new TreeMap<>();
        // The account's name and e-mail address, for the rows its index has not reached: every account
        // search goes through this one class, which finds an indexed row through its entries and tokens.
        pending.put("specification/UserIdentifierPredicates.java", 3);
        // The department's own phone number (not an account's), and the hospital's city and state in the
        // department filters (the names are shared with the patient's encrypted place attributes).
        pending.put("service/DepartmentServiceImpl.java", 5);
        // The chat picker's sort by name while names are stored readable; in Java once they are encrypted.
        pending.put("service/UserServiceImpl.java", 1);
        return pending;
    }

    // ── PatientRepository ─────────────────────────────────────────────────

    @Test
    @DisplayName("PatientRepository compares an identifier column only in its listed plain fallbacks")
    void patientRepositoryComparesIdentifierColumnsOnlyInItsPlainFallbacks() {
        Set<String> comparing = new TreeSet<>();
        for (Method method : PatientRepository.class.getDeclaredMethods()) {
            if (comparesAPatientIdentifier(PatientRepository.class, method)) {
                comparing.add(method.getName());
            }
        }
        assertThat(comparing)
            .as("PatientRepository queries that compare, fold, join or order by a name, phone or e-mail column."
                + " A new lookup reads the …Bidx columns or the tokens (see the class comment of"
                + " PatientRepository); a fallback that is gone is removed from PLAIN_FALLBACKS")
            .containsExactlyInAnyOrderElementsOf(PLAIN_FALLBACKS);
    }

    @Test
    @DisplayName("a plain fallback is reachable only through the default method that chooses the index first")
    void plainFallbacksAreCalledOnlyFromTheSwitchingDefaults() throws IOException {
        // Each fallback, with the repository files that may name it: the one that declares it.
        Map<String, Set<String>> declaredIn = new TreeMap<>();
        for (String fallback : PLAIN_FALLBACKS) {
            declaredIn.computeIfAbsent(fallback, name -> new TreeSet<>()).add("PatientRepository.java");
        }
        CROSS_ENTITY_PLAIN_FALLBACKS.forEach((repository, fallbacks) -> {
            for (String fallback : fallbacks) {
                declaredIn.computeIfAbsent(fallback, name -> new TreeSet<>()).add(repository + ".java");
            }
        });
        int calls = 0;
        for (Path file : javaFiles(MAIN)) {
            String source = SourceScan.stripComments(read(file));
            String fileName = file.getFileName().toString();
            for (Map.Entry<String, Set<String>> entry : declaredIn.entrySet()) {
                String fallback = entry.getKey();
                boolean repository = entry.getValue().contains(fileName);
                Matcher call = Pattern.compile("(?<![\\w.])" + fallback + "\\(|\\." + fallback + "\\(|::" + fallback
                    + "\\b").matcher(source);
                while (call.find()) {
                    assertThat(repository)
                        .as(MAIN.relativize(file) + " calls " + fallback + ", a column comparison kept for a"
                            + " deployment with no index key: call the method without « plain » instead")
                        .isTrue();
                    if (isDeclaration(source, call.start(), fallback)) {
                        continue;
                    }
                    calls++;
                    String body = AppointmentSlotRulesGuardTest.enclosingMethod(source, call.start());
                    assertThat(body)
                        .as(fileName + " calls " + fallback + " without asking PatientIndexReads.on() first")
                        .contains("if (PatientIndexReads.on()) {");
                    assertThat(body.indexOf("PatientIndexReads.on()"))
                        .as(fallback + " is the answer only when the indexes are not read")
                        .isLessThan(body.indexOf(fallback + "("));
                }
            }
        }
        assertThat(calls).as("calls of a plain fallback read: one per fallback at least")
            .isGreaterThanOrEqualTo(declaredIn.size());
    }

    /** Whether the text at {@code at} is the method's own declaration rather than a call of it. */
    private static boolean isDeclaration(String source, int at, String name) {
        int nameAt = source.indexOf(name, at);
        int before = nameAt - 1;
        while (before >= 0 && Character.isWhitespace(source.charAt(before))) {
            before--;
        }
        // A declaration follows its return type (a word or a closing generic); a call follows
        // « return », an operator, a dot or an opening parenthesis.
        char c = before < 0 ? ' ' : source.charAt(before);
        if (c != '>' && !Character.isJavaIdentifierPart(c)) {
            return false;
        }
        int wordStart = before;
        while (wordStart >= 0 && Character.isJavaIdentifierPart(source.charAt(wordStart))) {
            wordStart--;
        }
        return c == '>' || !"return".equals(source.substring(wordStart + 1, before + 1));
    }

    // ── Every other repository ────────────────────────────────────────────

    @Test
    @DisplayName("no other repository query compares an encrypted patient attribute, outside the plain fallbacks")
    void noOtherRepositoryQueryComparesAPatientIdentifier() throws Exception {
        Map<String, String> found = new TreeMap<>();
        int repositories = 0;
        for (Class<?> repository : repositories()) {
            repositories++;
            if (repository == PatientRepository.class) {
                continue;
            }
            for (Method method : repository.getDeclaredMethods()) {
                if (comparesAPatientIdentifier(repository, method)) {
                    found.put(repository.getSimpleName() + "#" + method.getName(), "");
                }
            }
        }
        Set<String> listed = new TreeSet<>();
        CROSS_ENTITY_PLAIN_FALLBACKS.forEach((repository, fallbacks) ->
            fallbacks.forEach(fallback -> listed.add(repository + "#" + fallback)));
        assertThat(repositories).as("repositories read").isGreaterThan(150);
        assertThat(found.keySet())
            .as("repository queries that compare, fold, join or order by a patient's name, phone number or"
                + " e-mail address through an association. Match the patient through the …Bidx columns"
                + " or the name search tokens (PatientSearchTerms), or look the patient up through"
                + " PatientRepository and filter by patient id; read a name to display as attributes and"
                + " join it in Java. A fallback that is gone is removed from CROSS_ENTITY_PLAIN_FALLBACKS")
            .containsExactlyInAnyOrderElementsOf(listed);
    }

    // ── Criteria and Sort ─────────────────────────────────────────────────

    private static final Pattern SORT = Pattern.compile(
        "(?:Sort|JpaSort|Order)\\s*\\.\\s*(?:by|asc|desc|unsafe)\\s*\\([^;]*?\"(?:\\w+\\.)*" + ATTRIBUTE + "\"");

    private static final Pattern NAMED_ATTRIBUTE = Pattern.compile(
        "static\\s+final\\s+String\\s+(\\w+)\\s*=\\s*\"" + ATTRIBUTE + "\"\\s*;");

    /**
     * How many times a source names one of the attributes in a Criteria path ({@code .get("lastName")},
     * or {@code .get(LAST_NAME)} through a constant of the file; only where the file uses the Criteria
     * API, since a map has a {@code get} too) or in a sort.
     */
    static int criteriaPathsAndSorts(String source) {
        int count = 0;
        Matcher sort = SORT.matcher(source);
        while (sort.find()) {
            count++;
        }
        if (!source.contains("jakarta.persistence.criteria")) {
            return count;
        }
        StringBuilder names = new StringBuilder("\"" + ATTRIBUTE + "\"");
        Matcher constant = NAMED_ATTRIBUTE.matcher(source);
        while (constant.find()) {
            names.append('|').append(Pattern.quote(constant.group(1)));
        }
        Matcher path = Pattern.compile("\\.get\\(\\s*(?:" + names + ")\\s*\\)").matcher(source);
        while (path.find()) {
            count++;
        }
        return count;
    }

    @Test
    @DisplayName("no Criteria path or Sort is added on a name, phone or e-mail attribute")
    void noCriteriaPathOrSortOnAnIdentifierOutsideThePendingList() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        for (Path file : javaFiles(MAIN)) {
            int count = criteriaPathsAndSorts(SourceScan.stripComments(read(file)));
            if (count > 0) {
                found.put(MAIN.relativize(file).toString().replace('\\', '/'), count);
            }
        }
        assertThat(found)
            .as("Criteria paths (.get(\"lastName\")) and sorts (Sort.by(\"lastName\")) on a name, phone or e-mail"
                + " attribute, per file. An encrypted column cannot be compared or ordered by the database:"
                + " find the rows through the blind indexes and order them in Java. A file fixed is removed"
                + " from PENDING_CRITERIA, or its count lowered")
            .containsExactlyInAnyOrderEntriesOf(listedCriteria());
    }

    private static Map<String, Integer> listedCriteria() {
        Map<String, Integer> listed = new TreeMap<>(PENDING_CRITERIA);
        listed.putAll(PLAIN_CRITERIA);
        return listed;
    }

    private static final Pattern PLAIN_PATH = Pattern.compile("\\.get\\(\\s*\"" + ATTRIBUTE + "\"\\s*\\)");

    @Test
    @DisplayName("a plain Criteria path is in a method that asks PatientIndexReads.on() first")
    void plainCriteriaPathsAreReachedOnlyWhenTheIndexesAreNotRead() {
        for (String file : PLAIN_CRITERIA.keySet()) {
            String source = SourceScan.stripComments(read(MAIN.resolve(file)));
            Matcher path = PLAIN_PATH.matcher(source);
            int paths = 0;
            while (path.find()) {
                paths++;
                String body = AppointmentSlotRulesGuardTest.enclosingMethod(source, path.start());
                assertThat(body)
                    .as(file + " compares " + path.group(1) + " without asking PatientIndexReads.on() first")
                    .contains("if (PatientIndexReads.on()) {");
                // The index branch returns: what follows it is reached only when the indexes are not read.
                String indexBranch = body.substring(body.indexOf("if (PatientIndexReads.on()) {"),
                    body.indexOf(path.group()));
                assertThat(indexBranch)
                    .as(file + ": the branch that reads the indexes names " + path.group(1) + " or does not return")
                    .contains("return ");
            }
            assertThat(paths).as("plain Criteria paths read in " + file).isEqualTo(PLAIN_CRITERIA.get(file));
        }
    }

    // ── Statements built in Java (EntityManager, JdbcTemplate) ─────────────

    /**
     * Files whose statements, built in Java, read an encrypted patient column after {@code FROM} on
     * purpose, with the reason. Exact: an entry that no longer matches fails, so the list only shrinks.
     */
    private static final Map<String, String> JAVA_STATEMENT_READERS = Map.of();

    private static final Pattern TEXT_BLOCK = Pattern.compile("(?s)\"\"\"(.*?)\"\"\"");
    private static final Pattern STRING_LITERAL = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"");

    /** The SELECT statements a source spells in its literals, concatenations joined. */
    static List<String> selectStatements(String source) {
        List<String> statements = new ArrayList<>();
        String joined = source.replaceAll("\"\\s*\\+\\s*\"", "");
        Matcher block = TEXT_BLOCK.matcher(joined);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (block.find()) {
            statements.add(flat(block.group(1)));
            rest.append(joined, last, block.start());
            last = block.end();
        }
        rest.append(joined.substring(last));
        Matcher literal = STRING_LITERAL.matcher(rest);
        while (literal.find()) {
            statements.add(flat(literal.group(1)));
        }
        return statements.stream()
            .filter(statement -> Pattern.compile("(?i)\\bSELECT\\b.*\\bFROM\\b").matcher(statement).find())
            .toList();
    }

    @Test
    @DisplayName("no statement built in Java compares, folds or orders an encrypted patient column")
    void noJavaBuiltStatementComparesAnEncryptedPatientAttribute() throws IOException {
        Map<String, String> found = new TreeMap<>();
        Set<String> names = patientAssociationNames();
        for (Path file : javaFiles(MAIN)) {
            String key = MAIN.relativize(file).toString().replace('\\', '/');
            if (key.startsWith("repository/") && read(file).contains("org.springframework.data.jpa.repository.Query")) {
                continue; // the repository queries are read through their annotations, above
            }
            for (String statement : selectStatements(SourceScan.stripComments(read(file)))) {
                if (comparesInJpql(statement, names) || comparesInSql(statement)) {
                    found.put(key, "");
                }
            }
        }
        assertThat(found.keySet())
            .as("statements built in Java (createQuery, JdbcTemplate) that compare, fold, join or order by an"
                + " encrypted patient column. Match through the …Bidx columns or the name search tokens and"
                + " order in Java")
            .containsExactlyInAnyOrderElementsOf(JAVA_STATEMENT_READERS.keySet());
    }

    // ── Writes that would bypass the dual write ───────────────────────────

    private static final Pattern JPQL_BULK_UPDATE = Pattern.compile(
        "(?is)\\bUPDATE\\s+Patient\\s+(?:AS\\s+)?(\\w+)\\s+SET\\b(.*?)(?:\\bWHERE\\b|$)");

    private static final Pattern SQL_UPDATE = Pattern.compile(
        "(?is)\\bUPDATE\\s+(?:ONLY\\s+)?(?:clinical\\.)?patients\\b(?:\\s+(?:AS\\s+)?\\w+)?\\s+SET\\b(.*?)(?:\\bWHERE\\b|\\bFROM\\b|;|$)");

    private static final Pattern VALUE_COLUMN_ASSIGNED = Pattern.compile("(?i)(?<![\\w.])(?:\\w+\\.)?" + COLUMN + "\\s*=");
    private static final Pattern INDEX_COLUMN_ASSIGNED =
        Pattern.compile("(?i)\\b(\\w+_bidx|search_index_key_id)\\s*=");

    @Test
    @DisplayName("no repository statement updates a patient's name, phone or e-mail in bulk")
    void noRepositoryBulkUpdateOfAPatientIdentifier() throws Exception {
        List<String> offenders = new ArrayList<>();
        for (Class<?> repository : repositories()) {
            for (Method method : repository.getDeclaredMethods()) {
                Query query = method.getAnnotation(Query.class);
                if (query == null) {
                    continue;
                }
                String statement = flat(query.value());
                if (writesAnIdentifier(statement, true)) {
                    offenders.add(repository.getSimpleName() + "#" + method.getName());
                }
            }
        }
        assertThat(offenders)
            .as("a bulk UPDATE of a patient's name, phone number or e-mail address (or of an index column)"
                + " changes the value without its blind-index entry and its search tokens. Load the"
                + " patient and set the value: the entity listeners index it in the same transaction")
            .isEmpty();
    }

    @Test
    @DisplayName("no SQL in the main sources updates a patient's identifier columns; only the two index writers write an index column")
    void noSqlUpdateOfAPatientIdentifierInTheMainSources() throws IOException {
        List<String> offenders = new ArrayList<>();
        Set<String> indexWriters = new TreeSet<>();
        for (Path file : javaFiles(MAIN)) {
            String key = MAIN.relativize(file).toString().replace('\\', '/');
            String statements = joinedLiterals(SourceScan.stripComments(read(file)));
            Matcher update = SQL_UPDATE.matcher(statements);
            while (update.find()) {
                String assignments = update.group(1);
                if (VALUE_COLUMN_ASSIGNED.matcher(assignments).find()) {
                    offenders.add(key);
                }
                if (INDEX_COLUMN_ASSIGNED.matcher(assignments).find()) {
                    indexWriters.add(key);
                }
            }
            if (Pattern.compile("CriteriaUpdate<\\s*Patient\\s*>").matcher(statements).find()) {
                offenders.add(key + " (CriteriaUpdate<Patient>)");
            }
            Matcher jpql = JPQL_BULK_UPDATE.matcher(statements);
            while (jpql.find()) {
                if (Pattern.compile("(?i)\\b(?:" + jpql.group(1) + "\\.)?(" + ATTRIBUTE + "|\\w+Bidx|searchIndexKeyId)\\s*=")
                        .matcher(jpql.group(2)).find()) {
                    offenders.add(key + " (JPQL)");
                }
            }
        }
        assertThat(offenders)
            .as("SQL that updates a patient's name, phone number or e-mail address outside the entity:"
                + " the value would change without its blind-index entry and its search tokens")
            .isEmpty();
        assertThat(indexWriters)
            .as("classes that write a patient's index columns with SQL")
            .containsExactlyInAnyOrderElementsOf(INDEX_WRITERS.keySet());
    }

    /** The first migration written after the indexes exist: an earlier one ran before there was an index. */
    private static final int FIRST_MIGRATION_AFTER_THE_INDEXES = 531;

    @Test
    @DisplayName("no migration after the indexes updates a patient's name, phone or e-mail: SQL cannot make an index entry")
    void noLaterMigrationUpdatesAPatientIdentifier() throws IOException {
        List<String> offenders = new ArrayList<>();
        int read = 0;
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(f -> f.getFileName().toString().matches("V\\d+__.*\\.sql")).toList()) {
                String name = file.getFileName().toString();
                int version = Integer.parseInt(name.substring(1, name.indexOf("__")));
                read++;
                if (version < FIRST_MIGRATION_AFTER_THE_INDEXES) {
                    continue;
                }
                String sql = read(file).replaceAll("(?m)--.*$", " ").replaceAll("\\s+", " ");
                Matcher update = SQL_UPDATE.matcher(sql);
                while (update.find()) {
                    if (VALUE_COLUMN_ASSIGNED.matcher(update.group(1)).find()) {
                        offenders.add(name);
                    }
                }
            }
        }
        assertThat(read).as("migrations read").isGreaterThan(300);
        assertThat(offenders)
            .as("a migration that updates a patient's name, phone number or e-mail address: the database"
                + " does not hold the index key, so the row would keep the entry of its old value. Change"
                + " the rows from Java, through the entity")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan sees a comparison, a fold, an order and a bulk update, and lets a projection through")
    void theScanRecognisesWhatItLooksFor() {
        Set<String> names = patientAssociationNames();
        assertThat(names).contains("patient");
        assertThat(comparesInJpql("SELECT a FROM Appointment a WHERE a.patient.lastName = :n", names)).isTrue();
        assertThat(comparesInJpql("SELECT a FROM Appointment a JOIN a.patient p WHERE LOWER(p.email) LIKE :e", names))
            .isTrue();
        assertThat(comparesInJpql("SELECT p FROM Patient p ORDER BY p.lastName", names)).isTrue();
        assertThat(comparesInJpql("SELECT CONCAT(p.firstName, ' ', p.lastName) FROM Patient p", names)).isTrue();
        assertThat(comparesInJpql("SELECT p.firstName, p.lastName FROM Patient p WHERE p.id = :id", names)).isFalse();
        assertThat(comparesInJpql("SELECT p FROM Patient p WHERE p.emailBidx IN :entries", names)).isFalse();
        assertThat(comparesInJpql("SELECT u FROM User u WHERE u.email = :e", names)).isFalse();
        assertThat(comparesInJpql("SELECT p FROM Patient p WHERE LOWER(p.city) LIKE :c", names)).isTrue();
        assertThat(comparesInJpql("SELECT new x.Row(CONCAT(TRIM(p.firstName), ' ', p.lastName)) FROM Patient p",
            names)).isTrue();
        assertThat(comparesInJpql("SELECT new x.Row(p.id, p.firstName, p.lastName) FROM Patient p", names)).isFalse();
        assertThat(comparesInSql("SELECT * FROM clinical.patients p WHERE lower(p.email) = ?")).isTrue();
        assertThat(comparesInSql("SELECT p.first_name FROM clinical.patients p WHERE p.id = ?")).isFalse();
        assertThat(writesAnIdentifier("UPDATE Patient p SET p.lastName = :n WHERE p.id = :id", true)).isTrue();
        assertThat(writesAnIdentifier("UPDATE clinical.patients SET email = lower(email)", true)).isTrue();
        assertThat(writesAnIdentifier("UPDATE Patient p SET p.active = false WHERE p.id = :id", true)).isFalse();
        assertThat(Pattern.compile(DERIVED_ATTRIBUTE).matcher("EmailBidxIn").find()).isFalse();
        assertThat(Pattern.compile(DERIVED_ATTRIBUTE).matcher("EmailIgnoreCase").find()).isTrue();
        String criteria = "import jakarta.persistence.criteria.Root; ";
        assertThat(selectStatements("String q = \"SELECT p FROM Patient p \" + \"WHERE LOWER(p.email) = :e\";"))
            .containsExactly("SELECT p FROM Patient p WHERE LOWER(p.email) = :e");
        assertThat(selectStatements("String q = \"\"\"\n SELECT id FROM clinical.patients\n ORDER BY last_name\"\"\";"))
            .singleElement().satisfies(statement -> assertThat(comparesInSql(statement)).isTrue());
        assertThat(selectStatements("log.info(\"selected from\")")).isEmpty();
        assertThat(criteriaPathsAndSorts(criteria + "root.get(\"lastName\")")).isEqualTo(1);
        assertThat(criteriaPathsAndSorts(criteria + "static final String EMAIL = \"email\"; x.get(EMAIL); y.get(EMAIL)"))
            .isEqualTo(2);
        assertThat(criteriaPathsAndSorts("Sort.by(Sort.Order.asc(\"patient.lastName\"))")).isEqualTo(1);
        assertThat(criteriaPathsAndSorts(criteria + "root.get(\"createdAt\")")).isZero();
        assertThat(criteriaPathsAndSorts("body.get(\"email\")")).as("a map, not a Criteria path").isZero();
    }

    @Test
    @DisplayName("the scan covers every patient attribute stored through the identifier converter")
    void theScanCoversEveryEncryptedPatientAttribute() {
        Map<String, String> encrypted = new TreeMap<>();
        for (Field field : Patient.class.getDeclaredFields()) {
            jakarta.persistence.Convert convert = field.getAnnotation(jakarta.persistence.Convert.class);
            if (convert != null && EncryptedIdentifierConverter.class.isAssignableFrom(convert.converter())) {
                jakarta.persistence.Column column = field.getAnnotation(jakarta.persistence.Column.class);
                encrypted.put(field.getName(), column == null || column.name().isEmpty() ? field.getName() : column.name());
            }
        }
        assertThat(encrypted)
            .as("Patient attributes stored through EncryptedIdentifierConverter: a new one is added to IDENTIFIERS"
                + " (and DERIVED_ATTRIBUTE), so no query compares it")
            .containsExactlyInAnyOrderEntriesOf(IDENTIFIERS);
    }

    // ── The scan ──────────────────────────────────────────────────────────

    /** Whether a repository method compares, folds, joins or orders by a patient identifier. */
    private static boolean comparesAPatientIdentifier(Class<?> repository, Method method) {
        if (method.isDefault() || method.isSynthetic() || Modifier.isStatic(method.getModifiers())) {
            return false;
        }
        Query query = method.getAnnotation(Query.class);
        if (query == null) {
            return derivedNameComparesAPatientIdentifier(repository, method.getName());
        }
        String statement = flat(query.value() + " " + query.countQuery());
        return query.nativeQuery() ? comparesInSql(statement) : comparesInJpql(statement, patientAssociationNames());
    }

    private static boolean derivedNameComparesAPatientIdentifier(Class<?> repository, String name) {
        int by = name.indexOf("By");
        if (by < 0) {
            return false;
        }
        String predicate = name.substring(by + 2);
        if (domainType(repository) == Patient.class) {
            return Pattern.compile("(?<![a-z])" + DERIVED_ATTRIBUTE).matcher(predicate).find();
        }
        for (String association : patientAssociationNames()) {
            String capitalised = association.substring(0, 1).toUpperCase(Locale.ROOT) + association.substring(1);
            if (Pattern.compile(capitalised + "_?" + DERIVED_ATTRIBUTE).matcher(predicate).find()) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> NOT_AN_ALIAS = Set.of("where", "join", "left", "right", "inner", "on", "order",
        "group", "fetch", "and", "or", "set");

    /** The name functions a comparison folds or joins a value with: a use inside one counts anywhere. */
    private static final String FOLDING = "(?:LOWER|UPPER|CONCAT|TRANSLATE|REPLACE|SUBSTRING|TRIM|LENGTH|COALESCE)";

    static boolean comparesInJpql(String statement, Set<String> associations) {
        Set<String> paths = new LinkedHashSet<>();
        String association = "(?:" + String.join("|", associations) + ")";
        Matcher declared = Pattern.compile("(?i)\\b(?:FROM|JOIN|,)\\s+Patient\\s+(?:AS\\s+)?(\\w+)").matcher(statement);
        while (declared.find()) {
            addAlias(paths, declared.group(1));
        }
        Matcher joined = Pattern.compile("\\.\\s*" + association + "\\s+(?:[aA][sS]\\s+)?(\\w+)").matcher(statement);
        while (joined.find()) {
            addAlias(paths, joined.group(1));
        }
        paths.add("\\w+(?:\\.\\w+)*\\." + association);
        for (String path : paths) {
            Pattern use = Pattern.compile("(?<![\\w.])" + path + "\\." + ATTRIBUTE + "\\b");
            if (usedOutsideTheSelectList(statement, use)) {
                return true;
            }
        }
        return false;
    }

    private static void addAlias(Set<String> paths, String alias) {
        if (!NOT_AN_ALIAS.contains(alias.toLowerCase(Locale.ROOT))) {
            paths.add(Pattern.quote(alias));
        }
    }

    static boolean comparesInSql(String statement) {
        if (!Pattern.compile("(?i)\\bpatients\\b").matcher(statement).find()) {
            return false;
        }
        return usedOutsideTheSelectList(statement, Pattern.compile("(?i)(?<![\\w])(?:\\w+\\.)?" + COLUMN + "\\b(?!\\s*\\()"));
    }

    /**
     * Whether the path is used after the first {@code FROM} (a condition, a join, an order) or inside
     * a folding function anywhere: reading the value out in the select list is not a comparison.
     */
    private static boolean usedOutsideTheSelectList(String statement, Pattern use) {
        Matcher from = Pattern.compile("(?i)\\bFROM\\b").matcher(statement);
        int selectListEnd = from.find() ? from.start() : 0;
        Matcher found = use.matcher(statement);
        while (found.find()) {
            if (found.start() > selectListEnd) {
                return true;
            }
            String before = statement.substring(0, found.start());
            int open = before.lastIndexOf('(');
            if (open > 0 && Pattern.compile("(?i)" + FOLDING + "\\s*$").matcher(before.substring(0, open)).find()) {
                return true;
            }
        }
        return false;
    }

    static boolean writesAnIdentifier(String statement, boolean indexColumnsToo) {
        Matcher jpql = JPQL_BULK_UPDATE.matcher(statement);
        while (jpql.find()) {
            String attribute = indexColumnsToo ? "(?:" + ATTRIBUTE + "|\\w+Bidx|searchIndexKeyId)" : ATTRIBUTE;
            if (Pattern.compile("(?<![\\w])(?:" + Pattern.quote(jpql.group(1)) + "\\.)?" + attribute + "\\s*=")
                    .matcher(jpql.group(2)).find()) {
                return true;
            }
        }
        Matcher sql = SQL_UPDATE.matcher(statement);
        while (sql.find()) {
            if (VALUE_COLUMN_ASSIGNED.matcher(sql.group(1)).find()
                    || (indexColumnsToo && INDEX_COLUMN_ASSIGNED.matcher(sql.group(1)).find())) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> associationNames;

    /** The names under which an entity or an embeddable refers to a patient ({@code patient}, …). */
    private static synchronized Set<String> patientAssociationNames() {
        if (associationNames == null) {
            Set<String> names = new TreeSet<>();
            ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
            scanner.addIncludeFilter(new AnnotationTypeFilter(jakarta.persistence.Embeddable.class));
            scanner.addIncludeFilter(new AnnotationTypeFilter(jakarta.persistence.MappedSuperclass.class));
            for (BeanDefinition definition : scanner.findCandidateComponents("com.example.hms")) {
                try {
                    for (Field field : Class.forName(definition.getBeanClassName()).getDeclaredFields()) {
                        if (field.getType() == Patient.class) {
                            names.add(field.getName());
                        }
                    }
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException(e);
                }
            }
            associationNames = names;
        }
        return associationNames;
    }

    private static Class<?> domainType(Class<?> repository) {
        for (Type parent : repository.getGenericInterfaces()) {
            if (parent instanceof ParameterizedType generic && generic.getRawType() instanceof Class<?> raw
                    && Repository.class.isAssignableFrom(raw)
                    && generic.getActualTypeArguments()[0] instanceof Class<?> domain) {
                return domain;
            }
        }
        return Object.class;
    }

    private static List<Class<?>> repositories() throws IOException, ClassNotFoundException {
        List<Class<?>> repositories = new ArrayList<>();
        for (Path file : javaFiles(MAIN.resolve("repository"))) {
            String name = MAIN.relativize(file).toString().replace('\\', '/').replace(".java", "");
            Class<?> type = Class.forName("com.example.hms." + name.replace('/', '.'));
            if (type.isInterface() && Repository.class.isAssignableFrom(type)) {
                repositories.add(type);
            }
        }
        return repositories;
    }

    /** The string literals of a source, each run of concatenated literals as one text. */
    private static String joinedLiterals(String source) {
        return source.replaceAll("\"\\s*\\+\\s*\"", "").replaceAll("\\s+", " ");
    }

    private static String flat(String statement) {
        return statement.replaceAll("\\s+", " ");
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
