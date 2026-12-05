package com.example.hms.payload.dto.billing;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Policy rules 1 and 6 (provisional, V345): what a hospital admin may change of the hospital's billing policy. A
 * field left out keeps its value. The pharmacist-renewal flag is accepted only as false: the service refuses true.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class HospitalBillingPolicyUpdateDTO {

    /** Rule 6: a consultation line by default on planned, day-case, newborn, labour and transfer admissions. */
    private Boolean autoConsultationOnPlannedAdmission;

    /** Rule 1: « prolongation exceptionnelle par le pharmacien ». Off; true is refused. */
    private Boolean pharmacistExceptionalRenewal;

    /**
     * Owner decision 2026-12-05: the reasons a medicine refund may give. The reasons that are always allowed (a
     * recalled batch, an overcharge) are kept whatever is sent.
     */
    private java.util.Set<com.example.hms.enums.MedicineRefundReason> medicineRefundReasons;

    /** The amount (whole francs CFA, 0 or more) above which only a hospital administrator approves a refund. */
    private java.math.BigDecimal refundAdminThreshold;

    /**
     * V511: the version of the policy the change was made on (-1 for a form opened on the defaults, before any
     * row existed). When given, a policy changed or first saved since is refused (409) instead of being
     * overwritten. Left out: only saves that overlap in time are refused.
     */
    private Long policyVersion;

    /** Scorecard M6: the hospital's tax attachment (DGE, DME, RSI, CME, UNKNOWN). Left out keeps the value. */
    private com.example.hms.enums.TaxAttachment taxAttachment;

    /** A change with no version: only saves that overlap in time are refused. */
    public HospitalBillingPolicyUpdateDTO(Boolean autoConsultationOnPlannedAdmission,
                                          Boolean pharmacistExceptionalRenewal,
                                          java.util.Set<com.example.hms.enums.MedicineRefundReason> medicineRefundReasons,
                                          java.math.BigDecimal refundAdminThreshold) {
        this(autoConsultationOnPlannedAdmission, pharmacistExceptionalRenewal, medicineRefundReasons,
                refundAdminThreshold, null, null);
    }

    /** A change made on a known version of the policy. */
    public HospitalBillingPolicyUpdateDTO(Boolean autoConsultationOnPlannedAdmission,
                                          Boolean pharmacistExceptionalRenewal,
                                          java.util.Set<com.example.hms.enums.MedicineRefundReason> medicineRefundReasons,
                                          java.math.BigDecimal refundAdminThreshold,
                                          Long policyVersion) {
        this(autoConsultationOnPlannedAdmission, pharmacistExceptionalRenewal, medicineRefundReasons,
                refundAdminThreshold, policyVersion, null);
    }

    /** The two switches and the tax attachment, with no version. */
    public HospitalBillingPolicyUpdateDTO(Boolean autoConsultationOnPlannedAdmission,
                                          Boolean pharmacistExceptionalRenewal,
                                          com.example.hms.enums.TaxAttachment taxAttachment) {
        this(autoConsultationOnPlannedAdmission, pharmacistExceptionalRenewal, null, null, null, taxAttachment);
    }
}
