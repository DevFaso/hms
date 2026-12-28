package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-D-13: one person could change a drug's stock alone through the manual adjustment, beside a stock
 * count that asks for a second person. The class: every way the application writes an ADJUSTMENT to the stock
 * ledger either asks for a second person, or is listed here with the document that bounds it.
 *
 * <p>A new writer of an ADJUSTMENT fails this until it is put on one side or the other.
 */
@DisplayName("QA R117-D-13: a stock adjustment is not one person's word")
class StockAdjustmentSecondPersonGuardTest {

    private static final Path ROOT = Path.of("src/main/java/com/example/hms");
    private static final String IMPL = "service/pharmacy/StockTransactionServiceImpl.java";
    private static final String COUNT = "service/pharmacy/StockCountService.java";

    /** Where an ADJUSTMENT row is written, and why each is not one person's free choice of quantity. */
    private static final Set<String> ADJUSTMENT_WRITERS = Set.of(
        // The manual adjustment: StockAdjustmentSecondPerson, or the witness of a controlled drug.
        IMPL,
        // A count's variance: confirmed by a second person in StockCountService.confirm.
        COUNT,
        // The item total set to the sum of its lots, each lot counted and matching: no quantity is chosen.
        "service/pharmacy/StockBalanceReconciliationService.java",
        // The loss of units that never came back from a voided prepared fill: it follows the RETURN that closed
        // the fill, for the same quantity, so it is bounded by that fill.
        "service/pharmacy/StockQuarantine.java",
        // The receiving store's side of a transfer return: bounded by the transfer it returns.
        "service/pharmacy/StockTransferBooking.java");

    private static String read(String relative) throws Exception {
        return SourceScan.stripComments(Files.readString(ROOT.resolve(relative)));
    }

    private static String body(String source, String signature) {
        int at = source.indexOf(signature);
        assertThat(at).as(signature).isGreaterThanOrEqualTo(0);
        int open = source.indexOf('{', at);
        return source.substring(open, SourceScan.closingBrace(source, open));
    }

    @Test
    @DisplayName("every writer of an ADJUSTMENT is a known one")
    void everyAdjustmentWriterIsKnown() throws Exception {
        List<String> writers = new ArrayList<>();
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = ROOT.relativize(path).toString().replace('\\', '/');
                if (!relative.startsWith("service/") && !relative.startsWith("controller/")) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(path));
                if (source.contains("transactionType(StockTransactionType.ADJUSTMENT)")
                    || source.contains("setTransactionType(StockTransactionType.ADJUSTMENT)")
                    || relative.equals(IMPL)) {
                    writers.add(relative);
                }
            }
        }
        assertThat(writers).as("a new writer of a stock ADJUSTMENT: ask for a second person "
            + "(StockAdjustmentSecondPerson) or say here what document bounds it")
            .containsExactlyInAnyOrderElementsOf(ADJUSTMENT_WRITERS);
    }

    @Test
    @DisplayName("the manual adjustment asks for its second person before anything is written")
    void theManualAdjustmentAsksFirst() throws Exception {
        String impl = read(IMPL);
        String record = body(impl, "private StockTransactionResponseDTO record(");
        int asked = record.indexOf("adjustmentSecondPerson.require(");
        assertThat(asked).isGreaterThanOrEqualTo(0);
        assertThat(asked).isLessThan(record.indexOf("stockTransactionMapper.toEntity("));
        assertThat(asked).isLessThan(record.indexOf("stockTransactionRepository.save("));
        assertThat(body(impl, "public StockTransactionResponseDTO recordTransaction(")).contains("record(dto, false)");
        // Review of #1926: the confirmation is spent inside the adjustment's transaction (a refusal gives it back),
        // once per adjustment; it is not merely looked at.
        assertThat(impl).containsPattern("@Transactional\\s+public StockTransactionResponseDTO recordTransaction\\(");
        String rule = read("service/pharmacy/StockAdjustmentSecondPerson.java");
        assertThat(body(rule, "public Decision require(")).contains("confirmation.consumeAdjustment(")
            .doesNotContain("isConfirmed");
        String repository = read("repository/pharmacy/StockWitnessConfirmationRepository.java");
        assertThat(repository).contains("int consumeStockAdjustment(", "WitnessConfirmationPurpose.STOCK_ADJUSTMENT AND c.expiresAt > :now")
            .doesNotContain("REQUIRES_NEW");
        // Spent = removed. A mark written with the caller's own clock is matched again by a request that read
        // the clock earlier; no confirmation is ever spent that way, for any purpose.
        assertThat(repository).doesNotContain("SET c.expiresAt", "UPDATE StockWitnessConfirmation");
        assertThat(repository.split("DELETE FROM StockWitnessConfirmation c", -1)).hasSize(3);
        // The rule covers every ADJUSTMENT of a drug that is not controlled: no reason, sign or role is let off.
        String needs = body(impl, "private boolean needsSecondPerson(");
        assertThat(needs).contains("!countConfirmed", "StockTransactionType.ADJUSTMENT", "!ControlledStockWitness.isControlled(item)")
            .doesNotContain("getReason", "signum", "hasRole", "SUPER_ADMIN");
    }

    @Test
    @DisplayName("the rule is always wired in the running application")
    void theRuleIsRequiredAtStartup() throws Exception {
        String impl = read(IMPL);
        int setter = impl.indexOf("void setAdjustmentSecondPerson(");
        assertThat(setter).isGreaterThanOrEqualTo(0);
        String before = impl.substring(Math.max(0, setter - 120), setter);
        assertThat(before).contains("Autowired").doesNotContain("required = false", "required=false");
    }

    @Test
    @DisplayName("only a confirmed stock count skips the second person, and no controller can")
    void onlyTheCountSkips() throws Exception {
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = ROOT.relativize(path).toString().replace('\\', '/');
                String source = SourceScan.stripComments(Files.readString(path));
                if (source.contains("recordConfirmedCountAdjustment(")) {
                    assertThat(relative).as("who may record an adjustment without a second person")
                        .isIn(COUNT, IMPL, "service/pharmacy/StockTransactionService.java");
                }
            }
        }
        String confirm = body(read(COUNT), "public StockCountResponseDTO confirm(");
        assertThat(confirm.indexOf("stockCount.otherConfirmerRequired"))
            .isGreaterThanOrEqualTo(0).isLessThan(confirm.indexOf("movements.recordConfirmedCountAdjustment("));
        assertThat(body(read(IMPL), "public StockTransactionResponseDTO recordConfirmedCountAdjustment("))
            .contains("!isCountAdjustment(dto)");
        assertThat(body(read(IMPL), "private static boolean isCountAdjustment("))
            .contains("StockTransactionType.ADJUSTMENT", "getReferenceId() != null");
    }

    @Test
    @DisplayName("the second person is one of the people who may confirm a count, read at the stock's own hospital")
    void sameRuleAsTheCount() throws Exception {
        String rule = read("service/pharmacy/StockAdjustmentSecondPerson.java");
        assertThat(rule).contains("StockCountService.CONFIRMER_ROLE_CODES", "findLiveUsersAtHospitalWithRoleCodes(hospitalId, roles)",
            "confirmation.consumeAdjustment(", "item.getPharmacy().getHospital().getId()");
    }
}
