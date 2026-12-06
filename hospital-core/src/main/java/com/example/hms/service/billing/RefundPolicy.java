package com.example.hms.service.billing;

import com.example.hms.enums.MedicineRefundReason;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.HospitalBillingPolicy;
import com.example.hms.repository.HospitalBillingPolicyRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Owner decision 2026-12-05 (refunds and returns): the refund rules a hospital sets for itself, with the defaults
 * where it never chose.
 *
 * <ul>
 *   <li><b>Medicine refunds</b> are off unless they give a reason from the hospital's list. The default list is a
 *       dispensing error, a defective product, a recalled batch and an overcharge; the last two can never be
 *       switched off ({@link MedicineRefundReason}).</li>
 *   <li><b>Approval tiers.</b> Every refund is approved by a second person (each refund service refuses the
 *       requester). Above the hospital's threshold (default {@link #DEFAULT_ADMIN_THRESHOLD} F CFA) only a hospital
 *       administrator approves.</li>
 * </ul>
 *
 * <p>Not a setting, for any hospital: a returned medicine never goes back on sale, a correction is always a credit
 * note, and every step keeps who did it and why.
 */
@Component
@RequiredArgsConstructor
public class RefundPolicy {

    /** Above this amount (whole francs CFA) only a hospital administrator approves a refund, by default. */
    public static final BigDecimal DEFAULT_ADMIN_THRESHOLD = new BigDecimal("50000");
    /** The refusal of an approval above the threshold by someone who is not a hospital administrator. */
    public static final String ADMIN_ABOVE_THRESHOLD_KEY = "billing.refund.adminAboveThreshold";

    private final HospitalBillingPolicyRepository policyRepository;

    /** A hospital's refund settings. */
    public record Settings(Set<MedicineRefundReason> medicineReasons, BigDecimal adminThreshold) {
        /** What a hospital that never chose applies. */
        public static final Settings DEFAULTS = new Settings(MedicineRefundReason.defaults(), DEFAULT_ADMIN_THRESHOLD);
    }

    /** The settings of {@code hospitalId}; the defaults for a hospital that never chose. */
    @Transactional(readOnly = true)
    public Settings of(UUID hospitalId) {
        if (hospitalId == null) {
            return Settings.DEFAULTS;
        }
        return policyRepository.findByHospitalId(hospitalId).map(RefundPolicy::settingsOf).orElse(Settings.DEFAULTS);
    }

    /** The settings a stored policy row holds; a column never set is its default. */
    public static Settings settingsOf(HospitalBillingPolicy policy) {
        if (policy == null) {
            return Settings.DEFAULTS;
        }
        BigDecimal threshold = policy.getRefundAdminThreshold() != null && policy.getRefundAdminThreshold().signum() >= 0
                ? policy.getRefundAdminThreshold() : DEFAULT_ADMIN_THRESHOLD;
        return new Settings(parseReasons(policy.getMedicineRefundReasons()), threshold);
    }

    /** The reasons a stored list names, with the ones no hospital may switch off. Null: the defaults. */
    public static Set<MedicineRefundReason> parseReasons(String stored) {
        if (stored == null) {
            return MedicineRefundReason.defaults();
        }
        EnumSet<MedicineRefundReason> reasons = EnumSet.noneOf(MedicineRefundReason.class);
        for (String name : stored.split(",")) {
            for (MedicineRefundReason reason : MedicineRefundReason.values()) {
                if (reason.name().equals(name.trim())) {
                    reasons.add(reason);
                }
            }
        }
        return withAlwaysAllowed(reasons);
    }

    /** {@code chosen} plus the reasons that are always allowed. */
    public static Set<MedicineRefundReason> withAlwaysAllowed(Set<MedicineRefundReason> chosen) {
        EnumSet<MedicineRefundReason> reasons = EnumSet.noneOf(MedicineRefundReason.class);
        if (chosen != null) {
            for (MedicineRefundReason reason : chosen) {
                if (reason == null) {
                    throw new FieldBusinessException("medicineRefundReasons", "billing.policy.refundReasonInvalid");
                }
                reasons.add(reason);
            }
        }
        for (MedicineRefundReason reason : MedicineRefundReason.values()) {
            if (reason.isAlwaysAllowed()) {
                reasons.add(reason);
            }
        }
        return Collections.unmodifiableSet(reasons);
    }

    /** The list as stored: the names in the enum's order, comma-separated. */
    public static String store(Set<MedicineRefundReason> reasons) {
        StringBuilder stored = new StringBuilder();
        for (MedicineRefundReason reason : withAlwaysAllowed(reasons)) {
            if (stored.length() > 0) {
                stored.append(',');
            }
            stored.append(reason.name());
        }
        return stored.toString();
    }

    /** Whether a refund of {@code amount} is above the threshold: only a hospital administrator approves it. */
    public static boolean needsAdministrator(BigDecimal amount, BigDecimal threshold) {
        BigDecimal limit = threshold != null ? threshold : DEFAULT_ADMIN_THRESHOLD;
        return amount != null && amount.compareTo(limit) > 0;
    }

    /**
     * The threshold of {@code hospitalId}. {@code policy} is null only on a service built by hand in a test: the
     * default threshold then applies, never no threshold.
     */
    public static BigDecimal thresholdOf(RefundPolicy policy, UUID hospitalId) {
        return policy != null ? policy.of(hospitalId).adminThreshold() : DEFAULT_ADMIN_THRESHOLD;
    }

    /** Whether {@code userId} may approve a refund of {@code amount} at {@code hospitalId}, as far as the tier goes. */
    public static boolean tierAllows(RefundPolicy policy, RoleValidator roleValidator, UUID userId, UUID hospitalId,
                                     BigDecimal amount) {
        return !needsAdministrator(amount, thresholdOf(policy, hospitalId))
                || roleValidator.isHospitalAdmin(userId, hospitalId);
    }

    /** Refuses the approval of a refund above the threshold by someone who is not a hospital administrator there. */
    public static void requireTier(RefundPolicy policy, RoleValidator roleValidator, UUID userId, UUID hospitalId,
                                   BigDecimal amount) {
        if (!tierAllows(policy, roleValidator, userId, hospitalId, amount)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve(ADMIN_ABOVE_THRESHOLD_KEY,
                    InvoiceRefundService.francs(thresholdOf(policy, hospitalId))));
        }
    }
}
