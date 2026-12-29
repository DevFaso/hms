package com.example.hms.repository;

import com.example.hms.model.PatientVitalSign;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Offline capture (V821): a set whose time of measure is uncertain is part of the record, and is
 * never read as the patient's current state. Every read here is one of two kinds, and
 * {@code VitalSetReaderGuardTest} holds the list:
 * <ul>
 *   <li>a <b>current value</b> (the latest set, the latest observation set, the latest weight, the
 *       sets a rule decides on): the query itself leaves the uncertain sets out;</li>
 *   <li>the <b>record</b> (history lists, exports, a set by its identifier): every set, read only by
 *       the callers the guard names, each of which shows the mark or handles it itself.</li>
 * </ul>
 */
@Repository
public interface PatientVitalSignRepository extends JpaRepository<PatientVitalSign, UUID> {

    /** Offline capture (V819): the set stored under a device's identifier, if any. */
    java.util.Optional<PatientVitalSign> findByClientRequestId(UUID clientRequestId);


    /** The patient's latest set whose time is known: the "latest vital signs" of a screen. */
    default Optional<PatientVitalSign> findFirstByPatient_IdOrderByRecordedAtDesc(UUID patientId) {
        return findFirstByPatient_IdAndTimeUncertainFalseOrderByRecordedAtDesc(patientId);
    }

    Optional<PatientVitalSign> findFirstByPatient_IdAndTimeUncertainFalseOrderByRecordedAtDesc(UUID patientId);

    /** As above, at one hospital. */
    default Optional<PatientVitalSign> findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(UUID patientId,
                                                                                            UUID hospitalId) {
        return findFirstByPatient_IdAndHospital_IdAndTimeUncertainFalseOrderByRecordedAtDesc(patientId, hospitalId);
    }

    Optional<PatientVitalSign> findFirstByPatient_IdAndHospital_IdAndTimeUncertainFalseOrderByRecordedAtDesc(
        UUID patientId, UUID hospitalId);

    /**
     * Busy screens: {@link #findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc} for a set of
     * patients: each patient's rows here at their latest instant (two at the same instant both come
     * back; the caller keeps one, as the single read keeps either).
     */
    @Query("""
        SELECT v FROM PatientVitalSign v
        WHERE v.hospital.id = :hospitalId AND v.patient.id IN :patientIds
          AND v.timeUncertain = false
          AND v.recordedAt = (
            SELECT MAX(o.recordedAt) FROM PatientVitalSign o
            WHERE o.patient = v.patient AND o.hospital = v.hospital AND o.timeUncertain = false)
        """)
    List<PatientVitalSign> findLatestAtHospital(@Param("hospitalId") UUID hospitalId,
                                                @Param("patientIds") java.util.Collection<UUID> patientIds);

    /**
     * QA D1181 class (round 22): the patient's observation sets here, latest
     * first - rows carrying at least one of the readings the vitals round
     * checks (temperature, pulse, respiratory rate, blood pressure, SpO2,
     * consciousness). A weight, a height, a glucose or a pain score alone is
     * a measurement, not a round: it must not restart the round's clock.
     * Offline capture: neither does a set whose time of measure is uncertain
     * (it stays in the record and on screen; the round runs from the last set
     * whose time is known).
     */
    @Query("""
        SELECT v FROM PatientVitalSign v
        WHERE v.patient.id = :patientId AND v.hospital.id = :hospitalId
          AND (v.temperatureCelsius IS NOT NULL OR v.heartRateBpm IS NOT NULL
               OR v.respiratoryRateBpm IS NOT NULL OR v.systolicBpMmHg IS NOT NULL
               OR v.diastolicBpMmHg IS NOT NULL OR v.spo2Percent IS NOT NULL
               OR v.consciousnessLevel IS NOT NULL)
          AND v.timeUncertain = false
        ORDER BY v.recordedAt DESC
        """)
    List<PatientVitalSign> findObservationSets(@Param("patientId") UUID patientId,
                                               @Param("hospitalId") UUID hospitalId,
                                               Pageable page);

