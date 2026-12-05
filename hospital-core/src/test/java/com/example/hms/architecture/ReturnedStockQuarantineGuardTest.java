package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D3403 / D3415 (r70): a cancelled preparation went back on sale whatever its state, and a returned morphine
 * ampoule went straight back into the saleable lot. The class: any code that writes a RETURN (units coming back to a
 * lot) decides with {@code StockQuarantine.quarantines} whether they may be sold again. A writer that does not is
 * listed here with the reason it is not a physical return.
 *
 * <p>Owner decision 2026-12-05: a medicine that was dispensed never goes back on sale. The rule is pinned for every
 * state, and the places where the saleable stock can rise are listed, so a new return path cannot raise it unseen.
 */
@DisplayName("QA D3403/D3415: every RETURN writer decides between the shelf and the quarantine")
class ReturnedStockQuarantineGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /**
     * Writers of RETURN rows that are not a physical return of medicine, with why. None: since the review of #1285
     * the cancel of a handed-over fill (DispenseServiceImpl) quarantines a controlled drug too.
     */
    private static final Map<String, String> NOT_A_PHYSICAL_RETURN = Map.of();

    @Test
    void everyReturnWriterUsesTheQuarantineRule() throws IOException {
        List<String> offenders = new ArrayList<>();
        int writers = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                boolean writesReturn = source.contains(".transactionType(StockTransactionType.RETURN)")
                        || source.contains("case RECEIPT, RETURN -> putOn");
                if (!writesReturn) {
                    continue;
                }
                writers++;
                String name = file.getFileName().toString();
                if (!source.contains("StockQuarantine.quarantines(") && !NOT_A_PHYSICAL_RETURN.containsKey(name)) {
                    offenders.add(name);
                }
            }
        }
        assertThat(writers).as("the scan finds the RETURN writers").isGreaterThanOrEqualTo(3);
        assertThat(offenders).as("RETURN writers that put stock back on sale without the quarantine rule").isEmpty();
    }

    /**
     * Owner decision 2026-12-05 (WHO TRS 908 annex 9 § 6.3): medicine handed to a patient or a customer is never
     * taken back as stock. The rule itself, for every state and every kind of item: no call site can argue.
     */
    @Test
    @DisplayName("a patient's return is quarantined whatever its state; only a loss is not a quarantine")
    void aPatientReturnNeverGoesBackOnSale() {
        com.example.hms.model.pharmacy.InventoryItem plain = new com.example.hms.model.pharmacy.InventoryItem();
        com.example.hms.model.medication.MedicationCatalogItem morphine =
                new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setControlled(true);
        com.example.hms.model.pharmacy.InventoryItem controlled = new com.example.hms.model.pharmacy.InventoryItem();
        controlled.setMedicationCatalogItem(morphine);
        for (com.example.hms.model.pharmacy.InventoryItem item : List.of(plain, controlled)) {
            for (com.example.hms.enums.ReturnedStockCondition condition
                    : com.example.hms.enums.ReturnedStockCondition.values()) {
                assertThat(com.example.hms.service.pharmacy.StockQuarantine.quarantines(item, condition,
                        com.example.hms.enums.ReturnedStockOrigin.PATIENT))
                        .as("patient return, %s", condition).isEqualTo(!condition.isLoss());
            }
            // An origin nobody named is the strictest one.
            assertThat(com.example.hms.service.pharmacy.StockQuarantine.quarantines(item,
                    com.example.hms.enums.ReturnedStockCondition.INTACT, null)).isTrue();
        }
        // Exactly one origin is unconditional, and the others still quarantine what is not intact.
        for (com.example.hms.enums.ReturnedStockOrigin origin : com.example.hms.enums.ReturnedStockOrigin.values()) {
            assertThat(origin.isNeverBackOnSale())
                    .isEqualTo(origin == com.example.hms.enums.ReturnedStockOrigin.PATIENT);
            assertThat(com.example.hms.service.pharmacy.StockQuarantine.quarantines(plain,
                    com.example.hms.enums.ReturnedStockCondition.DAMAGED, origin)).isTrue();
            assertThat(com.example.hms.service.pharmacy.StockQuarantine.quarantines(plain,
                    com.example.hms.enums.ReturnedStockCondition.INTACT, origin))
                    .isEqualTo(origin == com.example.hms.enums.ReturnedStockOrigin.PATIENT);
        }
    }

    /**
     * Where the saleable stock can rise. A return path added elsewhere, or a new increase in one of these files,
     * fails here until it is shown not to put a patient's return back on sale. Each entry: the file, how many
     * increase calls it holds, and why none of them serves a patient's return.
     */
    private static final Map<String, Integer> STOCK_INCREASES = Map.of(
            // A goods receipt.
            "InventoryServiceImpl.java", 1,
            // A prepared fill that never left the counter (ReturnedStockOrigin.PREPARED_FILL).
            "PreparedFillVoider.java", 2,
            // The receiving side of a transfer between the hospital's own stores.
            "StockTransferBooking.java", 1,
            // The cancel of a fill: only when StockQuarantine.quarantines says no (closed circuit).
            "DispenseServiceImpl.java", 2,
            // The manual movement: putOn (receipt; a return only when quarantines says no) and a positive adjustment.
            "StockTransactionServiceImpl.java", 4);

    private static final java.util.regex.Pattern INCREASE = java.util.regex.Pattern.compile(
            "\\.(incrementRemaining|incrementRemainingWithinReceived|incrementOnHand)\\(");

    @Test
    @DisplayName("the saleable stock rises only where listed; a return's increase always follows the quarantine rule")
    void noReturnPathPutsStockBackOnSaleUnguarded() throws IOException {
        java.util.Map<String, Integer> found = new java.util.TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith("Repository.java")) {
                    continue;
                }
                String source = Files.readString(file, StandardCharsets.UTF_8);
                java.util.regex.Matcher calls = INCREASE.matcher(source);
                int count = 0;
                while (calls.find()) {
                    count++;
                }
                if (count > 0) {
                    found.put(name, count);
                }
            }
        }
        assertThat(found).as("files that raise the saleable stock, with their increase calls")
                .containsExactlyInAnyOrderEntriesOf(STOCK_INCREASES);

        // The two paths a patient's return takes name its origin, and never as a literal the rule ignores.
        String manual = Files.readString(MAIN.resolve("service/pharmacy/StockTransactionServiceImpl.java"),
                StandardCharsets.UTF_8);
        String cancel = Files.readString(MAIN.resolve("service/pharmacy/DispenseServiceImpl.java"),
                StandardCharsets.UTF_8);
        assertThat(manual).contains("StockQuarantine.quarantines(item, conditionOf(dto), origin)")
                .contains("return com.example.hms.enums.ReturnedStockOrigin.PATIENT;");
        assertThat(cancel).contains("ReturnedStockOrigin origin = com.example.hms.enums.ReturnedStockOrigin.PATIENT;")
                .contains("StockQuarantine.quarantines(item, ReturnedStockCondition.INTACT, origin)");
        // CLOSED_CIRCUIT is only ever reached through the pharmacist's sign-off.
        for (String source : List.of(manual, cancel)) {
            int signOff = source.indexOf("ClosedCircuitReturn.require(");
            int closed = source.indexOf("ReturnedStockOrigin.CLOSED_CIRCUIT;");
            assertThat(signOff).as("the sign-off is checked").isPositive();
            assertThat(closed).as("and only then is the origin closed circuit").isGreaterThan(signOff);
        }
    }
}
