package com.example.hms.service.support;

import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.TenantOwnership;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The hospital check of a staff READ, in one place: what a service asks after it loaded a patient's row by
 * id, and before it lists a patient's rows.
 *
 * <p>A row is read at the hospital that recorded it. At another hospital it is read only under the sharing
 * rule ({@link RecordAccessPolicy#readableHospitalIds}), and that read is accounted as a disclosure
 * ({@link CrossHospitalReachRecorder}). Anything else answers exactly as an unknown id: the caller throws its
 * own "not found", so the two cannot be told apart.
 *
 * <p>The acting hospital is the request's one scope ({@link TenantOwnership#actingHospitalIdOrNullForGlobal()}):
 * a verified super-admin in global view reads everything, a request with no hospital to act at is refused.
 * The write counterpart is {@link TenantOwnership#requireOwnedByActingHospital}; a write is never shared.
 */
@Component
@RequiredArgsConstructor
public class RecordReadScope {

    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final PatientChartAccess patientChartAccess;

    /**
     * Whether the caller may read a row that {@code rowHospitalId} recorded for {@code patientId}. A row of
     * another hospital that is admitted is accounted under {@code reachDescription}.
     *
     * @param rowHospitalId the row's hospital; a row with none is read in global view only
     * @param patientId     the row's patient; without one the sharing rule cannot apply
     */
    public boolean admits(UUID rowHospitalId, UUID patientId, String reachDescription) {
        UUID acting = TenantOwnership.actingHospitalIdOrNullForGlobal();
        if (acting == null || acting.equals(rowHospitalId)) {
            return true;
        }
        if (rowHospitalId == null || patientId == null) {
            return false;
        }
        UUID actor = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        if (!recordAccessPolicy.readableHospitalIds(actor, patientId, acting).contains(rowHospitalId)) {
            return false;
        }
        reachRecorder.recordReach(patientId, acting, actor, null, Map.of(rowHospitalId.toString(), 1L),
            reachDescription);
        return true;
    }

    /** The hospital this read is confined to, or {@code null} for a verified super-admin in global view. */
    public UUID actingHospitalIdOrNullForGlobal() {
        return TenantOwnership.actingHospitalIdOrNullForGlobal();
    }

    /**
     * Whether the caller may read a row that belongs to one hospital and is never shared (a hospital's own
     * working record: an insurer check, a counselling note).
     */
    public boolean admitsOwn(UUID rowHospitalId) {
        UUID acting = actingHospitalIdOrNullForGlobal();
        return acting == null || acting.equals(rowHospitalId);
    }

    /**
     * The patient of a list read, opened as the chart opens ({@link PatientChartAccess#require}): unknown to
     * the acting hospital answers as no such patient.
     *
     * @return the acting hospital, or {@code null} for a verified super-admin in global view
     */
    public UUID requirePatient(UUID patientId) {
        UUID acting = TenantOwnership.actingHospitalIdOrNullForGlobal();
        patientChartAccess.require(patientId, acting);
        return acting;
    }

    /**
     * The hospitals whose rows of {@code patientId} the caller reads at {@code actingHospitalId}: that
     * hospital, and the others the sharing rule opens.
     */
    public Set<UUID> readableHospitalIds(UUID patientId, UUID actingHospitalId) {
        UUID actor = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        return recordAccessPolicy.readableHospitalIds(actor, patientId, actingHospitalId);
    }

    /**
     * Which of each patient's hospitals a hospital's own registration list may name
     * ({@link RecordAccessPolicy#registrationHospitalIdsByPatient}).
     */
    public Map<UUID, Set<UUID>> registrationHospitalIdsByPatient(Map<UUID, Set<UUID>> registeredAt,
                                                                 UUID actingHospitalId) {
        UUID actor = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        return recordAccessPolicy.registrationHospitalIdsByPatient(actor, registeredAt, actingHospitalId);
    }

    /**
     * Account what a list of many patients named of other hospitals, in one pass
     * ({@link CrossHospitalReachRecorder#recordBatchedReach}).
     *
     * @param hospitalIdsByPatient for each patient, one entry per row shown (the acting hospital's are skipped)
     */
    public void recordReachOfMany(Map<UUID, java.util.List<UUID>> hospitalIdsByPatient,
                                  UUID actingHospitalId, String reachDescription) {
        Map<UUID, Map<String, Long>> perPatient = new java.util.LinkedHashMap<>();
        hospitalIdsByPatient.forEach((patientId, hospitalIds) -> {
            Map<String, Long> reach = CrossHospitalReachRecorder.reachOf(hospitalIds, actingHospitalId);
            if (!reach.isEmpty()) {
                perPatient.put(patientId, reach);
            }
        });
        UUID actor = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        reachRecorder.recordBatchedReach(perPatient, actingHospitalId, actor, null, reachDescription);
    }

    /** Account the rows of other hospitals a list read returned (one entry of {@code rowHospitalIds} per row). */
    public void recordReach(UUID patientId, UUID actingHospitalId, java.util.Collection<UUID> rowHospitalIds,
                            String reachDescription) {
        UUID actor = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        reachRecorder.recordReach(patientId, actingHospitalId, actor, null,
            CrossHospitalReachRecorder.reachOf(rowHospitalIds, actingHospitalId), reachDescription);
    }
}
