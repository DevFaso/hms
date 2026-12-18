package com.example.hms.repository;

import com.example.hms.model.PatientInsurance;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.index.InsurancePolicyIndex;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * <h2>Looking a policy up by its number</h2>
 * A policy number can be stored encrypted, and an encrypted value cannot be compared in SQL. So each of
 * the six lookups keyed on a policy number has two forms, and picks one:
 * <ul>
 *   <li><b>An index key is configured</b> (numbers may be stored encrypted): the lookup takes the
 *       patient's rows in its scope and keeps the row whose stored number is the one looked up
 *       ({@link InsurancePolicyIndex#same}). A patient holds a handful of coverage rows, so the stored
 *       number itself is compared, never the row's index entry: an entry that is missing, out of date or
 *       made under another key changes nothing to the answer.</li>
 *   <li><b>No index key</b> (nothing is indexed, nothing is encrypted): the lookup is the derived query
 *       it always was, named {@code ...ComparedInSql...}.</li>
 * </ul>
 * Both forms answer the same: the whole number, whatever its case, and a {@code null} payer code or
 * insurer name matches the rows that have none. Callers use the six lookups; the
 * {@code ...ComparedInSql...} and {@code policy...} methods are their two forms and are called from here
 * only. The {@code policy_number_bidx} entry is still written and rebuilt; nothing here reads it.
 */
@Repository
public interface PatientInsuranceRepository extends JpaRepository<PatientInsurance, UUID> {

    /** The row among the candidates whose stored policy number is the one looked up. */
    private static Optional<PatientInsurance> holding(List<PatientInsurance> candidates, String policyNumber) {
        return candidates.stream()
            .filter(row -> InsurancePolicyIndex.same(row.getPolicyNumber(), policyNumber))
            .findFirst();
    }

    List<PatientInsurance> findByPatient_Id(UUID patientId);

    List<PatientInsurance> findByPatient_IdAndAssignment_Hospital_Id(UUID patientId, UUID hospitalId);

    /**
     * Busy screens: {@link #findByPatient_IdAndAssignment_Hospital_Id} for a set of patients in one
     * statement, each row with its patient's id ({@code [UUID, PatientInsurance]}).
     */
    @org.springframework.data.jpa.repository.Query("""
        SELECT pi.patient.id, pi FROM PatientInsurance pi
         WHERE pi.patient.id IN :patientIds AND pi.assignment.hospital.id = :hospitalId
        """)
    List<Object[]> findHeldAtHospitalByPatient(
        @org.springframework.data.repository.query.Param("patientIds") java.util.Collection<UUID> patientIds,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /**
     * Owner decision 2026-11-22: the patient's coverage rows held by the hospitals named, which the caller has
     * already narrowed to the ones RecordAccessPolicy lets it read. Untagged (shared) rows are not among them.
     */
    List<PatientInsurance> findByPatient_IdAndAssignment_Hospital_IdIn(UUID patientId,
                                                                      java.util.Collection<UUID> hospitalIds);

    /** The patient's shared (legacy, untagged) rows, which every hospital sees (PatientInsurance#isVisibleAt). */
    List<PatientInsurance> findByPatient_IdAndAssignmentIsNull(UUID patientId);

    /** QA D1590: the patient's policy by payer and member number, as THIS hospital holds it. */
    default Optional<PatientInsurance> findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
            UUID patientId, UUID hospitalId, String providerName, String policyNumber) {
        if (!BlindIndex.isConfigured()) {
            return findFirstComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patientId, hospitalId, providerName, policyNumber);
        }
        return holding(policyCandidatesAtHospitalByProviderName(patientId, hospitalId, providerName), policyNumber);
    }

    Optional<PatientInsurance> findFirstComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
        UUID patientId, UUID hospitalId, String providerName, String policyNumber);

    @Query("""
        select i from PatientInsurance i
         where i.patient.id = :patientId
           and i.assignment.hospital.id = :hospitalId
           and ((cast(:providerName as string) is null and i.providerName is null)
                or upper(i.providerName) = upper(cast(:providerName as string)))
        """)
    List<PatientInsurance> policyCandidatesAtHospitalByProviderName(
        @Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId,
        @Param("providerName") String providerName);

    /** QA D1590: the same policy recorded for the patient but tagged to no hospital yet. */
    default Optional<PatientInsurance> findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
            UUID patientId, String providerName, String policyNumber) {
        if (!BlindIndex.isConfigured()) {
            return findFirstComparedInSqlByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patientId, providerName, policyNumber);
        }
        return holding(policyCandidatesUntaggedByProviderName(patientId, providerName), policyNumber);
    }

    Optional<PatientInsurance> findFirstComparedInSqlByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
        UUID patientId, String providerName, String policyNumber);

    @Query("""
        select i from PatientInsurance i
         where i.patient.id = :patientId
           and i.assignment is null
           and ((cast(:providerName as string) is null and i.providerName is null)
                or upper(i.providerName) = upper(cast(:providerName as string)))
        """)
    List<PatientInsurance> policyCandidatesUntaggedByProviderName(
        @Param("patientId") UUID patientId, @Param("providerName") String providerName);

    Optional<PatientInsurance> findByIdAndAssignment_Hospital_Id(UUID id, UUID hospitalId);

    /**
     * Billing-money plan PR 7: the coverage row, locked (SELECT ... FOR UPDATE on that row only). The payer's share of
     * an invoice is computed under this lock, so two invoices issued at once cannot both use what is left of the
     * coverage's annual ceiling. The caller found the row through a hospital-scoped read first
     * ({@link #findByPatient_IdAndAssignment_Hospital_Id}); it never reaches another hospital's coverage.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM PatientInsurance i WHERE i.id = :id")
    Optional<PatientInsurance> lockById(@org.springframework.data.repository.query.Param("id") UUID id);
    default boolean existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(UUID patientId,
                                                                                         String policyNumber,
                                                                                         UUID hospitalId) {
        if (!BlindIndex.isConfigured()) {
            return existsComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndPolicyNumberIgnoreCase(patientId,
                hospitalId, policyNumber);
        }
        return policyNumbersAtHospital(patientId, hospitalId).stream()
            .anyMatch(stored -> InsurancePolicyIndex.same(stored, policyNumber));
    }

    boolean existsComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndPolicyNumberIgnoreCase(UUID patientId,
                                                                                              UUID hospitalId,
                                                                                              String policyNumber);

    /** The stored numbers only: an existence check needs no row. */
    @Query("""
        select i.policyNumber from PatientInsurance i
         where i.patient.id = :patientId
           and i.assignment.hospital.id = :hospitalId
        """)
    List<String> policyNumbersAtHospital(@Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId);

    Optional<PatientInsurance> findByPatient_IdAndPrimaryTrueAndAssignment_Hospital_Id(UUID patientId,
                                                                                       UUID hospitalId);
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
    update PatientInsurance i
       set i.primary = false
     where i.patient.id = :patientId and i.id <> :keepId
