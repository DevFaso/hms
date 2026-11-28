package com.example.hms.service.billing;

import com.example.hms.model.Payer;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D4228 (r81, seen again r82): a patient's coverage row names its insurer (a payer code, an insurer name) and,
 * separately, the plan it is billed under. The plan's payer is the one the invoice's share goes to, so the two must be
 * the same payer: a coverage of Mutuelle R82 linked to a plan of Mutuelle Test A billed Mutuelle Test A.
 *
 * <p>The insurer the row names is the hospital's payer with the row's code (a code is unique per hospital), else the
 * one with the row's insurer name. A row naming no payer of the hospital (a code typed elsewhere, a free name) names
 * none here, and any plan of the hospital may be linked to it: the desk links the agreement it holds.
 */
public final class CoverageInsurer {

    private CoverageInsurer() {
    }

    /** The payer of {@code payers} (one hospital's catalogue) the coverage row names, by code first, then by name. */
    public static Optional<Payer> namedBy(List<Payer> payers, String recordedCode, String recordedName) {
        if (payers == null || payers.isEmpty()) {
            return Optional.empty();
        }
        String code = normalised(recordedCode);
        if (code != null) {
            for (Payer payer : payers) {
                if (code.equals(normalised(payer.getCode()))) {
                    return Optional.of(payer);
                }
            }
        }
        String name = normalised(recordedName);
        if (name != null) {
            for (Payer payer : payers) {
                if (name.equals(normalised(payer.getName()))) {
                    return Optional.of(payer);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The payer the row names when it is another one than the plan's payer {@code planPayerId}; empty when the row
     * names that payer or names none of the hospital's.
     */
    public static Optional<Payer> conflictWith(List<Payer> payers, UUID planPayerId, String recordedCode,
                                               String recordedName) {
        return namedBy(payers, recordedCode, recordedName)
            .filter(named -> planPayerId == null || !planPayerId.equals(named.getId()));
    }

    private static String normalised(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
