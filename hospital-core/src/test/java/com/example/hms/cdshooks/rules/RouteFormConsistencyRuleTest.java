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
        "PO, TABLET",
        "SL, Comprimé",
        "PO, SYRUP",
        "PR, SUPPOSITORY",
        // Not judged: a form that names no way of giving it, or more than one.
        "PO, CREAM",
        "IV, SUSPENSION",
        "PO, DROPS",
        "PO, Ampoule buvable",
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

    @Test
    void theCardNamesTheRoutesTheFormIsGivenBy() {
        CdsCard card = rule.evaluate(order("Morphine 10 mg/mL", "PO", "INJECTION")).get(0);

        assertThat(card.detail()).contains("IM, IV, SC");
    }
}
