package com.example.hms.security.audit;

import com.example.hms.testsupport.SourceScan;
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
 * QA r111 P3-06, privacy side of the fix. An administration audit row now names its target and keeps its field
 * changes, old and new. That must never carry a contact (e-mail, phone, address), a credential or a patient: this
 * scans every {@link AdminAuditDetail} call in the main code and fails on one.
 */
@DisplayName("Admin audit detail: no contact, credential or patient in a target or a change")
class AdminAuditDetailGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern FORBIDDEN = Pattern.compile(
        "(?i)email|e_mail|phone|mobile|address|password|secret|token|otp|totp|backup|nationalId|patient|ssn|"
            + "username|signature|npi|license");
    private static final Pattern CHANGE_FIELD = Pattern.compile("AdminAuditDetail\\.change\\(\\s*\\w+\\s*,\\s*\"([^\"]*)\"");

    @Test
    void noChangedFieldIsAContactOrACredential() throws IOException {
        List<String> found = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        for (Map.Entry<Path, String> file : mainSources()) {
            Matcher m = CHANGE_FIELD.matcher(file.getValue());
            while (m.find()) {
                found.add(m.group(1));
                if (FORBIDDEN.matcher(m.group(1)).find()) {
                    refused.add(file.getKey().getFileName() + ": " + m.group(1));
                }
            }
        }
        assertThat(found).as("the scan finds the changes the admin writes keep").contains("active", "jobTitle",
            "startTime", "bedCapacity", "status");
        assertThat(refused).as("an audited change is never a contact, a credential or a patient field").isEmpty();
    }

    @Test
    void noTargetIsReadFromAContactOrACredential() throws IOException {
        List<String> refused = new ArrayList<>();
        int targets = 0;
        for (Map.Entry<Path, String> file : mainSources()) {
            String code = file.getValue();
            String call = "AdminAuditDetail.of(";
            for (int at = code.indexOf(call); at >= 0; at = code.indexOf(call, at + 1)) {
                int open = at + call.length() - 1;
                int close = SourceScan.closingParen(code, open);
                String arguments = code.substring(open + 1, close);
                targets++;
                if (Pattern.compile("(?i)get(?:Email|Phone\\w*|Username|Password|Patient)\\(").matcher(arguments).find()) {
                    refused.add(file.getKey().getFileName() + ": " + arguments.strip());
                }
            }
        }
        assertThat(targets).as("the scan finds the admin writes that name a target").isGreaterThanOrEqualTo(6);
        assertThat(refused).as("a target is a name or a label, never a contact, a sign-in name or a patient").isEmpty();
    }

    private static List<Map.Entry<Path, String>> mainSources() throws IOException {
        List<Map.Entry<Path, String>> sources = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                if (file.getFileName().toString().equals("AdminAuditDetail.java")) {
                    continue;
                }
                sources.add(Map.entry(file, SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))));
            }
        }
        return sources;
    }
}
