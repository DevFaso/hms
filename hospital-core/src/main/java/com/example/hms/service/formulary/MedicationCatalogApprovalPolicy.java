package com.example.hms.service.formulary;

import com.example.hms.enums.MedicationCatalogDecisionBasis;
import com.example.hms.enums.MedicationCatalogVersionKind;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogVersion;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.lab.CriticalResultRecipients;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Go-live D2 (V385): who decides a version of the medication catalogue. PROVISIONAL, to be signed off by each
 * hospital's pharmacist in charge and médecin-chef (rule set CATALOGUE_CHANGE_APPROVAL).
 *
 * <ul>
 *   <li><b>Four eyes, for everyone</b>: the person who approves is never the person who proposed. No role and no
 *       administrator is exempt, and a support session acting as somebody else decides nothing.</li>
 *   <li><b>A formulary entry</b> (a new medicine, its names, ATC, form, strength, route, controlled flag, or
 *       putting a withdrawn entry back): a pharmacist of the hospital. Only where the hospital has NO active
 *       pharmacist, its médecin-chef decides it instead, and the version says it was that fallback.</li>
 *   <li><b>Dose limits</b>: a pharmacist of the hospital, or the doctor the hospital names médecin-chef.</li>
 *   <li><b>A platform entry</b> (the national list, no hospital): a platform administrator, as for a platform
 *       laboratory definition. QA r82 D5156 (rule set version 2026-11-28.1): a hospital's pharmacist or
 *       administrator may PROPOSE one, so the proposer and the approver are two different people by construction;
 *       a platform administrator's own proposal still needs a different platform administrator.</li>
 * </ul>
 *
 * <p>The role is held AT the version's hospital: a pharmacist of hospital B approves nothing of hospital A, and a
 * platform administrator who is not a pharmacist there approves nothing of a hospital. There is no dedicated
 * « pharmacien responsable » role code: the pharmacist role is the one the hospital gives its pharmacists.
 *
 * <p>An entry no second person has approved keeps working exactly as before; the approval changes what the
 * catalogue says of it, never whether care can go on.
 */
@Component
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.CATALOGUE_CHANGE_APPROVAL)
public class MedicationCatalogApprovalPolicy {

    private static final String PHARMACIST_ROLE = "ROLE_PHARMACIST";
    private static final Set<String> PHARMACIST_ROLES = Set.of(PHARMACIST_ROLE);
    private static final Set<String> DOCTOR_ROLES = Set.copyOf(CriticalResultRecipients.DOCTOR_ROLES);

    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final HospitalRepository hospitalRepository;
    private final RoleValidator roleValidator;

    /**
     * On what authority {@code userId} decides this version, whoever proposed it; empty when on none.
     *
     * <p>The fallback: a hospital with NO active pharmacist would never get a new medicine approved. There, and
     * only there, its médecin-chef decides a formulary version too, and the version records that it was the
     * fallback. The moment the hospital has a pharmacist again, the formulary is the pharmacist's alone.
     */
    public Optional<MedicationCatalogDecisionBasis> decisionBasis(MedicationCatalogVersion version, UUID userId) {
        if (userId == null || ImpersonationContextHolder.isImpersonating()) {
            return Optional.empty();
        }
        UUID hospitalId = version.getHospitalId();
        if (hospitalId == null) {
            return roleValidator.isSuperAdminFromJwtClaim()
                ? Optional.of(MedicationCatalogDecisionBasis.PLATFORM_ADMIN) : Optional.empty();
        }
        // A decision on a hospital's catalogue is taken while acting at that hospital.
        if (userId.equals(com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty().getPrincipalUserId())
            && com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)) {
            return Optional.empty();
        }
        if (assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(userId, hospitalId, PHARMACIST_ROLES)) {
            return Optional.of(MedicationCatalogDecisionBasis.PHARMACIST);
        }
        if (!isMedicalLead(hospitalId, userId)) {
            return Optional.empty();
        }
        if (version.getKind() == MedicationCatalogVersionKind.DOSE_LIMIT) {
            return Optional.of(MedicationCatalogDecisionBasis.MEDICAL_LEAD);
        }
        return hasNoPharmacist(hospitalId)
            ? Optional.of(MedicationCatalogDecisionBasis.MEDICAL_LEAD_NO_PHARMACIST) : Optional.empty();
    }

    /** Whether {@code userId} holds a role that decides this version, whoever proposed it. */
    public boolean holdsDecidingRole(MedicationCatalogVersion version, UUID userId) {
        return decisionBasis(version, userId).isPresent();
    }

    /** Whether {@code userId} may approve this version: the role, and not their own proposal. */
    public boolean mayApprove(MedicationCatalogVersion version, UUID userId) {
        return holdsDecidingRole(version, userId) && !userId.equals(version.getProposedBy());
    }

    /** Refuses an approval by the wrong role, then by the author; answers the authority it is made on. */
    public MedicationCatalogDecisionBasis requireMayApprove(MedicationCatalogVersion version, UUID userId) {
        MedicationCatalogDecisionBasis basis = requireDecidingRole(version, userId);
        if (userId.equals(version.getProposedBy())) {
            throw new BusinessException("medication.catalog.version.fourEyes");
        }
        return basis;
    }

    /** Refuses a refusal by the wrong role. A refusal puts nothing in force, so the author's own is allowed. */
    public MedicationCatalogDecisionBasis requireDecidingRole(MedicationCatalogVersion version, UUID userId) {
        return decisionBasis(version, userId)
            // QA r82 D5153: the refusal says who decides this version. The version was found in the caller's own
            // scope first (another hospital's answers 404), and the sentence names a role, never a fact about it.
            .orElseThrow(() -> new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw(refusalKey(version))));
    }

    /** No active user holds the pharmacist role at this hospital. */
    private boolean hasNoPharmacist(UUID hospitalId) {
        return assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, PHARMACIST_ROLE) == 0;
    }

    private static String refusalKey(MedicationCatalogVersion version) {
        if (version.getHospitalId() == null) {
            return "medication.catalog.version.approver.platform";
        }
        return version.getKind() == MedicationCatalogVersionKind.DOSE_LIMIT
            ? "medication.catalog.version.approver.doseLimit"
            : "medication.catalog.version.approver.formulary";
    }

    /** The doctor the hospital names médecin-chef, only while still a doctor there. */
    private boolean isMedicalLead(UUID hospitalId, UUID userId) {
        UUID lead = hospitalRepository.findById(hospitalId).map(Hospital::getCriticalMedicalLeadUserId).orElse(null);
        return userId.equals(lead)
            && assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(userId, hospitalId, DOCTOR_ROLES);
    }
}
