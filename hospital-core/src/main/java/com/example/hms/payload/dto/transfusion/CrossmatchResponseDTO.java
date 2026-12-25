package com.example.hms.payload.dto.transfusion;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrossmatchResponseDTO {

    private UUID id;
    private UUID requestId;
    private UUID bloodUnitId;
    private String unitNumber;
    private Boolean compatible;
    private String method;
    private String incompatibilityReason;
    private String performedByName;
    private LocalDateTime performedAt;
    private LocalDateTime expiresAt;
    /** Compatible, unexpired AND not invalidated — what the issue path actually requires. */
    private Boolean usable;

    /**
     * QA r117: set when the patient's group was corrected (PATIENT_GROUP_CHANGED) or antibodies were found
     * (ANTIBODY_FOUND) after this result: it is to be done again, and no bag leaves or is hung on it.
     */
    private LocalDateTime invalidatedAt;
    private String invalidationReason;
    /**
     * QA r117: an emergency release let this bag out after the result was marked. The bedside start is then
     * offered again (the server allows it); the screens read this flag, they do not derive it.
     */
    private boolean releasedSinceInvalidation;

    /** QA D3351: what makes it « compatibilisé » for an allo-immunised patient; null otherwise. */
    private LocalDateTime sampleCollectedAt;
    private Boolean antiglobulinMethod;
    private Boolean antigenNegative;
    private Boolean rhKellMatched;

    /**
     * True for the one pairing the platelet protocol permits and nobody has
     * confirmed was meant: group O platelets to a group B recipient.
     *
     * <p><b>Advisory only — this does not affect {@code compatible} or
     * {@code usable}, and it must never gain the power to.</b> The sign-off
     * permits the pairing and the software does what the sign-off said. This
     * flag exists so an open clinical question is visible to a blood-bank
     * scientist who can raise it, instead of living only in a javadoc that
     * only developers read. Product-owner decision, 2026-08-26: keep the
     * question open and make it known.
     *
     * <p>Derived, not stored: no column, no migration. It disappears with the
     * question.
     */
    private boolean plateletPairingPendingConfirmation;
}
