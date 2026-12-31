package com.example.hms.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D936: a visit's copay was billed twice because one charge path did not
 * know another had already charged it. Guard for the class: every place that
 * creates an invoice is listed here with the rule that keeps it from charging
 * the same thing twice, and with the test that pins that rule. A new creator
 * fails this test until it states its rule.
 */
class BillingChargeCreatorGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** Code that builds an invoice. The mapper builds the one createInvoice saves. */
    private static final Pattern CREATES = Pattern.compile("BillingInvoice\\.builder\\(\\)|new BillingInvoice\\(\\)");

    /** Seed data for local development only. */
    private static final List<String> NOT_A_CHARGE_PATH = List.of("bootstrap/DevSyntheticDataSeeder.java");

    /** Creator (file#method) -> its no-double-charge rule and the test that pins it. */
    private static final Map<String, String> RULES = Map.of(
        "mapper/BillingInvoiceMapper.java#toBillingInvoice",
        "createInvoice: one invoice per clientRequestId (QA D94), a second live invoice on a visit only when "
            + "confirmed as supplementary (QA D529), and the form proposing the visit of the patient's open copay "
            + "so it is credited (QA D936) — BillingInvoiceServiceImplTest *_D94, *_D529, billing.spec D936",
        "service/BillingInvoiceServiceImpl.java#doRecordCheckInCopay",
        "one check-in copay per encounter, live or folded, under a row lock on the encounter (QA D936) — "
            + "BillingInvoiceServiceImplTest.aSecondCheckInOfTheSameVisitIsNotBilledAgain_D936",
        "service/DeliveryChargeService.java#chargeDelivery",
        "one delivery per labour episode: LaborServiceImpl refuses a second one (maternity.delivery.alreadyRecorded) "
            + "before the charge is posted; the line names its delivery and a delivery already on a live invoice is "
            + "not charged again; the birth line joins the episode's draft (EpisodeInvoice, owner decision "
            + "2026-12-15) - DeliveryChargeServiceTest *_oneInvoicePerEpisode",
        "service/billing/EncounterCheckoutChargeListener.java#charge",
        "QA D972 and r126 A-01: every line is reduced by what a live invoice already bills (VisitAlreadyBilled: the "
            + "units of its order on a live line, else the same item, service or words on the visit's invoices, "
            + "and one consultation), so a re-delivered event adds nothing and a visit invoiced before it was "
            + "closed is billed the rest, on its open draft or a further draft; the copay is folded in when the "
            + "draft is issued (QA D210), and medicines are not on it (paid at the pharmacy checkout); its lines "
            + "come from the registry of billable order types, one charge source each (QA D972 round 18); a "
            + "birth's draft on the visit takes the stay's lines (EpisodeInvoice, owner decision 2026-12-15) - "
            + "QA r128: the same method charges care a counted invoice stopped covering, and then only the "
            + "difference with what the visit had left before (CountedCare, CountedCareGuardTest) - "
            + "EncounterCheckoutChargeListenerTest *_r126_A01, TariffCheckoutPostgresIT, "
            + "BillableOrderRegistryGuardTest, VisitCompletionBillingGuardTest",
        "service/billing/OrderChargeService.java#newDraft",
        "QA r115: an order no checkout bills - the patient's registration is locked, the units already on a live line "
            + "naming the order are subtracted, an order set aside is left alone, and an order of an open visit or one "
            + "placed before its visit's checkout is the visit invoice's - OrderWithoutVisitChargePostgresIT");

    @Test
    void everyInvoiceCreatorStatesItsNoDoubleChargeRule() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(file).toString().replace('\\', '/');
                if (rel.startsWith("model/") || NOT_A_CHARGE_PATH.contains(rel)) {
                    continue;
                }
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (CREATES.matcher(lines.get(i)).find()) {
                        found.merge(rel + "#" + enclosingMethod(lines, i), 1, Integer::sum);
                    }
                }
            }
        }
        assertThat(found.keySet())
            .as("every invoice creator, each with a rule in RULES")
            .containsExactlyInAnyOrderElementsOf(RULES.keySet());
    }

    /**
     * Owner decision 2026-12-15, the class of "two invoices for one episode": every automatic creator that raises
     * an invoice on a visit either adds its lines to the episode's draft ({@code EpisodeInvoice.openDraftOf}) or is
     * listed here as deliberately separate, with the reason. A new automatic charge on a visit fails here until it
     * says which.
     */
    private static final Map<String, String> EPISODE = Map.of(
        "service/DeliveryChargeService.java#chargeDelivery", "REUSES",
        "service/billing/EncounterCheckoutChargeListener.java#charge", "REUSES",
        "service/billing/OrderChargeService.java#newDraft", "REUSES",
        "service/BillingInvoiceServiceImpl.java#doRecordCheckInCopay",
        "SEPARATE: money taken at the desk, issued and paid at once; folded into the visit invoice when issued",
        "mapper/BillingInvoiceMapper.java#toBillingInvoice",
        "SEPARATE: the cashier's own invoice; a second one on a visit needs the supplementary confirmation (D529)");

    @Test
    void everyAutomaticCreatorOnAVisitJoinsTheEpisodeDraftOrSaysWhyNot() throws IOException {
        assertThat(EPISODE.keySet()).as("every creator states its episode rule")
            .containsExactlyInAnyOrderElementsOf(RULES.keySet());
        for (Map.Entry<String, String> entry : EPISODE.entrySet()) {
            if (!"REUSES".equals(entry.getValue())) {
                continue;
            }
            String file = entry.getKey().substring(0, entry.getKey().indexOf('#'));
            String source = Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8);
            assertThat(source).as(entry.getKey() + " asks for the episode's draft before opening an invoice")
                .contains("episodeInvoice.openDraftOf(");
            int lock = source.indexOf("episodeInvoice.lockEpisode(");
            assertThat(lock).as(entry.getKey() + " locks the visit (Rex review of #1678)").isNotNegative();
            assertThat(lock).as(entry.getKey() + " locks the visit before it looks for its invoices")
                .isLessThan(source.indexOf("episodeInvoice.openDraftOf("));
        }
    }

    private static final Pattern METHOD = Pattern.compile(
        "^\\s++(?:public|private|protected)\\s++(?:(?:static|final|synchronized)\\s++)*+[\\w.<>\\[\\],?\\s]+?\\s(\\w++)\\(");

    private static String enclosingMethod(List<String> lines, int from) {
        for (int i = from; i >= 0; i--) {
            Matcher m = METHOD.matcher(lines.get(i));
            if (m.find()) {
                return m.group(1);
            }
        }
        return "?";
    }
}
