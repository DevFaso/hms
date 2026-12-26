package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.service.clinicalrules.ClinicalOverrideReason;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Provisional rule (platform decision of 2026-12-23, QA r115): an act under sedation, regional or general anaesthesia,
 * or a surgical act, starts with a recorded consent, or with the reason it starts without one (an emergency, a patient
 * who cannot consent). Every other act starts as before.
 *
 * <p>The kind of anaesthesia and the category are typed, not picked. Anaesthesia counts unless what was typed names
 * only a local one; an act asked for with anaesthesia and no kind named counts. An act is surgical when its category
 * or its name says so.
 */
@ProvisionalRule(ClinicalRuleSetKey.PROCEDURE_CONSENT_TO_START)
public final class ProcedureConsentToStart {

    /** Words of a kind of anaesthesia wider than a local one (FR, EN, ES), accents folded. */
    private static final List<String> WIDER_THAN_LOCAL = List.of("general", "region", "rachi", "peridural", "epidural",
        "spinal", "raquid", "sedat", "bloc", "block", "bloqueo");
    /** Stems of « surgery » (FR, EN, ES), accents folded. */
    private static final List<String> SURGERY = List.of("chirurg", "surg", "quirurg", "cirug", "operatoire");

    private ProcedureConsentToStart() {
    }

    /** Whether this act needs a recorded consent, or a reason, to start. */
    public static boolean appliesTo(ProcedureOrder order) {
        return Boolean.TRUE.equals(order.getRequiresSedation())
            || (Boolean.TRUE.equals(order.getRequiresAnesthesia()) && !onlyLocal(order.getAnesthesiaType()))
            || Stream.of(order.getProcedureCategory(), order.getProcedureName())
                .map(ProcedureConsentToStart::folded).anyMatch(text -> SURGERY.stream().anyMatch(text::contains));
    }

    /**
     * Refuses a start with neither. The reason to keep on the order, or null when the act has its consent or needs
     * none (a reason sent then is not kept: it explains nothing).
     */
    public static String requireConsentOrReason(ProcedureOrder order, boolean consentRecorded, String reason) {
        if (consentRecorded || !appliesTo(order)) {
            return null;
        }
        if (!ClinicalOverrideReason.isSufficient(reason)) {
            throw new FieldBusinessException("startWithoutConsentReason", "procedureOrder.start.consentOrReason");
        }
        return ClinicalOverrideReason.trim(reason);
    }

    private static boolean onlyLocal(String anaesthesia) {
        String text = folded(anaesthesia);
        return (text.contains("local") || text.contains("topi"))
            && WIDER_THAN_LOCAL.stream().noneMatch(text::contains);
    }

    private static String folded(String text) {
        return text == null ? ""
            : Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
