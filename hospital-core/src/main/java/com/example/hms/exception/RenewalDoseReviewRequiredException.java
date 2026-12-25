package com.example.hms.exception;

import com.example.hms.cdshooks.CdsCriticalBlockException;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;

import java.util.List;

/**
 * QA R117 RT-K (review of #1814): the approval of a renewal whose order awaits its dose review.
 *
 * <p>As {@link PediatricDoseReviewRequiredException} at the signature (QA D1142): the transaction that throws
 * it does NOT roll back for it. The refusal is the moment an order signed when no review was needed (its rule,
 * its limits or the child's age changed since) learns that it needs one, and that flag
 * ({@code pediatricDoseReviewRequired}) must survive the refusal: the reviewer's "Record the dose review"
 * action appears only on an order that carries it. Rolled back, the approval was refused for ever and nobody
 * was offered the review. Nothing else is written before it is thrown.
 */
public class RenewalDoseReviewRequiredException extends CdsCriticalBlockException {

    public RenewalDoseReviewRequiredException(String message, List<CdsCard> cards) {
        super(message, cards);
    }
}
