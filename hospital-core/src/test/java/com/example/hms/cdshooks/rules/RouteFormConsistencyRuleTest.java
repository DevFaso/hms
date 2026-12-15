package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R101-02: an ordered route the product's form cannot be given by is a critical card (passed only with a
 * reason, as every critical card); a route that fits, or a form or route nobody can read, raises nothing.
 */
class RouteFormConsistencyRuleTest {

    private final RouteFormConsistencyRule rule = new RouteFormConsistencyRule();

    private static CdsRuleContext order(String name, String route, String form) {
        return new CdsRuleContext(null, UUID.randomUUID(), name, null, null, null, null, null,
            List.of(), List.of()).withRoute(route, form);
    }

    @ParameterizedTest(name = "{1} ordered {0}: critical")
    @CsvSource({
        "PO, INJECTION",
        "Orale (PO), Solution injectable",
        "ORAL, injectable",
        "PR, Ampoule",
        "IV, TABLET",
        "IM, Comprimé pelliculé",
        "SC, Gélule",
        "IV, SYRUP",
        "PO, SUPPOSITORY",
        "IV, Suppositoire",
        "PO, Solución inyectable",
        // What the form says about its route wins over the kind of product.
        "IV, Ampoule buvable",
        "PO, Comprimé pour solution injectable",
        "PO, Poudre pour solution injectable",
        "IV, Solution buvable",
        "PO, Capsule rectale",
        // Review of #1671 round 3: a subcutaneous injectable is injected, not a skin form.
        "PO, Solution injectable sous-cutanée",
        "PO, Stylo prérempli sous-cutané",
    })
    void aRouteTheFormCannotBeGivenByIsCritical(String route, String form) {
        List<CdsCard> cards = rule.evaluate(order("Morphine 10 mg/mL", route, form));

        assertThat(cards).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.CRITICAL);
            assertThat(card.summary()).contains("Morphine 10 mg/mL");
            // Passed with a reason, never a hard stop: an injectable is sometimes given by mouth on purpose.
            assertThat(card.blocksOverride()).isFalse();
        });
    }

    @ParameterizedTest(name = "{1} ordered {0}: no card")
    @CsvSource(nullValues = "none", value = {
        "IV, INJECTION",
        "IM, Solution injectable",
        "SC, INJECTION",
        "SC, Solution injectable sous-cutanée",
        "PO, TABLET",
        "SL, Comprimé",
        "PO, SYRUP",
        "PR, SUPPOSITORY",
        // Not judged: a form that names no way of giving it, or more than one.
        "PO, CREAM",
        "IV, SUSPENSION",
        "PO, DROPS",
        "PO, Ampoule buvable",
        "IV, Comprimé pour solution injectable",
        "PR, Capsule rectale",
        // Not judged: the form states a route no family covers (review of #1671).
        "INH, Capsule for inhalation",
        "PO, Capsule for inhalation",
        "INH, Gélule pour inhalation",
        "PO, INHALER",
        "PV, Comprimé vaginal",
        "PO, Vaginal tablet",
        "PO, Capsule ophtalmique",
        "PO, Ophthalmic ampoule",
        "IV, Comprimé pour solution cutanée",
        "INH, Solution for injection or inhalation",
        // Not judged: two stated routes.
        "PO, Solution injectable ou buvable",
        // Not judged: nothing to compare.
        "PO, none",
        "none, INJECTION",
        "par la sonde, INJECTION",
    })
    void aRouteThatFitsOrCannotBeReadRaisesNothing(String route, String form) {
        assertThat(rule.evaluate(order("Morphine 10 mg/mL", route, form))).isEmpty();
    }

    /**
     * The order as the prescription service judges it (creation, edit and signature): the route the order
     * states against the form of the catalogue product it names, through the engine.
     */
    @Test
    void theEngineJudgesTheOrderedRouteAgainstTheCatalogueProductsForm() {
        com.example.hms.repository.PrescriptionRepository prescriptions =
            org.mockito.Mockito.mock(com.example.hms.repository.PrescriptionRepository.class);
        CdsRuleEngine engine = new CdsRuleEngine(List.of(rule), prescriptions,
            org.mockito.Mockito.mock(com.example.hms.repository.MedicationCatalogItemRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.PatientVitalSignRepository.class));
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.medication.MedicationCatalogItem morphine =
            new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setNameFr("Morphine 10 mg/mL");
        morphine.setGenericName("Morphine");
        morphine.setForm("INJECTION");
        UUID hospitalId = UUID.randomUUID();

        assertThat(engine.evaluateProposedPrescription(patient, hospitalId, "Morphine 10 mg/mL", null, "10 mg",
            morphine, null, "PO"))
            .extracting(CdsCard::indicator).containsExactly(CdsCard.Indicator.CRITICAL);
        assertThat(engine.evaluateProposedPrescription(patient, hospitalId, "Morphine 10 mg/mL", null, "10 mg",
            morphine, null, "IV")).isEmpty();
    }

    /**
     * Review of #1671: a typed name that matches a tablet and an injection links neither; the item the dose
     * rules keep (the strictest) is not the ordered product, and its form raises no route card.
     */
    @Test
    void aFormOfOneOfSeveralProductsATypedNameMatchesIsNotJudged() {
        CdsRuleEngine engine = new CdsRuleEngine(List.of(rule),
            org.mockito.Mockito.mock(com.example.hms.repository.PrescriptionRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.MedicationCatalogItemRepository.class),
            org.mockito.Mockito.mock(com.example.hms.repository.PatientVitalSignRepository.class));
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.medication.MedicationCatalogItem injection =
            new com.example.hms.model.medication.MedicationCatalogItem();
        injection.setNameFr("Paracétamol");
        injection.setGenericName("Paracetamol");
        injection.setForm("INJECTION");
        CdsRuleEngine.ProposedOrder linked = new CdsRuleEngine.ProposedOrder("Paracétamol", null, "500 mg", null,
            injection, null, null, "PO", "INJECTION", false, false);
        CdsRuleEngine.ProposedOrder oneOfSeveral = new CdsRuleEngine.ProposedOrder("Paracétamol", null, "500 mg", null,
            injection, null, null, "PO", "INJECTION", false, true);

        assertThat(engine.evaluateProposedPrescription(patient, UUID.randomUUID(), linked)).hasSize(1);
        assertThat(engine.evaluateProposedPrescription(patient, UUID.randomUUID(), oneOfSeveral)).isEmpty();
    }

    /** The signature tells this rule's card from the others, to ask its reason when the order has none. */
    @Test
    void theCardIsRecognisedAsTheRoutesCard() {
        CdsCard card = rule.evaluate(order("Morphine 10 mg/mL", "PO", "INJECTION")).get(0);

        assertThat(RouteFormConsistencyRule.isCard(card)).isTrue();
        assertThat(card.needsReasonAtSignature()).isFalse();
        assertThat(card.heldAtSignature().needsReasonAtSignature()).isTrue();
        assertThat(RouteFormConsistencyRule.isCard(card.withUuid(UUID.randomUUID().toString()))).isFalse();
    }

    @Test
    void theCardNamesTheRoutesTheFormIsGivenBy() {
        CdsCard card = rule.evaluate(order("Morphine 10 mg/mL", "PO", "INJECTION")).get(0);

        assertThat(card.detail()).contains("IM, IV, SC");
    }
}
