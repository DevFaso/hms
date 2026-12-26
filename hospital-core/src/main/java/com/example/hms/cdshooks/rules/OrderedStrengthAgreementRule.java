package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsSuggestion;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsSuggestionAction;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.pharmacy.DispenseVerificationService;
import com.example.hms.service.pharmacy.OrderedDrugIdentity;
import com.example.hms.service.pharmacy.ProductStrength;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Owner decision 2026-12-24: the name an order is written with states one strength and its catalogue item another
 * (« Paracétamol 1 g » on the 500 mg tablet, « 250 mg/5 mL » on the 120 mg/5 mL syrup). Neither wins. The dose
 * checks cannot say which product is meant, so they stay silent ({@code CdsRuleEngine.parseDoseMg} reads no dose
 * that depends on the strength); a silent check and a general note were all the prescriber saw.
 *
 * <p>This card names both strengths and is a hard stop ({@code CdsCard.hardStop}): the prescription service
 * refuses to save or sign the order, whatever the override, as it does for a dose above an absolute maximum. No
 * reason passes it. The prescriber corrects the name, chooses the right catalogue item, or writes the order
 * without a catalogue item; the card is gone on the next check and the dose is read again.
 *
 * <p>What counts as a contradiction is {@link ProductStrength#disagreement}: only two strengths read in full that
 * nothing reconciles; any doubt leaves the order alone. An order whose item stands for products it is not linked
 * to ({@link CdsRuleContext#productIdentified}) is left alone too: that item is not the ordered product. Source:
 * ISMP, guidance on conflicting instructions within a prescription (the order is clarified with the prescriber
 * before it is processed).
 */
@Component
@ProvisionalRule(ClinicalRuleSetKey.ORDERED_STRENGTH_AGREEMENT)
public class OrderedStrengthAgreementRule implements CdsRule {

    private static final String ID = "ordered-strength-agreement";
    private static final String SOURCE_LABEL = "HMS Strength Check";
    /** The start of every uuid of this rule's cards: how a caller tells the card from any other hard stop. */
    public static final String CARD_UUID_PREFIX = ID + ":";

    /** Whether {@code card} is this rule's. */
    public static boolean isCard(CdsCard card) {
        return card != null && card.uuid() != null && card.uuid().startsWith(CARD_UUID_PREFIX);
    }

    /** Card wording in the caller's language; English when built outside Spring. */
    private CdsCardText text = CdsCardText.ENGLISH;

    @Autowired(required = false)
    public void setCardText(CdsCardText text) {
        this.text = text;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<CdsCard> evaluate(CdsRuleContext context) {
        MedicationCatalogItem item = context.proposedCatalogItem();
        String typed = context.proposedMedicationName();
        // Another drug altogether is the identity check's card; comparing its strength says nothing.
        if (item == null || !context.productIdentified() || OrderedDrugIdentity.contradicts(typed, item)) {
            return List.of();
        }
        Optional<ProductStrength.Disagreement> conflict = ProductStrength.disagreement(typed, item);
        if (conflict.isEmpty()) {
            return List.of();
        }
        String named = conflict.get().named();
        String ofItem = conflict.get().ofItem();
        return List.of(new CdsCard(
            text.get("cds.orderedStrength.summary",
                "The name states {0}, the catalogue item {1}", named, ofItem),
            text.get("cds.orderedStrength.detail",
                "The medication name and its catalogue item state two different strengths, and nothing says "
                    + "which one is meant, so the dose is not checked. Use the catalogue item’s strength, choose "
                    + "another catalogue item, or prescribe without a catalogue item: the dose is checked again "
                    + "at once.",
                named, ofItem),
            CdsCard.Indicator.CRITICAL,
            new Source(text.get("cds.source.orderedStrength", SOURCE_LABEL), null, null),
            null, waysOut(item, ofItem), "at-most-one", CARD_UUID_PREFIX + UUID.randomUUID(), Boolean.TRUE));
    }

    /** The suggestion that rewrites the order to the catalogue item: its resource names the item and its text. */
    public static final String USE_ITEM_STRENGTH = "use-item-strength";
    /** The suggestion that opens the catalogue on the same medicine: its resource holds the words to search. */
    public static final String CHOOSE_OTHER_ITEM = "choose-other-item";
    /** The suggestion that writes the order without a catalogue item, under its typed name. */
    public static final String WITHOUT_CATALOGUE_ITEM = "without-catalogue-item";

    /**
     * The fix, inside the alert, one step each: a block with no immediate way out delays care and invites
     * workarounds. The third way keeps a product the catalogue does not hold prescribable; it is not offered for
     * a controlled item, whose link carries its safeguards.
     */
    private List<CdsSuggestion> waysOut(MedicationCatalogItem item, String ofItem) {
        String product = DispenseVerificationService.describeProduct(item);
        java.util.Map<String, String> theItem = new java.util.LinkedHashMap<>();
        if (item.getId() != null) {
            theItem.put("medicationCatalogItemId", item.getId().toString());
        }
        theItem.put("medicationName", product);
        List<CdsSuggestion> ways = new java.util.ArrayList<>();
        ways.add(new CdsSuggestion(
            text.get("cds.orderedStrength.action.useItem", "Use the catalogue item’s strength ({0})", ofItem),
            USE_ITEM_STRENGTH, null,
            List.of(new CdsSuggestionAction("update", product, theItem))));
        ways.add(new CdsSuggestion(
            text.get("cds.orderedStrength.action.chooseItem", "Choose another catalogue item"),
            CHOOSE_OTHER_ITEM, null,
            List.of(new CdsSuggestionAction("update", null,
                java.util.Map.of("search", item.getGenericName() == null || item.getGenericName().isBlank()
                    ? DispenseVerificationService.describe(item) : item.getGenericName().trim())))));
        if (!item.isControlled()) {
            ways.add(new CdsSuggestion(
                text.get("cds.orderedStrength.action.noItem", "Prescribe without a catalogue item"),
                WITHOUT_CATALOGUE_ITEM, null, List.of()));
        }
        return List.copyOf(ways);
    }
}
