package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Running-app check of #1948: a discharge request approved while its stay was discharged directly ended in a
 * database deadlock. A closing stay holds its row lock and then closes the pending request
 * ({@code DischargeRequestsAtStayEnd}, called from the bed release); the approval wrote the request first and
 * asked for the stay's lock afterwards.
 *
 * <p>One order for every writer of a request and its registration: the stays' locks, then the request. Each
 * decision on a request (approve, refuse, withdraw) takes the locks and reads the request again
 * ({@code decideUnderStayLocks}) before its first write. A new decision, or a write moved above the locks,
 * fails here; the order itself is shown on PostgreSQL in {@code IsolationEndLockPostgresIT}.
 */
@DisplayName("A decision on a discharge request takes the stays' locks before it writes the request")
class DischargeDecisionLockOrderGuardTest {

    private static final Path SERVICE =
        Path.of("src/main/java/com/example/hms/service/DischargeApprovalServiceImpl.java");
    private static final String LOCKS = "lockStaysOfDischarge(admissionRepository";
    private static final String READ_AGAIN = "decideUnderStayLocks(approval)";
    private static final List<String> WRITES = List.of("approval.set", "registration.clearReadyForDischarge(",
        "registration.markDischarged(", "registrationRepository.save(", "dischargeApprovalRepository.save(");

    @Test
    void approveRefuseAndWithdrawLockTheStaysFirst() throws IOException {
        String source = SourceScan.stripComments(Files.readString(SERVICE, StandardCharsets.UTF_8));
        for (String decision : List.of("approve(", "reject(", "cancel(")) {
            int start = source.indexOf("public DischargeApprovalResponseDTO " + decision);
            assertThat(start).as(decision).isPositive();
            int end = source.indexOf("\n    }", start);
            String body = source.substring(start, end);
            int locks = body.indexOf(LOCKS);
            int readAgain = body.indexOf(READ_AGAIN);
            assertThat(locks).as(decision + " takes the stays' locks").isPositive();
            assertThat(readAgain).as(decision + " reads the request again under them").isGreaterThan(locks);
            for (String write : WRITES) {
                int first = body.indexOf(write);
                if (first >= 0) {
                    assertThat(first)
                        .as(decision + " writes « " + write + " » before the stays are locked" + SourceScan.MANDATE)
                        .isGreaterThan(readAgain);
                }
            }
        }
    }

    @Test
    void theClosingStayClosesItsRequestWhereItsLockIsHeld() throws IOException {
        String bed = SourceScan.stripComments(Files.readString(
            Path.of("src/main/java/com/example/hms/service/BedAssignmentService.java"), StandardCharsets.UTF_8));
        // The only caller: the bed release of a closing stay, which its closer runs under the stay's lock.
        assertThat(bed).contains("requests.closeOvertaken(admission)");
        try (var files = Files.walk(Path.of("src/main/java/com/example/hms"))) {
            List<String> callers = files.filter(file -> file.toString().endsWith(".java"))
                .filter(file -> {
                    try {
                        return SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))
                            .contains(".closeOvertaken(");
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .map(file -> file.getFileName().toString()).toList();
            assertThat(callers).containsExactly("BedAssignmentService.java");
        }
    }
}
