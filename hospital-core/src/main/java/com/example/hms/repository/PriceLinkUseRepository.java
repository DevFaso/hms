package com.example.hms.repository;

import com.example.hms.model.PriceListItem;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * QA r117 M-02: how often a hospital used each thing its price list prices, since a date. One hospital, always named;
 * counts grouped by kind, never a patient. Orders cancelled or entered in error are not uses.
 */
public interface PriceLinkUseRepository extends Repository<PriceListItem, UUID> {

    /**
     * {@code [AdmissionType, admitted at, discharged at, beds of its own]} of the stays that ended: a stay is billed
     * once it has. Whether it is billed, and as what, is {@code BedDaysChargeSource}'s to say.
     */
    @Query("SELECT a.admissionType, a.admissionDateTime, a.actualDischargeDateTime,"
        + " (SELECT COUNT(b) FROM AdmissionBedStay b WHERE b.admissionId = a.id AND b.bedId IS NOT NULL)"
        + " FROM Admission a WHERE a.hospital.id = :hospitalId AND a.admissionDateTime >= :since"
        + " AND a.actualDischargeDateTime IS NOT NULL"
        + " AND a.status NOT IN (com.example.hms.enums.AdmissionStatus.CANCELLED,"
        + " com.example.hms.enums.AdmissionStatus.CLOSED_IN_ERROR)")
    List<Object[]> endedStays(@Param("hospitalId") UUID hospitalId, @Param("since") LocalDateTime since);

    /** {@code [EncounterType, department name, department code, staff id, count]} of the visits that are not a stay's. */
    @Query("SELECT e.encounterType, d.name, d.code, s.id, COUNT(e) FROM Encounter e LEFT JOIN e.department d"
        + " LEFT JOIN e.staff s WHERE e.hospital.id = :hospitalId AND e.encounterDate >= :since"
        + " AND e.admissionId IS NULL AND " + EncounterRepository.NOT_PRESCRIPTION_ANCHOR
        + " AND e.status = com.example.hms.enums.EncounterStatus.COMPLETED"
        + " GROUP BY e.encounterType, d.name, d.code, s.id")
    List<Object[]> countVisits(@Param("hospitalId") UUID hospitalId, @Param("since") LocalDateTime since);

    /** {@code [procedure code, procedure name, count]}. */
    @Query("SELECT o.procedureCode, o.procedureName, COUNT(o) FROM ProcedureOrder o"
        + " WHERE o.hospital.id = :hospitalId AND o.orderedAt >= :since AND o.procedureName IS NOT NULL"
        + " AND o.status <> com.example.hms.enums.ProcedureOrderStatus.CANCELLED"
        + " GROUP BY o.procedureCode, o.procedureName")
    List<Object[]> countProcedures(@Param("hospitalId") UUID hospitalId, @Param("since") LocalDateTime since);

    /** {@code [LabTestDefinition, count]}. */
    @Query("SELECT t, (SELECT COUNT(o) FROM LabOrder o WHERE o.labTestDefinition = t AND o.hospital.id = :hospitalId"
        + " AND o.orderDatetime >= :since AND o.status NOT IN (com.example.hms.enums.LabOrderStatus.CANCELLED,"
        + " com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR))"
        + " FROM LabTestDefinition t WHERE EXISTS (SELECT 1 FROM LabOrder o WHERE o.labTestDefinition = t"
        + " AND o.hospital.id = :hospitalId AND o.orderDatetime >= :since"
        + " AND o.status NOT IN (com.example.hms.enums.LabOrderStatus.CANCELLED,"
        + " com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR))")
    List<Object[]> countLabTests(@Param("hospitalId") UUID hospitalId, @Param("since") LocalDateTime since);

    /** {@code [ImagingModality, study type, count]} of the orders not picked from the price list. */
    @Query("SELECT o.modality, o.studyType, COUNT(o) FROM ImagingOrder o"
        + " WHERE o.hospital.id = :hospitalId AND o.orderedAt >= :since AND o.catalogueItemId IS NULL"
        + " AND o.modality IS NOT NULL AND o.studyType IS NOT NULL"
        + " AND o.status <> com.example.hms.enums.ImagingOrderStatus.CANCELLED"
        + " GROUP BY o.modality, o.studyType")
    List<Object[]> countFreeTextImaging(@Param("hospitalId") UUID hospitalId, @Param("since") LocalDateTime since);
}
