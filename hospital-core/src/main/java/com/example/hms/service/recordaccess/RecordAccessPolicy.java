package com.example.hms.service.recordaccess;

import com.example.hms.model.Encounter;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The permission that E8 #49, #50 and #53 consume: may this actor, acting at
 * this hospital, read the patient's chart from <em>other</em> hospitals?
 *
 * <p>Order of the gates, each named by {@code RecordAccessDenialReason}:
 * <ol>
 *   <li>the acting hospital exists;</li>
 *   <li>it is a HOSPITAL, not a provider facility (a pharmacy or a laboratory
 *       never reads a chart through this policy, whatever else holds:
 *       provider plan §3.3, AC-9);</li>
 *   <li>it is not {@code SCHEMA}-isolated (V97) — cannot be read across, ever;</li>
 *   <li>its posture is {@code TREATMENT_PRESUMED} (E8 #52);</li>
 *   <li>the patient has not opted out (E8 #52);</li>
 *   <li>the actor holds an active staff record at that hospital;</li>
 *   <li>a live treatment relationship exists (E8 #48).</li>
 * </ol>
 *
 * <p>Deliberately says nothing about the actor's <em>role</em> and nothing
 * about super-admins: role security stays on the endpoint where it already
 * is, and whatever a super-admin may read is that endpoint's call. This is
 * the treatment-relationship gate only.
 *
 * <p>Cached once per HTTP request per (actor, patient, hospital). The read
 * filter in #49 asks this question from many repositories in one request;
 * without the cache that would be several carrier queries per row-set.
 */
public interface RecordAccessPolicy {

    RecordAccessDecision decide(UUID actorUserId, UUID patientId, UUID actingHospitalId);

    /**
     * E8 #49 — every hospital whose rows this actor may read for this patient,
     * right now. The acting hospital is always in the set; the others are
     * added only when {@link #decide} permits and the flag is on.
     *
     * <p>The posture is checked at <b>both</b> ends, and they mean different
     * things. On the acting hospital it asks "does this hospital operate the
     * treatment-presumed model at all?". On each source hospital it asks "does
     * this hospital permit its records to be disclosed on that presumption?" —
     * a hospital set to {@code EXPLICIT_CONSENT} keeps its own records behind
     * consent even when the reader's hospital presumes treatment. A
     * {@code SCHEMA}-isolated hospital is excluded from both roles by
     * construction.
     */
    Set<UUID> readableHospitalIds(UUID actorUserId, UUID patientId, UUID actingHospitalId);

    /**
     * For a hospital's own registration list that names where else its patients are registered: which of
     * each patient's hospitals may be named at the acting hospital. The number of queries does not grow
     * with the list.
     *
     * <p>The list is the hospital's administrative record of its own patients, so who reads it is the
     * endpoint's role check: no staff record of the actor is asked for, and the registration at the acting
     * hospital is the relationship. What is named still follows the sharing rule: the acting hospital's
     * posture, each other hospital's, the patient's opt-out and a restricted chart. A patient who opted
     * out, whose chart is restricted, or whom the acting hospital does not register is decided alone,
     * exactly as {@link #readableHospitalIds} decides for this actor.
     *
     * @param registeredAt for each patient, the hospitals that register them
     * @return for each patient of {@code registeredAt}, the hospitals that may be named
     */
    Map<UUID, Set<UUID>> registrationHospitalIdsByPatient(UUID actorUserId, Map<UUID, Set<UUID>> registeredAt,
                                                      UUID actingHospitalId);

    /**
     * QA D504 — true when the patient's sharing opt-out is active and nothing
     * here overrides it ({@link #decide} refuses), so every clinical list read
     * at this hospital is narrowed to the acting hospital's rows. The response
     * must say so instead of returning a list that looks complete. Says
     * nothing about whether such rows exist.
     */
    boolean foreignRowsWithheld(UUID actorUserId, UUID patientId, UUID actingHospitalId);

    /**
     * The patient's visits recorded at another hospital that the D3 rule
     * withholds from a read at the acting hospital: a visit whose effective
     * sensitivity category is set ({@link SensitivityClassifier}), unless the
     * actor holds a live break-the-glass session here. Everything recorded in
     * such a visit is withheld with it: a shared read hands this list to
     * {@link RestrictedVisitScope#of} and filters its rows through the scope.
     *
     * <p>Empty with no acting hospital (a global view measures against no
     * hospital). Says nothing about whether the visits' hospital is readable
     * at all: {@link #readableHospitalIds} decides that first.
     */
    List<Encounter> withheldVisits(UUID actorUserId, UUID patientId, UUID actingHospitalId);
}
