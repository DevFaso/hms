package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4850, D4851 (r82), the class: a date typed on the insurer-claims path that is never checked against the care
 * it covers (a bordereau « sent » months before the care, a payment « received » before the bordereau was sent, a
 * refusal with no decision date). Every {@link LocalDate} of a claims request is listed here with the check it goes
 * through in {@code InsurerClaimDates}; a new date field fails this test until it is wired and listed.
 */
@DisplayName("Insurer claims: every typed date is checked against the care it covers")
class InsurerClaimDateGuardTest {

    private static final Path DTOS = Path.of("src/main/java/com/example/hms/payload/dto/billing");
    private static final Path CLAIMS = Path.of("src/main/java/com/example/hms/service/billing/claim");

    /** DTO.field -> the file of the claim services and the call that checks it there. */
    private static final Map<String, String[]> CHECKED = Map.of(
        "InsurerClaimBatchRequestDTO.periodFrom", new String[] {"InsurerClaimBatchService.java",
            "body.getPeriodTo().isBefore(body.getPeriodFrom())"},
        "InsurerClaimBatchRequestDTO.periodTo", new String[] {"InsurerClaimBatchService.java",
            "InsurerClaimDates.requireSendDate(submittedOn, today, batch.getPeriodTo()"},
        "InsurerClaimBatchSubmitRequestDTO.submittedOn", new String[] {"InsurerClaimBatchService.java",
            "InsurerClaimDates.requireSendDate(submittedOn, today,"},
        "InsurerClaimSendDateRequestDTO.submittedOn", new String[] {"InsurerClaimBatchService.java",
            "InsurerClaimDates.requireSendDate(submittedOn, access.today("},
        "InsurerClaimBatchReceiptRequestDTO.receivedOn", new String[] {"InsurerClaimBatchService.java",
            "InsurerClaimDates.requirePayerDay(receivedOn,"},
        "InsurerPaymentRequestDTO.receivedDate", new String[] {"InsurerClaimSettlementService.java",
            "InsurerClaimDates.requirePayerDay(payment.getReceivedDate(),"},
        "InsurerClaimRefusalRequestDTO.decidedOn", new String[] {"InsurerClaimSettlementService.java",
            "InsurerClaimDates.requirePayerDay(body.getDecidedOn(),"});

    @Test
    @DisplayName("every LocalDate of a claims request is listed with its check, and the check is in the code")
    void everyClaimDateIsChecked() throws IOException, ClassNotFoundException {
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.list(DTOS)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (!name.matches("Insurer(Claim|Payment)\\w*RequestDTO\\.java")) {
                    continue;
                }
                Class<?> type = Class.forName("com.example.hms.payload.dto.billing." + name.replace(".java", ""));
                for (Field field : type.getDeclaredFields()) {
                    if (field.getType() == LocalDate.class) {
                        found.add(type.getSimpleName() + "." + field.getName());
                    }
                }
            }
        }
        assertThat(found).as("each date of a claims request is checked by InsurerClaimDates and listed here")
            .containsExactlyInAnyOrderElementsOf(new TreeSet<>(CHECKED.keySet()));

        Map<String, String> missing = new TreeMap<>();
        for (Map.Entry<String, String[]> entry : CHECKED.entrySet()) {
            String source = Files.readString(CLAIMS.resolve(entry.getValue()[0]), StandardCharsets.UTF_8);
            if (!source.contains(entry.getValue()[1])) {
                missing.put(entry.getKey(), entry.getValue()[1]);
            }
        }
        assertThat(missing).as("the check each date goes through").isEmpty();
    }
}
