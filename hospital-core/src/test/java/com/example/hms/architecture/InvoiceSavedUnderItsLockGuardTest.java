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
 * Review of #1815. The class this guards: an invoice read without its lock, then saved. It has no version column and is
 * written whole, so the save puts back the status, the insurer's share and the money a cashier has just changed. Every
 * save is counted here with how its invoice was locked, or that it is new.
 */
@DisplayName("An invoice is saved under its lock, or is new (#1815)")
class InvoiceSavedUnderItsLockGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern SAVE = Pattern.compile("\\b\\w*[iI]nvoiceRepository\\s*\\.\\s*save\\w*\\(");

    private record Known(int saves, String how, String lock) { }

    private static final Map<String, Known> KNOWN = Map.ofEntries(
        Map.entry("bootstrap/DevSyntheticDataSeeder.java", new Known(1, "new, made-up data", "BillingInvoice.builder()")),
        Map.entry("service/BillingInvoiceServiceImpl.java", new Known(8, "loadInScopeForUpdate, lockedAfterItsVisit, "
            + "lockStandingCopay, a payment's lock; or new", "findLockedForStaff(")),
        Map.entry("service/DeliveryChargeService.java", new Known(2, "the episode's draft; or new", "episodeInvoice.openDraftOf(")),
        Map.entry("service/EncounterServiceImpl.java", new Known(1, "the visit's copays", "findLockedStandingCopaysOf(")),
        Map.entry("service/billing/CancelledOrderBilling.java", new Known(1, "lockInvoicesOf", "findLockedAtHospital(")),
        Map.entry("service/billing/EncounterCheckoutChargeListener.java", new Known(4, "the birth's draft, or the visit's draft care is taken off; or new",
            "episodeInvoice.openDraftOf(")),
        Map.entry("service/billing/InvoiceCoverageService.java", new Known(1, "the refused share's invoice", "findLockedAtHospital(")),
        Map.entry("service/billing/InvoiceRefundService.java", new Known(1, "the refund's invoice", "findLocked")),
        Map.entry("service/billing/OrderChargeService.java", new Known(1, "the visit's or the day's draft; or new", "findLockedAtHospital(")),
        Map.entry("service/billing/claim/InsurerClaimSettlementService.java", new Known(1, "the claim line's invoice", "findLocked")));

    @Test
    @DisplayName("no save of an invoice is unknown")
    void everySaveIsKnown() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher save = SAVE.matcher(code);
                int saves = 0;
                while (save.find()) {
                    saves++;
                }
                if (saves == 0) {
                    continue;
                }
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                found.put(name, saves);
                if (KNOWN.containsKey(name)) {
                    assertThat(code).as("%s (%s)", name, KNOWN.get(name).how()).contains(KNOWN.get(name).lock());
                }
            }
        }
        Map<String, Integer> known = new TreeMap<>();
        KNOWN.forEach((file, how) -> known.put(file, how.saves()));
        assertThat(found).as("lock the invoice (findLocked…) before reading what the save depends on, then count it here"
            + SourceScan.MANDATE).isEqualTo(known);
    }

    @Test
    @DisplayName("a cancelled order reads its lines once their invoices are locked; a visit is closed on locked copays")
    void theLockComesFirst() throws IOException {
        String cancelled = code("service/billing/CancelledOrderBilling.java");
        assertThat(SourceScan.methodBody(cancelled, "orderWithdrawn")).containsSubsequence("lockInvoicesOf(",
            "itemRepository.findById(", "invoiceRepository.save(");
        String visits = code("service/EncounterServiceImpl.java");
        assertThat(SourceScan.methodBody(visits, "requireNoStandingPaidCopay")).as("the visit, then its invoices")
            .containsSubsequence("encounterRepository.lockById(", "findLockedStandingCopaysOf(");
    }

    private static String code(String file) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8));
    }
}