""")
    int unsetOtherPrimariesForPatient(UUID patientId, UUID keepId);


    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
        update PatientInsurance i
           set i.primary = false
         where i.patient.id = :patientId
           and i.id <> :keepId
           and i.assignment.id in (
               select a.id from UserRoleHospitalAssignment a
               where a.hospital.id = :hospitalId
           )
    """)
    int unsetOtherPrimariesForPatientInHospital(UUID patientId, UUID keepId, UUID hospitalId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
        update PatientInsurance i
           set i.primary = false
         where i.patient.id = :patientId
           and i.assignment.id in (
               select a.id from UserRoleHospitalAssignment a
               where a.hospital.id = :hospitalId
           )
    """)
    int unsetAllPrimaries(UUID patientId, UUID hospitalId);

    /**
     * Review of #1131: the desk's natural-key link finds the policy as THIS
     * hospital holds it. The unscoped finder it replaced returned another
     * hospital's row, which the link then re-tagged to the caller's hospital.
     * {@code PatientInsuranceScopedLookupGuardTest} refuses an unscoped finder.
     */
    default Optional<PatientInsurance> findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            UUID patientId, UUID hospitalId, String payerCode, String policyNumber) {
        if (!BlindIndex.isConfigured()) {
            return findFirstComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patientId, hospitalId, payerCode, policyNumber);
        }
        return holding(policyCandidatesAtHospitalByPayerCode(patientId, hospitalId, payerCode), policyNumber);
    }

    Optional<PatientInsurance> findFirstComparedInSqlByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
        UUID patientId, UUID hospitalId, String payerCode, String policyNumber);

    @Query("""
        select i from PatientInsurance i
         where i.patient.id = :patientId
           and i.assignment.hospital.id = :hospitalId
           and ((cast(:payerCode as string) is null and i.payerCode is null)
                or upper(i.payerCode) = upper(cast(:payerCode as string)))
        """)
    List<PatientInsurance> policyCandidatesAtHospitalByPayerCode(
        @Param("patientId") UUID patientId, @Param("hospitalId") UUID hospitalId,
        @Param("payerCode") String payerCode);

    /** The same policy recorded for the patient but tagged to no hospital yet. */
    default Optional<PatientInsurance> findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            UUID patientId, String payerCode, String policyNumber) {
        if (!BlindIndex.isConfigured()) {
            return findFirstComparedInSqlByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patientId, payerCode, policyNumber);
        }
        return holding(policyCandidatesUntaggedByPayerCode(patientId, payerCode), policyNumber);
    }

    Optional<PatientInsurance> findFirstComparedInSqlByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
        UUID patientId, String payerCode, String policyNumber);

    @Query("""
        select i from PatientInsurance i
         where i.patient.id = :patientId
           and i.assignment is null
           and ((cast(:payerCode as string) is null and i.payerCode is null)
                or upper(i.payerCode) = upper(cast(:payerCode as string)))
        """)
    List<PatientInsurance> policyCandidatesUntaggedByPayerCode(
        @Param("patientId") UUID patientId, @Param("payerCode") String payerCode);

    /** Whether the patient holds this policy of this payer, at any hospital: an answer, never a row. */
    default boolean existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            UUID patientId, String payerCode, String policyNumber) {
        if (!BlindIndex.isConfigured()) {
            return existsComparedInSqlByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(patientId, payerCode,
                policyNumber);
        }
        return policyNumbersByPayerCode(patientId, payerCode).stream()
            .anyMatch(stored -> InsurancePolicyIndex.same(stored, policyNumber));
    }

    boolean existsComparedInSqlByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
        UUID patientId, String payerCode, String policyNumber);

    /** The stored numbers only: an existence check needs no row. */
    @Query("""
        select i.policyNumber from PatientInsurance i
         where i.patient.id = :patientId
           and ((cast(:payerCode as string) is null and i.payerCode is null)
                or upper(i.payerCode) = upper(cast(:payerCode as string)))
        """)
    List<String> policyNumbersByPayerCode(@Param("patientId") UUID patientId, @Param("payerCode") String payerCode);

}
