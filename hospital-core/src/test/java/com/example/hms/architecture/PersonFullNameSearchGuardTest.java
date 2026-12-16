package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.testsupport.SourceScan;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * QA 2026-12-16 Lows guard: a name search that compares each name column alone with the whole typed
 * text finds nobody by a full name. "Awa Traoré" matched neither "Awa" nor "Traoré", so the appointment,
 * user and staff-assignment searches found nothing, while the patient search (PatientRepository's
 * {@code NAME_MATCH_ESCAPED}) compares the full name in both orders.
 *
 * <ul>
 *   <li><b>Criteria</b>: no {@code cb.like} on a {@code firstName} / {@code middleName} / {@code lastName}
 *       path anywhere in the main sources; every Criteria name search goes through
 *       {@code PersonNamePredicates.nameMatches}, which compares each part and the full name in either
 *       order, folded.</li>
 *   <li><b>JPQL</b>: a repository that folds one name column of an alias alone for a comparison also
 *       folds that alias's full name in both orders, {@code CONCAT(x.firstName, ' ', x.lastName)} and
 *       {@code CONCAT(x.lastName, ' ', x.firstName)}.</li>
 * </ul>
 */
@DisplayName("a name search finds the full name, in either order")
class PersonFullNameSearchGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final String SHARED = "PersonNamePredicates.java";

    /** {@code cb.like(cb.lower(user.get("firstName")), …)} or {@code cb.like(patient.get("lastName"), …)}. */
    private static final Pattern CRITERIA_NAME_LIKE = Pattern.compile(
        "\\.like\\(\\s*(?:\\w+\\.lower\\(\\s*)?(?:\\w+\\.)*\\w+\\.get\\(\\s*\"(?:first|middle|last)Name\"\\s*\\)");

    /**
     * One name column of an alias, alone, folded or lower-cased:
     * {@code FOLD_OPEN + "p.firstName"}, {@code NFC_FOLD_OPEN + "COALESCE(u.lastName, '')"},
     * {@code LOWER(u.firstName)}, {@code TRANSLATE(LOWER(p.lastName)}.
     */
    private static final Pattern LONE_NAME_COLUMN = Pattern.compile(
        "(?:FOLD_OPEN\\s*\\+\\s*\"\\s*(?:COALESCE\\()?|(?i:LOWER)\\(\\s*(?:COALESCE\\()?)(\\w+)\\.(?:first|last)Name\\b");

    @Test
    @DisplayName("no Criteria LIKE on a name column outside PersonNamePredicates")
    void criteriaNameSearchesGoThroughTheSharedMatcher() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : javaFiles()) {
            if (file.getFileName().toString().equals(SHARED)) {
                continue;
            }
            offenders.addAll(criteriaNameLikes(MAIN.relativize(file).toString(), read(file)));
        }
        assertThat(offenders)
            .as("a Criteria LIKE on one name column misses the full name (\"Awa Traoré\"): use"
                + " PersonNamePredicates.nameMatches")
            .isEmpty();
    }

    @Test
    @DisplayName("a repository comparing one name column of an alias compares its full name in both orders")
    void jpqlNameSearchesCompareTheFullName() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : javaFiles()) {
            if (file.toString().replace('\\', '/').contains("/repository/")) {
                offenders.addAll(aliasesWithoutFullName(MAIN.relativize(file).toString(), read(file)));
            }
        }
        assertThat(offenders)
            .as("an alias whose first or last name is compared alone, with no CONCAT of its full name in both"
                + " orders: a full name typed finds nobody (see PatientRepository.NAME_MATCH_ESCAPED)")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan sees the shapes that missed a full name, and lets the fixed ones through")
    void theScanSeesTheOldShapes() {
        assertThat(criteriaNameLikes("old", """
            cb.like(cb.lower(user.get("firstName")), pattern),
            cb.like(cb.lower(patient.get("lastName")), pattern)""")).hasSize(2);
        assertThat(criteriaNameLikes("new",
            "PersonNamePredicates.nameMatches(cb, user.get(\"firstName\"), null, user.get(\"lastName\"), typed)"))
            .isEmpty();

        String oldDirectory = """
            String FOLDED_FIRST_NAME = PatientRepository.NFC_FOLD_OPEN + "COALESCE(u.firstName, '')" + CLOSE;
            String FOLDED_LAST_NAME = PatientRepository.NFC_FOLD_OPEN + "COALESCE(u.lastName, '')" + CLOSE;
            """;
        assertThat(aliasesWithoutFullName("old", oldDirectory)).hasSize(1);
        assertThat(aliasesWithoutFullName("new", oldDirectory
            + "NFC_FOLD_OPEN + \"CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))\""
            + "NFC_FOLD_OPEN + \"CONCAT(COALESCE(u.lastName, ''), ' ', COALESCE(u.firstName, ''))\"")).isEmpty();
        assertThat(aliasesWithoutFullName("one order only", oldDirectory
            + "\"CONCAT(u.firstName, ' ', u.lastName)\"")).hasSize(1);
    }

    private static List<String> criteriaNameLikes(String file, String source) {
        List<String> found = new ArrayList<>();
        Matcher m = CRITERIA_NAME_LIKE.matcher(SourceScan.stripComments(source));
        while (m.find()) {
            found.add(file + ": " + m.group());
        }
        return found;
    }

    private static List<String> aliasesWithoutFullName(String file, String source) {
        String code = SourceScan.stripComments(source);
        Set<String> aliases = new LinkedHashSet<>();
        Matcher m = LONE_NAME_COLUMN.matcher(code);
        while (m.find()) {
            aliases.add(m.group(1));
        }
        List<String> missing = new ArrayList<>();
        for (String alias : aliases) {
            if (!fullName(code, alias, "first", "last") || !fullName(code, alias, "last", "first")) {
                missing.add(file + ": alias " + alias);
            }
        }
        return missing;
    }

    /** {@code CONCAT(<alias>.<a>Name, ' ', <alias>.<b>Name)}, either column possibly in a COALESCE. */
    private static boolean fullName(String code, String alias, String a, String b) {
        String column = "(?:COALESCE\\(\\s*)?" + Pattern.quote(alias) + "\\.%sName\\b(?:\\s*,\\s*''\\s*\\))?";
        return Pattern.compile("CONCAT\\(\\s*" + String.format(column, a) + "\\s*,\\s*' '\\s*,\\s*"
            + String.format(column, b) + "\\s*[,)]").matcher(code).find();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
