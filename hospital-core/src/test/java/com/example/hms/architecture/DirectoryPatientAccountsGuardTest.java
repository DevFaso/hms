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
 * QA r112 R112-05: a hospital administrator's Users page listed every patient account of the hospital, because the
 * directory chose its query on whether patient contacts may be SHOWN (QA D125) instead of whether patient accounts are
 * LISTED. The user-directory queries that return patient accounts are called only where
 * {@code UserServiceImpl.listsPatientAccounts(scope)} decided it, in the same statement, never on the contact flag or
 * any other condition. A new caller fails here until it asks the same question.
 */
@DisplayName("QA r112 R112-05: only the platform directory lists patient accounts")
class DirectoryPatientAccountsGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    /** The UserRepository reads that list every account, patients included. */
    private static final Pattern PATIENT_INCLUDING_READ =
        Pattern.compile("\\buserRepository\\s*+\\.\\s*+(findAllPaged|findAllPagedByStatus|searchUsers|searchUsersByStatus)\\s*+\\(");
    private static final String DECISION = "listsPatientAccounts(scope)";

    @Test
    @DisplayName("every read of the all-accounts directory is decided by listsPatientAccounts")
    void everyAllAccountsReadIsDecidedByTheOneRule() throws IOException {
        List<String> undecided = new ArrayList<>();
        int sites = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher read = PATIENT_INCLUDING_READ.matcher(source);
                while (read.find()) {
                    sites++;
                    String statement = source.substring(SourceScan.statementStart(source, read.start()), read.start());
                    if (!statement.contains(DECISION) || statement.contains("seesPatientContacts")) {
                        undecided.add(MAIN.relativize(file) + " -> " + read.group(1));
                    }
                }
            }
        }
        assertThat(sites).as("the scan finds the directory's reads, or it scans nothing").isGreaterThanOrEqualTo(6);
        assertThat(undecided).as("lists patient accounts without asking listsPatientAccounts(scope): a hospital "
            + "administrator's directory would list the hospital's patients (QA r112 R112-05)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("listsPatientAccounts is the platform directory's alone")
    void onlyThePlatformDirectoryListsPatients() {
        assertThat(com.example.hms.service.UserServiceImpl.listsPatientAccounts(
            new com.example.hms.service.support.UserAccountAccess.DirectoryScope(false, java.util.Set.of(
                java.util.UUID.randomUUID()), true))).as("a hospital administrator").isFalse();
        assertThat(com.example.hms.service.UserServiceImpl.listsPatientAccounts(
            new com.example.hms.service.support.UserAccountAccess.DirectoryScope(true, java.util.Set.of(), true)))
            .as("the platform administrator").isTrue();
    }
}
