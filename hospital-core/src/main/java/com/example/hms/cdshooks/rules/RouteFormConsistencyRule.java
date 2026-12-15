package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.emar.MedicationRoutes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * QA R101-02: the ordered route must be one the product's form can be given by. An injectable ordered by
 * mouth was saved, signed, verified and dispensed, and only stopped at the bedside ("right route").
 *
 * <p>The card is CRITICAL and can be passed: the order is saved only with the override ticked and a reason
 * (the rule of every critical card, {@code PrescriptionServiceImpl.requireOverrideReasonForCritical}), and
 * the reason is stored on the order for the signer, the pharmacist and the chart. It is re-computed at the
 * signature, which shows it again. Never a hard stop: an injectable solution is sometimes given by mouth on
 * purpose, and the prescriber says so.
 *
 * <p>Only what the order states is judged: its route ({@link OrderedRoute}) against the form of the
 * catalogue product it names. A free-text order, a typed name that matches several products (nobody chose
 * the one whose form would be read), an unknown route, or a form that names no way of giving it (a cream,
 * drops) or more than one is not judged.
 *
 * <p>At the signature, a mismatch with no reason on the order (a draft saved before this rule, or before
 * the product's form changed) is signed only with a reason given then: the signature marks the card
 * ({@link #isCard}, {@code CdsCard.reasonAtSignature}). Source: the "right route" of the rights of medication
 * administration; WHO, Medication Without Harm (2017).
 */
@Component
@ProvisionalRule(ClinicalRuleSetKey.ROUTE_FORM_CONSISTENCY)
public class RouteFormConsistencyRule implements CdsRule {

    private static final String ID = "route-form-consistency";
    private static final String SOURCE_LABEL = "HMS Route Check";
    /** What the card's {@code uuid} starts with: how the signature tells this card from the others. */
    private static final String CARD_UUID_PREFIX = ID + ":";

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
        OrderedRoute route = context.proposedRoute();
        OrderedRoute.FormFamily family = route == null || !route.formIdentified() ? null : route.contradictedFamily();
        if (family == null) {
            return List.of();
        }
        String medicine = context.proposedMedicationName() == null ? "" : context.proposedMedicationName().trim();
        String ordered = MedicationRoutes.label(route.written());
        String summary = switch (family) {
            case INJECTED -> text.get("cds.routeForm.injected.summary",
                "{0} is an injectable form: the ordered route ({1}) does not fit it", medicine, ordered);
            case SWALLOWED -> text.get("cds.routeForm.swallowed.summary",
                "{0} is a form taken by mouth: the ordered route ({1}) does not fit it", medicine, ordered);
            case RECTAL -> text.get("cds.routeForm.rectal.summary",
                "{0} is a rectal form: the ordered route ({1}) does not fit it", medicine, ordered);
        };
        String detail = text.get("cds.routeForm.detail",
            "Choose a route this form is given by ({0}), or keep this route and state why it is intended.",
            String.join(", ", family.routes().stream().sorted().toList()));
        return List.of(new CdsCard(summary, detail, CdsCard.Indicator.CRITICAL,
            new Source(text.get("cds.source.routeForm", SOURCE_LABEL), null, null),
            null, null, null, CARD_UUID_PREFIX + UUID.randomUUID()));
    }
}
