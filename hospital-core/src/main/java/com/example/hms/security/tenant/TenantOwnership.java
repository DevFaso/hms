package com.example.hms.security.tenant;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.utility.RoleValidator;

import org.springframework.web.context.request.RequestContextHolder;

import java.util.UUID;

/**
 * QA round 5 (D262 class): the check a service WRITE runs after loading a
 * hospital-owned row by id, so a caller acting at hospital B cannot change a
 * row of hospital A by knowing its id.
 *
 * <p>Reads the one scope through {@link ActingScopeResolver#currentScope()},
 * with the semantics of {@code RoleValidator.requireActiveHospitalId()}:
 * <ul>
 *   <li>pinned to a hospital: the row must belong to it, or the caller gets the
 *       SAME 404 as an unknown id (existence elsewhere is not disclosed);</li>
 *   <li>a verified super-admin in global view: allowed;</li>
 *   <li>a patient-only caller: refused, a staff write is never theirs;</li>
 *   <li>no resolvable hospital: refused;</li>
 *   <li>no request at all (a scheduled job): nothing to confine.</li>
 * </ul>
 * Static, so a service adopts it without a new constructor dependency. No
 * generic helpers, per the {@code hospital-core} house rule.
 */
public final class TenantOwnership {

    private TenantOwnership() {
    }

    /**
     * Refuse, as {@code notFoundKey}/{@code id}, a row whose hospital is not
     * the caller's acting hospital.
     *
     * @param owner the row's hospital (a row with none is refused outside global view)
     */
    public static void requireOwnedByActingHospital(Hospital owner, String notFoundKey, Object id) {
        requireOwnedByActingHospital(owner != null ? owner.getId() : null, notFoundKey, id);
    }

    /** {@link #requireOwnedByActingHospital(Hospital, String, Object)} for a hospital id. */
    public static void requireOwnedByActingHospital(UUID ownerHospitalId, String notFoundKey, Object id) {
        UUID acting = actingHospitalIdOrNullForGlobal();
        if (acting != null && !acting.equals(ownerHospitalId)) {
            throw new ResourceNotFoundException(notFoundKey, id);
        }
    }

    /**
     * True when this request acts at a hospital ({@link ActingScopeResolver#actsAtAnotherHospital})
     * that is not {@code ownerHospitalId}: for a check that reads the caller's role at the ROW's
     * hospital. A caller who works at both holds that role, yet is acting elsewhere. False for a
     * verified super-admin, a patient-only caller, a caller of several hospitals who selected
     * none, and outside a request.
     */
    public static boolean actsAtAnotherHospitalThan(UUID ownerHospitalId) {
        com.example.hms.security.context.HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        return ActingScopeResolver.actsAtAnotherHospital(context)
            && !ActingScopeResolver.pinnedHospitalIdOf(context).equals(ownerHospitalId);
    }

    /**
     * QA r41: the hospital a READ of a patient's own records is confined to. As
     * {@link #actingHospitalIdOrNullForGlobal()}, except that a patient reading their own
     * records (a patient-owned scope, e.g. the portal's care team) is not confined to one
     * hospital: the caller already resolved the patient from the authenticated account.
     */
    public static UUID actingHospitalIdOrNullForGlobalOrOwnPatient() {
        if (HospitalContextHolder.getContext().isEmpty() && RequestContextHolder.getRequestAttributes() == null) {
            return null;
        }
        if (ActingScopeResolver.currentScope() instanceof ActingScope.PatientOwned) {
            return null;
        }
        return actingHospitalIdOrNullForGlobal();
    }

    /**
     * The hospital this request acts at, or {@code null} for a verified
     * super-admin in global view. Every other scope is refused.
     */
    public static UUID actingHospitalIdOrNullForGlobal() {
        if (HospitalContextHolder.getContext().isEmpty() && RequestContextHolder.getRequestAttributes() == null) {
            // No request at all (a scheduled job, a startup task): there is no
            // caller to confine. Every HTTP request carries a context built by
            // the auth filters, so a request can never take this branch.
            return null;
        }
        ActingScope scope = ActingScopeResolver.currentScope();
        return switch (scope) {
            case ActingScope.Pinned pinned -> pinned.hospitalId();
            case ActingScope.Global global -> null;
            case ActingScope.Refused refused -> throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
            case ActingScope.PatientOwned owned -> throw HospitalScopeRefusedException.patientOwned();
        };
    }
}
