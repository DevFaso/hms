package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.pharmacy.ProductStrength;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * QA R117-D-16: a dose written in mL of a liquid is counted in mg when the concentration is stated, by the
 * catalogue item or by the name the order was written with. It was "not read in mg", so no dose limit judged a
 * syrup: neither the adult paracetamol ceilings nor a child's mg/kg limits. With no concentration it stays unread.
 */
@DisplayName("R117-D-16: a dose in mL is read in mg through the stated concentration")
class LiquidDoseInMgTest {

    private static MedicationCatalogItem item(String name, String strength, String unit) {
        return MedicationCatalogItem.builder().nameFr(name).genericName("Paracetamol")
            .strength(strength).strengthUnit(unit).build();
    }

    @ParameterizedTest(name = "{0} of \"{1}\" [{2} {3}] named \"{4}\": {5} mg")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // The concentration on the catalogue item's strength fields.
        "10 ml    | Paracétamol sirop | 120 | mg/5 mL | -                              | 240",
        "10 mL    | Paracétamol sirop | 120 | mg/5ml  | Paracétamol sirop              | 240",
        "5 ml     | Paracétamol sirop | 24  | mg/mL   | -                              | 120",
        "2,5 ml   | Paracétamol sirop | 250 | mg/5 ml | -                              | 125",
        "7.5ml    | Paracétamol sirop | 250 | mg/5 ml | -                              | 375",
        "100 ml   | Paracétamol perf  | 1   | g/100 ml | -                             | 1000",
        "5 cc     | Paracétamol sirop | 24  | mg/ml   | -                              | 120",
        "5 millilitres | Paracétamol sirop | 24 | mg/ml | -                            | 120",
        // On the item's name, when its strength fields are empty.
        "10 ml    | Paracétamol sirop 120 mg/5 mL | - | - | -                          | 240",
        // On the name the order was written with: no item, or an item that states no strength.
        "10 ml    | -                 | -   | -       | Paracétamol sirop 120 mg/5 ml  | 240",
        "5 ml     | -                 | -   | -       | Doliprane 24 mg/mL susp. buv.  | 120",
        "10 ml    | Paracétamol       | -   | -       | Paracétamol 250 mg/5 ml        | 500",
        // The high end of a range, as every dose.
        "5-10 ml  | Paracétamol sirop | 120 | mg/5 mL | -                              | 240",
        // The item and the name agree.
        "10 ml    | Paracétamol sirop | 120 | mg/5 mL | Paracétamol sirop 120 mg/5 ml  | 240",
    })
    void aVolumeIsCountedThroughTheConcentration(String dose, String itemName, String strength, String unit,
                                                 String orderName, double expectedMg) {
        MedicationCatalogItem item = itemName == null ? null : item(itemName, strength, unit);
        assertThat(CdsRuleEngine.parseDoseMg(dose, 70d, item, orderName)).isCloseTo(expectedMg, offset(0.0001));
        assertThat(CdsRuleEngine.parseLabelledDoseMg(dose, 70d, item, orderName))
            .isCloseTo(expectedMg, offset(0.0001));
    }

    @ParameterizedTest(name = "{0} of \"{1}\" [{2} {3}] named \"{4}\" stays unread")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // No concentration anywhere.
        "10 ml | -                 | -   | -       | -",
        "10 ml | -                 | -   | -       | Paracétamol sirop",
        "10 ml | Paracétamol sirop | -   | -       | Paracétamol sirop",
        // A tablet's strength is no concentration: mL of it means nothing.
        "10 ml | Paracétamol       | 500 | mg      | -",
        "10 ml | -                 | -   | -       | Paracétamol 500 mg",
        // A percentage, a combination, a concentration per something else: not read, never guessed.
        "10 ml | -                 | -   | -       | Paracétamol sirop 2,4 %",
        "10 ml | -                 | -   | -       | Produit 20/120 mg/5 ml",
        "10 ml | -                 | -   | -       | Produit 500 mg/dose",
        "10 ml | Produit           | 400 | UI/ml   | -",
        // The order names a strength its item does not have: nothing says which product it is.
        "10 ml | Paracétamol sirop | 120 | mg/5 mL | Paracétamol sirop 250 mg/5 ml",
        "10 ml | Paracétamol sirop | 120 | mg/5 mL | Paracétamol 500 mg",
        // A strength not understood (a number read two ways) is never used.
        "10 ml | -                 | -   | -       | Paracétamol 1.000 mg/5 ml",
        // A spoonful is not a measured volume.
        "2 cuillères | Paracétamol sirop | 120 | mg/5 mL | -",
    })
    void withNoConcentrationReadTheDoseStaysUnread(String dose, String itemName, String strength, String unit,
                                                   String orderName) {
        MedicationCatalogItem item = itemName == null ? null : item(itemName, strength, unit);
        assertThat(CdsRuleEngine.parseDoseMg(dose, 70d, item, orderName)).isNull();
    }

    @Test
    void theConcentrationInMgPerMl() {
        assertThat(ProductStrength.milligramsPerMillilitre(item("Sirop", "120", "mg/5 mL"), null)).get()
            .satisfies(v -> assertThat(v.doubleValue()).isCloseTo(24d, offset(0.0001)));
        assertThat(ProductStrength.milligramsPerMillilitre(null, "Amoxicilline 1 g/l")).get()
            .satisfies(v -> assertThat(v.doubleValue()).isCloseTo(1d, offset(0.0001)));
        assertThat(ProductStrength.milligramsPerMillilitre(null, "Morphine 500 mcg/ml")).get()
            .satisfies(v -> assertThat(v.doubleValue()).isCloseTo(0.5d, offset(0.0001)));
        assertThat(ProductStrength.milligramsPerMillilitre(null, null)).isEmpty();
        assertThat(ProductStrength.milligramsPerMillilitre(item("Comprimé", "500", "mg"), "Sirop 120 mg/5 ml"))
            .isEmpty();
    }

    // ── The adult paracetamol rule: owner-verified limits, 1 g per dose, 4 g per 24 h from all medicines ──

    private final AdultParacetamolRule rule = new AdultParacetamolRule();

    private static Patient adult() {
        Patient patient = Patient.builder().build();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(LocalDate.now().minusYears(40));
        return patient;
    }

    private static final MedicationCatalogItem SYRUP = item("Paracétamol sirop", "120", "mg/5 mL");

    private List<CdsCard> evaluate(String name, MedicationCatalogItem item, String dose, String frequency,
                                   ParacetamolFacts facts) {
        Double doseMg = CdsRuleEngine.parseDoseMg(dose, 70d, item, name);
        return rule.evaluate(new CdsRuleContext(adult(), UUID.randomUUID(), name, null, null, doseMg, item, 70d,
            List.of(), List.of(), frequency, CdsRuleEngine.parseDoseUnits(dose), null, null, facts)
            .withRoute("PO", null));
    }

    private static ParacetamolFacts noOtherOrder() {
        return new ParacetamolFacts(true, List.of(), Set.of());
    }

    private static String summaries(List<CdsCard> cards) {
        return String.join(" || ", cards.stream().map(CdsCard::summary).toList());
    }

    @Test
    void aSyrupDoseAboveOneGramPerAdministrationAlerts() {
        // 50 mL of 120 mg/5 mL is 1200 mg.
        List<CdsCard> cards = evaluate("Paracétamol sirop", SYRUP, "50 ml", "2 fois par jour", noOtherOrder());
        assertThat(summaries(cards)).contains("per administration").contains("1200").doesNotContain("could not be read");
        assertThat(cards).anyMatch(c -> c.indicator() == CdsCard.Indicator.WARNING);
    }

    @Test
    void aSyrupDailyTotalAboveFourGramsAlerts() {
        // 40 mL is 960 mg, six times a day 5760 mg.
        List<CdsCard> cards = evaluate("Paracétamol sirop", SYRUP, "40 ml", "6 fois par jour", noOtherOrder());
        assertThat(summaries(cards)).contains("is above the adult maximum").contains("5760")
            .doesNotContain("could not be read");
    }

    @Test
    void aSyrupDoseWithinTheLimitsIsNoLongerCalledUnread() {
        // 20 mL is 480 mg, four times a day 1920 mg: nothing to say.
        assertThat(evaluate("Paracétamol sirop", SYRUP, "20 ml", "4 fois par jour", noOtherOrder())).isEmpty();
    }

    @Test
    void theConcentrationWrittenInAFreeTextNameCounts() {
        List<CdsCard> cards = evaluate("Paracétamol sirop 250 mg/5 ml", null, "30 ml", "3 fois par jour",
            noOtherOrder());
        // 30 mL of 250 mg/5 mL is 1500 mg.
        assertThat(summaries(cards)).contains("per administration").contains("1500");
    }

    @Test
    void withNoConcentrationTheInformationMessageStays() {
        List<CdsCard> cards = evaluate("Paracétamol sirop", item("Paracétamol sirop", null, null), "10 ml",
            "3 fois par jour", noOtherOrder());
        assertThat(cards).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.INFO);
            assertThat(card.summary()).contains("could not be read in mg");
        });
    }

    @Test
    void anotherOrderInMillilitresCountsInTheTotalFromAllMedicines() {
        // The other order: 40 mL of syrup four times a day, 3840 mg. This one: 500 mg twice, 1000 mg. 4840 mg.
        Prescription syrup = Prescription.builder().medicationName("Paracétamol sirop 120 mg/5 ml")
            .dosage("40 ml").frequency("4 fois par jour").build();
        ParacetamolFacts facts = new ParacetamolFacts(true,
            List.of(new ParacetamolFacts.OtherOrder(syrup, null)), Set.of());
        List<CdsCard> cards = evaluate("Paracétamol", item("Paracétamol", "500", "mg"), "500 mg",
            "2 fois par jour", facts);
        assertThat(summaries(cards)).contains("is above the adult maximum").contains("4840")
            .doesNotContain("not counted in the paracetamol total");
    }

    @Test
    void aDoseGivenInMillilitresCountsInWhatTheRecordSaysWasGiven() {
        // Given an hour ago: 45 mL of the syrup, 1080 mg. Another gram now is under four hours after it.
        ParacetamolFacts.Documented documented = new ParacetamolFacts.Documented(true, List.of(
            new ParacetamolFacts.Dose(LocalDateTime.now().minusHours(1), "Paracétamol sirop", "45 ml", SYRUP)),
            List.of());
        ParacetamolFacts facts = new ParacetamolFacts(true, List.of(), Set.of(), List.of(), List.of(), false, false,
            false, null, List.of(), false, documented);
        List<CdsCard> cards = evaluate("Paracétamol", item("Paracétamol", "500", "mg"), "1 g", "3 fois par jour",
            facts);
        String all = summaries(cards) + " " + String.join(" ", cards.stream().map(CdsCard::detail).toList());
        assertThat(all).contains("1080").doesNotContain("Paracétamol sirop: ");
    }
}
