package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.enums.InteractionSeverity;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.repository.DrugInteractionRepository;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DrugDrugInteractionRuleTest {

    private final DrugInteractionRepository repo = mock(DrugInteractionRepository.class);
    private final DrugDrugInteractionRule rule = new DrugDrugInteractionRule(repo);

    private static CdsRuleContext contextWith(String proposedRx, String... activeRxnorms) {
        return new CdsRuleContext(
            null, UUID.randomUUID(),
            "Drug X", null, proposedRx, null,
            null, null,
            List.of(), Arrays.asList(activeRxnorms)
        );
    }

    @Test
    void emitsCriticalCardForContraindicatedPair() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("2551").drug1Name("clarithromycin")
            .drug2Code("36567").drug2Name("simvastatin")
            .severity(InteractionSeverity.CONTRAINDICATED)
            .description("CYP3A4 inhibition raises rhabdomyolysis risk.")
            .recommendation("Switch macrolide.")
            .active(true)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));

        List<CdsCard> cards = rule.evaluate(contextWith("36567", "2551"));

        assertThat(cards).hasSize(1);
        CdsCard card = cards.get(0);
        assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.CRITICAL);
        assertThat(card.summary())
            .contains("clarithromycin")
            .contains("simvastatin")
            .contains("contraindicated");
        assertThat(card.detail()).contains("Switch macrolide");
    }

    @Test
    void emitsWarningCardForModerateSeverity() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("29046").drug1Name("lisinopril")
            .drug2Code("9997").drug2Name("spironolactone")
            .severity(InteractionSeverity.MODERATE)
            .active(true)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));

        List<CdsCard> cards = rule.evaluate(contextWith("29046", "9997"));

        assertThat(cards).hasSize(1);
        assertThat(cards.get(0).indicator()).isEqualTo(CdsCard.Indicator.WARNING);
    }

    @Test
    void silentWhenProposedRxnormMissing() {
        assertThat(rule.evaluate(contextWith(null, "11289"))).isEmpty();
    }

    @Test
    void silentWhenNoActivePrescriptions() {
        assertThat(rule.evaluate(contextWith("11289"))).isEmpty();
    }

    @Test
    void skipsBlankAndIdenticalRxnorms() {
        when(repo.findByActiveTrue()).thenReturn(List.of(DrugInteraction.builder()
            .drug1Code("11289").drug1Name("warfarin").drug2Code("1191").drug2Name("aspirin")
            .severity(InteractionSeverity.MAJOR).active(true).build()));

        assertThat(rule.evaluate(contextWith("11289", "", null, "11289"))).isEmpty();
    }

    @Test
    void deduplicatesRepeatedPair() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("11289").drug1Name("warfarin")
            .drug2Code("1191").drug2Name("aspirin")
            .severity(InteractionSeverity.MAJOR)
            .active(true)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));

        // Patient on aspirin twice (current + carry-over) — pair seen
        // once, only one card.
        List<CdsCard> cards = rule.evaluate(contextWith("11289", "1191", "1191"));

        assertThat(cards).hasSize(1);
    }

    @Test
    void inactiveInteractionRowIsIgnored() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("11289").drug1Name("warfarin")
            .drug2Code("1191").drug2Name("aspirin")
            .severity(InteractionSeverity.MAJOR)
            .active(false)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));

        assertThat(rule.evaluate(contextWith("11289", "1191"))).isEmpty();
    }

    /** QA D1523: an interaction with a draft is warned about, and the card says the other order is not signed yet. */
    @Test
    void anInteractionWithADraftNamesItsStatus() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("11289").drug1Name("warfarin")
            .drug2Code("1191").drug2Name("aspirin")
            .severity(InteractionSeverity.MODERATE)
            .active(true)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));
        com.example.hms.model.Prescription draft = com.example.hms.model.Prescription.builder()
            .medicationName("Aspirin").status(com.example.hms.enums.PrescriptionStatus.DRAFT).build();
        com.example.hms.model.Prescription signed = com.example.hms.model.Prescription.builder()
            .medicationName("Aspirin").status(com.example.hms.enums.PrescriptionStatus.SIGNED).build();

        List<CdsCard> withDraft = rule.evaluate(new CdsRuleContext(null, UUID.randomUUID(), "Warfarin", null,
            "11289", null, null, null, List.of(draft), List.of("1191")));
        assertThat(withDraft).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.WARNING);
            assertThat(card.detail()).contains("not signed yet");
        });

        // The same drug also signed: the card is about the order in force, with no "not signed" sentence.
        List<CdsCard> withSigned = rule.evaluate(new CdsRuleContext(null, UUID.randomUUID(), "Warfarin", null,
            "11289", null, null, null, List.of(draft, signed), List.of("1191", "1191")));
        assertThat(withSigned).singleElement()
            .satisfies(card -> assertThat(String.valueOf(card.detail())).doesNotContain("not signed yet"));

        // An abandoned draft (past the duplicate check's look-back) is not an order the patient may soon be on.
        com.example.hms.model.Prescription abandoned = com.example.hms.model.Prescription.builder()
            .medicationName("Aspirin").status(com.example.hms.enums.PrescriptionStatus.DRAFT).build();
        abandoned.setCreatedAt(java.time.LocalDateTime.now().minus(DuplicateMedicationOrderRule.LOOKBACK).minusDays(1));
        assertThat(rule.evaluate(new CdsRuleContext(null, UUID.randomUUID(), "Warfarin", null,
            "11289", null, null, null, List.of(abandoned), List.of("1191")))).isEmpty();
    }

    @Test
    void hasStableId() {
        assertThat(rule.id()).isEqualTo("drug-drug-interaction");
    }

    /** QA D887: the seeded advice reaches a French prescriber in French, on the CDS card too. */
    @Test
    @org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
    void theSeededAdviceIsInTheReadersLanguage_D887() {
        DrugInteraction di = DrugInteraction.builder()
            .drug1Code("2551").drug1Name("clarithromycin")
            .drug2Code("36567").drug2Name("simvastatin")
            .severity(InteractionSeverity.CONTRAINDICATED)
            .description("Simvastatin + clarithromycin: CYP3A4 inhibition raises rhabdomyolysis risk.")
            .recommendation("Switch macrolide (azithromycin) or hold statin during the antibiotic course.")
            .active(true)
            .build();
        when(repo.findByActiveTrue()).thenReturn(List.of(di));
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);

        List<CdsCard> cards = rule.evaluate(contextWith("36567", "2551"));

        assertThat(cards.get(0).detail())
            .contains("l’inhibition du CYP3A4 augmente le risque de rhabdomyolyse")
            .contains("Changer de macrolide (azithromycine)")
            .doesNotContain("Switch macrolide");
    }

    private static DrugInteraction warfarinIbuprofen() {
        return DrugInteraction.builder().drug1Code("11289").drug1Name("warfarin").drug2Code("5640").drug2Name("ibuprofen")
            .severity(InteractionSeverity.MAJOR).active(true).build();
    }

    private static com.example.hms.model.Prescription dispensed(String name, int daysAgo, String duration) {
        com.example.hms.model.Prescription order = com.example.hms.model.Prescription.builder().medicationName(name)
            .status(com.example.hms.enums.PrescriptionStatus.DISPENSED).duration(duration).build();
        order.setCreatedAt(java.time.LocalDateTime.now().minusDays(daysAgo));
        return order;
    }

    private List<CdsCard> proposeWarfarineBeside(com.example.hms.model.Prescription other) {
        return rule.evaluate(new CdsRuleContext(null, UUID.randomUUID(), "Warfarine 5 mg", null, null, null, null, null,
            List.of(other), Arrays.asList((String) null)));
    }

    /** QA R117-D-01: neither medicine has a code, as none registered on the catalogue screen has. */
    @Test
    void medicinesWithNoCodeInteractByTheirNames() {
        when(repo.findByActiveTrue()).thenReturn(List.of(warfarinIbuprofen()));

        assertThat(proposeWarfarineBeside(dispensed("Ibuprofène 400 mg", 1, "5 jours"))).singleElement()
            .satisfies(card -> assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.CRITICAL));
        assertThat(proposeWarfarineBeside(dispensed("Paracétamol 500 mg", 1, "5 jours"))).isEmpty();
    }

    @Test
    void theItemOfTheOtherOrderNamesItsDrug() {
        when(repo.findByActiveTrue()).thenReturn(List.of(warfarinIbuprofen()));
        com.example.hms.model.medication.MedicationCatalogItem item = com.example.hms.model.medication.MedicationCatalogItem
            .builder().nameFr("Marque X").genericName("Ibuprofène").build();

        assertThat(rule.evaluate(new CdsRuleContext(null, UUID.randomUUID(), "Warfarine 5 mg", null, null, null, null, null,
            List.of(dispensed("Marque X", 1, null)), Arrays.asList((String) null), null, null, null, null, null, null,
            List.of(item)))).hasSize(1);
    }

    /** A dispensed course keeps its status for ever: one long over must not hold each later order. */
    @Test
    void aCourseLongOverIsNotNamed_butARecentOrOpenEndedOneIs() {
        when(repo.findByActiveTrue()).thenReturn(List.of(warfarinIbuprofen()));

        assertThat(proposeWarfarineBeside(dispensed("Ibuprofène 400 mg", 300, "5 jours"))).isEmpty();
        assertThat(proposeWarfarineBeside(dispensed("Ibuprofène 400 mg", 20, "5 jours"))).hasSize(1);
        assertThat(proposeWarfarineBeside(dispensed("Ibuprofène 400 mg", 300, null))).hasSize(1);
        com.example.hms.model.Prescription refillable = dispensed("Ibuprofène 400 mg", 300, "5 jours");
        refillable.setRefillsRemaining(1);
        assertThat(proposeWarfarineBeside(refillable)).hasSize(1);
        // The last refill, released on the same order: waiting at the pharmacy, then dispensed last week.
        com.example.hms.model.Prescription released = dispensed("Ibuprofène 400 mg", 300, "5 jours");
        released.setRefillsRemaining(0);
        released.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        released.setUpdatedAt(java.time.LocalDateTime.now().minusDays(1));
        assertThat(proposeWarfarineBeside(released)).hasSize(1);
        released.setStatus(com.example.hms.enums.PrescriptionStatus.DISPENSED);
        released.setUpdatedAt(java.time.LocalDateTime.now().minusDays(7));
        assertThat(proposeWarfarineBeside(released)).hasSize(1);
    }
}
