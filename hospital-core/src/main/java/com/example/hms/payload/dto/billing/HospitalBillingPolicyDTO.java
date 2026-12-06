package com.example.hms.payload.dto.billing;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Policy rules 1 and 6 (provisional, V345): a hospital's billing and dispensing choices, read and written whole.
 * {@code canEdit} tells the screen whether the reader is a hospital admin there. Both rules are provisional until
 * the hospital's director and finance manager (rule 6) and the pharmacists' order (rule 1) sign them off.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HospitalBillingPolicyDTO {

    /** Rule 6: a consultation line by default on planned, day-case, newborn, labour and transfer admissions. */
    private Boolean autoConsultationOnPlannedAdmission;

    /** Rule 1: « prolongation exceptionnelle par le pharmacien ». Always false: the service refuses true. */
    private Boolean pharmacistExceptionalRenewal;

    /**
     * Owner decision 2026-12-05: the reasons a medicine refund may give at this hospital. A sale of medicine is
     * final; it is refunded only for one of these.
     */
    private java.util.List<com.example.hms.enums.MedicineRefundReason> medicineRefundReasons;

    /** The reasons no hospital may switch off (a recalled batch, an overcharge). */
    private java.util.List<com.example.hms.enums.MedicineRefundReason> alwaysAllowedRefundReasons;

    /** Above this amount (whole francs CFA) only a hospital administrator approves a refund. */
    private java.math.BigDecimal refundAdminThreshold;

    /**
     * V511: the version of the copy that was read; sent back with a change so a stale save is refused. -1 when
     * the hospital has no stored policy yet (the defaults), which no stored row ever holds.
     */
    private Long policyVersion;

    /** Scorecard M6: the hospital's tax attachment; UNKNOWN until an admin says. */
    private com.example.hms.enums.TaxAttachment taxAttachment;

    private LocalDateTime updatedAt;

    private boolean canEdit;

    /** Scorecard M6: a hospital admin there, or a super-admin acting there, may set the tax attachment. */
    private boolean canEditTaxAttachment;
}
