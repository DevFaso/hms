package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The password reuse rule applies to every password a holder chooses. A reset by link accepted the
 * current password again while the profile change refused it: the rule lived in one endpoint.
 *
 * <p>The class: a holder's own password for an existing account is written only by
 * {@code PasswordHistoryService#choose}, which refuses the current password and the last five and
 * records the new hash in the same call. A path that hashed and set a password itself would skip both.
 * A password someone else chose is temporary ({@code TemporaryPasswords#assign}) and never recorded.
 */
@DisplayName("Password reuse: every own-password path goes through PasswordHistoryService.choose")
class PasswordChoiceGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static final Pattern SETS_HASH = Pattern.compile("\\.setPasswordHash\\(");
    private static final Pattern HISTORY_INTERNALS = Pattern.compile("\\.(?:recordPassword|isPasswordReused)\\(");
    private static final Pattern ENCODES = Pattern.compile("passwordEncoder\\s*\\.\\s*encode\\(");
    private static final Pattern ASSIGNS_TEMPORARY = Pattern.compile("TemporaryPasswords\\.assign\\(");
    private static final Pattern CHOOSES = Pattern.compile("passwordHistoryService\\.choose\\(");

    @Test
    @DisplayName("an account's password hash is set only by the shared helper, a temporary password, or the dev seed")
    void theHashIsSetInOnePlace() throws IOException {
        assertThat(filesWith(SETS_HASH).keySet()).containsExactlyInAnyOrder(
            "service/PasswordHistoryService.java",
            "utility/TemporaryPasswords.java",
            "bootstrap/DevSyntheticDataSeeder.java");
    }

    @Test
    @DisplayName("nothing outside the helper checks or records the history on its own")
    void theHistoryIsReadAndWrittenInOnePlace() throws IOException {
        assertThat(filesWith(HISTORY_INTERNALS).keySet())
            .as("call choose / refusesAsReused / rememberFirst: a check without the record, or a record "
                + "without the check, is the gap this guard closes")
            .isEmpty();
    }

    @Test
    @DisplayName("the services that change a password hash nothing themselves except a temporary password")
    void ownPasswordPathsDoNotHashThemselves() throws IOException {
        assertThat(count(ENCODES, source("service/PasswordResetServiceImpl.java"))).isZero();
        assertThat(count(ENCODES, source("controller/AuthController.java"))).isZero();
        String users = source("service/UserServiceImpl.java");
        // Every hash made here is handed to TemporaryPasswords.assign (someone else's choice).
        assertThat(count(ENCODES, users)).isEqualTo(count(ASSIGNS_TEMPORARY, users));
    }

    @Test
    @DisplayName("the reset by link, the own change and the first sign-in each choose through the helper")
    void theKnownOwnPasswordPathsUseTheHelper() throws IOException {
        assertThat(count(CHOOSES, source("service/PasswordResetServiceImpl.java"))).isEqualTo(1);
        // changeOwnPassword and completeAccountSetup.
        assertThat(count(CHOOSES, source("service/UserServiceImpl.java"))).isEqualTo(2);
        // createUser and bootstrapFirstUser: the first password is remembered too.
        assertThat(count(Pattern.compile("passwordHistoryService\\.rememberFirst\\("),
            source("service/UserServiceImpl.java"))).isEqualTo(2);
    }

    /** Files (other than the helper itself for its internals) where the pattern occurs, with the count. */
    private static Map<String, Integer> filesWith(Pattern pattern) throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (pattern == HISTORY_INTERNALS && relative.equals("service/PasswordHistoryService.java")) {
                    continue;
                }
                int count = count(pattern, SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)));
                if (count > 0) {
                    found.put(relative, count);
                }
            }
        }
        return found;
    }

    private static String source(String relative) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8));
    }

    private static int count(Pattern pattern, String code) {
        Matcher matcher = pattern.matcher(code);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
