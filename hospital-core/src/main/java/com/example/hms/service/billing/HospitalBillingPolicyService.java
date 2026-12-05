package com.example.hms.service.billing;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.HospitalBillingPolicy;
import com.example.hms.payload.dto.billing.HospitalBillingPolicyDTO;
import com.example.hms.repository.HospitalBillingPolicyRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.TaxAttachment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.service.AuditEventLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Policy rules 1 and 6 (provisional, V345): the billing and dispensing choices a hospital makes for itself, and the
 * one reader of them. A hospital with no row uses the defaults, which are the rules of the policy report: no
 * automatic consultation on a planned admission, and no renewal by the pharmacist.
 *
 * <p>Read by the hospital's own staff; changed only by a hospital admin on an assignment there (never the
 * super-admin alone). The pharmacist-renewal flag exists and stays off: nothing is built behind it, so turning it on
 * is refused rather than stored as a promise the product does not keep.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HospitalBillingPolicyService {

    private final HospitalBillingPolicyRepository policyRepository;
    private final RoleValidator roleValidator;
    private final AuditEventLogService auditEventLogService;

    /**
     * Rule 6: whether {@code hospitalId} bills a default consultation on a planned, day-case, newborn, labour or
     * transfer admission. False unless the hospital chose otherwise.
     */
    @Transactional(readOnly = true)
    public boolean autoConsultationOnPlannedAdmission(UUID hospitalId) {
        if (hospitalId == null) {
            return false;
        }
        return policyRepository.findByHospitalId(hospitalId)
                .map(HospitalBillingPolicy::isAutoConsultationOnPlannedAdmission)
                .orElse(false);
    }

    /**
     * Scorecard M6: the tax office {@code hospitalId} is attached to. {@link TaxAttachment#UNKNOWN} when it never
     * said, so a document is never printed with no notice by omission.
     */
    @Transactional(readOnly = true)
    public TaxAttachment taxAttachment(UUID hospitalId) {
        if (hospitalId == null) {
            return TaxAttachment.UNKNOWN;
        }
        return policyRepository.findByHospitalId(hospitalId)
                .map(HospitalBillingPolicy::getTaxAttachment)
                .map(TaxAttachment::orUnknown)
                .orElse(TaxAttachment.UNKNOWN);
    }

    /** The acting hospital's policy, with the defaults where it never chose. */
    @Transactional(readOnly = true)
    public HospitalBillingPolicyDTO current() {
        UUID hospitalId = requireHospital();
        return toDto(policyRepository.findByHospitalId(hospitalId).orElse(null), hospitalId);
    }

    /** A hospital admin of the acting hospital changes its policy. A field left out keeps its value. */
    @Transactional
    public HospitalBillingPolicyDTO update(com.example.hms.payload.dto.billing.HospitalBillingPolicyUpdateDTO body) {
        UUID hospitalId = requireHospital();
        UUID userId = roleValidator.getCurrentUserId();
        boolean admin = userId != null && roleValidator.canSetHospitalBillingPolicy(userId, hospitalId);
        // Scorecard M6: a super-admin acting at the hospital may set its tax attachment, and nothing else here.
        boolean attachmentOnly = body != null && body.getTaxAttachment() != null
                && body.getAutoConsultationOnPlannedAdmission() == null && body.getPharmacistExceptionalRenewal() == null;
        if (!admin && !(attachmentOnly && roleValidator.isSuperAdminActingAt(hospitalId))) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve("billing.policy.adminsOnly"));
        }
        if (body != null && Boolean.TRUE.equals(body.getPharmacistExceptionalRenewal())) {
            throw new FieldBusinessException("pharmacistExceptionalRenewal", "billing.policy.pharmacistRenewalUnavailable");
        }
        HospitalBillingPolicy policy = policyRepository.findByHospitalId(hospitalId)
                .orElseGet(() -> HospitalBillingPolicy.builder().hospitalId(hospitalId).build());
        if (body != null && body.getAutoConsultationOnPlannedAdmission() != null) {
            policy.setAutoConsultationOnPlannedAdmission(body.getAutoConsultationOnPlannedAdmission());
        }
        TaxAttachment before = TaxAttachment.orUnknown(policy.getTaxAttachment());
        if (body != null && body.getTaxAttachment() != null) {
            policy.setTaxAttachment(body.getTaxAttachment());
        }
        policy.setUpdatedBy(userId);
        HospitalBillingPolicy saved = policyRepository.save(policy);
        if (TaxAttachment.orUnknown(saved.getTaxAttachment()) != before) {
            auditTaxAttachment(userId, hospitalId, before, TaxAttachment.orUnknown(saved.getTaxAttachment()));
        }
        return toDto(saved, hospitalId);
    }

    /** Ids and the two values only: a hospital's tax attachment is not personal data. */
    private void auditTaxAttachment(UUID userId, UUID hospitalId, TaxAttachment from, TaxAttachment to) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .userId(userId)
                    .hospitalId(hospitalId)
                    .eventType(AuditEventType.HOSPITAL_TAX_ATTACHMENT_CHANGED)
                    .eventDescription("Hospital tax attachment changed from " + from + " to " + to)
                    .status(AuditStatus.SUCCESS)
                    .resourceId(String.valueOf(hospitalId))
                    .entityType("HOSPITAL_BILLING_POLICY")
                    .build());
        } catch (RuntimeException e) {
            log.warn("Tax attachment audit not written for hospital {}: {}", hospitalId, e.getClass().getSimpleName());
        }
    }

    private UUID requireHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve("billing.policy.hospitalRequired"));
        }
        return hospitalId;
    }

    private HospitalBillingPolicyDTO toDto(HospitalBillingPolicy policy, UUID hospitalId) {
        UUID userId = roleValidator.getCurrentUserId();
        return HospitalBillingPolicyDTO.builder()
                .autoConsultationOnPlannedAdmission(policy != null && policy.isAutoConsultationOnPlannedAdmission())
                .pharmacistExceptionalRenewal(policy != null && policy.isPharmacistExceptionalRenewal())
                .taxAttachment(policy != null ? TaxAttachment.orUnknown(policy.getTaxAttachment()) : TaxAttachment.UNKNOWN)
                .updatedAt(policy != null ? policy.getUpdatedAt() : null)
                .canEdit(userId != null && roleValidator.canSetHospitalBillingPolicy(userId, hospitalId))
                .canEditTaxAttachment(userId != null && (roleValidator.canSetHospitalBillingPolicy(userId, hospitalId)
                        || roleValidator.isSuperAdminActingAt(hospitalId)))
                .build();
    }
}