    /**
     * QA D1314: {@link #findLatestObservationSet} for a whole ward, the patient
     * with it (the NEWS2 reading looks at the age). Two sets of one patient at
     * the same instant both come back; the caller keeps one.
     */
    @Query("""
        SELECT v FROM PatientVitalSign v
        JOIN FETCH v.patient
        WHERE v.hospital.id = :hospitalId AND v.patient.id IN :patientIds
          AND v.recordedAt = (
            SELECT MAX(o.recordedAt) FROM PatientVitalSign o
            WHERE o.patient = v.patient AND o.hospital = v.hospital
              AND o.timeUncertain = false
              AND (o.temperatureCelsius IS NOT NULL OR o.heartRateBpm IS NOT NULL
                   OR o.respiratoryRateBpm IS NOT NULL OR o.systolicBpMmHg IS NOT NULL
                   OR o.diastolicBpMmHg IS NOT NULL OR o.spo2Percent IS NOT NULL
                   OR o.consciousnessLevel IS NOT NULL))
          AND (v.temperatureCelsius IS NOT NULL OR v.heartRateBpm IS NOT NULL
               OR v.respiratoryRateBpm IS NOT NULL OR v.systolicBpMmHg IS NOT NULL
               OR v.diastolicBpMmHg IS NOT NULL OR v.spo2Percent IS NOT NULL
               OR v.consciousnessLevel IS NOT NULL)
          AND v.timeUncertain = false
        """)
    List<PatientVitalSign> findLatestObservationSets(@Param("hospitalId") UUID hospitalId,
                                                     @Param("patientIds") java.util.Collection<UUID> patientIds);

    /** The latest observation set ({@link #findObservationSets}): what the vitals round's clock runs from. */
    default Optional<PatientVitalSign> findLatestObservationSet(UUID patientId, UUID hospitalId) {
        return findObservationSets(patientId, hospitalId, org.springframework.data.domain.PageRequest.of(0, 1))
            .stream().findFirst();
    }

    /** Round 18 (QA D935): the latest row that records a weight, for the paediatric dose check. */
    default Optional<PatientVitalSign> findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(
            UUID patientId, UUID hospitalId) {
        // A weight whose time is uncertain may be older than a later weighing: never "the latest weight".
        return findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(
            patientId, hospitalId);
    }

    Optional<PatientVitalSign>
        findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(
            UUID patientId, UUID hospitalId);

    /**
     * QA R116-P5-07: the newest weighings across the readable hospitals, for the safety header and the
     * dispense strip (the vitals tab reads the same set).
     */
    default List<PatientVitalSign> findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullOrderByRecordedAtDesc(
            UUID patientId, java.util.Collection<UUID> hospitalIds, Pageable pageable) {
        return findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(
            patientId, hospitalIds, pageable);
    }

    List<PatientVitalSign>
        findByPatient_IdAndHospital_IdInAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(
            UUID patientId, java.util.Collection<UUID> hospitalIds, Pageable pageable);

    /** Round 18 (QA D935): as above, without a hospital scope (the CDS hooks' unscoped calls). */
    default Optional<PatientVitalSign> findFirstByPatient_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(UUID patientId) {
        return findFirstByPatient_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(patientId);
    }

    Optional<PatientVitalSign> findFirstByPatient_IdAndWeightKgIsNotNullAndTimeUncertainFalseOrderByRecordedAtDesc(
        UUID patientId);

    List<PatientVitalSign> findByPatient_IdOrderByRecordedAtDesc(UUID patientId, Pageable pageable);

    /**
     * QA D1379 (D1347 class): the patient's whole vital-sign history, one page
     * at a time WITH its total, so {@code /my-vitals} reaches every reading
     * (the list read above answers only the newest {@code limit}).
     */
    org.springframework.data.domain.Page<PatientVitalSign> findPageByPatient_IdOrderByRecordedAtDesc(UUID patientId,
                                                                                                    Pageable pageable);

    List<PatientVitalSign> findByPatient_IdAndHospital_IdOrderByRecordedAtDesc(UUID patientId, UUID hospitalId, Pageable pageable);

    /** E9 #60 — vitals across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    List<PatientVitalSign> findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(
        UUID patientId, java.util.Collection<UUID> hospitalIds, Pageable pageable);

    /**
     * Page-returning variant used by the FHIR {@code $everything}
     * operation so {@code Page.hasNext()} can drive the
     * {@code Bundle.link[next]} continuation. The list-returning
     * sibling above stays in place for callers that don't need
     * overflow detection.
     */
    Page<PatientVitalSign> findPageByPatient_IdAndHospital_IdOrderByRecordedAtDesc(
        UUID patientId, UUID hospitalId, Pageable pageable);

