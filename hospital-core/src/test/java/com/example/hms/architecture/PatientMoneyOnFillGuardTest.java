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
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5041 (review of #1482, finding 3): what the hospital holds from the patient on a fill is its POSTED payments
 * less the refunds asked, approved or paid on it ({@code InsuredFillReturns#heldFrom}). The top-up read it that way;
 * the « à facturer » balance, the day's reconciliation and the hand-over gate read the payments alone, so after a
 * return refunded 20 F and a rejected claim they showed 100 F due where the top-up asked 120 F.
 *
 * <p>Every method that reads a fill's posted payments ({@code sumPostedForDispense}) either goes through
 * {@code heldFrom} / {@code heldOf} in the same method, or is listed here with why it needs the payments themselves.
 * A new reader fails until somebody decides which it is; a listed one that no longer reads them fails too.
 */
@DisplayName("D5041: every reader of the patient's money on a fill goes through heldFrom, or says why not")
class PatientMoneyOnFillGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String READ = "sumPostedForDispense(";
    private static final Pattern ROUTED = Pattern.compile("\\bheld(?:From|Of)\\(");
    private static final Pattern DECLARATION = Pattern.compile(
        "(?:private|public|protected|static|final|synchronized)\\s[\\w<>\\[\\],.?\\s]*?\\s(\\w+)\\s*\\(");

    /** File#method to why it reads the posted payments themselves. */
    private static final Map<String, String> NEEDS_THE_PAYMENTS = Map.of(
        "InsuredFillReturns.java#heldFrom", "the rule itself: the payments less the refunds asked",
        "FillCoverShare.java#paidOn", "what the patient paid, the base a return's refund is measured from (refundDueFor);"
            + " the prepared fill is still at the counter, nothing came back yet",
        "PharmacyClaimServiceImpl.java#insurerShareClaimed", "a claim is priced on the sale (the sale less what was"
            + " paid at it); the returns are counted on it when it is made (afterClaimCreated)",
        "PharmacyClaimServiceImpl.java#requireClaimableDispense", "as insurerShareClaimed: the claim is priced on the sale",
        "PharmacyReconciliationService.java#refundAboveDispensePayment", "refunds paid out are compared with the payments"
            + " they came out of",
        "PharmacyReconciliationService.java#refundOwed", "the cap of a return's refund: the payments less the refunds"
            + " asked; the amount is FillCoverShare#refundDueFor",
        "PharmacyRefundService.java#requireSourceStillPaid", "a payout is bounded by the payments less what was paid out",
        "PharmacyRefundService.java#sourceOf", "the payments a refund comes out of; the amount is"
            + " FillCoverShare#refundDueFor");

    @Test
    @DisplayName("a method reading a fill's posted payments goes through heldFrom, or is listed with why")
    void everyReaderGoesThroughHeldFrom() throws IOException {
        List<String> unrouted = new ArrayList<>();
        TreeSet<String> listedSeen = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().replace('\\', '/').contains("/repository/")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                for (int at = code.indexOf(READ); at >= 0; at = code.indexOf(READ, at + READ.length())) {
                    String method = enclosingMethod(code, at);
                    String site = file.getFileName() + "#" + method;
                    if (NEEDS_THE_PAYMENTS.containsKey(site)) {
                        listedSeen.add(site);
                        continue;
                    }
                    String body = method == null ? null : SourceScan.methodBody(code, method);
                    if (body == null || !ROUTED.matcher(body).find()) {
                        unrouted.add(site + " (line " + SourceScan.lineOf(code, at) + ")");
                    }
                }
            }
        }
        assertThat(unrouted)
            .as("reads the patient's payments on a fill without the refunds asked: go through"
                + " InsuredFillReturns#heldFrom, or list why it needs the payments themselves" + SourceScan.MANDATE)
            .isEmpty();
        assertThat(listedSeen).as("a listed reader no longer reads the payments: take it off the list")
            .containsExactlyInAnyOrderElementsOf(NEEDS_THE_PAYMENTS.keySet());
    }

    /** The innermost method declared around {@code index}, or null. */
    private static String enclosingMethod(String code, int index) {
        String found = null;
        int foundOpen = -1;
        Matcher m = DECLARATION.matcher(code);
        while (m.find() && m.start() < index) {
            int paren = code.indexOf('(', m.end() - 1);
            int close = SourceScan.closingParen(code, paren);
            if (close < 0 || close > index) {
                continue;
            }
            int brace = SourceScan.indexOfOutsideLiterals(code, '{', close);
            int semicolon = SourceScan.indexOfOutsideLiterals(code, ';', close);
            if (brace < 0 || brace > index || (semicolon >= 0 && semicolon < brace)) {
                continue;
            }
            int end = SourceScan.closingBrace(code, brace);
            if (end > index && brace > foundOpen) {
                found = m.group(1);
                foundOpen = brace;
            }
        }
        return found;
    }
}
