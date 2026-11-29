package com.example.hms.service.billing;

import com.example.hms.model.Payer;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D4228 (r81, seen again r82): a patient's coverage row names its insurer (a payer code, an insurer name) and,
 * separately, the plan it is billed under. The plan's payer is the one the invoice's share goes to, so the two must be
 * the same payer: a coverage of Mutuelle R82 linked to a plan of Mutuelle Test A billed Mutuelle Test A.
 *
 * <p>The insurer the row names is found by the rule a policy of another hospital is matched with
 * ({@link PayerCatalogueService.Agreement#matchRank}): the same name first, a code only beside the same name or when a
 * name is missing on either side. Every payer tied at the best rank is the insurer (two payers of the same name are
 * both accepted). A row that matches no payer of the hospital names none here, and any plan may be linked to it.
 */
public final class CoverageInsurer {

    private CoverageInsurer() {
    }

    /** The payers of {@code payers} (one hospital's catalogue) tied at the row's best match; empty for none. */
    public static List<Payer> namedBy(List<Payer> payers, String recordedCode, String recordedName) {
        List<Payer> best = new ArrayList<>();
        if (payers == null) {
            return best;
        }
        int bestRank = 0;
        for (Payer payer : payers) {
            int rank = new PayerCatalogueService.Agreement(payer.getCode(), payer.getName())
                .matchRank(recordedCode, recordedName);
            if (rank > bestRank) {
                best.clear();
                bestRank = rank;
            }
            if (rank > 0 && rank == bestRank) {
                best.add(payer);
            }
        }
        return best;
    }

    /**
     * The payer the row names when the plan's payer {@code planPayerId} is not among the ones it names; empty when
     * it is, or when the row names no payer of the hospital.
     */
    public static Optional<Payer> conflictWith(List<Payer> payers, UUID planPayerId, String recordedCode,
                                               String recordedName) {
        List<Payer> named = namedBy(payers, recordedCode, recordedName);
        if (named.isEmpty() || named.stream().anyMatch(payer -> payer.getId().equals(planPayerId))) {
            return Optional.empty();
        }
        return Optional.of(named.get(0));
    }
}
