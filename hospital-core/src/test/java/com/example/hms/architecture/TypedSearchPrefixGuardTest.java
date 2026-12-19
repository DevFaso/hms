package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.testsupport.SourceScan;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * QA R108-02 guard: the bed board's « Filtrer par hôpital » found a hospital only by the start of its full
 * name. The picker searches on the server ({@code GET /super-admin/hospitals/search}), whose query compared
 * the folded name with a prefix pattern ({@code 'hopital%'}) and never looked at the code. Every typed search
 * finds what was typed anywhere in the text, as the portal's {@code textMatches} does: a pattern built by
 * {@code PatientMatchKeys.textContainsPattern} ({@code '%…%'}).
 *
 * <p>This scan fails on any way of writing a prefix-only typed search in the main sources: a helper that
 * builds a prefix pattern ({@code …StartsWithPattern}), a JPQL/SQL {@code LIKE CONCAT(:p, '%')} or
 * {@code LIKE :p || '%'}, a derived query {@code …StartingWith} / {@code …StartsWith}, or a hospital's or
 * organisation's name or code compared with {@code startsWith} in Java. And it pins the hospital search
 * itself: the typed text is a contains pattern, compared with the name and the code.</p>
 */
class TypedSearchPrefixGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static final List<Pattern> PREFIX_SHAPES = List.of(
        // A helper that builds a prefix LIKE pattern, declared or called.
        Pattern.compile("\\b\\w*StartsWithPattern\\s*\\("),
        // JPQL / SQL: the typed parameter followed by a trailing wildcard only.
        Pattern.compile("(?i)\\bLIKE\\s+(?:LOWER\\s*\\(\\s*)?CONCAT\\s*\\(\\s*(?:LOWER\\s*\\(\\s*)?:\\w+\\s*\\)?\\s*,\\s*'%'\\s*\\)"),
        Pattern.compile("(?i)\\bLIKE\\s+(?:LOWER\\s*\\(\\s*)?:\\w+\\s*\\)?\\s*\\|\\|\\s*'%'"),
        // Spring Data derived queries: findByNameStartingWith, findByCodeStartsWithIgnoreCase…
        Pattern.compile("\\b(?:find|get|query|search|read|stream|count|exists)\\w*By\\w*(?:StartingWith|StartsWith)\\w*\\s*\\("),
        // A hospital's or organisation's name or code compared with its start in Java.
        Pattern.compile("\\b(?:(?:h|hospital|org|organization|organisation|facility)\\s*\\.\\s*get(?:Name|Code)"
            + "|get(?:Hospital|Organization|Organisation|Facility)(?:Name|Code))\\(\\)"
            + "(?:\\s*\\.\\s*(?:toLowerCase|toUpperCase|trim|strip|toString)\\([^()]*\\))*\\s*\\.\\s*startsWith\\("));

    /** Each `file:line: text` of the main sources holding a prefix-only typed search. */
    static List<String> prefixSearches(String fileName, String source) {
        String code = SourceScan.stripComments(source);
        List<String> found = new ArrayList<>();
        for (Pattern shape : PREFIX_SHAPES) {
            Matcher m = shape.matcher(code);
            while (m.find()) {
                found.add(fileName + ":" + SourceScan.lineOf(code, m.start()) + ": " + m.group());
            }
        }
        return found;
    }

    @Test
    void noTypedSearchMatchesOnlyTheStartOfTheText() throws IOException {
        List<String> problems = new ArrayList<>();
        int files = 0;
        try (Stream<Path> walk = Files.walk(MAIN)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                files++;
                problems.addAll(prefixSearches(MAIN.relativize(file).toString(),
                    Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
        assertThat(files).as("every main source is read").isGreaterThan(1000);
        assertThat(problems)
            .as("find the typed text anywhere (PatientMatchKeys.textContainsPattern), not only at the start (QA R108-02)")
            .isEmpty();
    }

    @Test
    void theHospitalPickerSearchFindsAWordOfTheNameOrTheCode() throws IOException {
        String repository = SourceScan.stripComments(Files.readString(
            MAIN.resolve("repository/HospitalRepository.java"), StandardCharsets.UTF_8));
        String search = SourceScan.methodBody(repository, "searchHospitals");
        assertThat(search).as("the typed name is a contains pattern")
            .contains("searchHospitalsByPattern(PatientMatchKeys.textContainsPattern(name)");
        int query = repository.indexOf("Slice<Hospital> searchHospitalsByPattern(");
        String jpql = repository.substring(repository.lastIndexOf("@Query(", query), query);
        assertThat(jpql).as("the typed name is compared with the name and the code")
            .contains("FOLDED_NAME + \" LIKE :namePattern\"")
            .contains("FOLDED_CODE + \" LIKE :namePattern\"");
    }

    @Test
    void theScanSeesEveryShapeOfAPrefixSearch() {
        List<String> prefix = List.of(
            "return search(PatientMatchKeys.textStartsWithPattern(name));",
            "static String nameStartsWithPattern(String v) { return v + \"%\"; }",
            "@Query(\"SELECT h FROM Hospital h WHERE LOWER(h.name) LIKE CONCAT(:q, '%')\")",
            "@Query(\"SELECT h FROM Hospital h WHERE LOWER(h.code) LIKE LOWER(CONCAT(:q, '%'))\")",
            "@Query(\"SELECT h FROM Hospital h WHERE h.name LIKE :q || '%'\")",
            "List<Hospital> findByNameStartingWithIgnoreCase(String name);",
            "Optional<Hospital> findFirstByCodeStartsWith(String code);",
            "hospitals.stream().filter(h -> h.getName().toLowerCase().startsWith(q))",
            "if (org.getCode().startsWith(term)) {",
            "return dto.getHospitalName().trim().startsWith(typed);");
        for (String line : prefix) {
            assertThat(prefixSearches("Probe.java", line)).as(line).hasSize(1);
        }
        List<String> contains = List.of(
            "return search(PatientMatchKeys.textContainsPattern(name));",
            "@Query(\"SELECT h FROM Hospital h WHERE LOWER(h.name) LIKE CONCAT('%', :q, '%')\")",
            "@Query(\"SELECT h FROM Hospital h WHERE h.name LIKE '%' || :q || '%'\")",
            "List<Hospital> findByNameContainingIgnoreCase(String name);",
            "if (alert.getCode().startsWith(PREFIX)) {",
            "return type.getName().startsWith(PAYLOAD_PACKAGE) && !type.isEnum();",
            "boolean held = word.startsWith(typed);",
            "// findByNameStartingWith(name) was the prefix search",
            "if (url.startsWith(\"https://\")) {");
        for (String line : contains) {
            assertThat(prefixSearches("Probe.java", line)).as(line).isEmpty();
        }
    }
}