    /** E9 #60b — the paged readable-set sibling, for FHIR {@code $everything}. */
    Page<PatientVitalSign> findPageByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(
        UUID patientId, java.util.Collection<UUID> hospitalIds, Pageable pageable);

        @Query("""
                SELECT v FROM PatientVitalSign v
                WHERE v.patient.id = :patientId
                    AND (:hospitalId IS NULL OR v.hospital.id = :hospitalId)
                    AND (CAST(:from AS LocalDateTime) IS NULL OR v.recordedAt >= :from)
                    AND (CAST(:to AS LocalDateTime) IS NULL OR v.recordedAt <= :to)
                ORDER BY v.recordedAt DESC
        """)
    List<PatientVitalSign> findWithinRange(@Param("patientId") UUID patientId,
                                           @Param("hospitalId") UUID hospitalId,
                                           @Param("from") LocalDateTime from,
                                           @Param("to") LocalDateTime to,
                                           Pageable pageable);

    /** {@link #findWithinRange} for a reader that decides on the sets: only those whose time is known. */
    @Query("""
        SELECT v FROM PatientVitalSign v
        WHERE v.patient.id = :patientId
          AND (:hospitalId IS NULL OR v.hospital.id = :hospitalId)
          AND (CAST(:from AS LocalDateTime) IS NULL OR v.recordedAt >= :from)
          AND (CAST(:to AS LocalDateTime) IS NULL OR v.recordedAt <= :to)
          AND v.timeUncertain = false
        ORDER BY v.recordedAt DESC
        """)
    List<PatientVitalSign> findTimeKnownWithinRange(@Param("patientId") UUID patientId,
                                                    @Param("hospitalId") UUID hospitalId,
                                                    @Param("from") LocalDateTime from,
                                                    @Param("to") LocalDateTime to,
                                                    Pageable pageable);

    /** The AVS observation set is selected before pagination, within the visit's own window. */
    @Query("""
        SELECT v FROM PatientVitalSign v
        WHERE v.patient.id = :patientId AND v.hospital.id = :hospitalId
          AND v.recordedAt >= :from AND v.recordedAt <= :to
          AND (v.temperatureCelsius IS NOT NULL OR v.heartRateBpm IS NOT NULL
               OR v.respiratoryRateBpm IS NOT NULL OR v.systolicBpMmHg IS NOT NULL
               OR v.diastolicBpMmHg IS NOT NULL OR v.spo2Percent IS NOT NULL)
          AND v.timeUncertain = false
        ORDER BY v.recordedAt DESC
        """)
    List<PatientVitalSign> findObservationSetsWithinRange(@Param("patientId") UUID patientId,
                                                         @Param("hospitalId") UUID hospitalId,
                                                         @Param("from") LocalDateTime from,
                                                         @Param("to") LocalDateTime to,
                                                         Pageable pageable);

    /**
     * Every row carrying at least one anthropometric value, oldest first —
     * the growth-chart series. Vitals rows are sparse measurement bundles,
     * so most rows (BP-only, temp-only, …) carry none and are skipped here
     * rather than plotted as gaps.
     */
    @Query("""
            SELECT v FROM PatientVitalSign v
            WHERE v.patient.id = :patientId
                AND (:hospitalId IS NULL OR v.hospital.id = :hospitalId)
                AND (v.weightKg IS NOT NULL
                     OR v.heightCm IS NOT NULL
                     OR v.headCircumferenceCm IS NOT NULL)
            ORDER BY v.recordedAt ASC
    """)
    List<PatientVitalSign> findGrowthSeries(@Param("patientId") UUID patientId,
                                            @Param("hospitalId") UUID hospitalId);

    /** Review of #1237: the row a maternity record charted at this hospital (to retire it when the record is corrected). */
    List<PatientVitalSign> findByPatient_IdAndHospital_IdAndSourceAndRecordedAt(UUID patientId, UUID hospitalId,
                                                                               String source, LocalDateTime recordedAt);

    /**
     * Policy 2026-11-20 (provisional): was this woman paged at one of these maternal levels, here, since
     * {@code since}? The caller passes the level about to page and every level above it. One indexed
     * read on a vitals WRITE that is about to page (never on a ward read).
     */
    boolean existsByPatient_IdAndHospital_IdAndMewsPagedTierInAndMewsPagedAtGreaterThanEqual(
        UUID patientId, UUID hospitalId, java.util.Collection<String> mewsPagedTiers, LocalDateTime since);
}
