package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-01, the class: every count, flag and worklist of « insurance problems » at the front desk honours the
 * self-pay declaration. They all read {@code SelfPayStanding}; a new reader that decides by itself that a patient
 * with no coverage is a problem fails here.
 */
@DisplayName("QA R97-01: every insurance-problem reader honours the self-pay declaration")
class SelfPayInsuranceIssueGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern ISSUE_LITERAL =
        Pattern.compile("\"(MISSING_INSURANCE|EXPIRED_INSURANCE|NO_PRIMARY)\"");
    /** A DTO flag that says « insurance problem »: the queue row's, and the snapshot's alerts. */
    private static final Pattern ISSUE_FLAG =
        Pattern.compile("\\.(hasInsuranceIssue|missingInsurance|expiredInsurance)\\(");

    @Test
    @DisplayName("the issue types are named in SelfPayStanding alone")
    void theIssueTypesAreDecidedInOnePlace() throws IOException {
        List<String> named = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (ISSUE_LITERAL.matcher(code).find()) {
                    named.add(file.getFileName().toString());
                }
            }
        }
        assertThat(named).containsExactly("SelfPayStanding.java");
    }

    @Test
    @DisplayName("every insurance-problem flag is set by the desk service, from the self-pay reading")
    void everyFlagIsSetFromTheSelfPayReading() throws IOException {
        List<String> setters = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher flag = ISSUE_FLAG.matcher(code);
                while (flag.find()) {
                    setters.add(file.getFileName() + "#" + flag.group(1));
                }
            }
        }
        assertThat(setters).as("who flags an insurance problem").containsExactlyInAnyOrder(
            "ReceptionServiceImpl.java#hasInsuranceIssue", "ReceptionServiceImpl.java#hasInsuranceIssue",
            "ReceptionServiceImpl.java#missingInsurance", "ReceptionServiceImpl.java#expiredInsurance");

        String desk = SourceScan.stripComments(Files.readString(MAIN.resolve("service/ReceptionServiceImpl.java"),
            StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(desk, "detectInsuranceIssue")).as("the queue's flag")
            .contains("SelfPayStanding.issueOf(").contains("selfPayDeclared(");
        assertThat(SourceScan.methodBody(desk, "getInsuranceIssues")).as("the worklist")
            .contains("SelfPayStanding.issueOf(").contains("selfPayDeclared(");
        Matcher alerts = Pattern.compile("\\.(missingInsurance|expiredInsurance)\\(([^\\n]*)").matcher(desk);
        while (alerts.find()) {
            assertThat(alerts.group(2)).as("the snapshot's " + alerts.group(1)).contains("!selfPay");
        }
        assertThat(desk).contains("SelfPayStanding.selfPay(insurances,");
    }
}
