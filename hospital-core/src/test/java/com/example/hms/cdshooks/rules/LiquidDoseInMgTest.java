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
        // QA R117-RT-G-3: a tablet item holds no concentration; the volume is of the liquid the name describes.
        assertThat(ProductStrength.milligramsPerMillilitre(item("Comprimé", "500", "mg"), "Sirop 120 mg/5 ml")).get()
            .satisfies(v -> assertThat(v.doubleValue()).isCloseTo(24d, offset(0.0001)));
        assertThat(ProductStrength.milligramsPerMillilitre(item("Comprimé", "500", "mg"), "Sirop")).isEmpty();
        assertThat(ProductStrength.milligramsPerMillilitre(item("Comprimé", "500", "mg"), "Sirop 1.000 mg/5 ml"))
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

    // ── Review of R117-D-16: an under-read dose is worse than an unread one ──────────────────────────────────

    /** Every shape is read for a patient of 20 kg; "-" is no item, or no name. */
    @ParameterizedTest(name = "{0} of [{1} {2}] named \"{3}\": {4} mg")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // A volume per kilogram is the volume times the weight, however "per" is written.
        "1 mL/kg         | 120 | mg/5 mL | - | 480",
        "1 ml / kg       | 120 | mg/5 mL | - | 480",
        "0,5 ml/kg       | 120 | mg/5 mL | - | 240",
        "1 mL par kg     | 120 | mg/5 mL | - | 480",
        "1 ml per kg     | 120 | mg/5 mL | - | 480",
        "1 ml por kilo   | 120 | mg/5 mL | - | 480",
        "1 cc/kg         | 120 | mg/5 mL | - | 480",
        "0,5-1 mL/kg     | 120 | mg/5 mL | - | 480",
        // Review: the kilogram written after the volume, in brackets, bare, or after another word.
        "1 mL (per kg)   | 120 | mg/5 mL | - | 480",
        "1 mL (par kg)   | 120 | mg/5 mL | - | 480",
        "1 mL (por kg)   | 120 | mg/5 mL | - | 480",
        "1 mL por kg     | 120 | mg/5 mL | - | 480",
        "3 mL kg         | 120 | mg/5 mL | - | 1440",
        "5 mL de sirop/kg | 120 | mg/5 mL | - | 2400",
        "5 mL de sirop par kilo | 120 | mg/5 mL | - | 2400",
        "1 mL/j/kg       | 120 | mg/5 mL | - | 480",
        "15 mg (par kg)  | -   | -       | - | 300",
        // Per kilogram per day, or per dose: read as the dose, as a mass per kilogram is. Never smaller.
        "1 mL/kg/j       | 120 | mg/5 mL | - | 480",
        "1 ml/kg/dose    | 120 | mg/5 mL | - | 480",
        "1 ml/kg par jour | 120 | mg/5 mL | - | 480",
        // A volume per day or per dose: read as the dose.
        "10 mL/j         | 120 | mg/5 mL | - | 240",
        "10 ml par jour  | 120 | mg/5 mL | - | 240",
        "10 ml/dose      | 120 | mg/5 mL | - | 240",
        "10 mL par prise | 120 | mg/5 mL | - | 240",
        // A range at its high end; a mixed number exactly.
        "5-10 mL         | 120 | mg/5 mL | - | 240",
        "5 ml - 10 ml    | 120 | mg/5 mL | - | 240",
        "5 à 10 ml       | 120 | mg/5 mL | - | 240",
        "2 1/2 ml        | 120 | mg/5 mL | - | 60",
        // Words that add nothing to the amount.
        "10 ml matin et soir | 120 | mg/5 mL | - | 240",
        "10 ml PO        | 120 | mg/5 mL | - | 240",
        "10 ml PO par jour | 120 | mg/5 mL | - | 240",
        // Review: every route, form, per-dose and per-day wording of the closed list, in three languages.
        "10 ml per os    | 120 | mg/5 mL | - | 240",
        "10 ml par voie orale | 120 | mg/5 mL | - | 240",
        "10 mL (voie orale) | 120 | mg/5 mL | - | 240",
        "10 ml by mouth  | 120 | mg/5 mL | - | 240",
        "10 ml por vía oral | 120 | mg/5 mL | - | 240",
        "10 ml VO        | 120 | mg/5 mL | - | 240",
        "10 mL IV        | 120 | mg/5 mL | - | 240",
        "10 mL IM, le soir | 120 | mg/5 mL | - | 240",
        "10 ml de sirop  | 120 | mg/5 mL | - | 240",
        "10 ml de sirop per os | 120 | mg/5 mL | - | 240",
        "10 ml syrup     | 120 | mg/5 mL | - | 240",
        "10 ml de jarabe por toma | 120 | mg/5 mL | - | 240",
        "10 ml de solution buvable | 120 | mg/5 mL | - | 240",
        "10 ml suspension, per dose | 120 | mg/5 mL | - | 240",
        "10 ml al día    | 120 | mg/5 mL | - | 240",
        "10 ml por día   | 120 | mg/5 mL | - | 240",
        "10 ml per day   | 120 | mg/5 mL | - | 240",
        "10 ml / jour    | 120 | mg/5 mL | - | 240",
        "10 ML PO SI BESOIN | 120 | mg/5 mL | - | 240",
        "10 ml matin, midi et soir | 120 | mg/5 mL | - | 240",
        // A clean per-kilogram qualifier beside words of the list.
        "1 mL de sirop per os (par kg) | 120 | mg/5 mL | - | 480",
        "1 ml por kg por toma | 120 | mg/5 mL | - | 480",
        "1 ml/kg PO      | 120 | mg/5 mL | - | 480",
        // Review: the weight the dose is for is a condition; the amount is the fixed one, as it always was.
        "2 cp si > 50 kg | 500 | mg      | Paracétamol 500 mg | 1000",
        "2 cp si plus de 50 kg | 500 | mg | - | 1000",
        "4 cp 2 fois par jour (poids > 35 kg) | 500 | mg | - | 2000",
        "1 g si poids > 50 kg | - | -    | - | 1000",
        "1 g x 4/j (adulte > 50 kg) | - | - | - | 1000",
        "500 mg si > 50 kg | - | -       | - | 500",
        "500 mg si poids supérieur à 50 kilos | - | - | - | 500",
        "500 mg (enfant de plus de 20 kg) | - | - | - | 500",
        "500 mg à partir de 30 kg | - | - | - | 500",
        "500 mg au-dessus de 30 kg | - | - | - | 500",
        "500 mg if over 50 kg | - | -    | - | 500",
        "500 mg (weight >= 50 kg) | - | - | - | 500",
        "500 mg weighing under 50kg | - | - | - | 500",
        "500 mg si peso > 50 kg | - | -  | - | 500",
        "500 mg desde 30 kg | - | -      | - | 500",
        "500 mg más de 50 kilogramos | - | - | - | 500",
        "500 mg si ≥ 50 kg | - | -       | - | 500",
        "5 mL si plus de 10 kg | 120 | mg/5 mL | - | 120",
        "5 mL (enfant de 20 kg) | 120 | mg/5 mL | - | 120",
        "5 mL PO si > 10 kg | 120 | mg/5 mL | - | 120",
        // Review: a decimal weight is one number.
        "5 mL si > 7,5 kg | 120 | mg/5 mL | - | 120",
        "5 mL si > 7.5 kg | 120 | mg/5 mL | - | 120",
        "500 mg si poids > 37,5 kg | - | - | - | 500",
        "2 cp (adulte de plus de 50.5 kg) | 500 | mg | - | 1000",
        "10 ml, PO. le soir | 120 | mg/5 mL | - | 240",
        // Review: per kilogram per day or per dose is still the dose; so is an interval in words.
        "15 mg/kg/prise  | -   | -       | - | 300",
        "15 mg/kg/j      | -   | -       | - | 300",
        "15 mg/kg par jour | - | -       | - | 300",
        "15 mg/kg/dose   | -   | -       | - | 300",
        "15 mg/kg toutes les 6 heures | - | - | - | 300",
        // Per kilogram and a weight condition together.
        "15 mg (par kg) si > 10 kg | - | - | - | 300",
        "1 mL/kg si > 10 kg | 120 | mg/5 mL | - | 480",
        // Review: a no-break or a narrow no-break space before the unit, as French typography writes it.
        "10\u00a0mL     | 120 | mg/5 mL | - | 240",
        "10\u202fmL     | 120 | mg/5 mL | - | 240",
        "10\u2009mL\u00a0PO | 120 | mg/5 mL | - | 240",
        "1\u00a0mL/kg   | 120 | mg/5 mL | - | 480",
        "1\u202fmL/kg   | 120 | mg/5 mL | - | 480",
        "1\u00a0mL\u00a0(par\u00a0kg) | 120 | mg/5 mL | - | 480",
        "1\u200b mL/kg  | 120 | mg/5 mL | - | 480",
        "500\u00a0mg    | -   | -       | - | 500",
        "500\u202fmg    | -   | -       | - | 500",
        "15\u00a0mg/kg  | -   | -       | - | 300",
        "2\u00a0cp      | 500 | mg      | - | 1000",
        "10\u00a0ml     | -   | -       | Paracétamol 120\u00a0mg/5\u00a0mL | 240",
        "10 ml           | -   | -       | Paracétamol 120\u202fmg/5\u202fmL | 240",
        "10 ml           | -   | -       | Paracétamol 120\u200b mg/5 mL | 240",
        // A mass with a clean per-kilogram qualifier, whatever else it says in words.
        "15 mg (par kg) matin et soir | - | - | - | 300",
        "15 mg kg        | -   | -       | - | 300",
        "15 mg (por kilo) | -  | -       | - | 300",
        "10 ml en cas de fièvre | 120 | mg/5 mL | - | 240",
        // Per mL, per 5 mL, grams, a decimal comma.
        "10 ml           | 24  | mg/ml   | - | 240",
        "10 ml           | 2,4 | g/100 ml | - | 240",
        "10 ml           | 0,024 | g/ml  | - | 240",
        // The size of the pack is no second strength.
        "30 mL           | -   | -       | Paracetamol 250 mg/5 mL (100 mL) | 1500",
        "30 mL           | -   | -       | Paracétamol 250 mg/5 ml (flacon de 60 ml) | 1500",
        "30 mL           | -   | -       | Paracétamol 250 mg/5 ml flacon de 100 ml | 1500",
        "30 mL           | 250 | mg/5 mL | Paracetamol 250 mg/5 mL (100 mL) | 1500",
        // The same concentration written another way agrees with the item.
        "10 ml           | 120 | mg/5 mL | Paracétamol 24 mg/ml | 240",
        // A mass per kilogram, in every unit and wording.
        "15 mg par kg    | -   | -       | - | 300",
        "15 mg per kg    | -   | -       | - | 300",
        "15 /kg          | -   | -       | - | 300",
        "15 par kg       | -   | -       | - | 300",
        "5 mcg/kg        | -   | -       | - | 0.1",
        "0,5 g/kg        | -   | -       | - | 10000",
    })
    void everyShapeThatIsReadIsReadInFull(String dose, String strength, String unit, String orderName,
                                          double expectedMg) {
        MedicationCatalogItem item = strength == null ? null : item("Paracétamol sirop", strength, unit);
        assertThat(CdsRuleEngine.parseDoseMg(dose, 20d, item, orderName)).isCloseTo(expectedMg, offset(0.0001));
    }

    /** Shapes whose leading volume is less than the dose, or whose concentration is in doubt: unknown, never smaller. */
    @ParameterizedTest(name = "{0} of [{1} {2}] named \"{3}\" is not read")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // A rate is not a dose.
        // Review: nor behind a route word or any other, in French, English or Spanish.
        "10 mL IV par heure | 120 | mg/5 mL | -",
        "10 mL IV /h     | 120 | mg/5 mL | -",
        "10 ml IVL par minute | 120 | mg/5 mL | -",
        "10 ml en perfusion /min | 120 | mg/5 mL | -",
        "10 mL IV per hour | 120 | mg/5 mL | -",
        "10 ml PO per minute | 120 | mg/5 mL | -",
        "10 mL IV por hora | 120 | mg/5 mL | -",
        "10 ml VO por minuto | 120 | mg/5 mL | -",
        "10 ml SC /m2    | 120 | mg/5 mL | -",
        "10 ml par jour IV par heure | 120 | mg/5 mL | -",
        "1 mL/kg/h       | 120 | mg/5 mL | -",
        "10 mL/h         | 120 | mg/5 mL | -",
        "10 ml/min       | 120 | mg/5 mL | -",
        "10 ml par heure | 120 | mg/5 mL | -",
        "2 ml/m2         | 120 | mg/5 mL | -",
        // A second number: a product, a sum, a second dose, a frequency written in the dose.
        "10 mL x 3       | 120 | mg/5 mL | -",
        "10 mL × 3       | 120 | mg/5 mL | -",
        "10 ml*3         | 120 | mg/5 mL | -",
        "10 ml x trois   | 120 | mg/5 mL | -",
        "2,5 mL + 2,5 mL | 120 | mg/5 mL | -",
        "5 mL puis 10 mL | 120 | mg/5 mL | -",
        "10 ml 3 fois par jour | 120 | mg/5 mL | -",
        "10 ml le double le soir | 120 | mg/5 mL | -",
        // A part after the unit.
        "2 ml et demi    | 120 | mg/5 mL | -",
        "2 ml ½          | 120 | mg/5 mL | -",
        "2 ml 1/2        | 120 | mg/5 mL | -",
        // Drops and spoonfuls, alone or beside the volume.
        "10 ml et 5 gouttes | 120 | mg/5 mL | -",
        "10 ml + une cuillère | 120 | mg/5 mL | -",
        "10 ml et une cuillère à café | 120 | mg/5 mL | -",
        "5 ml et une c.à.c | 120 | mg/5 mL | -",
        "5 ml à 1 cuillère | 120 | mg/5 mL | -",
        "20 gouttes      | 120 | mg/5 mL | -",
        "2 cuillères     | 120 | mg/5 mL | -",
        // Another volume unit is not converted.
        "5 cl            | 120 | mg/5 mL | -",
        "0,1 l           | 120 | mg/5 mL | -",
        // The order names a strength that is not the item's: never the item's in its place.
        "30 mL           | 120 | mg/5 mL | Paracetamol 250 mg/5 mL (100 mL)",
        "30 mL           | 120 | mg/5 mL | Paracétamol 250 mg/5 ml",
        // The order names a strength that cannot be read: nothing is read, with or without an item.
        "30 mL           | 120 | mg/5 mL | Paracetamol 250 mg/5 mL 100 mL",
        "30 mL           | -   | -       | Paracetamol 250 mg/5 mL 100 mL",
        "30 mL           | 120 | mg/5 mL | Paracétamol 120 mg/5 ml ou 250 mg/5 ml",
        "30 mL           | 120 | mg/5 mL | Paracétamol 1.000 mg/5 ml",
        "30 mL           | 120 | mg/5 mL | Paracétamol 250 mg/5 ml (2 flacons)",
        // Review: a rate in any spelling, and any word the closed list does not hold.
        "1 mL IV /s      | 120 | mg/5 mL | -",
        "1 mL IV /sec    | 120 | mg/5 mL | -",
        "10 mL IV horaire | 120 | mg/5 mL | -",
        "10 mL IV hourly | 120 | mg/5 mL | -",
        "10 ml cada hora | 120 | mg/5 mL | -",
        "10 ml toutes les heures | 120 | mg/5 mL | -",
        "10 ml IV en une heure | 120 | mg/5 mL | -",
        "10 ml/kg/min    | 120 | mg/5 mL | -",
        "1 mL (par kg) horaire | 120 | mg/5 mL | -",
        "10 ml x         | 120 | mg/5 mL | -",
        "10 ml et demi   | 120 | mg/5 mL | -",
        "10 ml deux fois | 120 | mg/5 mL | -",
        "10 ml + rinçage | 120 | mg/5 mL | -",
        "10 ml - PO      | 120 | mg/5 mL | -",
        "10 ml /         | 120 | mg/5 mL | -",
        // Review: an amount per kilogram per minute, per hour or per second is a rate, for a mass and a count too.
        "5 mcg/kg/min    | -   | -       | -",
        "5 mcg/kg par minute | - | -     | -",
        "2 mg/kg/h       | -   | -       | -",
        "2 mg/kg per hour | -  | -       | -",
        "2 mg/kg por hora | -  | -       | -",
        "0,1 mg/kg/s     | -   | -       | -",
        "10 /kg/h        | -   | -       | -",
        "1 mL/kg/h       | 120 | mg/5 mL | -",
        "1 mL/kg/min     | 120 | mg/5 mL | -",
        "5 mL si > 7,5 kg par heure | 120 | mg/5 mL | -",
        // A kilogram that is neither a clean qualifier nor a weight condition: never a fixed dose.
        "1 mL/kg (max 20 kg) | 120 | mg/5 mL | -",
        "20 mg (per kg) every 6 hours | - | - | -",
        "20 mg (par kg) x 3 | - | -      | -",
        "15 mg kg par kg | -   | -       | -",
        "1 g (poids en kg) | - | -       | -",
        // Review: an amount to multiply by the weight is a dose per kilogram in words, with a kilogram or without.
        "60 mg × poids (20 kg) | - | -   | -",
        "15 mg x poids 20 kg | - | -     | -",
        "15 mg fois poids 20 kg | - | -  | -",
        "15 mg multiplié par le poids (20 kg) | - | - | -",
        "15 mg x weight 20 kg | - | -    | -",
        "15 mg times the body weight | - | - | -",
        "15 mg multiplicado por el peso | - | - | -",
        "15 mg por peso  | -   | -       | -",
        "15 mg * poids   | -   | -       | -",
        "15 mg x poids   | -   | -       | -",
        "15 mg×poids     | -   | -       | -",
        "1 mL x poids    | 120 | mg/5 mL | -",
        "1 mL x poids (20 kg) | 120 | mg/5 mL | -",
        "2 cp x poids    | 500 | mg      | -",
        "1 g selon le poids en kg | - | - | -",
        "3 mL pour 10 kg | 120 | mg/5 mL | -",
        "500 mg pour 10 kg | - | -       | -",
        "2 cp max 50 kg  | 500 | mg      | -",
        "500 mg 50 kg    | -   | -       | -",
        // A weight condition leaves a volume fixed, and what else it says is still a closed list.
        "5 mL si > 10 kg toutes les heures | 120 | mg/5 mL | -",
        "5 mL si > 10 kg x 3 | 120 | mg/5 mL | -",
        // A kilogram beside another number: per kilogram or a condition, nothing says which.
        "1 mL (par kg) x 3 | 120 | mg/5 mL | -",
        // More than one ingredient, on the item or in the name.
        "10 ml           | 20/120 | mg/5 ml | -",
        "10 ml           | -   | -       | Produit 250 mg/62,5 mg/5 ml",
        // The item's strength is not understood: the name does not stand in for it.
        "10 ml           | 1.000 | mg/5 ml | Paracétamol 120 mg/5 ml",
    })
    void aShapeThatCouldBeReadTooSmallIsNotRead(String dose, String strength, String unit, String orderName) {
        MedicationCatalogItem item = strength == null ? null : item("Paracétamol sirop", strength, unit);
        assertThat(CdsRuleEngine.parseDoseMg(dose, 20d, item, orderName)).isNull();
        assertThat(CdsRuleEngine.parseLabelledDoseMg(dose, 20d, item, orderName)).isNull();
    }

    @Test
    void aDosePerKilogramWithNoWeightOnFileIsNotRead() {
        assertThat(CdsRuleEngine.parseDoseMg("1 mL/kg", null, SYRUP, null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("1 mL par kg", null, SYRUP, null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("15 mg par kg", null, null, null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("5 mcg/kg", 0d, null, null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("1 mL (par kg)", null, SYRUP, null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("3 mL kg", null, SYRUP, null)).isNull();
    }

    /** Review case 1 at the adult rule: 1 mL/kg for 70 kg is 70 mL, 1680 mg, not 1 mL. */
    @Test
    void anAdultDosePerKilogramIsJudgedOnTheWholeVolume() {
        List<CdsCard> cards = evaluate("Paracétamol sirop", SYRUP, "1 mL/kg", "4 fois par jour", noOtherOrder());
        assertThat(summaries(cards)).contains("per administration").contains("1680")
            .contains("is above the adult maximum").contains("6720");
    }

    /** Review case 2 at the adult rule: the name's own strength is read; the item's never stands in for it. */
    @Test
    void theStrengthTheOrderNamesIsTheOneCountedOrTheDoseIsCalledUnread() {
        // No item: 30 mL of 250 mg/5 mL is 1500 mg, three times a day 4500 mg. Both limits speak.
        List<CdsCard> read = evaluate("Paracetamol 250 mg/5 mL (100 mL)", null, "30 mL", "3 fois par jour",
            noOtherOrder());
        assertThat(summaries(read)).contains("per administration").contains("1500")
            .contains("is above the adult maximum").contains("4500");
        // Linked to the 120 mg/5 mL item: 720 mg would pass both limits in silence. It is said to be unread.
        List<CdsCard> inDoubt = evaluate("Paracetamol 250 mg/5 mL (100 mL)", SYRUP, "30 mL", "3 fois par jour",
            noOtherOrder());
        assertThat(inDoubt).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.INFO);
            assertThat(card.summary()).contains("could not be read in mg");
        });
        // A pack volume with nothing to say it is one: the same.
        List<CdsCard> unreadable = evaluate("Paracetamol 250 mg/5 mL 100 mL", SYRUP, "30 mL", "3 fois par jour",
            noOtherOrder());
        assertThat(unreadable).singleElement()
            .satisfies(card -> assertThat(card.summary()).contains("could not be read in mg"));
    }

    // ── The paediatric rule, with a weight ──

    private static MedicationCatalogItem paediatricSyrup() {
        MedicationCatalogItem item = MedicationCatalogItem.builder()
            .nameFr("Paracétamol sirop").genericName("Paracetamol").strength("120").strengthUnit("mg/5 mL")
            .route("PO")
            .pediatricMaxDoseMgPerKg(new java.math.BigDecimal("15"))
            .pediatricMaxDailyMgPerKg(new java.math.BigDecimal("60"))
            .pediatricDoseSource("WHO Pocket Book of Hospital Care for Children 2013")
            .pediatricDoseStatus(com.example.hms.enums.PediatricDoseLimitStatus.APPROVED)
            .build();
        item.setId(UUID.randomUUID());
        return item;
    }

    private static List<CdsCard> evaluateChild(String orderName, MedicationCatalogItem item, String dose,
                                               String frequency, double weightKg) {
        Patient child = Patient.builder().build();
        child.setId(UUID.randomUUID());
        child.setDateOfBirth(LocalDate.now().minusYears(6));
        return new PediatricDoseRule().evaluate(new CdsRuleContext(child, UUID.randomUUID(), orderName, null, null,
            CdsRuleEngine.parseDoseMg(dose, weightKg, item, orderName), item, weightKg, List.of(), List.of(),
            frequency, CdsRuleEngine.parseDoseUnits(dose), LocalDateTime.now().minusDays(1)).withRoute("PO", null));
    }

    /** Review case 1: 1 mL/kg for 20 kg of 120 mg/5 mL is 480 mg, 24 mg/kg, above 15. Read as 1 mL it was 1.2 mg/kg. */
    @Test
    void aChildsVolumePerKilogramIsJudgedAgainstTheMgPerKgLimits() {
        List<CdsCard> cards = evaluateChild("Paracétamol sirop", paediatricSyrup(), "1 mL/kg", "4 fois par jour", 20d);
        assertThat(summaries(cards)).contains("24 mg/kg > 15 mg/kg").contains("96 mg/kg per day");
        // 0.5 mL/kg is 12 mg/kg, 48 mg/kg per day: under both limits, and no ceiling card.
        assertThat(summaries(evaluateChild("Paracétamol sirop", paediatricSyrup(), "0,5 mL/kg", "4 fois par jour", 20d)))
            .doesNotContain("exceeds ceiling").doesNotContain("could not be read");
    }

    /** Review case 2 for a child: the order names 250 mg/5 mL on the 120 mg/5 mL item: unread, never the smaller one. */
    @Test
    void aChildsOrderNamingAnotherStrengthThanItsItemIsCalledUnread() {
        // 10 mL of 250 mg/5 mL is 500 mg, 25 mg/kg; as the item's 120 mg/5 mL it would read 12 mg/kg and pass.
        List<CdsCard> cards = evaluateChild("Paracetamol 250 mg/5 mL (100 mL)", paediatricSyrup(), "10 mL",
            "4 fois par jour", 20d);
        assertThat(summaries(cards)).contains("could not be read in mg").doesNotContain("exceeds ceiling");
        // A plain volume of the item's own syrup is judged: 15 mL is 360 mg, 18 mg/kg.
        assertThat(summaries(evaluateChild("Paracétamol sirop", paediatricSyrup(), "15 mL", "4 fois par jour", 20d)))
            .contains("18 mg/kg > 15 mg/kg");
    }

    // ── Review: an unlinked order that names its strength is still judged by the dose limits ──

    /**
     * A free-typed « Paracétamol 500 mg », in tablets, matches several items and links none: the engine reads the
     * count with no item (CdsRuleEngineTest), from the 500 mg the name states, and the item kept for its limits
     * is a 1 g tablet. The adult limits and the child's absolute maximum fire as they did.
     */
    @Test
    void anUnlinkedOrderThatNamesItsStrengthIsStillJudgedByTheDoseLimits() {
        MedicationCatalogItem kept = item("Paracétamol", "1", "g");
        // 3 tablets of 500 mg is 1500 mg a dose, six times a day 9000 mg.
        Double adultDose = CdsRuleEngine.parseDoseMg("3 cp", 70d, null, "Paracétamol 500 mg");
        assertThat(adultDose).isEqualTo(1500.0);
        List<CdsCard> adultCards = rule.evaluate(new CdsRuleContext(adult(), UUID.randomUUID(), "Paracétamol 500 mg",
            null, null, adultDose, kept, 70d, List.of(), List.of(), "6 fois par jour",
            CdsRuleEngine.parseDoseUnits("3 cp"), null, null, noOtherOrder()).withRoute("PO", null));
        assertThat(summaries(adultCards)).contains("per administration").contains("1500")
            .contains("is above the adult maximum").contains("9000").doesNotContain("could not be read");

        MedicationCatalogItem limits = paediatricSyrup();
        limits.setNameFr("Paracétamol");
        limits.setStrength("1");
        limits.setStrengthUnit("g");
        limits.setPediatricMaxDailyMg(new java.math.BigDecimal("2000"));
        Patient child = Patient.builder().build();
        child.setId(UUID.randomUUID());
        child.setDateOfBirth(LocalDate.now().minusYears(6));
        // 2 tablets of 500 mg four times a day is 4000 mg, above the absolute 2000 mg a day.
        Double childDose = CdsRuleEngine.parseDoseMg("2 cp", 20d, null, "Paracétamol 500 mg");
        assertThat(childDose).isEqualTo(1000.0);
        List<CdsCard> childCards = new PediatricDoseRule().evaluate(new CdsRuleContext(child, UUID.randomUUID(),
            "Paracétamol 500 mg", null, null, childDose, limits, 20d, List.of(), List.of(), "4 fois par jour",
            CdsRuleEngine.parseDoseUnits("2 cp"), LocalDateTime.now().minusDays(1)).withRoute("PO", null));
        assertThat(childCards).anyMatch(c -> Boolean.TRUE.equals(c.hardStop())
            && c.indicator() == CdsCard.Indicator.CRITICAL);
        // A name that states no strength leaves the count unread: no limit is judged on a guess.
        assertThat(CdsRuleEngine.parseDoseMg("2 cp", 20d, null, "Paracétamol")).isNull();
    }

    // ── Review: what may follow a volume is a closed list, so a new wording fails closed ──

    /** Words nobody listed, in any language and any place after the volume: the dose is unknown by construction. */
    @ParameterizedTest(name = "10 mL then \"{0}\" is not read")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "zzz", "PO zzz", "zzz PO", "de sirop rapidement", "bolus", "stat", "lentement", "en 30 minutes", "q6h",
        "tid", "chaque heure", "every hour", "cada hora", "/zzz", "par zzz", "per zzz", "por zzz", "PO/", "²",
        "½", "x", "×", "encore", "puis", "then", "luego", "bis", "au total", "max", "minimum", "à volonté"})
    void aVolumeFollowedByAWordOutsideTheClosedListIsNotRead(String after) {
        assertThat(CdsRuleEngine.parseDoseMg("10 mL " + after, 20d, SYRUP, null)).as(after).isNull();
        assertThat(CdsRuleEngine.isAllOfTheVolume(" " + after)).as(after).isFalse();
    }

    /** Every entry of the closed list is read, alone and in capitals; the list holds no digit and no rate. */
    @Test
    void theClosedListIsReadAndHoldsNoNumberAndNoRate() {
        for (String allowed : CdsRuleEngine.AFTER_A_WHOLE_VOLUME) {
            assertThat(CdsRuleEngine.parseDoseMg("10 mL " + allowed, 20d, SYRUP, null)).as(allowed).isEqualTo(240.0);
            assertThat(CdsRuleEngine.isAllOfTheVolume(allowed.toUpperCase(java.util.Locale.ROOT))).as(allowed).isTrue();
            assertThat(allowed).as("no number, no kilogram, no time unit in the list")
                .doesNotContainPattern("\\d")
                .doesNotContainPattern("(^| )(kg|kilo\\p{L}*|h|hr|heures?|hours?|horas?|min\\p{L}*|mn|s|sec\\p{L}*|seg\\p{L}*)( |$)");
            assertThat(allowed.split(" ").length).as("an entry longer than the reader looks for").isLessThanOrEqualTo(4);
        }
    }

    /** A mass with no kilogram reads as it did: the kilogram rule changes nothing else. */
    @Test
    void aMassWithNoKilogramReadsAsItDid() {
        assertThat(CdsRuleEngine.parseDoseMg("500 mg", 20d, null, null)).isEqualTo(500.0);
        assertThat(CdsRuleEngine.parseDoseMg("500 mg x 2", 20d, null, null)).isEqualTo(500.0);
        // A weight stated beside the amount, with no multiplication, is no dose per kilogram.
        assertThat(CdsRuleEngine.parseDoseMg("300 mg (poids 20 kg)", 20d, null, null)).isEqualTo(300.0);
        assertThat(CdsRuleEngine.parseDoseMg("300 mg, poids 20 kg", 20d, null, null)).isEqualTo(300.0);
        assertThat(CdsRuleEngine.parseDoseMg("500 mg x 3 par jour", 20d, null, null)).isEqualTo(500.0);
        assertThat(CdsRuleEngine.parseDoseMg("500 mg toutes les 6 heures", 20d, null, null)).isEqualTo(500.0);
        assertThat(CdsRuleEngine.parseDoseMg("1 g IV", 20d, null, null)).isEqualTo(1000.0);
        assertThat(CdsRuleEngine.parseDoseMg("15 mg/kg toutes les 6 heures", 20d, null, null)).isEqualTo(300.0);
        assertThat(CdsRuleEngine.parseDoseMg(null, 20d, null, null)).isNull();
    }

    /** Review: « Paracétamol 500 mg », "2 cp si > 50 kg" every 4 hours is 1000 mg six times, above the adult maximum. */
    @Test
    void aDoseForAWeightConditionIsStillJudgedByTheAdultLimit() {
        MedicationCatalogItem tablet = item("Paracétamol", "500", "mg");
        List<CdsCard> cards = evaluate("Paracétamol 500 mg", tablet, "2 cp si > 50 kg", "toutes les 4 heures",
            noOtherOrder());
        assertThat(summaries(cards)).contains("is above the adult maximum").contains("6000")
            .doesNotContain("could not be read");
    }

    /** The condition words are a closed list: a number of kilograms nothing introduces is no condition. */
    @Test
    void aWeightConditionNeedsAWordOfTheListThenANumberThenTheKilogram() {
        assertThat(CdsRuleEngine.withoutWeightConditions(" si > 50 kg")).isBlank();
        assertThat(CdsRuleEngine.withoutWeightConditions(" PO (poids > 35 kg) le soir")).isEqualTo(" po le soir");
        assertThat(CdsRuleEngine.withoutWeightConditions(" max 20 kg")).contains("kg");
        assertThat(CdsRuleEngine.withoutWeightConditions(" si kg")).contains("kg");
        assertThat(CdsRuleEngine.withoutWeightConditions(" (par kg)")).contains("kg");
        for (String word : CdsRuleEngine.WEIGHT_CONDITION_WORDS) {
            assertThat(CdsRuleEngine.parseDoseMg("500 mg " + word + " 50 kg", 20d, null, null)).as(word).isEqualTo(500.0);
            assertThat(word).as("no number and no kilogram in the list").doesNotContainPattern("\\d|kg|kilo");
            assertThat(word.split(" ").length).isLessThanOrEqualTo(3);
        }
    }
}
