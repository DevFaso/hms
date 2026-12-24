package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117 RT-K (review of #1814): approving a renewal releases a signed order to the pharmacy again, so it holds
 * whatever the signature holds. The first version asked a reason for a CRITICAL card only, while the engine
 * carries holds on WARNING cards by flags (a failed dose check, the adult paracetamol alert, a dose under review):
 * one confirmation released what a signature refuses.
 *
 * <p>The approval therefore reads the engine through the signature's own gates and never on its own:
 * <ul>
 *   <li>{@code RenewalSafetyChecks} takes its cards from {@code PrescriptionService.holdsAtSignatureOfSavedOrder}
 *       only, and asks a reason for a critical card, one held at the signature and one under review;</li>
 *   <li>{@code holdsAtSignatureOfSavedOrder} is made of the very methods {@code signPrescription} calls;</li>
 *   <li>the signature and the approval read the second person's review through one method.</li>
 * </ul>
 * Behaviour: {@code RenewalSafetyChecksTest}, {@code PrescriptionServiceImplTest#rtk_*}.
 */
@DisplayName("A renewal's approval holds whatever the signature holds (QA R117 RT-K)")
class RenewalHoldsWhatSignatureHoldsGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static String read(String file) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8));
    }

    private static String body(String source, String from) {
        int start = source.indexOf(from);
        assertThat(start).as(from).isNotNegative();
        int end = source.indexOf("\n    }", start);
        return source.substring(start, end);
    }

    @Test
    @DisplayName("the approval reads the engine's cards through the signature's gates only")
    void theApprovalReadsTheSignaturesGates() throws IOException {
        String checks = read("service/pharmacy/RenewalSafetyChecks.java");
        assertThat(checks).contains("prescriptions.holdsAtSignatureOfSavedOrder(order, approverUserId)");
        assertThat(checks).as("no reading of its own: the signature's gates would be skipped")
            .doesNotContain("evaluateProposedPrescription(").doesNotContain("evaluatePrescription(")
            .doesNotContain("\"prescription.cds.hardStop\"");
        assertThat(body(checks, "public static boolean needsReason(CdsCard card)"))
            .contains("CdsCard.Indicator.CRITICAL").contains("card.needsReasonAtSignature()").contains("card.requiresReview()");
        assertThat(body(checks, "private static void requireDoseReviewRecorded("))
            .contains("DoseReview.OPEN ").contains("DoseReview.OPEN_URGENT_ADMITTED").contains("DoseReview.RECORDED_BY_RELEASER");
    }

    @Test
    @DisplayName("the gates handed to the approval are the ones the signature runs")
    void theGatesAreTheSignaturesOwn() throws IOException {
        String service = read("service/PrescriptionServiceImpl.java");
        String sign = body(service, "public PrescriptionResponseDTO signPrescription(");
        String handed = body(service, "public SignatureHolds holdsAtSignatureOfSavedOrder(");
        String gates = "holdRouteMismatchNotAcknowledged(prescription, refuseHardStopAtSigning(prescription))";
        assertThat(sign).contains(gates).contains("requireReasonAtSigning(").contains("requirePediatricDoseReviewAtSigning(");
        assertThat(handed).contains(gates).contains("doseReviewState(prescription, cards, releaserUserId)");
        assertThat(body(service, "private String requirePediatricDoseReviewAtSigning("))
            .as("one reading of the review's state for both").contains("doseReviewState(prescription, cards, signerUserId)");
        assertThat(body(service, "private String requireReasonAtSigning("))
            .as("the flag the approval asks a reason for is the one the signature asks it for")
            .contains("CdsCard::needsReasonAtSignature");
    }
}
