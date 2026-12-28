package com.example.hms.repository;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.BloodUnitStatus;
import com.example.hms.enums.RhFactor;
import com.example.hms.model.BloodUnit;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BloodUnitRepository extends JpaRepository<BloodUnit, UUID> {

    interface StockLevel {
        UUID getHospitalId();
        String getProduct();
        String getAbo();
        String getRh();
        long getAvailable();
        long getExpiring();
    }

    /** Historical groups remain visible when the last usable bag is gone. */
    String STOCK_LEVELS = """
        WITH inventory AS (
            SELECT u.*, (u.status IN ('AVAILABLE','RETURNED') AND u.expires_on > :today
              AND NOT EXISTS (SELECT 1 FROM clinical.transfusion_administrations a WHERE a.blood_unit_id = u.id)) AS usable
            FROM clinical.blood_units u
        )
        SELECT hospital_id AS "hospitalId", product_type AS product, abo_group AS abo, rh_factor AS rh,
               count(*) FILTER (WHERE usable) AS available,
               count(*) FILTER (WHERE usable AND expires_on <= :through) AS expiring
        FROM inventory
        GROUP BY hospital_id, product_type, abo_group, rh_factor
        """;

    @Query(value = STOCK_LEVELS + " HAVING hospital_id = :hospitalId ORDER BY product_type, abo_group, rh_factor", nativeQuery = true)
    List<StockLevel> findHospitalStockLevels(@Param("hospitalId") UUID hospitalId, @Param("today") LocalDate today,
                                            @Param("through") LocalDate through);

    @Query(value = STOCK_LEVELS, nativeQuery = true)
    List<StockLevel> findStockLevels(@Param("today") LocalDate today, @Param("through") LocalDate through);

    /** The label on the bag is unique per facility — enforced by uq_blood_unit_number. */
    Optional<BloodUnit> findByHospital_IdAndUnitNumber(UUID hospitalId, String unitNumber);

    List<BloodUnit> findByHospital_IdOrderByExpiresOnAsc(UUID hospitalId);

    List<BloodUnit> findByHospital_IdAndStatusOrderByExpiresOnAsc(UUID hospitalId, BloodUnitStatus status);

    @Query("select u.request.id from BloodUnit u where u.id = :unitId")
    Optional<UUID> findRequestIdForReturn(@Param("unitId") UUID unitId);

    List<BloodUnit> findByRequest_IdOrderByUnitNumberAsc(UUID requestId);

    /**
     * Units that can still be committed to a patient: on hand, in date, and not
     * already reserved. Ordered by expiry so the shortest-dated unit is offered
     * first — the FEFO rule the pharmacy stock ledger already applies, and the
     * reason unusable blood gets discarded when it is not applied.
     */
    @Query("SELECT u FROM BloodUnit u WHERE u.hospital.id = :hospitalId "
        + "AND u.status IN (com.example.hms.enums.BloodUnitStatus.AVAILABLE, "
        + "com.example.hms.enums.BloodUnitStatus.RETURNED) "
        + "AND u.expiresOn > :today ORDER BY u.expiresOn ASC")
    List<BloodUnit> findAssignable(@Param("hospitalId") UUID hospitalId, @Param("today") LocalDate today);

    /**
     * Row lock on the bag, so a release, a crossmatch result and a hang of one bag take turns and
     * each sees what the one before wrote. Taken before the bag is read.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM BloodUnit u WHERE u.id = :id")
    Optional<BloodUnit> lockById(@Param("id") UUID id);

    /** The same lock on every bag held by a request. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM BloodUnit u WHERE u.request.id = :requestId ORDER BY u.id")
    List<BloodUnit> lockByRequestId(@Param("requestId") UUID requestId);

    /**
     * A bag of this kind in stock at this hospital that could go to this patient: on hand and in
     * date as {@link #findAssignable} has it, so a bag returned to the lab counts. One already found
     * incompatible for them is not available to them, and one ever hung can go out to nobody. A bag's
     * last day counts as expired.
     */
    @Query("SELECT u FROM BloodUnit u WHERE u.hospital.id = :hospitalId "
        + "AND u.productType = :product AND u.aboGroup = :abo AND u.rhFactor = :rh "
        + "AND u.status IN (com.example.hms.enums.BloodUnitStatus.AVAILABLE, "
        + "com.example.hms.enums.BloodUnitStatus.RETURNED) AND u.expiresOn > :today "
        + "AND NOT EXISTS (SELECT a.id FROM TransfusionAdministration a WHERE a.bloodUnit = u) "
        + "AND NOT EXISTS (SELECT c.id FROM TransfusionCrossmatch c WHERE c.bloodUnit = u "
        + "AND c.request.patient.id = :patientId AND c.compatible = FALSE) "
        + "ORDER BY u.expiresOn ASC, u.unitNumber ASC")
    List<BloodUnit> findStockForPatient(@Param("hospitalId") UUID hospitalId,
                                        @Param("patientId") UUID patientId,
                                        @Param("product") BloodProductType product,
                                        @Param("abo") AboGroup abo,
                                        @Param("rh") RhFactor rh,
                                        @Param("today") LocalDate today);
}
