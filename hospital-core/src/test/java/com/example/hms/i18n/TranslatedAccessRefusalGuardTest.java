package com.example.hms.i18n;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r82 D5153 (the class of D4904): a refusal written for the caller that the caller never reads.
 *
 * <p>A doctor who is not the médecin-chef, refused when approving a catalogue version, read « Accès refusé »: the
 * policy threw a plain {@code AccessDeniedException} carrying the translated sentence « Un article du formulaire est
 * validé ou refusé par un pharmacien de cet établissement… », and {@code GlobalExceptionHandler} answers every plain
 * one with the generic message on purpose (see {@code ClientSafeAccessDeniedException}). The sentence was resolved,
 * then thrown away.
 *
 * <p>Rule, over every class of {@code src/main/java}: a plain {@code new AccessDeniedException(…)} never carries a
 * message resolved for the reader ({@code MessageUtil.resolve…}, {@code messageSource.getMessage(…)}) nor a literal
 * message key other than the generic {@code access.denied}. A refusal meant for the reader is a
 * {@code ClientSafeAccessDeniedException} (thrown once the record was found in the caller's own scope, naming what
 * the caller would need); one that must stay generic passes no translated text at all.
 */
@DisplayName("A translated access refusal reaches its reader (QA r82 D5153)")
class TranslatedAccessRefusalGuardTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /** A plain refusal (imported or fully qualified) and its arguments, up to the end of the statement. */
    private static final Pattern PLAIN_REFUSAL = Pattern.compile(
        "new\\s+(?:[\\w.]+\\.)?AccessDeniedException\\s*\\(([^;]*);", Pattern.DOTALL);
    private static final Pattern TRANSLATED = Pattern.compile(
        "MessageUtil\\s*\\.\\s*resolve|messageSource\\s*\\.\\s*getMessage\\s*\\(");
    private static final Pattern LITERAL_KEY = Pattern.compile("^\\s*\"([a-z][A-Za-z0-9]*(?:\\.[A-Za-z0-9]+)+)\"");
    private static final String GENERIC_KEY = "access.denied";

    /**
     * Files still carrying one, with why: they only shrink. The renewal decisions are QA D4904, fixed in their own
     * pull request of the r82 clinical lane; this guard keeps any new one out meanwhile.
     */
    private static final Map<String, String> RECORDED = Map.of(
        "RefillApprovalServiceImpl", "QA D4904 (renewal decisions): fixed by the r82 clinical lane's own pull request");

    @Test
    @DisplayName("QA r82 D5153: no plain AccessDeniedException carries a translated message or a message key")
    void everyTranslatedRefusalIsClientSafe() throws IOException {
        List<String> found = new ArrayList<>();
        int files = 0;
        try (Stream<Path> tree = Files.walk(MAIN)) {
            for (Path file : tree.filter(p -> p.toString().endsWith(".java")).toList()) {
                files++;
                String name = file.getFileName().toString().replace(".java", "");
                if (RECORDED.containsKey(name)) {
                    continue;
                }
                String source = Files.readString(file, StandardCharsets.UTF_8);
                found.addAll(swallowedRefusals(name, source));
            }
        }
        assertThat(files).as("the scan must read the main tree").isGreaterThan(500);
        assertThat(found)
            .as("throw ClientSafeAccessDeniedException for a refusal the reader is meant to read")
            .isEmpty();
    }

    @Test
    @DisplayName("the scan sees the shape it guards against, and leaves the generic and the client-safe alone")
    void theScanRecognisesTheShape() {
        assertThat(swallowedRefusals("Sample",
            "throw new AccessDeniedException(MessageUtil.resolveOrRaw(\"a.b.c\"));")).hasSize(1);
        assertThat(swallowedRefusals("Sample",
            "throw new AccessDeniedException(\n    messageSource.getMessage(KEY, null, locale));")).hasSize(1);
        assertThat(swallowedRefusals("Sample", "throw new AccessDeniedException(\"patient.refill.only\");"))
            .hasSize(1);
        assertThat(swallowedRefusals("Sample", "throw new org.springframework.security.access"
            + ".AccessDeniedException(MessageUtil.resolveOrRaw(\"a.b.c\"));")).hasSize(1);
        assertThat(swallowedRefusals("Sample", "throw new AccessDeniedException(\"access.denied\");")).isEmpty();
        assertThat(swallowedRefusals("Sample", "throw new AccessDeniedException(\"Access denied\");")).isEmpty();
        assertThat(swallowedRefusals("Sample",
            "throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw(\"a.b.c\"));")).isEmpty();
    }

    private static List<String> swallowedRefusals(String name, String source) {
        List<String> found = new ArrayList<>();
        Matcher refusal = PLAIN_REFUSAL.matcher(source);
        while (refusal.find()) {
            String arguments = refusal.group(1);
            boolean translated = TRANSLATED.matcher(arguments).find()
                && !arguments.contains("\"" + GENERIC_KEY + "\"");
            Matcher key = LITERAL_KEY.matcher(arguments);
            boolean literalKey = key.find() && !GENERIC_KEY.equals(key.group(1));
            if (translated || literalKey) {
                int line = source.substring(0, refusal.start()).split("\n", -1).length;
                found.add(name + ":" + line);
            }
        }
        return found;
    }
}
