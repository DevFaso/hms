package com.example.hms.service.analytics;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * QA D4087 (r82): the diseases the surveillance page counts as one, whatever ICD-10 code a
 * clinician chose (B50.9 and B54 are both malaria), and which of them are reported at once.
 *
 * <p>Provisional ({@link ClinicalRuleSetKey#SURVEILLANCE_DISEASES}): the list follows the WHO
 * African Region's IDSR technical guidelines (3rd edition, 2019: priority diseases, and those
 * reportable immediately) and annex 2 of the International Health Regulations (2005). The ICD-10
 * codes beside each disease are e-Keneya's reading of those names; the national list is for the
 * hospital's approver to confirm at onboarding.
 *
 * <p>Nothing here changes what is recorded or who is told: it groups and flags counts on a page.
 */
@ProvisionalRule(ClinicalRuleSetKey.SURVEILLANCE_DISEASES)
public final class SurveillanceDiseases {

    /**
     * One disease of the list.
     *
     * @param key                   stable key; the portal shows its name in the reader's language
     * @param immediatelyNotifiable whether a case is reported at once (IDSR « immediately reportable »)
     * @param icdPrefixes           the ICD-10 codes (or categories) that count as this disease
     */
    public record Disease(String key, boolean immediatelyNotifiable, List<String> icdPrefixes) { }

    public static final List<Disease> ALL = List.of(
        // Routine (weekly or monthly) reporting, not immediate.
        new Disease("MALARIA", false, List.of("B50", "B51", "B52", "B53", "B54")),
        // Reported immediately.
        new Disease("CHOLERA", true, List.of("A00")),
        new Disease("MENINGOCOCCAL_MENINGITIS", true, List.of("A39")),
        new Disease("MEASLES", true, List.of("B05")),
        new Disease("YELLOW_FEVER", true, List.of("A95")),
        new Disease("VIRAL_HAEMORRHAGIC_FEVER", true, List.of("A96.2", "A98.0", "A98.3", "A98.4")),
        new Disease("DENGUE", true, List.of("A90", "A91", "A97")),
        new Disease("PLAGUE", true, List.of("A20")),
        new Disease("POLIOMYELITIS", true, List.of("A80")),
        new Disease("ANTHRAX", true, List.of("A22")),
        new Disease("RABIES", true, List.of("A82")),
        new Disease("SMALLPOX", true, List.of("B03")),
        new Disease("SARS", true, List.of("U04")),
        new Disease("NOVEL_INFLUENZA", true, List.of("J09"))
    );

    private SurveillanceDiseases() {
    }

    /** The disease a recorded code counts as, if it is on the list. Dots and case are ignored. */
    public static Optional<Disease> of(String code) {
        String normalised = normalise(code);
        if (normalised.isEmpty()) {
            return Optional.empty();
        }
        for (Disease disease : ALL) {
            for (String prefix : disease.icdPrefixes()) {
                if (normalised.startsWith(normalise(prefix))) {
                    return Optional.of(disease);
                }
            }
        }
        return Optional.empty();
    }

    /** A code as compared: trimmed, upper case, without its dot ("b50.9" and "B509" are one code). */
    public static String normalise(String code) {
        return code == null ? "" : code.strip().replace(".", "").toUpperCase(Locale.ROOT);
    }
}
